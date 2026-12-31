#!/usr/bin/env bash
# Runs the web image as a CloudForge application, and rolls back if it does not become reachable.
#   CLOUDFORGE_OPERATOR_TOKEN=... cloudforge/deploy-web.sh <directory of CloudForge> [version]
# CloudForge must be running with an enrolled node; its README describes both.
set -euo pipefail
cloudforge="$(cd "${1:?Usage: deploy-web.sh <directory of CloudForge> [version]}" && pwd)"
version="${2:-local}"
: "${CLOUDFORGE_OPERATOR_TOKEN:?Set CLOUDFORGE_OPERATOR_TOKEN}"
cd "$(dirname "$0")/.."
project="${CLOUDFORGE_PROJECT:-collab}"
app="${CLOUDFORGE_APP:-web}"
gateway="${CLOUDFORGE_GATEWAY:-127.0.0.1:8090}"
image="collab-web:$version"
state=cloudforge/.deployment
old_id="$(sed -n 1p "$state" 2>/dev/null || true)"
old_port="$(sed -n 2p "$state" 2>/dev/null || true)"
# The new container runs beside the old one until it has proved itself, so it needs another port.
port="$([[ "$old_port" == 18181 ]] && echo 18182 || echo 18181)"

output="$("$cloudforge/scripts/cloudforge.sh" deploy --project "$project" --app "$app" --image "$image" --cpu 250 --memory 64 --port "$port:8080")"
echo "$output"
new_id="$(sed -n 's/^ *Deployment: *//p' <<< "$output")"
workload="$(sed -n 's/^ *Workload: *//p' <<< "$output")"
[[ -n "$new_id" && -n "$workload" ]] || { echo "CloudForge did not report a deployment."; exit 1; }

# The gateway shares requests between both versions. Marked requests in the log of the new
# container prove that the gateway knows it; only then may the old one stop.
mark="deploy-$new_id"
healthy=no
for _ in $(seq 1 60); do
  curl -s -o /dev/null --max-time 5 "http://$gateway/apps/$project/$app/?$mark" || true
  if (( $(docker logs "cloudforge-$workload" 2>&1 | grep -c "$mark.* 200 " || true) >= 3 )); then healthy=yes; break; fi
  sleep 0.5
done
if [[ "$healthy" == no ]]; then
  # Also a failed deployment keeps its port reserved until it is stopped.
  "$cloudforge/scripts/cloudforge.sh" stop "$new_id" --wait || true
  echo "The new version did not become reachable and was stopped. The previous one keeps running."
  exit 1
fi
[[ -z "$old_id" ]] || "$cloudforge/scripts/cloudforge.sh" stop "$old_id" --wait
printf '%s\n%s\n' "$new_id" "$port" > "$state"
echo "$image is served at http://$gateway/apps/$project/$app/"

#!/usr/bin/env bash
# Builds and starts a version, checks it, and goes back to the previous one if it fails:
#   deploy.sh <version>      deploy.sh --rollback
# Migrations are only ever additive, so the previous version runs on the newer schema.
set -euo pipefail
cd "$(dirname "$0")/.."
state=.deployed
current="$(sed -n 1p "$state" 2>/dev/null || true)"
previous="$(sed -n 2p "$state" 2>/dev/null || true)"
start() { COLLAB_VERSION="$1" docker compose up -d --no-build --wait && scripts/smoke.sh "$(sed -n 's/^PUBLIC_URL=//p' .env)"; }

if [[ "${1:-}" == "--rollback" ]]; then
  [[ -n "$previous" ]] || { echo "There is no previous version."; exit 1; }
  start "$previous"
  printf '%s\n%s\n' "$previous" "$current" > "$state"
  echo "Rolled back to $previous"
  exit 0
fi
version="${1:?Usage: deploy.sh <version> | --rollback}"
COLLAB_VERSION="$version" docker compose build
if start "$version"; then
  printf '%s\n%s\n' "$version" "$current" > "$state"
  echo "Deployed $version"
else
  echo "Version $version failed."
  [[ -z "$current" ]] || { start "$current" && echo "Went back to $current"; }
  exit 1
fi

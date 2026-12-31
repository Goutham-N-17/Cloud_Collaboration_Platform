#!/usr/bin/env bash
# Starts QueueForge with our job type and switches the platform to it:
#   queueforge/up.sh <directory of the Queue_Forge repository>
# The repository itself is not changed: its last commit is exported to .build and patched there.
set -euo pipefail
repo="$(cd "${1:?Usage: up.sh <directory of Queue_Forge>}" && pwd)"
cd "$(dirname "$0")"
[[ -f ../.env ]] || { echo "Run scripts/init-env.sh first."; exit 1; }

rm -rf .build && mkdir .build
git -c safe.directory='*' -c core.autocrlf=false -C "$repo" archive HEAD | tar -x -C .build
patch -d .build -p1 --quiet < collab-task.patch
for module in api worker; do
  docker build --quiet --build-arg "MODULE=queueforge-$module" -t "collab-queueforge-$module:local" .build
done

if [[ ! -f .env ]]; then
  (cd .build && bash scripts/init-env.sh >/dev/null)
  (umask 077; sed 's/^API_PORT=.*/API_PORT=8090/; s/^WORKER_REPLICAS=.*/WORKER_REPLICAS=1/' .build/.env > .env)
fi
key="$(sed -n 's/^QUEUEFORGE_BOOTSTRAP_CLIENT_KEY=//p' .env)"
COLLAB_INTERNAL_TOKEN="$(sed -n 's/^INTERNAL_TOKEN=//p' ../.env)"
export COLLAB_INTERNAL_TOKEN
grep -q '^QUEUEFORGE_API_KEY=' ../.env || printf '\nQUEUEFORGE_API_KEY=%s\n' "$key" >> ../.env

(cd .. && docker compose up -d --wait api)
docker network inspect collab-jobs >/dev/null 2>&1 || docker network create --internal \
  --label com.docker.compose.project=collab --label com.docker.compose.network=jobs collab-jobs >/dev/null
qf() { docker compose -p collab-queueforge --env-file .env -f .build/compose.yaml -f compose.override.yaml "$@"; }
qf up -d --wait postgres redis
qf run --rm migrate > .build/migrate.log 2>&1 || {
  grep -oE 'FATAL: [^"\\]*|ERROR: [^"\\]*' .build/migrate.log | sort -u | head -5
  echo "The migration of QueueForge failed, see queueforge/.build/migrate.log."
  echo "After a new queueforge/.env the old database volume (collab-queueforge_pgdata) no longer fits."
  exit 1
}
qf up -d --wait api worker
(cd .. && docker compose -f compose.yaml -f compose.queueforge.yaml up -d --wait)
echo "Background tasks now go through QueueForge."

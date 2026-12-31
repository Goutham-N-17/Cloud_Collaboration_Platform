#!/usr/bin/env bash
# Replaces ALL current data with a backup: restore.sh <directory> --yes
set -euo pipefail
source_dir="$(cd "${1:?Usage: restore.sh <directory> --yes}" && pwd)"
[[ "${2:-}" == "--yes" ]] || { echo "This replaces the database and every stored file. Add --yes to go on."; exit 1; }
cd "$(dirname "$0")/.."
(cd "$source_dir" && sha256sum --quiet --check SHA256SUMS)
# Continue with the version that was deployed last, if deploy.sh was used.
COLLAB_VERSION="${COLLAB_VERSION:-$(sed -n 1p .deployed 2>/dev/null || true)}"
export COLLAB_VERSION
docker compose up -d --wait postgres storage redis
docker compose stop api worker >/dev/null 2>&1 || true
docker compose exec -T postgres dropdb -U collab --force --if-exists collab
docker compose exec -T postgres createdb -U collab collab
docker compose exec -T postgres pg_restore -U collab -d collab --exit-on-error < "$source_dir/database.dump"
docker run --rm -i --network none --volumes-from "$(docker compose ps -q storage)" --entrypoint sh postgres:17.12 \
  -c 'find /data -mindepth 1 -delete && tar --xattrs -C /data -xf -' < "$source_dir/objects.tar"
docker compose up -d --wait api worker
echo "Restored from $source_dir"

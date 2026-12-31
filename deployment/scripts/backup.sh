#!/usr/bin/env bash
# Saves the database and all stored objects into one directory: backup.sh [directory]
# Writers are paused meanwhile, so that rows and objects belong together.
set -euo pipefail
cd "$(dirname "$0")/.."
target="${1:-backups/$(date -u +%Y%m%dT%H%M%SZ)}"
umask 077
mkdir -p "$target"
docker compose stop api worker >/dev/null
trap 'docker compose start api worker >/dev/null' EXIT
docker compose exec -T postgres pg_dump -U collab -d collab --format=custom > "$target/database.dump"
# The storage server keeps metadata in extended attributes, which its own small tar would drop.
docker run --rm --network none --volumes-from "$(docker compose ps -q storage)" --entrypoint tar postgres:17.12 \
  --xattrs -C /data -cf - . > "$target/objects.tar"
(cd "$target" && sha256sum database.dump objects.tar > SHA256SUMS)
echo "Backup written to $target"

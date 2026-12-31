#!/usr/bin/env bash
# Creates deployment/.env with random secrets for a local installation. Git ignores the file.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -e .env ]]; then
  echo ".env exists already; nothing was changed."
  exit 0
fi
secret() { od -An -N32 -tx1 /dev/urandom | tr -d ' \n'; }
umask 077
cat > .env <<EOF
# Address in the browser. For anything but localhost use https and set SECURE_COOKIES=true.
PUBLIC_URL=http://localhost:8088
SITE_PORT=8088
SECURE_COOKIES=false
CSP_SOCKET=ws://localhost:8088
# On one machine everybody has the same address. Remove this line for a public site (default 20).
REGISTRATIONS_PER_HOUR=500

POSTGRES_PASSWORD=$(secret)
REDIS_PASSWORD=$(secret)
S3_ACCESS_KEY=collab
S3_SECRET_KEY=$(secret)
SIGNING_SECRET=$(secret)
INTERNAL_TOKEN=$(secret)
TURN_SECRET=$(secret)

STUN_URLS=stun:localhost:3478
TURN_URLS=turn:localhost:3478?transport=udp,turn:localhost:3478?transport=tcp

# signature finds only the EICAR test file. clamav needs: docker compose --profile clamav up -d
SCANNER=signature
# local or queueforge; see queueforge/up.sh
JOBS_MODE=local
EOF
echo "Created deployment/.env"

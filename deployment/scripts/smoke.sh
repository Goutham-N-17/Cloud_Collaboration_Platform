#!/usr/bin/env bash
# Checks a running installation from the outside: smoke.sh [url]
set -euo pipefail
url="${1:-http://localhost:8088}"
expect() {
  local got
  got="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$url$2")"
  [[ "$got" == "$1" ]] || { echo "FAILED: $2 answered $got instead of $1"; exit 1; }
  echo "ok: $2 $got"
}
expect 200 /
expect 200 /login
expect 401 /api/v1/users/me
expect 404 /internal/v1/tasks/x
expect 404 /actuator/health

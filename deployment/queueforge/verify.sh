#!/usr/bin/env bash
# Checks the running connection to QueueForge: normal work, a file that cannot be processed,
# malware, an outage of QueueForge and a stopped worker. Takes about two minutes.
set -euo pipefail
cd "$(dirname "$0")/.."
site="$(sed -n 's/^PUBLIC_URL=//p' .env)"
api="$site/api/v1"
qf=(docker compose -p collab-queueforge --env-file queueforge/.env -f queueforge/.build/compose.yaml -f queueforge/compose.override.yaml)
ours=(docker compose -f compose.yaml -f compose.queueforge.yaml)
COLLAB_INTERNAL_TOKEN="$(sed -n 's/^INTERNAL_TOKEN=//p' .env)"
export COLLAB_INTERNAL_TOKEN
trap '"${qf[@]}" start api worker >/dev/null 2>&1; "${ours[@]}" start worker >/dev/null 2>&1' EXIT

field() { grep -o "\"$1\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
name="verify$(od -An -N4 -tx1 /dev/urandom | tr -d ' \n')"
password="$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')"
token="$(curl -sf "$api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$name@example.test\",\"username\":\"$name\",\"displayName\":\"Verify\",\"password\":\"$password\"}" | field accessToken)"
call() { curl -sf -H "Authorization: Bearer $token" "$@"; }
root="$(call "$api/workspaces" | field rootFolderId)"

upload() { # name, content -> file ID
  local id
  id="$(printf '{"parentId":"%s","fileName":"%s","sizeBytes":%d}' "$root" "$1" "${#2}" \
    | call "$api/uploads" -H 'Content-Type: application/json' -H "Idempotency-Key: $name-$1" -d @- | field id)"
  printf '%s' "$2" | call -X PUT "$api/uploads/$id/parts/1" -H 'Content-Type: application/octet-stream' \
    -H "X-Checksum-Sha256: $(printf '%s' "$2" | sha256sum | cut -d' ' -f1)" --data-binary @- >/dev/null
  call -X POST "$api/uploads/$id/complete" | field fileId
}
state() { call "$api/files/$1" | field state; }
until_is() { # description, wanted, seconds, command...
  local text="$1" wanted="$2" limit="$3" got; shift 3
  for _ in $(seq 1 "$limit"); do
    got="$("$@" || true)"
    [[ "$got" == "$wanted" ]] && { echo "ok: $text"; return; }
    sleep 1
  done
  echo "FAILED: $text ($got instead of $wanted)"; exit 1
}
preview() { call "$api/files/$1/preview" | field "${2:-status}"; }

file="$(upload normal.txt 'checked by QueueForge')"
until_is "a file passes both checks" READY 60 state "$file"
until_is "its preview is ready" READY 60 preview "$file"
[[ -n "$("${qf[@]}" exec -T postgres psql -U queueforge -d queueforge -Atc "SELECT 1 FROM jobs WHERE job_type = 'COLLAB_TASK' AND status = 'SUCCEEDED' LIMIT 1")" ]] \
  || { echo "FAILED: QueueForge has no finished job of ours. Was queueforge/up.sh run?"; exit 1; }
echo "ok: QueueForge has the jobs on record"

file="$(upload broken.pdf '%PDF-1.7 not a document')"
until_is "a broken PDF fails" FAILED 90 preview "$file"
until_is "the reason comes back through QueueForge" INVALID_PDF 5 preview "$file" errorCode

# The test string is split so that virus scanners do not react to this script.
file="$(upload virus.txt 'X5O!P%@AP[4\PZX54(P^)7CC)7}$EICAR-STANDARD-''ANTIVIRUS-TEST-FILE!$H+H*')"
until_is "malware is blocked" BLOCKED 60 state "$file"

"${qf[@]}" stop api >/dev/null 2>&1
file="$(upload outage.txt 'uploaded while QueueForge was down')"
sleep 8
[[ "$(state "$file")" == PROCESSING ]] || { echo "FAILED: the file did not wait for QueueForge"; exit 1; }
echo "ok: uploads work during an outage, and the file waits"
"${qf[@]}" start api >/dev/null 2>&1
until_is "the waiting file is processed after the outage" READY 120 state "$file"

"${ours[@]}" stop worker >/dev/null 2>&1
file="$(upload crash.txt 'uploaded while the worker was down')"
"${ours[@]}" start worker >/dev/null 2>&1
until_is "work continues after our worker comes back" READY 150 state "$file"
echo "QueueForge integration verified"

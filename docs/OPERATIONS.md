# Operations

All commands run in `deployment/`, on Linux or WSL with Docker Compose 2.24 or newer.

| Task | Command |
|---|---|
| First start | `./scripts/init-env.sh && docker compose up -d --build --wait` |
| Check from outside | `./scripts/smoke.sh` |
| New version | `./scripts/deploy.sh v2` |
| Back to the previous version | `./scripts/deploy.sh --rollback` |
| Backup | `./scripts/backup.sh` |
| Restore, replacing everything | `./scripts/restore.sh backups/<name> --yes` |
| Real malware scanning | `SCANNER=clamav` in `.env`, then `docker compose --profile clamav up -d`; needs 1.5 GB more memory |
| Metrics on port 9095 | `docker compose --profile monitoring up -d` |
| Two API processes and two workers | `docker compose up -d --wait --scale api=2 --scale worker=2` |
| Measure speed; creates accounts and files | `node scripts/measure.mjs`, with Node 22 |
| Mail caught in development | http://localhost:8025 |
| Stop, keeping data | `docker compose down` |

The site is at http://localhost:8088. Migrations run when the API starts. They only ever add to the schema, so the previous version also runs on the newer one.

## Another machine or a public address

Set in `.env`: `PUBLIC_URL` (https), `SITE_BIND`, `SECURE_COOKIES=true`, `CSP_SOCKET=wss://<host>`, the mail server, and STUN and TURN addresses that browsers can reach. The TURN container relays only between its own clients, which is enough when both people use it. Browsers allow the camera only on `https` or `localhost`.

## When something goes wrong

Every answer has an `X-Correlation-Id`, and the error shown to a user contains it. Search the logs of `api` and `worker` for it: `docker compose logs api worker | grep <id>`.

| Symptom | Look at |
|---|---|
| Files stay at “Checking…” | `docker compose logs worker`. With QueueForge: is it running? The jobs are kept and continue. A check that gave up, for example without ClamAV, starts again after two minutes or later. |
| Uploads answer 503 | The `storage` container. Uploads can be continued afterwards. |
| Everything answers 503 | `postgres` or `redis` |
| Calls ring but do not connect | TURN addresses in `.env`, port 3478 over TCP and UDP. WSL forwards only TCP from Windows. |
| Quota looks wrong | It is recalculated by the scheduled `STORAGE_USAGE_RECONCILIATION` job. |

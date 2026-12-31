# Cloud Collaboration Platform

**File storage, team workspaces and video calls, with Java 21, Spring Boot and React.**

People store and share files, work on them in teams and call each other, in the browser. Uploads continue after an interruption, nothing can be opened before it was checked, and every background job shows what happened to it.

```
Browser ──▶ Edge proxy ──▶ API ──▶ PostgreSQL · Redis · S3 storage
   ▲                        │ outbox
   │ WebRTC (or TURN)       ▼
   ▼                      Worker ◀──▶ QueueForge
Browser                     └── checks, previews, search index, mail
```

## Contents

- [Features](#features)
- [Quick start](#quick-start)
- [Development](#development)
- [Integrations](#integrations)
- [Documentation](#documentation)
- [Repository layout](#repository-layout)

## Features

| Area | What is implemented |
|---|---|
| Uploads | Parts of 8 MiB with SHA-256, three at a time, pause, resume, retry, continue after a reload, idempotent start and completion, recovery after a crash. |
| Files | Folders, move, copy, rename, favourites, recent, versions with restore, recycle bin with retention, previews for images, PDF and text, video and audio playback. |
| Search | Names and contents (text, PDF, DOCX) with filters, limited to what the person may see. |
| Accounts | Registration, password reset by e-mail, list of signed-in devices, profile picture. |
| Teams | Personal and team workspaces, five roles, invitations, ownership transfer, storage quota per workspace. |
| Sharing | Viewer, commenter and editor access inherited by folders; public links with expiry, password and revocation; comments with replies. |
| Calls | One-to-one video calls, call states kept by the server, repair of lost connections, TURN relay, busy and missed calls, history. |
| Background jobs | Transactional outbox, twelve job types, retries, dead letters, exactly one effect; run locally or through QueueForge. |
| Security | Rotating refresh tokens, one permission service, quarantine until integrity and malware checks pass, rate limits, audit log, strict content security policy. |
| Operations | Several API processes and workers side by side, health probes, metrics and alert rules, correlation IDs, gated deployment with automatic return to the previous version, backup and restore. |
| Delivery pipeline | Integration tests against real PostgreSQL, Redis and S3 storage, browser tests with real calls, image scanning, tagged releases to GHCR. |

## Quick start

You need Docker with Compose 2.24 or newer, on Linux or in WSL, and about 3 GB of free memory.

```bash
cd deployment
./scripts/init-env.sh                    # creates .env with random secrets
docker compose up -d --build --wait
./scripts/smoke.sh
```

Open http://localhost:8088 and create an account. For a call, create a second account in a private window, invite it to a team workspace, and start the call from the member list. E-mails are caught at http://localhost:8025.

## Development

```bash
cd backend  && ./mvnw verify                             # needs Docker: tests use real PostgreSQL, Redis and S3 storage
cd frontend && npm ci && npm run lint && npm test && npm run build
cd frontend && npx playwright install chromium && npm run e2e    # against the running installation
```

`npm run dev` serves the pages on port 5173 and passes API calls to `COLLAB_BACKEND` (default `http://localhost:8080`).

## Integrations

- [QueueForge](https://github.com/Goutham-N-17/Queue_Forge-Kafka-) runs the background jobs: `deployment/queueforge/up.sh <directory of Queue_Forge>`
- [CloudForge](https://github.com/Goutham-N-17/CloudForge) hosts the web tier: `deployment/cloudforge/deploy-web.sh <directory of CloudForge>`

Both are optional. [Integrations](docs/INTEGRATIONS.md) explains the contracts and what happens when they fail.

## Documentation

| Document | Content |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | Components, upload flow, data model, call states |
| [API](docs/API.md) | Endpoints, errors, WebSocket messages |
| [Decisions](docs/DECISIONS.md) | What was chosen and why |
| [Security](docs/SECURITY.md) | Permission matrix, threats, gaps |
| [Integrations](docs/INTEGRATIONS.md) | QueueForge and CloudForge, and what happens when they fail |
| [Operations](docs/OPERATIONS.md) | Deploy, roll back, back up, find problems |
| [Testing](docs/TESTING.md) | What is tested, results, what is not |
| [Handoff](docs/HANDOFF.md) | State, limits, next steps |
| [Reading guide](docs/LEARNING_GUIDE.md) | A path through the code |

## Repository layout

```
backend/      Spring Boot application (API and worker)
frontend/     React application, unit tests, browser tests in e2e/
deployment/   Compose files, edge proxy, scripts, QueueForge and CloudForge integration
docs/         Documentation and the original plan
```

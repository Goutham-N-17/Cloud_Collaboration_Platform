# QueueForge and CloudForge

## QueueForge: background jobs

```mermaid
sequenceDiagram
  participant D as Our database
  participant W as Our worker
  participant Q as QueueForge
  W->>D: read pending outbox events
  W->>Q: POST /api/v1/jobs (COLLAB_TASK, taskId, Idempotency-Key)
  Q->>W: POST /internal/v1/tasks/{taskId}
  W->>D: apply the result once
  W-->>Q: 200, 422 or 503
  W->>Q: GET /api/v1/jobs/{id}
  W->>D: status, attempt and error for the user
```

| Job | Started by |
|---|---|
| `FILE_INTEGRITY_CHECK`, `FILE_VIRUS_SCAN` | every new content |
| `FILE_THUMBNAIL_GENERATION`, `FILE_PREVIEW_GENERATION`, `FILE_TEXT_EXTRACTION`, `SEARCH_INDEX_UPDATE` | content that passed the checks |
| `FILE_CLEANUP` | content nothing refers to any more |
| `VERSION_CLEANUP` | a new version beyond the limit |
| `EMAIL_NOTIFICATION` | invitations, shared files, password reset |
| `EXPIRED_UPLOAD_CLEANUP`, `RECYCLE_BIN_CLEANUP`, `STORAGE_USAGE_RECONCILIATION` | the schedule |

What happens when something fails:

| Failure | Effect |
|---|---|
| QueueForge is down | Uploads still work. Events wait in the outbox and are submitted later. New files stay in quarantine until then. |
| The answer to a submission is lost | It is sent again with the same idempotency key; QueueForge returns the same job. |
| Our worker is down | QueueForge tries again with growing pauses. |
| A task runs twice | The second run finds the result applied and changes nothing. |
| A file cannot be processed | 422; QueueForge does not try again. The reason is shown to the user. |
| All attempts failed | The job is in QueueForge's dead letters. A safety check is requested again after two minutes, then ever less often, until the file is checked. A missing preview stays missing. |

To use it, with the repository beside this one:

```bash
deployment/queueforge/up.sh ../Queue_Forge
```

The script exports the last commit of QueueForge, applies `collab-task.patch` to the copy, builds the images, creates secrets and switches the platform over. It uses its own project name and volumes. `deployment/queueforge/verify.sh` checks the running connection, including failures. To go back, run `docker compose up -d` in `deployment/`.

## CloudForge: the web tier

```mermaid
flowchart LR
  B[Browser] --> E[Edge proxy]
  E -->|"/"| G[CloudForge gateway] --> C[collab-web container<br/>on a CloudForge node]
  E -->|"/api, /ws"| A[Backend containers]
```

CloudForge accepts an image, CPU, memory and one port. It has no environment variables, secrets or volumes for an application, its gateway drops the `Upgrade` header, and it listens on the loopback address without TLS. That fits the stateless web image and nothing else here, so database, storage, backend and TURN run beside it.

With CloudForge running and a node enrolled:

```bash
export CLOUDFORGE_URL=http://127.0.0.1:8080        # control plane
export CLOUDFORGE_GATEWAY=127.0.0.1:8090           # gateway
export CLOUDFORGE_OPERATOR_TOKEN=…
cd deployment
cloudforge/deploy-web.sh ../../Cloud_Project v1
docker compose -f compose.yaml -f compose.cloudforge.yaml up -d
```

A new version starts beside the old one. The old one is stopped only when requests through the gateway have reached the new one; otherwise the new one is stopped again.

CloudForge limits requests per client address, and the edge proxy is one client. Raise that limit for more than a few users.

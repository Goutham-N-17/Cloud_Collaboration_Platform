# Architecture

## Overview

```mermaid
flowchart LR
  B[Browser<br/>React] -->|HTTPS, WebSocket| E[Edge proxy<br/>nginx]
  E -->|"/"| W[Web<br/>static files]
  E -->|"/api, /ws"| A[Backend<br/>role: api]
  B <-->|WebRTC media| B2[Other browser]
  B <-.->|if no direct path| T[TURN relay<br/>coturn]
  A --> P[(PostgreSQL)]
  A --> R[(Redis)]
  A --> S[(S3 storage)]
  K[Backend<br/>role: worker] --> P & R & S
  K -->|submit, poll| Q[QueueForge]
  Q -->|run task by ID| K
  K --> M[Mail server]
```

The backend is one Spring Boot application, a modular monolith. `COLLAB_ROLE` decides what a process does: `api` serves users, `worker` runs background tasks, `all` does both. All state is in PostgreSQL, Redis and the object storage, so any process can be restarted.

| Package | Responsibility |
|---|---|
| `auth`, `user`, `security` | Accounts, sessions, tokens, profile |
| `workspace` | Workspaces, members, invitations, quotas |
| `file`, `versioning` | Folder tree, versions, recycle bin, search, downloads |
| `upload`, `storage` | Resumable uploads and the S3 client |
| `sharing` | The one place that decides about access; grants and public links |
| `comment`, `notification` | Comments, notifications, live messages |
| `jobs`, `integration`, `worker` | Outbox, QueueForge client, task handlers |
| `call` | Call state machine and WebRTC signaling |
| `analytics` | Dashboard numbers |

## How an upload works

```mermaid
sequenceDiagram
  participant B as Browser
  participant A as API
  participant S as Storage
  participant W as Worker
  B->>A: POST /uploads (name, size, Idempotency-Key)
  A->>A: reserve quota
  loop parts of 8 MiB, three at a time
    B->>A: PUT part with its SHA-256
    A->>A: verify checksum
    A->>S: UploadPart
  end
  B->>A: POST /complete
  A->>S: CompleteMultipartUpload
  A->>A: one transaction: version, quota, outbox event
  W->>S: read back, compare every part, scan for malware
  W->>W: make the version available
```

The server's list of received parts is the only record of progress. After a pause, a lost connection or a reload, the browser asks for that list and sends the rest. A new version stays in quarantine until both checks have passed; until then the previous version is what people see and download.

If the process stops between `CompleteMultipartUpload` and the database transaction, the session remains in `FINALIZING`. When its lease has expired, a clean-up run looks for the finished object and completes the session.

## Data model

```mermaid
erDiagram
  users ||--|| user_profiles : has
  users ||--o{ refresh_tokens : "signs in with"
  users ||--o{ password_reset_tokens : requests
  users ||--o{ workspace_members : is
  workspaces ||--o{ workspace_members : has
  workspaces ||--o{ workspace_invitations : sends
  workspaces ||--|| storage_quotas : "is limited by"
  workspaces ||--o{ file_entries : contains
  file_entries ||--o{ file_entries : "is parent of"
  file_entries ||--o{ file_versions : has
  file_versions }o--|| storage_objects : "stored as"
  file_versions ||--o{ file_previews : has
  file_entries ||--o| file_search_index : "found by"
  file_entries ||--o{ file_permissions : "shared by"
  file_entries ||--o{ share_links : "published by"
  file_entries ||--o{ file_comments : has
  users ||--o{ file_favourites : marks
  users ||--o{ upload_sessions : starts
  upload_sessions ||--o{ upload_parts : receives
  users ||--o{ notifications : gets
  users ||--o{ calls : "takes part in"
  calls ||--o{ call_events : records
  calls ||--o{ active_call_participants : occupies
```

`background_job_refs`, `outbox_events`, `processed_events`, `file_activity` and `audit_logs` refer to other rows only by ID, so history remains when a file is deleted. `file_search_index` and `active_call_participants` were added to the planned schema: the first holds extracted text, the second guarantees that a person is in at most one call.

Rules the database enforces itself:

- `used + reserved <= limit` for every workspace
- one file or folder per name (ignoring case) in a folder, one root per workspace
- a parent folder, and the current version, belong to the same workspace and file
- one personal workspace per person, one owner per workspace
- one active call per person
- one row per idempotency key for uploads and background jobs

## Calls

```mermaid
stateDiagram-v2
  [*] --> INITIATED
  INITIATED --> RINGING
  INITIATED --> MISSED: receiver offline
  RINGING --> CONNECTING: accept
  RINGING --> REJECTED
  RINGING --> CANCELLED
  RINGING --> MISSED: 30 s
  CONNECTING --> CONNECTED: media flows
  CONNECTING --> FAILED: 30 s
  CONNECTED --> RECONNECTING: path lost
  RECONNECTING --> CONNECTED
  RECONNECTING --> FAILED: 30 s
  CONNECTED --> ENDED
```

The server owns this state. Browsers exchange offers, answers and ICE candidates through it, but audio and video go directly between them, or through TURN. Only the caller makes offers, also when a connection is repaired, so two offers never collide. Redis carries live messages between API processes.

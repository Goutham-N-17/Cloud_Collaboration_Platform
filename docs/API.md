# API

The full description of requests and responses is generated from the code: start the backend and open `/swagger-ui.html`, or read [openapi.json](openapi.json). It is switched off in the Docker installation (`COLLAB_API_DOCS`).

## Conventions

- Base path `/api/v1`, JSON, UTC timestamps, UUIDs.
- `Authorization: Bearer <access token>`. The token is valid for 10 minutes; `POST /auth/refresh` renews it with the `collab_refresh` cookie and the header `X-Requested-With: collab`.
- Something you may not see answers 404, like something that does not exist. Something you see but may not change answers 403.
- `X-Correlation-Id` is accepted, returned, logged and passed on to background jobs.
- Rename and move need the `rowVersion` you last saw as `expectedVersion`. If somebody was faster, the answer is 409.

Errors always have this form:

```json
{ "code": "QUOTA_EXCEEDED", "message": "There is not enough storage left in this workspace", "correlationId": "…", "fieldErrors": { "name": "must not be blank" } }
```

## Endpoints

| Area | Endpoints |
|---|---|
| Account | `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout`, `/auth/password/forgot`, `/auth/password/reset`; `GET /auth/sessions`, `DELETE /auth/sessions/{id}`; `GET`, `PATCH /users/me`; `PUT`, `DELETE /users/me/avatar` (an image of at most 512 KB and 1024 pixels); `GET /users/{id}/avatar`; `GET /users/search?q=` |
| Workspaces | `GET`, `POST /workspaces`; `GET`, `PATCH /workspaces/{id}`; `/workspaces/{id}/members`, `/invitations`, `/activity`; `GET /invitations`, `POST /invitations/{id}/accept`, `/reject` |
| Browse | `GET /workspaces/{id}/files?parentId=&sort=&descending=&type=&cursor=&limit=`; `GET /files/recent`, `/files/favourites`, `/files/shared-with-me`; `GET /files/search?q=&workspaceId=&folderId=&type=&owner=&modifiedAfter=&modifiedBefore=` |
| Items | `POST /workspaces/{id}/folders`; `GET`, `PATCH`, `DELETE /files/{id}`; `POST /files/{id}/move`, `/copy`; `PUT`, `DELETE /files/{id}/favourite`; `GET /files/{id}/activity` |
| Content | `GET /files/{id}/download` (supports `Range`); `POST /files/{id}/download-url`; `GET /files/{id}/preview`, `/preview/content`, `/thumbnail` |
| Versions, recycle bin | `GET /files/{id}/versions`; `POST /files/{id}/versions/{versionId}/restore`, `/download-url`; `GET /workspaces/{id}/trash`; `POST /trash/{id}/restore`; `DELETE /trash/{id}` |
| Uploads | `POST /uploads` with `Idempotency-Key`; `GET`, `DELETE /uploads/{id}`; `PUT /uploads/{id}/parts/{n}` with `X-Checksum-Sha256`; `POST /uploads/{id}/complete` |
| Sharing | `/files/{id}/permissions`, `/files/{id}/share-links`, `DELETE /share-links/{id}`; without an account: `POST /shared/access`, `GET /shared/folders/{id}`, `POST /shared/files/{id}/download-url` with `X-Link-Access` |
| Comments | `/files/{id}/comments` |
| Calls | `POST /calls`; `POST /calls/{id}/accept`, `/reject`, `/cancel`, `/end`; `GET /calls/history`, `/calls/active`, `/calls/{id}`, `/calls/presence/{userId}`, `/calls/ice-servers`; `POST /calls/socket-ticket` |
| Other | `GET /notifications`, `PATCH /notifications/{id}/read`, `POST /notifications/read-all`; `GET /analytics/storage`, `/activity`, `/jobs`, `/calls`; `GET /jobs/{id}` |

`type` is one of `folder`, `document`, `image`, `video`, `audio`, `pdf` and `text`.

## WebSocket

1. `POST /calls/socket-ticket` returns a ticket that works once.
2. Open `/ws?ticket=…` from the site's own origin. The connection ends after at most one hour; the browser then gets a new ticket.

Messages from the browser:

```json
{ "v": 1, "type": "SDP_OFFER", "callId": "…", "eventId": "…", "negotiation": 1, "payload": { "sdp": "…" } }
```

| Type | Payload | Meaning |
|---|---|---|
| `PING` | | Every 15 s; answered with `PONG` and keeps the person online |
| `SDP_OFFER`, `SDP_ANSWER` | `sdp` | Passed to the other participant |
| `ICE_CANDIDATE` | `candidate` | Passed to the other participant |
| `CONNECTION_STATE` | `connected` | Whether media flows for this side |

Messages from the server are `{ "v": 1, "type": …, "payload": … }` with the types `PONG`, `ERROR`, `NOTIFICATION`, `CALL_INCOMING`, `CALL_STATE` (the whole call) and the passed-on signals. Signals are accepted only from participants of a call that has been accepted. `negotiation` grows with every offer; anything with an older number is ignored.

## Internal endpoint

`POST /internal/v1/tasks/{id}` with `X-Internal-Token` runs one background task on a worker. The edge proxy never routes it. 200 means done, 422 failed for good, 503 try again.

# Decisions

Each entry gives the decision, the reason, and the price.

1. **Modular monolith with two roles.** API and worker are the same program. One build and one schema keep a one-person project manageable. The price: both roles are released together.
2. **Uploads pass through the backend, not through presigned URLs.** The backend verifies the SHA-256 of each part, the storage stays unreachable from outside, and the browser needs no storage address. The price: upload bandwidth goes through the API.
3. **JPA for simple entities, SQL for contested ones.** Users, profiles and comments use JPA. Uploads, quotas, files, jobs and calls use plain SQL, because their correctness depends on the exact lock and the exact `UPDATE … WHERE`.
4. **Transactional outbox.** A file change and the request for its background work are committed together. A separate publisher submits it with an idempotency key, so a crash can cause a repeated submission but never a lost one.
5. **At-least-once delivery, one effect.** Handlers may run again. Each result is applied in a transaction that first checks whether it was applied before.
6. **QueueForge gets one generic job type.** Its catalogue is fixed in code and rejects unknown types. A small patch, applied only while building images, adds `COLLAB_TASK`, whose worker calls ours with a task ID. The QueueForge repository is not changed, and no file bytes or credentials enter the queue. The price: the patch has to be checked when QueueForge changes.
7. **The web tier runs on CloudForge, the rest beside it.** CloudForge starts one container without environment variables, secrets or volumes, limits bodies to 1 MiB by default, and its gateway does not pass WebSocket upgrades. The static web image needs none of these; the backend needs all of them.
8. **The highest permission wins.** Access is the maximum of workspace role, direct grant and grants on parent folders. There are no deny rules, because people cannot predict the outcome of mixing both.
9. **Every stored version counts against the quota.** Copies and restored versions share the stored object but are charged in full. This is easy to explain, and nobody's usage changes when somebody else deletes a file.
10. **Quarantine before availability.** A new version replaces the current one only after the integrity and malware checks. People may wait a moment; nobody downloads an unchecked file.
11. **Short access tokens in memory, refresh token in an HttpOnly cookie.** Script injection cannot read the long-lived token. Using an old refresh token again ends the session. The price: an access token stays valid for up to 10 minutes after a sign-out elsewhere.
12. **Tickets for downloads and the WebSocket.** Browsers cannot add a header to either. The URLs carry a short-lived ticket instead of the access token, and every use checks the permission again.
13. **Calls only between members of a common team.** Otherwise anybody who knows a username could ring a stranger.
14. **PostgreSQL full-text search.** It needs no further service and is filtered by the same permissions in the same query. The price: no typo tolerance and no word stems.
15. **versitygw as local S3 storage.** The MinIO images are no longer published on Docker Hub. The code uses only standard S3 calls, so any S3 service can replace it.

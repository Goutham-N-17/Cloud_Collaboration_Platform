# Reading guide

A path through the code for somebody who knows Java and is new to this kind of system. Each step has a file, the idea in it, and a question to test yourself.

1. **A request from start to end.** `workspace/WorkspaceController` → `WorkspaceService`. The controller translates HTTP, the service holds the rules, `@Transactional` makes the changes of one method succeed or fail together. *What does the user see if the second SQL statement of a method fails?*
2. **Who are you?** `auth/SessionService`, `security/TokenService`. A short token proves who you are without a database query; a long one is exchanged for it. *Why does using an old refresh token end the session?*
3. **What may you do?** `sharing/AccessService`. One recursive query finds grants on all parent folders. *Why does a stranger get 404 and not 403?*
4. **Two people at the same time.** `workspace/QuotaService`. The condition is inside the `UPDATE`, so two uploads cannot both take the last free bytes. *What would go wrong with “read, check in Java, write”?*
5. **Large files.** `upload/UploadService` and `frontend/src/services/uploads.ts`. Read them side by side. *Which three things make it safe to press “complete” twice?*
6. **Work for later.** `jobs/JobService`, `OutboxPublisher`, `worker/TaskExecutor`. *Why is the event written to our own database first and not sent to the queue directly?*
7. **State machines.** `call/CallStatus` and `CallService`. *What prevents a person from being in two calls, even with two servers?*
8. **WebRTC.** `frontend/src/services/callEngine.ts`. *Why does only the caller make offers? When is TURN needed?*
9. **Tests as documentation.** Start with `UploadIT.anUploadLostBetweenStorageAndDatabaseIsRecovered` and `CallIT.aCompleteCall`.

Good exercises: verify e-mail addresses at registration; add a “download folder as ZIP” endpoint; let owners set an expiry date on a grant. Each touches a migration, a service, a test and a page.

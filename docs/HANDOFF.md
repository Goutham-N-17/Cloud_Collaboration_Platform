# Handoff

## State

All fifteen phases of the plan are implemented. [Testing](TESTING.md) lists what was verified and how.

## Differences from the plan

| Plan | Built | Reason |
|---|---|---|
| Upload straight to the storage | Parts pass through the API | [Decision 2](DECISIONS.md) |
| Own handlers inside QueueForge | One generic job type, added by a patch | [Decision 6](DECISIONS.md) |
| The platform on CloudForge | The web tier on CloudForge, the rest beside it | [Decision 7](DECISIONS.md) |
| 26 tables | 28: plus `file_search_index` and `active_call_participants` | Text search, and one call per person |

## Known limits

- Two API processes and two workers were tested, on one machine. PostgreSQL, Redis and the object storage run once each.
- Everybody who is signed in can load the profile picture of a person whose ID they know.
- Calls are between two people. There is no recording and no screen sharing.
- Search finds whole words in contents and parts of names. It does not correct typing errors. It follows a new or restored version after a few seconds.
- Previews exist for images, PDF (first page) and text. Office documents are searchable but have no preview.
- A folder cannot be uploaded or downloaded as a whole.
- See also the gaps in [Security](SECURITY.md).

## Next steps

1. Verify e-mail addresses.
2. Put a TLS proxy in front, and use a public TURN address.
3. Move PostgreSQL and the object storage to services with their own backups.
4. Measure on several machines, and with many calls at once.
5. Offer COLLAB_TASK to QueueForge as a regular extension point, so that the patch can go.

# Testing

## How to run it

| What | Command | Needs |
|---|---|---|
| Backend | `cd backend && ./mvnw verify` | Docker |
| Frontend | `cd frontend && npm run lint && npm run typecheck && npm test && npm run build` | Node 22 |
| Browser | `cd frontend && npm run e2e` | The running installation |
| Installation | `deployment/scripts/smoke.sh` | The running installation |
| Backup | `deployment/scripts/backup.sh backups/x`, then `restore.sh backups/x --yes` | The running installation; replaces its data |
| QueueForge | `deployment/queueforge/verify.sh` | `queueforge/up.sh` before it |

The backend tests start real PostgreSQL, Redis and S3 storage in containers. The browser tests use Chromium with a simulated camera.

## Automatic tests

| Suite | Tests | Covers |
|---|--:|---|
| `AccountIT` | 12 | Registration, login, rotation and reuse of refresh tokens, password reset, limits, profile picture |
| `WorkspaceIT` | 6 | Roles, invitations, removal, ownership transfer |
| `FileIT` | 12 | Folders, move, copy, lost updates, versions, recycle bin, downloads and their headers |
| `UploadIT` | 13 | 100 MB upload with an interruption, damaged parts, repeated and competing requests, many uploads at once, quota, recovery, expiry |
| `SharingIT` | 8 | Permission matrix, inheritance, revocation, public links |
| `ProcessingIT` | 12 | Previews, text search, broken files, malware, damaged storage, repeated deliveries, checks that gave up and start again, counters |
| `CallIT` | 9 | Call states, busy, missed and simultaneous calls, signalling between participants only, TURN credentials |
| Unit tests | 20 | Call states, access rules, file names, QueueForge client |
| **Backend** | **92** | |
| Frontend unit tests | 10 | Formats, API client, uploads with pause and retry |
| Browser tests | 12 | See below |

The browser tests do what people do: organise files, restore a version, search; interrupt a 40 MB upload and compare the download byte by byte; block malware; show previews; share, revoke and open a public link; work as a team; change a profile picture; use only the keyboard and a phone-sized screen; call directly and through the TURN relay, with pictures arriving on both sides; decline, and reconnect after a lost connection.

## Checked by hand with scripts, 29 to 31 December 2026

| Check | Result |
|---|---|
| Deploy two versions, then roll back | Passed |
| Backup, damage database and storage, restore | Rows and objects identical; an upload that was half finished at the backup could be completed |
| Jobs through QueueForge | Passed: normal files, a broken PDF with its reason, malware, QueueForge stopped during an upload, our worker stopped |
| Web tier on CloudForge | Passed: 750 of 750 requests answered during two updates and one update with a broken version, which was refused |
| ClamAV instead of the built-in scanner | Passed: a clean file, the EICAR test file, and a file uploaded while ClamAV was stopped, which was checked after its return |
| All 12 browser tests against two API processes and two workers | Passed |
| One API process and one worker killed while people read and upload | Passed: 3643 reads and 308 uploads without an error, the slowest took 4.4 s; every file was checked |
| Metrics and alert rules in Prometheus | API and worker are read, all three rules load; no alert was provoked |
| Image scan with grype, fixable critical findings | None in both images |

All of it ran on one laptop with WSL 2 and 8 GB of memory for Linux.

## Speed, 31 December 2026

Measured with `deployment/scripts/measure.mjs`, after a warm-up run. The same laptop (12 processor threads, 8 GB for Linux) ran the client, the platform and Prometheus, so these numbers compare versions with each other. They do not promise anything about a server.

| | 1 API, 1 worker | 2 APIs, 2 workers |
|---|--:|--:|
| 240 small files from 8 people, uploaded and checked | 26 files/s | 25 files/s |
| Lists of a folder with 30 files, 32 readers | 561 requests/s | 662 requests/s |
| … median, 95%, 99% of the answers | 53, 97, 125 ms | 45, 86, 110 ms |
| 8 uploads of 64 MB at once, together | 126 MB/s | 97 MB/s |
| Live messages that arrived in 40 tabs | 600 of 600 | 600 of 600 |
| … median, 95% from the click | 39, 73 ms | 67, 279 ms |
| Most memory per API process, per worker | 552, 462 MiB | 561, 472 MiB |

A second copy hardly helps here, because all of them share one processor and one disk. It does keep the site usable when one process stops, as the table above shows. Upload speed varied between 97 and 187 MB/s from run to run.

Measuring led to three repairs:

- The outbox paused after every 20 jobs, even with hundreds waiting. Without the pause: 25 instead of 11 files/s.
- Folder lists spent half of the processor time on hidden exceptions while columns were matched by name. Without them: 561 instead of 320 requests/s.
- One person's uploads could block each other in the database when one started while another finished, and one was refused. `UploadIT` now covers this.

## The pipeline

Every pull request runs: secret check, backend tests, frontend checks with `npm audit`, a deployment from nothing, the image scan, the browser tests, and a backup with restore. The QueueForge and CloudForge checks are not part of it, because they need the other repositories.

## Not tested

- Load from hundreds of people, and many calls at once
- Several machines
- Calls over the internet, and behind a strict company network
- Firefox and Safari
- Amazon S3; only an S3-compatible server was used
- Screen readers; the keyboard and the labels were tested

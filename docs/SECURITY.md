# Security

## Permission matrix

| Action on a file | Viewer | Commenter | Editor | Owner |
|---|:-:|:-:|:-:|:-:|
| See, download, preview, versions, activity | ✓ | ✓ | ✓ | ✓ |
| Comment | | ✓ | ✓ | ✓ |
| Rename, new version, restore a version | | | ✓ | ✓ |
| Add to, move out of or delete from a folder | | | on the folder | ✓ |
| Share, public links, delete for good | | | | ✓ |

Workspace owners and administrators are owners of all its files. Other members have the level of their role, and are owners of what they created while they are editors. A guest of a shared file has the granted level only.

| Action in a workspace | Viewer, Commenter | Editor | Administrator | Owner |
|---|:-:|:-:|:-:|:-:|
| See files, members and activity | ✓ | ✓ | ✓ | ✓ |
| Recycle bin | | ✓ | ✓ | ✓ |
| Invite, change roles, remove members | | | except administrators | ✓ |
| Transfer ownership | | | | ✓ |

`AccessService` is the only code that answers these questions. `SharingIT` checks the matrix through the API.

## Threats and answers

| Threat | Answer |
|---|---|
| Guessing passwords | bcrypt, limits per account and per address, same answer for an unknown account |
| Stolen refresh token | Rotated at each use and stored as a hash; reuse ends the session |
| Cross-site requests | `SameSite=Strict` cookie, required header, bearer token for everything else |
| Script injection | React escapes, strict content security policy, user files are never served as pages, SVG and HTML only as downloads |
| Reading other people's files by ID | Permission check in every request, 404 instead of 403 |
| Access after revocation | Tickets, link sessions, search, favourites and lists check the current permission |
| Leaked public link | 256-bit token stored as a hash, expiry at most 90 days, optional password, revocable; the token is behind `#` and never in a log |
| Damaged or replaced content | SHA-256 per part, compared again with what the storage returns |
| Malware | Quarantine until the scan has passed; blocked files cannot be opened |
| Hostile documents | Parsed only on the worker, with limits for size, pages, pixels and time |
| Hidden data in profile pictures | Only the pixels are kept, in a new PNG file; size and dimensions are checked before decoding |
| Filling the storage | Quota reserved before the first byte, limit of open uploads |
| WebSocket abuse | One-time ticket, origin check, size and rate limits, participants only |
| TURN abuse | Credentials expire after two hours; the relay may reach only itself |
| Forged background jobs | Internal token, endpoint not routed by the proxy; QueueForge knows only IDs |
| Leaked secrets | Generated into an ignored `.env`; none in the repository, the logs or the queue |

## What is not covered

- E-mail addresses are not verified. An invitation is bound to an address, so somebody who registers an address first can accept it. Add verification before opening registration to the public.
- There is no second factor and no encryption with keys held by users.
- The `signature` scanner finds only the EICAR test file. Use `SCANNER=clamav` for real scanning.
- The connections between the containers are not encrypted. They run on internal Docker networks on one machine.
- TLS is not included. Put a proxy with a certificate in front of the edge, and set `SECURE_COOKIES=true`.

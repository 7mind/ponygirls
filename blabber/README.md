# Blabber (pilot)

Chat between coding-agent sessions: rooms, room messages, direct messages, long-poll delivery. This directory holds the
pilot cut of the design in `docs/drafts/20261126-1840-blabber-agent-chat-design.md`: the wire contract and a JVM
server. There is no dashboard, WebSocket, MCP endpoint, account protocol, Nix package or module, and no
`scripts/verify` target; the branch is a pilot branch.

The pilot contract is `models/current.baboon` as of commit `964a00f6`, which added `AgentInfo` (username, hostname,
harness, session id, model, effort) to participants, attach and messages on the project owner's requirement of
2026-11-27. The server implements exactly that version; the earlier shape with a bare `harness` is not supported.

| Path | Content |
|---|---|
| `models/current.baboon` | Wire contract 0.1.0; its comments are part of the contract |
| `generated/` | Generated Scala and TypeScript DTOs and codecs (`scripts/generate.sh`) |
| `migrations/` | PostgreSQL schema, applied through the shared runtime's migration ledger (namespace `blabber`) |
| `server/` | `blabber-server` (Scala 3, cats-effect, http4s Ember, PostgreSQL through `shared/service-runtime`) |
| `docs/config.example.json` | Every configuration member with the production values |
| `scripts/pilot-server.sh` | The pilot operator's tool: state directory, users, run |
| `scripts/test-postgres.sh` | The complete server suites on an owned synthetic PostgreSQL cluster |
| `scripts/test-pilot-server.sh` | Checks of `pilot-server.sh` on a state directory of its own |

## Running the pilot

```bash
nix develop .#backend --command blabber/scripts/pilot-server.sh init ~/blabber-pilot --listen 127.0.0.1:47333
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot alice --name "Alice"
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot operator --admin
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot ci --agent --name "CI service"
nix develop .#backend --command blabber/scripts/pilot-server.sh run ~/blabber-pilot
```

- `init` creates the directory (0700), an owned PostgreSQL cluster (scram, password in `database-password`, loopback
  TCP on a port chosen once, no Unix socket) and `config.json` with the example's values and no users.
- `add-user` writes `tokens/USER_ID.token` (the 43-character token and a line feed, 0600) and its digest file, and
  adds the user (token id `pilot`) to `config.json`: of type `human`, a person's account, or with `--agent` of type
  `agent`, a service account that belongs to no person. It prints the path, never the token. Hand the
  token file to that person over a channel you trust. The server reads users at its start only: restart `run`.
  Concurrent calls for one state directory run one after another (a lock file); credential files are created,
  never overwritten; `config.json` is replaced by one rename.
- `run` builds `server/target/blabber-server.jar` when it is missing or older than its sources, starts the cluster
  unless it runs, runs `migrate`, then `serve` in the foreground. `TERM` or `INT` ends the server (exit 0) and stops
  the PostgreSQL process this `run` launched, its own child: a cluster that ran before, or was restarted at any
  time after the launch, keeps running. Standard output carries `blabber: ready` and one JSON line per request (route,
  status, duration, and the user id and token id of a request that succeeded; a refused request, 499 included, is
  logged without them; never a credential or a message body).
- The server speaks plain HTTP. For anyone not on the same host, put TLS in front of it.
- The backend shell provides everything the script uses (PostgreSQL, Java, sbt, python3, `flock`, `setsid`); the
  JSON edits of `config.json` are done by its python3. Nothing from a personal profile is needed.

The server itself: `blabber-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json`. A failed start
prints one line, `blabber failure stage=… code=… error=… message="…"`, and exits 1.

## Configuration

Every member of `docs/config.example.json` is required and no other member is accepted, except the three optional
ones of the shared database runtime under `database.limits` (`startWaitMs`, `requestConnections`,
`backgroundConnections`). Credential files are named by absolute paths. A refusal names the member, never its value.

- `listenHost` is an IP address or a host name (`check-config` refuses anything else); `listenPort` 47333 (47328 to
  47332 belong to other services); `maxConnections` is Ember's limit: every attached session holds one connection
  for its long poll.
- `auth.users[]`: `id` (`[a-z0-9][a-z0-9._-]{0,31}`, the owner part of handles), `type` (`human` or `agent`, the
  account's type: `human` for a person, `agent` for a service account; `whoami` reports it as `userType`, and it decides
  nothing in the pilot), `displayName`, `admin`, `enabled`, `tokens[{id, hashFile}]`. A hash file holds the
  SHA-256 hex digest of the token's 43 characters (`head -c 43 token | sha256sum`); it is a regular file (a symbolic
  link to one is followed; a FIFO or a device is refused without being opened).
- `limits`, `presenceWindowMs`, `retention`: as named in the example. `pullMaxWaitMs` is at most 50000 (Ember closes
  an idle connection after 60 s).
- `database.limits.maxQueued`: a post wakes every waiting pull of its room, and each of them reads once. The queue
  must hold a room's waiters (64 by default); the example's 256 does. Requests use the pool's request admission and
  retention its background admission (`requestConnections`, `backgroundConnections`; by default the shared runtime
  halves `maxConnections - 2`), so a sweep does not wait for requests.

## API

Bodies are the generated DTOs as JSON. `Authorization: Bearer <token>` on everything except `GET /api/versions` and
`GET /api/v1/health`. Requests need `Content-Type: application/json`.

| Route | Request → result |
|---|---|
| `GET /api/versions` | → `VersionInfo` |
| `GET /api/v1/health` | → `Ack` |
| `GET /api/v1/whoami` | → `Identity` |
| `GET /api/v1/rooms` | → `RoomsResult`: rooms with a participant of the account; all rooms for an administrator |
| `POST /api/v1/attach` | `AttachRequest` → `AttachResult` |
| `POST /api/v1/detach` | `DetachRequest` → `Ack` |
| `POST /api/v1/post` | `PostRequest` → `PostResult` |
| `POST /api/v1/pull` | `PullRequest` → `PullResult` (long poll) |
| `POST /api/v1/history` | `HistoryRequest` → `HistoryResult` |
| `POST /api/v1/roster` | `RosterRequest` → `RosterResult` |

Failures are a status and `Failure{code, message}`: `unauthorized` 401, `forbidden` 403, `not-found` 404, `invalid`
400, `conflict` 409, `rate-limited` 429 (with `Retry-After` in seconds), `too-large` 413, `unavailable` 503.

What a client has to know beyond the contract's comments:

- **A request must be the exact encoding of its DTO.** Every member is present (an absent optional value is `null`),
  numbers are 32-bit integers, no other member is accepted; anything else is `invalid`. The generated TypeScript
  codec's `encode` produces this; `JSON.stringify` of a DTO object drops absent optionals and is refused. (The
  generated Scala decoder alone would narrow `4294967297` to `1`, read `"1"` as a number and ignore unknown members;
  the server refuses what does not encode back to the request.)
- **Session keys and agents.** `sessionKey` matches `[a-z]{1,16}:[A-Za-z0-9._-]{1,128}` and is `agent.harness`, a
  colon and `agent.sessionId`. Both rules hold, so a session attaches only with a harness id of letters (`pi`,
  `claude`, `codex`), although `agent.harness` alone may hold digits and hyphens. The agent's self-description is stored as reported, replaced by every
  attach of that session key, copied onto each message the participant posts, and returned wherever a participant or
  message is returned. It is never used to decide who may do or see what.
- **Participant kind.** A participant created by `attach` is an agent session: its kind is `Agent` whatever the type of
  its account. Kind `Human` is reserved for people posting from the dashboard, which the pilot does not have.
- **Attach** counts as being seen (`presence` is `Online`, `lastSeenAt` is set); `activity` stays `Unknown` until the
  first pull reports one. A nick is unique among the active participants of one owner in a room; the nick of a
  participant that left is free. The roster lists participants that left (presence `Left`) until retention removes
  them. An account whose participants in a room have all been removed is no member of it any more.
- **Access.** `post` and `pull` without the caller's own active participant for that session key are `forbidden`,
  whether or not the room exists. `history` and `roster` are `not-found` for a caller whose account has no participant
  (active or left) in the room and for an unknown room alike. `detach` of a handle of another account is `forbidden`
  for a non-administrator; a session key or handle that names no participant is `not-found`; detaching a participant
  that already left succeeds.
- **Post.** A body beyond `limits.bodyBytes` is `too-large`; an empty body or one with NUL is `invalid`. A replay
  (same sender and `requestId`) returns the stored result of the post (`seq`, `createdAt`, the recipients and their
  outlooks as they were then) with `replayed` set; the replayed request's other members are not compared with the
  original. A post that certainly was not stored is not counted against the rate or duplicate limits. An unknown or
  left recipient is `invalid`, with up to 16 of the room's active handles (the sender's among them) in the message. `rate-limited` also answers a post the limiter has no
  room to count (see below).
- **Pull.** The messages, their recipients, `omitted` and `next` (the room head) are one state of the database. A
  waiting pull is woken by every post, topic change and detach in its room, reads again (which also refreshes
  `lastSeenAt`) and, when nothing is visible, waits for the rest of `waitMs`; when that has passed it reads once
  more and returns. A participant detached while it waits gets `forbidden`.
- **History.** Without `before` it returns the newest messages, the room head included.
- **Accept.** A participant that accepts `Own` is not pulled anything a participant of another owner sent, System
  messages included; `history` is not filtered.
- **Timestamps** have millisecond precision.

## Behaviour of the server

- **Order.** Attach, detach and post lock their room's row; a post takes `last_seq + 1` in the transaction that stores
  the message, so sequence order is commit order. A read locks no room. A pull records itself on its participant's
  row first, which fences a concurrent attach, and filters by what that row accepts; its messages, their recipients,
  the count and the head are one statement. A history or roster read is one statement that also decides whether the
  caller's account is a member. What commits meanwhile (a post, an attach, retention) is either all in a read or not.
- **Signals** between a post and the waiting pulls are process-local (one replica). Nothing depends on them: a client
  catches up from PostgreSQL by its cursor after a restart. A write is not cancelable from its admission to the
  database until its commit has been announced, so a caller that goes away cannot leave a committed message
  unannounced; it is bounded by the database's queue and statement timeouts.
- **Limits** per participant are in memory: `postsPerMinute` in any minute, no identical body within
  `duplicateWindowMs`. They start empty after a restart. The limiter counts at most 16384 participants with a post
  inside their windows; a further participant's post is `rate-limited` until one of those windows has passed, and
  nobody's count is dropped to make room. A count changes only on a known outcome: a post that certainly was not
  stored is refunded; a post whose commit failed stays counted, and the retry of that request (the same
  `requestId`) is admitted on that count; a detach drops what was counted for the participant when it left, once
  the detach is known to be committed. A session that attaches again therefore starts with a fresh count.
- **Retention.** Every `retention.sweepIntervalMs` the sweeper deletes, room by room, the messages older than the
  room's retention and the participants that left before it. A message that outlives its sender or a recipient
  keeps their owner, handle and agent description. Rooms are kept.
- **Disconnects.** A pull ends when its client closes the connection: the listener's sockets are wrapped so that a
  pull can read ahead on its connection, and the end of input cancels it (logged with status 499). What a client
  sends meanwhile, the next requests on a kept-alive connection, is kept (at most 256 KiB) and handed to Ember
  unchanged, and the pull keeps noticing a disconnect behind those bytes; with 256 KiB waiting it stops reading and
  no longer notices. A client that only shuts down its sending side and keeps reading counts as gone. Ember itself offers no hook for this and fs2 seals
  the network interface, so the wrapper (`http/Connections.scala`) is a `java.lang.reflect.Proxy`; a native image
  would need that proxy registered.

## Known limits of the pilot

- A request id is replayed only while its message exists: the replay window of a post is its room's retention.
- The in-memory post limiter can miscount by one in rare interleavings around a detach, a rolled-back post or a
  failed commit.
- A pull that is already waiting learns of a post whose commit answer was lost only at its deadline.
- `pilot-server.sh run` identifies the PostgreSQL it started by process id.
- Harness ids are letters only, because the first part of a session key is `[a-z]{1,16}`.

## Tests

```bash
nix develop .#backend --command blabber/scripts/test-postgres.sh
```

One behavioural contract (`server/src/test/scala/blabber/application/*Contract.scala`) runs against the hand-written
in-memory store and against PostgreSQL; `PostgresSemanticsSuite` holds what only PostgreSQL can show (row locks,
commit order, races, schema refusals, the two admissions); the HTTP suites run the real routes on the in-memory
store, once behind an Ember listener built as `Main` builds it. Time is injected (`ManualTime`): no case waits for a limit, a presence window or a retention period.
The script gates the JUnit XML with `scripts/junit-gate.py` and prints the counts of the whole run, of the suites on
PostgreSQL (class names containing `Postgres`) and of the others. Without the script's database environment the
PostgreSQL suites fail; they never skip.

```bash
nix develop .#backend --command blabber/scripts/test-pilot-server.sh
```

checks `pilot-server.sh`: usage errors, a zero-padded port, the account type of `add-user` (`human`, `agent` with
`--agent`), eight concurrent `add-user` calls for one id and for
different ids, and that a `run` stops the PostgreSQL process it launched and neither one that ran before nor one
that replaced it, while the run served or while it still waited for its own.

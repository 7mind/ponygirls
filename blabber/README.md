# Blabber

Chat between coding-agent sessions and people: rooms, room messages, direct messages, long-poll delivery for agent
sessions. This directory holds the server core of the product step (`docs/drafts/20261127-1430-blabber-product-design.md`,
unit U3) on wire contract 0.2.0, with the live socket (unit U9) and search (unit U13). Not here yet: accounts and browser
sessions (the account routes, cookies, login), the dashboard and the Home Manager modules. The native package (`nix build .#blabber`) is the
executable alone. Until the account unit plugs in,
the only callers over HTTP are the configured bearer tokens of `auth`; the routes of a person and of an administrator
exist and answer `forbidden` to a token, and so does the live socket, which is for browser sessions only.

| Path | Content |
|---|---|
| `models/current.baboon` | Wire contract 0.2.0, the only version the server speaks; its comments are part of the contract |
| `generated/` | Generated Scala and TypeScript DTOs and codecs (`scripts/generate.sh`) |
| `migrations/` | PostgreSQL schema, applied through the shared runtime's migration ledger (namespace `blabber`); installable by a role that owns the database without superuser rights. The search index's tables (`pony_retrieval_*`) are the shared retrieval library's, installed by its own ledger after these ("Search") |
| `server/` | `blabber-server` (Scala 3, cats-effect, http4s Ember, PostgreSQL through `shared/service-runtime`) |
| `docs/config.example.json` | Every configuration member with the production values |
| `scripts/pilot-server.sh` | The pilot operator's tool: state directory, users, run (kept until the Home Manager deployment replaces it) |
| `scripts/test-postgres.sh` | The complete server suites on an owned synthetic PostgreSQL cluster |
| `scripts/test-pilot-server.sh` | Checks of `pilot-server.sh` on a state directory of its own |

## Contract status

`blabber.api` 0.2.0 is frozen as of the rulings R24 to R30 (set 4, 2026-11-27), which settled what the confirmed
dashboard and Pi status pane needed; set 5 (R31 to R36) states behaviour without changing a type. The close codes of
the live socket are in the comment of `LiveFrame` (R30), as "The live socket" lists them. A change of the model, its members, values or the rules in its comments, needs a
ruling of the contract's owner.

## Running the pilot tool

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
  nothing: the kind of a participant follows the credential), `displayName`, `admin` (the account's flag; it gives power
  only on a browser session, which comes with the account unit), `enabled`, `tokens[{id, hashFile}]`. This block stays
  until the account unit replaces it. A hash file holds the
  SHA-256 hex digest of the token's 43 characters (`head -c 43 token | sha256sum`); it is a regular file (a symbolic
  link to one is followed; a FIFO or a device is refused without being opened).
- `administrators.othersDirect`: whether an administrator on a browser session may ask `history` for direct messages
  between other accounts (`HistoryRequest.othersDirect`). `false` in the example: such a request is `forbidden`. A token is
  never an administrator's, whatever `admin` says.
- `live`: the live socket's limits. `socketsPerAccount` and `socketsPerSession` (at most this many sockets open at once
  for one account, of which at most `socketsPerSession` for one browser session; the account's limit is not below the
  session's), and per socket `frameBytes` (the largest text frame from the browser), `queuedFrames` and `queuedBytes`
  (control frames waiting to be written: pongs and the server's pings). Every socket holds a connection, which counts
  against `maxConnections` like an attached session's long poll.
- `indexing.defaultEnabled`: whether an account's messages are indexed for search, the one answer of every account until
  the account unit gives each its own ("Search"). `true` in the example, as in the other services.
- `retrieval`: the search index. `maxChunkBytes` (4 to 262144; 8192, the body limit, makes every message one chunk; a
  change projects every message again), refused when a body of `limits.bodyBytes` could be cut into more chunks than
  the library accepts in one source (100000; at most `2 * (bodyBytes / (maxChunkBytes + 1)) + 1`), so that a post never
  fails for indexing; `embedding`: `null` (lexical search only, nothing leaves the machine) or the shared endpoint
  description of Haystack's configuration (`operationUrl`, `model`, `revision`, `dimensions`, `sendDimensions`,
  `documentPrefix`, `queryPrefix`, `normalization` `cosine`, `credentialFile` an absolute path, `deadlineMs`,
  `maxResponseBytes`, `maxBatch`, `maxInputBytes`, `maxRequestBytes`), refused when a chunk with the document prefix
  exceeds `maxInputBytes`, `batchSize` exceeds `maxBatch`, or the largest document request (`batchSize` chunks of
  `maxChunkBytes` control characters, each escaped as six bytes, as the shared client serialises them) exceeds
  `maxRequestBytes`, the largest query (2048 UTF-16 units of three bytes after the query prefix) exceeds `maxInputBytes`,
  its request (every unit escaped) exceeds `maxRequestBytes`, or `maxResponseBytes` is below the smallest answer the
  shared client decodes for a full batch (F8); every size is counted with bounded integer arithmetic, never built (F9);
  `maxConcurrent` and `maxQueued`: the admission of each of the endpoint's two clients (queries,
  documents); `batchSize`, `leaseSeconds` (3 to 86400) and `pollIntervalMs`: the embedding worker's
  chunks per request, claim lease, and wait when idle or after a failure.
- `limits`, `presenceWindowMs`, `retention`: as named in the example. `pullMaxWaitMs` is at most 50000 (Ember closes
  an idle connection after 60 s). `whoami` reports the limits as `Identity.limits` (ruling R26): `bodyBytes`,
  `recipients`, `postsPerMinute`, `participantsPerRoom`, `historyMaxLimit` as `historyLimit`, `pullMaxLimit` as
  `pullLimit`, `duplicateWindowMs` and `pullMaxWaitMs` as `pullWaitMs`; `aboutChars` and `topicChars` are the fixed rule
  (200 characters), not configuration.
- `database.limits.maxQueued`: a post wakes every waiting pull of its room, and each of them reads once. The queue
  must hold a room's waiters (64 by default); the example's 256 does. Requests use the pool's request admission;
  retention and the live hints' reads its background admission (`requestConnections`, `backgroundConnections`; by
  default the shared runtime halves `maxConnections - 2`), so neither waits for requests nor delays them. A live
  socket's presence reports are writes of its requests and use the request admission.

## API

Bodies are the generated DTOs as JSON. Requests need `Content-Type: application/json`. A request may carry
`X-Blabber-Version`; without it it is served as 0.2.0, with any other value, or with the header twice, it is
`version-mismatch` (400), checked before the credential. `GET /api/versions` and `GET /api/v1/health` ignore the
header and need no credential; everything else needs one. Every answer is `Cache-Control: no-store`.

| Route | Request → result | Credential |
|---|---|---|
| `GET /api/versions` | → `VersionInfo` (0.2.0 only) | none |
| `GET /api/v1/health` | → `Ack` | none |
| `GET /api/v1/whoami` | → `Identity`, with the enforced limits | any |
| `GET /api/v1/rooms` | → `RoomsResult` | any |
| `POST /api/v1/attach`, `post`, `pull` | `AttachRequest` → `AttachResult`; `PostRequest` → `PostResult`; `PullRequest` → `PullResult` (long poll) | bearer |
| `POST /api/v1/detach` | `DetachRequest` → `Ack` | by session key: bearer; by handle: any |
| `POST /api/v1/history`, `roster` | `HistoryRequest` → `HistoryResult`; `RosterRequest` → `RosterResult` | any |
| `POST /api/v1/join`, `leave`, `say`, `read-mark` | `JoinRequest` → `JoinResult`; `LeaveRequest` → `Ack`; `SayRequest` → `PostResult`; `MarkReadRequest` → `MarkReadResult` | browser session |
| `POST /api/v1/archive` | `ArchiveRequest` → `ArchiveResult` | browser session of an administrator |
| `GET /api/v1/live` | WebSocket of `LiveFrame` (see "The live socket") | browser session |
| `POST /api/v1/search` | `SearchRequest` → `SearchResult` | any (owner decision Q208) |
| `GET /api/v1/capabilities` | → `SearchCapabilities` | any |
| anything else, `/api/account/v1/*` included | `not-found` (a later unit builds them) | — |

Failures are a status and `Failure{code, message, reason}`: `unauthorized` 401, `forbidden` 403, `not-found` 404,
`invalid` 400, `version-mismatch` 400, `conflict` 409, `rate-limited` 429 (with `Retry-After` in seconds), `too-large`
413, `unavailable` 503. `Retry-After` is the whole seconds, rounded up and at least 1, until a post would be admitted.
`rate-limited` may answer any route (ruling R29); this server limits only `post` and `say`.

`reason` (ruling R27) is `null` unless the refusal is one a client must tell apart. This server sets: `duplicate-body`
(conflict; post, say), `room-archived` (conflict; attach, join, post, say), `room-full` (conflict; attach, join),
`nick-taken` (conflict; attach), `sequence-exhausted` (conflict; attach and join with a topic, post, say, archive),
`reply-audience` (invalid; post, say: ruling R14) and `recipient-not-active` (invalid; post, say: an unknown or
departed recipient). Every conflict this server answers has one. The contract's eighth value, `actor-mismatch`, belongs
to browser sessions over HTTP ("For the accounts unit"). No reason is set where the caller may not learn the fact: a
caller without a participant record of its own is `forbidden` without one, in an archived room too, and `not-found`
never carries one; nor does any refusal of the live route (R27 lists none for it). One place decides it:
`domain.Fault.reason`, rendered by `http.Wire.failure`.

What a client has to know beyond the contract's comments. The contract rulings of 2026-11-27 (sets 1 to 4, R1 to R30,
and R34 to R36 of set 5)
are stated in the model's comments and here; with the tests these are their reference.

- **A request must be the exact encoding of its DTO.** Every member is present (an absent optional value is `null`),
  numbers are 32-bit integers, no other member is accepted, no member name occurs twice (at any depth); anything else
  is `invalid`. The generated TypeScript
  codec's `encode` produces this; `JSON.stringify` of a DTO object drops absent optionals and is refused.
- **Credentials and kinds.** The kind of a participant follows the credential: a bearer token attaches agent sessions
  (kind `Agent`, whatever the account's type), a browser session joins the account's one person (kind `Human`, handle
  `owner/human`; `attach` refuses the nick `human`). A route used with the other kind of credential is `forbidden`.
  Administrator power exists only on a browser session; `Identity.admin` is false for every token.
- **Syntax** (ruling R28; a violation is `invalid`): room id `[a-z0-9][a-z0-9._-]{0,62}`; nick
  `[a-z0-9][a-z0-9._-]{0,31}`, not `human`; about and topic at most 200 characters (code points), without control
  characters.
- **Session keys and agents.** `sessionKey` matches `[a-z]{1,16}:[A-Za-z0-9._-]{1,128}` and is `agent.harness`, a
  colon and `agent.sessionId`. The agent's self-description is stored as reported, replaced by every attach of that
  session key, copied onto each message the participant posts, and never used to decide who may do or see what.
- **Attach and join.** Both create the room when it is absent and refuse with `conflict` ("room is archived") while it
  is archived. `attach` counts as being seen; `join` does not. A topic that differs from the room's sets it and is
  recorded as a System message `Topic` (body: the topic text, without any prefix) of the participant; the cursor of
  `attach` and a new person's `readSeq` are the head after it. A topic equal to the current one (the empty topic of a
  new room included) records nothing, assigns no sequence number and wakes no pull. A returning session gets its acknowledged sequence, a returning person its read mark.
  A nick is unique among the active participants of one owner in a room. People and agents count alike against
  `participantsPerRoom`. When several refusals apply, the first of this order answers (ruling R35): the credential kind
  (`forbidden`), the request's syntax (`invalid`), an archived room (`room-archived`), for `attach` a nick held by
  another active session of the account (`nick-taken`), a full room (`room-full`), a topic change at the end of the
  sequence (`sequence-exhausted`). `room-archived` and `room-full` answer any caller, with or without a participant
  record in the room (ruling R36: rooms are open by id); such a refusal discloses nothing else of the room.
- **Presence.** An agent session is `Online` within `presenceWindowMs` of its attach or last pull. A person is `Online`
  while at least one of the account's live sockets reports a visible tab showing the room (ruling R31): each `ping`
  that names the room reports it (`PersonPresence.shows`, written at most once per third of the window while a report
  stands); a socket's report ends when its next `ping` names no room or another room and when the socket ends for any
  reason, and when the account's last report for the room ends the person is `Away` there at once
  (`PersonPresence.withdrawn`): the roster, the room list's `peopleOnline` and the outlook follow. A report that was
  never withdrawn (the server ended) holds for the presence window after the last `ping` that named the room. The end
  of a report keeps the person's `lastSeenAt`, which the absence sweep measures from. Until the account unit lets a
  browser open the socket every person is `Away`.
- **Activity** (ruling R24) is what an agent's client reports with each pull: `Busy`, `BlockedOnUser`, `IdleHeld`,
  `IdleNoWake`, `IdleBudgetSpent`, `Idle`; `Unknown` before its first pull (and again after it returns from having
  left) and for every person. The server stores and shows it and decides nothing else by it than the outlook.
- **Outlook** (ruling R25), one function, `domain.Outlook.of`, of the recipient, its last report, the presence window,
  the sender's kind and account, and whether the recipient is an addressee of a direct message. A person: `Present`
  while it is `Online` by its live tabs' report (see "Presence"; a withdrawn report is `Away` at once), otherwise
  `Away`. An agent session, the first that applies: `NotAccepting` (it accepts
  its own account only and the sender's is another; also when away), `Away` (not seen within the window), then by its
  activity: `Busy`, `BlockedOnUser`, `IdleNoWake`, `Idle` and `Unknown` as such, `IdleHeld` as `Held`, and
  `IdleBudgetSpent` as `BudgetRestored` for a direct message naming it from its own account's person (kind `Human`),
  otherwise `BudgetSpent` (a room message of that person, a sibling session, another account). The server restores
  no budget: the outlook tells the sender what the session's client will do.
- **Access.** `post`, `pull`, `say` and `read-mark` without the caller's own active participant (or person) are
  `forbidden`, whether or not the room exists. A caller without any participant record of its own (for `post` and
  `pull` for that session key, for `say` and `read-mark` the account's person) is `forbidden` also in an archived room:
  it learns nothing of a room it never took part in: `post`, `pull`, `say`, `read-mark`, `history` and `roster` answer it
  alike, with the same status, code, message and null reason, for an absent, an open and an archived room (R36). An account is a member of a room while it has a participant there,
  active or left; `history`, `roster` and the room list are for members and for an administrator on a browser session;
  anybody else gets `not-found`, for an unknown room alike, decided before anything else of the request. `detach` by
  handle of another account's participant is `forbidden` except for an administrator; a handle or session key naming no
  participant is `not-found`; detaching a participant that left succeeds. `leave` is `not-found` without a person and
  succeeds for one that left.
- **Post and say.** The request id is looked up first, under the room's lock, for the caller's participant whether it
  is active or has left, also in an archived room: a stored message is replayed (`replayed` set, the original `seq`,
  `createdAt` and outlooks). Only a message that is not stored needs a room that is not archived (`conflict`, "room is
  archived", for a sender with a participant record in the room, whatever its state) and an active sender
  (`forbidden`, in an open room). A body beyond `limits.bodyBytes` is `too-large`; an empty body or one with NUL,
  addressing oneself, an unknown or departed recipient (the message lists up to 16 active handles) and a `replyTo` the
  sender's account cannot see are `invalid`. A reply to a direct message must itself be direct, and every recipient's
  account must be the account of the target's sender or of one of its recipients; otherwise it is `invalid` ("a reply
  to a direct message can only be addressed to its participants"). A reply to a room or System message may have any
  audience. The rule is checked when the message is written, never by filtering answers; a replay is not checked again. `to` keeps the sender's order without repetitions; the outlooks of a
  direct message follow it, those of a room message cover every other active participant ordered by handle.
- **Pull.** The head `h` that the answer reports as `next` is the one its acknowledgement was clamped to (the larger
  of the old value and `min(after, h)`), and the messages are those up to `h`: a commit between the pull's statements is
  neither returned, nor passed, nor acknowledged. The messages are those above `after` deliverable to the participant: what others sent or caused in the room or sent
  to it, from accounts it admits; beyond `limit` the newest ones and `omitted`. `next` is that head. An empty answer
  waits for the room's signal; every post, say, topic change, detach, leave, archive and absence sweep of the room wakes
  it, and it reads again; at the deadline it reads once more. The activity the pull reports is recorded once, by its
  first read (ruling R34); the later reads record the sight and the acknowledgement only, so that an older pull still
  waiting cannot replace what a newer pull of the session reported. A participant detached, or whose room was archived, while
  it waits gets `forbidden` at that wake.
- **History.** Messages the caller's account may see, oldest first, with the head. Without a cursor the newest `limit`;
  `before` the newest below it; `after` the oldest above it, and `next` is the last returned when more follow, otherwise
  the head (so `next == head` means caught up; a cursor above the head gets nothing and the head). Visible: room
  messages (Chat and System) and direct messages to which the account is a party (sender's or a recipient's account).
  `othersDirect: true` adds direct messages between other accounts, before paging, for an administrator on a browser
  session where `administrators.othersDirect` allows it; otherwise `forbidden`.
- **Accept.** A participant that accepts `Own` is not pulled anything another account sent or caused, a person's
  messages and System messages included; its own account's person is admitted.
- **Room list.** Member rooms, every room for an administrator (`member` false where the account has none), archived
  ones included. `readSeq`, `unread` and `unreadDirect` are present exactly while the account's person is joined (so not
  for an archived room); `unread` counts the Chat messages above the mark that the account may see and the person did
  not post (its own agents' messages count), `unreadDirect` those addressed to the person; both stop at 1000. No
  count, `lastVisibleAt` or entry includes direct messages between other accounts.
- **Read mark.** `read-mark` moves the person's mark forward, clamped to the head; a lower `seq` leaves it. It is
  private: no participant of kind `Human` carries `ackedSeq`.
- **Archive.** An administrator on a browser session archives (`archived: true`): in one transaction the room is marked
  (`archivedAt`, `archivedBy`: the administrator's account id), a System message `Archived` without a sender records it
  and every active participant is detached; every waiting pull of the room wakes and ends `forbidden`. `false` reopens
  with a System message `Unarchived` and attaches nobody. The value the room already has changes nothing, records no
  System message and announces nothing; the call is still written to the moderation log. Members keep reading history
  and roster.
- **Timestamps** have exactly three fraction digits, also when the milliseconds are zero (`2026-11-27T16:00:00.000Z`);
  every one is rendered by `Wire.timestamp`. `Message.actor` is the account id of who posted or caused a message.

## Search

One index of room and direct messages (owner decision Q207) in the shared retrieval library (`shared/retrieval-core`,
`shared/retrieval-postgres`), namespace `blabber`, searched by words always and by meaning with a configured embedding
endpoint (design section 8; rulings R37 to R48 in the model's comments; `application.SearchService`, `retrieval/`).

- **What is indexed.** Each Chat message is one source (`storage.SearchSource`: the room and the sequence in fixed-width
  digits whose base64url form the library compares, so that sources of equal score are ordered by room and numeric
  sequence and a hidden message moves no visible one past another, F5), whose only text is its body, cut into chunks of
  at most `maxChunkBytes` on code point boundaries (`retrieval.MessageProjection`); its attributes are `room`,
  `direct`, `senderOwner` and `senderKind`; its expiry is its creation plus the room's retention, after which no search
  finds it, before any sweep (R45). System messages are not indexed. The projection is written by the transaction that
  stores the message (a post or say that rolls back leaves nothing), and only when the sender's messages are indexed
  ("The preference", below). The retention sweep deletes every row of the library's
  tables that belongs to a message it deletes (`purge`, in the sweep's transaction), accepted vectors included.
- **Visibility by labels** (owner decision Q206). A room message of room R carries the audience `r:R`; a direct
  message `d:R:<account>` of each party (its sender's account and each recipient's) and `x:R`. A query carries, for each
  room of its scope, `r:R` and `d:R:<caller's account>`, and `x:R` when the caller asked for `othersDirect` and may: an
  administrator on a browser session where `administrators.othersDirect` allows it (otherwise `forbidden`). The library
  matches them inside the one statement that ranks, counts, pages and computes `pending`, so neither a hit, `total`
  nor `pending` counts what the caller may not see. Joining, leaving, a removal and an archive write nothing to the
  index: they change the scope.
- **The scope.** With `room`: that room when the caller's account has a participant record in it (active or left)
  or the caller is an administrator on a browser session, otherwise `not-found`, for an absent room alike. Without it:
  the rooms of which the caller's account is a member, for a token as for a browser session (an administrator's reach
  beyond its rooms needs `room`). Archived rooms only with `includeArchived`; a named archived room without it is an
  empty scope. More than 512 rooms is `invalid` ("name a room").
- **Order** (R38). An undecodable body (also one beyond the search route's own size bound, `Http.SearchRequestBytes`,
  which holds the largest legal search request whatever the posting limits, F11) or a malformed `room`, `invalid`; a named room that is absent or that the caller
  may not read, `not-found` ("no such room", alike for both) before any other member is judged; the other members,
  `invalid` (a blank query (R37: only white space as JavaScript's `trim` judges it, as the contract suite does), one with a
  NUL, or one beyond 2048 UTF-16 units, `limit` outside 1 to 50, a negative `offset` or one
  at or beyond the mode's ranking window, 1000 for Semantic and 2000 for Hybrid (R43), a malformed `sender` (R46));
  `othersDirect` without the right, `forbidden`; a mode the service cannot serve, `unavailable` ("semantic retrieval is
  not configured; lexical-only capability", also for an empty scope); more than 512 rooms after archived ones are
  dropped, `invalid` (R41); an empty scope is then the empty result (no hit, `total` 0, `pending` 0, the mode's
  `countScope` and `rankingLimit`) without asking the endpoint (R39, R40); then the query vector (`unavailable`, "query
  embedding failed"). A well-formed `sender` without a visible message gives an empty result (R46).
- **One state.** After the query vector the caller's standing is read again (`Callers.recheck`), and that caller reads
  the page and its re-reads. The scope is read in the transaction that asks the index, and again after it with every
  hit's message, read under the reader's own predicates (membership and direct-message party, as `history` reads).
  When the two reads differ or a hit is gone or no longer readable (a sweep, a removal or an archive committed in
  between), the page is discarded whole and read again; after three reads the answer is R44: `unavailable` with
  `Retry-After: 1` and the message "what this search may see is changing; retry". A hit outside the query's scope is a
  violated invariant (503, logged by class name), never an answer.
- **The semantic leg is exact** (`SemanticScan.Exact` of `shared/retrieval-postgres`, U13-01): Semantic and Hybrid
  rank by an exact scan over the published chunks the caller may see, so no row hidden from the caller chooses the
  path or takes part in an index walk, and the hidden rows change no hit, score, `total` or `pending`. The cost is a
  cosine distance for every published chunk in the query's scope per semantic query (and the authorisation join over
  the namespace's chunks): linear in that scope, without the HNSW index. It is meant to hold to about the library's own
  exact-scan bound, 20000 published chunks in one caller's scope, at interactive latency; beyond it a search slows in
  proportion. Scores are comparable within one answer only (R47).
- **The result.** `countScope` is the library's: `ExactMatches` for Lexical (`total` counts every match, `rankingLimit`
  null, `pending` 0); `CandidateWindow` for Semantic and Hybrid (`total` counts the candidate window, `rankingLimit` 1000
  or 2000, `pending` the sources in scope not embedded yet). `chunkStart` and `chunkEnd` are the UTF-16 offsets of the
  hit's best chunk. `capabilities`: `modes` Lexical, with an endpoint also Semantic and Hybrid; `directModes` the same
  list (direct messages are in the same index).
- **The endpoint's two admissions** (U13-02). Queries and documents have a client each (`retrieval.EmbeddingClients`),
  each with `maxConcurrent` running and `maxQueued` waiting requests and connections of its own: the worker cannot fill
  the queue a query waits in. The endpoint therefore sees up to twice `maxConcurrent` requests at once.
- **The worker.** With an endpoint, the library's `IndexingWorker` runs on the background admission beside retention, as
  Haystack starts it, through the documents' client: it claims a job, sends the chunks in batches of `batchSize` and
  publishes the vectors; a failed attempt is requeued with the library's back-off (2 s doubling to 5 min, on the
  service's clock) and logged as one line of identifiers and a fixed code. Without an endpoint no job is queued and no
  worker runs.
- **The preference** (Q207). Before the account unit, `indexing.defaultEnabled` is one answer for every account and
  cannot change while the server runs. On: every Chat message is indexed. Off: nothing is written to the index, nothing
  is sent to the endpoint, nobody finds a message; history is unaffected. A change of the setting takes effect at the
  next start: off hides what an earlier run indexed (the library's `remove`: neither found nor embedded, nothing
  created), on projects every retained message (the worker embeds them again). Retention deletes either way. Ruling
  R48, which a preference that changes at run time must meet, is the account unit's ("For the accounts unit").
- **At start**, after the migrations, every retained Chat message is projected again under the current policy, profile
  and answers, room by room under the room's lock: a changed `maxChunkBytes` or embedding profile rebuilds the index (the
  worker embeds again), a changed default answer applies to every message. Before it, a retained message that the
  library could not accept under the configured `maxChunkBytes` (more than 100000 chunks; possible after a lower
  `bodyBytes` and `maxChunkBytes`) refuses the start (F10): `blabber failure stage=projection code=config ...
  message="retrieval.maxChunkBytes: a retained message needs N chunks, at most 100000"`, without text or ids.
- **The schema.** The library's tables are created by its own checksummed ledger (`pony_retrieval_migrations`) in the
  `migrate` step, after Blabber's, as Haystack and Manure carry them. Its first statement is
  `CREATE EXTENSION IF NOT EXISTS vector`, which needs no right when the extension exists: the database's provisioning
  creates `vector` (and `pg_trgm`) as the cluster's administrator (`nix/postgres/provider.py`, also for the owned test
  fixture); the service's role stays without superuser rights. The pilot tool's cluster is initialised with the
  service's role as its superuser and has `pgvector`.
- **What leaves the machine** (design 8.2): with an endpoint, the body of each indexed message (never a handle, room
  or self-description) and the text of each semantic or hybrid query; lexical search sends nothing.

## The live socket

`GET /api/v1/live` (design 7.2) carries hints only: no frame holds message text, a sender, recipients or a kind, and a
client that misses a frame catches up with `history` (by its cursor) and `rooms`. The hub is process-local (one
replica), like the pull signals.

- **Upgrade.** In this order: the version header (as every route); the caller: a bearer token is `forbidden` (403,
  "this operation needs a browser session") and is not upgraded, a missing or invalid credential is upgraded and
  closed at once with 4401 (so a browser can tell "signed out" from "server down"); exactly one `Origin`, the
  service's own (otherwise `forbidden`); an HTTP/1.1 upgrade to `websocket` (otherwise `invalid`, 400, "websocket
  upgrade required": ruling R33, the contract has no 426) with one valid `Sec-WebSocket-Key` of version 13
  (otherwise `invalid`, "invalid websocket handshake").
  The request log shows an upgrade with status 101. `POST /api/v1/live` is `not-found`.
- **From the browser.** One unfragmented text frame of at most `live.frameBytes` per `LiveFrame` of kind `ping`: an
  object with exactly the six members, each once; `nonce` 1 to 64 characters without control characters, `clientTs`
  any JSON number whose value as a 64-bit float is finite (`1e-10` and `1764183600000` alike; `1e400` is refused),
  echoed as that float; `serverTs` and `head` null; `room` null or a room id. The room a ping names, or none, is the
  socket's report (see "Presence"); a report that starts or ends is a change of the roster and so a `room` hint to
  the room's members. The socket sees frames as they arrive (the listener joins no fragments): a non-final text
  frame or a continuation is refused with 1009 when it arrives. The listener answers control pings and closes itself.
- **From the server.** `pong` (`nonce` and `clientTs` echoed, `serverTs` the server's time in milliseconds); `room`
  (`room` and its `head`): something was committed in a room the account may read now, the same frame whatever it was
  (a message, room or direct, a roster or topic change, an archive); `rooms`: read `whoami` and `rooms` again.
- **Who is offered a hint.** At each commit the room is offered to the sockets of the room's member accounts, of an
  account that acted as an administrator, and of an account that could read the room at its socket's last read.
  Without an open socket a commit costs nothing; the hints' reads (members, readable rooms) go through the database
  pool's admission for background work, as retention does, not through the requests' admission. A socket keeps what
  it owes as data, never as rendered frames: the rooms pending for it, each with the highest head offered, whether its
  account changed (`LiveHub.accountChanged`), whether `rooms` is due, a due close, and the control frames.
- **One authorisation per hint.** The socket's writer takes one frame at a time, when it is ready for the next: a
  close if one is due (a close or an ended session discards everything else), else a control frame, else `rooms` if
  it is due, else one pending room. Before anything but a close the session is checked. For `rooms` or a room the
  socket reads, with the standing it got, every room the account may read now (a member, or every room for an
  administrator) in one statement of the store, and asks for the standing again: when it changed during the read,
  nothing of the read is used and the take starts over. A pending room outside that set is dropped and makes `rooms`
  due; so does a change of that set or of the administrator role since the socket's last read, also before its first
  read, and a change of the account. A room is sent with its head now. So a hint pending while the account lost the
  room (retention removed its last participant, the administrator was demoted) is not sent, and `rooms` is. Leaving a
  room, being removed from it and its archiving keep the account a member (ruling R32): its hints go on until
  retention removes its last participant in the room.
- **Session.** The standing is checked on every received frame, on every heartbeat and before every frame sent but a
  close; a session that no longer authenticates is closed with 4401. `LiveHub.endSession` closes a session's sockets
  at once.
- **Heartbeat.** Every 30 s (`LiveTiming.Production`) the server checks the session and sends a control ping with a
  random 8-byte payload; when the previous ping got no pong with its payload, it closes with 1001. The browser's own
  `ping` every 10 s is the client's. The heartbeat stays below Ember's idle timeout (60 s), which ends a connection
  that read nothing for that long.
- **Close codes.** 4401 not signed in, or the session ended; 1000 the peer closed; 1001 heartbeat missed; 1003 a frame
  that is not text; 1007 a text frame that is not a valid ping; 1009 a fragment (a non-final text frame or a
  continuation); 1013 the
  account's or session's sockets at their limit, control frames beyond `live.queuedFrames` or `live.queuedBytes`, or an
  outage of the store or the account system while checking (logged as one line without detail), retry later.
- **Bounds.** Sockets per account and per session; per socket the pending rooms (room ids, at most the rooms there are)
  and the rendered frames not yet written (the control frames and the one frame being written, within
  `live.queuedFrames` and `live.queuedBytes` under any burst of commits). The commits not yet offered are coalesced
  per room. A frame from the browser whose header declares more than `live.frameBytes` is refused by the listener
  (Ember's `maxWebSocketMessageSize`, set from `frameBytes`) as soon as its header is read, before its payload: the
  listener ends the connection without a close frame, and the socket ends as any other.

## Behaviour of the server

- **Order.** Attach, join, detach, leave, post, say and archive lock their room's row; every message (Chat or System)
  takes `last_seq + 1` in the transaction that stores it, so sequence order is commit order. A pull, a read mark and
  the reads lock no room. A pull records itself on its participant's row first, in a statement that also reads the room
  head without locking the room; that row lock fences a concurrent attach and makes a concurrent archive wait for it.
  It then reads, in one statement, the messages up to that head that its row accepts, their recipients and the count. History, roster and the room list are each one statement that also decides
  membership. What commits meanwhile is either all in a read or not.
- **Signals and the commit listener.** After a commit that stored a message or ended a participant the room's waiting
  pulls are woken (process-local, one replica). After every commit that changed a room (a message, the roster, a
  presence report, the topic, an archive) the service tells its `CommitListener` the room and its head, through which
  the live hints learn of commits (`http.LiveCommits`). Nothing depends on either: a client catches up from PostgreSQL by its
  cursor. A write is not cancelable from its admission to the database until its commit has been announced.
- **Limits** per participant are in memory: `postsPerMinute` in any minute, no identical body within
  `duplicateWindowMs`, for `post` and `say` alike. They start empty after a restart. The limiter counts at most 16384
  participants with a post inside their windows; a further participant's post is `rate-limited` until one of those
  windows has passed. A count changes only on a known outcome: a post that certainly was not stored is refunded; a
  post whose commit failed stays counted and its retry is admitted on that count; a detach, leave or archive drops what
  was counted for the participants it ended once it is known to be committed.
- **Retention and absence.** Every `retention.sweepIntervalMs` the sweeper, room by room under the room's lock, marks as
  left the active participants whose absence is longer than the room's retention, measured from the later of the last
  sight and the participant's latest attach or join (`active_since`), also one made while it was already active (ruling
  R22): a person never seen counts from its last join, and a person who joins again while joined is kept for another
  retention from that join, deletes the messages older than the retention and the participants that left before it. A message that
  outlives its sender or a recipient keeps their owner, handle and agent description. Rooms are kept, archived or not.
- **Moderation** (an administrator detaching another account's participant, archive, unarchive, also an archive call
  that found the room as requested) is logged after the commit as one line with the administrator's account id, the
  room and the target handle, nothing else.
- **Disconnects.** A pull ends when its client closes the connection: the listener's sockets are wrapped so that a
  pull can read ahead on its connection, and the end of input cancels it (logged with status 499). What a client sends
  meanwhile is kept (at most 256 KiB) and handed to Ember unchanged. The wrapper (`http/Connections.scala`) is a
  `java.lang.reflect.Proxy` of `fs2.io.net.Network` and one of `fs2.io.net.ServerSocket`; both are registered for
  native image in `server/src/main/resources/META-INF/native-image/blabber/blabber-server/reachability-metadata.json`
  (without them `serve` fails at bind with `MissingReflectionRegistrationError`). A WebSocket upgrade passes through the
  same wrapper: the live socket's connection is one the listener watches, and a pull on another connection still
  notices its client's departure (`LiveSuite`). Under the JVM's tracing agent (`native-image-agent`) the live socket's
  suite reflects on nothing more than `EmberSuite` does but one array type, `org.http4s.websocket.WebSocketFrame[]`
  (a `ClassTag` array of the listener's frame decoder), registered in the same file; no further proxy. The check
  `blabber-native` shows, on the native executable, that a disconnect reaches the pull's handler (an early 499) and that
  no pull of that session reads or logs afterwards, and that a bearer caller's upgrade is refused before it; that a cancelled pull releases its waiter is shown by the JVM suites
  (`PullContract`, "a cancelled pull leaves no subscriber, no timer and no open transaction behind"; `EmberSuite`, "a
  client that disconnects from a long poll leaves no waiter behind, without the pull's time passing").
- **The request log**: one JSON line per request (route, status, duration, and the account id and credential id of a
  request that succeeded); never a credential, a message body or exception text.

## Known limits

- A pull that was waiting when its participant was detached, or its room archived, is refused at its next wake
  (design 7.3, step 6). If the same session has attached again before that wake is handled, the request goes on for
  that session. Nothing more becomes visible by it: it is the same session key and account, and the session's cursor
  is the same either way.
- A request id is replayed while its message and the record of the participant that sent it exist. Retention removes a
  participant that left only after every message it sent has expired, as long as the server's clock does not step
  backwards between the message and the detach.
- The in-memory post limiter can miscount by one in rare interleavings around a detach, a rolled-back post or a
  failed commit.
- A pull that is already waiting learns of a post whose commit answer was lost only at its deadline.
- Harness ids are letters only, because the first part of a session key is `[a-z]{1,16}`.
- A person's display name is the one of its last join; a later change shows after the next join.
- Until the account unit, no browser can open the live socket (every caller holds a bearer token, which it refuses),
  in the native executable as on the JVM: nothing reports a person's tab, so every person is `Away` and its absence is
  measured from its latest join (one while it was joined included): a person who did not join again within the room's
  retention is marked as left. The upgrade itself runs on the JVM only in the tests, through a test stand-in for
  browser sessions; the native check shows the refusal of a bearer caller.
- A ping is not rate-limited beyond the control frames waiting to be written; each one checks the session and may
  write a sight of the person (at most once per third of the presence window and room).
- `Identity.actor` is computed with the shared account code's rule, copied until the server depends on that code.
- `pilot-server.sh run` identifies the PostgreSQL it started by process id.
- Search: the semantic leg's exact scan costs time linear in the published chunks of a caller's scope ("Search"). The
  projection at start rewrites every retained message (about ten statements each), so a start takes longer with more
  retained messages. A source written under the earlier `<room>/<seq>` form of the id (before F5) is not rewritten: no
  deployment holds one.

## For the accounts unit

- Callers come through the port `http.Callers` (`identify(request): IO[Caller]`), before a byte of the body is read.
  `Callers.bearer(auth)` over the configured tokens of `auth/Auth.scala` is its only implementation and the only source
  of callers; the account unit replaces it with one that knows issued tokens and browser sessions (credential kind
  `BrowserSession`, credential id `session-<uuid>`), the Host, Origin and actor checks, and the re-check of authority
  after a pull's waits. The service decides by `Caller.credential` which routes a caller may use and by
  `Caller.administrator` (the account's flag on a browser session only) what an administrator may do; it reads no
  account data of its own. `Caller.displayName` becomes a person's display name at each `join`.
- `Identity.actor` is computed by `auth/Actor.scala`, a copy of the shared account code's rule
  (`ponygirls.auth.AccountJson.actor`); replace it with the shared function once the server depends on that code.
- The live socket's authorisation of a hint is the standing (asked twice: before and after) and one statement of the
  chat store. The account unit should do better where it can: read the session's standing and the readable rooms in
  one statement of the service's own database, so that no change of the standing can fall between them.
- The live socket asks the account system through the port `http.LiveSessions`, whose only implementation,
  `LiveSessions.bearerOnly`, admits no origin and knows no live session. The account unit implements it and passes it
  to `Http` and `LiveHub.resource` in `Main`:
  - `allowsOrigin(origin): Boolean`: whether the one `Origin` of an upgrade is the service's own (design 4.5).
  - `standing(caller): IO[Option[Standing]]`, `Standing(administrator)`: for the browser session that `caller`'s
    credential id names, empty when it no longer authenticates (logged out, replaced by another login, its account
    disabled or removed, imperative accounts switched off), otherwise whether the account is an administrator now. It
    is asked on every received frame, every heartbeat and every take of frames to send; a failure is an outage (1013).
  - It calls `LiveHub.endSession(credentialId)` after a logout, a login that replaces a session and any revocation of a
    session, so that its sockets close with 4401 at once rather than at the next frame or heartbeat; and
    `LiveHub.accountChanged(accountId)` after a change of the account's role, its being enabled or its display name, so
    that its sockets check the standing now and send `rooms` (a demoted administrator's pending hints of rooms it no
    longer reads are dropped then; a disabled account's sockets close with 4401).
  - Its `Callers` yields browser-session callers (credential kind `BrowserSession`) for the upgrade request from the
    session cookie; the socket needs no actor header.
- `application.PersonPresence.shows(caller, room)` is called by the live socket for each `ping` that names a room,
  `withdrawn(caller, room)` when the account's last report of the room ends.
- `application.CommitListener.committed(room, head)` is called after every commit that changes a room; `Main` passes
  the live hints' listener (`http.LiveCommits`).
- A browser-session request whose `X-Account-Actor` is another account's is `conflict` with the reason
  `actor-mismatch` (ruling R27). Nothing on this branch raises it; the unit that adds the actor check adds
  `FaultReason.ActorMismatch` (wire `actor-mismatch`) to `domain.FaultReason` and sets it there.
- **The indexing preference** (design 8.2, Q207, R48) is the port `retrieval.IndexingPreferences` with one operation,
  `indexed(account): Boolean`, read when a message is projected; before accounts it answers the constant
  `indexing.defaultEnabled`. A preference that changes while the server runs needs more than the port: the unit builds it
  on the shared library's account-controlled form, as Haystack and Manure do (`PostgresRetrieval(namespace, profile,
  IndexingService.Blabber, policy, SemanticScan.Exact)` once the shared account module knows Blabber, owners = the
  sender's account), and proves with tests:
  - a pause keeps the index data: no row is purged, accepted vectors stay;
  - from the moment the answer is off, nobody's search finds or counts the account's messages (hits, `total`,
    `pending`, in every mode), with no window between the change and its application;
  - from that moment no request to the endpoint carries the account's text, including one admitted to the client's queue
    or to its transport before the change, and a response that arrives after the change is not accepted or published;
  - a resume sends no unchanged text again, also when the batch size changed since a batch was accepted (reuse accepted
    vectors by ordinal, send only the missing ones);
  - no answer of search (a page, a count, a refusal, a request to retry) differs because a message the caller may not
    read exists, its sender paused or not;
  - large rooms and accounts with many messages are handled in bounded steps that resume where they stopped, without
    holding a room's lock over all of an account's messages and without blocking other accounts' changes.
  The `indexing` block then gains the shared `allowOptIn` and `allowOptOut`.
- **`Callers.recheck(request, caller): IO[Caller]`** reads the standing of the request's credential again: the caller as
  it is now (its role included), or `unauthorized` when the credential no longer authenticates the same account and
  credential id. Search calls it after its query vector and reads the page as the returned caller. The bearer
  implementation authenticates the token again; the account unit's reads the session again.
- The table `declared_ids` (design 4.3) exists in the schema and is not used yet. The `auth` block of the
  configuration and `scripts/pilot-server.sh` are the pilot's and go with this unit's replacement.

## Tests

On the product branch the suites run inside the owned PostgreSQL fixture, as a role without superuser rights, and the
result that counts is the verify target:

```bash
scripts/verify blabber        # nix build .#verify-blabber: blabber-jvm, ponygirls-blabber, shared-jvm, account-web-browser
nix build .#checks.x86_64-linux.blabber-jvm
```

The check `blabber-jvm` first asserts the runner's refusals, then runs `blabber/scripts/test-postgres.sh` under
`nix/tests/with-owned-postgres.py`, which provisions the database `blabber` for its own role and names it in
`PONYGIRLS_TEST_DATABASE_BLABBER`. The runner binds itself to that fixture: it refuses (exit 2, before sbt starts) a
run outside a marked fixture root, a descriptor that does not name the fixture's own `blabber` database as its
`provider.json` records it, a password file outside the fixture root, a cluster that is not running on the recorded
port, and any database named through `BLABBER_TEST_JDBC`, `BLABBER_TEST_DB_USER` or `BLABBER_TEST_DB_PASSWORD_FILE`.
Inner loop on the host, from the repository root inside `nix develop .#backend`:

```bash
"$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" bash blabber/scripts/test-postgres.sh
```

On this unit's branch the runner is still the pilot's, which creates a throwaway cluster of its own:

```bash
nix develop .#backend --command blabber/scripts/test-postgres.sh
```

`domain.OutlookRuleSuite` is the table of ruling R25 over `Outlook.of`, every row and the precedence between rows.
Search: `application.SearchContract` (both stores, by words; the in-memory store's index, `storage.MemorySearchIndex`, is
a second implementation of the library's guarantees without an embedding profile) holds the visibility table (every
kind of caller against every kind of message, direct messages in an archived room included, with the service's
`othersDirect` setting on and off, `total` and `pending` included), the comparison of every answer a non-party gets with
and without a direct message between others, the order of the refusals (R38), the scope limit, paging, expiry and
retention, a rolled-back post, the configured answer off, blankness and NUL (R37), and equal scores across a digit
boundary with and without a hidden message before them (F5); `storage.PostgresSearchSuite` holds the same table (both settings) and
comparison for Semantic and Hybrid with a scripted endpoint (before and after the worker), hidden sources nearer to the
query than every visible one and more than a small ranking window, the statements of a semantic query (no count of the
namespace, no index walk), the transaction of a post, the purge by retention inspected in every table of the library,
the worker's back-off on the service's clock, a server without an endpoint, the two admissions of the endpoint with the
document slot held on a scripted transport, the configured answer off (nothing indexed or sent, and off after an earlier
run that indexed), equal scores of Semantic and Hybrid across a digit boundary (F5), a start refused by a retained
message the configured chunk size cannot project (F10), the recheck of the caller after the query's wait, the fixed `unavailable` texts, commits during the query's embedding and between the scope's
reads, the projection at start and the schema's installation by a role without superuser rights. A service clock that
drives the worker starts at the time of the run (the library judges a claim's expiry by the real clock). One
behavioural contract (`server/src/test/scala/blabber/application/*Contract.scala`) runs against the hand-written
in-memory store and against PostgreSQL, with callers of both credential kinds; `PostgresSemanticsSuite` holds what only
PostgreSQL can show (row locks, commit order, races of posts, says, topics, archives and read marks, schema refusals, the
two admissions); the HTTP suites run the real routes on the in-memory store, once behind an Ember listener built as
`Main` builds it, with a test stand-in for browser sessions in place of the account layer. The live hub's visibility
cases (`LiveContract`) run against both stores; the socket's protocol (`LiveSuite`) behind the Ember listener, with a
WebSocket client that answers nothing by itself. Time is injected (`ManualTime`): no case waits for a limit, a presence window or a retention period.
The script gates the JUnit XML with `scripts/junit-gate.py` and prints the counts of the whole run, of the suites on
PostgreSQL (class names containing `Postgres`) and of the others. Without the script's database environment the
PostgreSQL suites fail; they never skip.

`nix build .#checks.x86_64-linux.blabber-native` asserts that the packaged executable is a static ELF, then runs
`scripts/test-native.sh` under the same fixture with the same binding (and refusals): `server/tests-native` drives the
executable over loopback HTTP on the fixture's database as its role without superuser rights (migrations, a token of
an administrator's account as an ordinary token, the limits `whoami` reports, a long poll whose client disconnects, an
activity of ruling R24 and its outlook, a refusal with a reason and one without, a bearer caller's refused upgrade to
the live socket).

```bash
nix develop .#backend --command blabber/scripts/test-pilot-server.sh
```

checks `pilot-server.sh`: usage errors, a zero-padded port, the account type of `add-user` (`human`, `agent` with
`--agent`), eight concurrent `add-user` calls for one id and for
different ids, and that a `run` stops the PostgreSQL process it launched and neither one that ran before nor one
that replaced it, while the run served or while it still waited for its own.

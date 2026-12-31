# Blabber client contract suite

One executable description of `blabber.api` 0.2.0 for clients (design draft, unit U2). The clauses are the comments
of `blabber/models/current.baboon`, sections 5 and 7 of the design, the pilot's behaviour that 0.2.0 keeps
(`blabber/README.md`), and the contract rulings of sets 1 to 4 (2026-11-27, R1 to R30), R31 to R36 and R37 to R48, which the model's
comments and `blabber/README.md` now state. The contract is frozen since set 4.

- `src/client.ts`: the client interfaces, one per kind of caller: `SessionClient` (a bearer token, the agent
  sessions of its account), `PersonClient` (a browser session, the person of its account) and
  `AdministratorClient` (a browser session of an administrator: the routes of a person, with more authority); the
  failure codes and their statuses; `TokenSearchClient`, search with a bearer token (owner decision Q208); the failure reasons (`FAILURE_REASON`, ruling R27), which a `BlabberFailure`
  carries as `reason` (`null` when the refusal has none).
- `src/operations.ts`: every route with its method, path and the codecs of its request and result.
- `src/http.ts`: the HTTP clients, through the generated compact UEBA codecs of `@ponygirls/blabber-api`.
  Every structured request declares `Accept: application/x-baboon-ueba` and a request DTO uses the same Content-Type.
  Each result or Failure is exactly one bounded value. A non-UEBA proxy response is not a service refusal.
- `src/limits.ts`: the configured limits a service declares (the live socket's heartbeat and socket limits among them), and
  the production values.
- `src/live.ts`: the live socket as a client sees it: the close codes (R30), the kinds of frames, a ping's encoding, the
  strict reading of a server's frame, and `LiveClient`, the client end of a socket that the cases drive.
- `src/websocket.ts`: enough of RFC 6455 for it: the frame codec and a raw client over TCP that sends exactly what a case
  asks for (a fragment, a legacy text frame, an unanswered heartbeat), which a browser's WebSocket cannot. The upgrade
  needs no custom Accept header. Each data message is one binary `LiveFrame`.
- `src/embedding/`: the scripted vectors (`scripted.ts`: a constant dimension and one per concept, whose two words
  share no word for a lexical search) and the scripted embedding endpoint of the real-server world (`endpoint.ts`), which
  the in-memory service's search by meaning computes with the same function. They establish the contract's behaviour,
  never semantic quality.
- `src/suite/`: the contract as cases over a `ContractWorld` (`suite/world.ts`). `blabberClientContract(label,
  profile, open)` registers with `node:test` every case whose capabilities the profile declares; every case opens a
  world of its own and uses rooms and session keys of its own.
- `src/memory/`: a hand-written in-memory service that passes the suite, its live socket (`memory/live.ts`), the loopback
  HTTP bridge in front of it (with the exact request validation of the server, and the live socket as a WebSocket), a
  manual clock, and the worlds over them (`openMemoryWorld`, `openBridgeWorld`).
- `tests/memory.test.ts`, `tests/http-bridge.test.ts`: the two legs of the check; `tests/memory.test.ts` also holds the
  cases of the in-memory service's own production values and fixtures. `tests/real-server.acceptance.ts` with
  `tests/run-real.sh`: the suite against a throwaway real server (see "Running").

## The profile of a world

A world declares, in one `WorldProfile`, what its service is and what the world can do. Cases that need a capability
are registered only for a profile that has it; they are not skipped, they do not exist for that world.

| Member | Meaning | Registers |
|---|---|---|
| `limits` | The service's configured limits, with the fixed rules `aboutChars` and `topicChars` | Always used: the limit cases take their bounds from here, and `whoami` must report them (ruling R26) |
| `othersDirect` | Whether an administrator on a browser session may read others' direct messages | Selects which side of the `othersDirect` cases is asserted |
| `controlsTime` (`world.clock`) | The service's clock is the world's | The cases of a deadline, the presence window, the expiry of the post limits, distinct timestamps, retention and the absence sweep; with `liveSocket`, the heartbeat, a person kept `Online` over several presence windows, and the sweep from a person's last sight |
| `observesPulls` (`world.pulls`, `LiveClient.settled`) | The world can tell how many long polls wait, and when everything sent to and from a live socket has arrived and the service owes it nothing | The cases of a wake, of a pull that keeps waiting, of the end of a wait by detach, removal or archive, of an aborted wait, and (with `controlsTime`) of the deadline, of the presence refresh and of the acknowledgement beyond the head; with `liveSocket`, the cases that assert that nothing is sent, or that the end of a socket ended its report |
| `settlesLive` (optional; absent is false) | `LiveClient.settled` works without `observesPulls`: a world over a real server, through barriers of its own | With `liveSocket` and `browsers`, the live cases that need only a settled socket (`settles`): no hint for a non-member, hints after leaving, removal and archive (R32), the end of a report however its socket ends, the end of the transport, and the socket part of the non-party case |
| `searchBuilt` | The search unit is built in the service | The search cases: with `browsers`, a person's search (admission, the order of the refusals, capabilities); with `rawHttp`, search with a bearer token (Q208: capabilities, the scope of every room of the account and of a named one, an archived room, the limit of 512 rooms, what a token finds), through `httpTokenSearchClient` over the world's raw HTTP access |
| `scriptedEmbedding` (optional; absent is false; `world.index`) | The service serves Semantic and Hybrid search through the scripted vectors; the world tells when what was posted in a room is embedded (`settled`) and holds a message unembedded (`hold`, whose `arrived` tells when a held message has reached the indexer) | `suite/meaning.ts` (with `browsers`): `countScope` and `rankingLimit` per mode, the nearest message without a shared word, the candidate window counted and paged, a direct message between others neither counted nor returned, `pending`, the window itself (more messages than a leg holds) |
| `rawHttp` (`world.wire`) | Raw HTTP access to the service | The wire cases: credential-free routes, the version header, credentials and the actor header, the kind of credential per route, exact request encoding, unknown routes |
| `setsHeads` (`world.heads`) | The world can move a room's head | Sequence exhaustion |
| `browsers` (`world.browser()`, `wire.session`) | The world can sign people in: browser sessions of a person and of an administrator | Every case that uses a browser session: people, the room list of a person, archive, an administrator's reads and removals, search admission, and the wire cases of a browser session |
| `liveSocket` (`ContractBrowser.live`) | The service has the live socket | `suite/live.ts`. With `rawHttp`: the route before a socket exists (a bearer token `forbidden`, the version first, `POST` `not-found`, another origin, none or two `forbidden`), and with `browsers` the rest of it (4401 without a valid credential, `invalid` for no upgrade or a bad handshake, R33; a session needs no actor header; the `Authorization` header decides the credential, its scheme in any case). With `browsers`: the pong; the shape of a room hint (the room and a head, nothing of the message) and reading forward after any hint converges, also after a burst; `rooms` when the list changes and when the account changes (`ContractBrowser.changeAccount`); hints after leaving, removal and archive (R32); a reconnect catches up over `history` and `rooms`; the close codes with their causes (1000, 1003 for text, 1007 including a duplicate value or missing field tag, 1009, 4401 by a sign-in that replaces the session or a disabled account, 1013 beyond the socket limits); the end of the transport without a close frame; a person's presence by its sockets' reports (R31). A room member who is no party of a direct message (any world) learns only that its sequence passed, and with a socket only a hint of the room |

Without `controlsTime` and `observesPulls`, the long-poll case asserts only what holds in either order of arrival:
the message is returned once. A world over the real server declares what it can show; the in-memory worlds declare
everything, and `rawHttp` for the bridge only. `memoryProfile` declares no `scriptedEmbedding`, so that the service the dashboard's cases
open with it serves Lexical only, as without an embedding endpoint; the in-memory leg (`tests/memory.test.ts`) adds it,
the bridge does not (the refusal of a mode the capabilities do not list keeps a world). The real server's world (`tests/real-server.acceptance.ts`) declares
`rawHttp`, `searchBuilt`, `scriptedEmbedding`, `liveSocket`, `browsers` and `settlesLive`: its people sign in with their passwords on the
account plane (`POST /api/account/v1/login`), as a browser does, each world from a client address of its own
(`X-Forwarded-For` from the loopback, which the server trusts as its reverse proxy, so that the per-address limit of
sign-ins counts each world apart); it closes the sockets its browsers opened. A socket of it settles through a barrier:
before the world's first socket opens, every person account gets barrier rooms of its own (ids that sort after every
case's room, an agent session of the account attached in each), and a probe socket sees the hint of a room created
after it was registered, so every one of those attaches has been offered (each socket of the world is used only once the
server registered it, which a ping answered shows: the switch comes first, and a commit offered before the registration
never reaches the socket); each settle commits in an unused barrier room of the
socket's account and waits for that room's hint, which only the offer of that commit can give, and which comes after
every hint owed before it (the server offers commits in their order and sends pending rooms by room id, after control
frames and `rooms`). The barrier rooms' frames never reach the case. A closed socket settles when the server has closed
its TCP connection, after releasing the socket.

Not run against the real server, and why:

- The server's clock is real and cannot be moved (`clock`): the post limit's minute, the presence window (agents, the
  outlook's `Away`, online counts, `lastVisibleAt` over time), timestamps at a whole second, retention and the absence
  sweep (six cases in `retention.ts`), the heartbeat and 1001, pings over several presence windows, a pull's deadline.
- The server's waiting long polls have no surface outside it (`pulls`): a pull woken by a post, an aborted pull, a pull
  not ended by a commit it may not see, a session detached, removed or archived while its pull waits, the activity a
  waiting pull records (R34), and every wake's sight.
- A room's head cannot be set (`heads`): sequence exhaustion (three cases).
- The live case of a change of the account (promotion, demotion, disabling: `ContractBrowser.changeAccount`): the real
  server changes an account through its configuration file and the reload; a case that disables an account of the
  shared instance would leave later cases without it.

Refusals (ruling R27): `refusedWith(code, work)` requires the code and no reason; `refusedBecause(code, reason, work)`
the code and that reason. Every refusal the suite provokes uses one of the two, so a reason where the contract lists
none fails a case as much as a missing one; the wire cases require the `reason` tag encoding absence in a refusal without
one. The activities of ruling R24 and the outlook rule of R25 (its precedence, the restored and the spent budget, the
hold, the unreported activity, a replay) are `suite/outlooks.ts`; the precedence of `NotAccepting` and `Away` needs
`controlsTime`, the cases with a person `browsers`.

`suite/search.ts` holds the search rulings a client can observe without an endpoint: R37 (a blank query), R38 (the order
of refusals; an unreadable and an absent named room alike before any other member), R39 to R41 (the empty scope, an
archived room named without `includeArchived`, the scope limit), R43 (the ranking window of an offset) and R46 (a
sender without a message). `suite/refusals.ts` holds ruling R35 (the order of the refusals of `attach` and `join`: a taken nick in a full room,
a full room or a taken nick at the end of the sequence, an archived room at the end of the sequence, invalid input in
an archived room) and R36 (the routes that need a participant record answer a caller without one alike for an absent,
an open and an archived room). The pull that reports its activity once (R34) is in `suite/outlooks.ts`.

The two legs differ in their limits: the in-memory leg declares the production values, the bridge leg
`DISTINCT_LIMITS` (`memory/world.ts`), where every limit `whoami` reports from configuration differs from the others
and from production, so that a service reporting defaults fails the `whoami` case; its live socket's heartbeat and
limits differ from production too. No case may assume a production value; the in-memory service's production values of
the live socket are asserted by a case of their own (`tests/memory.test.ts`).

The live cases (`suite/live.ts`) treat frames as hints and rely on nothing more than the contract promises: a hint names a
room the account may read and a head, and after any hint the client reads over the ordinary routes. They never wait for a
hint with a particular head, never assert that heads grow, how many hints a burst gives, an order between rooms, a frame
on connecting, or a hint for a presence report; a case that needs to know which commit a hint answers first takes
everything owed (`settled`, then `drain`). A pong is the barrier after which a ping's report is recorded, and the end of
a report by the end of a socket is read after the socket settled. A person is `Online` in a room
exactly while a socket of its account names the room in its latest ping (R31); a ping naming another room or none, or the
end of the socket however it ends, ends that socket's report, and the person is `Away` at once when the account's last
report of the room ends. The in-memory service writes a person's sight at the first ping of a report and then at most once
per third of the presence window (as the server does), and a hint goes to the room's members at each such write and at
each withdrawal.

The absence sweep (ruling R22) measures from the later of a participant's last sight and its latest attach or join,
also one made while it was already active: a person who joins again while joined is kept for another absence period
from that join. The retention cases take the absence period from the room's `retentionDays` (in the attach or join
result) and the sweep's period from the declared `limits.sweepIntervalMs`.

The accounts of a world (`ContractAccount`): `first`, `second`, `third` and `administrator` are people (type
`human`) with tokens and a login; `service` is of type `agent` with tokens only.

## Running

`node --test tests/*.test.ts` with `node_modules/@ponygirls/blabber-api` (the compiled generated codecs) and
`@types/node` present; the check `blabber-contract-suite` (`nix/tests/blabber-contract-suite.nix`) does that,
type-checks, and gates the JUnit reports of the two legs.

To run the same real-server cases on MongoDB with a replica set owned by the fixture:

```sh
nix develop .#chronicle --command python3 nix/tests/with-owned-mongodb.py \
  bash blabber/contract-suite/tests/run-real.sh --owned-mongodb
```

Against a real server: on demand, the JVM build, `nix develop .#backend --command bash
blabber/contract-suite/tests/run-real.sh`; in the flake check `blabber-contract-native`
(`nix/tests/blabber-contract-native.nix`, a member of `verify-blabber`), the package's native executable on the owned
PostgreSQL fixture's database, `run-real.sh --server EXECUTABLE --owned-database --report DIR` under
`nix/tests/with-owned-postgres.py`. Both run the same cases file with the same profile. The script creates a throwaway
instance with `blabber/scripts/pilot-server.sh` in a temporary directory (loopback, a free port; alice, bob and carol of
type human with passwords, operator as administrator, ci of type agent; a cluster of its own, or with
`--owned-database` the fixture's database, which it accepts only as the fixture recorded it), starts it with
`check-config`, `migrate` and `serve` (its configuration naming the scripted embedding endpoint on the port the cases'
process reports: that process, `tests/real-server.acceptance.ts` with the suite's own HTTP clients, starts first, binds
the endpoint to port zero and keeps it bound, writes the port to a FIFO and waits for the line that names the ready
server on another), waits for the server's own readiness line (`blabber: ready`, read from its output through a FIFO, with a deadline
and no polling), lets the cases run, gates the JUnit report and on
every way out ends only the processes it started (the cases' and the server's), each by its process id, with a bounded wait. It fails when that run ends by
itself after the server was ready, or does not exit 0 after its TERM (a shutdown that was not clean), and when a child
the run recorded (the server's command, the PostgreSQL it launched) outlives it: that child is ended by its recorded
process id and start time, and nothing else is signalled. The extension's runner (`nix/pkg/pi-extensions/ponygirls-blabber/tests/run-real.sh`) runs the same suite
with the extension's HTTP client and a profile of its own, without the live socket.

The real-server leg signs in with the shared `shared/account-web/account-ueba.js` module. The session clients
(`SessionClient`) predate search and have no search route: a world's token searches through
`httpTokenSearchClient` and the world's raw HTTP access, so a world needs no member of its own for it. Search cases find by a word of their own, so they hold on a server reused
between runs; those that search every room of an account assume it is a member of at most 512 rooms (the case of the
limit uses `service`, which no other case searches without a room). The in-memory service's Lexical search matches
by substring and ranks newest first; the server matches stemmed words (PostgreSQL's English text search) and ranks by its
index: no case asserts an order, a score, or a word that only one of the two would match. Search by meaning
(`suite/meaning.ts`) counts as the shared retrieval library does in both: Semantic the nearest embedded messages the
caller may see in scope, up to the window of a leg (1000); Hybrid the distinct union of that window with the lexical
leg; `pending` the messages in scope not embedded yet. Its cases search a room whose id sorts before every other case's
room, because the real server's indexing worker claims its jobs in the order of room ids: a barrier message in the room
right after it tells when the room's messages were claimed, without waiting behind the backlog of the other cases, and
one search of the room then checks that nothing of it is pending (an earlier document whose attempt failed waits for its
retry): otherwise `settled` fails and says so. The window case has a time limit of its own (`WINDOW_CASE_TIMEOUT_MS`,
with its measurements), as its 1,007 messages are indexed one at a time.

Limits of the in-memory service's search by meaning, which the suite does not claim beyond:

- Its lexical matching is by substring (Lexical and Hybrid's lexical leg); the server uses PostgreSQL's English full-text
  search, which does not match `harbour` in `harbourmaster`. The fixtures of `suite/meaning.ts` use whole words, on which
  both agree; nothing else is claimed.
- It has no indexing preference per sender: it indexes every sender's messages. The preference is the server's and is
  covered by the server's own suites and by the integration unit.
- The cap of Hybrid's lexical leg (1000) is not pinned: that would need more than a thousand lexical matches.
- Equal distances are ordered as the server orders its sources, ascending room, then sequence, before the window is
  taken (the window case pins which falls outside); the order within a page is not asserted.

The in-memory service's own cases (`tests/memory.test.ts`, not shared): its production values; the bound of the control
frames (a burst of pings beyond `queuedFrames` or `queuedBytes` before the writer runs closes with 1013); the ping
parser, which never throws; a demotion while a hint is pending (`rooms`, no hint); hints held back and coalesced on the
clock (`live.delayHints`) with a client that reads forward after every hint and on its own timer and converges; the
service's end, which ends its sockets; the fixtures; a request of the live route whose connection ends before a complete
response header, which fails.

Not covered here, left to the server's own suites: of the live socket, the control frames' bound through a real network
(it depends on how fast the writer runs, which no world here controls), an outage of the store or the account system
(1013; the in-memory service has a fixture for it, see "For the dashboard"), a session that stops authenticating without
ending (noticed at the next frame or heartbeat), a hint pending while retention removes the account's last participant, a frame whose declared length exceeds `frameBytes` (the contract is
silent; the server and the in-memory service end the connection without a close frame), and a report never withdrawn
because the server ended; semantic quality and the server's exact ranking (the scripted vectors pin what is counted, returned and paged, and
that the nearest message scores highest), the indexing preference, and an administrator's search with `othersDirect`
(Q206); what a client cannot observe at all: whether an attach or join without a topic wakes a waiting
pull, whether a read mark is announced, the moderation log.

## For the dashboard

The browser units test against the in-memory service behind the bridge, on its manual clock, with the live socket of
`memory/live.ts`. What they need:

- **Opening a socket.** `const scheduler = new ManualScheduler(TEST_EPOCH_MS)`, `const service = contractService(scheduler,
  memoryProfile("allowed"))` and `const bridge = await openHttpBridge(service, PRODUCTION_LIMITS, 0, [pageOrigin])`;
  `pageOrigin` is the origin the test serves the page from, which the socket then accepts as the service's own (exactly
  one `Origin` among the bridge's and these, else `forbidden`). Sign a person in with `service.signIn(accountId,
  undefined)`, which returns the session; give the browser the cookie `blabber-dev=<session>` for the bridge's host. The
  page opens `new WebSocket(bridge.origin.replace("http", "ws") + "/api/v1/live")`, which carries the cookie and its
  origin; no actor header is needed. A Node test without a browser uses `directLive((peer) =>
  service.openLive(service.liveCaller({ kind: "cookie", session, actor: undefined }), peer), () => service.live.idle())`,
  or `requestLive` of `src/websocket.ts` against the bridge.
- **Driving time.** `await scheduler.advance(ms)` moves the service's clock: the heartbeat (`limits.live.heartbeatMs`,
  30 s in production), the presence window (60 s) and the sweep. The page's own timers (its ping every 10 s, the pong
  time-out of 5 s, the roster every 20 s, the catch-up every 60 s, reconnect back-off) are the page's: drive them with the
  browser's clock, and advance both together. A browser answers the server's control pings itself, so its socket survives
  any number of heartbeats as long as the connection's frames are read between them; advance in steps no longer than
  the heartbeat.
- **Making the server close with each code.** 4401: `service.signOut(session)` (a logout), `service.signIn(accountId,
  session)` (a login that replaces it), `service.changeAccount(accountId, "disable")`, or an upgrade without a valid
  cookie; 1013: more sockets than `limits.live.socketsPerSession` in one session or `socketsPerAccount` for one account,
  more control frames waiting than `queuedFrames` or `queuedBytes`, or `service.live.outage()`; any code of R30 as if its
  cause had happened: `service.live.closeSockets(accountId, code)` (a browser cannot send a fragment or leave a heartbeat
  unanswered, so 1001, 1003, 1007 and 1009 come from this fixture there); 1000 answers the page's own close; the end of
  the connection without a close frame (the page sees 1006): `service.close()`. `service.changeAccount(accountId,
  "promote" | "demote")` sends `rooms` to the account's sockets at once, as the accounts unit will.
- **Search by meaning.** A service configured with Semantic or Hybrid among its modes ranks by the scripted vectors of
  `src/embedding/scripted.ts`: a message without any word of a concept (`CONCEPT`) is no nearer to a query than another,
  and every embedded message the caller may see in scope is in Semantic's window, up to 1000. A Chat message is embedded
  when it is posted; `service.holdEmbedding(marker)` keeps those whose body contains `marker` unembedded (counted by
  `pending`) until its `release()`; its `arrived()` resolves once such a message is posted.
- **Late and coalesced hints.** `service.live.delayHints(ms)` holds every hint back for `ms` on the service's clock, and
  hints of a room held together become one. A page must stay correct with any delay and any coalescing; test it so.
- **What not to assume.** Frames are hints and promise only this: a `room` frame names a room the account may read and
  some head of it, a `rooms` frame says to read `whoami` and `rooms` again. A page never takes a fact from a frame, and
  never waits for a hint with a particular head: hints may be coalesced, may come late, may name a head older than what
  the page already read, and a commit is not promised a hint of its own. On any `room` hint it reads forward with
  `history` from its cursor until `next` equals `head`; on `rooms` it reads `whoami` and `rooms`; after every
  (re)connect, on return to a hidden tab and on its own timer it reads both, because nothing is sent on connecting and
  nothing missed is sent again. The order between rooms, the number of hints and a hint for a presence report are not
  the contract's. A person is `Online` only while a socket of the account names the room in its latest ping and `Away`
  at once when the last such report ends, so a page pings with the room of a visible tab and with none when it is
  hidden; presence ages without any message, so the roster is read again on a timer, not on hints alone. A close
  without a code of R30 (1006: the connection ended) is an outage as much as 1013.

# Blabber client contract suite

One executable description of `blabber.api` 0.2.0 for clients (design draft, unit U2). The clauses are the comments
of `blabber/models/current.baboon`, sections 5 and 7 of the design, the pilot's behaviour that 0.2.0 keeps
(`blabber/README.md`), and the contract rulings of sets 1 to 4 (2026-11-27, R1 to R30) and R34 to R36, which the model's comments and
`blabber/README.md` now state. The contract is frozen since set 4.

- `src/client.ts`: the client interfaces, one per kind of caller: `SessionClient` (a bearer token, the agent
  sessions of its account), `PersonClient` (a browser session, the person of its account) and
  `AdministratorClient` (a browser session of an administrator: the routes of a person, with more authority); the
  failure codes and their statuses; `TokenSearchClient`, search with a bearer token (owner decision Q208); the failure reasons (`FAILURE_REASON`, ruling R27), which a `BlabberFailure`
  carries as `reason` (`null` when the refusal has none).
- `src/operations.ts`: every route with its method, path and the codecs of its request and result.
- `src/http.ts`: the HTTP clients, through the generated codecs of `@ponygirls/blabber-api`.
- `src/limits.ts`: the configured limits a service declares, and the production values.
- `src/suite/`: the contract as cases over a `ContractWorld` (`suite/world.ts`). `blabberClientContract(label,
  profile, open)` registers with `node:test` every case whose capabilities the profile declares; every case opens a
  world of its own and uses rooms and session keys of its own.
- `src/memory/`: a hand-written in-memory service that passes the suite, the loopback HTTP bridge in front of it
  (with the exact request validation of the server), a manual clock, and the worlds over them (`openMemoryWorld`,
  `openBridgeWorld`).

## The profile of a world

A world declares, in one `WorldProfile`, what its service is and what the world can do. Cases that need a capability
are registered only for a profile that has it; they are not skipped, they do not exist for that world.

| Member | Meaning | Registers |
|---|---|---|
| `limits` | The service's configured limits, with the fixed rules `aboutChars` and `topicChars` | Always used: the limit cases take their bounds from here, and `whoami` must report them (ruling R26) |
| `othersDirect` | Whether an administrator on a browser session may read others' direct messages | Selects which side of the `othersDirect` cases is asserted |
| `controlsTime` (`world.clock`) | The service's clock is the world's | The cases of a deadline, the presence window, the expiry of the post limits, distinct timestamps, retention and the absence sweep |
| `observesPulls` (`world.pulls`) | The world can tell how many long polls wait | The cases of a wake, of a pull that keeps waiting, of the end of a wait by detach, removal or archive, of an aborted wait, and (with `controlsTime`) of the deadline, of the presence refresh and of the acknowledgement beyond the head |
| `searchBuilt` | The search unit is built in the service | The search cases: with `browsers`, a person's search (admission, the order of the refusals, capabilities); with `rawHttp`, search with a bearer token (Q208: capabilities, the scope of every room of the account and of a named one, an archived room, the limit of 512 rooms, what a token finds), through `httpTokenSearchClient` over the world's raw HTTP access |
| `rawHttp` (`world.wire`) | Raw HTTP access to the service | The wire cases: credential-free routes, the version header, credentials and the actor header, the kind of credential per route, exact request encoding, unknown routes |
| `setsHeads` (`world.heads`) | The world can move a room's head | Sequence exhaustion |
| `browsers` (`world.browser()`, `wire.session`) | The world can sign people in: browser sessions of a person and of an administrator | Every case that uses a browser session: people, the room list of a person, archive, an administrator's reads and removals, search admission, and the wire cases of a browser session |
| `liveSocket` | The service has the live socket | Nothing yet (unit U9) |

Without `controlsTime` and `observesPulls`, the long-poll case asserts only what holds in either order of arrival:
the message is returned once. A world over the real server declares what it can show; the in-memory worlds declare
everything but `liveSocket`, and `rawHttp` for the bridge only.

Refusals (ruling R27): `refusedWith(code, work)` requires the code and no reason; `refusedBecause(code, reason, work)`
the code and that reason. Every refusal the suite provokes uses one of the two, so a reason where the contract lists
none fails a case as much as a missing one; the wire cases require `"reason": null` in the body of a refusal without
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
and from production, so that a service reporting defaults fails the `whoami` case. No case may assume a production
value.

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

The session clients (`SessionClient`) predate search and have no search route: a world's token searches through
`httpTokenSearchClient` and the world's raw HTTP access, so a world needs no member of its own for it. Search cases find by a word of their own, so they hold on a server reused
between runs; those that search every room of an account assume it is a member of at most 512 rooms (the case of the
limit uses `service`, which no other case searches without a room). The in-memory service matches by substring and
ranks newest first; the server matches stemmed words (PostgreSQL's English text search) and ranks by its index: no case
asserts an order, a score, or a word that only one of the two would match.

Not covered here, left to the server's own suites: the live socket (`LiveFrame`), and with it a person's last sight as
the reference of the absence sweep (ruling R22: without a live socket a person is never seen, and an agent is seen at
every attach); search by meaning (an embedding endpoint), ranking, `pending`, the indexing preference, and an
administrator's search with `othersDirect` (Q206); a request body with a duplicate member name, which is `invalid`
(ruling R23): the bridge decodes bodies with `JSON.parse`, which keeps the last of two equal names, so it does not
model the refusal; what a client cannot observe at all: whether an attach or join without a topic wakes a waiting
pull, whether a read mark is announced, the moderation log.

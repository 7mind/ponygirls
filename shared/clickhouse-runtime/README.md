# Shared ClickHouse storage engine

The engine of `docs/drafts/20261130-1730-clickhouse-storage-design.md` (called "the design" below; its section
numbers are given in brackets): units of work over one database of one self-hosted, non-replicated ClickHouse server,
committed by one block into a `control` table under a deduplication token. It is the building block of the ClickHouse
storage adapters (owner decision Q261). It contains no service adapter, no storage port and no service code. Haystack's
ClickHouse storage (`haystack.storage.clickhouse`) is built on it, and Haystack's server selects it by configuration.

```scala
import ponygirls.clickhouse.*
Endpoint(uri: java.net.URI, database: String, user: String, passwordFile: Option[java.nio.file.Path])
EngineConfig(endpoint, statements: StatementLimits, units: UnitLimits, writers: AdmissionConfig, readers: AdmissionConfig,
  connectTimeout: FiniteDuration, maxAnswerBytes: Long)
EngineConfig.production(endpoint)                                  // the production bounds
ClickHouseEngine.resource(config): Resource[IO, ClickHouseEngine]
engine.createTables(staged: List[StagedTable]): IO[Unit]           // incarnation, control, the staged tables
engine.write[A](work: WriteView => A): IO[A]                       // a unit of work that may write
engine.read[A](work: ReadView => A): IO[A]                         // a unit that only reads
engine.staging[A](work: Staging => A): IO[A]                       // staging outside a unit
engine.faulted: IO[Unit]                                           // ends once the engine met its fault: the service stops
view.head; view.stamp                                              // the snapshot: the head and the server's clock
view.get(kind, key): Option[Row]; view.range(KeyRange(kind, prefix, beyond, limit, reverse)): Vector[Row]
view.getAll(keys: Seq[(kind, key)], ranges: Seq[KeyRange]): Found(rows: Vector[Option[Row]], ranges: Vector[Vector[Row]])
AnswerTooLarge(measured, most)                                     // getAll's refusal of rows too many for one answer
RequestLimits.server                                               // what the server takes of one request: beyond it a statement is refused unsent
view.staged(table, namespace, source, stage, from, limit): Vector[StagedRow]
view.select(SnapshotQuery(text, tables: List[SnapshotTable(name, kind, prefix)], parameters))(decode: Record => A): Vector[A]
SnapshotTable.under(name, kind, prefixes); SnapshotQuery(text, tables, parameters, within = Some(5.seconds))
view.put(Row(kind, key, body, Columns(s1, s2, n1, n2, t1, a1, a2))); view.delete(kind, key)
view.relyOnLease(until); view.record(stage): String; view.staging.open(table, namespace, source): Stage
view.attempt(work: => A): A                                        // a scope inside a writing unit: dropped unless work returns
stage.insert(rows: Seq[StagedRow]); stage.rows; stage.id
StagedTable(name, columns: List[StagedColumn])                     // Text, SearchableText, Vector(dimension)
ClickHouseWait.await(endpoint, bound, report: String => Unit): Unit // a start's bounded wait for the server
ClickHouseStart.known: StartFailure.Known                          // the module's failures for a start's line
```

`work` is synchronous, as in the storage ports. It runs once on a thread of the engine, must end, and must not use its
view after it returned. The database must exist; `createTables` leaves existing tables as they are and is several
statements, not one (P5).

## What it guarantees

In the design's terms; the Scaladoc of each type says the same at the place of use.

- **Atomic.** A writing unit's row versions and its header are one block of one part of `control` (I1). Every reader
  sees all of them or none; a crash of the server or of this process leaves all or none [5.3].
- **Isolated.** Every unit reads one state: per kind and key the version with the greatest slot not above the head it
  opened at, unless deleted (I4). A unit's own writes are visible to its later reads and to nobody else [5.5]. A
  writing unit lands only in the slot after the head it read (I6): of two units that read the same head, in one process
  or two, at most one commits and the other fails `conflict-with-writer`.
- **Ordered.** In one process, units that may write run one at a time in the order they arrived, each after the one
  before it is resolved [5.4]. Units that only read run at a snapshot and do not wait for them.
- **Durable** against a crash of the server process once `write` succeeds: the block was acknowledged and read back, and
  the table syncs every part that an `INSERT` writes. At a power loss ("Power loss", an acceptance run on demand): no
  acknowledged unit was lost at any cut. Open there: a part written by a merge or a mutation is not synced, so after
  a minute or two of units a start can refuse a table until an operator acts, and a merged part's rows are on the
  disk only when the kernel has written them back; and the deduplication window loses its last records, those the
  kernel had not written back (what fences a block across a start is `registered`) [10].
- **Fenced by the server** (I7): a block lands only if its writer registered with the running incarnation of the server,
  its opening read is not older than the bound (60 s), and no lease it relied on has ended.
- **Staged rows** [5.7] are visible only through a committed unit that recorded their stage; a stage is recorded by at
  most one unit and only if every `INSERT` under it was acknowledged (I5).
- **A scope inside a unit** (`view.attempt(work)`; X4 of the Chronicle design's section 7) is for an operation that
  tries a mutation and answers a refusal without failing its unit. `work` runs once, at the call. When it returns,
  what it wrote is the unit's like any other write. When it does not return (whatever it throws, which is passed on),
  the unit is as it was when the scope began: its puts and deletes with their versions and their order, and the
  earliest lease it relies on. Inside the scope a read sees the unit's writes and the scope's own. A unit with a
  dropped scope reads, and sends in its one block, what the same unit sends without the scope, byte for byte, and the
  scope's writes do not count for the unit's bounds. Scopes nest. A scope is no unit: nothing is committed when it
  ends, and a read that failed inside it fails the unit, kept or dropped.

What it does not guarantee: nothing waits between processes (the later commit is refused); a unit can fail although its
`work` succeeded; after `outcome-unknown` the caller does not learn the outcome from that call.

Closing the engine rejects new units, answers the units that still wait `runtime-closed` without running them, and lets
the unit that runs end; a commit still in doubt is then no longer resolved and its caller is told `outcome-unknown`.
A unit that its caller withdrew (cancelled, or after the queue's timeout) leaves the queue at once and never runs.

A unit fails with what its `work` threw (it is passed on; such a unit commits nothing), or with a failure of one of
three types. The four classes every storage port names are `ponygirls.storage.StorageFailure`s, with the guarantee of
their class (`StorageFailureClass`); the engine's own failures are `ClickHouseFailure`s; the writers' queue and the
readers' admission fail with the runtime's `RuntimeFailure`.

| Failure | Type | When | What the caller may assume |
|---|---|---|---|
| `outcome-unknown` | `StorageFailure` | the commit was sent and the unit's deadline passed before it was resolved [5.2 step 6]; the engine closed while a commit was in doubt | the unit is whole or absent; while it lives the engine goes on resolving it and starts no other writing unit meanwhile |
| `conflict-with-writer` | `StorageFailure` | another commit holds the slot [5.2 step 4] | nothing of the unit exists; run it again |
| `unit-too-long` | `StorageFailure` | the unit outlived its duration: refused before its block was sent, by `not_stale`, or by a snapshot read's deadline | nothing of the unit exists |
| `unit-too-large` | `StorageFailure` | the block would exceed its rows or bytes, or the JSON form of one of its rows the bound of a row; refused before it was sent, at the commit or, for a row, already at a read beside which the unit's own rows would travel | nothing of the unit exists (rows it staged stay in their table under a stage that no row names, as after any failed unit); large data belongs in a staged table |
| `lease-ended` | `ClickHouseFailure` | the server's `lease` constraint refused the block | nothing of the unit exists |
| `store-unavailable` | `ClickHouseFailure` | the server or the network failed while no commit was in doubt, or the server restarted and the unit had not landed | nothing of the unit exists and none of its attempts can land; it may be made again later |
| `store-fault` | `ClickHouseFailure` | the log contradicts an invariant (a broken chain, a head that moved back, two headers in a slot); or something was thrown inside the engine after a unit's block was sent, so that it cannot say what became of that unit (whose caller is told `outcome-unknown`), and no unit may follow one that is not resolved | nothing of the unit exists; every later unit of the engine fails the same way; the service must stop: `engine.faulted` ends then, for a service to race with its serving (the engine ends nothing itself). After the first cause an engine opened anew over the store fails the same way, until the store is repaired; after the second it serves: that unit is whole in the log or absent, as after a crash of the process |
| `admission-full`, `admission-timeout`, `runtime-closed` | `RuntimeFailure` | the writers' queue or the readers' admission did not take the unit | the unit did not start |

### What an adapter does with them

The callers of the storage ports decide on a failure's class (`StorageFailure.classOf`) and name it in a log by the
code its store gives (`RetrievalStore.failureCode`, `StartFailure`); they never read what a backend reported. So:

- The four `StorageFailure`s pass through an adapter as they are. The shared indexing worker makes a unit again at once,
  within the attempt, after `conflict-with-writer` and after nothing else; Haystack answers `unit-too-large`
  `413 too-large` (final) and every other failure of the store `503 unavailable`, `unit-too-long` among them, as it
  answers PostgreSQL's statement timeout.
- `lease-ended` is no failure of the store: the adapter raises its port's refusal for it (the retrieval port's
  `stale-claim`).
- `store-unavailable` becomes the port's class for a store that may take the unit later, where the port has one
  (Chronicle's `Unavailable`: the attempt is not charged, the request is answered with `Retry-After`). A port without
  such a class leaves it as it is: its callers take a failure without a class for an unknown outcome, which is less
  than the engine knows and safe. It never becomes `conflict-with-writer`: the worker would make the unit again at
  once, against a server that is not there.
- `store-fault` is passed on and the service stops; nothing makes the unit again. The wiring of a service races
  `engine.faulted` with its serving and ends with the failure (Haystack: `stage=serve code=store-fault`, exit 1).
- A port's `failureCode`, and a service's `StartFailure.Known`, name `ClickHouseFailure.code` and `RuntimeFailure.code`
  beside the classes' codes, as `PostgresRetrieval.units` names its own kinds. Without that the engine's own failures
  are logged as `internal`.

### What a dropped scope leaves

Nothing in `control`. In the staged tables, every row that was inserted inside the scope: a staged `INSERT` is sent
when it is made and is not taken back. A stage that the scope recorded is abandoned with it: it takes no more rows and
no unit records it again, the same unit included. The put that would have named the stage is dropped with the scope,
so no row of any state names it, and no reader that keeps I5 (stage ids are taken from rows of the state) reads its
rows; `view.staged` and an adapter's statement would read them for a caller that passed the id all the same, as they
read the rows of any stage nothing names. They stay in the table until collection removes the rows of stages that
nothing names [5.8], which is not built. A stage that the scope opened and did not record is open as before.

## A start's wait for the server

`ClickHouseWait.await(endpoint, bound, report)` is for a service on this engine what `DatabaseWait.await` is for one
on PostgreSQL (restart-robustness spec §3): before its first use of the store a start asks `SELECT 1` in the
endpoint's database, as the endpoint's user, with the settings of every statement of the engine, until the server
answers with the row or `bound` has passed. One monotonic deadline bounds every attempt and pause; an attempt waits
5 s at the most and never beyond the deadline; the pause is 1 s; the default bound 120 s and the range one second to
one hour are `DatabaseWait`'s. It creates and reads nothing.

| The attempt met | Code | The wait |
|---|---|---|
| the server's row | | ends; after a wait `report` gets `database-wait ready seconds=<n>` |
| no complete answer (refused while the server starts, reset when it is killed, the attempt's time) | `clickhouse-unreachable` | goes on; `report` gets `database-wait code=<code>` for the first such attempt |
| a 200 that does not name the statement's query id, or holds something else than the row | `clickhouse-unreadable` | goes on |
| 502, 503, 504 | `clickhouse-<exception code>` if the answer names one, else `clickhouse-http-<status>` | goes on |
| any other answer: 516 a user the server does not know, 194 a wrong password, 81 no such database, 115 a setting the server's version does not know (all observed on 26.10.4.207) | the same two names | ends at once: `ClickHouseWaitFailure(code, timedOut = false)` |
| the password file cannot be read, or its password cannot be the value of an HTTP header | `credential-file` | ends at once: the runtime's `RuntimeFailure`; no attempt is sent |

At the bound, and never before it (a pause sleeps the nanoseconds asked, and what it left is slept again), it throws
`ClickHouseWaitFailure(<the last code>, timedOut = true)`. `ClickHouseStart.known` gives a
service's `StartFailure.classify` the code and the fixed text of that failure (`database-wait-timeout`,
`database-unavailable`: PostgreSQL's two texts) and the codes of `ClickHouseFailure`, so that a start line reads
`<service> failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure
message="database-wait-timeout"`. A server-side error of another status that would pass by itself (too many
simultaneous queries under 500, say) ends the wait and the start, as an SQLSTATE outside its list does for
PostgreSQL; the supervisor starts the service again. `ClickHouseWaitSuite` holds the table against scripted answers
and a clock the wait moves, and the first, second and fifth row against the owned server.

## An adapter's own statement

`view.select(SnapshotQuery(text, tables, parameters))(decode)` runs one `SELECT` of the adapter at the unit's snapshot,
in a reading and in a writing unit [5.5]. Each `SnapshotTable(name, kind, prefix)` is, under `name`, the unit's state of
one kind: one row per key (`key`, `body`, `s1`, `s2`, `n1`, `n2`, `t1` in microseconds, `a1`, `a2`), its newest version
at or before the head, without deleted keys, and with the unit's own puts and deletes in a writing unit. The engine
writes the tables as common table expressions before the text, appends `FORMAT JSONEachRow`, and passes its own
parameters (`snapshot_…`) beside the adapter's.

- May assume: all tables, statements and reads of one unit are of one state; filters, orders, aggregates and joins are
  exact and see newest versions only; text compares by its UTF-8 bytes.
- Must not: read `control` or `incarnation` by name (no snapshot predicate there); read staged rows other than through
  stages that rows of its declared tables name, in the same statement (I5); use the server's `now()` in place of
  `view.stamp`. It cannot write: the statement runs with `readonly = 2`.
- Limits: the deadline is enforced through the declared tables, so each must be read (the engine checks only that the
  name occurs in the text); a declared table reads every version of its kind under its prefix, whatever the statement
  filters; the statement carries its own `LIMIT`; a `Record` is read inside `decode`. The statement is one request:
  each of its parameters and each kind and prefix of its tables is a field of it, 1 000 at the most with those of
  every statement and each of at most 131 072 bytes as it travels; its text, with the tables the engine writes before
  it, is at most 262 144 bytes, and 131 072 as the request's line holds it in a writing unit with rows of its own
  under a declared table. One that the server would not take is refused with an `IllegalArgumentException` before
  anything is sent ("What one request may hold").
- A table of several prefixes (`SnapshotTable.under(name, kind, prefixes)`; the Chronicle design's M9) is one table:
  the rows of the kind under any of its prefixes, a key once, read in one pass with a term on the primary key for
  each prefix, where a table for each prefix is a read each. At most 128 prefixes.
- A time bound of its own (`SnapshotQuery(…, within = Some(bound))`, whole milliseconds): the statement travels with
  that bound as its `max_execution_time` in place of every statement's 20 s, the server ends it once it ran that
  long, and the read then fails `unit-too-long`, which ends the unit as a read after the snapshot's deadline does
  (observed on 26.10.4.207: HTTP 408 with code 159, after 1.00 s and 0.50 s for bounds of 1 s and 0.5 s). It is at
  most the engine's bound for every statement (`StatementLimits.serverSeconds`, 20 s in production): it ends a
  statement earlier and never lets one run longer. A larger one is refused with an `IllegalArgumentException` where
  the unit runs the statement, before anything is sent, and the unit goes on. The client waits for the answer as for
  any statement (25 s in production, five more than the engine's bound), and the server's end of the statement has to
  arrive while it still waits: a statement that the client gives up first fails `store-unavailable` where its bound
  promises `unit-too-long`, and runs on at the server. So the bound is also at most the client's wait less a second
  (`StatementLimits.AnswerMargin`), which is the smaller of the two only in an engine whose client waits less than a
  second longer than its server lets a statement run. There a bound equal to the wait was admitted before, the
  server and the client gave up together, and the caller was told `store-unavailable` (`SnapshotQuerySuite`: an
  engine whose client waits 3 s refuses a bound of 3 s, and a statement bounded at 2 s ends `unit-too-long`). The
  second is for the request's way to the server and the answer's way back; the server itself ended a statement
  within a millisecond of its bound (1 000.02 ms and 500.5 ms for bounds of 1 s and 0.5 s, the host under load). It
  does not cover a request that takes long to arrive, a unit's own rows of many megabytes beside the statement: such
  a statement can still fail `store-unavailable`. A statement without a bound of its own that the server ends at 20 s
  fails `store-unavailable`, as before.
- Fails `unit-too-long` after the deadline and `store-unavailable` otherwise, with the server's exception code when the
  server refused the text (62 for a syntax error). Either ends the unit: it will not commit.
- Is answered as it is written, as the engine's own statements are ("Settings it relies on"): no profile and no session
  leaves out, reorders or reshapes its rows, or answers an aggregate over nothing without its row or with a `NULL`. A
  statement that depends on another setting of SQL's meaning (`join_use_nulls`, `union_default_mode`) names it in a
  `SETTINGS` clause of its own.

## Several reads in one statement

`view.getAll(keys, ranges)` reads every key as `get` reads it and every range as `range` reads it, in the unit's state
and in one statement (X2 of the Chronicle design's section 7, its 4.4): `Found(keys.map(get), ranges.map(range))`, with
a writing unit's own puts and deletes applied as the two apply them. A unit that compares six rows before it writes is
then four statements whatever it compares: the opening read, the reads, the block, the read-back.

- **One pass.** The statement reads `control` once, by a condition on its primary key: the keys as one set of
  `(kind, key)` tuples, each range as a term `kind = … AND startsWith(key, …)` with its bound. It takes the newest
  version of each key at the snapshot, leaves out the deleted ones, and returns the rows of the keys and, of each
  range, its first rows in its order. A range costs a read of every version under its prefix, whatever its limit, as
  a declared table does.
- **The unit's own writes** are applied on this side of the wire: a key the unit wrote is not asked (a call whose keys
  are all the unit's own, and that asks no range, sends nothing); of a range the server is asked as many rows as its
  limit and the unit's own writes inside it, each of which can take one committed row out of the range, and the unit's
  puts and deletes are then laid over them in the order of the keys' UTF-8 bytes, the server's order.
- **Framing.** The answer is one row whatever was found (an aggregate without a key): `weight` and ten arrays of one
  length. A key that is absent is told by that row not holding it, never by a row that is missing. No row, more than
  one, a body cut short, a row of another statement, a key that was not asked for, one key with two values, and rows
  that do not measure what `weight` says are no answer: the read fails `store-unavailable`, and the unit with it.
  No tuple leaves the statement, so no setting of how a tuple is written shapes the answer.
- **Bounds** (`ReadLimits`). One call asks at most 256 keys and 64 ranges. Its statement is one request, which the
  server takes within its limits ("What one request may hold"): each kind, key, prefix and bound travels in at most
  131 072 bytes, and the line of the request, which holds them all, in 1 048 576. And the rows its statement returns
  measure at most a sixth of the engine's answer bound (`EngineConfig.maxAnswerBytes`; the measure is a block's, 512
  bytes a row and its text in UTF-8; a sixth, because JSON may write a byte as six: 10.6 MiB in production). Beyond
  the keys, the ranges or what the server takes of a request, the call is refused with an `IllegalArgumentException`
  that names the bound, before anything is sent: the caller asked too much. The bound of the rows depends on what the
  store holds, which a caller cannot know beforehand, so its refusal has a type of its own,
  `AnswerTooLarge(measured, most)`: it is told by the answer itself, whose row then holds the weight and no rows, and
  an adapter that matches the type reads the same keys and ranges by `get` and `range`, or in smaller calls. (The
  type is an `IllegalArgumentException` too, as the refusal was before it had one: match it first.) Neither refusal
  is a failed read: the unit goes on. (Until the limits of a request were tried on a server the engine bounded a
  call's statement and parameters together at 262 144 bytes, which is the server's bound for a statement's text
  alone: a call beyond it is answered.)
- **Why 256 keys and 64 ranges.** The server's limit is on the fields of a request, 1 000, and the engine keeps it
  for every statement ("What one request may hold"). The two numbers are what a caller can count before it calls,
  and they are held against that limit by the count itself: a call's request has the 37 fields of every such
  statement of the engine (its settings and its query id), three of the snapshot and the bound, and its parameters:
  one for each kind among the keys, one for each key, three for each range, four when it has a bound. The largest
  call, every key of a kind of its own and every range beyond a key, is 808 fields (`ReadLimits.LargestCallFields`:
  counted on the statement the engine builds for that call, as the client counts the fields of every request, so
  that it follows whatever the engine comes to send with every statement; were it more than the server takes, no
  engine would start). `EngineSuite` sends that call to the owned server and holds it equal to the same reads one
  by one. The first form of the bound, 1 024 keys and 128 ranges, had not been sent to a server; sent, it is refused
  (1 449 fields). A larger read is several calls; more in one call needs keys that travel otherwise than as a
  parameter each.
- **Fails** as `get` and `range` do: `unit-too-long` after the snapshot's deadline, `store-unavailable` otherwise.

What it costs against the same reads one by one, through the engine, in reading units (a temporary suite of slice
X2, kept with its output under `.local/storage-ports/evidence/engine-reads-and-scopes/`; the nixpkgs server
26.10.4.207, `control` of 263 964 rows in one part, 150 units of each shape, every unit with keys and ranges of its
own so that no statement is sent twice, the two ways in alternating order; "rows" is what the server says it read):

| Reads of a unit | Statements: one by one / in one | Rows the server read, median | One by one, ms, p50 (p90) | In one statement, ms, p50 (p90) |
|---|---|---|---|---|
| 2 keys | 2 / 1 | 32 518 / 16 259 | 16.3 (29.1) | 16.1 (22.2) |
| 6 keys | 6 / 1 | 97 376 / 48 415 | 55.0 (71.5) | 23.8 (31.3) |
| 6 keys and a range of 10 rows | 7 / 1 | 108 688 / 55 815 | 62.0 (96.2) | 25.4 (35.8) |
| 8 keys and 2 ranges | 10 / 1 | 149 185 / 75 624 | 111.4 (146.7) | 37.8 (50.3) |
| 64 keys and 16 ranges | 80 / 1 | 1 188 451 / 232 005 | 754.0 (1 055.2) | 94.4 (126.2) |

The host's 1-minute load was 61 when the run began, 56 to 60 during the first four shapes and rose to 95 during the
last: the figures show the order of the gain and no more. Two keys cost what two key reads cost; from six rows on the
one statement takes less than half the time, and it reads about half the rows (a key read took two granules here,
the one statement one for each key).

## What one request may hold

A statement is one request of ClickHouse's HTTP interface. The line of the request holds a field for the statement's
query id, for each setting and for each parameter, and beside rows or external data also for the statement and for
each table's structure and format. The server takes a request within limits, most of which it applies before it reads
the statement. The engine applies them where a statement becomes a request (`ClickHouseClient`, the one place every
statement passes, the engine's own and an adapter's), and refuses a statement beyond one with an
`IllegalArgumentException` that names the limit, before anything is sent: the caller asked too much, a read so
refused has not failed, and its unit goes on. Sent, such a request is answered by an error of the server, which the
engine can only tell as `store-unavailable`: the failure of a store that may take the same statement later, and one
that ends the unit.

| Limit (`RequestLimits`) | The server takes | Beyond it the server answers | Its setting, and where the server reads it | What can reach it |
|---|---|---|---|---|
| the fields of a request's line | 1 000 | HTTP 500, code 1000, "Too many form fields" | `http_max_fields`, of its configuration | an adapter's own statement, by its parameters and its tables' kinds and prefixes (eight tables of 128 prefixes are 1 071 fields). Several reads in one statement stay below it by their own bounds (808); every other statement of the engine has a number that no caller changes (48 for a commit: the statement and its id, 4 of every statement, 11 overflow modes, 20 settings sent as written and 11 of the commit's own) |
| a field's name as the line holds it | 4 096 bytes | HTTP 500, code 1000, "Field name too long" | `http_max_field_name_size`, of its configuration | nothing the engine sends: its names, and those of an adapter's parameters, are 70 bytes at the most |
| a field's value as the line holds it | 131 072 bytes | HTTP 500, code 1000, "Field value too long" | `http_max_field_value_size`, of its configuration | a kind, a key, a prefix or a bound of a read; a parameter of an adapter's statement; the namespace, the source and the stage of a staged read; and an adapter's statement itself in a writing unit with rows of its own under a declared table, where the statement is a field of the line |
| the line of a request (its target: `/?` and the fields) | 1 048 576 bytes | HTTP 400 without a code, "HTTP request URI invalid or too long" | `http_max_uri_size`, of its configuration | several reads in one statement and an adapter's statement, by their keys, prefixes and parameters together |
| a statement's text | 262 144 bytes | HTTP 400, code 62, "Max query size exceeded" | `max_query_size`, of the statement | an adapter's statement: its text with the tables the engine writes before it |
| the rows beside a statement (external data), those of all its tables | 1 073 741 824 bytes | HTTP 500, code 290 | `http_max_multipart_form_data_size`, of the statement | a range read and an adapter's statement in a writing unit, by the unit's own rows of the kinds they read, in their JSON form |

Each number was found on 26.10.4.207 at the server's defaults, by a request at it that the server answered and one
beyond it that the server refused (`.local/storage-ports/evidence/engine-request-limits/probes/`, raw requests of the
engine's shape), and `RequestLimitsSuite` holds each through the engine: the statement at the limit is sent and
answered by the owned server, one byte or one field more is refused before anything goes out, and the same request
with that byte or field, sent past the engine, is refused by the server (for the rows beside a statement, at a low
value of the setting that the statement carries: rows of a gibibyte were sent once, by the probe). The fields are
counted alike whether the statement travels alone, beside rows or beside external data, whose parts are counted
apart.

**Sizes are of what travels.** In a request's line a letter, a digit and `.`, `-`, `*`, `_` are a byte each and so is
a space; every other byte of a text's UTF-8 form is three (`%XX`). A `String` parameter is escaped first, so a
backslash is six bytes and a tab, a line break or a NUL four. A kind, key, prefix or bound of 21 845 bytes always
fits a field; one of ASCII letters and digits fits up to 131 072; a euro sign is nine bytes and an emoji twelve.

**What no read could name is not written.** A row under a kind or a key beyond the bound of a field could be
written, since a block's rows are the body of its request; but no `get`, no `getAll` and no range beyond that key
could ask for it, and a caller that pages a range by its last key could not step past it. So every member that takes
a kind or a key to write refuses one that travels in more than 131 072 bytes, by the measure of a read's field and
under the same limit's name, with an `IllegalArgumentException` where it is called, like a malformed row: `put` (the
row's kind and key) and `delete`, inside a scope as outside one; and `Staging.open` for a stage's namespace and
source, which a staged read names (a stage's id is the engine's own, as are a slot's key and the names of the
tables beside a statement). Nothing else of the engine takes a kind or a key to write.

**Where the server reads a limit, and why the engine sends none of them.** The four limits on the line are the
server's own, of its default profile, which is its configuration: the server reads a request's line before it knows
the user or any setting. With each of the four at another value in the request itself, in a session, in the user's
settings and in a settings profile granted to the user, the limit stayed where it was; a server started from a
written configuration whose default profile holds lower values refuses exactly beyond those. So the engine cannot
send them, and a server whose configuration lowers one refuses requests that the engine sends, as
`store-unavailable` for the unit (the managed provider's default profile is empty: `nix/clickhouse/README.md`).
`max_query_size` and `http_max_multipart_form_data_size` are settings of a statement: the request's own value holds,
a session's or a profile's where the request has none. The engine sends neither. Its rule is for a setting by which
the server answers a statement 200 and otherwise than it is written ("What a profile or a session of the server can
change"); a profile that lowers one of these makes the server refuse a statement that the engine admits, with an
error and its code, and the caller gets `store-unavailable` (observed through the engine with each lowered in a
session: a key read under `max_query_size = 300` fails with code 62, a range read with a unit's own row beside it
under `http_max_multipart_form_data_size = 10` with code 290). No answer is misread; it is the server's
configuration refusing the engine, as under the other settings with which the server fails a statement.

**What concerns a block: a row's JSON form.** The rows of an `INSERT` are the body of its request and no field of
it: none of the limits above is on a unit's block, a staged `INSERT` or a registration, whose lines no caller
changes (a block of one row of 256 MiB less two kibibytes landed). One limit of the server is on the rows themselves:
a JSON object of more than 536 870 912 bytes is refused with HTTP 400 and code 117
(`input_format_json_max_object_size`, a setting of the statement), in a block, in a staged `INSERT` and in rows
beside a read alike. A unit within its byte bound can hold such a row: `UnitLimits.bytes` measures a row's text,
and JSON writes a quote or a backslash in two bytes and a control character in six, so 85 MiB of control characters
are a line of 512 MiB. A block with such a row is refused at every attempt, which the protocol takes for an attempt
of unknown outcome and sends again ("Open points").

So a row's JSON form has a bound of its own, `UnitLimits.rowJson`: 536 870 848 bytes for the row's line as it
travels, in the unit's block and in the unit's own rows beside a read, the digits of its slot apart (the slot is the
engine's, and another one when a block is sent again after a used-up token: a row is within the bound in every slot
or in none). A unit with a row beyond it fails `unit-too-large`, where the row's line is built and before anything
of it is sent: at its commit; or already at a range read or an adapter's statement beside which the row would
travel, which fails so and ends the unit as a failed read does (the same row's line in the block is longer, so the
unit could not commit either). `unit-too-large` and not an argument's refusal at `put`: the measure is of the line
as it is sent, which exists when the block is built; it is the class a unit over its bytes gets, with the same
guarantee and the same answer of every caller (final; Haystack's `413`); and what the caller does is the same,
large data belongs in a staged table. The measure is not the value's length: a body of 683 bytes that are control
characters is a line beyond 4 096.

The engine sends the server's limit with every statement that carries a unit's rows, the block (a void header too)
and a range read or an adapter's statement beside which the unit's own rows travel, at its bound and 64 bytes
(`UnitLimits.RowJsonRoom`: the twenty digits a slot may have, with spare; the server measured a block's row at
exactly its bytes, and the two bytes an earlier probe reported were its own slot gaining a digit between two
sends; in production that is the server's default). By the engine's rule
a setting travels when it shapes an answer or a write, and this one does more than fail a statement: lowered in a
profile below a row that the engine admits, it turns a unit that would commit into one that is in doubt for good,
with no writing unit after it (`ProfileSuite`, a session with the setting at 1 000 and a row of 2 000 bytes: without
the engine's own value the caller got `outcome-unknown` and the writer did not end the unit). A staged `INSERT` does
not carry it and its rows have no bound of the engine's: a staged row beyond the server's limit is refused, the
`INSERT` fails `store-unavailable` and its stage is abandoned, which is definite. No other setting decides the
same for any of the three (`.local/storage-ports/evidence/engine-request-limits/x2c/probes/json_object_probe.*`:
for each kind of rows the least value under which the server takes them, by bisection).

## The commit protocol

Section 5.2 of the design, as written. A writer registers under a fresh session id (one `INSERT INTO incarnation`,
never repeated, an unacknowledged id abandoned), always before it reads a head. A unit opens with one statement that
returns the head and the server's clock, checks that the headers since its last known head form a chain, runs `work`,
and sends one block (header and row versions) under the token `slot-<head+1>`. Then it reads the slot back: its own
commit id (committed), another (conflict), nothing (the token is used up: the next slot, same `prev`). A refusal of its
only attempt ends it (`lease`, `not_stale`, `registered`). An attempt of unknown outcome is repeated unchanged until the
server answers; a repeat refused `registered` is the restart exit (a fresh id, one read of the slot, no void header), a
repeat refused `lease` or `not_stale` is the close (read the slot and, if it is empty, decide it by a void header under
the same token and session id).

Readings of the text where it leaves a choice, each the more cautious one:

- A unit that was in doubt stays so when it moves to the next slot after a used-up token; a refusal there runs the
  close rather than ending the unit at once.
- The next slot after a used-up token is taken as a repeat is sent: after the pause between two attempts, with the
  caller told `outcome-unknown` once the unit's deadline has passed, and not at all by a closing engine. Against a
  server whose answers are true the slots end at the first free token, or when `not_stale` refuses the block. A store
  that acknowledges every block and shows every slot empty keeps the writer taking slots at that pace until the engine
  is closed, as a store that loses every answer keeps it repeating (the design's section 11, e).
- "Any other error" [step 6] is taken literally: an answer that is neither 200 nor one of the three refusals, also a 200
  that cannot be read (cut short, without its column, an intermediary's page) and an answer that does not name the
  statement's query id, leaves the attempt's outcome unknown. A server that keeps answering a commit so keeps the unit
  in doubt and the writer stopped until the error ends or the bound refuses the repeat (the design's section 11, e).
  Whatever goes wrong after the block was sent, the caller is told `outcome-unknown` or the resolved outcome, nothing
  else.
- "The unit's deadline" is the engine's reading of time before the opening statement was sent plus the unit's
  duration. The server's bound counts from its stamp, slightly later, so a repeat sent just after the caller was told
  `outcome-unknown` can still land.
- A writer that has checked nothing yet (the first unit of a process) has no last known head: it checks the chain
  from the first header that is there [5.8], page by page (10 000 headers per statement). It does so before the unit
  opens and then reads the head anew, as does a writer that fell more than a page behind beside another one: the scan
  is bounded by its statements' deadlines, not by a unit's duration, and what it has checked stays checked when a page
  fails (the unit then fails `store-unavailable` before its `work` ran). A unit itself checks at most the page of
  headers that landed since. The scan reads every header once per process, so its cost grows with the log until
  collection (5.8) exists: 1 000 000 headers took 101 statements and 1.0 s here (9 ms per page at the median, 27 ms at
  the most; the nixpkgs server, a plain HTTP client, the host under load), to which the engine's decoding adds.
- After the only attempt was refused `registered`, the fresh id is registered at the start of the next unit, before
  its opening read ("only together with reading the head" [5.1]).
- The void header's commit id is `<the unit's>/void`; it relies on no lease.

## Settings it relies on

| Setting | Where | Why |
|---|---|---|
| `non_replicated_deduplication_window = 100000` | `control` | the slot's token is a put-if-absent only inside the window [2.2]; I2 for every block that can still arrive [5.2] |
| `fsync_after_insert = 1`, `fsync_part_directory = 1` | `control` | a new part is not synced by default [2.1]; "durable when the effect ends" (P10) |
| `enable_block_number_column = 1`, `enable_block_offset_column = 1` | `control` | what lightweight deletes need [5.1, 5.8]; the suites use `_block_number` to check that a unit is one block |
| `CONSTRAINT registered`, `not_stale` (60 s), `lease` | `control` | the server refuses a stale writer's block itself (I7) [5.1, 5.4] |
| `ENGINE = Join … SETTINGS persistent = 0` | `incarnation` | a registration is lost with the server, so an id is known to exactly one incarnation [5.2] |
| `non_replicated_deduplication_window = 10000` | staged tables | drops a staged `INSERT` delivered twice under its token; nothing else depends on it [5.1, 5.7] |
| `fsync_after_insert = 1`, `fsync_part_directory = 1` | staged tables | a durable `control` row must not name staged rows a power loss could take: the design's 5.1 corrected (its "Corrections from the implementation") |
| `async_insert = 0` | every statement | the default is 1 in this version [2.1] |
| `wait_end_of_query = 1` | every statement | the status then tells of an error late in a statement [2.8]; observed here: 500 with the exception code, and without it 200 with a broken body |
| `max_execution_time` (20 s) | every statement | a statement the client gave up is not stopped by that [2.8]. An adapter's statement with a bound of its own sends that bound instead, once |
| `query_id`, a fresh one | every statement | an answer counts as the server's only if it names the statement's query id in `X-ClickHouse-Query-Id`. Measured [E20]: each sent under an id of its own, the engine's 26 kinds of statement (`CREATE TABLE`, `INSERT`, `SELECT`, an adapter's under `readonly = 2`) and its three refusals by a constraint were answered under that id in each of five framings: as the engine sends them; with `send_progress_in_http_headers` off and on; with `wait_end_of_query` off, progress headers off and on. So were four statements on one kept connection. A refusal arrives as 500 with code 469, and as 200 with the code in a header when progress headers are on. A proxy's own 200, and the answer to another statement, name no such id |
| `timeout_overflow_mode`, `read_overflow_mode`, `result_overflow_mode`, `group_by_overflow_mode`, `sort_overflow_mode`, `set_overflow_mode`, `join_overflow_mode`, `transfer_overflow_mode`, `distinct_overflow_mode`, and the two `…_leaf` modes, all `throw` | every statement | with `break` (or `any`) a statement that reaches a limit answers 200 with a part of its result, or none, which would read as a smaller state; sent explicitly so that no profile of the server decides it |
| `use_query_cache = 0`, `run_query_in_background = 0` | every statement | an answer is made for this statement, after it ran: with the first a slot was read as it had been read before a block landed in it; with the second an `INSERT` was answered 200 before it was written, and a refused one 200 as well [E21] |
| `format`, `input_format`, `output_format`, `compression` (all empty), `output_format_json_array_of_rows = 0`, `framing_output_format = None`, `http_response_headers = {}` | every statement | the statement's own `FORMAT` clause holds, for its rows and its answer, and the answer's body and headers are the server's plain ones. Otherwise: answers the engine cannot read, or reads as "no row" (`output_format = Null`); an `INSERT` acknowledged that stored nothing (`input_format = TSVWithNames` and 15 more); a constant where the query id belongs [E21] |
| `empty_result_for_aggregation_by_empty_set = 0`, `aggregate_functions_null_for_empty = 0` | every statement | an aggregate over nothing answers its row, without a `NULL`: the read of an empty slot and an empty page of the chain are a row. With the first set, an empty slot answered no row and the read was asked again without end; `groupArray` is `[]` either way, the second changes an adapter's `sum` and `max` to `null` [E21] |
| `limit = 0`, `offset = 0`, `order`, `sort`, `select`, `additional_result_filter` (all empty), `additional_table_filters = {}`, `implicit_table_at_top_level` (empty) | every statement | the rows of an answer are those the statement selects, in its order: with them set, a range read answered one row of two, or in the reverse order, a point read no row, the opening read head 0 over a log of three slots [E21] |
| `data_type_default_nullable = 0` | every statement | the tables `createTables` makes have the columns it names: with it set, `incarnation` was made with `Nullable` columns [E21] |
| `insert_deduplication_token = slot-<k>`, `insert_deduplicate = 1`, `deduplicate_insert = enable` | the commit | one block per slot [2.2, 5.2 step 3]. On 26.10 `deduplicate_insert` decides before `insert_deduplicate` is asked: with `disable` in a session, two units' blocks landed under one slot's token [E21] |
| `max_insert_block_size = 1048449`, `max_insert_block_size_bytes = 0`, `min_insert_block_size_rows = 1048449`, `min_insert_block_size_bytes = 268402944`, `use_strict_insert_block_limits = 0` | the commit | one body is one block (I1) [2.1]: the thresholds a unit's bounds are taken from. With smaller ones in a session a unit of 40 row versions came in 40 blocks [E21] |
| `max_threads = 1`, `max_insert_threads = 1` | the commit, a staged `INSERT`, point reads | thread counts derived from the cores cost milliseconds per small statement [2.7]; 8 to 14 ms per staged `INSERT` on 128 cores [E19] |
| `max_threads = 1` | several reads in one statement | as a point read: the statement is for the rows a unit compares, not for a scan |
| `input_format_json_max_object_size = 536870912` (the bound of a row and its room) | the commit; a range read and an adapter's statement beside which a unit's own rows travel | the server refuses a JSON object beyond it, and a block so refused is in doubt for good: the engine bounds a row below it and no profile lowers it under that bound ("What one request may hold") |
| `insert_deduplication_token = <stage>/<n>`, `insert_deduplicate = 1`, `deduplicate_insert = enable` | a staged `INSERT` | a token of its own [5.2 step 2, 5.7]; a staged `INSERT` delivered twice landed twice with `deduplicate_insert = disable` in a session [E21] |

### What a profile or a session of the server can change

A setting sent with a statement holds for that statement, whatever a settings profile of the user or a session says; a
setting the statement does not send takes the profile's value. Experiment 21 of the design
(`docs/drafts/20261130-1730-clickhouse-storage-design/21_profile_settings.py`, on 26.10.4.207) looked for every setting
by which that changes what the engine reads or writes: each of the 1712 settings of `system.settings` that are not
obsolete, not free text and not sent by the engine already, at 3254 other values (a Bool toggled; a number as 0, 1 and
2; an enumeration at each of its values; chosen values of 24 further settings, free text among them; `format`,
`input_format` and `output_format` at every format the server knows), was added to each of the engine's 19 reads, to a
commit with another unit's block under the same token, to a staged `INSERT` sent twice, to a registration and to the
three `CREATE TABLE` statements. The engine now sends every setting by which a statement was answered 200 and otherwise
than without it (the rows above marked [E21]), and with them a user whose profile holds any of these settings at another
value is answered as a user without one (the experiment's last phase; `ProfileSuite` does the same through sessions).

The reads the engine got since are scanned the same way, as the engine sends them now: 14 statements, so 33 reads in
all. Several reads in one statement: by keys of which some are there, by ranges of which some hold rows, and by both;
by keys that are not there, by ranges that match nothing, and by both; and with rows found that measure more than the
call may be answered. A declared table of several prefixes: its rows and aggregates over it; the same over no row;
with a unit's own rows beside it; and left without a row by the unit's own delete, its rows and aggregates over it.
The scan is `.local/storage-ports/evidence/engine-request-limits/scan/21y_reads_scan.py` with its output, on
26.10.4.207 (slice X2b). It extends the scan of slice X2's follow-up, whose six statements all found rows, where
experiment 21 had paired each read with one that finds nothing; and whose request with a unit's own rows had been
built at head 0 and replayed at head 3, so that the unit's rows lost to the committed ones. The statements are the
requests the engine itself built, at the head of the scan's log, replayed, and each of the 1692 settings that they do
not send themselves, at 2930 values, was added to each of them, 40 985 statements. No setting changes what the engine
reads of them but `filter`, which was known and which no request replaces, so nothing was added to what the engine
sends. With `filter = 0` the seven statements of several reads answer no row, which is no answer for them (the read
fails `store-unavailable`), a table of several prefixes has no rows, as every declared table has none under it, and
an aggregate over it has no row. Eight settings spell the answers otherwise (below).

The statements that find nothing are where experiment 21 had found the two settings of an aggregate over nothing. As
a control of the scan it was run once more with those two taken out of the requests, and found both, on those
statements alone: with `empty_result_for_aggregation_by_empty_set = 1` several reads that find nothing answer no row
(no answer: the read fails) and an aggregate over an empty table answers none, while every statement that finds rows
answers as before; with `aggregate_functions_null_for_empty = 1` the same aggregate holds a `null`. `ProfileSuite`
holds the reads that find nothing under every setting the engine sends.

Examined and not sent:

- `output_format_json_quote_64bit_integers`, and `compatibility` at ten versions, which moves it: integers travel as
  strings, and the engine reads both spellings. Nothing else of the reads and the writes changed under `compatibility`
  (at `20.8` the server failed one read).
- `max_block_size`, `group_by_two_level_threshold`, `group_by_two_level_threshold_bytes`,
  `force_aggregation_in_order` and `serialize_string_in_memory_with_zero_byte`: the rows of the keys of several reads
  in one statement come back in another order. The order is no part of that answer: the engine takes the rows of the
  keys by kind and key, and orders the rows of a range itself. `output_format_json_escape_forward_slashes`: a `/` of a
  text travels with or without a backslash, which is one text. `ProfileSuite` reads several keys of several kinds
  under each of the six, and under 64-bit integers in quotes, in a session: each answered that statement with
  another body here, and the engine read the same rows.
- `output_format_json_named_tuples_as_objects`, `date_time_output_format`, `date_time_input_format`,
  `session_timezone`, `extremes`, `join_use_nulls`, `prefer_column_name_to_alias`, `input_format_allow_errors_num`,
  `apply_deleted_mask`: no answer and no stored row changed. Of every other scanned setting the same holds, or the
  server failed the statement (82 settings on the reads, 56 on the writes, 52 on the `CREATE TABLE`s), which the engine
  tells as `store-unavailable`.
- `max_query_size`, `http_max_multipart_form_data_size`: limits on what a request may hold, which a statement's own
  value would replace ("What one request may hold"). Lowered in a profile, each makes the server refuse a statement
  that the engine admits, with an error and its code (62, 290): no 200 changes, and the read so refused fails
  `store-unavailable`. `input_format_json_max_object_size` was of their kind until the engine bounded a row by it:
  it travels with a unit's rows now, and is left to the profile for a staged `INSERT`, which fails definitely.
- `filter`: a wrapping `WHERE` over every `SELECT`. No parameter of a request replaces a profile's (the server joins
  them by AND, and an empty one is refused); only a `SETTINGS` clause inside the statement does, which the engine does
  not write into an adapter's text. See "What remains".
- `use_query_condition_cache`, on by default in this version: for a part and a condition the server remembers the
  granules that hold no matching row and skips them in later statements with that condition. By the rule above it
  does not travel: it shapes no answer and no write. A part never changes, so what a condition did not match in a
  part it never matches there; the condition's constants are part of what is remembered (a statement's parameters are
  constants by then: the same statement with another key or another head is another condition); and a condition
  whose set comes from a subquery, from external data or from a scalar subquery is not remembered at all. Observed
  on 26.10.4.207 with the setting on and off, the answers equal (`…/evidence/engine-reads-and-scopes/probes/`,
  slice X2): a parameter and a tuple list of parameters each left one entry in `system.query_condition_cache` per
  value and answered the next value rightly; a set from a table that then changed, a set from external data that
  then changed, a scalar subquery and `has` over a scalar subquery's array left none. What it changes is what a
  repeated statement costs, which is why a measurement must not repeat a statement (the Chronicle design's section
  1). It will have to be looked at again with collection [5.8], when rows of a part are deleted in place.
- `send_progress_in_http_headers`, and `http_wait_end_of_query`, the server's own switch for the `wait_end_of_query`
  the engine sends: they change how an answer is sent, not what it says. With progress headers the server sends a
  refusal under status 200 with the exception code in a header, which the client reads as the refusal it is, and it
  names the statement's query id as without them [E20]. `ProfileSuite` runs a commit, reads with and without rows and a
  refused unit under each in a session.

Not examined: 79 free-text settings without a chosen value (the experiment lists them: schemas, delimiters and names of
other formats and engines), every pair of settings but those named above (the scan sets one at a time; the query cache
needs `query_cache_nondeterministic_function_handling` beside it to pass the opening read, and block formation two
thresholds), and what no setting replaces: a row policy on the engine's tables, a constraint that pins one of these
settings at another value (the server then refuses every statement), a quota. The settings are those of 26.10.4.207.
A server of another version may not know one of them, and then refuses every statement (an unknown setting is
answered 404 with code 115 [E20]), or may know further ones: the experiment is run again when the server's version
changes. `apply_deleted_mask` will belong to the settings sent once rows are deleted (5.8): no row is, today.

What the durability of staged tables costs, per staged `INSERT` at the median, one thread per statement (experiment
19 of the design, `19_staged_fsync.py`, run on the owned server both ways while the host was under load; the same rows
into two tables that differ in the two settings only):

| Staged `INSERT` | Native 26.10.4.207, root disk: without / with | Docker 26.10.4.207, 4 CPUs, data volume: without / with |
|---|---|---|
| 3 chunks, 3 KiB | 3.5 / 16.5 ms | 3.0 / 10.3 ms |
| 1 chunk, 1 KiB | 3.6 / 17.0 ms | 2.9 / 9.5 ms |
| 64 vectors of 1024 dimensions, 671 KiB | 8.8 / 17.2 ms | 8.3 / 12.2 ms |

So 4 to 13 ms more per staged `INSERT`, as for a commit [2.1: 5 to 15 ms]. A Haystack item commit of the design's
measurement (8 statements, one of them staged, 42 to 66 ms) becomes that much longer.

Facts about ClickHouse 26.10.4.207 that the code depends on and the design does not state, each pinned by a case of
`ClientServerSuite` or `EngineSuite`:

- Instants travel as epoch seconds in ten digits with a fraction (`0000000005.001`), not as the local times the
  design's prototype sent (`toString(now64(3))`): a local time is read back in the server's zone and is ambiguous when
  the clocks are set back, which would move a stamp or a lease by an hour. Fewer than ten digits are read as a date.
  The last such instant is 2286-11-20, which is what "the far future" of a unit without a lease is here.
- The deadline of a snapshot read is a scalar subquery (`(SELECT throwIf(now64(3) > …)) = 0`). A plain condition is
  not evaluated when no row reaches it.
- A unit's own rows reach a set read as external data in the request's body (the table `overlay`), whatever their
  number: one form, not two [5.5].
- A 200 without a row is not an answer where an empty result would have a meaning. Per statement of the protocol:
  the opening read (head and stamp) and the stamp of the close are one row by their form, and exactly one row is
  required; the read-back and the slot reads of the close and of the restart exit select `groupArray(commit_id)`, one
  row whatever the slot holds, so an empty slot is a row with no id; a page of the chain is one row of two arrays, so
  "no header" is a row with empty arrays; the registration, the commit and a staged `INSERT` read nothing and are
  acknowledged by a 200 with an empty body; several reads in one statement are one row of arrays, so "no such key" is
  a row that does not hold it. Zero rows, or more than one, on a framed read is `Answer.Unreadable`: the
  statement is asked again (a slot, the stamp) or the unit fails `store-unavailable` before its block is sent (the
  opening read, the chain). Before this a 200 with `Content-Length: 0` on the read-back of a block that had landed made
  the writer send the block again for the next slot, and two headers named one `prev`. The server's own causes of a
  200 without its row, a limit that breaks a statement off and a profile's
  `empty_result_for_aggregation_by_empty_set`, are removed by the settings above.
- An answer is the server's answer to a statement only if it names the statement's query id (experiment 20 of the
  design, `20_answer_headers.py`: of its own headers ClickHouse sends `X-ClickHouse-Query-Id`, `X-ClickHouse-Summary`,
  `X-ClickHouse-Server-Display-Name` and `X-ClickHouse-Timezone` on every 200, `X-ClickHouse-Format` on a `SELECT`
  only; the query id is the one the client sent, so it also ties an answer to its statement). A 200 that does not is
  `Answer.Unreadable` whatever its body, and a refusal that does not is a failure (a refusal is believed as finally
  as a 200, and an intermediary can forge or misdirect one as well: a unit refused by an answer that was not the
  server's would be told absent while its block may land): a commit so answered stays in doubt
  and its block is sent again under the same token; a read so answered fails its unit, also a read of data (`get`,
  `range`, `staged`, `select`), where a 200 without a row used to read as "nothing found". Before this a proxy that
  answered one commit `INSERT` with an empty 200, without passing it on, made the writer take the slot for used up and
  commit in the next one while the slot's token was still free on the server: a second writer at the same head
  committed there, two headers named one `prev`, and every engine that checked the chain failed `store-fault`
  (`FaultSuite`).
- What remains believed. An intermediary that copies the request's query id into an answer of its own: it has to read
  the request for that, which no cache, health page or misdirected answer does. A profile's `filter` that is false of
  some rows and names no column: one that names a column fails the opening read of every unit, which has only `head`
  and `stamp`, and one that is false of that read's row leaves it without a row (`store-unavailable` either way,
  [E21]); several reads in one statement are one row as well, and fail without it, where a key read, a range read and
  a declared table read no rows. And the server's own configuration beyond settings (see "What a profile or a session
  of the server can change").
- A unit's byte bound is the engine's own measure of its block (512 bytes per row version plus its text in UTF-8), an
  upper bound of what the server reports as written for the same block. Which measure the server applies at 256 MiB
  was not examined.

## The client

ClickHouse's HTTP interface through the JDK's `java.net.http.HttpClient` (HTTP/1.1, no redirect, no proxy), circe for
`JSONEachRow`. No library was added. Why this one and not `http4s-ember-client`: the ports' `work` functions are
synchronous, so the protocol is synchronous code over one blocking port (`Wire`); with Ember every statement inside a
unit would be an effect run to its end from a blocking thread. Manure and Rites already ship the JDK client in their
native images, with no reachability metadata for it. No native image was built with this module.

Credentials. The user and the password travel as HTTP headers. `Endpoint.validate` refuses a user with a control
character or one beyond U+00FF. The password is read from its file for each request, and one that cannot be the value
of a header (a control character other than tab, a character beyond U+00FF) is refused there as a file that cannot be
read is (`WireLost.Reason.Credential`: `store-unavailable` for a unit, `credential-file` for a start's wait), before a
request is built: the JDK client's own refusal quotes the value, and never leaves the wire. `WireSuite` holds the rule
equal to the client's.

Repeats. The JDK client repeats a request on its own in two cases: once when the connection attempt fails, before any
byte was sent (this cannot be turned off per client; nothing was sent); and once when a kept connection closes before
an answer, for `GET` and `HEAD` only. Every statement here is a `POST`, and its body can be sent once: a second
subscription to it fails the exchange. `WireSuite` shows both halves against a scripted server: the JDK client alone
sends a `GET` twice in that case, and the wire, made to send a `GET`, opens the second connection and sends no
statement on it. A statement has a bound on the server and a deadline on the client; the wait ends at the deadline,
body included.

## Tests

```
shared/clickhouse-runtime/scripts/test-clickhouse.sh            # in nix develop .#backend or .#chronicle
shared/clickhouse-runtime/scripts/test-clickhouse.sh --docker   # the same against a container (development)
shared/scripts/test.sh clickhouse                               # the same runner as a part of the shared inner loop
nix build .#checks.x86_64-linux.clickhouse-runtime-jvm          # the check, a member of verify-haystack and verify-all
```

These suites run as the server's administrator, in databases they create, on a server with its embedded configuration.
The engine as a service's restricted user, on a server with a written configuration, runs in the provisioned lane of
the managed provider (`haystack/scripts/test-clickhouse-provisioned.sh`, check `haystack-clickhouse-provisioned-jvm`;
`nix/clickhouse/README.md` says which privileges that user holds and what the server sets).

The suites never start a server. `nix/tests/with-owned-clickhouse.py COMMAND…` owns one and gives the command
`CLICKHOUSE_TEST_URL`, `CLICKHOUSE_TEST_USER`, `CLICKHOUSE_TEST_PASSWORD_FILE` (Docker only),
`CLICKHOUSE_TEST_CONTROL` (`kill`: SIGKILL, answered `ok` only when the server has ended; `start`: the same data and
ports again) and `PONYGIRLS_OWNED_CLICKHOUSE_ROOT`, whose marker file names the server's URL: the suites refuse any
other server. When its wait for the command is over, the wrapper sets a mark under the lock of the control verbs. A
verb reaches the server only if it took that lock before the mark, and the marking waits for a verb that holds the
lock, whatever that verb's end is (the server started or killed, or a failure), also where it came after the command's
exit; a verb that takes the lock after the mark is refused by the gate ("the fixture is ending") and cannot start or
kill the server. Of answers nothing is promised while the wrapper ends, also for a request already read, because the
wrapper does not wait for the thread that answers: the control command can end with no answer, an error of its socket
(such as a reset, a refused connection or no socket) or its own time-out (150 s for each wait on its socket), each
with a status that is not 0, and a missing answer does not say whether the request reached the server, nor what it did
there.

- Without `--docker`: a process of the binary named by `CLICKHOUSE_BIN` (the pinned shells set it to the flake's
  nixpkgs build, 26.10.4.207), embedded configuration, loopback ports chosen by the wrapper, data in a private
  temporary directory, killed and removed at the end. This is what the Nix check runs, inside the build sandbox.
- With `--docker`: `clickhouse/clickhouse-server:26.10.4.207` pinned by digest (the same version), a container named
  `ponygirls-ch-test-<token>`, published on `127.0.0.1` only, 6 GiB and 4 CPUs, no host mount, removed with its volume
  at the end. Only a container that carries the run's label is ever stopped or removed.

A `start` after a `kill` finds the server's ports and its data directory free, by two things the wrapper does. Without
either a lane failed now and then at a `start`: the fixture answered "the server ended while starting" and the cases
after it lost their connection. The server's own line, which the fixture's answer carries, says which of the two it
was.

- The ports (`Listen [127.0.0.1]:<port> failed … Address already in use`). The wrapper takes them from outside the
  kernel's range of automatic ports (`/proc/sys/net/ipv4/ip_local_port_range`, read at each run), so that the kernel
  gives none of them to another socket while the server is away: from 20000 to 29999 where that lies outside the range,
  as with the kernel's default, and from above the range once those give none; where no such number is free it ends
  with a line that says so. It holds each number against other wrappers while it lives, so that two runs at once never
  get the same one, and binds it once before the server gets it. This holds while the kernel's range stays as the run
  read it at its start.
- The end of the killed server (`Code: 76 … Cannot lock file …/data/status. Another server instance in same directory
  is already running`). The native server is started without ClickHouse's watchdog process
  (`CLICKHOUSE_WATCHDOG_ENABLE=0` in its environment, as the managed provider's launcher has it), so the process the
  wrapper signals and waits for is the server itself: the wrapper's kill returns when the server has ended, and
  nothing of it holds the data directory or a port any more (the control command `kill` is answered `ok` only then).
  A container is waited for until it has stopped (`docker wait`). This covers
  the owned fixture; the power-loss fixture's server is started by code of its own
  (`nix/tests/with-power-loss-clickhouse.py`) and is not covered.

Suites (munit): `WireSuite`, `ClientSuite`, `EncodingSuite`, `UnitMachineSuite` (the protocol's every branch against
scripted answers and a clock the test moves) run without a server. `OwnedServerSuite`, `ClientServerSuite`,
`EngineSuite`, `FaultSuite`, `StagedSuite`, `SnapshotQuerySuite`, `ProfileSuite`, `RequestLimitsSuite` and
`RandomisedSuite` need the owned server, in a database of their own per case, and fail without the fixture's
environment. Before the suites the runner
runs `nix/tests/with-owned-clickhouse-test.py`, the test of the fixture's own interlock (the native server's process
group is signalled only while its leader is unreaped).

`FaultSuite` forces each fault through a proxy between the engine and the server (an answer dropped after the statement
ran, a request lost, a request held inside the server without its last bytes, a request paused until the test releases
it, the server's answer with another body, an answer replaced by a 200 that is not the server's, a 200 of the proxy's
own for a statement it did not pass on) and through the control command. `ProfileSuite` sets, in a session of the
server, each setting the engine sends with every statement to another value, and the settings of deduplication and of
block formation, and runs the engine's units through that session: they read and write as without it. It also runs a
commit, reads with and without rows and a refused unit under the two settings of how an answer is sent that the engine
leaves to the profile (progress headers, `http_wait_end_of_query`): each answer is read as the server's.
`run_query_in_background` is not among them (no session can set it; experiment 21 sets it in a user's profile).
`RandomisedSuite` is experiment 11 of the design: two writers that share only the table, a reader, five kills; bounded
by counts of committed units and of kills. That case is the protocol's own and has nothing of the later extensions in
it. A second kill case is the same run with them in its generator: in one unit of three a writer first makes a
transfer inside a scope that is dropped, half of the transfers are made inside a scope that is kept, and the writers
and the reader read their accounts by several reads in one statement beside the same reads one by one; its audit is
the first case's and finds besides no row and no delete of a dropped scope in the log.

Several reads in one statement: `UnitMachineSuite` holds the statement's text and parameters, what a unit's own writes
change of them, every way an answer can fail to be the one row, and the bounds; `EngineSuite` holds the reads equal to
the same reads one by one, with and without a unit's own writes, the snapshot and its deadline, and the answer bound
with text that JSON writes six times as long; `FaultSuite` forges the answer through the proxy (an empty 200, a 200
without the query id, a body cut short, rows of another statement); `ProfileSuite` reads so under each setting the
engine pins and each it leaves to the profile, also where the reads find nothing (keys that are not there, ranges
that match nothing, rows too many for one answer, a declared table over no row and aggregates over it: with the two
settings of an aggregate over nothing left to the profile, these are the cases of several reads that fail);
`RandomisedSuite` makes the reads of its writers and its reader both ways in its second kill case, and has a third case without kills: 40 units of puts and deletes over keys whose bytes,
code units and prefixes order differently, some inside scopes kept or dropped, with random keys and ranges read both
ways before, inside and after each unit's writes and by a reader at each head, and the log held equal to a model.

What one request may hold: `ClientSuite` holds each limit at its number for each form of a request (alone, beside
rows, beside external data) and what a character travels in; `WireSuite` that the line the limits measure is the line
the wire sends; `UnitMachineSuite` every read of a unit with one field a byte too long, refused with nothing sent and
the unit committing afterwards; `RequestLimitsSuite` each limit against the owned server, as said above. A row's JSON form:
`RequestLimitsSuite`, with the bound of a row at 4 096 bytes through the engine's configuration, commits a row whose
line is at the bound and reads it back, has a row one byte beyond and one of twice the bound refused
`unit-too-large` with no block sent and the next writing unit committing, and the same for a unit's own row beside a
range read and beside an adapter's statement; without the bound the first case shows the resending (81 blocks in
the unit's 2 s, `outcome-unknown`, no writing unit after it). `ProfileSuite` lowers the server's limit in a session
below a row; `UnitMachineSuite` holds production's numbers and which statements carry the limit. A kind or a key that no read
could name: `UnitMachineSuite` holds each member's refusal and the 14 563 characters; `RequestLimitsSuite` writes a
key at the bound, reads it by `get` and `getAll`, and pages the kind past it by `beyond` (with the refusal taken
out, the row under a key one byte longer is written and the paging ends in the refusal of that bound).

A scope inside a unit: `UnitMachineSuite` holds the statements of a unit with a dropped scope equal, byte for byte, to
those of the same unit without it, and the order of a kept scope's rows; `EngineSuite` the rows the log holds
afterwards, the unit's reads before, inside and after a kept and a dropped scope, the bounds and the lease;
`StagedSuite` what a dropped scope leaves in a staged table; `FaultSuite` a commit in doubt, a lost answer and a lost
slot of a unit with a dropped scope.

The runner keeps the log of every local run, failed ones too, under `shared/clickhouse-runtime/target/validation-runs/`.
One failed run there is of a case's first arrangement and not of the engine: `20261130T212256Z.okPHuu`, `FaultSuite`
"the server is killed before the part is added", `store-unavailable` from the case's second write. With the Docker
server the kill took longer than the engine's repeat, so the repeat reached the old server and the unit committed; the
case's next write was then the first unit after a restart the engine had not seen, which the protocol answers
`store-unavailable` by design (5.2 step 5; `EngineSuite` pins it). No registration was unknown to its own incarnation.
Since `f763a051` the case makes the repeat wait in the proxy until the server is dead.

## Power loss

```
nix develop .#backend --command shared/clickhouse-runtime/scripts/test-power-loss.sh [EVIDENCE_DIRECTORY [SEED]]
```

On demand, not part of verify (it needs FUSE, which the Nix build sandbox does not have). `PowerLossAcceptance` (a
program in the test sources, not a suite) commits units through two engines, as two processes: a transfer between
accounts read as a range, rows of its own, a delete of an earlier row, rows staged under a stage it records, and a row
that says all of that. What each submitter was told is kept in the program, outside the disk. The power goes at a
chosen point, the server is started on what survived, the units that were in flight are resolved by the engines'
own protocol, and the log is audited: every unit told committed is there, whole; none told not committed is there; no
slot holds a unit in part or two headers, a unit's rows are one block; the headers are one chain from slot 1; the
balances are the replay of the units; every stage a unit names has all its rows; a unit that was there or absent at
one audit is so at every later one; the units acknowledged since the last audit and twenty earlier ones are read
through a reading unit of an engine, their rows and staged rows with the texts they were written with; engines
opened anew commit. The audit's other reads are SQL of its own on `control` and the staged table.

**The mechanism** (`nix/tests/with-power-loss-clickhouse.py`, `nix/tests/power-loss/`). The server's data is on an
ext4 file system in an image file, served by `lklfuse`: Linux 6.6's own ext4, page cache, journal and block layer
(the Linux Kernel Library of nixpkgs) in a user process, mounted through FUSE. A cut is SIGKILL for that process and
the server: what its kernel had not written to the image is gone, the image keeps the blocks that were written, and
the next mount replays the journal. A switch preloaded into `lklfuse` (`blockcut.c`) counts the writes of the image
and cuts at a chosen one, of which it can leave the first sectors. Before the server's first start the fixture shows
on plain files what the disk loses, and refuses to go on otherwise (`mechanism.txt` of a run).

| Loss | Modelled | How it was shown |
|---|---|---|
| file data written and not synced | yes, as ext4 loses it (delayed allocation, `data=ordered`, default mount options) | a file of 8 192 bytes without `fsync` is 0 bytes after the cut |
| a file's size | yes | a file synced at 4 096 bytes and grown to 8 192 is 4 096 |
| directory entries (create, rename) | yes, as ext4's journal has them: an entry survives when a later `fsync` committed the journal | a synced file renamed with no sync after it has its old name; a directory renamed and then synced itself, the last sync before the cut, has its new one; without that sync it keeps its temporary name (what `fsync_part_directory` is for) |
| a write in flight, torn | yes, at the image: a write of the file system is cut after whole sectors of 512 bytes | 512 bytes of a rewritten block new, the rest old |
| the order of writes across files | as ext4 orders them; not: a disk that writes its cache out of order | |
| a disk's volatile write cache (completed writes lost until a flush) | **no**: LKL's block device has none, the file system sends no flush, and a write that completed is on the image | the switch counted 0 flushes |
| other file systems (XFS, btrfs, ZFS), other mount options, ext4 of another kernel | no | |
| a torn write inside a sector, corruption of what was written, a lying disk | no | |

Two limits of it. The kernel's own timers run as on a machine (journal commit after 5 s, dirty data written back
after about 30 s), so a cut finds unsynced data of the last half minute and not older. And a write torn inside a
block of the journal can leave ext4 itself unable to mount (`JBD2: journal transaction N is corrupt`, `error loading
journal`: a commit block whose first sectors are new over old content of the journal): 23 of 248 torn cuts of a
plain-file workload, 4 of the 581 cuts below. The fixture then runs `e2fsck -f -y`, as on a machine that does not
come up (`Journal transaction N was corrupt, replay was aborted`), keeps what both said (`e2fsck.<n>.log`) and goes
on; the audits after those cuts passed. A disk with sectors of 4 096 bytes cannot tear there.

**Controls.** With the server killed in place of a cut the same workload passes (40 cycles). With the tables' sync
settings forced off by the harness (`ALTER TABLE … MODIFY SETTING`, no option of the engine) cuts lose acknowledged
units: both off, 150 units in 10 of 10 cuts; `fsync_part_directory` off and one submitter, the unit acknowledged last
in 10 of 10; `fsync_after_insert` off, 150 in 10 of 10. The audit has a control of its own (`audit-control`): after
two cycles a mutation of the harness gives a row of a unit another text, a staged row likewise, and removes a row;
the audit says each (the texts by the units read through an engine, the missing row as a unit in part).

**Points of a cut**, with the tables as the engine makes them (run of 2026-12-02, 581 cuts: 356 with four submitters
on two engines, 225 with one). One `INSERT` of a commit made 84 to 96 writes of the disk until its answer, a staged
one 86 to 103, a start of the server 3 or 4 in half a second (the scenario `measure`): nothing of a start is on the
disk before a sync or the journal's commit. For a cut armed at a write, the run says whether the call it was armed
for had returned when the power went; "inside" below is that it had not.

| Point | Cuts | Inside the call |
|---|---|---|
| a moment of the submitters' progress | 30 | |
| right after a unit was acknowledged to its submitter | 30, and 20 with one submitter (no later sync of another unit) | |
| writes 1 to 60 after a commit's `INSERT` was sent, a quarter torn | 60 | 60 |
| the same with one submitter, writes 1 to 100: every write of an `INSERT`, its part's rename and directory sync included | 100 | 92 |
| writes 1 to 40 after a staged `INSERT`; with one submitter 1 to 105 | 40; 105 | 40; 87 |
| after the server acknowledged an `INSERT`, before the engine read the slot back | 20 | |
| writes 1 to 50 after a commit whose first `INSERT` still runs in the server when its repeat is answered | 50 | 50 (the first `INSERT` in flight) |
| during a merge (`OPTIMIZE … FINAL`) of `control`; of the staged table | 15; 10 | 15; 9 |
| just after such a merge returned | 15 | |
| during a mutation (`ALTER TABLE … DELETE`); just after it returned | 8; 8 | 8 |
| a second cut inside the server's start: at one of its first four writes, or at a time within 450 ms | 30 | 26 (the server had not said that it was ready) |
| a cut, five units, then SIGKILL (what a later start has of the tokens recorded since) | 10 | |

Not reached: a cut during a pass of collection (not built on this base); the writes of a merge are few and unsynced,
so a cut armed at a write inside one is a cut at whatever else syncs then.

**What it found** (`.local/storage-ports/evidence/engine-power-loss/verification.txt`; 26.10.4.207).

- No acknowledged unit was lost and no unit was in part at any of the 581 cuts. The server started every time.
- **The deduplication window loses its last records at a power loss**, those the kernel had not written back, as
  the design's 5.3 says ("tokens recorded shortly before may be lost": the log's record is written and not synced,
  2.2). Straight after each start, a row that no unit reads was sent, by a writer registered then, under the token
  of the slot acknowledged last before the cut and of the two below it. In the two scenarios of the engine's own
  tables, where a cut comes a few seconds after the start before it, none of 1 623 tokens was still in the window;
  where a cut came after a wait of 31 s (the arrangement below, its cycle 8), one of three was. The server also logs
  `Error while loading MergeTree deduplication log … Cannot parse input` for a log that ends in zero bytes, and goes
  on. After SIGKILL all 120 tokens were in the window, and tokens recorded after a power loss were all there after a
  later SIGKILL (30 of 30). What keeps a block from landing twice across a start is therefore the constraint
  `registered` alone, as the design's 5.2 says: each of the 551 blocks sent again as they were sent was refused by it
  (code 469), before deduplication is asked. A staged `INSERT` that an intermediary delivers again after a power
  loss could land twice; the engine sends none again.
- A part written by a merge or a mutation is not synced: `min_rows_to_fsync_after_merge` and
  `min_compressed_bytes_to_fsync_after_merge` are 0 on this version, and the engine's tables set neither. Its
  directory is (`fsync_part_directory`), so after a cut it is a directory of empty files; the server logs `Part … is
  broken and needs manual correction`, detaches it as `detached/broken-on-start_…` (nothing removes these) and loads
  the parts it had replaced, which it keeps for `old_parts_lifetime` (480 s). **Open, 1:** after 900 units in about
  two minutes a cut left 111 such parts in the staged table and 91 in `control` (103 and 105 in an earlier run),
  and a table with more than `max_suspicious_broken_parts` (100) is not attached: `Suspiciously many (111 parts…)
  broken parts`, code 231, every statement on it 722, until an operator acts. The acceptance then sets
  `flags/force_restore_data` and starts the server again: all 903 units told committed were there and read through
  an engine. Nothing was lost; the store was not usable until an operator acted. **Open, 2:** once the replaced parts
  are removed, a merged part's rows are on the disk only if the kernel has written them back: with
  `old_parts_lifetime = 1` on the test's tables (a test arrangement) and the broken parts let through, 8 of 10 cuts
  lost acknowledged units (2 144). In production the 480 s stand against the kernel's half minute, which is a habit
  of its settings and no promise.
- With `min_rows_to_fsync_after_merge = 1, min_compressed_bytes_to_fsync_after_merge = 1` on both tables the same
  cuts, the arrangement and a cut after 900 units included, lost nothing and no part was broken at any start. A
  merge of the parts of 40 units took, without and with them, 58 and 70 ms, 67 and 66 ms, 53 and 72 ms on `control`
  in three runs (medians of six) and 28 and 33, 26 and 27, 29 and 28 ms on the staged table. The change of
  `Tables.scala` is prepared in the evidence and not applied: it is a decision about the tables, and tables that
  exist need an `ALTER TABLE … MODIFY SETTING`. Until then the scenario `long` fails, which is finding 1 and no
  defect of the run, and the command exits 1 and names it (`power-loss: FAILED: long`). The scenario `merged-parts-removed` is a negative control: its harness sets the two settings to
  0 whatever the engine's tables say, so it stays one when they are corrected.

**Time and host.** Two hours for the twelve scenarios on this host under load (a cycle of a cut 5 to 8 s; the two
scenarios of the engine's own tables 38 and 30 minutes; sbt a minute for each). The command exits 1 when a scenario
fails and names it in its last line. It does not start a scenario while the host's 1-minute load is 64 or more
(`POWER_LOSS_MAX_LOAD`), and counts one as failed, unrun, after half an hour of that: at a load of 124 a mount of
the disk took 151 s in place of 0.15 s and no unit was acknowledged within the test's 60 s, which is the host's
failure and reads as the engine's. The host needs `/dev/fuse` and a
setuid `fusermount3`; the disk is a sparse image of 16 GiB in `/dev/shm` when that exists (memory: about half a
gigabyte of it is used), the kernel inside has 4 GiB. The file system process and the server end with the fixture
however it ends; a fixture that is killed (SIGKILL, a shell that ends) leaves a dead mount and the image behind
until the next run of the fixture removes them, or by hand: `fusermount3 -u /dev/shm/ponygirls-power-loss-<x>/disk`
and `rm -r /dev/shm/ponygirls-power-loss-<x>` for each such directory whose `owner.pid` names no living process. The scenario of the engine's own tables takes a new database every
40 cycles: each cut takes back the merges of the kernel's last half minute, so cuts a few seconds apart leave a
table with ever more parts (a cycle took 33 s after 100 cuts in one database). Deadlines: a start of the server
120 s (the owned fixture's; measured 0.4 to 0.7 s), an armed cut 10 s (a commit takes 30 ms), the submitters'
progress 60 s and half a second for each unit waited for, a submitter's end 90 s (a unit in doubt is told
`outcome-unknown` after 60 s). The definitions of the tables are synced by the harness once, before the first cut:
what a cut does to a `CREATE TABLE` was not tested.

## What is not built

- Deletion and collection [5.8]: a logical delete is a version with `deleted = 1`; nothing is ever removed, neither
  superseded versions nor staged rows that nothing names.
- Lease renewals outside the log [5.6], validation of read sets instead of refusal [5.4], several units in one block
  (X3 of the Chronicle design's section 7; collection is its X1).
- A numeric column of a staged table (a part of X2 of the Chronicle design's section 7, its 2.3): it adds a case to
  `StagedValue`, which the retrieval adapter matches exhaustively in two places, so it belongs to a slice that may
  touch that adapter. Until then a number is staged as its digits in a text column and read through `toUInt64` in the
  adapter's statement. A tokenizer of the adapter's choice for a text column's index is not built either (the owner's
  decision on the literal search is pending).
- Canned reads other than a key, a key range, several of both in one statement, and one stage. Everything else (a
  filter, an order, an aggregate or a join over the typed columns, a lexical or semantic query over staged rows) is
  an adapter's own statement through `select`; the engine writes none of them.
- Layout changes and their version [P5], a store epoch [P6], a replicated cluster [5.10], ClickHouse Cloud.
- Logging and metrics. A commit in doubt, a used-up token, a void header and an answer that did not name its query id
  are not reported anywhere but in the answers of the units; what was thrown after a block was sent is told as
  `outcome-unknown` and kept nowhere (`StorageFailure.origin` is empty).

## Open points

For the adapter slices:

- One engine per process and database: two engines are two writers and conflict as two processes do.
- The database must exist. `createTables` is repeatable and not atomic (P5).
- A kind is any name but `commit`; a key is non-empty well-formed text; keys order by their UTF-8 bytes; a unit writes
  one version per kind and key. A kind and a key are ones that a read can name: each travels in at most 131 072 bytes
  as a field of a read's request, and `put` and `delete` refuse a longer one. **A kind or a key of 14 563 characters
  always fits**, whatever its characters (the worst is a character of three UTF-8 bytes, nine bytes in a request's
  line); one of ASCII letters and digits fits up to 131 072 ("What one request may hold").
- The keys of the adapters that exist are far from that bound by their own limits, but for one. The account adapter's
  keys are a user's id (128 characters by the account plane's rule), digests and ids the service makes, and an
  owner's digest with one of them. Haystack's item keys are two components of at most 1 024 bytes each, written as at
  most 3 072 characters. The retrieval adapter's key is the base64 of a source's id, four bytes for three, and
  neither the adapter nor the retrieval port bounds an id: one of 98 000 bytes would be refused at `put` now, with
  the `IllegalArgumentException` of a malformed row, where before it was written and could not be asked for.
  Haystack's ids, which are what reaches the adapter today, are item keys. A bound of the port for a source's id is
  not built.
- A lease is an instant of the server's clock in milliseconds, compared with `view.stamp` and passed to
  `relyOnLease`; `lease-ended` is the retrieval port's `stale-claim`.
- Which failure an adapter passes on and which it turns into its port's own: "What an adapter does with them".
- A `Stage` is recorded by one unit, whatever becomes of that unit, and of the scope of the unit that recorded it:
  after a failed unit, and after a dropped scope, the rows are staged again under a new stage.
- No adapter uses `view.attempt` or `view.getAll` yet (slices X4 and X2 changed none). Where a scope fits what is
  there: the account adapter keeps the first refusal of a row store and fails the whole unit once its work has
  returned (`UnitRows.verify`), because what the refused call had written could not be dropped; Haystack's start-up
  projection runs 32 items in one unit (`ClickHouseItemRepository.initializeProjection`), and one item whose
  projection fails ends the unit of all of them; the retrieval port's publication is a savepoint on PostgreSQL
  (`PostgresRetrieval`), and a row change checked before it is written here. Chronicle's `OwnerMutations.attempt` is
  the first user planned. Where the reads fit: every unit that compares several rows before it writes (the account
  adapter's row stores, the retrieval adapter's claim checks, Haystack's item commit).
- `OwnedServer`, `TestDatabase`, `FaultProxy` and `Script` are test sources of this module: an adapter's module needs a
  test-to-test dependency on it to use them.
- The check `clickhouse-runtime-jvm` is a member of `verify-haystack` (Haystack's ClickHouse storage is built on the
  module) and of `verify-all`. Another service that comes to depend on the module adds it to its own verify set.

Of the engine:

- A slot whose token was used up by a real `SIGKILL`, which the design's runs never met, was met here twice in about
  450 kills (both writers' blocks for the slot were in flight when the server died; the next unit found the slot empty
  after a 200 and took the next one). The engine handled it as designed.
- A block is built in memory before it is sent: a unit near the byte bound needs several times its size.
- A commit that the server answers with the same error at every attempt is in doubt for good. The protocol takes
  every answer to a block that is neither a 200 nor one of its three constraints for an attempt of unknown outcome
  (5.2 step 6, "any other error") and sends the block again; the caller is told `outcome-unknown` at the unit's
  deadline, and nothing bounds the resending but the engine's close: `not_stale` ends it only if the block reaches
  the table's constraints, and no writing unit runs meanwhile. A row beyond the server's limit for a JSON object was
  one cause (HTTP 400, code 117; 204 blocks until the engine closed) and is refused before it is sent now. Others,
  each produced on the owned server with a unit of 2 s
  (`.local/storage-ports/evidence/engine-request-limits/x2c/probes/definite_refusal_probe.txt`): the user's `INSERT`
  on `control` revoked after the unit opened (403, code 497); a memory limit of the user's settings below the block
  (500, code 241); a constraint on `control` that is none of the protocol's three (500, code 469, another name);
  `control` renamed away (404, code 60). In each the caller got `outcome-unknown` after 2 s, the next writing unit
  did not run, and the writer sent the block again until the engine closed. Also, not produced here: a profile's
  `max_query_size` below the commit's 38 bytes, a quota. Which answers to a commit are definite is a decision about
  the protocol and not built.
- A unit's own rows that travel beside a read are bounded at the server's gibibyte in their JSON form, by a refusal
  of the read. Whether a unit should rather be refused its writes there was not decided: the unit can still commit.

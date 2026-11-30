# Shared ClickHouse storage engine

The engine of `docs/drafts/20261130-1730-clickhouse-storage-design.md` (called "the design" below; its section
numbers are given in brackets): units of work over one database of one self-hosted, non-replicated ClickHouse server,
committed by one block into a `control` table under a deduplication token. It is the building block of the ClickHouse
storage adapters (owner decision Q261). It contains no service adapter, no storage port and no service code, and no
service depends on it yet.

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
view.head; view.stamp                                              // the snapshot: the head and the server's clock
view.get(kind, key): Option[Row]; view.range(KeyRange(kind, prefix, beyond, limit, reverse)): Vector[Row]
view.staged(table, namespace, source, stage, from, limit): Vector[StagedRow]
view.select(SnapshotQuery(text, tables: List[SnapshotTable(name, kind, prefix)], parameters))(decode: Record => A): Vector[A]
view.put(Row(kind, key, body, Columns(s1, s2, n1, n2, t1, a1, a2))); view.delete(kind, key)
view.relyOnLease(until); view.record(stage): String; view.staging.open(table, namespace, source): Stage
stage.insert(rows: Seq[StagedRow]); stage.rows; stage.id
StagedTable(name, columns: List[StagedColumn])                     // Text, SearchableText, Vector(dimension)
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
  the table syncs every part. Power loss was not tested [10].
- **Fenced by the server** (I7): a block lands only if its writer registered with the running incarnation of the server,
  its opening read is not older than the bound (60 s), and no lease it relied on has ended.
- **Staged rows** [5.7] are visible only through a committed unit that recorded their stage; a stage is recorded by at
  most one unit and only if every `INSERT` under it was acknowledged (I5).

What it does not guarantee: nothing waits between processes (the later commit is refused); a unit can fail although its
`work` succeeded; after `outcome-unknown` the caller does not learn the outcome from that call.

Closing the engine rejects new units, answers the units that still wait `runtime-closed` without running them, and lets
the unit that runs end; a commit still in doubt is then no longer resolved and its caller is told `outcome-unknown`.
A unit that its caller withdrew (cancelled, or after the queue's timeout) leaves the queue at once and never runs.

| Failure (`ClickHouseFailure.code`) | When | What the caller may assume |
|---|---|---|
| `conflict-with-writer` | another commit holds the slot [5.2 step 4] | nothing of the unit exists; run it again |
| `outcome-unknown` | the commit was sent and the unit's deadline passed before it was resolved [5.2 step 6] | the unit is whole or absent; the engine goes on resolving it and starts no other writing unit meanwhile |
| `unit-too-long` | the unit outlived its duration: refused before its block was sent, by `not_stale`, or by a snapshot read's deadline | nothing of the unit exists |
| `unit-too-large` | the block would exceed its rows or bytes; refused before it was sent | nothing of the unit exists; large data belongs in a staged table |
| `lease-ended` | the server's `lease` constraint refused the block (the retrieval adapter's `stale-claim`) | nothing of the unit exists |
| `store-unavailable` | the server or the network failed while no commit was in doubt, or the server restarted and the unit had not landed | nothing of the unit exists and none of its attempts can land; retryable |
| `store-fault` | the log contradicts an invariant (a broken chain, a head that moved back, two headers in a slot) | every later unit of the engine fails the same way; the service must stop |

The writers' queue and the readers' admission fail with the runtime's `RuntimeFailure`: `admission-full`,
`admission-timeout`, `runtime-closed` (the unit did not start). What `work` threw is passed on; such a unit commits
nothing.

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
  filters; the statement carries its own `LIMIT`; a `Record` is read inside `decode`.
- Fails `unit-too-long` after the deadline and `store-unavailable` otherwise, with the server's exception code when the
  server refused the text (62 for a syntax error). Either ends the unit: it will not commit.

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
- "Any other error" [step 6] is taken literally: an answer that is neither 200 nor one of the three refusals, also a
  200 that cannot be read (cut short, without its column, an intermediary's page), leaves the attempt's outcome
  unknown. A server that keeps answering a commit so keeps the unit in doubt and the writer stopped until the error
  ends or the bound refuses the repeat (the design's section 11, e). Whatever goes wrong after the block was sent, the
  caller is told `outcome-unknown` or the resolved outcome, nothing else.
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
| `max_execution_time` (20 s) | every statement | a statement the client gave up is not stopped by that [2.8] |
| `timeout_overflow_mode`, `read_overflow_mode`, `result_overflow_mode`, `group_by_overflow_mode`, `sort_overflow_mode`, `set_overflow_mode`, `join_overflow_mode`, `transfer_overflow_mode`, `distinct_overflow_mode`, and the two `…_leaf` modes, all `throw` | every statement | with `break` (or `any`) a statement that reaches a limit answers 200 with a part of its result, or none, which would read as a smaller state; sent explicitly so that no profile of the server decides it |
| `insert_deduplication_token = slot-<k>`, `insert_deduplicate = 1` | the commit | one block per slot [2.2, 5.2 step 3] |
| `max_threads = 1`, `max_insert_threads = 1` | the commit, a staged `INSERT`, point reads | thread counts derived from the cores cost milliseconds per small statement [2.7]; 8 to 14 ms per staged `INSERT` on 128 cores [E19] |
| `insert_deduplication_token = <stage>/<n>` | a staged `INSERT` | a token of its own [5.2 step 2, 5.7] |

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
  acknowledged by a 200 with an empty body. Zero rows, or more than one, on a framed read is `Answer.Unreadable`: the
  statement is asked again (a slot, the stamp) or the unit fails `store-unavailable` before its block is sent (the
  opening read, the chain). Before this a 200 with `Content-Length: 0` on the read-back of a block that had landed made
  the writer send the block again for the next slot, and two headers named one `prev`.
- What remains: a snapshot read of data (`get`, `range`, `staged`, `select`) may have no row by right, so a 200
  without a row from an intermediary reads there as "nothing found"; and an intermediary that answers an `INSERT` 200
  without passing it on is believed (a registration so lost shows at the next commit, refused `registered`; a commit so
  lost shows at the read-back, an empty slot). The server's own cause, a limit that breaks a statement off, is removed
  by the overflow modes above. Requiring one of ClickHouse's own headers on every 200 would close the rest; not built.
- A unit's byte bound is the engine's own measure of its block (512 bytes per row version plus its text in UTF-8), an
  upper bound of what the server reports as written for the same block. Which measure the server applies at 256 MiB
  was not examined.

## The client

ClickHouse's HTTP interface through the JDK's `java.net.http.HttpClient` (HTTP/1.1, no redirect, no proxy), circe for
`JSONEachRow`. No library was added. Why this one and not `http4s-ember-client`: the ports' `work` functions are
synchronous, so the protocol is synchronous code over one blocking port (`Wire`); with Ember every statement inside a
unit would be an effect run to its end from a blocking thread. Manure and Rites already ship the JDK client in their
native images, with no reachability metadata for it. No native image was built with this module.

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
nix build .#checks.x86_64-linux.clickhouse-runtime-jvm          # the check, a member of verify-all
```

The suites never start a server. `nix/tests/with-owned-clickhouse.py COMMAND…` owns one and gives the command
`CLICKHOUSE_TEST_URL`, `CLICKHOUSE_TEST_USER`, `CLICKHOUSE_TEST_PASSWORD_FILE` (Docker only),
`CLICKHOUSE_TEST_CONTROL` (`kill`: SIGKILL; `start`: the same data and port again) and
`PONYGIRLS_OWNED_CLICKHOUSE_ROOT`, whose marker file names the server's URL: the suites refuse any other server.

- Without `--docker`: a process of the binary named by `CLICKHOUSE_BIN` (the pinned shells set it to the flake's
  nixpkgs build, 26.10.4.207), embedded configuration, loopback ports chosen by the wrapper, data in a private
  temporary directory, killed and removed at the end. This is what the Nix check runs, inside the build sandbox.
- With `--docker`: `clickhouse/clickhouse-server:26.10.4.207` pinned by digest (the same version), a container named
  `ponygirls-ch-test-<token>`, published on `127.0.0.1` only, 6 GiB and 4 CPUs, no host mount, removed with its volume
  at the end. Only a container that carries the run's label is ever stopped or removed.

Suites (munit): `WireSuite`, `ClientSuite`, `EncodingSuite`, `UnitMachineSuite`
(the protocol's every branch against scripted answers and a clock the test moves) run without a server.
`OwnedServerSuite`, `ClientServerSuite`, `EngineSuite`, `FaultSuite`, `StagedSuite`, `SnapshotQuerySuite` and
`RandomisedSuite` need the owned server, in a database of their own per case, and fail without the fixture's
environment. Before the suites the runner runs `nix/tests/with-owned-clickhouse-test.py`, the test of the fixture's
own interlock (the native server's process group is signalled only while its leader is unreaped).

`FaultSuite` forces each fault through a proxy between the engine and the server (an answer dropped after the
statement ran, a request lost, a request held inside the server without its last bytes, a request paused until the
test releases it, an answer replaced by a 200 that cannot be read) and through the control command. `RandomisedSuite` is experiment 11 of the design: two writers that
share only the table, a reader, five kills; bounded by counts of committed units and of kills.

The runner keeps the log of every local run, failed ones too, under `shared/clickhouse-runtime/target/validation-runs/`.
One failed run there is of a case's first arrangement and not of the engine: `20261130T212256Z.okPHuu`, `FaultSuite`
"the server is killed before the part is added", `store-unavailable` from the case's second write. With the Docker
server the kill took longer than the engine's repeat, so the repeat reached the old server and the unit committed; the
case's next write was then the first unit after a restart the engine had not seen, which the protocol answers
`store-unavailable` by design (5.2 step 5; `EngineSuite` pins it). No registration was unknown to its own incarnation.
Since `f763a051` the case makes the repeat wait in the proxy until the server is dead.

## What is not built

- Deletion and collection [5.8]: a logical delete is a version with `deleted = 1`; nothing is ever removed, neither
  superseded versions nor staged rows that nothing names.
- Lease renewals outside the log [5.6], validation of read sets instead of refusal [5.4], several units in one block,
  several point reads in one statement [5.9].
- Canned reads other than a key, a key range and one stage. Everything else (a filter, an order, an aggregate or a
  join over the typed columns, a lexical or semantic query over staged rows) is an adapter's own statement through
  `select`; the engine writes none of them.
- Layout changes and their version [P5], a store epoch [P6], a replicated cluster [5.10], ClickHouse Cloud.
- Logging and metrics. A commit in doubt, a used-up token and a void header are not reported anywhere but in the
  answers of the units.

## Open points

For the adapter slices:

- One engine per process and database: two engines are two writers and conflict as two processes do.
- The database must exist. `createTables` is repeatable and not atomic (P5).
- A kind is any name but `commit`; a key is non-empty well-formed text; keys order by their UTF-8 bytes; a unit writes
  one version per kind and key.
- A lease is an instant of the server's clock in milliseconds, compared with `view.stamp` and passed to
  `relyOnLease`; `lease-ended` is the retrieval port's `stale-claim`.
- A `Stage` is recorded by one unit, whatever becomes of that unit: after a failed unit the rows are staged again under
  a new stage.
- `OwnedServer`, `TestDatabase`, `FaultProxy` and `Script` are test sources of this module: an adapter's module needs a
  test-to-test dependency on it to use them.
- The check `clickhouse-runtime-jvm` is a member of `verify-all` only. A service that comes to depend on the module
  adds it to its own verify set.

Of the engine:

- A slot whose token was used up by a real `SIGKILL`, which the design's runs never met, was met here twice in about
  450 kills (both writers' blocks for the slot were in flight when the server died; the next unit found the slot empty
  after a 200 and took the next one). The engine handled it as designed.
- A block is built in memory before it is sent: a unit near the byte bound needs several times its size.

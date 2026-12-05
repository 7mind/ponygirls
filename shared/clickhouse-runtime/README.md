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
  connectTimeout: FiniteDuration, maxAnswerBytes: Long, collection: CollectionLimits)
EngineConfig.production(endpoint)                                  // the production bounds
ClickHouseEngine.resource(config): Resource[IO, ClickHouseEngine]
engine.createTables(staged: List[StagedTable]): IO[Unit]           // incarnation, control, the staged tables: made, and verified
engine.laidOut: IO[EngineTables]                                   // which of incarnation and control are there; it makes none
engine.write[A](work: WriteView => A): IO[A]                       // a unit of work that may write
engine.writeHolding[A](work: WriteView => A): IO[A]                // the same, and it holds a caller that is cancelled once the unit runs
engine.read[A](work: ReadView => A): IO[A]                         // a unit that only reads
engine.staging[A](work: Staging => A): IO[A]                       // staging outside a unit
engine.collect(staged: List[StagedTable]): IO[Collected]           // one collection pass: removes what no unit can read any more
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
StagedTable(name, columns: List[StagedColumn], named: List[StageNames]) // Text, SearchableText, Vector(dimension)
StageNames(kind, stages); StageNames.s1(kind), .a1(kind), .bodyField(kind, field) // which rows name a table's stages
CollectionLimits(horizon, stagingHorizon, versionsPerDelete, buckets, deleteWait, pollPause, floorAttempts)
Collected(head, floorBefore, floorAfter, horizon, floorConflicts, superseded, tombstones, headers, staged, stageFloor, ended, unfinished, …)
StageTooOld(age, most, stageFloor, ahead)                          // record's refusal of a stage: older than the staging horizon (stageFloor is None),
                                                                   // or, where its age passes, opened before the stage floor of the unit's head (stageFloor is
                                                                   // that instant; ahead: that instant less the stamp of the unit's opening read, 0
                                                                   // where the stamp is not below it: of that read, not of the clock when record runs)
CollectionNotPermitted(missing: List[String])                      // a pass's refusal of a user that lacks what its deletes need; nothing was written
ClickHouseWait.await(endpoint, bound, report: String => Unit): Unit // a start's bounded wait for the server
ClickHouseStart.known: StartFailure.Known                          // the module's failures for a start's line
```

`work` is synchronous, as in the storage ports. It runs once on a thread of the engine, must end, and must not use its
view after it returned. The database must exist; `createTables` leaves existing tables as they are, refuses a start
on one that is not what the engine creates (`store-layout`: "The tables it starts on"), then reads what collection
recorded in the store and refuses a store whose rules the engine cannot keep (`store-layout`, "Collection"); it is
several statements, not one (P5).

## What it guarantees

In the design's terms; the Scaladoc of each type says the same at the place of use.

- **Atomic.** A writing unit's row versions and its header are one block of one part of `control` (I1). Every reader
  sees all of them or none; a crash of the server or of this process leaves all or none [5.3].
- **Isolated.** Every unit reads one state: per kind and key the version with the greatest slot not above the head it
  opened at, unless deleted (I4). A unit's own writes are visible to its later reads and to nobody else [5.5]. A
  unit's reads are admitted until its deadline and no later, whichever side answers: the server refuses a statement
  that it evaluates after the snapshot's deadline (one that it admitted before can be answered after), and a read
  that sends none, because the unit's own writes answer it (`get` of a key the unit wrote,
  `getAll` of such keys alone), is refused by the engine once the unit has outlived its duration by the engine's own
  clock, read before the opening statement was sent, the clock by which the unit's block is refused before it is sent.
  Such a read used to be answered whenever it was asked (the independent review's finding 9); the unit could not
  commit after it, and now its `work` is told at the read. The duration bounds the admission of a read and the
  beginning of a commit, and neither how long `work` runs nor when a unit returns: a unit that only reads, and one
  that wrote nothing, return what `work` returns whenever it does, where no read of theirs failed. And a read gives
  a unit rows of the store only where a check of the recorded floor found no floor above the unit's head, whatever
  the clock says, and a read that this check refuses fails `unit-too-long` ("Collection", "Every read checks the
  floor"; what the check does not fence, a block that lands late below the floor, is said there). A
  writing unit's block names the head its unit read as its `prev` and is sent first for the slot after that head; it
  is sent for the next slot, with the same `prev`, only after it was acknowledged and its slot read back empty (I6;
  "The commit protocol"). Under that protocol's assumptions (there, and in "Collection", "What remains believed")
  at most one of two units that read the same head, in one process or two, commits. What the caller of
  the other is told depends on what resolved its call while it waited, and is not always `conflict-with-writer`:
  that, where the server refused its block by its check of the head, or acknowledged it and a read of its slot
  showed the other unit's header; the class of another constraint's refusal (`lease-ended`, `unit-too-long`,
  `store-unavailable`), where the server refused its block by that one, at
  once or, after an attempt in doubt, once the slot was read with the other header in it; and `outcome-unknown`,
  where the unit was not resolved for it, which alone of these leaves open whether the unit exists.
- **Ordered.** In one process, units that may write run one at a time in the order they arrived, each after the one
  before it is resolved [5.4]. Units that only read run at a snapshot and do not wait for them.
- **Durable** against a crash of the server process once `write` succeeds: the block was acknowledged and read back, and
  the table syncs every part that an `INSERT` writes. At a power loss ("Power loss", an acceptance run on demand): no
  acknowledged unit was lost at any cut. Open there: a part written by a merge or a mutation is not synced, so after
  a minute or two of units a start can refuse a table until an operator acts, and a merged part's rows are on the
  disk only when the kernel has written them back; and the deduplication window loses its last records, those the
  kernel had not written back (what fences a block across a start is `registered`) [10].
- **Fenced by the server** (I7): a block lands only if its writer registered with the running incarnation of the server,
  its header's `prev` is the head, its opening read is not older than the bound (60 s), and no lease it relied on
  has ended, each as the server finds it when it judges the block ("The server's check of the head").
- **Staged rows** [5.7] are visible, to a reader that takes stage ids from the committed rows of its state, only
  through a committed unit that recorded their stage. Recording is not publication: a name that a writing unit has
  put and not committed is in that unit's own writes alone, it keeps no pass from the stage's rows, and a staged
  read by it can find them gone ("The stage floor"). A stage is recorded by at
  most one unit, only if every `INSERT` under it was acknowledged (I5), only by a unit of the engine that opened it,
  in whose database its rows are, and only while it is young and not below the stage floor that the store records
  at the recording unit's head. `record` refuses
  a stage of another engine with an `IllegalArgumentException`, like a malformed row, before anything is sent (a unit
  used to record it and commit a row that names rows its own database does not hold: the independent review's
  finding 5, `StagedSuite`), and a stage that is too old, or below that stage floor, with `StageTooOld`, which says
  which of the two ("Collection").
- **No unit is answered from a state that a pass has partly removed.** A collection pass removes row versions and
  headers below a floor that is a horizon behind the server's clock. Time is no fence: a unit's deadline and that
  horizon keep its head above every floor only while the clock keeps time and the server publishes a block soon
  after it judged it. So every read that the store answers is held against the recorded floor itself, and a unit
  whose head a floor has passed is refused, `unit-too-long`, at that read, whatever the clock says ("Collection",
  "Every read checks the floor"). What a unit at or above the floor is answered is the state at its head, and no
  row names a stage whose rows a pass removed, **provided no block is published after the server has forgotten
  the token of the slot it was sent for** ("The stage floor", "What remains believed"). The server's check of the
  head refuses a header whose `prev` is not the newest header when the server judges it; from that judgement to
  the publication the token is all that keeps it so, and the slot from a second header. The
  server forgets it when the window has
  passed it, whatever was collected, and when a pass has deleted the slot's part. No fence is built for a block
  that the server holds so long after it judged it: that is what the collection of this
  engine still believes of the server.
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
A writer that sleeps between two attempts of such a commit ends its pause within 100 ms of the close, and no attempt
follows it (`UnitMachineSuite`; the pause, a minute at the longest, used to be slept whole and an attempt sent after it).
Closing is two waits, one after the other. First the writer: until the unit that runs has ended, which is its
`work`, which the engine does not interrupt, and at most the statements of one undisturbed unit around it, each
awaited for a statement's wait at the most (25 s in production): the read of the definitions of the engine's two
tables where the engine has not verified them, a registration, the reading of the head and one page of headers
before the `work`; the block and its read-back after it. Nothing is repeated and no scan goes on: a unit whose
opening is still catching up with the chain is ended before its next statement and answered `runtime-closed`, since
its `work` has not run, and the unit waits for nothing that another caller does (a start's read of other tables'
definitions holds no lock). Then the readers: new reading units and staging calls are refused `runtime-closed`,
and those that were admitted run to their end, each its `work` and the statements it makes, which the engine does
not bound beyond each statement's wait. (Beside writers that moved the head by more than a page between two readings
the opening did not end, and closing waited for it without a bound: the independent review's finding 8.
`EngineSuite` has a second writer commit two units before every reading of the head by a writer whose page is one
header, and closes that one.)
A unit that its caller withdrew (cancelled, or after the queue's timeout) leaves the queue at once and never runs.

**A unit that holds its caller** (`engine.writeHolding`; the Manure design's N1). A unit of `write` whose caller is
cancelled once it runs goes on to its end, and the caller is let go at once. That is wrong for an adapter whose
callers hold something of the process for their unit: Manure's hold the gate of its artifact operations and are the
ones to close a file that the unit's `work` opened, and a transaction of PostgreSQL, which Manure's units are on its
other store, cannot be left once it runs. `writeHolding` is `write` with another answer to that cancellation. A caller
cancelled while its unit waits, or while it arrived, withdraws it, as with `write`: the unit never runs, and the
cancellation waits for nothing. A caller cancelled once its unit runs is held: its cancellation ends when the unit
has been answered, at the instant at which a caller that was not cancelled would have had its answer (the block
committed and read back, or at once where `work` wrote nothing; the unit's failure; `outcome-unknown` at the unit's
deadline for a commit in doubt), and not before. The answer is dropped, as a cancellation drops every result: the
unit is whole in the store or absent, as the answer said. `work` runs once, as ever, and never behind a caller that
is gone. Everything else is `write`'s: the guarantees, the failures, and the one queue, in which the units of both
entries wait in the order of their arrivals.

The entry also says more of its `work` than `write` does, whose `work` blocks on nothing but its view. A `work` of
`writeHolding` may also do its adapter's work that belongs inside the unit (files it writes, hashes or removes) and
enter an exclusion of the adapter's process, provided that nothing which holds that exclusion waits for a unit of
this engine that may write (Manure's lease of its payload root: of the shared kind its entry waits for nothing, and
once the lease's close has begun it is refused at once; of the exclusive kind it waits for the body of another unit,
which may be one that only reads and makes its statements inside). All of it is part of the unit: it counts in the
unit's duration from the opening read, so a unit that has written and whose `work` returns after it fails
`unit-too-long` with nothing of it existing; and it holds the writers' queue as the unit's statements do, so no other
unit that may write runs in the process meanwhile and one that waits behind it for the queue's time fails
`admission-timeout`. `work` must end: nothing interrupts it, and closing the engine waits for it. `HoldingSuite` holds
the entry.

A unit fails with what its `work` threw (it is passed on; such a unit commits nothing), or with a failure of one of
three types. The four classes every storage port names are `ponygirls.storage.StorageFailure`s, with the guarantee of
their class (`StorageFailureClass`); the engine's own failures are `ClickHouseFailure`s; the writers' queue and the
readers' admission fail with the runtime's `RuntimeFailure`.

| Failure | Type | When | What the caller may assume |
|---|---|---|---|
| `outcome-unknown` | `StorageFailure` | the commit was sent and the unit's deadline passed before it was resolved [5.2 step 6]; the engine closed while a commit was in doubt; a unit found its slot empty beside a recorded floor above it, so that a collection pass may have removed its header ("Collection"); the engine's fault was raised while the unit's commit was in doubt ("The server's clock") | the unit is whole or absent; while it lives the engine goes on resolving it and starts no other writing unit meanwhile (after the third cause there is nothing left to resolve it by: the unit ends so, and the next one runs; after the fourth the engine sends nothing more of it, and its service stops) |
| `conflict-with-writer` | `StorageFailure` | another commit follows the head the unit read: the server's check of the head refused the unit's block, or another commit holds the slot [5.2 step 4] | nothing of the unit exists; run it again |
| `unit-too-long` | `StorageFailure` | the unit outlived its duration: refused before its block was sent, by `not_stale`, by a snapshot read's deadline, or at a read that its own writes answer; or a collection pass recorded a floor above the head the unit reads at, which every read that the store answers checks | nothing of the unit exists |
| `unit-too-large` | `StorageFailure` | the block would exceed its rows or bytes, or the JSON form of one of its rows the bound of a row; refused before it was sent, at the commit or, for a row, already at a read beside which the unit's own rows would travel | nothing of the unit exists (rows it staged stay in their table under a stage that no row names, as after any failed unit); large data belongs in a staged table |
| `lease-ended` | `ClickHouseFailure` | the server's `lease` constraint refused the block | nothing of the unit exists |
| `store-unavailable` | `ClickHouseFailure` | the server or the network failed while no commit was in doubt, or the server restarted and the unit had not landed | nothing of the unit exists and none of its attempts can land; it may be made again later |
| `store-fault` | `ClickHouseFailure` | the log contradicts an invariant (a broken chain, a head that moved back, two headers in a slot); or something was thrown inside the engine after a unit's block was sent, so that it cannot say what became of that unit (whose caller is told `outcome-unknown`), and no unit may follow one that is not resolved; or the engine read a stamp of the server's clock more than a tenth of a second earlier than one it had read before: the clock was stepped back under it ("The server's clock") | nothing of the unit exists; every later unit of the engine fails the same way, and a unit that is open then sends no block; the service must stop: `engine.faulted` ends then, for a service to race with its serving (the engine ends nothing itself). After the first cause an engine opened anew over the store fails the same way, until the store is repaired; after the second it serves: that unit is whole in the log or absent, as after a crash of the process; after the third it serves as well, by the clock as it is |
| `store-layout` | `ClickHouseFailure` | `control`, `incarnation` or a declared staged table is not the table the engine's own statement makes: told by `createTables`, and by the first unit of an engine whose `createTables` was not called ("The tables it starts on"). Or the store is collected under rules this engine cannot keep: its floor row names a layout that is not the engine's, or a horizon shorter than twice the engine's unit duration; or a pass's horizon is shorter than twice the stale bound of the `control` the engine started on: told by `createTables`, by a collection pass, and by a writer that found the log's beginning moved; and, of a floor row that names another layout or is longer than this layout writes one, by a unit that records a stage whose age passes (it reads the stage floor in that row; the unit fails, whatever its `work` does with what `record` threw) and by every unit of a writer after its commit met such a row beside a slot it found empty ("Collection", "The layout version") | nothing was written by the unit that is told so (the unit whose commit met the row was told `outcome-unknown`, not this); waiting does not change it: the store, the release or the configuration is the wrong one. A start that meets it ends. A service that is running when a later engine's pass writes such a row is not stopped by the engine: `engine.faulted` does not end, its reads go on, and every unit of its writer and every unit that records a stage whose age passes is refused `store-layout` until the service is replaced by the release that keeps that layout |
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
- `store-layout` is a start's failure first: it is passed on, the start ends, and its line names it (Haystack:
  `stage=migrate code=store-layout`). An operator compares the table's definition with the engine's statement. A
  running service can meet it as well, where a later engine's pass wrote a floor row of a layout this engine does
  not know: a unit that records a stage whose age passes, and every writing unit after a commit that met that row, fail so, each
  before anything of it is sent. Nothing ends the service then; it is the wrong release for its store, and an
  adapter passes the failure on as it does at a start.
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
read the rows of any stage nothing names. They stay in the table until a collection pass removes the rows of stages
that nothing names ("Collection"). A stage that the scope opened and did not record is open as before.

## Collection

`engine.collect(staged)` is one pass of the collector of the Chronicle design's section 3
(`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`; "the Chronicle design" below): it removes what no unit
that is still in use can read. The engine runs no pass by itself; a service schedules it, logs what it reports
(`Collected.line`) and offers it as an operator's command (owner decision Q278). Without passes nothing is ever
removed, and everything else works as before.

**What is garbage.** A pass has a *floor*: the newest header whose stamp is older than the *horizon*
(`CollectionLimits.horizon`, ten minutes in production), by the server's clock, or the recorded floor where that is
the greater, and 0, which is no header's, while no pass has found such a header. A header's stamp is its unit's
opening read; a void header's is the reading of the close's round that sent it, a later reading than the opening
read of the unit whose close it is. The horizon is there to keep the floor behind the heads of the units that
still read. A unit's reads are admitted for the engine's unit duration from its opening read, and the
horizon is at least twice that (a configuration for which it is not is refused) and at least twice the stale bound
of the `control` the engine started on, which is the unit duration or, under an engine of shorter units,
production's 60 s (a pass beside a table for which it is not is refused `store-layout` before it records a floor:
"The rule, and its grounds"). **Time is not a fence.** A unit can be open at a head below a floor all the same,
and within its deadline; and the `work` of a unit can run on past its deadline. What is guaranteed of such a unit
does not rest on the horizon: a read gives it rows of the store only where a check of the recorded floor found no
floor above the head it reads at, whatever the clock says ("Every read checks the floor"). At a
floor `F`:

1. *superseded versions*: every row version at or below `F` that is not the newest at or below `F` of its key;
2. *deletes left alone*: a delete that is the only version at or below `F` of its key;
3. *headers* below `F`;
4. *unnamed stages*: the rows of a stage of a staged table that no version left in `control` names and that was
   opened before the *stage floor* which a pass has recorded in the store ("The stage floor", below).

**A pass, statement by statement.** First of all, and before anything is written, a pass asks the server whether
its user holds what its deletes need ("Who can run a pass"): a user that does not is refused there.

1. One unit of the engine (queued, run and committed as every unit that may write) reads the head, the server's clock
   and the recorded floor, and asks for the newest header older than the horizon. When that is above the recorded
   floor it writes the engine's own row, kind `engine.floor`, key `floor`: the floor in `n1`, the horizon and the
   staging horizon in milliseconds in `n2` and `s1`, the layout in its body. A pass over staged tables that declare
   what names their stages writes the row at every pass, whatever it finds: the floor and the *stage floor* (`s2`,
   an instant in milliseconds), each the greater of the recorded one and its own, and the longer of the recorded
   horizons and its own. The row is the unit's only write: a pass that moves no floor and collects no staged table
   takes no slot, and the unit of a pass over staged tables takes one where it commits. When another writer's
   commit takes its slot the unit is made again, 8 times in all at the most; only then does the pass go on without a unit of its own, at the floor
   and the stage floor that are recorded.
2. At the floor the pass goes by, where that is above 0 and above the floor at which this engine has seen every
   delete of `control` remove what it named, and where the wait before the table's first delete answers `Yes`
   (`Collector.quiet`): for the keys in buckets (a bucket is a hash of kind and key; "Cost" has how many there
   are, and that nothing bounds one), the
   superseded versions; then, when that delete has ended, the deletes left alone. Last the headers below the floor.
3. For each staged table that declares what names its stages: the rows of its unnamed stages that were opened before
   the recorded stage floor. **No stage is removed by a pass before a unit has committed that records a stage floor
   above that stage's clock**: the pass's own unit of step 1, which it commits first also where the slot floor does
   not move (an empty log, a log with nothing below the horizon) and where neither of its floors is above the
   recorded one (a pass of longer horizons after one of shorter ones: it wrote nothing then, removed staged rows
   below a stage floor that no unit of its own had committed, and never recorded its longer staging horizon, by
   which the passes of the shorter one would have chosen; `CollectionSuite` stops the shorter one between its unit
   and its deletes and runs the longer one after it); or an earlier pass's, only where its own lost its slot every
   time. Without a recorded stage floor nothing staged is removed.

Each delete is an `ALTER TABLE … DELETE WHERE <condition>`. The pass first counts by the same condition and sends the
delete only when there is something; it then waits until the server's list of unfinished deletes
(`system.mutations`) shows none for the table, counts again, and only then sends the table's next delete. The wait
has a cutoff, `deleteWait`, which is no bound on the clock ("For whoever schedules a pass").
A table whose delete the pass ended, or whose delete still runs when that wait is given up, gets no further
delete of this pass and no second count. What `Collected` reports as removed is the first count less the second
where that is above nothing (for a staged table, the sum of its buckets' differences where that is above nothing): a
net observation, and no account of what a delete did. An engine that saw every delete of `control`
remove what it named at a floor does not look there again while the floor stays.

**What units are promised beside a pass and after it.**

- Every unit whose head is not below a floor reads its one state, whole: no read returns a row that a unit
  deleted, none lacks a row its snapshot holds, whichever parts a delete has rewritten when the read runs. A unit
  whose head a floor has passed is not answered from what the pass left: every read that the store answers checks
  the recorded floor and fails `unit-too-long` below it ("Every read checks the floor"). What a unit at or above
  the floor reads is the state at its head provided no block is published after the server has forgotten the
  token of the slot it was sent for ("What remains believed"). This is why the deletes are two and in this
  order. A statement removes part after part; with the rule as one statement ("everything at or below the floor but
  the newest live version of a key") the part with a delete of a row was rewritten before the part with the row's
  older version, and readers got the deleted row back: 16 to 22 of about 75 reads in each of four runs of slice
  X1a's experiment, with the old versions in a large part and their deletes in a small one. `CollectionSuite` has
  that arrangement beside readers and a writer, and applies each delete of a pass to one slot's rows at a time, the
  newest first: with the one-statement rule both cases fail. The delete of the deletes left alone protects itself:
  its condition is evaluated against what the table holds when the server evaluates it, so a delete whose older
  versions are still there stays for the next pass.
- A unit that opened before the floor moved is a unit like any other. Where it writes, its block is sent first for
  the slot after its head, and where another commit holds that slot, which the floor's unit of a pass in another
  process may be, the unit does not commit, and what its caller is told depends on what resolved the call
  (`conflict-with-writer`
  where the block was acknowledged and a read of the slot showed the other header while the caller waited; the
  class of a constraint's refusal where the server refused the block; `outcome-unknown`, as where its deadline
  passed before the unit was resolved: "What it guarantees", "Isolated"). In one process the
  floor's unit waits its turn in the writers' queue. A unit's head is below a floor only where time did not keep
  it from one, and such a unit is refused at its next read that the store answers, `unit-too-long`
  ("Every read checks the floor" below). No unit is admitted a read later than the engine's unit duration after
  its opening read, and no commit begins later, as before collection: such a read fails `unit-too-long`, and so
  does such a commit, before its block is sent. How long the unit's `work` runs is not bounded by that.
- A writer checks its chain from the header it last checked, or, where it has checked nothing yet, from the first
  header that is there; the recorded floor is where its check begins anew after a break at or below it. It learns
  of a floor where its chain breaks: a writer that was
  last here before a pass removed headers finds no header after its last known one, or some of them gone, and a
  writer that begins at the first header may begin below the floor, among headers a delete has partly reached or at
  a void header that landed there late. Before it calls a break its fault it reads the recorded floor as the store
  holds it now (one statement, sent only then): a break at or below the floor is the beginning moving, and the check
  goes on from the floor's own header; a break above it, or a floor without its header, is the fault. A pass
  records its floor before it removes a header. Headers below the floor that are still there, and still a chain,
  are checked like any others by a writer that comes to them: nothing is promised of what is below the floor,
  neither that it is checked nor that it is not. Where a writer's check of its chain meets a recorded floor above
  the head it read, its unit fails `unit-too-long` and no fault is raised: its page of headers is refused by the
  floor's check, or its check breaks or does not reach that head and the floor it then reads is above it. That
  takes such a floor, and no pause makes one: a writer held up between its opening read and its check for longer
  than a floor is behind the clock (a suspended process) meets it where a pass of another process recorded the
  floor meanwhile.
- A stage is recorded only at or above the stage floor that the store records at the recording unit's head, and
  only while it is young. Its id begins with the
  server's clock at its opening (thirteen digits of milliseconds, `-`, an id of its own; inside a unit the clock is
  the unit's opening read; outside one a staging call reads it once, by a statement, where it opens its first
  stage, or again where it next opens one if that reading had no answer, and every stage of the call carries
  that reading). That reading is the stage's *stamp*: where this text
  says that a stage was opened before an instant, or is so old, it is of the stamp, and the stage itself may have
  been opened later. `record` refuses a stage that was
  opened longer before the unit's opening read than the engine's staging horizon, which costs nothing, and then one
  that was opened before the stage floor the store records at the unit's head (`StageTooOld` either way, which
  says by which of the two it refused and, for the second, the recorded instant; the stage is spent, the unit can
  go on, and the rows are staged again, under a new stage that the same two checks judge by its own stamp: passing
  one says nothing of the other).
  A name is written by the unit that recorded the stage, or copied from a row that names it in the copying unit's
  own snapshot: **an adapter must not write a stage id from memory**. And recording is not publication: until the
  recording unit's block lands, its name is in that unit's own writes and in no version of `control`, and keeps none
  of the stage's rows from a pass: a read of the stage by that name that succeeds can lack some or all of them
  ("The stage floor").

**The stage floor: why no row names a stage whose rows a pass removed, and what that rests on.** A pass over
staged tables records in its floor's unit, beside the slot floor, an instant `T`: the stage floor, in the engine's
row. It only rises. The pass then sends the delete of the rows of the stages that were opened before a recorded `T` (the one
its unit has just committed, or an earlier pass's where its unit lost its slot every time) and that no version
left in `control` names when the server evaluates the delete, which is after the unit that recorded `T`
committed. And a unit that records a stage reads the stage floor of its own head, the engine's row at its
snapshot, unless the stage's age refuses it first, and refuses a stage opened before it.

Two slots are in the argument, and they are two things. A pass goes by one version of the engine's row: the one
that its own unit has just committed or, where that unit lost its slot every time, the newest that is recorded.
`T` is that version's stage floor. `F` is its slot floor, the floor of "What is garbage": the pass's `control` leg
runs at it (`control(moved.after)`). `C` is the slot in which the unit that wrote that version committed. That
unit took its slot floor from its own snapshot (the newest header older than the horizon, or the floor recorded
before), so `F` is at most the head that the unit read, and the unit committed above that head: `F` is below
`C`. A unit that is open while a pass runs can have any head from `F` on, a head between `F` and `C` as well, and
is answered there by the ordinary rules of a read, for as long as no floor above its head is recorded when a read
of it checks: another pass can record a higher one meanwhile.

The argument has one premise, in the log's own terms, and it has two halves: **every header that is published names
as its `prev` the newest header below its own slot, and no slot holds more than one published header.** The first
half alone would not do: a second header published into a slot that holds one can name, as the first does, the
newest header below that slot. A unit's block names the head its unit read, and is sent for
the slot after it; where it was acknowledged and that slot read back empty, the same block, with the same `prev`,
is sent for the next slot, and so on. While its caller waits the engine sends it on only past a slot that it read
empty once more beside no recorded floor above it, which is a token used up without a block; after its caller was
told `outcome-unknown` at the deadline it sends it on by the empty read-back alone ("What it rests on" has both
rules, and what keeps the premise under the second). Where the premise holds, a block lands in the first free
slot above its `prev`, and every slot between the two is a used-up hole. Given the premise:

- A block that names a stage and lands above `C` has a `prev` of at least `C`: its unit's head was `C` or later.
  That unit recorded no stage opened before `T`: `record` refuses one by its age, or by the stage floor of that
  head, which is `T` or later. A name it copied is of a row in its own snapshot. The staged delete sees the copied row or the copy, unless a later pass removed them,
  which it does only when no snapshot at or above its floor can use them. Before the copy is published the copied
  row protects the stage: it is in the state at the copier's head, so a pass removes it only at a slot floor
  above that head; a slot floor is a header's slot, and by the premise the copier's block, where it lands at
  all, lands before another header above its head is published. Once the copy is published, any name that is
  left protects the stage, and the copied row need not be left: a later pass may remove it once no snapshot at or
  above its floor can use it.
- A block that landed below `C` protects the stages it names for as long as its naming version is left in
  `control`, and no longer: the staged delete spares every stage that a version left in `control`, of any key
  and any slot, names by one of the table's declarations. Such a version need not be left. The pass's own
  `control` leg, which runs before its staged leg and at the recorded slot floor `F`, not at `C`, can remove a
  version at or below `F` that a newer one at or below `F` supersedes, and the newer one need not name the
  stage: once such a version is gone from `control`, the stage is unnamed where no other version left there names
  it, and where it was opened before `T` its rows are a pass's to remove.
  That is as it should be: such a version is in no state from `F` on, so an earlier name
  goes only when no snapshot at or above the recorded floor can use it, and a reader below that floor is refused,
  at a read of `control` in the read's own statement and after a staged read by the floor's statement ("Every
  read checks the floor"). A naming version above `F`, and one that is the newest at or below `F` of its key,
  unless that is a delete (which a pass can remove once it is the only version of its key at or below `F`), stay,
  also where a newer version above `F` supersedes them: a snapshot from `F` on that lies between the two reads the
  naming one, and names the stage by it. And a version that may go need not be gone when the staged leg runs: a
  delete removes its rows part by part as the server rewrites the parts, one that the pass ended may have removed
  some of what it named and not the rest, and one that still runs when the pass stops waiting is left to the
  server, which goes on with it. A version that is still in `control` when the staged delete is evaluated protects
  its stage like any other. So the naming versions that are left protect their stages; not every
  earlier naming block remains, and its stage does not necessarily stay.
- A block for slot `C` itself, whose `prev` is below `C` with holes alone between, meets the pass's block there:
  by the premise's second half one of the two lands, and the other is refused by the server's check of the head
  or, where the server judged it before the first was published, dropped under the slot's token for as long as
  the server retains it. What
  the caller of the unit whose block was dropped is told is no part of the argument, and is not always a conflict:
  `conflict-with-writer` where the block was acknowledged and a read of the slot showed the other header while the
  caller waited, the class of a constraint's refusal where a later attempt met one, or `outcome-unknown`, as where
  its deadline passed before the unit was resolved ("What it guarantees", "Isolated").

So no pass deletes the rows of a stage that a snapshot at or above the recorded floor can name, a snapshot
between `F` and `C` no more than one above `C`. A version of the state at a head from `F` on is one that the
`control` leg at `F` leaves; where it names a stage, the staged delete finds it in `control` and spares the
stage. A later pass with a higher slot floor removes such a version only when it is in no state from that floor
on, and a snapshot below that floor is refused from the moment the floor is recorded, which is before anything
goes by it. A name that is published after the staged delete was evaluated is, by the premise, of a block that
lands above `C`, which the first case has. **Nothing promises that a stage stays for good**: a later pass with a
higher stage floor can take its rows once no version left in `control` names it.

The names that protect a stage are those of versions in `control`. A name that a unit has put and not yet published
is in no version: the staged delete does not see it, and a read of the stage by that name that succeeds can lack
some or all of its rows, at a head that no slot floor need have passed. A unit whose stage a pass so took recorded
it at a head below `C` (from `C` on `record` refuses a stage below `T`), so its block names a `prev` below `C`: by
the premise it is not published once the staged delete was evaluated, and no row of `control` comes to name the
removed rows.

*What it rests on: one proviso.* **No row names a stage whose rows a pass removed, provided no block is published
after the server has forgotten the token of the slot it was sent for.** What the engine sends (`Commit.attempts`,
`Commit.emptied`): a unit's block goes to the slot after the head the unit read, and never past a slot in which
it finds a header (its own: the unit committed; another's: a conflict). It goes to the next slot, with the same
`prev`, only after it was acknowledged and its slot read back empty, and then by one of two rules:

- *While the caller waits*, the empty slot is read once more, together with the recorded floor. With no floor
  above the slot it was empty at that reading, a token used up without a block, and the block goes on. With a
  floor above it a pass may have emptied it: the caller is told `outcome-unknown`, and the block goes to no
  other slot.
- *After the caller was told `outcome-unknown` at its deadline*, the floor is not read ("No caller, no floor"),
  and the block goes on by the empty read-back alone, whether the slot's token was used up or a pass emptied
  the slot.

So the engine keeps the premise in what it sends while a caller waits, and not after. A block that goes on by
the second rule past a slot that a pass emptied is kept from being published by the server, and by nothing of
the engine's: a pass empties a slot only below a floor, a floor is a header above the `prev` that the block
names, and the server refuses a header whose `prev` is not the head when it judges the block ("The server's
check of the head").

Which of the two keeps the premise where. **For a block that the server judges after the head has moved, the
server's check of the head keeps it**, whatever the server's clock says and whether or not the server still
holds the token of the block's slot (`CollectionSuite`: a naming block that is judged after the pass, the token
of its slot forgotten and the table without its two bounds against the clock, as under a clock set back). **For a
block that the server judged while the block's `prev` was the head and publishes after the head has moved,
nothing keeps it but the token of the slot the block was sent for**, under which the server drops a second
block: that is the proviso, and it stays open until a pass waits for the commits in flight before it reclaims
(a later slice). The server forgets a token in two ways
("The life of a slot's token"), and the two need different things:

- *The token leaves the window*, once the window has taken 100 000 later entries: the blocks that landed after it
  and the tokens that were used up without a block, which take places in the window as blocks do ("The relation").
  This needs no collected slot and waits for no horizon of a collector. The server holds a naming block from its
  constraints on; its slot is taken
  meanwhile, by the unit of the pass itself (a pass over staged tables alone takes slot `C` and moves no slot
  floor) or by any other unit; a pass finds the stage unnamed and below its stage floor and removes its rows; and
  once the window has passed the token the block is published beside the header that holds its slot. No part was
  emptied. How old the stage must be for a pass to take it is that pass's rule and no wait of the block's: a
  collector whose staging horizon is shorter than the writer's can take a stage that the writer has just recorded.
- *The slot's part is deleted.* A pass whose floor is above the slot removes its header and its rows; the server
  drops the emptied part, and its token with it, half a minute later, and the held block is published in the
  collected slot. Only this way waits for the collector's horizon: the block's slot has to be taken by another
  unit, and a later header has to become a pass's floor, once its stamp is a horizon old.

No constraint stands in for the token. The check of the head and `not_stale` judge a block when the server
evaluates its constraints and not when it publishes it, so a block that was judged in time, while its `prev` was
the head, and is held afterwards is past both. In each of the two ways the row that the block wrote names a
stage whose rows the pass removed, at
a head where every read sees it. They are beliefs about the server and no property of the chain. Their
conditions, with the figures, are the first entry of "What remains believed". **No fence is built for them in
this engine**: the one that closes them is a later slice's (the pass waits for the commits in flight before it
reclaims).

*What the stage floor did remove.* A clock's judgement of a stage, at two places. Before it, `record` judged a
stage by its engine's staging horizon and a pass by its own, each against the clock: two engines whose staging
horizons disagreed lost rows with nothing else wrong, and so did a block that the server had judged in time and
published after the pass. Now the staging horizons of two engines need not agree, and what a pass may take is no
cutoff by the time a block was judged: both are decided by the stage floor that the pass's unit recorded and the
naming unit read.

How `T` is chosen decides what is useful and never what is safe. A pass's candidate is its stamp less an offset:
the staging horizon the pass goes by, which is the longer of the one the store records and its own, and the longer
of that horizon and the stale bound of the `control` its engine verified (`Collector.unnamedBefore`), since an
honest writer records a stage within its staging horizon and its block lands within the table's bound after that;
twice that horizon wherever it is at least the bound. What the pass records is the greater of the stage floor
recorded before and its candidate (`Collector.move`): a longer staging horizon gives a pass, and every later one
once it is recorded, an earlier candidate, and lowers no stage floor that is recorded. Chosen too early for a writer
whose staging horizon is longer than the pass's, that writer is
refused, where it records, a stage it would have recorded, and stages its rows again. A writer that had recorded
the stage at a head below `C`, and whose block the server publishes late, is refused nothing where it records:
its block finds its slot taken, by the pass's unit or by another, and is dropped while that slot's token is
retained; what its caller is told depends on what resolved the call (`conflict-with-writer`, the class of a constraint's
refusal, or `outcome-unknown`, as where its deadline passed before the unit was resolved: "What it guarantees",
"Isolated"), and a unit that is made again stages the rows again. Nothing is lost either way.

*The stage floor keeps one stepped reading of the clock.* A pass's candidate is taken from the stamp of one opening
read, and no pass lowers a `T` that is recorded. A pass over staged tables whose opening read is stamped ahead of
true time, by a clock that stepped forward, has a candidate that far ahead of true time less its offset, and
records it where its unit commits and it is above the stage floor recorded before. Whether a recorded `T` is ahead
of the server's clock
afterwards is a matter of the two instants and of nothing else, whatever put `T` there: while the clock reads less
than `T`, every stamp read from it is below `T`, and a stamp read once the clock has reached `T` is not.
What `T` refuses is a stage by
the stamp it was opened with. `record` makes two checks, in this order. First the age: a stage that was opened
longer before the unit's opening read than the engine's staging horizon is refused, and nothing is read of the
store. Only then the floor: the unit reads the stage floor of its head, and a stage whose opening stamp is below
it is refused; an equal stamp passes. Either refusal is `StageTooOld`. Who kept the stamp, a unit or the one
reading of a staging call, plays no part in either check, and passing one says nothing of the other, for the
stage of a retry either. Until the server's clock has reached `T`, what that means for a stage depends on when
its stamp was read:

- *A stamp read after the clock was set right, while the clock is behind `T`, is below `T`.* A stage opened
  inside a unit carries the unit's stamp, and one opened outside a unit the one reading of the clock that its
  staging call made. So the stages that a unit which opens then opens inside it, and those of a staging call
  that reads the clock then, are refused by `record` in every unit whose head is `C` or later: by their age
  where that is beyond the unit's staging horizon, with nothing read of the store, and otherwise by the stage
  floor of that head, which is `T` or later; the stage that is opened then for the rows of a refused one is
  among them. A refusal by the age gives no instant and an `ahead` of nothing, wherever the floor and the clock
  are. A refusal by the floor, which is of a stage whose age passed, gives the recorded instant
  (`StageTooOld.stageFloor`) and `ahead`, and `ahead` is of the recording unit's opening read: the instant less
  that unit's opening stamp, and nothing where the stamp is not below the instant. It is not of the clock when
  `record` runs. So
  a refusal does not say whether a stage opened by the clock as it is then passes: a new stage under which the
  rows are staged again is refused by neither check where it was opened no longer before the opening read of
  the unit that records it than the staging horizon, and its stamp is at or above the stage floor of that
  unit's head.
- *A stamp kept from the stepped clock can be at or above `T` and is not guaranteed to be.* In a unit whose head
  has `T`, a stage whose kept stamp is at or above `T` passes the comparison with it, and one whose kept stamp is
  below `T` is refused, `StageTooOld`, also where its age passes. A unit that was open when the clock was set right
  keeps the stamp of
  its opening read for the stages it opens: a stage that it opens inside it, also after the correction,
  carries that stamp, on whichever side of `T` that lies. It is not below `T` where the unit's opening read
  followed the pass's and the clock did not go back between the two. Where it did, the unit's stamp can be
  below `T`: a clock that is set right in two steps reads less than `T` after the first, an engine opened anew
  then, which has no earlier reading to hold this one against, opens a unit at head `C` or later, and the stage
  that this unit opens inside it, whose age is nothing, is refused by `T`. A stage of a staging call that had
  read the clock before the correction carries that reading, on whichever side of `T` it lies. The
  engine's fault does not reach these: it is raised by a reading that shows the clock gone back, and neither
  opening a stage so nor recording one makes a reading (a unit that the same engine opens after the correction
  does read it, and fails there where the stamp is earlier than one the engine had read by more than the
  tolerance).
- To every pass over staged tables the rows of every stage below `T` that no version left in `control` names
  are its to remove, those of a stage that is being filled included. A version that is in `control` when the
  delete is evaluated protects the stage it names, also one that no snapshot can read any more and that a
  delete of `control` has not removed yet. And what a pass may remove is not gone by that: its delete of the
  staged table removes rows part by part as the server rewrites the parts. One that the server could not finish,
  which the pass ends, leaves the rows it had not removed to a later pass; one that still runs when the pass stops
  waiting is left to the server, which goes on with it and needs no later pass.

By the step itself no row is lost and no row comes to name removed rows: a unit that cannot record names nothing, and
one that records at a head which has `T` names a stage whose stamp `record` found at or above `T`, whose rows no
pass takes while a version left in `control` names it (a unit whose head is below `C` compares with the stage floor
of its own head and can record a stage below `T`: its name is in its own writes alone, and its block, whose `prev`
is below `C`, is not published once the staged delete was evaluated). That holds under
the proviso above and no further: a block that the server had judged when the clock stepped, and publishes after the token
of its slot was forgotten, names what such a pass removed, and under a stepped clock a pass can take a stage of any age,
so that the block need not have been held for as long as a stage takes to grow old ("What it rests on"; "What remains
believed"). What is lost by the step itself is every write that records a stage whose stamp is below `T`, as every
stamp is that is read from the clock while it is behind `T`: a stamp read once the clock has reached `T` is not
below it.
**An operator has no remedy today**: the row only rises, and no command lowers it. The command, which lowers the stage
floor with every writer stopped, is a later slice; until it exists the remedy is to wait for the clock. What shows it:
`Collected.stageFloor`, and `stage-floor=` in a pass's line for a log, is the stage floor that pass went by: the one
its own unit recorded, or the one it read as recorded where it collects no staged table or its unit lost its slot
every time. It is that pass's reading and not the store's `T` when the pass ends: a pass that ran beside it may
have recorded a higher one, and the pass that ends last need not be the one that recorded the highest. A `T`
ahead of the server's clock refuses so whatever put it there: a pass on a clock that had stepped forward, or a clock
set back behind the `T` of a pass on true time. (The engine whose pass read the stepped clock raises its fault at its
next reading of the clock where that shows the clock gone back, "The server's clock", and its service stops; the row
it wrote stays.) No pass tells a
forward step from time that passed, and none is built to (`.local/storage-ports/evidence/engine-combined/a2-facts.md`
has what a rule by the engine's own account of elapsed time would catch and miss).

What was there before, and what `CollectionSuite` holds of it. Beside production's table an engine of two-second
units with a staging horizon of four seconds took, nine seconds after a stage was opened, the rows that a block
landing a second later named (round 8). With the bound in the cutoff: a collector whose staging horizon is two
seconds took a stage that a writer with one of thirty seconds then recorded, on an empty log; and a block that
the server had judged in time and published after the pass named removed rows. The suite has the last two as
cases that failed first: the pass's unit is committed before the pass asks for a staged row, on a store without
a floor row as well; the writer, which was open before the first pass, is refused the stage; the late block is
dropped under the token of the slot the pass's unit took, **while that token is retained** (the block is released
right after the pass, while the table is without the constraints it had passed: the case does not hold it until
the token is forgotten, which is the schedule left as believed; released under the table's own check of the
head, the block is refused, also where the token is forgotten and the clock's bounds are lifted). A third case is the schedule that needs that unit where no floor moves: an empty log, a unit open at
head 0 that names a young stage, a clock that steps forward (the pass is answered a stamp three hours ahead), and
a pass that finds the stage old; its unit takes slot 1, and the open unit's block, which is for slot 1 too, is
refused by the server's check of the head; the pass's engine, which then reads the clock as it is, raises its
fault. A fourth is what stays to be
seen end to end under the table's own constraints: a stage recorded in time, by a unit that opened at the pass's
unit, is named by a block that lands after the pass has decided what nothing names, and its row is read.

**What is safe.** Nothing of a pass needs another statement of it to be right. The floor is recorded before
anything below it goes; any of the rows a delete names may go at any moment; a delete that the server began goes on
by itself when the server is back after a kill. A pass that ends anywhere, by a failure, by its process or by the
server being killed, is gone on with by the next: it waits for the deletes still under way, counts again and sends
what is left (`CollectionSuite` ends a pass at each of its deletes of `control`, at the delete of a staged table and
at a look at the list, with the server killed and with the statement lost; and kills the server while its list
shows a delete unfinished, in the middle of the rewrite of a part of 300 000 rows: the part the server writes when it
is back is younger than the kill, the state at the floor is whole at every moment, and the next pass finds the first
delete done and sends the two after it). Two passes at once, of one engine (they run one after the other) or of two,
are each safe at the floor that their own unit recorded or read, and need not do the same work: their floors are
units, ordered by their slots, each pass sends its deletes at its own floor and below its own stage floor, and a
delete of what is gone removes nothing.

**The life of a slot's token, and what keeps a collected slot empty.** This is the one account of it; "The commit
protocol" and the Scaladoc refer here. A slot's token (`slot-<k>`, the deduplication token of the one block the
slot may hold) refuses a second block for as long as the server retains it, and the server lets go of it in two
ways that are not the same thing:

- *It leaves the window.* The table remembers its last 100 000 deduplication entries
  (`non_replicated_deduplication_window`), the tokens of the blocks that landed and those used up without a block
  alike: a block under a used token is dropped after merges, after deletes that
  leave its part a row (the design's experiment 03) and right after a pass (`CollectionSuite`). This is the
  relation of the protocol section ("The relation"): where entries come at the 500 a second it allows for, a token
  stays in the window for 200 s; where they come at the rates of blocks that a chain of this engine's writers
  reached, for 31 to 44 min. It is all there is on a store that no pass collects.
- *Its part is dropped empty.* When a delete has left a part without a row, the server drops that part about half a
  minute later, and the tokens of the blocks it held come free with it, however full the window is: 35 to 40 s
  after the delete on 26.10.4.207, with the table's `old_parts_lifetime` at one second and at the server's 480 (the
  emptied part goes while the part it replaced is still on the disk: it is not that lifetime). Under such a token
  an ordinary block of another writer stamped then **landed**, and so did a void header stamped then, on a table
  without the check of the head, which refuses both; while the
  emptied part was still active both were dropped
  (`.local/storage-ports/evidence/engine-collection/round6/token_after_emptied_part.py`, each slot's block a part
  of its own). The token of a slot whose part still holds a row stays used. Only collection empties a part: this
  way concerns the slots below a floor, whose headers a pass removes, and among them those whose part is left
  without a row.

(A third way is not of a running server: at a power loss the window loses the records the kernel had not written
back, and what keeps a block from landing twice across a start is the constraint `registered`: "Power loss".)

So below a floor a token may be gone half a minute after a pass, and a collected slot is kept empty by the server's
check of the head: the slot is below a floor, the floor is a header above it, and every block for the slot, a
unit's and a void header alike, names a `prev` below that header, so the server refuses it when it judges it
(`HeadCheckSuite`: a block stamped then, sent once the server had dropped the emptied part). (The floor's own
slot keeps its header, hence its part and its token. A slot below the floor that never held a header is a
used-up hole: no pass frees its token.) What the check does not keep out is a block that the server judged
before the head moved and publishes only after the token of its slot was forgotten ("What remains believed",
the first entry).

*A reading unit* is the other thing a floor should not overtake. The horizon is no fence against that, and it
is not what keeps such a reader from a wrong answer. Every read that the store answers checks the recorded
floor, and a reader below it is refused ("Every read checks the floor").

**The rule, and its grounds: a pass collects only with a horizon of at least twice the stale bound of the table the
engine verified where it started**, and is refused `store-layout` otherwise, before it records a floor
(`CollectionSuite`: an engine of two-second units beside production's table, whose bound is 60 s, with horizons of
4 s and 119 s, and with 120 s, under which a block for a collected slot that carries its unit's clock, or one a
second beyond the bound, is answered code 469). The bound is the table's and not the sender's unit duration: the
table lets a block land for that long whoever sent it. A horizon is no fence: what keeps a reader below a floor
from a wrong answer is the floor's check of its reads, and a block published late is the entry of
"What remains believed". What the rule gives: no engine that the table admits is refused at its start for a horizon
(`n2`) that a pass records (`TableCheck` takes its unit duration in whole seconds; `Floor.check`, which
`createTables` makes, compares the horizon with twice that duration in whole milliseconds).

**What an empty slot behind the head says.** On a store that no pass has collected, a slot behind the head is empty
only because its token was used up without a block, and an empty read-back says that nothing of the unit is in it.
On a collected store it is also empty where a pass removed its header, which may have been the unit's own: the
block landed, its answer was lost, and the unit stayed in doubt for longer than a floor is behind the clock, by a
pause that its process's clock did not count (a suspended host, a paused virtual machine), so that its caller is
still waiting. So **an empty slot is decided by a reading of it together with the recorded floor, by one statement
and so in one reading of `control`**:

- Empty beside no floor, or beside one at or below the slot: it was empty at that reading, since a floor is
  recorded before a header goes. The unit is absent, or goes on to the next slot, as before.
- Empty beside a floor above it: the header may have been there. The caller is told `outcome-unknown`, and the
  unit is not sent for another slot.
- A header in it decides as it always does: the unit's own is the unit committed, another's the unit absent.
- A floor row of a layout this engine does not know, or one longer than this layout writes, is evidence of
  nothing, wherever it puts the floor: the caller is told `outcome-unknown`, and the writer refuses the store
  from then on, `store-layout` for every later unit, before anything of it is sent.

The floor is of the same reading as the slot, and of no other statement: a floor that passes the slot after the
slot was read says nothing of that read. Where each ending reads the slot:

| Ending | The read of the slot that decides | Statements |
|---|---|---|
| the restart exit (the server no longer knows the writer: no attempt can land) | the one with the floor, and the only read of the slot | 1 |
| the close, after the head has moved past the slot | the one with the floor, and the only read after the head moved | 1 |
| the close, after its void header was acknowledged | the one with the floor, and the only read after the void header | 1 |
| a repeat, or a void header, that the server refused by its check of the head | the one with the floor, and the only read after the refusal | 1 |
| an acknowledged block (the hot path) | the read-back by itself, which nearly always finds the unit's header; only a slot it found empty is read once more, with the floor, before the unit goes on to the next slot | 1, or 2 for an empty slot |

At the first four an empty slot leads to the report that nothing of the unit exists, so the reading with the
floor is the first read of the slot there: nothing can pass between two statements, there being one. (Each of
the first three read the slot by a statement of its own first and with the floor afterwards, and only the second decided: a
floor that passed the slot between the two made a unit unknown that was absent when the first ran. The reviewer's
schedule: a restart has fenced the writer; its read of the slot is answered empty while no floor is above it; the
process is suspended before its next statement; another writer takes the slot, the log goes on, a pass collects
the slot; the second reading shows it empty beside a floor above. `UnitMachineSuite` holds that schedule at each
of the three, failing first: the unit is told its absence, and one read of the slot is sent.)

*The residual of the hot path, exactly.* The read-back of an acknowledged block and the reading with the floor
that follows an empty one are two statements. A pause between them that is longer than a floor is behind the
clock, by which the process's clock does not move, in which another writer takes the slot, the head goes on and a
pass collects the slot, ends in `outcome-unknown` for a unit that cannot have landed (its block was acknowledged
and its slot read empty: the token was used up without a block). It never ends in a wrong "absent": a unit is
reported absent only on a header of another's, or on a slot that was empty beside a floor at or below it in one
reading. The read-back stays a statement of its own because it is every commit's, and finds the unit's header in
all but a store that lost a token.

*No caller, no floor.* For a caller that was told `outcome-unknown` at its deadline nothing is read for the floor's
sake, also where the deadline passes while the wait for that statement is computed: at these endings the slot is
then read by itself, as before a floor existed, for what the writer needs of it, and after an empty read-back nothing
more is read and the slot is taken as it was read. So such a unit's block goes on to the next slot also past a slot
that a pass emptied; the server keeps it from being published there, by its check of the head, and the engine
does not ("The stage floor", "What it rests on"). (Before any of this, the caller was
told `unit-too-long`, `lease-ended`, `store-unavailable` or `conflict-with-writer`, each of which says that nothing of
the unit exists, of a unit that had committed and been read by others: the first review's advisory A2.
`UnitMachineSuite` holds every ending by what the reading shows, and the deadline crossed at those boundaries;
`CollectionSuite` the statement on the server.)

So a committing unit is kept apart from every other by the server's check of the head where the server judges
its block after the head has moved, and by its slot's token, until the emptied part is dropped, where the server
judged the block before ("What remains believed").

**A delete that the server cannot finish** (memory for its set, space for the rewrite) stays in the server's list
with its reason, and every later delete of the table waits behind it (observed: a delete of other rows was answered
the same error). A pass that finds one, its own or an earlier pass's, ends it (`KILL MUTATION`), says so
(`Collected.ended`, with the server's exception code and none of its text), sends no further delete of that table and
goes on with the other tables; the next pass tries again. A delete that is still running when the pass gives up
its wait for it (`CollectionLimits.deleteWait`, ten minutes in production, is the cutoff: "For whoever schedules a
pass") is left to the server, which goes on with it, and the pass sends no further delete of that table either.
The table is then reported under `Collected.unfinished`, or under `Collected.ended` where the pass ended a failed
delete in that same wait.

**Staged tables.** `StagedTable(name, columns, named)`: `named` lists the kinds whose rows name the table's stages,
each with an expression of the server over a row's columns that yields them (`StageNames.s1(kind)`,
`StageNames.a1(kind)`, `StageNames.bodyField(kind, field)`, or the adapter's own text). The named stages are those
that any version in `control` names when the server evaluates the delete, whatever its key and its slot: every
version that a snapshot at or above the recorded floor can read is there, and so is one that no snapshot can read
any more until a delete of `control` has removed it. A table without a declaration is never collected. A declaration must yield every stage id its kind holds
for the table: a stage named where no declaration looks is taken for unnamed. A stage id without a clock was made by
an engine before collection existed; a pass leaves its rows alone, named or not.

**The statements, and why they are written so** (26.10.4.207; the experiments are under
`.local/storage-ports/evidence/engine-collection/experiments/`). The server evaluates the condition of a delete when
it rewrites a part, under its own default profile: no setting of the request reaches the condition (a request's
`limit = 2` did not; a default profile's `max_rows_to_group_by` did). The design's statement for the superseded
versions, "delete what is NOT IN the newest version of each key", deleted 99 314 of 200 000 live rows on a server
whose default profile cuts a set short (`max_rows_in_set = 100000`, `set_overflow_mode = 'break'`), and a `SETTINGS`
clause in its subquery did not help: the set is the outer statement's. So:

- no delete names what it keeps. Each names what goes, by `IN`: of each key with several versions at or below the
  floor all but the newest (`arrayJoin(arrayPopBack(arraySort(groupArray(seq))))`); the deletes whose key has one
  version there; the old stages of a table that are in no declaration's names. A set or a subquery that a limit cuts
  short then removes less, and nothing else;
- the two rules that need everything to be seen (a delete is alone only if no other version is there; a stage is
  unnamed only if no row names it) hold inside their subquery, and every subquery carries a `SETTINGS` clause of
  its own with the eleven overflow modes at `throw`, no table filter and no result filter, and the two settings of
  aggregates over nothing. The server keeps the clause in the text of the delete and applies it where it evaluates
  the subquery (observed: the clause's `throw` made a default profile's `max_rows_to_group_by` with `any`,
  `max_rows_to_read` with `break` and, for the names of stages, `max_rows_in_set` with `break` fail the delete,
  which a pass then ends and reports; with five such profiles no delete removed a row that was still read);
- no key, body or id of a service enters a delete's text, which the server keeps in a file, shows in
  `system.mutations` and writes to its log when the delete fails: a delete is bounded by a hash of its keys, not by
  a range of them, and its only values are the floor, the bucket, a clock and the declared kinds.

What no clause reaches is how the server reads the rows of the part it rewrites. The managed provider's server has
an empty default profile, which its provisioning checks (`nix/clickhouse/README.md`).

**The layout version** (`Floor.Layout`, 2). Layout 1 is a store that no pass has collected: no floor row, a log that
begins at its first header, stage ids of any form. Every engine before collection wrote it, and such an engine
checked no layout at all. Layout 2 is a collected store: the floor row, a log whose check begins anew at the
recorded floor after a break at or below it, stage ids with the server's clock, no engine that `Floor.check` refuses
for the recorded horizon, and no unit whose head has the recorded
stage floor records a stage that was opened before it. This engine takes both, and the first pass that writes the
engine's row makes a
store of layout 1 one of layout 2, in that pass's own unit; no row is rewritten. That is the first pass that moves
a floor, or the first pass over a staged table that declares what names its stages, which writes the row for its
stage floor also where no floor moves (slot 0, with the recorded horizons). A floor row whose body names another
layout was written by a later engine under rules this one does not know, and one whose recorded horizon is below
twice this engine's unit duration lets a unit outlive what a pass keeps for it. Who tells `store-layout`, and
what a service sees:

- `createTables`, the start of every service on the engine: the start ends, before any unit.
- A pass: before it records a floor.
- A writer that reads the floor where its chain broke: that unit fails before its `work` runs.
- A unit that records a stage whose age passes, where the floor row at its head names another layout or is longer
  than this layout writes one (`record` reads the stage floor only then: a stage that it refuses for its age is
  spent, nothing is read for it, and its unit is not failed): `record` throws `store-layout` and the unit sends no
  block, also where its `work` catches that; its caller is told what escapes `work`, else the first failure that a
  read of the unit kept. Its stage stays as it was.
- Every later unit of a writer whose commit met such a row beside a slot it found empty: that unit's caller was
  told `outcome-unknown`, and the writer refuses every unit after it, before anything of it is sent.

One reader of the row judges no layout: the check of a read takes `max(n1)` over the row's versions as the floor
whatever layout a version names (a read's statement cannot refuse a store, and a unit's reads go on in a service
that is the wrong release for its store). So "no unit is answered from a state that a pass has partly removed"
holds beside a later layout only while that layout keeps `n1` of this row as the slot floor, with today's
meaning; a layout that gives the row another meaning has to keep this engine from reading the store at all (its
service's own layout row, below). No other layout exists.

The last two are a running service's, and the engine stops nothing for them: `engine.faulted` does not end, the
service's reads go on, and its writes fail `store-layout`, each of the two kinds from the unit that first met the
row. It is the wrong release for its store. The store keeps the longest horizons a pass ran with: a pass
configured with shorter ones uses the store's.

What an engine *before* this layout does on a collected store: it cannot refuse by a version, since it reads none,
and its reads check no floor. What keeps its units above a floor is time alone, the unit duration of its
production bounds, 60 s, against a horizon of ten minutes, and time is no fence: where the server publishes a block
late or its clock steps, such a unit can read at a head below a floor and be answered from what a pass left
("Every read checks the floor"). It checks no horizon either, so one configured with units longer than half the
store's horizon is not refused. A pass leaves the rows of its stages alone, whose ids have no clock. It stops with
`store-fault` where its chain check meets headers a
pass removed: when it starts over a log whose removal of headers was interrupted, or when its writer idled past a
floor. A release that must refuse such a store at its start does so by its service's own layout row, which
`ClickHouseStorage.migrate` and `ClickHouseAccounts.initialize` settle: the slice that makes a service collect
raises that row (Haystack's is 2 today).

**Who can run a pass.** A user of the server that holds, beside what every unit needs, `ALTER DELETE` on `control`
and on every staged table the pass collects, and `SELECT ON system.mutations`: the server's list of unfinished
deletes, by which a pass waits for a delete and ends one the server cannot finish (`KILL MUTATION`). The pass's
first statement asks the server for exactly these (`CHECK GRANT ALTER DELETE ON <database>.control, …, SELECT ON
system.mutations`: one statement, answered 1 or 0 for the user as it is signed in, roles included; it writes
nothing). A user that lacks one is asked for each and refused with `CollectionNotPermitted`, which names every
missing privilege in the engine's words (`ALTER DELETE ON <database>.<table>`, `SELECT ON system.mutations`, no
text of the server): **no floor is recorded, no slot is taken and no delete is sent** (`CollectionSuite`: a user
with the five privileges of a service, with the list alone, with the deletes of `control` alone; then with all of
them, and the pass runs). Before this was asked first, such a pass moved the floor in its unit and then failed
`store-unavailable` with the server's code 497 at its first look at the list or at its first delete (the same case,
run before the question was built: the floor row was there). A privilege that is withdrawn while a pass runs still
fails the pass so, at the statement that needs it.

**A service's own user at the managed provider cannot run a pass**, and must not be able to: it holds no mutation
privilege (`nix/clickhouse/README.md`, "The restricted user"). With `ALTER DELETE` on its
own database a key's user read every other key's rows through the condition of a delete of its own table, which the
server evaluates with its own access and not the user's; slice X1a granted the two privileges and took them back.
The provisioned lane (`haystack-clickhouse-provisioned-jvm`) asserts the refusal as that user. Which identity runs
a pass in a deployment is the owner's decision (Q309) and is not built. What that identity's credential is worth:
with `ALTER DELETE` it can delete any row of the database and drop a partition, and `DETACH`, `REPLACE PARTITION …
FROM` and `MOVE PARTITION … TO TABLE` are its as well, by which rows enter `control` without its `CHECK`
constraints and without a block's deduplication (each done with those privileges in slice X1a's provider check,
`b5f22b2b`; `ATTACH PARTITION … FROM` alone needs only `INSERT` and `SELECT`); and on a server that other databases
share, a delete's condition reads all of them for it.

**For whoever schedules a pass.** `collect` runs its removal as one blocking call and has no stop. `deleteWait`
is the cutoff of each wait of a pass for a table's unfinished deletes to end, the wait before the table's first
delete and the wait after each delete the pass sends, and no bound on the clock: the pass reads it only after a
look at the server's list, so a wait can outlast it by a pause of `pollPause` and by the statements under way, a
failure of which is the pass's. `Collector.quiet` has what a wait answers at each look: after its `Ended` or
`Running` the table gets no further delete of this pass and is reported under `Collected.ended` or
`Collected.unfinished`, and the pass goes on with the next table. A table has no bound of its own: it takes at
most one wait more than the pass sends it deletes, which are up to two for each bucket of `control` and one for its
headers, and up to one for each bucket of a staged table ("Cost" has what the number of buckets is taken from). A
call that is cancelled
while it removes is answered when the removal has returned, which says nothing of the deletes: a statement of the
pass that fails ends the removal where it stands, with the deletes after it not sent. Closing the engine waits for no
pass: it waits for the
writing unit that runs and for the reading units and staging calls that were admitted ("What it guarantees"), and
then closes the client, also under a pass that still removes. Run in a process of its own beside one that writes all the time, the floor's unit can lose its slot
each of the 8 times it is made; the pass then removes at the recorded floor and moves none (`floorConflicts`): the
writing process, where the floor's unit waits its turn in the queue, is the place for the pass that must move the
floor. A pass over staged tables writes at every pass (its stage floor), so its unit is a writing unit like any other:
where it commits, a writing unit that read its head before that commit and sends its block after it does not
commit, as beside any other writer. What that unit's caller is told depends on what resolved the call:
`conflict-with-writer`
where the block was acknowledged and a read of the slot showed the other header while the caller waited, the class
of a constraint's refusal where the server refused the block, or `outcome-unknown`, as where its deadline passed
before the unit was resolved; what the caller may assume after each is in the table of failures ("What it guarantees").
And the first such pass after a restart of the server, by an engine whose writer registered before the restart and
has sent no block since, fails `store-unavailable` once, as the first writing unit of every such writer does (its
block is refused `registered`, and the next unit registers anew); whoever schedules passes runs that one again. An
engine whose writer holds no registration, as one that has run no unit that may write yet, registers before its
unit opens and is not refused so. And a
pass tells the stage floor it went by (`Collected.stageFloor`, `stage-floor=` in its line; another pass may have
recorded a higher one since): one that is ahead of the
server's clock means that no stage whose opening stamp is read while the clock is behind it is recorded by a unit
whose head has it ("The stage floor"). A pass over staged tables whose unit commits also leaves work for a later one:
a header, for the `control` leg of a pass whose floor is above it, and a version of the engine's row, for that of a
pass whose floor is at or above a newer one ("A pass, statement by statement", step 2; "Cost").

**Every read checks the floor** (owner decision Q317). A unit is kept from a head below a floor by time: its
snapshot ends a unit's duration after its opening read, and a floor is at least twice that behind the server's
clock. Time does not always keep it. The second review's schedule needs no clock to step: with units of 1 s and a
horizon of 2 s a writer opens at t=0, its block is judged just before t=1 and published at t=1.4; a reader opens at
t=1.39 at the slot before it; just after t=2 a pass takes the block's header for its floor and removes the version
the block replaced; at t=2.2 the reader, whose deadline is t=2.39, asks for the row and was answered that it is
absent. So every read that the store answers is held against the recorded floor itself, and a snapshot below it
fails `unit-too-long`, the class of a unit whose head a floor passed, which ends the unit as a read after the
deadline does:

| Read | How it checks | Statements |
|---|---|---|
| `get`, `range`, `getAll`; a page of a writer's chain check; the two reads of a pass's own unit (the newest header older than the horizon; the engine's row); the read of the engine's row by a unit that records a stage | in its own statement: a scalar subquery beside the deadline's, `(SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String}) FROM control WHERE kind = 'engine.floor' AND key = 'floor') = 0`, its message a parameter that the client fills at each sending | as before |
| `staged`; an adapter's statement (`select`) | by a statement of its own that follows it, `SELECT <the same subquery> AS kept`: one row, which lets the read go on as it was (its rows, or its own failure), or the refusal, `unit-too-long`; with any other answer, or none, the read fails `store-unavailable`. It follows a statement that was answered with its rows, one whose answer was longer than the engine takes, and one that the server answered with an error that is not the unit's end already. It does not follow the refusal by the snapshot's deadline or, for a statement with a time bound of its own, its end at that bound (each ends the unit, `unit-too-long`), nor a statement that had no answer | one more each, where it follows |

`max(n1)` over the versions of the engine's row is the newest floor because no version carries a lower floor
than an earlier one. The row is written by a pass's unit alone, with the greater of the recorded floor and the
pass's own candidate, also where a pass writes it only for its stage floor, at every pass over staged tables, and
where a pass under a longer horizon finds an older header for its candidate (`CollectionSuite`: three such passes,
the row's versions in slots 1, 4 and 5 with the floors 0, 3 and 3). A unit's block lands only after the head it
read, where the version it read is the newest.

What the engine reads of the store without the check, and why none of it answers a unit: the opening read (the
head and the clock: it is where a snapshot begins), the read-back of a slot and the slot with the floor (the
commit's own; no row of the state), the recorded floor as the store holds it now (`createTables`, a writer whose
chain broke, a pass that goes on at the recorded floor: the floor itself), and a pass's counts, which are of what
it is about to delete at the floor it recorded.

- *Why the same statement is enough for rows of `control`.* A pass records its floor before it removes anything:
  the floor's unit is committed and read back before the first delete is sent, and a delete removes a row by
  writing its part anew, later still. So a set of parts of `control` that lacks a row which a delete at floor F
  removed was made after F's row was added: it holds that row, or a later floor's (no pass removes the newest
  version of a key unless that is a delete, which the engine's row never is, and floors only rise, so the greatest
  `n1` a set of parts holds is its newest floor). And one
  statement reads its rows and the floor from one set of parts: the server gives every read of a table inside one
  statement the same snapshot of it (`enable_shared_storage_snapshot_in_query`, the server's default, which the
  statement sends). A floor at most the head therefore means that every delete whose work the rows can show was
  sent at a floor at most the head, and such a delete removes nothing of the state at that head.
- *By experiment* (`.local/storage-ports/evidence/engine-floor-check/probes/p01_one_statement_snapshots.*`, on
  26.10.4.207): a statement held for three seconds at each snapshot it takes (`merge_tree_storage_snapshot_sleep_ms`),
  while a second connection commits above its head, records the floor and waits for the deletes. With the shared
  snapshot the statement answered the rows and the floor of one instant: both of before the pass (its row), or
  both of after it (refused). With it off the server took the snapshot of the statement's table before that of the
  subquery in its condition, whichever stands first in the text: the floor was read after the rows, which is sound
  as well. Of the 18 arrangements over `control` alone, six put the pass between the statement's two holds, one
  trial each, on the probe's own statements (a read of a key with the check last and first in its condition, and
  a table expression), not on the engine's requests; in the other twelve the pass was over before the first hold or
  began after the statement. In none were rows of after the pass answered beside a floor of before it. The
  argument does not rest on the probe. `CollectionSuite` holds a pass in a proxy before each of its deletes over the large part of
  experiment 03c: from the moment the floor is recorded, with nothing removed yet, before each of the three
  deletes, and in the reads that run while the server's list shows a delete unfinished (they are not attributed to
  one delete: the rewrite of the large part is the one that lasts), a unit below the floor is refused at every
  read and a unit at or above it reads its state whole.
- *Staged tables are other tables.* A statement that reads a staged table and the floor reads two tables, each at
  the instant the server takes its snapshot, which the statement does not choose. The check is sound when the floor
  is read after the rows: a floor that is at most the head afterwards was at most the head when the rows were read,
  so every delete of staged rows that the rows can show was judged against a `control` that still held every
  version the snapshot reads, and the stages those name are not unnamed. (That is of the stages that committed
  versions of the snapshot name. A stage that only a put of the unit's own names, not yet published, is unnamed to
  a pass: a staged read of it can find the rows gone at a head that no floor has passed, and the check does not
  refuse it: "The stage floor".) One statement cannot hold the server to
  that order. For the engine's own staged read the server was seen to take the staged table's snapshot first; a
  statement of an adapter's shape with the check in its declared table, whose staged table stands in a subquery of
  a condition, had the floor read first and was answered without the staged rows that a pass removed in between
  (the same probe). So the floor is read by a second statement, sent when the first was answered. The engine cannot
  tell what an adapter's text reads beside its declared tables, so every adapter's statement that is answered with
  its rows is followed by it, and `decode` is given the rows only afterwards: it sees no row of a snapshot that is
  refused. The floor is asked
  also where the server answered the first statement with more than the engine takes of an answer: its rows are
  not read, and a snapshot below the floor is refused as that and not as a store that failed (`CollectionSuite`: a
  statement whose answer is short while its row is there and long once a pass removed it, and a staged read of
  three rows, through an engine bounded at 40 bytes). And it is asked where the server answered the first
  statement with an error that is not the unit's end already: a statement can fail because of what a pass removed
  (`SELECT intDiv(1, count()) AS n FROM docs` answers its row on the intact snapshot and divides by zero below
  the floor, where the pass removed that version). The floor's refusal is `unit-too-long`; at or above the floor,
  and where the floor's statement has no answer, the read fails as it did, `store-unavailable` with the server's
  code for the statement's own error (`CollectionSuite`, on the server; `UnitMachineSuite`, each answer). The
  unit's end already is the engine's own refusal by the snapshot's deadline and, for a statement with a time bound
  of its own (`within`), its end at that bound: each is `unit-too-long` as it is, and the floor is not asked after
  it. A statement that had no answer at all is followed by nothing: nothing is known of the server then.
- *The answer stays self-framing.* The refusal is an error of the server with the code of `throwIf` (395) whose
  text begins with the message of the engine's check, and never an empty result: a scalar subquery is evaluated
  whatever rows the statement finds. Neither the code nor any words say that the engine refused: `throwIf` raises
  395 whoever wrote it, and an adapter's own message can be, begin with or hold whatever words the engine's has.
  So the message of a check is made for one sending of one statement. It is no text of the statement but a
  parameter of the request (`throwIf(…, {snapshot_expired:String})` for the deadline,
  `{snapshot_collected:String}` for the floor), which the client fills at each sending with the check's word and
  a mark that it draws at random for that sending (`snapshot-collected 0b9b6c1e-5d0c-…`). The client takes for
  the engine's refusal one answer only: it names the statement's query id, has code 395, and its text begins
  `Code: 395. DB::Exception: `, then a message that this sending carried, whole, then the server's own next
  words, `: while executing 'FUNCTION throwIf(`, which is how 26.10.4.207 frames the message of a `throwIf`. So
  a statement is refused only by a check it carries (an adapter's statement and a staged read carry the
  deadline's alone), and one that carries none is never told a refusal. Every other 395 is the statement's own
  error: `SELECT throwIf(count() = 0, 'missing document') AS n FROM docs`, and the same statement with
  `'snapshot-collected: missing document'` or the bare word for its message, at a live head is
  `store-unavailable` with the server's code, after the floor was asked as after any error of the statement's
  own; below a floor the floor's statement says `unit-too-long`.

  *What that match is, exactly.* The message ends where the server's frame begins. A longer message that begins
  with this sending's is another's wherever it goes on with a space, a colon or any other text: the frame does
  not follow the message there (`ClientServerSuite` has the server's answers to a message with ` missing
  document`, `: missing document`, `; `, `)`, `. ` and a digit after it). Two continuations read as the message
  itself and are taken for it, since no head of a text tells them apart: a last full stop, which the server
  removes from a message before its frame (`M.` is answered `M: while executing …`), and the words of the frame
  written into the message. What follows the frame is the server's own abbreviation of the statement, which cuts
  a long constant short (`...`), so nothing there can be held to the message either. (The match ended where the
  next character was none of a mark's: `snapshot-expired <mark>: missing document` was taken for the engine's.
  The reviews of X9-2's first candidate.) Each of the two needs the message of the sending, mark and all, in the
  statement that throws it.

  *What keeps the mark from an adapter's statement, and what does not.* The message is a parameter of the
  request, and an adapter's text cannot take it: a text that has a substitution of `snapshot_expired` or of
  `snapshot_collected` (`{name:Type}`, in every spelling in which the server reads one: with spaces, line ends,
  a no-break or a zero-width space, a byte order mark or comments of any kind between the brace, the name and
  the colon) is refused before it is sent. That is what a parameter is in a statement, and the name is not: in
  a literal, as an alias, in a comment, the name is the statement's own text, and so is the whole spelling of a
  substitution inside a literal, a quoted identifier, a comment or a heredoc. Such a statement is sent as any
  other: `SELECT throwIf(count() = 0, 'snapshot_expired') AS n FROM docs` comes back as the statement's own 395,
  after the floor was asked. (A text was refused for holding the name anywhere, which refused that statement
  and an alias of the name before they were sent. The same reviews.) The engine reads the text for this as the
  server's lexer was observed to read it, rule by rule (probes `p03` and `p04` of
  `.local/storage-ports/evidence/engine-combined/followup-1/repair-1/probes/`); where its reading could differ
  from the server's it refuses: a text that spells the substitution and has a literal or a comment without an
  end, which the server takes for no statement either. The mark is not the query id, which a statement can ask
  the server for (`currentQueryID()` is a constant to `throwIf`); and `throwIf` takes no message from a row, so
  no data of a store becomes one (both observed, the probes of `…/followup-1/probes/`).

  The mark is not kept from a statement that is written to fetch it. The server's list of running statements
  shows a statement's text with the values of its parameters put in, so a statement that reads its own text
  there (`system.processes`), sent by a user that may read that table, learns the mark of its sending and
  throws the engine's message as its own: at a live head it is told `unit-too-long`, and the floor is not asked
  (observed, probe `p03`). No statement does that by accident, and nothing in the engine closes it. A grant
  does, where the user is refused that table, as the managed provider's key users are
  (`.local/storage-ports/evidence/engine-collection/experiments/x1_grants.txt`); the suites' administrator is
  not ("What remains believed"). (First the code was taken for the refusal,
  then the engine's words wherever the text of the error held them: each time a statement of an adapter's ended
  its unit `unit-too-long` at a head that nothing was wrong with, and the second time the floor was not asked.
  `CollectionSuite` has an adapter's own message, the engine's words as the message, at its head and within it,
  at a live head and below a floor, and the engine's own check in the same statement past the unit's deadline,
  each also through an engine bounded at 40 bytes: a refusal is told with the first 4 096 bytes of its text
  whatever bound the request has for its rows.) The floor's own statement answers one row; none, another value and
  an answer that is not the server's are no answer (`store-unavailable`). And the refusal is the server's answer
  to *this* statement or it is none: code 395, and a bounded statement's 159, end a unit only in an answer that
  names the statement's query id. Under another statement's id, or under none, the answer is a failure without a
  code, `store-unavailable` (`Answer.Verdicts`). The answer of an earlier, expired read that an intermediary
  returned to a read at a live head ended that unit as too old before this was held (`ClientSuite`,
  `UnitMachineSuite`: a read of a key, a page of the chain, an adapter's statement and the floor's statement,
  each under the statement's id, another's and none).
- *A unit that began before the store had any floor* finds no floor row: the aggregate over nothing is 0, and
  nothing is refused. Once a first pass records a floor above its head, its next read that the store answers is
  refused like any other, by the read's own check or by the floor's statement where that follows.
- *A unit that writes* is refused at its reads in the same way, and at the page of its chain check where the
  floor is above the head it opened at; one that reads nothing of the store is not checked here: its block is
  another matter ("The server's check of the head").
- *A read that the unit's own writes answer is not checked* (`get` of a key the unit wrote or deleted, `getAll` of
  such keys alone; the governor's ruling on the second review of this slice). It sends no statement, so there is
  none to carry the check, and it is not given one: it answers the unit's own write and nothing of the store's
  history, which is all that a floor can make wrong; and the unit that asked commits nothing, since a floor above
  its head is a header above its head: a block sent for the slot after its head is refused by the server's check of
  the head; what its caller is told depends on what resolved the call ("What it guarantees",
  "Isolated").
  `CollectionSuite` holds it: a second engine's pass puts the floor above an open unit's head, the unit
  is answered its own put and its own delete, and nothing of it lands. Such a read is still held to the unit's
  duration by the engine's own clock.
- *What the check is not: a fence against a write below the floor.* It refuses a snapshot that a floor has passed;
  it does not keep a block out of a collected slot. Where one lands there late ("What remains believed", the first
  entry: an `INSERT` held in the server from its constraints until the token of its slot is forgotten), a unit
  at or above the floor is answered otherwise than before, and
  rightly by the check: a pass removed the delete of `x` that was alone at the floor, a delayed block that puts
  `x` lands in an earlier slot, and a read of `x` at the same head, which was answered that `x` is absent, is
  answered the row. So what a unit at or above the floor is answered is the state at its head provided no block
  is published after the server has forgotten the token of the slot it was sent for. The server's check of the
  head keeps out every block that it judges after the head has moved; for one that it judged before, a later
  slice's wait is to enforce the proviso (the pass waits for the commits in flight before it reclaims). The staged rows have
  the same proviso and no other ("The stage floor"): a row comes to name a stage whose rows a pass has taken
  only by such a block, and that block need not land in a collected slot: where the window has passed the
  token of its slot it is published beside the header that took the slot, and a pass over staged tables alone
  collects no slot at all. The floor's statement after a staged read does not refuse the reader of that row,
  whose head is above the floor.
- *The protocol's reads are not held to the bound for data.* The check in a statement, and the statement after one,
  would be worth little if an engine that reads its data in small answers could not read its floor: the opening read,
  the clock, the floor's statement, a pass's read of the newest old header (128 bytes), the read-back of a slot (4
  096), the slot with the floor (1 024), a page of the chain (128 and 46 a header) and the engine's row at a unit's
  snapshot (410: a pass's unit, and a unit that records a stage) each travel under a bound of their form, and a
  refusal is told with its text whatever the bound. So do a pass's own reads: whether its user may delete, each count,
  and the server's list of unfinished deletes, which is asked as three numbers (how many, how many failed, the
  server's code for the oldest failed one) and not as the server's texts, are one row of numbers (128 bytes); the
  answer to the statement that ends a failed delete is not read; and the counts by kind, whose answer grows with the
  kinds a store holds, have a bound of their own, 65 536 bytes, beyond which the pass counts what a delete names as
  one number and reports it without the kinds (`Collected.Untold`). Where either of a delete's two counts is so, the
  one before it or the one after, what went is the difference of the two totals, reported without the kinds: a count
  without its kinds and a count by kind have no name in common, and subtracted name by name they reported every row
  that a delete had named as removed, those that stayed with them, where a delete was ended before it had finished
  (`CollectionSuite` has that delete; rows that stayed keep the floor from being settled, as before).
  `CollectionSuite` runs an engine bounded at 40 bytes through its commits, a fresh writer's chain, a unit below the
  floor, three passes over a staged table, a unit that names a stage, and a pass that removes garbage of two kinds by
  each of its three deletes, one of the kinds with a name of a hundred bytes. (A pass's reads were held to the bound
  for data: that engine recorded its floor and failed at its first count by kind, before its first delete, at every
  pass; and once the floor had passed two versions of the engine's own row, which a pass over staged tables writes at
  every pass, the count of those alone was an answer of 42 bytes.) What is held to the bound for data is every read of
  data, and nothing of the protocol.

*What the check costs.* The engine's own requests, replayed with and without the check against stores of 10^5
and 10^6 row versions on the engine's tables (slice X8's `x8_cost.py`, run again on this tree with the requests
this engine sends: `.local/storage-ports/evidence/engine-combined/cost/`; 26.10.4.207; half of the versions of a
kind before `engine.floor` in the sorting key and half after it, one large part and a few small ones, the floor's
row in the large part; 200 reads of each shape in each form, alternating, each with keys of its own; "rows" is
what the server says it read). The host's 1-minute load, sampled every five seconds for the seven minutes of the
run: 49.8 when it began, between 28.8 and 68.8 during it, at or above 64 in ten of the 85 samples (two bursts of
some twenty seconds, of other work on the host), 40.9 at its end.

| Read | Statements: before / after | Rows the server read, median, 10^5: before / after | 10^5 versions, ms, p50 (p90, p99): before / after | 10^6: rows | 10^6 versions, ms: before / after |
|---|---|---|---|---|---|
| a key (`get`) | 1 / 1 | 16 385 / 24 577 | 7.5 (9.0, 13.5) / 10.7 (12.8, 20.9) | 16 385 / 16 389 | 7.7 (9.5, 20.5) / 11.2 (14.2, 26.2) |
| a range of about a hundred keys | 1 / 1 | 1 730 / 9 922 | 7.8 (10.7, 15.0) / 11.0 (14.8, 25.0) | 8 193 / 8 197 | 8.8 (11.4, 16.1) / 12.3 (14.5, 17.7) |
| several reads (four keys, two ranges) | 1 / 1 | 50 882 / 59 074 | 75.0 (86.6, 122.1) / 78.5 (97.2, 318.2) | 500 014 / 500 018 | 796.5 (920.7, 1 202.9) / 803.2 (946.7, 1 129.6) |
| an adapter's statement over a table of about a hundred keys | 1 / 2 | 1 730 / 9 923 | 6.8 (8.4, 18.6) / 11.5 (14.0, 41.9) | 8 193 / 8 198 | 9.3 (12.3, 23.6) / 15.3 (20.2, 27.1) |
| a staged read | 1 / 2 | 5 / 8 198 | 5.2 (6.4, 8.5) / 10.1 (12.2, 13.4) | 5 / 10 | 6.2 (10.4, 22.5) / 12.8 (19.5, 33.5) |
| a page of the chain | 1 / 1 | 16 384 / 24 576 | 4.9 (5.2, 7.9) / 7.9 (8.7, 11.6) | 8 / 12 | 5.8 (7.8, 14.5) / 9.3 (13.1, 25.9) |

So the check in a read's own statement cost 3 to 3.5 ms at the median here for a key, a range and a page of the
chain, and 3.5 and 6.7 ms for several reads in one statement (75.0 to 78.5 and 796.5 to 803.2), and reads the
granule that holds the floor's row, 8 192 rows of three columns at the most (four rows in the larger store, as the
server counted them); the statement after a staged read or an adapter's statement cost 4.7 to 6.6 ms. The first
run of these requests, on slice X8's tree, was on a saturated host (a load of 65 when it began and 111 to 113
during the smaller store) and gave 4 to 6 ms and 6 to 10 ms for the same two; this one is of a host under its
ordinary load, not of a quiet one: the rule for it was a load below 64 throughout, which the two bursts broke,
and it was not run a third time.

No read gained a statement but a staged read and an adapter's statement, and every unit that sends one of those
gains one statement for each that the floor's statement follows (one answered with its rows, with more than the
engine takes, or with an error that is not the unit's end already). That is every unit of the retrieval index that
runs a statement over declared
tables, wherever it is called from: a query is its statement and the floor's (three statements with the opening
read, where they were two); a claim gains one after the statement over its queue and one after the read of the
chunks; `putAll` and a single `put` gain one after the statement over the owners' preferences; and `visible`,
which the index answers for each hit of a page from a read of the source and a statement over the owners'
preferences, gains one a hit. The retrieval suites' lists and counts follow (`ClickHouseProjectedAgainSuite`,
`ClickHouseScopeHintSuite`, `ClickHouseQueueSuite`), and so do the counts that Haystack's README pins for the two
routes whose units run the index's statements (`haystack/server/README.md`, "Measured through the routes"),
counted on the engine's wire through the routes: an item's `put` is 12 statements where it was 10 (the floor's
statement, and the engine's row where the unit records the chunks' stage), and `retrieve` of a page of ten hits
is 34 where it was 23 (3 in
its first unit, the opening read, the query and the floor's; 31 in its second, the opening read and for each hit
the source, the preferences and the floor's): eleven statements more on a route measured at 333 ms, at the 4.7 to
6.6 ms above. Chronicle's reads of a session run statements of the storage's own, and each gains the floor's
(`chronicle/README.md`: a page of messages is 9 statements where it was 6); so do its Find and the context of a
message, the pages of rows of an Activity read and of a hint, and a collector's first report (a page of Find is 8
where it was 5, the context 10 or 12 where it was 6 or 7, an Activity page 9 where it was 7). Blabber's start
gains one after its statement over the messages' columns, and its worker's poll one, as every poll of the
index's queue (`ClickHouseSearchSuite`). The accounts' adapter, Haystack's item
storage and its item search, and Chronicle's start read by keys and ranges alone: none of their counts changes.

*An option that is not built: one check where a unit ends.* The floor only rises, and what a unit read leaves it
only when its `work` has returned: a single read of the floor then, at most the unit's head, says that it was at
most the head at every read before. It would cost one statement a unit (5 to 7 ms above) where the built form
costs 3 to 3.5 ms in every read of `control`'s rows and a statement after every staged read and adapter's statement:
less from the second read of a unit on (Haystack's `retrieve` of ten hits would be 25 statements, one more in
each of its two units, where the built form is 34; its `put` 12 either way). It gives the same guarantee for what
a unit returns, and a weaker one
inside it: `work` and `decode` would see the rows of a snapshot that is then refused, and act on them before the
refusal (a row that names a stage without rows, say, fails an adapter's own invariant first, so the check would
also have to run when `work` throws). The owner's wording is a check in every read, and that is what is built; a
middle form, the check in the statements of `control`'s rows as now and one statement at the unit's end in place
of one after each staged read and adapter's statement, has the same trade for those two reads alone (the same 25
for that `retrieve`).

**What remains believed**, beside what the engine believed before. Each entry says what holds whatever the
belief, and what follows where it fails.

- *No block is published after the server has forgotten the token of the slot it was sent for.* Then every
  header that is published names as its `prev` the newest header below its own slot, and no slot holds more than
  one, which is what the chain, a unit's state at or above a floor and the stage floor argue from. The engine keeps
  it in what it sends while a
  caller waits, and not after (`Commit.attempts`, `Commit.emptied`; "The stage floor", "What it rests on", has
  the rule in full). A unit's block goes to the slot after the head the unit read, never past a slot in which it
  finds a header, and to the next slot, with the same `prev`, only after it was acknowledged and its slot read
  back empty. While the caller waits, that slot is read once more with the recorded floor, and the block goes on
  only where no floor is above it (a token used up without a block), and to no slot where one is (a pass may
  have emptied it). After the caller was told `outcome-unknown` at its deadline, the block goes on by the empty
  read-back alone; what then keeps it from being published past a slot that a pass emptied is the server's
  check of the head, and not the
  engine. Where the server publishes the block, nothing but the token of that slot keeps it out of a slot that
  another unit took: the check of the head, `not_stale` and `lease` judged it earlier, when the server evaluated
  its constraints.
  So the belief fails by one thing, **an `INSERT` that the server holds between its constraints and its
  publication until it has forgotten the token of the block's slot**, and the server forgets a token in two ways
  ("The life of a slot's token") that need different things:
  - *The window has passed the token*: it has taken 100 000 later entries, blocks that landed and tokens used up
    without a block alike (200 s where entries come at the 500 a second that the window's relation allows for; 31
    to 44 min where they come at the rates of blocks that a chain of this engine's writers reached). Nothing
    need have been collected and no horizon is waited for: the block is published in its slot, beside the header
    of whatever unit took that slot meanwhile, or alone where the slot's token had been used up without a block
    and another unit committed beyond it with the same `prev`.
  - *The slot's part was deleted*: a pass's floor passed the slot, the pass removed its header and its rows, and
    the server dropped the emptied part with its token 35 to 40 s after the delete (measured on 26.10.4.207).
    Only this way needs the collector's horizon. The slot has to be taken by another unit and a later header to
    become a pass's floor: a floor is the newest header whose stamp is a horizon old, that stamp is of a reading
    after the opening read of the held block's unit, and the held block was judged at most the table's stale bound
    after its own unit opened. So here the `INSERT` is held for longer than the collector's horizon less the table's
    stale bound,
    and then the half minute.

  Two things follow from the one failure:
  - *A late row, visible at a head that read otherwise before.* By the second way, in a collected slot: the block
    is published in the slot that another unit held and a pass emptied; its writer reads it back and reports the
    unit committed, two units have committed from one head (I6), and a unit at or above the floor reads what
    that block put below it. The floor's check does not refuse that reader, whose head is not below the floor
    ("What the check is not"). By the first way: beside the header that took the slot, two headers in one slot
    (I2); alone in a slot that was passed over, a header below one that names the same `prev` (I3). On either a
    fresh writer's check of the chain fails `store-fault` (`FaultSuite` has the first with a window of three
    blocks).
  - *A committed row that names a stage whose rows a pass removed.* The held block names a stage; a pass found the
    stage unnamed and below its stage floor and removed its rows. By the first way no slot is collected: the
    block's slot is taken by the pass's own unit (a pass over staged tables alone, which empties no part) or by
    another unit with the pass's unit after it, or was passed over with the pass's unit beyond it, and the block
    is published in that slot when the window has passed the token. By the second way the block's slot was taken
    by another unit and emptied by a pass.
    Either way the stage has to be old enough for the pass that takes it, which is that pass's rule and no wait
    of the block's own: opened before the stage floor that the pass goes by, which where no higher one is
    recorded is the pass's stamp less its staging horizon and the longer of that and the table's bound ("The
    stage floor"). A collector whose staging horizon is shorter than the writer's, on a store that records no
    longer one, can take a stage that the writer has just recorded; with one configuration a stage is that old only when the block
    that names it has been held for the collector's staging horizon less the bound at the least.

  The figures. The late row in a collected slot, production: a horizon of 600 s against a bound of 60 s, so 540 s
  inside the server and then the half minute. The row that names removed rows: until the token of the block's slot is
  forgotten by either way (the window's time; or those 540 s and the half minute), and with one configuration besides
  for as long as a stage takes to become a pass's, production's staging horizon of 3 600 s against 60 s, so 3 540 s at
  the least (a stage recorded at the end of its hour; 7 140 s for one recorded at once). A collector whose staging
  horizon is shorter than the writer's needs no such time. The suites' small engines: a table and units of 1 s under
  horizons of 2 s, where the two are 1 s and 3 s, seconds, before the half minute of an emptied part (the second
  review's schedule of the stage floor: a naming `INSERT` parked after its constraints, its slot taken and its row
  superseded, a pass after four seconds, the emptied part dropped, and the parked block published). `FaultSuite` holds
  an `INSERT` there, by a bound on the bytes a second that its statement may write: while the token of its slot
  is retained the held block is dropped, and on a window of three blocks, which another writer exhausts
  meanwhile, it is published beside the header that took its slot. The cases of collection hold none there: a
  proxy holds a request before the server has it whole, which is before its
  constraints, and the cases of a block published late lift the constraints instead; the cases of the slot's token
  release the block while the token is retained. What closes it is a later slice's, to be shown on a server
  that really holds an `INSERT` between its constraints and its publication: the pass waits for the commits in flight
  before it reclaims. **Nothing in this engine closes it: no margin, no wait, no retained header and no bound is built for it.**

  Short of that condition a block that is published late costs no correctness. For as long as the server took
  over the floor's own block a unit can hold a head below a floor, and its reads are refused (the second review's
  schedule with a steady clock, `CollectionSuite`); a stage's writer that is slower than a pass's choice allows is
  refused the stage and stages again. The horizon is held to twice the table's stale bound and to no more:
  production's leaves 480 s beyond twice its bound (600 against 2 x 60), and a configuration at exactly twice,
  which is accepted and which the short engines of the suites have, leaves none. A margin was not made a rule: the
  allowance of the window's relation (`ControlTable.PublicationSeconds`, 40 s) is no measured bound, and every
  suite that waits for a floor in real time would wait it out as well.
- *The server's clock does not step forward under a pass over staged tables by more than that pass's offset* (the
  staging horizon the pass goes by, the longer of the store's and its own, and the longer of that and the table's
  bound: "The stage floor", how `T` is chosen). By the step itself no row is lost and no
  row comes to name removed rows; what it costs is every stage whose opening stamp is below the stage floor that the
  pass recorded, which `record` refuses in a unit whose head has that floor (the stage is spent, and the unit is
  not failed), as every stamp is that is read from the clock while it is behind that floor:
  one read once the clock has reached the floor is not below it, and nothing lowers the floor before. A stamp that an open unit or a staging call kept from the
  stepped clock can be at or above that floor and is not guaranteed to be: `record` checks the age first and then
  compares the stamp itself with the stage floor of the unit's head, where an equal stamp passes, and passing one
  says nothing of the other, for the stage of a retry either ("The stage floor": how long, what shows it, what a
  refusal says and does not say, and that an operator has no remedy until the command to lower it exists). This
  rules out nothing of the entry above. Under a stepped clock
  a pass can take a stage of any age, and the newest header there is for its floor: a block that the server had judged then needs only
  to be published after the token of its slot was forgotten to
  name removed rows or to land in a collected slot; it need not have been held for a staging horizon first.
- *No statement of an adapter's reads the server's list of running statements for the mark of its own sending.*
  The engine's refusal of a snapshot is told from a statement's own error by a mark that the client draws for
  each sending, and the server's list shows a running statement its own text with that mark in it
  (`system.processes`; "The answer stays self-framing"). A statement written to read it there throws the
  engine's message as its own, and its error is then told as the snapshot's refusal, `unit-too-long`, with the
  floor not asked. Nothing in the engine prevents that; a user that is refused the table cannot do it.
- *Every process over a store has one configuration of collection.* An engine is checked against the recorded horizon
  where it reads the floor row (`createTables`, a pass, a moved beginning): one that started before the store's first
  floor is not checked again when a pass of another configuration then records a shorter horizon than its units
  need. The staging horizons of two engines need not agree: one that is longer than a pass's costs its engine a
  stage that is refused, and no row. Every pass over staged tables whose unit commits records the longer of the
  store's staging horizon and its own, and every later pass takes its candidate by what is recorded: that gives
  later passes earlier candidates and lowers no stage floor that is recorded. So a stage whose stamp is below a
  recorded stage floor stays refused in every unit whose head has that floor, whatever horizon is recorded
  afterwards, and a stamp at or above the stage floor of the recording unit's head passes that comparison, whatever
  put the floor there. `control`'s own `not_stale` bound is the one the table was made with.
- *Power loss.* A collection pass was not tested at a power loss: the engine's acceptance run at one ("Power loss")
  runs no pass. And collection adds a way for a power loss to matter: the parts an
  `INSERT` adds are synced (`fsync_after_insert`), the parts a delete rewrites are not (the tables set no
  `min_rows_to_fsync_after_merge`), and the pass sends the delete of the deletes left alone when the server's list
  shows the first delete done, not when its parts are on the device. If a power loss then keeps the second delete's
  part and loses the first's, an old version is back without its delete, and no later pass removes it. A kill of
  the server process loses nothing of this (`CollectionSuite`, `RandomisedSuite`).

**Cost.** What every operation sends, on this engine and on the engine without collection, the floor's check and
the stage floor (the integration branch's before this change), counted on the wire against an owned server by one
source that ran on both (`.local/storage-ports/evidence/engine-combined/statements/`):

| Operation | Before | Now | What was added |
|---|---|---|---|
| a start on an empty database, one staged table | 3 | 5 | the tables' definitions (once for an engine) and the recorded floor (every start) |
| a start on a store that is laid out, by the same engine | 3 | 4 | the recorded floor |
| a writing unit: one put (its first of a writer: a registration more) | 3 | 3 | nothing |
| a reading unit: a key; a range; several reads in one statement | 2 | 2 | the check, in the read's own statement |
| a reading unit: an adapter's statement; a staged read | 2 | 3 | the floor's statement after it |
| a staging call outside a unit that opens two stages, an `INSERT` each | 2 | 3 | the server's clock, once for the call |
| a writing unit that records stages and names them | 3 | 4 | the engine's row, once, at its first `record` of a stage whose age passes |
| a writing unit that opens a stage inside it, inserts, records and names it | 4 | 5 | the same |
| a pass over `control` alone that moves the floor, one delete of each of its three kinds | | 23 | its privileges; its unit, 5; the list, a count, and for each delete a count, the delete, two looks at the list and a count |
| the next pass of that engine, with nothing to do | | 4 | its privileges; its unit, which writes nothing, 3 |
| a pass over a staged table that declares its names, no floor to move, one unnamed stage | | 13 | its privileges; its unit, which writes, 5; the list, two counts, the delete, two looks at the list, a count |
| the next pass over that table, with nothing to remove and no pass's unit a horizon old | | 8 | its privileges; its unit, which writes again for its stage floor, 5; the list, a count |

- *Every start* reads the recorded floor, the last statement of every `createTables` (one row of five arrays, a
  point read of the engine's own key), whether a pass ever ran on the store or not; an engine's first start also
  reads the definitions of its tables.
- *A read of `control`'s rows* gained no statement: the check is a piece of its own. *A staged read and an adapter's
  statement* gained one each, the floor's, wherever it follows: after an answer with rows, one longer than the
  engine takes, or an error that is not the unit's end already ("Every read checks the floor"; "What the check
  costs", with the figures).
- *A staging call outside a unit* reads the server's clock once, where it opens its first stage (again where it
  next opens one, if that reading had no answer), whatever the
  number of its stages (`Staging`; inside a unit the clock is the unit's opening read, and nothing is sent). It
  read the clock for each stage: the five stages of a revision cost Chronicle's ingest five statements, 17 in all
  where the integration branch's list has 11; measured against the two other forms, one reading for a call (13)
  and the stages opened in the ingest's reading unit (12), the three are not told apart in milliseconds on the
  suites' host (the medians of one form differ more between its runs, 167 to 248 ms for one message and 381 to
  540 ms for 5 000, than the forms from each other; a statement that reads the clock was 2 to 3.5 ms), and the
  one reading for a call is what is built: it changes nothing of a service's sources
  (`.local/storage-ports/evidence/engine-combined/ingest-forms/summary.txt`).
- *A unit that records a stage* reads the engine's row at its snapshot, one point read, the first time it records
  a stage whose age passes: the stage floor of its head. In the opening statement it would cost nothing more, but
  that statement reads the
  head by the end of the header's keys, and the floor's row cannot be had of the same reading there; a read at the
  unit's snapshot is of the unit's head by its form.
- *A pass over staged tables* takes a slot where its unit commits: the unit writes the engine's row at every such
  pass, a block of one row and its read-back, and is made again where another writer's commit took its slot ("A
  pass, statement by statement", step 1). What a writing unit beside it is told is in "For whoever schedules a
  pass".
- *A pass over staged tables leaves its own unit for a later pass to collect.* The header of its unit and the
  version of the engine's row are rows of `control` like any other. Once that header is a horizon old, a later
  pass's floor can be at it or above it (the newest header older than the horizon, the passes' own among them), and
  a pass whose floor is above the one its engine last settled runs the `control` leg at it, where the wait before
  the first delete answers `Yes` (`Collector.quiet`): the count of every version at or below the floor, the counts
  by each delete's condition and, where a count finds something, the delete and a rewrite of the parts that hold
  what it names. So on a store without other writes each
  pass over staged tables that comes more than a horizon after the one before moves the floor and has that leg
  to run; the 8 statements of the table are of a pass that comes while no pass's unit is a horizon old. Counted
  on the wire, with units of a second and horizons of two and nothing but the passes writing: 13 statements for
  the first such pass, which finds nothing below its floor yet, and 21 for each one after it
  (`superseded=[engine.floor:1] headers=1` in its line), where a pass that comes at once sends the 8
  (`.local/storage-ports/evidence/engine-combined/followup-1/statements/`). What is removed is right either
  way; the cost is the counts over `control` (below, the two bounds that follow from how a pass is built: 3.3 s
  for 3 000 000 versions on one thread) at every such pass.
- *A commit in doubt* ends in as many statements as it did: the read of the slot that decides is the one with the
  recorded floor where it was the read-back, in the restart exit, in the close after the head moved and after its
  void header. An acknowledged block whose slot is read back empty, a used-up token, sends one statement more
  before the next slot, the slot with the floor, while its caller waits ("What an empty slot behind the head
  says").

What the services' suites pin of this. Chronicle: a start gained the engine's reads in each of its four lists
(`ClickHouseStartTest`: an empty store 17 → 19 and the first start of another engine 16 → 18, the definitions and
the floor; both starts on a store that is laid out 14 → 15 and 16 → 17, the floor alone); an ingest is 13 or 14
statements where it was 11 or 12 (the clock once, and the engine's row in its writing unit); a page of a session's
messages 9 where it was 6, a located message 6 where 4, an admitted description 6 where 5, statuses 5 and 7 where
4 and 5: the floor's statement after each statement of the storage's own (`ClickHouseIngestTest`,
`ClickHouseSessionReadsTest`; `chronicle/README.md` has each operation with its time). The retrieval index: a
query 3 where 2, and the floor's statement after each of its statements over declared tables, a unit that records
a stage one read more (`shared/retrieval-clickhouse/README.md`). Haystack, counted on the wire through its routes:
an item's `put` 12 where 10, `retrieve` of a page of ten hits 34 where 23 (`haystack/server/README.md`). The
account adapter reads by keys and ranges alone: none of its counts changed.

A delete rewrites every part of its table that holds a row to remove, whole, and the disk needs room for
the largest such part a second time. The set of a delete was about 200 bytes for each row version it judges where it
was measured (keys of 43 bytes: 584 MiB for 3 000 000 versions of 1 000 000 keys on one thread). That is a
measurement and no guarantee of the server's memory for a delete, and `versionsPerDelete` (1 000 000 in production)
is the target by which a pass sizes its buckets and no bound on that set. The pass takes as many buckets as the
count of versions at or below the floor needs at that target, `CollectionLimits.buckets` at the most (64 in
production): beyond that many times the target the buckets grow with the store. A bucket is a hash of kind and key,
so every version of a key is in one bucket, and a bucket whose keys have more versions than the target is larger
than the target, however many buckets there are. For a staged table the buckets are of its stages, their number
taken from an approximate count of the old stages, and nothing bounds the stages or the rows of a bucket. A pass
over more versions than the target sends its deletes once for each bucket, and each bucket rewrites the parts again.

Measured through the engine with production's bounds (a temporary suite of slice X1a, kept with its output under
`.local/storage-ports/evidence/engine-collection/`: `probes/CollectionMeasureSuite.scala`, `measurement.txt`; the
nixpkgs server 26.10.4.207; the host's 1-minute load 59 when the run began and 53 to 56 during it; the logs planted, as
the suites', with units that opened twenty minutes ago):

| What | Measured |
|---|---|
| The shape of Chronicle's claim experiment: 50 000 keys of one kind, 48 000 of them deleted in a later unit (2 000 live), 98 002 rows. A claim-shaped read (one statement of an adapter over the kind's state, the first row by a typed column and the key; 40 reading units, each with another parameter), before the pass | 78.5 ms at the median (88.5 at p90) |
| The pass over it: 48 000 superseded versions, 48 000 deletes left alone, 1 header | 908 ms: the floor's unit 80 ms, the counts, deletes and waits 823 ms |
| The same read after the pass (2 003 rows left) | 14.3 ms at the median (16.8 at p90) |
| A pass with nothing to do, of the engine that saw the floor settled: the floor's unit, which writes nothing (the opening read, the floor's row, the newest header older than the horizon) | 16.3 ms at the median of 10 (16.8 at p90), 3 statements; a pass sends one more since, its first, which asks for its privileges (not measured again) |
| The first pass of another engine over the same store, which registers, checks its chain and counts by each delete's condition | 63.3 ms, 10 statements; its second pass 19.4 ms, 3 statements (each one more since, as above) |
| A writer of small units (one put each) beside a pass over 300 000 keys of which 12 000 are live (588 002 rows; the pass 1 708 ms, its floor's unit 78 ms): a unit before the pass | 32.9 ms at the median (48.0 at p90, 100.3 at the most; 82 units) |
| The same writer's units while the pass ran | 35.7 ms at the median (45.5 at p90, 124.9 at the most; 44 units) |
| And after it | 32.3 ms at the median (45.8 at p90, 94.8 at the most; 85 units) |

So the design's figures for the claim (107 to 112 ms before, 16 to 19 ms after) hold for the engine's own pass, at
this host's load. Writers wait behind one thing of a pass, its floor's unit, which is a unit in their queue: a point
read, a read of the headers from the newest back to one older than the horizon, and a block of one row, 80 ms here.
The deletes and their counts hold no queue: a unit beside them took what a unit takes without them.

Two bounds that follow from how a pass is built, neither reached in a measurement. Each count of a pass is one
statement that groups every row version at or below the floor of its bucket's keys, and a bucket narrows what is
grouped, to no fixed size (above), and not what is read: on one thread such a statement took 3.3 s for 3 000 000
versions, so a `control` of some
tens of millions of versions at or below the floor brings a count near the engine's 20 s for a statement, beyond
which the pass fails `store-unavailable` each time it is run; a daily pass keeps the versions at or below a floor to
a day's writes and the live rows. And the floor's unit reads back over every header of the horizon (ten minutes of
commits), inside the writers' queue.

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
parameters (`snapshot_…`) beside the adapter's. Two of those parameters the text may not take,
`{snapshot_expired:…}` and `{snapshot_collected:…}`: they carry the messages of the engine's own checks of the
snapshot ("The answer stays self-framing"), and a statement whose text has a substitution of one, however it is
spelled, is refused before it is sent, as a malformed one is. The names themselves are free: a literal or an
alias of that name, or the spelling of a substitution inside a literal or a comment, takes nothing and is sent.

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
- Is followed by a statement of the engine that reads the recorded floor against the unit's head ("Collection",
  "Every read checks the floor"): a statement of an adapter is two statements on the wire. The floor is read after
  the statement because its text may read staged tables, which the server reads at an instant of its own; `decode`
  gets the rows when the floor's statement was answered, and none where the snapshot is below the floor, which
  fails `unit-too-long`. A staged read (`view.staged`) is followed by the same statement.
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
  are all the unit's own, and that asks no range, sends nothing, and is held to the unit's duration by the engine's
  own clock); of a range the server is asked as many rows as its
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
  and they are held against that limit by the count itself: a call's request has the 39 fields of every such
  statement of the engine (its settings, the two that travel with the floor's check among them, and its query id),
  three of the snapshot and the bound, two for the messages of the engine's checks, and its parameters:
  one for each kind among the keys, one for each key, three for each range, four when it has a bound. The largest
  call, every key of a kind of its own and every range beyond a key, is 812 fields (`ReadLimits.LargestCallFields`:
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
| the fields of a request's line | 1 000 | HTTP 500, code 1000, "Too many form fields" | `http_max_fields`, of its configuration | an adapter's own statement, by its parameters and its tables' kinds and prefixes (eight tables of 128 prefixes are 1 071 fields). Several reads in one statement stay below it by their own bounds (810); every other statement of the engine has a number that no caller changes (49 for a commit: the statement and its id, 4 of every statement, 11 overflow modes, 20 settings sent as written and 12 of the commit's own) |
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
commit id (committed), another (conflict), or nothing. On nothing, while the caller waits, the slot is read once more
with the recorded floor: beside no floor above it the token is used up, and the block goes to the next slot with the
same `prev`; beside a floor above it a pass may have emptied the slot, and the caller is told `outcome-unknown`. Once
the caller was told at its deadline, the empty read-back alone sends the block to the next slot ("What an empty slot
behind the head says"; "The stage floor" for what then keeps it from being published past an emptied slot). A refusal
of its only attempt ends it (`registered`, `follows_head`, `not_stale`, `lease`). An attempt of unknown outcome is
repeated unchanged until the server answers; a repeat refused `registered` is the restart exit (a fresh id, one read
of the slot, no void header), a repeat refused `follows_head` is decided by one read of the slot ("The server's
check of the head", where the engine departs from the design as well), a repeat refused `lease` or `not_stale` is the close (read the slot and, if it is empty and still the slot
after the head, decide it by a void header under the same token and session id: "A void header only in the slot after
the head", where the engine departs from the design).

Readings of the text where it leaves a choice, each the more cautious one:

- A unit that was in doubt stays so when it moves to the next slot after an empty read-back; a refusal there is taken
  as a repeat's (the close, the restart exit, the read of the slot after a refusal by the check of the head) rather
  than ending the unit at once.
- The next slot after an empty read-back (a used-up token while the caller waits; after the caller was told, a slot
  that a pass emptied as well) is taken as a repeat is sent: after the pause between two attempts, with the
  caller told `outcome-unknown` once the unit's deadline has passed, and not at all by a closing engine. Against a
  server whose answers are true the slots end at the first free token, or when a constraint refuses the block. A store
  that acknowledges every block and shows every slot empty keeps the writer taking slots at that pace until the engine
  is closed, as a store that loses every answer keeps it repeating (the design's section 11, e).
- "Any other error" [step 6] is taken literally: an answer that is neither 200 nor one of the four refusals, also a 200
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
  headers that landed since. The scan reads every header that is there once per process: 1 000 000 headers took 101
  statements and 1.0 s here (9 ms per page at the median, 27 ms at the most; the nixpkgs server, a plain HTTP client,
  the host under load), to which the engine's decoding adds. A collected store holds the headers from its floor on
  ("Collection"), and a chain that breaks at or below the recorded floor is checked on from the floor.
- After the only attempt was refused `registered`, the fresh id is registered at the start of the next unit, before
  its opening read ("only together with reading the head" [5.1]).
- In the restart exit the registration is a statement of the commit like the others: while the caller waits it is
  awaited no longer than the unit's deadline, then given up (its id abandoned, the caller told `outcome-unknown`) and
  made again under a fresh id. It used to be awaited for a statement's whole wait: with the registration held, the
  caller of a unit of 2 s was told `outcome-unknown` after 6.1 s when the server answered after 6 s, and after the
  client's wait when it never did (25 s in production; `FaultSuite`, `UnitMachineSuite`).
- The pause between two statements of a commit in doubt does not carry a waiting caller past the unit's deadline:
  where the deadline falls inside it, the pause is cut there, the caller is told, and the rest of the pause follows.
  It used to be slept whole first, so that a statement which failed just before the deadline (a registration of the
  restart exit, an attempt) left the caller untold for one pause more: a quarter of a second in production, a minute
  at the longest pause the engine admits (`UnitMachineSuite`, with a pause of 20 s).
- The void header's commit id is `<the unit's>/void`; it relies on no lease.

### The server's check of the head

Owner decision Q317 ("the server checks the head at every commit"). `control` has a fourth constraint, after
`registered` and before the two bounds against the clock:

    CONSTRAINT follows_head CHECK kind != 'commit' OR
      prev IN (SELECT max(seq) FROM (SELECT seq FROM <database>.control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1))

**What it decides.** A header is taken only while its `prev` is the head: the newest header that `control` holds,
void or not, read by the end of the headers' keys as the opening read of a unit reads it, and 0 where the table
holds no header. A slot whose token was used up holds none, so the block for the next slot, with the same `prev`,
is taken. Header rows alone are judged: a block's other rows repeat their header's `prev` and are not asked
(`HeadCheckSuite`, with blocks sent straight to the server). A collection pass meets the check as a writer does
and nowhere else: its floor's unit is a unit, whose block is judged like any other, and its deletes rewrite
parts, which no constraint judges (`CollectionSuite`, and `RandomisedSuite`'s run with passes).

**Why this form** (26.10.4.207; `.local/storage-ports/evidence/engine-head-check/probes/`, `p01` and `p05`). A
scalar subquery over the table itself is refused where the table is created (code 60); a subquery of `IN` is
admitted. The newest header by the key alone answers no row on a log without one, and refused the first block of
a store; the aggregate over it answers 0 there. `max(seq)` over all headers decides the same and reads every
header. The other form that the options paper found, a `Join` table that a materialized view keeps at the head,
read by `joinGet`, is a second account of the head beside `control`, written after the block's part: after a
view's write that failed, and after a start of the server, it was behind the head, the block that followed the
head was refused, and a block that named the copy was taken.

**Whose reading it is, and of what** (probes `p02`, `p03`, `p06`).

- *When*: when the block reaches its constraints, which is after the last byte of its request and not when the
  statement begins. An `INSERT` held without its last bytes while another block moved the head was refused when
  it was completed.
- *Of what*: the parts of `control` as they are then. A block that the server has judged and not published is
  not among them, so two blocks judged against one head both pass ("The relation").
- *Under which settings*: those of the `INSERT`'s request, whose value holds over a session's.
- *As whom*: the user that inserts. It needs `SELECT` on `control` for the check, as it needs it for the opening
  read; without it the `INSERT` is refused with code 497.
- *In which order*: a block that several constraints refuse is answered by the first of them. A writer that the
  server does not know is told `registered`; a block whose `prev` the head has passed is told `follows_head`
  also where it is too old or its lease has ended; and a block that is told `not_stale` or `lease` was judged
  while its `prev` was the head (`HeadCheckSuite`).
- A block that was sent again is judged before the token of its slot is asked: sent again after it landed, it is
  refused, where it used to be dropped and answered 200.

**What it costs.** The latency of a commit's `INSERT` as the engine sends it (one connection, a unit of a header
and a row; 200 commits each, taking turns commit by commit; the log planted in one merged part, a row beside
each header), without the constraint and with it (probe `p04`, 2026-12-04 05:04 to 05:06 UTC; the 1-minute load 19
to 20, 21 to 40 MiB/s written to the system disk and at most 1.6 % of iowait in the monitor's lines of that
span):

| Headers in `control` | Without the check, ms: p50 (p90, p99) | With it | Rows the `INSERT` read: without / with |
|---|---|---|---|
| 10^3 | 13.4 (21.6, 32.9) | 16.7 (26.2, 37.4) | 2 / 2 274 |
| 10^5 | 13.1 (19.2, 33.2) | 17.7 (26.7, 44.7) | 2 / 8 439 |
| 10^6 | 13.0 (19.9, 32.3) | 16.7 (24.0, 49.7) | 2 / 8 439 |
| 10^6, the headers below a floor deleted as a pass deletes them | 13.7 (20.0, 27.5) | 17.1 (24.3, 39.6) | 2 / 8 886 |

So 3.3 to 4.6 ms a commit at the median at each of these sizes (a second run, 07:48 to 07:50 UTC of that day:
3.6 to 4.0 ms). A refusal by the check was answered in 5.0 to 5.7 ms at the median. In the same run `max(seq)` over all headers cost 3.4, 5.6 and 16.6 ms at 10^3, 10^5 and 10^6
headers (1 007 837 rows read), and the `Join` table 1.8 to 2.2 ms. The read is what is built: it has one account
of the head.

**The settings.** The settings of the `INSERT`'s request reach the check's read, so what travels with every
statement travels with it: the eleven overflow modes at `throw`, under which a limit on a read ends the
statement and does not cut the read short, and the two settings of an aggregate over nothing, by which the head
of a log without a header is 0 (with either set in a session and not in the request, the first block of a store
was refused by the check; `ProfileSuite` commits the first units of a store through sessions that set each
setting of every statement otherwise). The commit was scanned as the engine sends it, by the method of the scans below
(`.local/storage-ports/evidence/engine-head-check/scan/`): the block of a unit and a void header, each with a
`prev` that is the head and with one that is not, on a log without a header and on one with headers, under each
of the 1 725 settings that the statement does not send, at 3 269 values, 23 240 blocks. Under no setting was a
block taken whose `prev` was not the head, and under none was a block whose `prev` was the head refused by the
check, or answered 200 without its header. One setting travels with the commit for the check's sake, which a
scan cannot find, since it matters only while a delete waits: `apply_mutations_on_fly = 0` ("Settings it relies
on"). What a setting can still do to a commit is make the server fail it with an error of its own: "What a
profile or a session of the server can change" has what the scan found of that.

**What the server answers to a block, and what the engine does** (`Writer`'s attempts; `UnitMachineSuite` holds
each row against scripted answers, `FaultSuite` through a proxy before the server).

| The server's answer to a unit's block | What it says | What the engine does |
|---|---|---|
| 200 | the block was judged while its `prev` was the head; it was then published, or dropped under its slot's token | reads the slot back: its own commit id is the unit committed, another's is `conflict-with-writer`; an empty slot is read once more with the recorded floor ("What an empty slot behind the head says") |
| 469, `registered` | the server restarted since the writer registered | the only attempt: `store-unavailable`, and the next unit registers anew; after an attempt in doubt: the restart exit |
| 469, `follows_head` | the head was not the unit's `prev` when the server judged the block; every later attempt is refused the same way | the only attempt: `conflict-with-writer`, and nothing is read; after an attempt in doubt: one read of the slot with the recorded floor, where the unit's own commit id is the unit committed (the attempt in doubt had landed, and itself moved the head), another's and an empty slot are `conflict-with-writer`, and an empty slot below a recorded floor is `outcome-unknown` |
| 469, `not_stale` or `lease` | the block was judged while its `prev` was the head, and is too old or its lease has ended | the only attempt: `unit-too-long`, `lease-ended`; after an attempt in doubt: the close |
| anything else, or no answer: a lost answer; an answer that does not name the statement's query id; any other error, those that the server answers at every attempt among them (403, code 497: the user's `INSERT` revoked; 500, code 241: a memory limit below the block; 500, code 469 under the name of a constraint that is none of the engine's; 404, code 60: `control` renamed away; a profile under which the check's read fails: "Open points") | nothing of the block's outcome | the same block again after a pause; the caller is told `outcome-unknown` at the unit's deadline |

| The server's answer to a void header | What the engine does |
|---|---|
| 200 | reads the slot with the recorded floor: the unit's own commit id is the unit committed; the void header, another header and an empty slot are the unit absent, by what the refusing constraint means; an empty slot below a recorded floor is `outcome-unknown` |
| 469, `registered` | the restart exit |
| 469, `follows_head` | the head moved after the round's read: the slot is read once with the recorded floor, as where that read shows the head moved |
| anything else, or no answer | the round again: the slot, the head and the clock, and a void header while the head is still the unit's `prev` |

*An empty slot that the head has passed*, met after a refusal by the check: no header is in the unit's slot and
no recorded floor is above it. The token of the slot was used up without a block, and another writer, which was
acknowledged under it and read the slot empty, committed beyond it with the same `prev`. Nothing of the
unit is in the log. What can still be published is an attempt that the server judged before that writer's block
was published and has not published yet: it travels under the slot's token, and is dropped for as long as the
server retains that token. That is needed only for the server's own delay between judging a block and
publishing it ("The relation"): every attempt that it judges later is refused by the check.

**What the check closes, and what it leaves.** It is a check where a block is judged, and no fence where it is
published: the token of the block's slot is all that the server asks then.

- *Closed: a block that the server judges after the head has moved.* It is refused, whatever the server's clock
  says and whether or not the server still holds the token of the block's slot. The suites hold a void header
  on its way while another writer passes its slot and exhausts the window of its token, a block that names a
  `prev` the head has passed, with a stamp taken now and the token of its slot gone from the window, and a block
  for a collected slot whose token came free with its emptied part (`FaultSuite`, `HeadCheckSuite`: each landed
  before the server checked the head); and a block that names a stage whose rows a pass took, judged while the
  table is without its bounds against the clock and the token of its slot is forgotten (`CollectionSuite`).
- *Open: a block that the server judged while its `prev` was the head and publishes after the head has moved.*
  It is dropped under its slot's token while the server retains that, and published where the server has
  forgotten it ("The relation"; "Collection", "What remains believed"). What closes it for a slot that a pass
  collects is a later slice's: the pass waits for the commits in flight before it reclaims.

### A void header only in the slot after the head

The close decides an empty slot by a void header, and a void header carries a fresh stamp. As the design's 5.2 has
it, the stamp was read by itself and the void header sent in any round of a close, however long after the head had
left its slot behind. A writer cut off with a commit in doubt, whose slot other writers had passed over a used-up
token (the state a kill leaves: "Open points"), wrote its void header into that slot once the token had left the
window, with a `prev` that the header after it does not name; every writer that checks the chain then fails
`store-fault`. An independent review found this by reading (finding 1 of
`.local/storage-ports/evidence/commit-protocol-review/`); `FaultSuite` reproduced it with a window of three blocks.

**The rule.** Each round of the close reads the head and the server's clock in one statement, the unit's opening
read sent again, and sends the void header, with that stamp, only if that head is the one the unit read: its `prev`.
When the head has moved it sends none and reads the slot once more, since a block may have landed there between the
two reads (a void header that the server refuses by its check of the head is a head that moved after the round's
read, and the slot is read in the same way): the unit's own commit id is the unit committed, anything else is the unit absent, by what the refusing
constraint means (`lease-ended`, `unit-too-long`), an empty slot too, unless a collection pass has recorded a floor
above the slot: then the header may have been removed, and a caller that is still waiting is told `outcome-unknown`
("Collection"). A head below the one the unit read contradicts the log, whose end is never removed: `store-fault`.

So every block the engine sends carries the stamp of the statement that saw its `prev` as the head, and `not_stale`
ends the life of each the table's bound after that reading:

| Block | Sent by | Its stamp | Its slot |
|---|---|---|---|
| a unit's block | the commit, and each repeat while it is in doubt | the unit's opening read, which read the head | the slot after that head; after a 200 and an empty read-back the next one, with the same `prev` and the same stamp: while the caller waits only where the slot is read empty once more beside no floor above it (a used-up token), after the caller was told by the empty read-back alone |
| a void header | the close | the round's own read, which read the head again | the unit's slot, and only while the head is the unit's `prev` |

Nothing else of the engine writes into `control` (a registration goes to `incarnation`, a staged `INSERT` to its
table).

**What the rule achieves, and what the server's check adds.** The rule keeps the engine from sending a void
header into a slot that the head has passed. What it proves is the head at the round's read: no read of a client
is a fence at the moment at which the void header is judged. That moment is the server's. Its check of the head
refuses a void header whose slot the head has passed while the void header was on its way, within the window of
the slot's token and beyond it, and the close then goes on as where its own read shows the head moved
(`FaultSuite`: a void header that waits in the proxy after the read that admitted it, while a second writer
passes its slot and commits one block, and six on a window of three blocks; before the check the second landed
in the passed slot, and a fresh writer failed `store-fault`).

**What the void header is still for.** The close meets a slot that is empty and still the one after the head,
after a repeat that `not_stale` or `lease` refused. The unit cannot be reported absent on that: an earlier
attempt, which the server judged while the stamp was young and the lease alive, may be published yet. The void
header decides the slot. Published, it holds the slot's token and is the head: the server drops under the token
what it judged before, and refuses by its check of the head every attempt of the unit that it judges
afterwards, whatever its clock says then. Dropped, it leaves the slot to show what took the token. So it stays,
with the statements it had.

**The relation** (`ControlTable.covers`), and what the window is needed for now. The engine holds the window to
the entries that it can take during a block's life as that was before the server checked the head, an entry
being every token that takes a place in the window, whether a block was published under it or not:

    window > rate ceiling x (stale bound + publication allowance)        100 000 > 500 x (60 s + 40 s) = 50 000

- *What the window is needed for.* A block that the server judged while its `prev` was the head is published
  later, and where the head has moved meanwhile nothing but the token of its slot keeps it out. That is one of
  two blocks that the server judged against one head, and an attempt that was judged before the head moved and is
  held in the server. So a slot's token has to outlive the server's delay between judging a block and publishing
  it, which is the relation's allowance (`PublicationSeconds`, 40 s: twice the engine's bound on a statement, an
  allowance and no fence). `FaultSuite` holds a block in the server after its judgement, by a bound on the bytes
  a second that its statement may write: beside a window that still holds the slot's token the block is dropped
  and its unit fails `conflict-with-writer`; on a window of three blocks that the other writer exhausts meanwhile
  it is published in the slot that writer took, and a fresh writer fails `store-fault`.
- *What it is no longer needed for.* A block that the server judges after the head has moved, however long after
  the reading whose stamp it carries: the check refuses it, also where the token of its slot has left the
  window. The stale bound stays in the relation, and the limits that follow from it stand: the relation asks
  more of the window than the check leaves to it.
- *The rate* (`BlockRateCeiling`, 500 entries a second) is an allowance that the relation is configured with: the
  engine enforces the window and the bound against it (below), and nothing enforces the rate itself. A block is one
  synced `INSERT` after a reading of the head.
  Observed here on 26.10.4.207, the host under load (`options.md` of the slice's evidence): a chain of this engine's
  writers lands 38 to 54 blocks a second, 117 to 122 where a sync costs nothing; senders that read no head, a token
  each, 237 a second into `control` as it is; the design's most is 250.
- *What the engine enforces*: the two sides it controls. It starts only on a `control` whose window is its own and
  whose bound is its unit duration, or production's 60 s under an engine of shorter units ("The tables it starts
  on"); and it cannot be configured with a unit duration, which is the bound of the table it makes, beyond what the
  window covers (159 s; an hour was admitted before), nor with a bound on a statement beyond the allowance. The
  window of three blocks that the cases above need is outside the relation by its purpose and is no configuration.
- *What the relation does not cover*: a server that holds one `INSERT` between its constraints and its
  part for longer than the allowance while others commit (the gap in which a lease can end before its block is
  visible is the same one); entries faster than the ceiling: from a sender of blocks faster than it, as anything with
  `INSERT` on `control` can be where a sync costs nothing (1 835 blocks a second into a table without the `fsync`
  settings), or from tokens used up without a block, which take places in the window as blocks do.

**On a collected store** the window is not the only way in which the server lets go of a slot's token. When and
for which slots, what was measured of it, and what then keeps a unit's block and a void header out of a collected
slot, is told in one place: "Collection", "The life of a slot's token, and what keeps a collected slot empty". What
this section adds to it is the distinction it began with: the close's read of the head is an observation, of the
head at that read, and no fence at the moment a void header is sent or published. With the stamp read by itself, as
the design's 5.2 has it, a void header sent long after its slot was collected would have landed there.

**Why no attempt of the unit lands after it was reported absent.** Where the head has moved past the unit's
`prev`, by another unit's header in its slot or beyond it or by its own void header, the server refuses every
attempt and every void header of the unit that it judges afterwards. What can still be published there is an
attempt, or a void header of an earlier round, that the server judged before the head moved and has not
published yet: each is dropped under the token of the unit's slot for as long as the server retains it, and
where the head moved over the unit's empty slot that token was used up without a block. Where the head has not
moved, a unit with an attempt in doubt is reported absent in two places. In the restart exit, where the server no longer knows the
unit's session id and refuses every attempt of it by `registered`. And in the close, where the void header was
acknowledged and the slot read empty beside no recorded floor above it: the slot's token is used up without a
block; an attempt that the server judged before meets that token, and one that it judges later is refused as the
repeat was, by `not_stale` or `lease`, or, were the clock set back, meets the same token, which the server
retains until later entries have passed it, the first block among which moves the head. On a collected
store a slot behind the head is also empty where a pass removed its header, the unit's own perhaps: such a slot
is below a recorded floor, and the unit is then not reported absent to a caller that still waits ("Collection",
where a token's life is told). What this rests on, by name:

- **The relation**, for the server's delay between judging a block and publishing it. The engine enforces its
  two sides of the relation and no more.
- **One incarnation.** A block is evaluated by the incarnation of the server that knows its session id, or is
  refused `registered` (5.2).
- **An acknowledged duplicate shows the block.** An `INSERT` answered under a token implies that the block holding
  the token is visible (5.2, I6: read in the server's source and not proven, the design's section 10), so another
  writer's empty read-back means that no block holds the token.
- **Every sender into `control` keeps 5.2.** A header put beyond a slot by anything else leaves that slot's token
  unused, and an attempt that the server judged before lands after the report.

## The server's clock

**The operating rule: the server's clock is slewed and never stepped while the server runs**, a leap second
included (it is smeared). The provider states it for its hosts (`nix/clickhouse/README.md`, "The server's clock").
The engine reads one clock, the server's, and bounds four things by it: a snapshot's deadline, a block's life
(`not_stale`), a lease (`lease`) and a stage's age.

**What the engine does about it** (owner decision Q317: "Both checks: the server checks the head at every commit and
every read checks the floor. The clock is then needed only as a stated operating rule (slewed, never stepped), and
the engine also raises its fault when it sees the server's clock go back").

- *Every read that the store answers checks the floor* ("Collection"): whether a unit below a floor is answered
  does not depend on the clock. What a unit at or above it is answered is the state at its head provided no block
  is published after the server has forgotten the token of the slot it was sent for.
- *The server checks the head at every commit* ("The server's check of the head"): a block that it judges after
  the head has moved is refused, also where a clock set back makes the block's stamp young again.
- *The engine raises its fault when it sees the clock go back* (`ServerClock`). Every reading of the server's clock
  by an engine is watched: the opening read of every unit, reading or writing, which returns the head and the
  clock in one statement; the same read in each round of a close and in a pass that goes on at the recorded floor;
  and the reading for the stages of a staging call outside a unit. A stamp more than a tenth of a second earlier
  than the baseline of its reading is taken for a clock that was stepped back under the engine. The baseline is the
  greatest stamp that the engine had accepted when the reading began: it is sampled once, before the reading's
  statement is executed, and not at the moment the request leaves, so a stamp that another thread accepts between
  the sample and the sending is not in it. The fault is `store-fault`: every later unit fails so, `engine.faulted`
  ends and the service stops. It is the
  engine's fault and not the store's: the units it has open carry stamps of a clock that is no longer the
  server's; an engine opened anew reads the clock as it is and serves. A unit whose block was sent when a round of
  its close reads the earlier stamp is told `outcome-unknown`, as for everything that goes wrong then.
- *What the fault does to a unit that is open: it fences its sending.* The latch is asked where a unit starts,
  and where a writer hands the request of a block to the wire: the first block of a unit, a repeat of one in
  doubt, a block for the next slot and a void header. It is asked there last, when the block is encoded, the wait
  for its answer computed and the request built, so a fault raised while a block is prepared keeps that block
  from the wire. A unit that was open when another reading raised the fault goes on with its `work`, and its
  reads are answered; no block of it passes that look from then on. Where it comes to hand over its first block
  it fails `store-fault`, as every unit after the fault. Where a block of it was sent before, the unit is not
  resolved and this engine resolves it no further: its caller is told `outcome-unknown`, and never that the unit
  is absent (`UnitMachineSuite`: a reader's reading raises the fault inside a writer's `work`, in the pause
  between two attempts of a block in doubt, and between a close's read of the head and its void header; and while
  the request is built of a first block, of a repeat, of a block for the next slot and of a void header, none of
  which reaches the wire). A fault raised after that last look does not call the request back: it is the wire's,
  and its block is the server's to judge, by its check of the head, and by `not_stale` on a clock that has gone
  back by the step.
- *What compares.* A stamp with the baseline of its own reading: the greatest of the stamps of one engine, whichever
  of its threads and connections read them, that were accepted before the reading sampled it. A statement that is
  sent after the sample is read by the server after the statements of those stamps, so on a clock that does not go
  back its stamp is not the earlier one. Stamps of readings that were under way together are not compared, also
  where one was answered between the other's sample and its sending: several connections are answered in any order.
  So no order of answers raises the fault, and the tolerance covers nothing of that kind (`UnitMachineSuite`: an
  answer that arrives after a later stamp); and a stamp is not held against one that was accepted after its own
  reading's sample, however far below that one it is. The fault is the engine's observation of its own readings by
  those samples, and no fence at the server.
- *The tolerance, 100 ms.* A slewed clock never goes back, however fast it is corrected. What sets a clock back is
  a step, and the steps of the time services are all beyond a tenth of a second: ntpd steps where it is off by
  more than 128 ms, systemd-timesyncd by more than 400 ms, chrony where it is told to (`makestep`: more than a
  second in its first three corrections, as distributed), and a leap second that is not smeared is a second.
  Below it is what is no step of an administrator or a time service: a virtual machine that is moved to a host
  whose clock is some milliseconds behind goes on from that clock and is slewed from there (one that was suspended
  resumes behind the time and is set forward, which is no step back). A step within the tolerance lengthens what
  the clock bounds by less than a tenth of the shortest unit an engine may have.
- *What it does not detect.* A step while the engine reads nothing: between two units, or under units that send
  no opening read meanwhile; a step back that the clock has made up for by the engine's next reading shows no
  earlier stamp. A step forward, which no reading tells from time that passed. A step under an engine that has read
  nothing yet. And it reaches nothing outside the engine: a request that an intermediary kept is not taken back.

**What still depends on the clock.** As bounds on resources, and rightly: how long a snapshot may be read (the
deadline), how old a block may be when the server judges it, how old a stage may be when it is recorded, and how
long a lease lasts, each as long or as short as the clock makes it. Not whether a unit below a floor is
answered, and not where a block lands: the server refuses a block that it judges after the head has moved,
whatever its clock says ("The server's check of the head"). What the stage floor keeps of a
clock that stepped forward under a pass is the instant: while the clock is behind it, no stage whose opening stamp
is read from the clock is recorded by a unit whose head has it; a stamp
that an open unit or a staging call kept from the stepped clock can be at or above it and is not guaranteed to be:
`record` checks the age first and then compares the stamp itself with the stage floor of the unit's head, where an
equal stamp passes, and passing one says nothing of the other, for the stage of a retry either ("The stage
floor", with how long, and with what a refusal says and does not say).

## The tables it starts on

`CREATE TABLE IF NOT EXISTS` says nothing of a table that is there, and the protocol rests on what a table is. So an
engine verifies, before it uses them, that `control`, `incarnation` and every staged table declared to it are the
tables its own statements make (`TableCheck`; the independent review's finding 4). Each of these started and wrote
before, and is refused now (`TablesSuite`, the first three reproduced on the engine as it was):

- a `control` with `non_replicated_deduplication_window = 0`: two writers at one head both landed in slot 1, the
  first told it had committed, the second `outcome-unknown`;
- a partitioned `control`: the header and the row of one unit were two parts;
- a staged table without the two `fsync` settings (what the design's 5.1 had before its correction): a row was
  staged and acknowledged in it;
- and by the same comparison: another window, a setting missing or at another value or one the engine does not make,
  another engine or sorting key, a primary or sampling key of its own, a `TTL`, a column more, less, of another type,
  with a default or in another place, a constraint missing, changed, in another place or added (a constraint beside the engine's that refuses a block
  left a commit in doubt for good: "Open points"), an index more, a view of the name; an `incarnation` that is
  persistent or no `Join`; a staged table of other columns, another dimension, without its text index.

**What is compared.** The server's own text of the table's definition, `create_table_query` of `system.tables`, with
the text the server holds of a table that the engine's statement made (the same statement's pieces, written as the
server writes them: `ControlTable.controlHeld`, `incarnationHeld`, `StagedTable.held`). The whole text, so that there
is nothing in a table that the engine did not put there: the text before `SETTINGS` as it is, and the settings by
name and value, each of the engine's statement with its value and no other. What may differ:

- the order of the settings: the server appends a setting that an `ALTER` added, so a table that an administrator
  brought to the engine's settings holds them in another order than the engine's statement, and is the engine's
  (`TablesSuite` alters a `control` and a staged table so);
- the granularity of the index (`index_granularity`), which the server adds to a definition from its own default and
  nothing here relies on;
- the bound of `not_stale` in one case: production's 60 s under an engine of shorter units, which then ends its own
  units before the table would (the suites run such an engine beside production's table). Otherwise the bound is
  the engine's unit duration. No engine starts on a longer bound than it is configured for, or than production's:
  the bound and the window are the two numbers of the relation on which every block rests ("A void header only in
  the slot after the head"), and the window is the engine's own exactly.

**How it is read.** One statement after the tables' own, `SELECT groupArray(name), groupArray(create_table_query)
FROM system.tables WHERE database = currentDatabase() AND name IN (…)`: one row whatever is there. It travels with
`show_create_query_identifier_quoting_rule = always`, `show_create_query_identifier_quoting_style = Backticks` and
`show_table_uuid_in_table_create_query_if_not_nil = 0`, by the rule of "Settings it relies on": each changed the text
when it was set otherwise, and with every identifier quoted the text does not depend on which names the server takes
for keywords. They are what a scan of this statement found: each of the 1 770 settings of `system.settings` that are
not obsolete and do not travel with it, at 2 945 other values, one at a time, less 161 of free text
(`.local/storage-ports/evidence/engine-protocol-hardening/probes/scan_definitions.py`, on 26.10.4.207). Beside the
three, the statement was answered 200 and otherwise under an invalid value of three settings of the server's
experimental reader (`reader_executor_block_size`, `…_plan_look_ahead`, `…_window_size` below 131 072): the
definitions came back empty, which is no table of the engine's (`store-layout`), and under the same values every
read of `control` fails with code 471. 63 statements failed, and one setting kept the server from answering
(`max_local_read_bandwidth` at a byte or two a second). `TablesSuite` starts an engine through sessions that set the
three otherwise. A service's restricted user reads this
of its own tables with the privileges it has: `system.tables` shows a user the tables it may read, and no other
(observed as the provider's user: its own two tables, none of another key's, `SHOW CREATE TABLE` of another key's
refused with code 497; `nix/clickhouse/README.md`). The provisioned lane runs every start so.

**How long its answer may be.** The read is the engine's own, and so is the read of the recorded floor that ends
every `createTables`: neither is an answer of data, and neither is held to the engine's bound for one
(`EngineConfig.maxAnswerBytes`), whichever is larger. Each travels with a bound of its own
(`ClickHouseClient.bounded`), taken from what the engine expects: for the definitions twice the text the engine
holds of the tables it asks for (`TableCheck.allowance`: about 2 KiB for `control` and `incarnation`, whose answer
measured 1 042 bytes), for the floor twice the longest row this layout writes (`Floor.AnswerBytes`, 248 bytes).
The tables of a start go into statements by these bytes, a mebibyte a statement at the most
(`TableCheck.AnswerBudget`), and a table that needs more by itself travels alone; the tables of every service are
far below it, so a start still sends one read. An answer beyond its bound is the server's answer and no failure of
the server: a definition that the engine accepts differs from the text it holds in the order of its settings, the
granularity of the index and the digits of `control`'s bound, and is never twice as long, so the answer holds a
table that is not the engine's, or a floor row that an engine of another layout wrote, and the start is refused
`store-layout`. The wire reads such a body no further than its bound and tells the answer's status and headers:
an error, whose code is in a header, and a 200 that does not name the statement's query id are what they were,
`store-unavailable`.

Both reads used to go through the bound for an answer of data, and the tables by their number, 256 a statement.
Under a bound of 512 bytes, a valid configuration under which an engine served small reads before the tables were
verified, every start then failed `store-unavailable` on a store with nothing wrong in it (the second review of the
combined slice; `TablesSuite` over HTTP: under that bound an engine starts on a store that it laid out, commits and
reads; a store that the statements of the release before laid out, a table that differs in a setting, one with
a column more and one whose definition is several times the engine's are refused `store-layout`, and so is a floor
row of 400 bytes). An allowance and no comparison on the server: the statement and the comparison stay the ones
that were verified (the scan above is of this statement; a statement that normalises and digests the definitions
on the server would hold the comparison of the settings in SQL that the scan did not cover), and a compact answer
would need a bound apart from the data's all the same, since the names and digests of a start's tables are not
within 512 bytes either.

The reads of the protocol have bounds of their own in the same way (`ClickHouseClient.bounded`, the helper of
the two reads above), each by what its answer can be, and are not held to `maxAnswerBytes`:

| Read | Its answer | Its bound |
|---|---|---|
| the opening read of a unit and of a close's round (head and clock); the clock alone; the floor's statement after a staged read or an adapter's statement; the newest header older than the horizon, in a pass's unit | one row of one or two numbers, 61 bytes at the most | 128 bytes (`Statements.OneRowAnswer`) |
| the read-back of a slot, in a commit and in a close's rounds | the commit ids of the slot's headers: one, of 41 bytes at the most (53 bytes of an answer) | 4 096 bytes (`Statements.SlotAnswer`): some ninety ids, so that a slot with several is read and told as the fault |
| a slot read with the recorded floor: the read that decides an empty slot, in a restart exit, in a close after the head moved and after its void header, and after an empty read-back | the slot's commit ids, and of the newest floor row its slot and the layout it names: a few hundred bytes | 1 024 bytes (`Floor.HeldBytes`); a longer one holds a floor row this layout does not write, and decides nothing |
| the engine's own row at a unit's snapshot: a pass's unit, and a unit the first time it records a stage whose age passes | the row as the read of a key answers it, about 130 bytes | 410 bytes (`Floor.RowBytes`): twice the longest row this layout writes; a longer one is `store-layout` |
| a pass's own reads: whether its user may delete; each count; the server's list of unfinished deletes | one row of one to three numbers, a hundred bytes at the most | 128 bytes (`Statements.OneRowAnswer`) |
| a pass's counts by kind of what a delete names | a name and a count for each kind: it grows with the kinds a store holds | 65 536 bytes (`Collecting.KindsAnswer`); beyond it the pass counts the same as one number and goes on |
| a page of the chain | a slot and a `prev` for each header of the page | 128 bytes and 46 for each header (`Statements.pageAnswer`): 460 128 bytes in production |

They used to be held to the bound for data. An engine bounded at 40 bytes, which the suites have, opened a unit
and published its first block, and then read its slot back without end, 53 bytes each time: its caller was told
`outcome-unknown` of a unit that had committed, and no writing unit followed; and a writer that had checked
nothing yet was failed `store-unavailable` at a live head by a page of twelve headers (the second review of slice
X8; `CollectionSuite` has both, twelve units and a fresh writer). And the engine's row was read as a key is: such
an engine recorded its first floor, there being no row to read then, and failed every pass after it
`store-unavailable` where it read that floor back, and every unit of it that recorded a stage (the same review's
third round; `CollectionSuite`: three passes over a staged table and a unit that names a stage, through that
engine). What is held to `maxAnswerBytes` is every read of
data: a key, a range, several reads, a staged read and an adapter's statement. A collection pass's own reads
left it as well ("The protocol's reads are not held to the bound for data", under "Every read checks the floor").
A staged read and an adapter's statement travel with that bound as a bound of their own, so that a longer answer
is told as an answer and the floor is asked all the same: below a floor the unit is `unit-too-long`, at or above
it the read fails `store-unavailable` as it did, and no row of such an answer is read ("Every read checks the
floor"). The bound is on the rows of an answer and not on a refusal: an answer that is no
200, or that names an exception code, is told with its status and its code whatever the length of its text, of
which the wire keeps 4 096 bytes, where a refusal names its constraint (`not_stale`'s text is 285 bytes beside a
database name of four characters, on 26.10.4.207). It used to be held to the bound as rows are: below the length
of an error's text a refused block read as an attempt of unknown outcome and was sent again, and the refusal of a
snapshot, by its deadline or by the floor of collection, read as a lost answer, `store-unavailable` where the unit
is `unit-too-long` (the second review of slice X8; `CollectionSuite` reads below a floor through an engine bounded
at 40 bytes, a key without a row among the reads; `WireSuite` holds the rule). A start's wait is told so as well:
an answer that is no 200, of a status other than 502, 503 and 504 and with a text beyond the wait's own bound of
64 KiB, ends the wait at once by its status, as every such answer does, where it used to be a lost attempt.

**When.** Where a table is first declared to an engine: `createTables`, which a service calls at every start before
its first unit. Afterwards the table is known to that engine: a later `createTables` of tables it has verified
sends their `CREATE TABLE IF NOT EXISTS` and no read of a definition (the last statement of every `createTables`
reads what collection recorded in the store: "Collection"). An engine whose `createTables` was not called verifies
`control` and `incarnation` before its first unit, reading or writing, and creates nothing; a staged table is
verified only where it is declared. No unit of an engine runs on a `control` it has not verified.

For the author of an adapter: the first start of a store on an engine sends one read of the definitions, after the
tables' statements, for the tables it declares to that engine for the first time, and a list of the statements of
such a start that a suite holds gains it (`SELECT groupArray(name) AS names, groupArray(create_table_query) …`). A
later start on the same engine does not. That is why the lists of Haystack's suites did not change: its fixture
declares the store's tables to the engine before the recording begins. Chronicle's fixture declares only the
engine's two tables before it, so the first recorded start of each engine reads the staged tables' definitions. (Every
start of every service also ends with the read of what collection recorded: "Collection", "Cost".) Nothing is held
while a definition is read: a unit never waits for another caller's read (a start's read of staged tables in flight
beside a unit, `TablesSuite`), and two callers that meet a table unverified at once may each read it.

**What it does not cover.** A table altered under a running engine is met by the next start (the provider's user
cannot alter one). The texts are those of 26.10.4.207: a server that writes a definition otherwise refuses every
start, which is the cautious side of not knowing its tables, and is seen by the first case of any suite on that
server. A row policy, a quota and a view over the tables are no part of a definition ("What a profile or a session
of the server can change"). A store whose tables an earlier release made otherwise (a staged table without the
`fsync` settings) is refused until an administrator alters the table to the engine's definition
(`ALTER TABLE … MODIFY SETTING fsync_after_insert = 1, fsync_part_directory = 1`, after which it opens:
`TablesSuite`). A store whose `control` was made before the server checked the head has no `follows_head`: it
is refused `store-layout` at every start, also once an administrator has added the constraint, which then
stands after `lease` and not where the engine's statement has it (`TablesSuite` holds the statements of the
release before as text). No upgrade is built, and the service's own user could alter nothing: such a store is
made again. An operator of a test store has an administrator of the server drop the store's tables (`control`,
`incarnation` and the staged tables) and starts the service, whose start lays the store out; nothing of the old
store is carried over. And a table that is not there is made: after `control` was renamed away, a start creates an
empty one, verifies it and serves an empty log. An engine whose `createTables` is not called makes nothing: on a
database without the tables its units fail `store-unavailable` with the server's code for a table it does not know
(60), as before the tables were verified, since no layout is wrong where none was made and another process's start
may yet make it. The engine tells this from its read of the definitions, which does not find the table, and sends
nothing of the unit: a table that is made in between is verified before anything is written to it (`TablesSuite`).

**Which of the tables are there.** `engine.laidOut` answers which of `control` and `incarnation` are in the database
(`EngineTables`: neither, both, or one and which), by one statement over `system.tables` that makes nothing and writes
nothing (`SELECT countIf(name = 'control') …, countIf(name = 'incarnation') … WHERE database = currentDatabase() AND
name IN ('control', 'incarnation')`): for an adapter whose port says what a store answers that was never laid out,
where a unit fails `store-unavailable` and `createTables` would lay the store out (Manure's observation of its payload
root). It goes by the two names: a table of one of the names that is not the engine's is told as there, and the start
or the first unit refuses it as before. With one of the two missing the answer says which. `createTables` makes
`incarnation` first and the engine removes neither, so `incarnation` alone is what a start leaves that failed between
the two, and nothing was ever stored over it. That is the one state in which the question judges a table: a start
would make `control` beside an `incarnation` before it refused one that is not the engine's, and a caller that was
told of a database without the log would be told `store-layout` after that refused start. So where `incarnation`
stands alone `laidOut` reads its definition, one statement more, compares it as a start does, and fails `store-layout`
where it is not the engine's own; nothing counts as verified by it, and a start sends what it sent. `control` without
`incarnation` is left by no statement of the engine, and the server refuses to drop `incarnation` from under a
`control` whose constraint names it (code 630) unless the statement switches that check off (`check_table_dependencies
= 0`): the table was dropped so, or `control` was restored apart from it, and the log may hold a store, which
`createTables` would complete without a question. What a service answers there is its adapter's to say (Manure refuses
every operation of its root ports and makes nothing) (`TablesSuite`).

**The window in the suites.** The window of `control` is production's, 100 000 blocks, for every engine a service
can open: it is no field of `EngineConfig` and no argument of `ClickHouseEngine.resource`. The cases that need a
slot's token to leave the window make their engines through `ClickHouseEngine.over`, which is private to the
package, with a window of three; such an engine creates and accepts that window only and refuses production's
table, as production's engine refuses its.

## Settings it relies on

| Setting | Where | Why |
|---|---|---|
| `non_replicated_deduplication_window = 100000` | `control` | the slot's token is a put-if-absent only inside the window [2.2]; I2 for every block that can still arrive [5.2] |
| `fsync_after_insert = 1`, `fsync_part_directory = 1` | `control` | a new part is not synced by default [2.1]; "durable when the effect ends" (P10) |
| `enable_block_number_column = 1`, `enable_block_offset_column = 1` | `control` | what lightweight deletes need [5.1, 5.8]; the suites use `_block_number` to check that a unit is one block |
| `CONSTRAINT registered`, `follows_head`, `not_stale` (60 s), `lease` | `control` | the server refuses a stale writer's block itself (I7) [5.1, 5.4], and a header whose `prev` is not the head ("The server's check of the head") |
| `ENGINE = Join … SETTINGS persistent = 0` | `incarnation` | a registration is lost with the server, so an id is known to exactly one incarnation [5.2] |
| `non_replicated_deduplication_window = 10000` | staged tables | drops a staged `INSERT` delivered twice under its token; nothing else depends on it [5.1, 5.7] |
| `fsync_after_insert = 1`, `fsync_part_directory = 1` | staged tables | a durable `control` row must not name staged rows a power loss could take: the design's 5.1 corrected (its "Corrections from the implementation") |
| all of the above, with their values | `control`, `incarnation`, staged tables | verified at every start against the tables' definitions ("The tables it starts on") |
| `show_create_query_identifier_quoting_rule = always`, `show_create_query_identifier_quoting_style = Backticks`, `show_table_uuid_in_table_create_query_if_not_nil = 0` | the read of the tables' definitions | the definition is compared as text: with `when_necessary` a column named as a keyword is quoted and the others are not, with `DoubleQuotes` the quotes are others, and with the third set the table's UUID is in it (observed; found by the scan of that statement) |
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
| `enable_shared_storage_snapshot_in_query = 1` | the reads of `control`'s rows that carry the floor's check (a key, a range, several reads, a page of the chain, a pass's own read, the engine's row at a unit's snapshot) and the floor's statement after a staged read and an adapter's statement | the statement reads its rows and the recorded floor from one set of parts: what the check in the same statement rests on ("Every read checks the floor"). It is the server's default |
| `apply_mutations_on_fly = 0` | every statement that reads a table of the engine's: those above, the opening read of a unit and of a close's round, the read-back of a slot and the slot with the floor, an adapter's statement, a staged read, the recorded floor as the store holds it now, a pass's counts over `control` and over a staged table, and the commit, whose block the server judges by a read of `control` ("The server's check of the head") | a row is gone for a read only when a delete has replaced its part. With it on in a session the server applied a delete with a plain condition to what a statement read before the part was replaced, and failed every read of the table with code 36 while a delete with a subquery waited (observed; probe `p02` of slice X8). The checked reads sent it from the first; the others took the profile's value, and a unit failed `store-unavailable` at a retained head while a pass's delete waited: at its opening read, at an adapter's statement, at a staged read beside a delete of its staged table, at its block's read-back, and a start at its read of the recorded floor; and since the server checks the head, its block was answered code 36 there, which left the unit in doubt (`ProfileSuite`, each beside deletes that the server holds back, of `control` and of a staged table). Not sent by the read of the clock alone, which reads no table, nor by a pass's look at the server's list of unfinished deletes |
| `input_format_json_max_object_size = 536870912` (the bound of a row and its room) | the commit; a range read and an adapter's statement beside which a unit's own rows travel | the server refuses a JSON object beyond it, and a block so refused is in doubt for good: the engine bounds a row below it and no profile lowers it under that bound ("What one request may hold") |
| `insert_deduplication_token = <stage>/<n>`, `insert_deduplicate = 1`, `deduplicate_insert = enable` | a staged `INSERT` | a token of its own [5.2 step 2, 5.7]; a staged `INSERT` delivered twice landed twice with `deduplicate_insert = disable` in a session [E21] |
| `default_format = JSONEachRow` | a pass's first statement (`CHECK GRANT`) | the statement takes no `FORMAT` clause; its one row is read as every answer of the engine is. Never sent with `readonly`: under it the server answers 0 for every `ALTER` (observed) |
| `mutations_sync = 0`, `mutations_execute_subqueries_on_initiator = 0`, `mutations_execute_nondeterministic_on_initiator = 0` | a delete of a collection pass | the delete is sent and waited for by the server's list: the wait of `mutations_sync` ends at the statement's `max_execution_time` while the delete goes on (observed: HTTP 408, code 159, and the delete done 2 s later); nothing of its condition is evaluated where it is sent |
| `SETTINGS` inside each subquery of a delete: the eleven overflow modes at `throw`, `additional_table_filters = {}`, `additional_result_filter = ''`, `aggregate_functions_null_for_empty = 0`, `empty_result_for_aggregation_by_empty_set = 0` | a delete of a collection pass | the server evaluates a delete's condition under its default profile, where no setting of the request reaches; the clause is kept with the delete and applied to its subquery ("Collection") |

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
  1). Collection does not change this: a delete of a pass rewrites a part under a new name (`all_3_3_0` became
  `all_3_3_0_4`) and changes none in place, so what was remembered of the old part is asked of no part again.
  `CollectionSuite` repeats reads with one condition beside a pass.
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
changes.

The reads whose statement the floor's check changed are scanned the same way (slice X8;
`.local/storage-ports/evidence/engine-floor-check/scan/x8_reads_scan.*`): a key that is there and one that is not, a
range with rows and without, with a unit's own rows beside it, several reads that find rows and that find nothing,
the floor's statement by itself, a page of the chain and a pass's own read, ten statements as the engine built
them, each over a log whose floor is at or below the snapshot's head, where it is answered, and over one whose floor
is beyond it, where it is refused. Each of the 1 725 settings that they do not send, at 3 269 values, 58 512
statements. Under no setting was a snapshot below the floor answered. At or above the floor nothing is new: the
integers in quotes and `compatibility`, which moves them; the six settings under which the rows of several reads
come in another order; and `filter = 0`, under which no read of the engine has a row and the floor's statement,
which is one row, has none (`store-unavailable`). 73 settings made the server fail a statement that it answers
without them. What the scan cannot find it does not move: a setting that matters only while a pass is at work.
Two were examined for that: the shared snapshot, which travels with the check, and `apply_mutations_on_fly`, which
is off by default and travels with every read of the engine's tables (`ProfileSuite` sets both otherwise in a
session, beside deletes that the server holds back: the checked reads, and every other read of the engine). The
engine's other reads did not send the second at first: under a profile that turns it on they failed with code 36
while a delete with a subquery waited, at a head that nothing was wrong with (the second review of slice X8). No
read of the engine's is left that takes the profile's value of it. What no setting replaces
holds for the floor's row as for every row: a row policy or a profile's `filter` that hides it from the engine's
user hides the floor from every check.

The commit is scanned the same way since the server checks the head, with a block that the server takes and one
that it refuses ("The server's check of the head", "The settings";
`.local/storage-ports/evidence/engine-head-check/scan/` has the scan's table). No setting changed what the check
decides. A block is now judged by a read of `control`, so the settings that limit a read, a subquery or a set
reach the commit, and some make the server fail, with an error of its own, a block that a table without the
check takes. At the values of the scan, under six of them the unit's opening read is still answered, and the
unit's block is then refused at every attempt, which the protocol takes for an attempt of unknown outcome
("Open points"): `max_bytes_in_set`, `max_subquery_depth`, `max_temporary_non_const_columns`,
`query_plan_max_optimizations_to_apply`, `max_bytes_ratio_before_external_group_by` and
`max_bytes_ratio_before_external_set`. Under the others the unit's opening read fails first, and no block is
sent.

`apply_deleted_mask` is not sent, now that rows are removed: a collection pass removes rows by `ALTER TABLE … DELETE`
alone, which rewrites parts and masks no row. Observed on 26.10.4.207 (slice X1a's experiment D): the rows a read
counts with `apply_deleted_mask = 0`, and those with `_row_exists = 0`, were what they are with the mask on before
such a delete, in each of 40 reads while one ran and afterwards, also in a part merged from several; a lightweight
`DELETE` left 6 rows masked that a read with the mask off counted. The engine sends no lightweight `DELETE`, so the
setting shapes none of its answers. `ProfileSuite` runs a pass and the engine's reads in a session with
`apply_deleted_mask = 0` and with `mutations_sync`, the two settings of where a delete's condition is evaluated,
`lightweight_delete_mode` and `validate_mutation_query` at other values: the pass removes what it removes without
them and every read is the same before and after. Rows that somebody masks by a lightweight `DELETE` of their own
are outside what the engine says anything about.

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
  the opening read (head and stamp), which each round of the close sends again, is one row by its form, and exactly
  one row is required; the read-back and the slot reads of the close and of the restart exit select `groupArray(commit_id)`, one
  row whatever the slot holds, so an empty slot is a row with no id; a page of the chain is one row of two arrays, so
  "no header" is a row with empty arrays; the registration, the commit and a staged `INSERT` read nothing and are
  acknowledged by a 200 with an empty body; several reads in one statement are one row of arrays, so "no such key" is
  a row that does not hold it. Zero rows, or more than one, on a framed read is `Answer.Unreadable`: the
  statement is asked again (a slot, the head and the stamp of the close) or the unit fails `store-unavailable` before
  its block is sent (the opening read, the chain). Before this a 200 with `Content-Length: 0` on the read-back of a block that had landed made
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
  of the server can change"). And one assumption of the commit protocol that nothing enforces: a slot's token
  outlives the server's delay between judging a block and publishing it ("A void header only in the slot after
  the head", "The relation").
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
`nix/clickhouse/README.md` says which privileges that user holds and what the server sets). A collection pass as that
user is refused there before it writes anything ("Who can run a pass").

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
  at the end. Its default user manages access (`CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1`): a case of
  `CollectionSuite` makes a user of its own, as the native server's administrator can by itself. Only a container that carries the run's label is ever stopped or removed.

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
`EngineSuite`, `HoldingSuite`, `FaultSuite`, `StagedSuite`, `SnapshotQuerySuite`, `ProfileSuite`, `RequestLimitsSuite`, `TablesSuite`,
`CollectionSuite`, `HeadCheckSuite` and `RandomisedSuite` need the owned server, in a database of their own per case, and fail without the fixture's
environment. Before the suites the runner
runs `nix/tests/with-owned-clickhouse-test.py`, the test of the fixture's own interlock (the native server's process
group is signalled only while its leader is unreaped).

`FaultSuite` forces each fault through a proxy between the engine and the server (an answer dropped after the statement
ran, a request lost, a request held inside the server without its last bytes, a request paused until the test releases
it, the server's answer with another body, an answer replaced by a 200 that is not the server's, a 200 of the proxy's
own for a statement it did not pass on) and through the control command. Two of its cases are of a void header and a
slot that other writers passed, on a `control` whose window is three blocks: a writer in doubt at a slot whose token
is used up, cut off while a second writer passes the slot and commits until that token has left the window, sends no
void header when it is let through, and neither does a close whose first void header was lost and whose slot was
passed between two of its rounds; nothing lands in the slot, and the writer itself and a fresh one commit afterwards
(with the head not read, both ended `store-fault` over a void header in the passed slot). The cases of the server's
check of the head are below. `UnitMachineSuite` holds the
statements of the close: the head read with every stamp, no void header after a head that moved, the slot read once
more. `ProfileSuite` sets, in a session of the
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

Collection: `CollectionSuite` is the Chronicle design's experiments 03 to 03d as cases. Where a case needs a floor at
once its log is planted (`Planted`): the test makes the `control` of an engine with production's units, whose
`not_stale` bound is 60 s and which every engine verifies where it starts, and sends units as an engine sends them
whose headers say they opened twenty minutes ago, each while the table is without `not_stale` (the constraint is
lifted and put back around a planted block, and the table's definition is the engine's own again, byte for byte);
the engines then have production's bounds. Where time has to pass (a stage that grows too old to be recorded) the engines have horizons of seconds
(`Engines.collecting`), and a case holds production's values. Its cases: the rule against a model, with one delete
for all keys and with buckets; each delete of a pass applied to one slot's rows at a time; readers and a writer
beside a pass over a large part and a small one; a pass ended at each delete and at a look at the list, by a kill of
the server and by a lost statement, and so at a staged table's delete; the server killed while its list shows a
delete unfinished over the large part; the server killed at the floor's unit; two passes at once; a slot's token after
a pass; a writer that idled past a floor another engine recorded; a void header below the floor; a failed delete of
an earlier pass and one of the pass's own (their engines wait three seconds for a table's deletes, so that a pass
which did not end the delete fails the case within its bound); the staged rows by every way a row names a stage; a stage recorded
beside a pass and one refused for its age; a pass as a user without what its deletes need, refused before it writes
anything, with each missing privilege named; a floor row of another layout; a recorded horizon a unit may outlast; a
pass whose horizon does not cover the stale bound of its table twice, refused, and a block for a collected slot
refused by the check of the head and, without it, by its stamp; a break above the floor; the stage floor a pass chooses; a stage that a pass took and a writer
of a longer staging horizon is then refused; a block that names a stage and arrives after the pass; a slot read
empty and read again with the floor, on the server. `UnitMachineSuite` also holds the close of a unit whose slot a pass has collected (no void header is sent, and
the caller is told `outcome-unknown` on the recorded floor), and every ending that reports a unit absent on a slot
read empty, beside a floor above the slot, at it and beside none. `UnitMachineSuite` holds the writer's statements where its chain breaks at, above and
without the floor, and a stage's id and age against a clock the test moves. `ProfileSuite` runs a pass in a session
whose settings a delete could depend on. `RandomisedSuite` has a third kill case of its own: the two writers and the
reader of the first, an engine that runs pass after pass over a store whose horizon is four seconds, and five kills;
its audit is the protocol's from the recorded floor on, and holds besides that after a last pass no key has two
versions or a delete at or below the floor.

The floor's check of every read and the clock's fault (owner decision Q317): `CollectionSuite` has the three
schedules in which a unit holds a head below a floor while its deadline has not passed, each of which was answered
that a row that lives is absent on the engine before. The second review's is of units of 1 s and a horizon of 2 s,
and the case holds it in real time in units of twice the size, units of 2 s and a horizon of 4 s (a reader's
second is too little for a loaded host): what stands in for the slow publication is a block sent with the stamp
of 3.95 s ago while the table
is without `not_stale` (`Planted.published`), so that the store holds what the schedule leaves, a header whose clock is
that much older than its first appearance; the case holds its own schedule (the floor moved above the reader, and
the read was sent before the reader's deadline by the server's clock read after it). And the two of a stepped
clock, which the owned server's clock cannot be made to do: a unit opens by the true clock with production's
minute to live, and the unit above its head is planted with a header that says it opened twenty minutes ago, as
after a clock set back by twenty minutes under the open unit, and as after a clock that showed twenty minutes more
while the pass ran; the floor's row, the rows the deletes removed and the deadline against the clock are the same
in all three. Every read a view offers is refused there, in a unit that reads and in one that writes, staged rows
and an adapter's statement over them included. The same suite holds a pass in a proxy before each of its deletes
(above). `RandomisedSuite`'s run with passes counts the reading units that were refused before their deadline and
holds that each had its head below the recorded floor: a unit at or above the floor is never refused.
`UnitMachineSuite` holds the text of the check in each read, the floor's statement after a staged read and an
adapter's statement, the refusal by each read with no fault raised and no row given to `decode`, and the clock's
fault against a scripted server: a stamp 101 ms earlier and not one 100 ms earlier, a later one, the same one; the
latest stamp and not the last; a reader's, a stage's and a close's reading; and an answer that arrives after a
later stamp; a fault raised by another reading while a writer's unit is open, which fences that unit's sending
(before its first block, between two attempts of a block in doubt, before a void header; and raised while the
request of a first block, of a repeat, of a block for the next slot and of a void header is built, which then does
not reach the wire); and the two schedules that its cases of the close had before the clock was watched, a unit
that opens seven seconds earlier than the close's own read, as cases of the fault. `CollectionSuite` also holds a
unit that reads only what it wrote itself below a floor (answered its own put and delete, `conflict-with-writer`
at its commit, nothing of it in the log). `ProfileSuite` sets the two settings of the check otherwise in a
session, and has every read of the engine beside deletes that the server holds back, of `control` and of a staged
table: the opening read of a unit, an adapter's statement, a staged read, a block's read-back, a recorded stage
and a start.

The server's check of the head (owner decision Q317's other half), by suite. `HeadCheckSuite` sends blocks
straight to the server, on the table an engine makes: what is taken and what is refused, on an empty log, after
a unit and a void header and after a slot without a header; that header rows alone are judged; the order in
which the constraints answer; and slice X1a-E's experiment as a case, a block for a collected slot sent once the
server has dropped the slot's emptied part and its token with it (the case waits for that, half a minute of the
server's own time). `FaultSuite`: a void header on its way while another writer passes its slot, within the
window of the slot's token and beyond it; a block whose `prev` the head has passed, with a stamp taken now,
after the token of its slot left a window of three blocks; a block sent again after another writer took its
slot, where the first attempt never arrived and where its answer was lost; and two cases that hold the server
between a block's judgement and its publication, of two blocks judged against one head, with the token of
their slot retained and with a window of three that the other writer exhausts meanwhile. `CollectionSuite`: a
block that names a stage and is judged only after a pass took the stage's rows, the token of its slot
forgotten and the table without its two bounds against the clock. `UnitMachineSuite`: each answer of the
server to a block and to a void header, and a unit's duration with a part below a millisecond. `TablesSuite`: a
store laid out before the check.

The two branches as one tree (slice X9), by suite. `CollectionSuite`: an engine bounded at 40 bytes through three
passes over a staged table and a unit that names a stage; an adapter's statement that the server fails below a
floor, refused `unit-too-long`, and at the pass's own head and wrong by itself, the store's failure with the
server's code; the versions of the engine's row under three passes, none with a lower floor than an earlier one;
a stage recorded in time whose block lands after a pass, its row read under the table's own constraints; the
stage floor in a pass's report and line; the second review's schedule with a steady clock in units of two
seconds. `UnitMachineSuite`: the floor's statement after a staged read and an adapter's statement that the server
answered with an error, by each answer of the floor's statement; code 395 and a bounded statement's 159 under
the statement's query id, another's and none, for a read of a key, an adapter's statement, the floor's statement
and a page of the chain; the three endings in which an empty slot is the unit's absence, with a floor that passes
the slot right after the deciding read; a floor row of another layout met where a unit records a stage, with a
`work` that catches what `record` threw; the two refusals of a stage, by the staging horizon and by the stage
floor behind and ahead of the clock. `ClientSuite`: the two codes by the query id. `StagedSuite`: one reading of
the server's clock for a staging call.

And what the reviews of that tree required. `CollectionSuite`: a pass of longer horizons after a stopped pass of
shorter ones, which commits its unit though neither of its floors is above the recorded one; an engine bounded at
40 bytes that removes garbage of two kinds, one with a name of a hundred bytes, by each of a pass's deletes; an
adapter's own `throwIf` at a live head, below a floor and past the unit's deadline, through an engine of
production's bound and through one bounded at 40 bytes. `UnitMachineSuite`: a thread held up across the caller's
deadline right after the reading of the clock that a statement's wait is taken from; an adapter's own `throwIf`,
scripted. `ClientSuite`: the engine's refusal by its text. `WireSuite`: a refusal's text to a request with a bound
of its own.

And what the reviews of that tree's second candidate required. `CollectionSuite`: an adapter's statement that
throws with the words of the engine's check for its message, at its head and within it, at a live head and below
a floor, with the floor's statement on the wire after it, through an engine of production's bound and through one
bounded at 40 bytes; an adapter's statement that holds the name of the parameter of a check's message, refused
before it is sent; a delete whose first count is beyond the allowance for the kinds' names, ended before it has
finished, whose second count fits. `UnitMachineSuite`: the same messages scripted, with the mark of another
sending, this sending's mark under the word of a check the statement does not carry, and a longer message that
begins with this sending's. `ClientSuite`: the rule on the server's texts, and what the client sends of a mark.

And what the reviews of X9-2's first candidate required. `CollectionSuite`: an adapter's statement that holds the
name of a check's parameter in a literal or as an alias, or spells a substitution of it in a literal, a quoted
identifier, a comment or a heredoc, is sent, and the literal thrown as a message comes back as the statement's
own 395 after the floor was asked; nineteen spellings of a substitution of it are refused before anything is
sent. `SnapshotQuerySuite`: the reading of a text for a substitution against the statements of the probes.
`ClientServerSuite`: the server's frame after a message, with a space, a colon and other marks after it, and the
two continuations that read as the message itself.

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

- A schedule for collection passes, an operator's command and a log line: the engine has `collect` and its report,
  and runs nothing by itself (slice X1b of the Chronicle design's X1, Haystack first). A pass over stores of tens of
  GiB was not run.
- A fence where a block is published. The server checks the head where it judges a block ("The server's check
  of the head"), and holds what it publishes later against the token of the block's slot alone. A pass that
  waits for the commits in flight before it reclaims is a later slice's. Until then a block that the server
  holds from its constraints until the token of its slot is forgotten is published all the same, in a collected
  slot or beside the header that took its slot ("Collection", "What remains believed").
- A command that lowers the stage floor. No pass lowers it and nothing else writes it: where the recorded stage
  floor is ahead of the server's clock, `record` refuses, in every unit whose head has that floor, every stage
  whose opening stamp is below it (by that floor where the stage's age passes, and by its age otherwise), every
  stage opened by the clock while it is behind that floor among them ("The stage floor").
  The command, with every writer stopped, is a later slice.
- Lease renewals outside the log [5.6], validation of read sets instead of refusal [5.4], several units in one block
  (X3 of the Chronicle design's section 7).
- A numeric column of a staged table (a part of X2 of the Chronicle design's section 7, its 2.3): it adds a case to
  `StagedValue`, which the retrieval adapter matches exhaustively in two places, so it belongs to a slice that may
  touch that adapter. Until then a number is staged as its digits in a text column and read through `toUInt64` in the
  adapter's statement. A tokenizer of the adapter's choice for a text column's index is not built either (the owner's
  decision on the literal search is pending).
- Canned reads other than a key, a key range, several of both in one statement, and one stage. Everything else (a
  filter, an order, an aggregate or a join over the typed columns, a lexical or semantic query over staged rows) is
  an adapter's own statement through `select`; the engine writes none of them.
- Layout changes beyond the one collection made ("Collection", the layout version) [P5], a store epoch [P6], a
  replicated cluster [5.10], ClickHouse Cloud.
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
  after a failed unit, and after a dropped scope, the rows are staged again under a new stage. So are the rows of a
  stage that `record` refused for its age (`StageTooOld`). The unit is one of the engine that opened the stage: two
  engines are two stores, also over one database.
- A staged table declares which rows name its stages (`StagedTable.named`), or is never collected. A stage id is
  written by the unit that recorded the stage or copied from a row of the copying unit's snapshot, never from memory.
- A kind is not `engine.floor`: it is the engine's own.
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
  every answer to a block that is neither a 200 nor one of its four constraints for an attempt of unknown outcome
  (5.2 step 6, "any other error") and sends the block again; the caller is told `outcome-unknown` at the unit's
  deadline, and nothing bounds the resending but the engine's close: `not_stale` ends it only if the block reaches
  the table's constraints, and no writing unit runs meanwhile. A row beyond the server's limit for a JSON object was
  one cause (HTTP 400, code 117; 204 blocks until the engine closed) and is refused before it is sent now. Others,
  each produced on the owned server with a unit of 2 s
  (`.local/storage-ports/evidence/engine-request-limits/x2c/probes/definite_refusal_probe.txt`): the user's `INSERT`
  on `control` revoked after the unit opened (403, code 497); a memory limit of the user's settings below the block
  (500, code 241); a constraint on `control` that is none of the protocol's own (500, code 469, another name);
  `control` renamed away (404, code 60). In each the caller got `outcome-unknown` after 2 s, the next writing unit
  did not run, and the writer sent the block again until the engine closed. Also, not produced here: a profile's
  `max_query_size` below the commit's 38 bytes, a quota. The server's check of the head widened what belongs
  here: a block is judged by a read of `control`, and a profile under which that read fails while the unit's
  opening read is answered leaves every commit so ("What a profile or a session of the server can change";
  produced with one such setting at the scan's value: code 162 at every attempt, `outcome-unknown` at the
  unit's deadline, the next writing unit not run, nothing written). Which answers to a commit are definite is a decision about
  the protocol and not built.
- The wall clock (the independent review's finding 2; no clock was stepped: the owned server's clock cannot be
  without root, and its binary reads the clock by a function of its own that no preloaded library replaces).
  `not_stale` and `lease` are bounds against the server's wall clock and nothing else: a clock stepped back
  lengthens the life of a block and of a lease by the step. It no longer lets a block land in a slot that the
  head has passed. The owner decided (Q317): the server checks the head at every commit ("The server's check of
  the head": the suites hold the finding's shape without a stepped clock, a block whose `prev` the head has
  passed, with a stamp that the bound admits and the token of its slot forgotten), every read checks the floor,
  and the engine raises its fault when it sees the clock go back ("The server's clock", with what it does not
  see). The options paper is `.local/storage-ports/evidence/engine-protocol-hardening/options.md`.
- A fence at the publication is not built: the server's check of the head decides when the server judges a
  block, and the token of the block's slot decides whether what it judged lands ("What remains believed").
- How long an engine keeps resolving a commit in doubt has no bound but its close (the paragraph above). A bound
  after which the engine faults, and what it depends on, is prepared for the owner in the same file.
- A unit's own rows that travel beside a read are bounded at the server's gibibyte in their JSON form, by a refusal
  of the read. Whether a unit should rather be refused its writes there was not decided: the unit can still commit.

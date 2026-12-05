# Unit V1: the models' measurements, their stored history and the answer `/api/models/v1`: design (part A)

Design note of 2026-12-05 for the coordinator's rulings. Nothing is built. Written from the code of the worktree at
`d30bbd257`, the design's sections 2.6 and 6, and the data of the mockups (`build.py`), read for the facts the view
needs. Marks: **[C]** read in that code by the author, with file and line; **[M]** measured for this note on a
scratch PostgreSQL (section 9); **[I]** inferred. Everything else is a proposal. Section 8 lists every choice this
note does not make; section 10 what was not established. `ModelHttp.scala` and its neighbours are under
`shared/model-http/src/main/scala/ponygirls/retrieval/`, Chronicle's files under
`chronicle/server/src/main/scala/chronicle/`.

## 1. What is measured

### 1.1 Calls

A call is one request that a client was asked to make of a model. It ends once, completed, cancelled or failed, and
is counted in the minute in which it ended. Role and purpose are one of four pairs: `embedding/documents`,
`embedding/queries` (all services), `annotation/annotation`, `annotation/mcp-test` (Chronicle: its four
`ModelWorkload`s, `ModelTelemetry.scala:10-15` **[C]**; `McpTest` calls the annotation model,
`ChroniclePlugin.scala:56-57`).

| Stored name | Kind | Pairs | What |
|---|---|---|---|
| `<role>/<purpose>/completed` | counter | all | calls that ended with an accepted answer |
| `…/cancelled` | counter | all | calls their caller cancelled |
| `…/failed/<name>` | counter | all | failed calls, by one of the eleven names of 1.2 |
| `…/texts`, `…/bytes` | counter | embedding | inputs of completed calls, and their bytes as UTF-8 with the prefix |
| `…/input_tokens`, `…/usage_calls` | counter | all | tokens the provider reported for completed calls; the calls that reported |
| `…/output_tokens` | counter | annotation | completion tokens, reported likewise |
| `…/in_flight_max` | gauge of a process | all | the most calls that held a running slot at one moment of the minute |
| `…/wait` | histogram | all | from admission to the running slot, of every call that got one |
| `…/request` | histogram | all | from the running slot to the end, of completed calls |
| `index/sources`, `index/embedded`, `index/pending`, `index/failed` | gauge of the store | – | 1.4 |
| `recorder/minute` | presence | – | written by every recording process for every minute; value: the seconds its readings cover |

- 20 names for each embedding pair, 19 for each annotation pair, 4 of the index, 1 of the recorder: 83 names,
  enumerated in code (`Series.all`). Another name is never written (`invalid`) and never read (section 4).
- A failed call is in no size and in no `request` time: its time is its deadline's or its failure's, not the
  model's. A call refused before it got a slot (1.2) is a failed call with its code; it has no time.
- A series is written for a minute only when it holds something. `recorder/minute` is written always, so "no calls"
  (the row, and no call rows) and "nothing recorded" (no row: a gap) differ.
- No owner: Chronicle's `ModelCallContext.ownerId` (`ModelTelemetry.scala:16`) is not given to the recorder. No key,
  row, log line or answer of this unit holds an owner, a text, an address or a credential.

### 1.2 Failure names

The ten codes the shared client and its transport raise **[C]**, each under its own name: `model-timeout`
(`ModelHttp.scala:96,177`), `model-transport` (`:99`), `model-http` (`:90`), `model-json` (`:93-94`),
`model-response-bound` (`:92`), `model-output` (`:110-119`), `model-busy` (`:168`), `model-identity`
(`HttpEmbeddingService.scala:143,149`), `invalid` (`ModelHttp.scala:164-167`), `config` (`:45-47,84,87`). Every other
code (what a caller's `admit` raises: the worker's `stale-claim`, `IndexingWorker.scala:87`) and every failure that is
no `RetrievalError` is `other`. The recorder maps by an immutable table; a code is never stored as it came.
`model-http` is one name: the transport tells the status only inside a text (`:90`), so no split by status class.

### 1.3 Histograms

Durations are whole microseconds. 60 bounds, `round(1000 · 10^(k/10))` µs for k = 0 … 59, written in code as a
literal list (1000, 1259, 1585, 1995, 2512, 3162, 3981, 5012, 6310, 7943, then ten times each): 1 ms to 794 s.
A histogram is 61 counts (at or below each bound; the last: beyond the largest), the number of observations and their
sum. Why: counts under fixed bounds add over minutes, purposes and processes, which percentiles do not; between
1 ms and 13 minutes a bucket spans a factor of 1.26, so a percentile is read to within that factor, at 5 ms as at
5 minutes. A percentile is the nearest rank in the added counts, placed linearly inside its bucket; beyond the
largest bound it is answered as that bound. Other bounds would be other names, never a second reading of stored
rows. Stored counts drop trailing zeros (a histogram whose slowest call took 3 s is 36 counts).

### 1.4 The index's state, each minute

Four numbers of one statement, of whole sources (Haystack's records, Manure's artifacts, Blabber's messages,
Chronicle's sessions). `sources`: those the index is to hold under the profile of the manifest in use. `embedded`:
those whose head is published under it. `failed` and `pending` divide the rest by the job's last attempt.

- **Shared index, PostgreSQL** (Haystack, Manure, Blabber). No job is ever failed for good **[C]**
  (`PostgresRetrieval.scala:540-543`, `RetrievalUnit.scala:242`): `failed` is "returned by a failed attempt and
  waiting for its retry".
  ```sql
  SELECT count(*), count(*) FILTER (WHERE g.id IS NOT NULL),
    count(*) FILTER (WHERE g.id IS NULL AND j.state='Queued' AND j.attempts>0),
    count(*) FILTER (WHERE g.id IS NULL AND NOT coalesce(j.state='Queued' AND j.attempts>0,false))
  FROM pony_retrieval_sources s LEFT JOIN pony_retrieval_generations g
    ON g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=?
  LEFT JOIN pony_retrieval_jobs j ON j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch
  WHERE s.namespace=? AND s.eligible AND s.target_profile=?
  ```
  It is the join of the `pending` count that every semantic query already runs (`:392-393`), without a scope.
  110 ms for 100,000 sources **[M]**: affordable each minute (Haystack held 278 records in its semantic window,
  design 2.4).
- **Shared index, ClickHouse.** One `select` at a unit's snapshot over the namespace's rows of `retrieval.source`,
  left-joined to `retrieval.publication` (`s2` = the profile) and `retrieval.job` (`s2` = the state, `attempts` in
  the body) **[C]** (`RetrievalRows.scala:22-27,156-158,257-258`). It costs a read of every version of those rows
  under the namespace's prefix, which the `scoped` step of every semantic query costs too
  (`RetrievalStatements.scala:232-237`). Not measured (section 10).
- **Chronicle**, its own statement over `ch_sources`, `ch_generations`, `ch_index_profiles`, `ch_owner_targets`
  and, by its unique index, `ch_jobs` (the job of the head revision under the owner's target):
  ```sql
  SELECT count(*), count(*) FILTER (WHERE embedded), count(*) FILTER (WHERE NOT embedded AND job='Failed'),
    count(*) FILTER (WHERE NOT embedded AND job IN('Queued','Running'))
  FROM (SELECT coalesce(p.embedding_space=?,false) AS embedded,
          (SELECT j.state FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=t.profile) AS job
        FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published
        LEFT JOIN ch_index_profiles p ON p.profile=g.profile LEFT JOIN ch_owner_targets t ON t.owner=s.owner
        WHERE NOT s.tombstone) x
  ```
  32 ms for 13,000 sessions (12,352 published), 64,352 generations and 60,000 jobs **[M]**: affordable each minute.
  It reads neither `ch_search_chunks` nor `ch_chunks`. **A count of passages is not affordable each minute**:
  `ch_search_chunks` has no index by profile and a heap of 3.9 GiB (design 2.4), so it is a sequential scan. Here
  the four numbers need not add up (a session without a job is in none of the last three).
- A probe has a deadline of its own (5 s proposed). One that fails or runs out writes no index reading for that
  minute: a gap, never a zero. The answer reads the last stored reading; it never probes.

## 2. Where it is measured

### 2.1 What today's interface cannot tell **[C]**

`EmbeddingTelemetry` is `queued`, `started`, `finished(purpose, outcome)` (`ModelHttp.scala:127-131`).

1. A call that leaves the queue without a slot (cancelled, or its deadline at `:177`) is told `queued` and nothing
   after it.
2. A call refused before admission is told nothing: the hold (`:161`), a bound (`:164-167`), a full queue (`:168`).
3. The outcome is taken inside the deadline (`:170-173` inside `:177`). So a deadline that ends a call which holds
   its slot is told `Cancelled`, while its caller is told `model-timeout`: of the two timers of one length the outer
   one (`:177`) began first and cancels the request before the transport's (`:96`) fires **[I]** (read, not run).
4. No duration, no size, no failure code, no tokens: `EmbeddingCodec.decode` does not read `usage` (`:109-121`).
5. The marks run inside the call unguarded (`:169-170`): a telemetry that fails fails the request.

### 2.2 The proposed form (shared interface: the coordinator rules)

```scala
enum EmbeddingPurpose { case Document, Query }; enum ModelOutcome { case Complete, Failed, Cancelled }  // as today
/** The marks of one call of an embedding client, in their order: `queued` when the call is admitted and waits for a
  * running slot, `started` when it holds one, `ended` once when the call is over, whichever way: a call refused
  * before admission is told `ended` alone, one that left the queue without a slot `queued` and `ended`. Nothing
  * follows `ended`. Numbers and fixed codes only: no URLs, owners, prompts, credentials, response bodies or vectors. */
trait EmbeddingCall {
  def queued: IO[Unit]
  def started: IO[Unit]
  /** `outcome`: what the caller is told. `failure`: of a failed call, the code of its [[RetrievalError]]; None for
    * any other failure and outcome. `texts`, `bytes`: the inputs of the request and their bytes as UTF-8 with the
    * prefix; 0 for a call refused before they were measured. `tokens`: the input tokens the answer reported
    * (`usage.prompt_tokens`, a whole number written in digits); None where it reported none. */
  def ended(outcome: ModelOutcome,failure: Option[String],texts: Int,bytes: Long,tokens: Option[Long]): IO[Unit]
}
/** A mark never waits. A mark that fails loses that mark: the call goes on as if it had not been made. */
trait EmbeddingTelemetry {
  /** The marks of a call that begins now. */
  def call(purpose: EmbeddingPurpose): IO[EmbeddingCall]
}
```

- Placement, compared. (a) Marks whose times the *recorder* reads from its own clock (above): the clock is the
  recorder's constructor parameter, so every duration in a test is a controlled one, and `EmbeddingClient.make`,
  `guarded` and `BoundEmbedding.client` keep their signatures. (b) Flat events with durations the *client*
  measured: a stateless trait, but the client needs a clock (a new parameter through those three signatures, or
  the ambient `IO.monotonic`, which the suites of `shared/model-http` cannot control: no testkit is among the
  dependencies, `build.sbt:82-100` **[C]**). Proposed: (a), the shape of Chronicle's `ModelTelemetry` (`begin`
  gives a ticket, `finish` takes it, `ModelTelemetry.scala:116-117`).
- Either form changes every implementation of the trait **[C]**: `noop`, three fakes in suites of
  `shared/model-http` (`EmbeddingHttpTest.scala:125`, `HttpEmbeddingServiceTest.scala:99`,
  `contract/IndexingPreferenceGateTest.scala:225`) and **one in a suite of Blabber**
  (`blabber/server/src/test/scala/blabber/storage/PostgresIndexingPreferenceSuite.scala:166`): part B cannot stay
  under `shared/` (O5). The services pass `EmbeddingTelemetry.noop` and compile unchanged.
- `ModelRecorder` (shared, final) is what the services will pass. Its general entry is by pair (`call(pair)`, and
  `ended` with input and output tokens); `recorder.embedding` is its `EmbeddingTelemetry`; Chronicle calls the
  general entry (2.4).

### 2.3 The shared client (`EmbeddingClient.guarded`, `ModelHttp.scala:156-182`)

- The whole call, the first `guard.before` included, runs inside `IO.bracketCase(telemetry.call(purpose))`: the
  release tells `ended` with the outcome the caller is told. Findings 1 to 3 go; a deadline is `Failed` with
  `model-timeout` always. `queued` (`:169`) and `started` (`:170`) stay where they are; the inner `finished` goes.
- `texts` and `bytes` come from the bound check that encodes every input already (`:165`): it keeps the lengths
  it computes and adds them. The measurement makes no pass of its own over the texts.
- `tokens`: a new `EmbeddingCodec.inputTokens(json): Option[Long]`, read beside `decode` in the answer's callback.
  An absent or malformed `usage` is None, never a failure of the call.
- Every mark is run as `IO.defer(mark).handleError(_ => ())`, as a binding's event sink is
  (`HttpEmbeddingService.scala:75,154`); a `call` that fails gives marks that do nothing.

### 2.4 Chronicle's own requests **[C]**

All four kinds pass one place, `ModelHttp.admitted` and `exchanged` (`Models.scala:92-131`): the embedder
(`Models.scala:175`, `postGuarded`), the annotator (`ProblemPassageHttp.scala:54`, `postDecoded`), the MCP test model
(`McpTestModel.scala:162`, `post`). There: the wait is the acquisition of `admission.request(purpose)` (`:93`; a
semaphore without a bound on its queue, `ModelAdmission.scala:28-31`, so Chronicle has no `model-busy`); the request
is `exchanged` (`:104-131`), where the live telemetry begins and finishes (`:106-112`) and the usage is parsed
(`:118`); the failures leave mapped (`:121-128`: `ModelRejection`, `ModelHttpStatus`, `DomainError`). What V3 adds:
the recorder's marks around `admitted` (for `postGuarded` around its first `guard.before`, `:91`, too); the pair
from `context.purpose`; the sizes of an embedding request from `OpenAIEmbedder.embed`, which has the texts and
measures their bytes for its bound (`:172-173`); a table from Chronicle's failures to the eleven names. The live
per-owner table (`ModelTelemetry`, `ModelUsageView`, `Operation.ModelUsage`, `Application.scala:29`) is untouched.

### 2.5 What a measurement costs inside a request

`call`: one small object and one read of the monotonic clock. `queued`: one clock read. `started`: one clock read,
two atomic steps (in flight, and its greatest of the minute) and the wait's three adds. `ended`: one clock read,
at most ten atomic adds, a lookup among eleven names. Every add goes into arrays allocated when the recorder was
made (`AtomicLongArray`); a duration's bucket is a binary search of 60 bounds. No lock, no wait, no allocation
that grows with the request, no store call, no log line. The recorder catches what its own marks throw and counts
it (`faults`); its writer logs the count when it rose (a fixed text and a number). So the degradation is
observable, and the client's guard (2.3) is the second line.

## 3. How it is stored

### 3.1 The reading and its key

A reading is `(series, value, total, buckets)`: a counter's `value` is the minute's increment, a gauge's the
reading, a histogram's the number of observations; `total` is a histogram's sum in microseconds, else 0; `buckets`
a histogram's counts, else empty. Each number is 0 to 2^40 (no sum of 30 days over a hundred writers leaves a
`Long`). The key is `(namespace, minute, writer, series)`: `minute` whole minutes since the epoch, UTC; `writer`
the recording process, 22 characters of base64url for 128 random bits, drawn where the process wires its recorder
and passed in. A writer id names no host, address or account; no answer holds it.

### 3.2 The three stores

- **PostgreSQL**, the shared adapter's fifth migration (`Schema.v5` beside `v4`, `PostgresRetrieval.scala:551-555`
  **[C]**; a binary of an earlier release checks only the versions it knows, `:563-568`):
  `CREATE TABLE pony_retrieval_model_minutes(namespace text NOT NULL,minute bigint NOT NULL,writer text NOT NULL,
  series text NOT NULL,value bigint NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,
  PRIMARY KEY(namespace,minute,writer,series));` through `PostgresModelReadings(table, namespace)`, which has `on(c)`
  and `units(transactions)` and offers `definition(table)`, as the ledger does
  (`PostgresManifestLedger.scala:61-74,117-120`).
- **Chronicle** can use the shared store: it depends on `retrievalPostgres` (`build.sbt:326`) and keeps its ledger so
  (`EmbeddingLedger`, `EmbeddingIdentity.scala:35-38`, migration 037). Its own table `ch_model_minutes` from the
  shared definition with `IF NOT EXISTS`, in its own migration, the next free one after 039 (038 is the last in this
  worktree; 039 is unit E2's by the campaign's files), listed after 038 in `PostgresLifecycle.scala:176-177`. No
  table of its own design is needed. Its ClickHouse storage keeps no ledger (U6, ruling 7.2) and gets nothing.
- **ClickHouse engine** (Haystack and Blabber can run on it, `haystack/…/Main.scala:128-132`,
  `blabber/…/Main.scala:84-105`): rows of a kind of its own, `models.minute`, in the service's `control` table, as
  the ledger's `retrieval.manifest` (`ClickHouseManifestLedger.scala:18-22,90`). Key
  `<namespace, base64url>/<day, 8 digits>/<minute, 12 digits>/<writer>/<series>`; body empty; `s1` the series,
  `s2` the writer, `n1` the value, `n2` the total, `t1` the minute's start, `a1` the counts as decimal texts. The
  day leads the key because an adapter's `select` is narrowed only by key prefixes, at most 128 a table
  (`Units.scala:110,231-232` **[C]**): a range reads the days it covers and nothing older.
- **Memory**: `MemoryModelReadings`, as `MemoryManifestLedger` is.

### 3.3 Who writes, and when

Every serving process has one `ModelRecorder` and one writer loop (`ModelReadingsWriter.run`, beside the service's
other loops, section 6); `migrate` and the other one-shot commands have none.

- The loop sleeps to the next minute boundary of its clock (`clock` and `sleep` are constructor parameters, as
  `EpochMaintenance.resource` takes its `sleep`, `EpochMaintenance.scala:25`), drains the recorder, runs the index
  probe, and writes the minute that ended: all its readings in **one unit of work** (PostgreSQL: one `INSERT`,
  1.6 ms for 39 rows **[M]**; ClickHouse: one block). The drain takes each cell and sets it to zero in one atomic
  step: no call is lost or counted twice; one that ends during a drain may have its cells in two neighbouring
  minutes.
- **Several processes** (Chronicle's `serve` beside `serve-standby`, both of which build the whole graph,
  `Main.scala:39-44,136`, `ChroniclePlugin.scala:72-75` **[C]**; two servers on one store): each writes under its
  own writer id, so no key is shared and nothing is counted twice. A read adds counters and histograms over
  writers; adds the processes' `in_flight_max` of a minute (an upper bound of the service's peak, exact for one
  process); and takes the index's reading of one writer a minute (the first by id): a gauge of the store is never
  added. Each process probes the index.
- **A restart** is a new writer. A process that stops in order writes its partial minute; one that is killed loses
  what its memory held: at most the minute in progress, and the backlog below if the store was down.
- **A store outage**: a minute that could not be written waits in memory, at most `MaxBacklogMinutes` (10), each at
  most 83 readings; the oldest is dropped for a newer one, counted, and logged by the store's code. A dropped
  minute has no `recorder/minute`: the gap is a gap. A unit whose outcome the store did not tell is written again;
  `conflict` then says the minute is stored (section 4).
- **Clock.** Durations are of the monotonic clock; the minute is the wall clock's when the loop drains. A writer
  never writes a minute at or before the last one it wrote: after a step backwards it keeps accumulating (the cells
  are of fixed size) and writes when the clock has passed that minute, and that `recorder/minute` says how many
  seconds it covers. After a step forwards the minutes skipped are a gap.
- **ClickHouse**: the unit goes through the process's one queue of writing units (`ClickHouseEngine.scala:15-16,92`):
  one small block a minute behind the service's own writes. With two processes on one store it can make one unit
  of the other fail `conflict-with-writer`, which a writer there repeats already (`IndexingWorker.scala:70-76`).
  Units that only read, searches among them, are not affected.

### 3.4 Rows and bytes

| | rows a minute | rows a day | bytes a day | 30 days |
|---|---:|---:|---:|---:|
| Upper bound **[M]**: one Chronicle process, every minute busy in all four pairs | 39 | 56,160 | 20.3 MiB | 609 MiB |
| Another service, every minute busy in both purposes **[I]** | 21 | 30,240 | about 10 MiB | about 290 MiB |
| An idle service (the recorder's row and the index's four) **[I]** | 5 | 7,200 | about 2 MiB | about 57 MiB |

Measured on PostgreSQL with the table of 3.2, heap and primary key together: a scalar row 132 bytes and a
histogram row of 36 counts 429 bytes in the heap, the primary key 37 % of the total. The measured rows hold three
histograms a pair, one more than 1.1 proposes (O6): as proposed the first line is 35 rows a minute. The other two
lines are computed from the measured row sizes. ClickHouse was not measured (the engine's own count, 512 bytes a
row version and its text, `Rows.scala:45-48`, is not what a compressed part takes).

### 3.5 Retention

Kept 30 days (`Retention`); the bound is the start of the UTC day 30 days back, so it moves once a day.

- **PostgreSQL**: `DELETE … WHERE (namespace,minute,writer,series) IN (SELECT … WHERE namespace=? AND minute<? ORDER
  BY minute LIMIT 5000)`, a statement a transaction, at most 20 statements a pass, as Chronicle bounds its removals
  (`PostgresMaintenance.scala:17-21`). 24 to 27 ms a statement, a day of the upper bound in 12 statements, 0.4 ms
  when nothing is older **[M]**.
- **ClickHouse**: the engine deletes by writing a version (`Rows.scala:26-29`, `Units.scala:273`) into a table that
  keeps every version (`Tables.scala:18-31` **[C]**; the design's 2.2: "on ClickHouse nothing is collected at
  all"): removing a row frees no byte and adds a row version. O4.
- Where it runs: O3. Haystack has no loop that removes anything **[C]**: its process runs the auth reload, the
  indexing worker and the store's fault (`haystack/…/Main.scala:209,225`).

### 3.6 What the measurement found against "one row per series and minute"

The reads of the answer (section 5), on the upper bound of 3.4, one statement for the scalars and one that unnests
the counts **[M]**: 1 hour 5 + 13 ms; 24 hours at 5 minutes 64 + 283 ms; **7 days at 1 hour 0.59 + 1.69 s; 30 days
at 4 hours 1.8 + 6.3 s** (7.0 s when repeated). A database under load and with a cold cache is slower. The two long
ranges are not affordable for a page that a person opens, and a statement of that length is what this unit must
not add beside a search. With rows of an hour (`…_model_hours`, `(namespace, hour, series)`, made from the stored
minutes of all writers by one statement an hour: 14 ms; 28,080 rows and 9 MiB for 30 days) the same two reads take
3 + 29 ms and 12 + 86 ms **[M]**. O1.

## 4. The port and its contract

In `shared/retrieval-core`, beside `ManifestLedger`; `ModelReadingsStore` (`unit`, and `read` for a unit that only
reads) beside `ManifestLedgerStore` in `shared/model-http`.

```scala
/** The stored readings of the models of one namespace, inside one unit of work of its caller and whatever stores
  * them: a row for each series, minute and writer. Every call is atomic with the unit; an abandoned unit leaves
  * nothing. A series is one of [[Series.all]] and a reading has the shape of its series' kind ([[Reading]]).
  *
  * '''What is stored is checked at every read.''' A row whose series is none of the set, whose numbers are outside
  * 0 to [[ModelReadings.MaxValue]], or whose shape is not its kind's (counts on a counter, more counts than
  * bounds) is a fault: the call that reads it fails with an `IllegalStateException` ("retrieval invariant"), and
  * the row is neither left out nor read as zero. */
trait ModelReadings {
  /** Stores the readings of `writer` for `minute`, all or none. Refused before anything is read or written:
    * `invalid` for a writer that is not 22 characters of base64url, a minute outside [[ModelReadings.FirstMinute]]
    * to [[ModelReadings.LastMinute]], no reading or more than there are series, a series given twice, a reading
    * that is not of its series' kind or holds a number outside its bounds. `conflict` when the writer has readings
    * of that minute: a minute is written once, nothing is added or changed, and a caller that could not learn the
    * outcome of its unit takes `conflict` for "it is stored". Minutes arrive in any order. */
  def record(writer: String,minute: Long,readings: List[Reading]): Unit
  /** The readings of the minutes `from` (included) to `until` (excluded) in points of `step` minutes, for every
    * series that has one: counters and histograms added over writers and minutes; a gauge of a process added over
    * the writers of a minute, and of a point the greatest minute; a gauge of the store from one writer a minute
    * (the first by id), and of a point its last minute and its greatest; `covered`, the minutes of the point that
    * have a `recorder/minute`. A point without a reading of a series has none: absent, never zero. `invalid` for
    * `step` below 1, a range that is no whole number of steps, or more than [[ModelReadings.MaxPoints]] points. */
  def read(from: Long,until: Long,step: Int): List[Point]
  /** After it no call reads a minute before `before`. A store may remove a bounded part a call: true when minutes
    * before `before` are left, and the call is made again. Readings of other namespaces are not touched. */
  def expire(before: Long): Boolean
}
```

Under O1 (b) two calls more: `settle(hour)` (the rows of an hour from its stored minutes; a second call changes
nothing; minutes written after it are not in the hour) and `readHours(from, until, step)`.

The contract suite, `ModelReadingsContractTest` in `shared/model-http/src/test/…/contract`, run by a class for the
memory store there, for PostgreSQL on the adapter's table and on a table of the caller's own (Chronicle's case, as
`PostgresManifestLedgerOwnTableContractTest`), and for ClickHouse over two engines (as
`ClickHouseManifestLedgerContractTest.scala:11-19`). Negative cases first:

1. A series outside the set, and each malformed reading of the list above, is `invalid` and nothing is stored.
2. A row the port did not write (planted by the leg in its store's terms: another name; a negative number; counts
   on a counter; more counts than bounds) fails the read that meets it; a read of a range without it succeeds.
3. A minute written twice by one writer: `conflict`; the first readings stand; nothing is added.
4. Two writers, one minute: both stored; a read adds the counters, the histograms' counts and the processes'
   gauge, and takes the store's gauge once.
5. Two units that record at the same time, of two writers and of one: every minute is stored once, or the unit
   fails by the store (`conflict-with-writer`) and is stored when made again.
6. A gap: minutes without a row are `covered` 0 and have no series; the points around them are unchanged.
7. Minutes recorded in falling order read as the same minutes in rising order.
8. `expire(b)`: minute `b − 1` is gone and minute `b` is there; while it answers true a further call removes more;
   a neighbouring namespace keeps everything; a second `expire(b)` changes nothing.
9. A unit that throws after `record` leaves nothing; namespaces do not see each other; another store object over
   the same rows reads what the first wrote.
10. `read`: the bounds of the range, a step that does not divide it, too many points; the greatest numbers within
    their bounds come back as given.

## 5. The answer

Shared code, `ModelsPlane` in `shared/model-http` (http4s, a settings object and a partial function of routes, as
the account plane, `AccountPlane.scala:18-40,201` **[C]**). It is given: the readings' store; the binding's facts,
`Option[(EmbeddingManifest, ManifestSource, IO[IdentityState])]` (three services have a `BoundEmbedding`;
Chronicle has the three members on `EmbeddingIdentity`, `EmbeddingIdentity.scala:105-107`); the ledger's history as
`Int => IO[List[AdoptedManifest]]` in a unit that only reads (on ClickHouse a `ManifestLedgerStore.unit` would
wait in the writers' queue, `ClickHouseManifestLedger.scala:77-79`; no service reads `history` today); Chronicle's
declared annotation model; a clock; and the mounting service's `authorized: Request[IO] => IO[Unit]`, `respond:
(Status, Json) => Response[IO]` and `refused: String => Response[IO]`. `authorized` runs first and is not decided
here. Two resources, both `GET`, no query, `Cache-Control: no-store`:

**`/api/models/v1`** (memory, and one read of the ledger and of the last minute):

- `version`: 1. `at`: the handler's clock.
- `embedding`: `null` for a service without an embedding block (Blabber, and Haystack and Manure can run so:
  `blabber/…/Config.scala:35`, `haystack/…/Main.scala:174-180`, `manure/…/Search.scala:257-265`). Else:
  - `manifest`, of the binding: `id`, `model`, `revision`, `dimensions`, `normalization`, `queryPrefix` and
    `documentPrefix` as truth values (present or not; the texts are not given), `details` (`null` for a declared
    identity; else `name`, `weights`, `runtime`, `dtype`, `pooling`, `maxInputTokens`, `nativeDimensions`,
    `matryoshka`);
  - `source`: `reported` or `declared`;
  - `identity`: `{state: "declared"}`, `{state: "verified", at}`, `{state: "unverified", since}` or
    `{state: "changed", since, reported: <a manifest as above>}`. The hold is this state, with status 200;
  - `adopted`: the ledger's current adoption, `{id, source, at}`, or `null`. Its id can differ from the binding's
    (another process's start adopted, `EmbeddingService.scala:221-226`): both are given, neither is hidden;
  - `earlier`: the adoptions before the current one, newest first, at most 20: `{manifest, source, from, until}`,
    `until` being the next adoption's time as recorded. A member `embedded` of an entry is absent in version 1
    (the owner's third point: O12).
- `annotation`: absent but in Chronicle: `{model, revision, policy}`, declared. No `since`: nothing records it (O10).
- `index`: `null` without an embedding block or before the first reading; else `{minute, sources, embedded,
  pending, failed}`, the last stored reading.

**`/api/models/v1/history/<range>`**, `<range>` one of `1h`, `24h`, `7d`, `30d`: 60 points of a minute, 288 of
5 minutes, 168 of an hour, 180 of 4 hours.

- `version`, `range`, `from`, `until`, `stepSeconds`; `covered`: for each point its recorded minutes (0: a gap).
- `calls`: an entry for each pair that has a reading in the range, and one `all` for each role with two (their
  histograms added before any percentile is taken): `role`, `purpose`, and one array a point of `completed`,
  `cancelled`, `failed` (an object, only the names that occur), `texts`, `bytes`, `inputTokens`, `outputTokens`,
  `usageCalls`, `inFlightMax`, and for `wait` and `request` each `count`, `p50`, `p95`, `p99` (microseconds; `null`
  where a point has no observation); and `range`, the same members once for the whole range.
- `index`: one array a point of `sources`, `embedded`, `pending`, `pendingMax`, `failed` (`null` in a gap).
- `marks`: `{at, id}` for each adoption inside the range, from the ledger.

Bounds: at most 288 points and 6 entries of at most 28 arrays, under 50,000 numbers; `MaxAnswerBytes` 2 MiB, held
by a test on the largest answer. One read of the store with a deadline of its own (5 s proposed: on PostgreSQL a
statement timeout set in the unit, on ClickHouse `SnapshotQuery.within`). Errors, fixed codes through `refused`:
anything else under `/api/models/` is `not-found`; a query string `invalid`; a store that fails or runs out of its
deadline `unavailable` (503); a stored row that fails its read `internal` (500) and one log line of fixed text.
Never in an answer: an address, a credential or its file, an owner, an account, a text of a request or of an
answer, a prefix's text, a vector, a failure's detail, a writer id.

## 6. What each service must do (V3 to V6), and what this unit holds

In this unit, under `shared/` but for the one fake of 2.2: the telemetry form as ruled and the client's change;
`ModelRecorder` and the writer loop; the port, its three stores, the adapter's migration; the plane; their suites.
Nothing is wired and no route is mounted. The shared index's probe (1.4) is not needed to prove the port: O9.

- **Chronicle (V3).** `Models.scala` (the marks and sizes of 2.4); `ChroniclePlugin.scala` (the recorder with a
  writer id, the writer loop as a lifecycle beside `EpochMaintenance`, in both serve modes); a migration and its
  line in `PostgresLifecycle.scala`, `native-image.properties`; the probe's statement (1.4) and the readings on a
  lane that does not wait behind maintenance (`Database.scala:41-43`); a read of the ledger's history;
  `Http.scala:177` (the route, with its authorization).
- **Haystack (V4).** `EmbeddingStart.scala:47` (the recorder in place of `noop`); `storage/HaystackStorage.scala`
  and both storages (the readings' store and the ledger's history beside `IndexManifests`, `:97-101`);
  `Main.scala:225` (the loop in the `parTupled`); `http/Http.scala:146` (the route).
- **Manure (V5).** `Search.scala:304` (the recorder); `PostgresSearch.scala` (store and history beside the ledger,
  `:16`); `Main.scala:207` (the loop beside the sweeper and the indexer); `Http.scala:941` (the route). PostgreSQL
  only.
- **Blabber (V6).** `retrieval/SearchIndex.scala:33`: its two clients, of queries and of documents, take the one
  recorder; `storage/PostgresBlabberStorage.scala:76` and `storage/clickhouse/ClickHouseBlabberStorage.scala:96`
  (store and history beside the ledger); `Main.scala:200-211` (the loop beside the `Sweeper`); `http/Http.scala`
  (the route; nothing enters the frozen wire contract). Without the block: no recorder, no loop, `embedding: null`.

## 7. Tests of part B

The loop's and the recorder's time is a controlled clock and a controlled `sleep`; no case sleeps for a minute; one
case asserts the production values (`ModelReadingsWriter.Interval` one minute, `Retention` 30 days, a backlog of 10).

| Requirement | Suite | The case that fails without it |
|---|---|---|
| every call ends once, wherever it ends (2.1: 1, 2) | `EmbeddingHttpTest` | a call cancelled in the queue, one that meets a full queue, one held, one beyond a bound: `ended` once each, with its code |
| a deadline is `model-timeout` (2.1: 3) | `EmbeddingHttpTest` | a server that holds its answer past the deadline: `Failed`, `model-timeout`, never `Cancelled` |
| a telemetry that fails fails nothing (2.3) | `EmbeddingHttpTest` | a telemetry whose every mark and whose `call` throw: the vectors are returned |
| sizes and tokens (2.3) | `EmbeddingHttpTest` | a batch with multi-byte texts and a prefix; an answer with `usage`, without it, with a fraction |
| durations are the recorder's clock; the bounds (1.3) | `ModelRecorderTest` | a wait and a request of set lengths land in their buckets; a value on a bound; one beyond the last |
| the closed names (1.2) | `ModelRecorderTest` | each code is its name; an unknown code and a plain exception are `other`; no reading holds the code's text |
| no call lost or twice at a drain (3.3) | `ModelRecorderTest` | calls that end on many fibers across repeated drains: the drained sums are the calls made |
| in flight (1.1) | `ModelRecorderTest` | three slots held and released: the minute's greatest is 3, the next minute's starts at what is held |
| once a minute, one unit (3.3) | `ModelReadingsWriterTest` | no write before the boundary of the controlled clock, one unit at it, all readings in that unit |
| outage: bounded, dropped, a gap (3.3) | `ModelReadingsWriterTest` | a store that fails for 12 minutes: 10 kept, 2 dropped and counted; after it the 10 are stored and the 2 are not |
| an unknown outcome is not written twice (3.3, 4) | `ModelReadingsWriterTest` | a store that commits and then fails: the next pass meets `conflict` and drops the minute |
| clock backwards and forwards (3.3) | `ModelReadingsWriterTest` | a step back: no row at or before the last minute, the readings in the next later one; a step forward: a gap |
| a probe that fails writes no zero (1.4) | `ModelReadingsWriterTest` | a failing and a late probe: the minute has its call readings and no `index/` reading |
| the port (4) | `ModelReadingsContractTest`, three stores | the ten cases of section 4 |
| the migration (3.2) | `PostgresModelReadingsTest` | the offered definition is, letter for letter, the fifth migration's statement; a store of four migrations gains the table and keeps its rows |
| retention's bound (3.5) | the contract, and the PostgreSQL suite | 12,000 old rows: three bounded calls; a statement removes no more than its bound |
| the answer's states (5) | `ModelsPlaneContract` | no block; declared; verified; unverified; changed (200, both manifests); the ledger ahead of the binding |
| nothing forbidden in an answer (5) | `ModelsPlaneContract` | a manifest, a transport and a failure built from marked texts: no marked text but model, revision and details in any body |
| percentiles (1.3, 5) | `ModelsPlaneContract` | known counts: `p50`, `p95`, `p99` of a point, of `all` (added first) and of the range; a point without calls is `null` |
| bounds and errors (5) | `ModelsPlaneContract` | the largest answer within `MaxAnswerBytes`; a failing store 503; a planted row 500; `authorized` refusing before any read |

## 8. Open, for the coordinator

- **O1. The 7-day and 30-day ranges cannot be read from minute rows at a cost a page may have** (3.6: 2.3 s and
  8.1 s on the upper bound). (a) As designed, minute rows only: no new table; those two ranges cost seconds of one
  connection a view. (b) Rows of an hour beside them: one table or kind more, one statement an hour by whichever
  process runs first after the hour and its backlog time, idempotent by key; the two ranges read hours only and end
  at the last settled hour (at most 71 minutes back); 32 and 98 ms. (c) The plane keeps a long range's answer for
  some minutes: the first reader still waits, and each process keeps its own. Recommended: (b).
- **O2. With O1 (b), how long minute rows are kept.** 30 days as the design says (609 MiB on the upper bound; a
  finer view stays possible), or 2 days, which the 24-hour range needs (about 41 MiB; the hours are 9 MiB).
  Recommended: 30 days, because the design says so; the saving is the owner's to take.
- **O3. Where the retention runs.** The brief says each service's maintenance loop. Chronicle has one
  (`EpochMaintenance`, 60 s, six steps of `StorageMaintenance`), Manure one (`Main.scala:207`, 300 s by default; it
  swallows failures), Blabber one (`Sweeper`), Haystack none. (a) Each loop gets a step: four wirings, a new loop in
  Haystack, a seventh step of Chronicle's port. (b) The shared writer loop expires after a write when the day's
  bound moved: the owner of the rows bounds them, in one place, with nothing to wire. Recommended: (b).
- **O4. Retention on the ClickHouse engine.** (a) Delete the rows in bounded units: every row costs a second
  version for ever, and each unit holds the writers' queue. (b) One row a namespace that says from which minute
  readings count: `expire` moves it once a day and reads start at it. Bytes are freed in neither case until the
  engine collects. Recommended: (b); the port's `expire` is worded for both.
- **O5. The form of the telemetry interface** (2.2): marks of a call with the recorder's clock (a), or flat events
  with durations the client measured (b). Recommended: (a). With either, part B changes one fake in a suite of
  Blabber, which the compiler forces and which changes nothing Blabber does; the alternative, to keep the three
  methods and give the client a second parameter, changes every caller of `client` and `make` instead.
- **O6. What "latency" is.** The design names two histograms, wait and request. A page that states a time
  "including the wait" (the mockups' foot line) needs a third, of their sum for each call: percentiles of a sum are
  not those of its parts. One row more a pair and minute (3.4's figures include it). Recommended: two, as designed,
  until the owner confirms that sentence.
- **O7. Calls refused before a slot are failed calls** with `model-identity`, `model-busy`, `invalid` (1.1). So
  during a hold Haystack's worker shows `model-identity` failures at its back-off's pace, where mockup 4 draws no
  call. The alternative, to count only calls that got a slot, hides a full queue. Recommended: as written.
- **O8. The annotation role's purposes.** `annotation` and `mcp-test`, as Chronicle's live table has them, or the
  indexing calls only. Recommended: both; an MCP test is a request to the same model.
- **O9. The shared index's probe.** A new read of the index (`RetrievalReads`, three stores, a contract case) is
  shared interface. In this unit's part B, or a unit of its own before V4 to V6. Recommended: its own, in parallel:
  other files, and the ClickHouse statement is the part of this design that was not measured. That unit also
  states what a parked head counts as, and the meaning of `failed` (1.4): "waiting for a retry after a failed
  attempt", or no such number for these three services. Recommended: the former.
- **O10. Chronicle's index figures.** (a) Sessions each minute (32 ms), as written. Passages, which the mockups
  draw, would be (b) `sum(passage_count)` of the published generations by space, in the same statement (whether
  that column counts what the mockup calls a passage was not established), or (c) a count of the search rows at a
  longer cadence, a sequential scan of 3.9 GiB each time. Recommended: (a) in version 1. Also: no `since` for the
  annotation model, because no adoption of it is recorded anywhere.
- **O11. One resource or two.** One path with the range as a parameter, or the two of section 5. Recommended: two:
  the first is read often and costs memory and two small reads; the second is the bounded statement.
- **O12. The owner's three points (Q428), each in one place.** Figures for each reader: the key has no owner
  (3.1); such figures are other series and another unit. Who may read: `authorized` of the mounting service
  (section 5). How many items an earlier model had embedded: the absent member `earlier[].embedded`; the count
  would be saved in the unit of work in which a start records an adoption (`Adoption.record`), from the last stored
  `index/embedded`, in the ledger's row (a change of `ManifestLedger.adopt`) or as a reading the retention keeps.

## 9. The measurement

One PostgreSQL 18.7 of the `chronicle` development shell, in a directory of `mktemp`, on a socket there, 256 MB of
shared buffers, no parallel workers; stopped and its directory deleted. Every timing is warm; the two probes were
timed three times and the 30-day read twice, the others once. It held: Chronicle's five tables of 1.4 with the
columns the statement reads (13,000, 64,352, 60,000, 3 and 2 rows); the shared index's three tables with 100,000
sources, 90,000 generations and 100,000 jobs; and the readings' table with 30 days of 39 rows a minute (1,684,800
rows: 27 scalars and 12 histograms of 36 counts a minute). No production database was read. The host was under
other load: the timings are of the order to expect, not a bound.

## 10. Not established

- Nothing was run on ClickHouse: the cost of its probe, of its minute's unit and of its reads, the bytes a row
  takes in a part, and that its server adds arrays of unequal length element by element (the read would use
  `sumForEach`) are unmeasured.
- The real sizes: Chronicle's tables are wider than the scratch ones; Manure's and Blabber's numbers of sources
  were not read. What `ch_generations.passage_count` counts (`Database.scala:891`) against the rows search serves.
- Whether the served vLLM reports `usage` for an embedding answer: not observed.
- Whether Haystack, Manure or Blabber run two serving processes on one store anywhere; the design holds for any
  number.
- The account plane's contract suite was read at its head only. No test and no build was run for this note.

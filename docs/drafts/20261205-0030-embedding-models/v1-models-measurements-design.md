# Unit V1: the models' measurements, their stored history and the answer `/api/models/v1`: design

Design note of 2026-12-05 (part A), corrected for the coordinator's rulings and the owner's answer (section 11) as
the parts they concern were built: step B1 built the request path, the recorder, the writer loop and the port with
its memory store; step B2 the PostgreSQL store, the adapter's migration and the answer. The ClickHouse store (3.2)
is a later unit's and stands as first written. Written from the code of the worktree at `d30bbd257` (the files and lines named are of that
commit), the design's sections 2.6 and 6, and the data of the mockups (`build.py`), read for the facts the view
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
| `…/input_tokens`, `…/usage_calls` | counter | all | tokens the provider reported for completed calls; the completed calls that reported their tokens (prompt and completion): a call that reported one of the two is counted as one that reported none |
| `…/output_tokens` | counter | annotation | completion tokens of the calls that reported their tokens |
| `…/in_flight_max` | gauge of a process | all | the most calls that held a running slot at one moment of the minute (from `started` to `left`, 2.2) |
| `…/ended_max` | gauge of a process | all | the calls that ended in the minute, whichever way; a point of several minutes and an hour's row hold the busiest minute's |
| `<role>/all/ended_max` | gauge of a process | – (one a role) | the same for the role's pairs together: the busiest minute of a role is the highest of the minutes' sums, which the pairs' highest minutes do not give |
| `…/wait` | histogram | all | from admission to the running slot, of every call that got one |
| `…/request` | histogram | all | from the running slot to the end, of completed calls |
| `…/total` | histogram | all | from admission to the end, of completed calls: the time the Latency chart shows |
| `index/sources`, `index/embedded`, `index/pending`, `index/failed` | gauge of the store | – | 1.4 |
| `recorder/minute` | presence | – | written by every recording process for every minute; value: the seconds its readings cover |

- 22 names for each embedding pair, 21 for each annotation pair, 2 of the roles, 4 of the index, 1 of the recorder: 93 names,
  enumerated in code (`Series.all`); a series is a value of that set and of nothing else, so another name cannot
  be written, and one that a store holds fails its read (section 4).
- A failed or cancelled call is in no size and in neither `request` nor `total`: its time is its deadline's or
  its failure's, not the model's. A call refused before it got a slot (1.2) is a failed call with its code; it
  has no time.
- `total` is a series of its own because a percentile of a sum is not the sum of two percentiles: the view states
  a time "including the wait" (the owner's answer to Q428), which neither `wait` nor `request` can give.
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

Durations are whole microseconds. 60 bounds (`DurationBounds`): the first ten are `round(1000 · 10^(k/10))` µs for
k = 0 … 9, written as a literal list (1000, 1259, 1585, 1995, 2512, 3162, 3981, 5012, 6310, 7943), and each later
ten is ten times the ten before: 1 ms to 794.3 s. The three histograms of a pair (`wait`, `request`, `total`) have
these bounds. A histogram is 61 counts (at or below each bound; the last: beyond the largest), the number of
observations and their sum. Why: counts under fixed bounds add over minutes, purposes and processes, which percentiles do not; between
1 ms and 13 minutes a bucket spans a factor of 1.26, so a percentile is read to within that factor, at 5 ms as at
5 minutes. A percentile is the nearest rank in the added counts, placed linearly inside its bucket; beyond the
largest bound it is answered as that bound. Other bounds would be other names, never a second reading of stored
rows. Stored counts drop trailing zeros (a histogram whose slowest call took 3 s is 36 counts).

### 1.4 The index's state, each minute

Four numbers of one statement, of whole sources (Haystack's records, Manure's artifacts, Blabber's messages,
Chronicle's sessions). `sources`: those the index is to hold under the profile of the manifest in use. `embedded`:
those whose head is published under it. `failed` and `pending` divide the rest by the job's last attempt.

- **Shared index** (Haystack, Manure, Blabber; built in unit VP, as the paragraph below settles it). No job is
  ever failed for good **[C]** (`PostgresRetrieval.scala:540-543`, `RetrievalUnit.scala:242`): `failed` is
  "returned by a failed attempt and waiting for its retry". `sources` are the records the index is to hold:
  eligible, not expired at the probe's instant and, under account control, allowed by each owner of the head,
  whatever model they were last prepared for (ruled after the unit's review; the first form also asked for the
  profile's target). They are the records a semantic query by a reader of every record finds or counts as
  `pending`, so `sources − embedded` is that `pending`. A record whose owner has indexing off, an expired one and
  one that is not eligible are in none of the four numbers; one that was not projected again since the profile
  changed waits, as `pending`, until the service projects it again (the services of the shared index: at a
  start). `embedded` reads a publication as that query does (of the head's version, under the profile, its own
  owners allowing); of the rest, `failed` are those whose job of the head under this profile is queued with an
  attempt made, and `pending` the others.
- **PostgreSQL**: one statement, the sources with their publication and their job:
  ```sql
  SELECT count(*), count(*) FILTER (WHERE x.embedded), count(*) FILTER (WHERE NOT x.embedded AND x.returned)
  FROM (SELECT g.id IS NOT NULL AS embedded, coalesce(j.state='Queued' AND j.attempts>0,false) AS returned
    FROM pony_retrieval_sources s LEFT JOIN pony_retrieval_generations g
      ON g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=?
    LEFT JOIN pony_retrieval_jobs j ON j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch AND j.profile=?
    WHERE s.namespace=? AND s.eligible AND (s.expires_at IS NULL OR s.expires_at>?)) x
  ```
  It is the join of the `pending` count that every semantic query already runs (`:392-393`), without a scope. In
  an account-controlled index those rows are a CTE, the accounts' preferences are asked once for each distinct set
  of owners among them (`IndexingPreferenceSql.allowsAllSql`, as every query and claim asks it) and the sets that
  are allowed are joined back: asked once for each source, as the first form of the statement did, it took 6.5 s
  for 100,000 sources. Its cost follows the distinct sets of owners, which can be more than the accounts.
  Measured (9.3): 0.24 s without account control and 0.65 s with it and a thousand owners, at a load of 50.
- **ClickHouse**: one `select` at a read unit's snapshot over the namespace's rows of `retrieval.source`,
  left-joined to `retrieval.publication` (`s2` = the profile) and to the queued jobs of `retrieval.job` under the
  profile that have an attempt (`s1` = the profile, `s2` = the state, `attempts` in the body) **[C]** (`RetrievalRows.scala`), with the accounts'
  preferences as the statement of a semantic query reads them. It reads every version of those rows under the
  namespace's prefix, as the `scoped` step of every semantic query without id prefixes reads the first two.
  Measured (9.3): 0.39 s for 100,000 sources at a load of 47, 600,000 rows read.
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
- A probe is a parameter of the writer loop (`IndexProbe`: the four numbers or nothing), and the shared index's is
  a unit of its own (O9). The loop waits `ProbeDeadline` (5 s) for it. One that fails, answers a number outside its
  bounds or runs out writes no index reading for that minute: a gap, never a zero. The answer reads the last stored
  reading; it never probes.
- The four series are of whole sources in the port for every service; what a service counts as a source is its
  probe's, which is the mounting unit's (the coordinator after Q428: Chronicle will count the pieces it embeds,
  which the mockups call passages).

**The shared index's probe (unit VP), settled before its code and built so.** *Where it lives*: beside each store, not in the
port: `RetrievalReads` has four doubles in Haystack's test tree (`FindKernelTest.scala:55`, `NearestTest.scala:17`,
`PostgresFindTest.scala:55,76`), so a call added to the port reaches outside `shared/`. What "published under the
profile at the source's head" means stays the port's (`RetrievalReads.search` states it for `pending`). The probe
is a call of each store's class, `indexState` (ruled: one name, the `IndexState` of an instant; the `IndexProbe`
over it is `IndexProbe.memory`, `PostgresRetrieval.probe`, `ClickHouseRetrieval.probe`), and one suite that the
three run holds it to the port: where every source targets
the profile, a semantic query whose scope holds them all counts as `pending` what the probe leaves between
`sources` and `embedded` (after the review, in every state of a namespace: the condition on the target, which
this paragraph first had, left out the records that wait to be projected again, which search counts as not yet
embedded). *What a source is to it*: the three services' indexes are account-controlled and
Blabber's messages expire; a source whose owners do not all allow indexing, or whose expiry has passed, is never
claimed (`PostgresRetrieval.scala:259`), and counted by eligibility alone it would be `pending` for
ever. So
`sources` are the eligible heads that are not expired at the probe's time and, under account control, allowed by
each owner; the probe takes a clock. *What bounds it*: one
read-only unit of one statement, which the store ends when it has run for the deadline the probe is made with
(the loop's `ProbeDeadline`): PostgreSQL's statement timeout, tightened for the transaction, which counts from the
statement's start after a connection was got; ClickHouse's bound of a `select`, in whole milliseconds, after the
unit's opening read. A probe the loop gave up can hold its connection for up to that deadline longer.
*None*: `IndexProbe.none` is the mounting unit's; a store's probe needs a profile, and answers numbers or fails.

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

### 2.2 The form (shared interface, as the coordinator ruled it)

```scala
enum EmbeddingPurpose { case Document, Query }                       // as before
/** How a call of an embedding client ended, as its caller is told. */
enum EmbeddingCallEnd {
  case Completed(texts: Int,bytes: Long,tokens: Option[Long])        // the inputs, their bytes with the prefix, usage.prompt_tokens
  case Cancelled
  case Failed(code: Option[String])                                  // the code of its RetrievalError; None for any other failure
}
/** The marks of one call of an embedding client, in their order: `queued` when the call is admitted and waits for a
  * running slot, `started` when it holds one, `left` when it gives the slot back, `ended` once when the call is
  * over, whichever way: a call refused before admission is told `ended` alone, one that left the queue without a
  * slot `queued` and `ended`. Nothing follows `ended`. Numbers and fixed codes only: no URLs, owners, prompts,
  * credentials, response bodies or vectors. */
trait EmbeddingCall {
  def queued: IO[Unit]; def started: IO[Unit]
  /** Told when a call that holds a running slot gives it back, before the slot is free for another call. */
  def left: IO[Unit]
  def ended(end: EmbeddingCallEnd): IO[Unit]
}
/** A mark neither waits nor cancels: it is a plain update of its implementation's own state. A mark that fails
  * loses that mark; one that waits holds its call, and one that cancels cancels it. */
trait EmbeddingTelemetry { def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] }
```

- `left` was added after the review of step B1 (the coordinator amended its ruling): `ended` is told when the call
  is over for its caller, which is after its running slot is free, so a recorder that counted a call in flight up
  to `ended` could state more calls in flight than the client has slots. The client tells `left` inside the slot's
  scope, once to every call that was told `started` (a call that got a slot and was cancelled before it was told
  `started` is told `left` alone or neither); the recorder counts a call in flight from `started` to `left`, and
  to `ended` only where `left` was lost.

- An end is one of three shapes: a size without a completed call and a code without a failure cannot be written.
  `ModelOutcome` is gone from `shared/` (nothing else there used it); `EmbeddingTelemetry.noop` stays, and
  `EmbeddingClient.make`, `guarded`, `resource` and `BoundEmbedding.client` keep their signatures.
- Placement, compared. (a) Marks whose times the *recorder* reads from its own clock: the clock is the recorder's
  constructor parameter, so every duration in a test is a controlled one. (b) Flat events with durations the
  *client* measured: a stateless trait, but the client needs a clock (a new parameter through three signatures,
  or the ambient `IO.monotonic`, which the suites of `shared/model-http` cannot control: no testkit is among the
  dependencies, `build.sbt:82-100` **[C]**). Ruled: (a), the shape of Chronicle's `ModelTelemetry` (`begin` gives
  a ticket, `finish` takes it, `ModelTelemetry.scala:116-117`).
- The form changed every implementation of the trait: `noop`, three fakes in suites of `shared/model-http`
  (`EmbeddingHttpTest`, `HttpEmbeddingServiceTest`, `contract/IndexingPreferenceGateTest`) and **one in a suite of
  Blabber** (`blabber/server/src/test/scala/blabber/storage/PostgresIndexingPreferenceSuite.scala`), the one
  change of part B outside `shared/`. The services pass `EmbeddingTelemetry.noop` and compile unchanged.
- `ModelRecorder` (shared, final) is what the services will pass. `recorder.embedding` is its `EmbeddingTelemetry`.
  For the annotation role it has an entry of its own, typed for that role, `recorder.annotation(purpose):
  IO[AnnotationCall]`, with the same three marks and the closed end `AnnotationCallEnd` (`Completed(usage)`, the
  prompt's and the completion's tokens together or none; `Cancelled`, `Failed(code)`): an annotation call has no texts to state, an embedding call no
  completion, and neither can be written for the other. Chronicle calls both (2.4).

### 2.3 The shared client (`EmbeddingClient.guarded`, `ModelHttp.scala:156-182`)

- The whole call, the first `guard.before` included, runs inside the bracket of its marks
  (`marks(purpose).bracketCase`): the release tells `ended` with the outcome the caller is told. Findings 1 to 3 go; a deadline is `Failed` with
  `model-timeout` always. `queued` (`:169`) and `started` (`:170`) stay where they are; the inner `finished` goes,
  and in its place, inside the slot's scope, a finalizer tells `left`.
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

`call`: one small object. `queued`: one read of the monotonic clock. `started`: one clock read, two atomic steps
(in flight, and its greatest of the minute) and the wait's two adds. `ended`: at most one clock read, at most a
dozen atomic adds, a lookup among eleven names. Every add goes into arrays allocated when the recorder was
made (`AtomicLongArray`); a duration's bucket is a binary search of 60 bounds. No lock, no wait, no allocation
that grows with the request, no store call, no log line. The recorder catches what its own marks throw (a clock
that throws or runs backwards, a number below zero, a mark after the end) and counts it (`faults`); its writer
logs the count when it rose (a fixed text and a number). A number that would add up beyond a `Long` stays at the
greatest one. A drain leaves out a reading whose number is beyond what a reading may hold, such a sum among them,
and counts it the same way: a missing number, never a wrong one, and never one that came round to a small number. So the degradation is
observable, and the client's guard (2.3) is the second line.

## 3. How it is stored

### 3.1 The reading and its key

A reading is `(series, value, total, buckets)`: a counter's `value` is the minute's increment, a gauge's the
reading, a histogram's the number of observations; `total` is a histogram's sum in microseconds, else 0; `buckets`
a histogram's counts, else empty. Each number is 0 to 2^40 (no sum of 30 days over a hundred writers leaves a
`Long`). The key is `(namespace, minute, writer, series)`: `minute` whole minutes since the epoch, UTC; `writer`
the recording process, 22 characters of base64url for 128 random bits, drawn where the process wires its recorder
and passed in (`ModelReadingsWriter.drawWriter`). A writer id names no host, address or account; no answer holds
it. Beside the minutes a store holds a row for each settled hour and series, `(namespace, hour, series)`, without a
writer (3.6): what the hour's minutes of all writers come to, each kind in its own way (section 4). And a row for
each adoption a process ran under, `(namespace, manifest id, the adoption's time)`: the minute and the four numbers
of the last reading of the index that was written under it. It is never expired and never settled: what the index
held under a model stays when the model is replaced, which is the answer's `earlier[].embedded` (the owner's third
point). A column of the ledger was rejected (the ledger is the shared class under Chronicle's own table too, and
the number is a reading of the index over time, not a fact of the adoption), and so were the hours' rows (kept 30
days: an adoption replaced earlier would lose its count).

### 3.2 The three stores

- **PostgreSQL** (step B2), the shared adapter's fifth migration (`Schema.v5`), three tables, through
  `PostgresModelReadings(tables, namespace)`, which has `on(c)` and `units(transactions)` and offers
  `definition(tables)`, as the ledger does:
  - `pony_retrieval_model_minutes(namespace, minute, writer, series, value, total, buckets bigint[])`, key
    `(namespace, minute, writer, series)`;
  - `pony_retrieval_model_hours(namespace, hour, series, value, greatest, minutes, total, buckets bigint[])`, key
    `(namespace, hour, series)`. Each number of an hour has a column of its own: `value` is a counter's sum, a
    histogram's observations, the last reading of a gauge of the store, the presence's seconds; `greatest` a
    gauge's greatest reading; `minutes` the presence's minutes; a column a kind does not use is 0 or empty, and a
    row that says otherwise fails its read;
  - `pony_retrieval_model_adoptions(namespace, id, adopted_at, minute, sources, embedded, pending, failed)`, key
    `(namespace, id, adopted_at)`.
  A read brings a range together in the database, in one statement of two parts (every series; the histograms'
  counts), and checks every row in the statement that reads it. One statement reads one state of the table at
  every isolation level, so every number of a `read`, of a `readHours` and of the hour a `settle` stores is of the
  same committed state (section 11: after the review of step B2). `settle` takes an advisory lock of two keys, looks for a row of
  the hour and inserts what a read of its sixty minutes as one point answers. A unit that only reads tightens the
  transaction's statement timeout to the deadline its caller gives (`ModelReadingsStore.read(deadline)`).
- **Chronicle** can use the shared store: it depends on `retrievalPostgres` (`build.sbt:326`) and keeps its ledger so
  (`EmbeddingLedger`, `EmbeddingIdentity.scala:35-38`, migration 037). Its own three tables from the shared definition
  (`PostgresModelReadings.definition`), in a migration of the mounting unit's, which takes whatever number is free when that unit
  is built (ruled: no number is written for it here), listed in `PostgresLifecycle.scala:176-177`. No table of its
  own design is needed. Its ClickHouse storage keeps no ledger (U6, ruling 7.2) and gets nothing.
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
  `EpochMaintenance.resource` takes its `sleep`, `EpochMaintenance.scala:25`), drains the recorder, asks the index
  probe (a constructor parameter too, `IndexProbe`: the four numbers or nothing; the shared index's is another
  unit's), and writes the minute that ended: all its readings in **one unit of work** (PostgreSQL: one `INSERT`,
  1.6 ms for 39 rows **[M]**; ClickHouse: one block). The drain takes each cell and sets it to zero in one atomic
  step: no call is lost or counted twice; one that ends during a drain may have its cells in two neighbouring
  minutes.
- **Several processes** (Chronicle's `serve` beside `serve-standby`, both of which build the whole graph,
  `Main.scala:39-44,136`, `ChroniclePlugin.scala:72-75` **[C]**; two servers on one store): each writes under its
  own writer id, so no key is shared and nothing is counted twice. A read adds counters and histograms over
  writers; adds the processes' `in_flight_max` of a minute (an upper bound of the service's peak, exact for one
  process); and takes the index's reading of one writer a minute (the first by id): a gauge of the store is never
  added. Each process probes the index.
- **A restart** is a new writer. A process that stops in order lets the unit of work it has in hand end (under the
  store's own bounds), then writes what waits, takes its partial minute and writes it, without asking the probe;
  `StopDeadline` (5 s) bounds what the stop writes so, and a minute that waits is not dropped for the partial one
  while the store takes it. One that is killed loses what its memory held: at most the minute in progress, and the
  backlog below if the store was down. What the recorder held is in the backlog from the
  moment it is drained, so a stop while the probe is asked loses nothing.
- **A store outage**: a minute that could not be written waits in memory, at most `MaxBacklogMinutes` (10), each at
  most 93 readings; the oldest is dropped for a newer one, counted, and logged with the number dropped (the failed
  write is logged by the store's code). A dropped minute has no `recorder/minute`: the gap is a gap. A unit whose
  outcome the store did not tell is written again; `conflict` then says the minute is stored (section 4). A
  `conflict` at a minute's first write (another process under the same writer id, which no draw gives) and an
  `invalid` are logged and the minute is let go: neither can succeed later.
- **The hours** (O1): the loop settles an hour once `SettleLateness` has passed after its end: 11 minutes, the
  backlog's bound and one interval, when every process whose clock went steadily has written its minutes of the
  hour or dropped them. Of its own minutes a loop knows it exactly: it settles no hour while a minute of that hour
  or of an earlier one waits in it, however far its clock stepped. At
  its start it settles the due hours from the first kept minute on (at most 72 calls, each a unit of work; an hour
  that is settled is left as it is). A settling that fails is logged and made again in the next pass.
- **The retention** (O2, O3): 3.5.
- **The adoption** (step B2): the loop is given the adoption of the manifest its process is bound to, as the
  ledger gave it at the start (`AdoptionKey`: the manifest's id and the adoption's time; absent for a service
  without an embedding block). In the unit of work of every minute that has a reading of the index it keeps that
  reading as the last one under the adoption (`recordIndex`: a later minute replaces an earlier one, never the
  reverse, so two processes under one adoption leave the later minute's). A process that is bound unverified, or
  holds, writes under its bound manifest's adoption all the same: the index it reads is the one built with it.
- **Clock.** Durations are of the monotonic clock; the minute is the wall clock's when the loop drains. A writer
  never writes a minute at or before the last one it wrote: after a step backwards it keeps accumulating (the cells
  are of fixed size) and writes when the clock has passed that minute, and that `recorder/minute` says how many
  seconds it covers. After a step forwards the minutes skipped are a gap. A loop that is woken before its boundary
  writes nothing and sleeps again.
- **The log** is a function the service gives (`report`): one line for each thing that went wrong, of fixed texts,
  fixed codes and numbers; a log that fails stops nothing. The loop also tells the recorder's `faults` when their
  number rose.
- **ClickHouse**: the unit goes through the process's one queue of writing units (`ClickHouseEngine.scala:15-16,92`):
  one small block a minute behind the service's own writes. With two processes on one store it can make one unit
  of the other fail `conflict-with-writer`, which a writer there repeats already (`IndexingWorker.scala:70-76`).
  Units that only read, searches among them, are not affected.

### 3.4 Rows and bytes

| | rows a minute | rows a day | bytes a day | 30 days |
|---|---:|---:|---:|---:|
| Upper bound of part A **[M]**: one Chronicle process, every minute busy in all four pairs | 39 | 56,160 | 20.3 MiB | 609 MiB |
| Another service, every minute busy in both purposes **[I]** | 21 | 30,240 | about 10 MiB | about 290 MiB |
| An idle service (the recorder's row and the index's four) **[I]** | 5 | 7,200 | about 2 MiB | about 57 MiB |

Measured in part A on PostgreSQL with a table of the minutes' columns, heap and primary key together: a scalar row
132 bytes and a histogram row of 36 counts 429 bytes in the heap, the primary key 37 % of the total. The other two
lines are computed from the measured row sizes. With the series added since (the third histogram was in those rows;
`ended_max` and the roles' two are scalars) the first line is 45 rows a minute, about 23 MiB a day.

Measured in step B2 on the built tables, at a bound no service reaches (section 9: every one of the 93 series in
every minute, written by two processes) **[M]**: 2 days of minutes are 535,680 rows, 97 MiB of heap and 95 MiB of
primary key (358 bytes a row together: the key's four columns are half of it); 30 days of hours are 66,960 rows,
11 MiB and 9 MiB. With the retention of 3.5 that is what the store of a service of two processes holds at most: about 212 MiB.
ClickHouse was not measured (the engine's own count, 512 bytes a row version and its text, `Rows.scala:45-48`, is
not what a compressed part takes).

### 3.5 Retention

Minutes are kept 2 days and hours 30 days (`ModelReadingsWriter.MinutesKeptDays`, `HoursKeptDays`; O2): nothing
reads a minute older than 24 hours once the long ranges read hours. Each bound is the start of the UTC day that
many days back, so it moves once a day. With 2 days of minutes the upper bound of 3.4 is about 41 MiB, and the
hours of 30 days 9 MiB.

- Where it runs (O3): in the shared writer loop, so that no service wires a retention. The loop expires when it
  starts and in the first pass after the day changed: one unit of work that calls `expireMinutes` and
  `expireHours` with the two bounds, at most `ExpiryStepsAPass` (20) such units a pass, and again in the passes
  that follow while the store says that more is left. An expiry that fails is logged and made again in the next
  pass.
- **PostgreSQL** (step B2): one `DELETE` of whole minutes, those before the bound among the first 60 minutes from
  the oldest stored one (hours: 24), so that no minute is ever half forgotten, and one look whether a row before
  the bound is left. An hour of minutes at section 9's bound (11,160 rows) takes 16 ms **[M]**; a day's expiry is
  24 such calls, 20 in the first pass and 4 in the next.
- **ClickHouse** (a later unit, O4): the engine deletes by writing a version (`Rows.scala:26-29`, `Units.scala:273`)
  into a table that keeps every version (`Tables.scala:18-31` **[C]**; the design's 2.2: "on ClickHouse nothing is
  collected at all"): removing a row frees no byte and adds a row version. The port's expiries are worded for a
  store that keeps a mark from which readings count instead: what a store frees is the store's.

### 3.6 What the measurement found against "one row per series and minute"

The reads of the answer (section 5), on the upper bound of 3.4, one statement for the scalars and one that unnests
the counts **[M]**: 1 hour 5 + 13 ms; 24 hours at 5 minutes 64 + 283 ms; **7 days at 1 hour 0.59 + 1.69 s; 30 days
at 4 hours 1.8 + 6.3 s** (7.0 s when repeated). A database under load and with a cold cache is slower. The two long
ranges are not affordable for a page that a person opens, and a statement of that length is what this unit must
not add beside a search. With rows of an hour (`…_model_hours`, `(namespace, hour, series)`, made from the stored
minutes of all writers by one statement an hour: 14 ms; 28,080 rows and 9 MiB for 30 days) the same two reads take
3 + 29 ms and 12 + 86 ms **[M]**. Ruled (O1): rows of an hour beside the minutes; the 7-day and 30-day ranges read
hours only and end at the last settled hour, the 1-hour and 24-hour ranges read minutes. The reads as built, at
the bound of step B2: section 9.

## 4. The port and its contract

In `shared/retrieval-core`, beside `ManifestLedger`: `ModelReadings.scala`, whose Scaladoc is the contract (it is
not repeated here). `ModelReadingsStore` (`unit`, and `read` for a unit that only reads) is beside
`ManifestLedgerStore` in `shared/model-http`. As built:

```scala
trait ModelHistory {                                              // what a unit that only reads may call
  def read(from: Long,until: Long,step: Int): List[Point]         // stored minutes, in points of `step` minutes
  def readHours(from: Long,until: Long,step: Int): List[Point]    // settled hours, in points of `step` hours
  def lastIndex(of: List[AdoptionKey]): List[AdoptionReading]     // the last reading of the index under each
}
trait ModelReadings extends ModelHistory {
  def record(writer: String,minute: Long,readings: List[Reading]): Unit   // all or none, of a writer's calls one after another; `invalid`; `conflict`
  def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit  // kept unless a later minute's is
  def settle(hour: Long): Unit                                    // the hour's rows from its minutes, once
  def expireMinutes(before: Long): Boolean                        // true: more is left, call again
  def expireHours(before: Long): Boolean
}
```

- A `Series` is a value of the closed set (`Series.all`) and can be got from nowhere else; a `Reading(series, value,
  total, buckets)` has the shape of its series' kind (`Reading.wellFormed`). `record` is `invalid` for a writer or a
  minute outside its form, no reading, a series given twice and a reading that is not well formed; `conflict` when
  the writer has that minute.
- What a point or an hour's row holds is an `Aggregate`, **each number in a place of its own**: `Count(sum)` of a
  counter; `Peak(greatest)` of a process's gauge (added over the writers of a minute, the greatest minute);
  `Level(last, greatest)` of the store's gauge (one writer's reading a minute, the first by id; never added);
  `Spread(observations, total, buckets)` of a histogram; `Covered(minutes, seconds)` of the presence. A point
  without a reading of a series has no `Point` of it: absent, never zero.
- `settle(hour)` makes the hour's rows from the stored minutes of every writer: exactly what `read` of its sixty
  minutes as one point answers. The first settling stands. **A minute recorded after its hour was settled is not
  in the hour**: it can happen only to a process that writes later than `SettleLateness` after the hour's end (a
  clock behind another's, or unwritten minutes of a process that was stopped for longer); the minute is stored and
  read as a minute, and what is lost is precision of a history, never anything a service works with.
- Two expiries, because minutes and hours are kept for different times (3.5). After one, no call answers from what
  was recorded before it and lies before its bound; whether the store frees it is the store's (O4).
- **What is stored is checked at every read**: a row the port did not write fails `read`, `readHours`, `lastIndex`
  or `settle` with an `IllegalStateException` ("retrieval invariant"), and is neither left out nor read as zero.
- **A read answers one state of the store** (after the review of step B2): every number of one `read`, and of
  one `readHours`, is of the same state, and `settle` stores of an hour what one state of its minutes held; a
  histogram's counts add up to its observations whatever another unit of work commits meanwhile. The memory store
  runs one unit of work at a time; the PostgreSQL store reads a range in one statement.
- **`record`'s "all or none"** is of a writer's calls made one after another: a writer is one loop of one process,
  and no store arbitrates two calls of one writer and minute that run at once.
- An adoption's reading (step B2): `recordIndex` keeps a reading of the index under an adoption unless one of that
  minute or of a later one is kept; `lastIndex` answers those of the adoptions asked for, at most 64; neither an
  expiry nor a settling touches them.
- A unit that only reads is given a deadline (`ModelReadingsStore.read(deadline)`): a store bounds the unit's
  statements by it where it has statements to bound.

The contract suite, `ModelReadingsContractTest` in `shared/model-http/src/test/…/contract`, is run by a class for
the memory store there (`MemoryModelReadingsContractTest`); step B2 adds PostgreSQL on the adapter's tables and on
tables of the caller's own (Chronicle's case, as `PostgresManifestLedgerOwnTableContractTest`), and a later unit
ClickHouse. A leg gives a `ReadingsBackend`: a store of a namespace over its durable rows, how many minutes or
hours one expiry forgets there, and a way to put a row into the store that the port did not write. Negative cases
first:

1. Each malformed reading, writer and minute, no reading and a series given twice is `invalid` and nothing is
   stored. (A series outside the set cannot be given: there is no such value.)
2. A row the port did not write (planted by the leg in its store's terms: another name; a negative number; counts
   on a counter; more counts than bounds) fails the read that meets it and the settling of its hour; a read of a
   range without it succeeds.
3. A minute written twice by one writer: `conflict`; the first readings stand; nothing is added.
4. Two writers, one minute: both stored; a read adds the counters, the histograms' counts and the processes'
   gauge, takes the store's gauge once, and counts the presence once with its longest cover.
5. Units that record at the same time, of two writers and of one: every minute is stored once; a unit succeeds,
   is a `conflict`, or fails by the store (`conflict-with-writer`).
6. A gap: minutes without a row have no point of any series, the presence among them; the points around them are
   unchanged.
7. Minutes recorded in falling order read as the same minutes in rising order; points of several minutes.
8. `read`: the bounds of the range, a step that does not divide it, too many points; the greatest numbers within
   their bounds come back as given.
9. A unit that throws after `record` leaves nothing; namespaces do not see each other; another store object over
   the same rows reads what the first wrote.
10. `settle`: an hour's rows are what a read of its sixty minutes as one point answers.
11. The first settling stands; a later minute is not in the hour; an hour without a minute gets no row.
12. `readHours`: how hours come together, each kind in its own way; an unsettled hour gives nothing.
13. `expireMinutes(b)`: minute `b − 1` is gone and minute `b` is there; while it answers true a further call
    forgets more; the hours and a neighbouring namespace keep everything; a second call changes nothing.
14. `expireHours(b)` likewise, and the minutes keep everything.
15. `recordIndex`: the latest minute's reading stays, whatever the order of the writes; one of the same minute
    changes nothing; a unit that throws leaves none.
16. `lastIndex`: another adoption's and another namespace's readings are not read; a manifest adopted anew is
    another adoption; an adoption nothing was written under has none.
17. Keys, minutes and states outside their bounds, a key asked twice and too many keys are `invalid`.
18. Neither an expiry nor a settling touches the adoptions' readings.
19. A reading of the index under an adoption that the port did not write fails the read that meets it.

## 5. The answer

Shared code, `ModelsPlane` in `shared/model-http` (http4s, a settings object and a partial function of routes, as
the account plane, `AccountPlane.scala:18-40,201` **[C]**), as built in step B2. Its Scaladoc and the module's
README state the answer member by member; this section keeps what was decided and why.

- **Inputs, each of a named type** (ruled): the readings' store; `ModelsBinding`, the binding's facts (the bound
  manifest, its source, `IO[IdentityState]`, and `rebuilding: IO[Boolean]`), None for a service without an
  embedding block; `AdoptionHistory`, the service's read of its ledger in a unit of its own that only reads (on
  ClickHouse a `ManifestLedgerStore.unit` would wait in the writers' queue,
  `ClickHouseManifestLedger.scala:77-79`); `AnnotationModel` (Chronicle's declared one); a clock; and
  `ModelsPlaneSettings`, the mounting service's `authorized`, `respond`, `refused` and `report`. `authorized` runs
  first and is not decided here: its failure is the request's outcome, and nothing was read.
- **Two resources** (O11), both `GET`, no query, `Cache-Control: no-store`: `/api/models/v1` (the models in use: one
  read of the ledger, one of the readings) and `/api/models/v1/history/<range>`, `<range>` one of `1h`, `24h`,
  `7d`, `30d`: 60 points of a minute, 288 of 5 minutes, 168 of an hour, 180 of 4 hours.
- **The prefixes are given as texts** (ruled), as the manifest states them; every text of a manifest reaches the
  answer through the JSON writer, and a case holds that hostile texts decode to exactly themselves.
- **The hold and a missing block are states of an answer of status 200**: `identity.state` is `declared`,
  `verified`, `unverified` or `changed` (with the reported manifest beside the bound one); `embedding: null`.
- **`adopted`** is the ledger's last adoption, whatever this process is bound to: another process's start may
  have adopted since (`EmbeddingService.scala:221-226`); both ids are given, neither is hidden.
- **`earlier`**: the adoptions before that one, the newest first, at most 20, each `{manifest, source, from,
  until}`; `embedded` and `at` where the readings hold a reading of the index under that adoption (3.1), absent
  where they hold none (an adoption made before this was recorded); `earlierTruncated: true` where the ledger
  holds more. The current adoption's count is the live `index` member.
- **`rebuilding`** (the view's A3): present and `true` while the mounting service says so; the plane derives
  nothing for it. The three services of the shared index pass a constant false; Chronicle's comes from the unit
  that performs a change.
- **`index`**: the last stored reading among the last 60 minutes, with its minute, or null. The plane never
  probes. For the services of the shared index `failed` is "returned by a failed attempt and waiting for its
  retry" (O9); what a source is, is the service's probe's (O10).
- **The shape of a range** (the view's A6): `from` and `until` are whole multiples of `stepSeconds` since the
  epoch, `until` excluded, and the last point is the step that holds the answer's time: it may be partly
  recorded, and `covered` says how many of its minutes are. `1h` and `24h` read minutes; `7d` and `30d` read
  settled hours only, so their newest points are not covered until their hours are settled (O1).
- **`calls`**: an entry for each pair that has a reading in the range, and one `all` for a role of which two
  have: counters, `failed` by the names that occur, `inFlightMax` (a pair's only: the pairs' peaks were not at one
  moment), and `wait`, `request`, `total` (O6) each with `count`, `p50`, `p95`, `p99`; `range`, the same once for
  the whole range. A number is null in a gap and 0 where the point was recorded and nothing was counted.
- **`range.busiest`** (the view's A2): the most calls that ended in one minute, `{calls, from, seconds}`, of
  several the latest, null without one (a stored reading of 0 is none: only a row above 0 counts); read from
  `ended_max`, and for `all` from the role's own series. On `24h` and `30d` a point is several rows, and the row
  is found by a second read of the winning point inside the same unit of work: a read of its own, so where another
  process's minute was committed between the two, the row is of the later state. On the ranges read from hours
  the place is the hour (`seconds` 3600).
- **`marks`** (the view's A5): the adoptions inside the range that replaced another, the oldest first. The plane
  reads the ledger once, for 22 adoptions; an adoption is a mark when an older one came back behind it, so the
  ledger's first is none.
- **Percentiles** (1.3): the nearest rank in the added counts, placed linearly inside its bucket.
- **Bounds**: at most 288 points, six entries and the arrays of an entry; `MaxAnswerBytes` (2 MiB) bounds the
  numbers of an answer and the texts of its manifests (which the manifest's format bounds), held by a case on the
  largest answer, which also fits were every number the greatest a `Long` holds; the annotation model's three
  texts are a service's configuration and add their own length, which nothing checks. Each resource reads the
  readings in one unit of work that only reads, each statement of which the store bounds by `ReadDeadline` (5 s):
  a deadline of a statement, not of an answer.
- **A manifest's texts** (model, revision, the two prefixes, the details), of the bound manifest and of a reported
  one, are given to every reader of the answer as the service states them: whoever writes a manifest puts nothing
  private into it (no address, no path, no credential).
- **Errors**, fixed codes through `refused`: anything else under `/api/models/` is `not-found`; a query string
  `invalid`; a store that fails or runs out of its deadline `unavailable`; anything else that fails an answer
  (a stored row that fails its read among it) `internal`, with one fixed line for the log.
- **Never in an answer**: an address, a credential or its file, an owner, an account, a text of a request or of an
  answer, a vector, a failure's detail, a writer id. **Not in version 1** (the view's A1, A4): during a hold, the
  times of the last check and of the last match; a time since which the annotation model is in use.
- **Example answers** (the view's A7): `shared/model-http/src/test/resources/models-answer-examples.json` holds
  the exact answers of twenty-two named cases; a case of the plane's suite builds each on each store and compares it
  byte for byte in canonical printing. The names are a contract with the view's unit.

## 6. What each service must do (V3 to V6), and what this unit holds

In this unit, under `shared/` but for the one fake of 2.2 and the two lines of Blabber's tests that pin the
adapter's migrations (section 11): the telemetry form as ruled and the client's change;
`ModelRecorder` and the writer loop; the port with its memory store (step B1); the PostgreSQL store, the adapter's
migration and the plane (step B2); their suites. Nothing is wired and no route is mounted. The ClickHouse store
(O4) and the shared index's probe (O9) are units of their own. No service wires a retention or a settling: the
writer loop keeps both (3.3, 3.5).

Every mounting unit gives: the recorder where its clients are made; the writer loop with a drawn writer id, the
adoption its start made or read (`AdoptionKey.of`) and its probe; the readings' store
(`PostgresModelReadings(tables, namespace).units(transactions)`); and the plane with `ModelsBinding.of(bound,
rebuilding)`, an `AdoptionHistory` over its ledger, and its settings.

- **Chronicle (V3).** `Models.scala` (the marks and sizes of 2.4); `ChroniclePlugin.scala` (the recorder with a
  writer id, the writer loop as a lifecycle beside `EpochMaintenance`, in both serve modes); a migration of the
  three tables and its line in `PostgresLifecycle.scala`, `native-image.properties`; the probe's statement (1.4)
  and the readings on a lane that does not wait behind maintenance (`Database.scala:41-43`); a read of the
  ledger's history; `rebuilding` from the unit that performs a change; `Http.scala:177` (the route, with its
  authorization).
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
case asserts the production values (`ModelReadingsWriter.Interval` one minute, a backlog of 10 minutes, the
settling 11 minutes after an hour's end, the two deadlines of 5 s, minutes kept 2 days and hours 30).

| Requirement | Suite | The case that fails without it |
|---|---|---|
| every call ends once, wherever it ends (2.1: 1, 2) | `EmbeddingHttpTest` | a call cancelled in the queue, one that meets a full queue, one held, one beyond a bound: `ended` once each, with its code |
| a deadline is `model-timeout` (2.1: 3) | `EmbeddingHttpTest` | a server that holds its answer past the deadline: `Failed`, `model-timeout`, never `Cancelled` |
| a telemetry that fails fails nothing (2.3) | `EmbeddingHttpTest` | a telemetry whose every mark and whose `call` throw: the vectors are returned |
| sizes and tokens (2.3) | `EmbeddingHttpTest` | a batch with multi-byte texts and a prefix; an answer with `usage`, without it, with a fraction |
| durations are the recorder's clock; the bounds (1.3) | `ModelRecorderTest` | a wait, a request and their total of set lengths land in their buckets; a value on a bound; one beyond the last |
| the closed names (1.2) | `ModelRecorderTest` | each code is its name; an unknown code and a plain exception are `other`; no reading holds the code's text |
| no call lost or twice at a drain (3.3) | `ModelRecorderTest` | calls that end on many fibers across repeated drains: the drained sums are the calls made |
| in flight (1.1) | `ModelRecorderTest` | three slots held and released: the minute's greatest is 3, the next minute's starts at what is held |
| once a minute, one unit (3.3) | `ModelReadingsWriterTest` | no write before the boundary of the controlled clock, one unit at it, all readings in that unit |
| outage: bounded, dropped, a gap (3.3) | `ModelReadingsWriterTest` | a store that fails for 12 minutes: 10 kept, 2 dropped and counted; after it the 10 are stored and the 2 are not |
| an unknown outcome is not written twice (3.3, 4) | `ModelReadingsWriterTest` | a store that commits and then fails: the next pass meets `conflict` and drops the minute |
| clock backwards and forwards (3.3) | `ModelReadingsWriterTest` | a step back: no row at or before the last minute, the readings in the next later one; a step forward: a gap |
| a probe that fails writes no zero (1.4) | `ModelReadingsWriterTest` | a failing and a late probe: the minute has its call readings and no `index/` reading |
| hours are settled when due, and at a start (3.3) | `ModelReadingsWriterTest` | not at ten minutes after the hour's end, at eleven; a start settles the due hours of the kept minutes and those alone; a failed settling is made again |
| the retention (3.5) | `ModelReadingsWriterTest` | a start forgets exactly what is before the two bounds, twenty calls a pass, the rest in later passes; then nothing until the day changes; a failed expiry is made again |
| an orderly stop loses nothing (3.3) | `ModelReadingsWriterTest` | a loop cancelled in a minute, and one cancelled while it asks its probe: what the recorder held is stored; a store that does not answer is given up after the stop's deadline, not before |
| the port (4) | `ModelReadingsContractTest`, each store | the fourteen cases of section 4 |
| the migration (3.2) | `PostgresModelReadingsContractTest` | the offered definition is, letter for letter, the fifth migration's text; a database of four migrations gains the three tables and keeps its rows; the digest of the text as a literal (`PostgresManifestLedgerContractTest`) |
| retention's bound (3.5) | the contract, and the PostgreSQL suite | a hundred and fifty old minutes: three calls, of sixty, sixty and thirty; fifty old hours likewise by twenty-four |
| the store's rows and statements (3.2) | `PostgresModelReadingsContractTest` | the rows as stored, column by column; a row of an hour the store did not write, thirteen kinds; what is `invalid` is refused before any statement; two settlings of one hour; a record met by the key; the statement timeout of a read, and a read cancelled when its deadline has passed and not before |
| the store is the port (4) | `PostgresModelReadingsContractTest`, `PostgresModelReadingsOwnTablesContractTest` | the nineteen cases of section 4 on the adapter's tables and on three tables of the caller's own |
| the answer's states (5) | `ModelsPlaneContract`, each store | no block; the four states of the identity; an adoption of another id than the binding's; an index not read; `rebuilding` |
| the texts of a manifest (5) | `ModelsPlaneContract` | a manifest of hostile texts: the body is valid JSON without a raw control character and decodes to exactly those texts |
| earlier adoptions (5) | `ModelsPlaneContract` | A, B, A: each adoption its own count, one without a row; twenty-one adoptions and twenty-two; one key twice |
| the shape of a range (5) | `ModelsPlaneContract` | five times of day and four ranges: multiples of the step, the last point holds the time; minutes against settled hours; a partly recorded last point |
| numbers, gaps and roles (5) | `ModelsPlaneContract` | a recorded point without a call is 0 and a gap null; the members of an entry by its role; the range's sums; the index's arrays |
| percentiles (1.3, 5) | `ModelsPlaneContract` | known counts: `p50`, `p95`, `p99` of a point, of `all` (added first) and of the range; a point without an observation is `null` |
| the busiest minute (5) | `ModelsPlaneContract` | the purposes' busiest minutes differ and that of both is neither the greater nor the sum; the latest of two; a day's and a month's second read; none |
| marks (5) | `ModelsPlaneContract` | the first adoption is no mark; the bounds of a range; thirty adoptions |
| refusals (5) | `ModelsPlaneContract` | `authorized` refusing before any read; other paths and methods; a query; a store that fails; anything else, with its line; a planted row; `no-store` on each |
| nothing forbidden in an answer (5) | `ModelsPlaneContract` | a writer's id, a namespace, a failure's text and a code that is none of the fixed ones are in no body and no line |
| the bound of an answer (5) | `ModelsPlaneBoundsTest` | every series at the greatest number, two processes, every minute of a day: within `MaxAnswerBytes`, also with every number at nineteen digits |
| one state (4; after the review of step B2) | `PostgresModelReadingsContractTest` | another writer's minute is committed while a range is being read, and while an hour is being settled (a connection of the test tree that runs the commit when the store's first statement over the range is closed): the read's histogram is of the state before, and the hours are read after the settling |
| no busiest row without an ended call (5; after the review) | `ModelsPlaneContract`, each store | a stored `ended_max` of 0 alone, of the purposes together, and beside a purpose without the series: null in every range; beside a minute in which calls ended, that minute |
| the example answers (5) | `ModelsPlaneContract`, each store | each of the twenty-two named answers, byte for byte against the file; the file's names and form |

## 8. Open, for the coordinator

Every point below is ruled: section 11 has each ruling in one line. The points stand as they were put in part A.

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
  until the owner confirms that sentence. (The owner confirmed it: three histograms, 1.1.)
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

### 9.1 The built store (step B2)

A PostgreSQL 18.7 of the same development shell, in a directory of `mktemp` (256 MB of shared buffers, no parallel
workers, `work_mem` at its default of 4 MB), stopped and deleted afterwards. One namespace on the adapter's tables
as migration 5 creates them, at a bound no service reaches: **every one of the 93 series in every minute, by two
writers, for 2 days** (535,680 rows; 12 of each 93 are histograms of 36 counts), written through the store as the
writer loop writes them (a unit a minute and writer); **30 days of hours** (66,960 rows), the last 48 settled by
the store from those minutes and the 28 days before copied from them. Times are of the store's own calls (JDBC and
the assembly of the points included), seven runs each, the median with the least and the most; the plans are
`auto_explain`'s of the same calls. The host's load average was 17 to 30: the times are of the order to expect on a
busy host, not a bound. The whole measurement was run twice; these are the second run's, of the statements as
committed.

| Call | Time | Plan |
|---|---|---|
| a minute's write: `record` of 93 readings and `recordIndex` | 0.85 ms (95th of 200: 1.3); 7.5 ms as a transaction with a connection of its own (95th of 5,760: 9.7; most: 36) | a look by the primary key; one `INSERT` of 93 rows; one upsert |
| `settle` of an hour (11,160 minute rows) | 78 ms (most: 104) | the read of 60 minutes as one point, one `INSERT` of 93 rows |
| `history/1h` (60 points of a minute) | 89 ms (87 to 99) | bitmap scan of the primary key, 10,974 rows; sorts in memory; statements 34 and 39 ms |
| `history/24h` (288 points of 5 minutes) | **1.64 s** (1.61 to 1.67) | sequential scan (267,282 of the table's rows are in the range); both sorts on disk (38 MB, 12 MB); 34,488 rows of counts opened into 1.24 million, their aggregate in five batches on disk (58 MB); statements 0.79 and 0.77 s |
| `history/7d` (168 points of an hour) | 203 ms (183 to 255) | sequential scan of the hours, 15,531 rows; sort in memory; statements 52 and 83 ms |
| `history/30d` (180 points of 4 hours) | 443 ms (415 to 461) | sequential scan of all hours, 66,774 rows; sort on disk (10 MB); statements 165 and 206 ms |
| the summary's read (60 minutes one by one; 20 adoptions' readings) | 97 ms (90 to 107) | as `history/1h`; the adoptions by their key |
| the second read for a busiest minute (5 minutes one by one) | 12 ms | by the primary key |
| `expireMinutes`, an hour of minutes (11,160 rows) | 16 ms | by the primary key |

**Against the deadline of 5 s**: every read meets it. The slowest is `history/24h`, 1.6 s at this bound on this
host (1.9 s in the first run, under more load), a third of the deadline; it is also the range a view is likely to
open first. Its cost is the rows in the range (a day is half of what is kept) and the histograms' counts, and both
statements leave their work memory. A service writes a quarter to an eighth of these rows (3.4); the read was not
measured at that size. One thing was done to make it cheaper, between the two runs: the statement of the counts
opens only the rows that have counts (its scan gives 34,488 rows where it gave 267,282; the statement took 0.91 s
before and 0.77 s after). Nothing else was tried: a table of five-minute rows, or counts kept as columns, would be
another design.

### 9.2 A range in one statement (after the review of step B2)

The review found that a range was read in two statements, the series and the histograms' counts, so that at read
committed another writer's commit between them gave a histogram whose counts did not add up to its observations,
and `settle` stored such an hour, which the hours' read then refused. Reproduced first, on PostgreSQL, by a
connection of the test tree that commits another writer's minute when the store's first statement over the range
is closed: the read answered `Spread(observations = 1, total = 400, buckets = (0, 0, 2))`, and after the settling
`readHours` failed with "retrieval invariant: an hour's row of model readings is not of its series' kind or outside
its bounds".

Corrected by what a statement is: the two became the two parts of one (`UNION ALL`), which reads one state of the
table at every isolation level and whoever began the transaction. Nothing new is waited for: a read takes no lock
that a writer, a settling or an expiry waits for, and a settling waits for another settling of its namespace as
before. A transaction of repeatable read was not taken: the store does not begin its transactions, PostgreSQL
refuses a change of the isolation level once a transaction has made a query, and the shared transaction engine's
transactions within a deadline begin with one (`JdbcTransactionEngine.limit`) and refuse the change on their
connection (`GuardedConnection`); and a settling that waited for its lock would have taken its snapshot before the
wait, and would fail by the hours' key where it now writes nothing. The plane's second read for a busiest row
stays a read of its own (section 5).

Measured again on a cluster filled as in 9.1 (the same bound of rows, seven runs each; load average 33 to 44),
the statements before the correction and then after it, twice **[M]**:

| Call | Before (two statements) | After (one statement), two runs |
|---|---|---|
| `settle` of an hour | 88 ms | 97 ms, 53 ms |
| `history/1h` | 124 ms | 130 ms, 102 ms |
| `history/24h` | 1.85 s (1.73 to 2.58) | 1.98 s (1.90 to 2.19), 1.69 s (1.62 to 2.00) |
| `history/7d` | 183 ms | 241 ms, 206 ms |
| `history/30d` | 446 ms | 468 ms, 436 ms |
| the summary's read | 92 ms | 110 ms, 100 ms |

The plan of the one statement is the two former plans under an `Append`. In the database the 24-hour read took
1.71 s before (the two statements together) and 1.85 s and 1.59 s after: the runs differ from each other by more
than the correction changed, so the 24-hour read is not shown to be slower or faster. The 7-day read is slower in
both runs, by 23 to 58 ms (in the database 139 ms before, 150 ms after): the rows of the counts now come with the
empty columns of the other part.

### 9.3 The shared index's probe (unit VP)

A namespace of **100,000 sources** on each store: nine of ten published at their head under the profile; of the
others one in twenty returned by a failed attempt, one in twenty running, the rest queued; one source in fifty
expired at the probe's instant; a thousand owners, a source each in turn, one owner in ten with indexing off. Both
stores told the same numbers: 98,000 sources, 88,000 embedded, 9,500 pending and 500 failed without account
control; 88,000, 78,000, 9,500 and 500 with it. Seven probes each, the median with the least and the most; load
average 37 to 65, so the times are of the order to expect on a busy host **[M]**.

| Store | Without account control | Account-controlled | What it reads |
|---|---|---|---|
| PostgreSQL 18.7 (rows written by SQL; 256 MB of shared buffers, no parallel workers) | 207 ms (179 to 241) | 589 ms (580 to 736) | sequential scans of the three tables (9,611 buffers), two hash joins; with account control the rows are kept as a CTE, 980 distinct sets of owners are asked of the preferences (37 µs each) and joined back |
| ClickHouse 26.10 (rows written as the index writes them, with the versions a projection, a claim, an acceptance and a publication leave) | 358 ms (324 to 534) | 376 ms (326 to 423) | an opening read and one statement: 599,821 rows of `control` (599,922 with the preferences), 173 MB as the server counts them |

**Measured again after the review's correction** (the sources are counted whatever profile they were last
projected for; a job decides where it is of the profile), on namespaces filled the same way, where both forms do
the same work, twice. At a load average of about 50, as the first measurement had: PostgreSQL 236 ms (199 to 318)
without account control and 652 ms (607 to 928) with it, where the earlier statement took 207 ms and 589 ms;
ClickHouse 387 ms (337 to 478) and 382 ms (347 to 615), where it took 358 ms and 376 ms; the same rows read and
the same four numbers. At a load of 92 to 125: PostgreSQL 366 ms and 1,231 ms, ClickHouse 449 ms and 578 ms. The
corrected statements are a tenth slower in these runs, which is within what the runs differ by.

Affordable each minute on both: a probe is under a fiftieth of its minute. Two bounds were found. On PostgreSQL
the account-controlled probe costs with the distinct sets of owners: with as many owners as sources (100,000, a
source each) it took **5.1 s** in both measurements (4.6 to 6.0), which is beyond the loop's deadline, where the same sources of a
thousand owners took 0.6 s; a probe that runs out is a gap in the chart and a line in the log each minute, never
a number. The cost follows the distinct sets of owners, which can be more than the accounts. The review's other
statement (the service's preferences read once and joined to the unnested sets) gave equal counts and fewer
buffer reads with mixed times, and was not taken. And
the deadline is kept by the server: made with a deadline of 50 ms and of 10 ms, the ClickHouse probe of this
namespace failed `unit-too-long` after 115 ms and 27 ms.

## 10. Not established

- On ClickHouse only the index's probe was run (9.3). Of a readings' store there: the cost of its minute's unit and of its reads, the bytes a row
  takes in a part, and that its server adds arrays of unequal length element by element (the read would use
  `sumForEach`) are unmeasured.
- The real sizes: Chronicle's tables are wider than the scratch ones; Manure's and Blabber's numbers of sources
  were not read. What `ch_generations.passage_count` counts (`Database.scala:891`) against the rows search serves.
- Whether the served vLLM reports `usage` for an embedding answer: not observed.
- Whether Haystack, Manure or Blabber run two serving processes on one store anywhere; the design holds for any
  number.
- The account plane's contract suite was read at its head only. No test and no build was run for part A of this
  note.
- Step B2: the reads at the size of a real service, and under a service's own connection limits and concurrent
  searches; the statements on a PostgreSQL whose database has another collation than `C` (the order of writers is
  stated by `COLLATE "C"`, and the suites' database is of that collation anyway); Blabber's native-image test
  (`blabber/server/tests-native/server.test.mjs`), whose pinned list of the adapter's migrations was changed and
  not run.

## 11. Rulings

The coordinator's rulings on this note (2026-12-05), with the owner's answer to Q428 ("Build it as shown") where it
decided or changed one. "B1" and "B2": the step of part B that builds it.

- **O1**: (b), rows of an hour beside the minutes; the 7-day and 30-day ranges read hours only and end at the last settled hour; `settle(hour)` is idempotent and made by the writer loop, each number of a row in a place of its own (B1; PostgreSQL B2).
- **O2**: minutes are kept 2 days and hours 30 days, two named constants, each bound the start of the UTC day that many days back (B1).
- **O3**: (b), the shared writer loop expires, at its start and after a write when a day's bound has moved, in bounded steps that go on in later passes; no service wires a retention (B1).
- **O4**: the ClickHouse store is a unit of its own; the port's expiries are worded so that a store may answer them by a mark from which readings count (B1, the wording).
- **O5**: (a), marks of a call, in the form of 2.2 (B1).
- **O6**: ruled as two histograms, then changed by the owner's answer: three, `wait`, `request` and `total` (from admission to the end, of completed calls), which the plane answers each with `count`, `p50`, `p95`, `p99` (B1; the answer B2).
- **O7**: as written: a call refused before a slot is a failed call with its code (B1).
- **O8**: both purposes of the annotation role (B1).
- **O9**: the shared index's probe is a unit of its own; the writer loop takes a probe as a constructor parameter; for the three services `failed` means "returned by a failed attempt and waiting for its retry", which the plane's comment says (B1; the comment B2).
- **O10**: the four `index/` series are of whole sources for every service, and what a service counts as a source is its probe's, the mounting unit's (ruled as sessions for Chronicle in version 1; after the owner's answer, the pieces it embeds).
- **O11**: two resources (B2).
- **O12**: each of the owner's three points in one place, and the owner decided them: the figures are of the whole service, with no owner in any key (as built); every signed-in user may read, which is the mounting units' wiring of the plane's `authorized`; `earlier[].embedded` is a number where the readings hold one for that adoption and absent where they hold none (the ledger does not change: see "The count of an adoption" below; B2).
- **The prefixes**: the answer gives the two prefixes as texts, as the manifest states them, and a case of the plane's suite proves the JSON with texts that need escaping (B2).
- **Named types** for the plane's inputs: no tuple and no bare function where a small type says what it is (B2).
- **The telemetry interface**: the form of 2.2, an end of one of three shapes; `ModelOutcome` leaves `shared/`; `noop` and the client's signatures stay; the recorder's entry for the annotation role has a closed end in the same manner (B1). Amended after the review of B1: one more mark, `left`, told inside the running slot's scope, so that the calls in flight never exceed the client's slots.
- **Migration numbers**: the shared adapter's fifth migration holds the tables (three, with the adoptions'); no number is written for Chronicle's own tables, which are the mounting unit's (B2). Forced by it outside `shared/`, as ruled: the two places of Blabber that pin the adapter's migrations as "1,2,3,4" (`PostgresSearchSuite`, `tests-native/server.test.mjs`).
- **The count of an adoption** (after the owner's answer; it replaces the change of the ledger's port): the readings' store keeps one row an adoption with the last reading of the index written under it; the writer loop takes its adoption as a parameter of a named type; the plane gives `earlier[].embedded` and `earlier[].at` (B2).
- **From the view's design** (unit V2, seven points): `ended_max`, a series a pair, and `range.busiest`; `embedding.rebuilding`, an input of the plane; `marks` are the adoptions that replaced another; the shapes of `from`, `until`, the last point and `earlierTruncated`; two things named as not given in version 1; the example answers in one file that both suites read; nothing else of the view changes the answer (B2).
- **`busiest` of `all`**: two more series, one a role (`embedding/all/ended_max`, `annotation/all/ended_max`), written by the recorder as the sum of the role's pairs of the minute, because a highest value of sums cannot be derived from the pairs' highest values (B2).
- **Confirmed of step B1**: the recorder's entry for annotation calls with a closed end of its own; two expiries; the reads as a separate `ModelHistory`; `SettleLateness` 11 minutes, `StopDeadline` 5 s, `ExpiryStepsAPass` 20.
- **A completed annotation call's usage is both numbers or nothing** (after the review of the view's annotation page): `AnnotationCallEnd.Completed(usage: Option[TokenUsage])`, so a call is in `usage_calls` exactly when its input and its output tokens are in the sums; a caller whose provider reported one of the two passes none. The counters of one call are still added one after another, so a call that ends while a drain runs can have them in two minutes.
- **The shared index's probe (unit VP)**: beside each store and not in the port, because the port has doubles in Haystack's test tree; one call on each store's class, `indexState`, which answers `IndexState` for an instant (in the store's unit of work), and the `IndexProbe` over it (`IndexProbe.memory`, `PostgresRetrieval.probe`, `ClickHouseRetrieval.probe`); `sources` are the records the index is to hold (eligible, not expired at the probe's instant, allowed by each owner under account control, whatever model they were last prepared for: amended after the unit's review, which found that a record not projected again since the profile changed waits and is not absent), so `sources − embedded` is a semantic query's `pending` for a reader of every record, and not every record of a service is a source; the clock is a parameter without a default; the store ends the probe's statement at the deadline the probe is made with; a store's probe needs an index with a profile and answers numbers or fails.
- **After the review of step B2** (second family; six findings, two corrected in code, three in texts, one the coordinator's own): a read and a settling each see one state of the store, a range in one statement (9.2); `busiest` is null unless a row has a value above 0; `record`'s "all or none" is of a writer's calls made one after another, and no store arbitrates two calls of one writer that run at once; every text of a manifest is given to every reader as the service states it, and whoever writes a manifest puts nothing private into it; `MaxAnswerBytes` bounds the numbers of an answer and its manifests' texts, and the annotation model's texts add their own length; the read's deadline is of each statement, not of an answer; the examples keep their public model names. Two examples were added for the view's unit: `summary/no-embedding-annotation` and `summary/adopted-none`; and a third for its page of the annotation model, `history/24h-annotation-usage-partial` (completed calls that reported no tokens).
- **After the reviews of step B1**: the mark `left`; the recorder's numbers saturate; the stop writes what waits first; no hour is settled while a minute of it waits in the loop; the probe is asked inside the loop's guard; the two cases of a call's deadline hold in every schedule.

# Ports for a second store (slice S2-P): what changed and what was checked

Record of slice S2-P of `docs/drafts/20261130-1135-storage-ports-plan.md`, branch `agent/ports-for-second-store`,
2026-11-30. It adopts, for the shared retrieval port, the shared account port and Haystack's own ports, the port
changes that `docs/drafts/20261130-1730-clickhouse-storage-design.md` asks for in its section 6 (owner decision Q261).
That section's last column and its 6.2 say what was adopted row by row; this file gives the sentences themselves, what
was read in the PostgreSQL code before each was written, and the evidence.

Rule of the slice: a port sentence may become weaker than what PostgreSQL gives and never stronger; PostgreSQL's SQL,
transactions, log lines and answers do not change, except for the bound of `EpochSeconds`.

## 1. The failure vocabulary

`ponygirls.storage.StorageFailure(failureClass: StorageFailureClass, origin: Option[Throwable])` in
`shared/service-runtime` (`src/main/scala/ponygirls/storage/StorageFailure.scala`). The module was chosen from the
dependency graph: `model-http` (where `RetrievalStore` is), `service-auth`, `retrieval-postgres` and all four services
depend on `service-runtime` and on no other common module; `retrieval-core` depends on nothing and names the codes in
words. The package holds no JDBC or PostgreSQL name. Nothing wildcard-imports `ponygirls.runtime` or
`ponygirls.storage`, so Chronicle's own `chronicle.StorageFailure` is not shadowed.

| Class | Code | Nothing of the unit exists | May be run again as it is |
|---|---|---|---|
| `OutcomeUnknown` | `outcome-unknown` | not known: the whole unit, or nothing | only what the store recognises as the same unit |
| `ConflictWithWriter` | `conflict-with-writer` | yes | yes |
| `UnitTooLong` | `unit-too-long` | yes | it fails again |
| `UnitTooLarge` | `unit-too-large` | yes | it fails again |

A failure of a store without a class is to be taken as an unknown outcome. The PostgreSQL adapters classify nothing:
they fail with `JdbcFailure` and `RuntimeFailure` as before. `RetrievalStore.failureCode` (both stores) and
`StartFailure.classify` know the codes.

**How a store failure is handled**: before the slice (read in the code, then pinned by cases that fail the same
operation with `JdbcFailure("database-unavailable", 08006)`, `RuntimeFailure("admission-timeout")` and each class), and
what the slice does for the four classes.

| Caller | A failure of the store, before the slice | The four classes, after the slice |
|---|---|---|
| Haystack's item routes (`Http.failure`) | `503` with the failure `unavailable`; no `Retry-After` | the same |
| Haystack's account plane (shared `AccountPlane`, `retryAfterOn503`) | `503 unavailable` with `Retry-After: 5`; no session cookie | the same |
| Haystack's MCP tools (`Mcp.toolFailure`) | a tool result with `isError` and code `unavailable` | the same |
| `ItemService.put` | raises it; no change is notified. A replay is never notified either, so a commit that took effect behind a lost answer notifies nobody | the same |
| `AccountService` / `DeclarativeAccountService` | raises it. A reload whose installation fails publishes the failure: requests fail closed until a later reload succeeds. An observed lifecycle is told only of a unit known to have committed | the same |
| start-up (`Main`, `StartFailure`) | the process ends with one line naming the stage and a code | the same; the code is the class's |
| shared `IndexingWorker`, a claim | `ClaimFailed(code)`, the error is raised, `run` asks again after `pollInterval`; the job is charged nothing | the same |
| shared `IndexingWorker`, a unit of a claimed job | the attempt ends, `fail` returns the job with the back-off of its attempt, `AttemptFailed(code)`; the next claim counts one more attempt | `conflict-with-writer`: the unit is made again at once within the attempt, `UnitRepeated(code)`, no attempt and no back-off charged, until it succeeds or the claim is no longer current (`stale-claim`). `outcome-unknown`, `unit-too-long`, `unit-too-large`: as before |

One path is new, and one inconsistency of today's handling is reported and not changed:

- **The worker and `conflict-with-writer`.** The shared worker had no notion of an attempt that is "not charged": the
  attempt counter grows at the claim, a failed attempt is returned with `min(2 s * 2^(attempt-1), 5 min)`, transient or
  not, and no count is final; only a failed claim cost nothing. On that path every commit of a second writer between
  the opening read and the commit of one of the worker's units would have cost the job a doubling back-off and a
  repeated embedding call. So a unit of a claimed job that the store refuses as `conflict-with-writer` is now made
  again at once, within the attempt: `accept` with the vectors in hand (the batch is not sent again), `publish`, the
  heartbeat's `renew` (the step in progress is not cut), `fail`, and the two reads. No attempt and no back-off is
  charged; every repeat is the event `UnitRepeated(namespace, sourceId, attempt, code)`, logged as `retrieval indexing
  unit repeated …`. Nothing of a refused unit exists, so making it again is safe. The repeats are bounded by the
  claim: each of these units checks that the claim is current before it writes anything, so once the lease has ended
  unrenewed, or the job was superseded, the unit fails `stale-claim` (`fail` returns no time and writes nothing) and
  the attempt ends as a lost lease ends it.
  `outcome-unknown`, `unit-too-long`, `unit-too-large` and unclassified failures keep the old path: a unit whose
  outcome is unknown is never made again in place. PostgreSQL never raises the class: its behaviour and its statement
  trace are as before. A refused claim keeps its path too (`ClaimFailed`, asked again after `pollInterval`): it
  already cost the job nothing.
- **`Retry-After`** accompanies a `503` on the account plane only. The item routes and the MCP endpoint answer the
  same failure without it. Reported, not changed.

## 2. Units of work that only read

| Port | Entry | View | What the view has |
|---|---|---|---|
| `RetrievalStore` (`model-http`) | `read[A](work: RetrievalReads => A): IO[A]` | `RetrievalReads` (`retrieval-core`), which `RetrievalUnit` extends | `accepted`, `requireCurrent`, `search`, both `visible` |
| `MemoryRetrieval` | `read[A](work: RetrievalReads => A): A` | the same | |
| `AccountStorage` (`service-auth`) | `read[A](work: AccountReads => A): IO[A]` | `AccountReads`, which `AccountStore` extends | `directory`, `activeImperativeUsers`, `browser`, `bearer`, `tokens`, `administrator` |
| `ItemRepository` (Haystack) | every operation but `commit` | | single operations, stated as reads |

The PostgreSQL adapters hand out objects that have no write at all (`ReadView`, `SharedAccountStorage.Reads`), in the
transaction such reads ran in before. The in-memory ones run the unit under their lock and keep the rows as they were.
`AccountReads.administrator` is new in the port: `identify` needs the flag, and it used to take it from the imperative
core of a transaction; on PostgreSQL both are `ImperativeAccounts.administrator` on the connection, the same statement.

**The guarantee, and why it is not "all reads of a unit see one state".** PostgreSQL runs these units at read
committed (no code sets an isolation level; `PostgresRetrieval` requires read committed for account-controlled
indexes): each statement reads the state at its own start. Several units of the callers have several statements
(`authenticate`: the directory, the session, the owner's fingerprint; the delivery check of a query: one `visible` for
each hit). So the port says what PostgreSQL gives and no more: a unit that only reads sees what units that ended wrote
and nothing of any other; each call answers from one state where its port says so (every call of `RetrievalReads`:
one statement, or rows locked for the call; `directory`, `activeImperativeUsers`, `tokens`, `administrator`); `browser`
and `bearer` read two rows and may read them at two states; a store may give the whole unit one state and need not;
where the store can, the unit does not wait for units that write, nor they for it (on PostgreSQL `accepted` and
`requireCurrent` lock the source and the job with `FOR UPDATE` and do wait).

**Callers moved to `read`**: `HaystackRetrieval.search` (the query, and the delivery check of its hits);
`IndexingWorker` (`accepted`, `requireCurrent`); `DeclarativeAccountService`: `authenticate` (behind `resolve` and
`live`), `identified` (behind `identify` and `standing`), the presented session of an imperative or indexing request,
`account`, `suspended`, the directory a reload announces.

**Not moved**, because they are not provably units that only read: every request of the imperative and the indexing
dispatcher (`ImperativeTransactions.run`, `IndexingAccountTransactions.run`), reads included. Which of them reads only
is known when it has run. `profile`, `indexingProfile`, `listUsers`, `listEnrollments`, `indexingUsers` and
`inspectEnrollment` take the exclusion of their owner or of the directory first; `listUsers`, `listEnrollments` and
`inspectEnrollment` delete expired enrollments; a request that is refused early (the accounts switched off, a declared
login) does neither. Everything else that is a `transaction` writes.

## 3. The sentences

| Row | Where | Before | Now | Read in the PostgreSQL code | Callers checked |
|---|---|---|---|---|---|
| P1 | `RetrievalStore.unit` | "durable when the effect succeeds and absent when it fails, whether `work` threw or the store could not run or finish the unit" | absent when `work` threw; after `conflict-with-writer`, `unit-too-long`, `unit-too-large` nothing exists; any other failure of the store leaves the outcome unknown, the whole unit or nothing (`outcome-unknown` where the store knows it could not tell) | `JdbcTransactionEngine.run`: a throwing callback is rolled back; a failing `commit()` becomes `JdbcFailure("database-unavailable")` and may have committed; a failing close after the commit is `database-close-failed`. The old sentence was stronger than PostgreSQL gives | `IndexingWorker`: every write of a job is fenced or the same when made twice |
| P1 | `AccountStorage.transaction` | "committed when `work` returns, rolled back when it throws"; silent on the store | the same, and the paragraph above, "unless `afterCommit` says that it committed" | the same engine through `ConnectionTransactions.jdbc` | `DeclarativeAccountService.committed`: tells its lifecycle only after a known commit |
| P1 | `HaystackStorage` | "of a unit of work that failed, none reads anything" | "of a unit of work that did not take effect, none reads anything, and none takes effect in part", with the paragraph on the store's failures | the same engine: a commit whose answer was lost can be read later | `ItemService`, `Http` |
| P1 | `ItemRepository` | "any other failure leaves the outcome unknown (the whole commit, or nothing)" | kept; the three classes after which nothing exists and the code `outcome-unknown` are named | `PostgresItemRepository.commit` is one transaction | `ItemService.put`, MCP `put` ("Retain request_id after uncertain outcome") |
| P2 | `ItemRepository` | "Commits that name the same identity or the same item are decided one after another: of several that expect the same revision exactly one writes" | "each is decided against what the ones before it left, or fails with the store's `conflict-with-writer` and writes nothing: … at most one writes, the first to be decided while it is current" (the old "exactly one" was also false when the expected revision is not the current one) | two `pg_advisory_xact_lock`s, the identity and then the item: the later commit waits | `ItemService.put`, `Http`, MCP: none assumes that a commit cannot fail; `StorageContract`'s race case expects nine recorded conflicts, which holds on both stores of today |
| P2 | `AccountSessions.lockOwners` | "Levels 2 and 3 of the lock order …"; README: "until the transaction ends no other one holds those owners" | of two units that name a common owner, one takes effect after the other and reads of that owner, after its call, what the earlier left, or one fails with `conflict-with-writer`; the order of locks is said of a store that excludes by a lock | `Accounts.lockOwners`: sorted `pg_advisory_xact_lock`s, held to the end of the transaction; read committed shows the earlier unit's writes to the later statements | the imperative core and `Accounts` call it and let a failure end the unit; the plane answers `503`. `AccountRaceSuite` keeps the waits, on PostgreSQL only |
| P17 | `AccountRepository.lockDirectory`, `lockOwner`; `AccountStore.installDeclared` | "Held until the transaction ends"; "Under the directory lock" | the same effect sentence | `pg_advisory_xact_lock(hashtextextended('ponygirls-account-directory', …))` | `install`, `reloaded`: a failure is published and the next reload installs |
| P17 | `IndexingPreferences.lock` | "keeps every other transaction from changing the owner's preference until this one ends" | "no change that another unit of work makes to the owner's preference takes effect before this unit ends: of two units that lock one owner, one takes effect after the other, …, or one fails with `conflict-with-writer`" | exclusive advisory lock of the owner key, shared for readers of an index (`lockRead`) | `setIndexingChoice`, `setIndexingOverride` lock, read, write in one unit |
| P4 | `HaystackStorage.background` | "so that requests and the reload of the accounts never wait behind the worker" | never for capacity where the backend separates one; otherwise behind no more than the worker's units in progress, one step of its job and one renewal of its lease | `units(database.background)`: an admission of its own, unless the pool is sized without background connections (then the request admission). The old sentence held for capacity only: an item commit waits for the row lock a worker's unit holds on the same source. `HaystackRetrieval`'s two sentences that repeated it now refer to the port's | `IndexingWorker`: `IO.race(work, heartbeat)`, so two of its units can be in progress, not one as the design proposed |
| P5 | `HaystackStorage.migrate` | "refused … and left unchanged"; "All or nothing" | after a call that was refused every reader finds what it found before and the store counts as laid out as it was; a backend may keep what the call had prepared; a call that failed by the store itself took effect as a whole or as a refused call leaves the store, and the next call finds which | `Migrations.initialize`: one transaction, so a refused call leaves nothing; its failed `commit()` is an unknown outcome as any unit's, which the old "left unchanged" did not allow for | `Main` (stage `migrate`): the process ends, the next start repeats |
| P18 | `HaystackStorage.migrate` | "concurrent calls take effect one after another" | one takes effect; another takes effect after it, or fails with `conflict-with-writer` and, made again, finds the work done | the advisory lock `haystack/migrate/schema`: the second call waits | the same |
| P12 | `HaystackStorage.initializeProjection` | "Item by item, each with its projection in one unit of work; … leaves the items before it projected" | "In units of work of a bounded number of items, each item with its projection in the unit that read it; … leaves projected the items of the units that ended before its own" | one transaction for each item, keys read 128 at a time: unchanged | `Main` (stage `projection`); the PostgreSQL-only suites keep the exact behaviour |
| P19, P20 | `RetrievalUnit`, `RetrievalStore`, `AccountStorage`, `HaystackStorage`, `ItemRepository` | nothing | a store may bound how long one unit lasts and how much it changes: `unit-too-long`, `unit-too-large`, nothing of the unit exists | PostgreSQL has no such bound of its own; its statement and lock timeouts fail a unit with an unclassified `JdbcFailure` | none of these ports' operations had to be split: a source has at most 100 000 chunks |
| P3 | see 2 | | | | |
| P7 | see 4 | | | | |
| P14 | `RetrievalUnit.claim` | | left as it is | | |

## 4. `EpochSeconds`

At most 38 digits before the decimal point and 38 after it, as the value is written (its precision and scale; zeros
at the end of the fraction count): what a decimal of 76 digits with 38 fractional ones holds (the design's P7;
`Decimal(76, 38)` was observed to compare exactly). The bound is of the written form because a store is handed that
form: PostgreSQL gets the plain decimal text, and its `numeric` refuses a fraction of more than 16383 digits, zeros
or not.
`EpochSeconds.check` refuses a value outside as `invalid`; both stores call it before anything else of the store is
touched, in `put` (the expiry) and in `search` and both `visible` (the query's `now`). On PostgreSQL this is the one
change of behaviour: `expires_at` is `numeric`, which would hold far more digits.

No value the services produce is near the bound (`RetrievalCoreTest` pins it):

| Producer | Value | Digits before, after |
|---|---|---|
| Haystack, Blabber: `EpochSeconds.fromInstant` | any `Instant` | at most 17, at most 9 (today: 10, 9) |
| Manure: `EpochSeconds.fromDouble(clock.now)`, and an expiry `clock.now + seconds`, `seconds` at most 31 536 000 | a binary64 number between 2^30 and 2^32 (the years 2004 to 2106) | 10, at most 22 |

A binary64 number has more than 38 digits after the point only within 2^14 seconds of the epoch, four and a half hours
each way; an integer part of 39 digits is beyond year 10^30.

## 5. Evidence

Inner-loop runners on commit `ae7b8f94` (it holds the last change of a source file, `17dadd07`), clean tree, one
after another, 2026-11-30 22:35 to 22:47 UTC. The same five runs passed on `ca9782b9`, `6e3e77f2` and `32eb2d0a`,
earlier states of the slice (67 suites and 652 cases in the shared modules then). No verification of record ran (plan,
Q255 and Q256): `scripts/verify` and the Nix checks are the integrator's.

| Command | Exit | Suites, cases | Before the slice |
|---|---|---|---|
| `nix develop .#chronicle --command shared/scripts/test.sh jvm` | 0 | 67, 656 | 64, 623 |
| `nix develop .#chronicle --command bash haystack/scripts/test-postgres-scala.sh` | 0 | 60, 851 | 58, 839 |
| `nix develop .#backend --command bash scripts/backend-sbt.sh Test/compile` | 0 | the whole build | |
| `nix develop .#backend --command bash manure/scripts/test-backend.sh` | 0 | 34, 505 | not measured; no case of Manure was added or removed |
| the Blabber runner under `with-service-postgres` | 0 | 20, 670 (PostgreSQL 8, 234; in memory or without a store 12, 436) | not measured; no file of Blabber changed |

`blabber.http.EmberSuite` passed (6 cases) in each of the four runs of the Blabber runner, one for each of the four
commits; its known intermittent failure did not occur.

The cases the slice added: 33 in the shared modules (`StorageFailureSuite` 2, `StartFailureSuite` 1,
`RetrievalCoreTest` 3, `MemoryRetrievalTest` 1, `RetrievalContractTest` 3 on each store, `IndexingWorkerTest` 8 on each
store, `AccountStorageContract` 2 on each store) and 12 in Haystack (`StoreFailureHttpContract` 5 and one case of
`ServiceContract`, each on both stores).

The worker's three cases for a unit refused for another writer (a refused acceptance and publication; refused lease
renewals; refusals until the lease has ended) were run on the in-memory index against the worker as it was before
`17dadd07`, by putting its old path back for the run: all three failed with `StorageFailure: conflict-with-writer`,
the renewal case at the first heartbeat. With the correction they pass on both stores.

**Statement trace of Haystack on PostgreSQL.** A probe that is not committed registers a JDBC driver ahead of
PostgreSQL's and writes, in order, every statement text that the pool's connections execute and every
`setAutoCommit`, commit, rollback, savepoint, `setTransactionIsolation` and `setReadOnly`. It drives the production
routes and services over `PostgresStorage` on an owned cluster: a start (`migrate`, the installation of the accounts,
`initializeProjection`), a sign-in, an item commit with its projection and its replay, a lexical query, an account
read, `whoami`, an item read, a browse, one worker cycle with an embedding profile (claim, `accepted`,
`requireCurrent`, `accept`, `publish`) and an idle one, a semantic and a hybrid query, a token issue, a read by that
token, an indexing-preference read, `identify` and `standing` for a session and for a token, a restart, and a server
with imperative accounts (sign-up, `identify` and `standing` of an imperative user, its profile, `whoami`).

| Trace | Lines | SHA-256 |
|---|---|---|
| before: the tree of `1735448b` | 778 | `94b5cb320175a5ce4ace6dc3f4371bd76f9af47f477425469b27258815da9f0a` |
| after: `ae7b8f94` | 778 | `94b5cb320175a5ce4ace6dc3f4371bd76f9af47f477425469b27258815da9f0a` |

The two files are identical: the same statements in the same transactions, 80 of them, each committed, none with an
isolation level or a read-only flag set. They are kept beside the worktree's sources, in its ignored `debug/trace/`
(`haystack-postgres-statements-v2-before.txt`, `-after.txt`), with a first, shorter pair (602 lines, SHA-256
`d39015434572fcfe4591136ebcc6c871a3f88a9c659e4661986ed3b0ff6f8d41` before and after) and the probe's source.

## 5a. Sentences that were already stronger than PostgreSQL

Found while each sentence was read against the adapters, and by an independent reading of the result; each is now as
weak as PostgreSQL:

- `RetrievalStore.unit`: "absent when it fails, whether … the store could not run or finish the unit". A failed
  `commit()` may have committed.
- `HaystackStorage`: "of a unit of work that failed, none reads anything", and `migrate`'s "left unchanged": the same.
- `HaystackStorage.background` and two sentences of `HaystackRetrieval`: "requests … never wait behind the worker".
  True of capacity when the pool has background connections, never of row locks.
- `ItemRepository`: "Each read answers from one state between two commits". `complete` runs two statements.
- `ItemRepository`: "of several that expect the same revision exactly one writes". None, when that revision is not
  the current one.

One defect of the in-memory index was found and is not corrected: an account-controlled `MemoryRetrieval` asks the
accounts' preferences at each use, also within one call, so a preference that changes during one `search` can decide
its hits and its `pending` differently. The port says "all of one state", and PostgreSQL keeps it (one statement).
`MemoryRetrieval`'s Scaladoc now lists it. Correcting it needs `IndexingAllowance` to give an owner's permission and
epoch in one read, which Manure's and Haystack's in-memory stores implement.

## 6. Outside `shared/` and `haystack/`

One edit, forced by the new abstract `RetrievalStore.read`: `manure/backend/src/test/scala/manure/MemoryMetadata.scala`,
the in-memory `indexing` store of Manure's suites gets `read` (it runs the unit as its `unit` does) and the import of
`RetrievalReads`. Nothing under `blabber/` or `chronicle/` changed. Blabber and Manure compile unchanged otherwise:
their main code reaches the changed traits through `PostgresRetrieval.units`, `SharedAccountStorage`,
`MemoryAccountStorage` and `DeclarativeAccountService`.

## 7. Open

- **Blabber and Manure**: `ChatStore`, `Metadata`, `SearchStore`, `RootBindingStore`, `RootMigrationStore` (P1, P2, P3,
  P4, P5, P6, P11, P13, P17, P18, P19, P20 for them), their read entries, and what their callers do for the four
  classes. Blabber observes the account lifecycle: after an unknown outcome of a unit that did commit nothing is told,
  so a socket of a session that ended stays open until its next check. Manure's in-memory `indexing.failureCode`
  answers no code for any failure.
- **Chronicle**: P15, P21, and its own `StorageFailure`. The shared one has the same names for the type, the enum,
  `failureClass`, `classOf` and `OutcomeUnknown`. Unifying takes: the classes Chronicle has and the shared enum lacks
  (`Unavailable`, `Overloaded`, `Closed`, `DeadlineExceeded`, `LockTimeout`, `Fault`) with codes; a place for
  `LeftoverStaging`, which is a PostgreSQL mechanism; `state` (the backend's own code) beside `origin`, or read from
  it; `PostgresFailures` classifying into the shared type; and the imports of Chronicle's callers. The shared
  PostgreSQL adapters could then classify too, with their log codes kept.
- **P16** (a clustering key for sources), **P8** and **P9** (statements of the ClickHouse adapter), **P10** (Q3).
- **What the routes answer for `unit-too-long` and `unit-too-large`.** As for every failure of the store: `503
  unavailable`, on the account plane with `Retry-After: 5`, although such a unit fails again when it is made again
  unchanged. No unit of Haystack can reach a store's bounds today (an item is bounded by the request envelope), so no
  answer was chosen; a service whose requests can reach them needs one that does not invite a repeat.

## 8. Risks

- A store that refuses instead of making a unit wait changes what one suite expects: `StorageContract`'s race for one
  item (nine recorded conflicts). It holds on the two stores of today; a ClickHouse leg with a second writer needs
  its expectation stated for a refused commit.
- A unit of the worker that is longer than the gaps between another process's commits can be refused again and
  again while its shorter lease renewals succeed: the job then makes no progress and is not returned either, for as
  long as the other writer keeps that pace. Every repeat is logged. The design's remedy is the validation of read
  sets (its 5.4), which is not built.
- A third implementation of `RetrievalStore` or `AccountStorage` that implements `read` by its writing unit is correct
  and slow; nothing but its own tests tells.
- The integration with the ClickHouse engine built beside this slice: it has to raise `ponygirls.storage.StorageFailure`
  and to implement the two `read` entries; neither branch has seen the other.

## 9. Blabber (slice S2-PB, 2026-12-01)

Branch `agent/blabber-ports-second-store`, from `5ec1bf75`. The rows of the design's section 6 that name a port of
Blabber (P1, P2, P3, P11, P17, P19, P20), decided with `PostgresChatStore` and `MemoryChatStore` in hand; the design's
6.5 says what each means for the engine. The rule of the slice is this file's: a sentence may become weaker than
PostgreSQL gives and never stronger; PostgreSQL's transactions, statements and answers do not change. Only `blabber/`
and two documents changed.

### 9.1 The sentences

`blabber/server/src/main/scala/blabber/storage/ChatStore.scala`. "PG": `PostgresChatStore.scala`; "memory":
`MemoryChatStore.scala`. Last column: whether the engine of the design's section 5 can keep the sentence.

| Row | Where | Before | Now | Read in the two stores | ClickHouse |
|---|---|---|---|---|---|
| P1 | `ChatStore` | "One `transaction` is atomic and isolated from the effects of unfinished ones; `work` is synchronous, runs once, and its failure leaves the state unchanged"; silent on a store that fails | the same of a unit of work, and S2-P's paragraph: after `conflict-with-writer`, `unit-too-long`, `unit-too-large` nothing of the unit exists; any other failure of the store leaves the outcome unknown, the whole unit or nothing; `outcome-unknown` is the code of a store that knows it could not tell; what a caller makes again after an unknown outcome (a post under its sender and request id; the operations that are the same when made twice) | PG: `JdbcDatabase.transaction` (`JdbcTransactionEngine.run`): a throwing callback is rolled back and its own error raised unchanged (`sanitize` keeps what is no `SQLException`); a failing `commit()` is `JdbcFailure("database-unavailable")` and may have committed; a failing close after the commit is `database-close-failed`. Nothing is classified. Memory: the state is replaced only when `work` returned; it fails no unit by itself | yes: the engine's four failures pass through; `work` runs once (5.4) |
| P2 | `ChatTransaction.lockRoom` | "The room, locked against every other `lockRoom` and `lockOrCreateRoom` of it until the transaction ends" | of two units that call it or `lockOrCreateRoom` for the same room, one takes effect after the other and reads, from its call on, what the earlier one left, or one fails `conflict-with-writer` and nothing of it exists; empty for an absent room, which excludes nothing | PG: `SELECT … FROM rooms WHERE id=? FOR UPDATE`: the later call waits, then returns the row as the earlier unit left it; under READ COMMITTED every later statement sees that unit's commit, and what the unit read before the call may precede it. No row, no lock: the old sentence did not say so. Memory: units run one at a time; the call reads | yes, and coarser (queue; slot) |
| P17 | `lockParticipants` | "Locks the rows of the participants `ids` (in the order of their ids) against every other write of them until the transaction ends: … so that no wait for a participant's row comes after the judgement" | of two units that each call it for, or write, a common participant, one takes effect after the other, and what the later one reads of that participant after its call, or decides its write of it against, is what the earlier left; or one fails `conflict-with-writer`. The order of ids and the rule on the judgement are said of a store that waits | PG: `SELECT id FROM participants WHERE id=? FOR NO KEY UPDATE`, ids sorted: it waits for, and makes wait, every `UPDATE` and `DELETE` of the row (`seen`, `markRead`, `touch`, `withdraw`, `reattach`, `rejoin`, `leave`, `absent`, `expire`) and every other such call, not the key-share lock of a message that names the participant. An `UPDATE` that waited decides against the new row version. Memory: a no-op, units run one at a time | yes, and coarser |
| P17 | `lockOrCreateRoom` | "As `lockRoom`, creating the room … when it is absent" | and: of two units that call it for an absent room one creates it and the other finds it, or fails `conflict-with-writer` | PG: `INSERT … ON CONFLICT (id) DO NOTHING` waits for a concurrent creator's row, then `lockRoom` | yes |
| P2 | `ChatReads.standing` | "judged in the state of the store that this transaction reads and writes, as that state is when the judgement is asked. It therefore follows every wait the transaction has made until then …, includes what committed during those waits" | judged in the state the unit reads when the judgement is asked; a store may read the parts of one judgement at different states; in a unit that may write it follows every exclusion taken until then: a unit ordered before this one there has ended and what it wrote is included | PG: `SqlStanding` on the unit's connection: up to three statements (`ImperativeAccountSql.directory`, `AccountSql.browser` or `bearer`, `ImperativeAccountSql.administrator`), each at its own state, none with a lock. The old "that state" was one state too many. Memory (tests): the account service's own reading unit | yes: one state for the unit; a unit that writes after another process changed the standing is refused |
| P2 | `ChatTransaction.seen` | "The participant as it is after that, and as it stays until the transaction ends (nothing else can change it meanwhile) … Takes no lock on the room" | from this call to the end of the unit no other unit's change of the participant takes effect, as after `lockParticipants` for it; the head it acknowledges up to and answers is the room's in the state in which the participant is written where the unit named the participant before, otherwise one the room had no later than that (section 9.7, A1) | PG: one `UPDATE … FROM (the room's head) … RETURNING`: the row lock of the update. A row that another unit holds or changed since the statement's start is written in its newest version, the head stays that of the start | yes: one state for the unit |
| P3 | `ChatStore.read`, `ChatReads` | no entry; every unit was a `transaction` | section 9.2 | | yes: `ClickHouseEngine.read` |
| P11 | `seen`, `markRead`, `touch`, `withdraw`, `reattach` | "in one statement"; "Takes no lock on the room"; "a pull, which holds no room lock, may have recorded both since the caller read the participant" | the paragraph "Acknowledgements" (section 9.3): not adopted as proposed | section 9.3 | yes, at the cost of one writing unit each |
| P19, P20 | `ChatStore` | nothing | a store may bound how long a unit lasts and how much it changes (`unit-too-long`, `unit-too-large`; nothing exists); what a unit changes does not grow with the store except where a primitive says so | PG has no bound of its own; the role's statement and lock timeouts fail a unit with an unclassified `JdbcFailure`. Memory has none | yes |
| P20 | `ChatTransaction.expire`, `ExpiredPart` | returned `Expired`; "Deletes the room's messages created before `cutoff` … and its participants that left before `cutoff`" | the same, and: what it deletes grows with the room, so a store may delete a part of it in one call and then answers `more`, having deleted something; the call made again in a later unit goes on; with `more` false nothing of it is left | PG: one `SELECT seq …`, a purge of the index for each, two `DELETE`s: everything, `more = false`, the statements as before. Memory: everything | yes: a bounded number of rows a call |

`absent` got one sentence (a sight that an acknowledgement records in a unit that ends first counts: PG re-evaluates
the `UPDATE`'s condition on the row it waited for). `ChatReads.deliverable` says "on the state of the store that this
call reads" in place of "when the check is made": a store that gives a unit one state checks at that state.

### 9.2 The unit of work that only reads

```scala
trait ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A]
  def read[A](work: ChatReads => A): IO[A]
}
trait ChatReads { standing, room, roomIds, rooms, participants, participantBySession, person, message, postByRequest,
                  pending, history, readable, readableRooms, roster, visibleMessage, memberRooms, chatMessages,
                  chatMessagesOf, searchIndex, deliverable }
trait ChatTransaction extends ChatReads { lockRoom, lockParticipants, lockOrCreateRoom, setTopic, setArchived,
                  insertParticipant, reattach, rejoin, touch, withdraw, leave, seen, markRead, appendMessage,
                  indexSource, purgeSource, absent, expire }
```

**What it promises a reader, and why not one state for the unit.** PostgreSQL runs a unit under READ COMMITTED (no
code sets a level): each statement reads the state at its own start. Each call of `ChatReads` but `standing` is one
statement in `PostgresChatStore` (`rooms`, `history`, `roster`, `pending` and `visibleMessage` were written as one
statement for that reason; `searchIndex` and `deliverable` are the retrieval library's `search` and `visible`, which
S2-P read as one state each), and the callers' units have several: `history` reads the room's readability and then the
page, which decides membership again (`PostgresSemanticsSuite` counts the two); a search page reads its scope, the
index, each hit and the scope again, and discards the page when they disagree. So the port says: a unit that only
reads sees what units that ended wrote and nothing of any other; each call answers from one state, `standing` alone
may read its parts at several; a store may answer every call of the unit from one state and need not; where the store
can, it waits for no unit that writes; after any failure it may be run again. On PostgreSQL `read` is the transaction
it was, over an object that has no statement that writes or locks (`Reads`, which `Transaction` extends); in memory
it runs under the lock of the units that write, over the state as it is.

**Moved to `read`**: `ChatService.history`, `roster`, `rooms`, `members`, `readableRooms`, the room ids of `sweep`;
`SearchService`: the first read of a search, each page (`attempt`), and at start the read of the large messages and
of the room ids. **Not moved**, because their unit writes or may write: attach, join, detach, leave, post, say,
archive, a room's retention, a batch of the projection; a pull (`seen`), a read mark, `shows` (`touch`: it writes
unless a recent report stands, which only the unit learns) and `withdrawn`.

### 9.3 P11: acknowledgements

**What a client observes, and what is decided from them** (read in the wire contract `blabber/models/current.baboon`,
the contract suite, the Pi extension and the service):

- *A pull* records the acknowledged sequence, the sight and, on its first read, the activity. The roster shows all
  three, and the presence that follows from the sight, to every reader of the room (`Participant.ackedSeq`,
  `lastSeenAt`, `activity`, `presence`); the contract says "in the same state as the answer"; the contract suite reads
  the roster through another account right after a pull and expects them (`contract-suite/src/suite/cursors.ts`, "pull
  acknowledges min(after, head) …", "every wake and the deadline of a waiting pull record the session as seen").
  `AttachResult.cursor` of a returning session is "the stored acknowledged sequence". Inside units of work, the
  outlooks a post stores are decided from the recipients' sights and activities, the room list counts agents online
  by the sight, and the absence sweep marks by it.
- *A read mark* is answered with the mark afterwards and read back in the room list with the unread counts, which the
  list's statement computes from it; "other tabs learn the mark from the room list".
- *A person's report* decides the person's presence, the list's count of people online and the outlook `Present`,
  and is a commit of the room with a hint to its members, who then read it.
- What a client does *not* rely on: the stored acknowledgement for delivery. A session keeps its own cursor in its
  journal and pulls from it ("At least once", product design; the extension's test "the session resumes from its own
  checkpoint, not from the server's"); a browser keeps its cursor in memory.
- Only the acknowledged sequence is monotone (`GREATEST`). The sight is the time of the acknowledgement that took
  effect last, which can be the earlier of two; the activity is the last one reported.

**Decision.** A store may not record an acknowledgement so that a later unit of work does not read it: that would
change what the roster, the attach, the room list and a post answer, and the contract suite's cases. The port does
not allow it. The sentences now state what an acknowledgement is ("Acknowledgements" in `ChatTransaction`): it writes
its participant alone, as that participant is when it is written, against a head the room had no later than that
(the two are one state where the unit named the participant first; section 9.7, A1), outside the room's
exclusion (holding the room orders a unit neither before nor after it; naming the participant does), the sequence only
growing, a write of its unit that every later unit reads. PostgreSQL records them when it did. The options that
remain are in the design's 6.5: a later durability with the acknowledgement visible in the process (a client can
observe it only after a failure, or through a second process; a decision on durability), several in one block with
each call waiting (an extension of the engine, no change of the port), or the cost as it is.

### 9.4 Callers and the four classes

PostgreSQL raises none of the classes, so its behaviour is as before. `StoreFailures` (`blabber.application`) holds
the two questions the service asks of a failure (does nothing of the unit exist; was it refused for another writer),
the bounded repeat (3) and the name a log line gives a failure (the store's code, else the class of the error).

| Caller | `conflict-with-writer` | `unit-too-long`, `unit-too-large` | `outcome-unknown`, and a failure without a class (as before the slice) |
|---|---|---|---|
| The routes (`Http.failure`) | `503 unavailable`, `Retry-After: 1`, "the store was written by another process first; retry"; no failure line | `503 unavailable`, `Retry-After: 5`, "service unavailable"; `blabber failure route=… error=<code>` | the same answer; the line names the code, or the class of an unclassified error as before |
| `ChatService` post and say | raised; the limiter's charge is returned (before the slice a unit that failed after its work stayed counted) | raised; the charge is returned | raised; the post stays counted once, and its request id sent again is admitted on that count and stored, or is the replay |
| attach, join, detach, leave, archive, pull, read mark | raised; nothing is announced and no count is dropped | the same | the same |
| Retention (`sweepRooms`, `Sweeper`) | the unit (a room's, or the read of the room ids) is made again at once, at most 3 times; a room still refused is left to the next pass and the others are swept; `sweep left rooms=N code=…` | the room is left to the next pass, the others are swept; the same line | the pass ends, `sweep failed error=<code or class>`, the loop goes on |
| A person's report and its end (`shows`, `withdrawn`, the live hub) | made again at once, at most 3 times; still refused, the hub drops it: the socket stays open, no line; the next ping reports again, a withdrawal ages out with the presence window | the socket closes with 1013, `blabber live failure step=… error=<code>` | the same, as before |
| The live hints' reads (`members`, `readableRooms`) | made again at once, at most 3 times; then as the other classes | the batch is offered to every socket (`members`), or the socket closes with 1013 (`readableRooms`), with a line | as before |
| The projection at start (`reproject`) | each unit (a batch, the two reads) is made again at once, at most 3 times; still refused, the start ends with one line naming the stage and the code (`StartFailure`), and the next start projects again | the start ends so at once | the same |
| The indexing worker | the shared `IndexingWorker`, as S2-P left it | | |

No request can exceed a store's bound on what a unit changes: an archive ends at most `limits.participantsPerRoom`
participants (at most 1024), a post writes one message with at most 256 recipients. So the two bounds are answered
as an outage: `unit-too-long` then says that the store was slow, and `unit-too-large` that a bound is wrong.

### 9.5 Evidence

Kept in `.local/storage-ports/evidence/blabber-ports-second-store/` (index `verification.txt`).

**New cases**, 24 on each store after the follow-up of the review (21 before it; section 9.7), in suites of their own
(no existing suite got a case, and no existing case was changed, split or skipped): `ChatStoreContract` 10 (through
the port alone), `StoreFailureContract` 10 (through the service over `FailingChatStore`, a store that fails where a
case says, and `RowByRowExpiryStore`, a store that deletes one row a call), and `StoreFailureHttpContract` 4 (through
the routes and the live hub). Nine test stores inside existing suite files and
`ExhaustedStore` got the port's new entry, one line each (`read` runs as their `transaction` does, or fails as it
does, or reaches the underlying `read`); `ObservedStore`
counts units of both kinds and reaches the underlying `read`; `HookedStore` passes the barriers of the reads.

**Mutations** (`mutations/summary.txt`, and `mutations/summary-followup.txt` for the follow-up, with each diff): 27
changes of the behaviour before the follow-up and 8 more with it, each applied alone and reverted; each failed at
least one new case, and every new case failed under at least one. The adapter's mutations
ran on the leg of the adapter (PostgreSQL: the reading view, `lockRoom` without its lock, the room's creation,
`lockParticipants`, the acknowledgement's `GREATEST`, `expire`'s purge), the service's and the transport's on the
in-memory leg. Two change the failing store itself (it commits a unit it refuses; it rolls back a unit it failed
after its commit): on PostgreSQL the roll-back of a refused unit is the JDBC runtime's, which the slice may not touch.

**Statement trace of Blabber's eight PostgreSQL suites** (234 cases, about 161,000 statements a run). The fixture's
cluster logs every statement of the test role (`log_statement = all`, parameters never logged); each suite runs in
an sbt run of its own; a unit is a transaction of one session or a statement outside one. Two runs of the tree of
`5ec1bf75` and two of the slice (`81426a58`, the last change of a source file being `0ab4e692`), compared by the
shapes of their units and how often each occurred (`trace/comparison.txt`; `trace/compare.py.txt` says what it makes
canonical: the reset's `TRUNCATE` list and two loops over the index's tables, all in catalogue order):

- In every pairing of the four runs each suite has **the same shapes**: 541 in all, none added and none lost.
- `PostgresChatSuite` (13,745 units), `PostgresSearchSuite` (8,735), `PostgresIndexingPreferenceSuite` (1,834),
  `PostgresAccountRacesSuite` (601) and `PostgresDeclaredIdsSuite` (114) have the same count of every shape in all
  four runs.
- `PostgresAccountsSuite` differs by one `SET application_name` (a connection opened) between runs of either tree.
- `PostgresLiveSuite`: three runs are identical (both of the base and one of the slice); the other run of the slice
  has one read of a room's members by the live hub less (its dispatcher takes the commits announced since it last
  looked, so two can be one batch).
- `PostgresSemanticsSuite` has racing cases and polls; seven or eight shapes differ in count between any two runs,
  those of one tree included.

The order of statements across sessions was not compared: the pool hands out connections in an order that differs
from run to run.

### 9.6 Found, and what is open

- **Sentences that were stronger than PostgreSQL**, now as weak: `standing`'s "that state" (several statements);
  `lockRoom`'s exclusion of an absent room (nothing is locked); "nothing else can change it meanwhile" of `seen`, said
  as a fact of every store; and one that this slice itself had written and its review found: an acknowledgement's
  participant and head "read as one state" (the base said "by the same statement", which is true and names a
  mechanism). Under READ COMMITTED they are one state only where the unit locked the participant first (section 9.7,
  A1).
- **`ChatService.withdrawn` names no participant** (the end of a report is written whatever the session's standing),
  so the head it announces to the commit listener can be lower than the room's when the report's end is written, and
  lower than one announced before it. Forced once on PostgreSQL (the evidence's `followup/a1-two-states-on-postgres.txt`:
  head 0 announced after a post had announced head 1). Not changed: naming the person would add a statement to
  PostgreSQL's transaction; the live hints keep the highest head announced for a room and read the head again when
  they write a frame, so no client is told a lower head. `CommitListener` says "its head after that commit", which a
  withdrawal does not keep.
- **`unit-too-long` and `unit-too-large` on a route** are answered as an outage: `503` with `Retry-After`, so a client
  sends the same request again, which fails again while the request is the same. The wire contract has no code for a
  failure that is not to be repeated (`unavailable` is its only code for a failure of the service). No request of
  today can reach a bound by what it changes (section 9.4). Open for the adapter slice: to measure that no route's
  unit nears the store's bounds on duration and size. Open for the contract's owner: whether such a failure gets a
  code of its own.
- **The projection at start works in batches of 256 messages a unit** (`SearchService.ProjectionBatch`, a constant of
  the service that no store can lower). The store's bound on a unit is 60 s from its opening read. By Haystack's
  figures on the engine (the design's 6.4: 24 ms an item whose projection is unchanged, 88 ms at the median for an
  item commit) a batch is 6 to 23 s, before load; the adapter slice must measure a batch of Blabber's messages
  against the bound, and make the size the store's to give if it does not fit.
- **P11**: the three options of the design's 6.5.
- **PostgreSQL code of Blabber outside `ChatStore`**, which takes a `java.sql.Connection`: `blabber.auth.DeclaredIds`
  (the table `declared_ids`), `ChatIdentityHistory` and `ChatData`, and the caller's standing (`SqlStanding`,
  `ConnectionStanding`). A ClickHouse storage of Blabber needs them behind ports; this slice changed none.
- **Not changed**: a retention pass still ends at the first room whose unit fails without a class, so a room that
  always fails so keeps the rooms after it unswept (PostgreSQL's behaviour before the slice). A reload of the accounts
  that the store refuses for another writer is published as a refused reload until the next reload; the account
  service is the shared module's. A withdrawal that the store refuses four times in a row leaves the person online
  until the report ages out.
- **The in-memory store** still runs a unit that only reads under the lock of the units that write, so no case on it
  shows that a read waits for no writer; a ClickHouse leg can.

### 9.7 Follow-up of the review (2026-12-01)

The slice was approved at `14bc2527` with four advisories. What each changed, on the same branch:

- **A1, the head of an acknowledgement.** The slice had written that an acknowledgement is decided against its
  participant and the head of the room "read as one state" (`seen`: "read in the same state"). PostgreSQL keeps that
  only where the unit named the participant first. Its statements `seen`, `markRead`, `touch` and `withdraw` are each
  one `UPDATE` that reads the head by a sub-select or a common table expression. Under READ COMMITTED an `UPDATE` that
  meets a row which another transaction holds, or has changed since the statement started, waits and then applies
  itself to the row's newest version, and re-evaluates its condition and its assignments on it; everything else it
  reads stays of the statement's start. So the participant is written in a later state than the one whose head is
  used, whether the other transaction changed the row or only held it. The sentences now say what both
  stores keep: an acknowledgement writes its participant as it is when it is written, against a head the room had no
  later than that, so that no acknowledged sequence exceeds the head of its room; the two are one state where the
  unit named the participant before the call (`lockParticipants`); `seen` adds that the participant's acknowledged
  sequence can then be above the head it answers, never above the room's. The note in `PostgresChatStore` on READ
  COMMITTED is said of its statements that only read, with what a statement that writes does. In the service a pull,
  a read mark and `shows` name their participant first; `withdrawn` does not (section 9.6).
  *Forced once on PostgreSQL* by a probe that is not committed (`followup/a1-two-states-on-postgres.txt`, with its
  source): a unit holds the participant; the observed `seen` starts (the head is 1) and waits for the row; a message
  is appended and ends (the head is 2); the holder acknowledges everything and ends; the observed call answers
  acknowledged 2 with head 1. After `lockParticipants` the same call answers 2 and 2.
  *A case on both stores* (`ChatStoreContract`, "acknowledgements that race with posts …"): 24 posts and 24
  acknowledgements of everything, half of them after `lockParticipants`, all at once; every answer's head is at most
  its acknowledged sequence, which is at most the head a later unit reads; named first, the two are equal; what is
  kept in the end is the head and at least every answer. It holds under every interleaving, so it does not depend on
  timing; it fails when a pull acknowledges beyond the head or answers another head than it used. Its half on naming
  first is not what a single run fails when `lockParticipants` locks nothing (that needs the interleaving the probe
  forces); the case "of the units that name one participant …" fails then.
- **A2, the projection at start.** A batch of `SearchService.reproject`, and each of its two reads, is made again at
  once when the store refused it for another writer (`StoreFailures.repeated`, at most 3 times), as every other unit
  without a client is: a batch is the same when it is made twice, and nothing of a refused one exists. A store that
  goes on refusing, and every other class, ends the start as before. The case of `StoreFailureContract` on the
  projection counts the units for each class; it failed first against the projection as it was
  (`followup/a2-failing-first.memory.txt`).
- **A3**: recorded as open in section 9.6, with no change of code.
- **A4, the case on `expire`.** It asserted that the first call answers everything, which a store that deletes in
  parts would have failed. It now calls `expire` in units of work of their own until the store answers that nothing
  more is left, requires that an answer with `more` has deleted something, and asserts the sums and what is left. A
  second case runs the same through `RowByRowExpiryStore`, which deletes one row a call and is asked five times
  (three messages, a participant, and the call that finds nothing). That store replaces the one that stepped by
  time, which could answer `more` without having deleted anything, against the port's sentence; the retention pass's
  case uses it. Both cases fail under the mutation that failed the case before (`expire` keeps the index's rows), and
  under two more (`expire` always answers `more`; `expire` leaves the participants that left), on both stores.

The statement trace was taken once more on the tree of `e0752e1b` (`trace/after3`, `trace/comparison-followup.txt`;
the one later commit that touches a source file changes Scaladoc lines of `ChatStore.scala` and
`PostgresChatStore.scala` only): every suite has the same shapes as both runs of the base. The five suites whose
counts were the same in all runs have them again; `PostgresAccountsSuite` and `PostgresLiveSuite` differ from a run of
the base by one `SET application_name` (a connection opened) at most; `PostgresSemanticsSuite` differs in its racing
cases, as the base's two runs do from each other.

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
- **P11**: the three options of the design's 6.5. (Decided since by Q271 and applied: section 9.8.)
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

### 9.8 The pull as an operation of the port (slice S2-PB2, 2026-12-01, owner decision Q271)

Branch `agent/blabber-coarse-pull`, from `6d9adb66`. Section 9.3 left P11 to the owner; Q271 chose the coarse pull:
the pull is one operation of the port, so that a store knows what it is, may read its answer at a snapshot and may
write the acknowledgements of the pulls that wait in one block, each pull answering when its block is committed.
Nothing a client observes changes, durability is as it was, and PostgreSQL runs the statements it ran. No ClickHouse
code. Only `blabber/` and two documents changed.

**The operation.** `ChatStore.pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]]`, where
`SessionPull(room, owner, sessionKey, after, limit, at, activity)` is one read of a pull as the service asks for it.
Before the slice `ChatService.pull` made a unit of work of five primitives (`participantBySession`,
`lockParticipants`, `standing`, `seen`, `pending`) that no store could tell from any other unit. Its sentences, each
read against both stores and against a store that writes later:

| Sentence of `ChatStore.pull` | PostgreSQL | In memory | A store that writes later (`BatchingPullStore`; the ClickHouse adapter) |
|---|---|---|---|
| The participant is the one of the room, owner and session key; `judge` is called each time the pull is decided (once; once more where a store decides it again, 9.9), with the account system of the unit, before anything is decided and whatever the pull finds; where a store waits for the participant, after that wait; what it throws fails the pull and nothing of it exists | `SELECT … WHERE room_id=? AND owner=? AND session_key=?`, `SELECT id … FOR NO KEY UPDATE`, then the standing on the transaction's connection; a throw rolls back | one unit under the store's lock | the participant and the standing read in the snapshot; nothing is written before the judgement |
| The participant and the head of its room are of one state, the answer's, which is the judgement's or a later one | the statement of `seen` (the row is locked, so its version is that statement's) | the unit's one state | the snapshot |
| The answer: that head, and the newest `limit` of the messages above `after` and not above it that are deliverable to the participant as that state has it, with the count of those left out, read in one state, the answer's or a later one; what `expire` deleted between the two is not returned | the statement of `pending`, later than `seen`'s and bounded by its head (the case "a read is one state of the database …" of `PostgresSemanticsSuite` shows a pull whose messages retention deleted between the two: `next` 2, no message) | the same state | the snapshot |
| The acknowledgement is decided in the answer's state: the larger of what the participant has when it is written and the smaller of `after` and the answer's head; the sight `at`; the activity where one is given | `GREATEST(p.acked_seq,LEAST(?,room.last_seq))`, `last_seen_at=?`, `COALESCE(?,p.activity)`, rendered from the rule | the rule evaluated | decided in the snapshot (`min(after, head)` kept), written by `seen` in a later unit, where the larger is taken against the participant as it is then |
| A pull and a unit of work that names its participant, or writes it otherwise than by an acknowledgement, take effect one after the other: that unit reads the pull's acknowledgement, or the pull is decided wholly after it. A store may read the answer earlier than it writes the acknowledgement, with the acknowledgements of other pulls, as long as it keeps this; between the two states only acknowledgements, posts above the answer's head and retention can have taken effect (section 9.9; the sentence of the first delivery, which let the answer precede such a unit, was withdrawn) | the participant's row lock, taken before the judgement | one unit | `PullRule.Decided.written` in the writing unit: the answer stands where the participant is as it was in everything but what acknowledgements write and the head is the answer's; otherwise the pull is decided again there |
| Empty when the room has no active participant of that owner and session key, when the pull reads it or when the acknowledgement is decided or written; nothing of an empty pull exists | no row, or `p.state='active'` fails; the transaction is rolled back | the unit's state is dropped | none in the snapshot, or `seen` answers empty in the step: nothing is written for it |
| When the call returns an answer, the acknowledgement is recorded as durably as a unit that ended: every unit of work that begins afterwards reads it; the call may wait for other pulls' acknowledgements | the commit | the unit's end | the pull returns when its step has ended |
| Pulls of one participant at the same time all take effect, in the store's order: the acknowledged sequence is at least what each decided, the sight is that of the one written last, the activity the one given last; or one fails `conflict-with-writer` | the row lock orders them | one at a time | the order in which the steps take them |
| Failures are those of a unit of work: after the three classes nothing of the pull exists, any other failure leaves the whole acknowledgement or nothing, and a pull may be made again | the transaction; the JDBC runtime's failures carry no class | none by itself | a step that fails fails every pull it took |

**Written once.** `blabber.storage.PullRule.pull(steps, pull)` is the rule: the participant, the naming of it, the
judgement, the acknowledgement, the delivery. A store supplies the steps and decides none of it. `PullRule.asUnit`
runs it over the primitives of one unit of work (PostgreSQL, the in-memory store, the test stores that are a unit of
work); a pull that answers empty ends that unit as a `work` that threw, so PostgreSQL rolls back as it did when the
service threw its refusal there. `PullRule.atSnapshot` runs it over a unit that only reads and returns the answer
with the acknowledgement as decided (`Decided`), which the store writes later by `Decided.written`; this is the rule
for the ClickHouse adapter, used today by the test sources' `BatchingPullStore`. What an acknowledgement leaves of a
participant is `Acknowledgement.left` (and `sequence`, which `markRead` shares), written over the values as a store
has them: the in-memory store and a snapshot evaluate it, PostgreSQL renders it into the assignments of `seen` and
`markRead`, whose text is as it was (the trace below). The one part of the rule that a store still evaluates in its
own query is the selection of `pending` (deliverability by `Message.deliverableTo`, the newest `limit`, the count),
a read primitive the port already had, with the exception it already made for the two visibility predicates; the rule
decides what `pending` is asked.

**The other acknowledgements: left as units of work.** The pull is the dominant load: every session long-polls, and
every commit of a room wakes every waiting pull of that room, each wake a read that acknowledges. The others come at
a person's pace and are not the same mechanism:

- *The read mark* has the pull's write (the monotone clamp: it now shares `Acknowledgement.sequence`) and not its
  shape: its answer is the mark afterwards, which is of the state it is written in, so nothing of it is read at a
  snapshot and answered from there. As a port operation it would be "write and answer what was written", a unit of
  work in all but name. It could share the acknowledgements' block later (the rule and the test store are there); the
  gain is a person's rate, one mark for a batch of displayed messages.
- *A person's report and its end* are conditional writes (a report unless a recent one stands, at most once per third
  of the presence window; an end if a report stands) whose outcome, written or not, decides whether a commit of the
  room is announced. The condition is decided where it is written, and the sight is not monotone. Not this mechanism.

**What every caller relies on, and whether the sentence covers it.**

| Who | What it relies on | Covered by |
|---|---|---|
| The session's client (`PullResult`) | messages above `after` deliverable to it, the newest `limit`, `omitted`, `next` the head; nothing that committed later is returned or passed | the answer; the head bounds the messages |
| The roster and a returning session's `cursor`, read by another request right after a pull (the contract suite's cases in `cursors.ts`) | the acknowledgement, the sight and the activity are there when the pull has answered | "when the call returns" |
| The room list's agents online; the outlooks stored with a post; the absence sweep | the sight and the activity of a pull that answered are read by every later unit | the same; a sweep that marks the participant between a pull's answer and its step makes that pull empty, as a sweep ordered before the pull does on PostgreSQL |
| A waiting pull (`ChatService.pull`: arm the signal, read, wait, read again) | a read that begins after a commit was announced sees that commit; every read records its sight, only the first its activity (R34) | the answer's state is no earlier than the call; an activity that only one pull gives stands |
| Attach of the same session, detach, leave, archive | an acknowledgement recorded before their unit is read by it; once the participant is ended no acknowledgement is written to it, and the next pull is refused | "Acknowledgements" of `ChatTransaction`; "Empty" |
| The caller's standing (`unauthorized` before anything else; nothing written for a caller that no longer stands) | the judgement before anything is decided, whatever the pull finds | `judge` |
| The routes and the live hub on a failing store | a failed pull is raised as the store gave it, nothing is announced | "Failures" |

The first delivery let a store's pull answer from the state before a unit that names its participant while its
acknowledgement followed that unit, which a client with two requests of one session in flight could tell from
PostgreSQL. Its review had the port tightened: section 9.9.

**PostgreSQL: the statement trace.** The method is S2-PB's (section 9.5): the fixture's cluster logs every
statement of the test role, never a parameter; each suite runs in an sbt run of its own; a unit is a transaction of one
session or a statement outside one. Two runs of the tree of `6d9adb66` and two of the slice at `818e1abf` (the commits
after it change test sources, documents and comment lines of `ChatService.scala`), over the eleven PostgreSQL suites
that existed before the slice (258
cases, to which the slice added none; about 168,000 statements and 43,000 units a run; `trace/` in the evidence).

- *The pull path, statement by statement.* A unit of a pull is a transaction whose first statement reads a
  participant by room, owner and session key. Seven shapes occur, the same seven in all four runs
  (`trace/pull-path.txt` has each with its statements in order): the pull that answers (the table's first row: 497
  to 527 times a run); the same with the three statements of the caller's standing (once); a pull without a
  participant (`BEGIN`, the participant, `ROLLBACK`: 12); with a participant that left (and the lock: 7); refused by
  the judgement (and two statements of the standing: 4); one whose participant was ended between its lock and its
  acknowledgement (the `UPDATE` that finds no row, `ROLLBACK`: once); and one the failing store refused after its
  work (the four statements, `ROLLBACK`: 7). The text of the acknowledgement's `UPDATE`, now rendered from the rule,
  is the text it had. Every count is the same in the four runs but that of the answering pull in
  `PostgresSemanticsSuite`, whose racing and polling cases make 388 to 418 of them in a run of either tree.
- *All units.* In every pairing of the four runs every suite has the same shapes (658 in all, `trace/comparison.txt`),
  with one exception that is no statement of the slice: the second run of the slice has in `PostgresLiveSuite` one
  unit that reads the members of two rooms where every other run has two units that read one room each (88 such
  statements in all four runs). It is the live hub's dispatcher, which reads in one unit the members of every room
  announced since it last looked (`LiveHub.dispatch`: `members(batch.keySet)`). Twelve more runs of that suite alone,
  six of each tree (`trace/live-runs.txt`), show the dispatcher's batches vary on both trees: 88 units in nine of
  them, 87 in one of the base and in two of the slice (two commits of one room in one batch, the difference S2-PB's
  record found); the batch of two rooms did not occur again on either tree.
- *Counts.* Seven suites have the same count of every shape in all four runs (`PostgresChatSuite`,
  `PostgresSearchSuite`, `PostgresIndexingPreferenceSuite`, `PostgresAccountRacesSuite`, `PostgresDeclaredIdsSuite`,
  `PostgresStoreFailureSuite`, `PostgresStoreFailureHttpSuite`). `PostgresAccountsSuite`, `PostgresChatStoreSuite`
  and `PostgresLiveSuite` differ by one or two `SET application_name` (a connection opened), the last also by the
  dispatcher's batch above and the one connection reset that goes with a unit less. `PostgresSemanticsSuite` differs
  in five to nine shapes between any two runs, those of one tree included (eight between the two runs of the base).

| Operation on PostgreSQL | Before (`6d9adb66`) | After | What a ClickHouse adapter runs for N such pulls at once |
|---|---|---|---|
| A pull that answers, of a caller the configuration declares (the standing reads no row) | one transaction, four statements between `BEGIN` and `COMMIT`: the participant by room, owner and session key; `SELECT id FROM participants WHERE id=$1 FOR NO KEY UPDATE`; `WITH room AS (…) UPDATE participants p SET acked_seq=GREATEST(p.acked_seq,LEAST($2,room.last_seq)),last_seen_at=$3,activity=COALESCE($4,p.activity) FROM room WHERE p.id=$5 AND p.state='active' RETURNING …`; `SELECT $1 AS head, v.* FROM rooms room LEFT JOIN LATERAL (…)` | the same transaction, the same four statements in the same order | N units that only read, beside each other and outside the queue (in each: the participant, the standing, the room, the messages); then one writing unit for all N: the opening read, the N participants, one block of N rows, the read-back. Each pull answers when the block is committed |
| The same of a caller the account tables hold | seven statements: three of the standing after the lock | the same | as above; the standing is read in the pull's snapshot |
| A pull without a participant of that session | `BEGIN`, the participant, `ROLLBACK` | the same | one unit that only reads; nothing is queued |
| A pull whose participant has left | `BEGIN`, the participant, the lock, `ROLLBACK` | the same | one unit that only reads; nothing is queued |
| A pull whose caller the judgement refuses | `BEGIN`, the participant, the lock, the standing's statements, `ROLLBACK` | the same | one unit that only reads; nothing is queued |
| A pull whose participant another unit ends before the acknowledgement | `BEGIN`, the participant, the lock, the `UPDATE` (no row), `ROLLBACK` | the same | its read; its row of the block is not written (`seen` answers empty there), and the pull answers empty |

**The store that writes later.** `blabber.support.BatchingPullStore` (test sources) wraps the in-memory store: a pull
reads its answer in a unit that only reads (`PullRule.atSnapshot`: one state), queues the decided acknowledgement,
and a step writes every acknowledgement that waits in one unit of work, by `seen`; steps run one at a time; a pull
returns when the step that took its acknowledgement has ended, empty when `seen` found its participant ended, with
the store's failure when the step's unit failed. A case can hold the steps back. As a third leg (`Batching…`) it
runs, unchanged: the service's behavioural contract (`BatchingChatSuite`, 124 cases), the store's contract (10), the
store-failure contracts of the service (10) and of the routes (4), the live hub's contract (30), the account
contract over the routes (16) and the route suite (19; `HttpSuite` takes its store as a parameter for that, its
cases as they were). **Every one of these cases passed on it at the first run**: no caller relied on more than the
port says, and no case needed a change to pass there. That this is no accident of a store that does not really
delay is shown by a mutation below (the store answers before its step: seven of the new cases fail) and by
`BatchingPullSuite`.

**New cases** (three new suites; no existing suite got a case, and no existing case was changed, split or skipped):

- `ChatPullContract`, through the port alone, 7 cases on each of the three stores (`MemoryChatPullSuite`,
  `PostgresChatPullSuite`, `BatchingChatPullSuite`): the answer (head, deliverable, newest `limit`, `omitted`, what
  the participant accepts); the acknowledgement and that the roster, the room list, the absence sweep and a returning
  session read it once the pull has answered; the judgement (once, whatever the pull finds, a throw fails the pull
  and nothing is recorded; empty and nothing recorded without an active participant); twelve pulls of one participant
  at once; a pull followed by its head beside forty posts; a pull the store refused in each of the three classes; a
  pull whose outcome the store could not tell.
- `BatchingPullSuite`, 6 cases with the steps held back at the first delivery (11 after the follow-up, section 9.9,
  which replaced the two that pinned an answer of the state before a post or an attach): three pulls that wait are
  written in one step and none answers before it (through the service); a participant ended in between is
  acknowledged nothing and its pull is empty; four pulls of one participant in one step are written in their order;
  a step that the store fails fails each of its pulls, refused or unknown.

**Cases that pinned a pull as a `transaction` call.** None needed a new assertion. The test stores got the port's
new entry, and each keeps its meaning: `ObservedStore` counts a pull as one unit of work and runs the step after it
(the cases of `PullContract` that count reads are as they were); `FailingChatStore` arms and counts a pull with the
units that may write (`StoreEntry.Transaction`), so the case "an attach, a join, a pull, … that the store refused
leave nothing" fails the pull as before; `HookedStore` and `PostgresSemanticsSuite`'s `InterleavedStore` run the
rule in their own unit of work (`PullRule.asUnit`), behind the same barriers and on the watched connection, so the
PostgreSQL-only cases that count a pull's four statements and interleave after each still do; the stores of
`LimitsContract`, `SearchContract`, `PostgresSearchSuite` and `HttpSuite` forward the pull or run it as their unit,
one line each.

**Mutations** (`mutations/summary.txt` in the evidence, with each diff): 20 changes of behaviour, each
applied alone and reverted. 14 are of product code: the rule judging only once the pull has a participant, never
judging, ignoring the cursor, ignoring the limit; an acknowledgement beyond the head, backwards, overwriting the
activity where none is given, without its sight; `PullRule.asUnit` answering empty for every failed unit; the rule for
a store that writes later writing the cursor as asked and not as decided, answering although the participant had
ended; a participant that is not active acknowledged all the same; the in-memory store's units not exclusive;
PostgreSQL's messages not bounded by the answer's head. 6 are of the test stores: the store that writes later
answering before its step, writing only the first of what waits, calling a failed step written, reading the answer
again after its step; the failing store committing a pull it refuses, not running a pull it fails after its commit.
On the in-memory leg (the new suites on the in-memory store and on the store that writes later) the 19 that apply
each failed at least one new case. On PostgreSQL 13 apply and were run against `PostgresChatPullSuite`: 12 failed
at least one of its cases; the thirteenth (a participant that is not active acknowledged) is met there only by an
interleaving, which the existing case "an archive that commits after a pull found its participant …" of
`PostgresSemanticsSuite` forces, and that case fails under it. Every one of the 27 new cases failed under at least
one mutation on the store it runs on (the matrix at the end of `mutations/summary.txt`). The store that answers
before its step fails seven of the new cases: the legs on that store do meet a store that delays. The case of a
pull beside posts was first written as a free race and was not failed, on the in-memory store, by the rule ignoring
the cursor (forty posts could end before the follower's first pull); it now posts a message once the follower has
answered the one before, and fails under that mutation on every store.

**For the ClickHouse adapter (S2-B).** `pull` is `PullRule.atSnapshot` in a unit that only reads (the engine's
`read`: one snapshot, outside the queue), then a queue of `Decided`, then one writing unit that calls
`Decided.written(unit, judge)` for each and commits one block; each pull returns when its block is committed, with
the outcome `written` gave it (section 9.9: the answer, nothing, or what the judgement threw at a pull decided
again). A block refused for another writer may be
made again by the adapter itself, the participants read again (acknowledgements commute with every unit that does
not end their participant; the pulls need not fail), or its pulls fail `conflict-with-writer`, which the routes
answer with `Retry-After: 1`; a step is bounded by the block's bounds (one row a pull). The read unit must answer
every call from one state, which the port does not require of `read` in general. `BatchingPullStore` is not
cancelable from its read to its step's end, as PostgreSQL's transaction is not once admitted: what a pull decided
is written although its client went away. The suites named `Batching…` are the ones to run on the adapter;
`BatchingPullSuite` needs a way to hold the adapter's steps, or stays on the test store. The read mark and a
person's report stay writing units of the queue.

**Found, and not changed.**

- The port says nothing of cancellation. A pull whose client goes away is recorded on PostgreSQL (the JDBC runtime
  defers cancellation to the end of the transaction) and on the test store; the wire contract does not speak of it.
- The wire contract's "One state of the store gives the room head, the acknowledgement and the messages" is more
  than PostgreSQL gives when retention deletes between a pull's two statements (the head is then of an earlier state
  than the messages; a case of `PostgresSemanticsSuite` pins it). The port's sentence is the weaker one; the contract
  text is its owner's.
- `Pending` said "All of it is one state of the store": true of the messages and the count, the head being the one
  the read was given. Its Scaladoc now says so.

### 9.9 Follow-up of the review of S2-PB2 (2026-12-01)

The slice was approved at `c3069628` with six advisories and merged (`6434479b`); the follow-up is `6434479b..HEAD`
of `agent/blabber-coarse-pull`, one commit an advisory. PostgreSQL's adapter is untouched.

**ADV-4: the port permitted what a client can tell apart.** The first delivery let a store answer a pull from the
state before a unit of work that names its participant and write the acknowledgement after that unit. With an attach
of the same session in flight the attach is then given a cursor without the pull's acknowledgement, and the pull
answers what the participant accepted before the attach: PostgreSQL never gives the two together
(`PostgresSemanticsSuite`, "a pull applies what its participant accepts now"). The sentence of `ChatStore.pull` now:

> A pull and a unit of work that names its participant or writes it otherwise than by an acknowledgement (an attach
> of its session, a detach, an archive, the absence sweep, retention's deletion of it) take effect one after the
> other: that unit reads the pull's acknowledgement, or the pull is decided wholly after that unit, its caller judged
> and its participant, the head and the messages read as that unit left them or later. So a pull is as if it had
> been one unit of work at the moment its acknowledgement is written, in everything it reads of its participant: the
> session it is bound to, whether it is active, what it accepts.

- *What may still differ between the answer's state and the acknowledgement's*, where a store writes later:
  acknowledgements, of this participant or of others; a post, whose message lies above the answer's head and is
  neither returned nor passed; retention, so that a message it deleted in between can still be in the answer.
- *Why no client can tell.* None of the three is ordered with a pull on PostgreSQL either. A pull's transaction
  reads the head in its acknowledgement's statement and commits later; a post or a retention pass commits in
  between, waiting for nothing of the pull, and under READ COMMITTED the post reads the participants without the
  pull's uncommitted acknowledgement while the pull does not read the post's message: both halves occur there. And
  no answer of a pull depends on an acknowledgement, so pulls show no order among themselves beyond what the port
  says of pulls of one participant.
- *How a store that writes later keeps it* (`PullRule.Decided.written(unit, judge)`, the rule's one place for it): in
  the unit that writes, the answer stands where the participant of the session is as the answer's state had it in
  everything but what acknowledgements write (`Acknowledgement.alone`) and the head of the room is the answer's;
  otherwise the pull is decided again there, as one unit of work decides it. `judge` is then called again, as
  PostgreSQL judges after its wait for the participant's row; what it throws fails that pull alone, of which nothing
  was written, and the unit goes on with the other pulls.
- *Found: the participant alone is not enough to compare.* A session that attaches again as it is, at the instant
  of its last attach, changes no value of its participant (a case shows it: the participant read after such an
  attach equals the one before but for its sight). With a message stored before that attach, the attach reports a
  head the pull's answer does not have and a cursor without the pull's acknowledgement, which PostgreSQL's row lock
  excludes. The rule cannot see that a participant was named unless something changed, so it asks the head too, and
  therefore decides a pull again whenever a message was stored between its answer and its acknowledgement: more
  often than the port requires. An adapter that can tell from the versions of the participant's row that only
  acknowledgements wrote it since the answer's state could keep the answer although the head moved; that second
  form belongs in `PullRule`, with a case, when S2-B has measured the need (under steady posting the form of today
  decides the room's waiting pulls again inside the writer queue).
- *Where PostgreSQL itself gives less than the wire contract's "one state of the store gives the room head, the
  acknowledgement and the messages"*; the port is worded as what it gives: (1) retention between a pull's two
  statements: a message deleted after the head was read is not returned although `next` passes it (pinned by "a read
  is one state of the database …"); (2) the acknowledgement can be read only once the pull has committed, by which
  time the head can be beyond `next`, and a post in between stores outlooks decided without it; (3) the caller is
  judged in a statement before the acknowledgement's, so a credential that ends between the two is not noticed by
  the pull (the route checks once more before it answers).
- *Cases.* `BatchingPullSuite`, the steps held: an attach of the session between a pull's answer and its step is
  given a cursor without the pull's acknowledgement, and the pull is decided again after it, judged twice, answering
  by what the participant accepts now (this replaces the case that pinned the answer of the state before); a
  message stored in between, and the session that attaches again as it is after such a message, likewise (the
  first replaces the case that pinned a head older than the room's at the write). `ChatPullContract`, on the three
  stores: a pull and an attach of its session at the same time, twenty rounds, meet only the two outcomes of the two
  orders (the attach has the pull's acknowledgement and the pull answered what was accepted then; or neither). On
  PostgreSQL and in memory the pull is one unit of work: there the case shows that the participant's exclusion
  leaves no third outcome, in whichever order a round falls; what forces the order on PostgreSQL is the existing
  interleaved case.

**ADV-1: what takes effect between a pull's answer and its step, through the service.** `BatchingPullSuite`, the
steps held, through `ChatService`: a post between a waiting pull's empty answer and its step is returned by the same
request without the clock moving; a detach or an archive there ends the pull forbidden with nothing recorded; a
credential that ends there leaves a pull that nothing else touched answered and recorded (it was judged while its
caller stood, as on PostgreSQL after the judgement's statement), and one that is decided again judged again,
refused, with nothing recorded. The README no longer says that the legs on that store show that no caller relies
on more than the port says: they show that every case holds when a pull's acknowledgement is written in a unit after
the one that read its answer, and place nothing between the two; the held cases do.

**ADV-2: cancellation.** The port: a pull whose caller is cancelled leaves its whole acknowledgement or nothing and
never gives an answer without it; a store may defer the cancellation until what the pull decided is written. A held
case cancels a queued pull: the cancellation does not end and no unit reads the acknowledgement until the release;
then it is recorded whole. `EmberSuite` gets no leg on that store: a disconnect cancels a pull where it waits
outside the store, between two reads, on every store alike, and its cases measure real sockets in real time.

**ADV-3: the failure meets the step.** `StoreAdapter.around` puts a case's failing store under the store that writes
later: the batching legs of `StoreFailureContract`, `StoreFailureHttpContract` and of the two failure cases of
`ChatPullContract` are `BatchingPullStore` over `FailingChatStore`, so an armed refusal of a pull is the refusal of
the unit that writes the acknowledgements. `BatchingRoutesSuite`: two requests whose acknowledgements one step took
are each answered as that step ended (another writer: `503`, `Retry-After: 1`, no line; too large: an outage's
answer and a line each; made: `200`).

**ADV-5.** The port says outright that the answer's state holds what every unit of work, and every pull, that ended
before the call began wrote.

**ADV-6.** `PullRule` says that which messages of its window a pull returns is selected by `ChatReads.pending`, each
store's own query, held together by the cases that run on all stores and not by a call; the rule decides what that
read is asked. `MemoryChatStore.seen` no longer filters the active participant before it asks the rule, which
answers nothing for one that is not.

**Mutations of the follow-up** (`mutations/summary-followup.txt`). 26 changes of behaviour, each applied alone and reverted: 18
of product code (those of the first round that still apply, and for the follow-up: the writing unit never deciding
again; not comparing the participant; not asking the head; deciding again without the judgement; answering nothing
where it would decide again; keeping the earlier answer unconditionally; the rule delivering by the participant as
first read; the routes answering a unit refused for another writer as an outage) and 8 of the test stores (the store
that writes later answering before its step, giving every pull of a step the first one's outcome, calling a failed
step written, letting a queued pull be cancelled; the failing store's two). All 36 cases of the five suites of a
pull (8 of `ChatPullContract` on each store, 11 of `BatchingPullSuite`, 1 of `BatchingRoutesSuite`) failed under at
least one. The case of a pull and an attach at the same time fails in memory under units that do not exclude each
other and under the rule ignoring the cursor, on the store that writes later under four of the mutations of the
writing unit, and on PostgreSQL under the rule delivering by the participant as first read (races: a run could pass
by chance; the held cases and PostgreSQL's interleaved case force the order). One mutation fails none of these
cases: a participant that is not active acknowledged all the same, which the rule's decision at the write now
catches before the store's guard is reached; it fails the base's store-contract case of `seen` and, on PostgreSQL,
the interleaved case of `PostgresSemanticsSuite`.

**Trace.** One more run of the statement trace of the eleven PostgreSQL suites, on the follow-up's tree
(`b96da7f5`; `trace/after3`, `trace/comparison-followup.txt`, `trace/pull-path-followup.txt`), against both runs of
the tree of `6d9adb66`: every suite has the same shapes (658); the pull path has the same seven shapes, statement by
statement, with the same counts but for the answering pull in `PostgresSemanticsSuite`'s racing cases (393, 398 and
415); two suites differ by one `SET application_name`, `PostgresSemanticsSuite` in seven or eight shapes of its
racing cases.

**Counts.** Blabber's runner: 38 suites, 967 cases (37 and 958 before the follow-up): `BatchingRoutesSuite` (1 case), one
case more in `ChatPullContract` on each of its three stores, and `BatchingPullSuite` with 11 cases in place of 6.

### 9.10 The storage composition and Blabber's remaining PostgreSQL pieces (slice B2, 2026-12-02)

Branch `agent/blabber-storage-composition`, from `dfd5d4f5`. The specification is section 1 of Blabber's design on the
engine (`20261202-0055-blabber-clickhouse-design.md`). Changed: `blabber/` and two additions of `shared/service-auth`.
No configuration key and no statement of PostgreSQL changes. Evidence:
`.local/storage-ports/evidence/blabber-storage-composition/` (index `verification.txt`).

**The composition.** `blabber.storage.BlabberStorage`, built once by `Main`: `chat`, `background`, `accounts`,
`declared(check)`, `declaredIds`, `index`, `migrate`. Its sentence beyond its members': what must change together is
one unit of work of the store. `PostgresBlabberStorage` (with `PostgresChatStore`, the only PostgreSQL classes) and
`MemoryBlabberStorage` (main code). `blabber.auth`, `blabber.retrieval` and `blabber.application` name no `java.sql`,
`Jdbc` or `Postgres` type (`boundary-grep.txt`). Where it differs from the design's 1.2, and why:

- A storage is built with the rule of a caller's standing, which reads the published configuration, and the account
  layer is built on the storage's accounts: the published configuration is a value of its own (`PublishedAuth`) that
  exists before both.
- `declared` takes the rule's check, `(DeclaredIdRecords, BlabberAuth) => Unit`, and not the rule's object: a case can
  then give it a step that writes the record and refuses afterwards, which the product's rule never does (it refuses
  before it writes, and the shared check precedes it), so that the sentence "a refused installation writes nothing"
  is shown on each store by a case that fails when it is broken.
- `declaredIds` is new: the record read in a unit that only reads, for the contract and for an export.
- `MemoryAccountStorage` takes the composition's lock as `MemoryMonitor` (a `unit` to run in, and whether the caller
  holds it), not as a bare object: the record of declared ids is a map of the composition that must be replaced when
  the installing unit ends and never when it throws, which only the code that brackets the unit can do in one step.
- `SharedAccountStorage.reads(connection)` is a member of the storage, beside its private class, so the PostgreSQL
  chat store is built with the rule and the account storage.

**Piece by piece.**

| Piece | Port | Sentence | Contract (memory and PostgreSQL) |
|---|---|---|---|
| 1, declared ids | `DeclaredIdRecords` (`recorded`, `install`, `reinstate`, `remove`, `ownsChatData`), asked by `DeclaredIds.check`; `BlabberStorage.declared`, `declaredIds` | the rule's reads, its refusal and its writes are one unit of work with the shared check and the reconciliation; of two installations one reads the record the other left, or fails `conflict-with-writer` | `DeclaredIdsContract`, 6 cases a leg: the three of `PostgresDeclaredIdsSuite` (moved, assertions unchanged); a refused installation, by the rule and by the shared check; a refused step of the record; two installations at once, 25 rounds |
| 2, retained identities | none new: the function behind the account storages' `history` is the backend's | true exactly while a room (creator, archiver), a participant, a message or a recipient names the id, read in the unit that asks | `ChatIdentitiesContract`, 3 cases a leg: each of the five places against a sign-up (`username-unavailable`); **what retention removed is retained no longer** (the one case owner decision Q294 would restate); a room's creator and archiver stay |
| 3, the standing | `blabber.auth.Standing(current).in(reads: AccountReads): CallerStanding`, given the account reads of its own unit by each chat store | `ChatReads.standing`, unchanged | `StandingContract`, 8 cases a leg: a configured token, an issued token, a browser session, each ended and of a disabled account; the administrator's role on a session only; another authority under one secret; a reload between two judgements (between units, and inside one: a reload that cannot be loaded is published without a unit of the store); a unit that judges where no second unit can begin (PostgreSQL: a pool of one connection); sign-ups beside chat requests |
| 4, 5 | `BlabberStorage.index`, `migrate` | the members' own | the existing suites |

`AccountsContract`'s cases on callers that stood at the route's last check run on the product's rule on every leg: the
test class `MemoryStanding` is gone. The in-memory legs of the route suites install with the rule on declared ids, as
`Main` does (they installed `Reconciled` before).

**One lock.** `MemoryBlabberStorage` owns the lock under which every unit of its chat store and of its account storage
runs. Inside a chat unit the standing reads the account rows through `MemoryAccountStorage.held`; inside an account
unit the identities read the chat state through `MemoryChatStore.owns`; both refuse a caller that does not hold the
lock, and neither opens a unit. The case: twelve sign-ups (alternately a name chat data holds and a fresh one) beside
pulls and history reads of an issued token until the sign-ups end, with the answers asserted; if the two do not end
within 30 s it fails saying that a unit of the accounts and a unit of the chat wait for each other, and releases its
routes behind itself.

**PostgreSQL's statements**, by the method of 9.5 (two runs of `dfd5d4f5`, two of `d26b208e`, twelve suites, about
172,000 statements and 45,000 units a run): eleven suites have the same unit shapes in every pairing; counts differ
only where they differ between two runs of one tree. `PostgresDeclaredIdsSuite` has three more cases; its three moved
cases alone, on a fresh fixture for each tree: 114 units against 114, 21 shapes with equal counts, and one unit of the
fixture replaced (the suite's own `INSERT INTO rooms` by the port's `lockOrCreateRoom`).

**Mutations** (`mutations/`, 17, each applied alone and reverted): the standing through a transaction of its own
(PostgreSQL: the pool-of-one case fails) and kept from an earlier unit (memory: six cases, and `AccountsContract`'s
case on both in-memory legs); each of the five places dropped, on each store (the five-places case fails ten times);
the rule in a transaction or unit of its own before the installation (both stores), and the in-memory record written
in place; two locks with direct reads (every case fails at once, refused by the guards) and two locks with a unit of
the other store for each read (the concurrent case fails after 30 s with its message; the other seven pass).

**Found, not changed.**

- `blabber.http.Standing` (a live session's role) and `blabber.auth.Standing` (the design's name) are two types.
- The in-memory index still takes `indexed: String => Boolean` from its builder and does not read the accounts'
  indexing preferences, which the PostgreSQL index does in its statements: the preference's cases stay PostgreSQL-only.
- `MemoryAccountStorage`'s refusal of a unit inside a unit of its own cannot be reached through its `IO` entries: a
  unit started inside another runs on another thread and waits for the lock. No case holds it.
- Two reloads at once through one `AccountLayer` are installed one after the other and published in an order of their
  own; production runs one reload loop.
- On a store of one lock or one queue no unit of the accounts can end while a chat unit is open, so "a reload inside
  a unit" exists as a case only in the form that needs no unit (a reload that cannot be loaded); PostgreSQL's lock
  waits stay in `PostgresAccountRacesSuite`.

### 9.11 B2 on the integration branch, with its review's three advisories (2026-12-02)

Merged `agent/storage-ports-2` at `455be7d1` (S2-M's account transfer, G4, the engine's request limits). Evidence:
`.local/storage-ports/evidence/blabber-storage-composition/merge/`.

- **A1, the lock of the in-memory snapshot and import.** S2-M added `exported`, `imported` and `holdsNothing` to
  `MemoryAccountStorage` under the object's own monitor; B2 had moved every unit of the class to the monitor it is given
  (`MemoryMonitor`). The one hand-resolved file of the merge: `exported` and `holdsNothing` read under `monitor.unit`,
  `imported` is the private unit (the monitor and the refusal of a unit inside a unit). Kept as they came, the three
  compile and take another lock than the units do, in a composition none of its lock at all. Two cases of the
  in-memory side of the account transfer (`MemoryToMemoryAccountTransferSuite`) hold a unit open by latches and ask
  from other threads: each call waits for the thread of the open unit (a transaction of the storage; a unit of a
  composition's lock that is none of the storage's), and what it then answers is of the rows as that unit left them.
  Under the textual resolution both fail; the contract's three cases of one thread pass.
- **A2, `background` and `index` as the product builds them.** No suite read either member. `BlabberStorageContract`
  builds the service over `storage.chat` and `storage.background` and a worker over `storage.index`: on both
  compositions retention through `background` deletes what a request stored; in memory `index` is empty and `migrate`
  keeps what the store holds; on PostgreSQL, through the companion's constructor that `Main` calls and the storage's own
  `migrate`, `index` is there exactly with an embedding profile (a worker over it embeds a post), and with one request
  connection and no queue, held by an open unit of `chat`, the worker through `index` and retention through
  `background` go on while a further request is refused `admission-full`. Five mutations (the condition inverted, the
  index on the request admission, `background` the request store, in memory another store and a present index) each
  fail the case that guards the member.
- **A3.** `shared/service-auth/README.md` shows Blabber's wiring through `BlabberStorage.accounts` and `declared`, and
  has rows for `MemoryMonitor`, `checked`, `held` and `SharedAccountStorage.reads(connection)`, each with its sentence
  and its user.

### 9.12 Blabber's ports as the ClickHouse adapter needs them (slice S2-PB3, 2026-12-02)

Branch `agent/blabber-ports-second-store-3`, from `d5802c65`, merged with the integration branch at `f8e6ac43` (R1).
The specification is Blabber's design on the engine (`20261202-0055-blabber-clickhouse-design.md`): 2.6 (a) to (c),
2.8 items 1 to 4, the row S2-PB3 of its section 8 and, in its section 13, item 5. Not in the slice: the sentence of
the retained identities (2.8 item 5, owner decision Q294), which is as B2 built it; R1's `purgeAll` and id prefixes;
a person's report as an operation. Changed: `blabber/` and this section. No statement of PostgreSQL changed.
Evidence: `.local/storage-ports/evidence/blabber-ports-second-store-3/` (index `verification.txt`).

**1. A pull that a store records later: what the store knows, and what it writes.**

`PullRule.Decided.written(unit, judge, since)` takes what the store knows of the pull's participant between the
answer's state and the unit that writes (`PullRule.Since`), and in every form gives `seen` the reach decided in the
answer's state (`Decided.reach`, the smaller of the cursor and the answer's head), never the cursor.

| `Since` | The answer stands | Who says it |
|---|---|---|
| `Unknown` | where the participant is as the answer's state had it in everything but what acknowledgements write, and the head of the room is the answer's (the form of 9.9) | a store that knows nothing: the test store's first mode |
| `OnlyAcknowledgements` | always: the store vouches that no unit wrote the participant otherwise than by an acknowledgement since the answer's state, whatever the head has become | the test store's second mode; the adapter, from the count it keeps with the participant's row (S2-B2) |
| `Written` | never: the pull is decided again in the unit that writes, its caller judged again | the same two, when the mark differs or the participant is gone |

- *Why the reach.* `seen` bounds what it is given by the head of the unit that writes. Under `Unknown` that head is
  the answer's, so the cursor and the reach record the same. Under `OnlyAcknowledgements` the head can have moved: a
  pull with a cursor beyond the answer's head H, given to `seen` as asked after a post stored H + 1, is recorded at
  H + 1 although it answered `next` = H, and a session that attaches again is given H + 1 for its cursor and never
  receives that message. The design's review found it, not a case; the cases below hold it now.
- *The port, as it now reads* (`ChatStore.pull`). "The acknowledgement": *a store that writes it in a later state
  than the answer's writes that smaller value, which the answer's state decided, and never `after`*. "One step for
  its participant": *a pull and a unit of work that writes its participant otherwise than by an acknowledgement (an
  attach of its session, also one that changes no value of the participant; a detach, an archive, the absence sweep,
  retention's deletion of it) take effect one after the other: that unit reads the pull's acknowledgement, or the
  pull is decided wholly after that unit, its caller judged and its participant, the head and the messages read as
  that unit left them or later.* A unit that names a participant (`lockParticipants`) and writes nothing of it is
  ordered with a pull *where the store excludes by making the later of the two wait*, and a store that orders its
  units where it writes need not order it; so *a unit of work that answers from a participant's acknowledged state
  and is to be ordered with that participant's pulls writes the participant*. `judge` is called *again each time a
  store decides the pull again*. `reattach` says that it is such a write whatever it changes; `seen` and
  `lockParticipants` say their part. `Decided.written` states what its unit must be (its reads of the participant
  and of the room and its write take effect as of one state, or it fails `conflict-with-writer`; a unit of a store
  that locks is that only after `lockParticipants`, which `written` does not call before it reads) and that a store
  which makes the writing unit again calls it again for every pull, the earlier outcomes void.
- *This narrows one sentence, and by how much.* Before, the port ordered a pull also with a unit that only names its
  participant. PostgreSQL still does, by the row lock. Read in `ChatService`: the units that name an agent session's
  participant and write nothing of it are a refused attach or detach, whose refusal answers nothing of the
  participant, and an archive that finds the room as requested, which answers the room; the one unit that answers a
  participant's acknowledged sequence, an attach of its session, writes it (`reattach`). No caller relied on the
  order by naming, and none may from now on.
- *What each store does.* PostgreSQL and the in-memory store run a pull as one unit of work (`PullRule.asUnit`) and
  never call `written`: their code is untouched by this item. `BatchingPullStore` (test sources) has two modes.
  `over`, as before: `Since.Unknown`. `marking`: a count for each participant, raised by every call of a unit it
  forwards that writes the participant otherwise than by an acknowledgement (`insertParticipant`, `reattach`,
  `rejoin`, `leave`, and what an `absent` or an `expire` changed, read before and after); the counts of a unit are
  applied as the last thing its work does, under the in-memory store's lock, and a pull's mark is taken before its
  answer is read. The legs named `Batching…` stay on the first mode.
- *Cases.* `BatchingPullSuite` (the first mode, 14 cases: its 11 and 3 new) and `BatchingPullByMarkSuite` (the
  second, 15), the steps held. In both modes: the eight cases of 9.9 that place a detach, an archive, an attach, a
  participant ended, pulls of one participant, a cancellation and a failed step; a cursor beyond the head with a
  message stored in the gap (through the service: what the roster shows and the cursor a returning session is given
  are the answer's `next`, 1 by the mark and 2 where the pull is decided again, and pulled on from there the session
  meets the message unless that `next` passed it); an attach of the session as it is, with a message before it and
  with none; a detach or the absence sweep with the end of the pull's credential (the pull is decided again and
  refused as unauthorized, not as forbidden, which would tell of the room). Of the first mode alone, as they were:
  a message in the gap (decided again), the service's waiting pull (the post returned by the same read), the end of
  a credential. Of the second alone: a message in the gap (the answer stands, the message neither returned nor
  passed, the acknowledgement as decided with the answer, the caller judged once); the service's waiting pull (the
  answer stands empty and the commit's signal wakes the read that returns the post: two steps); the end of a
  credential (beside a message the pull stands and is recorded at the answer's head; after an attach it is decided
  again and refused); the rule under a store that vouches wrongly. `ChatPullContract` has one case more on every
  leg, and a fourth leg, the second mode (`BatchingByMarkChatPullSuite`, 9 cases): beside posts, a pull whose cursor
  is beyond the head leaves exactly the head it answers acknowledged. On PostgreSQL what forces a post between a
  pull's statements is the existing case of `PostgresSemanticsSuite` ("a pull's acknowledgement belongs to the state
  of its answer …"); in memory nothing can fall there.
- *Failing first* (`failing-first/item1-*`). With `written` ignoring `since` (the rule of 9.9): five cases of the
  second mode fail, each because the pull was decided again. With `since` honoured and the cursor given to `seen`
  (the design's first version): the cursor beyond the head (the roster shows 2 and the attach is given 2 where the
  answer's `next` is 1, and the session never meets message 2), the credential's case (recorded at 2), and the
  contract's case on the second mode's leg (17 of its 163 pulls left a head above their answer's). With the reach:
  none.
- *Where the code and the design differ.* (i) 2.6 (a) keeps the credential's case "unchanged" in the new form; its
  second half stores a message to make the pull be decided again, and by the mark the answer then stands: the case
  stays for the first mode, and the second has its own. (ii) "`Unknown` is today's form" is so, and that form does
  not keep the sentence as it is now worded for one unit, a session that attaches again as it is at the instant of
  its last attach with no message stored since: the pull then stands, its caller judged before the attach and not
  again. `Since.Unknown` says so, a case pins it (judged once there, twice by the mark), and only the test store's
  first mode uses the form. (iii) "Neither order has a case": the order of the counts has one by race, the
  contract's case of a pull and an attach at once on the second mode's leg (mutations, below).

**2. `ChatTransaction.indexSources(sources)`.** *`indexSource` of each of `sources`, in their order, as one call:
what the index holds afterwards, and what it refuses, are those of the calls made one after another, and nothing
else. A store may ask its index which of the sources it holds as projected already and write the others alone …
Nothing for no source.* PostgreSQL and the in-memory store run `indexSource` for each, PostgreSQL the statements it
ran. `SearchService.reproject` gives each batch in one call (`MessageIndexer.reproject(transaction, room,
messages)`) and asks the index nothing for a batch without a Chat message.

- *Cases*, on memory, PostgreSQL and the batching leg. `ChatStoreContract`: every source of a call is found; of two
  projections of one source in one call (two versions) the later is what the index holds; no source changes
  nothing; nothing of a unit whose work threw is kept. `SearchContract`, through `StoreAdapter.around` over a store
  that notes each unit's calls of the index (`IndexCallsStore`): a start over a room of a System message and 259
  Chat messages and a room without a message is two reads and four units of work, which call the index once with
  the 256 sources of the first batch in their order, once with the three of the second, and not at all in the unit
  that finds no more and in the empty room's; `indexSource` is never called; all 259 are found.
- *Failing first* (`failing-first/item2-*`): with the port's call in place and `reproject` as it was, the start's
  case fails on the three legs (256 calls of `indexSource` in a unit where one call of `indexSources` is expected).
- *For S2-B3.* By the sentence a later projection of an id in one call replaces an earlier one. The shared index's
  `outstanding` refuses an id given twice (`invalid`): an adapter that asks it reduces a call to the last projection
  of each id first. The service gives no id twice.

**3. The cases of retention in parts take their test store through `StoreAdapter.around`** (2.6 (c)):
`StoreFailureContract`'s "a store that deletes what retention names in parts …" and `ChatStoreContract`'s "a store
that deletes one row a call …". On the batching leg `RowByRowExpiryStore` is now under the store that writes later.
The design says that store was "no longer on top" in the first; it was not in the case at all (the case built its
world on the row-by-row store over the failing store, which the leg's store stands on). Shown by a probe that is not
committed (`failing-first/item3-*`): with the later-writing store refusing every pull, the case passed on the
batching leg before the arrangement and fails with it. No assertion of either case tells the two arrangements on
this test store; both hold on each.

**4. `storage.RowChecks`**: what the schema refuses of a room, a participant or a message by the row alone, one
object for the stores without a schema (`room`, `participant`, `message`, each answering the invariant broken by the
name the in-memory store's refusal gives it). `MemoryChatStore` asks it where it had the checks itself; what takes
other rows to decide stays the store's. The port's list of invariants names the room's shape and the recipient.

- *The in-memory store's refusals are unchanged*: the contract's case below printed, by a probe that is not
  committed, the class and message of each refusal before and after the move: 46 lines on the two in-memory legs,
  the same (`failing-first/item4-A-…`, `item4-B-…`).
- *Cases.* `ChatStoreContract`, three legs: twenty-four writes whose row breaks an invariant by itself (a room's id
  and retention; six departures of an agent session and five of a person; ten of a message; a recipient named
  twice), each in a unit of work of its own that first changes the topic: each is refused, nothing of any unit is
  left, and the rows as they should be are kept. PostgreSQL's server named the constraint for each
  (`failing-first/item4-postgres-what-the-schema-refused.on-9ea309dc.txt`: `rooms_id_check`,
  `rooms_retention_days_check`, the two kind checks of `participants`, three checks of `messages`, the recipients'
  primary key). `RowChecksSuite`, without a store: every clause, also the two that no primitive of the port can ask
  a store to break (a participant that left without a time; a report on an agent session).

**PostgreSQL's statements**, by the method of 9.5, over its fifteen suites (about 194,000 to 198,000 statements and
52,000 units a run of the base, 842 unit shapes; `trace/`, `comparison.txt`). Two runs of `d5802c65`; one run after
each item (`94d0d957`, `5a828146`, `7db2049d`); two of the last change of code (`14da83be`); one of the integration
head `f8e6ac43` and one of the merge (`9ea309dc`).

- Twelve suites got no case. Eleven of them have the same shapes in every pairing of the runs, and seven the same
  count of every shape in all runs: `PostgresSearchSuite` (8,735 units, 127 shapes: the projection at start with a
  profile and without one), `PostgresIndexingPreferenceSuite`, `PostgresStoreFailureSuite` (the projection's case),
  `PostgresStoreFailureHttpSuite`, `PostgresAccountRacesSuite`, `PostgresChatIdentitiesSuite` and
  `PostgresBlabberStorageSuite`. `PostgresAccountsSuite` differs by one `SET application_name`;
  `PostgresLiveSuite`, `PostgresSemanticsSuite` and `PostgresStandingSuite` differ in the counts of their racing and
  polling cases between any two runs, those of one tree included.
- The twelfth, `PostgresDeclaredIdsSuite`, has shapes that differ between two runs of one tree: its case of two
  installations at once installs a directory whose size follows which installation came first, so the loops of the
  installing transaction have other lengths (87 and 92 shapes in the base's two runs). With every run of one
  repeated statement written once it has the same 32 shapes in every pairing.
- Three suites got cases (`PostgresChatSuite` one, `PostgresChatStoreSuite` two, `PostgresChatPullSuite` one). Run
  on the slice's tree without those cases (a filter of test names), each is the first run of the base in every
  shape and every count: 13,745 units and 108 shapes, 746 and 33, 1,545 and 24. With them no shape is lost; the new
  ones are the new cases': the two batches of the start's case (256 and three projections in one transaction), and
  thirteen of the store's contract (the unit that appends three messages, the calls of `indexSources`, the refused
  units).
- The merge with R1 changes none of this: the integration head against the base, and the merge against the slice's
  own runs, have the same shapes suite by suite.

**Mutations** (`mutations/summary.txt`; 52, each applied alone on `14da83be` and reverted, 50 failing at least one
case, and every new case failing under at least one on each leg it runs on).

- *The pull* (18). `written` given the cursor, and the reach taken against the head of the unit that writes: each
  fails the cursor beyond the head and the credential's case of the second mode and the contract's case on its leg;
  no case of the first mode can fail them, the heads being equal there, and none does. The store vouching whatever
  its mark, and `written` standing under `Written`: the attach cases, the credential's and the detach's, and the
  contract's case of a pull and an attach at once. The store never vouching: the four held cases in which an answer
  stands, and the contract's case of one judgement a pull. A mark blind to a `reattach`, to a `leave`, to an
  `absent`: the cases that place each. Those of 9.9 that
  still apply (never deciding again, not comparing the participant, not asking the head, deciding again unjudged,
  answering nothing where it would decide again, answering although the participant had ended) fail cases of the
  mode they concern; the last is met only under a store that vouches wrongly, which has its case. The rule
  acknowledging the cursor without the head fails the contract's new case on all four legs.
- *Two fail no case, and one fails where the design expected none.* The test store's mark taken after the read: no
  case in seven runs (argued in its Scaladoc). What an `expire` deleted not counted: no case can tell, since what
  retention deletes has left before by a write that is counted. The counts applied after the unit's end instead of
  inside it: the contract's case of a pull and an attach at once failed on the second mode's leg in seven runs of
  seven.
- *`indexSources`* (8): a store that skips the last source or reverses the order (in memory, and PostgreSQL) fails
  the store's contract on its leg; `reproject` calling `indexSource` for each message, leaving out a batch's last,
  reversing a batch or calling for an empty batch fails the start's case on the three legs.
- *The row checks* (26): each of the 22 clauses dropped from the object fails `RowChecksSuite` and, for the 20 that
  a primitive can ask for, the contract's case on the two in-memory legs; the in-memory store not asking the object
  (three) fails the contract's case; PostgreSQL's schema without one check fails it on PostgreSQL.

**Counts.** Blabber's runner: 48 suites and 1,048 cases (45 and 1,006 at `d5802c65`), on PostgreSQL 15 and 288
(284), in memory and without a store 33 and 760 (722). New suites: `BatchingPullByMarkSuite` 15,
`BatchingByMarkChatPullSuite` 9, `RowChecksSuite` 3. `BatchingPullSuite` has 14 (11); `ChatPullContract` and the
service's contract one case more and `ChatStoreContract` two more on each of their three legs.

**Cases whose text changed**, none in an assertion (`cases-unchanged.txt` compares every case of the four changed
files with the base): three cases of `BatchingPullSuite` are registered for the first mode alone (`comparing` for
`check`); its case of a failed step builds its store in the suite's mode (one line); the two cases of item 3 take
their store through the adapter (four lines and seven).

**Found, not changed.**

- The in-memory store accepted two writes that PostgreSQL's schema refuses and that a primitive of the port can ask
  for, an agent session inserted with a negative acknowledged sequence and a System message with a request id
  (`found-memory-accepts-what-the-schema-refuses.txt`), and had one direction of
  `(state = 'left') = (left_at IS NOT NULL)`. Closed in the follow-up below.
- A write that PostgreSQL's schema refuses fails its unit with the JDBC runtime's `database-unavailable`, which
  carries no class: a caller takes it for an unknown outcome. As before the slice.
- `ChatStoreContract`'s two cases over `FailingChatStore` still put it on top of the leg's store; they make no pull.
- `Since.Unknown`'s one unit, (ii) above.

**Follow-up of the review** (approved at `d466852b` with three advisories; evidence in `followup/`; merged with the
integration branch at `25bbf6e7`).

- **ADV-3, a start's memory.** The statements were unchanged, but `reproject` built every projection of a batch
  before its one call, where one projection at a time was alive before the slice: a start over a full batch of the
  largest permitted bodies held 256 projections at once. A probe counts what each call of the index is given at a
  start over one room of 256 messages of 16,384 bytes: on `d5802c65` 256 calls of one projection and 16,384 bytes;
  on `d466852b` one call of 256 projections and 4,194,304 bytes; now four calls of 64 projections and 1,048,576
  bytes. `MessageIndexer.PartBodyBytes` is 1 MiB, the largest body `limits.bodyBytes` permits: a call is given the
  projections of at most as much text as one projection could hold before the slice, whatever the configuration (at
  the largest bodies a part is one message), and a batch of ordinary messages is one part (256 bodies of 4 KiB weigh
  the bound). A batch heavier than the bound is handed over in parts within it, or of one message, each built,
  passed and released before the next, in the batch's one unit and in the messages' order. The port's sentence of
  `indexSources` and the README say *once a batch, or once for each part of a batch whose bodies are heavier together
  than the caller's bound*. `SearchContract`, three legs: eight bodies of 2.8 MiB in one batch are four calls of 3,
  3, 1 and 1 projections in one unit of work, none above the bound; the case of 259 ordinary messages is as it was.
  With the bound removed the heavy case fails on the three legs. PostgreSQL's trace (`followup/trace/`): one run of
  the fifteen suites on `aae262d9` against the delivered tree's: no shape lost, `PostgresSearchSuite` and
  `PostgresStoreFailureSuite` identical in every count; `PostgresChatSuite` run without the heavy case is identical
  to the delivered tree's in every shape and count (14,567 units, 110 shapes, the start of 259 messages among them);
  the heavy case alone, in parts and with the bound removed, has the same transaction for its batch.
- **ADV-1, the row checks.** `RowChecks` gained the three it lacked: an acknowledged sequence below zero, a request
  id on a System message (`RowChecks.message` takes the request id), a time of leaving on a participant that has not
  left. The in-memory store's refusals change by these three and nothing else. `ChatStoreContract`, three legs: the
  two that a primitive can ask for are refused and nothing of their units is kept (PostgreSQL by its schema; in
  memory the case failed first on the checks as they were); `RowChecksSuite`: the three clauses (the third cannot be
  asked through the port). The object's Scaladoc and the README say that it is not the whole schema and name what
  is outside it: text that holds U+0000, which PostgreSQL's text cannot keep and the in-memory store accepts (the
  service refuses it before the store); what the head's rule and the model keep.
- **ADV-2.** `Since.Unknown` and `Decided.written` say that `Unknown` is a comparison which cannot see a write that
  preserves every value, that a store which passes it does not judge the caller again after such a write, and that
  a production adapter must pass its own mark.
- **Counts.** 48 suites and 1,055 cases: seven more (the heavy case and the contract's case of the two refusals on
  three legs each, one case of `RowChecksSuite`); on PostgreSQL 290.

**Second follow-up** (the review of the first, approved at `a0c41b72`; evidence in `followup-2/`; merged with the
integration branch at `0c0d45ce` and at `2513eae0`).

- **A call is bounded in chunks too.** `PartBodyBytes` bounded the text of one call and not its chunk objects: at the
  smallest permitted chunk (4 bytes) a batch within it could be 262,144 chunks. A part now also closes when its
  projections would have more chunks together than one source may have (`MessageIndexer.PartChunks`, which is
  `MessageProjection.MaxSourceChunks`, 100,000; a body's chunks are counted by `MessageProjection.chunkCount` before
  its projection is built). So a call is given at most as much text and as many chunks as one projection could be.
  `SearchContract`, three legs: with chunks of four bytes, two bodies of 200,000 bytes (100,000 chunks together) are
  one call and the next message another; on the tree before it the case failed on the three legs (one call of
  three). The 259-message case and the case of heavy bodies are as they were. PostgreSQL's trace: `PostgresChatSuite`
  without the new case is identical to the first follow-up's run in every shape and count (14,627 units, 114
  shapes); the new case alone has the same transaction for its batch in parts and with the chunk bound removed.
- **`MessageIndexer.part` by itself** (`MessageIndexerPartSuite`, no store): an empty batch; a first body beyond a
  bound is a part of its own; bodies that weigh exactly a bound are one part and one more closes it, for bytes and
  for chunks. Mutations, each failing a case of it: the clause of the first body dropped; `<` for `<=`, for bytes
  and for chunks. `Config`'s cap of `limits.bodyBytes` and `PartBodyBytes` are one constant (`Limits.MaxBodyBytes`).
- **Sentences.** The bounds concern the projections of one call: the unit still reads and holds the bodies of its
  whole batch, up to 256, as before the slice, and nothing bounds a start's heap (README, `PartBodyBytes`).
  `ChatTransaction`'s list names the acknowledged sequence below zero; `RowChecksSuite`'s header says three clauses.
- **The three row checks' mutations**: each dropped fails its case (the contract's case on the two in-memory legs
  and `RowChecksSuite` for the first two, `RowChecksSuite` for the third).
- **Counts.** 49 suites and 1,062 cases: `MessageIndexerPartSuite` 4, and the small-chunk case on three legs.

**Third follow-up** (S2-PB3-4: a case too heavy for its time bound; the second follow-up was approved at `8b23e6439`;
evidence in `followup-3/`; merged with the integration branch at `d2786be9`).

- **Why.** The case of small chunks had to cross a server's bound of chunks, so its PostgreSQL leg stored 100,001
  chunk rows, an INSERT each: alone in a JVM 17.6, 18.4 and 22.2 s at a 1-minute load of 51 to 62, and 12.6 s inside
  its suite, under the bound of 60 s that every case of these suites has (`ChatSuite`), on a host whose load is 25 to
  190 while a landing is verified. It would have timed out there without a defect.
- **The bounds are given where the indexer is built.** `PartBounds(bodyBytes, chunks)` is the pair of one call;
  `PartBounds.Production` is `MessageIndexer.PartBodyBytes` and `MessageIndexer.PartChunks`, the values as they
  were. `MessageIndexer(policy, bounds)`; `part(bounds, weights)` is the function it was, its two comparisons made
  with the pair it is given. `Main.messageIndexer(config)`, the one place where the server builds an indexer, gives
  it `PartBounds.Production` explicitly, whatever the configuration; no parameter has a default. `World.create` has
  one more form, with the pair; every other world has the production pair.
- **The two cases that cross a bound on the stores** (three legs each) give their worlds `PartBounds(1024, 10)`.
  Heavy bodies: eight bodies of 300, 300, 300, 600, 10, 10, 700 and 700 bytes (before: the same numbers of KiB, with
  the two of 10 bytes, under a server's 1 MiB) are calls of 3, 3, 1 and 1 projections. Small chunks: at chunks of
  four bytes, bodies of 5, 5 and 1 chunks (before: 50,000, 50,000 and 1, under a server's 100,000) are calls of 2 and
  1. Every assertion is kept: the reads and the units of work, the calls with their sources in order, what each call
  was given, no call above the bound and the batch more than twice the bound, what is then found (`cases/`). The
  case of 259 ordinary messages is as it was, under the production pair. No other case changed.
- **Where a server's values are held.** `ConfigSuite`: the indexer that `Main.messageIndexer` builds has exactly
  `PartBounds(1048576, 100000)`, for the example configuration and for one of the smallest chunks.
  `MessageIndexerPartSuite` (6 cases, no store): its four cases as they were, under the production pair (the
  values; for bytes and for chunks, a first body beyond the bound is a part of its own, exactly the bound is one
  part, one more closes it); the pair given (a smaller bound of bytes, or of chunks, parts the same bodies exactly
  at it); and the two former arrangements of the stores' cases as real bodies, weighed as `reproject` weighs them
  (2.8 MiB in parts of 3, 3, 1 and 1 with the bytes each had; 100,001 chunks of four bytes in parts of 2 and 1).
- **Whether the pure cases suffice at a server's values.** They do. A bound enters the product in one comparison of
  `part`, a pure function of the pair and the weights, and the four cases hold it at each bound, one above it and
  beyond it. What the stores' cases add (real bodies weighed, the pair the indexer was built with and no other, the
  parts handed over in order in one unit of work, the index then holding every message) does not depend on how
  large a bound is, and `ConfigSuite` says which pair a server has. The sixth case keeps the one thing the four
  give only as numbers, the weighing of bodies as heavy as a server's bounds. What no case shows any more is a
  store taking one call of a server's weight (on PostgreSQL 100,000 chunk rows in one transaction): the old case did
  so beside its subject, and one source of that many chunks is the shared library's own bound.
- **Seconds** (`measure/`: a case alone in a JVM, three runs, each started below a load of 64; the load is the
  1-minute load when the run ended; rows by `pg_stat_user_tables`).

  | Case and leg | Before (`8b23e6439`) | After (`9639ad786`) | Rows inserted, of them chunks |
  |---|---|---|---|
  | small chunks, PostgreSQL | 17.6, 18.4, 22.2 s (load 51, 62, 54) | 1.4, 1.8, 1.4 s (51, 71, 71) | 100,039, 100,001; now 49, 11 |
  | small chunks, memory and batching | 1.4 to 1.7 s and 1.3 to 1.4 s | 0.7 to 1.1 s and 0.8 to 1.0 s | |
  | heavy bodies, PostgreSQL | 2.8, 1.9, 2.3 s (77, 50, 50) | 1.2, 1.2, 1.4 s (58, 54, 51) | 465, 367; now 106, 8 |
  | heavy bodies, memory and batching | 1.1 to 1.3 s each | 0.6 to 0.7 s and 0.6 to 1.0 s | |
  | an ordinary case (pages), PostgreSQL | 1.5, 1.4, 1.5 s (68, 64, 60) | 1.4, 1.3, 1.3 s (52, 58, 57) | 62, 7 |
  | 259 messages (unchanged), PostgreSQL | 7.4, 7.1, 8.6 s (51, 48, 44) | 3.9, 5.1, 4.6 s (58, 86, 79) | 3,372, 259 |

  On PostgreSQL each of the two cases now costs what an ordinary case costs. The case of 259 messages did not
  change and measured half in the second session: two sessions differ by that much on this host. `PostgresChatSuite`
  whole, one run each: 54.9 s of cases before (the case of small chunks 12.6 s) and 32.3 s after, at a load of 83
  and 85 when it ended; there the two cases take 0.18 and 0.14 s, the median case 0.15 s. The largest share of the
  bound of 60 s that a case of the suite now uses is 12% (7.0 s at that load): "unread counts stop at 1000", which
  is not of this slice.
- **PostgreSQL's statements.** For the product they are unchanged. By the method of 9.5 (`trace/`), one run of each
  tree: the three PostgreSQL suites that run the projection at start (`PostgresChatSuite` without the two cases,
  `PostgresSearchSuite`, `PostgresStoreFailureSuite`) have the same shapes and the same count of every shape on
  `8b23e6439` and on `9639ad786` (14,567 units and 111 shapes; 8,735 and 127; 1,233 and 55). The other twelve were
  not traced: nothing they run changed (`MessageIndexer.stored`, which every post calls, is as it was). The two
  cases' own statements changed, which is the point. Alone, each has as many units as before (60 and 45), and the
  shapes that differ are the transactions of the posts, the same statements with an INSERT for each chunk: 38, 75 and
  88 a post before and one now; 50,000 a post before and 5 now (744 and 100,203 statements a run before, 385 and 213
  now). The transaction of the batch at start has the same shape in both.
- **Mutations** (`mutations/`: 15, each alone on `9639ad786` and reverted, each failing a case). `part` comparing the
  chunks, or the bytes, with the production constant and not with the bound given, or without that clause: the case
  of that bound on memory, the batching leg and PostgreSQL, and the pure case of the pair given. `reproject` parting
  by the production pair whatever its indexer was built with: both cases on the three legs, and no pure case. `Main`
  giving another pair (one chunk more, one byte less, the small pair): `ConfigSuite`'s case. `PartBounds.Production`,
  or one of its two constants, with another value: the pure suite (the case of that bound, the values' case, the
  real bodies) and `ConfigSuite`'s case. The second follow-up's three of `part` again: the pure suite, and with `<`
  for the chunks also the stores' case of small chunks on its three legs.
- **Sentences** (the second follow-up's review; Scaladoc only): `SearchService.reproject` names both bounds and
  points at `MessageIndexer.reproject`; `PartBodyBytes` says that a batch of ordinary messages is one part at
  ordinary chunk sizes.
- **Counts.** 49 suites and 1,065 cases: `MessageIndexerPartSuite` 6 (4), `ConfigSuite` 13 (12).
- **Found, not changed.** (i) "unread counts stop at 1000" is now the heaviest case of `PostgresChatSuite`, 7.0 and
  9.4 s in the two runs of the suite; it stores 1,001 messages, a post each, and is no case of this slice.
  (ii) Under a server's pair the clause of a first body beyond a bound is never met: a body is at most
  `Limits.MaxBodyBytes`, which is the bound of bytes, and a body of more chunks than a source may have refuses the
  start before any batch (F10). The clause keeps `part` total; only the pure suite reaches it. (iii) That
  `serveOwned` takes its indexer from `Main.messageIndexer` is read in `Main`, not held by a case: no suite of the
  JVM starts the server.

### 9.13 Blabber's storage on ClickHouse, correct and not yet fast (slice S2-B1, 2026-12-02)

Branch `agent/blabber-clickhouse-storage`, base `5fe711e7b`. The specification is the Blabber ClickHouse design
(`docs/drafts/20261202-0055-blabber-clickhouse-design.md`), its section 2 with the amendments of sections 13 to 15.
No configuration key selects the store, nothing of `Main` reaches it, and no statement of PostgreSQL changed.
Evidence: `.local/storage-ports/evidence/blabber-clickhouse-storage/` (`verification.txt` is its index).

**Built.** `blabber.storage.clickhouse` (`blabber/server/src/main/scala/blabber/storage/clickhouse/`): the kinds of
2.2 with their keys and codec (`BlabberKinds`, `Keys`, `BlabberRows`), the layout row and the store's own values
(`StoreLayout`, `StoreShape`), what a unit remembers and a room's participants in pages (`ChatUnit`: B3, B4, 13.2),
every primitive of `ChatReads` and `ChatTransaction` (`ClickHouseChatReads`, `ClickHouseChatWrites`), the chat store
with a pull as one unit that may write (`ClickHouseChatStore`: `PullRule.asUnit`), and the composition with the
account and retrieval adapters (`ClickHouseBlabberStorage`: the standing over the unit's view, the retained
identities, the record of declared ids in the installing unit, `migrate`). The suites' fourth leg
(`support.ClickHouseAdapter`, `support.ClickHouseLeg`), `ClickHouseStorageSuite`, the lane
`blabber/scripts/test-clickhouse.sh` and the check `blabber-clickhouse-jvm`, a member of `verify-blabber` and
`verify-all` with the checks of the engine and the two shared adapters. `build.sbt`: `blabberServer` depends on the
engine (compile and test) and the two shared adapters and has the configuration `ClickHouseSuites`, as the other two
services' servers have; no other definition of the build changed.

**One sentence of a port changed** (owner decision Q294). `BlabberStorage.accounts` said that the identities chat
data retains are "true exactly while a room (its creator, whoever archived it), a participant (its owner), a message
(its account) or a recipient names the id". It says now: *retained at least while* such a row names the id, *read in
the unit of work that asks. A caller relies on that sentence alone. What becomes of an id once retention has deleted
the last message and participant that named it, and no room names it, is the store's: the in-memory composition and
PostgreSQL retain it no longer; the ClickHouse storage records each id that chat data names once and keeps it for the
life of the store. Where a store keeps such a name, a sign-up under it is refused, and so is an installation that
declares it as an id new to the record, until `auth.reinstatedIds` lists it.* `DeclaredIdRecords.ownsChatData` says
the same. `ChatService` says that `background` is the admission reserved for work no request waits for "where the
store has one" (the design's 3.3): on this store `background` is `chat`.

**The one case whose expectation follows the leg.** `ChatIdentitiesContract`, "what retention removed is retained no
longer: a sign-up under the name of a deleted session's owner, of a deleted message's account and of its recipient
succeeds". Old form: one case on every leg, three sign-ups answered `200`. New form: `StorageLeg.keepsIdentities`
(false on the in-memory composition and on PostgreSQL, true on ClickHouse) chooses between that case, word for word,
on the stores that release a name, and, on the store that keeps it, "what retention removed stays retained on a
store that keeps every name chat data has held": the same arrangement, the three sign-ups answered `409
username-unavailable`, a reload that declares `owner2` as an id new to the record refused with the rule's message and
recording nothing, and the same reload with `auth.reinstatedIds` installed. The other two cases of the contract
("each of the five places retains the id", "a room's creator, and who archived it, stay retained when retention has
emptied the room") assert the direction "retained while named" unchanged on all three legs.

**The bound of a case is a value of the leg** (owner decision Q297). `ChatSuite.RunBound` (60 s) became
`ChatSuite.bound`, which is `ChatSuite.Bound` (60 s) unless the suite's leg states another; `StoreAdapter`,
`StorageLeg` and `AccountsWorld` have `bound` (60 s), and `ClickHouseAdapter`, `ClickHouseLeg` and
`ClickHouseAccountsWorld` state five minutes with its cost. Each contract takes its leg's: one line in `ContractBase`,
`ChatStoreContract`, `ChatPullContract`, `StoreFailureContract`, `StoreFailureHttpContract`, `LiveContract`,
`AccountsContract`, `StandingContract`, `DeclaredIdsContract`, `ChatIdentitiesContract`. One signature followed the
leg: `HttpContract(store)` is `HttpContract(store, leg = MemoryLeg)`, and its two places that built routes on the
in-memory backend take the leg's backend (the same construction on the two legs of today). No case, arrangement or
assertion changed otherwise; `eventually`'s 30 s and every bound inside a case are as they were.

**One case has a bound of its own on one leg** (owner decision Q327, taken on 2026-12-02 after this slice had
begun, on the measurements above): "This one case gets a declared bound of 15 minutes on the ClickHouse leg, stated
beside it with this table; every other case of the leg keeps Q297's 5 minutes. The README says it is to be measured
again after S2-B4 and the bound brought back if the case then fits." Built by the suite's own means:

- *The value.* `ClickHouseAccountsWorld.RouteTableBound`, 15 minutes, with the owner's sentence and the table in its
  Scaladoc; the leg declares it under the contract's name of the case (`AccountsWorld.bounds`, empty on every other
  leg; `AccountsContract.RouteTable` is that name, which the case's declaration now takes from there, its text as
  it was).
- *How it is applied.* `ChatSuite` already bounded a case where its body runs: `run` cuts the case's program, because
  a body blocks its thread and munit's own timer cannot interrupt it. `run` now takes the bound of *the case that is
  running*: a transform of every test of a `ChatSuite` (`munitTestTransforms`, the outermost) sets the test's name on
  entering its body and clears it on leaving, and `ChatSuite.boundOf(name)` is the leg's bound unless the suite's
  contract finds the name declared (`AccountsContract`: the test whose name is exactly the declared case's with the
  leg's label). munit's timer (`munitTimeout`, the bound and 30 s) follows the same value: munit 1.3.6 reads it
  inside the test's body each time the body is called (`BaseFunSuite.waitForCompletion`, read in the class file), so
  behind the transform.
- *Why it is sound.* Initialisation: the transform, `boundOf` and the value that holds now are methods that read
  fields only while a test runs, after every constructor has ended; the name's field belongs to `ChatSuite`, which
  is constructed before any subclass registers a test; the leg's `bounds` is a value of an object, declared after
  the value it names. A failure leaves the leg's bound: no name set, a name that no leg declared, or a declared
  name that no longer equals the case's, all give `bound`, five minutes on this leg. It cannot reach another case
  or leg: the declaration is a member of the one leg's object and matches a test's whole name, label included; each
  test sets its own name before anything else of its body and clears it in a `finally`; the cases of a suite run
  one after another.
- *Shown, and reverted* (`q327/`: a change of `AccountsContract.check` that makes one case wait six minutes before
  it begins, applied, run and taken back each time). The route table on the ClickHouse leg: not cut at five
  minutes, nor by munit at five and a half; it passed in 584 s. The same case with the same wait on the in-memory
  leg: cut at 60 s ("the test did not end within 60 seconds", 60.5 s). Another case of the ClickHouse leg ("two
  credentials pass the transport rule first") with the same wait: cut at five minutes ("the test did not end within
  5 minutes", 300.6 s).

**Where the design and the code or the build differed.**

- *The retained identities* (2.2, Q-B3): the port's code said "exactly while"; changed as above by Q294.
- *Whose identity a message records* (2.2 says "creator, archiver, owner or actor"): PostgreSQL's `owns` reads the
  recipients' owners too, and the contract asserts it; the adapter records a recipient's owner as well.
- *A bucket's digits in a key* (2.1 says 7): seven hold the buckets of the largest sequence only at a bucket of
  1 024. The key has as many digits as the bucket of the largest sequence has at the store's bucket (7 at 1 024, 9
  at the suites' 16), so that keys order by sequence at every bucket size.
- *`blabber.due`* (2.2: no body, `n1`, `s1`): it also has `s2`, a word exactly when the post had a request id (an
  empty request id is a request id through the port), and `n2`, the part of the creation time below its millisecond,
  so that the row decides a cutoff exactly as the message's own time does; the key keeps milliseconds.
- *`lockOrCreateRoom`'s statement* (2.3) also reads the creator's identity row, which the attach that follows needs.
- *Retention* (13.6): the adapter keeps no memory of the last due key it deleted; the README states the cost of a
  backlog (about N²/8 row versions read for N due messages of a room) and the part stays 8, each message's source
  purged by the index's `purge` (2.8, item 6: `purgeAll` is S2-B3's).
- *`exclusive`* (`StandingContract`: a backend on which no second unit can begin while one is open): the engine has
  a place for a unit that only reads apart from its one place for a unit that may write, so the leg can refuse a
  second unit of the same kind and not a reading unit begun inside a writing one. That a chat unit makes none is
  held by `ClickHouseStorageSuite`, which counts the engine's opening reads (mutation m06 passes the contract's case
  and fails that one).
- *What S2-B1 leaves as section 2 says for later slices*: `searchIndex` is the index's query alone and
  `indexSources` the index's `put` of each source (S2-B3); the room list and `members` are ranges a room (S2-B4);
  the count `n2` of a participant's description is written and read by nothing yet (S2-B2).
- *The lane's time* (6.5: "about half an hour in all"): 13 to 17 minutes. *The suites' bounds* (6.6) counted the
  1 001 posts as the case that exceeds 60 s; the accounts' route table is heavier (below).

**The contract suites on the leg**: twelve legs of the contracts with 248 cases, and `ClickHouseStorageSuite`'s 15:
13 suites and 263 cases, none failing (on `61f75e1ea`: exit 0, 1,001 s, the load 58 at the start and 70 to 140
during). **The longest case is not the one the design's 6.6 counted.** `AccountsContract`'s table of every route
against every kind of caller (476 requests over a real listener, each with a reading of the whole chat and of the
account rows before and after: about 50 statements a request) took 240 s at a load of 55, 289 s at a load of 70 to
140, and more than the leg's 300 s once, in the sandbox at a load of 100 to 230, which failed the first build of the
check `blabber-clickhouse-jvm`. Twenty-two of those statements were this slice's own fixture reading the account
rows a kind a statement; read in one statement, the case is 200 s at a load of 42 to 56. What is left is the
contract's own reading of the chat around each request and the request's units: at a moderate load the case takes
two thirds of the leg's bound, and under a heavy one it fails by it. The owner then gave this one case a bound of
its own on this leg (Q327, below). "unread counts stop at 1000" is 116 to 141 s (the design: 75 to 95 s); no other
case is above 91 s. The table that 6.6 lacks:

| The accounts' route table, where run | Load of the host | Seconds | The bound |
|---|---|---|---|
| the lane on the host (`2319db5a5`), the fixture reading the account rows a kind a statement | 53 to 58 | 238 (the suite's 266 less its other cases' 28) | 300 |
| the same lane (`61f75e1ea`) | 58 at its start, 70 to 140 during | 289 | 300 |
| the check `blabber-clickhouse-jvm` in the sandbox, its first build (`61f75e1ea`) | 46 at its start, 100 to 230 during | 301: beyond the bound, the check failed | 300 |
| the suite alone on the host, the fixture reading the account rows in one statement | 42 to 56 | 200 | 300 |
| the check in the sandbox, its second build (`e6284bc5f`), the fixture reading them in one statement: passed | 62 at its start, up to 284 during | 204 | 300 |
| on PostgreSQL, the whole suite of 17 cases | 26 to 80 | 41 to 51 | 60 a case |

**`ClickHouseStorageSuite`** (15 cases): what PostgreSQL's unique keys refuse; the layout; two processes creating one
room, posting on one head, and a pull against a detach (one commits, the other fails `conflict-with-writer` and
leaves nothing); a unit that only reads held after its first read; a writing unit held in one process; a post whose
outcome is unknown, sent again under its request id; the server killed before a post's block is whole; the two
bounds of a unit; production's bucket across its boundary (1 030 messages in one unit); participants in pages;
retention in the adapter's parts; the statements of an attach, a post, a pull and a history; a caller judged in the
unit that serves it.

**Pinned statement counts, and what they depend on.** `ClickHouseStorageSuite` pins the *forms* of the adapter's own
reads of an operation (how many `getAll` statements, point reads and ranges of `blabber.*` kinds an attach, a post, a
pull, a history and a room of ten participants in pages of three send), one opening read, one block and one
read-back a unit, and three account reads in the unit that judges a browser session. The names are recognised by
the engine's statement texts and parameter names (`ClickHouseStorageSuite.named`); the counts of "opening read",
"block" and "read-back" are the engine's own statements a unit, and the three account reads are the account
adapter's. A read statement that the engine adds to every unit, or sends beside each read, would change these
pinned lists; a condition added inside the engine's existing statements would not.

**PostgreSQL's statements**, by the method of 9.5 (`trace/`): the eleven PostgreSQL suites whose files this slice
touched (`PostgresChatSuite`, `PostgresChatStoreSuite`, `PostgresChatPullSuite`, `PostgresStoreFailureSuite`,
`PostgresStoreFailureHttpSuite`, `PostgresLiveSuite`, `PostgresAccountsSuite`, `PostgresStandingSuite`,
`PostgresDeclaredIdsSuite`, `PostgresChatIdentitiesSuite`, `PostgresBlabberStorageSuite`), one traced sbt run each on
the base and on the slice's tree, about 150,000 statements a tree. Every suite has the same unit shapes before and
after. Six are identical in their counts too (`PostgresChatSuite` 14,672 units in 113 shapes, `PostgresAccountsSuite`
9,194 in 94, `PostgresChatIdentitiesSuite` 178 in 22: its one case that follows the leg sends what it sent); the
five whose cases race or loop on time (`ChatPull`, `ChatStore`, `Live`, `Standing`, `DeclaredIds`) differ in counts
as two runs of the base differ (`compare-before-before2`). The PostgreSQL lane runs no suite of the ClickHouse
configuration: its count of suites and cases is the base's (`verification.txt`).

**Mutations** (`mutations/summary.txt`; 11, each applied alone and reverted, each failing a case on the ClickHouse
leg): the request row not read before a message is stored (uniqueness is a read at the head: fails the suite's case
of the unique keys; no case of the contract failed it, which is why the suite has that case); a pull whose
acknowledgement is written in a later unit than its answer, with the cursor as asked and nothing checked (fails "a
pull and an attach of its session at the same time…" and "beside posts, a pull whose cursor is beyond the head…");
a page of participants that drops its last row (fails the suite's case of pages only: no case of the contract has a
room of more participants than a page with an assertion that counts them); retention leaving the row that makes a
deleted participant's owner a member; the record of declared ids written in a unit of its own before the
installation (fails "a refused installation leaves the record and the directory as they were"); the standing read
in a second unit (above); a read mark not bounded by the head; the identity of a message's account and recipient
not recorded; the count over the buckets' typed columns counting the wrong messages (fails the suite's case of
production's bucket only: no pull of the contract has more than a page above its cursor with a limit below it);
retention never answering `more`; a reattach that leaves the acknowledged state.

**Found, not changed.** (i) Through the port, no case of any leg asks a store to refuse a second message of one
sender and request id (PostgreSQL's unique key; `PostgresSemanticsSuite` holds it for PostgreSQL): the service
finds the first post before it stores. `ClickHouseStorageSuite` has the case for this store; `ChatStoreContract`
does not. (ii) The contract's legs cross neither a page of participants with a count nor the count statement of
`pending` (mutations m03, m09): on this store both are held by `ClickHouseStorageSuite` alone. (iii) A room's
participants are read by `getAll`, whose ranges read every version under the room's prefix beyond the page's bound
whatever the limit (the engine's README): a room with many participants that left, or many acknowledgements since
the last collection, costs every unit that takes the room more (the README's table: 0.1 to 0.2 s at 1 000 left).
(iv) The route of a request by a browser session identifies its caller in two units of the account storage before
the unit that serves it (seen in the statements of a `say`); on every store.

**Proposed amendments of the design**: a bucket's digits follow the bucket's size (2.1); `blabber.due` has `s2` and
`n2` (2.2); `blabber.identity` is written for a recipient's owner too (2.2); `lockOrCreateRoom` reads the creator's
identity (2.3); 13.6's second option was taken, with its cost; 6.5's "half an hour" is 13 to 17 minutes; 6.6's table gains the
accounts' route table, the heaviest case of the Scala leg, with its 200 to 290 s and the 15 minutes that Q327 gave
it on this leg until it is measured again after S2-B4; 1.3's table gains
the three contracts of B2 and `BlabberStorageContract` on the ClickHouse leg, and the sentence on what `exclusive`
is there.

**Left for the slices that follow**: the pull at a snapshot with its steps, the admissions, and the suites of the
test store with the adapter's steps held (S2-B2); `indexSources` over `outstanding` and `putAll`, the scope hint, a
retention part over `purgeAll` with the memory of the last deleted key, the semantic suite (S2-B3); the room list
and `members` as statements of the adapter, the report (S2-B4); selection in `Config` and `Main` (S2-B5); the native
lanes and the module (S2-B6); the migration (S2-BM). The counterparts of `PostgresSearchSuite`,
`PostgresIndexingPreferenceSuite` and `PostgresAccountRacesSuite` on this store are not built.

**Follow-up of the review: a page of messages by weight (slice S2-B1-2, 2026-12-03).** Branch
`agent/blabber-message-page`, base `3785928dd`; evidence `.local/storage-ports/evidence/blabber-message-page/`. The
review approved S2-B1 with one advisory, to be corrected before a configuration can select the store.

*What it found.* `StoreShape.messagePage` was the engine's answer bound over six bytes for each byte of
`limits.bodyBytes`. A control character of a body is six characters of the row's JSON document, and the answer, in
which that document is one JSON string, doubles its backslash: seven bytes; and nothing else of a row was counted.
With bodies above about 37 KB a page of consecutive bodies of control characters, which any participant that may post
can store, was beyond the answer (ten rows of 1 MiB: 70 MiB against 64), and every pull behind them, the room list
of everyone with a mark below them, a history and the projection at start then failed `store-unavailable` at every
attempt, where PostgreSQL answers. Reproduced by a case of `ClickHouseStorageSuite` that failed on the base (the
review's example: answers of 1 MiB, bodies of 16 384 bytes, ten posts through the service; five reads, each
`store-unavailable`) and passed there with the engine's bound alone at 64 MiB.

*What changed.* A page is the answer bound over the weight of the heaviest row the limits admit in an answer, at most
256 (`MessageWeight`: counted on the row as the codec encodes it, every text at the longest `Syntax` admits: 2 070
bytes, the digits of `bodyBytes`, 7 for each byte of the body, 215 for each recipient and 116 for each of
`participantsPerRoom - 1` outlooks; a topic's 2 765 where bodies are below 52 bytes): 256 rows at the example's limits
and 8 at bodies of 1 MiB, where it was 10. Limits whose heaviest message one answer cannot hold are refused where the
shape is built (`ConfigFault` with that weight and the engine's bound). Every range of messages is made in one
function of the adapter, which refuses more than a page. `StoreShape.production(maxAnswerBytes, bodyBytes)` keeps its
form and counts the two other limits at the most a configuration admits (`Limits.MaxParticipantsPerRoom`,
`Limits.MaxRecipients`, from which `Config` now takes its two bounds; no key and no accepted value changed). Of the
two ways the review left open this is the count: the other, a read that shrinks when its answer is refused, needs a
refusal of a range's answer that the engine does not have (an answer beyond the bound is a lost answer, which ends
the unit; `getAll` refuses by weight, and its ranges read every version under their prefix). Held by
`MessageWeightSuite`, without a server (every character from U+0001 to U+10FFFF in a body, every shape of `Syntax` in
a message's row, the page, the refusal), and by three more cases of `ClickHouseStorageSuite` (the heaviest row of a
small and of the largest configuration, 7 515 817 bytes, weighed in the server's answers to the byte; a page of nine
such rows on an engine whose answer holds nine and not ten); sixteen mutations (`mutations/summary.txt`).

*Found, not changed.* (i) The count holds for the limits the shape is given. A store that was served with a larger
`limits.bodyBytes` holds rows that a smaller one does not count, and nothing records the limits a store was served
with or checks them at a start: for S2-B5 (a start refused while the store holds a body above `limits.bodyBytes`,
which one statement over `n2` finds; or the limits recorded with the layout). (ii) `Keys.due` counts a time's
nanoseconds in a `Long`: a message created after 2262-04-11 fails with an `ArithmeticException`, below the year 2286
that its own bound names. (iii) A page of participants is within an answer by the same count (a row of 2 853 bytes at
the most, 256 of each kind 0.8 MiB); like the adapter's other pages of a fixed number of rows (1 000 rooms, members
or keys a statement: 1.6 MB at the most) it is held against no engine whose answer is smaller. (iv) Read in the
shared retrieval adapter and not run: a page of a search holds the text of each hit's chunk, six bytes for a byte of
a control character, and the adapter states an answer's bound as a limit of the store. Fifty hits of chunks of
`retrieval.maxChunkBytes` are beyond 64 MiB where that is above 223 696, and `Config` admits 262 144 (75 MiB): for
S2-B3, or a bound of `Config` where this store is selected (S2-B5).

*The design's B9*, as it should read: "A range of messages is read in pages of at most 256 rows and at most the
engine's answer bound divided by the weight of the heaviest row the limits admit in an answer: seven bytes for each
byte of `limits.bodyBytes` (a control character is `\u00XX` in the row's document, and the answer doubles its
backslash), 215 for each of `limits.recipients`, 116 for each of `limits.participantsPerRoom - 1` outlooks and about
2 080 for the rest; limits whose heaviest row one answer cannot hold are refused when the store's shape is built. At
the default 256 rows, at a body limit of 1 MiB eight." 13.5 (ii) then says eight where it says ten.

**Follow-up of that review: a page of messages over starts (slice S2-B1-3, 2026-12-03).** The same branch; evidence
`.local/storage-ports/evidence/blabber-message-page/followup-1/`. The review of S2-B1-2 approved it with two
advisories; the integrator decided both, and this slice builds the decisions.

*A2, the page counted from the limits of this start.* The one construction against the count needs two starts: a
store served with bodies of 1 MiB holds heavy rows, `limits.bodyBytes` is lowered, and the next start counts a larger
page (105 rows at 64 KiB) over those rows; every read of them then ends `store-unavailable`, where it was answered
before and PostgreSQL answers ((i) of the first follow-up). Reproduced by a case of `ClickHouseStorageSuite` that
failed before the change: bodies of 64 KiB on answers of 2 MiB, the storage built again for 8 KiB and migrated again;
the history before the limit was lowered answered, and afterwards the history, the pull, the room list, the
projection's read and the projection at start each `store-unavailable`. Decided as the reviewer's second way (a
refused start would be a behaviour PostgreSQL does not have; bodies always counted at 1 MiB would make a page of
eight rows for every installation). **The store records the largest `limits.bodyBytes` it was migrated with**, in its
layout row beside the bucket (`{"layout":3,"bucket":1024,"bodyBytes":8192}`), and a page is counted from the larger
of the record and the configured limit, where a process learns its layout: once, with its first unit that needs a
message's key or a page, or from its own `migrate`. (A `migrate` beside a serving process may raise the record; the
serving process keeps the page it counted, which stays sufficient because it stores no body above its own limit and
one process serves a database, Q293.) `migrate` raises the record where the configuration's limit is
larger, in its unit, and puts nothing where it is not; nothing lowers it; no start is refused for a lowered limit. A
process whose limit is above the record and which has not migrated is refused where it first needs the layout ("the
store's record of limits.bodyBytes is N, below this configuration's: migrate it first"), as one on a store without a
layout is, so no body above the record is stored. The recipients and the outlooks are not recorded: they are counted
at the most a configuration admits, whatever the configuration says. **The layout's number is 3.** The first layout
(1, the bucket alone) is refused and no step brings one over, since nothing was deployed on it; 2 is left out,
because two suites hold `{"layout":2,…}` as a layout a binary must refuse (`ClickHouseStorageSuite`; S2-B5's
`ClickHouseMainSuite`) and both stay true so. "A configuration in which one row cannot fit one answer is refused
when the shape is built" holds for the larger of the two values: for the configured limit in `StoreShape`'s
constructor ("limits.bodyBytes: a message it admits weighs up to N bytes in an answer of the store, and the store's
engine takes answers of M bytes"), and for the record where the layout is learned and in `migrate`'s unit, which then
writes nothing ("the store's record of limits.bodyBytes, R: a message it has admitted weighs up to N bytes …").

*The shape's form, and no default parameter.* `StoreShape` holds the two values a page is counted from:
`StoreShape(bucket, participantPage, messagePage, expiryPart, maxAnswerBytes, bodyBytes)`. `messagePage` is the most
rows a statement reads, and `page(recorded)` the page of a store of that record. `StoreShape.production(maxAnswerBytes,
bodyBytes)` has these two parameters and no other; the two defaulted ones are gone, and `Config`'s two bounds are
named at the one place that counts a row (`Limits.MaxParticipantsPerRoom`, `Limits.MaxRecipients`). **`Main`'s call
(S2-B5) stays as it is**, `StoreShape.production(bounds.maxAnswerBytes, config.limits.bodyBytes)`. What followed the
form: one expected value of an existing case (`ClickHouseStorageSuite`, "production's bucket of 1 024":
`StoreShape(1024, 256, 256, 8, 64L * 1024 * 1024, Fixtures.limits.bodyBytes)`, where it was `StoreShape(1024, 256,
256, 8)`), the fixture `ClickHouseAdapter.Shape` (the two values, named), and of S2-B1-2's own: the helpers `serving`
and `weighs`, the case of a page of the heaviest rows (their recipients and outlooks now at the most a configuration
admits, as the count takes them), and `MessageWeightSuite`'s cases of the page and of the refusal. S2-B5's
`ClickHouseMainSuite` pins the layout row a start writes as `{"layout":1,"bucket":1024}`: it becomes
`{"layout":3,"bucket":1024,"bodyBytes":8192}` (the example's limit); its row of a layout to refuse,
`{"layout":2,"bucket":1024}`, stays.

*A1, the line of `Config.scala`*: accepted as it is. `ConfigSuite` holds `Limits.MaxRecipients` and
`Limits.MaxParticipantsPerRoom` to `Config`'s bounds: 256 and 1 024 are admitted, 257 and 1 025 refused.

*Mutations* (`followup-1/mutations/summary.txt`): the page counted from the configured limit alone; `migrate` not
raising the record; `migrate` lowering it; a process of a larger limit serving without the record raised. *Found, not
changed*: the page of a search ((iv) above), the shared adapter's: 50 hits of chunks above 223 696 bytes are 75 MiB
against the 64 MiB of an answer.

*The design's B9*, as it should read now, in two parts (it replaces the wording above): "**A page is bounded by
weight, over starts.** *The weight of a row.* A range of messages is read in pages of at most 256 rows and at most
the engine's answer bound divided by the weight of the heaviest row the store may hold in an answer: seven bytes for
each byte of the body (a control character is `\u00XX` in the row's document, and the answer doubles its
backslash), 215 for each of 256 recipients and 116 for each of 1 023 outlooks, the most a configuration admits
whatever the configuration says, and about 2 080 for the rest. *The record over starts.* The body is counted at the
larger of `limits.bodyBytes` and the store's record of it: the layout row holds the largest `limits.bodyBytes` the
store was migrated with, `migrate` raises it and nothing lowers it, a process whose limit is above the record and
which has not migrated is refused ('migrate first'), and no start is refused for a lowered limit. A limit, or a
record, whose heaviest row one answer cannot hold is refused: the limit when the store's shape is built, the record
when the layout is learned and at `migrate`. At the default 256 rows; eight for a store that took bodies of 1 MiB,
whatever its limit is now." 13.5 (ii) then says eight where it says ten, and 2.2's row of `blabber.layout` gains the
record and the number 3.

### 9.14 Blabber's store is selected by its configuration (slice S2-B5, 2026-12-03)

Branch `agent/blabber-store-selection`, base `3785928dd`. The specification is the Blabber ClickHouse design, its
sections 6.1 and 6.2 with the amendments of sections 13 to 15; the precedent is Haystack's selection
(`haystack/server/README.md`, "Selecting it"). No sentence of a port and no route's answer changed; nothing under
`shared/` or `nix/` changed. Evidence: `.local/storage-ports/evidence/blabber-store-selection/` (`verification.txt` is
its index).

**Built.** `Config`: the optional key `storage` (absent: `postgresql`) and the section `clickhouse` (`url`,
`database`, `user`, optional absolute `passwordFile`, optional `startWaitMs`; no other member), each section validated
when it is present; `database` is optional once ClickHouse is selected. `Config` has `store`, `postgresql` and
`clickhouse` in place of `database`, `databaseStartWait` and `databasePool`. `Main`: one function (`opened`) names the
two backends and gives the storage of the selected one with what ends a serving process from below the ports; the
stages keep their names; on ClickHouse `database-wait` is `ClickHouseWait`, `database` the process's one engine with
`EngineConfig.production`, `migrate` the storage's (the tables, then one unit for the three layouts), and `serve` is
raced with `engine.faulted`. `StartFailure.Known` takes the engine's names from `ClickHouseStart.known`. Three
commands, as before. `ConfigSuite` has the selector's and the section's cases (48 new, 61 in all);
`ClickHouseMainSuite` (6 cases, the ClickHouse lane) starts `Main` in a child JVM on an owned ClickHouse.

**The existing cases that followed the selector** (five expressions of two cases of `ConfigSuite`, nothing else of any
case): in "the example configuration loads and carries the production values", `config.database.limits.maxConnections`,
`config.databasePool` with `config.database.limits`, and `config.databaseStartWait` read the same values through
`config.postgresql`; in "the optional database members are those of the shared runtime", `config.databaseStartWait` and
`config.databasePool` likewise.

**Where it differs from Haystack's selection, and why.** A refusal names the member (`invalid configuration:
clickhouse.url`, `clickhouse.(unknown member)`, `storage`), because every refusal of Blabber's configuration does;
the engine's rules for an endpoint are asked one member at a time for that. No `$CREDENTIALS_DIRECTORY/`: Blabber's
files are absolute paths. No `migrate-store`, no `revert-store` (S2-BM). `known` names the engine's failures and
`ConfigFault` only: `AccountFailure` and `RetrievalError` at a start stay `code=internal`, as on PostgreSQL, where
Haystack names them (Q274); naming them changes a line of PostgreSQL's start. The suite does not kill the owned
server: its unreachable server is an address at which nothing listens, with a `database` section beside it that is
not asked; a server that comes back during a wait and under a serving process are Haystack's cases only (the wait is
the engine's `ClickHouseWaitSuite`; what the routes answer for a store that is away is 9.4's and its contracts').

**Where it differs from the design.** 6.2's row `database` says "with Blabber's readers' admission": the engine is
built with its production configuration and the admissions are left to S2-B2 (3.3). 6.2's refusal of a store in the
middle of a migration and the fourth command are S2-BM's. 3.3 leaves to this slice whether the queue's 30 s becomes a
member of `clickhouse`: no member is proposed, because nothing measured here waits in an admission; it is S2-B2's
measurement of a burst that can say. 6.1 does not say how a missing section is told: with PostgreSQL selected the
required members are exactly those of before (the same refusal for the same file, also for a file with two faults);
with ClickHouse selected `clickhouse` takes the place of `database` among them.

**PostgreSQL unchanged**, shown twice (`postgres/`). *The lines*: `blabber.Main` of the base and of this slice, each
from its jar on one classpath, ran the same 42 commands and starts on an owned cluster (the usage line, `check-config`,
`migrate` twice, `serve` twice with six requests and SIGTERM, an occupied port, the database away for `startWaitMs`, a
wrong password, a database the server does not have, and ten faulty configurations through the three commands, among
them a file without `database` and with a second fault): the output is identical line for line, the access log's
request ids and durations apart, and a second run of the base is identical too. *The statements*, by the method of
9.5 over those same runs: 478 statements in 38 sessions, 168 units of 27 shapes, the same shapes with the same counts
before and after. The PostgreSQL lane runs no suite of the ClickHouse configuration.

**Measured** (`measure/`; the README's "Measured at a start"): a start on a database that holds nothing is ready
3.0 to 3.9 s after the process began, on a store with 2 000 messages 28 to 29 s, of which the projection is 24.5 to
25.8 s (12 to 13 ms a message, at every start, until S2-B3); the accounts' reload is 43.5 to 46.3 ms at the median
on an idle server, 4.2 to 4.4 % of the writers' queue at the example's `authReloadMs` (the design: 3 %; Q-B6:
nothing changed, and nothing asks for a change); a post through HTTP 130 ms. Loads of 61 to 113. The figure of the
design's section 14 for a member of 512 rooms (about 2 s) is restated, not measured again: a search has no deadline
of its own in the server, and the store's bounds (20 s a statement, 60 s a unit) hold it; the 512-room bound stands.

**Mutations** (`mutations/summary.txt`; six, each applied alone and reverted, each failing a case): the selector
ignored (all six cases of `ClickHouseMainSuite`, the one with a `database` section beside by its lines); an unknown
member of `clickhouse` accepted (two cases of `ConfigSuite`); `database` required although ClickHouse is selected (37
cases of `ConfigSuite`); `engine.faulted` not raced (the fault's case: the process does not end); the layout unit
skipped at `migrate` (three cases of `ClickHouseMainSuite`); another layout read as this one (the layout's case).

**Found, not changed.** (i) `AccountFailure` and `RetrievalError` at a start are `code=internal` on both stores
(above); on ClickHouse that is also how account rows of another layout end `migrate`. (ii) Nothing in the store
refuses a second `serve` (Q293 says one; the README says so). (iii) A start projects through the index's `put` of
each message, 12 to 13 ms each: a store of 100 000 messages would bind after about 20 minutes at every start until
S2-B3. (iv) A wrong password is `clickhouse-194` on the suites' server; `clickhouse-516` (an unknown user) is the
engine's README's and has no case here.

**Proposed amendments of the design**: 6.1 says how a refusal names its member and that paths are absolute; 6.2's row
`database` loses "with Blabber's readers' admission" until S2-B2; 6.2 says that account rows or an index of another
layout end a start `code=internal` unless the owner has them named; 4.3's 3 % for the reload is 4.2 to 4.4 %; 5's
"100 000 messages 12 minutes at every start" is about 20 minutes by this measurement.

**Left**: the admissions and the pull in steps (S2-B2); the projection that costs what changed, the scope hint,
`purgeAll`, the semantic suite (S2-B3); the reads in few statements (S2-B4); the native lanes, the module's options
and the provider's check (S2-B6); the migration and its refusals (S2-BM).

### 9.15 Follow-up of the review of S2-B5 (slice S2-B5-2, 2026-12-03)

The review approved `288d2f7a2` and left four advisories; each is built as it was decided. No sentence of a port and
no route's answer changed; nothing under `shared/` or `nix/` changed. Evidence:
`.local/storage-ports/evidence/blabber-store-selection/followup-1/`.

- **A1, the reverse isolation.** `ConfigSuite` has one case more (62): `migrate` through `Main.run` with no `storage`
  (and with `"postgresql"`), the database away for a `startWaitMs` of 1000 and a `clickhouse` section beside it ends
  with PostgreSQL's two lines alone, as without the section; at an address where the case listens nobody connects.
  Mutation, reverted: `Main` waiting for the file's `clickhouse` section on a PostgreSQL start fails it
  (`clickhouse-unreachable` in place of `jdbc-08001`). Its limit: without a server it cannot show what a start does
  after PostgreSQL has answered.
- **A2, account rows and an index of another layout.** Reproduced first: the layout case of `ClickHouseMainSuite`
  gained two arrangements (its one existing arrangement and assertions as they were), each a database with the row
  `account.layout`, or `retrieval.layout` of the namespace, under another number, and ended `blabber failure
  stage=migrate code=internal error=AccountFailure|RetrievalError message="unexpected failure"`. Then the mapping, on
  the ClickHouse branch of `Main`'s `opened` alone: `code=config error=ConfigFault message="the account rows are of
  another layout"` and `… "the index is of another layout"`, nothing written. Haystack in the same two states, read
  in its `Main.known` and its storage's `migrate` and not run (no case of Haystack's arranges them): `haystack
  failure stage=migrate code=config error=AccountFailure message="config"` and `… error=RetrievalError
  message="config"`. PostgreSQL's branch passes its storage's `migrate` as it is.
- **A3, the README.** The two ranges are those of the kept report (`migrate` 0.11 to 0.12 s where it finds the store
  laid out; `accounts` after the first installation measured on the store with messages only); a database's name
  does not begin with a digit.
- **A4, the server away under a serving process.** A seventh case of `ClickHouseMainSuite`, with the fixture's `kill`
  and `start` (started again in the case's own `finally`): `503` `unavailable` while it is away; the reload's two
  lines, once each; the same process serving again; the first write after the return refused once more and then
  stored. The README's sentences are of that case or marked as read.

**Found, not changed.** While the reload of the accounts is refused a request is answered before its body is read,
and the listener then closes the connection although the answer says `Connection: keep-alive` (seen with a raw
socket that sends its headers first; with the JDK's client the next request on that connection ended `HTTP/1.1
header parser received no bytes` twice). It is the listener's handling of an unread body and not the store's; a
client has to connect again. Whether an answer given before the body should say `Connection: close` is open.

### 9.16 The selection on the storage's record of the largest body, and the review of S2-B5-2 (slice S2-B5-3, 2026-12-03)

S2-B5 and S2-B5-2 were approved and not merged: S2-B1-3 changed the layout row under them (9.13: layout 3, the
record of the largest `limits.bodyBytes`). This slice merged `agent/blabber-message-page` at `88a4a3066` and is built
on it. No sentence of a port, no route's answer, no member of `Config` and nothing of how a page is counted changed;
`Main`'s call of `StoreShape.production` keeps its two arguments. Evidence:
`.local/storage-ports/evidence/blabber-store-selection/followup-2/`.

- **The expectations that followed the storage** (the only existing ones that changed): `ClickHouseMainSuite`'s
  `LayoutRow`, `{"layout":1,"bucket":1024}`, is `{"layout":3,"bucket":1024,"bodyBytes":8192}` (two cases: "serve on a
  database that holds nothing", "check-config reaches no store; migrate lays out"). Its row of a layout to refuse,
  `{"layout":2,"bucket":1024}`, stays, and is refused for its number (`StoreLayout.laid` compares the number before
  it reads a member); the layout case arranges beside it a row with every member this binary writes under a later
  number, `{"layout":4,"bucket":1024,"bodyBytes":8192}`, refused with the same line. The README's row `migrate` of
  "A start" names the record.
- **The two starts, through `Main`** (a case of `ClickHouseMainSuite`, 31 s at a load of 68 to 46). One database,
  three serving processes. Under `limits.bodyBytes` 8 192 the store is laid out with that record. A start under
  1 MiB raises the record in its own `migrate` stage (`Main.run` runs `stage("migrate", …)` for `serve` before it
  serves) and stores, through `POST /api/v1/post`, ten bodies of 1 MiB of control characters: the heaviest a body
  can be, a page of such rows is 8, and ten are beyond one answer of the store (70 MiB against 64). A start under
  8 192 again leaves the record (the layout row holds its two versions, 8 192 and 1 048 576, after each start), and
  a history, a pull of another session and the room list answer: every byte of the ten bodies is counted in the
  history's and in the pull's answer. Full megabytes fit the leg's bound; nothing was made smaller.
- **The README** says what an operator must know of the record ("Selecting it": raising takes effect at the next
  start's `migrate` stage; lowering never makes the pages larger again; 256 rows a page at 8 KiB, 8 at 1 MiB).
  S2-B1-3's advisory (documentation only): `StoreLayout`'s Scaladoc, the README and 9.13 say that a `migrate` beside
  a serving process may raise the record and why the serving process's page stays sufficient.
- **The review of S2-B5-2.** A1: "every request" is a request that needs a credential; `health` and `versions` reach
  neither the accounts nor the store (read from `Http.dispatch`), so `health` does not tell that the store is away;
  the older sentence on a refused reload has the same exception. A2: `PostgresMainSuite` (the PostgreSQL lane, one
  case): `Main` in a child JVM on the lane's own database with a `clickhouse` section beside `database` at an address
  where the case listens: `migrate` exit 0, `serve` to its ready line and exit 0, no line of ClickHouse, nobody
  connects. Mutation, reverted: `Main` waiting for that section after PostgreSQL's pool is opened fails it
  (`clickhouse-unreachable`). A3: `database-wait` is 0.24 to 0.32 s, as the kept report has it.
- **The listener of 9.15's "found"** is the service's own: Ember's server as `Main` builds it (`Main.scala`,
  `EmberServerBuilder` in the stage `bind`) over `http.Connections`' sockets, which only read. `Http.callWithin`
  admits a caller before it reads the body; a request refused there is answered with its body unread. A client then
  sees its `503` say `Connection: keep-alive` and the server close the connection: its next request on that
  connection gets no answer (the JDK's client: `HTTP/1.1 header parser received no bytes`) and has to be sent on a
  new one. Why Ember closes was not read in its code here; seen with a raw socket (9.15).

**After the review of S2-B5-3 (slice S2-B5-4, 2026-12-03).** `PostgresMainSuite` takes its lane's bound of a case,
`ChatSuite.Bound` (60 s, Q297), where it had given itself three minutes; its waits end with that bound; the case is
5.7 s at a load of 34 to 38. The room list in the case of the three starts is said for what it is, in the case, in
"Selecting it" and here: asked by an account with agent sessions and no person in the room, it reads the newest
message and makes no unread count, so it does not depend on the record; the unread count's page is the storage
suite's. (A person with a read mark was not built: the suite has no browser session, and a sign-in with its cookie
and origin would be a fixture of its own.) A kept run: the storage slice's first mutation, the page counted from the
configured limit alone, applied alone, fails that case and no other of `ClickHouseMainSuite`; the start under the
smaller limit ends `blabber failure stage=projection code=store-unavailable` before its ready line. "Selecting it"
says that `check-config` does not read the store and accepts a larger limit without a word, that the first `migrate`
or `serve` with it raises the record for good, and that no command of `Main` shows "migrate it first". The README's
list of what was found and not changed has the listener's close after an answer that came before the body.
### 9.17 Blabber's search on ClickHouse at a chat's size (slice S2-B3, 2026-12-03)

Branch `agent/blabber-search-at-size`, base `3785928dd`. The specification is the Blabber ClickHouse design, its
section 5 with the amendments 13.6, 14 and 15. Nothing selects the store yet. No sentence of a port changed, `shared/`
is untouched, and no statement of PostgreSQL changed. The slice adds no kind and changes no row's form: the layout
number stays 3 (what a storage remembers of retention is in the process and nowhere in the store). Evidence:
`.local/storage-ports/evidence/blabber-search-at-size/` (`verification.txt` is its index).

**Built.**

- *`indexSources` over `outstanding` and `putAll`* (`ClickHouseChatWrites.indexSources`). The index is asked which of
  a batch's projections it does not hold as `put` would leave them, and those alone are written, in one call. A batch
  that changes nothing is five statements and no block at the default body limit. A batch that names a source twice
  is put source by source, which is what the port's "the calls made one after another" asks and what the index's
  `outstanding` refuses to answer (`invalid` for an id given twice). A call of one source is the index's `put` of it
  (one read of its row, where asking first read it twice): the start makes such calls for a batch of the largest
  bodies, the unit nearest to the engine's bound. The in-memory store and PostgreSQL are as they were.
- *The scope hint* (`SearchService.attempt`, `SearchSource.prefix`). A query gives the beginning of the ids of the
  sources of each room in its scope (`RetrievalQuery.under`): 63 bytes a room, the room's digits with their padding,
  so whole groups of three bytes, under which exactly that room's keys lie on ClickHouse. It decides nothing:
  `visibleMessage`, `deliverable` and the invariant of the scope judge each hit as before. Three cases of
  `SearchContract`, on every leg, over a test store whose index answers a wider question than it was asked
  (`support.WidenedIndexStore`): the prefixes a query gives (a named room; a member's rooms; archived ones only where
  included); a hit outside them is put to the reader's predicates at every read of the page (refused: the search is
  `unavailable` after its three reads; readable: the search fails on "a hit outside the query's scope"); a hit under
  them that its reader may not see (a direct message between others) is not shown.
- *A retention part over `purgeAll`, and what the storage remembers* (`ClickHouseChatWrites.expire`, `ExpiryMemory`).
  A part deletes its messages' rows and purges their sources in one call of the index: nine statements where its
  sources hold no more rows of a kind than one range of the index reads (a thousand), and one more for each further
  thousand of the rows of accepted vectors, which the unit deletes one by one. Its range of `blabber.due` begins
  beyond the last key up to which the storage's earlier parts deleted every row they read.
  `StoreShape.ProductionExpiryPart` is 256 (was 8), by the measurement below; the fixture's is 1. A part is a number
  of messages and not a weight, so the storage also remembers, for each room and in the process, what its next part
  may name: *a room's part is halved, down to one message, each time a unit that named some of the room for retention
  is refused as too large or too long, and is the store's part again after a part of the room that ended well and
  left nothing of it.* The refusal reaches the caller with its class as before (the sweep leaves the room to its next
  pass and goes on); the storage reads the class after the unit has ended. **What a part of 256 is bounded by, with
  a profile** (counted; an accepted batch is one `accept` of a source's job): what a unit may change, from about
  1 482 accepted batches a message on, where the unit is refused with its class and the part is halved; the part's
  publications in one answer, from about 6 700 a message on; and a thousand rows of accepted vectors in one answer,
  at batches of about 915 chunks or more whatever the part. So the halving is what happens from about 1 482 to
  about 6 700 accepted batches a message. In the other two cases the unit fails without a class, the part is not
  halved, and the sweep's pass ends at that room at every pass ("Needed of `shared/`" below).
- *`ClickHouseSearchSuite`* (18 cases): the statements of a start that projects everything, of one that changes
  nothing and of one after a single message; a call of one source; a start over what the index holds otherwise (the
  answer off without an endpoint, then on with one; then another chunk size; then nothing); the id prefixes as the
  index reads under them; a part's statements and where its range begins; what the memory never passes (a failed
  unit, a message stored late with an earlier time, a row of the cutoff's millisecond that is not due yet); a start;
  two rooms; production's part; a part refused as too large, through the sweep (the other room's messages deleted in
  the same pass, the room deleted in parts of half the size by the next, its part the store's again after the part
  that left nothing); the visibility table
  in Semantic and Hybrid mode with and without `othersDirect`; the worker's units through the storage's index; an
  owner's preference that parks and frees a job (default on with a pause, default off with a choice); a message that
  expires while its job is queued. `RetentionPartSuite` (4 cases, no server) holds the rules of what the storage
  remembers of retention.
- *The measurements* (`ClickHouseSearchMeasurements`, `blabber/README.md`, "Search at a chat's size").

**Two existing expectations follow production's part** (ruled by the integrator on 2026-12-03, on the measurement;
the owner is told). The first: `ClickHouseStorageSuite`, "production's bucket of 1 024: … retention deletes eight a call", pinned
the part at 8: the shape `StoreShape(1024, 256, 256, 8)`, and two calls of `expire` under the cutoff Start + 20 s
answering `(8, 0, true)` with 17 and 18 the oldest messages left. With the part at 256 its name says 256, the shape's
fourth number is 256, the cutoff is two parts and three seconds after the start (515 s: 514 of the case's 1 030
messages are due, two parts and two more), and the two calls answer `(256, 0, true)` with 513 and 514 the oldest
left. One argument of its arrangement (the cutoff) and its expectations changed, so that the case goes on showing
what it was written to show: a call stops at production's part and says `more`. Its 1 030 messages, their times,
every read and every other assertion are as they were. The second: `MessageWeightSuite` (S2-B1-3's), "a page is as
many of the heaviest rows as one answer of the engine holds …", compares production's shape whole, and the fourth
number of its literal `StoreShape(1024, 256, 256, 8, Production, 8192)` is 256 now: one token, the case's subject
(the page) and every other member as they were. It was found by the PostgreSQL lane on the merged tree, which
failed on it. These two are the only places of the test sources that held the old value. No other existing case,
assertion or bound changed.

**Where the design and the code differed.**

- *13.6, "remembers the last due key it deleted"* is not enough to keep `expire`'s sentence ("with `more` false
  nothing of it is left"). Three more rules were needed, each with a case and a mutation: the key is the last one up
  to which every row read was deleted (a row of the cutoff's own millisecond that is not due yet may precede a later
  row that is: the key holds milliseconds, the row decides by its nanoseconds); it is taken only from a unit that
  ended well; and it is given up when a unit of the storage stores a message whose `due` key is at or before it,
  because a message's creation time is the service's clock, which need not rise. The last is told when the row is
  put, whatever becomes of the unit, and a part's learning is dropped when the room has had an append since the
  part's range began (what a unit learned is taken after it has ended, when the next may already run). The memory
  relies on one serving process a database (Q293).
- *13.6's reason.* The N²/8 rows are read, and cost no time that could be measured at N = 10 000: 1 250 parts of 8
  took 178.3 s with the memory and 177.5 s without, reading 258 and 337 million rows. What made a backlog long was
  the part's size (17.8 ms a message at 8, 0.5 ms at 256).
- *Section 5, "a batch that changed nothing is five statements …: 100 000 messages in about 400 batches, 16 s".* The
  five statements hold where a page of messages holds a batch (the default body limit). The start has a term the
  design did not count: two units a room, the last of which finds nothing (`SearchService.reproject`'s loop, on
  every store). 100 000 messages in 1 024 rooms: 2 266 units, 149 s.
- *Section 4.5, "256 staged `INSERT`s, 4.4 s … an eighth of the bound, so the constant can stay".* At the default
  body limit a batch that projects everything is 7 to 22 s. At the largest admitted body (1 MiB, 128 chunks, two
  staged `INSERT`s a source) one batch of 256 took 50.2 s at a load of 34 to 40 and 55.6 s at 56 to 84, of 60.
- *Section 14, the hint's figures* are of an index without account control. Through Blabber's index a member of 512
  rooms that hold 50 000 of 100 000 messages waits 6.1 s with the prefixes and 6.2 s without (the index's statement
  5.2 and 5.5 s), not two; the prefixes save about 0.2 s at 3, 128 and 512 rooms.
- *Section 2.3, retention*: "5 and the index's purges" is nine statements a part whose sources hold up to a thousand
  rows of a kind.
- *Section 14, "with a profile … the statements are the same"*: they are not. With a profile a source keeps a row of
  accepted vectors for each batch of chunks the worker accepted, `purgeAll` reads them a thousand a range and the
  part's unit deletes each: 17 statements and 9 473 row versions for a part of 256 messages of 1 MiB embedded in
  batches of four (measured, 469 ms at a load of 32). And "a retention part may be 256 messages through `purgeAll`"
  holds only while the part's sources hold fewer than about 380 000 such rows (counted from the engine's measure of a
  deleted row, 707 bytes, against a unit's 268 402 943): beyond that the unit is refused, at every pass. The first
  review of this slice found it; the part's size was first chosen on messages of one chunk alone.
- *Sections 5 and 6.6, "the worker's three units"*: an embedding is six units of the engine, of which three write
  (the claim, the acceptance, the publication) and three only read (since R4 the look for a job that is due, and
  two reads of the job).
- *Section 2.4, a search page* ("one `getAll` for the hits' messages and their `member` rows; `deliverable` without
  a statement"): not built by S2-B1 and not this slice's; a page of ten hits costs 0.4 to 0.8 s beyond the index's
  statement.

**Measured** (the README has the tables and the loads). A start that projects every message of 100 000: 3 872 s. One
that changes nothing: 149 s. A query by one word for a member of 3, 128 and 512 rooms with the hint: 0.57, 1.03 and
6.05 s. A part of 256 messages of one chunk with a profile 147 ms, without 112 ms; of 256 messages of the largest
body with a profile 469 ms; a burst of 10 000 messages of one room in parts of 256 5.2 s; the first part after a
start over 10 000 deleted rows 40 ms. A batch of 256 of the largest bodies at this head (pages of 8, a call a source)
49.9 s of the unit's 60 at a load of 38 to 41. An expired message's job stays in the worker's
queue until the retention part that deletes the message: one `retention.sweepIntervalMs` at the most (an hour in
the example, 24 hours at the most admitted), plus the pass's way to its room, plus an interval for each pass in which
the room's unit is refused or which a failure of the store ends; the part's `purgeAll` frees it and nothing else does.
In the two cases of "Needed of `shared/`" below, where a read of the part is beyond the client's bound, that is
every pass, for that room and every later one: there the stay has no bound.

**PostgreSQL's statements**, by the method of 9.5 (`trace/`): `PostgresChatSuite` (without the three cases this
slice added to `SearchContract`), `PostgresSearchSuite` and `PostgresIndexingPreferenceSuite`, one traced sbt run each
on the base (twice) and on the slice's tree. All three are identical in their unit shapes and in their counts:
14 672 units in 113 shapes, 8 735 in 127, 1 834 in 69. The query's statement and the statements of a start are the
ones PostgreSQL received before. That is the first round's comparison. The second round's, of the merged tree
(the integration head `0bcdd29d7`, traced twice, against `33eff6532`), has `PostgresChatSuite` and
`PostgresSearchSuite` identical and `PostgresIndexingPreferenceSuite`'s 1 834 units in the same 69 shapes with two
counts that differ, 8 against 9 and 8 against 7: the worker's publication transaction, the same 22 statements, under
`SAVEPOINT JDBC_SAVEPOINT_0` in the one shape and `SAVEPOINT JDBC_SAVEPOINT_1` in the other. The driver numbers the
savepoints of a connection, so the name says which pooled connection a unit took; the two runs of the integration
head agree with each other. The two shapes are in
`trace/compare-integration-0bcdd29d7-2-final-33eff6532.details.txt`.

**Mutations** (`mutations/summary.txt`, with the failing assertion of each in its file; fourteen, each applied alone
and reverted, each failing a case; the ten of the first round are run again on this code): `indexSources`
putting every source of a batch (fails the case of a start's statements: a start that changes nothing then reads a
source by its key for each message); the hint as a filter, a hit outside the prefixes dropped before the reader's
predicates are asked (fails "the id prefixes of a query are a hint and decide nothing" on the in-memory and the
ClickHouse leg), and a hit under them shown without them (fails "a hit under the id prefixes of its query is shown
only when its reader may see it" on both); the memory not given up by a message stored with an earlier time; the
memory outliving a start; the memory shared between rooms; a part that deletes its messages and leaves their sources
(fails three cases, among them the contract's "the sweep leaves it in no index" on the ClickHouse leg); an account's
choice to be indexed not read by the index (a preference change that does not free a parked job: fails the case of
the configuration's answer off); the memory taken from a unit that failed; the memory passing a row that was read and
left; a room's part not lowered after a refusal (fails the case of the refused part, where the second pass of the
sweep is then refused as the first was, and `RetentionPartSuite`); a room's part the store's again while something
of the room is left; a refusal that lowers every room's part (each fails the same two); and a start that writes only
the sources the index lacks (fails the case of a start over what the index holds otherwise by what the search then
finds; the case of a start's statements fails too, by the mutation's own read of the index). The first is also the
state before this slice: on it the case of a start's statements fails as it does under the mutation.

**Needed of `shared/` and not built.**

- *One staged `INSERT` for a batch's sources* (known, section 5): a start that projects everything is 38.7 ms a
  message, 65 minutes for 100 000; a batch of 256 of the largest bodies is 50 to 56 s of the unit's 60.
- *A query at a large scope in an account-controlled index*: 5.2 s of the index's statement for 50 000 sources in
  scope, where the shared measurement without account control has 2.0 s. The hint does not touch it.
- *A purge bounded by what it deletes, and reads by weight* (the second review; ruled by the integrator: the remedy
  is the adapter's, in the shared slice that bounds a search page by weight, R5, binding before this store can be
  called fit for production; the storage does not lower a part after a failure without a class, because a store
  that is away is no reason to shrink a part). `purgeAll` deletes every row of a part's sources in the caller's one
  unit and reads them without regard to their weight, in two places. `held` reads the part's publications in one
  range of as many rows as the part names, before the rows of accepted vectors, and a publication's row names a
  stage for each `accept` of its job, 39 bytes in the answer: a part of 256 published sources is an answer beyond
  the client's 64 MiB from about 1.72 million accepted batches on, about 6 700 a message (the review counted 39
  bytes a stage; measured so, beside about 550 bytes for the rest of a row). `acceptedOf` reads a thousand rows of
  accepted vectors from the part's first source on whatever the part names: beyond 64 MiB where batches hold about
  915 chunks or more, for a part of one message too, and for the rows of later messages. Either read then fails as
  an unavailable store, without a class: the part is not halved, the sweep of that room raises, and the pass ends
  there for every later room, at every pass. Counted, not run at those sizes; run on a client of small answers and
  kept as the reproduction that slice starts from (`followup-1/`: the program and its two outputs).
- *The worker's poll outside the writers' queue* was R4, merged while this slice was in review: an expired or
  parked job between two sweeps costs the poll's look (191 ms against 34 by the shared adapter's figures) and no
  longer the writers' queue.

**Found, not changed.**

- *Two units a room at every start* (above): `reproject` could end a room at a batch of fewer than 256 messages,
  which the port's sentence of `chatMessages` permits; it would change PostgreSQL's transactions at a start and the
  count of units that an existing case of `SearchContract` asserts, so it is put to the owner.
- *The batch of the projection is the service's constant* (9.6): with bodies of 1 MiB it is at the engine's bound
  on a loaded host, and a start that fails `unit-too-long` there fails again at every start. A batch bounded by the
  weight of its bodies, or a store that gives the batch, would remove it.
- *A search page reads each hit's message and asks the index for each hit* (S2-B4's).
- *`ClickHouseStorageSuite.named`* calls the adapter's statement over the messages' typed columns "several reads"
  (its parameter `rows` begins like a range's); `ClickHouseSearchSuite` names it by its text.

**Proposed amendments of the design**: 13.6 with the three rules and its measured gain; 5 and 2.3 with two units a
room, nine statements a part, and the figures at 100 000; 4.5 with the batch of the largest bodies; 14 with the
figures through an account-controlled index, 256 as the part measured with a profile on messages of one chunk, the
statements of a part as a function of what its sources hold, the bound of a unit in rows of accepted vectors
with the storage's halving, the band in which the halving holds (from about 1 482 to about 6 700 accepted batches a
message for a part of 256), and the two reads that are beyond the client's bound without regard to the part (a
part's publications in one answer; the range of accepted rows); "three units" of the worker are six, three of
which write.

**Left of the two PostgreSQL suites of search by meaning** on this leg: the README names the cases ("Tests", "Not on
that leg yet"); what those suites hold of PostgreSQL's own (the schema's role, a query's plan, a preference change's
row locks) has no counterpart here.

**Left for the slices that follow**: the pull at a snapshot (S2-B2); a search page's hits in one read, the room list
and `members` as statements (S2-B4); whether the bound of 512 rooms and the search's deadline stand on this store
(S2-B5, with the six seconds); the native lanes (S2-B6); the migration (S2-BM), whose import writes `blabber.due`
rows with the server stopped, which is what a start's empty memory is for.

### 9.18 Blabber's pull on ClickHouse in two parts, its acknowledgements in steps, and the storage's admissions (slice S2-B2, 2026-12-03)

Branch `agent/blabber-pull-in-steps`, base `7a0d4ccfe`. The specification is the Blabber ClickHouse design: 2.3, 2.5,
2.6 (a) and (b), 2.7, 3.2, 3.3, 4.2, 4.3 with the amendments 13.4, 13.5, 15 (as 18 restates it), 16 (i) and (ii), 17
and 18. No sentence of a port changed, `shared/` is untouched, no statement of PostgreSQL changed, the in-memory store
and the test store that writes later are as they were. No kind is added and no row's form changes: the layout number
stays 3 (the count `n2` of a participant's description was written since S2-B1 and is read now). Evidence:
`.local/storage-ports/evidence/blabber-pull-in-steps/` (`verification.txt` is its index).

**1. The pull in two parts** (`blabber.storage.clickhouse.PullSteps`). The answer is `PullRule.atSnapshot` in a unit
that only reads, with the participant's mark as that state has it; what was decided waits in the storage; a step is
one unit that may write, and steps run one at a time, driven by a fiber that the first waiting pull starts and that
ends when nothing waits. A step takes what waits *when its work begins on the writer's thread* (what came while its
unit waited for its turn is in it), reads every row it decides from in one statement before it decides anything, and
records each pull inside a scope of the unit by `PullRule.Decided.written`. A pull is cancelable while it reads its
answer and not from then to its step's end. A step's failure is each of its pulls'. A step whose unit never began
(refused by the queue of units that write, or it waited there too long) has taken nothing: it then takes what waits
at that moment, as far as a step reaches, and fails those pulls with its failure, so that no pull is taken by two
steps, no step runs while nothing waits, and a pull that came when `n` waited before it is answered or failed by the
`n + 1`-th step after its arrival.

Every sentence of 2.5's table for a pull holds by the mechanism named there, with two differences from the design:

- *A step's size.* 2.3 has a step of 256 pulls read in one `getAll` of 1 024 keys; the engine's bound is 256 keys a
  call. A step takes as many pulls as the keys of one call hold (`PullSteps.StepKeys`: four rows a pull, shared where
  pulls have them in common: 127 pulls of one room's sessions, 64 of sessions of 64 rooms; and 127 pulls at the
  most, see "After the first review"), chosen against 256 pulls
  in three calls by measurement: 2 120 against 2 170 pulls a second, half the hold of the queue, and one statement
  for a group commit to declare.
- *Where the queue's bound is counted.* The storage holds as many pulls as the service has connections from a
  pull's beginning, not from its answer: one beyond them is refused before it reads.

**2. The mark** (2.6 (a)) is the participant's id with the count `n2` of its description row, read in the answer's
snapshot and in the step. Equal: `Since.OnlyAcknowledgements`, the answer stands whatever the head has become, and
the reach is written. Otherwise (`Since.Written`; also where the participant is gone or another has the session): the
pull is decided again. The storage never passes `Since.Unknown`, so it never compares the head. 13.5's three points:
(i) the standings of a step's pulls are counted, not read together (the README's figures: three statements and 22 ms
a pull that is decided again; reading them together is the shared account adapter's to offer); (ii) a step fails a
pull `conflict-with-writer` in one process where it would be decided again with more than a page above its cursor,
without judging its caller again, and the README lists it; (iii) the gate is a constructor hook, below.

**3. The hook** (`StepHook`, a constructor value of the storage and no part of a port; `Main` names
`StepHook.None`, which is `transaction(work)` and nothing else). `unit(transaction)(work)` runs the unit of work of
one step: a suite waits there for its gate, so a step is held before its unit arrives in the queue of units that may
write, with nothing of the engine held, and a suite puts `FailingChatStore` there so that a failure armed for a pull
is the step's. `taken(pulls)` is told how many pulls a step whose unit ended well took, those that came out empty
among them. It holds nothing inside a step: what falls there is shown by the engine's fixtures (a second engine, the
server killed, the queue full).

**4. The admissions** (3.3; `StoreAdmissions`) are constructor values of the storage that `Main` derives from
`maxConnections`, with no member of the configuration: 32 units that only read at once (by measurement: the server
answers 32 of a pull's reads at once as fast as one, 18 ms against 16, and 64 half as slow again) and as many
waiting as there are connections; as many units that may write waiting, and 16 more for what no connection waits
for; as many pulls; and for `background` an admission of its units that only read, 8 of the 32 places with as many
waiting, which refuses as the engine's admissions do. `background` is therefore another object than `chat` in front
of the same store; nothing in main sources relied on the two being one. What each caller of `background.read` does
with such a refusal is what it did with the engine's: the hub's dispatcher logs a line and offers the batch to the
sockets without the members' read; a socket's authorisation of a hint raises and the socket closes; a sweep's pass
ends and is made at the next interval; a start's projection ends the start.

**5. Existing cases that pinned what this slice replaces**, each restated in a commit of its own after its failing
run was kept (`failing-first/`), by the owner's standing rule for a case of the ClickHouse leg alone that pins how
the adapter runs an operation (Q358): `ClickHouseStorageSuite`'s pull held across a second engine's detach (old: the
pull fails `conflict-with-writer`; new: it is decided again in its step, judged twice, and answers empty), whose old
assertion a new case shows for a step that is open across the other process's commit; the same suite's pinned
statements of a pull (old: four and five; new: the reading unit's and the step's, six and seven);
`ClickHouseBlabberStorageSuite`'s "background is chat" (old: `background eq chat`; new: a read through `background`
of what a request stored through `chat`), with the admission's own case in `ClickHouseStorageSuite`. And one fixture
change by the owner's rule for a case whose store moves into a fixture (Q359): `BatchingPullCases` and the routes'
held case take their store through `HeldStore`, three lines of one case among it; the legs of the test store ran the
same 30 cases with the same results before and after (`fixture/by-leg.txt`).

**6. Cases.** On the adapter with its steps held: `ClickHouseHeldPullSuite` (the 15 cases of the form that goes by
the store's mark, the cursor beyond the head and the failed step with both failure points among them) and
`ClickHouseHeldRoutesSuite` (1). `ChatPullContract`, `StoreFailureContract` and `StoreFailureHttpContract` on this
leg with the failing store under the steps. `ClickHousePullSuite` (11): two pulls of one participant in one step; an
attach of the session and messages in the gap, with more than a page above the cursor `conflict-with-writer`, and
through the routes `503` with `Retry-After: 1`; an archive and the absence sweep in the gap; a pull's work that
throws after it wrote; a step refused by the queue of units that write; a pull beyond those the storage holds; the
server killed after a step's block landed and before it is whole; two engines on one database, each way; a step at
its size. `ClickHouseStorageSuite`: the background's admission and the production admissions.

**7. The design's 16 (i) and (ii).** The port states each of the three sentences, so each is now a case of a
contract on every leg, and passes on PostgreSQL and in memory as they are: a second message of one sender and request
id is refused and nothing of its unit exists (`ChatStoreContract`); every participant of a room of sixteen sessions
and a person is read, by session, in the roster and in the room list's counts (`ChatStoreContract`); a pull far
behind its room with a limit below what lies above its cursor answers the newest and counts the others
(`ChatPullContract`). On the ClickHouse leg they cross the request row's read, three pages of participants and the
count over the buckets' typed columns; the mutations that only `ClickHouseStorageSuite` caught fail them now.

**8. Measured** (`blabber/README.md`, "The pull, in steps, and the admissions", with the loads): a step of 127 pulls
of one room 66 ms; a post beside 64 waiting sessions 167 ms and beside 256 249 ms, where it is 115 ms alone and where
S2-B1's pulls put 2.4 to 24 s of units before the next post; 371 and 518 pulls recorded a second in those rooms;
256 attaches at once all served within 10.4 s, of 1 000 a quarter refused after the queue's 30 s; the standings of a
step of 127 pulls decided again 2.8 s; the worker's look 65 to 72 ms at 3 000 parked or expired jobs, a claim 192 ms.
The figures confirm that the report as an operation of the port (2.8, item 7) is needed for the reason the design
gives (each report is a unit of the queue); its size was not measured (one person reported).

**Mutations** (`mutations/summary.txt`; 17, each applied alone and reverted, each failing a case on the ClickHouse
leg). The three of 2.6 (a) as they apply here: the cursor written in place of the reach; the mark not compared, which
takes the place of "the head not compared", since the storage never passes `Since.Unknown`; the mark not raised by a
`reattach` that changes nothing. Those of 9.9's follow-up that apply: an answer returned before its step; every pull
of a step given the first one's outcome; a failed step answered as success for one of its pulls; a pull cancelable
between its answer and its step. And: a step that takes one more than its size; pulls of one participant written out
of their order; a step that fails before its work leaving its pulls waiting; a `background` without its admission; a
pull decided again reading beyond a page inside the queue; no scope around a pull of a step, and a dropped scope not
forgotten by the unit; and the three that only `ClickHouseStorageSuite` caught before (a page of participants that
drops its last row, the count of a pull far behind counting its own messages, the request row not read before a
message is stored), which fail the contracts' new cases on this leg.

**PostgreSQL unchanged.** No main source outside `blabber.storage.clickhouse` changed but a Scaladoc of `ChatService`
and `Main`'s ClickHouse branch. The statement trace by the method of 9.5 (`trace/`), four suites at the base
`7a0d4ccfe` and at `d9cc962d0` without this slice's three contract cases: `PostgresChatSuite` identical (14 828 units,
111 shapes); `PostgresChatStoreSuite` (51 shapes), `PostgresChatPullSuite` (24) and `PostgresSemanticsSuite` (65) the
same shapes, their counts differing only for units of cases that race (a pull beside posts, the pool's resets of a
connection, the probe for a waiting lock), as two runs of one tree differ (9.9).

**After the first review** (two required changes, both built; their failing runs on `2eb443ee1` are
`failing-first/02-…`). (1) *A step is bounded twice*: by the rows it reads and by the pulls it takes
(`PullSteps.StepPulls`, 127). The rows did not bound pulls of one session, which share all four, and a step decides
each pull that the mark tells again by itself: three hundred pulls of one session and an attach of it were one step,
and a writer that arrived as it began waited behind all of them. The number is chosen from the worst step that was
measured, every pull decided again with a credential in the account rows and 200 messages above its cursor: 4.7 s
for 127 at a load of 28, a sixth of the queue's 30 s and a thirteenth of a unit's 60 s, at the lightest rows (what
that figure does not bound is (3) of "After the second review"). The case holds three hundred such pulls in
steps of 127, 127 and 46 with a unit that arrived during the first step stored after that one step. So "any number
of one session" is withdrawn where 1 above and the README said it. (2) *Nothing a step fails with ends the steps
while pulls wait*: what the hook or the storage throws where the unit's effect is made is the step's failure as a
failed effect is, what the hook throws when it is told what a step took is not heard, and the steps go on whatever
a step failed with. Two cases with a hook that throws in the call; three mutations more (the bound by pulls
removed; each of the hook's two calls not deferred), 20 in all.

**After the second review** (slice S2-B2-2, by a second author: two required changes, both about cancellation, and
the text of one advisory; the integration branch merged at `04cedd83f`; evidence in `round-3/` of the slice's
directory).

(1) *The background's admission is one state* (`Places`). It was the shared runtime's expression, a semaphore's
`acquire` under `timeoutTo` inside a resource's masked acquisition, and there the caller stays masked while it
waits: a poll unmasks only in the fiber that made it, and `timeoutTo` runs its source in a fiber of the race.
Reproduced on `cd8029f86` by a probe with one place and one unit that may wait (`round-3/probes/`; loads 41 to 54):
in 20 rounds of 20 a waiting unit that was cancelled was still counted 200 ms later, one more unit was refused
`admission-full`, and whoever cancelled it returned when the wait's time had passed (after 1.97 to 1.99 s of a wait
of 2 s) or when a place was given (after 1.00 s). *That a place is lost where the wait's time meets a place being
given did not show*: 15.9 million rounds in ten minutes, the place given back as the wait's time ended and the
waiting unit having it in half of the rounds, and no place lost (57 times a unit waited its 2 ms in vain for a
free place that a later unit had at once: pauses of the process, at a load that rose from 51 to 361). By the
library as the build has it, cats-effect 3.7.1, it does not happen: `IO.timeoutTo` cancels its source, joins it
and returns the value of a source that had one (`IO.scala` 851 to 856); a fiber whose program has ended ends as
succeeded whatever cancellation it had not observed (`IOFiber.scala` 1493); and a waiter of the semaphore that is
cancelled in the instant in which it is given its permit gives the permit back (`Semaphore.scala` 188 to 193). The
expression was safe by those three properties of that version and by nothing of its own.

As built, the free places and the line of the units that wait are one value (`Places.Line`), and each change of it
is one atomic step: a unit arrives (it has a place, or stands in the line, or is refused); a place is given back,
and the first of the line has it and stands in the line no longer; a wait ends by its time or by a cancellation,
and the unit leaves the line where it still stands in it, or passes on the place it was given in that instant
where it does not. So who has a place and who has left is decided once, in that value, and a place is held by a
unit that runs, or free, whichever of two endings was first. The wait is cancelable in the caller. The order of
arrival, the two codes and what the count counts are as they were. The same probes on it: in 20 rounds of 20
whoever cancelled returned within 6 ms, the unit was counted no longer, and one more unit was admitted to the
line; 17.9 million rounds by the wait's time and 65 million by a cancellation that meets the place given back, no
place lost, and no unit waited in vain for a free place (a free place is taken without a timer).

Cases. `PlacesSuite` (5; the admission by itself, without a server, with the suites of no store): a waiting unit
cancelled while every place is held (whoever cancelled it has returned, it is counted no longer, one more is
admitted where it stood and has the place given back first); a wait that runs out, and not before, and leaves the
line; the order of arrival of eight, the third cancelled; a unit cancelled as its work begins; and the two endings
made to meet, 2 000 rounds by the wait's time and 2 000 by a cancellation, each earlier after a round in which the
unit had the place and later after one in which it had not, with the places counted after each round (about 3 s of
the case's 60 at a load of 35). `ClickHouseStorageSuite`, through the storage: a read of the background that waits
and is cancelled, and its replacement admitted while both places are held by open units. On `cd8029f86` two of
`PlacesSuite`'s five and the storage's case fail (`round-3/failing-first/`); the rounds pass there, as the probe
says they must on this build: what they hold now is the passing on of a place, which a mutation shows.

*The shared runtime's admission is the same expression* (`ponygirls.runtime.Admission.run`: under the PostgreSQL
pools and under the engine's readers), and it is not changed here. The same probes on it: 20 rounds of 20 (one
more unit refused `admission-full`; whoever cancelled returned after 1.98 s of 2 s, or after 1.00 s where a place
was given), and 16.2 million rounds in ten minutes with no place lost. So a read of the engine that is cancelled
while it waits for a reader's place keeps its place in that line until it is given one or its wait has passed, a
pull's read among them. Told to the integrator, for its owner.

(2) *A step ends its pulls whatever ends it.* A cancellation raised inside the effect of a step's unit, or inside
the one in which the hook is told what a step took, cancelled the fiber of the steps (`attempt` catches none): the
pulls of that step and every later pull waited for ever, masked, each holding its place among the pulls the
storage holds. Now the fiber of the steps runs neither of a step's two effects itself: each runs in a fiber of its
own, whose end the steps read (a value, an error, a cancellation). *The failure of a cancelled step is
`outcome-unknown`*, for the pulls it took and, where its work had not begun, for what waits for it: the engine's
sentence is that a unit which runs runs to its end whatever becomes of its caller, so the block of a step that was
cancelled may yet be written, and the storage cannot say that nothing of it exists; what waits for a step whose
work had not begun when it was marked over is not written and is told the same, less than is known and safe.
*What a step took and that the step is over are one state* (`PullSteps.State`: the step's number, and what its
work took): the work of a step that is over, where its unit runs on and the work begins only then, takes no pull
and fails before it reads or writes, so no unit takes a pull whose step no longer answers for it. The hook's
hearing of what a step took, cancelled, is not heard, as one that throws is not.

*Who can cancel the fiber of the steps, and what a close does.* Nothing holds that fiber (it is started by the
first pull that waits and is no child of that pull's caller), so nothing outside it cancels it, and it runs no
effect of a hook or of the storage itself, so nothing inside does. The storage has no close of its own. When the
engine is closed, the units that wait are refused `runtime-closed` and so is every later one: each step fails
with that and fails what waits, step by step, and a pull that is made afterwards fails so where it reads. No pull
is left waiting; a case holds it, and it passes on `cd8029f86` too: a close strands no pull, before or after.

Cases, through the fixture's hook (`HeldSteps.cancelAtUnit`, `cancelAtTaken`), each with the affected pulls'
outcome and a later pull taken by a later step: the unit's effect cancelled where no unit was asked for; cancelled
while its unit is open and before the step's work began in it (the pull that waits fails at once; the unit runs on
and its work, which begins when the step is over, takes neither that pull nor the one that waits by then, which
the step after it records); cancelled after the step's work is done in the open unit (both pulls fail at once,
nothing of them written yet; the unit runs to its end and their acknowledgements are read afterwards; a pull that
came meanwhile is recorded by the step after it); the hook's hearing cancelled after the unit ended well (the
pulls answered as recorded). And the engine closed while pulls wait. On `cd8029f86` the four cancellations fail,
each with a pull that is never answered.

(3) *The worst step was measured at the lightest rows* (the first family's advisory; text only). The 4.7 s for 127
pulls were taken with 200 messages of about 30 bytes, without recipients and without outlooks. A pull that is
decided again reads a range of messages that costs what a page weighs, and a page is bounded by weight, up to one
answer of the engine: a step of many such pulls over heavy pages can last longer than a unit that may write waits
for its turn (those units are then answered `admission-timeout`) and longer than a unit may last (the step then
fails `unit-too-long` with every pull it took; nothing of them exists, and made again they read outside the
queue). The README ("The worst step"; "What is not there yet") and the Scaladoc of `PullSteps.StepPulls` say so,
and "at the most" is gone. Nothing bounds what a step spends on the pulls it decides again, and no step over heavy
pages was measured: both are the slice's that sizes this store under load (S2-B4), binding before the store is
called fit for production.

**Mutations of the second review** (`round-3/mutations/summary.txt`; 14, each applied alone and reverted, each
failing a case). Of the admission: a unit that leaves the line still counted there; the place of a unit that has
left not passed on (the rounds fail at their eighth); a wait that runs out leaving its unit in the
line; a unit not cancelable while it waits; a place given back to the last of the line; a unit cancelled with its
place keeping it. Of the steps: the pulls of a cancelled unit told nothing; a step's effects run in the fiber of
the steps; the work of a step that is over taking what waits; the hook's hearing run in the fiber of the steps.
And four of the earlier twenty whose lines this round rewrote, in the lines as they now are (every pull given the
first one's outcome; a failed step answered as success for one pull; a step that fails before its work leaving
its pulls waiting; a step's effects not deferred where they are made). 34 in all.

**Where the design and the code differ** (the code holds): 2.3's step of 256 pulls and 1 024 keys (above); 2.3's
"the queue admits" counted from a pull's beginning; 3.3's `background` "is the same store as `chat`" is the same
store behind an admission, another object; 2.5 and 3.2 say a unit is refused `conflict-with-writer` only while a
second process writes (13.5 (ii) already corrects it); 4.2's `a` and `b` of a step are 33 ms and 0.26 ms a pull,
not 50 and 0.33; 13.5 (i)'s "several seconds at W = 256" is 2.8 s for the 127 pulls a step takes.

**Left**: the report as an operation and the reads in few statements (S2-B4); a bound on what a step spends on the
pulls it decides again, with the measurement of a step over heavy pages (S2-B4; binding before production); the
shared runtime's admission, in whose line a cancelled waiter stays until its wait ends (its owner's); the route
table measured again (Q327); whether the 30 s of the queue becomes a member of the configuration; the standings of
a step's pulls in one statement (shared); group commit, in which a step is one member with its one read declared.

### 9.19 One participant's pulls are written in the order in which they reached the storage (slice S2-B2-5b, 2026-12-04, owner decision Q405)

Branch `agent/blabber-pull-order`, base `4a03f15a3`. The diagnosis is D4
(`.local/storage-ports/evidence/blabber-pull-report-order/REPORT.md`); what is built is its form "per participant"
(its 5 (a)), by the owner's decision Q405, the part that is this slice's: "(b), an adapter correction in Blabber's
ClickHouse chain, no test changed: the reports of one session's overlapping pulls are written in the order in which
the pulls reached the store, as before S2-B2." The decision's other part, the waiting condition of the contract's
R34 case, is another slice's and is not in this slice's base. No sentence of a port changed, nothing under `shared/`
changed, no existing case changed, and no statement is added, removed or reordered on either store: the pinned
lists of `ClickHouseStorageSuite` and `ClickHousePullSuite` stand. Main sources: `PullSteps.scala` (39 lines of code
added, 10 removed), and an accessor in `ClickHouseChatStore` and in `ClickHouseBlabberStorage`. Evidence:
`.local/storage-ports/evidence/blabber-pull-order/` (`STATE.md` is its index).

**What was wrong.** Since S2-B2 (9.18) a pull took its place in the steps' queue when its answer *had been read*.
The reads of several pulls run at once and end in no order, so of two pulls of one session that overlapped the later
one could be written first, and the earlier one's sight and activity then stood: within the port's sentence, which
promises no order among the pulls of one participant, and against the wire contract's comment ("so that the report
that arrived last stands"). D4 measured the contract's R34 case failing in 50 and in 55 of 200 unforced runs on the
two trees that have S2-B2, and in none of 200 on the tree before it.

**What is built.** A pull stands in the *line* of its participant from the moment it is admitted, before it reads
anything: the line of the room, the owner and the session key it names, under the number it came as. (Not under the
storage's key of a participant, which is refused for parts that no key holds: a pull of such parts finds no
participant, and has its line as every pull has.) When its answer is read it joins the queue once every pull that
stood in that line before it has joined or has ended without an answer: it answered empty, it failed, or it was
cancelled while it read. Until then it waits in the line with what it decided, outside the queue, and the
participant's later pulls behind it. The lines are in the one `State` with the queue (`PullSteps.State.lines`: for
each participant that has a pull outside the queue, those pulls by their numbers, each with what it decided once
its answer is read), and every change of a line is one step of that state, in which the pulls whose turn has come
with the change join the queue in their order: those of the line whose answers are read, up to the first that
reads still (`turned`). So who joins, and after whom, is decided once, with the change that lets them, and not by
which fiber ran first afterwards. Four things change a line: a pull comes; its answer is read; it ends without one;
it is cancelled where it waits. The queue, the steps, a step's two bounds and what a step does with what it took
are as 9.18 has them, and "in the order in which they came" is true of the calls again where the pulls are one
participant's.

**Cancellation.** A pull that waits in its line is cancelable there, and leaves nothing: it stands in the line no
longer, and whoever cancelled it returns at once. A pull that is cancelled in the instant in which it joins the
queue has joined: in the one state it either still stood in its line, and left it, or it did not, and then it waits
for its step, as a pull that is cancelled in the queue always did. 9.18's "not cancelable from its answer to its
step's end" is now "from the moment it joins the queue".

**What a waiting pull holds, and for how long.** Its place among the pulls the storage holds
(`StoreAdmissions.pulls`), and nothing of the engine: its unit that only reads has ended, so it has no reader's
place, and it is not in the queue, so no step takes it. It waits for as long as the pulls before it read, and a
read is bounded as every unit that only reads is: in a serving process 30 s for a reader's place
(`StoreAdmissions.Wait`), then a unit that reads within 60 s of its opening read (`EngineConfig.production`), each
statement, the opening one too, awaited 25 s: about two minutes at the most, were a read to spend all of it. That
an earlier pull is cancelled does not shorten the wait: see "Found, and not changed", 1. So a slow read holds back
the later pulls of its own session, which are that client's own overlapping requests, and no other session's.

**What is not promised.** Nothing of pulls of different participants: each joins the queue when its answer is
read, whatever a pull of another participant does, as since S2-B2. The form that orders all pulls (D4's 5 (a) "as
asked") was not taken: there a slow read at the head holds back every later pull of every session for up to that
bound, while the pulls the storage holds fill up. And nothing new of the port: `ChatStore.pull` says "in an order
that is the store's and need not be that of their calls" as before, and the test store that writes later
(`BatchingPullStore`) keeps the order of its reads' ends; it no longer models the adapter in this one respect.

**Cases** (8, appended to `ClickHousePullSuite`, which has 27; the ClickHouse leg alone). Nothing holds the steps in
them, so a pull that is in the queue is written and answered. An earlier pull's read is held by a judgement at
which its unit that only reads stays open, or by a unit of the case's own in the engine's one reader's place, each
bounded by the engine fixtures' wait. No case sleeps to let something happen: what a case waits for is a state of
the storage (`ClickHouseBlabberStorage.pullsLined`: how many pulls read still, and how many have read and wait in a
line), by the suite's own bounded poll, and a pull is awaited the same way, so each fails by an assertion.

1. *Two pulls of one participant, the earlier one's read open.* The later one reads its answer and waits in the
   line: not answered, nothing in the queue, no step, nothing written. When the earlier read ends one step takes
   the two, the earlier first: one version of the acknowledged state in one block, with the earlier pull's
   sequence and the later pull's sight and activity.
2. *The earlier pull answers empty* (it read a state in which the session had no participant; the session attaches
   while its unit is open): the later pull joins the queue when it has ended, and its report stands.
3. *The earlier pull fails* (its judgement throws): the same, and nothing of the earlier pull exists.
4. *The earlier pull is cancelled while it reads*, its unit waiting for the engine's one reader's place: it ends
   when the place is given to it, its caller never judged; the later pull then reads, joins and is answered, and
   nothing of the earlier one exists. The case asks for the cancellation before it has the place given, by the
   first, synchronous step of the fiber's `cancel` (`syncStep`): whoever calls `cancel` returns only when the fiber
   has ended, and that is what the case then brings about ("Found, and not changed", 1 and 2).
5. *A pull that waits in its line is cancelled.* Whoever cancelled it has returned while the earlier pull reads
   still, the line holds the earlier pull alone, and nothing of the cancelled pull is written, then or later; a
   third pull of the participant waits for the earlier one alone, and one step writes those two.
6. *The order is each participant's own.* While a pull's read is open, a pull of another session of the same
   account in the room and a pull of another account's session are each written by a step and answered.
7. *Three pulls of one participant whose reads end in the reverse of the order in which they were admitted.* The
   third and the second wait in the line with their answers; one step then writes the three in the order of
   admission: of the six orders in which a step could write them, the one that leaves the sight and the activity
   the case reads.
8. *What a waiting pull holds.* With two pulls held at once and two readers' places: while the earlier pull reads
   and the later one waits, a pull of another participant fails `admission-full` before it reads, and a unit that
   only reads has the second reader's place at once.

**Mutations** (`mutations/summary.txt`; 11, each applied alone to `PullSteps.scala` and reverted, with
`ClickHousePullSuite` and `ClickHouseHeldPullSuite` run on each, 42 cases; the numbers are the cases' above). The
six that were asked for: *the registration left out* (a pull that comes stands in no line, and so joins the queue
when its answer is read: the behaviour before this slice) fails case 1, where the later pull is written and
answered while the earlier read is open, and the seven other cases with it; *the release after an empty answer left
out* fails case 2 and no other; *after a failure*, case 3; *after a cancellation while it reads*, case 4: in each
of the three the later pull is never answered; *the waiting pull's own cancellation leaving its place in the line*
fails case 5, and with it the held suite's pull that is cancelled while it waits for its step; *the order made
global*, one line for all pulls, fails case 6, where the other participants' pulls wait. Five more: a pull that
waits in its line not cancelable there (case 5); a pull that is cancelled when it has joined the queue not waiting
for its step (the held suite's case, which S2-B2's mutation of the same failed: 9.18); the line without the session
key (case 6); a change of a line letting its first pull join and not those behind it (cases 1, 5, 7 and 8, and the
existing case of three hundred pulls of one session, whose pulls then never all reach the queue: that case crosses
the lines too, and passes); the pulls that join with one change joining in the reverse of their order (cases 1, 5
and 7, each by the values it reads at its end).

**Found, and not changed.**

1. *"A pull is cancelable while it reads" is true of less than it says* (9.18, and the Scaladoc until this
   slice). A pull's read is the engine's `read`: the shared runtime's `Admission.run` over a blocking effect. By
   the library as the build has it, cats-effect 3.7.1 (the bytecode of `IOFiber`, kept in the evidence), a fiber
   acts on a cancellation where its runloop takes its next effect unmasked, and not where a masked region ends;
   from the end of the blocking effect through the admission's two brackets to the pull's own continuation there is
   no such place. So a cancellation that arrives *while the pull's unit runs* is not acted on in the read: the unit
   runs to its end and the pull goes on, masked. Before this slice it then waited for its step as a pull that is
   cancelled after its answer; now it does that where it has joined the queue, and where it waits in its line it is
   cancelled there and leaves nothing. A cancellation that arrives *while the unit waits for a reader's place* is
   acted on when the admission gives the place or when that wait has passed (9.18, "the shared runtime's admission
   is the same expression"), and then the unit never runs. A probe without a store, on the shape of a pull's
   read, shows both (`probe/CancellationProbe.scala`, `runs/probe-2-cancellation.*`): asked for while the unit
   ran, in 500 rounds of 500 the unit ran to its end, the read's own finalizer did not run and the effect went on
   after the read; asked for while the unit waited for the admission's one place, in 200 rounds of 200 the unit
   never ran and the read's finalizer ran. The Scaladoc's paragraph on cancellation says it now. Nothing of it is
   against the port, which lets a store defer a cancellation.
2. *Whoever cancels a fiber cannot know when the cancellation is asked for*: `cancel` returns when the fiber has
   ended. With the cancellation started in a fiber of its own and the cancelled fiber let go at once, the fiber
   was past its next poll in 119 and in 130 of 2 000 rounds (the same probe, its two runs); asked for through
   `syncStep`, which runs the first step of `cancel`, the one that marks the fiber, on the calling thread, in none
   of 2 000. So the fourth case asks so; were another version of the library to mark the fiber later, the case
   would find the cancelled pull's caller judged, and fail.
3. *The contract's R34 case can still be made to fail, on every leg*: held before `ChatStore.pull` is called, its
   condition "the older pull waits" already holds and the newer pull reaches the store first (D4, 2.1). That is the
   case's waiting condition, the other part of Q405.
4. *"The first pull that waits starts them"* (the Scaladoc's "Who runs the steps") is as it was. The steps begin
   when a pull joins the queue while none runs, and the fiber that makes it join can now be that of an earlier
   pull of its participant, whose end let it; the steps run in a fiber of their own either way.

**After the review of `01555432b`** (two required changes, both built; rulings `s2-b2-5b`, 1 to 3).

(1) *A pull reaches the storage in one instant* (`admission-order-race`). As first built, a pull reserved its place
among the pulls the storage holds and then took its place in its participant's line, two atomic operations of one
fiber: a pull that had reserved first could take its place second, behind a later pull of its participant, and be
written after it. The eight cases could not see it, since each holds the earlier pull in its read, past both. Now
admission is one step of the one state (`PullSteps.came`, one update of `State`): the pull is refused there, as one
beyond the pulls the storage holds, and nothing of it is there; or it is counted among them (`State.held`, which
replaces the counter beside the state), is given its number and stands in its line, all at once. The order in which
the pulls of one participant reached the storage is the order of that step, which is the order of their numbers.
The capacity, the refusal before any read, when a pull's place among the storage's pulls is given back (when the
pull has ended, whatever it ended with) and everything else are as they were. *No case is added: the property holds
by construction.* After the change no state exists between the two that a case could hold a pull in, without a
hook in the main sources or a sleep; what a case could show of the order from admission on, the eight show.

(2) *What stands of the sight and of the activity* (`activity-without-report`; text). The Scaladoc's "One
participant's pulls" and the README's part on one session's pulls said that the sight and the activity that stand
are those of the pull that came last. The pull that is recorded last supplies the sight; the activity is replaced
only by a recorded pull that carries a report of one, and a pull without one keeps what was there, as the seventh
case shows (the third pull reports none, and the second pull's activity stands under the third's sight). Both
places say that now.

## 10. Chronicle's existing ports (slice S2-PC1, 2026-12-02)

Branch `agent/chronicle-ports-second-store`, from `4ca41490`. The rows C1 to C9 of section 2.6 of
`docs/drafts/20261201-1717-chronicle-clickhouse-design.md` ("the design" in this section), which name the ports that
Chronicle already has (`JobClaims`, `SessionArchive`, `IndexCheckpoints`, `StorageMaintenance`, `ArchiveLifecycle`);
the unification of `chronicle.StorageFailure` with the vocabulary of section 1; and what the `Worker`, the maintenance
pass, a start and the routes do for each class. The rule is this file's: a sentence may become weaker than PostgreSQL
gives and never stronger; PostgreSQL's statements, replies and log lines do not change. Only `chronicle/` and two
documents changed. The ports that slices F5, F6 and F8 extract (`Credentials`, `OwnerMutations`, `UploadStore`,
`RawStore`, `SearchIndex`, `ArchiveIndex`) are slice S2-PC2's.

### 10.1 One failure vocabulary

`chronicle.StorageFailureClass` had eight classes, written for PostgreSQL and already neutral in their words
(`Unavailable`, `Overloaded`, `Closed`, `DeadlineExceeded`, `LockTimeout`, `LeftoverStaging`, `OutcomeUnknown`,
`Fault`). It now has ten, and each class of section 1's vocabulary is one of them:

| Common class (`ponygirls.storage`) | Chronicle's class | What changed |
|---|---|---|
| `outcome-unknown` | `OutcomeUnknown` | the Scaladoc: the unit is whole or absent and the caller cannot tell; PostgreSQL's case of it (a unit cut at its caller's deadline) is named as one case |
| `conflict-with-writer` | `ConflictWithWriter` | **new** |
| `unit-too-long` | `DeadlineExceeded` | the Scaladoc: the class of a unit that ran too long, whether the store ended a statement at its time limit (PostgreSQL's statement timeout, SQLSTATE 57014) or bounds the unit itself. The name stays |
| `unit-too-large` | `UnitTooLarge` | **new** |

`StorageFailureClass.common` and `StorageFailureClass.of` are the two directions; `StorageFailure.classOf`,
`reported` and `code` answer for a failure of either type, so a caller decides on one class whether an adapter
classified the failure (`chronicle.StorageFailure`, which keeps the backend's state and origin for the log lines) or
passed on the common type as it is (`ponygirls.storage.StorageFailure`, which the ClickHouse engine raises and the
shared account adapter passes through). The shared type lacks nothing Chronicle needs, and `shared/` is unchanged.

**What PostgreSQL raises.** Every class but the two new ones: `PostgresFailures.classify` has no branch that answers
`ConflictWithWriter` or `UnitTooLarge` (true by construction; `PostgresFailuresTest` holds it over every code of the
runtime with 22 SQLSTATEs), because PostgreSQL makes the later of two units wait and bounds no unit in what it
changes. Its serialisation failure and its deadlock (40001, 40P01) stay `Fault`, as before. PostgreSQL's own time
bound, the statement timeout, is `DeadlineExceeded`: the class that a second store's `unit-too-long` maps onto, so
that bound has one handling on both stores. The engine's other failures are the adapter's to map (slice A0):
`store-unavailable` and `admission-full`/`admission-timeout` to `Unavailable`, `runtime-closed` to `Closed`,
`lease-ended` to the port's `stale-claim`; `LockTimeout` and `LeftoverStaging` never occur there.

### 10.2 Callers and the classes

`StoreUnits` (`chronicle`) holds the one question and the one policy: whether a failure is the refusal for another
writer, and the bounded repeat (`Repeats.production`: after 50 ms, at most 20 times, the shared worker's bound of
section 1). PostgreSQL raises neither new class, so each of its units runs once, as before.

**The worker** (`Models.scala`: `again`, `unit`, `claimed`, `fencedRecord`; `Worker.repeatedClasses`).

| Stage | `conflict-with-writer` | `unit-too-large` | `unit-too-long` (`DeadlineExceeded`) | `outcome-unknown` |
|---|---|---|---|---|
| The claim (`claim`, `claimInLane`) | made again at once, each try with its own time for the tracked lease; `job claim repeated repeat=N code=…`. Still refused after 20: `job claim failed …`, the lane asks again after the failure back-off; nothing was charged | as every failed claim: `job claim failed`, asked again after the back-off | the same | the same; a claim that did commit runs out with its lease |
| A unit of the attempt: `renew` (the heartbeat beside a step, and between two asks), `progress`, `defer`, `publicationParent`, `windowWork`, `reserveAnnotation`, `rejectAnnotation`, `loadPartial`, `discardPartial`, `continueAnnotation`, `acceptAnnotation`, `checkpoint`, `authorizeModelDispatch`, `discardCheckpoints` | made again within the attempt, with the answer in hand (no model is called again); `job unit repeated jobId=… fence=… unit=… repeat=N code=…`; no attempt and no back-off charged. Still refused after 20: the attempt ends as after a transient failure, `holdTransient`: the job held with back-off, its attempt refunded (`job held … code=database-transient`), Failed after `Jobs.transientBackoff.limit` such holds in a row | not made again; the attempt ends and is charged, `fail(claim, "worker-fault")`, as for a `Fault` | not made again; held with back-off, not charged: the transient class it was for PostgreSQL's statement timeout | charged as a `Fault`, as before |
| The publication (`publishProblems`) | the publication is made again, which is a repeat: it continues after the parts that are written. Then as a unit of the attempt (held, stage `Publication`) | charged | held | charged |
| The retirement after the switch (`retire`) | made again; still refused: `search row retirement left to maintenance`, as every failure of it | left to maintenance | the same | the same |
| The record of a charged failure (`fail`) | made again at once; still refused after 20: `job failure not recorded`, the job keeps its lease and is claimed again at its end | `job failure not recorded` | the same, as before | the same |
| A hold's record (`holdTransient`, `holdProvider`) | a refused try is made again at once, by a deadline of its own, at most 20 in a row; then again after the failure back-off while the lease has `minimumTry` left, as while the store cannot take it; then not recorded | not tried again: `job failure not recorded` | tried again after the back-off, as before | tried again (the record is read again under the fence), as before |

**A maintenance pass** (`EpochMaintenance`, unchanged): whatever the class, the pass ends at the step that failed, with
its one line, and the next pass runs every step again (C8). A refused step is not made again within the pass.

**A start** (`Main`: stage `migrate`, and `reseed-claim-order`). `conflict-with-writer`: the start is made again at
once, at most 20 times (a refused unit left nothing, every unit of a start is idempotent, and `report` gets the
lines of the start that succeeded); still refused, the process ends with `chronicle failure stage=migrate
code=conflict-with-writer …`. `unit-too-large`, `unit-too-long`, `outcome-unknown`: the process ends at once with
the class's code; PostgreSQL's failures are named `jdbc-<SQLSTATE>` as before.

**The routes** (`Http.handle`, `written`, the socket's `execute`; `Application.operation`).

| Route | `conflict-with-writer` | `unit-too-large` | `unit-too-long` (`DeadlineExceeded`) | `outcome-unknown` |
|---|---|---|---|---|
| A unit that writes on a port the HTTP layer holds: `POST /api/ingest`; `POST /api/ingest/uploads`, `…/{id}/parts`, `…/commit`, `…/abort`, `GET …/{id}` (which records an ended lease); `POST /api/collector/progress` | made again inside the request, at most 20 times (the body is decoded once); then `503 unavailable` with `Retry-After: 5`, the reply of an unavailable database, and `request refused: the store was written by another writer first` | `413 too-large`, the reply to a request beyond a size bound; `request refused: it changes more than the store takes in one unit of work`; not made again | `500 unavailable` "request failed", what PostgreSQL's statement timeout is answered on these routes | `500`, as before |
| Every other unit under `handle`: a mutation of `POST /api/jobs/v1` (below); the bearer's or the session's resolution of each route, `/api/login`, `/api/session/refresh`, `/api/logout`, the raw manifest and download, the job route's reads, the socket's upgrade, the bearer phase of `/mcp` | not made again: `503` with `Retry-After` (a read is refused so by no store that reads at a snapshot; the client makes a mutation again under its request id) | `413` | `500` | `500` |
| The account plane (`/api/account/v1/…`, the profile switch; `handleAccount`, not touched) | `503 unavailable`, as every failure of the store there that is not an unavailable one; with `Retry-After` on the dispatcher's routes and the login | `503 unavailable` (never final) | `503` | `503` |
| An operation of the socket | a browser's mutation (`Auth.mutate`, one unit under its request id, which leaves nothing outside the store) is made again inside the operation; then the error `unavailable`, as every failure | the error `too-large` | `unavailable` | `unavailable` |
| An MCP tool call | the tool error `unavailable` in HTTP 200, as every failure | the same | the same | the same |

**Why a token's mutation by the job route is made once** (the review's B1, section 10.6). `Auth.receipted` charges
the owner's job budget (`JobBudget`, in the process's memory) when a token's mutation begins a fresh execution,
inside the unit, before any effect. A unit that the store then refuses leaves no receipt and does not give the charge
back. Made again inside the request it would be charged at every try: one refusal would cost the owner two of its
budget for one mutation, and `ApplyRetryFailed` (2 in 30 minutes) refused twice, or `RetryJob` (20) refused beyond
the bound, would be answered `429 rate-limited` for a mutation that never ran. So the route calls `Auth.operateJob`
once, as before the slice; `handle` answers the refusal `503` with `Retry-After: 5`, and the client's repeat under the
same request id is decided afresh. `Application` makes a browser's mutation again and no token's (a browser is never
charged). To make a token's mutation again inside the request, the charge has to be taken once for the request,
outside the repeated unit: the slice that puts owner mutations behind a port can do that (F5, S2-PC2).

Where this differs from the design and from Haystack:

- **`unit-too-long` is not 503 here.** Haystack answers its PostgreSQL time bound `503`, and `unit-too-long` with it.
  Chronicle answers a statement that PostgreSQL ended at its time limit `500` on its REST routes (only an unavailable
  or closing store is `503` there: restart-robustness spec §5) and `503` on the account plane; the read ports with a
  limit of their own answer `deadline`. `unit-too-long` is that class, so it is answered alike. Making both `503`
  would change a reply PostgreSQL produces today: the owner's to decide (section 10.5).
- **A refused unit is made again inside the request**, where it is a unit of a port the HTTP layer holds, or a
  browser's mutation. Haystack answers it `503` and leaves the repeat to the client.
- **Beyond the bound a job is held, not charged**, where the shared worker returns it with the back-off of its
  attempt: Chronicle has a hold that charges nothing, and a store that goes on refusing is a store that cannot take
  the unit now.
- **A refused maintenance step is not made again**: the design's C8, kept.
- No reply was needed that `chronicle/CONTRACT.md` lacks: `503 unavailable` with `Retry-After: 5`, `413 too-large`
  and the socket's `too-large` exist. The message of the `503` is the existing one, "database unavailable".

### 10.3 The sentences

Core: `Core.scala` (`SessionArchive`). "PG": the PostgreSQL adapters; "memory": `DummyArchive`.

| Row | Where | Before | Now | Read in the two stores |
|---|---|---|---|---|
| C1 | `JobClaims`, "Free, and never waiting for a claim" | "To select and to take, a claim waits for no unit of work that holds a source or a job … A claim never waits for another claim" | "Free, and never held up by a claim": no claim is held up for as long as another attempt's work lasts; two ways a store keeps units apart. On a store whose units hold sources and jobs the old sentences, word for word. On a store that holds nothing and orders its units that write: in a process a claim waits for the units in front of it, each short; between processes it never waits and may be refused (`ConflictWithWriter`), having taken and ended nothing | PG: `FOR UPDATE … SKIP LOCKED` on the source and the job, the probes of `ClaimRule.maxProbes`. Memory: one monitor; a claim waits for the unit that has it, which the old sentence did not say |
| C1 | `JobClaims`, "What it ends on its way" | — | a claim that finds nothing to end and no candidate writes nothing: a store may run it as a unit that only reads | both: an idle claim changes no row (`StoreFailureContract`: the queue, the epochs and the job are as before) |
| C1 | `SessionArchive.renew` | no sentence (inventory 7.3: "a renewal's latency is bounded independently of every other load on the store") | what a renewal does and answers; one short unit; where a store can, it keeps what lasts long out of a renewal's way, and the port does not promise it of every store and configuration: PG with a pool of more than one connection keeps capacity that no other work takes and lets a renewal wait only for a unit that holds a row its claim is checked against, and with a pool of one connection has one admission for everything, so that a long statement delays renewals too; a store that orders its units lets a renewal wait for the units in front of it and may refuse it | PG: `Database.control` (the renewal permit; `Database.controlConnections`: with one connection none), then `current` and `lockJob` on the job's rows. The inventory's sentence was stronger than PostgreSQL twice: a renewal waits for a unit that holds its job, and with one connection for every long statement |
| C2 | `SessionArchive`, "Resumable" | "Two attempts of one job never write staged parts at once: a publication that finds an earlier attempt of its job still writing fails … LeftoverStaging and has written nothing" | two attempts never add parts to the job's staged generation at once, and nothing an attempt writes after its successor began its own staging becomes part of a generation; a store on which a part in flight can still complete keeps it by the successor's bounded wait and `LeftoverStaging`; a store that records a part only under a current claim keeps it by that record (what the lost attempt writes is no part of any generation and is removed) and never raises the class | PG: `stagingLock` with its lock timeout (`PostgresFailures.leftover`). **Not as the design proposed**: "what an attempt that lost its job still writes is never part of a generation" is false of PostgreSQL, where a part in flight completes and the run's later claim continues after it |
| C3 | `SessionArchive` (new first paragraph), `JobClaims` and `IndexCheckpoints` ("Failures of the store"), `ArchiveLifecycle` | each port said "a failure of the store itself is a `StorageFailure`" | "Units of work, and the store's failures": which operations are units; ordering stated as its effect; a store that cannot make the later of two units wait refuses it, `ConflictWithWriter`, nothing of it exists and the caller makes it again; what each port's operations leave after each class | PG: row and advisory locks make the later unit wait; it never refuses one so |
| C3 | `StorageMaintenance`, "Safe beside writers" | "by itself makes no writer fail" | "makes no writer of its own process fail"; between processes the same on a store that makes the later unit wait, and on one that cannot a step's unit and a writer's are refused one for the other as any two units are | PG: a step skips or waits for what a writer holds |
| C4 | `SessionArchive`, "A claim that is no longer current publishes nothing" | "Nothing fences the part's own write: a part in flight when the lease ends or the job is claimed again may still complete. It writes rows of its run …" | "A store need not fence the part's own write. On one that does not (PostgreSQL) …" the old sentences; "A store may fence it: there a part in flight when the lease ends is not written … and the next attempt writes it" | PG and memory: as before (the in-memory store may stay as PostgreSQL is) |
| C5 | `SessionArchive` (the same paragraph); `JobClaims`, "Whom a claim asks" | exclusion was already stated as effects in these ports ("take effect one after the other", "no … takes effect between that check and the write"); the claim "may wait for such a change" | a store may order more units than the port asks for (all that write) and never fewer; a claim may wait for an owner's change "or be refused for it" | PG: per source, owner and job; the inventory's 7.1, 7.6 and 7.7 name the mechanisms |
| C6 | `SessionArchive`, `JobClaims`, `IndexCheckpoints`, `StorageMaintenance`, `ArchiveLifecycle` | no port bounded a unit | a store may bound how long a unit lasts (`DeadlineExceeded`, `unit-too-long`) and how much it changes (`UnitTooLarge`); nothing of the unit exists; which units of each port grow (an ingest, a claim, a publication's start and switch; a start's first phase and `reseedClaimOrder`, which a store with a bound refuses beyond it) | PG: no bound but the statement timeout, which is that class |
| C7 | `StorageMaintenance.deletePurged` | "The purge itself already removed every revision, generation and job of the source and made it unreadable" | the purge, in its one unit, made the source unreadable and removed its revisions, generations and jobs for every reader and claim at once; what else the store kept of them it may remove afterwards, in this step, in bounded units | PG: one transaction with its cascades removes all of it; the step removes the epochs' content, as before. The purge's own sentence is `OwnerMutations`' (S2-PC2) |
| C8 | `StorageMaintenance`, "Idempotent and resumable"; the last paragraph | "Two calls of a step, in one process or in two, at once or one after the other, leave what one leaves" | the same, and: on a store that cannot make the later unit wait one of two calls at once in two processes may fail for the other, with the units it ended in effect, and a later call does the rest; a refused step is not made again within the pass | PG: `FOR UPDATE SKIP LOCKED` and advisory locks |
| C9 | `SessionArchive`, "Resumable" | "A last phase, which keeps no steps, makes the staged pieces searchable (still invisible) and is written anew by every repeat, the part named by the attempt's resume hint first" | the same, and: "A store that makes a piece searchable as it stages it, and visible only through the published generation that holds it, has no last phase, and its resume hint names nothing" | PG and memory have the phase. The contract case of the hint (`PublicationTest`) is not changed: the adapter slice A3 defines it for the stores that have the phase |

Nothing was built for C6 and C7 on PostgreSQL: its statements are unchanged (10.4).

### 10.4 Evidence

Kept in `.local/storage-ports/evidence/chronicle-ports-second-store/` (index `verification.txt`).

**New cases.** `StorageFailureTest` 3 (the vocabulary, no store). `StoreFailureContract` 19 on each store (17 before
the review's follow-up, section 10.6), under a
store that fails where a case says (`FailingStores.scala`: `FailingArchive`, `FailingMaintenance`,
`FailingLifecycle` over the store's real ones; refused, nothing of the unit exists; an unknown outcome also after the
unit took effect), each failure raised in both forms a store may give it: the units of an attempt refused once and twice (ten units, the claim and a refused read
inside the publication among them); the chain's units with annotation continuations; a rejection's record; the
renewal beside a step; a unit refused beyond the bound (held, not charged, the next attempt completes); a unit too
large (charged, made once); `unit-too-long` of the common type; the claim beyond the bound; an idle claim; the
record of a charged failure and of a hold, within and beyond the bound; a maintenance pass for each class; a start
within and beyond the bound and for the other classes; the production bound; a unit of a claimed job and a hold's
record whose outcome is unknown after they took effect. `StoreFailureHttpContract` 5 (4 before the follow-up), over
the routes with PostgreSQL's ports and with the in-memory archive's (`FailingUploads`, `FailingCollectors`): seven
routes refused once and twice, beyond the bound, too large, too long or unknown in the unit's place, and unknown
after the unit's effect. Both of its legs need PostgreSQL: the
HTTP layer is built on `Auth` and `Application`, which are built on `Database` until F5.

**Shown failing first** (`failing-first/`): on the handling before each commit, nine of the then fourteen worker
cases on each store, the two start cases, and three of the four route cases on each leg; the cases that pass there
state what the base already did (a unit too large charged as a fault, `unit-too-long` held, an idle claim).

**Existing cases whose text changed** (two; no assertion of a class PostgreSQL raises changed):
`PostgresFailuresTest`, "the class of each failure of the runtime": "every class has a failure of the runtime" is now
every class but the two that only a second store raises, which are asserted to be exactly `ConflictWithWriter` and
`UnitTooLarge`. `AnnotationContinuationContract`, "SWITCH S7": its list of paid-write failures, one for each class,
leaves out the class that the worker makes again (`Worker.repeatedClasses`); `UnitTooLarge` joined the list with the
outcome `failed`. No case was skipped or loosened, and no timeout changed.

**Mutations** (`mutations/summary.txt`, each mutation with its diff and its log; the campaign before the review's
follow-up is in `mutations/round-0/`): 17 changes of the product, each applied alone to the follow-up's tree and
reverted, with the four suites run on one owned cluster. The five the slice was asked for: a refused unit of a claimed
job charged as an attempt; the repeat unbounded (in `StoreUnits`, and in a record's tries); `conflict-with-writer`
handled as `Unavailable` at one stage (the publication; the write of accepted work; a hold's record, which then
waits the failure back-off); `unit-too-large` made again; a route that answers a refused unit with a final error
(413, and 500 as any failure). Ten more: a route that does not make the unit again; a claim and a start that are not
made again; a route that answers a unit too large as an unavailable store; a unit refused beyond the bound charged
instead of held; a maintenance pass that goes on after a failed step; `unit-too-long` taken for a fault; an unknown
outcome made again in place. Each failed at least one case on every leg it concerns (the worker's, the start's and
the pass's on both stores, the routes' on both legs), and none failed to compile. Twenty-two of the 24 contract cases
fail under at least one; the two others state what an idle claim leaves and the production bound.

**Statement trace of Chronicle's PostgreSQL suites** (`trace/comparison.txt`; the method of 9.5 on the complete
runner: 226 suites in 16 groups, about 4.15 million statements and 620,000 units a run; three runs of the base
`4ca41490`, two of the slice and one of the slice with the base's cases, each without the slice's new suites so that
both trees run the same suites in the same groups).

- **By statement text.** The base's runs sent 3,836 distinct statement texts. Every run of the slice sent 3,836:
  none that no run of the base sent, and every one that every run of the base sent.
- **By number of executions.** 3,710 of them are executed the same number of times in all three runs of the base.
  The slice's product code under the base's cases executes 3,705 of those the same number of times; the five others
  are polls and probes of racing cases, off by one to three. Under the slice's own cases 53 and 56 differ: the
  statements of two more failed writes in each of the two PostgreSQL suites of `AnnotationContinuationContract`,
  whose case "SWITCH S7" goes through one class more (`UnitTooLarge`). That is the one difference that is the
  slice's: a case's, not a statement's of the product.
- **By unit shape** (about 6,500 in all groups). Two runs of the base differ in 14 to 71 shapes and in the counts of
  85 to 97 (rows visited in the order of random ids inside one transaction; statements of the archive's search whose
  combination follows the time of day; racing cases and the fixtures' polls). The slice differs from the base by as
  much and by the same kinds, and every unit shape of a slice's run that no run of the base has is made of statements
  the base sent.

The order of statements across sessions was not compared. Nothing was built for C6 and C7 on PostgreSQL, and the
trace shows it: no statement text is new and none is gone.

After the review's follow-up one more run (the follow-up's product code on the base, the base's cases) gave the
same: 3,836 statement texts, none new and none gone; six of the 3,710 constant ones executed another number of
times. One of them, a candidates statement of the claim order, had one count in all three runs of the base and
another in all four of the slice, which looked like the slice's doing. So the suites that claim were run alone, base
against slice (`trace/suites/summary.txt`). Seven of them are identical in every unit shape and every count:
`AnnotationContinuationTest` (198,802 statements, two runs of each tree), `TransientRecordPostgresTest`,
`PublicationPostgresTest`, `ProviderCoolDownPostgresTest`, `ClaimRulePostgresTest`, `ClaimOrderAuthorityTest` and
`ClaimOrderDifferentialTest`. The count came from two suites that vary by themselves. `ClaimOrderLargeTest` restarts
a real worker of three lanes on one job: whether a class lane or lane 0 takes it first is a race, and four runs of
each tree gave 4, 3, 3, 4 deferrals on the base and 3, 4, 3, 3 on the slice. `ClaimOrderReplayTest` runs no worker,
no route and no start (the two trees differ in nothing it executes); how many jobs its class lanes defer follows the
random ids of 892 sources: seven runs of each tree gave 14 to 24 deferrals on the base and 18 to 26 on the slice.

### 10.5 Found, and what is open

- **`unit-too-long` over REST is `500`.** It is the class of PostgreSQL's statement timeout, which Chronicle answers
  `500 unavailable` "request failed" on its REST routes and `503` on the account plane. Haystack answers its time
  bound `503`. Options for the owner: (a) as it is; (b) `DeadlineExceeded` joins the classes answered `503` with
  `Retry-After`, which changes what a PostgreSQL statement timeout is answered today.
- **The account plane and `Auth` are not touched.** `handleAccount` answers a unit refused for another writer `503
  unavailable` (without `Retry-After` on the five declared routes and the profile switch) and a unit too large `503`
  as well, which a client takes for transient; neither is made again inside the request. The units of `Auth` (a
  sign-in, a session's refresh and logout, tokens) are made again nowhere. Both belong to the slices that move the
  credential code behind ports (F5, S2-PC2).
- **A token's mutation by the job route is made once**, and a refusal of it is answered `503` (section 10.2 says
  why). On that path, which is the base's, a mutation that the store refuses has still been charged to the owner's
  budget without running, and the client's repeat is charged again: `Auth.receipted` takes the charge inside the unit
  and gives none back. On PostgreSQL the same holds of a unit that fails after its charge for any reason. Not
  changed (the charge is `Auth`'s); the slice that puts owner mutations behind a port can take the charge once for a
  request, or give it back when nothing of the unit exists, and can then make the unit again inside the request.
- **No case holds the socket's repeat of a browser's mutation and the socket's `too-large`.** Their units are
  `Auth`'s, over `Database`: there is no store under them that a case could make fail. The repeat there is the same
  combinator, for an identity that is never charged, read in the code; a case becomes possible with `OwnerMutations`
  (F5).
- **The message of the `503` for a refusal is "database unavailable"**, the existing reply's. A message of its own
  would be a body the contract does not have: the owner's to decide. `chronicle/CONTRACT.md` is not changed: no store
  that raises the classes can be selected yet; the slice that selects one (A7) adds the two replies to "Database
  unavailable".
- **A publication made again replays its windows from the checkpoints** before it reaches the part that was refused
  (the port's operation is the whole publication). The adapter may make the refused unit again inside the
  publication instead, which the port allows.
- **Units that grow**, to be measured against the engine's bounds by the adapter slices (the design's section 9): a
  start's first phase and `reseedClaimOrder` (the unfinished jobs and the users), a claim that ends many jobs on its
  way, a publication's switch with a rebuild's retirements. The ports now say that a store with a bound refuses them
  beyond it.
- **PostgreSQL's serialisation failure and deadlock** (40001, 40P01) are `Fault`, as before: a unit that failed so is
  charged and not made again. Under read committed with the locks the adapters take neither is expected; not changed.
- **C2 as the design words it** ("what an attempt that lost its job still writes is never part of a generation")
  is false of PostgreSQL; the port states it for a store that records a part only under a current claim.
- **C9's contract case** (`PublicationTest`, the resume hint of the last phase) is not changed: both stores of today
  have the phase. The adapter slice A3 gives the adapter object the property and defines the case for the stores that
  have it.
- **The in-memory archive** raises no class by itself and runs every unit under one monitor: no case on it shows a
  claim that waits for the unit in front of it, or one that another process's commit refused. A ClickHouse leg can.

### 10.6 Follow-up of the review (2026-12-02)

The slice came back from its review with one required change and two advisories. What each changed, on the same
branch:

- **B1, the job route's repeat charged the owner's budget.** The slice made `Auth.operateJob` again inside the request
  when the store refused it for another writer. The unit charges the owner's job budget in memory when it begins a
  fresh execution, and a refused unit leaves no receipt: every repeat was charged, one refusal cost two of the budget,
  and a mutation refused often enough was answered `429 rate-limited` (with a `Retry-After` of up to the budget's
  window) though nothing had run, never the `503` the table of 10.2 named. No case could show it: there is no store
  under `Auth` to make fail. The route now calls `Auth.operateJob` once, as on the base, and `Application` makes a
  browser's mutation again and no token's. Section 10.2 (the table and the paragraph under it), 10.5 and the
  Scaladoc of `Http.written` say so. What the base's path still does with the charge of a refused unit is in 10.5.
- **A1, the renewal's sentence.** "A store keeps what lasts long out of its way … PostgreSQL keeps capacity for
  renewals that no other work takes" was false of PostgreSQL with a pool of one connection, where the renewal
  permit does not exist and a publication's statement can outlast the worker's margin
  (`Database.controlConnections`). `SessionArchive.renew` now says "where a store can", names the pool of more than
  one connection, and says what one connection gives; the inventory's 7.3 and the row of 10.3 alike.
- **A2, an unknown outcome was only ever raised in the unit's place.** `ArmedFailures.lose` had no caller, and the
  route case asserted under `outcome-unknown` that nothing of the request exists, which held because the failing
  store had refused. New cases raise it after the unit took effect: over the seven routes (500, the unit made once,
  all of the request exists, the same request sent again is answered from what it left and takes effect no second
  time); for a unit of a claimed job (the write of accepted work: not made again in place, the attempt charged as
  before, the next attempt finds the work and calls no model); for a hold's record (tried again after the back-off,
  answered with the record, held once); for a maintenance step (the pass ends alike, the next pass finds the step's
  work done). They state what the base did already, so none fails on it; mutation m13 (an unknown outcome made again
  in place) fails them on every leg.

### 10.7 The worker's sites without a case, and the class in its four lines (slice S2-PC1-2, 2026-12-02)

Branch `agent/chronicle-worker-repeat-sites`, from `827f49b91`. The two advisories that the second review of S2-PC1
left: cases, and one field of four log lines. No behaviour of the worker, no sentence of a port and no statement of
PostgreSQL changed. Evidence in `.local/storage-ports/evidence/chronicle-worker-repeat-sites/` (index
`verification.txt`).

**A1. Where the worker makes a refused unit again.** `Worker` (`Models.scala`) makes a unit again in three places:
`again` (a unit of a claimed job, the line `job unit repeated … unit=<name>`), `fencedRecord` (a hold's record, the
same line) and `claimed` (the claim, `job claim repeated`). Twenty-three calls go through them (the evidence's
`sites.md` lists each with its port call and its case). Fifteen had a case that armed a refusal there. The review
named seven without one; the code confirms the seven and has an eighth, the last row:

| Call | `unit=` | Port call | Calls of the models (annotation, embedding), with and without the refusal |
|---|---|---|---|
| `deferLarge` | `defer` | `defer`: a class lane gives a large job back | 0, 0 |
| `Windows.keep` | `continueAnnotation` | `continueAnnotation`: a kept answer's write | 2, 1: the kept answer is not asked again |
| `Windows.rejected` | `rejectAnnotation` | `rejectAnnotation(…,prefix)`: a rejection in a window's chain, after a kept prefix | 3, 1 |
| `Windows.renewed` | `renew` | `renew` between two asks (three callers: after a rejection, after a kept answer, after a rejection in a chain) | 2, 1 each |
| `Windows.annotate` | `discardPartial` | `discardPartial`: a stored partial answer that no longer resumes | 1, 1 in the attempt that discards |
| `Windows.embed` | `discardCheckpoints` | `discardCheckpoints`: parts accepted under another batch size | 0, 2: the annotation is not asked again |
| `holdProvider` (through `fencedRecord`) | `holdProvider` | `holdProvider`: a provider hold's record | 1, 0 at the hold; 2, 1 when the job completed after it |
| `laneIteration` (through `claimed`) | (the claim's line) | `claimInLane`: a lane's claim of the waiting order | 1, 1 |

Every case before claimed through `Worker.once`, today's order: the lanes' claim called the same wrapper from another
place, and no case reached that call.

Each new case of `StoreFailureContract` runs its arrangement twice in one store, on two jobs: as it is, and with the
site's unit refused once for another writer. It asserts of both runs the same expected values: the job as the store
keeps it, its window's ledger, its partial answers, its accepted parts, its counts of claims and reservations, the
calls of each model, and every line of the attempt but a repeat's; and of the refused run, that it asked the store
for the unit exactly once more and logged the one line of its repeat with the unit's name. The failing store
(`ArmedFailures`) needed no extension. The renewal between two asks shares its port operation with the heartbeat
beside the attempt, whose first renewal comes 30 s after the attempt began: the case asserts that the store took
exactly one renewal, so a heartbeat that had come first would fail it and not pass for it.

**Mutations** (`mutations/round-1/summary.txt`): the wrapper removed at one site, nine times (each of the eight, and
the provider hold's record both without its repeat at once and outside `fencedRecord` altogether), each applied alone
to the slice's product and reverted. Each failed exactly the new case of its site, on the in-memory archive and on
PostgreSQL (the lanes' claim: its one case in both forms of the failure), and no other of the contract's 33 cases;
all compiled. Without its wrapper a unit of the attempt leaves the job held (`database-transient`, the attempt given
back) where the run without a refusal completes or defers it: after a kept answer's refused write the attempt ends
with one call of the model made and none of its answer kept. The lanes' claim without it fails as a claim fails and
takes no job. A provider hold's record outside `fencedRecord` is not recorded, and the job keeps its lease; without
only its repeat at once it is still written, after the failure back-off, and the missing line of the repeat alone
shows it.

**A2. The class in the four lines.** `job failed`, `job held`, `job failure not recorded` and `job claim failed`
named a storage failure by `exceptionClass` (or `class`) and `sqlState`: what the backend reported and the backend's
own code. A failure of the stores' common type has neither: its line read `exceptionClass=ponygirls.storage.
StorageFailure sqlState=unavailable` for every class, and the class of what its backend reported where it carries
that. Each of the four lines now ends with one more field when the failure is a second store's (which failures:
below):

    job failed jobId=… code=worker-fault exceptionClass=ponygirls.storage.StorageFailure sqlState=unavailable origin=… reason=unknown httpStatus=unavailable storageCode=unit-too-large
    job held jobId=… code=database-transient sqlState=none class=StorageFailure stage=Annotation consecutive=1 nextAttemptAt=… storageCode=unit-too-long
    job failed jobId=… code=database-transient sqlState=none class=StorageFailure stage=Annotation consecutive=10 nextAttemptAt=none storageCode=conflict-with-writer
    job failure not recorded jobId=… failureCode=worker-fault code=worker-fault exceptionClass=ponygirls.storage.StorageFailure sqlState=unavailable origin=… storageCode=conflict-with-writer
    job claim failed code=worker-fault exceptionClass=ponygirls.storage.StorageFailure sqlState=unavailable origin=… storageCode=conflict-with-writer

- **The name.** A start's line and a repeat's line name the class's code `code` (`chronicle failure stage=migrate
  code=unit-too-large …`, `job unit repeated … code=conflict-with-writer`), and so does the shared indexing worker.
  The routes' lines (`Http.handle`) have no field: they say the class in words. In the four lines `code` is taken: it
  is the code of the job's failure (`worker-fault`, `database-transient`), which is what `fail` records, and `job
  failure not recorded` already has two codes, told apart by a prefix (`failureCode`, `code`). The field follows that
  line: a prefixed code, `storageCode`, after `StorageFailure.code`, the function that answers it.
- **Which failures.** A failure of the common type, bare or with what its backend reported; and a failure that an
  adapter classified with `ConflictWithWriter` or `UnitTooLarge` (`StorageFailureClass.beyondPostgres`), as a start's
  line names both forms (`Main`). One question, `Worker.storageCode`.
- **PostgreSQL's lines are the ones they were**, character for character, by construction: for a failure without a
  code the statement that logged the line before logs it, with the same template and arguments (the `None` branch of
  each of the five statements; the native server's logger prints a field as `name=argument=value`, so a line built
  with an empty last argument would not have been the same line there). `PostgresFailures.failure` gives no failure
  that has a code: `PostgresFailuresTest` holds it for all 170 failures of the runtime. The lines themselves are held
  whole, for every class PostgreSQL raises as its adapter classifies it, by a case of `StoreFailureContract` that
  passed on the product before the change; and with failures that PostgreSQL itself raised by the cases that were
  there (`TransientPublicationTest`, `TransientRecordContract`, `ContextWorkerRecoveryContract`,
  `ProviderHoldContract`, `AnnotationContinuationTest`), none of which changed. The provider's `job held` and `job
  failed` are not touched: a provider's failure is no storage failure.
- **Cases** (`StoreFailureContract`, four, on each store): each line for each class a second store raises that
  reaches it. `job claim failed`: a refusal beyond the repeats, a unit too large, too long, an unknown outcome. `job
  failed`: a unit too large (the three forms) and an unknown outcome. `job held` and the `job failed` of the last hold
  in a row: a refusal beyond the repeats (both forms) and a unit that ran too long. `job failure not recorded`: a
  charged failure's record for every class, and a hold's record refused as too large. They failed on the product
  before the change (`failing-first/`).
- **One existing assertion changed**, because the field requires it. "a unit that the store goes on refusing … is
  made again a bounded number of times …" compared the whole `job held` line of a refusal raised as the common
  type: `… consecutive=1 nextAttemptAt=<end>` is now `… consecutive=1 nextAttemptAt=<end>
  storageCode=conflict-with-writer`.

**Found and not changed.**

- **For the slice that gives the ClickHouse storage its jobs (A2) or selects it (A7): one spelling of a class's
  code.** On the ClickHouse storage as built, `Failures.ofStore` classifies `unit-too-long` and `outcome-unknown`
  itself, with the engine's code as the state, and passes the two other classes on as the common type. So on that
  store the worker's four lines will read `sqlState=unit-too-long` or `sqlState=outcome-unknown` without
  `storageCode`, while `conflict-with-writer` and `unit-too-large` read `storageCode=…`. Both name the code. That
  slice chooses one spelling: the adapter passes all four on as the common type, or the lines give the field to
  every failure of a common class that no PostgreSQL adapter raised (which needs a way to tell whose
  `DeadlineExceeded` it is).
- **`window failed`, the retirement line and `chronicle/docs/operations.md` do not carry the field.** `window failed
  … code=… exceptionClass=… origin=…` (an annotation or embedding stage's failure, logged before the job's line,
  which now names the code) and `search row retirement left to maintenance … exceptionClass=… sqlState=…` (a
  retirement still refused after its repeats) name a storage failure as the four lines did: the slice was four
  lines. `chronicle/docs/operations.md` describes `job held` and `job failed` without the field; it is outside this
  slice's files, and no store that raises the classes can be selected yet: for the slice that selects one (A7).
  `scripts/restart-acceptance.py` parses the two lines to their end; they are PostgreSQL's there, and unchanged.
- **The reservation after a kept prefix** (`reserveAnnotation(…,prefix=true)`) goes through the one wrapper of the
  two other reservations and is made, unrefused, by the new cases that keep a prefix; no case refuses that one call
  (the failing store arms the next call of an operation, which is the window's first reservation).

**On the integration branch with slice A1 (S2-PC1-3, 2026-12-02).** A1 gave `StoreFailureContract` a third leg, on
Chronicle's ClickHouse storage, which has the content alone, and made each case name the parts of the store it
needs (`on(StorePart…)`): a case is a case of the stores that have them. The cases of this section name theirs by
what each does:

| Cases | Parts | Why |
|---|---|---|
| The nine of the sites: the lanes' claim (both forms), the deferral, a kept answer's write, the rejection after a kept prefix, the renewal between two asks, the two discards, a provider hold's record | `Content`, `Jobs`, `Publications` | each ingests a source, claims its job and runs an attempt, whose first unit asks for the publication's parent; all but the deferral complete a publication, and each reads the job, its ledger or the queue's row |
| The four of the lines that run an attempt: PostgreSQL's classes; `job failed`; `job held` and the last hold; `job failure not recorded` | `Content`, `Jobs`, `Publications`, `Accounts` | the same, and the owner's purge of each job's source between two arrangements |
| `job claim failed` | none | the claim that the failing store fails is not asked of the store under it: the case needs a store that starts |

Cases of the contract by leg, before the slice and now: in memory 19 and 33, PostgreSQL 19 and 33, ClickHouse 2 and
3 (a start that is not made again, the production bound, and now the claim's line). No arrangement, no assertion
and no source of the product changed with the merge. **Found and not changed:** the contract's case of a maintenance
pass purges a source and reads what the purge left (`purge`, `leftBehind`: slice A5 on that storage) and names
`Content`, `Jobs` and `Publications` only; it becomes a case of the ClickHouse leg with A3 and needs `Accounts`
then.

### 10.8 What a claim ends on its way: the guarantee, not the unit (slice A2-2, 2026-12-03)

The review of slice A2 (Chronicle's jobs on ClickHouse) found one sentence of `JobClaims` that the ClickHouse storage
does not keep to the letter, and no effect by which an observer could tell. Of the Running jobs of older revisions
that a claim ends superseded the port said: "That is a unit of its own, which stays whatever becomes of the claim."
On ClickHouse a claim is a read and then units that each decide at their own head. What the read finds is ended by
a unit of its own, as the sentence said. A job that becomes endable after that read (its lease ends meanwhile) is
found only by the unit of the take, which ends it in its own block, with the take, and not at all when that unit
fails. PostgreSQL ends in a transaction of its own what that transaction finds, and leaves a job that becomes
endable after it to a later claim. Nothing the port promises differs between the two: such a job writes on neither
store, its head job is offered by neither store in that unit, and the port already said that a later claim ends
what this one could not. Decided: the port states the guarantee and not the unit.

| Where | Before | Now | Read in the stores |
|---|---|---|---|
| `JobClaims`, "What it ends on its way" | "That is a unit of its own, which stays whatever becomes of the claim." | "A job that is such when the claim begins is ended before the claim's take and stays ended whatever becomes of the take. One that becomes such only while the claim is under way (its lease ends, or its source's head moves on, after the claim began) is ended by this claim or left to a later one: a store may end it in the unit of the claim's take, where a claim that fails has not ended it." | PG: `supersedeEndedLeases`, a transaction of its own before the take's; what becomes endable after it waits for a later claim. Memory: under its one monitor the supersession, then the take. ClickHouse: `Claims.supersede` in a unit of its own where the claim's read found a job to end, and once more in the take's unit (`Claims.take`), where it ends what became endable since. `ClaimRuleContract`, "a claim's supersession is a unit of its own: it stays when the store refuses the claim's take, which ends no job lease-exhausted and takes none", holds the first sentence on the three legs; the second allows and asserts nothing |

The other sentences of the paragraph are as they were, word for word: the `lease-exhausted` jobs end in the unit of
the take, and a claim that finds nothing to end and no candidate writes nothing. No statement of PostgreSQL and no
code of any store changed with the sentence.

## 11. The bound of a source id (slice R3, 2026-12-02, owner decision Q307)

Branch `agent/retrieval-source-id-bound`, from the integration branch at `827f49b9`. The shared retrieval port
checked of a source id only that it is not empty, and each store failed in its own way on a long one (measured by
slice R1): the in-memory index had no bound; PostgreSQL keeps the id in the keys of its indexes and refuses one whose
key does not fit an entry (SQLSTATE 54000, a failure of the store); ClickHouse's engine refuses a key from about
98 000 bytes of id on with a bare argument error. The owner decided (Q307, the first option) a bound of 8 192 bytes
of UTF-8 at the port: it refuses nothing a service builds, and a longer id has one answer on every store.
PostgreSQL's own refusal of ids within the bound stays what it was, a failure of the store, and is stated.

### 11.1 The sentence and the check

`RetrievalChecks.MaxSourceIdBytes` (8192) with one measure, `RetrievalChecks.idWithinBound`, and one check,
`RetrievalChecks.sourceId`: the bytes of the UTF-8 form, not the characters (2 731 three-byte characters are 8 193
bytes and refused). `IdPrefixes.of` measures each prefix of a query the same way: a longer text begins no id. The
sentence is a paragraph of `RetrievalUnit`'s Scaladoc ("The bound of a source id"), with a clause at `put`,
`remove`, `purge`, `backfillPublishedOwners`, `visible`, `outstanding`, `search` and `IdPrefixes`, and in the three
READMEs. Each store makes the check where it already asked whether the id can be encoded, which is before its first
read or statement by that id: the in-memory index and ClickHouse by one function beside `encodable`, PostgreSQL in
`Jdbc.sourceKey`, where a caller's id becomes its key.

### 11.2 The calls that take a source id

An empty id is what it was, on every store (read in the code, not changed): `invalid` at `put` and `putAll`, named
by `outstanding`, and an id the index does not hold everywhere else (nothing, false, `stale-claim`, None).

| Call | A long id before: in memory | PostgreSQL | ClickHouse | An id beyond 8 192 bytes now, on every store |
|---|---|---|---|---|
| `put`, `putAll` | an id as any other | kept where the entries of its key fit the indexes, else SQLSTATE 54000 | an id as any other up to about 98 000 bytes, then the engine's `IllegalArgumentException` at the first read of the key | `invalid`, nothing sent for it; in `putAll` the first refusal in the order of the sources, as every refusal of `put` |
| `outstanding` | as any id | its statements: the source's row and, under account control, its publication | its key in the range that reads the sources' rows; the engine's exception | named in `projection`, never in `attribution`; nothing raised (the refusal is `put`'s to raise: the port's sentence stands, 11.3); nothing sent for it |
| `backfillPublishedOwners`, account-controlled | as any id | a statement | a read; the engine's exception | `invalid`, nothing sent |
| `backfillPublishedOwners`, without account control | nothing | nothing | nothing | nothing, whatever the id |
| `remove`, `purge` | as any id | a statement that finds nothing unless the id is held | a read; the engine's exception | `invalid`, nothing sent |
| `purgeAll` | as `purge` of each | as `purge` of each | ranges of keys; the engine's exception at the first | `invalid`: in memory and on PostgreSQL at that id, after the purges of the ids before it, in a unit that is to be abandoned as after every refusal; on ClickHouse before any read |
| both `visible` | as any id | a statement; false unless the id is held | a read; the engine's exception | `invalid`, nothing sent |
| `requireCurrent`, `renew`, `accepted`, `accept`, `publish` (the claim's source) | as any id | a statement, two for `publish`; `stale-claim` unless the id is held | reads; the engine's exception | `invalid`, nothing sent |
| `fail` (the claim's source) | as any id | a statement; None | reads; the engine's exception | `invalid`, nothing sent |
| `search` (the query's id prefixes) | ignored | ignored | beginnings of keys; the namespace's statement where they travel in more than 131 072 bytes | no `IdPrefixes` holds a prefix beyond the bound (`invalid` at `IdPrefixes.of`); for the others as before |

`claim` takes no id. No service calls one of these with an id it did not build or read back from the index, so no
caller relied on "nothing" for a longer id (11.5).

### 11.3 Where the principle met a sentence of the port

"Too long is `invalid`" is said of a call that looks at the id. Three calls do not, in a mode, and the owner's rule
for them (asked for the first two, applied to the third): the bound is treated as the call treats today an id that
cannot be encoded, unless that leaves the stores answering differently or sends the id.

- **`outstanding`.** The port said and says: a source that `put` would refuse is among `projection`, and the refusal
  is `put`'s to raise. So a source whose id is beyond the bound is named there and never in `attribution`, and
  nothing is raised. What changed is that nothing is sent for it: PostgreSQL skipped the statement of `attribution`
  for an id that cannot be encoded and now skips it for one beyond the bound too, and the three statements of the
  source's row are not reached; ClickHouse read the range of the sources' rows with the key of every text it was
  given and now asks for the keys of ids only.
- **`backfillPublishedOwners` in an index without account control.** "Account-controlled indexes only (nothing
  otherwise)" stands, with "whatever the id": none of the stores looked at the id there, for one that cannot be
  encoded either, and none does now.
- **`visible` for a semantic or hybrid query in an account-controlled index without a profile.** No source can be
  found by vectors there, every store answered false without looking at the id, an id that cannot be encoded
  included, and does so for one beyond the bound. In every other mode and index the id is looked at, and `invalid`.

One defect was found in the same lines and is corrected with them, on ClickHouse only: `outstanding` computed a key
for a text that cannot be encoded by replacing what cannot be encoded, read the row of the source that key names, and
named the text in `attribution` when that other source had a publication without owners (the in-memory index and
PostgreSQL never did). A text that is no id has no key now; the contract case of `outstanding` holds it on three
stores.

### 11.4 PostgreSQL

Read before the change: every place where `PostgresRetrieval` turns a caller's source id into its key (`put`, the
check behind `outstanding`, `backfillPublishedOwners`, `remove`, `purge`, the claim's currency, `publish`, the
visibility check) and the one statement that `outstanding` guarded for an id that cannot be encoded. The check is
made there and nowhere else, so for an id within the bound no statement and no parameter differs (11.5), and the
refusal of a longer one is the slice's one change of behaviour on PostgreSQL, the one the owner decided.

What PostgreSQL holds of an id within the bound depends on how the id's key compresses, because an entry of an index
has 2 704 bytes after compression: a key without a repetition up to about 2 000 bytes of id, a key that repeats up to
the bound. `shared/retrieval-postgres/README.md` ("The bound of a source id") has the table, measured on the pinned
PostgreSQL 18.7 with `pageinspect`, and `PostgresRetrievalContractTest` holds the edge (2 100 bytes of letters and
digits drawn at random: SQLSTATE 54000, no class, nothing of the unit kept).

### 11.5 Evidence

The evidence is under `.local/storage-ports/evidence/retrieval-source-id-bound/` (untracked; `verification.txt` is
its index).

**Cases.** No existing case was changed.

- `RetrievalCoreTest`, one case: the constant; ids of exactly 8 192 bytes in characters of one, two, three and four
  bytes pass; ids of one byte more are `invalid`, 2 731 three-byte characters among them; a prefix alike.
- `RetrievalContractTest`, three cases, on three stores (the `Memory…`, `Postgres…` and `ClickHouse…` classes). Ids of
  exactly 8 192 bytes, one character of one to four bytes repeated, through every call: projected alone and among
  others, claimed in the order of ids, checked, renewed, returned, embedded, published, found in every mode, visible
  as a source and as a hit, found under itself as a query's id prefix, attributed under account control, removed and
  purged. Ids of 8 193 bytes, and one of 200 000, `invalid` at every call of 11.2 in a unit that writes and in one
  that only reads, with nothing changed: what every mode finds, the vector of a held claim, what is left to project,
  and the claim publishes afterwards. And the three calls of 11.3, for ids beyond the bound and for a text that
  cannot be encoded.
- `PostgresRetrievalContractTest`, two cases of PostgreSQL alone: the edge of 11.4; and a connection that counts
  statements, on which each refused call prepares none and `outstanding` none for such a source.
- `ClickHouseSourceIdBoundSuite`, one case: on the engine's recorded wire each refused call is the opening read of
  its unit and nothing else, for an id of 8 193 bytes and for one of 200 000; `putAll` and `outstanding` read the
  rows of the other sources they are given.

**PostgreSQL's statements are the same for an id within the bound** (the method of the slices before: an owned
cluster with `log_statement=all`, random ids replaced; `postgres-trace/comparison.txt`). A probe makes every call
that takes a source id, with and without account control, for ids of 7, 513, 4 609 and 8 192 bytes: 747 statements
with their parameters, 1 257 lines, of which none differs between the base and the slice once 24 readings of the
wall clock are replaced. The suites of `shared/retrieval-postgres`: the base twice, 62 620 and 62 627 statements,
the same 679 distinct, seven counts differing between the two runs; the slice's main sources under the base's test
sources, 62 621 statements, the same 679 distinct, three counts differing from the base's first run (`COMMIT`,
`ROLLBACK` and a renewal's `UPDATE`: one renewal by the wall clock that found its claim current where the base's run
found it published); the slice with its own test sources, 64 182 statements and 681 distinct. The two more are
the statement by which the new PostgreSQL case reads how a key is stored, and `outstanding`'s statement for a
projection without owners under account control, which the adapter had and no case had sent (that case's control
asked it for an id the index does not hold; it now asks as the other cases do).

**Mutations** (`mutations/`), each reverted. The check removed where each store makes it: seven places of the
in-memory index, nine of PostgreSQL (among them the two halves of `outstanding`, which only the case that counts
statements holds, as it does `publish`'s), ten of ClickHouse (among them the two reads of rows together, which the
wire's case holds, and the contract's by the id of 200 000 bytes); the bound in characters instead of bytes; the
bound one byte less and one byte more; the check of a prefix removed. Thirty of the thirty-one fail one to seven
cases, of the store they change or of all three. The one that fails none is the in-memory index's own line in
`publish`: that call goes on to the check of the claim's currency, which measures the id again, so no caller can
tell; removed together with it, the contract's case fails.

**The services** build no id and no prefix beyond the bound; none of them was changed.

| Service | The id it gives the index | Bytes at the most | Where |
|---|---|---|---|
| Manure | an artifact's id: 16 random bytes in hex | 32 | `SecretCodec.artifactId` (`Auth.scala`), the one place an `Artifact` is made (`Artifacts.scala`); `Artifacts.get` refuses any other text before a deletion reaches `remove`; `Search.scala` projects, removes and attributes by `a.id` |
| Blabber | `SearchSource.id(room, seq)`: 63 digits of the room and 6 of the sequence, ASCII | 69 | `ChatStore.scala` (a room id is at most 63 characters, `Syntax.RoomId`); `MessageProjection.of`, and the retention's `purge` |
| Haystack | an item's key, `QualifiedId.encodeKey`: two components of at most 256 UTF-16 units, percent-encoded, with `:` between | 4 609 (256 three-byte characters a component); 513 for letters and digits | `QualifiedId.scala`, `ItemKey.qualified`; `ProjectionPolicy.project`, `HaystackRetrieval.attribute`, both storages |
| Chronicle | none: it uses `CandidateSql`, `CandidatePolicy`, `EmbeddingSpace` and the model client of the shared modules, and no index of the port | | |

No service gives a query id prefixes yet (`RetrievalQuery.under` is set nowhere outside `shared/`), and each calls
`remove`, `purge`, `visible` and `backfillPublishedOwners` only with an id it built or read back from the index.

**Verification.** The inner-loop runners of the shared modules (the JVM lane with the in-memory and PostgreSQL legs
of the contract, and the ClickHouse lane of the retrieval adapter), of Haystack, Manure and Blabber, on the branch's
final commit with the integration branch merged: the figures are in the evidence index and in the slice's report.

### 11.6 Found, and not changed

- **Haystack's longest ids on PostgreSQL.** They are inside the port's bound, and PostgreSQL does not hold all of
  them, before the slice and after it alike (the table in `shared/retrieval-postgres/README.md`; `id-length/` in the
  evidence). For an item whose key has two components of 256 different CJK ideographs the source's row is kept with
  an entry of 2 552 to 2 608 of 2 704 bytes, and the publication's key was refused for one of ten such ids: that
  source is found by words and each attempt of its job ends in the database's error. For two components of 256
  different three-byte characters of the whole plane the primary key itself is refused, for each of ten ids: the
  item's commit fails on PostgreSQL. With 220 such characters a component everything is kept. R1's "Haystack's
  longest id is kept" was one sample. Whether Haystack bounds a key's encoded form, or names such an item otherwise,
  is its own slice; the port's bound neither causes nor cures it.
- **A source under a longer id that a store already holds** (none can come from a service) is still found by a
  query and its job still claimed, and every call that takes its id refuses it: it cannot be removed through the
  port.
- **An empty id** is `invalid` only where a source is projected, and an id the index does not hold everywhere else,
  on every store, as before.
- **An existing case of the contract fails by the host's load on the in-memory index**: "a unit of work that only
  reads sees of a unit that runs beside it everything or nothing" (slice S2-P) asserts that its two readers observed
  something while a writer made 40 units. In memory those 40 units can end before either reader has made its first
  read, and then the case fails at `assert(observed.nonEmpty)`. It did so once in the runs of this slice, beside a
  mutation that does not concern it, at a load of 117; its body run 4 000 times in a loop found the readers empty
  291 times at a load of 187 (`found-existing-case/` in the evidence). The case is not changed.
- **The id prefixes of a query are not measured again by an index**, as its principals are: `IdPrefixes` has no way
  around `of`, and R1 left it so.
- **The contract's ids at the bound are kept by PostgreSQL because they repeat.** An id of 8 192 bytes of words, or
  of percent-encoded text, is refused by its indexes (4 784 and 4 128 bytes for an entry of 2 704): on PostgreSQL the
  bound is reached only by keys that compress to a third or less.

### 11.7 Follow-up of the review, and the merge with the integration branch (2026-12-03)

The review found nothing to revise. Its three advisories are decided, and none changes the code.

- **The calls of many measure an id when its turn comes.** `purgeAll` of a held id and then one beyond the bound
  purges the held source in the unit and then refuses, in memory and on PostgreSQL, where ClickHouse measures every id
  first; `putAll` alike. Accepted as the port's sentence "the first refusal in the order" of the ids or the sources:
  the refusal is the same on every store and nothing of an abandoned unit exists. `putAll`'s and `purgeAll`'s
  Scaladoc say so now, in a sentence each.
- **ClickHouse's `outstanding` and `putAll` compute no key for a text that cannot be encoded** (11.3). Accepted as a
  correction of that store toward the other two; the contract's case of `outstanding` holds it on three stores.
- **`visible` answers false, not `invalid`, for an id beyond the bound when the query is semantic or hybrid in an
  account-controlled index without a profile** (11.3). Accepted by the integrator as the rule of that paragraph: no
  store looks at the id there, an id that cannot be encoded included, and the three stores answer alike. Were
  `invalid` wanted there, the three stores' `visible` and the expectation of the contract's third case would change
  together.

The merge of the integration branch at `4431f90c` met the slice in two files. In
`shared/retrieval-postgres/src/test/.../RetrievalContractTest.scala` H9 gave `PostgresRetrievalContractTest` a
declared bound for a case (`CaseBound`, 120 s, decision Q319) where the slice added its two PostgreSQL cases: both are
kept, the bound of the class as H9 wrote it and the cases unchanged. In this file S2-PC1-2 appended 10.7 where the
slice appended section 11: both are kept, in that order.

## 12. Manure's account port over the account library (slice G3+, 2026-12-03)

`AuthTxn` stays Manure's port and has one implementation, `StoreAuthTxn`, over the account library's store of the
unit (`ponygirls.auth.AccountStore`), whatever keeps the rows: PostgreSQL gives it `SharedAccountStorage.store` on
the transaction's connection, the tests `MemoryAccountRows.store`, a ClickHouse adapter `ClickHouseAccounts.writing`.
The hand-written double (`MemoryAuthTxn`, `MemoryAccountState`, `MemoryAccountRow`) is deleted. Owner decision Q304
is built with it. The library's side is in `shared/service-auth/README.md`, "The store of a unit under a service's
own account port"; evidence in `.local/storage-ports/evidence/manure-account-facade/`.

### 12.1 The members, and where the two implementations differed

"PostgreSQL" is `PostgresAuthTxn` as it was, "double" the deleted `MemoryAuthTxn`. Every difference is decided by
"the in-memory implementation refuses what the tables refuse, and nothing else": the in-memory leg now runs the
library's logic over rows that refuse what the tables refuse. None of them changes what Manure answers on
PostgreSQL, and no case of `AccountsContract` or `AccountHttpContract` held a rule of the double: both pass on both
legs as they were.

| Member | PostgreSQL | Double | Differed in |
|---|---|---|---|
| `initialize` | `AccountSql.initialize`, `ImperativeAccountSql.initialize` | nothing | nothing to compare: a schema; now the store's own start-up, given to `StoreAuthTxn` |
| `reconcile` | `AccountSql.reconcile` over the keyed users | its own scope, sessions and tokens | the double did not refuse a directory the library refuses (`config`: two users under one id or login, an id of more than 128 characters or with U+0000, a hash that is none), had no owner keys, and never removed revoked tokens beyond the newest 100 |
| `directory`, `installDeclared` | `ImperativeAccountSql.directory`, `installDeclared` | the imperative core over `MemoryImperativeUsers` | none (the same core); `installDeclared` now takes the users it reconciles |
| `imperative` | `SharedAccountSessions` under the keys, the creators' statement, `ImperativeAccountSql.accounts` | sessions of its own (`MemorySessions`) | `sessionOwner` answered the owner of a session outside the directory; `establish` judged the replaced session against the directory without the user being established; `lockOwners` did not refuse an owner named as declared and imperative at once; no pruning |
| `indexingPreferences` | `IndexingPreferenceSql.store` | a map by user id | the double did not refuse an id that UTF-8 cannot encode (`invalid`) |
| `loginReplacing` | `AccountSql.loginReplacing`, the credentials given their public ids back | its own selection and `establish` | the double had no refusal of the form (`invalid`: an empty login or password, more than 128 or 1024 characters), asked for no derivation when the login selects nobody (PostgreSQL: one, against the dummy hash, so one unit more), had none of the rules for a sign-in whose material changed between its units, and did not take the replaced session's owner |
| `browser`, `bearer`, `live` | `AccountSql.browser`, `bearer`, `live` by owner, id and digest | filters of its rows | the directory's refusals (`config`), as under `reconcile` |
| `logout` | `AccountSql.logout` | the row removed | none in what is answered |
| `tokens` | `AccountSql.tokens`: not revoked first, then by creation time, then id | in the order of issue | the order of the list |
| `issue` | `AccountSql.issue` | its own checks | the class and the order of refusals: a name that is refused was `bad-envelope` after the session was judged (the library: `invalid` before it, a control character included); a credential that is no session `unauthorized` (the library: `forbidden`) |
| `revoke` | `AccountSql.revoke` | the row marked | a credential that is no session `unauthorized` (the library: `forbidden`); no pruning |

**Manure's own in an account unit.** The owner keys are a function, not rows (`OwnerKeys`: a digest of the user id,
which refuses an id UTF-8 cannot encode, two users under one key and a stored owner that no user of the directory
has); they are applied by `StoreAuthTxn` on every store, so the in-memory rows are under the keys PostgreSQL has (the
double kept the ids as they were). The one row of Manure's own that `AuthTxn` reads is the artifact's creator, for
the identity history: `SELECT EXISTS(SELECT 1 FROM manure.artifacts WHERE created_by_user=?)` on PostgreSQL, as
before, and the artifacts of the unit in memory, as the double had it. It is a read and refuses nothing a caller can
reach (the imperative core asks it only for names of its own pattern). The store's start-up of the account rows is
the schema on PostgreSQL and nothing in memory.

### 12.2 Q304, and PostgreSQL's statements

`Accounts.signIn` gives the transaction that holds no derivation what names the hash (`Auth.named`: the password
files and the directory) and does not reconcile in it; every transaction that holds a derivation reconciles first, as
before. Statement traces of `AccountsPostgresSuite` and `AccountHttpPostgresSuite` (47 cases, each in a database of
its own, on an owned cluster with `log_statement=all`): two runs of the base are byte-identical; the commit that
makes `AuthTxn` one implementation, without Q304, is byte-identical to the base; with Q304, 12 cases are identical
and 35 differ in nothing but the units of a declared sign-in that hold no derivation, which lost their
reconciliation: 143 units, 189 statements. In 140 of them that is the one read (`SELECT * FROM
ponygirls_account_users`). In 3 (the first sign-in after the declared users or a password file changed, in three
cases of `AccountHttpContract`) it is the whole reconciliation that unit made and rolled back before: the
directory's and the owners' locks, the fingerprints written, the sessions and tokens read and a session ended, 16
or 17 statements each. A declared sign-in is 10 statements where it was 11.

Two cases were added to `AccountsContract`, on both stores, for what the slice builds; no existing case, arrangement
or assertion of the two contracts changed, and the one assertion that did is PostgreSQL's count of a sign-in's
statements in `AccountHttpPostgresSuite` (11 to 10). The added cases: a token's credential judged by owner, id and
digest against the directory presented with it (`AuthTxn.live`); and a declared sign-in's two transactions at the
port, the first reading the directory and reconciling nothing, the second reconciling first, for a right password,
a wrong one and a login that selects nobody (in memory too, where the double answered an unknown login in one).

Mutations, each on the clean tree and reverted: no reconciliation in the deciding unit of a sign-in (3 cases fail in
memory, 5 on PostgreSQL); `live` by owner, id and digest without the fingerprint (1 and 2 of Manure's, and 2 of the
library's row-level contract on each of its three stores); Q304 undone (1 in memory, the case at the port, and 2
on PostgreSQL, with the count); the owner keys swapped for two owners where the directory is keyed (17 and 20);
the creators' history answering no in memory (1, in memory). The in-memory form of Manure's own account rows has
no refusal that could be dropped: the mutation of that kind is the last one.

### 12.3 The guard

`AccountsContract` and `AccountHttpContract` now run under `DerivationsOutsideUnits` on both legs, with every unit
of both ports counted by the fixture. It sees every PBKDF2 computation (the declared sign-in's among them) and
every hash and check of the planes' test hasher, which both suites pass through `UnitsOpen.hasher` (12.5; as
delivered first the hasher was given as it is, and the guard saw nothing of it). The guard's two test sources of
the account module (`UnitsOpen.scala`, `Pbkdf2Probe.scala`) are inputs of Manure's checks for it
(`manureSharedTestFixtures` in `nix/pkg/chronicle/source.nix`, as Blabber's checks have them): without them the
first `scripts/verify manure` of the slice failed to compile Manure's test sources.

### 12.4 Found, and not changed

- A declared sign-in still reads the imperative users in the unit that holds no derivation (the directory's read,
  which also raises a declared id that an imperative account holds). Q304 removes the reconciliation alone.
- `AccountReads.reconciled` has no caller yet: `AuthReads.reconciled` is slice S2-PM's.
- The creators' part of the identity history compares the name with `created_by_user` exactly; a declared id is
  retained under its owner key, so (unlike a service whose owner keys are its ids) a declared `Alice` does not
  retain the imperative name `alice`. As before on PostgreSQL, and as the double had it.

### 12.5 Follow-up of the review (slice G3+-2, 2026-12-03)

- **The record ended in a merge-conflict marker** (`||||||| 3785928dd`, after 12.4): the resolution of the one
  conflict of this section's merge had kept the base's marker of a diff3 conflict. Deleted; the file was the
  integration branch's, then this section, and nothing else.
- **The guard sees the planes' test hasher.** `AccountHttpContract`'s fixture helper `gatedHttp` passes
  `FastPasswordHasher` through `UnitsOpen.hasher`, and `AccountsContract` binds the reported hasher once in the class
  under the name its cases use, so no case's text changed. A mutation in which the account plane hashes with its
  hasher inside the metadata transaction of each unit of an imperative operation failed no case before (in memory or
  on PostgreSQL) and fails 2 + 8 cases in memory and 2 + 11 on PostgreSQL now.
- **A declared id is given its owner key where the reconciliation judges it.** `StoreAuthTxn.installDeclared` mapped
  the users to their keys before the store took the directory's exclusion and made the check against the imperative
  accounts; the port before G3+ passed the reconciliation by name, so the mapping ran after both. A start whose
  declaration holds an id that UTF-8 cannot encode therefore sent PostgreSQL two statements fewer before it failed
  (the directory's lock and the read of the imperative users), and a declaration that also collided with an account
  failed by the encoding where it was `config`. Restored on every store: the library's
  `AccountStore.installDeclared(declared)(users)` asks for the users after the exclusion and the check (on a
  connection it is `ImperativeAccountSql.installDeclared` with its reconciliation by name, as before), and
  `StoreAuthTxn` gives it the mapping. The failing start sends the base's statements again, and one case of
  `AccountsContract` on both stores holds that a declaration with both faults is `config` in either order of its
  users: it passes on the base and failed on both stores before the change.
- **Slice L2-3** (the installation is given the switch of the imperative accounts, `imperativeAccountsOn`) met this
  slice in the library without a textual conflict: `ConnectionAccountStore.install`, which this slice had moved out
  of `SharedAccountStorage`, takes the switch. `StoreAuthTxn` calls `installDeclared` and `reconcile`, which L2-3
  did not change.

## 13. The worker's poll as a call of the store (slice R4, 2026-12-03)

Branch `agent/retrieval-claim-call`, from the integration branch at `1a6cdf526`. The embedding worker polled for a
due job by a unit of work that it opened, `store.unit(_.claim(leaseSeconds, now))`. On ClickHouse every unit that may
write runs one at a time in the process's queue of writers, so a poll waited in that queue and held it for as long as
its statement ran, whether or not a job was due: 36 ms each half second at 100 000 finished sources, and 213 to
243 ms (43 to 49 % of the queue) once a job that cannot be claimed precedes that history (slices R2 and R2-2). The
specification is the sentences of the Blabber design on it (`docs/drafts/20261202-0055-blabber-clickhouse-design.md`,
section 15, "R4, a poll that only reads"). No store's rows, keys or layout changed, and the engine is as it was.

### 13.1 The sentence

`RetrievalStore.claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]]` (`shared/model-http`). Its Scaladoc
begins with the design's sentences as they are: "Claims as `RetrievalUnit.claim` does, in a unit of work of its own.
A store may first look for a due job in a unit that only reads, and open a unit that writes only when it found one;
the claim is then decided again in that unit, at its own state. A job that becomes due between the two is claimed by
the next call." Made precise where those leave a caller to guess:

- **What it answers**: what `RetrievalUnit.claim` with these arguments answers in a unit of work that makes no other
  call. A claim is always decided in a unit that writes, so the job is the due job of the first source by id at that
  unit's state, at most one claim of a job is current, and the claim has a greater `fence` and `attempt` than every
  earlier claim of the job and the same `run`. None: no job was due, or the index has no profile, at the state the
  store looked at, in which every unit of work that had ended when the call began took effect.
- **Refusals**: those of `RetrievalUnit.claim`, whatever the index holds. A lease outside its bounds is `invalid`
  also when no job is due and the store opens no unit that writes.
- **Failures of the store**: those of `unit`, under the same codes. Of a call that failed before a unit that writes
  had begun nothing exists; from then on the call failed as that unit did, and a claim that did commit although the
  store could not tell runs out with its lease.

`RetrievalUnit.claim` is as it was. The method has no default: every implementation says what its `claim` is.

### 13.2 The three stores

- **The in-memory index** (`RetrievalStore.memory`): `unit(_.claim(leaseSeconds, now))`.
- **PostgreSQL** (`PostgresRetrieval.units`): `unit(_.claim(leaseSeconds, now))`, one transaction with the
  statements of `claim` and no look before it. A transaction that finds nothing due is one `SELECT` that finds no
  row to lock, and the claim's statements pass over rows that another transaction holds, so a look has nothing to
  save there. The statements and the transactions are what they were (13.6).
- **ClickHouse** (`ClickHouseRetrieval.units`): the look, then a unit. A unit of the engine that only reads asks what
  a claim asks first: the claim's refusals in the claim's order (the lease; with a profile, the instant and the
  namespace's layout), then the claim's statement over the queue, at its snapshot and with the server's clock of its
  opening read. It is one function for both (`RetrievalViews.queueHead`; `RetrievalViews.due` is the look,
  `RetrievalWrites.claim` asks through it and then writes), so the look finds a job by the predicate the claim takes
  one by. What the look found of the queue's oldest row and of the layout is kept for the index's object as a unit's
  is, so a poll moves the bound the next one reads from. Where the look found none, the call answers None and no
  unit that may write was opened. Where it found one, `unit(_.claim(leaseSeconds, now))` decides again at its own
  state: the first due job by id that it finds itself, or none. `units(engine, found)`, private to the adapter's
  package, is the same store with an effect between the two units, for the suites; a service's store has none.

### 13.3 The worker, and the test doubles of the store

`IndexingWorker.once` asks `store.claim(leaseSeconds, now)` where it asked `store.unit(_.claim(leaseSeconds, now))`.
Its events, its repeats and its codes are as they were: a failed claim reaches `events` as `ClaimFailed` under the
store's code and gives the worker no job.

| Double | Its `claim` | Why |
|---|---|---|
| `FailingStore` (the contract's) | failed as a unit that makes `IndexCall.Claim` is and counted among those units: refused, a unit of the inner store that claims and is then refused inside it (13.11); after a commit, the inner store's own call has ended and the caller is told the failure | it exists to fail units; the worker's cases that fail a claim arm it, and the claim they fail is the store's call now. Refused inside the inner store's unit, the case holds that the store keeps nothing of the claim |
| the worker cases' counting store (`IndexingWorkerTest.counted`) | the inner store's call, in progress from before it begins until it has ended | it counts units in progress, so that no embedding call is made inside one; the poll is counted as one |
| the recording store of the worker's new case | the inner store's call, recorded as `claim` with its lease and instant | it exists to tell the store's own claim from a unit that the worker opens |
| `ClickHouseRetrievalSuite`'s racing store | the inner store's call | its race is armed by an embedding call, which no claim follows before the acceptance |
| Manure's `MemoryMetadata.indexing` | its own unit with a claim | as the unit |
| Haystack's `HeldIndex` (`HttpAuthorityLifetimeTest`) | its own unit with a claim, which waits at the barrier as every unit of it | as the unit |
| Haystack's failing storage (`FailingStorage`) | under the armed failure of the index's unit operation: refused, a unit of the store that claims and then fails inside the store (13.11); otherwise the store's own call | it exists to fail operations; a claim is a unit of the index to a case that arms one |
| Haystack's counted index (`TestSupport.counted`) | the inner store's call, counted as one call of a member of the storage | it counts calls at the ports |

### 13.4 The contract's parameter, and the cases

`Claiming` (`InUnit`, `ByCall`) is how a case claims a job in a unit of work of its own: `store.unit(_.claim(...))`
or `store.claim(...)`. `BackendSuite.claimCase(name)(body)` registers a case once for each: under `name` with the
claim in a unit of the caller, as the case ran before, and under `name` and "[claimed by the store's own call]".
`IndexUnderTest.claim()` and `claim(leaseSeconds, now)` take the way from the case (a context parameter) and have
none outside one, so the compiler refuses a case registered by `test` that claims in a unit of its own. A claim among
other calls of one unit (a unit that claims, accepts and publishes) is that unit's and has one way.

**No assertion of an existing case was changed.** What changed in the contract's sources:

- **Registered by `claimCase` where they were registered by `test`**, 34 cases: every case that claims a job in a
  unit of work of its own, in its body or through a helper. `RetrievalContractTest` 9, `PublicationFenceTest` 12,
  `IndexingPreferenceGateTest` 5, `IndexingWorkerTest` 4 (the claims by which they read the state the worker left),
  `PurgeTest` 2, `ProjectedAgainTest` 2. And one case of `PostgresPurgeTest`, which builds the contract's history.
- **Helpers that gained the parameter**: `IndexUnderTest.claim()`, and beside it `claim(leaseSeconds, now)`;
  `IndexingPreferenceGateTest`'s `Controlled.claim()`; `PurgeTest`'s `History` (its constructor claims) with its
  `claimed(store, id)`; `ProjectedAgainTest`'s `claims(index)`. `IndexUnderTest.publishAll()` did not: its claims
  are written out as units of the caller, which is what they were, so every case that publishes through it runs as
  before.
- **Claims that a case's body wrote out as `unit(_.claim(...))`, now made through the helper**: 12 in five cases
  of `RetrievalContractTest` ("of jobs that are due for different reasons …" 4, "leases, batches and vectors …"
  2, "the retry clock …" 3, "a source id of exactly 8 192 bytes …" 2, "a source id of 8 193 bytes …" 1)
  and 4 in `PublicationFenceTest`'s "R2: a failed attempt is claimable only after its back-off …". One of them was
  made through the case's own `invalid(call)`, which runs a call in a unit and asserts `invalid`; it is the same
  assertion around the helper now. Two of the helpers above wrote theirs out as well (`Controlled.claim()`,
  `History.claimed`).
- **Suites of one store that claim through `IndexUnderTest`** say that they claim in a unit of the caller, as
  before: a `given` in `ClickHouseSearchSuite` and in `ClickHouseAccountLayoutSuite`, and the one claim of
  `PostgresRetrievalContractTest`'s case of the counted statements.

**New, on three stores** (`RetrievalContractTest`, registered by `claimCase`, so both ways): a lease outside its
bounds is `invalid` whatever the index holds (nothing; jobs of which none is due; no profile; a due job), and the
refused claims claimed nothing; a job that becomes due after a claim found none is claimed by the next one (queued
by a projection, returned once its back-off is over, claimed once its lease has ended), each claim with a greater
fence and attempt, the same run, and the claim before it stale; a claim after another unit took, published or
withdrew the job that was due answers the next due job in the order of ids, or none. `IndexingWorkerTest`, one case:
the worker's poll is the store's own claim with the worker's lease and clock, and no unit that the worker opens.
**PostgreSQL only** (`PostgresRetrievalContractTest`): the store's own claim is one transaction with as many
statements as a unit that claims, where nothing is due, where a job is and for a refused lease, and so is the
worker's poll.

### 13.5 ClickHouse's own cases

`ClickHousePollSuite`, six cases, each within munit's default bound (10.6 s the suite, at a load of 41 to 65).

- **A poll that finds nothing due sends nothing through the writers' queue.** In a queue that holds an expired
  source's job, a claimed job and a returned one, written through a second engine, the store's own claim and the
  worker's `once` are each the opening read of a unit that only reads and the statement over the queue, read on the
  wire of an engine that has sent no registration of a writer and no block. Then a unit that writes is held open in
  that engine and a second one waits behind it: three polls of the store and three of the worker return, with the
  same statements, and the waiting unit has not run when they have. The look left the index the bound it found, and
  the next look declares the queue from it.
- **A job taken between the look and the unit is not claimed twice.** The fixture gives the store an effect between
  its two units (`units(engine, found)`), in which another caller's unit runs: it claims the job the look found, and
  the claim takes the next; it claims both due jobs, and the claim answers none; it publishes the job, and the claim
  takes the next; it purges the source, and the claim answers none. The jobs' attempts and fences count each claim
  once, and the effect ran for the four claims whose look found a job and not for the one that found none.
- **Two engines that poll one index never hold the same claim.** Their first looks find the same job (each waits
  for the other between its look and its unit); asked again as a worker asks, after a claim and after a refusal, the
  two claim each of eight jobs once, at attempt 1 and fence 1.
- **The look finds a job due exactly when a claim does**, two cases: for each kind of job that stays in the queue,
  what the look answers at a view that only reads, whether the store's own claim opened a unit that writes, what it
  answered, and what a claim in a unit answers where it answered none. A returned job before and at its retry time;
  a claimed job while its lease runs and once it has ended; an expired source, and one that expires a second after
  the claim's time; a job that fails at each of three attempts; in an account-controlled index a claimed job whose
  owner refuses and whose owner's preference changed and back, a head without owners, a head parked while its owner
  refused.
- **The refusals are the look's.** A lease outside its bounds, where nothing is due and where a job is, is the
  opening read of one unit and no registration of a writer; a namespace of the layout before the queue is refused
  `config` by the store's own claim, at each call, as by a claim in a unit.

### 13.6 PostgreSQL: the statement trace

The method of the slices before (an owned cluster with `log_statement=all` and parameters, random ids replaced;
`postgres-trace/` in the evidence). A probe makes one fixed sequence: the worker's poll that finds nothing due, a
claim that finds nothing due, a claim with a refused lease, four projections, the worker's poll that finds a job with
its units for the job, a claim that finds a job, a refused lease again, the worker's next job. On the tree before
the slice (`1a6cdf526`) and on the slice the eight sections are the same line for line, statements with their
parameters and `BEGIN` and `COMMIT`: 219 statements. The poll and the claim that find nothing due are one transaction
with one statement each, a claim that finds a job one transaction with three, a refused lease no statement at all.
On the slice the same sequence with the store's own claim in place of the claim in a unit is the same line for line
again, the namespace's key apart. `shared/retrieval-postgres`'s main sources differ from the base in the one line
that defines `claim` and in a comment.

### 13.7 Measured

`scripts/measure-queue.sh call 100000 30` (`MeasureQueue`'s third section, added), 2026-12-03, an owned server, the
host's 1-minute load 32 to 42 at the lines (52 when the program began; the two sections it is compared with were
taken at 51 to 66); the table and its reading are in `shared/retrieval-clickhouse/README.md`, "The poll as the
store's own claim". Median of 30:

| | 100 000 finished sources | with one job that cannot be claimed before them |
|---|---|---|
| a poll that finds nothing due, in a unit of the caller (before) | 33 ms, 6.7 % of the writers' queue at a poll each 500 ms | 183 ms, 36.5 % |
| the same by the store's own claim (after) | 34 ms outside the queue, 0 % | 191 ms outside the queue, 0 % |
| a claim in a unit of the caller | 108 ms | 355 ms |
| a claim by the store's own claim: the look, then the unit | 41 ms outside the queue, then 97 ms | 189 ms, then 329 ms |

Thirty polls by the store's own claim were answered while another caller's unit held the queue of writers for 1.0
and 5.8 s. The look reads what the poll read (two statements; 42 378 and 376 085 rows): the read moved out of the
queue and did not shrink.

### 13.8 Mutations

Seven, each applied to a copy of the slice's tree at `501a9dedb`, run against the suites named for it and taken back
(`mutations/` in the evidence: the diff, the suites' output and the cases that failed; loads of 38 to 63).

| Mutation | Cases that fail |
|---|---|
| ClickHouse's claim decides from the look alone: the unit that writes takes the row the look named and does not ask again | 1: `ClickHousePollSuite`, the job taken between the look and the unit (it is claimed a second time: the attempts and the fences) |
| The look's predicate wider than the claim's: it finds a job wherever the queue holds a row | 4, of `ClickHousePollSuite`: the poll that finds nothing due (a unit that writes follows the look), the job taken between, both cases of the look and the claim |
| The look's predicate narrower: it asks by a statement of its own with a clock at which no lease has ended, so a claimed job whose lease ended is never found | 6: `ClickHousePublicationFenceTest`'s two cases that claim again after leases ended, by the store's own call; of `ClickHousePollSuite` the look and the claim without account control and the job taken between, and two by what else such a look leaves out (the bound it keeps, the layout's refusal) |
| The lease not validated when nothing is due: the look asks with a lease of its own | 2: the contract's new case of the lease, by the store's own call (`ClickHouseRetrievalContractTest`), and `ClickHousePollSuite`'s case of the refusals |
| The worker left on `store.unit(_.claim)` | 4: the worker's new case in `MemoryIndexingWorkerTest`, `PostgresIndexingWorkerTest` and `ClickHouseIndexingWorkerTest`, and `ClickHousePollSuite`'s poll that finds nothing due (the worker's poll waits behind the held unit) |
| PostgreSQL's claim in two transactions: one that only reads before the one that claims | 1: `PostgresRetrievalContractTest`'s case of the one transaction |
| Beyond the brief's six: the look leaves the index nothing of what it found | 1: `ClickHousePollSuite`'s poll that finds nothing due (the bound, and the layout read again at each poll) |

### 13.9 Found, and not changed

- **The look is a reader of the engine.** A poll takes one of the engine's reading slots for as long as its
  statement runs (8 at once and 64 waiting in production, beside the service's queries), where it took the one
  writing slot. A poll can now fail by the readers' admission (`admission-full`, `admission-timeout`) where it
  could fail by the writers'; the worker tells `events` and asks again after `pollInterval` either way.
- **The look reads the queue's history as the poll did**: 191 ms each half second behind one job that cannot be
  claimed and 100 000 finished after it, until the engine collects. It is out of the writers' queue and still on
  the server. A bound that such a job does not hold back is not built ("What is not built").
- **A claim that finds a job asks the queue twice**, once in the look and once in the unit, as the design's
  sentence has it: 31 ms more a job at 100 000 finished sources. A unit that first read the row the look named and
  asked the queue only when that row was no longer the first due one would save the second statement; it would also
  be a second way to decide a claim, and is not built.
- **An instant that 64 bits of microseconds do not hold** is `invalid` on ClickHouse in an index with a profile,
  for a claim in a unit as before and for the look; `RetrievalUnit.claim` states no bound of `now`, and the other
  two stores were not asked.
- **Two sentences of Haystack still say that each poll of its worker is a unit in the queue of units that write**,
  also one that finds no job: `haystack/server/README.md` (line 422 at `07201f463`) and the Scaladoc of
  `haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala` (line 41). Since this slice
  the worker polls by `background.claim`, which on ClickHouse is a look outside that queue and a unit only for a job
  found due. Done in slice R4-3, which was allowed these two places: both say now that the worker polls by the store's
  own claim, a look outside that queue and a unit in it only for a job found due.
- **The unchanged case "caller-owned page limits above 100 …" took 72.7 s on ClickHouse** in the slice's complete
  run, at a load of 41 to 65, where its declared bound's note says 41 to 47 s on a quiet host. Its claims are made
  in units of the caller as before (`publishAll`); the bound is 5 minutes.

### 13.10 Evidence and verification

Under `.local/storage-ports/evidence/retrieval-claim-call/` (untracked; `verification.txt` is its index): the
reproduction (the store's own claim made as the unit on ClickHouse: the poll waits behind the held unit and the case
fails by its 10 s), the runs, the trace, the measurement and the mutations.

**Verification.** The brief's eight commands on the branch's final commit, with the integration branch merged
(`ad96fc32d`): the build's `Test/compile`; the inner-loop runners of the shared modules (the JVM lane, with the
in-memory and PostgreSQL legs of the contract, and the ClickHouse lane of the retrieval adapter); the gate of the
three retrieval modules on an owned PostgreSQL; Haystack's JVM and ClickHouse lanes; Blabber's PostgreSQL suites;
Manure's backend. Their figures are in the evidence index and in the slice's report. Before the merge, on the
slice's own tree: the gate of the three retrieval modules, 23 suites and 313 cases where the base has 229, and the
ClickHouse lane of the retrieval adapter, 18 suites and 163 cases, none failed.

### 13.11 Follow-up of the review (slice R4-2, 2026-12-03)

The first review found no defect and could not approve without the Nix check of the adapter built at the head; the
second asked for one revision, which the integrator traced in the code. Both are taken here, with the first
review's two advisories.

- **The bound of the queue that a unit asks under** (the second review's `snapshot-queue-floor`). `queueHead` read
  the index's bound after its unit's view had opened, and the look of the store's own claim, a unit beside the
  writers' queue, raises that bound when it ends. So of two polls of one process, the one that opened first could
  ask under a bound that the other had learned at a later state: with a commit between the two that deleted the
  due job J and queued K, the first poll declared the queue from K's head on, found nothing at its own state (J
  below the bound, K not yet there) and answered None, although a job was due at its state and at every state since.
  Before the slice only units that write asked, one at a time, each after the units that had raised the bound.
  Reproduced first: `ClickHousePollSuite`'s seventh case orders the two polls and the commit, by an effect of the
  fixture inside the look, after its opening read and before it asks the queue (`units(engine, found, opened)`), and
  failed on `c48ee00b0` with the first poll's None. **The correction**: the bound is kept with the head of the state
  it was learned at (`Bound(floor, at)`), and a unit declares the queue from it only when its own head is not below
  that head (`ClickHouseRetrieval.floorAt(view.head)`, where `queueHead` reads it: the look and the unit that writes
  alike); otherwise it asks the whole queue. The argument is written at `floorAt`: the states are one chain, so a
  state at a later head holds no row below a bound that was true at an earlier one (what lay there was deleted, a
  deleted key is never written again, later rows are under later heads, and a second engine can only add later
  slots), while a state at an earlier head can. The unit's own head decides, not the moment it asks, so the rule
  also holds for a unit that a service opens itself (`on(view)`). A unit that took a row out of the queue before it
  asked leaves no bound, since what it found is not true of the committed state at its head. In the case the first
  poll now finds J due, its unit decides again and claims K at attempt 1 and fence 1, and the second poll's unit
  finds nothing left.
- **The failing doubles' refused claim** (the first review's A1). `FailingStore.claim` and Haystack's
  `FailingStorage` answered a refused claim without asking the inner store, so no store ran the claim that the
  worker's case "a claim the store refuses because another writer committed first …" refuses, and its last
  assertion held whatever a store keeps of such a unit. Refused, both are again a unit of the inner store that
  claims and is then refused inside it; the other points are the inner store's own call.
- **The loads of the measurement** (A2): 13.7 and the README's section state the 1-minute load of the lines, 32 to
  42, with the 52 at the program's start and the 51 to 66 of the two sections it is compared with.
- **Mutations**, each taken back: the bound used whatever state it was learned at fails the new case; an in-memory
  index that keeps a claim when its unit is refused fails the worker's case of the refused claim on the in-memory
  leg, and did not with the double as it was.

The evidence is under `followup-1/` of the slice's evidence, with the reproduction's log, the trace of PostgreSQL's
statements taken again, and the verification on the final commit, the Nix check `retrieval-clickhouse-jvm` among it.

This section was written as section 12 and is 13 since the merge of the integration branch at `9fe90c41e`, where the
section of slice G3+ keeps 12: the slice's commits before that merge name it by the earlier number.

**Second round of the review (2026-12-03).** One more revision, of the same kind as the bound: the index's object
also remembered that a unit had found the namespace laid out, and a look that had opened in a state of layout 1, asked
to go on after `migrate` ran and a later poll found layout 2, skipped its own check, found no row of the queue at its
state and answered None where a claim there is refused `config`. The layout is now kept with the head it was found
at (`ClickHouseRetrieval.verifiedAt(view.head)`, with the argument there), and a unit that wrote a job's row before
it checked leaves none. `ClickHousePollSuite` has nine cases: the eighth orders the first poll's opening read, the
migration and the second poll's look by the same effect inside the look, and failed with None before the
correction; the ninth holds the rule that a unit which took a row out of the queue before it claimed leaves no
bound (the first reviewer's advisory: a poll that opened at that unit's head finds the job its state holds, and its
unit claims the next). Two mutations, each taken back: the layout taken whatever state it was found at fails the
eighth case, a bound kept from such a unit the ninth. The table of 13.3 says what the two failing doubles do since
13.11, and 13.9 names two sentences of Haystack that the slice may not change. Evidence under `followup-2/`.

**Last follow-up (slice R4-3, 2026-12-03).** The rule that a unit which wrote a job's row before it checked the
layout leaves the index none had no case: `ClickHousePollSuite`'s tenth holds it. In a namespace of layout 1 a poll
opens and waits; a unit of the same store at the same head purges the job's source and claims, so that its own
state holds no job of layout 1; the poll goes on and is refused `config` at its own state. With the rule removed
(the mutation, taken back) the poll answers None and the case fails, alone of ten. No main source of the retrieval
modules changed. Evidence under `followup-3/`.

## 14. Manure's ports for a second store (slice S2-PM, 2026-12-03)

Record of slice S2-PM of the plan, branch `agent/manure-ports-second-store`, from `c43f42236`. Its specification is
section 2 of `docs/drafts/20261202-0009-manure-clickhouse-design.md` ("the design" in this section), with that
document's sections 14 to 16; owner decisions Q300, Q301, Q303, Q304 and Q305. Manure's four ports (`Metadata`,
`SearchStore`, `RootBindingStore`, `RootMigrationStore`) and its account port are restated so that a second store
can keep them. There is no ClickHouse code, no selection of a store, and nothing under `shared/` changed. The rule
is this document's: a sentence may become weaker than PostgreSQL gives and never stronger, and PostgreSQL's SQL,
transactions, log lines and answers do not change (14.7). Evidence:
`.local/storage-ports/evidence/manure-ports-second-store/`, with `verification.txt` as its index.

### 14.1 The store's failures at Manure's callers

The four ports say section 1's classes in their own Scaladoc: a unit fails with what its body threw, and then
nothing of it exists; after `unit-too-long`, `unit-too-large` and `conflict-with-writer` nothing of the unit exists;
any other failure of the store leaves the outcome unknown (`SearchStore`'s "durable together when its effect
succeeds, or not at all" was stronger than PostgreSQL gives). No caller gained a path. Each path is pinned by cases
that fail a unit with each class, before the unit (nothing exists) and, for an unknown outcome, after it kept its
work, on both stores (`StoreFaults` in `StoreProbes.scala`):

| Caller | What it does, for each of the four classes | Case |
|---|---|---|
| The routes (`Http.failure`) | `503 unavailable` with `Retry-After: 5`: the credential's unit and the operation's, of a command, a query (either unit) and a file's first unit; nothing of a refused unit is stored | `HttpContract` |
| A file's second unit (`Http.serveFile`) | no `503` can be answered: the head (`200`, `Content-Length`) was sent after the first unit, and the file is opened when the body is read. A failure there, of any class, ends the body, of which nothing arrives, and no `Retry-After` was sent. The route as it stood; whether it should open before it answers is the owner's | `HttpContract` |
| The account plane | `503 unavailable`; on the sign-in route with the protocol's `Retry-After` and no cookie, also when the session was made behind a lost answer; on its other routes without `Retry-After`, as before the slice; a refused sign-out leaves the session live | `AccountHttpContract` |
| A publication, a deletion | the failure is raised as the store gave it and the state is the crash window's: `uploading` or `publishing` (the next `finish` answers `state-conflict` once and completes), an artifact as it was, or one deleted with its trees left to the cleaner | `ArtifactsContract` |
| A finish that finds the artifact `publishing` | recovers it and answers `state-conflict` whatever the recovery raised, a failure of the store of any class included, as at the base: the artifact stays `publishing`, and a later finish completes it. Whether this path should answer `503` is the owner's | `ArtifactsContract` |
| The sweeper | the pass ends at the deletion that failed, before the grants' sweep and the cleaner; the next pass makes it | `ArtifactsContract` |
| A start | one line, `manure failure stage=… code=<the class's code> error=StorageFailure …`, at `database` (the observation), `schema`, `start` (the unit of the binding, which no stage names), `auth`, `reconcile` and `projection`; the next start succeeds | `RuntimeContract` |
| The indexing worker | `conflict-with-writer` at a unit of a claimed job: made again at once, the job is published; any other class ends the attempt; a refused claim costs the job nothing | `SearchContract` |
| The root-identity commands | replayed with the same plan after a failure of any unit, refused or behind a lost answer | `RootMigrationContract` |

`StorageWiring.failure` is said as the wiring's answer for the store it selected and stays PostgreSQL's
(`JdbcFailure`): a classified failure at the unit of the binding is therefore `stage=start` with the class's code.
`Main.failureLine` gives a failed start's line as a value; what the process prints is unchanged.

### 14.2 Units of work that only read

`Metadata.read[A](MetadataReads => A)` and `SearchStore.read[A](SearchReads => A)`, with the promise of section 2
in the words of 9.2. Both are abstract (the integrator's ruling on this slice's half-way note): a body in the trait
would have let a store without its own `read` run every reader as a unit that may write, and nothing would fail.
`MetadataTxn` extends `MetadataReads`, `SearchTxn` extends `SearchReads`, `AuthTxn` extends `AuthReads`
(`reconciled`, `directory`, `browser`, `bearer`, `live`, `tokens`), which has one implementation, `StoreAuthReads`,
over the account library's `AccountReads` of the unit, as `StoreAuthTxn` is over its `AccountStore`.

**The directory in a read.** `AuthReads.reconciled(users)` is the library's (section 12): one read of the
fingerprints, compared in the process. `Auth.current` has two forms. Given an `AuthTxn` it reconciles, as G3+ left
it: a unit of a sign-in that decides still reconciles (Q304), and G3+'s case at the port holds that. Given an
`AuthReads` it asks `reconciled` and raises `DirectoryChanged` when the answer is no, before anything is judged; the
view of a unit that may write answers by reconciling. The callers' one helper, `Reconciled`, runs the work as a
unit that only reads and, on that refusal, once more as a unit that may write.

| Store | `read` | `ids`, `due` |
|---|---|---|
| PostgreSQL | the transaction it was (the root lease, the metadata lock, the same statements, row locks included) over `PostgresReads`, which has no call that writes; `SearchStore.read` likewise, without the lock, over the index's `reads` | the statement of `artifacts` with its text and parameters, of which the ids are kept: every id |
| Memory | under the store's lock, over the data as they are; nothing is kept of it | the ids of its map; told by a case (`MemoryChoices`), only the ids that may be due |

Moved to `read`: `Accounts.bearer`, `browser`, `session`, `read`; `Artifacts.info`, `downloadable`, `status`,
`externalPassword`, `externalInfo`, `contentInfo`, `openContent`, `snapshot`, `catalogue`, the first lookup of
`finish`, the pages of `reconcile` (`artifacts`) and of `sweep` (`due`); both units of `Search.query`. Not moved:
every unit that writes, the imperative and the indexing dispatcher, and the cleaner, which writes nothing to the
store and stays a unit that may write, asking for `ids`: it removes every tree no artifact names, so it must be
ordered after every unit that could name one. A page of `due` or of `ids` is shorter than asked only when nothing
that has to be answered follows; the sweeper's unit for an id reads the artifact again and judges it by its own
clock, as before. A pass deletes what was due when its page was read and still is when its unit judges it. What
becomes due during a pass (an expiry that passes after the page) is deleted by that pass or by the next, by the
store's choice: PostgreSQL, which answers every id, has it judged in that pass, as at the base; a store that
answers only what may be due answers it at the next pass (the design's 2.2). It is refused to every reader from
its expiry on either way, whatever the sweeper has done; a case crosses an expiry after the page on both.

**An upload that received a chunk after its page was read** (the third review's required change, ruled as
designed: no line of the sweep changed). The unit judges an upload's idleness by its own clock as well. Such an
upload is kept while, at its unit, it has not been idle for `incompleteSessionTtl` since that chunk, and it is
deleted in the same pass when it has, which takes a pass held up between the page and the unit for longer than
the idle time. The design's 2.2 says no more than this ("That unit still reads the artifact again and judges it
by its own clock"), and the base's sweep has the same line, so PostgreSQL does it today. Two cases hold the two
halves, on PostgreSQL, in memory and on the memory store that answers only what may be due: the one that
existed, in which the pass goes on at once and the upload is kept, and one in which the clock is moved on after
the chunk, by the idle time itself (kept: idle is more than that) and by a second more (deleted in that pass,
with its trees).

### 14.3 The sentences

| Row | Where | Before | Now |
|---|---|---|---|
| P13, P2 | `Metadata` | "Lock order: root lease -> process exclusion -> quota advisory -> artifact rows -> receipts/grants. Every mutator takes the same quota lock first …" | units that may write take effect one after another, each reading what the ones before it left, or one fails `conflict-with-writer`; the body runs once under the validated root lease, which the wiring holds as an exclusion or shares. The order of locks is `PostgresMetadata`'s, and is now given as the code takes it: the gate, the pool's admission and a connection, the lease's monitor, the advisory lock, rows |
| P2 | `RootBindingUnit.adopt` | "… and each then sees the stored one through `stored`" | the other sees the stored one, or fails `conflict-with-writer` and, started again, sees it |
| P2 (M-2) | `RootMigrationStore.exclusive` | "no other unit of work of the store reads or writes the binding meanwhile … Another unit waits for it" | a unit that changes the binding and the receipt alone: no change of another unit to either takes effect between its first read and its end; of two, one after the other or one fails `conflict-with-writer`; a store that excludes by waiting bounds the wait |
| P4 | `Metadata.background`, `SearchStore.indexing` | the background admission | kept, and: where the store has one capacity for writing units, a request waits behind no more of the background work than its units in progress |
| P5, P18 (M-3) | `RootBindingStore.migrate` | "takes effect completely or not at all, one such run at a time … left as it was" | section 3's two sentences for `HaystackStorage.migrate` |
| P6 (M-1, Q301) | `RootMigrationStore` | "First the store must show no other client connected to it" | the store's guard against another client: a sample where the store shows who is connected (PostgreSQL, memory, unchanged), a fence of its writers where it cannot (`root-binding-changed`; not built) |
| Q303 | `RootMigrationStore` | a guard of the receipt "where the store keeps" one | and: a store without one keeps the receipt by its adapter's rules alone |
| P19 | the four ports | nothing | a store may bound how long a unit lasts, the file work inside it included |
| P20 | `MetadataTxn.delete`, `revokeArtifact`, `revokeCredential`, `sweepGrants`; `clearReceipts` | nothing; each removes everything | 14.4; what `clearReceipts` removes is bounded by the limits |

### 14.4 The four operations in parts, and the limits check

The four answer whether more is left; PostgreSQL removes everything by the statements it had and answers `false`,
so no later unit runs there (14.7). The callers, read against the design's 2.5: a unit that ends a credential (a
sign-out, a token's revocation, a sign-in that replaces a session) commits with the first part, and what is left is
asked for again in units of its own; a patch that changes the visibility ends its unit at the part it removed and
runs again inside the gate, changing the visibility in the unit in which nothing is left; a rotation stands and
asks again; a deletion, the sweeper's included, is asked again inside the gate and removes the files after the unit
that removed the artifact; the grants' sweep and a bearer token's own logout are asked again until nothing is left.

Three things follow from the design's words and are pinned as it words them (the integrator's rulings on the first
round). A patch that was interrupted after an early part leaves the artifact with its earlier visibility and fewer
grants: a reader whose grant went is answered `grant-required`, makes a grant anew and fetches, and after the last
unit no grant of the earlier visibility is honoured. A bearer token's own logout ends no credential: refused at a
later unit it answers the failure, the grants that are left are as they were, stored and honoured, since the token
is live and can make each again, and the logout made again removes them. And the sweep deletes an expired artifact
whatever its state, as it did at the base: a publication that is running holds the gate, so the `publishing` mark
a pass meets is of one that is not running; `due` answers such an artifact.

**A later part that fails.** Where the operation stands whatever is left (a credential that was ended, a
rotation), a failure of the store in a later part is discarded: the asking ends, the request answers as its first
unit answered, and one line says it, `manure warning operation=… later-part=failed code=…`, with the operation
(`sign-out`, `token-revocation`, `sign-in`, `rotation`) and the failure's code and nothing of a credential
(`LaterParts`). The store's failures are its four classes and the failure type the wiring names for it
(`StorageWiring.laterParts`); anything else is raised, as a defect should be. A patch, a deletion, the grants'
sweep and a bearer's logout raise every failure, since they are not done. No caller makes a failed unit again in
place: for every later unit of each operation, refused and kept behind a lost answer, the cases count the units
begun and make the operation again. PostgreSQL has no later part, so no such line can appear there.

**The grants' sweep keeps its cutoff.** A pass reads the clock once, in the first unit of the grants' sweep, as
it always did, and its later parts keep that reading: grants that become due while a pass removes in parts are the
next pass's, so a pass ends. On PostgreSQL the one statement and its parameter are as before (14.7).

`Limits.within(UnitBound)` is the check of a start on a store that names a bound: `config` unless one artifact's
receipts (`max_artifact_bytes / chunk_bytes + max_files_per_artifact`), `max_grants_per_artifact` and
`max_request_body_bytes` fit it; `UnitBound.Engine` holds the design's 400 000, 100 000 and 16 MiB. Nothing calls
it: PostgreSQL names no bound, and no configuration can select another store yet.

### 14.5 A start passes by an upload whose unit is too long

`Artifacts.reconcile` adds `unit-too-long` to what it passes by: the artifact is left as it is, the start goes on,
and one line says how many were left: `manure warning stage=reconcile left=N code=unit-too-long`. Without the
branch the case's start ends `stage=reconcile code=unit-too-long` (the code as it stood). Every other class at
that unit still ends the start, as does a failure of a page's read or of the cleaner. `Main.startup` has a second
form that is given the sink of that line; the form the process calls writes to standard error.

### 14.6 The gate's two sides and the lease's kind

`Gate` (`Gate.scala`) has a reading and a mutating side and two kinds: *single*, where both sides take the one
permit (the gate as it was), and *shared*, readers together, a mutator alone and a waiting mutator before later
readers (a semaphore of as many permits as readers, taken whole by a mutator; cancellable while it waits).
`Artifacts` takes a `Gate`; its form over a semaphore of one permit is the single kind, so every construction that
existed means what it meant. `RootDirectories.resource(config, recover, kind)` makes the payload lease of the kind
the wiring names (`StorageWiring.lease`); PostgreSQL's wiring names the exclusive lease and binds the single gate
over the process's one permit. The control directory's lease and the root commands' stay exclusive.

**The native image's monitor wait (the design's section 15, item 5).** Read in `lib/svm/builder/svm.src.zip` of the
pinned GraalVM (`graalvm-ce-25.5.5.0.3`): `Object.wait` is
`JavaMonitorQueuedSynchronizer.JavaMonitorConditionObject.await`, which, for a thread that was signalled and is
then interrupted, takes the monitor again (`reacquire`) and then calls `Thread.currentThread().interrupt()`. So a
closer of a shared lease whose thread class overrides `interrupt` has that override called with the monitor of the
lease's counts held. The slice takes the item's first option: the rule for callers gains "the thread that asks for
a shared close is not of a class whose `interrupt` or `isInterrupted` waits or throws", the Scaladoc of
`SharedRootLease` and the server's README are narrowed to what the lease itself calls, and the wiring keeps the
rule by construction: `RootDirectories.close` closes a shared lease from a thread of class `java.lang.Thread` that
it starts for the close and that nothing else holds. The lines read are in the evidence (`native-monitor-wait/`).

**File work inside the gate.** Every fixture's own service runs over `GatedPayloads`, which fails a call of the
payloads made while the gate's side for it is not held (the mutating side for everything but `open`; a start's
`initialize` excepted), on every leg. **The shared legs.** Each of the eleven contracts runs a third time, in
memory with the shared lease and the shared gate (`SharedKindsLegs.scala`); every case passes as it is. The kinds
are the suite's for its run and reach the fixtures through one value of `BackendFixture`, since the contracts take
`postgres: Boolean`; S2-MT's fixture for three stores gives a leg its kinds directly.

### 14.7 PostgreSQL: the statement trace

The method of 12.2 (an owned cluster with `log_statement=all`), over the PostgreSQL legs of the eleven contracts
and `PostgresAdmissionSuite`. A case of these suites may make no database or several, so the cases are told apart
by marks in the server's log: a JUnit run listener, added to the test sources for the trace's own sbt run and not
part of the tree, sends one statement before and after each case. A unit is a transaction with the two statements
the pool sends at its checkout. The base was traced twice before any line changed: 228 cases, 10 162 units, 226
cases identical and 2 with the same statements in another order (below). Base against the slice, in every run,
before and after each merge of the integration branch: none, 2 or 3 cases have the same statements in another
order (below); every other case but four, 224, 222 or 221, is identical in units, sessions and order; **4 cases
have 7 units added, each `BEGIN; SELECT pg_advisory_xact_lock; SELECT * FROM ponygirls_account_users; ROLLBACK`
directly before the transaction that was there, which follows unchanged**; nothing else; 26 cases only in the
slice at `363a3cb7f` (22 at the first delivery, 24 after the first round's repair) and 27 with the follow-up's
case of 14.2, in whose run no case was in another order. The grants' sweep is one transaction of two
`DELETE … WHERE expires_at_value<=$1` in every case, as at the base. The evidence's index names the traced
commits. The 7: in
`AccountsContract`, "password replacement invalidates sessions, not API tokens …" (2), "a session or an issued
token is judged against the directory presented with it …" (1) and G3+'s "an issued token's credential is judged
by its owner, its id and its digest …" (1); in `AccountHttpContract`, "password-hash files are read again in every
account transaction, without a restart" (3). Against the design's 2.8: its "disabled/removed owners …" shows no
such unit (no moved read is the first to meet the change there), and the last two cases are not in its list.
`PostgresAdmissionSuite`'s two cases of the sweep's re-read are identical, and no unit is added by the operations
in parts.

**The added unit is as long as what a unit reads before it judges a credential.** It is the two statements above
in all 7, and in the 4 of the slice's own case of `AccountsContract`. Two other lengths follow from the code, and
the comparison allows any and lists each unit with its statements. A query's unit takes no metadata lock, so
there the transaction is the read of the fingerprints alone: one statement, which the slice's own case of
`SearchPostgresSuite` shows. And on the content routes `Artifacts.authorized` reads the artifact, and the grant
where one is presented, before it asks for the credential, so there the rolled-back transaction holds those
reads too: the lock, the artifact, the grant and the fingerprints for a fetch with a grant of an internal
artifact (four statements), the lock, the artifact and the fingerprints with a management identity alone
(three). This last is read from the code: no traced case has a content request as the first moved read to meet
a changed directory.

**The cases with the same statements in another order** are three cases of the base: none, two or three of them
in a run, as the artifacts' random ids fall. `compare-cases.py` now prints, under a case that only one of its two
weakest comparisons holds, the units that are not at their place, with their lines in the two traces and what
each begins with, and lists those cases at its end, so that a comparison says by itself what follows
(`followup-1/trace/`).

| Case | What is in another order | Where |
|---|---|---|
| `IndexingPreferenceSearchPostgresSuite`, "producer opt-out hides retained and new search content …" | one or both of: the artifacts inside one step of start-up's `reproject` (the transaction that begins with the page of `artifacts`); two units of the indexing worker that accept the vectors of two jobs, each in the other's place, since a pass of the worker claims the job whose source has the lowest id | the base against itself (both); eight of the nine runs against the slice |
| `SearchPostgresSuite`, "start-up's reprojection changes no result and may be repeated …" | the artifacts inside four steps of `reproject` | the base against itself; six of the nine |
| `SearchPostgresSuite`, "lexical/semantic/hybrid apply all exact metadata filters before counts and bounded selection" | not `reproject`: the unit in which the case itself publishes every due job (`publish` of `SearchContract`: one unit of the worker's index that claims, accepts and publishes until no job is due). Its two jobs change places | four of the nine, the one at `363a3cb7f` among them; not the base against itself |

The third was read in the two traces at the lines the third review gave. In the base's (run 1) the unit is the
transaction of lines 65631 to 65773, in that of `363a3cb7f` the one of lines 78833 to 78975. It makes three
claims. The first and the third stand at the same places in both traces, 604 and 744 lines from the case's
start, and the third finds nothing due. Between them are a job of 97 statements from its claim to the release of
its savepoint, with 35 vectors accepted, and a job of 35, with 4: in that order in the base's trace, where the
second claim is 705 lines from the start, and the other way round at `363a3cb7f`, where it is 643. The claim
takes the source with the lowest id (`ORDER BY s.id … LIMIT 1`), and the two artifacts' ids are drawn at random.
Outside that transaction the two traces of the case are equal line for line. The base drew the same order in
both of its runs, so its control does not show the case; a control of one tree that does is the pair of traces
of `5f792f860` and `363a3cb7f`, whose trees under `manure/`, `shared/` and the build are the same: four cases in
another order, this one among them, with the two above and one of the slice's own (the sweeper's pass, whose
units follow the ids).

### 14.8 Cases, existing test files, mutations

Manure's backend lane: 34 suites and 533 cases before, 46 and 857 after (the eleven shared legs, `GateSuite`, and
the cases of 14.1 to 14.6 on each leg; the cases of a later part are the in-memory legs' alone; 854 before the
follow-up of the third review, which added one case on three legs). In the suite files that existed, six lines of
the base are gone: one import of `AccountHttpContract`, one of `ArtifactsContract` (`cats.effect.IO` became
`cats.effect.{Deferred,IO}`), and the four signatures of `PostgresAdmissionSuite`'s `SweepTrace` that answer
`Boolean` now. Everything else there is added: the cases, and one member, `read`, in each double that implements
`Metadata` with a transaction of its own (three inside cases of `AccountsContract`, three helpers of
`AccountHttpContract`, one of `HttpContract`, `SweepTrace`), delegating to that double's `transaction`, so that
what a case counts or observes is what it counted. `SweepTrace` also answers `ids` and `due`; its `due` observes
the page through `artifacts`, the statement PostgreSQL's `due` sends, since its cases assert the page's artifacts.
No case's arrangement or assertion changed. Of the cases this slice had added, the follow-up changed one line:
in the matrix of later units of `AccountsContract` the replacing sign-in's new session is read with `tryGet` and
asserted to be there, so that a sign-in that failed fails the case by that assertion and cannot make it wait. It
added to the same case the one-time grants that nobody redeemed: three of each credential that is ended in parts
(a revoked token, a session signed out, a session replaced), of which the one that is still stored after the
deciding unit is refused at its redemption. 44 mutations of main sources, each failing a case and taken back: 27
of the first delivery (5 of 14.1, 7 of 14.2, 6 of 14.4, 3 of 14.5, 6 of 14.6) and 10 of the first round's repair
(the cutoff, the later part's line and what it discards, the wiring's failure type, a later unit made again in
place, and the three behaviours pinned as designed) and 3 of the second's (a reader served a file after its
artifact's expiry, a replacing sign-in whose later parts ask for the new session's grants, a recovering finish
that raises what its recovery raised) and 4 of the follow-up (the sweeper's unit judging an upload's idleness by
the page's reading of the clock, and never deleting an upload that was active since the page: each fails the new
case of 14.2 on its three legs and not the one that existed; a redemption that does not ask for the credential,
which fails the new assertion and no case of the in-memory suites of `ArtifactsContract` and `HttpContract`, on
which it was run as well; a replacing sign-in that fails when a later part fails, which fails its case by the
new assertion and without a wait)
(`mutations/summary.txt`, `followup-1/mutations/`).

### 14.9 Found, and not changed

- The account plane's routes other than the sign-in answer a failure of the store `503` without `Retry-After`, as
  before; the design's 2.1 reads as if all did.
- **The file route answers a file's head before it opens the file.** `Http.serveFile` takes two units of work:
  `contentInfo`, after which the head is made (`200`, `Content-Length`), and `openContent`, when the body is read.
  An artifact deleted between the two leaves a `200` whose body ends with the second unit's `not-found`, and a
  failure of the store in the second unit ends the body in the same way (14.1). The route
  is as it was at the base, so this is the service as it stands, on PostgreSQL too. The design's 2.8 ("a deletion
  beside readers of the same artifact answers `200` or `404`, never a failure") is true of each unit, not of the
  response. The slice's case first asserted it of the response and failed once, under load, in the first complete
  run on the final tree; the window was then reproduced on both stores (the head taken, the artifact deleted, the
  body read: `not-found`; evidence `found/`). The case now states the three ends an answer can have (`404`, `200`
  with the whole file, `200` whose body ends `not-found`) and holds the unit's property where the gate gives it, at
  `Artifacts.openContent`: the whole file, also after its trees went, or `not-found`. Whether the route should
  open before it answers is the owner's: it changes the route's units on every store.
- The root-identity commands open the root with the exclusive lease whatever the store (`RootIdentityMigration`);
  whether a store that shares the lease wants otherwise is S2-M1's.
- Whether every route of the account plane should carry `Retry-After` on a failure of the store is a change of
  replies on PostgreSQL, and the owner's.
- `MemoryMetadata.indexing.read` runs as a unit of the in-memory store that may write, as before.
- `HttpContract` is still not under `DerivationsOutsideUnits` (the design's section 16 leaves that to S2-MT); the
  cases this slice added to it are not either.
- **Left for S2-MT: the constructor shapes the existing cases call.** `Artifacts` over a semaphore and `Accounts`
  without `LaterParts` stay, since cases that existed build them. A kept shape hides two choices of the wiring:
  which failures are the store's own (the shape knows the four classes, not the wiring's failure type), and the
  gate's kind (on the shared legs such a case runs the single gate over the shared lease). The fixture's own
  services, the hand-built starts included, take the wiring's `LaterParts` and the leg's gate; the shape of
  `Artifacts` over a `Gate` without `LaterParts`, which only this slice's lines used, is gone. S2-MT rewrites the
  fixture and removes the two that are left.

### 14.10 Follow-up of the third review (slice S2-PM-2, 2026-12-03)

The third candidate, `363a3cb7f`, was approved by one review family with three advisories; the other required one
change and gave one advisory. The integrator ruled on the five. No line of main code changed but comments; what
changed is cases, sentences and two numbers.

- **The required change, an upload that is idle again within a pass: as designed.** The review's rubric had said
  that a pass never deletes an upload that received a chunk after its page was read. That is more than the
  design's 2.2 says, and more than PostgreSQL does at the base. The sweep is as it was; the ruled behaviour, the
  case that pins it and the sentences of `Artifacts.sweep` and of `due` are in 14.2.
- **A one-time grant that nobody redeemed** is refused at its redemption after its credential was ended in parts,
  while it is still stored: the redemption asks for the credential, as a fetch with a content grant does (14.8).
  Before this the cases of an operation in parts held it for content grants alone.
- **The replacing sign-in's case** cannot wait for a session that a failed sign-in never made (14.8).
- **What the outputs show** (14.7, 14.8): 26 cases only in the slice, six lines of the base gone from the suite
  files that existed, the third case with its statements in another order named for what it is, and the lengths
  the added unit has where a unit reads before it judges a credential.

### 14.11 What S2-MT changed of this section (2026-12-03)

Slice S2-MT gave Manure's eleven contract suites a store leg (`StoreLeg`; the design of Manure on the ClickHouse
engine, section 17). Three sentences of this section are superseded by it:

- **14.6, "S2-MT's fixture for three stores gives a leg its kinds directly": it does not.** A leg carries no kinds.
  They stay the suite's for its run (`BackendFixture.kinds`, set by the trait `SharedKinds`), and a store whose
  wiring picks the shared kinds arranges them in its own fixtures.
- **14.9, "S2-MT rewrites the fixture and removes the two that are left": the two constructor shapes stay**
  (`Artifacts` over a semaphore, `Accounts` without `LaterParts`), with the cases that build them. Those cases'
  lines are the owner's; what they build on a third store is decided when a ClickHouse leg reaches their suites.
- **14.9, "`HttpContract` is still not under `DerivationsOutsideUnits`": it is now**, with its plane's test hasher
  passed through `UnitsOpen.hasher`.

The ports' own files no longer name PostgreSQL: `Metadata.scala` and `Auth.scala` import nothing of `java.sql`, and
the adapters stand in `JdbcTransactions.scala`, `PostgresMetadata.scala` and `PostgresAuth.scala` (a move of text;
the statement trace of 14.7's suites is equal: 255 cases, 11,930 units).

## 15. Chronicle's publications on a third store (slice A3, 2026-12-03)

Branch `agent/chronicle-clickhouse-publication`, base `ad96fc32d`; evidence
`.local/storage-ports/evidence/chronicle-clickhouse-publication/`. The slice builds the publication of Chronicle's
storage on ClickHouse (the design `20261201-1717-chronicle-clickhouse-design.md`, slice A3 of its section 7):
`publishProblems`, `publicationParent` and `retire` of `SessionArchive`, the passages and chunks of `SessionReads`,
`sweepStaged` and `retire` of `StorageMaintenance`. **No sentence of a port is changed, and no statement of
PostgreSQL.** What changed beside the storage: the registrations of contract cases, one property of a backend and
one part of a store (15.2).

### 15.1 The sentences, and what keeps them on this store

| Sentence (`SessionArchive`, ''Publications'' and ''Retirement''; `StorageMaintenance`) | Kept by |
|---|---|
| "No reader reads anything of a staged generation … a view that names the staged generation is not found" | a staged row is a generation's only through a `ch.batch` row, which a reader reaches only through a segment of a published version; the generation's row is `staged` until its switch, and a view asks for `published` |
| "One atomic unit makes the staged generation the source's published one … and its job Complete" | the switch is one unit: one block, or nothing |
| "The claim must be current when the unit ends: a lease that ends inside it leaves nothing of it" | the unit reads the claim's authority at its head and relies on the lease: the server refuses the block once the lease has ended by its clock |
| "never by one of an older revision … its job ends superseded" | `PublicationRules.switch` over the source's row as the switch's unit reads it, which names the published generation's revision |
| "a part is written whole, together with the step at which a repeat starts, or not at all" | the record's unit; a part whose staging or record failed is named by nothing |
| "a store keeps a row as first written, and a passage's final values when it closes" | a part records the range of points it adds, above the last point a recorded part added; an open passage's row is not staged |
| "A publication of another run of the job … continues nothing: what the job had staged before is abandoned at its start" | the start's unit deletes every other staged generation of the job, each a step of the security epoch |
| "Embedding parts of the run that are discarded make its staged pieces be written again from the first step" | `discardCheckpoints` reads the run's staged generation in its unit and marks it; the publication deletes the recorded parts of its pieces in bounded units |
| "A store that records a part only under a current claim … never raises LeftoverStaging" | so here: a part's record needs the claim's job Running under its fence and run with the lease not ended, at the unit's head and at its commit |
| "A store that makes a piece searchable as it stages it … has no last phase, and its resume hint names nothing" | so here (`StoreAdapter.lastPhase` is false for this backend) |
| "At the switch the parent must still be the source's published generation: otherwise nothing is published and the staged generation is abandoned" | the switch's unit; the abandoned one is deleted by the job's next start or by `sweepStaged` |
| "A version reads as a root of the same revision … reads" | the version's own ranges replace what its parent held there (`PublicationRules.ownRanges`), by segments as PostgreSQL's |
| `retire`: "It may fail or be interrupted at any step and be repeated; the store's maintenance completes what it leaves" | each unit reads its entry again; an entry is deleted by the unit that finds nothing left of it |
| `StorageMaintenance`, ''Bounded'' | a unit changes at most 500 recorded parts (`StorageLimits.maintenanceRows`) and one row more |
| ''The security epoch tells of one step'' | `sweepStaged` advances it in the unit that deletes a staged generation; `retire` puts no counter |
| ''Safe beside writers'' ("never with a run continuing a generation that is being removed") | the sweep's unit reads the staged generation and its job again at its own head: it and a claim of that job are two units of one queue |

### 15.2 The contract suites

- **A backend's property, `StoreAdapter.lastPhase`** (true unless a backend says otherwise; false for
  `ClickHouseAdapter`). The cases of a publication's last phase are defined for the stores that have it (the
  design's C9): in `PublicationContract` the value "search entries" of the two loops ("nothing of a generation is
  read before its switch…", "a repeat continues and publishes once…"), "the resume hint…", and two cases whose
  fixture stops a publication between its last part and its switch by a fault of that phase
  (`StoreOperation.SearchEntries(0)`): "a staged step is progress…" and "discarded embedding parts make a stopped
  publication write its staged pieces again…". The design had expected the last one on every store (its 2.4, the
  cases that hold points 3 to 5); `ClickHousePublicationTest` holds both by a stop at the switch.
- **A part, `StorePart.Uploads`** (A6), for the four upload cases of `StorageMaintenanceContract`: no part named
  uploads, and the cases fail `NotBuilt` there.
- **Legs added** (ten): `PublicationContract`, `StorageMaintenanceContract`, `TransientRecordContract`,
  `ProviderHoldContract`, `ProviderBackoffContract`, `ProviderCoolDownContract`, `AnnotationContinuationContract`
  (and its rerun under the waiting order), `ClaimOrderLargeContinuationContract`, `ClaimOrderReplayContract`.
  Their cases were registered by `test`; each is now registered by the parts its body uses (`on(parts)(name)`), a
  case that needs content, jobs and publications alone with those three. Bodies and assertions are unchanged.
- **Registrations that name more than those three**, each found by a run of the leg in which the case failed
  `NotBuilt` for the other part (or, for two, hid it: the stub's callback of "Fenced record: the owner's indexing
  turned off while the call runs…" calls the owner's choice inside a model call):
  - `StorePart.Accounts`: of `PublicationContract` "an incremental generation reads as a full one…" (it retries
    the last job), "the parent of a publication…", "a claim that is no longer current publishes nothing…", "an
    explicit rebuild's publication retires…", "a claim that its owner's indexing no longer admits…"; of
    `TransientRecordContract` "a transient failure of the publication holds the job with back-off…"; of
    `ClaimOrderReplayContract` "T10 (24 Nov shape)…" and both "T10 (25 Nov STARVATION)…"; of
    `AnnotationContinuationContract` "G2-T5…" and "SWITCH (iii) off then on…"; of `ProviderHoldContract` both
    "Fenced record: the owner's indexing…" and the three "Retry: …"; of `StorageMaintenanceContract` "a pass
    changes no answer…", "a second pass right after a pass…" (both also Find and Context), "the loop runs the
    store's steps…", "what a purge left of a source…", "a staged generation whose job ended is removed by
    sweepStaged, and the job's retry publishes afresh"; and of `StoreFailureContract` "a maintenance pass whose
    step the store fails…", which purges a source and reads what the purge left: **it waits for A5**.
  - `StorePart.Find` and `StorePart.Context`: of `StorageMaintenanceContract` "every step of a store without work
    succeeds…" and "a retirement that nothing ran after the switch is completed by retire…" (the fixture's reads
    include Find and the context of a message), and "what ended upload attempts received…" (also Uploads).
  - `StorePart.Uploads`: the four upload cases of `StorageMaintenanceContract`.
- **Bounds on the ClickHouse leg** (owner decision Q328; each stated beside its case with the measurement, and
  each case seen to pass there when run to its end under a scratch bound of 30 minutes): `ClaimOrderLargeContract`
  "T11 (25 Nov restart), flag on…", 15 minutes (282.6 s at a load of 29 to 58, mean 42; 268.0 s at 27 to 39; its
  registration gained a tag by which the leg's bound finds it, as the flag-off case has one);
  `ClaimOrderLargeContinuationContract`'s one case, "U4c large…", 15 minutes (274.0 s at a load of 38 to 87, mean
  59; the leg's class states the bound of its suite, which is that one case).
- **Counts** (the lane's run on the merged tree, `legs.txt` and `not-on-clickhouse.txt` of the evidence): 37 suites
  on the leg; the registrations that waited for `StorePart.Publications` (78 by A2's count, over 16 contracts) run
  or name the part they still wait for. Waiting now, over 25 contracts: Accounts 67, Find 11, Context 9, Uploads 4.

### 15.3 Where the design and the code differed, and what was built

- **Keys.** `ch.batch` is `<lineage>/<kind of row>/<origin>/<n>` and `ch.lseg`
  `<lineage>/<kind of row>/<since>/<lo major>/<lo>` (the design: `<generation>/<phase>/<n>` and
  `<lineage>/<kind>/<origin>/<lo>`): a read's one statement declares the lineage's segments and recorded parts of
  one kind of row, and a segment that a later version closes and its remaining part have one origin and one lower
  end. `ch.lver`, `<lineage>/<version>`, is new: the latest version of a lineage, and the run of each version for
  the reuse of accepted work. `ch.retire` is `<source>/<what>/<id>`.
- **A stage is one table** (the engine's): a part of the passages names up to three stages and a part of pieces two
  (pieces, vectors), one `ch.batch` row for each kind of row; the design had one stage a part.
- **The generation's row** is written with the last part of the passages (staged, with the counts and the cut),
  not by the start: nothing reads it earlier, and the staged generation's row is rewritten at every part.
- **An open passage's row is not staged**, as the design read the port; what the design had not seen: the spans
  that later steps release of it name it by its id alone, and a repeat is not given its row again. The staged
  generation's row keeps the id and ordinal of the passages open at its step.
- **The source's row names its published generation with that generation's revision, lineage and version**: the
  session's view, the switch's monotonic rule, the lineage a root replaces and the published lineage of a reuse
  are read with the authority and cost no statement.
- **Retirement on this store** has no search entries to remove (a piece is searchable through the published
  generation alone). `retire` takes the names of the vectors' stages of a replaced lineage; the design's list
  (`ch.batch`, `ch.lseg`, `ch.gtag`, `ch.ltag` of what a switch left without a reader) is the retirement of the
  generations that an explicit rebuild retires, which comes with rebuilds (A5).
- **Not built, and said so in the README**: the tag counts and the search's scope row (`ch.ltag`, `ch.gcount`,
  `ch.gtag`, `ch.pub`), which no port reads before search (A4b); in the reuse of accepted work the precedence of a
  checkpoint that the published lineage's root took by reference, which PostgreSQL has and no contract case holds.

### 15.4 Evidence

`verification.txt` indexes it: the lane's reports with `legs.txt` (every case of the leg with its time) and
`not-on-clickhouse.txt` (every registration that waits, by part); `bound/` (the two cases run to their end under a
scratch bound, with the load every 15 s); `mutations/` (15 mutations of the storage, each reverted, each failing a
case of the leg: among them a part's record that decides from an authority read earlier, a generation visible before
its switch, rows read of another origin, a stale claim that starts, a retired generation left readable, a sweep
that deletes a live run's staged generation, a unit of the maintenance beyond its bound, the lineage's precedence
reversed); the costs printed by `ClickHousePublicationCostsTest`.

### 15.5 Found, and not changed

- `AnnotationContinuationContract`'s rerun under the waiting order had legs on two stores; the third has one now.
- The paragraph "Tests" of Chronicle's README still stated the legs' counts of slice A1; it states today's.
- A piece's `words` (the text index of `ch_pieces`) holds the fold of the piece's text, summary and tags, as
  PostgreSQL's document does: the lexical rule over it is A4b's to settle (Q254), and with it what the column holds.
- The vectors of the pieces that a later version of a lineage wrote again keep their stage's name until the lineage
  is replaced: a stage is named whole.
- A read of what a version holds declares the lineage's segments and recorded parts of one kind of row: it grows
  with the lineage's versions and parts (the engine reads every version of a declared kind's prefix), not with the
  archive. A long lineage's reads are for the measurements of A7.

### 15.6 The merges with the integration branch (2026-12-03)

At `d0c47dc4c` (A2-2: the sentence of `JobClaims` on what a claim ends on its way; a start that ends an older
unfinished job clears the stage of its last failure) nothing met: git merged `ClaimOrderLargeTest.scala`, where A2-2
had written beside the declared bound of the flag-off case and this slice below it, and Chronicle's README. At
`069d20b7c` (G3+, S2-B1-3, the provider's notice) the slice met G3+ in this file alone: each had appended a section
12. Both are kept, G3+'s as 12 and this one after it; the resolution left one line of the conflict's markers in
this section, which the merge at `0bcdd29d7` found and removed. At `4f8306468` (H12, the collector's spool wait;
S2-ML; S2-B5) nothing met: nothing of it is under Chronicle's server or `shared/`. At `0bcdd29d7` (R4, the worker's
poll as a call of the retrieval store; S2-B5-4) the slice met R4 in this file alone, each with a section 13: R4's
is 13 and this one was 14 from then until the merge at `ae090e53c` (15.7), which made it 15. Chronicle's layout
number on the integration branch was 4 at the four merges: this slice's is 5.

### 15.7 After the first review, and the merge with A4a and C2a (slice A3-2, 2026-12-03)

The slice's second author; the first one's candidate was `fd86dc4b6`. One review family approved with five
advisories, the other required five changes; the integrator ruled on all ten. **No sentence of a port is changed.**
Evidence: `round-2/` under the slice's evidence.

**The merges.** At `21c960fe1` (A4a, C2a, S2-B3) the slice met A4a in its own package and C2a in the start. Four
files conflicted, and both sides' work stays whole in each:

| File | From this slice | From the integration branch |
|---|---|---|
| `UnbuiltPorts.scala` | the publications and the passages taken out | Find and the context of a message taken out; no member is left, and the trait says so |
| `ClickHouseStorage.scala` | the units of a publication and of the maintenance in `Units`; `paged` answers the generation's row | `Units.CollectorReport`; `paged` takes the bound of the extent's statement (git merged this part of the file, and it did not compile: A4a's two callers take the tuple of five) |
| `ClickHouseAdapter.scala` (test) | `StorePart.Publications`, `lastPhase`, the names of the statements over a generation | `StorePart.Find`, `StorePart.Context`, the names of A4a's statements |
| `chronicle/README.md` | "What is not built": the sentences of publications | the same paragraph: Activity's reads, the hints and Find's index |

This file merged without a conflict there. At `096b4a0f1` (A4a-2, S2-B3-2, the ninth
landing) the README alone conflicted, in four places: the cost table's lead-in, "What is not built", and twice in
"Tests.", which A4a-2 had given the form of two tables made by `chronicle/scripts/clickhouse-legs.py`. That form is
kept, with this slice's parts, its sentences of a publication's last phase and of the declared bounds, and its two
suites in the list; the tables are the script's output over the lanes of the final tree. At `4c840fbd8` (other
sessions' work on `main`, the plan's Log) nothing met. At `ae090e53c` (S2-PM, Manure's ports for a second store)
this file conflicted: S2-PM had landed with a section 14 of its own. Both sections are whole, Manure's
first as 14 and this one after it as 15; its subsections and the references to them inside it follow (15.2 in the
head of the section and in the paragraph of the registrations below, 15.7 in 15.6), and nothing outside this file
named them. The layout number is 5 (A4a added no kind).

**Cases that began to run.** One run of the lane on the first merged tree (`b4cc10199`): 46 suites, 447 cases, one
failure. Eight cases run there because both parts are on the store now. Seven pass: of
`SessionMessageSearchContract` "historical text pin charges current view metadata without following HEAD",
"published annotations and generated tags are excluded from selected text find" and "full generation pin echoed,
old source and indexed pins survive append and replacement"; of `MessageContextContract` "exact old source and
indexed pins survive append and republication; foreign pins never fall back"; of `SessionReadsContract` "an id the
reader may not read is answered as an id that names no session, by every read, and nothing is charged for it"; of
`StorageMaintenanceContract` "every step of a store without work succeeds…" and "a retirement that nothing ran
after the switch is completed by retire, and the replaced generation's view reads as before". The eighth failed:
`ExpressionHintsContract` "Archive uses authorized live HEAD metadata plus the published tag union, independent of
clauses", at `ExpressionHintsTest.scala:75`, `assertEquals(labels(f,"a",archive,"tag:"),List("head-tag",
"published-tag"))`, with `List("head-tag")`: it needs the tags of a head's published generation, which neither
slice built (the tag rows of a publication are the search's, A4b; the hints read a head's description alone; the
fixture plants no such tag). It is no defect of the publication and none of A4a's code.

**Registrations changed (two), and one part added.**

- `StorePart.Search` (A4b: the search index and what it keeps of a published generation, its tag counts and the
  scope row), which the in-memory and the PostgreSQL store have as they have every part. The hints' case above is
  registered `on(StorePart.Publications, StorePart.Search)`: it waited before, for publications, and goes on
  waiting for the part it needs. No other case is under Search.
- `PublicationContract` "a claim that is no longer current publishes nothing…" (the review's advisory A3) was
  registered with Accounts alone, and its second half arms a part of a publication's last phase
  (`StoreOperation.SearchEntries(0)`), which this store's fixture refuses: its registration is guarded by
  `adapter.lastPhase`, as the three of 15.2 are. It is listed under the last phase and under Accounts.

**The five required changes.**

1. *A record formed before a rewrite passed after it* (`stale-batch-after-rewrite`): **built.** A unit of a
   publication that writes for a part compares the staged generation's row at its head with the row its call
   holds, whole, before it records a stage or puts a row (`Publication.held`, `SGenRow.same`); the switch takes the
   staged generation by the same comparison; the row carries `invalidations`, which every invalidation advances
   (`Publication.invalidate`). Comparing without the count is not enough: a call that has recorded no piece holds
   the very row that a removal of no discarded piece leaves. No caller overlaps two publications of one claim
   today; the unit is where the decision is made, so it is closed there. Cases: `ClickHousePublicationTest`, "a
   unit of a publication writes only on the staged generation as its call holds it…", in five places of an overlap
   (the first call held before its record of the passages; before its first record of pieces, the case of the
   count; before its last, the reviewer's schedule; before a removal of discarded pieces; before its switch). On
   `fd86dc4b6` all five fail (`round-2/repro-fd86dc4b6/`): the held call answers true, or an `internal` refusal
   where the passages were recorded under it, and in the reviewer's schedule a page of the published generation
   reads `projection`. The layout number stays 5: no store of that layout exists outside the slice's suites.
2. *A switch in doubt is visible* (`ambiguous-switch-visible`): **not a defect; nothing built.** A unit whose
   outcome is unknown is whole or absent, which is the engine's guarantee and what a commit with a lost answer is on
   PostgreSQL, and the port says what the call does: "A failure of the store inside a part is a [[StorageFailure]];
   whatever its class, the parts written before it stay staged." There is no reconciliation inside the call. Held
   by three cases of `ClickHousePublicationTest`: "a switch whose block landed while its answer was lost, the
   server away beyond the unit's deadline…" (the caller is told `OutcomeUnknown`; the generation, the view and the
   job Complete are read through another engine, whole; the claim made again answers false and writes no block),
   "a switch whose block never reached the server…" (found absent, and the claim made again switches), and, added
   here, "a switch whose block landed while its answer and the answer to its repeat are withheld, the server there
   all the time…" (the reviewer's schedule: the other engine's reader reads the generation whole before the caller
   is told anything; then `OutcomeUnknown`; a further call through either engine answers false and sends no
   block).
3. *A lost answer is not recognised* (`lost-answer-not-recognised`): **not a defect; nothing built.** The port:
   "False as well when an earlier call of the claim already switched (the claim is no longer current then): the
   answer does not tell these apart." `PublicationContract`'s case "a repeat continues and publishes once: after a
   failed part of its … a publication's next attempt asks its rows from the step the store kept, writes no
   finished phase again, calls no model and switches to the staged generation; a further call of the claim
   publishes nothing" asserts it on every leg (`assert(!store.archive.publishProblems(repeated.claim,
   repeated.rows))` after the switch).
4. *A retired generation stays readable* (`retired-generation-remains-readable`): **not a defect; nothing
   built.** Two things are called retirement, and this is the place of this record that tells them apart. A
   *retirement* (`retire` of the port, `retire` of the maintenance, `Retiring`, and every sentence of this section
   that says "retire" of a lineage, of parts or of stages) removes what the switches left without a reader:
   ''Retirement'' in `Core.scala`, "Neither changes what a read of a session or of a raw file answers, nor a hit of
   a search". `StorageMaintenanceContract`'s case "a retirement that nothing ran after the switch is completed by
   retire, and the replaced generation's view reads as before" asserts it, on this leg too since the merge. A
   generation is *retired*, and unreadable (`indexed-view-retired`), only under the marker `retired` of its row,
   which the switch of an explicit rebuild's publication sets (A5); a reader's unit reads the marker with the view
   it selects (`Reads.selected`; "a reader's answer is of one state while a generation is retired beside it").
5. *The joins take the server's default strictness* (`implicit-join-strictness`): **built.** Both joins of
   `Generations.Held` state `ALL`. Case: "what a generation holds is read the same whatever strictness the
   server's profile gives a join that states none…": over a wire that adds `join_default_strictness = ANY` to
   every request, a page across the boundary of two recorded parts of a root and every page of its passages, spans
   and chunks read as under the normal profile, also once the root's pieces are held in two segments (the outer
   join's case: a stage in several ranges). On `fd86dc4b6` it fails: `projection`. The package has no other join.
   Its `IN` subqueries (a claim's statement, the segments of a revision's content, the stages and the ordinals of
   a generation's rows) compare columns that hold no `NULL`, and its `UNION`s say `ALL`. A4a's statements have no
   join, no `IN` subquery and no `UNION`; their windows state their frames. **The engine pins no setting of this
   kind**: `join_default_strictness`, `join_use_nulls`, `union_default_mode` and `transform_null_in` travel with no
   request, and its README leaves them to the adapter's statement ("An adapter's own statement"). Nothing under
   `shared/` is changed; whether the engine should send them for every adapter's statement is for its list.

**The advisories.** A3: the registration above. A4: two cases of `ClickHousePublicationTest` for the answers of
the switch that no case reached on this leg, arranged through the fixture (`storePublication`, `plant`): "a
publication that meets a published generation of a newer revision at its switch publishes nothing and its job ends
superseded…" and "a version whose parent is no longer the source's published generation at its switch publishes
nothing and its staged generation is abandoned…" (the next attempt deletes it at its start with one step of the
security epoch and publishes a root). A1 (the reuse's second precedence) and A2 (the tag counts and the scope row):
no code; the README's "What is not built" names A1 as a precondition of rebuilds on this store (A5) and A2 as work
of the search's slice (A4b), which changes a part's record and the switch, raises the layout number and moves the
pinned costs. A5: `PublicationContract`'s "a repeat continues and publishes once: after a failed part of its
passages…" keeps the leg's 5 minutes: 220.1 s in the lane on the first merged tree (load 16 to 54).

**Mutations.** 24, each failing its cases on the leg and reverted (`round-2/mutations/`): the first candidate's
fifteen, three of them made again because the text they change was changed (the record's comparison, the join,
the invalidation), and nine new: the record of the passages, of the pieces, the removal of discarded pieces and the
switch each taking the staged generation whatever its row; an invalidation that does not advance the count (the
case of a call that has recorded no piece alone fails of it); each of the two joins without `ALL`; a switch that
does not see a newer published revision; a replaced parent that leaves the staged generation unmarked.

**Found, and not changed.** `ChronicleHints`' Scaladoc and the fixture of the hints said that the tags of a
published generation "come with publications (slice A3)"; by the ruling they come with the search's rows (A4b). The
fixture's comment and the README say so now; the Scaladoc is A4a's main source and is as it was. The lane is one
runner under the fixture's bound of an hour for its command (`nix/tests/with-owned-clickhouse.py`): 2 711 s on the
first merged tree.

### 15.8 After the second review (slice A3-2, 2026-12-03)

Candidate `03d1b92b7`. One required change, built; two advisories of text and evidence.

**A parent's rows read after its lineage was retired** (`retirement-breaks-in-flight-parent-read`). An incremental
publication reads rows of its parent between its units (`ProblemRows.Stored.carried` and `members`). A root of the
same source that switches meanwhile moves the source's pointer and leaves the parent's lineage to a retirement,
which takes the names of that lineage's vectors away; the lineage's latest version does not move. The read then
passed the claim's check and the check of the latest version, found the parent's pieces and no vector, and ended
`projection`, before the switch could answer false and abandon. **Built**: a read of the parent checks, in its own
snapshot and beside the latest version, that the parent is still the source's published generation (the source's
row is read with the claim's authority: no statement more), before it reads a name. A retirement clears a lineage's
names only in a unit that reads the source's pointer off that lineage (`Retiring.step`), so a snapshot that shows
cleared names shows the moved pointer. Where the parent is no longer published the read stops the parts
(`Publication.Replaced`) and the publication goes to its switch, which decides at its own head as for any
publication: the port's sentence, "otherwise nothing is published and the staged generation is abandoned (the job's
next attempt asks for its parent again)". There is one implementation of abandonment, the switch's. That path
cannot publish: a generation is published once, under an id of its own, so the pointer never returns to the parent;
and the step of the pieces is below the publication's steps, which a completed switch refuses.

Case, `ClickHousePublicationTest`: "a version whose parent a root replaced while its publication was under way
reads nothing of a retired lineage and publishes nothing…", once with `retire` of the port and once with the
maintenance's `retire`: the version is paused before its first read of the parent's pieces (the rows it is given
are wrapped, as the contract's cases wrap them); another job of the source switches to a root by the port's own
`publishProblems`; the retirement runs; the read goes on with the claim current and the lease intact. The call
answers false, the staged generation is abandoned, the job is Running under its claim, nothing of the version is
published or held by a version, and a reader reads the root. On `03d1b92b7` both end `projection`
(`round-3/repro-03d1b92b7.log`); with the check removed (mutation m25) both end `projection` again.

**How the second job comes to be claimed today.** By no operation of a port on this store: `ClaimRule.blocked`
keeps one Running job for a source and a profile, and a job of the same source under another profile needs the
owner's target to change, which is the owner's profile switch (A5); a rebuild's new run makes the old claim's
reads stale before it could publish. So the case arranges it by the fixture: the first job's row is set Running
again under the claim it had (`plant`), and that claim's root switch and the retirement are the ports' own. The
slice that makes the schedule real is A5.

**PostgreSQL in the same schedule** (read, not run; nothing changed): `PassageStorage.retireLineageStep` queues
the replaced lineage's generations for the retirement of their search rows (`ch_generation_retirements`, `payload`
false) and deletes `ch_lineage_tags`; `members` and `carried` read `ch_chunks` (`value`, `embedding`) through the
lineage's segments, which that retirement leaves. The reads go on answering and the publication ends at its
switch, abandoned, as the port says.

**The first review of this candidate** (lost for its form; its verdicts were read): the README's bullet of
`SessionReads` said the default view is the head revision and that a view naming a generation is not found "since
this store has published none": it says what `Reads.selected` does since A3. The evidence's `legs.txt` left out the
rerun leg `ClaimOrderAnnotationContinuationClickHouseTest` (12 cases): its script lists both legs of the contract.
`retired-parent-still-readable` (the marker set on a published parent by the tests' hook) is ruled no defect: the
port sets the marker only in a rebuild's switch, which makes another generation the published one in the same unit.

## 16. Manure's replies when the store fails, and a file's answer (slice M-R1, 2026-12-03)

Record of slice M-R1, branch `agent/manure-store-replies`, from `0c88d6159`. Section 14 pinned what each caller of
Manure does when a unit of the store fails, changed no reply, and left three replies to the owner (14.1, 14.9). He
decided them: Q354 ("every `503` for a failure of the store carries `Retry-After: 5`, on the account plane too, and
a recovering finish answers `503` with it when the store failed"), Q355 ("open before answering"), and, on what
the slice found while it built them, Q371 (one line of an existing case) and Q373 (one rule for the account plane,
and the admission at a recovering finish). This slice builds them and nothing else: no ClickHouse code, no port's
signature, nothing under `shared/`. On PostgreSQL the units of work and their statements are as they were (16.5),
but for one flow since 16.10: a document navigation that its first authorisation refuses `password-required` takes
one unit of work where it took two (16.11).
Evidence: `.local/storage-ports/evidence/manure-store-replies/`, with `verification.txt` as its index. A second
round after the two reviews (slice M-R1-2, 2026-12-04, by a second author) built two more decisions, Q378 and Q379,
and five corrections: 16.9, and the sentences of 16.3, 16.4 and 16.7 that it changed.

### 16.1 One word for a failure of the store

The service already knew a failure of the store from every other failure where a later part of an operation fails
(`LaterParts`, 14.4): the four classes, and the failure type the wiring names for its store
(`StorageWiring.laterParts`; `JdbcFailure` on PostgreSQL). `LaterParts.ofStore` asks that word. A refusal of the
store's admission (`RuntimeFailure` `admission-full`, `admission-timeout`, `runtime-closed`: PostgreSQL's pool, and
the engine's writers' queue and readers' admission) is no failure of the store by it, on either store; where it is
answered like one, it is named beside it (`Artifacts.AdmissionRefusals`).

### 16.2 The account plane's `503` (Q354, Q373)

Before any line changed, every way in which a route of the account plane answers `503` was listed by cause and
observed on both stores (`part-a/account-plane-503-by-cause.md`: 14 requests, each unit of work of each failed with
11 causes, and the causes that are no unit's failure; 300 observations a leg, the legs equal). Nine causes. Q354
decided the first, and Q373, on the list, the rest: "One rule for the plane: every `503` of the account plane
carries `Retry-After` (the account protocol's value, 5, as its sign-in route sends), whatever raised it, as every
`503` of the service's other routes already does."

| Cause | At the base | Now |
|---|---|---|
| A failure of the store at any unit of the request (the session's or the credential's, the operation's) | no `Retry-After`; on the sign-in route the protocol's | the protocol's `Retry-After`, on every route (Q354) |
| The request's time; a refusal of the pool's admission; a declared user's password-hash file that is no hash; a refusal `config` or `unavailable` of the account rules outside the dispatcher; a defect | none; on the sign-in route the protocol's | the same (Q373) |
| The credential gate full; the account rules' `unavailable` inside the dispatcher | the protocol's | as before |
| The connection admission (`max_connections`), answered outside the app in the routes' envelope | `Retry-After: 5` | as before |

`Http.planeAnswer` is the rule and the one place that says it: every answer of the plane passes it on its way out
of `Http.app`, the answers a route builds itself included (the dispatcher's replies, a sign-in the credential gate
refused), which carry the header already. The value is the plane's own, through the function its sign-in route
used (`AccountReplies.unavailableRetryAfter`, `ImperativeAccountApi.UnavailableRetryAfterSeconds`): 5. The other
routes of the service send a literal of their own, also 5 (`Http.failure`); the two are equal and nothing makes
them one. An account path under a content host is no route of the plane and has the routes' envelope, as before.
The probe run again on the slice (`part-a/account-503-before-and-after.tsv`): of the 600 observations 422 changed,
all from `503` without `Retry-After` to `503` with `5`; no `503` is left without it.

### 16.3 A finish that finds its artifact `publishing` (Q354, Q373, Q378)

`Artifacts.finish` recovers such an artifact and answers by what became of the recovery. One predicate decides,
`Artifacts.handedOn`: whether the recovery could not be made now.

| The recovery | The finish | The artifact |
|---|---|---|
| succeeded | `state-conflict`: the conflict is real, this finish completed another publication's work | `ready` (or `uploading`, where no tree was whole) |
| failed with a failure of the store (16.1), or the store's admission refused its unit | what was raised; a route answers `503 unavailable` with `Retry-After: 5` | `publishing` when the unit was refused; what the unit made it when the unit committed and its answer was lost |
| failed otherwise (a file error, a refusal that is neither the store's nor its admission's, a defect) | `state-conflict`, as before | `publishing`; `ready` where the file error came after the recovery's unit had committed (the removal of the stage) |

**The lost answer** (Q378). The first brief said of this `503` that "the artifact stays `publishing`" without
exception, and the three texts repeated it; a unit of the recovery that committed behind a lost answer has made the
artifact `ready`. The owner: "Accept it and say it: after a 503 of a recovering finish the artifact is `publishing`
when the store refused the recovery's unit, and may be `ready` when the unit committed and its answer was lost; the
client cannot tell and makes the finish again, which answers the ready artifact or recovers it. Nothing is retried
or undone in place." No line of `Artifacts` changed for it. The Scaladoc of `Artifacts.finish`, the backend
README's bullet and `CONTRACT.md`'s amendment (2) say it, and one thing more that follows from the same sentence:
a recovery that takes the artifact back to `uploading` (no tree of it was whole) leaves it `uploading` behind a
lost answer likewise, and the finish made again is then the publish of an upload.

### 16.4 A file's answer (Q355, Q379, Q383)

**The routes.** Every route that answers the bytes of an artifact's file goes through `Http.serveFile`: the
management download (with a credential after `downloadable`, without one after `contentInfo`), and under the
artifact's own origin the file's path (a directory's index and the one file of a file artifact included),
`/__manure/raw/…`, `/__manure/files/…/content`, and `/__manure/view/…` when the request has a `Range` or no viewer
is configured. No other route does: the viewer's page, a directory's listing, the unlock page and the dashboard's,
the shell's and the viewer's own assets are no file of an artifact, and those assets are read whole before their
answer. No file route answers a `HEAD`.

**The order.** The route takes the two units it took, in their order, and makes its head when the second, the
open, has ended. What the open refuses is the route's answer: `404 not-found` for an artifact that was deleted
between the two units, `503` with `Retry-After: 5` for a failure of the store in the second. A file that was opened
is sent whole, also when its artifact is deleted before or while the body is read. A path the manifest lacks and a
range that cannot be served (`416`) are answered before the open: neither opens.

**A refusal of the open's authorisation** (Q379). The open authorises again, so an artifact that was made internal,
or whose external password was rotated, between the two units is refused by the open: `grant-required`,
`password-required`. Two fallbacks stood around the whole request and so, since the open is part of it, around the
open: the navigation's exchange of a dashboard session for a grant (`Http.contentNavigation`), which answered the
first with a `303`, two cookies, three further units and two grants written, and the unlock page's mapping of a
path that is not under `/__manure/` (`Http.content`), which answered the second with the unlock page for the root
and `404` for a file's path. The owner: "A refusal of the open is the route's failure answer: `401` with the
refusal's code (`password-required`, `grant-required`), no unlock page, no grant exchange, no further unit; the
fallbacks stay for a refusal of the first unit." Both fallbacks now follow a refusal of the request's first unit and
nothing that is raised after it.

**The authorisation between the two (Q383).** Some requests have a unit between the first and the open: a
request that offers `X-Manure-Password` beside its grant is authorised once more, with the password, before its
file is opened (at a path that is not under `/__manure/`, and at a navigation of `/__manure/view/…`). It can refuse
only after the same change between two units. Q379's words name the open and the first unit, not this one, and the
round put it to the owner with what was built. At the base and at `dd38e828d` its refusal entered the fallbacks as
the first unit's does: the unlock page for the root and `404` for a file's path, or, for `grant-required` at a
navigation, the exchange of the session for a grant. The owner: "The same as the open, as built: a refusal of any
unit after the first is the route's failure answer (`401` with its code, no unlock page, no grant exchange, no
further unit)." So the fallbacks belong to the request's first unit and to nothing after it, which is what the two
places of the code say; a case of its own holds it on the three legs.

**The owner of the open file.** An answer is a value: a server, a middleware, or the request's time in the same
instant may drop it without running a line of its body. So the open file is never handed to the answer.
`HeldContent` gives each open an owner, a fiber that holds the file inside its `Resource.use` from before the open
until one of four ends:

| End | Who closes | Shown by |
|---|---|---|
| The body ends: read to its end, failed, cut by `interruptAfter(requestTimeout)`, left by a client that went away | the body's finalizer tells the owner and waits for the close | `HeldContentSuite`; `HttpContract`: every route, a reader that stops and one that is ended, a slow reader; through a server's socket |
| Nobody began to read the body within the request's time of the open | the owner | `HeldContentSuite` (the backstop first); `HttpContract`, an answer nobody reads, with 5 s through the configuration: seen open a second before that time has passed since the open, and closed in the end |
| The answer was not made: the request ended while the open was in progress, or what makes the answer failed | the owner is ended at once | `HeldContentSuite`; `HttpContract`, the request's time during the open |
| The service ends: `Http.end`, which `Main.buildResources` runs first of all it releases | every owner is ended, whatever its body does, and the end waits; a second call beside it waits as long | `HeldContentSuite` (also at the step after an owner told its content, and a second end beside a first: 16.9); `HttpContract`, with the request's time at its 30 s; `RuntimePostgresSuite` through `Main.resources` |

Whether the body began or may not begin any more is one decision, the completion of one `Deferred`. A body that
began keeps the file until it ends, and the time is nothing to it; a body that comes after the owner gave up, and a
second run of a body, fails `unavailable` without a read of the file. The owner takes its side of the decision on
every way out, and stands inside that guarantee before it tells the content to its request (16.9). While a body is sent the request holds the
open file and its owner: no unit of work, no connection, and no side of the gate, which `Artifacts.openContent`
holds "from before its unit until its file, if any, is open", as before (a case deletes the artifact through the
same service, so through the same gate, while an answer is unread). The production value of the time is the
request's, 30 s where the configuration names none (a case).

**What a line cannot close at once.** When the request's time runs out in the instant in which the answer is
made, `timeoutTo` discards the answer; so does a server that drops an answer before its first pull. Such a file has
its owner and is closed when the request's time has passed once more.

**What the server does with a body** (http4s Ember 0.23.38; read in the jar, and shown through a socket by a case
of `HttpContract`, the first in Manure's suites that serves the app so). `Encoder.responseToBytes` appends the
response's body for every method, `HEAD` included, and, where the response has a `Content-Length`, pulls it through
`chunkMin` before the head is written: the body of every answer it sends is begun. A body that fails ends
`ServerHelpers.send` with its failure (`onError`), and the connection with it.

**The fixture's interlock** is as it was: `ConfinedDirectory.close` refuses while a file is open, and the fixture
closes the root at the end of every case. One existing case took a file's answer and never read it (16.6, Q371).

### 16.5 PostgreSQL: the statement trace

S2-PM's trace (14.7) of the same twelve suites, the base `0c88d6159` twice and the slice twice (the tools copied
unchanged; the three cases whose names the slice changed are paired under their old names,
`trace/under-the-old-names.py`). The base against itself: 255 cases, 250 identical, 3 with the same statements in
another order (14.7), 2 that differ by run: `HttpPostgresSuite`'s deletion beside readers, whose readers race the
deletion, and `PostgresAdmissionSuite`'s "runtime role is least privilege …", which polls. Base against slice
(the base twice against `e39af4275` twice and, after Q373 and the merge of the integration branch, against
`357aefc2c` twice; the same in every pair): every case of the base is identical or in another order as in the base's own control, but those two
and one: **"files of text types are served …" has one transaction more**, `BEGIN; SELECT pg_advisory_xact_lock;
SELECT * FROM manure.artifacts WHERE id=$1 FOR UPDATE; COMMIT`, with its checkout. It is the open of the download
whose body that case dropped: at the base the open was the body's first step and never ran; now it precedes the
answer. So the route's two units and their statements are equal for every request whose body is read, which is
every other traced request of a file (the range and download cases, the two cases that count a file's
transactions, the viewer's and the listing's, the 56 other answers of that case); a request whose body nobody
reads takes its second unit where it took one. Fifteen cases are only in the slice at `357aefc2c`. The account plane's
cases and the recovering finish's are identical: neither decision changes a unit.

### 16.6 Existing cases, new cases, mutations

**The existing cases that changed**, each in a commit of its own that gives the old and the new assertion and the
decision; before them the untouched cases were run on the new code (`failing-before/`): of 857 cases 12 did not
pass, the first five below on their three legs each but the third, which passes untouched, and after Q373 the
sixth on its three legs. Each failed by the reply its decision changes and by nothing else.

| Case | What changed | Decision |
|---|---|---|
| `AccountHttpContract`, "a unit that the store fails is answered 503 unavailable at the account plane …" | the account read and the sign-out: `Retry-After` `Nil` → the plane's | Q354 |
| `ArtifactsContract`, "a finish that finds the artifact publishing and whose recovery the store fails answers state-conflict …" | its name; the recovering finish: `fails("state-conflict", …)` → `raises(cause, …)` | Q354 |
| `HttpContract`, "a deletion beside readers of the same artifact … or 200 whose body ends not-found …" | its name; the third end of an answer, its match and its place in the assertion are gone | Q355 |
| `HttpContract`, "a unit that the store fails … a file whose head was answered ends its body with the failure of its second unit" | its name; the second unit: `200`, `Content-Length`, no `Retry-After`, a body that ends with the failure → `503 unavailable`, `Retry-After: 5` | Q355 |
| `HttpContract`, "files of text types are served as text/plain on their direct and raw URLs" | one added line: the body of the download it had dropped is read to its end | Q355, Q371 |
| `AccountHttpContract`, "an account 503 raised outside the dispatcher carries no Retry-After, except on the sign-in route" | its name; the account read and the indexing read: no `Retry-After` → `5` | Q373 |

**New cases**, 57; the lane has 47 suites and 914 cases, from 46 and 857. `AccountHttpContract`, two on its three
legs: every endpoint of the plane, as the account library lists them, at the first unit of its request and nine
requests at the operation's unit, for the store's four classes; and every other cause of a `503` (the admission's
refusals, `JdbcFailure`, `config`, `unavailable`, a defect) outside the dispatcher and inside it, with the request's
time. `PoolWiringSuite`, one: the pool's own refusal at an account route. `ArtifactsContract`, two on its three
legs: the three answers of a recovering finish, the admission's refusals among them; the wiring's word on a failure
of the store. `HttpContract`, eleven on its three legs: the recovering finish at the route; every route that
answers a file's bytes opens before it answers and holds no side of the gate; nothing is opened for a refused
range, a path the manifest lacks and a `HEAD`; the deletion between the units and the store's failure in the unit
that opens the file, on each route; a reader that goes away; an answer nobody reads; a slow reader; the request's
time during the open; the end of the service; and two through a server's socket. `HeldContentSuite`, ten, a suite
of its own for the owner (the claim in both orders and together). `RuntimePostgresSuite`, one: `Main.resources`
ends its answers before it releases the root.

**Mutations** of main sources, each failing a case and taken back (`mutations/summary.txt`: 20 on `0e17b541a`,
after a first round of 18 before Q373). Of the account plane: the header left off the account read; the header on
the sign-in route alone. Of the recovering finish: the conflict for a failure of the store; `unavailable` for a
recovery that succeeded; a file error handed on; the conflict for a refusal of the admission; every refusal of the
runtime handed on. Of a file's answer: the head made before the open; the file not released when its reader goes;
the body not cut at the request's time; an answer nobody reads keeping its file; a refused range opening the file;
a deletion after the open ending the body; a body that reads whatever the claim says; an end of the service that
closes nothing. Each of these fifteen fails a case on the three legs of its contract. Five more fail the owner's
own suite or the start's: the backstop cutting a body that is being read, a request that ends leaving its open
running, an answer that fails keeping its content, an owner that is never forgotten, a start that does not end its
answers.

### 16.7 What 14.1's rows and 14.9's items become

- 14.1, "A file's second unit (`Http.serveFile`)": the row is gone. The second unit is the route's last, and its
  failure is the routes' `503 unavailable` with `Retry-After: 5`, as the first row says of every unit (Q355).
- 14.1, "The account plane": `503 unavailable` with the account protocol's `Retry-After` on every route, for a
  failure of the store (Q354) and for every other cause of a `503` there (Q373); on the sign-in route no cookie, also
  when the session was made behind a lost answer; a refused sign-out leaves the session live.
- 14.1, "A publication, a deletion": "the next `finish` answers `state-conflict` once and completes" holds when that
  finish's recovery succeeds; and "A finish that finds the artifact `publishing`": recovers it and answers
  `state-conflict` when the recovery succeeded or failed with a file error or a refusal that is neither the store's
  nor its admission's; when the store failed the recovery (Q354) or its admission refused the recovery's unit
  (Q373), the finish fails with what was raised, which a route answers `503 unavailable` with `Retry-After: 5`. The
  artifact stays `publishing` when the unit was refused, and a later finish completes it; behind a lost answer of a
  unit that committed it is what the unit made it, and a later finish answers it (Q378, 16.3).
- 14.9, first and fourth item (the account plane's other routes): decided and built, 16.2.
- 14.9, second item (the file route answers a file's head before it opens the file): decided and built, 16.4. The
  design's 2.8, "a deletion beside readers of the same artifact answers `200` or `404`, never a failure", is now true
  of the response; the case states two ends.

### 16.8 Found, and not changed

- **The request's time and an answer made in the same instant** (16.4): the answer is discarded by `timeoutTo` and
  its file closed by its owner one request's time later, not at once. Closing it at once needs the request's time
  to be raced by the route itself, which is a change of `Http.app` for every route.
- **A file request whose body nobody reads takes its second unit** (16.5), where at the base it took one.
- **The body's own time ends a body quietly**, as at the base: `interruptAfter(requestTimeout)` ends the stream
  without a failure, so a slow reader has a head whose `Content-Length` is not met and, under Ember, a connection
  that stays open until its idle time. A body that fails ends the connection.
- **Ember sends a body in answer to a `HEAD`** (16.4). No file route answers one, so Manure's answer to a `HEAD` is
  a `404` envelope with its body; the framing is the server's.
- **The design's 2.1 names `RuntimeFailure` among the engine wiring's own failures** (`StorageWiring.failure`). The
  admission's refusals are `RuntimeFailure`s on both stores and are no failure of the store by PostgreSQL's wiring;
  since Q373 both places that answer a client treat them like one in any case, so what is left of the difference
  is the stage of a failed start and a later part's line (`LaterParts`), for the storage slice to settle.
- `manure/docs/account-auth.md` says "Every `503` of `/login` carries `Retry-After`", which is true and is now true
  of every route of the plane; the document is not in this slice's files. The client library repeats a publish
  that is answered `state-conflict` and raises `unavailable` to its caller; no sentence of the client or the CLI
  states one of the three replies.

### 16.9 The second round (slice M-R1-2, 2026-12-04)

By a second author, on the two reviews of `dd38e828d`: one family approved with three advisories, the other
required five changes, of which two needed the owner (Q378, Q379); a third question, which the round raised, he
decided as it was built (Q383, 16.4). It began with the merge of the integration head `66aa31bf1`, with which this
section became 16; nothing under `manure/`, `shared/` or the build came with that merge. Seven items. Evidence:
`round-2/` of the evidence directory, with `round-2/verification.txt` as its index.

**1. A late pull after the service's end.** In `HeldContent.open` the owner of an open that succeeded told the
content to its request before it entered the guarantee that settles the claim. An owner that was ended in between
(`Http.end` beside a request between its open and its answer) closed the content with the claim undecided, and the
body's first pull then won the claim and read closed content, where the class says such a body fails `unavailable`
without a call of the content. `Main` runs `Http.end` when the server has stopped, so the service itself did not
meet it. The guarantee now stands around the telling: every end of the owner after the telling decides the claim
before the content is closed, and an owner that is ended before it has told nobody, so that its request is answered
`unavailable`.

The gap is one step of the owner's run loop, and no effect of a case stands in it. The first author's case reached
for it by repetition (5,000 rounds, the answer beginning the end) and did not fail once in ten runs on the old code:
from the telling to the cancellation the request takes seventeen steps of its run loop (counted) and, on the
service's runtime, a wake-up on another thread before them; the owner takes one step to its guarantee. That case is
not kept. `HeldContentSuite` has a runtime of its own for the order of two fibers' steps,
`Stepwise`: every fiber gives way after each step, the calling thread takes all the steps, and of the fibers that
can take one the fiber seen first takes it. The request was begun before its owner, so from the step in which the
owner tells the content it stands still until the request has its answer and waits, in `end`, for the owner.
`Stepwise` rests on how cats-effect 3.7.1 runs fibers (a `cancelationCheckThreshold` of 1 and an
`autoYieldThreshold` of 2 make a fiber take one step a turn and hand itself back to the executor), so the case
asserts first where it stands, from what the runtime itself shows (16.10): a fiber that has told an older one
takes no step into a guarantee before the older one ends it; by the runtime's record of turns the owner took none
between its telling and the request of the end; the request has the open content, and the owner's wait was not
begun. On the main code of `dd38e828d` the case fails in ten runs
of ten, the late body reading closed content (`ClosedChannelException`); on the new code it passes ten of ten.
Nothing was added to production code for the case.

**2. A refusal of the open** (Q379; the authorisation between the two, Q383): 16.4. Three cases of `HttpContract`
on its three legs: an artifact made internal between a document navigation's authorisation and the open (`401
grant-required`, no `Location`, no cookie, two units; the store of these cases remembers the grants its units put,
and the case reads the store for them: none after the refused navigation, two after the exchange that still
follows a refusal of the first unit); an external password rotated between the two units, at the root, at a
navigation of the root and at the file's path (`401 password-required`, two units; after the rotation the first
unit refuses and the unlock page answers as before); and the authorisation between the two (Q383: `401
password-required` in two units of three, nothing opened). Run first on
the main code of `dd38e828d`, the three fail on the three legs: `303` with a `Location` in five units; `200
text/html`, the unlock page, twice.

**3. The lost answer of a recovering finish** (Q378): 16.3. One case of `HttpContract` on its three legs, beside
the route's case of a recovery that the store refuses: the store's outcome unknown after the commit of the
recovery's unit is `503 unavailable` with `Retry-After: 5`, the artifact `ready`, the finish made again `200`. The
service's case is as it was.

**4. Four cases raced the store against the request's time.** `HttpContract`'s cases of an unread answer (1 s), of
a slow reader (2 s), of the request's time during the open (0.5 s) and of a late body through a socket (0.5 s) gave
their requests that time for everything, the route's own units of work included. On a loaded host the units do not
end inside it: the request is answered `503` before it opens, and the case fails for the load, one of them after
waiting twenty seconds for an open that never comes. The request's time is real time in the service (the request's
`timeoutTo`, the owner's wait from the open, the body's `interruptAfter`), and nothing of the adapter lets a case
complete it by an effect. So the four share one time, 5 s, seconds more than the units take, and each counts what
it times from its own event: the unread answer and the late body from the open, which the payloads of the case
note, where they counted from before the request; the slow reader from its first block; the request's time during
the open holds the open, once it is seen begun, for that time and a second. The assertions keep their kind: closed
not before the time, cut at it, `503`, closed in the end. A leg of `HttpContract` takes about 16 s longer for it.

**5. The count of owners after a refused open.** The owner of a refused open tells its request the refusal and
leaves the count after that; `HeldContentSuite`'s case asked for the count at once. It now waits for the count to
reach zero, within the suite's bound, and says why that order is right: a refused open holds no content, and the
end of the service waits for every owner that is still counted. The production path is unchanged.

**6. A second `end` beside a first** found no owner left and returned at once, before the first had closed
everything. Every call of `HeldContent.end` now returns when everything is closed; `Main.buildResources` makes the
service's one call. A case on `Stepwise` holds the first end inside a content's close and has the second return
when that close has ended.

**7.** The bound of `HttpContract`'s `eventually` is a named constant, where it was a default that no caller
overrode.

**Cases.** The lane has 47 suites and 928 cases, from 914, and its list differs from the first round's by
additions only: two of `HeldContentSuite` (the end at the step after the telling; a second end beside a first) and
four of `HttpContract` on its three legs (the visibility change, the password rotation, the authorisation between
the two, the lost answer at the route). No case that is on the integration branch changed. Of the slice's own
cases, four have another request's time and count from their event (item 4), and one waits where it asked at once
(item 5); none changed its name.

**Mutations** of main sources, each failing a case and taken back (`round-2/mutations/summary.txt`): twenty-four
on the round's main code. The first round's twenty, whose texts the round did not move, each fail every case they
failed in the first round, and six of them cases of this round besides. Four are the round's: the claim's
guarantee entered after the telling (the case of item 1 fails as on the old code, the late body reading closed
content); the navigation's fallbacks following a refusal after the first unit (the visibility change, and the
rotation at its navigation, fail on the three legs); the unlock page's mapping following one (the rotation at the
root and the authorisation between the two fail on the three legs); a second end that returns at once (its case
fails).

**PostgreSQL: the statement trace**, as in 16.5, of the round's code at `896ee33ef` (the commits after it change
comments and sentences; the trace of the final commit is in the round's verification) and, beside it, of the first
round's delivery `dd38e828d` traced again on the same day and host. **Against that control every case of the first
round is identical** (271 cases, 13,042 units before and after: 268 identical, 3 in another order as in the base's
own control, none different), and the round's four cases of `HttpPostgresSuite` are only in the round. Against the
base's two traces of the day before: 255 cases, 11,933 units before and after; every case of the base is identical
or in another order as in the base's own control, but "files of text types are served …" with its one transaction
more (16.5; Q355, Q371) and three cases that differ by run: the deletion beside readers (identical to the base's
second trace, not to its first) and two cases of `PostgresAdmissionSuite` that poll `pg_stat_activity` until a wait
is seen, "runtime role is least privilege …" (which differs between the base's own two traces) and "real PG sweep
revalidates stale idle page …", which made one poll in the seven traces of the day before and two in this trace and
in the control of the first round's code; a later trace of the round made one again, so its count is the run's and
no code's. Twenty cases are only in the slice. No unit of an
existing case changed up to that commit: of these changes of main code only the fallbacks' (item 2) can change
which units a request takes, and only for a request that is refused after its first unit, which no earlier case
makes. The change of 16.10 does change the units of one existing case (16.11).

**Found, and not changed.**

- **A refused open's `401` names its refusal where a refused first unit hides it.** A request for a file's path of
  a locked artifact that its first unit refuses is answered `404` (the locked-path contract: an unknown file and a
  locked one look alike). The same request refused by its open is `401 password-required`, as Q379 decides: it
  tells a client whose grant was good one unit earlier that the path is a file of the artifact.
- **`Stepwise` rests on the run loop of cats-effect 3.7.1** (item 1). The first case's standing check fails under a
  schedule that lets the owner past its telling before the end is asked (16.10); the owner's place inside its own
  step it does not show, and the second case's first assertion shows only that the content is open in the first
  end's close. The mutations of items 1 and 6 are the guards of both.
- **The request's time and an answer made in the same instant** (16.8) still has no case of its own.
- **The request's time cannot be completed by a case** (item 4): `Http` takes it from the configuration alone, so
  the four cases about it wait 5 to 6 s each in real time.

### 16.10 After the review of `ceae6c3a2` (slice M-R1-2, 2026-12-04)

One family required three changes; the governor ruled each to be built (`rulings/m-r1.md` of the storage-ports
work), the third as far as the test's own runtime can show it.

**The first authorisation alone chooses a fallback, also where the route enters its content again** (Q383). A
document navigation whose first authorisation was refused entered `Http.content` again in two places, and the
content then authorised once more with its fallback enabled: after `grant-required` with a credential that is no
session to exchange (a bearer), and after `password-required`. A later authorisation so chose the fallback: an
internal artifact made external between the two was answered the unlock page (`200` at the root, `404` at a file's
path). `Http.content` now takes what the navigation's authorisation found (`First`): nothing asked (the content's
own authorisation is the request's first, with its fallback, as before); authorised; refused `password-required`
(at a path that is not under `/__manure/` the unlock page's policy answers by that refusal, and the content is not
asked again: the ordinary locked landing page, in one unit of work where it took two, also in the existing case
of 16.11; the viewer's path authorises once more with an offered password); refused with nothing leading on (every authorisation of the content
is a later unit, whose refusal is `401` with its code). Looked at for other re-entries of an authorisation in the
route, and found none: the viewer's branch and `serveFile` (their refusals were raised already), the exchange's own
units (`createGrant`, `redeem`: raised), the content's commands and `/__manure/password` (each its request's first
unit). One case of `HttpContract` on its three legs, the reviewer's schedule at the root and at the file's path,
beside the same navigation unchanged (`401 grant-required` in the same units) and the locked landing in one unit;
on the main code of `ceae6c3a2` it fails on the three legs with `200 text/html`.

**"Not before the request's time" is a look** (`r4-time-lower-bound`). The cases of an unread answer and of a late
body through a socket took the time when a poll had noticed the close, the second at the client's end of file: a
file closed just before the time passed them. Each now looks at the file a second before the request's time has
passed since the open, finds it open, and asserts that the look had ended before that time; in the socket's case
the app that holds the answer back makes the look, so the server has not been given the answer then, and it notes
when it hands the answer on. The five seconds, the close in the end and the late body's failure are as they were,
and the cases wait no longer than they did.

**Where the case of the telling stands** (`r1-stepwise-standing-check`). Its standing assertion saw that the
owner's wait was not begun, which a schedule that lets the owner past its telling leaves true. `Stepwise` now keeps
a record of which fiber took each turn, and the case asserts first: that on this runtime a fiber which has told an
older one takes no step into a guarantee before the older one ends it (a question the suite puts to the runtime
with a fiber of the shape the owner's line had while the guarantee stood after the telling); that the turn before
the request went on was its owner's, and every turn from there until the end was asked the request's own; and, as
before, that the request has the open content and the owner's wait was not begun. No hook stands in main sources,
and the case rests on no more of the library than it did. What the checks do not show is the owner's place inside
its own step; the mutation that moves the guarantee back is the guard of that, as the mutation of a second end
that returns at once is the guard of the second case.

Beside them, one sentence of the first round made true (an advisory of the other family): after `state-conflict`
for a recovery that failed with a file error the artifact is `publishing`, or `ready` where the file error came
after the recovery's unit had committed (16.3; the Scaladoc of `Artifacts.finish`).

### 16.11 After the review of `57b470b5e` (slice M-R1-2, 2026-12-04)

**An owner that is ended before its first step** (one family's required change). The owner's cleanup, the answer
`unavailable` to the request that waits for the open and the owner's leaving of the registry, was the owner's own
guarantee, and a fiber that is ended before its first step runs nothing of itself. A request ended while its owner
was still queued left the owner counted until the service ended; the end of the service over a queued owner left a
request waiting for its open until its own time. `HeldContent.open` now has one effect for each open that ends it
from outside: the owner is ended, the request is answered, the owner is forgotten, and each part does nothing when
it was done. The request's end, an answer that fails and the end of the service run it, the last through the
registry, which holds that effect for each owner; the owner's own guarantee stays for its own ends. An owner ended
before its first step opens nothing. Two cases of `HeldContentSuite` on `Stepwise`, each asserting first what the
runtime's record shows of where it stands (only the case, the request and the other side of a pair have taken a
turn; nothing opened; one owner counted): ended by the pair, the request leaves no owner counted; ended by the
service, its request is answered `unavailable`. On the main code of `57b470b5e` both fail (the owner stays counted;
the request waits for ever), and so they do under the two mutations that end the owner alone.

**The statement trace after 16.10** (the other family's advisory: the record denied a difference). One trace of
`8d6d0b1e5`, the last commit that changes a source, against the trace of `ceae6c3a2`: 275 cases, 270 identical and
3 in another order as in the controls; two differ, and the new case of 16.10 is only in the later one. The first is
the change of 16.10 in an existing case: "locked external document navigation retains packaged and builtin password
pages and missing-path controls" has 43 units where it had 53 (291 statements for 351), one transaction fewer for
each of its ten navigations that the first authorisation refuses `password-required`; what it is answered is as it
was. The second is the deletion beside readers, which differs by run (16.5). Nothing else differs.

**Not built in this round**, by the governor's ruling, and on the follow-up list: the two mutations of 16.9 that
move a fallback back behind the open name texts that 16.10 rewrote; given the new texts they are to be run again.

## 17. Manure on ClickHouse: the skeleton and the two root ports (slice S2-M1, 2026-12-04)

Record of slice S2-M1, branch `agent/manure-clickhouse-skeleton`, from `6081211b2` (the integration branch merged
into the branch of the combined engine). It builds the first part of Manure's storage on ClickHouse, the row S2-M1
of `docs/drafts/20261202-0009-manure-clickhouse-design.md` ("the design" below), section 9: the package
`manure.storage.clickhouse` with the kinds, the codec of the rows it uses, the layout, the store's number and the
mark of a start; the two root ports, `RootBindingStore` and `RootMigrationStore`; `engine.laidOut` in
`shared/clickhouse-runtime`; the ClickHouse leg of the fixture for those two ports; a lane and the check
`manure-clickhouse-jvm`. No wiring reaches the storage and no configuration can select it: `Main`, `Config`,
`StorageWiring`, the PostgreSQL adapters, `manure/server`, the ports' signatures and sentences and
`BackendFixture.scala` are as they were. Of the existing tests three lines changed, the registrations of three
cases of `RootBindingContract` (17.5). On PostgreSQL the units of work and their statements are as they were (17.6).
Evidence: `.local/storage-ports/evidence/manure-clickhouse-skeleton/`, with `verification.txt` as its index.
The slice's first review asked for six changes; 17.11 records the round after it (slice S2-M1-2), and the sentences
of 17.1 to 17.8 that it changed are brought up to it and point there. 17.12 records the round after the review of
that one.

### 17.1 What the storage is

- **Rows** (`ManureKinds`, `ManureRows`). The names of all the kinds of the design's 3.2. Of them this build reads and
  writes: `manure.layout` / `version` (the layout's number, `1`); `manure.store` / `identity` (the number the store
  has for itself: 63 bits, never 0, in decimal digits) and `manure.store` / `start` (the mark of a start: the
  server's clock at the opening read of the unit that wrote it); `manure.root` / `binding` (the binding's bytes,
  hexadecimal), `receipt` (the plan's bytes in base64, their hash and the plan's two bindings as a JSON object; `s1`
  the status, `s2` the hash again) and `destination` (the record of an offline import as a JSON object; this build
  writes none). A row is read strictly: nothing absent is a default, and a body that is not what the storage writes
  is refused (17.3 says with what), and so is a row with anything in a typed column that its kind does not use
  (17.11). The mark's key does not collide with the identity's (the integrator's ruling 3).
- **`migrate`** is `engine.createTables(Nil)` and then one unit of the engine that writes the layout's row and the
  store's number in a store that has neither (`StoreLayout.settle`); a store that has the layout's row and no number
  is refused (17.11). Made again it writes nothing and takes no slot.
  The store counts as laid out by the layout's row and not by the tables: a call that failed after it had made the
  tables leaves a store that every unit treats as not laid out (the port's "the store counts as laid out as it
  was; a store may keep what the call had prepared").
- **`observe`** asks `engine.laidOut` and answers the empty state on a database without the engine's log (neither
  table, or `incarnation` alone: 17.11); with both tables it is one unit that only reads, whose four reads (the
  destination record, the binding, whether a row of
  `manure.artifact` exists, the receipt) are one statement at one state, made inside `root.run`.
- **`initialize`** is one unit that may write: it reads the layout's row and the binding by one statement, runs
  `work` inside `root.run`, validates the root once more when `work` has returned, and always writes the mark of
  the start, also where the binding is stored and `work` adopts nothing. `adopt` writes only in a unit that read no
  binding. Neither the index nor the accounts are prepared here: their adapters are bound into the storage with
  `Metadata` (S2-M2; ruling 5), and the backend depends on the engine alone.
- **`RootMigrationStore`**: the view (the layout's row, the store's number, the binding, the destination record,
  the receipt) is one statement at the unit's head; `snapshot` and `read` are a unit that only reads, after
  `engine.laidOut`; `exclusive` is a unit that may write, which ends with a second read where it wrote nothing
  (17.11). No lease, no sample of clients, no fence. The store's
  identity is the address, the account and the database of the engine's endpoint, as configured, and the store's
  number; nothing reads `Config`.
- **`engine.laidOut: IO[EngineTables]`** (`shared/clickhouse-runtime`; the design's M-5, which names a Boolean:
  17.11): which of `control` and `incarnation` are in the endpoint's database, by one statement over
  `system.tables`. It makes nothing and goes by the two names; the one table it judges is an `incarnation` that
  stands alone (17.12). Every operation of the two ports begins with it; what the storage answers in each of the
  four states is in 17.11. Two cases of `TablesSuite` hold it.

### 17.2 What keeps each sentence of the two ports, and where the store cannot equal PostgreSQL

The Scaladoc of `ClickHouseRootBinding` and of `ClickHouseRootMigration` states it sentence by sentence, as
`MemoryRootBinding`'s does for the in-memory store. In short:

| Sentence of the port | What keeps it here |
|---|---|
| A store holds at most one binding; no operation of the start-up port replaces or removes one | one key; `adopt` puts only where the unit read none; nothing else of that port writes the key |
| `observe` changes nothing and is valid on a store without a schema | `laidOut`, then a unit that only reads; no table is made |
| `migrate` binds nothing and may be repeated; a refused call leaves every reader what it found | the layout's unit writes two rows of the store's own, once; a refusal is thrown before any put, and a call that the storage refuses has made no table (17.11) |
| Of `migrate` calls at once one takes effect; another takes effect after it or fails `conflict-with-writer` | both units read the same head; one block lands in the slot after it |
| `initialize`: all of it takes effect together or not at all; a failure of `work` leaves nothing | one unit of the engine, one block |
| Of two units that adopt at once at most one stores its binding | the slot; the other fails `conflict-with-writer`, and started again sees the stored binding |
| `observe` and `initialize` run under the validated root lease | `root.run` around the observation's reads and around `work`; the root validated again after `work`, before the block is sent |
| The view is what a unit's first reads found; `snapshot` sees one state | one statement at the unit's head, for `read` as well |
| `exclusive`: no change another unit makes to the binding or the receipt takes effect between its first read and its end | a unit that wrote: its block names the head it read and lands only in the slot after it; a unit that wrote nothing: a second read of the two rows at its end, compared with the first (17.11) |
| One receipt for ever, `pending` then `applied` | the storage writes the key twice at the most (`begin`, `finish`) and has no other write of it |
| `finish`: both changes in one unit, each a compare-and-set | the binding and the receipt as the unit read them are compared; both rows are in the unit's one block |

Where it cannot equal PostgreSQL: the unit's bound covers a start's `work` (17.7); `observe` reads one state where
PostgreSQL reads each of the four as it is committed; the layout is one row and `migrate` is not one unit with the
making of the tables; nothing waits, a unit that loses fails `conflict-with-writer`; the store cannot be in the
half-states of an offline import without its record or of two bindings; the commands have no sample of the connected
clients (owner decision Q301: the operator stops every server of the store before a root command; the fence comes
with the units of `Metadata`, S2-M2); the receipt has no guard of the store's own (owner decision Q303); a store of
another layout is refused by every unit that reads the layout's row, where PostgreSQL's units do not read the
ledger. Both of the owner's decisions are in `manure/backend/README.md`.

**The mark of a start** (the design's 3.5). A block that a process sent is sent for the slot after the head its unit
read. So a start's unit of the binding always writes one row and takes the next slot: once it has landed, a block
that an earlier process of the deployment had left on its way cannot land any more, and where such a block lands
first, between the unit's opening read and its commit, the unit fails `conflict-with-writer`, the start ends, and
the next start reads what landed. Two cases hold it with the engine's fault proxy: an earlier engine's block is taken
by the server without its last bytes and its repeat waits in the proxy; a start's unit on the stored binding, which
adopts nothing, commits; the block is completed, the server refuses it by its check of the head (`follows_head`,
since the engine's slice X7; before it the block was answered `200` and dropped under its slot's token), and it is
not in the store; and, in the other case,
the block is completed while the start's unit is inside `work`, and that unit fails.

### 17.3 The store's own failures (the integrator's ruling 4)

No failure of the JDBC runtime comes out of this storage. Where a port names a refusal by a domain code, that code
is raised, as PostgreSQL's adapter raises it. Where a port says "the store's own failure", or PostgreSQL's adapter
fails with a failure that is no `DomainError`, the failure is the engine's own or `StoreRefusal`: one final type of
the storage's package, no `DomainError` and of no class, thrown inside the unit's `work` before anything of the
refused call is written (one reason, a store that is partly there, is told before any unit: 17.11), whose reasons
are one enumeration, each with the sentence of the port it serves, and whose
message is the reason's code and nothing of a row. The wiring that selects the store (S2-M4) gives it its word
beside the engine's failures, as `StorageWiring.failure` names `JdbcFailure` for PostgreSQL today; with that goes
16.8's open item on `RuntimeFailure`.

| Situation | PostgreSQL | In memory | This store |
|---|---|---|---|
| `observe` on a store without a schema | the empty state (each read skipped where its table is not there) | the empty state | the empty state (`engine.laidOut` finds no `control`); no table is made |
| any operation on a database that holds the engine's log and not `incarnation` (17.11) | cannot arise | cannot arise | `StoreRefusal` `store-partly-there`, before any unit; nothing made |
| any operation on a database whose only table of the engine's names is an `incarnation` that is not the engine's (17.12) | cannot arise | cannot arise | the engine's `store-layout`, from the question, before any unit; nothing made |
| `initialize` on a store without a schema | `JdbcFailure` with the statement's SQLSTATE (the relation is not there) | `MemoryStoreFailure` | no tables: the engine's `ClickHouseFailure` `store-unavailable` with the server's code 60, nothing made; tables that `migrate` has not laid out: `StoreRefusal` `store-not-laid-out` |
| `migrate` on a store whose history is not this build's | `RuntimeFailure` `migration-history-mismatch` (the ledger) | cannot arise | `StoreRefusal` `store-layout-unknown`, nothing written; tables that are not the engine's: the engine's `store-layout` |
| `initialize`, and a unit of the commands, on a store of another layout | not judged: the units do not read the ledger | cannot arise | `StoreRefusal` `store-layout-unknown` |
| `snapshot`, `read` on a store without a schema | `migration-required` | `migration-required` | `migration-required` (no tables, by `laidOut`; tables not laid out, by the layout's row) |
| `exclusive` on a store without a schema | `JdbcFailure` (the lock of a relation that is not there) | `MemoryStoreFailure` | no tables: the engine's `store-unavailable` (60); tables not laid out: `StoreRefusal` `store-not-laid-out` |
| a unit of the commands on a store without a binding | `migration-required` | `migration-required` | `migration-required` |
| another client is connected | `migration-active-clients` | `migration-active-clients` | not refused: the store shows none (Q301) |
| the stored binding is no binding | `root-binding-invalid` | `root-binding-invalid` | `root-binding-invalid`, also for a row whose body is not the hexadecimal digits of whole bytes |
| a row whose body is the storage's and that holds something in a typed column its kind does not use (17.11) | cannot arise | cannot arise | the refusal the row has for another body: `store-layout-unknown`, `store-identity-invalid`, `root-binding-invalid`, `migration-required`, `migration-receipt-invalid` |
| the state of an offline import without exactly one record | `migration-required` | cannot arise | `migration-required` for a destination's row that is no record |
| the receipt is not the plan it names, or its status is none, or its guard is gone | `migration-receipt-invalid` | cannot arise | `migration-receipt-invalid`, also for a row that is not of the form the storage writes; there is no guard (Q303) |
| a stored plan that does not decode | the decoding's own failure | cannot arise | the same failure, by the same calls |
| `begin` on a store that has a receipt | `JdbcFailure`, SQLSTATE 23505 (the key) | `MemoryStoreFailure` | `StoreRefusal` `receipt-exists` |
| `begin` of a plan larger than a receipt may be | `JdbcFailure`, SQLSTATE 23514 (the check) | `MemoryStoreFailure` | `StoreRefusal` `receipt-too-large`; judged before the receipt's presence, as the check before the key |
| `finish`, the stored binding is not the plan's legacy one | `migration-plan-stale` | `migration-plan-stale` | `migration-plan-stale` |
| `finish` in a store that never had a receipt | `JdbcFailure`, SQLSTATE 42P01 (the table is not there) | `MemoryStoreFailure` | `StoreRefusal` `receipt-absent` |
| `finish`, the receipt is not the pending one of this plan | `migration-receipt-invalid` | `migration-receipt-invalid` | `migration-receipt-invalid` |
| a store that is laid out and has no number for itself | cannot arise (the database's OID) | cannot arise | `StoreRefusal` `store-identity-invalid`, from the views and from `migrate`, which draws no other number and refuses a row that holds none (17.11) |
| two units at one state (two adoptions, two exclusive units, two calls of `migrate`) | the second waits (the key, the table's lock, the ledger's advisory lock) and then sees what the first committed; beyond the lock timeout `JdbcFailure` | one unit at a time | the one that lost its slot fails `conflict-with-writer` (`StorageFailure`) and wrote nothing; so does an exclusive unit that wrote nothing and whose binding or receipt another unit changed before its end (17.11) |
| a unit's `work` outlasts the store's bound | the role's idle-in-transaction timeout ends the session: `JdbcFailure` | no bound | `unit-too-long` (`StorageFailure`), nothing written |
| `work` throws | what it threw; nothing written | the same | the same |

No contract case asserts a type that only PostgreSQL's runtime has: `RootBindingContract` asserts "no
`DomainError`" where the store itself refuses. The reasons are asserted one by one in `ClickHouseRootPortsSuite`.

### 17.4 The root commands' lease on this store (the answer to 14.9)

14.9 left to this slice whether a store that shares the lease wants the root-identity commands to open the root
otherwise than with the exclusive lease (`RootIdentityMigration.resources`, `RootDirectories.resource(config,
true)`). **It does not: the commands keep the exclusive lease on this store.** The units of the commands do not run
inside the lease on any store: the migration port takes none, and a command validates its lease inside the unit's
`work` (`RootIdentityMigration.validate`, `lease.validate()`), which under the exclusive kind takes the lease's and
the directory's monitors for the check and gives them back. On this store a unit's statements are its opening read
and its reads, made before `work` runs, and its block and read-back, made after `work` has returned: none is made
inside a monitor of the process, under either kind. What the shared kind is for, several bodies inside the lease at
once and a body beside a directory operation of another thread, does not arise in a command: it is one process that
holds the physical claim on the root, makes its units one after another and has no other body. Two things follow for
the later slices. The engine's sentence that the `work` of a unit blocks on nothing but its view has to admit the
validation of a root lease inside the commands' units as well as the entry of the lease in `initialize` (17.7; the
amendment is S2-M2's). And the bound of a unit covers what a command does inside `exclusive`: the validation of the
lease and, in the second unit of `migrate-root-identity`, the read of the marker; a unit that outlasts the bound
fails `unit-too-long`, nothing of it exists, and the command is replayed with the same plan, as the port says.

### 17.5 The contract on three stores

`RootBindingContract` has fifteen cases. Twelve use the two ports and a deployment's store and nothing else; three
need what the ClickHouse leg does not have yet: the fixture of a backend (`leg.resource`), a start of the service,
and a second client that the store shows as connected. By the integrator's ruling 1 (decided under the owner's
Q394) those three are registered by what they need of their leg: `StoreLeg.scala` gains the enumeration `LegOffer`
(`Backend`, `Start`, `ClientSample`) and the member `offers`; `MemoryLeg` and `PostgresLeg` offer all three. In
`RootBindingContract.scala` three lines changed and no other, each from `test("…") {` to
`if leg.offers(LegOffer.…) then test("…") {` (commit `4be695532`, which lists them old and new). No body, name,
assertion or bound of a case changed; there is no filter and no list of names. The design's sentence of section 17,
"no contract's file is edited for it", is amended by the integrator to allow exactly this.

- **The cases of the two legs that existed**: the lane on `4be695532` against the base, 47 suites and 933 cases each,
  the same names in the same suites (`cases/`: the two lists are the same file), and sbt's lines of groups the same.
- **The ClickHouse leg** (`ClickHouseLeg.scala`): a deployment whose store is a database of its own on an owned
  server; `binding` and `migration` over engines of their own; `observe` (the storage's observation without a
  lease); `pristine` (no table in the database); `rebind`, `unbind` and `imported` as rows the fixture writes by
  hand. Every other member, and the leg's `resource`, fails with `NotOnClickHouseYet`, which names the slice that
  builds it. The leg offers nothing of `LegOffer`: `RootBindingClickHouseSuite` runs the twelve cases.
- **No bound is declared for the leg** (ruling 8). Every one of the twelve ended far within the bound the suites
  have, munit's 30 s of a case: in two runs of the lane the slowest took 1.4 s, the fastest 0.1 s and the twelve
  together 7 to 9 s, at a 1-minute load of 70 (`cases/`: the times case by case).

### 17.6 PostgreSQL: the statement trace

The slice touched two source files that the legs of today run through, both test sources: `StoreLeg.scala` and
`RootBindingContract.scala`. S2-PM's trace (14.7), with the tools of S2-MT copied unchanged, of the twelve
PostgreSQL suites: the base `6081211b2` twice and the commit that changed the two files, `4be695532`, once
(`trace/`). 12 suites, 276 cases in each run. The
base against itself: 272 cases identical (the same units, sessions and order), 1 with the same units begun in another
order (`ArtifactsPostgresSuite`'s pass of the sweeper, by random ids), 2 with the same statements in another order
inside a transaction (start-up's reprojection and a query's confirmations, by random ids: 14.7), and 1 that differs
by run, `HttpPostgresSuite`'s deletion beside readers of the same artifact, whose readers race the deletion (16.5): 846
and 858 statements in the base's two runs. The base against the slice, each of the base's runs: the same four
classes with the same numbers; the one case that differs is that same case (834 statements on the slice), and no
case is only on one side. The fifteen cases of `RootBindingPostgresSuite`, whose contract's file changed, are
identical in every comparison: 2,863 statements each. The commits after `4be695532` add files and change none that
a leg of today runs through.

### 17.7 Design amendments (for the integrator: this slice edits neither the design nor the plan)

- **`work` inside the unit of `initialize`** (ruling 10; the design's N1 against the engine's "it must not block on
  anything but this view"). Built as the design says. The unit's bound then covers the root's validation: a `work`
  that outlasts it fails the unit `unit-too-long`, and nothing is written (a case holds it with production's bound on
  the engine's controlled clock, and a test of its own asserts the 60 s: 17.11). Accepted here because the unit is a
  start's, made once, with no other unit of the process beside it. The engine's sentence is to be amended with the
  units of `Metadata` (S2-M2), and has to admit the validation inside the commands' units too (17.4).
- **The design's 3.4, the rows of `observe`, `initialize`, `snapshot`, `read`, `exclusive` and `migrate`.** A unit's
  reads are one statement (`view.getAll`, which the design counted as a statement a read); `initialize` and every
  unit of the commands read the layout's row beside what the rows name, in that statement; `snapshot` and `read`
  are `laidOut`, then a unit, as `observe` is, and since the review round every operation begins with `laidOut` and
  an exclusive unit that wrote nothing is followed by a unit that only reads (17.11); `migrate` writes no account
  layout yet.
- **The design's 3 ("one object over one `ClickHouseEngine` that implements the four ports").** The two root ports
  are two classes over an engine, as on PostgreSQL and in memory: the commands' store is made without a root lease.
- **The design's section 17**, "no contract's file is edited for it": amended by ruling 1 (17.5).
- **The design's 3.6**, "the unit fails as a store's own failure": that failure has a type here, `StoreRefusal`
  (17.3), which S2-M2 extends for a second receipt of a chunk and a second grant under one hash.
- **`shared/clickhouse-runtime/README.md`** gained `engine.laidOut`; the design's 2.7 M-5 and its "new and small,
  inside S2-M1" are built. M-5 names the answer `laidOut: IO[Boolean]`; by the ruling on the review it is
  `IO[EngineTables]`, which of the two tables are there (17.11).

### 17.8 Cases of this store alone, mutations, and what a unit costs

`ClickHouseRootPortsSuite`, 23 cases as first delivered and 30 after the review round (17.11), each on a database
and a payload root of its own. Of the design's row: every
unit of both ports on a database without the engine's tables; two units adopt at once; the two cases of the mark
(17.2). Beyond it: a `migrate` that fails by the store after it made the tables; another layout; the layout and the
store's number written once, and another number in a store laid out apart; two engines lay a store out at once; two
exclusive units begin at once; the mark holds the stamp of its unit's opening read; the unit's bound around `work`
(17.7); the root validated when `work` begins and once more when it has returned, with the root replaced under its
path; the store's own refusals of a receipt by their reasons; the fixture's `unbind` and `imported`, each used; and
rows the storage did not write, through the ports and as text. No case is decided by real time (the one of the
unit's bound was, until the review round: 17.11): two engines' steps are ordered by latches inside a unit's `work`
and by the proxy.

**Mutations** of the storage's main code, each applied to a clean clone of the tree, run through the lane and put
back (`mutations/`): 21 of them, after a control run without one (35 cases, none failed). Every one fails at least one case and none survives; 11 fail a case of the
contract on the leg (`RootBindingClickHouseSuite`), the other 10 a case of `ClickHouseRootPortsSuite` alone, because
what they break is not in the contract's twelve cases. Among them the three the brief named: `adopt` replaces a
stored binding (the contract's "a second binding is refused …"); no mark on a bound store (both cases of the mark,
and the case of the mark's stamp); `observe` makes the tables (the contract's two cases that ask whether the store
is as it was created). The others: `initialize` does not ask for the layout; `finish` does not compare the binding,
leaves the receipt pending, does not ask whose receipt is pending, answers a domain code without a receipt; `begin`
over a receipt, and of a plan of any length; the views do not ask `laidOut`; `exclusive` answers
`migration-required` on a store that is not laid out; no validation of the root after `work`; `work` outside the
lease; an observation outside the lease; `migrate` takes another layout; the store's number drawn at every
`migrate`; an observation that reads no receipt, and one that always finds no artifact; `stored` that does not
follow the unit's own adoption; a receipt's status not judged. `mutations/ee8904f0a/summary.txt` has each with the
cases it failed. The review round changed the main code: 17.11 has the 21 again on the repaired code, with the
mutations of the new guards.

**What a unit costs** (`ClickHouseRootMeasurements`, run by hand; not pinned by any case): fifteen rounds, a
database each, three engines a round as three processes have them; the time is the median, with the least
and the most, at a 1-minute load of 52 to 57. The table is of the slice as first delivered (`ea63dbb05`); the review
round added a statement to six of its rows and three to its last, and 17.11 has the table as it is now.

| Unit | Statements | ms |
|---|---|---|
| A start: `observe` on a database without tables | 1: `laidOut` | 7 (5 to 25) |
| `migrate`, the first | 9: the two tables' statements, the read of their definitions, the recorded floor; the writer's registration, the head and the clock, the unit's reads, the block, its read-back | 105 (77 to 266) |
| `observe` after it, on the same engine | 3: `laidOut`, the head and the clock, the unit's reads | 40 (30 to 135) |
| `initialize` that adopts | 4: the head and the clock, the unit's reads, the block, its read-back | 80 (54 to 156) |
| A second start, another engine: `observe` | 4: `laidOut`, the definitions, the head and the clock, the unit's reads | 48 (38 to 122) |
| `migrate` on a store that is laid out | 7: the two tables' statements, the recorded floor, the registration, the head and the clock, a page of the chain, the unit's reads; no block | 57 (47 to 162) |
| `initialize` on the stored binding: the mark alone | 4 | 73 (55 to 128) |
| The commands, another engine: `snapshot` | 4: `laidOut`, the definitions, the head and the clock, the unit's reads | 45 (38 to 89) |
| `read` | 3 | 32 (27 to 54) |
| an exclusive unit that begins | 6: the registration, the head and the clock, a page of the chain, the unit's reads, the block, its read-back | 87 (73 to 158) |
| an exclusive unit that finishes | 4 | 82 (54 to 125) |
| an exclusive unit that only reads its view | 2: the head and the clock, the unit's reads | 33 (27 to 46) |

Every statement is the engine's: the storage sends none of its own text. What it asks of the engine is one read of
several keys a unit (`view.getAll`) and `laidOut` before an observation and before a view (since the review round
before every operation, and a second reading unit after an exclusive unit that wrote nothing); the rest is the
engine's protocol, of which the first unit of an engine pays what a process pays once (the read of the tables'
definitions, the writer's registration, its check of the chain). Slice X7 of the engine adds a field to a commit's
request and no statement.

### 17.9 Left for S2-M2 and the later slices

- `Metadata` with the accounts and the index bound into its units, and what `initialize` prepares of them; the fence
  inside every unit that may write, and its cases in the place of the sample's; the shared lease and the shared gate
  in the storage's wiring; a unit that holds its caller; the engine's sentence on what `work` may block on.
  `RootMigrationStore`'s Scaladoc says of a store that fences, "No store of this kind is built yet": that stays
  true until the fence is built, and the slice that builds it amends the sentence.
- The step of `BackendFixture` that takes a `StoreBackend`, the leg's `resource` and `contents`, and the mutation
  of Q266 on the new leg's suites (S2-M2); the leg's `start`, `startOver` and `migrate`, and with them the two cases
  of `RootBindingContract` that need them (S2-M3). The case that needs a start also compares the view's address and
  account with `config.database` (`RootBindingContract.scala:168`): what that line asserts on a store that
  `config.database` does not name is S2-M3's question.
- `StorageWiring`: which failures are the store's own on this store (`StoreRefusal`, the engine's), the lease's kind,
  the commands' store over an engine (S2-M4).
- The layout's word of a store that a migration is filling (`<n>/importing`, the design's section 8): this build
  refuses every layout but its own number, that word included (S2-M6 decides what an observation says of it).
- The record of an offline import is read and never written by this build (S2-M6).

### 17.10 Found, and not changed

- `observe` asks whether the store holds an artifact by a range of one row over `manure.artifact`, as the design's
  3.4 says. By the design's N4 a range of a kind costs a read of every version under its prefix, and an artifact's
  head is rewritten by every chunk: with artifacts in the store that read grows with every version that is not
  collected. S2-M2, which writes the kind, may ask `manure.listed` instead; nothing is in the kind yet.
- Sentences of three READMEs that are no longer true and are not this slice's (the integrator's ruling 11):
  `shared/clickhouse-runtime/README.md`, "No adapter uses `view.attempt` or `view.getAll` yet", and
  `shared/service-auth/README.md` and `shared/service-auth-clickhouse/README.md`, "No service is wired to it yet".
- `nix/pkg/chronicle/source.nix`'s `manureTests` is used by no check; it took the engine's test sources with
  `manureJvmTests`, as the brief said.
- The brief's line numbers of `ClickHouseEngine.scala` (125, 79) are of the engine before it was combined:
  `createTables` is at 178 and the sentence on `work` at 110 of the base.

### 17.11 After the first review of `ea63dbb05` (slice S2-M1-2, 2026-12-04)

One reviewer approved with four advisories and the other required six changes; the integrator ruled on each
(`.local/storage-ports/rulings/s2-m1.md`, entries 4 to 14). Five are built in the ruled form and one is not built as
it was asked. No sentence of a port changed, no case of a contract and no registration line; outside `manure/` the
round changed the engine's `laidOut`, with its case and its README sentences, and this section. Evidence:
`.local/storage-ports/evidence/manure-clickhouse-skeleton/round-2/`, with `verification.txt` as its index.

**An exclusive unit that wrote nothing** (`exclusive-noop-race`, `exclusive-unit-that-writes-nothing`; entries 4 and
13). The engine answers a unit that put nothing without a look at the head and gives it no slot. So a unit of
`exclusive` that only read its view ended on that view although another engine's unit had changed the receipt or the
binding under it, which the port's sentence does not allow. It is built in the adapter, and the sentence stands. What
"its end" is on this store: for a unit that wrote (`begin`, `finish`), the commit of its block, which lands only in
the slot after the head the unit read; for a unit that wrote nothing, a second read, by a unit of the engine that only
reads, of the binding's row and the receipt's as they are then. Where either is not the row the first read found, the
unit fails `conflict-with-writer`, the class the port names for the one of two such units that loses, and the result
of its `work` is dropped. A commit that changed neither row, a start's mark, does not fail it, and a change made after
that read is after the unit. The cost: the opening read and one statement more for every unit that writes nothing, and
still no slot; it is what a command that is replayed over its own receipt runs. The case arranges the schedule by two
latches inside the unit's `work`, without a sleep: another engine's `begin` is committed inside it; then the binding
is replaced inside it; a start's mark committed inside it, and nothing committed, are the controls. On the main
sources of `ea63dbb05` it failed at the first of these: the unit answered its stale view. The twelve cases of the
contract pass on the leg with the check.

**Typed columns** (`foreign-typed-columns`, `typed-columns-not-judged`; entries 5 and 14). A row was read strictly by
its body and, a receipt, by `s1` and `s2`; the other typed columns were not looked at. Every reader of `ManureRows`
now requires each typed column that the row's kind does not use to hold the engine's empty value, and refuses the row
otherwise with the refusal the row already has: the layout's row is not this build's (`store-layout-unknown`), the
number's is `store-identity-invalid`, the binding's `root-binding-invalid`, the destination's `migration-required`,
the receipt's `migration-receipt-invalid`, judged with its form before its plan is decoded. A receipt uses `s1` and
`s2`; no other row of these kinds uses a column. Two cases, each failing before the change: through the ports (the
review's two examples, a layout row with a text in `s1`, after which `migrate` writes no number, and a receipt with a
number in `n1`; the number's and the binding's rows; nothing written by a refused call), and as text (each of the
seven columns for each of the five readers).

**The store's number** (`identity-reissued`; entry 6). `migrate` wrote each of its two rows where it was absent, so a
store that was laid out and had lost the row of its number was given another, and a plan made for that very store
named a number the store no longer had. That was the first author's reading of the design's 3.4, whose row of
`migrate` writes "layout and identity when absent"; the design's 5.3 has the number drawn "when `migrate` first lays
the store out", and no sentence of it says that a store is given a second number. A number is now drawn only together
with the layout's row. A store that has the layout's row and no number is refused by `migrate` as the views refuse it,
`store-identity-invalid`, in the unit, which wrote nothing. The case of this slice that asserted the new number
asserts the refusal, the same refusal of every view after it, the same observation, and a log without a further
version or unit.

**The four states of the engine's tables** (`refused-partial-migration-changes-observation`,
`control-without-incarnation`; entry 11). `engine.laidOut` answered one Boolean, and the storage read every no as a
database without tables. With `control` there and `incarnation` not, an observation answered the empty state over a
log that could hold a binding, and a `migrate` that was then refused had made `incarnation` on its way, after which
the same observation found the binding. `laidOut` now answers which of the two tables are there (`EngineTables`),
still by one statement that makes nothing, and every operation of the two ports begins with it
(`StoreLayout.readable`):

| The database holds | `observe` | `snapshot`, `read` | `initialize`, `exclusive` | `migrate` |
|---|---|---|---|---|
| neither table | the empty state | `migration-required` | the engine's `store-unavailable` (60) | makes the tables and lays the store out |
| `incarnation` alone, which a first start leaves that failed between the two | the empty state | `migration-required` | the engine's `store-unavailable` (60) | makes `control` and lays the store out |
| both | a unit | a unit | a unit | a unit; no table is made |
| `control` without `incarnation` | `store-partly-there` | `store-partly-there` | `store-partly-there` | `store-partly-there`; nothing is made |

The last state is left by no statement of the engine or of the storage, and the server refuses of itself to drop
`incarnation` while `control` exists, because a constraint of `control` names it (its code 630, on 26.10.4.207),
unless the statement switches that check off (`check_table_dependencies = 0`): it is what such a drop, or a restore of
`control` alone, leaves. Its log may hold a binding and a receipt, so nothing answers that the store is empty and
nothing is made; the refusal is `StoreRefusal`'s one new reason, and it is told before any unit. **An operator repairs
such a store; no call of the service does.** A `migrate` that the storage refuses has therefore made no table in any
state, and every reader finds what it found before. The cost is one statement more before `initialize`, `exclusive`
and `migrate`, which did not ask before. Two cases: `incarnation` alone (every answer of the table's second row, then
`migrate` and an adoption); and the log without `incarnation`, once over a store of this layout with its binding and
once over a binding under the row of another layout: the six operations and the fixture's observation each fail
`store-partly-there` before a refused `migrate` and after it, with the tables and the rows of the log as they were.
The engine's case of `laidOut` follows the new answer and gains the log alone.

**`StoreRefusal`'s closed set as it now is**: `store-not-laid-out`, `store-layout-unknown`, `receipt-exists`,
`receipt-too-large`, `receipt-absent`, `store-identity-invalid`, `store-partly-there`. A case holds the list.

**The engine's admission** (`admission-failure-type`; entry 7): not built as it was asked. A refusal of the engine's
admission stays the shared runtime's `RuntimeFailure` with its code (`admission-full`, `admission-timeout`,
`runtime-closed`), the type and the codes that Manure is given on PostgreSQL and by which its callers know a refused
admission (`Artifacts.scala:238` and `:478-482`); the root ports hand it on untranslated. One case pins the type and
the code without a sleep or a wait: with the writers' queue full (one unit inside its `work`, a second arrived behind
it) `initialize`, `migrate` and `exclusive` each fail `admission-full`, and with the readers full `observe`,
`snapshot` and `read` do; no `work` ran and nothing was written. (On one other path a `work` has run when the
refusal is answered: 17.12.)

**No case by real time** (`elapsed-time-test`, `one-case-by-real-time`; entries 9 and 12). The case of the unit's
bound gave its engine a bound of 2 s through the configuration and slept it out. The engine's controlled pace can be
used from Manure's test sources without a change of the engine's main sources: `ManualPace` and `Engines.over(db,
units, wire, pace)` are public members of the engine's test sources, and only the declared type of that parameter,
`Pace`, is private to the engine's package, which the suite never names. So the case is rebuilt as entry 9 says: an
engine with production's bound over that clock; a `work` inside which half the bound passes commits; a `work` inside
which the whole bound passes, after it adopted, fails `unit-too-long`, with neither its binding nor a mark written. A
test of its own asserts production's 60 s and that the suite's engines have it. The suite has no sleep and no deadline
of its own, and its lane has 42 cases: the contract's twelve and 30 of the store alone.

**Mutations** of the repaired code (`round-2/mutations/40057f940/`), each alone on a clean clone of the tree at
`40057f940`, run through the lane and put back, after a control run without one (42 cases, none failed): the 21 of
17.8 again, three of them with their text brought to the new code, and 15 of the new guards. Each of the 36 fails at
least one case and none survives. The eleven of 17.8 that fail a case of the contract on the leg still do; each of the
new ones fails a case of `ClickHouseRootPortsSuite` alone, the one that holds its guard. The new ones: the second read
of an exclusive unit that wrote nothing removed, comparing the receipt alone, and comparing the binding alone (the
case of that unit; the first text of the first of them did not compile and was replaced); a receipt's `n1` not judged,
and the columns of the layout's row, of the number's and of the binding's (both cases of the typed columns); the
columns of the destination's row, and `a2` judged in no row (the case of the rows as text); the number issued again
for a store that is laid out (the case of the store without its number); `control` without `incarnation` answered as a
database without tables, `migrate` completing such a store, `initialize` not asking and `exclusive` not asking (the
case of the store that is partly there); `incarnation` alone refused as a store that is partly there (the case of
`incarnation` alone). One mutation of the engine, by hand: `laidOut` answering each table for the other fails its case
of `TablesSuite`. The storage's main code has not changed since `40057f940`.

**What a unit costs now** (`ClickHouseRootMeasurements` on `40057f940`, fifteen rounds, the median with the least and
the most, at a 1-minute load of 44 to 46; beside 17.8's table, `laidOut` before `migrate`, `initialize` and
`exclusive`, and the second read of an exclusive unit that wrote nothing):

| Unit | Statements | ms |
|---|---|---|
| A start: `observe` on a database without tables | 1: `laidOut` | 8 (6 to 28) |
| `migrate`, the first | 10: `laidOut`, the two tables' statements, the read of their definitions, the recorded floor; the writer's registration, the head and the clock, the unit's reads, the block, its read-back | 123 (102 to 198) |
| `observe` after it, on the same engine | 3: `laidOut`, the head and the clock, the unit's reads | 40 (33 to 61) |
| `initialize` that adopts | 5: `laidOut`, the head and the clock, the unit's reads, the block, its read-back | 75 (56 to 142) |
| A second start, another engine: `observe` | 4: `laidOut`, the definitions, the head and the clock, the unit's reads | 53 (42 to 127) |
| `migrate` on a store that is laid out | 8: `laidOut`, the two tables' statements, the recorded floor, the registration, the head and the clock, a page of the chain, the unit's reads; no block | 69 (54 to 105) |
| `initialize` on the stored binding: the mark alone | 5 | 73 (55 to 249) |
| The commands, another engine: `snapshot` | 4: `laidOut`, the definitions, the head and the clock, the unit's reads | 48 (41 to 81) |
| `read` | 3 | 37 (32 to 80) |
| an exclusive unit that begins | 7: `laidOut`, the registration, the head and the clock, a page of the chain, the unit's reads, the block, its read-back | 93 (78 to 144) |
| an exclusive unit that finishes | 5 | 86 (64 to 236) |
| an exclusive unit that only reads its view | 5: `laidOut`, the head and the clock, the unit's reads; then the reading unit's head and clock and its read of the two rows | 83 (64 to 95) |

**Design amendments** (for the integrator; this round edits neither the design nor the plan). The design's M-5 names
`laidOut: IO[Boolean]`: it is `IO[EngineTables]`. Its 3.4 has `laidOut` before `observe` alone: every operation of the
two ports begins with it. The row of `migrate` there writes "layout and identity when absent": both, in a store that
has neither, and a store that has the layout's row and no number is refused (5.3 may say so). The row of `exclusive`
is "1 write": a unit that writes nothing is followed by one that only reads.

**Found, and not changed.**

- A store that has a number and no layout's row is still given the layout's row by `migrate` and keeps its number. No
  ruling names that state, no path of the code leaves it (the two rows are one block), and no case pins it.
- A table named `incarnation` that is not the engine's, alone in a database: the engine makes the missing `control`
  before it verifies what was there, so after its refusal (`store-layout`) an observation failed `store-layout` where
  it had answered the empty state before the call. It was reported here as read and not exercised; the second review
  required it, and 17.12 has what was built.
- `admission-timeout` and `runtime-closed` are not pinned by a case of the root ports: the first is a matter of
  elapsed time, the second of a closed engine.
- The advisory `start-mark-pre-opening-window` (a receipt that lands between a start's observation and the opening
  read of `initialize`) is carried to the slice that builds a whole start on this store, S2-M3 (entry 10).

### 17.12 After the review of `307110dd4` (slice S2-M1-2, 2026-12-04)

One reviewer required one change, the other advised of the same two places, and the integrator ruled
(`.local/storage-ports/rulings/s2-m1.md`, entries 15 to 17). No sentence of a port changed and no case of a contract.
Evidence: `.local/storage-ports/evidence/manure-clickhouse-skeleton/round-3/`, with `verification.txt` as its index.

**An `incarnation` that is not the engine's, alone** (`refused-migrate-changes-observation-on-foreign-incarnation`,
`foreign-incarnation-alone`; entry 15). In 17.11's second state the storage took every `incarnation` that stood alone
for what a first start had left. One that is not the engine's (a Join table that keeps its registrations, say) was
observed as a database without the log; `migrate` then called `createTables`, which makes `control` before it
verifies, and was refused `store-layout`; the same observation then failed `store-layout`. A refused `migrate` had
changed what a reader finds. It is built inside the engine's one new question and nowhere else of the engine: where
`laidOut` finds `incarnation` there and `control` not, it reads that table's definition, one statement more and in
that state only, compares it as the engine's verification compares it, and fails `store-layout` where the table is not
the engine's own. Nothing is marked as verified by it: `createTables` and the order of its statements, the
verification at a start and before a first unit, and the comparison are as they were, and a start sends what it sent.
The storage's code is unchanged: every operation of the two ports begins with the question, so over such a table each
fails `store-layout`, `migrate` too, before it makes anything. 17.11's row of `incarnation` alone is the row of the
engine's own table; for another's every column is `store-layout`, before a refused `migrate` and after it. Cases: in
`TablesSuite`, five foreign forms of the table, each `store-layout` with nothing made, the engine's own answered as
there, one read of that one definition a question, the two definitions of a start after it, no read where both tables
are there, and a table that goes between the two statements (`store-unavailable` with the server's code 60, as a
verification that does not find its table); in `ClickHouseRootPortsSuite`, two foreign forms: the six operations and
the fixture's observation fail `store-layout` before a refused `migrate` and after it, and the list of tables is the
same. On the main sources of `307110dd4` that case failed at the first observation, which answered. The case of an
`incarnation` alone that is the engine's own is as it was: empty until `migrate`, which completes the tables. The lane
has 43 cases, 31 of the store alone.

**An exclusive unit that wrote nothing can be refused after its `work`** (`noop-exclusive-can-be-refused-after-work`,
`second-read-refused-after-work`; entry 16): text. Since 17.11 such a unit is two units of the engine: the writing
one, admitted by the writers' queue, and, after its `work` has returned, a reading one, admitted by the readers'
admission. Where the readers refuse the second, the caller of `exclusive` is answered the admission's `RuntimeFailure`
after its `work` has run, and the result is dropped: only the closing read did not start. Nothing of the unit exists
either way, since it wrote nothing; the caller of `exclusive`, `RootIdentityMigration.applyPlan`, only validates in
such a unit, and a command that failed is replayed with the same plan. The type and the codes stay as ruled (entry 7).
`StoreRefusal`'s Scaladoc said of these failures "Their unit did not start", and 17.11 "no `work` ran" of the pinned
case: both now say this path, and so does the Scaladoc of `exclusive`. No case holds the path: the case of the
admission refuses `exclusive` at the writers' queue.

**Mutations** of the question (`round-3/mutations/0109efaaa/`), each alone on a clean clone of the tree at
`0109efaaa`, run through the engine's `TablesSuite` and through Manure's lane and put back, after a control run
without one (22 and 43 cases, none failed). Each of the five fails a case and none survives. `laidOut` that does not
judge an `incarnation` that stands alone, and a judgement that takes any table for the engine's, fail the engine's
case of the judgement and the storage's case of the foreign table. The other three change nothing that a port answers
and fail the engine's cases alone: the judgement made in every state (the statements the question sends), the table
marked as verified for a start (the two definitions a start reads), and a table that went between the two statements
answered `store-layout` (its code). The 36 mutations of 17.11 are of the storage's main code, of which this round
changed the Scaladoc alone.

## 18. Chronicle's raw files behind a port (slice F6b, 2026-12-04)

Branch `agent/chronicle-raw-store`, from the integration branch at `4a03f15a3` (slice C3b merged). Chronicle serves a
revision's raw files whole, to `GetRaw` (`PostgresArchive.raw`), and in byte windows to a browser session over
`/api/raw/…` (`RawStream`, which opened its own transactions and held the SQL of the manifest, the pin and the
windows). Both are now one port, `RawStore`: its sentences, PostgreSQL's adapter, a strict in-memory implementation in
the test sources' `DummyArchive`, and one contract suite on both. The specification is the inventory's row
(`20261130-1200-chronicle-storage-inventory.md`, "`RawStore`"), the plan's F6b and the ClickHouse design's 2.4, "Raw
stream". **No statement PostgreSQL is sent changed, nor its order, a transaction's boundary or isolation, nor a
reply** (18.6). No migration. On ClickHouse the port is not built: its adapter says so in one line (slice A6).

### 18.1 The sentences

`RawStore.scala`: `raw(reader,id,revision)`, and for a browser session `manifest(reader,judged,id,revision)`,
`pin(reader,judged,id,revision,file)` and `window(reader,judged,pin,from,until)`.

| Sentence | What it says | Read in the two stores |
|---|---|---|
| Only reads | no call changes the store, and the store keeps nothing of a call: nothing of a pin, nothing between two windows | PG: no transaction spans two windows, no cursor, no lock. Memory: a pin is a value |
| One state | the reader's right, the head, whether the revision is there and what its files are come from one state, the call's; an answer names the revision whose files it holds | PG: one repeatable-read transaction a call (`PostgresRawStore.state`). Memory: one hold of the archive's monitor |
| A revision's files never change | while an id and a revision name files they name the same bytes, so a store may read the bytes in several steps after the call's state, and then answers them exactly or fails | PG reads every byte in the snapshot. The sentence is weaker than PostgreSQL gives, for a store whose one answer is bounded (ruling 7) |
| Visibility | `SessionReads`' rule, of the call's state; then `not-found` for a revision ("content view not found") and for a file ("raw file not found") that is not there | PG: `PostgresArchive.authorized`, `RevisionContent.resolve`. Memory: `head`, the archive's revisions |
| Raw, not indexed | no call reads indexed content or fails for an indexing choice; no `ReadBudget`; no run authority | PG: `raw` never was an indexed read (`IndexedRead.transaction(db,false)` with the unrestricted materialization: a plain repeatable-read transaction) |
| The session | the three reads of a browser session are given the session's judgement and run it first, in the call's own unit, on that unit's view of the accounts, of the same state as the source; what it throws is the answer, whatever the id; `raw` judges no session | PG: `judged(accounts.reading(c))`, a view that cannot write (18.11), before `archive.authorized`: the judgement's statements open the snapshot. Memory: `accounts.read { unit => judged(unit); … }`, which refuses a unit begun inside it |
| The raw read bound | `raw` refuses a revision above `Config.maxRawReadBytes`, `too-large` with both sizes, before a byte is read | PG: the revision's size from its columns or its snapshot's sizes. Memory: gained the bound in this slice |
| The size of a window | a pin states the size of a window in which its store serves the file; a caller asks no larger one, and a store may refuse a larger one | PG: the policy's size for the revision's layout (`RawStream.Policy`), as `RawStream` computed it; a larger window is answered up to 2^31-1 bytes. Memory: the size its hook is given; a larger window is refused |
| A window | exactly its bytes or the call fails; each is a call of its own that judges the session, the visibility and the pinned revision again; a window that is not within its file is `internal`; a pin of another store is a fault of the caller | PG: the cut is in the statement; a shorter result or a gap fails. Memory: the same refusals |
| Failures | a `StorageFailure` of its class; a store may bound a unit's time; a window that meets an inconsistency of what the store holds of its file fails `internal`, and of `raw` the port says nothing for such a revision (18.11) | PG: the statement timeout, as every read; a window whose slices do not join or whose file ends before it fails `internal`; `raw` of an epoch revision whose segments do not join answers what its statement joins |

**The pin** is the port's type, `RawStore.Pin`: the source, the revision, the file's description and the size of a
window. Each store has its own class behind it (PostgreSQL's holds where the revision's content is stored, which
`RawStream.Pinned` held before; the in-memory one the revision's files) and refuses another's. No name of a layout
crosses the port.

**Who holds the session's judgement** (the integrator's ruling 1). The caller hands it to the store,
`judged: AccountReading => Unit`, and the store runs it first, in the read's own unit. No adapter depends on `Auth`,
no stream crosses the port, and no re-check runs in a unit of its own between windows, which would have moved a
transaction's boundary. `Auth` gained one member for it, `private[chronicle]`: `currentBrowser(unit,identity)`, the
re-check (`Credentials.current`) on a view its caller is given.

### 18.2 PostgreSQL

`PostgresRawStore(db,archive,config,policy)` is the adapter, and `PostgresArchive` is the `RawStore` by delegating to
it, as it is the context reader and the message search. `raw` is `PostgresArchive.raw` moved; `manifest`, `pin` and
`window` are `RawStream`'s unit and statements moved, each text and its order as it was (`rawFiles`, `epochWindow`,
`legacyWindow`). `PostgresArchive.raw` stays a member, so the 26 lines of 14 test files that call it are untouched.

**How the two sizes of a window reach the adapter.** `RawStreamTest` builds the production wiring with its own
`RawStream.Policy` (7-byte windows) and asserts the chunks of a download, and by ruling 4 the pin carries the size.
So the store that the wiring gives `RawStream` must be built with the wiring's policy: `PostgresArchive`'s primary
constructor takes it as a fourth parameter, which the wiring's graph supplies; the two constructors that existed
remain, with production's sizes, and no construction site of the tests changes (128 of them). The worker's archive is
given the graph's policy too.

### 18.3 In memory

`DummyArchive.raws(windowBytes)` is the port over the archive's state, each call one hold of the monitor: the
judgement in a reading unit of the archive's account units, then the visibility, the revision and the bytes.
Strict: it refuses a window that is not within its file, a window larger than its pin's size, a pin that this store
did not answer, a file the revision lacks and a pinned revision that is no longer there as it was pinned. `raw`
gained the raw read bound; no existing in-memory case answered otherwise (the fast lane at `3948620c5`).

### 18.4 The callers

`Application` names the port (`rawArchive: RawStore`), and the wiring makes the `RawStore` from the archive.
`RawStream(store,auth,logger,policy)` keeps HTTP, the ranges, the permits, the back-pressure between windows and its
log line; it has no `java.sql` and no SQL text; its windows are of the pin's size. No second constructor takes a
`Database`: the four sites of the test sources that build a `RawStream` lose that argument and nothing else, in a
commit of their own that lists each line (`f0e254afc`; ruling 3, the owner's decision Q394, class C):
`MessageContextHttpTest.scala:26`, `BrowserWebSocketTest.scala:98`, `VersionedSearchTest.scala:45`,
`StoreFailureHttpTest.scala:91`. No other line of an existing case changed.

### 18.5 The contract

`RawStoreContract` (`RawStoreTest.scala`), with `RawStoreDummyTest` (in the fast suites) and `RawStorePostgresTest`:
fourteen cases on each leg (eleven at the slice's first delivery, three more with the review, 18.11), registered with
the parts `Accounts` and `Raw` (`StorePart.Raw` is new;
`ContractStore.raws(windowBytes)` is the hook, which takes the size of a window because the cases need small ones on
both legs). Eight of the first eleven are the port's: windows of every size and order against `raw`'s bytes (one file of lines in each of
its revisions, several files, characters that a window cuts), with the manifest and the pin; a pinned file after an
append and after a replacement; the session and the visibility judged at every call (a sign-out, a disabling of the
reader and of the owner, a revoked sharing, a purge, while another session's and another source's reads go on); the
judgement before the visibility; `raw`'s visibility, and revisions and files that are not there; `raw` and a manifest
of the head while revisions arrive (`PostgresBehaviorTest`'s case of the raw read, which stays, here on both stores);
the raw read bound; a window that is not within its file, one above the pin's size, a pin of another store. Three are
`RawStream`'s over the port, without the routes (ruling 6): the headers and the chunks of a download, a range and the
manifest; a body that ends short of its length, with the stream's line; the permits. `RawStreamTest`'s four cases stay
whole and PostgreSQL's, with the routes.

### 18.6 PostgreSQL: the statement traces

Three, by the methods of the slices before (`trace/` in the evidence; the base is `4a03f15a3`).

**(a) The fixed scenarios of C2a and C2b** (`SessionTraceProbe`, `TokenTraceProbe`: a recording JDBC connection
factory writes every statement text and every transaction boundary of the scenario, no parameter). The sessions'
probe builds its `RawStream` on the recording database; on the slice its one construction line builds PostgreSQL's raw
store over that database and gives it to the stream (the diff is beside the trace), so the raw path is still
recorded. Base and slice: the sessions' scenario 1,665 lines, the tokens' 2,296 lines, each byte-identical (`cmp`).

**(b) The raw reads** (`RawTraceProbe`, this slice's; the same recording, with every isolation level that is set).
One fixed scenario of 31 steps on a source of each layout: `GetRaw` of the head and of a given revision, above
the bound, and its four refusals; the manifests of both layouts and their refusals; a download of each layout over
three windows; a range of each; every refusal of a pin; and a download whose second window is refused, after a
sign-out, a disabling and a purge. The two variants of the probe differ in the construction of the objects under trace
and in nothing else (two lines). Twice on each tree: the four files, 608 lines and 48 transactions each, are
byte-identical. What a call sends, as the trace shows it: `GetRaw` is one repeatable-read transaction with the
visibility, the head when no revision is given, the revision's resolution, for a legacy revision the sum of its
files' sizes, and the files; above the bound nothing follows the size. A manifest and a pin are one repeatable-read
transaction: the judgement's four statements (the imperative accounts, the session by its digest, the account's user
row, the projection row's login), the visibility, the head when none is given, the resolution, the files'
description. A window is one more: the judgement's four, the visibility, the resolution, then the cut (for an epoch
revision after the two `SET LOCAL` of the key's order). A session that has ended ends its transaction at the
judgement's second statement, which finds no session, with a rollback, whatever the id.

**(c) The complete PostgreSQL runner under `log_statement=all`** (the method and the scripts of slice C3a's trace,
copied: every cluster of the 16 groups logs every statement, a group's log is reduced to its units). Two runs of the
base and two of the slice's tree at `a14aeffe2` without its new suite, so that both trees define the same suites and
cases. No statement text is new: the runs sent 4,210, 4,208, 4,210 and 4,209
distinct texts (base, base, slice, slice); no run of the slice sent a text that no run of the base sent, and each sent
every text that both runs of the base sent. The slice's first run sent the texts of the base's first run exactly; its
second lacks one of them, a search cursor of the search rules' group that the base's first run executed once and the
base's own second run lacks too. One run of each tree had cases fail by time under a load that arrived after the
gate (a semantic search's `unavailable` on the base; two cases of the search rules at their 30 s on the slice): they
were reported with the monitor's lines and not run again, and their statements are compared as they are
(`trace/comparison.txt`, which also shows that the polls of a fixture, whose numbers differ most, do not follow the
tree).

### 18.7 Mutations

Eight, each applied alone to PostgreSQL's adapter and to the in-memory store at once, run against the contract's two
legs and `RawStreamTest` on an owned cluster, and taken back (`mutations/` in the evidence: the diff, the output and
the cases that failed; `summary.txt`). Each fails the same named cases on both legs.

| Mutation | Cases of the contract that fail, on each leg |
|---|---|
| A window without the judgement | 3: the session and the visibility judged at every call; the judgement before the visibility; the body that ends short |
| A window without the visibility | the same 3 (`RawStreamTest` does not notice: its window after a purge is still refused `not-found`) |
| A window one byte short | 8: every case that reads a window |
| A window of the head, not of the pinned revision | 1: a pinned file after an append and a replacement (`RawStreamTest` has no replacement, and does not notice) |
| A window of another file | 3: the windows against `raw`'s bytes; a window within its file; the download's chunks |
| A manifest of the head for a given revision | 4: the windows with their manifests; the pinned file; what is not there; the download's manifests |
| `raw` without its bound | 1: the raw read bound |
| The judgement after the visibility | 3: the session and the visibility judged at every call; the judgement before the visibility; the body that ends short |

**The window's re-check of the pinned revision** (`RevisionContent.resolve(…).contains(pinned.content)`,
`RawStream.scala:77` before the slice). Without it no case fails, on either leg or in `RawStreamTest` (the ninth
run). No path through a port changes one revision of a source that stays readable: a purge is refused by the
visibility before the re-check is reached. No case was invented for it, and the check stays.

### 18.8 Where the documents and the code differ

- **The inventory's row** ("`manifest`, `pin`, `window(from,until)`: each checks the reader's live session, the
  visibility and the revision in the same snapshot as the bytes") should gain three things. `raw`, `GetRaw`'s read,
  is a member of the port: it judges no session and is held to the raw read bound. The session's check is the
  caller's judgement, which the store runs first in the read's unit. And "the same snapshot as the bytes" is one
  state for the right, the head, the revision and its files' description, with the bytes read at or after that state,
  because a revision's files never change: PostgreSQL reads them in the snapshot, and a store whose one answer is
  bounded reads them in steps.
- **The ClickHouse design's 2.4, "Raw stream"** should say that the size of a window is the store's: the pin states
  it, and `RawStream` asks windows of the pin's size, so that store states a size under its engine's bound for an
  answer and needs no "four thirds of `RawStream`'s 4 MiB". It cites `RawStream.scala:143-151` and `:87` for
  PostgreSQL's cut and for the size: the cut is `PostgresRawStore.epochWindow` now, and the two sizes are
  `RawStream.Policy`'s, read by PostgreSQL's adapter. `raw` belongs to the same port: above an engine's bound for an
  answer that store reads a revision in several steps after the read's state, which the port's sentence allows, and
  the raw read bound still refuses before a byte is read. Its A6 names "`RawStreamTest` as contracts": that is
  `RawStoreContract`, whose cases need `StorePart.Accounts` and `StorePart.Raw`.
- **The slice's brief** supposed `PostgresRawStore(db,archive)` and a hook `def raws: RawStore`. As built the adapter
  also takes the configuration (the raw read bound) and the policy (the two sizes), and the hook takes the size of a
  window. It supposed the one member of `Auth` with the callers: the contract needs it to hand a judgement over, so it
  came with the contract.

### 18.9 Found, and not changed; what slice A6 takes over

- `RawStream.Policy` holds two sizes that are costs of PostgreSQL's store and one number that is the stream's
  (`maxStreams`). The stream reads the third alone; the type stays as it is because `RawStreamTest` constructs it.
- A window that is not within its file is `internal` (a `500` on a route). For a legacy revision whose `until` lies
  beyond the file and within 2^31-1 that is so only after its statement ran: the check is on the statement's result.
  One that ends beyond 2^31-1 is refused before the statement, since the review (18.11). `RawStream` asks no such
  window.
- At the port a manifest of a revision below 1 is `not-found` where `raw` is `invalid`; the route refuses such a path
  before the store is asked.
- `PostgresBehaviorTest`'s case of the raw read keeps its line "PostgreSQL-only: the raw read (slice F6)"; its content
  is in the contract on both stores now.
- **A6**: `RawStore` on ClickHouse (`ClickHouseAdapter.raws` is `later("RawStore","A6")`): a size of a window of its
  own; `raw` in steps; the hook `ContractStore.raw`, which that adapter answers by a read of its own, becomes the
  port's; `StorePart.Raw` joins its parts, and the contract's third leg also needs the accounts (A5).

### 18.10 Evidence and verification

Under `.local/storage-ports/evidence/chronicle-raw-store/` (untracked; `verification.txt` is its index): the runs of
the lanes, the three traces with their probes and scripts, the mutations.

**Verification**, on the slice's final commit: Chronicle's three lanes (`test-fast.sh`, `test-postgres.sh`,
`test-clickhouse.sh`) and `scripts/verify chronicle`. Their figures are in the evidence index and in the slice's
report. On the code-complete tree before it (`8e84be80f`): the PostgreSQL lane 237 suites and 2,549 cases where the
base has 235 and 2,527 (the contract's two legs of eleven cases), and the ClickHouse lane 46 suites and 460 cases as
the base, none failed; the README's tables are made from those two runs, and the fast lane has 82 suites where the
base has 81.

### 18.11 Follow-up of the review (2026-12-04)

Seven findings of the second reviewer on `0179e1dee`, each ruled by the integrator (`rulings/f6b.md` in the evidence
root) and each a commit; and one advisory of the first reviewer.

| Finding | What was wrong | What was built |
|---|---|---|
| `foreign-pin` | each store accepted the pin of another store over the same state (PostgreSQL: any adapter's; in memory: any `raws` of the archive), and served it after the judgement had run | a pin keeps the store that answered it, and any other pin is refused before the unit. The contract takes a genuine pin from a second store with another size of a window and asserts the refusal both ways, the judgement not run (`c455a1cfc`) |
| `writable-judgement-view` | PostgreSQL's judgement ran on the unit of the read's transaction, which may write under the narrower type: a judgement could write and the read committed it | the judgement gets the view of a unit that only reads, on the same connection (`PostgresAccountUnits.reading`); its statements, their order and the isolation are as they were. A case in which the judgement tests its view (`40619f3b5`) |
| `legacy-offset-overflow` | a legacy window that began at 2^31-1 or beyond passed the check and failed in the cut's cast: a failure of the store where the port says `internal` | the check holds the window's end to 2^31-1, before the statement; the cut's SQL is untouched. Only the stream calls `window`, a client's range is clamped to the file before any window is asked, and a legacy file is below 1 GiB: no request can ask such a window, and before the slice the same call would have failed in the cast. Three such windows in the contract's case (`84f081c12`) |
| `memory-raw-nested-unit` | the in-memory `raw` took the reentrant monitor alone: begun inside an open unit it answered from that unit's unfinished rows | a reading unit of the archive's account units, refused inside an open unit. A case on both legs (`2f2230b44`) |
| `memory-bound-materialization` | the in-memory `raw` encodes a revision before the bound refuses it | no code, by ruling: one sentence in the implementation's comment (`7809efb58`) |
| `same-unit-contract-coverage` | no case would have failed had a store judged the session in a unit of its own before the read's | a case whose judgement, once it has accepted the session, begins a unit that disables the source's owner. PostgreSQL commits it beside the read, which still answers from its state, and the reads after it are refused; the in-memory store refuses it as a unit inside a unit (`bb82042c9`). What the in-memory form leaves unheld: it shows that the judgement runs inside a unit of the store, not that the unit is the read's. An in-memory store that judged in one unit and read in the next would pass every case of that leg (the evidence's mutation 14, which PostgreSQL's leg fails); no deterministic in-memory form was found for it |
| `pin-size-contract-coverage` | the contract's stream had the store's size of a window in its own policy | the stream's policy names other sizes; the chunks are asserted of the pin's (`0a7a2b710`) |

The first reviewer's advisory on the sentences: the sentence of an inconsistent revision speaks of a window alone
(`8a33f2c66`): `raw` of an epoch revision whose segments do not join answers what its statement joins. Two more
advisories are not built, and are for the slice that builds this port on ClickHouse: no case reads a manifest, a pin
or a window of a source whose owner's indexing is off or whose revision is published; and no case holds PostgreSQL's
choice of a pin's size by the revision's layout (the contract's hook and `RawStreamTest` give both layouts one size).

The contract has fourteen cases on each leg. The statement traces were made again on the round's head, and the new
guards have their mutations (the evidence index).

## 19. Chronicle's search on a third store, first part (slice A4b-1, 2026-12-04)

Branch `agent/chronicle-clickhouse-search`, base `6081211b2`; evidence
`.local/storage-ports/evidence/chronicle-clickhouse-search/`. The design's slice A4b
(`20261201-1717-chronicle-clickhouse-design.md`, section 7) is cut in two. This is the first part: the rows a
published generation contributes to search, the lexical rule `words` and its column, the port `SearchIndex` under a
`SessionScope`, and the published tags in the expression hints. The port `ArchiveIndex` (`browse`, `sourceSearch`,
`producerSessions`, `ranking`) and what `ch.srcby` holds beyond today are the second part, A4b-2, and are not touched.
**No statement of PostgreSQL is changed, and no contract case's body, name, assertion or bound.** (No line of code
of a source that PostgreSQL shares changed: `Search.scala` gained comments, `SearchWords.scala` is new and
PostgreSQL does not use it. Five cases of the ClickHouse storage alone that pin what the adapter writes or sends
follow the new rows, in a commit of their own: 19.6.)

### 19.1 The sentences of `SearchIndex` (the design's S2-PC2, for this port alone)

The design planned a slice S2-PC2 that restates the ports of F5, F6 and F8 for a second store; it was never made.
This slice does it for `SearchIndex` only (`Search.scala`, the trait's Scaladoc), before any code: comments, no
statement and no case. The rule is this file's: a sentence may become weaker than PostgreSQL gives and never
stronger. "Memory": `MemorySearch`; "PG": `PostgresSearch`; "here": the storage on ClickHouse as this slice builds
it.

| Where | Before | Now | Read in the three stores |
|---|---|---|---|
| ''What a backend defines'' | "which pieces a non-empty text matches (the lexical query language) and every score. So two backends may answer one text with different sessions in a different order" | ''What the port fixes, and what a backend defines'': the port's are the identities (a session's and a piece's id, a generation and its revision, a tag as stored), the limits (`SearchPolicy`, `TagSearchPolicy`, `SessionScopePolicy`), the stored data a read returns, and the rules in the port's own terms (corpus, filters and times, scope, the tag catalog's match and order, the order of facet values, the order of hits given their scores, the charges); a backend's own are the lexical language and every score. No value of the port carries a backend's ranking from one read to the next: a page of `search` is an offset into the order of the backend that answers, in that read's state; the cursor of `tags` is a tag, which every backend reads alike | All three page `search` by `offset` and `tags` by the last tag. Q254's "a cursor of another backend is refused, never read" has nothing to refuse in this port: its only cursor is a value of the port. The cursors that name a ranking are `ArchiveIndex`'s (`ArchiveRanking`): A4b-2 |
| `search`, a semantic leg | "a backend that cannot give a leg its nearest pieces fails `unavailable` and returns no partial window" | the same, and: "A backend whose leg is exact (it compares every piece of the filtered corpus with the vector) is complete by construction and never fails so" | Memory: exact. PG: the vector index, then the second pass or `unavailable`. Here: exact, no vector index (Q261) |
| `search`, under a scope | "its window is the nearest pieces of the scope's sessions, each compared exactly, and no read is refused for a leg that could not reach them" | the same, and: the comparison is linear in the scope's pieces; a store may end it at the read's statement deadline, and the read then fails and returns no partial window (`unavailable` on PostgreSQL; `DeadlineExceeded` on a store that classifies the ended statement as its own failure) | PG: `SemanticLeg.scoped` answers its cancelled statement `unavailable`, which the old sentence did not say. Memory has no deadline. Here: an admitted read's statement is ended after 5 s and the read fails `DeadlineExceeded`, `ReadBudget`'s class |
| `search`, a hit | "A hit is the session as its published view shows it" | the same, and: the view is selected as a session read selects a view it is given, so what that read refuses of it fails the search that would return the hit (`indexed-view-retired`, `unavailable`), and a page without that hit is answered | Memory: `readable` of each hit of the page. PG: `archive.selectView` of each reference of the page. The contract case "a published leftover in an old format…" already asserted it |
| `facets` (and `tags`, which "fails `unavailable` as `facets` does") | "Fails `unavailable` while a publication of the reader's corpus is not in the current passage format" | the same, "whatever `f` and `scope` leave of the corpus; a publication that an explicit rebuild retired does not count for this" | Memory: `requireCurrent` over the whole corpus, `retired || current`. PG: `PassageStorage.requireCurrentPublications`, `NOT g.retired` |

**Found while restating, and not changed** (each is a sentence that holds of all three as it stands, or a
difference that the port allows):

- The order of a read's refusals is the port's and is kept here as the two stores keep it: `facets`: the corpus's
  `unavailable`, then a malformed scope, then a malformed filter, then the scope's bound; `tags`: the query, the
  filter and the scope are validated first, then the corpus's `unavailable`, then the bound; `search`: the page and
  the text's length, then for a semantic leg `unauthorized` and `unavailable`, then scope and filter, then the
  bound, then the vector.
- "Charged before delivery" (`ReadBudget`) is kept by each store in its own way for the rows of `facets` and of a
  tag page, which are aggregates and no stored rows: PostgreSQL measures them by a statement and selects them by a
  second; the in-memory index and this storage measure the at most 300, or 100, values in the process, after the
  statement that aggregated them and before the port returns one.

### 19.2 What was built

- **The rows of a published generation** (`ChronicleKinds`, `ChronicleSearchRows.scala`; the layout number is 6).
  The record of a part of pieces counts the tags of the pieces the part *adds* (the ordinals above the last one a
  recorded part of the run added: a repeat's copies lie at or below it) as the staged generation's change of its
  lineage's counts, `ch.gcount`; for a version less the tags of the parent's pieces at those ordinals, read by one
  statement in the record's unit. The switch folds the changes into the lineage's counts, `ch.ltag` (a count that
  reaches 0 is deleted), deletes them, and writes what a search reads of the source, also for a generation without
  pieces: the scope row `ch.pub` and the tags' row `ch.pubtag` (`PublishedRows.publish`). Discarded embedding
  parts, a deleted staged generation and a replaced lineage lose their counts in the bounded units that remove
  their recorded parts or their vectors' names (`Publication.rewrite`, `Retiring.step`): a unit changes at most
  `StorageLimits.maintenanceRows` rows of both together.
- **The rule `words` and its column.** `chronicle.SearchWords` is the rule, stated once in main sources (the
  in-memory reference's `MemorySearch.Words`, moved as it was: the integrator's ruling 3). `ch_pieces.words` holds
  the words of a piece's document (its text, summary and tags), joined by single spaces: the engine's text index
  splits at ASCII characters that are no letter or digit, of which a word holds none, and lowers ASCII letters, of
  which a folded word holds no capital, so the index's tokens are the rule's words. A piece matches a text when the
  index holds every word of the text (`hasAllTokens`, in calls of at most 64 words); its score is the number of its
  stored words that are words of the text. Chronicle has no dependency on `shared/retrieval-clickhouse`.
- **`SearchIndex`** (`ChronicleSearch.scala`: `SearchStatements`, `SearchPorts`, mixed into `ClickHouseStorage`).
  `search` in three modes, `facets` and `tags`, each one unit that only reads and the port's last step. The corpus
  comes from `ch.pub` inside the statement that ranks, counts or lists, read once into arrays of the statement;
  the filter and the scope are predicates of that reading, before every limit and count. A semantic leg is an
  exact ordered scan of the vectors of the corpus's runs (Q261), under a scope too; a hybrid one adds the pieces
  that match the text best and fuses the two ranks by reciprocals of 60 plus the rank. A scope is resolved by one
  statement (`ch.srcby` by the keys of its session ids, `ch.producer` under the prefixes of its producers' ids), at
  most 1,001 rows, refused beyond 1,000 and never cut. A page's references, views and rows are charged in the
  port's order from stored costs before a revision's row or a chunk is fetched.
- **The hints' union** (`ChronicleHints.scala`). The archive's tag fields offer the published generations' tags
  beside the heads' own while the owner's indexing is on; the read is refused `unavailable` while a publication of
  the reader's corpus is not in a current format, and ends with the indexing epoch read again, as PostgreSQL's.
  The published tags are filtered by the prefix's fold, bounded and ordered by one statement of the server; the
  heads' own values stay evaluated in the process, as slice A4a left them for A4c. The heads' side is as A4a built it
  (`ChronicleHints.heads`, unchanged since this slice's base and the same for every field of the archive): in the
  process, until A4c (the integrator's ruling 10).

### 19.3 Where the design and the code differed

- **`ch.pub` holds more than the stages** (the design's 2.2: "the stages, with their ranges of ordinals"): also
  what a read asks of its whole corpus, so that no statement reads a generation's or a revision's row for a session
  that is no hit: the generation and its revision (a hit's view), the profile, whether the generation is in a
  current format and whether it is retired, the cost of the revision's description, and the published revision's
  filter values (project, branch, the microsecond of its start by `SearchPolicy.microsecond`). The switch takes
  them from the claim's snapshot, which is the published revision's stored envelope (`RevisionBinding`): it reads
  no revision's row. The runs are computed in the switch's unit by the join that every read of a generation uses
  (`Generations.runs`), over the unit's own segments.
- **`ch.pubtag` is new.** The design read tags, facets and hints "over `ch.srcby`, `ch.gtag`, `ch.ltag` … under
  owner prefixes" (5.3), but `ch.ltag` is keyed by lineage: a statement cannot select an owner's lineages by a
  prefix, and a row for each tag of each lineage is some fifty times the rows of an owner's sources. So the tags of
  what a source has published are one row under its owner: the generation's tag set and the metadata's tags that
  are not among it, each with its fold beside it (the tag catalog matches folds, and the server cannot compute the
  port's fold). It is a kind of its own, beside `ch.pub`, because a declared table reads every column of its rows:
  a search without a tag filter reads no tag.
- **`ch.ltag` and `ch.gcount` are keyed by a digest of the tag**, with the tag in `s1`: a tag is any text (a case's
  fixture stores one of 4,096 characters), a key is bounded.
- **`ch.gtag` is not written, and its declaration is removed**: PostgreSQL reads a generation's own tags for a
  generation without a version, and every generation of this store gets a version at its switch.
- **`ch.producer` is new**: the access path that the session-scope design asks of this store
  (`20261202-1955-chronicle-session-scoped-search.md`, 9), one row for each source under its owner and a digest of
  its producer's session id, put by the ingest that makes the source (its block: 11 rows and the header, 12 now;
  `ClickHouseIngestTest` counts the header too, 12 and 13).
- **The design's "tags … are put if absent, which a repeat cannot double"** was `ch.gtag`'s; what keeps a repeat
  from doubling a count here is the range a part adds, read at the unit's head.
- **A new bound**: a published generation's runs of pieces are at most `StorageLimits.lineageSegments` (16,384),
  refused `unit-too-large` (state `published-runs`) by the switch before it puts the scope row, as the switch's
  open segments are bounded. No bound was added for tags: a switch's block holds two row versions for each distinct
  tag of its generation's pieces (16 a passage at the most: `ProblemPassages.maximumTags`), and `ch.pubtag` grows
  with the tag set. (Corrected by the second author: this sentence said that "a generation of some 500,000 distinct
  tags would pass the engine's block", which is the block's bound of rows; its bound of bytes is met first, at
  some 131,000 to 206,000 distinct tags: 19.8.)

### 19.4 For A4b-2, A5 and the engine

- **A4b-2 (`ArchiveIndex`).** `ch.pub` and `ch.pubtag` serve it as they are: the published view of each of an
  owner's sources, the published revision's filter values, and the published generation's tags (the leading `n1`
  tags of `ch.pubtag`) for an archive row's tags. `ch.producer` is the access path of `producerSessions`: its rows
  hold the subagent id. `StorePart.Archive` is the part its cases wait for: every case of
  `SearchMaintenanceContract`, and `SearchIndexContract`'s case of the scope's bound. Nothing of `ch.srcby` was
  changed.
- **A5.** A purge deletes the source's `ch.pub`, `ch.pubtag` and `ch.producer` rows with its other rows, and its
  lineages' `ch.ltag` and its staged generations' `ch.gcount` in bounded units. An explicit rebuild's publication
  retires a generation through `PublishedRows.relabel`, which writes the generation's row and the scope row's flag
  in one unit. With groups, the statements take the prefixes of the owners a reader may read (one declared table of
  several prefixes, at most 128) and the rule of names chooses between the reader's own sources and the shared
  ones; today a reader reads its own, and the corpus of every owner is on while the configuration's indexing is.
- **The engine.** A declared table reads every column of every version under its prefix: a table that leaves out
  the body and the arrays a statement does not ask for (the follow-up that A1-2 left) would let `ch.pub` and
  `ch.pubtag` be one row again.

### 19.5 Two authors, and the evidence

The first author built items 0 to 6 of the slice in ten commits (`9010b744d` to `27fe0afe2`) and handed over at the
end of its context with the costs and the mutations in work and no lane run; 19.1 to 19.4 are its text. A second
author (slice A4b-1-2, from `94227fb92`) finished the mutations and the costs, established three things that the
first had marked as said nowhere (19.8), wrote 19.5 and what follows, and verified and delivered the whole. The
integrator's rulings on what the first author decided where the brief was silent are
`.local/storage-ports/rulings/a4b-1.md`.

Evidence, under `.local/storage-ports/evidence/chronicle-clickhouse-search/` (the first author's at its top, the
second's under `round-2/`):

| What | Where |
|---|---|
| The rule moved to main sources as it was: the fast lane's 81 suites and 953 cases the same before and after | `words-move/` |
| The 43 registrations by part: the lists of cases of the in-memory and the PostgreSQL legs equal before and after | `registrations/` |
| `SearchIndexContract` on the leg: 26 of its 38 registrations run and pass | `runs/search-2.txt` |
| The nine suites that the new rows touch; the pins | `runs/affected-1.txt`, `runs/pins-1.txt` |
| `ClickHouseSearchTest`, 7 cases; `ClickHouseSearchCostsTest`, 2 cases, with the figures of the README (begun on a quiet host, load 42 to 44) | `round-2/runs/own-2.log`; `round-2/runs/costs-2.log`, `.txt`, `.log.gate` |
| The mutations | `round-2/mutations/summary.txt`, each with its diff, its log and its failing cases beside it |
| `java.lang.String.toLowerCase` against the port's fold on the JDK of the build | `round-2/fold/Lower.java` |
| The lanes and the Nix check, run on the commit that holds this section | `round-2/lanes/`; their figures are in the delivery report and in the README's "Tests." |

### 19.6 The pinned costs, old and new

No contract case pins a cost. Five cases of the ClickHouse storage alone pin what the adapter writes or sends, and
follow the search's rows (commit `56a0e7542`, whose message has each list in full):

| Case | Before | Now |
|---|---|---|
| `ClickHouseKindsTest`, "every kind of the design is declared once…" | 50 kinds | 51: `ch.gtag` gone, `ch.pubtag` and `ch.producer` new |
| `ClickHouseIngestTest`, "a source's first revision is one block…" and "two engines on one database…" | a block of 12 rows with its header | 13: `ch.producer` |
| `ClickHousePublicationTest`, "the maintenance deletes in bounded units…" | the units after the sweep's change the staged generation's parts and the entry | its parts, its changes of tag counts and the entry |
| `ClickHousePublicationCostsTest`, "what a publication costs…" | 25 statements; blocks of 1, 5, 2 and 12 row versions | 28: the record of the part of pieces reads the staged counts of its tags (one statement), the switch asks the runs of pieces (a statement of the storage's and `floor`); blocks of 1, 5, 6 and 22 (four tags: 14 and two a tag) |
| `ClickHousePublicationCostsTest`, "what an incremental version, a retirement and a sweep cost…" | the version's switch 7 statements; the unit of a part of its pieces 5 | 10: a range of the lineage's counts, the runs of pieces and `floor`; the part's unit 8: the tags of the parent's pieces by a statement of the storage's, `floor`, the staged counts. A retirement's unit is 7 as before: the source's row now comes in one statement with a range of the replaced lineage's counts |
| `ClickHousePublicationCostsTest`, "a large generation…" (10 000 pieces) | 322 statements, no block above 12 rows | 356, no block above 30 (eight tags) |

New pins, `ClickHouseSearchCostsTest`: a search with hits 9 statements in each mode (opening read; the reader's row
and the indexing epoch; the ranking statement; `floor`; the page's sources; the revisions; the chunks of the hits;
`floor`; the last step's opening read), 5 without a hit, 11 under a scope; facets and a tag page 5, facets under a
scope 7, facets with a malformed filter 4 and the refusal; the hints' published tags one statement after the
reader's row. **The engine's own** among them, which follow a change of the engine's protocol: the opening read of
each unit and `floor` after each statement of the storage's own (4 of a search's 9, 3 of the 5 of facets and of a tag
page); in the publication's lists also the block, its read-back, the engine's row where a unit records a stage, and
the clock before a staging call. The first case of the costs suite passed as the first author wrote it: no pin of
the search was changed by the second author. The times and the rows the server read, at 2 000 and 8 000 pieces of an
owner, are in the README ("The reads of the search index at two sizes of an owner"), with the figures for the
design's Q-C6 to Q-C8, which are the owner's to decide.

### 19.7 Mutations

Sixteen, each applied alone to the main sources and reverted; each fails a named case on the leg, by an assertion
and none by time. `SearchIndexClickHouseTest` is the contract's leg, `ClickHouseSearchTest` the store's own suite.

| Mutation | Fails |
|---|---|
| m01 the tags are counted of every piece a part stages, a repeat's copies too | `ClickHouseSearchTest`, "the tag counts of a lineage are of the pieces its published generation holds…" (545 for 540 after a repeated part) |
| m02 a switch writes no scope row | 23 cases of `SearchIndexClickHouseTest` |
| m03 a scope is applied to the page, after the statement ranked, counted and cut | 3 cases of `SearchIndexClickHouseTest`, "a scope confines search of every mode…" among them |
| m04 a version's part does not take off the tags of the parent's pieces it replaces | `ClickHouseSearchTest`, "a version of a lineage leaves the tag counts of the pieces it holds…" |
| m05 discarded embedding parts leave the staged counts of their pieces | `ClickHouseSearchTest`, "the tag counts of a lineage…" |
| m06 a version's switch folds its changes without reading its lineage's counts | `ClickHouseSearchTest`, "a version of a lineage…" |
| m07 the lexical score counts the distinct words a piece shares with the text | `ClickHouseSearchTest`, "the lexical rule of the store is the port's reference of it…" |
| m08 a piece's words are cut from `toLowerCase` of its text, not from the port's fold | the same case, at the text U+0391 U+0031 U+03A3 |
| m09 the tags' row holds the generation's tags alone | 12 cases of `SearchIndexClickHouseTest` |
| m10 a session without a start passes an upper time bound | `SearchIndexClickHouseTest`, "filters narrow the corpus before counting…" |
| m11 a scope over the bound is cut to its first 1,000 sessions | `ClickHouseSearchTest`, "a scope names at most 1,000 sessions of the reader…" |
| m12 a hit of a retired generation is returned | `SearchIndexClickHouseTest`, "a published leftover in an old format…" |
| m13 facets and the tag catalog answer a corpus with a publication that is not in a current format | the same case |
| m14 among a session's pieces of the best score the one of the highest ordinal represents it | `ClickHouseSearchTest`, "the lexical rule of the store…" |
| m15 the archive's tag hints offer the heads' own tags alone | `ExpressionHintsClickHouseTest`, "…Archive uses authorized live HEAD metadata plus the published tag union…" |
| m16 a retirement leaves the tag counts of the lineage that a root replaced | `ClickHouseSearchTest`, "a root that replaces a lineage leaves the replaced lineage's tag counts to its retirement…" |

Two of the first author's fifteen had failed no case, and each showed a hole in a case, not in the product. m01:
the fixture's steps never staged a repeat's copies in one part with pieces the part adds; the first author rewrote
the case over steps of nine pieces (a part is cut at 500 rows, inside a step), and the second ran the mutation
again. m08: for every text of the case's alphabet Java's lower-casing and the port's fold gave the same words. They
differ where the rule of a final sigma does: Java (25.0.5) looks back and forward within a word, past digits, and
takes a modifier letter for a cased one; the fold passes only case-ignorable characters. The alphabet gained three
words that tell them apart (alpha, 1, capital sigma; alpha, capital sigma, 1, alpha; alpha, capital sigma, U+02B0),
whose folds `TextFoldCorpus` pins; m07 and m14, which fail the same case, were run again on the new alphabet.

### 19.8 Three things the first author left unsaid (the integrator's rulings 4 and 5)

**What bounds a generation's tags, and which bound of the engine they meet first.** This store has no bound of its
own on them (ruling 4), and none is built. Before they reach the store: a model's annotation gives a passage at
most 16 tags, each once and of 1 to 64 scalar values, so of at most 256 bytes (`ProblemPassages.maximumTags` and
`tagScalars`, `ProblemPassages.scala:25-26`, held at `:479-484`); the publication's validation holds every passage
that closes to the same bounds (`ProblemsPublication.scala:122-123`), and a piece carries its passage's tags; an
ingest's validation gives a revision's metadata at most 32 tags of 128 UTF-16 units (`UploadValidation.scala:44`).
Nothing bounds how many passages a generation has but its revision's size, so nothing bounds the number of its
distinct tags. In the store a tag of the generation is a row version in the record of the part that changes its
count (at most 16 times 500 a part, some 7 MB by the engine's measure: no bound is near), and at the switch two row
versions (its staged change deleted, its count of the lineage put) and a member of the tags' row with its fold. By
the engine's measure of a block (`Rows.measure`: 512 bytes and its text for a row version, 16 bytes more for an
item of an array) a tag of b bytes costs the switch's block 1,274 + 3b bytes, and a block holds 268,402,943
(`UnitLimits.MaxBytes`): **the bytes of the switch's block are the first bound**, at some 206,000 distinct tags of
8 bytes or 131,000 of 256, a generation of 8,200 to 12,900 passages whose tags all differ. The block's bound of rows
would take 524,000, and the tags' row as it travels (a JSON object of 512 MiB) far more; no read brings a tags' row
into the process (the statements of the search unfold it on the server and answer a page), so the bound of an answer
is not met. **The failure** is the engine's `unit-too-large`, which `Failures.ofStore` passes on as it is raised and
`chronicle.StorageFailure.classOf` answers `UnitTooLarge`: raised where the unit's block is measured
(the engine's `Units.scala:1308-1309`), before anything of it is sent, so nothing of the switch exists, the parts stay recorded
with their changes of the counts, and the switch made again fails again. The port names "the generation's tags"
among what a store that bounds a unit has to keep within its bounds (`Core.scala:404-406`); this store does not yet
(19.9). A case holds the failure and what it leaves under a block of 300,000 bytes: `ClickHouseSearchTest`, "a
generation's tags are bounded by a block of the engine, at its switch…". Not measured: a switch of that many tags
at production's bound (its unit also reads the staged changes in pages of 1,000 rows, 130 to 200 statements, inside
the 60 seconds of a unit).

**Which production path removes a replaced lineage's tag counts.** The contracts' publication hook removes them
itself: `ClickHouseAdapter.storePublication` deletes the `ch.ltag` rows of the lineage that the source had published
(`ClickHouseAdapter.scala:542`), because it writes a publication's rows directly and leaves no entry for a
retirement. So no contract case shows what production does. Production: a root's switch that replaces a lineage puts
an entry `lineage` for it in its own unit (`ChroniclePublication.scala:276`); the worker calls `retire` of its claim
after the switch (`Models.scala:576`; `PublicationPorts.retire`, `ChroniclePublication.scala:497`), and where a
worker stopped between the two, the maintenance's pass calls `retire` (`EpochMaintenance.scala:15`,
`ClickHouseMaintenance.retire`). Both complete the entry by `Retiring.step` (`ChronicleMaintenance.scala:51-75`),
which in units of at most `StorageLimits.maintenanceRows` rows takes the names of the lineage's vectors' stages
away and deletes its counts (`:63-70`), and deletes the entry in the last one; a lineage whose version is published
again loses neither. The case is `ClickHouseSearchTest`, "a root that replaces a lineage leaves the replaced
lineage's tag counts to its retirement…": two sources each published twice as roots through `publishProblems`,
under a bound of 2; `retire` of the claim for one and the maintenance's `retire` for the other each take three units
of two changes and leave none of the replaced lineage's four counts, while the published lineages' counts and every
answer of search, facets and the tag catalog stay. Mutation m16 (the step leaves the counts) fails it. A purge is
the other path that must remove them, with the source's other rows: slice A5 (19.9).

**How the fixture counts search rows; `document`; the query vector.**
`ContractStore.searchRows` on this store (`ClickHouseAdapter.scala:580-583`): `entries` is the sum of the lengths of
the runs of every scope row, which is the pieces that the published generations hold, because this store keeps no
search entry beside a piece (its publication has no last phase); `tags` is the number of `ch.ltag` rows, of every
lineage, a replaced one's until its retirement. Only `SearchMaintenanceContract` reads the count, and none of its
cases runs here yet (19.9). **`document` moved with `Words`**: ruling 3 of the brief let `MemorySearch.Words` move
to main sources; the first author moved the definition of a piece's document with it (`SearchWords.document`,
`SearchWords.scala:17`: the text, the summary and the tags, joined by spaces), because the store's column is the
words of that document (`Generations.words`, `ChronicleGenerations.scala:162`) and one definition must serve the
reference and the store; `MemorySearch.document` and `MemorySearch.Words` remain as names of the moved code, and
the fast lane's cases are the same before and after (19.5). **The query vector** travels as the text of one
parameter of the statement, of the type `Array(Float32)`: each number narrowed to a float and written by
`java.lang.Float.toString`, the shortest decimal that reads back as that float (`ChronicleSearch.scala:167`;
`SearchPolicy.vector` has refused a number that is not finite as a float, and a vector of zeros). A number takes at
most 18 bytes of the request's line, so the 4,000 dimensions that a configuration may have at the most are 72 KB of
the 131,072 bytes a field's value may be. The statement widens the parameter and the stored vectors alike to
`Float64` (`:143`, `:168`), so the distance is computed in doubles between the floats that the store holds and the
floats of the query.

### 19.9 What is left, and for which slice

- **A4b-2, the archive index** (`ArchiveIndex`: `browse`, `sourceSearch`, `producerSessions`, the rankings) **and
  the leg of `SearchMaintenanceContract`.** Its five registrations wait for `StorePart.Archive`: every case reads
  the archive index. Three of them stand behind `StoreAdapter.lastPhase` (ruling 1) and are cases of the in-memory
  and the PostgreSQL legs alone: "a maintenance pass changes no answer of search, facets, the tag catalog, the
  archive or a source search, whatever it removes…", "the worker's retirement after its switch changes no answer of
  the indexes either, and leaves nothing of its source for the maintenance…" and "a purge takes a session's hits,
  tags and archive row from every reader at once, and the store keeps nothing of it for search…". Each asserts
  search entries of what is not published, or stops a publication in its search entries, which a store without that
  phase does not have. What they hold of such a store is A4b-2's to show by cases of the store's own (the purge's:
  A5's). This slice's own cases already hold, for `SearchIndex`'s reads alone: that a retirement by either path
  changes no answer and leaves nothing of the replaced lineage's counts (19.8), and that a staged generation's
  changes of the counts go with its parts (`ClickHousePublicationTest`, "the maintenance deletes in bounded
  units…"). `SearchIndexContract`'s case of the scope's bound waits for Accounts and Archive;
  `ClickHouseSearchTest` holds the bound until then.
- **A5, the account plane.** The purge of the new rows: a source's `ch.pub`, `ch.pubtag` and `ch.producer`, its
  lineages' `ch.ltag` and its staged generations' `ch.gcount`, in bounded units. Sharing (the statements take the
  owners' prefixes, at most 128 a table), an owner's indexing choice, and an explicit rebuild's retirement through
  `PublishedRows.relabel`. Eleven registrations of `SearchIndexContract` wait for Accounts.
- **The tags' bound** (ruling 4): a bound of the store's own on a generation's distinct tags, refused with a state
  of its own before the fold, or a fold in several units. Until then a generation beyond the block's bytes cannot
  be published and its job fails at every switch (19.8).
- **A4c, the hints over the heads.** For every field of the archive, the tag fields among them, the hints read the
  reader's every head into the process (`ChronicleHints.heads`, slice A4a's); to bound it the heads' tags have to be
  stored with their folds (19.12; ruling 10).
- **The owner's Q-C6 to Q-C8**, with the README's figures; and a measurement at a size where the pieces are many
  granules, which the two sizes measured are not.
- **No migration** from layout 5 is built or owed (ruling 2): no configuration selects this store, and a store of
  another layout is refused at its start.

### 19.10 Found, and not changed

- **A version's switch reads its lineage's whole tag set** (`TagCounts.fold`: a range of 1,000 rows a statement),
  though its parts changed few counts, because the tags' row is written whole from the folded set. It is a
  statement for each 1,000 distinct tags of the lineage, inside the switch's unit; with the tags' bound this is
  what a fold in several units would change.
- **The costs suite cannot show what a scope or a filter spares**: at 2,000 and 8,000 pieces every staged table is
  a granule or a few, and a statement under a scope of 10 sessions read as many rows as one without (4,710 and
  4,729). Its lexical read under a scope found a hit in one or two of five samples, so the statements it prints for
  that read are a read's without a hit (7; 11 with one, which its first case pins).
- **The hints' published tags are pinned by the first four statements of the read and the last**, not by the whole
  list, which the heads' pages lengthen.
- **The contracts' publication hook** (`storePublication`) leaves the replaced lineage's vectors named and puts no
  entry, where a root's switch puts one: it is a fixture's shortcut, and `SearchMaintenanceContract`'s cases, which
  count `retirements`, meet it in A4b-2.
- **Corrected, not left**: the README's row of an ingest said a block of 11 rows (12 with `ch.producer`); its
  paragraph on the bounds of a publication's units still said that a root's switch is 12 rows whatever it publishes;
  19.3 said that the block's rows bound the tags (19.8: its bytes do, at a third of that number); a printed label of
  the costs suite said "two words" of a text of one.

### 19.11 The lists of cases against the base, and the merge with the integration branch (2026-12-04)

Before the merge, on `3d8bda22b`: `Test/compile`; the fast lane, 81 suites and 953 cases; the PostgreSQL lane, 235
suites and 2,524 cases, each begun on a quiet host and passed. **The lists of cases of the in-memory and the
PostgreSQL legs are the base's**: the base's PostgreSQL lane, run once in a scratch worktree at `6081211b2`, has the
same 235 suites and 2,524 cases, name for name (the two lists are one file); `SearchIndexContract` has 44 cases on
each of the two legs and `SearchMaintenanceContract` 5, the three behind the last phase among them, at the base and
now; the fast lane's list is the one the first author took before the rule moved. Nothing is to be named
(`round-2/lists/`; neither lane clears `chronicle/target/test-reports`, so a lane's cases are cut from it by the
window of the lane: `round-2/lists/README.txt`).

Then the integration branch was merged once, at the integrator's word (`agent/storage-ports-2` at `a2be93dad`, the
merge `5286c190c`), without a conflict; git merged `chronicle/README.md`, `StoreAdapter.scala` and
`ClickHouseAdapter.scala`, which both sides had changed. The slice needs one thing of it: the contract case "T5
worker run" of `ClaimOrderLargeContract` waits for a worker's publication of a job of more than 100 windows, and
this slice's rows make a publication slower (19.6: a root of 10,000 pieces is 356 statements where it was 322); its
waits were two minutes each, of which the second took 84 to 108 s on this leg before the search's rows, and since
slice H14-4 each is the case's bound on this leg, 10 minutes. `Test/compile`, the fast lane, the ClickHouse lane and
the check `chronicle-clickhouse-jvm` are run on the commit that holds this section; the PostgreSQL lane was run
again on it too, for the README's tables (235 suites, 2,527 cases: three more than before the merge, the merge's own).
Their figures, and that case's time, are in the delivery report (`round-2/lanes/final/` and `final-2/`).

### 19.12 After the first review of `c0cd06fd0` (2026-12-04; the integrator's rulings 7 to 9)

Built, each with a case that failed first on the unchanged source (`round-3/runs/fails-first.log`) and a mutation
(`round-3/mutations/`):

- **A page of the tag catalog after a tag under a lower bound of the start** (`9ec4a8f84`). The cursor and the
  filter's bound were one parameter of the statement, `after`: the engine refused the second page ("duplicate
  parameter"). The cursor is `after_tag`. Case: `ClickHouseSearchTest`, "the tag catalog pages under a filter's lower
  bound of the start…"; mutation m17.
- **A scope is bounded for an enabled reader whose indexing is off** (`25294c9c5`). `search`, `facets` and `tags`
  answered a reader without a corpus before they resolved its scope, so 1,001 sessions under one producer's id were
  answered nothing where the port, the in-memory reference and PostgreSQL refuse `invalid`. They resolve and bound
  it now and then answer the empty corpus; 19.1's sentence of the scope holds of this store there too. Case:
  `ClickHouseSearchTest`, "a scope is bounded for an enabled reader whose indexing is off…"; mutations m18, m19.
- **"Publications in that queue"** (`b2f66e805`, text: ruling 7): every figure is of one named run with the rows of
  the search (tree `56a0e7542`, the engine of the base, load 69 to 74). The two comparisons that it still carried,
  with runs that the kept evidence does not name (the earlier engine's figures; the renewals alone), were removed
  after the second review (ruling 11): the paragraph quotes that one run and the design's assumption, and nothing
  else.

**Not built, and why** (ruling 8: its correction crosses a limit): *the archive's tag hints materialize every head*.
It is true of the code: for `Tag` and `Tags` of the archive, as for every other field of the archive since slice
A4a, `ClickHouseExpressionHints` reads the reader's every head and its revision's row into the process
(`ChronicleHints.scala:62-68`, called at `:99`) and folds, filters and orders their tags there (`:123-130`); this
slice bounded the published generations' tags alone, by a statement over rows that hold each tag's fold
(`ch.pubtag`). To bound the heads' tags on the server the server needs their folds, which it cannot compute (the
port's fold is `TextFold.fold`, not a function of the server: 19.3), so the heads' tags and folds would have to be
stored under the owner, by the ingest that switches a head. That is a stored row more in an ingest's block or a
wider `ch.srcby`: the existing cases that pin an ingest's block change their assertions
(`ClickHouseIngestTest.scala:112` and `:359`), which ruling 8 excludes, and `ch.srcby` is the archive index's row
(A4b-2). Until it is built the read's heap grows with the reader's sources for every field of the archive, the tag
fields among them: it goes to A4c, with the store's read budget (the integrator's ruling 10; 19.9).

Advisories taken as text: the reads by key of an admitted read are the engine's and are not ended after 5 seconds
(README, `SearchPorts`' Scaladoc); the README's paragraph of the layout says what 6 changed; 19.8's two lines moved
by the merge; 19.11 said that the PostgreSQL lane was not run after the merge, and it was. Left, and found true:
the scope row keeps whether its generation was in a current format when the row was written (`PubRow.Current`), so
after a release that no longer answers a stored format the rows written before it would still say current, where
the session reads decide by the running release's formats; no release has changed that list and nothing selects
this store, and a start of such a release would have to rewrite the flags (`PublishedRows.relabel`).


## 20. Manure on ClickHouse: the unit of `Metadata`, the fence and the accounts (slice S2-M2a, 2026-12-05)

The port `Metadata` on ClickHouse (the Manure design's row S2-M2) is cut in three parts by the integrator's ruling 1
of `rulings/s2-m2.md`: the unit in which every member runs (S2-M2a, this section), an artifact's rows (S2-M2b), and
the grants, the removals in parts, the values and edits and the contracts on the leg (S2-M2c). Nothing extends
`Metadata` before the last part, no member is stubbed in main code, and no configuration selects the store. Two
authors built this part: the first stopped at `1f770ace3`, which was reviewed as it stood (20.6), and the second
built that review's findings as the integrator ruled them, the accounts in the unit and the texts.

### 20.1 Rows and units

- **Rows.** No kind is added and the layout's number stays 1 (ruling 7). A unit that may write reads `manure.root` /
  `binding` and `receipt`, the fence's two rows. The unit of the binding of a serving storage writes, beside the
  binding and the mark of the start (17.1), two rows of the adapters that share the store, through the unit's view
  and in the unit's one block: `account.layout` / `version` (the account library's layout, `2`) and
  `retrieval.layout` / the index's namespace in base64 (the index's, `2`). The creator check reads `manure.listed`
  and nothing writes that kind yet. `StoreRefusal` gains one reason, `root-binding-changed` (ruling 10; the one case
  of `ClickHouseRootPortsSuite` that pins the closed set gained one element, by the owner's Q358).
- **The engine's entry** (`engine.writeHolding`, `shared/clickhouse-runtime`; ruling 2). A new entry beside
  `engine.write`, which is untouched with its queue, its ticket and its writer. It is `write` in what it guarantees
  and in every failure, and its units wait in the one queue with `write`'s. Its own: a caller cancelled while its
  unit waits, or while it arrived, withdraws it, as with `write`; a caller cancelled once its unit runs is held
  until the unit has been answered, at the instant at which a caller that was not cancelled would have had its
  answer (the block committed and read back, or at once where the work wrote nothing; the unit's failure;
  `outcome-unknown` at the unit's deadline for a commit in doubt, while the writer still resolves the slot). And its
  sentence on `work`, which may do the adapter's work that belongs inside the unit and enter an exclusion of the
  adapter's process that nothing holds while it waits for a writing unit of the engine. `engine.holding`
  (package-private, beside `waiting`) counts the callers that are held, for the suites.
- **The unit of work** (`ClickHouseUnits`). `transaction` is `engine.writeHolding` and `read` is `engine.read`. The
  work runs once, inside `root.run`; in a unit that may write the root is validated once more when the work has
  returned, before the block (also in a unit that wrote nothing). Every unit is submitted alone, so none is given
  back to be made again. `WritingUnit` and `ReadingUnit` are the storage's views of a unit: the store's own rows
  (`UnitRows`) and the accounts. `UnitRows` keeps what the unit read and wrote of the kinds that begin with
  `manure.`: a row is asked of the store once, several keys and ranges are one statement (`getAll`) in calls of 256
  keys, a range's rows are kept as the keys' are, whether the range was read with keys or by itself, and no further
  call is made for keys whose rows a range of the first call returned (20.6); a write and a deletion replace what
  the unit read, and where the rows of a call measure more than one call is answered (`AnswerTooLarge`) its ranges
  and then its keys are read one by one, no key whose row a range returned among them. A range itself is never
  answered from what the unit holds. A kind of another
  adapter is refused there as a broken invariant: those rows go through `view` and `writing`.
- **The fence** (`RootFence`, `RootAccepted`; the design's 5.2, the owner's Q301). What the start accepted: the
  receipt's row as the start's unit read it, and the binding's row as the start's work last saw it, read or adopted,
  where the work asked for the binding at all. Every unit that may write is judged: the two rows ride with its first
  read of the store's rows, in that statement; before another first use (a write, a deletion, a range, a statement
  of the storage's own, a view for an adapter, the accounts) they are read by a statement of their own; where the
  first read falls back to single reads they are read first and judged before any other row (ruling 14); and a unit
  whose work returned without a use that judged it is judged then, before its block and its answer (ruling 13). A
  refusal is `StoreRefusal` `root-binding-changed`; the unit wrote nothing, every later call of it fails the same
  way, and a work that kept the refusal to itself is answered it. A unit that only reads is not fenced. The fence's
  signal (`RootFence.refused`, `ClickHouseStorage.fenced`) ends once a unit was refused. A storage whose start has
  not ended its unit of the binding has accepted nothing and runs no unit that may write (`IllegalStateException`:
  the wiring's error, not the store's).
- **The start-up port of a serving storage** (`ClickHouseStartup`; ruling 11). `RootBindingStore` over
  `ClickHouseRootBinding`, which stays what its cases hold. `observe` is that port's and remembers the receipt it
  found, by its plan's hash and its status. `migrate` is that port's and then `engine.createTables` with the
  index's staged tables. `initialize` is the one implementation of the unit of the binding
  (`ClickHouseRootBinding.unit`), through `engine.writeHolding` (ruling 16), with three things in it when the
  start's work has returned, inside the same entry of the lease (ruling 15): the receipt's row is read and compared
  with the observation (`root-binding-changed` where it differs; a port that never observed is held to none), the
  layout of the account kinds is recorded or found recorded (`ClickHouseAccounts.initialize`; ruling 12), and the
  index's rows are laid out (`ClickHouseRetrieval.migrate(view, None)`: the layout's row, and its row of the queue
  for each job of the layout before the queue; where the index asks for a further unit, 1 000 jobs or more, the unit
  is refused `store-layout-unknown`, rulings 20 and 21). The root is validated after them, then the mark is put.
  When the unit has committed, the fence is given what the start accepted.
- **The accounts** (`WritingUnit.accounts`, `ReadingUnit.accounts`; `CreatorCheck`). `manure.StoreAuthTxn` and
  `manure.StoreAuthReads`, Manure's one implementation of its account port, over the account library's storage of
  the unit's view (`ClickHouseAccounts.writing` and `reading` around the work), under the standard rules and with no
  effects, as `PostgresAuth` builds them over a connection. The bring-up is `ClickHouseAccounts.initialize`, and a
  refusal of it is kept for the unit as the fence's is (`UnitRows.kept`; 20.6), since it is no call of the library's
  row store, which keeps its own failures for the unit. To ask
  a unit that may write for its accounts is a use of the unit, so the fence is judged first. The creators' part of
  the identity history is one statement with `LIMIT 1` over `manure.listed` at the unit's snapshot
  (`length(a1) >= 5 AND a1[5] = {creator:String}`; the design's 3.3 and, for the place, 3.2), the name a parameter.
- **The composition** (`ClickHouseStorage(engine, root, index, clock)`): `binding`, the units (package-private
  until a class extends `Metadata`), `fenced`, and `ClickHouseStorage.index(config)`, the retrieval index of
  Manure's artifacts on this store: the namespace `manure`, the profile `SearchProjection.profile(config)`, and the
  account adapter's indexing preferences of Manure. `Metadata.background` needs nothing here: the engine has one
  queue of writers.

### 20.2 What keeps each sentence of the port about a unit, and where the store cannot equal PostgreSQL

`ClickHouseUnits`' Scaladoc has each sentence with what keeps it. In short: "`body` is synchronous and runs once,
under the validated root lease" is the work inside `root.run` on the engine's thread of the unit; "units that may
write take effect one after another" is the engine's one queue in the process and the slot of the log between
processes (`conflict-with-writer` for the unit that lost); "a unit of work that only reads ... each call answers from
one state" is `engine.read`; "a unit of work fails with what `body` threw, and then nothing of it exists" is the
engine's; and the fence is `RootMigrationStore`'s "no unit of work that may write ... takes effect for a process whose
start observed the store without that receipt".

Where it cannot equal PostgreSQL: a unit's bound is on its reads and on its commit, not on its work. A read is
admitted for 60 s from the unit's opening read, and a unit that has written commits only where its work, the file
work in it included, returned within them (`unit-too-long` otherwise, with nothing of it existing). The engine
fails no unit that wrote nothing, whatever its age (`Units.scala`: an empty change set is answered before the time
is looked at): where its reads were made in time, such a unit is answered however late its work returns, and it
holds the writers' queue until then. That is the cleaner's pass, whose file work follows its reads, and the Manure
design says so in the amendment of its 2.6 that binds S2-M2's measurement ("the cleaner's unit is not ended by the
unit's bound"): the bounds that bite first are the 30 s of the writers' queue and of a request at the gate. This
section's first form said "bounded as a whole", which the third review corrected (20.6). A unit changes one block
of rows at the most (`unit-too-large`), where PostgreSQL
bounds each statement and each pause; the work holds the writers' queue, where a unit of PostgreSQL waits at the
advisory lock inside its transaction (`admission-timeout` for a unit that waits behind it for the queue's time); a
unit that only reads sees one state and, with the shared lease, runs beside the units that write; the root is
validated twice in a unit that may write; no sample of clients but the fence; and the bootstrap of the index is not
whole in the unit of the binding (its tables are made by `migrate`, outside any unit, and only its layout's row is in
the unit).

### 20.3 The statements a unit sends

`ClickHouseUnitMeasurements`, run by hand on `c20698378` (it asserts nothing, and no case pins a time): fifteen
rounds, a database each, two engines a round as two processes have them, through the engine's fault proxy, which
tells the statements; the time is the median with the least and the most, at a 1-minute load of 47 to 62
(`measure/units-c20698378.log`; the runs on `302f07152` and `17c62f4c1`, before the second and the third
review, are kept beside it and have the same statements for the units they have). Every unit sent the same
statements in all fifteen rounds. The counts of the units of work are pinned by cases of `ClickHouseUnitsSuite` and
`ClickHouseUnitAccountsSuite`; those of the accounts' operations are the account library's and are pinned there.

| Unit | Statements | What they are | Time, ms |
|---|---|---|---|
| a first start, `migrate` | 16 | `laidOut`; the engine's two tables made, their definitions, the recorded floor, the writer's registration; the unit of the layout (the head and the clock, its reads, the block, the read-back); the engine's tables again with the index's two staged tables, the definitions, the recorded floor | 109 (90 to 293) |
| a first start, the unit of the binding that adopts | 9 | `laidOut`; the head and the clock; the layout and the binding, one statement; the receipt, the accounts' layout and the index's layout, a point read each; a range of the index's jobs; the block; the read-back | 89 (74 to 183) |
| a second start, `observe` | 4 | `laidOut`; the definitions; the head and the clock; the four reads, one statement | 36 (30 to 64) |
| a second start, `migrate` | 14 | as the first's, without the first reading of the definitions (`observe` made it) and without the block of the layout and its read-back, and with a page of the chain | 72 (59 to 151) |
| a second start, the unit of the binding on the stored binding | 8 | as the first's without the range: the index's layout is recorded. It writes the mark alone | 79 (72 to 115) |
| the accounts' bring-up and the installation of the declared directory, one unit (here the process's first unit of work) | 13 | the head and the clock; the fence's two rows; the accounts' layout; eight ranges of the account kinds; the block; the read-back | 144 (128 to 299) |
| a unit that may write and uses nothing | 2 | the head and the clock; the fence's two rows, when the work has returned | 24 (22 to 38) |
| a unit that may write and reads a row | 2 | the head and the clock; the row with the fence's two | 22 (20 to 39) |
| a unit that may write and writes a row | 4 | the head and the clock; the fence's two rows; the block; the read-back | 46 (40 to 54) |
| a unit that may write, reads two rows and writes one | 4 | the head and the clock; the two rows with the fence's two; the block; the read-back | 49 (43 to 57) |
| a unit that only reads, a row | 2 | the head and the clock; a point read | 18 (16 to 23) |
| a unit that only reads, two rows and a range | 2 | the head and the clock; one statement | 25 (22 to 31) |
| the accounts: a unit that only reads judges a configured token | 4 | the head and the clock; two ranges; a point read | 37 (33 to 74) |
| the accounts: a unit that may write judges a configured token (it reconciles first) | 5 | the same after the fence's two rows | 52 (48 to 82) |
| the accounts: a declared sign-in (the unit that names the hash, the derivation with no unit open, the unit that decides) | 12 | 3 and 9: in each the head and the clock and the fence's two rows; a range, then two ranges and three point reads; the block and the read-back of the second | 283 (254 to 428) |
| the accounts: a token issued to a session | 11 | the head and the clock; the fence's two rows; three ranges and four point reads; the block; the read-back | 119 (109 to 185) |
| the accounts: a unit that only reads judges an issued token | 5 | the head and the clock; two ranges; two point reads | 54 (48 to 71) |
| the accounts: a unit that only reads judges a browser session | 5 | the same | 49 (45 to 75) |
| the creator check in a unit that only reads | 3 | the head and the clock; the statement over `manure.listed`; the floor's statement | 22 (19 to 53) |
| the creator check in a unit that may write | 4 | the same after the fence's two rows | 39 (35 to 57) |
| `Auth.live` in a unit that only reads: a configured token | 3 | the head and the clock; two ranges (the directory) | 29 (26 to 36) |
| `Auth.live` in a unit that only reads: an issued token | 6 | the head and the clock; two ranges; three point reads | 59 (54 to 75) |
| `Auth.live` in a unit that only reads: a browser session | 5 | the head and the clock; two ranges; two point reads | 52 (43 to 60) |
| `Auth.live` ten times in one unit that only reads: an issued token | 51 | the head and the clock; ten times the two ranges and the three point reads | 558 (510 to 647) |
| `Auth.live` in a unit that may write: an issued token | 7 | as in a unit that only reads, after the fence's two rows | 82 (68 to 109) |

The first unit of an engine that may write also registers its writer and reads the chain (in the table that is
`migrate`'s unit of each start), and the first unit after another engine's commit reads a page of the chain. The
sign-in's time is the PBKDF2 derivation.

**What the fence costs.** Its two rows ride with a unit's first read of the store's rows by their keys, and are a
statement of their own before any other first use. To ask a unit for its accounts is such a use, and every body of
the service that may write judges its credential first (`Require(auth.live(tx, identity), ...)` in `Artifacts`). So
in practically every unit of the service that may write, a chunk's included, the fence is one statement more: in the
table a unit that may write judges a configured token in 5 statements where a unit that only reads has 4. The
design's 5.2 and its Q-M1 count none "once the unit's reads are one statement" (20.4).

**What a credential costs.** The account rows are read through the unit's view as the engine gives it and are not
kept for the unit: `UnitRows` keeps the kinds that begin with `manure.` alone. To judge a credential (`Auth.bearer`,
`Auth.browser`) is three or four statements beyond the opening read, by the table. What a body asks again of the
caller it has judged, `Auth.live`, is measured by itself, since it does not make the same reads: beyond the opening
read, two statements for a configured token (the directory's two ranges), four for a browser session (two point
reads more) and five for an issued token (three). Asked ten times in one unit it is ten times that: 51 statements
with the opening read, 558 ms. `Search.query` asks it once before the index and once for each hit
(`Search.scala:175`, `180`): a page of 200 hits is some 400 statements for a configured token, 800 for a browser
session and 1 000 for an issued token, in one unit that only reads, where the design's N6 and its section 4 read
the credential once in the unit (20.4, 20.7).

### 20.4 Design amendments (for the integrator: this slice edits neither the design nor the plan)

- **3.4** writes the layout of the account kinds in `migrate`'s unit. It is written in the unit of `initialize`, as
  the port's sentence and PostgreSQL's adapter have it (ruling 12).
- **N1** makes `transaction` a unit of `engine.write`. It is the new entry `engine.writeHolding` (ruling 2), and the
  serving start's unit of the binding runs through it as well (ruling 16).
- **5.2**, "every unit that may write reads the two rows": they ride with the unit's first read, are a statement of
  their own before another first use, are read first where that read falls back to single reads, and are read at
  the end of a unit that used nothing (rulings 12 to 14). The comparison of the binding is made only where the
  start's work asked for the binding (`adopt` or `stored`): a start that enforces none has none compared.
- **The start's unit of a serving storage is held to its observation**: it fails `root-binding-changed` where the
  receipt's row is not the one this port's `observe` found, by the plan's hash and the status. Neither the port's
  sentence on `initialize` nor the design's row names that failure (the first review noted it for a ruling); the
  contract's twelve cases pass on the serving port with it (`RootBindingClickHouseServingSuite`).
- **What the start-up port adds runs inside the lease and before the last validation of the root** (ruling 15): the
  design's 3.5 has the validation after the work alone.
- **`store-layout-unknown`** is also the refusal of an index that a start's one unit cannot lay out (rulings 20 and
  21): no reason was added.
- **3.3** counts the creator check as one statement. A statement of an adapter's own in a unit is followed by the
  engine's floor statement, so it is two; the same holds for the catalogue page and the admission of the next parts.
- **The clock.** `ClickHouseStorage` takes a `java.time.Clock` for the account storage of its units, which the
  account library takes as a value on this store; the design names none. S2-M4's wiring passes the service's.
- **The signal of the fence** (`ClickHouseStorage.fenced`) is built and nothing consumes it: S2-M4 ends the process
  on it, as on `engine.faulted`.
- **N6 and section 4 read the account rows of a credential check once in a unit.** Here they are read at every
  check (20.3, "What a credential costs"): the account library reads through the engine's view, and nothing keeps
  its rows for the unit. Nothing is answered wrongly; a query's cost is not the design's.
- **5.2 and Q-M1 count no statement for the fence** once a unit's reads are one statement. In the units of the
  service it is one statement, because their first use is the accounts (20.3, "What the fence costs").
- **N6 has the receipts of an artifact, asked file by file, read once.** `UnitRows` keeps the rows of a range and
  never answers a range from them: the same range asked again is a statement again. The member that reads the
  receipts keeps what it needs of them (S2-M2b).
- **A start that was answered `outcome-unknown`**, cancelled or not, is not decided by the hold of its caller: its
  block may still land. The design's 3.5 has the mark of the next start decide such a block; `ClickHouseStartup`'s
  Scaladoc says so now (the second review's advisory), and S2-M4's wiring goes by it.

### 20.5 Cases of this store alone, and mutations

The ClickHouse lane (`manure/scripts/test-clickhouse.sh`) had 43 cases in 2 suites on the base (`722204bc8`) and has
81 in 6: the 43 unchanged but for the one line of ruling 10, and 38 new ones.

- `ClickHouseUnitsSuite`, 14: the fence at a unit (a write, a read, a work that keeps the refusal and returns, a
  work that uses nothing, one that asks only the unit's head and clock; the signal); the binding compared only where
  the start asked, and a unit that read the rows before a receipt landed loses its slot; a storage that was not
  started; each kind of first use, with its statements where the fence holds, and refused there with two statements
  sent and the work going no further; what a unit keeps, with the statements counted, and another adapter's kinds
  refused; the bring-up of the accounts on a store without their layout, and its refusal kept by a work that
  returns; a read by keys and ranges, with 300 keys, a range by itself, and keys that a range returned;
  a first read beyond one answer (two rows of 6 MB), the fence first; the unit's bound on the engine's controlled
  pace, production's 60 s, with no block sent beyond it; `admission-full` through `transaction`; two readers inside
  their work, and a writing unit beside a long read, with the shared lease; the same with the exclusive lease, where
  the second waits; the root replaced inside the work and before it; a caller cancelled after its unit began, which
  closes the file its unit opened.
- `ClickHouseStartupSuite`, 8: what `migrate` and the unit of the binding write, and again; another layout of the
  store and of the account kinds; a start held to its observation, and a storage whose start accepted the store
  with a receipt writes; the fence by what each of three starts accepted (its work adopted, only read the stored
  binding, asked for none); the root replaced while the unit reads the layout of the accounts; the lease held by
  the unit's thread at each statement of the preparations, on the exclusive lease; a start cancelled while its work
  is inside; an index of 1 000 jobs without its layout's row.
- `ClickHouseUnitAccountsSuite`, 4: the accounts through Manure's port in both kinds of unit (a credential not judged
  before the declared directory is installed; the installation; a configured token; a declared sign-in through the
  derivations; a token issued, stamped by the storage's clock); the fence before the accounts; the creator check
  over planted rows; a signup of the imperative accounts refused for a creator's name.
- `RootBindingClickHouseServingSuite`, 12: the contract of `RootBindingStore`, unchanged, on the start-up port of a
  serving storage (`ClickHouseServingLeg`).
- The engine's `HoldingSuite`, 7, in the engine's lane (`shared/scripts/test.sh clickhouse`).

No case is decided by real time: a unit is kept inside its work by a latch, a block inside the engine's proxy or a
wire of the case, a step is made at a statement by a wire that calls the case before it sends, and a deadline is met
on the engine's controlled pace (`ManualPace`). Four waits have a guard of 20 s of real time, which fails a case
whose other side never comes and decides none that passes, as `Engines.await` does for the engine's suites:
`Holding.await` (the engine holds a cancelled caller), the suites' wait for a thread at the exclusive lease, their
wait for the fence's signal, and `HoldingSuite`'s wait for a caller that is let go at `outcome-unknown` (the first
review's `two-20s-guards-not-listed`, which the integrator ruled not built: ruling 20).

**Mutations** of the slice's main code, by a script that applies one to the worktree, runs the suites that hold it
on an owned server and puts the file back (`tools/mutate.py`; for each, its diff, the log of the run and its status,
and a line in `SUMMARY.tsv`): 49 on `302f07152` before the second review (`mutations/`), and all of them again with
six more on `17c62f4c1`, the code as it was after it (`mutations-2/`), and all 55 with three more on `c20698378`,
the code as it is after the third (`mutations-3/`): 58, and every one fails at least one case; none survives. The
six: a range by itself not kept; the later calls of a read not held against what the first returned; the bring-up's
refusal not kept, and `kept` that keeps nothing; the fence's signal raised by a unit that the fence passes; and the
preparations of the start-up port alone outside the lease, with the validation still after them. The three: the
fallback that reads the keys before the ranges; and the later calls not held against the first at each of the two
places that make them, the first read of a unit that may write and every other read. The 49:

- The engine's entry, 2: the hold removed, so that a cancelled caller is let go at once as with `write` (4 of
  `HoldingSuite`'s 7 cases fail, each at its guard); and a caller held until the writer has ended its work on the
  unit instead of until the unit's answer (the case of the commit in doubt fails, and no other).
- The unit, 23: no look at the end of the work; a kept refusal not raised again; a unit that nothing judged not
  judged at its end (ruling 13 reverted); the fence that does not refuse, and one that does not raise its signal;
  each first use without its judgement (a write, a deletion, a range, a statement, the two views, and the first read
  judged only at the end); the fallback that reads the fence's rows among the others (ruling 14 reverted); the rows
  of a range not kept; a first call without room for the fence's two keys; the keys after the first call not read;
  a write, and a deletion, that leave the row as the unit read it; any kind asked of the store's rows; no validation
  of the root after the work; the work of a writing unit, and of a reading unit, outside the lease; and a writing
  unit over `engine.write` (the case of the held caller fails at `Holding.await`).
- The fence, 4: the receipt not compared; the binding not compared; a binding compared that no start asked for; a
  storage that was not started and writes.
- The accounts, 7: handed out unjudged; the creator check not bound into the account port (the signup's case
  fails); the check at every place of `a1`; without the length; without the encoding's refusal; the system's clock
  for the account storage; a bring-up that does nothing.
- The start-up port, 13: nothing accepted of the binding; `stored`, and `adopt`, that do not ask; the root validated
  before the preparations (ruling 15 reverted); the serving start over `engine.write` (ruling 16 reverted); an index
  that asks for more units passed; no layout of the accounts, and none of the index; the observation not held; the
  fence given nothing; the index's tables not made; the receipt not accepted; and the unit of the binding outside
  the lease, which a case of `ClickHouseRootPortsSuite` fails (the two-argument port's and the serving port's unit
  are one implementation).

### 20.6 Two authors, the first review, and the rulings

The first author built the build's dependencies (`0ea30825d`), the engine's entry (`f0f7343ed`), the reason
(`d48417e8c`), the unit and the fence (`e5aa34f82`) and the start-up port with the preparations (`1f770ace3`), and
stopped there. That commit was reviewed as a candidate by both reviewers. What they found in the code, as the
integrator ruled it (`rulings/s2-m2.md`, entries 13 to 21), and what the second author built:

| Finding | Ruling | Built |
|---|---|---|
| a unit that may write and uses nothing of its rows, or only its head and clock, is not fenced | 13 | every unit that may write is judged, at its end where nothing judged it (`68a826242`) |
| on the fallback to single reads the fence's rows are read among the others and judged last | 14 | they are read first, by themselves, and judged (`68a826242`) |
| the start-up port's preparations run after the last validation of the root, outside the lease | 15 | inside the lease, the validation after them (`c8d42e24f`) |
| the serving start's unit lets a cancelled caller go | 16 | it runs through `engine.writeHolding`; the port over the root's rows stays on `engine.write` (`c8d42e24f`) |
| cases that did not hold what they said (a refusal kept and returned; the binding of a start that asked; the first uses; the reads of `UnitRows`; a commit in doubt; the unit's bound) | 17, 20 | the cases, each with a mutation that fails it (`68a826242`, `c8d42e24f`, `294ffec47`, `656f24fdc`) |
| a wait of `HoldingSuite` that could not end; two waits for the fence's signal without a guard | 17, 20 | the arrivals are told by the callers; the waits have the suites' guard (`294ffec47`, `68a826242`, `c8d42e24f`) |
| an index that cannot be laid out fails as `IllegalStateException` | 20, 21 | `StoreRefusal`, the existing `store-layout-unknown` (`c8d42e24f`) |
| the engine's README on the entry of the shared lease | 20 | it waits for nothing and is refused once a close began (`294ffec47`) |
| the accounts and the creator check, the texts, the mutations, the verification: not built | 18 | `6bddcd552`, `656f24fdc`, `302f07152`, this section |

The second review was of `bbf3ecb6f`. One reviewer required no change; the other required three, on the code as
the first review had left it or as this round built it. No ruling was made on them: the second author found each
right on the code and built it, with the reviewer's schedule as a case that failed first and a mutation.

| Finding | Built |
|---|---|
| `UnitRows.range` did not keep its rows, and `read` asked in a later call for keys whose rows a range of the first call had returned (N6) | a range's rows are kept; the later calls are those keys that the unit does not hold then (`92241383e`) |
| a work that caught the refusal of the accounts' bring-up (`AccountFailure` `config`) and returned committed what else it had written | the refusal is kept for the unit and raised when the work has returned (`UnitRows.kept`; `92241383e`) |
| no case held that the start-up port's preparations run inside the lease: the case and its mutation moved the validation with them | a case on the exclusive lease that asks, at each statement of the preparations, whether the unit's thread holds the lease; a mutation of the preparations alone (`17c62f4c1`) |
| advisories: the signal's "not before" asked by a race; `ClickHouseStartup`'s sentence on a held start, wrong for a commit in doubt; the costs of a credential and of the fence not in this section | `RootFence.signalled`, asked without a wait; the sentence; 20.3 and 20.4 (`17c62f4c1`, this section) |

The third review was of `ed5616496`. Again one reviewer required no change and the other two, and no ruling was
made on them; both were right and are built.

| Finding | Built |
|---|---|
| on the fallback to single reads every key was read before the ranges, so a key whose row a range returns was fetched twice (N6) | the ranges first, then the keys that the unit does not hold (`c20698378`) |
| the Scaladoc, the README and this section said that a unit is bounded as a whole, its work included; the engine fails no unit that wrote nothing | the three texts say what the bound is on (20.2); a reading of the bound's case holds a late work that wrote nothing (`c20698378`, this section) |
| advisories: the later calls of a writing unit's first read had no reading of their own; a query's cost was derived from `bearer`'s and `browser`'s statements, which are not `live`'s | a reading, and a mutation of each of the two places; `Auth.live` measured, five units (20.3) |

### 20.7 What the next part takes over (S2-M2b, an artifact's rows)

- **The views.** `WritingUnit` and `ReadingUnit` are what the members are built over: `rows` (`UnitRows`: `get`,
  `all`, `read` by keys and ranges, `range`, `select`, `put`, `delete`, `head`, `stamp`), and `rows.view` and
  `rows.writing` for an adapter that reads and writes its own rows in the unit (the index: `index.on(...)`). Each is
  a use that the fence judges. `ClickHouseUnits` and `ClickHouseStorage.units` are package-private until a class
  extends `Metadata` (S2-M2c). The retrieval adapter keeps no failure for its caller's unit, as the account
  library's row store does: a call of the index in a unit goes through `rows.kept`, as the accounts' bring-up
  does, so that a refusal of the index that a work kept to itself ends the unit (the third review's note).
- **`manure.listed`.** The creator check reads the creator at `a1[5]` (`CreatorCheck.Creator`), as the design's 3.2
  places it: the codec of that kind writes it there, and a case of the check then runs over rows the storage wrote
  (here they are planted). The index's preference keys (`IndexingPreferenceLayout.key`) are to be held against the
  owner ids that the projection gives the index.
- **Large rows, and long units.** `UnitRows` keeps the rows of every range, and a call whose rows measure more than
  a sixth of the engine's answer bound falls back to one statement a key. A manifest is up to one request long:
  which rows a unit reads together, and in which order, is decided with the artifact's rows. A unit that pages
  through a kind holds every page until it ends: the cleaner's pass and the removals in parts are cut into units
  with that in mind. A range asked again is a statement again: the receipts of an artifact, file by file, are kept
  by the member that reads them.
- **The cost of a credential** (20.3): for S2-M3, whose query judges the credential once for each hit, a view that
  keeps the account rows of a unit, or one judgement a unit; and for S2-M2c's measurement, the statement of the
  fence in every unit of the service that may write.
- **The cleaner's pass and the unit's bound** (20.2): a unit that wrote nothing is not ended at 60 s and holds the
  writers' queue for its whole length. S2-M2c measures the pass against the queue's 30 s, as the design's amendment
  says, and not against a failing unit.
- **A statement of the storage's own costs two statements** (20.4): the catalogue page and the admission count so.
- **`observe`'s question** whether the store holds an artifact (17.10) may ask `manure.listed` once the kind is
  written.
- **The port's sentence** "No store of this kind is built yet" (`RootMigrationStore`) stays until a class extends
  `Metadata` on this store: the fence is built, and no store that serves is.
- **For S2-M4:** the storage's `fenced`, the clock, the lease's kind and the shared gate in the wiring; which
  failures are the store's own (`StoreRefusal` with `root-binding-changed`).

### 20.8 Found, and not changed

- `ClickHouseLeg.scala` (S2-M1's) says that the leg has "the two root ports over a deployment's store, and nothing
  else": the serving port's leg is a file of its own (`ClickHouseServingLeg.scala`), and that sentence is the
  slice's that builds the leg's fixture.
- `FaultSuite`'s case of a commit in doubt at the unit's deadline is decided by a unit of 2 s of real time (the
  engine's, older than this slice); `HoldingSuite`'s new case of the same state runs on the controlled pace.
- Under the standard rules of the accounts no session has an end, so nothing a unit that only reads answers depends
  on the clock that `ClickHouseAccounts.reading` is given: only the stamp of an issued token is held by a case.
- `engine.holding` and `RootFence.refused` have no consumer in main code yet (the suites, and S2-M4).
- A unit that no use has judged reads the fence's rows when its work has returned (ruling 13). Where the work
  returns after the unit's bound, that read is a late read and fails `unit-too-long` by the engine's rule. No case
  holds it: the server's clock decides a read, the engine's controlled pace does not move it, and no case is
  decided by real time. Every body of the service uses its unit first.

## 21. Chronicle on ClickHouse: what a job reads of its source's publication, and a window's decision (slice A3-3, 2026-12-06)

Branch `agent/chronicle-clickhouse-decisions`, base `ee50fb073` (the tree of the landing merge with `main`);
evidence `.local/storage-ports/evidence/chronicle-clickhouse-decisions/`. The embedding-models campaign on `main`
gave the port `IndexCheckpoints` two members that its worker asks of every store: `publishedContent(claim)` once
for every job and `windowDecision(claim, key, published)` for every annotation window. The merge answered both as
not built on Chronicle's ClickHouse storage, so every case of the ClickHouse leg in which a worker runs failed
(`failing-first-publication.log`: `PublicationClickHouseTest`, 5 of 5). This slice builds both for the state in
which one embedding space of an annotation identity is registered. **No statement of PostgreSQL and no line of the
in-memory archive changed, no contract case's body, name, assertion or bound, and the layout's number stays 6.**
(`IndexCheckpoints.scala` gained comments: 21.1.)

### 21.1 What the two members guarantee on each store

A profile's *annotation identity* is its policy and its descriptor; registered profiles of one identity differ in
the embedding space alone.

| | PostgreSQL | in memory | ClickHouse |
|---|---|---|---|
| `windowDecision`, no second space of the claim's annotation identity registered | `windowWork` and nothing else (`IndexCheckpoints.decision`: `read`, `reuse`, and of `PublishedDecisions` the one question `secondSpace`) | the same (`MemoryPublications.decision`) | the same, one body for both reads (`CheckpointPorts.taken`): `Accepted`, `Reused` (the run's reference recorded by one unit, `Units.WindowDecision`) or `Undecided`, whatever `published` says, which is not read |
| `windowDecision`, a second space registered | the rule of U7.R11 (`PublishedDecisions.read`): `Accepted`, `Reused`, `Undecided` or `Unmatched` | the same rule | **refused**: `NotBuilt`, slice A3-4; in the read and in the unit at its own head; nothing written |
| a claim that is not current; then a key that is no decision's | `stale-claim`; `internal` | the same | the same, in either state |
| `publishedContent` | one statement (`PublishedDecisions.published`) | `MemoryPublications.content` | one unit that only reads: the same answer in either state (21.3) |
| `publishedContent` for a confirmed owner rebuild's run | None | None | no run of this store is a rebuild's yet (slice A5): nothing to read |
| `checkpoint(claim, key)` of a reference, a second space registered | verifies the named decision where the content hash's check does not show it (U7.R12) | the same | the content hash's check alone, as with one space: this store records a reference by the key's content hash alone, to work of a job of the claim's own profile, and no job's run records one to a decision in that state (its first `windowDecision` is refused). Slice A3-4 builds the rule |

The port's Scaladoc says the last three rows of the ClickHouse column now (`IndexCheckpoints.checkpoint`,
`windowDecision`, `publishedContent`; commit `161195713`, comments alone): the sentence "the store on ClickHouse,
which has no publications" was untrue since slice A3.

### 21.2 The state that refuses, and what a deployment would meet

The state can arise on this store: `ClickHouseStorage.firstPhase` registers the profile that a start declares
(`ch.space`, `ch.profile`), so a start under another embedding space of the same annotation identity registers a
second space. It retargets nobody here (the start's retargeting is slice A3-4's). The registered rows are immutable
and nothing removes one, so **from that start on a job of that annotation identity that reaches an annotation
window ends at the read of its first window's decision** (a job without windows, of an empty source, reads no
decision and does not meet the refusal): each attempt is recorded as the worker's own fault (`worker-fault`, the line `job failed
... exceptionClass=chronicle.storage.clickhouse.NotBuilt`), no model is called, nothing is authorized and no
reference is recorded, until slice A3-4 is built. This slice builds no refusal of that registration. No
configuration can select this store; the integrator lists the rule of the second space as binding before one can.

The refusal is by the store's rows and never by the deployment's catalog: another process's start can register the
space while a worker runs. The read asks at its head; the unit that records a reference asks again at its own. A
start that commits between the two is found by the unit, which is refused `NotBuilt` and leaves nothing but the
start's two rows; a start that commits while the unit is open refuses the unit for the other writer
(`conflict-with-writer`: nothing of it exists), and the unit made again is refused `NotBuilt`.

### 21.3 The rows read, and the units

- `windowDecision`: what `windowWork` reads, in the unit's one statement of several reads: the claim's authority
  (`ch.job`, `ch.src`, `ch.user`, `ch.target`), the run's checkpoint and reference at the key's coordinates
  (`ch.ckpt`, `ch.ckref`), the candidates of the key's content hash by the claim's profile (`ch.ckhash`), and one
  range more: the first page of the registry (`ch.profile`: space, policy, descriptor). The second space is
  PostgreSQL's `secondSpace` over those rows (`Registry.secondSpace`): a row of the claim's profile's policy and
  descriptor on another space; a second profile of the identity on the same space is none, a claim profile that
  is not registered has none. The registry holds one row for each profile that a start ever declared: it grows
  with the deployments' configurations and never with the archive (a page more for every 1,000 beyond the first).
  A read first (the run's own work or a miss: one head, nothing written); where another run's decision is found,
  one unit decides again at its own head and puts the `ch.ckref` row that `windowWork` puts.
- `publishedContent`: one unit that only reads. The statement that reads the claim's authority gives the source's
  row, which names the published generation and its revision, and the row of the claim's profile, by its key (since
  the first review, 21.11: before, the registry's page). None where nothing is published. Else the generation's row by its key (`ch.gen`) gives its profile: None unless that profile and the
  claim's are registered profiles of one annotation identity. A generation of the claim's revision is answered
  with the claim's count of messages; one of another revision with its own revision's count when the two revisions
  are of one epoch and the published one holds no more messages, by the typed columns of the two revisions' rows
  (`Reads.extents`: `s1` the epoch, `n1` the count; no envelope is fetched). A row that is missing answers None,
  as PostgreSQL's join does.

### 21.4 The costs, pinned

Statements on the engine's wire; the opening read, the read of several keys and ranges, a key, the floor after a
statement of the storage's own, the block and its read-back are the engine's own.

| Operation | Statements | Pinned in |
|---|---|---|
| `windowDecision`, a window no run has decided | 2 (opening read, several reads), as `windowWork` | `ClickHouseJobCostsTest` |
| `windowDecision`, the run's own decision | 4 (+ the value's stage, floor), as `windowWork` | the same |
| `windowDecision`, another run's decision taken by reference | 10, one block of one row version: `windowWork`'s list and block | the same |
| `windowDecision`, a reference of the run | 5, as `windowWork` | the same |
| the question whether a second space is registered | 0 while the registry fits one page (fewer than 1,000 profiles): a range of the unit's one statement; one statement more for each further page, a full last page the probe of the empty next one, in the read and again in the unit | by the four above (mutation m12: a statement more fails) and, since the first review, by a case over a planted registry (21.11) |
| `publishedContent`, nothing published | 2 (opening read, several reads) | `ClickHouseJobCostsTest`; a worker's run in `ClickHousePublicationCostsTest` |
| `publishedContent`, a generation of the claim's revision | 3 (+ key of `ch.gen`) | `ClickHousePublicationCostsTest`, the first of the two |
| `publishedContent`, a generation of another profile than the claim's (since the first review, 21.11) | one more, the key of `ch.profile`. FOUR where the comparison of the two profiles ends the read (the generation's profile is not registered, or is of another annotation identity) or the generation is of the claim's revision. SIX where the two profiles are of one annotation identity and the revisions differ: the extents of both revisions and the engine's `floor` are read before the answer, whether that is the content or None (another epoch, or a published revision that holds more messages) | the four by `ClickHousePublicationCostsTest`, the first of the two; the six by reading (`ChronicleLedger.scala:439-445`: the extents are read once the profiles are of one identity and the revisions differ) and pinned by no case |
| `publishedContent`, a generation of an earlier revision | 5 (+ key of `ch.gen`, the extents of the two revisions, floor) | `ClickHousePublicationCostsTest`, a worker's run |

So a job's run gains 2, 3 or 5 statements by `publishedContent` and no block (one more for a generation of another
profile than the claim's, which no job of this store meets before a retargeting exists), and nothing by
`windowDecision` over the `windowWork` it replaces while the registry fits one page. A run that takes no other run's decision makes no unit of either name.

### 21.5 The cases

- **The leg.** The first whole run of the ClickHouse lane on the merged tree, at the commit that builds the two
  members (`15f96b8f8`): 50 suites, 501 cases, 2 failed, both by the test adapter's `register`
  (`first-lane-chronicle-clickhouse.log`). Every leg in which a worker runs passed.
- **Two cases wait** on the ClickHouse leg under a new `StorePart.SecondSpace`, which the in-memory and the
  PostgreSQL adapter have and the ClickHouse adapter lacks (commits `948581c01` and `d3afa64d1`; a registration line
  is the only change; the first of the two is written
  `on(StorePart.Content,StorePart.Jobs,StorePart.Publications,if(second) StorePart.SecondSpace else StorePart.Publications)(`,
  where the repeated `StorePart.Publications` only keeps the list one level deep for the script that makes the
  README's tables, `chronicle/scripts/clickhouse-legs.py`, which now tells such a registration as one whose part
  depends on its value): `IndexCheckpointsTest.scala:112`, "a reference read with a key that carries no content hash: where a
  second embedding space of the claim's annotation identity is registered, ..." (its counterpart for no second
  space keeps running), and `:139`, "where a second embedding space of the claim's annotation identity is
  registered, a reference at a decision's coordinates that names accepted work of the stage Annotation at another
  part than 0 ...". Both call `ContractStore.register`.
- **The adapter.** No case of the state with one space needs a member that the adapter lacks. Its six members that
  only a second space needs (`under`, `register`, `run`, `continuations`, `spaceChanges`, `references(job, run)`)
  raise `NotBuilt` as before and name slice A3-4 (commit `62b478ace`, labels alone).
- **This store's own**, `ClickHouseDecisionsTest`, seven cases: `publishedContent` in each answer with one space
  (nothing before a publication; the claim's revision; a later revision of the epoch; a revision of the epoch with
  fewer messages than the published one, a planted state; another epoch with fewer, as many and more messages;
  under the claim's authority; no block); across profiles (another annotation identity; a profile that no start
  registered; a second profile of the identity on the same space; another space of the identity, for a claim of
  either space, where the decision's read is refused); `windowDecision` as `windowWork` in each answer, with the
  row it records; the refusal by the read (the store's rows and slots unchanged); by the unit at its own head
  (nothing but the start's two rows); behind a unit refused for the other writer; and a worker's attempt in that
  state. The same revision's claim is the Complete job queued again as an owner's retry leaves it (slice A5),
  planted: no port of this store gives a published revision's job a claim yet.

### 21.6 The pinned case that followed the design (the owner's Q358)

One, in a commit of its own (`7560627e4`): `ClickHouseJobCostsTest`, "what a claim and the operations of a claimed
job cost: ...". The first read of the window that the case counts "as a worker without annotation continuations
indexes it" was `windowWork` for a decision's key and is `windowDecision`, as a worker reads a decision now; the
list is the same (`reads`) and the window's sum stays 28 statements. The old line is kept beside it, before the
counted window. The case passed untouched: there was no failing run to keep. The lines of 21.4 are new lines of
that case and of two cases of `ClickHousePublicationCostsTest` (commit `52fc1ea93`).

### 21.7 Mutations

Sixteen, each applied alone to the main sources and reverted (`mutations/`: the diff, the log, `summary.txt`); each
fails a named case by an assertion, none by time.

| Mutation | Fails |
|---|---|
| m01 `publishedContent` answers a generation whatever annotation identity its profile is of | `ClickHouseDecisionsTest`, "the published generation is a job's publication only where ..." |
| m02 it does not compare the epochs of the two revisions | "what a job reads of its source's publication: ..." (another epoch, as many messages and more) |
| m03 it does not compare the two counts of messages | the same case (the revision of the epoch with fewer messages) |
| m04 it answers a claim that is not current | the same case |
| m05 it answers a generation of another revision with the claim's count | the same case and the case across profiles |
| m06 `windowDecision` takes nothing unless the caller calls the window published | four cases of the suite |
| m07 it does not refuse a key that is no decision's | "where one embedding space ..." and "where a second embedding space ... is refused ..." |
| m08 it answers as with one space where a second space is registered | five cases: the refusal's four and the case across profiles |
| m09 the unit that records the reference does not ask again | "a start that registers a second embedding space after the read ... and before the unit ..." |
| m10 a second profile of the identity on the same space counts as a second space | "where one embedding space ..." and the case across profiles |
| m11 an annotation identity is the policy alone | the case across profiles |
| m12 `windowDecision` reads the registry by a statement of its own | `ClickHouseJobCostsTest` |
| m13 `publishedContent` fetches the two revisions' rows by their keys | `ClickHousePublicationCostsTest` |
| m14 the unit of `windowDecision` has `windowWork`'s name | `ClickHouseDecisionsTest` |
| m15 `publishedContent` reads the registry by a statement of its own | `ClickHouseJobCostsTest`, `ClickHousePublicationCostsTest` |
| m16 a decision taken from another run is answered as the run's own | `ClickHouseDecisionsTest` |

### 21.8 The suites of `main` without a ClickHouse leg, and their slices

Four contract suites came with the embedding-models campaign and have an in-memory and a PostgreSQL leg alone. Each
needs what this slice does not build, by the members of the test adapter that its cases call:

| Suite | Cases | Slice |
|---|---|---|
| `PublishedDecisionContract` | 10 | A3-4 (the rule with a second space; `under`, `register`, `continuations`); three of its cases also need an owner's retry or rebuild (A5) |
| `EmbeddingSpaceJobContract` | 13 | A3-4 (a job across a change of the space: `under`, `run`, the runs that a run continues) |
| `EmbeddingSpaceStartContract` | 9 | A3-4 (the start's retargeting and its record: `under`, `spaceChanges`) |
| `EmbeddingSpaceSearchContract` | 7 | A4b-3 (`SearchIndex.embeddingProgress`, the widths of a session's vectors), after A3-4 (`under`) |

### 21.9 Found, and not changed

- `checkpoint(claim, key)` of a reference by a key without a content hash reads whatever the reference names where
  a second space is registered, as with one space (21.1): the port says so of this store; no worker reaches it
  there. Slice A3-4.
- `windowWork` for a decision's key records a reference by the content hash in either state, on every store: it
  "is the same for every key and in every store". The worker asks it for embedding parts alone.
- A start under another embedding space registers the second space and nothing refuses it (21.2): binding before
  this store can be selected.
- The removal of the embedding parts of ended runs (`StorePart.PartRetirement`) and `SearchIndex.embeddingProgress`
  (A4b-3) are as the merge left them.

### 21.10 Evidence, and the verification of the first round

`failing-first-publication.log` (the base); `first-lane-chronicle-clickhouse.log` (the first lane);
`runs/` (the suites of the inner loop); `mutations/`; the final lanes of the first round at `d3afa64d1`, kept under
names ending `-r1` since the second round, whose runs took the names without it (21.11):
`final-chronicle-postgres-r1.log` (265 suites, 3,067 cases, 0 failed, exit 0) and
`final-chronicle-clickhouse-r1.log` (50 suites, 499 cases, 0 failed, exit 0: the first lane's 501 less the two
cases that wait); the fast lane (`final-chronicle-fast-r1.log`: 88 suites, 1,076 cases, 0 failed) and the
backend's `Test/compile` (`final-backend-compile-r1.log`).

### 21.11 After the first review of `9192441cb` (2026-12-06; the integrator's rulings 3 to 7)

The first review did not approve: the gate's check of the kept lanes did not recognise the PostgreSQL run (the
integrator's wrapper, ruling 3: nothing of the slice; that run is kept as `final-chronicle-postgres-r1.log`), and
the second family asked for changes. What the rulings built, each a commit of its own:

- **Ruling 4a, `publishedContent` reads no page of the registry** (`de5e8d2a8`). It compares the two profiles that
  its rule names: the claim's, by its key, in the statement that reads the claim's authority, and the generation's
  own, by its key, only where it is another profile than the claim's. That profile is known only once the
  generation's row is read, so it is a statement more, which no job of this store meets before a retargeting
  exists: four (opening read, several reads, key of `ch.gen`, key of `ch.profile`; pinned) where the comparison of
  the two profiles ends the read or the generation is of the claim's revision, and six where the profiles are of
  one annotation identity and the revisions differ (the extents of both revisions and the engine's floor are read
  before the answer, the content or None; by reading, `ChronicleLedger.scala:439-445`, pinned by no case). The
  lists for a generation of the claim's own profile stand: 2, 3 and 5 (the 5 likewise whatever the extents give).
  All of them are bounds for a registry of any size (21.4).
- **Ruling 4b, what `windowDecision`'s question costs beside a large registry**, said and pinned (the same commit).
  The question is over the whole registry, which this layout keys by the profile's name; it stays a read of the
  registry's pages with the unit's reads, at both heads. Not built: a second key of the registry (a layout change),
  a limit of registered profiles (product behaviour) and a query of its own (a statement more for every window).
  It costs no statement while the registry fits one page, fewer than 1,000 profiles (`Users.PageRows`), and one
  statement more for each further page, a full last page costing the probe of the empty next one, in the read and
  again in the unit. The registry gains a row only when a start declares a profile that was never declared before:
  it grows with a deployment's changes of configuration, and not with the archive or the load. A new case of
  `ClickHouseJobCostsTest` plants the registry: 999 profiles, 2 statements; 1,000, 3 (the probe); 1,500, 3;
  another run's decision taken by reference beside 1,500, 12 (the range in the read and again in the unit);
  `windowWork` beside 1,500, 2; and a second space registered in the registry's second page is found.
- **Ruling 5, which jobs meet the refusal** (`9dc45c319`, and the texts of 21.2 and of the README): a job that
  reaches an annotation window ends at its first decision; a job without windows does not meet the refusal.
- **Ruling 6, a second space of another annotation identity** (`5fe048349`): a case in which another annotation
  identity has two spaces and the suite's own has one; the suite's claim is answered as `windowWork` answers, the
  other identity's claim is refused.
- **Ruling 7, the lease at the commit of the unit that records a reference** (`c637f4ced`): a case of the slice's
  own suite holds that unit past the lease's end: `stale-claim`, one block sent and refused, no `ch.ckref` row.

`ClickHouseDecisionsTest` has nine cases now. Mutations of this round, each failing a named case
(`mutations/summary-r2.txt`): the five of `publishedContent` and the two of its costs again on its new code (m01
to m05, m13, and m15 as "the claim's profile by a statement of its own"); m17, the question asks whether any
profile is registered on another space, whatever its annotation identity (fails the case of ruling 6); m18, the
unit does not rely on the lease (fails the case of ruling 7); m19, the question is asked of the registry's first
page alone (fails the case over the planted registry).

The final verification again at `c637f4ced`, each run once: `final-chronicle-postgres.log` (265 suites, 3,067 cases, 0 failed, exit 0),
`final-chronicle-clickhouse.log` (50 suites, 502 cases, 0 failed, exit 0), the fast lane (88 suites, 1,076 cases, 0 failed) and the backend's `Test/compile`. The runs of
round 1 are kept under names ending `-r1`.

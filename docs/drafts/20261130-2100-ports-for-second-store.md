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

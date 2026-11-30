# Chronicle: the intermittent failure of `AnnotationContinuationPoolTest` P4

2026-11-30. Diagnosis on `98803263` (branch `agent/p4-intermittent`), compared with `572ff479`. The commit that adds this
document changes no product code, no test arrangement and no assertion. The instrumentation used for the runs is throwaway:
it is reproduced in appendix B and is not committed.

Words used below. *Claim*: one call of `PostgresArchive.claim` (today's order, `indexing.claimOrder` "source-id", the
default). *Candidate statement*: the statement of `claimHead` that selects and locks one source of an owner
(`Database.scala:550-554`). *Fenced UPDATE*: the statement after it that makes the source's job Running
(`Database.scala:556-559`). Line numbers are those of `98803263`.

## 1. Result

1. **Reproduced.** In a loop of the case in one JVM it failed with the reported signature in 46 of 2000 runs on
   `98803263` and in 43 of 2000 runs on `572ff479`; with one case per JVM in 2 of 120 on each; without any instrumentation
   in 20 of 1000 (section 3). All 93 instrumented failures show one mechanism; none shows another.
2. **Mechanism.** A claim can return nothing while a claimable job of the same owner exists. Its candidate statement decides
   on its snapshot which sources have a claimable job, then locks the first of them that is not locked at that moment
   (`FOR UPDATE OF s SKIP LOCKED LIMIT 1`). When another claim commits its claim of that source's job after the snapshot and
   before the lock attempt, the statement returns that source: the source row was locked by the other claim, not changed,
   and its lock is gone, so nothing is evaluated again. The fenced UPDATE then finds the job not claimable and changes no
   row; `claimHead` ends the owner's turn (`source.flatMap`, `Database.scala:555`), asks the next owners and returns `None`
   (`:566`). It issues no second candidate statement for the owner, so the owner's other claimable sources are not selected.
3. **In P4** four one-shot workers (`Worker.once`) claim four queued jobs of owner `a` at the same time. The worker whose
   claim returns `None` does nothing (`once` is `false`). Three `continueAnnotation` transactions reach the stalled
   `INSERT`, the count the case waits for (4) is never reached, and the wait at line 238 ends at its 10 s bound (line 101).
4. **Forced.** With the product's statements unchanged, a claim B paused inside its candidate statement while a claim A
   runs whole returns `None` in 60 of 60 forced runs (30 on each commit), with a third job of the owner Queued, never
   attempted and not held; the next claim takes that job (section 5).
5. **Today's fixture change does not matter.** The two statements of the race read `ch_sources` and `ch_jobs`, which both
   fixtures empty, and the race happens between claims made inside the case, on a pool opened after the fixture has
   finished. Measured: 2.30 % on `98803263` against 2.15 % on `572ff479`, difference +0.15 percentage points (95 % interval
   −0.76 to +1.06), Fisher's exact test p = 0.83 (section 6).
6. **Recommendation.** Correct the claim (option A, section 8): when the fenced UPDATE changes no row, `claimHead` asks for
   the owner's next candidate instead of ending the owner's turn, as the waiting order already does
   (`ClaimOrder.scala:146-188`), with a claim-level test. P4 stays as it is. A throwaway form of that correction gave 0
   failures in 1000 runs. If the product change cannot be made now, starting P4's four workers one at a time (option B) is
   a stop-gap that the timing rule allows; it gave 0 failures in 1000 runs.

## 2. The case and the failure

`chronicle/server/src/test/scala/chronicle/AnnotationContinuationPoolTest.scala:228-246`, "P4 lease renewal on the renewal
permit while four lanes' continueAnnotation transactions hold the four shared permits: …". Its arrangement: a job of owner
`c` claimed (line 231); a statement trigger that makes every `INSERT` on `ch_annotation_partials` wait for an advisory lock
the test holds (`stalling`, line 234); four sources of owner `a` ingested (line 235); four workers started at once, each for
one claim (`List.fill(4)(worker(…).once.unsafeToFuture())`, line 237); then
`eventually("four continueAnnotation transactions wait inside, each on a shared permit")(waiting(fixtureDb,"INSERT INTO ch_annotation_partials")==4)`
(line 238). `waiting` (line 109) counts the backends in `pg_stat_activity` that wait for an advisory lock in a statement
starting with that text; `eventually` (line 99) fails its assertion once 10 s have passed (line 101).

Signature: `munit.FailException: …AnnotationContinuationPoolTest.scala:101 four continueAnnotation transactions wait inside,
each on a shared permit` after about 10.3 s. Observed today in the Nix check `chronicle-backend-full` on `98803263` (read in
`/tmp/storage-ports-verify-all-4-FAILED-98803263.log`, lines 4605-4625: 1 failed of 8, suite 52.13 s). The records of
25 and 27 November ("about 1 in 10", "bimodal") were given to this task and not re-read.

## 3. Reproduction

### 3.1 Method

- One PostgreSQL 18.7 cluster per loop, built as `chronicle/scripts/test-postgres.sh` builds a group's cluster (same
  `initdb` options, database `chronicle` with `vector` and `pg_trgm`, `scram_iterations = 1`, `fsync=off`,
  `synchronous_commit=off`, `full_page_writes=off`), kept running; `CHRONICLE_TEST_JDBC` names it,
  `CHRONICLE_REQUIRE_POSTGRES=1`. Appendix A has the commands.
- One sbt session and one forked test JVM per loop. The case is registered `P4_REPEAT` times in the suite and selected with
  `testOnly chronicle.AnnotationContinuationPoolTest -- *P4*`; every repetition goes through the whole fixture
  (`CurrentIndexDatabase.withDatabase`: a new pool, `initialize`, the reset) and opens its own service pool, as the case does
  in a full run. A repetition takes about 0.55 s when it passes and about 10.4 s when it fails.
- "One case per forked JVM": 120 `testOnly` commands in one sbt shell, each forking a JVM that runs the case once (about
  3.5 s each). There a candidate statement took 0.94 to 0.97 ms at the median and the four started within 4.5 to 4.9 ms.
- `572ff479` in a second worktree (removed afterwards) with the same instrumentation. Between the two commits
  `chronicle/server/src/main` and `AnnotationContinuationPoolTest.scala` are identical (`git diff --stat 572ff479 98803263`
  lists neither); the fixture differs (section 6).
- The loops in one JVM of the two commits ran on the same host in overlapping periods, each on its own cluster (128 processors; the
  one-minute load average was between 6.5 and 13.3 in the six samples taken, other agents' builds included).

Instrumentation (appendix B), with the case's arrangement and assertions unchanged:

- in `claimHead`, a record on one monotonic clock (`System.nanoTime` of the test JVM) before and after the candidate
  statement (with the source it returned), before and after the fenced UPDATE (row or no row), and at the end of the
  transaction's callback (before COMMIT);
- around `archive.claim`, a record of its start and of its return (after COMMIT) with the claimed job or `None`;
- when the bound is hit: the four futures, the workers' logs, every job, every backend of the database in
  `pg_stat_activity`, the advisory, tuple and transaction locks in `pg_locks`, the annotation requests seen; then the
  original assertion failure is rethrown.

### 3.2 Counts

| Commit | Fixture | Loop | Runs | Failed | Rate | 95 % interval (Wilson) |
|---|---|---|---|---|---|---|
| `98803263` | `PostgresAdapter.database` | 1 | 1000 | 22 | 2.20 % | 1.46 to 3.31 % |
| `98803263` | `PostgresAdapter.database` | 2 | 1000 | 24 | 2.40 % | 1.62 to 3.55 % |
| `98803263` | | both | 2000 | 46 | 2.30 % | 1.73 to 3.05 % |
| `572ff479` | the old `withDatabase` | 1 | 1000 | 20 | 2.00 % | 1.30 to 3.07 % |
| `572ff479` | the old `withDatabase` | 2 | 1000 | 23 | 2.30 % | 1.54 to 3.43 % |
| `572ff479` | | both | 2000 | 43 | 2.15 % | 1.60 to 2.88 % |
| `98803263`, product and case unmodified, only registered 1000 times | `PostgresAdapter.database` | 1 | 1000 | 20 | 2.00 % | 1.30 to 3.07 % |
| `98803263`, one case per forked JVM | `PostgresAdapter.database` | 1 | 120 | 2 | 1.67 % | 0.46 to 5.87 % |
| `572ff479`, one case per forked JVM | the old `withDatabase` | 1 | 120 | 2 | 1.67 % | 0.46 to 5.87 % |

Every failure is the assertion of line 101 with the text of line 238 (in the uninstrumented loop that is all there is to
see: 20 of 20). In all 93 instrumented failures exactly one claim returned `None`, after a candidate statement that
returned a source whose job another claim had claimed, with that other claim's COMMIT inside the candidate statement's
interval on the client's clock, and after a fenced UPDATE that returned no row (the criteria are those of `analyze.py`,
appendix B). In all 93, at the bound: exactly three backends wait in the `INSERT`, no backend waits for another lock,
exactly one job of `a` is Queued with no attempt, one future is `Success(false)` and three are not complete, and no
worker log has a line. Before these loops, 40 instrumented runs passed.

The rate of these loops is not the rate of a full run: section 9.

### 3.3 A failing run (`98803263`, loop 1, run 12)

Times in microseconds since the workers were started; `w8`, `w10`, `w66`, `w99` are the four workers' threads
(`io-compute-blocker-N`); UUIDs are cut to eight digits. Owner `a`'s sources in id order: `3fb5e634` (job `b8187a7e`),
`4603fa00` (job `41b83e9e`), `696e1956` (job `668804d0`), `9678a215` (job `e9a7b379`).

```
t=   7660 w66  source? owner=a
t=   8234 w66  source owner=a -> Some(3fb5e634)
t=   8751 w66  update source=3fb5e634 returned job=b8187a7e
t=   9379 w66  claim returned Some(b8187a7e)
t=  11521 w8   source? owner=a
t=  12041 w8   source owner=a -> Some(4603fa00)
t=  12048 w8   update source=4603fa00 ?
t=  12182 w99  source? owner=a                          <- w99's candidate statement is sent
t=  12517 w8   update source=4603fa00 returned job=41b83e9e
t=  12884 w8   claimHead body done -> Some(41b83e9e)     <- w8's callback ends; COMMIT follows
t=  12987 w8   claim returned Some(41b83e9e)             <- w8's COMMIT is done
t=  13075 w99  source owner=a -> Some(4603fa00)         <- w99's candidate statement returns w8's source
t=  13090 w99  update source=4603fa00 ?
t=  13684 w99  update source=4603fa00 -> NO ROW
t=  14854 w99  source? owner=b
t=  15388 w99  source owner=b -> None
t=  15824 w10  source? owner=a
t=  16348 w10  source owner=a -> Some(696e1956)
t=  16493 w99  source? owner=c
t=  17022 w99  source owner=c -> None
t=  17146 w99  claim returned None
t=  17298 w10  claim returned Some(668804d0)
```

When the bound was hit, 10 s later:

```
futures List(Some(Success(false)), None, None, None)
job b8187a7e source 3fb5e634 owner=a state=Running attempts=1 fence=1 lease_until=16:30:28.543333
job 41b83e9e source 4603fa00 owner=a state=Running attempts=1 fence=1 lease_until=16:30:28.5471
job 668804d0 source 696e1956 owner=a state=Running attempts=1 fence=1 lease_until=16:30:28.551433
job e9a7b379 source 9678a215 owner=a state=Queued  attempts=0 fence=0 lease_until=null
job 9a930693 source d69ba69a owner=c state=Running attempts=1 fence=1 lease_until=16:30:28.473464
backend 3521346 active  Lock/advisory  INSERT INTO ch_annotation_partials(job_id,run_id,…
backend 3521361 active  Lock/advisory  INSERT INTO ch_annotation_partials(job_id,run_id,…
backend 3521368 active  Lock/advisory  INSERT INTO ch_annotation_partials(job_id,run_id,…
backend 3521331 idle in transaction    SELECT pg_advisory_xact_lock($1)        (the test's lock holder)
backend 3521355 active                 SELECT pid,state,… FROM pg_stat_activity (this observation)
7 more backends: idle, last statement SET application_name (pooled connections opened after the claims)
locks not granted: advisory ShareLock objid=73201 for 3521346, 3521361 and 3521368; nothing else
annotation requests seen: Asked(0,64) three times; ch_annotation_partials is empty
```

### 3.4 Passing runs

In 609 of the 1954 passing runs of the loops in one JVM on `98803263` (31 %) and in 566 of the 1957 on `572ff479` (29 %;
with one case per JVM 50 and 53 of 118), some claim's COMMIT
interval (end of its callback to return of `claim`) overlapped another claim's candidate statement on the client's clock,
without a failure: the statement's snapshot was taken after the COMMIT, or its lock attempt came before it and the source
was skipped. A candidate statement took 0.52 to 0.57 ms at the median as the client saw it (10th percentile 0.47 to 0.48,
90th 0.76 to 0.99); the four candidate statements of a run started within 9.2 to 9.9 ms at the median. No passing run of
the unmodified product has a fenced UPDATE without a row.

## 4. The mechanism as a chain of facts

1. **One worker's claim returns `None`; `once` is then `false`.** Run 12: `w99 claim returned None`, and its future is
   `Some(Success(false))` while the three others are not complete. `Worker.once` is `iteration.map(_.processed)`
   (`Models.scala:692`); `iteration` makes one claim, `archive.claim(profiles.knownProfiles,ClaimScope.AllOwners,…)`, and
   maps `None` to `Iteration.Idle` (`Models.scala:682-687`).
2. **That claim's candidate statement returned a source whose job another claim had just claimed.** `w99` got `4603fa00`
   at t=13075; `w8` had got the same source at t=12041 and its fenced UPDATE had returned that source's job `41b83e9e` at
   t=12517.
3. **The other claim's COMMIT lies inside the candidate statement.** `w99` began the statement at t=12182 and had its
   result at t=13075; `w8`'s COMMIT ran between t=12884 (end of its callback) and t=12987 (`claim` returned). One clock,
   one JVM. The order inside the server (snapshot, COMMIT, lock attempt) is not observed here; it follows from facts 2 and
   4 under the semantics of fact 8, and it is produced on purpose in section 5.
4. **The fenced UPDATE changed no row.** `w99 update source=4603fa00 -> NO ROW` at t=13684. Its sub-select
   (`Database.scala:558`) takes a new snapshot, on which job `41b83e9e` is Running with a lease of 300 s: not
   `Jobs.claimable` (`Database.scala:284-285`).
5. **The claim then left the owner.** `w99` asked owners `b` and `c` (no source) and returned `None`; it sent no second
   candidate statement for `a`. Code: `source.flatMap { … }` yields `None` for the owner and `collectFirst` goes on to the
   next owner (`Database.scala:535, 555, 566`). Two sources of `a` were neither locked nor claimed at that time:
   `696e1956`, which `w10` took at t=16348, and `9678a215`, whose job `e9a7b379` was still Queued, attempts 0, fence 0,
   without a lease 10 s later.
6. **Nothing else was blocked.** At the bound three backends wait for the test's advisory lock inside
   `INSERT INTO ch_annotation_partials`; no backend waits for a row, a transaction or a connection; no worker log has a
   line; three annotation requests were made. The fourth worker has ended, so no longer bound would change the outcome.
7. **Claims of one owner are not serialized.** Before its candidate statement a claim takes no lock that another claim
   of the owner waits for: `FOR SHARE` on the user and on the owner's target (`IndexProfiles.scala:40, 42`), a shared
   advisory lock of the owner's indexing preference (`IndexingPreferences.scala:80-82` through
   `ChronicleIndexing.locked`), and row locks with `SKIP LOCKED` (`Database.scala:521, 542`). Transactions run at
   READ COMMITTED: the server's default (`SHOW default_transaction_isolation` on the test cluster: `read committed`), and
   the transaction engine sets no other level (no `setTransactionIsolation` call in
   `shared/service-runtime/src/main/scala/ponygirls/runtime`).
8. **Why PostgreSQL returns the stale source.** The plan of the candidate statement (appendix A) is `Limit` over
   `LockRows` over a merge anti-join whose outer side scans `ch_sources` in primary-key order with a sub-plan on `ch_jobs`
   as its filter: the sub-plan reads `ch_jobs` on the statement's snapshot; `LockRows` then tries the row lock.
   `SKIP LOCKED` skips a row only when it "cannot be immediately locked" (SELECT(7) of PostgreSQL 18.7, "The Locking
   Clause", which also says "Skipping locked rows provides an inconsistent view of the data"). The other claim never changes the `ch_sources` row, it only
   locks it; after its COMMIT the row is unlocked and unchanged, so it is locked and returned as the snapshot qualified it.
   This is shown by the forced runs of section 5, not only read from documentation.
9. **Consequence in the case.** Three workers reach `continueAnnotation`; `waiting(…)==4` stays false; line 101 fails after
   10 s. This is the reported signature.

## 5. The interleaving forced

A throwaway case in the same suite (`DET …`, appendix B) forces the order snapshot of B, COMMIT of A, lock attempt of B
without changing a product statement:

- In a schema placed ahead of `pg_catalog` on the search path of the database's new sessions, a function
  `clock_timestamp()` with the volatility and cost of the built-in one. When it is called from a statement that starts with
  the candidate statement's text and its transaction is the first to get a token (an advisory transaction lock), it waits
  for a second advisory lock that the test holds; then it returns `pg_catalog.clock_timestamp()`.
- `Jobs.claimable` calls `clock_timestamp()` for a Running job (to compare its lease). So a candidate statement that
  meets a Running job of the owner waits there: after its snapshot, before any row lock. The arrangement has such a job:
  three sources of owner `a`, the job J0 of the lowest source id claimed by an ordinary claim first. In P4 the jobs
  claimed by the faster workers play that part.
- Claim B is started and waits inside its candidate statement (asserted through `pg_stat_activity`: one backend,
  `Lock`/`advisory`, the candidate statement's text). Claim A runs whole on the test's thread and commits: it takes J1. The
  test frees the lock. B's result and the jobs are asserted; then a third claim is made.

Output of one run on `98803263` (times in microseconds; `pool-2-thread-2` is B, `pool-1-thread-1` is A; S0 `9961d84a`
with J0 `3712b3d6`, S1 `bc359b92` with J1 `39289c78`, S2 `eaefaa2c` with J2 `9f05811d`):

```
while B waits: backend pid=3916882 state=active wait_event_type=Lock wait_event=advisory query=SELECT s.id,s.revision FROM ch_sources s WHERE s.owner=$1 AND NOT s.tombstone AND EXISTS(
claim A (whole, committed while B waits) -> Some(39289c78)
jobs after A: 3712b3d6 Running attempts=1; 39289c78 Running attempts=1; 9f05811d Queued attempts=0
claim B -> None
t=    4757 pool-2-thread-2  claim start
t=   10594 pool-2-thread-2  source? owner=a
t=   28516 pool-1-thread-1  claim start
t=   37867 pool-1-thread-1  source? owner=a
t=   39014 pool-1-thread-1  source owner=a -> Some(bc359b92)
t=   39907 pool-1-thread-1  update source=bc359b92 returned job=39289c78
t=   41310 pool-1-thread-1  claim returned Some(39289c78)
t=   43783 pool-2-thread-2  source owner=a -> Some(bc359b92)
t=   44769 pool-2-thread-2  update source=bc359b92 -> NO ROW
t=   48470 pool-2-thread-2  source owner=b -> None
t=   52405 pool-2-thread-2  source owner=c -> None
t=   52642 pool-2-thread-2  claim returned None
job source=eaefaa2c id=9f05811d state=Queued attempts=0 lease_until=None
a third claim, after B returned -> Some(9f05811d)
```

The case asserts: A took J1; B returned `None`; J0 and J1 Running with one attempt, J2 Queued with no attempt and no
lease; the third claim took J2. It held in 30 of 30 repetitions on `98803263` and in 30 of 30 on `572ff479`
(`DET_REPEAT=30`), and in the 2 single runs before them.

What this does and does not show. It shows that the claim's two statements return nothing for an owner with a free
claimable job when another claim commits between the candidate statement's snapshot and its lock attempt. The pause is
made by a function call the natural runs do not wait in; that the natural failures have this order inside the server is
inferred from facts 2 to 4 of section 4, which the forced runs reproduce exactly (same source returned twice, UPDATE
without a row, `None`, a Queued job left).

## 6. Whether today's fixture change matters

It does not, on two grounds.

**From the mechanism.** The race is between claims the case itself starts, through the service pool that `pooled` opens
after `CurrentIndexDatabase.withDatabase` has finished its reset (lines 33-38 of the suite). The candidate statement and
the fenced UPDATE read `ch_sources` and `ch_jobs` only; both fixtures empty both. The old fixture ran
`TRUNCATE ch_reindex_members,ch_reindex_requests,ch_sources,ch_mutations,ch_sessions,ch_groups CASCADE` and reset
`ch_owner_targets`; `PostgresAdapter.database` (its `empty`, `PostgresAdapter.scala:28-31`) truncates a superset and deletes
Chronicle's rows of `ponygirls_indexing_preferences`. By the foreign keys of the test database (`pg_constraint`, read on
the cluster of `98803263`), the tables that only the new fixture empties are `ch_collector_progress`, `ch_epochs`,
`ch_epoch_fragments`, `ch_epoch_messages`, `ch_epoch_raw`, `ch_epoch_records`, `ch_ingest_receipts`, `ch_tokens`,
`ch_uploads`, `ch_upload_parents` and `ch_upload_parts`; no table is emptied only by the old one. A fixture can therefore
neither create nor remove the interleaving; it could only move the claims' timing a little (for example through what the
claim reads of the revision after its UPDATE), which changes a probability, not the mechanism.

**From the rates.** Same instrumentation, same loop, overlapping periods on one host:

| | Runs | Failed | Rate | 95 % interval |
|---|---|---|---|---|
| `98803263` (new fixture) | 2000 | 46 | 2.30 % | 1.73 to 3.05 % |
| `572ff479` (old fixture) | 2000 | 43 | 2.15 % | 1.60 to 2.88 % |

Difference 0.15 percentage points (95 % interval −0.76 to +1.06); rate ratio 1.07 (0.71 to 1.61); Fisher's exact test,
two-sided, p = 0.83. These numbers exclude a doubling or a halving of the rate by the fixture change; they do not exclude
a change by a factor of up to about 1.6 in either direction. The failure exists with the old fixture (45 instrumented failures on
`572ff479`, all with the mechanism; forced there 30 of 30), which agrees with the records of 25 and 27 November.

## 7. Outside the test

The claim of the default order (`indexing.claimOrder` "source-id", `Core.scala:62`) has this property in production: with
two or more lanes claiming for one owner at the same time, a lane's claim can come back empty, or go to another owner,
while that owner has a free claimable job.

- Effect: no job is lost and no state is wrong. The lane treats the empty claim as idle and claims again after
  `idleDelay`, 1 s (`Models.scala:155, 727, 741`); the job is taken by that claim or by another lane before. If an owner
  later in the order has a claimable job, the lane takes that one, which departs once from the strict owner order that the
  claim-order spec describes (`docs/drafts/20261124-2138-indexing-claim-order-spec.md`, section 2). The lane's lock on the
  stale source lasts until the claim's transaction ends (milliseconds).
- When: lanes claim at the same time when they start together (`Worker.run` starts all lanes at once, `Models.scala:
  747-754`), when lanes that idle in phase find new work, or when two lanes finish attempts within a statement's time of
  each other. Its frequency in production was not measured.
- The claim-order spec states for today's order that a claim moves to the next owner when the job lock is skipped
  (section 2 of the spec). The case found here is the neighbouring one: the job is not locked, it is no longer claimable.
- The waiting order does not have the property: `ClaimOrder.probe` locks the candidate's job, re-evaluates the step's
  predicates on the locked row and, when they no longer hold or the fenced UPDATE changes no row, rolls back to a
  savepoint and runs the same step again on a fresh statement, at most `maxProbes` = 8 times
  (`ClaimOrder.scala:49, 146-188`). Read in the code, not run in this task.

It is a defect of liveness in the claim of today's order (a claim reports nothing while work is free), with a bounded cost
of one idle second of one lane per occurrence.

## 8. Options for a correction

The timing rule of `AGENTS.md`: "It is forbidden to lengthen a test timeout, shorten a production deadline, add retries,
filter cases or relax an assertion in order to obtain a pass."

**A. Product: the claim asks for the owner's next candidate when the fenced UPDATE changes no row.**
- Change: `PostgresArchive.claimHead` (`Database.scala:550-565`). Per owner, a bounded loop of candidate statement and
  fenced UPDATE instead of one of each; a source whose UPDATE changed no row is excluded from the claim's later candidate
  statements and its lock released through a savepoint. `ClaimOrder.select` and `probe` are the precedent in this code for
  each part (`Probe.Changed`, `Probe.Passed`, the excluded sources, `maxProbes`, the savepoint); the bound and the handling
  of a skipped job lock should follow it or share it.
- To decide with the owner of the claim-order spec: whether a skipped job lock (the case the spec describes for today's
  order as "next owner") also goes to the owner's next source, as in the waiting order, or only the case of a job that is
  no longer claimable.
- Test: a claim-level case that forces the stale candidate with a hook between the two statements, as
  `ClaimOrder.Race.afterCandidate` and `ClaimOrderConcurrencyTest` do for the waiting order (at the hook another
  connection claims the candidate's job; the claim must return the job of the next source). The search-path technique of
  section 5 needs no hook and can serve if a hook in `claimHead` is not wanted.
- Cost (an estimate): about 20 lines of product code and one case; `scripts/verify chronicle`. The claim path is shared
  by every worker, so the change needs the review a product change gets.
- Timing rule: not concerned; no test timing, arrangement or assertion changes. P4 stays as written and, with four one-shot
  claims for four free jobs, each claim then ends with a job (a stale source is one another claim has already taken, so it
  never hides a free one).
- Tried, throwaway (switch `P4_OPTION_A`, appendix B; the simplest form: the same candidate statement again, at most 8,
  no exclusion, no savepoint): 0 failures in 1000 runs of P4 (95 % interval 0 to 0.38 %), of which 29 had a fenced UPDATE
  without a row followed by a second candidate statement that claimed another job; in the forced run B takes J2 and the
  third claim finds nothing.

**B. Test arrangement: P4 starts its four workers one at a time.**
- Change: line 237 of the suite. Each `once` is started after the worker before it waits inside its `INSERT`
  (`eventually(…)(waiting(…)==i)`); the assertions and the bound stay.
- Cost: about 4 lines; the four candidate statements then start within about 101 ms at the median instead of about 9 ms.
- Timing rule: allowed as I read it. No timeout is lengthened (the added waits are the existing `eventually`, whose bound
  "only keeps a broken run from hanging"), no deadline shortened, no retry added, no case filtered, no assertion relaxed;
  the asserted state is the same. Its limit: it removes from the suites the one place where simultaneous one-shot claims of
  one owner meet, while the product keeps the property; it should come with a claim-level case that states the property
  (as it is, or corrected by A).
- Tried, throwaway (switch `P4_OPTION_B`, in the worktree of `572ff479`, whose product code and case are the same): 0
  failures in 1000 runs (95 % interval 0 to 0.38 %); in no run did a COMMIT fall inside another claim's candidate
  statement; a run took 0.59 s instead of 0.54 s.

**C. Test: let the workers claim until they have a job** (a loop around `once`, or lanes as `Worker.run` starts them).
Forbidden: it adds a retry to obtain a pass, and it would hide the property behind a 1 s wait in about 2 % of runs.

**D. Test: a longer bound, or `>=3` instead of `==4`.** Forbidden (a lengthened timeout, a relaxed assertion). A longer
bound could not help: the fourth worker has ended (fact 6).

**E. No change.** The case keeps failing at the rate of section 3 in this loop, and at whatever rate a full run has
(section 9).

**Recommendation: A**, in `claimHead`, which owns the selection and is where "a claim returns nothing only when no
claimable job is free" has to hold; the Worker's loop and the test are downstream of it. B only if A cannot be scheduled
while Chronicle's main code is being changed elsewhere, and then together with a case that records the property.

## 9. Not verified

- **The rate in a full run.** The loops run P4 alone, in one warm JVM or once per JVM, on a cluster nothing else uses. In
  `chronicle-backend-full` it is the fourth case of its suite, in a group of suites, beside up to 15 other groups and the
  other checks of a verify run. The rate there was not measured; today's one failure in the Nix check and the earlier
  "about 1 in 10" are not contradicted and not explained by the 1.7 to 2.3 % here. The loops were not run under a heavy
  host load.
- **That the earlier failures had this mechanism.** They have its signature (line 238, the 10 s bound); they were not
  instrumented. All 93 instrumented failures have the mechanism.
- **"Bimodal".** Not examined. One observation that may bear on it: when the four claims start, the service pool has about
  three connections and opens one more about every 36 ms (run 12: three backends with transactions from 16:25:28.57, seven
  more with `SET application_name` at 16:25:28.613, .649, .685, .720, .755, .791, .826), so how far the claims overlap
  depends on the pool's state at that moment. Whether this explains differing rates between commits or sessions was not
  tested.
- **The order inside the server in natural failures** (snapshot, COMMIT, lock attempt): inferred, section 5. The split of a
  candidate statement's 0.5 ms into parse, plan and execution was not measured.
- **PostgreSQL's documentation** beyond SELECT(7) of 18.7 (the manual's chapter on Read Committed) was not re-read; the
  sandbox has no network. The behaviour relied on is the one the forced runs show.
- **Production frequency and the waiting order's behaviour**: read in code, not run.
- **Other cases with the same expectation.** `PoolWiringTest` D7 (two cases, `PoolWiringTest.scala:92, 158`) also expects
  four concurrent `once` of one worker to claim four jobs of owner `a`. There three of the four shared permits are held
  while the claims run, so the claims' transactions cannot overlap; read, not run. No other case with several concurrent
  `once` for one owner was found by `grep` for `once.unsafeToFuture`, `List.fill(…)(…once…)` and `parSequence` in
  `chronicle/server/src/test`.
- **Option A as a design.** The trial is the simplest form and was run only against P4 and the forced case, not against
  the suites; `scripts/verify chronicle` was not run on it. Option B likewise ran only as the P4 loop.
- **Verification of this commit.** It adds one document and touches no service; no verify target was built.

## Appendix A: commands and the plan

Inside `nix develop .#chronicle`, from the repository root. The scripts under `debug/p4/` are throwaway (the directory is
ignored): `cluster-start.sh` repeats the cluster part of `chronicle/scripts/test-postgres.sh` for one cluster and prints
its JDBC URL; `analyze.py` counts the reports (its criteria are at the end of appendix B).

```
bash debug/p4/cluster-start.sh main                      # initdb, CREATE DATABASE chronicle, extensions, non-durable start
export CHRONICLE_TEST_JDBC=jdbc:postgresql://127.0.0.1:<port>/chronicle CHRONICLE_REQUIRE_POSTGRES=1
cd chronicle
P4_REPEAT=1000 ./scripts/sbt.sh 'testOnly chronicle.AnnotationContinuationPoolTest -- *P4*'    # a loop
DET_REPEAT=30  ./scripts/sbt.sh 'testOnly chronicle.AnnotationContinuationPoolTest -- *DET*'   # the forced case
P4_OPTION_A=1 P4_REPEAT=1000 ./scripts/sbt.sh 'testOnly chronicle.AnnotationContinuationPoolTest -- *P4*'
P4_OPTION_B=1 P4_REPEAT=1000 ./scripts/sbt.sh 'testOnly chronicle.AnnotationContinuationPoolTest -- *P4*'
python3 debug/p4/analyze.py <log>...                     # counts, the pattern's criteria, intervals
```

The logs of the loops, the scripts and the patch of appendix B are copied to `/tmp/p4-intermittent-98803263/` (not kept
in the repository; they last as long as `/tmp` does).

The candidate statement's plan in the forced case's state (three sources of `a`, literals for its parameters,
`EXPLAIN (COSTS OFF)` on a session with the default search path, PostgreSQL 18.7):

```
Limit
  ->  LockRows
        ->  Merge Anti Join
              Merge Cond: (s.id = o.session_id)
              Join Filter: (o.revision < s.revision)
              ->  Index Scan using ch_sources_pkey on ch_sources s
                    Filter: ((NOT tombstone) AND (owner = 'a'::text) AND EXISTS(SubPlan 1))
                    SubPlan 1
                      ->  Index Scan using ch_jobs_session_id_revision_profile_key on ch_jobs j
                            Index Cond: ((session_id = s.id) AND (revision = s.revision) AND (profile = '…'::text))
                            Filter: (the expression of Jobs.claimable)
              ->  Index Scan using ch_jobs_running on ch_jobs o
                    Index Cond: (profile = '…'::text)
                    Filter: (state = 'Running'::text)
```

## Appendix B: the throwaway instrumentation

Not committed. `git apply` on `98803263` or `572ff479` restores it. It holds: the trace in `claimHead` (`ClaimTrace`); the
switch for option A; in the suite, P4 with its trace and its report at the bound, registered `P4_REPEAT` times, with the
switch for option B; the forced case `DET`. The loop "product and case unmodified" of section 3.2 used neither: only the
case's registration was wrapped in `(1 to P4_REPEAT).foreach(… test(s"… #$repetition") { … })`. To extract the patch:
the lines between the fence that follows and its end.

```diff
diff --git a/chronicle/server/src/main/scala/chronicle/Database.scala b/chronicle/server/src/main/scala/chronicle/Database.scala
index 60007535..cd55242c 100644
--- a/chronicle/server/src/main/scala/chronicle/Database.scala
+++ b/chronicle/server/src/main/scala/chronicle/Database.scala
@@ -199,6 +199,14 @@ object Database {
     }
   }
 }
+/** THROWAWAY instrumentation (P4 diagnosis): what each claimHead did, on one monotonic clock. */
+private[chronicle] object ClaimTrace {
+  final case class Event(thread: String,at: Long,what: String)
+  val events=new java.util.concurrent.ConcurrentLinkedQueue[Event]()
+  val optionA: Boolean = sys.env.contains("P4_OPTION_A")
+  def add(what: String): Unit = { events.add(Event(Thread.currentThread().getName,System.nanoTime(),what)); () }
+  def traced[A](what: String)(run: => Option[A]): Option[A] = { add(s"$what ?"); val value=run; add(s"$what -> ${if(value.isEmpty) "NO ROW" else "row"}"); value }
+}
 object Sql {
   type Param = String | Int | Long | Boolean | UUID
   def bind(p: PreparedStatement, args: Seq[Param]): Unit = args.zipWithIndex.foreach { case (a,i) => a match {
@@ -532,7 +540,7 @@ final class PostgresArchive(private[chronicle] val db: Database, config: Config,
     val placeholders=profiles.toList.sorted.map(_ => "?").mkString(",")
     val allowed=ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,"t.owner")
     val owners=Sql.rows(c,s"SELECT t.owner FROM ch_owner_targets t JOIN ch_users u ON u.id=t.owner AND u.enabled WHERE t.profile IN($placeholders)${scoped._1} AND $allowed ORDER BY t.owner",(profiles.toList.sorted++scoped._2)*)(_.getString(1))
-    owners.iterator.map { owner =>
+    val result=owners.iterator.map { owner =>
       OwnerTargets.eligible(c,owner).filter(target => profiles.contains(target.profile)).flatMap { target =>
         val eligibility=ChronicleIndexing.locked(c,db.indexingDefaultEnabled,owner)
         Option.when(eligibility.enabled)(target -> eligibility.epoch)
@@ -547,23 +555,34 @@ final class PostgresArchive(private[chronicle] val db: Database, config: Config,
         // (supersedeEndedLeases ended those whose lease ended). Without the large-job permit, a claim passes by a job
         // deferred to the lane with it (Queued with its window count: only a deferral records one while it is queued) and
         // a large one whose lease ended. No job is refused for its size (ingest-limits spec §5.2.7).
+        // THROWAWAY option A (P4 diagnosis, P4_OPTION_A set): the candidate statement again, on a fresh snapshot, when the
+        // fenced UPDATE changes no row; at most ClaimOrder.maxProbes candidate statements per owner.
+        def candidate(left: Int): Option[Claim] = {
+        ClaimTrace.add(s"source? owner=$owner")
         val source=Sql.one(c,s"""SELECT s.id,s.revision FROM ch_sources s WHERE s.owner=? AND NOT s.tombstone AND EXISTS(
           SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=? AND ${Jobs.claimable("j",epoch)})
           AND NOT EXISTS(SELECT 1 FROM ch_jobs o WHERE o.session_id=s.id AND o.revision<s.revision AND o.profile=? AND o.state='Running')
           AND (? OR NOT EXISTS(SELECT 1 FROM ch_jobs d WHERE d.session_id=s.id AND d.revision=s.revision AND d.profile=? AND (d.total_windows>? OR ${Jobs.sized("d")})))
           ORDER BY s.id FOR UPDATE OF s SKIP LOCKED LIMIT 1""",owner,target.profile,target.profile,large==LargeJobs.Admitted,target.profile,LargeJobs.windows)(r => (r.getObject(1,classOf[UUID]),r.getInt(2)))
+        ClaimTrace.add(s"source owner=$owner -> ${source.map(_._1)}")
         source.flatMap { (id,revision) =>
-          Sql.one(c,s"""UPDATE ch_jobs SET state='Running',attempts=attempts+CASE WHEN ${Jobs.invalidated("ch_jobs",epoch.toString)} THEN 0 ELSE 1 END,
+          val claimed=ClaimTrace.traced(s"update source=$id")(Sql.one(c,s"""UPDATE ch_jobs SET state='Running',attempts=attempts+CASE WHEN ${Jobs.invalidated("ch_jobs",epoch.toString)} THEN 0 ELSE 1 END,
             indexing_epoch=?,fence=fence+1,lease_until=clock_timestamp()+make_interval(secs=>?),completed_windows=0,total_windows=NULL
             WHERE id=(SELECT id FROM ch_jobs WHERE session_id=? AND revision=? AND profile=? AND ${Jobs.claimable("ch_jobs",epoch)} FOR UPDATE SKIP LOCKED LIMIT 1)
             RETURNING id,fence,run_id,transient_range""",epoch,leaseSeconds,id,revision,target.profile) { row =>
             val range=Option(row.getObject("transient_range",classOf[java.lang.Integer])).map(_.intValue)
+            ClaimTrace.add(s"update source=$id returned job=${row.getObject("id",classOf[UUID])}")
             val (snap,binding,messages)=claimedSnapshot(c,id,revision)
             Claim(row.getObject("id",classOf[UUID]),id,revision,row.getLong("fence"),target.profile,snap,owner,target.epoch,row.getObject("run_id",classOf[UUID]),binding,messages,new ClaimAttempt(range),epoch)
-          }
+          })
+          if(claimed.isEmpty && left>1 && ClaimTrace.optionA) candidate(left-1) else claimed
+        }
         }
+        candidate(ClaimOrder.maxProbes)
       }
     }.collectFirst { case Some(claim) => claim }
+    ClaimTrace.add(s"claimHead body done -> ${result.map(_.jobId)}")
+    result
   }
   /** The claimed revision for indexing (ingest-limits spec §5.2.1): its envelope, binding and the reader of its messages.
     * No message is decoded here: the claim transaction locks the source row FOR UPDATE, which the source's next revision
diff --git a/chronicle/server/src/test/scala/chronicle/AnnotationContinuationPoolTest.scala b/chronicle/server/src/test/scala/chronicle/AnnotationContinuationPoolTest.scala
index 626bbcd3..774306f9 100644
--- a/chronicle/server/src/test/scala/chronicle/AnnotationContinuationPoolTest.scala
+++ b/chronicle/server/src/test/scala/chronicle/AnnotationContinuationPoolTest.scala
@@ -225,7 +225,12 @@ final class AnnotationContinuationPoolTest extends munit.FunSuite {
     } finally { gateHolders.foreach(_.free()); executor.shutdown() }
   }}
 
-  test("P4 lease renewal on the renewal permit while four lanes' continueAnnotation transactions hold the four shared permits: a short background transaction times out, the renewal completes; then the four chains finish") { pooled() { (config,fixtureDb,fixtureArchive,service,archive) =>
+  // THROWAWAY instrumentation (P4 diagnosis): the case's arrangement and assertions are unchanged; the claims are traced
+  // and, when the bound is hit, the jobs and the backends are printed. P4_REPEAT=n registers the case n times.
+  private def p4Rows(db: Database,sql: String): List[String] = db.transaction(c => Sql.rows(c,sql) { r =>
+    (1 to r.getMetaData.getColumnCount).map(i => s"${r.getMetaData.getColumnLabel(i)}=${r.getString(i)}").mkString(" ")
+  })
+  private def p4(run: Int): Unit = pooled() { (config,fixtureDb,fixtureArchive,service,archive) =>
     val executor=Executors.newCachedThreadPool()
     val other=fixtureArchive.ingest("c",source)
     val claimed=archive.claim(archive.knownProfiles,ClaimScope.Owner("c"),300,LargeJobs.Admitted).getOrElse(fail("a claim"))
@@ -234,8 +239,44 @@ final class AnnotationContinuationPoolTest extends munit.FunSuite {
     try stalling(executor,fixtureDb,"ch_annotation_partials","INSERT") { lock =>
       val receipts=List.fill(4)(fixtureArchive.ingest("a",source))
       val provider=new Provider(keptThenWhole)
-      val runs=List.fill(4)(worker(archive,config,provider,leases=leases).once.unsafeToFuture())
-      eventually("four continueAnnotation transactions wait inside, each on a shared permit")(waiting(fixtureDb,"INSERT INTO ch_annotation_partials")==4)
+      ClaimTrace.events.clear()
+      val traced=new ForwardingArchive(archive) {
+        override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = {
+          ClaimTrace.add("claim start")
+          try { val value=super.claim(profiles,scope,lease,large); ClaimTrace.add(s"claim returned ${value.map(_.jobId)}"); value }
+          catch { case error: Throwable => ClaimTrace.add(s"claim threw $error"); throw error }
+        }
+      }
+      val logs=List.fill(4)(new WorkerLog)
+      val started=System.nanoTime()
+      // THROWAWAY option B (P4_OPTION_B set): the four one-shot workers started one at a time, each after the one before
+      // waits inside its continueAnnotation.
+      val runs=if(sys.env.contains("P4_OPTION_B")) logs.zipWithIndex.map { (log,i) =>
+        val run=worker(traced,config,provider,log,leases).once.unsafeToFuture()
+        eventually(s"${i+1} continueAnnotation transactions wait inside, each on a shared permit")(waiting(fixtureDb,"INSERT INTO ch_annotation_partials")==i+1)
+        run
+      } else logs.map(log => worker(traced,config,provider,log,leases).once.unsafeToFuture())
+      def report(outcome: String): Unit = {
+        val out=new StringBuilder
+        def line(text: String): Unit = { out.append(s"P4TRACE run=$run $text\n"); () }
+        line(s"OUTCOME $outcome")
+        val sources=fixtureDb.transaction(c => Sql.rows(c,"SELECT j.id,j.session_id FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE s.owner='a' ORDER BY j.session_id")(r => r.getString(1) -> r.getString(2)))
+        sources.zipWithIndex.foreach { case ((job,source),i) => line(s"owner-a source#$i=$source job=$job ingestOrder=${receipts.indexWhere(_.jobId.toString==job)}") }
+        ClaimTrace.events.asScala.toList.sortBy(_.at).foreach(e => line(f"t=${(e.at-started)/1000}%7d us ${e.thread}%-28s ${e.what}"))
+        if(outcome!="pass") {
+          line(s"futures ${runs.map(_.value)}")
+          logs.zipWithIndex.foreach { (log,i) => log.lines.foreach(text => line(s"workerlog#$i $text")) }
+          p4Rows(fixtureDb,"SELECT j.id,j.session_id,s.owner,j.state,j.attempts,j.fence,j.lease_until,j.error,j.waiting_since FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id ORDER BY s.owner,j.session_id").foreach(text => line(s"job $text"))
+          p4Rows(fixtureDb,"SELECT pid,state,wait_event_type,wait_event,backend_xid,xact_start,query_start,state_change,left(regexp_replace(query,'\\s+',' ','g'),110) AS query FROM pg_stat_activity WHERE datname=current_database() ORDER BY pid").foreach(text => line(s"backend $text"))
+          p4Rows(fixtureDb,"SELECT pid,locktype,mode,granted,relation::regclass AS relation,classid,objid,transactionid,virtualxid FROM pg_locks WHERE NOT granted OR locktype IN('advisory','tuple','transactionid') ORDER BY pid").foreach(text => line(s"lock $text"))
+          line(s"partials ${p4Rows(fixtureDb,"SELECT job_id,covered_fragments FROM ch_annotation_partials")}")
+          line(s"asked ${provider.seen}")
+        }
+        print(out.result()); Console.flush()
+      }
+      try eventually("four continueAnnotation transactions wait inside, each on a shared permit")(waiting(fixtureDb,"INSERT INTO ch_annotation_partials")==4)
+      catch { case error: Throwable => report("FAIL-BOUND"); throw error }
+      report("pass")
       assertEquals(intercept[RuntimeFailure](service.background.transactionWithin(Deadline.now+200.millis)(_ => ())).code,"admission-timeout")
       val renewed=archive.renew(claimed,300)
       assert(renewed,"renewed while continuation work holds every shared permit")
@@ -244,6 +285,93 @@ final class AnnotationContinuationPoolTest extends munit.FunSuite {
       assertEquals(receipts.map(receipt => (job(fixtureDb,receipt.jobId).state,ledger(fixtureDb,receipt.jobId))),List.fill(4)(("Complete",List("continued","accepted(1)"))))
       assertEquals(job(fixtureDb,other.jobId).state,"Running")
     } finally executor.shutdown()
+  }
+  private val p4Name="P4 lease renewal on the renewal permit while four lanes' continueAnnotation transactions hold the four shared permits: a short background transaction times out, the renewal completes; then the four chains finish"
+  sys.env.get("P4_REPEAT").map(_.toInt) match {
+    case None => test(p4Name)(p4(0))
+    case Some(count) => (1 to count).foreach(i => test(s"$p4Name #$i")(p4(i)))
+  }
+
+  // THROWAWAY (P4 diagnosis): the interleaving forced, with the product's statements unchanged. In the sessions of the
+  // service pool `clock_timestamp()` resolves to a function of a schema ahead of pg_catalog on the search path; called by a
+  // claim's candidate statement (claimHead's `SELECT s.id,s.revision FROM ch_sources s ...`), it makes the first transaction
+  // that gets a token wait for an advisory lock the test holds, then returns pg_catalog's value. The candidate statement
+  // calls it when it evaluates `Jobs.claimable` of a Running job (its lease), here a job of the same owner claimed before.
+  (1 to sys.env.get("DET_REPEAT").fold(1)(_.toInt)).foreach { repetition => test(s"DET a claim returns nothing while a claimable job of the same owner exists: another claim commits between the candidate statement's snapshot and its row lock #$repetition") {
+    CurrentIndexDatabase.withDatabase { (fixture,fixtureDb,fixtureArchive) =>
+      val token=73301L; val pause=73302L
+      def ddl(sql: String): Unit = fixtureDb.transaction { c => Using.resource(c.createStatement())(_.execute(sql)); () }
+      def unhook(): Unit = {
+        ddl("DO $do$ BEGIN EXECUTE format('ALTER DATABASE %I RESET search_path',current_database()); END $do$")
+        ddl("DROP SCHEMA IF EXISTS p4hook CASCADE")
+      }
+      unhook()
+      ddl("CREATE SCHEMA p4hook")
+      ddl(s"""CREATE FUNCTION p4hook.clock_timestamp() RETURNS timestamptz LANGUAGE plpgsql VOLATILE COST 1 AS $$f$$
+        BEGIN
+          IF current_query() LIKE 'SELECT s.id,s.revision FROM ch_sources s WHERE s.owner=%' AND pg_try_advisory_xact_lock($token) THEN
+            PERFORM pg_advisory_xact_lock_shared($pause);
+          END IF;
+          RETURN pg_catalog.clock_timestamp();
+        END $$f$$""")
+      ddl("DO $do$ BEGIN EXECUTE format('ALTER DATABASE %I SET search_path = p4hook, pg_catalog, public',current_database()); END $do$")
+      val executor=Executors.newCachedThreadPool()
+      try {
+        val config=production(fixture,true)
+        Using.resource(Database.service(config,IndexProfileCatalog.current(config))) { service =>
+          val archive=new PostgresArchive(service.background,config)
+          def out(text: String): Unit = { println(s"P4DET $text"); Console.flush() }
+          def claim(): Option[Claim] = {
+            ClaimTrace.add("claim start")
+            val value=archive.claim(archive.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted)
+            ClaimTrace.add(s"claim returned ${value.map(_.jobId)}"); value
+          }
+          val hooked=service.background.transaction(c => Sql.one(c,"SELECT 'clock_timestamp'::regproc::oid::regprocedure::text||' / '||current_setting('search_path')")(_.getString(1)).get)
+          out(s"service pool sessions resolve clock_timestamp() to: $hooked")
+          List.fill(3)(fixtureArchive.ingest("a",source))
+          def jobs(): List[(String,String,String,Int,Option[String])] = fixtureDb.transaction(c => Sql.rows(c,"SELECT j.session_id,j.id,j.state,j.attempts,j.lease_until::text FROM ch_jobs j ORDER BY j.session_id")(r => (r.getString(1),r.getString(2),r.getString(3),r.getInt(4),Option(r.getString(5)))))
+          val queued=jobs(); val s0=queued(0); val s1=queued(1); val s2=queued(2)
+          out(s"sources in id order: S0=${s0._1} (job J0=${s0._2}) S1=${s1._1} (job J1=${s1._2}) S2=${s2._1} (job J2=${s2._2})")
+          // J0 Running with a lease: an ordinary claim, committed. Nothing is paused: the test does not hold the pause lock yet.
+          val first=claim().map(_.jobId.toString)
+          assertEquals(first,Some(s0._2),"the first claim takes the job of the lowest source id")
+          ClaimTrace.events.clear()
+          val started=System.nanoTime()
+          // The pause lock held: the next candidate statement that evaluates J0's lease waits inside, after its snapshot.
+          val lock=new Held(executor,f => fixtureDb.transaction { c => Sql.exec(c,"SELECT pg_advisory_xact_lock(?)",pause); f(c) })
+          val (a,b)=try {
+          val b=executor.submit((() => claim()): java.util.concurrent.Callable[Option[Claim]])
+          eventually("claim B waits inside its candidate statement")(waiting(fixtureDb,"SELECT s.id,s.revision FROM ch_sources s WHERE s.owner=")==1)
+          p4Rows(fixtureDb,"SELECT pid,state,wait_event_type,wait_event,left(regexp_replace(query,'\\s+',' ','g'),90) AS query FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'").foreach(text => out(s"while B waits: backend $text"))
+          p4Rows(fixtureDb,"SELECT a.pid,l.locktype,l.mode,l.granted,l.relation::regclass AS relation,l.tuple,l.objid FROM pg_locks l JOIN pg_stat_activity a USING(pid) WHERE a.wait_event='advisory' AND (l.locktype IN('tuple','advisory') OR l.mode='RowShareLock') ORDER BY l.locktype").foreach(text => out(s"while B waits: B's lock $text"))
+          val profile=config.profile
+          p4Rows(fixtureDb,s"""EXPLAIN (COSTS OFF) SELECT s.id,s.revision FROM ch_sources s WHERE s.owner='a' AND NOT s.tombstone AND EXISTS(
+            SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile='$profile' AND ${Jobs.claimable("j",0L)})
+            AND NOT EXISTS(SELECT 1 FROM ch_jobs o WHERE o.session_id=s.id AND o.revision<s.revision AND o.profile='$profile' AND o.state='Running')
+            AND (true OR NOT EXISTS(SELECT 1 FROM ch_jobs d WHERE d.session_id=s.id AND d.revision=s.revision AND d.profile='$profile' AND (d.total_windows>${LargeJobs.windows} OR ${Jobs.sized("d")})))
+            ORDER BY s.id FOR UPDATE OF s SKIP LOCKED LIMIT 1""").foreach(text => out(s"plan of the candidate statement (literals for its parameters): $text"))
+          // Claim A runs whole and commits while B waits: it takes J1.
+          val a=claim().map(_.jobId.toString)
+          out(s"claim A (whole, committed while B waits) -> $a")
+          out(s"jobs after A: ${jobs().map(j => s"${j._2.take(8)} ${j._3} attempts=${j._4}").mkString("; ")}")
+          (a,b)
+          } finally lock.free()
+          val result=b.get(30,TimeUnit.SECONDS).map(_.jobId.toString)
+          out(s"claim B -> $result")
+          ClaimTrace.events.asScala.toList.sortBy(_.at).foreach(e => out(f"t=${(e.at-started)/1000}%8d us ${e.thread}%-28s ${e.what}"))
+          val after=jobs()
+          after.foreach(j => out(s"job source=${j._1} id=${j._2} state=${j._3} attempts=${j._4} lease_until=${j._5}"))
+          val next=claim().map(_.jobId.toString)
+          out(s"a third claim, after B returned -> $next")
+          if(ClaimTrace.optionA) assertEquals((a,result,after.map(j => (j._3,j._4,j._5.isEmpty)),next),
+            (Some(s1._2),Some(s2._2),List(("Running",1,false),("Running",1,false),("Running",1,false)),None),
+            "option A: A took J1; B asked for a candidate again and took J2; nothing is left for the next claim")
+          else assertEquals((a,result,after.map(j => (j._3,j._4,j._5.isEmpty)),next),
+            (Some(s1._2),None,List(("Running",1,false),("Running",1,false),("Queued",0,true)),Some(s2._2)),
+            "A took J1; B returned nothing although J2 was Queued, never attempted and not held; the next claim took J2")
+        }
+      } finally { executor.shutdown(); unhook() }
+    }
   }}
 
   /** Known limit (the pool tip's guarantee, kept for this landing set; a later fix unit RENEW-LOCK): renewal ADMISSION is
```

The criteria of the analysis (`analyze.py`, throwaway): a run is a failure when its report says so; a failure has the
pattern when one thread has a fenced UPDATE without a row for a source that another thread's fenced UPDATE returned a job
for, that thread's interval from the end of its callback to the return of `claim` intersects the first thread's candidate
statement, and the first thread's claim returned `None`. A passing run is counted as overlapping when such an intersection
exists for any pair of threads. Intervals are Wilson score intervals; the difference's interval is the normal
approximation; the ratio's is the log-normal one.

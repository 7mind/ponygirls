# Unit U7c: the count before a change of the embedding space. Outline (part A, 2026-12-06)

For the coordinator's rulings. Branch `agent/em-count` at `444b7e5de`; code is cited at that commit, under
`chronicle/server/src/main/scala/chronicle/` unless a path is given. "The specification" is
`docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md`, and "15.1" its starting text for this unit.
**Read:** both briefs; the specification's 2, 3.1 to 3.4, 4.1 to 4.9, 6.2, 6.3, 7, 8, U7.R27, U7.R28, U7.R31, 11,
12, 14 and 15.1; the code cited; the build plan and slice S3 of the build log; the readings cited. **Not run:** no
suite, no sbt, no PostgreSQL; the statements of point 10 were executed nowhere. **[O]** observed in this tree or its
history; **[M n]** reading n of the team's database; **[I]** inferred; **[N]** not established. Each point is a
**Position**, or **Options** with the recommended one first.

## 1. A publication under a profile that is not registered (the reviewer's first point)
**[O]** The retargeting tests "published under the deployment's profile at its head" by the profile's id alone
(`EmbeddingSpaceChange.scala:102`) and "published under the annotation identity" through the registry (`:98-99`); a
generation's profile needs no registry row (`chronicle/migrations/001.sql:12`). So a source whose head is published
under an unregistered profile X, its head's job under the earlier target unfinished or `Failed`, gets no job where
the destination is X, and otherwise a queued job without an expected window, or the carried failure. **[I]** For a
destination that no stored row names, the count reads its id and space nowhere else. **How many: [O]** nothing in
the server deletes a registry row, and a claim, which is what publishes, refuses an unregistered profile
(`Database.scala:478`); **[M 05, M 32]** every published generation of the team's database was of one registered
profile; **[M 33]** 227 `Failed` jobs there are of an unregistered one. Reading c1 counts them again.

| Option | What the count says with the destination unknown (point 6) | Cost |
|---|---|---|
| **(a) recommended** | Such a source is in a class of its own, `unregistered`, with the sentence above; every other class holds for every destination that no row names. Empty when the destination is known. A return to a registered earlier profile (7.2; C14's "upper bound") is counted exactly once the configuration resolves to that profile | an eighth class; one fixture session; the case of point 5 for both destinations |
| (b) | It is classed for a destination that no row names (15.1's "a profile that no row is of"), and the number of such sources is printed beside the classes | none; the classes are wrong for one destination and do not say so |
| (c) | The command is given the destination (a manifest, a second configuration) | C14 reversed: the count waits for the new model's identity and makes a profile in a second way |

## 2. An owner that no claim asks (the second point)
**[O]** A claim asks only owners whose user row is enabled and whose indexing is on (`Database.scala:484-489`;
`ClaimOrder.scala:107-112`); the retargeting selects by the target alone (`EmbeddingSpaceChange.scala:59-61`). Such
an owner is retargeted, its jobs wait, and its sessions are in no reader's view (the specification's 4.8, 6.3).

| Option | Where the owner appears | Cost |
|---|---|---|
| **(a) recommended** | Its own line with `indexing=off` (the user disabled, or indexing off for it) and the same classes: what its jobs do once it is asked again. Two total lines, of the owners that a claim asks and of the others, both always printed. The flag is the claim's predicate (`ChronicleIndexing.scala:10-11`, `ch_users.enabled`), read with the list | one read; the flag is of the count's moment, and a start projects the declared users before it retargets (`PostgresLifecycle.scala:220-231`) |
| (b) | One line with the number of its live sources; no walk | less to read; what a change does to them when the owner returns stays unknown |
| (c) | As 15.1, with the flag only | an operator who reads the one total takes sessions for embedded again that no job embeds |

## 3. One snapshot for a session's reads (the third point)
**[O]** Every function of U7 that the count calls takes the caller's connection (`PublishedDecisions.scala`
throughout); the units that open one are the port's (`Database.scala:676-687`), which the count does not call. The
reader that opens its own is not U7's code: `StoredMessages`, at three places (`RevisionContent.scala:130-136`),
each setting the planner for the rest of its transaction (`:29-32`, `:140`). **Position:** the unit's connection
carries the session's row of U7.R1 and U7.R5, its head's layout, what is published, every message, every probe.

| Option | The messages | Cost |
|---|---|---|
| **(a) recommended** | `StoredMessages` is given how a read runs, in the place of `db`: a transaction of its own under a claim, the unit's connection in the count | its constructor and two callers (`Database.scala:544`; `OversizeGuardTest.scala:198` of the test tree); nothing in U7's files. In the count a large message is decoded inside the unit, and `enable_sort=off` holds for the whole unit: part B measures the probes under it |
| (b) | A reader of the count's own over the same statements | a second implementation of the batching (`:120-136`, `:151-171`), against point 5 |
| (c) | No binding | a purge between two reads fails the walk `stale-claim` (`:149-170`); a session's row and its text are of different moments |

## 4. How long a snapshot and its locks last; a unit that fails (the fourth and fifth points)
**Position.** A snapshot begins with a session's first statement and ends with that session's unit, and with it the
`ACCESS SHARE` locks of the relations which that unit read. Nothing is held from one session to the next, or from
the list to the first: the walk as a whole holds nothing. The longest hold is the unit of the session with the most
expected windows. For that long a vacuum keeps what died since (15.1); **[I, not run]** a statement that asks for
one of those relations exclusively (a start's migrations, DDL) waits, and later statements on that relation queue
behind it; a concurrent index build (U7.R7's command) waits for a unit older than its last phase.

| Question | Option | Cost |
|---|---|---|
| A bound of one unit | **(a) recommended.** None beyond the deployment's limits of a statement, a lock and an idle transaction (`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcConfig.scala:14-16`, `JdbcTransactionEngine.scala:241-256`), as 15.1 | part B reports the unit of a session of more than 1,000 windows; reading c3 says how large the largest is |
| | (b) A deadline, a named constant; the session is then `notWalked` | a session beyond it makes every count incomplete; a unit under a deadline cannot set its isolation or read-only state on the connection (`GuardedConnection.scala:69-71` beside them) |
| A unit that fails. **[O]** The store's failures arrive classified (`PostgresFailures.scala:38-50`); the walk's own code raises `internal` and other codes (`RevisionContent.scala:81`, `:127`, `:149-170`; `ProblemPassages.scala:118`, `:190`) | **(a) recommended.** By what failed. A statement that ran or waited too long (`DeadlineExceeded`, `LockTimeout`): `notWalked`, counted by the two reasons, and the command goes on. Any other failure of the store: the command ends at once with the one line of a failed command. A failure of the walk's own code, which the session's job meets at the same place: `faulty`, with one line for each code (`internal` ends the worker, `Models.scala:983`; `index-budget-exceeded` fails the job for good, `FailureRecord.scala:18`) | two fields and one kind of line; a lost connection ends the run, which is then made again |
| | (b) As 15.1: every failure of the store is `notWalked`, `faulty` is its three causes, and any other error ends the command | with the database gone, one wait of the pool for each remaining session; with one session beyond the indexing budget the count never completes |
| | In both: `notWalked` above 0 gives the last line `incomplete` and a failure status; nothing is tried again | a session that is not walked on every run is reported to the owner: the same limits bound its job's reads |

## 5. "The classes are the server's", against the code
**Position.** The count is PostgreSQL's alone, a module beside `EmbeddingSpaceChange` reached through
`PostgresLifecycle.Command` (`PostgresLifecycle.scala:351-358`), no member of a port. 15.1's "division of the port"
is not needed: the finding is apart from the recording already (`PublishedDecisions.scala:154-161`, `:207-211`). In
the way: the finding takes a `Claim` and a registered destination. Each row changes code that the reviews of U7's
groups approved and is the coordinator's ruling; an eighth change, of older code, is point 3's.

| | Function | Callers | The count needs | The change |
|---|---|---|---|---|
| 1 | `EmbeddingSpaceChange.selection` (`:59-61`) | `retarget` (`:158`) | U7.R1 for a destination given by four values (profile id, space id, policy, descriptor), registered or not | the destination's relation `n` becomes a part with two forms: the registered row (the start, its text as today) and the values |
| 2 | `statement` (`:91-136`) | `retarget` (`:162`) | its `heads` (`:96-102`) for one source, and the row of U7.R5, which `made` states in four `CASE`s and a `WHERE` (`:118-124`) | cut into named parts, `heads(scope)` as `IndexCheckpoints.removal(scope)` is (`IndexCheckpoints.scala:389`, `:421-422`) and the row's state as one expression, composed to the text of today |
| 3 | `PublishedDecisions.verified` (`:50-57`) | `IndexCheckpoints.referenced` (`:288`); `held` (`:134`, `:144`); `byContent` (`:195`); two cases of the test tree (`IndexCheckpointsTest.scala:339`, `WindowReuseTest.scala:485`) | U7.R10's conditions without a claim | takes the two values it reads of the claim: the session, and a registered profile of the annotation identity (the count gives the owner's earlier target). Its statement stays |
| 4 | `held` (`:131-150`), `publishedDecision` (`:154-161`) | `publishedDecision`; `read` (`:223`, `:226`) | the published decision for a window's index and input, or what stood in its place | the same two values; `publishedDecision` takes the index and the input, all it reads of the key (`:156-158`), and is no longer private |
| 5 | `publication` (`:73-77`) | `read` (`:223`) | "of another space" than a destination that may have no registry row | answers the publication's space and the claim's; the comparison moves to `read`. One column more in its statement |
| 6 | `published` (`:84-93`) | `PostgresArchive.publishedContent` (`Database.scala:684`) | the same answer for a job that does not exist yet | takes its six values; the count gives a job and a run that no row names, as U7.R5 gives a new job a new run |
| 7 | the window's input | `Models.scala:487`, `:644` | the same value | one function of `ProblemPassages`, called at the three places |

As they are: `RevisionContent.resolve`, `claimed`; `ProblemPassages.Source.next`, `decode`, `accept`
(`ProblemPassages.scala:122`, `:385`, `:189`); `PublishedContent.covers` (`IndexCheckpoints.scala:85`). Not called:
`IndexCheckpoints.decision`, `PublishedDecisions.read` (`IndexCheckpoints.scala:354-358`): they begin with the run's
own work and the guard `secondSpace`, false before a change and true for every job a retargeting queues **[I]**.
**The case that holds the count and the start together** is 15.1's first: on one fixture the count, then a start
under the destination and the worker; each owner selected is retargeted, each session's class is its job's row after
the start and its end after the worker; for an unknown, a registered and a known unregistered destination. Rows 1
and 2 are one text by construction; the case holds what is composed around them.

## 6. `pending` and `new-space`; a database without migration 040

| Question | Position |
|---|---|
| Do both exist | Yes, as one evaluation with the destination by values (point 5, rows 1 and 2). `pending`: U7.R1, by values, selects an owner for the profile that the command resolved, which is then the destination. `new-space`: it selects none, and the destination is a profile of that policy and descriptor whose id and space no row has. For an unregistered destination the two differ in the sessions of point 1 alone |
| Why by values | **[O]** `selection` joins the destination's registered row (`EmbeddingSpaceChange.scala:60`). Where the service already reports another manifest, or a declared block was edited, no start has registered it: the built statement selects nobody, and 15.1's own rule would say `new-space` of a known destination |
| What the command resolves | **[O]** As `migrate` does (`Main.scala:104-119`; `EmbeddingIdentity.scala:159-164`): a kept or an adopted manifest, or the saved one while the service cannot be asked. The first line says which |
| The amendments B3 to B8 | B4 and B5 fix the reasons as the values of `UnmatchedDecision` (`IndexCheckpoints.scala:55-78`): `chain` is "no governing version". B7: the count says nothing of U7.R7's gate; a start that it refuses retargets nothing. B3, B6 and B8 touch nothing that the count reads |
| Without migration 040 | **[O]** Nothing that the count calls names a table of U7.R31: `ch_run_continuations` is read by step 3 alone (`PublishedDecisions.scala:166-171`), the record by the start (`EmbeddingSpaceChange.scala:52`), the ledger only where it exists (`EmbeddingIdentity.scala:49-50`). So it answers there with the same lines. It refuses `migration-required` without ledger row 32, the newest migration whose objects it reads, as the reseed does without row 33 (`ClaimOrderSeed.scala:28-30`). **[I]** What a start does before it retargets changes no row that U7.R1 or U7.R5 reads (`chronicle/migrations/001.sql:19-20`; `PostgresLifecycle.scala:311`) |

## 7. The sessions of 4.9
**[O] How a v1 profile id was computed** (`IndexProfiles.scala:11`, `:22`, `:26-27` and
`shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:18-19` at `3a13e3468^`); `hash` is SHA-256
in hexadecimal over the compact JSON text:

    space   = hash(["embedding-space-v1", hash(embedding.endpoint), model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, "cosine"])
    profile = hash(["context-aware-problems-profile-v1", space, ["index-profile-descriptor-v1", [hash(annotation.endpoint), model, revision, requestPolicy.identity, text(maxResponseBytes)], ProblemPassages.identity]])

| | |
|---|---|
| **[O]** A run of that time | stored `K` with that id in the profile's place (`IndexCheckpoints.scala:26-28` at `3a13e3468`; `:249-251` here), and the relocation kept those hashes (`ModelIdentityMigration.scala:64-67` there) |
| **[I]** What recomputes the id | Both relocations required the v2 profile derived from the v1 rows to be the configured one (`:56-59` there; the retirement's 2.2, step 4), so every member but two is in today's registry rows of the owners' target and its space. The two are **the addresses `embedding.endpoint` and `annotation.endpoint` of Chronicle's configuration of that time, byte for byte**, a pair for each v1 profile of the current policy |
| Where the two are | **[N]** In the deployment repository's history, which this unit did not read. **[O]** The retirement deleted the v1 space's row and names no backup for Chronicle (its 2.6: "For Chronicle: none, decision Q102"), on which O1's option (c) counts; Chronicle's two rollback copies of 2026-11-05/06 "hold legacy data" (its section 5) and were to be dropped once the retirement was verified (its decision Q96 D): whether one remains, and with the v1 registry rows, is **[N]**. The hash of the annotation address may survive: retired policies' descriptors began with the same array (`IndexProfiles.scala:33`, `:36`, `:43` at `d1983098b`) and their rows were kept. Reading c6 says whether; the value itself is beyond counts and needs the owner's word |

| Option | What the count does | Cost |
|---|---|---|
| **(a) recommended** | Takes candidate profile ids after the configuration, none or more. Prints `unmatchedOwnCandidate`: the `unmatchedOwn` sessions of which every expected window takes a decision when a decision's input hash may also be the one computed with a candidate in the profile's place of `K`, every other condition of U7.R10 as it is; and a line for each candidate with the sessions and windows it verified (a wrong one shows 0). No class changes: such a session is `unmatched` | a list of candidates through rows 3 and 4 of point 5, which a job passes empty (a ruling); the walk of such a session goes on to its end |
| (b) | No candidates | the owner is asked with one number; a second walk of the archive if the answer is yes |
| (c) rejected | Candidates computed by the command from two addresses | the v1 formula back in the server |
| in (a) and (b) | `unmatchedOwnKeyed`: the `unmatchedOwn` sessions whose compared decision has a content key (`UnmatchedDecision.contentKey`, `IndexCheckpoints.scala:55`). Such a decision is not of that time (4.9), so the number is of another cause, the recomputation of section 12 among them; expected 0 | none |
| The question to the owner (may a job try candidates; U7.R10 does not change here) needs | `unmatchedOwn`, its part with a content key, its part that the candidates recover, and the rest; where the candidates came from, and that a wrong one matches nothing (4.9); the alternative's cost: on the team's database one rebuild of the one owner's whole archive, of the order of 123,000 annotation requests **[I from M 07, M 41]** | such a job is a change of U7.R10's third condition, with a list in the configuration and cases of its own: a unit of its own |

## 8. What the operator reads
**Position**, with the recommended option of every point (another ruling removes its fields). On standard output:

    embedding change count: counted=<pending|new-space> profile=<the destination, or the profile resolved> identity=<kept|adopted|unverified> candidates=<n> owners=<n> sessions=<n>
    embedding change count owner=<id> indexing=<on|off> sessions=<n> verified=<n> nothingExpected=<n> unmatched=<n> unmatchedChain=<n> unmatchedAbsent=<n> unmatchedOwn=<n> unmatchedOwnKeyed=<n> unmatchedOwnCandidate=<n> unmatchedReference=<n> faulty=<n> carriedFailed=<n> carriedFailedPublished=<n> noJob=<n> noJobPublished=<n> unregistered=<n> notWalked=<n> notWalkedTimeout=<n> notWalkedLock=<n>
    embedding change count complete: <n> of <n> sessions walked in <seconds> s

| | |
|---|---|
| The other lines | before the last one: two lines `total indexing=<on\|off> owners=<n>` with an owner's fields; a line `candidate=<its place among the arguments> sessions=<n> windows=<n>` for each candidate; a line `faulty code=<code> sessions=<n>` for each code. `sessions` is the sum of the eight classes, `unmatched` of its four reasons |
| **Options**, new | (a, recommended) `carriedFailedPublished` and `noJobPublished`: two classes mix published sessions with sessions never published (of `carriedFailed` today 8 and 33, **[M 23, M 24, M 33]**), and the unit counts what a change does to published ones (Q445: "counted apart"). (b) As 15.1 |
| `complete` | every listed session was classed, each on one snapshot taken during the run; a class is what a start under the counted destination makes of those rows and what the first attempt of a queued job takes for its expected windows. Nothing is promised of a session that arrived after the list, a row that changed after its session's snapshot, a job that fails for another reason, or content beyond a publication |
| `incomplete`; the status | `notWalked` above 0: no decision rests on the output; without a last line (a command stopped) none does either. The status is success for `complete` alone; a failed command's one line is on standard error (`Main.scala:58-66`) |
| Printed | owners' ids, a profile's id, fixed codes and counts; no session's id and no text |

**What the operator does with each class.** `verified`: nothing; embedded again with no annotation request (a head
ahead of its publication goes on with its pending content, as without the change). `nothingExpected`: nothing;
pending work with its annotation requests, as today. `noJob`: nothing happens. `unmatched`: no request, no vector;
each leaves semantic answers at the change and stays found by words until its owner rebuilds, which annotates that
owner's whole archive; with `carriedFailedPublished` and `noJobPublished` it is what Q445 counts apart.
`carriedFailed`: waits for its owner's retry, which asks the annotation model for what no run decided.
`unregistered`: read with the destination. `faulty`: resolved before a change (its job ends the worker or fails for
good). `notWalked`: counted again.

## 9. Cost on the team's database

| | What the walk reads and costs |
|---|---|
| **[O]** a session's unit, always | its row of U7.R1 and U7.R5; for a queued job the head's layout and count (`RevisionContent.scala:33-36`, `:76-84`: with the envelope, which the count does not use) and two statements for what is published (`PublishedDecisions.scala:73-93`) |
| **[O]** its messages | the head's, up to the first window that is not expected: 64 stored sizes a statement, then runs of at most 1 MiB (`RevisionContent.scala:141-148`, `:173-177`): a value is read for its size and again for itself |
| **[O]** each expected window | **the chain of U7.R9 again** (`PublishedDecisions.scala:155`; 15.1 has it once a session); the governing run's row with its value (`:133`) and one statement for the decision's job, revision and registry rows (`:51-55`), or for a reference one statement and the same second (`:136-144`); two or three SHA-256; the decode and the application, which builds the pieces too (`ProblemPassages.scala:189-195`). No chunk, vector, embedding part or word list, as 15.1 |
| **[I]** the whole walk | 12,935 published sessions **[M 41]**; of the order of 123,000 to 130,000 expected windows (122,845 decisions under 12,352 sessions, **[M 07]**), so about 400,000 statements for the windows, the chain's among them (4 ms for 22 versions on synthetic rows, the specification's 4.3); at most about 16 GiB of text (128 KiB a window, `RevisionContent.scala:176`), twice. **Of the order of ten minutes to an hour; not measured** |
| **[N]** until the build measures it | any statement's time on the team's rows (c7, c8); the bytes of the published text and the largest session's windows (c3); the largest unit; the probes' plans under `enable_sort=off` (point 3); whether reading the chain once a session is worth a change of `publishedDecision` (a ruling, if part B's figures ask for one). 15.1 leaves the rate to the scratch archive of U7.R26, which waits for prerequisites of its own (the build plan's D16) |

## 10. Readings of the team's database
One statement a file, under `u7c-readings/` beside this outline; counts, sums, sizes and plans only.

| File | What it reads | What it answers |
|---|---|---|
| `c1-rows-before-the-walk.sql` | every live source by its owner's target (registered or not), the kind of its published generation's profile, published at its head or not, its head's job, and the row of U7.R5 for a new space | point 1: publications under an unregistered profile; `noJob`, `carriedFailed` and the sessions to walk, as they are now |
| `c2-owners-that-a-claim-asks.sql` | owners of live sources by `ch_users.enabled` and their indexing preference, with their live and published sources | point 2: how many owners no claim asks |
| `c3-what-a-walk-reads.sql` | for live published sources: messages, stored message bytes and fragments of the published revisions (`ch_revisions`), and the windows of the head's job (`ch_jobs.total_windows`) | point 9: the walk's bytes and windows, the largest session, the sessions above 100 and 1,000 windows |
| `c4-relation-sizes.sql` | catalogue sizes of the tables of messages, revisions, decisions, references and lineage | point 9: the sizes that the specification's 2.1 lists as not read. (Reading 31 taken again says which migrations the database has when the count runs, point 6) |
| `c5-published-chains.sql` | the published generations' chains: versions, members, and members without a run, a job, a binding or an envelope digest | point 9: the chain's length; a lower bound of the reason `chain` |
| `c6-registry-descriptor-forms.sql` | registered profiles by policy and by the form of their descriptor; no value is returned | point 7: whether the hash of the v1 annotation address is still in the registry |
| `c7-list-plan.sql` | `EXPLAIN (ANALYZE, BUFFERS)` of the count's list in reference form | point 9: its plan and time on the team's rows |
| `c8-chain-plan.sql` | the same of the server's chain statement, for the longest published chain | point 9: the statement asked once a window. For a revision without an epoch it evaluates `snapshot->>'digest'` inside the database; the plan alone is returned |

## 11. What else of 15.1 is wrong or obsolete

| 15.1 says | Against the tree and the readings |
|---|---|
| citations of `main:` | those of `Main.scala` hold here as written. Moved: the claim's owners `Database.scala:484-489` (15.1: `:459-463`); the command's pool `PostgresLifecycle.scala:346-358` (`:246-250`); phase W `Models.scala:631-654` (`:595-621`); the reader `:593`, `:613` (`:563-565`, `:597-599`); the three `internal` faults `IndexCheckpoints.scala:265-269`, `Models.scala:273`, `:647` (`:93-97`, `:264`, `:611`) |
| "takes no start lock … as the reseed does not" | the reseed takes it (`ClaimOrderSeed.scala:27`); the likeness is of the ledger alone (`Main.scala:34`) |
| "It takes the configuration that the server has and nothing else" | with a reported block it also needs a reachable embedding service or a saved adoption (`EmbeddingIdentity.scala:155-164`; otherwise `model-identity-unknown`), although `new-space` reads nothing of the service |
| "no job of the new profile exists" | not guaranteed (**[M 33]**) and not needed: U7.R5 writes such a row again with another run (`EmbeddingSpaceChange.scala:125-127`) |
| "nothing that U7.R5 or the walk reads depends on the new profile" | false for point 1; and the read as built finds the annotation identity through the claim's registered profile (`PublishedDecisions.scala:54`, `:76`, `:87`): an unregistered one verifies nothing (point 5) |
| `nothingExpected`: "never published under the annotation identity, or its head is of another epoch"; `noJob` | by the code (`PublishedDecisions.scala:84-93`; `IndexCheckpoints.scala:85`) also: a head whose first window holds a message beyond the publication; a published revision without an epoch under a later head; a publication under an unregistered profile; with a known destination, a publication under it below the head. `noJob` also: a source whose owner U7.R1 no longer selects when its unit reads it (a switch or a rebuild since the list) |
| "It has no run" | nor a rebuild's cohort: neither test of one is asked (`IndexCheckpoints.scala:335-336`; `PublishedDecisions.scala:90`, `:221`), since U7.R5 gives the job another run than any member's (U7.R6) |
| "Every unit of work is a transaction that the command sets read-only" | not the identity stage's read of the ledger, on a pool of its own (`EmbeddingIdentity.scala:54-57`); and a read's `SET LOCAL` (`RevisionContent.scala:30-31`) is a statement of a read-only unit |
| "the read of U7.R11 is built in two parts … That division of the port"; the reads of a session | points 5 and 9 |
| "on one connection"; "table locks of the weakest mode only, which wait for nothing but a start's migrations" | one connection at a time, of a pool (`Database.scala:122-125`); before point 3's binding a reader's transaction is a second one, open inside the unit's. The second sentence is true of what the count waits for; what waits for the count is in point 4 |
| "about 12,700 published sessions"; "the 8 … and at most the 36" | 12,935 **[M 41]**; 41 failed jobs under the owners' target at a head, 8 of them in published sessions **[M 24, M 33]** |
| "the sessions of 4.9 are its `unmatchedOwn`" | an upper bound: also every session whose input the server does not compute again as it was (section 12); point 7 tells them apart |
| N31's list; the case "on a database that no start of U7 has migrated" | the registry's two tables belong in the list ("the command registers nothing"); every fixture database has been started (the build log, S3), so the suite makes that state by dropping the two tables of 040 and ledger row 40 |

## Rulings asked
1 (a) the class `unregistered`. 2 (a) `indexing=off`, two totals. 3 (a) the change of `StoredMessages`. 4 (a) no
bound of a unit; (a) a failed unit by what failed. 5 its seven changes; the count as PostgreSQL's alone. 6 the
destination by values; the refusal without ledger row 32. 7 (a) candidate ids; `unmatchedOwnKeyed`. 8 (a) the two
numbers of published sessions; the lines. 10 the eight readings, c6 and c8 with their notes, and whether they are
first run on this unit's scratch cluster.

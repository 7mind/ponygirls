# Chronicle: the count before a change of the embedding space. Specification of unit U7c (2026-12-06)

Part B of unit U7c. It rests on the unit's outline (`docs/drafts/20261205-0030-embedding-models/u7c-outline.md`,
`e7c2004b4`) and on the coordinator's rulings of 2026-12-06 on its eleven points, quoted where a requirement rests on
one. It replaces the starting text 15.1 of `docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md` ("U7's
specification"; its requirements are U7.Rn, its decisions O1 to O12). Code is cited on `agent/em-count` at
`444b7e5de`, which holds U7's groups 1 and 2, under `chronicle/server/src/main/scala/chronicle/` unless a path is
given. **This unit is built after U7 has landed, on what landed** (ruling 5). Corrected after its review (section 15).

**[O]** observed in the tree or its history; **[M n]** reading n of the team's database
(`docs/drafts/20261205-0030-embedding-models/production-readings/`; 43 to 51, 54 and 55 are this unit's, on the
campaign's line); **[X]** observed on a scratch cluster of this unit's (PostgreSQL 18.7: the statements' check on the
schema of the migration files 001 to 033 with five sources, `u7c-readings/README.md` beside the outline; the times of
9.3 on synthetic rows, `u7c-measurements/README.md` there); **[I]** inferred; **[N]** not established; **[W n]** a
figure measured on the coordinator's word (9.3). No sbt and no suite was run.

## 0. Summary
`chronicle-server count-embedding-change CONFIG.json [CANDIDATE …]` reads an archive on PostgreSQL and prints, for
each owner that a change of the embedding space would retarget, what the change does to each of its live sessions:
published content embedded again from stored annotation decisions (`verified`), failed `annotation-decision-unmatched`
and out of semantic answers until its owner acts (`unmatched`, by four reasons), carried as failed, left without a
job, or pending work as today. It writes nothing and calls no model. It decides by the retargeting's own statement and
the job's own read of a published decision, so that what it reports is what a start and the jobs then do; U7.R28 makes
it the first precondition of a change. Given the profile ids of "model identity v1" as candidates, it also says how
many unmatched sessions those ids would recover, without changing what a job does.

## 1. Terms
The *destination* is the profile that the counted change moves owners to, as four values: its id, its embedding
space's id, its policy and its descriptor; it is *known* when it is the profile that the command resolved, and
*unknown* otherwise (CC.R2). A *selected owner* is one that U7.R1 selects for the destination; its *earlier target* is
the profile it targets when its unit reads it. The *row* of a source is its row of U7.R5 for the destination: no job,
a failure carried, or a job queued; *the job* of a source is the job that a queued row stands for, which does not
exist when the count runs. A window is *expected*, and a decision is the *published decision* for a window's input, as
U7.R13 and U7.R10 define them for the job. A source is *published* when `ch_sources.published` is not NULL. A *unit*
is one transaction of the command: the list's, or one session's.

## 2. The command and its destination
**CC.R1. The command.** `chronicle-server count-embedding-change CONFIG.json [CANDIDATE …]`, beside `migrate` and
`reseed-claim-order` (`Main.scala:25-38`; the usage line `:44` names it). It resolves its identity as every command of
the archive does (`identified`, `:104-119`), then runs its own stage, `count-embedding-change`. Each CANDIDATE is a
profile id of 64 lower-case hexadecimal digits; one that is not, or one given twice, is refused `invalid` before the
database is read. **It is no start:** it runs no migration, takes no start lock, records no adoption, registers no
profile and no embedding space, and writes nothing while it resolves. It refuses `migration-required`, "migration 033
is not applied; start this release (or run migrate) first", where the ledger of migrations has no row 33.
*Why.* The count is taken with the release that holds U7, beside a serving process (U7's 3.2, 8.5): ruling 6. Row 33
is of the newest migration that its statements need: the shared `heads` reads `ch_jobs.waiting_since` and `bulk`
(`EmbeddingSpaceChange.scala:97`) of migration 033 (`chronicle/migrations/033_claim_order.sql:7`); the reseed refuses
so (`ClaimOrderSeed.scala:28-30`) and, unlike the count, takes the start lock (`:27`). **[O]** The count's calls name
no later migration's object (section 15) but the manifests' ledger where it exists (`EmbeddingIdentity.scala:49-50`);
step 3 of U7.R11 alone reads `ch_run_continuations` (`PublishedDecisions.scala:166-171`), and a start the record of a
retargeting (`EmbeddingSpaceChange.scala:52`). So on a database that no start of U7 has migrated, where the first
start of U7 is the change, it answers with the same lines.

**CC.R2. The destination, by values.** The command resolves a profile as a process of its configuration would: the
preferred profile of `IndexProfileCatalog.current` (`IndexProfiles.scala:24-29`) under the manifest that the identity
stage decided (a kept one, an adopted one, or the saved one while the service cannot be asked:
`EmbeddingIdentity.scala:159-164`). It evaluates U7.R1 with that profile's four values, read from the configuration
and not from a registry row.
- `pending`: U7.R1 selects at least one owner. The destination is the resolved profile, registered or not, and is
  known. This is the service that already reports another manifest, a declared block that was edited, and an earlier
  release that adopted without retargeting.
- `new-space`: U7.R1 selects none. The destination has the resolved profile's policy and descriptor, and an id and an
  embedding space's id that the command makes for the run and that no stored row has. It is unknown: U7.R1 then
  selects every owner whose target is a registered profile of that policy and descriptor.

*Why.* Ruling 6. **[O]** The retargeting's selection joins the destination's registered row
(`EmbeddingSpaceChange.scala:60`): before a start has registered the destination it selects nobody, and the count
would call a known destination unknown. **[I]** By values is what a start evaluates: it registers the profile from the
same catalog (`PostgresLifecycle.scala:283`; `IndexProfiles.scala:65-70` refuses a stored row that differs) before it
retargets (`:315`), in one transaction, and what it does before changes no row that U7.R1 or U7.R5 reads
(`chronicle/migrations/001.sql:19-20`; `PostgresLifecycle.scala:311`). A return to a registered earlier profile (U7's
7.2) is counted exactly, as `pending`, once the configuration resolves to that profile. Two states in which a
destination and its values differ are in section 12.

**CC.R3. The list.** One unit (CC.R8) reads the selected owners in the order of their ids, each with its earlier
target and with `indexing`, and the ids of their live sources (`NOT tombstone`) in the order of their ids. `indexing`
is `on` exactly when a claim would ask the owner: its user row is enabled and indexing is on for it, by the claim's
own predicate (`ch_users.enabled` and `ChronicleIndexing.allowsOwnerSql` with the deployment's default:
`Database.scala:484-485`; `ClaimOrder.scala:107-108`; `ChronicleIndexing.scala:10-11`). The same unit counts, by kind,
the owners that U7.R1 does not select (CC.R12). A source that arrives after the list is not counted.
*Why.* Ruling 2. An owner that no claim asks is retargeted like any other and its jobs wait; its sessions are in no
reader's view (U7's 4.8, 6.3). Counted with the others they would be read as embedded again. The flag is of the
count's moment: a start projects the declared users before it retargets (`PostgresLifecycle.scala:220-231`).

## 3. The classes
**CC.R4. Each listed source is in exactly one class**, decided in a unit of its own on that unit's snapshot, in this
order:

| Class | The source, on its unit's snapshot | For the operator (CC.R19) |
|---|---|---|
| `noJob` | is a tombstone; or U7.R1 no longer selects its owner; or its head has no job under the earlier target; or it is published under the known destination's profile at its head; or that job is `Complete` and the head is not published under the destination's policy and descriptor | nothing to do: no job is made. Of it `noJobEmbedded` is published under the known destination's profile at its head: from the start's commit it is published under the deployment's space (U7's 7.2), and no job is made because nothing is to do. That says where it is published, not that a search shows it: the index shows no source of an owner that is disabled or whose indexing is off (`Database.scala:298-301`). `noJobPublished` is left out (CC.R12, CC.R19) |
| `unregistered` | only with an unknown destination: it is published at its head by a generation whose profile no registry row has, and its head's job under the earlier target is `Queued`, `Running` or `Failed`. A start gives it no job where the destination is that profile, and otherwise the carried failure or a queued job without an expected window | read with the destination |
| `carriedFailed` | that job is `Failed` and the head is not published under the destination's policy and descriptor | waits for its owner's retry; `carriedFailedPublished` is left out (CC.R12, CC.R19) |
| `nothingExpected` | gets a queued job that has no expected window (CC.R5) | nothing to do: pending work as today |
| `verified` | gets a queued job with expected windows, and each takes its published decision | nothing to do. The expected windows, those of published content, take their stored decisions with no annotation request; a head ahead of its publication then goes on with its pending content, which can ask the annotation model as it would without the change: for such a window the read takes the run's own work, a published decision, a continued run's or work under the content key first (`Models.scala:634-653`; `PublishedDecisions.scala:219-229`); and nothing of it happens for an owner that no claim asks until it is asked (`Database.scala:484-489`) |
| `unmatched` | gets a queued job, and one of its expected windows takes no decision: the job fails `annotation-decision-unmatched` there. Counted by the reason at the first such window (CC.R6) | no request and no vector: the session leaves semantic answers at the change until its owner rebuilds, which annotates that owner's whole archive. A session that is left out is still found by its words in the search's lexical mode and in the archive search's Lexical and Hybrid modes, and not in the search's hybrid mode (U7.R20, O6) |
| `faulty` | its walk ends by a failure of the walk's own code (CC.R11), a continuation under candidates apart (CC.R7) | resolved before a change |
| `notWalked` | its unit ended by a statement that ran or waited too long (CC.R11), such a continuation apart | counted again; a session not walked on every run is reported to the owner |

The first three rows and whether a job is queued are the row of U7.R5, read by the parts of the retargeting's
statement (CC.R14, rows 1 and 2) for this one source, with U7.R1 evaluated again for its owner. *Why `unregistered`.*
Ruling 1. **[O]** The retargeting tests "published under the deployment's profile at its head" by the profile's id
alone (`EmbeddingSpaceChange.scala:102`) and "published under the annotation identity" through the registry
(`:98-99`), and a generation's profile needs no registry row (`chronicle/migrations/001.sql:12`): for such a source
the answer depends on which profile the destination is. Every other class holds for every destination that no stored
row names. **[M 43]** no live source of the team's database is published under an unregistered profile.

**CC.R5. The walk** of a source with a queued row is the job's first attempt of phase W over its expected windows,
with nothing recorded and no model called. (1) What is published: `PublishedDecisions.published` (`:84-93`) for the
session, its head revision and that revision's message count, under the annotation identity of the owner's earlier
target, for a job and a run that no row names; none: `nothingExpected`. (2) Whether the job is of another space: the
published generation's profile is on another embedding space than the destination's (read by the count's own
statement, CC.R14), which for an unknown destination every registered space is; if not: `nothingExpected`. (3) The
windows of the head from its start, cut by `ProblemPassages.Source.next` (`ProblemPassages.scala:122`) from the reader
of CC.R9. The first window that is not of published content (`PublishedContent.covers`, `IndexCheckpoints.scala:85`),
or the source's end, ends the walk: `verified` when a window took a decision, `nothingExpected` when none did. (4) For
an expected window: its input, by the one function that the job's loop calls (CC.R14, row 7), and the published
decision for the window's index and that input (`publishedDecision`, `PublishedDecisions.scala:154-161`). A decision
is decoded and applied by `ProblemPassages.decode` and `accept` (`ProblemPassages.scala:385`, `:189`), and the walk
goes on with the state it gives; no decision: `unmatched`.
*Why this is the job.* **[O]** The job of a queued row has a run that no row names (the retargeting inserts it, or
writes a row again with another run: `EmbeddingSpaceChange.scala:117`, `:125`), so the run's own accepted work, step 1
of U7.R11, holds nothing at its first attempt, and no cohort of a rebuild names it (`PublishedDecisions.scala:90`,
`:219-221`; U7.R6). **[I]** The guard of U7.R11 (`IndexCheckpoints.scala:356`) is true for every job that a
retargeting queues, since U7.R1 selects only where a second space of the annotation identity is registered once the
destination is. For an expected window the job then takes the published decision or fails
(`PublishedDecisions.scala:224-229`). The walk's state begins with a run id that no row names; a run's id does not
enter a window's input (`ProblemPassages.scala:170-183`). What the job does beyond its expected windows is pending
work and is not walked. So `nothingExpected` also holds a head whose first window has a message beyond the
publication, a publication without an epoch under a later head, one under an unregistered profile, and one under a
known destination below the head.

**CC.R6. The reasons of `unmatched`** are what the job's line of U7.R13 says of the same window, read from the
`UnmatchedDecision` of the read (`IndexCheckpoints.scala:55-78`): `chain`, no version governs the window because the
published chain is not whole; `absent`, the governing run holds nothing there; `own`, it holds a decision of its own
that is not verified for the input; `reference`, it holds a reference. `unmatchedOwnKeyed` counts the `own` sessions
whose compared decision has a content key. *Why the last.* Ruling 7. A decision accepted under a profile id of model
identity v1 has no content key (U7's 4.9): a keyed one that does not verify is of another cause, the recomputation
that U7's section 12 lists as not established among them. Expected 0.

**CC.R7. Candidates.** With at least one CANDIDATE, a session whose first unmatched window has the reason `own` is
walked on under the candidates: the stored input hash of a decision may equal, beside the hash computed with its job's
profile, the hash computed with a candidate in the profile's place of `K` (U7.R10), every other member and both other
conditions of U7.R10 as they are; the candidates are tried in the order of the arguments, after the job's profile. The
session is counted in `unmatchedOwnCandidate` when every expected window to the end of its walk then takes a decision.
For each candidate the command counts the sessions of `unmatchedOwnCandidate` in which it verified a decision, and the
windows. **The continuation is a diagnostic of its own**: a statement that runs or waits too long in it, or a failure
of the walk's own code in it, only ends it. The class and reason stay as fixed where the job stops (CC.R5, CC.R6),
nothing is added to `notWalked` or `faulty`, and the count is not made `incomplete` (another failure of the store:
CC.R11). Such a session is in `unmatchedOwnCandidateUnfinished`, not in `unmatchedOwnCandidate` (CC.R13). Without a
CANDIDATE the walk ends at the first unmatched window, as the job does. **A job tries no candidate** (CC.R17).
*Why.* Ruling 7; U7's 4.9: "a hash that equals the stored one proves the input whatever the candidate was", so a wrong
candidate matches nothing. One walk then answers how many sessions are of 4.9 and whether the ids recover them
(section 14).

## 4. Units of work, snapshots, failures
**CC.R8. Read-only units; nothing is recorded.** The list and each session's walk are one transaction each, on the
command's own pool (`Database.scala:122-125`; `PostgresLifecycle.scala:346-358`), one at a time, in the list's order.
Before its first statement a unit is set read-only at REPEATABLE READ, as the previews are (`Auth.scala:407-409`), and
its first statement fails the unit `internal` unless `transaction_read_only` is `on` and the isolation `repeatable
read` (as `chronicle/eval/relevance/SearchDiagnostics.scala:168-176`). The command records nothing: no checkpoint,
reference, job, target, profile, embedding space, adoption, continuation or record of a retargeting, and nothing
outside the database. It keeps no state: stopped, it is run again from its beginning. Its statements run under the
deployment's limits of a statement, a lock and an idle transaction
(`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcConfig.scala:14-16`,
`JdbcTransactionEngine.scala:241-256`). *Why.* It runs beside a serving process. The identity stage's read of the
ledger is `migrate`'s own (`EmbeddingIdentity.scala:54-57`) and the one transaction not set so.

**CC.R9. One snapshot for a session, and a read's settings for the read alone.** Every statement of a session's unit
runs on the unit's connection: its row (CC.R4), its head's layout and count, what is published, every message and
every probe of a window. For the messages `StoredMessages` (`RevisionContent.scala:112-138`) is given how a read runs,
in the place of the database: under a claim a transaction of its own in each of its three ways, as today (`:126-136`);
in the count the unit's connection, **inside a savepoint that is rolled back and released when the read has ended**. A
large message is decoded inside the unit; the command's admission of large decodes admits at once. The count's reader
has the worker's budget of a message (`Models.scala:975`; `RevisionContent.scala:158`).
*Why.* Ruling 3. **[O]** Every function of U7 that the count calls takes the caller's connection; the reader that
opens transactions is this older one, at three places, and each of them sets the planner to read an epoch's rows in
key order (`RevisionContent.scala:29-32`, `:140`). Unbound, a purge between two reads fails the walk `stale-claim`
(`:149-170`), and a session's row and text are of different moments. Bound without the savepoint, the setting holds
for every later statement of the unit, and the row, the chain and the probes are planned as no job plans them. **[X]**
In a read-only transaction at REPEATABLE READ a savepoint, the two `SET LOCAL`, a read, `ROLLBACK TO SAVEPOINT` and
`RELEASE SAVEPOINT` leave both settings as they were, the snapshot the same and the transaction read-only and without
a transaction id; a release without the rollback keeps the settings. **[O]** A plain transaction's connection takes
savepoints: a claim's probes use them (`Database.scala:529-531`). The cost is three statements a read, 0.17 ms on
synthetic rows **[W 3]**. (Choices: CC.C3.) **[X]** The lock that a read takes on a relation of messages goes with its
savepoint; the locks of the unit's other statements stay to its end.

**CC.R10. How long a snapshot and its locks last.** A snapshot begins with a unit's first statement and ends with that
unit, and with it the `ACCESS SHARE` locks of the relations that the unit read outside a read's savepoint. Nothing is
held from one unit to the next. A unit has no bound as a whole beyond the limits of CC.R8, and none is derived from
the readings or from the measurements. What lengthens it: the bytes of the messages read; the row of a decision for
each expected window; once, the chain's statement and the values of the decisions' jobs, which for a head without an
epoch read its whole snapshot, and at each compared reference its holder's values, which read it again (CC.R21); a
wait for a lock. A walk can also end at its first window. Measured on synthetic rows with a script in the command's
place (9.3): the longest unit was 1.9 s in CC.R21's order (the head of 911 windows without an epoch: its messages in
377 reads, its snapshot three times), and 563 s for the same head when the chain and the values were read at each
window, as a job reads them. Both are times of those rows on that host under its load; neither is a bound. **[M 45]**
is the windows that a head's job recorded, **[M 47]** and **[M 50]** a chain's length and one execution's time, of
sessions that need not be the same. *Why.* Ruling 4; CC.C2. While a unit lasts a vacuum keeps what died since. **[I,
not run]** Behind a unit waits every statement that asks for a relation it has read with an `ACCESS EXCLUSIVE` lock (a
start's migrations, an operator's or a maintenance's DDL), and behind such a waiter the ordinary statements on that
relation, each to its own timeout; a concurrent index build (U7.R7's command) waits for a unit older than its last
phase. The command is not run beside a start (U7's 3.2).

**CC.R11. A unit that fails**, by what failed (ruling 4). *A statement that ran or waited too long* (the store's
classes `DeadlineExceeded` and `LockTimeout`, `PostgresFailures.scala:45`, `:48`): the session is `notWalked`, counted
by the reason, and the command goes on; nothing is tried again. *Any other failure of the store* (it cannot be
reached, a lost connection, a fault), and any failure of the list's unit: the command ends at once with the one line
of a failed command (`Main.scala:58-66`) and no last line. *A failure of the walk's own code*, a `DomainError` that
the session's job meets at the same place: the session is `faulty` under the failure's code, and the command goes on.
A decision that does not hash to its output hash, does not decode or cannot be applied is `internal`, as the job has
it (`IndexCheckpoints.scala:265-269`; `Models.scala:273`, `:647`); a failure of the reader or of the cut keeps its
code (`RevisionContent.scala:81`, `:127`, `:149-170`; `ProblemPassages.scala:118`, `:151`).
*Why.* A timeout is of a session and a moment, and the sessions around it can still be counted; with the database
gone, going on would wait out the pool's deadline for each remaining session. A `faulty` session's job ends the
worker, and with it the server, where its code is `internal` (`Models.scala:983`), and fails for good where it is
`index-budget-exceeded` (`FailureRecord.scala:18`): the operator must learn of it before a change. Any other exception
is a defect of the command and ends it.

## 5. What it prints
**CC.R12. The lines**, on standard output, each when what it says is complete:

    embedding change count: counted=<pending|new-space> profile=<the profile resolved> identity=<kept|adopted|unverified> candidates=<n> owners=<n> sessions=<n>
    embedding change count unselected atDestinationOwners=<n> atDestinationPublished=<n> otherIdentityOwners=<n> otherIdentityPublished=<n> unknownOwners=<n> unknownPublished=<n>
    embedding change count not classified: of the atDestinationPublished sources, those that wait today (published under another embedding space, no job of their head under the destination's profile queued or running) are in none of unmatched, carriedFailedPublished, noJobPublished and otherIdentityPublished, and are counted `waiting` by the read of a reader's progress (U7.R23)
    embedding change count owner=<id> indexing=<on|off> sessions=<n> verified=<n> nothingExpected=<n> unmatched=<n> unmatchedChain=<n> unmatchedAbsent=<n> unmatchedOwn=<n> unmatchedOwnKeyed=<n> unmatchedOwnCandidate=<n> unmatchedOwnCandidateUnfinished=<n> unmatchedReference=<n> faulty=<n> carriedFailed=<n> carriedFailedPublished=<n> noJob=<n> noJobEmbedded=<n> noJobPublished=<n> unregistered=<n> notWalked=<n> notWalkedTimeout=<n> notWalkedLock=<n>
    embedding change count total indexing=<on|off> owners=<n> sessions=<n> … an owner's fields (two lines, `on` first)
    embedding change count candidate=<its place among the arguments, from 1> sessions=<n> windows=<n>
    embedding change count faulty code=<code> sessions=<n>
    embedding change count complete: <n> of <n> sessions walked in <seconds> s
The first line follows the list; for `pending` its profile is the destination. `unselected` follows it, always. A line
for each selected owner, in the order of the ids, when its last session is done; both total lines, always; a line for
each candidate, in the arguments' order; a line for each code under which a session was `faulty`; the last line.
`sessions` is the sum of the eight classes, `unmatched` of its four reasons, `notWalked` of its two.
*The published numbers.* By its published generation's profile a published source is one of three (U7.R19; today's
test: `IndexProfiles.scala:79-80`, `:99`): *of another space*, when that profile is a registered profile of an
executable policy on another embedding space than the destination's; *served* (`embedded`), when it is one on the
destination's space, at its head or below it; and `unknown`, its readers refused as today, when it is no such profile.
U7's statement as built (`IndexProfiles.scala:92-102` on `agent/em-u7` at `d0bc66d39`) counts one of another space
`pending` where its owner targets the deployment's profile and its head's job under it is `Queued` or `Running`
(`:94`, `:100-101`), and `waiting` where the owner does not target it or the head has no such job (`:95`): *left out*.
It counts the index's view alone (`:102`, `WHERE archive.indexVisible`), which has no source of an owner that is
disabled or whose indexing is off (`Database.scala:298-301`). `carriedFailedPublished` and `noJobPublished` count the
sources of another space of their classes, and `otherIdentityPublished` those of its owners whose `indexing` is `on`
by CC.R3's test: the eligibility of the selected owners' part of CC.R19's sum, and what it excludes is in no number,
as in no reader's view (U7.R20). After the start the first and the third are left out, and the second unless its head
had a job under way before, which the count does not read: the start writes the first's job under the destination's
profile `Failed` (`EmbeddingSpaceChange.scala:118`), moves no owner of the third (`:61`) and makes no job for the
second (`:100-101`, `:124`). A served or an `unknown` one is in none of them and stays in its class's number.
`noJobEmbedded` counts the `noJob` sources published under the known destination's profile at their head. The
generation's space is read through the registry, with the source's row on its unit's snapshot; the destination's is
its value (CC.R2), and a generation of the destination's own profile is of its space also where no row registers it
(`EmbeddingSpaceChange.scala:102` tests the id). With an unknown destination none is of its space, and the numbers are
the published sources of their classes but for the `unknown` ones: none on the team's database **[M 43, M 48]**.
*`unselected`* counts, from the list's unit and with no walk, the owners of live sources that U7.R1 does not select,
in three kinds, each with its owners and their published sources (for `otherIdentity`, those above). `unknown`: no
target row, or a target that is no registered profile of an executable policy (`IndexProfiles.scala:64`, `:76`);
U7.R19's `unknown`, whose readers are refused as today. `otherIdentity`: such a profile whose policy or descriptor is
not the destination's (`EmbeddingSpaceChange.scala:61`); the owner keeps it, and its sessions published under another
space that the index shows leave semantic answers when the deployment's embedding space changes and wait for their
owner (U7.R20, O6). `atDestination`: every other owner that the selection leaves; the start changes nothing for it,
and **the count does not classify its sources** (CC.R19): where `atDestinationPublished` is above 0, and only there,
the line `not classified` follows.
*Why.* Rulings 2, 7, 8. A session of an owner that no claim asks is in the second total alone. Two classes mix
published sessions with sessions never published (of the 41 failed jobs under the owner's target at a head, 8 are in
published sessions and 33 not, **[M 43]**), and the unit is for what a change does to published ones (the owner's
answer Q445: "counted apart"); the owners that U7.R1 leaves hold such sessions too (U7.R20, O6). `IndexPolicy` has one
value today (`IndexProfiles.scala:7`), so on any present database an `otherIdentity` target differs from the
destination by its descriptor. **[I; M 43, M 44, M 48]** On the team's database the line is empty: its one owner of
live sources targets a registered profile of today's policy, and no owner targets a profile of a retired policy.

**CC.R13. What the output promises.** With `notWalked` at 0 the last line is as above and the status is success. With
`notWalked` above 0 it reads `embedding change count incomplete: <n> of <n> sessions walked in <seconds> s` and the
status is a failure. Neither depends on the continuation under candidates, whose numbers are lower bounds, exact where
`unmatchedOwnCandidateUnfinished` is 0 (CC.R7). A command that is stopped, or that ends by CC.R11's second case,
writes no last line; the one line of a failed command is on standard error. The lines hold owners' ids, a profile's
id, fixed codes of the server and counts; never a session's id, a candidate's id or text.
*What `complete` means.* Every listed session was classed, each on one snapshot taken during the run: its class is
what a start under the counted destination makes of those rows and what the first attempt of a queued job takes for
its expected windows. It says nothing of a session that arrived after the list, of a row that changed after its
session's snapshot, of a job that fails for another reason, of content beyond a publication, or of how long a change
takes (U7.R26). An output that is `incomplete` or has no last line decides nothing.

## 6. The code of U7 that this unit changes
**CC.R14. The count has no implementation of its own for any rule.** It is PostgreSQL's alone: a module beside
`EmbeddingSpaceChange`, reached through `PostgresLifecycle.Command` (`PostgresLifecycle.scala:351-358`); no member of
a port, no memory model, nothing on ClickHouse (ruling 5; U7.R27). Its selection, its rows, the cut of a window, a
window's input, the test of U7.R13, the read of a published decision and the application of a decision are the code
that a start and a job run. **[O]** The finding of a decision is apart from its recording already
(`PublishedDecisions.scala:154-161` against `:207-211`), so 15.1's "division of the port" is not needed; what the
count cannot call as built is code that takes a `Claim` or a registered destination. Six changes make it callable (row
5 went with the review, section 15), a seventh splits a reading from what is decided from it (row 8, CC.R21), and no
other code of U7 changes but one named part:

| | Function | Callers | The change |
|---|---|---|---|
| 1 | `EmbeddingSpaceChange.selection` (`:59-61`) | `retarget` (`:158`) | the destination's relation `n` becomes a part with two forms: the registered row, for the start, and the four values, for the count |
| 2 | `EmbeddingSpaceChange.statement` (`:91-136`) | `retarget` (`:162`) | cut into named parts: `heads` with a scope (`:96-102`; as `IndexCheckpoints.removal(scope)` is, `IndexCheckpoints.scala:389`, `:421-422`) and the state of the row of U7.R5 as one expression (today four `CASE`s and a `WHERE` of `made`, `:118-124`); composed again for the start |
| 3 | `PublishedDecisions.verified` (`:50-57`) | `IndexCheckpoints.referenced` (`:288`); `held` (`:134`, `:144`); `byContent` (`:195`); three call sites of the test tree (`IndexCheckpointsTest.scala:339`, `WindowReuseTest.scala:485`, `:553`) | takes, in the place of the claim, the two values it reads of it (the session; a registered profile of the annotation identity) and the candidates of CC.R7. Its statement stays |
| 4 | `held` (`:131-150`), `publishedDecision` (`:154-161`) | `publishedDecision`; `read` (`:223`, `:226`) | the same values; `publishedDecision` takes the window's index and input, all it reads of the key (`:156-158`), and is callable from the count |
| 6 | `published` (`:84-93`) | `PostgresArchive.publishedContent` (`Database.scala:684`) | takes its six values in the place of the claim |
| 7 | a window's input | `Models.scala:487`, `:644` | one function of `ProblemPassages`, called at both places and by the count |
| 8 | `chain` (`:103-114`), `verified` (`:50-57`), `held` (`:131-150`), `publishedDecision` (`:154-161`) | as rows 3 and 4; `publishedDecision` alone calls `chain` (`:155`) | the reading is split from the deciding (CC.R21): the chain's statement and the statement of `verified`'s three values (`:51-55`) are each a function that only reads, with the text of today; `publishedDecision` takes the chain, and `held` and `verified` a job's values, through a reader that the caller gives. A job's reader asks the database at each call, so that `read` (`:223`, `:226`) sends what it sends today; the count's holds what it read for its unit. `inputHash` (`:41`), `whole` (`:119`), the choice of the governing version and every comparison are not copied. The statement of a reference (`:136-141`), which returns the holding job's values with the reference's row, is not split: `held` sends it at each reference, for the job and the count alike, so what the count reads once is the chain and, for an own decision's job or a named decision's, the values behind `verified` |

`PublishedDecisions.publication` (`:73-77`) keeps its statement character for character (CC.R17): the count reads the
publication's embedding space by a statement of its own, in its own module, over `publication`'s joins (`:74-77`),
which the two statements share as a named part, as rows 1 and 2 share theirs. An eighth change is of older code and is
CC.R9's: `StoredMessages` (callers `Database.scala:544` and, in the test tree, `OversizeGuardTest.scala:198`). The
count does not call `IndexCheckpoints.decision` or `PublishedDecisions.read` (`IndexCheckpoints.scala:354-358`): CC.R5
says why it evaluates the read as it will be. Rejected: the annotation identity as a value through every statement of
`PublishedDecisions`, which rewrites five reviewed statements where rows 3, 4 and 6 rewrite none.

**CC.R15. No existing case changes an assertion** (ruling 5, i). Every case of U7's suites and of the job's passes on
the built tree with the assertions it has on the landed tree; a changed signature changes the arguments of the four
call sites of the test tree (CC.R14) and nothing that a case asserts. Held by review, as U7.R6 is: the build's report
lists every changed line of the test tree, and the reviewer reads them against this sentence.
**CC.R16. The start's statements are the text of today** (ruling 5, ii). After the composition of rows 1 and 2 the two
statements that a start sends for the retargeting, the selection with its lock and the one statement of U7.R3's step
3, are character for character the texts that the landed tree sends. A case compares them with a pinned copy of those
two texts, written once from the landed tree into the test tree and never made again by a tool.
**CC.R17. A job reads what it reads today** (ruling 5, iii). A job passes no candidate, at its one call of the read,
and for a fixture job of another space with an own decision, a reference and an unmatched window every statement that
its attempt sends is the one it sends on the landed tree: the same text with the same bound parameters, in the same
order. A case captures them and compares them with a list pinned as in CC.R16 (a fixture's id by its role). **[O]**
The seam is in the test tree: `OwnerReindexActionsTest` wraps the JDBC driver on real PostgreSQL (`ObservedDriver`,
`observed`: `OwnerReindexActionsTest.scala:155-195`) and hands a case the text of each prepared statement (`:170-171`,
`:177`); its proxy sees each parameter as it is bound (`:173-175`) and hands none on today. If two suites then use the
wrapper it moves to the test tree's shared fixtures (the build's choice, under CC.R15).
*Why the three.* The rule for a job of another embedding space was closed by the reviews of U7's specification and
build: this unit makes that code callable and does not move what it does.

## 7. The profile ids of model identity v1
**CC.R18. A script prints them; the server does not compute them.** `chronicle/scripts/` gets a script that takes, as
arguments, the members of today's registry rows of the owners' target and of its embedding space (the embedding model,
its revision, the dimensions, whether they are sent, the two prefixes; the annotation model, its revision, the request
policy's identity, the response bound; the passage identity) and, for each of `embedding.endpoint` and
`annotation.endpoint` of the configuration of that time, the address or its hash, and prints four ids: the v1 space's
and the v1 profile's, and the v2 space's and the v2 profile's that the same members give. It reads no database and no
file. Its v1 profile id is a CANDIDATE of CC.R1. No address of a deployment is written into a file of the repository.

    endpoint(a) = SHA-256, in lower-case hexadecimal, of the UTF-8 bytes of the address a itself (no quotes, no escapes); id(x) = that digest of the UTF-8 bytes of the compact JSON text of the array x
    v1 space = id(["embedding-space-v1", endpoint(embedding.endpoint), model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, "cosine"])
    v1 profile = id(["context-aware-problems-profile-v1", v1 space, ["index-profile-descriptor-v1", [endpoint(annotation.endpoint), model, revision, policy identity, text(bound)], passage identity]])
**[O]** They are the two functions of the code at `3a13e3468^`: `Wire.hash` of an endpoint's address, a digest of the
string's own bytes (`Core.scala:30`; `IndexProfiles.scala:11`, `:22`), and the digest of an array's compact JSON text
(`:26-27`; `shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:18-19`). A run of that time
stored `K` with the v1 profile id in the profile's place (`IndexCheckpoints.scala:26-28` at `3a13e3468`), and both
relocations kept those hashes and required the v2 profile derived from the v1 rows to be the configured one
(`ModelIdentityMigration.scala:56-67` there; `docs/drafts/20261118-1100-legacy-data-retirement.md`, 2.2, step 4).
**[I]** So every member but the two addresses is in today's registry, and the v2 ids that the script prints are the
ids of the owners' target and its space there: an operator who sees another id has mistyped a member.
*Refused.* In a string member: a quote, a backslash or a character outside U+0020 to U+007E (its JSON text is then the
member between two quotes). In an address, digested as bytes and not as JSON: an empty one, or a character outside
U+0021 to U+007E (a stray space or line end would change the id unseen; the operator then gives the hash). Dimensions
that are no integer, a `sendDimensions` that is no boolean, a hash that is not 64 lower-case hexadecimal digits.
*Why outside the server.* Ruling 7: a candidate is an opaque id to the count, and the formula of a retired identity
does not return to the server. *Why an address or its hash.* **[M 48]** Two registered profiles of retired policies
still have a descriptor of the v1 form whose first annotation member is a hash: the hash of the annotation address of
that time is in the registry, and nothing of the embedding address is. *How the script is checked.* **[O]** The
history fixes no value: the test trees at `3a13e3468^`, at `3a13e3468` and at the tag `legacy-retirement-tooling` hold
no literal id and compute what they compare. So (a) for a fixture configuration the script's v2 ids equal
`IndexProfileCatalog.current`'s, which holds its JSON text and its array digest to the server's; (b) for invented
values, distinct where two members could be swapped, its v1 ids equal a pinned vector's, of three values, an
endpoint's hash, the v1 space's id and the v1 profile's id, and again with that hash given for its address. The vector
is made once by the build with an implementation apart from the script, the retirement's SQL at that tag
(`scripts/one-off/legacy-retirement/sql/chronicle/30-identity.sql`): the hash by its helper `lr_sha256` (`:40`), the
ids by the expressions of its checks of a v1 space (`:81`) and of a v1 profile (`:114`); it is recorded with its
statement.

## 8. Texts
**CC.R19.** `docs/operations.md`, in the section "A change of the embedding model" that U7.R28 makes, under the first
precondition: the command and its arguments; that it is run with the release that holds U7, beside a serving process
and not beside a start; the precondition's two orders (below); each line with the meaning of each number (CC.R4,
CC.R12, below); that only an output with the last line `complete` is a count; that `faulty` above 0 is resolved before
a change; the script of CC.R18 with what the operator compares; and that the count is taken again when the destination
is known and differs from the one counted (a return, U7's 7.2). The usage line of `Main.scala:44` names the command.
*The two orders.* With the unchanged identity, before the embedding model is changed: `counted=new-space`. And, where
an earlier release has already adopted another manifest and owners still target the earlier profile, or where the
first start of U7 is the change (U7's 3.2, 8.5, U7.R28), before that first retargeting start, with the configuration
that the start will have: `counted=pending`. `identity=unverified` in the first line says that the saved manifest was
counted because the service could not be asked (`EmbeddingIdentity.scala:153-164`): it is no evidence of what the next
start with a reachable service resolves, and the count is taken again when the service answers. **[M 51]** The team's
deployment is in the state that makes the second order possible: it runs a release with the identity unit, without U7.
*What Q445 counts apart* is four numbers, each of sessions that the change leaves out (CC.R12): `unmatched`,
`carriedFailedPublished` and `noJobPublished` of the total with `indexing=on` (the other is in no reader's view,
U7.R20), and `otherIdentityPublished`, of the same eligibility (CC.R12). **The sum is of the owners that the start
retargets and of the `otherIdentity` owners. The sources of owners already at the destination are not classified by
the count:** `unselected` prints their published number, and where it is above 0 the line `not classified` says that
the sum does not include those of them that wait today and that U7.R23's read counts `waiting` (no dashboard
shows that read yet: the view is a unit of its own).
**[I]** The check's sequence gives such a source: a release before U7 adopted the destination's manifest, and an
owner's rebuild under it moved the target and queued a job for each live head (`ReindexCohort.scala:64`, `:69`), each
publication staying: `pending` while its job is under way, `waiting` once it failed. **[N]** Whether another sequence
does. **[I; M 43, M 44]** The team's database has none: every published source is published under its owner's target.

## 9. Cost, and what waits
### 9.1 What the walk reads
| | By the code |
|---|---|
| **[O]** a session's unit, always | its row (CC.R4); for a queued row the head's layout and count (`RevisionContent.scala:33-36`, `:76-84`: with the envelope, which the count does not use) and two statements for what is published (`PublishedDecisions.scala:73-93`) |
| **[O]** its messages | the head's, up to the first window that is not expected: 64 stored sizes a statement, then runs of at most 1 MiB (`RevisionContent.scala:141-148`, `:173-177`), so a value is read for its size and again for itself; three statements more a read for the savepoint (CC.R9) |
| **[O]** each expected window | the chain of U7.R9 (`PublishedDecisions.scala:155`: once a window as built and for a job; once a unit for the count, CC.R21); the governing run's row with its value (`:133`) and one statement for the decision's job, revision and registry rows (`:51-55`; for the count once a unit for each job, CC.R21), or for a reference one statement, which returns the holder's values with the reference's row and is sent at each reference by the job and the count alike (`:136-141`; CC.R21), and the same second for the named decision's job (`:144`); two or three SHA-256; the decode and the application, which builds the pieces too (`ProblemPassages.scala:189-195`). No chunk, vector, embedding part or word list |
| **[O]** a head without an epoch | its envelope is NULL and its snapshot is stored whole (`chronicle/migrations/024_epoch_layout.sql:62`; **[M 47]**, its output 47b: 14.14 % of the revisions). `claimed` reads the snapshot once (`RevisionContent.scala:41-44`); the chain's statement, for each member on such a revision, and the statement of `verified` evaluate `snapshot->>'digest'` (`PublishedDecisions.scala:105`, `:51`): the whole stored snapshot is read and decompressed by each. A job of another embedding space sends both for each of its windows (U7's amendment B12); the count sends each once a unit (CC.R21). This account is of own decisions: where the compared decision is a reference, its statement takes the holder's digest from the whole snapshot again, at each reference, for the job and the count alike (`:137`; CC.R21) |

### 9.2 Read on the team's database (2026-12-06, 01:36 to 01:39 UTC)
| Reading | Answer | For the count |
|---|---|---|
| **[M 43]**, **[M 44]** | 13,067 live sources of one owner, whose target is registered, whose user is enabled and has no preference row. 13,008 published at their head with a `Complete` job; 20 published below their head (8 `Failed`, 9 `Queued`, 3 `Running`); 39 never published (33 `Failed`, 6 `Queued`). None published under an unregistered profile | with the unchanged identity: one owner's line; 13,026 sources to walk; `carriedFailed` 41, of them published 8; `noJob` 0; `unregistered` 0. Each of the 13,028 published sources is published under its owner's own target: none of an owner at the destination is of another space (CC.R19) |
| **[M 45]** | 13,028 published sessions; 109,392 windows recorded by 13,020 head jobs; 63 sessions above 100 windows, 4 above 1,000, the most 1,419. 9,908 are published on a revision of an epoch: 2,056,891 messages, 7.27 GB of stored message bytes, the largest session 128 MB, the median 0.47 MB. 3,120 are published on a revision with a snapshot of its own, whose sizes no row records | about 109,000 expected windows, so of the order of 330,000 statements for them. The text read: 7.27 GB and, for the 3,120, **[N]** at most the 26.4 GB of `ch_messages` |
| **[M 46]** | `ch_index_checkpoints` 120.4 GB (119.8 out of line), `ch_revisions` 43.4 GB (43.3 out of line), `ch_messages` 26.4 GB in 12.5 million rows, `ch_epoch_messages` 4.9 GB in 2.0 million, `ch_generation_lineage` 170 MB | the walk reads decisions by their key, never the embedding parts that fill the first. For a head with a snapshot of its own `claimed` reads the snapshot to answer an envelope that the count does not use, and, sent at each window, the chain's statement and `verified`'s read it twice more (9.1; CC.R21) |
| **[M 47]** | 13,030 published generations, 10,372 at version 0; chains of 40,425 members in all, the median 1, the 99th percentile 36, the longest 1,041; no gap and no member without a run, a job, a binding or an envelope's digest | a lower bound of `unmatchedChain`: 0 |
| **[M 48]** | the two profiles of today's policy are not of the v1 form; two profiles of retired policies are, each with a hash as its first annotation member; no space of the v1 form | CC.R18. Four profiles in all, as at **[M 32]** (2026-12-05 13:42 UTC), which had them on one embedding space: **[I]** the same four on that one space, so no source is published under a registered profile of another space (CC.R19) |
| **[M 49]**, **[M 50]** | the list in reference form, executed: 135 ms. The chain's statement for the chain of 1,041 members: 54.8 ms (U7's 4.3 has 4 ms for 22 versions on synthetic rows) | the list is no cost; the chain is the cost of a window in a long lineage |
| **[M 51]** | the ledger of migrations holds 34 and 36 to 39 since a release of 2026-12-05 22:47 UTC; `ch_embedding_manifests` exists | CC.R1's row 33 is there; the count's first run there is on a database that U7 has not migrated until U7 is installed |
| **[M 54]** (reading `c9`, 2026-12-06 03:25 UTC) | 3,115 published heads without an epoch, none above lineage version 0; their stored snapshots 2.35 GiB together, the median 294 kB, the 99th percentile 8.7 MB, the largest 88.1 MB; 29,001 windows, the most of a head 911; windows times stored size 320 GiB in all, 73.6 GiB for the largest session | read at each window, as a job reads: about 640 GiB of stored snapshot bytes in all and 147 GiB in one unit. In CC.R21's order each snapshot three times in its unit (`claimed`, the chain's statement, the values of the head's job): about 7 GiB in all. Both figures are of own decisions: these heads' publishing runs hold no reference (**[M 55]**) |
| **[M 55]** (2026-12-06 03:51 UTC) | of the 3,115 published heads without an epoch none lacks a recorded run, and none has a reference of stage `Annotation` under the run that published it: 0 references | before the first change a walk compares no reference of these heads, and the holder's read of CC.R21 costs nothing there. After a first change every session that was embedded again is published by a run that recorded a reference for each decision it took (`PublishedDecisions.scala:207-209`, `:228`): before a second change the holder's read is made at each window whose published decision such a run took, from the whole snapshot where the head has no epoch (section 12) |

### 9.3 What waited for the coordinator's word: measured on synthetic rows (2026-12-06, 02:24 to 03:20 UTC)
| | **[X]** Measured (`docs/drafts/20261205-0030-embedding-models/u7c-measurements/`: the scripts, every plan, the summaries) | Load of 1 minute before, after |
|---|---|---|
| The rows | A scratch cluster made for this (PostgreSQL 18.7, the schema that a start of this tree makes, 8 GB of shared buffers; the rows just written, on a host with memory for all of them) at the counts of **[M 43]** to **[M 47]**: 13,067 sources of one owner, 13,028 published: 9,908 on an epoch (77,708 windows; 2,055,772 messages of 3.5 kB, 7.27 GB), 3,115 at a head without an epoch (29,001 windows) and 5 below a head that does not continue them; chains of 40,423 members, 10,370 of one member, the longest 1,041. **Assumed, since no reading has it:** the chain of 1,041 is the head of 1,419 windows', and every chain of more than one member is of an epoch; the snapshot of a head without an epoch holds, uncompressed, its messages and as much again as its files: stored, 2.91 GiB in all, the median 432 kB, the largest 98.1 MB for the head of 911 windows, which against **[M 54]** is 24 % more in all, 28 % more windows times stored size (410 GiB) and 13 % more for the largest session (83.2 GiB), so the figures of the first order lean high by about that; a decision is 2.5 kB; no message is above the size of a run | |
| What stands in for the walk | The command does not exist: a psql script with one unit of CC.R8 for each source and in it the statements of CC.R4, CC.R5 and CC.R9 in their order, in the server's texts with the ids as literals: 756,027 statements for 106,709 windows and 50,782 reads of 64 messages. **Not in it:** the cut, the hashes, the decoding and the application of a decision (the JVM's work); a cold cache; the team's skew of sizes. Each timed set started below a load of 50 and was run once. In CC.R21's order it is a stand-in for the reads too: at a unit's first expected window it sends the chain's statement and the values' statement for every job of the chain, whether or not its member governs a window, and in neither order does it send the statement of a reference (`walk.py:98-101` there) | |
| **[W 1]** | The list, in the reference form of reading `c7`: 114.7 ms (135 ms on the team's rows, **[M 49]**). A unit's statements for a median session on an epoch (5 windows, a chain of one member): 0.02 to 0.15 ms each to execute and 0.04 to 1.4 ms to plan; a read's two statements 0.68 ms (64 sizes) and 0.39 ms (64 values). The chain's statement for 1,041 members: 10.9 ms, and 7.6 ms asked again (54.8 ms the one time on the team's rows, with 497 blocks read from disk, **[M 50]**). For the head of 911 windows without an epoch (a snapshot of 98 MB stored): `claimed` 378 ms, the chain's statement 379 ms, `verified` 451 ms; for a median such head (4 windows, 0.42 MB): 1.0, 0.9 and 0.8 ms | 47.70, 51.81 |
| **[W 2]**, the chain and the values at each window, as a job sends them | 13,067 units in 2,910 s: 269 sessions a minute. The 9,908 on an epoch: 254 s in all, the median unit 16 ms, the longest 12.6 s (the head of 1,419 windows with the chain of 1,041). The 3,115 at a head without an epoch: 2,657 s in all, the median unit 21 ms, the longest 563 s (the head of 911 windows); the 15 units above a minute are all such heads | 49.50, 53.61 (between 22 and 94 while it ran) |
| **[W 2]** again, in CC.R21's order (03:33 UTC) | the same rows, loaded anew: 13,067 units in 194 s, 4,036 sessions a minute (596,050 statements). The 9,908 on an epoch: 129 s in all, the median unit 9 ms. The 3,115 at a head without an epoch: 65 s in all, the median unit 12 ms. The longest unit 1.9 s, the head of 911 windows without an epoch (24,105 messages in 377 reads, its snapshot three times); then 1.7 s, the head of 1,419 windows (the chain's statement once, the values' statement for each of its 1,041 jobs, which is the most that CC.R21 allows). Three units above a second, none above ten | 44.83, 49.75 |
| The longest unit, and no bound | The 563 s are one thing: for a head without an epoch the chain's statement and the statement of `verified` each read and decompress the whole snapshot for each expected window (9.1), 0.62 s a window at 98 MB stored. That is 91 % of this walk's time, and it stands on the assumed sizes: on the team's rows it is the sum over such heads of windows times stored snapshot bytes (here about 6 ms for a window and MB), 320 GiB **[M 54]** where these rows have 410 GiB. In CC.R21's order the same head's unit was 1.9 s. The 12.6 s are the chain's statement asked once for each expected window (7.6 to 10.9 ms here) and 133 MB of messages read twice in 587 reads. The "about 78 s" of this document's first form was 54.8 ms **[M 50]** times the 1,419 windows of **[M 45]**: two readings that need not be of one session, and a time taken once, with blocks read from disk. It is no bound, and neither is 12.6 s, which rests on the same pairing. A walk can also end at its first window (CC.R5, CC.R7), whatever its session's size. **No bound of a unit as a whole is derived** | |
| **[W 3]** | The reads alone of every tenth session (1,307 sessions, 4,362 reads): 6.59 s inside savepoints, 5.83 s with the two settings set at each read and left: 0.17 ms a read, 9 s of this walk. The whole units of the same sessions: 192.9 s with the savepoint after 196.4 s with the settings held, the load falling between them; for those on an epoch 18.14 s against 18.13 s. The plans with the settings held for the unit: two of a unit's ten statements change, the read of the values (an index scan for a bitmap scan and a sort: what the settings are for) and `published` (nested loops for a merge join over a sort). In the four fixtures' plans, each run once, the read of the values was faster held in each (0.34 to 0.37 ms for 0.38 to 0.56 ms), and `published` faster held in two (0.07 and 0.06 ms for 0.10 and 0.09 ms) and slower in two: 0.136 ms for 0.118 ms at the head of 1,419 windows, and 0.237 ms held for 0.132 ms by default at the head of 911 windows without an epoch. Single runs establish no regression and exclude none. The chain's statement keeps its sort | 48.76 falling to 32.99 over the four sets |

**CC.R20. The build measures before the first count on a deployment:** with the command, on synthetic rows of the
team's counts, the sessions a minute, the longest unit with its session's windows, chain and snapshot, and the
command's heap; CC.R19's text gets a count's expected length from it. *Why.* 9.3 times a script, on assumed sizes.

**CC.R21. The count reads once a unit the chain and a decision's job's values, and a reference's holder at each
reference** (the coordinator's rulings, the second after the last check). **Once:** (a) the chain of the published
generation, read at the unit's first expected window and held for the unit; (b) the three values that `verified` reads
of a decision's job (its profile, its revision's binding id, and the digest, which for a head without an epoch is
taken from the whole snapshot), read at the first decision of that job that the unit compares and held likewise: at
most once for each job of the chain, never for a member no decision of which is compared, and once for a job outside
it that a reference names. **At each window, as today:** the row of a decision. **At each reference, as a job reads
them:** the HOLDING job's values, its profile and its revision's binding id and digest, which the statement of a
reference returns with its row (`PublishedDecisions.scala:136-141`; `:137`, `:139`) and from which `:142` computes the
reference's input hash again. The count sends that statement as a job does, text and parameters: for a head without an
epoch each compared reference takes the digest from the whole snapshot again. **[M 55]** Of the 3,115 published heads
without an epoch none has a reference of stage `Annotation` under the run that published it: before the first change
this costs nothing on the team's database; before a second it returns (9.2; section 12). **The rule is not implemented
twice:** `inputHash`, the test of a whole chain, the choice of the governing version and what `held`, `verified` and
`publishedDecision` decide from the values are one code for the job and the count; only the reading of (a) and (b) is
split off (CC.R14, row 8). **A job sends what it sends today** (CC.R17, unchanged: the same statements with the same
parameters in the same order at each window); that cost stays the job's, as U7's amendment B12 records.
*Why it is exact.* Every statement of a unit sees the unit's one snapshot (REPEATABLE READ; CC.R8, CC.R9), so the
chain and a job's values are the same rows at every window of the unit: read once, they are what a read at each window
returns, not an approximation of it. *Why.* Read at each window, the snapshots of the 3,115 published heads without an
epoch are read and decompressed twice a window: about 640 GiB of stored bytes, 147 GiB for one session **[M 54]**,
through the cache of a database that serves, beside a unit that held its snapshot for 563 s on the synthetic rows
**[W 2]**. In the ruled order the walk of those rows took 194 s where it took 2,910 s, and its longest unit 1.9 s.

## 10. Tests
The suite `EmbeddingChangeCountTest`, on PostgreSQL, with the fixtures of U7's suites; CC.N12 to CC.N14 stand where
their subjects' suites are. A session's class is read from the function that the command prints from.

### 10.1 Cases
| | Case |
|---|---|
| CC.N1 | **What the command reported is what a start and the jobs do.** A fixture in which every source's class is exact for the destination that the case's start then uses: a session of each row of `noJob`, of `carriedFailed`, of `nothingExpected`, of `verified` and of each reason of `unmatched`; no `unregistered`, no `faulty`, no `notWalked`. Beside them an owner of another descriptor, one whose target is a registered profile of a policy that is not executable and one with an unregistered target, each with a session published under a profile of another space than the destination's: none has an owner's line, and the line `unselected` has each under its kind (`otherIdentity`; `unknown`, twice). And a second owner of another descriptor, whose indexing is off, with a session published so: it is in `otherIdentityOwners`, which is 2, and its session is not in `otherIdentityPublished`, which is 1. The count; then a start under the destination and the worker over every job, with an annotator that fails the case when it is asked for an expected window. The owners counted are the owners retargeted (the record's `owners`). For a `noJob` source the start makes no job: no row of `ch_jobs` under the destination's profile is inserted or written for it; a `carriedFailed` one's is `Failed` with the earlier code; a `verified` one's publishes, or reaches its first window beyond the publication, without a failure; an `unmatched` one's is `Failed` `annotation-decision-unmatched` at the window, with the `stored` of its reason in the job's line; a `nothingExpected` one's runs and does not fail `annotation-decision-unmatched`. `jobsQueued` is the sum of `verified`, `nothingExpected` and `unmatched`, and `failuresCarried` is `carriedFailed`. Three times: an unknown destination (`counted=new-space`); a known registered one (owners left on another space by a registration without a start, `ContractStore.register`), whose fixture also holds an owner at the destination (`atDestination`) with two sessions published under a profile of another space, the job of the one's head under the destination's profile `Queued` and of the other's `Failed`: `atDestinationPublished` is 2, neither session is in an owner's line or in a number of CC.R19's sum, and the line `not classified` follows `unselected` with CC.R12's sentence, which the other two runs do not print; a session of the first `otherIdentity` owner that is published under a profile of the destination's space and is not in `otherIdentityPublished`; and three sources that a return finds published under the destination's profile (U7's 7.2). One at its head, with that profile's `Complete` job: it is `noJob` and `noJobEmbedded` and not `noJobPublished`, the start makes no job for it, and that job is after the start as it was before. Two below their heads, one whose head has a `Failed` job under the earlier target and one whose head has none: they are `carriedFailed` and `noJob` and in neither published number, and `carriedFailedPublished` and `noJobPublished` are the sources of the two classes that are published under the earlier space; a known one that no row registers (the next space's configuration, counted before its start) |
| CC.N2 | nothing is written, in the whole command: the rows of `ch_index_checkpoints`, `ch_index_checkpoint_refs`, `ch_jobs`, `ch_owner_targets`, `ch_sources`, `ch_index_profiles`, `ch_embedding_spaces`, the ledger of adoptions, `ch_run_continuations` and `ch_embedding_space_changes`, read before the command's first statement (the identity stage's read of the ledger, CC.R8) and after its end, are equal by content; **and** the command ended as a count does, with the last line `complete`, the status of success and no line of a failed command (a write that the database refuses changes no row, and ends the command otherwise). Over the fixture and the configuration of CC.N1's third run, where the resolved manifest is not the saved one and no row registers the resolved profile. Each unit reported read-only at repeatable read; the output holds no id of a session and no id of a candidate |
| CC.N3 | only a verified published decision is taken: the sessions of U7's N4, N20, N27 and of the last part of N29 (a decision for the input in another run, behind a reference, under a content key, in a run that the job would continue) are `unmatched`, each under its reason, and none `verified` |
| CC.N4 | a unit that meets a statement timeout is `notWalkedTimeout`, one that waits out a lock timeout `notWalkedLock`; the other sessions are classed, the last line says `incomplete`, and the status is a failure. A unit whose connection the suite ends: the command ends with the one line of a failed command and no last line, and no later session is read. A statement timeout in the list's unit: the same end, and no line of the count. A command that the suite stops during a unit (the hook) has written no last line. No worker runs in this case |
| CC.N5 | a source that is purged, one whose head moves, and one whose owner switches to another annotation identity, each between the list and its own unit (through a hook that the suite passes to the walk), is classed as its unit finds it: `noJob`, the new head's class, `noJob`. A source that is ingested after the list (the hook) is in no line: `sessions` of the first line, of its owner's line and of the last line are the list's |
| CC.N6 | one snapshot: a purge of the session that commits between two reads of its unit (the hook, after a read) leaves its class as the unit's snapshot has it. After a read the unit's `enable_sort` and `enable_incremental_sort` are what they were before it. From another connection an exclusive lock on `ch_jobs` is refused during a unit and granted between two; one on the relation of the session's messages is granted during the unit, once a read has ended (the hook), and is given back before the next read |
| CC.N7 | a source published at its head under a profile that no row registers, its head's job `Failed`, and one with the job `Queued`: both `unregistered` with an unknown destination. Then a count and a start of its own under each of two concrete destinations. Where that profile is the destination both are `noJob` and `noJobEmbedded`, `noJobPublished` is 0, and the start makes no job for either. Where another profile is, the first is `carriedFailed` and not `carriedFailedPublished` (its publication is of no registered profile), and the start carries its failure (`failuresCarried` 1), the second is `nothingExpected` and the start queues its job (`jobsQueued` 1), which runs without an expected window |
| CC.N8 | an owner whose user is disabled and one whose user is enabled with indexing off: each has a line with `indexing=off` and its classes, and its sessions are in the second total alone; after the start no claim takes their jobs |
| CC.N9 | candidates: a session whose published run stored its decisions under another profile id (the fixture computes them with `PublishedDecisions.inputHash`). Without a candidate: `unmatchedOwn` 1, `unmatchedOwnCandidate` 0. With that id: 1, and its line has the session and its windows. With a second id beside it: that one's line has 0. A session one of whose windows is under a third id is not counted. A decision of another session's job whose hash matches under the candidate is not taken. The classes are the same in every run; a keyed decision that does not verify is counted in `unmatchedOwnKeyed`; after the start the session's job fails `annotation-decision-unmatched` |
| CC.N10 | a taken decision whose value does not hash to its output hash, one that does not decode and one that cannot be applied are `faulty` under `internal`; a session with a message beyond the indexing budget is `faulty` under `index-budget-exceeded`; a line for each code; the command completes. Apart from CC.N1's worker (a worker stops on `internal`, `Models.scala:983`): after a start, a worker of its own for each such session, which ends `internal` on the session's job, or whose job fails `index-budget-exceeded` for good |
| CC.N11 | without the two tables of migration 040 and ledger row 40 (dropped by SQL, since every fixture database has been started): the lines of CC.N1's second run. Without ledger row 33: `migration-required` with CC.R1's message, and no unit after the check |
| CC.N12 | the two statements of a start's retargeting equal their pinned texts (CC.R16) |
| CC.N13 | the statements that the attempt of a job of another space sends, each with its bound parameters, equal their pinned list in its order (CC.R17) |
| CC.N14 | the script (CC.R18): its v2 ids equal the catalog's for the fixture's configuration; given the invented values, distinct wherever two members could be swapped (the two addresses, the two models, the two revisions, the two prefixes, the dimensions and the response bound), with both addresses as addresses, its v1 ids equal the pinned vector's, and given the vector's endpoint hash in that address's place (the path of a supplied hash) they equal them again; refused: a member with a quote, a backslash or a character outside U+0020 to U+007E, an address that is empty or has a space, and a hash that is not 64 lower-case hexadecimal digits |
| CC.N15 | arguments: a candidate that is no id of 64 hexadecimal digits, and one given twice, are refused `invalid` before the database is read; the first line has `candidates=<n>` and the resolution's word |
| CC.N16 | the continuation under candidates changes no class (CC.R7). Two sessions are `unmatched` with the reason `own`, and the decision at that window verifies under the candidate. In the continuation of the first a statement ends by a statement timeout (the hook); in that of the second a later decision does not decode. With the candidate: both `unmatched` and `unmatchedOwn`; `unmatchedOwnCandidate` 0, `unmatchedOwnCandidateUnfinished` 2, the candidate's line 0 sessions; `notWalked` 0, `faulty` 0 and no line of a code; the last line `complete`, the status success. Without the candidate: the same classes, and `unmatchedOwnCandidateUnfinished` 0 |
| CC.N17 | what a unit reads once, and what at each reference (CC.R21). Three sessions. (a) A head without an epoch with three expected windows of own decisions. (b) A session on an epoch whose chain has four members: three that each govern an expected window of own decisions, and one that governs none (it begins at the window where its successor begins). (c) A session that a change embedded again: its published run holds, at each of its two expected windows, a reference to a decision of the job of the earlier profile, which is outside the chain. The observer of CC.N13 hands the statements of each unit in their order, each with its bound parameters, and the order and the job ids are asserted. (a): the chain's statement once; the values' statement once, bound to the job of the chain's one member; the row of a decision at each window. (b): the chain's statement once; the values' statement three times, each at the first window that its job's member governs and bound to that job, and never bound to the job of the member that governs none. (c): the chain's statement once; at each window the statement of a decision's row, which returns none, and then the statement of a reference, bound to the holding job, its run and the window, so twice, as a job sends it; the values' statement once, bound to the named job, after the first reference. The classes and reasons of these sessions, and of CC.N3's, equal those of the same walk given the reader that a job gives, which asks at each window |

### 10.2 For each requirement
| Requirement | The case that fails without it |
|---|---|
| CC.R1 | CC.N15; CC.N11 (the refusal without row 33; the same lines without migration 040); CC.N2 (no adoption, no profile registered) |
| CC.R2, CC.R3 | CC.N1, second and third run: with the registry row in the place of the values the third selects nobody; CC.N8; CC.N1 (the owners that are not selected have no owner's line and are in the line `unselected`, each under its kind); CC.N5 (a source that arrives after the list) |
| CC.R4, CC.R5 | CC.N1 (each row against the start, each queued row against its job); CC.N7; CC.N5; CC.N3 |
| CC.R6, CC.R7 | CC.N3 (each reason against the job's line); CC.N9; CC.N16 |
| CC.R8, CC.R9, CC.R10 | CC.N2; CC.N6 (one snapshot; a read's settings; the lock of a read on the messages' relation, against the unit's on `ch_jobs`). That a unit has no deadline is held by review |
| CC.R11 | CC.N4 (a session's unit; the list's unit; a lost connection); CC.N10 |
| CC.R12, CC.R13 | CC.N1 (the sums of each line; the published numbers and `noJobEmbedded` against the fixture; the line `unselected`, the owners whose sources `otherIdentityPublished` counts, and the line `not classified`); CC.N7; CC.N8; CC.N9; CC.N16; CC.N4 (`incomplete`; no last line of a stopped command); CC.N5; CC.N2 (what is printed) |
| CC.R14, CC.R15 | CC.N1: a rule of the count's own shows as a class that a start or a job contradicts. That no other code of U7 changes, and that no case changes an assertion, are held by review of the changed lines, with U7's suites and the job's on the built tree |
| CC.R16, CC.R17, CC.R18 | CC.N12; CC.N13, and CC.N9 (the job fails where a candidate would verify); CC.N14 |
| CC.R19, CC.R20 | by review of the texts; by the build's report |
| CC.R21 | CC.N17 (what is read once, what at each reference, and nothing of a member that governs no window); that a job's statements do not change is CC.N13's |

### 10.3 Single mutations, for an independent run after the build
| | Mutation | Must fail |
|---|---|---|
| X1 | the walk records the reference of a decision it takes | CC.N2 (the database refuses the write in a read-only unit: no row differs, and the command does not end as a count) |
| X2 | for an expected window without a published decision the walk takes the decision that a run which the job would continue holds for the input | CC.N3 (its session with a decision in such a run is `verified`) |
| X3 | with the unchanged identity U7.R5 is evaluated for the resolved profile itself | CC.N1, first run: every session `noJob` |
| X4 | the last line says `complete` although a session was not walked | CC.N4 |
| X5 | a session is classed by the list's snapshot | CC.N5 |
| X6 | a read of messages runs in a transaction of its own | CC.N6 |
| X7 | a read's savepoint is released without a rollback | CC.N6 |
| X8 | an unknown destination classes a publication under an unregistered profile as `carriedFailed` | CC.N7 |
| X9 | the sessions of an owner that no claim asks are in the first total | CC.N8 |
| X10 | `indexing` is the user's `enabled` alone | CC.N8 |
| X11 | under a candidate a decision of another session's job is taken | CC.N9 |
| X12 | the job's one call of the read passes, in the place of no candidate, the profile id under which CC.N9's fixture stored its decisions | CC.N9 (after the start the job takes them and does not fail `annotation-decision-unmatched`) |
| X13 | a lost connection is counted `notWalked` and the command goes on | CC.N4 |
| X14 | a `DomainError` of the walk ends the command | CC.N10 |
| X15 | the selection of a known destination reads its registry row | CC.N1, third run |
| X16 | the count's row for a `Complete` job whose head is not published under the identity is a queued job | CC.N1 |
| X17 | one token of the retargeting's composed statement differs | CC.N12 |
| X18 | `noJobPublished` counts every `noJob` source | CC.N1 |
| X19 | the command records the adoption that it resolved | CC.N2 (a row more in the ledger of adoptions) |
| X20 | the script hashes the v1 space with the v2 label | CC.N14 |
| X21 | for an expected window without a published decision the walk takes the decision that the lookup by content key finds | CC.N3 (its session with a decision under a content key is `verified`) |
| X22 | the command registers the profile that it resolved | CC.N2 (a row more in the registry; or, in a read-only unit, a refused write and no count) |
| X23 | `noJobPublished` counts the sources of `noJobEmbedded` | CC.N1, second run; CC.N7 |
| X24 | `carriedFailedPublished` counts a source that is published under a profile of the destination's space below its head | CC.N1, second run |
| X25 | the continuation under candidates is not kept apart: what ends it is classed as CC.R11 classes it in the walk before | CC.N16 (the session of the timeout is `notWalked` and the last line `incomplete`; the other is `faulty`) |
| X26 | the line `unselected` puts an owner whose target is of a policy that is not executable under `otherIdentity` | CC.N1 (or the case that section 12's last point allows) |
| X27 | the script digests an endpoint's address as JSON text, between quotes | CC.N14 (the pinned vector; the v2 ids still equal the catalog's) |
| X28 | `carriedFailedPublished` counts a source that is published under a profile that no row registers | CC.N7 |
| X29 | the count's unit reads the chain at each window | CC.N17 (the chain's statement is sent more than once in each of its units) |
| X30 | the count's unit reads a job's values at each decision of that job that it compares | CC.N17 ((a): three statements of the values where one is asserted; (c): two bound to the named job) |
| X31 | `otherIdentityPublished` counts the sources of another space of an `otherIdentity` owner whose indexing is off | CC.N1 (the number is 2 where 1 is asserted) |

## 11. Choices
| | Choice | Rejected | Why |
|---|---|---|---|
| CC.C1 | the destination is the configuration's: known where U7.R1 selects for it, unknown otherwise (CC.R2; 15.1's C14, by values) | a manifest or a second configuration given to the command | the count waits for no new model's identity; what depends on an unknown destination is a class of its own (CC.R4) |
| CC.C2 | one session after the other, each in a read-only unit of its own, no bound, no resume (CC.R8, CC.R10; 15.1's C15) | one transaction for the walk; several sessions at once; a deadline; a place to resume from | a snapshot held for the walk holds back every vacuum; one connection is one lane's reads; a deadline makes a session uncountable; the command keeps no state |
| CC.C3 | a read's planner settings end with a savepoint (CC.R9) | the settings for the unit; a `RESET` | the unit's other statements run as a job's do; a rollback restores the value before |
| CC.C4 | candidates are ids given as arguments, computed by a script outside the server (CC.R7, CC.R18) | the addresses given to the command; a list in the configuration | the server holds no formula of a retired identity; a job's rule is not this unit's |
| CC.C5 | the count is PostgreSQL's alone and calls U7's code, changed in seven places, six that make it callable and row 8's split of a reading from the deciding, under three conditions (CC.R14 to CC.R17, CC.R21) | a port's member with a memory model; a copy of the rule | no contract needs it; a copy drifts |

## 12. Not part of the unit, and not established
**Not part.** A job that tries candidates: a change of U7.R10, asked of the owner (section 14). The two addresses of
the team's deployment of that time: the coordinator's to look up, at the first count there (ruling 7). A job that
reads the chain or its decisions' jobs' values once an attempt (U7's amendment B12 keeps the job as it is; CC.R21 is
the count's). Reading a reference's holder once a unit: it is read at each reference (CC.R21), so before a second
change at each window whose published decision the first change's job took, from the whole snapshot where the head has
no epoch. A count on the ClickHouse store or in the memory model. A walk that resumes or walks sessions at once. A
walk of the sessions of an owner that U7.R1 does not select (CC.R12 counts them and reads no decision), and the split
of the published sources of owners at the destination into pending and waiting by the head's job (CC.R19). What mends
a `faulty` session. How long a change takes (U7.R26). A rebuild of one session (U7's O2). **Not established.**
- The times of the count as built: none is taken, the implementation not existing. Timed in reference form are, on the
  team's database, the list and the longest chain's statement (135 ms and 54.8 ms, **[M 49]**, **[M 50]**); the times
  on synthetic rows are 9.3's, of a script in the command's place: the JVM's work, a cold cache and the team's skew of
  sizes are not in them.
- Two states in which a known destination that is not registered and its values differ, both of rows that no writer
  makes: a registered profile of the destination's policy, descriptor and space under another id (U7's K22), which a
  start's job takes for its own space and the count for another; and a decision of a job under the destination's
  unregistered id, which a job verifies once a start has registered it and the count does not.
- That the server computes `K` again as it was stored for real sessions (U7's section 12): the first count shows it.
  `unmatchedOwn` is an upper bound of the sessions of 4.9, and `unmatchedOwnKeyed` and the candidates tell them from
  another cause.
- Where the embedding address of that time is: in the deployment repository's history, which this unit did not read.
  **[O]** The retirement names no backup for Chronicle (its 2.6: "For Chronicle: none, decision Q102"), and its two
  rollback copies of 2026-11-05/06 were to be dropped once it was verified (its decision Q96 D). Nor is it known that
  the hash in the registry **[M 48]** is of the address that the v1 profiles of today's policy had.
- The size of the messages of the 3,115 published heads without an epoch (their snapshots' stored sizes are
  **[M 54]**'s). `claimed` still reads each such snapshot once, to answer an envelope that the count does not use:
  dividing it is a change of older code that the build's measurement may ask for. What waits for a unit of the count
  (CC.R10) is inferred, not run.
- Whether a start tolerates an owner whose target is a registered profile of a retired policy (CC.N1's fixture of the
  kind `unknown`): if not, that kind's fixture lives in a case without a start, and CC.N1 keeps the other two kinds.

## 13. What this document changes of U7's specification
The coordinator amends that document. 15.1 as a whole is replaced by this one; the table has its sentences that do not
hold. Outside 15.1, by K24's list, sections 0, 1, 2.1, 3.2, 4.9, 6.3, 8.5, O1, O6, O12 and 12 point to 15.1 for the
count (0 and 1 were not read for this document): each such sentence, as 3.2's "the count is taken with the command of
the unit of 15.1, which is no start", is to name this document. U7.R28's first precondition also gains: the count is
accepted only with its last line `complete`, and `faulty` above 0 is resolved before a change. O1's option (c) names
"the backup that the retirement required before it applied" as a source of the v1 ids: the retirement names none for
Chronicle (section 12). 4.3's "4 ms for a lineage of 22 versions" stands beside 54.8 ms for 1,041 **[M 50]**. Section
15 adds: 3.2's last paragraph (`:447-450`), 8.5's row (`:1929`) and U7.R28's first precondition (`:1993-1996`) gain
CC.R19's two orders and its sentence on `identity=unverified`; U7.R20's "… counts them" (`:1567-1569`) and O6's list
of sessions (`:2392-2397`) name CC.R19's four numbers; 7.2's session of a return (`:1761-1763`) is `noJobEmbedded`.

| 15.1 says | Against the tree and the readings |
|---|---|
| its citations of `main:` | those of `Main.scala` hold as written. Moved: the claim's owners `Database.scala:484-489` (`:459-463`); the command's pool `PostgresLifecycle.scala:346-358` (`:246-250`); phase W `Models.scala:631-654` (`:595-621`); the reader `:593`, `:613` (`:563-565`, `:597-599`); the three `internal` faults `IndexCheckpoints.scala:265-269`, `Models.scala:273`, `:647` (`:93-97`, `:264`, `:611`) |
| "takes no start lock … as the reseed does not" | the reseed takes it (`ClaimOrderSeed.scala:27`); the likeness is of the ledger alone (`Main.scala:34`) |
| "It takes the configuration that the server has and nothing else" | and candidates (CC.R1); with a reported block it needs a reachable embedding service or a saved adoption (`EmbeddingIdentity.scala:155-164`), although an unknown destination reads nothing of the service |
| `pending` "where U7.R1 selects at least one owner for the deployment's profile" | by the built selection only where that profile is registered (`EmbeddingSpaceChange.scala:60`); CC.R2 evaluates by values |
| "no job of the new profile exists" | not guaranteed (227 failed jobs under an unregistered profile id, **[M 33]**) and not needed: U7.R5 writes such a row again with another run (`EmbeddingSpaceChange.scala:125-127`) |
| "The answer is the same for every embedding space that is not registered: nothing that U7.R5 or the walk reads depends on the new profile" | false for a publication under an unregistered profile (CC.R4); and the read as built finds the annotation identity through the claim's registered profile (`PublishedDecisions.scala:54`, `:76`, `:87`), so an unregistered one verifies nothing (CC.R14) |
| `nothingExpected`: "never published under the annotation identity, or its head is of another epoch"; `noJob` | four more states of the first (CC.R5); `noJob` also a source whose owner is no longer selected when its unit reads it (CC.R4) |
| the seven classes; "`notWalked` … a timeout, a lost connection, a deadlock's victim" | eight (CC.R4); a statement that ran or waited too long alone, any other failure of the store ends the command, and `faulty` is every failure of the walk's own code, by its code (CC.R11) |
| "It has no run"; "Every unit of work is a transaction that the command sets read-only"; "its row of U7.R5 again, on that unit's snapshot" | nor a rebuild's cohort: neither test of one is asked (`IndexCheckpoints.scala:335-336`; `PublishedDecisions.scala:90`, `:221`). Not the identity stage's read of the ledger; and the reader of the messages opens transactions of its own until CC.R9 binds it |
| "the read of U7.R11 is built in two parts … That division of the port is this unit's" | not needed; the changes are CC.R14's, under CC.R15 to CC.R17 |
| the lines; "`sessions` is the sum of the seven classes" | CC.R12: the resolution's word, the candidates, the line of the owners not selected, `indexing`, two totals, eight classes, the reasons of `notWalked`, the published numbers with `noJobEmbedded`, the continuation's number, the lines of candidates and of codes |
| the reads: "one probe … one SHA-256"; "on one connection" | 9.1; one connection at a time, of a pool. ("The chain of U7.R9" once a session: the count reads it so by CC.R21, a job once a window) |
| "table locks of the weakest mode only, which wait for nothing but a start's migrations"; "A unit has no bound … it lasts as long as its session's walk" | **[I]** the count's locks wait for every holder of an `ACCESS EXCLUSIVE` lock on a relation that it reads, a start's migrations and an operator's or a maintenance's DDL alike; what lengthens a unit, what waits behind one, and that a read's lock on the messages ends with the read, are CC.R9 and CC.R10 |
| "about 12,700 published sessions and of the order of 123,000 expected windows"; "the 8 sessions … and at most the 36"; the sizes "not read" | 13,028 and 109,392; 41 carried, 8 of them published; 9.2 (**[M 43]** to **[M 46]**) |
| "the sessions of 4.9 are its `unmatchedOwn`" | an upper bound (section 12) |
| N31 to N33, the row of U7.R32, W1 to W5 | CC.N1 to CC.N17 and X1 to X31; N31's list gains the registry's two tables; the state "no start of U7 has migrated" is made by SQL (CC.N11) |

## 14. The question to the owner, prepared
Asked by the coordinator when the first count's figures exist (ruling 7; U7's O1): **may a job try candidate profile
ids of model identity v1 for a published decision?** Put with: `unmatchedOwn`; its part with a content key, which is
of another cause; its part that the candidates recover, by candidate; the rest. Beside them the other numbers of
published sessions that stay out whatever the answer: `carriedFailedPublished`, `noJobPublished`,
`otherIdentityPublished` and the three other reasons of `unmatched`. With where the candidates came from, and that a
wrong one matches nothing. With the alternative's cost: an `unmatched` session returns to semantic answers only by its
owner's rebuild, which annotates that owner's whole archive, so candidates that recover some of an owner's sessions
save that owner's rebuild only if no other session of that owner still needs one, or if the owner leaves those out; on
the team's database one owner holds every published session **[M 43]**, and one rebuild annotates the whole archive
again, about 109,000 windows **[M 45]**. And with what a yes costs: a change of U7.R10's third condition, a list of
ids in the configuration, cases and mutations of its own, in a unit of its own; CC.R17 changes with it.

## 15. Changes after review
| Finding | What it was | What changed | Where |
|---|---|---|---|
| A1 | a session that a return leaves published under the destination at its head was in `noJobPublished`, which CC.R19 added to what Q445 counts apart | `noJobEmbedded` counts it and `noJobPublished` no longer does; the parity case asserts that no job is made, the destination's `Complete` job being from before the return. By the coordinator's second ruling the two published numbers count, by the publication's profile, the sources that are left out: one that is served under the destination's space, at its head or below it, and one of U7.R19's `unknown` are in neither. `otherIdentityPublished` has the same test, since it enters the same sum | CC.R4, CC.R12, CC.R19; CC.N1 (second run), CC.N7; X23, X24, X28 |
| A2 | under candidates the walk went on past the window where the job stops, and a timeout or a malformed decision there made the session `notWalked` or `faulty` and the count `incomplete` | the class and the reason are fixed where the job stops; the continuation is a diagnostic that changes no class, adds nothing to `notWalked` or `faulty` and does not make the count `incomplete`; `unmatchedOwnCandidateUnfinished`; the candidates' numbers are lower bounds | CC.R7, CC.R12, CC.R13; CC.N16; X25 |
| A3 | "`verified`: nothing; embedded again with no annotation request" | the expected windows take their stored decisions; a head ahead of its publication goes on with pending content, which asks the model; nothing happens for an owner that no claim asks. CC.R19's paragraph on each number is now the third column of CC.R4's table; changed in it: `verified` (this finding), `noJob` and the two published numbers (A1, F1), the searches of `unmatched` (recorded) | section 0; CC.R4; CC.R19 |
| B1 | the identity stage's read of the ledger is no transaction that the database holds read-only | not taken as a change of code, and CC.R8 keeps its sentence; the comparison of rows covers the whole command from before its first statement, the ledger of adoptions among the tables, beside the command's normal end | CC.N2; X1, X19, X22 |
| B2 | the session with the most windows was named as the longest unit | no bound of a unit as a whole and none derived; what lengthens a unit; what the three readings are of; what waits behind a unit | CC.R10; section 13's row on locks |
| C1 | row 5 changed the text of a statement that a job sends, which CC.R17 forbids; equal texts did not show another bound value; no means was named to observe statements | row 5 went: `publication` keeps its text and the count has a statement of its own over its joins, six changes; the case captures texts and bound parameters through the test tree's wrapper of the driver | CC.R5, CC.R14, CC.R17; CC.N13; CC.C5; section 12 |
| C2 | the floor was ledger row 32, and the shared `heads` reads two columns of migration 033 | the floor is row 33, with that reason and the reseed's message; no pruned projection. Read for "no object of a later migration": the migration files 034 and 036 to 040 (there is no 035) against the statements of the selection and `heads` (`EmbeddingSpaceChange.scala:59-61`, `:96-102`), of the read of a decision (`PublishedDecisions.scala:51-55`, `:74-77`, `:85-90`, `:104-110`, `:133`, `:136-141`), of the reader (`RevisionContent.scala:19`, `:23`, `:34`, `:42`, `:80`, `:143`, `:147`) and of the claim's predicate (`shared/service-auth/src/main/scala/ponygirls/auth/IndexingPreferences.scala:72-76`); the two tables of migration 040 are named by the retargeting's writes (`EmbeddingSpaceChange.scala:130`, `:133`), a start's record (`:52`) and step 3 of U7.R11 (`PublishedDecisions.scala:168`), none of which the count calls | CC.R1; CC.N11 |
| D1 | one `hash` over compact JSON text, also for an endpoint's address | two functions, named apart; what the script refuses in an address and in a member; a pinned vector of three values, an endpoint's hash among them; the question to the owner gains every number that stays out and what a candidate saves of a rebuild. Equal v2 ids show nothing of the two addresses, which a v2 id does not hold | CC.R18; CC.N14; X27; section 14 |
| E1 | the parity case held `unregistered`, `faulty` and `notWalked`, which a start's totals and a worker that stops on `internal` cannot meet | the parity case holds exact classes only; `unregistered` has starts of its own; `faulty` has workers of its own; the timeouts have no worker | CC.N1, CC.N7, CC.N10, CC.N4 |
| F1 | the owners that U7.R1 does not select had no line, and their published sessions are in what Q445 counts apart | the line `unselected`, in three kinds (the coordinator's ruling on them: the code's test of an executable policy decides between `otherIdentity` and `unknown`); CC.R19 names the four numbers of what Q445 counts apart. The line has no `indexing`: it does not tell an owner that no claim asks, whose sessions are in no reader's view | CC.R3, CC.R12, CC.R19; CC.N1; X26; sections 12 to 14 |
| F2 | only the count with the unchanged identity was described | both orders of the first precondition; `identity=unverified` is no evidence of what the next start resolves | CC.R1, CC.R19; section 13 |
| recorded | X2 and X19 were two changes each, X2 only asked, and X12 passed the command's arguments; four cases were missing; a call site; the reader's three ways and the worker's budget; the searches that find a session left out; section 12's "every time" | X2 and X21, X19 and X22, one change each, and X2 and X21 take the fallback; X12 gives the job's call a matching candidate; a source after the list (CC.N5), a read's lock on the messages' relation (CC.N6), the list's unit and a stopped command (CC.N4); `WindowReuseTest.scala:553` (CC.R14); CC.R9; CC.R4's row of `unmatched` (U7.R20, O6); section 12's first point. The corrections cite the code as read at `1e6410423`, where `chronicle/` and `shared/` are as at `444b7e5de`; section 9 is not this pass's | as named |
| ruling after W 2 | 9.3 put as an option what a job does: the chain and a decision's job's values read at each window, which for a head without an epoch reads its whole snapshot twice a window (about 640 GiB of stored bytes in all, **[M 54]**) | the count reads them once a unit, which one snapshot makes exact; the deciding code stays one; a job sends what it sends today (U7's amendment B12 keeps that cost as the job's); a case and a mutation | CC.R21; CC.R14, row 8; CC.R10; 9.1 to 9.3; CC.N17; X29 |
| measurements | **[W 1]** to **[W 3]** waited for the coordinator's word; 9.2 inferred the walk's order of magnitude; the stored sizes of the snapshots were not read | measured on synthetic rows with a script in the command's place, W 2 in both orders, each with its load; reading `c9` run as **[M 54]**, and how the synthetic snapshots compare with it | the legend; CC.R9; CC.R10; 9.2, 9.3; section 12 |

| After the last check (of `f20dd3154`: revise, 3 blocking; ten of the first review's eleven findings closed; no review follows this text) | What it found | What changed | Where |
|---|---|---|---|
| Z1 (the first review's F1, not closed) | `otherIdentityPublished` counted, and CC.R19 added to what Q445 counts apart, the publications of an `otherIdentity` owner that is disabled or whose indexing is off: no search is shown a source of such an owner, before a change or after it | the number takes the eligibility of the selected owners' part of the sum (CC.R3's `indexing` is `on`); what it excludes is in no number, as in no reader's view; no new number and no new line. `noJobEmbedded` is said as what it is, published under the destination's space, which is no statement that a search shows it | CC.R12 (the published numbers; `unselected`), CC.R19, CC.R4 (`noJob`); CC.N1; X31 |
| Z2 (new) | CC.R12 called every publication of another space `waiting`, where U7's statement counts it `pending` while a job of its head under the deployment's profile is under way; and CC.R19's sum left out the whole `atDestination` bucket, in which a source can wait today | `pending` and `waiting` are U7's test, with its lines. The sum is said as what it covers, the owners that the start retargets and the `otherIdentity` owners; the sources of owners already at the destination are not classified, and where their published number is above 0 the line `not classified` says what the sum does not include; the sequence that the check found for that state, and that the team's database has no such source (**[M 43]**, **[M 44]**; its one registered embedding space is reading 32's, of 2026-12-05, and not reading 48's). `noJobPublished` is said with its limit: the count does not read whether a `noJob` head had a job under way under the destination's profile before. The split of that bucket is not part of the unit. Where U7.R20 and O6 name the four numbers (section 13), they name with them what the sum covers | CC.R12 (the lines; the published numbers; `unselected`), CC.R19; 9.2; section 12; CC.N1 (second run) |
| Z3 (new) | "once a unit" covered the chain and the values that `verified` reads, and not the holding job's values that the statement of a reference returns: for a head without an epoch the whole snapshot again at each compared reference | CC.R21 says what is read once and what at each reference, as a job reads it; row 8, CC.N17 and the byte accounts are of own decisions. Production reading 55: none of the 3,115 published heads without an epoch has a reference under the run that published it, so the read costs nothing before the first change; before a second it returns, and reading the holder once is not part of the unit. X29 was two mutations and is X29 and X30; CC.N17 gains a member that governs no window and a session of references, with the order and the job ids asserted | CC.R21; CC.R14 (row 8); CC.R10; 9.1 to 9.3; section 12; CC.N17; X29, X30 |
| Z4 (recorded) | W 3's "neither slower" against its own summary; the walk's script read as CC.R21's order; a vector whose members could be swapped unseen; pending content that "asks the model"; counts from before row 8, CC.N17 and X29 | W 3's figures as its summary has them: single runs, no regression established and none excluded. The script is named a stand-in that reads every chain job and sends no statement of a reference. The vector's values are distinct where members could be swapped, and the path of a supplied hash is among CC.N14's cases. Pending content can ask the model. Seven changes of U7's code and an eighth of older code; CC.N1 to CC.N17, X1 to X31 | 9.3; CC.R18, CC.N14; CC.R4 (`verified`); CC.R14, CC.C5; section 13 |

## 16. Amendments after the build (the coordinator's, 2026-12-06)

The build (unit U7c, branch `agent/em-u7c` at `1df946952`) found nine places where the landed code and this
document's letter differ (the rulings D1 to D9 of the campaign), its report left three points open, and its one
review by a second model family found eight more (R1 to R8 below are that review's numbers). No requirement's
purpose changes. E1 to E5 say what was built where the letter differed; E6 to E14 change the letter, and the
build's corrections follow them.

**E1. The row's state (CC.R14, row 2; ruling D1).** "The state of the row of U7.R5 as one expression" is replaced.
The retargeting's statement is composed of named parts of `EmbeddingSpaceChange`, each one text that the start's
statement and the count's row both use: `carried` (the condition of a carried failure), `rowState` (the row's
`CASE` over it) and `rowHeads` (the `FROM` of `made` with its `WHERE`); `heads(scope)` takes a scope after its last
condition, empty for the start and one session for the count's row; the destination's relation is a `Destination`
of two forms, the registry's row or the four values. CC.R16 stands as written: the start's two statements are the
pinned texts, character for character (CC.N12).

**E2. The read of a decision (CC.R14, rows 3, 4 and 8; ruling D2).** `verified` and `publishedDecision` take values
in the claim's place, and a `Reader` gives them the chain of a generation and the three values of a decision's job.
A job's reader asks at each call, as a job reads today; the count's reader holds what it read for its unit
(CC.R21). `held` answers the decision with the place of the profile id that verified it: 0 for the job's own
profile, n for the n-th candidate, the first that matches. `read` takes the candidates, and its one caller passes
none (CC.R17). `verified` answers a Boolean, as before.

**E3. The seam of the pins (CC.R17; ruling D3).** "`OwnerReindexActionsTest`'s wrapping driver" is replaced: the
statements that an attempt sends are recorded by a connection factory of the test tree, given to the database in
the place of its own. Its connections keep each execution's text and bound parameters, prepared or not, on the one
pool that every port of the case's worker uses; an id is written as its role, one for one. Beyond CC.N13's letter
the build pins the statements of a decision's read in a third case; there the elements of one array parameter are
compared without their order, because the statement that fills it has no `ORDER BY` and PostgreSQL returned its
rows in another order once.

**E4. One modifier (CC.R14; ruling D4).** `IndexProfiles.executablePolicies` is visible to the package; the count
reads it for `unknown` and for "of another space".

**E5. What was measured (CC.R20; ruling D7).** Read: "The build measured, on generated rows with the server's own
cut and hashes (13,067 sessions in the counts of 9.3; a window is 32 messages of 2,894 bytes), on a scratch
cluster on a local disk, each run once: (a) the count's class on the JVM, with a hook for each unit's time: 13,067
units in 797 s, the longest 8.9 s (a head of 1,419 windows with a chain of 1,041), 55 units above 1 s, none above
10 s; (b) the command as the native executable runs it, on the same rows: 1,543 s, 508 sessions a minute, a peak
resident set of 93 MiB." The longest unit of the native command was not measured. Nothing is promised of another
database, of a cold cache or of a deployment's processor. The measurement's tool is a runnable object of the test
tree that no suite runs; E12 binds it.

**E6. A stop (CC.R13; ruling D9; R4).** "A command that is stopped … writes no last line" gains: a stop takes
effect when the step in hand has ended (a session's unit, or the writing of the lines that one step writes), and
nothing is printed after that step. The last line is written in a step of its own, after the totals and the lines
that follow them: a stop that arrives while those are being written is observed before the last line, and the
last line is then not written. A stop that arrives while the last line itself is being written does not take the
line back. The process ends with the status of its signal.

**E7. The `faulty` and the `notWalked` sessions are named (CC.R12, CC.R13, CC.R19; the build's open point; the
review's point D).** CC.R4 wants a `faulty` session "resolved before a change", and no line said which session it
is; and a session whose unit runs out of its time at every count keeps every count `incomplete`, with no line that
says which one. After the lines `faulty code=` and before the last line the command writes, in the order of the
owners' ids and then of the sessions' ids, first a line for each `faulty` session and then one for each
`notWalked` session:

    embedding change count faulty session=<the session's id> owner=<id> code=<code>
    embedding change count notWalked session=<the session's id> owner=<id> reason=<timeout|lock>

`<code>` is the failure's code and nothing of its detail, which can hold sizes and values; `<reason>` is the one of
CC.R11's two reasons under which the session is counted (`notWalkedTimeout`, `notWalkedLock`). CC.R13's sentence
on what the lines hold gains "and the ids of `faulty` and of `notWalked` sessions". No other class has its
sessions named: an `unmatched` session waits for its owner's rebuild, which is of all the owner's sessions.

**E8. An owner's id in a line (CC.R12; R3).** An owner's id may hold any character but U+0000
(`Core.scala:55-62`). In every line an owner's id is written as it is where each of its characters is a printable
ASCII character other than the space, `"` and `\`; otherwise as a JSON string, in double quotes, with every
character outside printable ASCII as `\u` and four hexadecimal digits. So a line is one line whatever an id holds,
an id is read back exactly, and no id can write what reads as another line of the command.

**E9. What the count does not class by: the indexing budget beyond its walk (CC.R5, CC.R11, CC.R13, CC.R19; the
build's open point; R2).** A job reads once, before it takes or asks a decision, every window that it will index
(`Models.scala:592-606`): all the windows of its head, unless it continues a publication under its own profile
(`Database.scala:764-775`), which a job that embeds a session of another space again does not. It fails
`index-budget-exceeded` there where a message is over the budget. The walk
reads the expected windows alone, and stops where the job's phase W would. So a session whose head holds a message
over the budget outside what its walk reads is classed by its windows (`nothingExpected`, `verified` or
`unmatched`), and its job fails `index-budget-exceeded` before any of them: a head never published under its
owner's identity; content beyond a publication; published content behind the window where the walk stops; and
any of these after the budget was lowered. CC.R13's list of what a complete count does not say gains this, in
these words, and so do the texts (CC.R19). The pass is not added to the walk, for its cost: it reads every message
of every head. CC.N10's budget case stands: its message is one that the walk reads.

*Corrected after the last check of the build (2026-12-06):* this amendment first gave as a second reason that
"a job that fails so fails with or without a change". That is false. Without a change, a job that continues its
session's publication reads the windows from that publication's cut on (`Database.scala:764-775`,
`Models.scala:592-602`), so a message over the budget in content that is already published (published when the
budget was higher) is never read again; the job of a change continues no publication and reads every window of
its head, and fails `index-budget-exceeded` on that message. For such a session the change is what makes its job
fail, and the count does not say how many there are. The texts say so (CC.R19).

**E10. Beside a start (CC.R10; the review's recorded point).** "The command is not run beside a start" gains what
happens if it is: a unit of the count, the list's among them, reads its tables in another order than a start locks
them (a start locks `ch_generations`, `008_problem_passages.sql:1`, and then `ch_users`,
`009_transient_security_epoch.sql:22`, exclusively, in one transaction; the list's unit reads `ch_users` in its
statement of the selected owners and `ch_generations` in its next, `EmbeddingChangeCount.scala:66`, `:89`,
`:364-365`), so that the two can wait for each other and PostgreSQL ends one of them (`deadlock detected`). A
count so ended ends by CC.R11's second case, with no last line, and is run again; a start so ended has changed
nothing and is started again. The texts say so (CC.R19).

**E11. The line of a failed command (CC.R11, CC.R13; R6).** "The one line of a failed command is on standard
error" reads: the failure's line is the last line that the command writes to standard error. The native
executable writes three lines of its logging library before it where the list's unit fails (the build's runs:
a lock timeout and a statement timeout of the list). The texts quote standard error as a run printed it.

**E12. The measurement's tool opens only a database of its run's own (CC.R20; the campaign's rule for the unit;
R1).** In every mode, before its first statement, it requires the fixtures' ownership marker for the database it
is given, as the suites' fixtures do, and refuses any other. A mode that starts the server on that database (and
so can retarget its owners) does so only after that check.

**E13. `noJob` (CC.R4's table; R7).** "nothing to do: no job is made" reads: no job is made or rewritten for it
under the destination's profile. What a start does to the jobs under other profiles of a session that it moves
(a live source of a selected owner: `EmbeddingSpaceChange.scala:148-159`) it does to this session's too: an
unfinished one is ended, and a failed one at its head is given a new run (U7.R3). Of a session that is purged, or
whose owner is no longer selected, by the time the start reads it, the start changes no job. The texts say it so.
*(Made exact after the last check of the build, 2026-12-06: the first form said "all the same" of every `noJob`
session.)*

**E14. The script's diagnostics (CC.R18; R5).** A refusal of the script names the option that it refuses and
never an option's value: an address given to it is in no line that it writes. An argument that is no option of
the script is named by its place among the arguments and by none of its own characters: what begins such an
argument can be the beginning of an address (made exact after the last check of the build, 2026-12-06, which
showed the first label of an address in the refusal of `--<address>`).

**E15. CC.N10's `internal` states (CC.R11, CC.N10; R8).** CC.R11 and CC.N10 name three: a taken decision whose
value does not hash to its output hash, one that does not decode, and one that cannot be applied. A stored row
reaches the first two, and each has a case. The third has none, and CC.N10 reads without it: a decision that
decodes has passed, with the same three values, the check that the apply runs first (`ProblemPassages.decode`,
`ProblemPassages.scala:390-392`; `accept`, `:195-196`), and of what the apply refuses beyond that check a stored
row reaches one thing, the exhaustion of a head's passage ordinals (`:217`: 2,147,483,647 parts in the windows
before it, in a walk that starts at the head's first window), which no fixture plants. The build's author read
every check of `accept` and of what it calls for this (the unit's build log has the list). The mapping stays, as
the worker has it (`Models.scala:647`; the count's is in `EmbeddingChangeCount.applied`): a session whose apply
fails is `faulty` under `internal`. It is held by reading, not by a case.

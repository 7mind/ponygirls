# Chronicle: what a change of the embedding space does. Specification of unit U7 (2026-12-05)

Status: specification of one unit of the campaign "embedding models" (design
`docs/drafts/20261205-0030-embedding-models.md`, sections 2.3, 4.3, 4.4 and 4.5), written as unit C0. No production
code and no test code was written for it; no test suite and no service was run and no database of a service was
touched. **Closed on 2026-12-05.** Its requirements are U7.R1 to U7.R31. It went through four review rounds by
two independent reviewers (four checks by one, three by the other) and was corrected by the coordinator's lists K1
to K10 and K11 to K16, by a last pass, K17 to K21, and by a closing pass, K22 to K25, which narrowed two sentences
from the last reviewer's words and took two requirements out of the unit: section 14 says what was wrong and what
changed. **Not part of the unit:** the count before a change and the command-line client's fallback, which the
last pass had added as U7.R32 and U7.R33. Their texts are kept in section 15 as the starting points of two units
of their own. The build of U7 is briefed from sections 0 to 13.

Base: the line `task/embedding-models` at `3476da6a8` (local `main` of 2026-12-05 07:50 UTC with migration 036 and
the word lists). On 2026-12-05 09:45 UTC the line was at `5b186d074` and `main` at `34c9b2e8c`; nothing under
`chronicle/` differs between either and the base (`git diff --stat`). Three units are built and in review and are
not in that tree. The specification holds after they have landed, and cites them as they stood at that time.
(At 10:09 UTC the line was at `5886ff734` with U6 merged as cited, and `agent/em-e1` at `07709a97d` had merged the
line; the citations are of the commits of the table.)

At 11:04 UTC, when the corrections were written, `main` was at `ef46c4003` and the line at `6beab0a4a`: both hold
U6 and E1, merged into one start. This document keeps citing the two units by their branches, as the table does.
`IndexCheckpoints.scala` and `EmbeddingIdentity.scala` are the same files on the branches and on `main`;
`PostgresLifecycle.scala` is not, since each unit changed the start, so a line of the merged start is cited as
`main:PostgresLifecycle.scala:n`. `agent/em-e2` was at `e4625a60f` and holds E2.R18 in code (`a243a50d6`); the
`E2:` citations stay at `b18d610a3`, and E2.R18 is cited with its commit.

At 12:25 UTC, in the second correction, `main` was at `977007474` (nothing under `chronicle/` differs from
`ef46c4003`, which stays the commit of the `main:` citations), the line at `26f1d49b9`, and `agent/em-e2` at
`5a8fb733a`, with E2.R18 in its copy of the retention specification and in code, at the lines cited.

At 13:04 UTC, for the last pass, the line's head `207797fd9` was merged into this document's branch (`f1ef0027d`),
as that pass's task asks: it holds `main` with U6 and E1, the Nix modules' unit and a second set of readings of
the team's database. `main` was at `6f1410a15`. Under `chronicle/` the line's head differs from `ef46c4003` in two
lines of `docs/operations.md` and one of `scripts/upload-bounds.py` and in nothing else, so `ef46c4003` stays the
commit of the `main:` citations. `agent/em-e2` was at `b2c20f091` and is not in the line. **A citation of this
document is of the commit that the table or the labels name, not of this branch's tree after the merge**: one
without a prefix is read with `git show 3476da6a8:<path>`. `cli/`, `web/` and `models/` are the same at the base
and at the line's head.

At 14:00 UTC, for the closing pass, the line's head `03ede7bcb` was merged again (`8c966c53f`): it adds two more
sets of readings of the team's database and changes nothing under `chronicle/`.

| Cited as | Branch | Head | Unit |
|---|---|---|---|
| `U6:` | `agent/em-chronicle-identity` | `136ad8894` | the embedding identity comes from a manifest; migration 037 |
| `E1:` | `agent/em-e1` | `daf13061b` | a run embeds what it publishes; embedding parts go when a run has ended; migration 038 |
| `E2:` | `agent/em-e2` | `b18d610a3` | a piece that search no longer serves keeps its text and loses its vector; migration 039 |
| `main:` | `main` | `ef46c4003` | U6 and E1 merged; cited for the merged start and, since the last pass, for the files that U7.R11 and the texts of section 15 read as they are after both |

The building unit follows this document. Each requirement `U7.R<n>` names the suite and the case that fails without
it (section 10); two are held by review and say why (U7.R6, U7.R29). Section 1 lists the decisions and who made
each. Section 11 lists what was put to the owner, and for each point who decided it and in which words. Section 13
says where the design and the earlier feasibility reading are wrong, and where this document's earlier versions
were. Section 14 lists the changes after each review. Section 15 is no part of the unit.

Labels:
- **[C]** read in the code, with file and line. `X.scala:n` is `chronicle/server/src/main/scala/chronicle/X.scala`
  at the base; `U6:X.scala:n`, `E1:X.scala:n` and `E2:X.scala:n` are the same path on that unit's branch; a test file
  is under `chronicle/server/src/test/scala/chronicle/`; `migrations/`, `docs/`, `cli/`, `web/`, `models/` and
  `CONTRACT.md` are under `chronicle/`.
- **[M n]** measured on the team's Chronicle database, read-only: the file `out/n-*.tsv` with its statement under
  `docs/drafts/20261205-0030-embedding-models/production-readings/`. The files 01 to 07 are of 2026-12-05 00:33
  to 00:35 UTC; the files 19 to 24 are a second set, of 12:43 to 12:45 UTC the same day; the files 32 and 33
  are of 13:42 to 13:43 UTC (on the line at `03ede7bcb`).
- **[V]** read in the specification of E1 and E2, `docs/drafts/20261205-0100-chronicle-vector-retention-spec.md`.
- **[W]** read in the word-search specification, `docs/drafts/20261204-2000-chronicle-word-search-spec.md`.
- **[X** file**]** shown by the experiment of that name under
  `docs/drafts/20261205-0900-chronicle-embedding-space-change-spec/experiments/`: synthetic rows on a scratch
  PostgreSQL 18.7 with pgvector; `README.md` there says what the experiments do and do not show. A time from an
  experiment compares statements on one loaded host; it says nothing about the team's database.
- **[K]** stated by the coordinator of the campaign on 2026-12-05 about a unit in review, and not in a tree that this
  document read.
- **[I]** inferred; the facts it rests on are named. Every size and duration that is not marked [M] or [X] is
  computed, not measured.

## 0. Summary

- Today a start under another embedding space leaves every owner on the earlier profile. Their jobs are never
  claimed, their ingest is refused, and every reader who sees one of their sessions is refused semantic and hybrid
  search until each owner confirms "Rebuild archive index", which annotates the whole archive again (2.3).
- After U7 a start moves every owner whose profile differs from the deployment's only in the embedding space, ends
  their unfinished jobs and makes one job under the new profile for each session that had one (section 3).
- That job is the normal indexing job. For every window whose content the session's published generation covers, it
  takes the decision that the published generation was built from, and no other: what is published keeps its
  passages, summaries and tags. It calls the annotation model for none of them. For content beyond the
  publication it takes what the job that it replaces had accepted and not yet published: the start records which
  run each new job continues. It embeds every piece itself and publishes a whole new generation (sections 4 and 5).
- A stored decision is taken for a window only when a hash that binds it to the window's exact input, recomputed
  from stored rows for the run that holds the decision, equals the stored one. A reference is followed to the
  decision it names, and that decision is verified the same way; no decision is taken on a recorded output alone.
  The rule is the same for decisions with and without a content key. A window of published content whose decision
  does not match fails the job with the code `annotation-decision-unmatched`; nothing retries such a job into the
  annotation model (4.3, 4.6).
- **The rule cannot match decisions that a run accepted under a profile id of model identity v1**, which the team's
  database held until November 2026. Their input hash holds a profile id that no stored row names any more. The
  sessions that rest on them are at most about 2,650 (21 % of the published sessions), inferred from the document of
  that retirement; how many they are is not known and cannot be counted in SQL (4.9). Before a change is performed,
  the count of the sessions that a change will not embed again automatically is taken first, with the command of the
  unit of 15.1; performing a change waits for that unit, installing U7 does not (U7.R28; section 11, O1).
- While a session that a reader can see is published under another space and has its job under way, that reader's
  semantic and hybrid searches are refused, with the count of sessions embedded and still to embed. A session whose
  job has failed, or that has none, refuses nobody. It is in no semantic leg and in no answer of the search's
  hybrid mode; the lexical modes find it, and so does the archive search's hybrid mode by its words. It is counted
  apart. This is an exception to the owner's answer Q421, and the owner has decided it so (Q445; section 6;
  section 11, O6).
- No row of another embedding space is returned, ranked or counted by a semantic leg. Where two spaces have the
  same dimensions they share one vector index today, and its scan visits entries of both. One index for each
  space is evaluated and not built: the coordinator decided that one for each dimension stays (6.4, 6.7; section
  11, O7).
- The index of a new dimension is no longer created inside a start over a large table. A start refuses and names
  the operator's concurrent build (3.5).
- Returning to the earlier manifest costs nothing for sessions the change had not replaced, and a change again for
  those it had (section 7).
- The start that adopts and retargets is the first step of restarting every process of the deployment. A process
  with a declared identity is stopped before its endpoint answers with another model (3.2, 7.3).
- A job of its publication's own profile takes nothing from its publication by position. Where no second
  embedding space of an annotation identity is registered, every job takes annotation decisions exactly as the
  release before U7 does, and U7 writes no checkpoint and no reference that the release before it would not
  write: an installation of U7 can be rolled back like any release (U7.R11, U7.R31).
- **The first start of U7 on a database is made with every process of an earlier release stopped, and no process of
  an earlier release is started on that database afterwards.** **The first start of U7 is the change if the profile
  it resolves selects an owner under U7.R1.** That is so where an earlier release adopted a manifest and left the
  owners on their earlier profile, and equally where the embedding service reports another manifest for the first
  time at that start. A difference between the ledger's current manifest and an owner's target is neither necessary
  for it nor sufficient (a target of another policy or descriptor is not selected). Every precondition of performing
  a change applies to that start. Where the model was changed under an earlier release, the count and the backup
  precede the **retargeting**, that is, the first start of U7; they cannot precede the change of the model, which
  has happened. A start of U7 that retargets is a one-way step, taken after a backup; no undo is specified (3.2,
  U7.R28; section 11, O12).
- U7 has one migration, of two small tables (U7.R31), and changes nothing in `chronicle/models`.
- Not part of U7, and kept in section 15 as the starting points of two units of their own: the command that
  counts before a change, and the command-line client's fallback to the lexical mode during a hold and during a
  change, which the owner has decided (Q444).

## 1. Decisions

**Decided by the owner** (inbox, 2026-12-05; campaign brief, section 1):

- The request: "When the saved manifest differs from the reported one, stored embeddings are not used and content
  is embedded again."
- **Q420**: "Build as proposed: hold until restart".
- **Q421**: "Refused until the reader's visible sessions are embedded again; the refusal and the dashboard show the
  progress".
- **Q427** (D8): "Keep the text, drop the vectors of pieces that search no longer serves".
- **Q426** (D9): embedding checkpoints are removed at publication.
- **Q445**, answered after the second review (section 11, O6 with O8): "Refuse nobody: a session that cannot be
  embedded again without its owner is left out of semantic answers, still found by words, and counted apart;
  readers get semantic search back when the automatic part is done".
- **Q439** (O5): "Yes, introduced with the first model change: vectors written from then on are 2-byte; no
  separate conversion of the existing archive". Not built in U7: a unit of its own (U7.R29, U7.R28).
- **Q444** (O11): "Fall back in both cases: during a hold and during a model change, a search without --mode
  shows word-search results with a notice that says why (and, for a change, how far it is); built with the
  model-change unit". The decision stands; it is built by a unit of its own, whose starting point is 15.2, and is
  no requirement of U7.

**Decided in the design** (section 4.4, approved with Q420 and Q421). This document states them as requirements and
does not reopen them:

| | Decision | Where |
|---|---|---|
| 1 | A change of the embedding space never calls the annotation model. | U7.R5, U7.R11, U7.R13, U7.R30 |
| 2 | Owners are retargeted at the start that adopts, without a confirmation. | U7.R1, U7.R2 |
| 3 | The mechanism is the normal indexing job under the new profile, taking the decisions of the published generation. | U7.R9 to U7.R11 |
| | (after the first review) Decision 1 covers what was accepted and not yet published as well: the decisions of the job that the start replaces. | U7.R11, U7.R30 |
| | (after the second review) Published content keeps its published decisions: the design's "Passages, summaries and tags of what is published stay; vectors are replaced." | U7.R11, U7.R13 |
| 4 | Reuse or fail. | U7.R13 |
| 5 | Lexical search is complete throughout; semantic and hybrid search are refused for a reader until everything that reader can see is embedded again; never a partial semantic answer. | U7.R19 to U7.R22 |
| 6 | A replaced generation keeps its text and loses its vectors with its search rows. | U7.R17 |
| 7 | Decisions without a content key are matched by what the new job can derive. | U7.R10; its limit in 4.9 |

**Decided by the coordinator in the brief of this unit**: no reader may stay refused for ever because of a session
that will never be embedded again (U7.R20). After the first review the coordinator put this to the owner as an
exception to Q421 (O6), and the owner decided it as it was built (Q445, above).

**Decided by the coordinator after the first review** (the classification of 2026-12-05, one ruling a finding):
a reference is verified through to the input of the decision it names (U7.R10); a job takes the decisions of the
run it replaces (U7.R11, U7.R30); a session published at its head is queued whatever the state of the job it
replaces (U7.R5); the start that adopts is the first step of restarting every process, and a declared identity has
a precondition instead of a fence (3.2, 7.3); the lexical legs are stated as the code has them (6.3); the start's
record cannot be lost (U7.R8). Section 14 lists them with what changed.

**Decided by the coordinator after the second review** (the classification's section "Round 2"): wherever the
published decision verifies for a window's input it is taken, at every window, and no decision of a run that the
job continues is ever taken for a window of published content (U7.R11, U7.R13); no job in the place of a
`Complete` one whose head is not published under the deployment's annotation identity (U7.R5); no process of an
earlier release after the one-way step, and no undo unless it is exact (3.2, U7.R31: this document specifies
none, O12); today's acceptance by content key is stated as what it is and not changed (4.5); the dashboard's
progress is a precondition of performing a change (U7.R28).

**Decided by the coordinator after the last check** (the classification's sections "Round 3" and "After the
corrections"; the task of the last pass, K17 to K21):

- The lookup of the published decision by position is of a job of another embedding space than its publication's,
  and of no other job: a job of its publication's own profile takes decisions as the release before U7 does
  (U7.R11; the choice C5 of the earlier versions leaves U7).
- No rolling upgrade across U7; and the first start of U7 is the change if the profile it resolves selects an
  owner under U7.R1 (3.2, U7.R28).
- O12: a start of U7 that retargets is a one-way step after a backup; no undo in U7. Told to the owner.
- O1: the sessions are counted before any change. The command is a unit of its own, whose starting point is
  15.1; U7.R28 keeps the count as a precondition of performing a change. Recovering the profile ids of model
  identity v1 is not in U7.
- O2, O3, O7 and O10 as built, O4 with O6; section 11 has the reason of each.

**Chosen in this specification.** Each can be changed without changing the others unless it says so.

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | An owner is retargeted when its target is a profile of the deployment's policy and descriptor on another embedding space (U7.R1). | Every owner whose target is of another space. | A profile of another descriptor is another annotation model, request policy or passage algorithm (`IndexProfiles.scala:20-27`). Taking its decisions under the new profile would publish them under a label that claims another annotation identity. Such an owner stays as it is today. |
| C2 | The retargeting is decided on stored rows, at every start (U7.R2). | Only at a start whose decision is `Adopted`. | A release with U6 and without U7 can adopt and leave the owners behind (`U6:EmbeddingIdentity.scala:72-75`). The first start with U7 then keeps its manifest and must still move them. |
| C3 | A session's job under the new profile takes the state of its job under the earlier one: unfinished stays unfinished, Complete is queued, Failed stays Failed with its code; but a job whose head revision is itself published is queued whatever that state (U7.R5). | Queue a job for every session. | A job that had failed would run again without anyone asking, and where its head holds content that no run decided it would call the annotation model. Decision 1. A job of a published head cannot reach the annotation model (U7.R13), so nothing is given up by queueing it. What is left, a failed job of a head ahead of its publication, is the owner's (O8). |
| C4 | One matching rule for decisions with and without a content key, held by a run itself or named by its reference: the input hash recomputed for the run that holds the decision (U7.R10). The window's position selects the row that is compared. | (a) The content key for decisions that have one, the input hash for the others. (b) A content key without the embedding space, written from now on. | (a) is two rules; a content key finds any decision of the content, and the published one must be chosen by position anyway. (b) serves no decision that exists today without a second lookup beside it. |
| C6 | A session whose job has failed, or that has none, refuses no reader (U7.R20). | Refuse while any visible session is not embedded. | The coordinator's decision above. What it gives up is stated in 6.3. It bends Q421; the owner has decided it so (Q445, O6). |
| C7 | The refusal's two numbers travel in the failure's message; `chronicle/models` does not change (U7.R22). | Fields of their own in `Failure`. | Every wire shows the message today (6.5). A field is a change of the model that the dashboard's views unit makes with its own. Q421 names the dashboard as well ("the refusal and the dashboard show the progress"): that the dashboard shows it is a precondition of performing a change (U7.R28). |
| C8 | The start refuses to create the index of the configured dimensions over a search table above a bound (U7.R7). | Create it in the start as today. | 3.5: the statement reads every stored vector under a lock on the table, inside the start's transaction and its statement timeout. With one index for each space (O7) the statement reads the heap only; the rule stays, over a smaller size. |
| C9 | The job's loop stays as it is: a window's decision, then its embedding (U7.R13). | A pass that takes every decision before anything is embedded. | A fifth pass over every session, to save embedding calls only for jobs that fail after their first window (4.6). |
| C10 | The run that a new job stands in the place of is named in a stored row of its own, keyed by the new job and its run (U7.R30). | (a) Leave the ended job its run. (b) A column of the job. (c) No pointer: find the ended run's decisions by content key. | (a) E1 removes a run's embedding parts once the job has another run; a clause "or the job's profile is not its owner's target" could become false again at a return (7.2). (b) A job is written again with another run at a return; the link of its earlier run would be overwritten, and a chain through one job twice would be a cycle. (c) finds no decision without a content key, and where two runs hold a decision for one input it can take the other run's (4.5). |
| C11 | Today's lookup by content key asks the session's jobs of every registered profile of the claim's annotation identity (U7.R11, step 4). | Only the claim's profile, as today. | After a retargeting the session's accepted and unpublished decisions are under the earlier profile, and mostly not in the run that the start replaced: a head's job that was just queued holds none, and the job of a head that arrives during the change has no pointer. Without this they would be asked of the annotation model again (4.5). |
| C12 | The retargeting records itself in a row, and every start logs the latest record (U7.R8). | A line logged once, after the start that retargeted. | That start can fail after the retargeting has committed; the next start retargets nothing and would log nothing. |
| C13 | A start of U7 that retargets is a one-way step for the release; no undo is specified (3.2, U7.R31). | An undo script that makes a release before U7 safe again. | It could not be specified exactly. It needs each owner's earlier target, which no row holds; it has to end every job whose run holds a reference that the earlier release cannot read, and every job that the retargeting queued; and it still cannot keep that release from annotating a replaced session again at its next revision once the embedding service is returned as well. The coordinator decided it so (O12). |

The earlier versions had a choice C5, the lookup of the published decision by position also for a job that is not
of another space. It left U7 in the last pass (U7.R11; section 14, K17), and its number is not used again. The
choices C14 to C16 were of the two requirements that left U7 in the closing pass; they are with those texts in
section 15.

## 2. What it rests on

### 2.1 Measured

- The database is 400.0 GiB **[M 01]**. Every published generation is of one profile and one embedding space:
  12,350 published generations, 2,325 of them a later version of a lineage **[M 05]**. Two owners, both targeting
  that profile **[M 06]**. `indexing.claimOrder` is `waiting` (the readings' `README.md`).
- `ch_search_chunks`: 5,937,951 rows (estimate), heap 4,199,129,088 bytes, out of line 33,074,462,720 bytes, indexes
  14,133,231,616 bytes, of which `ch_search_hnsw_d768` is 10,487,758,848 bytes **[M 02, M 03]**. `ch_chunks`:
  17,454,840 rows (estimate), 130.0 GiB **[M 02]**.
- 185,572 annotation decisions, 80,790 of them without a content key **[M 04]**.
- Of 12,352 published sessions, every one has a run; 12,349 have a decision of their own in a run of their published
  lineage; 3,627 rest on at least one decision without a content key, 3,358 on such decisions only; the runs of the
  published lineages hold 122,845 decisions **[M 07]**.
- The second set, twelve hours later **[M 22, M 23, M 24]**: 62,440 jobs, of them `Complete` 13,375 at their
  source's head and 27,461 below it, `Failed` 1,286 at the head and 20,317 below it, and one `Running`. 12,699
  published sessions: 12,691 are published at their head and the job of their owner's target is `Complete`; **8 are
  published below a head whose job of the owner's target is `Failed`**, all with the error
  `annotation-attempts-exhausted` and the stage `Annotation`. No published session has such a job `Queued`, or
  none. Of the 1,286 jobs `Failed` at a head, 1,242 are in sessions published at their head, so they are jobs of
  other profiles than their owner's target (645 `obsolete-owner-target`, 443 `explicit-rebuild-superseded`, 127
  `model-output`, 19 `invalid`, 5 `model-http`, 2 `lease-exhausted`, 1 `model-timeout`); 8 are the ones above; 36
  are in sessions that were never published (33 `annotation-attempts-exhausted`, and one each of
  `explicit-rebuild-superseded`, `model-timeout` and `model-output`).
- The embedding parts, by the class that decides their removal **[M 20]**: 650,569 parts, 105.39 GiB; 643,221 of
  them removable by E1 (104.07 GiB); 7,334 kept for jobs `Failed` at their source's head (1.32 GiB); 14 pinned.
- The profile registry, an hour later **[M 32]**: 4 profiles on one embedding space; 4 annotation identities, none
  with more than one space; one profile is the target of every owner and the profile of every published session.
  Of the jobs `Failed` at their source's head, 41 are under the owners' target **[M 33]**.
- Not measured: the number of generations without a lineage; the number of windows of the published revisions; the
  sizes of the tables that hold the messages; the settings of `indexing` other than the claim order; and the time
  of any statement of this unit. What only a walk by the matching rule can count is not read either: the sessions
  of 4.9 (15.1).

### 2.2 Terms, each as stored rows

**[C]** unless marked.

- An *embedding space* is a row of `ch_embedding_spaces(id, descriptor)`; its id is a hash of the model, its
  revision, the dimensions, whether they are sent, the two prefixes and the distance (`IndexProfiles.scala:8-12`).
- A *profile* is a row of `ch_index_profiles(profile, embedding_space, policy, descriptor)`
  (`IndexProfiles.scala:65-70`). The descriptor is `["index-profile-descriptor-v2", [annotation model, its revision,
  the request policy's identity, the response bound], ProblemPassages.identity]` (`IndexProfiles.scala:20-26`).
  `ProblemPassages.identity` hashes the annotation prompt, the answer's schema and every constant that cuts a source
  into windows and builds the carried passage (`ProblemPassages.scala:465-471`). The profile id is a hash of the
  embedding space's id and the descriptor (`IndexProfiles.scala:30-31`).
- So two profiles of equal `policy` and equal `descriptor` differ in the embedding space and in nothing else. This
  document calls the pair (policy, descriptor) a profile's *annotation identity*.
- The *deployment's profile* is the one profile of the process's catalog (`IndexProfiles.scala:24-28`), built from
  the configuration under the decided manifest (`U6:Core.scala:142`; `U6:PostgresLifecycle.scala:136`). The
  *deployment's space* is its embedding space.
- An owner's *target* is its row of `ch_owner_targets(owner, profile, epoch)`
  (`migrations/007_owner_profiles.sql:11`). Every claim and every write of a claim reads that row `FOR SHARE` and is
  current only while the row's profile and epoch are the claim's (`IndexProfiles.scala:39-47`;
  `Database.scala:523-526`).
- A *job* is a row of `ch_jobs`, one for a source, a revision and a profile. A claim takes only the job of an owner's
  target profile at the head revision of a live source (`Database.scala:478-482`; `ClaimOrder.scala:52-57`).
- A source's *published generation* is `ch_sources.published`. A generation has the profile, the revision and the run
  that published it (`ch_generations.profile`, `.revision`, `.run_id`; `PassageStorage.scala:80`).
- A *lineage* is a root generation (version 0) and its incremental versions (`migrations/028_generation_lineage.sql`).
  A version continues its parent from the parent's *cut*: the state before the parent's last window, whose index is
  `ch_generation_lineage.last_window` (`Models.scala:455`; `PassageStorage.scala:106-110`). So a version holds the
  decisions of its parent's last window and of every window after it, and the parent's last window is decided again.
- A *decision* is a row of `ch_index_checkpoints` of stage `Annotation` (part 0) at the coordinates (job, run,
  window). A run holds at a coordinate either such a row of its own or a *reference*, a row of
  `ch_index_checkpoint_refs` that names another run's row and the output it held
  (`migrations/027_window_reuse.sql:4-8`; `IndexCheckpoints.scala:116-117`).
- A decision's *input* is the JSON array of the window's source and the passage carried into it
  (`Models.scala:571`). Its *input hash* is `IndexCheckpoints.key`'s hash of the constant `accepted-index-work-v2`,
  the run, the claim's profile, the revision's binding id, the snapshot's digest, `ProblemPassages.identity` and the
  input (`IndexCheckpoints.scala:84-86`). Its *content key* is the hash of `window-reuse-v1`, the claim's profile and
  the input (`IndexCheckpoints.scala:88-89`); rows written before migration 027 have none.
- A revision's binding id is `ch_revisions.binding_id`; its digest is `envelope->>'digest'` for a revision of an
  epoch and `snapshot->>'digest'` for one without (`RevisionContent.scala:33-44`; `Core.scala:363`).

Terms of this document (two more are defined where they are used: a decision *verified* for an input, U7.R10, and
the runs that a run *continues*, U7.R30):

- A job's *earlier publication*: the published generation of the job's source, when its profile is a registered
  profile of the job's annotation identity on another embedding space than the job's. A job that has one is a job
  *of another space*.
- A job's revision *continues* the published revision when they are the same revision, or revisions of one epoch of
  which the published one holds no more messages. That is the condition under which a generation may be an
  incremental parent (`Database.scala:730`): within an epoch the messages of a revision are the first
  `message_count` rows of the epoch (`RevisionContent.scala:22-24`).
- For a reader, a source that the index shows it (`Database.scala:272-275`) and that is published is *embedded* when
  its published generation is of a profile of the deployment's space; *pending* when it is of another space and the
  job of its head under the deployment's profile is `Queued` or `Running`; *waiting* otherwise (U7.R19).

### 2.3 What today's code does after a start under another space

The brief of U6, point 5, clause by clause **[C]**:

| Clause | In the code |
|---|---|
| "targets stay" | A start gives a target only to users that have none (`PostgresLifecycle.scala:176`, `ON CONFLICT DO NOTHING`). Two statements change a target: the owner's profile switch and the owner's rebuild (`OwnerProfileSwitch.scala:59`; `ReindexCohort.scala:64`). |
| their jobs wait | A worker asks only for the catalog's profiles (`Models.scala:739`, `:756`), and a claim asks only owners whose target is one of them (`Database.scala:459`). |
| "ingest … refused" | `Database.scala:27-31`: an owner whose indexing is on and whose target the catalog does not hold is refused `unavailable`, "retained target profile is not executable by this deployment" (`IndexProfiles.scala:16`); called by the ingest (`Database.scala:290`) and the uploads (`PostgresUploads.scala:51`, `:180`). |
| "Activity reads and retries are refused" | `Activity.scala:232-236`; `Database.scala:1032-1034`; `Auth.scala:392`, `:513`, `:519`. |
| "semantic search is refused for readers who see such sources" | `IndexProfiles.scala:92-95`: refused while a source that the index shows the reader has an owner whose target, or a published generation whose profile, is not a registered profile of the configured space. Called by the search (`Search.scala:412-413`) and by the archive search with a text operand (`ArchiveIndex.scala:501-502`). |
| "'Switch without backfill' refuses another embedding space" | `OwnerProfileSwitch.scala:40-42`. |
| "'Rebuild archive index' is the way forward" | `ReindexCohort.scala:47-75`: the target moves to the catalog's profile and every head gets a job. A member of the cohort takes no earlier work (`IndexCheckpoints.scala:153-154`, `:159`), so the annotation model is called for every window. |

U6 changes none of this. After an adoption it counts the owners left on another space and logs "owners whose target
profile is of another embedding space keep their earlier profile until they rebuild their archive index"
(`U6:PostgresLifecycle.scala:198-204`; `U6:EmbeddingIdentity.scala:72-75`, `:93-94`).

### 2.4 What the units before it give and leave

- **U6.** A start reads the saved adoption, asks the service and decides (kept, adopted, unverified). Its first
  transaction sets itself to READ COMMITTED and takes the start lock (`U6:PostgresLifecycle.scala:141-142`), so
  each of its statements reads what was committed before that statement began. It creates the index of the
  configured dimensions, records an adoption, registers the profile and gives users without a target the
  deployment's (`:165-170`, `:198`). The ledger must still hold the adoption the decision was made on; otherwise
  the start fails `conflict` and leaves nothing (`U6:EmbeddingIdentity.scala:76-89`). A running process whose
  service reports another manifest holds: its lanes begin no claim (`U6:Models.scala:816`), and a query embedding
  fails `unavailable` with the text `Application.embeddingHeld` (`U6:Application.scala:130`, `:140`).
- **E1.** A decision's key keeps its content key; an embedding part's key has none, and the lookup refuses an
  embedding key that carries one (`E1:IndexCheckpoints.scala:101-106`, `:174`). So a run embeds every piece it
  publishes. A part is removed once its run has ended: the job has another run, or is `Complete`, or is `Failed`
  below its source's head (`E1:IndexCheckpoints.scala:196-197`). Decisions and references to decisions are never
  removed. It leaves to U7 the job that a change of target ends `Failed` at its source's head, whose parts are kept
  **[V 5.3]**.
- **E2.** `ch_chunks.embedding` may be NULL (migration 039). The unit that deletes a piece's search row also clears
  the piece's vector, 1,250 chunks a transaction (`E2:PassageStorage.scala:39`, `:410-419`, `:435-452`). The text
  stays. E2.R18 was added after E2's review and is built on its branch (`agent/em-e2` at `e4625a60f`, commit
  `a243a50d6`: `PassageStorage.scala:39-62`, `:284-307`) **[C]**: on the statement's snapshot a unit changes
  nothing of a chunk while its generation is staged, or while a source's published generation holds it, as its own
  chunk or through a piece segment of its lineage. Such a chunk keeps its vector and its search row, the retirement
  stays queued, and the pass logs "search row retirement left queued: it names chunks that a staged or a published
  generation holds". 5.2 says why no retirement that this unit's switches queue depends on that guard.
- **Word lists** (migration 036, on `main`). A trigger on `ch_search_chunks` writes each new search row's word list
  into `ch_search_words`, and the list goes with its search row through a foreign key
  (`migrations/036_search_words.sql:49`, `:66-67`; `PostgresLifecycle.scala:69-78`). The lexical mode reads lists of
  every profile; the hybrid mode's text leg reads only lists of a profile of the configured space
  (`Search.scala:360`).

## 3. The start

### 3.1 Who is retargeted

**U7.R1.** A start retargets every owner whose target is a registered profile of the deployment's profile's `policy`
and `descriptor` and of another `embedding_space`. As a predicate over stored rows, with `n` the row of the
deployment's profile:

```sql
t.profile<>n.profile AND p.profile=t.profile AND p.policy=n.policy AND p.descriptor=n.descriptor
  AND p.embedding_space<>n.embedding_space          -- t: ch_owner_targets; p, n: ch_index_profiles
```

An owner whose target is a profile of another annotation identity, or a profile that is not registered, keeps its
target and stays as 2.3 describes.

*Why the descriptor decides.* 2.2: with equal policy and descriptor the two profiles ask the same annotation model
the same request for the same window, so a decision made under one is the decision the other would ask for (4.2).
With another descriptor it is not.

On the team's database both owners are retargeted **[M 06]**.

### 3.2 When, and what a failure leaves

**U7.R2.** The retargeting (U7.R3 to U7.R5, U7.R30) runs at every start, whatever the start's decision, in the
start's first transaction (`U6:PostgresLifecycle.scala:137-205`): after the adoption is recorded (`:168`), after the
deployment's profile is registered (`:170`) and after every user has a target (`:198`), and before the owners left
on another space are counted (`:200`). It writes nothing when U7.R1 selects no owner. (In the merged start,
`main:PostgresLifecycle.scala:147-232`, those places are `:185`, `:187`, `:215` and `:217-220`.)

So the adoption, the profile, the moved targets, the ended jobs, the new jobs, the runs they continue and the
record of the retargeting (U7.R8) exist together or not at all. A start that fails in that transaction leaves the
ledger, the targets and the jobs as they were, and the start made again decides anew and retargets. It can fail by
a refusal (`migration-required`, U7.R7), by `conflict` (`U6:EmbeddingIdentity.scala:86-89`), by a failure of the
database, or as the victim of a deadlock (next paragraph). A start that fails after that transaction (the
projection's backfill, the last phase: `U6:PostgresLifecycle.scala:206-212`) leaves the retargeting done; the next
start finds no owner to move, and logs the record that the failed start left (U7.R8).

*A start beside a serving process can be ended before it retargets.* A start's first transaction takes table
locks in the order of its migrations and holds each to its end (`ch_chunks` in 001, `ch_jobs` in 003, `ch_sources`
in 009, and on). A unit of a serving process that holds one of these tables and waits for another forms a cycle
with it, and PostgreSQL ends the start or the unit. The retention specification states this limit for every start
beside a serving process, with experiments and with the paragraph of `docs/operations.md` that describes it
**[V 2.4]**; the first review of this document reproduced it for a publication's batch (jobs, then chunks) against
migrations 001 and 003. The retargeting adds statements to that transaction and no new kind of failure **[I]**.
When they run, the start holds the table locks of its migrations, exclusively on `ch_jobs` (003), `ch_users` and
`ch_sources` (009) among others. A unit of a serving process that had taken an owner's target row before
(`IndexProfiles.scala:39-47`) and then waits for one of those tables, while the start's first retargeting
statement waits for that row, closes one more cycle of the same kind. Which units of today's code can be in that
position was not established: most take a row of `ch_users` first, which keeps the start waiting at migration 009
(`migrations/009_transient_security_epoch.sql:22`), before the retargeting.

In every one of these cases a start that is ended has written nothing: its process ends with the one line of a
failed start (`Main.scala:74-81`), is started again, and that start retargets. A start alone on its database
meets none of this; the team's deployment runs one process.

*Why every start and not only an adopting one:* choice C2.

*One precondition for a deployment with more than one process.* **The start that adopts and retargets is the
first step of restarting every process of the deployment.** The command `migrate` is a start (`Main.scala:23-26`,
`:81`), and so is the start of a second server or of a stand-by: each retargets, beside whatever still serves.
What a process that was started under the earlier identity does from then until it is restarted **[C]**:

| Its identity | Until it is restarted |
|---|---|
| reported by the embedding service | It holds once the service reports the other manifest (2.4): its lanes begin no claim, and a query's embedding is refused with the text of the hold. Its claims of the retargeted owners are no longer current and can write nothing (U7.R3). **For the retargeted owners it refuses every ingest and upload**, `unavailable`, "retained target profile is not executable by this deployment", and their Activity reads and retries: its catalog does not hold their new target (2.3: `Database.scala:27-31`, `:290`; `PostgresUploads.scala:51`, `:180`; `Activity.scala:232-236`). That is more than the hold that Q420 approved: the collectors of those owners are refused until the restart. Reads and the lexical mode are served. |
| declared in its configuration | The same refusals for the retargeted owners. It asks nothing of the embedding service (`U6:EmbeddingIdentity.scala:123-126`: no guard, the state `Declared` throughout), so it never holds, and its semantic and hybrid searches are not refused: 7.3 says what they answer when the endpoint has changed, and states the precondition. |

So a rollout restarts every process once the first has adopted; `docs/operations.md` says so (U7.R28). U7 builds
nothing that fences a process of the earlier identity (section 11, O9, for the owner's information).

*A second precondition: no rolling upgrade across U7.* **The first start of U7 on a database is made with every
process of an earlier release stopped, and no process of an earlier release is started on that database
afterwards.** The one exception is a rollback of the whole deployment, with every process of U7 stopped first,
and it is possible only while no second embedding space of an annotation identity is registered (below, and
U7.R31).

**The first start of U7 is the change if the profile it resolves selects an owner under U7.R1.** That is so where
an earlier release adopted a manifest and left the owners on their earlier profile, and equally where the
embedding service reports another manifest for the first time at that start. A difference between the ledger's
current manifest and an owner's target is neither necessary for it nor sufficient (a target of another policy or
descriptor is not selected).

Every precondition of performing a change applies to that start. Where the model was changed under an earlier
release, the count and the backup precede the **retargeting**, that is, the first start of U7; they cannot precede
the change of the model, which has happened. The preconditions are those of U7.R28; the count is taken with the
command of the unit of 15.1, which is no start.

Otherwise the first start of U7 retargets nothing and changes nothing: it adds two empty tables (U7.R31). A
release with the identity unit and without U7 adopts a reported manifest and leaves the owners where they were
(2.3), so the embedding model of a deployment is not changed between that release and the release that holds U7.
That order belongs to the rollout; where it was not kept, the first start of U7 is the change by the sentence
above.

**A start of U7 that retargets is a one-way step for the release.** What happens otherwise **[C]**:

- A worker of a release before U7 that claims a job whose run holds a reference to a decision of a job of another
  profile, or to a decision without a content key, fails `internal`. That release reads a run's own reference only
  where the named decision's content key is the key of the reading job's profile and input
  (`main:IndexCheckpoints.scala:116-121`), and after a retargeting U7's jobs record references of both kinds
  (U7.R11). `internal` ends the worker and with it the server (`main:Models.scala:659`, `:947`), at every start
  again for as long as that job can be claimed **[X** `unpublished.out`: the references of a job that U7 ran, as
  that release reads them**]**.
- A release before U7 has no reuse or fail. It treats every job that a retargeting queued as an ordinary job
  without a parent, and asks the annotation model for every window that the content key of its own profile does
  not find: for a session that U7 queued to be embedded again, every window. It would publish those answers in the
  place of the published annotations.
- Nothing stops a process of a release before U7 that is still running when a start of U7 retargets. One that is
  bound to the earlier manifest claims nothing: its catalog's profile is no owner's target any more (2.3). One
  that has itself adopted the new manifest, which the release with the identity unit does without retargeting,
  serves under the new profile, is not held, and from the commit of the retargeting it claims the jobs that the
  retargeting queued (`Database.scala:459-463`, `:478-479`) and annotates them, as the bullet above says. This is
  the case of the last check (review A-3), and the reason for "every process of an earlier release stopped"
  before the start, and not only "none started" after it.

*Why an installation of U7 can be rolled back until then.* By construction, not by an argument about which rows
exist: where no profile of the claim's policy and descriptor is registered on another embedding space than the
claim's (no second distinct space of its annotation identity), a job of U7 reads and records decisions by the
code of the release before U7 (U7.R11); no job is of another space (2.2); no start retargets (U7.R1), so the two
tables of U7.R31 are empty and nothing reads them. U7.R31 states the consequence as
a requirement and names its case. The earlier versions of this document reached the same claim by an inference
over the references that can exist; the last check found a state that the schema permits in which it was false
(section 13, 18).

*A database that holds a second embedding space before U7 is installed.* Where the statement below returns a row
before the first start of U7 and the profile that this start resolves selects no owner under U7.R1, that start
retargets nothing, and yet a rollback is not possible afterwards: U7's jobs there take decisions across the
registered profiles of their annotation identity (U7.R11, steps 2 and 4), and record references that a release
before U7 cannot read. On such a database the installation of U7 is itself the one-way step. The team's database
is not one: at 13:42 UTC on 2026-12-05 it held 4 profiles on one embedding space, and none of its 4 annotation
identities had more than one space **[M 32]**. The statement is taken again before U7 is installed.

*No undo.* This document specifies none (choice C13; the coordinator's decision, O12). The step is taken after a
backup of the database. `docs/operations.md` states it among the preconditions of a change of the embedding space
(U7.R28), with the statement that tells whether a database has passed it: a row of

```sql
SELECT policy,descriptor,count(DISTINCT embedding_space) FROM ch_index_profiles GROUP BY 1,2 HAVING count(DISTINCT embedding_space)>1
```

means that a second space of some annotation identity is registered.

The statements in reference form are `retarget.sql`. On rows of the team's counts (12,352 sources, 59,249 jobs) the
two locking statements took 3 and 13 ms and the third 540 ms, and they wrote 22 MB of write-ahead log **[X**
`production-size.out`: measured with the first version of the statement, which wrote no row of U7.R30 and U7.R8;
the corrected one writes one more small row for each job it puts in the place of an unfinished or failed one**]**.
A second run finds nothing **[X** `retarget.out`**]**.

### 3.3 The targets and the locks

**U7.R3.** In this order:

1. The target rows of the owners of U7.R1 are locked `FOR UPDATE`, in the order of the owner ids.
2. The live sources of those owners (`NOT tombstone`) are locked `FOR UPDATE`, in the order of their ids.
3. Each of those targets gets the deployment's profile and its `epoch` plus one.

*Why.* A claim, every write of a claim (a lease's renewal among them), an ingest, a retry, a rebuild and a profile
switch read the owner's target row `FOR SHARE` or `FOR UPDATE` before they act (`IndexProfiles.scala:39-47`;
`Database.scala:27-28`, `:211`, `:523-526`, `:676-680`; `ReindexCohort.scala:20`;
`OwnerProfileSwitch.scala:53`). The start's transaction is READ COMMITTED (`U6:PostgresLifecycle.scala:141`): the
statement that follows the two locking statements reads what every unit that held one of those rows has
committed. Each of those units therefore takes effect before the retargeting or
finds the new target and epoch, and a claim taken under the earlier epoch can write nothing
afterwards (`Database.scala:526`, `:546-549`): this is the compare-and-swap that the profile switch states
(`OwnerProfileSwitch.scala:51-52`). A purge takes no target row; it marks the source's row first
(`Auth.scala:525`), so step 2 orders it. The order of steps 1 and 2 is the rebuild's (`ReindexCohort.scala:49`,
`:58`).

*What the order does not give.* **[I]** The order of steps 1 and 2 is an order of row locks, among the units that
take a target's row or a source's row first. It says nothing of the table locks that the start's transaction
holds from its migrations on: beside a serving process the start, or a unit of that process, can be ended as a
deadlock's victim before step 1 or at it (3.2). A start that is ended has written nothing, and the next start
retargets. No experiment of this document runs a start beside a serving process.

### 3.4 What is in flight under the earlier profile

**U7.R4.** For the live sources of the retargeted owners, in the same statement as step 3:

- Every job of a profile other than the deployment's that is `Queued` or `Running` (held, deferred and leased ones
  included) becomes `Failed` with the error `embedding-space-superseded`, no failure stage, its fence one higher, no
  lease, **and another run** (`run_id=gen_random_uuid()`). Its annotation partials and chain markers are deleted, as
  `Jobs.supersede` deletes them (`Database.scala:198-199`; `AnnotationAttempts.scala:212-218`); the statement
  counts the partials it deletes (U7.R8).
- Every job of a profile other than the deployment's that is `Failed` at its source's head gets another run and is
  otherwise unchanged.
- A `Complete` job and a job `Failed` below its source's head are not written.

*Why another run.* By E1 the parts of a job `Failed` at its head are kept, because a retry keeps the run and reads
them (`Database.scala:217`). A job of a profile that is no longer its owner's target cannot be retried
(`Database.scala:216`) or claimed. With another run its earlier run has ended by E1's first clause, and E1's pass
removes the parts **[X** `retarget.out`, "the embedding parts after"**]**. This is what E1 left to U7 (2.4). The
run that the job had is not forgotten: its decisions stay, and U7.R30 records which job continues it.

**U7.R5.** In the same statement, a live source of a retargeted owner whose head revision has a job under the
owner's earlier target gets a job of that revision under the deployment's profile as the table says, unless the
source is published under the deployment's profile at its head. The table has two inputs: the state that the job
under the earlier target had before the statement, and whether the head revision is published under the
deployment's annotation identity, that is, whether `ch_sources.published` names a generation of the head revision
whose profile is a registered profile of the deployment's policy and descriptor. It has a row for each of the six
combinations.

| The job under the earlier target was | The head revision is published under the deployment's annotation identity | The job under the deployment's profile | Its place in the claim order |
|---|---|---|---|
| `Queued` or `Running` | yes | `Queued`, no attempt charged | the earlier job's `waiting_since` and `bulk` (now and fresh where they are NULL, as `Database.scala:240`) |
| `Queued` or `Running` | no | `Queued`, no attempt charged | the same |
| `Complete` | yes | `Queued`, no attempt charged | waiting from the transaction's time, `bulk` |
| `Complete` | no | **none** | – |
| `Failed` | yes | `Queued`, no attempt charged | waiting from the transaction's time, `bulk` |
| `Failed` | no | `Failed`, with the earlier job's `error`, `failure_stage` and `attempts` | – |

A source whose head has no job under the earlier target gets none. Where a job of that source, revision and profile
exists already (from an earlier period under this profile), it is written instead of inserted: the state, attempts,
error and failure stage of the table, the fence one higher, another run, no lease, no transient count, its progress
cleared, as the rebuild writes such a row (`ReindexCohort.scala:69`).

*Why no job for a `Complete` one whose head is not published under this annotation identity.* **[C]** The state is
reachable: a session published under the earlier target is rebuilt under another annotation identity, which
publishes it under that identity's profile and leaves the earlier job `Complete` (`ReindexCohort.scala:93-101`
retires generations, not jobs); then its owner switches back "without backfill", which a switch within one space
permits and which ends unfinished jobs only (`OwnerProfileSwitch.scala:38-42`, `:59-62`). Nothing of the
deployment's annotation identity is published there to be embedded again, and no work is pending. A job would have
no window of published content (U7.R13): it would ask the annotation model for the whole session because the space
changed. The session stays as it is: published under another annotation identity, with no job under the
deployment's profile, a waiting session (6.3) **[X** `retarget.out`**]**.

*Why these rows.* An unfinished job was going to run; it goes on under the new profile in the place it had, so a
session that was new before the change is still fresh work, and what it had accepted for content beyond the
publication it takes again (U7.R30). A `Complete` job whose revision is published under this annotation identity
has that publication to embed again: bulk work.

A `Failed` job of a head that is published under this annotation identity is queued, whatever its failure was. Every
window of that job is expected (U7.R13): it takes the published decision or fails with
`annotation-decision-unmatched`, and it cannot reach the annotation model. So queueing it retries nothing into that
model. What had failed there was a later run of a job whose revision is already published: an owner's retry of a
`Complete` job (`Jobs.retry` takes one and gives it another run, `Database.scala:217`) or a rebuild's member. The
session is served from its publication today, and carrying the failure would take it out of semantic answers for a
failure that embedding again need not repeat.

A `Failed` job of a head that is ahead of its publication, or of a session never published, stays failed, so that
the change retries nothing: its head holds content that no run decided, and a job queued for it would ask the
annotation model for that content without anyone asking. A retry is the owner's ("Retry indexing job", "Retry
failed"), and both act on a `Failed` job of the owner's target at its source's head (`Database.scala:213-217`;
`RetryFailedJobs.scala:14`). Without the carried row such a session would have no job that its owner could retry.
What this leaves of a session that is published below such a head is stated in 6.3. It was put to the owner with
the alternatives, and decided as built (O8).

*Why "unless published under the deployment's profile at its head".* That session is embedded already: after a
return to an earlier manifest it is every session that the change had not replaced (7.2).

Each situation, before and after: **[X** `retarget.out`**]** (`fixture-retarget.sql` names them).

**U7.R30. The run that a job continues.** In the same statement, for each job that U7.R5 writes or inserts in the
place of a job to which U7.R4 gives another run (one that was `Queued`, `Running`, or `Failed` at its source's
head), one row of `ch_run_continuations(job_id, run_id, ended_job, ended_run)` (U7.R31): the new job with the run
it has after the statement, and the earlier job with the run it had before the statement. Nothing else writes the
table. A row is never updated. A row goes with its job (`ON DELETE CASCADE` on `job_id`: a purge deletes a
session's jobs together, `Auth.scala:526`).

*The runs that a run continues*, for the read of U7.R11: the row whose key is the claim's job and run names the
first; from each `(ended_job, ended_run)` the row of that key names the next. No run is followed twice, and nothing
else ends the walk. The first is the *nearest*. What a named run holds is taken only by U7.R10, whose first
condition is on the session of the decision's job: a row that named a run of another session, which only a fixture
writes, gives the job no decision of that run's own, and a row that names a job which does not exist names
nothing. (The first correction also required that a named run be of the claim's session before it is followed.
Nothing that can be observed depended on it, so it is gone, and with it a mutation that no case could catch.)

*Why a row of the run, and why a chain.* Choice C10. A job keeps its run through a retry of a failure
(`Database.scala:217`), so the row of a carried failure's job still names the right run when its owner retries it.
A job that gets another run (a rebuild's member, `ReindexCohort.scala:69`; the job of U7.R5 written again) has no
row for that run unless a retargeting writes one, so it continues nothing that it was not put in the place of. A
chain forms when a change follows a change (7.1): the run of the third profile's job continues the run of the
second's, which continues the run of the first's; the second run holds what it had taken as references and what
it had decided itself, and the first holds what the second had not reached. Each link names a run that existed
before the run that points to it, so the chain has an end. **[X** `unpublished.out`**]** shows the rows after one
retargeting, after a second to a third space, and after a return (7.2).

**U7.R6.** The start writes nothing else for the change: the rows of U7.R3 to U7.R5, U7.R30 and U7.R8, and no
other. This requirement is held by review, not by a case: it says that statements are absent, and a suite cannot
show that. A reviewer reads the retargeting's statements against that list. The cases named for it in section 10
are of the existing code that does the rest; they would fail if the start's writes broke one of them. What follows
is done by code that exists:

- *Staged generations.* A staged generation of an ended job belongs to a run that is no longer its job's, or to a job
  that is not `Queued` or `Running`: the maintenance pass marks it abandoned and deletes its rows
  (`PassageStorage.scala:190-193`; `PostgresMaintenance.scala:56-60`).
- *A rebuild's cohort.* A member whose job was ended reports `superseded`, because the owner's target and epoch are
  no longer the member's (`ReindexCohort.scala:82`). The session's new job is no member, so it takes the published
  decisions as every job of another space does, and its publication does not fulfil the rebuild's intent to retire
  the session's earlier generations: that intent names the earlier target epoch (`ReindexCohort.scala:93`). A
  rebuild that a change interrupts is asked for again; what its unfinished members had decided is not taken for
  published content (4.6, O10).
- *A pending "Switch without backfill" or rebuild preview.* Its selection hash names the earlier target and epoch;
  applied after the start it is refused, and nothing of it is applied. A rebuild's preview is refused `conflict`
  (`ReindexCohort.scala:27`, `:61`). A switch's selection is refused `unavailable`, "incompatible embedding space
  for profile switch", while the owner's target is of another space than the selection's, because the space is
  checked before the selection is compared (`OwnerProfileSwitch.scala:40-42`); it is refused `conflict` where the
  spaces agree again, after a return, by the epoch (`:43-45`, `:56-57`) (section 14, B3).
- *The claim order.* The start fill writes only jobs whose `waiting_since` or `bulk` is NULL
  (`ClaimOrderSeed.scala:17-18`); U7.R5 sets both.

### 3.5 The index of the configured dimensions

Today, and after U6, a start runs in its first transaction
`CREATE INDEX IF NOT EXISTS ch_search_hnsw_d<d> ON ch_search_chunks USING hnsw (…) WHERE vector_dims(embedding)=<d>`
(`PostgresLifecycle.scala:145-146`; `U6:PostgresLifecycle.scala:165-166`). For a dimension that no row has, the
index is empty, and creating it still costs this:

- The statement reads every row to evaluate the predicate, and `vector_dims` reads the row's vector, which is stored
  out of line (`embedding` has storage `external`). Over 100,000 vectors of 768 components (391 MB out of line) the
  predicate alone took 277 ms, and the statement 156 ms, with every page in memory **[X**
  `index-of-a-new-dimension.out`**]**. The team's table holds 59 times as many rows and about 18.3 GB of vectors
  (5,937,951 × 3,080 bytes) **[I from M 02]**: of the order of ten seconds with every page in memory, and as long
  as reading 18 GB takes otherwise. Not measured on the team's database.
- It holds `ShareLock` on `ch_search_chunks` until the start's transaction ends **[X]**: no publication writes a
  search row and no retirement deletes one meanwhile, in any process.
- It is one statement of a transaction under the pool's statement timeout
  (`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcTransactionEngine.scala:247-248`), which the upload
  harness gives as 30 s for production (`chronicle/scripts/upload-bounds.py:56`, read by **[V 2.1]**; the
  deployment's own value was not read). A statement that exceeds it fails the start, every time.

The repository has a rule for an index too large for a start: migration 017's (`PostgresLifecycle.scala:60-68`,
`Database.scala:63-67`), migration 036's (`PostgresLifecycle.scala:69-100`) and E1's for its index over the
embedding parts (`E1:PostgresLifecycle.scala:72-83`, which is `main:PostgresLifecycle.scala:84-95`; **[V**
E1.R9**]**).

**U7.R7.** In place of the unconditional statement the start reads the
index's state (`valid`, `invalid` or `missing`, from `pg_index`, as `PostgresLifecycle.scala:64` reads the candidate
index's) and `bytes`, which is `pg_table_size('ch_search_chunks')`: the heap and the out-of-line values without the
indexes, 0 when the table does not exist. It reads them twice, in the start's own schema: before the start's first
migration, and again immediately before the statement that builds the index; the rule below is applied at each,
so an index dropped or left invalid, or a table grown across the bound, between the two refuses the start at the
second (section 14, B7). Then:

- `invalid`, at any size: the start is refused `migration-required`, "index ch_search_hnsw_d`<d>` is invalid (an
  interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release
  may keep running): SET statement_timeout=0; SET lock_timeout=0; DROP INDEX CONCURRENTLY ch_search_hnsw_d`<d>`;
  `<build>`;".
- `missing`, and `bytes` above `Database.startupSearchIndexBytes`: the start is refused `migration-required`,
  "ch_search_chunks has `<bytes>` bytes, more than the `<bound>` a start builds index ch_search_hnsw_d`<d>` on;
  before starting this release, in psql as the table's owner (the serving release may keep running): SET
  statement_timeout=0; SET lock_timeout=0; `<build>`;".
- otherwise the start runs today's statement.

`<build>` is `CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_hnsw_d<d> ON ch_search_chunks USING hnsw
((l2_normalize(embedding)::halfvec(<d>)) halfvec_cosine_ops) WHERE vector_dims(embedding)=<d>`. Its definition and
the start's own statement's come from one constant (U7.R29), as `Database.candidateIndexBuild` does for migration
017 (`Database.scala:63`).

`Database.startupSearchIndexBytes` is a named constant of 1 GiB, the value of `Database.startupCandidateIndexBytes`
(`Database.scala:67`), passed to `PostgresLifecycle` as that one is so that a test can lower it. The refusal leaves
nothing (U7.R2): the adoption is not recorded, wherever in the first transaction the read stands. (The first
version required the read "before the adoption is recorded"; nothing that can be observed depends on that order,
since the refusal ends the transaction that would have recorded it.)

A start finds the index by its name and its validity, as the three rules above do. A valid index of that name with
another definition is not detected; the name is the start's own and the command of the refusal's text builds the
definition the start would.

The concurrent build took 479 ms over the same 100,000 rows and left a valid index of 16 kB; a later start
finds it in under a millisecond **[X]**. It holds `SHARE UPDATE EXCLUSIVE`, which admits every statement of the
serving release (PostgreSQL's documentation of `CREATE INDEX`; not shown by an experiment).

So a deployment that reads its identity from a manifest learns the dimension from the service, and the operator
builds the index while the process of the earlier identity still serves, held (2.4). A process that is restarted
first refuses and serves nothing until the build has finished. `docs/operations.md` says so (U7.R28).

U7 drops no index. The index of the earlier dimensions stays, 9.8 GiB on the team's database **[M 03]**, and serves
nothing once no row of that dimension is published under the deployment's space; `docs/operations.md` names the
command that drops it (U7.R28).

### 3.6 The start's line

**U7.R8.** The statement that retargets inserts one row of `ch_embedding_space_changes` (U7.R31): the transaction's
time, the deployment's profile and its space, and the counts below. It is part of the start's first transaction,
so the record exists exactly when the retargeting does. Every start that has succeeded logs one line for the
latest row of that table, through `told` as U6's lines are (`U6:PostgresLifecycle.scala:214`), whether or not it
retargeted itself:

```
embedding space last changed: at=<time> profile=<the deployment's then> space=<its space> earlierProfiles=<n> owners=<retargeted> jobsEnded=<n> jobsQueued=<n> failuresCarried=<n> runsContinued=<n> chainsDropped=<n>
```

A start with no row logs no such line. So the line cannot be lost by a failure after the first transaction: the
start that retargeted and then failed (the backfill, the last phase) left the row, and the next start that
succeeds logs it; every later start repeats it with its time, which tells an operator what the index was last
moved to and when.

`jobsQueued` is the number of sessions that will be embedded again or indexed under the new space;
`earlierProfiles` is the number of distinct earlier targets; `runsContinued` is the number of rows of U7.R30;
`chainsDropped` is the number of unfinished annotation chains that U7.R4 deleted (4.6). The numbers are of the
moment of the retargeting, not of the progress since: that is the read of U7.R23. The identities themselves are in
U6's line of the adoption, which names the replaced and the adopted manifest (`U6:EmbeddingIdentity.scala:63-70`).
U6's second line keeps its text; after the retargeting it counts the owners that U7.R1 does not move and whose
target is of another space or not registered (`U6:EmbeddingIdentity.scala:93-94`).

## 4. The job that embeds again

### 4.1 Which job, when, in which order, with which attempts

**[C]** unless marked.

- The job is the row of U7.R5, or the job of a later head: a revision switch during the change ends a queued job of
  the older revision and queues the new head's under the owner's target, which is the deployment's profile now, with
  the `waiting_since` and `bulk` of the job it replaces (`Database.scala:227-243`, `:257-260`). The job of such a
  later head continues no run: U7.R30 writes its rows at a start only. What the session's earlier jobs had
  accepted it finds by content key, under the profile they were accepted under (U7.R11, step 4). A claim takes
  only the job of a source's head (`Database.scala:478-479`). No job is made for a revision below the head, so a
  session whose head is ahead of its publication is embedded again by the job of its head.
- It has no parent (U7.R16), so it indexes every window of its revision. A job that indexes more than
  `LargeJobs.windows` (100) windows is deferred to lane 0 and runs there one at a time (`Models.scala:540-548`;
  `Core.scala:376-377`; `JobClaims.scala:3-11`). So every session of more than 100 windows is embedded again in one
  lane, whatever its last append was.
- Under the claim order `waiting`, which the team's deployment uses, lane 0 takes sized jobs first, the next
  `indexing.bulkLanes` lanes take bulk work before fresh work, and the other lanes fresh work before bulk; within a
  class the order is `waiting_since`, then the session's id (`ClaimOrder.scala:36-57`). The jobs that U7.R5 makes
  for published sessions are bulk and wait from one instant, so they are taken in the order of their sessions' ids.
  A session that is new has no predecessor: its job is fresh (`Database.scala:237`) and a fresh lane takes it before
  any bulk job.
- Under the claim order `source-id`, the default (`Core.scala:379`), there is no class: a claim takes the owner's
  claimable head jobs in the order of the sources' ids (`Database.scala:478-482`). A new session then waits its
  turn among the sessions that are embedded again. U7 changes nothing in either order.
- A job starts with no attempt charged and has `Jobs.attemptLimit` (5) of them (`Database.scala:182`, `:207`);
  transient failures of the database and, with `indexing.providerBackoff`, classified failures of a model's
  provider hold it without a charge as they hold any job (`FailureRecord.scala:45-75`).

The operator's reseed of the claim order files every unfinished job anew; 4.10 says how it files a job that embeds
again.

### 4.2 What a decision is made for

**[C]**

- A source is cut into windows by `ProblemPassages.Source.next` (`ProblemPassages.scala:122-161`): from a cursor,
  fragments of at most 2,048 bytes of the messages' texts in order, until the window holds 64 fragments, or the next
  fragment would exceed a byte bound of the request, or the messages end. The bounds are constants
  (`ProblemPassages.scala:19-23`). Nothing of the configuration is read.
- The window's source is the JSON of its fragments: each with its index in the window, the message's id and
  position, its role, its text, its scalar count and its line starts (`ProblemPassages.scala:64-69`).
- The passage carried into a window is the open problem's first summary, current summary and tags, its size and a
  bounded tail of its source (`ProblemPassages.scala:170-177`, `:457-463`, `:513-514`). It follows from the
  decisions of the windows before and from their sources. It holds no id of a run. The state stored in a lineage's
  cut restores the same carry (`ProblemPassages.scala:236-273`).
- The request to the annotation model is built from the annotation model's name and request policy, the prompt, the
  answer's schema for the window, the window's source and the carried passage, and from nothing else
  (`ProblemPassageHttp.scala:8-19`).

So under one annotation identity the request for a window is a function of the window's input (2.2), and the input
does not depend on the embedding configuration. **[I]** A decision is made for its input, and "content that a
decision was not made for" is an input that differs from the one its request held, in one byte or more.

The ids of the passages and pieces that a publication derives come from the run (`ProblemPassages.scala:182`,
`:511`): a new job's rows never have the ids of the earlier generation's.

### 4.3 The matching rule

**U7.R9. The chain of a published generation.** For a source `s` with the published generation `G`:

- The chain is `G` when `G.lineage_version` is NULL, and otherwise the generations of `G.lineage` with
  `lineage_version <= G.lineage_version`.
- For a generation `g` of the chain: `version(g)` is `coalesce(g.lineage_version, 0)`; `run(g)` is `g.run_id`;
  `job(g)` is the row of `ch_jobs` for `g.session_id`, `g.revision` and `g.profile`; `binding(g)` and `digest(g)`
  are those of the revision `g.revision` (2.2); `first(g)` is 0 when `g` has no row of `ch_generation_lineage` or
  that row's `parent` is NULL, and otherwise the `last_window` of the parent's row.
- The chain is *whole* when its versions are 0 to `version(G)` without a gap; every `g` is of `G`'s source and
  profile and has a run, a job, a binding and a digest; for every version above 0 the `parent` is the generation
  one version below and `first(g)` is not NULL; and `first` does not decrease with the version.
- The version that *governs* a window `w` is the generation of the greatest version among those with
  `first(g) <= w`.
- The *last window* of `G`, `last(G)`, is the `last_window` of `G`'s own row of `ch_generation_lineage`: the
  window at which its cut stands and from which a job that continues it begins (2.2). A generation without such a
  row has none.

`published-chain.sql` is the read in reference form: 4 ms for a lineage of 22 versions on rows of the team's counts
**[X** `decisions.out`**]**.

*Why the governing version.* A version's publication replays, for each of its windows, the decision at that
window's coordinates in its own run (`Models.scala:417-427`, `:411`): its windows are those from its parent's last
window on (`Models.scala:415-417`, `:455`). The windows before are its parent's lineage's. So the decision that the
published generation was built from, for window `w`, is at the coordinates of the governing version's run. A run
can hold decisions at windows it never published: an attempt that began without a parent leaves them, and they are
not the published ones **[X** `decisions.out`: the run of version 1 holds a decision of window 1; the root's is
taken**]**.

**U7.R10. The rule: which stored decision is a decision for an input.** Let a claim be of the session `s` and of a
profile whose policy and descriptor are the annotation identity `A`, and let `x` be the input of one of its
windows. Three definitions over stored rows.

*The key of a run.* For a job `j` (a row of `ch_jobs`) and a run id `q`,

```
K(j, q, x) = IndexCheckpoints.hash(["accepted-index-work-v2", q, j.profile, binding(j), digest(j),
                                    ProblemPassages.identity, x])
```

with `binding(j)` and `digest(j)` those of the revision `(j.session_id, j.revision)` (2.2). It is
`IndexCheckpoints.key` (`IndexCheckpoints.scala:84-86`) evaluated with `q`, `j.profile` and `j`'s revision in the
place of the claim's: the input hash that the run `q` of `j` computed for `x`, if it ever met `x`.

*Verified.* A decision `k` (a row of `ch_index_checkpoints` of stage `Annotation` and part 0), with `j` the row of
`ch_jobs` of `k.job_id`, is *verified for `x`* when all three hold:

1. `j` exists and `j.session_id = s`;
2. `j.profile` is a registered profile of `A`'s policy and descriptor;
3. `k.input_hash = K(j, k.run_id, x)`.

*What a run holds.* A run `(j, q)` *holds a decision for `x` at window `w`* in one of two ways:

- **(a)** `ch_index_checkpoints` has the row `k` at `(j.id, q, 'Annotation', w, 0)`, and `k` is verified for `x`.
  The decision is `k`.
- **(b)** there is no row there; `ch_index_checkpoint_refs` has the row `r` at those coordinates;
  `r.input_hash = K(j, q, x)`; the row `k` that `r` names exists; `k.output_hash = r.output_hash`; **and `k` is
  verified for `x`**. The decision is `k`.

In every other case the run holds none there. In both ways `k.value` must hash to `k.output_hash`; a row that does
not is an `internal` fault, as it is today (`IndexCheckpoints.scala:93-97`).

*The published decision* for `x` at `w` exists when the chain of the source's published generation is whole
(U7.R9): it is the decision that the run `(job(g), run(g))` of the version `g` that governs `w` holds for `x` at
`w`. For a row of that run's own, condition 3 reads `k.input_hash = K(job(g), run(g), x)`.

The rule reads no content key: it is the same for a decision with one and for one without. It is used in four
places: for the published decision, for the decision of a run that the job continues (U7.R30), for a candidate of
another profile that the content key finds (U7.R11, step 4), and for the read of a reference that the job's own
run recorded (U7.R12).

*Why it cannot take a decision for content it was not made for.*

1. The hash is SHA-256 over the canonical text of a JSON array of seven members in fixed places
   (`IndexCheckpoints.scala:83-86`; `Core.scala:28`;
   `shared/service-auth/src/main/scala/ponygirls/auth/Account.scala:61`). Two arrays with the same hash are the
   same array, short of a collision. So `K(j, q, x)` equal to a stored input hash means that the stored hash was
   computed for the run `q`, the profile `j.profile`, that binding, that digest, that algorithm identity **and the
   input `x`**.
2. A row `k` was written by the run `k.run_id` of its job with the input hash of the input that the run had asked
   the annotation model about, or had completed from kept answers of the same window (`Models.scala:242-249`,
   `:571-573`; `IndexCheckpoints.scala:116-121`), and a row is never updated (`:119-121`). By 1 and condition 3
   that input is `x`. **Condition 3 is on the decision that is taken, in both ways.** Both reviewers checked this
   for a row that a run holds itself: an error in the recomputation can only make a stored decision fail to match,
   never match another window.
3. A reference proves nothing about the decision it names. Migration 027 binds a reference to an existing row of
   the same stage and to nothing of that row's input (`migrations/027_window_reuse.sql:13-27`): a reference with
   the genuine input hash of window X can name a genuine decision of another input Y, and Y's decision passes
   every check of shape that the publication makes when X and Y have the same fragment geometry (4.4). So way (b)
   takes from the reference only two things: that the run recorded it for `x` (its own input hash, by 1), which
   makes it the run's choice among the decisions for `x`; and which row and which output were taken (the
   coordinates and `r.output_hash`). That the named decision was made for `x` is condition 3 on that decision.
   **[X** `unpublished.out`, part K1**]**: for a reference of that state the first version of this rule, which
   compared the reference's input hash and the named row's output hash only, takes "decision for y1" for the input
   x1; the rule above takes nothing, and the job fails.
4. Conditions 1 and 2 are on the job of the decision that is taken, whoever names it. A decision of a job of
   another annotation identity, or of another session, is not taken through a reference either **[X**
   `unpublished.out`, part K1, windows 3 and 4**]**. With 2 the decision is what the claim's own annotation model
   would be asked for the same request (4.2).

Each clause, and what would pass without it:

| Clause | Without it |
|---|---|
| the hash holds the input | a decision of the same position for other text (a session replaced from its start) |
| the hash holds the carried passage | a decision made while another problem was open: its `continuePrevious` and its summary continue the wrong passage |
| the row is read at the coordinates of the run that is asked (the governing version's, a continued run's) | a decision that another run of the session accepted for the same input, which the publication, or the job that was replaced, did not use |
| the named decision is verified for the input, way (b) | a decision of another input that a reference names: the summary and tags of one text published for another |
| `k.output_hash = r.output_hash` | another output than the one the reference's run took |
| the reference's own input hash | a reference that its run recorded for another input: the run's choice for something else |
| the decision's job is of the claim's session | a decision of another session with the same text |
| the decision's job is of the annotation identity | a decision of another model, request or passage algorithm under this profile's label |
| the governing version (the published decision) | a decision that a later version's run holds at a window it did not publish |
| the chain is whole (the published decision) | a guess at which run governs a window |

*What the position is for.* The proof rests on the hash. The window's position, the governing version and the
continued run select which stored row is compared: one primary-key probe a window and a run, and the published
decision where several runs hold a decision for one input.

*Why the published decision is there to match.* **[I]** For a job at the published revision, by induction over the
windows: the first window is cut from the source's start with nothing carried; a window is cut from where the
window before ended (`ProblemPassages.scala:157`, `:194`), from the same messages, with the passage that the same
decisions over the same windows carry. A version governs only windows that were not its revision's last, and those
ended because they were full, not because the messages ended, so a later revision of the epoch cuts them equally.
The published version governs its last window at the published revision itself. A reference of a published run
names a decision that the server recorded for the same input: today's lookup records one only to a row whose
content key is the key of the run's input (`IndexCheckpoints.scala:141-145`, `:158-161`), and a content key is a
hash over the profile and the input (`:88-89`); this unit records one only to a decision that this rule verified
(U7.R11). What breaks the induction is a stored row that is missing or was written under another identity (4.9).

`decisions-walk.sql` is the selection in reference form over stand-in hashes: the windows of a lineage of three
versions, a window whose input differs, a generation without a lineage and without content keys, and a missing row
**[X** `decisions.out`**]**. `decision-read.sql` is the whole read of U7.R11 over stand-ins that have the
structure of the server's hashes (the run, the profile, the binding, the digest and a label for the input), so
that it recomputes the hash of any stored decision for the run that holds it **[X** `unpublished.out`**]**. They
show which rows the rule selects. That the server recomputes `K` correctly for a real window is the building
unit's test (U7.R10's cases in section 10).

### 4.4 What the publication's validation covers

**[C]** The publication decodes each window's decision and validates it (`Models.scala:423-424`;
`ProblemPassages.scala:385-387`, `:282-314`, `:189-195`; `ProblemsPublication.scala:136-187`). It checks:

- the decision's shape against the window: at least one part and no more parts than scalars; every boundary a point
  of this window; the parts in order, none empty, from the window's first scalar to its end; a Context part without
  metadata; a continuation only of a problem that is open; a summary of 1 to 1,000 scalars and at most 16 distinct
  tags of 1 to 64;
- what follows from applying it: every piece's text is the bytes of the source at its span; the pieces and Context
  spans cover each window's fragments once, from where the window before ended; the ordinals, counts, extents and
  spans of the passages agree.

It would let through every decision whose boundaries are points of the window: the decision of any other window
with as many fragments whose boundaries fall on fragment starts, or at offsets that exist in this window's
fragments. It does not show where the model cut this content, which ranges it called Context (they are not
embedded and not searched), which parts it joined into one passage, or that a summary and its tags describe this
text. The validation proves that published text is the source's text. It proves nothing about whether a decision
belongs to the content, and the matching rule does not rest on it.

### 4.5 What blocks the taking today, and what changes

**[C]** Three places, as the feasibility reading says:

1. The content key holds the claim's profile (`IndexCheckpoints.scala:88-89`; `E1:IndexCheckpoints.scala:101-102`).
2. The lookup takes only rows of jobs of the claim's profile, `j.profile=?` (`IndexCheckpoints.scala:141-150`, the
   filter at `:145`; `E1:` `:159`).
3. The read of a reference requires the named row's content key to be the claim's
   (`IndexCheckpoints.scala:102-109`, the check at `:107`; `E1:` `:121`). It fails `internal`, which ends the
   worker and with it the server (`Models.scala:621`, `:902`).

The content key keeps its form. Where a second embedding space of the claim's annotation identity is registered,
a lookup by position is added for a job of another space, and today's lookup also asks the other profiles of that
identity (U7.R11); the third check gains the verification of U7.R10 as a second way (U7.R12). Where none is
registered, nothing of the three changes.

**U7.R11. Phase W's read of a decision.** `IndexCheckpoints` gains one operation, the read of a window's decision,
which is given the window's index, its input and whether the window is of published content (U7.R13), beside the
claim's key. `windowWork` is not changed, for any key: it stays the worker's read of an embedding part, and the
cases and doubles that call it with a decision's key find today's reuse (amended after the build plan, section 14,
B1; the sentence read "`windowWork` stays the read of an embedding part"). The decision's read is a member beside
it, which the worker calls for a decision. A decision is read in one unit of work under the claim's authority, as
`windowWork` is (`Database.scala:644-649`).

**Where no profile of the claim's policy and descriptor is registered on another embedding space than the
claim's (no second distinct space of its annotation identity), the read is that of the release before U7 and
nothing else**: the run's own row or reference by today's read
(`main:IndexCheckpoints.scala:124-129`), then today's lookup by content key among the session's jobs of the
claim's profile, recorded as today (`main:` `:155-164`, `:173-180`). No step below is evaluated, no row of
`ch_run_continuations` is read, and a reference is read by today's check alone (U7.R12). This holds in every state
of the rows, also one that no writer produces. A second profile of the same policy and descriptor on the same
space, which the schema permits (`migrations/007_owner_profiles.sql:5-10`) and no writer of this tree makes,
changes nothing of a read. U7.R31 states what follows from it for a rollback.

Where a second distinct space of the claim's annotation identity is registered, the first of these that holds a
decision answers:

1. *The run's own accepted work* at the window's coordinates, its own row or its reference
   (`IndexCheckpoints.scala:110-115`), read as U7.R12 says: `Accepted`, as today.

   A run of a rebuild's cohort (`IndexCheckpoints.scala:153-154`) stops here, as today: its owner asked for new
   annotations, and it takes nothing of another run.
2. *The published decision* (U7.R10), **for a job of another space and for no other job**: where the source's
   published generation `G` is of a registered profile of the claim's policy and descriptor on another embedding
   space than the claim's. For such a job, at every window.
3. *Only for a window that is not of published content:* the decision that a run this run continues holds for the
   input at the window (U7.R30), the nearest such run first.
4. *Only for a window that is not expected* (U7.R13): today's lookup by content key
   (`IndexCheckpoints.scala:141-150`), over the jobs of the claim's session under every registered profile of the
   claim's policy and descriptor. A candidate is a decision `k` of such a job `j`, other than the run's own, with
   `k.content_hash = hash(["window-reuse-v1", j.profile, x])`: the content key of the input under the candidate's
   own profile. The lookup is asked only for a key that carries a content hash, as today: a key without one, which
   only a test builds, is never reused (section 14, B6). The candidates are taken in today's order (one that the published lineage accepted first, then the
   newest revision's). A candidate of the claim's own profile is taken as today. A candidate of another profile is
   taken only when it is verified for `x` (U7.R10), and passed over for the next one otherwise.
5. Nothing: the caller decides (U7.R13).

A decision taken at 2, 3 or 4 is recorded as the run's reference at the window's coordinates and answered
`Reused`. The reference is the row that today's lookup writes (`IndexCheckpoints.scala:160-161`): the claim's
coordinates, the claim's own input hash, and the coordinates and the output hash of the decision `k` itself, never
of a reference through which `k` was reached. The chain of U7.R9 and the runs of U7.R30 are read in the unit of
work of the lookup.

A job of its publication's own profile (`G`'s profile is the claim's) is asked steps 1, 3 and 4 and never step 2:
it takes nothing from its publication by position. Below: why, and what steps 3 and 4 are for it.

`decision-read.sql` is this read in reference form for a job of another space; **[X** `unpublished.out`**]**
shows it for each source of `fixture-unpublished.sql`.

*Published content keeps its published decisions.* The design that the owner approved says: "Passages, summaries
and tags of what is published stay; vectors are replaced." So, for the job that embeds again, a job of another
space:

- Wherever the decision that the published generation was built from is verified for the window's input, it is
  taken, and no other run is asked first: at every window, the published last window included, for a job at the
  published revision and for one at a head that continues it. Only the run's own accepted work comes before it,
  and for a window of published content that is the reference to the published decision which the same run
  recorded at an earlier attempt: no other step gives such a window a decision.
- A decision of a run that the job continues is a source only for a window that is not of published content: the
  published last window when the head's revision added content to it, and every window beyond it. For such a
  window the published decision cannot be verified, since the window's input holds content that the published
  generation did not have.
- For a window of published content of a job of another space, a published decision that is not verified fails
  the job (U7.R13). No decision of a run that the job continues is taken in its place, and none that the content
  key finds.

**[X** `unpublished.out`**]**: source `retry` is published at its head, and its owner's retry had decided both
windows again and failed; the job takes the published decisions. Source `cut`: the published last window kept its
input, and the failed job had decided it again; the published decision is taken. Source `v1`: the published
decisions cannot be verified, and the job fails at window 0 although the run it continues holds a decision for
the same input.

The first correction of this document asked a continued run before the published decision from the published
last window on, so that the run's later decisions would still fit. Both reviewers found what that does at the
published revision: an owner's interrupted retry or rebuild, which holds its own decision of the last window,
would have replaced a published annotation without ever having completed. The exception is gone. What it was for
is now a named loss (4.6, O10): where a run had decided the published last window again with another result, its
decisions of the windows beyond were made for another carried passage than the published decision gives, and the
job asks the annotation model for those windows again.

*Why a later source cannot take what an earlier one holds.* Every source answers only a decision that is verified
for the window's input: by U7.R10, or at 4, for the claim's own profile, by a content key (below: what that rests
on). A source is asked only when every source before it holds no decision for the input at the window. So the
order never replaces a decision that an earlier source holds; it decides which decision is taken where more than
one run holds one for the same input: the published one before any other, then that of the run which the job
continues, then what the content key finds. The content key comes last because it finds a decision of any run of
the session for the input: where two runs hold different decisions for one input, today's order can take the one
that the replaced job did not **[X** `unpublished.out`: the two decisions for the input m3**]**, and the
decisions that the continued run made for its later windows would then no longer fit.

*Why step 4 asks every profile of the annotation identity.* Choice C11. Today's lookup gives a job the decisions
that any run of its session accepted under its profile (`j.profile=?`, `IndexCheckpoints.scala:145`); that is how
a new head's job takes what the superseded jobs of the earlier revisions had decided. After a retargeting those
decisions are under the earlier profile. The run that U7.R30 names is the run of the job that the start replaced.
Often that job holds none of them itself: a job that was queued for a new head an instant before the start has not
run, and the decisions are in the runs of the jobs it superseded **[X** `unpublished.out`, source `moved`**]**. And
the job of a head that arrives after the start (4.1) is no successor of the start's and continues no run. Both find
those decisions at step 4, under the profile they were accepted under. A decision without a content key is found
by no content key, today or with U7: it is taken at its run's own coordinates (step 1), at those of the published
chain, or at those of a run that the job continues, and nowhere else.

*Why step 2 is of a job of another space only.* The earlier versions of this document also looked the published
decision up by position for a job that is not of another space: at every window in the first two, and in the
third only where the generation holds the window by reference (the choice C5 of those versions). The last check
found a state that the schema permits and no writer produces, on a database with one registered space: a
published reference to a decision of the same profile that has no content key. The path by reference copied it
into a new run, and the release before U7 ends its server on such a reference (review A-3; 3.2). So the path is
gone, and with it every lookup by position for a job that is not of another space. What a job of its
publication's own profile does for a window whose input its publication had decided **[X** `same-profile.out`:
the four states with one profile registered and with two profiles on one space, and beside them what the third
version took and what a lookup over every profile of the annotation identity would take**]**:

- where the generation holds the window as a row of its own with a content key, today's lookup finds that row
  (step 4), as before U7;
- where the generation holds it by reference, the named row is itself a candidate of the lookup, under the
  content key of its own profile. After a change that row is of the earlier profile: step 4 asks that profile as
  well (choice C11) and takes the row when it is verified, and today's order puts first a row that the published
  root took by reference (`main:IndexCheckpoints.scala:160-162`);
- where the decision behind the window has no content key, no lookup finds it and the annotation model decides
  the window again. That is today's behaviour for such a window, and it is what removing the path gives up
  (section 12).

*What differs for a job that is not of another space, once a second distinct space is registered.* Two things, steps
3 and 4: the lookup by content key also asks the other profiles of its annotation identity (C11), and a job that
continues a run after a return to an earlier space reads that run's decisions (U7.R30; 7.2). They are the two ways
in which such a job's run can come to hold a reference that a release before U7 cannot read: at step 4 one to a
decision of another profile, and at step 3 one to a decision of the continued run, which can be without a content
key. Neither can happen where no second distinct space of the claim's annotation identity is registered (above).
Where one is registered, no release before U7 runs: the start of U7 that registered it retargeted and was the
one-way step, or the space was registered before U7 was installed and the installation was that step (3.2).

*What steps 1 and 4 rest on for the claim's own profile.* **[C]** Two acceptances are today's and stay as they
are: the lookup by content key among the jobs of the claim's own profile (step 4; `IndexCheckpoints.scala:145`),
and the first way of U7.R12 for a reference to such a decision (`IndexCheckpoints.scala:107`;
`main:IndexCheckpoints.scala:116-121`). Both take a decision by its content key. They rest on the server's
writers, which compute a checkpoint's content key and its input hash from one input
(`IndexCheckpoints.scala:84-89`, `:116-121`); the schema does not bind the two (`migrations/027_window_reuse.sql`
adds the column and no constraint). So for rows that the server wrote, a matching content key shows that the
decision was accepted for the window's input; for a row that no writer produces, it does not. Everything that U7
adds is verified by U7.R10: the published chain, a run that the job continues, and a candidate of another
profile. And a reference from a job of one profile to a decision of another never passes by the first way, since
the key holds the profile. A uniform verification of today's path is not built in U7 (section 12).

**U7.R12. The read of a reference.** `IndexCheckpoints.referenced` reads the reference at the claim's own
coordinates: for step 1 of U7.R11, for a resumed attempt and for the publication (`Models.scala:411`). It keeps
its two checks: the reference's input hash is the key's (otherwise the window's input has changed, as today), and
the named row holds the output that the reference recorded. Its third check becomes: the named row is a decision
for the window's input, shown in one of two ways.

- The key has a content key and the named row's content key equals it. That is today's check
  (`IndexCheckpoints.scala:107`).
- The named row is verified for the input by U7.R10: its job is of the claim's session and annotation identity,
  and its input hash is the one recomputed for the run that holds it.

A reference that passes neither is an `internal` fault, as one that fails today's third check is. For the second
way the read of a run's accepted work is given the window's input when the key's stage is `Annotation`; both
callers have it when they build the key (`Models.scala:422`, `:571-572`). A key of stage `Embedding` is read as
today. Where no profile of the claim's policy and descriptor is registered on another embedding space than the
claim's, the second way is not evaluated: the read is today's, and a reference that fails today's check is an
`internal` fault there, as it is in the release before U7 (U7.R11).

*What the content-key check still adds.* Nothing to the proof for rows that the server wrote: either way shows
that the named decision was accepted for the window's input, and no way accepts a decision on its recorded output
alone. It stays, as the first way, because every reference that exists today was recorded under it and passes it
without a read of the named row's job and revision. So no reference that reads today comes to depend on the
recomputation, which is not established for every stored row (section 12). The second way is for the references
that this unit records where a second space is registered: to a decision of a job of another profile, whose
content key holds that other profile, and to a decision without a content key (U7.R11, steps 2 to 4).

*Why a reference that was recorded reads.* A reference is recorded only to a decision that the lookup verified
for the claim's input, by the way that the read uses for it. The read repeats that test on the same rows: a
decision is never updated; a revision's binding, snapshot and envelope cannot change (the trigger function of
`migrations/013_revision_bindings.sql:8-18`, which `migrations/024_epoch_layout.sql:77-90` replaces to cover the
envelope as well); and no statement of the server writes `ch_jobs.profile`. So the read fails only where rows
were changed from outside, as today.

### 4.6 Reuse or fail

**U7.R13.** At the beginning of phase W of each attempt, a job that is no member of a rebuild's cohort reads its
source's published generation `G`, when that is of a registered profile of the job's policy and descriptor, and
with it the published revision and that revision's message count.

A window is *of published content* when there is such a `G`, the job's revision continues the published revision
(2.2), and every fragment of the window is of a message of the published revision: for a job at the published
revision, every window; for a later revision of the epoch, every window whose fragments all have a `messagePosition`
below the published revision's `message_count`. For a job of another space (2.2: `G`'s profile is on another
embedding space than the job's) a window of published content is *expected*. A job of `G`'s own profile, a job
without such a `G` and a member of a cohort have no expected window and go on with the read of U7.R11, in which step
2 is not theirs. The rest of this requirement is of a job of another space.

- For an expected window the job takes its own accepted work or the published decision (steps 1 and 2 of U7.R11),
  and nothing else: never a decision of a run that it continues, never one that the content key finds, never an
  answer of the annotation model. When neither holds a decision the window fails: the code
  `annotation-decision-unmatched`, the stage `Annotation`, no annotation attempt reserved, no request sent. One
  line says which row of the published chain was compared and why it did not serve:
  `window decision unmatched jobId=… fence=… windowOrdinal=… totalWindows=… publishedGeneration=…
  governingVersion=… stored=own|reference|none verified=input|named|none contentKey=true|false`.
  (`verified`: `input` when the row's or the reference's own input hash is the recomputed one; `named` when, for
  a reference, the decision it names is also verified for the input by the three conditions of U7.R10, so that
  only the recorded output differs; `none` otherwise. Where the published chain is not whole (U7.R9) no version
  governs the window and nothing was compared: the line reads `governingVersion=none stored=none verified=none`.
  Section 14, B4 and B5.)
- The code is terminal: `FailureRecord.terminal` holds for it (`FailureRecord.scala:16-18`), so the job is `Failed`
  at once, whatever its attempts (`Database.scala:904-912`). It is not one of the codes that end the worker
  (`Models.scala:902`), no storage failure and no provider failure (`ProviderBackoff.scala:45-52`).
- For a window that is not expected the job goes on as any job does: steps 1 to 4, then the annotation model.

*Why "expected" is defined by the messages.* An expected window holds only content that the published generation
covers, and by 4.3 its published decision matches unless a stored row is missing or foreign. A window with a
fragment of a later message holds content that the published generation has no decision for. Where a run of the
session had accepted a decision for it and not published it, the job takes that decision: from the run it
continues, or by content key from a superseded job's run (steps 3 and 4; U7.R30). **Decision 1 covers what was
accepted, published or not**: the first version of this paragraph called every such window "pending work … which
the job under the earlier profile was going to do", and so sent the annotation model windows that this job, or
the ones before it, had already paid for. The annotation model is called for such a window only when neither a
run that the job continues nor the content key holds a decision for its input. Mostly that is work that nobody had
done, which the replaced job would have had to ask for too; the list below says where a run of the session holds a
decision that is still not taken.
A job of a revision that does not continue the published one (another epoch: the session was replaced) has no
expected window, as without the change it would have no parent (`Database.scala:730`).

*What a change does not take, of work that was accepted and not published.* Named, each with what would count it;
O10 lists them for the owner.

1. *The kept answers of an unfinished chain.* With `indexing.annotationContinuations` a window's answer can arrive
   in up to five requests, and the answers kept so far are rows of `ch_annotation_partials`, bound to the job, its
   run, its retry epoch and its profile (`migrations/031_annotation_provenance.sql:13-32`). U7.R4 deletes them, as
   every supersession does, and the new job asks for that window whole. That is at most one window for each job
   that the start ends, and at most four kept answers for it. The start counts them: `chainsDropped` of U7.R8.
   An owner's retry of a failed job drops them as well, today (`Database.scala:218-219`).
2. *The decisions of an ended run that had decided published content again.* A run can hold a decision of its
   own for a window of published content: under a release before U7, a run without a parent for every published
   window whose decision has no content key, and any run for the published last window when its input is
   unchanged and its published decision has no content key; an owner's retry of a `Complete` job; and a rebuild's
   member, for every window. None of these decisions is taken: published content keeps its published decisions
   (U7.R11). Where such a decision differs from the published one, the run's decisions of the windows beyond the
   publication were made for another carried passage than the published decisions give. They are not verified for
   the new job's inputs, and the job asks the annotation model for those windows again **[X** `unpublished.out`,
   source `cut`**]**. An upper bound, in SQL at the time of the start: the jobs that U7.R4 gives another run whose
   run holds a decision of its own at a window at or below the last window of its source's published generation
   (at any window, where that generation has no last window). After a session has been embedded again, a later
   job of its profile decides a published window again exactly where a job does today: where the decision behind
   the window has no content key (U7.R18; section 12).
3. *The decisions of a rebuild that the change interrupts.* The members that had not finished are ended
   (U7.R6). Their sessions' new jobs take the published decisions for published content, not the rebuild's new
   ones, and the rebuild is asked for again and annotates again, as every rebuild does. Count: the members of the
   interrupted request whose job holds a decision, `ch_reindex_members` joined to `ch_index_checkpoints`.
4. *A decision without a content key in the run of a superseded job* is found by no lookup. That is so today:
   the change loses nothing here that a job of the earlier profile would have found.

Not in this list: a decision of an unfinished run that holds a profile id of model identity v1. The retirement of
v1 deleted the accepted decisions of every unfinished v1 run (`docs/drafts/20261118-1100-legacy-data-retirement.md`,
2.2, step 1), so the run of a job that is unfinished or failed today holds none of that time **[I]**.

*What the owner sees.* The session's job is `Failed` with the error `annotation-decision-unmatched` and the failure
stage `Annotation`, in Activity and in the status read (`models/chronicle.baboon:94`). The session stays published
as it was: the lexical mode serves its published revision, and the semantic and hybrid modes do not (6.3).

*What the owner can do, with what exists.*

- "Retry indexing job" and "Retry failed" queue the job again with its run (`Database.scala:217`;
  `RetryFailedJobs.scala:14`), so the run it continues is still named (U7.R30). It takes the windows it had taken,
  fails at the same window with the same code, and calls no annotation model: the rule is of the window, not of
  the attempt.
- A new revision of the session does not help: the job of the new head has the same earlier publication and the
  same expected windows. **Until its owner decides, a session that failed this way is not indexed further: its
  appended content reaches no search.**
- "Rebuild archive index" lets the annotation model decide again: for the owner's whole archive
  (`ReindexCohort.scala:67-72`), since a member of a cohort takes no earlier work. A narrower operation is O2 of
  section 11.

*What it costs to fail late.* The loop takes a window's decision and embeds the window's pieces before the next
window (`Models.scala:570-577`). A job that fails at window `n` has embedded the windows before it, and its parts
stay while it is `Failed` at its head, as E1 keeps them for any such job. A job whose first unmatched window is
window 0 has embedded nothing; that is every job of the sessions of 4.9. Choice C9.

### 4.7 What the job reads of the earlier publication, and E1's condition

**U7.R14.** The rule of U7.R10 and the reference of U7.R11 are of stage `Annotation` only. A job of another space
embeds every piece it publishes: no embedding part is taken from another run, as E1 has it
(`E1:IndexCheckpoints.scala:103-106`, `:174`), and no vector of the earlier generation is read (U7.R16).

So of the earlier publication a job reads: the rows of the chain (U7.R9: generations, their lineage rows, their
jobs and their revisions' bindings and digests), the published revision's message count (U7.R13), and the decisions
and references at the chain's coordinates (U7.R10). It reads nothing else of it: no embedding part, no chunk, no
vector and no cut. Of the runs it continues (U7.R30) it reads the decisions and references at their coordinates,
with their jobs and those jobs' revisions; and by content key (U7.R11, step 4) decisions of the session's jobs
under the profiles of its annotation identity. All of it is of stage `Annotation`.

E1's removal condition (`E1:IndexCheckpoints.scala:196-197`, `:210-220`), clause by clause:

| E1 rests on | With U7 |
|---|---|
| a part is removable when its job has another run | U7.R4 gives a job another run in two cases and U7.R5 in one (a row written again). Each is a fresh random id, so "no statement writes an earlier run into a job" holds. |
| or its job is `Complete` ("a Complete job leaves that state only with a new run") | U7.R5 writes a `Complete` job of the deployment's profile again only with another run. |
| or its job is `Failed` below its source's head ("nothing changes a Failed job below it") | U7.R4 writes `Failed` jobs at the head only. |
| and no reference of a run that has not ended names it | U7 records no reference to an embedding part. |
| once true, never false again | Follows from the three rows above. A return to an earlier profile (7.2) writes that profile's job again with another run; it never gives a job a run it had. |
| "no claim reads the run's rows meanwhile or afterwards" (the comment at `E1:IndexCheckpoints.scala:191-195`) | With U7 a claim does read rows of an ended run: the **decisions** of the run that its job continues (U7.R30), and those of the published chain's runs, most of which have ended. E1's statement selects `k.stage='Embedding'` only (`:213`) and deletes the references that name those parts; it removes no decision and no reference to a decision. No claim reads an embedding part of an ended run (this requirement). So the condition holds for everything the removal acts on. The comment's "rows" is to read "embedding parts" (U7.R27). |
| references to decisions stay | The chain and the continued runs read them: a decision is never removed while its job exists, whatever profile its job has and whether its run has ended. A reference of a new job's run to a decision of an ended run of another profile is a reference of stage `Annotation`: E1's condition "no reference of a run that has not ended names it" is over references to the part selected, which is of stage `Embedding` (`:215-219`), and is not met by it. |

The parts of the jobs that U7.R4 ends, and of those `Failed` at their head, become removable by the first clause
**[X** `retarget.out`**]**. A job of another space that completes loses its parts by E1's removal after its switch,
as every job does.

### 4.8 Each situation

| The session | The start (U7.R4, U7.R5) | Its job under the deployment's profile |
|---|---|---|
| published at its head, its job `Complete` | a job queued, bulk | every window expected; every decision taken; publishes a root (5.1) |
| published at its head, a later run of its job unfinished or `Failed` (an owner's retry, a rebuild's member) | the job ended, or its run closed; a job queued, in the unfinished one's place or as bulk work from now; it continues that run | every window expected: the published decisions, also where that later run holds a decision of its own for the same input. What the retry or the rebuild had decided is not taken (4.6) |
| head ahead of its publication, its head's job unfinished | the job ended; a job queued in its place in the order; it continues the ended run | of a revision that continues the published one: the windows of published content expected, the published last window among them when the head added nothing to it; for the others the ended run's decisions where they fit the published ones before them (4.6), then what the content key finds, then the annotation model; of another epoch: no window expected |
| head ahead, its head's job `Failed` | the failure carried; the carried job continues the failed run | none runs until its owner retries; then as the row above |
| never published, its job unfinished | the job ended; a job queued in its place; it continues the ended run | no earlier publication: the ended run's decisions, then what the content key finds, then the annotation model |
| never published, its job `Failed` | the failure carried; the carried job continues the failed run | none runs until its owner retries; then as the row above |
| its head moves during the change | nothing at the start; the ingest's rules later (4.1) | the new head's job continues no run: the published decisions for its expected windows, and by content key what the session's jobs of the earlier profile had decided |
| published under a still earlier space of the same annotation identity | as "published at its head" | its earlier publication is that generation; the chain is that lineage's |
| published under another annotation identity, by an owner who switched "without backfill" and is retargeted | no job: its head has none under the earlier target, or a `Complete` one from before the rebuild under the other identity (U7.R5) | none; a later revision's job is ordinary and decides every window with the annotation model, as it would have without the change |
| of an owner of another annotation identity | nothing (U7.R1) | none |
| of an owner whose indexing is off, or who is disabled | as for any owner | no claim asks such an owner (`Database.scala:458-463`); the job waits |
| being purged | the purge takes effect before the start's statement or after it (U7.R3); a tombstone is not written | a claim under way ends stale (`Database.scala:529-530`) and the purge deletes the jobs (`Auth.scala:526`) |
| a member of a rebuild that had not reached it | the member's job ended; a job queued in its place, no member | takes the published decisions; the rebuild reports the member superseded (U7.R6) |

**[X** `retarget.out`**]** shows the first two columns for each row but the two of owners that no claim asks and
the one of a head that moves; **[X** `unpublished.out`**]** shows the third for the rows of unfinished and failed
jobs.

### 4.9 What the rule cannot match

**[C]** Until November 2026 a profile's id also held the transport of its models ("model identity v1"). Jobs of
such a profile were moved to the profile id of today in two steps:

- From 2026-11-05 (`3a13e3468`) a command of the server relocated an approved v1 profile: it rewrote the profile id
  in seven columns, `ch_jobs.profile` and `ch_generations.profile` among them, and wrote for each job's run a row
  of `ch_checkpoint_namespaces` with the v1 profile id, because **the input hashes of the run's decisions were not
  rewritten: they hold the v1 profile id** (`ModelIdentityMigration.scala:29-33`, `:65-67` and
  `IndexCheckpoints.scala:12-15` at that commit).
- The retirement of model identity v1 (`docs/drafts/20261118-1100-legacy-data-retirement.md`, 2.2) re-keyed every
  remaining v1 profile of the current policy the same way (its step 4) and deleted every namespace row and the v1
  registry rows (its step 6; `c4f319c4d`). A start refuses while those tables hold a row
  (`PostgresLifecycle.scala:43-49`, `:126`), so a database that runs today's release has been through it.

That document reports a read-only check of the team's database of 2026-11-18: one relocation row, 3,014 namespace
rows, and 53 sources still published on profiles of the v1 space, 41 of them in the current format (its section 1,
row C-I, and its "Review decisions").

So for a decision that a run accepted while its job had a v1 profile id, `K(j, q, x)` computed with the job's
profile of today does not equal the stored hash, and no stored row names the profile id that would. Such a
decision has no content key: no v1 profile was executable once migration 027 (2026-11-21) wrote content keys
**[I]**. U7.R10 does not match it, and a session whose published generation was built from one fails
`annotation-decision-unmatched` at the first window that such a version governs: for a root of that time, at
window 0.

- The affected sessions are among the 3,627 that rest on a decision without a content key **[M 07]**, and at most
  about 2,650 of them, 21 % of the published sessions **[I]**. The derivation: that document counts 2,610 published
  sources in the current format on 2026-11-18 and 41 that it relocates by SQL (its 2.4 and 2.5; it does not say
  whether the 41 are among the 2,610, so the bound adds them); every session published since then was annotated
  under a profile id of today; and a session of that time is affected only while a run of its published lineage
  is still of that time. A decision without a content key that a run
  accepted under a profile id of today, before migration 027, matches.
- **How many are affected is not known.** No stored row dates a job, a run or a decision or says which profile id a
  hash holds, and a hash cannot be tested without the window's input, which is the session's text. The count needs
  the server's code over the archive (O1).
- This is where decision 7 does not fit the code. Its proposal, "the input hash recomputed for the earlier run,
  which holds no key that the new job cannot derive", holds for every run whose job still has the profile id its
  hashes were made with. It does not hold for runs of jobs that were relocated from model identity v1.

The rule stays exact with more than one candidate for the profile id in `K`: a hash that equals the stored one
proves the input whatever the candidate was (4.3, point 1). So if the v1 profile ids are known from outside the
database, the rule can try them. Whether they are known is asked of the owner when the count exists (O1; 15.1).

A later run of such a session that decided its windows again under a profile id of today and did not publish, a
failed retry or the job that the start replaces, does not help it. A decision of a run that the job continues is
never taken for a window of published content (U7.R11): the job fails **[X** `unpublished.out`, source `v1`**]**.

### 4.10 The class of a job at a reseed

**U7.R15.** The class that the reseed of the claim order gives a job (`ClaimOrderSeed.bulkSql`,
`ClaimOrderSeed.scala:11-13`: bulk when the job is a member of its owner's current rebuild, or was retried) gains a
third case: the job's source has an earlier publication (2.2). Without it a reseed during a change files every job
that embeds again as fresh work, and new sessions lose their precedence. A job that U7.R5 queued as fresh work for
a published session becomes bulk at a reseed; `docs/operations.md` says so.

## 5. The publication and what it replaces

### 5.1 The new generation is whole

**U7.R16.** A generation is an incremental parent only of a job of its own profile: `p.profile=?` in
`publicationParent` stays (`Database.scala:726-737`, the clause at `:729`). So a job of another space has no
parent, and **[C]**:

- it counts and indexes its windows from the source's start (`Models.scala:527-537`, `:579-580`);
- it stages a root: a generation that is its own lineage, whose segments hold only its own rows
  (`PassageStorage.scala:78-85`);
- it writes every piece under its own run's ids with a vector that this run embedded, validated to the configured
  dimensions (`Models.scala:383-388`, `:502-519`; `IndexCheckpoints.scala:183-184`);
- it reads no piece of the earlier generation: the only read of a parent's pieces and their vectors is for a
  publication with a cut (`Models.scala:487-501`; `E2:PassageStorage.scala:346-352`).

So no generation holds vectors of two spaces, and no search row of a generation has another profile than its
generation's (`E2:PassageStorage.scala:367-368`).

### 5.2 The switch, the retirement, and a reader of an earlier view

**U7.R17.** U7 adds no statement to the switch or to the retirement. For a job of another space they are the
root's **[C]**:

1. Staged: the passages, the chunks with their vectors, then the search rows (`Database.scala:702-717`). Each new
   search row gets its word list by migration 036's trigger. A search reaches a piece only through its source's
   published generation (`GenerationRows.scala:38-50`; `Search.scala:331`), so no read serves a staged row.
2. The switch, one transaction (`Database.scala:857-890`): the replaced generation is queued for the retirement of
   its search rows (`:877-879`), and with it its lineage (`PassageStorage.scala:126`); `ch_sources.published` moves
   to the new generation (`:882`); the job is `Complete` (`:884`). From its commit every search of the session reads
   the new generation, and the reader's refusal no longer counts the session as pending (U7.R19).
3. The retirement, after the switch, in units of 1,250 chunks (`Database.scala:895-899`; `Models.scala:591-594`;
   `E2:PassageStorage.scala:382-392`, `:435-452`): for every generation of the replaced lineage the search rows are
   deleted and the chunks' vectors set to NULL; the word lists go with their search rows (2.4); the lineage's tag
   rows are deleted. What an attempt leaves, the maintenance pass completes.

What a replaced generation keeps: its row, its passages and spans, and its chunks with their text
(`ch_chunks.value`, `.document`). What it loses: its search rows, their word lists, its vectors.

*A reader of an earlier view* (a revision and generation that a hit or a link named) reads the generation's
passages, spans and chunks by the generation's id. Before the switch, between the switch and the retirement, and
after it, those reads answer the same: E2 changes no row they read **[V 4]**. A search never answers from a
replaced generation, before or after its retirement (point 1).

*The retirements that a change queues are right without E2.R18's guard.* **[I from C]** The switch queues the
generation that the source published until this transaction, and that generation's lineage. After the switch:

- the source publishes a root, which holds only its own rows (U7.R16), so it holds no chunk of the replaced lineage
  through a segment;
- no other source publishes a generation of the replaced lineage, or holds one of its chunks: every generation of
  a lineage is staged for the session of the job that continues it, whose parent is that session's published
  generation (`PassageStorage.scala:80`, `:91`; `Database.scala:727-734`), and a generation is published by the
  switch of a job of its own session only (`Database.scala:882`).

So when a unit of the retirement runs, no published generation holds a chunk it selects, and E2.R18 finds nothing
to pass over. The cases that would show a retirement queued wrongly are those of U7.R16 and U7.R17 in section 10:
after a change's switch and its retirement have run to their end, every chunk that the published generation holds
has its vector and its search row, both retirement queues are empty, and the pass has logged no warning of
E2.R18. A build in which a job of another space continued the earlier generation would fail the first of them:
the switch would be an incremental one, the earlier lineage would stay served, and its pieces would keep vectors
of the earlier space.

### 5.3 A later revision

**U7.R18.** Nothing is added for it; the existing rules give this **[C]**. After the switch the session is
published under the deployment's profile as a root with a cut. The job of an appended revision is a job of its
publication's own profile (U7.R11): it has that generation as its parent (`Database.scala:726-737`) and indexes
from the parent's last window (`Models.scala:579-580`):

- that window is decided again. Where the append left its input as it was, the decision that the generation holds
  is taken by its content key (U7.R11, step 4): a row that the job of the change wrote itself, under the claim's
  profile; or the row of the earlier profile that the job of the change took by reference, under that profile's
  content key, verified by U7.R10. Where that row has no content key (a decision accepted before migration 027),
  the annotation model decides the window again, as it does today at the first append to such a session. Where
  the append changed the input, the annotation model decides, as for any append;
- the windows after it are new;
- the publication is version 1 of the new lineage and replaces only ranges of the root's rows
  (`PassageStorage.scala:136-173`).

A job of that profile whose publication has no parent (`indexing.incrementalPublication` off, another metadata
horizon, a generation without a cut) indexes every window again, as today, and takes each the same way: by
content key where the decision behind the window has one, from the annotation model where it has none.

## 6. Search during the change, for each reader

### 6.1 Today's refusal and its cost

**[C]** A semantic or hybrid search, scoped or not, and an archive search with a text operand in such a mode, call
`IndexProfiles.semantic` before they rank (`Search.scala:412-413`; `ArchiveIndex.scala:501-502`). It refuses
`unauthorized` a reader that is not an enabled user; it verifies the reader's own target when the reader's indexing
is on (`IndexProfiles.scala:83-89`); it requires the configured space to be registered (`:90-91`); and it refuses
`unavailable`, "visible publications or owner targets have an unknown or incompatible embedding profile", when
one source that the index shows the reader has an owner whose target, or a published generation whose profile, is
not a registered profile of the configured space (`:92-95`). The refusal is of the reader's whole view, also for a
search under a scope (`Search.scala:81-83`).

The third check is one statement with `LIMIT 1`. While nothing is incompatible it reads every source the reader
sees; once something is, it stops at the first. On rows of the team's counts (12,352 sources, one reader who sees
all) it took a median of 71 ms over seven runs (67 to 195 ms) in the first state and 3 to 4 ms in the second **[X**
`production-size.out`**]**. Its cost on the team's database was not measured.

### 6.2 The predicate

**U7.R19.** The third check is replaced by one statement over the sources that the index shows the reader
(`Database.scala:272-275`: the reader's own and those of owners it shares a group with, of enabled owners whose
indexing is on, no tombstone). It answers four values:

- `unknown`: a source's owner has no target, or a target that is no registered profile of an executable policy; or a
  source is published by a generation whose profile is no such profile.
- `embedded`: the sources published by a generation of a profile of the deployment's space.
- `pending`: the sources published by a generation of a registered profile of another space, whose owner's target
  is the deployment's profile, and whose head revision has a job of that profile that is `Queued` or `Running`.
- `waiting`: the sources published by a generation of a registered profile of another space that are not pending.

The read is refused `unavailable` when `unknown` holds, with today's text, and when `pending` is above 0, with the
text of U7.R22; where both hold, with today's text (B9). The first two checks of 6.1 and the check of the configured space stay as they are. The
statement in reference form is `refusal.sql`.

The predicate is of the reader's whole view, for a search under a scope of sessions and for one without, as
today's is: Q421 names "the reader's visible sessions".

A job that is held, deferred to the large lane, or `Running` is `Queued` or `Running`: its session is pending. A
session never published is in none of the three counts, as it is in none of today's check.

On the same rows, over seven runs each, the statement took a median of 53 ms before a change (52 to 87 ms), 78 ms
at its beginning with every session pending (62 to 308 ms) and 63 ms half way (61 to 72 ms), for the reader who
sees all; 34 ms for a reader who sees none **[X** `production-size.out`**]**. It reads every source the reader
sees in every state, as today's check does while nothing is incompatible; during a change it costs what today's
check costs before one.

### 6.3 Who is not refused, and why an answer is not partial

**U7.R20.** A reader is not refused for a source that is `waiting`, or for an owner whose target is a registered
profile of another space. A waiting source is in no semantic leg (U7.R21). Every leg that reads words keeps the
reach it has today, and U7 changes none of them **[C]**:

| Route | Mode | A waiting session |
|---|---|---|
| the search (the dashboard's search, the MCP tool `search_sessions`, the command-line client) | lexical | found by its words: the mode reads the word lists of every profile (`Search.scala:338-340`) |
| | semantic | not found |
| | hybrid | not found, also not by its words: the text leg reads only word lists of a profile of the configured space (`Search.scala:360`), because the hybrid ranking gives every candidate a distance to the query's vector (`Search.scala:357-364`; `CandidateSql.scala:23-28`) |
| the archive search (an expression with a text operand) | Lexical | found: the operand is matched against the HEAD's text, with no condition on a profile (`ArchiveIndex.scala:362-372`) |
| | Semantic | no member of a text operand: membership is the ANN leg alone (`:384-396`, `:398-404`) |
| | Hybrid | a member of a text operand by a word match, of a piece of its published generation or of a metadata value of its HEAD ("No window and no profile: a list has no vector", `:373-383`), and not by the ANN leg. An operand's membership is the word match **or** the ANN match (`:398-404`; `CONTRACT.md:290-299`) |

The first version of this section said that a waiting session is in no hybrid answer. That is true of the search
and false of the archive search, whose Hybrid mode finds it by its words. The correction file of the first review
names "the lexical leg of MCP hybrid" as finding it too; the code does not: the MCP tool searches through the
search's statement (`Mcp.scala:76`, `:192`), whose text leg has the condition on the profile. O6 names the change
that would make it so.

The waiting sources are:

- a session whose job under the deployment's profile is `Failed`: by `annotation-decision-unmatched`, by a failure
  that U7.R5 carried, or by any other code;
- a session whose head has no job under the deployment's profile: of an owner of another annotation identity; or
  published under another annotation identity by an owner who switched "without backfill" (4.8).

Not in the reader's view at all, today and after U7: a session of an owner whose indexing is off or who is
disabled, and a tombstone (`Database.scala:272-275`).

*What a negated text operand does with a waiting session.* An archive expression can negate a text operand; the
search has no operand of its own to negate.

| Mode of the archive search | `NOT operand`, for a waiting session |
|---|---|
| Lexical | exact: the operand is matched against the session's text as for every session |
| Semantic | holds, whatever the session says: it is in no ANN leg. It is as for a session that was never indexed |
| Hybrid | holds exactly when no piece's word list and no metadata value of the HEAD has the operand's words. The word part of the negation is exact. The semantic part is missing: a waiting session that only the ANN leg would have found passes the negation |

*Why.* The coordinator's decision of section 1, which the owner has confirmed (Q445; O6). Each of these sessions is
embedded again only after a person acts: its owner retries or rebuilds, or an operator does. Today each of them
refuses every reader who sees it until then (2.3).

*Why an answer is not partial.* A semantic leg's promise is over the pieces of the reader's corpus that are in the
configured space: "every session of the corpus with a piece in the configured space is found and counted"
(`Search.scala:75-78`), and U7.R21 keeps every leg to those pieces. A waiting session has no piece in the
configured space. The refusal is for the other case: a session that the change is working on, whose absence would
end by itself.

*What a waiting session was before the change.* The first version compared every waiting session with "a session
… whose indexing failed or has not run". That holds for a session that was never published and for one of an owner
of another annotation identity: the semantic legs do not hold them today either. It does not hold for a session
that is **published** and whose job is carried as failed (U7.R5, the last row) or fails
`annotation-decision-unmatched` (4.9). Today the semantic legs serve such a session from its published generation,
whatever the state of its head's job (`IndexProfiles.scala:92-95` looks at the publication's profile and the
owner's target, not at a job). After the change they do not, until its owner acts, and no reader is refused for
it. On the team's database 8 published sessions have a failed job of their owner's target at a head ahead of
their publication, and none has one at a published head **[M 24]**; the sessions of 4.9 are not counted, and
with them the waiting sessions may be a large share of the archive (O6; the command of the unit of 15.1 counts
them).

*What it gives up, stated plainly.*

- After a change a reader's semantic answers, and the answers of the search's hybrid mode, do not hold the waiting
  sessions it can see, and nothing in a search result says so. The count is in the progress read (U7.R23); a field
  in the search result is O4.
- In an archive expression a negated operand holds for every waiting session in the Semantic mode, and for every
  waiting session without the operand's words in the Hybrid mode (the table above). Sessions are then included
  that an archive embedded in full would exclude. That is the wrong inclusion which the design gives as the reason
  for refusing instead of answering in part (design 4.4, decision D2; O6).
- A failure that fails many jobs (the embedding service refusing during the change, with five attempts spent)
  leaves many sessions waiting and their readers unrefused. The start's line, the jobs' states and the progress
  read show it; an operator's "Retry failed" queues them again.

### 6.4 What is guaranteed about vectors of another space

**U7.R21.** No row of another embedding space is returned, ranked or counted by a semantic leg. Every statement
that orders by a distance to the query's vector keeps both of its restrictions: the row's vector has the
configured dimensions, and the row's profile is a registered profile of the configured space
(`IndexProfiles.compatibleSql`, `IndexProfiles.scala:97-99`). They are **[C]**: the search through the vector
index (`Search.scala:348`) and the exact ranking of a scope or of a small visible set (`Search.scala:351`,
`:370-371`), the count of a leg's visible set (`:372-375`), the hybrid text leg (`:360`), and the archive search's
legs and their count (`ArchiveIndex.scala:347`, `:390`, `:393`). U7 changes none of them. They are what makes
U7.R20 safe: a waiting session's pieces are in no window, no ranking and no count, also where both spaces have the
same dimensions.

*What is not guaranteed: that no vector of another space is compared.* The first version of this requirement
claimed it, and it is false for a leg through the vector index where two spaces have the same dimensions. Today's
index is one for each number of dimensions: its predicate is `vector_dims(embedding)=<d>`
(`PostgresLifecycle.scala:146`), so it holds the rows of every space of that dimension. The scan orders the
entries of all of them by their distance to the query's vector, and the restriction to the configured space is a
filter on the rows that the scan produces: an entry of another space is compared, its row is read, and then it is
rejected. The first review showed it on two rows (`Rows Removed by Filter: 1`). **[X**
`index-for-each-space.out`, part 4**]** shows it on 110,000 rows without structure: 12,203 rows read and rejected
for 1,000 returned. An exact leg, of a scope or of a small visible set,
applies both restrictions before it computes a distance and compares no foreign vector (`Search.scala:351`,
`:370-371`; `ArchiveIndex.scala:393`).

*What a visited entry costs.* Each rejected entry spends the scan's budget (`SemanticLeg.scala:7-9`): 200,000
entries in the first pass (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:91`),
1,000,000 in the second (`SemanticLeg.scala:14-18`). While rows of the earlier space remain in the index, a leg
can come back short: replaced generations not yet retired, entries not yet vacuumed, and the pieces of waiting
sessions for as long as they wait. A short leg is run again under the larger budget or exactly, and fails
`unavailable` if it is still short (`SemanticLeg.scala:50-62`). So a leg is completed or refused, never partial. A
search under a scope ranks the scope's pieces exactly and is not affected (`Search.scala:430-433`). With other
dimensions the rows of the earlier space are in another index and are not visited. How often a leg is short after
a change of equal dimensions was not measured. 6.7 evaluates one index for each space, with which a leg through
the index would visit no entry of another space.

### 6.5 The refusal on each wire

**U7.R22.** The refusal of pending sessions is the code `unavailable` with the detail

```
semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: <embedded> of <embedded+pending> sessions that you can read are embedded; word search is not affected
```

built by one function of the two numbers of U7.R19, beside `Application.embeddingHeld`
(`U6:Application.scala:136-140`). The two numbers are the progress: how many of the sessions that the change will
embed for this reader, or has embedded, are done.

Every wire carries a failure as its code and its detail, and shows both **[C]**:

| Wire | Carries | Shown |
|---|---|---|
| the dashboard's WebSocket and HTTP API | `Result.Error { failure: Failure { code, message } }` (`models/chronicle.baboon:112`, `:189`) | the message (`web/src/Search.tsx:64`) |
| the MCP tool `search_sessions` and the others that search | a tool error with `failure.code` and `failure.message` (`Mcp.scala:220-223`; `McpText.scala:86-90`) | both |
| the archive search | the same failure through the same wires (`ArchiveIndex.scala:501-502`) | both |
| the command-line client | the server's code and message after its own text (`cli/src/errors.ts:54-64`) | one line |

So `chronicle/models` does not change, and no client changes. No client falls back to the lexical mode on this
refusal: the command-line client falls back only on `model-transport`, `model-timeout` and `model-http`, and only
when no mode was chosen (`cli/src/errors.ts:14-19`; `cli/src/main.ts:82`). The owner has decided that it shall
fall back during a hold and during a change (Q444; O11): that is a unit of its own, whose starting point is 15.2,
and no part of U7.

A search embeds its query before the store is asked, as today. So during a hold (2.4) the query's embedding is
refused first, with U6's text, and U7.R22's text is answered when the embedding succeeded.

### 6.6 What the dashboard needs from the server

**U7.R23.** `SearchIndex` gains one read for a reader: the three counts `embedded`, `pending` and `waiting` of
U7.R19, by the statement of U7.R19, with the authority of a search (`unauthorized` for a reader that is not an
enabled user). Its cost is that statement's (6.2). No operation of `chronicle/models` exposes it in U7.

The views are another unit's. When that unit adds its operation, the model gains one data type of three integer
fields and the operation's result that holds it, in place in version 1.9.0, as the model gained `SearchScope`
(`9d4cf5edd`; `CONTRACT.md:273`). What U6 gives the same views is the ledger of adoptions and the binding's state
(2.4). With those and this read a view can say which model the index was opened under, that a change is in
progress, how far it is for the signed-in reader, and how many sessions wait for a person. The record of U7.R8
adds when the last change began and with how many sessions.

### 6.7 One vector index for each embedding space: evaluated

The first review asked what today's index does at a change between two spaces of the same dimensions, and the
coordinator asked for an evaluation of one index for each space against it. Two layouts:

- **D, today's:** one index for each number of dimensions, `ch_search_hnsw_d<d> … WHERE vector_dims(embedding)=<d>`
  (`PostgresLifecycle.scala:146`).
- **S:** one index for each profile, which is one for each embedding space of an annotation identity: the same
  expression, `WHERE profile='<the profile's id>'`. A search row has a plain column `profile` and none for the
  space (`migrations/002.sql:3-11`). A predicate that named the space would need a new column, and filling it on
  5.9 million rows would write every row again into every index. Two profiles of one space, which are two
  annotation identities, have two indexes under S.

**[X** `index-for-each-space.out`, `index-for-each-space-end.out`**]** compare them on two tables with the same
rows: 100,000 rows of an earlier profile and 10,000 of a new one, all of 768 components. The vectors are uniform
random numbers. They have no structure, so a query of one "space" is as near to the rows of the other as to its
own: the worst case for a shared graph, and no prediction for two real models. The host was shared and loaded.

| | D: one index for each dimension | S: one index for each profile |
|---|---|---|
| What the adopting start creates, for other dimensions | the index of the new dimensions. Its predicate reads every stored vector, out of line: 401,429 pages for 100,000 rows **[X]**; the team's table has 30.8 GiB of them **[M 02]**. Under `ShareLock` to the end of the start's transaction; C8 refuses above a bound | the index of the new profile. Its predicate reads the heap only: 1,429 pages for the same rows **[X]**; the team's heap is 3.9 GiB **[M 02]**. Under the same lock; the rule of C8 stays, with its bound over the heap |
| …for the same dimensions | nothing: the index exists | the index of the new profile, as above |
| What the insertions of a change meet, same dimensions | the graph that holds every entry of the earlier space: 10,000 insertions into a graph of 100,000 took 52.3 s **[X]** | a graph of their own, empty at first: 32.6 s for the same rows **[X]** |
| …other dimensions | a graph of their own | a graph of their own |
| A leg through the index, same dimensions, during the change and after it | visits entries of both spaces: for 1,000 rows returned, 12,203 rows read and rejected, 106,706 pages, 159 ms **[X]**. The pieces of waiting sessions stay in the graph for as long as they wait (C6). Short legs: 6.4 | visits entries of its own profile only: none rejected, 17,893 pages, 30 ms **[X]**. No vector of another space is compared by a leg through the index |
| The end of a change, same dimensions | every retired row leaves a dead entry in the graph that serves; a vacuum takes them out and repairs the graph around them. One vacuum, run once on a loaded host, took 5 min 45 s for 10,000 dead entries in a graph of 110,000 **[X]**; with all 100,000 earlier rows deleted at once it had not finished after 26 minutes and was cancelled (observed in this round; that output is not kept). These are single observations and no rate. The table's setting makes it eligible for autovacuum once 100,000 of its rows are dead (`migrations/026_staged_generations.sql:21-28`); how often a vacuum then runs during a change, and what one costs on a graph of the team's size, was not measured | the index of the earlier profile is dropped when no return is intended: 58 ms **[X]**; the vacuum then has nothing of it to clean (one run after the same deletion: 40 ms **[X]**). While it is kept, a vacuum cleans it as well |
| …other dimensions | the index of the earlier dimensions is dropped (3.5) | the index of the earlier profile is dropped |
| What a distance statement needs for the planner to take the index | the dimension as a literal in its text, which it has (`Search.scala:348`; `ArchiveIndex.scala:390`); the profile is a filter (`IndexProfiles.compatibleSql`) | the profile as a **literal** in its text: through `compatibleSql`'s sub-select alone the planner cannot prove the index's predicate, and with a parameter only a custom plan can **[X**, 4d, 4e**]**. And **no test of the dimension** in a leg through the profile's index: with `vector_dims(embedding)=<d>` beside the profile the planner left the index for a sequential scan and a sort **[X**, 4c**]**; the index's expression casts to `halfvec(<d>)`, so no entry of another dimension can be in it. One leg for each registered profile of the configured space, merged by distance, where today one leg serves them all; so the statement's text depends on the registry |
| Which statements change | none | the two legs through the index (`Search.scala:348`, `ArchiveIndex.scala:390`) with their plan tests. The shared `CandidateSql` does not change: `annDistance` is the same expression. The exact legs and the counts keep their text. The MCP tool has no statement of its own: it searches through the search's |
| Going back (7.2) | sessions that were not replaced are served at once: their rows are in the index of their dimension | the same while the index of the earlier profile exists; once it is dropped, a return needs it built again over the rows that were not replaced (a build: 23 s for 100,000 rows **[X]**, not measured at the team's size) |
| The existing index `ch_search_hnsw_d768` | stays | it holds every row of 768 dimensions whatever its profile, so the rows of a new profile of 768 dimensions would be inserted into it as well as into their own index. For a change to other dimensions nothing is needed: it serves the earlier rows as today and is dropped afterwards. Before a change to another space of 768 dimensions it is dropped, and a return is then not free, or it is replaced by the earlier profile's own index, built concurrently over 5.9 million rows |

*What the comparison says.* For a change to other dimensions the two differ in what the creation of the new index
reads, and in nothing that a search or a job sees. For a change between spaces of the same dimensions every row
points the same way, on one run each over rows without structure: what the insertions meet, what a leg visits, what
the end costs, and that "no vector of another space is compared" is then true of the legs through the index. Such
changes are to be expected: the manifest's revision is part of the space, and a new revision of the serving stack is
another space of the same dimensions (7.3). S costs a change of the text of the two legs through the index, one leg
for each registered profile of a space, and a decision about the existing index that sets a free return against a
build of the whole index. It is cheapest to introduce with the first change, if that change is to other dimensions:
the only index of a dimension that then ever exists is today's, which is dropped after that change, and no index is
converted.

*What this document builds.* D, as it is today: U7.R7 and U7.R21 are stated over it, and 6.4 says what it does not
guarantee. S is better in part and costs a change of the search statements beyond what the rulings of this round
ask, so it was not chosen here; both were put with these costs, and the coordinator decided that D stays (O7).
If S is built later, these places change and nothing else:

- U7.R7: the index is `ch_search_hnsw_p<the first 32 hexadecimal digits of the deployment's profile's id>`, with the
  predicate `profile='<the deployment's profile's id>'`. The start creates it unless a valid index of that name
  exists, **or a valid index `ch_search_hnsw_d<d>` of the configured dimensions exists**: with that one present a
  new index would take every row twice, so the profile is served through it as today. The refusal's rule and
  texts stay, with `bytes` the heap's (`pg_relation_size`), and the build command carries the new predicate.
- U7.R21: a leg through the index has one branch for each registered profile of the configured space, read in the
  search's transaction; the branch of a profile that has an index of its own carries the profile as a literal and
  no test of the dimension, and the branch of a profile without one keeps today's text. Which profiles have an
  index of their own is read from `pg_index` at the start of the process. The guarantee gains: a leg through a
  profile's own index compares no vector of another space.
- U7.R29: `StoredVector` gives the index's name and definition for a profile, and the predicate that a leg
  carries.
- `docs/operations.md` (U7.R28): before a change to a space with the dimensions of an index
  `ch_search_hnsw_d<d>`, that index is dropped or replaced; when the earlier profile's index may be dropped, and
  what a return costs afterwards.

## 7. A change during a change, and going back

Nothing in sections 3 to 6 is of a first change. The start decides on stored rows (U7.R1, U7.R2), a job's earlier
publication is whatever its source publishes (2.2), the matching rule follows references (U7.R10, way (b)), and
the run that a job continues can itself continue one (U7.R30).

**U7.R24.** The requirements U7.R1 to U7.R23, U7.R30 and U7.R31 hold for any sequence of adopted spaces. The cases
of 7.1 and 7.2 are part of the suites (section 10).

### 7.1 The service reports a third manifest while the archive is embedded again

**[C, I]** The running process holds (2.4): its lanes begin no claim; an embedding request of a job in flight fails
`model-identity` and the attempt is charged, at most one a lane; a job on its last attempt becomes `Failed`
(`U6:Models.scala:816`; U6's design note, section 3). The next start adopts the third manifest, and with spaces 1,
2 and 3 in the order of their adoption:

| At that start | What U7 does |
|---|---|
| a session still published under space 1, its job under profile 2 unfinished | the job is ended and loses its run; a job under profile 3 takes its place in the order (U7.R4, U7.R5). Its earlier publication is the generation of space 1. Its run continues the run of the job under profile 2 (U7.R30), which continues the run of the job under profile 1 if the first change had found that one unfinished or failed. What the second job had taken it holds as references, and they are followed to the decisions they name; what it had not reached, the first run still holds, two links back **[X** `unpublished.out`, "a third space"**]**. |
| a session published under space 2 | its job under profile 2 is `Complete`: a job under profile 3 is queued, bulk. Its earlier publication is the root of space 2, whose run holds references; each is followed to the decision it names, which is verified for the run that holds it (U7.R10, way (b)) **[X** `decisions.out`, last part**]**. Its publication replaces the root of space 2: that generation keeps its text and loses its vectors, as the generation of space 1 did. |
| a session whose job under profile 2 had failed | the failure is carried to profile 3 with the run it continues (U7.R5, U7.R30), also a failure that the hold caused; where the head is published, the job is queued instead (U7.R5) |
| the chains of continued runs | one link longer for each change that finds the head's job unfinished or failed; a link is one row read by its primary key |
| a staged generation of a job under profile 2 | abandoned and deleted by the maintenance pass (U7.R6) |
| the embedding parts of the ended jobs' runs | removable (4.7) |
| the vector index of space 2's dimensions | stays; the index of space 3's is created or asked for (U7.R7) |

Each change leaves one more generation with its text for every session it embeds again (8.4).

### 7.2 The operator returns the service to the earlier manifest

**[I from C]** The manifest of before has the id it had, so its profile has the id it had
(`IndexProfiles.scala:30-31`). A process bound to the later manifest holds; its next start adopts the earlier one
(`Adoption.decide` on a saved manifest that differs:
`shared/model-http/src/main/scala/ponygirls/retrieval/EmbeddingService.scala`), and U7.R1 selects the owners again:

- **A session that the change had not yet replaced is not embedded again.** It is published under the earlier
  profile at its head: U7.R5 makes no job for it, its job under the later profile is ended, and its search rows
  and vectors were never touched. It is `embedded` from the start's commit.
- **A session that the change had replaced is embedded again, from its decisions**: its generation of the earlier
  space lost its search rows and its vectors when it was replaced (decision 6), and no code publishes a generation
  again. Its job under the earlier profile is written again with another run (U7.R5), takes the decisions through
  the later generation's references, and publishes a new root under the earlier profile.
- A session whose head moved on during the change gets the job of its head under the earlier profile.

*The runs at a return.* **[X** `unpublished.out`, "the return to P1"**]** The job of the earlier profile is the row
it was before the change, written again with another run (U7.R5). That run continues the run of the job under the
later profile, which continues the run that this same job had before the change. So the chain passes through one
job twice, by two runs, and ends: a link names a run, and every run named is older than the run that names it.
What the job had accepted before the change is three links back at most, and found by content key as well (U7.R11,
step 4), being of its own profile.

So going back is free before any session was replaced, costs a change again for exactly the sessions that were, and
is a whole change again once the change had finished. **[X** `retarget.out`, "the return to P1"**]** shows the
jobs. While a process only holds and has not been started again, nothing was replaced and the return costs nothing
(U6, design 4.3).

### 7.3 A declared identity: an edited value, and the order of a change

**[C]** A declared `embedding` block is its own manifest (`U6:EmbeddingIdentity.scala:24-25`). Its id hashes the
model, the revision, the dimensions, whether they are sent, and the two prefixes (`IndexProfiles.scala:10-11`). An
edit of any of them, a new revision string for the same weights included, is another space: the next start adopts
it, retargets every owner and queues every published session to be embedded again. No confirmation is asked
(decision 2).

*The precondition.* A process with a declared identity asks nothing of the embedding service and checks no answer
(`U6:EmbeddingIdentity.scala:123-126`). If its endpoint begins to answer with another model under the same name
and the same dimensions while it serves, it embeds each query with the new model and ranks that vector against the
stored vectors of the old one. The hits are ranked wrongly, and nothing is refused and nothing says so. This is so
today for a Chronicle with a declared identity, and by the coordinator's classification for every service that
declares its identity (not read here for the others). U7 takes away one refusal that would otherwise
cover part of it: once a second start has moved the owners' targets, today's check would refuse every reader who
sees their sessions (6.1), and U7.R19 and U7.R20 do not refuse for a target that is a registered profile of
another space. So for a declared identity the order of a change is a precondition, not a property of the server:

1. stop every process of the earlier declaration;
2. change the endpoint and the `embedding` block;
3. start.

`migrate`, or the start of a second process, beside a serving process of another declaration is not supported. A
reported identity needs no such order: its process holds (2.4), and what else it refuses is in 3.2. U7 builds no
fence for a declared identity (O9).

**U7.R25.** What the operator is told:

- `docs/operations.md`, under "Models", says that every value of a declared `embedding` block is part of the
  identity, that changing one embeds the archive again, and that restoring the value before sessions were replaced
  costs nothing (7.2). It states the precondition above with what goes wrong otherwise, and those of 3.2: the
  restart of every process, and the one-way step for the release.
- The start's lines: U6's line of the adoption with both manifests, and U7.R8's line with the number of sessions
  queued. They are logged when a start has succeeded; the first job is claimed after that.

Nothing warns before the start: the edit is in a file that only a start reads.

## 8. Cost and order on the team's database

### 8.1 For each session

For a job of another space at the published revision **[C]**:

| | What | Where |
|---|---|---|
| passes over the source | four with the default metadata horizon: the count of the windows, phase W, the publication's passages, the publication's pieces. Five with a finite horizon. Each reads the messages from the database. | `Models.scala:527-537`, `:558-581`, `:436-473`, `:474-523`; `ProblemsPublication.scala:29-35` |
| annotation requests | none | U7.R13 |
| embedding requests | one for each `indexing.embeddingBatchSize` pieces of a window, at most 16 | `Models.scala:375-388`; `Core.scala:84` |
| writes of phase W, each a transaction | for a window one reference (U7.R11), one embedding part a request (JSON text), one progress write | `Models.scala:236-237`, `:250-252`, `:575` |
| the publication | passages, spans, Context spans and chunks in batches; then the search rows, by parallel writers | `Database.scala:702-717` |
| for each piece | a row of `ch_chunks`; a row of `ch_search_chunks` with an insertion into the vector index, the text index and two B-trees; a row of `ch_search_words` with an insertion into its index | `PassageStorage.scala:251`, `:328`; migration 036 |
| the retirement, for each replaced piece | its search row and word list deleted, its chunk rewritten without its vector, 1,250 a transaction | `E2:PassageStorage.scala:39`, `:435-452` |
| after the switch | the job's embedding parts removed | **[V 3]** |

For the archive **[I from M 02]**: 5,937,951 pieces (estimate), so as many insertions into the vector index and at
least 371,122 embedding requests (pieces divided by 16; more, since a request does not cross a window). The
feasibility reading's "four source passes" is right for the default horizon.

### 8.2 The lanes, and what bounds the time of a whole change

**[C]** `indexing.annotationSessions` lanes claim (`ClaimOrder.scala:21-26`); lane 0 alone takes jobs of more than
100 windows, one at a time (4.1); `indexing.embeddingRequests` bounds the embedding requests under way
(`Core.scala:80`); a publication gate bounds the publications' transactions (`Database.scala:41-52`). The team's
values of these settings were not read.

**[I]** What bounds the elapsed time, in no measured order:

- the embedding service's rate. The design infers "a few GPU hours" for the texts alone;
- for each job the four passes and one committed transaction for each window, part and progress write;
- the search rows: each is an insertion into a vector index that grows from empty to 5.9 million entries;
- lane 0: every session of more than 100 windows, one after the other. How many there are was not read;
- new sessions, which the fresh lanes take first (4.1);
- a hold (7.1) and the back-offs of a failing service;
- the back-off after a failed job (added after the build plan, section 14, B2): a job that fails for a decision
  that cannot be matched (4.9: at most about 2,650 to 3,627 sessions on the team's database) makes its lane wait
  `FailureBackoff.production`, 2 s, before its next claim (`Models.scala`, the worker's loop): at most about two
  hours of waiting in all, spread over the lanes.

Until the last session that a reader can see is published, that reader's semantic and hybrid searches are refused
(U7.R19). On the team's database every reader sees most of the archive (two owners, **[M 06]**), so the refusal
lasts about as long as the change. **Nothing here estimates that time.**

### 8.3 The one measurement before a rollout

**U7.R26.** Before any rollout the building unit runs one change on a scratch archive and reports its rate.

- The archive: a scratch Chronicle with at least 300 published sessions, among them one of more than 1,000 windows,
  indexed under one embedding space. The annotation may be scripted: the measurement is of the change.
- Before the change, the vector index of the target dimensions is created and the search table is filled with as
  many rows of random vectors of those dimensions, under a profile that no reader sees, as the team's archive has
  pieces **[M 02]**. So the insertions are measured at the size the index has at the end of the real change.
- The change: the scratch server is started under the target space, with the team's `indexing` settings and against
  the embedding service that the rollout will use, and runs until `pending` is 0 for every reader.
- Reported: pieces published an hour over the whole run; the share of the time in phase W and in the publication,
  from the worker's lines (`Models.scala:567-568`, `:586-589`); the time of the session of more than 1,000 windows
  alone; the number of jobs that failed and their codes.

From it the rollout's plan states the expected length of the refusal: 5.94 million pieces divided by the rate, and
the largest session's own time.

### 8.4 Space

**[I]** from **[M 02]**, **[V 2.1]** and the sizes of a stored vector, 3,080 bytes at 768 components and 1,032 at
256 **[X** `stored-forms.out`**]**. A row of `ch_chunks` without its vector is about 4,739 bytes; a row of
`ch_search_chunks` without its vector about 3,197 bytes (707 of heap, 2,490 out of line).

| What a change of the whole archive writes | to 256 dimensions | to 768 dimensions |
|---|---:|---:|
| 5.94 million rows of `ch_chunks`: text, word vector, JSON | 26.2 GiB | 26.2 GiB |
| their vectors | 5.7 GiB | 17.0 GiB |
| 5.94 million rows of `ch_search_chunks` without vectors | 17.7 GiB | 17.7 GiB |
| their vectors | 5.7 GiB | 17.0 GiB |
| the vector index of the new rows (the present one is 9.8 GiB at 768) | about 4 GiB | about 10 GiB |
| the other indexes of the search table, at most what they are now | 3.4 GiB | 3.4 GiB |
| the word lists and their index (migration 036) | not measured | not measured |

- *At the peak.* A session's old and new rows exist together from its publication's first batch to the end of its
  retirement. The sum of the rows above that have a number is about 63 GiB at 256 dimensions. **It is a subtotal,
  not a bound of the growth.** It leaves out:
  - the word lists and their index: one list for each new search row, 5.94 million more, until the replaced rows'
    lists go with their rows. Their size was not measured;
  - the embedding parts. E1 removes a job's parts after its switch, and keeps those of the jobs under way and of
    every job that is `Failed` at its source's head, until its owner retries it or a start gives it another run.
    A part is JSON text: by the readings a part of up to 16 vectors of 768 components takes about 180 KB (108.0 GiB
    of `ch_index_checkpoints` over 639,068 parts **[I from M 02, M 04]**), so about a third of that at 256
    components. Today the jobs `Failed` at their source's head keep 7,334 parts, 1.32 GiB **[M 20]**; U7.R4 gives
    those of other profiles another run, so that E1 removes theirs. A change in which many jobs fail late, for
    instance while the embedding service refuses, keeps the parts of all of them;
  - with one index for each space where the dimensions are the same (O7), the index of the new space beside the
    earlier one, which today's shared index of one dimension holds as one.

  What the retirements free in time is to be set against it: each frees the replaced search rows (34.7 GiB in all,
  heap and out of line) and the replaced vectors in `ch_chunks` (17.0 GiB), and the space is used again only after
  a vacuum of the table.
- *After it.* Live data: `ch_chunks` holds 26.2 GiB more than before, the text of the replaced generations
  (decision 6), and 5.7 instead of 17.0 GiB of served vectors; the search table's rows take 23.4 GiB instead of
  34.7. The files do not shrink, and the index of the earlier dimensions keeps its 9.8 GiB until an operator drops
  it (3.5).
- *Every later change* adds the text again: about 26 GiB a change, kept so that every earlier view stays readable
  (D8). The alternative that the design names, a change that removes earlier views as an owner's rebuild does,
  would add nothing and would answer `indexed-view-retired` for every link to a view of before the change. It is
  decided (section 1) and stated here for its cost.

### 8.5 The order with the other walks of the archive

| Step | Why there |
|---|---|
| U7 is installed with the unchanged identity, with every process of an earlier release stopped; then the count of the sessions that a change will not embed again automatically is taken first, with the command of the unit of 15.1; performing a change waits for that unit, installing U7 does not. | No rolling upgrade across U7 (3.2). Until a second embedding space is registered this installation can be rolled back (U7.R31). The first start of U7 is the change if the profile it resolves selects an owner under U7.R1: where the model was changed under an earlier release, the count and the backup precede the retargeting, that is, the first start of U7 (3.2). |
| A backup of the database. | A start of U7 that retargets is a one-way step for the release: no process of an earlier release is started afterwards, and no undo is specified (3.2, O12). |
| The dashboard shows the progress of a change (its views' unit has landed), or the owner has waived that for this change. | Q421: "the refusal and the dashboard show the progress". U7 gives the read and no view (U7.R23). A precondition of performing a change, not of installing U7. |
| The word lists of migration 036 are built. | A start of any release from 036 on refuses without them (`PostgresLifecycle.scala:79-100`). During a change the trigger writes each new row's list, and a list goes with its search row. |
| E1's release runs until its pass has removed the existing embedding parts. | Independent of the change. It frees space in `ch_index_checkpoints` only, and its statements would otherwise compete with the change for the disk. |
| E2's script clears the vectors of the pieces that search no longer serves; `ch_chunks` is vacuumed. | It frees about 33 GiB inside `ch_chunks` **[V 2.1]**, which the change's 31.9 GiB of new rows at 256 dimensions can then use. Run during a change it only competes with the retirements. |
| The unit that stores a new space's vectors as 2-byte floats has landed. | The owner's answer Q439: with the first change (O5; U7.R29). A change performed before it writes 4-byte vectors, and the answer then needs the conversion that it excludes. |
| The measurement of U7.R26. | |
| The vector index of the new dimensions is built concurrently (U7.R7), while the process of the earlier identity serves. | A start refuses without it. |
| The start that adopts, and then the restart of every other process of the deployment. | U7.R1 to U7.R8; the preconditions of 3.2: no process of an earlier release runs. With a declared identity every process is stopped first (7.3). |
| After the change, when no return is intended: the index of the earlier dimensions is dropped. | 3.5. |

What each leaves for this unit: E1 the runs of U7.R4; E2 nothing, this unit relies on its retirement as it is
(5.2); the word lists nothing.

## 9. Ports, the memory model, ClickHouse, the stored form, texts

**U7.R27. Ports and stores.**

- `IndexCheckpoints`: the read of a decision (U7.R11), given the window's input and whether the window is of
  published content and expected (U7.R13), with its contract in the port's comment, in the place of the paragraph
  that says a decision is taken "of the claim's source and profile" (`IndexCheckpoints.scala:60-74`; `E1:`
  `:71-88`); a read of the job's earlier publication for U7.R13; the read of a run's accepted work is given the
  window's input for a decision (U7.R12). `IndexCheckpoints.key` takes the run, the profile, the binding and the
  digest as values, so that one function computes a claim's key and `K` of U7.R10. The comment on a run that has
  ended (`E1:IndexCheckpoints.scala:191-195`) says "embedding parts" where it says that no claim reads the run's
  rows (4.7). Where no profile of the claim's policy and descriptor is registered on another embedding space
  than the claim's, the read of a decision is the code of the release before U7, unchanged (U7.R11).
- The lifecycle: the retargeting writes the rows of U7.R30 and U7.R8, and a start tells the latest record.
- `FailureRecord.terminal` holds for `annotation-decision-unmatched`; the rule is stated once for every store
  (`FailureRecord.scala:5-7`, `:16-18`).
- `ArchiveLifecycle.start` (`ArchiveLifecycle.scala:115-119`): the comment says what a start does to owners of
  another space (U7.R1 to U7.R6).
- `SearchIndex.search`: the sentence "`unavailable` while a session of the corpus is published under, or its
  owner targets, a profile of another or an unknown embedding space" (`Search.scala:78-80`) becomes the rule of
  U7.R19 and U7.R20; the read of U7.R23 is added.
- The memory model implements the same rules, since the contract suites run on it: the lookup in the order of
  U7.R11 and the reference's check (`MemoryPublications.scala:40-66`), the runs that a run continues, the parent's
  rule, which already compares the profile (`:163-169`), the search's refusal (`MemorySearch.scala:83`) with the
  check of the reader's own target against the registry (B11), and the lifecycle's retargeting with its record.
- ClickHouse: left unbuilt, on purpose. That store has no publications
  (`storage/clickhouse/UnbuiltPorts.scala:13-17`), so no session there is published under another space and no
  job has an earlier publication; U6 gave it no ledger (U6's design note, section 4). A start of that store leaves
  owners of another space as they are today. `test.sh clickhouse` stays as it is.

**U7.R28. Texts.**

- `docs/operations.md`: a section "A change of the embedding model" with the order of 8.5, the command of U7.R7
  and the command that drops the index of the earlier dimensions, what a reader is answered during the change, the
  codes `embedding-space-superseded` and `annotation-decision-unmatched` with what an owner can do, the reseed's
  class (U7.R15), that a change under the claim order `source-id` gives new sessions no precedence (4.1), and the
  paragraphs of U7.R25. It states the preconditions of 3.2 and 7.3 and what a process of the earlier identity
  refuses until it is restarted; that a start beside a serving process can be ended by a deadlock and is then
  started again (3.2), in the paragraph that describes this for every start; the line of U7.R8 with the meaning
  of each number; and what a waiting session is in each mode of the search and of the archive search (6.3). The
  sentence of U6's section that owners "keep their earlier profile until they rebuild" is narrowed to owners of
  another annotation identity.
- In the same section, under a heading of their own, **the preconditions of performing a change of the embedding
  space on a deployment**. They are not preconditions of installing U7 with the unchanged identity. They apply to
  every start of U7 that retargets. **The first start of U7 is the change if the profile it resolves selects an
  owner under U7.R1.** That is so where an earlier release adopted a manifest and left the owners on their earlier
  profile, and equally where the embedding service reports another manifest for the first time at that start. A
  difference between the ledger's current manifest and an owner's target is neither necessary for it nor sufficient
  (a target of another policy or descriptor is not selected). Every precondition of performing a change applies to
  that start. Where the model was changed under an earlier release, the count and the backup precede the
  **retargeting**, that is, the first start of U7; they cannot precede the change of the model, which has happened.
  1. the count of the sessions that a change will not embed again automatically is taken first, with the command
     of the unit of 15.1; performing a change waits for that unit, installing U7 does not;
  2. a backup of the database, because a start of U7 that retargets is a one-way step for the release: after it
     no process of a release before U7 is started on the database, as a rollback, a stand-by or a second
     process, and there is no undo; with what happens otherwise, in the three points of 3.2, and the statement
     that tells whether a database has passed the step;
  3. the dashboard shows the progress of a change, which means that the unit of its views has landed, or the
     owner has waived that for this change (Q421: "the refusal and the dashboard show the progress");
  4. E2's script has cleared the vectors of the pieces that search no longer serves, and `ch_chunks` is vacuumed
     (8.5);
  5. the unit that stores a new space's vectors as 2-byte floats has landed (the owner's answer Q439; U7.R29);
  6. the measurement of U7.R26 and the expected length of the refusal that follows from it;
  7. **the first start of U7 on a database is made with every process of an earlier release stopped, and no
     process of an earlier release is started on that database afterwards** (3.2); every process of the
     deployment is restarted once the first has adopted; and a process with a declared identity is stopped
     before its endpoint changes (7.3).
- For a change between two spaces of the same dimensions: that the first pass of a semantic leg then goes
  through a graph that both spaces share, with what U7.R21 guarantees and what it does not (6.4), and
  `REINDEX INDEX CONCURRENTLY` of that index after the change (the coordinator's decision on O7: one index for
  each dimension stays). And that once new vectors are stored as 2-byte floats (precondition 5) the rows of the
  first new space are in an index of their own in any case, over the 2-byte column, also at the dimensions of
  the earlier space; two later spaces of equal dimensions, both stored so, share one again.
- `CONTRACT.md`: the search refusal's text and the two job errors.
- `README.md`: where it says that a rebuild is the way forward after a model change.

**U7.R31. The migration.** One file, with the next free number after 039, run by every start in its first
transaction after the migrations before it. DDL only, idempotent; an earlier release neither reads nor writes
what it makes. In reference form (`u7-tables.sql`):

```sql
CREATE TABLE IF NOT EXISTS ch_run_continuations(
  job_id uuid NOT NULL REFERENCES ch_jobs(id) ON DELETE CASCADE,
  run_id uuid NOT NULL,
  ended_job uuid NOT NULL,
  ended_run uuid NOT NULL,
  PRIMARY KEY(job_id,run_id),
  CHECK(run_id<>ended_run));
CREATE TABLE IF NOT EXISTS ch_embedding_space_changes(
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  changed_at timestamptz NOT NULL,
  profile text NOT NULL, embedding_space text NOT NULL,
  earlier_profiles integer NOT NULL, owners integer NOT NULL, jobs_ended integer NOT NULL,
  jobs_queued integer NOT NULL, failures_carried integer NOT NULL,
  runs_continued integer NOT NULL, chains_dropped integer NOT NULL);
INSERT INTO ch_schema_migrations VALUES(<n>) ON CONFLICT DO NOTHING;
```

`ended_job` has no foreign key: both jobs are of one session and go together at a purge, and a row whose ended
job is gone names nothing that the read follows (U7.R30). At its first application the statement asks for a lock
on `ch_jobs` for the foreign key; a start holds that table exclusively from migration 003 on **[V 2.4]**, so the
migration adds nothing to the order of a start's table locks **[I]**. At a later start `CREATE TABLE IF NOT
EXISTS` finds the tables.

*Rollback.* **Where no second embedding space of an annotation identity is registered, U7 writes no row to
`ch_index_checkpoints` or `ch_index_checkpoint_refs` that the release before U7 would not write in the same
state.** It holds by construction, in every state of the rows: there the read of a decision is that release's
code (U7.R11) and the read of a reference its check (U7.R12); no job is of another space (2.2); no start
retargets (U7.R1), so the two tables above are empty, and nothing reads them. So an installation of U7 is rolled
back like any release: every process of U7 is stopped, and the earlier release is started. It needs no script.
The two tables and the ledger's row of this migration can stay: that release neither reads nor writes them, and
no start refuses a migration number that it does not know, as the release before migration 036 runs beside that
migration's objects (`chronicle/scripts/down-036-search-words.sql:1-3`).

The case that holds it (section 10): on a database with one embedding space, a job of its publication's own profile
is run over a published generation that holds one window as a row with a content key, one as a row without, one by
reference to a row with a content key, and one by reference to a row of the same profile without a content key,
which is the state of the last check (review A-3). For each window, what U7's read takes and records is what the
statement of the release before U7 selects (`main:IndexCheckpoints.scala:155-164`, evaluated by the suite on the
same rows): the same row, coordinate for coordinate; and where that statement selects none, the annotation model is
asked and no reference is recorded. The same is asserted with a second profile of the same policy and descriptor
registered on the same space, under which a job of the session holds a verified decision with a content key for the
input of a window: that decision is not taken. **[X** `same-profile.out`**]** has the four states over stand-in
hashes, with what that statement selects for each: the row itself, nothing, the named row, nothing; and the same
four with two profiles on one space, where it selects the same.

*No undo script.* The first correction of this document named one that drops the two tables. It is deleted: on a
database that has passed the one-way step of 3.2 it would leave the references that U7's jobs recorded, on which
a release before U7 ends its server, and the jobs that a retargeting queued, which that release would annotate
again; and a script that makes that release safe could not be specified exactly (C13, O12).

**U7.R29. The stored form of a vector is decided in one place.** This requirement is held by review, not by a
case: it says where a definition lives, and a suite cannot show that a statement takes its text from one place.
A reviewer reads the statements of the table below against `StoredVector`. One of its consequences has a case:
the command in the refusal's text is the statement that the start runs (U7.R7). Today a stored vector is 4-byte
floats: the
columns `ch_chunks.embedding` and `ch_search_chunks.embedding` have the type `vector`, and every statement names
that column and casts a parameter to `vector` **[C]**:

| Statement | Where |
|---|---|
| the write of a chunk's vector, `?::vector` | `PassageStorage.scala:251` |
| the copy into the search row | `PassageStorage.scala:328` |
| the read of a parent's pieces' vectors for an incremental publication | `PassageStorage.scala:307` |
| the vector index's expression and predicate | `PostgresLifecycle.scala:146`; U7.R7 |
| the dimension test of every leg, `vector_dims(ch.embedding)` | `Search.scala:348`, `:351`, `:374`; `ArchiveIndex.scala:347`, `:390`, `:393` |
| the first ranking through the index, on 2-byte values already | `shared/retrieval-core/src/main/scala/ponygirls/retrieval/CandidateSql.scala:12-14` |
| the exact ranking of a scope or a small set, `ch.embedding <=> ?::vector` | `Search.scala:351`; `ArchiveIndex.scala:390`, `:393` |
| the second ranking of the candidates, `embedding <=> ?::vector` | `CandidateSql.scala:23-28`; `Search.scala:362-364` |
| the clearing of a vector | `E2:PassageStorage.scala:51`, `:413-415`, `:444-446` |

The building unit gives the stored form one name, `StoredVector`: the column, the
function that reads a value's dimensions, and the vector index's name and definition for a number of dimensions.
The index statement and the refusal's command of U7.R7 take them from it. The type to which a statement casts a
vector that it is given as a parameter is not a value of it: no statement that this unit writes or changes casts
one, and the statements of the table above keep that type in their own texts, which the unit that changes the
stored form changes with this object (section 14, B8). In U7 it has one value, today's, and changes no statement's text. With it the owner's answer to Q439
(O5) changes that one definition and the statements of the table, not the requirements: U7.R7 (which index, and
what its creation reads), U7.R16 (how a new vector is written), U7.R17 (which column a retirement clears) and
U7.R21 (which column is tested and ranked) are stated over "the stored vector" and hold for either form.

*The owner's answer to Q439* (section 11, O5): "Yes, introduced with the first model change: vectors written from
then on are 2-byte; no separate conversion of the existing archive". It is not built in U7. A unit of its own
builds it after U7 and before a change is performed (U7.R28, precondition 5), through this one place, by column
(b) of O5's table as it stands:

- a migration of its own adds a second, nullable column of the 2-byte type to `ch_chunks` and to
  `ch_search_chunks`, and `ch_search_chunks.embedding` loses `NOT NULL`; it rewrites no row;
- `StoredVector` answers by the embedding space: the rows of a space adopted from then on hold their vector in
  the 2-byte column, the rows of the spaces before keep the 4-byte one, and the form of a space is recorded with
  the space's row, so that a space adopted again after a return keeps the form its rows have;
- the statements of the table above take the column, the cast and the dimension function from it; the vector
  index of a new space is an index over the 2-byte column (U7.R7), and the cast of the second ranking in the
  shared retrieval library becomes its parameter;
- **E2's statements and its script are changed by that unit, not by U7**: they clear and test
  `ch_chunks.embedding` today, and must then clear and test whichever column holds a piece's vector.

U7's requirements stand as written for either form.

## 10. Tests

No test was written or run for this document. Suites that are new: `EmbeddingSpaceStartContract`, on the stores
whose lifecycle the contract suites run (the memory model and PostgreSQL, as `ArchiveLifecycleContract` does), with
`EmbeddingSpaceStartPostgresTest` for what only PostgreSQL has; `PublishedDecisionContract`, on every store with
publications; `EmbeddingSpaceJobTest`, the worker with an annotator that fails the case when it is called for an
expected window and an embedder that counts its requests; `EmbeddingSpaceSearchContract`, on the memory search and
PostgreSQL. A case that needs PostgreSQL executes there and is never skipped. (The cases N31 to N36, the
mutations W1 to W5 and F1 to F5 and the two rows of 10.2 that the last pass added are with their texts in section
15; no number is used again.)

### 10.1 The negative cases, first

*A decision that must not be taken.* Each in `PublishedDecisionContract` unless marked: the read answers nothing
from the source in question and records nothing for it. N1 to N6, N8 to N10, N20, N21, N27 and N29 also in
`EmbeddingSpaceJobTest`, for a job at the published revision: the job ends `Failed` `annotation-decision-unmatched`
and no annotation request is sent.

| | Case |
|---|---|
| N1 | the row at the window's coordinates was accepted for a window source that differs in one byte of one fragment's text (the fixture accepts it under a claim of that other text); and the same for a reference there, recorded for that other input |
| N2 | the row, and in a second case the reference, at the window's coordinates is of the same window source and another carried passage |
| N3 | the same input, held by a later version's run at a window that version did not publish: the governing version's decision is taken, not that one |
| N4 | the same input, accepted by a run of the source that is not of the published lineage and that the job does not continue (a superseded rebuild's, another job's): not taken for an expected window, and the job fails although that decision exists |
| N5 | another source with the same text at the same position |
| N6 | a stored row whose input hash was made with another profile id than its job has (4.9) |
| N7 | a published generation of another annotation identity: nothing is taken, the job is no job of another space, and the annotation model is called |
| N8 | a reference whose named row holds another output than the reference recorded |
| N9 | no row and no reference at the window's coordinates |
| N10 | a chain that is not whole: a version without its lineage row, without its job, with a gap in the versions |
| N11 | a run of a rebuild's cohort: it takes nothing and the annotation model is called (`ReindexCohortTest`) |
| N12 | an embedding part of the earlier run: never read; E1's refusal of an embedding key with a content key stays (`EmbeddingPartRetirementTest`) |
| N20 | **the reviewer's state:** a reference that carries the genuine input hash of the window's input and names a genuine decision of another input with the same fragment geometry (the fixture accepts that decision under a claim of the other text, and writes the reference by SQL with the hash of this window's input). Nothing is taken. The case also asserts that the named decision passes the publication's validation for this window, so that only the rule stands between it and a publication |
| N21 | a reference, genuine for the input, that names a decision for the same input held by a job of another annotation identity; and one that names a decision of another session |
| N22 | the read of a run's own reference (U7.R12) whose named row is of a job of another profile and was accepted for another input: `internal`; and the same for a named row without a content key (`IndexCheckpointsTest`) |
| N23 | a run that the job continues holds, at a window that is not of published content, a decision for another input: not taken; the read goes on to the content key |
| N24 | a row of `ch_run_continuations` that names a run of a job of another session, and one that names a job that does not exist: no decision of that run's own is taken (U7.R10, its first condition) |
| N25 | a run of a rebuild's cohort whose job has a row of `ch_run_continuations`: it takes nothing of the run it continues |
| N26 | by content key: a decision of a job of another profile whose content key is the one of the input under the claim's profile is no candidate (its key was computed with another profile than its job's); a decision of a job of another annotation identity is none; a candidate of another profile whose input hash is not the recomputed one is passed over and the next one is asked |
| N27 | an expected window is never served by content key: with a matching decision in a superseded job's run under the earlier profile, and none in the published chain, the job fails |
| N29 | **published content keeps its published decisions.** A run that the job continues holds a verified decision for the input of a window of published content, with another output than the published one: for every window of a session published at its head whose owner's retry, or whose rebuild's member, had decided it again; and for the published last window of a head ahead whose input the head left unchanged. The published decision is taken at each. And where the published decision of such a window is not verified, the job fails although the continued run holds a verified decision for the same input. A third place, for the content key: a run of a superseded job that the job does not continue holds, under a content key, a verified decision for the input of a window of published content, with another output than the published one, **and the published decision has no content key**: the published decision is taken |

*A reader that must stay refused, and one that must not.* `EmbeddingSpaceSearchContract`; each for the semantic
mode, the hybrid mode, a search under a scope of sessions that are all embedded, the MCP tool and an archive
expression with a text operand in the Semantic and in the Hybrid mode.

| | Case |
|---|---|
| N13 | refused: one pending session of another owner, seen through a group, among any number of embedded ones |
| N14 | refused while that session's job is queued, held with a back-off, deferred to the large lane, running, or waiting behind a running job of an older revision |
| N15 | not refused: every visible session embedded while sessions the reader cannot see are pending; and while an embedded session's newer revision waits to be indexed |
| N16 | not refused: a session whose job failed `annotation-decision-unmatched`; one with a carried failure; one never published; one of an owner of another annotation identity; one of an owner whose indexing is off; one of a disabled owner; a tombstone. For each that is published, what each route answers (6.3): the search's semantic and hybrid modes and the archive search's Semantic mode hold no piece of it; the lexical modes find it by its words; **the archive search's Hybrid mode finds it by a word of the operand and does not find it without one**; under `NOT`, the Semantic mode includes it whatever it says, and the Hybrid mode includes it exactly when it has none of the operand's words (`ArchiveSearchTest`) |
| N17 | with equal dimensions in both spaces, a waiting session's piece that is nearer to the query than every embedded piece is returned, ranked and counted by no semantic leg, through the index or under a scope, and is in no answer of the search's hybrid mode. The case asserts nothing about which entries the index scan visited: with one index for each dimension it visits that piece (6.4) |
| N18 | refused as today: a visible published generation, or a visible owner's target, of a profile that is not registered |
| N19 | the lexical mode answers from every session, pending and waiting ones included, at every moment of N13 to N17 |
| N30 | (`EmbeddingSpaceStartContract`) a session published under the earlier target, rebuilt under another annotation identity, whose owner then switched back without backfill: its `Complete` job under the earlier target gets no job under the deployment's profile, the session is `waiting` and refuses nobody, and no annotation request is sent for it |
| N28 | a published session whose head is ahead of its publication and whose head's job is `Failed`: before the start the semantic mode finds it; after the start it is `waiting`, refuses nobody, and is found as N16 says. And a session published at its head whose job is `Failed`: after the start it is `pending`, and `embedded` once its queued job has published, with no annotation request sent |

### 10.2 For each requirement

| Requirement | Suite | The case that fails without it |
|---|---|---|
| U7.R1 | `EmbeddingSpaceStartContract` | of two owners on profiles of another space, the one of the deployment's annotation identity is retargeted and the other keeps its target |
| U7.R2 | same; `EmbeddingSpaceStartPostgresTest` | a start that keeps its manifest retargets owners that an earlier adoption left; a start that fails after the retargeting's statements, inside the first transaction, leaves the targets, the jobs, the continuation rows, the record and the ledger as they were; a second start changes nothing |
| U7.R3 | `EmbeddingSpaceStartContract`; `ClaimOrderAuthorityTest` | a claim taken under the earlier target can record no progress, no decision, no publication and no failure after the start; a purge that holds its source when the start asks is complete before the start's statement reads |
| U7.R4 | `EmbeddingSpaceStartContract`; `EmbeddingPartRetirementTest` | each state of 4.8 before and after; the parts of a job that the start ended, and of one that was `Failed` at its head, are removed by E1's pass; a `Complete` job and one `Failed` below its head keep their run; the unfinished chain of an ended job is deleted and counted |
| U7.R5 | `EmbeddingSpaceStartContract`; `RetryFailedJobsTest` | the six rows of the table: a `Failed` job of a published head is queued with no attempt charged, and one of a head ahead of its publication, or never published, is carried with its code, stage and attempts; a `Complete` job of a head that is not published under the deployment's annotation identity gets no job (N30); no job for a head without one under the earlier target; no job for a head published under the deployment's profile; an existing row written again with another run; a carried failure is one that "Retry failed" selects, and no claim takes it before |
| U7.R6 | – ; `ReindexCohortTest`; `OwnerProfileSwitchHttpTest`; `StagedGenerationTest` | held by review (3.4). Cases of the existing code that does the rest, which the start's writes must not break: a cohort that the start interrupts reports its unfinished members superseded, and the publication of the session's new job retires no earlier generation's payload; a preview of a switch or a rebuild from before the start is refused `conflict`; the staged generation of an ended job is deleted by the maintenance pass |
| U7.R7 | `EmbeddingSpaceStartPostgresTest` | above the bound and without the index the start refuses `migration-required` with the command, and leaves no adoption, no moved target and no record; an invalid index refuses at any size; below the bound the start builds; an index built by the command is found; the command in the text is the statement the start runs |
| U7.R8 | `EmbeddingIdentityStartTest`; `EmbeddingSpaceStartPostgresTest` | the stored record and its numbers; the line from it; **a start that retargets and then fails in its last phase logs nothing, and the next start, which retargets nothing, logs that record**; a start on a database without a record logs no such line; U6's second line counts only owners that U7.R1 does not move |
| U7.R9, U7.R10 | `PublishedDecisionContract`; `IndexCheckpointsTest` | N1 to N10, N20, N21; a lineage of three versions is taken window by window from the governing versions, own rows and references; a generation without a lineage and without content keys is taken whole; `K` computed for a stored run equals the input hash that the run's own claim computed for the same window (the key function called both ways on one fixture) |
| U7.R11 | `PublishedDecisionContract`; `WindowReuseTest` | the reference names the row itself when the run that was asked held a reference. The order, for a job of another space: (1) N29: at a window of published content the published decision is taken where a run that the job continues, or a superseded job's run under a content key, holds another for the same input; (2) a window that is not of published content takes the continued run's decision where the content key would give another run's; (3) a job that continues no run takes, by content key, a decision that a superseded job of the earlier profile accepted (a head that moved). A job of its publication's own profile, with a second space registered: it takes by content key the row of the earlier profile that its publication holds by reference, and records a reference to that row; it takes nothing by position: where the row behind a window has no content key the annotation model is asked and no reference is recorded. With one space registered: the case of U7.R31. N23 to N27. Every case of `WindowReuseContract` holds unchanged, and one that does not is reported, not adapted |
| U7.R12 | `IndexCheckpointsTest` | the publication of a job of another space reads its references (today: `internal`); a reference of the claim's own profile to a row with another content key that is not verified either fails `internal`; with one space registered a reference to a verified row of the claim's profile without a content key fails `internal`, as in the release before U7; N22 |
| U7.R13 | `EmbeddingSpaceJobTest` | a job at the published revision sends no annotation request and publishes; N9 fails it at once with the code, whatever its attempts, and the worker goes on; a retry fails again without a request; **a head ahead of its publication takes the windows of published content, takes from the run it continues every window that run had decided, and sends requests only for windows that no run of the session decided** (the annotator fails the case when it is asked for an input that a run of the session holds a decision for); a revision of another epoch has no expected window; the window whose last fragment is of the last published message is expected, and the one with a fragment of the next message is not |
| U7.R14 | `EmbeddingSpaceJobTest`; `EmbeddingPartRetirementTest` | the job's embedder is asked for every piece; after its switch its parts are removed and its references to decisions stay, those to decisions of an ended run of another profile among them; E1's pass removes the embedding parts of a run that a job continues and none of its decisions; the chain of a session that changed twice still reads them |
| U7.R15 | `ClaimOrderMigrationTest` | after a reseed a job that embeds again is bulk and a new session's job is fresh |
| U7.R16 | `EmbeddingSpaceJobTest`; `IncrementalPublicationDifferentialTest` | the publication of a job of another space is a root; after its switch every search row of the session is of the new generation and the deployment's profile, and no row of the new generation has a vector of other dimensions |
| U7.R17 | `VectorRetentionTest` | after the switch and the retirement: the replaced lineage's generations have no search row, no word list and no vector, and their passages, spans and chunks read as before by their ids; every chunk the published generation holds has its vector and its search row; both retirement queues are empty; the pass logged no warning of E2.R18 |
| U7.R18 | `EmbeddingSpaceJobTest` | an append after the change publishes version 1 of the new lineage; with the input of its parent's last window unchanged it takes that window's decision by content key and sends no request, where the row behind it has a content key, of the claim's profile or of the earlier one; it sends one request where that row has none; and it sends a request when the input changed |
| U7.R19 to U7.R22 | `EmbeddingSpaceSearchContract`; `ArchiveSearchTest`; `OwnerProfilesTest` | N13 to N19, N28; the detail's two numbers at the beginning, half way and at the last pending session; the same code and detail through the WebSocket, the MCP tool and the archive search. The two cases of `OwnerProfilesTest` that assert today's behaviour ("restart retains owner targets…", "…incompatible published profiles are explicit availability failures") are rewritten to U7.R1 and U7.R19. |
| U7.R23 | `EmbeddingSpaceSearchContract` | the three counts for two readers with different views |
| U7.R24 | `EmbeddingSpaceStartContract`; `EmbeddingSpaceJobTest` | the rows of 7.1's table; 7.2: a session not replaced gets no job and is searched at once, a replaced one is embedded again from its references with no annotation request; the cases of U7.R30 after two changes and after a return |
| U7.R25, U7.R28 | – | texts; read in review. The preconditions (3.2, 7.3, and the list of U7.R28) are text and have no case: U7 builds nothing that enforces them |
| U7.R26 | – | a measurement, reported by the building unit |
| U7.R27 | the contract suites on the memory model | the cases above run on it; `test.sh clickhouse` unchanged |
| U7.R29 | – | held by review (section 9); its consequence for the index's command is U7.R7's last case |
| U7.R30 | `EmbeddingSpaceStartContract`; `EmbeddingSpaceJobTest` | the start writes a row for each job that it puts in the place of an unfinished or failed one, naming the run that job had before the start, and none for a `Complete` one; a job queued in the place of an unfinished one sends no request for a window that the ended run had decided, with and without a content key; a carried failure that its owner retries takes what the failed run had accepted; after a change during a change the job takes through two links; after a return the chain passes through one job twice and the read ends |
| U7.R31 | `EmbeddingSpaceStartPostgresTest`; `WindowReuseTest` | the two tables after a first start; a second start changes nothing; a purge of a session leaves no row of its jobs. The rollback's case, with one embedding space registered: for a job of its publication's own profile, over windows that the published generation holds as a row with a content key, as a row without one, by reference to a row with a content key, and by reference to a row of the same profile without one (review A-3), the reference that U7's read records names the row that the statement of the release before U7 selects on the same rows, coordinate for coordinate, and where that statement selects none the annotator is asked and no reference is recorded; the same with a second profile of the same policy and descriptor on the same space, under which a job of the session holds a verified decision with a content key for a window's input: it is not taken; afterwards every reference of every run passes the check of the release before U7 (`main:IndexCheckpoints.scala:116-121`, evaluated by the suite) |

### 10.3 Single mutations, for an independent run after the build

Each is one change of the built code that removes one required behaviour. The run names, for each, the case that
fails; the last column says which must. A mutation that no case catches is a finding. Two controls of the
instrument: with K, the read of U7.R11 never takes a published decision, and the first case of U7.R13 must fail;
with S, the constant of U7.R7's bound is renamed, and no case may fail.

*The matching rule and the job.*

| | Mutation | Must fail |
|---|---|---|
| M1 | the row at the window's coordinates is taken without comparing its input hash with `K` | N1, N2 |
| M2 | `K` is computed with the claim's run in the place of the row's | U7.R10's case of a lineage |
| M3 | `K` is computed with the claim's profile in the place of the row's job's | U7.R13's first case |
| M4 | `K` is computed with the claim's revision's binding and digest in the place of the row's job's revision's | U7.R13's case of a head ahead of its publication |
| M5 | the governing version is the latest version that holds anything at the window | N3 |
| M6 | a version governs from the window after its first (`first(g) < w`) | U7.R10's case of a lineage, at a version's first window |
| M7 | way (b) follows a reference without comparing the reference's own input hash | N1 and N2 in their reference form |
| M8 | way (b) does not compare the named row's output hash with the reference's | N8 |
| M9 | an own row whose hash differs falls through to a reference at the same coordinates (a pair that only a fixture writes) | a case of that pair, PostgreSQL |
| M10 | the chain's wholeness is not checked | N10 |
| M11 | the chain is read for the lineage of any generation of the source, not the published one | N4 |
| M12 | the published profile's descriptor is not compared with the claim's | N7 |
| M13 | a rebuild's run takes the published decision | N11 |
| M14 | for an expected window the lookup by content key is asked, and before the published decision | N29, its third place: the superseded job's decision would be taken. The published decision of that case has no content key; with one, today's order would put the published row first and the mutation would change nothing (review B-3) |
| M15 | an expected window that has no match calls the annotation model | N9 |
| M16 | a window with a fragment of the first message after the published revision's is expected | U7.R13's case of the two windows at the published revision's end |
| M17 | a job of a revision of another epoch has expected windows | U7.R13's case of another epoch |
| M18 | `annotation-decision-unmatched` is not terminal | U7.R13: failed at once, whatever its attempts |
| M19 | the reference read makes no third check; and, separately, makes only today's content-key check | N22; U7.R12's first case |
| M20 | `publicationParent` admits a parent of another profile | U7.R16 |
| M21 | **way (b) does not verify the named decision's input (the rule of this document's first version)** | N20 |
| M22 | the named decision's job's session is not compared; and, separately, its annotation identity | N21, each half |
| M23 | the start writes no row of `ch_run_continuations`; and, separately, writes the run that the ended job has after the statement | U7.R30's first and second case |
| M24 | a window of published content takes the decision of a run that the job continues although the published decision is verified (the rule of the first correction): at every such window; and, separately, only at the published last window | N29, its first and its second place |
| M25 | a continued run's decision is taken for a window of published content whose published decision is not verified | N29, its last part |
| M26 | the content key is asked before a continued run | U7.R11's case (2) |
| M27 | the lookup by content key asks only the jobs of the claim's profile; and, separately, computes every candidate's key with the claim's profile | U7.R11's case of a head that moved; N26 |
| M28 | an expected window takes a decision that the content key finds | N27 |
| M29 | the runs that a run continues end after the first link | U7.R30's case of a change during a change |
| M30 | a rebuild's run takes a continued run's decision | N25 |
| M31 | (removed: the requirement it mutated is gone, U7.R30) | – |
| M32 | a candidate of another profile is taken by its content key without the recomputation | N26, the third part |
| M33 | (removed with the choice it mutated: no job that is not of another space takes a decision by position, U7.R11) | – |
| M34 | where no second distinct space of the claim's annotation identity is registered, the read follows a published reference by position (the path of this document's third version); and, separately, the guard is "the claim's profile is the only registered profile of its policy and descriptor" (this document's fourth version) | U7.R31's case: the window held by reference to a row without a content key; and its second state, two profiles on one space |
| M35 | where no second distinct space of the claim's annotation identity is registered, a reference that fails today's check is read by the second way of U7.R12 | U7.R12's case of one registered space |
| M36 | a job of its publication's own profile is asked the published decision by position where a second space is registered | U7.R11's case of such a job: a reference to the row without a content key would be recorded and no request sent |

Exchanging steps 2 and 3 of U7.R11 while step 3 keeps its restriction is no mutation of this list (review A-3):
it changes nothing that a case can see. A window of published content never reaches step 3, and for every other
window of a revision that continues the published one the published decision is not verified. M24 is therefore
the taking itself, and M25 the removal of the restriction where the published decision is not verified.

*The refusal.*

| | Mutation | Must fail |
|---|---|---|
| S1 | a session is pending whatever the state of its head's job (`Failed` included) | N16 |
| S2 | a session is pending for a job of any profile | N16, the owner of another annotation identity with a queued job |
| S3 | a session published under the deployment's space is pending while its newer revision waits | N15 |
| S4 | a waiting session refuses | N16 |
| S5 | a session of an owner whose indexing is off counts | N16 |
| S6 | a session the reader cannot see counts | N15 |
| S7 | an unregistered profile does not refuse | N18 |
| S8 | a search under a scope is not refused | N13 under a scope |
| S9 | the two numbers of the detail are exchanged, or the second is the count of all visible sessions | U7.R22's numbers half way |
| S10 | the restriction to a profile of the configured space is removed from one statement of U7.R21, each in turn | N17; for the archive's exact leg, N17 with a short first pass on PostgreSQL (B10) |
| S11 | the word legs of the archive search's Hybrid mode take the condition on the profile | N16, the Hybrid mode |

*The start.*

| | Mutation | Must fail |
|---|---|---|
| T1 | every owner of another space is retargeted | U7.R1 |
| T2 | the retargeting runs only when the start's decision is an adoption | U7.R2's first case |
| T3 | the target's epoch is not raised | U7.R3's first case |
| T4 | an ended job keeps its run; and, separately, a job `Failed` at its head keeps its run | U7.R4's cases of E1's pass |
| T5 | the successor of a `Failed` job of a head ahead of its publication is `Queued` | U7.R5, fourth row |
| T6 | an unfinished job's successor waits from the start's time as bulk work | U7.R5, first row |
| T7 | a `Complete` job's successor is fresh work | U7.R5, second row |
| T8 | a head published under the deployment's profile gets a job | U7.R24, the return |
| T9 | a head without a job under the earlier target gets a job | U7.R5 |
| T10 | a tombstone's jobs are written | U7.R4, the purged source |
| T11 | the retargeting commits in a transaction of its own | U7.R2's second case |
| T12 | the index of the dimensions is created whatever the table's size | U7.R7's first case |
| T13 | the successor of a `Failed` job of a published head is `Failed` | U7.R5, third row; N28 |
| T14 | the record of the retargeting is written outside the first transaction; and, separately, a start logs the line only when it retargeted itself | U7.R2's second case; U7.R8's case of a start that fails late |
| T15 | a `Complete` job whose head is not published under the deployment's annotation identity gets a job under the deployment's profile | N30 |

The second half of T12 in the first version ("the refusal comes after the adoption is recorded") is removed: the
refusal ends the transaction that would have recorded the adoption, so no case can tell the two orders apart, and
U7.R7 no longer requires one (3.5).

## 11. Put to the owner: each point and its decision

Each point was put with its options, and the document built the first of each. After the last check every point
is decided or is for information. The texts of the options stay as they were put, and each point begins with its
decision: by whom, and in which words. The owner's answers are quoted as the coordinator's classification of
2026-12-05 quotes them from the inbox (its section "Round 3"); the coordinator's decisions are those of its
sections "After the corrections" and "Round 3". O1 to O5 are of the first version, O6 to O11 came with the first
review, O12 with the second. O9 is for information.

**O1. The sessions whose decisions were accepted under a profile id of model identity v1** (4.9). At most about
2,650 sessions, 21 % of the published ones **[I]**. How many is not known.

*Decided by the coordinator, and told to the owner with Q445: the sessions are counted before any change.* Option
(b) is the count, and (a) stays what a change does with a session that does not match. The count is the unit of
15.1's: it was specified in the last pass as a requirement of U7, was not closed by its review, and left U7;
U7.R28 keeps it as a precondition of performing a change. Whether the profile ids of model identity v1 are
recovered, option (c), is asked when the count exists; it is not in U7.

| Option | Cost |
|---|---|
| (a) They fail `annotation-decision-unmatched` and wait for their owner. | Each leaves semantic and hybrid search at the change and is indexed no further (4.6). The existing way out, "Rebuild archive index", annotates an owner's whole archive again. |
| (b) Count them first: a read-only command of the server that walks every published session by U7.R10 without recording, and reports for each owner how many sessions match. | One more command; one pass over every session's messages on the team's database. Without it the number is learnt after the start that adopts, from the jobs that fail, while every reader is refused. |
| (c) Find the v1 profile ids and let the rule try them beside the job's profile. A v1 profile id is the hash of `["context-aware-problems-profile-v1", <v1 space id>, <descriptor>]` (`ModelIdentityMigration.scala:56` at `3a13e3468`), and a v1 space id hashes the endpoint's address beside the model's values (the retirement's document, 2.1, fact 1). So the ids need **the configuration of that time with its endpoint values**: from the history of the deployment repository, with the code of `3a13e3468`; or from the backup that the retirement required before it applied (its 2.6), whose tables `ch_index_profiles`, `ch_embedding_spaces` and `ch_model_identity_migrations` name them. The check of 2026-11-18 counted six profiles on the v1 space. The retirement kept the registry rows of retired policies with "id and descriptor unchanged" (its 2.2, step 4); whether those descriptors hold values that help is a reading of the team's database that was not made. | A list of ids in the configuration; exactness is not affected (4.9); someone has to find the ids, and a wrong one matches nothing. |
| (d) A second rule for them that needs no hash: accept a stored decision when applying it to the window gives exactly the rows that the published generation holds there. | Not specified here: reads of the published rows for each window on every store, and a proof of its own. |

**O2. What an owner can do for one failed session.** *Decided by the coordinator: (a), nothing new; "a new
operation in the model, the dashboard and the client is a feature nobody asked for", recorded as a possible later
request.* Today the only operation that lets the annotation model decide again is the rebuild of an owner's whole
archive. (a) Nothing new. (b) A rebuild of one session, confirmed as the
whole one is: an operation in the model, the dashboard and the command-line client; like a rebuild it retires the
session's earlier generations with their text.

**O3. An appended revision of a session that waits to be embedded again.** *Decided by the coordinator: (a); no
change of the claim order in this unit.* (a) As the claim-order rules have it
(`Database.scala:257-260`): the new head's job inherits the bulk class and the waiting time, so an active session's
new content waits behind the backlog, up to the length of the change. (b) It becomes fresh work: active sessions
are embedded first, in the lanes kept for fresh work; a change of the claim-order rules for one kind of
predecessor.

**O4. Whether a search result says what it lacks.** *Decided by the coordinator: it follows O6, so (a).* After a
change a reader's semantic answers, and those of the
search's hybrid mode, do not hold the waiting sessions (6.3). (a) The count is in the progress read and in the
dashboard's view only. (b) `SearchResult` carries it: a change of `chronicle/models`, of the dashboard, the MCP
presentation and the command-line client.

**O5. Q439: whether stored vectors become 2-byte floats.** *Decided by the owner (Q439): "Yes, introduced with the
first model change: vectors written from then on are 2-byte; no separate conversion of the existing archive".*
That is column (b) of the table. It is not built in U7: a unit of its own builds it after U7 and before a change
is performed, through the one place that U7.R29 names (U7.R29 says what that unit changes; U7.R28, precondition
5). **[K]** The benchmark measured that
a stored vector as 2-byte floats (pgvector's `halfvec`) takes 0.39 of the 4-byte form and changes the ten nearest
pieces for 5 of 1,435 queries, by one piece each; the coordinator recommends "yes, introduced with the first change
of the embedding space", without converting the existing archive, because the change embeds every served piece
again anyway. **[X** `stored-forms.out`**]** A value of 768 components is 3,080 bytes in the 4-byte form and 1,544
in the 2-byte form, of 256 components 1,032 and 520; pgvector 0.8.7 has `vector_dims`, `l2_normalize` and the
cosine distance for the 2-byte type; a column has one type, and a value of the other form is converted when it is
stored. Chronicle's vector index and its first ranking are over 2-byte values already (U7.R29's table). What each
answer means for this unit:

| | (a) No | (b) 2-byte, with the first change | (c) 2-byte, by a conversion of the archive before the first change |
|---|---|---|---|
| The columns | as they are | A second, nullable column of the 2-byte type in `ch_chunks` and in `ch_search_chunks`, and `ch_search_chunks.embedding` loses `NOT NULL`: a row holds its vector in one of the two. A migration, the next free one after 039; it rewrites no row. | Both columns change their type: every stored vector is rewritten. That conversion is a unit of its own and is not designed here. |
| Rows of the earlier and of the new space, side by side until each session's switch | one column | The earlier space's rows hold the 4-byte column, the new space's the 2-byte one. A space has one form for all its rows, so the form is a function of the space and is recorded with the space's row: `StoredVector` (U7.R29) answers by the space, and a space adopted again after a return (7.2) keeps the form its rows have. | one column |
| The statements that write a vector (U7.R16) | as they are | write the column of the job's space | cast to the 2-byte type |
| The statements that read one (U7.R21; the incremental publication's read of its parent's pieces) | as they are | read the column of the deployment's space; rows of the other column are of another space and are excluded already | name the 2-byte type |
| E2's clearing (U7.R17) | as it is | E2's statements and its script must clear and test whichever column holds the vector: a change of E2's code | as it is |
| The index of the new dimensions (U7.R7) | as specified | another index, over the 2-byte column, also where the dimensions are those of the earlier space. Its creation reads no stored vector while the column is empty, so its cost is a pass over the heap, 3.9 GiB **[M 02]**; the bound of U7.R7 is then of the heap. The rows of the 4-byte column and those of the 2-byte column are in no common index, also at equal dimensions (6.4); two later spaces of equal dimensions share one again. | as specified, over the 2-byte type |
| The second ranking and the exact ranking of a scope | on 4-byte values | on 2-byte values: the parameter is cast to the 2-byte type, in `CandidateSql` of the shared retrieval library, which the other services use with 4-byte columns, so the cast becomes its parameter. The measured effect is the benchmark's. | as (b), for every row |
| Cost for this unit | none | the migration, `StoredVector` with two values, the statements of U7.R29's table, E2's statements, cases for two forms side by side and for a return | none in this unit once the conversion has landed; the unit must then be built after it |
| Space, for the rows a change to 256 dimensions writes (8.4) | 5.7 GiB of vectors in each of the two tables | 2.9 GiB in each | 2.9 GiB in each, and the conversion's own gain on the rows that are not embedded again |

With (b) or (c) the requirements of this document stand as written (U7.R29); what changes is the one definition
and the statements of its table, and for (b) the migration and E2's statements.

**O6. A session that cannot be embedded again without a person: does it refuse its readers?** The owner's answer
Q421 is "Refused until the reader's visible sessions are embedded again; the refusal and the dashboard show the
progress". The document builds an exception to it, which the coordinator ruled in this unit's brief and put to
the owner: a *waiting* session (6.2) refuses nobody.

*Decided by the owner (Q445), with O8: "Refuse nobody: a session that cannot be embedded again without its owner
is left out of semantic answers, still found by words, and counted apart; readers get semantic search back when
the automatic part is done".* That is (a), as built. "Found by words" holds in the lexical modes and in the
archive search's Hybrid mode; the search's hybrid mode does not find such a session (the last paragraph of this
point, with which the question was put).

The sessions it concerns:

- the sessions of 4.9: at most about 2,650, 21 % of the published sessions **[I]**; not counted. The count is the
  unit of 15.1's, and it is taken before a change is performed (U7.R28);
- a published session whose head is ahead of its publication and whose head's job is `Failed` (O8): 8 on the
  team's database **[M 24]**;
- a session of an owner of another annotation identity, or published under one: none on the team's database today,
  which has one profile **[M 05, M 06]**.

| | (a) It refuses nobody (built) | (b) It keeps its readers refused until its owner acts (Q421 read strictly) |
|---|---|---|
| What a reader of such a session gets | semantic answers, and the search's hybrid answers, without it, and nothing in a result says so (O4). The lexical modes find it, and the archive search's Hybrid mode finds it by its words (6.3) | no semantic or hybrid answer at all, with the refusal's text and its count, until every such session it can see is retried, rebuilt or purged |
| A negated text operand of an archive expression | holds for every waiting session in the Semantic mode, and for every waiting session without the operand's words in the Hybrid mode: sessions are included that an archive embedded in full would exclude. This is the wrong inclusion that the design gives as the reason for Q421's answer | is never evaluated over a view that is embedded in part |
| For how long | – | for a session of 4.9 until its owner rebuilds the whole archive (O2) or the v1 profile ids are found (O1). On the team's database every reader sees both owners' sessions **[M 06]**: every reader stays refused until both owners have acted |
| To build | built | the predicate of U7.R19 counts a waiting session as pending, the refusal's text says how many wait for a person, and cases N16 and N28 are reversed |

Under either option the search's hybrid mode does not find a session of another space by its words, because its
ranking gives every candidate a distance to the query's vector (6.3). Letting its text leg read every profile's
word lists is a change of that ranking, for a candidate that has no vector of the configured space; it is not
built and not specified here.

**O7. One vector index for each embedding space, or one for each dimension** (6.7, with its experiments).

*Decided by the coordinator: (a), one for each dimension, as today; nothing is built in U7.* One for each profile
is a possible later unit, to be decided by a measurement at the benchmark's scale, and needed only before a
change between two spaces of the same dimensions that are stored in the same column. Until then such a change
works with the guarantee of U7.R21 and a first pass through a graph that both spaces share; the operations text
says so and names `REINDEX INDEX CONCURRENTLY` after the change (U7.R28). With O5 decided, the rows of the first
new space are in an index of their own in any case, over the 2-byte column, also at the dimensions of the earlier
space; two later spaces of equal dimensions, both stored so, share one again.

| | (a) One for each dimension, as today (built) | (b) One for each profile |
|---|---|---|
| A change to other dimensions | the creation of the new index reads every stored vector; C8 refuses above a bound and names the concurrent build | the creation reads the heap only; the same rule over a smaller size |
| A change between spaces of the same dimensions | the new rows are inserted into the graph of the earlier ones; a leg through the index visits entries of both and rejects the earlier ones, those of waiting sessions for as long as they wait; at the end every retired row is a dead entry in the graph that serves, for the vacuum to remove. U7.R21 guarantees what is returned, ranked and counted, not what is compared | each profile has its own graph; a leg visits its own entries only; the earlier index is dropped at the end, or kept for a free return |
| Cost to build | none | the two legs through the index change their text and get one branch for each registered profile of the configured space; which profiles have an index of their own is read at the start of a process; U7.R7, U7.R21 and U7.R29 read as 6.7 says |
| The existing index of 768 dimensions | stays | nothing to do for a change to other dimensions. Before a change to another space of 768 dimensions it is dropped (a return is then not free) or replaced by the earlier profile's own index, a build over 5.9 million rows |
| When | – | cheapest with the first change, if that one is to other dimensions: then no index is ever converted. Later it costs the build of an index over the whole archive |

It meets Q439 (O5): with 2-byte vectors in a column of their own, the index of a new space is another index
already, and the choice here is whether two later spaces of equal dimensions share it.

**O8. A session published below a head whose job has failed.** *Decided by the owner with O6 (Q445): as built, (a):
the failure is carried, and the session is left out of semantic answers and refuses nobody.* On the team's database
the class is 8 sessions, all failed `annotation-attempts-exhausted` at the stage `Annotation` **[M 23, M 24]**.
Today the semantic modes serve its published revision. At the change its head's job is carried as failed (U7.R5);
the session is then `waiting` and out of the semantic legs until its owner retries (6.3). A session published **at**
its head is not in question: its job is queued, whatever state the job it replaces had (U7.R5). What the job model
permits for the rest:

| Option | What happens | Cost |
|---|---|---|
| (a) The failure is carried (built, C3) | Nothing runs until the owner retries. Then the job takes the published decisions and what the failed run had accepted (U7.R30), and asks the annotation model only for a window that no run decided | The session is out of semantic answers and refuses nobody (O6). Decision 1 holds; decision 5 is bent as O6 says |
| (b) The head's job is queued once, without its owner | The session is embedded again if the job succeeds; it takes the same decisions as in (a) | The job asks the annotation model for every window of the head that no run decided, and nobody asked for that: for a job that had failed at the annotation stage it is the request that failed. That is contrary to decision 1 as the owner approved it. Queueing only the jobs whose failure stage is not `Annotation` still sends the requests of the windows not yet decided |
| (c) The published revision is embedded again by a job below the head, while the head's failure stays | The session stays in semantic answers with what it served; no annotation request | Not possible in today's job model. A claim takes only the job of a source's head (`Database.scala:478-479`); every start ends the unfinished jobs of older revisions (`migrations/001.sql:18-20`); so does every ingest of a newer revision (`Database.scala:227-243`). It needs a kind of job that the three rules pass over, and a publication that is not of the head: a new mechanism |

No option meets decisions 1 and 5 without a new mechanism, so none was chosen beyond (a), which adds nothing. The
numbers that were asked for to judge them have been read **[M 22, M 23, M 24]** (2.1): of 12,699 published
sessions, 12,691 are published at their head with the job of their owner's target `Complete`, and are queued by
U7.R5; 8 are published below a head whose job of that target is `Failed`, and are carried; none has such a job at
a published head. Of the 1,286 jobs `Failed` at their source's head, 1,242 are jobs of other profiles than their
owner's target, in sessions published at their head, and 36 are in sessions that were never published: of those,
the ones under their owner's target are carried too.

**O9. For the owner's information: what holds only by an order of operations.** Nothing is to be decided for this
unit; U7 builds no fence.

- The start that adopts and retargets is the first step of restarting every process of the deployment. Until a
  process of the earlier identity is restarted it refuses the retargeted owners' ingest, uploads and Activity
  reads, beside the hold that Q420 approved (3.2).
- A process with a declared identity is stopped before its endpoint answers with another model; `migrate` or a
  second start beside a serving process of another declaration is not supported (7.3). Otherwise that process
  ranks the new model's query vectors against the earlier space's rows, and nothing refuses.
- Q421 names the dashboard as well as the refusal. U7 gives the dashboard's unit its read (U7.R23) and no view.
  So that the dashboard shows the progress is a precondition of performing a change on a deployment, unless the
  owner waives it for that change (U7.R28, 8.5); it is no precondition of installing U7 (C7).
- No rolling upgrade across U7: the first start of U7 on a database is made with every process of an earlier
  release stopped, and no process of an earlier release is started on that database afterwards (3.2; O12). The
  embedding model of a deployment is not changed between the release that holds the identity unit and the release
  that holds U7. The first start of U7 is the change if the profile it resolves selects an owner under U7.R1,
  whether an earlier release adopted the manifest or the embedding service reports it for the first time at that
  start (3.2).
- Where no second embedding space of an annotation identity is registered, U7 changes nothing in what a job
  takes, by construction (U7.R11, U7.R31). The earlier versions of this document looked the published decision up
  by position also for a job that is not of another space, which the first review named as the owner's to decide;
  that choice left U7 in the last pass. After a change one choice still reaches a job that is not of another space
  (C11): it takes, by content key, a decision that a job of its session accepted under another profile of the same
  annotation identity, when that decision is verified. It puts a stored decision for the same input, the same
  model and the same request in the place of a call. And a job that continues a run after a return to an earlier
  space reads that run's decisions (U7.R30).

**O10. Work that was accepted and not published, and that a change does not take** (4.6). *Decided by the
coordinator: as built; reported to the owner; the start logs the counts.* The first two are caused by the change;
each has a number that says how much.

| What | How much | (a) As built | (b) What taking it would need |
|---|---|---|---|
| the kept answers of an unfinished chain of annotation requests | at most one window of each job that the start ends, at most four answers a window; only with `indexing.annotationContinuations`; the start logs the count (`chainsDropped`, U7.R8) | dropped; that window is asked whole again | the chain's rows are bound to the job, its run, its retry epoch and its profile (`migrations/031_annotation_provenance.sql:13-32`); a new job that resumes them needs their validation re-keyed. Not specified |
| the decisions of an ended run that had decided published content again: an owner's retry at the published revision, and under a release before U7 a run without a parent, or any run at an unchanged published last window, where the published decision has no content key | at most the ended jobs whose run holds a decision of its own at or below the last window of its source's published generation: a count in SQL at the time of the start | never taken for published content, which keeps its published decisions (U7.R11). Where the run's decision differs from the published one, the windows beyond the publication that the run had decided do not fit and are asked again | the new job would have to take the ended run's decision in the place of a published one, at the last window or below it. That replaces published annotations by those of a run that never completed: both reviewers found it in the first correction, and it is withdrawn |
| the decisions of a rebuild that the change interrupts | the members of the interrupted request that hold a decision: a count in SQL | not taken; the rebuild is asked for again and annotates again, as every rebuild does | a rebuild that continues across a change: the request would have to move to the new target with its members. Not specified |

**O11. Whether the command-line client falls back to the lexical mode when a search is refused.** *Decided by the
owner (Q444): "Fall back in both cases: during a hold and during a model change, a search without --mode shows
word-search results with a notice that says why (and, for a change, how far it is); built with the model-change
unit".* That is (b). The decision stands. It is built by a unit of its own, whose starting point is 15.2: the last
pass specified it as a requirement of U7, with failure codes of their own for the two refusals, its review did not
close it, and it left U7. Until that unit the two refusals answer `unavailable` (U7.R22; 2.4) and the client does
not fall back on them. The design's corrected 4.3 puts this to the owner with this document's questions. Today the
client falls back for a search whose mode was not chosen only on `model-transport`, `model-timeout` and `model-http`
(`cli/src/errors.ts:14-19`); a hold and the refusal of U7.R22 answer `unavailable`, and the user is told that word
search is not affected. (a) As it is: the user asks for `--mode lexical`. (b) The client falls back on these two
refusals as well: it needs a way to tell them from every other `unavailable`, which is a failure code of their own
or a field of the failure, a change of `chronicle/models` that C7 avoided; the MCP wire states "Search modes do not
silently degrade" (`Mcp.scala:232`) and stays as it is.

**O12. A start of U7 that retargets is a one-way step for the release** (3.2, C13). *Decided by the coordinator,
and told to the owner: (a), a one-way step taken after a backup; no undo in U7.* The decision can be taken back:
an undo can be built as a unit of its own before any rollout, and the rollout is a separate request in which the
owner decides.

**The first start of U7 is the change if the profile it resolves selects an owner under U7.R1.** That is so where
an earlier release adopted a manifest and left the owners on their earlier profile, and equally where the
embedding service reports another manifest for the first time at that start. A difference between the ledger's
current manifest and an owner's target is neither necessary for it nor sufficient (a target of another policy or
descriptor is not selected).

Every precondition of performing a change applies to that start. Where the model was changed under an earlier
release, the count and the backup precede the **retargeting**, that is, the first start of U7; they cannot precede
the change of the model, which has happened. The preconditions are those of U7.R28. Otherwise the first start of U7
changes nothing, and while no second embedding space of an annotation identity is registered U7 is rolled back like
any release (U7.R31). That gives the rollout its order: U7 is installed with the unchanged identity; the count is
taken, with the command of the unit of 15.1; then, after a backup, the model is changed.

After a start that retargets, a release before U7 must not be started on the database: it ends its server on a
reference that U7's jobs record, and it would annotate again every session that U7 queued to be embedded again;
and a process of such a release that is still running then is not held either (3.2). The first correction of
this document named an undo; it left exactly those references and jobs, and is deleted. The table is kept as the
record of what an undo would need.

| | (a) A one-way step, as built | (b) An undo that makes a release before U7 safe |
|---|---|---|
| What the operator does | takes a backup before a start of U7 that retargets; afterwards goes forward only, with U7 or a later release. Where no second embedding space of an annotation identity is registered, U7 can be rolled back like any release (3.2) | runs a script with every process stopped, then starts the earlier release |
| What it needs | nothing in the server; the operations text (U7.R28) | not specified, because it could not be made exact in this round. It would need: each owner's earlier target, which no row holds today, recorded by the retargeting; every job that is not `Complete` and whose run holds a reference that the earlier release cannot read given another run and, where unfinished, ended; every job that a retargeting queued, carried or made to continue a run ended under a code of its own; the owners' targets returned, so that the earlier release behaves as it documents after an adoption (2.3); and a rule for what a later start of U7 does with what is left |
| What it cannot give | – | once the embedding service is returned to the earlier manifest as well, a session that U7 has replaced is published under a profile that the earlier release cannot continue: its next revision is annotated again by that release, as an ordinary job without a parent. No script prevents that; only the backup does |

The coordinator decided (a) and told the owner; the rollout is a separate request.

## 12. Not established, and not covered

Not established by reading or by experiment:

- Read on the team's database since the second correction, in the second set of readings (the file
  `docs/drafts/20261205-0030-embedding-models/production-readings/README.md`, 2026-12-05 12:43 to 12:45 UTC) **[M
  22, M 23, M 24]**: 12,699 published sessions; 12,691 published at their head with the job of their owner's target
  `Complete`; 8 published below a head whose job is `Failed`, all `annotation-attempts-exhausted` at the stage
  `Annotation`, which is the class of O8; 36 jobs `Failed` at the head of sessions that were never published (jobs,
  not distinct sessions); 1,286 jobs `Failed` at their source's head in all; one job `Running`. The earlier versions
  listed these as not read.
- Read since the last pass **[M 32, M 33]** (the same file, 13:42 to 13:43 UTC): the profile registry holds 4
  profiles on one embedding space, and none of its 4 annotation identities has more than one space. **No second
  embedding space is registered on the team's database**, so by 3.2 the installation of U7 there is an ordinary
  release that can be rolled back, and the one-way step is the first start that retargets. The last pass listed
  this as not read. Of the jobs `Failed` at their source's head, 41 are under the owners' target: with the 8 of
  **[M 24]** in published sessions, the others are in sessions that were never published, and U7.R5 carries them.
- Not read, still, on the team's database:
  - everything that needs a walk by the matching rule (15.1): how many sessions 4.9 affects, and with it how many
    sessions a change embeds again and how many fail;
  - when the relocations of 4.9 were applied;
  - how many generations have no lineage; how many sessions have more than 100 windows; how many ended runs hold a
    decision at or below their source's published last window (4.6); the sizes of the tables that hold the
    messages (15.1);
  - whether `indexing.annotationContinuations` is on; the other settings of `indexing` but the claim order; the
    deployment's database limits (the statement, lock and idle-in-transaction timeouts).
- Every duration on the team's database: the creation of the vector index (3.5), the read of U7.R19, the
  retargeting, and the whole change (8.2). The experiments' times are of synthetic rows on a loaded host.
- That the server computes `K` equal to the stored hash for the windows of real sessions. Read here: the key's
  formula has had the same text since 2026-10-28 (`cc073634e`), and the fragment's JSON, the carried passage's
  JSON, the cut loop and the application of a decision have the same text at `3a13e3468` and at the base, but for
  how a message is fetched. Read by the first review: the hash function's history (`d81b43d7f` delegates and keeps
  SHA-256 over UTF-8). Read by nobody: the history of the JSON printer. Both reviewers concluded that an error
  here can only make a stored decision fail to match. The first case of U7.R10 in section 10 and O1's count
  would show a difference.
- That a recorded reference of the new kinds always reads (U7.R12) rests on the same recomputation giving the same
  result twice over rows that do not change; it was not run.
- What a release before U7 does with the references of a job that U7 ran is shown on stand-in rows only **[X**
  `unpublished.out`**]**; no release was run. That U7 writes nothing which a release before it cannot read while
  one embedding space is registered is no longer an inference: it is U7.R31, by construction of U7.R11, with its
  case.
- No experiment of this document runs a start beside a serving process. That such a start can be ended by a
  deadlock is established for every start **[V 2.4]** and was reproduced by the first review; whether the
  retargeting's own statements can close such a cycle through an owner's target row was not established (3.2).
- That a concurrent index build runs beside publications as PostgreSQL's documentation says (3.5).
- That `CREATE TABLE IF NOT EXISTS` with a foreign key asks for no lock on `ch_jobs` at a later start (U7.R31):
  inferred; the start holds that table by then in any case.
- How often a semantic leg is short after a change between spaces of equal dimensions (6.4).
- Of 6.7: everything beyond the rows it measured. The vectors of its experiments have no structure; the
  statements have no authorization sub-select; the vacuum of a shared graph, the insertions into either layout
  and the build of a profile's index were not measured at the team's size.
- How long the job's reads of a published decision take for a published head without an epoch: each of two
  statements reads and decompresses the head's whole snapshot once for each expected window (B12). Sized from stored
  rows, **[M 54]**: 3,115 such heads, 29,001 windows, windows times stored snapshot size 320 GiB in all and 73.6 GiB
  for one session. Not measured on the team's server, by a job or otherwise.
- The cost of the read of U7.R11 with continued runs: one probe by primary key for each link and window; not
  measured.
- The size of the word lists and their index, of the vector index at other dimensions, and of the embedding parts
  that failed jobs keep during a change (8.4).
- E2.R18 was read in the code of `agent/em-e2` at `e4625a60f` (2.4); no retirement of this unit's switches was run
  against it.

Not covered:

- The views of the dashboard, and the operation that carries U7.R23.
- A fallback of any client to the lexical mode during a hold or a change. The owner has decided the command-line
  client's (Q444, O11): a unit of its own, 15.2. And the numbers of a change's progress as data on a wire: the
  refusal carries them in its message (C7).
- The count before a change (O1): a unit of its own, 15.1; a precondition of performing a change (U7.R28).
- A fence for a process of the earlier identity; the preconditions of 3.2 and 7.3 stand in its place (O9).
- The text leg of the search's hybrid mode for a session of another space (O6).
- One vector index for each profile: specified as an alternative in 6.7 and not built (O7).
- The kept answers of an unfinished annotation chain across a change (O10).
- A downgrade below U7 after the one-way step, an undo, and a deployment in which a process of an earlier release
  runs beside U7 (3.2, O12).
- The storing of new vectors as 2-byte floats: decided by the owner (Q439), built by a unit of its own
  (U7.R29).
- The recovery of the profile ids of model identity v1 (O1, option (c)).
- A uniform verification by U7.R10 of today's own-profile path, the lookup by content key and the first way of
  U7.R12: to be considered after the counting command of O1 has shown the recomputation on real sessions (4.5).
- The removal of earlier views, or a limit in time for them (D8).
- The conversion of the stored vectors of the existing archive, which the owner's answer excludes (O5).
- The change of the embedding space on the ClickHouse store (U7.R27).
- A change of the annotation identity: it stays "Switch without backfill" or "Rebuild archive index".

Given up in the last pass, with the lookup by position for a job that is not of another space (U7.R11):

- A job of its publication's own profile asks the annotation model again for a window whose published decision
  has no content key, as it does today. Such decisions are those accepted before migration 027: 80,790 of 185,572
  **[M 04]**, in 3,627 of the published sessions **[M 07]**. For a session with a parent that is at most the
  parent's last window, when the append left its input unchanged; for a publication without a parent it is every
  such window. Each is asked once: the row that the job then writes has a content key. After a change this is so
  as well, where the row that the session's generation holds by reference has no content key (U7.R18). The
  earlier versions took those windows by position.

## 13. Where the design, the feasibility reading and this document's earlier versions are wrong

Design, `docs/drafts/20261205-0030-embedding-models.md`, as first written. Its sections 4.3 and 4.4 were corrected
on the line on 2026-12-05 (`198267efc`) by what this list and its review found; the list stays as the record of
the first version:

1. 4.3, step 2: "the projection at start queues everything to be embedded again (the existing mechanism of 2.2)".
   That mechanism is the shared index's, of the other three services. Chronicle's start queues no job: it fills
   claim-order values, ends jobs of older revisions and backfills the archive projection
   (`PostgresLifecycle.scala:142-144`, `:178`; `migrations/001.sql:18-19`). U7.R5 makes the jobs.
2. 4.3, step 3: "clients that chose the mode by default fall back to lexical, as they do today". The command-line
   client falls back on three codes of a failed query embedding and not on `unavailable`
   (`cli/src/errors.ts:14-19`), which is what a hold and the refusal of U7.R22 answer.
3. 4.4: "the publication validates every window's decision against the source again", given as one of the facts
   that make the mechanism possible. The validation is of shape and of the text's bytes (4.4 of this document); it
   does not tie a decision to its content.
4. 4.4: the decisions without a content key are matched "by the window's position and the input hash recomputed for
   the earlier run, which holds no key that the new job cannot derive". True for a run whose job has the profile id
   it had; the hashes of a run of a job that was relocated from model identity v1 hold a profile id that no stored
   row names (4.9).
5. 4.4: the lines `Database.scala:719` and `IndexCheckpoints.scala:108` are `:729` and `:107` at the base.
6. 4.4: "Semantic and hybrid search stay refused for a reader until everything that reader can see is embedded
   again (the existing check, per reader)". The existing check would refuse for ever for a session that fails or
   has no job; it is replaced (U7.R19, U7.R20).

Feasibility reading, `…/chronicle-reembed-feasibility.md`. Its line numbers are of an older tree
(`PostgresLifecycle.scala:107` is `:146`; `Database.scala:719` is `:729`).

1. "reuse of the published lineage's decisions whatever their profile": only of a profile of the same policy and
   descriptor (U7.R1, U7.R11). A decision of another annotation identity is never taken.
2. "An ordinary root switch retires only the old generation's search rows": search rows only, as it says, and of
   more than that generation: the switch queues the generation and its whole lineage, every version's search rows
   (`Database.scala:877-879`; `PassageStorage.scala:126`; `E2:PassageStorage.scala:382-392`).
3. Its unknown, "how many published generations rest on checkpoints without a content hash", was counted **[M 07]**
   and is not the number that decides: a decision without a content key matches unless its run accepted it under
   a v1 profile id (4.9).
4. "about 64 GiB of permanent embedding checkpoints": E1 removes a job's parts after its switch.

Right as read, and relied on: the three places that block reuse (4.5); that the annotation input and the cutting of
windows do not depend on the embedding configuration (4.2); four source passes with the default horizon (8.1); that
equal dimensions share one vector index and other dimensions do not (6.4); that `SearchResult` has no count of
sessions that are not indexed (O4).

The brief of this unit names "shared sessions since migration 034" among what decides a reader's view. Migration
034 moved the browser's sign-in sessions to the shared account tables (`PostgresLifecycle.scala:22-24`); a reader's
view of archived sessions is its own and those of owners it shares a group with (`Database.scala:272`), as before
it.

This document's first version (`7195b5387`), as its review found it:

1. U7.R10, way (b), took a decision that a reference names on the reference's own input hash and the named row's
   output hash. Migration 027 lets a reference name a decision of another input, and that decision was then taken
   for a text it was not made for. The argument of 4.3, point 3, rested on how the server records a reference,
   not on a check.
2. A job that the start ended took its accepted and unpublished decisions out of reach of its successor: a new
   job, a new run, and a lookup by the job's own coordinates or by a key that holds the profile. 4.6 called the
   windows concerned "pending work … which the job under the earlier profile was going to do".
3. Not seen by the review, found while correcting 2: the same loss for decisions in the runs of a session's
   superseded jobs, which today's lookup by content key gives a job of the same profile, and for every decision of
   the earlier profile once a session's head moves during the change.
4. 3.2 and 7.3 let a process with a declared identity go on serving semantic search after another start had
   retargeted, with no refusal and no stated precondition.
5. U7.R21 said that no vector of another space is compared. Through an index of one dimension it is compared and
   then rejected.
6. 3.3 argued from the order of row locks that the retargeting meets no deadlock, and section 12 listed the
   opposite as not established. A start beside a serving process can be ended by a deadlock over table locks.
7. 6.3, U7.R20 and case N16 said that a waiting session is in no hybrid answer. The archive search's Hybrid mode
   finds it by its words.
8. U7.R5 carried the failure of a job whose head is published, which embedding again cannot repeat; and 6.3
   compared every waiting session with one "whose indexing failed or has not run", which is false for a published
   session that the semantic modes serve today.
9. 4.9 and O1 gave 3,627 as the bound of the sessions of model identity v1; the retirement's document bounds them
   at about 2,650.
10. U7.R8's line was logged only by the start that retargeted and only after its last phase: a failure in between
    lost it.
11. Mutation T12's second half could not fail; 8.4 called a subtotal the peak; the cases named for U7.R6 and
    U7.R29 could not fail without their requirement.
12. `E1:PostgresLifecycle.scala:84-94` was a line of the merged start, not of the commit that the table names;
    and "U7 needs no migration".

Its first correction (`5636e64d7`), as the second review found it:

13. U7.R11 asked a run that the job continues before the published decision from the published last window on,
    and after it below that window. At the published revision an owner's interrupted retry or rebuild then
    replaced a published annotation, and below the last window an unpublished decision could stand in for a
    published one that is not verified. Section 0 said the opposite.
14. U7.R5's table had no row for a `Complete` job whose head is not published under the deployment's annotation
    identity, and the statement queued a job for it, which would have asked the annotation model for a session
    with no pending work.
15. U7.R31 named an undo that dropped the two tables and left the references on which a release before U7 ends
    its server. Found while correcting it: with the published decision looked up by position for every job (C5
    as it was), a job of U7 recorded a reference to a decision without a content key on a database where no
    space had changed, so that installing U7 was itself a step without a way back.
16. 4.6 said that the annotation model is called only where no run of the session holds a decision, against its
    own list; mutation M31 could not be caught by any case; `decision-read.sql` bounded its walk at 16 links and
    tested the session after the walk, neither of which U7.R30 states; 6.7 read two single vacuums as a rate and
    the table's autovacuum setting as a count of vacuums; 4.5 cited migration 013 for the protection of a
    revision's envelope, which is migration 024's.
17. O9 informed the owner that the dashboard's view is not built, where the owner's answer Q421 makes the
    dashboard's progress part of the answer.

Its second correction (`59dfae8bf`), as the last check found it:

18. The lookup by position that it kept for a job of the published generation's own profile, where the
    generation holds a window by reference, copied the reference into the new run. With one registered space, in
    a state that the schema permits and no writer produces (a published reference to a decision of the same
    profile without a content key), that is a reference on which the release before U7 ends its server. So "U7
    can be rolled back like any release while no second space is registered" did not hold in every state of the
    rows, and 3.2 argued it from the references that writers produce (review A-3).
19. 3.2 forbade starting a process of an earlier release after the one-way step, and said nothing of one that is
    still running at it. A process of the release with the identity unit that has itself adopted the new
    manifest is not held; it claims the jobs that U7's retargeting queued and annotates them (review A-3).
20. U7.R28 listed the backup among the preconditions of "performing a change", and section 0 and O12 spoke of "a
    changed manifest" only, while 3.2 said that the first start of U7 on a database where an earlier release had
    adopted is the same step: an operator in that state would have installed U7 without the backup (review
    B-3).
21. Mutation M14 changed nothing where the published row has a content key, and mutation M24, as a mere exchange
    of two steps, changed nothing at all (reviews B-3 and A-3).

Its last pass (`a56797bc5`), as the last check found it (review A-4):

22. The guard of U7.R11 and U7.R12 was "the claim's profile is the only registered profile of its policy and
    descriptor". The schema permits two profiles of one policy and descriptor on the same space
    (`migrations/007_owner_profiles.sql:5-10`); in that state the guard did not hold although no second space is
    registered, and U7.R31 promised a rollback there. The guard is "no second distinct space of the claim's
    annotation identity". And the text named one difference for a job that is not of another space once a second
    space is registered, where there are two.
23. 3.2 and its repeats said that the first start of U7 is the change "where an owner's target is of another
    embedding space than the ledger's current manifest". That difference is not sufficient, since a target of
    another descriptor is not selected (`retarget.sql:8-10`), and not necessary, since the embedding service can
    report the new manifest for the first time at that start (`main:EmbeddingIdentity.scala:155-160`). And for a
    change that an earlier release had adopted, the count was said to precede the change of the model, which has
    happened.
24. The count before a change, added as U7.R32, was said to answer the same for every space that is not
    registered; it does not, for a publication under an unregistered profile. It counted a disabled owner's
    sessions as verified, and its one snapshot was not bound to the connection that the message reader uses.
25. The fallback, added as U7.R33, gave the hold's code to every `model-identity` error of a query embedding. An
    answer without the bound manifest's stamp raises that error while nothing is held.

## 14. Changes after review

Two independent reviews read the first version (`7195b5387`). Both confirmed, and this version does not reopen:
that for a decision which a run holds itself the recomputed input hash can only fail to match and never match
another window; the limit of 4.9; the place of the retargeting in the start's first transaction; that the
predicate of U7.R19 covers a reader's view; the publication as a root; and E1's and E2's conditions. The
corrections follow the coordinator's list K1 to K10 and its rulings.

| | What was wrong | What changed |
|---|---|---|
| K1 | A published reference was trusted for the input of the decision it names (review A, a state that migration 027 permits) | U7.R10 defines when a stored decision is verified for an input, by the hash recomputed for the run that holds it, and requires it of the decision a reference names as well, with that decision's session and annotation identity. U7.R12: the read of a run's own reference verifies the named decision; today's content-key check stays as one of two ways and the section says what it adds. One experiment (`unpublished.out`, K1); cases N20 to N22; mutations M19, M21, M22 |
| K2 | The decisions that an ended job had accepted and not published were lost to its successor (both reviews) | U7.R30 is new: the retargeting records which run each new job continues. U7.R11 has the order of the sources and why a later one cannot take what an earlier one holds, and its lookup by content key asks every profile of the annotation identity (found while correcting: section 13, 3). U7.R13 and 4.6 are corrected; 4.6 names what is still not taken (O10). U7.R31 is new: the migration. 4.7 answers E1's condition for references to decisions of an ended run. 7.1 and 7.2 say what a third space and a return do to the chain. Experiments `unpublished.out`; cases N23 to N27 and those of U7.R30; mutations M23 to M32 |
| K3 | A published session left semantic answers for a failure that embedding again does not repeat (review B) | U7.R5: a job of a published head is queued whatever the state of the job it replaces. A failed job of a head ahead of its publication stays carried: O8 lays out the three options that the job model permits, none of which meets decisions 1 and 5 without a new mechanism, and what must be counted. 6.3 says what such a session was before the change. Case N28; mutations T5, T13 |
| K4 | "No vector of another space is compared" was false (review A) | U7.R21 and N17 say what is guaranteed: returned, ranked, counted. 6.4 says what a scan visits and what that costs. 6.7 evaluates one index for each profile against one for each dimension, with two experiments, and specifies it as an alternative; neither is clearly better as a change inside this unit, so O7 puts both to the owner |
| K5 | A serving process of another identity was not considered (review A; review B's N4) | 3.2: the start that adopts is the first step of restarting every process, with what a process of the earlier identity refuses meanwhile. 7.3: the precondition of a declared identity. U7.R25 and U7.R28 carry both into the operations text. No fence; O9 |
| K6 | The archive search's Hybrid mode was described as the search's (review A) | 6.3 has the table of every route and mode and of a negated operand; U7.R20, U7.R21, N16 and mutation S11 follow. The correction file's "lexical leg of MCP hybrid" is not so in the code (`Search.scala:360`); the section says what the code does, and O6 names the change that would make it so |
| K7 | The start's known limit was denied by 3.3 (review A) | 3.2 cites the retention specification's 2.4, says where the retargeting's own statements stand in it, and says that an ended start has written nothing and that the next start retargets. The argument of 3.3 and the item of section 12 are replaced |
| K8 | The start's line could be lost (review B's N3) | U7.R8: the retargeting writes a record in its own transaction, and every start that succeeds logs the latest record |
| K9 | C6 bends Q421; O1 and C7 were incomplete (review A's answer 8; review B's N2) | O6 puts C6 to the owner with the alternative, what each costs, what a negated operand does and how many sessions it may concern. O1 has the tighter bound with its derivation and what recovering the v1 profile ids needs. C7 and O9 say that Q421 names the dashboard |
| K10 | Notes | T12's second half is removed and U7.R7 no longer requires an order that cannot be observed; 8.4's 63 GiB is a subtotal, with what it leaves out; U7.R6 and U7.R29 are held by review, with the reason; section 10 has the cases and mutations of K1 to K3; section 13 lists the first version's errors |

The requirement numbers of the first version are kept. Two are new and stand where they belong: U7.R30 after
U7.R5, U7.R31 in section 9. After this round the negative cases were N1 to N28 and the mutations M1 to M32, S1 to
S11 and T1 to T14; the open questions O1 to O5 were kept (O1 and O4 restated) and O6 to O11 were new.

Not done as the correction file words it: K6's "lexical leg of MCP hybrid" (the code differs, above). Added
beyond it: the lookup by content key over the profiles of the annotation identity (K2), without which the ruling
would hold for the run that the start replaced and not for the session's other accepted decisions; and O11, which
the design's corrected 4.3 promises to put with this document's questions.

**Second round.** Both reviewers checked the corrections (`5636e64d7`). They closed their first-round findings in
what U7 adds, confirmed the pointers of U7.R30 through a second retargeting, a third space and a return, and
confirmed the deviation from K6. Three findings were new and blocking; the coordinator's list is K11 to K16. The
rule of this round: the correction that removes a case is preferred to the one that adds a rule.

| | What was wrong | What changed |
|---|---|---|
| K11 | A continued run's decision was preferred at the published last window, and could stand in for a published decision that is not verified (both reviews) | U7.R11: the published decision comes before every other run's, at every window; a run that the job continues is asked only for a window that is not of published content. U7.R13: an expected window takes the run's own work or the published decision, or the job fails. Section 0 is true again. 4.6, 4.8, 4.9 and O10 say what is then not taken. `unpublished.out` again, with a session whose owner's retry had decided published windows again. Cases N23, N29; mutations M14, M24 to M26 derived again |
| K12 | U7.R5 queued a job for a `Complete` one whose head is not published under the deployment's annotation identity (review A) | U7.R5: the table has the six combinations, and that one gets no job; `retarget.sql` and `retarget.out` with the reviewer's state. Case N30; mutation T15 |
| K13 | The undo left what ends a release before U7, and that release would annotate again what U7 queued (review A; the coordinator) | **The undo is deleted.** 3.2 states the one-way step, what happens otherwise and why no start before it is one; U7.R28 and 8.5 carry it as a precondition of a change, with a backup; O12 puts it to the owner; C13. To make the step begin where the coordinator's text puts it, C5 is narrowed: a job of the published generation's own profile takes a published decision by position only where the generation holds it by reference (U7.R11, step 2). `unpublished.out` shows the references of a job that U7 ran as a release before U7 reads them. Mutation M33; U7.R31's case |
| K14 | Today's acceptance by content key rests on the server's writers, not on the schema (review A blocks; review B notes; the coordinator: not U7's) | No rule changes. 4.5 says what the two acceptances rest on and that everything U7 adds is verified by U7.R10; section 12 lists a uniform verification as not covered |
| K15 | Notes of both reviews | U7.R30 no longer tests the session of a named run, N24 says what is not taken, and M31 is removed; 4.6's sentence is replaced; `decision-read.sql` follows each run once, with no bound and no test that U7.R30 does not state; 6.7 calls its two vacuums single observations; 4.5 cites migration 024's trigger |
| K16 | The dashboard's progress was information, where Q421 makes it part of the answer (review A) | U7.R28 and 8.5: a precondition of performing a change on a deployment, unless the owner waives it for that change; O9 keeps the item |

The requirement numbers were kept; none was new in that round. After it the negative cases were N1 to N30, the
mutations M1 to M33 without M31, S1 to S11 and T1 to T15, and the open questions O1 to O12.

**Last pass.** Both reviewers made their last check (`59dfae8bf`). Reviewer B: sound, with two notes. Reviewer A:
K11, K12 and K14 to K16 closed, two cases open under K13. There is no further correction round of the matching
rule: what was open is closed by taking something out of U7, and the rule for a job of another embedding space
(U7.R10, U7.R11 for such a job, U7.R13) stands as both reviewers closed it. This pass also records what the owner
and the coordinator have decided since, and adds the two requirements that those decisions bring. For it the
line's head was merged into this branch (the header).

| | What it is | What changed |
|---|---|---|
| K17 | The lookup by position for a job that is not of another space leaves U7 (review A-3's second case: a state that the schema permits in which the path copies a reference that the release before U7 ends its server on) | The choice C5 is removed from section 1. U7.R11: step 2 is of a job of another space and of no other job; under a guard, the read is the code of the release before U7 and nothing else (the guard of this pass, "the claim's profile is the only registered profile of its annotation identity", is replaced by K22's, below). U7.R12 the same for the read of a reference. U7.R31 states the consequence once, as a requirement with its case: with one space registered, U7 writes no checkpoint and no reference that the release before it would not write. 4.5 says why, what a job of its publication's own profile does, and what the lookup by content key over the profiles of the annotation identity (C11) does for it when a second space is registered. U7.R13, U7.R18, 4.6, O9 and section 10 follow; section 12 says what is given up. Mutation M33 is removed; M34 to M36 are new |
| K18 | No rolling upgrade across U7; when the first start is the change (review A-3's first case; review B-3's first note) | 3.2: the first start of U7 is made with every process of an earlier release stopped, and none is started afterwards; when that start is the change (the sentence of this pass is replaced by K23's, below); what a running process of an earlier release does otherwise; and the database that holds a second space before U7 is installed. Section 0, U7.R28, 8.5 and O12 say the same in the same words. O12 is the coordinator's decision |
| K19 | The owner's answers, the coordinator's decisions, and the two requirements they add | Section 1 and section 11 record each point: O6 with O8 (Q445), O5 (Q439), O11 (Q444) by the owner; O1, O2, O3, O4, O7, O10 and O12 by the coordinator. **U7.R32** (8.6): a read-only command of the server that counts, before any change, what a change does to each owner's sessions, by the job's own code; choices C14 and C15; the first precondition of U7.R28. **U7.R33** (6.8): the two refusals get failure codes of their own, and the command-line client falls back on them for a search whose mode was not chosen; no member of the generated model changes; choice C16; U7.R22's code follows. U7.R29 says what the unit of Q439 changes and that E2's statements are that unit's. Cases N31 to N36; mutations W1 to W5 and F1 to F5 |
| K20 | Mutations that could survive (reviews B-3 and A-3) | M14 is of an expected window and its case has the published decision without a content key (N29, third place). M24 is the taking of a continued run's decision for published content; the mere exchange of steps 2 and 3 is said to be no mutation, with the reason |
| K21 | The second set of readings of the team's database | 2.1, 6.3, 8.4, O6, O8 and section 12 have its numbers with the files as their source; section 12 says what is still not read: everything that needs the walk of U7.R32, and whether a second space is registered |

Requirement numbers were kept; U7.R32 and U7.R33 were new in that pass, with the cases N31 to N36, the mutations
W1 to W5 and F1 to F5 and the choices C14 to C16. The closing pass moved all of them to section 15.

Not done as the task of the last pass words it, and why:

- K17 asks that a job of its publication's own profile take decisions "exactly as the release before U7 does".
  That holds exactly where no second embedding space of its annotation identity is registered, which is the
  condition of the requirement that K17 states. Where one is registered, such a job's lookup by content key also
  asks the other profiles of its annotation identity (C11), and a job that continues a run asks that run for
  windows beyond its publication (U7.R30), as both reviewers closed them. Without the first, every session would
  pay one annotation call at its first append after a change for a window that today's lookup finds. 4.5 states
  it.
- K18 says that otherwise the first start of U7 "changes nothing and can be rolled back". The exact condition of
  the rollback is that of K17, the registered spaces, and not the absence of a retargeting: a database that
  holds a second space of an annotation identity before U7 is installed is in neither of K18's two cases, and
  whether the team's database is one was not read (3.2, section 12).

**Closing pass.** Reviewer A checked the last pass once more (`a56797bc5`; review A-4): its points on the
mutations and on the readings are closed, and it found no earlier case reopened. Four points were open. By the
rule fixed before that check there is no further correction round and no further review: an open point of K17 or
K18 is narrowed by the coordinator from the reviewer's exact sentence, and a new requirement that does not hold
leaves U7 for a unit of its own. This pass is mechanical. It adds no rule, no mechanism and no requirement; the
line's head was merged for it once more (the header).

| | What it is | What changed |
|---|---|---|
| K22 | K17's condition narrowed (review A-4, point 1): the guard is "no profile of the claim's policy and descriptor is registered on another embedding space than the claim's (no second distinct space of its annotation identity)" | The guard in 3.2, U7.R11, U7.R12, 4.5, U7.R27, M34 and M35. A second profile of the same policy and descriptor on the same space changes nothing of a read. So that this holds, "a job of another space" is said by the space where it was said by the profile (2.2; U7.R11, step 2; U7.R13): the two differ only in that state. 4.5 and O9 name both differences for a job that is not of another space once a second distinct space is registered: the lookup by content key also asks the other profiles (C11), and a job that continues a run after a return reads that run's decisions (U7.R30). U7.R31's case and `same-profile.out` have the state of two profiles on one space. The condition of the rollback, no second embedding space of an annotation identity, and the statement of 3.2 stand |
| K23 | K18's sentence narrowed (review A-4, point 2): the first start of U7 is the change if the profile it resolves selects an owner under U7.R1 | The sentence and the order of the preconditions are the coordinator's, in section 0, section 1, 3.2 (twice), 8.5, U7.R28, O9 and O12; the row of K18 above points here |
| K24 | U7.R32 leaves U7 (review A-4, point 3): the count before a change is a unit of its own | 8.6 with the requirement, its choices C14 and C15, its cases N31 to N33, its row of 10.2 and its mutations W1 to W5 are in 15.1, under the reviewer's points. U7.R28 keeps the count as the first precondition of performing a change, in the coordinator's words; sections 0, 1, 2.1, 3.2, 4.9, 6.3, 8.5, O1, O6, O12 and 12 point to 15.1; U7.R24 and U7.R27 no longer name it |
| K25 | U7.R33 leaves U7 (review A-4, point 4): the command-line client's fallback is a unit of its own; the owner's decision Q444 stands | 6.8 with the requirement, its choice C16, its cases N34 to N36, its row of 10.2 and its mutations F1 to F5 are in 15.2, under the reviewer's point and the observation about `main`. U7.R22 answers `unavailable` again, with its sentence and its progress (6.2, 6.5); sections 0, 1, 2.4, 9, 10, O11 and 12 point to 15.2 or no longer name it |

**After the build plan** (2026-12-05; `docs/drafts/20261205-0030-embedding-models/u7-build-plan.md`, its section 4;
the coordinator's rulings). The plan compared the document with the tree after four more units had landed and
found sixteen differences; two change a sentence here, and no requirement:

| | What it is | What changed |
|---|---|---|
| B1 | The plan's D10: cases of three contracts (their ClickHouse legs too) and 18 test doubles call `windowWork` with a decision's key and expect today's reuse, and `WindowReuseContract` is to hold unchanged (10.2) | U7.R11's sentence on `windowWork`: it is not changed for any key; the decision's read is a member beside it |
| B2 | The plan's D14: a failed job's lane waits the failure back-off | 8.2 lists it |

**During the build** (2026-12-05; slices S3, the start that retargets, S4, the read of a window's decision, and
S5, the job).
Sentences that said of the existing code what it does not do, or left a reading open; cases of the slices observed
them, and no requirement changes:

| | What it is | What changed |
|---|---|---|
| B3 | 3.4 said that a pending "Switch without backfill" applied after the start is refused `conflict`. A case in `OwnerProfileSwitchHttpTest` observed `unavailable` after one retargeting start, and `conflict` only after a return: `plan` checks the space before it compares the selection | 3.4's sentence gives both codes and when each is answered; the rebuild's preview is `conflict` as written (a case in `ReindexCohortTest`). Either way the selection is not applied, which is what U7.R6 holds |
| B4 | U7.R13's line: the parenthesis on `verified` could be read as "the named decision's input hash matched", whatever job the decision is of. Slice S4 built `named` as "the named decision is verified for the input" (U7.R10's three conditions): a reference to a decision of another session or annotation identity whose hash matches, a state that only a fixture writes, reads `input` | The parenthesis says what each value means, as built. The other reading would cost two more joins in the read of a reference for a state no writer makes |
| B5 | U7.R13's line did not say what it prints where the published chain is not whole | `governingVersion=none stored=none verified=none`: no version governs, nothing was compared |
| B6 | U7.R11, step 4, gave the candidate's content key as a hash of the input for every key. Slice S4 asks the lookup only for a key that carries a content hash, as `windowWork` does; the two agree for every key the worker builds | Step 4 says so |
| B7 | U7.R7 said that the start reads the index's state and the table's size, once. After unit G1 (the start gates of migrations 017 and 038, from the review of group 1) the gate of the vector index is asked twice, in the start's own schema: before the first migration and immediately before the build. The build log of slice S5 has what holds the table between the second ask and the build (the locks of migrations 002 and 028, observed) | U7.R7's first paragraph says so; a table that grows across the bound between the two asks is refused at the second, which is a stated behaviour the first version did not have |
| B8 | U7.R29 listed "the type a parameter is cast to" among what `StoredVector` holds. Group 1 built it; no statement of the unit read it, and by the coordinator's ruling for the end of slice S5 it was removed | U7.R29 says what the object holds, and that the type of a parameter's cast stays in the statements' own texts until the unit that changes the stored form |

**During the build, the third group** (2026-12-06; slice S6, search during the change). As above: what a case of
the slice observed, and the sentence that now says it; no requirement changes.

| | What it is | What changed |
|---|---|---|
| B9 | U7.R19 names two refusals of the read (`unknown`, with today's text; `pending` above 0, with the text of U7.R22) and no order between them. Slice S6 built the check of `unknown` first (`IndexProfiles.scala`, the two checks in that order; case N18 at a moment when a session is also pending) | U7.R19 says so: where both hold, the refusal is `unknown`'s. Waiting does not end that state, and the two numbers of U7.R22 would tell the reader that it does |
| B10 | In a store too small for a short first pass the archive's exact leg does not run, so in the contract's N17 the mutation S10 on that leg's statement changed nothing. Slice S6 added a PostgreSQL case in which two hidden sessions hold `CandidatePolicy.efSearch` pieces each and the first pass is of one batch | 10.3's row of S10 names what fails for each statement: N17, and for the archive's exact leg N17 with a short first pass (PostgreSQL), the only case that fails there |
| B11 | U7.R27's sentence on the memory model named the search's third check alone. Its second check, of the reader's own target, asked the process's catalog ("a profile that this process executes") where PostgreSQL asks the registry: the same set until a store could start under another configuration (slice S3). An owner whose own target is a registered profile of another space was then answered on PostgreSQL and refused in memory, against U7.R20. Slice S6 made the memory model ask its registry (N16's case asks as that owner) | U7.R27's sentence names the check of the reader's own target with the refusal. No rule of a store changes. Not changed and said here: the memory search still takes the dimensions of a query and of a piece from the first configuration; every space of the memory legs' fixtures has 3 |
| B12 | A cost of the job that the build did not measure, found by the measurements of the count before a change (unit U7c) and sized by production reading 54: for a published head WITHOUT an epoch, the chain's statement and the statement of `verified` (`PublishedDecisions.scala`: `coalesce(r.envelope->>'digest', r.snapshot->>'digest')`, at three places) each read and decompress the head's whole snapshot to take its digest, once for each expected window. The team's database has 3,115 such published heads with 29,001 windows; windows times stored snapshot size is 320 GiB in all and 73.6 GiB for one session, twice that for the two statements; one statement reads at most 88 MB stored. | **No requirement changes and no code of this unit changes.** The cost is of time and of the server's cache during a change, not of a result: each statement is far below its bound, and a head with an epoch reads its digest from its envelope. Recorded in section 12 as not measured on the team's server; the measurement of U7.R26 has such a head among its sessions. The count before a change reads these values once a session (its own specification); the same for the job is a later unit's, if U7.R26 shows that it matters. |
| B13 | U7.R28's paragraph on the vector index after the stored form changes ends: "two later spaces of equal dimensions, both stored so, share one again". The specification of that later unit (`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md`, SV.R2) gives every space registered from that unit on an index of its own, whatever its dimensions, so no two such spaces share one. Found by the author of slice S8 when the two documents first stood in one tree. | **The clause is withdrawn.** What U7.R28 requires of the operations text for this unit stands: this release's behaviour for two spaces of equal dimensions (one graph for a dimension, what U7.R21 guarantees of it and what not, the rebuild of the index). Of the later unit the text says only that it is not built and that a new space's vectors will then have an index of their own. No code changes. |

The other differences are rulings on the build and on the test fixtures and change no sentence of this document:
the citations are read by their text (the lines moved); the fixtures of the PostgreSQL suites kept the profile
registry from case to case, so "one space registered" was no state a case had, and their reset now removes what
a case registered; five more existing cases than the two named in 6 assert what U7 replaces and are rewritten
with the requirement's number beside each changed assertion.

After the closing pass: the requirements of U7 are U7.R1 to U7.R31; the negative cases N1 to N30; the mutations
M1 to M36 without M31 and M33, S1 to S11 and T1 to T15; the choices C1 to C13 without C5; the points put to the
owner O1 to O12, each with its decision. No number is used again.

## 15. Not part of U7: starting points of two units of their own

The two texts below were U7.R32 and U7.R33 of this document's last pass. The last check did not close them, and
by the rule fixed before that check each left U7 for a unit of its own (section 14, K24 and K25). They are kept
here as they were written, with their choices, cases and mutations, under the numbers they had; nothing in
sections 0 to 13 requires them. The owner's and the coordinator's decisions that they answer stand (section 11:
O1 and O6 for the count, O11 for the fallback).

### 15.1 The count before a change (unit U7c)

Specified in this document's last pass and not closed by its review; not a requirement of U7. The unit that
builds it writes its own specification from this text and answers:

- The answer depends on which profile is registered for a publication under an unregistered profile
  (`migrations/001.sql:12`: a generation's profile has no foreign key). In the reviewer's probe on the
  retargeting's statement, registering that profile as the destination gave such a session no new job, and
  registering another gave it the carried failure. So the text's "the same for every embedding space that is not
  registered" does not hold.
- An owner that is disabled is counted as `verified` although its job is never claimed
  (`Database.scala:459-463`).
- The reads of one snapshot must be bound to the command's own connection: the reader that the job's windows use
  opens transactions of its own (`RevisionContent.scala:126-136`).
- The snapshot and its table locks last the session and not the walk.
- A read that times out gives `notWalked` and an incomplete count.

The coordinator's decision on O1: the sessions are counted before any change (section 11).

**The text that was U7.R32: a read-only command of the server counts what a change would do.**

*Invocation.* `chronicle-server count-embedding-change CONFIG.json`, beside `migrate` and `reseed-claim-order`
(`main:Main.scala:25-38`, `:44`). It takes the configuration that the server has and nothing else. It resolves
the embedding identity as every command does (`main:Main.scala:104-119`: for a reported block it asks the
embedding service with no transaction open, for a declared one it reads the block), and so has the deployment's
profile. It is no start: it runs no migration, takes no start lock, records no adoption and tells nothing of the
ledger, as the reseed does not (`main:Main.scala:32-38`). It reads no table of U7.R31, so it answers on a
database that no start of U7 has migrated: that is the state in which the first start of U7 is the change (3.2).

*What it counts* (choice C14). The retargeting that the next start would make:

- `pending`: where U7.R1 selects at least one owner for the deployment's profile (the service reports another
  manifest already, a declared block was edited, or an earlier release adopted without retargeting), exactly that
  retargeting: the rows of U7.R5, evaluated on stored rows as the start would evaluate them now. The profile's
  policy, descriptor and embedding space are those of the configuration: where no start has registered the
  profile yet, the command registers nothing.
- `new-space`: where U7.R1 selects no owner, which is the state before a change, with the unchanged identity: the
  retargeting to a profile of the deployment's annotation identity on an embedding space that is not registered.
  For it U7.R1 selects every owner whose target is a registered profile of that annotation identity; no source is
  "published under the deployment's profile at its head"; and no job of the new profile exists. The answer is the
  same for every embedding space that is not registered: nothing that U7.R5 or the walk reads depends on the new
  profile, since the key of U7.R10 is of the run that holds the decision.

Each live source of a selected owner is in exactly one class:

| Class | The source |
|---|---|
| `noJob` | gets no job by U7.R5: its head has no job under the owner's earlier target; or that job is `Complete` and the head is not published under the annotation identity; or, for `pending`, it is published under the deployment's profile at its head. Also a source that is a tombstone when its unit of work reads it |
| `carriedFailed` | the last row of U7.R5: its job is `Failed` and its head is not published under the annotation identity |
| `nothingExpected` | gets a queued job that has no expected window (U7.R13): the session was never published under the annotation identity, or its head is of another epoch than its publication. Pending indexing work, as it is today |
| `verified` | gets a queued job with expected windows, and each of them takes a verified decision: the session is embedded again from its published decisions |
| `unmatched` | gets a queued job, and one of its expected windows takes no decision: the job fails `annotation-decision-unmatched` there. Counted by the reason at the first such window |
| `faulty` | a decision that the walk takes cannot be read: its value does not hash to its output hash, does not decode, or cannot be applied to its window. A job ends the worker with `internal` there (`IndexCheckpoints.scala:93-97`; `main:Models.scala:264`, `:611`) |
| `notWalked` | its unit of work failed by a failure of the database: a timeout, a lost connection, a deadlock's victim |

The reason of an `unmatched` session is what the job's line of U7.R13 says of the same window: `chain`, the chain
of the published generation is not whole (U7.R9); `absent`, `stored=none`; `own`, `stored=own` and the row's
input hash is not the one recomputed for it, which is the case of 4.9 and also that of a row accepted for another
input; `reference`, `stored=reference` and the reference's own input hash, the row it names, that row's output
or that row's verification fails.

*The walk.* For a source that gets a queued job the command walks the windows that U7.R13 expects for that job,
in their order, as phase W does (`main:Models.scala:595-621`): it cuts the next window from the source, builds
its input from the window's source and the carried passage, asks for the published decision of U7.R10 at the
window's index, applies the decision to the carry and goes on. It stops at the first window that is not expected,
at the first that takes no decision, and at the source's end. It has no run, so step 1 of U7.R11 holds nothing
for it; steps 3 and 4 are not asked for an expected window; it calls no model and embeds nothing. What a job does
beyond its expected windows (a run that it continues, the content key, the annotation model) is pending work and
is not walked.

*Nothing is recorded.* No checkpoint, no reference, no job, no target, no row of the ledger, of U7.R30 or of
U7.R8, and nothing outside the database. Every unit of work is a transaction that the command sets read-only, at
the isolation level REPEATABLE READ, before its first statement, as the previews do (`Auth.scala:407-409`), and
whose first statement checks that `transaction_read_only` is `on`, as the search diagnostics do
(`chronicle/eval/relevance/SearchDiagnostics.scala:168-174`). A statement that would write fails in the database.

*The classes are the server's.* The command has no implementation of its own for any rule. The selection of U7.R1
and the rows of U7.R5 are the read of the retargeting's statement, the same text without its writes; for
`new-space` with the values of a profile that no row is of in the place of the deployment's. The cutting
of a window, its input, the test of U7.R13, the read of the published decision with what it found and why it took
nothing, and the application of a decision are the functions that the job calls. For that the read of U7.R11 is
built in two parts: one finds the decision and says where it was found, or why none was; one records the
reference. The job calls both in one unit of work; the count calls the first alone. That division of the port
is this unit's and no requirement of U7.

*What it prints*, on standard output: ids of owners and counts, never a session's id or content.

```
embedding change count: counted=<pending|new-space> profile=<the deployment's profile> owners=<n> sessions=<n>
embedding change count owner=<owner id> sessions=<n> verified=<n> nothingExpected=<n> unmatched=<n> unmatchedChain=<n> unmatchedAbsent=<n> unmatchedOwn=<n> unmatchedReference=<n> faulty=<n> carriedFailed=<n> noJob=<n> notWalked=<n>
embedding change count total owners=<n> sessions=<n> verified=<n> nothingExpected=<n> unmatched=<n> unmatchedChain=<n> unmatchedAbsent=<n> unmatchedOwn=<n> unmatchedReference=<n> faulty=<n> carriedFailed=<n> noJob=<n> notWalked=<n>
embedding change count complete: <n> of <n> sessions walked in <seconds> s
```

One line for each selected owner, in the order of the owner ids. `sessions` is the sum of the seven classes, and
`unmatched` the sum of its four reasons. The last line says `complete` only when every listed session was
walked. With `notWalked` above 0 it is `embedding change count incomplete: <n> of <n> sessions walked in
<seconds> s`, and the command ends with a failure status. A command that is stopped writes no last line: its
output is accepted only with one. A failure of the command itself is the one line of a failed command
(`main:Main.scala:58-66`).

*What it costs, and what bounds it.*

- *The reads.* One statement first, the list: the selected owners and their live sources, by the read of the
  retargeting's statement (with its writes that statement took 540 ms on rows of the team's counts **[X**
  `production-size.out`**]**). Then one unit of work for each listed source: its row of U7.R5 again, on that
  unit's snapshot, so that a head that moved or a purge since the list is classed as it then is; for a queued job
  the chain of U7.R9 (4 ms for a lineage of 22 versions **[X** `decisions.out`**]**), the published revision's
  message count, and the head revision's messages up to its last expected window, in position order through the
  reader that the job's windows use (`main:Models.scala:563-565`, `:597-599`). That is the session's published
  text once, where a job reads the source four times (8.1). For each expected window one probe by primary key
  into `ch_index_checkpoints`, and where it finds no row one into `ch_index_checkpoint_refs` and one for the row
  that the reference names, with that row's job and revision; and one SHA-256 over the window's input. No chunk,
  no vector, no embedding part and no word list is read.
- *On the team's database* **[I from M 07, M 24]**: about 12,700 published sessions and of the order of 123,000
  expected windows (the runs of the published lineages held 122,845 decisions at the first reading). The size of
  the tables that hold the messages was not read; it is at most the 113 GiB of the database that are not in the
  ten tables of **[M 02]** **[I from M 01, M 02]**. The time was not measured. The building unit runs the command
  on the scratch archive of U7.R26 and reports sessions a minute and the largest session's time; the last line
  gives the elapsed time of a run.
- *Unit of work and timeouts.* One transaction a session, one after the other, on one connection of the
  command's own pool (`main:PostgresLifecycle.scala:246-250`). Every statement runs under the deployment's
  configured limits, as every statement of the server does: the statement timeout, the lock timeout and the
  idle-in-transaction timeout (`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcConfig.scala:14-16`,
  `JdbcTransactionEngine.scala:241-256`). A unit has no bound as a whole: it lasts as long as its session's
  walk, and for that long its snapshot keeps a vacuum from removing rows that died after it began. The longest is
  the largest session's walk; no snapshot is held from one session to the next (choice C15). A session whose
  unit fails is counted `notWalked`, and the command goes on.
- *Beside a serving process.* The load of one connection that reads: less than one indexing lane, which reads
  the same rows and writes. No pause between sessions is built; where the reads compete with serving, the command
  is run at another hour. Its statements take no row lock, and table locks of the weakest mode only, which wait
  for nothing but a start's migrations: it is not run beside a start (3.2), and a statement that waits for one
  ends under the lock timeout.
- *Stopped and run again.* The command keeps no state. Stopped at any moment it has written nothing, and it is
  run again from its beginning.

*When.* It is the first precondition of performing a change (U7.R28): taken with the release that holds U7 and
the unchanged identity, before the embedding model is changed; and, where the first start of U7 is the change
(3.2), before that start. Its numbers are of the time of the walk. It does not say whether a job fails for
another reason than its decisions (the embedding service, the database), how long a change takes (U7.R26), or
anything of the windows beyond a publication.

On the team's database its first run answers what section 12 lists as not read: the sessions of 4.9 are its
`unmatchedOwn`, and `carriedFailed` is expected to be the 8 sessions of **[M 24]** and at most the 36 of
**[M 23]** that were never published.

*Its choices, as they stood in section 1.*

| | Choice | Rejected | Why |
|---|---|---|---|
| C14 | The count is given no manifest: where a retargeting to the deployment's profile is pending it counts that one, and otherwise a change to an embedding space that is not registered (U7.R32). | A manifest, or the id of a registered profile, given to the command. | Nothing that the walk reads depends on the new profile: the key of U7.R10 is of the run that holds the decision. So before a change the answer is the same for every new space, and the command needs only the configuration that the server has. A manifest would change the answer only for a return to a space that is registered (7.2), where the sessions published under it at their head get no job and the command without it counts them as embedded again: an upper bound. It would cost the command the reading of a manifest and a second way to make a profile. |
| C15 | The count walks one session after the other, each in one read-only transaction of its own, on one connection, and does not resume (U7.R32). | (a) One transaction for the whole walk. (b) Several sessions at once. (c) A place to resume from. | (a) One snapshot held for the whole walk keeps every vacuum of the serving database from removing what has died since, for as long as the walk lasts. (b) It reads beside a serving process: one connection is the load of one indexing lane's reads. (c) The command keeps no state and writes nothing; a walk that was stopped is run again from its beginning, at the cost of the sessions it had walked. |

*Its cases, as they stood in section 10.* The suite `EmbeddingChangeCountTest`, on PostgreSQL.

| | Case |
|---|---|
| N31 | the count writes nothing: after a run over a fixture with a session of every class, every row of `ch_index_checkpoints`, `ch_index_checkpoint_refs`, `ch_jobs`, `ch_owner_targets`, `ch_sources`, the ledger of adoptions, `ch_run_continuations` and `ch_embedding_space_changes` is as it was (compared by content), and each of its units reported `transaction_read_only` on |
| N32 | the count takes nothing but a verified published decision for an expected window: the sessions of N4, N20, N27 and of the last part of N29 (a decision for the input exists in another run, behind a reference, under a content key, in a run that the job would continue) are counted `unmatched`, each under its reason, and none `verified` |
| N33 | a session whose unit of work fails is counted `notWalked`, the last line says `incomplete` and the command ends with a failure status; a command that is stopped writes no last line |

| Requirement | Suite | The case that fails without it |
|---|---|---|
| U7.R32 | `EmbeddingChangeCountTest` | on a fixture with a session of every class and reason, with the unchanged identity: the lines of the command, `counted=new-space`. Then the embedding space is changed, a start retargets and the worker runs every job, with an annotator that fails the case when it is asked for an expected window: **what the command reported is what the jobs do**. A `verified` session's job publishes, or with a head ahead reaches its first window beyond the publication, without a failure; an `unmatched` one's job is `Failed` `annotation-decision-unmatched` at the window and with the `stored` and `verified` of the reason; a `carriedFailed` one's is `Failed` with the earlier code; a `noJob` one has none; a `faulty` one's ends the worker `internal`; and the record of U7.R8 has `jobsQueued` equal to the sum of `verified`, `unmatched`, `nothingExpected` and `faulty`, and `failuresCarried` equal to `carriedFailed`. With owners left on another space by an adoption, on a database that no start of U7 has migrated: `counted=pending`, the same classes, and a session published under the deployment's profile at its head is `noJob`. A source that is purged, and one whose head moves, between the list and its own unit of work is classed as its unit finds it (the suite acts between the two through a hook that it passes to the walk). N31 to N33 |

*Its mutations, as they stood in section 10.3.*

| | Mutation | Must fail |
|---|---|---|
| W1 | the count's walk records the reference of a decision it takes | N31 (in a read-only transaction the write fails, so also U7.R32's first case: the session is `notWalked`) |
| W2 | the count asks a run that the job continues, or the content key, for an expected window (an implementation of its own) | N32 |
| W3 | with the unchanged identity the count evaluates U7.R5 for the deployment's present profile | U7.R32's first case: every session would be `noJob` |
| W4 | the last line says `complete` although a session was not walked | N33 |
| W5 | the count classes a session by the list's snapshot and not by its own unit's | a case of U7.R32 in which a head moves between the list and the session's unit |

### 15.2 The command-line client's fallback during a hold and during a change (unit U7b)

Specified in this document's last pass and not closed by its review; not a requirement of U7. The unit that
builds it writes its own specification from this text and answers:

- The code of a hold must be given for the guard's refusal while the binding is held (`IdentityState.Changed`;
  `shared/model-http/src/main/scala/ponygirls/retrieval/HttpEmbeddingService.scala:141-145`, `guard.before`), and
  not for every `model-identity` error. An answer without the bound manifest's stamp (`:146-149`, `guard.answer`)
  raises the same code while the manifest is unchanged and nothing is held, and `main:Application.scala:130` maps
  both alike. As the text below has it, such an answer would switch a search to words and announce a change of
  the model that did not happen.
- One observation about `main` as it is, for that unit: the same mapping gives a refused stamp the hold's
  sentence ("… reports another model than the index was built with …"), which says more than is known in that
  case.

Until that unit, the refusal of U7.R22 answers `unavailable` (6.5) and so does a hold; the two codes below are
that unit's.

The owner's answer Q444: "Fall back in both cases: during a hold and during a model change, a search without
--mode shows word-search results with a notice that says why (and, for a change, how far it is); built with the
model-change unit".

*How a failure of the search reaches the client today* **[C]**. A failure is a `DomainError` with a code and a
detail. The dashboard's socket carries it as `Result.Error { failure: Failure { code, message } }`
(`Http.scala:448-449`), the MCP tool as a tool error whose text is that `Failure` (`Mcp.scala:219-223`). The
command-line client's search goes through one of the two: the socket with a human session, the MCP tool with a
bearer token (`cli/src/main.ts:106-111`, `cli/src/mcp.ts:22`). It reads the code from either
(`cli/src/transport.ts:189-199`; `cli/src/mcp.ts:41-42`) and keeps it beside its own class of the failure
(`RemoteError.remoteCode`, `cli/src/errors.ts:13`, `:61-65`). `Failure.code` is a `str` of the generated model
(`models/chronicle.baboon:112`): its values are no members of the model; `CONTRACT.md:135` lists them in prose.
The client already falls back by such a value: a search without `--mode` sends the hybrid mode, and on the codes
`model-transport`, `model-timeout` and `model-http` of a failed query embedding it writes one notice and asks
again with the lexical mode (`cli/src/errors.ts:14-19`; `cli/src/main.ts:78-88`; `cli/README.md:186-196`). A hold
answers `unavailable` with the text `Application.embeddingHeld` (`main:Application.scala:130`, `:140`), and so
does the refusal of U7.R22: the client cannot tell either from any other `unavailable` but by its text.

**The text that was U7.R33: the fallback of the command-line client.**

1. *What the server states.* The two refusals have failure codes of their own, on every wire, with their texts
   unchanged:
   - a query embedding that the embedding identity's guard refuses, in the search (`main:Application.scala:130`):
     `embedding-held`, with the text `Application.embeddingHeld`;
   - the refusal of pending sessions (U7.R22), in the search and in the archive search: `embedding-change`.

   Both are built beside `Application.embeddingHeld`, each by one function. Every other failure keeps its code:
   among them the archive search's answer to a failed query embedding, `unavailable` "query embedding unavailable"
   (`main:Application.scala:121`), and the refusal for an unknown profile (U7.R19). Where a route answers a
   failure by an HTTP status, the two codes take the status of `unavailable` (`Http.scala:34-36`: a code that the
   function does not name is answered 400); no route answers a search so today.
2. *What the client does for a search whose mode the caller did not choose.* On either code it writes one line to
   standard error and asks again once with the lexical mode, under a `--timeout-ms` budget of its own, as it does
   today on the three codes of a failed query embedding:

   ```
   chronicle: hybrid search unavailable (<the server's message> [<code>]); showing lexical results
   ```

   `<the server's message>` is the failure's message as the client shows every server text: every secret of the
   request masked, one terminal-safe line of at most 512 characters (`cli/src/errors.ts:46-60`). It is the
   server's sentence, so the notice says why, and for a change how far it is: the two numbers of U7.R22 are in
   it. **The client reads nothing out of the message**: it decides by the code alone and prints the message as it
   is. Where the server sent no message, the notice has the client's own words for the code in its place ("the
   embedding service reports another model than the index was built with"; "the archive is embedded again after
   a change of the embedding model"). The notice is written before the lexical request, in the human and in the
   `--json` form, also when that request then fails; the result says `mode: lexical`
   (`cli/README.md:186-196`, unchanged). For the three codes of a failed query embedding the notice keeps the
   client's own words and no server text, as today: their messages can come from a provider, and those of these
   two are sentences of the server's own.
3. *What stays.* A search whose mode the caller named (`--mode semantic`, `--mode hybrid`) is refused: the client
   knows the two codes as `unavailable`, so it prints what it prints today, "Service temporarily unavailable; no
   automatic mutation retry was attempted." with the server's code and message after it, and ends with status 6.
   The server never answers another mode than the one asked: the MCP tool and its instructions ("Search modes do
   not silently degrade", `Mcp.scala:232`) and the dashboard are not changed by this requirement. Both show the
   failure as before; where they show its code (`McpText.scala:86-90`; `web/src/Search.tsx:58-64`), it is the
   new one.
4. *Across versions.*

   | Client | Server | A search without `--mode` during a hold or a change |
   |---|---|---|
   | of today | with U7 | No fallback and no notice. The client does not know the code and prints `chronicle: unavailable: The service returned an unrecognized error. Server embedding-held: <message>` (or `embedding-change`), with status 6 (`cli/src/errors.ts:61-65`, `:4-11`). Against today's server it prints `Service temporarily unavailable; no automatic mutation retry was attempted. Server unavailable: <message>` with the same status. Both carry the server's sentence, which ends "word search is not affected" |
   | with this change | of today (the hold of U6 on `main`) | No fallback and no notice: the hold answers `unavailable`, which is none of the client's fallback codes, whatever its text. The client prints what today's client prints, with status 6 |
   | with this change | before the identity unit | That server has no hold and no such refusal. After a start under another space it answers `unavailable` "visible publications or owner targets have an unknown or incompatible embedding profile" (2.3): no fallback |
   | with this change | with U7 | point 2 |

   Neither side fails to decode the other: the failure has the two fields it has today.
5. *What kind of wire change it is.* None of the generated API model: no member and no version of
   `chronicle.api` changes, `models/lock.json` and the generated codecs stay, and no client has to be upgraded
   with the server. What changes is the value of a string of the wire for two refusals. Its cost: `CONTRACT.md`
   lists the two codes and says which client falls back on them; the cases of U6 that assert the hold's code
   (`EmbeddingHoldTest.scala:18`) assert the new one; every reader of the code sees another value for these two
   refusals: the dashboard and an MCP client where they show it, the operation record's `outcome` in the
   server's log (`Mcp.scala:224-225`; `Http.scala:464`), and a script that compares a search's failure with
   `unavailable`. The alternatives and why they were not taken: choice C16.

*Which numbers, and how the client gets them.* Those of the refusal itself: `<embedded>` and
`<embedded+pending>` of U7.R19, in the failure's message, which the client prints and does not parse. The third
count of U7.R23, the waiting sessions, is not in the refusal and not in the notice; no operation carries that
read in U7 (6.6). When the dashboard's views unit adds the operation, the client can show all three as data.

*What a fallback costs.* During a change each such search embeds its query once before it is refused (6.5) and
is then asked again: two requests in the place of one, for as long as the change lasts. During a hold the first
request is refused before any embedding request is sent.

*Its choice, as it stood in section 1.*

| | Choice | Rejected | Why |
|---|---|---|---|
| C16 | The server states a hold and the refusal of a change by a failure code of their own, `embedding-held` and `embedding-change`, in the place of `unavailable`; the client falls back on those codes and shows the refusal's own message for how far a change is (U7.R33). | (a) A field of `Failure`, or a variant of `Result`, that names the reason and carries the numbers. (b) The numbers through an operation for the read of U7.R23. (c) The client tells the two refusals by their text. | A failure's code is a string of the wire (`models/chronicle.baboon:112`), and the client already falls back on three codes of a failed query embedding (`cli/src/errors.ts:14-19`): two more values change no member of the generated model. (a) is a member of the model: today's command-line client checks every answer field by field against its own copy of the schema (`cli/src/wire.ts:47-50`), so against a server with the new field it would reject every failure of every operation until it is upgraded. (b) is a new operation, also a member, and a second request after each refusal; the dashboard's views unit adds that operation, and the client can then show the counts as data. (c) is what the owner's requirement excludes. What the choice costs: the two refusals show another code than `unavailable` on every wire, the dashboard and the MCP tool included, and the client shows the progress as the server's sentence, not as numbers of its own. |

*Its cases, as they stood in section 10.* In `EmbeddingHoldTest` and `EmbeddingSpaceSearchContract` for the
server and in `cli/test/cli.test.ts`, beside the case of today's fallback (`:112-131`), for the client.

| | Case |
|---|---|
| N34 | no fallback by text: a server answers a search without `--mode` with the code `unavailable` and the text of the hold, and in a second case with the text of U7.R22: the client asks once, writes no notice and ends with status 6 |
| N35 | no fallback for a named mode: with `--mode hybrid` and with `--mode semantic` a server that answers `embedding-held` or `embedding-change` is asked once, and the client writes no notice and ends with status 6 |
| N36 | the server answers no other mode: during a hold and during a change the search with the hybrid mode asked, through the socket and through the MCP tool, is answered the failure and never a lexical result (`EmbeddingHoldTest`, `EmbeddingSpaceSearchContract`) |

| Requirement | Suite | The case that fails without it |
|---|---|---|
| U7.R33 | `EmbeddingHoldTest`; `EmbeddingSpaceSearchContract`; `cli/test/cli.test.ts` | the server: a hold answers `embedding-held` with the text of `Application.embeddingHeld`, and pending sessions `embedding-change` with the text of U7.R22, through the socket, the MCP tool and, for the second, the archive search; every other refusal of the search keeps `unavailable` (N18's, a short leg's, the archive search's failed query embedding). The client, without `--mode`, for each of the two codes, in the human and the `--json` form: the hybrid mode is asked, then the lexical one; standard error is exactly the notice with the server's message and the code; the result is the lexical one with `mode: lexical`; the notice precedes the failure when the lexical request fails; a message with a secret of the request and with control characters is shown masked and safe; an empty message gives the client's own words. N34, N35, N36. Across versions: a code that the client does not know is never a fallback and is printed as an unrecognized error with the server's text and status 6 (the path that today's client takes for the two new codes) |

*Its mutations, as they stood in section 10.3.*

| | Mutation | Must fail |
|---|---|---|
| F1 | the server answers the hold `unavailable`; and, separately, the refusal of pending sessions | U7.R33's cases of the server |
| F2 | the client falls back on every `unavailable` of a search without `--mode`; and, separately, where the server's text is the hold's or U7.R22's | N34 |
| F3 | the client falls back for a named mode | N35 |
| F4 | the notice has the client's own words where the server sent a message (the progress is lost) | U7.R33's case of the notice |
| F5 | the search answers the lexical result itself during a hold or a change | N36 |

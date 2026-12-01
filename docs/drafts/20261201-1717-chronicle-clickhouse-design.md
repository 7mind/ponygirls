# Chronicle on the ClickHouse engine: design, measurements and a slice plan

Task S2-CD of `docs/drafts/20261130-1135-storage-ports-plan.md` (step 2 for Chronicle), prepared 2026-12-01 on branch
`agent/chronicle-clickhouse-design` from `2f088dcb`. A design and a record of experiments: no product or test code is
changed. The experiments are in `docs/drafts/20261201-1717-chronicle-clickhouse-design/` (scripts `0n_*.py`, raw
output under `results/`). "The engine's design" is `docs/drafts/20261130-1730-clickhouse-storage-design.md`, "the
engine" is `shared/clickhouse-runtime`, "the inventory" is `docs/drafts/20261130-1200-chronicle-storage-inventory.md`.

## 0. Summary

**Verdict.** Chronicle fits the engine's model: every port sentence of step 1 can be kept by one-block units, staged
rows and snapshot reads, but for four that need another wording (2.6: C1 to C4) and four that are kept at a cost to
state (C5 to C8). It does **not** fit the engine as built, in three respects:

1. **Nothing is collected.** Chronicle rewrites a job row at every renewal, progress report and checkpoint, purges
   sources and retires generations. Without collection its log, the claim's statement and every read of a kind grow
   with everything ever written: the claim's candidates statement cost 106 to 116 ms over a queue index of 50 000
   keys of which 2 000 were live, and 18 to 19 ms after collection `[O 04]`. Section 3 designs collection; it needs
   one privilege more for the service's user, `ALTER DELETE` on its own database `[O 03 F]`.
2. **One unit at a time is too slow at the account plane's default size.** Chronicle's fenced units read six rows
   before they write. As the engine runs them today one queue carries 6 to 12 of them a second (a renewal 83 ms, an
   accepted annotation 122 ms, a claim 161 ms, an upload's commit 127 ms; a collector's report 48 ms) `[O 01]`. The
   steady load is dominated by the collectors' progress reports, four each 30 s for every collector whatever it
   does: by the formula of 4.2 a deployment of 3 users uses 8 % of the queue, one of 30 users 57 %, one of 100 users
   (`accounts.signup.maxUsers`) 130 to 190 %.
3. **Reads cost a statement each.** A read of `control` costs 6 to 10 ms whatever it returns; the engine offers one
   key or one prefix a statement.

**What must be added to the engine**, in this order (section 7): collection (3); several reads in one statement
(4.4); several queued units in one block (4.5: group commit); a scope inside a unit whose writes can be dropped
(`OwnerMutations.attempt`, and a member of a group whose work fails). Not needed: renewals outside the log, and
validation instead of refusal while one process writes (4.6).

**Group commit, measured with real blocks** `[O 02]`: 64 submitters of a renewal's unit got 28 units a second from
the engine's protocol as it is and 685 to 729 with groups whose reads are declared and read by one statement (103
with a statement for each member); a report's unit, which reads nothing new, 43 against 1 050 to 1 113. A renewal
beside 16 busy submitters waited 502 ms at the median as things are and 54 to 81 ms in a group. One header and one
version of a key in a slot, serial semantics inside a block, a second writer, an ended lease, a failing member and
eight kills of the server were each checked (4.5).

**Sizes** `[O 04]` (one part per table, warm, 4 threads a statement): a page of 100 messages 6 ms and its charge
5 ms whatever the archive holds; Find in a session of 200 messages 14 ms; the lexical search of 200 000 pieces 12 ms
under one owner and 76 ms under all; the semantic search an exact scan, 38 ms for one owner's 2 000 vectors of 1024
dimensions, 183 ms for ten owners' and 700 ms for all 200 000 (781 MiB), so the vectors are ordered by owner.

The questions that only the owner can answer are in section 8; what was not verified in section 9.

## 1. Scope, method, versions

**Evidence labels.** `[O nn]`: observed in experiment `nn` of this document (`nn_*.py`; a letter names its part).
`[D …]`: stated by the engine's design with its own evidence (`[D E16]` is its experiment 16, `[D 5.6]` its
section). `[R path:line]`: read in this tree at `2f088dcb`; paths without a directory are under
`chronicle/server/src/main/scala/chronicle/`. *Inferred* and *not verified* are said in words. A statement about
ClickHouse that the engine's design did not establish is an `[O nn]` here; none is from memory.

**How the code was read.** The engine's design, its README, the inventory and Chronicle's ports (`Core.scala:
368-546`, `JobClaims.scala`, `IndexCheckpoints.scala`, `PublicationRules.scala`, `SessionReads.scala`,
`ReadBudget.scala`, `StorageFailure.scala`, `AccessEpochs.scala`, `StorageMaintenance.scala`,
`ArchiveLifecycle.scala`, `CollectorProgress.scala`, `RunAuthorization.scala`) were read by the author. The census of
4.1 (transactions and statements of every writing operation of the PostgreSQL adapters) was made by one read-only
helper that read each path to its SQL; 22 of its line citations were checked by the author with `grep -n` and 21
named the line (the 22nd, `searchRowsPerStatement`, is at `Database.scala:132`). Its counts are *read by the helper*
and are used only for 4.1.

**Server.** ClickHouse 26.10.4.207, the build of the flake's pinned nixpkgs, as a process that
`nix/tests/with-owned-clickhouse.py` owns (embedded configuration, data in a private temporary directory on the
root disk, ext4 on a virtual disk), started inside `nix develop .#chronicle`. The host has 128 cores and is shared:
every result file prints the load average at its parts (14 to 65 during these runs). The experiments send the
engine's statements with the settings the engine sends (`lab.py`: copied from the engine's design's `chengine.py`
and the engine's README), over one kept connection, as the engine's client does. Timings are of this host under
that load; none is a benchmark. Docker was not used.

**What is assumed.** One self-hosted node, non-replicated `MergeTree` (Q261). One Chronicle process that writes,
beside which `migrate`, `reseed-claim-order` and, if the owner wants it (Q-C2), `serve-standby` may run.

## 2. The mapping

### 2.1 Rules

- **M1. A transaction that writes is a unit of work.** Each transaction of `PostgresArchive`, `Uploads`, `Auth` and
  the SQL modules that writes becomes one `engine.write`, with two exceptions: the bulk rows of an upload part, of
  an ingest and of a publication part are staged first, outside the queue, and a short unit records them `[D 5.7]`.
- **M2. A read is a snapshot.** Every read port runs in `engine.read`: whether the reader may read, which view is
  read and every value come from the state at one head `[D 5.5]`. This is what `REPEATABLE READ` gives the indexed
  reads today (`ReadSources.scala:12-21`) and more than the session reads' `READ COMMITTED`.
- **M3. A fence is a read at the head and a commit in the next slot.** "Lock the source, the job and the revision,
  compare, write, compare again" (`Database.scala:536`, inventory 7.2) becomes: read the rows at `H`, compare, put,
  commit with the lease as `valid_until`. Nothing committed between the read and the write (I6), and the server
  refuses the block once the lease has ended `[D 5.6]`.
- **M4. The store's clock is `view.stamp`**, the server's `now64(3)` read with the head: leases, holds, upload
  leases, session ends, invitations, `waiting_since`.
- **M5. Uniqueness is a read at the head.** Each unique key of the migrations is a row keyed by the unique value;
  "insert if absent" reads it at `H` and puts it, and the slot decides between two that did so `[D 3]`.
- **M6. What a trigger does, the unit does.** The two epochs, the head's candidates, the immutability of revisions
  and the start's supersession (inventory 4.11) are written by the unit that makes the change, in its block.
- **M7. A unit declares what it reads.** The rows a fenced unit compares are known from its claim before it opens
  (job, source, head revision, owner, target, preference). The adapter names them when it submits the unit, so that
  the engine reads them in one statement for the unit, or for all units of a group (4.4, 4.5).
- **M8. Kinds that are filtered or ordered by a statement stay small.** A statement of the adapter over a kind reads
  every version of every key under its prefix `[R shared/clickhouse-runtime/README.md:144]`. So what a claim
  orders (`ch.jobq`), what a reader's page lists (`ch.jobby`, `ch.srcby`) and what belongs to one source are index
  rows of their own, keyed by what the statement selects by (the owner, the source), and are deleted when they stop
  applying. Measured: 2 500 keys under five owner prefixes 29 to 35 ms, the same answer from 50 000 keys by id 90
  to 100 ms `[O 04]`.

### 2.2 Row kinds of `control`

Keys are text and order by their bytes; numbers inside keys are zero-padded. `→` marks a row whose body is another
row's key (a uniqueness or an index row). The typed columns are what ClickHouse itself filters or orders by.

| Kind | Key | Body | Typed columns | Replaces |
|---|---|---|---|---|
| `ch.user` | `<user id>` | login, enabled, admin, credential hash | `s1` login | `ch_users` |
| `ch.login` | `<login>` | → user | | the unique login (`Auth.scala:98`) |
| `ch.session` | `<hash>` | owner, end | `s1` owner, `t1` end | `ch_sessions` |
| `ch.sessionby` | `<owner>/<hash>` | | | "all sessions of an owner" (`Auth.scala:88-89`) |
| `ch.token`, `ch.tokenhash` | `<token id>`; `<hash>` → token | owner, name, scopes, hash, created, revoked | `s1` owner | `ch_tokens` |
| `ch.group`, `ch.member`, `ch.memberof`, `ch.invite` | `<group>`; `<group>/<user>`; `<user>/<group>`; `<invite>` | | `t1` an invitation's end | `ch_groups`, `ch_members`, `ch_invites` |
| `ch.mutation` | `<owner>/<request id>` | operation digest, stored result | | `ch_mutations` |
| `ch.epoch` | `security`, `indexing` | | `n1` the counter | `ch_security_epoch` and its triggers |
| `ch.target` | `<owner>` | profile | `s1` profile, `n1` epoch | `ch_owner_targets` |
| `ch.profile`, `ch.space` | `<name>` | the registered definition | | `ch_index_profiles`, `ch_embedding_spaces` |
| `ch.source` | `<owner>/<digest of the source key>` | → source id | | one source per owner and key (`migrations/001.sql:9`) |
| `ch.src` | `<source id>` | owner, key, head revision, published generation, tombstone, current epoch | `s1` owner, `n1` head | `ch_sources` |
| `ch.srcby` | `<owner>/<source id>` | the head's description for the archive index: folded sort keys, filter values, tags | `s1`, `s2`, `a1` | `ch_revision_info` of the head |
| `ch.receipt` | `<source>/<request id>` | payload digest, the receipt | | `ch_ingest_receipts` |
| `ch.rev` | `<source>/<revision>` | envelope, metadata, counts, digest state, chain, binding, the epoch and how many of its segments it holds | `n1` messages | `ch_revisions`, `ch_revision_info` |
| `ch.seg` | `<source>/<epoch>/<n>` | one recorded stage of an epoch: first position, messages, the byte range of each raw file, records, fragments | `s1` stage | "the rows below a revision's counts" of `ch_epoch_*` |
| `ch.upload` | `<upload id>` | declaration, phase, counters, digest state, terminal time | `s1` owner, `s2` source, `t1` lease end | `ch_uploads` |
| `ch.uploadby`, `ch.uploadsrc`, `ch.intent` | `<owner>/<upload>`; `<source>` → upload; `<source>/<request id>` → upload | | | the partial unique indexes (`migrations/025_uploads.sql:46-47`), the owner's count |
| `ch.part` | `<upload>/<ordinal>` | digest, counts, pending parents | `s1` stage | `ch_upload_parts`, `ch_upload_parents` |
| `ch.job` | `<job id>` | source, revision, profile, state, fence, run, attempts, lease, hold, error, stage, window counts, indexing and target epoch, order values | `s1` owner, `s2` source, `t1` end of lease or hold | `ch_jobs` |
| `ch.jobkey` | `<source>/<revision>/<profile>` | → job | | one job per source, revision and profile |
| `ch.jobq` | `<job id>` | present while the job is Queued or Running | `s1` owner, `s2` profile, `n1` state, sized, attempts; `n2` revision; `t1` due; `a1` class and waiting time | what `ClaimOrder` selects by |
| `ch.jobby`, `ch.jobsrc` | `<owner>/<job>`; `<source>/<job>` | what `statuses` and Activity show of a job | `n1` state | their joins |
| `ch.ckpt` | `<job>/<run>/<stage>/<window>/<part>` | input hash; the stage of its value | `s1` content hash | `ch_index_checkpoints` |
| `ch.ckhash`, `ch.ckref` | `<source>/<profile>/<content hash>/<run>` → checkpoint; a run's reference at its coordinates | | | reuse (`IndexCheckpoints.scala:121-151`), `ch_index_checkpoint_refs` |
| `ch.att`, `ch.partial` | `<job>/<epoch>/<window>/<attempt>`; `<job>/<window>` | the ledger; the kept parts (their value staged), the chain marker | | `ch_annotation_attempts`, `_partials`, `_active_chains` |
| `ch.sgen` | `<job>/<run>` | generation, parent, horizon, the step each phase resumes at | | `ch_staged_generations` |
| `ch.batch` | `<generation>/<phase>/<n>` | a recorded part: its stage, its count of rows, its last step | `s1` stage | the committed batches of `PassageStorage` |
| `ch.gen` | `<source>/<generation>` | revision, profile, format, lineage, version, counts, cut, published, retired | `s1` state | `ch_generations`, `ch_generation_lineage` |
| `ch.lseg` | `<lineage>/<kind>/<origin>/<lo>` | the range of an origin's rows | `n1` since, `n2` until | `ch_lineage_segments` |
| `ch.ltag`, `ch.gtag` | `<lineage>/<tag>`; `<generation>/<tag>` | counts | | `ch_lineage_tags`, `ch_generation_tags` |
| `ch.retire` | `<source>/<n>` | what a switch left to remove | | the three retirement queues |
| `ch.reindex`, `ch.cohort` | `<owner>/<request>`; `<request>/<source>` | | | `ch_reindex_requests`, `ch_reindex_members` |
| `ch.collector` | `<owner>/<collector id>` | the report, received at | `n1` sequence | `ch_collector_progress` |
| `ch.layout` | `chronicle` | the layout's version | | `ch_schema_migrations` |

The shared imperative accounts and the indexing preferences are the kinds of `shared/service-auth-clickhouse`, in
the same `control` and the same units `[D 6.3]`, as Haystack has them `[D 6.4]`.

### 2.3 Staged tables

Each has the engine's columns `namespace, source, stage, ordinal` `[R shared/clickhouse-runtime/README.md:21-28]`;
`namespace` is the owner where a reader's scope is made of owners, so that `ORDER BY (namespace, source, stage,
ordinal)` keeps one owner's rows together (5.3).

| Table | Ordinal | Columns | Written by | Read through |
|---|---|---|---|---|
| `ch_messages` | position in the revision | `message_id`, `value` (the stored message), `fold` (the port's fold of its text), `cost` (`ReadBudget.bytes` of its row) | an ingest, an upload part | a `ch.seg` row that a `ch.rev` holds |
| `ch_raw` | number of the segment | `file`, `byte_offset`, `content`: whole lines, at most 1 MiB (`EpochWriter.scala:31`) | the same | the same |
| `ch_records` | number of the record | the digests of its keys | the same | the same (an upload's pending parents) |
| `ch_fragments` | number of the fragment | `value`: `ArchiveProjection.fragments` of the fold, 4096 bytes with 512 code points of overlap (`ArchiveProjection.scala:16-17`) | the same, and the head's metadata values | the segments of the heads in scope |
| `ch_passages`, `ch_spans`, `ch_context` | the row's ordinal in its origin | the rows of `ProblemRows.Passages` | a publication part | a `ch.batch` row of an origin that an `ch.lseg` valid at the generation's version holds |
| `ch_pieces` | the piece's ordinal | `value` (the chunk), `words` (its folded words, text index), `cost` | a publication part | the same |
| `ch_vectors_<d>` | the piece's ordinal | `embedding`, no vector index | the same part, same stage | the same |
| `ch_values` | part | accepted checkpoint values and kept partial answers, as text | `checkpoint`, `acceptAnnotation`, `continueAnnotation` | a `ch.ckpt` or `ch.partial` row |

A staged row never changes. An epoch is a list of recorded stages, and a revision holds the first `k` of them: "a
revision is the rows below its counts" (inventory 7.6) becomes "the rows of the stages it names". There are no
staged rows "past every committed count", no `tail_upload` and no delete guard (`migrations/024_epoch_layout.sql:
121-141`): what an attempt staged and no revision names is unnamed (I5).

### 2.4 Integration points, as units of work

"Unit" is one `engine.write`; "read" one `engine.read`; "staged" what goes to a staged table before the unit, outside
the queue. Reads named "authority" are the six rows of M3.

**Ingest and revisions (inventory 2.1).**

| Operation | On the engine | How its guarantees hold |
|---|---|---|
| `ingest` (`Database.scala:268`) | A read gives the head's summary; the pure layout decision (`EpochWriter.scala:84-104`: append to the head's epoch, or a new epoch) says which rows are new; they are staged (messages with fold and cost, raw segments, records, fragments). One unit then reads the receipt, the source, the head, the live upload of the source and the unfinished jobs of the source, and writes `ch.src` (and `ch.source` for a first revision), `ch.rev`, `ch.seg`, `ch.srcby`, the superseded jobs, the new job with its index rows, the receipt | Idempotent by request id: the receipt is read at `H` and written in the block. The head is compared in the unit (compare-and-set). If the head is not the one the rows were staged for, the unit commits nothing and the ingest stages again (a bounded number of times). Revision, jobs and receipt are one block. Supersession and the successor's order values are `Jobs.successorOrder`, a pure function already. A purge that commits first is found at `H`: the ingest is refused and its staged rows stay unnamed |
| Head candidates (trigger of `migrations/017`) | Nothing is written: literal search reads the fragments of the segments that the heads in scope hold | "Fragments of the new head become candidates and the older ones stop being" is true by construction |
| Immutable revisions and epochs (triggers of `migrations/024`) | A `ch.rev` row is put once: the adapter never puts a key of that kind twice (a contract case); staged rows cannot change | By construction, and I5 |
| `claimedSnapshot`, `ClaimedMessages` (`RevisionContent.scala:88-137`) | Reads of `ch.rev`, `ch.seg` and `ch_messages` by position; each window a read of its own | "A purge in between is detected": the read finds the revision absent at its head and fails `stale-claim` |

**Uploads (2.2).** `open`: one unit reads the intent, the source, the source's live attempt, the owner's live
attempts (at most 8, `Uploads.scala:15`) and writes `ch.upload` with its three index rows; the lease is `stamp +
ttl`. `part`: the part's rows are staged under a stage of its own; one unit reads the attempt and the part's
ordinal, compares digest state and counts, and writes `ch.part` and `ch.upload` (counters, digest state, lease
renewed), with the old lease as `valid_until`. A part "renews the lease or is refused whole": the server refuses the
block once the lease has ended. `commit`: the head switch of `ingest`, with the parts' stages as the new segments,
in O(metadata) as today. A refusal that must persist (`Uploads.scala:105-106`) is a unit that commits the attempt's
terminal phase and then fails its caller. `abort`, `status` (which writes when it finds the lease ended) and the
sweep are units. One live attempt per source and per intent are M5. Serialised with `ingest` and purge of the same
source: every two units are ordered (C5).

**Raw stream (2.3).** A raw file's bytes are the `content` of its segments in `ch_raw`, as many as the revision's
segments hold; its size is the sum of the byte ranges in `ch.seg`. A window `[from, until)` is one read: the browser
session and its owner (`ch.session`, `ch.user`), the visibility (the owner's user row, `ch.memberof` of both, the
tombstone of `ch.src`), the pinned revision (`ch.rev`) and its segments (`ch.seg`) at one head, then one statement
over `ch_raw` for the segments that overlap the window, cut to its bytes in the JVM. That is "its checks in one
state" by M2: the staged rows are immutable and are there as long as a version within the collection's horizon
names them (3.2). Measured `[O 04]`: a window of 4 MiB (five segments fetched) 24 to 36 ms, of 1 MiB 8 to 11 ms,
the file's size from 64 segments 4 to 5 ms. The content is text: the PostgreSQL column is `text`, segments are cut
at line ends (`EpochWriter.scala:146-171`), so a `String` through `JSONEachRow` carries it `[D 2.8]`. The window is
1 MiB larger than its bytes at the most; `RawStream`'s 4 MiB (`RawStream.scala:87`) stays below the engine's bound
of 64 MiB an answer (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37`).

**Jobs, claims, leases, checkpoints (2.4).**

| Operation | On the engine | How its guarantees hold |
|---|---|---|
| `claim`, `claimInLane` | A read first: the candidates statement over `ch.jobq`, the users, targets and preferences (one statement; 18 ms over 2 000 live keys `[O 04]`). No candidate and nothing to end: `Idle`, without a unit. Else one unit ends the older-revision Running jobs with ended leases (`ClaimRule.endedOlder`), and a second one reads the candidates again at its head, takes the first by `ClaimRule`'s plan, reads its revision's envelope and writes `ch.job` and `ch.jobq` (fence + 1, attempt charged, lease `stamp + leaseSeconds`) and the `lease-exhausted` jobs of the owners it asked | "At most one takes it": I6. "The job is, at the take, the job of its head": the source is read at `H`. "Never waits for a claim": in a process a claim waits for the unit or the block in front of it (C1). Nothing is ever held, so nothing is passed and no claim ends `Contended`, which the port already says of an archive whose claims run one at a time (`JobClaims.scala:52-54`). Both orders are `ClaimRule`'s plan over the same rows; the owners' and sources' orders are orders of text by bytes |
| `renew`, `progress`, `defer` (`Database.scala:648-672`) | One unit: authority, put `ch.job` (and `ch.jobq`, `ch.jobby`), `valid_until` the lease | "A renewal that lost its claim says so": the comparison at `H` answers false. The lease is judged by the store's clock twice: `lease > stamp` at the read, and the server's `lease` constraint at the commit |
| `authorizeModelDispatch`, `checkpoint` (read), `loadPartial`, `windowWork` on its own work or a miss | A read: the authority at one head | They lock today and write nothing (census, 12). A check at a snapshot says the claim was current at that head, which is what "this transaction ends before dispatch" leaves of the lock |
| `reserveAnnotation`, `rejectAnnotation`, `continueAnnotation`, `acceptAnnotation`, `checkpoint` (write), `discardPartial`, `discardCheckpoints`, `windowWork` that reuses | The value is staged (`ch_values`); one unit: authority, the window's ledger (`ch.att` under one prefix), put the ledger row, `ch.ckpt` with `ch.ckhash`, or `ch.ckref` | Dense attempt numbers and "recorded once, repeatable with the same values": the ledger is read at `H`. A checkpoint is immutable: read, compare, put if absent. A reference names the exact checkpoint and the read of it finds it or is `internal`, as today |
| `fail`, `holdTransient`, `holdProvider` (`Database.scala:890-1000`) | One unit: authority, `FailureRecord`'s decision, put `ch.job` and its index rows | "Written only while Running under the claim's fence at the write itself": I6. `deadline`: the caller withdraws a unit that still waits; once the block was sent the answer at the deadline is `OutcomeUnknown`, the engine goes on resolving it, and the repeated call runs after it and finds the record or writes it (`Core.scala:526-529`) |
| `retry`, bulk retry, owner rebuild, profile switch | Units inside the owner mutation (below) | The preview's hash is computed again over the rows read at `H`; "exclusive against every ingest, claim and publication of that owner": every two units are ordered |

**Publication, generations, retirement (2.5)** follow `[D 5.7]`:

1. *Start* (`stage`, `Database.scala:736`): one unit reads the authority, the job's `ch.sgen` rows and the parent,
   applies `PublicationRules.continues`, and writes `ch.gen` (staged), its `ch.lseg` rows and `ch.sgen`; the staged
   generations of the job's other runs are deleted in the same unit, which advances the security epoch
   (`AccessEpochs.scala:28-31`).
2. *Parts.* The rows of a part (`PassageStorage.rowsPerBatch` 500 or 8 MiB, `PassageStorage.scala:22-23`) are
   staged under a stage of that part; one unit reads the authority and `ch.sgen`, requires the part to be the next
   of its phase, and writes `ch.batch` (stage, count, last step) and the resume step, with the lease as
   `valid_until`. A piece and its vector are two staged rows of one stage and one ordinal.
3. *The last phase* of the PostgreSQL adapter (search rows, `Database.scala:812-842`) has nothing to write: a piece
   is searchable through the text index of `ch_pieces` and its vector as soon as a published generation holds its
   stage, and not before.
4. *The switch* (`Database.scala:847`): one unit reads the authority, `ch.sgen`, the generation's `ch.batch` rows,
   the source and its published generation, the parent, the rebuild cohort; applies `PublicationRules.switch`; and
   writes `ch.gen`, the lineage's segments (`since`, `until`), the tag counts, `ch.retire`, `ch.src.published`,
   `ch.srcby`, the cohort and the job, Complete. `valid_until` is the lease: a lease that ends inside the unit
   leaves nothing of it, which is the sentence of `Core.scala:409-410`.
5. *What a generation holds* is `GenerationRows`' rule over rows instead of joins: the ranges of each origin's rows
   for the segments valid at its version (`GenerationRows.scala:7-12`); an origin's rows are those of its recorded
   stages. An incremental version writes its own stages and shares its parent's, never copied.
6. *Retirement* (`retire`, and the maintenance step): bounded units that delete `ch.batch`, `ch.lseg`, `ch.gtag` and
   `ch.ltag` rows of what a switch left without a reader. The staged rows lose their names and are collected (3).

**Search and reads (2.6).** Every read is M2. The read budget: a selected row's cost is stored beside it when it is
staged (`cost`: `ReadBudget.bytes` of the JSON object the port names for the row, computed by the port's own
function), so the charge is `sum(cost)` in one statement before the rows are fetched by a second, both of the same
snapshot; a message page is cut by the same numbers (`SessionReads.scala:54-61`). Derived values are measured in
the JVM as today. The check of the indexing epoch as a read's last step is one more read of `ch.epoch`. Lexical,
literal and semantic search are 5.3.

**Activity and collector progress (2.7).** Activity's reads are statements over `ch.jobby`, `ch.srcby`, `ch.gen` and
`ch.collector` at one snapshot. A collector's report is one unit: the user, the collector's row, the owner's count
if the collector is new (at most 100, `CollectorProgress.scala:38`), put if the sequence is newer. A repeat writes
nothing and costs no slot.

**Accounts, sessions, tokens, groups, receipts, owner mutations (2.8).** Resolving a browser session or a bearer
token is a read (it writes nothing today: census, 8). A sign-in of a configured user verifies the password between
its `SELECT` and its `INSERT` today (`Auth.scala:153-163`); in a unit that would hold the queue for a derivation,
so the verification moves out of the unit and the unit compares the stored material, as Q266 decided for the shared
port (question Q-C5). An owner mutation is one unit: the receipt by request id, the caller's credential row (so "a
credential revoked concurrently either precedes the mutation or follows it" is I6), the operation, the receipt.
`OwnerMutations.attempt`, which undoes a refused step and records the refusal in the same unit (inventory 6.3),
needs a scope inside a unit whose puts can be dropped: an engine extension (7, X4). Purge is one unit that deletes
every logical row of the source (its `ch.rev`, `ch.seg`, `ch.job*`, `ch.ckpt*`, `ch.att`, `ch.gen`, `ch.lseg`,
`ch.batch`, `ch.upload*` rows, found by their `<source>/` or `<job>/` prefixes), writes the tombstone and advances
the security epoch; a source whose rows exceed a block is C7. A rebuild writes one job for each head of the owner
in one block.

**The two epochs.** `ch.epoch/security` and `ch.epoch/indexing` are rows; every unit that makes a change of
`AccessEpochs`' list puts the counter's next value in its block (M6), so "a counter advances in the atomic unit of
the change it counts" is I1. They only grow: every two units are ordered, and a later reading opens at a later
head. Which write paths advance which counter is the port's list, and `AccessEpochsContract` is what holds the
adapter to it, as it holds the in-memory archive.

**MCP runs (2.9).** `capture` and `verify` are one read: the session, its owner and the security epoch at one head
(`RunAuthorization.scala:22-30`).

**Maintenance (2.10).**

| Step | On the engine |
|---|---|
| `pruneCandidates` | Nothing: there is no candidate mask (above). The port allows a step without work |
| `deletePurged` | Completes a purge that was larger than a block (C7); otherwise nothing: the purge deleted the rows, and the bytes are the collector's |
| `sweepUploads` | Units of a bounded number of attempts: an attempt past its lease by `stamp` ends Expired; the `ch.part` rows of ended attempts are deleted; an ended attempt older than the retention is forgotten |
| `sweepStaged` | Units that delete the `ch.sgen`, `ch.gen` and `ch.batch` rows of a staged generation no run continues, each advancing the security epoch |
| `retire` | The bounded units of retirement |
| `tune` | The engine's collection pass (3): it changes no answer of any port, only what reads cost, which is this step's definition (`StorageMaintenance.scala:71-74`) |

**Start-up (`ArchiveLifecycle`).** `start` makes the tables by repeatable statements (P5 of the engine's design),
then runs the first phase as one unit: the supersession of unfinished jobs of older revisions (the keys of
`ch.jobq`), the fill of order values, the registration of profiles, the reconciliation of users, tokens and
sessions, the seeding of targets, the security epoch. The later phases have nothing to do on a store this release
wrote. The first unit of a process also checks the chain of headers from the floor (3.3). `reseedClaimOrder` is one
unit. **A second process** may do everything: it is refused where the first committed in between, and it costs the
first process the units it had open (4.6). What it may not do is what no process may: run as two engines on one
database in one process `[R shared/clickhouse-runtime/README.md:415]`.

### 2.5 The ports' guarantees, one by one

Only sentences that are not already covered by M1 to M8 as a rule.

| Port | Sentence | Kept by |
|---|---|---|
| `JobClaims` (`JobClaims.scala:25-30`) | "The claim and a change of such an owner … take effect one after the other, and a claim may wait for such a change" | The owner's rows are read at `H`; a change committed first is seen, one committed later finds the job taken |
| `JobClaims` (`:38-46`) | What a claim ends on its way: the older-revision jobs "a unit of its own, which stays whatever becomes of the claim"; the `lease-exhausted` jobs "in the unit of its take: a claim that fails has ended none, one that takes nothing has" | Two units, as written; a claim that takes nothing and ends a `lease-exhausted` job commits a block |
| `SessionArchive`, holds (`Core.scala:390-398`) | "A hold is the store's state: every archive opened on the store honours it" | The hold's end is `t1` of `ch.jobq`, compared with `stamp` in the candidates statement |
| `SessionArchive`, publications (`Core.scala:415-420`) | A part "is written whole, together with the step at which a repeat starts, or not at all"; a part "the store … cuts at the time limit it enforces … leaves nothing of itself" | The record unit; a part whose staging failed or timed out is never recorded |
| the same (`:425-427`) | "A publication of another run of the job … continues nothing: what the job had staged before is abandoned at its start" | The start's unit deletes the other runs' `ch.sgen` |
| `SessionArchive`, monotonic (`:412-414`) | "never by one of an older revision" | `PublicationRules.switch` over the source read at `H` |
| `SessionReads` (`SessionReads.scala:12-13`) | "One state … `statuses` counts and lists in one state" | M2; count and page are one statement |
| `SessionReads` (`:30-34`) | A read fails `unavailable` when an owner's indexing was switched "between the state it read and its return" | The indexing epoch is read in the snapshot and once more after the read |
| `ReadBudget` (`ReadBudget.scala:9-15`) | "measured inside the store and charged to the admission before any of it leaves the store"; "no row of the refused selection was fetched" | `sum(cost)` first; the stored cost is the port's number, so every backend charges the same |
| `ReadBudget` (`:19-22`) | "A statement of an admitted read is ended after 5 seconds" | `max_execution_time` of the adapter's statement; the engine sends 20 s today (the same line): the engine has to take a bound for one statement (7, X2) |
| `AccessEpochs` (`AccessEpochs.scala:34-37`) | "Each call is a unit of work of its own that only reads … Where the store can, it waits for no unit of work that writes" | `engine.read`; it waits for nothing |
| `StorageMaintenance` (`StorageMaintenance.scala:38-41`) | "Bounded … no unit holds what a writer or a reader needs for longer than its bound" | Units of a bounded number of rows; the collector's statements are no units and hold nothing (3) |
| `StorageMaintenance` (`:25-26`) | "A store whose semantic search examines every entry it may answer has no such budget and no such refusal" | The exact scan; a search is answered before and after a pass |
| `ArchiveLifecycle` (`ArchiveLifecycle.scala:59-60`) | "a store that cannot make the later of two wait fails it with the store's `conflict-with-writer`, and nothing of it exists" | The slot |
| `CollectorProgressStore` | The limit of 100 collectors is atomic (inventory 6.1) | The count is read at `H` |
| `StorageFailure` (`StorageFailure.scala`) | The classes | `store-unavailable` is `Unavailable`; `outcome-unknown` is `OutcomeUnknown`; `runtime-closed` is `Closed`; `admission-*` are `Unavailable`; `unit-too-long` is `DeadlineExceeded`; `LockTimeout` and `LeftoverStaging` never occur. `conflict-with-writer` and `unit-too-large` have no class: C3, C7 |

### 2.6 What cannot be kept as written

The equivalent, for Chronicle, of section 6 of the engine's design. C1 and C2 are its rows P15 and P21.

| # | Sentence | Problem | Proposal |
|---|---|---|---|
| C1 (P15) | `JobClaims.scala:47-52`: "To select and to take, a claim waits for no unit of work that holds a source or a job … A claim never waits for another claim". Inventory 7.3: a renewal's latency "bounded independently of every other load on the store" | In a process every unit that writes waits for the unit in front of it, a claim and a renewal too. With one unit a block that was 502 ms at the median behind 16 busy submitters; with groups 54 to 81 ms `[O 02 D]`. Nothing is reserved for renewals: a server that stalls delays them with everything else, as a PostgreSQL that stalls delays its reserved connection | "A claim waits for no unit that holds a source or a job: on a store that orders its units it waits for the units in front of it, each short. Between processes it never waits and may be refused." For renewals: "a renewal waits for at most the block in front of it". The worker's margin is 270 s (lease 300 s, renewal each 30 s, `Models.scala:863`) |
| C2 (P21) | `Core.scala:428-430`: "Two attempts of one job never write staged parts at once: a publication that finds an earlier attempt of its job still writing fails with a `StorageFailure` of class LeftoverStaging and has written nothing". Inventory 7.4: "work of a superseded attempt cannot land after its successor started" | A staged `INSERT` the client gave up is finished by the server `[D 2.8]`, and nothing can wait for it. Its rows are under a stage that no unit can record any more: the record needs the claim, which is gone | "… never *record* staged parts at once. What an attempt that lost its job still writes is never part of a generation: it cannot become visible, and the store removes it." `LeftoverStaging` stays in the vocabulary for PostgreSQL and is never raised here |
| C3 | Every write operation of `SessionArchive`, `IndexCheckpoints`, `StorageMaintenance` (`:45-46`: a step "by itself makes no writer fail"), `ArchiveLifecycle` | A unit fails `conflict-with-writer` when another process committed between its read and its commit, whatever either touched. Chronicle's `StorageFailureClass` has no such class; taken for `Unavailable` it would hold a job with back-off for a refusal that asks only to be made again | Add the class (`ConflictWithWriter`: nothing took effect; make the unit again at once, a bounded number of times, the attempt not charged), by unifying `chronicle.StorageFailure` with `ponygirls.storage.StorageFailure` as the engine's design left open (its 6.2). For maintenance: "… makes no writer of its own process fail" |
| C4 | `Core.scala:433-435`: "Nothing fences the part's own write: a part in flight when the lease ends or the job is claimed again may still complete. It writes rows of its run, which a later claim of that run would write alike" | Here the part's record is fenced: a part in flight when the lease ends is not recorded, and the later claim stages it again | "A store may fence a part's write; a part that was not written is written by the next attempt." Stronger than today, and the sentence as it stands describes PostgreSQL |
| C5 | Inventory 7.1, 7.6, 7.7: exclusion per source, per owner, per job | Kept, and coarser: every two units that write are ordered, whatever they name `[D 6.3, P2]`. A long unit holds every writer | State each as its effect (as S2-P did for `lockOwners`). Keep units short: C6 |
| C6 (P19) | No port of Chronicle bounds a unit's duration | A unit must commit within 60 s of its opening read `[D 5.2]`. The longest candidates: an owner rebuild or a bulk retry over all of an owner's sources and jobs; the start's first phase; a purge | State the bound and the code in each port. A rebuild over 50 000 heads is 50 000 to 150 000 row versions and was not measured (9) |
| C7 (P20) | `Auth.scala:434-440`: a purge deletes everything of a source in one transaction; a rebuild upserts a job for every head | One block holds at most 1 048 449 row versions and 256 MiB. A source's logical rows are its revisions, segments, jobs, checkpoints (one for each window and part of each run), ledger rows, generations: tens of thousands for a session of a thousand windows indexed several times; more than a block only for a pathological source | "A purge makes the source unreadable and removes its revisions, generations and jobs at once; a store may remove what else it kept of them afterwards (`deletePurged`)": the tombstone and the rows readers select by in the unit, the rest in bounded units. `unit-too-large` gets a class with C3 |
| C8 | `StorageMaintenance.scala:42-44`: "Two calls of a step, in one process or in two, at once … leave what one leaves" | Kept for what they leave. Between two processes one call's unit can fail `conflict-with-writer` and its pass ends; the next pass does the rest, which the port allows ("the next pass runs every step again") | None needed beyond C3 |

Not a sentence: `SessionArchive.publishProblems` answers "A failure of the store inside a part is a
`StorageFailure`; whatever its class, the parts written before it stay staged" (`Core.scala:487-488`), which holds:
recorded parts are committed work of the job, and the next attempt resumes after them `[D 5.7]`.

## 3. Deletion and collection

The engine's design leaves this to one paragraph `[D 5.8]` and the engine builds none of it
`[R shared/clickhouse-runtime/README.md:399-400]`. What follows is that paragraph worked out as far as Chronicle
needs it, with one correction that an experiment forced (3.2, the order of the two deletes).

### 3.1 What is deleted logically, and when its bytes go

A logical delete is a version with `deleted = 1` in the block of the unit that deletes `[D 5.8]`. From that slot on
no reader finds the row. The bytes go later, in two steps: a row version is *garbage* once no snapshot that is still
in use can read it, and a pass of the collector removes garbage.

| What Chronicle deletes or replaces | The unit | What becomes garbage |
|---|---|---|
| A source (purge) | the owner mutation | every version of its logical rows; every staged row of its stages: messages, raw, records, fragments, passages, pieces, vectors, values |
| A replaced generation's vectors and tag counts; a generation that a rebuild retired | the switch, then `retire` | the `ch.batch`, `ch.lseg`, `ch.gtag` versions; the vectors of a replaced generation (its pieces stay while a view of it can be read); everything of a retired one that no later version of its lineage shares |
| An ended upload | `abort`, `sweepUploads` | its `ch.part` rows and the staged rows of its parts that no revision holds |
| A staged generation without a run | the next publication's start, `sweepStaged` | `ch.sgen`, `ch.gen`, `ch.batch`, and what was staged under them |
| A superseded job's partial answers, a discarded checkpoint | the claim's write that ends it, `discardCheckpoints` | the rows and their staged values |
| Every rewrite of a row | any unit | the versions before the newest: of `ch.job` and its index rows (each renewal, progress report, checkpoint and failure record), `ch.upload` (each part), `ch.collector` (each report), `ch.epoch`, `ch.src`, `ch.sgen` |
| A stage that no unit recorded | none | all of it: a refused or failed unit, a crash between staging and recording, an ingest that staged for a head that moved, an attempt that lost its job |
| A header | none | every header below the floor |

How fast the log grows without collection, by 4.2's formula: at the size of 30 users 9 units a second are 0.8
million headers and about 2 million row versions a day; the chain check of a starting process reads every header
(1.0 s for a million `[R shared/clickhouse-runtime/README.md:189]`).

### 3.2 The rule

*The floor.* A pass reads the head and the server's clock and takes as its floor `F` the newest header whose
`issued_at` is older than the *horizon* by that clock. The horizon is at least twice the longest life of a snapshot:
a writing unit's block is refused 60 s after its opening read (`not_stale`), and every statement of a unit carries
the unit's deadline as a server-side check (`snapshot-expired`) `[D 5.5, 11 d]`; a reading unit's life is the
engine's `UnitLimits.duration`, which its configuration allows up to an hour
(`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala:140-142`). Proposed: horizon 10
minutes, and an engine refuses a configuration whose unit duration exceeds half of the horizon recorded in the
store. So no unit that can still read or commit holds a head below `F`. The rule is time on one clock, the
server's, as `[D 5.8]` has it; no reader registers anywhere.

*Garbage at `F`:*

1. **Superseded versions**: every version with `seq <= F` that is not the newest version with `seq <= F` of its
   key. Any subset of them may be removed at any moment: the state at a head from `F` on reads, for each key, a
   version that is the newest at or below `F`, or a newer one.
2. **Lone tombstones**: a version with `deleted = 1` that is the *only* version with `seq <= F` of its key. Removing
   it changes no state from `F` on (absent either way).
3. **Headers** with `seq < F`, once the floor is recorded (3.3).
4. **Unnamed stages** of a staged table: a stage that no version left in `control` names, opened longer ago than
   the *staging horizon* (3.4).

*The order of 1 and 2 is part of the rule.* My first version deleted both by one statement ("every version at or
below `F` but the newest live one of its key"). Before and after such a statement every state from `F` on is the
same `[O 03 A]`; **during it, it is not**: a mutation rewrites one part after another, and where a tombstone's part
is rewritten before the part of an older version of its key, that version is the newest again and a deleted row is
read. Four readers beside the collector met it: 6 wrong states of 448 in one run, 1 of 482 in another (95 091 keys
at head 32 where there were 94 921) `[O 03c one]`. With the two deletes in order, the second sent only when the
first has ended, 789 reads were all right, and 389 units committed beside the pass `[O 03c two]`. The second
delete protects itself: its condition is evaluated against what the table holds then ("the only version at or
below `F`"), so a tombstone whose older versions are still there, after a crash of the first delete, stays for
the next pass.

*Observed of the rule* `[O 03]`, on a log of 1 000 160 versions in 60 slots with `F` = 30:

- 654 943 versions were garbage. The state at each of 11 heads from the floor on was the same before and after;
  the state at heads 25 and 29 was not, which is why the floor is what it is.
- A second pass found nothing to do.
- After the headers below 30 were deleted the chain began at 30 and had no break.
- **A slot's token stays used** after every operation of a collector that was tried: a merge of all parts; a
  lightweight `DELETE` in both modes, of the slot's own rows and of another slot's in the same part; `ALTER DELETE`
  of other rows and of all of the slot's rows; `APPLY DELETED MASK`; a merge after a delete. In each case a block of
  another unit sent under the slot's token was dropped `[O 03 C]`. So collection does not reopen a slot (I2). Not
  tried: the server's later removal of a part that a delete left empty. A block for a slot below a floor would in
  any case be older than 60 s and is refused `not_stale` (observed for one stamped 61 s ago).

### 3.3 A pass, statement by statement

A pass is the engine's (`engine.collect`), run by one process as the store's maintenance step (`tune` for
Chronicle). Only its second step is a unit of work.

1. *Read* the head, the clock and the recorded floor; choose `F`. If `F` is not above the recorded floor, skip to 5.
2. *Record the floor*: one unit puts the row `engine.floor` (`n1 = F`, and the horizon). From its slot on, a
   writer's chain check begins at `F`: "the chain check starts at the first header that is there" `[D 5.8]` becomes
   "at the recorded floor", so that it does not matter which headers below `F` are still there when a delete of
   them was interrupted. A writer whose last known head is below `F` (it idled for longer than the horizon) checks
   from `F` instead of reporting a broken chain.
3. *Superseded versions*: `ALTER TABLE control DELETE WHERE <range> AND seq <= F AND (kind, key, seq) NOT IN (SELECT
   kind, key, max(seq) … WHERE <range> AND seq <= F GROUP BY kind, key)`, one statement for each of a bounded number
   of key ranges, each waited for (`mutations_sync`).
4. *Lone tombstones*, when 3 has ended for the range: `… DELETE WHERE <range> AND seq <= F AND deleted = 1 AND (kind,
   key, seq) IN (SELECT kind, key, max(seq) … GROUP BY kind, key HAVING count() = 1 AND argMax(deleted, seq) = 1)`.
   Then the headers: `… DELETE WHERE kind = 'commit' AND seq < F`.
5. *Staged tables* (3.4).

Why `ALTER … DELETE` with the rule as a subquery, and not the forms `[D 5.8]` names `[O 03 B]`:

| Form, for the 655 000 superseded versions of that log | Time | After it |
|---|---|---|
| `ALTER DELETE`, the rule as a subquery, waited for | 0.5 s for one statement `[O 03 A]` | 345 217 rows, 7.7 MiB (from 22.5 MiB): the bytes are gone |
| `ALTER DELETE` of versions listed as tuples, 14 statements of 50 000 | 64 to 67 s, and 3 s to list them | the same |
| lightweight `DELETE` of listed tuples, mode `alter_update` | 80 to 86 s | rows masked, 22.7 MiB until parts merge |
| lightweight `DELETE` of listed tuples, mode `lightweight_update` (patch parts) | 21 to 24 s | 28.9 MiB; a point read 15 to 16 ms instead of 10 to 11 until the patches are merged in |
| lightweight `DELETE`, mode `lightweight_update`, the rule as a subquery | accepted | rows masked |

A listed statement of 50 000 tuples is also longer than the server's `max_query_size` (262 144 bytes), which the
statement has to raise. The 4.1 ms of `[D 2.4]` for a lightweight delete is for one row.

**A crash in the middle.** Nothing of a pass needs another statement of it to be correct: step 3 removes only what
is shadowed, step 4 checks its own condition, the headers are below a recorded floor. Killed at six random moments
of step 3, the server started, every state from the floor on was what it had been, and the mutation went on by
itself to its end `[O 03b]`; killed between two statements of the listed form, the pass was run again and ended
where an uninterrupted one ends `[O 03 E]`. Twice a start of the fixture's server failed after a kill, with the
server's own words "Cannot lock file …/data/status. Another server instance in same directory is already
running": the killed process was not gone yet, and the second start succeeded `[O 03 E]`. (It also shows what the
engine's design left unexamined: one server runs on a data directory at a time.)

**A second process.** Two passes at once compute the same garbage; a delete of what is gone deletes nothing. Their
floor rows are units, ordered by the slot. A pass beside writers: 389 units committed during two passes and each
was found in its slot `[O 03c]`; a writer's block is a new part and no delete names rows above `F`. A process of a
release that does not know the floor row would report a broken chain on a collected store: the layout version is
raised when collection is first run, so that such a release refuses to start.

**A reader's snapshot.** Beside what 3.2 says of the order: a statement that is running while a delete replaces
parts read every state right in `[O 03c two]`. That one statement sees a part either before or after its rewrite is
how MergeTree replaces parts; here it is observed over 789 reads, not proved.

### 3.4 Staged rows

*Which rows name stages* is today each adapter's own knowledge (the retrieval adapter keeps a stage in `s1`, in
`a1` and inside a body `[R shared/retrieval-clickhouse/README.md:56-59]`). The collector has to be told: each
staged table is declared with the kinds that name its stages and an expression over a row's columns that yields
them (for Chronicle: `s1` of `ch.seg` and `ch.part` for `ch_messages`, `ch_raw`, `ch_records` and `ch_fragments`;
`s1` of `ch.batch` for the publication's tables, less the batches whose vectors a switch retired for
`ch_vectors_<d>`; `ch.ckpt` and `ch.partial` for `ch_values`). The *named set* of a table is that expression over
every version left in `control` after steps 3 and 4: the newest at or below `F` and everything above, which is
every version a snapshot in use can read (I5: "a staged row is deleted only after no version within the retention
horizon names its stage").

*A stage that is not named yet* must not be taken for one that never will be. Two rules of the engine close this:
a stage id begins with the server's clock at its opening, and `record` refuses a stage older than the staging
horizon (proposed: one hour, the most a publication's statement may last today, `Core.scala:97`). A pass removes an
unnamed stage only when its id is older than twice that horizon. And once a stage of that age is unnamed it stays
so: a name is written by the unit that recorded the stage or by a unit that read the name in its own snapshot and
puts it again in its block (an adapter must not write a stage id from memory). So the delete may be evaluated
late, or again after a crash, against a later `control`.

*The delete*: `ALTER TABLE <staged> DELETE WHERE stage < '<bound>' AND (namespace, source, stage) NOT IN (<named
set>)`. Measured on 137 MiB of values that do not compress, a third of the stages unnamed `[O 03 D]`: a lightweight
`DELETE` masked them in 53 ms and left the bytes; `APPLY DELETED MASK` then took 0.56 s and left 91.6 MiB; the
`ALTER DELETE` alone 0.63 s. So about 4 to 5 s for each GiB of the parts that hold a matching row, whatever share of
them goes: a pass over the staged tables is run when the unnamed share is worth it (a count of rows whose stage is
unnamed is a read of one column), not every minute. The disk needs room for a second copy of the largest part
while it is rewritten. Not measured: tens of GiB, and the vectors' table.

### 3.5 What the service's user needs

Found by running each statement as a user with exactly the engine's five privileges and then with more
`[O 03 F]`:

| Statement | The five of `nix/clickhouse/README.md:146-152` | With `ALTER DELETE ON <database>.*` |
|---|---|---|
| `ALTER TABLE … DELETE`, lightweight `DELETE` in both modes, `ALTER TABLE … APPLY DELETED MASK` | refused (403, code 497) | pass |
| `ALTER TABLE … APPLY PATCHES` | refused | refused; needs `ALTER UPDATE` |
| `OPTIMIZE TABLE … FINAL` | refused | refused; needs `OPTIMIZE` |
| a read of masked rows (`apply_deleted_mask = 0`, `_row_exists`) | passes | passes |
| `system.parts`, `system.mutations` | refused | refused |
| `TRUNCATE` | refused | refused |
| `ALTER TABLE … DROP PARTITION` | refused | **passes** |

**One privilege more: `ALTER DELETE` on the service's own database.** The recommended pass needs nothing else; it
does not read `system.parts` (it waits for its mutations by `mutations_sync`, and counts rows by reading). What the
privilege also allows is to delete any row of the service's own tables and to drop a partition of them, in its own
database only. Today's "the engine removes and changes nothing in place" (`nix/clickhouse/README.md:157`) is then
true of units of work and no longer of the user. Two ways (question Q-C3): grant it to the service's user; or a
second user for each key that holds `SELECT`, `INSERT` (for the floor's unit) and `ALTER DELETE`, used by the
collection pass alone. `apply_deleted_mask` joins the settings the engine sends with every statement, as its README
foresees (`:261`), if lightweight deletes are used at all; with `ALTER DELETE` alone no row is ever masked.

### 3.6 What it means for Chronicle's ports

- `StorageMaintenance.tune` is the pass (2.4). It keeps the step's sentences: no answer of any port changes; it is
  bounded (statements over key ranges), idempotent and resumable; it holds nothing a writer needs.
- A purged source's rows are unreadable from the purge's slot; their bytes go with the first pass after the
  horizon (control) and with the next pass over the staged tables (content). Whether "some hours later" is soon
  enough for a purge is the owner's (Q-C4). A pass on demand after a purge is possible.
- The security epoch is not touched: collection removes versions, not generations.

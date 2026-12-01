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
   with everything ever written: the claim's candidates statement cost 107 to 112 ms over a queue index of 50 000
   keys of which 2 000 were live, and 16 to 19 ms after collection `[O 04]`. Section 3 designs collection; it needs
   one privilege more for the service's user, `ALTER DELETE` on its own database `[O 03 F]`.
2. **One unit at a time is too slow at the account plane's default size.** Chronicle's fenced units read six rows
   before they write. As the engine runs them today one queue carries 6 to 12 of them a second (a renewal 83 ms, an
   accepted annotation 122 ms, a claim 161 ms, an upload's commit 127 ms; a collector's report 48 ms) `[O 01]`. The
   steady load is dominated by the collectors' progress reports, four each 30 s for every collector whatever it
   does: by the formula of 4.2 a deployment of 3 users uses 8 % of the queue, one of 30 users 54 %, one of 100 users
   (`accounts.signup.maxUsers`) 130 to 180 %.
3. **Reads cost a statement each.** A read of `control` costs 6 to 10 ms whatever it returns; the engine offers one
   key or one prefix a statement.

**What must be added to the engine** (section 7): a scope inside a unit whose writes can be dropped
(`OwnerMutations.attempt`, and a member of a group whose work fails); several reads in one statement (4.4);
collection (3); several queued units in one block (4.5: group commit). Not needed: renewals outside the log, and
validation instead of refusal while one process writes (4.6).

**Group commit, measured with real blocks** `[O 02]`: 64 submitters of a renewal's unit got 28 units a second from
the engine's protocol as it is and 685 with groups whose reads are declared and read by one statement (103
with a statement for each member); a report's unit, which reads nothing new, 43 against 1 113. A renewal
beside 16 busy submitters waited 502 ms at the median as things are and 54 to 81 ms in a group. One header and one
version of a key in a slot, serial semantics inside a block, a second writer, an ended lease, a failing member and
eight kills of the server were each checked (4.5).

**Sizes** `[O 04]` (one part per table, warm, 4 threads a statement): a page of 100 messages 6 to 8 ms and its
charge 4 ms whatever the archive holds; Find in a session of 200 messages 14 ms; the lexical search of 200 000
pieces 11 ms under one owner and 64 ms under all; the semantic search an exact scan, 36 ms for one owner's 2 000
vectors of 1 024 dimensions, 178 ms for ten owners' and 701 ms for all 200 000 (781 MiB), so the vectors are ordered
by owner. Reading a search's scope from `control` adds 8 ms for 500 published sources and 85 ms for 50 000.

**Two findings that changed the design.** Collection must delete superseded versions first and tombstones only
when they are alone: the one-statement rule gave readers a deleted row back while it ran `[O 03c]` (3.2). And a
slot's token stays used through every operation of a collector that was tried `[O 03 C]`.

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
every result file prints the load average at its parts (12 to 58 during the kept runs). The experiments send the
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
  applying. Measured: 2 500 keys under five owner prefixes 25 to 28 ms, the same answer from 50 000 keys by id 89
  to 90 ms `[O 04]`.

- **M9. A search's scope is one kind, read in the search's own statement.** Staged pieces and vectors are visible only
  through the stages a published generation holds (I5), so every search first needs the stages of the published
  generations of the sources its reader may read. They are kept as one small row for each published source, keyed by
  owner (`ch.pub`), written by the switch and deleted by a purge and a retirement, and the search's statement restricts
  the staged table to them. Measured `[O 04]`: 8 to 9 ms for one owner's 500 sources, 82 to 85 ms for 50 000 sources
  under one prefix, and 46 to 49 ms for ten owners' 5 000, because each declared table costs about 5 ms whatever it
  holds: a declared table of several prefixes belongs to X2.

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
| `ch.pub` | `<owner>/<source id>` | the published generation of the source: the stages, with their ranges of ordinals, that hold its pieces and vectors | `a1` stages | what `GenerationRows.piece` joins for a search (M9) |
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

The engine's staged tables have text columns, text columns with the text index and one vector column, and their
order is fixed as above (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:38-75`). `cost`,
`file` and `byte_offset` are numbers: they travel as digits and are read through `toUInt64` in the adapter's
statements, or the engine gets a numeric column (a small part of X2, section 7). The experiments' tables are these
with the owner as `namespace`.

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
names them (3.2). Measured `[O 04]`: a window of 4 MiB (five segments fetched) 28 ms, of 1 MiB 6 to 7 ms,
the file's size from 64 segments 3 to 4 ms. The content is text: the PostgreSQL column is `text`, segments are cut
at line ends (`EpochWriter.scala:146-171`), so a `String` through `JSONEachRow` carries it `[D 2.8]`. The window is
1 MiB larger than its bytes at the most; `RawStream`'s 4 MiB (`RawStream.scala:87`) stays below the engine's bound
of 64 MiB an answer (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37`).

**Jobs, claims, leases, checkpoints (2.4).**

| Operation | On the engine | How its guarantees hold |
|---|---|---|
| `claim`, `claimInLane` | A read first: the candidates statement over `ch.jobq`, the users, targets and preferences (one statement; 16 to 19 ms over 2 000 live keys `[O 04]`). No candidate and nothing to end: `Idle`, without a unit. Else one unit ends the older-revision Running jobs with ended leases (`ClaimRule.endedOlder`), and a second one reads the candidates again at its head, takes the first by `ClaimRule`'s plan, reads its revision's envelope and writes `ch.job` and `ch.jobq` (fence + 1, attempt charged, lease `stamp + leaseSeconds`) and the `lease-exhausted` jobs of the owners it asked | "At most one takes it": I6. "The job is, at the take, the job of its head": the source is read at `H`. "Never waits for a claim": in a process a claim waits for the unit or the block in front of it (C1). Nothing is ever held, so nothing is passed and no claim ends `Contended`, which the port already says of an archive whose claims run one at a time (`JobClaims.scala:52-54`). Both orders are `ClaimRule`'s plan over the same rows; the owners' and sources' orders are orders of text by bytes |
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
4. *The switch* (`Database.scala:847`): one unit reads the authority, `ch.sgen`, the generation's `ch.batch` rows, the
   source and its published generation, the parent, the rebuild cohort; applies `PublicationRules.switch`; and writes
   `ch.gen`, the lineage's segments (`since`, `until`), the tag counts, `ch.retire`, `ch.src.published`, `ch.srcby`,
   `ch.pub` (M9), the cohort and the job, Complete. `valid_until` is the lease: a lease that ends inside the unit leaves
   nothing of it, which is the sentence of `Core.scala:409-410`.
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

**The other rows of the inventory's section 2.**

| Integration point | On the engine |
|---|---|
| `OwnerTargets`, `IndexProfiles`, `IndexProfileCatalog.register` | `ch.target`, `ch.profile`, `ch.space`; a registration reads, compares and puts if absent (a registered profile is immutable) |
| `ChronicleIndexing` (an owner's eligibility and its epoch) | the preference rows of the shared account adapter, read in the unit's or the read's own snapshot. The unit that changes a preference is the shared adapter's, entered through Chronicle's bridge (`Auth.scala:195-198`), which puts both `ch.epoch` counters in the same block when the choice switches (M6): what the trigger of `migrations/032` does |
| `ClaimOrderSeed` (the start's fill, the reseed) | puts of `ch.job` and `ch.jobq` in the first phase's unit; `reseedClaimOrder` one unit over the unfinished jobs |
| `StaticTokens.reconcile` | in the first phase's unit; the table lock against mint and revoke (`StaticTokens.scala:33`) is the order of units |
| `RetryFailedJobs`, `ReindexCohort`, `OwnerReindex`, `OwnerProfileSwitch` | inside the owner mutation's unit: the owner's sources and jobs are read under the owner's prefixes at `H`, the selection's hash is computed over them in the JVM (it is today, over rows streamed under locks), no temporary table |
| `SemanticLeg` (the scan's budgets, the second pass) | nothing: the scan is exact and has no budget |
| `ReadMaterialization`, `ReadSources`, `IndexedRead` | the read's snapshot, the stored costs, the second reading of the indexing epoch |
| The account diagnostics of `Main` | reads |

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

*The order of 1 and 2 is part of the rule.* My first version deleted both by one statement ("every version at or below
`F` but the newest live one of its key"). Before and after such a statement every state from `F` on is the same `[O 03
A]`; **during it, it is not**: a mutation rewrites one part after another, and where a tombstone's part is rewritten
before the part of an older version of its key, that version is the newest again and a deleted row is read. Four readers
beside the collector met it: 1 wrong state of 482 (95 091 keys at head 32 where there were 94 921) `[O 03c one]`, and 6
of 448 in the run that found it, whose output was replaced. With the two deletes in order, the second sent only when the
first has ended, 789 reads were all right, and 389 units committed beside the pass `[O 03c two]`. The second delete
protects itself: its condition is evaluated against what the table holds then ("the only version at or below `F`"), so a
tombstone whose older versions are still there, after a crash of the first delete, stays for the next pass.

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

| Form, for the 650 000 superseded versions of that log | Time | After it |
|---|---|---|
| `ALTER DELETE`, the rule as a subquery, waited for | 0.4 s; and 0.8 s for the 5 000 lone tombstones `[O 03 A]` | 345 217 rows, 7.7 MiB (from 22.5 MiB): the bytes are gone |
| `ALTER DELETE` of versions listed as tuples, 14 statements of 50 000 | 60 to 67 s, and 3 s to list them | the same |
| lightweight `DELETE` of listed tuples, mode `alter_update` | 77 to 86 s | rows masked: 22.7 MiB until the parts are rewritten; a point read 12.9 ms instead of 9.5 |
| lightweight `DELETE` of listed tuples, mode `lightweight_update` (patch parts) | 20 to 24 s | 28.8 MiB; a point read 15.5 ms instead of 10.6 until the patches are merged in |
| lightweight `DELETE`, mode `lightweight_update`, the rule as a subquery | 0.35 s | rows masked, as the row above |

The times of the listed forms are of the kept run and of earlier ones whose output was replaced. A listed statement of
50 000 tuples is also longer than the server's `max_query_size` (262 144 bytes), which the statement has to raise. The
4.1 ms of `[D 2.4]` for a lightweight delete is for one row.

**A crash in the middle.** Nothing of a pass needs another statement of it to be correct: step 3 removes only what is
shadowed, step 4 checks its own condition, the headers are below a recorded floor. Killed at six random moments of step
3, the server started, every state from the floor on was what it had been, and the mutation went on by itself to its end
`[O 03b]`; killed between two statements of the listed form, the pass was run again and ended where an uninterrupted one
ends `[O 03 E]`. A start of the fixture's server failed after a kill (once in the kept run, twice in an earlier one),
with the server's own words "Cannot lock file …/data/status. Another server instance in same directory is already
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
`DELETE` masked them in 48 ms and left the bytes; `APPLY DELETED MASK` then took 0.54 s and left 91.6 MiB; the
`ALTER DELETE` alone 0.55 s. So about 4 to 5 s for each GiB of the parts that hold a matching row, whatever share of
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
foresees (`shared/clickhouse-runtime/README.md:261`), if lightweight deletes are used at all; with `ALTER DELETE`
alone no row is ever masked.

### 3.6 What it means for Chronicle's ports

- `StorageMaintenance.tune` is the pass (2.4). It keeps the step's sentences: no answer of any port changes; it is
  bounded (statements over key ranges), idempotent and resumable; it holds nothing a writer needs.
- A purged source's rows are unreadable from the purge's slot; their bytes go with the first pass after the
  horizon (control) and with the next pass over the staged tables (content). Whether "some hours later" is soon
  enough for a purge is the owner's (Q-C4). A pass on demand after a purge is possible.
- The security epoch is not touched: collection removes versions, not generations.

## 4. The write load against one writer queue

### 4.1 Units and statements per occurrence

"Today" is the census of the PostgreSQL adapters (read by the helper, section 1): transactions that write and their
statements, reads + writes, without the reset before and the `COMMIT` after each. No statement traces of these
operations on ClickHouse exist; the traces under `.local/storage-ports/evidence/` are PostgreSQL's and were not used
beyond the census. "On the engine" counts the queue's time only: a unit is its opening read, its reads, one block
and its read-back; staged `INSERT`s are before it.

| Operation | Today | On the engine | How often |
|---|---|---|---|
| A collector's report (`CollectorProgress.scala:10-19`) | 1 transaction, 3 to 4 + 1; a repeat writes nothing | 1 unit: 2 rows read, 1 written | at least 4 in each cycle of 30 s of every collector, 2 more around each upload (`chronicle/collector/src/collector.ts:195, 227, 282, 469, 473, 534`; `chronicle/collector/src/config.ts:19`) |
| `ingest` (`Database.scala:268`) | 1, 17 + 7 and a batch for each 128 rows | 1 read, the staged rows, 1 unit: about 9 rows and a range read, 8 to 11 written | where a collector uses `uploadProtocol: "whole"` |
| Upload `open`, `part`, `commit` (`Uploads.scala:46, 72, 95`) | 1 each: 13 to 15 + 2; 11 + 4 and batches; 13 + 9 | 1 unit each; a part's rows staged first | a file is read once it was quiet for 60 s (`quietMs`): one upload for each pause of a session, `2 + ⌈appended bytes / 8 MiB⌉` units |
| A claim (`Database.scala:407, 415, 425`) | 2 transactions, 12 to 17 statements, 1 write | 1 read; 1 unit (and one more when older-revision jobs are to be ended) | once a job |
| An idle lane's poll | 2 transactions that lock and write nothing, 12 to 18 statements | 1 read, no unit | each idle lane every second (`Models.scala:154`); lanes 4, range 1 to 8 (`Core.scala:85`) |
| `renew` (`Database.scala:666`) | 1, 7 + 1 | 1 unit: 6 rows read, 1 to 3 written | each running job every 30 s (`Models.scala:863`), and after each rejected or continued answer |
| A window: `windowWork`, `reserveAnnotation`, `checkpoint` or `acceptAnnotation`, for each embedding part `windowWork`, `authorizeModelDispatch`, `checkpoint`, then `progress` (`Models.scala:203-225, 259, 361`) | 4 + 3E transactions of which 3 + E write, 74 + 52E statements (E parts of 16 pieces) | 1 + 2E reads and **3 + E units**, each 6 rows and a range read; values staged | once a window, whose time is the model's |
| `fail`, `holdTransient`, `holdProvider` | 1, 7 to 8 + 1 | 1 unit | a failed attempt |
| A publication (`Database.scala:697-889`) | start 1; parts ⌊R1/500⌋ + 1 and ⌊C/Bp⌋ + 1; search rows ⌈C/500⌉; switch 1; retirement | start 1 unit; a unit for each part, its rows staged; switch 1 unit; retirement in bounded units. No search-row phase | once a job: 5 units for a session below 500 passage rows and 337 pieces |
| Sign-in, sign-out, a token, an owner mutation, a purge, a profile switch | 1 each | 1 unit each (a purge: C7) | a person's pace |
| A maintenance pass (`EpochMaintenance.scala:23`) | 12 transactions when idle, 3 of them deletes of nothing | reads; units only where there is work | every 60 s |
| A start | 4 transactions | 1 unit | a start |
| Every read: sessions, search, Activity, hints, raw, credentials, MCP | no write (census, 12) | no unit | |

### 4.2 The workload assumed

Production figures were not available. The parameters and their defaults are the repository's; the three that are
not in it are marked *assumed*.

| Parameter | Value | From |
|---|---|---|
| Collectors `C` | one to two for each user | *assumed*; at most 100 an owner (`CollectorProgress.scala:38`) |
| Reports of a collector | 4 a cycle of 30 s: 0.133 a second | above |
| Uploads of a collector `u` | 20 an hour: one session that pauses for a minute every three | *assumed* |
| Units of an upload | 3 (one part) | above |
| Busy lanes `L` | up to `indexing.annotationSessions` (4; at most 8) | `Core.scala:64, 85` |
| Units of a window | 4 (E = 1) | 4.1 |
| Time of a window `t_w` | 10 s, 5 s for a fast model | *assumed*; `annotation.timeoutSeconds` is 60 in `chronicle/config.example.json` |
| Users | at most 100 by default | `accounts.signup.maxUsers` (`Core.scala:41`) |

Writing units a second: `λ = C·(4/30 + 3u/3600) + L·(4/t_w + 1/30)`, plus what people do by hand. The share of the
queue's time that they use: `ρ = Σ λᵢ·tᵢ` with the queue time `tᵢ` of each kind of unit from 4.3.

| Size | `C`, `L`, `t_w` | Units a second | `ρ`, reads as the engine offers them | `ρ`, reads in one statement (4.4) |
|---|---|---|---|---|
| 3 users | 5, 1, 10 s | 1.2 | 0.08 | 0.06 |
| 30 users | 50, 4, 10 s | 9.2 | 0.54 | 0.40 |
| 100 users | 150, 8, 5 s | 29 | **1.77** | **1.32** |

The collectors' reports are the largest part at every size (0.03, 0.32 and 0.96 of the queue), and they do not
depend on what the users do.

The acceptance harnesses give sizes of single operations, not rates (their constants were read, not their bodies):
`chronicle/scripts/upload-bounds.py:58-68` uploads one file of a deployment whose limits are 8 GiB and 2 000 000
messages, in parts of 8 MiB with records up to 32 MiB, and judges pages of 100 messages below 64 MiB, a download
of at least 5 MB a second and names 1.0 s for an archive search of a rare literal (`:81-87`; how it judges was
not read);
`scripts/restart-acceptance.py:60, 71-76` sends 1 000 requests to each service and restarts PostgreSQL under a
cohort of jobs that must complete within 20 minutes. On the engine such an upload is 1 026 units, one for each
part, over the minutes it takes, each after its part's staged rows: a share of 0.2 to 0.3 of the queue while it
runs, by 4.3's 55 ms and a part every 200 to 300 ms (*inferred*, not run); its revision holds 1 024 segments,
which a page finds by one range read of `ch.seg`. The literal search's second is 8 GiB at 5.3's rate of 40 ms a
GiB of generated text, which real text may not keep (9).
Idle lanes are not in `ρ` because their polls are reads; run as units, as Haystack's worker's polls are `[D 6.4,
P4]`, three idle lanes would add 0.08 to 0.17 (a poll a second each, of an opening read and the candidates
statement).

### 4.3 What one queue carries today

`[O 01]`: a `control` of 341 000 rows shaped as 2.2 (200 users, 20 000 sources, 2 000 open jobs, 200 000
checkpoints); 100 units of each shape, one after another; load average 35 to 57. "Queue time" leaves out the
staged `INSERT`s, which the adapter sends before the unit.

| Unit | Reads as the engine offers them (`get`, `range`) | One declared table for each row (`select`) | One statement for all reads | Queue time, first and last form |
|---|---|---|---|---|
| A collector's report: 2 rows read, 1 written | 47.9 ms, 20.9 a second | 42.8 ms | 36.2 ms, 27.6 a second | the same |
| A renewal: 6 rows read, 1 written | 82.9 ms, 12.1 | 87.2 ms | 48.6 ms, 20.6 | the same |
| An accepted annotation: a value staged, 6 rows and a range read, 4 written | 121.9 ms, 8.2 | 170.2 ms | 107.5 ms, 9.3 | 96 and 81 ms |
| A claim: the candidates statement, 6 rows and a range, 2 written | 160.6 ms, 6.2 | 128.9 ms | 93.4 ms, 10.7 | the same |
| An upload part: 2 staged `INSERT`s, 3 rows and a range read, 3 written | 88.3 ms, 11.3 | 88.9 ms | 80.0 ms, 12.5 | 55 and 47 ms |
| An upload's commit: 8 rows and 2 ranges read, 11 written | 126.7 ms, 7.9 | 114.7 ms | 46.4 ms, 21.6 | the same |

The statements, at the median: opening read 6.3 ms, a point read 8.4 ms, a range read 9.2 ms, the commit `INSERT`
16.6 ms (mean 20.2), the read-back 5.6 ms, a staged `INSERT` 13.5 to 24.4 ms, the candidates statement over a queue
index of 20 000 keys with 2 000 live 47.8 ms. They are somewhat above the second run of `[D E16]` on the same
binary; the host was loaded and each statement carries the 40 settings the engine now sends.

So **the engine as built carries 6 to 12 of Chronicle's fenced units a second and 21 of its smallest**, below the
"10 to 25" of `[D 5.9]`, because a fenced unit reads six rows first. The statement of the adapter with a declared
table for each row is no faster than the reads one by one: a table expression of the unit's state costs what a
read costs.

### 4.4 Several reads in one statement

The engine's `get` reads one key and `range` one prefix. What is proposed (X2 in section 7): `view.getAll(keys,
ranges)`, one statement that reads every listed key and prefix in one pass over `control` by a condition on the
primary key, and returns the newest version of each key at the head. Measured as the third column above: 17.1 ms
at the median for six to ten rows where a point read is 8.4 ms, with 4 of 43 granules read (the plan is in
`results/01_unit_costs.txt`). As a set of `(kind, key)` tuples instead of a disjunction it read the 180 to 190 rows
of a group of 32 renewals in one statement (4.5).

With it, and M7, a unit is four statements whatever it compares: opening read, reads, block, read-back.

### 4.5 Several queued units in one block

**The protocol.** A *group* is the unit of the engine's commit protocol `[D 5.2]`; nothing of its states, its
steps 3 to 6, its in-doubt handling or its tokens changes.

- *Forming.* The queue's consumer takes the units that wait when it is free, at most a bound (64 here) and no more
  than fit one block; it waits for none. With one unit waiting a group is that unit and the protocol is today's.
- *Opening.* One opening read gives the group's head `H` and stamp. One statement reads what the members declared
  (M7, 4.4).
- *Work.* The members' `work` functions run one after another, in the order the units arrived, each once. A
  member's view answers from its own puts, then from the puts of the members before it, then from the state at
  `H`. A member's read beyond its declaration is a statement of its own. A member whose `work` throws leaves the
  group: its puts are dropped, its caller gets its failure, the others go on.
- *The block.* One header (slot `H + 1`, `prev = H`, one commit id, `issued_at` the group's stamp, `valid_until` the
  earliest lease that any member relied on, and in its body the number of members) and **one version for each key**
  that members put, the last of them. A version that a later member replaced was read by the members between them
  and by nobody else.
- *Outcome.* The read-back of the slot decides for all: the group's commit id, and every member is committed and
  answered; another id, and every member fails `conflict-with-writer`; an attempt in doubt keeps every member in
  doubt, each told `outcome-unknown` at its deadline, and the engine resolves the group as it resolves a unit.
- *A refusal by `lease`* of the only attempt leaves nothing of the block. The members whose lease has ended by the
  server's clock get `lease-ended`. The others are sent again under the same token, without running any `work`
  again, if none of them read a put of a member that left; one that did fails `conflict-with-writer`, which is that
  class's meaning: nothing of it exists, make it again. A member whose lease ends within a margin of the stamp is
  committed in a block of its own, so that this is rare.
- *Bounds.* A group commits within the unit's bound of its opening read; the consumer stops adding members when the
  works so far have taken a set time (proposed: 250 ms), so that one long unit delays the others by no more.

**The invariants.** I1 reads: a block is one header and the row versions of one group, at most one for a key, all
with the header's `seq`. I2 to I5 and I7 stand as they are. I6 reads: each member read the state at `H` and the puts
of the members before it; the group lands in slot `H + 1` or nowhere; so the members are serial steps in their
order of arrival between two heads, and no snapshot lies between two of them.

**What a caller can tell.** Order, atomicity of a unit, durability at the call's return and read-your-writes are
as before. New: units of a group commit or fail together, so a conflict with another process or an unknown outcome
is shared by all of them; and a unit waits for the works of the members before it.

**What it asks of an adapter.** Declared reads (M7). Staging before the unit, not inside it: a staged `INSERT`
inside one member's work (13 to 24 ms) holds every member. No derivation and no call to another system in a unit.

**Measured** `[O 02]`, on a `control` of 307 000 rows, real blocks, one committer thread, a closed loop of
submitters, 6 s a cell, load 14 to 33:

| Unit | Reads | As the engine is: 4 / 16 / 64 submitters | Groups of at most 64: 4 / 16 / 64 submitters | Statements a unit at 64 | Latency at 64, p50 / p99 |
|---|---|---|---|---|---|
| Report, 1 row written | none beyond the view | 41 / 41 / 43 a second | 72 / 302 / **1 113** | 3.00 → 0.09 | 1 477 / 1 548 ms → 55 / 89 ms |
| Renewal, 6 rows read, 1 written | a statement for each member | 27 / 30 / 28 | 43 / 77 / 103 | 4.00 → 1.10 | 2 246 / 2 338 → 603 / 694 |
| Renewal | declared: one statement a group | | 57 / 227 / **685** | 0.13 | 91 / 116 |

A block held 2, 8 and 32 members on average. Taking the read-back of a block as the opening read of the next (one
statement instead of two) changed nothing beyond the noise (1 050, 112 and 717 a second at 64): not proposed.

*A short unit beside a busy queue* `[O 02 D]`: a renewal sent every 100 ms beside 16 submitters of renewals waited
502 ms at the median (568 at the 99th percentile) as the engine is, 81 ms (98) in groups with a statement for each
member, 54 ms (86) with declared reads.

*What a block holds and what its faults leave* `[O 02 B, C]`, each with an audit of the log afterwards (no slot with
two headers, none of more than one block by `_block_number`, no break of the chain, no key with two versions in a
slot, every group reported committed present with its count of members, none reported absent present):

- 500 increments of one counter submitted at once came back as 1 to 500, each once, in 8 blocks; the log holds 8
  versions of the counter.
- A second writer that took the slot between a group's opening read and its block: all 20 members
  `conflict-with-writer`, the counter unchanged.
- A lease of member 3 of 6 that ended before the block was evaluated: the server refused the block (code 469,
  `lease`); member 3 `lease-ended`, the other five committed in the next block. The script runs their work again,
  which is simpler than what is specified above and gives the three members after the third other answers than
  "made again by the caller" would; the specified rule was not built.
- A member whose work threw after a put: nothing of it in the block, the other three committed.
- Eight `SIGKILL`s of the server under 16 submitters: 1 508 members answered committed and 46 `store-unavailable`;
  the counter was exactly the sum of those answered committed; one read-back was cut by a kill and asked again.
  No slot was found used up and no void header was needed.

**What it gives Chronicle.** At 29 units a second (100 users) blocks hold one or two members and the queue's time
is that of some 20 to 30 blocks a second; the measured capacity with declared reads is 227 units a second with 16
waiting and 685 with 64. The rate at which the three sizes of 4.2 would saturate was not measured with Chronicle's
mix (9).

### 4.6 What else, and what not

| Lever | Verdict | Why |
|---|---|---|
| Collection (3) | **needed** | the claim's statement, `statuses` and Activity read every version of a kind |
| Reads in one statement (4.4) | **needed** | 4 statements a unit instead of 4 to 12; alone it leaves 100 users at ρ = 1.3 |
| Group commit (4.5) | **needed** from some tens of users on | 4.2 |
| An idle lane's poll as a read | adapter, no engine change | 2.4 |
| Coarser operations in the ports | not needed | the frequent operations are single rows already; a report is one row. Batching reports in the adapter, as Q271 does for Blabber's pulls, is what group commit does for every unit |
| Renewals outside the queue `[D 5.6]` | not needed | 54 to 81 ms behind a busy queue in a group, against a margin of 270 s; and a renewal in the log needs no second place where a lease is |
| Validation instead of refusal `[D 5.4]` | not needed while one process writes | with groups, a commit of a second process fails every member of the group that was open. For `migrate` that is a handful of groups; for a `serve-standby` that writes it is a share of all units (Q-C2). The members' declared reads are what a validation would compare |
| A cache of rows across units | not designed | sound in principle (the opening read says whether the head is this process's own last commit), and it would make a renewal's unit read nothing; group commit with declared reads already costs one statement a group |
| A scope inside a unit | **needed** for `OwnerMutations.attempt`, and it is what drops a member's puts | 2.4 |

## 5. Size

### 5.1 What grows with what

| For each | Rows of `control` (logical rows; versions until collected) | Staged rows |
|---|---|---|
| source | `ch.source`, `ch.src`, `ch.srcby`; a version of the last two for each head switch | |
| revision | `ch.rev`, `ch.receipt`, one `ch.seg` for each append or part, a job with its four index rows | |
| message | | one row of `ch_messages` (the message, its fold, its cost); one fragment for each 3 584 bytes of its fold (`ArchiveProjection.scala:16-17`) |
| MiB of a raw file | | one row of `ch_raw`; one row of `ch_records` for a record with keys |
| window of a job's run | 1 or 2 `ch.att`, 1 + E `ch.ckpt` with `ch.ckhash`; **4 versions of `ch.job` and of its index rows** (4.1), and one more each 30 s | 1 + E rows of `ch_values` |
| generation | `ch.gen`, its `ch.lseg` (4 for a root), one `ch.batch` for each part, its tags | a row for each passage, span, context span, piece; a vector for each piece: 4 KiB at 1 024 dimensions |
| collector | `ch.collector`; **11 520 versions a day** (4 each 30 s) | |
| upload | `ch.upload` with three index rows, a `ch.part` for each part; a version of `ch.upload` for each part | the parts' rows, which the revision then holds |
| block | one header | |

The two that are marked are why collection comes first: the rows that are rewritten most are the ones every
worker's unit and every Activity page read.

### 5.2 Reads

`[O 04]`: tables filled by the server itself; 100 owners; at "scale 1" 2 000 sessions of 200 messages (410 000
messages, 676 MiB uncompressed), 200 000 pieces and as many vectors of 1 024 dimensions (793 MiB); at "scale 4" four
times that (1.6 million messages, 2.65 GiB; 800 000 vectors, 3.1 GiB). One part a table, read from the page cache,
one query at a time, `max_threads = 4` for each statement, load 15 to 27. Medians of 5 or 7.

| Read | Scale 1 | Scale 4 | Grows with |
|---|---|---|---|
| The claim's candidates statement, queue index of 50 000 keys, 2 000 live | 107 ms | 112 ms | every key that was ever in the kind, until collected |
| The same after collection (2 000 keys) | 16 ms | 19 ms | the unfinished jobs |
| `statuses` for a reader of 5 owners, jobs keyed by id (50 000 keys read) | 89 ms | 90 ms | all jobs |
| The same over `ch.jobby`, 5 prefixes (2 500 keys) | 25 ms | 28 ms | the jobs of the owners the reader may read |
| Collection of that `control` (300 000 rows, the two deletes) | 0.7 s | 0.7 s | its rows |
| A page's charge: `sum(cost)` of 100 messages | 4.1 ms | 3.9 ms | nothing: a range of the primary key |
| The page: 100 messages, 81 KiB | 6.3 ms | 7.9 ms | the page |
| Where a message stands, by its id in a session of 200 | 3.2 ms | 3.2 ms | the session |
| Find in a session of 200 messages (300 KiB of fold) | 14 ms | 14 ms | the session; 10 000 messages were scanned in 3 ms for a needle that is not there |
| A window of a raw file: 1 MiB; 4 MiB (five segments) | 7 ms; 28 ms | 6 ms; 28 ms | the window |

Extrapolated by these slopes, not measured: a session read costs the same in an archive of any size, since
`(source, stage, position)` is the primary key; what a reader pays for an archive's size is in the kinds of
`control` it lists (M8) and in search.

### 5.3 Search

**The scope first** (M9). The figures below filter the staged tables by owner alone. Through the scope read from
`ch.pub` in the same statement, with 500 published sources for each owner `[O 04, part 7]`:

| Scope (scale 1 / scale 4) | The scope alone | Lexical, two words | Semantic, 4 threads |
|---|---|---|---|
| one owner, 500 sources | 8 / 9 ms | 12 / 14 ms | 45 / 96 ms |
| 10 owners, 5 000 sources, ten declared tables | 46 / 49 ms | 56 / 68 ms | 235 / 254 ms |
| all owners, 50 000 sources, one declared table | 85 / 82 ms | 104 / 111 ms | 755 / 1 922 ms |

So a scope costs about 2 ms for each 1 000 published sources and 5 ms for each declared table, on top of the search.
Kept as 16 rows of arrays for each owner instead of a row for each source, all owners' scope was read in 15 to 22 ms
instead of 82 to 85; that form rewrites a row of some thirty sources at each switch and is not proposed while a row for
each source costs this little. Not measured: a generation of several stages with ranges (a lineage's versions), which
joins on the stage and compares the ordinal instead of testing membership.

**Lexical: the pieces.** ClickHouse's `text` index over the column `words`, which holds the folded words of a
piece's text, summary and tags, written by the adapter: the rule is the retrieval adapter's `words-v1` `[D 11 g]`
(every word of the query, a word a run of letters and digits under the port's fold, no stemming, no syntax, score
the number of matched words), named in Chronicle's cursors as its own rule so that a cursor of the PostgreSQL
backend is refused (Q254). The scope is before every limit: the pieces of the published generations of the
sources the reader may read, by the primary key, since the table is ordered by owner. Two words `[O 04]`:

| Scope | Scale 1: index on / off | Scale 4: index on / off |
|---|---|---|
| one owner (1 % of the pieces) | 11 / 15 ms | 17 / 28 ms |
| 10 owners | 20 / 39 ms | 69 / 123 ms |
| all owners (200 000; 800 000 pieces) | 64 / 100 ms | 176 / 289 ms |

**Literal: the archive index's text operands and Find.** The port fixes the rule (the fold of the operand occurs
in a stored fragment; `TextFold.position`), so the store compares bytes: `position(value, needle) > 0` over the
fragments of the heads in scope, or over one session's folds for Find. That is a scan. Measured over the messages'
folds: one owner's 20 sessions 3 ms, 10 owners' 5 ms, all 14 ms at scale 1 (330 MiB of fold), and 4, 10 and 49 ms at
scale 4 (1.3 GiB), so about 40 ms for each GiB on four threads; the generated text has eleven distinct characters,
and real text was not measured. *Which index:* a `text` index with `tokenizer = ngrams(3)` is used by the planner
for `LIKE '%needle%'` and not for `position` (the plans are in the result files); with it the same queries took 78
to 668 ms, slower than the scan in every case, and its build made the merge of 2.65 GiB take minutes. On text of
eleven characters every trigram is in every granule, so this says that the index can be used, not what it saves.
Recommended: no index; the scan under the reader's scope, with the port's deadline.

**Semantic: an exact scan** (Q261), of the vectors of the pieces in scope. Nearest 20 sessions `[O 04]`:

| Scope | Vectors, as numbers | 4 threads | 16 threads |
|---|---|---|---|
| one owner, scale 1 | 2 000, 7.8 MiB | 36 ms | 35 ms |
| one owner, scale 4 | 8 000, 31 MiB | 83 ms | 79 ms |
| 10 owners side by side, scale 1 | 20 000, 78 MiB | 178 ms | 173 ms |
| 10 owners side by side, scale 4 | 80 000, 312 MiB | 184 ms | 180 ms |
| 10 owners spread over the order, scale 1 / scale 4 | 78 / 312 MiB | 327 / 230 ms | 328 / 170 ms |
| all owners, scale 1 | 200 000, 781 MiB | 701 ms | 191 ms |
| all owners, scale 4 | 800 000, 3.1 GiB | 2 097 ms | 734 ms |

So: 2.3 to 2.7 ms for each MiB of a scope that is one run of the primary key and below 240 MiB, read by one thread
whatever the statement may use (`[D 2.6]` found the same); above that size the run is read in parallel (312 MiB in
the time of 78); all vectors 0.7 to 0.9 s a GiB on four threads. Setting the two thresholds of concurrent reads to 1
helped the spread scope at scale 1 (328 to 173 ms) and nothing else. This is why `ch_vectors_<d>` and `ch_pieces`
are ordered by owner: a reader's scope is the owner and the owners who share a group with it, a few runs. By these
rates, not measured: an owner with 50 000 pieces (195 MiB) about 0.5 s; a reader whose groups reach every owner of
a 10 GiB table 7 to 9 s on four threads (Q-C6). The hybrid query, several queries at once, a table of many parts
and cold reads were not measured.

**Tags, facets, hints, the archive's browse, Activity** are statements over `ch.srcby`, `ch.gtag`, `ch.ltag`,
`ch.jobby` and `ch.collector` under owner prefixes (M8): of the size of the `statuses` row above. Their folds and
orders are the port's (inventory 4.12): keys are stored folded, and text orders by its bytes, which is code point
order `[D 6.1]`.

### 5.4 A start's checks

The tables' statements are repeatable and cost milliseconds each when the tables exist. The first unit of a
process checks the chain of headers from the floor: 1.0 s for a million headers
`[R shared/clickhouse-runtime/README.md:189]`. Once collection runs, what is above the floor is ten minutes of
blocks, 18 000 headers at 30 blocks a second, and nothing that grows with the archive. The first phase's unit
reads `ch.jobq` (16 to 19 ms for 2 000 unfinished jobs), the users, tokens and sessions.

## 6. Experiments

Run inside `nix develop .#chronicle` as `python3 nix/tests/with-owned-clickhouse.py [--child-timeout-seconds=N]
python3 docs/drafts/20261201-1717-chronicle-clickhouse-design/<script> [arguments]`; each prints the load average
at its parts. `lab.py` holds the engine's statements and settings and the two deletes of 3.2.

| # | Script, arguments of the kept run | Result (`results/`) | What it shows |
|---|---|---|---|
| 01 | `01_unit_costs.py 100` | `01_unit_costs.txt` | Chronicle's six most frequent units on the engine's protocol, three forms of their reads; the statements' costs (4.3, 4.4) |
| 02 | `02_group_commit.py 6 8` | `02_group_commit.txt` | several units in one block: throughput and latency (A), a short unit beside a busy queue (D), serial semantics (B), a second writer, an ended lease, a failing member, eight kills (C) (4.5) |
| 03 | `03_collection.py` | `03_collection.txt` | the rule and its two deletes (A); tokens after a collector's operations (C); forms of the delete (B); staged rows (D); a kill (E); privileges (F) (3) |
| 03b | `03b_kill_during_delete.py 6` | `03b_kill_during_delete.txt` | six kills at random moments of the first delete |
| 03c | `03c_readers_beside_delete.py one`, `… two` | `03c_readers_beside_delete_one.txt`, `…_two.txt` | readers and a writer beside a pass: the one-statement rule gives wrong reads, the two deletes in order none (3.2) |
| 04 | `04_sizes.py 1.0`, `04_sizes.py 4.0` | `04_sizes_scale1.txt`, `04_sizes_scale4.txt` | the reads of section 5; a search's scope read from `control` (its part 7) |

`check_citations.py` checks that every cited file has the cited lines (95 citations). Two things in the scripts
are not what is designed: experiment 02 runs the members' work again after a refusal by
`lease` (4.5), and experiment 01 stages inside the measured time (the table of 4.3 subtracts it).

## 7. A slice plan for Chronicle's step 2

Sizes as in the inventory (S up to two days, M about a week, L more); they are estimates without a spike. Every
slice ends with `scripts/verify` of what it touches and is reviewed as the earlier ones were.

**Engine extensions** (`shared/clickhouse-runtime`; each with cases in `FaultSuite` and `RandomisedSuite` and its
row in the README's "Settings it relies on"):

| # | Slice | What it builds | Fault tests of its own | Size | After |
|---|---|---|---|---|---|
| X4 | A scope inside a unit | `view.attempt(work)`: the puts and deletes made inside are dropped when `work` throws, kept when it returns; stages recorded inside are abandoned with it | a unit with a dropped scope commits exactly the rest; read-your-writes across a dropped scope | S | — |
| X2 | Reads in one statement | `view.getAll(keys, ranges)` (4.4); a declared table of several prefixes (M9); a numeric column of a staged table (2.3); a time bound for one statement of an adapter (the admitted reads' 5 s) | held equal to `get` and `range`, with a unit's own rows, at heads of a randomised log; the bound refuses as `unit-too-long` does | S to M | — |
| X1 | Collection | the floor row and the chain check from it; the two deletes in order and the headers (3.3); staged tables declared with what names their stages; stage ids that begin with the server's clock, `record` refusing an old stage; the horizon recorded and checked against the configuration; `ALTER DELETE` in the provider's grants and its sandbox check (`nix/clickhouse`) | experiment 03c as a suite (readers and writers beside passes; the one-statement form as the mutation that must fail); kills at each step (03b); two passes at once; a stage recorded while a pass runs; an engine without the floor rule refused by the layout version; tokens after a pass | L | X2 (key ranges); Q-C3 |
| X3 | Group commit | declared reads at submission; groups (4.5); a member's outcome; the block's `valid_until`; the margin for a lease; the bound on a group's work time; the retrieval, account and Haystack adapters unchanged (a unit that declares nothing still works) | every case of `FaultSuite` with a group in place of a unit (answer lost, repeat refused, void header, used-up token, restart exit, the held attempt); a member that throws; a refusal by `lease` with members that did and did not read the leaving member's puts; a second engine; `RandomisedSuite` with groups and the audit of experiment 02 (one version of a key in a slot) | L | X4, X2 |

X1 and X3 can run side by side after X2; both change how a unit opens (`Units.scala`), so the second to deliver
merges the first in. The adapters below do not wait for X1 or X3: they are correct on the engine as it is and are
written against a small helper of their own ("the claim's authority at this view") that X2 and X3 then turn into
one statement and a declaration.

**Port changes for a second store** (as S2-P and S2-PB did; PostgreSQL's statements unchanged, shown by a trace):

| # | Slice | What it changes | Size | Needs |
|---|---|---|---|---|
| S2-PC1 | Chronicle's ports that exist | C1 to C8 of 2.6 in `JobClaims`, `SessionArchive`, `IndexCheckpoints`, `StorageMaintenance`, `ArchiveLifecycle`; `chronicle.StorageFailure` unified with `ponygirls.storage.StorageFailure` (the classes `conflict-with-writer` and `unit-too-large`, a bound on a unit's duration), and what the `Worker` and `Http` do for each: a refused unit of a claimed job made again at once within the attempt, as the shared worker does `[D 6.2]`; an idle poll allowed to be a read | M | nothing open |
| S2-PC2 | The ports of F5, F6, F8 | the same for `Credentials` and `OwnerMutations` (the sign-in's verification outside its unit, Q-C5; a purge in two steps, C7), `UploadStore` and `RawStore`, `SearchIndex` and `ArchiveIndex` (the lexical rule's name in cursors; "exact" for the semantic leg) | M | F5, F6, F8 merged |

**The storage** (`chronicle.storage.clickhouse`: one object over one engine that implements every port, as the
in-memory archive does; the shared account adapter in the same units). Each slice adds the ClickHouse leg to the
contract suites named, which then run on three stores; the legs take their server from
`with-owned-clickhouse.py` and fail without it.

| # | Slice | Ports | Contract suites that verify it | Size | Needs |
|---|---|---|---|---|---|
| A0 | Skeleton | tables and kinds, the codec of rows, `ArchiveLifecycle` (its first phase without sessions and tokens), `AccessEpochs`, the three-store fixture | `ArchiveLifecycleContract`, `AccessEpochsContract` (their cases that need no account plane) | M | S2-PC1 |
| A1 | Ingest and session reads | `ingest` with the staged content, `SessionReads` but the chunks, `ReadBudget` with stored costs, `ClaimedMessages` | `SessionReadsContract`, `SessionReadsBoundaryContract`, the read budget's suites, the ingest cases of `ArchiveContract` | L | A0 |
| A2 | Jobs | `JobClaims` in both orders, `renew`, `progress`, `defer`, `IndexCheckpoints`, the failure records and holds | the claim-order contracts of F7, the two contracts of `IndexCheckpoints`, the hold and back-off contracts of F3, `ActivityClaimOrderContract` | L | A1 |
| A3 | Publication | `publishProblems`, `publicationParent`, `retire`, the passages and chunks of `SessionReads`, `sweepStaged` and `retire` of `StorageMaintenance` | the worker contracts under an incremental configuration, the store-neutral cases of `WindowReuseTest`, the staged and retirement cases of `StorageMaintenanceContract` (F9) | L | A2 |
| A4a | Find, context, hints, Activity | `MessageSearchReader`, `ContextReader`, `ExpressionHintStore`, `ActivityIndex`, `CollectorProgressStore` | their contracts, `ActivityContract` | M | A2; beside A3 |
| A4b | Search | `SearchIndex`, `ArchiveIndex` | the contracts F8 adds | L | A3, F8, S2-PC2 |
| A5 | Accounts and owner mutations | `Credentials`, `OwnerMutations` (purge, retry, rebuild, profile switch), `RunAuthorization`, the rest of `ArchiveLifecycle` | the contracts F5 adds, `RunAuthorizationContract`, the session cases of `AccessEpochsContract` | L | F5, X4, A3, S2-PC2 |
| A6 | Uploads and raw | `UploadStore`, `RawStore`, `sweepUploads`, `deletePurged` | the contracts F6 adds (`UploadProtocolTest`, `RawStreamTest` as contracts), the upload cases of `StorageMaintenanceContract` | M | F6, A1, A5 |
| A7 | Selection | the configuration that selects the store, the wiring with `engine.faulted` and the start's wait, the verify set, the native image; then the restart, upload-bounds and indexing-recovery acceptances on ClickHouse, and the measurements of 9 against the bounds | the acceptances | M | F10, all above, X1 and X3 |

What can run in parallel: X4, X2, S2-PC1 and A0 at once; then X1, X3 and A1; A3 and A4a; A4b, A5 and A6 as F8,
F5 and F6 land. What each needs of step 1's open slices: F5 for A5 and for the account sentences of S2-PC2; F6 for
A6; F8 for A4b; F10 for A7 only. The migration tool (step 4) is after A7 and not planned here.

## 8. Questions only the owner can answer

| # | Question | Options and what each costs | Recommendation |
|---|---|---|---|
| Q-C1 | The write load at the account plane's default size (4.2: ρ 1.3 to 1.8 at 100 users on the engine as built) | (a) build X2 and X3 before Chronicle selects ClickHouse: two engine slices, one of them large, and the faults of a group to test. (b) Select ClickHouse for small deployments first (ρ 0.08 at 3 users, 0.54 at 30) and build X3 when a deployment nears it. (c) Change the product: a collector reports when a phase or a counter changed, not four times a cycle; it removes the largest term and changes the dashboard's freshness of an idle collector | (a). Q271's "if measurements of the other services call for it" is met: Chronicle's do. X3 also gives Blabber's pulls what S2-PB2 builds by hand |
| Q-C2 | More than one process that writes | (a) one: `serve-standby` does not write (it forwards, or serves reads), `migrate` and `reseed-claim-order` beside `serve` are allowed and cost it a few units or groups. (b) The stand-by writes: correct; each side's commits fail the other's open groups, a share that grows with the load. (c) Validation of read sets `[D 5.4]`: another engine slice | (a). Whether a stand-by is deployed beside `serve` at all was not read (inventory 8.3) |
| Q-C3 | The collector's privilege (3.5) | (a) `ALTER DELETE` on its own database for the service's user: one grant; the user can then delete its own rows by a statement. (b) A second user for each key, for the pass only: a second credential and connection, the serving user as it is. (c) No collection by the service: the log and every list grow without bound | (a) |
| Q-C4 | What may be collected later (3.6) | A purged source is unreadable at once. Its bytes: (a) with the next pass over the staged tables, daily: up to a day and ten minutes on disk. (b) A pass after each purge: a rewrite of every part that holds a row of the source, 4 to 5 s a GiB. (c) hourly | (a), with (b) as an operator's command |
| Q-C5 | Chronicle's own sign-in verifies the password inside its transaction (`Auth.scala:153-163`) | (a) verify outside, compare the stored material inside, as Q266 decided for the shared port: PostgreSQL's statement order changes for this path. (b) keep it: on ClickHouse a sign-in holds the queue, and with groups every member, for one derivation | (a), in F5 or right after it |
| Q-C6 | The semantic leg at Chronicle's size (5.3) | (a) the exact scan with vectors ordered by owner: 40 to 200 ms for an owner of a few thousand to 20 000 pieces, about 0.5 s at 50 000, seconds for a reader whose groups reach all owners of a large archive. (b) the vector index with post-filtering for wide scopes, its answer taken only when the window is full `[D 2.6]`: not built, and it brings back the refusal that `StorageMaintenance` describes for PostgreSQL. (c) a bound on the vectors a scope may hold, and `unavailable` beyond | (a); measure on real vectors and scopes before production |
| Q-C7 | A source's owner | The vectors and pieces are ordered by owner. If a source can change its owner (the security epoch's list names it, `AccessEpochs.scala:19`; no operation that does it was found), its rows must be staged again under the new owner | Say that a source never changes its owner, or accept the copy |

## 9. Not verified

- **No line of Scala was written or run.** The mapping of section 2 is a design read against the ports' texts; no
  contract suite ran against it. The row kinds and their keys will change where an adapter slice finds a read the
  design did not foresee.
- **The census of 4.1** is a helper's reading of the PostgreSQL adapters; 22 of its citations were checked, not its
  counts. The workload of 4.2 rests on three assumed parameters; no production figure was seen. Of
  `scripts/restart-acceptance.py` and `chronicle/scripts/upload-bounds.py` the constants were read, not what they
  drive; `chronicle/tests` only by its README. None of them ran on ClickHouse. The statement traces under
  `.local/storage-ports/evidence/` were not used.
- **Experiment 01's units are shapes**, not adapters: the rows read and written follow 2.2, the bodies are
  placeholders. The queue time of an upload's `open`, of a publication's start and switch, of a purge and of a
  rebuild over thousands of heads was not measured; nor any unit near the 60 s or the block's bound (C6, C7).
- **Group commit**: one Python thread as the committer, on one host, 6 s a cell. Not built or measured: the rule for
  a refusal by `lease` without running work again; the margin for a lease; the time bound of a group; a used-up
  token and a void header under a group (the kills did not reach them); two processes with groups over time; the
  saturation rate of Chronicle's own mix; the engine's Scala implementation.
- **Collection**: the pass was run by hand-written statements on a log of a million versions. Not tried: the floor
  row and a writer that idled past the horizon; stage ids with the clock and the refusal of an old stage; a staged
  table of tens of GiB; the vectors' table; a pass beside merges over hours; whether the server's removal of a part
  left empty frees its tokens; a mutation's rewrite of a large part beside the fsynced inserts of commits; disk
  space during a rewrite. That a running statement sees each part before or after its rewrite is observed over 789
  reads, not proved.
- **Sizes**: one part a table, from the page cache, one query at a time; generated text of eleven characters and
  random vectors. Not measured: real text and real embeddings; the hybrid query; cold reads; several searches at
  once; a table of many parts; the fragments' table itself (the messages' folds stood in for it); tags, facets,
  hints, browse and Activity; a raw file above 64 MiB; the trigram index on real text.
- **The lexical rule** was not compared with what PostgreSQL finds; under Q254 it need not agree, and the relevance
  evaluations of `AGENTS.md` would have to say whether it is good enough.
- **The lineage on rows** (2.4, point 5) was designed from `GenerationRows`' comment and the census; `PassageStorage`
  was not read by the author.
- **Power loss**, a replicated cluster and a managed service, as in the engine's design.

## 10. Amendments proposed to other documents

Not made: this task changes only its own files.

- *The engine's design, 5.8.* Replace "by lightweight `DELETE` … or by `ALTER … DELETE` in bulk" by the pass of 3.3:
  the floor is recorded by a unit before headers go; superseded versions first and tombstones that are alone
  afterwards (3.2, with the reason); `ALTER DELETE` with the rule as a subquery; staged tables by declared names
  and stage ids that carry the clock.
- *The engine's design, 5.2.* I1 and I6 as 4.5 words them, when X3 is built.
- *The engine's design, 5.9 and 9.* The figures of 4.3 for Chronicle's units; Q11 (renewals) answered by 4.6.
- *The engine's design, 6.* P15 and P21 are C1 and C2 here; C3 to C8 are new rows for Chronicle.
- *The engine's design, 10.* "That one server runs on a data directory at a time (not examined)": the server refuses
  to start on a locked directory `[O 03 E]`. Add: a slot's token after merges, deletes and mutations `[O 03 C]`.
- *The engine's README, "What is not built".* X1 to X4 with their numbers.
- *The inventory, 7.1, 7.3, 7.4.* The sentences of C1 and C2.
- *The plan.* The slices of section 7; "Before production use of ClickHouse": collection is designed here, and
  group commit joins the list for Chronicle.

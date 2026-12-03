# Chronicle on the ClickHouse engine: design, measurements and a slice plan

Task S2-CD of `docs/drafts/20261130-1135-storage-ports-plan.md` (step 2 for Chronicle), prepared 2026-12-01 on branch
`agent/chronicle-clickhouse-design` from `2f088dcb`. A design and a record of experiments: no product or test code is
changed. The experiments are in `docs/drafts/20261201-1717-chronicle-clickhouse-design/` (scripts `0n_*.py`, raw
output under `results/`). "The engine's design" is `docs/drafts/20261130-1730-clickhouse-storage-design.md`, "the
engine" is `shared/clickhouse-runtime`, "the inventory" is `docs/drafts/20261130-1200-chronicle-storage-inventory.md`.

## 0. Summary

**Verdict.** Chronicle fits the engine's model: every port sentence of step 1 can be kept by one-block units, staged
rows and snapshot reads, but for five that need another wording (2.6: C1 to C4 and C9) and four that are kept at a cost
to state (C5 to C8). It does **not** fit the engine as built, in three respects:

1. **Nothing is collected.** Chronicle rewrites a job row at every renewal, progress report and checkpoint, purges
   sources and retires generations. Without collection its log, the claim's statement and every read of a kind grow with
   everything ever written: the claim's candidates statement cost 111 to 124 ms over a queue index of 50 000 keys of
   which 2 000 were live, and 18 to 21 ms after collection `[O 04]`. Section 3 designs collection; it needs two
   privileges more for the service's user: `ALTER DELETE` on its own database, and `SELECT ON system.mutations` to end a
   delete of its own that failed `[O 03 F]`, `[O 03d]`.
2. **One unit at a time is too slow at the account plane's default size.** Chronicle's fenced units read six rows
   before they write. As the engine runs them today one queue carries 6 to 12 of them a second (a renewal 83 ms, an
   accepted annotation 122 ms, a claim 161 ms, an upload's commit 127 ms; a collector's report 48 ms) `[O 01]`. The
   steady load is dominated by the collectors' progress reports, four each 30 s for every collector whatever it
   does: by the formula of 4.2 a deployment of 3 users uses 9 % of the queue, one of 30 users 76 %, one of 100 users
   (`accounts.signup.maxUsers`) 180 to 260 %.
3. **Reads cost a statement each.** A read of `control` costs 6 to 10 ms whatever it returns; the engine offers one
   key or one prefix a statement.

**What must be added to the engine** (section 7): a scope inside a unit whose writes can be dropped
(`OwnerMutations.attempt`, and a member of a group whose work fails); several reads in one statement (4.4);
collection (3); several queued units in one block (4.5: group commit). Not needed: renewals outside the log, and
validation instead of refusal while one process writes (4.6).

**Group commit, measured with real blocks** `[O 02]`: 64 submitters of a renewal's unit got 30 units a second from
the engine's protocol as it is and 577 with groups whose reads are declared and read by one statement (94 with a
statement for each member); a report's unit, which reads nothing new, 30 to 35 against 1 183. A renewal beside 16
busy submitters waited 646 ms at the median as things are and 84 to 133 ms in a group. One header and one version
of a key in a slot, serial semantics inside a block, a second writer, an ended lease, members whose work throws,
and nine kills of the server were each forced and audited (4.5).

**Sizes** `[O 04]`, `[O 05]` (one part per table, warm, 4 threads a statement, no statement repeated): a page of
100 messages 7 to 15 ms and its charge 5 ms whatever the archive holds; a window of 4 MiB of a raw line of 128 MiB
62 ms; the lexical search of 800 000 pieces 12 ms under any scope with the text index; the semantic search an exact
scan, 40 ms for one owner's 2 000 vectors of 1 024 dimensions, 184 ms for ten owners' and 712 ms for all 200 000
(781 MiB), so the vectors are ordered by owner. Reading a search's scope from `control` adds 9 ms for 500 published
sources and 86 to 105 ms for 50 000. **The literal search is the costly one**: a scan of the folded text in scope
takes 0.5 to 1 s a GiB on four threads and 2 s a GiB where one thread reads the scope; a trigram index answers a
needle of 13 characters in 16 to 48 ms and gains nothing for needles of 3 to 8 characters of the generated text
(5.3, Q-C8).

**Findings that changed the design, two of them the review's.** Collection must delete superseded versions first and
tombstones only when they are alone: the one-statement rule gave readers a deleted row back while it ran `[O 03c]`
(3.2). A slot's token stays used through every operation of a collector that was tried `[O 03 C]`. The first version
measured the literal search through the server's query condition cache and called it a scan, more than ten times too
cheap (section 1). And its group commit answered a member whose work threw before the block was resolved, on the
strength of puts that might never commit (4.5).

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

**The server's query condition cache.** In this version `use_query_condition_cache` is on by default (tier Production):
for a part and a condition the server remembers the granules that hold no matching row and skips them in later
statements with that condition (`system.settings` of the owned server). The engine does not send the setting.
Experiments 01 to 03 send the engine's statements, whose keys and heads change from unit to unit, and ran with the cache
as the engine would; experiment 01 run twice more, back to back, with the cache as the server has it and with it off,
gave the same statements' costs (at the median: a point read 8.2 and 8.5 ms, a range read 9.3 and 9.1 ms, a unit's reads
in one scan 16.6 and 16.6 ms, the opening read 6.2 and 6.2 ms; `results/01_pair_condition_cache_on.txt`, `…_off.txt`):
the cache is not in the figures of 4.3. **The first version of experiment 04 was wrong here**: it sent one statement
five or seven times and kept the median, so from the second run on the cache skipped every granule without a match, and
what it reported as scans of the folds, "about 40 ms for each GiB", were not scans. The review found it in the raw
output (a session of 10 000 messages "scanned" in 3 ms). Experiments 04 and 05 now send `use_query_condition_cache = 0`
with every statement, send no search predicate twice (five needles, word pairs or query vectors of their own for each
figure) and print every run beside the median.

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
  applying. Measured: 2 500 keys under five owner prefixes 29 ms, the same answer from 50 000 keys by id 97 to
  111 ms `[O 04]`.

- **M9. A search's scope is one kind, read in the search's own statement.** Staged pieces and vectors are visible only
  through the stages a published generation holds (I5), so every search first needs the stages of the published
  generations of the sources its reader may read. They are kept as one small row for each published source, keyed by
  owner (`ch.pub`), written by the switch and deleted by a purge and a retirement, and the search's statement restricts
  the staged table to them. Measured `[O 04]`: 9 ms for one owner's 500 sources, 86 to 105 ms for 50 000 sources
  under one prefix, and 46 to 50 ms for ten owners' 5 000, because each declared table costs about 5 ms whatever it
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
| `ch.srcby` | `<owner>/<source id>` | the head's description for the archive index: folded sort keys, filter values, tags; the stage of the fragments of its metadata values | `s1`, `s2`, `a1` | `ch_revision_info` of the head; the head's rows of `ch_archive_fragments` |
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
| `ch.sgen` | `<job>/<run>` | generation, parent, horizon; for each phase the step it resumes at and, for each kind of row, the last ordinal a recorded part added | | `ch_staged_generations` |
| `ch.batch` | `<generation>/<phase>/<n>` | a recorded part: its stage, its last step and, for each kind of row, the range of ordinals it adds (2.4) | `s1` stage; `n1`, `n2` the pieces it adds | the committed batches of `PassageStorage` |
| `ch.gen` | `<source>/<generation>` | revision, profile, format, lineage, version, counts, cut, published, retired | `s1` state | `ch_generations`, `ch_generation_lineage` |
| `ch.lseg` | `<lineage>/<kind>/<origin>/<lo>` | the range of an origin's rows | `n1` since, `n2` until | `ch_lineage_segments` |
| `ch.pub` | `<owner>/<source id>` | the published generation of the source: the stages, with their ranges of ordinals, that hold its pieces and vectors | `a1` stages | what `GenerationRows.piece` joins for a search (M9) |
| `ch.ltag`, `ch.gtag`, `ch.gcount` | `<lineage>/<tag>`; `<generation>/<tag>`; `<generation>/<tag>` | a lineage's count of pieces with the tag; a generation's tags; a staged generation's change of its lineage's counts | `n1` | `ch_lineage_tags`, `ch_generation_tags`, `ch_lineage_tag_deltas` |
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
| `ch_raw` | number of the segment | `file`, `byte_offset`, `content`: whole lines, 1 MiB at the most "unless one line is longer" (`EpochWriter.scala:30-31`) | the same | the same |
| `ch_records` | number of the record | the digests of its keys | the same | the same (the parents of an upload's messages) |
| `ch_fragments` | number of the fragment | `value`: `ArchiveProjection.fragments` of the fold, 4096 bytes with 512 code points of overlap (`ArchiveProjection.scala:16-17`) | the same, with the segment; the head switch, for the revision's metadata values, under a stage of their own | a `ch.seg` row of a head in scope; the metadata stage that the head's `ch.srcby` row names |
| `ch_passages`, `ch_spans`, `ch_context` | the row's ordinal in its origin | the rows of `ProblemRows.Passages` | a publication part | a `ch.batch` row of an origin that an `ch.lseg` valid at the generation's version holds |
| `ch_pieces` | the piece's ordinal | `value` (the chunk), `words` (its folded words, text index), `cost` | a publication part | the same |
| `ch_vectors_<d>` | the piece's ordinal | `embedding`, no vector index | the same part, same stage | the same |
| `ch_values` | part | accepted checkpoint values and kept partial answers, as text | `checkpoint`, `acceptAnnotation`, `continueAnnotation` | a `ch.ckpt` or `ch.partial` row |

The engine's staged tables have text columns, text columns with the text index and one vector column, and their
order is fixed as above (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:38-75`). `cost`,
`file` and `byte_offset` are numbers: they travel as digits and are read through `toUInt64` in the adapter's
statements, or the engine gets a numeric column (a small part of X2, section 7). The experiments' tables are these
with the owner as `namespace`.

**How large a staged row can be.** A raw segment is a whole line when the line is longer than 1 MiB, and a line is a
record: up to `maxRecordBytes`, 32 MiB by default and 128 MiB at the most (`Core.scala:159-163`). A message's text
derives from its record, and the part that carries one such record may be `4·maxRecordBytes + 1 MiB`
(`Uploads.scala:27`). So one row of `ch_raw`, and one of `ch_messages`, can be that large;
`chronicle/scripts/upload-bounds.py:61` uploads records of 32 MiB. Measured `[O 05 A]`: the staged `INSERT` of one raw
row of 1 MiB took 27 ms, of 32 MiB 0.52 s, of 128 MiB 2.0 s, the request's body 1.34 times the content (a JSON line's
quotes are escaped). A staged `INSERT` takes its rows in memory (`Stage.insert`), as a unit's block is built in memory
`[R shared/clickhouse-runtime/README.md:434]`, so a part near the bound needs several times its size, one at a time, as
`SnapshotAdmission` admits large bodies today. Reads of such rows are cut in the statement (2.4, Raw stream).

A staged row never changes, **and an ordinal can be staged more than once**: by a repeat of a publication's step
(2.4, Publication, point 3) and by an ingest that staged for a head that moved. Which staged row counts is never
decided by comparing rows: it is recorded in `control`, as the stages and the ranges of ordinals that a revision or a
generation holds. An epoch is a list of recorded stages, and a revision holds the first `k` of them: "a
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

**Uploads (2.2).** `open`: one unit reads the intent, the source, the source's live attempt, the owner's live attempts
(at most 8, `Uploads.scala:15`) and writes `ch.upload` with its three index rows; the lease is `stamp + ttl`. `part`:
the part's rows are staged under a stage of its own; one unit reads the attempt and the part's ordinal, compares digest
state and counts, checks the part's ids (below), and writes `ch.part` and `ch.upload` (counters, digest state, lease
renewed), with the old lease as `valid_until`. A part "renews the lease or is refused whole": the server refuses the
block once the lease has ended. `commit`: the head switch of `ingest`, with the parts' stages as the new segments, in
O(metadata) as today. A refusal that must persist (`Uploads.scala:105-106`) is a unit that commits the attempt's
terminal phase and then fails its caller. `abort`, `status` (which writes when it finds the lease ended) and the sweep
are units. One live attempt per source and per intent are M5. Serialised with `ingest` and purge of the same source:
every two units are ordered (C5).

*Message ids and parents.* A message id is unique in its epoch: a part that brings an id an earlier part or the base
holds is refused `invalid` today by a unique key (`Uploads.scala:192, 205`), and each parent id of the part's messages
is looked for among the epoch's message ids and record keys; one that is not there waits for a later part, and a commit
with a parent still waiting is refused (`Uploads.scala:208-216, 239`). M5's "a row keyed by the unique value" is not
meant here: a session may hold two million ids (`chronicle/scripts/upload-bounds.py:60`). The part's unit asks instead,
at its head, one statement over the `message_id` column of `ch_messages` and one over `ch_records`, restricted to the
stages the attempt holds (the base's segments and its recorded parts), with the part's ids as external data; the parents
still waiting are kept in the `ch.part` rows. I6 makes the check and the part's record one step. Measured `[O 05 E]`:
whether any of a part's 5 000 ids is among 2 000 000 took 35 ms; where a message stands by its id in that session, which
is `locateMessage`, 21 ms (3 ms in a session of 200 or of 10 000 messages `[O 04]`).

**Raw stream (2.3).** A raw file's bytes are the `content` of its segments in `ch_raw`, as many as the revision's
segments hold; its size is the sum of the byte ranges in `ch.seg`. A window `[from, until)` is one read: the browser
session and its owner (`ch.session`, `ch.user`), the visibility (the owner's user row, `ch.memberof` of both, the
tombstone of `ch.src`), the pinned revision (`ch.rev`) and its segments (`ch.seg`) at one head, then one statement
over `ch_raw` that **cuts in the statement**, as PostgreSQL's does "so that no segment is fetched whole"
(`RawStream.scala:143-151`): of each segment that overlaps the window, `substring` over its bytes, sent as base64.
That is "its checks in one state" by M2: the staged rows are immutable and are there as long as a version within
the collection's horizon names them (3.2).

- *Why in the statement.* A segment can be one line of 32 or 128 MiB (2.3). Fetched whole, every window of 4 MiB
  inside it would fetch the line again, and the row of 128 MiB is an answer of 171 MiB, above the engine's bound
  of 64 MiB (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37`): the
  first version of this section, which cut "in the JVM", could not have delivered that file.
- *Why base64.* The content is text (the PostgreSQL column is `text`), but a window's ends fall inside characters:
  64 bytes from the middle of a two-byte character, sent as a JSON string, came back as a body that is not UTF-8
  `[O 05 C]`.
- *Measured* `[O 05 B]`: a window of 4 MiB of a row of 32 MiB took 45 ms and of a row of 128 MiB 62 ms, at five
  offsets each, ends inside characters among them, each equal to the content's bytes; the answer is 5.3 MiB. Over
  segments of 1 MiB `[O 04]`: a window of 4 MiB (five segments touched) 19 ms, of 1 MiB 14 to 17 ms, the file's
  size from 64 segments 4 ms.
- *The engine's bound for an answer* can stay at 64 MiB. A raw window needs four thirds of `RawStream`'s 4 MiB
  (`RawStream.scala:87`) and its framing. A message page is bounded by the port at 64 MiB of cost, and a message above
  that is a page of its own, as large as its record allows (`SessionReads.scala:54-61`). As JSON strings 84.9 MiB of
  stored values (100 messages of 870 KiB, each a JSON text) were an answer of 129.8 MiB, as base64 of 113.2 MiB `[O 05
  D]`: a page at the port's bound is above the engine's either way. The adapter knows each row's cost from the page's
  first statement (2.4, Search and reads), so it fetches a page in statements of at most 32 MiB of cost, the values as
  base64 (four thirds of it in the answer: 43 MiB; measured, 56.6 MiB for 42.5 MiB of stored values), and a single value
  above that in windows, as a raw file.

**Jobs, claims, leases, checkpoints (2.4).**

| Operation | On the engine | How its guarantees hold |
|---|---|---|
| `claim`, `claimInLane` | A read first: the candidates statement over `ch.jobq`, the users, targets and preferences (one statement; 18 to 21 ms over 2 000 live keys `[O 04]`). No candidate and nothing to end: `Idle`, without a unit. Else one unit ends the older-revision Running jobs with ended leases (`ClaimRule.endedOlder`), and a second one reads the candidates again at its head, takes the first by `ClaimRule`'s plan, reads its revision's envelope and writes `ch.job` and `ch.jobq` (fence + 1, attempt charged, lease `stamp + leaseSeconds`) and the `lease-exhausted` jobs of the owners it asked | "At most one takes it": I6. "The job is, at the take, the job of its head": the source is read at `H`. "Never waits for a claim": in a process a claim waits for the unit or the block in front of it (C1). Nothing is ever held, so nothing is passed and no claim ends `Contended`, which the port already says of an archive whose claims run one at a time (`JobClaims.scala:52-54`). Both orders are `ClaimRule`'s plan over the same rows; the owners' and sources' orders are orders of text by bytes |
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
   staged under a stage of that part; one unit reads the authority and `ch.sgen`, and writes `ch.batch` (the stage,
   the part's last step, the ranges it adds: point 3), the resume step and the tag counts (point 4), with the lease
   as `valid_until`. A piece and its vector are two staged rows of one stage and one ordinal.
3. *A repeat writes rows again, and the first written count.* The shared rule cuts a part at 500 rows or 8 MiB
   wherever that falls and records "the step of its last row: the step a resumed publication starts at, whose rows
   are written again" (`PublicationRules.scala:20-29`); the port says a repeat "writes from there, that step's rows
   again (so a step's rows must be the same each time; a store keeps a row as first written, and a passage's final
   values when it closes)" (`Core.scala:421-422`). So when a recorded part ended inside a step, the repeat's first
   part stages, under its own stage, rows whose ordinals an earlier recorded part holds. They are immutable rows
   and stay where they are; they are not *added*. A part's record carries, for each kind of row, **the range of
   ordinals the part adds: those above the last ordinal that a recorded part of the run added** (kept in `ch.sgen`,
   read at `H`, compared and advanced in the same block). Rows of the part's stage below that range are the
   repeat's copies and belong to nothing.

   | Kind of row | Produced in the order of | Ordinal of the staged row | Which staged row the generation holds |
   |---|---|---|---|
   | pieces, and their vectors | piece ordinals, window by window; an incremental version first its parent's rewritten windows, each at its step (`ProblemsPublication.scala:21-24`) | the piece's ordinal | of the part that added the ordinal: the first recorded |
   | passages | closed passages, in the order of their ordinals | the passage's ordinal | the closed row first recorded. A passage's row while it is open (`ProblemRows.Passages.opened`) is **not staged**: PostgreSQL stores it "as their spans refer to them" (`ProblemsPublication.scala:36-39`), for a foreign key; no reader reads a staged generation, phase P2 reads final passages only (`Stored.passage`, `Database.scala:786-789`), and the finishing step closes the last one |
   | source spans | final spans, in the order of (passage ordinal, span ordinal) | a running number in its stage; the two ordinals are columns | of the part that added the point (`PublicationRules.Point`): the first recorded |
   | Context spans | their ordinals | the ordinal | the first recorded |

   The ranges of the parts of one phase are disjoint and rise, so a page of ordinals is one range read of `ch.batch`
   and, for each part it meets, one read of the staged table by stage and ordinals: no row is compared with
   another. A lineage's segments (`ch.lseg`) are ranges of an origin's ordinals as today (`GenerationRows.scala:
   7-12`); what a version holds of an origin is its segment cut with the origin's parts' ranges. `ch.pub`, which the
   switch writes for a search's scope (M9), lists the stage and the range of every run of pieces the published
   generation holds, its own and its lineage's. Measured: a search that joins on the stage and compares the ordinal
   with the range costs what a search by membership of the stage costs `[O 04, part 7]`.
4. *Tags are counted once.* The record unit has the part's pieces in hand. It counts the tags of the pieces the
   part adds, not of the copies, as `PassageStorage.writePieces` counts those it inserted
   (`PassageStorage.scala:248-266`), and puts them as the staged generation's change of its lineage's counts
   (`ch.gcount`; for an incremental version less the tags of the parent's pieces that the added ones replace, read
   at `H`), in the block of the `ch.batch` row; a generation's tags (`ch.gtag`) are put if absent, which a
   repeat cannot double. The switch folds `ch.gcount` into `ch.ltag`.
5. *Discarded embedding parts* (`rewritePieces`, `Database.scala:773-781`): one unit deletes the `ch.batch` rows of
   the pieces' phase and the generation's `ch.gcount` rows and sets the phase's step and last ordinal back; the
   stages lose their names.
6. *The last phase* of the PostgreSQL adapter (search rows, `Database.scala:812-842`) has nothing to write: a piece
   is searchable through the text index of `ch_pieces` and its vector as soon as a published generation holds its
   range, and not before (C9).
7. *The switch* (`Database.scala:847`): one unit reads the authority, `ch.sgen`, the generation's `ch.batch` rows, the
   source and its published generation, the parent, the rebuild cohort; applies `PublicationRules.switch`; and writes
   `ch.gen`, the lineage's segments (`since`, `until`), the tag counts, `ch.retire`, `ch.src.published`, `ch.srcby`,
   `ch.pub`, the cohort and the job, Complete. `valid_until` is the lease: a lease that ends inside the unit leaves
   nothing of it, which is the sentence of `Core.scala:409-410`.
8. *Retirement* (`retire`, and the maintenance step): bounded units that delete `ch.batch`, `ch.lseg`, `ch.gtag` and
   `ch.ltag` rows of what a switch left without a reader. The staged rows lose their names and are collected (3).

The contract cases that hold points 3 to 5, on every store (`chronicle/server/src/test/scala/chronicle/
PublicationTest.scala`): `:200`, "a repeat continues and publishes once", for a failed part of each phase, which
asserts the step the repeat asks for and compares every page of the repeated publication with an uninterrupted
one's; `:260`, "discarded embedding parts make a stopped publication write its staged pieces again"; `:279`, "an
incremental generation reads as a full one", through every page of passages, spans and chunks; `:161`, "nothing of
a generation is read before its switch". A double count of tags shows in the tag search and facets of F8's
contracts. That the opened rows can be left out is this design's reading of `PassageStorage` and of the port, to be
confirmed against those cases in A3.

**Search and reads (2.6).** Every read is M2. The read budget: a selected row's cost is stored beside it when it is
staged (`cost`: `ReadBudget.bytes` of the JSON object the port names for the row, computed by the port's own
function), so the charge is `sum(cost)` in one statement before the rows are fetched by a second, both of the same
snapshot; a message page is cut by the same numbers (`SessionReads.scala:54-61`). Derived values are measured in
the JVM as today. The check of the indexing epoch as a read's last step is one more read of `ch.epoch`. Lexical,
literal and semantic search are 5.3.

*The archive index* (`ArchiveIndex.browse`, `sourceSearch`; inventory 2.6) is mapped only this far:

- `browse` is one statement over `ch.srcby` under the prefixes of the owners the reader may read. A field operand
  compares stored folds (`TextFold`); a sort key is a stored fold or number, nulls last, ties by id; the cursor
  carries the key; count and page are of the one statement. The cursor formats and orders are what F8's contract
  fixes (inventory 4.12), and A4b builds to that contract.
- A text operand of `sourceSearch` is the literal search of 5.3 over the fragments of the heads in scope. Those are
  the message fragments of the segments each head holds, and the fragments of the head's metadata values. The second
  are staged under a stage of their own at each head switch and named by the head's `ch.srcby` row alone: a head
  never reads the metadata of an earlier revision (which it would if they were staged with a segment), and an earlier
  revision's metadata fragments lose their name with the switch (PostgreSQL keeps them for each revision in
  `ch_archive_fragments` and masks them by the candidate flag).
- "Witnesses and the count come from the same ANN execution" (`ArchiveIndex.scala:319`), for which PostgreSQL keeps
  the page in a temporary table, needs none here: the read is one snapshot and the semantic leg is exact, so the
  page's statement and the statement of its literal evidence (which messages and which spans, by
  `TextFold.position` over the folds of the page's sessions) answer of the same set.
- Not designed: the statement of an expression with several operands, the span rule's bytes, the bounds of
  `ArchiveSearchPolicy`.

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
| the same (`:421-422`) | A repeat "writes from there, that step's rows again (so a step's rows must be the same each time; a store keeps a row as first written, and a passage's final values when it closes)" | The ranges a part adds (2.4, Publication, point 3); an open passage's row is not stored |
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
| C1 (P15) | `JobClaims.scala:47-52`: "To select and to take, a claim waits for no unit of work that holds a source or a job … A claim never waits for another claim". Inventory 7.3: a renewal's latency "bounded independently of every other load on the store" | In a process every unit that writes waits for the unit in front of it, a claim and a renewal too. With one unit a block that was 646 ms at the median behind 16 busy submitters; with groups 84 to 133 ms `[O 02 D]`. Nothing is reserved for renewals: a server that stalls delays them with everything else, as a PostgreSQL that stalls delays its reserved connection | "A claim waits for no unit that holds a source or a job: on a store that orders its units it waits for the units in front of it, each short. Between processes it never waits and may be refused." For renewals: "a renewal waits for at most the block in front of it". The worker's margin is 270 s (lease 300 s, renewal each 30 s, `Models.scala:863`) |
| C2 (P21) | `Core.scala:428-430`: "Two attempts of one job never write staged parts at once: a publication that finds an earlier attempt of its job still writing fails with a `StorageFailure` of class LeftoverStaging and has written nothing". Inventory 7.4: "work of a superseded attempt cannot land after its successor started" | A staged `INSERT` the client gave up is finished by the server `[D 2.8]`, and nothing can wait for it. Its rows are under a stage that no unit can record any more: the record needs the claim, which is gone | "… never *record* staged parts at once. What an attempt that lost its job still writes is never part of a generation: it cannot become visible, and the store removes it." `LeftoverStaging` stays in the vocabulary for PostgreSQL and is never raised here |
| C3 | Every write operation of `SessionArchive`, `IndexCheckpoints`, `StorageMaintenance` (`:45-46`: a step "by itself makes no writer fail"), `ArchiveLifecycle` | A unit fails `conflict-with-writer` when another process committed between its read and its commit, whatever either touched. Chronicle's `StorageFailureClass` has no such class; taken for `Unavailable` it would hold a job with back-off for a refusal that asks only to be made again | Add the class (`ConflictWithWriter`: nothing took effect; make the unit again at once, a bounded number of times, the attempt not charged), by unifying `chronicle.StorageFailure` with `ponygirls.storage.StorageFailure` as the engine's design left open (its 6.2). For maintenance: "… makes no writer of its own process fail" |
| C4 | `Core.scala:433-435`: "Nothing fences the part's own write: a part in flight when the lease ends or the job is claimed again may still complete. It writes rows of its run, which a later claim of that run would write alike" | Here the part's record is fenced: a part in flight when the lease ends is not recorded, and the later claim stages it again | "A store may fence a part's write; a part that was not written is written by the next attempt." Stronger than today, and the sentence as it stands describes PostgreSQL |
| C5 | Inventory 7.1, 7.6, 7.7: exclusion per source, per owner, per job | Kept, and coarser: every two units that write are ordered, whatever they name `[D 6.3, P2]`. A long unit holds every writer | State each as its effect (as S2-P did for `lockOwners`). Keep units short: C6 |
| C6 (P19) | No port of Chronicle bounds a unit's duration | A unit must commit within 60 s of its opening read `[D 5.2]`. The longest candidates: an owner rebuild or a bulk retry over all of an owner's sources and jobs; the start's first phase; a purge | State the bound and the code in each port. A rebuild over 50 000 heads is 50 000 to 150 000 row versions and was not measured (9) |
| C7 (P20) | `Auth.scala:434-440`: a purge deletes everything of a source in one transaction; a rebuild upserts a job for every head | One block holds at most 1 048 449 row versions and 256 MiB. A source's logical rows are its revisions, segments, jobs, checkpoints (one for each window and part of each run), ledger rows, generations: tens of thousands for a session of a thousand windows indexed several times; more than a block only for a pathological source | "A purge makes the source unreadable and removes its revisions, generations and jobs at once; a store may remove what else it kept of them afterwards (`deletePurged`)": the tombstone and the rows readers select by in the unit, the rest in bounded units. `unit-too-large` gets a class with C3 |
| C8 | `StorageMaintenance.scala:42-44`: "Two calls of a step, in one process or in two, at once … leave what one leaves" | Kept for what they leave. Between two processes one call's unit can fail `conflict-with-writer` and its pass ends; the next pass does the rest, which the port allows ("the next pass runs every step again") | None needed beyond C3 |

| C9 | `Core.scala:422-424`: "A last phase, which keeps no steps, makes the staged pieces searchable (still invisible) and is written anew by every repeat, the part named by the attempt's resume hint first" | This store has no such phase: a staged piece is found by a search exactly when a published generation holds its range (2.4, Publication, point 6). The sentence holds emptily, and the contract case of the resume hint (`chronicle/server/src/test/scala/chronicle/PublicationTest.scala:225`) refuses a part of that phase, which its fixture cannot arrange here | "A store that makes pieces searchable as it stages them has no last phase, and its resume hint names nothing." The case is defined for the stores that have the phase (a property of the adapter object), not skipped on the others |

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
beside the collector met it: 1 wrong state of 482 (95 091 keys at head 32 where there were 94 921) `[O 03c one]`. With
the two deletes in order, the second sent only when the first has ended, 789 reads were all right, and 389 units
committed beside the pass `[O 03c two]`. The second delete protects itself: its condition is evaluated against what the
table holds then ("the only version at or below `F`"), so a tombstone whose older versions are still there, after a
crash of the first delete, stays for the next pass.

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
| `ALTER DELETE` of versions listed as tuples, 14 statements of 50 000 | 60 s, and 3 s to list them | the same |
| lightweight `DELETE` of listed tuples, mode `alter_update` | 77 s | rows masked: 22.7 MiB until the parts are rewritten; a point read 12.9 ms instead of 9.5 |
| lightweight `DELETE` of listed tuples, mode `lightweight_update` (patch parts) | 21 s | 28.8 MiB; a point read 15.5 ms instead of 10.6 until the patches are merged in |
| lightweight `DELETE`, mode `lightweight_update`, the rule as a subquery | 0.35 s | rows masked, as the row above |

A listed statement of
50 000 tuples is also longer than the server's `max_query_size` (262 144 bytes), which the statement has to raise. The
4.1 ms of `[D 2.4]` for a lightweight delete is for one row.

**A crash in the middle.** Nothing of a pass needs another statement of it to be correct: step 3 removes only what is
shadowed, step 4 checks its own condition, the headers are below a recorded floor. Killed at six random moments of step
3, the server started, every state from the floor on was what it had been, and the mutation went on by itself to its end
`[O 03b]`; killed between two statements of the listed form, the pass was run again and ended where an uninterrupted one
ends `[O 03 E]`. A start of the fixture's server failed once after a kill,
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

**Three edges** that the review of this document's first version named:

1. *A writer whose last known head is below a floor that was recorded after its last opening read* (it idled, in
   another process than the collector's, while headers below the new floor were deleted) finds no header after its
   last known one, or one that names another `prev`. Before it calls that a broken chain, which stops the service,
   it reads the floor row at the head it just read: a break at or below the recorded floor is the log's beginning
   moving, and it checks from the floor. Only a break above the recorded floor is a fault.
2. *A delete that the server cannot finish* (memory for the set, disk for the rewrite). A condition that throws
   stood for it `[O 03d]`. The pass's own statement, waited for, is told so (500, code 341, with the part and the
   reason); the delete stays queued, and **every later delete of the table fails with it** (a delete of another
   slot was answered the same error and deleted nothing). With `ALTER DELETE` alone the user can neither read
   `system.mutations` nor end the delete: `KILL MUTATION` is refused, "necessary to have the grant SELECT ON
   system.mutations". With that grant it read its own database's three unfinished deletes and none of another
   database's (which the administrator saw), its `KILL MUTATION` ended its own and left the other database's, and
   its next delete went through. So the pass waits for every delete, ends one that failed, reports it (the engine
   reports nothing anywhere today, `shared/clickhouse-runtime/README.md:407-409`: collection needs its first
   counter, "passes that ended without deleting"), and tries again at the next pass. Without the second grant a
   failed delete stops collection until an administrator ends it, and the pass says so each time it runs.
3. *Tokens of slots below the floor.* If the server's later removal of a part that a delete left empty frees
   tokens (not tried), an ordinary block for such a slot is still refused `not_stale`. The void header of a close
   carries a fresh stamp and would land there: it changes no row, the chain check ignores what is below the floor,
   and the next pass removes it. And a close that reads its slot after the pass removed the slot's header takes a
   unit that had committed for one that had not: nobody is told so, because the unit's caller was told
   `outcome-unknown` at its deadline, at most 60 s after the opening read, and the floor is at least the horizon
   behind; the writer then opens at the head and reads the state as it is.

### 3.4 Staged rows

*Which rows name stages* is today each adapter's own knowledge (the retrieval adapter keeps a stage in `s1`, in `a1` and
inside a body `[R shared/retrieval-clickhouse/README.md:56-59]`). The collector has to be told: each staged table is
declared with the kinds that name its stages and an expression over a row's columns that yields them (for Chronicle:
`s1` of `ch.seg` and `ch.part` for `ch_messages`, `ch_raw`, `ch_records` and `ch_fragments`, and for `ch_fragments` also
the metadata stage that a head's `ch.srcby` row names; `s1` of `ch.batch` for the publication's tables, less the batches
whose vectors a switch retired for `ch_vectors_<d>`; `ch.ckpt` and `ch.partial` for `ch_values`). The *named set* of a
table is that expression over every version left in `control` after steps 3 and 4: the newest at or below `F` and
everything above, which is every version a snapshot in use can read (I5: "a staged row is deleted only after no version
within the retention horizon names its stage").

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
`[O 03 F]`, `[O 03d]`:

| Statement | The five of `nix/clickhouse/README.md:146-152` | With `ALTER DELETE ON <database>.*` | And `SELECT ON system.mutations` |
|---|---|---|---|
| `ALTER TABLE … DELETE`, lightweight `DELETE` in both modes, `ALTER TABLE … APPLY DELETED MASK` | refused (403, code 497) | pass | pass |
| `ALTER TABLE … APPLY PATCHES` | refused | refused; needs `ALTER UPDATE` | |
| `OPTIMIZE TABLE … FINAL` | refused | refused; needs `OPTIMIZE` | |
| a read of masked rows (`apply_deleted_mask = 0`, `_row_exists`) | passes | passes | |
| `system.parts` | refused | refused | not tried |
| `system.mutations`, `KILL MUTATION` | refused | refused | pass, for the user's own database only (edge 2 of 3.3) |
| `TRUNCATE` | refused | refused | |
| `ALTER TABLE … DROP PARTITION` | refused | **passes** | |

**Two privileges more: `ALTER DELETE` on the service's own database, and `SELECT ON system.mutations`.** The first
is what the pass deletes by; the second is what lets it end a delete of its own that failed, and it showed the
user nothing of another database. The pass does not read `system.parts` (it waits for its deletes by
`mutations_sync` and counts rows by reading). What `ALTER DELETE` also allows is to delete any row of the service's
own tables and to drop a partition of them, in its own database only. Today's "the engine removes and changes
nothing in place" (`nix/clickhouse/README.md:157`) is then true of units of work and no longer of the user. Two
ways (question Q-C3): grant them to the service's user; or a second user for each key that holds `SELECT`, `INSERT`
(for the floor's unit) and these two, used by the collection pass alone. `apply_deleted_mask` joins the settings the
engine sends with every statement, as its README foresees (`shared/clickhouse-runtime/README.md:261`), if
lightweight deletes are used at all; with `ALTER DELETE` alone no row is ever masked.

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

Production figures were not available. The parameters and their defaults are the repository's; those that are not
in it are marked *assumed*.

| Parameter | Value | From |
|---|---|---|
| Collectors `C` | one to two for each user | *assumed*; at most 100 an owner (`CollectorProgress.scala:38`) |
| Reports of a collector | 4 a cycle of 30 s, and 2 around each upload | 4.1 |
| Uploads of a collector `u` | 20 an hour: one session that pauses for a minute every three | *assumed* |
| Units of an upload | 3 (one part) | 4.1 |
| Jobs | one for each upload: its commit queues the job of the new head | `Uploads.scala:237-288` |
| Windows of a job `w` | 2: an append's publication re-does the windows from its parent's cut on | *assumed* |
| Units of a window | 4: `reserveAnnotation`, the decision's checkpoint, one embedding part's checkpoint (E = 1: a window's pieces fit one part of 16), `progress` | 4.1; E = 1 is *assumed* |
| Units of a job beside its windows `k` | 9: the claim 1, `progress` at its start 1, the publication 5 (start, two parts of passages and pieces, switch, and one more part), retirement 2 | 4.1; the publication's and the retirement's units were not measured (9) |
| Lanes `L` | `indexing.annotationSessions`: 4; at most 8 | `Core.scala:64, 85` |
| Time of a window `t_w` | 10 s, 5 s for a fast model | *assumed*; `annotation.timeoutSeconds` is 60 in `chronicle/config.example.json` |
| Users | at most 100 by default | `accounts.signup.maxUsers` (`Core.scala:41`) |

Jobs a second: `j = min(C·u/3600, L/(w·t_w))`, what arrives or what the lanes can do. Writing units a second:
`λ = C·(4/30 + 5u/3600) + j·(4w + k + w·t_w/30)`, the last term a renewal each 30 s of a job's work; plus what
people do by hand. The share of the queue's time that they use: `ρ = Σ λᵢ·tᵢ` with the queue time `tᵢ` of each kind
of unit from 4.3 (for a publication's units, which 4.3 does not measure, the upload's commit stands for its start
and switch and the accepted annotation for a part's record).

| Size | `C`, `L`, `t_w` | Jobs a second | Units a second | `ρ`, reads as the engine offers them | `ρ`, reads in one statement (4.4) |
|---|---|---|---|---|---|
| 3 users | 5, 4, 10 s | 0.03 | 1.3 | 0.09 | 0.06 |
| 30 users | 50, 4, 10 s | 0.2 (the lanes' limit; 0.28 arrive) | 11.6 | 0.76 | 0.54 |
| 100 users | 150, 8, 5 s | 0.8 (the lanes' limit; 0.83 arrive) | 38 | **2.6** | **1.8** |

The collectors' reports are the largest part at every size (0.03, 0.35 and 1.04 of the queue with the engine's
reads), and they do not depend on what the users do. The first version of this table left out the units of a job
beside its windows and the two reports around an upload, and gave 0.54 and 1.77 for the last two sizes.

The acceptance harnesses give sizes of single operations, not rates (their constants were read, not their bodies):
`chronicle/scripts/upload-bounds.py:58-68` uploads one file of a deployment whose limits are 8 GiB and 2 000 000
messages, in parts of 8 MiB with records up to 32 MiB, and judges pages of 100 messages below 64 MiB, a download
of at least 5 MB a second and names 1.0 s for an archive search of a rare literal (`:81-87`; how it judges was
not read); `scripts/restart-acceptance.py:60, 71-76` sends 1 000 requests to each service and restarts PostgreSQL
under a cohort of jobs that must complete within 20 minutes. On the engine such an upload is 1 026 units, one for
each part, over the minutes it takes, each after its part's staged rows: a share of 0.2 to 0.3 of the queue while
it runs, by 4.3's 55 ms and a part every 200 to 300 ms (*inferred*, not run); its revision holds 1 024 segments,
which a page finds by one range read of `ch.seg`. The harness's second for a literal search is what 5.3 turns on:
a scan of that file's fragments is seconds, not a second.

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

**The protocol.** A *group* is the unit of the engine's commit protocol `[D 5.2]`: its states, its steps 3 to 6, its
in-doubt handling and its tokens are a unit's, unchanged. What is new lies above the protocol: how the members'
works are composed, and what each member is told and when.

- *Forming.* The queue's consumer takes the units that wait when it is free, at most 64; it waits for none. With
  one unit waiting a group is that unit and the protocol is today's. A unit that may be large or long (a rebuild, a
  bulk retry, a purge, a start's first phase) is submitted *alone*: it is a group of its own and keeps a unit's
  bounds. A member of a group of several has bounds of its own, so small that 64 members fit one block whatever
  they do: 4 096 row versions, 2 MiB, and 2 s of work. A member that passes one of them leaves the group as a member
  whose work threw (below), with `unit-too-large` or `unit-too-long`; its adapter has to submit it alone.
- *Opening.* One opening read gives the group's head `H` and stamp. One statement reads what the members declared
  (M7, 4.4). A member whose work has not begun when the group is 250 ms old is left for the next group.
- *Work.* The members' `work` functions run one after another, in the order the units arrived, each once. A
  member's view answers from its own puts, then from the puts of the members before it that are still in the
  group, then from the state at `H`; a read beyond its declaration is a statement of its own. The engine notes
  which earlier members' puts each member *read*: a read of a key, of a prefix or of a declared table reads a
  member's put when that member put or deleted the key, or a key under the prefix.
- *A member whose work throws* leaves the group; its puts are dropped before the next work runs, so no member
  reads them. When it is answered depends on what it read:
  - It read no put of an earlier member: its failure is of the state at `H`, which is committed. It is answered at
    once, as a unit whose work throws is today.
  - It read a put of an earlier member: its failure is of a state that exists only if the block commits. Chronicle's
    ports refuse by throwing (`stale-claim` behind an owner's retry, `gone` behind a purge, `conflict` behind the same
    request id), and such a refusal, told before the block is resolved, would describe a state that may never
    exist. So it is answered **when the group is resolved**: its own failure if the block committed, and otherwise
    what the table below says; until then it is in doubt with the others and is told `outcome-unknown` at its
    deadline.
- *The block.* One header (slot `H + 1`, `prev = H`, one commit id, `issued_at` the group's stamp, `valid_until` the
  earliest lease that any member in it relied on, and in its body the number of members) and **one version for each
  key** that members put, the last of them. A member whose lease ends within a margin of the stamp is committed in
  a block of its own.
- *What each member is told.* "In the block": a member whose work returned. "Waiting": a member whose work threw
  after it read a put of an earlier member.

  | How the group ends | In the block | Waiting |
  |---|---|---|
  | The read-back, or the restart exit, finds the group's commit id | committed: its work's result | its own failure |
  | The read-back finds another commit id | `conflict-with-writer` | `conflict-with-writer` |
  | The only attempt is refused `registered`, or the restart exit finds the slot without the group's id | `store-unavailable` | `store-unavailable` |
  | The only attempt is refused `lease`: nothing of the block exists | a member whose lease has ended by the server's clock: `lease-ended`. A member that read a put of a member that so leaves, itself or through another: `conflict-with-writer`. The others are sent again under the same token as they are: no work runs again | `conflict-with-writer` if it read a put of a member that leaves; else it waits for the block that is sent again |
  | The group's age passes the unit's bound before its block is sent, or the only attempt is refused `not_stale` (a member's work hung, though a member is bounded to 2 s) | `unit-too-long`, all of them | `unit-too-long` |
  | An attempt in doubt, and the close finds the slot without the group's id (a repeat was refused `lease` or `not_stale`) | told `outcome-unknown` at its deadline if that passed. Else: `lease-ended` if its own lease has ended by the clock of the close; otherwise `store-unavailable` when the slot holds the void header or a used-up token, `conflict-with-writer` when it holds another writer's commit. No member is told `lease-ended` for another member's lease | as a member in the block without an ended lease |
  | An attempt in doubt, and the close finds the group's commit id | committed | its own failure |

  `conflict-with-writer` thereby also names a unit that lost its block to a unit of its own group (the lease's
  case). Its sentence in `ponygirls.storage.StorageFailure`, "another commit holds the slot", becomes "another
  commit took its slot, or a unit committed with it took its block: nothing of it exists, make it again"; the
  callers' reaction is the one they have.

**The invariants.** I1 reads: a block is one header and the row versions of one group, at most one for a key, all
with the header's `seq`. I2 to I5 and I7 stand as they are. I6 reads: a member that commits read the state at `H`
and puts of members before it that commit in the same block; a member that is told a failure of its own read the
state at `H` alone, or the state at `H` and puts that committed in slot `H + 1`; the group lands in slot `H + 1` or
nowhere. So the members that are answered other than with a failure of the store are serial steps in their order
of arrival between two heads, no snapshot lies between two of them, and nothing a member is told rests on a put
that did not commit. The engine's "a unit's own writes are visible to its later reads and to nobody else"
`[R shared/clickhouse-runtime/README.md:44]` becomes "… and to the later members of its group, none of which is
answered on the strength of them before the block is resolved".

**What a caller can tell.** Order, atomicity of a unit, durability at the call's return and read-your-writes are
as before. New, and to be carried into Chronicle's ports by S2-PC1:

- Units of a group commit or fail together, and a unit waits for the works of the members before it: 250 ms and
  one member's work, of 2 s at the most, before the block is sent.
- One block in doubt gives up to 64 callers `outcome-unknown`, where today the units behind a unit in doubt time out in
  admission as `Unavailable` and are not charged. Chronicle's `OutcomeUnknown` is handled as a fault everywhere but in a
  failure record (`StorageFailure.scala:34-37`): the attempt is charged and the request fails. The fenced operations of
  a claim are repeatable by their ports (a checkpoint is compared with what is stored, a ledger row "may be repeated
  with the same values" (inventory 4.3), a renewal and a progress report set what they set). S2-PC1 has to say so for
  each and let the worker make such a unit again after `outcome-unknown`: the repeat waits for the group in doubt and
  then finds its effect or writes it, and no attempt is charged for the store's doubt.
- A conflict with a second process fails every member. A member that staged rows must stage them again, because
  the engine spends a stage with its unit whatever becomes of the unit (`shared/clickhouse-runtime/src/main/scala/
  ponygirls/clickhouse/Staging.scala:21-22`). X3 relaxes that for units that ended with nothing existing
  (`conflict-with-writer`, `store-unavailable`, `unit-too-long`, `lease-ended`): their stages may be recorded by
  the unit made again, since I5 asks only that at most one *committed* unit records a stage. After
  `outcome-unknown` a stage stays spent.

**What it asks of an adapter.** Declared reads (M7). Staging before the unit, not inside it: a staged `INSERT`
inside one member's work (13 to 24 ms) holds every member. No derivation and no call to another system in a unit.
Units that may be large or long submitted alone.

**Measured** `[O 02]`, on a `control` of 307 000 rows, real blocks, one committer thread, a closed loop of
submitters, 6 s a cell, load 41 at its start:

| Unit | Reads | As the engine is: 4 / 16 / 64 submitters | Groups of at most 64: 4 / 16 / 64 submitters | Statements a unit at 64 | Latency at 64, p50 / p99 |
|---|---|---|---|---|---|
| Report, 1 row written | none beyond the view | 35 / 30 / 14 a second (the last cell stalled: 34 with one submitter) | 75 / 337 / **1 183** | 3.00 → 0.09 | 4 388 / 5 645 ms → 53 / 67 ms |
| Renewal, 6 rows read, 1 written | a statement for each member | 29 / 28 / 30 | 40 / 73 / 94 | 4.00 → 1.10 | 2 109 / 2 217 → 672 / 797 |
| Renewal | declared: one statement a group | | 52 / 174 / **577** | 0.12 | 109 / 143 |

A block held 2, 8 and 32 members on average. Taking the read-back of a block as the opening read of the next (one
statement instead of two) changed nothing beyond the noise (1 209, 108 and 602 a second at 64): not proposed. The
host is shared and its load moved during the run; the figures show the order of the gain, twenty times for a unit
with declared reads, and no more.

*A short unit beside a busy queue* `[O 02 D]`, 20 s a row: a renewal sent every 100 ms beside 16 submitters of
renewals waited 646 ms at the median as the engine is (28 renewals, the longest 1 134 ms); 133 ms in groups with a
statement for each member (82 renewals, the longest 606 ms); 84 ms with declared reads (107 renewals, the longest
182 ms).

*What a block holds and what its faults leave* `[O 02 B, C]`, each with an audit of the log afterwards (no slot with
two headers, none of more than one block by `_block_number`, no break of the chain, no key with two versions in a
slot, every group reported committed present with its count of members, none reported absent present):

- 500 increments of one counter submitted at once came back as 1 to 500, each once, in 8 blocks; the log holds 8
  versions of the counter.
- *A second writer took the slot* between a group's opening read and its block (C1): all 19 members in the block
  `conflict-with-writer`; and so the member whose work had thrown after reading the counter that ten members before
  it had put. Its work's words, "refused by its port at counter 510", were of a state that never existed, and were
  not told. The counter unchanged.
- *A lease ended* before the block was evaluated (C2): the server refused the block (code 469, `lease`). The
  member with the lease: `lease-ended`. The member after it, which had read its put: `conflict-with-writer`, and
  likewise a member whose work had thrown after reading the counter. The member before it and a member that had put
  a key of its own committed in the block that was sent again. A member that threw without reading another's put
  had been told its own failure at once. Each work ran once.
- *Members that throw in a block that commits* (C3): the one that had read nothing of the others was answered
  before the block was sent; the one that had read an earlier member's put was not, and after the read-back it was
  told its own failure, "refused by its port at counter 502", which the committed state bears out.
- *The server killed and started again before the block was sent* (C5): the block was refused `registered`, the
  slot read empty; the two members in the block and the member that had thrown after reading the first one's put
  were all told `store-unavailable`; the counter unchanged.
- Eight `SIGKILL`s of the server under 16 submitters (C4): 1 199 members answered committed and 49
  `store-unavailable`; the counter was exactly the sum of those answered committed. No slot was found used up and no
  void header was needed.

**What it gives Chronicle.** At 38 units a second (100 users) blocks hold one or two members and the queue's time
is that of some 20 to 30 blocks a second; the measured capacity with declared reads is 174 units a second with 16
waiting and 577 with 64. The rate at which the three sizes of 4.2 would saturate was not measured with Chronicle's
mix (9).

### 4.6 What else, and what not

| Lever | Verdict | Why |
|---|---|---|
| Collection (3) | **needed** | the claim's statement, `statuses` and Activity read every version of a kind |
| Reads in one statement (4.4) | **needed** | 4 statements a unit instead of 4 to 12; alone it leaves 100 users at ρ = 1.8 |
| Group commit (4.5) | **needed** from some tens of users on | 4.2 |
| An idle lane's poll as a read | adapter, no engine change | 2.4 |
| Coarser operations in the ports | not needed | the frequent operations are single rows already; a report is one row. Batching reports in the adapter, as Q271 does for Blabber's pulls, is what group commit does for every unit |
| Renewals outside the queue `[D 5.6]` | not needed | 84 to 133 ms behind a busy queue in a group, against a margin of 270 s; and a renewal in the log needs no second place where a lease is |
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
messages, 446 MiB of folded text), 200 000 pieces and as many vectors of 1 024 dimensions (793 MiB); at "scale 4"
four times that (1.6 million messages, 1.75 GiB of folded text; 800 000 vectors, 3.1 GiB). One part a table, read
from the page cache, one query at a time, `max_threads = 4` for each statement, load 22 to 40. The query condition
cache is off and no search predicate is sent twice (section 1); each figure is the median of five runs, all of
which are in the result files.

| Read | Scale 1 | Scale 4 | Grows with |
|---|---|---|---|
| The claim's candidates statement, queue index of 50 000 keys, 2 000 live | 111 ms | 124 ms | every key that was ever in the kind, until collected |
| The same after collection (2 000 keys) | 21 ms | 18 ms | the unfinished jobs |
| `statuses` for a reader of 5 owners, jobs keyed by id (50 000 keys read) | 97 ms | 111 ms | all jobs |
| The same over `ch.jobby`, 5 prefixes (2 500 keys) | 29 ms | 29 ms | the jobs of the owners the reader may read |
| Collection of that `control` (300 000 rows, the two deletes) | 0.76 s | 0.84 s | its rows |
| A page's charge: `sum(cost)` of 100 messages | 5 ms | 5 ms | nothing: a range of the primary key |
| The page: 100 messages, 112 KiB | 7 ms | 15 ms | the page |
| Where a message stands, by its id: in a session of 200; of 10 000; of 2 000 000 `[O 05 E]` | 3 ms; 3 ms; 21 ms | 6 ms; 4 ms | the session's ids |
| Find by a scan: a session of 200 messages (0.2 MiB of fold); of 10 000 (10.9 MiB) | 13 to 14 ms; 25 ms | 15 to 16 ms; 27 to 29 ms | the session's folds: about 1 ms a MiB above a floor of 13 ms |
| A window of a raw file of 1 MiB segments, cut in the statement: 1 MiB; 4 MiB | 14 ms; 19 ms | 17 ms; 19 ms | the window (rows of 32 and 128 MiB: 2.4, `[O 05]`) |

Extrapolated by these slopes, not measured: a page read costs the same in an archive of any size, since `(source,
stage, position)` is the primary key; what a reader pays for an archive's size is in the kinds of `control` it
lists (M8) and in search. Find by a scan of a session of the harness's size (8 GiB of raw, 2 000 000 messages) would
be seconds against Find's deadline of 5 s (`SessionMessageSearch.scala:35`): such a session needs the index of 5.3,
as PostgreSQL turns to its trigram candidates after a second of scanning (`SessionMessageSearch.scala:37, 116`).

### 5.3 Search

**The scope first** (M9). The lexical and semantic figures below filter the staged tables by owner alone. Through
the scope read from `ch.pub` in the same statement, with 500 published sources for each owner `[O 04, part 7]`
(scale 1 / scale 4):

| Scope | The scope alone | Lexical, two words: membership of the stage; ranges of ordinals | Semantic, 4 threads: membership; ranges |
|---|---|---|---|
| one owner, 500 sources | 9 / 9 ms | 13 / 14 ms; 16 / 15 ms | 46 / 92 ms; 58 / 96 ms |
| 10 owners, 5 000 sources, ten declared tables | 46 / 50 ms | 61 / 60 ms; 61 / 65 ms | 246 / 257 ms; 241 / 257 ms |
| all owners, 50 000 sources, one declared table | 86 / 105 ms | 121 / 109 ms; 107 / 107 ms | 795 / 1 830 ms; 814 / 1 887 ms |

So a scope costs about 2 ms for each 1 000 published sources and 5 ms for each declared table, on top of the
search, and a search that compares each row's ordinal with its stage's range (a join on source and stage: what
2.4's point 3 needs) costs what one by membership of the stage costs. Kept as 16 rows of arrays for each owner
instead of a row for each source, all owners' scope was read in 14 ms instead of 86 to 105; that form rewrites a
row of some thirty sources at each switch and is not proposed while a row for each source costs this little.

**Lexical: the pieces.** ClickHouse's `text` index over the column `words`, which holds the folded words of a
piece's text, summary and tags, written by the adapter: the rule is the retrieval adapter's `words-v1` `[D 11 g]`
(every word of the query, a word a run of letters and digits under the port's fold, no stemming, no syntax, score
the number of matched words), named in Chronicle's cursors as its own rule so that a cursor of the PostgreSQL
backend is refused (Q254). The scope is before every limit: the pieces of the published generations of the
sources the reader may read, by the primary key, since the table is ordered by owner. Two words, five pairs of
them `[O 04]`:

| Scope | Scale 1: index on / off | Scale 4: index on / off |
|---|---|---|
| one owner (1 % of the pieces) | 11 / 14 ms | 12 / 22 ms |
| 10 owners | 9 / 33 ms | 10 / 92 ms |
| all owners (200 000; 800 000 pieces) | 11 / 79 ms | 12 / 223 ms |

**Literal: the archive index's text operands, and Find.** The port fixes the rule (the fold of the operand occurs
in a stored fragment; `TextFold.position`), so the store compares bytes: `position(value, needle) > 0` over the
fragments of the heads in scope, or over one session's folds for Find. Without an index that is a scan, and **it
is not cheap** (the first version of this section said 40 ms a GiB, from runs that the server's cache had answered:
section 1). Fragments ordered by owner, five needles of 13 characters for each figure `[O 04, part 3]`:

| Scope (folded text in it: scale 1 / scale 4) | Scan, needles that are there / not there: scale 1; scale 4 | Trigram index, there / not there: scale 1; scale 4 |
|---|---|---|
| one owner (4 / 17 MiB) | 20 / 20 ms; 60 / 59 ms | 21 / 3 ms; 35 / 4 ms |
| 10 owners side by side (43 / 174 MiB) | 87 / 87 ms; 361 / 357 ms | 45 / 3 ms; 16 / 3 ms |
| all owners (446 / 1 750 MiB) | 426 / 453 ms; 887 / 988 ms | 48 / 8 ms; 43 / 5 ms |

- *The scan's rate.* A scope that is one run of the primary key below 240 MiB is read by one thread: 2 ms for
  each MiB of folded text (87 ms for 43 MiB, 361 ms for 174 MiB). All owners on four threads: 0.5 to 1.0 s for each
  GiB. So an owner with 500 MiB of text pays half a second to a second for each text operand; ten such owners,
  five to ten; the harness's file of 8 GiB some 4 to 8 s where `chronicle/scripts/upload-bounds.py:81` names 1.0 s;
  and a statement of an admitted read ends after 5 s (`ReadBudget.scala:19-22`).
- *Which index.* A `text` index with `tokenizer = ngrams(3)`. The planner uses it for `LIKE '%needle%'` and not
  for `position`; with it every run returned the scan's count. For needles of 13 characters it answered in 16 to
  48 ms at the median where the scan took 20 to 988 ms, and in 3 to 8 ms when the needle is nowhere. It is not a
  bound: one needle of frequent words selected 89 of 197 granules and took 831 ms, as long as the scan. For needles
  of 3, 5 and 8 characters under all owners it selected every granule, or 44 of 51, and cost what the scan costs
  (425 to 1 010 ms against 437 to 1 104 ms): an index entry stands for a granule of some 8 000 fragments, in which
  three frequent trigrams meet somewhere.
- *What the index costs.* 277 MiB on disk for 446 MiB of folded text and 1 046 MiB for 1 750 MiB (0.6 of the
  text); filling and merging the table took 21 s against 5 s, and 96 s against 40 s. The engine's staged tables
  give a text column one fixed index (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:
  70-71`): a tokenizer of the adapter's choice is one more part of X2.
- *What was not measured.* The text is generated: 35 symbols, words of one to six characters, the frequent ones
  short. Real text has rarer trigrams and longer words, which should make the index sharper for needles of medium
  length; a smaller granule for the fragments' table would too. Neither was tried.

Recommended, and put to the owner as Q-C8 because Q261 accepted the exact scan of vectors and not this one: the
trigram index on `ch_fragments`, used for operands of three characters and more; the scan for shorter ones and
for Find in a session whose folds are small (25 ms for 11 MiB); Find in a large session through the fragments'
index, as today. The decision should wait for a measurement on real text.

**Semantic: an exact scan** (Q261), of the vectors of the pieces in scope. Nearest 20 sessions, five query
vectors `[O 04]`:

| Scope | Vectors, as numbers | 4 threads | 16 threads |
|---|---|---|---|
| one owner, scale 1 | 2 000, 7.8 MiB | 40 ms | 39 ms |
| one owner, scale 4 | 8 000, 31 MiB | 89 ms | 82 ms |
| 10 owners side by side, scale 1 | 20 000, 78 MiB | 184 ms | 185 ms |
| 10 owners side by side, scale 4 | 80 000, 312 MiB | 181 ms | 193 ms |
| 10 owners spread over the order, scale 1 / scale 4 | 78 / 312 MiB | 347 / 231 ms | 348 / 180 ms |
| all owners, scale 1 | 200 000, 781 MiB | 712 ms | 217 ms |
| all owners, scale 4 | 800 000, 3.1 GiB | 1 865 ms | 694 ms |

So: 2.4 to 2.9 ms for each MiB of a scope that is one run of the primary key and below 240 MiB, read by one thread
whatever the statement may use (`[D 2.6]` found the same); above that size the run is read in parallel (312 MiB in
the time of 78); all vectors 0.6 to 0.9 s a GiB on four threads. Setting the two thresholds of concurrent reads to 1
helped the spread scope at scale 1 (348 to 179 ms) and all owners at scale 4 on 16 threads (694 to 503 ms), and
nothing else. This is why `ch_vectors_<d>` and `ch_pieces` are ordered by owner: a reader's scope is the owner and
the owners who share a group with it, a few runs. By these rates, not measured: an owner with 50 000 pieces
(195 MiB) about 0.5 s; a reader whose groups reach every owner of a 10 GiB table 6 to 9 s on four threads (Q-C6).
The hybrid query, several queries at once, a table of many parts and cold reads were not measured.

**Tags, facets, hints, the archive's browse, Activity** are statements over `ch.srcby`, `ch.gtag`, `ch.ltag`,
`ch.jobby` and `ch.collector` under owner prefixes (M8): of the size of the `statuses` row above. Their folds and
orders are the port's (inventory 4.12): keys are stored folded, and text orders by its bytes, which is code point
order `[D 6.1]`.

### 5.4 A start's checks

The tables' statements are repeatable and cost milliseconds each when the tables exist. The first unit of a
process checks the chain of headers from the floor: 1.0 s for a million headers
`[R shared/clickhouse-runtime/README.md:189]`. Once collection runs, what is above the floor is ten minutes of
blocks, 18 000 headers at 30 blocks a second, and nothing that grows with the archive. The first phase's unit
reads `ch.jobq` (18 to 21 ms for 2 000 unfinished jobs), the users, tokens and sessions.

## 6. Experiments

Run inside `nix develop .#chronicle` as `python3 nix/tests/with-owned-clickhouse.py [--child-timeout-seconds=N]
python3 docs/drafts/20261201-1717-chronicle-clickhouse-design/<script> [arguments]`; each prints the load average
at its parts. `lab.py` holds the engine's statements and settings and the two deletes of 3.2.

| # | Script, arguments of the kept run | Result (`results/`) | What it shows |
|---|---|---|---|
| 01 | `01_unit_costs.py 100`; a later pair, `01_unit_costs.py 100` and `01_unit_costs.py 100 condition-cache-off` | `01_unit_costs.txt`; `01_pair_condition_cache_on.txt`, `01_pair_condition_cache_off.txt` | Chronicle's six most frequent units on the engine's protocol, three forms of their reads; the statements' costs (4.3, 4.4) |
| 02 | `02_group_commit.py 6 8` | `02_group_commit.txt` | several units in one block: throughput and latency (A), a short unit beside a busy queue (D), serial semantics (B); a second writer with a member that threw after reading an earlier member's put (C1), an ended lease and who leaves with it (C2), members that throw in a block that commits (C3), the server killed before the part is added (C5), eight kills (C4) (4.5) |
| 03 | `03_collection.py` | `03_collection.txt` | the rule and its two deletes (A); tokens after a collector's operations (C); forms of the delete (B); staged rows (D); a kill (E); privileges (F) (3) |
| 03b | `03b_kill_during_delete.py 6` | `03b_kill_during_delete.txt` | six kills at random moments of the first delete |
| 03c | `03c_readers_beside_delete.py one`, `… two` | `03c_readers_beside_delete_one.txt`, `…_two.txt` | readers and a writer beside a pass: the one-statement rule gives wrong reads, the two deletes in order none (3.2) |
| 03d | `03d_failing_delete.py` | `03d_failing_delete.txt` | a delete that cannot be finished: what the user's statement is told, what queues behind it, what the user needs to see and end it (3.3, 3.5) |
| 04 | `04_sizes.py 1.0`, `04_sizes.py 4.0` | `04_sizes_scale1.txt`, `04_sizes_scale4.txt` | the reads of section 5, each search with five predicates of its own and the query condition cache off; the scan and the trigram index for a literal (part 3); a search's scope read from `control`, by membership and by ranges (part 7) |
| 05 | `05_large_rows.py` | `05_large_rows.txt` | staged rows as large as a record may be: the `INSERT`, a window cut in the statement, a message page at the port's bound, message ids of a session of 2 000 000 (2.3, 2.4) |

`check_citations.py` checks that every cited file has the cited lines. Where a script is not what is designed:
experiment 01 stages inside the measured time (the table of 4.3 subtracts it); experiment 02 builds the rules of
4.5 for a member that throws and for a refusal by `lease`, and none of a member's bounds, the margin for a lease,
the close's answers or a stage recorded again. A figure in this document is of the kept run named here; where an
earlier run's output was replaced, its figures are not quoted.

## 7. A slice plan for Chronicle's step 2

Sizes as in the inventory (S up to two days, M about a week, L more); they are estimates without a spike. Every
slice ends with `scripts/verify` of what it touches and is reviewed as the earlier ones were.

**Engine extensions** (`shared/clickhouse-runtime`; each with cases in `FaultSuite` and `RandomisedSuite` and its
row in the README's "Settings it relies on"):

| # | Slice | What it builds | Fault tests of its own | Size | After |
|---|---|---|---|---|---|
| X4 | A scope inside a unit | `view.attempt(work)`: the puts and deletes made inside are dropped when `work` throws, kept when it returns; stages recorded inside are abandoned with it | a unit with a dropped scope commits exactly the rest; read-your-writes across a dropped scope | S | — |
| X2 | Reads in one statement, and staged columns | `view.getAll(keys, ranges)` (4.4); a declared table of several prefixes (M9); a numeric column of a staged table (2.3) and a tokenizer for a text column's index (5.3, if Q-C8 is answered so); a time bound for one statement of an adapter (the admitted reads' 5 s); whether the engine sends `use_query_condition_cache` (section 1) | held equal to `get` and `range`, with a unit's own rows, at heads of a randomised log; the bound refuses as `unit-too-long` does | S to M | — |
| X1 | Collection | the floor row and the chain check from it; the two deletes in order and the headers (3.3); staged tables declared with what names their stages; stage ids that begin with the server's clock, `record` refusing an old stage; the horizon recorded and checked against the configuration; `ALTER DELETE` and `SELECT ON system.mutations` in the provider's grants and its sandbox check (`nix/clickhouse`); a pass that ends its failed delete and reports it | experiment 03c as a suite (readers and writers beside passes; the one-statement form as the mutation that must fail); kills at each step (03b); two passes at once; a stage recorded while a pass runs; an engine without the floor rule refused by the layout version; tokens after a pass; a writer that idled past a floor recorded by another engine; a delete that fails, and the deletes after it; a void header below the floor | L | X2 (key ranges); Q-C3 |
| X3 | Group commit | declared reads at submission; groups, members' bounds and units submitted alone (4.5); which earlier members' puts a member read; what each member is told, by the table of 4.5; the block's `valid_until` and the margin for a lease; a stage recorded again after a unit that ended with nothing existing; the wording of `conflict-with-writer`; the retrieval, account and Haystack adapters unchanged (a unit that declares nothing still works) | every case of `FaultSuite` with a group in place of a unit (answer lost, repeat refused, void header, used-up token, restart exit, the held attempt); **a member whose work threw after it read an earlier member's put, once with the slot lost to a second engine and once with the server killed before the part is added** (each told the group's failure, never its work's words: experiment 02's C1 and C5), and once in a block that commits (told its own failure, and not before the read-back: C3); a member that threw without such a read (told at once); a refusal by `lease` with members that did and did not read a leaving member's puts (C2); the close with members of different leases and of none; a member past each of its bounds; a second engine; `RandomisedSuite` with groups and the audit of experiment 02 (one version of a key in a slot) | L | X4, X2 |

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
| Q-C1 | The write load at the account plane's default size (4.2: ρ 1.8 to 2.6 at 100 users on the engine as built) | (a) build X2 and X3 before Chronicle selects ClickHouse: two engine slices, one of them large, and the faults of a group to test. (b) Select ClickHouse for small deployments first (ρ 0.09 at 3 users, 0.76 at 30: near the queue's limit already) and build X3 when a deployment nears it. (c) Change the product: a collector reports when a phase or a counter changed, not four times a cycle; it removes the largest term and changes the dashboard's freshness of an idle collector | (a). Q271's "if measurements of the other services call for it" is met: Chronicle's do. X3 also gives Blabber's pulls what S2-PB2 builds by hand |
| Q-C2 | More than one process that writes | (a) one: `serve-standby` does not write (it forwards, or serves reads), `migrate` and `reseed-claim-order` beside `serve` are allowed and cost it a few units or groups. (b) The stand-by writes: correct; each side's commits fail the other's open groups, a share that grows with the load. (c) Validation of read sets `[D 5.4]`: another engine slice | (a). Whether a stand-by is deployed beside `serve` at all was not read (inventory 8.3) |
| Q-C3 | The collector's privileges (3.5) | (a) `ALTER DELETE` on its own database and `SELECT ON system.mutations` for the service's user: two grants; the user can then delete its own rows by a statement, and sees and ends its own unfinished deletes. (b) A second user for each key, for the pass only: a second credential and connection, the serving user as it is. (c) No collection by the service: the log and every list grow without bound | (a) |
| Q-C4 | What may be collected later (3.6) | A purged source is unreadable at once. Its bytes: (a) with the next pass over the staged tables, daily: up to a day and ten minutes on disk. (b) A pass after each purge: a rewrite of every part that holds a row of the source, 4 to 5 s a GiB. (c) hourly | (a), with (b) as an operator's command |
| Q-C5 | Chronicle's own sign-in verifies the password inside its transaction (`Auth.scala:153-163`) | (a) verify outside, compare the stored material inside, as Q266 decided for the shared port: PostgreSQL's statement order changes for this path. (b) keep it: on ClickHouse a sign-in holds the queue, and with groups every member, for one derivation | (a), in F5 or right after it |
| Q-C6 | The semantic leg at Chronicle's size (5.3) | (a) the exact scan with vectors ordered by owner: 40 to 200 ms for an owner of a few thousand to 20 000 pieces, about 0.5 s at 50 000, seconds for a reader whose groups reach all owners of a large archive. (b) the vector index with post-filtering for wide scopes, its answer taken only when the window is full `[D 2.6]`: not built, and it brings back the refusal that `StorageMaintenance` describes for PostgreSQL. (c) a bound on the vectors a scope may hold, and `unavailable` beyond | (a); measure on real vectors and scopes before production |
| Q-C7 | A source's owner | The vectors and pieces are ordered by owner. If a source can change its owner (the security epoch's list names it, `AccessEpochs.scala:19`; no operation that does it was found), its rows must be staged again under the new owner | Say that a source never changes its owner, or accept the copy |
| Q-C8 | The literal search at an archive's size: the archive's text operands, and Find (5.3). Q261 accepted an exact scan of the vectors; this is another scan | (a) Scan the folded text in scope: no index; 0.5 to 1 s a GiB on four threads, 2 s a GiB for a scope read by one thread. An owner's 500 MiB half a second to a second for each operand; the harness's 8 GiB file 4 to 8 s where it names 1.0 s; an admitted read refused beyond 5 s. (b) A text index of trigrams on `ch_fragments`: needles of 13 characters in 16 to 48 ms at the median, absent ones in 3 to 8 ms; no gain for needles of 3 to 8 characters of the generated text, and a needle of frequent words as slow as the scan; 0.6 of the text's size on disk, a fill and merge 2.4 to 4 times as long, and a tokenizer option in the engine's staged tables. (c) (a) with a bound on the text one literal search may scan, and `unavailable` beyond | (b), after one measurement on real text and with a smaller granule for the fragments; (a) meanwhile is correct and slow |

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
- **Group commit**: one Python thread as the committer, on one host, 6 s a cell. Built in the script and forced:
  who is answered when a member throws, and who leaves on a refusal by `lease`. Not built or measured: a member's
  bounds and units submitted alone; the margin for a lease; the answers of the close and of a group that outlived
  its bound (the last three rows of 4.5's table); a stage recorded again; a used-up token and a void header under a
  group (the kills did not reach them); two processes with groups over time; the saturation rate of Chronicle's own
  mix; which reads of an adapter's own statement count as reading a member's put (by declared table and prefix:
  coarse); the engine's Scala implementation.
- **Collection**: the pass was run by hand-written statements on a log of a million versions. Not tried: the floor
  row and a writer that idled past the horizon; stage ids with the clock and the refusal of an old stage; a staged
  table of tens of GiB; the vectors' table; a pass beside merges over hours; whether the server's removal of a part
  left empty frees its tokens; a mutation's rewrite of a large part beside the fsynced inserts of commits; disk
  space during a rewrite. That a running statement sees each part before or after its rewrite is observed over 789
  reads, not proved.
- **Sizes**: one part a table, from the page cache, one query at a time; generated text (35 symbols, words of one to six
  characters) and random vectors. Not measured: real text and real embeddings, on which the verdict on the trigram index
  rests (Q-C8); another granule size for the fragments; the hybrid query; cold reads; several searches at once; a table
  of many parts; fragments cut at 4 096 bytes with their overlap (the messages' folds, one a row, stood in for them);
  tags, facets, hints, browse and Activity; a raw file of many large lines; a session of the harness's 8 GiB; a message
  of 32 MiB or more staged and fetched in windows (experiment 05 staged raw rows of that size and messages of 870 KiB;
  the statements are the same).
- **The lexical rule** was not compared with what PostgreSQL finds; under Q254 it need not agree, and the relevance
  evaluations of `AGENTS.md` would have to say whether it is good enough.
- **The publication on rows** (2.4): `PassageStorage.writePassages`, `writePieces` and `finals`, `PublicationRules`
  and `ProblemRows` were read for the review's point on rows written twice; the lineage's switch, the retirement and
  the readers of `PassageStorage` were not. That an open passage's row can be left out, and that pieces, closed
  passages, spans and Context spans arrive in rising order of their ordinals in every publication (an incremental
  one included), are readings of that code, held by no test here.
- **Power loss**, a replicated cluster and a managed service, as in the engine's design.

## 10. Amendments proposed to other documents

Not made: this task changes only its own files.

- *The engine's design, 5.8.* Replace "by lightweight `DELETE` … or by `ALTER … DELETE` in bulk" by the pass of 3.3:
  the floor is recorded by a unit before headers go; superseded versions first and tombstones that are alone
  afterwards (3.2, with the reason); `ALTER DELETE` with the rule as a subquery; staged tables by declared names
  and stage ids that carry the clock.
- *The engine's design, 5.2.* I1 and I6 as 4.5 words them, when X3 is built; and the README's sentence on a unit's
  own writes, and `conflict-with-writer`'s in `ponygirls.storage.StorageFailure`, as 4.5 words them.
- *The engine's design, 5.9 and 9.* The figures of 4.3 for Chronicle's units; Q11 (renewals) answered by 4.6.
- *The engine's design, 6.* P15 and P21 are C1 and C2 here; C3 to C8 are new rows for Chronicle.
- *The engine's design, 10.* "That one server runs on a data directory at a time (not examined)": the server refuses
  to start on a locked directory `[O 03 E]`. Add: a slot's token after merges, deletes and mutations `[O 03 C]`.
- *The engine's README, "What is not built".* X1 to X4 with their numbers.
- *The inventory, 7.1, 7.3, 7.4.* The sentences of C1 and C2.
- *The plan.* The slices of section 7; "Before production use of ClickHouse": collection is designed here, and
  group commit joins the list for Chronicle.

## 11. Amendments from the slices that build this design (added by the integrator; binding where the body differs)

**From A0 (the skeleton, merged 2026-12-02, `f94bc0fe`) and its review.**

- **2.2, keys.** A text in a key is escaped (`%` as `%25`, `/` as `%2F`, the empty text as `%`): Chronicle bounds no
  user id, and a separator inside a component would let two kinds' ranges overlap. Ids and numbers are as the table
  gives them.
- **2.2, three layouts are not settled** (the review's advisory; marked in `ChronicleKinds.scala`):
  `ch.att` = `<job>/<epoch>/<window>/<attempt>` and `ch.partial` = `<job>/<window>` leave out the run, by which both
  existing stores key these rows (PostgreSQL's primary key of the attempts is job, run, retry epoch, window,
  attempt; the partials are read by job, run, retry epoch, window). A rebuild queues an existing job again under a
  new run without advancing its retry epoch (`ReindexCohort.scala:69`), so as declared the new run would find the old
  run's authorizations under its prefix: a window that starts with a spent budget or ends
  `annotation-input-changed`, where both stores start an empty ledger. `ch.cohort` = `<request>/<source>` leaves out
  the owner of PostgreSQL's (owner, request, source). **A2 puts the run into the keys of `ch.att` and `ch.partial`
  (and the retry epoch into `ch.partial`), A5 the owner into `ch.cohort`, or each states at the kind what its unit
  does instead; the layout number is raised with the change.**
- **2.4, the security epoch** advances by one for each changed user, as PostgreSQL's trigger does, not once a unit.
- **Row A0 of section 7.** Of the 17 cases of the two contracts, 2 need no later part and run on three legs; the
  other 15 join the ClickHouse leg with content (A1), jobs (A2), publications (A3) and accounts (A5)
  (`not-on-clickhouse.txt` in the slice's evidence lists them). A start whose declaration the store holds writes
  nothing; the first phase has no jobs, tokens, sessions or imperative accounts yet, and the reseed and the two
  counts raise `NotBuilt` until their slices.
- **Costs as built:** `security()` and `indexing()` are one reading unit of 2 statements; a start is 12 `CREATE
  TABLE IF NOT EXISTS` and one unit: 17 statements on an empty store, 14 on a laid-out one, 16 with a changed user.

**From the engine slices, for every adapter slice.**

- A request is bounded at 1,000 fields; a field's value, and so a kind or key, at 131,072 bytes as it travels (14,563
  characters always fit); a row's JSON line at 536,870,848 bytes; `getAll` at 256 keys and 64 ranges (X2b, X2c:
  `shared/clickhouse-runtime/README.md`).
- **The keys of one ClickHouse server are not isolated from each other** (found 2026-12-02; `nix/clickhouse/README.md`,
  its head): nothing in this design may rest on another service being unable to read Chronicle's database on a shared
  server. Where the boundary goes is the owner's decision Q309.
- Collection (section 3) is built in the engine without any grant; who runs a pass follows from Q309. 3.3's deletes
  name what goes by `IN` with their own `SETTINGS`; a pass waits by `system.mutations`; stage ids without a clock are
  never collected; the floor rule assumes a server clock that does not step (X1a's findings; the engine's README has
  the two schedules under "What remains believed").

**From A1 (ingest and the reads of a session, merged 2026-12-02, `b3c4698b`) and its two review rounds.** Binding on
A1-2, A2 and every later adapter slice.

- **2.6, a new bound.** "An envelope is bounded by the request's size alone" cannot be kept on this store: the one
  row that holds unbounded content, a revision's (`ch.rev`: the envelope and the files' paths), measures at most a
  sixth of the engine's answer bound (11,184,725 bytes in production, `StorageLimits.rowBytes`), so that every read
  can return it. A request whose row would measure more fails `unit-too-large` (state `revision-row`) in the unit
  that reads, before anything is staged. A message or a raw row that the server would not take as one staged row is
  refused before staging (state `staged-row`). **The limits must be the engine's**: `StorageLimits` is given the
  engine's answer bound and statement bound; A7's wiring states them from the engine's configuration (no default),
  or the engine offers an accessor.
- **2.5, the 5 s of an admitted read** hold for the storage's own statements (`SnapshotQuery.within`); the engine's
  own reads inside an admitted read (the opening read, `get`, `getAll`) take the engine's bound of a statement.
- **2.4, ingest as built.** A unit that reads (2 or 3 statements), then the staging outside any unit, then the unit
  that writes and **decides again at its own head**: the owner, its target, the source key, the source, the receipt,
  the head's description and the source's jobs (a range of `ch.jobsrc` below 64 jobs, the unfinished ones by their
  state beyond), not the head revision's row (immutable, read before). "Stages again" has no case: a head that moved
  is no longer the expected revision, so the unit refuses `conflict` or answers a racing repeat's receipt. An
  admitted read fetches a row after its charge; the last step of a read that can return indexed content is a second
  unit. An ingest writes 11 rows (14 with a superseded job) in 11 or 12 statements.
- **2.2 and 2.3, layouts as built.** `ch.seg` names a stage for each of its four tables in `a1` (first position in
  `n1`, messages in `n2`); `ch.rev`: `s1` the epoch, `n2` the cost of its description; `ch.srcby`: the head, the
  messages, the latest time, `s1` the metadata fragments' stage; `ch.jobby`: `n2` the cost of a job's row. A caller's
  text in a key is at most 14,000 characters (`Keys.MaxText`), refused at a start. `ch_messages` has a column `size`
  by which a read bounds a statement; a revision of several files or without a last line break is an epoch staged
  whole.
- **Row A1 of section 7.** The context of a message (`readMessageContext`) and Find are A4a's, as the row A4a says;
  they raise `NotBuilt` until then (the integrator's brief for A1 had named the context: the design holds).
- **Left by the reviews, for A1-2:** cases on one engine for the unit's second decision (a second ingest of the
  source between the staging and the unit: the same request, another request, a first revision by another request,
  the owner disabled, the source tombstoned), with the mutation "the unit does not decide again"; what a read needs
  of a revision (epoch, segments, count) in typed columns of `ch.rev`, read without the body, the layout number
  raised, so that no page fetches megabytes that no charge covers; a staged row measured by its encoded value, not
  by the text alone.
- **For the slice that follows the engine's collection (X1a-E with X8):** the four content tables declare what names
  their stages (`StageNames.a1("ch.seg")` for `ch_messages`, `ch_raw`, `ch_records` and `ch_fragments`;
  `StageNames.s1("ch.srcby")` for `ch_fragments` too): until then a pass removes nothing of them, which is safe and
  leaves unnamed stages for ever; and `StageTooOld` at `view.record` (an ingest that waited longer than the staging
  horizon between its staging and its unit) stages again or fails `Unavailable`, where today it would be a fault.
- **For A2 (jobs):** `JobRows` is the one place that writes `ch.job`, `ch.jobby`, `ch.jobsrc`, `ch.jobkey` and
  `ch.jobq`, with `StoredJob`; what `ch.jobq`'s columns hold is A2's to settle. Ingest's supersession ends jobs and
  deletes no partial answer (`ch.partial` is A2's layout, with the run in its key as A0's amendment says). `statuses`
  shows a job as it is kept: a Running job that its owner's indexing no longer admits must be shown parked, and then
  costs another number than `ch.jobby`'s `n2` holds. A claim hands out `storage.claimedMessages(owner, revision)` and
  the binding id of `ch.rev`. `Ingest.Indexing` stands for every owner's indexing until A5. A job's error text is
  unbounded in the type: A2 bounds it or measures `ch.job`'s row.
- **Costs as built:** an ingest of a small revision is 11 or 12 statements; its 4 to 6 staged `INSERT`s go one after
  another (10 to 60 ms each under load).

**From A1-2 (what A1's second review left, merged 2026-12-02, `7b1ad9f9`).** Binding on A2 and every later adapter
slice.

- **2.2, `ch.rev` as built; the layout number is 3.** `s1` the epoch, `s2` how many of the epoch's segments the
  revision holds (digits), `n1` its messages, `n2` the cost of its description: the revision's *extent*, which a page
  reads in place of the row. A store of layout 2 is refused at a start (no store of it exists outside tests; nothing
  upgrades it).
- **2.4, the reads of a session as built.** Every read begins with one statement that asks nothing of a revision
  (the source, the reader, the indexing epoch); then the view's charge; then a page reads the revision's extent from
  the typed columns, and a description reads its cost and then its row. So the envelope is fetched only for a
  description, and never before the reader's right and the charge are decided. A pinned view costs what the default
  one does: `messages` 6 statements with the last step (5 without), `locateMessage` 4, `pageChunks` 3, `readSession`
  of a pinned view 4. **Answered bytes with an envelope of 3 MiB:** a pinned page, a locator or a chunk page for a
  reader without the right or with a budget of 0: 3,147,805 before, 640 now; a page whose budget refuses it:
  3,147,910 to 3,147,968 before, 822 now; the owner's page: 3,148,398 before, 1,252 now.
- **2.6, the staged row's bound** is measured of a message's stored value as it travels, whichever field is long (a
  short text under a 100,001-digit timestamp was stored before).
- **"The limits must be the engine's"** is `StorageLimits.of(engineConfig)`: no default and no production constant;
  an admitted bound beyond the engine's is refused where the storage is built. Still open: an accessor of the
  engine's configuration on the engine itself, so that a wiring cannot give the storage another engine's (A7).
- **The unit's second decision has its cases**: through the hook between the staging and the unit, a second ingest
  with the same request (the other's receipt, one revision), with another request (`conflict`, current = the new
  head), a first revision by another request (one `ch.source`), the owner disabled, the source tombstoned; each
  leaves the winner's state and the loser's stages unnamed; with "the unit does not decide again" exactly these five
  fail.
- **Left, for the engine (a slice of `shared/clickhouse-runtime`, after the engine's collection and floor
  slices):** a declared table that leaves out the body. Today a statement over a kind's typed columns is built as
  `argMax` over all columns of a key, the body's included, so the server still reads the row: 3,150,081 bytes read
  and about 12 MB of memory for an answer of 77 bytes, at every `messages`, `pageChunks` and `locateMessage` of a
  session with a large envelope, before the page's charge. **The figures above are bytes answered, not bytes the
  server read.** A reader without the right is not affected (the statement runs after the right and the view's
  charge). `Reads.extent` and `Reads.described` move to that table when it exists.

**From A2 (jobs, merged 2026-12-03, `d6083c17`) and its review.** Binding on A3, A4a and every later adapter slice;
where the body above differs, this holds. A2's follow-up A2-2 (the review's five advisories) is recorded here when it
is merged.

- **The layout number is 4.**
- **2.2, keys as built.** `ch.ckhash` is keyed job/run/window/part (the design's ended at the run): one row for each
  accepted part's content hash, which `windowWork` by reference reads. `ch.att` is keyed job/run/epoch/window/attempt
  and `ch.partial` job/run/epoch/window (the partial answer and the chain marker in one row), as section 11 "From A0"
  asked.
- **2.4, what a claim reads.** The design names "the candidates statement over `ch.jobq`" and no more. As built: of
  the Queued jobs the first `ClaimRule.maxProbes` of each order; of the Running jobs **only those the rule can act
  on**: a lease ended by the unit's stamp, an epoch other than the owner's, or two Running jobs of one source and
  profile. (The first form read every Running job; a contract case of 700 jobs then took 411 s where it takes 225 s
  now, and that was found only because the case was run to its end under a longer bound.) Every unit of a claim reads
  owners, queue, jobs and sources again at its own head; only immutable content is carried from the claim's read.
  The review could construct no interleaving in which two claims hold one job, a job is taken against the order or
  the lane, an ended job or a disabled owner's job is taken, or a due job is never offered.
- **2.5, what a claim ends on its way.** A job that becomes endable after the claim's read (its lease ends between
  the claim's units) is ended superseded with the take, in the take's block, or by a later claim when the take
  fails; PostgreSQL ends it in a unit of its own. The port's sentence is reworded to state the guarantee and not the
  unit (A2-2; the wording is in "From A2-2" below).
- **2.5, no claim ends `Contended` on this store**: no unit holds a job against another; between engines the second
  is refused `conflict-with-writer` and is made again.
- **Until A5:** every owner's indexing is the configuration's default in epoch 0; `bulkWork(job)` is
  `retryEpoch > 0`; a claim's attempt carries the retry epoch and has no resume hint.
- **Costs as built** (`chronicle/README.md`, "What an operation costs", the job rows at a load of 95): a poll that
  finds nothing is 3 statements and no block; a claim 11; a renewal 4; a window 24. One queue carries 5.7 claims or
  27.8 renewals a second (load 71 to 96).
- **The suites' bounds.** A contract case's bound is a value of the leg (Q323: 5 minutes on ClickHouse). One case
  has a bound of its own there (Q328): `ClaimOrderLargeContract` "T11 (25 Nov restart), flag off…", 20 minutes. **That
  case is limited by its own leases, not by the bound**: its first assertion fails once its 700 claims take longer
  than the 300 s those leases last (derived here as about 123 s; **measured by A2-2 as 151.7 s, a margin of about
  2.0: see "From A2-2" below**), so a failure of it under load is to be diagnosed as load first.
- **Row A2 of section 7, as built.** 25 suites and 164 cases on the leg. Ten contracts gained a leg. Waiting, by
  part: Publications 78 registrations, Accounts 45, Find 6, Context 4. The seven worker contracts of the row
  (`TransientRecordContract`, `ProviderHoldContract`, `ProviderBackoffContract`, `ProviderCoolDownContract`,
  `AnnotationContinuationContract`, `ClaimOrderLargeContinuationContract`, `ClaimOrderReplayContract`) drive a worker
  whose job begins with `publicationParent`: they are **A3's**, with the four cases of `ClaimOrderLargeContract` that
  drive a worker. `ActivityClaimOrderContract` reads the Activity index: **A4a's**. `ClaimRuleContract`'s two
  generated cases need the Accounts part: **A5's** (`ClickHouseClaimRuleTest` holds the same over this storage
  meanwhile).
- **For A3:** publications and the maintenance; the published lineage's precedence in the reuse of accepted work;
  what discarded embedding parts undo of a staged publication; `StoreFailureContract`'s registration of its
  maintenance-pass case (it needs `StorePart.Accounts` today, or it lands after A5: A3 says which). The contracts
  that have a ClickHouse leg register their cases by part (`on(parts)(name)`), each with the parts its body uses;
  a case that begins to run on the leg when a part is added and fails `NotBuilt` for another part **had not said
  which parts it needs**: its registration gains them (as `ArchiveLifecycleContract`'s "a start that its
  declaration refuses…" did), and the slice lists each.
- **For A5 and A7:** `ClickHouseStorage`'s start applies the declaration's rule of the accounts design (P6c, P6d)
  since C2a; the worker's failure lines' spelling of `storageCode=` and `sqlState=` on this store is A7's.
- **Found, not changed:** a claim's statement evaluates the queue's index once more than before the narrowed read
  (the subquery of its third condition); no difference beyond the host's noise was measured (168, 213, 176 ms at
  loads of 51 to 89). One pass with a window function would spare it.

**From A2-2 (the five advisories of A2's review, merged 2026-12-03).** Where "From A2" above differs, this holds.

- **2.5, what a claim ends on its way, as the port now says it** (`JobClaims`, "What it ends on its way"; record of
  ports 10.8): "A job that is such when the claim begins is ended before the claim's take and stays ended whatever
  becomes of the take. One that becomes such only while the claim is under way (its lease ends, or its source's head
  moves on, after the claim began) is ended by this claim or left to a later one: a store may end it in the unit of
  the claim's take, where a claim that fails has not ended it." On this store: a unit of its own where the claim's
  read found a job to end, then the take's unit; a job endable only after the claim's last read before the take ends
  in the take's block, or by a later claim when that unit fails. PostgreSQL commits its supersession before the
  take's transaction and leaves a job that becomes endable later to a later claim. Until it is ended, such a job is
  the same to a caller on both stores.
- **A start that ends older unfinished jobs clears the stage of a last failure**, as PostgreSQL does
  (`010_index_checkpoints.sql` at every start): on this store and in the in-memory archive, with a case of
  `ArchiveLifecycleContract` on three legs. (The first form kept the stage: `(Failed, superseded-revision,
  Some(Embedding))` where PostgreSQL has `None`.)
- **The T11 case, measured** (replacing the derived figure above): its queue takes 80.8 s and its 700 claims 151.7 s
  (217 ms a claim) of the case's 237 s, at a load of 35 to 61. The claims must end within the 300 s their leases
  last, so **the margin is about 2.0 when the case runs alone and less inside the lane**; the 20 minutes of Q328 are
  not what limits it.
- `ClickHouseClaimRuleTest` keeps the leg's 5 minutes (its two cases take about a minute each). The job rows of the
  README's cost table state their load (95).

**From A4a (Find, the context of a message, the expression hints, the Activity index and the collectors' progress, merged
2026-12-03, `cc0f38585`) and A4a-2 (its review's follow-up, merged 2026-12-03, `860d36f87`).** Binding on A3-2's
successors (A4b, A4c, A5 to A7). The measurements are in `chronicle/README.md`, "Storage on ClickHouse".

- **3.x, what "registered" is on this store.** A target profile is registered when the row of that profile stands
  under `ch.profile`; a read that depends on it reads the row in its own unit, and an owner whose target profile has
  no such row is shown as `ProfileNotRun` without a rank, as PostgreSQL's claim-order reads show it.
- **Activity keeps no rows of its own, and is evaluated in the process.** A read of `ActivityIndex` is one unit that
  only reads: the viewer, its target, the row of the target's profile, its collectors, pages of its heads and of its
  jobs, the revisions' rows by key; the claim-order reads add the targets, the users, the queue's index and the other
  owners' unfinished jobs. The evaluation is store-neutral and stands in main sources once (`ActivityEvaluation`,
  `ActivityRows`, `MemoryActivityQueue`, `QueueSnapshot`): the in-memory archive and this storage share it. **No leg
  of the hints or of Activity leaves a case out.**
- **The order of ids is the store's own** (A4a-2). The ranks of the claim order and an owner's collectors are ordered
  as the store that read the queue out orders ids: `QueueSnapshot.ownerOrder`, a value without a default;
  `TextOrder.codePoints` in memory, `ChronicleClaims.textOrder` (UTF-8 bytes) on this store. An adapter that reads a
  queue out gives its own order with it.
- **Deadlines as built.** Find's extent statement and a hint's own statements (`SnapshotQuery`) travel under the
  admitted 5 s (`limits.admittedStatement`) and fail `DeadlineExceeded`, as PostgreSQL's hint store ends each of its
  statements. The engine's own reads inside a hint or an Activity read (`get`, `range`, `getAll`) keep the engine's
  20 s: a bound of their own is the engine's follow-up, and A4c says what a hint's read may wait in all.
- **What does not hold yet, and binds: A4c before any configuration can select this store.** Every Activity read
  reads all of its owner's rows. Measured (one run each, loads of 20 to 41): a page of the job list 0.35 s at 1,000
  jobs of one owner, 2.4 s at 10,000, 6.1 s at 20,000, 38 s at 100,000; `claimOrderSummary` 97 s at 100,000. A page
  passes the 5 s of an admitted read between 10,000 and 20,000 jobs; the read is ended only by the unit's duration
  (about 150,000 jobs); what it evaluates after its last statement has no bound; **the heap has no bound** (175 MB of
  answers for 100,000 jobs with small envelopes; a revision's row may be 11 MB); a hint of a field of the job list or
  of the collectors reads the same rows at every keystroke, and nothing ends an earlier hint's read when the next
  begins. **A4c** builds statements that filter, sort and page on the server for an Activity page, for
  `claimOrderSummary` and for those hints, a budget of bytes of rows that one read may hold (refused beyond it), and
  what becomes of concurrent hint reads. A read must not fail by size: A4c's refusal is of a request, stated in the
  port, not a storage failure that an owner with many jobs meets at every read.
- **Left for the slice after A3-2 (a follow-up of this one):** Activity's job rows show no published revision on
  this store (`SessionInfo.indexedRevision`, which `ClickHouseActivity.corpus` leaves `None`): with publications
  built it is read, and a contract case holds it on three stores.
- **For A4b:** the search and the tag rows of a published generation; `ExpressionHintsContract`'s case of the
  published tag union registers `StorePart.Search` beside `StorePart.Publications` and runs when A4b has built it.
- **The lane.** The table of legs in the README is made by `chronicle/scripts/clickhouse-legs.py` and is not edited
  by hand. After A4a-2 the leg had 34 suites and 247 cases (16 minutes); with A3-2's publications 46 suites and 458
  cases in one runner take 46 to 52 minutes of the fixture's 60: the lane runs in groups before A3-2 lands (slice
  H14), and a slice that adds suites reports the lane's time.
- **The layout number** did not change in A4a or A4a-2 (4); A3-2 brings 5.

# A ClickHouse storage layer behind the storage ports: design and experiments

Step 2 of `docs/drafts/20261130-1135-storage-ports-plan.md` (owner decision Q252), prepared 2026-11-30. This file is a
design and a record of experiments. It contains no production code and changes no existing file. The experiments are
in `docs/drafts/20261130-1730-clickhouse-storage-design/` (`README.md` there lists them with their results).

## 0. Summary

**Recommendation, in ten lines.**

1. One narrow table per service, `control`, holds every version of every transactional row and one header row per
   unit of work. It is the only commit point.
2. A unit of work commits by **one synchronous `INSERT` of one block** into `control`: its header (slot `k`, the head
   `H` it read) and its row versions, under the deduplication token `slot-<k>`.
3. That token is a put-if-absent in ClickHouse (observed): of several blocks sent for one slot exactly one lands. It
   gives the compare-and-set the ports need without Keeper, without transactions and without a leader election.
4. After the `INSERT` the writer reads the slot back: its commit, another writer's (conflict), or nothing (the slot is
   skipped). An `INSERT` whose outcome is unknown is repeated unchanged; the repeat cannot write twice.
5. Readers read at a snapshot `H`: rows with `seq <= H`, newest version per key. One statement or twenty, one process
   or three: the same state. A unit sees its own writes through an overlay passed in its statements.
6. Large data (chunks, vectors, Chronicle's passages) goes to separate append-only tables **before** the commit and is
   visible only through a `control` row that names it. A crash leaves unreferenced rows, never a partial state.
7. The server itself refuses a stale writer's block through three `CHECK` constraints: not registered since the server
   started, snapshot older than a bound, lease ended.
8. Inside a process, units that write run one at a time (a queue). Between processes nothing waits: the later commit
   is refused and its unit fails. A second process (`migrate`, a stand-by) is therefore safe, and slower.
9. Measured cost of a commit on this host: 2.2 ms for the `INSERT` without `fsync`, 7 to 17 ms with it (device
   dependent), plus 2 ms for the read-back. About 50 to 100 writing units per second per service.
10. Not recommended: ClickHouse's experimental transactions (a session outside a transaction reads uncommitted rows,
    observed), a journal with materialized views (the journal is visible before the views, observed), state in memory
    (does not fit Chronicle).

**The three facts that constrain the design most** (details and evidence in section 2):

- *An `INSERT` is atomic only as one block of one partition of one table; a materialized view is a second, later
  commit.* Observed (E01): a block killed during its write leaves nothing; a multi-block `INSERT` that fails leaves
  49 000 of 100 000 rows; a view's target is empty 1.2 s into an `INSERT` whose source rows another connection
  already reads, and stays empty after `SIGKILL`.
- *A deduplication token on a non-replicated MergeTree table is an atomic put-if-absent, taken under the same lock
  that assigns the block number and makes the part visible.* Read in `MergeTreeSink::commitPart` (tags
  `v26.10.4.207-stable` and `v26.10.18.3-stable`, identical); observed (E08): 300 slots raced by 8 writers, one block
  each. It is off by default (`non_replicated_deduplication_window = 0`), finite, and the HTTP answer does not say
  whether the block was dropped.
- *The defaults are those of an analytical store.* `async_insert = 1`, `fsync_after_insert = 0`,
  `fsync_part_directory = 0`, one thread per core for a one-row `INSERT`, `lightweight_delete_mode = alter_update`.
  Each is the opposite of what a transactional layer needs and each must be set by the adapter or the table.

## 1. Scope, method, versions

**Evidence labels.** `[O Enn]`: observed in experiment `nn` (script `nn_*.py`), on both servers below unless noted.
`[R bin]`: read in the server binary's own tables (`system.settings`, `system.merge_tree_settings`: value, tier,
description) of 26.10.18.3 and, where queried, 26.10.4.207. `[R src]`: read in the ClickHouse sources at the tags
`v26.10.4.207-stable` and `v26.10.18.3-stable` on github.com. `[R doc]`: read on clickhouse.com/docs on 2026-11-30;
those pages describe the current release, not a pinned one. `[R mvn]`: Maven Central. *Inferred* and *not verified*
are said in words. Nothing about ClickHouse is stated from memory; where I had only memory, it became an experiment
or is absent.

**Servers.**

| | Version | How it ran |
|---|---|---|
| Docker | 26.10.18.3, official build, image `clickhouse/clickhouse-server:26.10`, digest `sha256:27ee5c679cf6c69784ac3f8cac4a6b51fa876f61add555668501f6d1d5955ace` | 4 CPUs, 6 GiB (16 GiB for E01 and E06), data in the image's anonymous volume on the host's data volume (ext4 on LVM, virtual disk) |
| Native | 26.10.4.207, the build of the flake's pinned nixpkgs (`nix build --inputs-from . nixpkgs#clickhouse`, fetched from cache.nixos.org) | a process the script owns, embedded configuration, data in a temporary directory on the root disk (ext4, virtual disk), 128 cores |

The tag `26.10` is 14 patch releases ahead of nixpkgs. All 14 experiments were run on both and gave the same
outcomes; latencies differ and are reported per server.

**What the design assumes.** One ClickHouse server per service or per host (single node), self-hosted, non-replicated
`MergeTree`, settings under our control. Section 5.10 says what changes on a replicated cluster. A managed service
(ClickHouse Cloud) was not examined at all.

## 2. ClickHouse facts

### 2.1 One `INSERT`

| Fact | Evidence |
|---|---|
| An `INSERT` into one partition of one MergeTree table, packed as a single block, is atomic: confirmation means all rows, an error means none | `[R doc]` guides/developer/transactional, "Case 1" |
| A single-block `INSERT` that throws leaves no row | `[O E01 A]` |
| A multi-block `INSERT` that throws in a later block keeps the earlier blocks: 49 000 of 100 000 rows stayed | `[O E01 B]` |
| The body of one HTTP `INSERT` is one block, and one part, up to two limits: 1 048 449 rows (`max_insert_block_size_rows`) and 256 MiB (`min_insert_block_size_bytes = 268402944`). 200 000 rows in 44 MiB and 1 000 000 rows in 124 MiB made one part; 1 100 000 rows made two; 450 000 rows in 309 MiB made two | `[O E14 B]`, `[R bin]` |
| One block over two partitions makes two parts. Whether a failure can fall between their commits was not injected | `[O E01 B2]`; the docs' "Case 2" says such an `INSERT` is not atomic `[R doc]` |
| `SIGKILL` while the temporary part directory is being written (26 MiB in it): after the restart no row, no part, no temporary directory | `[O E01 C]` |
| `SIGKILL` right after the acknowledgement: all rows are there | `[O E01 D]` |
| That is a process crash, not a power loss. By default a new part is not synced: `fsync_after_insert = 0`, `fsync_part_directory = 0`; the description of `old_parts_lifetime` says "`fsync` is not called for new parts, so for some time new parts exist only in the server's RAM (OS cache)" | `[R bin]`. Power loss was not tested |
| With `fsync_after_insert = 1`, `fsync_part_directory = 1` an `INSERT` costs 5 to 15 ms more on this host | `[O E03]` |
| A materialized view is written after the source part is committed. Another connection read the 3 source rows while the view's target had 0; after `SIGKILL` at that point: source 3, target 0 | `[O E01 F]` |
| A view that throws fails the statement and leaves the source rows | `[O E01 E]` |
| `async_insert = 1` is the default in this version (tier Production), with `wait_for_async_insert = 1`. Every statement of the adapter must set `async_insert = 0` | `[O E01]`, `[R bin]` |

### 2.2 Repeating an `INSERT` whose outcome is unknown

| Fact | Evidence |
|---|---|
| A non-replicated MergeTree table deduplicates nothing by default: `non_replicated_deduplication_window = 0`; the same block and token twice gives two copies | `[R bin]`, `[R doc]` deduplicating-inserts-on-retries, `[O E02 A]` |
| With a window, a block sent again under the same `insert_deduplication_token` is dropped, whatever its rows: the token alone identifies it | `[O E02 B]` |
| The answer to a dropped block is the same `200` with the same `X-ClickHouse-Summary` (`written_rows` as if written). The client cannot tell from the answer | `[O E02 B]`, `[O E08 A]` |
| The window survives `SIGKILL` | `[O E02 C]` |
| The window is a count of blocks: with window 3, a repeat after 4 other inserts is written again | `[O E02 D]` |
| Without a token, two blocks with equal rows are duplicates of each other: the second is dropped | `[O E02 E]` |
| Among concurrent writers the token is a put-if-absent: 8 writers × 300 tokens, different rows per writer, exactly one block per token | `[O E08 A]` |
| Why: `MergeTreeSink::commitPart` takes the parts lock, names the part (block number), asks the deduplication log, and adds the part, in that one critical section | `[R src]` `src/Storages/MergeTree/MergeTreeSink.cpp` |
| The log's record is written before the part is renamed into place, flushed but not synced (`sync` only on rotation), and start-up loads it without comparing it with the parts. So a server killed between the two leaves a token that is used up with no block: a later `INSERT` under it answers `200` and writes nothing | `[R src]` `MergeTreeDeduplicationLog.cpp`. Not reached by random kills (the window is microseconds); the consequence is simulated in `[O E11]` |
| A repeat also completes materialized views: after `SIGKILL` during a slow view (journal 3, fast target 3, slow target 0) the same `INSERT` gives 3, 3, 3. With `deduplicate_blocks_in_dependent_materialized_views = 0` it gives 3, 6, 6 | `[O E02 F]`; the setting is `1` by default in this version `[R bin]` |

### 2.3 Read-after-write and the order of commits

| Fact | Evidence |
|---|---|
| On one node a `SELECT` on another connection, sent after an `INSERT` was acknowledged, saw it: 0 misses of 9 000 | `[O E03]` |
| Block numbers follow the order of commits, not of starts: a large `INSERT` that started first and committed last got the larger number; the small one was visible meanwhile. My first hypothesis was the opposite and the experiment refuted it | `[O E06]`; the number is assigned in `commitPart` under the parts lock `[R src]` |
| `_block_number` of a row survives merges when the table has `enable_block_number_column = 1` (default 0) | `[O E08 B]`, `[R bin]` |
| The recommended design does not depend on block numbers: it numbers its commits itself. They remain usable for an audit | section 5 |
| Several table expressions of one statement are not promised one common instant. Not examined; the design does not rely on it (snapshots are by `seq <= H`) | not verified |

### 2.4 Updates, deletes, `ReplacingMergeTree`, `FINAL`

Table of 2 000 000 rows, one row changed per statement `[O E10]`, Docker:

| Way | Median | Notes |
|---|---|---|
| New version as an `INSERT` (`ReplacingMergeTree`) | 1.9 ms | until a merge, a read without `FINAL` sees both versions (2 rows), with `FINAL` one |
| Point read with `FINAL` | 2.6 ms | `count()` with `FINAL` over the table 4.9 ms, without 1.5 ms |
| Lightweight `UPDATE` (patch parts; tier Production) | 3.7 ms | needs `enable_block_number_column` and `enable_block_offset_column`; visible at once |
| Lightweight `DELETE`, default `lightweight_delete_mode = alter_update` | 31 ms | a mutation of the part: cost grows with the part |
| Lightweight `DELETE`, `lightweight_delete_mode = lightweight_update` | 4.1 ms | patch parts |
| `ALTER TABLE ... UPDATE`, `mutations_sync = 1` | 55 ms | rewrites the column of the part |

`ReplacingMergeTree` keeps only the newest version after a merge, so a reader cannot ask it for "the newest version
not above `H`" once a later version was merged in (inferred from the engine's definition). The design therefore keeps
versions in a plain `MergeTree` and collects old ones itself: every version is still there after a merge into one
part, and a read at an earlier snapshot gives the earlier state `[O E13 C]`.

### 2.5 Full-text index

| Fact | Evidence |
|---|---|
| The `text` index is generally available from 26.2; `enable_full_text_index = 1`, tier Production. `support_phrase_search` of the index is marked experimental | `[R doc]` mergetree-family/textindexes, `[R bin]` |
| `hasAllTokens(body, [...])` through the index, with skip indexes off, and as a scan with `hasToken` give the same 81 of 400 000 chunks: the index is exact | `[O E04 B/C]` |
| The plan reads the index directly (`__text_index_body_text_hasAllTokens_…` as the prewhere column); 4.9 ms against 81 ms without it (Docker; 5.8 against 62 native) | `[O E04 B, G]` |
| No stemming and no stop words: `run` does not find `running`. `stem()` exists behind `allow_experimental_nlp_functions`, tier Experimental | `[O E04 D]`, `[R bin]` |
| Case is folded only if the index is given `preprocessor = lower(body)` | `[O E04 D]` |
| Phrase (`hasPhrase`), OR (`hasAnyTokens`) and negation exist | `[O E04 E]` |
| No function computes a relevance score (nothing like `ts_rank_cd` or BM25 among the functions) | `[O E04 F]` |
| The library's lexical page (scope by audience and flags, best chunk per source, exact total, order by score then base64url id) is one statement: 70 to 85 ms on 100 000 sources, most of it the scope | `[O E04 H]` |

What `PostgresRetrieval` runs today: `ch.document @@ websearch_to_tsquery('english', ?)` over a `tsvector` with a GIN
index, ranked by `ts_rank_cd`. Reproducible in ClickHouse: which chunks hold all words, exactly. Not reproducible:
English stemming and stop words, the `websearch` syntax as PostgreSQL parses it, and the rank.

### 2.6 Vector similarity index

| Fact | Evidence |
|---|---|
| `vector_similarity('hnsw', 'cosineDistance', N)`: the enabling settings are tier Obsolete (always on); all vectors of the column must have the index's dimension | `[R bin]`, `[R doc]` mergetree-family/annindexes |
| Recall against the exact scan, 120 000 vectors of 64 dimensions, 20 queries: 0.99 mean for the nearest 10 (worst 0.90) and for the nearest 100 (worst 0.97); 5 ms against 25 ms (Docker; 7 against 33 native) | `[O E05 B]` |
| A `LIMIT` above `max_limit_for_vector_search_queries` silently uses the exact scan. The binary's default is 1000; the documentation page says 100 | `[O E05 C]`, `[R bin]`, `[R doc]` |
| With a filter that keeps 1 % of the rows, the default strategy (`vector_search_filter_strategy = auto`) and `postfilter` returned **no row** for every query, where the exact answer has 10. `prefilter` returned the exact 10 | `[O E05 D]` |
| The library's shape (nearest chunk per source from 4 chunks per window slot) gives 99 of the exact 100 sources, in another order | `[O E05 E]` |
| The index is rebuilt for a merged part; 120 000 vectors of 64 dimensions loaded and indexed in 11 s on 4 CPUs (4 s natively) | `[O E05]`; cost at 768 dimensions and Chronicle's size not measured |

What `PostgresRetrieval` runs today: an exact scan ordered by `embedding <=> ?` below `exactScanChunks`, else an HNSW
scan of `candidatesPerLeg × annChunksPerCandidate` = 4000 chunks with `hnsw.iterative_scan = strict_order`, with the
authorisation inside the scan. In ClickHouse: `ORDER BY cosineDistance(embedding, [...]) LIMIT n` with
`vector_search_filter_strategy = 'prefilter'` (authorisation before the limit, as the port demands) and
`max_limit_for_vector_search_queries` raised to the window.

### 2.7 Many small inserts

1500 inserts of 8 rows, one after another on one keep-alive connection, one thread per statement `[O E03]`:

| Table | Docker 26.10.18.3 (data volume): `INSERT` p50 / p99 | Native 26.10.4.207 (root disk): p50 / p99 |
|---|---|---|
| defaults | 2.2 / 4.0 ms | 1.9 / 7.5 ms |
| `fsync_after_insert`, `fsync_part_directory` | 7.2 / 22 ms | 16.6 / 46 ms |
| deduplication window and token | 2.2 / 3.4 ms | 1.6 / 5.6 ms |
| window, token and `fsync` | 7.3 / 11 ms | 8.5 / 18 ms |
| window, token, two materialized views | 6.7 / 9.7 ms | 5.8 / 8.9 ms |
| read on a second connection after each | 1.8 to 2.1 ms | 1.3 to 2.1 ms |

- Parts: at most 6 active parts were seen at 100 to 250 inserts per second; 1 part per table 20 s after the last
  insert (5 in one view's target). 1803 parts were created per table. Far from `parts_to_delay_insert = 1000` and `parts_to_throw_insert = 3000` `[R bin]`.
  Not measured: hours of sustained commits beside large merges.
- Threads: on the 128-core host the server derives `max_threads = 64` and `max_insert_threads = 64`, and a one-row
  `INSERT` took 5.6 ms inside the server; 1.5 ms with `max_insert_threads = 1`, 1.3 ms with `max_threads = 1` or
  both. With 4 CPUs (Docker): 2.0 ms and 1.5 ms `[O E14 C]`. It is neither the build nor the disk: the official
  binary run natively was as slow, and a tmpfs data directory changed nothing (two ad-hoc runs, not kept). The
  adapter sets both to 1 on commits and point reads; E03, E11 and E13 do.
- Width: 8 rows into a table of 307 columns cost 13.6 ms (Docker) against 2.2 ms for 3 columns `[O E13 E]`. `control`
  must stay narrow.

### 2.8 The HTTP interface

| Fact | Evidence |
|---|---|
| A client that stops waiting does not stop the `INSERT`: after a 1 s client timeout the source had 3 rows and the view target 0; 4 s later 3 and 3 | `[O E07 A]` |
| A body shorter than its `Content-Length`, and a chunked body that ends at a row boundary without the final chunk, insert nothing (also with `wait_end_of_query = 1`) | `[O E07 B-D]` |
| A refusal is an HTTP status with `X-ClickHouse-Exception-Code` (500 with code 469 for a violated constraint, 395 for `throwIf`) | `[O E01, E08]` |
| A `String` holds any bytes; NUL, a quote, a backslash and a newline came back unchanged through `JSONEachRow` | `[O E13 F]` |
| A statement parameter (`param_x`) of type `String` is read in the escaped (TSV) form: a newline in it must be sent as `\n` | `[O E13 D]` (the first run failed with code 457) |
| An error that occurs after the answer's headers were sent is reported in the body; `http_wait_end_of_query` (default 0) buffers the answer so that the status tells | `[R doc]` interfaces/http, `[R bin]`. Not tried |

### 2.9 Experimental transactions

| Fact | Evidence |
|---|---|
| Experimental; needs Keeper; Atomic database and non-replicated MergeTree only; not in ClickHouse Cloud | `[R doc]` guides/developer/transactional; `implicit_transaction` is tier Experimental `[R bin]` |
| They work over HTTP with a `session_id` on a server with an embedded Keeper and `allow_experimental_transactions` | `[O E09]` |
| A session that is **not** in a transaction reads the rows of an open transaction of another session. A session inside its own transaction does not. My hypothesis was that no one does | `[O E09 A]` |
| Atomic over two tables under `SIGKILL`: 4 kills at random moments, both tables always held the same keys, all acknowledged commits present (65 in Docker, 45 native) | `[O E09 B, C]` |
| `BEGIN` + 2 `INSERT` + `COMMIT`: 50 ms median (Docker), 52 ms (native), against 4.5 ms and 11.6 ms for the two inserts alone | `[O E09 D]` |
| Two transactions that insert the same key both commit: no uniqueness, no conflict between inserts | `[O E09 E]` |
| Inside a transaction a lightweight `UPDATE` is `NOT_IMPLEMENTED` (code 48), a lightweight `DELETE` failed with a serialization error against a merge (code 341), `ALTER ... UPDATE` was accepted | `[O E09 F]` |

## 3. The guarantees the ports need

| Guarantee | Where the port states it | Mechanism in the recommended design |
|---|---|---|
| A change of several stores is atomic | `RetrievalUnit` ("Unit of work"); `ItemRepository` ("Commit"); `ChatStore.transaction`; `AccountStorage` (README table); `MetadataTxn.put`/`delete`; `SearchStore`; `RootBindingStore.initialize`; `RootMigrationUnit.finish` | all row versions of the unit in one block of `control` (5.2); large rows staged and referenced (5.7) |
| No reader sees a part of a unit | the same; `Pending`, `HistoryRead`, `RoomSummary` ("one state of the store"); `RetrievalUnit.search` ("all of one state of the index") | snapshot `H`: every statement filters `seq <= H` (5.5) |
| Durable when the effect ends | `RetrievalStore.unit`; `ItemRepository` ("durable when the effect ends"); `AccountStorage`; `HaystackStorage` ("stays done") | synchronous `INSERT`, `fsync_after_insert`, `fsync_part_directory`; acknowledgement only after the read-back (5.2) |
| Compare-and-set | `ItemRepository` ("of several that expect the same revision exactly one writes"); `RootMigrationUnit.finish`; `RootBindingUnit.adopt` | the unit reads at `H` and lands only in slot `H+1`: nothing committed in between (5.2, invariant I6) |
| Uniqueness | `ChatTransaction` (the list of refused writes); `AccountStore` (session and token by id and by secret); one job per head; one receipt | a read at `H` inside the unit, then the same compare-and-set |
| Idempotent writes | `ItemRepository` (recorded outcome per identity and request id); `postByRequest` | a ledger row in the same block as the write |
| Mutual exclusion | `ChatTransaction.lockRoom`, `lockParticipants`; `AccountSessions.lockOwners`; `Metadata` ("quota lock"); `RootMigrationStore.exclusive` | in a process: the writer queue; between processes: no waiting, the later commit is refused (5.4, 6) |
| Claims with leases and fences | `RetrievalUnit` ("Jobs and claims") | fence and lease in the job's row; the commit carries the lease as `valid_until`, checked by the server (5.6) |
| One clock for leases | `RetrievalUnit.claim` ("the store's clock") | `now64()` of the server, read with the snapshot |
| A total order | `ChatTransaction.appendMessage` (head plus one); item revisions without a gap | the slots: one linear chain of headers (I3) |
| Read your own writes inside a unit | every unit-of-work port | overlay (5.5) |
| Exact lexical matches, scope before limits | `RetrievalUnit` ("Scope", `search`) | text index, exact (2.5); scope in the same statement |
| Nearest sources under a scope | `RetrievalUnit.search` | exact or HNSW with `prefilter` (2.6) |
| Bytes kept as written, NUL included | `RetrievalUnit` ("Sources"); `AttributeValue` | `String` columns (2.8) |
| Order of ids by base64url bytes | `RetrievalUnit` ("Order") | `ORDER BY base64URLEncode(id)`: no padding, bytewise `[O E13 F]` |

## 4. Candidate designs

| | A. Journal, derived tables by materialized views | B. State in memory, ClickHouse as journal | C. Experimental transactions | D. Slot log with versioned rows (recommended) |
|---|---|---|---|---|
| Commit point | the journal part | the journal part | Keeper's commit record | the block in `control` |
| Atomic for readers | **No**: the journal is readable before the views' targets `[O E01 F]`. Needs an "applied up to" mark and versions in every derived table | yes (reads are in memory) | only for readers that are themselves in a transaction `[O E09 A]` | yes: one block, snapshots by `seq` |
| Crash recovery | repeat the `INSERT` with its token: views converge `[O E02 F]`; depends on `deduplicate_blocks_in_dependent_materialized_views` staying 1 | replay the journal at every start (snapshots needed to bound it) | none needed `[O E09 C]` | none: unreferenced rows are invisible |
| Compare-and-set, uniqueness | not given: needs the slot token anyway | in memory, one process only | not given `[O E09 E]`: needs our own serialisation anyway | the slot token |
| A second process | can write a second journal entry for the same state unless slots are added | cannot exist: its memory is another state | allowed; no conflict detection between inserts | allowed; refused at the slot, detected by the read-back |
| Reads use ClickHouse's indexes | yes | **no**: text and vector search in the JVM | yes | yes |
| Write latency (this host) | 6.7 ms without `fsync` for a journal and two views `[O E03]` | one `INSERT` | 50 ms `[O E09 D]` | one `INSERT` and one read |
| Keeper | no | no | **yes** | no |
| Chronicle (tens of GB, long publications) | fits | **does not fit in memory** | long transactions hold parts invisible; lightweight updates unsupported inside `[O E09 F]` | fits: staged tables and one small switch |
| Status in 26.10 | production features | production features | experimental, not on replicated tables, not in Cloud `[R doc]` | production features |

B is the smallest thing that would pass the contract suites, and it is what the in-memory implementations already
are plus a log. It is "fully on ClickHouse" in name only and ends where Chronicle begins. C does not remove the need
for our own compare-and-set, so it adds Keeper and 50 ms for nothing the slots do not already give. A and D share the
commit point; D removes A's second step by putting the rows themselves into the committed block.

## 5. Recommendation

### 5.1 Tables

Per service one database.

```sql
-- Lost when the server restarts: a writer must register again, which it does only together with reading the head.
CREATE TABLE incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0;

CREATE TABLE control(
  seq UInt64,                      -- the slot of the unit that wrote the row
  kind LowCardinality(String),     -- the logical table: 'commit', 'item', 'source', 'job', 'session', ...
  key String,                      -- the logical row's key
  deleted UInt8,
  body String,                     -- the logical row in the service's codec
  -- a small, fixed set of typed columns for what ClickHouse itself must filter or order by (scope, due time, ...)
  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
  -- the header of the unit, repeated on its rows
  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
  CONSTRAINT registered CHECK joinGet('<db>.incarnation', 'ok', writer) = 1,
  CONSTRAINT not_stale  CHECK issued_at >= now64(3) - INTERVAL 60 SECOND,
  CONSTRAINT lease      CHECK valid_until >= now64(3))
ENGINE = MergeTree ORDER BY (kind, key, seq)
SETTINGS non_replicated_deduplication_window = 100000, fsync_after_insert = 1, fsync_part_directory = 1,
         enable_block_number_column = 1, enable_block_offset_column = 1;
```

Not partitioned (one block must be one part). Narrow on purpose (2.7). The last two settings are what lightweight
deletes in `lightweight_update` mode need (5.8). Experiment 13 reads these two statements from this file and runs
them as written `[O E13 G]`. Beside it, per kind of large data, an
append-only table with its own order and indexes, whose rows carry a *stage* id and never change:
`head_chunks(namespace, source, stage, ordinal, chunk_id, body, provenance, INDEX … TYPE text(…))`,
`vectors_<dimension>(namespace, stage, ordinal, digest, embedding Array(Float32), INDEX … TYPE vector_similarity(…))`,
Chronicle's passages and raw streams. A stage is visible only while a `control` row names it.

### 5.2 The commit protocol

**States of a unit of work.** `Open(H, stamp)` → `Staging` → `Committing(k)` → `Committed(k)` | `Conflict` |
`NotCommitted(reason)`, with `InDoubt(k)` between `Committing` and the last three.

1. **Open.** One statement returns the head `H` (the `seq` of the newest header: `SELECT seq FROM control WHERE
   kind='commit' ORDER BY key DESC LIMIT 1`, 4.7 to 5.3 ms over 1 000 000 headers in the wide test table `[O E13 A]`)
   and the server's clock `stamp`. The writer checks that the headers since its last known head form a chain; a break
   is a fault that stops the service (fail fast), never a state to continue from.
2. **Work.** Reads are at `H` (5.5). Writes go to the unit's overlay. Large rows are inserted into their tables under
   a fresh stage id as they are produced (plain `INSERT`s, any number, no token needed).
3. **Commit.** If the overlay is empty, the unit ends without a commit: a unit that changes nothing costs no slot. Else
   one block: the header (`kind='commit'`, `key` = `k` in 20 digits, `seq = k = H+1`, `prev = H`, a fresh `commit_id`,
   `issued_at = stamp`, `valid_until` = the earliest lease the unit relied on, else the far future) and one row per
   changed logical row (`seq = k`, the new `body`, or `deleted = 1`). Sent as one `INSERT … FORMAT JSONEachRow` with
   `insert_deduplication_token = 'slot-<k>'`, `async_insert = 0`, `insert_deduplicate = 1`, `max_threads = 1`,
   `max_insert_threads = 1`, `max_execution_time` bounded. The block must stay below 1 048 449 rows and 256 MiB
   `[O E14 B]`; the adapter counts both and refuses a larger unit (it belongs in a staged table).
4. **Read-back.** `SELECT commit_id FROM control WHERE kind='commit' AND key=<k>`:
   - the unit's `commit_id`: `Committed(k)`; acknowledge;
   - another one: `Conflict` (another writer holds the slot); the unit fails with the store's failure
     `conflict-with-writer`;
   - nothing: the token is used up without a block (2.2). Take `k+1` with the same `prev` and repeat step 3.
5. **Refusals by the server** (HTTP 500, code 469, the constraint's name in the text): `lease` → `NotCommitted`,
   the port's `stale-claim`; `not_stale` → `NotCommitted`, the unit took longer than the bound; `registered` → the
   server restarted: register, then read the slot (step 6).
6. **Unknown outcome** (timeout, reset, any other error): `InDoubt(k)`. Repeat the *same* block under the same token
   until the server answers; at most one attempt lands `[O E11]`. If a repeat is refused (`lease`, `not_stale`), an
   earlier attempt may still land, so close the slot: read it; if empty, insert a *void* header under the same token
   and read again. The slot then holds the unit's commit (`Committed`) or the void header or another writer's commit
   (`NotCommitted`). After `registered` no earlier attempt is still running (they died with the server): read the
   slot once; the unit is `Committed` or `NotCommitted`.

While a unit is in doubt the process starts no other writing unit. If the unit's deadline passes first, the effect
fails with `outcome-unknown` and the resolution continues.

**Invariants.**

- I1. A block of `control` is one header and the row versions of one unit, all with the header's `seq`.
- I2. A slot holds at most one block.
- I3. The headers form one chain: each names as `prev` the header before it; slots that are used up or void may lie
  between. `H` is the newest header.
- I4. The state at `H` is, per `(kind, key)`, the version with the greatest `seq <= H`, unless it is `deleted`.
- I5. A staged row is visible only through a version in the state at `H` that names its stage. It was inserted before
  that version's commit and is deleted only after no version within the retention horizon names it.
- I6. A unit that committed in slot `k` with `prev = H` read the state that immediately precedes its own: its reads
  and its writes are one serial step. (Two headers cannot name the same `prev`: the second writer would have to find
  the first one's slot empty at its read-back, which read-after-write excludes `[O E03]`.)
- I7. A block lands only while its `valid_until` is not past, its `issued_at` is not older than the bound and its
  writer has registered with this incarnation of the server.

**I2 holds for every block that can still arrive**, given I7: a block for slot `k` was stamped at most 60 s before
the server accepted it, so slot `k`'s token was recorded at most 60 s plus one statement earlier, and the window of
100 000 blocks covers that at any rate these services reach (250 commits per second was the most measured). After a
restart the deduplication log may have lost its last records (not synced per record, 2.2); `registered` then refuses
every block stamped before the restart.

### 5.3 What a crash leaves, step by step

| Crash | State left | What happens next |
|---|---|---|
| Writer process, before the commit `INSERT` was sent | staged rows without a reference | invisible (I5); collected later |
| Writer process, after the `INSERT` was sent | the block lands or not, whole | callers got no answer; any writer's next unit reads the head. A caller that repeats an idempotent request (Haystack's request id, Blabber's) gets the recorded outcome |
| Server, before the part is added | nothing `[O E01 C]`; perhaps a used-up token `[R src]` | the writer registers again, reads the slot: empty, `NotCommitted`; the slot is skipped by the next unit if its token is used up `[O E11, forced]` |
| Server, after the part is added, before the answer | the block `[O E01 D]` | the writer registers again, reads the slot: its `commit_id`, `Committed` `[O E11]` |
| Server, during a staged `INSERT` | whole staged blocks or nothing | the unit fails; unreferenced rows |
| Power loss | acknowledged commits are on the device if `fsync_after_insert` and `fsync_part_directory` do what their descriptions say `[R bin]`; **not tested** | as a server crash; `registered` covers the lost tokens |

There is no redo and no undo: `control` has no derived copy, and nothing is written in place.

`[O E11]`: two writers that share nothing but the table, a reader, 6 `SIGKILL`s of the server at random moments, on
both servers. In Docker every one of 2 009 reader snapshots summed to the constant total; all 823 units reported
committed were present and none of the 822 conflicts or 12 "not committed" (natively: 1 874 snapshots, 471, 469,
11); one header per slot; one chain; replaying the journal rows gave the balances. 6 and 9 `INSERT`s had an unknown
outcome and were resolved; no slot was found used up and no void header was needed. The branches the kills did not reach (answer lost, repeat refused, void header,
used-up token) were then each forced once on a live server.

### 5.4 A stale writer and a second process

A writer is stale when the head moved after it read `H`. Its block goes to slot `H+1`, which is taken: the token
drops it, the read-back shows another `commit_id`, the unit fails. A writer that slept for longer than the bound, or
through a restart of the server, is refused by the server before the token is even asked (I7) `[O E11]`. Nothing
needs to know which process "is the writer"; there is no leader, no epoch and no lease on writing.

So a second process breaks nothing. What it costs: every commit of one process invalidates the units the other has
open. Two writers that both commit as fast as they can lost half their units to each other `[O E11: 823 commits,
822 conflicts]`. `migrate` beside `serve` is harmless (a handful of commits). A stand-by that serves the writable API
beside the main process is correct and fails a share of its units in proportion to the load.

The remedy, if that share matters, is validation instead of refusal: the adapter knows every key and range a unit
read; when the slot was taken, it reads what the winner wrote (`SELECT kind, key FROM control WHERE seq = k`) and, if
nothing the unit read is among it, sends the same rows for the next slot. `work` still runs once. This is an
extension, not part of the first implementation.

Inside one process, units that may write run one at a time, in the order they arrive, as the in-memory
implementations run them. Units that only read do not queue (5.5), provided the port says they only read (6, P3).

### 5.5 Reads, and a unit's own writes

- Every statement of a unit carries the unit's `H`: `… WHERE kind = ? AND seq <= H` and then the newest version per
  key (`ORDER BY seq DESC LIMIT 1` for a key: 5.8 to 6.7 ms in the 307-column test table, 2.6 ms with `FINAL` in a
  narrow one; `argMax(…, seq) GROUP BY key` for a set: 19 to 34 ms for 200 000 keys of 3 versions) `[O E13 B, C]`,
  `[O E10]`.
- Staged tables are read through the stages the state at `H` names:
  `… FROM head_chunks WHERE (source, stage) IN (<heads in scope at H>)`.
- Own writes: point reads look in the overlay first. Set reads pass the overlay's rows in the statement and take the
  newest version over both: `… FROM (SELECT … FROM control WHERE … AND seq <= H UNION ALL SELECT … FROM
  format(JSONEachRow, '<structure>', {overlay:String}))` `[O E13 D]`. Own staged rows are already in their tables
  and are reached through the overlay's row that names their stage.
- A snapshot is usable for a bounded time (the unit's deadline, below the retention horizon of 5.8); a statement
  carries the deadline as a server-side check.
- Lexical and semantic queries: section 2.5 and 2.6. The semantic leg uses `prefilter`.

### 5.6 Claims and leases (`RetrievalUnit`)

The job is a logical row: state, fence, attempts, run, earliest retry, `lease_until`, preference epoch.

- `claim`: reads the due jobs at `H` with the server's clock `stamp` (queued and past their retry time by the
  caller's `now`; or running with `lease_until < stamp`, or with a changed preference epoch); takes the first source
  by id; writes the job with `fence + 1`, `attempts + 1`, `lease_until = stamp + leaseSeconds`. Two claimers in two
  processes both try slot `H+1`; one lands; the other's `claim` fails with `conflict-with-writer` and its worker
  asks again. In one process they are in the queue.
- Every call with a claim (`renew`, `accepted`, `accept`, `publish`, `fail`, `requireCurrent`) reads the job and the
  source at `H` and compares fence, run, epoch, version, profile, eligibility, expiry, preference epoch, and
  `lease_until > stamp`. A call that writes commits with `valid_until = lease_until`: the server refuses the block if
  the lease ended before it landed (`lease`), and I6 says nothing else changed between the check and the commit.
  That is the guarantee the Chronicle inventory asks for in 7.2: "none of those can change between the check and the
  write".
- `accept`: vectors go to `vectors_<dimension>` under the job's stage; the commit adds a row "ordinals a to b of job
  J accepted, digests …". Immutability and `conflict` are decided against those rows at `H`.
- `publish`: a row change only: the source's `published` names the job's stage. Nothing is copied, so a lease cannot
  end during a large insert, and the port's "all or nothing" is one block.
- `renew` is a commit like any other and waits in the queue behind at most the unit that is running. If Chronicle
  needs a bound that does not depend on the queue (inventory 7.3), renewals can leave the log: an append-only table of
  `(job, fence, until)` rows, the newest of which is the lease. A renewal for an old fence is harmless, since
  currency is the fence. Not prototyped.

### 5.7 Large units: Chronicle's publications

A generation is written as today, in batches: each batch is a plain `INSERT` into a staged table under the attempt's
stage id, outside the writer queue, in parallel if wanted; a small unit records the resume point. A superseded
attempt's late rows land under its own stage id, which nothing will ever name: no advisory lock is needed to keep
them out. The switch is one small unit: the rows of the generation, lineage, counts, retirement queues, `published`
and the job, in one block. Every reader moves from the old generation to the new one at one `H`.

### 5.8 Deletion and collection

A logical delete is a version with `deleted = 1`. Purge and cascade are one block of such versions (one per derived
logical row; the staged rows become unreferenced with it). Physical removal is maintenance and no part of any
commit: versions superseded for longer than the retention horizon (by the server's clock), void headers, and staged
rows no live version names, removed by lightweight `DELETE` in `lightweight_update` mode (4.1 ms per statement,
2.4) or by `ALTER … DELETE` in bulk. The rule that keeps it safe is time, not coordination: no unit uses a snapshot
older than its deadline, and nothing is removed until it has been invisible for twice that. Not prototyped.

### 5.9 Cost

Per writing unit, on this host: the opening read (2 to 5 ms), its reads (2 to 7 ms each), the commit `INSERT` (2.2 ms
without `fsync`; 7 ms with it on the data volume, 8.5 to 17 ms on the root disk), the read-back (2 ms). The prototype,
which opens a TCP connection per request, measured 14.2 ms p50 and 25.5 ms p99 per commit in Docker and 28.4 ms
p50, 90.8 ms p99 natively on the root disk `[O E11]`. One queue per service: 50 to 100 writing units per second.
PostgreSQL commits concurrently; this does not. The lever, if needed, is to commit several queued units in one block.

### 5.10 A replicated cluster

Not built and not tested. What is known:

- `ReplicatedMergeTree` deduplicates by default through Keeper: `replicated_deduplication_window = 10000` blocks and
  `replicated_deduplication_window_seconds = 3600` `[R bin]`. On one node with an embedded Keeper the token was again
  a put-if-absent (100 slots, 8 writers) and a read after an acknowledged `INSERT` saw it (500 of 500); an `INSERT`
  cost 13.5 to 20 ms `[O E12]`. That is one replica: it says nothing about lag or quorum.
- Read-after-write across replicas needs `insert_quorum` with `select_sequential_consistency`, or all statements of a
  service on one replica. The settings exist, tier Production `[R bin]`; not tried.
- `incarnation` is a table of one server. On a cluster the restart fence must be per replica or replaced.
- "The store's clock" becomes the clock of the replica that answered.
- Experimental transactions do not exist there `[R doc]`.

The slot protocol itself (one block, a token, a read-back) carries over; its cost and the read path change.

## 6. What the design demands of the ports

Sentences the design cannot keep as written, or keeps only at a cost. Each with a proposal.

| # | Port, sentence | Problem | Proposal |
|---|---|---|---|
| P1 | `RetrievalStore.unit`: "absent when it fails, whether `work` threw or the store could not run or finish the unit". `SearchStore`: "durable together when its effect succeeds, or not at all". `ChatStore.transaction`, `Metadata.transaction` and `AccountStorage.transaction` speak only of a `work` that fails (kept: such a unit never commits) and are silent on a store that fails | When the commit's `INSERT` was sent and the server stops answering, the adapter cannot say "absent" before the unit's deadline (5.2, step 6). PostgreSQL cannot either when the connection dies during `COMMIT` (inferred, not tested) | Say everywhere what `ItemRepository` already says: a failure of the store itself "leaves the outcome unknown (the whole commit, or nothing)", with a fixed code (`outcome-unknown`) through `failureCode` / `afterCommit` |
| P2 | `ChatTransaction.lockRoom`: "locked against every other `lockRoom` … until the transaction ends"; `AccountSessions.lockOwners`; `ItemRepository`: commits of one item "are decided one after another"; `RootMigrationStore.exclusive`: "Another unit waits for it" and "no other unit of work of the store reads or writes the binding meanwhile" | In one process: kept, by the queue. Between processes nothing waits: the later unit fails with `conflict-with-writer`, also when it touched other rows. Reads by another process cannot be excluded at all | State exclusion as its effect: "of two units that …, one takes effect after the other, or one fails with the store's conflict". For `exclusive`: "no other unit commits a change of the binding meanwhile; a unit that read it and commits later is refused" |
| P3 | Every unit-of-work port (`RetrievalStore.unit`, `ChatStore.transaction`, `AccountStorage.transaction`, `Metadata.transaction`, `SearchStore.transaction`) | None says whether a unit only reads. The adapter must then queue every unit, and a search holds the queue while it runs | Add a read-only entry point to each (`read[A](work)`), or a flag. Reads then run on snapshots, in parallel |
| P4 | `HaystackStorage.background`: "so that requests and the reload of the accounts never wait behind the worker"; `Metadata.background`; `SearchStore.indexing` | The worker's units share the one queue. Its vectors do not (they are staged), but each `claim`, `accept`, `publish` is a unit in front of requests | Reword to a bound: "wait behind at most one unit of the worker". The conditional wording ("where the backend separates one") already allows it |
| P5 | `HaystackStorage.migrate`: "refused … and left unchanged", "All or nothing". `RootBindingStore.migrate`: "takes effect completely or not at all" | A layout change is several statements (`CREATE TABLE`, `ALTER … ADD COLUMN`) and I found no way to make them one (the transactions page names none; not tested). A failed run leaves tables or columns behind | "For every reader nothing changes and the layout version stays; what a failed run created is kept and used by the next". Migrations are written as repeatable steps and one commit of the version row |
| P6 | `RootMigrationStore`: "the store must show no other client connected to it: `migration-active-clients`" | HTTP has no connected clients; the server knows running statements and the sessions registered since its start, not who is alive | Replace the sample by a fence: the migration's first commit raises a store epoch that every writer's block must name (a fourth `CHECK`, not tried), so an older process cannot commit afterwards. Stronger than a sample. `RootMigrationDatabase`'s "name and number the store has for itself" can be the database's name and UUID (the `default` database is Atomic and has one: an ad-hoc query, not a result file) |
| P7 | `RetrievalUnit`: "not expired at the query's own `now` (compared exactly, no rounding)", `EpochSeconds(BigDecimal)` | The widest decimal has 76 digits. `Decimal(76, 38)` compared exactly 1e-38 apart `[O E13 F]`; a value with more than 38 fractional digits or above 10^38 cannot be stored | Bound `EpochSeconds` in the port (digits before and after the point), as `Vectors` and the lease already are bounded |
| P8 | `RetrievalUnit.search`: "hits are ordered by score"; the Chronicle inventory 4.12 (ranking, `websearch` syntax, stemming as observable results) | The port leaves words and scores to the store, so no sentence breaks. But ClickHouse has no rank function and no stemming in the index: scores will be a count of matched words and `run` will not find `running` | Owner decision Q254 has to accept store-defined matching and ranking, or the adapter must stem at projection and query time with a library of its own |
| P9 | `RetrievalUnit.search`: the semantic leg "(a store may find them through an approximate index where it says so, and then miss some)" | Kept. But the miss ClickHouse offers by default under a scope is total (2.6) | The adapter documents: `prefilter` always; the window above 1000 needs `max_limit_for_vector_search_queries` |
| P10 | All "durable when the effect ends/succeeds" sentences | Kept only with `fsync` of every part: 5 to 15 ms per commit here, and not tested against power loss | Owner decision (Q1) |
| P11 | `ChatTransaction.seen`, `touch`, `markRead` ("Takes no lock on the room"); `reattach` ("a pull, which holds no room lock, …") | Not false. But every pull of every participant becomes a commit in the service's one queue: the dominant write load of Blabber, at 10 to 15 ms each | Say that acknowledgements are monotone and may be recorded late, so that the adapter can commit several in one block; or accept the cost |
| P12 | `HaystackStorage.initializeProjection`: "Item by item, each with its projection in one unit of work" | One commit per item whose projection changes: 10 000 items are 2 to 3 minutes of start-up after a policy change. Items whose projection is unchanged cost a read only | Allow a bounded batch of items per unit |
| P13 | `Metadata` (Scaladoc): "Lock order: root lease -> process exclusion -> quota advisory -> artifact rows -> receipts/grants" | Names PostgreSQL's mechanisms in a port (rule R2) | "Mutators run one after another; a quota sum or a session count is of the state the mutator writes to" |
| P14 | `RetrievalUnit.claim`: "measured on the store's clock" | Kept on one node. On a cluster it is one replica's clock | Nothing now; a note for the replicated case |
| P15 | Chronicle inventory 7.1: "a claimer never waits for another claimer, for an ingest or for a publication"; 7.3: a renewal's latency "bounded independently of every other load on the store" | In a process a claim or a renewal waits behind the unit in front of it (publication batches are not units). ClickHouse has no reserved lane: a stalled server delays renewals with everything else | 7.1: "waits at most for one short unit; between processes it never waits and may be refused". 7.3: the bound is the queue's; or renewals outside the log (5.6) |

Not a sentence but a consequence for callers: a unit can now fail with `conflict-with-writer` when another process
committed first. Workers and request handlers must treat it as they treat a transient database failure today.

## 7. Tests

**The ClickHouse leg of the contract suites.** The suites are munit: an abstract suite, `OnMemory` and `OnPostgres`
traits over a `Backend` (`shared/retrieval-postgres/src/test/.../RetrievalBackends.scala`). Add `OnClickHouse` with a
`ClickHouseBackend` that implements the same three operations (`index`, `choose`, `endLeases`: a commit that sets the
running jobs' `lease_until` into the past), in a module of its own (`retrieval-clickhouse`) so that the PostgreSQL
module keeps its dependencies. The endpoint comes from the environment (`…_TEST_CLICKHOUSE_URL`), as
`CHRONICLE_TEST_JDBC` does; under the runners and the Nix checks a missing variable fails the suite (rule R4). Each
suite creates a database of its own on the server, so suites can run in parallel on one server; the rule "one suite
at a time per database" stays true.

**A Nix check that owns its server.** `nix/tests/with-owned-clickhouse.py`, the counterpart of
`with-owned-postgres.py`: a private temporary directory, free loopback ports, `clickhouse server -- --path=…
--http_port=… --listen_host=127.0.0.1`, wait for `SELECT 1`, export the URL, run the bounded command, kill, remove.
`chlab.NativeServer` in the experiments directory does exactly this in 40 lines, and all 14 experiments pass against
the nixpkgs binary run that way, Keeper included (`results/native/`). The embedded configuration is enough (user `default`, no
password, loopback only); a `config.d` directory beside it is read. Costs: the package's closure is 1409 MiB, the
binary 781 MB; the server answers its first statement about 1 s after its start (three ad-hoc starts: 0.8 to 1.0 s).
**Not verified:** inside the Nix build sandbox (it needs TCP on loopback, where
the PostgreSQL fixture uses a socket).

**Development from Docker.** Two ways to get the same environment variable:

| | Runner script | `distage-framework-docker` `ContainerDef` |
|---|---|---|
| What it is | `scripts/with-clickhouse-docker.sh COMMAND…`: `docker run` of the image pinned by digest, `-p 127.0.0.1::8123`, limits, wait, export the URL, run, remove. `chlab.Server` is this, in Python | the container as a node of a distage object graph, started and reused by the test JVM |
| `build.sbt` | nothing | `distage-framework-docker` 1.2.25 in `Test` of each module with a ClickHouse leg (the services already have `distage-core`, `-extension-plugins`, `-framework-api` 1.2.25); for its intended use also `distage-testkit-scalatest` |
| `deps.lock.json` | nothing | regenerated: it has 642 artifacts and none of docker-java, scalatest, distage-testkit or distage-framework-docker today (read 2026-11-30) |
| Suites | unchanged: munit, endpoint from the environment | `ContainerDef` is made for distage-testkit specs (scalatest), which inject and memoize the container. From munit it has to be driven by hand (build an injector in a fixture, hold the resource for the suite), which keeps the dependency and loses the reuse; or the suites move to distage-testkit, which rewrites every suite of step 1. Not tried |
| Nix checks | the same variable from `with-owned-clickhouse.py` | no Docker daemon there: the suites need the environment path anyway, so there are two mechanisms |
| Behaviour to know | none | a matching running container is reused across test processes by default, and a failed availability check cancels the tests instead of failing them (read in the izumi skill, section 4.3; not tried). The first is hostile to tests that kill the server, the second to the rule that store-backed cases never skip |
| Same server as the checks | no (image 26.10.18.3, nixpkgs 26.10.4.207) unless developers also use the Nix binary | no |

Recommendation: the runner script, and `nix develop` shells that offer the Nix binary through the same script
interface, so that Docker is a convenience and not a second truth. `ContainerDef` becomes worth its cost only if the
suites move to distage-testkit for other reasons.

**Fault injection for the commit protocol.** Three layers:

1. The adapter talks to ClickHouse through one small port (statement in, status, headers and body out). A test
   transport wraps the real one and, per statement, drops it before it is sent, drops the answer after it was sent,
   delays it past the deadline, or sends it twice. The cases are those forced in E11: answer lost and repeated; repeat
   refused by `lease`; void header; used-up token (made by a block whose rows are deleted); `registered` after a
   restart. Fast and deterministic: part of the ordinary suites.
2. Kills: the owned server is killed with `SIGKILL` at random moments under two writers and a reader, and the audit of
   E11 runs after each restart. A minute per run; an on-demand check, or a short one in verify.
3. Bounds: `not_stale` and `lease` are tested with a short bound given through the fixture's table definition, the
   production value is asserted separately, and the assertion keeps its kind (refused after the bound, accepted
   before): the timing rule of `AGENTS.md`.

## 8. The client

**Recommended: ClickHouse's HTTP interface through `http4s-ember-client` and circe**, which every service ships.
What the adapter needs from the wire is small: `POST` with the statement and settings in the query string and rows
as `JSONEachRow` in the body; authentication headers; the status, `X-ClickHouse-Exception-Code` and the text of a
refusal; `JSONEachRow` or `JSONCompact` back. No session, no temporary table, no server-side state between
statements: the protocol of section 5 is stateless on purpose, which is what makes a lost connection harmless.
Everything in the experiments went over this interface from 150 lines of Python (`chlab.py`). To be careful about:
a client timeout does not cancel (2.8); string parameters are escaped as TSV; errors after the headers (set
`http_wait_end_of_query` for bounded answers, not tried); numbers above 2^53 in JSON (`UInt64` came back as numbers
in `JSONCompact`; circe parses them exactly, to be pinned by a test).

**Against: the vendor's Java client.** `com.clickhouse:client-v2:0.11.2` (released 2026-11-14) declares 19 compile
dependencies, among them Apache HttpClient 5, `zstd-jni` (a JNI library), `lz4-java`, Guava, four commons libraries,
RoaringBitmap and ASM `[R mvn]`. `deps.lock.json` (read 2026-11-30) has no ClickHouse artifact, no RoaringBitmap, no
`zstd-jni` and no `commons-compress`; it does hold HttpClient 5, `lz4-java`, Guava, ASM, `slf4j-api` and three of the
commons libraries in some version, and I did not check whether those are on the services' classpath or only on the
build tool's. The services are built as GraalVM native images with `--no-fallback` (`nix/pkg/services/native.nix`).
A JNI library needs its native part and its metadata in such an image, and a second HTTP stack beside ember is
weight the images do not carry today. That is an inference from the dependency list: **no native image was built
with either client.** What the vendor client would add (binary formats, compression, pooling) matters for bulk
loads, not for blocks of a few rows; Chronicle's staged batches may want `RowBinary` later, which the HTTP interface
also takes.

## 9. Open questions for the owner

| # | Question | Options | Recommendation |
|---|---|---|---|
| Q1 | Durability of a commit | (a) `fsync` of every part: 5 to 15 ms more per commit on this host; (b) process-crash durability only: a power loss may lose or damage the last parts | (a). It is what PostgreSQL gives today. Test it against a power cut before production |
| Q2 | Target deployment | single node, self-hosted; replicated; managed | Decide before step 2 starts. This design assumes single node, self-hosted. Replicated changes cost and reads (5.10); managed is unexamined |
| Q3 | More than one process per service | (a) stand-by processes do not write (forward or read only); (b) they write and lose a share of their units; (c) validation of read sets in the adapter | (b) for `migrate`, (a) for Chronicle's `serve-standby` now, (c) only if measured need |
| Q4 | Read-only entry points on the unit-of-work ports (P3) | add them; or queue every unit | Add them, before the adapters are written |
| Q5 | "Outcome unknown" as a failure every port may raise (P1), and `conflict-with-writer` | adopt; or keep "absent when it fails" and block until resolved | Adopt |
| Q6 | Lexical matching and ranking (P8, Q254) | (a) store-defined: all words, case folded, no stemming, score by matched words; (b) stemming in the adapter | (a), stated in the port's Scaladoc for this store; Chronicle's API names that carry `pg-…` change |
| Q7 | Semantic leg | (a) `prefilter` always; (b) HNSW without a filter when the scope is wide | (a) until measured on Chronicle's size |
| Q8 | Development fixture | runner script; `ContainerDef` | Runner script (section 7) |
| Q9 | Which ClickHouse | the nixpkgs build everywhere; the official image | One version for checks, development and production. nixpkgs has 26.10.4.207, the `26.10` tag is 26.10.18.3 today |
| Q10 | Lease renewals | in the log; or as rows outside it (5.6) | In the log first; decide with Chronicle's slice F |
| Q11 | What drives the move (still not stated in the plan) | — | It decides Q2 and whether 50 to 100 writing units per second per service is acceptable. If the driver is scale of writes, this design is the wrong direction |

## 10. Not verified

- Power loss. Every durability statement beyond a process crash is read, not observed.
- A token used up by a real kill between the log record and the part. Read in the source, simulated, never hit.
- The gap inside the server between the evaluation of the `CHECK` constraints and the commit of the same block: the
  argument for I2 assumes it is short against 100 000 commits.
- A replicated cluster, quorum settings, ClickHouse Cloud.
- The Nix build sandbox; a native image with any ClickHouse client; the http4s adapter itself (nothing in Scala was
  written). No contract suite ran against anything.
- Scale and time: tens of gigabytes; hours of commits beside merges; part counts over days; text index and HNSW build
  time and memory at Chronicle's size and at 768 or more dimensions; the collection of old versions and unreferenced
  rows (5.8), which is designed and not prototyped; renewals outside the log; validation of read sets.
- Whether layout changes can be made atomic; errors after the HTTP headers; `distage-framework-docker` from munit.
- The prototype is two writers in Python threads on one host. It is evidence for the protocol's steps, not for an
  implementation.

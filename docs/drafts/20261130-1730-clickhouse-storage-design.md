# A ClickHouse storage layer behind the storage ports: design and experiments

Step 2 of `docs/drafts/20261130-1135-storage-ports-plan.md` (owner decision Q252), prepared 2026-11-30. This file is a
design and a record of experiments. It contains no production code and changes no existing file. The experiments are
in `docs/drafts/20261130-1730-clickhouse-storage-design/` (`README.md` there lists them with their results).

## 0. Summary

*Corrected by the implementation on 2026-11-30 in five points: section 11. The sections they concern are left as they
were written.*

Revised twice on 2026-11-30 after review. First: the restart branch of the commit protocol (5.2), the staging of
vectors (5.6), what `prefilter` does to the vector index (2.6) and the throughput figure (5.9). Second: staged batches
of a publication (5.7), the cost of a contiguous scope (2.6), and the figures of P11 and P12. Latencies were measured
in two runs; during the second the host had a load average near 100 on 128 cores, and both are given.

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
6. Large data (chunks, vectors, Chronicle's passages) goes to separate append-only tables **before** a commit, each
   staging step under a stage id of its own, and is visible only through a `control` row that names that stage; a
   stage is recorded by at most one committed unit. A crash, a refused commit or a late `INSERT` leaves rows nothing
   names, never a partial or a doubled state.
7. The server itself refuses a stale writer's block through three `CHECK` constraints: session not known to this
   incarnation of the server (a writer takes a fresh session id at every registration), snapshot older than a bound,
   lease ended.
8. Inside a process, units that write run one at a time (a queue). Between processes nothing waits: the later commit
   is refused and its unit fails. A second process (`migrate`, a stand-by) is therefore safe, and slower.
9. Measured on this host, from the opening read to the acknowledged commit, with `fsync`, over two runs: a Haystack
   item commit (8 statements) 42 to 66 ms, a Blabber post (10 statements) 53 to 107 ms, a unit with one read 22 to
   38 ms. One queue carries **roughly 10 to 25 writing units per second** of the kind the services make, 26 to 45 of
   the smallest.
10. The lexical leg uses ClickHouse's text index. The semantic leg under a scope **does not use the vector index**: it
    is an exact scan of all vectors of the table, 0.5 to 1.4 s per GiB of raw vectors on 4 CPUs in the cases
    measured. Only a scope that is contiguous in the primary key and small is cheaper: it is read by one thread, at 2
    to 4 ms per MiB of its vectors (2.6). Not recommended: experimental transactions, a journal with materialized
    views, state in memory (section 4).

**The four facts that constrain the design most** (details and evidence in section 2):

- *An `INSERT` is atomic only as one block of one partition of one table; a materialized view is a second, later
  commit.* Observed (E01, E14): a block killed during its write leaves nothing; a multi-block `INSERT` that fails
  leaves 49 000 of 100 000 rows; a body above 1 048 449 rows or 256 MiB is cut into several blocks; a view's target is
  empty while another connection already reads the source rows, and stays empty after `SIGKILL`.
- *A deduplication token on a non-replicated MergeTree table is an atomic put-if-absent, taken under the same lock
  that assigns the block number and makes the part visible.* Read in `MergeTreeSink::commitPart` (tags
  `v26.10.4.207-stable` and `v26.10.18.3-stable`, identical); observed (E08): 300 slots raced by 8 writers, one block
  each, and each of the 2 400 writers' next reads saw it. It is off by default
  (`non_replicated_deduplication_window = 0`), finite, and the HTTP answer does not say whether the block was dropped.
- *A vector search with a filter either ignores the filter until after the index (and then returns too little or
  nothing) or does not use the index.* The server describes `prefilter` as "Evaluate other filters first, then
  perform brute-force search" (`system.settings` of 26.10.18.3); observed (E05): under `prefilter` the index is not
  in the plan and the query costs what the scan costs; under the default the 20 test queries returned no row.
- *The defaults are those of an analytical store.* `async_insert = 1`, `fsync_after_insert = 0`,
  `fsync_part_directory = 0`, threads per statement derived from the cores, `lightweight_delete_mode = alter_update`.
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

The tag `26.10` is 14 patch releases ahead of nixpkgs. All 18 experiments were run on both and gave the same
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
| An `INSERT` answered under a token, written or dropped, implies that the block holding the token is visible: each of the 2 400 writers read the slot right after its answer and saw exactly one block | `[O E08 A]`; follows from the critical section below `[R src]` |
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
| Without a filter: recall against the exact scan, 120 000 vectors of 64 dimensions, 20 queries: 0.99 mean for the nearest 10 (worst 0.90) and for the nearest 100 (worst 0.97); 6 ms against 28 ms (Docker); the plan names the index | `[O E05 B]` |
| A `LIMIT` above `max_limit_for_vector_search_queries` silently uses the exact scan: index in the plan at 1000, not at 1001; with the setting at 4000, in the plan at 4000. The binary's default is 1000; the documentation page says 100 | `[O E05 C]`, `[R bin]`, `[R doc]` |
| `vector_search_filter_strategy`: "'auto' - Postfiltering (the exact semantics may change in future). 'postfilter' - Use vector similarity index to identify the nearest neighbours, then apply other filters. 'prefilter' - Evaluate other filters first, then perform brute-force search to identify neighbours." | `[R bin]` `system.settings.description`, 26.10.18.3 |
| "most relational databases (including ClickHouse) will fall back to exact neighbor search, i.e., a brute-force scan without index" for pre-filtering; `auto` pre-filters only where a filter on the primary key removes rows of a part | `[R doc]` mergetree-family/annindexes, "Post-filtering and Pre-filtering" |
| With a filter that keeps 1 % of the rows: `auto` and `postfilter` have the index in the plan and returned **no row** for each of 20 queries; `prefilter` returned the exact 10 for each, **without the index in the plan**, in 26 ms (Docker) and 34 ms (native), which is what the exact scan with skip indexes off costs (25 and 31 ms). All of this is checked by the script | `[O E05 D]` |
| Post-filtering with `vector_search_postfilter_multiplier`: on the 1 % filter still no row at 10 and at 100 (the rows in scope are not among the nearest overall); on a filter that keeps half: 10 rows for 20 of 20 queries at multiplier 10, 9.9 of the exact 10. Whenever 10 rows came back, at least 9 were of the exact 10 | `[O E05 E]` |
| The library's shape without a filter (nearest chunk per source from 4 chunks per window slot) gives 99 of the exact 100 sources, in another order | `[O E05 F]` |
| The index is rebuilt for a merged part; 120 000 vectors of 64 dimensions loaded and indexed in 11 s on 4 CPUs | `[O E05]`; not measured at 768 or more dimensions |

So the reviewer's recollection is what the pinned version says of itself: **under `prefilter` the index is not used.**
Every query of the retrieval library has a scope (audience, eligibility, expiry, filters), and the port puts the scope
before every candidate limit. On ClickHouse the semantic leg is therefore an exact scan of vectors, and its cost is
the cost of reading them. Nearest 1000 sources, median of 3, first run (`17_exact_scan_cost.earlier.txt`) `[O E17]`:

| Vectors (one table), raw size | Docker, 4 CPUs: all rows / 10 % / 1 % scattered | Docker: 10 % / 1 % contiguous | Native, 64 threads: all rows | Native: 10 % / 1 % contiguous |
|---|---|---|---|---|
| 400 000 × 256, 0.38 GiB (275 MiB on disk) | 466 / 424 / 346 ms | 97 / 16 ms | 223 ms | 123 / 18 ms |
| 200 000 × 1024, 0.76 GiB (547 MiB) | 522 / 481 / 487 ms | 154 / 28 ms | 241 ms | 199 / 33 ms |
| 100 000 × 2048, 0.76 GiB (550 MiB) | 570 / 533 / 494 ms | 157 / 31 ms | 219 ms | 201 / 35 ms |
| 300 000 × 2048, 2.29 GiB (1.61 GiB) | 1051 / 1015 / 1016 ms | 412 / 53 ms | 327 ms | 570 / 69 ms |

The second run (host under load) is 2 to 53 % slower with the same pattern.

- The cost is that of reading the vectors: 516 ms of the 570 ms (Docker) is the read without any distance.
- A scope **scattered** over the primary key costs what all rows cost: a part is read by granules, and every granule
  holds some row in scope. With 16 rows per granule the 1 % scope fell to 293 ms and all rows rose to 1455 ms.
- A scope that is **contiguous** in the primary key is not cheaper in proportion to its share of the table. It is
  read by **one thread**, while the full scan uses all of them: the 10 % contiguous scope cost 21 to 39 % of the full
  scan on 4 CPUs and 55 to 174 % with 64 threads (59 to 188 % in the second run), more than the whole table in the
  largest case. Its cost follows its own size: 1.8 to 3.9 ms per MiB of raw vectors in the scope over both servers
  and runs, so 16 to 86 ms for the 1 % scopes (4 to 23 MiB) and 97 to 629 ms for the 10 % scopes (39 to 234 MiB).
- The cause, observed: the plan reads the contiguous 10 % of the largest case by one stream. ClickHouse reads a range
  below `merge_tree_min_rows_for_concurrent_read = 163840` rows and `merge_tree_min_bytes_for_concurrent_read`
  = 240 MiB with one thread `[R bin]`. With both set to 1 the plan has 3 streams and the query took 245 ms (Docker)
  and 259 ms (native) instead of 541 and 629 ms: better, still not in proportion.
- The full scan, per GiB of raw vectors: 0.46 to 1.22 s on 4 CPUs (0.68 to 1.42 in the second run) and 0.14 to
  0.58 s with 64 threads (0.15 to 0.68); the largest case is the cheapest per GiB in each. Extrapolated by the
  largest case's rate, not measured: 10 GiB of raw vectors in one table (1.3 million vectors of 2048 dimensions)
  would be 5 to 7 s per query on 4 CPUs and about 1.5 s with 64 threads.

What this means, service by service (sizes are my reading of the services, not measurements): Haystack and Manure
hold thousands of sources, so tens of milliseconds whatever the scope (E15: 19 and 25 ms for 3 000 sources of 64
dimensions through the model's own query). Blabber's scope is a set of rooms and its source ids begin with the room
(`SearchSource`), so with the table ordered by source a reader's scope is a few contiguous ranges; that is cheap
while the reader's rooms hold tens of MiB of vectors and costs seconds per GiB beyond. Chronicle is the one at risk:
a reader whose scope is wide or scattered pays for every vector of the dimension's table, and a reader whose scope
is contiguous pays 2 to 4 s per GiB of its own vectors. Three levers, none built: order the vectors table by what
scopes are made of (owner, room), which needs the port to say what that is (P16) and helps small scopes only; for
wide scopes use the index with post-filtering and a multiplier and accept its answer only when the window comes back
full, else scan (E05 E shows both halves); more cores, which help the full scan and, as measured, not the contiguous
one. What `PostgresRetrieval` does today, an HNSW scan that evaluates the authorisation inside the scan, has no
counterpart in this version.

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
- Width: 8 rows into a table of 307 columns cost 12.0 to 19.8 ms (Docker, two runs) against 2.2 ms for 3 columns `[O E13 E]`. `control`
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
| Nearest sources under a scope | `RetrievalUnit.search` | an exact scan of the vectors the scope names, never the vector index (2.6); exact, at the cost of reading them |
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
| Reads use ClickHouse's indexes | yes | **no**: text and vector search in the JVM | yes | primary key and text index: yes. Vector index: **no** under a scope, the semantic leg is an exact scan in ClickHouse (2.6). The same holds for A and C |
| Write latency (this host) | 6.7 ms without `fsync` for a journal and two views `[O E03]` | one `INSERT` | 50 ms `[O E09 D]` | one `INSERT` and one read: 12 to 25 ms with `fsync`; 22 to 107 ms for a whole unit with its reads `[O E16]` |
| Keeper | no | no | **yes** | no |
| Chronicle (tens of GB, long publications) | fits | **does not fit in memory** | long transactions hold parts invisible; lightweight updates unsupported inside `[O E09 F]` | publications fit: batches staged under stages of their own and recorded one by one, one small switch that names the recorded stages (5.7, `[O E18]`). Its semantic leg is the open risk: an exact scan (2.6) |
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

-- Staged tables: append-only, their rows never change. A row is visible only through a control row that names its
-- stage. A stage id is used for one staging step and recorded by at most one committed unit (I5, 5.7). The window
-- only drops a statement that is delivered twice under its token.
CREATE TABLE head_chunks(
  namespace String, source String, stage String, ordinal UInt32, chunk_id String, body String, provenance String,
  INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body)))
ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal)
SETTINGS non_replicated_deduplication_window = 10000;

-- One such table per embedding dimension. No vector similarity index (2.6).
CREATE TABLE vectors_64(
  namespace String, source String, stage String, ordinal UInt32, digest String, embedding Array(Float32),
  CONSTRAINT dimension CHECK length(embedding) = 64)
ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal)
SETTINGS non_replicated_deduplication_window = 10000;
```

`control` is not partitioned (one block must be one part) and narrow on purpose (2.7). Its last two settings are what
lightweight deletes in `lightweight_update` mode need (5.8). The staged tables are ordered so that the filter every
query puts on them, `(source, stage) IN (…)`, is a filter on the primary key. Chronicle's passages and raw streams
are further staged tables of the same shape. Experiments 13, 15, 16 and 18 read these statements from this file and
run them as written.

### 5.2 The commit protocol

**Registration.** A writer registers under a fresh session id: one `INSERT INTO incarnation` per id, sent once. The id
is used in blocks only after that statement was acknowledged, an id whose registration was not acknowledged is
abandoned, and no id is ever registered a second time (the adapter's HTTP client must not repeat this statement on
its own). So **a session id is known to exactly one incarnation of the server**, the one that acknowledged it: a block
that carries it is evaluated by that incarnation, or refused `registered` by any other, whenever it arrives.

**States of a unit of work.** `Open(H, stamp)` → `Staging` → `Committing(k)` → `Committed(k)` | `Conflict` |
`NotCommitted(reason)`, with `InDoubt(k)` between `Committing` and the last three.

1. **Open.** One statement returns the head `H` (the `seq` of the newest header, void or not: `SELECT seq FROM
   control WHERE kind='commit' ORDER BY key DESC LIMIT 1`, 4.4 to 7.5 ms (two runs) over 1 000 000 headers in the wide test table
   `[O E13 A]`) and the server's clock `stamp`. The writer checks that the headers since its last known head form a
   chain; a break is a fault that stops the service (fail fast), never a state to continue from.
2. **Work.** Reads are at `H` (5.5). Writes go to the unit's overlay. Large rows are inserted into their staged
   tables under a stage id that is used for this staging step only (plain `INSERT`s, any number, each under a token
   of its own). A stage is recorded, by the unit's commit, only if every `INSERT` under it was acknowledged: after an
   `INSERT` of unknown outcome the stage is abandoned, and the rows are staged again under a new one or the unit
   fails. Staging may also happen before the recording unit opens, outside the queue (5.7).
3. **Commit.** If the overlay is empty, the unit ends without a commit: a unit that changes nothing costs no slot. Else
   one block: the header (`kind='commit'`, `key` = `k` in 20 digits, `seq = k = H+1`, `prev = H`, a fresh `commit_id`,
   `issued_at = stamp`, `valid_until` = the earliest lease the unit relied on, else the far future) and one row per
   changed logical row (`seq = k`, the new `body`, or `deleted = 1`), every row with the writer's session id. Sent as
   one `INSERT … FORMAT JSONEachRow` with `insert_deduplication_token = 'slot-<k>'`, `async_insert = 0`,
   `insert_deduplicate = 1`, `max_threads = 1`, `max_insert_threads = 1`, `max_execution_time` bounded. The block must
   stay below 1 048 449 rows and 256 MiB `[O E14 B]`; the adapter counts both and refuses a larger unit
   (`unit-too-large`; it belongs in a staged table).
4. **Read-back.** `SELECT commit_id FROM control WHERE kind='commit' AND key=<k>`:
   - the unit's `commit_id`: `Committed(k)`; acknowledge;
   - another one: `Conflict` (another writer holds the slot); the unit fails with the store's failure
     `conflict-with-writer`;
   - nothing: the token is used up without a block (2.2). Take `k+1` with the same `prev` and repeat step 3.
5. **The unit's only attempt is refused** (HTTP 500, code 469, the constraint's name in the text): `NotCommitted`,
   and nothing of the unit exists anywhere. `lease`: the port's `stale-claim`. `not_stale`: the unit took longer than
   the bound from its opening read (`unit-too-long`). `registered`: the server restarted since the writer
   registered; the writer registers a fresh id.
6. **Unknown outcome** (timeout, reset, any other error): `InDoubt(k)`. Repeat the *same* block, same token, same
   session id, until the server answers. Then:
   - `200`: step 4. At most one of the attempts landed `[O E11]`.
   - refused `registered`: **the restart exit.** The id the unit's blocks carry is unknown to the server that
     answered, and will stay unknown to it and to every later incarnation. The attempts sent to the incarnation that
     knew the id died with that server; an attempt that is still on its way to a later incarnation, however long it is
     delayed there, is refused when it is evaluated. So no attempt of the unit can land any more. The writer registers
     a fresh id and reads the slot once: the unit's `commit_id` is `Committed` (it landed before the restart), anything
     else is `NotCommitted`. No void header is written here: none is needed, and after a power loss the slot's token
     may no longer be recorded.
   - refused `lease` or `not_stale`: **the close.** The server that answered may be the one that knows the id, so an
     earlier attempt may still land there. Read the slot; if it is empty, insert a *void* header under the same token
     with the same session id and a fresh stamp, and read again. The slot then holds the unit's commit (`Committed`),
     or the void header or another writer's commit (`NotCommitted`), or its token is used up (`NotCommitted`). If the
     void `INSERT` is itself refused `registered`, this is the restart exit. Why the close is sound: the void `INSERT`
     was accepted, so the incarnation that accepted it knows the id, so it is the one incarnation in which any attempt
     of the unit can pass; inside one running incarnation the token decides between the void header and every attempt.

While a unit is in doubt the process starts no other writing unit. If the unit's deadline passes first, the effect
fails with `outcome-unknown` and the resolution continues.

*Changed after review.* This section used to say that after `registered` "no earlier attempt is still running" and
let the writer register the same id again. That was wrong: an attempt delayed inside the restarted server passed
`registered` after the re-registration and landed after the unit had been reported as not committed. E11 now
reproduces that with the earlier rule and shows the held `INSERT` refused under the rule above.

**Invariants.**

- I1. A block of `control` is one header and the row versions of one unit, all with the header's `seq`.
- I2. A slot holds at most one block.
- I3. The headers, void ones included, form one chain: each names as `prev` the `seq` of the header before it, void
  or not. `H` is the newest header, void or not; a void header changes no row, so the state at a void head is the
  state before it. A slot whose token is used up has no header: the slot numbers have a gap there, the chain does
  not. Headers are never removed one by one (5.8), so no header ever names a `prev` that was removed from under it.
- I4. The state at `H` is, per `(kind, key)`, the version with the greatest `seq <= H`, unless it is `deleted`.
- I5. A stage id is used for one staging step and is recorded by at most one committed unit, and only after every
  `INSERT` under it was acknowledged. A staged row is visible only through a version in the state at `H` that names
  its stage: a head names the stage of its chunks; an `accepted` row names the stage and the ordinals of its vectors;
  a publication names the stages of the `accepted` rows it was built from (5.6); a generation names the stages of its
  recorded batches (5.7). Rows under a stage that no version in the state names are never read, whenever they land.
  A staged row is deleted only after no version within the retention horizon names its stage.
- I6. A unit that committed in slot `k` with `prev = H` read the state that immediately precedes its own: its reads
  and its writes are one serial step. Two headers cannot name the same `prev`: the second writer's `INSERT` for the
  slot the first one took is answered as a duplicate, and an answered duplicate implies that the block holding the
  token is visible (the check and the addition of the part are one critical section `[R src]`; 2 400 read-backs by
  winners and losers saw it `[O E08 A]`), so the second writer's read-back finds it and the unit ends in `Conflict`.
- I7. A block lands only while its `valid_until` is not past, its `issued_at` is not older than the bound and its
  session id is known to the incarnation of the server that evaluates it.

**I2 holds for every block that can still arrive**, given I7: a block for slot `k` was stamped at most 60 s before
the server accepted it, so slot `k`'s token was recorded at most 60 s plus one statement earlier, and the window of
100 000 blocks covers that at any rate these services reach (250 commits per second was the most measured). After a
restart the deduplication log may have lost its last records (not synced per record, 2.2). No block stamped before
the restart can then land: it carries a session id the new incarnation never learns.

### 5.3 What a crash leaves, step by step

| Crash | State left | What happens next |
|---|---|---|
| Writer process, before the commit `INSERT` was sent | staged rows under a stage nothing names | invisible (I5); collected later |
| Writer process, after the `INSERT` was sent | the block lands or not, whole | callers got no answer; any writer's next unit reads the head. A caller that repeats an idempotent request (Haystack's request id, Blabber's) gets the recorded outcome |
| Server, before the part is added | nothing `[O E01 C]`; perhaps a used-up token `[R src]` | the writer's repeats are refused `registered`; it registers a fresh id and reads the slot: empty, `NotCommitted`. A repeat that is still on its way to the restarted server carries the old id and is refused whenever it is evaluated `[O E11, forced]`. The slot is skipped by the next unit if its token is used up `[O E11, forced]` |
| Server, after the part is added, before the answer | the block `[O E01 D]` | the writer's repeats are refused `registered`; it registers a fresh id and reads the slot: its `commit_id`, `Committed` `[O E11]` |
| Server, during a staged `INSERT` | whole staged blocks or nothing | the unit fails; rows nothing names |
| Power loss | acknowledged commits are on the device if `fsync_after_insert` and `fsync_part_directory` do what their descriptions say `[R bin]`; **not tested** | as a server crash. Tokens recorded shortly before may be lost: harmless, since every block stamped before the restart is refused (5.2) |

There is no redo and no undo: `control` has no derived copy, and nothing is written in place.

`[O E11]`: two writers that share nothing but the table, a reader, 6 `SIGKILL`s of the server at random moments, on
both servers. In Docker every one of 1 950 reader snapshots summed to the constant total; all 808 units reported
committed were present and none of the 802 conflicts or 11 "not committed" (natively: 1 933 snapshots, 671, 668,
10); one header per slot; one chain; replaying the journal rows gave the balances. 4 and 10 `INSERT`s had an unknown
outcome and were resolved; no slot was found used up and no void header was needed. The branches the kills did not
reach were then each forced once on a live server: answer lost and repeated; repeat refused by `lease` after the
first attempt landed; first attempt lost, repeat refused, void header; used-up token; and, across a restart of the
server, a first attempt held back inside the new incarnation until after the writer registered again. With the rule
this document had before the review (the same id registered again) that held `INSERT` landed although its unit had
been reported as not committed; with a fresh id per registration it is refused `registered` and the unit is absent.

### 5.4 A stale writer and a second process

A writer is stale when the head moved after it read `H`. Its block goes to slot `H+1`, which is taken: the token
drops it, the read-back shows another `commit_id`, the unit fails. A writer that slept for longer than the bound, or
through a restart of the server, is refused by the server before the token is even asked (I7) `[O E11]`. Nothing
needs to know which process "is the writer"; there is no leader, no epoch and no lease on writing.

So a second process breaks nothing. What it costs: every commit of one process invalidates the units the other has
open. Two writers that both commit as fast as they can lost half their units to each other `[O E11: 808 commits,
802 conflicts]`. `migrate` beside `serve` is harmless (a handful of commits). A stand-by that serves the writable API
beside the main process is correct and fails a share of its units in proportion to the load.

The remedy, if that share matters, is validation instead of refusal: the adapter knows every key and range a unit
read; when the slot was taken, it reads what the winner wrote (`SELECT kind, key FROM control WHERE seq = k`) and, if
nothing the unit read is among it, sends the same rows for the next slot. `work` still runs once. This is an
extension, not part of the first implementation.

Inside one process, units that may write run one at a time, in the order they arrive, as the in-memory
implementations run them. Units that only read do not queue (5.5), provided the port says they only read (6, P3).

### 5.5 Reads, and a unit's own writes

- Every statement of a unit carries the unit's `H`: `… WHERE kind = ? AND seq <= H` and then the newest version per
  key (`ORDER BY seq DESC LIMIT 1` for a key: 5.7 to 10.4 ms in the 307-column table (two runs), 2.6 ms with `FINAL` in a
  narrow one; `argMax(…, seq) GROUP BY key` for a set: 19 to 36 ms for 200 000 keys of 3 versions) `[O E13 B, C]`,
  `[O E10]`.
- Staged tables are read through the stages the state at `H` names:
  `… FROM head_chunks WHERE (source, stage) IN (<heads in scope at H>)`.
- Own writes: point reads look in the overlay first. Set reads pass the overlay's rows in the statement and take the
  newest version over both: `… FROM (SELECT … FROM control WHERE … AND seq <= H UNION ALL SELECT … FROM
  format(JSONEachRow, '<structure>', {overlay:String}))` `[O E13 D]`. A statement parameter travels in the URL, so
  this form is for overlays of a few rows. A larger overlay is sent as external data in the body of the request (a
  multipart `POST` with `<name>_structure` and `<name>_format`) and read as a table: 100 000 rows, 8 MiB, in 132 to
  161 ms `[O E13 D2]`. Only the overlay's rows of the kinds a statement reads are sent. Up to the unit's limit
  (1 048 449 row versions, 256 MiB) this was not tried. Own staged rows are already in their tables and are reached
  through the overlay's row that names their stage.
- A snapshot is usable for a bounded time (the unit's deadline, below the retention horizon of 5.8); a statement
  carries the deadline as a server-side check.
- Lexical and semantic queries: 2.5 and 2.6. Both were run against the tables of 5.1 with the scope taken from
  `control` at a snapshot: at two snapshots they returned exactly what the model says, and staged rows that no
  version names (vectors equal to the query, chunks with the query's words) stayed out `[O E15]`. The semantic leg
  is an exact scan of the vectors the scope names: `(source, stage) IN (…)` on the table's primary key.

### 5.6 Claims, leases and accepted vectors (`RetrievalUnit`)

The job is a logical row: state, fence, attempts, run, earliest retry, `lease_until`, preference epoch.

- `claim`: reads the due jobs at `H` with the server's clock `stamp` (queued and past their retry time by the
  caller's `now`; or running with `lease_until < stamp`, or with a changed preference epoch); takes the first source
  by id; writes the job with `fence + 1`, `attempts + 1`, `lease_until = stamp + leaseSeconds`. Two claimers in two
  processes both try slot `H+1`; one lands; the other's `claim` fails with `conflict-with-writer` and its worker
  asks again. In one process they are in the queue.
- Every call with a claim (`renew`, `accepted`, `accept`, `publish`, `fail`, `requireCurrent`) reads the job and the
  source at `H` and compares fence, run, epoch, version, profile, eligibility, expiry, preference epoch, and
  `lease_until > stamp`; a claim that is not current fails `stale-claim` there, before anything is staged. A call
  that writes commits with `valid_until = lease_until`: the server refuses the block if the lease ended before it
  landed (`lease`), and I6 says nothing else changed between the check and the commit. That is the guarantee the
  Chronicle inventory asks for in 7.2: "none of those can change between the check and the write".
- `accept`: the unit reads the job's `accepted` rows at `H`. An ordinal that has one with the same digest is left
  alone ("the same vector again changes nothing"); with another digest the call is a `conflict`. The remaining
  vectors, which need not be one run of ordinals, are staged in `vectors_<dimension>` under a stage id of their own,
  and the commit adds one `accepted` row: the job, **the stage, and the ordinals it holds**, each with its digest. So
  every ordinal of a job is named by at most one `accepted` row, and that row says under which stage its vector is.
- `accepted`: the job's `accepted` rows at `H` give a `(stage, ordinal)` per chunk; the vectors are read by exactly
  those pairs `[O E15 D]` (there with an `accept` whose remaining ordinals are 0, 2 and 3).
- `publish`: a row change only. It reads the `accepted` rows at `H`, fails `incomplete-generation` unless they cover
  every ordinal, and writes the publication: the source's `published` lists the stages of those rows. Nothing is
  copied, so a lease cannot end during a large insert, and the port's "all or nothing" is one block.
- The semantic and hybrid queries read vectors only through `(source, stage) IN (the stages that the publications in
  scope list)` `[O E15 A]`. A source has as many stages as its job had `accept` calls: its chunks divided by the
  worker's batch size (`IndexingWorker`: 1 to 1024), one for most sources. The set is built from `control` in the
  same statement (1 901 pairs in E15).
- `renew` is a commit like any other and waits in the queue behind at most the unit that is running. If Chronicle
  needs a bound that does not depend on the queue (inventory 7.3), renewals can leave the log: an append-only table of
  `(job, fence, until)` rows, the newest of which is the lease. A renewal for an old fence is harmless, since
  currency is the fence. Not prototyped.

*Changed after review.* This section used to stage vectors "under the job's stage", which all claims of a job share.
The interleavings, under the rule above:

- *A stale worker.* Its claim lost currency before the unit opened: `accept` fails `stale-claim` at the read, nothing
  is staged. It lost currency after the read (lease ended, or the job was claimed again in slot `H+1`): the vectors
  are staged under the unit's stage `T`, and the commit is refused by `lease` or loses the slot. No row names `T`.
  `accepted` and every query reach vectors only through stages that rows name: the stale worker's vectors are never
  read. "A stale worker can neither add vectors nor publish" holds for every reader.
- *A repeated `accept`* after an outcome the worker does not know. If the first unit committed, the repeat finds the
  ordinals accepted with equal digests and does nothing; with other vectors it is a `conflict`. If it did not, the
  repeat is a new unit with a new stage, and the first unit's rows stay under a stage nothing names.
- *Equal vectors twice in the table* are therefore always under different stages, of which at most one is named.
  They cost space until collected (5.8) and nothing else: the scan reads only named stages. (If the vector index is
  ever used for wide scopes, 2.6, rows nothing names would take candidates in it; that is one more reason the first
  implementation has no such index.)

E15 step D runs this: one `accept` committed, one refused after staging vectors equal to the query, the call
repeated; `accepted` returns the four committed vectors and the published source's distance is that of its nearest
committed vector, not 0.

### 5.7 Large units: Chronicle's publications

*Rewritten after the second review: the first version staged all batches of an attempt under one stage and recorded
resume points apart from them, which is the shape 5.6 had to give up.*

A generation is written in batches, and no batch is a unit of work: a batch can take minutes and must not hold the
queue. The rule that makes a batch visible only through a committed unit:

1. **Stage.** The worker inserts the batch's rows into the staged table under a stage id used for this batch attempt
   only, outside the queue, in as many `INSERT`s as it needs, each under a token of its own (`<stage>/<n>`).
2. **Record.** When every one of those `INSERT`s was acknowledged, a small unit records the batch: it reads the job
   at `H`, requires the claim to be current (fence, lease) and the batch to be the next one (the resume point is a
   compare-and-set), and writes the resume point and a `batch` row that names the stage. Its commit carries the
   lease as `valid_until`. Until this unit commits, nothing names the stage.
3. **Switch.** One small unit reads the job's `batch` rows at `H`, requires all of them, and writes the generation,
   which **names exactly the recorded stages**, with lineage, counts, retirement queues, `published` and the job, in
   one block. Every reader moves from the old generation to the new one at one `H`, and reads its rows through
   `stage IN (the stages the generation names)`.

Parallel writers of one publication each stage and record their own batches; the recording units pass through the
queue one by one, so the resume point is then a set of recorded batches rather than a counter.

The cases `[O E18]`, one generation of 4 batches:

- *A crash between a batch and its record.* The batch's rows are in the table under a stage nothing names. The
  resumed run reads the resume point, which did not move, stages the batch again under a new stage and records that
  one. The switch names the second stage only: each row of the batch is visible once.
- *A batch `INSERT` with unknown outcome.* Its stage is abandoned, whatever landed or lands later under it; the batch
  is staged again under a new stage and recorded. Only that batch is redone; the generation names one stage per
  batch by design, so nothing starts from zero.
- *A superseded attempt.* The batches it recorded while its claim was current stay recorded: they are committed
  work, and the successor resumes after them (the resume point belongs to the job, not to the attempt). Its batch
  that was not recorded can land at any time, before or after the switch, under its own stage; its record cannot
  commit any more, because the unit finds another fence at `H` (`stale-claim`), or loses its slot, or is refused by
  `lease`. Nothing names that stage, so the rows are never read. And nothing can be added to a stage that *is*
  named: it was recorded only after all its `INSERT`s were acknowledged, and an acknowledged `INSERT` is complete.
- *An acknowledged `INSERT` delivered twice* (a repeat by the transport) is dropped by its token while it is among
  the last 10 000 blocks of the staged table (5.1). That window covers this case only; none of the three above
  depends on it.

The Chronicle inventory (7.4) asks that "batches are idempotent and resumable after a crash at any point" and that
"work of a superseded attempt cannot land after its successor started". The first holds as stated. The second holds
for every reader: such work can still reach the disk, it cannot become visible, and its rows are collected (5.8).
As a check for the collector, a `batch` row also carries the number of rows of its stage; a stage that holds
another number is reported as a fault. Not prototyped beyond E18, which runs the rule on the tables of 5.1 with
statements, not with a worker.

### 5.8 Deletion and collection

A logical delete is a version with `deleted = 1`. Purge and cascade are one block of such versions (one per derived
logical row; the staged rows lose their last reference with it). Physical removal is maintenance and no part of any
commit. Removed are: versions superseded for longer than the retention horizon (by the server's clock), and staged
rows whose stage no live version names, by lightweight `DELETE` in `lightweight_update` mode (4.1 ms per statement,
2.4; run on the tables of 5.1 in `[O E13 G]`) or by `ALTER … DELETE` in bulk. **Headers are not removed one by one,
void ones included**: they are one small row per unit, and the chain (I3) is made of them. The log may be shortened
only from its beginning, below a floor older than the retention horizon, and the chain check starts at the first
header that is there; a void header is thus never removed while it is the head or while a later header names it. The
rule that keeps collection safe is time, not coordination: no unit uses a snapshot older than its deadline, and
nothing is removed until it has been invisible for twice that. Not prototyped beyond that one statement.

### 5.9 Cost

A writing unit holds the queue from its opening read to its acknowledged commit. Measured per statement, one
keep-alive connection, one thread per statement, `fsync` of every part, tables of 5.1 `[O E16]`. Two runs: the first
(`16_unit_throughput.earlier.txt`), and a second with the final tables while the host had a load average near 100:

| Statement, median | Docker 26.10.18.3: first / second run | Native 26.10.4.207: first / second run |
|---|---|---|
| opening read (head and clock) | 5.2 / 7.3 ms | 5.2 / 7.3 ms |
| point read at the snapshot | 4.7 / 7.0 ms | 4.7 / 7.1 ms |
| set read (20 keys of one prefix) | 4.7 / 6.9 ms | 4.6 / 7.3 ms |
| staged `INSERT` (1 to 3 rows) | 3.1 / 4.7 ms | 3.2 / 5.2 ms |
| commit `INSERT` | 8.6 / 11.1 ms | 11.6 / 18.8 ms |
| read-back | 3.8 / 6.2 ms | 4.1 / 6.6 ms |

Measured per unit, 300 of each, one after another (mean ms per unit, units per second):

| Unit | Statements | Docker: first / second run | Native: first / second run |
|---|---|---|---|
| Blabber pull (`seen`): 1 read, 1 row | 4 | 22.0 ms, 45 / 32.0 ms, 31 | 28.0 ms, 36 / 38.2 ms, 26 |
| Haystack item commit: 4 reads, 3 chunks staged, 6 rows | 8 | 42.5 ms, 24 / 61.8 ms, 16 | 48.1 ms, 21 / 66.0 ms, 15 |
| Blabber post: 6 reads, 1 chunk staged, 4 rows | 10 | 52.6 ms, 19 / 70.9 ms, 14 | 54.7 ms, 18 / 106.9 ms, 9 |

So **one queue carries roughly 10 to 25 writing units per second of the kind the services make, and 26 to 45 of the
smallest**; the lower ends are those of a busy host. The earlier figure of this document, 50 to 100, counted the
commit and the read-back only. The reads of the Haystack unit are those of `PostgresItemRepository.commit` and
`PostgresRetrieval.put` as I read them; those of the Blabber post are assumed from the primitives of
`ChatTransaction` (`ChatService.post` was not traced through its helpers). Without `fsync` the commit `INSERT` is
about 5 ms shorter (2.7): a tenth of such a unit.

The cost is the number of statements, at 4 to 7 ms each, more than the commit. Levers, none measured: several point
reads in one statement; several queued units in one block; a snapshot-read cache inside a unit. PostgreSQL commits
concurrently; this does not.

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

| # | Port, sentence | Problem | Proposal | Slice S2-P (2026-11-30) |
|---|---|---|---|---|
| P1 | `RetrievalStore.unit`: "absent when it fails, whether `work` threw or the store could not run or finish the unit". `SearchStore`: "durable together when its effect succeeds, or not at all". `ChatStore.transaction`, `Metadata.transaction` and `AccountStorage.transaction` speak only of a `work` that fails (kept: such a unit never commits) and are silent on a store that fails | When the commit's `INSERT` was sent and the server stops answering, the adapter cannot say "absent" before the unit's deadline (5.2, step 6). PostgreSQL cannot either when the connection dies during `COMMIT` (inferred, not tested) | Say everywhere what `ItemRepository` already says: a failure of the store itself "leaves the outcome unknown (the whole commit, or nothing)", with a fixed code (`outcome-unknown`) through `failureCode` / `afterCommit` | **Adopted, differently** for `RetrievalStore.unit`, `AccountStorage.transaction`, `HaystackStorage`, `ItemRepository` (6.2), and by slice S2-PB for `ChatStore` in the same wording (6.5). **Open**: `SearchStore`, `Metadata` |
| P2 | `ChatTransaction.lockRoom`: "locked against every other `lockRoom` … until the transaction ends"; `AccountSessions.lockOwners`; `ItemRepository`: commits of one item "are decided one after another"; `RootMigrationStore.exclusive`: "Another unit waits for it" and "no other unit of work of the store reads or writes the binding meanwhile" | In one process: kept, by the queue. Between processes nothing waits: the later unit fails with `conflict-with-writer`, also when it touched other rows. Reads by another process cannot be excluded at all | State exclusion as its effect: "of two units that …, one takes effect after the other, or one fails with the store's conflict". For `exclusive`: "no other unit commits a change of the binding meanwhile; a unit that read it and commits later is refused" | **Adopted** for `ItemRepository` and `AccountSessions.lockOwners`, and by slice S2-PB for `ChatTransaction.lockRoom` (6.5). **Open**: `RootMigrationStore.exclusive` |
| P3 | Every unit-of-work port (`RetrievalStore.unit`, `ChatStore.transaction`, `AccountStorage.transaction`, `Metadata.transaction`, `SearchStore.transaction`) | None says whether a unit only reads. The adapter must then queue every unit, and a search holds the queue while it runs | Add a read-only entry point to each (`read[A](work)`), or a flag. Reads then run on snapshots, in parallel | **Adopted, differently** for `RetrievalStore` and `AccountStorage`: `read[A](work)` over the split views `RetrievalReads` and `AccountReads` (6.2), and by slice S2-PB for `ChatStore`: `read` over `ChatReads` (6.5). **Open**: `Metadata`, `SearchStore` |
| P4 | `HaystackStorage.background`: "so that requests and the reload of the accounts never wait behind the worker"; `Metadata.background`; `SearchStore.indexing` | The worker's units share the one queue. Its vectors do not (they are staged), but each `claim`, `accept`, `publish` is a unit in front of requests | Reword to a bound: "wait behind at most one unit of the worker". The conditional wording ("where the backend separates one") already allows it | **Adopted, differently** for `HaystackStorage.background` (6.2). **Open**: `Metadata.background`, `SearchStore.indexing` |
| P5 | `HaystackStorage.migrate`: "refused … and left unchanged", "All or nothing". `RootBindingStore.migrate`: "takes effect completely or not at all" | A layout change is several statements (`CREATE TABLE`, `ALTER … ADD COLUMN`) and I found no way to make them one (the transactions page names none; not tested). A failed run leaves tables or columns behind | "For every reader nothing changes and the layout version stays; what a failed run created is kept and used by the next". Migrations are written as repeatable steps and one commit of the version row | **Adopted** for `HaystackStorage.migrate`. **Open**: `RootBindingStore.migrate` |
| P6 | `RootMigrationStore`: "the store must show no other client connected to it: `migration-active-clients`" | HTTP has no connected clients; the server knows running statements and the sessions registered since its start, not who is alive | Replace the sample by a fence: the migration's first commit raises a store epoch that every writer's block must name (a fourth `CHECK`, not tried), so an older process cannot commit afterwards. Stronger than a sample. `RootMigrationDatabase`'s "name and number the store has for itself" can be the database's name and UUID (the `default` database is Atomic and has one: an ad-hoc query, not a result file) | **Open** (Manure) |
| P7 | `RetrievalUnit`: "not expired at the query's own `now` (compared exactly, no rounding)", `EpochSeconds(BigDecimal)` | The widest decimal has 76 digits. `Decimal(76, 38)` compared exactly 1e-38 apart `[O E13 F]`; a value with more than 38 fractional digits or above 10^38 cannot be stored | Bound `EpochSeconds` in the port (digits before and after the point), as `Vectors` and the lease already are bounded | **Adopted**: `EpochSeconds` has at most 38 digits before and 38 after the decimal point; `put`, `search` and `visible` refuse more as `invalid` on both stores (the one change of PostgreSQL's behaviour in the slice) |
| P8 | `RetrievalUnit.search`: "hits are ordered by score"; the Chronicle inventory 4.12 (ranking, `websearch` syntax, stemming as observable results) | **Decided by Q254** (6.1): ranking and the lexical query language are backend-defined, and cursors name the rule that produced them. ClickHouse has no rank function and no stemming in the index: this store's score is a count of matched words and `run` does not find `running` | Give this store's rule a name of its own in cursors and say it in the adapter's Scaladoc | **Settled** by slice S2-R (`shared/retrieval-clickhouse`): the rule is `words-v1`, stated in the adapter's Scaladoc (`Words`) and README: every word of the text, a word a run of letters and digits folded by the JVM, no stemming, no syntax, score the number of a chunk's words that are words of the text; held equal to the in-memory index query by query. The retrieval port has no cursor to name the rule in |
| P9 | `RetrievalUnit.search`: the semantic leg "(a store may find them through an approximate index where it says so, and then miss some)" | The permission does not help: under a scope ClickHouse's index either answers before the scope is applied (too few rows, or none) or is not used (2.6). This store's semantic leg is exact and costs a scan | The adapter says: exact; a scan of all vectors of the dimension's table, 0.5 to 1.4 s per GiB on 4 CPUs as measured; only a scope that is contiguous in the order of source ids and small is cheaper, at 2 to 4 ms per MiB of its vectors (P16, Q7). `max_limit_for_vector_search_queries` matters only if the index is used later | **Settled** by slice S2-R: the adapter's semantic leg is the exact scan, in double precision over the stored single-precision components, and says so in its Scaladoc and README, with what it measured (section 11, g) |
| P10 | All "durable when the effect ends/succeeds" sentences | Kept only with `fsync` of every part: 5 to 15 ms per commit here, and not tested against power loss | Owner decision (Q3) | **Open** (Q3) |
| P11 | `ChatTransaction.seen`, `touch`, `markRead` ("Takes no lock on the room"); `reattach` ("a pull, which holds no room lock, …") | Not false. But every pull of every participant becomes a writing unit in the service's one queue: the unit E16 measured as "pull" (opening read, one read, commit, read-back), 22 to 38 ms each, so 26 to 45 pulls per second for the whole service with nothing else in the queue. It is the dominant write load of Blabber | Say that acknowledgements are monotone and may be recorded late, so that the adapter can commit several in one block; or accept the cost | **Not adopted** as proposed by slice S2-PB (6.5): a client observes an acknowledgement at once (the roster, a returning session's cursor, the room list), and units of work decide from it, so a store may not show it later than its unit ends. **Decided by Q271 and applied by slice S2-PB2** (6.5): the pull is one operation of the port, `ChatStore.pull`, whose answer a store may read at a snapshot and whose acknowledgement it may write in a later state together with those of other pulls, the pull answering only when its acknowledgement is recorded. Nothing is recorded late. The read mark and a person's report stay units of work |
| P12 | `HaystackStorage.initializeProjection`: "Item by item, each with its projection in one unit of work" | One writing unit per item whose projection changes. No such unit was measured; it lies between E16's smallest unit (22 to 38 ms) and its Haystack item commit (4 reads, 3 chunks staged, 6 rows: 42 to 66 ms), which it resembles more. 10 000 items are then 4 to 6 minutes at the least and 7 to 11 minutes by the second figure, after a policy change. Items whose projection is unchanged cost their reads only | Allow a bounded batch of items per unit | **Adopted** (the wording; PostgreSQL keeps one item per unit) |
| P13 | `Metadata` (Scaladoc): "Lock order: root lease -> process exclusion -> quota advisory -> artifact rows -> receipts/grants" | Names PostgreSQL's mechanisms in a port (rule R2) | "Mutators run one after another; a quota sum or a session count is of the state the mutator writes to" | **Open** (Manure) |
| P14 | `RetrievalUnit.claim`: "measured on the store's clock" | Kept on one node. On a cluster it is one replica's clock | Nothing now; a note for the replicated case | Left as it is |
| P15 | Chronicle inventory 7.1: "a claimer never waits for another claimer, for an ingest or for a publication"; 7.3: a renewal's latency "bounded independently of every other load on the store" | In a process a claim or a renewal waits behind the unit in front of it (publication batches are not units). ClickHouse has no reserved lane: a stalled server delays renewals with everything else | 7.1: "waits at most for one short unit; between processes it never waits and may be refused". 7.3: the bound is the queue's; or renewals outside the log (5.6) | **Open** (Chronicle) |

| P16 | `RetrievalUnit` ("Sources": ids "are opaque"; "Scope": an audience is a set of labels) | Nothing tells the store which sources share scopes, so it cannot keep the vectors of one scope together, and a scattered scope costs a scan of every vector of the table (2.6). PostgreSQL's index walk does not have this cost | An optional clustering key in `SourceProjection` (what the service's scopes are made of: an owner, a room), used for physical order only; or the statement that sources of one audience share an id prefix, which Blabber's ids already do. What it buys is limited: a contiguous scope is read by one thread at 2 to 4 ms per MiB of its vectors, so it helps scopes of tens of MiB and not a tenth of a large table on a many-core server (2.6) | **Open** |
| P17 | `ChatTransaction.lockParticipants` ("against every other write of them until the transaction ends"), `lockOrCreateRoom`; `lockDirectory` of the account repositories (README: "an installation of the declared directory under the directory lock"); `IndexingPreferences.lock` ("no other transaction changes that preference until this one ends") | The same as P2: kept in one process by the queue; between processes nothing waits and the later commit fails `conflict-with-writer`, whatever it touched | As P2: state the effect, not the wait | **Adopted** for the directory lock of the account repositories and `AccountStore.installDeclared`, and for `IndexingPreferences.lock`, and by slice S2-PB for `ChatTransaction.lockParticipants` and `lockOrCreateRoom` (6.5) |
| P18 | `HaystackStorage.migrate`: "concurrent calls take effect one after another". `RootBindingStore.migrate`: "one such run at a time" | Two processes can run their layout statements at the same time (each statement must therefore be repeatable); only the commit of the version row is decided, by its slot: one lands, the other fails `conflict-with-writer` | "Of concurrent calls one takes effect; another fails with the store's conflict and, run again, finds the work done" | **Adopted** for `HaystackStorage.migrate`. **Open**: `RootBindingStore.migrate` |
| P21 | Chronicle inventory 7.4: "work of a superseded attempt cannot land after its successor started" | Its rows can reach the disk at any time (an `INSERT` the client gave up is finished by the server, 2.8). They cannot become visible, because nothing can record their stage any more (5.7) | "… cannot become visible after its successor started"; the collector removes what landed | **Open** (Chronicle) |
| P19 | Every unit-of-work port; no sentence today | A unit must commit within the `not_stale` bound of its opening read (60 s): a longer one is refused by the server, `unit-too-long`. PostgreSQL has no such limit | State a bound on a unit's duration in each port, with the code. Long work is already outside units (publication batches, `reproject` "in bounded steps") | **Adopted** for `RetrievalUnit` and `RetrievalStore`, `AccountStorage`, `HaystackStorage` and `ItemRepository`, and by slice S2-PB for `ChatStore` (6.5). **Open**: the ports of Manure and Chronicle |
| P20 | Every unit-of-work port; `ChatTransaction.expire`, `RetrievalUnit.purge`, `MetadataTxn.delete`, Chronicle's purge and cascades | A unit can change at most 1 048 449 row versions and 256 MiB (one block, 2.1): a larger one is refused before it is sent, `unit-too-large`. PostgreSQL has no such limit. Staged rows do not count | State the bound, with the code; let operations that can be large proceed in parts (`expire` already returns counts and can be called again) | **Adopted** for the same ports; none of their operations had to be split; by slice S2-PB for `ChatStore`, where `ChatTransaction.expire` answers whether more is left and the retention pass asks again (6.5). **Open**: `MetadataTxn.delete`, Chronicle |

Not a sentence but a consequence for callers: a unit can now fail with `conflict-with-writer` when another process
committed first. Workers and request handlers must treat it as they treat a transient database failure today.

### 6.2 What slice S2-P did (2026-11-30, decision Q261)

The last column of the table says, row by row, what the slice `agent/ports-for-second-store` did for the shared
retrieval port, the shared account port and Haystack's own ports. PostgreSQL's SQL, transactions and answers are as
they were, except for P7. The sentences before and after, what was read in the PostgreSQL code for each, and the
evidence are in `docs/drafts/20261130-2100-ports-for-second-store.md`. What it built, and where it departed from a
proposal:

- **The failure vocabulary (Q6).** `ponygirls.storage.StorageFailure` and `StorageFailureClass` in
  `shared/service-runtime`: `outcome-unknown`, `conflict-with-writer`, `unit-too-long`, `unit-too-large`.
  `RetrievalStore.failureCode` and `StartFailure` know the codes. The PostgreSQL adapters classify nothing: their
  failures and log codes stay the JDBC runtime's.
- **P1, differently.** The sentence is not "a failure of the store fails with `outcome-unknown`" but: after
  `conflict-with-writer`, `unit-too-long` and `unit-too-large` nothing of the unit exists; every other failure of the
  store leaves the outcome unknown, the whole unit or nothing, and `outcome-unknown` is the code of a store that knows
  it could not tell. PostgreSQL keeps that sentence with the failures it has. No code passes through `afterCommit`,
  which still says only that a failure came after the commit.
- **P3, differently.** The proposal's "reads then run on snapshots" is what a store may do, not what the port
  promises. PostgreSQL runs these units in the transactions it used before, under read committed: each statement
  reads the state at its own start. So the port says: a unit that only reads sees what units that ended wrote and
  nothing of any other; each call answers from one state where its port says so (every call of `RetrievalReads`;
  `directory`, `activeImperativeUsers`, `tokens`, `administrator` of `AccountReads`; `browser` and `bearer` read two
  rows and may read them at two states); a store may give the whole unit one state and need not; it does not wait
  for units that write where the store can run it so (on PostgreSQL `accepted` and `requireCurrent` lock the rows
  they read and wait). The views are split by type: `RetrievalUnit extends RetrievalReads`, `AccountStore extends
  AccountReads`, and the read entries hand out the smaller one.
- **P4, differently.** Not "at most one unit of the worker": the worker renews its lease beside the step it is
  making, so two of its units can be in progress. The sentence names both and says that each is short.
- **Callers.** Haystack's routes answer every failure of the store `503 unavailable`, the item service raises it and
  notifies nobody, and the account service raises it. The shared `IndexingWorker` had one path for every failure: a
  failed claim is made again after the poll interval, and a failed step ends the attempt, which is returned with the
  back-off of its attempt (no number of attempts is final). That path would have charged a job for every commit of a
  second writer, so `conflict-with-writer` got one of its own: a unit of a claimed job that is refused so is made
  again at once within the attempt (the acceptance with the vectors in hand, the publication, the lease renewal
  beside a step in progress, the return of the job), no attempt and no back-off is charged, and each repeat is an
  event (`UnitRepeated`). The repeats end with the claim: a unit of a claim that is no longer current fails
  `stale-claim`. A unit whose outcome is unknown is never made again in place; the three other classes and
  unclassified failures keep the old path, and PostgreSQL, which never raises the class, behaves as before.
- **Not moved to the read entries**, because they are not provably units that only read: the requests of the
  imperative and indexing dispatcher (`ImperativeTransactions`, `IndexingAccountTransactions`). Which of them reads
  only is known when it has run: one that answers a read may first exclude the other units of its owner or of the
  directory and delete expired enrollments.
- **Open after the slice**: everything of Blabber's and Manure's ports (`ChatStore`, `Metadata`, `SearchStore`,
  `RootBindingStore`, `RootMigrationStore`: P2, P6, P11, P13, P17, their read entries and their callers' handling
  of the new failures), P16, the adapter statements P8 and P9, and Chronicle (P15, P21, and the unification of its
  `StorageFailure` with the shared one).

### 6.3 The account ports on the engine (slice S2-A, 2026-12-01)

`shared/service-auth-clickhouse` implements the account ports of `shared/service-auth` on the engine
(`ClickHouseAccountStorage`; its README says how each guarantee holds and where the store differs from PostgreSQL).
For the rows of the table above that name an account port, as slice S2-P had restated them, the adapter keeps the
sentence as it stands; none had to be weakened further:

| # | Sentence (after S2-P) | On the engine |
|---|---|---|
| P1 | `AccountStorage.transaction`: the classes after which nothing exists; any other failure leaves the outcome unknown | The engine's failures pass through unchanged. `store-unavailable` carries no class (the port has none for a store that may take the unit later): its callers take it for an unknown outcome, which is less than the engine knows |
| P2 | `AccountSessions.lockOwners`: of two units that name a common owner one takes effect after the other, or one fails `conflict-with-writer` | Kept, and coarser: it holds for every two units that write, whatever they name. The method takes nothing and reads nothing: a unit reads one state from its opening read on |
| P3 | `AccountStorage.read`: a unit that only reads | `ClickHouseEngine.read`: every call of the unit answers from one state (the port lets a store do so), and it waits for no writer |
| P17 | The directory lock of the account repositories, `AccountStore.installDeclared`, `IndexingPreferences.lock` | As P2. A unit of another adapter that read a preference and commits after a change of it is refused: what `IndexingPreferenceSql.lockRead` is for on PostgreSQL |
| P19 | A unit lasts at most the store's bound: `unit-too-long` | 60 s from the opening read. No account operation is near the bound. Until slice S2-AP a sign-in held its unit, and with it the queue of the process, for one password derivation; since then (decision Q266, 2026-12-01) no unit of the account storage contains one: a sign-in is two short units with the derivation between them (measured in the module's README) |
| P20 | A unit changes at most the store's bound: `unit-too-large` | One block. The largest account unit is a reconciliation: three row versions for each session or token it ends |

P7 concerns no account row: the account rows hold `java.time.Instant`s, kept as given. Not sentences, and new with
the adapter: after a restart of the server the first unit of each process that writes fails `store-unavailable`
(the engine's step 5), so one sign-in of each process is answered `503`; and every writing unit of a process waits for
the one before it (5.4, 5.9); a sign-in's password derivation is no longer part of a unit (slice S2-AP, decision Q266: `PasswordDerivations` of `shared/service-auth` makes it between two units).

### 6.4 Haystack's ports on the engine (slice S2-H1, 2026-12-01)

`haystack.storage.clickhouse` implements `HaystackStorage` and `ItemRepository` on one engine, with the two shared
adapters in the same units (`haystack/server/README.md`, "Storage on ClickHouse", says how each guarantee holds and
what was measured). For the rows of the table above that name one of the two ports, as slice S2-P had restated them,
the storage keeps the sentence as it stands; none had to be weakened further:

| # | Sentence (after S2-P) | On the engine |
|---|---|---|
| P1 | `HaystackStorage`, `ItemRepository.commit`: the three classes after which nothing exists; any other failure leaves the outcome unknown, the whole commit or nothing | An item, its revision, the recorded write and its projection are one block. The engine's failures pass through unchanged; `store-unavailable` carries no class and is taken for an unknown outcome, which is less than the engine knows. Shown by cases: an unknown outcome told as `outcome-unknown` and answered by the recorded outcome when the request is sent again; a server killed between the staging of an item's chunks and its block (nothing exists) and after the block landed (all of it exists) |
| P2 | `ItemRepository`: commits that name the same identity or the same item are each decided against what the ones before left, or fail `conflict-with-writer` | Kept, and coarser: it holds for every two units that write, whatever they name. In a process the queue; between two processes the slot (a case with two engines on one database: one commit, one `conflict-with-writer`, nothing of the second) |
| P4 | `HaystackStorage.background`: where the backend has one capacity, requests wait behind no more of the worker than its units in progress | One queue of units that write: `background` is `index`. Each poll of the worker for a job is a unit in the queue too (a unit that finds none writes nothing) |
| P5 | `HaystackStorage.migrate`: after a refused call every reader finds what it found before; a backend may keep what the call had prepared | The tables are made first, by repeatable statements, and stay; the layout of Haystack's kinds, of the account kinds and the binding of the activity project are one unit, which a refusal leaves unwritten |
| P12 | `HaystackStorage.initializeProjection`: in units of a bounded number of items | 32 items in a unit (and at most 8 MiB of them). Measured at 1 000 items: 24 ms an item whose projection is unchanged (three point reads of the index for each), against 3.5 ms on PostgreSQL in the same run |
| P18 | `HaystackStorage.migrate`: of concurrent calls one takes effect; another fails `conflict-with-writer` and, made again, finds the work done | As written (a case with two engines) |
| P19 | A unit lasts at most the store's bound: `unit-too-long` | 60 s from the opening read. An item commit is 10 statements and 88 ms at the median; a unit of start-up is the longest, 32 items |
| P20 | A unit changes at most the store's bound: `unit-too-large` | One block. A commit writes at most six row versions of Haystack's (the sixth is the item's weight row, since the follow-up of S2-H1) and two of the index, a document of at most 1 MiB twice among them; chunks are staged and do not count |

Not sentences, and new with the storage: Haystack's exact search (`search`, `complete`, `observedValues`) is
evaluated in the process over every current item read at the unit's snapshot, since the query language compares
numbers of any length exactly and walks pointers into a document, which ClickHouse's SQL has no counterpart for
(`Decimal` ends at 76 digits; PostgreSQL's `numeric` is what the language's bounds were taken from); its cost is that
of reading the corpus. And a query of the index through the routes pays one statement of the index's delivery check
for each hit (`HaystackRetrieval` asks `visible` hit by hit, which on PostgreSQL is a millisecond each).

### 6.5 What slice S2-PB did for Blabber's ports (2026-12-01)

Slice `agent/blabber-ports-second-store` decided the rows of the table that name a port of Blabber (P1, P2, P3, P11,
P17, P19, P20) with `PostgresChatStore` and `MemoryChatStore` in hand, as S2-P did for its ports, and wrote no
ClickHouse code. PostgreSQL's transactions and statements are as they were (the statement trace of Blabber's eight
PostgreSQL suites has the same transaction shapes before and after). The sentences before and after, what was read
for each and the evidence are in `docs/drafts/20261130-2100-ports-for-second-store.md`, section 9.

| # | Sentence now (`blabber.storage.ChatStore`, `ChatReads`, `ChatTransaction`) | What the engine of section 5 does for it |
|---|---|---|
| P1 | After `conflict-with-writer`, `unit-too-long` and `unit-too-large` nothing of the unit exists; any other failure of the store leaves the outcome unknown, the whole unit or nothing; `outcome-unknown` is the code of a store that knows it could not tell. `work` runs once | As for the account and Haystack adapters (6.3, 6.4): the engine's failures pass through. A post is recognised by its sender and request id, so the request sent again after an unknown outcome is stored or replayed |
| P2, P17 | `lockRoom`, `lockOrCreateRoom`, `lockParticipants`: of two units that call one of them for the same room, or name or write a common participant, one takes effect after the other and reads, from its call on, what the earlier left, or one fails `conflict-with-writer` and nothing of it exists. Empty for an absent room, which excludes nothing | Kept, and coarser: every two units that write are ordered, in a process by the queue, between processes by the slot. The calls take nothing and need read nothing more than the room: a unit reads one state from its opening read |
| P3 | `ChatStore.read` over `ChatReads` (the primitives without a write or an exclusion; `ChatTransaction` extends it): a unit that only reads sees what units that ended wrote; each call answers from one state, a caller's standing may be read at several; a store may give the whole unit one state and need not; it waits for no writer where the store can run it so | `ClickHouseEngine.read`: one snapshot for the unit, outside the queue. History, the roster, the room list, the live hints' reads, each page of a search and the reads of retention and of the projection at start run in it. A search's own check of its scope before and after the index then compares one state with itself: correct, and never a retry |
| P11 | Not adopted as proposed. An acknowledgement (`seen`, `markRead`, `touch`, `withdraw`) is a write of its unit: it writes its participant alone, as that participant is when it is written, against a head the room had no later than that (one state where the unit named the participant first; PostgreSQL gives no more under READ COMMITTED), outside the exclusion of the room; the acknowledged sequence only grows; every later unit reads it. Since slice S2-PB2 (Q271, below) a pull is `ChatStore.pull`, an operation of its own | A read mark and a report are each a writing unit in the queue, at the cost E16 measured (22 to 38 ms at the least). A pull reads at a snapshot outside the queue, and the acknowledgements of the pulls that wait are one block (below) |
| P19 | A store may bound how long a unit lasts: `unit-too-long`, nothing exists | 60 s from the opening read. No unit of a request does more than its request's bounds; the longest is a batch of the projection at start, 256 messages (`SearchService.ProjectionBatch`, a constant of the service): by the figures of 6.4, 24 to 88 ms an item, that is 6 to 23 s before load, which the adapter slice must measure against the bound |
| P20 | A store may bound what a unit changes: `unit-too-large`, nothing exists. `expire` grows with the room: a store may delete a part in one call and answers `more`, having deleted something; the retention pass asks again, each part in a unit of its own | One block. An archive ends at most `limits.participantsPerRoom` (1024 at most) participants; a post writes one message, at most 256 recipients and one index source, whose chunks are staged. `expire` deletes a bounded number of messages and left participants in a call and answers `more` |

**P11, what was found.** A pull's acknowledgement, sight and activity, a read mark and a person's report are each
visible at once to a reader other than their author. The wire contract says so ("The acknowledged sequence becomes the
larger of its old value and min(after, next), in the same state as the answer"; a returning session's `cursor` is "the
stored acknowledged sequence"; other tabs "learn the mark from the room list"; a written sight is a commit of the room
with a hint), and the contract suite reads the roster through another account right after a pull and expects the
acknowledgement and the sight (`blabber/contract-suite/src/suite/cursors.ts`). Units of work decide from them: the
cursor of a returning session, the outlooks stored with a post, the room list's counts of participants online and of
unread messages, the absence sweep. So a store may not show an acknowledgement later than its unit ends, and the port
does not say that it may. Only the acknowledged sequence is monotone; a sight and an activity are those of the
acknowledgement that took effect last. What remained, for the owner (decided since: below):

1. *A later durability, with the acknowledgement visible at once to every unit of the same process.* The adapter keeps
   the acknowledgements of a short interval in memory, reads them into every read of a participant, and writes them
   in one block. A pull is then a unit that only reads. What a client can observe of it: after a failure of the
   process or of the server within the interval, the roster and a returning session's cursor show an earlier
   acknowledgement, a read mark an earlier mark (the next pull, ping or displayed message records it again; a session
   keeps its own cursor, so nothing is delivered less than once), and a second process reads them late. It is a
   decision on durability (P10, Q3), and it needs one sentence in the port.
2. *Several acknowledgements in one block, each call waiting for its block.* Nothing a client observes changes and the
   port stays as it is; the engine needs the validation of read sets (5.4) or a group commit of units that commute.
3. *The cost as it is*: 26 to 45 pulls a second for the whole service with nothing else in the queue.

**P11, decided (Q271) and applied (slice S2-PB2, 2026-12-01).** The owner chose the second option in the form of a
port operation: `ChatStore.pull(pull, judge)` in place of a unit of work whose work the store cannot see
(`docs/drafts/20261130-2100-ports-for-second-store.md`, section 9.8, has the sentences, the evidence and the
PostgreSQL trace, which is unchanged). Group commit in the engine is not part of it. The port says: the answer is read
in one state (the participant, the judgement of the caller before anything is decided, the head, the messages up to
that head); the acknowledgement is decided there (the larger of what the participant has when it is written and the
smaller of the cursor and the answer's head, the sight, the activity where one is given) and may be written in a later
state, together with those of other pulls; the pull answers only when its acknowledgement is recorded, so every later
unit reads it; pulls of one participant commute but for the sight and the activity, which are those of the one
written last. A pull is one step for its participant (the review's follow-up, section 9.9 of the record): a unit of
work that names the participant reads the pull's acknowledgement, or the pull is decided wholly after it. A store that
writes later keeps that in its writing unit (`PullRule.Decided.written`): the answer stands where the participant is
as the snapshot had it in everything but what acknowledgements write and the head is the snapshot's; otherwise the
pull is decided again there, its caller judged again. Between the snapshot and the block only acknowledgements, posts
above the answer's head and retention can have taken effect, as on PostgreSQL between a pull's statements and its
commit. The rule is written
once (`blabber.storage.PullRule`, `Acknowledgement`); `PullRule.atSnapshot` is its form for this engine. What the
adapter of section 5 runs:

| | Before the port had the operation | With `ChatStore.pull` |
|---|---|---|
| One pull | a writing unit in the queue: the opening read, the participant, the standing, the acknowledgement's reads, the messages, the block, the read-back; the queue is held for all of it (E16's smallest unit, one read and one row, was 22 to 38 ms) | a unit that only reads, at a snapshot and outside the queue (the participant, the standing, the room, the messages: 4.7 to 7.3 ms a statement by 5.9), and one row in a block |
| N pulls at once (a post in a room wakes every waiting pull of the room) | N writing units one after another: 26 to 45 a second for the whole service with nothing else in the queue | N reads at snapshots beside each other and beside the queue; one writing unit for all of them: the opening read, the N participants and the heads of their rooms, one block of N rows and a header, the read-back. The queue is held once, for about what one pull held it, and longer by the reads of every pull that is decided again there (its participant changed, or a message was stored in its room since its snapshot: the standing and the messages once more) |
| When a pull answers | at its commit | when the block that holds its acknowledgement is committed (`fsync` as for every block, P10) |
| A block refused for another writer | the pull's unit fails `conflict-with-writer` | the adapter may read the participants again and send the block again (an acknowledgement commutes with every unit that does not end its participant), or fail the block's pulls `conflict-with-writer` |

Not measured: no adapter exists. The figures are those of 5.9; how many pulls one block takes in practice depends on
how many arrive while a block is on its way, which the adapter slice has to measure. A test store that behaves so
(`blabber.support.BatchingPullStore`, over the in-memory store) runs Blabber's service, store, failure, live, account
and route suites unchanged, and every case passed on it at the first run: no caller of a pull relied on more than the
port now says.

**Callers.** A route answers a unit that the store refused for another writer with `503 unavailable`, `Retry-After: 1`
and a message of its own, logs no failure, and the post limiter does not count the refused post; the client sends the
request again. Every other failure of the store is an outage's answer (`503`, `Retry-After: 5`) and one line that names
the route and the store's code; a post whose outcome is unknown stays counted once and its request id is stored or
replayed when it is sent again. Work that no client makes again repeats a refused unit at once, at most three times:
a room's retention (then the room is left to the next pass, as a room refused as too long or too large is, and the
other rooms are swept), a person's report and its end (then the report is dropped and the socket stays open), the
live hints' reads (then the socket closes with 1013), and a unit of the projection at start (then the start ends
with the store's code, as it does at once for every other class, and as Haystack's does). The shared indexing worker
is as S2-P left it.

**Open after the slices.** Of P11: a read mark and a person's report are still one writing unit each (a person's
pace; the read mark's write is the pull's clamp and could share its block, 9.8 of the record). Blabber's PostgreSQL
code outside `ChatStore`: the binding of declared
ids (`blabber.auth.DeclaredIds`, the table `declared_ids`), the names chat data retains (`ChatIdentityHistory`,
`ChatData`) and the caller's standing on the chat connection (`SqlStanding`, `ConnectionStanding`) take a
`java.sql.Connection`; a ClickHouse storage of Blabber needs them behind ports. A reload of the accounts that the
store refuses for another writer is published as a refused reload until the next one (`authReloadMs`); the account
service is the shared module's. A route answers `unit-too-long` and `unit-too-large` as an outage (`503` with
`Retry-After`), so a client sends the same request again, and the wire contract has no code for a failure that is
not to be repeated: the adapter slice has to measure that no route's unit nears a bound, and whether such a failure
gets a code of its own is the contract owner's. The batch of the projection at start (256 messages a unit) is to be
measured against the 60 s of a unit.

### 6.1 Owner decision Q254

Answered since the first version of this document: for values that PostgreSQL computes and callers observe, the port
fixes what is an identity, a limit or stored data (case folding of stored fragments, Find's matching rule, the read
budget's byte measure, cursor formats and page orders); ranking and the lexical query language are backend-defined,
and cursors name the rule that produced them, so that a cursor is refused across backends. P8 is thereby decided for
ranking and query language. What the fixed part costs on ClickHouse:

- *Case folding identical to the stored fragments' rule.* Today PostgreSQL folds (`lower(… COLLATE
  pg_unicode_fast)`). ClickHouse's `lowerUTF8` was not compared with it, and the design does not use it: the service
  folds, by the port's rule, when it writes a fragment and when it searches a needle, and ClickHouse compares bytes.
  Cost in ClickHouse: none; the folded text is stored beside the original, as today. Whether a rule the JVM can
  apply reproduces what PostgreSQL stored is a question for the port's definition and for the migration tool (not
  examined).
- *Find's matching rule* (a substring of the folded text) is `position(text, needle) > 0`, on bytes `[O E13 F]`. As
  written it is a scan of the folded column of the rows in scope. The binary has settings for evaluating `LIKE` through the text index
  (`text_index_like_min_pattern_length`, `use_text_index_like_evaluation_by_dictionary_scan`, tier Production `[R
  bin]`); whether that serves this rule was not tried.
- *The read budget's byte measure and byte-exact page cuts.* `length()` of a `String` is its length in bytes `[O E13
  F]`; a budget charged before rows are fetched is a `sum(length(…))` statement over the stored columns. The measure
  has to be the port's, computed alike by every store, not `to_jsonb(row)::text`.
- *Page orders.* `ORDER BY` of a `String` is the order of its UTF-8 bytes, which is what a `C` collation gives `[O
  E13 F]`. Lower-cased sort keys are stored folded (first item). Numbers inside cursors are the service's to format.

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
`chlab.NativeServer` in the experiments directory does exactly this in 40 lines, and all 18 experiments pass against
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
   delays it past the deadline, or sends it twice. The cases are those forced in E11: answer lost and repeated; repeat refused
   by `lease`; void header; used-up token (made by a block whose rows are deleted); `registered` after a restart; an
   attempt held back inside the restarted server until the writer has registered again (the case the review found).
   Fast and deterministic: part of the ordinary suites.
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

The first two are not answered yet and decide the most.

| # | Question | Options | Recommendation |
|---|---|---|---|
| Q1 | What drives the move to ClickHouse (not stated in the plan) | — | Needed to judge the two costs this design cannot remove: roughly 10 to 25 writing units per second per service through one queue (5.9), and a semantic leg that is an exact scan (2.6). If the driver is write scale or vector search at scale, this design is the wrong direction |
| Q2 | Target deployment | single node, self-hosted; replicated; managed | Decide before step 2 starts. This design assumes single node, self-hosted. Replicated changes cost and reads (5.10); managed is unexamined |
| Q3 | Durability of a commit | (a) `fsync` of every part: 5 to 15 ms more per commit on this host; (b) process-crash durability only: a power loss may lose or damage the last parts | (a). It is what PostgreSQL gives today. Test it against a power cut before production |
| Q4 | More than one process per service | (a) stand-by processes do not write (forward or read only); (b) they write and lose a share of their units; (c) validation of read sets in the adapter | (b) for `migrate`, (a) for Chronicle's `serve-standby` now, (c) only if measured need |
| Q5 | Read-only entry points on the unit-of-work ports (P3) | add them; or queue every unit | Add them, before the adapters are written |
| Q6 | New failures every port may raise: `outcome-unknown` (P1), `conflict-with-writer` (P2, P17, P18), `unit-too-long` (P19), `unit-too-large` (P20) | adopt; or keep the sentences and accept that this store breaks them | Adopt |
| Q7 | The semantic leg at Chronicle's size (2.6) | (a) exact scan, vectors ordered by what scopes are made of (needs P16): cheap only for scopes of tens of MiB of vectors, since a contiguous scope is read by one thread at 2 to 4 ms per MiB; (b) the vector index for wide scopes, post-filtered with a multiplier, its answer accepted only when the window is full, else the scan; (c) accept seconds per query | Measure on Chronicle's real vectors and scopes first: (a) fits readers with small scopes, (b) is needed for wide ones. Neither is built |
| Q8 | Lexical matching | ranking and query language are backend-defined (Q254, decided). Left: stemming in the adapter or not | No stemming: all words, case folded, score by matched words, under a rule name of its own |
| Q9 | Development fixture | runner script; `ContainerDef` | Runner script (section 7) |
| Q10 | Which ClickHouse | the nixpkgs build everywhere; the official image | One version for checks, development and production. nixpkgs has 26.10.4.207, the `26.10` tag is 26.10.18.3 today |
| Q11 | Lease renewals | in the log; or as rows outside it (5.6) | In the log first; decide with Chronicle's slice F |

## 10. Not verified

- Power loss. Every durability statement beyond a process crash is read, not observed.
- A token used up by a real kill between the log record and the part. Read in the source, simulated, never hit.
- What the commit protocol rests on beyond the experiments: that an `INSERT` answered as a duplicate implies the
  winner's part is visible (read in `commitPart`; 2 400 read-backs in E08 and the audits of E11 agree, which is not a
  proof); that the adapter's HTTP client never repeats a registration on its own; that one server runs on a data
  directory at a time (not examined); and the gap inside the server between the evaluation of the `CHECK`
  constraints and the commit of the same block, which the argument for I2 assumes short against 100 000 commits.
- The semantic leg at scale: E17 measures up to 1.6 GiB of vectors in one part, read from the page cache, one query
  at a time. The figures per GiB are extrapolations. Not measured: Chronicle's volume, cold reads, several queries at
  once, a table of many parts, the hybrid query, and the index with post-filtering as a fallback scheme.
- The reads of a Blabber post in E16 are assumed, not traced; no unit of Chronicle or of `initializeProjection` was
  modelled. E16's two runs differ by up to a factor of two (host load); neither is a benchmark.
- Staged batches (5.7): E18 runs the rule with statements. Not built or tested: a worker, parallel writers of one
  publication, the collector's row-count check, and a transport that repeats an acknowledged `INSERT` after more
  than 10 000 other blocks.
- Why a contiguous scope is read by so few threads even with both thresholds at 1 (3 streams, 2.6); other settings
  or a smaller granule were not tried for that case.
- An overlay larger than 100 000 rows (8 MiB) as external data, up to the limits of a unit (5.5).
- A replicated cluster, quorum settings, ClickHouse Cloud.
- The Nix build sandbox; a native image with any ClickHouse client; the http4s adapter itself (nothing in Scala was
  written). No contract suite ran against anything.
- Scale and time: tens of gigabytes; hours of commits beside merges; part counts over days; the collection of old
  versions and unreferenced rows (5.8), of which one statement was run; renewals outside the log; validation of read
  sets; several reads in one statement.
- Whether layout changes can be made atomic; errors after the HTTP headers; `distage-framework-docker` from munit;
  substring search through the text index; ClickHouse's own case folding against PostgreSQL's.
- The prototype is two writers in Python threads on one host. It is evidence for the protocol's steps, not for an
  implementation.

## 11. Corrections from the implementation (2026-11-30)

The engine of section 5 was built as `shared/clickhouse-runtime` (its README has the rest: the readings taken where
5.2 leaves a choice, the client, the tests). Five statements of this document are corrected here. Labels as in
section 1; `[O impl]`: observed with the implementation's suites on the nixpkgs server 26.10.4.207.

**(a) A token used up by a real kill is not a rarity (2.2, 5.3, 10).** Section 2.2 says of the state "token used up,
no block" that it was "not reached by random kills (the window is microseconds)", and section 10 that it was "never
hit". The implementation's randomised run (experiment 11 as a suite: two writers, a reader, `SIGKILL`s at moments the
writers' progress picks) met it twice in about 450 kills `[O impl]`. The second time with a trace of every statement
of both writers:

- both writers had committed slot 102 and sent their blocks for slot 103 at 21:15:58.050 and .054;
- the kill, asked for at .038, reached the server at about .104: both requests ended there without an answer, after
  50 ms, where an `INSERT` otherwise took 13 ms;
- the server answered again at .88. Each writer's repeat was refused `registered`, each registered a fresh id and read
  slot 103: empty. Both units were reported as not committed (the restart exit of 5.2);
- the next unit's `INSERT` under `slot-103` was answered `200` and its read-back found the slot empty; it took slot
  104 with the same `prev` and committed there (step 4 of 5.2). The audit after that run found one chain, with a gap in
  the slot numbers.

So one of the two blocks had recorded its token and not added its part when the server died, as 2.2 reads in the
source; the protocol handled it as designed. What is corrected is the estimate: with two writers whose blocks are in
flight together, and with `fsync` of every part, the state is an ordinary outcome of a kill. Why the window is that
wide (whether the token is recorded before a part's `fsync`) was not examined.

**(b) Staged tables are as durable as `control` (5.1, 5.3).** Section 5.1 gives the staged tables a deduplication
window only. A commit is durable by `fsync_after_insert` and `fsync_part_directory` (2.1, Q3: "It is what PostgreSQL
gives today"); a `control` row that survives a power loss must not name staged rows that did not. Corrected by the
integrator: every staged table has the same two settings,
`SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1`. The cost,
per staged `INSERT` at the median, one thread per statement, without / with the two settings `[O E19]`: 3 chunks 3.5 /
16.5 ms natively and 3.0 / 10.3 ms in Docker; 1 chunk 3.6 / 17.0 and 2.9 / 9.5; 64 vectors of 1024 dimensions 8.8 /
17.2 and 8.3 / 12.2. So 4 to 13 ms per staged `INSERT`, which the units of 5.9 that stage rows now pay once more
(the host was under load during both runs). Power loss itself remains untested (10).

**(c) Instants travel as epoch seconds (5.1, 5.2).** The prototype sent `issued_at` and `valid_until` as the text of
`toString(now64(3))`, a local time of the server, into `DateTime64` columns without a zone. Such a text is read back in
the server's zone and is ambiguous in the hour in which the clocks are set back: a stamp or a lease could be read an
hour off, and a lease an hour late lets a block land after it ended. The implementation reads the server's clock as
`toUnixTimestamp64Milli(now64(3))` and writes every instant as epoch seconds in ten digits with its fraction
(`1796069757.259`, `0000000005.001`); the columns of 5.1 are unchanged. Fewer than ten digits are read as a date, and
ten digits end on 2286-11-20, which is "the far future" of a unit without a lease `[O impl]`.

**(d) The deadline of a snapshot read is a scalar subquery (5.5).** "A statement carries the deadline as a server-side
check" cannot be a plain condition: `… WHERE kind = 'x' AND throwIf(now64(3) > …) = 0` is not evaluated when no row
reaches it, and the statement answers `200` after its deadline. `… AND (SELECT throwIf(now64(3) >
fromUnixTimestamp64Milli({deadline:Int64}), 'snapshot-expired')) = 0` is evaluated whatever the statement selects,
also on an empty table `[O impl]`. A scalar subquery named in a `WITH` clause and not used is not evaluated either.

**(e) Step 6 of 5.2 under a server that keeps answering a commit with another error.** "Unknown outcome (timeout,
reset, any other error)" is meant as written: an answer that is neither `200` nor one of the three refusals, also a
`200` that cannot be read (an intermediary's page, a body cut short), leaves the attempt's outcome unknown. The writer
repeats the same block; it stays in doubt, and the process starts no other writing unit, for as long as the server
answers so, and the caller is told `outcome-unknown` at the unit's deadline. When the server takes the block again,
the repeat lands, or is refused: by `not_stale` once the bound has passed since the opening read, which leads to the
close, or by `registered` after a restart. An error that does not end (the table was dropped) keeps the writer stopped
until an operator acts. This is the intended behaviour: after an attempt of unknown outcome nothing but the server's
answer to the block can say whether that attempt landed, and a writer that went on would break the order of 5.4.

**(f) An answer is the server's only if it names the statement's query id, and no profile decides a statement (2.1,
2.2, 5.2; added 2026-12-01, slice S2-E2).** Experiments 20 and 21 ran on the nixpkgs server 26.10.4.207 only. Step 4
of 5.2 reads "nothing in the slot" after an acknowledged `INSERT`
as a used-up token. That holds of the server's own acknowledgement and of nothing else `[O impl]`. A proxy that
answered one commit `INSERT` with an empty 200, without passing it on, made the writer commit in the next slot while
the slot's token was still free: a second writer at the same head committed there, and two headers named one `prev`
(I6). The client now sends every statement under a query id of its own and takes an answer for the server's only if
it names that id: ClickHouse 26.10.4.207 names the client's id in `X-ClickHouse-Query-Id` on every 200 and on every
refusal by a constraint, for every statement kind of the engine `[O E20]`. An answer without it leaves the attempt's
outcome unknown (step 6). The next slot after a used-up token is taken as a repeat is sent, after a pause and not by
a closing engine: the implementation had no pause there, and a store that showed every slot empty kept the writer from
ever closing. The same outcome as the proxy's, and others, came from the server itself under settings of a profile or
a session `[O E21]`: with `use_query_cache` a slot was read as it had been read before its block landed; with
`run_query_in_background` an `INSERT` was acknowledged before it was written; with
`empty_result_for_aggregation_by_empty_set` an empty slot answered no row; with `deduplicate_insert = 'disable'`, which
on this version decides before `insert_deduplicate` is asked, two blocks landed under one token (I2); with smaller
block-formation thresholds a unit of 40 row versions came in 40 blocks (I1, against 2.1's "one block below 1 048 449
rows and 256 MiB", which is true of the defaults). Experiment 21 tried every setting of `system.settings` against the
engine's statements; the engine sends each one by which an acknowledged answer came out otherwise (20 with every
statement, `deduplicate_insert` with a commit and a staged `INSERT`, five thresholds with a commit), and a user whose
profile holds them at other values is then answered as a user without one. What it cannot send is `filter`: a
request's is joined to the profile's, never put in its place. The settings are this version's; the experiment is to
be run again when the server's version changes (the module's README has the list and what was not examined).

**(g) What the retrieval adapter added to 5.1, 5.5 and 5.6 (slice S2-R, 2026-12-01).** The first adapter on the engine,
`shared/retrieval-clickhouse` (its README has the rows, the tables and the measurements), keeps 5.6 as written: a stage
for each `accept`, one `accepted` row that names the stage and its ordinals with their digests, a publication that
names the stages, the lease as `valid_until`. Where it had to decide what the design leaves open, or found it
otherwise:

- *5.1, the chunks' text index.* `preprocessor = lower(body)` folds ASCII letters only, so `Привет` would not find
  `привет`; Q8 recommends "case folded". The adapter folds in the JVM and stores a chunk's words beside its text
  (`words`, joined by spaces), and the server's index is over that column: the rule is the adapter's, whatever the
  server's functions do `[O impl]`.
- *5.1, parked heads.* The port's "kept but not indexed" for a head whose owner refuses indexing needs a place
  without an index: a second staged table (`retrieval_parked`); a head that is allowed again is matched there by a
  scan and copied to the indexed table by its publication.
- *5.6, where a publication's chunks are.* 5.6 lists the stages of the vectors. The chunks a publication was built
  from are named the same way: the publication carries the stage of the head's chunks, which are immutable, so
  nothing is copied there either.
- *5.6, the job.* One job row per source: the job of a new head takes the place of the earlier one. Nothing reads a
  superseded job again, and a claim of it finds another id.
- *5.5, an adapter's statement.* The server evaluates a common table expression again at each place that names it
  (observed: a table of the unit's state named twice costs twice), so a statement that needs a set of rows in several
  places reads it once, in a scalar subquery whose arrays the rest of the statement uses as constants; a scalar
  subquery is evaluated once however often it is named (the server's own count of rows read is the same) `[O impl]`.
  Parameters travel in the request line: what goes into an array parameter is made text that needs no escape
  (digests, base64url), and labels of any length become digests of 44 characters.
- *P7.* The exact comparison of an expiry does not need `Decimal(76, 38)`: the adapter stores a value as text of a
  sign and 76 digits that orders as the number does.
- *Cost on this port* `[O impl]`, nixpkgs server 26.10.4.207, 1 030 sources of 3 chunks, 768 dimensions, the host
  under load 20 to 47: a read of `control` has a floor of 4 to 5 ms whatever it returns (the opening read of a unit:
  5 ms), and a table of the unit's state of 1 030 keys costs 9 ms each time it is named. The statements alone:
  lexical 54 ms, semantic 88 ms (of which the scan of 9.6 MB of vectors about 25 ms), hybrid 206 ms, the claim's
  26 ms. One small source's way into the index (put, claim, accept, publish, four units): 215 ms. So 2.5's "70 to
  85 ms on 100 000 sources" for the lexical page is not what this layout costs: every statement reads every version
  of the namespace's rows of the kinds it uses, and nothing is collected yet (5.8).

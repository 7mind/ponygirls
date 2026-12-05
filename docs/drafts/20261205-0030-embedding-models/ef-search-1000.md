# `hnsw.ef_search` 1,000 instead of 200: what the change touches, and what it buys and costs

Unit AO5 of the campaign "embedding models" (owner's answer Q446). Sections 1 and 2 were committed before any timed
run and before the change. Lines are of this branch at `81c6bec3f`; "pgvector" is the source of the pinned 0.8.7.

## 1. Reading

**Where the value stands.** The constant `CandidatePolicy.efSearch` (`shared/retrieval-core/…/Retrieval.scala:90`)
has one reader, `CandidateSql.configureStatements` (`CandidateSql.scala:30-34`), run by the shared index
(`PostgresRetrieval.scala:402`) and by Chronicle's `SearchPolicy.configure` (`Search.scala:220`: for Search, `:414`,
Archive search, `ArchiveIndex.scala:503`, and the diagnostic `chronicle/eval/relevance/SearchDiagnostics.scala:173`).
`SearchPolicy.efSearch` (`Search.scala:126`) is an alias nothing reads. Literals that mirror production:
`chronicle/scripts/ann-budget.py:18`, `ann-recall-probe.py:23`, `upload-bounds.py:2498`; documents:
`chronicle/CONTRACT.md:192`, `chronicle/README.md:844`, `chronicle/scripts/ann-recall-probe.md:60`. B2's harness
(`scripts/embedding-benchmark/index_rules.py:21`) states the 200 its report measured, and stays.

**Tests.** None names the value. `SemanticLegBudgetTest` depends on what it implies: its first pass, bounded at one
scanned tuple, ends with the first batch (below), and its 400 hidden pieces (twice 200) are nearest the query among
630. Inferred: at 1,000 the first batch holds the whole index, the first pass is complete, and the cases that expect
a second pass or `unavailable` fail until more than 1,000 hidden pieces are nearest; to be reproduced first. The
shared candidate tests read small fixtures, and `PoolSuite:134,141` sets its own 321: expected to pass unchanged.

**Which services take the index path.**
- Chronicle on PostgreSQL: every semantic or hybrid search without a scope of sessions and every semantic operand
  of Archive search (`LegPass.Index`, `Search.scala:347-349`). The reader's visibility and the filters are a
  predicate inside that index scan (`:331`): a search within a project or of one owner's sessions is on the index
  path. A short first pass is run again, exactly at up to 20,000 visible pieces, else through the index with the
  same `ef_search` (`SemanticLeg.scala:56,66-73`). Under a scope of sessions the leg is ranked exactly
  (`Search.scala:430-431`): the change does not touch it.
- Haystack and Manure on PostgreSQL (`SemanticScan.Adaptive(20000)`): the chunks a query may see are counted up to
  20,001 (`PostgresRetrieval.scala:358-363`); up to 20,000 are ranked exactly, no setting applied (`:402`); above,
  the index is asked for 4,000 chunks (`:410`). The sample's Haystack holds 4,300 chunks (`benchmark-dataset.md`,
  section 6): its searches are exact until one caller sees more than 20,000. Manure's count was not read (unknown).
- Blabber: `SemanticScan.Exact` (`PostgresBlabberStorage.scala:72`), never. No ClickHouse store has a vector index.

**What a larger `ef_search` does** (at most 1,000: `hnsw.h:62`). An iterative scan returns in batches of at most
`ef_search` rows: the first is the graph search with a candidate list of that size (`hnswscan.c:60`), each later one
resumes from the nearest `ef_search` candidates discarded so far (`:73-91`). In `strict_order` a row nearer than the
last one returned is dropped (`:318-324`). The bounds are consulted only when a batch is used up (`:254-271`): at
`max_scan_tuples` entries loaded (`hnswutils.c:908-909`; "does not affect the initial scan", `hnsw.c:101`) or above
`work_mem` times the multiplier (`hnswscan.c:160`) the search ends and what was discarded is returned nearest first.
- Inferred, not established by B2: at 200 a window of 1,000 is five batches or more, and near rows a later batch
  finds are dropped; at 1,000 an unfiltered window is the first batch, in order, and no bound is consulted.
- Chronicle's first pass (200,000 entries, `SemanticLeg.scala:17,39`; 16 MiB at the role's `work_mem` of 4 MB,
  `test-ann-budget.sh:4`). **In entries loaded a scan at 1,000 cannot end earlier than at 200**: it ends at the first
  batch end at or past a bound, and its batches are larger. In rows returned, reading does not decide: every loaded
  entry is returned unless strict order drops it, and larger batches should drop fewer (inferred); the scoped
  benchmark counts short legs, the ANN budget check runs the crowded case. Memory follows the entries loaded: at "≈
  200 B per entry" (`SemanticLeg.scala:15`) 16 MiB are about 80,000, so it may end a first pass first (inferred).

**The statement's time bound.** A tool's read sets `statement_timeout` to 5 s (`ReadMaterialization.scala:29`), the
tightest; a browser's search has the pool's (30 s, `chronicle/config.example.json:6`), Archive search 30 s.

## 2. The rule block of the benchmark (before the first timed run)

- **Setup.** B2's cluster again (`index_bench.py start`, `load`, `prewarm`; the load files of `index/full/` under a
  new name, so that B2's answers stay), with the one index `ann768`; the dev shell's PostgreSQL 18.7, pgvector 0.8.7.
- **"Again" tolerates** nothing for what is determined: this unit's measure over B2's saved answers gives B2's
  figures (81.85, 752, 82, 58.82; at 1,000: 94.01, 1,048, 14, 66.20); the loaded rows and sums equal the file's; the
  exact ten of each query equal B2's, 1,435 of 1,435. The index is built anew by four parallel workers, another
  graph: at 200, agreement@10 within 2.0 points of 81.85 and recall@10 on S within 2.0 of 58.82. Outside: **stop**.
- **Quality** (1,435 queries, first pass, window 1,000, at 200, 400, 1,000): agreement@10 of pieces with exact (B2's
  measure), queries with the exact ten and with none; agreement of the ten sessions with those of the exact
  statement (index scans off), queries with the same ten; recall@10 of the target on S; queries with fewer than
  1,000 candidates. Differences to 200 by B1's paired bootstrap. B2 computed no nDCG@10 (the index returns pieces no
  judge graded); none is computed. **Stop** unless the 95 % interval of agreement@10, 1,000 minus 200, is above 0.
- **Time.** One warm-up and 12 timed rounds; slots 200, 400, 1,000 and 200 again (the control), their order rotated
  one place a round; every query once per slot, one client, `EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)` of the whole
  statement as B2 timed it; `/proc/loadavg` around each round. Per round: median and 95th percentile over queries
  per slot, as ratios to the first 200. A ratio is read as a difference only if its range over the rounds lies
  outside the control's. A control whose ratio of medians leaves 0.90 to 1.10: the host did not let the method
  measure; reported so, not run again. **Stop** if the 95th percentile at 1,000 exceeds 5,000 ms in any round.
- **Scoped.** The queries of S whose target's session has a project, each within that project: the candidate
  statement with the scope as a correlated sub-select behind `OFFSET 0` (production's shape, not its joins), against
  the scope's pieces ranked exactly. Quality as above, over all and by the scope's share of the pieces (up to 1 %, 1
  to 10 %, above); a short leg has fewer rows than min(1,000, the scope's pieces). Time over a seeded sample of 300
  of them (seed 20261205), rounds as above; the 5 s stop holds here too.
- **The price**: the ratio of medians 1,000 to 200 with its range over rounds beside the control's; the same for
  400. **Before the change is committed:** `SemanticLegBudgetTest`'s expected failure is reproduced at 1,000; a
  failure a fixture scaled with the setting does not remove, or one of the ANN budget check at 1,000, stops the unit.

# `hnsw.ef_search` 1,000 instead of 200: what the change touches, and what it buys and costs

Unit AO5 of the campaign "embedding models" (owner's answer Q446, 2026-12-05). Sections 1 and 2 were committed
before any timed run and before the change; lines are of this branch at `81c6bec3f`; "pgvector" is the source of the
pinned 0.8.7 (`src/` of the derivation the dev shell's PostgreSQL 18.7 is built with).

## 1. Reading

**Where the value stands.** The constant `CandidatePolicy.efSearch` (`shared/retrieval-core/…/Retrieval.scala:90`)
has one reader, `CandidateSql.configureStatements` (`CandidateSql.scala:30-34`), run by the shared index
(`PostgresRetrieval.scala:402`) and by Chronicle's `SearchPolicy.configure` (`Search.scala:220`: through
`SemanticLeg.configure` for Search, `:414`, and Archive search, `ArchiveIndex.scala:503`; and by the diagnostic
`chronicle/eval/relevance/SearchDiagnostics.scala:173`). `SearchPolicy.efSearch` (`Search.scala:126`) is an alias
nothing reads. Literals that mirror production: `chronicle/scripts/ann-budget.py:18`, `ann-recall-probe.py:23`,
`upload-bounds.py:2498`; documents: `chronicle/CONTRACT.md:192`, `chronicle/README.md:844`,
`chronicle/scripts/ann-recall-probe.md:60`. B2's harness (`scripts/embedding-benchmark/index_rules.py:21`, asserted
by `test_index_rules.py:30`) states the 200 its report measured: it stays, and this unit passes the setting beside it.

**Tests.** None names the value. `SemanticLegBudgetTest` depends on what it implies: its first pass is bounded at one
scanned tuple, so it ends with the first batch (below), and the fixture puts 400 hidden pieces (twice 200) nearest
the query among 630. Inferred: at 1,000 the first batch holds every entry of that index, the first pass is complete,
and the cases that expect a second pass or `unavailable` fail until more than 1,000 hidden pieces are nearest; to be
reproduced before the fixture is changed. The shared candidate tests (`SemanticWindowTest`,
`AuthorizedCandidateTest`, `IndexingPreferenceGateTest` of `shared/retrieval-postgres`) read small fixtures through
the index and name no batch size: expected to pass unchanged. `PoolSuite:134,141` sets its own 321 to test the
pool's reset, not the constant.

**Which services take the index path.**
- Chronicle on PostgreSQL: every semantic or hybrid search without a scope of sessions and every semantic operand
  of Archive search (`LegPass.Index`, `Search.scala:347-349`). The reader's visibility and the filters (project,
  branch, tags, time) are a predicate inside that index scan (`Search.scala:331`): a search within a project or of
  one owner's sessions is on the index path. A short first pass is run again, exactly at up to 20,000 visible
  pieces, else through the index with the same `ef_search` (`SemanticLeg.scala:56,66-73`). Under a scope of sessions
  the leg is ranked exactly (`Search.scala:430-431`): the change does not touch it.
- Haystack and Manure on PostgreSQL (`SemanticScan.Adaptive(20000)`, account-controlled): the chunks a query may see
  are counted up to 20,001 (`PostgresRetrieval.scala:358-363`); up to 20,000 are ranked exactly and no setting is
  applied (`:402`), above that the index is asked for 4,000 chunks (`:410`). The sample's Haystack holds 4,300 chunks
  (`benchmark-dataset.md`, section 6): its searches are exact, and the change does nothing there until one caller
  sees more than 20,000. Manure's count was not read (unknown); the rule is the same.
- Blabber: `SemanticScan.Exact` (`PostgresBlabberStorage.scala:72`), never. The ClickHouse stores have no vector index.

**What a larger `ef_search` does** (range 1 to 1,000: `hnsw.h:62`, `hnsw.c:93-95`). An iterative scan returns in
batches of at most `ef_search` rows: the first is the graph search with a candidate list of that size
(`hnswscan.c:60`), each later one resumes from the nearest `ef_search` candidates discarded so far (`:73-91`). In
`strict_order` a row nearer than the last one returned is dropped (`:318-324`). The bounds are consulted only when a
batch is used up (`:254-271`): at `max_scan_tuples` entries loaded (counted in `hnswutils.c:908-909`; "approximate
and does not affect the initial scan", `hnsw.c:101`) or above `work_mem` times the multiplier (`hnswscan.c:160`) the
graph is searched no further and what was discarded is returned nearest first.
- Inferred, not established by B2: at 200 a window of 1,000 is five batches or more, and near rows a later batch
  finds are dropped; at 1,000 an unfiltered window is the first batch, in order, and no bound is consulted.
- Chronicle's first pass (200,000 entries, `SemanticLeg.scala:17,39`; 16 MiB at the role's `work_mem` of 4 MB,
  `test-ann-budget.sh:4`). **In entries loaded a scan at 1,000 cannot end earlier than at 200**: it ends at the first
  batch end at or past a bound, and its batches are larger, so it passes a bound by more. In rows returned, reading
  does not decide: every loaded entry is returned unless strict order drops it, and larger batches should drop fewer
  (inferred); the scoped benchmark counts short legs per setting and the ANN budget check runs the crowded case.
  Memory follows the entries loaded, not the setting; by the "≈ 200 B per entry" of `SemanticLeg.scala:15` 16 MiB are
  about 80,000 entries, so the memory bound may end a first pass before the tuple bound at either setting (inferred).

**The time bound of the statement.** A tool's read sets `statement_timeout` to 5 s for its transaction
(`ReadMaterialization.scala:29`); a browser's search has the pool's `databaseLimits.statementTimeoutMs` (30 s in
`chronicle/config.example.json:6`), Archive search 30 s (`ArchiveSearch.scala:14`). The tightest, 5 s, is the bound.

## 2. The rule block of the benchmark (before the first timed run)

- **Setup.** B2's cluster again (`index_bench.py start`, `load`, `prewarm`; the load files of `index/full/` under a
  new name, so that B2's answers stay), with the one index `ann768`; the prefix indexes are not built. PostgreSQL
  18.7 and pgvector 0.8.7 of the dev shell (another build of the same versions than B2's).
- **"Again" tolerates** nothing for what is determined: this unit's measure over B2's saved answers gives B2's
  printed figures (81.85, 752, 82, 58.82; at 1,000: 94.01, 1,048, 14, 66.20); the loaded rows and sums equal the
  file's; the exact ten of each query equal B2's for 1,435 of 1,435. The index is built anew by four parallel
  workers and is another graph (B2 measured no spread over builds): at 200, agreement@10 within 2.0 points of 81.85
  and recall@10 on S within 2.0 of 58.82 (the bound of B2's rule; a sixth of the effect). Outside: **stop**.
- **Quality** (1,435 queries, first pass, window 1,000, at 200, 400, 1,000): agreement@10 of pieces with exact (B2's
  measure), queries with the exact ten and with none; agreement of the ten sessions with those of the exact
  statement (index scans off), queries with the same ten; recall@10 of the target on S; queries with fewer than
  1,000 candidates. Differences to 200 with B1's paired bootstrap (10,000 resamples, seed 20261205). B2 computed no
  nDCG@10 (the index returns pieces no judge graded); none is computed here. **Stop** unless the 95 % interval of
  agreement@10 at 1,000 minus at 200 lies above 0.
- **Time.** One warm-up and 12 timed rounds; slots 200, 400, 1,000 and 200 again (the control), their order rotated
  one place a round; every query once per slot and round, one client, `EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)` of
  the whole statement as B2 timed it (candidate statement and second ranking); `/proc/loadavg` before and after
  each round. Per round: median and 95th percentile (nearest rank) over queries per slot, as ratios to the first
  200. A ratio is read as a difference only if its range over the rounds lies outside the control's. A control
  whose ratio of medians leaves 0.90 to 1.10 in a round means the host did not let the method measure: reported so,
  not run again for a better one. **Stop** if the 95th percentile at 1,000 exceeds 5,000 ms in any round.
- **Scoped.** The queries of S whose target's session has a project, each within that project: the candidate
  statement with the scope as a correlated sub-select behind `OFFSET 0` (production's shape; its joins are not
  reproduced), against the scope's pieces ranked exactly. Quality as above over all of them and by the scope's
  share of the pieces (up to 1 %, 1 to 10 %, above); a short leg has fewer rows than min(1,000, the scope's pieces).
  Time over a seeded sample of 300 of them (seed 20261205), rounds as above; the 5 s stop holds here too.
- **The price**: the ratio of medians 1,000 to 200 with its range over rounds beside the control's, and the same
  for 400. **After the benchmark, before the change is committed:** `SemanticLegBudgetTest`'s expected failure is
  reproduced at 1,000; a failure of it that a fixture scaled with the setting does not remove, or a failure of the
  ANN budget check at 1,000, stops the unit.

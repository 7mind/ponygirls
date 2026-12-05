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

## 3. What was run

2026-12-05, 15:23 to 19:10 UTC, on the benchmark's host (128 cores, shared; load average 20 to 230 meanwhile).
Aggregates only: no query, no piece, no id, no project's name. The answers, the plans' figures and the logs are
private, in the benchmark's data directory under `index/ao5/` and `logs/ao5*`; the scripts are
`scripts/embedding-benchmark/ef_search_rules.py`, `ef_search_bench.py`, `ef_search_measure.py` beside B2's, which
are unchanged.

- The cluster as B2's (`index_bench.py start`, `load`): 1,858,117 pieces of 3,953 sessions and the 1,435 queries
  from B2's load files; the server's count and both sums equal the file's. PostgreSQL 18.7 with pgvector 0.8.7 of the
  dev shell, which is another build of those versions than the one B2 ran. One index, production's form
  (`ann768`), built by four parallel workers while the exact statements ran beside it: 3.07 GiB (B2's: 3.08).
- **Again.** This unit's measure over B2's saved answers gives B2's figures to the digit (81.85, 752, 82, 58.82;
  at 1,000: 94.01, 1,048, 14, 66.20). The exact ten of every query equal B2's (1,435 of 1,435). On the new index
  production's setting gives agreement@10 82.89 (B2: 81.85, +1.04) and recall@10 on S 59.97 (B2: 58.82, +1.15):
  within the 2.0 points the rule block allowed. At 1,000: 94.60 and 66.94 (B2's diagnostic: 94.01 and 66.20).
- The exact statement (production's statement with index scans off) returned its full window and ten sessions for
  every query; its ten pieces are the reference's for 1,426 of 1,435. For the other 9 the two lists hold other
  pieces at exactly the same ten distances (equal pieces in several sessions, B2's section 8; the reference's
  superset of 50 does not hold all of them). Its recall@10 on S is 68.66, as B1's exact search.
- Each setting asked twice gave the same answer for 1,435 of 1,435 queries (scoped: 1,219 of 1,219). Of the 83,280
  timed statements every one scanned the vector index and none read a block from outside shared buffers.

## 4. Quality of the first pass without a scope

1,435 queries, window 1,000. Differences are to 200 over the same queries, with the 95 % interval of B1's paired
bootstrap. "Exact" for pieces is B2's reference; for sessions it is the ten sessions of the exact statement.

| `ef_search` | agreement@10 of pieces with exact | difference to 200 | queries with the exact ten pieces | with none | agreement of the ten sessions | difference to 200 | queries with the same ten sessions | with the same first session | S: recall@10 of the target | difference to 200 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 200 | 82.89 | | 741 | 65 | 80.72 | | 612 | 1,210 | 59.97 | |
| 400 | 89.44 | +6.55 (+5.71 to +7.47) | 891 | 24 | 87.58 | +6.86 (+6.08 to +7.69) | 749 | 1,298 | 63.74 | +3.77 (+2.54 to +5.09) |
| 1,000 | 94.60 | +11.71 (+10.59 to +12.93) | 1,060 | 8 | 93.76 | +13.03 (+11.98 to +14.14) | 945 | 1,365 | 66.94 | +6.97 (+5.41 to +8.61) |
| exact | 100 | | 1,435 | 0 | 100 | | 1,435 | 1,435 | 68.66 | |

- At 200 the first pass returns the exact ten sessions for 612 of 1,435 queries (43 %), at 400 for 749 (52 %), at
  1,000 for 945 (66 %). The first session is the exact one for 84 %, 90 % and 95 %.
- Of the 8.7 points of recall@10 that the index loses against exact search at 200, 1,000 recovers 7.0 and 400
  recovers 3.8.
- By slice, agreement@10 of pieces at 200, 400, 1,000: R (46 queries) 91.52, 95.43, 96.52; T (170) 86.18, 91.71,
  96.24; S (1,219) 82.11, 88.90, 94.30. Every slice gains at each step; the intervals of R are wide (+5.00, +1.52 to
  +10.22 at 1,000).
- One query of 1,435 came back short at every setting (350 candidates, as in B2: its section 2); no other.
- No nDCG@10: B2 computed none, and the index's answers hold pieces that no judge graded.

## 5. Time of the statement without a scope

One warm-up round and 12 timed rounds; in a round every query runs once in each of four slots (200, 400, 1,000,
and 200 again as the control) whose order moves one place a round; one client; the server's execution time of the
whole statement (candidate statement and second ranking). Ratios are to the first 200 of the same round.

| Slot | Ratio of medians: median of 12 rounds (lowest to highest) | Ratio of 95th percentiles | Ratio of round totals | Median, ms (lowest to highest round) | 95th percentile, ms | Slowest statement, ms | Blocks of the candidate statement | of the whole statement |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 200 | 1 | 1 | 1 | 49.4 (47.0 to 54.6) | 76.4 (72.3 to 93.4) | 238 | 23,095 | 27,094 |
| 400 | 1.015 (0.949 to 1.071) | 0.946 (0.928 to 1.002) | 0.992 (0.961 to 1.049) | 50.6 (47.5 to 52.6) | 72.6 (68.0 to 87.3) | 214 | 23,198 | 27,197 |
| 1,000 | 0.894 (0.826 to 0.955) | 0.776 (0.746 to 0.799) | 0.869 (0.834 to 0.920) | 44.3 (41.9 to 46.9) | 59.1 (55.0 to 73.6) | 157 | 20,324 | 24,322 |
| 200 again (control) | 1.015 (0.952 to 1.056) | 1.003 (0.961 to 1.019) | 1.012 (0.958 to 1.050) | 50.6 (47.6 to 52.0) | 76.2 (72.4 to 91.1) | 270 | 23,095 | 27,094 |

**What the control gives, before any ratio is read.** The same setting measured against itself differs by up to
5.6 % in a round's median, 3.9 % in its 95th percentile and 5.0 % in its total. Its ratio of medians follows the
order of the slots: 1.05 to 1.06 in the rounds where the control is a query's first statement, 0.95 to 0.99 where
the first 200 is, 1.01 to 1.02 in the others (there the control runs just before the first 200). A statement that
runs earlier for a query is slower, by up to about 5 %; the rotation gives every slot every place three times. The
control stays within 0.90 to 1.10, so the host let the method measure.

**Read by the rule** (a ratio is a difference only if its range over the rounds lies outside the control's):
- 1,000 against 200: the 95th percentile is lower, 0.776 (0.746 to 0.799) against the control's 0.961 to 1.019,
  and so is a round's total, 0.869 (0.834 to 0.920) against 0.958 to 1.050. The ratio of medians, 0.894 (0.826 to
  0.955), reaches into the control's range (0.952 to 1.056) in one round of 12, a round in which 1,000 is each
  query's first statement, and is by the rule **not** read as a difference; the other 11 rounds lie below every
  round of the control.
- 400 against 200: no ratio is outside the control's range. 400 costs what 200 costs.
- The statement at 1,000 touches fewer blocks than at 200 (20,324 against 23,095 in the candidate statement):
  observed. That its window is one batch where 200 resumes the scan four times or more is the reading of section 1;
  the benchmark did not count batches.

The milliseconds are of a warm cache (every block in shared buffers), one client, this host: they say nothing of
the team's server. The reading taken there (`production-readings/README.md`, `40-index-agreement`) ran the three
settings in a fixed order from a cold start and is no comparison of them.

| Round | Order of the slots (c: the control) | Load before (1, 5, 15 min) | Load after | Seconds | Medians 400/200 | 1,000/200 | control | 95th percentiles 400/200 | 1,000/200 | control |
|---:|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 400 1000 200c 200 | 50 42 54 | 44 42 51 | 302 | 1.037 | 0.892 | 1.010 | 0.993 | 0.775 | 1.002 |
| 2 | 1000 200c 200 400 | 44 42 51 | 21 34 45 | 304 | 1.014 | 0.932 | 1.016 | 0.942 | 0.793 | 0.994 |
| 3 | 200c 200 400 1000 | 21 34 45 | 22 27 40 | 280 | 1.011 | 0.892 | 1.055 | 0.936 | 0.757 | 1.019 |
| 4 | 200 400 1000 200c | 22 27 40 | 89 57 47 | 320 | 0.949 | 0.826 | 0.952 | 0.934 | 0.788 | 0.975 |
| 5 | 400 1000 200c 200 | 89 57 47 | 50 46 45 | 284 | 1.071 | 0.914 | 1.014 | 1.002 | 0.780 | 1.001 |
| 6 | 1000 200c 200 400 | 50 46 45 | 51 44 44 | 288 | 1.021 | 0.955 | 1.024 | 0.964 | 0.799 | 1.003 |
| 7 | 200c 200 400 1000 | 51 44 44 | 31 35 40 | 289 | 1.014 | 0.890 | 1.056 | 0.946 | 0.768 | 1.017 |
| 8 | 200 400 1000 200c | 31 35 40 | 41 43 42 | 299 | 0.995 | 0.871 | 0.985 | 0.945 | 0.746 | 0.980 |
| 9 | 400 1000 200c 200 | 41 43 42 | 39 40 41 | 287 | 1.060 | 0.909 | 1.008 | 0.986 | 0.781 | 1.007 |
| 10 | 1000 200c 200 400 | 39 40 41 | 25 32 38 | 300 | 1.019 | 0.923 | 1.016 | 0.935 | 0.777 | 1.007 |
| 11 | 200c 200 400 1000 | 25 32 38 | 34 32 36 | 287 | 1.016 | 0.896 | 1.052 | 0.947 | 0.763 | 1.014 |
| 12 | 200 400 1000 200c | 34 32 36 | 57 45 40 | 291 | 0.972 | 0.853 | 0.964 | 0.928 | 0.770 | 0.961 |

## 6. A search within one project

Production ranks a search under a scope of sessions exactly (`Search.scala:430-431`); a project filter and the
reader's visibility stand inside the index scan (section 1). The benchmark's scoped query is the second kind: each
of the 1,219 queries of slice S within the project of its target's session (236 projects of the sample's 667; no
target is without a project or in two), the scope as a correlated sub-select behind `OFFSET 0` in the candidate
statement. "Exact" is the scope's pieces ranked by the stored vector, in the form of production's exact pass. A
short leg has fewer rows than min(1,000, the scope's pieces).

| Scope's share of all pieces (its pieces) | Queries | `ef_search` | agreement@10 of pieces with exact | difference to 200 | queries with the exact ten | with none | agreement of the ten sessions | difference to 200 | S: recall@10 of the target | difference to 200 | short legs | mean rows of a leg |
|---|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| all | 1,219 | 200 | 80.39 | | 614 | 82 | 85.07 | | 78.26 | | 272 | 843.1 |
| | | 400 | 86.55 | +6.16 (+5.18 to +7.18) | 737 | 43 | 89.49 | +4.42 (+3.77 to +5.14) | 80.72 | +2.46 (+1.48 to +3.53) | 272 | 843.5 |
| | | 1,000 | 92.72 | +12.32 (+10.95 to +13.76) | 871 | 10 | 94.12 | +9.05 (+8.11 to +10.07) | 82.61 | +4.35 (+3.04 to +5.74) | 270 | 844.8 |
| up to 1 % (110 to 11,800) | 338 | 200 | 80.18 | | 170 | 22 | 99.28 | | 99.70 | | 268 | 437.5 |
| | | 400 | 84.41 | +4.23 (+2.78 to +5.92) | 197 | 15 | 99.34 | +0.06 (+0.00 to +0.18) | 99.70 | +0.00 | 268 | 439.3 |
| | | 1,000 | 90.56 | +10.38 (+7.96 to +12.90) | 231 | 1 | 99.52 | +0.24 (+0.03 to +0.56) | 100.00 | +0.30 (+0.00 to +0.89) | 267 | 443.5 |
| 1 to 10 % (21,062 to 162,164) | 261 | 200 | 75.79 | | 136 | 33 | 79.73 | | 83.14 | | 3 | 998.6 |
| | | 400 | 84.41 | +8.62 (+5.90 to +11.61) | 163 | 18 | 84.56 | +4.83 (+3.41 to +6.40) | 86.59 | +3.45 (+0.77 to +6.13) | 3 | 998.6 |
| | | 1,000 | 91.88 | +16.09 (+12.53 to +19.81) | 197 | 6 | 90.46 | +10.73 (+8.62 to +12.91) | 88.12 | +4.98 (+1.92 to +8.43) | 2 | 999.0 |
| above 10 % (one project: 953,105) | 620 | 200 | 82.45 | | 308 | 27 | 79.56 | | 64.52 | | 1 | 998.7 |
| | | 400 | 88.63 | +6.18 (+4.97 to +7.50) | 377 | 10 | 86.19 | +6.63 (+5.52 to +7.84) | 67.90 | +3.39 (+1.94 to +5.00) | 1 | 998.7 |
| | | 1,000 | 94.24 | +11.79 (+10.11 to +13.56) | 443 | 3 | 92.71 | +13.15 (+11.66 to +14.73) | 70.81 | +6.29 (+4.03 to +8.55) | 1 | 998.7 |

Exact search within the scope finds the target of 84.33 of the 1,219 queries.

- **The gain is the same in kind under a scope**: +12.32 points of agreement at 1,000 over all scoped queries
  (+11.71 without a scope).
- **Short legs do not grow with the setting**: 272, 272 and 270 of 1,219. This answers section 1's open question
  for this corpus: a scan at 1,000 that a bound ends returns no fewer rows than at 200 (mean rows of a leg in the
  small scopes 437.5, 439.3, 443.5). Nearly all short legs are of the scopes of at most 11,800 pieces (268 of 338
  queries there): the first pass ends at its bounds before it has met 1,000 of the scope's pieces, at every
  setting. Production runs such a leg again, exactly (the scope is below 20,000 pieces), so its answer is exact
  whatever the setting; the first pass's agreement in that row is not what a caller gets for those 268.
- The one sample holds one project with half of the pieces; 620 of the 1,219 queries are within it.

Time: 300 of the 1,219 queries (seeded sample), rounds as in section 5.

| Slot | Ratio of medians: median of 12 rounds (lowest to highest) | Ratio of 95th percentiles | Ratio of round totals | Median, ms (lowest to highest round) | 95th percentile, ms | Slowest statement, ms | Blocks of the candidate statement |
|---|---:|---:|---:|---:|---:|---:|---:|
| 200 | 1 | 1 | 1 | 115.4 (108.8 to 161.5) | 561.2 (501.0 to 838.4) | 1,099 | 153,885 |
| 400 | 0.967 (0.903 to 1.038) | 1.006 (0.919 to 1.047) | 0.992 (0.974 to 1.012) | 111.4 (103.2 to 154.2) | 547.6 (498.6 to 843.2) | 1,239 | 154,546 |
| 1,000 | 0.987 (0.921 to 1.094) | 1.018 (0.932 to 1.063) | 1.022 (0.998 to 1.049) | 115.4 (104.2 to 158.9) | 547.8 (521.3 to 857.8) | 1,330 | 159,879 |
| 200 again (control) | 1.000 (0.952 to 1.038) | 1.004 (0.931 to 1.042) | 1.005 (0.982 to 1.013) | 115.2 (109.2 to 163.7) | 544.2 (503.9 to 816.7) | 1,209 | 153,885 |

The control stays within 0.90 to 1.10. **No ratio of 400 or of 1,000 lies outside the control's range**: by the
rule a scoped statement costs the same at the three settings. Beside the rule: a round's total at 1,000 is above
the first 200's in 11 of 12 rounds (1.022, 0.998 to 1.049; the control 1.005, 0.982 to 1.013), and the statement
touches 3.9 % more blocks. By the scope's share, the median and the 95th percentile over queries of a query's median
over the rounds, and the blocks of the candidate statement (not ruled on; the queries of a band are few):

| Scope's share | Queries timed | 200: median ms, 95th percentile ms, blocks | 400 | 1,000 | 200 again |
|---|---:|---:|---:|---:|---:|
| up to 1 % | 72 | 486.5, 555.5, 424,778 | 486.0, 547.8, 427,334 | 504.2, 579.1, 442,068 | 482.8, 568.3, 424,778 |
| 1 to 10 % | 66 | 240.9, 428.2, 141,241 | 237.6, 433.0, 142,024 | 238.0, 436.7, 143,591 | 236.6, 420.1, 141,241 |
| above 10 % | 162 | 74.3, 148.7, 38,639 | 71.8, 144.3, 38,409 | 83.6, 144.7, 41,097 | 73.9, 159.5, 38,639 |

In the small scopes a scan runs to its bounds at every setting (about 425,000 blocks, half a second here); at 1,000
it passes them by more (4 % more blocks), as section 1 read from the code. Within the large project the median is
12 % higher at 1,000 (83.6 ms against 74.3; the control 73.9) and the 95th percentile is not. The scope here is one
cheap sub-select a row; production's authorization joins several tables at every row the scan meets, so a scoped
statement there costs more a row at every setting, and these milliseconds are not its.

| Round | Order of the slots (c: the control) | Load before (1, 5, 15 min) | Load after | Seconds | Medians 400/200 | 1,000/200 | control | 95th percentiles 400/200 | 1,000/200 | control |
|---:|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 400 1000 200c 200 | 77 64 60 | 53 65 62 | 246 | 1.026 | 1.000 | 0.994 | 1.033 | 1.015 | 0.991 |
| 2 | 1000 200c 200 400 | 53 65 62 | 58 63 62 | 267 | 0.958 | 1.014 | 0.997 | 1.022 | 1.011 | 1.034 |
| 3 | 200c 200 400 1000 | 58 63 62 | 58 58 60 | 256 | 0.986 | 0.966 | 1.038 | 0.935 | 0.977 | 0.950 |
| 4 | 200 400 1000 200c | 58 58 60 | 36 48 56 | 243 | 0.912 | 0.921 | 0.978 | 0.995 | 1.063 | 1.006 |
| 5 | 400 1000 200c 200 | 36 48 56 | 50 50 55 | 248 | 1.014 | 0.976 | 1.004 | 0.994 | 1.037 | 1.003 |
| 6 | 1000 200c 200 400 | 50 50 55 | 57 56 56 | 260 | 0.979 | 1.094 | 1.006 | 1.007 | 0.994 | 1.042 |
| 7 | 200c 200 400 1000 | 57 56 56 | 40 55 56 | 253 | 0.977 | 0.992 | 1.037 | 0.919 | 0.932 | 0.931 |
| 8 | 200 400 1000 200c | 40 55 56 | 84 65 60 | 247 | 0.903 | 0.969 | 0.952 | 1.008 | 1.012 | 1.011 |
| 9 | 400 1000 200c 200 | 84 65 60 | 65 72 64 | 265 | 1.038 | 1.020 | 0.992 | 0.999 | 1.021 | 0.962 |
| 10 | 1000 200c 200 400 | 65 72 64 | 99 92 75 | 299 | 0.935 | 0.991 | 1.013 | 1.031 | 1.058 | 1.030 |
| 11 | 200c 200 400 1000 | 99 92 75 | 147 166 115 | 368 | 0.954 | 0.984 | 1.013 | 1.006 | 1.023 | 0.974 |
| 12 | 200 400 1000 200c | 147 166 115 | 81 111 104 | 255 | 0.934 | 0.951 | 0.958 | 1.047 | 1.033 | 1.020 |

## 7. What the rule block yields

No stop condition was met.

| Condition of the rule block | Observed |
|---|---|
| B2's figures at 200 come out again | to the digit from B2's answers; on the new index +1.04 and +1.15 points (bound 2.0) |
| agreement@10 at 1,000 above 200 | +11.71, interval +10.59 to +12.93 |
| the control within 0.90 to 1.10 | 0.952 to 1.056 without a scope, 0.952 to 1.038 scoped |
| 95th percentile at 1,000 at most 5,000 ms in every round | at most 73.6 ms without a scope, 857.8 ms scoped (slowest single statements: 157 ms and 1,330 ms) |
| the budget test and the ANN budget check at 1,000 | pass (section 8) |

**The price.** Without a scope: the ratio of medians 1,000 to 200 is 0.894 (0.826 to 0.955 over 12 rounds), beside
the control's 1.015 (0.952 to 1.056); the 95th percentile's 0.776 (0.746 to 0.799), beside 1.003 (0.961 to 1.019).
On this sample the statement at 1,000 is not slower than at 200, and its slow end is faster. For 400: 1.015 (0.949
to 1.071) and 0.946 (0.928 to 1.002): the same cost as 200, for about half of the gain. Scoped to a project: 0.987
(0.921 to 1.094) for 1,000 and 0.967 (0.903 to 1.038) for 400, beside the control's 1.000 (0.952 to 1.038): no
difference by the rule, and beside the rule 2 % more in a round's total and 4 % more blocks at 1,000.

## 8. The change, and the runs on it

The change (commit `1efd69439`): `CandidatePolicy.efSearch` 1,000; a test of `RetrievalCoreTest` that states the four
settings as production sets them (it failed at 200 before the constant changed); `SemanticLegBudgetTest`'s fixture;
the literals of `chronicle/scripts/ann-budget.py`, `ann-recall-probe.py`, `upload-bounds.py`; the number in
`chronicle/CONTRACT.md`, `chronicle/README.md`, `chronicle/scripts/ann-recall-probe.md`. Nothing else of the
candidate policy changed. The recall probe's gate asks for the same ANN settings in a baseline and in a run
(`ann-recall-probe.md`, the gate's conditions), so a baseline taken at 200 is refused against a run at 1,000.

**What the setting changes for a crowded leg, and the budget test.** Reproduced first: with the constant at 1,000
and the fixture unchanged, 2 of the 8 cases of `SemanticLegBudgetTest` failed, the two that expect `unavailable`
from a first pass bounded at one tuple ("a leg the second pass cannot complete …", "under a scope …"). Such a pass
ends with its first batch; at 200 that batch met only the 400 hidden pieces nearest the query, at 1,000 it holds
every entry of an index of 630, so the leg is complete. That is the behaviour the setting changes: **a leg whose
nearest entries are fewer than about 1,000 invisible ones is no longer short after one batch**; in production a
first pass is not bounded at one batch but at 200,000 entries or 16 MiB, so a leg is short there only behind far
more invisible entries than a batch, at either setting. The fixture now takes its size from the constant: two
hidden sessions of `CandidatePolicy.efSearch` pieces each (twice a batch; 2,000), spread between 0.002 and 0.252
from the query. With it the 8 cases pass at 1,000 and, with the constant put back for one run, at 200. One
assertion of the case "disabled nearest rows …" changed with the fixture: it asserted that the reader who shares a
group with the hidden owner finds 15 sessions; 2,000 hidden pieces alone fill the window of 1,000, so it now
asserts that the two hidden sessions are the first two hits, which holds at any value of the constant.

**Haystack and Manure: the sample cannot show the change.** Their index takes the approximate path only when one
query may see more than 20,000 chunks (`CandidatePolicy.exactScanChunks`, `Retrieval.scala:86`; the count that
decides, `PostgresRetrieval.scala:358-363`). The sample's Haystack holds 4,300 chunks in all, Manure's count was not
read, and no figure of this benchmark is of the shared index's statement (4,000 chunks a window, best chunk a
source). For both services the change is a setting that today's Haystack never reaches; what it does above the
threshold is inferred from Chronicle's statement, not measured. Blabber never takes the path.

Runs, on the tree that `1efd69439` commits (they preceded the commit, and no file of it changed in between; one
sbt at a time, inside `nix develop .#chronicle`, each on an owned cluster):

| Run | Result |
|---|---|
| `retrievalCore/testFull` | 4 suites, 29 cases, 0 failed, 0 ignored |
| `retrievalPostgres/testFull` | 18 suites, 323 cases, 0 failed, 0 ignored (among them `PostgresSemanticWindowTest` 3, `PostgresAuthorizedCandidateTest` 4, `PostgresIndexingPreferenceGateTest` 14, `PostgresRetrievalContractTest` 48) |
| Chronicle, `testOnly` of 17 suites that run a semantic leg on PostgreSQL | 185 cases, 0 failed, 0 ignored: `SemanticLegBudgetTest` 8, `IndexedSearchTest` 3, `IndexedSearchSnapshotTest` 1, `SearchIndexPostgresTest` 44, `SearchMaintenancePostgresTest` 5, `SearchRulesPostgresTest` 29, `GenerationLineageTest` 6, `StagedGenerationTest` 10, `ArchiveSearchTest` 12, `ArchiveIndexTest` 6, `ArchiveRelevanceTest` 11, `ArchiveLiteralWitnessTest` 4, `PostgresBehaviorTest` 19, `VersionedSearchTest` 1, `IncrementalPublicationDifferentialTest` 7, `EmbeddingIdentityStartTest` 15, `EmbeddingHoldTest` 4 |
| `python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'` | 92 tests (B2's 82 and 10 of this unit's rules) |
| `chronicle/scripts/test-ann-budget.sh`, the native server built from this tree (`nix build .#chronicle.nativeArtifact`; its source holds `efSearch = 1000`) | second run: `{"invisibleRows": 220000, "backgroundSeconds": 945.5, "searchRows": 300100, "insertSeconds": 381.2, "seconds": 1539.4, "checks": 15, "failed": 0}` |

The ANN budget check ran twice. **The first run failed in its setup, before any assertion**: PostgreSQL answered
`unexpected data beyond EOF in block 28235 of relation …` to the statement that builds the background archive
(19:36:06 UTC). In that minute this unit ran `du` over the check's data directory, on the file system of which
B2's data directory warns that it can misread a fresh file under a concurrent walk. That the walk was the cause is
inferred, not established. The directory was removed and the check run once more in a new one that nothing read
meanwhile: 15 of 15, as above. In it the first pass alone, under production's settings at 1,000, returned 1,000
rows before the 220,000 invisible entries and 1 row behind them (in flight, and rolled back), in about 450 ms; the
server answered the complete window in each state. Its project-filtered search (10 sessions; exact after a short
first pass) took 5.5, 4.3 and 4.1 s as a whole request; no run at 200 was made beside it, so the check gives no
comparison of that time.

## 9. Limits, what was not verified, and what was removed

- Everything of sections 4 to 6 is of the sample (1.86 million pieces of 3,953 sessions, one bulk build of the
  index) and of the first pass alone. The team's index is about three times as large and was built by single
  inserts; the reading taken there (`production-readings/README.md`) found the same kind of difference between the
  settings and no fair timing. One build: the spread over builds is known only from B2's index and this one (1.0
  point of agreement at 200, 0.6 at 1,000).
- The times are of a warm cache and one client. Nothing here measures concurrent searches, a cold cache, or the
  memory of a scan; that a scan's memory follows the entries it loads and not the setting is read from the code
  (section 1), and the blocks of a scan that runs to its bounds were 4 % more at 1,000.
- The scoped statement carries a cheap predicate (section 6). The 1,219 scoped queries are synthetic, and half of
  them fall into one project; the first-pass figures of the small scopes are of legs that production runs again
  exactly.
- Why 1,000 returns nearer rows was not established by measurement: the benchmark counted neither batches nor
  dropped rows. Section 1's reading of pgvector's code is the explanation offered.
- The hybrid search's semantic leg is the same statement; its lexical leg and the fusion are not in the figures.
- Not run: `scripts/verify` (the coordinator's); `chronicle/scripts/test-upload-bounds.sh H`, which reads
  production's settings from `upload-bounds.py:2498` (changed here) and takes up to 9 hours by its header, beyond
  the on-demand checks of under an hour that a unit runs; the Haystack, Manure and Blabber suites and the ClickHouse
  suites (inferred from section 1: none of them reaches the approximate scan's setting, the shared index's own
  suites do). `chronicle/eval/relevance/SearchDiagnostics.scala` reads the constant and was not run.
- Removed: the benchmark's server was stopped and its cluster directory deleted (`index_bench.py stop`,
  `destroy`, 19:10 UTC); both data directories of the ANN budget check and its servers are gone; no process of
  this unit runs. Kept, private: `index/ao5/` (the answers, the rounds' figures, `metrics.json`; its load files are
  links to B2's) and `logs/ao5*`.

Reproducing, after `index_bench.py start` and `load --name <set>` on B2's load files:

    python3 ef_search_bench.py build|exact --connections 12|answers --ef-search N|rounds --rounds 13 --label timed
    python3 ef_search_bench.py scopes --run tuning|scoped-exact --connections 12|scoped-answers --ef-search N
    python3 ef_search_bench.py scoped-rounds --rounds 13 --label timed --sample 300
    python3 ef_search_measure.py --run tuning --name <set> --earlier full --rounds-label timed

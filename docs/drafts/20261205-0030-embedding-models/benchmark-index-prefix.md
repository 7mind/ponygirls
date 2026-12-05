# An index over a prefix of the stored vector, on a real pgvector index

Unit B2 of the campaign "embedding models". Run on 2026-12-05 (UTC). Aggregates only: no query, no piece, no id.
The answers, the plans and the logs are private, in the benchmark's data directory under `index/`; the scripts are
in `scripts/embedding-benchmark/` (`index_*.py`, `precision_*.py`). The scratch PostgreSQL was stopped and its
directory deleted at the end (section 9).

B1 compared an index over a prefix with exact search ([benchmark-results-tuning.md](benchmark-results-tuning.md),
arms `eg2-256>768` and `eg2-128>768`). Production does not search exactly. This document compares the prefix
indexes with **production's own form**: an HNSW index over the full 768 dimensions as 2-byte floats, asked for 1,000
candidates, which are ranked again by the stored vector.

All figures are points of a 0 to 100 scale unless a ratio is named. A difference is to `ann768` over the same
queries, with the 95 % interval of B1's paired bootstrap (10,000 resamples, seed 20261205). Times are given as
ratios between arms that ran interleaved, never in milliseconds: the host was busy with other work throughout
(load average 40 to 95 on 128 cores).

## 1. What the rule yields

**Nothing.** Neither prefix index is within the rule's bounds of production's form on both measures.

- `ann256` (index over the 256 prefix): agreement@10 with the exact ranking is 80.20 against 81.85 for `ann768`, a
  difference of −1.65 (interval −3.10 to −0.24); the bounds are −1.0 and −2.0. Its recall@10 of the target on slice
  S is 59.97 against 58.82: +1.15 (interval −0.74 to +3.04), within the bounds.
- `ann128`: agreement@10 70.93, −10.92 (interval −12.56 to −9.27). Recall@10 on S 58.24: −0.57, with the lower end
  of its interval at −2.71, beyond the bound of −2.0.

What the prefix indexes cost and save, not ruled on: the index over 256 has 0.41 of the size of the one over 768 and
its queries took 0.87 of the time (0.86 to 0.89 over seven rounds; the control, `ann768` against itself, 0.99 to
1.02); the index over 128 has 0.28 of the size and took 0.93 of the time (0.90 to 0.94). Both prefix indexes touch
more blocks for a query than the full one (section 4).

**A fact beside the rule, which the reader of the decision needs.** Production's form itself is far from exact
search on this corpus: `ann768` returns the exact ten nearest pieces for 752 of 1,435 queries and none of them for
82; its recall@10 of the target on slice S is 58.82, where exact search over the same vectors gave 68.66 (B1, arm
`eg2-768`). The candidate window does not change this (section 5); the setting `hnsw.ef_search` does: with 1,000
instead of production's 200, outside the method, `ann768` reaches 94.01 agreement and 66.20 recall, and `ann256` is
then within the rule's bounds of it on both measures (section 6). Between the two settings `ann768` differs by 12.2
points of agreement (no interval was computed for that difference); the 256 prefix differs from `ann768` by 1.65
under production's setting.

## 2. Production's form: what was taken from the code, and what was left out

Taken:

- The index: `chronicle/server/src/main/scala/chronicle/PostgresLifecycle.scala:107`,
  `USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops)`, with no parameters, so pgvector's
  defaults (m 16, ef_construction 64). No migration creates it; the brief's pointer to `chronicle/migrations` finds
  only the column (`002.sql`: `embedding vector`).
- The candidate statement: `Search.scala:332`, `ann AS MATERIALIZED(SELECT … ORDER BY` the distance of
  `CandidateSql.annDistance` (`shared/retrieval-core/…/CandidateSql.scala:12`:
  `l2_normalize(column)::halfvec(d) <=> l2_normalize(?::vector)::halfvec(d)`) `LIMIT` `candidatesPerLeg`.
- The ranking again: `CandidateSql.scala:28`, `embedding <=> ?::vector AS distance` over the candidates, then one
  row a session at its best piece (`DISTINCT ON`).
- The settings: `CandidateSql.scala:30–34` with the values of `Retrieval.scala:83–92`:
  `hnsw.iterative_scan = strict_order`, `hnsw.ef_search = 200`, `hnsw.max_scan_tuples = 200000`,
  `hnsw.scan_mem_multiplier = 4`; candidate window 1,000.
- A prefix arm is the same statement with `subvector(embedding,1,N)` in the index expression and the same prefix of
  the query's vector: `l2_normalize(subvector(embedding,1,256))::halfvec(256)`.

Left out, because a table of vectors cannot carry it:

- The conditions of the candidate statement: `vector_dims(embedding)=768`, the index profile, the reader's
  authorization and the call's filters, and the partial index's predicate. Every row here is visible, so the index
  scan rejects nothing; in production rejected entries spend the scan's budget.
- The second pass for a candidate statement that comes back short (`SemanticLeg.scala:50`): no statement here
  needed it (one query got fewer than 1,000 candidates from `ann768`, see section 5).
- The lexical leg of a hybrid search and the fusion of ranks; the session's metadata and the page of hits.
- Production orders equal scores by session, the piece's ordinal and its id; here by session and row number.
- Production's rows are written one by one over time; here the index was built in one statement with four parallel
  workers over a loaded table. `work_mem` is PostgreSQL's default (4 MB), which with the multiplier above bounds the
  scan's memory; production's value was not read.
- The stored vectors are B1's 2-byte copies of the model's output, widened to 4-byte floats (section 7 measures
  what that changes).

## 3. Setup and checks

- Table `pieces(id bigint, session integer, embedding vector(768))`: 1,858,117 rows, 3,953 sessions; the 1,435
  scored tuning queries of the slices R (46), T (170) and S (1,219) as vectors. No text entered the database.
- PostgreSQL 18.7 with pgvector 0.8.7 from the repository's dev shell; cluster under the data directory, socket
  under `/run/user/<uid>/`, no TCP; `shared_buffers` 24 GB; `fsync` off; no autovacuum; no checkpoint during the run.
- After loading, the server's row count, number of sessions, sum of the vectors' norms and sum of the absolute first
  components equal the file's (the sums to 9 significant digits).
- Every relation was read into shared buffers before the queries (12.5 GB). Of the 45,920 statements of the eight
  rounds none read a block from outside shared buffers, and each used an index scan (`EXPLAIN (ANALYZE, BUFFERS)`
  of every one).
- The exact reference: for each query the 50 nearest pieces by exact cosine in 4-byte floats (numpy), ranked by the
  server's own `<=>` on the stored vector with the statement's tie order, top 10. In the smoke run the baseline's
  statement with index scans disabled gave exactly this list for 50 of 50 queries.
- Smoke run (100,000 pieces, 50 queries): every stage gave output; `ann768` asked twice answered the same for 50 of
  50; then the full run. In the full run `ann768` asked twice answered the same for 1,435 of 1,435 at each window.

## 4. Results at production's settings

Measures 1 and 2:

| Arm | agreement@10 with exact | difference to ann768 (95 % interval) | queries with the exact top 10 | queries with none of it | S: recall@10 of the target | difference to ann768 (95 % interval) |
|---|---:|---:|---:|---:|---:|---:|
| ann768 | 81.85 | +0.00 (+0.00 to +0.00) | 752 | 82 | 58.82 | +0.00 (+0.00 to +0.00) |
| ann256 | 80.20 | -1.65 (-3.10 to -0.24) | 683 | 64 | 59.97 | +1.15 (-0.74 to +3.04) |
| ann128 | 70.93 | -10.92 (-12.56 to -9.27) | 529 | 90 | 58.24 | -0.57 (-2.71 to +1.56) |

agreement@10 by slice (means):

| Slice | Queries | ann768 | ann256 | ann128 |
|---|---:|---:|---:|---:|
| R | 46 | 91.96 | 87.83 | 81.30 |
| S | 1219 | 80.69 | 79.18 | 70.02 |
| T | 170 | 87.47 | 85.47 | 74.65 |

Measure 3, the indexes (one build each; the build time includes writing the index to a file system that takes
about 2 ms a block: for `ann768` the progress view showed nine tenths of the rows inserted after 5 of its 19
minutes, so most of a build's time here is writing, which follows the size):

| Arm | Size | Ratio to ann768 | Build time, ratio to ann768 |
|---|---:|---:|---:|
| ann768 | 3.08 GiB | 1.000 | 1.000 |
| ann256 | 1.25 GiB | 0.406 | 0.476 |
| ann128 | 0.86 GiB | 0.279 | 0.407 |

The table with its vectors is 7.27 GiB; the three indexes together are 5.19 GiB.

Measure 4, the cost of a query. Blocks are 8 KiB buffers touched, the same in every round. Times: one warm-up round
and seven timed rounds, in each round every query once per slot, the slots' order rotated by round, one client; a
round's ratio is the slot's total time over all queries to that of `ann768`'s first slot in the same round.

| Slot | Blocks of the candidate statement | Blocks of the whole statement | Time per round, ratio to ann768: median (lowest to highest of 7 rounds) | Median over queries, ratio | 95th percentile over queries, ratio |
|---|---:|---:|---:|---:|---:|
| ann768 | 23515 | 27514 | 1.000 (1.000 to 1.000) | 1.000 | 1.000 |
| ann256 | 24597 | 28597 | 0.874 (0.856 to 0.894) | 0.898 | 0.877 |
| ann128 | 27738 | 31738 | 0.926 (0.903 to 0.942) | 0.965 | 0.911 |
| ann768 again (control) | 23515 | 27514 | 1.012 (0.991 to 1.022) | 1.017 | 1.028 |

The control's spread is 0.99 to 1.02. Both prefix indexes are faster than `ann768` by more than that: the 256
prefix by about 13 %, the 128 prefix by about 7 %. The 128 prefix is slower than the 256 prefix (its seven ratios
all lie above the 256 prefix's). The scan over a prefix touches more blocks, not fewer: 24,597 and 27,738 against
23,515; the time it saves does not come from fewer blocks. About 4,000 blocks of every statement are the 1,000
stored vectors fetched for the second ranking.

The rule:

| Arm | agreement@10 within the bounds | S recall@10 within the bounds |
|---|---|---|
| ann128 | fails | fails |
| ann256 | fails | holds |

The rule yields nothing.

## 5. Sensitivity: half and double the candidate window

Window 500:

| Arm | agreement@10 with exact | difference to ann768 (95 % interval) | queries with the exact top 10 | queries with none of it | S: recall@10 of the target | difference to ann768 (95 % interval) |
|---|---:|---:|---:|---:|---:|---:|
| ann768 | 81.85 | +0.00 (+0.00 to +0.00) | 752 | 82 | 58.82 | +0.00 (+0.00 to +0.00) |
| ann256 | 80.18 | -1.67 (-3.12 to -0.26) | 682 | 64 | 59.97 | +1.15 (-0.74 to +3.04) |
| ann128 | 68.75 | -13.11 (-14.77 to -11.43) | 494 | 108 | 56.36 | -2.46 (-4.68 to -0.25) |

Blocks of the candidate statement and of the whole statement: ann768 12,948 and 14,947; ann256 13,351 and 15,351;
ann128 14,958 and 16,958.

Window 2,000:

| Arm | agreement@10 with exact | difference to ann768 (95 % interval) | queries with the exact top 10 | queries with none of it | S: recall@10 of the target | difference to ann768 (95 % interval) |
|---|---:|---:|---:|---:|---:|---:|
| ann768 | 81.85 | +0.00 (+0.00 to +0.00) | 752 | 82 | 58.82 | +0.00 (+0.00 to +0.00) |
| ann256 | 80.20 | -1.65 (-3.10 to -0.24) | 683 | 64 | 60.21 | +1.39 (-0.49 to +3.28) |
| ann128 | 72.86 | -8.99 (-10.59 to -7.38) | 554 | 80 | 59.56 | +0.74 (-1.31 to +2.87) |

Blocks: ann768 43,299 and 51,294; ann256 45,405 and 53,405; ann128 50,944 and 58,944.

- The agreement of `ann768` and of `ann256` does not move with the window (81.85; 80.18 to 80.20). That fits the
  scan's rule as pgvector documents `strict_order` (after its first step of `ef_search` entries the scan continues
  and returns pieces in the order of their distance, so none nearer than those already returned); pgvector's code
  was not read for it. `ann128` gains from a larger window (68.75, 70.93, 72.86): its candidates are ranked again
  by 768 dimensions, and a larger window holds more of the exact top 10.
- The blocks grow in proportion to the window. One query of 1,435 got fewer candidates than the window from
  `ann768` at each of the three windows.

## 6. Outside the method: the same with `hnsw.ef_search = 1000`

Added after the figures above were seen, to tell whether production's form misses because of the candidate window
or because of the scan's first step; not ruled on, no timing, one pass. Everything else as in section 4.

| Arm | agreement@10 with exact | difference to ann768 (95 % interval) | queries with the exact top 10 | queries with none of it | S: recall@10 of the target | difference to ann768 (95 % interval) |
|---|---:|---:|---:|---:|---:|---:|
| ann768 | 94.01 | +0.00 (+0.00 to +0.00) | 1048 | 14 | 66.20 | +0.00 (+0.00 to +0.00) |
| ann256 | 93.13 | -0.88 (-1.69 to -0.06) | 991 | 5 | 65.71 | -0.49 (-1.72 to +0.66) |
| ann128 | 83.69 | -10.32 (-11.51 to -9.12) | 706 | 15 | 63.00 | -3.20 (-4.84 to -1.64) |

With five times the first step, `ann768` agrees with exact search on 94.01 instead of 81.85 and finds the target of
66.20 of the synthetic queries instead of 58.82 (exact search: 68.66). `ann256` is then 0.88 below it in agreement
(interval −1.69 to −0.06) and 0.49 below in recall (interval −1.72 to +0.66): within the rule's bounds, had the rule
been about this setting. What the larger setting costs in time and blocks was not measured.

## 7. What 2-byte storage does to a ranking, and the sizes of the stored forms

A seeded sample of 200,000 pieces and the 1,435 queries were embedded again with the stock model and kept as the
4-byte floats it returns; the 2-byte form is their rounding. Exact ranking by cosine over the sample, from each form:

| | |
|---|---:|
| agreement@10 of the two rankings | 99.97 |
| queries whose ten nearest pieces differ as a set | 5 of 1,435 (one piece each) |
| queries whose ten nearest are the same pieces in another order | 40 |
| largest rounding of a component | 0.00012 |

The sizes of the three stored forms as one-column tables of all 1,858,117 pieces, with the storage mode PostgreSQL
gives the column:

| Form | Rows | Total size | Table | Out-of-line store with its index | Storage mode |
|---|---:|---:|---:|---:|---|
| vector(768) | 1858117 | 7.26 GiB | 0.09 GiB | 7.17 GiB | external |
| halfvec(768) | 1858117 | 2.84 GiB | 2.84 GiB | 0.00 GiB | external |
| halfvec(256) | 1858117 | 1.01 GiB | 1.01 GiB | 0.00 GiB | external |

All three columns have the storage mode `external` (out of line when the row is too long, never compressed). A
4-byte vector of 768 dimensions is 3,080 bytes, longer than a row may be in a page of the table, so every one is
stored out of line; a 2-byte vector of 768 dimensions is 1,544 bytes and stays in the row. The 2-byte form of 768
dimensions takes 0.39 of the 4-byte form, the 2-byte prefix of 256 dimensions 0.14.

## 8. Limits

- The corpus is the sample of B1 (3,953 sessions of about 12,400); the archive's index is larger and was built by
  single inserts. Neither the sizes' ratios nor the agreement need be the same there.
- The index of each arm was built once: the agreement of an HNSW index varies with the build (the order of
  insertion, here of four parallel workers). The intervals are over queries, not over builds.
- 1,219 of the 1,435 queries are synthetic (slice S); the slices R and T agree with the exact ranking more often
  than S for every arm (section 4).
- agreement@10 counts pieces. Where several pieces are equally near (restored copies of a session hold equal
  pieces), an arm that returns another of them counts as missing one; counted by distance instead (a piece at most
  as far as the exact tenth), `ann768` is at 82.25 instead of 81.85, the prefix arms 0.4 to 0.5 higher as well.
- The timing is of the server's execution of one statement by one client with everything in memory, under a host
  load whose effect the control shows as about 2 % between two slots of a round; it says nothing of concurrent
  queries or of a cold cache.
- Why production's form misses what it misses was not investigated beyond sections 5 and 6.

## 9. Reproducing, and what was removed

    python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'      # 82 tests

`index_prepare.py` (numpy: the COPY files, the reference's superset, the checks' sums), `index_bench.py` (`start`,
`load`, `build`, `prewarm`, `answers`, `rounds`, `sizes`, `stop`, `destroy`), `index_measure.py`, `index_tables.py`;
`precision_prepare.py`, `embed.py --store f32`, `precision_measure.py`. The server was stopped
(`index_bench.py stop`) and the cluster directory `pg/` removed (`index_bench.py destroy`) after the last
measurement; the COPY files, the answers, the plans' figures and `metrics.json` remain under `index/`.

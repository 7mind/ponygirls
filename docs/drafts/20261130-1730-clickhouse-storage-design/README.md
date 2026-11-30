# Experiments for the ClickHouse storage design

Evidence for `docs/drafts/20261130-1730-clickhouse-storage-design.md`. Not production code, not wired into the build,
no test of the repository. Each script asks one question, prints what it expects and what it observed, and exits 1 if
any step differed. `chlab.py` holds the shared helpers; every statement goes through ClickHouse's HTTP interface.

## Running

From the repository root, with `python3` and either Docker or a `clickhouse` binary:

    python3 docs/drafts/20261130-1730-clickhouse-storage-design/01_insert_atomicity.py      # one experiment, Docker
    docs/drafts/20261130-1730-clickhouse-storage-design/run_all.sh                          # all, into results/docker/
    CH_DESIGN_NATIVE="$(nix build --inputs-from . nixpkgs#clickhouse --no-link --print-out-paths)/bin/clickhouse" \
      docs/drafts/20261130-1730-clickhouse-storage-design/run_all.sh                        # all, into results/native/

- **Docker**: image `clickhouse/clickhouse-server:26.10`, which was 26.10.18.3 on 2026-11-30, digest
  `sha256:27ee5c679cf6c69784ac3f8cac4a6b51fa876f61add555668501f6d1d5955ace`. One container per experiment, named
  `ponygirls-ch-design-<experiment>`, HTTP port published on `127.0.0.1` only, 4 CPUs and 6 GiB (16 GiB for 01 and
  06), no host mount (data in the image's anonymous volume), removed with its volume when the script ends. The only
  variable set in a container is a throwaway password the image requires.
- **Native**: the binary named by `CH_DESIGN_NATIVE` as a process the script owns: embedded configuration, data and
  logs in a temporary directory, free loopback ports, killed and removed when the script ends. Used with the build of
  the flake's pinned nixpkgs, 26.10.4.207. This is the shape of a Nix check that owns its server.

`results/docker/` and `results/native/` hold the output of the runs of 2026-11-30 as plain text, one file per
experiment. Latencies are of this host (virtual disks, shared with other work) and of nothing else.

## Experiments and results

All 18 gave the same outcomes on both servers. 05, 08, 11 and 13 were changed and 15 to 18 added after the reviews
of 2026-11-30; the result files are those of the final scripts and of the final section 5.1 of the design.

Latencies were taken in two runs. `13_model_checks`, `16_unit_throughput` and `17_exact_scan_cost` have a second
file, `*.earlier.txt`: the run of about 19:00 UTC. The files without that suffix are of about 19:30 UTC, when the
host had a load average near 100 on 128 cores (not recorded for the first run); they are up to twice as slow. "D" = Docker 26.10.18.3, "N" = native 26.10.4.207.

| Script | Question | Result |
|---|---|---|
| `01_insert_atomicity.py` | What does one `INSERT` leave when it fails or the server is killed during it, with and without a materialized view? | Single block: nothing after an exception, nothing after `SIGKILL` during the write of the temporary part (26 MiB in it), everything after `SIGKILL` right after the acknowledgement. Several blocks: 49 000 of 100 000 rows stay. A view's target is empty while another connection already reads the source rows, and stays empty after `SIGKILL`. Defaults: `async_insert = 1`, `fsync_after_insert = 0` |
| `02_idempotent_retry.py` | Can an `INSERT` with an unknown outcome be sent again without writing twice (non-replicated MergeTree)? | Not by default (window 0: two copies). With `non_replicated_deduplication_window` and a token: the repeat is dropped, also after `SIGKILL`, also with other rows; not after more inserts than the window. A repeat fills a view target that a kill left empty (3, 3, 0 → 3, 3, 3); with `deduplicate_blocks_in_dependent_materialized_views = 0` it duplicates (3, 6, 6) |
| `03_small_commits.py` | Cost of many small synchronous inserts, parts, read-after-write | `INSERT` p50 / p99: D 2.2 / 4.0 ms, N 1.9 / 7.5 ms; with `fsync` of every part D 7.2 / 22 ms, N 16.6 / 46 ms (root disk); journal with two views D 6.7 ms. At most 6 active parts; 1803 parts created per 1500 inserts, merged to 1. 0 of 9 000 reads missed the insert acknowledged just before |
| `04_fulltext.py` | Can the text index serve the lexical leg? | Tier Production. Exact (index, no index and scan agree: 81 chunks of 400 000); D 4.9 ms against 81 ms. No stemming (`run` does not find `running`), no rank function; phrase, OR, negation exist. The authorised page (scope, best chunk per source, total, order) is one statement, 70 to 85 ms |
| `05_vector.py` | Can the vector index serve the semantic leg? | Without a filter: recall 0.99 (worst 0.90), D 6 ms against 28 ms exact, index in the plan up to `LIMIT` 1000. With a filter on 1 % of the rows: `auto` and `postfilter` have the index in the plan and return **no row**; `prefilter` returns the exact 10 **without the index in the plan**, at the cost of the scan (D 26 ms against 25 ms). The server's own description: `prefilter` is "brute-force search". Post-filtering with a multiplier of 10 is complete on a filter that keeps half the rows, and returns nothing on the 1 % filter even at 100. Checked, so that the script fails otherwise: the description, the recall bound, the index in the plan per strategy and per `LIMIT`, the rows each strategy returns, and that `prefilter` costs what the scan costs. The multiplier figures are observations |
| `06_commit_order.py` | Do block numbers order commits? | Yes: the number is given at the commit. A large insert that started first and committed last got the larger number. (First hypothesis, the opposite, refuted.) |
| `07_http_timeout.py` | What does a client know after a timeout; what does a cut body leave? | The server finishes the `INSERT` the client gave up (3 rows and the view's 3 appear later). A body short of its `Content-Length`, and a chunked body without its final chunk, insert nothing |
| `08_put_if_absent.py` | Is a token a put-if-absent among concurrent writers; can the server refuse stale blocks? | 300 slots raced by 8 writers: exactly one block each, and each of the 2 400 writers' reads right after its answer saw exactly one block in the slot. Winner and loser get the same answer. `_block_number` survives a merge. A `CHECK` with `now64()` refuses a block stamped too long ago; a `CHECK` over a non-persistent Join table refuses every writer that has not registered since the server started (HTTP 500, code 469) |
| `09_transactions.py` | Experimental transactions: what do they give, need and cost? | Need Keeper. Atomic over two tables under 4 `SIGKILL`s. A session outside a transaction **reads uncommitted rows** (first hypothesis refuted). `BEGIN` + 2 `INSERT` + `COMMIT`: D 50 ms against 4.5 ms without. Two transactions inserting one key both commit. Lightweight `UPDATE` inside: not implemented |
| `10_updates_deletes.py` | Cost of changing one row, by each way | New version by `INSERT` 1.9 ms; lightweight `UPDATE` 3.7 ms; lightweight `DELETE` 31 ms in the default mode, 4.1 ms in `lightweight_update` mode; `ALTER … UPDATE` 55 ms; point read with `FINAL` 2.6 ms (D, 2 000 000 rows) |
| `11_commit_protocol.py` | The recommended protocol under `SIGKILL` (prototype) | Two independent writers, a reader, 6 kills: D 1 950 reader snapshots all consistent, 808 commits all present, 802 conflicts and 11 "not committed" all absent, one header per slot, one chain (N: 1 933, 671, 668, 10). Commit (`INSERT` with `fsync` + read-back, a new connection per request) p50 / p99: D 14.3 / 25.4 ms, N 18.1 / 37.0 ms. Stale snapshot, ended lease, unregistered writer: refused by the server. Branches forced once each: answer lost; repeat refused; void header; used-up token; and an `INSERT` held back inside the restarted server until the writer registered again: with the earlier rule (same session id registered again) it **landed after its unit was reported as not committed**; with a fresh id per registration it is refused |
| `12_replicated_single_node.py` | What changes on `ReplicatedMergeTree`? (one node, embedded Keeper: not a cluster) | Deduplication is on by default (10 000 blocks, 3600 s). The token is a put-if-absent there too (100 slots, 8 writers). `INSERT` p50 D 13.5 ms, N 20.1 ms |
| `13_model_checks.py` | Do the reads and writes of the recommended data model behave and cost as assumed? | Over two runs and two servers: head of 1 000 000 headers 4.4 to 7.5 ms; newest version of a key at a snapshot 5.7 to 10.4 ms; of 200 000 keys 19 to 36 ms; 8 rows into 307 columns 12.0 to 19.8 ms (D) against 2.2 ms into 3. Versions survive a merge and an earlier snapshot reads the earlier state; an overlay of uncommitted rows works as a statement parameter (2 rows) and as external data in the request body (100 000 rows, 8 MiB, 132 to 161 ms); NUL and other bytes survive JSON; `Decimal(76, 38)` compares exactly; `ORDER BY` of a `String` is the order of its bytes; `length` and `position` count bytes. Step G runs the `CREATE TABLE` statements of the design's section 5.1 as written: constraints refuse and accept as designed, a superseded version is removed by a lightweight delete in `lightweight_update` mode, headers stay |

| `14_block_limits_and_threads.py` | Up to what size is one HTTP `INSERT` one block; what do the thread settings cost? | One part up to 1 048 449 rows and 256 MiB: 1 000 000 rows in 124 MiB made one part, 1 100 000 rows two, 450 000 rows in 309 MiB two. One-row `INSERT` inside the server on the 128-core host (64 threads derived): 5.6 ms by default, 1.5 ms with `max_insert_threads = 1`, 1.3 ms with `max_threads = 1`; with 4 CPUs 2.0 and 1.5 ms |

| `15_model_queries.py` | Do the semantic and the lexical query, written against the tables of section 5.1 with the scope from `control` at a snapshot, return what the model says? | At two snapshots both return exactly the answer computed from the model (3 000 sources, audience change, another publication, deletions between the snapshots). Vectors equal to the query and chunks with the query's words, staged under stages no row names, stay out. One `accept` committed; one refused after staging the remaining ordinals 0, 2 and 3; the call repeated: `accepted` returns the four committed vectors, and the published source's distance is that of its nearest committed vector. 19 to 25 ms for the semantic query, 15 to 19 ms for the lexical one |
| `16_unit_throughput.py` | How many writing units per second does one queue carry, from the opening read to the acknowledged commit? | With `fsync`, mean per unit, first / second run: Blabber pull (4 statements) D 22 / 32 ms, N 28 / 38 ms: 26 to 45 per second; Haystack item commit (8 statements) D 43 / 62 ms, N 48 / 66 ms: 15 to 24 per second; Blabber post (10 statements) D 53 / 71 ms, N 55 / 107 ms: 9 to 19 per second. Per statement 3 to 7 ms, commit `INSERT` 8.6 to 18.8 ms |
| `17_exact_scan_cost.py` | What does the semantic leg cost as an exact scan, by size, dimension and scope? | First run, nearest 1000 sources over all rows, D with 4 CPUs: 466 ms (400 000 × 256), 522 ms (200 000 × 1024), 570 ms (100 000 × 2048), 1051 ms (300 000 × 2048, 2.29 GiB raw); N with 64 threads: 223, 241, 219, 327 ms. A scope of 10 % or 1 % scattered over the primary key costs the same as all rows. A scope contiguous in the primary key is read by **one stream** (checked): 1 % costs 16 to 86 ms over both runs; 10 % costs D 97, 154, 157, 412 ms (21 to 39 % of the full scan) and N 123, 199, 201, 570 ms (55 to 174 %, more than the whole table in the largest case). With `merge_tree_min_rows_for_concurrent_read` and `merge_tree_min_bytes_for_concurrent_read` at 1: 3 streams, D 245 ms instead of 541, N 259 instead of 629. Reading the vectors is 516 of the 570 ms |
| `18_staged_batches.py` | Can a generation be written in batches that are resumable, never visible twice and never late, by the rule of the design's 5.7? | One generation of 4 batches of 10 rows on the tables of 5.1. A batch staged and then staged again after a crash before its record; a batch whose first `INSERT` lands after the batch was staged again; a superseded attempt whose batch lands before and after the switch and whose record is refused as stale; an acknowledged `INSERT` delivered twice under its token. The switch names four stages; 40 rows are visible, each once, none before the switch; 40 further rows sit under stages nothing names |

| `19_staged_fsync.py` | What does it cost to make a staged table as durable as `control`? (Added with the implementation, 2026-11-30; it takes its server from `nix/tests/with-owned-clickhouse.py`, native or `--docker`, both 26.10.4.207.) | Per staged `INSERT` at the median, one thread per statement, without / with `fsync_after_insert` and `fsync_part_directory`: 3 chunks N 3.5 / 16.5 ms, D 3.0 / 10.3 ms; 1 chunk N 3.6 / 17.0, D 2.9 / 9.5; 64 vectors of 1024 dimensions (671 KiB) N 8.8 / 17.2, D 8.3 / 12.2. So 4 to 13 ms more. With the threads derived from 128 cores a staged `INSERT` is 8 to 14 ms slower either way (N 11.9 / 25.3 ms for 3 chunks); with 4 CPUs it makes no difference. Load average 182 (N) and 91 (D) during the runs |

## What the runs corrected

- 06: I expected block numbers to be given when a write starts. They are given at the commit.
- 09: I expected no session to see an open transaction's rows. A session outside a transaction does.
- 04, step H: my expected total was wrong (the test data gave the reader all matching sources); the data was fixed.
- 13, step D: a `String` statement parameter is read in escaped form; a raw newline in it is refused (code 457).
- Native runs were first 3 to 12 times slower per small insert than Docker. Cause: thread settings derived from the
  128 cores (14, step C). 03, 11 and 13 set `max_threads` and `max_insert_threads` to 1.
- I first wrote that a block is cut by rows only. 14 showed that a body above 256 MiB is cut as well.
- Review, B1: the prototype registered the same session id again after a restart and reported "not committed" after
  one read of the slot. 11 now holds an `INSERT` back inside the restarted server and shows that it then landed.
  Fixed by a fresh session id per registration.
- Review, B3: I had read 10 of 10 exact hits under `prefilter` as use of the index. 05 now shows the plan without
  the index and the cost of a scan, and prints the server's description ("brute-force search"); 17 measures the scan.
- Review, B4: the throughput figure counted the commit only. 16 measures whole units.
- Second review: the batches of a publication were staged under one stage per attempt, the shape already given up
  for `accept`; 18 runs the corrected rule. I had written that a contiguous scope costs in proportion to its share
  of the table; 17's own figures say otherwise, and its plan shows why (one read stream). Two port rows still used
  the commit-only cost.

## Not covered

Power loss; a replicated cluster; the Nix build sandbox; data of Chronicle's size; long runs; the collection of old
versions. A token used up by a real kill between its record and its part was not hit by random kills; 11 simulates
it. See section 10 of the design.

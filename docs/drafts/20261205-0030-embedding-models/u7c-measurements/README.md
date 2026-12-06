# Unit U7c: the measurements W 1 to W 3 (2026-12-06, 02:24 to 03:20 UTC)

For section 9.3 of `docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md`. Taken on the coordinator's
word, on a scratch cluster of this unit's under `/mnt/dev-data/pavel-legacy-rehearsal/` (stopped and removed
afterwards), never on the team's database. Each timed set started only below a 1-minute load of 50, by its own
check of `/proc/loadavg`, and was run once (`out/sets.txt`). The load used at most 4 processes.

## What is here

| File | What it is |
|---|---|
| `cluster.sh` | the cluster (PostgreSQL 18.7 from the repository's shell, 8 GB of shared buffers, a Unix socket only) and the schema that a start of this tree makes: the migration files in a start's order, to 040; not 017, 034 and 036 |
| `generate.py` | the synthetic sessions at the counts of the production readings 43 to 47: windows, messages and chain members of each; nothing random |
| `generate.sql`, `load.sh` | the rows: sources, revisions, epochs, messages, jobs, generations, lineage, decisions |
| `walk.py` | **what stands in for the walk**, since the command does not exist: a psql script with one unit of CC.R8 for each source and in it the statements of CC.R4, CC.R5 and CC.R9 in their order, in the server's texts, the ids as literals |
| `measure.sh`, `summary.py` | the timed sets and their summaries |
| `out/sets.txt` | each set: its start, the load before and after, its seconds |
| `out/summary.txt`, `out/w1-summary.tsv`, `out/w1-plans.txt` | the summaries; every plan of W 1 and W 3 (`EXPLAIN (ANALYZE, BUFFERS)`, with `SERIALIZE` where a value is sent), under the default settings and with the reader's two settings held |
| `out/w2-longest-units.tsv` | the forty longest units of the walk |

## What the rows are, and what is assumed

- **At the readings' counts:** 13,067 sources of one owner; 13,028 published: 9,908 on a revision of an epoch
  (77,708 windows: median 5, 99th percentile 46, most 1,419; 2,055,772 messages, 7.27 GB), 3,115 on a snapshot
  revision at their head (29,001 windows: median 4, 99th percentile 92, most 911), 5 on a snapshot revision below a
  head that does not continue them (their walk ends before a window); 39 never published (33 `Failed`, 6
  `Queued`). Chains: 40,423 members, 10,370 chains of one member, the 99th percentile 36, the longest 1,041.
- **Assumed, because no reading has it:**
  - the snapshot of a head without an epoch holds its messages and as much again as its files: 3.1 GB stored in
    all, the median 0.43 MB, the 99th percentile 9.9 MB, the largest 98 MB (159 MB as text) for the head of 911
    windows. **The walk's time stands on this**; reading `../u7c-readings/c9-snapshots-of-heads-without-an-epoch.sql`
    asks the team's sizes (it reads sizes only; run on the scratch cluster here, and since on the team's
    database: reading 54, below);
  - every chain of more than one member is of a session on an epoch, the longer the more windows, and the chain of
    1,041 is the head of 1,419 windows';
  - a message is 3.5 kB of text that compresses to about half (the team's sizes are skewed; no message here is
    above the size of one run, so a read is 64 messages); a decision is 2.5 kB; a window is 26.46 messages.
- **Not in the script:** the cut of the windows, the hashes, the decoding and the application of a decision (the
  JVM's work); the wait for a connection. **Not in the cluster:** a cold cache (the rows had just been
  written, on a host with memory for all of them), the 120 GB of embedding parts beside the decisions.

## What was measured

| Set | Load before, after | Result |
|---|---|---|
| W 1, plans (2.5 s) | 47.70, 51.81 | the list in the form of reading `c7`: 114.7 ms. A median session on an epoch (5 windows): each statement 0.02 to 0.15 ms to execute, 0.04 to 1.4 ms to plan; 64 sizes 0.68 ms, 64 values 0.39 ms. The chain's statement for 1,041 members: 10.9 ms (406 blocks from outside the shared buffers), 7.6 ms asked again. The head of 911 windows without an epoch: `claimed` 378 ms, the chain's statement 379 ms, `verified` 451 ms; a median such head (4 windows): 1.0, 0.9, 0.8 ms. The row of U7.R5 for the source of 1,041 revisions: 49 ms |
| W 2, the walk (2,911.5 s) | 49.50, 53.61 (between 22 and 94 while it ran) | 13,067 units, 756,027 statements, 106,709 windows, 50,782 reads: 2,910 s, 269 sessions a minute. On an epoch: 254 s for 9,908 sessions, median unit 16 ms, the longest 12.6 s (1,419 windows, the chain of 1,041). At a head without an epoch: 2,657 s for 3,115 sessions, median unit 21 ms, the longest 563 s (911 windows); 15 units above a minute, all of them such heads |
| W 3, the reads alone of every tenth session, inside savepoints (6.7 s) | 48.76, 47.26 | 4,362 reads of 1,307 sessions: 6.59 s |
| W 3, the same reads with the two settings set at each read and left (5.9 s) | 47.26, 45.64 | 5.83 s: the savepoint is 0.17 ms a read |
| W 3, the whole units of those sessions, the settings held (196.5 s) | 45.64, 39.17 | 196.4 s; those on an epoch 18.13 s |
| W 3, the same with the savepoint (193.1 s) | 39.17, 32.99 | 192.9 s; those on an epoch 18.14 s. The load fell between the two |

**What made the walk long.** For a head without an epoch the chain's statement and the statement of `verified`
each evaluate `snapshot->>'digest'` (`PublishedDecisions.scala:105`, `:51`), which reads and decompresses the whole
stored snapshot, once for each expected window: 91 % of the walk's time on these rows, about 6 ms for each window
and stored MB (2,657 s over 440,720 window-MB). A job of another embedding space sends the same two statements for
each of its windows.

**The plans with the reader's two settings held for the unit** (`enable_sort`, `enable_incremental_sort` off): of
a unit's ten statements two change, the read of the values (an index scan in the place of a bitmap scan with a
sort, which is what the settings are for) and `published` (nested loops in the place of a merge join over a
sort); neither was slower on these rows. The chain's statement keeps its sort.

## W 2 again, in the order of CC.R21 (2026-12-06, 03:33 to 03:36 UTC)

The coordinator's ruling on the finding above: the count reads the chain, and the values of a decision's job, once a
unit and not at each window. `measure-ruled.sh` runs the walk once more in that order (`walk.py`, mode `ruled`: at a
unit's first expected window the chain's statement once and the statement of `verified`'s values once for EACH job
of the chain, which is the most that CC.R21 allows; then the row of a decision for each window), on the same rows,
loaded anew by the same scripts. One timed set, under the same gate, run once (`out/sets-ruled.txt`,
`out/summary-ruled.txt`, `out/w2-ruled-longest-units.tsv`).

| | The chain and the values at each window (the first W 2) | In the order of CC.R21 |
|---|---|---|
| started; load before, after | 02:24:39 UTC; 49.50, 53.61 (between 22 and 94 while it ran) | 03:33:11 UTC; 44.83, 49.75 |
| statements | 756,027 | 596,050 |
| the whole walk | 2,910 s, 269 sessions a minute | 194 s, 4,036 sessions a minute |
| the 9,908 on an epoch | 254 s, median unit 16 ms | 129 s, median unit 9 ms |
| the 3,115 at a head without an epoch | 2,657 s, median unit 21 ms | 65 s, median unit 12 ms |
| the longest unit | 563 s: the head of 911 windows without an epoch | 1.9 s: the same head; then 1.7 s, the head of 1,419 windows with the chain of 1,041 |
| units above 1 s, 10 s, 60 s | 67, 26, 15 | 3, 0, 0 |

**The synthetic snapshots against the team's (production reading 54, which is reading `c9` run on the team's
database at 03:25 UTC).** The assumption "its messages and as much again as its files" is of the uncompressed
snapshot (159 MB as text for the largest). Stored:

| | Synthetic | Reading 54 | Synthetic against it |
|---|---|---|---|
| heads without an epoch; above lineage version 0 | 3,115; 0 | 3,115; 0 | equal |
| stored snapshot bytes in all | 3,122,585,084 (2.91 GiB) | 2,523,944,745 (2.35 GiB) | 24 % more |
| median; 99th percentile; largest | 431,750; 9,907,010; 98,089,165 | 293,740; 8,734,941; 88,136,992 | 47 %, 13 %, 11 % more |
| windows; the most of a head | 29,001; 911 | 29,001; 911 | equal |
| windows times stored bytes, in all | 440,719,861,645 (410 GiB) | 343,983,981,823 (320 GiB) | 28 % more |
| the same for the largest session | 89,359,229,315 (83.2 GiB) | 79,080,698,725 (73.6 GiB) | 13 % more |

So the first order's figures lean high by about a quarter for the walk and an eighth for its longest unit; the
second order's hardly depend on the snapshots (three reads of each in its unit). Both remain times of a script on
one host with the rows in its memory.

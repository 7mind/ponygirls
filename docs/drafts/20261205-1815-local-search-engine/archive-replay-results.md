# The landed `find` of the context archive on two real sessions

Run on 2026-12-05 at about 22:35 UTC on bigvm0 by the unit that built `find` on the index (S4), with
`scripts/experiments/local-search/archive-replay.mjs` at `ponygirls` `b287ce39f`. The script runs the extension's own
code (`ArchiveLedger`, `archivesOnBranch`, `ArchiveSearch`, `recallArchiveThrough`, `recallArchiveWith`) with the
real engine and the real clock against one Pi session file, which it only reads; the index it fills lies in a
private directory that it removes. It prints numbers only: no literal, word, excerpt, key or path of a session.

The two files are the largest session file under `~/.pi/agent/sessions` and the upper median by size of the 32 files
above 50 MB. The host had 128 processors and a load average of about 30 throughout: the times are of a busy host.

## What it shows

- **Every literal answer through the index equals the scan's**: 23 of 23 cases on each file (20 literals drawn by a
  seeded rule from the archived texts, 3 that occur nowhere), each compared over up to 5 pages of 8 matches.
- **Every word hit reads back as its excerpt**: 80 of 80 on the largest file, 71 of 71 on the median one.
- No archive was unindexable and the index did not fail.

| | Largest | Median |
|---|---:|---:|
| Session file; entries on the branch; archives | 1,571 MB; 215,672; 17,535 | 125 MB; 14,856; 971 |
| First verification of the branch | 1,309 ms | 110 ms |
| Fill from empty: calls; total | 1,290; 103.8 s | 79; 4.5 s |
| One fill call (budget 50 ms): median / 95th percentile / maximum | 58 / 78 / 121 ms | 53 / 68 / 93 ms |
| Calls above 100 ms | 12 | 0 |
| Archives per call: median (least to most) | 13 (1 to 35) | 12 (5 to 21) |
| A boundary while the index is being filled: median / maximum | 78 / 142 ms | 54 / 94 ms |
| A boundary with nothing to do | 17.5 ms (list 12.7, fill 4.7) | 0.6 ms |
| Fill after the session is opened again: calls; total; written | 32; 2.4 s; 0 MB | 3; 0.1 s; 0 MB |
| Index directory (of which write-ahead log) | 157 MB (8 MB) | 17.8 MB (6 MB) |
| Resident memory before and after the fill | 3,675 and 3,751 MB | 617 and 630 MB |

| `find` | Largest | Median |
|---|---:|---:|
| Literal, first page, median: index / scan | 58 / 1,186 ms | 4.8 / 99 ms |
| A literal that occurs nowhere: index / scan | 37 / 1,340 ms | 3 to 5 / 100 to 120 ms |
| Originals read for it: index / scan | 0 / 17,535 | 0 / 971 |
| A drawn literal whose page is not full: originals read, index / scan | 2 to 591 / 17,535 | 1 to 159 / 971 |
| Word mode, first page | 61 to 221 ms | 5 to 13 ms |
| Word mode: `total`; `unindexed` | 163 to 42,880; 0 | 3 to 2,371; 0 |

## Costs it found, none of which changes an answer

1. **Filling a very large session takes many boundaries.** From empty the largest session needs 1,290 boundaries and
   104 s of work, four times the proposal's estimate of 26 s for building its indices. Until an archive is indexed,
   `find` reads it as before. A session that is opened again needs 32 boundaries and writes nothing.
2. **A slice can run over its budget.** No archive is begun after 50 ms, but one archive can take longer: the worst
   call was 121 ms and the worst boundary while filling 142 ms.
3. **A boundary costs something for good.** On the largest session every completed boundary now pays 17.5 ms with
   nothing to do (the list of the branch's archives and the check of what is settled); 0.6 ms on the median one.
4. **A call through the index has a floor** of about 37 ms on the largest session even when no original is read
   (the proposal's probe measured 1.1 ms for the bare index). It is still about 36 times faster than the scan.
5. **A frequent literal can be slower through the index**: in 2 of 20 drawn cases on the largest session the scan's
   first page was faster (28 against 69 ms, 33 against 61 ms), because its page filled within the first archives.
   The loss is at most about 40 ms a call.
6. **The index is larger than the probe said**: 157 MB against about 102 MB, and 17.8 MB against 8 MB, which is 10
   to 14 % of the session file.

## What it does not show

- A live Pi process: the real cadence of boundaries, the event loop, and the boundary that archives a batch (with
  the payload it has just captured); only `fill([], …)` ran.
- Branches other than the one of the file's last entry.
- The failure paths, and a second process on the same index.
- Questions a model would ask: the literals and words were drawn from the texts under one seed, on two files.
- Times on an idle host, and Pi's own memory (the script holds the whole session in memory itself).

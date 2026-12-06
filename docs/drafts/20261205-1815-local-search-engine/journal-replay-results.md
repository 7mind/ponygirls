# The landed `historian_recall` replayed on the journals of one host

Run on 2026-12-06 at about 00:34 UTC by the unit's author, with `scripts/experiments/local-search/journal-replay.mjs`
on the code of unit S3 as landed (`0844f2a0c`). Numbers only: no title, claim, word, id or path left the process.
The six journals of the host were opened read-only and never through `JournalStore` (its constructor migrates an
older schema; one journal is of schema 2); the index of each lived in a private directory that was removed. Host:
128 processors, load average 34 to 42; the whole run took 3.7 s. Times are one run, orders of magnitude.

| Journal (by size) | 1 | 2 | 3 | 4 | 5 | 6 |
|---|---:|---:|---:|---:|---:|---:|
| File, MB | 94.0 | 44.2 | 16.3 | 1.3 | 0.5 | 0.2 |
| Episodes / revisions | 10 / 33 | 63 / 285 | 25 / 47 | 3 / 17 | 1 / 14 | 2 / 5 |
| Texts of latest revisions / characters | 99 / 25,295 | 340 / 84,094 | 152 / 35,495 | 16 / 2,727 | 3 / 613 | 8 / 1,580 |
| `read` of every revision: answered / threw | 33 / 0 | 285 / 0 | 47 / 0 | 17 / 0 | 14 / 0 | 5 / 0 |
| Filling: first call ms; calls until nothing is unindexed | 25.0; 1 | 68.6; 1 | 26.3; 1 | 4.8; 1 | 3.1; 1 | 3.0; 1 |
| Index directory, MB | 0.90 | 4.69 | 2.33 | 0.32 | 0.18 | 0.24 |
| Word queries: indexed answer equal to scanned | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 |
| Literal queries: the same | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 |
| Words, first page, median ms: index / scan | 3.1 / 3.8 | 7.5 / 9.6 | 2.8 / 3.4 | 1.0 / 0.6 | 0.5 / 0.2 | 0.6 / 0.3 |
| Literal, the same: index / scan | 2.7 / 0.7 | 5.7 / 1.2 | 2.9 / 0.6 | 1.0 / 0.3 | 0.2 / 0.1 | 0.6 / 0.2 |
| Claim hits: `read` at `readOffset` begins with the claim; the excerpt holds what was asked | 104 of 104; 104 | 137 of 137; 137 | 89 of 89; 89 | 71 of 71; 71 | 26 of 26; 26 | 41 of 41; 41 |

## What it shows

- **Every indexed answer equals the scanned one**: 276 of 276 cases in count, order, identity and content, all
  pages followed. No call threw, in 401 reads of revisions, the fills, 552 whole answers and 468 read-backs.
- **The index buys nothing at these sizes.** A literal `find` is slower through it (3 to 6 ms against about 1 ms);
  a word `find` is about a fifth faster on the three larger journals and slower on the three small ones.
  Everything is below 10 ms either way. The index is there for what stands on it next (a ranking by meaning), not
  for the time of a word search over a few hundred claims.
- **One journal is near both filling bounds**: 63 episodes against 64 a call, and a first call of 69 ms against the
  budget of 100 ms on this busy host. A somewhat larger journal needs a second call, which no real journal
  exercised here (the tests do).

## What it does not show

No model called the tool, and no session ran: exposure is not tested here. No second session shared an index and
no journal gained a revision during the run. No claim on this host is longer than a chunk; no partial fill and no
failed index occurred; no malformed evidence record exists.

The replay finished two minutes after the unit had gone live on the host (the regular sync published and deployed
`main` at 00:32 UTC); it would have had to finish before the merge to come before the deployment.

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

## The mode `hybrid` on the same journals, before unit S3b lands

Run on 2026-12-06 at about 02:17 UTC by the unit's author, with the same script at `612b69bc3` on the code of unit
S3b after the rulings of its second review (`6659ff185`), against the embedding service of this host (its addresses
and key file given on the command line only). Through the tool's own `find`. The titles and claims of the latest
revisions and the questions went to that local service and nowhere else; numbers only left the process. Host: 128
processors, load average 30 to 44; the whole run took 26 s. The journals had grown since the first run: 144
episodes in six journals.

| Journal (by size) | 1 | 2 | 3 | 4 | 5 | 6 | All |
|---|---:|---:|---:|---:|---:|---:|---:|
| Episodes; texts of latest revisions | 18; 183 | 91; 515 | 29; 179 | 3; 16 | 1; 3 | 2; 8 | 144; 904 |
| `words` and `literal`: indexed answer equal to scanned | 46/46 | 46/46 | 46/46 | 46/46 | 46/46 | 46/46 | 276/276 |
| Text index: calls until nothing is unindexed | 1 | 2 | 1 | 1 | 1 | 1 | |
| Filling by finds of `hybrid`: calls; seconds; longest call | 1; 0.8; 0.8 | 2; 2.3; 2.1 | 1; 1.1; 1.1 | 1; 0.1; 0.1 | 1; 0.1; 0.1 | 1; 0.1; 0.1 | 7; 4.5; 2.1 |
| `pending`; `unindexed` at the end | 0; 0 | 0; 0 | 0; 0 | 0; 0 | 0; 0 | 0; 0 | |
| Proxy, own episode: `hybrid` / `words`, of the titles asked | 18 / 0 of 18 | 76 / 1 of 91 | 29 / 0 of 29 | 3 / 0 of 3 | 1 / 0 of 1 | 2 / 0 of 2 | 129 / 1 of 144 |
| Proxy, level of chance (the next episode): `hybrid` / `words` | 4 / 0 of 18 | 9 / 0 of 91 | 4 / 0 of 29 | 3 / 0 of 3 | none | 2 / 0 of 2 | 22 / 0 of 143 |
| Known words: `words` / `hybrid`, of the claims asked | 50 / 50 of 50 | 50 / 50 of 50 | 50 / 50 of 50 | 13 / 13 of 13 | 2 / 2 of 2 | 6 / 6 of 6 | 171 / 171 of 171 |
| A title query, ms, median / longest: `hybrid` | 35 / 42 | 52 / 88 | 51 / 76 | 27 / 28 | 40 / 40 | 26 / 26 | 51 / 88 |
| The same: `words` | 3.0 / 3.3 | 8.3 / 13.5 | 5.6 / 7.4 | 1.0 / 1.0 | 0.4 / 0.4 | 0.7 / 0.7 | 7.6 / 13.5 |

No call threw or was refused; the service answered every request.

- **The old modes are equal everywhere**, as in the first run, and the second journal needed two calls to fill its
  text index (91 episodes against 64 a call): the partial fill that the first run did not exercise.
- **Every filling ended at 0** within two calls and 2.3 s; the longest call, 2.1 s, is the budget of the mode.
- **The proxy**: with an episode's title as the question, the first page of ten held a claim of that episode for
  129 of 144 titles through `hybrid` and for 1 through `words` (a claim seldom holds every word of its title). It
  held a claim of the next episode, the level of chance, for 22 of 143. On the three journals where a page of ten
  is not most of the journal: 123 of 138 against 17 of 138.
- **Nothing was lost for known words**: the first eight words of a claim found that claim on the first page for
  171 of 171 claims through both modes.

What the proxy is: a question made of the journal itself, whose answer is known without anybody reading it; it
shows that the ranking by meaning ties a title to its own claims far above chance on this content. What it is
not: a question a model would ask in other words, a judgement of whether the page answers anything, or a measure
of what is missed; a title and its claims were written by one model in one answer and share a subject by
construction. On the three small journals a page of ten holds most of the journal, so the proxy says nothing
there. One run, one seed, times of a busy host.

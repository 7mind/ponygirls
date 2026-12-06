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

## 6 December, 17:05 to 17:35 UTC: the replay no longer ended; why, and what the tool costs now

Diagnosed in a worktree of `82c22c325` with the engine of the main line. Numbers only left the processes.

**What changed is the journals.** The largest has 1,720 episodes, 6,142 revisions and 6,771 texts in 259 MB (18
episodes at 02:15 UTC); the second 742 episodes and 2,611 texts in 213 MB. Since 11:00 UTC the largest gains 140 to
285 episodes an hour, which is before the merge of "Historian objective v3" (`1fe03de2a`, 13:36 UTC); that merge
touched neither `journal-search.ts` nor `recall.ts`. Sessions commit a revision every few seconds.

**The script was the cause, not a call that never returns.** It asked the tool for every page of every answer
(pages of 20, each a whole `find`, once through the index and once without), and asked again, up to three more
times, when the journal had gained a revision meanwhile, which is now always. Measured on the second journal: one
case of one word with 1,814 hits was 91 pages and 27.2 s through the index plus 5.0 s without; a draw on the largest
had 6,446 hits in 23 cases. `perf` on a run that did not end: 95% of the samples inside the microtask queue, 66% in
`sqlite3_step` under `StatementSync.get` and `.all`, the longest of them short. A loop of awaits that never waits
does not return to the event loop, so neither the handler of TERM nor `--report-on-signal` (a handler too) ran.

**The script now ends** (`journal-replay.mjs`): the whole answer is compared, every hit by its place, through the
search that the tool's `find` calls (`JournalSearch.find`, with and without the index, over one reading of the
journal); the tool is asked for the first three pages and the last. Not asked for are the pages between of an
answer of more than 80 hits. The read-back of a hit reads the hit's own revision. The loops let the event loop run,
and the seconds of each part go to standard error. Third run, 17:31 UTC, 120 s (71 s and 69 s before it):

| Journal (by size) | 1 | 2 | 3 | 4 | 5 | 6 |
|---|---:|---:|---:|---:|---:|---:|
| File, MB | 259.0 | 213.4 | 51.7 | 1.3 | 0.5 | 0.2 |
| Episodes / revisions | 1,720 / 6,142 | 742 / 3,529 | 125 / 861 | 3 / 17 | 1 / 14 | 2 / 5 |
| `read` of every revision: answered / threw | 6,142 / 0 | 3,529 / 0 | 861 / 0 | 17 / 0 | 14 / 0 | 5 / 0 |
| Filling: calls; seconds | 29; 12.1 | 12; 1.5 | 2; 0.1 | 1; 0.0 | 1; 0.0 | 1; 0.0 |
| Word queries: whole indexed answer equal to scanned | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 |
| Literal queries: the same | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 | 23/23 |
| Hits compared; of them not asked of the tool | 10,405; 9,978 | 740; 200 | 522; 300 | 78; 0 | 46; 0 | 46; 0 |
| Cases whose tool pages were not compared (journal changed) | 2 | 0 | 0 | 0 | 0 | 0 |
| Words, first page, median / longest, ms | 103 / 1,696 | 43 / 58 | 8.5 / 33 | 0.8 / 1.6 | 0.4 / 0.5 | 0.6 / 1.1 |
| The same without the index | 128 / 158 | 53 / 69 | 11 / 20 | 0.5 / 1.2 | 0.2 / 0.3 | 0.3 / 0.5 |
| Literal, through the index | 97 / 121 | 38 / 58 | 7.9 / 12 | 0.7 / 0.9 | 0.2 / 0.3 | 0.5 / 0.6 |
| Claim hits that `read` shows at `readOffset` | 181 of 181 | 235 of 235 | 137 of 137 | all 71 | all 26 | all 41 |

276 of 276 whole answers equal in all three runs; no call threw; `list` joined on every journal.

**The tool's own calls**, each journal in a process of its own under a bound of 150 s, with a probe that drove
`recallTool` as the replay does (17:06 UTC; the probe was a scratch file and is not kept). Milliseconds:

| Journal | File, MB | Episodes / revisions | `list` | `read` newest | first words | second | literal |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 249.8 | 1,685 / 5,824 | 23 | 1 | 215 | 170 | 81 |
| 2 | 208.8 | 705 / 3,318 | 15 | 1 | 156 | 131 | 79 |
| 3 | 50.1 | 112 / 765 | 3 | 2 | 93 | 79 | 10 |
| 4 | 1.3 | 3 / 17 | 1 | 1 | 13 | 2 | 2 |
| 5 | 0.5 | 1 / 14 | 0 | 1 | 7 | 1 | 1 |
| 6 | 0.2 | 2 / 5 | 0 | 1 | 8 | 1 | 1 |

The finds by words are of two drawn words. The first finds fill the index, 64 episodes a call: the first three
finds of journals 1 and 2 each put 64. Journal 1 needed 28 more finds and 5.4 s to hold every episode, the longest
263 ms; with a full index a find by two words took 134 ms and by a literal 114 ms. Nothing failed to end. The slow
call is a find for one common word on journal 1: 0.84 to 1.0 s for 2,797 hits, and 1.7 s for the widest word that
a replay drew.

**Where a find's time goes** (journal 1, a full index, a word with 2,797 hits, 837 ms): 665 ms in 28 calls of
`SearchIndex.words`, 66 ms in 13,329 calls of `digestOf`, 19 ms in `JournalStore.latest`.

**Three things in the tool that grow with the journal; none is patched here.** All came with the tool
(`cc3beb7cb`, `ad90836f9`, 5 and 6 December), none with `1fe03de2a`. `journal-find-scaling.mjs` beside the replay
shows them on synthetic episodes of the same shape (4 texts an episode, a common word in 42% of the texts):

| Episodes | Filling: calls; s; episodes left out | Two rare words, ms | Common word, ms (hits) | One statement |
|---:|---:|---:|---:|---:|
| 1,700 | 27; 2.9; 0 | 89 | 719 (2,923) | 4 |
| 3,400 | 75; 12.4; 0 | 150 | 2,493 (5,663) | 8 |
| 5,100 | 131; 28.5; 1,407 | 223 | 3,186 (8,585) | 10 |
| 6,800 | 112; 32.6; 3,167 | 315 | 3,691 (11,374) | 10 |

1. `namedByWords` (`journal-search.ts:271`) reads every hit of the index in pages of 100, and each page is two
   statements over all hits with the scope of every key as a JSON array (`wordPage`, `search-index.ts:400`): the
   cost grows with the square of the hits. Twice the journal is 3.5 times the time. By that factor the widest
   word drawn today (1.7 s) takes about 6 s at twice journal 1, above the 5 s that the tool `recall` gives a local
   source (`ponygirls-recall/src/call.ts:7`); at today's rate journal 1 doubles in about seven hours. Proposed: one
   statement of the engine that names the documents holding the words, without a ranking and pages, as
   `literalCandidates` does for a literal (last column: 4 to 10 ms).
2. `bringUpToDate` (`journal-search.ts:231`) checks its 100 ms before every episode, the held ones too, the newest
   first. Above about 3,650 held episodes on this host the budget is spent before an episode is reached that is
   not held: the index of a larger journal never becomes whole, and the rest is scanned in every find (the answers
   stay right). Proposed: count the budget from the first episode that is put, or ask the index once for what it
   holds.
3. Every find asks the index for the digest of every text twice (`holdsRevision` in `bringUpToDate` and in
   `heldRevisions`): 66 ms of a find on journal 1. Proposed: one statement that reads the digests.

**Not verified.** The proposals were not built or tested beyond the one statement's time. The synthetic text is
uniform, and its times are of this host under a load of 35 to 60. The part of the replay for the mode `hybrid` was
not run: it still asks two finds for every episode's title, about ten minutes on journal 1 by these times. Why the
journals grow at this rate was not looked into.

## 6 December, 17:40 to 18:30 UTC: unit H1, a `find` in proportion to the journal

Unit H1 (`unit-h1-historian-find-scaling.md`) on the base `0841f1775`. The engine gained `wordKeys` and `digests`;
the Historian's `find` asks each once (the digests twice in a call that puts episodes), spends a call's time on the
episodes it puts, and checks the word rule on a text's words before it cuts its parts. Numbers only left the
processes. Host: 128 processors, load average 40 to 61; times are of single runs, the base and the unit side by side.

**Synthetic journals** (`journal-find-scaling.mjs`, now of the real journals' shape as measured at 17:48 UTC: 3.9
texts an episode, 35 words and 217 characters a text, the most frequent word in 72 to 73% of the texts; the search
alone, without reading a journal). Milliseconds, after the filling the median of five calls:

| Episodes (texts) | 1,700 (6,800) | 3,400 (13,600) | 17,000 (68,000) |
|---|---:|---:|---:|
| Base: first call on an empty index | 132 | 244 | 1,013 |
| Base: calls until the filling ended; episodes never indexed | 28; 0 | 83; 152 | 134; 13,395 |
| Base: two rare words | 74 | 165 | 723 |
| Hits of the widest word | 4,920 | 9,936 | 49,917 |
| Base: the widest word, first page / a page in the middle | 1,472 / 1,435 | 5,605 / 6,098 | 8,059 / 6,766 |
| Base: a literal | 69 | 139 | 173 |
| Unit: first call on an empty index | 70 | 76 | 206 |
| Unit: calls until nothing is unindexed; episodes never indexed | 27; 0 | 54; 0 | 266; 0 |
| Unit: two rare words | 9 | 21 | 120 |
| Unit: the widest word, first page / a page in the middle | 20 / 20 | 97 / 42 | 240 / 256 |
| Unit: a literal | 16 | 33 | 196 |

The two requirements of the brief at 17,000 episodes hold: the widest word's `find` takes 240 to 256 ms (under
500), and the index is whole after 266 calls (17,000 divided by 64 is 265.6; the bound was that plus one). On the
base the filling stopped with 152 of 3,400 and 13,395 of 17,000 episodes never indexed, and its times at 17,000 are
of that index: a fifth of the journal through the index, the rest read. The base's literal is not faster with
fewer documents in the index because it asks a digest for every text twice.

**The real journals, the tool's own calls** (a probe that drives `recallTool` as the replay does, each journal in
a process of its own under a bound of 280 s, the base and the unit at the same time, 18:05 UTC; the probe is a
scratch file and is not kept). Milliseconds, before / after; the last three with a full index, the median of five:

| Journal | 1 | 2 | 3 | 4 to 6 |
|---|---:|---:|---:|---:|
| File, MB | 271.1 | 219.2 | 55.6 | at most 1.3 |
| Episodes / revisions | 1,808 / 6,546 | 805 / 3,732 | 137 / 1,014 | at most 3 / 17 |
| `list` | 21 / 27 | 12 / 16 | 5 / 4 | 1 / 1 |
| `read` of the newest episode | 1 / 1 | 1 / 1 | 1 / 1 | 1 / 1 |
| First `find` by two words (fills) | 190 / 127 | 96 / 68 | 63 / 53 | 8 to 9 / 8 to 9 |
| Second `find` by two words | 180 / 109 | 92 / 64 | 51 / 53 | 1 / 1 |
| `find` by a literal | 77 / 73 | 55 / 54 | 21 / 17 | 1 / 1 |
| Calls until nothing is unindexed; the longest | 30; 195 / 29; 159 | 13; 117 / 13; 80 | 3 / 3 | 3 / 3 |
| Two words, full index | 115 / 38 | 47 / 15 | 11 / 5 | 1 / 1 |
| A literal, full index | 101 / 42 | 48 / 18 | 11 / 6 | 0 to 1 / 0 to 1 |
| Hits of the most frequent word, of the texts | 5,163 of 7,085 | 1,992 of 2,774 | 393 of 553 | 3 of 3 to 11 of 16 |
| The most frequent word, first page | 1,838 / 54 | 330 / 26 | 27 / 6 | 1 to 2 / 0 to 1 |
| The same, a page in the middle | 1,929 / 50 | 308 / 23 | 27 / 7 | 1 / 0 to 1 |

`list` does not use the index; its difference is the noise of the host. Of the 38 ms of a `find` by two words on
journal 1, about 25 are `JournalStore.latest`, which reads and parses every latest revision at every call: it is
not part of this unit and grows with the journal too (23 ms at 1,700 episodes, so about a quarter of a second at
17,000).

**The replay on the real journals with the unit** (18:06 UTC, 31 s; journal 1 then 1,813 episodes and 7,096 texts):
276 of 276 whole indexed answers equal to the scanned ones, the tool's pages equal in all 276 cases, no call threw,
`list` joined, every read-back of a claim hit began with its claim (766 of 766). Filling journal 1 took 29 calls
and 3.0 s (12.1 s at 17:31); the longest first page of a word case took 55 ms (1,696 ms at 17:31, another draw).

**Not measured**: the mode `hybrid` on the real journals (it needs the embedding service); a session of Pi; two
sessions of one project at one time on a real journal (the tests do that on generated ones).

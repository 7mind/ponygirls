# Session files of this host: a census, the text index at that size, and what search by meaning would cost

Numbers for the design of a local index of Pi sessions. Nothing here recommends a design. The scripts are in
`scripts/experiments/session-index/`; their unabridged outputs are beside this file (`session-census-output.txt`,
`session-index-trial-prose-output.txt`, `session-index-trial-all-output.txt`). All of it is counts, sizes, times,
shares and the type names of entries; no path, name, id, word of content or query was printed or kept.

Run on 2026-12-06, on the host with 128 processors. Load average: 20 to 31 during the census, 25 to 38 during the
trial; read every time as measured on a busy host. The session files grew while the task ran (other sessions were
working), so the totals are a little above the figures of the task's brief.

## 1. The census (`census.mjs`, measured)

It read every `*.jsonl` file of `~/.pi/agent/sessions/<project>/` (main sessions) and of
`~/.pi/agent/subagents/<root>/sessions/<agent>/` (subagent sessions), read-only, split at the byte 0x0A, with
7 worker threads at a lowered priority. Every line parsed; no file was unreadable.

| | Main sessions | Subagent sessions | Both |
|---|---:|---:|---:|
| Files | 505 | 12,550 | 13,055 |
| Directories that hold them | 135 projects (of 186 directories) | 302 roots (of 674 directories) | |
| Bytes | 8,750 MB | 16,173 MB | 24,923 MB |
| Entries | 1,086,584 | 2,391,329 | 3,477,913 |
| Lines that are no JSON object | 0 | 0 | 0 |
| Format version | 3 (all) | 3 (all) | |

**Reading and parsing: 24,923 MB in 45.5 s with 7 workers, 547 MB a second together, 84 MB a second a worker**
(read, split, parse, measure and hash every part). One process alone, in the trial, read and parsed the whole
corpus in about 165 s (150 MB a second). The census took 46 s and at most 1.3 GB of resident memory.

### 1.1 Entries by type, with the bytes of their lines

| Type (for a message: its role) | Main: entries, MB | Subagent: entries, MB |
|---|---:|---:|
| message: assistant | 322,900; 5,975 | 993,233; 8,711 |
| message: toolResult | 386,784; 1,782 | 1,291,266; 6,609 |
| message: system | 3,475; 69 | 12,702; 549 |
| message: user | 3,953; 2.1 | 31,829; 92 |
| message: bashExecution | 2; 0.0 | none |
| compaction | 951; 508 | 1,305; 167 |
| context_edit | 65,961; 187 | 1,108; 0.2 |
| custom (records of extensions, 9 type names) | 220,673; 117 | none |
| custom_message (messages of extensions, 12 and 2 type names) | 79,177; 108 | 33,936; 36 |
| model_change, thinking_level_change, usage, session_info | 2,708; 0.6 | 25,950; 3.6 |

The type names of the custom entries, by bytes: `cuckoo.report`, `cuckoo.state`, `codegraph-projects`,
`pi-subagents-notice`, `pi-subagents-note`, `ponygirls.context-archive`, `decisions-context`, `bg-task-completion`,
`pi-subagents-steer`, `cuckoo.inquiry`, `codex-goal-context`, `cuckoo.edit`, `decisions-answer`,
`codex-goal-commit`, `inbox-index`, `cuckoo.resume`, `inbox-notice`, `ponygirls.compaction.attempt`,
`ponygirls:codex-risk-retry`, `codex-goal-notice`, `ponygirls:codex-risk-retry-exhausted`, `historian.consent`,
`historian.enabled`. Each has its own row in the output file.

### 1.2 Text by kind of part

A part is one string a search could index: a text or thinking part of a message, the JSON of one tool call's
arguments, one section of a system prompt, the JSON of one tool declaration, a summary, the JSON of a custom
entry's data, the text of a custom message, the content of a context edit's replacement. Bytes are UTF-8.
"Repeated" is the share of a kind's bytes in parts whose exact content occurs more than once anywhere in the corpus
(both kinds of session together); "removable" is the share that keeping one copy of each content would remove.
"Chunks" is the number of chunks the engine's rule would make (see 1.3).

**Main sessions: 2,107 MB of text in 1,573,254 parts**

| Kind | Parts | MB | Share | Repeated | Removable | Chunks |
|---|---:|---:|---:|---:|---:|---:|
| tool result text | 386,786 | 1,009 | 47.9 % | 27.7 % | 25.1 % | 778,977 |
| tool call arguments (JSON) | 386,846 | 436 | 20.7 % | 1.0 % | 0.7 % | 497,007 |
| summary (compaction, branch) | 951 | 195 | 9.3 % | 0 % | 0 % | 100,183 |
| custom entries and messages (21 type names) | 299,850 | 170 | 8.1 % | by type in the output | | 348,277 |
| assistant thinking | 342,534 | 155 | 7.3 % | 9.6 % | 4.9 % | 332,957 |
| system prompt section | 6,914 | 38 | 1.8 % | 90.5 % | 84.7 % | 25,310 |
| context edit replacement | 84,503 | 37 | 1.8 % | 43.7 % | 21.9 % | 88,467 |
| assistant text | 37,260 | 35 | 1.7 % | 1.3 % | 0.8 % | 44,853 |
| tool declaration (JSON) | 20,131 | 30 | 1.4 % | 99.9 % | 98.8 % | 26,003 |
| user text | 3,953 | 1.3 | 0.1 % | 8.6 % | 5.8 % | 4,273 |
| **Prose** (user text, assistant text, summaries) | 42,164 | **232** | 11.0 % | 0.2 % | 0.1 % | **149,309** |
| **All text** | 1,573,254 | **2,107** | 100 % | 20.0 % | 17.6 % | **2,246,358** |

| Kind (main), sizes of a part in bytes | Median | p90 | p99 | Largest | In parts >64 KB | >1 MB |
|---|---:|---:|---:|---:|---:|---:|
| tool result text | 635 | 7,512 | 21,247 | 51,342 | 0 % | 0 % |
| tool call arguments (JSON) | 412 | 2,896 | 10,173 | 100,278 | 0.1 % | 0 % |
| summary (compaction, branch) | 125,514 | 524,288 | 1,134,346 | 1,134,346 | 96.0 % | 14.5 % |
| assistant thinking | 61 | 939 | 6,888 | 53,373 | 0 % | 0 % |
| system prompt section | 1,386 | 17,866 | 50,535 | 70,638 | 0.6 % | 0 % |
| context edit replacement | 317 | 449 | 4,466 | 50,847 | 0 % | 0 % |
| assistant text | 362 | 2,048 | 11,585 | 83,711 | 0.6 % | 0 % |
| tool declaration (JSON) | 1,024 | 3,444 | 6,888 | 9,704 | 0 % | 0 % |
| user text | 79 | 490 | 6,888 | 29,060 | 0 % | 0 % |
| Prose | | | | 1,134,346 | 80.9 % | 12.2 % |
| All text | | | | 1,134,346 | 10.4 % | 1.3 % |

**Subagent sessions: 8,557 MB of text in 4,077,593 parts**

| Kind | Parts | MB | Share | Repeated | Removable | Chunks |
|---|---:|---:|---:|---:|---:|---:|
| tool result text | 1,291,904 | 5,993 | 70.0 % | 40.3 % | 30.7 % | 3,817,333 |
| tool call arguments (JSON) | 1,292,372 | 1,180 | 13.8 % | 25.7 % | 16.4 % | 1,620,438 |
| assistant thinking | 933,037 | 547 | 6.4 % | 17.0 % | 10.8 % | 982,851 |
| tool declaration (JSON) | 362,550 | 473 | 5.5 % | 100 % | 100 % | 467,821 |
| assistant text | 51,726 | 101 | 1.2 % | 33.6 % | 22.4 % | 88,392 |
| user text (a subagent's task and what follows it) | 31,829 | 85 | 1.0 % | 29.5 % | 20.5 % | 61,158 |
| summary (compaction, branch) | 1,305 | 79 | 0.9 % | 55.3 % | 40.0 % | 40,459 |
| system prompt section | 66,232 | 72 | 0.8 % | 99.7 % | 98.6 % | 88,422 |
| custom messages (2 type names) | 33,936 | 27 | 0.3 % | 33 % | 21 % | 35,578 |
| **Prose** | 84,860 | **265** | 3.1 % | 38.6 % | 27.0 % | **190,009** |
| **All text** | 4,077,593 | **8,557** | 100 % | 47.0 % | 39.1 % | **7,202,452** |

| Kind (subagent), sizes of a part in bytes | Median | p90 | p99 | Largest | In parts >64 KB | >1 MB |
|---|---:|---:|---:|---:|---:|---:|
| tool result text | 1,961 | 14,387 | 24,196 | 68,210 | 0 % | 0 % |
| tool call arguments (JSON) | 224 | 1,798 | 13,193 | 127,427 | 0.7 % | 0 % |
| assistant thinking | 72 | 1,069 | 8,933 | 182,056 | 1.6 % | 0 % |
| tool declaration (JSON) | 558 | 2,773 | 9,328 | 9,704 | 0 % | 0 % |
| assistant text | 449 | 4,870 | 23,170 | 108,766 | 4.0 % | 0 % |
| user text | 1,798 | 5,086 | 21,247 | 43,690 | 0 % | 0 % |
| summary (compaction, branch) | 44,376 | 131,072 | 211,090 | 308,459 | 63.5 % | 0 % |
| system prompt section | 128 | 1,386 | 30,048 | 54,389 | 0 % | 0 % |
| Prose | | | | 308,459 | 20.4 % | 0 % |
| All text | | | | 308,459 | 0.8 % | 0 % |

**Both together: 10,664 MB of text in 5,650,847 parts; prose 497 MB in 127,024 parts.** Repeated 41.9 %, removable
35.1 % of all text; of prose 19.7 % and 13.8 %. Chunks: 9,448,037 of all text, 339,364 of prose.

**Apart, what is no text** (MB): signatures of thinking, text and tool-call parts (encrypted or signed data) 2,815
in main and 5,916 in subagent sessions; images 331 (1,164 of them, the largest 4.7 MB, main only); the `details`
of tool results as JSON 283 and 4; and the rest of the files (JSON structure and escapes, ids, usage and other
metadata) 3,215 and 1,696. So of 24.9 GB of files, 10.7 GB is text, 8.7 GB signatures, 4.9 GB structure.

How the columns were obtained:

- Parts, bytes, the largest part and the shares above 64 KB and 1 MB are exact counts over every part.
- The percentiles are read from classes of sizes, 16 to a doubling: each is exact to about 4 %.
- **Repetition is measured on a sample of the hash space**: the parts whose SHA-1 begins with a byte below 16, one
  sixteenth of all contents and every copy of each sampled content. The sample held 7.2 % of the text bytes. A
  kind with few large parts (summaries) rests on few sampled parts.
- The custom rows of the two tables are sums of the rows by type name of the output file.

### 1.3 Chunks (estimated, and checked against the trial)

The census counted `ceil(bytes / 2,048)` for every part and corrected it, kind by kind, by the ratio that the
engine's own rule (`chunksOf` of the built package) gave on the same hash sample. The trial then built real
indices: the prose index of the whole corpus holds **339,543 chunks, against the census's 339,364** (0.05 % apart),
and the index of all text holds 1,795,558 chunks at 2,048 MB, which scales to 9.35 million for the whole corpus,
against the census's 9.45 million.

### 1.4 By age: text by the month of the entries' timestamps (MB of all text / of prose)

| Month | Main | Subagent | Both |
|---|---:|---:|---:|
| 2026-10 | 196 / 35 | 743 / 60 | 940 / 95 |
| 2026-11 | 1,430 / 166 | 5,638 / 155 | 7,068 / 322 |
| 2026-12 (six days) | 480 / 31 | 2,175 / 50 | 2,655 / 80 |

Everything is at most ten weeks old. The first six days of December hold 2.7 GB of text: about 440 MB a day.

### 1.5 By project (main sessions; ranks only)

- 135 project directories hold a session file. Sessions a project: median 1, largest 134.
- Text a project: median below 0.1 MB, 90th percentile 0.8 MB, largest 1,022 MB. Prose a project: largest 105 MB.
- **The largest project holds 48.5 % of all main text, the largest five 95.8 %, the largest ten 99.7 %.**
- The ten largest, MB of text (sessions): 1,022 (58), 424 (2), 374 (134), 153 (69), 45 (36), 43 (3), 27 (20),
  5.1 (3), 3.6 (8), 2.7 (4).

### 1.6 What attaches a subagent session to a governing session and to a project

From the names of directories and the headers of the files alone:

- Of 12,550 subagent sessions, **12,545 (in 297 of the 302 roots) stand under a root directory whose name is the
  id of a main session of this host**: the governing session, and through it the project directory.
- The header's working directory equals that of a main session for 9,043 and lies inside one for 2,811 more; for
  1,144 it lies in the subagents' own tree (a worktree).
- By the root's name or by the working directory every one of the 12,550 is attachable; none by neither.
- No header of a subagent session names a parent session, and the directory above a file is never the session's
  own id. Of the main sessions 21 name a parent session in their header (forks).
- Not shown: which agent of a root started which (the tree below a root), and whether a root's session still exists
  on another host.

## 2. The engine's text index at this size (`index-trial.mjs`, measured)

The engine as landed (`openSearchIndex`, `put` in transactions of 256 documents, no setting changed), one document
a text part, key `<file ordinal>:<byte offset of the entry's line>:<part ordinal>`, digest the SHA-256 of the
text, files of both trees in the order of their modification time, newest first. One process an index, at a
lowered priority, the index in a tmpfs. Repeated contents were put as often as they occur. The two runs took 450 s
(prose) and 963 s (all text); neither reached its deadline of 55 minutes.

The columns: P256 and P497 are the prose index at 256 MB and at 497 MB of text put in, which is all the prose there
is; A256, A1024 and A2048 are the index of all text at 256, 1,024 and 2,048 MB.

| | P256 | P497 | A256 | A1024 | A2048 |
|---|---:|---:|---:|---:|---:|
| Documents | 67,033 | 126,806 | 160,905 | 542,797 | 1,047,861 |
| Chunks | 176,506 | 339,543 | 244,864 | 904,620 | 1,795,558 |
| Session files read to get there | 9,359 | 13,058 (all) | 25 | 748 | 2,083 |
| `put`, seconds | 107 | 200 | 94 | 364 | 732 |
| `put`, MB of text a second | 2.39 | 2.48 | 2.71 | 2.82 | 2.80 |
| `put`, documents a second | 624 | 634 | 1,704 | 1,492 | 1,432 |
| Index directory, MB | 275 | 520 | 340 | 1,186 | 2,278 |
| Index bytes a byte of text | 1.07 | 1.05 | 1.33 | 1.16 | 1.11 |
| Peak resident memory, MB | 408 | 456 | 370 | 469 | 493 |

First page of 10, scope everything, in ms (median / 90th percentile / longest). W: `words`, 30 queries of two or
three words of one indexed chunk. C: `literalCandidates` alone, for 30 substrings of 12 to 24 units of one indexed
chunk. L: the same literals with the confirmation described below. F: `words`, the 10 pairs of the 5 most frequent
words. The rows "matching" give the median and the largest count.

| | P256 | P497 | A256 | A1024 | A2048 |
|---|---:|---:|---:|---:|---:|
| W | 4.2 / 42 / 61 | 7.1 / 41 / 125 | 12 / 49 / 88 | 16 / 114 / 181 | 20 / 157 / 181 |
| W, matching chunks | 230; 18,994 | 94; 36,564 | 939; 17,361 | 571; 55,138 | 613; 46,958 |
| C | 8.5 / 19 / 23 | 9.3 / 25 / 53 | 8.8 / 33 / 37 | 22 / 76 / 117 | 33 / 130 / 265 |
| C, candidate documents | 269; 8,937 | 109; 14,886 | 190; 13,182 | 100; 46,846 | 2,505; 128,099 |
| L | 364 / 1,753 / 2,204 | 113 / 2,162 / 4,543 | 24 / 226 / 1,432 | 38 / 1,129 / 2,222 | 110 / 1,310 / 1,959 |
| F | 231 / 288 / 288 | 366 / 441 / 441 | 309 / 378 / 378 | 1,075 / 1,363 / 1,363 | 1,976 / 2,489 / 2,489 |
| F, matching chunks | 89,083; 111,031 | 133,359; 171,433 | 106,160; 130,502 | 385,139; 481,277 | 694,132; 875,145 |

- **The literal confirmation is the nearest equivalent of the context archive's find that could be called.** The
  index stores no text, so the trial did what a consumer without a copy of the text must do: for each candidate key
  in the engine's order it read the entry's line from the session file again, parsed it, took the part and searched
  it, until 10 were confirmed or 5 s had passed (the budget ended no query). The cost is the reading: a median of
  10 to 150 texts, up to 14,886; a line can be megabytes.
- The 10 pairs of frequent words are the pairs of the five words that occurred in the most of the sampled
  documents (every 64th document, its first 4,096 units). The engine counts all matching chunks for `total` at
  each call: the time follows that count, about 1 s for each GB of text indexed.
- Queries were drawn with a fixed seed from a reservoir of 400 chunks of the documents indexed so far.

**A new process** (three runs each; the index is in memory-backed storage, so no disk read is in these figures):

| | Prose, 497 MB | All, 2,048 MB |
|---|---:|---:|
| Process from start to exit, a `words` query of an indexed chunk | 94 to 101 ms | 103 to 117 ms |
| of which opening the index | 1.5 to 1.9 ms | 1.5 ms |
| of which the first answer | 2.3 to 4.4 ms | 9 to 22 ms |
| The pair of the two most frequent words, first answer | 450 to 460 ms | 2,557 to 2,951 ms |
| The candidates of a literal, first answer | 9 to 12 ms | 17 to 240 ms |

**Under the engine's scope: the keys of one project directory** (first page of 10; ms, median / p90 / longest).
The columns: the prose index with its largest project; the index of all text (2,048 MB) with its largest project;
the same index with a project of median size.

| | Prose, largest | All text, largest | All text, median project |
|---|---:|---:|---:|
| Documents in the scope (share of the index) | 21,581 (17.0 %) | 337,555 (32.2 %) | 11 |
| `words`, 30 queries of the project's own documents | 39 / 179 / 220 | **644 / 895 / 1,025** | 21 / 119 / 278 |
| `words`, the 30 queries of the whole index | 34 / 65 / 132 | 528 / 701 / 800 | 12 / 105 / 131 |
| `literalCandidates`, own documents | 34 / 44 / 51 | 354 / 506 / 546 | 41 / 119 / 153 |
| `words`, the pairs of frequent words | 303 / 381 / 381 | 2,276 / 2,920 / 2,920 | 1,116 / 1,317 / 1,317 |

The same queries without a scope took 7 and 20 ms at the median. A scope is a list of keys that the engine hands
to SQLite with each call; with 337,555 keys that alone costs about half a second. A scope of 11 documents still
pays for the frequent words: 1.1 s to find 4 matching chunks.

**Scaled from these figures, not measured:** at 2.8 MB a second the 2,107 MB of main text take about 12.5 minutes
of `put` and an index of about 2.3 GB; the 10,664 MB of all text take about 63 minutes on one thread and an index of
about 11.8 GB (1.11 bytes a byte); a pair of frequent words would take about 10 s there. The prose of the whole
corpus was built in full: 200 s, 520 MB.

## 3. What search by meaning would cost (computed, no embedding run)

Chunks are those of the census (1.3). The embedding rate, 145 chunks a second, is the figure the brief gives for the
local server. Vectors are 2 bytes a component. The other columns scale earlier measurements:

- the graph as the engine builds it, in memory at every start, one thread: 0.6 to 2 ms a vector (the engine's
  README, measured at 20,000 vectors);
- the engine's exact scan (`Vectors.exact`, from SQLite): 0.15 to 0.2 s for 20,000 vectors of 768 dimensions (the
  same README), so 0.75 to 1 s for 100,000;
- an exact scan in memory for 100,000 vectors of 768 dimensions: 102 ms in plain JavaScript, 3.3 ms with a BLAS
  routine (the proposal `docs/drafts/20261205-1815-local-search-engine.md`, 4.3); at 128 dimensions 21.5 ms and
  0.38 ms;
- a USearch graph built on 16 threads through Python: 4 s for 100,000 vectors, 54 s for a million, 168 MB a
  100,000 (the same table).

| | Prose, main | Prose, both | All text, main | All text, both |
|---|---:|---:|---:|---:|
| Chunks (census) | 149,309 | 339,364 | 2,246,358 | 9,448,037 |
| Embedding at 145 chunks a second | 17 min | 39 min | 4.3 h | 18.1 h |
| Vectors, 768 dimensions | 229 MB | 521 MB | 3.5 GB | 14.5 GB |
| Vectors, 128 dimensions | 38 MB | 87 MB | 0.6 GB | 2.4 GB |
| A start: the engine's graph built again | 1.5 to 5 min | 3.4 to 11 min | 22 to 75 min | 1.6 to 5.2 h |
| A query by the engine's exact scan from the store | 1.1 to 1.5 s | 2.5 to 3.4 s | 17 to 22 s | 71 to 94 s |
| A query by an exact scan in memory, JavaScript; BLAS | 0.15 s; 5 ms | 0.35 s; 11 ms | 2.3 s; 74 ms | 9.6 s; 0.3 s |
| A graph built once on 16 threads (Python figure) | 6 to 8 s | 14 to 18 s | 1.5 to 2 min | 6 to 9 min |
| The size of that graph | 0.25 GB | 0.6 GB | 3.8 GB | 15.9 GB |

Measured here: the chunk counts (the prose count exactly, by a real index; the others estimated as in 1.3).
Scaled from earlier measurements: every time and the graph sizes. The scaling is linear in the number of vectors;
a graph's build time grows faster than that, so the start figures are low rather than high. New text arrives at
about 440 MB a day in December, which is about 390,000 chunks of all text a day: 45 minutes of embedding a day.

## 4. What the numbers do not show

- Anything on a disk: both indices lived in memory-backed storage. A cold file cache, `fsync` and a slow disk are
  not in any figure.
- An index that is kept up to date: the trial built once. Appending the new entries of a running session, putting
  a changed file again, removing a deleted session and the growth of the write-ahead log were not tried.
- More than one reader or writer on an index, and a `put` while a session waits.
- An index of all text beyond 2 GB: the figures for 10.7 GB are scaled.
- An index without the repeated contents (35 % of the text), and other ways to cut documents (an entry or a turn a
  document, instead of a part).
- Whether a search finds what an agent looks for: only times and counts, no relevance.
- Any embedding or vector figure measured on this corpus.
- Other hosts: one host, one user, ten weeks of sessions.

## 5. What the numbers rule out

1. **Indexing the files as they are, byte for byte.** 57 % of the 24.9 GB is no text: 8.7 GB of signatures, 4.9 GB
   of structure, 0.3 GB of images.
2. **Building a full index when it is first needed, in the foreground.** All text is 10.7 GB: about 63 minutes of
   `put` on one thread (scaled from 2.8 MB a second, measured to 2 GB), and about 11.8 GB of index. The main
   sessions alone are about 12.5 minutes and 2.3 GB.
3. **Treating subagent sessions as a small appendix.** They hold 80 % of the text (8.6 of 10.7 GB) and 76 % of
   the chunks.
4. **Keeping every copy of every part without noticing.** 35 % of all text is exact repetition that one copy would
   remove; tool declarations (503 MB) and system prompt sections (110 MB) repeat almost wholly (100 % and 96 %).
5. **The engine's scope of keys as the way to search "the current project" inside an index of everything.** For
   the largest project (337,555 documents, a third of the 2 GB index) a `words` search took 644 ms at the median
   against 20 ms without a scope, and `literalCandidates` 354 ms against 33 ms.
6. **Reporting the count of all matches for common words at this size.** A pair of frequent words took 2.0 to 2.5 s
   at 2 GB of text, also in a scope of 11 documents (1.1 s), and by the same slope about 10 s on all text.
7. **A literal search that confirms its candidates by reading the session files again, as an interactive
   answer.** Its 90th percentile was 1.1 to 2.2 s and its longest 4.5 s, with up to 14,886 texts read for one
   page of 10.
8. **Embedding all text with the engine as built.** 9.4 million chunks: 18 hours at 145 chunks a second, 14.5 GB
   of vectors at 768 dimensions, a graph built again at each start in 1.6 to 5.2 hours, and 71 to 94 s for one
   exact query from the store. Prose alone is 339,364 chunks: 39 minutes, 521 MB, a start of 3.4 to 11 minutes.
9. **Reading the session files again at every start to learn what is new.** One process reads and parses the
   corpus in about 165 s; seven workers in 45 s.
10. **Assuming projects are alike.** One project holds 48.5 % of the main text and five hold 95.8 %; the median
    project holds less than 0.1 MB.
11. **Needing new metadata to attach subagent sessions.** 12,545 of 12,550 stand under a directory named by their
    governing session's id, and all are attachable by that or by the working directory of their header.

## The index by group (unit X1, measured)

The engine in which a document can name a group (`put` with `group`, a scope of groups, `removeGroup`), on the same
session files, on 2026-12-06. `index-trial.mjs --kind all --targets-mb 2048 --groups`: as section 2, and every
document names its session file as its group (by the file's ordinal). Then each search is asked narrowed to a set
of groups and without a scope, the same queries, six times each, the one first in three rounds and the other first
in the other three. Numbers only, as above; each index lived in a directory made with mkdtemp under
`$XDG_RUNTIME_DIR` (memory-backed storage, no disk) and was removed at the end.

**Three runs of the final build**, started together at 15:40 UTC and run at once, each with its own index, load
average 37 to 40. They read the same files and drew the same queries (one document of 1,015,975 differed in the
third). Where a cell has three figures they are the three runs in turn. Earlier runs, made while the unit was
built, are named where they say something the final ones do not.

**Building the index is as it was.** 1,015,975 documents, 1,765,423 chunks, 2,156 groups; `put` 2.78, 2.79 and
2.79 MB of text a second (2.80 in section 2); index directory 2,277 MB, 1.11 bytes a byte of text.

**Narrowed to the largest project** (the 10 session files of its project directory: 342,280 documents, 33.7 % of
the index). First page of 10; medians in ms. Allowed at the median: three times the call without a scope plus
10 ms.

| | Without a scope | Narrowed to the groups | Allowed | The same project as a list of its keys |
|---|---:|---:|---:|---:|
| `words`, 30 queries of the project's own documents | 48.8, 48.7, 49.5 | **47.3, 47.6, 50.0** | 156, 156, 159 | 624, 632, 602 (section 2: 644) |
| `words`, the 30 queries of the whole index | 51.9, 52.2, 22.2 | **48.2, 49.6, 15.8** | 166, 167, 77 | (section 2: 528) |
| `literalCandidates`, own documents | 39.1, 39.1, 39.8 | **39.5, 39.4, 39.5** | 127, 127, 129 | 353, 361, 373 on average (section 2: 354) |
| `literalCandidates`, the literals of the whole index | 32.8, 32.8, 30.9 | **32.7, 30.9, 31.3** | 108, 108, 103 | |
| `words`, the pairs of frequent words | 1,946, 1,964, 2,027 | 1,697, 1,601, 1,597 | | (section 2: 2,276) |

**Narrowed to one session of median size** (one group, 175 documents). Medians in ms. Allowed at the median, as
the coordinator amended it on 2026-12-06: for `words`, the call without a scope; for `literalCandidates`, the call
without a scope plus the larger of 10 % and 2 ms, in each of three runs.

| | Without a scope | Narrowed to the group | Allowed |
|---|---:|---:|---:|
| `words`, 30 queries of the session's own documents | 36.1, 35.2, 35.1 | **31.1, 31.3, 31.2** | 36.1, 35.2, 35.1 |
| `words`, the 30 queries of the whole index | 50.5, 49.6, 20.7 | **32.0, 31.2, 8.0** | 50.5, 49.6, 20.7 |
| `literalCandidates`, own documents | 18.8, 19.0, 20.8 | **18.6, 18.6, 20.2** | 20.8, 21.0, 22.9 |
| `literalCandidates`, the literals of the whole index | 33.0, 32.6, 37.9 | **30.4, 30.3, 36.9** | 36.3, 35.9, 41.7 |
| `words`, the pairs of frequent words | 1,972, 1,971, 1,950 | 1,267, 1,280, 1,245 | |

- **Every median is within what is allowed, in each of the three runs.**
- **A literal narrowed to groups costs what it costs without a scope.** The candidates are found first, in the
  whole index, and each is then asked for its group: the scope saves nothing of the search and costs little. In
  the three earlier runs, one at a time, the same pair for the whole index's literals was 29.1 against 30.2 ms,
  26.7 against 25.5 ms and 18.1 against 17.9 ms: which of two equal costs has the lower median is not decided by
  a run.
- `words` narrowed to one session is cheaper than without a scope because no match outside the group is scored
  or sorted.
- **For information, under no criterion: the worst case of that model.** The literal of the most candidates among
  the ten most frequent words is held by 630,052 documents, 62.0 % of the index. Narrowed to the one session it
  took 399, 378 and 488 ms at the median of six calls to pass over 629,927 candidates and return 125; without a
  scope, where all 630,052 keys are returned, 1,012, 1,073 and 1,445 ms. The pairs of frequent words likewise
  still take 1.2 to 1.7 s narrowed.
- **For information: every group named** (2,156 names, no document left out), queries of the whole index. `words`
  65.8, 66.9 and 30.6 ms against 53.3, 55.2 and 23.4 ms without a scope; `literalCandidates` 38.3, 38.7 and
  35.8 ms against 35.6, 37.8 and 31.7 ms. That is what a scope of groups adds at its dearest here: the set of the
  names, read by each statement of a call, and one lookup a match.
- A list of keys still costs what section 2 measured: 600 to 630 ms for the largest project.

**The write lock.** Other writers wait 5 s for it. `removeGroup` of the group with the most documents (111,106
documents, 171,481 chunks), call after call until nothing was left; ms a call.

| A call removes documents of | Calls | Median | p90 | p99 | Longest | Above 1 s | Above 5 s | Together |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 256 chunks (an earlier run) | 663 | 17.1 | 987 | | 7,700 | | at least 1 | 366 s |
| 64 chunks (an earlier run) | 2,597 | 11.8 | 256 | 2,256 | 2,682 | 170 | 0 | 385 s |
| **32 chunks (as built), three runs** | 5,101 | 1.2, 1.2, 1.3 | 108, 109, 108 | 1,134, 1,134, 1,142 | 1,382, 1,374, 1,375 | 184, 183, 182 | 0, 0, 0 | 356, 357, 358 s |
| for comparison: a transaction of 256 `put`s while the index was filled | 5,155 | 134, 134, 133 | 253, 253, 254 | 395, 394, 400 | 871, 848, 835 | 0 | 0 | 733 to 736 s |

- The removal costs about 1.3 ms a deleted row of the two FTS5 tables whatever a call removes: FTS5 merges its
  segments while it commits deletions. Most calls do none of that work and a few do much of it, so the bound on a
  call shortens the longest call less than in proportion.
- After the removal a `words` query narrowed to the removed group counted 0, and each index held exactly the
  group's 111,106 documents and 171,481 chunks fewer.
- Not measured: a search or another writer while a removal runs; a group whose documents are spread over the whole
  index in time; an index on a disk; one run alone on a quiet host.


## The worker (unit X2, measured)

The session index's own worker (`nix/pkg/pi-extensions/ponygirls-session-index/`, at commit `9f21a47e6`, with the
engine of the main line `950f468f9`) over every session file of this host, with the default setting: the
conversation of every session and the activity of the main sessions. `scripts/experiments/session-index/
worker-trial.mjs` started the worker as the extension starts it (`startWorker`: a process of its own at nice 19),
watched the catalogue from the process that started it, killed the worker once with SIGKILL when half of the
files' bytes were read, started another, and counted the same files again with the census's reader
(`session-parts.mjs`) in seven threads, up to the offsets the catalogue holds. The index lived in memory-backed
storage under `$XDG_RUNTIME_DIR` and was removed at the end. Numbers only. Run on 2026-12-06, the trial itself at
nice 10; load average 37 to 55 throughout. The session files grew while it ran. It is the third run of the
script on this host, one after each change of the worker: the builds took 1,553, 1,587 and 1,586 s, and each
run ended with the same equality.

| | |
|---|---:|
| Session files (main, subagent) | 13,213 (507; 12,706) |
| Bytes of the files, all read | 25,136 MB |
| The build from the first start to a worker that waits for new text | 1,586 s |
| of them without a worker that held the lease (the kill; the expiry is 30 s) | 31 s |
| First worker, until it was killed: text put; a second | 1,205 MB in 790 s; 1.52 MB |
| Second worker, from its takeover: text put; a second | 911 MB in 765 s; 1.19 MB |
| Text indexed: conversation; activity of the main sessions | 500 MB; 1,615 MB |
| Conversation index: documents; chunks; on disk | 127,637; 341,831; 497 MB |
| Activity index: documents; chunks; on disk | 1,076,446; 1,624,678; 1,927 MB |
| Catalogue on disk | 21.3 MB |
| A worker's process: peak resident memory; processor time | 389 and 380 MB; 876 and 842 s |
| Lines that are no entry; parts the redaction could not read; sessions without a project | 0; 0; 0 |
| Projects (135 directories of main sessions) | 29 |
| The longest line of a session file | 4.7 MB |

**Against the independent count** (108 to 110 s for the 25 GB): of 79,278 counts (one a file and a kind, in
parts and in bytes of the redacted text) none differed from the catalogue's; the conversation index held 127,637
documents and the count found 127,637 conversation parts; the activity index held 1,076,446 and the count found
1,076,446 activity parts in the main sessions. This is after the kill: the worker that was killed had put parts
beyond the offset it had recorded, and the second one arrived at the same.

Text seen by kind, as the catalogue holds it and the count confirmed (parts; MB of redacted text):

| Kind | Main | Subagent | Indexed under the default |
|---|---:|---:|---|
| user | 3,968; 1.3 | 32,086; 86.6 | both |
| assistant | 37,227; 35.9 | 52,084; 102.0 | both |
| summary | 953; 195.1 | 1,319; 79.4 | both |
| thinking | 295,820; 157.5 | 838,661; 555.9 | main |
| call | 390,596; 441.1 | 1,305,819; 1,195.6 | main |
| result | 390,030; 1,016.7 | 1,288,297; 6,053.6 | main |

**A second look**, by a new worker after the first build: it reported that it waited 7.2 s after its start, and a
worker says so 5 s after its look has ended, so the look over 13,215 files took about two seconds (2.1 s of
processor time, start of the process included; peak resident memory 282 MB). It put 77 documents: 21 files of
running sessions had grown by 2.1 MB meanwhile, two files were new, none was gone. The count afterwards again
differed in none of 79,290 counts and in neither index.

**The process that hosts the worker.** Starting the worker took it 3.6 ms. The delay of its event loop, sampled
each millisecond while it asked the catalogue once a second how far the index was (median / 99th percentile /
longest, ms): 1.1 / 1.1 / 4.5 without a worker (30 s); 1.1 / 1.2 / 99 while the first worker built (790 s);
1.1 / 1.1 / 109 while the second did (796 s); 1.1 / 1.3 / 38 during the second look.

**A thread or a process** (`--decide 60`: 60 s each, the same loop; load 40 to 55):

| | Without a worker | Worker as a process | Worker as a thread of the host |
|---|---:|---:|---:|
| Delay of the host's event loop, ms: median / p99 / longest | 1.1 / 1.1 / 4.6 | 1.1 / 1.2 / 75 | 1.1 / 1.1 / 40 |
| The host: peak resident memory | | 102 MB | 404 MB |
| The host: processor time in the 60 s | | 2.9 s | 74 s |
| The worker's own process: peak memory; processor time | | 378 MB; 71 s | |
| Text put | | 105 MB | 121 MB |

The delay does not tell the two apart. The memory and the processor time that a thread puts into the session's
process do, and a thread has no priority of its own.

What these numbers do not show:

- **The build is slower than the engine's 2.8 MB of text a second**: 1.2 to 1.5 MB a second. Beside the puts the
  worker reads and parses all 25 GB and redacts all 9.9 GB of text, of which 7.8 GB (the subagents' activity) is
  only counted under the default; and it ran at nice 19 on a loaded host. How the time divides was not measured.
- A disk: the indices and the catalogue were in memory-backed storage.
- Readers at the same time: nothing searched the indices while the worker wrote.
- A change of the setting, a file that changed other than by an append, a change of the redaction's rules, a
  removal that is stopped and an index that the engine emptied, on this corpus: the suite shows them on
  generated files only.
- The longest delays of the host's event loop (38 to 109 ms, once in several hundred seconds) were not traced to
  a cause; the host's process read the catalogue while the worker wrote to it, and the host was loaded.

## The tool (unit X3, measured)

The questions of `session_recall` on an index of this host's real sessions
(`scripts/experiments/session-index/recall-trial.mjs`, the extension at commit `81db3b07e`, which is the tool as
corrected after the first review). The index was built once by the extension's worker with the default setting,
in 1,556 s, in a private root under `$XDG_RUNTIME_DIR` that was removed at the end: 13,256 session files in 30
projects; the largest project has 7,753 of them (15.3 GB of files). Every question went the tool's own way: a
process of its own (`ask`), killed at the bound of 4,000 ms. Queries were built with a fixed seed from indexed
passages (a chunk of a part, as the engine cuts it) and never printed. Run on 2026-12-06 at nice 10; load
average 30 to 43. Times in ms: median / 90th percentile / longest.

| Questions | n | ms | Ran into the bound | "At least" | Page cut | Hits; unreadable |
|---|---:|---:|---:|---:|---:|---:|
| `find` by 2 or 3 words of one passage, the largest project | 30 | 387 / 554 / 991 | 0 | 0 | 0 | 253; 0 |
| the same, scope `all` | 30 | 477 / 595 / 784 | 0 | 0 | 0 | 258; 0 |
| `find` by a literal of 12 to 24 characters, the largest project | 30 | 3,007 / 3,095 / 3,251 | 0 | 15 | 11 | 131; 0 |
| the same, scope `all` | 30 | 3,029 / 3,105 / 3,187 | 0 | 17 | 11 | 123; 0 |
| `find` the two most frequent words, pages 1 to 5, both scopes | 10 | 2,655 / 3,111 / 3,111 | 0 | 0 | 0 | 100; 0 |
| `list`, pages 1 to 5, both scopes | 10 | 483 / 589 / 589 | 0 | | | |
| `read` at a hit | 20 | 272 / 300 / 383 | 0 | | | 205 entries |

- **No question ran into the bound, none failed and none was refused; no hit's text failed to read back.** Every
  answer by words was whole: the count of sessions exact, the page full.
- **Pages.** Each later page was asked with the view of the page before it. All 16 later pages were given: no
  worker wrote to this index during the questions, so this shows the pages of an index at rest, not of one that
  changes (the tests do that).
- **`read` at a hit** showed the part of the hit, marked as the passage asked for, in 20 of 20 answers.
- **A literal is where the bound decides.** After three quarters of the bound a question stops comparing
  candidates: 37 of 60 literal questions left candidates uncompared; 32 of those were answered with "at least"
  (candidates left in sessions that are no hit), the other 5 with an exact count, and 22 with a page that says it
  was cut; 3 answers had no hit. No candidate was unreadable. Each candidate costs one line of a session
  file read, parsed and redacted; a literal of this length has hundreds to thousands of candidates. So the median
  of a literal is the 3 s at which comparing stops whenever more than half of the questions get there, as here;
  in the run before the corrections fewer did (12 and 21 of 30) and the medians were 1,693 and 3,011 ms. The
  queries are drawn anew from the files as they are, so the two runs did not ask the same.
- **A question's fixed cost is about 0.3 s on this loaded host**: a question that starts its process, opens the
  index and reads one row of the catalogue took 281 ms at the median of 10 (longest 385); one that reads the
  catalogue's 13,256 rows, as every filter does, 392 ms (longest 438).
- **What the corrections cost.** A question in a process of its own takes about 100 ms longer than one in a
  thread: the same question that reads one row, asked 15 times each way in turn, took 242 ms at the median in a
  process and 142 ms in a thread of the asking process. That buys a question that can be ended inside Git and
  inside a statement of the engine. And a hit or a row of a list whose session has no name now reads its first
  prompt back through the index (one more line read and compared a session). By words the medians are 387 and
  477 ms where they were 277 and 385; `list` 483 where it was 348; `read` 272 where it was 172.
- The two most frequent words: 2.7 s at the median for a full page with an exact count, close to the bound.

Not shown: an idle host; a disk (the index was in memory-backed storage); questions while the worker writes;
whether what is found is what was sought; pages beyond the fifth.

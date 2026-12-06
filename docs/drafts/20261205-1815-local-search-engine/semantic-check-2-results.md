# Semantic check, again (unit S5a2): results

The addendum to the protocol is `semantic-check-protocol-addendum.md`; it and the 200 targets were committed
before any question was written, and the 200 questions before any ranking. The scripts, questions and traces are
in `scripts/experiments/local-search/semantic-check/`. The run gates nothing: the owner has decided what follows.

## 1. In short

- **Questions in other words than the passage's (set P):** the corrected `hybrid` finds the target's document on
  the first page for 22 of 100 questions, `semantic` for 41. **`hybrid` is 19 points below `semantic`** (interval
  of the difference: 28 to 10 points below). The repeat on the first check's held-out questions says the same:
  `hybrid` was 46.0 % there with the old word leg and is 25.0 % with the new one; `semantic` is unchanged at 46.0 %.
- **Questions as a model asks them when it remembers what a result was about (set R):** every ranking arm finds
  nearly every target: `anyWords` 99 of 100, `semantic` 99, `hybrid` 100. The set is at its ceiling and cannot tell
  the arms apart. Its questions share 2 to 13 long words with their passages (median 7): they were written with
  the passage in view, and they are easy for a ranking by words alone.
- **Queries that quote their passage (the lookup queries):** through `words` the target's document is on the first
  page for 98, 100 and 98 of 100; through `hybrid` for 83, 87 and 78.
- **The first check's rule, applied to set P for comparison:** undecided (`semantic` 41.0 %, interval 31.0 to
  51.0 %; `hybrid` 22.0 %). It decides nothing.

So, as a ranking: on these two kinds of question the join by reciprocal rank with an any-word leg is never
clearly better than its better leg, and for a question that shares no content word with its passage, and for a
query of a few quoted words, it is clearly worse than that leg. What it is worth on questions between the two
kinds, which share one or a few words with their passage, this run does not show (section 9).

## 2. The run

| | |
|---|---|
| Run | 2026-12-06, 01:17 to 01:20 UTC, one run of the three groups (`run-2.mjs --groups all`); no request failed |
| Corpus | the first check's: 832 documents, 4,852 chunks, from commit `7e2ccf62c`; two generations and the committed digests agree |
| Engine | `@ponygirls/pi-search` built from this worktree at `30b26bebe`, the merge of main `be5397b31`, which holds unit E1's merge `78e8ff322` (`anyWords`; `hybrid` takes its word leg from it) |
| Manifest id of the measured vectors | `0d0c951bd34f75ad7ba9895c3de54538eea66f8865b48aaebc165b9a94701c5e`, as the engine computed it from the manifest the service reported to this run and adopted at 01:17:50 UTC; 768 dimensions |
| Questions | set P 100 (3 written again once, none dropped), set R 100 (none written again, none dropped), the first check's held-out 100; written by `claude-fable-5-2` |
| Refused questions | none in any arm |
| Traces | `results/second-set-p.json`, `second-set-r.json`, `second-first-held-out.json` |

Commits, in order: the addendum with the targets (`e2dc0edcf`); the 200 questions (`b87905f14`); the merge of main
with unit E1 (`30b26bebe`); then the runner, the traces and this document. Nothing of the addendum, the targets
or the questions changed after `b87905f14`.

## 3. The four arms

Recall at 10: the share of the 100 questions whose target is on the first page; in brackets the 95 % interval by
bootstrap (10,000 resamples, seed 20261206).

| Arm | Set P, document | Set P, chunk | Set R, document | Set R, chunk |
|---|---:|---:|---:|---:|
| `words` (every word) | 0.0 % | 0.0 % | 0.0 % | 0.0 % |
| `anyWords` | 3.0 % (0.0 to 7.0) | 0.0 % | 99.0 % (97.0 to 100.0) | 98.0 % (95.0 to 100.0) |
| `semantic` | 41.0 % (31.0 to 51.0) | 25.0 % (17.0 to 33.0) | 99.0 % (97.0 to 100.0) | 95.0 % (90.0 to 99.0) |
| `hybrid` | 22.0 % (14.0 to 30.0) | 9.0 % (4.0 to 15.0) | 100.0 % | 99.0 % (97.0 to 100.0) |

At 1 and at 5:

| Arm | Set P, document, at 1 / at 5 | Set P, chunk, at 1 / at 5 | Set R, document, at 1 / at 5 | Set R, chunk, at 1 / at 5 |
|---|---:|---:|---:|---:|
| `anyWords` | 1.0 / 2.0 % | 0.0 / 0.0 % | 81.0 / 97.0 % | 66.0 / 94.0 % |
| `semantic` | 16.0 / 34.0 % | 8.0 / 21.0 % | 84.0 / 97.0 % | 65.0 / 92.0 % |
| `hybrid` | 4.0 / 10.0 % | 0.0 / 3.0 % | 84.0 / 99.0 % | 66.0 / 95.0 % |

- `words` matched no chunk for any of the 300 questions, as in the first check: no chunk holds every word of a
  sentence. `anyWords` matched a chunk for every question, and about 4,400 of the 4,852 chunks for a typical one.
- The exact ranking (`Vectors.exact`) gave the figures of `semantic` in every cell.

## 4. Paired figures (at 10)

| Set, level | `hybrid` and not `semantic` | `semantic` and not `hybrid` | Difference, points (interval) | `hybrid` and not `anyWords` | `anyWords` and not `hybrid` | Difference, points (interval) |
|---|---:|---:|---:|---:|---:|---:|
| P, document | 3 | 22 | −19.0 (−28.0 to −10.0) | 19 | 0 | +19.0 (+12.0 to +27.0) |
| P, chunk | 1 | 17 | −16.0 (−24.0 to −9.0) | 9 | 0 | +9.0 (+4.0 to +15.0) |
| R, document | 1 | 0 | +1.0 (0.0 to +3.0) | 1 | 0 | +1.0 (0.0 to +3.0) |
| R, chunk | 4 | 0 | +4.0 (+1.0 to +8.0) | 2 | 1 | +1.0 (−2.0 to +5.0) |

**What the corrected `hybrid` adds over `semantic`:** on questions that share words with their passage, four
target chunks of 100 on the first page that `semantic` did not have there (one document), and on questions that
share none it takes 22 documents off the page and puts 3 on.

**What it adds over `anyWords`:** on questions that share words with their passage, nothing that can be told from
chance (one document, a net of one chunk), and on questions that share none, 19 documents that the word ranking
cannot find at all.

## 5. The repeat on the first check's held-out questions

| Arm | Document, at 10 | Chunk, at 10 | First check |
|---|---:|---:|---|
| `anyWords` | 7.0 % (2.0 to 12.0) | 0.0 % | not there |
| `semantic` | 46.0 % (36.0 to 56.0) | 27.0 % (19.0 to 36.0) | 46.0 % and 27.0 % |
| `hybrid` | **25.0 % (17.0 to 34.0)** | 5.0 % (1.0 to 9.0) | **46.0 %** and 27.0 % |

Paired, document: `hybrid` and not `semantic` 4, `semantic` and not `hybrid` 25; difference −21.0 points (−31.0 to
−12.0). The old `hybrid` was `semantic` for these questions (its word leg was empty); the new one is a different
ranking and a worse one for them. The 50 development questions of the first check, on which the runner was tried
before the run, gave 26.0 % for `hybrid` against 50.0 % for `semantic` (`results/second-smoke.json`, not counted).

## 6. Controls

| Control | Set P | Set R | First held-out | Bound |
|---|---:|---:|---:|---|
| Chance (the largest of `anyWords`, `semantic`, `hybrid`), document, at 10 | 1.0 % | 1.0 % | 0.0 % | at most 5 % |
| Quoting questions (lookup queries through `words`), document, at 10 | 98.0 % | 100.0 % | 98.0 % | at least 90 % |
| Graph: `VectorGraph.agreement` at 10 | 100.0 % | 100.0 % | 100.0 % | none |
| Graph: share of the exact ten that the page of `semantic` holds | 100.0 % | 100.0 % | 100.0 % | none |

Every control is within its bound. The two lookup queries of set P that missed (`cudaVisibleDevices`, the three
words of `manure-portable-root`) match 14 and 28 chunks.

## 7. The words that set R shares with its passages

Words of five UTF-16 units or more, beyond the function words, that the word index holds both for the question
and for its target chunk:

| Shared words | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12 | 13 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Questions of set R | 2 | 6 | 12 | 7 | 10 | 18 | 16 | 18 | 6 | 2 | 1 | 2 |

The median is 7; no question shares fewer than 2. Every question of set P shares 0, by its rule. Over the 55
questions of set R that share at most 7 words, `anyWords` and `semantic` each find 54 documents and `hybrid` 55;
over the 45 that share more, each arm finds all.

## 8. Secondary figures

**The lookup queries through each ranking**, document:

| | Set P, at 1 / at 10 | Set R, at 1 / at 10 | First held-out, at 1 / at 10 |
|---|---:|---:|---:|
| `words` | 78.0 / 98.0 % | 74.0 / 100.0 % | 69.0 / 98.0 % |
| `anyWords` | 78.0 / 98.0 % | 73.0 / 100.0 % | 68.0 / 98.0 % |
| `hybrid` | 56.0 / 83.0 % | 58.0 / 87.0 % | 47.0 / 78.0 % |

`anyWords` keeps what `words` finds for a quoting query, as unit E1 intended (a chunk with all the words is first
in the word leg). The join does not keep it: with the vector leg of a query of one to three identifiers beside it,
13 to 20 of 100 targets leave the first page, and 16 to 22 leave the first place.

**Set P by kind of output**, recall at 10, document (`semantic` / `hybrid`): prose 12 / 10 of 24, code 12 / 3 of
24, search 3 / 1 of 16, history 5 / 3 of 16, patch 8 / 5 of 12, listing 1 / 0 of 8. `semantic` orders the kinds as
in the first check (text and patches near one half and above, output of one line a record near one fifth to one
third).

**Near words, set P:** 20 questions have a word of five letters or more that shares its first five letters with a
word of its chunk; over the 80 without one, `semantic` finds 41.3 % and `hybrid` 23.8 %.

**Times.** Embedding: 4,852 chunks in 31.9 s, 152 chunks a second, 306 steps. A query, median over a group:
`words` 2.3 to 2.7 ms, `anyWords` 23 to 26 ms, `semantic` 43 to 54 ms, `hybrid` 65 to 78 ms (the last two with
the request for the query's vector). Load average 45 at the start, up to 69 during the last group; 128 processors;
the service's GPU showed 75.8 GB in use and 0 % utilisation before and after. One run; orders of magnitude.

## 9. Why `hybrid` loses on set P (a look after the run)

`join-look.mjs` reads the traces; it is no part of the addendum. The join gives a chunk the sum, over the legs
that returned it, of 1 / (60 + its rank in that leg). A chunk that one leg alone returned scores at most 1/61, the
score of a leg's first hit; a chunk at rank 30 in both legs scores 2/90, which is more.

- On set P, of the ten hits of a page of `hybrid`, 7.5 on average are chunks that both legs returned, 2.9 are on
  the first page of `semantic` and 2.9 on the first page of `anyWords`. The first hit of `semantic` is on the page
  of `hybrid` for 74 questions of 100 (71 on the first held-out set).
- For a question that shares no content word with its passage, the word leg ranks by the function words and by
  whatever else the question happens to share with other chunks; its 100 best are unrelated to the target. The
  join then prefers the chunks that are fairly near in meaning and also hold those words to the chunk that is
  nearest in meaning and holds none of them.
- On set R all ten hits of a page are chunks of both legs: there the legs agree, and the join costs nothing.

This is the join as specified (reciprocal rank, constant 60, a window of 100 a leg), with one leg that always
answers. Nothing here was tuned or tried in another form.

## 10. What the figures do not show

- **The questions in between.** Set P shares no content word with its passage; set R shares 2 to 13 long words and
  is found by words alone. A model's question from memory lies somewhere between, and that is where a join could
  help or harm; neither set is there. Set R came out as the addendum expected of questions written with the
  passage in view, and further: it cannot rank the arms at all at 10, and barely at 1 (81, 84 and 84 documents).
- **Whether set R is what a model asks.** One writer, reading the passage and asking at once, names the
  identifiers and proper names of the passage. A model hours later may not have them.
- **A larger archive.** At 4,852 chunks `anyWords` finds 99 of 100; with twenty times as many chunks the same
  words occur in many more.
- **Another join.** Only the engine's join was measured: no weights, no other constant, no leg left out when it
  is weak, no stop words (unit E1 excluded them on purpose).
- **Everything the first check's results list**: the corpus is not an archive, its mix of kinds is the protocol's,
  a miss is a miss of the designated target, one embedding model, one run, intervals over questions only.
- Sets P and R have different targets; the difference between them is one of questions and targets together.

## 11. What happened beside the addendum

- **Passages read in part.** For the targets `u161` to `u200` of set R the writer read the head of each passage
  (its first 14 to 22 lines, long lines cut at 500 to 700 characters) instead of the whole chunk, and chose the
  lookup query from that head; for `u149` to `u160` every line, cut at 900 characters. The questions passed their
  check as written. This was a shortcut of the writer, said in the commit of the questions.
- **The runner was tried once** on the first check's 50 development questions, as the addendum allows; its trace
  is `results/second-smoke.json`.
- **`join-look.mjs`** was written after the run.
- **The trace names the engine** by the package's store path and the worktree's commit; the addendum did not say
  how.

## 12. What I would do differently

- Write the recall questions without the passage in view: from a one-line note of what the passage is about,
  written first and by another pass, so that the question cannot take the passage's identifiers; and check the
  share of long words before any ranking, with a set that covers 0 to 3 shared words as well.
- Measure the lookup queries through every ranking as a control with a bound, not as a secondary figure: the
  owner's condition for embedding archived output is that nothing is lost that a literal search answers.

## 13. Where the brief left the method open

Section 9 of the addendum lists fourteen places. Those that bear on the figures: the instruction for set R and
that its questions are never rewritten (9.5, 9.6); shared words counted as the word index sees them, from five
units (9.7); the chance control over three arms (9.8); the quoting control through `words`, with the same queries
through `anyWords` and `hybrid` as secondary figures (9.9); paired figures at both levels with the difference's
interval (9.10); all four arms on the first check's questions (9.11); the rule applied to set P only (9.12).

## 14. What was not done

No change of the engine or of an extension; no variant of the join; no second writer, corpus or embedding model;
no reading of pages to judge whether another hit answers; no second run.

## 15. Reproducing

```bash
search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
node scripts/experiments/local-search/semantic-check/run-2.mjs --search "$search" \
  --operation-url URL --manifest-url URL --credential-file PATH --groups all
node scripts/experiments/local-search/semantic-check/measure-2.mjs --group set-p     # from a committed trace
node scripts/experiments/local-search/semantic-check/join-look.mjs --group set-p
```

## 16. After the word leg was put back (added by the coordinator, 2026-12-06 01:35 UTC)

Sections 1 to 15 are the run of the check and are its author's. On their figures the word leg of `hybrid` was put
back to the search for every word (`words`), as it was before unit E1: commit `d46a9c2e0`, after which
`src/semantic/semantic.ts` is byte for byte what landed with unit S2c. The same runner then ranked the same
questions again with the engine built from that commit, against the same service (manifest id `0d0c951b…`, the
graph in full agreement with the exact ranking); load average 45 at the start. The traces of that run are not
committed; `scripts/experiments/local-search/semantic-check/results/after-revert-summary.json` holds, for each
question, whether its target is on the first page of each arm.

Target's document on the first page of ten (the chunk in brackets), of 100:

| Group | `semantic` | `hybrid`, any-word leg (sections 3 and 5) | `hybrid`, every-word leg | Pages of `hybrid` that are the page of `semantic` |
|---|---:|---:|---:|---:|
| Set P | 41 (25) | 22 (9) | 41 (25) | 100 of 100 |
| Set R | 99 (95) | 100 (99) | 99 (95) | 100 of 100 |
| First check's held-out set | 46 (27) | 25 (5) | 46 (27) | 100 of 100 |

For none of the 300 questions does one chunk hold every word, so the word leg is empty and the join is the ranking
by meaning.

The queries that quote their passage, target's document, of 100:

| Group | `words`, first page | `hybrid`, any-word leg | `hybrid`, every-word leg | `words`, first hit | `hybrid`, every-word leg, first hit |
|---|---:|---:|---:|---:|---:|
| Set P | 98 | 83 | 97 | 78 | 74 |
| Set R | 100 | 87 | 98 | 74 | 73 |
| First check's held-out set | 98 | 78 | 97 | 69 | 57 |

Of the 296 such queries that `words` answers on its first page, `hybrid` with the every-word leg loses 4; it finds
none that `words` does not.

What this says of the join as it now is:

- For a question written as a sentence it is the ranking by meaning, neither better nor worse.
- For a query of a few words that a chunk holds it is nearly the word search, a little worse: 1 to 2 documents of
  100 fewer on the first page, and the target less often in the first place (the join puts the best hits of both
  legs in turn, and the vectors' best hits are not the passage that was quoted).
- In no group measured here is it better than its better leg. What it gives a caller is one call that serves both
  kinds of query; a caller that knows which kind it has is served at least as well by `words` or by `semantic`.
- A join that beats both legs was not found. The one form that was tried (any word, sections 1 to 9) is worse.
  Whether any form is better on questions that share one to three words with their passage is not measured: set P
  shares none and set R is found by words alone (section 10).

Reproducing: `run-2.mjs` as in section 15 with the engine built from `d46a9c2e0` or later, then
`python3 scripts/experiments/local-search/semantic-check/summary-of-run.py OUTPUT.json`, which reads the traces
that run wrote (it overwrites `results/second-*.json`; restore the committed ones with `git checkout`).

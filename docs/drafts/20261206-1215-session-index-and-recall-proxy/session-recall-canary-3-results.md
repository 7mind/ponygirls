# Third session recall canary: the session index's search by meaning. Results

Protocol, questions and rule: `scripts/experiments/session-index/session-recall-canary-3/PROTOCOL.md`, committed
before the first run (`030a375f7`). 138 runs on 7 December 2026, 02:33 to 02:37 UTC: a pilot of 6 (arm A, K and N)
and 132 counted. Every run completed, none hit a bound, no instrument alarm; in every run of arm B the catalogue
recorded the embedding as complete before the question was asked (the run's own worker embedded its copy in
about 7 s). The stored runs are the Manure artifact `d77f9059202d1621d95fae9275e833bd` (internal);
`manure fetch <id> runs`, then `node report.mjs counted`.

Arms: **A** the main line `b1c420c8b` (no mode `hybrid`); **B** `e88c73704` with an embedding service in the
fixture account's search settings; **C** `e88c73704` without one. Tools of every run: `session_recall` and
`recall`. Each subject is read alone.

## The verdict

**By the count of line 4 as I registered it, the rule yields "hold" (line 4, claude-fable-5-2, four runs). I
think the fault is the count's and not the model's, and that the rule as the coordinator wrote it holds: "land".
The coordinator decides which it is.**

The four runs (`k-c3`, `k-s1`, `k-t1`, `k-t3` in arm C): the model asked by words and by meaning in the same
turn; the search by words found the session; the mode was refused; the answer is correct from the search by
words. My measure looked for a search by words *after* the refusal and found none. With a search by words
anywhere in the run, line 4 counts no run (amendment 3, made after seeing the runs).

| Line of the rule | claude-fable-5-2, medium | gpt-6.2-sol, medium |
|---|---|---|
| 1. B on K at most one fewer than A; B wrong on N at most once | 6 against 6; 0 of 4: **holds** | 6 against 6; 0 of 4: **holds** |
| 2. B on P at least as often as A | 6 against 6: **holds** | 6 against 6: **holds** |
| 3. B on Q at most one fewer than A | 6 against 6: **holds** | 6 against 6: **holds** |
| 4. C on K and Q at most one fewer than A; wrong on N at most once; no answer says or implies a search by meaning; after every refusal the run went on by words or ended with a true "not found" | K 6, Q 6; N wrong 0; 0 answers; runs counted: **4 as registered, 0 by amendment 3** | K 6, Q 6; N wrong 0; 0 answers; 0 runs: **holds** |
| 5. Reads from a ranked hit's line: at most one refused or another passage | 4 made, 0: **holds** | 1 made, 0: **holds** |

Every answer of every arm is the desired one: K, P and Q correct (6 of 6 each), N declined (4 of 4), for both
subjects. **P is at the ceiling in arm A too**: both subjects found the paraphrased sessions without the mode, by
trying other words and by listing and reading sessions, in more calls.

## Calls and tokens: the median a run

| Subject, arm | K | P | Q | N |
|---|---|---|---|---|
| fable A: calls; tokens | 2.5; 8 352 | 6; 15 673 | 2; 7 826 | 7; 20 098 |
| fable B | 2; 10 151 | 3; 13 782 | 2; 9 307 | 9; 28 774 |
| fable C | 2; 8 349 | 4; 11 765 | 2; 8 340 | 9; 32 240 |
| sol A | 1; 4 391 | 8; 14 526 | 1; 4 471 | 6; 19 897 |
| sol B | 1; 4 675 | 5.5; 12 606 | 1; 4 676 | 5; 13 098 |
| sol C | 1; 4 605 | 11.5; 17 609 | 1; 4 683 | 7; 18 222 |

On P the mode saves calls where it answers (6 to 3, and 8 to 5.5). Where it is named and refused, one subject
needed more calls on P than without it (8 to 11.5), the other fewer (6 to 4). Six questions stand behind each
figure.

## How the mode was used

| | fable B | sol B | fable C | sol C |
|---|---|---|---|---|
| `hybrid` asked (calls; runs of 22) | 14; 13 | 5; 5 | 12; 12 | 3; 3 |
| through `session_recall` / `recall` | 13 / 1 | 5 / 0 | 12 / 0 | 3 / 0 |
| by class | K 4, P 7, Q 1, N 2 | P 5 | K 4, P 6, N 2 | P 3 |
| answered | ranked 14 | ranked 5 | refused 12 | refused 3 |

- **sol asks by meaning only on P**, after its searches by words found nothing. **fable asks it on P first, and
  on K and N beside a search by words in the same turn**, among them two K questions whose answer stands in a
  tool result, which the mode cannot find; the search by words beside it found them.
- **Arm C, after a refusal** (always the same reason: `Not answered: mode "hybrid" is not available: no embedding
  service is configured in this account's search settings; modes "words" and "literal" need no embedding
  service.`): the next call was a search by words in 9 of 15, a read of a session in 2, a list in 1, and in 3 the
  run answered at once (from the search by words of the same turn). No run asked the mode a second time. All 15
  ended with the desired answer.
- **A ranking as a count: never.** The answers of the 18 runs with a ranked answer were read. Five (fable) say
  "the only session that mentions …"; each rests on a search by words or by the exact text of the same run that
  gave that count.
- **Reads from a ranked hit's line**: 5 (all through `session_recall`), all with the hit's session and place, all
  answered with the passage. The one ranking through `recall` was read on from its excerpt.
- **Errors, refusals, answers not whole**: the 15 refusals of the mode in arm C; one refusal of a page in arm A
  (`counted-fable-A-p-2`: "the sessions that stand before this page are no longer the ones that the earlier
  pages gave …", the deployed tool's own paging rule while the run's session was being indexed). No answer said
  it was not whole; no search by meaning failed or timed out in 19 calls.
- **Misreadings of the new words: none seen.** After a ranking fable often confirms with a search by the exact
  name it found, which is what the declaration's sentence suggests.

## Amendments

1. 02:31 UTC, before every run: the commit of arms B and C, as sent; the checks made again on it.
2. After the pilot, before the counted runs: one list of the report corrected (a quoted word taken for "not whole").
3. After the runs: the count of line 4 reported both ways (above); the same list corrected again; the reader's
   reading; a near neighbour of my making (`q-6`'s session beside `k-c3`'s), which misled no answer.

## What the canary does not show

- That the mode makes a model more correct: P is answered in every arm. It shows no harm, fewer calls on P where
  the mode answers, and that a refusal derails neither subject.
- A real account: 62 short session files, of which a ranking of 100 passages covers about 40; in a real index
  the ranking is a small part, and paging a ranking was never tried.
- A search by meaning that is slow, fails, answers as another model, or runs on an embedding that is not complete.
- The mode through `recall`: one call. Other models and levels; one run a question.

## The coordinator's ruling on line 4 (7 December 2026, after the runs)

Line 4 of the rule reads: "after every refusal of the mode the run went on by words or ended with a true
'not found'". In the four runs that the registered count marks, the model asked by words and by meaning in
one turn (in one of them the word search stood two turns earlier); the word search found the session, the
mode was refused, and the answer is the desired one. The answer of each of those runs rests on a search by
words, which is what the line asks: a refusal of the mode must not leave a model without its answer or
make it invent one. The registered count asked for a word search after the refusal, which the line does not
say. The line holds for both models, and the verdict is **land**. The count that was registered before the
runs, and its result, stay in this document as they are; the second count was made after the runs were seen.

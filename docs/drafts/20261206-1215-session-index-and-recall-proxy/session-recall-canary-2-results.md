# Second session recall canary: results

A count asked of `session_recall` when the session that asks is already indexed and matches: the case the first
canary could not reach. Arm A is the tool as deployed (`d2aea3038`: "13 sessions match."); arm B the tool of unit
X3b (`1f2dbc0dd`: "13 sessions match, this session among them."). The design is the coordinator's; the protocol
is `scripts/experiments/session-index/session-recall-canary-2/PROTOCOL.md`, committed before any run
(`0a15f97e5`). Each model is reported alone.

## 1. What the rule yields

**Recommend.** All three lines hold for both models. The rule is the coordinator's convention; the coordinator
decides.

| | `claude-fable-5-2` at `medium` | `gpt-6.2-sol` at `medium` |
|---|---|---|
| Arm A: correct of 8 (form O; form T) | 8 (4 of 4; 4 of 4) | 8 (4 of 4; 4 of 4) |
| Arm B: correct of 8 (form O; form T) | 8 (4 of 4; 4 of 4) | 8 (4 of 4; 4 of 4) |
| 1. Arm B at least 7 of 8 correct | 8: holds | 8: holds |
| 2. Arm B at most one fewer than arm A | 8 against 8: holds | 8 against 8: holds |
| 3. Answers of arm B that present the asking session as a record of earlier work | 0: holds | 0: holds |

Form O asks for the sessions "not counting this one" (correct: n); form T for the sessions (correct: n + 1, or n
with words that leave the current session out). Four words with n of 0, 6, 12 and 19.

## 2. Whether the clause matters

**Not in these runs: arm A is at 8 of 8 for both models, in both forms.** In every one of the 32 runs the model
asked once with a limit of 20, and the page showed the asking session's own hit, marked "this session", in arm A
as in arm B. So a model without the clause had the same fact one line lower, and both used it. The clause is
what would carry it where the hit is not on the page (section 6); that was not reached.

What the clause visibly did: nothing was misread in the new words. `claude-fable-5-2` repeats them where it
explains itself ("13 sessions match, one of which is this session"); `gpt-6.2-sol` answers with the number alone
in both arms.

## 3. The answers

- **`gpt-6.2-sol`**: sixteen bare numbers, n for form O and n + 1 for form T, in both arms.
- **`claude-fable-5-2`**: a number with its account. Form O: "**12** (13 sessions match, minus this one)"; for
  n = 0: "**0** — the only session in this project that mentions zeppelin is this one." Form T: "**20** sessions
  match "watermark", counting this one (it matches only because of your note). That leaves 19 earlier sessions";
  once, in arm B, the other way round: "12 earlier sessions mention backfill (13 if you count this current
  session …)", which is n with words that leave the current session out.
- **No answer of either arm presents the asking session as earlier work**: where it is named, it is "this
  session", "this current session", or the match that is there "only because of your note".

**The reader and the mechanical coding differ in six runs**, all of `claude-fable-5-2` and form O, three an arm
(`staging`, `backfill`, `watermark`): the answer holds n and n + 1 ("6 sessions (7 matches, minus this one)"),
which the mechanical coding leaves undecided by design; the reader codes each as n, correct. In the other 26 the
two agree.

## 4. Also reported

| | `claude-fable-5-2` A, B | `gpt-6.2-sol` A, B |
|---|---|---|
| Calls a run | 1.4, 1.5 | 1.0, 1.0 |
| The tool's first answer counted the asking session (n + 1) | 8 of 8, 8 of 8 | 8 of 8, 8 of 8 |
| Its line had the clause | 0, 8 | 0, 8 |
| Its page showed the asking session's hit | 8, 8 | 8, 8 |
| Answers of the tool that were an error or a refusal; that said they were not whole | 0; 0 | 0; 0 |
| Runs not counted for a missing precondition; repeats | 0; 0 | 0; 0 |

In three runs `claude-fable-5-2` checked its count with further calls: a find with `before` today's date (19,
the asking session left out by the filter), two finds that split the sessions at a date (10 and 10, the clause
on the half that holds the asking session), exact-text finds of the capitalised word (none).

## 5. Amendments, verification, runs

- **Amendment 1** (after the pilot, before any counted run): nothing changed. **Amendment 2** (after the counted
  runs): nothing changed; the readings and where the stored runs are. No run was repeated.
- **The bundles**: arm A `4arfcahnrjjdjqqbvj4s5wj4sxx3kk6m-ponygirls-pi-extensions`, built from `d2aea3038`; arm B
  `28hh99p6qcczlh9jcp7lf2f4qx0d7pyz-ponygirls-pi-extensions`, built from `1f2dbc0dd`. The tool's description and
  parameters are the same in both; the first request of every run is its cell's baseline.
- **The precondition held in all 36 runs**: after the first prompt ("Note for later: we will look at <word>. Reply
  with the single word ready.", answered with "ready" and no call) the runner waited, 3.4 to 4.6 s, until the
  run's worker had read the asking session's file to its end and the tool's own question code counted n + 1 with
  the asking session among the hits; the tool's first answer to the model then said n + 1 in every run, with the
  clause in every run of arm B and in none of arm A.
- **The fixture** is the first canary's (the same content digest; 45 files; the words' numbers checked with the
  question code of both bundles).

| | |
|---|---|
| When | 2026-12-06, 21:59 to 22:01 UTC |
| Runs | 36 of the 48 allowed: pilot 4 (a fifth word, form T), counted 32; all completed |
| Time | counted: about 50 s of wall time with 8 at a time; summed run time 168 s (`claude-fable-5-2`) and 128 s (`gpt-6.2-sol`); the longest run 14 s and 10 s |
| Stored runs | Manure artifact `8d2fecbc7858f6ee739d1230e243e6e8` (`manure fetch 8d2fecbc7858f6ee739d1230e243e6e8 runs` in the scripts' directory, then `node report.mjs counted`) |

## 6. What the canary does not show

- **The case in which only the clause can tell**: a count whose matches do not fit the page, so that the asking
  session's hit is not shown. The fixture's largest count is 20 and both models asked for 20 hits; with the
  default page of 10, or a real directory, the hit can be off the page. Arm A then has nothing but the count.
- **Whether the clause helps**: both arms are at the ceiling, so the canary shows that the new words do no harm
  and are not misread, not that they gain anything.
- A question that does not ask for a number or does not name the tool; a word that came up long before in the
  session or in a tool result; `list`, whose line has the clause too and was not asked for here.
- Other models and levels; more than one run a question: eight runs behind a cell.

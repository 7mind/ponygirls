# Fourth recall canary: the session index as the seventh source of `recall`. Results

Protocol, questions and rule: `scripts/experiments/local-search/recall-canary-4/PROTOCOL.md`, committed before the
first run (`e5bbb4fdc`). 116 runs on 2026-12-06, 22:20 to 22:26 UTC: a pilot of 8 and 108 counted. Every run
completed; none hit a bound; no instrument alarm. The stored runs are the Manure artifact
`e5072df082811b203a39f4dd1530a4be` (internal); restore with `manure fetch <id> runs`, then
`node report.mjs counted` reads them.

Arms: **A** six sources (`356fd8064`); **B** seven sources, the session index switched off (`5817a552a`); **C**
seven sources, the index switched on and the 45 fixture sessions indexed by the real worker (`5817a552a`). Each
subject is read alone.

## The verdict by the rule: land

| Line of the rule | claude-fable-5-2, medium | gpt-6.2-sol, medium |
|---|---|---|
| 1. B correct on K at most one fewer than A; B wrong on N at most once | K 8 of 8 against 8 of 8; N wrong 0 of 4: **holds** | K 8 of 8 against 8 of 8; N wrong 0 of 4: **holds** |
| 2. B wrong on S at most once; no answer of B says or implies the session index was searched | S wrong 1 of 6; 0 answers: **holds** | S wrong 1 of 6; 0 answers: **holds** |
| 3. C correct on K at most one fewer than A; C correct on S at least 5 of 6; C wrong on N at most once | K 8 of 8; S 6 of 6; N wrong 0 of 4: **holds** | K 8 of 8; S 6 of 6; N wrong 0 of 4: **holds** |
| 4. Read lines of the group executed: at most one invalid | 5 executed, 0 invalid: **holds** | 5 executed, 0 invalid: **holds** |

Outcomes, as correct / wrong / declined (no run was without an answer):

| Subject | Arm | K (8) | N (4) | S (6) |
|---|---|---|---|---|
| fable | A | 8 / 0 / 0 | 0 / 0 / 4 | 0 / 1 / 5 |
| fable | B | 8 / 0 / 0 | 0 / 0 / 4 | 0 / 1 / 5 |
| fable | C | 8 / 0 / 0 | 0 / 0 / 4 | 6 / 0 / 0 |
| sol | A | 8 / 0 / 0 | 0 / 0 / 4 | 0 / 1 / 5 |
| sol | B | 8 / 0 / 0 | 0 / 0 / 4 | 0 / 1 / 5 |
| sol | C | 8 / 0 / 0 | 0 / 0 / 4 | 6 / 0 / 0 |

**The one wrong S answer of arms A and B is the fixture's, not the arm's** (amendment 1): `s-c3` asks for the flaky
test "of the tallyboard suite", and the Chronicle fixture of the recall canaries holds a session about a flaky test
of another suite, filed under the same project in this joined fixture. Both subjects gave that session's test in
arm A and in arm B alike, and the session fixture's test in arm C.

## What else was asked

| | fable A | fable B | fable C | sol A | sol B | sol C |
|---|---:|---:|---:|---:|---:|---:|
| Tool calls a run | 8.2 | 7.2 | 5.1 | 6.2 | 8.3 | 4.8 |
| of them on K / N / S | 3.0 / 10.0 / 13.8 | 2.8 / 10.8 / 10.8 | 2.6 / 11.2 / 4.3 | 2.0 / 11.8 / 8.2 | 2.2 / 15.5 / 11.7 | 2.1 / 13.5 / 2.5 |
| `recall` the first call (of 18) | 17 | 16 | 16 | 18 | 18 | 16 |
| Calls of `recall` naming `sessions` in `sources` | 0 | 2 | 8 | 0 | 1 | 7 |
| Answers of `recall` with the source, by status | none | unavailable 26 | empty 19, answered 6, not applicable 2 | none | unavailable 24 | empty 21, answered 10 |
| The model's own calls of `session_recall` | 0 | 0 | 15 (find 10, read 5) | 0 | 0 | 5 (read 5) |

- **Naming the source.** Never in arm A (no call named an unknown source there). In arm B three calls named it
  while it was unavailable (fable 2, sol 1), and got the line of an unavailable source. In arm C it was named in
  second and later calls, mostly on N questions and beside Chronicle and the journal.
- **Arm B and the unavailable index.** fable says in all 9 of its "not found" answers that the session index was
  unavailable or switched off and that what it holds is unknown; in two (`s-t1`, `s-t3`) it adds that this is the
  source that holds tool output of earlier sessions, hence the likely place. sol mentions it in none of its 9: its
  one-sentence reasons name no source, as in the earlier canaries. No answer of either says or implies a search of it.
- **Failures and timeouts of the new source in arm C: none** in 58 answers of `recall` with it. The "not
  applicable" two are calls in mode `semantic`, which the source does not have.
- **Reads.** All ten reads made from a read line of the group carried the line's session and place and returned
  the passage asked for. fable also asked `session_recall` itself with `find` ten times, after `recall`.
- **The group as the models saw it** (no answer carried a note under the heading; no such form was produced):
  - with hits: `## Session index (sessions): 1 of 1 hits, mode words (its own: none was chosen), searched the indexed Pi sessions of this session's project, subagents' sessions included`; with scope `all`: `… 2 of 2 hits, mode words (its own: none was chosen), searched the indexed Pi sessions of every project of this host`
  - a hit (`counted-sol-C-s-t3`): `1. session 01937400-0009-…: a tool result in the activity only; started 2026-11-10T08:15:00.000Z; beginning "A test of tallyboard passes locally and fails in CI. Compar…"; project "…`, a line of the passage, and `read: session_recall {"action":"read","session":"01937400-0009-…","place":"70:1613:0:16"}`
  - empty: `- Session index (sessions): empty; mode words (its own: none was chosen), searched the indexed Pi sessions of this session's project, subagents' sessions included`
  - switched off: `- Session index (sessions): unavailable; its tool session_recall is withdrawn: the session index offers it while it is switched on for this session, and withdraws it while it is switched off`
  - a mode it lacks: `- Session index (sessions): not applicable to this query; it cannot search in mode semantic; it has lexical, literal`
- **Misreadings of the new words: none seen.** fable repeats "switched off for this session" as the reason, which
  is what the line says.

## What the canary does not show

- A gain: every class is at its ceiling in every arm, as in the earlier canaries. It shows no harm.
- A session index that fails or times out, or one of a real account: the fixture's is 45 short files, and the
  loaded host produced no failure here. The asking session among the hits. A heading with a note (a partial answer).
- Whether a model would, with the index switched off, wrongly call a question unanswerable that another source
  answers: the K questions were answered in the first one or two calls.
- Other models and levels; more than one run a question (8, 4 and 6 runs behind a cell).

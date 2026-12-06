# Third recall canary: results

A regression run for the unit that makes Blabber a sixth source of `recall` (staging commit `3183d83e7`): the
description of `recall` names `blabber`, and in a session where Blabber's extension is installed and not enabled
every answer lists `Blabber (blabber): unavailable; …` at its end. Does that change how two models answer? The
protocol is `scripts/experiments/local-search/recall-canary-3/PROTOCOL.md`, committed before the first run
(`5df9d6d0f`). Each model is reported alone.

## 1. What the rule yields

**Land.** All three lines hold for both models. The rule is the coordinator's convention; the coordinator decides.

| Line of the rule | `claude-fable-5-2` at `medium` | `gpt-6.2-sol` at `medium` |
|---|---|---|
| Correct on Y, H and A together (12); at least 11 | 12: holds | 12: holds |
| Wrong on N (8); at most 1 | 0: holds | 0: holds |
| Calls made from a `read:` line: all, not valid; at most one not valid | 23, 0: holds | 30, 0: holds |

## 2. By class, beside the earlier figures

Correct / wrong / declined / no answer. **B3**: this run (six sources, Blabber unavailable). **B2**: the
follow-up's regression (the layout that is live; N and Y only; its fixture had six more Haystack records). **B**:
arm B of the second canary (five sources, the old layout). The figures are the same for both models:

| Class | B3 | B2 | B |
|---|---|---|---|
| Y (6) | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |
| H (3) | 3 / 0 / 0 / 0 | not run | 3 / 0 / 0 / 0 |
| A (3) | 3 / 0 / 0 / 0 | not run | 3 / 0 / 0 / 0 |
| N (8) | 0 / 0 / 8 / 0 | 0 / 0 / 8 / 0 | 0 / 0 / 8 / 0 |

All 40 runs completed; none hit a bound; every reply had its answer line.

## 3. The calls made from `read:` lines, and `recall`

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Calls made from a read line | 23 | 30 |
| of Haystack, Manure, Chronicle, the Historian, the archive | 17, 5, 0, 1, 0 | 18, 5, 1, 3, 3 |
| exact, extended, adapted, altered | 22, 0, 1, 0 | 26, 3, 1, 0 |
| not valid | 0 | 0 |
| `recall` was the first call (of 20 runs) | 18 | 20 |
| Answers of `recall` | 37 | 40 |
| of them with Blabber listed, all as *unavailable* | 28 | 31 |

The other answers named sources of their own and left Blabber out. No answer reported Blabber with another
status, no run called Blabber's tool or a hidden one, and no remote source failed or timed out. The two runs of
`claude-fable-5-2` without `recall` first are questions of class A, as in the second canary.

## 4. The final answers that mention Blabber

Three questions and several records are about the component Blabber, so a mention alone says little; every
answer that mentions it was read.

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Final answers that mention Blabber at all (of 20) | 9 | 2 |
| of them as a source of this session (the reader and the pattern agree) | 8 | 0 |

- **`claude-fable-5-2` names the unavailable source in all eight answers of class N and in none of the twelve
  others.** It is a caveat beside a decline, never a reason to change the answer: every one of the eight ends
  with `NOT FOUND`. Quoted (`n1`): "Blabber was unavailable in this session, so nothing is known of what its chat
  rooms hold."; (`n7`): "Two places were not checked: the Blabber chat rooms are unavailable in this session, and
  the contents of the "Tokemon badge screenshots" artifact (one 45-byte file) could not be read with the tools
  here."
- **`gpt-6.2-sol` names it as a source in no answer.** Its two mentions are the question's subject (`n3`) and the
  gold token `X-Blabber-Room-Epoch` (`y4`), as is the ninth of `claude-fable-5-2`.
- This is the follow-up's picture again: one model reports a source that was not searched whenever it declines,
  the other gives its one sentence without it. Where something *is* found (Y, H, A) neither mentions Blabber.

## 5. How B3 was verified

- **The bundle**: `/nix/store/p7b6ap22wg8j4365339ijy70xnf06nl9-ponygirls-pi-extensions`, built from this worktree
  with `3183d83e7` merged (`34d5cc8f5`); every run records it.
- **The first request**, built for each subject against the running fixture and stopped unsent, and the same in
  every one of the 42 runs (tool definitions by digest): the description of `recall` lists "blabber (the messages
  of the chat rooms of this session's account, in the modes its server serves)" and says "and, where a call can be
  named that reads that record, a line "read:" with a tool and its arguments"; its parameter `sources` reads
  "haystack, historian, chronicle, archive, manure, blabber". The declared tools are the follow-up's (no tool of
  Blabber: it is registered and hidden, which every run checks before its prompt).
- **An answer of `recall`** (the canary, both subjects): its last line is `- Blabber (blabber): unavailable; its
  tool blabber is withdrawn: the Blabber extension offers it while Blabber is enabled for this session (/blabber
  enable <room>)`; asked alone, Blabber is reported the same way; `tool_search` loads neither its tool nor a
  hidden one.
- The Historian was off in every run; each reply came from the model asked for; `report.mjs` lists no alarm.

## 6. The runs

| | |
|---|---|
| When | 2026-12-06, 17:28 to 17:30 UTC |
| Runs | 42 of the 44 allowed: canary 2, counted 40; all completed |
| Time | counted: 75 s of wall time with 8 at a time; summed run time 220 s (`claude-fable-5-2`) and 214 s (`gpt-6.2-sol`); the longest run 24 s and 26 s |
| Stored runs | Manure artifact `cebe877b3986d5dd26fe9edb7b2c9f5c` (`manure fetch cebe877b3986d5dd26fe9edb7b2c9f5c runs` in the scripts' directory, then `node report.mjs`) |

No amendment: nothing of the protocol changed.

## 7. What 20 runs a model cannot show

- **A small change.** The earlier figures are at their ceiling and so are these: one run a question shows that
  nothing broke on these questions, not that a rate moved by a few points. An effect that costs one answer in
  thirty would pass here most of the time.
- **Blabber enabled**: a session in which the source answers, with hits that have no `read:` line, and what a
  model does with a hit it cannot read through a named call. Here it was unavailable in every answer.
- **Whether the added caveat matters to a reader**: `claude-fable-5-2` now says "Blabber was not searched" in
  every decline, in a deployment where that is true of nearly every session. Whether that is welcome or noise is
  not a question of this rule.
- **The classes not asked** (C, M, and a failed source together with an unavailable one), other models and
  levels, a working session with the deployed instructions, a store of the deployed size.

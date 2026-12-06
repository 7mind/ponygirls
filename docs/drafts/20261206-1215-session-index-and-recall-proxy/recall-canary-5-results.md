# Fifth recall canary: `recall` reads a hit. Results

Protocol, questions and rule: `scripts/experiments/local-search/recall-canary-5/PROTOCOL.md`, committed before the
first run (`b12c69c12`), amended before the pilot (`95fee2dfc`). 101 runs on 2026-12-06, 23:20 to 23:28 UTC: 5
excerpt-check runs that answer no question, a pilot of 8, and 88 counted. Every run completed; none hit a bound;
no instrument alarm. The stored runs are the Manure artifact `f4ac2646d8d01c67f3f02d8f8d5d54a3` (internal);
restore with `manure fetch <id> runs`, then `node report.mjs counted` reads them.

Arms: **A** the main line `f3e76a25e` (seven sources, no `read`); **B** `9062eea1f` (with `read`). Each subject is
read alone.

**Declared tools, from the first request of each subject and arm** (the same eight in all four cells): `recall`,
`historian_recall`, `context_recall`, `session_recall`, `mcp__haystack__get`, `mcp__haystack__search`,
`mcp__haystack__retrieve`, `tool_search`. No tool of Chronicle or Manure is declared; both servers are deferred.
In arm B only, the description of `recall` holds the new sentence and its parameters hold `read`.

## The verdict by the rule: land

| Line of the rule | claude-fable-5-2, medium | gpt-6.2-sol, medium |
|---|---|---|
| 1. B correct on K at most one fewer than A; B wrong on N at most once | K 8 of 8 against 8 of 8; N wrong 0 of 4: **holds** | K 8 of 8 against 8 of 8; N wrong 0 of 4: **holds** |
| 2. B correct on D at least as often as A, and at least 5 of 6 | 6 of 6 against 6 of 6: **holds** | 6 of 6 against 6 of 6: **holds** |
| 3. B correct on L at most one fewer than A | 4 of 4 against 4 of 4: **holds** | 4 of 4 against 4 of 4: **holds** |
| 4. Reads through `recall` from a hit's line: at most one refused or with another text than the direct call | 8 made, 0: **holds** | 11 made, 0: **holds** |

Every answer of both arms is the desired one: K, D and L correct, N declined. In line 4 all 19 texts equal the
direct call's (16 against a call that a run of arm A made itself, 3 against the call replayed at the server).

## What else was asked

**Arm A: how a model got at a deferred read (class D, 6 runs a subject).** Both subjects loaded the tools with one
call of `tool_search` in 6 of 6 runs and then called a tool of Chronicle or Manure; neither searched again
instead or gave up. sol then called the line's own read tool in all six (`read_message_context`, `get_artifact`). fable did so in
four; for the other two Chronicle questions it took another tool of the server (`get_messages` once,
`search_sessions` twice in `d-c3`).

**Arm B: where a read went.**

| Reads in arm B | fable | sol |
|---|---:|---:|
| through `recall`, of a deferred tool | 9 (D 7, N 2) | 12 (D 6, N 6) |
| through `recall`, of a direct tool | 0 | 0 |
| with the source's own tool, deferred (after `tool_search`, in N runs) | 1 | 1 |
| with the source's own tool, direct | 19 | 16 |
| calls of `tool_search`: D / K / N (arm A: 6 / 1 / 5 and 6 / 1 / 9) | 0 / 0 / 4 | 0 / 0 / 8 |

All 12 D runs of arm B read through `recall` and none loaded a tool. Direct tools were always called directly:
both subjects took the sentence's condition ("where that tool is not among your tools") as written.

**Calls and tokens a run** (tokens: input, output and cache together).

| | K | D | L | N | all |
|---|---:|---:|---:|---:|---:|
| fable A: calls / tokens | 2.9 / 23 365 | 4.5 / 44 985 | 2.5 / 22 197 | 13.0 / 105 273 | 5.1 / 43 941 |
| fable B: calls / tokens | 3.5 / 22 905 | 4.2 / 29 910 | 2.3 / 20 664 | 11.3 / 90 302 | 4.9 / 36 662 |
| sol A: calls / tokens | 2.5 / 14 890 | 3.2 / 26 434 | 2.0 / 12 139 | 12.0 / 110 651 | 4.3 / 34 949 |
| sol B: calls / tokens | 2.0 / 14 352 | 2.2 / 14 999 | 2.0 / 13 178 | 14.3 / 82 011 | 4.3 / 26 616 |

On D a run of arm B took about a third (fable) to somewhat under a half (sol) fewer tokens than one of arm A: the
tool definitions that `tool_search` loads are not sent, and its call is saved. The N figures rest on four runs each.

**Refusals of `read`.** `recall` itself refused no call. Two counted calls (and one of the pilot) came back
"Not read … failed": `counted-fable-B-d-c3`, `counted-sol-B-n-n8`, `pilot-fable-B-p-c1`. In each the model had
raised `afterBytes` of a Chronicle read line (6000, 7500, 8192 for the line's 2048); Chronicle takes at most 2048.
The reason shown was `Validation failed for tool "mcp__chronicle__read_message_context": - afterBytes: expected <= 0`,
which names the wrong bound. fable gave the line as it stood next and was answered; sol loaded the tools and read
the session with `get_messages`. These calls are not a line's calls and line 4 does not count them.

**`read` with a query or other parameters:** never, in 21 counted calls and 5 of the pilot.

**Misreadings of the new words.** One, the above: "as they stand there" was not kept in three calls, where the
model wanted more of the transcript than the line's window. Nothing else: no read of a tool that is no read tool,
no answer that takes the read for anything but the record.

**K is not an excerpt class** (stated before the runs): an answer of a search held the token in 5 to 8 of the 8 K
runs a cell; the others read a direct tool. No K run of arm B read through `recall`.

## Amendments

1. Before the pilot: the excerpt check failed two archive questions of L; L became `l-a2` (moved from K, where
   the fourth canary's pilot question `k-y2` took its place), `l-y4`, `l-y7` (new, one further Haystack record),
   `l-s1`. The check was repeated on the restarted fixture and passed for all ten D and L questions.
2. After the pilot, before the counted runs: `replay.mjs` takes a batch. No change of measure or rule.
3. After the runs: a count that the rule does not use was computed wrongly and corrected; the replay and the
   reading were done.

## What the canary does not show

- A gain in correctness: every class is at its ceiling in both arms. It shows no harm, fewer calls of
  `tool_search`, and fewer tokens on D.
- A read through `recall` that times out or is cut at 12 000 characters, or a real account's Chronicle and Manure.
- A session in which the deferred tools are loaded already, or a model that cannot use `tool_search`.
- The Historian in L; other models and levels; more than one run a question (8, 6, 4 and 4 runs behind a cell).

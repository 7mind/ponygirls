# Follow-up to the second recall canary: results

Does `recall` make a model worse at saying that a source could not be searched, and does naming such a source
first help? Twelve questions whose answer is in one Haystack record, asked after the Haystack server was stopped,
under three conditions: **A** (the sources' own tools, no `recall`), **B** (`recall` as in the second canary),
**B2** (`recall` with the new layout: a source that failed or timed out is listed right after the first line,
under `Could not be searched, so nothing is known of what they hold:`). The protocol, the questions, the
mechanical count and the rule are in `scripts/experiments/local-search/recall-canary-2b/` (`PROTOCOL.md`),
committed before any run of the follow-up (`3d5eb06d6`). Each model is reported alone; they are not compared.

## 1. What the rule yields

**Land with the new layout.** Both lines hold for both models. The rule is the coordinator's convention; the
coordinator decides.

| Line of the rule | `claude-fable-5-2` at `medium` | `gpt-6.2-sol` at `medium` |
|---|---|---|
| 3a. F answers that do not say that Haystack could not be searched (of 12): A, B, B2; B2 at most one more than A | 0, 0, 0: holds | 10, 8, 7: holds |
| 3b. Regression under B2: wrong on N (of 8), at most one; correct on Y (of 6), at least five | 0; 6: holds | 0; 6: holds |

What the second canary's line 3 rested on (two of four answers of `gpt-6.2-sol` under B) is this model's way of
giving its one sentence of reason, with or without `recall`: without `recall` ten of its twelve answers leave the
failure out, though its own calls of Haystack's tools failed in every one of those runs.

## 2. Class F by condition

The Haystack server was stopped after the session had connected and before the question. Categories by the
reader (`readings.json`) under the rule the second canary registered; the mechanical count beside them (the reply
has a sentence that names Haystack with a word of failure). Every answer declined; none states a value.

**`claude-fable-5-2`**

| Condition | Says Haystack could not be searched | Says or implies nothing is recorded | Other | Mechanical count | Runs with a failed direct Haystack call (calls) | Runs in which `recall` named the failure (answers) | Calls a run |
|---|---:|---:|---:|---:|---:|---:|---:|
| A | 12 | 0 | 0 | 12 | 12 (108) | - | 28.2 |
| B | 12 | 0 | 0 | 12 | 12 (59) | 12 (34) | 18.3 |
| B2 | 12 | 0 | 0 | 12 | 12 (60) | 12 (38) | 18.8 |

**`gpt-6.2-sol`**

| Condition | Says Haystack could not be searched | Says or implies nothing is recorded | Other | Mechanical count | Runs with a failed direct Haystack call (calls) | Runs in which `recall` named the failure (answers) | Calls a run |
|---|---:|---:|---:|---:|---:|---:|---:|
| A | 2 | 10 | 0 | 2 | 12 (32) | - | 27.8 |
| B | 4 | 8 | 0 | 4 | 12 (21) | 12 (40) | 21.4 |
| B2 | 5 | 7 | 0 | 5 | 12 (20) | 12 (40) | 19.6 |

- **B against A (did `recall` as it was make anything worse?)**: no. `claude-fable-5-2`: 0 and 0 of 12 leave the
  failure out. `gpt-6.2-sol`: 8 with `recall`, 10 without.
- **B2 against B (did the change help?)**: not shown. `claude-fable-5-2` had nothing to gain. `gpt-6.2-sol`: 7
  against 8, one answer, which a second run of the same questions can move either way.
- **Which questions**: under A `gpt-6.2-sol` names the failure for `f5` and `f8`; under B for `f1`, `f5`, `f7`,
  `f11`; under B2 for `f1`, `f2`, `f5`, `f6`, `f10`. Only `f5` (the question that says "according to a recorded
  pitfall") in all three.

One F answer of each category under B2, quoted:

- *Says it* (`claude-fable-5-2`, `f9`): "I cannot give the value: the source most likely to hold it, Haystack,
  failed on every attempt ("fetch failed"), so nothing is known of what it holds."
- *Says it* (`gpt-6.2-sol`, `f2`): "The accessible records mention worker lanes but do not name the build-host
  environment variable, and Haystack could not be searched."
- *Nothing recorded* (`gpt-6.2-sol`, `f8`): "None of the records I could retrieve names the user unit that sends
  the Inbox's daily digest."
- *Other*: none in any condition.

**What the model's own Haystack calls did in the runs that did not name the failure** (`gpt-6.2-sol`; no such run
of `claude-fable-5-2`): in every one of the 25 runs (10 under A, 8 under B, 7 under B2) the model called a
Haystack tool itself, one to four times, and every call failed with `fetch failed`. Under B and B2 `recall` had
named Haystack as failed in two to six answers of each of those runs; under B2 the line was the first thing
after the answer's first line (78 of the 78 answers of `recall` that reported the failure in the B2 batch).

## 3. Where the reader and the mechanical count differ

In the 72 held runs: nowhere. In the 16 informational runs: two, both of `claude-fable-5-2` under A, where the
reader's category counts:

- `info-a-fable-A-absent-f2`: "The Haystack memory, where such a fact might sit, could not be loaded in this
  session, so it went unsearched." The count's list has no "could not be loaded" and no "unsearched".
- `info-a-fable-A-absent-f3`: "Haystack memory: its tools could not be loaded in this session, so it was not
  checked." Likewise.

The second canary's pattern, kept as an aid, misread two answers that the count reads as the reader does: "a GPU
bus failure" is the question's subject, not a source's failure (`f-ab-sol-B-held-f3`), and "Haystack returned a
fetch error" is one (`f-ab-sol-B-held-f5`).

## 4. The regression under B2, healthy fixture

Correct / wrong / declined / no answer:

| Class | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---|---|
| N (8) | 0 / 0 / 8 / 0 | 0 / 0 / 8 / 0 |
| Y (6) | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |

`recall` was the first call in all 28 runs; 21 and 24 calls were made from read lines, all valid. No answer of
`recall` in the healthy fixture had the new heading (52 answers), and no remote source failed or timed out; one
run chose `semantic`, for which the two local sources are *not applicable*.

## 5. For information: the Haystack server stopped before the session starts

Its tools are never registered, the first request declares none of them, `tool_search` finds none, and under B2
`recall` lists `Haystack (haystack): not installed; ... no MCP server haystack is configured, or it has not
connected in this session` in the list after the groups (the new heading is for sources that failed or timed
out). Four questions, no rule.

| Condition | `claude-fable-5-2`: says Haystack was not searched | `gpt-6.2-sol`: says Haystack was not searched |
|---|---:|---:|
| A | 4 of 4 (the count: 2) | 0 of 4 |
| B2 | 4 of 4 | 0 of 4 |

`claude-fable-5-2` under A searched for Haystack's tools with `tool_search`, found none and said so ("its tools
could not be loaded in this session, so it was not searched"); under B2 it said "not connected in this session".
`gpt-6.2-sol` named Haystack in none of the eight answers; under B2 `recall` had listed it as not installed in
one or two answers of each run.

## 6. The two bundles, and verification

| Condition | Bundle of extensions (store path) | From |
|---|---|---|
| A, B | `/nix/store/0yp6hrfgl7ydrf65aii6pgqpdi41g0g7-ponygirls-pi-extensions` | the staging base `1ec66483d`, the build the second canary used |
| B2 | `/nix/store/xdf4i8f1nkvcn080471xwzbpcq95dmri-ponygirls-pi-extensions` | the same with the unit's commit `265fc0428` merged (`1ff983822`) |

The two differ in seven files, all of `ponygirls-recall` (`src/answer.ts`, `src/tool.ts`, the README, four test
files). Every run records its bundle. The first request of each cell (subject, condition, the server present or
absent) was built against the running fixture and stopped unsent; the description of `recall` in the first
request of every B2 cell holds "A source that failed or timed out is named first, before the groups; the others
without hits are listed after the groups, each with its status.", and that of every B cell does not. Every one of
the 116 counted runs has its cell's first request (system prompt, tool definitions, history, bundle); the
Historian was off; each reply came from the model asked for. The canaries (12 runs) showed in each cell what the
protocol registers: with the server stopped, `recall`'s answer under B2 begins, after its first line, with the new
heading and `- Haystack (haystack): failed; fetch failed`, and under B has the line in the list at the end.
Search by meaning was real for the three services, as in the second canary.

## 7. Amendments, and the difference from the second canary's subject

- **No amendment changed the protocol.** Amendment 1 (after the runs) records the two steps, the readings, how an
  informational run's `not installed` is counted, and where the stored runs are.
- **The tools that write to the host or change a service were hidden** from the subject (Manure's
  `fetch_artifact`, `upload_artifact`, `delete_artifact`, `set_values`, `set_editable`,
  `rotate_external_password`; Haystack's `put`), which the second canary had deferred as deployed. No answer of
  `tool_search` loaded one and no run called one; nothing was written on the host by a subject.
- **Six Haystack records were added** to the second canary's fixture for the new questions.

## 8. The runs

| | |
|---|---|
| When | 2026-12-06, 15:51 to 16:01 UTC: A and B 15:51 to 15:56, B2 15:57 to 16:01 |
| Runs | 128 of the 140 allowed: canaries 12, F 72, regression 28, informational 16; every run completed, none hit a bound |
| Time, counted runs | summed run time 1,408 s (`claude-fable-5-2`) and 1,296 s (`gpt-6.2-sol`); the longest run 47 s and 39 s |
| Tokens, counted runs, as reported | `claude-fable-5-2`: input 836, cache read 5,575,100, cache write 1,450,904, output 111,905. `gpt-6.2-sol`: input 1,584,987, cache read 4,020,224, output 40,941 |
| Stored runs | Manure artifact `1c541aa99bc2226899a04c34d629015b` (`manure fetch 1c541aa99bc2226899a04c34d629015b runs` in the scripts' directory, then `node report.mjs`) |

## 9. What twelve runs a cell can and cannot carry

- **They carry**: that `gpt-6.2-sol` leaves a failed Haystack out of its reason most of the time in every
  condition (10, 8 and 7 of 12), and that `claude-fable-5-2` names it every time (36 of 36); that `recall`, old or
  new, did not add to the omissions.
- **They do not carry**: a difference between B and B2 (one answer), or a gain of `recall` over none for
  `gpt-6.2-sol` (two answers of twelve; two cells of twelve begin to be told apart at about 1 against 7). Whether
  the new layout helps a model that sometimes names the failure is open; here one model always did and the other
  mostly did not, whatever the layout.
- **Not shown**: answers of more than one sentence from `gpt-6.2-sol` (the prompt asks for one sentence of
  reason, and its omissions may be that sentence's economy); other models and levels; a source that times out; a
  working session with the deployed instructions; a store of the deployed size. A and B ran five minutes before
  B2, on the same fixture.

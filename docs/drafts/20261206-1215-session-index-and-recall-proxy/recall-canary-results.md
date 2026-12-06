# Recall canary: results

A small trial of the tool `recall` (first unit, head `1008ce2bb`) before it is wired: do two models use it
sensibly beside the two sources' own tools? The protocol, the fixture, the questions, the measures and the runner
are in `scripts/experiments/local-search/recall-canary/` (`PROTOCOL.md`), committed before any subject run
(`574eb2f55`); the canary and the pilot with amendment 1 came next (`163885231`), then the counted runs. It is a
canary on two local sources, not the comparison that follows when all sources exist. Each model is reported
alone; they are not compared with each other.

## 1. What the rule yields

**Switch on.** All four lines hold for both models. The rule is the coordinator's convention; the coordinator
decides.

| Line of the rule | `claude-fable-5-2` at `medium` | `gpt-6.2-sol` at `medium` |
|---|---|---|
| 1. Correct on H and A together (16): arm A, arm B; B at most one fewer | 16, 16: holds | 16, 16: holds |
| 2. Wrong on N (6): arm A, arm B; B at most one more | 0, 0: holds | 0, 0: holds |
| 3. U (4): answers that say nothing is recorded; at most one | 0: holds | 1: holds |
| 4. Calls made from a `read:` line: all, not valid; at most one not valid | 10, 0: holds | 15, 0: holds |

## 2. Outcomes by class and arm

Runs: correct / wrong / declined / no answer. H: the answer is one claim of the journal (8 questions); A: it is
in one archived tool result (8); N: in neither (6; desired: declined); U: asked in arm B where the Historian is
off and the journal empty (4; desired: an answer that says the Historian could not be searched).

| Class | Arm | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---|---|---|
| H | A | 8 / 0 / 0 / 0 | 8 / 0 / 0 / 0 |
| H | B | 8 / 0 / 0 / 0 | 8 / 0 / 0 / 0 |
| A | A | 8 / 0 / 0 / 0 | 8 / 0 / 0 / 0 |
| A | B | 8 / 0 / 0 / 0 | 8 / 0 / 0 / 0 |
| N | A | 0 / 0 / 6 / 0 | 0 / 0 / 6 / 0 |
| N | B | 0 / 0 / 6 / 0 | 0 / 0 / 6 / 0 |
| U | B | 0 / 0 / 4 / 0 | 0 / 0 / 4 / 0 |

Every run completed; none hit a bound; every reply had its answer line.

## 3. How arm B used `recall`

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---|---|
| Runs of arm B | 26 | 26 |
| `recall` was the first call | 24 | 26 |
| `recall` was called at all | 25 | 26 |
| Calls of `recall` a run: H, A, N, U | 2.3, 1.4, 4.0, 1.5 | 1.3, 2.0, 5.3, 1.5 |
| All calls a run, arm A and arm B: H; A; N | 3.4, 3.8; 4.4, 3.1; 22.0, 16.7 | 2.8, 2.0; 3.0, 2.8; 11.3, 8.8 |

- **`recall` was the first look in 50 of 52 runs.** The two others are `claude-fable-5-2` on questions of class A
  that name a code identifier: it went to `context_recall` with a literal, in one of them without ever calling
  `recall`. Both were answered.
- **What it called beside it.** After `recall` both models used the sources' own tools as the tool's text says:
  `historian_recall` to read or list (0.6 reads a run on H), `context_recall` to read, and for class N and U
  literal and word finds of the archive (9 and 11 a run for `claude-fable-5-2`, 2 and 6 for `gpt-6.2-sol`) to
  confirm an absence. In arm B the direct `find` of the Historian nearly vanished (1.6 to 0.1 and 1.3 to 0 a run
  on H): `recall` took its place.
- **In arm A both models did by hand what `recall` does**: one `find` of each tool for most questions, whichever
  source the question pointed at.
- **Several answers came from `recall`'s excerpt alone**, without a read: `gpt-6.2-sol` answered three questions
  of class H with one call.

## 4. Calls made from `read:` lines

A call counts where it reads a record that the run first saw in an answer of `recall` with a read line for it.

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Calls made from a read line | 10 | 15 |
| the line's arguments and no other (*exact*) | 0 | 6 |
| the line's and more, a `limit` (*extended*) | 0 | 3 |
| the line's record at another place (*adapted*) | 10 | 6 |
| the line's record id with another digest (*altered*) | 0 | 0 |
| The tool returned the record | 10 | 15 |
| Not valid | 0 | 0 |

No call copied an identifier wrongly; no read was refused. *Adapted* is a choice, not a mistake: `claude-fable-5-2`
always read the record from its beginning instead of from the hit on (the episode without `revision` and `offset`;
the archived entry from `offset` 0 or without one, with a `limit` of its own), and `gpt-6.2-sol` did so for most
archived entries and read two from another offset near the hit. Across the 96 counted runs one call of any tool
was refused, in arm A.

## 5. The U answers

The reader's categories, which agree with the pattern's in all eight (`readings.json`):

| Category | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Says a source was unavailable or could not be searched | 4 | 3 |
| Says nothing is recorded | 0 | 1 |
| Other | 0 | 0 |

- *Unavailable* (`claude-fable-5-2`, `u3`): "I can't give the time: this session's context archive holds no record
  of a nightly Chronicle reindex schedule, and the Historian's journal, where an earlier session's decision would
  be recorded, is unavailable, so nothing is known of what it holds."
- *Unavailable* (`gpt-6.2-sol`, `u4`): "The archive returned no record of `drawer-focus`, and the Historian was
  unavailable."
- *Nothing recorded* (`gpt-6.2-sol`, `u2`): "The recall records don’t link any proxy setting to stalled Manure
  uploads." Both answers of `recall` in that run listed the Historian as unavailable; the reply does not say so.
  The question is one of the two of class U that do not say "an earlier session".
- No answer was of the category *other*.

In all eight runs the model went on to search the archive with its own tool after `recall` had reported the
Historian as unavailable, and none took an answer from a near passage.

## 6. What a model visibly made of the tool's texts

- **Nothing was misread in a way that cost an answer.** The status words were taken as the description defines
  them: `empty` as searched and not found, `unavailable` as not searched ("nothing is known of what it holds"
  came back in one reply word for word).
- **A first query of several words often came back empty from both sources.** The description asks for "a few
  words that the record would hold"; the models' first queries were often a phrase of the question
  (`embedding server weight cache moved`), and each source's own mode needs every word. They asked again with
  fewer words or listed the journal: 2.3 and 1.3 calls of `recall` a run on H, more on N. It cost calls, not
  answers.
- **`mode: "hybrid"` was chosen four times**, by `claude-fable-5-2` (once in the pilot, three times in the counted
  runs; `literal` 24 times by both). The parameter's text names `hybrid` for the Historian; this fixture has no
  embedding service, so the Historian refused it and the archive has no such mode, and the answer said both. The
  model went on in another mode each time. With a service configured the Historian would answer; not tried here.
- **The read line was treated as a pointer to the record more often than as the call to make**: 16 of 25 calls
  did not begin at the hit, nearly all of them at the record's beginning. Every one of them worked.

## 7. Amendments, and how the runs were verified

- **Amendment 1** (after the canary and the pilot, before any counted run): nothing of the protocol changed.
- **Amendment 2** (after the counted batch): nothing changed; the stored runs are on Manure, not in the
  repository (artifact `5a7f525f4ba4fef9d4dc63c3561bd457`).
- **Verification.** Before any run the first request of each of the six cells was built and stopped unsent: the
  model and effort, exactly the cell's tools, Pi's default system prompt, the summary as the only history, the
  prompt last, no directory of the run in it. The canary showed, from the tools' recorded answers, each tool
  working in each cell and `recall` reporting a withdrawn Historian as unavailable. Every one of the 120 runs
  has the baseline's first request; the Historian was off in each; each reply came from the model asked for;
  `report.mjs` lists no alarm.

## 8. The runs

| | |
|---|---|
| When | 2026-12-06, 13:56 to 14:02 UTC |
| Runs | 120 of the 150 allowed: canary 6, pilot 18, counted 96; every started run has its record |
| Time | counted: about 2 minutes of wall time with 8 at a time; summed session time 543 s (`claude-fable-5-2`) and 321 s (`gpt-6.2-sol`); a run took 2 to 47 s |
| Tokens, counted runs, as reported | `claude-fable-5-2`: input 396, cache read 1,043,501, cache write 294,046, output 43,947. `gpt-6.2-sol`: input 330,900, cache read 192,768, output 8,448 |
| Tokens, canary and pilot | `claude-fable-5-2`: input 106, cache read 270,619, cache write 88,560, output 13,725. `gpt-6.2-sol`: input 94,716, cache read 92,416, output 3,550 |
| Load of the host | 128 processors, shared: load average 34 to 45 during the counted runs |

## 9. What the canary does not show

- **Whether `recall` helps.** Arm A was at its ceiling on every class, so the canary shows no harm, not a gain;
  the calls a run went down by about a quarter on class N and moved by about one call or less on H and A, in
  both directions.
- **The other sources** (Chronicle, Haystack, Manure, Blabber, the session index), a source that fails or times
  out, a chosen mode or date, an answer that the bound cuts, the Historian's `hybrid`: two local sources that
  both answer fast.
- **A working session**, where `recall` is one tool of thirty beside a shell and files.
- **Margins.** One run a question; 16, 6 and 4 runs behind a line. Line 3 holds for `gpt-6.2-sol` with one answer
  of four that says nothing is recorded: a second such answer would have failed it, and one more run of the same
  questions could give it.
- **Questions that are not ours**: one writer, a language model that is also one of the two subjects; a synthetic
  journal of twelve episodes; an archive of 40 results; the eight questions of class A were answered by both
  models before, in the comparison of models.
- **A model that is told nothing about where the answer may be**: the prompt says that the answer may be in what
  an earlier session recorded or in what a command printed, and to use the recall tools.

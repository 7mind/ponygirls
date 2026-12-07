# Unit E3: a step of the engine's embedding always moves on

Brief of 7 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## The defect, as reported from a trial at real size

The session index's trial embedded 345,130 chunks through the engine's `step` and then never finished: the
worker made steps for ever at a whole processor, each reporting `more: true` and `embedded: 0`, with about
280 chunks left without a vector.

From the code (`nix/pkg/pi-extensions/ponygirls-pi-search/src/semantic/semantic.ts`, `planned`): a step
reads a page of the chunks that have no vector (`vectors.missing(256)` or `missingAfter(position, 256)`).
Where few chunks are missing, that statement scans to the end of the table, which at 345,000 chunks took
longer than the step's budget of 250 ms. The loop then stands at the first chunk whose text is not at hand:
`if (!this.#documents.atHand(chunk) && work.left() <= 0) break pass;`. It breaks with no chunk planned and
the place where it was; the step reports `more: true`; the next step reads the same page at the same cost
and breaks at the same chunk. A step whose one page read outlasts its budget makes no progress and says
there is more, for ever. The same code serves `openSemanticSearch` (the Historian, the context archive) and
`openSemanticWriter`.

## What is fixed

1. **Reproduce first**, as a test that fails on the base for this reason and is committed before the
   change: a controlled clock that passes the whole budget inside the store's page read (the engine's tests
   have a manual clock and scripted parts); a step then reports `more: true` and neither embeds a chunk nor
   moves the pass's place, and a second step does the same. Say in the report what the test printed.
2. **The rule**: a step that has read a page deals with at least one chunk of it, whatever its budget, so
   that a step which reports `more: true` has embedded a chunk, passed over one, or moved the pass's place.
   The budget goes on bounding everything after that first chunk as it does now. Change as little of
   `planned` as that takes; no new setting and no new constant.
3. **Every other outcome of a step is as it was**: with a budget that outlasts the page read, the chunks
   planned, their order, the requests and the reports are the same as on the base (the landed tests pass
   unchanged); a hold, a refusal, a cancelled step and a failing service behave as before.
4. **The README** (the section on `step`) says what the budget bounds, that it need not cover a page read,
   and that a step always moves on; and, as a cost, that a page read of the chunks without a vector scans
   to the end of the store where few are missing (the measured figure of the report above: more than 250 ms
   at 345,000 chunks on a loaded host).

## Amendment of 7 December 2026, 01:16 UTC: the coordinator's rulings on the scope

The unit's agent found, before any review, that the repair of `planned` alone moves the stall one stage on
(once no chunk is missing, the page read spends the budget in every step and the graph never has its turn),
and the first review round asked for the scope to be stated. These rulings are requirements of the unit and
replace points 2 and 3 where they differ.

1. **The rule, as it now reads**: a step that has read a page deals with at least one chunk of it, and the
   graph has its turn in every step that reaches it, with the step's time anew where the step's time is
   spent (`left > 0 ? left : budget.milliseconds`). A step can therefore take its page read, one document,
   and its budget once more for the graph; the budget bounds each part and not their sum. This also holds
   for a step whose page read fitted and whose text source then spent the rest: such a step takes into the
   graph what the base's left for the next step, and may report `more: false` a step earlier than the base.
   Point 3 is to be read with that exception; nothing else of a step's outcome changes.
2. **A budget that is spent before the step's first reading** (a budget of no time at all, as the landed
   test of a spent step has it) reads no page, moves nothing and reports `more: true`, as on the base. That
   is the caller's budget of nothing, not the defect: the landed test stands unchanged, and the README says
   it. With a real clock it needs a budget shorter than the reading of one row.
3. **The graph in memory of `openSemanticSearch`** counts its live keys inside its own turn; where that
   count outlasts the budget it takes nothing in. No change of code in this unit: `src/graph/graph.ts` is
   outside it, and an index of that size uses the file writer, which does not count there. The README's
   limits say it, marked as read from the code and not measured.
4. **The vectors of other spaces** are removed only by a step whose budget outlasts the page read and the
   proof before the removal; such a step reports `more: false`, so nothing spins. No change of code; the
   README's limits say it.
5. **A request that held only a prefix of the planned chunks** makes the next step ask the source again for
   the documents of the unsent chunks. That is the base's behaviour, by where the prefix ends. No change of
   code; one sentence in the README's limits, and a test that the sequence of a slow step, then a fast one,
   with such a prefix ends with every chunk embedded and no document asked for more than twice.

## Tests

- The reproduction of 1, which passes after the change: with the budget spent inside every page read, a
  finite number of steps embeds every chunk that can be embedded and the last one reports `more: false`;
  give the bound on the number of steps as the test asserts it.
- The same for a store whose remaining chunks are all unavailable (their text cannot be read back): the pass
  ends and reports `more: false`, and does not ask the source for a text twice in a step.
- Through `openSemanticWriter` as through `openSemanticSearch`: one test each.
- Each test fails without the change; say how you know.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/`. Not yours: any consumer.
- The base of the unit is named in your task message.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push. No session of Pi in the
  owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-pi-search`, `ponygirls-historian`, `ponygirls-context-archive`, `ponygirls-session-index`,
  `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 200 words)

The head commit; what the reproduction printed on the base; the lines of `planned` as they now read; the
bound on the number of steps that the test asserts; the checks with exit codes and the case count; what you
did not verify.

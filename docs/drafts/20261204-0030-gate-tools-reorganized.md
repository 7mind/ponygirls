# Reorganizing the gate tools: what was adopted and what was not (2026-12-04)

Follow-up to `20261203-1430-tool-definition-size.md`. The question (owner decision Q369): can `spawn_agent`,
`send_message` and `manage_gate`, which stayed at main's text in the review, cost less if they are reorganized
instead of reworded? Two steps were compared live with main, under a rule written down before each run
(`scripts/tool-definition-pilot/README.md`, amendments 11 and 12).

## Outcome

| Step | Result | Effect |
|---|---|---|
| B: `manage_gate` is declared from a session's first gated or reviewed run on | **adopted** | 1,116 tokens fewer per request until then (as the API counts the definition) |
| C: a simpler shape of a gate or a review | **not adopted**; a gate is main's shape | none |

The three declarations that carry a gate are 4,880 tokens (characters / 2.7). With step B a session starts with
3,853 and has 4,880 from its first gated run on. In the saved governing sessions since 2026-11-20 `manage_gate`
would have been undeclared in 50% of 67,897 requests: 48% are in sessions that never gate, 2% come before the first
gate of the seven sessions that do.

## Step B

`manage_gate` is registered and not declared. The `spawn_agent` or `send_message` call that starts a gated or
reviewed run declares it once it is accepted, and so does opening a session whose store holds such a run. Nothing
withdraws it.

The deciding run: main's declarations twice, step B, and step B with the chosen shape; six models; sixteen
scenarios, two of them of two turns, in which the runner answers a spawn and the user then asks for a gate action;
36 sessions per scenario, arm and model (13,824 sessions). A reading fails when a one-sided exact test puts the
candidate on the worse side with probability below 0.01, and counts only if it fails again when run a second time.
None of step B's 204 readings fails.

| Model | Main, run twice | Step B |
|---|---|---|
| `claude-fable-5-2` | 576 and 576 | 576 |
| `claude-sonnet-5-5` | 552 and 550 | 562 |
| `claude-haiku-5-5` | 506 and 497 | 493 |
| the OpenAI-compatible model | 436 and 438 | 432 |
| `gpt-6.2-sol` | 572 and 572 | 568 |
| `gpt-6-luna` | 367 and 358 | 376 |

Good sessions of 576.

What step B costs, read afterwards and not part of the rule:

- **A provider that is sent the tools as one list before the conversation** (the OpenAI-compatible API) reads the
  conversation uncached once, in the request that first carries the added tool: 3,174 and 5,489 tokens in two test
  sessions; in real use the conversation up to the first gate. Through the Anthropic gateway and through Codex the
  cached prefix is kept. For the first kind of provider the step can cost more money than it saves; it saves
  context on all three.
- **The two weakest models send a gate again more often** when they are asked to have a candidate reviewed again
  under the run's own gate: `claude-haiku-5-5` in 4 of 36 sessions against 1 of 72, the OpenAI-compatible model in
  4 of 36 against 4 of 72. The tool accepts such a call and uses the specification written again.
- In the pilot the runner declares the tool, because no agent is started there. That the extension does it is
  shown by its tests, one of them a real pi session whose second request declares the tool.

## Step C

Four shapes were written. Each keeps main's descriptions where they still apply.

| Shape | Tokens of the three declarations | What happened |
|---|---|---|
| main's: one `model` or a list of `reviewers`, thinking level beside the model | 4,880 | |
| a list only, reviewer `{model: {provider, id, thinkingLevel}}` | 4,505 | `claude-haiku-5-5`: 38 of 60 good gates against 50, invalid JSON in 8 of 84 sessions against 1 |
| a list only, reviewer `{provider, id, thinkingLevel}` | 4,376 | the same model took `id` for a name of the reviewer; 23 of 60 against 40 |
| a list only, reviewer `{provider, model, thinkingLevel}` | 4,422 | `claude-haiku-5-5`: 36 of 60 against 50 |
| one reviewer as `provider`, `model`, `thinkingLevel` of the gate itself, a panel as a list | 4,647 | no model flagged it in development; in the deciding run `gpt-6-luna` started a gated writer as asked in 19 of 36 sessions against 67 of 72, and in 18 against 70 when run again |

Two mechanisms showed in the stored calls. With a list of reviewers only, one reviewer (240 of 297 saved gates name
one) sits deeper in the arguments, and the smallest Claude model then closes its brackets wrongly more often. With
the reviewer's fields beside the rubric, the small GPT model passes a `review` beside the `gate`, with the same
reviewer, in a third of its sessions.

For the other four models every shape was no worse than main's in every batch. The rule is the owner's: adopt only
if no model calls worse.

## Corrections to what Q369 said

- Step C's saving was put at 615 tokens; the shapes save 233 to 504. The 615 assumed shorter descriptions as well.
- Six scenarios were said to write a specification; four did, and one was added.
- Step C was said to remove a likely cause of refused gates. With main's text the model in question leaves a
  reviewer without a thinking level in 8 of the 493 sessions of these runs in which it wrote a specification, so
  there was little to remove.

## What is where

- Code: `nix/pkg/pi-extensions/ponygirls-subagents` (`index.ts`, `src/gate.ts`; tests `tests/index.test.ts`,
  `tests/gate-lifecycle.test.ts`, `tests/gate-controls-sdk.test.ts`). What the shapes showed is written at the
  schema in `src/tools.ts` and in the extension's README.
- Pilot: `scripts/tool-definition-pilot` (amendments 11 and 12, `decide-gate.mjs`, the four shapes as
  `arms/gate-*.patch`, 17,658 kept sessions as `results/gate-*`, every reading of the deciding run in
  `results/gate-decide/decision.txt`).

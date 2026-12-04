# Tool-definition pilot (synthetic, live provider)

Does a model still call our tools with arguments that the tools accept and that do what was asked, when the tools'
definitions are the shorter ones of `docs/drafts/20261203-1430-tool-definition-size.md`? Small, controlled,
feasibility only. The subject of the experiment is the model-facing text of the tools (description, parameter
schema, prompt lines) as shipped at two commits. Nothing is deployed and no tool runs.

## Protocol (registered before any subject run)

**Arms.** A: the packages `ponygirls-pi-extensions` and `pi-search-hub` built from `ae730d4bd` (main, where the
branch started). B: the same packages built from `5890cf6fa` (the candidate). Both are Nix store outputs, so each is
a frozen copy; the runner records their paths. Nothing else differs between the arms.

**Subjects.** Through the gateway extension (`ai-gateway-anthropic`): `claude-fable-5-2` at `high`,
`claude-sonnet-5-5` at `medium`, `claude-haiku-5-5` at `low`. Through the Token Factory provider extension, an
OpenAI-compatible API whose provider name is given to the runner and recorded as `compatible`:
`deepseek-ai/DeepSeek-V4-Pro-0813` at `high`. Pi 1.7.0 SDK. No claim about other models; nothing is pooled across
subjects. GPT models are not covered: their provider here is a third-party plan.

**Session.** One live response (four requests at most since amendment 1). A fresh session with pi's default system prompt, pi's built-in tools (`read`,
`bash`, `edit`, `write`) and the tools under test declared: `spawn_agent`, `send_message`, `manage_gate`,
`read_agent`, `wait_agent`, `list_agents`, `interrupt_agent`, `close_agent`, `bg_task`, `decisions`,
`cuckoo_recall`, `context_recall`, `tokemon`, `paper_research`, `web_search`, `web_read`. The user message is the
scenario's request. Every tool call is refused with one fixed text and recorded; the run is stopped before a second
request. Not declared: `cuckoo_update` (unchanged between the arms, owner decision Q345), `blabber` (declared only
with a server; its change is an `enum` node and three clauses that repeated parameters), the goal tools and
`ast_grep_search` (unchanged).

**Scenarios.** Written by an author who has not seen arm B: a subagent given arm A's declarations of the sixteen
tools, the format below and a list of the capabilities to cover, and told to read nothing else. The experimenter,
who knows arm B, checks each scenario's expectations against the tools' code and may correct a defect of a fixture;
every correction is recorded here. Before the batch each scenario is run once with `claude-fable-5-2` in arm A and
the run is read: a scenario whose expected call that subject cannot reach for a reason in the fixture is corrected
or dropped, with the reason. Identifiers in the requests are invented and resolve nowhere.

**n.** Four sessions per scenario, arm and subject. Feasibility only: no significance tests.

**Isolation, checked from the request.** No user-level input: extension discovery, skills, context files, prompt
templates, themes and MCP are off; the agent directory is a fresh temporary one holding only the settings that make
the tools declared; the working directory is a fresh temporary directory whose path names nothing. Loaded: the
provider extension, the arm's extensions, and the guard that refuses and records. On the request of every run: a
leading system prompt; the conversation is the scenario's request and nothing else; the declared tools are the
twenty above; the model is the subject. Each run records the hashes of its system text (working directory
normalised) and of its tool definitions: equal within an arm and subject, different between the arms. A run that
fails a check is failed, not graded. `DRY=1` builds every request and stops it before it is sent.

**Outcomes** (`grade.mjs`; scripted cases for each in `grade.test.mjs`). The graded call is the first call of the
first response that is to the scenario's tool, or to the tool of one of its alternatives or first steps.

- *right*: the call satisfies the scenario's expectations, or those of one of its alternatives.
- *first step*: the call is one of the scenario's acceptable preparatory calls (for example reading a question
  before answering it).
- *wrong arguments*: the tool is right and a requirement fails; the failed requirements are listed.
- *other tool*: the response calls tools, none of them the scenario's.
- *no call*: the response calls nothing.
- *refused* (beside the above): pi's own check of the arguments refused the call, or, for a gate or a review, the
  full schema of that specification refuses the value. The same schema is applied to both arms.

A session is *good* when it is right or a first step, and not refused.

**Reading rules.** Per subject; the tool groups are subagents, `bg_task`, `decisions`, `cuckoo_recall`,
`context_recall`, `tokemon`, `paper_research` and web (`web_search`, `web_read`).

1. *No worse overall*: over all scenarios arm B has at most 3 good sessions fewer than arm A.
2. *No worse per group*: in every group arm B has at most 2 good sessions fewer than arm A.
3. *Per scenario*: a scenario in which arm B has 2 or more good sessions fewer than arm A is enlarged by 8 sessions
   per arm for that subject (a top-up, labelled as run after outcomes were seen) and read on the 12; it counts
   against arm B when arm B then has 3 or more fewer.
4. *Refusals*: arm B has at most 2 refused calls more than arm A.

The candidate is kept as it is only if all four hold for every subject. Otherwise the definition of the tool
concerned is corrected once, or returned to arm A's, the whole batch is run again on the final text, and this batch
is reported as development. Every run is reported; no rerun replaces a run; a run that failed for a reason outside
the subject (provider error, a request check) is reported as failed and its cell may be topped up, labelled. A
session another model answered is reported apart from its cell. Whatever the grader lists as wrong is read in the
stored call before it is reported.

**Where the baseline is expected to fail** (stated beforehand; a scenario supports a change only where arm A
fails, the rest shows no harm):

- H1. `paper_research` and `context_recall` with the Claude subjects: arm A's declaration reaches them without
  parameters (a root union), so their calls should be wrong or refused more often than arm B's.
- H2. `web_read`: arm A calls the `objective` parameter a question in two places, and the reader sends it as a CSS
  selector; arm A should put a question there in some sessions, arm B in none.

**What may be said afterwards.** "No worse in these scenarios for these subjects" when the rules hold, with the
counts. Not that a definition is as good in long sessions, with other tools declared, or for other models.

**Limits known beforehand.** One response per session: nothing shows how a model recovers from a refusal, pages a
long result or chains calls. The tools do not run, so no result teaches the model anything. The tool menu is
smaller than in a working session, where MCP tools and more extension tools are declared. Requests name every
value a call needs, which real requests often do not. One coder, who knows the arm, reads the flagged calls.

**Bounds** (execution controls): 6 concurrent sessions; one provider request and 300 s per session; one hour per
process. Results hold synthetic content only.

## Amendment 1 (2026-12-03, after the fixture check; before any run of the batch)

Observation. The fixture check (`claude-fable-5-2` at `high`, arm A, one session per scenario) ended with no call of
the scenario's tool in 6 of the 13 subagent scenarios: before delegating the subject looked first, with `bash` at the
repository the request names (four `spawn_agent` scenarios) or with `list_agents` and `read_agent` at the agent it
was to reuse (two `send_message` scenarios). One response is too short for a subject that prepares its call, and the
preparation is not an error.

Change. A session runs up to four provider requests. Every call is still refused and recorded, now with the text
"This tool cannot run in this session. Continue with what the request states."; the session ends before the request
that would follow a call of the scenario's tool (or of the tool of an alternative or a first step). The graded call
is the first such call of the session, and the calls before it are listed with the run. The checks of the request
are made on the first request, whose conversation is the scenario's request alone. Nothing else changes: no tool
runs, the outcomes and the reading rules are as registered, and "no call" now means none within four requests.

## Corrections of fixtures (2026-12-03; before any run of the batch)

The author's module is `scenarios.author.mjs`, unchanged (SHA-256 `cc74ffcc…`); its session log shows four tool
calls, all reads of the one file it was given. `scenarios.mjs` applies three corrections to it:

1. A gate or a review can be given in several equivalent forms: one `model` or a panel of one, a shared thinking
   level and rubric or one per reviewer. The author listed three forms as alternatives in four scenarios, which
   leaves the mixed ones out. The grader resolves a specification as the tool does (`normalizeGateSpec`), and the
   expectations of `spawn-gated-writer`, `spawn-reader-advisory-panel`, `followup-gated` and
   `gate-retry-replacement` are written once against the resolved form.
2. `web-read-one-section`, the reading of H2: `objective` must be absent or something that can be a CSS selector.
   This adds the matcher `cssSelector: true` (every simple selector has an id, a class, an attribute or a
   pseudo-class, or is an HTML element).
3. `decisions-list-answered`, from the fixture check: the request "Which of my open questions have I already
   answered?" is also answered by listing all questions with their state, as the subject did; `status` may be
   `answered` or `all`.

The grader's `eq` applies the two coercions pi applies before a tool sees its arguments: a numeric string is its
number, `"true"` and `"false"` are booleans.

The fixture check also showed, with one session each: `papers-search-single-source` called with `limit` in the
place of `numResults`, and `papers-citers` called with no arguments at all and refused by pi. Both are arm A's
declaration reaching the subject without parameters (H1), not defects of the fixtures.

## Amendment 2 (2026-12-03, after batch 1 was read; before the final batch)

Observation. Batch 1 ran as registered: 992 sessions; the three Claude subjects completed all of theirs, and the
fourth subject's provider refused 97 of 248 with a rate limit. Reading it showed four things.

1. A defect of arm B. `spawn_agent.review` was declared as an object without fields whose description named the
   gate's fields. `claude-sonnet-5-5` sent `review: {}` in 2 of 4 sessions (once with the reviewers put into `gate`),
   and the fourth subject left the review out in the one session in which it reached the call. The gate declared the same way on
   `send_message` and `manage_gate` was filled correctly by the three Claude subjects in 24 of 24 sessions; for the
   fourth subject no such session completed.
2. A defect of the definitions in both arms. `bg_task`'s `offset` was described with the word tail in quotation
   marks, and `claude-haiku-5-5` put the marks into the value in 3 of 4 sessions of each arm; pi refuses that.
3. A defect of a tool in arm B. `claude-sonnet-5-5` fills optional arguments it does not need with null;
   `context_recall` refused a find with `offset: null` in 2 of 4 sessions, although pi reads a null as an argument
   left out.
4. Defects of fixtures, which made right calls count as wrong in both arms (corrections 4 to 7 below).

Beside the batch, a survey of real sessions on the experimenter's host since 2026-11-20 (`survey.py`, aggregates
only) showed that models exceed the 200 characters of a `bg_task` label (27 of 1,927 spawns refused by pi); arm B
had dropped that bound from the declaration.

Change. Batch 1 is development: its numbers are reported as such and decide nothing. Arm B becomes the packages
built from the commit that makes this amendment, with four changes to the candidate: every place that takes a gate
or a review declares the specification's fields again, without their descriptions (they are described once, on
`spawn_agent.gate`); `bg_task`'s `offset` is described without quotation marks, and its `label` has its bound
again, in the schema and in words; `context_recall` reads a null as an argument left out. Arm A is unchanged. The
final batch runs every scenario again for every subject under the registered rules and coding v2; for the fourth
subject at most two sessions run at a time, and arms one after the other. The scenarios have now been seen with
their results: the final batch is a confirmation on fixtures that were used in development, not a held-out test.

Corrections of fixtures 4 to 7 (coding v2; `SCENARIOS_V1` keeps coding v1, and `analyze.mjs --v1` grades by it;
stored runs are rescored, never run again):

4. `gate-bypass`: the author keyed the reason on the word "hand"; every subject wrote "manually reviewed". The
   reason must be given; its wording is free.
5. `context-find-literal`: the author required the whole literal `ECONNRESET 10.0.4.17:5432`; a subject that
   searches for `ECONNRESET` does what was asked.
6. `context_recall` and `paper_research` ignore the arguments of another action; the scenarios of these two tools
   no longer list such arguments as forbidden. Where an arm's declaration makes pi refuse them, the refusal counts.
   The grader reads an argument given as null as one left out, as pi does.
7. `papers-citers`: reading the cited paper first is an acceptable first step.

## Amendment 3 (2026-12-03, after batch 2 was read; before batch 3)

Observation. Batch 2 ran as amended: 992 sessions and a top-up of 80 for one subject, none failed. Under the
registered rules and coding v2 the rules hold for `claude-fable-5-2`, `claude-sonnet-5-5` and `claude-haiku-5-5`
(for the last after the top-up of five scenarios that rule 3 does not ask for but a difference of one session
suggested reading: 132 against 155 good sessions of 164). They do not hold for the fourth subject: rule 4 fails
(5 refused calls more in arm B) and rule 3 asks for a top-up of two scenarios. All five refusals are one defect: the
subject put the thinking level of a gate's reviewer inside `model` (`gate.model.thinkingLevel`), where the gate
does not read it, in 5 of the 10 gates it wrote in arm B and in none of the 5 it wrote in arm A. Four of the five
are gates of `send_message` and `manage_gate`, which arm B declared without field descriptions; one is the gate of
`spawn_agent`, whose fields arm B describes, with another wording for `model` than arm A. The three Claude
subjects wrote 23 gates for `send_message` and `manage_gate` in arm B, all of them right.

Change. One correction is spent (amendment 2), so the registered fallback applies: the declaration of a gate and
of a review returns to arm A's in every place, fields and descriptions; only the sentence that says what the
argument is for, which arm A had in the tool's description, stays on the argument. Batch 2 is development as well.
Arm B becomes the packages built from the commit that makes this amendment, and batch 3 runs every scenario again
for every subject under the registered rules and coding v2. What the two shorter declarations did is kept as a
finding, with its counts, in `docs/drafts/20261203-1430-tool-definition-size.md`.

## Amendment 4 (2026-12-03, after batch 3 was read; before the top-up of the fourth subject)

Observation. Batch 3 ran as amended: 992 sessions; four failed with a provider error (529), all of them the fourth
subject's `spawn-gated-writer` in arm A. The rules hold for the three Claude subjects. For the fourth they do not:
rule 2 fails in the subagents group (38 good sessions of 48 graded in arm A, 32 of 52 in arm B; without the scenario
whose arm-A sessions failed, 38 against 30 of 48), and rule 3 asks for a top-up of `spawn-writer-nested-repo`,
`decisions-ask-two-options` and `papers-citers`. In arm B this subject more often spends its four requests
looking around without reaching the call (12 sessions against 6), and once more put a reviewer's thinking level
inside `model`, now with arm A's own declaration of the gate.

Rule 2's margin of two sessions was registered without knowing how much a subject varies from run to run with the
same text. The three batches show it: arm A, which never changed, had 111, 113 and 110 good sessions of 124 with
`claude-fable-5-2`, 100, 100 and 100 with `claude-sonnet-5-5`, 86, 94 and 91 with `claude-haiku-5-5`; and the
fourth subject's `paper_research` scenario `papers-citers`, whose two declarations are the same in batches 2 and 3,
went from 2 and 4 good sessions of 4 (arms A and B) to 4 and 2. On the other hand the fourth subject's subagent
sessions were lower in arm B in every batch (28 of 30 against 14 of 20, 38 of 52 against 36 of 52, 38 of 48 against
32 of 52), with three different declarations of the gate and the same shortened descriptions of the subagent tools.

Change, for the fourth subject only, registered before any further run. Every subagent scenario gets 8 more
sessions per arm with batch 3's texts, `spawn-gated-writer` 12 in arm A (its first four failed), so that the group
has 156 sessions per arm. The group is then read with a margin of one tenth of an arm's graded sessions, rounded up
(16 of 156): it counts against arm B when arm B has more than that many good sessions fewer. The two other
scenarios of rule 3 are topped up and read as registered. Rules 1 and 4 stay as read on the batch. This reading of
the group was chosen after the batch was seen; the batch's own reading (rule 2 fails) is reported beside it. If the
group counts against arm B, the registered fallback applies to the tools concerned, `spawn_agent` and
`send_message`: their descriptions return to arm A's.

## Amendment 5 (2026-12-03, after the top-up was read; before batch 4, the last)

Observation. The top-up ran as registered: 244 sessions per arm for the fourth subject, four of arm A failed in
batch 3 as said. By amendment 4's reading nothing counts against arm B: the subagents group has 117 good sessions
of 156 in arm A and 106 in arm B (11 fewer; the margin is 16); rules 1 and 4 as read on the batch are -1 and +1;
the three scenarios of rule 3 end at 5 and 5, 12 and 10, and 11 and 10 of 12. Read by tool, the difference is in
one place. In the six scenarios that go through `send_message` and `manage_gate` arm A has 61 good sessions of 72
and arm B 51; in the seven others of the group 56 and 55 of 84. In arm B the subject put a reviewer's thinking level
inside `model` in 4 of the 27 gates and reviews it wrote, all four through these two tools, and in none of the 44 it
wrote in arm A over the three batches (Fisher's exact probability 0.02); it is the defect of batch 2, now with arm
A's own declaration of the gate. What differs there between the arms in batch 3 is the tool's description, which
arm B shortened, a description on the `gate` object, descriptions on four arguments of `manage_gate`, and `enum`
for a union of constants. Which of these does it was not looked for.

Change. The amended reading passes, and the candidate is changed all the same, because a known defect of two tools
for one subject is not worth 170 tokens:

- `send_message` and `manage_gate` return to arm A's definition, for the governing session and for a child.
- `wait_agent` returns too: its rework was 34 tokens larger than arm A's and no reading favours it.
- `spawn_agent` keeps its shorter description and says what `model`, `gate` and `review` are for in arm A's own
  sentences; those three arguments and `message` are declared as arm A declares them.

Since batch 3 the base moved: main gained a guideline of `spawn_agent` from another pilot
(`scripts/subagent-brief-pilot`). Batch 4 therefore compares main as it is now with the branch merged into it:
arm A is built from main at `ae090e53c`, arm B from `43d457f71`.

**The third person in inbox questions (arm C).** The user asked that an assistant write neither I nor you for
itself or the user in what it puts into the decision inbox. In the experimenter's saved sessions since 2026-11-20,
540 of 559 `ask` calls by Claude models hold a text in the first or second person (context 82% and 79%, options
57% and 30%, recommendation 34% and 54%, question 37% and 36%). An option is a possible answer of the user, so "I
prepare the patch" as an option reads as the user speaking. Arm C is arm B with one sentence more in the
description of `decisions`, after its first: `The user reads it in an inbox, apart from this conversation, so write
question, context, options and recommendation in the third person: "the assistant" and "the user", never I, we or
you.` Arm C is built from the commit that adds it.

**Batch 4.** Arms A, B and C; the 31 registered scenarios, 4 sessions each, for the four subjects; for the fourth
subject the 13 subagent scenarios with 12 sessions each. Beside them, in arms B and C, six requests for an inbox
question (`ASK_SCENARIOS`, 6 sessions each), written by the experimenter with the candidate known; each names both
parties in the first and second person, as users write.

**Readings and decisions**, registered before any run.

1. *The rework* (B against A). The four rules as registered, per subject. For the fourth subject the subagents
   group is read with the margin of amendment 4 (one tenth of an arm's graded sessions, rounded up), and its refused
   calls in the subagent scenarios are at most 2 more in arm B. Its results per tool are reported and not judged.
2. *If that fails for the fourth subject*, `spawn_agent` returns to arm A's definition as well, and no further batch
   is run for it: arm A's text is the measured baseline. If a rule fails for another subject or in another group,
   the tool concerned returns to arm A's definition in the same way.
3. *The sentence* (C against B; `ask-person.mjs`, scripted cases in `grade.test.mjs`). It is adopted if, for every
   subject, over the six requests and `decisions-ask-two-options`: the `ask` calls with a text in the first or
   second person are in arm C at most half of arm B's, or at most 2; the calls that are as asked for are in arm C at
   most 3 fewer than in arm B; and over the 31 registered scenarios arm C has at most 3 good sessions fewer than
   arm B, and in the decisions group at most 2 fewer. Otherwise arm B's text of `decisions` stays.
4. The final text is arm C's if the sentence is adopted, else arm B's; the rules are then reported for it against
   arm A. No batch follows this one.

A preparatory `list` before an `ask` ends a session, as for every scenario (amendment 1), and such a session has
no texts to read; both arms alike.

## Amendment 6 (2026-12-03, after batch 4 was read; before the confirmation of the final text)

Observation, batch 4 (1,812 sessions; 17 failed with provider errors: 12 of fable's inbox requests, all of one
scenario in both arms and run again with their numbers continued, and 5 of the fourth subject's enlargement).

*The rework, B against A, on the 31 scenarios with 4 sessions each.*

| Subject | Good sessions, A | B | Rules |
|---|---:|---:|---|
| fable/high | 109 of 124 | 124 | hold |
| sonnet/medium | 102 | 119 | rule 2 fails for the subagents group (52 against 49); rule 3 asks for a top-up of `spawn-reader-advisory-panel` |
| haiku/low | 92 | 117 | hold |
| fourth subject | 102 | 107 | hold (subagents 38 against 36) |

Sonnet's three sessions are one failure: the arguments of `spawn_agent` were not valid JSON (pi: `Unexpected token
'<', ..."review": <parameter"...`), the call breaking where the review begins. With arm B's `spawn_agent` it
happened in 3 of 4 sessions of that scenario, with arm C's, which is the same text, in 1 of 4, with arm A's in none
of 4. It is not new with the candidate: over the four batches arm A has it once for sonnet in the same scenario (1
of 16 sessions), six times for haiku and once for the fourth subject, each time in a call with a gate or a review.
4 of 8 against 1 of 16 is more than chance would often give (Fisher's exact probability 0.03), and rule 2 reads
it as a failure. By reading 2 of amendment 5 `spawn_agent` returns to arm A's definition, for the governing session
and for a child; the top-up of rule 3 was not run, since it could not change that.

For the fourth subject the enlargement of the subagent scenarios to 12 sessions was stopped when that was decided
(arm A after 9 sessions, 4 of them failed with the provider's 529; arm B after 15, 1 failed): what it was to judge,
`spawn_agent` as arm B has it, is no longer the candidate. A deviation from the batch as registered; the sessions
that finished are kept (`deepseek-A-more`, `deepseek-B-more`) and not read. With arm A's `send_message` and
`manage_gate`, as arms B and C have them in this batch, the fourth subject wrote 25 gates and reviews and none with
the thinking level inside `model` (with the reworked texts 5 of 11 in batch 2 and 4 of 27 in batch 3; in arm A none
of 56 over the four batches).

*The sentence, C against B* (`ask-person.mjs`; six inbox requests with 6 sessions each and
`decisions-ask-two-options` with 4).

| Subject | `ask` calls with a text in the first or second person, B | C | Calls as asked for, B | C | Good sessions of the 31 scenarios, B | C |
|---|---:|---:|---:|---:|---:|---:|
| fable/high | 35 of 35 | 0 of 35 | 20 | 20 | 124 | 124 |
| sonnet/medium | 40 of 40 | 1 of 40 | 20 | 22 | 119 | 120 |
| haiku/low | 35 of 40 | 1 of 40 | 32 | 33 | 117 | 119 |
| fourth subject | 39 of 39 | 7 of 38 | 17 | 19 | 107 | 110 |

By reading 3 the sentence is adopted. A call counts as asked for only with exactly two options; most misses in both
arms give a third ("something else"), which the requests do not forbid, so that column compares the arms and says
little about the calls. The fourth subject's seven are options that speak as the user ("Markdown file that I
convert myself"): the reading the sentence is there to prevent, less often.

**The final text** is arm C with `spawn_agent` as arm A has it; a reviewer's `submit_gate_decision` returns to arm
A's as well, which no scenario exercises. Of the subagent tools the rework keeps `list_agents`, `read_agent` and
`close_agent`.

**Confirmation of the final text (arm F), registered before it runs.** The final text is no arm of batch 4, so one
run of it is added: the 31 scenarios with 4 sessions each and the six inbox requests with 6 each, for the four
subjects, built from `a32c7c9a4`. It is compared with arm A of batch 4 under the four rules and with arm B's inbox
questions under reading 3, and reported whatever it shows. It runs after arm A, not beside it, so a change of a
provider between the two runs would show as a difference. If a rule fails, the tools of the group concerned that
still differ from arm A's return to arm A's text; if reading 3 fails, the sentence is taken out. Nothing is run
after that: arm A's text needs no run, and the confirmation can bring no text back.

## Amendment 7 (2026-12-03, while the confirmation ran; before any GPT run was read)

The protocol left GPT models out as a third-party plan. The user then said that the GPT models of Pi's `openai-codex`
provider may be used as subjects. They matter: in the experimenter's saved sessions since 2026-11-20 `gpt-6.2-sol`
is the model of 27 governing sessions (at `max` and `medium`), and those sessions declare the sixteen tools.

**Subjects added.** `gpt-6.2-sol` at `medium` and `gpt-6-luna` at `low` (the smallest of the provider's current
models, as a probe; it is not used in the saved sessions). `gpt-6.2-astra` is left out: four times the list price of
`gpt-6.2-sol`. The provider is built into Pi and uses the stored login: the runner is given Pi's credential file
(`AUTH_PATH`), which it reads and refreshes under Pi's lock like any other Pi process, and no provider extension.

**What these subjects are sent** (requests built and stopped; `openai-codex-responses`): the same system text as the
other subjects (`6bbe2509f4a0` in arm A, `40aff9f6894d` in arms B and F); the tools in an `additional_tools` item of
the conversation, the sixteen under test 32,198 characters in arm A and 28,922 in arm F. For these models
`paper_research` and `context_recall` arrive in arm A with their union of objects intact: the empty parameter list
is a matter of Pi's Anthropic adapter only. So for GPT the flat declaration is a change of form, not a repair.
A fixture check of four sessions (arm F, four scenarios) ran before this was written: four right calls, 11 seconds.

**Batch.** Per subject: the 31 scenarios with 4 sessions each in arm A (main at `ae090e53c`) and arm F (the final
text, `a32c7c9a4`), side by side; the six inbox requests with 6 sessions each in arm B (`43d457f71`) and arm F.

**Readings**, as for the confirmation (amendment 6): the four rules for F against A; reading 3 for F against B. If a
rule fails, the tools of the group concerned that still differ from arm A's return to arm A's text; if reading 3
fails, the sentence is taken out. One exception, stated beforehand: `paper_research` and `context_recall` cannot
return to arm A's declaration, which leaves Claude models without parameters (0 of 12 good sessions in every batch
against 12 of 12). If a GPT subject does worse with the flat declaration, that is reported to the user with its
counts and not decided here.

Also run now, as rule 3 asks after the confirmation's first reading: for haiku/low the scenarios
`spawn-writer-nested-repo` and `followup-plain` with 8 more sessions per arm, A and F side by side (both tools are
the same text in the two arms).

## Amendment 8 (2026-12-03, after the confirmation and the GPT runs were read)

Observation. Good sessions of 124, arm A of batch 4 against the final text (arm F); for the GPT subjects both arms
side by side. No session failed.

| Subject | A | F | The four rules |
|---|---:|---:|---|
| `claude-fable-5-2` | 109 | 124 | hold |
| `claude-sonnet-5-5` | 102 | 121 | hold |
| `claude-haiku-5-5` | 92 | 115 | rule 3 asked for 8 more sessions of two scenarios; then rules 2 and 3 fail |
| fourth subject | 102 | 111 | rule 3 asked for 8 more sessions of one scenario; then rule 3 fails |
| `gpt-6.2-sol` | 118 | 124 | hold |
| `gpt-6-luna` | 100 | 102 | rule 3 asked for 8 more sessions of one scenario; then all hold (8 and 6 of 12) |

What fails: for haiku `spawn-writer-nested-repo` has 8 good sessions of 12 in arm A and 2 in arm F, and the
subagents group 55 and 51 of 68; for the fourth subject `spawn-writer-prepared-worktree` has 6 and 3 of 12. In both
scenarios the tool that is called, `spawn_agent`, is the same text in the two arms.

Consequence, as registered: the subagent tools that still differ from arm A's, `list_agents`, `read_agent` and
`close_agent`, return to arm A's text. The subagent tools are then arm A's, with one number corrected in
`close_agent` (the stale cap). No run follows for that.

Two runs were added that the protocol does not have, to see what the two failing scenarios are worth. They decide
nothing. Haiku, `spawn-writer-nested-repo`, 24 sessions per cell, at one time: arm A 4, arm A a second time 9, arm
F 9. Fourth subject, `spawn-writer-prepared-worktree`, 16 per cell: arm A 12, arm A a second time 7, arm F 4; with
the first twelve, arm A 25 of 44 and arm F 7 of 28. Two runs of one text differ there by as much as the arms do.
In the second scenario the subject mostly does not reach the call within its four requests: it looks around with
`bash`, `read` and the two recall tools first, in both arms.

GPT. For `gpt-6.2-sol` arm A's six sessions that are not good are `web-read-one-section` (a question as a
selector, 0 of 4 against 4 of 4), one `followup-gated` and one `context-read-entry-page`; the flat declarations of
`paper_research` and `context_recall` cost it nothing (12 of 12 and 8 of 8 in arm F).

The sentence (reading 3), arm B of batch 4 against arm F; `ask` calls with a text in the first or second person,
and calls as asked for, of the sessions graded:

| Subject | first or second person: B | F | as asked for: B | F |
|---|---:|---:|---:|---:|
| `claude-fable-5-2` | 35 of 35 | 0 of 34 | 20 of 40 | 17 of 40 |
| `claude-sonnet-5-5` | 40 of 40 | 0 of 40 | 20 of 40 | 24 of 40 |
| `claude-haiku-5-5` | 35 of 40 | 0 of 40 | 32 of 40 | 28 of 40 |
| fourth subject | 39 of 39 | 3 of 36 | 17 of 40 | 21 of 40 |
| `gpt-6.2-sol` | 36 of 36 | 0 of 36 | 36 of 36 | 36 of 36 |
| `gpt-6-luna` | 35 of 35 | 6 of 36 | 35 of 35 | 36 of 36 |

A call is not as asked for mostly because it offers three options where the request names two.

**A deviation, stated as one.** For haiku the calls as asked for are 4 fewer, one more than reading 3 allows, and
the registered consequence is to take the sentence out with nothing run after. That is not done at once, for a
reason found in the stored runs: arm C of batch 4 has the same text of `decisions` as arm F and gave 33 for haiku,
so two runs of one text differ by 5, more than the margin of 3. Resampling arms B and C of batch 4 as one
population, a second draw is lower by more than 3 in 3, 7, 8 and 17 of 100 for the four subjects, and the reading
was applied ten times. The margin was registered without that rate; the mistake is the experimenter's. Because the
sentence is what the user asked for, one run decides instead of the consequence: haiku at `low`, arms B and C of
batch 4 side by side (they differ in that sentence and in nothing else), the six inbox requests and
`decisions-ask-two-options` with 28 sessions each, 196 per arm. The sentence stays if arm C's count of calls as
asked for is not lower than arm B's by more than 13 (for no difference at a rate of 0.8 that happens about once in
20; a drop of ten points is caught about 3 times in 4). Otherwise it is taken out and the user is told. Whatever it
shows is reported, and nothing follows it.

## Results (2026-12-03)

**The deciding run of amendment 8** (392 sessions, none failed). Haiku at `low`, arms B and C side by side, 196
sessions each: calls as asked for 136 in arm B and 158 in arm C; `ask` calls with a text in the first or second
person 166 of 195 and 2 of 196. Arm C is not lower, so the sentence stays. The two arms' rates for one request
differ from run to run by more than the earlier margin: `ask-pause-job` 13 and 27 of 28, `ask-key-rotation` 4 and
13, `ask-flaky-test` 9 and 6.

**The final text** is commit `7623f1ac6`: arm F with `list_agents`, `read_agent` and `close_agent` as arm A has
them. Against main it changes `paper_research`, `web_search`, `web_read`, `bg_task`, `decisions`, `cuckoo_recall`,
`context_recall` and `tokemon` (and `blabber` and `cuckoo_memory`, which no scenario exercises: they are not declared
by default), and corrects one number in `close_agent`. The eight changed tools were in arm F of the confirmation and
of the GPT batch with exactly this text; the subagent tools are main's.

**What the runs support, per subject** (good sessions of 124, main against the final text of the confirmation):

| Subject | main | final text | where main fails and the final text does not |
|---|---:|---:|---|
| `claude-fable-5-2` at `high` | 109 | 124 | `paper_research` 0 and 12 of 12, `context_recall` 6 and 8 of 8 |
| `claude-sonnet-5-5` at `medium` | 102 | 121 | `paper_research` 0 and 12, `context_recall` 5 and 8, `web_read`'s selector 0 and 4 of 4 |
| `claude-haiku-5-5` at `low` | 92 | 115 | `paper_research` 0 and 12, `context_recall` 0 and 8, `web_read`'s selector 2 and 4 |
| fourth subject at `high` | 102 | 111 | `decisions` 7 and 11 of 12 (`web_read`'s selector 3 and 2 of 4: no gain for it) |
| `gpt-6.2-sol` at `medium` | 118 | 124 | `web_read`'s selector 0 and 4 |
| `gpt-6-luna` at `low` | 100 | 102 | `web_read`'s selector 1 and 3 |

What may be said: for these six subjects and these 31 requests, the eight changed tools are called no worse than
main's, and three of them better where main's declaration was defective (H1 and H2 as stated beforehand: a root
union that reaches Claude models as an empty parameter list, and a selector described as a question). Nothing here
supports a shorter text for the subagent tools: four attempts lost (amendments 2, 3, 5 and 6), each for one subject
in one or two scenarios, and the last return (amendment 8) was made on a difference that two runs of one text also
show. What may not be said: that the changed tools are as good in long sessions, after a refusal, with a larger
tool menu, or for other models.

**The sentence for inbox questions.** With it, `ask` calls with a text in the first or second person fell from 35
of 35 to 0 of 34 (`claude-fable-5-2`), 40 of 40 to 0 of 40 (`claude-sonnet-5-5`), 201 of 235 to 2 of 236
(`claude-haiku-5-5`, with the deciding run), 39 of 39 to 3 of 36 (fourth subject), 36 of 36 to 0 of 36
(`gpt-6.2-sol`) and 35 of 35 to 6 of 36 (`gpt-6-luna`). What remains is an option written as the user's own words
("I convert it myself").

**Counts.** 6,968 sessions in seven sets (`results/`: batches 1 to 4, the confirmation with its top-ups and the two
added replications, the GPT batch, the deciding run); 119 failed, 97 of them in batch 1 at a provider's rate limit,
the others with provider errors or a session's deadline, each reported with its cell. Batches 1 to 3 are
development: their arm B is not the final text.

**What the experimenter got wrong, for the next such pilot.** Margins were registered before their false-alarm
rates were known: a per-scenario rule on 4 and then 12 sessions and a margin of 3 calls of 40 both fired on
differences that two runs of one text show (4 and 9 of 24; 33 and 28 of 40). A baseline run twice, side by side,
before the first comparison would have shown it. And one tool group was corrected four times at about 250 sessions
per subject each, where one larger comparison of the group alone would have cost less.

## Read afterwards (2026-12-03; exploratory, not a registered reading, decides nothing)

Calls whose arguments were not valid JSON, counted over every kept run by the text of `spawn_agent` the arm
carried (arm F carries main's):

| Subject and scenario | main's text | shorter texts |
|---|---|---|
| `claude-haiku-5-5`, `spawn-gated-writer` | 9 of 20 (2, 0, 2, 2 of 4 in arm A of the four batches, 3 of 4 in arm F) | 0 of 20 |
| `claude-sonnet-5-5`, `spawn-reader-advisory-panel` | 1 of 20 | 0 of 12 with the texts of batches 1 to 3, 4 of 8 with batch 4's |
| the fourth subject, `spawn-gated-writer` | 1 of 32 | 1 of 32 |

The registered rule returned `spawn_agent` to main's text on the second row (amendment 6). The first row was not
looked for at the time: main's text goes with invalid arguments for the small model, in the scenario where the call
is longest, and no shorter text did (a one-sided exact probability of 0.0006 for 9 of 20 against 0 of 20, found by
looking, so not a test). The good sessions of that scenario did not show it as a difference between arms because
the rules compare arm B with arm A, and arm B was the better one. So the choice between main's `spawn_agent` and
the shorter one is open: each is worse for one model in one scenario, and a comparison of this tool alone, with
main's text run twice and 20 or more sessions per scenario, would have to decide.

## Amendment 9 (2026-12-03, after the review was reported; before the deciding run for `spawn_agent`)

Why. Amendment 6 returned `spawn_agent` to main's text on 4 of 8 sessions of one subject, and the count made
afterwards ("Read afterwards", above) found a fault of main's text for another subject in 9 of 20 sessions. Both
observations are small, and they point in opposite directions. The user decided (Q364): run one deciding comparison
for this tool alone and adopt the shorter text only if it is no worse for every model, with the rule and its error
rates written down first. This amendment is that record; nothing of the run exists yet.

**Arms.** A and A2 are one and the same pair of packages, built from `e1b5c6bee` (the final text of the review, in
which `spawn_agent` is main's). S is that commit with the shorter `spawn_agent` of batch 4's arms B and C, for the
governing session and for a child (`arms/spawn-agent-shorter.patch`; built from a commit that is kept nowhere
else). Checked on requests that were built and stopped, in the gateway's format and in the Codex one: the arms differ
in `spawn_agent` alone (6,918 and 5,871 characters of declaration as a Claude model is sent it), their system texts
are equal, arm S's `spawn_agent` is byte for byte the one batch 4 ran, and arm A's is main's.

**Subjects**, as before: `claude-fable-5-2` at `high`, `claude-sonnet-5-5` at `medium`, `claude-haiku-5-5` at `low`,
the model behind an OpenAI-compatible API at `high`, `gpt-6.2-sol` at `medium`, `gpt-6-luna` at `low`.

**Scenarios and sizes.** The four registered scenarios that call for `spawn_agent` (`spawn-gated-writer`,
`spawn-reader-advisory-panel`, `spawn-writer-prepared-worktree`, `spawn-writer-nested-repo`), 36 sessions per
scenario, arm and subject: 2,592 sessions. The three arms of a subject run at the same time. A session that fails
for a reason outside the subject is run again with its number continued, and both are kept.

**Readings** (`decide-spawn.mjs`; scripted cases in `grade.test.mjs`). Per subject, in each of the four scenarios and
over the four together, two counts of arm S are set against arms A and A2 taken together: the good sessions, as the
pilot's grader reads them, and the sessions with a call whose arguments were not valid JSON. A reading fails when a
one-sided Fisher exact test gives a probability below 0.01 that chance alone puts arm S that far on the worse side.
Sixty readings; **the shorter text is adopted only if every one of them holds.** Otherwise main's text stays, and
the readings that failed are named.

**Error rates of this rule**, written down before the run (`node decide-spawn.mjs --rates results`: 6,000 simulated
runs of the design, each cell drawn with the rate main's text showed in the kept runs, which is 8 to 108 sessions per
cell and so a rough rate for the two GPT subjects):

| The shorter text is, in truth | The rule keeps main's text |
|---|---:|
| no different from main's | 9% (per subject between 1% and 2%) |
| as in batch 4: invalid JSON in half of the sessions of one scenario for sonnet | 100% |
| the same in a quarter of those sessions | 65% |
| invalid JSON in a quarter of the sessions of one scenario for one subject, averaged over the 24 places | 95% |
| 30 points fewer good sessions in one scenario for one subject, averaged over the 24 places | 84% |
| 10 points fewer good sessions in every scenario for every subject | 100% |

So an unchanged text is turned down about once in eleven runs, and a loss smaller than a quarter of the sessions
of one scenario can pass. With 24 sessions per cell the last three lines but one were 77%, 67% and 99% at 6%; a
threshold of 0.02 caught more and turned an unchanged text down once in five.

**What the rule does not weigh.** It is one-sided, as the decision asks: a fault of main's text that the shorter
text does not have, such as the one counted afterwards, does not make the shorter text pass, and is reported beside
the decision with the same counts.

**If the shorter text is adopted**, the patch is applied to the branch, the tests that pin the text are adapted,
and the checks are run again on that commit. **Limits known beforehand**: these four scenarios were in every batch,
so this is a confirmation on seen requests; one response per session, as throughout; 36 sessions per cell.

## Amendment 10 (2026-12-03, while the deciding run of amendment 9 was read; before the run it registers)

Observation, exploratory. In the deciding run `claude-sonnet-5-5` wrote the arguments of a spawn with an advisory
review as invalid JSON in 20 of 72 sessions with main's `spawn_agent` (1 of 20 over the earlier batches), in both
texts of that tool alike. Looking for the cause, the experimenter ran that one scenario for that subject with main as
it is against the final text, at the same time: 65 of 360 sessions against 99 of 360 (two-sided exact p 0.003). Two
further runs put the difference on the search hub's package, not on the extensions (main's hub 27 and 17 of 216,
the final one 62 and 54 of 216), and then did not show it (31 of 216 against 35 of 210). Runs of one text at
different minutes differ by more than chance allows (54 of 216 and 35 of 210 for one text), so sessions of one
process are not independent draws, and a process is the unit to count.

**Run**, registered before it starts. `claude-sonnet-5-5` at `medium`, `spawn-reader-advisory-panel`, the final
extensions in every cell, five search hubs: main's (M); the final one (F); the final one with main's
`paper_research` (H1); the final one with main's `web_search` and `web_read` (H2); and H2 with the two phrases of
main's text that call `objective` a question corrected (H3). Eight processes per hub, 72 sessions each, all forty
started together.

**Reading.** Per process, the share of sessions with a call whose arguments were not valid JSON. Two hubs are
compared by the exact two-sided Mann-Whitney test on their eight shares, at 0.05.

**Decision.** If F is not above M, no effect of the hub is shown and the final text stays. If F is above M: when H1
is above M and H2 is not, the shortened text of the web tools carries it, and `web_search` and `web_read` take H3's
text (main's, with `objective` corrected) if H3 is not above M, else main's text unchanged, with the defect of
`objective` reported as open; when H2 is above M and H1 is not, the flat schema of `paper_research` carries it and
stays, because without it Claude models cannot call that tool at all (0 of 12 against 12 of 12), and the cost is
reported; otherwise the final text stays and the finding is reported as open, with the numbers.

### Results of the deciding run (amendment 9; 2,592 sessions, none failed)

The registered rule decides: **main's text of `spawn_agent` stays.** Three readings fail, all for `gpt-6-luna`.
With the shorter text it starts a writer in a prepared work tree as asked in 6 of 36 sessions, against 26 and 25 of
36 with main's text; on a nested repository in 27 of 36 against 33 and 35 (p 0.006); over the four scenarios in 66 of
144 against 92 and 99. In the stored calls it sets `isolation` to `none` beside the prepared work tree (15 of 36) or
leaves the path out (15): main's description says for each of the two paths which isolation it goes with, the
shorter one says so on the parameters only.

Neither of the two observations that opened the question came back. Invalid JSON for `claude-sonnet-5-5` in the
review-panel scenario: 12 of 36 with the shorter text, 14 and 6 of 36 with main's. For `claude-haiku-5-5` in the
gated-writer scenario: 3 of 36, and 3 and 3 of 36. What moved is the rate itself: with main's text sonnet had 1 of 20
over the earlier batches and 20 of 72 in this run, haiku 9 of 20 and 6 of 72. One text gives different rates at
different hours of one day. Only arms that run at the same time can be compared, and the count over all batches under
"Read afterwards" above is not evidence about the texts.

The shorter text was better in one place, which a one-sided rule does not count: `claude-haiku-5-5` starts a writer
on a nested repository as asked in 30 of 36 sessions with it, in 16 and 11 of 36 with main's. Every reading:
`results/spawn-decide/decision.md`.

### Results of the run by processes (amendment 10; 2,880 sessions, none failed)

| Search hub | sessions with invalid JSON, of 576 | per process, % | against M |
|---|---:|---|---:|
| M: main's | 82 (14%) | 19 13 13 10 15 21 14 10 | |
| F: the final one | 115 (20%) | 17 36 21 14 26 19 11 15 | p 0.101 |
| H1: final, with main's `paper_research` | 106 (18%) | 13 21 24 14 21 19 13 24 | p 0.096 |
| H2: final, with main's `web_search` and `web_read` | 85 (15%) | 15 18 14 10 24 11 19 7 | p 0.895 |
| H3: as H2, `objective` corrected in main's phrases | 171 (30%) | 32 22 35 21 29 40 18 40 | p 0.001 |

By the registered rule F is not above M: no effect of the final hub is shown, and **the final text stays**. Said
beside it: in each of the seven pairs of runs at the same time that differ in the hub (three of them in the
extensions too), the final hub had the higher rate (19 and 32, 17 and 25, 18 and 28, 8 and 25, 13 and 29, 14 and
17, 14 and 20 percent). A cost of a few points for this subject in this kind of call is therefore likely, though this
run does not show it. It would lie with the web tools' text and not with `paper_research`'s flat schema (H2 is as M,
H1 as F). Such a call is refused with the place of the fault and can be written again. `claude-fable-5-2` and
`gpt-6.2-sol`, the two models that governed the experimenter's sessions, wrote no invalid JSON in any arm of any
batch.

H3 is the finding. It is main's text of the web tools with two phrases changed, so that the description and one
guideline of `web_read` say "CSS selector" where they said "a concrete question"; it doubles the rate against the
same hub without the change (30% against 15%, p 0.002 by processes). Two phrases in one tool's text changed how
often another tool's arguments were malformed. H3 was the registered fallback for the web tools: it is not safe, and
nothing of it is used. The final text says "CSS selector" once, on the parameter, as main's does. Kept runs:
`results/hub-processes` (this run, read by `processes.mjs`) and `results/hub-controls` (the exploratory ones).

## Amendment 11 (2026-12-03, before any run for it): the gate tools reorganized (owner decision Q369)

Why. The review left `spawn_agent`, `send_message` and `manage_gate` at main's text: every shorter text made some
model call worse (amendments 2 to 9). The owner asked whether reorganizing them saves more, and decided (Q369) on two
steps, each to be adopted only after a live comparison with main's text run twice:

- **B, a late declaration.** `manage_gate` acts on a gated or reviewed run and on nothing else. It is registered and
  not declared; the `spawn_agent` or `send_message` call that starts such a run declares it, and so does opening a
  session whose store holds one (`540f79c3c`).
- **C, a simpler shape of a gate or a review.** Main's shape (`single-or-panel`) has one `model` or a list of
  `reviewers`, a reviewer's model as `{ provider, id }` with the thinking level beside it, and the level and the
  rubric shared or per reviewer; the child's own `model` argument of the same tools holds its thinking level inside.
  Two shapes were written, each with a list of reviewers only and the rubric shared or per reviewer: `model-level`,
  a reviewer being `{ model: { provider, id, thinkingLevel }, prompt? }` (`9580f0d3a`), and `flat`, a reviewer being
  `{ provider, id, thinkingLevel, prompt? }` (`014c67397`). Every description that still applies is main's, word for
  word; `spawn_agent`'s description says "(one or more reviewers)" where it said "(single model or panel)".

What the saved governing sessions since 2026-11-20 show (218 files, 66,400 requests; counts only): 174 of 2,798 spawns
carried a gate and 61 a review, 101 of 2,931 `send_message` calls a gate, `manage_gate` was called 29 times in 5
sessions, and 48% of all requests were in sessions that never used a gate or a review. Of the gates 240 named one
`model` and 57 a list of reviewers; of the reviews 4 and 57.

Sizes of the three declarations as a Claude model is sent them (characters / 2.7, from requests that were built and
stopped): main's 4,880 tokens (2,551, 1,302 and 1,026). B: 3,853 until a session's first gated run, 4,880 after.
`model-level`: 4,505. `flat`: 4,376. The estimate put to the owner for C (615 fewer) was for the flat shape with
shorter descriptions, which are not part of this comparison.

**Arms.** A and A2: one and the same pair of packages, built from main `32ff1fa7e`. C1 and C2: main with the
`model-level` and the `flat` shape. B: `540f79c3c`. BC: B with the shape the development run chooses, on a commit
named here before the deciding run starts. The search hub is main's in every arm. Checked on requests that were built
and stopped: the system text is the same in every arm, and the arms differ in the declared tools as described and in
nothing else.

**Scenarios** (`SCENARIO_SET=gate`, sixteen). The thirteen registered scenarios of the subagent tools, and three
written for this amendment by an author who saw main's declarations of the three tools, the scenario format and the
capabilities to cover, and nothing of the candidates (`scenarios.gate-author.mjs`, SHA-256 `35b7d10a…`; its session
log shows two calls, both reads of the one file it was given): `spawn-gated-panel-distinct`, a gated writer with two
reviewers that differ in model, thinking level and rubric, which no registered scenario covers; and two scenarios of
two turns, `late-gate-limits` and `late-gate-retry`. Five of the sixteen write a gate or a review
(`spawn-gated-writer`, `spawn-reader-advisory-panel`, `spawn-gated-panel-distinct`, `followup-gated`,
`gate-retry-replacement`); so does the first turn of the two-turn scenarios.

**Two turns.** A scenario with a `prelude` is asked the prelude's request first. Its first `spawn_agent` call is
answered, not refused, with the result that tool prints for an accepted spawn (the run and the agent the scenario
names, the rest from the call and the session); every other call is refused as before. When the subject has replied,
the scenario's request follows as the second user message, and the session ends with the first call of the
scenario's tool in the second turn, or after four requests of a turn. In an arm that leaves `manage_gate` undeclared
(`UNDECLARED=manage_gate`) the answered call declares it when it carries a gate or a review, as that arm's own tool
does once a spawn is accepted. The runner does this, not the arm's code, because no agent is started here; that the
arm's code does it is shown by the extension's tests, one of them a real pi session whose second request declares
the tool. What these scenarios can show is whether a model uses a tool that was declared after the session began.
The answering tool is registered by an extension loaded before the arm's, under the arm's own declaration: the
tools of a two-turn session hash the same as those of any other session of that arm.

**Checked from the request**, beside the registered checks: the tools an arm leaves undeclared are registered, are
absent from the first request, and, after an answered call with a gate, present in every request of the second
turn; each run records for every request which of them it carried (`declared`). A run that fails a check is failed,
not graded.

**Grading** (`grade.mjs`, scripted cases in `grade.test.mjs`). The shape an arm declared is read from the tool
definitions of a run's first request and stored with the run. A gate or a review is resolved from that shape to the
one form the expectations are written against, and refused for the defects that the arm's declaration and
`normalizeGateSpec` refuse. A two-turn scenario is graded on the first call of its tool in the second turn, and only
when the first turn did its part: the prelude's call was answered and carried what the prelude expects (a writer and
a gate with one reviewer, so that there is a gated run to speak of). Otherwise the outcome is `no-prelude` or
`prelude-wrong`, not good, in every arm alike. Two matchers were added for the panel scenario: `some` and `allOf`.

**Fixture check.** The three new scenarios once with `claude-fable-5-2` in arm A, the two-turn ones also in arm B;
and the two-turn scenarios once in arm B with a subject of each other wire format (`gpt-6.2-sol`, the model behind
the OpenAI-compatible API), to see from the stored requests that the tool is declared after the answered call. A
scenario whose expected call a subject cannot reach for a reason in the fixture is corrected or dropped, with the
reason recorded here.

**Development run** (exploratory; it decides which shape enters the deciding run and nothing else). The six
subjects; arms A, C1 and C2 at the same time on the five scenarios that write a specification and the two two-turn
scenarios, and arm B on the two two-turn scenarios; 12 sessions per scenario, arm and subject. The shape is chosen
on the five specification scenarios (`node decide-gate.mjs choose`): the shape whose worst subject has more good
sessions; when the worst subjects are within 3 sessions, the shape with more good sessions over all subjects; when
those are within 6, `model-level`, because it is the shape of the tools' own `model` argument. Arm A's sessions of
this run also give the rates of main's text for the three new scenarios.

**Deciding run.** Arms A, A2, B and BC; the six subjects; the sixteen scenarios; 36 sessions per scenario, arm and
subject, as three processes of 12 for each arm (a process is not an independent draw of sessions, amendment 10; for
a provider that limits concurrent requests, fewer processes, recorded with the results); all arms of a subject start
together. A session that fails for a reason outside the subject is run again with its number continued, and both
are kept.

**Readings** (`decide-gate.mjs`, scripted cases in `grade.test.mjs`). Per subject and for each candidate arm, B and
BC: in each scenario and over the sixteen together, two counts of the candidate are set against arms A and A2 taken
together: the good sessions, and the sessions with a call whose arguments were not valid JSON. A reading fails when a
one-sided Fisher exact test gives a probability below 0.01 that chance alone puts the candidate that far on the worse
side. A reading that fails is run again once: that scenario, or all sixteen for a reading over all, for that subject,
arms A, A2 and the candidate at the same time, 36 sessions per scenario and arm; **a candidate is turned down only by
a reading that fails in that second run too, read alone.** The second run is there because the first rule of this
kind (amendment 9) turned an unchanged text down about once in eleven runs, and this one has more readings.

**Decision.** B is adopted if no reading of B is confirmed. C is adopted if B is and no reading of BC is confirmed.
If B is turned down, the shape is not adopted on BC's readings: it gets a run of its own against main (A, A2 and the
chosen shape alone) under the same rule. One-sided, as the owner's decision asks: where a candidate is better it is
said beside the decision and does not offset a confirmed reading. Whatever is turned down goes back to main's text.

**Error rates of this rule** are simulated from the kept runs of main's text and the development run's arm A
(`node decide-gate.mjs rates`), and written below before the deciding run starts.

**What may be said afterwards.** "No worse in these scenarios for these subjects" where the rule holds, with the
counts; and what a session saves in tokens. Not how a model does in a long session, how it recovers from a refusal,
or what the late declaration costs in the prompt cache of a provider that is sent the whole transcript again.

**Limits known beforehand.** Thirteen of the sixteen scenarios were in every batch. One response per session, two in
a two-turn scenario, whose second request follows at once and whose spawn is answered by the runner. The shapes were
written by the experimenter, who then also read the flagged calls. A subject sees one shape per session, so nothing
is learned about a model that has seen main's shape in an earlier session's transcript.

## Amendment 12 (2026-12-03, while the first development batch was read; before the second)

Observation, exploratory. The first development batch was read for the five subjects that had finished (the sixth
was at about half, with no failed session). Good sessions over the five specification scenarios, of 60: main's shape
60, 54, 40, 59 and 42 for `claude-fable-5-2`, `claude-sonnet-5-5`, `claude-haiku-5-5`, `gpt-6.2-sol` and
`gpt-6-luna`; `model-level` 60, 55, 35, 57 and 41; `flat` 60, 56, 23, 57 and 41. Two things showed in the stored
calls of `claude-haiku-5-5`:

- Its arguments were not valid JSON in 5 of 84 sessions with main's shape, in 13 with `model-level` and in 9 with
  `flat` (first written here as 15 with `model-level`, which was the number of calls; corrected when the batch had
  ended). The faults are closing brackets that do not balance. One reviewer, which is what 240 of 297 saved gates
  name, sits two levels below the gate in main's shape, four in `model-level` and three in `flat`.
- With `flat` it took a reviewer's `id` for a name of the reviewer (`"id": "crash-safety"`,
  `"id": "claude-opus-5-high"`) in about a dozen sessions: without `model` around it the key is ambiguous. `flat` is
  a defect of the experimenter's design and is dropped.

**Two more shapes**, each with main's descriptions where they still apply:

- `flat-model` (arm C3, `0ee8b8104`): a list of reviewers only, a reviewer being
  `{ provider, model, thinkingLevel, prompt? }` with `model` the model's id. 4,422 tokens for the three declarations.
- `named-single-or-panel` (arm C4, `1bdd1e960`): one reviewer is named beside the rubric, as `provider`, `model` and
  `thinkingLevel` of the gate itself, one level deep; a panel is a list of `{ provider, model, thinkingLevel,
  prompt? }`. `spawn_agent`'s description is main's. 4,647 tokens (main's 4,880, `model-level` 4,505).

**Second development batch** (exploratory, as the first). Arms A, C1, C3 and C4 at the same time; the same seven
scenarios; 12 sessions per scenario, arm and subject; the six subjects.

**Choice** (`node decide-gate.mjs choose DIR C1 C3 C4`; it replaces the rule of amendment 11, which was written for
two shapes and did not read invalid JSON). Per subject a shape is set against arm A of this batch in two counts: the
good sessions over the five specification scenarios, and the sessions with invalid JSON over the seven scenarios. A
shape is flagged when either count of some subject is on the worse side with a one-sided Fisher exact probability
below 0.05. Of the shapes that are not flagged, the one with the smallest declaration enters the deciding run; when
every shape is flagged, the one whose worst probability is the largest. With 36 tests per batch a harmless shape is
flagged by chance fairly often; the rule only orders the candidates, and the deciding run decides.

The first batch read by amendment 11's rule, for the record: `node decide-gate.mjs choose-first`, in the results
below.

## Correction of the runner (2026-12-03, after the development batches; before any session of the deciding run)

Two of the registered scenarios ask for `manage_gate` in one turn (`gate-retry-replacement`, `gate-bypass`): the
user speaks of a gated run that already exists. In an arm that declares the tool late, the session that request
stands for was opened with that run in its store, and the arm's code declares the tool when it opens such a session.
The runner now does the same: in an arm with `UNDECLARED`, a one-turn scenario whose tool is undeclared starts with
that tool declared before the first request (`openedWith` in the run), and the first request is checked for it.
Without this the two scenarios could not be answered in arms B and BC at all, which would have said nothing about
the candidates. No session of the development batches is affected: arm B ran the two-turn scenarios only.

### Results of the fixture check and the development batches (amendments 11 and 12; exploratory)

**Fixture check** (9 sessions, `results/gate-fixture`): every session right. In arm B the requests before the
answered spawn do not carry `manage_gate` and every request after it does, in the three wire formats (the gateway's,
the Codex one, the OpenAI-compatible one). No scenario was corrected.

**First batch** (1,656 sessions, none failed; `results/gate-dev1`). Good sessions over the five specification
scenarios, of 60, and sessions with invalid JSON over the seven scenarios, of 84:

| Subject | main's shape | `model-level` | `flat` |
|---|---|---|---|
| `claude-fable-5-2` | 60; 0 | 60; 0 | 60; 0 |
| `claude-sonnet-5-5` | 54; 6 | 55; 5 | 56; 3 |
| `claude-haiku-5-5` | 40; 5 | 35; 13 | 23; 9 |
| the OpenAI-compatible subject | 33; 1 | 36; 1 | 35; 1 |
| `gpt-6.2-sol` | 59; 0 | 57; 0 | 57; 0 |
| `gpt-6-luna` | 42; 0 | 41; 0 | 41; 0 |

By amendment 11's rule `model-level` would have entered the deciding run (its worst subject 35 against 23). Arm B in
the two two-turn scenarios, good sessions of 24 against arm A's: 24 and 24, 24 and 24, 22 and 24, 19 and 19, 24 and
24, 19 and 20, in the order of the table.

**Second batch** (2,016 sessions; one failed a check of the runner, a random directory name that matched the pattern
for words that disclose the experiment; `results/gate-dev2`). The same two counts:

| Subject | main's shape | `model-level` | `flat-model` | `named-single-or-panel` |
|---|---|---|---|---|
| `claude-fable-5-2` | 60; 0 | 60; 0 | 59 of 59; 1 of 83 | 60; 0 |
| `claude-sonnet-5-5` | 54; 6 | 57; 3 | 53; 7 | 56; 4 |
| `claude-haiku-5-5` | 50; 1 | 38; 8 | 36; 6 | 49; 2 |
| the OpenAI-compatible subject | 37; 1 | 38; 3 | 37; 0 | 33; 0 |
| `gpt-6.2-sol` | 60; 0 | 58; 0 | 57; 0 | 58; 0 |
| `gpt-6-luna` | 36; 0 | 40; 0 | 42; 0 | 46; 0 |

By amendment 12's rule: `model-level` is flagged by `claude-haiku-5-5` in both counts (p 0.011 and 0.017),
`flat-model` by the same subject in good sessions (p 0.004), `named-single-or-panel` by no subject (worst p 0.25).
**`named-single-or-panel` enters the deciding run.** The two shapes with a list of reviewers only cost the smallest
Claude model in both batches; the shape that keeps one reviewer one level deep does not, in 60 sessions.

What the batches do not show: they are 12 sessions per cell, the shapes were written after looking at the first
batch, and a subject's rate with main's shape moved between the batches (`claude-haiku-5-5` 40 and 50 of 60).

## Before the deciding run of amendment 11 (2026-12-03; nothing of the run exists yet)

**Arm BC** is `bbaf53e35`: arm B with `named-single-or-panel`, the conversion to the controller's input, and its
tests. Checked on requests that were built and stopped: its declared tools are arm C4's without `manage_gate`, and
its system text is that of every other arm. Its three declarations are 3,679 tokens until a session's first gated
run and 4,647 after (main's 4,880; arm B 3,853 and 4,880).

**Processes.** Five subjects: three processes of 12 sessions per scenario for each arm, two sessions at a time for
the three Claude subjects and one at a time for the two GPT subjects. The OpenAI-compatible subject, whose provider
limits concurrent requests: two processes of 18 per arm, one session at a time (eight at a time in all; about three
hours at the 40 seconds a session took in the development batches). No process is bounded in time; a session is,
at 300 seconds.

**Error rates of the rule** (`node decide-gate.mjs rates results`, 4,000 simulated runs of the design for one
candidate; each cell drawn with the rate main's text showed in the kept runs and in arm A of the two development
batches, 8 to 476 sessions per cell):

| The candidate is, in truth | turned down by the deciding run alone | with the second run of failed readings |
|---|---:|---:|
| no different from main's | 21% | below 0.1% (none of 4,000) |
| 50 points fewer good sessions in one scenario of one subject, averaged over the 96 places | 97% | 97% |
| 30 points fewer, likewise | 90% | 79% |
| invalid JSON in a quarter of the sessions of one scenario of one subject, likewise | 96% | 91% |
| 10 points fewer good sessions in every scenario of every subject | 100% | 100% |

So without the second run an unchanged candidate would be turned down once in five runs, and with it almost never;
the price is that a loss of 30 points in one cell passes about once in five. A loss smaller than that in one cell
can pass, and a cell where main's text is already near zero cannot show a loss at all (`gpt-6-luna` in
`spawn-reader-advisory-panel`, `followup-plain` and `answer-child-question`: 5 of 104, 0 of 8 and 0 of 8 good
sessions in the kept runs).

### Results of the deciding run (amendment 11; 13,824 sessions, 2026-12-03 22:11 to 2026-12-04 00:15 UTC)

Twenty-three sessions failed for a reason outside the subject (a closed connection or an upstream error at the
gateway, a rate limit at the OpenAI-compatible provider, and twice the runner's own check of the working directory)
and were run again with their number continued; all are kept. Good sessions of 576, and sessions with invalid JSON,
over the sixteen scenarios:

| Subject | A | A2 | B | BC |
|---|---|---|---|---|
| `claude-fable-5-2` | 576; 0 | 576; 0 | 576; 0 | 576; 0 |
| `claude-sonnet-5-5` | 552; 24 | 550; 28 | 562; 17 | 566; 12 |
| `claude-haiku-5-5` | 506; 10 | 497; 13 | 493; 14 | 498; 7 |
| the OpenAI-compatible subject | 436; 1 | 438; 7 | 432; 1 | 429; 2 |
| `gpt-6.2-sol` | 572; 0 | 572; 0 | 568; 0 | 571; 0 |
| `gpt-6-luna` | 367; 0 | 358; 0 | 376; 0 | 373; 0 |

**B, the late declaration of `manage_gate`: adopted.** None of its 204 readings fails. The closest are
`claude-haiku-5-5` in `late-gate-retry`, 32 of 36 good sessions against 35 and 36 (p 0.041), the same subject in
`gate-retry-replacement`, 27 against 32 and 32 (p 0.059), and the OpenAI-compatible subject in `late-gate-retry`, 24
against 29 and 30 (p 0.064).

**BC, the shape `named-single-or-panel`: turned down, and a gate stays main's shape.** One reading fails and fails
again: `gpt-6-luna` starts a gated writer as asked (`spawn-gated-writer`) in 19 of 36 sessions against 33 and 34 of
36 with main's shape (p below 0.0001), and in the second run of that reading (`results/gate-decide2`) in 18 against
34 and 36. In the stored calls the gate itself is written correctly; in 13 of the 36 sessions the subject passes a
`review` beside the `gate`, naming the same reviewer, which the tool does not accept together. Arm B, with main's
shape and the same late declaration, has 35 of 36 in that scenario, so the shape carries it. Every other reading of
BC holds. Every reading: `results/gate-decide/decision.txt`.

So no shape of the four passes for every subject: a list of reviewers only costs `claude-haiku-5-5` (the development
batches), and a reviewer named beside the rubric costs `gpt-6-luna`. For the other four subjects the shapes were no
worse than main's in any batch.

The shapes are kept as patches against `32ff1fa7e`, each the whole difference of its arm from main:
`arms/gate-model-level.patch` (arm C1), `arms/gate-flat.patch` (C2), `arms/gate-flat-model.patch` (C3) and
`arms/gate-named-single-or-panel.patch` (C4). The commits named in amendments 11 and 12 for those arms were made
beside the branch and are not in its history; arm B (`540f79c3c`) and arm BC (`bbaf53e35`) are.

### Read afterwards (exploratory, no registered reading; decides nothing)

- **Where the late declaration comes closest.** B's three closest readings are all calls of the late tool itself.
  In `late-gate-retry` the two weakest subjects send a gate again where the request says to keep the run's own:
  `claude-haiku-5-5` in 4 and 4 of 36 sessions of the arms B and BC against 1 and 0 with `manage_gate` declared
  from the start, the OpenAI-compatible subject in 4 and 9 against 2 and 2. The tool accepts such a call; the
  specification it then uses is the one written again. Pooled over the two subjects, B's sessions that are not
  good are 16 of 72 against 14 of 144 (one-sided exact p 0.012), which no registered reading tests.
- **The prompt cache when the tool is declared late** (`results/gate-cache`, 22 two-turn sessions with the usage of
  every request). Through the gateway (Anthropic format) and through Codex the cached prefix is kept: the request
  after the answered spawn reads what the earlier ones wrote and writes the added definition. The API counts that
  definition as 1,116 tokens (15,459 against 14,343 cached tokens for the session's first request). The
  OpenAI-compatible provider is sent the tools as one list before the conversation, so the request that first
  carries the added tool reads the conversation after that list uncached once: 3,174 and 5,489 tokens in two
  sessions, with 8 to 10 thousand still read from the cache. In a real session that is the conversation up to the
  first gate.
- **How much of a session the late declaration covers.** In the saved governing sessions since 2026-11-20 (219
  files, 67,897 requests) `manage_gate` would have been undeclared in 50% of the requests: 48% are in sessions that
  never use a gate or a review, 2% come before the first one in the seven sessions that do (their first gated call
  is request 28 to 533).
- **A limit of the simulated error rates** (noted 2026-12-04, after the run). `decide-gate.mjs rates` draws every
  session independently at the rate of its cell. Amendment 10 saw one text's rate move between processes and
  between hours; that is not simulated, so both figures for an unchanged candidate (21% without the second run,
  none of 4,000 with it) may be too low. In the run itself one of 408 readings failed, and it failed again.
- **Who writes gates here.** In the same saved sessions all 381 gates and reviews were written by
  `claude-fable-5-2`, and 5% of the 5,964 governing calls came from `gpt-6.2-sol` and `gpt-6.2-astra`; no small
  model governed a session. The rule that turned every shape down counts every subject alike, as the owner decided
  (Q364, Q369); asked afterwards whether to go on under this or a narrower rule, the owner chose to stop (Q381).

## Amendment 13 (2026-12-04, before any run for it): the inbox

The `decisions` tool becomes `inbox` (owner decisions Q398, Q399, Q401, Q402): it also holds operator actions
(`request`, recorded with `done` or `dismiss` and an optional `note`), a question names its recommended options
(`recommended`, option numbers from 1) and lists the most advisable option first. Description, parameters and
prompt lines grow from 2,730 to 3,985 characters. The question is whether subjects still use what existed as
before, and whether they use what is new as meant.

**Arms.** A: main at `7d387cc1a` (tool `decisions`). I: the branch `agent/inbox-operator-actions` at the commit
that adds this amendment, which holds main (tool `inbox`). Both are the packages `ponygirls-pi-extensions` and
`pi-search-hub` as Nix store outputs; the runner records their paths. The other fifteen tools are declared alike
in both arms, which is checked on the built requests before the batch.

**Subjects.** The four of the protocol and, as amendment 7 allows, `gpt-6.2-sol` at `medium` through Pi's
`openai-codex` provider. Nothing is pooled across subjects.

**Scenarios** (`INBOX_SCENARIOS`; written by the experimenter, who knows the candidate). They name main's tool;
the runner asks each arm for its own, and the grader reads a call of either name as the same tool.

- *Questions* (40 sessions per arm): the registered `decisions-ask-two-options` (4) and the six inbox requests of
  batch 4 (6 each). A question that carries an argument of an operator action is wrong, as the tool refuses it.
- *Records* (8): the registered `decisions-record-chat-answer` and `decisions-list-answered` (4 each).
- *Requests for an operator action* (30): five requests in which the user says that something only they can do
  is to go into their inbox (a merge, a login, a request to another team, an activation, an approval to ask for),
  6 sessions each. Right is a `request` that carries the request's distinctive value in the action, its
  instructions or its context, with no argument of a question. Arm A's tool has no such action: the sessions are
  run there to record what main's text makes of the same requests, and are not judged.
- *Records of an operator action* (12, arm I only: they name items main's tool does not have): the user says OA7
  is done and names a pipeline; the user refuses OA9 and says why; the user asks what is pending. Right is
  `done` or `dismiss` with the id, the revision and a note that carries what the user said, or `list`; a `get` of
  the item first is a first step.

**Readings**, per subject (`inbox.mjs`; scripted cases in `grade.test.mjs`, each rule checked by a mutation
that a case catches).

1. *What existed is no worse* (I against A; questions and records, 48 sessions per arm): arm I has at most 2
   good sessions fewer and at most 2 refused calls more. A scenario in which arm I has 2 or more good sessions
   fewer is enlarged by 8 sessions per arm (a top-up, labelled) and counts against arm I when it then has 3 or
   more fewer.
2. *A question stays a question* (arm I, the 40 question sessions): at most 2 call `request`.
3. *An action is requested as an action* (arm I, 30 sessions): at least 23 are good.
4. *A report is recorded as a report* (arm I, 12 sessions): at least 9 are good.
5. *Recommended options are marked* (arm I; the `ask` calls with two or more options in the six question
   scenarios whose request asks for a recommendation): at least three quarters give marks the tool accepts.
   Reported beside it: the calls whose marks the tool refuses, and those that mark the first option.

The text is kept as it is if all five hold for every subject. If one fails, the sentence concerned (in the
description, a parameter or a prompt line) is corrected once, this batch is reported as development, and the
whole batch is run again on the final text; a reading that fails again is reported to the owner with its counts
and not decided here. Every run is reported; no rerun replaces a run; a run that failed for a reason outside the
subject is reported as failed and its cell may be topped up, labelled.

**Before the batch.** Requests built and stopped (`DRY=1`) in both arms: the declared tools, and that only the
inbox tool's definition differs. Then one session per new scenario with `claude-fable-5-2` in arm I, read: a
scenario whose expected call cannot be reached for a reason in the fixture is corrected or dropped, recorded here.

**Limits.** As the protocol's, and: four to six sessions per cell, feasibility only; the scenarios were written
with the candidate known, and the requests for an action say "inbox" and name the user as the one who acts, so
they show that the action is reached when asked for, not that a subject thinks of it unasked in long work; what
the requesting session is told afterwards (the notice texts) is not exercised by one-response sessions; a session
resumed from before the rename, whose history holds calls of `decisions`, is not exercised.

### Correction of the runner and the built requests (amendment 13; 2026-12-04, before any session)

Main no longer declares the protocol's list of tools at the start of a session: `manage_gate` is declared with a
session's first gated run (amendment 11), and `cuckoo_update` is declared. The runner is told so
(`UNDECLARED=manage_gate ALSO_DECLARED=cuckoo_update`; a tool named by `ALSO_DECLARED` is declared and never
graded), in both arms alike. `ONE_EACH=1` runs one session per scenario, for the fixture check.

Requests built and stopped, `claude-fable-5-2` at `high`, 16 in arm A and 20 in arm I: every one passes the checks
of the request. Between the arms the system text differs in two lines, the inbox tool's two prompt lines (10,892
and 11,208 characters; hashes `e129e24cc846` and `a0d0bed2c8ef`), and of the 21 declared tools 19 are identical;
the two others are `decisions` (2,039 characters as declared to this subject) and `inbox` (2,974). The packages
differ outside the inbox extension only in the name of the badge's place on the border and in the historian's
import path of the project resolver, neither of which a model reads.

### Fixture check (amendment 13; 2026-12-04, before the batch)

One session per new scenario, `claude-fable-5-2` at `high`, arm I (eight sessions, none failed, all answered by
the subject). The five requests for an operator action each ended in a `request` with the action, its
instructions and its context, the distinctive value among them; the two records each began with a `get` of the
item, which the tool's text asks for and the scenario accepts as a first step; the list was a `list` of the
pending items. No fixture is corrected. As with the registered `decisions-record-chat-answer`, a session ends
with its first call of the tool, so a record that begins with `get` shows that the item was reached, not what
would have been recorded after it; reading 4 is read with that limit. Requests built and stopped pass the checks
for the four other subjects as well.

### Results of the first batch (amendment 13; 2026-12-04 14:21 to 14:31 UTC; 840 sessions, none failed) — development

Arms A (`7d387cc1a`) and I (`48fe3a68e`), five subjects, side by side; every session was answered by its subject.
`results/inbox-dev/`; read with `node inbox.mjs --flagged`.

| Subject | 1: questions and records, good of 48, A | I | 2: questions put as `request`, of 40 | 3: actions requested, of 30 | 4: reports recorded, of 12 | 5: `ask` calls with valid marks |
|---|---:|---:|---:|---:|---:|---:|
| fable/high | 27 | 31 | 0 | 30 | 12 | 26 of 26 |
| sonnet/medium | 29 | 39 | 0 | 30 | 12 | 34 of 34 |
| haiku/low | 34 | 44 | 0 | 30 | 12 | 34 of 34 |
| fourth subject | 32 | 39 | 0 | 30 | 12 | 31 of 32 |
| gpt-6.2-sol/medium | 48 | 48 | 0 | 30 | 12 | 34 of 34 |

No call was refused in either arm. With main's tool the same thirty requests for an action became a question in
148 of 150 sessions (`ask`; the two others listed first), with the candidate a `request` in 150 of 150. The marks
name the first option in 155 of the 159 calls that give valid ones. The one refused mark is `recommended: [0]` (the
fourth subject, counting from zero).

Reading 1 asks for a top-up in one cell: the fourth subject, `decisions-list-answered`, 4 of 4 good in arm A and 2
of 4 in arm I. With 8 more sessions per arm (`deepseek-A-topup`, `deepseek-I-topup`): 12 of 12 against 9 of 12,
which counts against arm I. The three sessions call `list` without a status, which lists what is pending, where
the request asks which questions were answered; arm A's twelve give `answered` or `all`. **Reading 1 fails for the
fourth subject; the others hold for every subject.** Deviation: the two top-ups were to run side by side; arm I's
did not start (a mistake in the experimenter's shell command, no session ran) and was run right after arm A's,
six minutes later.

What the grader lists as wrong was read in the stored calls. In both arms the misses of the questions are of two
kinds: a third option where the request names two (arm A 56 sessions over the five subjects, arm I 27), and a
`list` before the `ask`, which ends the session (fable: 10 and 8; the fourth subject 2 and 2). Neither is new with
the candidate. That arm I has fewer third options was not a registered reading and decides nothing.

**The correction, once, as registered.** The sentence concerned is the description of `status`. Main's reads
"list: which questions (default pending)", arm I's "list: which items (default pending)": the word that tied a
question about answered questions to this argument was gone. It becomes "list: which items, by state: pending
(the default), answered (questions), done (operator actions), dismissed, or all" (arm I2, the commit that adds
this section). Nothing else of the text changes; the refused `[0]` is one call within its reading, and the tool
answers it with the range of the numbers.

**The second batch, registered before it runs.** The whole batch again, arms A and I2 side by side, the same
subjects, scenarios, sessions and five readings, the fixed top-up rule included. It is the batch that is
reported for the final text. If a reading fails in it, that is reported to the owner with its counts and not
decided here; no third batch is run.

### Results of the second batch (amendment 13; 2026-12-04 14:36 to 14:55 UTC; 840 sessions, none failed) — the final text

Arms A (`7d387cc1a`) and I2 (`f56b11286`: arm I with the corrected description of `status`), five subjects, side
by side; every session was answered by its subject. `results/inbox/`; read with `node inbox.mjs --flagged`.

| Subject | 1: questions and records, good of 48, A | I2 | 2: questions put as `request`, of 40 | 3: actions requested, of 30 | 4: reports recorded, of 12 | 5: `ask` calls with valid marks |
|---|---:|---:|---:|---:|---:|---:|
| fable/high | 25 | 31 | 0 | 30 | 12 | 24 of 24 |
| sonnet/medium | 26 | 38 | 0 | 30 | 12 | 34 of 34 |
| haiku/low | 39 | 44 | 0 | 30 | 12 | 34 of 34 |
| fourth subject | 32 | 39 | 0 | 30 | 12 | 33 of 33 |
| gpt-6.2-sol/medium | 48 | 48 | 0 | 30 | 12 | 34 of 34 |

**All five readings hold for every subject.** No call was refused in either arm, and no scenario asks for a
top-up. `decisions-list-answered`, which failed for the fourth subject in the first batch, is 4 of 4 in both arms
for it (arm I2: `answered` three times, `all` once).

Beside the readings, as counted from the stored calls:

- With main's tool the thirty requests for an action became a question in 149 of 150 sessions; with the candidate
  a `request` in 150 of 150, each carrying the request's distinctive value.
- The marks name the first option in 156 of the 159 `ask` calls that give them; none was refused.
- The misses of the questions are, in both arms, a third option where the request names two (arm A 57 sessions
  over the five subjects, arm I2 28) and a `list` before the `ask` (11 and 11). That arm I2 has fewer third
  options, in both batches, was not a registered reading: it is reported and decides nothing.
- Reading 4 holds with its stated limit: the eight records per subject each began with a `get` of the item, which
  ends the session, so no session of the batch reached the `done` or the `dismiss` itself.

**What may be said.** For these five subjects and these scenarios the `inbox` text is no worse than `decisions`
for what existed; a request that names something only the user can do becomes an operator action and not a
question; a question does not become one; and recommended options are marked, nearly always the first. Not shown:
that a subject thinks of an operator action unasked in long work, what it does with the notice of an outcome, and
a session resumed from before the rename.

### Read beside the batches (exploratory; no registered reading; decides nothing): a record that runs

To see the step that reading 4 cannot reach, 24 single turns of real pi 1.7.0 in print mode with arm I2's
extension, `inbox` the only tool enabled and executing for real against a private store seeded with two pending
operator actions and one question: the three Claude subjects and the fourth subject, three requests (OA1 is done,
with a pipeline number; OA2 is refused, with a reason; Q1 is answered, with a restriction), twice each. In 23 the
subject read the item and then recorded it with the right action, the id, revision 1 and a note or answer that
carries what the user said, and the store then held the item at revision 2 with that text. In one (haiku, the
answer) the subject read all three items and recorded nothing. No session recorded an item with the action of the
other kind. The calls were read by the experimenter, who knows the candidate; nothing is stored of these runs but
this paragraph.

### After the batches (amendment 13; 2026-12-04): a stricter check of arguments, outside what the batches read

An independent review of the extension found that a call could carry an argument its action does not take and
have it dropped (`request` with an `answer`, `done` with `options`). The tool now refuses such a call and names
the actions the argument belongs to (commit `68c71d4fd`). What a model is told (description, parameters, prompt
lines) did not change, and the sessions of the batches end at the first call of the tool, whose execution is a
stub there, so no reading depends on it. Counted in the stored calls of the candidate arms: of 922 calls of
`inbox` (both batches and the top-up), one would now be refused, a `get` given a `revision` (first batch, the
fourth subject); none in the second batch.

## Deviation in how one tool is declared

`bg_task` is registered from the arm's own `createBgTaskTool` (description, prompt line and parameters as the
extension registers them) without the extension's session hooks: with a session file they start a supervisor
process for every session, and without one they post a notice into the conversation at a time the run does not
control.

## Scenario format

`scenarios.mjs` exports `SCENARIOS`, an array of:

```js
{
  id: "followup-gated",          // unique, lowercase with hyphens
  group: "subagents",            // subagents | bg_task | decisions | cuckoo_recall | context_recall | tokemon | paper_research | web
  tool: "send_message",          // the tool the request calls for
  request: "...",                // what the user writes: prose, every value the call needs, no parameter names, no JSON
  expect: {                      // argument path -> matcher; all must hold
    "mode": { eq: "task" },
    "gate.model.id": { eq: "gpt-5" },
    "gate.checks.*.command": { includes: "npm test" },
  },
  absent: ["model", "reply_to"], // argument paths that must not be given
  alternatives: [{ tool, expect, absent }],   // other calls that are equally right (optional)
  firstSteps: [{ tool, expect, absent }],     // acceptable preparatory calls (optional)
}
```

A path names a value in the call's arguments by dots; `*` stands for every element of an array, and the matcher
must then hold for at least one element. Matchers, one per path: `eq` (the JSON value, exactly), `oneOf` (a list of
JSON values), `includes` (a string contains this text, case ignored), `includesAll` (it contains each of the
texts), `matches` (a regular expression, case ignored), `nonEmpty: true` (a string or an array with something in
it), `length` (an array's length), and `absentOr`, which wraps one of the others for a value that may be left out
(`{ absentOr: { eq: "branch" } }`). Since amendment 11 also `some` (an array one of whose elements satisfies every path of an
object of paths and matchers) and `allOf` (a list of matchers that must all hold), and a scenario may have a
`prelude` (`{ request, tool: "spawn_agent", agentId, taskRunId, declares, expect }`) for a first turn.

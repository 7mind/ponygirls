# Tool definitions: what they cost in context, what could be cut, and what could not

Finished 2026-12-03. Branch `agent/tool-definition-size`. Sizes are for this host's configuration and for Claude
models; "main" is `9ff3ffe0d`.

## Outcome

- **Size.** Our declared tools cost 16,328 tokens per request before and 15,067 after (7.7% less); every declared
  tool of a session together 22,754 and 21,431. Eight tools are 4% to 35% smaller.
- **Why not more.** Half of our declared tokens are four tools (`spawn_agent` 2,852, `cuckoo_update` 1,990,
  `send_message` 1,430, `manage_gate` 1,027). Every shorter text of them made at least one of the models it was run
  on call the tool worse in a live comparison, so they are as main has them (for `spawn_agent` a deciding run
  settled it, see below). The first candidate was 22% smaller; the comparisons took two thirds of that back.
- **The eight tools the request named** as over 1,000 tokens: `paper_research` (855), `bg_task` (846) and
  `decisions` (998) are now below; `cuckoo_update` (1,990), `blabber` (1,616), `send_message` (1,430),
  `cuckoo_memory` (1,415) and `manage_gate` (1,027) are not.
- **Three defects**, which matter more than the tokens: two tools reached Claude models without any parameters; one
  parameter was described as a question and sent as a CSS selector; one description gave a stale default.
- **Third person.** What an assistant writes for the Cuckoo record, for checkpoint answers and for the decision
  inbox now names "the assistant" and "the user" (the user's request during this work). Texts with I or you fell
  from about half of the sessions, or nearly all inbox questions, to almost none (measured on six models for inbox
  questions and on five for Cuckoo).
- **With others.** A patch for the corporate Crawl4AI module would save another 1,371 tokens per request; it is a
  proposal and not applied. Chronicle's MCP catalog (about 7,500 tokens when loaded) is handed to the storage-ports
  session with a prompt.

## How size is measured

The estimate of `ponygirls-tools-explorer` (`src/tokens.ts`, calibrated 2026-11-27): the JSON of one declaration
`[{name, description, parameters}]` at 2.7 characters per token, plus the tool's lines in the system prompt at 3.1.
It is a size to compare with, not what a provider bills. GPT models count about half as many tokens for the same
text. The numbers come from pi's own registry of a real session (`./pi-test` with a throwaway `/dump-tools` command),
once for main and once for the branch.

## What changed

| Tool | Declared | Before | After | Change |
|---|---|---:|---:|---:|
| `paper_research` | yes | 1,207 | 855 | -29% |
| `web_search` | yes | 810 | 529 | -35% |
| `tokemon` | yes | 583 | 386 | -34% |
| `web_read` | yes | 580 | 455 | -22% |
| `bg_task` | yes | 1,001 | 846 | -15% |
| `cuckoo_recall` | yes | 808 | 693 | -14% |
| `decisions` | yes | 1,046 | 998 | -5% |
| `context_recall` | yes | 492 | 470 | -4% |
| `cuckoo_update` | yes | 1,956 | 1,990 | +2% |
| `cuckoo_memory` | no | 1,615 | 1,415 | -12% |
| `blabber` | no | 1,716 | 1,616 | -6% |
| **ours, declared** | | **16,328** | **15,067** | **-7.7%** |
| every declared tool of the session | | 22,754 | 21,431 | -5.8% |

Unchanged: the eight subagent tools (6,721 tokens), `ast_grep_search`, the three goal tools, `cuckoo_transfer` and
`cuckoo_search`. `decisions` and `cuckoo_update` each gained the sentence on the third person.

`blabber` and `cuckoo_memory` are not declared by default and were not part of the live comparison below. Their
changes are of the kinds that held for the tools that were compared (an `enum` node for a union of constants, no
schema keywords for bounds the tool checks itself, lists of parameters dropped from the description), and they are
checked by their extensions' tests only.

What the reductions are:

- **One `enum` node instead of a union of constants** (`anyOf: [{type, const}, ...]` is about twice the characters).
- **One flat object instead of a union of objects at the schema root**, each parameter naming the action that takes
  it and the tool checking the fields per action (`paper_research`, `context_recall`).
- **No schema keywords for bounds the tool checks itself** with a message that names the field. One bound stayed:
  `bg_task`'s label of 200 characters, which models exceeded in 27 of 1,927 real calls.
- **A fact said once**, in tools whose call is one flat set of arguments: which action takes which field, defaults
  and limits were in the description and again on the parameters.
- **No advice for a human who configures the tool** (how to edit `search.json`, scheduler tiers, cache intervals,
  where credentials are read from).

## Defects found on the way

1. **`paper_research` and `context_recall` reached Claude models with an empty parameter list.** Both declared a
   union of objects at the schema root; pi's Anthropic adapter keeps only the root's `properties`, because Anthropic
   refuses a root `anyOf`. Seen in the request as built, then in saved sessions (4 of 16 `paper_research` calls by
   Claude models refused by the argument check, three of them with an invented argument name), then in the
   comparison: with main's text three Claude models made the right `paper_research` call in 0 of 36 sessions, with
   the flat schema in 36 of 36. GPT models were sent the union and were not affected.
2. **`web_read.objective`** was called "a concrete question" in the description and in a guideline. The reader sends
   it to Jina as a CSS selector, and a question makes that reader fail (`Unmatched selector: ?`, observed). In saved
   sessions 38 of 40 values could not be a selector. The text now says selector everywhere; the scenario for it
   went from 0 to 4 of 4 for `claude-sonnet-5-5` and `gpt-6.2-sol`.
3. **`close_agent`** named a default cap of 32 open agents; the scheduler's default is 48 since `ae815eb2e`. The
   description now takes the number from the scheduler, and a test that fails on main's text compares both.

Found and corrected in the candidate itself: `context_recall` refused a `find` whose optional arguments a model had
filled with null; it reads a null as an argument left out.

## What was tried and did not hold

Each row is one attempt at a shorter text, the observation that counted against it, and the consequence the
protocol had registered beforehand. Details and counts: `scripts/tool-definition-pilot/README.md`, amendments 2 to
8, and `scripts/cuckoo-record-pilot/README.md`, batch 3.

| Shorter text | What happened | Consequence |
|---|---|---|
| The gate's fields declared once, on `spawn_agent.gate`; `review` and the gates of `send_message` and `manage_gate` as open objects that name that declaration | `claude-sonnet-5-5` sent `review: {}` in 2 of 4 sessions; another model left the review out | fields declared in every place again |
| The gate's fields in every place, without their descriptions on `send_message` and `manage_gate` | one model put a reviewer's thinking level inside `model`, which the gate refuses, in 5 of 11 gates (0 of 56 with main's text over four batches); the three Claude models were right in 23 of 23 | descriptions back |
| Main's gate declaration with shorter tool descriptions and the sentence on the gate moved onto the argument | the same misplacement in 4 of 27 gates, all through `send_message` and `manage_gate` | both tools as main has them |
| A shorter `spawn_agent` (about 2,470 instead of 2,850 tokens) | `claude-sonnet-5-5` wrote the arguments of a call with a review as invalid JSON in 4 of 8 sessions, 0 of 4 with main's text | `spawn_agent` as main has it; see the note below the table |
| Shorter `list_agents`, `read_agent`, `close_agent` (176 tokens together) | two delegation scenarios came out lower for two models; runs added afterwards showed that two runs of main's own text differ as much (4 and 9 of 24) | returned all the same, as registered; no fault of theirs is shown |
| `cuckoo_update`'s description without what its guidelines also say (245 instead of 567 tokens) | `claude-sonnet-5-5` kept the record right in 44 of 96 sessions against 65 | not adopted |
| The same description without what its parameters also say (396 tokens) | passed the reading agreed with the user, but in one scenario `claude-sonnet-5-5` entered the deliverable it starts with in 39 of 60 sessions against 54 | not adopted |

**`spawn_agent`, decided by a run of its own** (the user's decision Q364; amendment 9 of the pilot: main's text
twice and the last shorter text, four scenarios, 36 sessions each, six models, 2,592 sessions, a rule written down
with its error rates before the run). Main's text stays: with the shorter one `gpt-6-luna` started a writer in a
prepared work tree as asked in 6 of 36 sessions against 26 and 25, because it set `isolation` to `none` or left the
path out. Neither of the two observations that had opened the question came back: invalid JSON was as frequent
with either text (sonnet 12 of 36 against 14 and 6; haiku 3 of 36 against 3 and 3). What had moved was the rate
itself, with one text, between the hours of a day (sonnet 1 of 20 earlier and 20 of 72 in this run; haiku 9 of 20 and
6 of 72). The shorter text was better in one place: `claude-haiku-5-5` on a nested repository, 30 of 36 against 16
and 11.

**A phrase in one tool changed how another tool is called.** Looking into that moving rate, sonnet's review-panel
scenario was run with five variants of the search hub, eight processes of 72 sessions each at the same time
(amendment 10). The final hub against main's: 20% against 14% of sessions with invalid JSON in the `spawn_agent`
call, not beyond chance by the registered test (p 0.10), though the final hub was the higher one in all seven pairs
that ran together; the difference, if real, comes with the web tools' text, not with `paper_research`'s schema. The
clear result is another: main's web text with two phrases changed to say "CSS selector" doubled that rate (30%
against 15%, p 0.002). That variant was the planned fallback and is not used. The final text stays, by the rule
written before the run.

What this suggests, as a hypothesis from one piece of work: repetition is not idle where an argument is a nested
object, where the call is long, or where the text decides whether and when the model calls the tool at all. The
tools that could be shortened are the ones a user's request drives directly and whose arguments are flat.

## The third person in Cuckoo and in the decision inbox

The user asked that an assistant write neither I nor you for itself or the user in what a person reads apart from
the conversation. In saved sessions since 2026-11-20, Claude models wrote the first or second person in 94% of 270
checkpoint answers and in 540 of 559 inbox questions; an option such as "I prepare the patch" reads as the user's
own words.

- **Cuckoo**: one sentence as the second of `cuckoo_update`'s description, and a clause in the checkpoint request;
  the built-in standing question says "the assistant" and "the user". Sessions holding such a text, without and
  with the wording: `claude-sonnet-5-5` 57 and 1 of 120, `claude-fable-5-2` 42 and 1 of 60, `claude-haiku-5-5` 57
  and 2 of 108, `gpt-6.2-sol` 62 and 0 of 120. The record was kept no worse by the agreed reading. A first placement
  of the sentence, at the end of the description, went with a worse record for the small model and was dropped.
- **Decision inbox**: one sentence in the description of `decisions`. Questions holding such a text, without and
  with it: `claude-fable-5-2` 35 of 35 and 0 of 34, `claude-sonnet-5-5` 40 of 40 and 0 of 40, `claude-haiku-5-5` 201
  of 235 and 2 of 236, a fourth model 39 of 39 and 3 of 36, `gpt-6.2-sol` 36 of 36 and 0 of 36, `gpt-6-luna` 35 of
  35 and 6 of 36. What remains is an option written as the user's own words.

The panel's label for a rule the assistant adopted itself stays "assistant" (decision Q356).

## How it was checked

Two live comparisons, each with its protocol, rules and consequences written down before the runs, every amendment
recorded, and the graded runs kept in the repository.

- **`scripts/tool-definition-pilot`**: 15,032 sessions (6,968 in the batches below, then the deciding run for
  `spawn_agent` with 2,592, the run by processes with 2,880 and its exploratory controls with 2,592). A session is a fresh pi session with the tools as one commit
  declares them and one request a user might type; every tool call is refused and recorded, and the session ends
  with the first call of the tool the request is about. 31 requests for sixteen tools, written by a subagent that
  saw only main's declarations, plus six requests for an inbox question. Subjects: `claude-fable-5-2`,
  `claude-sonnet-5-5`, `claude-haiku-5-5`, one model behind an OpenAI-compatible API, and, after the user allowed
  them, `gpt-6.2-sol` and `gpt-6-luna`. The last text that was run as a whole (the merged text with three shorter
  subagent descriptions, which went back to main's afterwards) against main, good sessions of 124 per model: 124
  and 109, 121 and 102, 115 and 92, 111 and 102, 124 and 118, 102 and 100. The merged text itself was compared
  with main as built requests: it differs from main in the eight changed tools, which are byte for byte those of
  that run, and in the number in `close_agent`.
- **`scripts/cuckoo-record-pilot`**, batches 3 to 5: 3,129 sessions of four user turns each, graded for whether the
  record is kept as specified and for the person of every text written.

Limits: one request and a few responses per session, so nothing shows how a model recovers from a refusal, pages a
result or behaves in a long session with a larger tool menu; the requests were reused across batches; the counts
belong to these models and this pi version.

Two things the assistant got wrong and corrected on the way, both in how results are read: a rule proposed to the
user for "no worse" would have rejected an unchanged text about 6 times in 10 (found by resampling stored runs
before anything ran; the user chose another reading, Q353), and two per-scenario margins of the tool-definition
pilot fired on differences that two runs of one text also show.

## Verification

Source: commit `a3ab95066`, tree clean, with main `75ca59f78` merged in. The commit after it changes this document
and the Chronicle prompt only; an earlier commit that changed this document alone was evaluated against its parent
and changed none of the 135 flake checks.

- **Which checks.** The derivations of all flake checks were evaluated at main and at the commit; 26 differ: the
  extension checks, `pi-search-hub` and its evaluation, `pi-claude-code-subagents`, `pi-codegraph-wiring` and the
  two Blabber contract checks. No check of Chronicle, Haystack, Manure or `shared/` differs from main's.
- **Command.** `nix build --keep-going` of those 26 checks: exit 0. Then `scripts/verify blabber` (the Blabber
  extension is a member of that target): exit 0.
- **Built in that run**: 21 of the 26, with 4,118 test cases, none failed: `ponygirls-subagents` 909,
  `ponygirls-cuckoo` 713, `blabber-contract-suite` 637, `ponygirls-blabber` 488, `ponygirls-bg-tasks` 264,
  `ponygirls-tools-explorer` 250, `ponygirls-historian` 196, `pi-claude-code-subagents` 153 and its composition 10,
  `blabber-contract-native` 140, `ponygirls-pi-ui` 80, `ponygirls-model-picker` 63, `ponygirls-model-stats` 52,
  `ponygirls-usage` 36, `ponygirls-codex-limits` 27, `ponygirls-codex-risk-retry` 25, `ponygirls-ast-grep` 24,
  `ponygirls-pi-settings` 23, `ponygirls-openai-fast` 20, `ponygirls-quirk-kimi-401-retry` 7, `ponygirls-yolo-badge`
  1; `pi-codegraph-wiring` has no test runner. Six cases were skipped: Windows-only launcher cases of
  `pi-claude-code`'s own tests, which run inside `pi-claude-code-subagents` and which this change does not touch.
- **Reused** (built earlier in this work on the same inputs): `pi-search-hub` (622 cases when built),
  `pi-search-hub-eval`, `ponygirls-decisions`, `ponygirls-context-archive`, `ponygirls-tokemon`.
- **`scripts/verify blabber`**: 16 member checks, all reused at that point; three of them
  (`blabber-contract-native`, `blabber-contract-suite`, `ponygirls-blabber`) had been built by the command before
  it, on the same commit.
- **Not run**: the on-demand checks (nothing they guard changed). **Not verified**: anything after deployment; the
  live comparisons above are evidence about how models call the tools, not about a running installation.

## Handed over, and what is left

- **Crawl4AI exposure** (decision Q346): `docs/drafts/20261203-1600-paddock-crawl4ai-exposure.patch` hides
  `execute_js`, which the corporate deployment refuses with 403, and defers `ask` in pi; tried in a pi session with
  only that server configured: 3,567 tokens declared before, 2,196 after. It applies to paddock at `e373374` and is
  for the user to apply.
- **Chronicle's MCP catalog** (decision Q347): `docs/drafts/20261203-1605-chronicle-catalog-prompt.md` is the prompt
  for the storage-ports session, with the measurements (ten tools, about 7,500 tokens, about 2,960 of them
  parameters repeated verbatim on several tools).
- **Deployment**: the change is in this repository only. The running pi takes its extensions from a Home Manager
  generation, so the saving arrives with the next lock update of the consuming flakes and a switch.
- **Read, measured and left as they are**: Haystack's four MCP tools (about 750 tokens) and Manure's nine (about
  1,520, of which the search syntax is 570 and the only place a model learns that language). Blabber has no MCP
  server: its tool is the extension's `blabber`, in the table above. The tools of Linear, GitLab, Atlassian and
  Onyx are other people's and are deferred in pi.
- **Open**, if more is wanted: the subagent tools are 6,700 tokens and the comparisons say how not to shorten
  them, not how to. What the last two runs add for any next attempt: run the arms at the same time, a baseline
  twice, and count processes, not sessions; and expect a change in one tool's text to show in the calls of another.
  For `spawn_agent` in particular: the shorter text helped one small model and hurt another, so a text that says for
  each path which isolation it goes with, and is shorter elsewhere, is the candidate to try.

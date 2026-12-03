# Tool definitions: what they cost in context, and a rework to reduce it

Status: in progress (2026-12-03). Branch `agent/tool-definition-size`, worktree
`.worktrees/wt-ponygirls-tool-definition-size`, from `main` at `ae730d4bd`.

## Question

Several of our tools have definitions of more than a thousand tokens. Every declared tool is sent with every
request, so the size of a definition is paid on each turn. Which definitions can say what the model needs in less,
and does the model still call the tools correctly afterwards?

## How size is measured

The estimate of `ponygirls-tools-explorer` (`src/tokens.ts`, calibrated 2026-11-27 for Claude models): the JSON of
one declaration `[{name, description, parameters}]` at 2.7 characters per token, plus the tool's lines in the system
prompt (`- name: snippet`, `- guideline`) at 3.1. It is a size to compare with, not what a provider bills. GPT
models count about half as many tokens for the same text (5.4 and 5.0 characters per token).

Source of the numbers: pi's own registry of a real session, written by a throwaway extension command
(`/dump-tools`) of `./pi-test`, which runs pi with a checkout's extensions and this host's configuration.

## Baseline (main at `ae730d4bd`, this host's configuration)

203 tools registered, 37 declared: about 22,500 tokens per request. Ours (extensions and search hub): 18 declared,
about 16,100 tokens; the rest is pi's built-in tools (2,100), Crawl4AI's seven MCP tools (3,570) and CodeGraph (670).
The MCP tools of Chronicle, Haystack, Manure, Linear, GitLab, Atlassian and Onyx are deferred: they cost nothing
until a session loads them with `tool_search`.

## What makes a definition large

1. **A fact said twice**: in the description and again on the parameter (which action takes which field, defaults,
   limits), or in the description and in a guideline.
2. **The same nested schema on several tools**: the gate specification (reviewers, checks, promised outputs, about
   1,900 characters) was declared on `spawn_agent.gate`, `send_message.gate` and `manage_gate.gate`, and most of it
   once more on `spawn_agent.review`.
3. **Unions of literals** (`anyOf: [{type, const}, ...]`), about twice the characters of `{type, enum}`.
4. **Schema keywords the tool checks itself** (`minLength`, `maxLength`, `minimum`, `maximum` on every field),
   where the tool's own validation refuses the same values with a message that names the field.
5. **Implementation detail and configuration advice** in descriptions and guidelines (scheduler tiers, cache
   refresh intervals, where credentials are read from, how to edit `search.json`).
6. **Stale or wrong text**, which costs tokens and misleads (below).

## Defects found on the way

- `paper_research` and `context_recall` declared a union at the root of their parameters. pi's Anthropic adapter
  keeps only the root's `properties` (`convertTools` in pi-ai's `anthropic-messages.js`: Anthropic refuses a root
  `anyOf`), so Claude models were sent `properties: {}` for both tools and had to guess every argument from the
  description. Both now declare one flat object and check the fields of each action in the tool.
- `web_read.objective` was described as "a concrete question" in the tool's description and in a guideline, and as
  a CSS selector on the parameter. The reader sends it as Jina's `x-target-selector`. Observed 2026-12-03: with
  `What is this domain for?` Jina answers `Unmatched selector: ?` and that reader fails. The text now says selector
  in all places.
- `close_agent` gave the cap on open agents as 32; the default is 48 since `ae815eb2e` and the value is
  configuration. The descriptions now give no number.

## What changed

(Table of before and after per tool: to be filled from the final dump.)

Not changed, and why:

- `cuckoo_update` (about 1,960 tokens): its description and guidelines are the wording adopted by batch 2 of
  `scripts/cuckoo-record-pilot` and pinned by a test. Owner decision Q345.
- Chronicle's MCP tools (about 7,500 tokens when all ten are declared, of which about 2,960 are parameters
  repeated verbatim on several tools): the repetition is specified (CH-M1) and the text waits for its
  live-provider leg in the storage-ports campaign. Owner decision Q347.
- Which tools are declared by default (Crawl4AI's `execute_js` and `ask`, our rarely used tools): owner decision
  Q346.
- Haystack's four MCP tools (about 750 tokens) and Manure's nine (about 1,520, of which the search syntax is 570):
  already compact; the syntax text is the only place a model learns the expression language.
- The goal tools, `ast_grep_search`, `cuckoo_transfer`, `cuckoo_search`: small, and their text is what the tool
  depends on.

## Does the model still call the tools correctly?

(Pilot: to be written. Protocol in `scripts/tool-definition-pilot/README.md`.)

## State for resuming

- Candidate B is in the worktree; extension checks run per extension with `nix build .#checks.x86_64-linux.<name>`.
- Throwaway tools (ignored `debug/`): `20261203-133900-dump-tools.ts` (`/dump-tools PATH`),
  `20261203-134000-tool-sizes.py`, `20261203-135500-capture-tools.mjs`, `20261203-141500-changed-checks.sh`;
  dumps under `debug/dumps/` (`base-checkout.json`, `new-1.json`, `chronicle-catalog-base.json`).
- 36 flake checks differ from main with this change (list in `/tmp/tooldefs/changed-checks.txt`): the extension
  checks, `pi-search-hub`, `pi-claude-code-subagents`, `pi-codegraph-wiring`, the two blabber contract checks, and
  Chronicle's checks, because the pi extensions are an input of them.

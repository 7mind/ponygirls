# Compaction that terminates on long sessions: Pi patch, settings, extension

Status: design, 2026-12-03. Owner's direction (Q336, verbatim): "I think we could do A+B and even
modify the threshold (C). Let me explain: we could bake Pi patch but also an extension which would
allow us to see compaction stats and modify settings on the fly using our session-project-global
pattern".

## 1. The failure

Pi 1.7.0, sessions on `claude-fable-5-2`: `Auto-compaction failed: Summarization failed: generation
hit the token cap and the summary is incomplete`, repeated before every model call.

- A compaction summary is one request limited to the model's output limit (128,000 tokens), shared
  with thinking at the session's level (`max`: 24k to 40k tokens per summary).
- The prompt for a repeated compaction says "PRESERVE all existing information from the previous
  summary" and sets no size limit. On Fable the summary grew from 31k to 222k characters in eleven
  compactions of one session; other model families level off below 90k characters of model text.
- A summary cut off at the limit is discarded; nothing is recorded; the same request is issued again
  at the next turn boundary (about 18.5 minutes and 20 dollars each; about 73 such attempts inferred
  in three sessions).

Evidence, scripts and the measurements quoted below: `debug/20261203-110700-fable-compaction-token-cap/`
in the main checkout (ignored by Git).

## 2. Measured before the design (2026-12-03, one stuck session's pending compaction, replayed on a copy)

Input: 1361 messages, 1.47M characters of serialised conversation, previous summary 222,046
characters; 781k input tokens. Limit stated in the prompt: 120,000 characters.

| variant | thinking | stop | output tokens (thinking) | summary characters | time | cost |
|---|---|---|---|---|---|---|
| stock prompt, session level (seven attempts in the live session) | max | length | 128,000 | discarded | 18.5 min | about 11 dollars |
| stock prompt + "Additional focus" size instruction | low | stop | 26,388 (2,368) | 54,094 | 250 s | 7.30 dollars |
| rules rewritten + size limit | low | stop | 29,468 (3,471) | 58,497 | 282 s | 7.43 dollars |

Fable keeps to a stated limit, and undershoots it by half. Further variants (a priority order with
"fill the room"; the session's thinking level) and a second session are recorded in section 8 when
they finish; the prompt wording of section 3.2 follows them.

## 3. Pi patch `compaction-summary-bounds.patch`

Owner of the invariants "a compaction attempt terminates" and "a summary fits the model's output
limit" is Pi's compaction module; the extension hook `session_before_compact` could replace the
summariser instead, but then every caller that does not load our extension (workers, SDK users)
keeps the defect, and file lists and cut points would have to be re-implemented. The patch
therefore repairs the default path; the extension supplies settings and shows statistics.

Without configuration the patch changes one behaviour only: a cut-off summary gets one stricter
retry (3.4). Everything else is off or neutral by default.

### 3.1 Settings (`settings.json`, block `compaction`)

| key | type | default | meaning |
|---|---|---|---|
| `thinkingLevel` | thinking level | unset | Thinking level of compaction summary requests. Unset: the session's level (as before). Clamped to what the model supports. |
| `summaryTokens` | non-negative safe integer | `0` | Size limit of the summary in estimated tokens, 4 characters per token (the estimate Pi uses when it counts a summary in the context). `0`: no limit, the prompts are the stock ones. |

`CompactionSettings` gains `thinkingLevel?: ThinkingLevel` and `summaryTokens: number`; both travel
in `preparation.settings`. Neither has a per-model form in `modelOverrides` (per-model and per-scope
values come from extensions, 3.7). Invalid values fail when read, like the existing token settings.
Schema artifact regenerated; `docs/settings.md` and `docs/compaction.md` updated.

### 3.2 Bounded prompts

With `summaryTokens > 0` the limit in characters is `summaryTokens * 4`.

- First compaction: the stock prompt plus a size paragraph.
- Repeated compaction: the rule "PRESERVE all existing information from the previous summary" and
  the rule "If something is no longer relevant, you may remove it" are replaced, and a size
  paragraph names the limit and the previous summary's size. Wording: section 8.
- The turn-prefix summary of a split turn is unchanged (observed 3k to 17k characters).

The limit is an instruction, not a check: an over-long summary that fits the output limit is
accepted. Only a cut-off answer is a failure.

### 3.3 Thinking level

The summary requests use `settings.thinkingLevel ?? session level`, clamped with the model's
supported levels.

### 3.4 One stricter retry for a cut-off summary

When a summary request stops with `length` (history summary or turn-prefix summary), Pi issues one
more request instead of failing:

- thinking at the lowest level the model supports (`off` where supported);
- the prompt ends with a retry note that states a limit in characters: half the configured limit,
  or, without one, as many characters as the model has output tokens (`model.maxTokens`); never
  more than that second value.

The usage of both requests is recorded. If the retry is cut off too, the compaction fails as
before, and the error carries the usage of both.

### 3.5 Back-off for automatic attempts

After an automatic `threshold` compaction failed (not aborted), Pi does not start another one until
the context has grown by `max(4096, reserveTokens / 4)` tokens beyond the size at the failure, the
model changed, or any compaction succeeded. The failure line says so. `/compact` and overflow
recovery are not held back.

### 3.6 Failed attempts are observable

`session_compact_failed` (extension event) and `compaction_end` (session event) gain optional
`usage` (all requests of the failed attempt) and `stopReason` (`"length"`, `"error"`). A successful
compaction reports `lengthRetries` (0 or more) on `session_compact` and in `CompactionResult`.

### 3.7 Settings from extensions

- Event `compaction_settings`: `{ type, base, settings, model }`, fired whenever Pi resolves the
  compaction settings (threshold checks, `/compact`, automatic compaction). `base` is what
  `settings.json` gives for `model`; `settings` is `base` changed by earlier handlers. A handler
  returns a partial `{ reserveTokens?, keepRecentTokens?, thinkingLevel?, summaryTokens? }` or
  nothing. `enabled` cannot be changed. A result with an invalid value is ignored as a whole and
  reported as an extension error.
- `ctx.getCompactionSettings()`: the `base` values for the current model, synchronous.

## 4. Extension `ponygirls-compaction`

Interface (panes, badge, command) per the mock-up the owner confirms; not specified here yet.

- Scoped settings with `@ponygirls/pi-settings`: session → trusted project → global → managed →
  default. Managed layer: what `ctx.getCompactionSettings()` returns (the Home Manager
  `settings.json`). Global: `~/.pi/agent/compaction.json`; project: `.pi/compaction.json`; session:
  custom entries.
- Answers `compaction_settings` with the resolved values.
- Records every attempt it sees (`session_before_compact` → `session_compact` /
  `session_compact_failed`) as a custom entry with duration, usage, sizes and the settings in
  force; statistics for earlier compactions come from the `compaction` entries.

## 5. Settings in `nix/hm/pi.nix`

`thinkingLevel`, `summaryTokens` and the threshold for 1M-window models: values per the owner's
answer to the mock-up question.

## 6. Out of scope, named

- The file lists Pi appends to a summary (`<read-files>`, `<modified-files>`) grow without bound in
  long sessions of other model families (1.05M of 1.13M characters in one). Not the cause here; the
  statistics pane shows their share.
- Branch summaries (`/tree`) keep their own path and settings.
- A separate model for summaries (upstream issue 7553).

## 7. Verification

- Pi: new vitest files under `packages/coding-agent/test/compaction-*.test.ts`, run by the package's
  check phase; `nix build .#pi-coding-agent`.
- Extension: a flake check `ponygirls-compaction` like its neighbours.
- Replays of pending compactions on copies of two sessions with the patched Pi and the chosen
  settings: stop reason, output tokens, summary size, what was dropped.

## 8. Prompt wording and measurements

Wording in force (the variant "rules rewritten + size limit" of section 2). It may be replaced when
the remaining measurements finish; tests therefore assert the limit, the previous size and the
absence of the PRESERVE rule, not whole sentences. `{limit}` is `summaryTokens * 4`, `{previous}`
the previous summary's length in characters.

Repeated compaction, in `UPDATE_SUMMARIZATION_INSTRUCTIONS`:

- the rule `- PRESERVE all existing information from the previous summary` becomes
  `- KEEP everything still needed to continue the work: goals, constraints and preferences still in force, work in progress, blockers, decisions that still bind, next steps and the data they need`
- the rule `- If something is no longer relevant, you may remove it` becomes
  `- CONDENSE finished work: one line per outcome; merge related items; drop intermediate steps, superseded plans, resolved problems and details that no later step needs`
- before `Use this EXACT format:` a paragraph is inserted:
  `SIZE LIMIT: the updated summary must not exceed {limit} characters. The previous summary has {previous} characters. When the limit is tight, condense the oldest finished work first; never drop constraints and preferences still in force, work in progress or next steps.`
  When the previous summary is over the limit, its second sentence ends
  `, which is over the limit: shorten it while updating.`

First compaction, in `SUMMARIZATION_PROMPT`: before `Use this EXACT format:` the paragraph
`SIZE LIMIT: the summary must not exceed {limit} characters.`

Retry note of 3.4, appended to the prompt of the second request (after any "Additional focus"):
`The previous attempt was cut off at the output limit and discarded. Write a shorter summary: it must not exceed {retryLimit} characters. Condense finished work further before anything else.`

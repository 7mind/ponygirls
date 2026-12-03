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

Input: 1374 messages, 1.48M characters of serialised conversation, previous summary 222,046
characters; 781k input tokens. Limit stated in the prompt: 120,000 characters. One run per variant:
differences between variants of the same thinking level are within what one run can show.

| variant | thinking | stop | output tokens (thinking) | summary characters | time | cost |
|---|---|---|---|---|---|---|
| stock prompt, session level (seven attempts in the live session) | max | length | 128,000 | discarded | 18.5 min | about 11 dollars |
| F1: stock prompt + "Additional focus" size instruction | low | stop | 26,388 (2,368) | 54,094 | 250 s | 7.30 dollars |
| B1: rules rewritten + size limit | low | stop | 29,468 (3,471) | 58,497 | 282 s | 7.43 dollars |
| B3: B1 with an order of priorities and "fill the room" | low | stop | 31,403 (1,394) | 66,737 | 297 s | 7.51 dollars |
| B2: B1 at the session's level | max | stop | 66,404 (25,377) | 94,051 | 624 s | 8.90 dollars |
| B4: B3 at the session's level | max | stop | 61,628 (23,816) | 86,580 | 579 s | 8.71 dollars |

Fable keeps to a stated limit in every variant. At thinking level low it undershoots by half; at
the session's level it uses 78% of the room and keeps more: of the identifier-like tokens (paths,
hashes, ticket and rule numbers) in the previous summary's "Constraints & Preferences", 46% reappear
in B1, 64% in B3 and 75% in B2 (a crude measure: the 1361 new messages also change what is still in
force). With a limit in place the thinking level no longer endangers the output limit (B2 used 52%
of it), so the summary's thinking level is a choice between time and retention, not a safety
setting. The wording of section 8 is B3's: better than B1's at low (64% against 46%), no different
from it at max within one run each (72% in B4 against 75% in B2).

Two sessions kept out of the tuning, same wording, thinking max, same limit:

| session | new messages | previous summary | stop | output tokens (thinking) | summary characters | time | cost |
|---|---|---|---|---|---|---|---|
| scann-cd | 44 (59k characters) | 147,006 | stop | 61,751 (24,416) | 83,711 | 542 s | 3.27 dollars |
| great-unification | 1250 (1.22M characters) | 186,261 | stop | 64,019 (21,068) | 100,153 | 597 s | 7.69 dollars |

All seven replays with a size instruction ended with `stop`: 54k to 100k characters against the
limit of 120,000, and at most 52% of the model's output limit.

## 3. Pi patch `compaction-summary-bounds.patch`

Owner of the invariants "a compaction attempt terminates" and "a summary fits the model's output
limit" is Pi's compaction module; the extension hook `session_before_compact` could replace the
summariser instead, but then every caller that does not load our extension (workers, SDK users)
keeps the defect, and file lists and cut points would have to be re-implemented. The patch
therefore repairs the default path; the extension supplies settings and shows statistics.

Without configuration the patch changes two behaviours: a cut-off summary gets one stricter retry
(3.4), and a failed automatic compaction is not repeated at once (3.5). Everything else is off or
neutral by default.

### 3.1 Settings (`settings.json`, block `compaction`)

| key | type | default | meaning |
|---|---|---|---|
| `thinkingLevel` | thinking level | unset | Thinking level of compaction summary requests. Unset: the session's level (as before). Clamped to what the model supports. |
| `summaryTokens` | non-negative safe integer | `0` | Size limit of the summary in estimated tokens, 4 characters per token (the estimate Pi uses when it counts a summary in the context). `0`: no limit, the prompts are the stock ones. |

`CompactionSettings` gains `thinkingLevel?: ThinkingLevel` and `summaryTokens?: number`, each
present only when `settings.json` or a handler sets it (an absent `summaryTokens` and `0` both mean
no limit; existing assertions compare the settings object exactly, so a default `0` cannot be
added). Both travel in `preparation.settings`. Neither has a per-model form in `modelOverrides` (per-model and per-scope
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

The limit applies to the text the model writes. The file lists Pi appends to a stored summary
(`<read-files>`, `<modified-files>`) are not counted: `{previous}` is the previous summary's length
without them, and when lists were left out the sentence ends `characters, not counting the file
lists at its end (Pi keeps those separately).` Without this a session whose lists alone exceed the
limit (1.05M characters in one of ours) would be told to shorten a summary it cannot shorten.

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
model changed, or any compaction succeeded. `/compact` and overflow recovery are not held back.
The failure event carries the pause as `backoffMessage` (the interactive mode appends it to the
failure line, whose own text an existing test pins) and as `resumeAtTokens`, the context size at
which automatic attempts resume. The back-off ends when the session's model is changed and when
the session or its branch is replaced, at that moment, not only when the next attempt is weighed.

### 3.6 Failed attempts are observable

`session_compact_failed` (extension event) and `compaction_end` (session event) gain optional
`usage` (all requests of the failed attempt that returned a response; absent when a request threw)
and `stopReason` (`"length"`, `"error"`), and `resumeAtTokens` when the failure starts a back-off
(3.5). A successful compaction reports `lengthRetries` (0 or more) on `session_compact` and in
`CompactionResult`.

### 3.7 Settings from extensions

- Event `compaction_settings`: `{ type, base, settings, model }`, fired whenever Pi resolves the
  compaction settings (threshold checks, `/compact`, automatic compaction). `base` is what
  `settings.json` gives for `model`; `settings` is `base` changed by earlier handlers. A handler
  returns a partial `{ reserveTokens?, keepRecentTokens?, thinkingLevel?, summaryTokens? }` or
  nothing. `enabled` and properties that are not settings are ignored, so a handler may return
  `{ ...event.settings, summaryTokens }`. A result with an invalid value is ignored as a whole and
  reported as an extension error. For a virtual model the event carries the selection, the model
  `base` is resolved for.
- `ctx.getCompactionSettings()`: the `base` values for the current model, synchronous.

### 3.8 Changes after the first review (2026-12-03, binding)

The first candidate (commit `cd3bec12f`) was approved with recorded findings. The coordinator's
reading of the non-test code and those findings give four changes; the text above already states
the result.

1. `{previous}` and the "over the limit" decision use the previous summary without the file lists
   Pi appended (3.2). Wrong result before: with lists larger than the limit the model is told to
   shorten what it cannot.
2. `resumeAtTokens` on `compaction_end` and `session_compact_failed` when a back-off starts (3.5,
   3.6); the extension shows it.
3. The back-off is cleared where the session's model changes and where the session or its branch
   is replaced (3.5), so that "the model changed" also holds for a change there and back.
4. Tests for three behaviours that had none: no retry when the signal is aborted between the
   cut-off answer and the retry; the back-off ends after a successful automatic compaction; a
   `compaction_settings` handler changes the threshold decision made between turns.

Not changed, recorded: when a summary request throws instead of returning a response, the usage of
an earlier request of the same attempt is not reported (needs a stream function that throws; the
built-in providers return an error response).

### 3.9 Changes after the second review (2026-12-03, binding)

The second candidate (commit `991d3067a`) was approved with two recorded findings. Measured
afterwards on the stored summaries of three sessions: the model often copies the file lists of the
previous summary into its own text (9 of 11, 33 of 37 and 17 of 31 stored summaries contain such
copies, up to 67k characters in one; two of the seven replays did it too). Three changes:

1. The lists Pi appended are found exactly, not by shape: `prepareCompaction` compares the end of
   the previous summary with `formatFileOperations(details.readFiles, details.modifiedFiles)` of
   the previous compaction entry (when Pi wrote it) and records the length in the preparation
   (`previousSummaryListChars`, 0 when there are none, when an extension wrote the summary or when
   the end does not match). `{previous}` is the previous summary's length minus that number. Text
   of the same shape written by the model is counted. A caller of `generateSummaryWithUsage` that
   does not pass the number gets the whole length.
2. With a limit set, the update prompt tells the model not to copy the lists: when the previous
   summary contains `<read-files>` or `<modified-files>`, the size paragraph ends
   `Do not copy the <read-files> and <modified-files> lists of the previous summary: Pi appends current ones itself.`
3. A back-off is not started, and `backoffMessage` and `resumeAtTokens` are not reported, when the
   session's model was changed while the failed attempt ran (the next attempt would clear it at
   once).

`formatFileOperations` is exported from the package, for the extension's split of a summary into
model text and file lists.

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

### 7.1 Results for the patch (2026-12-03)

- Source tree: the compaction test set went from 278 passed (baseline) to 394 passed, 15 skipped in
  both; the tests of the cut-off retry and of the back-off failed on the baseline for their reason
  (one request where two are expected; the summariser called three times at an unchanged size).
- `nix build` of `pi-coding-agent` at `4cbc2dcbe`: coding agent 705 tests passed, 10 skipped; pi-ai
  187 passed; install check passed.
- End to end, through the built package's own `prepareCompaction()` and `compact()` on copies of
  sessions, `summaryTokens` 30000, thinking max, real model:

| build | session | previous summary | result | requests | output tokens (thinking) | model text | Pi's lists | time | cost |
|---|---|---|---|---|---|---|---|---|---|
| round 1 (`cd3bec12f`) | eng-4811, the stuck one | 222,046 | ok, no retry | 2 (split turn) | 71,277 (27,787) | 98,944 | 10,690 | 666 s | 9.12 dollars |
| final (`4cbc2dcbe`) | scann-cd, kept out of the tuning | 147,006, a quarter of it a copied list | ok, no retry | 2 (split turn) | 64,101 (19,113) | 99,618 | 37,225 | 559 s | 3.95 dollars |

  In the second, the new summary holds Pi's lists once and no copy by the model.
- Not exercised against the real model: the retry of a cut-off summary (unit tests only; a run
  needs a cut-off first, about 20 dollars and 25 minutes), the back-off in a live session, and the
  `compaction_settings` event with a real extension (unit E).

## 8. Prompt wording and measurements

Wording in force (variant B3 of section 2; replaced on 2026-12-03 11:57 UTC, the earlier text was
B1's). It may be replaced again when the remaining measurements finish; tests therefore assert the
limit, the previous size and the absence of the PRESERVE rule, not whole sentences. `{limit}` is `summaryTokens * 4`, `{previous}`
the previous summary's length in characters.

Repeated compaction, in `UPDATE_SUMMARIZATION_INSTRUCTIONS`:

- the rule `- PRESERVE all existing information from the previous summary` becomes
  `- KEEP in full what is still needed to continue the work: goals, constraints and preferences still in force, work in progress, blockers, next steps and the data they need`
- the rule `- If something is no longer relevant, you may remove it` becomes
  `- CONDENSE finished work: one line per outcome; merge related items; drop intermediate steps, superseded plans, resolved problems and details that no later step needs`
- before `Use this EXACT format:` a paragraph is inserted:
  `SIZE: the updated summary may use up to {limit} characters and must not exceed that. The previous summary has {previous} characters. Spend the room in this order: (1) goals, constraints and preferences still in force, work in progress, blockers and next steps, kept in full; (2) the data those need; (3) finished work and past decisions, condensed, oldest first. Do not shorten or drop items of (1) to save room while items of (3) can still be condensed. When (1) and (2) fit, fill the remaining room with (3) instead of dropping it.`
  When the previous summary is over the limit, its second sentence ends
  `, which is over the limit: shorten it while updating.`

First compaction, in `SUMMARIZATION_PROMPT`: before `Use this EXACT format:` the paragraph
`SIZE: the summary may use up to {limit} characters and must not exceed that.`

Retry note of 3.4, appended to the prompt of the second request (after any "Additional focus"):
`The previous attempt was cut off at the output limit and discarded. Write a shorter summary: it must not exceed {retryLimit} characters. Condense finished work further before anything else.`

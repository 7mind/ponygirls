# Compaction that terminates on long sessions: Pi patch, settings, extension

Status: implemented on 2026-12-03 as designed below, the workers' settings of 5.4 and a worker's
trust in its project (5.6) included; results in section 7. It takes effect with a Home Manager switch and a restart of each Pi session. Owner's direction (Q336, verbatim): "I think we could do A+B and even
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

What a replay is here: one request, the history-summary request of the pending compaction (the
larger of the two requests a split turn makes), built from a copy of the session file with Pi's own
preparation functions and prompt text and sent to the model directly. The turn-prefix request was
not issued, and the request was not compared with the bytes the live session sent. The first row
of the table is the live session, not a replay; its output figure is the model's limit, at which
those attempts were cut off, and its cost is an estimate from the price list (Pi records nothing
for a failed attempt). Both requests through Pi's own code: section 7.1.

| variant | thinking | stop | output tokens (thinking) | summary characters | time | cost |
|---|---|---|---|---|---|---|
| stock prompt, session level (the live session: three attempts at this compaction, each one turn later than the last; four the day before at the preceding one, which passed on the fifth) | max | length | 128,000 | discarded | 18.5 min | about 11 dollars |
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

The wording gained two sentences after these runs (3.8 and 3.9: the size without Pi's file lists,
and not copying those lists), drawn from counts over the stored summaries of all three sessions.
With respect to those two sentences no session was held out.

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

Interface confirmed by the owner on 2026-12-03 (Q339: "Confirmed as drawn."). The mock-up's frames
are the reference: `20261203-1150-compaction-bounds-mockup.txt` beside this file (drawn by the real
pane components from synthetic data; the owner saw the same frames as a page). The extension shows
statistics and supplies settings. It writes no summary: Pi does (section 3).

### 4.1 Settings

Four fields, resolved with `@ponygirls/pi-settings`: session (custom entries) → trusted project
(`.pi/compaction.json`) → global (`~/.pi/agent/compaction.json`) → managed → Pi's defaults.

| field | values a user can set | given to Pi as |
|---|---|---|
| Compact at | a share of the window (`75%`) or tokens (`750k`) | `reserveTokens = window − threshold` |
| Summary limit | tokens of 4 characters; `0` is none | `summaryTokens` |
| Thinking for summaries | a thinking level, or `session` | `thinkingLevel` |
| Keep recent | tokens | `keepRecentTokens` |

- The managed layer is what Home Manager gives: the values of `settings.json` for the current model
  (`ctx.getCompactionSettings()`, `event.base`), where a reserve or a keep-recent value equal to
  Pi's built-in default counts as the default; and, for "Compact at", the entry for the model's id
  in `~/.pi/agent/compaction-defaults.json` (5.2), which goes before `settings.json`'s reserve.
- A "Compact at" value in tokens, from any layer, applies to a model only when its window can hold
  it: value ≤ window − 16384 (Pi's built-in reserve). Otherwise that layer is passed over for this
  model and the next one below decides; the panes say so. A share of the window always applies;
  the threshold is the share of the window rounded down.
- The handler of `compaction_settings` returns only what a layer above `settings.json` decides:
  `reserveTokens` when "Compact at" comes from the session, the project, the global file or the
  defaults file; the other three when they come from the session, the project or the global file.
  A field nobody set is not returned, so `settings.json` stays in force for it. "Thinking for
  summaries" = `session` returns nothing, except when `settings.json` itself sets a level: then the
  session's current level is returned, since a handler cannot unset a level.
- An unknown window (`contextWindow` ≤ 0) gives no `reserveTokens`.
- A stored value that cannot be read (file, entry or defaults file) is a fault: the handler returns
  nothing, the badge and the status pane show the fault with the file's path.

### 4.2 Records

One custom session entry (`ponygirls.compaction.attempt`) per compaction attempt the extension
sees, written when the attempt ends: start and end time, trigger (`manual`, `threshold`,
`overflow`), outcome (`ok`, `failed`, `aborted`), stop reason, cut-off retries, usage, context size
before, model, thinking level and settings in force, whether the turn was split, sizes of the new
summary (text the model wrote and the lists Pi appended, split by the rule of 3.9), the context
size at which automatic attempts resume, an error text cut at 300 characters, and for a success
the id of Pi's compaction entry. No summary text and nothing of the conversation.

A success is recorded for the compaction entry Pi just saved, taken from the session: the newest
`compaction` entry on the branch when the success event arrives. The event's own entry is not
relied on for this: Pi looks the saved entry up by equal summary text and returns the first such
entry, so with two equal summaries it carries the oldest (seen in a real terminal with a scripted
provider: three records linked to the session's first compaction). If the two entries differ in
their summary text, the extension warns and records nothing for that event.

An attempt begins with `session_before_compact`. A failure event with no such beginning is Pi
refusing or giving up before any summary was asked for (`/compact` with nothing to compact or right
after a compaction; overflow recovery that already used its one compaction): it is not an attempt,
leaves no record, and changes neither the counts nor the badge. Pi shows its own line for it.

Compactions made before the extension was loaded are read from Pi's `compaction` entries on the
branch, which hold no duration, no trigger and no failed attempts; the panes show a dot for what
was not recorded. The clock is a parameter of the extension's registration function.

### 4.3 Panes, badge, commands

As in the mock-up, with these differences (1 to 5 agreed before the work, 6 added in review):

1. The summary line compares the model's text with the limit, since the limit applies to it:
   `model text 83.0k of 120k characters · file lists 11.1k`.
2. The share of the model's output limit is stated for one request only when the attempt was one
   request (`52% of the model's output limit`); for several requests Pi reports their sum, so the
   line says `at most N% of the model's output limit in one request` (N capped at 100).
3. "Compact at" names its managed source: `settings.json` or `default for <model id>`.
4. The line "Next: automatic attempt when the context reaches N" comes from the failure event's
   `resumeAtTokens` kept in memory and dropped on a success, a model change, a new session or a
   branch change, as Pi drops its back-off; it is not shown after a restart. The badge and the
   state "last automatic attempt failed" come from the records and survive a restart.
5. The attempts table drops secondary columns at narrow widths and names them
   (`hidden at this width: …`); number, time and result stay.

6. A fourth short command, `keep`, beside the three of the mock-up: every field of the settings
   pane has a short form, and a faulty session entry can be passed over by setting or inheriting
   all four fields in the session (the settings pane does not open under a fault).

Commands: `/compaction` (status pane; as text where there is no terminal UI), `/compaction settings`,
`/compaction [project|default] at <75%|750k|inherit>`, `… limit <30k|0|inherit>`,
`… thinking <level|session|inherit>`, `… keep <20k|inherit>`, with argument completion. The badge has its place in
`BORDER_ORDER` and is shown only while the last automatic attempt on the branch failed, or on a
fault.

## 5. Values (owner, Q340, 2026-12-03)

"A. Limit 30k tokens (120k characters); summaries think at the session's level; Anthropic
1M-window models compact at 750k (per-model reserve of 250k), other models unchanged."

### 5.1 `settings.json`

`compaction.summaryTokens = 30000` in `nix/hm/pi.nix`. No `compaction.thinkingLevel`.
`reserveTokens = 100000` and `keepRecentTokens = 20000` stay. This applies to every Pi process that
reads this `settings.json`, with or without the extension. Subagent workers do not read it (5.3).

### 5.2 The threshold of the Anthropic 1M-window models

`settings.json`'s per-model keys are `provider/id`, and the provider under which these models are
used (`ai-gateway-anthropic`) is named in another repository. So the threshold is given to the
extension instead, by model id:

- option `programs.pi.compaction.compactAtTokens` (model id → tokens) in `nix/hm/pi.nix`; its
  default gives 750000 to every model of the pinned catalogue
  (`nix/pkg/pi-coding-agent/model-data/anthropic.json`) with a window of at least 1000000 tokens;
- written, when not empty, to `~/.pi/agent/compaction-defaults.json` as
  `{ "version": 1, "compactAtTokens": { "<model id>": 750000, … } }`;
- read by the extension as part of its managed layer (4.1), under the rule that a token value
  applies only where the window can hold it. On a 1M window this is the reserve of 250k.

Named sandbox profiles get the file like the other files Home Manager writes into the agent
directory: it is in the default of `smind.hm.dev.llm.yolo.piSharedAssets` (`nix/hm/yolo.nix`; a
flake assertion requires every such file to be listed there) and in the two launchers' built-in
lists that apply when that option's export is absent. The extension's own writable files
(`compaction.json`) are not shared: they stay per profile, as the other extensions' are.

Consequences, stated: the threshold of 750k holds only in processes that load the extension; a
model that is not in the pinned catalogue keeps 900k until the catalogue is refreshed with a Pi
upgrade.

### 5.3 Subagent workers are outside these settings (found 2026-12-03 14:43 UTC, after the work)

An earlier text of this section said that workers keep 900k and get the size limit. Both were
wrong. A worker of `ponygirls-subagents` is a Pi session on an agent directory of its own
(`worker-agent-dirs/<agent id>`), whose `settings.json` holds one line that switches cache warming
off (read in 400 such files; none has a compaction block). Measured with the built package: Pi's
settings for such a directory are `reserveTokens` 16384, `keepRecentTokens` 20000 and no
`summaryTokens`, where the owner's directory gives 100000 and 20000. So a worker:

- compacts at the window less 16384 (983,616 tokens on a 1M window; the median `tokensBefore` of
  the 46 compactions that workers on the model of section 1 have stored is 985,695);
- gets no size limit and no extension, hence none of sections 4 and 5;
- gets the two default behaviours of the patch (3.4, 3.5), which are in Pi itself.

Exposure today, from the compaction entries in 457 of 13,488 worker session files (1,263 entries,
727 distinct ones: many files are restored copies of one session): no summary request of a worker
came near the output limit. On the model of section 1 the largest recorded output is 42,704 tokens,
the largest summary text 48k characters and the longest chain in one file 8 compactions. The
longest chains of all (29, 24 and 18 compactions, a model of another family) stay under 112k
characters. Workers end before their summaries grow; failed attempts are not recorded there
either, so this says nothing about attempts that failed for other reasons.

Not changed in that work; asked of the owner as Q349 and decided the same day: section 5.4.

### 5.4 Workers are given the parent's compaction settings (owner's decision of 2026-12-03, Q349)

The owner's answer, verbatim (option B): "As A, and the supervisor also resolves the threshold for
the worker's model from compaction-defaults.json, so that workers on those models compact at 750k
too." Option A was: "Workers get the parent's settings.json compaction block (reserve 100k, keep
recent 20k, summary limit 30k tokens), passed by the supervisor when a worker starts."

**What a worker is given.** At every launch of a worker process (a new agent, a reload of an
evicted one, a restore, a gate reviewer), for the worker's model, the supervisor resolves and puts
into the initialize payload:

1. the compaction block of the parent's `settings.json` as Pi resolves it for that model:
   `reserveTokens` and `keepRecentTokens`, and `summaryTokens` and `thinkingLevel` when set. "The
   parent's" means the agent directory's `settings.json`, the governing session's project
   `settings.json` when that project is trusted, and `compaction.modelOverrides` for the worker's
   provider and model id. `enabled` is not given: a worker has no user who could compact by hand;
2. the threshold of `compaction-defaults.json` (5.2) for the worker's model id, when the file has
   one.

Nothing of what `/compaction` set in the parent (the extension's session, project and global
values) is given: the owner's option names `settings.json` and the defaults file. A worker loads no
extensions, as before.

**How a worker applies it.** The worker turns the threshold into a reserve with the context window
its own session uses (the supervisor does not always know it): the threshold applies when the
window is known and holds it with Pi's built-in reserve left (threshold ≤ window − 16384, the rule
of 5.2), and the reserve is then window − threshold; otherwise the reserve of (1) stands. It hands
the values to Pi through a `compaction_settings` handler (3.7) of an in-process extension, as the
existing statistics collector is loaded. They replace what the worker's own settings give for those
fields at every resolution, and survive every save of the worker's settings (an override applied to
the settings manager would be dropped by the first save). A field that was not given stays as the
worker's own settings have it.

**Where the rule lives.** The defaults file now has two readers in two processes. Its format and
the rule "which reserve a threshold gives on a window" move to one module without dependencies,
`nix/pkg/pi-extensions/compaction-defaults.ts`, used by the compaction extension (its managed
layer) and by `ponygirls-subagents`. A test compares that rule with the extension's resolution of
its managed layer over a table of windows and thresholds.

**Faults.** The files are read at each launch. A `settings.json` that cannot be parsed (Pi itself
then runs on its built-in values and says so in its own interface; a launch has no such interface:
measured, an unparsable file gives reserve 16384 and an entry in the manager's error list), a
compaction block Pi refuses, or a defaults file that cannot be decoded fails the launch with the
fault's text and the file's path, before a worker process exists; no worker is started with other
settings. The same holds when a settings file cannot be locked: Pi reads each existing settings
file under a lock (a directory `<file>.lock` beside it), so a lock another process holds beyond
Pi's ten retries of 20 ms, a lock left by a killed process (it counts as held for up to 10 s) or a
directory in which the lock cannot be made fails the launch with the path and the lock's error.
Both files are looked for in the agent directory as Pi resolves it (a leading `~` expanded, a
relative path taken from the process's working directory): that is where the governing session's
own Pi and the compaction extension read them. The reading takes that directory as an absolute
path and refuses another. A worker given settings that
its Pi cannot take (no `compaction_settings` event, a value Pi's own check refuses) refuses to
initialize. The handler itself cannot fail: Pi reports a
handler's exception or invalid result as an extension error and goes on with the worker's own
settings, which a worker has nobody to show to.

**Without a source.** The supervisor reads the parent's settings through a port. A supervisor
built without it (the extension's tests, other users of its classes) gives nothing, and the
worker's own settings decide as before.

**Not changed, seen while designing this.** A worker's own settings manager reads
`<workdir>/.pi/settings.json` as a trusted project file whatever the governing session's trust in
that project is (measured with the built package: a compaction block in such a file is in force in
the worker). What a worker is given here goes before that file for the given fields; the file's
other settings (retry, and `summaryTokens` or `thinkingLevel` when the parent sets none) still
apply. Passing the parent's trust decision to the worker's settings manager was a separate change,
asked of the owner as Q362 and decided the same day: section 5.6.

**Consequences, stated.**

- A worker on a model whose window is not larger than the parent's reserve compacts at every turn
  boundary that leaves something to compact, as the parent itself does on such a model with the
  same `settings.json` (Pi compacts above window − reserve). With a reserve of 100,000 that is any
  window of 100,000 tokens or less; such a worker compacted at window − 16384 before. No worker
  model of the stored sessions has such a window (the smallest seen compacts near 256k).
- Workers on the other models now compact 83,616 tokens earlier than before (the parent's reserve
  of 100,000 instead of 16,384), and those on the Anthropic 1M-window models at 750,000 instead of
  983,616.
- The values are resolved at each launch: a change of `settings.json` or of the defaults file
  reaches a resident worker with its next launch, not while it runs.

**Constraints from the consumer flake** (it copies the extension tree and patches it by exact
text): `index.ts` keeps the line `import { GoverningModels } from "./src/parent-models.ts";`,
`src/worker-launch.ts` keeps `PI_SUBAGENTS_WORKER: "1",`, and the `ParentModels` interface and
`GoverningModels` are not changed (the consumer replaces that class).

### 5.5 Unit W after its first review (2026-12-03, binding)

The first candidate (commit `762ff37d9`) was approved with five recorded findings (R1 to R5). A
fixed list of 25 single mutations written from 5.4 before the candidate existed was run on a
snapshot of it: all 25 were killed. The run's positive control, run first and alone, hung: that is
correction 1. Corrections, each with its source:

1. **A test that fails and hangs in two of five runs** (the coordinator's runs that included it:
   one of three runs of the four test files together without any mutation, with `ENOTEMPTY` read
   in its output; the one run under the mutation list's first positive control, which changes an
   unrelated check; a run of the file alone passed. An earlier text of this line said that all
   five were without a mutation). The test "a real worker refuses to initialize with
   compaction settings Pi's check refuses" removes its directory in an after-hook registered before
   the hooks that kill its four worker processes. After-hooks run in the order they were
   registered, and a hook that throws stops the later ones (measured with a two-line probe): a
   worker that writes while the directory is being removed gives `ENOTEMPTY`, the workers are then
   never killed, and the test process does not exit (four such workers were alive 16 minutes
   later; thirteen directories of that test were left in the temporary directory by the writer's
   runs and the coordinator's). Every test that starts worker processes ends them and waits for
   their exit before it removes their directory, in one teardown in which the removal is the last
   step and a failed step cannot leave a worker alive.
2. **Both files are found in the agent directory as Pi resolves it** (R5). The port passes Pi's
   own resolution of that directory (`getAgentDir()` of the SDK, made absolute), as the compaction
   extension finds the same files, and the reading refuses a directory that is not absolute.
   Before, the two files were found by two rules: a directory given as `~/…` gave the settings of
   one place and looked for the defaults file in another, silently.
3. **A settings file that cannot be locked** (R4) is a fault of 5.4 and is named in the fault
   lists of the extension's README and documentation; a test holds the lock and expects the failed
   reading with the file's path.
4. **The worker's refusal is tested in a real worker** (R1): on an SDK root that differs from the
   real one only in the module the worker probes (`dist/core/compaction/compaction.js`: once
   without the check function, once with a function that refuses), initialization is refused with
   the reason and no session is made. Without this, removing the worker's call of the check passes
   every test, and a worker on a Pi without the event would run on its own settings, silently.
5. **Given values against the worker's own project file** (R3c): two real-worker runs with a
   `<workdir>/.pi/settings.json` that sets a reserve and a summary limit. A given reserve goes
   before the file's (no compaction where the file's reserve alone would compact); a summary limit
   that was not given stays as the file has it (the summary request states the file's limit).

Recorded and not changed, with the reason:

- R2 (the extension is loaded without a host agent directory, untested): the governing extension
  always passes that directory, and a worker without it refuses every model but the scripted one
  of the tests (`MODEL_UNAVAILABLE: no approved credential store`), so the case exists in tests
  only.
- R3a (a throwing port at a gate reviewer's launch) and R3b (a launch that restores a checkpoint):
  the port is called in the one function all launches go through, and its throw takes the path
  that function's other faults before a worker exists already take at each of its three callers.
- R3d (a given thinking level in force in a real worker): the level is handed over by the same
  code as the summary limit, which a real worker shows; the owner's settings set no level.
- R3e (trust captured again at a re-attachment): one assignment; the reading's use of trust is
  tested.
- Outside this unit: the payload check's refusal of an unknown profile has no test at the base
  (the first positive control of the mutation run survived for that reason; it was replaced by
  one an existing test kills).

### 5.6 A worker follows the parent's trust in the project (owner's decision of 2026-12-03, Q362)

Decision, verbatim: "A. A worker follows the parent's trust: the project file of its working
directory is read only when the governing session trusts the project."

**The defect.** A worker creates its settings manager with
`SettingsManager.create(<working directory>, <its own agent directory>)` and no trust option. Pi's
default for a missing option is "trusted" (measured with the built package; an option given as
`undefined` is trusted too). So `<working directory>/.pi/settings.json` is merged into the worker's
settings whatever the governing session decided about the project. Measured with such a file: 99
retries, compaction switched off, the transport, the thinking budgets, and the shell path that Pi
gives its built-in bash tool were all in force in such a manager; with `projectTrusted: false` none
was. Not reachable by such a file: cache warming (Pi reads it from the agent directory's file
alone; the worker's "off" stayed). The worker loads nothing else from that directory's `.pi`: its
resource loader is created without extensions, skills, prompt templates, themes and context files
and is never reloaded, so no system-prompt file is discovered either (read in `src/worker.ts`).

**The rule.** A worker's Pi reads the project settings file of its working directory only when the
initialize payload says that the governing session trusts its project.

- The payload gains `projectTrusted`, a boolean. The worker creates its settings manager with an
  explicit `projectTrusted`: true exactly when the payload says `true`. A payload without the
  field, or with `false`, gives a manager that does not read the project file. A value that is not
  a boolean is refused by the payload check.
- The supervisor reads the decision through a port (`SupervisorOptions.workerProjectTrusted`, a
  function without arguments that returns a boolean) at each launch of a worker process (a new
  agent, a reload of an unloaded one, a restore, a gate reviewer) and puts it into every
  initialize payload. A supervisor built without the port says `false`: no governing decision is
  not trust.
- The governing extension's port returns the governing session's decision as the extension last
  recorded it: `ctx.isProjectTrusted()`, taken when the session is bound and again at every
  governing tool call. It is the value the reading of the parent's compaction settings (5.4)
  already uses for the parent's own project file.

A port that throws, or that returns something else than a boolean, fails the launch with the cause
before a worker process exists: no worker is started on a decision nobody made. (The governing
extension's port returns a recorded value and cannot throw; the sentence binds the supervisor.)

A running worker keeps the decision it was launched with; its next launch reads it again. Pi itself
fixes a session's trust when it loads resources (session start and reload); the extension is bound
again then (a retained binding is attached to the new context), which is where the decision is
recorded for launches that no governing tool call precedes (a queued task's reload, a recovery, a
queued reviewer).

**Placement.** The property belongs to the one place that creates a worker's settings, the worker,
and the decision to the side that holds it, the supervisor in the governing session. The supervisor
cannot keep a worker from reading a file of its working directory by another means that holds for
every kind of workspace (a mask exists in the sandbox only).

**One decision for every worker of a session.** The decision is the governing session's about its
own project, and every worker of that session gets it, wherever its working directory is. For a
worker in the governing directory, in a worktree of the governing checkout or of a repository below
the governing directory, that is the same project. A worker whose working directory is another tree
(a prepared workspace elsewhere, a registered repository) reads that tree's project file when the
governing session trusts its own project: as before for a trusted session, no longer for an
untrusted one. Not narrowed here: narrowing needs a rule for what belongs to the governing project
for each kind of workspace and for nested agents, and was not asked for. Pi's trust file is not
consulted for the worker's directory either, so a stored refusal of a directory below a trusted one
does not reach a worker there.

**Consequences, stated.**

- A supervisor built without the port (the extension's tests, other users of its classes) gets
  workers that do not read project files; before, they always did.
- With `defaultProjectTrust = "always"` (the owner's `settings.json`, from `nix/hm/pi.nix`) a
  governing session trusts every project that Pi's trust file does not refuse, so there workers
  keep reading project files. No `.pi/settings.json` exists in the checkouts under the owner's work
  directory (searched four levels deep on 2026-12-03, worktrees left out).
- The reading of the parent's compaction settings (5.4) is unchanged; what a worker is given of
  them still goes before the worker's own settings, read or not.

### 5.7 Unit T after its first review (2026-12-03, binding)

The first candidate (commit `3cf723bbb`) was reviewed in full; the reviewer's verdict was to
approve, with four recorded findings (R1 to R4). The gate did not record it: the reviewer's
submission carried an empty list of blockers beside the approval, which the gate's protocol refuses
(`approve must not carry blockers`), and a refused submission ends the review. The findings were
read from the reviewer's session. The coordinator read the candidate's non-test code against 5.6
(it is as stated) and ran the mutation list fixed before the code: 10 of 11 entries and the control
were killed; the survivor is the reviewer's R3. No production code changes. Corrections:

1. **The decision recorded when the session is bound again has no test** (R3; the list's surviving
   entry: with that recording disabled every test passes, because in the tests every launch
   follows a governing tool call, which records the decision itself). A test: a retained binding
   is attached to a context whose decision differs from the one last recorded, and a launch that
   no governing tool call precedes carries the new decision.
2. **A port that throws has no test** (R1). A test of the sentence added to 5.6 above: the launch
   fails with the port's text and no worker process is made.
3. **A test that cannot fail for its reason is removed** (R2): "a project that is not trusted and
   a settings file that is not JSON" passes whether the worker reads the file or not (Pi turns a
   file it cannot parse into empty settings), and passed on the base. The coordinator's brief had
   asked for it. It is deleted, with what only it used.

Recorded and left: R4, a launch that restores a checkpoint is not tested apart from a reload
(read: both go through the one function that reads the port and the one that builds the payload).

Seen with this, outside the unit and not changed: a reviewer's submission that the gate's protocol
refuses ends the review with an error instead of being returned to the reviewer for another
submission, and an approval with an empty list of blockers is such a submission. The installed
skill for such campaigns already says that an approval that carries blockers ends the run so, and
names two remedies: the form of the verdict first in the rubric, and a re-review of the frozen
candidate. The coordinator had applied neither to this review (the first is in the rubric of the
corrections' review; the second was not used: the refused verdict was read instead). Put to the
owner as Q366.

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
| final (`4cbc2dcbe`) | scann-cd (not used for the wording of section 2; its stored summaries were among those counted for 3.9) | 147,006, a quarter of it a copied list | ok, no retry | 2 (split turn) | 64,101 (19,113) | 99,618 | 37,225 | 559 s | 3.95 dollars |

  In the second, the new summary holds Pi's lists once and no copy by the model.
- In a real terminal (private tmux server, disposable agent directory, the built package of
  `4cbc2dcbe`, no extension) against a scripted provider with a window of 20000 tokens, 2026-12-03
  13:25 UTC: a summary cut off at the output limit got one more request, at the lowest thinking
  level and with the retry note; cut off again, the failure line carried the pause ("Automatic
  compaction is paused until the context has grown by 4096 tokens, …"); the next turn, below the
  resume size, made no summary request; overflow recovery on the turn after it and `/compact` were
  not held back; `/compact` with the provider answering normally compacted; Pi exited with status
  0. The note's limit, 4000 characters (the model's output tokens, no limit being configured), was
  read on the second cut-off, on the overflow path: the provider's log pattern missed it on the
  first.
- Not exercised against the real model: the retry of a cut-off summary and the back-off (unit
  tests and the scripted provider above; a run with the real model needs a cut-off first, about 20
  dollars and 25 minutes).

### 7.2 Results for the extension and the wiring (2026-12-03)

- The extension's check `ponygirls-compaction`: 89 tests (pure, with a fake pane host, and through
  the real SDK with a scripted stream function), none failed or skipped.
- The branch merged with the main line of 14:19 UTC (`97ab7d961`): all 135 flake checks evaluate,
  which includes the assertions on the evaluated Home Manager module (`subagents-policy-shape`: the
  extension listed, `summaryTokens` 30000, the defaults file's content and its absence with the
  option emptied). 34 checks have a derivation that differs from the main line's (those that take
  the patched Pi, the extensions package or the launchers' sources, and the new check); all 34
  build, among them every extension's check, `pi-login-model-workaround` (Pi built with the
  optional patch on top: 709 tests passed, 10 skipped), `yolo-profile` and `yolo-darwin-profile`.
  Skips in that run: 6 Windows-only launcher tests in each of two packages of another project,
  and Pi's own 10.
- In a real terminal (private tmux server, disposable agent directory, the built packages, a
  scripted provider with windows of 20000 and 200000 tokens), 14:09 to 14:20 UTC. Seen:
  - the status pane and the attempts table in the ok and the failing state, with no line wider than
    the terminal at 120, 80 and 60 columns; at 80 and 60 the table drops columns and names them;
  - the settings pane: scope tabs, a value edited through the input dialog, inherit, save, the
    global file written; the four short commands;
  - a session value changing what Pi does: compaction at 10000 tokens instead of 16000, and a
    summary request that states 8000 characters and thinks at low instead of medium;
  - a cut-off summary: Pi's retry, the failure line with the pause, the badge, the failed state
    with the context size at which automatic attempts resume;
  - a broken global file: the error line and the fault badge; after the repair a click on the
    badge opens the pane and the badge returns to the failed state;
  - a restart with the session continued: the badge and the failed state remain, the resume line
    is gone;
  - a model named in the defaults file compacts at that file's value and the pane names the
    source; a token value the window cannot hold is shown as passed over;
  - with the final build: a successful `/compact` clears the badge and is recorded for its own
    entry with trigger and duration; a second `/compact` is refused by Pi, makes no request and
    leaves no record; no record holds summary text.
  Found there and corrected: success records linked to the oldest compaction entry when summaries
  are equal (4.2). Not shown by that run: that the handler returns nothing under a fault (Pi's
  back-off was in force at the same time; the extension's tests cover it).
- Not exercised: the extension against the real model and the owner's configuration (it runs
  there first after the Home Manager switch); the launchers' sharing of the defaults file on a
  real named profile (their profile tests cover the lists).
- Outside the change: subagent workers (5.3).

### 7.3 Results for the workers' settings (2026-12-03, sections 5.4 and 5.5)

- Unit W: two candidates, each approved by its reviewer with recorded findings only (`762ff37d9`;
  `5663815d5` after the corrections of 5.5). The first review of the first candidate was blocked by
  the coordinator's own acceptance script, not by a finding: the script took its test counts from
  the output of its `nix build` and failed on an empty output when every check was already built.
  It was corrected (the verdict is the exit status of `nix build`; counts come from the stored
  build logs), shown to pass on the candidate and to fail on a planted failing assertion, and the
  same candidate was reviewed again.
- Tests: `ponygirls-subagents` 865 → 892, `ponygirls-compaction` 89 → 90; none skipped.
- Single mutations: a list of 25, written from 5.4 before the first candidate existed, on a
  snapshot of it: 25 killed, each by a named test. Three entries added for the corrections before
  they existed; on a snapshot of the corrected candidate all 28 killed. Positive control: the first
  one (the payload check's refusal of an unknown profile) survived, because the base has no test
  of that refusal; a second one, which an existing test asserts, was killed. The snapshots' hash
  manifests were equal before and after each run.
- Repeated runs of the unit's test files that start real worker processes, 12 runs on a snapshot,
  each with a temporary directory of its own: before the corrections 11 of 12 left the test's
  directory behind, and in 2 of 5 earlier runs the test failed and the test process hung (5.5,
  correction 1, which says what the five were); after them 12 of 12 exit 0, leave nothing of
  their own and no worker process (in the gate, and again on the merged head). The flake check
  had passed three times in a row on the defective test.
- Cleared by hand afterwards, all of this unit's own test runs: four orphaned worker processes,
  13 directories of the defective test, 2 directories of tests that a mutation had made fail
  before their clean-up, and 185 empty directories that a helper of the base's tests makes at
  import and never removes (one per test process).
- Merged with main `ae090e53c` (head `15d8aa7b1`): all 135 flake checks evaluate; the 22 whose
  derivation differs from main's build; `nix flake check --no-build` passes; every member of
  `verify-all` is in the store.
- The consumer flake that copies the extension tree and patches it by exact text, evaluated and
  built read-only with this repository's input overridden to the head: its check of the patched
  tree passes at the unit's base and at the head (20 tests of its own and 10 of this tree's
  `parent-model.test.ts`), and the owner's home configuration evaluates with no failed assertion.
- In the real host: a real `pi` process in a private terminal, a scripted provider, a disposable
  agent directory. The parent spawns one reader and gives it two tasks; the worker's second answer
  reports a context of 150,000 tokens on a window of 200,000. Runs differ in one thing each:

| run | extension tree | the parent's files | the worker |
|---|---|---|---|
| A | main `ae090e53c` | `settings.json`: reserve 100000, keep recent 1, summary limit 250 | no summary request, no compaction |
| B | head `15d8aa7b1` | the same | compacts: two summary requests, the history one states 1000 characters (the turn-prefix request states none, as in Pi) |
| C | the consumer flake's patched tree of that head | the same | as B |
| D0 | head | `settings.json`: reserve 16384, keep recent 1 | no summary request, no compaction |
| D | head | as D0, and a defaults file giving the worker's model id 120000 | compacts; no limit stated |
| E | head | a defaults file of version 2 | no worker process and no worker request: the spawn fails with "Invalid compaction defaults in <path>: Expected version 1", and the second task's reload fails with the same cause |

  In every run the worker's own `settings.json` held only the cache-warming line, `pi` exited
  with status 0 and no process it had started was left. Scripts and evidence: `tui-unit-w/` in
  the debug notes of 2026-12-03.
- Not exercised: a real model; a project the governing session does not trust (the fixture
  trusts always; the reading's use of trust is unit-tested); a lock held by another Pi process
  (unit test); a gate reviewer and a restore in the real host (the port is called in the one
  function every launch goes through).
- Recorded by the second review and left: the wiring test gives a relative agent directory only,
  so replacing Pi's resolution by a plain `resolve` of the environment value would pass it (a
  literal `~` would then be looked for under the working directory); a failing teardown replaces
  the failed assertion in a test's report.

### 7.4 Results for a worker's trust in its project (2026-12-03, sections 5.6 and 5.7)

- Unit T: a first candidate (`3cf723bbb`) and corrections of tests only (`b4771cee4`; no production
  file differs between the two). The first candidate was reviewed in full and the reviewer's
  verdict was to approve with four recorded findings; the gate recorded an error instead of that
  verdict (5.7), so the full review of the production code is one whose verdict was submitted and
  refused, read by the coordinator from the reviewer's session. The corrections were reviewed as
  corrections and approved, recorded by the gate, with three recorded findings (below).
- Before the writer started, both acceptance commands were run on the base: the check of the flake
  checks exits 0 and, with a planted failing assertion, 1 naming the test; the 12 repeated runs
  pass 12 of 12 and, with a planted test that leaves a directory behind, fail 12 of 12.
- Tests written first: on the base 12 of the 57 tests of the unit's five test files fail, each on
  a requirement of 5.6 (the log is older than the first change of a production file).
- Tests: `ponygirls-subagents` 892 → 909; none skipped. Repeated runs of the test files that start
  real worker processes: 12 of 12 exit 0, leave nothing of their own and no worker process.
- Single mutations: nine requirements written from 5.6 before the writer started, the positive
  control named with them; 11 entries filled from the first candidate's source before its tests
  were read. Run 1: 10 killed, each by a named test, the control killed; the survivor removed the
  recording of the decision when a retained binding is attached again (5.7, correction 1). One
  entry added for the sentence on a port that throws, before the corrections existed. Run 2, the
  whole list on a snapshot of `b4771cee4`: 12 of 12 and the control killed, the former survivor by
  the two new tests. Hash manifests equal before and after; no process and nothing in the shared
  temporary directory left by either run (each run had a temporary directory of its own). The
  list is a sample of the stated requirements, not coverage.
- At `b4771cee4` against main `9ff3ffe0d` (main had not moved): all 135 flake checks evaluate; the
  21 whose derivation differs from main's build; `nix flake check --no-build` passes; every member
  of `verify-all` is in the store.
- The consumer flake that copies the extension tree and patches it by exact text, read-only with
  this repository's input overridden to `b4771cee4`: its check of the patched tree passes (20
  tests of its own and 10 of this tree's `parent-model.test.ts`), and the owner's home
  configuration evaluates with no failed assertion. That configuration sets
  `defaultProjectTrust = "always"`: the owner's own sessions trust their projects, and their
  workers go on reading project files.
- In the real host: a real `pi` process in a private terminal, a scripted provider, a disposable
  agent directory. The governing session spawns one reader and gives it two tasks; the worker's
  second answer reports a context of 150,000 tokens on a window of 200,000, so a worker with
  compaction on compacts once. Runs differ in the governing session's `defaultProjectTrust` and in
  the project settings file of the working directory. Manipulation check, in every run: a second
  project file that Pi appends to the system prompt only for a trusted project holds a marker, and
  the provider logs for each request whether the marker is there; the governing session's
  requests hold it in the runs labelled trusted and in no other (read in Pi: that file and
  `ctx.isProjectTrusted()` ask the same settings manager). No worker's request holds it.

| run | extension tree | the governing session | the project file | the worker |
|---|---|---|---|---|
| A2 | main `9ff3ffe0d` | does not trust | retry settings only | compacts once (control: the outcome occurs) |
| A0 | main | does not trust | `compaction.enabled: false` | does not compact: it read the file |
| A1 | main | trusts | the same | does not compact |
| B2 | first candidate | does not trust | retry settings only | compacts once |
| B0 | first candidate | does not trust | `compaction.enabled: false` | compacts once: the file is not read |
| B1 | first candidate | trusts | the same | does not compact: the file is read |
| C0 | the consumer flake's patched tree of `b4771cee4` | does not trust | the same | compacts once |
| C1 | the same tree | trusts | the same | does not compact |
| D0 | `b4771cee4` | does not trust | the same | compacts once |

  In every run `pi` exited with status 0 and no process it had started was left. Scripts and
  evidence: `tui-unit-t/` in the debug notes of 2026-12-03.
- The sentence of the extension's documentation that a project file which cannot be parsed has no
  effect when it is not read rests on a measurement of Pi's settings manager, not on a test of the
  suite: with the trust option true the manager records an error for the project file, with false
  it records none, and the settings are Pi's own in both.
- Not exercised: a real model; a session whose trust changes while it runs; a worker in another
  tree than the governing project; a gate reviewer, a reload and a restore in the real host (unit
  tests with the fake worker; a restore is not tested apart from a reload, 5.7).
- Recorded by the corrections' review and left, none of them a wrong result: the new test of the
  attachment guards against a governing tool call between the attachment and the launch by
  counting calls of one supervisor method only, so a later edit that added another such call would
  make the test pass without the recording it tests (as written it makes none, and it fails under
  the mutation); if that test's second attachment itself failed, its teardown would remove the
  directory before the supervisor is shut down (no worker process exists there: the launch is a
  stand-in); a port that throws is tested at the launch of a new agent only, not at a reload or a
  reviewer's launch (read: the port is read in the one function every launch goes through, before
  a worker is made).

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

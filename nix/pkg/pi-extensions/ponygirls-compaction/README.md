# ponygirls-compaction

Compaction statistics, and compaction settings by session, project and global
scope on top of what `settings.json` gives. The extension supplies settings and
shows what happened; Pi writes the summaries. It needs the Pi of this repository
(patch `compaction-summary-bounds.patch`: the `compaction_settings` event, usage
on failed attempts, `ctx.getCompactionSettings()`).

Design: `docs/drafts/20261203-1150-compaction-bounds.md`, sections 4 and 5.

## Commands

- `/compaction`: the status pane; where there is no terminal UI (print, RPC) the
  same content as text. A click on the badge opens the same pane.
- `/compaction settings`: the scoped settings pane. Tab selects session, trusted
  project or global scope; `⏎` edits, `r` inherits, Ctrl-S applies the selected
  scope.
- `/compaction at <75%|750k|inherit>`: context size at which automatic
  compaction starts, for this session.
- `/compaction limit <30k|0|inherit>`: size limit of the summary in tokens of 4
  characters; `0` is no limit.
- `/compaction thinking <level|session|inherit>`: thinking level of summary
  requests; `session` follows the session's level.
- `/compaction keep <20k|inherit>`: recent tokens kept as they are, not
  summarised.
- `project` or `default` before `at`, `limit`, `thinking` or `keep` writes the
  trusted project's file or the global file instead:
  `/compaction default limit 30k`.

A command that changes a value answers with the value now in force and where it
comes from, which is another scope's when that one decides; under a settings
fault it answers that the change is stored and the fault remains.

Token amounts are whole numbers with an optional `k` or `m`: `750000`, `750k`,
`1.2m`. A share is above 0% and at most 100%.

## Settings

| field | a user sets | given to Pi as |
|---|---|---|
| Compact at | a share of the window (`75%`) or tokens (`750k`) | `reserveTokens = window − threshold` |
| Summary limit | tokens of 4 characters; `0` is none | `summaryTokens` |
| Thinking for summaries | a thinking level, or `session` | `thinkingLevel` |
| Keep recent | tokens | `keepRecentTokens` |

Each field is resolved on its own: session → trusted project → global → managed
→ Pi's defaults.

- Session values are custom entries (`ponygirls.compaction.settings`) in the
  session file; they apply on every branch of the session and survive a reload.
- Project values: `<cwd>/.pi/compaction.json`, read only in a trusted project.
- Global values: `~/.pi/agent/compaction.json`.
- Managed is what Home Manager gives: `settings.json` for the current model, and
  for "Compact at" the entry for the model's id in
  `~/.pi/agent/compaction-defaults.json`, which goes before `settings.json`'s
  reserve. A reserve or a keep-recent value of `settings.json` equal to Pi's
  built-in default (16384, 20000) counts as the default.

Files: `{ "version": 1, "compactAt": { "unit": "percent", "value": 75 },
"summaryTokens": 30000, "thinkingLevel": "session", "keepRecentTokens": 20000 }`,
every field optional (`"unit": "tokens"` for a token threshold). The defaults
file: `{ "version": 1, "compactAtTokens": { "<model id>": 750000 } }`.

The defaults file has a second reader: the `ponygirls-subagents` supervisor
gives each worker it launches the file's threshold for the worker's model id
(with the `settings.json` compaction block for that model), and the worker
turns it into a reserve under the rule below. Workers load no extensions, so
nothing set with `/compaction` reaches them. The file's format and that rule
are in `../compaction-defaults.ts`, used by both extensions.

What Pi receives (`compaction_settings`):

- only the fields a layer above `settings.json` decides: `reserveTokens` when
  "Compact at" comes from the session, the project, the global file or the
  defaults file; the other three when they come from the session, the project or
  the global file. For the rest `settings.json` and earlier handlers stay in
  force;
- a share of the window always applies, rounded down. A value in tokens applies
  to a model only when its window holds it with Pi's built-in reserve left
  (value ≤ window − 16384); otherwise that layer is passed over for this model,
  the next one below decides, and the panes say so;
- an unknown window (`contextWindow` ≤ 0) gives no `reserveTokens`;
- "Thinking for summaries" = `session` gives nothing, except when `settings.json`
  itself sets a level: then the session's current level is given, since a handler
  cannot unset a level;
- a stored value that cannot be read (a file, a session entry, the defaults file)
  is a fault: nothing is given to Pi, so `settings.json` alone decides, and the
  badge and the status pane show the fault with the place it was read from. The
  badge follows every reading of the layers: a threshold check, a command, and
  the opening of either pane. A session entry cannot be removed: the session's
  layer is read from the newest entry back until every field is decided, so
  setting or inheriting all four (`at`, `limit`, `thinking`, `keep`) in that
  session ends the reading before the faulty entry. The settings pane does not
  open under a fault; the commands do the repair.

The 750k threshold of the 1M-window models therefore holds only in a process
that loads this extension; the summary limit of `settings.json` holds in every
Pi process.

## Status pane

```text
── Compaction ───────────────────────────────────────────────────────────────────────────────────── ok · next at 750k ──
  State          ok · last 2h 14m ago · 12 on this branch
  Context        412k / 1M tokens · compacts at 750k
  Last           threshold · 10m24s · 781k in → 66.4k out (25.4k thinking) · $8.90
  Summary        model text 83k of 120k characters · file lists 11.1k · 52% of the model's output limit

  Compact at     750k tokens (75% of the window) · session override
  Summary limit  30k tokens (120k characters) · global
  Thinking       the session's level (max) · default
  Keep recent    20k tokens · default

  Branch         12 compactions · 1 failed attempt · 1 aborted · 1 cut-off retry
  Spent          $111 on summaries · $20.05 on failed attempts · 53m56s compacting
  Summary size   31.1k characters at the first · peak 222k · 94.1k now
────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
↑↓ scroll  d details  esc close
```

- `State`: `ok`; `last automatic attempt failed` with the reason while an
  automatic (threshold or overflow) attempt failed and no compaction was stored
  since; `settings fault`; `automatic compaction off` when `settings.json`
  disables it.
- `Next` appears after a failed threshold attempt: the context size at which Pi
  resumes automatic attempts. It is what the failure event said, kept in memory
  and dropped on a success, a model change, a new session or a branch change, as
  Pi drops its back-off; it is not shown after a restart.
- `Last` (or `Failed`, `Aborted`) is the newest attempt: trigger, duration,
  tokens in (input, cache read and cache write) and out, cost.
- `Summary` compares the text the model wrote with the limit, since the limit
  applies to it; the file lists Pi appends are counted apart. The last part is
  the share of the model's output limit that the compaction which wrote this
  summary used: exact when it was one request, otherwise
  `at most N% … in one request`, because Pi reports the sum of a compaction's
  requests. The row describes the stored summary whatever was attempted since;
  a compaction without a record has no share, since its model is not known.
- "Compact at" names its source: `session override`, `project override`,
  `global`, `settings.json`, `default for <model id>` (the defaults file) or
  `default`.

`d` shows every attempt on the branch, newest first, and the settings in force
with their files. At a narrow width the table drops secondary columns whole and
names them (`hidden at this width: thinking, trigger`); number, time and result
stay. A dot is a value that was not recorded.

## Records

One custom session entry (`ponygirls.compaction.attempt`) per compaction attempt
the extension sees, written when the attempt ends: start and end time, trigger
(`manual`, `threshold`, `overflow`), outcome (`ok`, `failed`, `aborted`), stop
reason, cut-off retries, usage, context size before, model, thinking level and
settings in force, whether the turn was split, the new summary's sizes (model
text and the lists Pi appended), the context size at which automatic attempts
resume, Pi's error text cut at 300 characters, and for a success the id of Pi's
compaction entry. A record holds no summary text and nothing of the conversation.

- An attempt begins with `session_before_compact`. A failure Pi announces with
  no such beginning is Pi refusing or giving up before any summary was asked
  for (`/compact` with nothing to compact or right after a compaction; overflow
  recovery that already used its one compaction): it is not an attempt, leaves
  no record, and changes neither the counts nor the badge. Pi shows its own
  line for it. The same holds for an attempt that an extension loaded earlier
  cancels before this one sees it begin; a cancelled or aborted attempt that
  did begin leaves one `aborted` record. A success is recorded with or without
  a beginning.
- Statistics are computed from the branch. Compactions made before the extension
  was loaded come from Pi's `compaction` entries, which hold no trigger, no
  duration and no failed attempts.
- A success is recorded for the compaction entry Pi just saved: the newest
  `compaction` entry on the branch when the success is announced. The event's
  own entry is not relied on, since Pi finds it by equal summary text and gives
  the first such entry, an older one when two summaries are the same text. If
  the two differ in their summary text, the extension warns and records nothing.
- The record of a success follows Pi's compaction entry. Pi's `/compact` then
  answers "Nothing to compact" instead of "Already compacted" when repeated at
  once, as it does after any other entry.

## Badge

`🗜️ failed` on the editor's bottom border while the last automatic attempt on the
branch failed, `🗜️ settings fault` on a fault; no badge otherwise. It comes from
the records and survives a restart.

## Tests

`node --test tests/*.test.mjs` with the SDK and the shared packages linked into
`node_modules` (see the flake check `ponygirls-compaction`). `host.test.mjs` runs
real Pi sessions against a scripted provider; nothing leaves the process.

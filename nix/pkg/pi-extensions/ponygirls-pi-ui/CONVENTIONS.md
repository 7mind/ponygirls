# Interface conventions

Rules for every pane, badge, transcript line and command-line tool in this
repository. They exist so the tools read as one product. `@ponygirls/pi-ui`
implements the pane parts; use it instead of formatting by hand.

## Panes

- **Identity survives narrowing.** When the terminal is too narrow, drop or
  shrink secondary columns. Never drop or squeeze the column that says *which*
  row this is (provider, model, agent, task) or *how it is doing* (state).
- **Never clip a column.** A cell is shown whole or its column is dropped; no
  `│...`. Name what was dropped on a dim line: `hidden at this width: Login, Plan`.
- **State before provenance.** First line or column answers "is it on, is it
  working". Where a value comes from (default, global, file path) follows.
- **Zeros stay quiet.** Zero in a table is a dim `·`. A status line lists what
  is non-zero; "none this session" replaces a row of `x: 0`.
- **Colour means state, nothing else**: `stateColor` — ok, running, attention
  (needs the user), error, settled. Secondary text is `muted`; structure
  (rules, headers, separators) is `dim`.
- **Numbers**: counts `formatCount` (`115,173`); token and other large amounts
  `formatCompact` (`12.3k`, `8.7M`, `1.24B`); money with thousands separators
  (`$12,840`); durations `3s`, `2m14s`, `1h05m`; past times relative
  (`formatAgo`: `2m ago`, `3h 5m ago`) with the absolute time in the detail;
  sizes `formatBytes` (`307 MiB`); paths `homeRelative` (`~/…`); long ids
  `shortId` (8 characters) unless the user has to copy them.
- **No standing disclaimers.** Explain a limitation where it applies (an
  untrusted project, a failed write), not on every render.
- **Empty state**: one sentence that says how to get content
  (`No goal. /goal <objective> sets one.`).

## Key hints

- Built with `keyHints` from `KEY`, `HINT` and `ctrlKey`: `esc`, `tab`,
  `space`, `⏎`, `↑↓`, `←→`, `PgUp/PgDn`, `^S`.
- `esc` closes a pane or goes back one level, everywhere.
- The action names what pressing the key does (`m hide models`), not the mode
  the pane is in.
- Show only keys that apply to the current selection and state.
- Aliases (`q`, `j`/`k`, Home/End) may stay bound; they are not advertised.
- Return an `InlinePane` from an extension-owned inline pane factory. Its
  `capturesViewportInput` is `true` for local paging, `false` for transcript
  paging, or a getter when it depends on the current mode. Set it on the
  component Pi focuses, not on a layout child. Focused overlays already own
  viewport input.
- If scrolling or changing the selection resizes a pane, open it with
  `CustomViewToggle("fullscreen")` (or `ScopedSettingsView("fullscreen")`
  for settings). Pi gives the pane all space above the prompt and status dock.
  The pane keeps focus initially; F6 or a prompt click switches focus without
  closing it or losing draft edits. The ordinary editor returns on close.
  Leave stable inline views and short pickers as they are.

## Commands

- Description: what the command is for, at most 60 characters, no syntax.
- Syntax lives in argument completion (`completeArgument`).
- A command with no arguments shows its pane or status, not its help.

## Badges

- One place per badge: `BORDER_ORDER`, passed as `setWidget`'s `order`.
- Use `borderBadge` for the padded form. At 120 editor columns or more it
  tints each chip by state: quiet from the theme border (soft blue in the
  built-in themes), working from its accent, amber for attention, red for
  errors, and green for an explicitly healthy reading. Labels and shortcuts
  stay readable on the chip; the chip does not reuse tool backgrounds. If a
  needed colour is a terminal-defined 16-colour index, retain the normal ink
  without guessing a fill.
- Below 120 columns, keep the plain form. Provide `borderBadgeCompact` for
  tight slots at any width; Pi can then drop wide details instead of clipping
  a label or key hint.
- A service that is only on or failing takes `borderIndicator`: its glyph alone
  on the quiet chip, on the red chip while it cannot do its work. Where no chip
  is drawn, a red `!` follows the glyph (`borderIndicatorCompact` in tight
  slots), so the failure never rests on a fill alone.
- A badge with nothing to show is taken off the border
  (`setWidget(key, undefined)`), not drawn empty: an empty badge still costs
  its neighbours a column.

## Overview entries

An extension with a pane, settings or a state worth a look offers one entry to
the `/pony` overview: `providePonyEntry(pi.events, entry)` in its factory. The
overview lists what answers; neither side imports the other.

- **Place**: `PONY_ORDER`. The hundreds are groups: what works for the user or
  waits for the user, what shapes the session, reference panes.
- **State text**: lower case, at most about 40 characters, state first and
  where it comes from second, joined with ` · ` (`on · 3 objectives`,
  `off · global`, `2 running · 1 asks you`).
- **State**: the worst that applies, classified as the extension's badge and
  status pane classify it: `error` (failing, or holding something failed that
  needs repair), `attention` (something waits for the user), `running` (work
  in progress now), `ok` (on and healthy), `settled` (off, not configured,
  finished, nothing to report).
- **Facts**: one group of at most four, with the labels and wording of the
  extension's own pane. The rules for panes above apply: zeros stay quiet, no
  standing disclaimers, an empty state says how to get content.
- **Actions**: the extension's own slash commands, each doing what its label
  says when sent as written, also while the row says the extension is at work.
  `PONY_ENTER` opens the main pane, `s` the settings beside it; other panes
  take a lower-case letter, a digit or `?`. An extension whose only pane is its
  settings opens them with `PONY_ENTER`. A command that only prints a notice is
  no action: the overview covers the transcript, and the entry's facts are the
  place for what it says. An entry whose actions depend on its state returns
  them with its summary (`actions`): they replace the entry's own list while
  that summary stands, and the entry's own list is what remains when the
  summary cannot be read. A label names what the key does now (`p pause
  uploads`, and `p resume uploads` once they are paused).
- **`summary` is cheap**: it is called about once a second while the overview
  is open. It is synchronous and costs about a millisecond at most: what the
  extension holds in memory, what its status command already reads from small
  files, a few questions to its own store. It starts no process, makes no
  request, arms no timer and reads no log or session file. The
  session in memory counts too: `getEntries()`, `getBranch()` and pi's
  `getContextUsage()` copy tens of thousands of entries in a long session. A
  value derived from them is kept and derived again only after the session
  changed: in a `SessionMemo` of `@ponygirls/pi-settings`, or by a reader that
  folds only what was appended.
- **`summary` has no effect of its own**: what it calls may do what the
  extension's badge or status refresh already does on its own schedule (expire
  what is past its deadline, notice a changed settings file), and nothing else.
- **A condition is a state, not a throw**: off, not configured and nothing yet
  are states. `summary` throws only when the extension cannot report at all;
  the overview then shows `status unavailable` with the message.

## Transcript

- One line per event the user cares about; detail expands with ctrl+o.
- Bookkeeping that changes nothing visible is not rendered.
- A notice starts a model turn only when the model can act on it.

## Command-line tools

- `--help` and `-h` print to stdout and exit 0 before any credential,
  network or environment check.
- Usage errors: exit 2, one stderr line `tool: what is wrong`, then
  `Try 'tool --help'.`
- Arguments are validated before any side effect.
- Text for people by default; `--json` for programs; diagnostics on stderr.
- Tables follow the pane rules above: identity and state columns stay.

# Notes for the builder of the pane `/session-index` (unit X4)

From the agent that built the search settings panels and the pane `/recall`, on 2026-12-06. Paths are under
`nix/pkg/pi-extensions/` unless they begin with `docs/` or `debug/`; "from memory" marks what was not checked.

## 1. The parts, and the pane to copy

- **Facts pane**: `FactsView` (`ponygirls-pi-ui/src/facts-view.ts:141`), a `ReadOnlyBodyPager`: you give it a title,
  a state and `facts: () => groups`. Best model: `ponygirls-context-archive/index.ts:113` with the facts built in
  `src/hybrid-panes.ts` (`hybridFacts`, `hybridNote`); second model `ponygirls-historian/src/presentation.ts:171`.
- **Scoped settings pane**: `ScopedSettingsView` (`ponygirls-pi-ui/src/scoped-settings.ts:784`) draws;
  `ScopedSettingsController` (`ponygirls-pi-settings/src/scoped-settings.ts:625`) holds values, scopes and saving.
  Best model: `ponygirls-context-archive/src/settings.ts:70-137` (two controllers, `newArchiveSettingsView`), and
  `registerContextArchiveWithPanes` in its `index.ts` for how ports are passed in so tests can script them.
- **The closed row** (a setting that only the global tab may change): a field's `closed` member in the
  controller (`ponygirls-pi-settings/src/scoped-settings.ts:113` by scope, `:254` resolved), drawn by the view
  (`ponygirls-pi-ui/src/scoped-settings.ts:725`). The reason is one sentence shown on the row, as in
  "One switch for the whole account: set it on the global tab." A draft of a field that closes is kept and not
  previewed.
- **The selection dialog**: `ctx.ui.select(title, options)`, as in `ponygirls-historian/index.ts:142` and in the
  mock of this design (`mock/index.ts` beside this file, for `Activity indexed`).
- **Opening and closing a pane**: `CustomViewToggle` (`ponygirls-pi-ui/src/custom-view.ts:19`). Model:
  `ponygirls-recall/src/pane-command.ts` (`registerRecallPane`): the command toggles; `session_shutdown` and
  `session_start` are subscribed only while a pane is open and unsubscribed in `finally` (`pi.on` returns the
  unsubscribe function).
- **A table with tabs and a legend**, if needed: `ponygirls-recall/src/pane-view.ts` (`RecallView`).

## 2. Text outside the terminal interface, and the `/pony` entry

- `ponygirls-recall/src/pane-command.ts`, the handler's `say`: where `ctx.hasUI`, `ctx.ui.notify(text, level)`
  (an RPC client gets it); else `write(text + "\n")`, with `write` a parameter that defaults to
  `process.stdout.write`. The precedent is `ponygirls-pony/index.ts` (`ponyOverview(write)`).
- Pi drops notifications in print and JSON runs. What an extension writes to the process output there arrives on
  the standard error; the standard output is kept for the model's answer. `/context-archive` and `/historian`
  only notify, so `pi -p` shows nothing for them: a reviewer blocked that for `/recall`.
- The entry: `providePonyEntry<ExtensionContext>(pi.events, { id, title, glyph, order: PONY_ORDER.…, actions:
  [{ key: PONY_ENTER, label, command }], summary: ctx => … })` (`ponygirls-pi-ui/src/pony.ts:236`). The summary
  must not run at registration; the overview catches a summary that throws. The list of packaged entries in
  `ponygirls-pony/tests/extension.test.ts` is not exhaustive and is not yours.

## 3. Driving real panes in a fixture account

- **Start from** `evidence.sh` beside this file (the newest: real extensions, RPC and print runs, expected text
  per step) with `evidence-page.py` and `crop.py`. For keys in a scoped settings pane (tabs, change, `^S`, Esc)
  read `docs/drafts/20261206-0400-search-settings-panels/evidence.sh`. `capture.sh` only renders the mock.
- **Helpers**: `ansi2png.py` and `fake_openai.py` are in the appendix of the skill `tui-visual-review`; my copies
  are git-ignored (`debug/recall-panes/`, my worktree only), so write them out again.
- **Account**: `run=$(mktemp -d "$XDG_RUNTIME_DIR/…")`; `HOME=$run/home`; agent directory `$run/home/.pi/agent` with
  `settings.json` (`{"theme":"dark"}`) and `models.json` naming a provider `scripted` at `http://127.0.0.1:PORT/v1`.
  Pi and the extensions: `nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent'`.
- **Launch**: `env -i` with only `HOME`, `PATH`, `LANG`, `COLORTERM`, `TERM`, `XDG_RUNTIME_DIR`,
  `PI_CODING_AGENT_DIR` and `PI_OFFLINE=1`, then `pi --offline -ne --no-mcp --no-skills --no-context-files
  --no-prompt-templates -e EXT… --provider scripted --model scripted --approve`. The prompt `CALL tool {json}`
  makes the scripted model call that tool; its turn ends with the text `done`.
- **tmux**: a private server (`tui-tmux -S $run/server.sock`), one window started with `sleep 86400`, then
  `respawn-pane -k` with the launch script. Options that matter: `status off`, `default-terminal tmux-256color`,
  `extended-keys on`, `extended-keys-format csi-u`, `remain-on-exit on`. Keys: text with `send-keys -l --
  '/command'`, then `Enter`; named keys as `Tab`, `Escape`, `C-s`, `C-d`.
- **Capture**: `capture-pane -p -N` for text, `capture-pane -p -e` for the styled screen that `ansi2png.py` draws;
  `crop.py` cuts the pane out. Wait for the text a step must show, in a bounded loop, before capturing: a pane
  read before it was drawn is the old screen. Widths: `resize-window -x 100` and `-x 60`, each a run of its own.
- **A state that needs a real extension's files**: write the files as that extension's own test fixture writes
  them. `evidence-journal.mjs` copies the packaged Historian beside a `node_modules` and calls its
  `tests/recall-fixtures.mjs`; `evidence-hook.ts` is a second extension that refuses a nested call while a file
  exists. For the session index: let the real worker index fixture session files, or write its catalogue with its
  own test fixture; do not hand-write a catalogue.

## 4. Traps

- The first Enter after a command with an argument may only accept the completion: if the expected text is not
  there after 2 s, send Enter again (function `command` in `evidence.sh`).
- A turn's end cannot be counted on the screen (scrollback): count `"text":"done"` in the fixture's session file.
- `pi -p` waits for its standard input: run it with `< /dev/null`; from Node, call `.stdin.end()` on the child.
- My first test helpers addressed "the pane opened last": Escape went to a closed pane and the command was awaited
  for ever. Address the pane you mean, and fail after 10 s instead of waiting (`ended()` in the tests below).
- A reviewer blocked a layout that followed the content: at 60 columns the confirmed layout must hold whatever the
  rows contain. `/recall` has a fixed rule (`NARROW_BELOW = 80`); test both widths with the real names.
- A long value breaks a table: columns are dropped whole and named (`hidden at this width: …`), never cut;
  where the title cannot hold the tabs and the summary, the summary goes on a line of its own.
- A state of two words wraps apart: join it with a no-break space (`\s` matches it: tests use `/[ \n]+/`).
- A reviewer blocked a legend that did not define a word the pane can show: every state word has its sentence.
- Where the code's truth and the brief's words differ, a reviewer blocks: ask the coordinator for an amendment
  early (`send_message` with `request_reply`) and go on with the rest meanwhile.
- Read state inside the pane's factory, not before the toggle, or the command given again cannot close a pane
  while the reading fails. A failed reading at opening is an error notification; later it is said in the pane.
- The commit hook refuses the Manure host name in a committed file: commit artifact ids only; the URL goes in
  the report. `manure upload --json` prints `artifact_id`; check with `manure search` before uploading twice.
- Flake builds see tracked files only: `git add` before `nix build`. The Nix sandbox has no `XDG_RUNTIME_DIR`:
  the checks set it to `$TMPDIR/runtime`. Pi's own program runs there without a model: `node <sdk>/dist/bundle/
  cli.js … -p '/command'` (the path is `bin.pi` of the SDK's `package.json`); it warns about models and exits 0.
- The figures in the value list of `Activity indexed` are counted on the host by the worker (the owner's answer
  Q490), not fixed text as in the mockup.

## 5. What the tests of a pane assert, by file

- `ponygirls-recall/tests/pane.test.mjs`: the pane on a scripted `pi` (a proxy that throws on any member the
  extension may not touch; registration must do nothing) whose `ui.custom` calls the factory at once. Rendered
  lines at 60 and 100 columns compared as whole arrays (`lines(pane, width)`), and a `table()` helper that reads
  rows as cells. Each state of a row for exactly its condition; 300 generated rounds against the code the pane
  must agree with; `inspect(pane)` searched for text that must not be kept; every key and click leaves the state
  as it was; a fault at opening and while open; what is subscribed after each way of closing; the text outside
  the terminal; the overview entry; a real Pi session; and Pi's own program run with `-p`.
- `ponygirls-context-archive/tests/hybrid-panes.test.mjs`: a scoped settings pane and a facts pane over scripted
  ports: rows and notes in each state, a change and `^S` saving to the right scope, a refused save (a managed
  file that is a link into the Nix store; a faulty file), the closed row on the session and project tabs, and
  that what a pane holds is released (`process.getActiveResourcesInfo()` before and after).
- `ponygirls-historian/tests/recall-meaning-pane.test.mjs`: the same pattern for one fact of a facts pane.
  `scoped-settings.test.ts` in `ponygirls-pi-settings/tests` and `ponygirls-pi-ui/tests`: the closed row.
- Each test was shown to fail without what it guards: a script changes a scratch copy of the extension, laid
  out as the flake check lays it out under `$XDG_RUNTIME_DIR`, before the suite runs. Reviewers ask for this.

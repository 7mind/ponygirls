# Unit X4: the panes `/session-index` and `/session-index settings`

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

The session index (`nix/pkg/pi-extensions/ponygirls-session-index/`, units X2 and X3) is installed and switched
off. It is switched on by files that only a README names, and nothing shows what it holds, what it still has
to read, who keeps it or why it stopped. The owner confirmed the design of its two panes (inbox Q490:
"Confirmed as proposed, with the figures in the value list counted on the host instead of fixed text."). The
design is section 4 of `docs/drafts/20261206-1300-recall-and-session-index-panes.md`, with section 1 ("The
panes the session index follows"), section 5 (what is display and what is new) and section 6 (rejected).
The mockup's sources stand beside that note (`mock/index.ts` draws both panes with the real `FactsView` and
the real `ScopedSettingsView`); `builder-notes.md` there, if present, is the notes of the agent who built
the two earlier panes: the parts, the scripts that drive a real pane, and the traps.

## What is fixed

The design note decides how the panes look and what each row and fact says. Below is what the note leaves
to the unit, and what the owner changed.

1. **Commands.** `/session-index` opens the status pane and `/session-index settings` the settings pane, as
   the Historian's commands do. Outside the terminal interface each gives its rows as plain text (as `/recall`
   and `/pony` do). The `/pony` overview gains the entry `Session index`.
2. **The row `Session index`** is the shared switch of three scopes that `src/settings.ts` already reads
   (`sessionIndexSwitch`), with its rule for a project (an untrusted project's file is never opened; a file
   that is a link is not the project's own). The pane writes the three places the README names, in the forms
   it names. The description says what on means for the account, in the note's words.
3. **The row `Activity indexed`** is the account's setting that `indexedSetting` reads: values `main sessions`
   (the default), `every session`, `none` for the three values of `SETTINGS`; closed on the tabs session and
   project with the note's reason; Enter opens Pi's selection dialog. Saved, it writes
   `{ "version": 1, "indexed": … }`; set back to the default it removes the file; a file that is a link is
   shown as managed and never written; a file that cannot be read shows the reader's reason and is not
   overwritten without the user choosing a value. These are the rules of the row `Hybrid search` of the
   context archive (`../ponygirls-context-archive/src/hybrid-panes.ts`); follow them.
4. **The figures of the value list are counted** (the owner's change). Each value shows the text it indexes
   on this host, from the catalogue's `textSeen('main')` and `textSeen('subagent')`: the conversation of both
   for `none`, with the activity of the main sessions for `main sessions`, with all activity for `every
   session`. They are what the worker has seen in the files read so far: where files wait, the list says of
   how many files the figures are (`counted in 3,180 of 13,055 session files`); where no catalogue exists or
   nothing was read, each value reads `not measured yet`. No size on disk and no time to build is shown for a
   value that is not the current one: nothing on the host has measured either. The mockup showed a time; say
   in your report that it is gone and why.
5. **A saved change takes effect at once in this session**: the tool is offered or withdrawn and the worker
   started, told or stopped by the one function that does so today (`reconcile` in `index.ts`), called after a
   save; no second path. Other sessions follow at the end of their next turn, as now; the pane says so where
   the note has room for it, or the README does.
6. **The status pane's facts** are the note's, each from what the catalogue or the directory holds when the
   pane opens (`Catalogue`: `files()`, `progress(setting)`, `lease()`, `setting()`, `failure()`, `textSeen`;
   the size of the files under the root). A figure the catalogue does not hold is not shown: the note's
   `removing: 3.1 GB of 7.7 GB left` becomes what `progress` has (files and bytes still to read, files whose
   activity is to be removed). `first build` is the state before any pass has ended under a setting. `idle`
   is the worker's `waiting`. "This process" is the worker this session started.
7. **Off reads nothing and makes nothing.** With the switch off for the session the status pane shows `State`
   and `Switch` only, opens no catalogue and no index, and creates no file or directory (`openCatalogue`
   makes the root: do not reach it). The same where the switch is on and no catalogue exists yet: say so in a
   fact; make nothing.
8. **Opening a pane never holds the session.** Say what the longest time is that opening either pane can keep
   the session's process busy: measured on a catalogue of the host's size (below), and argued for a catalogue
   that another process is writing. If it can pass 200 ms, read through a process of its own under a bound, as
   the tool's questions are (`src/asking.ts`), and show `not read in time` in place of the facts.
9. **Nothing a model reads changes**: the tool's description, parameters and answers are the same bytes, and
   a test says so.

## Tests

- Rendered rows of both panes at 100 and 60 columns, for each state of the note's list (off; first build; up
  to date; another process holds the lease; a change of the setting being carried out; a failure), from
  catalogues that the real worker made over session files of the test (use the extension's test support); a
  state the worker cannot be held in is made through the `Catalogue`'s own methods and named as such. Each
  figure asserted against an independent count of the files.
- The settings: every scope's save and removal; an untrusted project (no file opened, the row says why); a
  link; a file of another form; the closed row; the selection dialog's three lines with counted figures, with
  figures of a part of the files, and with `not measured yet`.
- 5: after a save in a real session the tool's exposure and the worker are what the setting says, without a
  turn in between.
- 7: with the switch off, and with it on before any catalogue, the agent directory is the same set of files
  before and after both panes were opened.
- The text of both commands in a print run.
- Each test fails without what it guards; for three of them say how you know.

## Evidence and trial

- **The real panes, driven**: a fixture account (never the owner's `~/.pi/agent`), the real bundle, a real
  worker over fixture session files, a private tmux server at 100 and 60 columns: each state of the status
  pane, the settings pane on each tab, the selection dialog, a refused save, both commands in a print run.
  The captures as text and pictures, with a page, on Manure (public; tags `evidence`,
  `series=session-index-pane`); commit the scripts and the artifact's id, never the Manure host's name (a
  commit hook refuses it).
- **Numbers on the host's own sessions** (the campaign's rule for the owner's files: numbers only, nothing
  copied, the index in a private `mkdtemp` directory under `$XDG_RUNTIME_DIR`, removed afterwards, the worker
  at its lowest priority; the build takes about half an hour, start it early): under the default setting,
  the three counted figures against the census (`session-census-results.md`: about 0.5, 2.1 and 10 GB of
  text); the time to gather each pane's facts on that catalogue, median and longest of 20; the status facts
  as numbers. Say what the host's load was.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-session-index/`, the entry in the `/pony` overview's list, the
  check's wiring in `flake.nix` if needed, your scripts under `docs/drafts/20261206-1300-…-panes/`. The shared
  packages `ponygirls-pi-ui` and `ponygirls-pi-settings` only where a part is missing, and then say what.
- The base of the unit is the main line commit that your task message names. Another unit (X3b) changes
  `src/parts.ts`, the answers' texts and the README of the same extension now; the coordinator tells you
  when to merge it. Keep your change of `index.ts` and of the README to your own places.
- A checkpoint commit before any long run and at least every fifteen minutes; every run bounded; no push.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-session-index`, `ponygirls-pi-ui`, `ponygirls-pi-settings`, `ponygirls-pony`,
  `ponygirls-context-archive`, `ponygirls-recall`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 450 words)

The head commit; what the note left open and what you chose (each in a line); the facts and rows whose
words differ from the note, with the reason; the figure of 8 and how a pane reads; the numbers of the trial;
the Manure artifact's id; the checks with exit codes and the case count; what you did not verify, and
whether you looked at the pictures or at their text only.

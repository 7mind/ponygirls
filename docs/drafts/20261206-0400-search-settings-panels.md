# Search settings in the panes: what exists, and a proposal to confirm

Status (2026-12-06): implemented. The owner looked at the mockup and answered: "Confirmed as proposed, with all six
defaults." So the proposal below, with the proposed answer to each of its six questions, is what was built. Where
the implementation differs from the text, or had to choose where the text says nothing, the last section says so.
The text below is the proposal as the owner confirmed it and is otherwise unchanged; its "today" is the state before
the implementation.

The owner had decided: "Merge the mode with its switch off: it ships dormant (no change by default) and can be
switched on per account for trials.;; add corresponding settings into the TUI panels". The first half was done in
commit 3ff457ff8; this note prepared the second half, as `~/.pi/agent/AGENTS.md` asks for an interface change.

The mockup is the Manure artifact `1daf0d5ad124e0d49cd3f7471a7b35c7` (public, no expiry; tags `mockup` and
`series=search-settings-panels`). Its address is that id under `/view/` of the Manure instance. The address is not
written here: the repository's commit policy refuses a word of the instance's host name. It is in the report of
the task, and `manure info 1daf0d5ad124e0d49cd3f7471a7b35c7` prints it.

All paths below are under `nix/pkg/pi-extensions/`.

## What exists

### The two modes

- **Context archive** (`ponygirls-context-archive/`, tool `context_recall`). `find` has a mode `hybrid` only in a
  session whose start found `{"version":1,"enabled":true}` in `context-archive-hybrid.json` of Pi's agent directory.
  `readHybridSwitch` (`src/hybrid.ts`) gives off for no file and for `enabled: false`, on, or faulty with a reason;
  it reads through a link, since Home Manager writes files as links. `startHybrid` (`index.ts`) asks it in the
  handler of `session_start` and nowhere else. With the switch on, the session's `ArchiveHybrid` reads the embedding
  service from `search-defaults.json` (the engine's `readSearchSettings`) once, at the first completed boundary that
  has archives or at the first hybrid `find`.
- **Historian** (`ponygirls-historian/`, tool `historian_recall`). `find` has a mode `hybrid` whenever
  `search-defaults.json` names a service. `index.ts` reads the settings once in the handler of `session_start`,
  keeps a `JournalHybrid` or the reader's reason (`settingsFault`), and offers the ranking tool or the plain one.
  There is no switch. A request to the service is made only inside a hybrid `find`.

### What the panes show of them today

Captured from the real panes at 100 and 60 columns (section 1 of the mockup).

- `/context-archive` opens `archiveStatusView`, a `FactsView` with the facts State, Context, Thresholds and
  Settings. None names the mode. Its complete text behind `d` (`statusText`) ends with `Hybrid search: …` only in a
  session whose switch is on, or `Hybrid search: off; context-archive-hybrid.json is faulty: …` for a faulty file.
- `/context-archive settings` opens the shared `ScopedSettingsView` over `createArchiveSettingsController`
  (`src/settings.ts`): two rows, `Automatic context archival` and `Archive watermarks`.
- `/historian` opens `historianStatusView` (`src/presentation.ts`), a `FactsView` in two groups. None of its facts
  names the mode. The complete text ends with the status line of the index, to which `meaningClause` adds
  `Search by meaning: …` on a host with settings, and nothing on a host without.
- `/historian settings` has four rows; none is of the mode.

### What a settings row is

`ponygirls-pi-settings/src/scoped-settings.ts` and `ponygirls-pi-ui/src/scoped-settings.ts`.

- A pane has three tabs, session, project and global (Tab, Left, Right). A row is a field of the extension's values:
  a marker (`[x]`, `[ ]`, or a pencil for a value), the label, HERE (the value set on this tab, or `inherit`),
  EFFECTIVE (the resolved value and the layer it comes from: session, project, global, managed, default), and a
  note from the extension's `inactive(key, effective)`.
- Space or Enter toggles a boolean row, which stages the change; `r` stages inheritance; Ctrl-S saves the selected
  tab through the extension's `adapter.apply(scope, changes, signal)`; Esc discards. Under the rows the pane shows
  the description of the selected row, its note in full, and where the tab is stored (`Saved to …`). A field may
  name a file of its own for a tab (`targets`).
- The controller knows no field that exists on one tab only, and no field that cannot be changed.

### Precedents followed

On/off rows:

- The archive's own `Automatic context archival` (`scopedBooleanField`).
- The Historian's `Chronicle upload` (`ponygirls-historian/src/settings-view.ts`): its global value is stored in a
  file of its own (`targets.global`), its description changes with the state of what it depends on, and its note
  says what it still needs (`needs a destination`, `upload settings unreadable`).
- Codegraph's `Automatic prep & routing` (`ponygirls-codegraph/settings.ts`): a note for a condition from outside
  the pane (an environment variable of the launch).
- Compaction (`ponygirls-compaction/src/resolve.ts`): values of the host's configuration stand in the layer
  `managed`, and EFFECTIVE names it.

Read-only status rows:

- The facts of a `FactsView`: the archive's `State`, the Historian's `Chronicle`
  (`upload off · no destination · default · idle`), with a state colour per segment; an error has a fact of its own.
- Read-only values inside a settings description (the Historian's `Configured journal root (read-only): …`). The
  settings pane has no read-only row.

## Proposal

As small as the owner's sentence asks: one row, two facts, one fact. The mockup shows the states at both widths,
except two rows of the first table that differ from a pictured one in their words only: `Saved off, session
started with it` and `On, search settings refused`.

### 1. Archive settings: the row `Hybrid search (experiment)`

A boolean row, third in the pane. Its value is the switch file, in the form that is read today; the file's name and
content do not change. States:

| State | Row | Under the rows |
| --- | --- | --- |
| Off, no file | `[ ]`, HERE `inherit`, EFFECTIVE `off · default` | the description, `Saved to …` |
| On, session started with it | `[x]`, `on`, `on · global` | the same |
| Saved on, session started without | `[x]`, `on`, note `not in this session yet: /reload` | the note |
| Saved off, session started with it | `[ ]`, `off`, note `this session keeps it until /reload` | the note |
| On, no embedding service | `[x]`, `on`, note `needs an embedding service` | names `programs.pi.search.embedding` |
| On, search settings refused | `[x]`, `on`, note `search settings refused` | the reader's reason |
| Faulty file | `[ ]`, `inherit`, note `switch file faulty` | the reason; saving a value replaces the file |
| The path is a symbolic link | marker of the value, HERE `·`, EFFECTIVE `on · managed` | set by the host; not written |
| Tabs session and project | marker of the value, HERE `·` | `One switch for the whole account: …` |

- On the global tab, set on or off and Ctrl-S writes `{"version":1,"enabled":true}` or `…false}`; `r` and Ctrl-S
  removes the file. The description says what the mode sends and to which host, and when a change applies.
- On the tabs session and project the row is closed: it shows the value, offers no key that changes it, and says
  where to set it. The pane opens on the session tab, so a row that could be staged there and refused at the save
  would fail in the commonest path.
- A symbolic link at the path is not replaced: the shared writer renames a new file over the path, which would
  put a file where Home Manager keeps a link. The value is shown in the layer `managed`.
- A faulty file leaves the mode off. The row recedes as the pane draws every switched-off row that has a note;
  the status pane is where the fault has a colour.

### 2. Archive status: the facts `Hybrid` and `Embedding`

A second group under the existing facts. The pane's title and the `/pony` overview do not change.

- `Hybrid`, always, state first:
  - `off · an experiment: /context-archive settings switches it on`
  - `off · context-archive-hybrid.json is faulty: <reason>` (attention)
  - `on · the embedding has not begun in this session`
  - `on · 412 of 530 passages embedded · 380 ready to rank`, with `· N not of this branch or of an original that
    verifies` when N is above 0, and `530 passages embedded and ready to rank` when nothing is left
  - `on · mode hybrid is refused` (attention) where no service is configured
  - `failed · <reason> · mode hybrid is refused in this session` (error)
  - `off in this session · on after /reload and in new sessions`, and the reverse
  - `· set by the host's configuration` at the end where the path is a link
- `Embedding`, only while the switch is on in the file or in the session: the host of the service; or
  `not configured · programs.pi.search.embedding names one`; or `settings refused · <reason>`; and
  `· the last request failed (<kind>)`.

### 3. Historian status: the fact `Hybrid`

At the end of the second group:

- `unavailable · no embedding service is configured (programs.pi.search.embedding)`
- `unavailable · the search settings are refused: <reason>` (attention)
- `available · <host> · not used in this session`
- `available · <host> · the last find was ranked · 3 passages pending`
- `available · <host> · the last find was refused (<reason>)` (attention)
- `failed · <reason> · refused until the next session` (error)

No row in the Historian's settings: see the alternatives.

## When a change takes effect

- The archive reads the switch once at each `session_start`: a new Pi, `/new`, `/resume`, `/fork` and `/reload`
  (Pi's `docs/extensions.md` names these reasons). A running session does not follow a change in either direction.
  Switched off, it goes on embedding at its boundaries until its next start. The row and the fact say so while the
  saved value and the session differ.
- The embedding service comes from `search-defaults.json`, which Home Manager writes from
  `programs.pi.search.embedding`. No pane changes it. The archive reads it once a session, the Historian once at
  each session start.

## What is new mechanism, and what is display

New:

1. Writing and removing the switch file from the pane, atomically, and telling a symbolic link apart so that it is
   never replaced.
2. The field in the archive's settings controller, with the switch file as its global layer, or as its managed
   layer where the path is a link.
3. In the shared packages: a field can be closed on a tab, with a reason. The controller refuses to stage it and
   gives the reason with the row; the pane draws a dot under HERE, offers no key for it, and shows the reason in
   place of the storage line. `prototype-panel.py` beside this note holds the six edits of the pane.
4. A read of `search-defaults.json` with the engine's reader when the settings pane opens, also while the switch is
   off, and when the status pane opens while the switch is on. It is a read of a local file and makes no request.
   Today nothing reads that file in a session without the switch.

Display only, from values the extensions hold:

- The notes of the row, and the fact `Hybrid` of the archive: what `readHybridSwitch` and
  `ArchiveHybrid.statusLine()` say today, given out as values instead of one sentence. The saved switch is read
  again when the status pane opens, to tell it from the session.
- The fact `Embedding`: the engine's `lastFailure`, and the host, which has to be kept when the settings are read.
- The Historian's fact: `settingsFault` and the state of `JournalHybrid` behind `statusClause()`, and the host.

## Alternatives rejected

- **The row on every tab, a save outside global refused.** No change to the shared packages, but the pane opens on
  the session tab: the first thing a user does there would be staged and then refused.
- **A full layered setting for the archive** (session over project over global). It would let one session try the
  mode. It needs the value in the session's records and in project files, whose readers of older versions refuse
  a member they do not know, and a session's own value would apply only after `/reload`. The owner asked for a
  switch per account. Offered as question 1c.
- **A dialog or a command of its own**, as `/historian chronicle settings` once was for the upload. The upload has
  since moved into the settings pane as a row with its own file; a second place for one switch is no gain.
- **A switch of the Historian's own.** Shown in the mockup as an alternative. It needs a fourth setting in the
  Historian's three stores with their validation, the tool chosen from the setting and the service together, the
  README and tests. It buys little: the mode sends nothing unless a model calls it. Offered as question 2b.
- **A row for the embedding service in a settings pane.** The service is the host's configuration; no pane can
  change it. It is shown where it is read-only: in the status panes and in the row's description.

## Open questions for the owner

1. Where the archive's switch can be set: (a, proposed) the global tab only, with the addition to the shared pane;
   (b) the same without the addition, a save outside global refused; (c) a full layered setting.
2. The Historian: (a, proposed) the fact and no switch; (b) also a switch of its own.
3. Should the session in which the switch is saved follow at once? (a, as the code is and as the mockup shows) no;
   (b) yes, in both directions, by doing at the save what a session start does; (c) only when switching off.
4. May the settings pane read `search-defaults.json` while the switch is off? Proposed: yes, when the pane opens.
5. A command beside the pane for print and RPC mode (`/context-archive hybrid on|off|inherit`)? Proposed: not in
   this step.
6. Words: the label `Hybrid search (experiment)`, the facts `Hybrid` and `Embedding`, and showing the host.

## How the mockup was made

The directory of this note's name holds the sources.

- `capture.sh` builds Pi 1.8.0 and the extensions from this checkout, makes an account under `$XDG_RUNTIME_DIR`
  (agent directory, home, project), starts a scripted model on the loopback interface, and drives Pi in a private
  tmux server at 100 and 60 columns. It needs `ansi2png.py` and `fake_openai.py` from the appendix of the skill
  `tui-visual-review`. It removes the account at the end. The real `~/.pi/agent` is not read; no embedding service
  is configured or called. Pi lists the two extensions under the store path of the built bundle.
- Today's panes are the real ones. For the two lines that today's status text has of the mode, the switch file was
  written by hand in that account, sound and then faulty.
- The proposed panes are drawn by the same Pi through `mock/index.ts`, an extension for the mockup only. It gives
  fixed values to the real `ScopedSettingsController`, to the real `FactsView`, and to `archiveStatusFacts` and
  `historianFacts` of the built extensions. Its settings pane is a copy of the shared one with the edits of
  `prototype-panel.py`; the controller's part of a closed row is stood in for by a wrapper in the mock.
- `crop.py` cuts the pane out of each picture; `page.py` builds the page.

Limits and what was not verified:

- The pictures were not looked at by the author, who cannot view images here. The plain captures of the same
  screens were read, the colour codes of a sample of rows were checked, and every glyph of the panes was found in
  the drawing font.
- A picture is tmux's grid of cells in DejaVu Sans Mono, not a terminal's pixels. The colours are Pi's built-in
  dark theme; the owner's theme was not read. The background is the drawing script's assumption.
- The mockup proves how the rows look, not that the mechanism works: no switch file is written by it.
- The Historian's status line with a configured service was not captured from a real pane; it is quoted from the
  code.
- At 60 columns the shared pane cuts the end of a row with an ellipsis and breaks a long path inside a word. Both
  happen today; the note is repeated in full under the rows. Not addressed here.
- Before the account existed, `pi --help` and `pi --version` were run once in the author's own environment, which
  loaded the installed extensions. No session, journal, setting or credential was read by the author or shown.

## As implemented (2026-12-06)

The six questions were answered as proposed: 1a, 2a, 3a, 4 yes, 5 no, 6 as shown. Where the implementation differs
from the text above, and what it chose where the text is silent:

Differences (the three marked "review" were asked for by the review of the implementation, on the same day):

- **`Hybrid`, switch off and the path a link.** The fact reads `off · set by the host's configuration`, without
  `an experiment: /context-archive settings switches it on`: the pane cannot switch a link on.
- **The dot of a closed row** is drawn `dim`, and `muted` while its row is selected. The prototype drew it `dim`
  always, which the shared pane avoids on the selection band (it is unreadable there).
- **The words for refused search settings are doubled in the fact.** The engine's reader words its reason `the
  search settings are refused: …`, so the fact reads `settings refused · the search settings are refused: …`. The
  reason is shown whole, as the reader gives it. The reader does not give out the part after the colon by itself;
  that would be a change of the engine.
- **The row's note can hold two parts** (review). The text gives one note a state. Where the switch needs
  something and the session also differs from it, the row says both, joined with ` · `: for example
  `needs an embedding service · not in this session yet: /reload`, or
  `switch file faulty · this session keeps it until /reload`.
- **The fact `Embedding` and the row's description speak of the settings file, not of the session** (review). The
  fact reads `search-defaults.json names <host>` where the text has the bare host. In a session that has read the
  file already it ends with `· this session keeps its earlier reading until /reload`, and a failed request is
  `this session's last request failed (<kind>)`. The description reads `… are sent to the embedding service of the
  host's search settings, which a session reads once, when it first needs the service. They name <host> now.`,
  with `They name none now (…)` and `They cannot be used now (<reason>)` for the two other cases. The mockup's words
  put the host of the file beside what a session does that may have read another file.
- **The Historian's fact after the text index failed** (review). It reads `failed · the search index failed in this
  session (<reason>) · refused until the next session`, also before a find of the mode was tried: the mode needs
  that index, and the tool refuses it with the same reason.

Chosen where the text is silent:

- **A hold.** After the service answers under another identity the engine refuses the mode for the session. The
  fact then reads `on · mode hybrid is refused: held for this session (<kind>) · <counts>`, with `on` in the
  attention colour. Without it the fact would read `on` in green while every hybrid find is refused.
- **A switch file that becomes faulty while the session has the mode on.** The fact keeps what the session does
  and ends with `off after /reload and in new sessions · context-archive-hybrid.json is faulty: <reason>`.
- **Inheritance on a faulty file.** The row has no value there, so `r` is not offered. Saving a value replaces the
  file; after that `r` removes it.
- **The switch and another row saved together on the global tab.** The switch is written first, then the
  archive's own settings. If the second write fails the first stays, and the pane says, as for every failed save,
  that storage may already have changed.
- **A link that appears between the look at the path and the rename.** The write looks at the path just before it
  writes; the two are not one step, and the rename would then replace the link. A link that is there when the save
  begins is never touched.
- **A link that appears while a change is staged.** The save is refused. The row then shows the link's value as
  `managed`; the staged change is kept and not previewed, so the row reads `· •` and `^S save` stays offered until
  Esc discards the draft. For this the shared controller leaves the draft of a closed field out of its preview.
- **Which settings the fact `Embedding` shows.** Those that `search-defaults.json` holds when the pane opens. An
  archive session reads the file itself once, when it first needs the service (at its first boundary with archives
  or its first hybrid find), and never while its switch is off. What it read then and what the file holds now can
  differ until the next start; the fact says so (see the differences above).
- **The Historian keeps the host name.** Its ports keep the host name of the service, in memory, from the session's
  one reading of the settings, and nothing else of the configuration. It is new state that exists only for the
  fact; nothing reads it but the pane, and nothing is stored.
- **The Historian's fact before the session has read the settings.** The pane has no fact `Hybrid` until then.
- **The Historian's fact between the opening of the engine's half and the end of the first find.** It reads
  `available · <host> · opened`, the word the status line has for that state.
- **Outside the TUI.** `/context-archive settings` says what it said (`… requires interactive TUI mode.`) and reads
  nothing.

In the shared packages a field has the member `closed` (a sentence per tab), and a row carries the sentence for the
selected tab. Without the member nothing changes for any pane.

How it was checked: the tests `tests/hybrid-panes.test.mjs` of the context archive and
`tests/recall-meaning-pane.test.mjs` of the Historian, and the tests of a closed row in the two shared packages.
The real panes were then driven in a fixture account at 100 and 60 columns by `evidence.sh` beside this note
(`evidence-page.py` builds the page). The captures of the code at commit f64b2fcf4, after the corrections of the
review, are the Manure artifact `7a8ff80784b39ab905498870d7cef405` (public, no expiry; tags `evidence`,
`series=search-settings-panels`, `supersedes=1daf0d5ad124e0d49cd3f7471a7b35c7` and
`supersedes=9c08b6266eef73ba338297a741e925e4`, the captures of before the review). The page lists the differences
between the real panes and the mockup. Its pictures were not looked at by the author, who cannot view images here;
the text of each pane was read.


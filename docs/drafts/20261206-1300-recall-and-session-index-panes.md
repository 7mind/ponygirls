# The panes `/recall` and `/session-index`: what exists, and two mockups to confirm

Status (2026-12-06): a study and two mockups. Nothing is implemented, and no source of an extension is changed.
The proposal `docs/drafts/20261206-1215-session-index-and-recall-proxy.md` (sections 4.7 and 6) leaves both panes
to mockups that the owner confirms; its units R5 and X4 build them afterwards. The owner's words on the first pane:
"Perhaps, a test/stats panel alike to our websearch panel won't hurt also."

The mockup is the Manure artifact `eced1d5bd915c421b631f634c84d5648` (public, no expiry; tags `mockup` and
`series=recall-and-session-index-panes`). Its address is that id under `/view/` of the Manure instance;
`manure info eced1d5bd915c421b631f634c84d5648` prints it. The page shows the web search pane as it is, both
proposed panes in every state at 100 and 60 columns, each also as text, a legend and the questions below.

## 1. What exists

### The web search pane

`/websearch` of `nix/pkg/pi-search-hub/` (`src/extensions/websearch-view.ts`; `VENDOR.md`, section `/websearch`),
captured from the real pane for the mockup's first section.

- One pane with five tabs in its title rule: Web stats, Paper stats, Fetchers, Test web, Test papers. Tab and
  Shift+Tab switch; `?` on a statistics tab opens its policy and legend; Esc goes back or closes.
- **A statistics tab is one table.** A row is a source: SOURCE, TIER, ACTIVE, OK, EMPTY, FAILED, TIMEOUT, LAST,
  RESULTS, LATENCY, DEADLINE, CAP. A zero is a dim dot, LAST is `never` until an operation completes, the last
  outcome is coloured by its state. Nothing in the table is selected.
- **Width.** A column is shown whole or dropped, in a fixed order, and the dropped ones are named on a line
  `hidden at this width: …`. Below the narrowest table each source is a wrapped record. The summary on the right
  of the title moves to a line of its own where the tabs need the room.
- **The numbers** are a `SearchMonitor` of the extension: counters by source in memory, reset by a reload or a new
  session. It "never accepts queries, credentials, or error text".
- **A test tab** is an editor for a query. Enter runs `service.search(...)`, "the same service as the tool": the
  search is the search hub's own code, so the pane calls it as the tool does.
- It is built of `@ponygirls/pi-ui`: `PanelLayout`, `frameTitle` with tabs, `columnHeader`, `columnCells`,
  `listRow`, `keyHints`, `frameRule`, `stateColor`, `formatCount`.

### The panes the session index follows

- **A facts pane** (`FactsView`): `/historian` and `/context-archive`. The state stands on the right of the title,
  then groups of facts, each a label and segments joined with ` · `, a segment coloured by its state. An error is
  a fact of its own, first, and the title then reads `attention`. `d` shows the complete status text.
- **The scoped settings pane** (`ScopedSettingsView` over `ScopedSettingsController`): three tabs, a row a field
  with HERE and EFFECTIVE, a note from the extension, the description and the storage line under the rows. Since
  the hybrid switch a row can be closed on a tab (`closed`): a dot under HERE, no key, the reason in place of the
  storage line. HERE holds at most 16 characters.
- **A value of a few choices** is edited with Pi's selection dialog (`ctx.ui.select`), as the Cuckoo settings do
  for the kind of a policy (`ponygirls-cuckoo/index.ts`).

## 2. Can a pane run the sources? No.

Read in Pi 1.8.0 (`docs/extensions.md`, sections "ExtensionContext", "Tool Exposure", "Calling Other Tools";
`dist/core/extensions/types.d.ts`) and tried in a spike (`spike.ts`, `spike.sh` and its output `spike-found.json`
beside this note: a fixture account, a scripted model, the real context archive and Historian loaded).

What a pane or a command has:

- **No way to run a tool.** `executeTool(name, args, options)` and `tools` are members of `ExtensionToolContext`,
  the context of a tool's `execute()`. `ExtensionCommandContext` extends `ExtensionContext` with session control
  (`waitForIdle`, `newSession`, `fork`, `navigateTree`, `switchSession`, `reload`) and nothing for tools; the
  `ExtensionAPI` object has `registerTool`, `getAllTools`, `getActiveTools`, `setActiveTools` and no execution.
  Seen: `ctx.executeTool`, `ctx.tools` and `pi.executeTool` are `undefined` in a command.
- **What is registered, and how.** `pi.getAllTools()` returns for every tool `name`, `description`, `parameters`,
  `promptGuidelines`, `exposure`, `sourceInfo` and, where set, `namespace`, `annotations`, `reachesTools`; no
  `execute`. `pi.getActiveTools()` names the tools declared to the model. Pi's rule: a `direct` tool is callable
  while active, a `deferred` or `codemode` one whenever registered, a `hidden` or `model-only` one never. Seen:
  the Historian's withdrawn tool reads `hidden`, the archive's `direct` and active.
- So a pane can say for each source **not installed** (no such tool), **hidden** (withdrawn by its extension),
  **inactive** (direct and not active) or **available**, without calling anything. Pi gives no reason for a
  hidden tool; a reason can only be an adapter's fixed text.

Why the web search pane can test and this one cannot: there the search is the extension's own service. The
sources of `recall` are tools of other extensions and of MCP servers, and `recall` has no client of its own, by
design (proposal 5.1).

What would let a query run, and is not proposed:

- **Through the model**: `pi.sendUserMessage("…")` from a key of the pane. It is a turn of inference and an entry
  of the transcript, not a test of the sources.
- **A tool context kept from an earlier call.** In the spike a context that a tool kept from the model's call ran
  another tool from a command after that call had ended, and a hidden tool was still refused. Nothing in Pi's
  documentation promises it; it exists only after the model has called the tool once in the session; the nested
  call got the id of an earlier nested call again (`call_2/1` twice). Not a mechanism to build a pane on.
- **A change of Pi** that gives a command `executeTool`. This repository carries patches of Pi
  (`nix/pkg/pi-coding-agent/patches/`); it would be one more, or a request upstream.
- **A protocol between the extensions** on Pi's event bus, by which a source's extension runs its own search for
  the pane. It would change every source's extension, cannot reach the MCP servers' tools, and would test another
  path than the one `recall` takes.

## 3. Proposed: `/recall`

One pane, two tabs, read-only. `?` opens a legend; Tab switches; Esc closes. In print and RPC mode the command
prints the same rows as text, as `/websearch` prints its snapshot.

**Tab Sources**: what `recall` would search now. A row a source, in the order of the tool's answer.

| Column | Shows | From |
|---|---|---|
| SOURCE | Haystack, Historian, Session index, Chronicle, Context archive, Manure, Blabber | the adapters |
| TOOL | the tool the adapter calls, for example `mcp__chronicle__search_sessions` | the adapters |
| EXPOSURE | `direct`, `deferred`, `hidden`, or a dot where no such tool is registered | `pi.getAllTools()` |
| NOW | `available`, `inactive`, `hidden`, `not installed` | the two above and `pi.getActiveTools()` |

The right of the title counts them: `4 of 6 installed sources available`, or `no source installed`. At 60 columns
each source is a record (`Chronicle · mcp__chronicle__search_sessions · available`).

**Tab Stats**: what the calls of `recall` came to for each source in this session.

| Column | Shows |
|---|---|
| ACTIVE | calls in flight |
| CALLS | calls that ended: OK + EMPTY + FAILED + TIMEOUT |
| OK, EMPTY, FAILED, TIMEOUT | the outcomes, in the web search pane's words and colours |
| N/A | times the source was not searched because it cannot apply the mode or the dates asked for |
| LAST, WHEN, LATENCY | the last outcome, how long ago, how long it took |

A source that was hidden or not installed at a call is not counted: the Sources tab says that. Under an empty
table one line says `The model has not called recall in this session yet.` At 60 columns LATENCY, WHEN, N/A, EMPTY
and TIMEOUT are dropped and named; SOURCE, ACTIVE, CALLS, OK, FAILED and LAST stay.

**The legend** says what the words mean, why a tool can be hidden (the Historian while off and without an
episode; the context archive while off and without an archive; Blabber while the session is disabled), the bounds
of a call (5 s local, 15 s remote, 20 s in all), that nothing of a query, a hit or an error is kept, and that the
pane has no test.

States in the mockup: no source installed; a usual session with two sources hidden and one not installed, nothing
called yet; after calls, with a source that failed last; every source available with every counter in use.
`inactive` is in the legend and has no picture.

### As implemented (2026-12-06)

The owner confirmed the pane as proposed (inbox Q490). The pane of `ponygirls-recall` (unit R5; its README has
the section "The pane `/recall`") differs from the above in these points:

1. **No column ACTIVE.** The extension records a call when it ends and nothing of a source being asked, and the
   pane is drawn when it is opened and does not follow a call. A count of calls in flight would read `·` nearly
   always, and recording it needs a change of the call itself. The coordinator amended the brief on this day and
   reports it to the owner as a deviation; the owner can ask for the column. The layouts at 60 columns are the
   confirmed ones without it: Sources a record a source, Stats with SOURCE, CALLS, OK, FAILED and LAST and the
   line that names LATENCY, WHEN, N/A, EMPTY and TIMEOUT. They hold below 80 columns whatever the rows contain;
   from 80 columns a table gives up only the columns that do not fit, in that order.
2. **A source that would not be called says why under the Sources table**, in the words of the tool's answer,
   since the pane asks the code that a call uses and that code gives the reason. For a tool of an MCP server
   that is not registered the words are the call's: no server of that name is configured, or it has not
   connected in this session. The legend takes when each source is offered from the extension's list of sources,
   not from fixed text.
3. **LAST can read `unavailable` or `not installed`.** The extension records such a call as the last one of the
   source; it is in no counter. The sentence above, "is not counted", holds for the counters only.
4. **A fifth word of NOW, `unavailable`**: a tool that no tool can call for another reason than the three named
   (one declared to the model only). No source has such a tool. The legend defines it.
5. **Seven sources became the list's sources**: five when the pane landed (the two local ones, Haystack,
   Chronicle and Manure). The pane draws whatever the list holds. Blabber joined the list afterwards (unit R6),
   and the pane shows it with no change.
   **A source can name two tools** (the remote ones: the tool that searches and the tool that reads a hit), and
   a call needs both. The Sources table has a line a tool, each with its own exposure; the mockup had one tool
   a source. With the two on one line the table would not fit 100 columns.
6. **Keys**: `q` closes as Esc does and a click on a tab shows it, as in the other read-only panes. The command
   given again closes the pane.
7. **Outside the terminal interface** the command gives the facts as plain text, as `/pony` does: one
   notification to an RPC client, and the process output in a print or JSON run, where pi drops notifications
   (pi sends it to the standard error there and keeps the standard output for the model's answer). The `/pony`
   overview has the entry `Recall`.
8. **Where the title cannot hold the tabs and the count**, the count has a line of its own under it.
9. **The line under an empty Stats table** reads `No call of recall has run in this session yet.` A call that
   the tool refuses for its arguments has not run and is recorded nowhere, so "the model has not called" could
   be untrue.

Evidence, the real pane driven in a fixture account: Manure artifact `caf963471e9c7b72257b58060c0d0028` (it
supersedes `2b0df4d1d7f293be4f363fce82e6adf2`, made before the pane stood on the three remote sources).

## 4. Proposed: `/session-index`

`/session-index` is the status pane; `/session-index settings` the settings pane, as the Historian's commands are.

### Settings

| Row | Kind | Tabs | Values |
|---|---|---|---|
| `Session index` | switch | session, project, global | off by default |
| `Activity indexed` | value | global only; closed on session and project | `main sessions`, `every session`, `none` |

- **The switch** is the shared one with three scopes. Its description says what on means for the account: one
  Pi process keeps the index of all session files, also those of sessions that have it off.
- **`Activity indexed` is the proposal's setting of what is indexed.** Its three values differ only in whose
  activity (thinking, tool calls, tool results) is indexed; the conversation of every session always is. So the
  row names that, and its values fit the HERE column: `main sessions` is "the conversation of every session and
  the activity of the main sessions" (the default), `every session` is "everything", `none` is "the conversation
  only". The description gives each value's cost on this host from the proposal's decision 2.
- On the tabs session and project the row is closed: `One index for the whole account: set it on the global tab.`
- Enter opens Pi's selection dialog with the three values, each with its size and time to build.
- **While the worker carries out a change** the row's note reads `indexing: 6.4 GB of 7.7 GB left` or
  `removing: 3.1 GB of 7.7 GB left`, and the description begins with `The worker is removing what this value
  leaves out (…); answers say until then that the index is being changed.` The figures are read when the pane
  opens; the pane does not follow the worker while it is open.

### Status

Facts, in two groups. Off, the pane reads nothing of the index and shows `State` and `Switch` only.

| Fact | Reads |
|---|---|
| `Error` | first, only after a failure: `indexing stopped 4m ago: <reason>`; the title then reads `attention` |
| `State` | `off (default setting) · no tool, no worker, and the index is not read`, or `on (global setting) · …` |
| `Indexes` | `the conversation of every session · the activity of main sessions`; a change under way is added |
| `Indexed` | `3,180 of 13,055 sessions · 500 MB of text` |
| `Waiting` | `nothing`, or `9,875 sessions · 18.8 GB of session files to read` |
| `Worker` | who holds the lease, what the worker does, how fresh that is (below) |
| `Index` | `~/.pi/agent/session-index · 2.3 GB on disk` |

With the extension on, `State` ends with `session_recall is offered`, and while a change of the setting is carried
out `Indexes` ends with `· changed from the activity of every session: being carried out`. `Worker` reads one of:

- `this process holds the lease · idle · looked at the session files 2s ago`
- `this process holds the lease · first build · …` or `· indexing · …`
- `another Pi process holds the lease (pid 48213) · indexing · lease renewed 2s ago`
- `this process holds the lease · removing after a change of the setting · 3.1 GB of 7.7 GB of text left ·
  answers say meanwhile that the index is being changed`
- `this process holds the lease · stopped after a failure · tries again when a session starts`

States in the mockup: off; the first build; up to date; another process holds the lease; removing after a change
of the setting; a failure; and, not proposed, the same with a greyed fact for the second stage.

**Search by meaning** (the second stage, not built): absent from both panes. A fact that says "not built" tells a
user nothing he can act on, and the row and facts of the hybrid switch show what the stage will add when it
lands: a fact for the mode and one for the embedding service.

## 5. What is new mechanism, and what is display

Display only, from what the extensions hold or Pi gives:

- `/recall`, Sources: the adapters' list, `pi.getAllTools()`, `pi.getActiveTools()`. No call, no read of a file.
- The legend, and its reasons for a hidden tool: fixed text.
- `/session-index`: every fact, and the row's note, are values of the index's catalogue read when the pane opens.

New:

1. **A monitor in the recall extension**: counters by source, in memory, which the tool feeds as each source's
   call ends. Unit R1 already gives every source a status in the answer; the monitor counts those.
2. **The setting `Activity indexed`**: its store in the agent directory and its reader. The row, its closing on
   two tabs and the selection dialog exist.
3. **What the catalogue has to hold for the pane**, to be asked of units X2 and X3: the counts of sessions present
   and indexed; the text indexed; the size of the files that wait; on the lease, its holder's process id, when it
   was renewed and what the worker does; the progress of a change of the setting; the last failure with its time.
4. **The size of the index on disk**, read when the pane opens.

## 6. Rejected

- **A test tab in `/recall`** by any of the four ways of section 2: each is either not a test of the sources, not
  supported by Pi, or a change of Pi or of every source.
- **One table for `/recall`.** With the tool's name and eleven counters it is about 140 columns wide; at 100 the
  pane would drop the tool's name or the counters that the owner asked for.
- **The proposal's three sentences as the values of the setting.** HERE holds 16 characters and EFFECTIVE the
  rest of the row; a value like "the conversation of every session and the activity of the main sessions" is cut
  in both.
- **The setting of what is indexed as a row on every tab.** The index is one for the account (proposal 4.7).
- **A pane that follows the worker live.** The panes read their state when they open; a pane that redraws on a
  timer would be a new kind of pane.
- **Facts of the index while the extension is off.** Off is "no read of the index" in the proposal.
- **A row or fact for search by meaning before it exists** (shown once, as the alternative).

## 7. Open questions for the owner

1. **A test in `/recall`.** (a, proposed) None; the legend says why. (b) A key that asks the model to call
   `recall`: one turn of inference, in the transcript. (c) A test through a tool context kept from the model's
   last call: undocumented, and only after such a call. (d) A patch of Pi that lets a command run a tool.
2. **One table or two tabs.** (a, proposed) Sources and Stats. (b) One table, which drops columns at 100.
3. **Words of `/recall`.** OK, EMPTY, FAILED, TIMEOUT as the web search pane, with CALLS and N/A; NOW as
   `available`, `hidden`, `inactive`, `not installed`. Proposed: as shown.
4. **A count of hits** (a column RESULTS, last and total, as the web search pane has). Proposed: no.
5. **The setting of what is indexed**: the row `Activity indexed` with `main sessions`, `every session`, `none`.
   Proposed: as shown.
6. **The costs in that row's description.** (a, proposed) The proposal's figures of this host as fixed text under
   "On this host"; they age, and are wrong on another host. (b) Figures that the worker works out from the session
   files: new mechanism, since it would measure text that it does not index. (c) No figures.
7. **Search by meaning, which is not built.** (a, proposed) Nothing in either pane until it lands. (b) A greyed
   fact, as pictured.
8. **The status pane while the extension is off.** (a, proposed) It reads nothing and shows the switch. (b) It
   reads the catalogue and shows the index that other sessions keep.
9. **Units.** Indexed: sessions and the text indexed. Waiting: sessions and the size of their files, since the
   text of a file is not known before it is read. Proposed: as shown.

## 8. How the mockup was made

The directory of this note's name holds the sources.

- `capture.sh` builds Pi 1.8.0, the extensions and the search hub from this checkout, makes an account under
  `$XDG_RUNTIME_DIR` (agent directory, home, project), starts a scripted model and a scripted search service
  (`fake_search.py`) on the loopback interface, and drives Pi in a private tmux server at 100 and 60 columns. It
  needs `ansi2png.py` and `fake_openai.py` from the appendix of the skill `tui-visual-review`. It removes the
  account at the end. The real `~/.pi/agent` is not read.
- **The web search pane is the real one.** Its two sources (`fastcrw` as the main one, `searxng` as the one always
  included) point at the loopback service, and three test searches were run in its own test tab to fill the
  statistics: one answered by both, one that the main source failed, one empty.
- **The proposed panes** are drawn by the same Pi through `mock/index.ts`, an extension for the mockup only. The
  settings pane is the real `ScopedSettingsView` over the real controller with layers held in memory; the
  selection dialog is Pi's; the status pane is the real `FactsView`. The pane `/recall` is a view of the mockup's
  own, made of the shared parts the web search pane is made of and with its rules for a table; the real pane will
  be new code of the same parts.
- `crop.py` cuts the pane out of each picture; `page.py` builds the page.

Limits and what was not verified:

- The pictures were not looked at by the author, who cannot view images here; the plain captures of the same
  screens were read.
- A picture is tmux's grid of cells in DejaVu Sans Mono, not a terminal's pixels. The colours are Pi's built-in
  dark theme; the owner's theme was not read. The background is the drawing script's assumption.
- Every count, size, time and process id of the proposed panes is invented; the sizes follow the census of the
  proposal's section 3. No index exists, no source was called, and no tool `recall` exists yet.
- The mockup shows how the panes look, not that the catalogue can give the facts: section 5, item 3, is a request
  to the units that build it, not something seen.
- The spike ran in Pi 1.8.0 with a scripted model. That a kept tool context goes on working was seen once there;
  it was not read in Pi's source why, and it may not hold in another version.
- The state `inactive` of a source and the pane's text in print mode have no picture.

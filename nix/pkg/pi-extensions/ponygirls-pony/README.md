# ponygirls-pony

`/pony` and `ctrl+alt+p`: one pane for the ponygirls Pi extensions. It has one
row per extension that is loaded and offers an entry: glyph, name and state.
The facts of the selected extension are shown under its row, and the hint line
holds the keys that open its panes and settings.

```
── Ponygirls · 5 extensions ───────────────────────────────────── 1 needs you ──
▌ 👥 Agents           2 running · 1 asks you
     Running   builder · reviewer-2
     Asks you  scout · Which branch should the fix target?
     Capacity  2/16 runnable · 3/24 resident · 3/48 open
  📥 Inbox            nothing pending

  🐦 Cuckoo           on · 3 objectives
  🗃️ Context archive  on · global default

  ⚡ Fast mode        off · global
────────────────────────────────────────────────────────────────────────────────
↑↓ select  ⏎ agents  s settings  tab all widgets  esc close
```

## Controls

- `/pony`, or `ctrl+alt+p` while the editor has the focus, opens the pane.
- `↑↓` select an extension; PgUp/PgDn, Home/End and the wheel move the
  selection too. `tab` shows the facts of every extension, and again only
  those of the selected one.
- `⏎` runs the main action of the selected extension, and the other keys of
  the hint line its other actions (`s settings`, `j journal`, …). An action is
  one of the extension's own slash commands. The pane sends it as typed input,
  which Pi runs at once, also while the model is answering. What the command
  opens lies above the overview; closing it returns to the overview.
- An extension may report, with its state, the actions that apply now. The
  hint line, the keys and the clicks then follow that report from one reading
  to the next: `p pause uploads` becomes `p resume uploads` once uploads are
  paused. A key runs what the hint on screen says, also in the instant
  between a reading that changed the actions and the frame that shows them.
- `esc` closes the pane; `q` does too.
- With the mouse (fullscreen mode, or regular mode with `regularMouse`): a
  click on a row selects it, a click on a hint does what the hint says.
- Outside the terminal UI the command answers with one line per extension,
  `Name: state`. An RPC client gets them as a notification; a print or JSON
  run gets them on stderr, because Pi keeps stdout for the model's answer.

## What it shows

- Colour is state, as in every pane of the kit: ok, working, needs the user,
  failing, quiet. The title counts what is not quiet
  (`1 failing · 2 need you · 3 working`) or says `all quiet`.
- The pane reads what the extensions report when it opens and again once a
  second while it is open. It shows what each extension says about itself and
  verifies none of it.
- `status unavailable` on a row: that extension's report could not be read
  (its summary threw or was malformed). The reason is the fact under the row.
  The actions the extension registered with its entry stay available, and the
  other rows are not affected.
- A line above the hints after a key: the action's command is not a command of
  this session, so nothing was sent.
- A state too long for the room beside the names is shown under its name.
- A list longer than the pane is shown from the first line of an entry, with
  the selected entry whole where it fits; the pane's end may cut the last one.
  The title says which entries are on screen: `12–17 of 17 extensions`.

## How the extensions are found

The overview imports no extension and no extension imports the overview. They
meet on Pi's event bus through the contract in `@ponygirls/pi-ui`
(`src/pony.ts`):

- When the pane opens, the overview emits one request. Every loaded extension
  that called `providePonyEntry` answers with its entry: an id, a title, a
  glyph, a place in the list, its actions and a `summary` function.
- An extension that is not loaded does not answer and is not listed. Without
  this extension the request is never made, and no `summary` is ever called.
- An entry the overview cannot use (a malformed id, two actions on one key) is
  refused. Pi reports that as an error of the extension that offered it; the
  others are listed.
- Entries are collected when the pane opens. `/reload` and a session switch
  close the pane.

## Adding an entry

One call in the extension's factory, after its commands are registered:

```ts
providePonyEntry<ExtensionContext>(pi.events, {
  id: "compaction", title: "Compaction", glyph: BADGE_GLYPH, order: PONY_ORDER.compaction,
  actions: [{ key: PONY_ENTER, label: "status", command: "compaction" }, { key: "s", label: "settings", command: "compaction settings" }],
  summary: (ctx) => compactionOverview(status(ctx)),
});
```

The rules for the state, the facts, the actions and the cost of `summary` are
in the kit's [interface conventions](../ponygirls-pi-ui/CONVENTIONS.md),
section "Overview entries". A new place in the list is a new line in
`PONY_ORDER`.

An entry whose actions depend on its state returns them from `summary`, as
`actions` beside `state` and `facts`. They take the place of the entry's
`actions` while that summary stands. The entry's `actions` are what the row
offers when the summary throws or is malformed, so they hold what works in
every state: the command that opens the pane.

## Limits

- The shortcut opens the pane only while the editor has the focus: Pi hands
  extension shortcuts to the editor.
- An action's key is `⏎`, a lower-case letter other than `q`, a digit or `?`.
- Pi's event bus is a Node `EventEmitter`, and every entry is one listener on
  one of its channels. With more than ten entries Node issues its
  listener-leak warning once (`MaxListenersExceededWarning`). Pi's
  command-line program silences process warnings, so nothing is shown there; a
  program that embeds the SDK, like this extension's own check, logs the line.
- What a reading of every entry costs, measured with all 17 entries on a copy
  of a session of 13,624 entries: 0.4 ms while the session does not change;
  29 ms for the first reading after an entry was appended, so at most that
  once a second while the agent works (Compaction 13 ms and Context archive
  10 ms, most of it Pi's own context usage, which each of them asks for once;
  Usage 3 ms); 95 ms for the very first reading in a session of that size.
  What an entry shows of the session it derives once per state of the session.
  That run had no Historian journal open. With one open (Historian on, or off
  in a project that has a journal), its status also asks the journal database
  nine small questions; timed alone on a copy of the largest journal on this
  machine (6.5 MB, 1,050 queued events) they take 0.5 ms together, and the
  count of pending events grows with the journal because it has no index. The
  sessions of a project share that database: a question can wait, on the
  terminal's thread, for another session's commit, as `/historian` can.
- A reading is not always only a reading: what an entry calls may do what the
  extension's own badge or status refresh does on its own schedule. Agents
  expires a question past its deadline, Historian and Compaction notice a
  changed or unreadable settings file. With the overview open that happens
  within a second instead of at the extension's next refresh.
- The extension registers no tool and adds nothing to the model's context.

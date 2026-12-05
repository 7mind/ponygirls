# ponygirls-chronicle

The local Chronicle collector in Pi: a row in the `/pony` overview, the
`/chronicle` status pane, and commands that pause uploads and exclude the
current project. The collector is the daemon that uploads local Claude, Codex
and Pi session histories to Chronicle (`chronicle/collector`). It is not part
of Pi; the extension asks it and shows what it answers.

```
▌ 📡 Chronicle  collecting · last scan just now
     Daemon     running · last scan just now
     Uploads    on · this project is collected
     Last scan  12,819 sessions · 25 read · 7 uploaded · 24 quarantined
     Queue      2 uploads pending
────────────────────────────────────────────────────────────────────────────────
⏎ status  p pause uploads  x exclude this project  tab all widgets  esc close
```

## The row in `/pony`

The state is the worst that applies:

| State | Meaning |
|---|---|
| `collecting · last scan 4m ago` | The daemon runs and this project is collected. `· this project excluded` replaces the scan's age when it is not; `· no scan yet` before the first scan. |
| `paused`, `paused · 14 uploads queued` | Uploads are held back by `/chronicle pause`. |
| `uploads held · server too old` | The collector is configured for part uploads and the server has no part-upload API. |
| `failing · 3 uploads stopped`, `· 2 conflicts`, `· reports not accepted`, `· 2 uploads failed`, `· server not reached` | The first that applies, in this order. |
| `not running · last scan 3h 5m ago` | No process holds the collector's daemon lock: nothing is collected. |
| `status unreadable` | The collector did not answer as expected. The `Error` fact holds its failure code or the reason (a timeout, an answer that does not fit). |
| `not installed` | The collector's command, or its configuration, is not in this session's environment: a host without the collector, or a sandbox. The fact says which. |
| `disabled`, `no collector state here` | The collector is disabled in its configuration; no collector state is visible (it never ran, or a sandbox hides it). |
| `reading the collector's status` | The session started and the first answer has not arrived. |

Quarantined files are shown in the facts and do not change the state.

The keys follow the state: `p` pauses uploads, or resumes them when they are
paused. `x` excludes this project, or includes it again when the exclusion is
the project's own. Where a directory above the project or the collector's
configuration excludes it, no key lifts that and none is offered; the
`Uploads` fact names what excludes it.

## The pane

`/chronicle`, or `⏎` on the row:

```
── Chronicle ──────────────────────────────── collecting · last scan just now ──
  Daemon     running · last scan just now
  Uploads    on · this project is collected
  Server     chronicle.example · part uploads · last report acknowledged just now

  Last scan  12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting
             · 24 quarantined
  Uploaded   7 · 1 replacement
  Queue      2 uploads pending

  Project    ~/work/example-project
  Excluded   nothing
────────────────────────────────────────────────────────────────────────────────
↑↓ scroll  d details  esc close
```

`d` shows the collector's complete status text (queue entries, diagnostics,
roots), fetched once per opening of the pane. It is asked for only after the
collector answered with a summary: asking for the complete status creates the
collector's state where there is none. Without a summary the details say in
one sentence why there is no status. The pane has no action keys.

## Commands

- `/chronicle`, `/chronicle status`: the pane. Outside the terminal UI the
  command reads the collector and answers with the state and the pane's facts
  as text.
- `/chronicle pause`, `/chronicle resume`: hold uploads back, continue them.
  Queued uploads are kept and an upload already under way finishes.
- `/chronicle exclude`, `/chronicle include`: stop collecting this project,
  collect it again. Nothing is deleted on the server. `include` says so when
  a directory above the project is still excluded and names that directory.

Each control answers with a notice that says what the collector did, or with
the collector's failure code. A notice claims no more than was read: it says
so when something else excludes the project as well (a directory above it, the
collector's configuration, which no command lifts), and when the collector's
state could not be read after the control.

"This project" is the main checkout of the session's repository (the directory
that holds its `.git` directory), also when the session works in a linked
worktree. Outside a repository, in a bare repository and in a submodule it is
the session's working directory.

## How it reaches the collector

Only through the collector's own command-line program: the one named by
`PONYGIRLS_CHRONICLE_COLLECTOR_BIN`, or `chronicle-collector` on `PATH` when
the variable is unset. The program finds its own configuration; the extension
reads none of the collector's files.

| For | It runs |
|---|---|
| a reading | `--summary PROJECT --json` |
| the pane's details, over a reading with a summary | `--status` |
| pause, resume | `--pause --json`, `--resume --json` |
| exclude, include | `--exclude PROJECT --json`, `--unexclude PROJECT --json` |

- Every run is asynchronous and bounded: it is ended after 15 s or when it
  prints more than 1 MiB, and that reading fails with the reason. The complete
  status is the exception: over 1 MiB it is shown up to its last whole line
  within the bound, and its last line says that it was cut and that
  `chronicle-collector --status` prints all of it.
- Readings run one process at a time. While one is under way at most one more
  waits behind it, for the summary and for the complete status each: whatever
  asks meanwhile shares that one, so a slow collector is not sent a queue of
  questions.
- Every run is a session of its own, outside the terminal's job control. A
  collector command holds a read lock on the collector's state for the moment
  of its read, and a process suspended with Pi at that moment would make the
  daemon wait. At the end of the Pi session the extension ends what is still
  running.
- What the program prints is checked against the contract. An answer that does
  not fit is a failed reading that names the field, never a partly filled one.

## Freshness

The extension holds the collector's last answer and formats the row and the
pane from it; reading the row starts nothing. It asks the collector

- once when the session starts,
- then once a minute,
- every 5 s while the pane is open, and at once when it opens,
- at once after a control.

A reading starts when the one under way has answered, so with a slow collector
the row is older than that. A reading that fails replaces the one before it
whole. The timers do not keep Pi alive and end with the session; after its end
nothing asks the collector.

## Limits

- The row shows the collector's last answer: read about once a minute, and
  older while the collector answers slowly. Ages (`last scan 4m ago`) are
  counted from the scan to now, so the age of an unchanged reading grows until
  the next one.
- Excluding the project covers sessions recorded in or under the main
  checkout. Sessions recorded elsewhere are not covered: a subagent's worktree
  under `~/.pi/agent/subagents/`, a linked worktree outside the checkout. The
  pane's `Excluded` fact lists the excluded directories.
- Pause and exclusion are the collector's durable controls. They apply to
  every session of the host and outlive the Pi session that set them.
- Resuming does not start a daemon that is not running, and does not retry
  stopped or conflicting uploads.
- Without the collector's program or configuration, with a disabled collector
  or without visible collector state the extension shows its quiet row,
  notifies nothing and keeps asking once a minute: the collector may appear.
- A path that holds anything but printable ASCII (a control character, a
  letter outside ASCII) is shown in the kit's escaped form, in quotes: a
  directory's name cannot write to the terminal.
- The extension registers no tool and adds nothing to the model's context.

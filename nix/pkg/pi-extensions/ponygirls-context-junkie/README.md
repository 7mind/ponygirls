# Context junkie

`/context-junkie` shows the loaded instruction files and discovery settings. Home Manager loads the extension by default. **Context junkie enabled** and all five discovery switches default to **off**, with or without Home Manager. To start discovery, turn on the master switch and the sources you want. Turning the master switch off pauses automatic discovery without changing those choices. Pi still loads its normal startup instructions. In the pane, choose Session, Project or Global, stage a change with Space, remove a local override with `r`, and save with Ctrl+S. Session overrides take precedence over trusted project preferences, then global preferences, Home Manager defaults, and finally the built-in defaults. Automatic activation checks the winning master switch first. When it is off, unused discovery settings do not affect ordinary requests. Context junkie picks up external preference changes at the next run and rechecks authority before new discovery. If a needed setting or saved trust decision cannot be read safely, it reports the problem and pauses discovery; existing snapshots stay available. The settings editor validates all applicable settings. If a preference file is malformed, repair it before opening the pane again. No Pi restart is needed.

`/context-junkie on`, `off` and `inherit` change the session override. Use `project`, `global` or `session` before `on`, `off` or `inherit` to choose a scope, or `default on` / `default off` to set the global default. `/context-junkie status` opens the pane (or reports on/off outside the TUI).

In `/pony`, the 🗑️ **Context junkie** row shows `on`, `off`, or `discovery paused`. Select the row to see whether main nested discovery is on, or why discovery is paused. Enter opens the settings and loaded-files pane; Escape returns to `/pony`.

When enabled, the editor’s bottom-left 🗑️ badge counts nested instruction snapshots active on the main session’s branch. With no active nested files, or in a tight layout, it shows only 🗑️. Click the badge to open the same pane. No badge appears when disabled.

## Main discovery

**Main: auto-discover nested AGENTS.md** adds applicable rules after a successful stock `read`, `write`, `edit`, `grep`, `find` or `ls` below the session cwd. This includes individual calls in builtin codemode. It records the directory identity when Pi reports a successful tool result, and skips a directory that has since moved or been replaced. It does not scan shell commands, change tool output or stop a first write. Each batch of snapshots enters the next model request once, at its discovery point in the conversation, without starting an additional turn. Later requests keep the batch in place; compaction restores any removed snapshots after its summary. Disabling the master switch or main discovery stops new discovery, not projection of snapshots already loaded on the current branch. Those snapshots keep their original text even after compaction or a disk edit.

Pi and Context junkie use the full path of the selected instruction file. For example, `/repo/api/AGENTS.md` is presented as `<project_instructions path="/repo/api/AGENTS.md">`, followed by the rule text and `</project_instructions>`.

## Subagent discovery

With a compatible live [Subagents](../ponygirls-subagents/README.md#skills-and-context-files) supervisor, the following switches apply to new ordinary children. Without one, the four subagent controls are unavailable. If another contributor already owns the slot, Context junkie reports the refusal. Main discovery still works in either case.

| Setting | What the child receives |
| --- | --- |
| Auto-discover nested AGENTS.md | After a successful native `read`, `write`, `edit`, `grep`, `find` or `ls` below its working directory, new rules along the accessed path appear in the tool response. Context junkie does not scan recursively, parse shell commands, inspect delegated external tool calls, or infer paths from tool output. |
| Worktree AGENTS.md | Startup rules from the allocated checkout root through the working directory, least to most specific. Outside a checkout this uses the working directory alone. `context_files` may also name a rule inside that directory tree, relative or absolute. No `..` components or links outside the directory. |
| Project AGENTS.md | Project rules already held by the direct parent, not the conversation, agent-directory rules, or a fresh read of the parent's tree. |
| Global AGENTS.md | The user rule in Pi's resolved agent directory. A grandchild can receive only its direct parent's snapshot of that rule. |

Each visited directory contributes its first readable regular file in Pi's order: `AGENTS.override.md`, `AGENTS.md`, `AGENTS.MD`, `CLAUDE.md`, `CLAUDE.MD`. An explicit local name can select a non-winning file. Project reads use the child's filesystem view; links cannot leave the permitted root. Context junkie does not discover skills or change a child's tools.

Startup order is global, inherited project, explicit owner selection, then checkout and named child-local files. For the same path, an explicit owner snapshot wins over local text, and local text wins over automatic inherited text. The combined skills and files must fit 128 KiB when serialized. An on-access addition must also fit half a 24,000-character tool result. If lookup or size validation fails after a tool succeeds, the response reports the discovery failure; the tool operation is not undone.

Snapshots survive follow-ups, compaction and reload. Turning off nested discovery or the master switch, or unloading Context junkie, pauses new on-access discovery without retracting accepted snapshots. Turning discovery back on resumes it only for children admitted with that switch. A descendant cannot enlarge its direct parent's automatic grants. Explicit skill and file selections still work with all switches off. Reviewers do not discover rules.

Press Enter on the subagent files list to inspect the paths per recipient, including closed ordinary children in this root session. Shared paths count once in the aggregate. Workers admitted with discovery confirm startup installation. Ordinary spawns without discovery do not add this record, so even a delivered explicit selection may show “history incomplete”. Known files still appear. Neither inventory is a provider audit, and inventories are not sent to model tools. `/agents` remains the subagent inspector.

Journals written by the earlier, unreleased built-in discovery implementation are unsupported. Ordinary Subagents journals and new child-context records do not require Context junkie to reopen.

## Preferences

Global preferences live in `context-junkie.json` under Pi's agent directory. Project preferences use `<cwd>/.pi/context-junkie.json` and require both active trust and a saved positive decision for the project or an ancestor. Session values are non-model session entries. `smind.hm.dev.llm.pi.contextJunkie.{enabled,mainNested,nested,worktree,parent,global}` supplies overridable boolean defaults via `context-junkie-defaults.json`; yolo shares only the defaults, not mutable preferences.

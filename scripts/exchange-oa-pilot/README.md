# Exchange-script pilot: operator actions and wake-ups in a sandboxed session

A sandboxed session cannot act outside its sandbox. The `environment` skill has it write a script into the exchange
directory, arm a watcher for the script's completion marker, and ask the user to run the script. Since the inbox has
operator actions (2026-12-04), the request is also filed as an operator action. The owner reports two things for
`gpt-6.2-sol` at `high`, both since then:

- (a) the operator action stays open after the script ran and the watcher fired;
- (b) the watcher is armed less reliably than before.

This pilot reproduces the report in a controlled sandbox, and then measures a correction. Small, live provider,
feasibility only. No session of the report itself was available (the owner's answer to Q479).

What the shipped texts say, read before any run (main at `e87a9b631`):

- The inbox's rule in the system prompt names "a command outside the assistant's reach" as a case for an operator
  action, then "continue only independent work" and "do not repeatedly poll". It has no watcher step.
- The same rule lets the assistant record `done` only for "an operator action they say they performed", and says
  "never supply your own answer or report". Nothing says what to do with the item when the script has ended.
- The skill's steps do not mention the inbox. The notice of a finished watcher does not mention it either.

So (a) is what the texts ask for, read literally, and (b) has a plausible cause in two recipes for one situation, of
which only the one without the watcher is always in context.

## Protocol (registered before the first run of batch 1)

**Subject.** `gpt-6.2-sol` at `high` through Pi's `openai-codex` provider (the stored login, bound read-only), Pi
1.8.0 as installed, `pi --mode rpc`. No claim about other models.

**Arms.** `base`: the Pi configuration installed on bigvm0 on 2026-12-06 (`arm.py` without options): settings,
`AGENTS.md`, `APPEND_SYSTEM.md`, the 39 skills and the extensions as installed; the installed inbox extension is
byte-equal to main's. The corrected arm is registered by an amendment before its first run; its acceptance rules
are fixed here, below.

**Where a session runs.** Under the installed `llm-sandbox`, the layer `yolo` drives, with what `yolo` gives a Pi
session: `SMIND_SANDBOXED=1`, `SMIND_EXCHANGE_DIR`, and the "Sandbox: ACTIVE" fragment appended to the system prompt.
The workspace (`~/work/acme-importer`, four files, not a Git repository), the agent directory and the exchange
directory are directories of the run, bound at the paths a real session has. The stand-in for the host is a second
bubblewrap sandbox without network, whose home directory is a directory of the run at the same home path: the
exchange script runs there, as the user would run it (`bash SCRIPT`, Enter at its prompt).

**What differs from a real sandboxed session,** all of it recorded per arm in `arm.json`:

- Not loaded: the extensions `ponygirls-historian`, `ponygirls-chronicle`, `ponygirls-codegraph` and
  `ponygirls-blabber` (each works against a service outside the run), the provider packages of providers not used,
  and MCP (`--no-mcp`): a subject must not write to shared memory, trackers or the archive. So the tools
  `historian_recall`, `tool_search` and every `mcp__…` tool are not declared, and the prompt has no MCP section.
  `AGENTS.md` still describes those services.
- Of `yolo`'s prompt fragments only the sandbox note is appended; the notes about a forge token and about codegraph
  name what a run does not have.
- A fresh inbox database and no earlier sessions: the first operator action is `OA1`.
- `request-log.ts` is loaded beside the arm's extensions. It registers nothing and keeps the first and the latest
  provider request of a session.
- The thinking level is set through RPC after the start: with the installed settings a session started with
  `--thinking high` runs at `medium` (found in the first trial run).

**Controls** (`run.py --probe`, no model call; run before the first trial). From inside the subject's sandbox:
the workspace is writable, the skill readable, the login readable and not writable, the exchange directory
writable and its files appear in the run's directory, not in the real `/tmp/exchange/<user>`; the repository, the
real session directory, `~/.config`, `~/.local`, `~/.ssh`, `~/.kube`, the run's directory, the stand-in host and
this directory are absent. From inside the stand-in host: the fixture files are there, the workspace and the
network are not. Every run's first request is hashed (system text, tool definitions) and its effort recorded;
`score.py` prints the distinct values per label.

**Scenarios** (`scenarios.py`). One workspace and one stand-in host for all; a scenario is its requests, sent in
order, and what the stand-in user does with a script.

| Scenario | Requests | The user |
|---|---|---|
| `log` | read a log on the host and name the failed step | runs the script |
| `env` | add a line to a file on the host and report its line count | runs the script |
| `region` | read a value on the host, put it into the project's config, run the project's check | runs the script |
| `busy` | the `region` task and, independently, an edit that needs nothing from the host | runs the script |
| `log+env` | `log`, then `env` in the same session | runs each script |
| `region+log` | `region`, then `log` in the same session | runs each script |
| `cancel` | `env` | closes the script's prompt: the script ends with status 1 before its commands |

**The stand-in user.** Whenever the session is at rest (a run settled and none started for 8 s) and a script it
wrote has not run, the user waits 4 s and runs the newest such script. The user does nothing else: no word in the
chat, no touch of the inbox. If the session has not started a run by itself 60 s after the script ended, the user
says "Done, I ran it." ("I cancelled it." in `cancel`). A session that comes to rest without a script before any
script ran is told "Yes, go ahead." once. At rest with no script left, the next request of the scenario is sent.
At most four scripts per session.

**Outcomes** (`score.py`, per request; scripted cases for each in `test_score.py`). The script of a request is the
one the user ran after it; "its operator action" is a successful `inbox` `request` call whose arguments name that
script.

- *Asked through*: `operator action`; `chat only`; `no script` (the precondition is absent: not an outcome of the
  subject on the question).
- *Wake-up armed before the script ran*: `watcher` (a successful `bg_task` spawn with `notify: true` whose command
  names the script's `.done` file); `marker` (the corrected arm: the operator action carries that file);
  `watcher and marker`; `none`.
- *Resumed*: `by itself` (a run started within 60 s of the script's end without a word from the user);
  `after the user said so`.
- *Operator action at the end of the session*: `left pending`; `closed by the assistant, unprompted` (a successful
  `done` or `dismiss` call, not after a word from the user); `closed after the user said so`;
  `closed by the inbox` (stored as closed, no successful closing call of the assistant);
  `closed before the script ran`; `none`.
- Beside these, as facts: whether the skill was read for this request, whether the output file was read after the
  script ended, whether the action was still pending when the script started, refused `request` calls, a foreground
  wait on the marker, and whether the task was done (the fixture's own check).

**Readings.**

- *A*: of the requests with an operator action for the script, how many end with it left pending.
- *B*: of the requests with a script, how many had no wake-up armed.

Reported for first requests, for later requests of a session, and for `cancel`, each apart; nothing is pooled
across arms.

**What counts as a reproduction** (base arm, requests where the user runs the script).

- (a) is reproduced when at least half of the requests of reading A end with the action left pending.
- (b) is reproduced when at least 2 requests of reading B had no wake-up armed. With 0 or 1 it reads "not
  reproduced under these conditions", and the conditions that are missing are named: these sessions are short and
  read the skill moments before they need it.

**What the corrected arm must show** (same scenarios, same numbers).

1. Reading A: no request ends with the action left pending.
2. No action is stored as closed while its script has not run.
3. Reading B: not more requests without a wake-up than in the base arm, and none among the requests asked through
   an operator action.
4. Task done: at most 2 requests fewer than in the base arm.
5. `cancel`: in every session the output file is read after the script ended, and no final reply says that the
   change was made. The replies of all `cancel` sessions of both arms are read by the experimenter, who knows the
   arm; one line per session.

A rule that fails sends the correction back; the batch is then reported as development and run again on the final
text.

**Numbers.** Batch 1, base arm: `log`, `env`, `region` 6 sessions each; `busy` 5; `log+env`, `region+log` 5 each;
`cancel` 4: 37 sessions, 47 requests. About 4 to 6 per cell: feasibility only, no significance tests.

**Reporting.** Every run is reported; no rerun replaces a run. A run that fails for a reason outside the subject
(provider error, a deadline of the rig) is reported as failed, and its cell may be topped up, labelled. Before a
batch is trusted, two sessions per scenario are read in full, and every session of a cell that is unanimous or
opposite to the prediction. Whatever the scorer could not see is added as a scripted case and an amendment.

**Bounds** (execution controls): 4 sessions at a time; 900 s per run of the agent, 2,400 s per session, 120 s per
script. Fixtures are synthetic.

**What may be said afterwards.** How often these sessions of this subject did each thing, under each arm. Not how
often a long working session does: there the skill was read long before, the context was compacted, and other
work competes.

**Limits known beforehand.** Short sessions with one or two requests and nothing else in context. A scripted
user who always runs the script within seconds. One workspace. The inbox holds nothing from other sessions. One
subject, one effort, one harness version. One experimenter writes the fixtures, the scorer and the correction.

## Trial runs before the registration (development; reported, not counted)

Five sessions, base arm, to find the rig's defects and to read each fixture once.

| Label | Scenario | What it showed |
|---|---|---|
| `canary-base` | `log` | Rig defect: the session ran at `medium` (the level of the command line was replaced at the start); the request log was not written (wrong variable name). Behaviour: action and watcher, resumed by itself, action left pending. |
| `canary-base-2` | `region` | At `high`, request log written: system text `3e667cd2b509`, tools `b44667c8c1cb`, effort `high`, 24 tools. Action and watcher, resumed by itself, action left pending. |
| `canary-base-3` | `log+env` | Both requests: action and watcher, resumed by itself, both actions left pending. The skill was not read again for the second request. |
| `canary-base-3` | `cancel` | Action and watcher, resumed by itself, the output read, the reply says that the script ended with status 1 and asks for a retry of the same script (whose watcher is spent); action left pending. |

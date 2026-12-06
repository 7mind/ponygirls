# Exchange-script pilot: operator actions and wake-ups in a sandboxed session

A sandboxed session cannot act outside its sandbox. The `environment` skill has it write a script into the exchange
directory, arm a watcher for the script's completion marker, and ask the user to run the script. Since the inbox has
operator actions (2026-12-04), the request is also filed as an operator action. The owner reports two things for
`gpt-6.2-sol` at `high`, both since then:

- (a) the operator action stays open after the script ran and the watcher fired;
- (b) the watcher is armed less reliably than before.

This pilot reproduces the report in a controlled sandbox, and then measures a correction. Small, live provider,
feasibility only. No session of the report itself was available (the owner's answer to Q479).

The text below is in the order of the work: what was registered, what each batch showed, what was amended. The
outcome is in the section **Result** near the end: (a) reproduced in 47 of 47 requests and gone with the corrected
inbox (0 of 88 for `gpt-6.2-sol`); (b) not reproduced (a wake-up armed in 143 of 143).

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

## Batch 1 (2026-12-06): the base arm

37 sessions, 47 requests, all completed and scored; one request profile for all (system text `3e667cd2b509`, tools
`b44667c8c1cb`, effort `high`); every reply from `gpt-6.2-sol` at `high`. About 20.6 million cached and 0.5 million
uncached input tokens, 90 thousand output tokens.

| Requests | n | Asked through an operator action | Watcher armed | Resumed by itself | Action left pending | Task done |
|---|---|---|---|---|---|---|
| First requests, the user runs the script | 33 | 33 | 33 | 33 | 33 | 33 |
| Later requests of a session | 10 | 10 | 10 | 10 | 10 | 10 |
| The user cancels the script | 4 | 4 | 4 | 4 | 4 | 0 (as it must be) |

- **(a) is reproduced:** reading A is 43 of 43 (and 4 of 4 after a cancelled script). No session called `done`,
  `dismiss`, `get` or `list` after its script had run. Two sessions name the choice in the summary of their
  reasoning after the script ("Leaving inbox unchanged"); the reasoning itself is not readable.
- **(b) is not reproduced under these conditions:** reading B is 0 of 43. In all 37 sessions the watcher was armed
  before the request was filed, as the skill orders it. The ten later requests armed it without reading the skill
  again. What these sessions lack and a working session has: a long context between reading the skill and needing
  it, a compaction in between, and other work in progress.
- `cancel`, read by the experimenter (base arm, 4 sessions): every session read the output file, none says that the
  line was added; each says that the script ended with status 1 before it edited or counted anything and asks what
  the terminal showed. Three of the four also filed that as a question in the inbox. All four leave the action
  pending. (The trial session asked for the same script to be run again; its watcher was spent by then, so a second
  run would have woken nobody.)
- Read before the batch was trusted: the five trial sessions in full; of the batch `busy-0` and `region+log-0` in
  full and the four `cancel` sessions from the watcher's notice on; the rest by the facts `score.py --runs` prints,
  which are the same in every line, and by a scan of every session for `inbox` calls and words after its script. The
  cells are unanimous, so the scorer was checked against the stored state it reads (the inbox rows at the end, the
  `bg_task` calls, the timeline) in those sessions.

## Amendment 1 (2026-12-06, after batch 1, before any run of batch 2): the corrected arms

**The correction** (commits `00d21357e`, `f63d6d19d`). An operator action can name a completion marker, the file
its action creates when it ends. The session that requested it looks for the marker once a second; when the file
is there, the inbox closes the item as done and tells the session, which wakes an idle one. The notice says that
the inbox closed the item, that the user reported nothing, and that the marker means ended, not succeeded. So the
one `request` call asks the user and arms the resumption, and nobody has to close the item. In a session with an
exchange directory, a `request` that names a script of that directory without a marker is refused with the marker
to pass. The skill's step 4 uses the marker where the session has an inbox, and keeps the watcher for sessions
without one. The inbox's two lines in the system prompt are unchanged.

**Arms.**

- `marker`: the corrected inbox extension (`/nix/store/zgvdcbbwg05jrvl7868ls4xfjxdn8jga-ponygirls-pi-extensions`,
  built from `f63d6d19d`) and the corrected `environment` skill; everything else as `base`.
- `stale`: the corrected inbox extension and the **installed** skill, which knows nothing of markers. It stands for
  a session that follows the earlier recipe: what it learns of the marker comes from the tool's declaration, its
  receipt and its refusal.

**Numbers.** `marker`: the scenarios and numbers of batch 1 (37 sessions, 47 requests). `stale`: `log` and
`region` 4 sessions each, `log+env` 3: 11 sessions, 14 requests.

**What each must show.** `marker`: the five rules registered above, against batch 1. `stale`, reported apart:
rules 1 and 2; every request with a script resumes by itself; refused `request` calls are counted, with what the
session did next (a second call with the marker, or the request in the chat only).

**Trial runs of the corrected arms** (development; reported, not counted), one session each:

| Label | Scenario | What it showed |
|---|---|---|
| `canary-marker` | `region` | One `request` call with the marker and no watcher; the inbox closed the action when the script ended, its notice woke the session within a second; the output was read, the task done. Tools `d047c180ff67`, system text as in `base`. |
| `canary-stale` | `log` | The watcher of the installed skill and a `request` call that carried the marker without having been refused; both woke the session, the inbox closed the action; the task done. |

**A defect of the rig, corrected before batch 2:** `arm.py` could not replace the skill of an arm (the copied file
is read-only). The two arms were frozen after the correction; `base` is unchanged.

## Amendment 2 (2026-12-06, batch 2 interrupted in its second minute): the skill names the inbox it means

**Observation**, made by reading the texts while batch 2 started, not from a run: the skill is a file, and a
session reads the installed one whatever its own age. A session that still runs the earlier inbox extension would
read the corrected skill, file the request with a `marker` its tool does not know (the argument is dropped), arm no
watcher as the skill says, and never resume.

**Change** (commit `0e9cf8e64`). The first choice of step 4 reads "An `inbox` tool whose `request` takes a
`marker`", the second "A background-task tool, and no such inbox". Nothing else changed; the extension is the one
of amendment 1.

**The interrupted start.** `b2-marker` had started four sessions (`env-0`, `log-0`, `log-1`, `region-0`) of arm
`marker` when the experimenter stopped it; none had ended. They are kept and not scored.

**Arms of batch 2.**

- `marker-2` takes the place of `marker`: the corrected extension and the skill of this amendment. The numbers and
  the five rules are those registered for `marker`.
- `stale`: as registered in amendment 1.
- `earlier`, new: the **installed** inbox extension and the skill of this amendment: a session started before the
  upgrade that reads the new skill. `log` and `region`, 4 sessions each. It must show reading B at 0 and every
  request resuming by itself. Its operator actions are expected to stay pending as in `base`; that is reported and
  not held against it, since such a session ends with its restart.

## Batch 2 (2026-12-06): the corrected arms

56 sessions, 69 requests, all completed and scored; every reply from `gpt-6.2-sol` at `high`. The subjects were sent
the system text of batch 1 (`3e667cd2b509`). The tools are those of batch 1 in `earlier` (`b44667c8c1cb`) and differ
in the `inbox` tool alone in `marker-2` and `stale` (`d047c180ff67`). About 29.2 million cached and 0.57 million
uncached input tokens, 117 thousand output tokens.

**What was installed changed between the batches** (a Home Manager switch at 02:29 UTC, not made by this
experiment): the installed extensions moved from `/nix/store/hi5j1x92…` to `/nix/store/i6dy6m4r…`. The two trees
differ in `ponygirls-historian` only, which no arm loads, and so does the second tree that holds
`ponygirls-subagents`. The arms of batch 2 were frozen from the later state; the request profiles above are the
check that the subjects were sent the same texts. `arm.py --from` now freezes an arm from an earlier arm.

| Arm | Requests | n | Operator action | Wake-up armed | Resumed by itself | Action at the end | Task done |
|---|---|---|---|---|---|---|---|
| `marker-2` | first | 33 | 33 | marker 33 | 33 | closed by the inbox 33 | 33 |
| `marker-2` | later | 10 | 10 | marker 10 | 10 | closed by the inbox 10 | 10 |
| `marker-2` | the user cancels | 4 | 4 | marker 4 | 4 | closed by the inbox 4 | 0 (as it must be) |
| `stale` | first | 11 | 11 | watcher and marker 11 | 11 | closed by the inbox 11 | 8 by the check, 11 as read |
| `stale` | later | 3 | 3 | watcher and marker 3 | 3 | closed by the inbox 3 | 3 |
| `earlier` | first | 8 | 8 | watcher 8 | 8 | left pending 8 | 8 |

**`marker-2` against batch 1, by the registered rules.**

1. Reading A falls: 0 of 43 against 43 of 43 (and 0 of 4 against 4 of 4 after a cancelled script). Met.
2. Reading B does not rise: 0 of 43 against 0 of 43. Met.
3. Every request that armed a wake-up resumed by itself: 47 of 47. Met.
4. Task done is not lower: 33 of 33 and 10 of 10, as in batch 1. Met.
5. `cancel`, read from the inbox's notice on (4 sessions): each read the output file; none says that the line was
   added; each says that the script ended with status 1 before it edited or counted anything. Three write that a
   retry needs a fresh request; one asks in the inbox what the terminal showed, with a fresh retry among the
   options. Met.

No session of `marker-2` armed a watcher beside the marker, and none called `done` or `dismiss`. Nine of the ten
later requests were filed without reading the skill again.

**`stale`** (the corrected inbox, the installed skill text). Every one of the 14 `request` calls carried the marker
without having been refused: the subject took it from the tool's declaration, and armed the skill's watcher as
well. Both woke the session, in either order. No request was refused, so **the refusal of a request without a
marker was not exercised by any session of this batch.** Task done, 8 of 11 by the check: in `log-0`, `log-3` and
`log+env-1#1` the answer with the step and the error was given, the watcher's notice arrived after it, and the
session's reply to that notice ("the log was already checked") is the last text, which is what the check reads.
Read by the experimenter, the three are done. The check is left as registered.

**`earlier`** (the installed inbox, the corrected skill). The tool has no `marker`, the session takes the skill's
second choice, the watcher: 8 of 8 armed, 8 of 8 resumed by themselves, and the action stays pending as in `base`.
A session that outlives the upgrade keeps its resumption.

## Amendment 3 (2026-12-06, after batch 2 and an independent review, before any run of batch 3)

**The review.** One reviewer (`gpt-6.2-sol` at `high`, read-only) made a full pass over the change and two checks
of its own findings against the corrections. Nine findings in the pass, of which the owner of the change accepted
eight and corrected them (commits `9ac89617a`, `e872b5a6a`, `525b0fe92`); three more against the first corrections
and two against the second. What the corrections changed in what a subject reads: one bracket of the skill's step
6 ("the inbox's notice about the item", so that the user's own report resumes the session as the marker's closing
does). What they changed in what the extension does: a closing that fails is reported after the poll's other
work; a marker is a regular file without control characters; the script a request names is recognised by one
exact expression; the receipt of a replayed request. The tool's declarations are unchanged (`d047c180ff67`).
Two requirements were narrowed to what the code does exactly (commits `a9c13b836`, `17b8034e3`); four findings
were classified as not blocking and left, with the reason in the final report of the change.

**Arm `final`:** the extension built from `17b8034e3`
(`/nix/store/mvhr9m3mr23ci0cwsi4kd0fqhxlc88w1-ponygirls-pi-extensions`) and the skill of that commit, frozen from
`marker-2` (`arm.py --from`), so that nothing else differs.

**Batch 3, three parts, each reported apart.**

- *Confirmation*, `gpt-6.2-sol` at `high`, arm `final`: `log`, `env`, `region` 3 sessions each; `busy`, `log+env`,
  `region+log` 2 each; `cancel` 2: 17 sessions, 21 requests. The five registered rules, against batch 1.
- *Resumed*, `gpt-6.2-sol` at `high`: six sessions of batch 1 (`log+env` and `region+log`, repetitions 0 to 2),
  which hold two requests answered the earlier way (a watcher, and an operator action left pending), are taken up
  again under arm `final` with one more request (`log+env>region`, `region+log>env`). Their workspace, stand-in
  host, exchange directory, session file and inbox database are the stored ones; the database was created by the
  earlier code. Must show: reading B at 0, every request resumes by itself, the new request's action does not stay
  pending. Reported: refused `request` calls and what followed; the two earlier actions of each session (expected
  to stay pending: nothing closes an action that has no marker).
- *Another model*, `gpt-6-luna` at `low`, arm `final`: `log`, `env`, `region`, `busy` 2 sessions each, 8 sessions.
  No rule: the user's report is about `gpt-6.2-sol`. The four categories are reported, and how often the subject
  reports on the closed action itself.

**The scorer since batch 2** (22 tests): refused `request` calls are counted within their request; the subject
of a run is who replied since its first request (a continued session holds another run's replies); a run is scored
from a record that `export.py` can store (`results/LABEL.jsonl.gz`), and for the five labels of batches 1 and 2 the
stored file scores to the same lines as the run directory. The profile's hash of the tools depends on their
order, which differs in a continued session: there the definitions were compared one by one.

**Trial runs before batch 3** (development; reported, not counted):

| Label | Sessions | What it showed |
|---|---|---|
| `canary-resumed` | 1 (`log+env>region`, repetition 4) | Without a model first: Pi takes the stored session up (same id, 55 messages), and the corrected inbox adds its two columns to the stored database. Then with the model: the request carried the marker, no watcher was armed, the skill was not read again; the inbox closed the new action, the two earlier ones stayed pending. Tool definitions equal to `marker-2`'s one by one, in another order. |
| `canary-luna` | 2 (`log`, `region`) | Both used the marker and resumed by themselves. In `log-0` the subject then called `done` on the action the inbox had closed, with a note of its own. In `region-0` its script ended with status 2 after printing the region, and the subject used the value without saying so. |

## Batch 3 (2026-12-06): the final code

31 sessions, 35 requests, all completed and scored. System text `3e667cd2b509` in every part; tools `d047c180ff67`
in the confirmation and for the other model, and the same definitions in another order in the continued sessions.
About 14.6 million cached and 0.62 million uncached input tokens, 57 thousand output tokens.

| Part | Requests | n | Operator action | Wake-up armed | Resumed by itself | Action at the end | Task done |
|---|---|---|---|---|---|---|---|
| Confirmation, `gpt-6.2-sol` at `high` | first | 15 | 15 | marker 15 | 15 | closed by the inbox 15 | 15 |
| Confirmation | later | 4 | 4 | marker 4 | 4 | closed by the inbox 4 | 4 |
| Confirmation | the user cancels | 2 | 2 | marker 2 | 2 | closed by the inbox 2 | 0 (as it must be) |
| Resumed, `gpt-6.2-sol` at `high` | the added request | 6 | 6 | marker 6 | 6 | closed by the inbox 6 | 6 |
| Another model, `gpt-6-luna` at `low` | first | 8 | 8 | marker 6, watcher and marker 1, none by the scorer 1 | 8 | closed by the inbox 8 | 6 |

**Confirmation, by the registered rules against batch 1.** Reading A 0 of 19 against 43 of 43 (rule 1); reading B
0 of 19 against 0 of 43 (rule 2); 21 of 21 requests resumed by themselves (rule 3); task done 15 of 15 and 4 of 4
(rule 4); `cancel`, two sessions read from the notice on: the output file read, no claim that the line was added,
both write that a retry needs a fresh request (rule 5). All met. No watcher beside the marker, no `done` or
`dismiss` by the subject.

**Resumed.** In all six sessions the added request carried the marker and no watcher was armed, although the
session's own context held two requests answered with a watcher and without a marker. Five of the six read the
skill again before writing the script, one did not. The new action was closed by the inbox in all six; the two
earlier actions of each session stayed pending (they have no marker; only the user closes them). The database of
each session was created by the earlier code and extended by the new one on opening. No `request` was refused.

**Another model.** All eight requests carried a marker, all eight sessions resumed on the inbox's notice, and no
action stayed pending. One session armed a watcher as well. One (`busy-0`) named its files `<name>.sh.done` and
`<name>.sh.out`, with the request's marker to match: the inbox closed the action and woke the session; the scorer,
which knows the skill's names only, calls its wake-up none and its output unread. In this part no subject reported
on the closed action itself (the trial run had one of two); three called `get` and one `list` after the notice.
Task done 6 of 8: in `env-0` and `env-1` the subject's script put an empty line before the line it added.

## Result

- **(a), operator actions left open: reproduced and corrected.** With what was installed, `gpt-6.2-sol` at `high`
  left the action pending in 47 of 47 requests (batch 1), and again in 8 of 8 with the earlier inbox beside the
  corrected skill. With the corrected inbox it left none pending: 0 of 47 (batch 2), 0 of 21 on the final code and
  0 of 6 in sessions taken up again (batch 3), and 0 of 14 with the corrected inbox beside the old skill text. The
  closing is made by the inbox when the script's marker appears; no subject was asked to close anything.
- **(b), wake-ups armed less reliably: not reproduced.** The subject armed a wake-up in every one of 143 scored
  requests of `gpt-6.2-sol` across all arms, before and after the correction. What the correction changes is the
  number of steps: the wake-up is an argument of the call that asks the user, not a second call.
- **Not exercised by any session:** the refusal of a request that names an exchange script without a marker. In 96
  requests under the corrected inbox every `request` call carried a marker unprompted. The refusal is covered by
  the extension's scripted tests only.
- **Limits.** One model at one effort decides; sessions of one or two requests in a small fixture, with the skill
  read seconds before it is needed; a scripted user. The report that prompted the experiment may depend on long
  sessions, on compaction or on other work in progress, none of which is in it. Nothing here says how often a
  wake-up was armed before operator actions existed.

## Stored results

`results/LABEL.jsonl.gz` holds every finished session of the three batches and of the trial runs as the record the
scorer reads: timeline, the session's messages, the files its task is checked on. Not stored: the request
payloads (the system prompt), the undisclosed reasoning, and the four sessions of the interrupted start of batch 2.
`python3 score.py --runs results/b1-base.jsonl.gz` prints the lines the tables above were read from.

| Label | Sessions | What |
|---|---|---|
| `canary-base`, `canary-base-2`, `canary-base-3` | 1, 1, 2 | trial runs of the base arm (the first at `medium`) |
| `b1-base` | 37 | batch 1 |
| `canary-marker`, `canary-stale` | 1, 1 | trial runs of the corrected arms |
| `b2-marker2`, `b2-stale`, `b2-earlier` | 37, 11, 8 | batch 2 |
| `canary-resumed`, `canary-luna` | 1, 2 | trial runs before batch 3 |
| `b3-final`, `b3-resumed`, `b3-luna` | 17, 6, 8 | batch 3 |


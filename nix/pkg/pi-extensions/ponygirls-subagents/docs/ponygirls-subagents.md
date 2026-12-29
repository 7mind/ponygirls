# ponygirls-subagents — supported versions, recovery, limitations

## Supported versions and platforms

- Repository-patched pi of the version that `VERIFIED_SDK_VERSION` in `src/types.ts` states
  (`@earendil-works/*` namespace). The worker imports the
  **built** package tree (`dist/index.js`, `pi-ai/dist/compat.js`,
  `typebox`) from `PI_SUBAGENTS_SDK_ROOT`, which the home-manager pi wrapper
  sets to the exact pi derivation it runs. Unset, spawning fails with an
  explicit error. Use this flake's derivation, including its retained custom-message
  ingress/flush/reload patch: a matching version string alone does not establish
  protocol compatibility. Other pi builds are untested and unsupported.
  External delegation additionally pins the five-argument tool-runtime
  adapter (`tool-definition-wrapper.js`): public `AgentTool.execute` has four
  arguments, but the runtime forwards a fifth `ExtensionToolContext`. The
  narrow adapter (`src/governing-runtime.ts`) names that contract without
  private session access; if the runtime signature drifts, external dispatch
  fails visibly rather than bypassing grants.
- Node **24.x** (type-stripped `.ts` worker fork; `node --test` suites).
- OS: **x86_64 Linux** and **Apple Silicon macOS** for managed `none` and
  `worktree` isolation. `sandbox` isolation additionally needs Linux bubblewrap
  (`bwrap`) with user-namespace support: the backend probes it before
  running a job and rejects with `SANDBOX_UNAVAILABLE` when unsupported;
  there is no macOS/Windows sandbox backend and a sandboxed job is never
  silently replaced with host execution. Distributions that restrict
  unprivileged user namespaces (Ubuntu 24.04's AppArmor default) fail the
  probe, so every tool of a sandboxed child returns `SANDBOX_UNAVAILABLE`
  until bwrap is allowed.

## Model-facing IDs

Agent, task-run, message and join references are decimal strings, assigned
from the Pi profile's `model-ids/references.sqlite` and scoped to the governing
session and ID kind. Keep that file with the profile when moving a session.
A reference grants no access: the supervisor still checks visibility, ownership,
task association and question state. The worker channel, journal, history feed,
mailbox receipts and filesystem paths retain their native identities. Review and
candidate names such as `review-1` and `candidate-1` remain local to the run.

No transcript migration is required. The tools accept native UUIDs from older
turns. A live tree retained across an upgrade by `/reload` may still produce UUIDs
in its workers, notices or reviewer feedback until restart. If a command was
accepted but displaying its IDs failed, inspect the tree before repeating it.

## Supervisor recovery procedure

1. Inspect `list_agents` and capacity feedback before solo fallback. Its
   `capacity` reports current use against the effective limits
   (`maxRunnable`, `maxResidentWorkers`, `maxOpenAgents`; defaults 16, 24, 48,
   configurable in `subagents-policy.json`). The open-agent cap counts open
   identities, including idle/nested agents and managed reviewers. Closing a
   subtree reclaims its slots after cleanup and durable closure; closed
   identities cannot resume. Runnable saturation parks work (one pool for the
   whole tree; `wait_agent` releases the waiter's slot); resident saturation
   can clear when eligible idle workers are evicted.
2. Reuse settled open ordinary agents with `send_message(mode="task")`. The
   governor may reuse any eligible descendant, including nested agents; capacity
   feedback lists all eligible descendants within the caller's authority. The
   retained model does not follow governing-session provider/model changes.
   For an explicit change, pass `model: {provider, id, thinkingLevel?}` on that
   task. Only an owner/governor can do this, and root `allowedModels` applies.
3. Model switching requires a current validated native checkpoint, known usage,
   no admission hold, and a quiescent, non-gated target: no running/starting,
   queued/parked, joining, checkpointing, loading, recovery-uncertain, or owned
   work. Wait for transient states; do not discard history when capture fails.
   Acceptance journals model and task together; replay retains the same identity,
   history, grants, workspace, and cumulative billing. Worker reload records the
   explicit native model/thinking selection without rewriting historical messages.
4. Same-model reuse is distinct from checkpoint-ready switching. A fresh required
   review panel still needs fresh managed identities; ordinary reuse cannot
   replace it. Unresolvable models and failed checkpoints are visible failures,
   never an implicit provider fallback. Unknown usage remains sticky; switching
   does not reconcile it or make outstanding billing disappear.
5. Use `close_agent` on an unneeded subtree to reclaim open-agent slots. The
   governor may close any subordinate, including nested agents; a child controls
   only its own descendants. Associated managed reviewers are included. Repeated
   or overlapping closes release each identity once, only after its durable close
   fact. Historical identities, paths, sessions, results, worktrees, and cumulative
   creation/usage accounting remain; no extra kill/reset tool is required.
6. Recovery reconstructs open capacity from final journal lifecycle states,
   including journals written under the former lifetime cap. Eviction frees only
   resident resources, not an open identity slot. Retained-file cleanup is separate.
   Closing does not establish that uncertain/background-owned effects stopped,
   reconcile billing, or clear recovery holds; inspect and join/manage backend
   effects explicitly. If safe reuse or enough open slots for a required panel
   remain unavailable, report **delegation unavailable** before solo fallback.
   Never reopen tombstones or bypass reviews. Report independent delegated review
   as **not performed** when unavailable; do not relabel self-review as independent
   review.

See [Capacity recovery and retained models](../README.md#capacity-recovery-and-retained-models)
for the tool example and limit defaults.

## Extension reload and provider accounts

A compatible Pi `/reload` detaches the old extension runtime but keeps the process-local
supervisor and workers alive. The newly loaded runtime reattaches the current
model registry, delegated-tool event bus, UI status, and notice sink. Journal
notices produced in the detach/attach gap retain their cursor and are delivered
once after reattachment. If no compatible runtime reattaches within 30 seconds,
the detached binding retires itself and shuts the subtree down rather than
orphaning workers. Switching sessions or quitting is immediately terminal. A
reload that changes or invalidates `subagents-policy.json` is also terminal for
the live subtree so the replacement supervisor applies the new authority and
scheduler limits; durable files remain available to recovery. Reloading after
an upgrade from a version without tool sets likewise replaces the supervisor
and stops running agents and their background tasks. On resume, the recorded
concrete grants, including those from older journals, can narrow but never
expand. Changed defaults and set definitions apply to new spawns.

A retained worker keeps its native Pi conversation and selected model across
`/reload`. Built-in and declarative providers read the approved host
`auth.json` on each provider request, so changing the authenticated account is
used by the next request without replacing the worker or transcript.
Parent-registered portable providers likewise resolve credentials through the
current governing model registry for every request. That registry remains
available during the bounded handoff and is replaced with the newly attached
registry after reload.
The account itself is not persisted in subagent state. If the replacement
account cannot use the selected provider/model, the next request fails visibly;
there is no fallback to the previous credential, another account, or another
model.

This handoff is process-local. A Pi process exit cannot preserve a live network
request or worker process; the durable recovery procedure above applies on the
next start. Governing-session external tools are generation-scoped: a new such
tool call during the detach gap is rejected without effects, and after reload
they become available once a fresh governing subagent tool context has been
captured. Native child tools and provider requests do not have that dependency.

## Isolation

Chosen per child with `spawn_agent`'s `isolation`; a child is never less
isolated than its owner (`none` < `worktree` < `sandbox`). Omitted, it is
`worktree`, or the owner's isolation where that is stricter.

- **`worktree` (default):** tool jobs run on the host as the user, with the
  governing pi process's environment and network. A writer gets its own
  worktree of the owner's checkout at the same project-relative directory,
  from a committed base (`base_commit` is required when the checkout is
  dirty, and the worktree does not contain the uncommitted changes); its
  changes stay there (`workdir` in the spawn result and agent status) and
  are never merged back. Readers read the owner's directory in place. No
  policy file is needed; writers need a git checkout with a commit.
- **`none`:** host execution in the owner's working directory. Writers edit
  it in place; nothing locks two such writers against each other. A gated
  writer needs a git checkout: its candidate is the live checkout's changes
  relative to `HEAD`, the user's own uncommitted edits included, and any
  edit during review supersedes it.
- **`sandbox`:** the bubblewrap view below over a registered repository
  (`repo_id`); a writer gets its own worktree.

### Selecting a source repository (`repo_path`)

The governing session can pass an absolute `repo_path` when spawning a
managed `worktree` writer. It must resolve to a committed Git work tree's
top-level directory equal to or beneath the canonical governing cwd. This
allows a session started in a non-Git parent directory to allocate a fresh
worktree from a descendant repository, without assigning that source as an
in-place workspace or changing policy grants.

Validation precedes admission and allocation. Relative/NUL-bearing paths,
readers, other isolation modes, and combinations with `repo_id` or
`workspace_path` are `INVALID`; nested callers are `FORBIDDEN`. Canonical
outside/ancestor targets, symlink escapes, and overlap with supervisor
storage or current/retained managed worktree pools are `POLICY_DENIED`.
Missing directories, non-Git/bare/unborn repositories, and directories
below a Git top-level are `WORKSPACE_UNAVAILABLE`.

The selected source owns `base_commit` resolution and the existing dirty
checkout precondition. The writer starts at the new worktree's root, with
its allocation-owned Git directory and base commit used for fingerprinting,
checks and reviewers. Source aliases are resolved at selection; later task
reloads keep the recorded allocation rather than following the selector
again. Skills, context files, tool/repository grants and pool provenance
keep their existing contracts. With no selector, the existing owner cwd
and project-relative worktree directory behavior is unchanged. Readers
continue to use the owner's directory and cannot select `repo_path`.

### A workspace the caller prepared (`workspace_path`)

A governing session that prepares its own git work tree per child (and
later commits and removes it itself) passes it as `spawn_agent`'s
`workspace_path`. The child then runs there under `worktree` isolation,
with host tool jobs, exactly as it would in a worktree the extension made:
that directory is its working directory and, for a writer, the tree
`write`/`edit`/`bash` are meant for. As everywhere under host isolation,
this is not a filesystem boundary.

- **What is verified at spawn** (before any capacity is charged):
  the path is absolute (`INVALID`); it resolves to an existing directory
  (`WORKSPACE_UNAVAILABLE`); the resolved path does not overlap the
  supervisor's root store or the host agent directory,
  and is not the governing session's own checkout (a directory containing
  its working directory) unless `workspaceOwnerCheckoutAllowed` is `true`
  (`POLICY_DENIED`); it is the top-level directory of a git work tree that
  has a commit — a main checkout or a linked worktree, not a subdirectory
  of one and not a bare repository (`WORKSPACE_UNAVAILABLE`). Nothing else
  is checked: the tree may be dirty, on any branch or detached, and of any
  repository.
- **Combinations.** Only with `isolation: "worktree"` (the default) and
  without `base_commit`; `none` and `sandbox` are refused with `INVALID`.
  A sandboxed view is built from a registered repository, and its authority
  is that registration, not a path. Only the governing session may pass
  it: a child's `spawn_agent` does not offer the parameter (`FORBIDDEN`).
- **Ownership stays with the caller.** The extension never creates,
  resets, cleans, removes, or prunes the directory or its git registration,
  on any path: startup failure, settlement, interrupt, close, shutdown, or
  recovery. Of its own accord it runs only read-only git commands there
  (`rev-parse` at spawn; `status` and `diff` for a gate fingerprint, with
  optional locks off). Two children given
  the same directory are not locked against each other. A nested writer
  spawned by such a child still gets a worktree the extension makes from
  that repository (under the root store), which registers a worktree in the
  caller's repository.
- **Gates.** The git dir and `HEAD` found at spawn are recorded with the
  agent; a gated writer's candidate is the tree's changes relative to that
  commit (committed, dirty, and untracked, uncommitted edits already there
  included), fingerprinted through the recorded git dir even if the child
  rewrites the tree's `.git` file.
- **Recovery.** The resolved path is journaled with the agent. Replay never
  touches the directory. If its owner removed it meanwhile, a lost run
  settles by the usual rules with `workspace <path> no longer exists` in
  its detail, and any later task for that agent fails with
  `WORKSPACE_UNAVAILABLE` instead of starting a worker.

Under host isolation the `reader` profile is a tool list, not a boundary,
and gate checks can modify sources. Host jobs run as their own process
group, which is killed when the job ends, times out, or is cancelled; a pi
process that crashes cannot kill them (there is no `--die-with-parent`
equivalent), so recovery treats their effects as uncertain.

## Tool sandbox view

Every sandboxed tool job runs in a fresh bubblewrap view built on an empty
root (an allowlist, never `--ro-bind / /`): read-only system runtime
(`/nix/store`, `/usr`, `/bin`, `/lib*` when present), `/etc/passwd`,
`/etc/group`, and `/etc/alternatives`, the host `PATH` directories (except those under `$HOME` and
setuid wrapper directories), the agent's approved read roots and the
directories of the skills it was given, its own worktree (writers,
read-write), and private scratch as `HOME`/`TMPDIR`.
New PID/IPC/UTS/network/cgroup namespaces, a new session, no inherited
environment, death with the parent. The root store and the host agent
directory (credentials) are hidden even where a read root contains them.
Host git never follows a worktree's `.git` file: it targets the git dir
recorded at creation, with hooks, fsmonitor, and external diff/textconv
disabled, and candidate fingerprints are computed without a shell.
A worktree candidate covers the allocation base..HEAD committed delta plus
dirty/untracked files and explicit promised outputs (content and mode);
exceeding the file cap fails closed instead of silently partial.
- Git required for writer worktrees.

## Writer background tasks

Only an ordinary writer with the shell grant gets `bg_task`. No external
grant, including a wildcard, can delegate the governing session's `bg_task`.
Commands run through the same executor and view as `bash`; there is no
`cwd`, notification or arbitrary signal option. A task belongs to one
execution generation. Its decimal `background` reference is session-scoped,
not authority: another agent, a later task or a repair generation cannot use
it. See [examples](../README.md#writer-background-tasks).

Set `backgroundTasks` in `subagents-policy.json` to override any of:
`perAgent` (4 running tasks per writer), `total` (16 per supervisor),
`maxLifetimeMs` (7200000, two hours) and `logMaxBytes` (16777216, 16 MiB).
These limits must be integers from 1 to 2147483647 with `perAgent <= total`.

- `spawn`: supply a label (up to 128 bytes) and command (up to 32 KiB).
  A positive `timeout_ms` may shorten the configured lifetime. `terminate` requests a stop and
  joins it. `list` pages newest first (up to 20, continue with `nextCursor`
  as `cursor`).
- `wait`: no model request or runnable lease while parked. `reason` is
  `ended`, `timeout` (default wait 30 seconds), `cache_window`, `steer` or
  `interrupt`. An abort may discard the reply. A shortened wait uses the
  latest provider request and the [same cache heuristic as wait_agent](../README.md#waits-and-the-prompt-cache);
  fair lease reacquisition may delay delivery. Wait again if still running.
  A task does not block `wait_agent` or send completion notices.
- `logPath` is a private file under the session root, outside the worktree;
  the supervisor binds just that generation's log directory read-only in
  its sandbox tool views. Logs are retained with the session. Use `read`,
  `grep` or `bg_task read` (byte `offset`, `limit` up to 8192, continue at
  `nextOffset`). Pages stop before a split UTF-8 character, except that a
  limit smaller than the first character returns that whole character to
  make progress. The supervisor drains stdout and stderr in arrival order,
  keeping up to `logMaxBytes` per log. Later bytes are dropped (`logCut:true`)
  but still feed the tail (last 2 KiB, at most 30 lines; a shorter suffix
  if needed to fit the JSON reply). This bounds
  captured output, not unrelated writes by a host command. Exit code or
  signal, timeout, termination and duration are independent of log text.
- On settlement (before gate capture), worker loss, interrupt, close,
  recovery and shutdown the broker stops outstanding tasks. A compatible
  `/reload` retains the supervisor and tasks. A policy change, expired
  handoff or quit stops them before releasing journal ownership. Sandbox
  confirmation requires executor close and death of the PID namespace.
  For sandbox tasks the launcher starts a new session (`setsid` via Node's
  `detached` spawn) instead of asking bubblewrap for `--new-session`. The
  launcher is a session leader without a controlling terminal, with stdin
  disabled and stdout/stderr piped, so tasks inherit no controlling terminal.
  This keeps namespace init in the launcher's process group. A startup barrier
  holds the command until the supervisor knows the namespace PID; an early
  stop kills the group instead of releasing the command.
  A command that signals its entire group (for example, `kill 0`) also
  signals the launcher. This can end the task even if the command itself
  traps or ignores the signal. Signal individual children instead.
- On the host, confirmation requires an empty process group. A process
  that leaves the group is not tracked or stopped with the task. After
  confirmation the supervisor allows up to one second for buffered output
  to drain. If a detached process still holds stdout or stderr, the
  supervisor closes its end of the pipe. Later writes fail as with a
  closed `bash` pipe. The task outcome in the journal and the `wait`,
  `list` and `read` replies include `detachedOutput: true`. This does not
  change the command's exit evidence or quarantine the writer.
- A stop unconfirmed after five seconds makes even an
  otherwise successful generation `uncertain` and quarantines the writer.
  The supervisor still charges that execution to the running-task limit.
  Late confirmation frees capacity but does not rewrite the outcome or
  remove quarantine.
- Only launch intent and the observed outcome are journaled, not a command
  to replay. A supervisor crash may leave host processes alive. An intent
  without confirmed outcome makes the lost generation `uncertain` and
  quarantines the writer against replacement execution. Inspect processes,
  logs and workspace before starting a replacement elsewhere; never signal
  a guessed PID.

### Optional digests for writers

`bg_task spawn` accepts `digest` (up to 4096 bytes), for example `"bazel"`, `"junit"` or
`"./show-errors"`. Without it the usual tail is returned. A slash means an
absolute path or a path relative to the command's working directory. Names
are looked up first in `.pi/digests/` at the writer's workspace root, then
in `digests/` under the user's Pi agent directory if visible, then among
the shipped programs. A broken nearer entry still shadows a farther one.
Lookup and execution share a single job with the writer's `bash` authority,
working directory and environment, inside the sandbox for sandboxed agents.
The helper checks for Node 22+ with TypeScript execution enabled, trying
the supervisor's Node first, then candidates on the existing job `PATH`.
No interpreter is copied or mounted. If none is usable, the
reply includes the tail with a diagnostic.
For a sandboxed writer whose view does not show the installed extension,
the helper and the digest module (seven fixed files) are copied into the
generation's private log directory, which the view already binds read-only.
Known limit: whether the installation is visible is judged by its path as
the loader spells it. If that path holds a symbolic link that the view shows
while hiding the link's target, the helper is absent in the job and each
digest of that agent falls back to the tail with `digest helper failed`.
The program gets the [BG_* variables](../../task-digest/README.md) and no
stdin. It can write anywhere the writer's shell can.

The digester runs once when a command exits, times out or is explicitly
terminated. It uses the same task slot. A wait stays parked until the text
is ready unless interrupted, steered or released by the wait timeout or
cache window (`state: "running", phase: "digesting"`; wait again). Ending
the generation cancels a running digester and does not start a new one.
A known unconfirmed stop also prevents later digest launches in this generation.
A ten-second supervisor deadline releases the reply with a timeout diagnostic
if the helper has not reported, even if stop confirmation is still
pending. The charge, stop bound and quarantine rules above still apply.

`wait` and `terminate` keep the original exit evidence and `logCut` flag:
when set, the digester could read only the captured prefix. On success
`digest: {source:"digester", digester, text}` replaces `tail`. The module
marks output cut to 12 KiB. On failure, silence or timeout the rolling
`tail` remains, with `digest: {source:"tail", digester, note}`. `replyCut`
marks further trimming for the reply. `list` and `read` show only digest
source and status; `read.text` is still the requested log page.

The task outcome records the requested name or path and digest status,
not its text or diagnostic. `timed_out`, `not_run` and `cancelled` are
supervisor observations. `ran`, `not_found_or_not_runnable` and `failed`
reflect the untrusted helper report; a missing or invalid report is also
`failed`. None is evidence of command success.

## Compact campaign views

Omit `view` on `list_agents` for the usual JSON tree and capacity. Both
compact views are plain text. Each line identifies the agent by the same
decimal reference as the JSON list, followed by its task slug. Permissions
are unchanged: a child sees itself, its parent and its descendants. Question
and task messages involving another, invisible agent are not shown.

```text
list_agents(view="units")
5 parser state=settled outcome=passed mode=gate round=2 verdicts=1:approve head=eb10ef67c6b1 dirty=1 changed=1 outside=1 tasks=1 failed=0 agentReady=true agentOpen=0
capacity runnable=0/16 resident=1/24 open=1/48 queued=0 created=1 reserved=0
```

- Rows follow the tree order, including reviewers and closed agents. The
  footer reports shared capacity; `omitted` counts any rows left out to fit.
  Verdicts are for the main agent's current round in panel order (positions
  start at 1; `moreVerdicts` counts any beyond the first 32 received).
- Writer facts describe the last ended run (`previousRunFacts` when that
  isn't the current run). `dirty` counts uncommitted entries; `outside`
  includes paths omitted from the detailed view. `overlap` means a later
  execution overlapped observation. `tasks` includes omitted jobs; `failed=?`
  means incomplete evidence. No observation is inferred for an old journal.
- `agentReady` and `agentOpen` summarize the worker's own statement, never a
  gate decision. A requested but absent statement is `pending` or `missing`.
  `asksGovernor` marks a live question to the governing session.

```text
list_agents(view="history", cursor=80, limit=1)
2026-12-28T20:55:30.153Z 5 parser gate.decision round=2 candidate=candidate-2 reviewer=1 verdict=approve
cursor=85 end=false
```

Only `view="history"` accepts `cursor` and `limit`. History starts after
`cursor` (default 0), oldest first. A cursor at the journal end returns no
events; one beyond it is refused with the current end. History includes spawns
(initial task acceptance for ordinary agents), follow-up task acceptance,
questions and answers, gate registration, round admission with candidate,
check counts, reviewer verdicts or failures, run endings including gate ends,
facts, statements, closures and quarantine. Check counts use only recorded
round evidence, not the separate re-run at approval. Use `read_agent` for
individual reports. Neither view includes agent prose, job labels or paths.
Names are shortened, stripped of terminal escapes and percent-encoded.

Both replies fit 24,000 characters, with whole lines only. History returns
up to `limit` events (default 20, range 1–100), reserving room for a full
line before reading. To bound synchronous work even in a quiet stretch it
examines at most 4,096 journal records per call. Continue from the last
sequence consumed, including skipped records, until `end=true`; a page can
contain only the footer. Reopening with the same profile reproduces history
and the journaled unit fields. Live execution state, question deadlines,
pending observations, storage health and capacity are not durable snapshots.

## Review copies

`run: true` applies to one reviewer: alongside `model` for a single reviewer,
or on a `reviewers` entry in a gate or advisory review. It requires a writer
with Git and shell authority. Omit it or set it false for read-only review.
It grants no external tools, messages, nesting or background jobs.

For each evaluation the supervisor initializes a separate Git repository
under the session's `review-copies/<reviewer-id>` with the source common
object directory as an alternate. It checks out the **frozen** commit detached,
without a remote, inherited config, hooks or content filters. Changes to refs,
configuration, the stash or the work tree stay in the copy. A disposable
local Git identity enables stashes and test commits. Read expanded filtered
files such as LFS content in the original. Ignored outputs and submodule
contents are not copied. Even with `retain: true`, only the conversation
continues: each round and each fresh attempt after a failed recheck gets a
new checkout at the same path, subject to the same read-only fallbacks.

- A moving or unknown HEAD, staged, unstaged or untracked non-ignored changes
  at freeze, [index flags](#post-pass-command), inaccessible objects or an unsuccessful checkout (120 s total)
  fall back to ordinary read-only review. The prompt, `gate.review_copy`
  and `read_agent view=reviews` identify the copy or the fallback reason.
- `write` and `edit` only change regular files inside the copy, not links.
  `bash` uses the writer's isolation and timeouts (120 s default, 600 s max).
  The sandbox has no network; only the copy and normal scratch are writable.
  The original remains read-only. The alternate must already be readable in
  the sandbox. The writer cannot write the source Git administration from
  its sandbox to commit changes, so changed sandbox worktrees normally
  receive read-only review. **Host shells are not confined.** Never modify the original;
  the approval-time fingerprint check remains the safeguard. Observations
  from reviewer commands go in finding text, not controller evidence refs.
- Evaluation teardown stops foreground commands as for a writer, then removes
  the copy. A detached host process is not covered. An unconfirmed stop or
  failed copy removal ends even an advisory review as `gate_error` without
  erasing a submitted verdict. On an unconfirmed stop the supervisor
  leaves that copy in place to avoid racing a surviving process and records
  the reason in `gate.review_copy_left`. Reopening removes abandoned copies;
  any unremovable leftovers are reported and
  never reused. A reviewer command without a confirmed outcome is not resumed.
- Budget a checkout per enabled reviewer per round. On bigvm0 on 28 Dec,
  with three concurrent builds, a 313,843-file alternate-based checkout took
  31 s and several GB; deletion took 8.5 s. This measurement used user Git
  configuration and included LFS hard links (1.4 GB under `.git`); this
  implementation disables those filters to avoid writable links to the source.

## Retained reviews

`retain:true` belongs beside `model` on a gate or on an individual member of
`reviewers`, never on a whole panel or an advisory `review`. Leave it off
for independent readings. Round one gets the full rubric and task. Later
rounds check that member’s own findings and the corrections, not the whole
candidate anew. The recheck carries the current response, fingerprint and
check evidence, up to 50 paths added, changed or removed from the previous
fingerprint, the reviewer's blocker IDs and targets, up to ten of its
advisories and ten peer blockers. Omitted entries are counted. A correction
can introduce a new blocker; other new observations are advisories.

Each evaluation releases its worker and leases. The journal pins the native
conversation at `submit_gate_decision`. A new worker verifies the pin before
continuing. The only addition to prior history is one accepted result for
the original decision call: the old worker stopped before receiving it.
No earlier entry is edited. After the provider's cache window the context
is cached again at full price; long repairs can erode the saving.

- A missing or mismatched file, refused restore, model or thinking change,
  unknown context size, more than half the window used, or required recheck
  content exceeding 64 KiB gives a fresh full review. `resume_review` starts
  interrupted members fresh. `retry_review` starts a new task run: even
  reused reviewers start fresh, then retain only within the new run.
- If a restored evaluation ends without a verdict, that member alone gets
  one fresh attempt in the same round. A malformed verdict is not a missing
  verdict. `read_agent view=reviews` reports retention or the reason for a
  fresh start, including a failed restored attempt.
- In a recheck only, a revision blocker may set `returns` to one of that
  reviewer's own preceding-round blocker IDs, without the panel prefix.
  The repair names that ID. A second consecutive link (A, B returns A,
  C returns B) stops the loop with `review_limit_reached` and the chain
  instead of a repair, regardless of `maxRounds`. The governor decides
  what to do next.

## Gate checks

Each command check has its own `timeoutMs` (integer milliseconds from 1 through
`gateCheckTimeoutCeilingMs`). The default timeout is 120000. The policy
ceiling is an integer from 1 through 2147483647, default 600000 without the
key or 7200000 in a Home Manager generated policy. Below 120000 set a timeout
explicitly. This ceiling does not change `bash` or `backgroundTasks`.

A check at or below 600000 without `digest` uses the ordinary controller job:
exit code and the first 4000 characters of stdout then marked stderr reach
reviewers, without a log. A longer timeout or an explicit `digest` selects
the task runner **for that check**. Checks run serially per gate, outside
both worker task quotas, before the panel. Only exit code zero counts as
success. A non-zero or absent exit code in that round forbids approval:
no successful recheck can rescue it, so no recheck starts. If the panel
unanimously approves an unchanged candidate whose checks all passed,
the controller reruns them; each recheck must also exit zero.

When check texts together would overflow the 64 KiB review prompt, the
controller shortens them with a cut marker, keeping every ID, exit code
and visible log path. If even the required content with markers does not
fit, the gate reports `gate_error` after running the checks.

A reviewer can request a revision to let the writer repair the failure
in a new round. Unanimous approval despite a failed check, or a failing
recheck, ends the run with `gate_error` (`GATE_INVALID_APPROVAL`). After
this terminal refusal, request repairs in a new gated follow-up task for
the writer. The governing session can use `manage_gate retry_review` to run
checks afresh on the unchanged candidate and distinguish a flaky check from
a repeatable failure. If policy permits, `manage_gate bypass` with a reason records
explicit acceptance and the failed evidence, not approval. Resuming an
interrupted panel retains the round's original evidence.

- Streamed checks use the same workspace and authority as ordinary checks.
  The private session log keeps the first `backgroundTasks.logMaxBytes`
  bytes from both pipes in arrival order. Logs are removed with the session.
  A host reviewer gets the prefix and log path (marked if truncated).
  A sandboxed reviewer gets the rolling tail instead; its view does not
  include the log.
- `digest` selects a [writer digester](#optional-digests-for-writers) by
  name or path. The helper runs once per execution, including a recheck,
  under the check's authority. Only the sandbox helper gets an extra
  read-only bind of that execution's log directory. Reviewers get the
  bounded digest or, on failure, the reason and rolling tail. Neither
  replaces the runner's exit code, signal or timeout. `resume_review`
  reuses recorded evidence; `retry_review` runs fresh checks.
- Interrupt, close, recovery and shutdown (including a reload that releases
  the journal) stop a streamed command or its helper and wait for confirmation
  as for [writer tasks](#writer-background-tasks). An unconfirmed stop ends
  the gate as `gate_error` and quarantines the writer against reuse. Inspect
  the log, workspace and outstanding processes before starting a replacement.

### Scope check

For a Git writer with `scope` and isolation `worktree` or `none`, add
`enforceScope: {}` to the gate at spawn, in `send_message` task mode or in
a replacement `retry_review` gate. This reserves the check ID `scope` and
fails the check if any changed path is outside the writer's patterns.
**No write is restricted.** Without the option, scope is advisory and a
command can use that ID. A reviewer can cite `scope:output`.

The supervisor observes the paused candidate before command checks, using
[the facts helper and its limits](#observations-after-settlement), not the
writer's shell or the later facts record. It compares with the allocation
commit by default. To exclude changes merged from another line, use
`enforceScope: {ref: "refs/heads/main"}`. Supply a full ref, an unambiguous
short branch or tag name, or a full commit ID, not a revision expression.
The ref may be at most 1024 UTF-8 bytes.
The helper takes Git's merge base with HEAD and reports if Git chose among
several. Choose a separate integration line: if the ref points to HEAD or
a descendant (for example, the writer's own branch), the merge base is HEAD
and only uncommitted changes count. An unresolved or ambiguous ref, missing
merge base, read error or timeout fails the check.

The round records the observed HEAD and comparison base, outside count,
first twenty escaped paths and omitted count. A failed check rules out
approval. Approval rechecks use the recorded pair even if the ref moves;
a changed HEAD fails. Resume reuses evidence (a missing result counts as
failure); retry resolves anew. Post-run facts still use the allocation base.

### Post-pass command

Only the governing session can set `gate.onPassed` on a Git writer, at
spawn, on a gated follow-up or in a replacement `retry_review` specification.
An advisory `review` never runs it. The policy key `gateOnPassedAllowed`
(Home Manager `smind.hm.dev.llm.pi.subagentsGateOnPassedAllowed`) is false
by default. Enabling it authorizes an unattended command after a pass,
without a governing turn. **Get the repository owner's explicit permission
before using it to push or open a review request.**

Use `{command: "./record-approval", timeoutMs: 120000}` for a routine
handover. No `digest` is accepted. `timeoutMs` is optional, with the same
default and ceiling as a check. The controller runs Bash in the check's
working directory, with its authority and environment (read-only worktree
and no network in a sandbox, the user's authority on the host). Above
600000 ms it uses the streamed check path. It adds these variables only
for this command:

- `PI_GATE_TASK_RUN_ID` (native run ID), `PI_GATE_CANDIDATE_ID`;
- `PI_GATE_BASE_COMMIT`, `PI_GATE_HEAD_COMMIT` (the reviewed commit);
- `PI_GATE_AGENT_NAME` (the last component of the canonical agent path).

Initial checks and approval rechecks must all pass, and all reviewers must
approve. The controller then records `gate.on_passed_intent`, keeping the
writer paused until settlement. It does not start the command if policy
has been withdrawn, the candidate was not a clean commit at freeze, or
HEAD, cleanliness or the reviewed fingerprint cannot be verified at launch.
Staged, unstaged and untracked changes count; ignored files do not make
Git status dirty. The hook should use the supplied commit, not assume a
shared checkout cannot change after launch.

Git can hide tracked changes under `assume-unchanged` and `skip-worktree`.
Any such index entry prevents a handover and leaves `run` reviewers without
a shell, even when a sparse checkout deliberately leaves the file absent.
The handover result and the review identify the cause. The same restrictions
apply if the index inventory exceeds 64 MiB and cannot be verified.

Once intent is durable the run ends `passed` regardless of command result.
`task.terminal.onPassed` records the status, exit code, signal, timeout and
up to 2000 characters of output. The end detail summarizes it. Read
`status.onPassed` in `read_agent view=status`; if `omittedForSize` is set,
the paged `view=reviews` report still includes the recorded output.
Steering notices carry the outcome and exit evidence, not the command's
output. Interrupt, close and orderly shutdown stop the job and record
`interrupted` if cancellation wins. Even on the short path, a signal attempt
or cancellation deadline is not proof of exit. An unconfirmed stop quarantines
the writer; a confirmed pre-launch failure does not. Recovery treats intent without
a terminal result as `uncertain`, never reruns it and does not restore a
resumable review over it. A linked retry is a separate run, not a way to
recover a missing receipt; it can execute the hook again.

Any result other than success (exit zero without a timeout, signal or
uncertainty) wakes the governor even under `notify="none"`. Failed commands
are never retried automatically. Their notices use the same acknowledgment
as held ends, including at-least-once handoff across restart. A successful
command follows the ordinary notice setting.

## Observations after settlement

For a Git writer, `spawn_agent scope` is an optional list of up to 64
nonempty relative patterns, each at most 256 UTF-8 bytes, without `..` or
NUL. The `find` matcher handles `*`, `?`, `**`, `**/`, character classes
and brace alternatives. With `/` it matches worktree-relative paths;
without `/` it matches basenames. Scope belongs to `agent.spawned`, not to
a single run. It never restricts writes and is advisory unless the gate
requests a [scope check](#scope-check).

After `task.terminal`, on any outcome, a separate `task.facts` record names
`agentId` and `taskRunId`. Settlement, joins, follow-ups and the gate never
wait for it. No snapshot is atomic. `overlapped: true` means a later run or
generation of this agent started before observation finished. It does not
track other writers. Neither a changed path nor an observed commit proves
who made the change, that it is correct or that a check passed.

- `workspace.base` is the recorded allocation commit, not the previous run's
  head. `head` is the observed HEAD commit. The observer ignores Git
  replacement refs so those IDs refer to the original objects. `shared` is
  true for isolation `none`. Caller-prepared workspaces may also have
  preexisting changes.
- `dirty` counts Git porcelain entries (all untracked files, no rename
  detection). `changed` counts distinct paths in those entries or the
  base-to-head committed delta. Renames count both paths; a dirty reversal
  of a commit still counts. Git-visible mode changes, deletions and submodule
  entries count, ignored-only files and promised-only outputs do not. This
  does not replace the gate's independent candidate fingerprint. System,
  user and repository Git configuration still apply: ignore rules (including
  `.git/info/exclude`) can hide untracked files, and configured clean filters
  can run during status. A clean tree is not a complete filesystem inventory.
  Facts and the scope check see what Git shows; neither protects against a
  host writer changing Git configuration, refs or filters. Like the gate
  fingerprint, the facts resolve `git` on the supervisor's `PATH`. A writer
  with write access to a directory ahead of Git can install a substitute
  and forge the facts.
- If scoped, `outsideScope` lists the first 20 sorted unmatched paths, escaped
  and shortened to 256 characters each. `outsideOmitted` counts the rest.
  Empty scope matches nothing. Match before display escaping or shortening.
- The host helper uses the recorded Git directory and the worker's proven
  worktree, checking linked-worktree pointers in both directions. A removed
  pool alias is not a reason to use a replacement tree. A run that ends
  before any worker was launched in this supervisor (after a restart, or a
  queued run closed before dispatch) is observed through the recorded path,
  so a removed alias then gives `workspace unavailable`. Limits are twenty
  seconds including startup, 1 MiB per Git stream and 64 KiB for the helper
  reply; on a work tree of 370,000 tracked files the helper took under three
  seconds with a warm file cache. On failure (including malformed UTF-8), timeout, shutdown or sandbox
  isolation, `workspace.unavailable` replaces the Git fields. When many runs
  end at once, some observations may reach the deadline and report unavailable.
  Close retains the workspace and does not cancel collection. Shutdown cancels outstanding
  observations without joining. An older journal or a crash can leave no
  facts record; replay does not resample the workspace.
- `tasks` retains up to 64 background jobs in start order across repairs:
  native `id`, `label`, `state`, `exitCode`, `signal`, `durationMs` (unknown
  values null). `tasksOmitted` counts the rest. `tasksFailed` counts all states
  other than `completed`, including termination. Missing outcomes or a bounded
  summary that cannot reconstruct the total give `tasksIncomplete: true` and
  `tasksFailed: null`. A non-Git writer only gets a record if it ran jobs.

`list_agents` and `read_agent view=status` show `lastFacts` for the last
ended run: `pending`, an unavailable reason or the short head, clean flag,
shared flag, changed and outside counts, failed task count and any overlap
or incompleteness flags. Status alone also shows the outside paths. Whole
paths, then summaries, can be omitted to fit the 24,000-character reply limit.

## Worker statements

`spawn_agent(result="record", …)` asks a reader or writer to call
`submit_result` once when done, before its final text, for each task run.
The setting survives reload and reuse. `send_message` refuses `result`;
managed reviewers never get the tool. Without this setting (including
older journals), no statement is expected or shown.

```json
{"ready":false,"open":[{"kind":"question","text":"Should imports preserve blank rows?"}],"notes":"Export is complete."}
```

- `ready` is the agent's own assessment that the deliverable is complete
  as asked. `open` holds up to 16 items: `kind` is `question`, `blocker`,
  `deviation` or `unverified`; `text` is at most 500 Unicode code points.
  Optional `notes` allows 2,000 code points. Empty strings are allowed.
- The record must fit in 8,000 UTF-8 bytes of compact JSON. Invalid calls
  (including unknown fields) give a reason; the agent can correct and retry.
  Each accepted call immediately appends `task.statement` for that agent,
  run and generation. The latest accepted statement wins. A repair keeps
  the candidate's statement and generation visible until it submits its
  own. A new task run, even a linked retry, never inherits a statement.
- `read_agent` shows `status.agentStatement` with its `taskRunId` and,
  for a submission, `generation`. `view=status` selects the current run;
  `view=result` matches the text returned, which may be an earlier run.
  `task_run_id` selects a run explicitly in either view. Read `ready` and
  `open` before the text. Later result pages (`offset > 0`) show `ready`
  and `openCount` instead. If the full record cannot fit beside the status
  or first page, the summary carries `omittedForSize: true`.
- `list_agents` shows just `ready` and `openCount` in `agentStatement`.
  To fit the reply budget it drops facts first, then whole statement
  summaries, from the end. Use `read_agent` for individual details.
- Until submission, `agentStatement.state` is `pending`, then `missing`
  if the run ends without a statement. Neither the statement nor its
  absence affects settlement, dispatch, approvals or gate decisions.

## Results

A task run's result is the final assistant text of its last generation.
Reviewer feedback stays separate: `read_agent view=reviews` pages the complete
concatenation of attributed verdicts and errors from all candidate rounds after
the task settles, with the same `offset`/`length`/`nextOffset` contract.
`result.reviewCount` indicates how many reports are available; `task_run_id`
selects a historical run. Feedback is durable and is not cut at `result_limit`.
A verdict is shown as it was recorded: with the answer text (`reason`) of an
approval or a revision and the advisories of a blocked verdict when the
reviewer gave them. A verdict recorded before the gate kept these two has
neither, whatever its reviewer sent.

- **Retention.** By default the first 8,000 characters are kept. `spawn_agent`
  takes `result_limit` (characters, an integer from 8,000 to 524,288) to
  keep more for every task run of that agent; a value outside that range is
  refused with `INVALID`, never clamped. The maximum is four times a
  128 KiB structured report and bounds one retained result to 1.5 MiB of
  UTF-8. Gate reviewers and gate candidates use the first 8,000 characters
  whatever the limit.
- **Reading.** `read_agent view=result` returns one page of the retained
  text: `offset` (characters, default 0) and optional `length` select it;
  the reply states `totalLength` (retained characters), `offset`,
  `nextOffset` (`null` at the end), `truncated`, and `resultLimit`. A reply
  never exceeds one tool result (24,000 characters of JSON): a page is cut
  to fit and `nextOffset` continues it, so reading until `nextOffset` is
  `null` yields the whole retained text. An `offset` beyond `totalLength`
  is `INVALID`. Offsets count UTF-16 code units, as JavaScript strings do.
- **Truncation is stated.** `truncated` is `true` when the agent wrote more
  than was retained (its text exceeded `resultLimit`, or a large text could
  not be handed over; the latter also leaves a `recovery.event` with phase
  `result_handoff_failed`). For results journaled before lengths were
  recorded it is `true` when the retained text fills the limit.
- **Storage and recovery.** The journal's `generation.settled` record keeps
  the first 8,000 characters (`text`) and the written length (`textLength`).
  A longer retained text is a side file,
  `results/<agentId>/result-<taskRunId>-<generation>.txt` in the root store,
  referenced from that record as `result` (`file`, `bytes`, `sha256`). The
  worker hands such a text over as a synchronized file in the agent's
  session directory, checked against its digest, because one IPC payload
  is capped at 256 KiB. After a restart the reference is replayed and the
  file is validated on every read; a missing or altered file fails that
  read with `RECOVERY_CORRUPT` instead of returning the shorter journaled
  text. Journals without these fields replay with the 8,000-character
  limit. Result files are kept until the root store is removed.

## Root lifetime and storage

One supervisor per governing pi session. Durable state lives in
`~/.pi/agent/subagents/<sessionId>/` (journal, manifest, checkpoints,
worktrees, worker scratch) — outside all child tool views. Setting
`worktreeRoot` in `subagents-policy.json` (null default) relocates only
writer worktrees under `<root>/<sessionId>/worktrees/...`; journal,
manifest, checkpoints, sessions, and tmp stay home, and recorded
allocations keep their absolute paths. The pooled directory must exist (and,
under yolo, have an explicit read-write grant in `yolo.mounts`); unwritable
destinations fail visibly. New allocations land in a single traversal-free
leaf inside the exact session destination (verbatim for ordinary repo IDs,
hashed otherwise). Sandbox tool views hide the pooled root except
the child's own writable worktree (sibling/other-session content stays
masked even under a covering read root), including pools retained from
saved allocations after the option changes — from the recorded
allocation-time namespace, else the exact default, else the namespace
anchored on the recorded repo ID, never marker counting; anything else
fails visibly. An unprovable retained namespace (missing leaf,
missing/emptied/rewritten backlink) fails closed session-wide with
WORKSPACE_UNAVAILABLE — blocking fresh sandbox filesystem operations,
checks, and reviewer file tools in that session until the namespace
re-proves (alias/backlink restored). Closing the stale retained agent
does not clear the hold: closed records are retained and still examined.
Recorded paths are never migrated or dropped. Canonical symlink targets are
masked alongside the configured path, and recorded paths are never
rewritten, migrated, or deleted. The root lock
(`root.lock/`) records its owner's pid, boot id, and process start time; a
live owner keeps it, and a crashed owner's lock is retired atomically by
exactly one successor. Switching sessions or shutting down pi cancels owned
tool jobs and stops workers; runs left active are reconciled when the
session is attached again (below). Ephemeral (`--no-session`) governing
sessions still delegate, but recovery has no native session to restore.
Notice delivery does not depend on session persistence or user-input handlers.

### Notice delivery

`spawn_agent` chooses `notify` for the agent, including future runs. The
owner or another ancestor can override it for a single descendant task with
`send_message(mode="task", notify=...)`, not for a note, steer or reply.
Linked retries and bypasses are new runs with the spawn setting. This controls
only governing-session notices, including for nested agents. It does not
change messages, the owner's waits, `list_agents` or `read_agent`.
Except for the mandatory wake on a failed [post-pass command](#post-pass-command):

- `outcome` (default and old journals) reports every task end immediately.
- `failure` holds only `passed` and `succeeded`, including advisory reviews
  even if feedback contains problems. Every other outcome wakes immediately.
  Use it when a gated pass needs no decision.
- `none` never reports this run's end. Even the last end can be silent;
  use `wait_agent` if you need to join. It can still make other held ends due.

Held ends go out in journal order, in pages of up to 20 lines, with the
next notice or when the tree is idle. Parked starts, waits, descendant joins,
reviews and repairs count as work in progress, even without runnable leases;
managed reviewers share the main run. Work held for manual resume and
explicitly interrupted reviews do not keep the tree busy. Queued tasks count
only if they can start without manual action. This excludes queues on
quarantined agents, tasks behind an interrupted review and tasks blocked
by an admission hold (such as uncommitted billing or a pending receipt).
Governor-bound messages and questions, quarantines,
controller errors and volatile storage alerts are immediate and release
held ends. The volatile alert itself never advances the journal cursor.

Child notices (terminal outcomes, quarantines, controller failures, messages
and questions addressed to the governing session) are drained by one
session-scoped delivery pump whenever the supervisor changes. Every page is
handed to the patched SDK's `pi.enqueueMessage` with
`triggerTurn:true, deliverAs:"steer"`. SDKs without this capability are rejected
before delegation; there is no legacy fallback. While busy, Pi inserts
accepted notices after complete tool results; the next natural model request
consumes them, or a continuation is scheduled when current work would stop.
While idle, Pi starts a coalesced turn containing the accepted notices. No user
input or status polling is required to resume the governing model.

An explicit abort cancels the existing wake intent, not accepted context; it does
not immediately restart the canceled run. `clearQueue()` (for example dequeuing
user input for editing) only clears user input and keeps the wake intent.
Genuinely new child activity can request another turn. Shutdown revokes scheduled delivery and retries;
the border badge independently shows tree counts.

The attachment's journal cursor suppresses repeat submissions, not a durable
session receipt. A successful synchronous `enqueueMessage` return transfers message ownership to
Pi; a pre-acceptance rejection retains the page in the pump. Its scheduling fields
are explicit, and it supports `steer` / `followUp`, not deferred `nextTurn`. Rejected ingress has
three attempts with 100 ms between failures. Pi separately retains its accepted
pending queue and bounds background drain retries to three attempts, reporting
failures through the host's `onError` binding. Later producer activity permits a
new attempt; permanent failure does not spin or hold the active-run flag forever.
A failed disk rollback disables further appends on that session manager: repair
storage and reopen it rather than append behind an uncertain suffix.

Retained ingress appends native context and emits public message events; it does
not replay extension message-transformation hooks. Ordinary `pi.sendMessage` keeps
its existing pipeline and is not an ownership receipt. Retained ingress can and
does request inference independently of that pipeline.

Ownership acceptance is neither model-run completion nor fsync. The pending SDK
queue is in-process. Fresh attachments normally skip old history. The exception
is unacknowledged held ends and failed post-pass commands: replay uses `agent.spawned` and task `mailbox.accepted` settings
and rebuilds the outstanding `task.terminal` lines. Only after Pi accepts a
page containing held ends does the supervisor journal `notice.delivered` through
its last held sequence. Handoff of these lines is exactly once across orderly
reload and clean replay, at least once across a crash: a crash or write failure
between enqueue and this watermark can repeat a line. This guarantees handoff
to Pi, not crash-durable delivery from Pi's queue to the model.

## Model and thinking level

`spawn_agent`, `list_agents`, and `read_agent view=status` expose three fields:

- `model` stays `provider/id`, or `"unresolved"` if there is no selection.
- `requestedThinkingLevel` is the supervisor's selected level, whether explicit
  or inherited. A model switch via `send_message` updates it on acceptance.
- `thinkingLevel` is the effective Pi session level reported by the worker at
  initialization. For example, `high` can become `off` on a non-reasoning model.
  This is a Pi level, not a provider's wire-format effort. It is `"unresolved"`
  until confirmed, including for queued spawns, pending model switches, and
  agents restored from the journal but not yet initialized. A settled agent
  keeps its last confirmed level until it switches selection or starts a reload.

If there is no known selected level, `requestedThinkingLevel` is also
`"unresolved"`. Managed reviewer status uses the same fields.

## Compaction settings of workers

A worker is a Pi session on an agent directory of its own
(`worker-agent-dirs/<agent id>`), whose `settings.json` holds only what the
worker itself writes (cache warming off), and it loads no extensions. What it
compacts with is given by the supervisor at every launch of a worker process
(new agent, reload, restore, gate reviewer), for the worker's model:

| given | from | when |
|---|---|---|
| `reserveTokens`, `keepRecentTokens` | the governing session's `settings.json` compaction block as Pi resolves it: agent directory file, project file when the governing session trusts its project, `compaction.modelOverrides["<provider>/<id>"]` | always |
| `summaryTokens`, `thinkingLevel` | the same block | when the block sets them |
| `compactAtTokens` | `compaction-defaults.json` in the agent directory, by model id | when the file names the model id |

Not given: `compaction.enabled`, and the values of the `ponygirls-compaction`
extension's own layers (`/compaction`: session, project, global).

The supervisor reads through a port (`SupervisorOptions.workerCompaction`,
supplied by `index.ts` from `src/parent-compaction.ts`); the governing
session's project trust is the one its context reported at the latest
attachment or governing tool call. Both files are read in the agent directory
as Pi resolves it, made absolute (`parentAgentDir()`: a leading `~` of
`PI_CODING_AGENT_DIR` expanded, a relative value taken from the process's
working directory), which is where the governing session's own Pi and the
compaction extension read them; the reading refuses a directory that is not
absolute. The values travel in the initialize payload
(`compaction`), which the worker validates like the rest of the payload:
exactly these keys, non-negative safe integers, a thinking level Pi knows, a
positive threshold.

In the worker a `compaction_settings` handler returns them at every resolution
of the compaction settings. `reserveTokens` is `window − compactAtTokens` when
a threshold was given and the session model's window is known and holds it
with Pi's built-in reserve left (`compactAtTokens ≤ window − 16384`),
otherwise the given reserve. This is the rule the `ponygirls-compaction`
extension applies to the same file; both take it and the file's format from
`nix/pkg/pi-extensions/compaction-defaults.ts`. The worker's own
`settings.json` is not written for this and no environment variable carries
settings.

Consequences:

- with a reserve of 100000 in `settings.json`, a worker compacts at window −
  100000 instead of window − 16384, and a worker on a model the defaults file
  names at that threshold (750000 on a window of 1000000);
- a worker on a model whose window is not larger than the given reserve
  compacts at every turn boundary that leaves something to compact, as the
  governing session does on such a model with the same `settings.json`;
- values are resolved at a launch: a resident worker keeps them until its next
  launch;
- a worker's own settings manager reads `<workdir>/.pi/settings.json` only
  when the governing session trusts its project (next section). Given fields
  go before that file; fields that were not given (and settings other than
  compaction) then come from it.

Faults:

| fault | effect |
|---|---|
| `settings.json` (agent directory, or the trusted project's) cannot be read or parsed | the launch fails with the path and the parser's text; Pi itself would go on with built-in values |
| `settings.json` cannot be locked: Pi reads each existing settings file under a lock, a directory `<file>.lock` beside it. Another process holds it beyond Pi's ten retries of 20 ms, a killed process left it (it counts as held for up to 10 s), or the directory cannot be made | the launch fails with the path and the lock's error |
| the compaction block holds a value Pi refuses | the launch fails with Pi's text and the paths read |
| `compaction-defaults.json` cannot be read or decoded | the launch fails with its path; an absent file means no threshold |
| the worker's Pi has no `compaction_settings` event, or its check refuses a value | the worker refuses to initialize with the reason |

A failed launch is reported like any other fault of a launch: `spawn_agent`
returns the error and the agent's task run ends `failed` with the text; a task
that needed a reload ends `failed` with `reload failed: <text>`; a reviewer's
evaluation fails with the text. No worker process or lease stays behind, and
the agent can be given a task again once the file is repaired.

## Project trust of workers

A worker's resource loader is created without extensions, skills, prompt
templates, themes and context files, so the one file of its working directory
its Pi can read is the project settings file, `<workdir>/.pi/settings.json`.
Whether it is read is given by the supervisor at every launch of a worker
process (new agent, reload, restore, gate reviewer):

| given | from | when |
|---|---|---|
| `projectTrusted` | the governing session's trust in its own project, as its context reported it (`ctx.isProjectTrusted()`) at the latest attachment or governing tool call | always; `false` when the supervisor has no source |

The supervisor reads through a port (`SupervisorOptions.workerProjectTrusted`,
a function without arguments that returns a boolean, supplied by `index.ts`
from the session binding's recorded decision: the value the compaction port
uses for the governing project's own file). The value travels in the
initialize payload (`projectTrusted`), which the worker validates like the
rest of the payload: a boolean when present.

In the worker the settings manager is created with an explicit trust option
that is true exactly when the payload says `true`. Pi takes a missing option,
and one given as `undefined`, as trusted, so the option is never left out.

Consequences:

- a worker of a governing session that does not trust its project does not
  read `<workdir>/.pi/settings.json`; a file there that cannot be parsed has
  no effect either;
- a supervisor built without the port tells every worker `false`, and a
  worker whose payload has no `projectTrusted` does not read the file: no
  decision is not trust;
- the decision is one for every worker of the session, wherever its working
  directory is (governing directory, worktree, repository below it, prepared
  workspace, registered repository). It is not narrowed by kind of workspace,
  and Pi's trust file is not consulted for the worker's directory: a worker
  in another tree reads that tree's project file when the governing session
  trusts its own project;
- the decision is read at a launch: a resident worker keeps it until its next
  launch;
- cache warming stays off in a worker whatever the file says (Pi reads it from
  the agent directory's file alone).

Faults:

| fault | effect |
|---|---|
| the port throws, or returns something that is not a boolean | the launch fails with the text, before a worker process exists, reported as the faults of the compaction port are |
| the payload's `projectTrusted` is not a boolean | the worker refuses to initialize (`initialize.projectTrusted must be a boolean`) and makes no session |

## Usage accounting

`usage` in `list_agents` / `read_agent` (per agent) carries `inputTokens`,
`outputTokens`, `cacheReadTokens`, `cacheWriteTokens`, `reasoningTokens`,
`cost`, and `unknown`; the root keeps the same totals over all agents.

- `inputTokens` is the whole prompt as pi reports it per request: uncached
  input plus cache-read plus cache-write tokens. `cacheReadTokens` and
  `cacheWriteTokens` are its two cached parts, so uncached input is
  `inputTokens - cacheReadTokens - cacheWriteTokens`.
- `reasoningTokens` is the part of `outputTokens` spent on reasoning (pi's
  `Usage.reasoning`), summed over the requests whose provider reported that
  breakdown. It is `null` while no request has reported one, never zero.
- `cost` is `null` until a provider reports one. A generation whose usage
  never arrived (worker lost, run closed mid-flight) sets `unknown`; the
  counters then hold what was reported, not the whole spend.
- The journal records each generation as `usage.reported` with `input`,
  `output`, `cacheRead`, `cacheWrite`, `reasoning`, `cost`, `unknown`.
  Records written before the cache and reasoning counters existed replay
  with zero cache tokens and no reasoning breakdown; they do not set
  `unknown`.

## Storage failures (ENOSPC, EDQUOT, I/O errors)

A failed journal write or durability barrier **latches the store unavailable**.
Freeing disk space does not clear the latch: the journal may contain a partial
frame, or manifest publication may have succeeded without its final sync.
Appending again without reopening/reconciliation could corrupt the committed
prefix or duplicate uncertain work. `/reload` retains the same supervisor and
therefore does **not** repair this state.

- New provider requests and task admission are denied with `STORE_FAILED`;
  new broker effects cannot pass their journal-intent barrier. Already-issued
  requests/effects may still finish; this is not proof that effects stopped.
- `list_agents` reports `storageFailure` (cause code, message, observation time).
  Agent status includes the failure and labels its observed state as last known.
  `wait_agent` returns `completed:false, reason:"storage_failed"`, not an ordinary
  timeout or fabricated terminal outcome. Inspection does not need a journal write.
- A volatile storage-failure notice is submitted without writing to the failed
  journal or advancing its cursor. It is retained across process-local reload,
  with bounded ingress retries. It is **not** crash-durable; if the governing
  session also cannot persist messages, delivery may fail visibly there too.
- Shutdown/recovery attempts cleanup for every owned job and worker even if
  cancellation receipts cannot be persisted. Cleanup failures still surface;
  no missing receipt is treated as confirmed success. A failed store close keeps
  the ownership lock rather than allowing a successor behind a possibly live writer.

Repair the filesystem containing the session store (check capacity, inodes and
quotas as appropriate), then restart Pi and reopen the same governing session.
Keep its journal, manifest, sessions, checkpoints and worktrees. Reopening validates
only the manifest-selected prefix and discards an uncommitted tail; committed
corruption remains `RECOVERY_CORRUPT`, not automatic repair. Inspect recovered runs,
worktrees and external effects before explicitly resuming work/reviews. Do not
blindly repeat a command whose acknowledgement was lost. No disk pruning, automatic
restart, in-process journal reset, or replay of uncertain effects is performed.

## Recovery diagnostics

- Attaching a session whose journal holds unfinished runs runs recovery
  before any new command: a new epoch fences old instances, the journal is
  replayed (identities, tree, authority, mailbox text and questions,
  queues, outcomes, usage, gate rounds/candidates/decisions/limits), and
  each lost run gets exactly one terminal outcome. Old joins settle on old
  task IDs; replacements always take new IDs.
- `RECOVERY_OWNER_UNCONFIRMED`: replacement execution is quarantined where
  owned-job termination cannot be verified. On Linux, recovery checks boot ID
  and process start time immediately before signalling a recorded worker. On
  macOS a PID and kernel birth timestamp identify a live worker but cannot bind
  a subsequent signal to it. Recovery leaves the process untouched and holds
  that workspace; do not kill a process based only on its journal PID. The
  quarantined agent cannot take another task, even after restart. Inspect the
  saved session and journal, confirm the old worker has stopped, and reconcile
  outstanding effects before spawning a new agent for any replacement task.
- `RECOVERY_CORRUPT`: committed journal/checkpoint corruption. The store
  refuses to start rather than invent state. Restore from backup.
- Lost main/repair generations settle `interrupted` (cleanup confirmed)
  or `uncertain` (outstanding effects preserved, workspace quarantined).
  Accepted-but-undispatched tasks keep their IDs for explicit resume
  (`dispatchPending` path); replacements always get new task-run IDs.
- Gate/review recovery: running panel members become `interrupted` (resumable
  with fresh context, counters kept). Completed verdicts and failed-member
  diagnostics are preserved; resuming runs only missing members, never infers
  their verdicts. If every member reported before a crash but the aggregate
  was not applied, explicit `resume_review` finishes that aggregate without
  rerunning reviewers or charging another round. A committed repair reservation
  retains its existing deduplicated command; it is not reserved a second time.
- `spawn_agent review` is advisory: one successful main candidate and one panel,
  no acceptance condition and no automatic repair. It ends `succeeded` even if
  reviewers request changes, are blocked, or fail; the report retains those
  outcomes. `gate` retains unanimous approval and round-limit semantics. Both
  modes pause the candidate while reviews run, use the same protected
  workers, and charge all reviewer identities before dispatch. An unconfirmed
  reviewer command stop or copy removal overrides either outcome with `gate_error`.

## Genuine limitations

- **Tool sandboxing, not worker sandboxing.** Under `sandbox` isolation,
  generated commands run in a restricted bubblewrap view; the trusted SDK
  worker and control plane always run on the host. Children never load
  extensions.
- **Reviewer judgment is not correctness.** `passed` records a model
  verdict about frozen evidence, never proof. External writers during
  review are detected by fingerprint comparison (invalidating the review),
  not prevented transactionally — tasks needing stronger isolation must
  say so; no snapshot backend exists in v1.
- **Cross-process credential-refresh serialization is best-effort.**
  Built-in/file-configured workers share the host `auth.json` live;
  concurrent OAuth refresh from two processes may double-refresh. `auth.json`
  is never copied. Parent-registered models instead resolve credentials in
  the governing session through private, request-scoped IPC.
- **Only portable parent provider registrations are supported.** A legacy
  registration using a stock SDK API transfers just the selected model's
  public metadata, without headers or credentials. Authentication, including
  headers and provider-scoped credential values, is resolved afresh in the
  parent and fenced by worker instance, task, generation, and execution holds.
  Native extension providers and custom streaming implementations fail with
  `MODEL_UNAVAILABLE`; children never load the parent extensions or inherit
  their ambient environment. Parent `before_provider_request` hooks and
  their sampling/payload overrides are not replayed.
- **The sandboxed tool `PATH` is the host's.** Sandboxed commands see the
  host runtime `PATH` directories read-only. An explicitly selected executable
  alias can expose its runtime directory under `$HOME` and synthesize ancestor
  directories, but does not bind the surrounding home/profile contents. There is
  no network, no nix daemon, and no package installation inside the sandbox.
- **No token/cost budgets are enforced yet.** Usage is accounted per
  agent and cumulatively (unknown usage is flagged, never treated as zero),
  but nothing stops admission on spend; the plan's budget stops are not
  implemented. Agent count, depth, runnable and resident limits are. Depth
  comes from the policy's `maxDepth` alone; the scheduler limits
  (`maxRunnable`, `maxResidentWorkers`, `maxOpenAgents`) come from the same
  policy file, validated when a session starts.
- **No daemon, workflows, auto-merge, sibling mesh, session takeover.**
  Deferred per the plan. Questions have deadlines; unanswered questions do
  not wait forever.
- **Deterministic tests prove contracts, not live providers.** Live runs
  are manual; `docs/progress.md` records which provider/OS combinations
  were exercised.
- **Children receive their task text plus selected skills and context
  files.** `skills` / `context_files` (or `all_skills` / `all_context_files`)
  select from what the direct owner holds. Subagents snapshots the selection
  at spawn (128 KiB ceiling); it survives reloads. Extensions in the
  governing session can contribute additional context to ordinary children.
  The child itself discovers no files or skills and loads no extensions.
  See [Skills and context files](../README.md#skills-and-context-files).
  The governing session's other prompt
  additions (appended system prompts, extension prompt sections) are not
  transferred. What applies of the owner's instructions therefore travels
  in the brief; a `spawn_agent` prompt guideline tells the delegating side
  so (README, "Skills and context files"). A further one covers earlier
  work: a child inherits neither the owner's texts nor its history and has
  Haystack's tools only where they are granted, so the records that bear on
  its task travel in the brief, and what it learns comes back in its result.
- **No manual approvals.** Every child tool call is decided by grants
  alone: a granted call runs, anything else fails with `POLICY_DENIED`.
  There is no `ask` setting or approval mechanism.
- **Delegated external tools skip parent hooks by design.** Governing
  `tool_call`/`tool_result` extension hooks (permission prompts, logging),
  transcript `tool_execution_*` events, `nestedCalls` summaries, and image
  normalization are NOT replayed for delegated external calls. Authority is
  the selected sets bounded by the root allowlist and owner grants;
  billed usage is accounted exactly once in the supervisor journal, not
  in the parent transcript. Do not claim hook/event equivalence.
- **External delegation is host-only and least-privilege.** Only
  `none`/`worktree` children receive approved concrete external names;
  `sandbox` and gate reviewers never do, and reserved names are never
  delegable. A sandbox spawn rejects nonempty `tools` and ignores defaults.
  `spawn_agent` takes `tools`, a list of set names from `toolSets` (each
  maps to a nonempty list of full-name `*` patterns). Omission uses
  `defaultToolSets`, empty by default; `[]` always selects none. The built-in
  `all` selects all approved tools. Every nested selection is limited to the
  owner's grant and the root's currently callable `allowedTools`. A set may
  be listed but grant nothing outside the allowlist; check `externalTools`
  in agent status. [Home Manager's sets](../README.md#configure) do not
  enable delegation by default. With pi-search-hub installed, `tools: ["web"]`
  selects `web_search` and `web_read`. Pages a worker reads are untrusted input.
  The search package cannot redact native providers' credentials by value
  because Pi's registry handles them. Approved tools are not necessarily
  read-only: reader/writer profiles do not bound external effects, only
  naming (the whitelist bounds *which* tools, not JS isolation).
- **No diff view.** `read_agent` returns status, paged results, and events; a
  worktree writer's changes are inspected with `git -C <workdir> diff`.
- **Transcripts show what the session file holds.** Text being generated
  streams into the view; thinking and tool calls appear when their message
  completes. Gate reviews appear inside the gated agent's transcript, one
  frame per evaluation even for a shared file. The `/agents` screen was
  exercised in a real terminal (tmux) in pi's fullscreen and regular modes
  at 160×45, 150×50, 120×32, and 100×30.
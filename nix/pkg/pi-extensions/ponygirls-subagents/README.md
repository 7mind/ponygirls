# ponygirls-subagents

Supervisor/worker subagents for pi: durable asynchronous delegation
with inspectable progress, attributed messages, interruption, resumption,
bounded nesting, reviewer-panel validation gates, and one-shot advisory reviews.

One supervisor owns the governing pi session. Each resident child runs in a
separate SDK worker process with a native pi session, reached over a private
validated IPC protocol. All child tools execute through a supervisor-owned
broker, either directly on the host or in a Linux bubblewrap sandbox, as
chosen per child (see Isolation). One `/agents` screen (the agent tree,
live transcripts with a chat line) and seven core tools plus
`manage_gate` share the same controller methods. There are no manual approvals: a child's tool call is
allowed by its grants or fails with `POLICY_DENIED`.

## Status

Initial scope per `subagents-plan.md` (repository root), revised after an
adversarial review (see `docs/progress.md`): deterministic, real
SDK/filesystem/IPC/Git/sandbox, and live-provider checks pass.
`docs/ponygirls-subagents.md` lists supported versions, recovery diagnostics, and
genuine limitations.

## Layout

- `index.ts` — thin extension registration (tools, `/agents`, events)
- `src/notice-delivery.ts` — producer-driven journal notices with autonomous governor wake-up
- `src/types.ts`, `src/errors.ts` — domain identities, frozen error codes
- `src/protocol.ts` — versioned IPC envelopes, ownership/fencing validation
- `src/policy.ts` — root authority, grant intersection, fixed profiles,
  isolation floor
- `src/instructions.ts` — skills/context-file selection handed to children
- `src/scheduler.ts` — atomic admission leases, canonical path registry
- `src/store.ts` — durable root store (file journal + in-memory contract pair)
- `src/tools.ts` — child tool contract: pi-shaped schemas, argument
  validation, file-tool scripts (arguments on stdin)
- `src/broker.ts` — supervisor-owned tool brokering and owned jobs
- `src/governing-runtime.ts` — pinned governing-session adapter:
  handle snapshots, prototype-preserving scoped contexts, result bounds
- `src/external-dispatcher.ts` — approved external (MCP etc) dispatch with
  child-owned IDs/signals, independent journal, public `runToolCall`
  validation (no parent hook replay)
- `src/sandbox.ts` — host and bubblewrap tool backends (+ dummy contract pair)
- `src/workspace.ts` — Git worktree manager (+ dummy contract pair)
- `src/process-identity.ts` — pid + boot id + start time ownership checks
- `src/supervisor.ts` — tree, policy, scheduler, journal, recovery, gates host
- `src/worker.ts` — SDK worker process (native child session, proxy tools)
- `src/worker-launch.ts` — supervisor-side transport (fork, handshake, guard)
- `src/parent-models.ts` — selected parent provider metadata and private request-auth bridge
- `src/parent-compaction.ts` — the governing session's compaction settings for a
  worker's model, read at each launch (`settings.json` through Pi's own
  settings manager, the defaults file)
- `src/worker-compaction.ts` — what a worker hands to Pi of them, and the check
  that its Pi can take it
- `../compaction-defaults.ts` — the defaults file's format and the threshold
  rule, shared with `ponygirls-compaction`
- `src/backend-contract.ts`, `src/backends.ts` — provider-neutral backend registration, revocable sessions, trusted worker adapters and usage ownership
- `src/gate.ts` — optional validation gate controller + decision schema
- `src/ui.ts` — border badge, headless projection, the `/agents` screen
  (tree inspector, transcript view with chat)
- `src/transcript.ts` — a child's native session as transcript lines
- `src/display.ts` — sanitization and theme styles shared by the views
- `src/deterministic.ts` — scripted provider for credential-free tests
- `tests/` — behavioral/contract suites (`node --test`), dual-test pairs,
  deterministic provider tests, real SDK/filesystem/IPC/Git/sandbox checks

## Isolation

`spawn_agent` takes `isolation`; a child is never less isolated than its
owner. Omitted, it is `worktree`, or the owner's isolation where that is
stricter.

| `isolation` | Tool jobs | Workspace | Policy file |
|---|---|---|---|
| `worktree` (default) | host, as the user, with pi's environment and network | a writer gets its own Git worktree of the owner's checkout (same project-relative directory, committed base), or of the source selected by `repo_path`; readers read in place; or the Git work tree named by `workspace_path` | not needed by default |
| `none` | host | the owner's working directory; writers edit it in place | not needed |
| `sandbox` | bubblewrap view, no network | a registered repository (`repo_id`); writers get their own worktree | required |

```text
spawn_agent(task_name="survey", profile="reader", message="List callers of FileRunStore.open under src/.")
spawn_agent(task_name="fix-glob", profile="writer", message="Fix globSrc in src/tools.ts; run node --test tests/broker.test.ts.")
spawn_agent(task_name="hotfix", profile="writer", isolation="none", message="...")
spawn_agent(task_name="untrusted", profile="writer", isolation="sandbox", repo_id="myrepo", message="...")
```

A worktree writer's changes stay in its worktree (`workdir` in the spawn
result and in `list_agents`); nothing is merged back, so bring them over
yourself (`git -C <workdir> diff`). A dirty checkout needs `base_commit`
(the worktree will not contain the uncommitted changes) or `isolation:
"none"`. Under host isolation, `reader` is a tool list, not a boundary: its
`read` reaches anything the user can. Two `none` writers in one directory
are not locked against each other.

### A repository below your working directory

A governing session started in a non-Git directory can select a descendant
repository as the source of a fresh managed writer worktree:

```text
spawn_agent(task_name="impl", profile="writer", repo_path="/home/user/projects/myrepo", message="...")
```

`repo_path` must be an absolute path to the top-level directory of a Git
work tree with a commit. After resolving symlinks, it must equal or lie
beneath the governing session's working directory and must not overlap the
supervisor's storage or managed worktree pools. It selects the source, not
an in-place workspace: the child, gate checks, and reviewers use the newly
allocated worktree. A dirty source still requires `base_commit`, resolved
in that source repository; uncommitted source changes are not copied.

Only the governing session may select it, only for `worktree` writers.
Readers, `none`, `sandbox`, and combinations with `repo_id` or
`workspace_path` are refused. No repository registration is needed.
Omitting `repo_path` preserves the usual owner-directory
selection, including refusal of a worktree writer from a non-Git directory.

### A workspace you prepared

A governing session that makes its own worktree per child, and commits and
removes it itself, hands it over with `workspace_path`:

```text
spawn_agent(task_name="impl", profile="writer", workspace_path="/home/user/worktrees/impl-1", message="...")
```

No repository registration or path allowlist is needed. The absolute
path must resolve to the top-level directory of a Git work tree with a
commit. It must not overlap the supervisor's own storage or be the
governing checkout (unless `workspaceOwnerCheckoutAllowed` is set).
It works with `isolation: "worktree"` only
(not `none`, not `sandbox`), without `base_commit`, and only from the
governing session. The extension never creates, resets, or removes that
directory; if you remove it, the agent's later tasks fail with
`WORKSPACE_UNAVAILABLE`.

## Writer scope and observed facts

```text
spawn_agent(task_name="fix-parser", profile="writer", scope=["src/parser/**", "tests/parser.test.ts"], message="Fix the parser.")
read_agent(target="<id>", view="status")
```

`scope` reports changes outside a writer's expected paths. **It never blocks
writes.** It requires a writable Git workspace and stays
with the agent across task runs and reloads. Use up to 64 relative `find`
globs of 1–256 UTF-8 bytes each, without `..` or NUL. A pattern containing
`/` matches from the worktree root (not necessarily the working directory);
otherwise it matches basenames anywhere. `[]` reports every changed path.
Omitting `scope` omits outside-scope reporting.

By default scope is advisory. For a non-sandboxed Git writer with `scope`,
set `gate.enforceScope: {}` to fail the `scope` check on changes outside
those paths since the writer's base. Use `{ref: "refs/heads/main"}` instead
to compare against the merge base with a moving line. This check can prevent
approval, not writes. [The scope check section](docs/ponygirls-subagents.md#scope-check)
explains how the comparison is pinned across review.

`list_agents` and `read_agent view=status` show `lastFacts` for the latest
ended run, even during a follow-up. A Git writer's facts start as
`pending: true`; neither settlement nor dispatch waits for them. Look for
`head` (12 hex digits), `clean`, `changed`, `shared`, `outside` (count when
scoped) and `tasksFailed`. Status also gives `outsideScope` (up to 20 sorted,
escaped paths) and `outsideOmitted`. Long replies can omit paths or summaries.
`unavailable` states why Git couldn't be observed, including `sandboxed`:
there is no host fallback. `tasksIncomplete` means the failure count is unknown.

The supervisor appends `task.facts` **after** `task.terminal`. It records the
allocation `base`, observed `head`, `dirty` status-entry count, `changed`
(distinct paths committed since base or dirty/untracked), `shared` and optional
outside paths/count in `workspace`. `tasks` lists the first 64 background jobs
(id, label, state, exitCode, signal, durationMs); `tasksOmitted` counts the
rest. `tasksFailed` counts non-completed jobs across the run's generations.

These are observations, not proof of authorship, correctness or a clean handoff.
Facts and the scope check see what Git shows; neither protects against a host
writer changing Git configuration, refs or filters. Like the gate fingerprint,
the facts trust `git` on the supervisor's `PATH`. If a writer can write to a
directory ahead of Git there, it can install a substitute and forge the facts.
`shared: true` means isolation `none`; other people can change that tree too.
`overlapped: true` warns that a later run or generation started before collection
finished and its changes may be included. The head identifies a commit, not a
verdict. See [limits and recovery](docs/ponygirls-subagents.md#observations-after-settlement).

## Skills and context files

By default the child receives only explicitly selected skills and context
files, snapshotted at spawn and kept across reloads:

```text
spawn_agent(task_name="review", profile="reader", message="...", all_skills=true, context_files=["/home/user/src/myrepo/AGENTS.md"])
```

`skills` lists owner-held skill names. `context_files` lists owner-held paths;
`all_skills` and `all_context_files` pass everything the direct owner holds in
that category. By themselves these selectors never enumerate a child
workspace; omitting a selector passes nothing from that category.

An optional extension in the governing session can contribute context to
ordinary children. It can ask Subagents to read bounded files in the child's
actual filesystem view or attach text after a successful native tool call.
The contributor runs in the governing session, not in the worker.
Accepted fragments follow the contributor's replay choice on follow-up,
reload and compaction, even without that extension. Review bundles keep
their separate, explicit context. For an example and its settings, see
[Context junkie](../ponygirls-context-junkie/README.md#subagent-discovery).

The shared [child-context contract](../child-context/contract.ts) ships with
both extensions even when only one is installed. Register a contributor with
`registerChildContext(pi.events, { rootSessionId, cwd }, contributor, onRefused)`
in the governing session; call its returned function when leaving that scope.
Offers can wait for a host in either load order. Each host accepts one contributor.
If its slot is occupied, `onRefused(reason)` runs and that offer is withdrawn;
releasing the slot does not retry it.

Returning no plan from `plan` declines that spawn. An admitted plan's `prepare`
selects startup files and `validate` rechecks permission before publication.
A contributor with only `onAccess` needs no startup data, file reads or
installation receipt. It applies to new children, not existing ones. Optional
`observes` filters native accesses.

A workspace read receives ordered directory paths: checkout root through cwd
at startup, or cwd through the verified accessed directory after a native
call. Return groups `{ directory, names, required }` in any order. Within a
group the first readable regular file wins; use separate groups for separate
files. `directory` must be an offered path or `.` for files confined to the
child's cwd. An unsatisfied required group fails the batch. Reads preserve
UTF-8 text including its BOM. Set `workspace: null` to request no lookup.
`onAccess` receives the observed directory identity. Its plan can prefix the
native output, optionally supplying `failure()` text if decoration fails.
A contributor fault is reported to the governor; it does not change a native
tool's outcome. Journal failures are not contributor faults.

`requestChildContextEvidence` returns `undefined` without a compatible host.
Otherwise the snapshot contains `recipients`, `installations`, and the root's
`storageFailed` flag. Recipients include ordinary children and managed reviewers
by agent ID and canonical task path, with separate desired lifecycle and observed
execution state. Seeing a reviewer does not apply hooks to it. `startupPaths`
and `expectedHash` describe the intended snapshot. Each history source supplies
only `{ agentId, installedHash }`; a missing source or null hash is not proof
of installation. Fragment receipts and pending counts are scoped to the requested
contributor. Acknowledged keys record delivery; pending offers do not.

A fragment's `offset` is its zero-based UTF-16 position in the tool reply prefix.
`replay: "tool-result-only"` leaves that text in its original tool result. With
`replay: { section, separator }`, only fragments missing from their recorded
positions in the accepted tool results appear in the system prompt. Section
names use a `subagent` prefix and never replace existing prompt sections. Each
fragment after the first missing one in its section supplies its own separator.
The optional `file` snapshot is separate from replay.

Before asynchronous workspace preparation, Subagents journals the temporary
directory and, for a writer checkout it created, the Git and directory
identities. It locks that checkout until the spawn is published or rolled
back. While the claim is unresolved, other sessions cannot reuse the checkout
or its subdirectories as a working directory, prepared workspace, sandbox read
root, or source for another writer checkout. After a crash, reopen the owning
session to recover its unpublished allocations. A prepared checkout is never
a cleanup target. Finish pending spawns and close the old owner before using
a different Subagents version on the same workspace.

Unless explicitly selected or contributed, a child receives no instruction
files. It receives none of its owner's appended system prompt and
nothing the user told the owner in the conversation. A `spawn_agent` prompt
guideline (governing session and nesting children alike) says so and asks
the delegating side to put the parts of its instructions that apply to the
task into the brief, each quoted with its source, to leave out the rest,
and to pass a whole file with `context_files` only when most of it applies
to the child. The survey of saved sessions and the live comparison behind
that wording are in `scripts/subagent-brief-pilot/` (repository root).

What earlier sessions recorded reaches a child the same way: it inherits
neither its owner's texts nor its history, and it has Haystack's tools only
where its grant holds them. A further `spawn_agent` prompt guideline
(governing session and nesting
children alike) asks the delegating side to retrieve the earlier records
that bear on the task and put their keys and the relevant content into the
brief, to say so in the brief and name the granted tools when the child
should look for itself, and to take what the child learned from its result
and decide what to save. This wording has not been compared in live
sessions.

## Compaction settings of children

A child's pi session runs on an agent directory of its own
(`worker-agent-dirs/<agent id>` under the root store) and loads no
extensions, so by itself it would compact with Pi's built-in settings
(reserve 16384, no summary limit) whatever the governing session uses.
The supervisor therefore gives every worker process it launches the
governing session's compaction settings for the worker's model. They are
read again at each launch: a new agent, a reload of an unloaded one, a
restore, a gate reviewer.

What a worker is given:

- the `compaction` block of `settings.json` as Pi itself resolves it for
  the worker's model: `reserveTokens` and `keepRecentTokens`, and
  `summaryTokens` and `thinkingLevel` when set. The files are the agent
  directory's `settings.json` and, when the governing session trusts its
  project, `<cwd>/.pi/settings.json`; `compaction.modelOverrides` applies
  for the worker's `provider/id`;
- the threshold of `~/.pi/agent/compaction-defaults.json` for the worker's
  model id, when the file has one (`{ "version": 1, "compactAtTokens":
  { "<model id>": 750000 } }`; the file `ponygirls-compaction` reads).

Both files are read in the agent directory as Pi resolves it (a leading
`~` of `PI_CODING_AGENT_DIR` expanded, a relative value taken from the
process's working directory): where the governing session's own Pi and the
compaction extension read them.

The values travel in the initialize payload. The worker hands them to Pi
from a `compaction_settings` handler of an in-process extension, so they
replace what the worker's own settings give for those fields at every
resolution and survive saves of the worker's settings. A threshold becomes
a reserve in the worker, with the context window of its own model: it
applies when the window is known and holds it with Pi's built-in reserve
left (threshold ≤ window − 16384), and the reserve is then window −
threshold; otherwise the given reserve stands.

What a worker is not given: `compaction.enabled` (a worker has no user who
could compact by hand), and anything `/compaction` set in the governing
session (the compaction extension's session, project and global values).
A field that is not given (`summaryTokens`, `thinkingLevel` when
`settings.json` sets none) stays as the worker's own settings have it.
These include a `.pi/settings.json` of its working directory only when the
governing session trusts its project (next section).

Faults fail the launch; no worker runs on other settings:

- a `settings.json` that cannot be read or parsed, a compaction block Pi
  refuses, or a defaults file that cannot be decoded: the start fails with
  the file's path and the reason, before a worker process exists;
- a `settings.json` that cannot be locked: Pi reads each existing settings
  file under a lock (a directory `settings.json.lock` beside it). A lock
  another process holds beyond Pi's ten retries of 20 ms, a lock left by a
  killed process (it counts as held for up to 10 s), or a directory in
  which the lock cannot be made fails the start with the file's path and
  the lock's error;
- a worker whose Pi cannot take the settings (no `compaction_settings`
  event, a value its check refuses) refuses to initialize with the reason.

A change of either file reaches a loaded worker with its next launch, not
while it runs. A supervisor built without a source for these settings
(`SupervisorOptions.workerCompaction`) gives nothing.

## What a child reads of its working directory

A child's pi session loads no extensions, skills, prompt templates, themes
or context files from its working directory. The one file there its Pi can
read is the project settings file, `<working directory>/.pi/settings.json`,
and it reads that file only when the governing session trusts its project.

- The decision is the governing session's about its own project: what its
  context reported (`ctx.isProjectTrusted()`) when the session was attached
  and at its latest governing tool call. It is the decision the reading of
  the governing session's compaction settings (previous section) uses for
  the governing project's own file.
- It is read at each launch of a worker process (a new agent, a reload of
  an unloaded one, a restore, a gate reviewer) and travels in the
  initialize payload (`projectTrusted`). The worker creates its Pi settings
  with exactly that decision: only `true` lets Pi read the file.
- No decision is not trust. A supervisor built without a source for it
  (`SupervisorOptions.workerProjectTrusted`) tells every worker `false`,
  and a worker whose payload does not have the field does not read the
  file. A value that is not a boolean is refused: the worker does not
  initialize.
- One decision for every worker of the session, wherever its working
  directory is: the governing directory, a worktree, a repository below
  it, a prepared workspace or a registered repository elsewhere. A worker
  in another tree reads that tree's project file when the governing
  session trusts its own project, and not otherwise. Pi's trust file is
  not consulted for the worker's directory.
- A running worker keeps the decision it was launched with; its next
  launch reads it again.

A file that is not read has no effect at all, a file that cannot be parsed
included. A file that is read sets what Pi takes from a project settings
file (retry, transport, thinking budgets, the compaction fields the worker
was not given, and so on); cache warming stays off in a worker either way.

## Configure

`~/.pi/agent/subagents-policy.json` is optional; it registers repositories
for `sandbox` children and sets nesting, model, gate, and capacity limits
(an invalid file is an error, not a fallback to defaults).
An absolute `PI_CODING_AGENT_DIR` makes the Subagents policy, journal, and
worker credential source unambiguous. Subagents treats relative paths
(including `~`) as literal, and an empty value uses the process working
directory for policy and journals. An empty value gives workers no approved
credential store; a literal `~` does not use Pi's resolved store and may leave
worker models unavailable.

```json
{
  "maxDepth": 2,
  "nesting": true,
  "repos": [
    {
      "repoId": "myrepo",
      "checkoutPath": "/home/user/src/myrepo",
      "readRoots": ["/home/user/src/myrepo"],
      "allowWriters": true
    }
  ],
  "allowedModels": [{ "provider": "zai", "id": "glm-5.3" }],
  "latestModelsOnly": true,
  "gateBypassAllowed": false,
  "gateOnPassedAllowed": false,
  "gateMaxRoundsCeiling": 3,
  "gateCheckTimeoutCeilingMs": 7200000,
  "allowedTools": ["mcp__codegraph__codegraph_explore"],
  "toolSets": {"codegraph": ["mcp__codegraph__codegraph_explore"]},
  "defaultToolSets": [],
  "backgroundTasks": {"perAgent": 4, "total": 16, "maxLifetimeMs": 7200000, "logMaxBytes": 16777216},
  "worktreeRoot": null,
  "workspaceOwnerCheckoutAllowed": false,
  "maxRunnable": 16,
  "maxResidentWorkers": 24,
  "maxOpenAgents": 48
}
```

Writer worktrees default to `~/.pi/agent/subagents/<sessionId>/worktrees`.
`worktreeRoot` (null or an absolute path; relative, empty, or NUL-bearing
values fail visibly) relocates only writer worktrees — host `worktree` and
`sandbox` writers alike — under `<root>/<sessionId>/worktrees/...` for
cross-session separation. Session, log, IPC, and tmp dirs stay home; saved
allocations keep their recorded paths (no migration, prune, or deletion);
an unwritable destination fails visibly instead of falling back home. New
allocations land in a single traversal-free leaf component inside the exact
session destination (`wt-<repoId>-…` verbatim for ordinary IDs, hashed
otherwise); the fresh worktree is canonicalized once, so the recorded
workdir and pool namespace name the allocation-time physical target even
if a configured alias is later removed or retargeted. Logical repo IDs
stay unrestricted plain strings. The
directory must already exist; under the yolo sandbox it must also have an
`access = "rw"` grant in `smind.hm.dev.llm.yolo.mounts` (missing paths are
skipped, so an unlisted root is not persistently visible). The pooled root
stays hidden from sandbox tool views except the child's own workspace:
sibling and other-session pooled content is masked even under an approved
read root covering the pool. The mask covers retained pools too: reallocating
under a new root (or back to null) never unhides a recorded pool namespace.
Provenance is physical, not nominal: a retained namespace whose git
administration identity cannot be proven — missing leaf, missing/emptied
backlink, or a backlink that no longer resolves bidirectionally — fails
closed with a user-visible WORKSPACE_UNAVAILABLE rather than masking on
guesswork (a backlink string matching the recorded path proves nothing by
itself; no token, marker, or mere file readability certifies a namespace).
Concrete case corrected in-tree (not deployed in main): an alias-born pool
whose alias was replaced by an ordinary directory and whose backlink was
rewritten to the recorded path used to keep the alias mask while the true
pool stayed natively readable. Fail-closed is session-wide by construction
— every retained allocation is examined for every sandbox tool view — so
one unprovable retained namespace blocks fresh sandbox filesystem
operations, controller checks, and reviewer file tools in the same
supervisor session until resolved. Closing the stale retained agent does
NOT restore availability: closed records are kept and still examined, so
the hold persists. Truthful restoration requires a trustworthy successful
namespace re-proof — restore the alias/backlink so the proof succeeds
again. Nothing is migrated, dropped, or rewritten automatically. Boundaryless
host isolation "none" remains boundaryless; only this retained-provenance
failure is not a global model-inference hold (runtime recovery holds are a
separate policy). Recorded
workdir/gitDir paths are never rewritten, migrated, or deleted.
Canonical host targets are masked alongside the configured path, so a pool
reached through a symlink inside a protected dir stays masked at its real
location; unresolvable paths fail visibly instead of silently unhiding.
Pool masks are hard storage namespaces: unlike legacy hides (which re-bind
approved paths beneath them, e.g. skill/context dirs), a read root equal
to or nested under pooled storage stays masked — only the child's own
writable worktree is bound again. A retained namespace comes from the
recorded allocation-time pool, else the exact default namespace, else the
namespace anchored on the recorded repo ID (never untrusted marker
counting); legacy host worktrees prove theirs by actual allocation shape
(writer with git, flat leaf, session-namespace parent, persisted isolation
"worktree") while isolation-"none" in-place workdirs contribute none,
and anything else fails visibly instead of guessing. A managed
reviewer's candidate worktree and a controller check's own workspace are
bound read-only after the masks as exact supervisor-selected exceptions
(never arbitrary approved roots, never writer permission).

A sandboxed writer without a registered repository is denied
(`POLICY_DENIED`), and sandboxing never falls back to host execution.
`maxDepth` 1 (default) disables nesting; with `nesting: true` and
`maxDepth: 2`, children receive `spawn_agent`/`interrupt_agent`/
`close_agent` and may delegate within their own authority.
`maxDepth` is the only depth limit (enforced when grants are intersected);
the admission scheduler has none.

`maxRunnable` (default 16, at most 64), `maxResidentWorkers` (default 24, at
most 128), and `maxOpenAgents` (default 48, at most 1024) set the capacity
limits described under [Capacity recovery](#capacity-recovery-and-retained-models).
An absent key keeps its default; a value that is not an integer in range
fails with `INVALID` naming the key. They must satisfy
`maxRunnable <= maxResidentWorkers <= maxOpenAgents` (a running agent holds a
resident worker and every resident worker is an open identity), otherwise
the file is rejected rather than carrying a limit that could never bind.
When upgrading from the old 4/8/32 defaults, check partial overrides against
this ordering. For example, keeping `maxResidentWorkers: 8` also requires
setting `maxRunnable` to 8 or less.
The policy file is read at tool registration and session start. Reload Pi
after editing it. An invalid policy makes subagents unavailable (reported
at start and by every subagent tool). The three scheduler limits are the
baseline for the capacity settings pane, not a ceiling on local overrides.

### Capacity settings

Open `/agents settings`, or select **Agents** in `/pony` and press `s`.
Enter on that `/pony` row still opens the tree. The **Capacity** line counts
runnable slots, resident workers, and open identities against the live limits.

Tab changes scope, Enter edits, `r` stages inheritance, and Ctrl+S saves the
selected scope. **Session** overrides survive resume and reload of the same
session, but do not follow a fork. A trusted **Project** can override the
profile's **Global** preferences. Clearing an override inherits the next
value: Session → Project → Global → policy file → built-in defaults.

Global saves to `<agent-dir>/subagents-limits.json`, even if Home Manager owns
`subagents-policy.json`. Project saves to `.pi/subagents-project-limits.json` in the
session's working directory; untrusted projects cannot supply overrides. Both
preference files are sparse, for example `{"version":1,"limits":{"maxRunnable":10}}`.
They cannot edit grants, model policy, nesting, or gate policy.

Save checks the combined limits before writing and applies them to the same
live tree. Increases can admit parked work; decreases restrict future
admissions without cancelling active runs or closing existing agents. Other
running sessions are not changed. They read saved settings on start or reload.
If independently saved overrides conflict, startup reports the invalid tuple;
`/agents settings` can repair it without changing managed policy. On a
same-policy reload, a live tree keeps its previous limits and reports the
preference fault instead of stopping its workers.

The former `workspaceRoots` JSON key is ignored. Remove any
`smind.hm.dev.llm.pi.subagentsWorkspaceRoots` declaration when upgrading;
that Home Manager option no longer exists.

Children inherit their owner's selected model and thinking level.
`spawn_agent`, `list_agents`, and `read_agent view=status` report `model` as
`provider/id`, `requestedThinkingLevel` as the selected level (including
inheritance), and `thinkingLevel` as the effective Pi session level after
clamping. An unconfirmed level is `"unresolved"`, not `"off"`.
Explicit overrides and reviewer models must be in `allowedModels` (or the
allowlist must be disabled with `"allowedModels": null`). Independently,
`latestModelsOnly` (default `true`) rejects older generations for inherited
and explicit models, reviewers, and reused agents, except the governing session's
current provider/model identity (regardless of thinking level). A model is older only if
the governing registry has an available, strictly newer version of the same
recognized family and serving variant on that provider route. Unrecognized
IDs and floating aliases are not retired. No model is switched automatically.

To permit older generations in Home Manager, set
`smind.hm.dev.llm.pi.subagentsLatestModelsOnly = false;`. If you maintain
`subagents-policy.json` yourself, set `"latestModelsOnly": false` instead.
The explicit model allowlist still applies.

A dispatch reserves one agent identity plus one per reviewer before creating
anything; reviewers share the normal runnable/resident limits and can drain a
panel even with one slot.
The whole file is declarative in home-manager — setting any of these
manages `subagents-policy.json` complete, so partial files are never
half-clobbered:
`smind.hm.dev.llm.pi.subagentsAllowAllModels` (disable the explicit allowlist;
takes precedence over `...AllowedModels`), `...AllowedModels`,
`...LatestModelsOnly` (default true), `...MaxDepth` (1–2), `...Nesting` (needs
depth 2), `...Repos` (`repoId`, `checkoutPath`, optional `readRoots`,
`allowWriters`), `...GateBypassAllowed`, `...GateOnPassedAllowed` (default false),
`...GateMaxRoundsCeiling`
(`null` for unlimited), `...GateCheckTimeoutCeilingMs` (default 7200000,
which does not by itself enable management), `...AllowedTools` (ceiling for external delegation),
`...ToolSets` (lists of patterns, merged by name across modules),
`...DefaultToolSets` (default `[]`), `...BackgroundTasks` (writer limits),
`...WorktreeRoot` (null default keeps
the home layout; an absolute path pools writer worktrees per session as
above; setting it manages the file),
`...WorkspaceOwnerCheckoutAllowed`, `...MaxRunnable` (default 16),
`...MaxResidentWorkers` (default 24), `...MaxOpenAgents` (default 48; the
ordering above is asserted at evaluation).

Home Manager's default allowlist includes `ast_grep_search` (set `ast-grep`),
`web_search` and `web_read` (`web`, when pi-search-hub is installed),
`mcp__codegraph__codegraph_explore` (`codegraph`, when its server is configured),
and `mcp__haystack__get`, `mcp__haystack__search`, `mcp__haystack__retrieve`
(`haystack-read`, when the client is enabled and its server registered).
An explicit list replaces that allowlist. Only an empty list also suppresses
these shipped set definitions. A listed set can grant nothing if its tools
are outside the allowlist; `externalTools` in the agent's status shows what
was granted.

Pages a worker reads are untrusted input. The search package masks literal
and percent-encoded echoes of the key sent with each request. Short keys may
also mask ordinary text. Masking does not cover keys returned as numbers,
split across values, used as property names, or encoded in other ways.
The package cannot redact native providers' credentials by value because
Pi's registry handles them.

Built-in and declarative `models.json` providers retain live access to the
approved `~/.pi/agent/auth.json` through `PI_SUBAGENTS_HOST_AGENT_DIR`;
`auth.json` is never copied and is hidden from sandboxed tool views. Stock
workers load Pi's saved `models-store.json` from that directory even when
`models.json` is absent; they do not fetch the model catalogue at launch.
For a parent extension's legacy registration using a stock SDK API, only the
selected model's public metadata is transferred. The parent resolves fresh
request credentials and headers over private, generation-fenced IPC; workers
use an empty in-memory credential store, not inherited environment variables.
Native extension providers and legacy custom streaming functions cannot be
transferred by the stock path. An independently loaded backend may claim a model
through `src/backend-contract.ts`. No claimant preserves the stock behavior;
exactly one claimant supplies an explicit trusted worker module and bounded JSON
initialization; multiple claimants fail with a visible conflict. Binding failure
never falls back. Workers do not discover parent or workspace extensions.

The versioned request/offer handshake uses `pi.events`, not shared module state.
Registration rejects duplicate identities and returns an owner-specific unregister
handle. Core fences requests, binds receipt sinks to immutable dispatched identities,
and captures usage ownership per generation. Stock worker accounting remains the
default; authoritative backend receipts use the existing durable accounting and
recovery holds. Backend request payloads remain opaque under the 256 KiB envelope
limit. See the separately installed `pi-claude-code-subagents` package for the
optional Claude Code backend; loading the original provider alone does not enable it.

Workers import pi's built
package tree from `PI_SUBAGENTS_SDK_ROOT`, which the home-manager pi wrapper
sets to the exact pi derivation (`nix/hm/pi.nix`); without it spawning fails
explicitly.

A compatible Pi `/reload` rebinds the new extension runtime to the existing process-local
supervisor instead of terminating workers. Active child conversations and
portable provider requests continue, and completion notices emitted during
reload are retained. Backend registrations are revoked synchronously, old sessions
are joined, and retained workers use current registrations before new backend
requests. Removing a backend makes retained requests visibly unavailable. Subsequent
stock requests use the current `auth.json` or parent model registry; public
metadata changes require a worker reload. Thus switching the authenticated account for the
same provider does not replace the child identity or transcript. An account
that cannot access the selected model fails on the next request; credentials
and models are never silently substituted. An unattached reload handoff expires
after 30 seconds, and a changed/invalid policy intentionally replaces the live
supervisor so new authority and limits take effect. Upgrading from a supervisor
that predates tool sets also stops running agents and their background tasks
on reload, even with no change to the policy file. Session switching, quit, and
process exit remain terminal for live workers (durable recovery still applies).
A compatible retained supervisor without child context does not advertise the hook
or call contributors. Ordinary listing, spawning and history keep using that
supervisor, even when it has no children. Start a fresh session or restart Pi
to use child context.
Generation-scoped governing external tools reject calls made during the detach
gap; native child tools and provider requests continue independently.

## The /agents screen

`/agents` opens a full-screen view of the tree: path (nested agents
indented), profile and isolation, state, outcome, and model per row, with
the selected agent's workdir, usage, open question, and result below. The
TOKENS cell shows the token totals, then the fill of the model's context
window after the `·` separator (`8.8k in · 5 out · 12%`), tinted
warning past 70% and error past 90%; the estimate is the whole context
(prompt plus response) of the agent's latest valid provider request, and
stays out of the cell until one reports. The model label includes the
effective thinking level (for example,
`claude-code/claude-sonnet-5-5:xhigh`), or `:unresolved` before confirmation.
If the MODEL or TOKENS column is hidden, its value appears in the selected agent's details.
The list refreshes on its own. By default it shows only non-closed agents,
including idle and completed agents. Press `f` to show all retained agents
(including closed ones), or press it again to hide closed agents. The toggle
lasts while the pane is open, including visits to transcripts; reopening the
pane restores the default. Tools and retained history are unchanged.

- `enter` (or a double click) opens the agent's **transcript**: its
  conversation as its native pi session records it (tasks, thinking, tool
  calls with their results, delivered notes and replies), streamed live
  while it runs. `↑↓`, `PgUp`/`PgDn`, and the mouse wheel scroll.
- `v` opens **Tools** for the selected agent. Each row says Enabled or
  Disabled for that agent, with a reason where applicable. The list includes
  built-in child tools, tools registered in the governing session (including
  inactive ones), and the agent's retained external grants. `↑↓`,
  `PgUp`/`PgDn`, and the mouse wheel scroll; `esc` returns to the list.
  A resident worker is shown with its initialized tool list and current
  delegation restrictions. Without an initialized worker the list shows
  configured access instead; a closed agent has no enabled tools. This is
  read-only: it does not change policy or guarantee that a particular tool
  call will succeed.
- The transcript's **chat line** messages that agent: it answers the
  agent's open question, steers a running task, or otherwise starts a new
  task run. Messages are recorded as from the governing session.
- On the list: `m` note and `t` task (editor), `a` answer a question, `i`
  interrupt, `c` close, `g` resume an interrupted review or retry a
  finished one under the same gate (from the agent or its reviewer row),
  `r` refresh, `esc` close. Nothing here stops children by closing it.

A gated agent's transcript also shows each gate review where it happened:
the reviewer's own conversation inside a `┃` gate frame, headed
`╭─ gate review-N · candidate · model` and closed by the decision (live
while the review runs); the gate's repair requests are labeled. A
reviewer's row shows the reviews it ran. Even when a reviewer retains
one conversation, each evaluation has its own frame.
The badge shows on the editor's bottom-left border, next to the
background-tasks and goal badges, while the tree has at least one agent:
`👥`, the number of agents, then the live ones behind the list's state glyphs
(`👥 3 ●1 ?1` is three agents, one running and one asking; `○` counts the
queued ones). Its colour follows the tree: an agent is asking, work is running
or queued, or everything is settled. On a narrow border it is the number
alone, with `?` while an agent is asking (`👥3?`). Clicking it opens `/agents`.

### Gate review statistics

Press `s` on the list, even when it’s empty, or open `/agents stats`.
The first tab shows the last 50 completed gated tasks across sessions in
this Pi profile. `/agents stats 20` uses 20 instead. `Tab`, `←`/`→` or a
click on a tab selects that count or the same rolling periods as `/perf`:
the last hour, 24 hours or week. The finish time selects the task; its
whole history contributes, including work before the cutoff. `r` refreshes.
`Esc` returns to the list or closes a directly opened report.

- **First pass** counts tasks that passed in one review round, out of all
  completed gated tasks. **Re-review pass** counts passes among tasks with
  at least two rounds. The distribution groups tasks by rounds, not votes.
  A panel counts once, even if resumed. A linked retry adds its reviews to
  the same task; the latest linked outcome wins. A bypass is not a pass.
  A task that ends before a reviewer starts has zero rounds. Active tasks
  and one-shot advisory reviews aren't included.
- **Work** splits the gated agent's initial work and repairs from its
  reviewers. Token totals include cached input and reasoning once. The
  amounts use Pi's recorded cost estimates, not invoices. Shares are of the
  whole task sample. **Rounds 2+** is part of the reviewer total, with its
  percentage of reviewer cost. Missing data marks known subtotals with `*`
  and suppresses affected shares; `—` means unavailable.
- **First round → finish** shows median and 90th percentile elapsed time
  from first round admission through the final result, including checks,
  waiting and repairs. Tasks without both timestamps don't enter the timing.

The report reads committed journals under the profile’s `subagents/`
directory on demand, not worker transcripts. The first scan can take time
on a large history. Leave the view to cancel. Unchanged session summaries
are reused in memory. An unreadable session is excluded with a warning.

## Child tools

Children see pi's built-in tool names and argument shapes, all executed by
the supervisor broker: `read`, `grep`, `find`, `ls` (everyone), `write`,
`edit`, `bash` (writers, in their writer workspace; sandboxed `bash` has no
network and a read-only runtime `PATH`). Every ordinary child also has
`send_message` (to `parent` or its subtree; `request_reply` asks a question
that preempts the parent's settlement waits), `wait_agent` (releases its
runnable slot while waiting), `list_agents`, and `read_agent`. Readers and
writers spawned with `result: "record"` also get `submit_result`. Reviewers
hold only the read tools plus `submit_gate_decision` unless given a
[disposable checkout](#reviewers-that-run-commands).

### Writer background tasks

A writer with `bash` can instead use `bg_task` for long commands or to keep
working while a command runs. This is a reserved child tool, never the
similarly named governing-session tool, even under `allowedTools: ["*"]`.
Readers and managed reviewers cannot use it. Tasks have the same working
directory, shell, environment, filesystem and network access as `bash`.

```text
bg_task {action:"spawn", label:"tests", command:"./run-tests.sh"}
bg_task {action:"wait", id:"42", timeout_ms:3600000}
bg_task {action:"read", id:"42", offset:0, limit:8192}
bg_task {action:"list"}
bg_task {action:"terminate", id:"42"}
```

`backgroundTasks` in the policy sets the simultaneous limits `perAgent`
(default 4 per writer) and `total` (16 per supervisor), `maxLifetimeMs`
(7200000, two hours) and `logMaxBytes` (16777216, 16 MiB per log).
Each is an integer from 1 to 2147483647; omitted keys keep their defaults.
`perAgent` cannot exceed `total`.

Use the returned string `id`. Tasks run up to the configured lifetime (give
`spawn` a smaller `timeout_ms` to shorten it). `wait` gives up the runnable
slot until completion, the requested timeout (default 30 seconds), the
[prompt cache window](#waits-and-the-prompt-cache), a steer or an interrupt.
Check `reason` and `state`; wait again if still running. No completion
notice wakes the governor. Exit evidence comes from the executor. The
combined log (`logPath`, also accessible with `read` and `grep`) keeps the
first `logMaxBytes` bytes. `logCut` marks overflow; the returned tail still
follows the actual end, up to 2 KiB and 30 lines.

For a summary instead of the tail, pass `digest` at spawn:

```text
bg_task {action:"spawn", label:"tests", command:"./run-tests.sh", digest:"junit"}
```

A name selects an executable in the working tree's `.pi/digests/`, then
in the user's agent directory under `digests/`, then the shipped `bazel`
or `junit`. A slash selects an absolute or cwd-relative path. Lookup and
execution use the writer's `bash` permissions, including its sandbox.
The helper needs Node 22+ with TypeScript execution enabled. It tries the
supervisor's Node in that view, then the job's `PATH`; otherwise it falls
back to the tail with a diagnostic. `wait` and `terminate` return `digest: {source:"digester", digester, text}`
on success. On failure they return the rolling `tail` and
`digest: {source:"tail", digester, note}`. Trust the exit evidence, not
this text. The digester runs once; wait again if `phase` is `digesting`.
See [the digester contract](../task-digest/README.md).

Tasks stop at the end of the writer's turn (generation), on interruption,
close, recovery or supervisor shutdown. Compatible `/reload` keeps the same
owner and tasks; a policy-changing reload or expired handoff stops them.
A sandbox task runs in a separate session and process group from its
launcher. An early stop kills the launcher's private group before the
command starts. After startup the supervisor kills the namespace's first
process only if its recorded identity still matches, then kills the
launcher. Confirmation requires launcher close and observed namespace death.
On the host, a process that leaves the task's group is neither tracked
nor stopped with the task. Once the group is empty the supervisor drains
output for up to one second. If a detached process still holds a pipe,
the supervisor closes it and records `detachedOutput: true`; later writes
fail as they would to a closed `bash` pipe. This alone does not quarantine
the writer. Host processes can also survive a supervisor crash. An
unconfirmed stop makes the run uncertain and quarantines the writer even
at an ordinary turn end. The supervisor keeps counting the task against
capacity until it observes confirmation.
See [task lifetime and recovery](docs/ponygirls-subagents.md#writer-background-tasks).

### Delegated governing-session tools (MCP etc)

Host-isolated children (`none`/`worktree`; readers and writers alike) may
additionally call explicitly approved governing-session tools — typically
MCP tools such as `mcp__codegraph__codegraph_explore` — through the
supervisor's governing-runtime dispatcher. The root `allowedTools` list
holds full-name patterns (`*` globs whole names; other regex punctuation is
literal; no `+`/`-` grammar); sandbox children and reviewers never receive
external tools, and built-in/control/delegation names (`read`, `bash`,
`send_message`, `spawn_agent`, `submit_gate_decision`, `manage_gate`, …)
are never delegable even via `*`. A malformed list fails visibly
(`INVALID`), never silently discards entries.

By default a child gets **no delegated tools**. Name the sets the brief needs:

```text
spawn_agent(task_name="trace", profile="reader", tools=["codegraph"], message="Trace the call with CodeGraph.")
```

`toolSets` maps names matching `[a-z0-9][a-z0-9-]*` to nonempty lists of
`allowedTools`-style patterns. A host spawn selects the union of the named
sets, intersected with `allowedTools`. `tools: []` selects none; omission
selects `defaultToolSets` (empty unless configured). Use `tools: ["all"]`
or `defaultToolSets: ["all"]` for the previous behavior. `all` is built in,
not redefinable. Unknown names fail at spawn or, for defaults, at policy load.
Sandbox children ignore defaults and reject a nonempty `tools` selection.
Reviewers never receive delegated tools. Only new spawns select sets;
resuming an agent intersects its recorded concrete grant with the current
root and owner grants, even for sessions recorded before tool sets.

Each edge resolves patterns to concrete currently-callable parent names and
intersects with the owner's grant, so children cannot widen authority and
runtime updates (deferred/codemode tools, MCP reconnects) never silently
widen admitted children. The worker registers only its allowed concrete
names with the parent's actual schemas/descriptions (no generic catchall);
every call is re-authorized at execution with binding, worker-instance,
task-run/generation, and interrupt fencing. Effects run in the supervisor
via the governing runtime with broker-owned IDs and child-owned
cancellation (a parent's spawn return is not inactivity); intent is
journaled before effects with unique IDs, outcomes as ok/error/uncertain
(never replayed), results bounded to IPC limits with text/image/structured
content, errors, and billed usage preserved and accounted exactly once in
the supervisor journal (not the parent transcript). Session
reload/replacement/disposal revokes the binding and cancels in-flight
external work.

This is independent subagent authorization (same model as the file/shell
broker): governing `tool_call`/`tool_result` hooks, permission prompts,
transcript events, and `nestedCalls` summaries are NOT replayed for
delegated calls. The pinned five-argument runtime adapter is an
implementation constraint, not hook equivalence.

Extensions whose tools need the preparation such a hook performs opt in
through the `pi.events` channel `ponygirls-subagents:prepare-delegated-call`
(`src/delegated-call.ts`). After authorization and immediately before the
effect, the supervisor emits `{ toolName, input, cwd, waitUntil }`: `input`
is a copy of the validated arguments that handlers may change in place,
`cwd` is the child's working directory, and `waitUntil(work)` (called
synchronously, before the handler's first `await`) makes the call wait for
`work`; a rejection blocks the call with `BLOCKED: <message>`. A call no
handler claims starts without yielding, as before. Live checks run again
after preparation, and cancellation returns promptly without
waiting for it (the extension's own work continues). Preparation is not
authorization: a handler cannot grant a tool. The child's per-call wait is
bounded by its 15-minute supervisor tool timeout; a retry joins work still
in progress. ponygirls-codegraph uses it to build a missing index before a
child's query reaches the MCP server.

Every nested/direct call is re-authorized live immediately before effects
(current binding, worker identity, active task/generation, current
root/owner grants, live scope); completed scopes are revoked, so retained
contexts die with `STALE_GENERATION`, and each nested invocation gets its
own scoped context (never the outer scope object). Cancellation combines
child lifetime with explicit nested signals and never waits indefinitely:
cancelled calls return promptly while late settlements journal a single
`uncertain` outcome (usage preserved) or a guarded recovery event after
fencing. Results preserve the invocation's own valid SDK `Usage` verbatim
on the wire (totalTokens, cost breakdown); the internal ledger keeps a
separate numeric aggregate (own + nested, exactly once) for accounting and
`usage.reported`, never mapped back into SDK shape. Control-quiescence (no
owned jobs) is distinct from effects-stopped: fencing records durable
uncertainty and a next task may proceed after terminal UNCERTAIN in host
scope, with late billing preserved under the original identity; replays
rebuild duplicate fencing and never re-account.

## Which task ends wake the governing session

Set `notify` on `spawn_agent`, or override it for one descendant run with
`send_message(mode="task", notify=...)`. Omission on reuse keeps the spawn
setting. Nested delegation changes only the governing session's notices.
A failed [post-pass command](#post-pass-command) always wakes the session,
including under `none`. For all other ends:

- `outcome` (default): report every end immediately.
- `failure`: use for a gated unit whose pass needs no decision. Hold `passed`
  and `succeeded` (including advisory review regardless of feedback); report
  every other outcome immediately. Held ends arrive in order with the next
  notice or when the tree is idle, whichever comes first.
- `none`: never report this run's end, even at idle. Use `wait_agent` to join.

The tree is idle when no run is in progress and no queued task can start
without manual action. Queues on quarantined agents, behind explicitly
interrupted reviews or blocked by an admission hold do not delay delivery.

Messages and questions to the governor, quarantines and controller failures
still wake it. The journal, waits, status and results still include quiet ends.
Held ends are handed to Pi exactly once across orderly reload and clean replay,
at least once across a crash. See [notice delivery](docs/ponygirls-subagents.md#notice-delivery)
for the idle rule and the limits of that guarantee.

## Waits and the prompt cache

To reduce prompt-cache misses, `wait_agent` can end with reason `timeout`
before the requested timeout (which is capped at 300 seconds). It measures
from the caller's most recent conversation request and reserves 20 seconds
for the next request to start. Its budget follows the retention picked for
that request, not the current setting. It uses Anthropic's five-minute or
one-hour window as a heuristic, not as evidence of another provider's TTL
or a cache hit. If caching was explicitly disabled, the window has already
passed, or no request is known, the wait is not shortened for caching.

- The governing session records the option at Pi's request dispatch boundary.
- Children use the governing session's preference for the admitted provider
  unless the request already supplies its own option. The worker receives it
  on admission, including when a resident worker is reused. Auxiliary calls
  such as compaction don't take this preference or reset the wait window.
- Where no scoped preference is supplied, `PI_CACHE_RETENTION` still supplies
  the adapter default and the wait heuristic. Workers inherit that value at
  launch.

The rule does not help where the next request is late for another reason: a
tool call of the same turn that runs longer than the wait, a child that queues
for a runnable slot after its wait, or a session that ended its turn and is
woken by a notice later.

## Capacity recovery and retained models

Before falling back to working alone, inspect `list_agents` and the capacity
feedback. `list_agents` returns `{ agents, capacity }`; `capacity` holds the
current use (`runnable`, `resident`, `queued`, `open`, `reserved`, `created`)
and the effective `limits` (`maxRunnable`, `maxResidentWorkers`,
`maxOpenAgents`) from the policy file (see Configure). `close_agent` returns
the same `capacity`, and `CAPACITY_EXCEEDED` errors name the exhausted limit
and carry it in their details. The three limits are independent and shared by
the whole tree:

- **Open identities** (`maxOpenAgents`, default 48) include ordinary agents,
  nested agents, and managed reviewers, even when idle or unloaded. A complete
  main/reviewer panel is reserved atomically. `close_agent` releases each newly
  closed identity's slot after cleanup and durable closure; waiting, eviction,
  interruption, and task completion do not. Closed identities cannot resume.
- **Runnable slots** (`maxRunnable`, default 16) park accepted work until a
  slot is free. Top-level children, nested children, and gate reviewers draw
  from one pool; an agent waiting in `wait_agent` releases its slot while it
  waits. Busy parents therefore starve queued nested children: work is not
  deadlocked, but stays queued until running work settles. Wait for owned runs
  to settle; do not create replacement identities. If this recurs, raise
  `maxRunnable` (and `maxResidentWorkers` with it) in the policy file. Each
  runnable agent is a full pi worker process: host CPU and memory and the
  model providers' rate limits set the real ceiling.
- **Resident workers** (`maxResidentWorkers`, default 24) are evicted automatically when eligible idle
  workers become available. Wait for running work/checkpoint capture to finish.
  Resident saturation is not open-agent exhaustion.

At the open-agent cap, reuse a settled, open, ordinary agent with
`send_message(target="<id>", mode="task", message="...")`. This starts a new
run under the same identity, history, workspace, grants, and retained model.
The governing session may reuse any eligible descendant, not just direct
children; a child may reuse only its own descendants. Capacity feedback lists
all eligible descendants within that authority. A governing-session
model/provider change **does not** switch retained children.
The capacity response separates same-model reusable IDs from checkpoint-ready
model-switch IDs. A fresh gated/reviewed spawn still needs its reserved managed
reviewer identities; ordinary-agent reuse is not a substitute for that panel.

To give a settled writer a fresh validation gate while keeping its identity,
model, history, and Git workspace, the governing session can pass:

```text
send_message(target="<settled-writer-id>", mode="task", message="Correct the implementation.", gate={model:{provider:"<provider>", id:"<reviewer-model>"}, thinkingLevel:"high", prompt:"Verify the correction."})
```

This starts a new task run and needs enough open slots for the whole new
reviewer panel. The previous run's result and reviews are unchanged. Do not
combine `gate` with a main `model` override or use it on a busy or queued agent.
If the writer needs to reload, the gate requires a validated checkpoint of its
latest execution generation; it will not start a fresh conversation.
Omitting `gate` starts an ordinary follow-up. To re-review an existing frozen
candidate without sending new work, use `manage_gate` with `retry_review`.

For an explicit model/provider change, the owner or governor can pass:

```text
send_message(target="<settled-id>", mode="task", message="Continue the audit.", model={provider:"openai-codex", id:"<exact-model-id>", thinkingLevel:"off"})
```

The exact provider/id must be permitted by root `allowedModels` (`[]` denies
explicit overrides; `null` allows all). The model must resolve in the worker's
approved model store. The override is task-only, not a note/steer/reply; children
cannot change their parent or siblings. Running, starting, queued, closed,
gated/reviewer, joining, checkpointing, quarantined, loading, and owned-work
states are rejected. Unknown usage or a root admission/billing hold also blocks
switching: this path never retires a potentially outstanding billing obligation.

Switching requires a validated checkpoint of the current settled generation.
If capture is still running, wait and retry. A missing/stale checkpoint fails
closed without stopping the old worker or discarding history. Resolve the
checkpoint failure before retrying; a same-model task can continue on a retained
worker without switching. Unknown usage is sticky accounting uncertainty, not a
zero-cost result; no automatic reconciliation/reset is supplied by this operation.
Once accepted durably, the replacement model and task intent survive replay;
the worker reloads the selected native branch and appends model/thinking metadata
without rewriting earlier messages or their billing attribution. Unavailable
models fail visibly at reload; they are not silently replaced by the root model.

Alternatively, close an unneeded subtree with `close_agent(target="<id>")`.
The governing session may target **any subordinate**, including a nested agent;
children may close only their own descendants. Closure includes associated managed
reviewers, releases one slot per newly closed identity, and never releases the same
slot twice. A replacement spawn uses a fresh identity and task path. No extra kill
or budget-reset tool is needed.

`close_agent` irreversibly tombstones identities while preserving sessions,
results, worktrees, and cumulative usage/creation accounting. Capacity is restored
from the final open/closed journal state on recovery, including sessions written
under the former lifetime-cap policy. Automatic resident-worker eviction releases
only a process: the identity stays open, consumes an identity slot, and remains
eligible for later reuse. Retained-file cleanup is a separate operator action.

Reclaiming admission is not proof that external effects have stopped. A settled
invocation or a closed identity may still have uncertain/background-owned effects;
inspect that backend's ownership/status and join or manage it explicitly. Closure
does not clear billing uncertainty, recovery holds, or required reviews. If safe
reuse or enough open slots for a required panel remain unavailable, report
**delegation unavailable** before solo fallback; never reopen tombstones or bypass
reviews. If independent delegated review cannot be obtained, state that it was
**not performed**; self-review is not independent review.

## Compact campaign views

`list_agents()` still returns the full JSON tree. For a quick status check
or a journal since your last look, ask for plain text:

```text
list_agents(view="units")
5 parser state=settled outcome=passed mode=gate round=2 verdicts=1:approve head=eb10ef67c6b1 dirty=1 changed=1 outside=1 tasks=1 failed=0 agentReady=true agentOpen=0
capacity runnable=0/16 resident=1/24 open=1/48 queued=0 created=1 reserved=0

list_agents(view="history", cursor=80, limit=1)
2026-12-28T20:55:30.153Z 5 parser gate.decision round=2 candidate=candidate-2 reviewer=1 verdict=approve
cursor=85 end=false
```

Use the reference before the slug (`5` here) as the target of `read_agent`.
The units footer counts omitted rows when the tree is too large. Continue
history with the returned cursor until `end=true`, even after a page with no
events. Lines reflect journaled facts, not a coordinator's log. Live states,
open questions, pending observations and capacity may change across restarts.
See [compact campaign views](docs/ponygirls-subagents.md#compact-campaign-views)
for visibility, bounds and which checks the journal records.

## Run feed for Pi extensions

The governing session exposes committed assignments and gate evidence through
`ponygirls-subagents:runs-v1`. The [interface](src/runs.ts) is read-only.
Request it on attachment and on the channel's `:ready` announcement to handle
either extension order. Only the active root answers. A consumer that already
holds a feed for that attachment can ignore duplicate announcements.

```ts
pi.events.emit("ponygirls-subagents:runs-v1", {
  rootSessionId: ctx.sessionManager.getSessionId(),
  respond(feed: RunFeed) {
    const start = feed.watermark(); // For new work only. Resume saved cursors instead on reconnect.
    const unsubscribe = feed.subscribe(scheduleRead);
    const first = feed.read(start, 64);
    // Persist first.events with first.nextSeq. Schedule another page unless first.eof.
    // Keep unsubscribe for teardown.
  },
});
```

- `read(afterSeq, limit)` scans 1–256 **journal records**, after the given
  sequence, with at most 256 KiB of event data per page. Filtered records
  advance the cursor even on empty pages. Invalid cursors and gaps throw.
  Use root session ID and sequence for deduplication. Wakes are coalesced
  hints after commit. Reload, shutdown or session change revokes access.
- Join by root and task-run ID. Ordinary spawns and task deliveries carry
  the original request, sender and originating run. Older nested spawns can
  lack the parent run. A gated follow-up's registration and mailbox receipt
  identify the same assignment. A linked retry or bypass names its predecessor.
  Managed reviewers appear on their gate. `writing()` independently reports
  current unfinished or queued writers using isolation `none` or a caller's
  prepared workspace. It cannot certify that any particular file changed.
- Compare candidate fingerprints across generations. Check evidence covers
  the recorded round, excluding individual approval reruns. Reviewer decisions
  and repairs precede the controller's `task.terminal` outcome. Workspace and
  background task facts can arrive later. Null fields indicate unavailable data.
  The feed excludes instructions, commands, output, finding prose, file paths
  and transcripts. Check and finding IDs are untrusted data. Lists expose up to
  32 items each and omit IDs containing controls or longer than 128 code units.
  `omitted` counts excluded items, or omitted task records on `task.facts`.

## Ungated example

Copy IDs from the tool results as strings. For example, `agentId: "12"` and
`taskRunId: "13"` name different things; `manage_gate` targets the **run**,
while `send_message` targets the **agent**. A question's `messageId` goes
in `reply_to` with its sender as the target. The governor and all descendants
in the same session use the same numbers, subject to their own permissions.
Use `list_agents` to look them up again. Old UUIDs still work on input.

```text
spawn_agent(task_name="triage", message="Summarize open defects in this repository.", profile="reader")
list_agents()
wait_agent(targets=[{agentId:"<id>", taskRunId:"<run>"}], condition="all_settled", timeout_ms=120000)
read_agent(target="<id>", view="result")
```

`usage` in `list_agents` and `read_agent` reports `inputTokens` (the whole
prompt, cached parts included) with `cacheReadTokens` and `cacheWriteTokens`
as its cached parts, `outputTokens` with `reasoningTokens` as its reasoning
part (`null` when the provider reports no breakdown), `cost`, and `unknown`
(some usage never arrived; never read as zero).

Workers also register the packaged headless `/perf` collector explicitly,
without discovering ambient extensions. Measured responses and failure counts
append to the host agent directory's `model-stats.jsonl`, so `/perf` combines
parent and child requests by model and effort. Unmeasured historical requests
are not backfilled. Existing retained worker processes need replacement to
pick up collector changes.

A child's question ends a settlement wait with `reason: "needs_response"`;
its text is in `messages` (and `openQuestion` in `list_agents`). Answer with
`send_message(target="<child>", mode="note", reply_to="<messageId>", message=...)`
and wait again.

`externalTools` in `list_agents` and `read_agent view=status` names the
governing-session tools a child may call (empty for sandbox children and
reviewers); anything else outside its files it knows only from what it is
told. The `spawn_agent` and `send_message` prompt guidelines (governing
session and nesting children alike) therefore ask the delegating side to
read such external state immediately before relaying it, including when
answering a child's question, and to state its source and observation
time; an earlier result, such as the response that created a merge
request, is relayed only as history with its age.

For campaign units, pass `result: "record"` to `spawn_agent`. Before the
final text of each task, the child is asked to call `submit_result` with
`ready`, `open` and optional `notes`. Read `status.agentStatement` in
`read_agent view=status` (current run) or on the first `view=result` page
(the run whose text you are reading). `list_agents` summarizes readiness
and the open count. A missing statement never changes an outcome or a gate
verdict. See [worker statements](docs/ponygirls-subagents.md#worker-statements)
for limits, replay and what fits in a reply.

A result is the child's final text, the first 8,000 characters by default.
`result_limit` on `spawn_agent` keeps up to 524,288 characters per task run
(a larger value is refused), and `read_agent view=result` pages through
them: each reply states `totalLength`, `offset`, `nextOffset`, and
`truncated`.

```text
spawn_agent(task_name="audit", profile="reader", result_limit=200000, message="Report every finding as JSON.")
read_agent(target="<id>", view="result")                    # reply: nextOffset=<n>
read_agent(target="<id>", view="result", offset=<n>)        # repeat until nextOffset is null
```

## Gated example

```text
spawn_agent(task_name="parser", message="Implement empty-input handling per SPEC.md.", profile="writer",
  base_commit="a1b2c3d",
  gate={model:{provider:"openai", id:"gpt-5"}, thinkingLevel:"high",
        prompt:"Require the empty-input case with check evidence.", maxRounds:3,
        checks:[{id:"tests", command:"npm test", timeoutMs:300000}],
        promisedOutputs:["src/parser.test.ts"]})
```

`checks` (writers only) run in the writer's workspace before every review.
Every check must exit zero in that round **and** on the approval recheck.
A failed check before review rules out approval; the controller skips the
recheck rather than letting a later success override the failure.
`promisedOutputs` (writers only) name files the deliverable must contain;
they are part of the reviewed candidate.

Each `timeoutMs` defaults to 120000. The maximum is
`gateCheckTimeoutCeilingMs` in the policy (600000 if absent; two hours
by default in Home Manager). For example, with the policy above:

```text
checks:[{id:"suite", command:"./test", timeoutMs:3600000, digest:"junit"}]
```

Through ten minutes without `digest`, reviewers get the exit code and
first 4,000 characters, without a log. A larger timeout or a `digest`
uses the task runner and keeps a bounded log with the session. A digest
uses the same names, paths and limits as `bg_task`. It replaces the output
preview, not the exit evidence; failure gives the tail and a reason.
Host reviewers can read the log at the supplied path. Sandboxed reviewers
cannot; without a digest they get the tail instead of the prefix.
To fit the review prompt, the controller can shorten check texts with a cut
marker. It keeps IDs, exit codes and visible log paths. If the required
content alone is too large, the gate reports `gate_error` after checks.
See [gate checks](docs/ponygirls-subagents.md#gate-checks).

### Post-pass command

For a routine handover the governing session can add, for example,
`onPassed: {command: "./record-approval", timeoutMs: 120000}` to a Git
writer's `gate`. This is **off by default**. Setting `gateOnPassedAllowed`
to true lets the controller run that command without another governing
turn, with the same authority as a gate check. Obtain the repository
owner's explicit permission before using this to push or open review requests.

The controller requires a clean commit at candidate freeze and the same
clean, unchanged candidate after unanimous approval and successful rechecks.
Any `assume-unchanged` or `skip-worktree` entry prevents verification, even
an absent path in a sparse checkout. There is then no handover and `run`
reviewers get no shell; the handover result and review explain why.
It records intent before launch and never automatically retries. The gate
still ends `passed` if the command fails, cannot start, times out, is
interrupted or has an uncertain result. All these cases wake the governing
session regardless of `notify`. Inspect `read_agent` status or reviews before
taking action. A linked retry is a new run and may execute the command again.
See [execution and recovery](docs/ponygirls-subagents.md#post-pass-command).

### Gate tool definitions

The definitions of the subagent tools are long (`spawn_agent`, `send_message`
and `manage_gate` about 2,850, 1,430 and 1,030 tokens for a Claude model) and
repeat the gate's fields at four places. Shorter ones were compared with them
in `scripts/tool-definition-pilot` and are not used: with the gate declared
once and referred to, a mid-sized model sent `review: {}`; with the fields
declared without their descriptions, or with shortened tool descriptions,
another model put a reviewer's thinking level inside `model`, which the gate
refuses. For `spawn_agent` a run of its own decided, six models with both
texts at the same time: with the shorter description a small model started a
writer in a prepared work tree as asked in 6 of 36 sessions, against 26 and
25 of 36 with this one, which says for each of the two paths which isolation
it goes with. Shorter texts of `list_agents`, `read_agent` and `close_agent`
showed no fault of their own; they went back with the group, as that
comparison's rule says. What the comparison did change here: `close_agent`
named a default cap of 32 after the scheduler's default had moved to 48, and
now takes the number from the scheduler.

Other shapes of a gate were compared with this one as well (amendments 11 and
12 of that pilot) and are not used. With a list of reviewers only, whether a
reviewer was `{model: {provider, id, thinkingLevel}}` or `{provider, model,
thinkingLevel}`, the smallest Claude model wrote fewer good gates (38 and 36
of 60 against 50) and more arguments that were not valid JSON: one reviewer,
which most gates name, then sits deeper. With one reviewer named beside the
rubric by `provider`, `model` and `thinkingLevel`, a small GPT model passed a
`review` beside the `gate` in a third of its sessions and started a gated
writer as asked in 19 and 18 of 36 sessions against 67 and 70 of 72.

`manage_gate` is registered with the other tools and declared to the governing
model only from the session's first gated or reviewed run on: the `spawn_agent`
or `send_message` call that starts one declares it, and so does opening a
session whose store holds one. Before that it has nothing to act on, and a
session that never gates is spared its definition in every request (about
1,030 tokens for a Claude model). The comparison with declaring it from the
start is amendment 11 of `scripts/tool-definition-pilot`.

The main execution settling records a *candidate*, not success. Each managed
reviewer reads the paused workspace and returns one structured decision
through `submit_gate_decision`. Terminal outcomes are `passed`,
`review_limit_reached`, `gate_blocked`, `gate_error`, `candidate_superseded`,
or (explicit governor bypass only) `gate_bypassed`.

### Reviewers that run commands

For a Git writer with a shell, set `run: true` beside a single reviewer's
`model` or on individual `reviewers` entries, in `gate` or advisory `review`:

```text
review={model:{provider:"openai", id:"gpt-5"}, thinkingLevel:"high", run:true,
        prompt:"Reproduce the reported regression and say what the test proves."}
```

Each evaluation gets `bash`, `write` and `edit` in a fresh, disposable
checkout of the frozen commit. It has its own Git metadata, no remote and
borrows objects through an alternate. Filtered files such as LFS pointers are
as stored in Git. Ask a host writer to commit: staged, unstaged or untracked
changes (not ignored files), an unknown commit, unavailable Git objects or
checkout failure including the 120-second deadline mean **read-only review**.
Sandboxed writers cannot write the source Git administration to commit their
changes, so expect read-only review of changed sandbox worktrees.
The prompt and `read_agent view=reviews` give the reason.

Budget disk and time per running reviewer per round. On bigvm0 on 28 Dec,
an alternate-based checkout of 313,843 files took 31 s and several GB;
removal took 8.5 s. That measurement included LFS smudging, disabled here.
The writer's isolation applies. File writes are rooted in the copy; a host
shell is **not confined**, and a process that detaches itself may outlive
cancellation. Never change the original. Approval still requires the
candidate fingerprint to match. See [review copies](docs/ponygirls-subagents.md#review-copies).

### Reviewer panels

Use `reviewers` instead of `model` for a panel. `prompt` and `thinkingLevel`
can be shared or supplied independently on each reviewer; per-reviewer values
replace the shared ones. Each reviewer must resolve both values. Repeated
models are allowed (for example, with different rubrics).

```text
spawn_agent(task_name="parser", profile="writer", message="Implement SPEC.md.",
  gate={prompt:"Require conformance to SPEC.md.", thinkingLevel:"high",
        reviewers:[{model:{provider:"openai", id:"gpt-5"}},
                   {model:{provider:"anthropic", id:"claude-sonnet-4-5"},
                    prompt:"Check security and failure handling."}],
        maxRounds:3})
```

All reviewers evaluate the same candidate independently. The controller waits
for the entire panel, then combines findings in reviewer declaration order
(with reviewer attribution, including overlapping finding IDs). Every reviewer
must approve for a gate to pass; any execution/protocol error produces
`gate_error`, otherwise any blocked verdict produces `gate_blocked`, otherwise
any revision request triggers one combined repair. An approval may omit
`blockers` or send an empty list (it is recorded without the key either way);
an approval with a non-empty list, or with `blockers` that is not a list, is a
protocol error (`approve must not carry blockers`). So are two forms of the
fields the gate keeps beside the verdict: an approval or a revision whose
`reason` is present and is not a string (`reason must be a string`), and a
blocked verdict whose `advisories` do not pass the check that an approval's
advisories pass (that check's message, for example `advisories must be an
array`, `finding.id must be nonempty` or `evidence ref … does not resolve to
the candidate view`). The round limit counts
**candidates**, not individual reviewers. Only unanimous approval of an
unchanged candidate whose checks all passed triggers a recheck.

When a check fails, reviewers can request a revision so the writer can
repair the candidate in another round. If they instead all approve, the
gate ends with `gate_error` (`GATE_INVALID_APPROVAL`), naming up to five
failed checks. The refusal is terminal, so request repairs in a new gated
follow-up task for the writer. To investigate a flaky check, the governing
session can use `manage_gate retry_review` to run the checks afresh on the
same candidate.
Where policy allows, an explicit `manage_gate bypass` records acceptance
of the risk, not a pass.

A resumed panel retains completed feedback and reruns only interrupted members.
Recovery never infers a missing verdict or automatically reapplies a completed
panel; `manage_gate resume_review` explicitly resumes an interrupted panel or
finishes its unapplied aggregate. A replacement specification on `retry_review`
uses correctly configured reviewer models and prompts.

### Retaining a gate reviewer

Set `retain:true` beside the single reviewer's `model`, or on individual
panel entries. The first round is a full review. Later rounds continue
that reviewer's conversation to check its findings and the corrections,
**not** to give a second independent reading. For one, omit `retain` or
use `manage_gate retry_review`: a linked run starts fresh even if the
reviewer identities are reused. One-shot `review` refuses `retain`.

The worker stops after each decision. On verified restore the only addition
before the recheck is the missing accepted tool result for that decision;
no earlier entry is edited. A missing, changed or refused session, changed
model or thinking level, unknown or over-half context, oversized required
recheck material or an interrupted evaluation means a fresh review. If a
restored worker ends without a verdict it gets one fresh attempt. See
`read_agent view=reviews` for the form and reason. After the provider's cache
window the context is cached again at full price, reducing the saving.

A recheck blocker can name `returns:"F1"` for the reviewer's own unresolved
blocker `F1` from the preceding round. The repair names the link. A second
consecutive return in the chain stops repairs with `review_limit_reached`,
even for unlimited rounds. See [retained reviews](docs/ponygirls-subagents.md#retained-reviews).

### One-shot reviews (no gate or repair loop)

Pass `review` instead of `gate` for advisory feedback. It accepts the same
single-reviewer or panel configuration, but not retention, rounds, checks, or promised
outputs. `gate` and `review` are mutually exclusive; only the governing session
configures either.

```text
spawn_agent(task_name="analysis", profile="reader", message="Analyze the design.",
  review={thinkingLevel:"high", prompt:"Identify unsupported assumptions.",
          reviewers:[{model:{provider:"openai", id:"gpt-5"}},
                     {model:{provider:"anthropic", id:"claude-sonnet-4-5"}}]})
wait_agent(targets=[{agentId:"<id>", taskRunId:"<run>"}], condition="all_settled")
read_agent(target="<id>", view="result")
read_agent(target="<id>", view="reviews")
```

After successful main work, every requested reviewer runs once. Approval,
revision, blocked verdicts, and reviewer failures are returned as feedback;
none triggers acceptance/rejection or another main generation. The task ends
`succeeded`, not `passed`, unless a `run` reviewer's command stop or copy
removal cannot be confirmed: then it ends `gate_error`.
Main execution failure still ends the task normally
without reviewing a nonexistent candidate. The candidate stays paused until
all reviews finish, so queued tasks cannot change it under the reviewers.

### Reading all feedback

`read_agent view=result` preserves the main deliverable and includes
`reviewCount`. After the task settles, `view=reviews` returns the concatenated,
attributed structured verdicts and failure diagnostics from **every round**,
including blockers, advisories, blocked reasons and missing prerequisites.
Each verdict is printed as JSON, as the gate recorded it. Beside the findings
it holds what else the reviewer submitted: of an approval and of a revision
the answer text (`reason`), unchanged, as the last key; of a blocked verdict
its `advisories`, as the last key. An empty text or an empty list is recorded
as none, without the key. Both are shown here only: the repair message a
writer receives and the findings shown to the reviewers of the next round hold
neither. A verdict recorded before the gate kept the two has neither key, and
nothing is added to it when the journal is read: for such a record the absence
does not say that the reviewer gave none.
`task_run_id` selects an older run. Like result text, review text is paged using
`offset` / `length`; follow `nextOffset` until `null` to receive everything.
Reports are not cut at the main agent's `result_limit`, fit the tool's output
bound per page, and survive restart. During a panel use `view=events` for
progress; report pagination is available after settlement so offsets are stable.

## Tests

```sh
nix build .#checks.x86_64-linux.ponygirls-subagents   # tsc + the suite, in the nix sandbox
```

Locally, link `node_modules` as the check does and run
`node --test tests/*.test.ts`. Most tests need no credentials;
the tests on real workers need `PI_SUBAGENTS_SDK_ROOT` pointing at the
Pi monorepo the flake builds (deterministic provider; still no network).
`VERIFIED_SDK_VERSION` in `src/types.ts` is the one statement of the Pi SDK version the
extension was verified against, and "pinned" in this document means that version. Three test
files fail on any other (`tests/verified-sdk.ts`), and the message says what to do after an upgrade.
Live-provider runs are manual: `pi --no-extensions -e <this dir>/index.ts --model ... -p ...`.

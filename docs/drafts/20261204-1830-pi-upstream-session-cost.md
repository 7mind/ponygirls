# What pi itself costs per turn on a long session: two local patches, the same two changes for upstream

Status: 2026-12-04, final after two review rounds. Two local patches of `nix/pkg/pi-coding-agent`: the boundary
preview without drafts and the root-to-leaf path. A third change, a cheaper copy of the `context` event, is not
applied (section 3); its patch is kept beside this file under `not-applied/`. The two changes of the local
patches were offered upstream on 2026-12-04 as https://github.com/earendil-works/pi/pull/12837, with the same
changed lines, from the account upstream has approved (the owner's decision Q411); nothing else was sent
upstream: no issue, no comment (section 6).

## 1. The defect

pi (`earendil-works/pi`, tag v1.7.0, and `main` at 41ceb4da7 of 2026-12-04, where the code concerned is the same)
repeats work that grows with the session at every model request and at every turn boundary. Measured on a
private copy of one real session: 29,920 journal entries, all on one branch; 2,696 context entries after the
last compaction, 1,703 messages; the message list holds 147,359 objects and arrays and 12.5 million string
characters.

| What | How often | Cost on that session |
|---|---|---|
| `ExtensionRunner.emitContext()` deep-copies the whole message list with `structuredClone()` | once per model request, also when no extension handles the request | 139 to 176 ms |
| `AgentSession._buildBoundaryContext()` builds an in-memory `SessionManager` from the whole branch | once per `turn_end` or `agent_before_settle` handler and once more per event; none with no handler | 209 to 235 ms per `turn_end` with eight handlers (nine managers); 59 managers per turn of six requests, 35 of them with no proposed entry |
| `SessionManager.buildSessionProjection()` copies the journal, walks from the leaf by id twice and scans the path twice | 102 times per turn of six requests with the ponygirls extensions, 22 with none | 12.4 to 14.5 ms |
| `SessionManager.getBranch()` walks from the leaf by id | about 140 times per turn (pi and extensions) | 3.4 to 3.9 ms |

The times are medians inside one node process, three processes each, on the session loaded read-only
(`bench-paths.mjs` of the evidence, section 7); the counts were taken inside real turns. The first grows with the
context after compaction (7 ms at 2,520 small messages, 114 to 124 ms at 30,000), the others with the branch
(a `turn_end` with eight handlers: 30 ms at 7,500 entries, 121 ms at 30,000, 344 ms at 60,000).

## 2. The two local patches

Each is one patch with its tests; neither needs the other, and each applies alone.

**The boundary preview without drafts** (`boundary-preview-without-drafts.patch`; `core/agent-session.ts`). The
scratch manager exists so that the entries a handler proposes can be applied with the real `append*` methods and
their validation, and the resulting context shown to the next handler, without touching the session. It is
left out only when no entry is proposed and the session's leaf id is `null` or the non-empty id of an indexed
entry: the
scratch manager would then hold that leaf's branch and that leaf, so the session's projection is the same. In
every other case it is built as before: with proposed entries, and with any other leaf id (a
session file whose last entry has an empty or missing id), where the leaf's branch is empty while the session's
projection falls back to the last entry. A session without a header still fails with "Session header is
missing". The preview is still built after every handler, because a handler may edit `event.entries` and
`event.context` in place.

**The root-to-leaf path** (`session-leaf-path.patch`; `core/session-manager.ts`). `SessionManager` keeps the
entries from a root to its current leaf. Entries appended to the leaf extend the kept path; any other move of
the leaf (`branch`, `resetLeaf`, `branchWithSummary`) walks the tree again; `newSession` and every rebuild of
the index (`setSessionFile`, `createBranchedSession`) drop it. `getBranch()` returns a copy of it and
`buildSessionProjection()` reads it; the exported `buildSessionProjection()` and `buildContextEntries()` walk
once instead of twice. The results are those of the walk because an entry and its parent do not change once
appended. Two cases take the old code:

- A path whose first entry names a parent that is not in the index is returned and not kept, so the next call
  walks again and finds a parent appended since.
- `buildSessionProjection()` uses the kept path only when the leaf id is `null` or the non-empty id of an
  indexed entry; otherwise the original call decides (it falls back to the last entry).

What is weaker than before: an extension that rewrites `parentId` of a live entry (never supported: entries
are append-only) is no longer followed by `getBranch()` until the leaf leaves that path. An entry's `parentId`
is read once per walk, as before.

## 3. The copy of the `context` event: not applied

`not-applied/context-event-copy.patch` (`core/extensions/runner.ts`, a new `utils/clone-data.ts`, two test
files) replaced `structuredClone(messages)` in `emitContext()` by `cloneData(messages)`, which copies ordinary
objects and dense arrays itself, without serializing strings, and sends anything else to `structuredClone()`.

What it gained, in-process on the session of section 1: 68 to 80 ms per `context` event against 135 to 176 ms.

What the two review rounds reproduced, each a result other than `structuredClone()`'s:

- an accessor property is read twice when the input then goes to `structuredClone()`;
- a key that an accessor deletes while its object is being copied is copied as `undefined`;
- an accessor at an array index that appends an element makes the copy one element longer;
- a built-in whose prototype was set to `Object.prototype` (a Date, a Map, a typed array) is copied by its
  enumerable own properties, not by its internal data;
- a Proxy of a plain object or array and an `arguments` object are copied where `structuredClone()` throws;
- a setter on `Object.prototype` shadows an own data key of an ordinary `JSON.parse` object: the copy assigns,
  so the setter runs and the copy lacks the key, where `structuredClone()` defines the property.

The first form also returned the agent's own list when no handler was registered; that changed errors and let
a provider serialise live message objects, and was removed in the first round. Each round found a further
difference from the documented guarantee ("deep copy ..., safe to modify"), so the copy is not narrowed again:
the patch is not applied, `emitContext()` is the base's, and the cost stays (139 to 176 ms per request on that
session, also with no `context` handler).

## 4. Measurements

In-process, on the session of section 1 (medians, three processes each), made on the first form of the two
patches; the guards added since cost two comparisons per projection and one assignment per entry walked:

| | pi 1.7.0 with the 22 earlier patches | with the two |
|---|---|---|
| `turn_end`, eight handlers, the fifth proposing one entry | 209 to 235 ms | 89 to 94 ms |
| `buildSessionProjection()` | 12.4 to 14.5 ms | 4.2 to 5.2 ms |
| `getBranch()` | 3.4 to 3.9 ms | 0.16 to 0.17 ms |

In-process on builds of upstream `main` (section 6), a generated session of 30,000 entries on one branch with
2,520 messages in context, the same `turn_end` (medians of nine turns, three processes each): 138 to 163 ms on
the unmodified commit, 104 to 113 ms with the boundary change alone, 79 to 88 ms with the leaf change alone,
46 to 66 ms with both; `buildSessionProjection()` 7.5 to 9.2 ms against 1.5 to 1.8 ms; `getBranch()` 2.4 ms
against 0.15 to 0.17 ms. Made before the last correction of the leaf change (one read of `parentId` less).

The harness (`debug/20261204-1520-perf-harness`: one turn of five tool rounds, six model requests, main-thread
CPU) was run on builds that also held the copy: 4,330, 4,120, 4,200 ms without the patches against 2,440,
2,190, 2,000 ms with all three, every ponygirls extension loaded. The coordinator measures the build of the two.

## 5. How the patches were verified

- Tests added by the patches, in pi's layout, run by the local check phase:
  - `test/suite/agent-session-boundary-preview.test.ts` (19 cases): for seven sessions (plain, ending with a
    user message, a compaction, context edits, labels, a side branch the leaf is not on, empty) and both
    boundaries, no scratch manager is built and entries, messages and `canContinue` equal those of a preview
    that went through the scratch manager; a journal whose only message has an empty or a missing id is
    previewed through the scratch manager (no entry, no message, nothing to continue from); a new list per
    call; the missing header; no scratch manager during a real turn whose handlers propose nothing.
  - `test/session-manager/leaf-path.test.ts` (26): after every `append*`, a failed append, `branch`,
    `resetLeaf`, `branchWithSummary`, `createBranchedSession`, `setSessionFile` and `newSession`, and at each
    of 600 steps of a generated journal with branches and navigation, `getBranch()` and
    `buildSessionProjection()` equal a walk over `getEntries()` and the exported function, a repeated call
    reads nothing, and the returned array is the caller's own; an orphan's path is not kept and its parent,
    appended later, is found; an entry's `parentId` is read once; the two malformed journals project one
    message with an empty branch; a file rewritten under the same ids and loaded again gives the new entries;
    an entry that gets the previous leaf's id after `newSession()` is a path of its own.
- Each guard has a test that fails without it, and each count test fails on the source without its patch.
- The local build: type check, build, and the check phase with 953 tests of `packages/coding-agent` (705
  before the patches), which also runs eleven of upstream's test files for these paths
  (`test/extensions-runner.test.ts`, `test/suite/regressions/9789-context-handler-system-messages.test.ts`,
  `test/session-context-edit.test.ts`, the eight of `test/session-manager/`).
- The reviewer's four scripts (the reproduced differences of both rounds, run on the built packages) print the
  same lines for the base build and the build of the two patches.

## 6. For the submission upstream

Offered: the boundary preview and the root-to-leaf path, with the changed source lines of the two local
patches. Not offered: any change to `emitContext()`; the description names the cost of its copy as measured
and proposes no code.

The directory `20261204-1830-pi-upstream-session-cost/` holds the two changes as patches against upstream
`main` at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04, unchanged at the last fetch), with the message
of each commit. They are the two commits of the pull request's head, the branch
`fix/boundary-preview-and-leaf-path` of the submitting account's fork: ef6360f09 (boundary preview) and
bce15222b (leaf path), authored and committed as that account. The boundary test carries one comment more than
the local one, the reference to #10515. The description is the pull request's. The checkout they were made in,
on the development host under `/tmp`, was removed on 2026-12-05 with the earlier forms it held.

What ran there with node 22.23.5, the version of upstream's CI:

- At each commit: `tsc --noEmit` passes; the new test file and its neighbours pass (the boundary commit alone:
  105 cases in three files; the leaf commit alone on `main`: 199 cases in eleven files; the tip: 218 cases in
  twelve files).
- `npm run check` on the tip: exit 0, "Checked 2880 files in 2s. No fixes applied.", no error, warning or info,
  clean `git status` afterwards.
- `./test.sh` was run on the previous form of the branch, which differs from the final one in the lines of the
  last correction of `_getLeafPath()` and its one test, and at the same time on the unmodified commit: exit 1
  for both, with the same failing cases: 8 of `packages/chord` (7 in `test/node/app/app.test.ts`, 1 in
  `test/examples/61-tutorial/tutorial.test.ts`) and "No test files found" in `packages/env`.
  `packages/coding-agent`: 380 files and 3,386 tests passed on the branch (378 and 3,342 without the changes),
  6 files and 53 tests skipped on both. The other packages passed on both.
- The builds for these runs used the model data fetched earlier the same day (`build:offline` for
  `packages/ai`): the catalog fetch of `npm run build` failed once on a truncated response.

So the rule "`./test.sh` must pass" is not met on this host for a reason that does not involve the changes;
the submitter needs a host where `main` passes.

What upstream's rules require of the submitter (`CONTRIBUTING.md`, `AGENTS.md` of that commit):

- Pull requests are accepted only from a contributor a maintainer has approved with `lgtm`; issues and pull
  requests of others are closed automatically. Issues submitted Friday to Sunday are not guaranteed a review.
- The submitter must understand the change and be able to explain how it interacts with the rest.
- Before a pull request: `npm run check` and `./test.sh`, both passing. No edit of `CHANGELOG.md`.
- Commit messages `fix(coding-agent): ...`; text posted by an agent carries the AI-generated line the
  submitter's prompt specifies.
- Where code that looks intentional is removed, ask first: the commit messages say what the scratch manager
  guarantees, when it is still built, and why the result is the same when it is not.

Related upstream issue: #10515 reports the rebuild of the boundary context after every handler (closed by the
gate, not planned). Its proposal, to rebuild only when a handler returned other entries, is not what the
boundary change does, because handlers may edit the entries in place; the change makes the rebuild without
proposed entries cheaper.

Submitted on 2026-12-04 21:36 UTC: https://github.com/earendil-works/pi/pull/12837, branch
`fix/boundary-preview-and-leaf-path` of the approved account's fork, head bce15222b on `main` 41ceb4da7 (which
had not moved), with a description labelled as AI-generated. Before that, upstream's two required commands
were run in a clean Node 22 container modelled on its CI workflow (Debian 13, `fd` and `ripgrep`, the daemon's
toolchain; the source sent in as a tar stream): `npm run check` exits 0 on the branch; `./test.sh` gives the same
result on unmodified `main` and on the branch, every package passing except one case of
`test/suite/agent-session-mcp.test.ts`, which fails intermittently on `main` too (one of three runs of that
file alone). The figures of the description were measured again on separate builds of `main` and of the branch:
one `turn_end` with eight handlers 123 to 140 ms against 44 ms, a projection 6.5 to 7.5 ms against 1.3 to 1.6 ms,
`getBranch()` 2.0 to 2.2 ms against 0.15 to 0.17 ms. Two minutes after opening, the pull request was open,
upstream's CI run for it waited for a maintainer's approval, and upstream's gate workflow had failed to start,
as for every pull request that day. When a released pi contains the changes, the two local patches are dropped.

## 7. Evidence

On the development host, in the main checkout under `debug/20261204-1700-perf-campaign/pi-core-evidence/` (a
directory git ignores, so not in the repository; moved there from `/tmp` on 2026-12-05; the session it was
measured on is private and is not quoted anywhere): `INDEX.md` for the first task (profile summaries, counts,
the options that were rejected and why), `t2/evidence/`, `t3/evidence/` and `t4/evidence/` for the failure of each test without
its change or guard, `t4/review-*.txt` for the reviewer's scripts on the base and the final build, `t3/up-*.log`
and `t4/up-check.log` for upstream's checks. The raw CPU profiles and the builds they were taken from were not
kept; their summaries (`profile-*.txt`) were.

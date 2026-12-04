# What pi itself costs per model request on a long session: three changes, local and for upstream

Status: 2026-12-04. The three changes are local patches of `nix/pkg/pi-coding-agent` (commits 962a5ad24 and
fad262dff). Nothing has been sent upstream: no issue, no pull request, no comment. The owner decided (Q411)
that one pull request will be opened from an account upstream has approved; this file and the directory
beside it are what that submission needs. The same changes sit as three commits on a branch of a checkout of
upstream `main` (section 5).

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
(`bench-paths.mjs` of the evidence, section 6); the counts were taken inside real turns. The first grows with the
context after compaction (7 ms at 2,520 small messages, 114 to 124 ms at 30,000), the others with the branch
(a `turn_end` with eight handlers: 30 ms at 7,500 entries, 121 ms at 30,000, 344 ms at 60,000).

## 2. The three changes

Each is one local patch with its tests and one commit for upstream; none needs another.

**The copy of the `context` event** (`context-event-copy.patch`; `core/extensions/runner.ts`, new
`utils/clone-data.ts`). The copy exists so that a `context` handler may edit `event.messages` at any depth without
changing the agent's messages or the session entries they belong to (upstream commit ddf8bfceee; the
documentation says "deep copy ..., safe to modify"). That is kept:

- With no `context`, no `context_with_system` and no `before_provider_request` handler the list is returned as
  it is. No extension then receives the list or a provider payload built from it. `before_provider_request` is
  part of the condition because a payload can hold objects of the messages (the Anthropic payload holds a tool
  call's `arguments` object; a `pi-messages` backend is sent the context itself), and such a handler may edit
  the payload in place.
- Otherwise the list is copied by `cloneData()`. It returns what `structuredClone()` returns (values,
  prototypes, shared references, cycles) and copies plain objects and dense arrays itself, without serializing
  strings. Any other value (Date, Map, Set, typed array, class instance, null-prototype object, array with a
  hole or a named property, an own `__proto__` key, function, symbol) sends the whole list to
  `structuredClone()`, which copies or rejects it as before.
- Two inputs that `structuredClone()` rejects are copied instead: a Proxy of a plain object or array, and
  nesting deeper than its recursion limit (about 2,190 levels where measured).

**The boundary preview without drafts** (`boundary-preview-without-drafts.patch`; `core/agent-session.ts`). The
scratch manager exists so that the entries a handler proposes can be applied with the real `append*` methods and
their validation, and the resulting context shown to the next handler, without touching the session. Without
proposed entries it holds the session's own branch and leaf, so the session's projection is used. A session
without a header still fails with "Session header is missing". The preview is still built after every
handler, because a handler may edit `event.entries` and `event.context` in place; only the scratch manager is
left out.

**The root-to-leaf path** (`session-leaf-path.patch`; `core/session-manager.ts`). `SessionManager` keeps the
entries from the root to its current leaf. Entries appended to the leaf extend the kept path; any other move of
the leaf (`branch`, `resetLeaf`, `branchWithSummary`) walks the tree again; `newSession` and every rebuild of
the index (`setSessionFile`, `createBranchedSession`) drop it. `getBranch()` returns a copy of it and
`buildSessionProjection()` reads it; the exported `buildSessionProjection()` and `buildContextEntries()` walk
once instead of twice. The results are those of the walk because an entry and its parent do not change once
appended.

What is weaker than before, each under its condition:

- With no handler of the three events, the provider request and the cache warmer hold the agent's message
  objects instead of a snapshot, and so does a provider implementation that an extension registered. pi's own
  code after `emitContext()` (the two projections in `agent-session.ts`, `convertToLlm`, the stream function of
  `sdk.ts`, the cache warmer, the provider conversions found by a search for assignments) writes to none of
  them; the same holds already when no extension runner is bound and in `pi-agent-core` without
  `transformContext`.
- An extension that rewrites `parentId` of a live entry (never supported: entries are append-only) is no longer
  followed by `getBranch()` until the leaf leaves that path.

## 3. Measurements after the change

In-process, same session, same script (medians, three processes each; made on the build of the first form of
the diff, which differs from the patches in the two checks added afterwards: the handler condition and the
per-index test of arrays; on generated journals the committed build gives the same picture and the same
results as the base build):

| | pi 1.7.0 with the 22 earlier patches | with the three |
|---|---|---|
| `context` event, no handler | 139 to 176 ms | 0 |
| `context` event, four handlers that change nothing | 135 to 166 ms | 68 to 80 ms |
| `turn_end`, eight handlers, the fifth proposing one entry | 209 to 235 ms | 89 to 94 ms |
| `buildSessionProjection()` | 12.4 to 14.5 ms | 4.2 to 5.2 ms |
| `getBranch()` | 3.4 to 3.9 ms | 0.16 to 0.17 ms |

The harness (`debug/20261204-1520-perf-harness`: real pi in a terminal, a scripted provider that answers at once,
one turn of five tool rounds, six model requests; main-thread CPU of the turn; single runs on a host under
load, alternated):

| Extensions | pi 1.7.0 with the 22 earlier patches | with the three | Host load |
|---|---|---|---|
| every ponygirls extension (main at 1c4198e9a), the committed patches | 4,330, 4,120, 4,200 ms | 2,440, 2,190, 2,000 ms | 30 to 54 |
| the same, the build before the last correction of the array test | 4,200, 4,390, 4,550 ms | 2,260, 2,380, 2,700 ms | 31 to 44 |
| the same, the first build of the patches | 6,310, 6,760, 5,360 ms | 3,450, 2,330, 2,900 ms | 62 to 116 |
| none (first form of the diff) | 2,120, 1,810 ms | 430, 450 ms | 47 to 84 |

In one profiled turn of each build (first row's builds), the time in frames with no extension on the stack fell
from 3,659 ms to 1,970 ms, of 5,000 ms and 2,927 ms busy: `structuredClone()` in `emitContext()` 853 ms against
`cloneData()` 599 ms, `_buildBoundaryContext()` 1,810 ms against 741 ms, `getBranch()` 463 ms against 13 ms. A
profile slows small recursive functions more than others; the in-process figures are the better measure of the
copy. What is left with every extension: six copies of the message list (four `context` handlers are
registered), about a hundred projections of about 5 ms, and one scratch manager for each preview that carries a
proposed entry (24 per turn here).

## 4. How each change was verified

- Tests added by the patches, in pi's layout, run by the local check phase and by upstream's `./test.sh`:
  - `test/clone-data.test.ts` (80 cases): 26 inputs, each compared with `structuredClone()` of the same value
    in value, prototype, own keys, frozenness and aliasing, or in the error thrown; no object or array shared
    with the source; which inputs reach `structuredClone()`.
  - `test/extensions-runner-context-copy.test.ts` (6): the list itself with no handler; a handler's edits at
    every depth reach the request and not the agent's messages; each handler sees the previous one's result;
    a `before_provider_request` handler alone still gets a copy; a Date goes through `structuredClone()`; a
    function is rejected as before.
  - `test/suite/agent-session-boundary-preview.test.ts` (17): for seven sessions (plain, ending with a user
    message, a compaction, context edits, labels, a side branch the leaf is not on, empty) and both boundaries,
    no scratch manager is built and entries, messages and `canContinue` equal those of a preview that went
    through the scratch manager; a new list per call; the missing header; no scratch manager during a real
    turn whose handlers propose nothing.
  - `test/session-manager/leaf-path.test.ts` (20): after every `append*`, a failed append, `branch`,
    `resetLeaf`, `branchWithSummary`, `createBranchedSession`, `setSessionFile` and `newSession`, and at each
    of 600 steps of a generated journal with branches and navigation, `getBranch()` and
    `buildSessionProjection()` equal a walk over `getEntries()` and the exported function, a repeated call
    reads nothing, and the returned array is the caller's own.
- Each test fails on the source without its change for the reason it names; the four cases that hold on both
  (the `before_provider_request` copy, the `structuredClone()` fallback and rejection, the missing header)
  fail when the line they guard is removed.
- The local build: type check, build, and the check phase with 1,031 tests of `packages/coding-agent`
  (705 before), which now also runs eleven of upstream's test files for these paths.
- In one harness turn a prototype of the same logic compared 59 previews, 140 branch paths and 102 projections
  with the original code: all equal. On four generated journals the patched build and the base build give equal
  signatures for the handlers' copy, the projections, the previews and the branch.

## 5. For the submission upstream

The directory `20261204-1830-pi-upstream-session-cost/` holds the three changes as patches against upstream
`main` at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04), in order; they are independent. The same three
are commits on the branch `fix/session-cost-per-event` of a full checkout of that commit on the development
host (`/tmp/perf-pi-core/t2/up-main`), with a draft of the description in `/tmp/perf-pi-core/PR-DESCRIPTION.md`.
The changed lines are those of the local patches; only their surroundings differ.

What ran there:

- The branch: commits 97d16f7da (context copy), ad20137d4 (boundary preview), 58ac71237 (leaf path) on
  41ceb4da7. At each of the three commits `tsc --noEmit` passes and the test files of that commit and of the
  paths it touches pass (149, 46 and 164 cases).
- `npm run check` (node 22.23.5, the version of upstream's CI; also node 24.22.2 on the same lines before the
  last correction): exit 0, "Checked 2883 files ... No fixes applied", no error, warning or info, clean
  `git status` afterwards.
- `./test.sh` (node 22.23.5): exit 1, as on the unmodified commit 41ceb4da7 on the same host. `packages/chord`
  fails 8 cases in 2 files (`test/node/app/app.test.ts`, `test/examples/61-tutorial/tutorial.test.ts`) and
  `packages/env` reports "No test files found"; both are the same without the changes.
  `packages/coding-agent`: 382 files and 3,465 tests pass, 6 files and 53 tests skipped (378 and 3,342 pass
  without the changes: the four new files, 123 tests). The other packages pass: agent 96, ai 2,088 (896
  skipped), codemode 240, durable 2,122 and 555 and 42, evals 54, mcp 199, schema 8,744, telemetry 52, tui.
- With node 24.22.2 (the branch before the last correction, and the unmodified commit): exit 1 for both,
  with 12 or 13 failing cases in `packages/chord`, 2 in `packages/durable` and the same `packages/env`; in one run with
  node 22 two cases of `packages/ai` (`test/anthropic-oauth.test.ts`) failed on both and passed in the next.

So the rule "`./test.sh` must pass" is not met on this host for a reason that does not involve the changes;
the submitter needs a host where `main` passes.

What upstream's rules require of the submitter (`CONTRIBUTING.md`, `AGENTS.md` of that commit):

- Pull requests are accepted only from a contributor a maintainer has approved with `lgtm`; issues and pull
  requests of others are closed automatically. Issues submitted Friday to Sunday are not guaranteed a review.
- The submitter must understand the change and be able to explain how it interacts with the rest.
- Before a pull request: `npm run check` and `./test.sh`, both passing. No edit of `CHANGELOG.md`.
- Commit messages `fix(coding-agent): ...`; text posted by an agent carries the AI-generated line the
  submitter's prompt specifies.
- Where code that looks intentional is removed, ask first: the commit messages say what the copy and the
  scratch manager guaranteed and why that still holds.

Related upstream issues: #10515 reports the rebuild of the boundary context after every handler (closed by the
gate, not planned); its proposal, to rebuild only when a handler returned other entries, is not what these
changes do, because handlers may edit the entries in place. #10714 (a value `structuredClone()` cannot copy in a
custom message's details breaks every later request; closed by the gate) keeps its behaviour. #10956 (cache
warming and message identity) and #9824 (session entries are live objects) describe neighbouring behaviour that
is unchanged.

What remains for the person who submits:

- Fetch `main` again and rebase; rerun `npm run check` and `./test.sh` (section above for what fails on this
  host without the changes).
- Replace the commits' author (they carry a placeholder).
- Decide whether to keep three commits or squash, and whether to open an issue first.
- Rewrite the description in the form the account uses, with the AI-generated label.

## 6. Evidence

On the development host, under `/tmp/perf-pi-core` (not in the repository; the session it was measured on is
private and is not quoted anywhere): `INDEX.md` for the first task (profiles, counts, the options that were
rejected and why), `t2/evidence/` for the failure of each test without its change, `t2/harness-*.log` and
`t2/harness-profiles*.txt` for the harness, `t2/up-*.log` for upstream's checks.

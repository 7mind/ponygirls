# What pi itself costs per model request on a long session: three local patches, two changes for upstream

Status: 2026-12-04, after the review of the first form. Three local patches of `nix/pkg/pi-coding-agent`
(commits 962a5ad24, fad262dff, 66426a73f). Nothing has been sent upstream: no issue, no pull request, no
comment. The owner decided (Q411) that one pull request will be opened from an account upstream has approved.
It will offer two of the three changes, the two whose result is exactly the base's (section 5); the copy of the
`context` event stays a local patch, and the pull request names its cost and leaves it to the maintainers.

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

## 2. The three local patches

Each is one patch with its tests; none needs another, and each applies alone.

**The copy of the `context` event** (`context-event-copy.patch`; `core/extensions/runner.ts`, new
`utils/clone-data.ts`). `emitContext()` copies the message list at every event, as before, so that a `context`
handler may edit `event.messages` at any depth without changing the agent's messages or the session entries
they belong to (upstream commit ddf8bfceee; the documentation says "deep copy ..., safe to modify"). The copy
is made by `cloneData()` instead of `structuredClone()`. What it guarantees:

- For a value made of ordinary objects with data properties, dense arrays and primitives (what `JSON.parse`
  and object or array literals give), shared references and cycles included, the result is the one
  `structuredClone()` gives, made without serializing strings.
- Any object or array with another prototype, an array with a hole, a non-index property or a non-enumerable
  element, a `__proto__` key, a function or a symbol sends the whole input to `structuredClone()`, which copies
  or rejects it as before.

An object is taken for ordinary by its prototype alone. The differences from `structuredClone()` that follow,
each pinned by a test that asserts both behaviours:

| Input | `structuredClone()` | `cloneData()` |
|---|---|---|
| a Proxy of a plain object or array | throws `DataCloneError` | copies it |
| a revoked Proxy | throws `DataCloneError` | throws `TypeError` |
| an `arguments` object | throws `DataCloneError` | copies it as a plain object |
| a built-in whose prototype was set to `Object.prototype` (a Date, a Map, a typed array) | copies its internal data | copies its enumerable own properties |
| an accessor property beside a value that is not plain data | reads it once | reads it twice (once by the copy, once by `structuredClone()`) |
| a key that an accessor deletes while its object is being copied | leaves it out | copies it as `undefined` |
| nesting deeper than `structuredClone()`'s limit | throws `RangeError` | copies it |

A session read from its journal holds none of these. An exact test for "data properties only" needs a property
descriptor per property, which costs what the copy saves.

**The boundary preview without drafts** (`boundary-preview-without-drafts.patch`; `core/agent-session.ts`). The
scratch manager exists so that the entries a handler proposes can be applied with the real `append*` methods and
their validation, and the resulting context shown to the next handler, without touching the session. It is
left out only when no entry is proposed and the session's leaf id is `null` or the id of an indexed entry: the
scratch manager would then hold that leaf's branch and that leaf, so the session's projection is the same. In
every other case it is built as before: with proposed entries, and with a leaf id that is no indexed entry's (a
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
are append-only) is no longer followed by `getBranch()` until the leaf leaves that path.

## 3. Measurements

In-process, same session, same script (medians, three processes each), made on the first form of the patches.
The corrections add two comparisons per projection and none per copied node; these figures were not taken
again after them:

| | pi 1.7.0 with the 22 earlier patches | with the three |
|---|---|---|
| `context` event, with or without handlers | 135 to 176 ms | 68 to 80 ms |
| `turn_end`, eight handlers, the fifth proposing one entry | 209 to 235 ms | 89 to 94 ms |
| `buildSessionProjection()` | 12.4 to 14.5 ms | 4.2 to 5.2 ms |
| `getBranch()` | 3.4 to 3.9 ms | 0.16 to 0.17 ms |

The harness (`debug/20261204-1520-perf-harness`: real pi in a terminal, a scripted provider that answers at once,
one turn of five tool rounds, six model requests; main-thread CPU of the turn; single runs, alternated), on the
form before the review's corrections, with every ponygirls extension (four `context` handlers, so the removed
shortcut never ran): 4,330, 4,120, 4,200 ms without the three patches against 2,440, 2,190, 2,000 ms with
them, at a host load of 30 to 54. The coordinator measures the corrected build.

## 4. How the patches were verified

- Tests added by the patches, in pi's layout, run by the local check phase:
  - `test/clone-data.test.ts` (84 cases): 25 inputs inside the stated domain or sent to `structuredClone()`,
    each compared with `structuredClone()` of the same value in value, prototype, own keys, frozenness and
    aliasing, or in the error thrown; no object or array shared with the source; which inputs reach
    `structuredClone()`; and the seven differences of the table above.
  - `test/extensions-runner-context-copy.test.ts` (6): with no handler a new list that shares no object with
    the agent's messages, and a function in a tool result's details rejected with `DataCloneError`; a handler's
    edits at every depth reach the request and not the agent's messages; each handler sees the previous one's
    result; a Date goes through `structuredClone()`; a function is rejected with a handler too.
  - `test/suite/agent-session-boundary-preview.test.ts` (19): for seven sessions (plain, ending with a user
    message, a compaction, context edits, labels, a side branch the leaf is not on, empty) and both boundaries,
    no scratch manager is built and entries, messages and `canContinue` equal those of a preview that went
    through the scratch manager; a journal whose only message has an empty or a missing id is previewed
    through the scratch manager (no entry, no message, nothing to continue from); a new list per call; the
    missing header; no scratch manager during a real turn whose handlers propose nothing.
  - `test/session-manager/leaf-path.test.ts` (25): after every `append*`, a failed append, `branch`,
    `resetLeaf`, `branchWithSummary`, `createBranchedSession`, `setSessionFile` and `newSession`, and at each
    of 600 steps of a generated journal with branches and navigation, `getBranch()` and
    `buildSessionProjection()` equal a walk over `getEntries()` and the exported function, a repeated call
    reads nothing, and the returned array is the caller's own; an orphan's path is not kept and its parent,
    appended later, is found; the two malformed journals project one message with an empty branch; a file
    rewritten under the same ids and loaded again gives the new entries; an entry that gets the previous
    leaf's id after `newSession()` is a path of its own.
- Each guard has a test that fails without it, and each count test fails on the source without its patch.
- The local build: type check, build, and the check phase with 1,042 tests of `packages/coding-agent`
  (705 before the patches), which also runs eleven of upstream's test files for these paths.
- The reviewer's two scripts (six reproduced differences from the base on the built packages) print the
  base's lines on the corrected build, except the three lines that show stated differences of `cloneData()`.

## 5. For the submission upstream

Offered: the boundary preview and the root-to-leaf path, whose results are the base's for every input the
review and the tests reached. Not offered: the copy of the `context` event. The copy is upstream's documented
guarantee to handlers, `cloneData()` is not `structuredClone()` outside its stated domain, and what to accept
there is the maintainers' decision; the description names the cost as measured (139 to 176 ms per request on
the session of section 1) and proposes no code.

The directory `20261204-1830-pi-upstream-session-cost/` holds the two changes as patches against upstream
`main` at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04, unchanged at the last fetch), with the message
of each commit. They are the commits of the branch `fix/boundary-preview-and-leaf-path` in a full checkout on
the development host (`/tmp/perf-pi-core/t2/up-main`): 590bdce5f (boundary preview) and 38a436ebb (leaf
path), authored and committed as the account that will open the pull request. Each passes its tests and
`tsc --noEmit` without the other. The source lines are those of the local patches; the boundary test carries
one more comment, the reference to #10515. A draft of the description is in
`/tmp/perf-pi-core/PR-DESCRIPTION.md`. An earlier branch there, `fix/session-cost-per-event`, holds the first
form with three commits and is not to be submitted.

What ran there with node 22.23.5, the version of upstream's CI:

- At each commit: `tsc --noEmit` passes; the new test file and its neighbours pass (the boundary commit alone:
  `agent-session-boundary-preview`, `agent-session-boundaries`, `extensions-runner`, 105 cases; the leaf commit
  alone on `main`: `test/session-manager/`, `session-context-edit`, `agent-session-boundaries`, 198 cases; the
  tip: 217 cases in those twelve files).
- `npm run check` on the tip: exit 0, "Checked 2880 files in 3s. No fixes applied.", no error, warning or info,
  clean `git status` afterwards.
- `./test.sh` on the tip and, at the same time on the same host, on the unmodified commit: exit 1 for both,
  with the same failing cases: 8 of `packages/chord` (7 in `test/node/app/app.test.ts`, 1 in
  `test/examples/61-tutorial/tutorial.test.ts`) and "No test files found" in `packages/env`.
  `packages/coding-agent`: 380 files and 3,386 tests pass on the tip (378 and 3,342 without the changes: the
  two new files, 44 tests), 6 files and 53 tests skipped on both. The other packages pass on both.
- The builds for these runs used the model data fetched earlier the same day (`build:offline` for
  `packages/ai`): the catalog fetch of `npm run build` failed once on a truncated response.
- In-process on the built packages, a generated session of 30,000 entries on one branch with 2,520 messages
  in context, one `turn_end` with eight handlers of which the fifth proposes one entry (medians of nine turns,
  three processes each): 138 to 163 ms on the unmodified commit, 104 to 113 ms with the boundary commit alone,
  79 to 88 ms with the leaf commit alone, 46 to 66 ms with both; `buildSessionProjection()` 7.5 to 9.2 ms
  against 1.5 to 1.8 ms; `getBranch()` 2.4 ms against 0.15 to 0.17 ms. The results (projection, previews,
  branch) are equal on all four builds.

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

What remains for the person who submits: fetch `main` again and rebase; rerun `npm run check` and `./test.sh`
on a host where `main` passes; push the branch from the approved account and open the pull request with the
description, labelled as AI-generated.

## 6. Evidence

On the development host, under `/tmp/perf-pi-core` (not in the repository; the session it was measured on is
private and is not quoted anywhere): `INDEX.md` for the first task (profiles, counts, the options that were
rejected and why), `t2/evidence/` and `t3/evidence/` for the failure of each test without its change or guard,
`t3/review-*.txt` for the reviewer's scripts before and after, `t3/up-*.log` for upstream's checks.

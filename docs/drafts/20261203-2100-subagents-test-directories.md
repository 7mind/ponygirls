# The tests of ponygirls-subagents remove the directories they make

Status: 2026-12-03, in work. A small correction of test fixtures, made under the owner's rule of the
same day for small defects of the tooling found next to the work (they are fixed as small reviewed
units without a question when the fix changes no default, no setting's value and no interface he
uses, and each is reported).

## 1. What was measured

A whole run of the extension's suite (`node --test tests/*.test.ts`: 74 test files, 927 tests, all
passing) with a temporary directory of its own leaves 173 directories in it, 126 of them not empty,
2.6 MB together:

| left | name begins with | made by |
|---|---|---|
| 122 | `subagents-ctl-` | `mkSup` in `tests/ctl-worker.ts`, when the caller names no directory |
| 46 | `subagents-governor-` | `tests/fake-worker.ts`, once per test process that imports it |
| 5 | `subagents-late-fault-`, `subagents-rec-`, `subagents-u1-`, `subagents-use-replay-`, `subagents-use-fault-` | one test each |

The flake check runs in a build sandbox, where this does not show. A run outside it, as writers and
coordinators make all day, leaves them in the shared temporary directory: on the day of the
measurement that directory held 388 such directories of several sessions, 348 of them from that day.
The suite has 282 calls of `mkdtempSync` in 56 files; seven of them make the directories of the
table, the others' directories do not remain.

## 2. The rule

A directory that a test or a test fixture of this extension makes in the temporary directory is
gone when its test process has ended, whether the tests passed or failed.

- One helper owns it: `tests/test-dirs.ts` exports `testDir(prefix)`, which makes a directory in
  the temporary directory (`mkdtempSync(join(tmpdir(), prefix))`), remembers it, and returns its
  path. One handler for the process's exit removes every remembered directory with what it holds.
  A removal that fails is reported on the standard error stream with the path and the reason, and
  changes neither the other removals nor the exit status.
- The two fixtures and the five tests of the table make their directories through it. Nothing else
  changes in them: same prefixes, same paths handed to the same callers. A caller that names a
  directory to `mkSup` keeps owning it, as before.
- A test that removes its directory itself goes on doing so; removing a directory that is already
  gone is not a fault.

**Placement.** The fixture that makes a directory is the one place that knows it was made, and a
test process's exit is the one moment at which no test still uses it. Rejected: a removal at each
use (237 uses of `mkSup` in 30 test files, each with its own notion of when it is done); a runner that
gives every run a temporary directory and removes it (it covers only runs through that runner).

**Not changed.** The other 275 calls of `mkdtempSync` in the tests, whose directories do not remain.
Production code. What any test asserts.

## 3. Acceptance

No test is added: a test whose subject is test tooling is not wanted in this repository. The
acceptance is a measurement outside the suite: the whole suite with a temporary directory and a
home of its own. Before the change it leaves 173 directories; after it nothing, with the same 927
tests passing, none skipped, and no process left.

## 4. Results

(filled in after the unit)

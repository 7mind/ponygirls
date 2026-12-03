# The tests of ponygirls-subagents remove the directories they make

Status: 2026-12-03, implemented (results in 4). A small correction of test fixtures, made under the owner's rule of the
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

**Limits, measured after the unit (see 4; Node 24.22).** The handler runs when the process emits its
exit event. It does after tests that pass or fail, after an error thrown inside a test, after an
error in a timer outside any test, and after an error at the top level of a file that registers no
test. It does not when the process is ended by a signal (SIGTERM, SIGINT and SIGKILL were run), and
not after an error thrown at the top level of a file that has registered tests: that process ends
without the exit event, with status 1 under the test runner and 7 under a plain `node <file>`. Why
was not read in Node's source. In these cases the directories stay, as before the unit.

**Not changed.** The other 275 calls of `mkdtempSync` in the tests, whose directories do not remain.
Production code. What any test asserts.

## 3. Acceptance

No test is added: a test whose subject is test tooling is not wanted in this repository. The
acceptance is a measurement outside the suite: the whole suite with a temporary directory and a
home of its own. Before the change it leaves 173 directories; after it nothing, with the same 927
tests passing, none skipped, and no process left.

## 4. Results (2026-12-03)

Commit `4130852ab`: the helper `tests/test-dirs.ts` (27 lines) and the seven places, each at its one
line with the imports it made unused; approved by its review gate in one round with no finding.

- **The measurement.** Before (the writer's run and the coordinator's, on the unchanged tree): 927
  tests pass, 173 directories left, of the prefixes of the table in 1. After, at `4130852ab`, three
  runs by the coordinator (and three more that the writer reports): each time 927 tests pass, none
  skipped, nothing left in the temporary directory or the home, no process left, no line of a
  failed removal.
- **Other ways a test process ends**, on a copy of `4130852ab` with planted changes: with one
  failing assertion, nothing is left; with an error thrown inside a test, nothing; with an error in
  a timer outside any test, nothing; with an error at the top level of a file that registers no
  test, nothing. With an error at the top level of a file that has registered tests, the two
  directories made before it stay: the process ends without its exit event (status 7 under a plain
  `node <file>`). The reviewer had read that an uncaught error emits the event, and the coordinator
  had expected it (his probe printed "expected: nothing left" before that run); for this one form
  it does not. A process that sends itself SIGTERM, SIGINT or SIGKILL after the helper made a
  directory, run after the merge: no exit event, the directory stays. Section 2 states both limits,
  and the helper's header comment names them since the commit that added this sentence.
- **A removal that fails** (a directory holding a file inside a directory that is not writable): one
  line on the standard error stream, read through a pipe, with the path and `EACCES`; the two other
  directories of the process are removed; the exit status stays 0.
- **The suite.** The extension's flake check at `4130852ab`: 927 tests pass, none fails, none is
  skipped, as at the base.
- **Flake.** At `4130852ab` against the check derivations verified for the previous unit (equal at
  this unit's base by a sample of 12): 135 checks evaluate; the 21 whose derivation differs build;
  `nix flake check --no-build` passes; all 75 members of `verify-all` are in the store.
- **The other flake** that copies and patches this tree, with its input overridden to `4130852ab`
  (nothing written to it): its check of the patched copy passes (20 and 10 tests).

Not done: the directories already in the shared temporary directory were left where they are (they
belong to several sessions). Nothing in the suite holds the property from now on; the measurement
is a script in the coordinator's notes.

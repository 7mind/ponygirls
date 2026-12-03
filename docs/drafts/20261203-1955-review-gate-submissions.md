# The review gate of ponygirls-subagents: what a reviewer's submission may carry, and what the gate keeps of it

Status: 2026-12-03. Section 2 (unit G) implemented, results in 4.1; section 3 (unit R) decided by the
owner, its contract is written here before that unit starts.

## 1. What happened and what was read

A reviewer of a gated task submitted its verdict as `decision: "approve"` with `blockers: []` and four
advisories (2026-12-03 18:36 UTC). The gate answered `GATE_PROTOCOL_ERROR: approve must not carry
blockers`, recorded the review as failed and ended the task as `gate_error`. A reviewer has one
submission per review, so it could not correct the form. The review was complete; its verdict was read
from the reviewer's session file. In the gate's journal of that session it is the one
`gate.review_failed` beside 11 recorded decisions.

Read in `src/gate.ts`, `validateGateDecision`:

- for an approval the presence of the key `blockers` is refused, whatever the list holds; the tool's
  schema (`src/tools.ts`) declares `blockers` as an optional array for every verdict;
- no other optional field is refused when it is empty or beside the point: an approval's `reason` and
  `missingPrerequisites`, a revision's, and a blocked verdict's `blockers` and `advisories` are accepted
  and not kept;
- what is kept: for an approval the advisories; for a revision the blockers and the advisories; for a
  blocked verdict the reason and the missing prerequisites.

Reproduced on the unchanged code before any change, at the function that refused it: the submission as
sent (approve, an empty list of blockers, one advisory, an answer text) is refused with that message;
the same submission without the key is accepted, and its stored form has no `reason`.

What is dropped, counted in the session of the failure: all 11 approvals and revisions carried an
answer text (`reason`) of 2,559 to 8,163 characters, with the answers to the rubric's questions and the
statement of what was read, sampled, not looked at and not verifiable by reading; the one blocked
verdict carried four advisories. None of it reached the coordinator through the reviews view.

## 2. Unit G: an approval with an empty list of blockers is an approval (owner's decision, Q366)

**The rule.** For `decision: "approve"`:

- `blockers` absent, or an empty array: accepted. The recorded verdict is the approval with its
  advisories, the same as for the submission without the key; it has no `blockers` key.
- `blockers` a non-empty array: refused with `approve must not carry blockers`, as before.
- `blockers` anything else (null, a string, a number, an object): refused with the same message.

Nothing else in the function changes: the other refusals, what a revision and a blocked verdict
require, and that the advisories of an approval are checked as before.

**Placement.** `validateGateDecision` says what a valid submission is, and it is the one place that
refused this one; the change is there. Rejected: dropping an empty list where the tool call enters the
supervisor. Two places would then define the protocol, and the function, which its own tests call
directly, would go on refusing a form the gate accepts.

**Not changed.**

- The texts a reviewer model reads: the description and schema of `submit_gate_decision`
  (`src/tools.ts`) and the instruction the gate gives a reviewer (`src/gate.ts`: "approve (advisories
  only); revise (at least one blocker); blocked (reason + missingPrerequisites)"). They still say what
  a reviewer should send. The tool definitions of this extension were measured against shorter ones
  on the same day; a change of such a text needs runs of its own.
- One submission per review: a refused submission still ends the review. The owner chose this fix and
  not a second submission.

**Tests.** Written first and seen to fail on the unchanged `src/gate.ts` for their reason:

- at the function: an approval with `blockers: []` and advisories is accepted, and its recorded verdict
  deep-equals that of the same submission without the key; an approval whose `blockers` is null, a
  string, a number or an object is refused with the message; the existing assertion that an approval
  with a non-empty list is refused stays as it is;
- through the supervisor with the fake reviewer, which is the path of the failure: a reviewer that
  approves with `blockers: []` and one advisory ends the task `passed`, and the reviews view shows the
  approval with that advisory; a reviewer that approves with a non-empty list ends it `gate_error`
  with the message in the reviews view.

**Verification by the coordinator after the review.** A list of single mutations fixed before the
code (one per sentence of the rule, and a named control); every flake check whose derivation changes;
the other flake's check of its patched copy of this tree.

## 3. Unit R: the gate keeps the answer text and a blocked verdict's advisories (owner's decision, Q368)

Decided: the gate records and shows the answer text of every verdict and the advisories of a blocked
verdict. The contract is written into this section before the unit starts, after unit G has landed.

## 4. Results

### 4.1 Unit G (2026-12-03)

Commits: `8dd0911c4` (the change: two lines in the approval branch of `validateGateDecision`, four
tests, one sentence in the README), approved by its review gate in one round with no blocking finding
and one recorded one; `dedecf818` (two more refused forms in the test table, the recorded finding,
added by the coordinator after the review).

- **Before the change.** The submission as sent on the day, given to the unchanged function: refused
  with `approve must not carry blockers`; without the key: accepted. The writer's new tests of the
  accepted empty list, run on the unchanged `src/gate.ts`: both fail for their reason (the function's
  refusal; the task ends `gate_error` where `passed` is expected), the tests of the refusals pass
  there.
- **The suite.** The extension's flake check at `dedecf818`: 913 tests pass, none fails, none is
  skipped (909 at the base; the four new ones are of `8dd0911c4`, the two rows of `dedecf818` are in
  one of them).
- **Single mutations**, list fixed before the code (one per sentence of the rule) and its patterns
  filled in from the candidate's source before its tests were read: 4 of 4 killed and the named
  control killed, on `8dd0911c4` and again on `dedecf818`. The first entry puts the code of the base
  back; the two tests of the accepted empty list fail under it.
- **The recorded finding.** A check of the list's entries placed before the refusal changes the
  message for a list whose entry is not a finding. On `8dd0911c4` no test notices that change; on
  `dedecf818` the new row does.
- **Every submission of the day, replayed.** The 13 reviewer submissions of the session of section 1
  (the arguments as the reviewers sent them, from their session files; each candidate's files and
  checks from the gate's journal) through the function. At the base: 12 accepted, each recorded
  verdict equal to the journal's record of the day, and the one of 18:36 UTC refused with the day's
  message. At `dedecf818`: 13 accepted, the 12 as before, the one of 18:36 recorded as an approval
  with its four advisories.
- **Repeated runs.** The two test files 12 times at `dedecf818`: 12 times 18 tests pass, none fails,
  none is skipped.
- **Flake.** At `dedecf818` against `main` `15da60641`: 135 checks evaluate; the 21 whose derivation
  differs build; `nix flake check --no-build` passes; all 75 members of `verify-all` are in the store.
- **The other flake** that copies and patches this tree, with its input overridden to `dedecf818`
  (nothing written to it): its check of the patched copy passes (20 and 10 tests).

Not shown by any of this: a reviewer model's own submission through an installed gate with the
change. The gate that runs reviews is the installed one; it changes when the flake is published,
the consumer's lock is updated and the sessions are restarted. The path from the tool call to the
function is the same for every form of the list (read: the supervisor hands the arguments to
`submitDecision` unchanged; the refusal of the day shows that an empty list arrives as one).

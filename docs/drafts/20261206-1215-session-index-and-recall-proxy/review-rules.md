# Rules for the reviewers of this campaign's units

A reviewer's own instructions name the unit, its brief, its base commit and the reviewer's part. These rules are
the part that is the same for every unit. Where a reviewer's own instructions say otherwise, they win.

## What to report

Focus on actionable defects and concrete risks to correctness, security, reliability, or explicit requirements.
Do not report style preferences, cosmetic nits, optional refactors, or speculative concerns without a concrete
failure scenario grounded in the candidate or requirements. Small defects still count; a small diff or low
severity is not a reason to omit a real defect. For each finding, explain the trigger and consequence. If there
are no substantive findings, say so; do not invent work or request changes solely for nits.

## What blocks

A finding blocks only with a reproduction: the state to start from, the steps or calls, what is observed, and
what the brief or the proposal requires instead. It must show that the change breaks something that works on
the unit's base, gives a wrong result on a supported input, violates a requirement that the brief states, or
exposes credentials or data. Everything else is an advisory and does not block.

- The unit's own callers, the dependencies passed into it and other processes of the same user are trusted to
  keep to their contracts. A finding that needs trusted code to break its own contract is an advisory.
- Bytes from a remote service, files written by another version, and files of the owner that the unit reads
  (session files, settings) are not trusted: they are supported inputs in whatever form they can really take.
  A settings file is a regular file, a link to one, or absent, with whatever bytes: a path of another kind (a
  pipe, a device, a directory) and a file too large to be a settings file are not supported inputs, and a
  session that waits on one is no finding.
- A place that the author's report lists as left open by the brief, with what was chosen, is not a defect
  unless the choice breaks a stated requirement.
- Tests: say whether a test would fail if the code it guards were removed. A test made to pass by a forced
  exit, a skip, a removed case, a retry or a lengthened timeout is a finding (the repository's rule forbids it).

## Decided by the owner: not a finding

On 6 December 2026 the owner removed the rule that kept "guarded" tool results (a Blabber search, an answer
that carries one) out of other stores, in these words: "I guess we should drop all these fucking guards.
Bullshit." That a text of a Blabber result, or any text a tool might withhold from a model later, stands in an
answer of `recall`, in the context archive, in the session index or in Chronicle is therefore not a finding
and is not reported. Briefs and READMEs written before that day may still name the rule: they are history.

## Rounds

At most two. In the second round, check your own findings and the diff of the corrections only. A new blocker
in the second round needs a reproduction in the corrected lines, or a sentence on why it could not be seen
before. Corrections subtract: require a repair of the defect or the removal of the claim, not a new mechanism.

## Evidence references

In `evidenceRefs` cite `candidate-N:answer`, the output of a check (for example `unit-diff:output`), or
`candidate-N:<path>` only for a path that the unit's diff from its base changes. For any other file, name the
file and the line in the text of the finding and cite `unit-diff:output`. A reference to anything else makes
the whole review fail.

## How to end

End with what you read in full, what you sampled, what you did not look at, and what reading alone could not
verify.

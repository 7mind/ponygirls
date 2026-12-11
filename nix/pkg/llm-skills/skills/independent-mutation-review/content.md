# Independent mutation review

A mutation is one deliberate change that removes one required behaviour. It is
killed when a test fails and survives when all pass. The run answers one
question: would the tests notice if a stated requirement stopped holding?
Nothing here grants authority.

A mutation breaks a rule. A changed wording, default or other value that the
code merely states removes no behaviour and is never an entry: a test that
would kill it only repeats the value.

## 1. When, and when not

All of these hold: one change; production-facing; no human will read it line
by line; its test target runs in seconds; a specification states what the code
must do and refuse.

Not for test tooling, a change a human reviews afterwards, slow, networked or
device-bound suites, or ordering and timing properties (one textual change
does not isolate them). Never the default review of every unit of a campaign:
[one campaign] reviewers told to find untested requirements and further
defects of their own choice did not converge.

## 2. Fix the list before the run

1. Write it from the specification, not from the tests: one entry
   per stated requirement, refusing sentences first ("refuse", "send nothing",
   "report not complete"). An entry: file, pattern, replacement, the narrowest
   test target.
2. The list is written by the requester or an independent agent, never taken
   from the author: an author's "all killed" is true of the author's list
   only.
3. State its size and save it before the first run. Nothing is added during a
   run; there are no "further mutations of your own choice".
4. Each mutant must still build: disable a check in place (for example
   `if false && <condition>`) and keep the condition in the text; a deleted
   check can leave a variable unused, and a mutant that does not build tests
   nothing.
5. Add one positive control: a mutation that an existing test must kill. If it
   survives, the instrument is broken and no verdict of the run counts.

A reviewer that cannot run anything names its entries "by reading" (file, old
text, new text, tests); the requester runs them on an export of the reviewed
commit.

## 3. The run

1. Dry pass: every pattern matches exactly once. No match would report a false
   "survived".
2. All targets pass once on the unchanged tree with the result cache off.
3. The verdict is the build tool's exit status. Tests failed with a named
   failing test: killed. Success: survived. Anything else (no build, tool
   error, a failure without a test name, which is a timeout or a crash):
   inconclusive; rewrite the entry.
4. Lint and static-analysis validation are off for these runs only (they may
   reject a mutant's form).
5. Restore each file in a `finally`. Pass: a hash manifest of the touched
   directories is equal before and after. Other readers of the tree get a
   snapshot copy meanwhile.
6. Two runs, no more: one after the full review pass, and one after the
   corrections, of the entries that touch the corrections' diff and of entries
   for requirements the corrections added.

## 4. Reading a survivor

Is there an input that only this check refuses?

- No: the mutant is equivalent. Name the check that refuses the same inputs.
- Yes, and no test uses such an input: a test is missing.
- Yes, and a test for it exists and still passes. Three causes were seen, and
  there are others: (1) another
  check produced the expected refusal, because the test's input is wrong in
  more than one way or two clauses share one message; (2) state cached between
  calls inside the test, so its edit is never read; (3) an injected fault was
  consumed by an earlier call of the same dependency. Repair: the unedited or
  unfaulted variant goes through the same path and is accepted; count the
  calls and assert that the fault fired at the intended one; rerun the mutant.

A new test fails under the mutation for the stated reason, in seconds, and
passes on the original code.

## 5. What a survivor counts as

A missing test, not a defect: say "the code is correct at the commit" when
that is so. Under the review bar of the operating manual it blocks only where
a stated requirement demands that test, or where the reviewer reproduces a
wrong result. Otherwise it is recorded with its class. A defect that a new
test exposes is a separate finding under the same bar.

The report: who wrote the list and its size; killed, survived, inconclusive;
the class of each survivor; the control's result; and that the list is a
sample of the stated requirements, not coverage.

## Boundaries

- The recipe rests on one task with one build tool.

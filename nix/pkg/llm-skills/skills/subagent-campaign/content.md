# Subagent campaign

A campaign: one agent (the coordinator) directs many subagents over hours or
days on one body of work that lands on one line. Marks such as [one case],
[one session] or [one campaign] say how little a rule rests on; an unmarked
rule is not thereby proven. Nothing here grants authority.

## 0. Already in force, not repeated here

- The operating manual's "Reviewer defaults": bar, rounds, exit, "corrections
  subtract", depth, "you apply the bar". Below, "the bar" and "the exit" are
  those.
- "Name the limit"; "Decide, ask, or pre-agree"; rule provenance.

## 1. The campaign brief, before work fans out

One file; every unit brief cites it. It settles:

1. **Prior art.** Search the installed skills and, where a memory service
   holds skill drafts, the drafts for this kind of work. A draft is in force
   for nobody: quote what you adopt from one into the brief.
2. **Per unit:** purpose, supported inputs, cost of an error
   (production-facing and unread by a human; reviewed by a human afterwards;
   test tooling). Depth and rubric follow this class. Check: every unit has
   all three. [one campaign]
3. **Route to landing**, before the second unit starts: who approves, who
   merges, how they are told, the date after which you ask. [one campaign]
4. **Rules table:** each process rule with its source: the owner's words
   quoted, a repository path, or "convention". Check: no row says "owner"
   without a quotation. [one campaign]
5. **Branches agreed beforehand:** the exit per class; whether a failed check
   may be rerun (owners differ); whether dependents are exposed stacked.

A unit brief is a file at an absolute path; `test -s` it before spawning:

- base commit; acceptance commands with expected counts; owned paths; paths it
  must not edit (shared registration and build files stay yours; the unit
  lists "requests to the coordinator");
- the contract it offers others, and facts measured elsewhere with their
  source ("use it; do not measure again");
- "List every place where the contract or design leaves behaviour open, with
  the options; do not choose silently." Your answer goes into the contract
  itself, in place, not into a side file of rulings; [one session]
- "Do not read or print process environments or credential files; if a step
  seems to need one, stop and ask"; [one case]
- a commit per finished part;
- the report: at most N words, commits, each place the brief did not fit,
  evidence files by path.

In this harness a child sees only its task message: no instruction file
(`AGENTS.md`), nothing of your system prompt or conversation, no skills or
context files unless you pass them, and no extensions, so by default no
inbox (its question comes to you). Name the tool sets the child needs in its
brief and in `spawn_agent` `tools`; by default it gets no delegated tools.
Writers with shell access have `bg_task` for long commands. The rules of your
instructions that bind a unit's work stand in its brief or the campaign brief it
cites, each quoted with its source. A host-isolated child runs with your
environment. A worktree writer starts from the committed base, and its changes
stay in its worktree. Its result is cut at 8,000 characters unless you set
`result_limit`.

## 2. Review mechanics beyond the protocol

In this harness:

- Managed reviewers (`gate`, `review`) read only by default. For a Git writer
  with shell authority, set `run: true` beside a reviewer's model for bash and
  edits in a disposable checkout per round (one 314k-file measurement with LFS
  filters: about half a minute and several GB; filters are disabled here).
  Ask a host writer to commit: dirty or unknown candidates and failed or timed-out
  checkouts fall back to read-only review. Host shells are not confined; forbid
  touching the original and do not rely on stopping detached processes.
- Gate reviewer `retain:true` continues one conversation to check corrections,
  not for independent review (omit it or use `retry_review` for that). Restore
  adds only the accepted tool result missing when the worker stopped. Expect
  fresh review after interruption, unavailable history, model/thinking change,
  unknown or over-half context, oversized recheck or missing restored verdict.
  After the cache window the context is cached again at full price. A blocker
  can name its previous id in `returns`; a second consecutive return stops
  repairs with `review_limit_reached`.
- A gate passes only when every reviewer approves, and a "revise" with rounds
  left starts the writer's repair without passing you. To apply the bar
  yourself use `review` (advisory, no repair); in a gate the bar must be in
  the rubric.
- Gate checks default to 120 s; set `timeoutMs` up to the policy ceiling
  (600 s if absent, two hours by default under Home Manager). Reviewers get
  the first 4,000 characters of the answer and ordinary check output. A longer
  timeout or `digest` keeps a bounded log readable by host reviewers only;
  sandboxed reviewers get the digest or tail. Run over-ceiling suites yourself (§7).
- An approval that carries blockers ends the run as `gate_error`: put the
  verdict form first in the rubric; `manage_gate retry_review` re-reviews the
  frozen candidate.
- A gate's rounds default to 3 candidates. Bypass and a higher ceiling are the
  root policy's to allow.

Checks, before spawning:

- Run each check command on the base in a detached worktree. Pass: it runs
  here, names existing targets, and gives the expected result (green, or red
  for the reason the unit fixes).
- Show that it can fail: plant one violation through the exact command, see it
  reported, restore, compare the hash. [one session]
- The verdict is the checked command's exit status and the tool's overall
  result line, never per-test lines or a pipeline's last command.

What reviewers get, as files:

- The unit's own diff. After a unit merged the line in:
  `git diff $(git merge-base <line> <head>) <head>`, made before the head
  joins the line. [one case]
- After a stacked branch (reviewed at H1, now H2) merged a newer parent P2:
  `git diff $(git merge-tree --write-tree H1 P2) H2`; the merge-tree must be
  clean. [one case]
- `git diff -U1 <base> -- <existing test files> | grep '^-'`; the rubric asks
  which requirement each removed or changed assertion answers.
- "Decided, not a finding": owner decisions, stated limits, parts read
  elsewhere. [one case]
- The closing form: "read in full / sampled / not looked at; not verified". A
  claim about a toolchain or third-party program names the one command that
  settles it; run it before ordering a fix.

What a pass means:

- The reviewer found no conflict with the specification among the rubric's
  questions.
- If you wrote the specification and the unit carries a safety property or
  edits a landed part, read its non-test code against it yourself; otherwise
  do not (§6). [one session]
- A repair round's changes go into the specification file as a binding
  section. Pass: the production delta from the approved round (keep a copy)
  equals them.

A second instance of a family already fixed once: stop instance fixes. Ask
first whether what the findings attack can be removed, then whether the bad
case can be made impossible by construction. New findings in lines the last
correction changed, closed by tightening: finish. In what it added, or in
input cases nobody had listed: take the exit.

An exit to agree beforehand, only for text whose wording is the fix: in the
last check ask per finding for the exact replacement text and its place. The
author applies it without rewording; you search the result for every
replacement and mark the text "applied verbatim; not re-reviewed". Changed
code needs the reviewer's check. [one unit, twice]

Carrying out an exit:

- **Narrow:** name the failure that motivated the unit as observed; keep only
  what answers it, rebuilt from the pre-unit base, with no remnants; the rest
  becomes a required-items file for a later unit. No observed failure: hand
  the design back. [one session]
- **Back to the base:** the module returns to the base's bytes (compare object
  hashes); tests pin what the unchanged code does for the new inputs; the
  abandoned part's tests and text go. [one case]
- **Relocate** a change that sits in a shared module because "the consumer
  cannot do it": read that module's contract, run a bounded trial at the
  consumer, and put both diffs' sizes to the owner. [two cases]
- Each time: the weaker guarantee, one sentence with its numbers, goes into
  the specification, the known limits and the acceptance rules before any
  counted run.

## 3. Review of the assembled whole

Before units reviewed one by one are exposed as one change that crosses
components or edits code that runs today. Not for a small self-contained
change.

1. **Freeze.** Export outside the worktrees: the final tree of the touched
   areas, base versions of modified files, one diff of the modified non-test
   files.
2. **Coverage map.** Per touched area, which unit review read it; an unread
   area (tools, examples, deployment files) gets a reader. Keep a ledger of
   every repair made after a unit's last reading; readers read it first.
   [one case]
3. **One reader per concern**, same materials, in parallel: existing behaviour
   with the feature off; one item followed from producer to last consumer
   (fields written against fields compared, units, lifetimes); operator texts
   against the code; unread areas. One large unstaged change: two readers,
   "what is stored and counted" and "who may do what and when". [hypothesis]
4. **Task:** the change in ten lines, what is out of scope, the decided list,
   numbered questions.
5. Read the cited lines before ordering a fix. One fix round; the same readers
   check the fix diff. A repair is a new code state: a verification already
   running does not count.
6. **Residue** in the result: concerns nobody was given, areas sampled, what
   only a run would prove.

## 4. Mutation pass

Not part of a unit's default review. Read `independent-mutation-review` first,
and use it only for a unit that §1 classes as production-facing and unread by
a human and whose tests run in seconds; never for test tooling. A surviving
mutation is a missing test: recorded, and blocking only where the bar says so.
[one campaign: a rubric that made every untested requirement blocking did not
converge]

## 5. Flow measures

Compute by script at every status report. [one campaign]

- Time from the start to the first unit exposed to external review.
- Finished units not yet exposed, and the age of the oldest.
- Children running against capacity.
- Full passes failed of full passes run, per class. A class where none passes:
  question its rubric before the next pass.
- Questions to the owner: count by kind, median and longest answer time.
- Rubric size; the number of rules, conventions apart.
- Your context size; the share of your turns that only wrote files.

## 6. The coordinator's economy

[one campaign] About half of the coordinator's model time went to turns that
only wrote briefs, descriptions, the log and the ledger; every request ran at
the highest thinking level; the median context was about two thirds of the
window, requests slowed as it grew and stalled near the compaction threshold;
the rubric grew ninefold by appending.

For a gated unit whose pass needs no decision, spawn with `notify="failure"`:
`passed` and `succeeded` wait for the next notice or an idle tree; other ends
wake you immediately. Keep `outcome` (the default) when every end needs a turn.
With `none` even the last end stays silent: join it with `wait_agent`.
`send_message` in task mode can override the setting for one run. Questions
still arrive immediately.

For a non-sandboxed Git writer with `scope`, `gate.enforceScope: {}` fails a
check on changes outside those paths since the writer's base (`{ref}` uses
the merge base with that ref) without restricting writes.

For a routine handover, `gate.onPassed` can name a command to run once on
an unchanged, clean Git commit after approval and rechecks. It is off unless
`gateOnPassedAllowed` enables it; then it runs without a governing turn.
Get the repository owner's explicit permission before using it to push or
open a review request. A failed or uncertain command leaves the pass intact,
wakes you even with `notify="none"` and is never retried automatically.
Check `read_agent` status or reviews before requesting another run.

- Clerical output is scripted or delegated: briefs from a template, status
  from the harness's records, descriptions and evidence tables by a child that
  returns a path. Yours: decisions and classification against the bar.
- In this harness children inherit your model and thinking level; where the
  policy allows explicit models, a settled clerical child takes its next task
  at a lower level.
- Keep material out of your context: results of at most N words plus paths; a
  child or a script reads diffs and logs.
- Read the units' state with `list_agents(view="units")` and their history
  with `list_agents(view="history")`, continuing from the returned cursor.
  Do not type a status table or a ledger. Compact or hand over when a wave
  has settled, before the harness forces it.
- A rubric is one file under a cap set in the brief. A ruling edits it in
  place. At each wave remove rules that decided no finding.
- A description is one page linking its evidence; an unsupported sentence is
  removed, not verified.
- Watch `contextFill` in a child's status: a writer near its window commits
  and is succeeded from its report. Keep writers needed for a fix batch open;
  close the rest (open identities are capped).

## 7. Integration on one line

Parallel parts [one case]:

- Where parts meet only through operations that can be written first: one
  commit holds the interface; every part starts there; one named owner changes
  it and sends the hash. A part reports a contradiction at once; you relay it
  to every writer it affects.
- The integration unit: merge the trunk first (expect semantic breaks where
  the text merges cleanly); pick the interface once, then each part; one
  commit per wiring with a test that fails without it; one end-to-end test
  with the real parts, saying what is still fake.
- After a fix batch, run the tests at the seams with the real parts.

The line:

- A conflict you resolve yourself is proven by a counted invariant (items in
  base, ours, theirs, merged).
- **Settled tree.** Finish the merge, rebase or pick in one call; confirm a
  clean status, the intended HEAD and no index lock. Start the check in a
  later call (the two are dependent, not a batch), in a worktree detached at
  that commit, guarded in the script:
  `test "$(git rev-parse HEAD)" = "$X" && git diff --quiet && git diff --cached --quiet`.
  A run on a moving tree is invalid: label it, run again, keep it out of the
  evidence. Nothing merges into the line while its verification of record
  runs.
- A landing is rebase, verify and fast-forward under one lock held across all
  three. Do not queue a branch built on an unlanded branch behind it.
  [one session]
- A landing script tests every step's prerequisites before its first step.
  [one case]
- Result classes: passed, failed, not run (with the reason), cancelled by
  another's failure. The last two are never reported as pass or failure; a
  cancelled check is run once, and that is its first result.
- Before landing run the full declared set on the final head, plus the checks
  outside the default set that guard the changed paths. A changed file that no
  check executes is named as unverified.
- `git worktree remove` deletes ignored files without a word. First copy what
  the unit's report cites to a directory outside every worktree, with the
  commit each file belongs to. [one case]

## 8. Boundaries

- Not for one delegated task or read-only fan-out. One repository's landing
  procedure belongs to that repository's skill.
- A pass, a whole review or a mutation run shows no absence of defects. Say
  what the acceptance rests on and what nobody read.

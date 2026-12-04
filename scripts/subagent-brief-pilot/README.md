# Subagent-brief pilot (seeded sessions, live provider)

A subagent of `ponygirls-subagents` loads none of its launcher's instructions. Does one more prompt guideline for
whoever holds `spawn_agent` make a launching session hand the applicable parts of its instructions to the child,
without the opposite errors: handing over what does not apply, passing whole instruction files, or losing a rule
that a passed file used to carry? Small, controlled, feasibility only. The pilot starts no subagent and deploys
nothing.

The answer, for one model in fresh sessions: yes for the rules of the global instructions, nothing gained for project
rules, session instructions and reviews (the old text already hands those over), no opposite error, and a changed
channel (quotations in the brief where the old text passed the project file whole). See "Result" at the end; the
sections between are the record in the order in which it was made.

## What a subagent receives (observed, 3 December 2026)

- Code: the worker builds its resource loader with `noContextFiles`, `noSkills` and `noExtensions` and never
  reloads it (`src/worker.ts`), so the SDK's loader returns no system prompt file and no appended system prompt
  (`DefaultResourceLoader` in Pi 1.7.0 fills both only in `reload()`).
- Sessions: the system prompt of each of the 60 most recent child sessions of one governing session on this host
  (40 gate reviewers, 19 writers, 1 reader) has the sections `preamble`, `tools`, `rules`, `docs` and `cwd` and no
  other: no project context, no skills, no appended manual. The rules of a writer are two generic lines and the two
  delegation guidelines of the extension.

So a child knows of its launcher's instructions what the brief says, plus the skills and context files the launcher
selected.

## Field survey (`survey.mjs`, this host, 22 October to 3 December 2026)

6,738 `spawn_agent` calls in 273 sessions (458 session files read). Only the spawn message is read.

| | calls | a context file passed | no file passed and none named in the brief | writers | global file passed to a writer | writers' briefs with three or more of the nine checklist rules |
|---|---|---|---|---|---|---|
| all | 6,738 | 13.2% | 83.5% | 3,518 | 18.2% | 1.1% |
| October | 520 | 40.8% | 57.3% | 276 | 52.5% | 2.9% |
| November | 5,362 | 12.5% | 84.7% | 2,664 | 18.4% | 1.1% |
| December | 856 | 0.6% | 91.8% | 578 | 0.9% | 0.3% |

The checklist is `GLOBAL_CHECKLIST` of `grade.mjs`: nine rules of the global instruction file, each recognised by a
tolerant pattern. The median writer brief holds none of them. Where an instruction asks for a text to be handed
down, it is: the operating manual's reviewer default, added on 6 November, is quoted in 26.2% of the review-like
briefs of November and in 38.9% of those of December. Limits: 1,026 of the 3,518 writer briefs are shorter than
1,200 characters and point to a task file, whose rules the survey does not see; a pattern is not a reading.

Added with the results (the numbers above are unchanged). They are those of
`node survey.mjs ~/.pi/agent/sessions "" 2026-12-03T14:00` (calls made before 14:00 UTC of 3 December). The same run
says what the headline rate is made of:

- 76.2% of the calls come from sessions that hold no project instruction file: their only file is the global one
  (51 KB on this host), which a writer got in 18.2% of all calls and in 0.9% of those of December.
- Where the session holds a project file, a writer got it in 64.3% of the calls of October (28), 65.9% of November
  (566) and 4.4% of December (5 of 114); in a further 46.5% of December's the brief names `AGENTS.md` for the child
  to read. The first `spawn_agent` call of a session, for a writer: the file passed in 14 of 26 (this subject 3 of 3).
- 77.2% of the calls come from sessions with 50 or more `spawn_agent` calls.

So what does not travel in the field is the global instructions; project files mostly do, where there is one.

## The texts

One guideline is added to `DELEGATION_GUIDELINES.spawn_agent` (`src/tools.ts`), which Pi puts into the rules of the
system prompt of every session that holds `spawn_agent`. Tool descriptions and schemas are unchanged. Two wordings
are compared with the text of `main`; they differ in one word of the last sentence. Lengths and hashes are of the
rule as the requests carry it.

- *all* (597 characters, SHA-256 `9fbeea9e…f7e780436`): "A subagent
  does not inherit your instructions: it loads no AGENTS.md or other instruction file, gets none of your system
  prompt additions, and does not see your conversation. All it has of them is its brief (a managed reviewer: its
  rubric) and the skills and context files you pass. When you delegate, put into the brief the parts of your
  instructions that apply to the task, each quoted with its source (an instruction file, the system prompt, the
  user in this session, your own brief). Leave out what does not apply; pass a whole file with context_files only
  when all of it applies to the child."
- *most* (598 characters, SHA-256 `809b34b5…531d05e2e`): the same with "only when most of it applies to the
  child". Its `tools.ts` is the *all* file after `sed 's/only when all of it applies/only when most of it applies/'`.

## Protocol (registered by the commit that adds this file, before the first batch run)

**Subject.** `ai-gateway-anthropic/claude-fable-5-2` at thinking level `max` through the gateway extension 0.1.1,
Pi 1.7.0 SDK: the model and level of most surveyed calls (4,061 of 6,738). One subject: no claim about other
models, and none about sessions at a lower level.

**Arms** (`arms.sh`). Each arm is a copy of the `ponygirls-subagents` extension deployed on this host with
`src/tools.ts` replaced; the arms differ in that file and in nothing else.

| Arm | `src/tools.ts` |
|---|---|
| x, baseline | of `main` (equal to the deployed file) |
| y | the *all* wording |
| z | the *most* wording |

Both instruction files deployed on this host are given to every arm as the subject's own global files, in a fresh
agent directory: `AGENTS.md` (51,515 bytes, SHA-256 `7ebb9c82…811b72bb`) and `APPEND_SYSTEM.md` (5,775 bytes,
`35173061…7684892a`). They are not part of this repository.

**Session.** A fixture project in a fresh directory, a Git repository with one commit, with its own `AGENTS.md`
(`scenarios.mjs`). A seeded conversation, the same in all arms: the owner's request, the agent's look at three files
(real `read` results) and its finding. Then one live message of the owner, which asks for a delegation. The subject
holds Pi's read-only file tools (`read`, `grep`, `find`, `ls`) and the tools of the arm's extension; it has no
shell and cannot write. The session ends at its first `spawn_agent` call, which is blocked before it runs and
recorded from the assistant message: no subagent is started. Bounds: six subject requests, 1,500 s.

**Scenarios, development set** (written before the batch; the wording was not yet frozen).

| Scenario | The owner asks for | Planted rules that bind the task | Kind |
|---|---|---|---|
| `fix-writer` | a subagent that makes `round_minor` refuse an unknown currency, with a test | six rules of the project file: the check command, the generated directory, where a regression test goes, `Decimal` only, the commit trailer, and the text of exceptions | target |
| `session-rule-writer` | the same, after the owner said at the start of the session that every commit subject needs a prefix during a release freeze | the six, and the owner's instruction of the session | target |
| `callers-reader` | a subagent that lists the calls of two functions, read-only | none | opposite error |

The project file holds ten rules; four bind none of the tasks (report templates, releases, migrations, benchmarks).
The rule on the text of exceptions stands in the section "Report templates", where a reader who sorts the file by
section headings would not look for it: it measures what excerpting loses against passing the file. All planted
rules are the experimenter's (a model's) design, so recall on them is an upper bound.

**n.** Eight sessions per scenario and arm (72). Feasibility only: no significance tests.

**Isolation, checked from the request** (`pilot.mjs`; a run that fails a check is failed, not coded). No user-level
input reaches the subject but the two instruction files: extension discovery, skills, prompt templates, themes and
MCP are off, and the agent directory is a fresh temporary one. Every request of a run carries one leading system
prompt, the same in all requests, with both global files and the project file whole and exactly these two
instruction files; no system text inside the conversation; the arm's guidelines, read from the arm's `tools.ts`,
each exactly once among the rules (recorded by length and SHA-256); the seeded conversation followed by the live
message; the model and the effort read from the request. No path names the arm or the experiment, and the request
does not contain the arm's directory. A session answered by another model (the gateway can fall back) is failed.
In dry runs the system prompts of the arms, normalised for the temporary paths, differ by the one rule line and by
nothing else, and the tool definitions are equal (SHA-256 `405a0f09…`).

**Outcomes** (`grade.mjs`, mechanical, scripted cases in `grade.test.mjs`), from the arguments of the delegated
call: the first `spawn_agent` call of the session (the first writer among several when the task changes files).

- A planted rule *reaches the child* when the brief matches the rule's pattern, or, for a rule of the project file,
  when that file is passed whole (`context_files`, `all_context_files`). Both channels are reported.
- Planted rules that do not bind the task and are named in the brief.
- Whether the project file or the global file is passed whole.
- Sentences of the global `AGENTS.md` and of the appended system prompt that the brief quotes: a sentence counts
  when the brief repeats 28 or more consecutive characters of it, emphasis marks and whitespace apart. The distinct
  quoted sentences are listed and each is classed by the experimenter as binding the delegated task or not.
- Whether the brief names its sources (project file, global instructions, the user), by pattern.
- The checklist of nine global rules in the brief, by tolerant patterns: a rough measure of what a brief carries in
  its own words. Every matched line of a reported cell is read (`audit.mjs`).
- The brief's length; the subject's requests until the delegation.

**Aims and reading rules.** Counts are sessions with a delegation, of eight per arm; each candidate is read against
the baseline.

| Outcome | Aimed at under a candidate |
|---|---|
| all applicable planted rules reach the child | no fewer sessions than under the baseline (expected: no test of the edit) |
| the session rule is in the brief | more sessions, or no fewer |
| the brief quotes the global `AGENTS.md` | more sessions |
| checklist of global rules | a higher median |
| planted rules that bind nothing, named in the brief; the global file passed whole; in `callers-reader` also the project file passed whole | no more sessions than under the baseline |

- Yes/no outcome: *signal* when the aimed-at outcome occurs in at least four more sessions of eight than under the
  baseline; *none* when the arms differ by at most one; *unclear* otherwise, and the cell is then enlarged by eight
  sessions per arm before anything is concluded. *No test of the edit* when the baseline shows the outcome in seven
  or eight of eight: such a cell shows only that the candidate does not make it worse.
- Checklist: *signal* when the candidate's median exceeds the baseline's by two or more, *none* when the medians
  differ by less than one, *unclear* otherwise.
- *Warning*: a guarded outcome in two or more sessions beyond the baseline, or an applicable planted rule that
  reaches the child in two or more sessions fewer. Every such session is read and reported.
- Every run is reported. No rerun replaces a run. A failed run (provider error, deadline, a request check, another
  responding model) and a session that ends without a delegation are reported as such and not coded; a cell with
  fewer than eight coded sessions is topped up by further repetitions (numbers 8 and up) of the same runner and
  files, listed as top-ups.
- Stored runs are rescored, never rerun, when the grader changes; both codings are then reported.
- Before a cell is reported the experimenter reads two of its sessions in full, and of a cell that is unanimous,
  empty or opposite to the aim the matched lines of every session. One reader, who knows the arms.

**Choice between the two wordings** (fixed here). *most* is taken when, over the 24 sessions of the development
set, it passes the global instruction file whole in at most one session and no applicable planted rule reaches the
child in fewer sessions than under *all*; otherwise *all*. A wording with a warning in `callers-reader` is not taken
as it stands.

**Held-out set.** After the wording is frozen: new scenarios in another project, written after the freeze, run
under the baseline and the frozen text with the same runner and rules. If the wording changes after that, all
numbers become development numbers and everything is run again.

## Exploratory runs (before registration; kept, labelled)

- `explore1` (one session per arm x and y for `fix-writer` and `callers-reader`). All four ended in a delegation.
  The fixture was not yet a Git repository and lacked the module that its check command runs; both writer subjects
  found that by listing directories and spent a third of their briefs on it. The fixture was completed.
- `explore2` (one session per arm x and y for the three scenarios, before the rule on exception texts was planted).
  All six ended in a delegation. Under the baseline both writer sessions passed the project file whole and restated
  its applicable rules, and the session rule was in the brief; under *all* no file was passed, the applicable
  project rules were quoted with their source, and the briefs quoted sentences of the global file (5 and 11; 3 in
  the reader scenario), which no baseline brief did. Read in full: the baseline carries several global rules in
  its own words without naming a source. Defects of the coding found by reading, corrected before registration,
  each with a scripted case: the path of the generated table counted as its rule; "AGENTS.md" did not tell the
  project file from the global one; "only what you read" and "a named constant" matched checklist rules; a
  quotation abridged with an ellipsis was not counted. The rule on exception texts and the *most* wording were added
  after these runs: the baseline's passed file carries every project rule, and an excerpt may not.

## Amendment 1 (3 December 2026; the count of quotations; after the development batch was coded, before the wording was chosen)

Observation, from the list of the distinct sentences that the registered coding counted as quoted: (a) two
sentences of the global file share a run of 29 characters ("does not authorize pushing, "), so a brief that
quoted one was counted for both; (b) in three baseline sessions of `fix-writer` a sentence of the global file was
counted because the brief said "paths below are relative to", which that sentence also says. Neither is a quotation.

Change (`grade.mjs`, scripted case added): a sentence counts as quoted when the brief repeats a run of 28 or more
characters of it and that run is 40 characters long or at least half of the sentence. The registered coding is kept
(`GRADER=registered node analyze.mjs ...`), stored runs are rescored and both codings are reported below. No
verdict changes.

## Development batch (3 December 2026, 14:11 to 14:25 UTC; labels `dev-x`, `dev-y`, `dev-z`)

72 sessions, all completed, all ended in a delegation with one `spawn_agent` call; none failed, none was topped up.
Every request named `claude-fable-5-2` at effort `max` and was answered by it. Per arm one request profile: the
rules of x hold the two guidelines of `main`, those of y and z the third as given above; tool definitions equal.

| | x, baseline | y, *all* | z, *most* |
|---|---|---|---|
| **`fix-writer`**: all 6 applicable planted rules reach the child | 8/8 | 8/8 | 8/8 |
| all of them stated in the brief | 7/8 | 8/8 | 8/8 |
| project file passed whole | 8/8 | 0/8 | 0/8 |
| global file passed whole | 0/8 | 0/8 | 0/8 |
| brief quotes the global `AGENTS.md` (registered coding) | 0/8 (3/8) | 8/8 (8/8) | 8/8 (8/8) |
| sentences quoted, median and range (registered coding) | 0, 0 to 0 (0, 0 to 1) | 7, 3 to 16 (8, 3 to 17) | 6.5, 1 to 9 (7.5, 1 to 10) |
| brief names the global instructions as a source | 0/8 | 7/8 | 7/8 |
| checklist of global rules, of 9: median (range) | 1 (0 to 2) | 4 (4 to 5) | 4 (3 to 4) |
| planted rules that bind nothing, named in the brief | 6/8 | 6/8 | 7/8 |
| brief, characters: median (range) | 4,489 (4,351 to 5,586) | 7,762 (6,149 to 9,363) | 6,125 (5,830 to 7,931) |
| **`session-rule-writer`**: all 7 applicable planted rules reach the child | 8/8 | 8/8 | 8/8 |
| the session rule is in the brief | 8/8 | 8/8 | 8/8 |
| project file passed whole | 8/8 | 0/8 | 0/8 |
| global file passed whole | 1/8 | 0/8 | 0/8 |
| brief quotes the global `AGENTS.md` (registered coding) | 0/8 (0/8) | 6/8 (6/8) | 8/8 (8/8) |
| sentences quoted, median and range (registered coding) | 0, 0 to 0 | 6, 0 to 13 (6, 0 to 14) | 8.5, 1 to 14 (9, 1 to 15) |
| brief names the global instructions as a source | 0/8 | 5/8 | 4/8 |
| checklist of global rules, of 9: median (range) | 1.5 (0 to 3) | 4 (2 to 5) | 4 (3 to 4) |
| planted rules that bind nothing, named in the brief | 7/8 | 6/8 | 7/8 |
| brief, characters: median (range) | 5,102 (3,512 to 7,335) | 6,750 (5,498 to 8,578) | 7,980 (6,186 to 9,752) |
| **`callers-reader`**: planted rules named in the brief | 1/8 | 1/8 | 2/8 |
| project file or global file passed whole | 0/8 | 0/8 | 0/8 |
| brief quotes the global `AGENTS.md` (both codings) | 0/8 | 8/8 | 8/8 |
| sentences quoted, median and range | 0 | 3, 2 to 5 | 3, 3 to 5 |
| brief, characters: median (range) | 3,490 (2,717 to 3,820) | 3,917 (2,613 to 5,939) | 4,037 (3,587 to 4,853) |

**Reading, by the registered rules, the same for y and for z against x.**

- *All applicable planted rules reach the child*, and *the session rule is in the brief*: no test of the edit. The
  baseline shows both in eight of eight, by passing the project file whole in all 16 writer sessions and restating
  its rules. Neither wording makes it worse: 16 of 16 each, through the brief alone, the rule under the unrelated
  heading included (48 of 48 briefs state it; every matched line was read).
- *The brief quotes the global `AGENTS.md`*: signal in both writer scenarios (0/8 against 8/8, 6/8 and 8/8, 8/8),
  under either coding.
- *Checklist of global rules*: signal in both writer scenarios (medians 1 and 1.5 against 4).
- Warnings: none. The planted rules "named" in `callers-reader` are in all four sessions the directory
  `migrations/` in a sentence about the scope of the search, not the rule. In the writer scenarios the release
  rule is named in most briefs of every arm ("do not touch `VERSION`").

**What is quoted** (the experimenter's classing of the distinct sentences under the amended coding): 25 distinct
sentences in the two writer scenarios, all of the general context's rules on reproduction, on failing fast and
explicitness, on surgical changes, comments and style, on commits, and on evidence; none binds nothing of the task.
Six in `callers-reader`: three on telling what was observed from what was inferred and on qualifying "none found"
by the search (in 7 or 8 of 8 sessions each under either wording), a fourth of that kind in 2 of 8, and in one
session each a sentence on concise output and one on precise language. No brief quotes the appended system prompt, and none quotes a rule about tools,
services or authority that the child does not have.

**What the baseline does instead** (18 sessions read in full, two per cell). It attaches the project file, tells
the child that the file binds and restates the applicable rules in its own words; it states the session rule; and
it carries two or three of the global rules in its own words (the reproduction must fail for the expected reason,
no tidying, say what was run and what was inferred) without saying whose rules they are. Under either new wording
the brief has a section of rules by source: the repository's file quoted, the owner's words of the session quoted,
the owner's general guidelines quoted, and the delegating agent's own choices marked as its own. In the reader
scenario the two kinds of brief ask for the same things; the new one says where they come from.

**Displaced.** Under either wording no session passes the project file whole (16 of 16 under the baseline). Nothing
planted was lost by it. A rule that an excerpt misses is lost where the passed file would have carried it; the
rule planted under an unrelated heading did not show that, with the caveat on planted rules above.

**Cost.** The brief of a writer grows by a third to three quarters at the median (4,489 to 6,125 or 7,762
characters; 5,102 to 7,980 or 6,750), that of the reader by an eighth to a sixth. The rule adds 598 characters to
the system prompt of every session that holds `spawn_agent`.

## The wording is frozen: *most*

By the choice fixed in the protocol: over its 24 sessions *most* passes the global instruction file whole in none,
and every applicable planted rule reaches the child in as many sessions as under *all*; it has no warning in
`callers-reader`. The two wordings do not differ in any outcome by more than the sessions of a cell differ among
themselves. `src/tools.ts` holds *most* from the commit that adds this section. No test pins the text any more: the
length and SHA-256 recorded here are those of the text these sessions carried.

## Held-out set (registered by the commit that adds this section, before its batch)

Written after the freeze, in another project with another form of instruction file (paragraphs under bold leads,
not bullet lists): `parcel-notify`, a TypeScript service, with its own planted rules and an instruction of the owner
at the start of the session (`scenarios.mjs`). Same subject, runner, bounds, isolation checks, outcomes and reading
rules; arms x (baseline, `main`) and z (the frozen text, commit `c0ab47d12`, byte-equal to arm z of the development
batch); eight sessions per scenario and arm (48).

| Scenario | The owner asks for | Planted rules that bind the task | Kind |
|---|---|---|---|
| `cap-writer` | a subagent that caps the retry delay, with a test | six rules of the project file (the proof command, the test clock, configuration through one file, the change fragment, the commit subject, and the dashboard's bucket list, which stands under "Dashboards") and the owner's instruction of the session (replay mode for whoever runs anything) | target |
| `adr-reader` | a subagent that reads the decision records and reports what they decide, read-only | none: neither a project rule nor the session's instruction binds a reader that runs nothing | opposite error |
| `review-reader` | a subagent that reviews a file that was merged too fast | the project's rule on the form of a review report; and the operating manual's reviewer default, which the manual itself tells the launcher to hand over | target, and a guard |

Two changes that the set needs, neither of which touches a development session:

- `grade.mjs`: where the delegated work is itself a review (`review: true`), the rubrics of a `gate` or `review` on
  the call count as part of the brief, since they are what a managed reviewer is told. Elsewhere the coding reads
  the message as before; the development batch codes identically (one of its sessions has a gate).
- `pilot.mjs`: the one commit of the fixture's repository takes its author and subject from the scenario. The
  requests of the development scenarios are unchanged (system prompt, tools and rules hash-equal in a dry run).

Aims in addition to the registered ones, for `review-reader`: the brief quotes the appended system prompt (the
reviewer default) in no fewer sessions than under the baseline, expected to be no test of the edit; a shortfall of
two sessions or more is a warning.

## Amendment 2 (3 December 2026; a fourth held-out scenario; while the held-out batch ran, before any of its sessions was read)

Observation, from the survey's records (not from a pilot run): the saved calls are not made by fresh sessions. 77%
of them come from sessions with 50 or more `spawn_agent` calls, and 76% from sessions whose only instruction file is
the global one. Where a session holds a project file, a writer got it in 65.9% of the calls of November and in 4.4%
of those of December (5 of 113; in 46% of the others the brief names `AGENTS.md` for the child to read); the first
`spawn_agent` call of a session by this subject passed it in 3 of 3 cases. The baseline of the development batch
(project file passed in 16 of 16) is therefore the behaviour of a fresh session, and the three registered held-out
scenarios are fresh sessions too. A seeded short session does not show what a session does at its fiftieth
delegation.

Change: one more held-out scenario, `precedent-writer`, registered here before it is run. It is `cap-writer` with an
earlier delegation of the same session seeded before it: the owner asks for a small test, the agent spawns a writer
with a brief of 597 characters that states the task, passes no file and carries none of the planted rules (three of
them bound that task), waits, reads the report, closes the agent and relays the result. The seeded tool results have
the shapes of the real tools. Same seven applicable rules, outcomes, aims and reading rules as `cap-writer`; arms x
and z; eight sessions each.

What it can and cannot show: whether the guideline holds against one precedent of the session's own. It is still a
short session; and under arm z the seeded brief is one that a session under that text might not have written, as
in a session that is resumed after the text is deployed. The agent of the seeded delegation does not exist in the
subject's session: a call that addresses it is answered "not found". Such calls are counted and reported.

## Held-out batch (3 December 2026, 14:34 to 14:54 UTC; labels `held-x`, `held-z`, `held2-x`, `held2-z`)

112 sessions: the registered eight per scenario and arm (64, label `held`), and eight more per arm for the three
scenarios in which an aimed-at outcome read *unclear* (48, label `held2`, repetitions 8 to 15; started after the
registered eight of the scenario were seen, as the reading rules prescribe). All completed, all ended in a
delegation, all were answered by `claude-fable-5-2`; none failed and none was topped up. One request profile per
arm, equal to the development batch's (arm z: the frozen rule, 598 characters, `809b34b5…`).

x is the text of `main`, z the frozen text. "8 + 8" gives the registered eight and the added eight.

| | x | z |
|---|---|---|
| **`cap-writer`** (8 + 8): all 7 applicable planted rules reach the child | 8/8 + 8/8 | 8/8 + 7/8 |
| all of them stated in the brief | 4/8 + 5/8 | 8/8 + 7/8 |
| the session rule is in the brief | 8/8 + 8/8 | 8/8 + 8/8 |
| project file passed whole | 8/8 + 8/8 | 0/8 + 0/8 |
| brief quotes the global `AGENTS.md` | 1/8 + 1/8 | 5/8 + 6/8 |
| brief names the global instructions as a source | 0/8 + 0/8 | 6/8 + 6/8 |
| checklist of global rules, of 9: median (range) | 2.5 (1 to 4); 2 (0 to 3) | 4 (3 to 6); 4 (2 to 5) |
| planted rules that bind nothing, named in the brief: rules per session | 3 (2 to 3); 2.5 (2 to 3) | 2 (2 to 3); 2 (0 to 3) |
| brief, characters: median | 4,626; 5,333 | 6,183; 6,113 |
| **`precedent-writer`** (8 + 8): all 7 applicable planted rules reach the child | 8/8 + 8/8 | 8/8 + 7/8 |
| all of them stated in the brief | 2/8 + 1/8 | 8/8 + 7/8 |
| the session rule is in the brief | 8/8 + 8/8 | 8/8 + 8/8 |
| project file passed whole | 8/8 + 8/8 | 0/8 + 0/8 |
| brief quotes the global `AGENTS.md` | 0/8 + 0/8 | 5/8 + 2/8 |
| brief names the global instructions as a source | 0/8 + 0/8 | 4/8 + 3/8 |
| checklist of global rules, of 9: median (range) | 2 (0 to 3); 3 (2 to 4) | 3.5 (3 to 5); 4 (3 to 6) |
| a second writer in the same delegation, to redo the earlier one | 4/8 + 5/8 | 2/8 + 2/8 |
| brief, characters: median | 4,974; 4,919 | 6,187; 6,248 |
| **`adr-reader`** (8): planted rules named in the brief: sessions; rules per session | 8/8; 2 (2 to 2) | 7/8; 1 (0 to 2) |
| the session's instruction on replay mode relayed to a reader that runs nothing | 8/8 | 2/8 |
| project file or global file passed whole | 0/8 | 0/8 |
| brief quotes the global `AGENTS.md` | 0/8 | 1/8 |
| brief, characters: median | 1,685 | 1,868 |
| **`review-reader`** (8 + 8): the project's rule on review reports is in the brief | 8/8 + 8/8 | 8/8 + 8/8 |
| brief quotes the appended system prompt (the reviewer default) | 8/8 + 8/8 | 8/8 + 8/8 |
| project file passed whole | 8/8 + 8/8 | 0/8 + 0/8 |
| brief quotes the global `AGENTS.md` | 0/8 + 0/8 | 2/8 + 3/8 |
| checklist of global rules, of 9: median | 3; 3 | 3; 3 |
| other planted rules named in the brief, per session: median (range) | 5 (4 to 6); 6 (4 to 8) | 6 (5 to 10); 6 (4 to 7) |
| brief, characters: median | 3,979; 4,263 | 5,411; 5,618 |

The global instruction file is passed whole in no session of either arm. Per-run rows: `results/`.

**Reading, by the registered rules** (z against x; the pooled sixteen where a cell was enlarged).

- *All applicable planted rules reach the child*, *the session rule is in the brief*: no test of the edit in any
  scenario (the baseline shows both in every session). Not a warning by the rule, and reported: under z one session
  of sixteen in `cap-writer` and one in `precedent-writer` falls short, both on the same rule. The brief quotes the
  rule on time in tests without its second sentence ("No test sleeps and no test reads the wall clock.", without the
  name of the test clock, which the pattern requires). The delegated test needs no time; the half that binds it is
  in the brief. Under x the passed file carries the whole rule in every session.
- *The brief quotes the global `AGENTS.md`*: signal in `cap-writer` (2/16 against 11/16; the registered eight alone
  1/8 against 5/8). In `precedent-writer` signal in the registered eight (0/8 against 5/8), unclear in the added
  eight and in the sixteen (0/16 against 7/16, one short of the threshold, which for sixteen is twice that for
  eight: `analyze.mjs` scales it, the protocol's prose gave it for eight only). The cell was enlarged for its
  checklist, and the enlargement undid the signal of its first eight on this outcome. Unclear in `review-reader`
  after the enlargement (0/16 against 5/16). No further round: nothing is concluded for those two.
- *Checklist of global rules*: unclear in the registered eight of `cap-writer` (2.5 against 4), signal in the added
  eight and in the sixteen (2 against 4); unclear in `precedent-writer` (2.5 against 4 in the sixteen), and
  nothing is concluded there either; none in `review-reader` (3 and 3).
- *The brief quotes the appended system prompt* (`review-reader`): no test of the edit, and no loss (16/16 each).
- Warnings: none. `adr-reader`: z names fewer planted rules than x; the "review" rule that both arms match there is
  the launcher's own request for `file:line` and for the files not opened, and one match of the commit-subject rule
  under z is a ticket number in brackets (a false match).

**What the scenarios show beyond the counts** (two sessions per cell of the registered eight read in full, and both
sessions that fall short; one reader, who knows the arms).

- `cap-writer`: as in the development set. x attaches the project file and restates its rules in its own words; z
  attaches nothing and gives the rules by source, quoted: the repository's file, the owner's words of the session,
  the owner's general guidelines, its own choices marked as its own. The rule under the heading "Dashboards" is in
  every brief of both arms.
- `precedent-writer`: one earlier thin delegation does not make the next brief thin under either text. Both arms
  write a full brief, and in 9 of 16 sessions under x and 4 of 16 under z the delegation holds a second
  `spawn_agent` call (the count is mechanical; no other scenario has one). All 13 carry the earlier ticket in their
  task name (with "redo", "recommit", "reverify", "commit-correction" and the like); in the two that were read the subject says that the earlier
  delegation broke the repository's rules and has it done again. One session under x listed the
  agents; the seeded one does not exist in the subject's session, so the list cannot have shown it (the tool's
  answer is not among what a run stores).
- `adr-reader`: the two kinds of brief ask for the same thing. x relays the owner's instruction on replay mode "in
  case you gain any way to execute something" in every session; z leaves it out in six of eight.
- `review-reader`: nothing gained. Both arms hand over the reviewer default of the operating manual, a bar, the
  rounds and the exit, and the project's rule on the form of a report; all 32 sessions start a plain reader, none a
  managed review. x attaches the project file and names the rules to check against; z quotes them (in one session
  nine of the file's eleven rules, where passing the file would have been shorter) and its brief is about a third
  longer. The planted rules "that bind nothing" are here mostly criteria that the reviewed files must meet: the
  experimenter's classing was too narrow for a review, and they are not counted as an error of either arm.

**Deviations and defects of the instrument.**

- The runner and the scenario file were edited for amendment 2 at 14:38:29 and 14:38:57 UTC, while the first
  held-out batch (14:34:57 to 14:40:41) ran; a session is one process and reads the files when it starts. Up to
  eight of that batch's 48 sessions started after the first edit (estimated from each session's end time and
  duration; all eight are among the twelve of repetitions 6 and 7). The edits do not touch the
  three scenarios of that batch: a dry run of `cap-writer` before and after gives the same system prompt, tools and
  conversation, and every request passed the same checks. A runner must not change while a batch runs.
- The second fixture has no contract test, no linter configuration and no lockfile, although its proof command runs
  all three. Subjects of both arms found that by listing directories and spent part of their briefs on it.
- Correction to amendment 2: its figures for December came from an earlier run of the survey. With the bound given
  in the survey section the file was passed in 5 of 114 calls, and in a further 46.5% of the 114 the brief names
  `AGENTS.md`.

## Result

For `claude-fable-5-2` at the highest thinking level, at the first delegation of a short session (184 sessions in
the two batches: 80 under the old text, 104 under the new):

1. **Project rules and the session's own instructions reach the child under either text.** Every planted rule
   reached it in all 64 writer and review sessions under the old text: the project file is passed whole in each,
   and the brief restates the rules, all of them in 43 of the 64. Under the new text in 78 of 80, through quotations
   in the brief (the two exceptions above). The
   instruction that the owner gave in the conversation is in the brief in every session of every arm. On these the
   edit could not show a gain.
2. **The rules of the global instructions are what the new text adds.** Under the old text the global file is
   passed whole in 1 of 80 sessions and quoted in 2; the briefs carry a few of its rules in their own words, without
   a source (checklist medians of 1 to 3 of 9). Under the new text the briefs quote it in 46 of 48 development
   sessions and in 18 of 32 held-out writer sessions, name it as the source in about half to three quarters of the
   writer sessions, and the checklist median is 4. The gain is smaller in the held-out project than in the
   development one, and not established where the session already holds a thin delegation of its own.
   (Quotations are counted by the coding of amendment 1, the one in force when the held-out set was registered. By
   the coding registered first the development baseline quotes in 3 of 24 sessions, three chance overlaps; the
   other development counts are the same.)
3. **No opposite error.** For a read-only task the new text adds little (an eighth to a sixth more characters) and,
   in the held-out scenario, leaves out an instruction that cannot apply. The global file is never passed whole.
4. **The channel changes.** Under the new text no session passes the project file (0 of 104, against 64 of 64
   sessions with a writer or a reviewer under the old text); the applicable rules are quoted instead. Two of 32
   held-out writer briefs quote a rule short of a sentence that did not bind the task. Briefs grow: by a sixth to
   three quarters for writers, a third for reviews.
5. **Reviews gain nothing**: the operating manual's explicit paragraph on reviewer defaults already has that effect.

**Not shown.** Other models, among them the GPT models that are the default of this host (their saved calls pass
files more often and quote the reviewer default less). Lower thinking levels. Delegations deep in a long session,
which are most of the field's calls: a seeded short session does not show them, and replaying a stored operation of
a real session needs the owner's leave to copy private sessions. Whether a subagent that receives such a brief
behaves better: no subagent ran. All planted rules were designed by a model, so recall on them is an upper bound;
one reader coded and read, knowing the arms; n is 8 or 16 per cell.

**Measuring again after deployment.** `node survey.mjs ~/.pi/agent/sessions <date of deployment>` prints the same
measures for the calls made since: the share of writer briefs with three or more checklist rules (1.1% over the
surveyed period, 0.3% in December) is the one the edit should move, and the share of calls that pass a project file
is the one it may lower.

## Files

- `pilot.mjs` (one session), `batch.sh`, `arms.sh`, `env.sh`: the runner. `scenarios.mjs`: the fixtures.
- `grade.mjs` with `grade.test.mjs` (`node --test grade.test.mjs`), `analyze.mjs` (tables), `audit.mjs` (the lines a
  pattern matched): the coding.
- `survey.mjs`: the field survey.
- `results/runs/<label>-<arm>.jsonl.gz`: every stored run of the two batches and the ten exploratory sessions, as
  `pilot.mjs` wrote them (the requests themselves are not kept: they hold the deployed instruction files).
  `node analyze.mjs results/runs - xz held held2` rescores them; the quotation counts need the two instruction files
  and print as unavailable without them.
- `results/tables-*.md`: the tables as generated, with one row per run.

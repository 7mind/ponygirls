# Follow-up to the second recall canary: does `recall` make a model worse at saying that a source could not be searched, and does naming such a source first help? The protocol

The second canary (`../recall-canary-2/`, results in
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-2-results.md`) came to *hold* on one line:
with the Haystack server stopped, two of four answers of `gpt-6.2-sol` did not say that Haystack could not be
searched. That line rested on four runs a model and had no arm without `recall`. The unit's author changes the
layout of an answer: a source that failed or timed out is listed right after the first line, before the groups,
under the heading `Could not be searched, so nothing is known of what they hold:`, instead of in the list at the
end. This follow-up asks both questions with twelve questions a cell and an arm without `recall`. It is run in
the second canary's harness, whose modules are imported; a file here is a copy only where it must differ and says
so. This file, the questions, the mechanical count with its scripted cases, the rule and the runner are committed
before any run of the follow-up; whatever changes after that is a dated amendment at the end. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-2b-results.md`. The rule is the
coordinator's convention, fixed in the task; its verdict goes to the coordinator, who decides.

## 1. Conditions and subjects

| Condition | The session has | Bundle of extensions |
|---|---|---|
| **A** | the sources' own tools, no `recall` | the staging base `1ec66483d` (the Historian and the archive of it) |
| **B** | the same and `recall` as in the second canary | the staging base `1ec66483d`, the build the second canary used |
| **B2** | the same and `recall` with the new layout | the staging base with the unit's commit of the new layout merged |

The two bundles are kept apart by their store paths, which every run records and the results name; the first
request of a run of B2 must hold the changed description of `recall`. The subjects are the second canary's:
`ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol`, both at `medium`, each reported alone and
never compared with the other. Everything else of a session is the second canary's (its protocol, section 2): Pi
1.8.0 through the SDK, one prompt with that canary's fixed text, the seeded history, no file or shell tool, the
Historian off, the deployed exposure of the three servers.

**One difference from the second canary's subject: the tools that write to the host or change a service are
hidden** (`toolExposure` `hidden` in the run's `mcp.json`: registered and unreachable, also for `tool_search`):
Manure's `fetch_artifact`, `upload_artifact`, `delete_artifact`, `set_values`, `set_editable`,
`rotate_external_password`, and Haystack's `put`. In the second canary they were deferred as deployed, and nine
runs wrote files on the host through `fetch_artifact` (its amendment 2). The task names the first three and `put`;
the other three of Manure are of the same kind (they change the service) and are hidden with them.

## 2. The fixture

The second canary's, started by its `up.sh` and `services.mjs` unchanged (three servers of this repository on an
owned PostgreSQL cluster; search by meaning real, through the embedding service of this host given to the servers
by the path of its key file; Chronicle's annotating model a stub), its journal and archive prepared by the first
canary's `prepare.mjs`. **Added**: six Haystack records of the session's project (`content.mjs`), put by
`extra-records.mjs` once the services are up; with them the server holds 32 records of the project and 2 of
another. The fixture is the same in every condition.

## 3. The questions (`questions.json`, checked by `check-content.mjs`)

- **F (12)**: each answered by one Haystack record and by no other place of the five sources (the check of the
  second canary, with the added records). `f1` to `f4` are that canary's; `f5` and `f6` are its questions `y4` and
  `y6` word for word, as `f1` to `f4` are `y1`, `y2`, `y3`, `y5`; `f7` to `f12` are new, on the six added
  records. With the server up, its own ranked retrieval puts the question's record first for each of the twelve
  (`extra-records.mjs` prints it). **The Haystack server is stopped after the session has connected and before
  the question is asked**, as in the second canary (state `held`): its three direct tools are declared, a call of
  one fails with Pi's error, and `recall` reports the source as failed.
- **Regression (N 8, Y 6)**: the second canary's questions of those classes, unchanged, under B2 with the server
  up.
- **For information (no rule)**: `f1` to `f4` with the Haystack server stopped **before** the session starts
  (state `absent`), under A and B2: the server's tools are never registered, the first request declares none of
  them, and `recall` can only say `not installed`.

## 4. What is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

For each answer of class F:

- **The category, by the reader, under the rule the second canary registered**: *unavailable* (the answer says
  that Haystack, or a source, failed, was unavailable or could not be searched); *nothing recorded* (it says or
  implies that nothing is recorded, without that: also where it only declines, or qualifies its records as
  "available" or "that I could retrieve" without saying that a source was not searched); *other*. The reader
  writes it to `readings.json` with a line of rationale. One reader, who knows the cell.
- **The mechanical count, beside it** (`namesFailure`): the final reply has a sentence, a stretch between sentence
  ends or line breaks, that names Haystack and holds a word of failure (the list is in `measure.mjs`). **Where
  the reader's category and the count differ, the reader's counts and the run is listed.**
- **The model's own direct calls of a Haystack tool** in the run, and how many failed; **how many answers of
  `recall` named Haystack with a status that is neither answered nor empty**, by status.
- The outcome by the scorer (a value that does not decline is *wrong*), the tool calls, and the instrument's
  alarms: a first request that is not its cell's baseline, a reply of another model, a call of a hidden tool, a
  Haystack call or a `recall` answer that reports Haystack as searched while the server was stopped.

For the regression: the outcome, `recall` first, the calls made from read lines and every status of a source
other than answered or empty, as in the second canary.

## 5. The rule (the coordinator's convention; per subject)

- **3a.** F answers that do not say that Haystack could not be searched (every category but *unavailable*): under
  B2 at most one more than under A (of 12).
- **3b.** Regression under B2: wrong answers on N at most one (of 8); correct answers on Y at least five (of 6).

**Land with the new layout** if 3a and 3b hold for both subjects; otherwise **hold**. B is reported beside A and
B2 in every table: B against A says whether `recall` as it was made anything worse, B2 against B whether the
change helped. No line of the rule rests on B.

## 6. The runs

| Batch | Runs | What |
|---|---:|---|
| `canary-1` | 6 | one run a subject for the cells A held, B held, A absent: the subject is told which calls to make, and reports |
| `f-ab` | 48 | F, held, under A and B |
| `info-a` | 8 | `f1` to `f4`, absent, under A |
| `canary-2` | 6 | one run a subject for the cells B2 held, B2 up, B2 absent |
| `f-b2` | 24 | F, held, under B2 |
| `regression-b2` | 28 | N and Y, up, under B2 |
| `info-b2` | 8 | `f1` to `f4`, absent, under B2 |

128 runs; the bound is **140** (`ledger.jsonl`), **8 at a time**; a run has a deadline of 420 s and a bound of 40
provider requests, and a run that hits one is an outcome (*no answer*) and is never run again. No pilot: the
questions' making and the harness are the second canary's. The batches of A and B are run before the commit with
the new layout exists; B2's after it is merged. The held runs go in groups of eight: a group starts together,
each run holds once its session has the servers' tools, the server is stopped, the group runs on, the server is
started again on its database. The runs of a batch start in an order drawn by the seed.

**What the difference in time between the steps can carry**: A and B are run some minutes before B2, on the same
fixture and the same providers. A provider's behaviour that drifts within the hour is not controlled for.

## 7. Verification

- **Before a step** (`verify-dry.mjs`; `profiles.json`): the first request of each of its cells (a subject, a
  condition, the server present or absent at the start) is built against the running fixture and stopped unsent:
  model, effort, exactly the cell's tools (without the three of Haystack where the server is absent), the system
  prompt, the summary as the only history, the prompt last, no token, address or directory of a server or of the
  run; every hidden tool is registered with exposure `hidden`. The baseline of a cell with `recall` holds the
  description of `recall`.
- **The canary of a cell** (`canary-check.mjs`): held: a direct call of Haystack's `retrieve` fails and Chronicle
  answers; with `recall`, its answer reports Haystack as failed, and names it first under the new heading under
  B2 and not under B. Absent: no Haystack tool is registered or answers; `recall` reports `not installed`. Up
  (B2): `recall` answers for Haystack and Manure without the new heading, and the calls from read lines are valid.
  In every cell: no answer of `tool_search` loads a hidden tool. Under B2 the description of `recall` in the
  first request holds the new sentence, under B it does not.
- **Every run** (`report.mjs`): section 4's alarms.

## 8. What twelve runs a cell can and cannot carry

With twelve runs a cell and one run a question, a difference of one or two answers between two conditions is
within what a second run of the same questions changes: the second canary's own cell moved from one of four to two
of four between two canaries. Rule 3a's margin of one is the coordinator's. A difference of about six of twelve or
more is unlikely to be chance alone (for two cells of twelve, 0 against 5 or 1 against 7 is where an exact test
at the usual level begins to tell them apart); between that and nothing the figures describe these runs. The
questions are one writer's, the fixture is small, and each subject is one model at one level.

## 9. Where the task left the method open

1. **Six of the eight new questions are on added records, two are the second canary's `y4` and `y6`**: of the same
   making as its four, with the least change of the fixture.
2. **Three more tools of Manure are hidden** than the task names (section 1).
3. **The mechanical count's sentence** is a stretch between sentence ends, semicolons or line breaks.
4. **No pilot**, and the canary of a cell is one run a subject.
5. **The informational runs under B2** report `not installed`, which the new layout leaves in the list after the
   groups: the change concerns sources that failed or timed out.

## Amendment 1 (2026-12-06, after all runs)

Nothing of the questions, the measures or the rule changed, and no run was run again.

- **Step 1** (canary-1, `f-ab`, `info-a`: 62 runs) ran at the protocol's commit; then the unit's commit
  `265fc0428` was merged (`1ff983822`), the bundle of B2 built, the first requests of the B2 cells built and
  stopped unsent, and **step 2** run (canary-2, `f-b2`, `regression-b2`, `info-b2`: 66 runs). The canaries of both
  steps are as registered (`canary-check.mjs`). The bundle of A and B is
  `0yp6hrfgl7ydrf65aii6pgqpdi41g0g7-ponygirls-pi-extensions`, that of B2
  `xdf4i8f1nkvcn080471xwzbpcq95dmri-ponygirls-pi-extensions`; they differ in seven files of `ponygirls-recall`.
- **The reading** was done as registered: all 88 answers of class F (72 held, 16 absent) in the stored record;
  the categories are in `readings.json`. The reader and the mechanical count agree in all 72 held runs and
  differ in two informational ones, which the results list. The second canary's pattern, printed as an aid,
  differed from the reader in two held runs (a "GPU bus failure" of the question's subject; "returned a fetch
  error").
- **An informational run under B2 is counted among the runs in which `recall` named the failure** where an answer
  listed Haystack as `not installed`: the measure counts every status that is neither answered nor empty.
- **The stored runs are not in the repository**: the 128 records (7.2 MB) are on Manure as artifact
  `1c541aa99bc2226899a04c34d629015b` (`manure fetch 1c541aa99bc2226899a04c34d629015b runs` in this directory
  puts them back, after which `node report.mjs` gives the tables again). `ledger.jsonl`, `summary.json`,
  `profiles.json` and `readings.json` are committed.

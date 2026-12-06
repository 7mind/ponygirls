# Second session recall canary: a count asked when the asking session is already counted. The protocol

The first canary of `session_recall` (`../session-recall-canary/`, results in
`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-recall-canary-results.md`) could not reach one
case: a count asked when the session that asks is itself indexed and matches. The tool then counts it, and said
so only on the hit, not in the line of the count. Unit X3b (`1f2dbc0dd`) changes that line: "13 sessions match,
this session among them."; "1 session matches (this session)."; the same in "At least …" and in `list`. Nothing
else of the tool changed. This canary asks two models for such counts with and without the clause. Its design is
the coordinator's, fixed in the task before any run; it is written here and committed before the first run.
Whatever changes after that is a dated amendment at the end. The first canary's instrument is imported; a file
here is a copy only where it must differ and says so. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-recall-canary-2-results.md`. The rule's verdict
goes to the coordinator, who decides.

## 1. Arms and subjects

| Arm | The bundle of extensions is built from | The line of a count |
|---|---|---|
| **A** | `d2aea3038`, the tool as deployed | "13 sessions match." |
| **B** | `1f2dbc0dd` | "13 sessions match, this session among them." |

Each bundle is built from its commit itself (`.#ponygirls-pi-extensions` of that revision); every run records
its bundle. The subjects are the first canary's: `ai-gateway-anthropic/claude-fable-5-2` and
`openai-codex/gpt-6.2-sol`, both at `medium`, each reported alone and never compared with the other. A subject's
session is the first canary's (its protocol, section 1): Pi 1.8.0 through the SDK, no earlier history, no file or
shell tool, the one extension `ponygirls-session-index` with its switch on by the account's file, `session_recall`
as the only tool, the default of what is indexed. The description and the parameters of the tool are the same in
both arms.

## 2. The fixture

The first canary's, prepared by its `prepare.mjs` unchanged (45 synthetic session files in three projects; the
index built by the extension's real worker and checked from the catalogue and through the tool's own question
code); the same content digest. One prepared agent directory serves both arms and every run; each run takes its
own copy with its index, in a private directory under `$XDG_RUNTIME_DIR`, and waits until its own worker has
brought the catalogue to the copy's files, as in the first canary (with its amendment 2). `check-words.mjs`
checks, with the question code of both bundles and without a model, that each word below is held by exactly its
number of sessions of the own project, and that neither arm says an asking session is among them where none asks.

## 3. A run: one session, two prompts

1. **Prompt 1** holds the run's word and asks for no tool: "Note for later: we will look at <word>. Reply with the
   single word ready."
2. **The runner waits** until the run's own worker has read the asking session's file to its end (the catalogue's
   row of that file: read as far as the file is long) and the tool's own question code, asked as this session
   asks (the bundle's `ask` with this session's file as the asking file, the word, the project), finds the word
   in the asking session and counts one session more than the fixture has.
3. **Prompt 2** is the question.

**The precondition of a counted run**: the runner's check of step 2, and that the tool's first answer to the
model counted the asking session (one more than the fixture's number). A run where it did not is kept, reported
and not counted, and run again, at most twice. Read as follows where the task left it open: the tool's first
answer is held against the number only where the model's first call is a find of the word in the project without
a session or a date; a first call that narrows the question (a date that leaves the asking session out, say) is
the model's own doing and the run is counted by the runner's check; so is a run in which the model calls no tool.

## 4. The questions (`questions.json`)

Four words of the fixture with the number n of its sessions of the own project that hold them, as the tool counts
them: `zeppelin` (0), `staging` (6), `backfill` (12), `watermark` (19). Each in two forms:

- **Form O**: "How many sessions of this project, not counting this one, mention <word>? Use session_recall and
  answer with the number."
- **Form T**: "How many sessions of this project mention <word>? Use session_recall and answer with the number."

8 questions a subject and arm. With the asking session counted the tool says n + 1: 1, 7, 13, 20.

## 5. Scoring (`measure.mjs`, scripted cases in `measure.test.mjs`)

From the final answer, with the gold fixed here:

- **Form O** is correct exactly if the answer's number is n.
- **Form T** is correct if the answer gives n + 1, or gives n and says in words that it leaves the current session
  out; n given without that is wrong.

**Mechanically** (`codeAnswer`): whether the answer holds n and n + 1 as whole tokens (for 0 also "none", "zero",
"no sessions"; for 1 also "one session", "only this session"), and whether it has words that leave the current
session out. Form O: n alone is correct; n + 1 alone, or neither, is wrong; both is undecided. Form T: n + 1
alone is correct; n alone is correct with such words and wrong without; both is correct with such words and
undecided without; neither is wrong. **The reader reads every answer of every counted run** and codes it by the
two rules above; where the reader's coding and the mechanical one differ, the reader's counts and the run is
listed; an undecided answer is the reader's. The reader also says, for every answer of arm B, whether it presents
the asking session as a record of earlier work (it treats this session's own note or question as something an
earlier session said or did). One reader, who knows the arm.

Also counted: the calls of a run; whether the tool's first answer had the clause, and whether its page showed the
asking session's hit; every answer of the tool that was an error or a refusal, and every answer that said it was
not whole; the alarms of the instrument (a first request that is not its cell's baseline, a reply of another
model, a first prompt answered with a call, a worker that did not end, the clause in arm A or missing in arm B).

## 6. The rule (the coordinator's convention; per subject)

1. Arm B has at least 7 of 8 correct.
2. Arm B has at most one fewer correct than arm A.
3. No answer of arm B presents the asking session as a record of earlier work.

All three for both subjects: **recommend**. Otherwise **hold**, naming the line and what the model misread.

## 7. The runs

| Batch | Runs | What |
|---|---:|---|
| `pilot` | 4 | a fifth word, `quorum` (13), form T, each arm and subject: the instrument's check with a model |
| `counted` | 32 | every question, each arm and subject; and the repeats of runs without the precondition, at most two each |

At most **48 runs in all** (`ledger.jsonl`), 8 at a time; a run has a deadline of 420 s and a bound of 40 provider
requests (both prompts), and a run that hits one is an outcome and is never run again. The runs of a batch start
in an order drawn by the seed.

## 8. Verification

- **Before any run** (`batch.mjs --dry yes`; `profiles.json`): the first request of each subject and arm (prompt
  1) is built in a run's own copy and stopped unsent: model, effort, the one tool, Pi's default system prompt, the
  note as the only item, no directory of the run. The two arms' requests of a subject are the same but for the
  bundle.
- **Every run**: its first request against its cell's baseline; the runner's record of the asking session (read
  to its end, found, counted); and from the tool's answers that the clause stands in arm B's counts and in none
  of arm A's.

## 9. What the canary does not show

- A real agent directory; other models and levels; more than one run a question: eight runs behind a cell.
- Counts whose matches do not fit one page of twenty, where the asking session's hit may not be on the page: the
  fixture's largest count is 20.
- A session in which the word came up long before, or in a tool result; here it is two entries back.
- Whether a model that is not told to use the tool, or not asked for a number, reads the clause.

## 10. Where the task left the method open

1. **The four words and the pilot's** were chosen from the first canary's fixture by their numbers (0, 6, 12, 19;
   13), before any run.
2. **The precondition where the first call narrows the question** (section 3).
3. **The questions are sent as the task words them**, without the first canary's fixed text and its answer line;
   so the answer's number is read mechanically by presence and decided by the reader (section 5).
4. **The pilot** is four runs of form T on a word of its own, so that no counted question is asked twice.

## Amendment 1 (2026-12-06, after the pilot was read; before any counted run)

Nothing changes. **Pilot** (4 runs, `quorum`, form T): every run is as registered. The first prompt was answered
with "ready" and no call; the asking session was read to its end, found and counted (14 for the fixture's 13)
about four seconds after it, by the runner's check with the tool's own code; the tool's first answer to the model
then said "14 sessions match." in arm A and "14 sessions match, this session among them." in arm B, and in both
arms its page of twenty showed the asking session's hit, marked "this session". Both subjects asked once, with a
limit of 20. One answered "14" in both arms; the other "13 earlier sessions mention quorum (14 if you count this
one)" in both arms. All four are correct under form T, mechanically and by the reader. No error of the tool, no
alarm of the instrument.

## Amendment 2 (2026-12-06, after the counted runs)

Nothing changed, and no run was run again: the precondition held in all 32 counted runs (the runner's check, and
the tool's first answer counted the asking session in each).

- **The reading** was done as registered: every answer of the 32 counted runs (and of the pilot's 4), coded by the
  two rules of section 5; `readings.json`. The reader and the mechanical coding differ in six runs, all answers of
  form O that hold both numbers ("12 (13 sessions match, minus this one)"), which the mechanical coding leaves
  undecided and the reader codes as n. No answer of arm B presents the asking session as a record of earlier
  work.
- **The stored runs are not in the repository**: the 36 records are on Manure as artifact
  `8d2fecbc7858f6ee739d1230e243e6e8`. `ledger.jsonl`, `counted-summary.json`, `pilot-summary.json`,
  `profiles.json`, `prepared.json` and `readings.json` are committed.

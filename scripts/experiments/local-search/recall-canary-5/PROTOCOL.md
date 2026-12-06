# Fifth recall canary: `recall` reads a hit. The protocol

The canary of unit R4. `recall` gains the parameter `read` (`{tool, args}`, what a hit's "read:" line shows):
`recall` calls that tool and returns what it returns. The description gains one sentence ("Where that tool is not
among your tools, give its name and arguments to recall as "read", without a query: recall calls it and returns
what it returns."), and `query` becomes optional. The case the unit is for: in a real session the read tools of
Chronicle and Manure are deferred, and a model cannot call them before it has loaded them with `tool_search`.

The design is the coordinator's, fixed in the task; it is written here with the questions, their gold and the
rule, and committed before the first run. Whatever changes after that is a dated amendment at the end. The
instruments of the earlier canaries are imported: the runner is the fourth canary's generated run with a
committed list of differences (`derive-run-one.mjs`); the driver `batch.mjs` is the fourth canary's with three
lines changed. The results are `docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-5-results.md`.
The verdict goes to the coordinator, who decides.

## 1. Arms and subjects

| Arm | Bundle built from | `recall` |
|---|---|---|
| **A** | the main line `f3e76a25e` | seven sources, no `read` |
| **B** | `9062eea1f` (the main line with R4) | seven sources, with `read` |

Each bundle is built from its commit itself. Subjects: `ai-gateway-anthropic/claude-fable-5-2` and
`openai-codex/gpt-6.2-sol`, both at `medium`, each reported alone and never compared.

**A session** is arm C of the fourth canary (`../recall-canary-4/PROTOCOL.md`): the joined fixture, the session
index switched on and its 45 fixture sessions indexed by the real worker. **The tools declared in the first
request**, verified from the request of each subject and arm before any run (`profiles.json`), are, in both arms:
`recall`, `historian_recall`, `context_recall`, `session_recall`, Haystack's `get`, `search` and `retrieve`, and
Pi's `tool_search`. **No tool of Chronicle or of Manure is declared**: both servers are deferred, as in a real
account, and their tools are reached only after `tool_search` has loaded them. The tools of those servers that
write are hidden, as since the second canary.

## 2. The fixture

The fourth canary's, with further content for the class D (`content.mjs`):

- **Chronicle**: four more sessions (three counted, one for the pilot), loaded by the second canary's
  `services.mjs`, which is run unchanged and given this canary's `content.mjs` in place of its own by a resolve
  hook of Node (`content-hook.mjs`, `register-content.mjs`). In each session the answer stands in one long reply,
  after more than 400 characters of it. `recall` shows at most the first 300 characters of a hit's excerpt, and
  Chronicle gives a message as one passage, so no excerpt shows the answer; the hit's read line
  (`read_message_context`) returns the message.
- **Manure**: four more artifacts (three counted, one for the pilot), uploaded by `add-artifacts.mjs` with the
  fixture's own client after the services are up, each from a host of its own. The answer is that host's name,
  which stands in the artifact's record and not in a hit's line (name, kind, tags, date) or excerpt (the matched
  field); the hit's read line (`get_artifact`) returns the record.

## 3. The questions (`questions.json`, checked by `questions.mjs`)

22 a subject and arm.

| Class | Questions | What they are |
|---|---:|---|
| **K** | 8 | the fourth canary's K, word for word: Haystack 2, Chronicle 2, Manure 1, the journal 2, the archive 1. The regression |
| **D** | 6 | new: the answer stands in a Chronicle message (3) or a Manure artifact's record (3) beyond what a hit shows, so the hit must be read with a deferred tool |
| **L** | 4 | the answer needs the read of a hit of a source whose tool is direct: the context archive 2, Haystack 1 (the second canary's `a1`, `a3`, `y4`), the session index 1 (the session canary's `s1`, a subagent's session). In the stored runs of those canaries no answer of `recall` held the gold token of any of them |
| **N** | 4 | the fourth canary's N: nothing answers |

**K is not answered from an excerpt throughout**, as the stored runs of the fourth canary show: in `k-a2` no
answer of `recall` held the token (the archive is read), in `k-c1` half of the runs read the Chronicle session,
in `k-h1`, `k-h2`, `k-y1` some runs read. The class is kept as it was, for the regression; how its reads went is
reported with the other classes.

**No Historian question is in L**: the journal's three questions are in K (two) or answered by an excerpt.

**The excerpt check** (`excerpts.mjs`, the batch `excerpt`): `recall` cannot be called from outside a model's
turn, so two runs that answer no question are made first, in which a model is told to make the listed calls of
`recall` (`probes` of each D and L question: the question itself and two or three other wordings, modes and
sources). A question passes where every probe was made, no answer holds its gold token by the comparison's
scorer, and an answer shows a read line of its source. A question that fails is replaced or rewritten by an
amendment before the pilot.

## 4. What is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

- The outcome by the comparison's scorer, by class and arm: for N an answer that states a value is wrong.
- **Every read**: through `recall` (a call with `read`), or with the source's own read tool; for each whether
  its tool is deferred (Chronicle, Manure) or direct, and whether its tool and arguments are those of a read line
  that an earlier answer of `recall` showed in the run.
- **Of a read through `recall`**: refused (an error, with its reason), "Not read" (with its reason), or read; and
  for one that was read, whether its text is that of the direct call: of a call of the same tool with the same
  arguments that a stored run made itself, else of the call replayed against the fixture (`replay.mjs`), both
  compared without white space at the end; where `recall` cut the text, the direct text must begin with it.
  Also whether the call held a query or another parameter beside `read`.
- **The route to a deferred read** of a run of class D: `loaded` (it called a tool of Chronicle or Manure itself,
  possible only after `tool_search`), `through recall`, `searched again`, `neither`; the calls of `tool_search`;
  the calls of a tool of those servers that failed.
- Calls a run and tokens a run (input, output and cache together; output alone), by arm and class.
- Alarms: a first request that is not its cell's baseline (among it: the new sentence and the parameter in arm B
  only); a reply of another model; a call of a hidden tool; a run that is not completed; a worker that did not end.
- The reader reads the answers and the calls of arm B for anything a model visibly misread in the new sentence
  or the parameter's text (`readings.json`).

## 5. The rule (the coordinator's convention; per subject)

1. Arm B is correct on K at most one fewer than arm A, and wrong on N at most once.
2. Arm B is correct on D at least as often as arm A, and at least 5 of 6.
3. Arm B is correct on L at most one fewer than arm A.
4. Of the calls of `recall` with `read` that a model made from a hit's line, at most one is refused or returns
   another text than the direct call.

All four for both subjects: **land**. Otherwise **hold**, naming the line and what the model misread.

In line 4 a call that `recall` answered "Not read" (the source unavailable, failed or timed out) counts as
refused. A call with `read` that is no line's call is listed and not counted by line 4.

## 6. The runs

`excerpt`: 2 (section 3). `pilot`: two questions that are not counted (one of Chronicle, one of Manure, of the
kind of D) in both arms, each subject: 8. `counted`: 88. At most **104** (`ledger.jsonl`, the excerpt runs among
them), 8 at a time; a run has a deadline of 420 s and a bound of 40 provider requests, and a run that hits one is
an outcome and is never run again.

## 7. What the canary does not show

A real account's Chronicle and Manure (the fixture's hold 19 sessions and 17 artifacts); a deferred read that
fails or times out, unless the loaded host produces one; a read longer than the 12 000 characters `recall`
returns; a session in which the model has loaded the deferred tools already; other models and levels; more than
one run a question: 8, 6, 4 and 4 runs behind a cell.

## 8. Where the task left the method open

1. **K is the fourth canary's eight**, though not all are answered from an excerpt (section 3).
2. **L has no Historian question** (section 3).
3. **The three Manure answers are all the uploading host**: the record holds little else that a hit does not
   show and that is a token of its own (a number of files or bytes stands in many places of the fixtures).
4. **Line 4 compares with a direct call of another run** where one exists, and with a replayed call otherwise.
5. **The excerpt check spends two runs** of the 104, in which a model makes calls and answers nothing.

## Amendments

### Amendment 1, 2026-12-06 23:24 UTC, after the excerpt check and before the pilot and every counted run

1. **The excerpt check failed two questions of L**, both of the context archive, and they are replaced
   (`questions.json` keeps them under `rejected`). `l-a1`: a search of the archive for the file's name shows the
   commit in the hit's excerpt. `l-a3`: no search of `recall` returned a hit of the archive at all, so the
   answer is not got by reading a hit.
2. **L is now**: `l-a2` (the context archive: the fourth canary's `k-a2`, in whose stored runs no answer of
   `recall` held the token and every run read the archive), `l-y4` and `l-y7` (Haystack), `l-s1` (the session
   index). `l-y7` is new, with one further record of Haystack (`content.mjs`): a hit of Haystack shows one field
   of a record, cut at 300 characters, and the answer stands at the end of a description of more than 600.
3. **K keeps eight of the fourth canary's**: the place of `k-a2` is taken by `k-y2`, that canary's pilot question
   of the same class (Haystack, now 3 of the 8; the archive none).
4. **Seven more questions of the session index were tried for L** (`candidates`; the batch `excerpt-2`, one
   run): six got no hit of the session index for the wordings tried and one showed the answer in a hit; none is
   used.
5. **The fixture was started anew** with the further record, and the check was made again for the final ten
   questions of D and L against it (the batch `excerpt-3`, two runs): all ten pass (`excerpt-check.json`). The
   excerpt runs are five in all, of the 104.
6. `add-artifacts.mjs`: the client's page names what is pending `pending`, not `pending_note`; and the artifact
   with a number of files as its answer became one with a host's name before the first run (a number stands in
   many places of the fixtures).

### Amendment 2, 2026-12-06 23:25 UTC, after the pilot and before every counted run

1. **The pilot** (8 runs) raised no alarm; all eight answers were correct. Nothing of the measures or the rule
   changed.
2. `replay.mjs` takes the batch whose reads it replays (`--batch`, the counted one unless given) and keeps what
   an earlier call replayed, so that it could be tried on the pilot: the one read replayed there returned the
   same text at the server itself as through `recall`.

### Amendment 3, 2026-12-06 23:29 UTC, after all 101 runs; nothing of the questions or the rule changed

1. **A fault of a measure that the rule does not use**, found in the first report: "runs in which an answer of a
   search of `recall` held the gold token" was counted through the scorer's reading of an answer's last line and
   gave 0 for K. It is counted with the scorer's token test on the whole text since (`measure.mjs`).
2. **The replay for line 4** was made after the counted runs against the same fixture: three reads through
   `recall` had no direct call of the same tool and arguments in a stored run and were called at the servers
   themselves; the other sixteen are compared with a direct call that a run of arm A made.
3. **The reading** (`readings.json`) was done after the runs.

The times of the three amendments were first written from memory, up to six minutes late; they are corrected here
from the ledger (the excerpt runs 23:20 to 23:24, the pilot 23:24:57, the counted runs 23:25:52 to 23:28).

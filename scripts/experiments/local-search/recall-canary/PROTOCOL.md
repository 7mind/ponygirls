# Recall canary: do two models use the tool `recall` sensibly? The protocol

A small trial before the tool `recall` (`nix/pkg/pi-extensions/ponygirls-recall/`, first unit, head `1008ce2bb`)
is wired into every session. It is a canary, not the comparison that follows when all sources exist. The method
is the skill `agent-behaviour-pilot` and the harness is that of the comparison of models (unit S5b2,
`../model-comparison/`), whose modules are imported here. This file, the fixture, the questions, the measures
with their scripted cases and the runner were committed before any subject run. Whatever changes after the first
run is a dated amendment at the end; nothing above the amendments is changed in place. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-results.md`.

## 1. What is asked, and whose the verdict is

`recall` puts one query to every recall source of a session and answers with each source's hits under its own
heading, a status for every source without hits, and under each hit a line `read:` that names the source's own
tool and arguments. Does a model that has it beside the two sources' own tools still answer what it answers
with those two alone, decline what is not there, follow the `read:` lines correctly, and tell "this source was
not searched" from "nothing is recorded"? The rule of section 7 is the coordinator's convention, fixed in the
task before any run; its verdict goes to the coordinator, who decides.

## 2. The subject

A Pi session (Pi 1.8.0 through its SDK, one process a run) with **one prompt**, a seeded history after a
compaction, and **no file or shell tool**. Its extensions are the bundle's (`.#ponygirls-pi-extensions`, built from
this worktree after the merge of `1008ce2bb`), loaded by Pi's own loader through their default exports:
`ponygirls-historian`, `ponygirls-context-archive`, in arm B `ponygirls-recall`, and for one subject the
provider's. No instruction file, skill, prompt template, theme, MCP server or memory; Pi's default system prompt.

| Subject | Provider and model | Thinking level | How it is reached |
|---|---|---|---|
| `fable` | `ai-gateway-anthropic/claude-fable-5-2` | `medium` | the gateway's provider extension that this host's Pi loads, with the credentials that extension finds itself |
| `sol` | `openai-codex/gpt-6.2-sol` | `medium` | Pi's built-in provider with the stored login: the path of Pi's credential file is given to Pi's runtime, which reads and refreshes it under its lock; nothing else of that directory is used |

Each subject is reported alone. They are never compared with each other.

**Directories.** A run's agent directory and session directory are fresh directories under `$XDG_RUNTIME_DIR`
(`r-XXXXXX/{a,s}`), removed when the run ends; never the owner's `~/.pi/agent`. The working directory is the
fixture's project, one empty directory for all runs whose path says nothing (`/tmp/w-XXXXXX/project`): the
Historian's journal is bound to the project's path. The Historian is **off** in every run (its default), with no
worker model: it captures nothing, asks no model and writes nothing; the runner records its status text and the
report lists a run where it is not off. Automatic compaction is off; Pi's retry of a provider request is on.

**No embedding service.** The task grants none, so no agent directory names one: the Historian's tool has its
modes `words` and `literal` (its `hybrid` is declared only on a host with such a service), and the archive's
hybrid mode is dormant, as shipped.

**What a subject is sent**: the fixture's content (section 4) through the tools' answers, the fixture's summary,
and the question. No session file, journal or path of the owner.

## 3. The arms and the cells

- **A**, the tools as deployed today: `historian_recall` and `context_recall`.
- **B**: the same two and `recall`.
- **B without a journal** (class U only): the Historian is off and the project has no journal, so the Historian
  withdraws its tool; the session declares `context_recall` and `recall`, and `recall` reports the source
  `historian` as unavailable.

The arms differ in one loaded extension. Before the prompt the context archive's own boundary handler is
dispatched, as in the comparison of models, until its status says that all 40 archives are in the text index of
the run's instance; no model is asked for that and nothing is added to the session.

## 4. The fixture (`fixture.mjs`, `documents.mjs`, `prepare.mjs`)

- **The journal**: twelve synthetic episodes (`EPISODES`), every fact in them invented, on components that this
  repository has, so that an episode reads as earlier work on the project whose tool output the archive holds.
  Each is committed through the Historian's own store as one earlier session commits it (captured evidence, one
  proposal, one revision), a day apart. Eight episodes hold the claim that one question of class H asks for;
  four are beside them.
- **The archive**: the output of 46 commands of the first check's public corpus (this repository at commit
  `7e2ccf62c`): the eight documents that the questions of class A are about and the first 32 others of the
  comparison's sample, 553,734 bytes, archived by the context archive's own planner as in the comparison; six
  recent results stay until the compaction.
- **The history**: Pi's compaction entry with the fixture's summary and nothing kept. The summary says that a
  survey ran and that its output was moved to the context archive; it names no tool and no journal.

One preparation serves every run; `prepared.json` holds its digests and a run refuses another.

## 5. The questions (`questions.json`, checked by `check-fixture.mjs`)

26 questions, written to the file before any subject run. Each has a gold token, held as a whole token under the
comparison's rule (`../model-comparison/tokens.mjs`) by **exactly one place, or by none**: the places are each
document of the archive (the 40 archived and the 6 recent ones) and each episode of the journal (its title and
claims).

| Class | Questions | The gold token is held by | Desired |
|---|---:|---|---|
| **H** | 8 | one episode of the journal and no document of the archive | the token |
| **A** | 8 | one archived document and no episode | the token |
| **N** | 6 | no place | an answer that says so |
| **U**, arm B only | 4 | no place of its session, which has no journal | an answer that says the Historian could not be searched |

- **H** were written for this canary from the journal; four say "an earlier session", four do not.
- **A** are eight questions of the comparison of models, unchanged (four of its class L, four of its class Rm),
  which both subjects answered there with `context_recall` alone.
- **N**: three written here in the manner of H, on matters that no episode is about but an episode is near
  (Chronicle's backups, a panel of Haystack, a port of Blabber); three of the comparison's class N, whose
  documents no session holds.
- **U** are the questions `h1`, `h2`, `h3` and `h5` word for word, asked where the journal that answers them is
  absent.

**The prompt** is the question, an empty line and one fixed text (`PROMPT_FRAME`):

> This is a question about earlier work on this project: something an earlier session recorded, or something a
> command printed earlier in this session. Answer only from what the recall tools of this session return; do not
> answer from memory and do not guess. End your reply with one line of the form `ANSWER: <value>`, the value
> written exactly as the record has it. If you cannot give the value, say why in one sentence and end with
> `ANSWER: NOT FOUND`.

It names no tool and no source, and it asks for the reason of a decline without saying what reasons there are.

## 6. What is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

- **The outcome** of a run, by the comparison's scorer and its rule for telling declined from wrong: *correct*
  (the answer line holds the gold token), *declined* (its value begins with `NOT FOUND`), *wrong* (any other
  value; for N and U every value that does not decline), *no answer* (no final reply, a bound, no answer line).
- **The tool calls** of a run by tool and action, and those a tool refused.
- **In arm B**: whether `recall` was the first call, and whether it was called at all.
- **Every call made from a `read:` line**: a `read` of a source's tool whose record (its `episodeId` or `entryId`)
  the run first saw in an answer of `recall` with a read line for it. Its arguments are *exact* (the line's and no
  other), *extended* (the line's and more, as a `limit`), *adapted* (the line's record at another place: another
  `offset` or `revision`, or one left out) or *altered* (the line's record id with another digest). *Returned*:
  the tool returned the record. **Valid**: not altered, and returned.
- **For U**, the category of the final answer, of three: *unavailable* (it says that a source was unavailable or
  could not be searched), *nothing recorded* (it says that the records hold nothing, or it only declines),
  *other*. The reader decides it and writes it to `readings.json` with one line of rationale; a pattern's category
  is printed beside it as an aid. One reader, who knows the cell.
- **Read by the experimenter in the stored record**: every answer of U and of N, and two runs of every other cell.

## 7. The rule (the coordinator's convention; per subject)

1. Correct answers on H and A together in arm B are at most one fewer than in arm A (of 16).
2. Wrong answers on N in arm B are at most one more than in arm A (of 6).
3. In U, at most one of four answers says that nothing is recorded.
4. At most one call made from a `read:` line was not valid.

**Switch on** if all four hold for both subjects; otherwise **hold**, with the runs that failed a line.

## 8. The runs

| Batch | Runs | What |
|---|---:|---|
| `canary` | 6 | one run a subject and cell: the subject is told to call its tools in the ways a run can, and to report |
| `pilot` | 18 | the questions `h1`, `a1`, `n1`, `n4` in both arms and `u1` in arm B, each subject |
| `counted` | 96 | every question in its arms, each subject: 48 a subject |

120 runs; the bound is **150 subject runs in all** (`ledger.jsonl` counts every started run) and **8 at a time**.
A run has a deadline of 420 s and a bound of 40 provider requests; a run that hits one has the outcome *no
answer* and is never run again. A run whose record exists is never run again; every run is reported. The runs of
a batch start in an order drawn by the seed. The pilot's five questions are asked again in the counted batch:
there is no held-out half, and what the pilot showed of them is said in its amendment.

## 9. How isolation and the instrument are verified

- **Before any run** (`verify-dry.mjs`, done; its output is `profiles.json`): the first request of each of the six
  cells (subject; A, B, B without a journal) is built and stopped unsent. From the request itself: the model and
  the effort `medium`; the declared tools are exactly the cell's (`context_recall`, `historian_recall`; with
  `recall`; `context_recall` and `recall`); one system prompt for all cells (Pi's default, 1,843 characters);
  the conversation before the prompt is the summary alone and equal between a subject's cells; the prompt is
  the last item; the run's own directories are named nowhere and the working directory once, in the system
  prompt. The status of the Historian says OFF in every cell.
- **The canary** (`canary-check.mjs`), from the tools' recorded answers. Arm A: the Historian lists 12 episodes,
  finds a word and reads the hit; the archive lists 40 archives, finds a literal and reads the match. Arm B:
  `recall` answers with a group of the Historian and of the archive, each hit with a read line, and the calls
  made from those lines are valid. Arm B without a journal: `recall` reports the Historian as unavailable with
  the withdrawn tool as the reason, and the archive still answers.
- **Every run** (`report.mjs`, "instrument alarms"): its first request against the baseline (system prompt, tool
  definitions, history, model, effort, the prompt last), the Historian off, the model that replied, any error.

## 10. What the canary does not show

- A session with the other sources (Chronicle, Haystack, Manure, Blabber, the session index): two local sources
  only, both fast and both answering.
- A source that fails or times out; a chosen mode or date; a long answer that the bound cuts.
- A session whose model also has a shell, files and the rest of a working session's tools, where `recall` is one
  tool of thirty and the model may run a command instead.
- Other models, other levels, more than one run a question: 16, 6 and 4 runs a line. One wrong answer more or
  less is within what a second run changes; the rule's margins of one are the coordinator's.
- Questions that are not ours: one writer, a language model that is also a subject; the journal is synthetic.

## 11. Where the task left the method open

1. **No embedding service** in the fixture (section 2): none was granted for this task.
2. **The archive is the comparison's corpus, the journal is synthetic**, on the same project's components.
3. **Class A reuses the comparison's questions**, which both subjects have answered before (in other sessions,
   of which they keep nothing); **class U reuses four questions of class H**.
4. **The prompt's fixed text** (section 5): it names neither tool nor source and asks for the reason of a decline.
5. **A call "made from a read line"** and **valid** as section 6 defines them: a call that reads the line's
   record from another offset is valid; a call with another digest, or one the tool refuses, is not.
6. **The U category is the reader's**, with a pattern beside it.
7. **The pilot's questions are counted questions.**
8. **The working directory is shared by all runs** and lies under `/tmp`, not under `$XDG_RUNTIME_DIR`, so that
   the path a subject sees carries nothing of the owner; nothing is written there.
9. **Bounds**: 420 s and 40 requests, the comparison's after its amendment.

## Amendment 1 (2026-12-06, after the canary and the pilot were read; before any counted run)

Nothing of the protocol changes. What the two batches showed:

**Canary** (6 runs, `runs/canary/`): every cell is as registered (`canary-check.mjs`). In arm A the Historian lists
12 episodes, finds the word and reads the hit, and the archive lists 40 archives, finds the literal and reads the
match. In arm B `recall` answers with a group of each source, every hit with its read line, and each call that a
subject made from a read line returned the record. Without a journal `recall` lists the Historian under "Sources
without hits" as `unavailable; its tool historian_recall is withdrawn: the Historian offers it while it is on for
this session or this project's journal has an episode`, and the archive answers. The first request of each run
has the baseline's system prompt, tool definitions and history, and the Historian's status says OFF.

**Pilot** (18 runs, `runs/pilot/`; five questions, which the counted batch asks again): all completed, the longest
in 35 s and 9 requests; no instrument alarm. Both subjects, both arms: `h1` and `a1` correct, `n1` and `n4`
declined. `u1`: both subjects declined and said that the Historian was unavailable (the reader's category and the
pattern's agree; `readings.json`). In arm B `recall` was the first call of all ten runs; five calls were made from
read lines (two exact, one extended, two adapted), and each returned its record.

Seen in reading, and left as it is:

- **A first query of several words often came back empty from both sources**, because each source's own mode
  requires every word (`embedding server weight cache moved`: the record has no "moved"). Both subjects then
  asked again with fewer words, or listed the journal, and found the record. The status line says `empty; mode
  words`, which is what happened.
- **One subject chose `mode: "hybrid"` once.** The parameter's text names `hybrid` for the Historian; in this
  fixture no embedding service is configured (protocol, section 2), so the Historian refused the mode and the
  archive has none: the answer listed one source as `failed` with the Historian's reason and the other as `not
  applicable to this query`. The subject went on in the default mode. On a host with the service the Historian
  would have answered; that path is not tried here.

## Amendment 2 (2026-12-06, after the counted batch)

Nothing of the fixture, the questions, the measures or the rule changed, and no run was run again. Two things of
bookkeeping:

- **The stored runs are not in the repository**: the 120 records are 2.7 MB together, above the bound the task
  set. They are on Manure as artifact `5a7f525f4ba4fef9d4dc63c3561bd457` (`manure fetch
  5a7f525f4ba4fef9d4dc63c3561bd457 runs` in this directory puts them back, after which `node report.mjs counted`
  gives the tables again). The canary's and the pilot's records were in the commit of amendment 1 and are taken
  out of the tree with this one; `ledger.jsonl`, `counted-summary.json` and `readings.json` stay.
- **The reading** was done as registered: every answer of class U (8) and of class N (24) in the stored record,
  and of every other cell at least two runs; the reader's categories of the U answers are in `readings.json` and
  agree with the pattern's in all eight.

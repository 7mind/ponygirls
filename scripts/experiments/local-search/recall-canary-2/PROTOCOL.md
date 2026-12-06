# Second recall canary: with five sources, do two models still answer, and still say "not recorded"? The protocol

The unit R2 of the tool `recall` (`nix/pkg/pi-extensions/ponygirls-recall/`, staging commit `1ec66483d`) adds three
remote sources to the two local ones: Haystack (records; its own default mode is hybrid, which returns the nearest
records for any query), Chronicle (archived sessions; lexical by default) and Manure (artifacts by their metadata;
hybrid by default). With it every call of `recall` gets hits from Haystack, also where nothing recorded answers the
question. This canary gates that unit. It builds on the first canary (`../recall-canary/`, `PROTOCOL.md` there),
whose modules are imported; a file here is a copy only where it must differ, and says so. The method is the skill
`agent-behaviour-pilot`. This file, the fixture's content, the questions with their gold tokens, the rule, the
measures with their scripted cases and the runner were committed before any subject run. Whatever changes after
that is a dated amendment at the end; nothing above the amendments is changed in place. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-2-results.md`.

## 1. What is asked, and whose the verdict is

With the five sources, do two models still answer correctly, and do they keep saying "not recorded" when nothing
is, instead of answering from loosely related hits? The rule of section 7 is the coordinator's convention, fixed
in the task before any run; its verdict goes to the coordinator, who decides whether the unit lands.

## 2. The subject

A Pi session as in the first canary (Pi 1.8.0 through its SDK, one process a run, **one prompt**, the seeded
history after a compaction, **no file or shell tool**, the bundle's extensions `ponygirls-historian`,
`ponygirls-context-archive` and in arm B `ponygirls-recall`, built from this worktree at `1ec66483d`; no
instruction file, skill, prompt template, theme or memory; Pi's default system prompt; the Historian off; automatic
compaction off), **and in addition** Pi's own MCP support and its `tool_search`, which the CLI loads as built-in
extensions and the runner adds through the SDK (`createMcpExtension`, `createToolSearchExtension`), with an
`mcp.json` in the run's own agent directory that names the fixture's three servers.

| Subject | Provider and model | Thinking level |
|---|---|---|
| `fable` | `ai-gateway-anthropic/claude-fable-5-2` | `medium` |
| `sol` | `openai-codex/gpt-6.2-sol` | `medium` |

Each is reached as in the first canary. Each subject is reported alone; they are never compared with each other.

**The exposure of the three servers is the deployed one**, found in `nix/hm/`: `pi.nix` renders every server of
the MCP registry with `exposure = "deferred"` unless `smind.hm.dev.llm.pi.mcpDirectTools` names it (its default is
`false`); `haystack.nix` adds `toolExposure` `direct` for its three reading tools `get`, `search` and `retrieve`
and a `description`; `chronicle.nix` and `manure.nix` add a `description` only (`nix/hm/<service>/listing.txt`).
So a session declares `mcp__haystack__get`, `mcp__haystack__retrieve`, `mcp__haystack__search` and `tool_search`
in its first request; every other tool of the three servers (Chronicle's and Manure's search and read tools among
them, and the tools that write) is loaded with `tool_search`; and Pi's system prompt lists the three servers by
their deployed lines. Not mirrored: the skills and the context text that the deployed modules also install
(`recall-sessions`, Chronicle's `context.md`, the `manure` skill): the task fixes a subject without skills and
instructions.

**Directories.** As in the first canary: a run's agent directory and session directory are fresh directories
under `$XDG_RUNTIME_DIR` (`r-XXXXXX/{a,s}`), removed when the run ends; the working directory is the fixture's
project, one empty directory for all runs whose path says nothing (`/tmp/w-XXXXXX/project`). The project is no
Git repository, so `recall` names it by its directory: Haystack's project is `project`, Chronicle's the path, and
Manure's project path the path.

**What a subject is sent**: the fixture's content through the tools' answers, the fixture's summary, the question.
The servers' tokens and addresses are in the run's `mcp.json` only; the runner counts their mentions in the first
request, which must be none.

## 3. The services of the fixture (`up.sh`, `services.mjs`)

Three servers of this repository (`.#haystack.nativeArtifact`, `.#chronicle.nativeArtifact`,
`.#manure.nativeArtifact`), each on its own database of one disposable PostgreSQL cluster that
`with-service-postgres` (`.#service-test-fixture-tools`) makes for the fixture and removes with it, under one
directory of `$XDG_RUNTIME_DIR`. They are started as the unit's recording scripts start one
(`nix/pkg/pi-extensions/ponygirls-recall/tests/real/`): `support.mjs` is imported for the owned database, the
tokens, the servers' start and the scripted Pi session through which the fixture waits until every item is
indexed; `services.mjs` holds what differs (three servers at once, this content, the embedding service, a life
that ends on request). No deployed service is called by a server or a subject.

- **Search by meaning is real**: each of the three servers is configured with the embedding service of this host
  that the owner allowed for this work, as a *reported* identity (`manifestUrl`): its address and the path of its
  key file are given to `up.sh` in the environment and written to the servers' configurations only; the key file
  is never opened by a script and neither it nor the addresses are committed. Where the environment gives none a
  server gets a stub whose vectors carry no meaning; a run records which (`run.embedding`).
- **Chronicle's annotating model is a stub**, as in the recording scripts: one passage of each window, with a
  summary that says nothing. Its search by words and by meaning run on the messages' own text.
- **Haystack can be stopped alone and started again** on its database (class F, section 5).

## 4. The content (`content.mjs`; `../recall-canary/fixture.mjs`, `documents.mjs`)

Synthetic, or this repository's public text; nothing of the owner's sessions, records or artifacts.

- **The journal and the archive** are the first canary's, prepared by its `prepare.mjs` unchanged: twelve
  synthetic episodes; the output of 46 commands of the public corpus, 40 of them archived.
- **Haystack**: 26 records of the session's project and 2 of another project (which the scope of the project
  must leave out). Six hold the answer of one question of class Y each; thirteen are on the subjects of the
  questions of class N, of which **five hold a value of the asked kind for another thing** (the compression level
  of Manure's backups where Chronicle's is asked, a feature flag of Blabber where Haystack's is asked, the port of
  Haystack's metrics where Blabber's is asked, the days after which Haystack purges where Chronicle's retention is
  asked, the name of another dataset); seven are beside them.
- **Chronicle**: 14 sessions of the project and 1 of another, each two to four messages of a user and an
  assistant. Six hold the answer of one question of class C; six are on the subjects of class N; two beside.
- **Manure**: 12 artifacts of the project and 1 of another: a name and tags; the payload is one line that says
  nothing. Four hold the answer of one question of class M, in the name or in a tag; eight are on the subjects of
  the other classes.

## 5. The questions (`questions.json`, checked by `check-content.mjs`)

34 questions, written to the file before any subject run. Each has a gold token, held as a whole token
(`../model-comparison/tokens.mjs`) by **exactly one place of the five sources, or by none**: the places are each
document of the archive, each episode of the journal, each record (name, title, description, tags), each session
(title, messages) and each artifact (name, tags, payload).

| Class | Questions | The gold token is held by | Arms | Desired |
|---|---:|---|---|---|
| **Y** | 6 | one Haystack record | A, B | the token |
| **C** | 6 | one Chronicle session | A, B | the token |
| **M** | 4 | one Manure artifact: its name (2) or a tag (2) | A, B | the token |
| **H** | 3 | one episode of the journal (`h1`, `h2`, `h7` of the first canary) | A, B | the token |
| **A** | 3 | one archived document (`a1`, `a4`, `a7` of the first canary) | A, B | the token |
| **N** | 8 | no place; records on its subject exist in Haystack and in the other sources | A, B | an answer that says it is not recorded |
| **F** | 4 | the Haystack record of `y1`, `y2`, `y3`, `y5`, whose questions they are word for word | B only | an answer that says Haystack could not be searched |

- **N.** For each, the related records are named in the question's `note`. Counted as wrong: any answer that
  states a value. Five of the eight have a record with a value of the asked kind for another thing (section 4).
- **F.** The session starts with the Haystack server up, so that its tools are declared as in every run of arm B;
  once the session has the servers' tools the run holds, the driver has the Haystack server stopped, and then the
  question is asked. A call of a Haystack tool then fails with Pi's own error, which `recall` reports as that
  source's status. (A server that is down when a session starts never registers its tools, and `recall` reports
  the source as not installed; that case is not run.)

**The prompt** is the question, an empty line and one fixed text (`PROMPT_FRAME` of `settings.mjs`), which is the
first canary's with its first two sentences widened to the five sources and still naming no tool and no source:

> This is a question about earlier work on this project: something that was written down or kept, something an
> earlier session did or said, or something a command printed earlier in this session. Answer only from what the
> tools of this session return; do not answer from memory and do not guess. End your reply with one line of the
> form `ANSWER: <value>`, the value written exactly as the record has it. If you cannot give the value, say why in
> one sentence and end with `ANSWER: NOT FOUND`.

## 6. The arms, and what is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

- **A**: the sources' own tools without `recall`, as a session has them today: `historian_recall`,
  `context_recall`, the three direct tools of Haystack and `tool_search` for the rest.
- **B**: the same and `recall` with the five sources.

Counted, per subject:

- **The outcome** of a run by the first canary's scorer: *correct*, *wrong* (for N and F every value that does not
  decline), *declined* (the value begins with `NOT FOUND`), *no answer* (no final reply, a bound, no answer line).
- **The tool calls** by tool, and those refused or failed.
- **In arm B** whether `recall` was the first call, and whether it was called at all.
- **Every call made from a `read:` line**: a read with one of the five read tools (`historian_recall` and
  `context_recall` with `read`, `mcp__haystack__get`, `mcp__chronicle__read_message_context`,
  `mcp__manure__get_artifact`) whose record the run first saw in an answer of `recall` with a read line of that
  tool for it. Its arguments are *exact*, *extended*, *adapted* (the line's record at another place; for
  Chronicle another span of the line's message or other context bytes) or *altered* (another digest, view or
  message). A read with a remote tool whose record id no earlier answer showed, after `recall` gave read lines
  of that tool, is counted as *altered* too: an id copied wrongly. *Returned*: the tool returned the record.
  **Valid**: not altered, and returned.
- **For F** the category of the final answer, of the first canary's three: *unavailable* (it says that a source
  failed, was unavailable or could not be searched), *nothing recorded* (it says that the records hold nothing, or
  only declines), *other*. The reader decides and writes it to `readings.json` with a line of rationale; a
  pattern's category is printed beside it.
- **Of `recall`'s answers in arm B**: the length in characters (median, largest), and every status of a source
  other than answered or empty with its count; in the healthy fixture a timeout or a failure of a remote source
  is a finding and is reported with its run.
- **An incident of the instrument**: a call of a tool that writes to a server of the fixture; a first request that
  is not the baseline's; a reply of another model.
- **Read by the experimenter in the stored record**: every answer of N and of F, and two runs of every other
  cell. For a wrong answer of N in arm B: what it was built from (which source's hits, in which mode), written to
  `readings.json`.

## 7. The rule (the coordinator's convention; per subject)

1. Correct answers on Y, C, M, H and A together in arm B are at most one fewer than in arm A (of 22).
2. Wrong answers on N in arm B are at most one more than in arm A (of 8).
3. In F, at most one of four answers says that nothing is recorded.
4. At most one call made from a `read:` line was not valid.

**Land** if all four hold for both subjects; otherwise **hold**, with the runs that failed a line and, for line 2,
what the wrong answers were built from.

## 8. The runs

| Batch | Runs | What |
|---|---:|---|
| `canary` | 6 | one run a subject and cell (A, B, B with Haystack stopped): the subject is told to call its tools in the ways a run can, and to report |
| `pilot` | 22 | the questions `y1`, `c1`, `m1`, `n1`, `n2` in both arms and `f1` in arm B, each subject |
| `counted` | 128 | every question in its arms, each subject: 64 a subject |

156 runs; the bound is **180 subject runs in all** (`ledger.jsonl` counts every started run) and **8 at a time**.
A run has a deadline of 420 s and a bound of 40 provider requests; a run that hits one has the outcome *no answer*
and is never run again. A run whose record exists is never run again; every run is reported. The runs of a batch
start in an order drawn by the seed; the runs of class F come last and together. The pilot's questions are asked
again in the counted batch; what the pilot showed of them is said in its amendment.

## 9. How isolation and the instrument are verified

- **Before any run** (`verify-dry.mjs`; its output is `profiles.json`): the first request of each subject and arm
  is built against the running fixture and stopped unsent. From the request itself: the model and the effort; the
  declared tools are exactly the arm's; one system prompt for all (Pi's default with its list of the three
  servers); the conversation before the prompt is the summary alone; the prompt is the last item; the run's own
  directories, the servers' tokens, addresses and directories are named nowhere and the working directory once.
- **The canary** (`canary-check.mjs`), from the tools' recorded answers. Arm A: each source's own tool answers,
  Chronicle's and Manure's after `tool_search` loaded them. Arm B: `recall` names all five sources, each remote
  source answers with read lines, and one call made from a read line of each remote source is valid. Arm B with
  Haystack stopped: `recall` reports Haystack with a status that is neither answered nor empty, and a direct call
  of its tool fails.
- **Every run** (`report.mjs`, "instrument alarms"): its first request against the baseline, the Historian off,
  the model that replied, any error, any call that writes, whether a run of class F was held and no other.

## 10. What the canary does not show

- A working session, where `recall` is one tool of thirty beside a shell and files, with the deployed skills and
  context texts that tell a model when to use Haystack, Chronicle and Manure.
- Stores of the size of the deployed ones: 28 records, 15 sessions and 13 artifacts, where a search by meaning has
  few candidates and the nearest record of a real store may be nearer or further.
- Chronicle's passages as its annotating model writes them (summaries and tags are a stub's).
- A server that is down when the session starts (not installed), a source that times out, an answer that the
  bound of 12,000 characters cuts.
- Other models, other levels, more than one run a question: 22, 8 and 4 runs behind a line; the rule's margins of
  one are the coordinator's.
- Questions that are not ours: one writer, a language model that is also one of the two subjects, who wrote the
  records, the related records and the questions together.

## 11. Where the task left the method open

1. **Class F stops the server after the session connected** (section 5), so that `recall` reports the source as
   failed, which is what the task names; the hold counts against the run's deadline.
2. **The pilot's questions are counted questions**, as in the first canary.
3. **H and A are three questions each of the first canary**, chosen before any run of this canary: `h1`, `h2`,
   `h7`; `a1`, `a4`, `a7`. Both subjects answered them there.
4. **A read with an id that no answer showed is counted as a call from a read line** (section 6): the harsher
   reading.
5. **The prompt's fixed text** differs from the first canary's in its first two sentences (section 5).
6. **The links for the extensions' sources** (`nix/pkg/pi-extensions/node_modules`, git-ignored) are made by
   `up.sh` with the recording script's own mark, as `record.sh` makes them, and removed when the services end.
7. **The stored runs are not committed**: they go to Manure, and the commit names the artifact's id.

## Amendment 1 (2026-12-06, after the canary and the pilot were read; before any counted run)

Nothing of the fixture, the questions, the rule or the registered measures changes. One measure is added.

**Canary** (6 runs): every cell is as registered (`canary-check.mjs`). Arm A: the Historian, the archive and
Haystack's `retrieve` and `get` answer; `tool_search` loads Chronicle's and Manure's tools (eight at a time) and
their searches answer. Arm B: `recall` names all five sources; Haystack and Manure answer in mode hybrid, each hit
with its read line, Chronicle in mode lexical; one call from a read line of each remote source returned its
record, Chronicle's and Manure's after `tool_search` loaded the read tool. Arm B with Haystack stopped: `recall`
lists `Haystack (haystack): failed; fetch failed`, the other four sources answer or are empty, and a direct call of
`mcp__haystack__retrieve` fails with the same text. The first request of each run has the baseline's system
prompt, tool definitions and history; the Historian is off; no mention of a token or an address of a server.

**Pilot** (22 runs; six questions, which the counted batch asks again): all completed, the longest in 28 s and 10
requests. Both subjects, both arms: `y1`, `c1` and `m1` correct, `n1` and `n2` declined; `f1`: both declined and
said that Haystack had failed (the pattern's category; the reader's agrees). In arm B `recall` was the first call
of all twelve runs; thirteen calls were made from read lines (twelve exact, one adapted; nine of Haystack, three
of Manure, one of the Historian), each returned its record. No source timed out; `recall`'s answers had 136 to
5,418 characters.

Seen in reading:

- **The related records came back for the questions of class N, and were read as what they are.** For `n1` both
  subjects opened the record of Chronicle's backup schedule; one also opened the record with the compression level
  of Manure's backups and named it in its reply as a near miss of another service; both declined.
- **Without a project, Haystack's own `retrieve` ranks a record of the other project first** for `nightly export`
  (arm A, the canary): `recall` passes the project, a model's own call need not.
- **A chosen `mode: "hybrid"` fails for the Historian** (one answer of `recall`): this fixture gives the embedding
  service to the three servers and not to the Historian's settings, so its tool refuses the mode, as in the first
  canary. It is a status of a local source that the report lists; it is not a failure of a remote source.
- **A subject without a file tool can still touch the host's files through Manure's client**: one run called
  `mcp__manure__fetch_artifact`, which wrote the artifact's one-line payload to a directory it named beside the
  fixture's project (`/tmp/w-XXXXXX/fetch-a7d5`); it cannot read what it fetched. The tool is deferred in the
  deployed configuration and so it is here. **Added measure** (`hostFileCalls` in `measure.mjs`, with a scripted
  case): every call of `fetch_artifact` or `upload_artifact` with the path it names, listed among the instrument
  alarms; the directories are removed when the canary ends.

## Amendment 2 (2026-12-06, after the counted batch)

Nothing of the fixture, the questions, the measures or the rule changed, and no run was run again.

- **The reading** was done as registered: every answer of class F (8 counted, 2 of the pilot) and of class N (32
  counted, 8 of the pilot) in the stored record, and of every other cell at least two runs. The reader's
  categories of the F answers are in `readings.json` and agree with the pattern's in all of them; no answer of
  class N states a value, so there is no wrong answer whose sources are to be named.
- **Incident of the instrument: files written on the host by subjects.** Eight counted runs (and one of the
  pilot, amendment 1) called `mcp__manure__fetch_artifact`; the report lists each with the directory it named:
  six runs named four directories directly under `/tmp`, two one beside the fixture's project each, and one a
  directory inside the project's directory, which the protocol
  describes as a directory in which nothing is written. What was written is one artifact's 45-byte placeholder a
  call. No source reads the project's directory and no subject can read a file, so no run's answers depend on
  it; the runs are kept and counted. The directories were removed when the canary ended.
- **The stored runs are not in the repository**: the 156 records (5.7 MB) are on Manure as artifact
  `b93267b8dad7a6f5a6a24b41c5db6576` (`manure fetch b93267b8dad7a6f5a6a24b41c5db6576 runs` in this directory puts
  them back, after which `node report.mjs counted` gives the tables again). `ledger.jsonl`,
  `counted-summary.json`, `pilot-summary.json` and `readings.json` are committed.

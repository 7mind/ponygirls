# Unit `usage-stats`: quantitative use of Haystack, Manure and Chronicle in the local Pi session logs

Marks: **(O)** observed (the table of `tables.md` or the script is named), **(I)** inferred, **(U)** unknown.
All numbers come from `./run.sh` in this directory (`units/usage-stats/`); section names such as "3c" refer to
`tables.md`, which that script regenerates.

## 1. Scope and method

Read: the brief, `data/extract_events.py`, `data/{sessions,events,users}.jsonl`, `data/haystack-all.json`, and,
for option and subcommand names only, `haystack/cli/src/args.ts`, `manure/manure/cli.py`,
`chronicle/cli/src/help.ts`. Ran: Python scripts only (no CLI of the three services, no build, no test).

Scripts (all beside this report):

| script | what it does |
|---|---|
| `rescan.py` | second read-only pass over the 1,035 logs that matter (every main session, every log with an event): tool-call ordinal and model of each event, model mix of each session, and a body-free summary of every MCP `put` (needed because `events.jsonl` cuts 263 of 321 `put` arguments). Output `positions.jsonl`, `puts.jsonl` |
| `clilex.py` | shell lexer and classifier of CLI invocations (question 2) |
| `ops.py`, `hayflow.py`, `tprelude.py` | unified list of real operations; flow attribution of Haystack operations |
| `tables1.py`, `tables3.py`, `tables3b.py`, `tables4.py` | questions 1–2, 3, 3 (addenda), 4–6 |
| `baselines.py` | question 7 |
| `run.sh` | runs all of the above and writes `tables.md` (counts only). `positions.jsonl`, `puts.jsonl` and `private-outside-uses.txt` hold keys, tags and queries: private, they stay in this directory |

Definitions used everywhere:

- **Real main session**: a main session with at least one model and no model of the scripted test provider.
  154 of the 459 main logs are such test sessions in temporary directories; 305 remain. **(O, 1a)**
- **Real use**: an MCP call of the service, or a real CLI invocation (rule in 2.2). **Data use** leaves out
  `whoami`, `health`, `pending`, session status and the like.
- **Position**: tool-call ordinal of the call divided by the number of tool calls of the session.
- **Working directory**: "this repository" (the repository and its worktrees), its parent directory (57 main
  sessions were started there and may work on any repository below it), "employer work tree", "sibling
  repository A–D", "other".

Not done: no reading of episodes (unit `usage-episodes`); roles of reads come from mechanical rules; CLI
commands inside scripts written to a file and run later are invisible (131 events hold such text and are not
counted); the outcome of a CLI call is known only as the output of the whole shell command.

## 2. Findings

### 2.1 Adoption (question 1)

Sessions with data use **(O, 1b)**:

| service | real main (n=305) | via MCP | via CLI | a write | main with ≥ 50 tool calls (n=229) | subagent (n=10,775) |
|---|---|---|---|---|---|---|
| Haystack | 169 (55.4%) | 168 | 36 | 121 (39.7%) | 163 (71.2%) | 41 (0.4%) |
| Manure | 62 (20.3%) | 21 | 54 | 61 (20.0%) | 61 (26.6%) | 27 (0.3%) |
| Chronicle | 19 (6.2%); 19 of the 216 whose prompt named the server (8.8%) | 19 | 0 | none (read-only) | 19 (8.3%) | 0 |

All 305 real main sessions had the Haystack and Manure prose and both servers named in the system prompt, so
"restricted to sessions with the prose" changes nothing; the 154 logs without prose are the test sessions.
132 real main sessions used none of the three. **(O, 1a, 1b)**

By week of session start (real main sessions, data use) **(O, 1c)**:

| ISO week | sessions | Haystack | Manure | Chronicle | Chronicle named in prompt |
|---|---|---|---|---|---|
| W43 | 40 | 14 (35%) | 0 | 0 | 1 |
| W44 | 46 | 25 (54%) | 0 | 0 | 0 |
| W45 | 75 | 34 (45%) | 6 (8%) | 3 (4%) | 71 |
| W46 | 52 | 25 (48%) | 8 (15%) | 4 (8%) | 52 |
| W47 | 39 | 22 (56%) | 17 (44%) | 5 (13%) | 39 |
| W48 | 29 | 27 (93%) | 17 (59%) | 2 (7%) | 29 |
| W49 | 24 | 22 (92%) | 14 (58%) | 5 (21%) | 24 |

Operations of main sessions move from MCP to the CLI: Haystack CLI data operations were 0 until W46 and
113 / 170 / 112 in W47 / W48 / W49 against 454 / 414 / 178 MCP calls; Manure CLI operations exceed MCP calls
from W47 on (224 against 36). **(O, 1c second table)**

By working directory **(O, 1d)**:

| working directory | sessions | Haystack | Manure | Chronicle |
|---|---|---|---|---|
| this repository | 118 | 68 (58%) | 35 (30%) | 2 (2%) |
| employer work tree | 58 | 42 (72%) | 22 (38%) | 13 (22%) |
| parent directory of this repository | 57 | 24 (42%) | 3 (5%) | 1 (2%) |
| sibling repository A | 34 | 15 (44%) | 0 | 2 (6%) |
| sibling repository B | 20 | 8 (40%) | 0 | 0 |
| other (three groups) | 18 | 12 | 2 | 1 |
| **all except this repository** | 187 | 101 (54%) | 27 (14%) | 17 (9%) |

Use is therefore not an artefact of developing the services here: outside this repository the shares are
about the same for Haystack and higher for Chronicle. **(O)**

By model family (dominant model by assistant messages; sessions with ≥ 50 tool calls, two periods, to
separate the family from the period) **(O, 1f)**:

| period | family | sessions | Haystack | Manure | Chronicle |
|---|---|---|---|---|---|
| W43–W46 | GPT | 129 | 60% | 8% | 5% |
| W43–W46 | Claude | 18 | 89% | 11% | 6% |
| W47–W49 | GPT | 41 | 73% | 44% | 10% |
| W47–W49 | Claude | 40 | 98% | 75% | 20% |

In both periods Claude-family sessions use each service more often than GPT-family sessions. Subagents:
data use of any of the three in GPT 14 of 6,402 sessions, Claude 49 of 3,297, other families 1 of 1,076. **(O, 1e)**

### 2.2 The `cli` events (question 2)

Rule (`clilex.py`): the shell text is split into simple commands (quotes, `$(…)`, heredoc bodies and
redirections handled; environment assignments and wrappers such as `timeout`, `env -u`, `time` stripped). An
**invocation** is a simple command whose command word is `haystack`, `manure` or `chronicle`. It is **real**
when the command word is the bare name or the installed profile path, the URL (option or environment, with
shell variables of the same command resolved) is not a loopback address, it is not a help or version request,
the first positional word is a subcommand of that CLI, and no token or token file is given on the command.

| | events / invocations |
|---|---|
| `cli` events (pattern matches) | 5,819 |
| events with no command-word invocation (the name is a path, a namespace, a grep pattern, text being written) | 4,053 (70%) |
| command-word invocations | 2,298 |
| — real | **1,864** (Haystack 527 main + 505 subagent; Manure 746 + 83; Chronicle 2 + 1) |
| — help or version | 328 |
| — binary from a build output or the store (development) | 92 |
| — explicit token or token file (tests with other identities) | 7 |
| — not a subcommand | 7 |

**(O, 2a)** No invocation of the installed CLIs against a loopback server was found; local test servers are
driven through development binaries and test scripts. **(O)**

Real invocations by subcommand **(O, 2b)**:

| Haystack | main | subagent | | Manure | main | subagent |
|---|---|---|---|---|---|---|
| get | 293 | 308 | | upload | 397 | 21 |
| put | 100 | 13 | | fetch | 124 | 12 |
| search | 61 | 133 | | delete | 60 | 2 |
| whoami | 30 | 2 | | whoami | 59 | 11 |
| pending | 20 | 14 | | info | 59 | 4 |
| retrieve | 12 | 30 | | list | 34 | 3 |
| health, values, history, analyze | 11 | 5 | | search | 13 | 30 |

Chronicle: `session-status` 2, `whoami` 1; no data read through the CLI. 56% of the real Haystack CLI
invocations of main sessions and 72% of Manure's were made outside this repository. Help lookups: Haystack
188 in 72 sessions, Manure 119 in 40, Chronicle 21 in 8. 126 of 527 Haystack and 265 of 746 Manure
invocations of main sessions carried the service URL explicitly (`--url`, or `<SERVICE>_URL=` before the
command). **(O, 2b)** The shell of those sessions did not have the URL configured, or the agent did not
trust that it had. **(I)**

### 2.3 Haystack (question 3)

Operations **(O, 3a)**:

| tool | MCP calls (main) | errors | real CLI, main | real CLI, subagent |
|---|---|---|---|---|
| get | 1,647 | 243 | 293 | 308 |
| search | 1,119 | 10 | 61 | 133 |
| put | 321 | 35 | 100 | 13 |
| retrieve | 189 | 4 | 12 | 30 |

**The key numbers (flows)** **(O, 3h; attribution rule in `hayflow.py`)**:

| operations of main sessions | n | skill drafts and evidence | GitHub accounting | outside | unattributed |
|---|---|---|---|---|---|
| writes (MCP and CLI) | 421 | 384 (91.2%) | 34 (8.1%) | **2 (0.5%)** | 1 |
| reads (MCP and CLI) | 3,327 | 3,166 (95.2%) | 78 (2.3%) | 5 keyed reads + 18 recall-like searches = **23 (0.7%)** | 60 more searches |

A read counts as prescribed by its key or by a marker in its query (2,407), or because the nearest Haystack
operation of a known flow lies within 40 tool calls (771), or, for keys in shell variables, by the only flow of
the session (66). The 78 unattributed reads are free-text searches far from any write; 58 of them are restricted
to the prescribed project and sit late in the session, and their wording (lists of topic words joined by
`OR`) is that of the overlap searches. Upper bound for reads outside the flows, counting all of them: 83
(2.5%). Subagents: 13 writes and 461 of 473 reads belong to the skill flow. **(O; the last judgement I)**

Sessions with any use outside the two flows: 11 main sessions (3.6%) by the mechanical rule. Read one by
one from `private-outside-uses.txt` **(I)**:

| what | sessions | neutral description |
|---|---|---|
| recall at the start of a task | 6 | one to three searches or retrieves on the subject of the task within the first 50 tool calls (topic terms, two numeric identifiers, a runbook-like question); the store held only skill drafts, so nothing relevant could come back; three of these sessions also asked Chronicle |
| recall followed by a write | 1 | two searches, then a document of type `decision` in a second project recording a standing direction of the owner; read back; updated once. The only write outside the flows in six weeks |
| ambiguous | 2 | one topical `OR` search early in the session inside the prescribed project |
| service development and this review | 2 | searches testing the search itself; the corpus counts of the brief |

`put` through MCP (n = 321) **(O, 3b, 3c, 3k, 3l)**:

| aspect | value |
|---|---|
| document type | skill-draft 286, fact 19, github-pr 10, github-issue 3, decision 2, github-artifact 1 |
| type against key | 16 documents under `github-issue-…` keys and 3 under `github-pr-…` keys carry type `fact`; one carries `github-artifact` |
| project | the prescribed project 319, another project 2 |
| creation / update | 253 creations (34 failed), 68 updates (1 failed); 217 distinct keys written |
| status, importance, attention | `actual` and `required` in 283 of 286 successful puts; importance low 202, medium 81 |
| document size | median 9,306 characters, 90th percentile 15,779, maximum 29,568 |
| request ID | UUID version 7 in all 321 |
| `fields` | 199 distinct top-level names; none contains `session`; `host` in 10 puts. Every successful put has a `…provenance` field, an object in 179, with free member names (`parent_review` 95, `analysis_task` 75, `analysis_agent` 67, `installation` 39, 12 more); a member naming a session in 3 puts, a host in 0, a path or repository in 4 |
| tags | 413 distinct tags in 1,308 uses; 214 used once |

Faults of `put` **(O, 3c)**:

| fault text | n | seen |
|---|---|---|
| `error invalid-document: invalid document` (no detail) | 28 | 2026-11-05 to 2026-11-26 |
| `error invalid-document: document.links[0] must be a [type, target] pair` | 5 | 2026-10-23 to 2026-11-01 |
| transport (HTTP 502, fetch failed) | 2 | |

- 33 of the 35 failed puts had a non-empty `links`; 15 of the 286 successful puts have one.
- After an invalid-document fault, 29 of 33 retries **dropped all links**, 4 corrected them; 34 of 35 next
  attempts succeeded, 33 with a new request ID, 1 with the old one.
- The first put of a session failed in 19 of 97 sessions (19.6%); never more than one failure before the
  first success; no session ended without a success.
- CLI puts: 113 (100 main, 13 subagent), 112 of them skill drafts; 94 pass `--request-id`.

`get` through MCP (n = 1,647) **(O, 3d)**:

| role (mechanical rule) | n | share | not-found |
|---|---|---|---|
| no write within 60 tool calls (review or inspection of stored drafts) | 693 | 42.1% | 34 |
| another key, a write follows within 60 tool calls (inspection of overlap candidates) | 403 | 24.5% | 17 |
| same key before own write, answered not-found (**existence probe**) | 184 | 11.2% | 184 |
| read of a named revision | 177 | 10.7% | 1 |
| read-back after own write | 102 | 6.2% | 1 |
| same key before own write, found (read-modify-write) | 88 | 5.3% | 0 |

Errors: not-found 237 (14.4%), transport 6. Yes, `not-found` is used as an existence probe: 199 of 253
creations (78.7%) were preceded by a `get` of the same key. Reads that belong to a read-modify-write or a
create of the same key (probe, read-modify-write, read-back) are 374 (22.7%); all other reads are of the
agent's own flow material (689 of the 693 "no write nearby" gets are skill-draft keys), not recall of
knowledge for the task at hand. **(O; the last clause I)**

`search` and `retrieve` through MCP **(O, 3e, 3f)**:

| | search (1,119) | retrieve (189) |
|---|---|---|
| `type:` (always `skill-draft`, once `github-pr`) | 468 | 0 |
| `project:` inside the query / `project` argument | 75 / 998 | 0 / 174 |
| `tag:` | 24 | 0 |
| `status:` or `archived:` | 30 | 0 |
| `field[...]`, links, importance, attention | 0 | 0 |
| free text | 1,040 | 189 |
| Boolean operators / quoted phrases | 747 / 652 | — |
| no attribute at all (free text only) | 599 (54%) | 189 |
| empty result | 166 (14.8%) | 25 (13.2%) |
| a Haystack write follows within 60 tool calls | 458 (40.9%) | 107 (56.6%) |
| position: first tenth / middle / last tenth | 17% / 74% / 9% | 24% / 66% / 10% |
| within the first 25 tool calls of the session | 34 | 6 |

`retrieve` modes: default 140, lexical 27, semantic 14, hybrid 8. Fields are never queried. `get` and `put`
sit in the middle as well (74% and 70%); 16.5% of puts fall in the last tenth; 22 main sessions (7.2%) have
any Haystack read within their first 25 tool calls. Per session: median 11 operations, 90th percentile 60;
121 sessions write, 48 only read; 163 touch the skill flow, 18 the GitHub flow. **(O, 3f, 3i)**

`tool_search` **(O, 3g, 3j)**: 724 searches name Haystack (one per 4.5 MCP calls).

| outcome | n |
|---|---|
| loaded a Haystack tool, first attempt of the session | 162 |
| loaded a Haystack tool, some were loaded before | 91 |
| loaded **no** Haystack tool although some were loaded before (other servers' tools arrived instead) | 432 |
| loaded no Haystack tool, first attempt | 39 |

Before the first Haystack call: median 1 search, maximum 3; 11 sessions needed two or more. Four sessions
searched for Haystack and never called it (three never got a Haystack tool). One search usually loads a
subset: all four tools in 44 of 253 loading searches, `search` alone in 59, `get` alone in 41. Over the
whole period `retrieve` was ever loaded in 53 of 168 sessions with MCP use (31.5%), and 79 sessions ran
free-text `search` without ever having `retrieve`. In sessions started in W48–W49 the picture differs: 12 of
65 searches loaded no Haystack tool and `retrieve` was loaded in 47 of 48 sessions. **(O; that a harness
change caused it: I)**

### 2.4 Manure (question 4)

**(O, 4a–4c)** Uploads: 527 (MCP 109 in 18 sessions, CLI 397 in main and 21 in subagent sessions); 60 main
and 16 subagent sessions uploaded.

| route | uploads | access | name | tags | project path | hostname | expiry | none of tags, path, hostname |
|---|---|---|---|---|---|---|---|---|
| MCP, main | 109 | public 107, internal 2 | 99% | 45% | 21% | 5% | 25% | 55% |
| CLI, main | 397 | public 379, internal 18 | 88% | 44% | 3% | 0% | 19% | 56% |
| CLI, subagent | 21 | public 21 | 86% | 43% | 0% | 0% | 67% | 57% |
| all | 527 | public 507 (96%), external 0 | 90% | 44% | 6% | 1% | 22% | 56% |

- Source: Markdown file 245, directory at least 38 (63 more paths without extension no longer exist), HTML
  22, image 12, other files 5; 142 CLI paths are shell variables.
- Errors: MCP 11 of 109 (`source-changed` 8, `unavailable` 3); CLI output shows `unavailable` in 15 uploads
  and other codes in 6 (lower bound). 107 CLI uploads pass `--fresh`; 70 deletions in 20 sessions: reports
  are republished and the old copy removed.
- Three sessions hold 38.5% of all uploads; the median uploading session uploads twice.
- Reads (373): 260 follow the session's own upload within 15 tool calls (a check of the upload); 63 read an
  artifact otherwise; 50 are catalogue searches or listings, in 22 sessions, 32 of them by subagents.
  Searches (54) use free text 47 times, `mode:` 31, `tag:` 5, `project:` 1, `hostname:` 0. Three main
  sessions read Manure within their first 25 tool calls.

### 2.5 Chronicle (question 5)

**(O, 5a)** 74 MCP calls in 19 main sessions; no data read through the CLI.

| aspect | value |
|---|---|
| calls by tool | search_sessions 58, get_messages 7, read_message_context 3, get_session 3, get_chunks 2, list_facets 1; search_tags, related_sessions, ingest_status, whoami 0 |
| search mode | lexical 48, hybrid 8, semantic 2 |
| filters | none at all 33 (57%); `after` 14, `project` 13, `before` 3; `tags`, `branch`, `sessionIds`, `producerSessionIds` 0 |
| query | a quoted phrase in 34 (59%) |
| results | empty 15 (26%); 20,000 characters or more, at an output limit, 14 (24%) |
| errors | search `unavailable` 2 and `mcp-result-limit` 1; get_session `mcp-result-limit` 1 and `not-found` 1 |
| depth | 6 of 19 sessions went past search into a transcript; median 2 searches per session |
| position | first tenth 42%, middle 54%, last tenth 4%; 26 calls in 8 sessions within the first 25 tool calls |
| working directory | employer work tree 13 sessions (68%), sibling A 2, this repository 2 (11%), parent 1, other 1 |

Chronicle is used as memory in other work, not as a development target, and it is the only one of the
three that agents consult early in a session, with no prose in AGENTS.md at all. Recall of the own session
after a compaction (the purpose of `producerSessionIds`) does not occur. **(O)**

### 2.6 Subagents (question 6)

**(O, 6)** No MCP calls (fact F8 holds), but real CLI use exists:

| service | invocations | sessions (of 10,775) | governing main sessions | in this repository / elsewhere | what for |
|---|---|---|---|---|---|
| Haystack | 505 | 41 (0.4%) | 10 | 16 / 25 | reading stored skill drafts for overlap (get 308, search 133, retrieve 30), 13 puts of new drafts; 474 of 486 data operations are the skill flow |
| Manure | 83 | 27 (0.3%) | 5 | 18 / 9 | publishing a report (upload 21), finding and fetching earlier artifacts (search 30, fetch 12) |
| Chronicle | 1 | 1 | 1 | 1 / 0 | a status check |

All ten governing sessions of the Haystack-using subagents used Haystack themselves: the parent delegated
its own skill-draft work with CLI instructions in the task text. Subagent sessions with data use by week of start, W46 to W49: 1, 12,
36, 15; none earlier. In 40 of 69 (session, service) pairs the first thing the subagent did with the
CLI was a help lookup. 938 subagent sessions had the AGENTS.md prose in their system prompt and none had a
server named there: the prose describes MCP tools those sessions do not have; 8 of them used the Haystack
CLI, 2 the Manure CLI. **(O)**

### 2.7 Baselines (question 7)

`baselines.py` prints these for the whole period and for sessions started in the last two ISO weeks
(W48–W49) **(O)**:

| metric | whole period | W48–W49 | direction wanted |
|---|---|---|---|
| M1 main sessions (≥ 50 tool calls) with a Haystack write outside the prescribed flows | 1 of 229 (0.4%) | 0 of 50 | up |
| M2 … with any Haystack use outside the flows (write, keyed read, recall-like search) | 9 of 229 (3.9%) | 1 of 50 | up |
| M3 Haystack writes outside the flows | 2 of 421 (0.5%) | 0 of 116 | up |
| M4 distinct document types in successful MCP puts | 6 | 1 | up, without type drift |
| M5 main sessions (≥ 50 tool calls) with a memory read of any of the three within the first 25 tool calls | 26 of 229 (11.4%) | 9 of 50 (18%) | up |
| M6 sessions whose first MCP `put` failed / all failed puts | 19 of 97 (19.6%) / 35 of 321 (10.9%) | 1 of 17 / 3 of 39 | down |
| M7 MCP `get` answered not-found | 237 of 1,647 (14.4%) | 29 of 189 (15.3%) | down |
| M8 successful puts with a provenance-like field name / with a session | 48 of 286 (16.8%) / 0 | 7 of 36 / 0 | up |
| M9 Manure uploads with tags, project path or hostname / with a project path | 223 of 506 (44.1%) / 33 (6.5%) | 131 of 172 (76%) / 5 (2.9%) | up |
| M10 main sessions (≥ 50 tool calls, server named) with Chronicle use / searches with a filter | 19 of 171 (11.1%) / 25 of 58 (43%) | 7 of 50 / 8 of 20 | up |
| M11 `tool_search` naming Haystack that loads no Haystack tool / sessions with `retrieve` loaded | 471 of 724 (65.1%) / 53 of 168 | 12 of 65 / 47 of 48 | down / up |
| M12 subagent sessions with real data use of any of the three | 64 of 10,775 (0.6%) | 51 of 4,366 (1.2%) | up |

## 3. Problems, ranked by how much they limit use as memory

1. **Haystack is used often and for two things only.** 55% of real main sessions use it (92% in the last two
   weeks), yet 99.5% of writes and at least 97.5% of reads belong to the two prescribed flows; one session in
   six weeks stored anything else. Underuse is narrowness, not rarity: the write habit exists and fires in
   121 sessions. **(O)**
2. **Recall finds nothing, so it is not reinforced.** Seven sessions tried Haystack as memory for the task;
   the store held skill drafts only. Agents that want to recall go to Chronicle; 11.4% of the larger sessions
   read any memory within their first 25 tool calls. **(O; the causal link I)**
3. **Links are being trained away.** 33 of 35 failed puts carried links, 28 faults gave no detail, 29 of 33
   retries deleted the links; 5% of successful puts have any. **(O)**
4. **No standard provenance.** No Haystack document names a session at top level; provenance objects use 16
   or more member names; Manure uploads carry a project path in 6%, a hostname in 1%, no metadata in 56%.
   What the agent must type by hand is not typed. **(O; last sentence I)**
5. **Types drift.** GitHub records are stored as `fact` in 19 of 33 puts of that flow, so `type:` queries
   miss them. **(O)**
6. **A creation costs two calls and an error**: 79% are preceded by a `get` answering not-found. **(O)**
7. **Tool loading hid `retrieve` and wasted calls** until W47 (65% of the Haystack `tool_search` calls
   loaded other servers' tools; two thirds of the sessions never had `retrieve`). W48–W49 look repaired. **(O)**
8. **Subagents are outside**: 0.6% use any of the three, on CLI instructions from the parent, usually
   beginning with `--help`; 938 received prose about MCP tools they lack. **(O)**
9. **Use is moving to the CLI** (39% of Haystack operations of main sessions in W49, 79% of Manure
   uploads) while the prose describes MCP tools. **(O)**
10. **Chronicle and Manure searches are unscoped**: Chronicle never by tags or own session, 26% empty, 24%
    cut at an output limit; Manure `tag:` in 5 of 54 searches. 96% of uploads are public. **(O)**

## 4. Proposals, ranked (what the numbers call for, and the check of each)

| # | change and surface | expected effect | cost, risk, options | check |
|---|---|---|---|---|
| 1 | Keep `run.sh` as the acceptance measurement: rerun `data/extract_events.py` and `run.sh` two and four weeks after any change. | A before and after for every other proposal. | Half a day. `hayflow.py` must learn each new type, or new uses count as "other" (which M1–M3 count as success). | Table 2.7. |
| 2 | `put` faults always name the member and the expected shape (as before 2026-11-05), and the `put` description holds one complete example with a link (`DocumentCodec.scala`, `Mcp.scala`; unit `haystack-server`). | M6 from 19.6% to under 5%; documents with links from 5% up. | Small. Option: also accept `{type, target}` objects (lenient, two shapes to maintain). I would fix the message first. | M6, M6b, links share (3c). |
| 3 | Provenance filled by tooling: Manure CLI and MCP default `project_path` and `hostname` (flag to suppress); Haystack gets one `fields.provenance` shape (`session_id`, `project_path`, `hostname`, `harness`) filled by the harness or CLI from `PI_SESSION_ID` and the working directory. | M9b from 6.5% and M8b from 0 to above 90%; records of the three services join by session. | Medium; privacy is question 3. The cheap option, asking in prose, will not work on the evidence of problem 4. | M8, M8b, M9b. |
| 4 | Prose: a write trigger beyond the two flows, attached to the moment that already works (the end-of-task step that yields skill drafts), and a read trigger (before starting on a subject, `retrieve` it). Text: `haystack-prose`; type catalogue: `haystack-types`. | M1 (0.4%) and M2 (3.9%) to tens of percent; M5 from 11% up. Reads stay unrewarding until writes exist, so M1 moves first. | Low; noise documents, bounded by the catalogue and `human-attention`. | M1–M5. |
| 5 | Creation without a probe: the `put` description says `expected_revision` 0 is the existence test; the conflict fault returns the current revision. | M7 from 14% to under 5%; about 200 calls saved in six weeks. | Small. | M7; creations preceded by a get (3d). |
| 6 | Subagents: a five-line CLI card passed on delegation, or the MCP tools on the subagent allow-list; no MCP prose where the tools are absent (unit `harness`). | Help-first share (58%) down; M12 up. | Card: low. Allow-list: tool definitions in 10,000 sessions. | M12; table 6. |
| 7 | `tool_search` keeps loading all tools of a server on a hit; the prose says when `retrieve` replaces free-text `search`. | The 599 attribute-free `search` calls move to `retrieve`; fewer empty results (15%). | Low. | M11, M11b; 3e. |
| 8 | Chronicle prose (none exists): triggers (start of a task on a known subject; after compaction, own session by `producerSessionIds`; "was this decided before"), and "start with `limit` 5 and a date or project" (unit `chronicle`). | M10 from 11% up; filtered searches from 43% up; fewer cut results. | Low. | M10, M10b; 5a. |
| 9 | Manure prose: search before republishing, tag by subject, default expiry for drafts (unit `manure`). | Catalogue searches in more than 22 sessions; M9 up. | Low. | M9; 4c. |

## 5. Open questions for the owner

1. Is the target "Haystack is written to outside the two flows in a set share of larger sessions"? If so,
   which share for M1 (now 0.4%) counts as success after four weeks?
2. Should the prose be written for the CLI as much as for MCP? Use has been moving there since W47, and
   subagents have nothing else.
3. May session ID, project path and hostname be attached automatically to Haystack documents and Manure
   artifacts that other users of the shared instance can read?
4. Is public access the intended default for Manure (96% of uploads), or a habit to correct in the prose?

Seen for other units, one line each: the deployed `put` fault text lost its detail between 2026-11-01 and
2026-11-05 (`haystack-server`); `tool_search` behaviour changed around W48 (`harness`); explicit URLs on a
quarter to a third of CLI invocations suggest an incomplete shell environment (`harness`); the corpus at
rest (F1) and the logs agree on `fact` being used for GitHub records (`haystack-types`).

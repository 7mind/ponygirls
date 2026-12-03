# Unit `haystack-types`: corpus audit, state-keeping flows, and a catalogue of artifact types

Reviewer: subagent of the memory-tools review, 2026-12-03, repository copy at `a51164ae8`.
Evidence marks: **[O]** observed (source given), **[I]** inferred (reasoning given), **[U]** unknown.
Paths without a root are relative to the repository. `data/` is the review's data directory.

## 1. Scope and method

Read and ran:

- The corpus: `data/haystack-all.json` (512 summaries); all 43 documents that are not skill drafts, in full
  (`haystack get <key> --json`); 30 skill drafts in full (17 current, 13 archived, October to December, 12
  amendments); the `disposition` of all 219 retired drafts; about 60 read-only `haystack search … --all`
  counts with `exists[...]` and `field[...]` predicates for field frequencies over the whole corpus;
  `haystack values` and two members of `haystack whoami`.
- Docs: `haystack/docs/model.md`, `github-accounting.md`, `field-presentation.md`, `decisions.md`,
  `query.md`, `browsing.md`. Code only where a claim needed it: `Mcp.scala` (tool arguments), four files of
  `haystack/web/src/` (views, type lists), `domain/GithubIdentity.scala` (head and callers).
- Prose as data: the `context` block in `nix/hm/haystack.nix:194-330`, the rendered AGENTS.md, the 34
  installed skills (keyword scan; passages on registers, state logs and journals in four of them), and the
  READMEs of the four named extensions (head and storage passages).
- `data/writes.jsonl` (100,482 writes, 38,834 distinct paths) classified by file name; `data/users.jsonl`
  (3,646 messages, 438 sessions) by keyword, with bounded excerpts read; `data/events.jsonl` for the `type:`
  and `project` values of Haystack MCP calls.

Not done: 439 skill drafts were not read in full (their fields are counted by query); link types are
counted only in the 73 documents read (summaries carry no links); extension source code was not read; no
example document was written to the service, so "passes the validator" is a reading of `model.md`, not a
test. The file-name classes of `writes.jsonl` are pattern matches and overlap.

Scratch copies of the documents read are in `units/haystack-types/scratch/` (private content; delete after the
review). Length: about 7,000 words without the thirteen JSON examples.

## 2. Findings

### 2.1 De-facto schemas by type

Corpus: 512 items; 507 in the activity namespace, 4 in a test namespace, 1 in one other project. `status`
has two values in use (`actual`, `archived`), `importance` four (`low`, `medium`, `high`, `normal`), `type`
six. **[O]** (`haystack values …`, `data/haystack-all.json`.)

| Type (count) | Key pattern | Members of `fields` (frequency) | Links | Importance / attention |
|---|---|---|---|---|
| `skill-draft` (469; 317 archived) | `skill-draft-<name>` 469/469; amendments: 144 `<base>-amendment-<yyyymmdd>-<slug>`, 32 `…-amendment…` without date, 21 marked only by tag or title | `skill_name` 469, `triggers` 469, `skill` 465 (all typed `md`), `evidence` 462, `rationale` 456, `boundaries` 454, `benefit` 451, `overlap_analysis` 366 or `overlap` 92, `provenance` 230 or `review_provenance` 215, `disposition` 317 (= every archived one), `skill_sha256` 138, `amends` 111, `related_drafts` 70 / `related_keys` 59, `origin` 59 | in 30 read: 4 have links (7 `related`, 3 `amends`) | low 292, medium 175, high 1, `normal` 1; `required` on all 152 current, `cleared` on all 317 archived |
| `github-issue` (8) + 8 typed `fact` | `github-issue-<sha256>` 16/16 | flat members: `provenance` 16, `node_id` 15, `kind` 15, `github_state` 14, `canonical_url` 10 or `url` 5; an account object; `verification`, `reproduction`, `resolution`, `local_resolution_review` in 2-6 each. The documented `fields.github` object: 1 | `related` 1 | medium/low; `required` 15 of 16 |
| `github-pr` (9) + 1 typed `fact` | `github-pr-<sha256>` 10/10 | flat `node_id`, `kind`, `github_state`, `canonical_url` 7 each, `provenance` 8; plus `head_sha` 6, `base_ref`/`head_ref` 5, `authorization` 5, `remaining` 4 (+ `remaining_work` 1), `review` 4, `merged_at` 4, `deployment` / `delivery_observation` / `ci` / `dns` objects 1 each. `fields.github` object: 3 | `related` 2 | medium 8, low 2; `required` 9 of 10 |
| `skill-evidence` (5) + 7 typed `fact` | `skill-evidence-<yyyymmdd>-<slug>` 12/12 | two shapes within one week. Typed `skill-evidence` (5): `for_skill`, `evidence` (md), `overlap`, `boundaries`, `provenance`, `source` 5; `rationale`, `benefit` 4. Typed `fact` (7): `attention_reason` 7, `hypothesis` 5, `not_shown` 5, `for_drafts` 5, `observation` (md) 4, or `evidence_<topic>` md members (3 records, with 1, 3 and 6 of them) | `related` 40, all to drafts or other evidence | low 11, medium 1; `required` 12 |
| `decision` (1) | `direction-<slug>` in the one non-activity project | `statement` (typed `text`, the owner's words), `statement_note`, `stated_by`, `recorded_at`, `what_it_decides_now`, `what_it_sets_as_the_goal`, `how_to_use_this` (md), `issues` (array of external pointers), `provenance` | none | high, `cleared` |
| `fact`, remainder (4) | 32-hex random IDs in a test namespace | `{}`; identical title and description; archived | none | low, `cleared` |

Details that matter for a catalogue:

- **All 26 GitHub keys are correct.** Recomputing SHA-256 of `["github-artifact-v1","github.com",kind,node_id]`
  from the stored members reproduces the key in 26 of 26 records. **[O]** (script over the 26 documents.)
- **The documented `fields.github` object is used in 4 of 26 records**; 22 put the identity at the top level.
  The URL member has three names (`canonical_url` 17, `url` 5, `github.url` 4); the state has two places and
  two spellings (`OPEN`/`MERGED`/`CLOSED` 23, `open` 2); the account object has ten shapes (`id` or `node_id`,
  `database_id` or `rest_id`, or flat `account_*`); `provenance` is a bare enum string in 14, a string with
  prose in 6, an object in 4. **[O]** The doc's own example query `field["/github/state"] = "open"`
  (`haystack/docs/query.md:149`) matches 2 records.
- **`disposition`** is the one consistent lifecycle object: `{decision: "promoted"|"retired", decided_at,
  decided_by, reason}` on 317 of 317 archived drafts (98 promoted, each with `location` and `skill`; 219
  retired). **[O]**
- **Evidence is already split by confidence**: `evidence.observed` in 222 drafts, `evidence.hypothesis` in
  129, `evidence.recurrence` in 68; evidence records carry `not_shown`. **[O]**
- **Provenance is prose.** No record has a session, host or directory member at a fixed path
  (`exists["/session"]`, `/session_id`, `/origin/session`, `/host`, `/hostname`, `/cwd`, `/project_path`:
  0 each). Session IDs occur as text in 2 of 43 non-draft records, subagent and task-run IDs in 19 of the 30
  drafts read; 10 of those 30 cite evidence by a relative path and 5 by an absolute home path. `origin` exists
  on 59 drafts; 4 hold `{repo, branch, commit, path}`. **[O]**
- **External pointers have no home.** Links can target only Haystack keys, so tickets, merge requests on
  another forge and Manure URLs sit in ad-hoc members: `related` (array of strings, 2 PR records), `issues`
  (1), `originating_issue` (1), `requested_by` (1); 15 of 43 non-draft records name such a system. **[O]**
- **PR records double as delivery and follow-up records**: `remaining` work in 5 of 10, deployment or apply
  observations in 3, `authorization` (a pointer to numbered answers of the decision inbox) in 5. **[O]**
- **Tags.** 728 distinct, 454 used once. 441 of 469 drafts carry the tag `skill-draft`, which repeats the
  type. Ticket keys appear in four spellings (upper case with hyphen 7, lower case without hyphen 5, lower
  case with hyphen 3, with a date suffix 4); `tag:` is case-sensitive (`tag:<KEY>` 1 hit, the same key in
  lower case 0). **[O]**
- **Reads.** Of 1,647 MCP `get` calls, 1,582 address skill drafts; 467 `search` calls carry
  `type:skill-draft`, 1 carries another type; 998 of 1,119 searches pass the activity namespace as `project`.
  **[O]** (`data/events.jsonl`.)

### 2.2 Deviations

| # | Deviation | Count | Effect |
|---|---|---|---|
| D1 | GitHub records with `type: fact` | 9 of 26 (8 issues, 1 PR) | invisible in the dashboard's Upstream view, whose query is `type:github-issue OR type:github-pr` (`haystack/web/src/browse-state.ts:15`) **[O]** |
| D2 | Skill-evidence records with `type: fact` | 7 of 12 | `type:skill-evidence` finds 5; only the tag finds all 12 **[O]** |
| D3 | `skill-evidence` is a type no document names | 12 records; the key prefix since 2026-11-27, the type value since 2026-12-03 | grep for `skill-evidence` in the repository: no match in `*.md`, `*.nix`, `*.ts`; agents invented it and its two field shapes **[O]** |
| D4 | GitHub fields not in `fields.github` | 22 of 26 | see 2.1 |
| D5 | Amendments stored as `skill-draft` | 188 of 469 (tag, `amends` or `target`); `amends` member on 111; an `amends` link on few | an amendment is found from its parent only by key prefix or text |
| D6 | `importance: normal` | 1 | outside low/medium/high |
| D7 | Test residue | 4 archived records in a namespace of their own | harmless; no delete endpoint |
| D8 | "Residual: fact items" never written | 42 of 219 retirement reasons name fact items as the home of what was worth keeping; the corpus holds 0 such facts | knowledge judged worth keeping was dropped **[O]** (reasons read from all 219) |

Why D1 and D4 happened **[I]**: the agent prose gives the key rule exactly (`nix/hm/haystack.nix:259`), and
it is followed 26 of 26. It never names the type of an accounting record or `fields.github` (only
`haystack/docs/github-accounting.md:59-62` does), and its one complete example has `"type":"fact"`
(`nix/hm/haystack.nix:227`). For skill drafts it names type, key and three members
(`nix/hm/haystack.nix:311-320`): 469 of 469 follow type and key, 465 the `fields.skill` shape. Agents follow
what the prose states exactly and improvise where it is silent.

### 2.3 Flows that keep semi-structured state

Frequencies are from `data/writes.jsonl` unless noted: writes / distinct paths / main sessions (of 250 main
sessions that wrote any file; 459 in total). **[O]** for the counts; "right home" is my judgement **[I]**.

| Flow | Evidence | Where the state lives today | Right home |
|---|---|---|---|
| F-a. Running state of long work (state, status, lead-state, checkpoint) | 5,374 / 792 / 69. Over 976 state, handover and journal paths: median 2 writes, 80 paths with 10 or more, one with 745; 4 written from more than one governing session. 70 main sessions were compacted, 899 times in total | Markdown under `docs/drafts/`, `debug/`, worktrees and scratch directories | A file. A document rewritten hundreds of times does not fit whole-document CAS with a revision per write. Haystack gets the pointer (handoff) |
| F-b. Handoff to the next session | handover/handoff files 996 / 383 / 15 (most are subagent handovers to a parent). 6 sessions open by naming a handoff or state file; one message asks for "a short prompt" to brief another session | A file whose path the user pastes into the next session | **Haystack `handoff`**: one record per task, found by repository and status without the user carrying the path |
| F-c. Residue of skill review | D8: 42 retirement reasons say "fact items"; the sorting skill names "a fact item" as a destination (`haystack-skills-sort/SKILL.md:98`) | nowhere | **Haystack `fact` / `pitfall`** |
| F-d. "It worked yesterday, why not now" | two explicit messages of that kind; 45 messages in 25 sessions mention an earlier or another session (loose pattern) | the earlier transcript | **Haystack `procedure`** for what was learnt; Chronicle when nothing was recorded |
| F-e. The owner's decisions and directions | "remind me what we decided about <ticket>"; 8 "we agreed / I told you" messages; the one `decision` record was created on the day of that question and carries that ticket as a tag | decision inbox (answered questions, per host, in SQLite: `ponygirls-decisions/README.md:224`), chat | Pending questions: the inbox. A durable outcome: **Haystack `decision`**. A rule for every session: AGENTS.md |
| F-f. Standing instructions | one block of rules pasted as the first message of 4 sessions; "I told you multiple times…"; "you forgot the rule" | AGENTS.md, pasted text, Cuckoo's session rules | AGENTS.md or the project's instruction file. **Not Haystack** as an instruction channel: stored content is data and every user can write it |
| F-g. Merge requests and tickets the agent files outside GitHub | `mr-description.md` 68 / 41 / 40 sessions; `description.proposed.md` 111 / 52 / 52 sessions; against 10 PR records | the forge; local description files | The forge is authoritative. **Haystack `reference`** as the cross-session index, if the owner wants accounting there (question Q2) |
| F-h. Requests to other teams | request/register/inventory/ledger files 339 / 179 / 28; a skill defines the register, its table and its eleven statuses | a register file in the team-notes repository | The repository: people read it and the user sends from it. Haystack gets at most a `todo` to check a reply |
| F-i. Investigations | incident/diagnosis files 180 / 115 / 13; reproduction, root-cause or resolution members inside 8 of 26 GitHub records | files; inside the accounting record | A defect in someone's product: the issue tracker. What was learnt locally: **Haystack `investigation`** |
| F-j. Experiments and measurements | report/findings/review files 3,326 / 2,243 / 60; evidence/validation/result files 1,500 / 1,047 / 58 | files; Manure for some | The report: Manure or the repository. **Haystack `experiment`**: an index card with result and pointer |
| F-k. Skill candidates and evidence | 485 / 298 / 57 local files beside the drafts; evidence files cited by local path | Haystack plus local files | Haystack (exists); the evidence needs a durable pointer |
| F-l. Plans, designs, specifications, contracts | 2,232 / 1,101 / 50; plan/todo/open-questions 1,276 / 479 / 38 | `docs/drafts/` | The repository; Manure for review. Not Haystack |
| F-m. Journals | `journal.md` 260 writes / 28 paths (7 sessions); Historian keeps a project notebook and can upload it to Chronicle | Historian, files | Harness and Chronicle. Not Haystack |
| F-n. Session summaries | n/a | Chronicle (summaries, tags) | Chronicle. Not Haystack |
| F-o. Objectives and session rules | n/a | Cuckoo (session entries) | Harness. Not Haystack |
| F-p. Hosts, endpoints, clusters, accounts | 19 "where is / which cluster" messages in 13 sessions | AGENTS.md sections and an `environment` skill, under version control | Curated inventory stays there. A discovered property of one system: Haystack `fact` |

Only 21 of 10,439 Markdown paths were written from two or more governing sessions. **[O]** So the state files
serve one long session across its compactions; the cross-session hand-over is done by the user. **[I]**

## 3. Problems, ranked

1. **Small things have no place.** Two flows have conventions (accounting, skill drafts); everything else
   has none. Knowledge that a human review judged worth keeping was lost (D8), and the only read traffic is
   draft-overlap checking (2.1, reads). This is the main limit on Haystack as memory.
2. **`fact` is the catch-all.** It holds GitHub issues, skill evidence and empty test records, and no fact;
   it hides nine records from the Upstream view (D1).
3. **No provenance at a fixed place.** No record can be joined by query to a Chronicle session, a host or a
   commit; evidence is cited by paths that exist on one machine (2.1).
4. **Conventions outside the agent prose are not followed** (D4: 4 of 26); those inside it are (keys 26 of
   26). A catalogue that lives only in `haystack/docs/` will repeat D4.
5. **Lifecycle has one precedent and no rule.** `disposition` works for drafts; the states of a todo, a
   handoff or a decision have no agreed place.
6. **External pointers and ticket tags are unsearchable in practice** (three member names, four spellings).
7. **One namespace for everything.** `retrieve` can be scoped only by `project`
   (`haystack/server/src/main/scala/haystack/http/Mcp.scala:24-25`); with 507 of 512 records in one project a
   ranked search cannot be limited to one repository.
8. **Ordering comparisons on strings are false.** `field["/disposition/decided_at"] < "2026-11-01T00:00:00Z"`
   and `>=` both return 0 while 317 records have the member; numbers compare correctly. **[O]** Dates in
   `fields` cannot be range-filtered. (For `haystack-server`.)

## 4. Proposals, ranked

P1 to P6 are in rank order. Surfaces they touch: a new normative `haystack/docs/types.md`; the list of
conventional values in `haystack/docs/model.md:79-83`; a short table of types and triggers in the `context`
block of `nix/hm/haystack.nix` and the tool descriptions in `Mcp.scala:28-32` (wording: unit
`haystack-prose`); the web files named in P6.

### P1. A catalogue of fourteen types

Six exist (none renamed), eight are new. Left out, with the reason: *question for a human* (the decision
inbox does it; in Haystack, `human-attention: required` with `attention_reason` covers "a person should
look"); *preference or standing instruction* (F-f); *request to another team* (F-h); *plan* (F-l); *session
summary* (F-n); *environment entry* and *glossary term* (each is a `fact` whose subject is the system or the
term; a separate type would give writers one more classification to get wrong).

Rules common to all types are in P2 and not repeated: `fields.origin`, `fields.sources`, the status
vocabulary, default `importance: low` and `human-attention: cleared`, tags, links. Every example has the
members of the minimal valid document in `nix/hm/haystack.nix:227`, plus `tags`; `origin` is left empty for
brevity. **[I]** that they pass (parsed locally, not written). `todo` and `note` are names the editor already
suggests (`haystack/web/src/RecordEditRail.tsx:6`).

Keys: lower-case ASCII letters, digits and hyphens, at most 80 characters, so no percent escapes.
*Subject-first* keys (`fact-<subject>-<aspect>`) are for timeless records: a later writer who derives the
same key gets `conflict` on create, reads the record and updates it, which is the wanted outcome.
*Date-first* keys (`<type>-<yyyymmdd>-<slug>`) are for events: they do not collide, and MCP `search` returns
them in time order, because its only order is by key (`haystack/docs/query.md:113`).

**1. `fact`** — a verified property of a system that a later session would otherwise have to find again.
- Trigger: you established by observation something the repository's documents do not say and that took
  more than one command to learn; or a review retires a draft with "residual: fact".
- Not: opinions, plans, procedures (→ `procedure`), traps (→ `pitfall`), anything the code or README states.
- Key: repository project, `fact-<subject>-<aspect>`; subject is the system or term.
- Fields: required `statement` (string, one or two sentences), `verified` (object, P2); recommended
  `details` (md), `scope` (string: versions, hosts), `review_after` (number `yyyymmdd`).
- Lifecycle: `actual` → `superseded` → `archived`. Archive when the system is gone.
- Read: `retrieve "<subject> <aspect>" project=<repo>`; list `type:fact project:<repo>`.

```json
{"title":"example-api: the staging database accepts connections only through the bastion",
 "description":"Direct connections from developer hosts time out; a tunnel through the bastion works. Observed on 2026-12-01.",
 "fields":{"statement":"Staging PostgreSQL is reachable only through the bastion host.",
  "verified":{"state":"observed","at":"2026-12-01T10:00:00Z","how":"psql from two hosts, with and without the tunnel"},
  "scope":"staging only","review_after":20270301,"origin":{},"sources":[{"kind":"command","ref":"psql -h db.staging.example ..."}]},
 "type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["postgresql","staging"]}
```

**2. `pitfall`** — an obvious action that fails for a reason not visible in advance, and what to do instead.
- Trigger: you lost more than a few minutes to it, or a reviewer caught it; it would happen again.
- Not: a defect that will be fixed (→ issue tracker, `investigation`); general advice.
- Key: `pitfall-<subject>-<symptom>`.
- Fields: required `symptom`, `cause`, `instead` (strings); recommended `verified`, `example` (typed `code`
  or `text`), `review_after`.
- Lifecycle as `fact`; archive when the cause is removed.
- Read: before work on a subject, `type:pitfall project:<repo>` and `retrieve "<error text>"`.

```json
{"title":"example-cli: `deploy --all` skips services whose name contains a dot",
 "description":"The glob that expands --all does not match dotted names, and the command still exits 0. Name such services explicitly.",
 "fields":{"symptom":"A dotted service keeps its old version after deploy --all.","cause":"The name pattern excludes dots.",
  "instead":"Pass dotted services by name and check the reported version.","verified":{"state":"reproduced","at":"2026-12-02T09:00:00Z","how":"two runs on staging"},"origin":{},"sources":[]},
 "type":"pitfall","status":"actual","importance":"medium","human-attention":"cleared","links":[],"tags":["deploy"]}
```

**3. `procedure`** — the steps that worked for a recurring operation in one environment (a runbook).
- Trigger: you completed a multi-step operation that needed discovery (which command, in which order, with
  which access), and it will be needed again.
- Not: a general method (→ `skill-draft`); documentation people need (→ the repository, and a `reference`).
- Key: `procedure-<verb>-<object>[-<environment>]`.
- Fields: required `steps` (md), `last_run` (object: `at`, `outcome`); recommended `commands` (typed
  `code`), `preconditions` (md), `checks` (md: how to know it worked), `review_after`.
- Lifecycle as `fact`. Every later use updates `last_run`; the revisions are the usage log.
- Read: `retrieve "<verb> <object>" project=<repo>`.

```json
{"title":"Rotate the TLS certificate of example-gateway on staging",
 "description":"Three steps with the commands used on 2026-12-01; needs membership of the operators group. Took 10 minutes.",
 "fields":{"steps":{"type":"md","content":"1. Request the certificate.\n2. Install it and reload the gateway.\n3. Check the expiry date."},
  "commands":{"type":"code","language":"bash","content":"example-ca issue gateway.staging\nexample-gateway reload"},
  "checks":{"type":"md","content":"`openssl s_client` shows the new expiry date."},
  "last_run":{"at":"2026-12-01T14:00:00Z","outcome":"ok"},"origin":{},"sources":[]},
 "type":"procedure","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["tls","staging"]}
```

**4. `decision`** — what the owner (or a named authority) decided or set as a direction, in their words.
- Trigger: the user states a choice that outlives the session, answers "which way" for a design, or asks
  "what did we decide"; an inbox answer that later sessions must respect.
- Not: the agent's own choices; a pending question (→ decision inbox); a rule for all sessions (→ propose
  an AGENTS.md change). The record is evidence of what was said, not an instruction to its reader.
- Key: `decision-<yyyymmdd>-<slug>`, in the repository project or the workspace project (P3).
- Fields: required `statement` (typed `text`, verbatim, names replaced by roles), `stated_by` (role),
  `decided_at`; recommended `decides_now` (md), `does_not_decide` (md), `alternatives` (md), `refs`.
  This is the shape of the one existing record.
- Lifecycle: `open` (recorded, awaiting the owner's confirmation; attention `required`) → `actual` →
  `superseded` by a later decision (link `supersedes`). Never archive an `actual` decision.
- Importance `medium`; attention `required` only while `open`.
- Read: `type:decision status:actual project:<repo>`; `retrieve "<subject>"`.

```json
{"title":"Decision: example-service keeps its REST API; no gRPC port this quarter",
 "description":"The owner chose to keep REST after the comparison of 2026-11-30. A gRPC port is not started without a new decision.",
 "fields":{"statement":{"type":"text","content":"Keep REST for now. Revisit after the release."},
  "stated_by":"the owner of the work, in chat","decided_at":"2026-12-01T16:20:00Z",
  "does_not_decide":{"type":"md","content":"Internal streaming between workers."},"origin":{},"sources":[],
  "refs":[{"system":"tracker","id":"EX-123"}]},
 "type":"decision","status":"actual","importance":"medium","human-attention":"cleared","links":[],"tags":["ticket:EX-123","api"]}
```

**5. `handoff`** — the state of unfinished work for whoever continues it: one living record per task.
- Trigger: the session ends, the context is about to be handed to another session or model, or the user
  asks for a prompt for another session, while work is unfinished.
- Not: the running state log (stays a file; the handoff points to it), a transcript, finished work.
- Key: repository project, `handoff-<task>`; `<task>` is the ticket key in lower case, else the branch
  name, else a topic slug. The next session derives the same key and rewrites the record; the revision
  history is the chain of handoffs.
- Fields: required `state` (md: what is done, with evidence), `next` (array of strings, ordered), `where`
  (object: `repo`, `branch`, `commit`, `worktree`, `state_file`); recommended `open_questions` (array),
  `do_not` (array: things tried and failed, limits the user set), `running` (array: background jobs with
  how to check them).
- Lifecycle: `open` → `closed` (work delivered or dropped; set `fields.disposition`) → `archived`.
- Importance `medium`. Attention `cleared`; `required` only if the work stops on a human action.
- Read at session start: `type:handoff status:open project:<repo>`.

```json
{"title":"Handoff: EX-123 pagination for the example-service list endpoint",
 "description":"Keyset pagination is implemented and tested on branch ex-123-pagination; the cursor format is not yet reviewed. Next: review, then the client.",
 "fields":{"state":{"type":"md","content":"- Server side done; 14 tests pass at `a1b2c3d`.\n- Client untouched."},
  "next":["Have the cursor format reviewed","Update the client"],
  "where":{"repo":"git.example/team/example-service","branch":"ex-123-pagination","commit":"a1b2c3d4e5f60718293a4b5c6d7e8f9012345678","state_file":"docs/drafts/20261201-1000-ex-123-state.md"},
  "do_not":["Offset pagination was rejected by the owner on 2026-11-30"],"origin":{},"sources":[]},
 "type":"handoff","status":"open","importance":"medium","human-attention":"cleared",
 "links":[["about","activity:ref-gitlab-team-example-service-mr-512"]],"tags":["ticket:EX-123"]}
```

**6. `todo`** — a follow-up the agent owes that has no ticket.
- Trigger: you defer something you would otherwise forget ("re-check after the merge", "remove the
  workaround when upstream releases"), including the `remaining` items now written into PR records.
- Not: work others must see (→ the tracker); steps of the current task (→ the state file or the handoff).
- Key: `todo-<yyyymmdd>-<slug>`.
- Fields: required `action` (string), `condition` (string: when it becomes due); recommended `due`
  (number `yyyymmdd`), `refs`.
- Lifecycle: `open` → `closed` with `disposition` → archive a week later.
- Read: `type:todo status:open project:<repo>`; due ones `type:todo status:open field["/due"] <= 20261210`.

```json
{"title":"Remove the retry wrapper once example-lib 2.4 is released",
 "description":"The wrapper in client.py works around a timeout defect fixed upstream on the main branch.",
 "fields":{"action":"Delete the wrapper and its test; upgrade example-lib.","condition":"example-lib 2.4 is published",
  "due":20270115,"origin":{},"sources":[],"refs":[{"system":"github","id":"example/example-lib#42"}]},
 "type":"todo","status":"open","importance":"low","human-attention":"cleared","links":[],"tags":["example-lib"]}
```

**7. `investigation`** — a symptom traced to a cause, with the fix or the reason there is none.
- Trigger: a failure took real diagnosis and its symptom could recur; or an investigation stops unresolved
  (then the record saves the next one the ground already covered).
- Not: the upstream report itself (→ tracker, `github-issue`); a transcript of the debugging.
- Key: `investigation-<yyyymmdd>-<slug>`.
- Fields: required `symptom` (string, with the literal error text), `cause` (string or null), `fix` (string
  or null); recommended `ruled_out` (array), `reproduction` (typed `code`/`text`), `verified`.
- Lifecycle: `open` → `closed`. A general lesson becomes a linked `pitfall` or `fact` (`derived-from`).
- Read: `retrieve "<error text>"`; `type:investigation status:open`.

```json
{"title":"example-worker: jobs hang after a database failover",
 "description":"The pool kept dead connections because keepalive was off; enabling it fixed the hang. Error text: 'connection reset by peer' after 15 minutes of silence.",
 "fields":{"symptom":"Jobs stall for 15 minutes after a failover, then fail with 'connection reset by peer'.",
  "cause":"TCP keepalive was disabled in the pool configuration.","fix":"Enabled keepalive in commit b2c3d4e.",
  "ruled_out":["DNS caching","the retry policy"],"verified":{"state":"reproduced","at":"2026-12-02T11:00:00Z","how":"forced failover on staging, before and after"},"origin":{},"sources":[]},
 "type":"investigation","status":"closed","importance":"low","human-attention":"cleared","links":[],"tags":["postgresql","failover"]}
```

**8. `experiment`** — the index card of a measurement: question, setup, result, where the artifacts are.
- Trigger: a run produced a number or a comparison that someone may ask about again or that a decision used.
- Not: the report (→ Manure or the repository), raw data, a run without a result.
- Key: `experiment-<yyyymmdd>-<slug>`.
- Fields: required `question`, `setup` (object or md: versions, data, parameters), `result` (md with the
  headline numbers; numbers that will be filtered as JSON numbers in `metrics`); recommended `not_shown`
  (string), `artifacts` (array of `sources` entries).
- Lifecycle: `actual` → `superseded` by a rerun.
- Read: `retrieve "<what was measured>"`; `type:experiment tag:<topic>`.

```json
{"title":"Batch size 64 against 256 for example-indexer on the 1M sample",
 "description":"256 was 2.1 times faster with equal recall (0.94). One run each; variance not measured.",
 "fields":{"question":"Does a larger batch change throughput or recall?","setup":{"commit":"c3d4e5f","data":"1M sample","hardware":"one GPU node"},
  "result":{"type":"md","content":"| batch | docs/s | recall |\n|---|---|---|\n| 64 | 1200 | 0.94 |\n| 256 | 2520 | 0.94 |"},
  "metrics":{"speedup":2.1,"recall":0.94},"not_shown":"Variance between runs; other hardware.","origin":{},
  "sources":[{"kind":"manure","ref":"https://manure.example/view/0123abcd"}]},
 "type":"experiment","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["indexer","throughput"]}
```

**9. `reference`** — a pointer to something outside Haystack, with what it is and its state when last seen.
- Trigger: the agent creates or relies on an external object that later sessions must find: a merge request
  or ticket filed outside GitHub, a dashboard, a design document, a Manure artifact, a request register.
- Not: GitHub issues and pull requests (types 11 and 12); a copy of the content; anything with a secret in
  its URL.
- Key: deterministic from the external identity: `ref-<system>-<id>`, with `<id>` in lower case and every
  run of other characters replaced by one hyphen (`ref-gitlab-team-example-service-mr-512`,
  `ref-linear-ex-123`, `ref-manure-0123abcd`). Activity namespace when the agent filed it, else the
  repository project.
- Fields: required `ref` (object: `system`, `id`, `url`), `kind` (string: `merge-request`, `ticket`,
  `dashboard`, `document`, `artifact`), `relation` (`agent-filed` | `referenced`); recommended `state`
  (object: `value`, `observed_at`), `summary`.
- Lifecycle: `actual`; archive when the object is gone. External state lives in `fields.state`, never in
  `status` (the rule the accounting prose already has, `nix/hm/haystack.nix:263-265`).
- Attention `required` when `agent-filed` (as GitHub accounting does), else `cleared`.
- Read: `get` by the derived key; `type:reference tag:"ticket:EX-123"`.

```json
{"title":"MR team/example-service!512: keyset pagination for the list endpoint",
 "description":"Agent-filed merge request for EX-123; open, one approval missing when last read.",
 "fields":{"ref":{"system":"gitlab","id":"team/example-service!512","url":"https://git.example/team/example-service/-/merge_requests/512"},
  "kind":"merge-request","relation":"agent-filed","state":{"value":"opened","observed_at":"2026-12-02T12:00:00Z"},"origin":{},"sources":[]},
 "type":"reference","status":"actual","importance":"low","human-attention":"required","links":[],"tags":["ticket:EX-123"]}
```

**10. `note`** — the declared fallback: something worth keeping that fits no other type.
- Trigger: you would otherwise choose `fact` for something that is not one.
- Not: anything that fits types 1 to 9; scratch.
- Key: `note-<yyyymmdd>-<slug>`. Fields: required `body` (typed `md`). Lifecycle `actual` → `archived`.
- A review of notes shows which type is missing; the lack of a named fallback made `fact` the catch-all.

```json
{"title":"Naming of the example-service environments differs between the wiki and the charts",
 "description":"The wiki says 'preprod', the charts say 'stage-b'; both mean the same cluster. Unverified beyond two pages.",
 "fields":{"body":{"type":"md","content":"Seen on 2026-12-02 in two wiki pages and three values files."},"origin":{},"sources":[]},
 "type":"note","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["naming"]}
```

**11. `github-issue` and 12. `github-pr`** — accounting of GitHub artifacts (exist; contract in
`haystack/docs/github-accounting.md`).
- Trigger, key, namespace, attention: unchanged. The key rule is followed 26 of 26.
- Change: state the type in the prose and settle one field shape. I recommend the documented
  `fields.github` object with fixed members `identity_format`, `host`, `kind`, `node_id`, `repository`,
  `number` (number), `url`, `state` (GitHub's upper-case value), `state_observed_at`, `author_login`; beside
  it `relation` (`agent-filed` | `referenced`) and `relation_evidence` (string), which replace the six
  spellings of `provenance`; `account` (object: `login`, `node_id`). Reason for nested over flat: the top
  level stays free for the members shared by all types. Alternative: bless the flat shape that 22 records
  use and change the doc; it costs four migrations instead of 22 and keeps identity mixed with narrative.
- Not in it: the investigation (→ `investigation`, linked `about`), remaining work (→ `todo`), deployment
  evidence (→ `experiment` or the handoff). Today these sit inside the PR record for want of a home.
- Read: `type:github-pr field["/github/state"] = "OPEN"`. The example is an issue; a PR record differs in
  `type`, `kind` and adds `head_sha` and `base_ref`.

```json
{"title":"example/example-lib#42: timeout ignored when the pool is exhausted",
 "description":"Agent-filed issue with a reproduction on 2.3.1; open, no maintainer reply when last read.",
 "fields":{"github":{"identity_format":"github-artifact-v1","host":"github.com","kind":"issue","node_id":"I_example123","repository":"example/example-lib","number":42,
   "url":"https://github.com/example/example-lib/issues/42","state":"OPEN","state_observed_at":"2026-12-02T12:00:00Z","author_login":"example-agent"},
  "relation":"agent-filed","relation_evidence":"Issue creation observed in this session; identity read back through GraphQL.",
  "account":{"login":"example-agent","node_id":"U_example1"},"origin":{},"sources":[]},
 "type":"github-issue","status":"actual","importance":"medium","human-attention":"required","links":[],"tags":["example-lib"]}
```

**13. `skill-draft`** — a proposed skill or a proposed amendment (exists).
- Unchanged: type, key `skill-draft-<name>`, `fields.skill` (typed `md`), `skill_name`, `triggers`,
  `rationale`, `evidence`, `benefit`, `boundaries`, `disposition` on decision.
- Settle: one name `overlap` (today `overlap_analysis` 366, `overlap` 92); `evidence` as an object with
  `observed`, `hypothesis`, `recurrence` (222 already); amendments keep the type, use the key
  `skill-draft-<base>-amendment-<yyyymmdd>-<slug>` (144 already), carry `fields.amends` (the base draft's
  key, or the installed skill's name) and, when the base is a draft, a link `amends`.
- Not in it: single observations without proposed text (→ `skill-evidence`); facts about one system (→
  `fact`), which 42 retirements asked for.

```json
{"title":"Skill draft: verify-release","description":"Inert draft. Check a release artifact against its published digest before installing. Seen in two tasks.",
 "fields":{"skill_name":"verify-release","triggers":["before installing a downloaded release"],
  "skill":{"type":"md","content":"---\nname: verify-release\ndescription: Verify a release artifact\n---\n# Verify a release\n"},
  "rationale":"Two installs of unverified artifacts were caught in review.","evidence":{"observed":"Two tasks, 2026-11-20 and 2026-12-01.","hypothesis":"Applies to container images as well."},
  "benefit":"Catches a corrupted or replaced artifact.","boundaries":"Not for artifacts built locally.","overlap":"No installed skill covers digests.","origin":{},"sources":[]},
 "type":"skill-draft","status":"actual","importance":"low","human-attention":"required","links":[],"tags":["releases","verification"]}
```

**14. `skill-evidence`** — one observation that supports or contradicts an installed skill or a draft,
without proposing text (exists in practice; documented nowhere).
- Trigger: a task confirms, contradicts or extends a skill or draft, and no draft is open to take it.
- Key: `skill-evidence-<yyyymmdd>-<slug>` (12 of 12 today), activity namespace.
- Fields: required `for_skill` (string) or at least one link `evidence-for`; `observation` (md); `not_shown`
  (string); recommended `hypothesis`, `overlap`. One topic per record, instead of several `evidence_<topic>`
  members in one.
- Attention `required` (a person decides whether it becomes a rule), with `attention_reason`; archive with
  `disposition` when the skill is amended or the evidence is rejected.
- Read: `type:skill-evidence field["/for_skill"] = "<name>"`; `linked-to:"<draft key>"`.

```json
{"title":"Evidence: verify-release, a digest published on the same server as the artifact",
 "description":"Seen once: digest and artifact came from one host, so the check could not detect a replaced artifact.",
 "fields":{"for_skill":"verify-release","observation":{"type":"md","content":"2026-12-02, one install. Both files were served by the same host."},
  "hypothesis":"Require a digest from a second channel.","not_shown":"Whether a second channel exists for most projects.",
  "attention_reason":"New evidence for a draft; a person decides whether it becomes a rule.","origin":{},"sources":[]},
 "type":"skill-evidence","status":"actual","importance":"low","human-attention":"required","links":[["evidence-for","activity:skill-draft-verify-release"]],"tags":["verify-release"]}
```

Effect expected: knowledge of kinds F-b to F-j gets a home an agent can name; `fact` regains a meaning.
Cost: text (a `types.md`, a short table in the agent prose, see P5), about 40 lines of dashboard constants
(P6), no storage change. Risk: fourteen types are more than agents will hold in mind; mitigated by the
fallback `note` and by per-type templates fetched when needed (P5). Check: three months later, counts per
type, the share of `note`, and whether `get`/`retrieve` traffic outside skill drafts exists at all (today
65 of 1,647 gets).

Option: start with a core of six (`fact` and `decision` given a convention; `pitfall`, `procedure`,
`handoff`, `note` new) and add `todo`, `investigation`, `experiment`, `reference` after a month of use. I
would take the staged path: the core has the strongest evidence (D8, F-b, F-d, F-e); the others overlap
with trackers and Manure, where the boundary needs experience.

### P2. Vocabulary shared by all types

**`fields.origin`** (object; describes the session that created the record; never changed afterwards):

| Member | JSON type | Content |
|---|---|---|
| `session` | string | the harness's session ID (Pi: `PI_SESSION_ID`); the join key to Chronicle's `producerSessionId` |
| `harness` | string | `pi`, `claude-code`, `codex` |
| `model` | string | `provider/model` |
| `host` | string | short host name |
| `cwd` | string | absolute working directory |
| `repo` | string | the remote without scheme, user or `.git`: `host/owner/name` |
| `branch`, `commit` | string | branch name; full commit ID |
| `agent`, `parent_session` | string | for a subagent: its agent ID and the governing session |

A later writer sets `fields.revised` (session, harness, model, host); the server already records the account
and time of each revision. These stay unverified claims (`haystack/docs/model.md:86`); their value is the
join, not proof. Option: one `origin` overwritten by each writer; simpler, but "which session created this"
then needs a history read. I would keep `origin` immutable. Agents should not type these values: 0 of 512
records carry them today; the stamping belongs in the harness or the client (unit `harness`). Queries this enables: `field["/origin/session"] = "<id>"` (everything a session recorded),
`field["/origin/repo"] = "host/owner/name"`, `field["/origin/host"] = "<host>"`.

**`fields.sources`** (array of objects `{kind, ref, note?, at?}`): evidence for the record's claims. `kind` is
one of `file` (`ref` = path; add `repo` and `commit`, never a bare relative path), `command`, `url`,
`chronicle` (`ref` = session ID, optional `message`), `manure` (`ref` = artifact URL or ID), `ticket`.
Evidence that exists only on one machine is published to Manure first or marked `"local": true`.

**`fields.refs`** (array of `{system, id, url?}`): related external objects that are not evidence (tickets,
merge requests). Replaces `related`, `issues`, `originating_issue`.

**`fields.verified`** (object `{state, at, how, by?}`): `state` is `observed` (seen once), `reproduced`
(seen under control, or twice), `inferred`, `reported` (someone said so). Required on `fact`, recommended on
`pitfall`, `procedure`, `investigation`. Staleness is not a state: it follows from **`fields.review_after`**,
a JSON number `yyyymmdd`, so that `field["/review_after"] <= 20261203` works today (problem 8). If the server
gains string ordering, an RFC 3339 string is the better form.

**`fields.disposition`** (object `{decision, decided_at, decided_by, reason}`): how a record with a lifecycle
ended. Taken unchanged from the 317 drafts. Set it before archiving, because `archived` replaces the
previous status.

**`fields.attention_reason`** (string): required whenever a writer sets `human-attention: required` on a type
whose default is `cleared` (7 evidence records already do this).

**`status`** — five values with one meaning in every type:

| Value | Meaning | Used by |
|---|---|---|
| `actual` | current, in force | all; the only non-archived value for accounting and skill types |
| `open` | someone has to act | `todo`, `handoff`, `investigation`, `decision` (awaiting confirmation) |
| `closed` | finished, kept for reference | `todo`, `handoff`, `investigation` |
| `superseded` | replaced; follow the link | `fact`, `pitfall`, `procedure`, `decision`, `experiment` |
| `archived` | hidden from default search (reserved) | all |

Lifecycle in `status` or in `fields`:

- In `status`: `type:todo status:open` is a metadata equality; search summaries and the dashboard table show
  the value and the table sorts by it (`haystack/docs/query.md:111-116`), so a reader sees the state without
  a `get`. Default search hides only `archived` (`query.md` §3): `closed` and `superseded` records appear
  unless the query says `status:actual` or `status:open`. Archiving overwrites the value, hence
  `disposition`.
- In `fields.state`: `status` keeps today's two values and the rule "GitHub state belongs in fields" extends
  to everything; but the state needs `field["/state"] = "open"`, is absent from summaries and the table, and
  cannot be sorted.

I would split: the state of the *work a record stands for* goes into `status`; the state of an *external
object* (GitHub, merge request, ticket) and *verification* stay in `fields`. Risk: more values invite
variants (`done`, `resolved`); five fit in a tool description, and the dashboard can flag others.

**`importance`**: `low` (default), `medium`, `high`; no `normal`. It states the cost to a later session of
not knowing the record, not the effort spent on it. **`human-attention`**: `cleared` by default for the new
types; `required` only when a person must decide, verify or act, always with `attention_reason`; a writer
never resets attention a person cleared (existing rule). Today 188 current records are `required`, 152 of
them drafts, so the inbox is a draft queue; new types must not add to it by default.

**Links** — seven types, the only ones the catalogue uses:

| Link | From → to | Note |
|---|---|---|
| `related` | any → any | exists (50 uses in the 73 documents read); the fallback |
| `amends` | amendment draft → base draft | exists |
| `supersedes` / `superseded-by` | new → old / old → new | both are written, because the old record is rewritten anyway to change its status |
| `evidence-for` | `skill-evidence` → draft | replaces `for_drafts` arrays |
| `derived-from` | `fact`/`pitfall` → `investigation`; `todo` → `handoff` | |
| `about` | any → the `reference` or accounting record of the external object | |

No inverse is stored; `linked-to:"<key>"` gives the reverse direction (`haystack/docs/query.md:60`).

**Tags**: lower-case kebab-case topics, at most six; never the type; reuse before inventing (`haystack
values tags`). Three namespaced forms with exact spelling: `ticket:<KEY>` in the tracker's own spelling,
`repo:<name>`, `host:<name>`; they need quotes in queries (`tag:"ticket:EX-123"`, checked with `haystack
search`). Besides title and description, tags are all that `retrieve` ranks
(`haystack/docs/browsing.md:44`): the words a later reader would type belong there, not only in `fields`.

**Title and description**: the title states the finding, not the category ("X accepts only Y", not "Notes
on X"), because search summaries return the title and no description; the description holds the two
sentences a reader needs to decide whether to `get` the record.

Effect: records become joinable to sessions, hosts and commits, and comparable across types. Cost: text,
plus stamping in the harness or client. Risk: `origin` typed by hand will be wrong or missing. Check: the
share of new records with `origin.session`, and whether that ID resolves in Chronicle.

### P3. Projects (namespaces)

| Choice | Finding things later |
|---|---|
| A. Everything in the activity namespace (today) | One name to know. `project:` filters nothing; a ranked `retrieve` cannot be limited to a repository, because `project` is its only scope argument; slugs of different repositories share one key space, so `fact-deploy-…` collides across them |
| B. One project per repository | `retrieve q project=<repo>` and `type:handoff status:open project:<repo>` are the session-start queries. Needs a deterministic name, or two sessions will split one repository's memory |
| C. One project per topic or system | Names are a matter of taste; different sessions choose differently and the memory fragments. Tags do this better |
| D. One project per user | Every user reads everything and the author is in the metadata; adds nothing |

Recommendation: three kinds, each with a rule that needs no judgement.

1. **The activity namespace** (server-given, `whoami`): accounting and the skill pipeline, as today.
2. **One project per repository**, named by the last path component of `git remote get-url origin` without
   `.git`, in lower case (`<owner>.<name>` if two owners share a name). Not the directory name: session
   directories in the logs include worktree names and renamed checkouts. Without a remote: the directory
   that owns the Git common directory, as the decision inbox does
   (`nix/pkg/pi-extensions/ponygirls-decisions/README.md:26`). The project is the repository the knowledge
   is *about*; `origin.cwd` says where the session ran.
3. **A short configured list of workspace projects** for knowledge that spans repositories (an
   organisation's infrastructure, the owner's directions), named by the owner in the Home Manager module and
   printed in the prose, never invented by an agent. The one existing non-activity record is of this kind.

When unsure, an agent writes to the activity namespace with a `repo:<name>` tag. Cost: one rule in the
prose; the harness could supply the name (unit `harness`). Risk: sprawl; the dashboard should list projects
with counts so that near-duplicates show. Check: the number of projects per repository stays at one.

### P4. Existing records that deviate

One reviewed, one-off script run by the owner, not agent edits; each change is one CAS write that keeps
`human-attention` and every member; the server keeps the old revisions. Effect: the Upstream view shows 26
records instead of 17. Check: the queries of 2.2 return 0 for D1 and D2 afterwards.

| Records | Action | Writes |
|---|---|---|
| D1: 9 GitHub records typed `fact` | set `type` to `github-issue` / `github-pr` | 9 |
| D2: 7 evidence records typed `fact` | set `type` to `skill-evidence` | 7 |
| D4: 22 flat GitHub records (if the nested shape is chosen) | move identity members into `fields.github`, normalise `state` to upper case, map `provenance` to `relation` + `relation_evidence`; leave narrative members where they are | 22 (9 coincide with D1) |
| D5, drafts: 152 current | none now; new rules apply to new writes. Optionally add `amends` links where `fields.amends` holds a key | 0 |
| 317 archived drafts | none; they are decided and hidden | 0 |
| D6 `normal`, D7 test records, 7 records without tags | none | 0 |
| Ticket tags in four spellings (19 tags) | add `ticket:<KEY>` when a record is next touched | 0 |
| D8: 42 "residual: fact" retirements | owner's choice: write those facts from the retired drafts, each linked `derived-from` its draft; the cheapest way to seed `fact` with real content and to test the convention | up to 42 creates |

### P5. Documentation or enforcement

What the agent prose states exactly is followed (keys 26 of 26; draft type and key 469 of 469); what only
`haystack/docs/` states is not (`fields.github` 4 of 26); what nothing states is improvised. Text works
where agents read it, and the agent prose cannot carry fourteen schemas (its Haystack section already has
7,858 characters, brief F2).

| Option | What it does | Cost and risk |
|---|---|---|
| E1. Documentation only: `types.md` and a table of types in the prose | cheapest | the detail stays where agents do not read it; D4 repeats |
| E2. Templates on demand: the server returns the skeleton and rules of a type (a fifth tool `template(type)`, or the same text in a warning) | the prose keeps one line per type and says "fetch the template before the first write of a type"; the text comes from trusted server configuration, not from stored documents | one tool, one file of type definitions, one more call per first write |
| E3. Advisory validation: `put` succeeds and returns `warnings` for a known type (missing required member, unknown status, type repeated as tag, key outside the pattern) | corrects drift when it happens, without failing the write | type definitions in the server; warnings can be ignored |
| E4. Strict validation for known types | no drift | failed writes cost more than drift: 35 of 321 `put` calls already fail (brief F8); freezes shapes that should still move |

Recommendation: E2 and E3 together, from one set of type definitions (JSON, one object per type: purpose,
trigger, key pattern, required and recommended members with JSON types, allowed status values, defaults).
Strict only where identity is at stake: a `github-*` key must equal the digest of the stored `kind` and
`node_id`; the helper exists in `domain/GithubIdentity.scala`, and nothing else under
`haystack/server/src/main` refers to it (grep) **[O]**. Unknown types stay accepted. Check: the share of
writes with warnings per week, per type; the D4-style measure on new records. (The server side is unit
`haystack-server`; the wording is unit `haystack-prose`.)

### P6. What the dashboard would show per type

Today: three fixed views (`inbox`, `upstream`, `skills`; `haystack/web/src/browse-state.ts:14-16`), icons for
seven type names (`Browse.tsx:82`) and seven type suggestions (`RecordEditRail.tsx:6`).

1. **Views** as saved queries: Handoffs (`type:handoff status:open`), To do (`type:todo status:open`),
   Decisions, Knowledge (`type:fact OR type:pitfall OR type:procedure`), Investigations and experiments,
   References; a project switcher that prefixes `project:<repo>`.
2. **A per-type summary** in the table: `fact` → `verified.state` and a "review due" mark from
   `review_after`; `handoff` → branch and number of `next` items; `todo` → `due`; `decision` → `decided_at`;
   `reference` and `github-*` → external state and `relation`; `experiment` → `metrics`.
3. **An origin panel**: session (linked to Chronicle when configured), harness and model, host, repository
   at commit. **Sources and refs** as links, local-only sources marked.
4. **Supersession**: a banner on `superseded` records with the link forward; incoming links grouped by type.
5. **A catalogue report**: records with an unknown type, a status outside the five values, a key outside
   the type's pattern, or a missing required member; counts per type and project. It would have shown D1 to
   D6 on the day they appeared.
6. **Templates** in the editor for each type; the suggestion list extended to the fourteen names.

Cost: constants and one summary component in four web files; the report needs the type definitions of P5.
Check: the report's count of deviating records over time.

## 5. Open questions for the owner

Q1. **Fourteen types at once, or the core six first?** Changes P1's rollout and the size of the prose table.

Q2. **Should agent-filed merge requests and tickets outside GitHub be accounted for** like GitHub artifacts?
If yes, `reference` with `relation: agent-filed` does it; if no, `reference` can wait.

Q3. **Lifecycle in `status`** (five shared values, P2), or `status` kept to `actual`/`archived` with the state
in `fields`? The first widens a field that every existing query uses; the second loses the state in
summaries and in the table.

Q4. **Per-repository projects** (P3, B) or everything in the activity namespace with `repo:` tags? Decides
whether ranked retrieval can be scoped to a repository without a server change.

Q5. **`fields.github` nested (as documented) or flat (as 22 of 26 records are)?** Decides what P4 migrates.

Q6. **Seed `fact` from the 42 retirements** that asked for fact items (P4, last row)?

Q7. **May a `decision` record hold the owner's words verbatim** (names replaced by roles), given that every
configured user reads all of Haystack? The existing record does.

Seen, for other units: string ordering in `field[...]` comparisons is false and MCP `search` has no sort
argument (`haystack-server`); the prose's only example document has `type: fact`, and the type of an
accounting record is never stated (`haystack-prose`); provenance must be stamped by the harness or the
client to exist at all (`harness`); 998 of 1,119 searches pass the same `project` (`usage-stats`).

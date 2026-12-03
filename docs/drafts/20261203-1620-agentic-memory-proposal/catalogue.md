# Appendix A. Haystack record types: the proposed catalogue

Part of the proposal `../20261203-1620-agentic-memory-proposal.md`. Source: the corpus audit of unit
`haystack-types` (`units/haystack-types.md`), reconciled by the coordinator with the other units. Where the
two differ, this file states the proposal: provenance is not a member of `fields` (section 4.4 of the proposal),
ticket tags are bare IDs, and the types are grouped into those to ship first and those to add later.

Nothing here is enforced by the server today. Every example parses as JSON and contains the members the
validator requires (`haystack/server/src/main/scala/haystack/domain/DocumentCodec.scala`); none was written
to a service.

## 1. Rules common to all types

**Title and description.** The title states the finding, not the category ("X accepts only Y", not "Notes
on X"): search summaries return the title and no description. The description holds the two or three
sentences a reader needs to decide whether to open the record. Under the default configuration ranked
retrieval sees title, description and tags only, so the answer belongs there and the detail in `fields`.

**Keys.** `<project>:<type>-<slug>`. The slug of the general types is lower-case ASCII letters, digits and
hyphens, at most 60 characters; every other character of a ticket ID or a branch name (a `/`, for example)
becomes a hyphen. (The deterministic keys of GitHub accounting are longer and keep their own rule.) The six
types to ship first have subject-first keys (`fact-<subject>-<aspect>`, `decision-<subject>`): a later
writer who derives the same key gets `conflict` on create, reads the record and, if it is about the same
subject, updates it, which is the wanted outcome; a changed decision or fact on the same subject is a new
revision of the same record, with the earlier text in its history. Date-first keys (`<type>-<yyyymmdd>-<slug>`) are for the event types
of section 4: they sort by time; two events of one day need different slugs. No session IDs in keys.

**`status`**: five values with one meaning in every type. The state of the work a record stands for is in
`status`; the state of an external object (a pull request, a ticket) and the verification state stay in
`fields`.

| Value | Meaning | Used by |
|---|---|---|
| `actual` | current, in force | all; the only non-archived value for the accounting and skill types |
| `open` | someone has to act | `handoff`, `todo`, `investigation`, `decision` awaiting confirmation |
| `closed` | finished, kept for reference | `handoff`, `todo`, `investigation` |
| `superseded` | replaced; follow the link | `fact`, `pitfall`, `procedure`, `decision`, `experiment` |
| `archived` | hidden from default search (reserved by the server) | all |

Default search hides only `archived`, so `closed` and `superseded` records appear unless the query says
`status:actual` or `status:open`. Archiving overwrites the previous value; record how a lifecycle ended in
`fields.disposition` first.

**`importance`**: `low` (default), `medium`, `high`: the cost to a later session of not knowing the record.
No `normal` (the dashboard's editor offers `low normal high critical` today; 511 of 512 stored records use
`low`, `medium` or `high`).

**`human-attention`**: `cleared` by default for the new types; `required` only when a person must decide,
verify or act, always with `fields.attention_reason`. A writer never resets attention that a person cleared.
Today 188 of 191 current records are `required`; the inbox is a queue of skill drafts, and new types must
not add to it by default.

**Shared members of `fields`** (all optional unless a type says otherwise):

| Member | Shape | Content |
|---|---|---|
| `sources` | array of `{kind, ref, note?, at?}` | evidence for the record's claims; `kind` is `file` (with `repo` and `commit`, never a bare relative path), `command`, `url`, `chronicle` (`ref` = session ID), `manure` (`ref` = artifact ID or URL), `ticket`. Evidence that exists on one machine only is uploaded to Manure first or marked `"local": true` |
| `refs` | array of `{system, id, url?}` | related external objects that are not evidence (tickets, merge requests) |
| `verified` | `{state, at, how}` | `state` is `observed` (seen once), `reproduced`, `inferred` or `reported` (someone said so) |
| `review_after` | number `yyyymmdd` | when the record should be checked again. A number, because ordering comparisons between strings are false in `search` today, so `field["/review_after"] <= 20261203` works and a date string would not |
| `disposition` | `{decision, decided_at, decided_by, reason}` | how a record with a lifecycle ended; the shape that all 317 archived skill drafts already have |
| `attention_reason` | string | why a person must look, whenever a writer sets `human-attention: required` on a type whose default is `cleared` |

Provenance of the write (session, harness, host, working directory, repository, branch, commit) is not typed
by the writer and is not a member of `fields`: section 4.4 of the proposal.

**Links**: pairs `[kind, "project:item"]`; targets are Haystack keys, URLs go into `refs` or `sources`.

| Kind | From → to |
|---|---|
| `related` | any → any (in use today; the fallback) |
| `amends` | amendment draft → base draft (in use today) |
| `supersedes` / `superseded-by` | new → old / old → new. The one pair written in both directions: the old record is rewritten anyway to change its status, and its reader should see where to go without a query |
| `evidence-for` | `skill-evidence` → draft |
| `derived-from` | a record → the record it was distilled from (an `investigation`, a `handoff`, a retired skill draft) |
| `about` | any → the accounting or `reference` record of an external object |

Apart from supersession no inverse link is written: `linked-to:"<key>"` in `search` lists every record
that links to a key, of any type, so add `type:` when one kind is wanted.

**Tags**: lower-case topics, at most six; never the type; reuse before inventing (`haystack values tags`).
A ticket is tagged by its ID exactly as its tracker writes it (`EX-123`); the same rule holds for Manure, so
one tag finds the record and the artifacts. Today the same ticket appears in up to four spellings and the
exact, case-sensitive `tag:` filter misses the others.

**Projects.** Three kinds, each with a rule that needs no judgement:

1. The activity project (given by the server, `haystack whoami`): accounting of upstream artifacts and the
   skill pipeline, as today.
2. One project per repository, for knowledge about that repository: the last path component of
   `git remote get-url origin` without `.git`; without a remote, the name of the main working tree's
   directory (so a linked worktree maps to its repository); in both cases lower case, with every character
   outside letters, digits, `-`, `.` and `_` replaced by a hyphen.
3. Optionally, a short list of workspace projects configured by the owner in the Home Manager module and
   printed in the agent text, for knowledge that spans repositories. An agent never invents a project of
   this kind; where none is configured, such knowledge goes to the activity project.

Two repositories with the same name share a project under rule 2, and their keys collide. Where that can
happen, projects have to be named `<owner>-<name>`, which also makes a fork differ from its upstream; the
choice is part of decision 4 of the proposal.

The alternative, everything in the activity project with tags, keeps one name to know and loses the only
scope that ranked retrieval has: `retrieve` takes `project` and nothing else.

## 2. Types to ship first

Six types for general memory. They have the strongest evidence in the logs: decisions relayed in chat,
environment facts found by trial and asked for again, investigations that end in a cause, and handoffs
carried between sessions by the user. `note` is the declared fallback: without one, `fact` became the
catch-all (it holds GitHub issues, skill evidence and test records today).

### `decision`

What the owner (or a named authority) decided or set as a direction, in their words.

- Trigger: the user states a choice that outlives the session, answers "which way" for a design, or asks
  "what did we decide"; an inbox answer that later sessions must respect.
- Not: the agent's own choices; a pending question (→ decision inbox); a rule for all sessions (→ propose
  an AGENTS.md change). The record is evidence of what was said, not an instruction to its reader.
- Key: `decision-<subject>`, in the repository project, or for a direction that spans repositories in a
  workspace project or the activity project (section 1).
- Fields: required `statement` (typed `text`, verbatim, names replaced by roles), `stated_by` (role),
  `decided_at`; recommended `decides_now` (md), `does_not_decide` (md), `alternatives` (md), `refs`.
  Adapted from the one existing record, which names some of these members differently.
- Lifecycle: `open` (recorded, awaiting the owner's confirmation; attention `required`) → `actual`. A later
  decision on the same subject is a new revision; a decision replaced by one on another subject becomes
  `superseded` (link `supersedes`). Never archive an `actual` decision.
- Importance `medium`; attention `required` only while `open`.
- Read: `type:decision status:actual project:<repo>`; `retrieve "<subject>"`.

```json
{"title":"Decision: example-service keeps its REST API; no gRPC port this quarter",
 "description":"The owner chose to keep REST after the comparison of 2026-11-30. A gRPC port is not started without a new decision.",
 "fields":{"statement":{"type":"text","content":"Keep REST for now. Revisit after the release."},
  "stated_by":"the owner of the work, in chat","decided_at":"2026-12-01T16:20:00Z",
  "does_not_decide":{"type":"md","content":"Internal streaming between workers."},
  "refs":[{"system":"tracker","id":"EX-123"}]},
 "type":"decision","status":"actual","importance":"medium","human-attention":"cleared","links":[],"tags":["EX-123","api"]}
```

### `fact`

A verified property of a system that a later session would otherwise have to find again.

- Trigger: you established by observation something the repository's documents do not say and that took
  more than one command to learn; or a review retires a draft with "residual: fact".
- Not: opinions, plans, procedures (→ `procedure`), traps (→ `pitfall`), anything the code or README states.
- Key: repository project, `fact-<subject>-<aspect>`; subject is the system or term.
- Fields: required `statement` (string, one or two sentences), `verified` (object, section 1); recommended
  `details` (md), `scope` (string: versions, hosts), `review_after` (number `yyyymmdd`).
- Lifecycle: `actual` → `superseded` → `archived`. Archive when the system is gone.
- Read: `retrieve "<subject> <aspect>" project=<repo>`; list `type:fact project:<repo>`.

```json
{"title":"example-api: the staging database accepts connections only through the bastion",
 "description":"Direct connections from developer hosts time out; a tunnel through the bastion works. Observed on 2026-12-01.",
 "fields":{"statement":"Staging PostgreSQL is reachable only through the bastion host.",
  "verified":{"state":"observed","at":"2026-12-01T10:00:00Z","how":"psql from two hosts, with and without the tunnel"},
  "scope":"staging only","review_after":20270301,"sources":[{"kind":"command","ref":"psql -h db.staging.example ..."}]},
 "type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["postgresql","staging"]}
```

### `procedure`

The steps that worked for a recurring operation in one environment (a runbook).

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
  "last_run":{"at":"2026-12-01T14:00:00Z","outcome":"ok"}},
 "type":"procedure","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["tls","staging"]}
```

### `pitfall`

An obvious action that fails for a reason not visible in advance, and what to do instead.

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
  "instead":"Pass dotted services by name and check the reported version.","verified":{"state":"reproduced","at":"2026-12-02T09:00:00Z","how":"two runs on staging"}},
 "type":"pitfall","status":"actual","importance":"medium","human-attention":"cleared","links":[],"tags":["deploy"]}
```

### `handoff`

The state of unfinished work for whoever continues it: one living record per task.

- Trigger: the session ends, the context is about to be handed to another session or model, or the user
  asks for a prompt for another session, while work is unfinished.
- Not: the running state log (stays a file; the handoff points to it), a transcript, finished work.
- Key: repository project, `handoff-<task>`; `<task>` is the ticket key in lower case, else the branch
  name with every character outside letters, digits and hyphens replaced by a hyphen, else a topic slug. The next session derives the same key and rewrites the record; the revision
  history is the chain of handoffs.
- Fields: required `state` (md: what is done, with evidence), `next` (array of strings, ordered), `where`
  (object: `repo`, `branch`, `commit`; optional `worktree`, `state_file`); recommended `open_questions` (array),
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
  "do_not":["Offset pagination was rejected by the owner on 2026-11-30"]},
 "type":"handoff","status":"open","importance":"medium","human-attention":"cleared",
 "links":[["about","activity:ref-gitlab-mr-team-example-service-512"]],"tags":["EX-123"]}
```

### `note`

The declared fallback: something worth keeping that fits no other type.

- Trigger: you would otherwise choose `fact` for something that is not one.
- Not: anything that fits another type; scratch.
- Key: `note-<subject>`. Fields: required `body` (typed `md`). Lifecycle `actual` → `archived`.
- A review of notes shows which type is missing; the lack of a named fallback made `fact` the catch-all.

```json
{"title":"Naming of the example-service environments differs between the wiki and the charts",
 "description":"The wiki says 'preprod', the charts say 'stage-b'; both mean the same cluster. Unverified beyond two pages.",
 "fields":{"body":{"type":"md","content":"Seen on 2026-12-02 in two wiki pages and three values files."}},
 "type":"note","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["naming"]}
```

## 3. Existing types, with what to settle

### `github-issue` and `github-pr`

Accounting of GitHub artifacts (exist; contract in `haystack/docs/github-accounting.md`).

- Trigger, key, namespace, attention: unchanged. The key rule is followed 26 of 26.
- Change: state the type in the prose and settle one field shape. Proposed: the documented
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
  "account":{"login":"example-agent","node_id":"U_example1"}},
 "type":"github-issue","status":"actual","importance":"medium","human-attention":"required","links":[],"tags":["example-lib"]}
```

### `skill-draft`

A proposed skill or a proposed amendment (exists).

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
  "benefit":"Catches a corrupted or replaced artifact.","boundaries":"Not for artifacts built locally.","overlap":"No installed skill covers digests."},
 "type":"skill-draft","status":"actual","importance":"low","human-attention":"required","links":[],"tags":["releases","verification"]}
```

### `skill-evidence`

One observation that supports or contradicts an installed skill or a draft, without proposing text (exists in practice; documented nowhere).

- Trigger: a task confirms, contradicts or extends a skill or draft, and no draft is open to take it.
- Key: `skill-evidence-<yyyymmdd>-<slug>` (12 of 12 today), activity namespace.
- Fields: required `for_skill` (string) or at least one link `evidence-for`; `observation` (md); `not_shown`
  (string); recommended `hypothesis`, `overlap`. One topic per record, instead of several `evidence_<topic>`
  members in one.
- Attention `required` (a person decides whether it becomes a rule), with `attention_reason`; archive with
  `disposition` when the skill is amended or the evidence is rejected.
- Read: `type:skill-evidence field["/for_skill"] = "<name>"`; `type:skill-evidence linked-to:"<draft key>"`.

```json
{"title":"Evidence: verify-release, a digest published on the same server as the artifact",
 "description":"Seen once: digest and artifact came from one host, so the check could not detect a replaced artifact.",
 "fields":{"for_skill":"verify-release","observation":{"type":"md","content":"2026-12-02, one install. Both files were served by the same host."},
  "hypothesis":"Require a digest from a second channel.","not_shown":"Whether a second channel exists for most projects.",
  "attention_reason":"New evidence for a draft; a person decides whether it becomes a rule."},
 "type":"skill-evidence","status":"actual","importance":"low","human-attention":"required","links":[["evidence-for","activity:skill-draft-verify-release"]],"tags":["verify-release"]}
```

## 4. Types to add after a month of use

These overlap with issue trackers, Manure and the repository, where the boundary needs experience. `todo` is
already a name the dashboard's editor suggests; `reference` is the generalisation of upstream accounting to
merge requests and tickets outside GitHub (decision 7 of the proposal).

### `todo`

A follow-up the agent owes that has no ticket.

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
  "due":20270115,"refs":[{"system":"github","id":"example/example-lib#42"}]},
 "type":"todo","status":"open","importance":"low","human-attention":"cleared","links":[],"tags":["example-lib"]}
```

### `investigation`

A symptom traced to a cause, with the fix or the reason there is none.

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
  "ruled_out":["DNS caching","the retry policy"],"verified":{"state":"reproduced","at":"2026-12-02T11:00:00Z","how":"forced failover on staging, before and after"}},
 "type":"investigation","status":"closed","importance":"low","human-attention":"cleared","links":[],"tags":["postgresql","failover"]}
```

### `experiment`

The index card of a measurement: question, setup, result, where the artifacts are.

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
  "metrics":{"speedup":2.1,"recall":0.94},"not_shown":"Variance between runs; other hardware.",
  "sources":[{"kind":"manure","ref":"https://manure.example/view/0123abcd"}]},
 "type":"experiment","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["indexer","throughput"]}
```

### `reference`

A pointer to something outside Haystack, with what it is and its state when last seen.

- Trigger: the agent creates or relies on an external object that later sessions must find: a merge request
  or ticket filed outside GitHub, a dashboard, a design document, a Manure artifact, a request register.
- Not: GitHub issues and pull requests (`github-issue` and `github-pr`); a copy of the content; anything with a secret in
  its URL.
- Key: deterministic from the external identity: `ref-<system>-<kind>-<id>`, where `<kind>` is `mr`,
  `issue`, `ticket`, `dashboard`, `doc` or `artifact`, and `<id>` is the object's identifier in its system
  (for a merge request the project path and the number) in lower case with every run of other characters
  replaced by one hyphen: `ref-gitlab-mr-team-example-service-512`, `ref-linear-ticket-ex-123`,
  `ref-manure-artifact-0123abcd`. Activity project when the agent filed it, else the repository project.
- Fields: required `ref` (object: `system`, `id`, `url`), `kind` (string: `merge-request`, `ticket`,
  `dashboard`, `document`, `artifact`), `relation` (`agent-filed` | `referenced`); recommended `state`
  (object: `value`, `observed_at`), `summary`.
- Lifecycle: `actual`; archive when the object is gone. External state lives in `fields.state`, never in
  `status` (the rule the accounting text already has).
- Attention `required` when `agent-filed` (as GitHub accounting does), with `attention_reason`; else
  `cleared`.
- Read: `get` by the derived key; `type:reference tag:"EX-123"`.

```json
{"title":"MR team/example-service!512: keyset pagination for the list endpoint",
 "description":"Agent-filed merge request for EX-123; open, one approval missing when last read.",
 "fields":{"ref":{"system":"gitlab","id":"team/example-service!512","url":"https://git.example/team/example-service/-/merge_requests/512"},
  "kind":"merge-request","relation":"agent-filed","state":{"value":"opened","observed_at":"2026-12-02T12:00:00Z"},
  "attention_reason":"Filed by an agent in the owner's name; the owner reviews what was filed."},
 "type":"reference","status":"actual","importance":"low","human-attention":"required","links":[],"tags":["EX-123"]}
```

## 5. Left out, with the reason

| Candidate | Where it belongs |
|---|---|
| Question for a person | the decision inbox of the harness; in Haystack, `human-attention: required` with `attention_reason` covers "a person should look" |
| Standing instruction or preference of the owner | AGENTS.md or the project's instruction file. Not Haystack: stored content is data, and every user can write it |
| Request to another team | the request register in the team's repository; at most a `todo` to check for a reply |
| Plan, design, specification | the repository (`docs/`); Manure for review |
| Running state of long work | a file: it is rewritten hundreds of times, which does not fit whole-document writes with a revision each. The `handoff` record points to it |
| Journal, session summary | the Historian extension and Chronicle |
| Objectives and rules of a session | the Cuckoo record |
| Environment inventory, glossary | curated inventories stay under version control; one discovered property of one system is a `fact` |

## 6. Existing records that deviate

One reviewed, one-off script run by the owner, not edits by agents; each change is one compare-and-swap
write that keeps `human-attention` and every member; the server keeps the old revisions.

| Records | Action | Writes |
|---|---|---|
| 9 GitHub records typed `fact` (8 issues, 1 pull request) | set `type` to `github-issue` / `github-pr`; the dashboard's Upstream view (`type:github-issue OR type:github-pr`) then shows 26 records instead of 17 | 9 |
| 7 skill-evidence records typed `fact` | set `type` to `skill-evidence` | 7 |
| 22 GitHub records with flat identity members (if the nested shape is chosen) | move the identity members into `fields.github`, normalise `state`, map `provenance` to `relation` and `relation_evidence`; leave narrative members where they are | 22 (9 coincide with the first row) |
| 152 current and 317 archived skill drafts | none; new rules apply to new writes | 0 |
| 42 retirement reasons that name "fact items" as the home of what was worth keeping | the owner's choice: write those records from the retired drafts, each linked `derived-from` its draft. It is the cheapest way to seed the new types with real content | up to 42 creates |

## 7. Documentation or enforcement

What the agent text states exactly is followed (GitHub keys correct in 26 of 26 records; draft type and key
in 469 of 469). What only `haystack/docs/` states is not (`fields.github` in 4 of 26). What nothing states
is improvised. So the catalogue has to reach agents, and the always-on text cannot carry fourteen schemas.

| Option | What it does | Cost and risk |
|---|---|---|
| Documentation only | `haystack/docs/types.md` and a list of types in the agent text | cheapest; the detail stays where agents do not read it |
| Templates on demand | the skill `haystack` carries the table of types now; later the server returns the skeleton and rules of a type (an MCP tool, `haystack template <type>` in the CLI) | one more call before the first write of a type |
| Advisory validation | `put` succeeds and returns warnings for a known type: required member missing, unknown status, key outside the pattern, type repeated as a tag | type definitions in the server; warnings can be ignored |
| Strict validation | refuses | failed writes cost more than drift (35 of 321 `put` calls fail already); freezes shapes that should still move |

Proposed: one file of type definitions in the repository (purpose, trigger, key pattern, members with JSON
types, status values, defaults) as the single source for the skill text, `haystack/docs/types.md`, the
dashboard's constants and, later, the server's templates and warnings. Strict only where identity is at
stake: a `github-*` key must equal the digest of the stored `kind` and `node_id`; the helper exists in
`haystack/server/src/main/scala/haystack/domain/GithubIdentity.scala` and no production code calls it. Unknown types
stay accepted.

## 8. What the dashboard would show

Today: five navigation presets (Browse, Inbox, Upstream, Skill drafts, Archive), icons for seven type names
and seven type suggestions in the editor; a record cannot be created in the dashboard.

1. Views as saved queries: Handoffs (`type:handoff status:open`), Decisions, Knowledge
   (`(type:fact OR type:pitfall OR type:procedure)`, in parentheses, because a prefixed condition binds
   tighter than OR), and a project switcher that prefixes `project:<name>`.
2. A per-type summary in the table: `fact` → verification state and a "review due" mark; `handoff` → branch
   and number of next steps; `decision` → date.
3. A provenance panel: session (linked to Chronicle where configured), harness and model, host, repository
   at commit; sources and refs as links.
4. A banner on `superseded` records with the link forward; incoming links grouped by type.
5. A catalogue report: records with an unknown type, a status outside the five values, a key outside the
   type's pattern or a missing required member, with counts per type and project. It would have shown the
   deviations of section 6 on the day they appeared.
6. A "New record" form with the template of each type.

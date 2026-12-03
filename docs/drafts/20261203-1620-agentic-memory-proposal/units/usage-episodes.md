# Unit `usage-episodes`: friction, triggers and missed opportunities in the Pi session logs

Evidence marks: **(O)** observed, with the source; **(I)** inferred, with the reasoning; **(U)** unknown.
Private content is paraphrased; `<…>` marks a replaced detail.

## 1. Scope and method

Read: the brief, `data/extract_events.py`, the four extracted files, the Haystack and Manure sections of the
rendered AGENTS.md (lines 199–383), `haystack/server/src/main/scala/haystack/http/Mcp.scala` (lines 19–64) and
`haystack/server/src/main/scala/haystack/domain/DocumentCodec.scala` (lines 24–94).

Ran: small Python scripts over `data/*.jsonl` and over the session logs, printing bounded excerpts only. They
are in `units/usage-episodes/scratch/`:

- `putscan.py` re-reads the 97 sessions that hold the 321 MCP `put` calls and records, for each put, the
  user message that opened the turn, every memory-related call in the turn, the document's shape and the
  first later assistant text that names Haystack or a skill draft.
- `ep.py`, `ex.py` and `turn.py` print excerpts around a message index.
- `textscan.py` counts phrases in the assistant text of the 305 main sessions that had the prose.

Episodes read in full excerpt: 23 write episodes (35 puts), about 12 read episodes, about 20 sessions for
missed opportunities (mostly the turns around a user message that pointed to earlier work).

Not done: no CLI or service was called; subagent sessions were only counted; the `cli` class was classified by
verb and not read command by command; "was the result used" was judged for about 12 read episodes only.

## 2. Findings

### 2.1 Write episodes (question 1)

**What is written.** The 321 MCP puts split into 286 skill drafts, 33 GitHub records and 2 others (O:
`scratch/puts.json`, key prefixes). The 2 others are one document, created and then corrected: a `decision`
in a work project. It is the only write outside the two prescribed flows in the logs and, by F1, the only
such live record in the corpus.

**Trigger.** In 293 of 321 puts the user message that opened the turn names neither Haystack, nor a skill,
nor saving (O: `putscan.json`, regex on the user text). The puts sit a median of 229 messages after that
user message, and 254 of 321 have a `spawn_agent` earlier in the turn (the delegated skill analysis). So
(I) the trigger is the AGENTS.md rule at the end of a task, not the user and not the agent's own judgement.
Of the 20 sampled MCP episodes, none was asked for by the user.

**Cost.** A skill-draft turn has a median of 10 memory-related calls (mean 12.5, maximum 121), a GitHub turn
a median of 8 (O: `putscan.json`; tool_search, UUID mint, get, search, retrieve, put). 140 of 197 skill-draft
turns and 13 of 20 turns with a GitHub record contain at least one error result among those calls. Most are
the `get` probe that returns not-found before a create; without the probes, 36 and 7 turns have an error.
256 of 286 successful puts are followed by a `get` of the same key in the same turn.

**What the user is told.** In 6 of the 20 sampled MCP episodes the final text mentions the write: usually
one clause in a report of 1,800 to 3,700 characters, once a full paragraph. In 14 it is not mentioned before
the next user message (O: read by hand; the automatic count, 111 of 286, includes false matches).

**What is stored.** Skill drafts: `type: skill-draft`, importance low (192) or medium (64),
`human-attention: required`, 3 to 7 tags, `links: []`, median document 9.3 KB (maximum 29.6 KB). The stable
fields are `skill` (an `md` node), `skill_name`, `triggers`, `rationale`, `benefit`, `boundaries`, `evidence`
(each in 250 to 259 of 286); the rest drifts (199 distinct top-level field names; `overlap_analysis` 207 and
`overlap` 50; `review_provenance` 184, `provenance` 93, `analysis_provenance` 15). GitHub records: 19 of 33
puts carry `type: fact`, 13 `github-pr`/`github-issue`, 1 `github-artifact`; the identity is spelled
`node_id` + `canonical_url` in some and nested under `github{…}` in others (O: `putscan.json`).

**Provenance today.** Of 286 successful puts, 169 name a subagent or task ID somewhere in `fields`, 79 a
project or repository, 49 a time, 3 a session ID, none a hostname of the writing machine (O: field-name
regexes over `putscan.json`).

Sampled episodes. Sequence letters: A subagent, T tool_search, M mint UUID, g get, s search, P put, `!` an
error result.

| # | Date | Flow | What the user had said | Sequence | Told the user |
|---|---|---|---|---|---|
| 1 | 11-11 | GitHub issue (`fact`) | approves an unrelated change | `ATMg!P!MTTg!Pg` | no |
| 2 | 11-12 | GitHub PR | relays a reviewer's request | `AMMg!P!sgMP` | one line |
| 3 | 11-14 | GitHub PR | "maintenance done" | `g!ssMgg!MPg` | one clause |
| 4 | 11-12 | GitHub PR, update | relays that the PR merged | `MP` | one clause |
| 5 | 11-05 | GitHub PR | "let's follow this route" | `AAMMg!PgA!AgMPg` | no |
| 6 | 10-24 | GitHub issue (`fact`), update | a service was redeployed | `gMPg` | no |
| 7 | 11-11 | GitHub PR, two updates | "the MR was merged" | `ATgMPMgP` | no |
| 8 | 10-26 | skill draft | adds a requirement | `ATssgAg!MPg` | a paragraph |
| 9 | 10-26 | skill draft ×2 | "commit" | `TTgssgsg!MPgTgsMPg` | no |
| 10 | 10-29 | skill draft | "ok, proceed" | `A!AAAATTsg!MPg` | no |
| 11 | 10-30 | skill draft, update | a UI complaint | `AAgMPg` | no |
| 12 | 11-05 | skill draft | changes a deployment plan | `A!AAATTsg!MP!gMPg` | no |
| 13 | 11-08 | skill draft | a deployment instruction | `AgsgsMg!MP!MPgM` | no |
| 14 | 11-10 | skill draft | "continue" | `TTssgsMP!Pg` | no |
| 15 | 11-11 | skill draft | a UI request | `AATg!ssgMPg` | no |
| 16 | 11-13 | skill draft | a link to review | `TMPgA` | no |
| 17 | 11-16 | skill draft ×2 | stop a run, finish an MR | `ATssgATAMPPgsg` | one sentence |
| 18 | 11-16 | skill draft ×2 | a rendering bug | `ATgMPgsgsg!MMTTsggsMg!PgT` | no |
| 19 | 11-16 | skill draft ×2 | an acknowledgement | `MMMMMAAAssgAgg!MPgsg` | in a status list |
| 20 | 11-25 | skill draft | grants a permission | `TAsggAAg!sMMPgA` | no |
| 21 | 11-23 | skill draft through the CLI | an unrelated task | see below | (U) |
| 22 | 12-01 | skill draft through the CLI | an unrelated task | get (not-found), put, get | (U) |
| 23 | 11-18 | **decision** | "…Save that." | `ssMPg` + `MP` | yes, first item |

**Episode 23, the only write outside the flows** (O: `ep.py` on that session, messages 3467–3487). The user
stated a decision taken with a colleague and a long-term direction, and ended with "Save that." The agent's
reasoning named three candidate places: its local state file, a comment on the issue, or Haystack. It then
searched Haystack twice and found "only activity-namespace records, so there's no existing place for project
decision records. A new project-direction record would mean creating a namespace myself." It wrote anyway
because the user had asked and "future sessions start cold", choosing a key `<work-project>:direction-<slug>`,
`type: decision`, importance high, attention cleared, five tags. The fields were invented on the spot:
`statement`, `stated_by`, `recorded_at`, `issues`, `what_it_decides_now`, `what_it_sets_as_the_goal`, a
current-state survey, `how_to_use_this`, `provenance`. After the write it noticed a colleague's first name in
the quoted statement, wrote revision 2 with the name replaced, and told the user that revision 1 still holds
it. It also saved the decision in the issue tracker and in two local files. Seven memory-related calls, no
errors.

**Episode 21, the move to the CLI** (O: messages 415–456). The amended draft made a 50 KB document. The reasoning:
embedding it "means transcribing roughly 35KB of JSON by hand"; "Subagents can't call Haystack, so I'm limited
to doing the put myself"; the CLI "avoids pushing the 35KB through my output". AGENTS.md does not mention the
CLI (O: no match for `cli` or `--file` in lines 247–383), so the agent discovered it: `command -v`, a
redacted read of the MCP configuration, `haystack --help`, `haystack put --help`, `haystack whoami`, a list of
`HAYSTACK*` variable names. The put succeeded at once. Verification then failed twice because
`result.document.json` in `haystack get --json` is a string, not an object.

This move is general. MCP puts per week were 31, 60, 85, 80 in weeks 43 to 46 and 26, 26, 13 in weeks 47 to
49, while main-session CLI puts were 1 in all of weeks 43 to 46, then 22, 44, 24 (O: `puts.json`,
`cliputs.json`). 32 main sessions made CLI puts and 24 of them made no MCP put. 20 of those 24 ran models of
one family only and 4 ran both families; of the 89 sessions with MCP puts only, 53 ran the other family
only, 31 both, 2 the first only (O: `models` in `sessions.jsonl`). (I) The choice of path follows the model
family. Subagents made 14 CLI puts of skill drafts in 5 sessions, although they have no MCP access (O).

### 2.2 Catalogue of friction (question 2)

Counts are over MCP events of main sessions in `events.jsonl` unless stated.

| # | Pattern | Count | Example (sanitised) | What would have prevented it |
|---|---|---|---|---|
| 1 | Repeated tool discovery | 724 `tool_search` queries naming Haystack, in 169 sessions; 31 sessions have 5 or more, the largest 52 | Three searches in 15 seconds return two issue-tracker tools, then a transcript tool, then "No matching tools found"; the agent then calls `get`, which had been loaded all along | See below |
| 2 | Existence probe reported as an error | 237 of 1,647 `get` calls (176 `not found`, 61 `item not found`) | `get <project>:skill-draft-<name>` before a create | A non-error "absent" result, or prose that says to create with `expected_revision: 0` and treat `conflict` as "exists" |
| 3 | Wrong shape of `links` | 33 of 35 put errors | `"links": ["<project>:skill-draft-<other>"]`, or a URL, or `{"rel":…, "target":…}` | See below |
| 4 | Error detail removed | 28 puts, 4 searches, all not-found | `error invalid-document: invalid document` | See below |
| 5 | Unsupported query syntax | 4 `invalid-query` | `key:*tui*`, `title:"terminal"`, `text:"editor border"` | The message should name the offending term and list the valid filters |
| 6 | Silent empty search | 155 of 1,119 searches return nothing; 15 of 19 bare queries of four or more words | `rebase single MR drift` | An empty result could say that bare words are ANDed and point to `retrieve` |
| 7 | `search` used for ranked recall | 725 of 1,119 searches are OR-lists of synonyms: 557 of 755 before `retrieve` existed (weeks 43–46), still 68 of 180 in weeks 48–49 | `type:skill-draft AND ("requester context" OR "caller identity" OR …)` | Prose that leads with `retrieve` for "is there something like this" |
| 8 | Lexical `retrieve` on a sentence | 25 of 27 `mode: lexical` calls return 0 | a 15-word description | Say that lexical needs all terms; hybrid is the default for a reason |
| 9 | Service unavailable | Haystack: 13× HTTP 502, 5× `fetch failed`; Manure: 4× `unavailable`; Chronicle: 2× | `MCP HTTP request failed with status 502: bad gateway` | Transient; how agents recovered was not read (U) |
| 10 | Output cut by the harness | Haystack `get` 154 of 1,647 (median about 7,400 tokens); Chronicle `search_sessions` 14 of 58, `get_messages` 3 of 7, `get_chunks` 2 of 2 | "Warning: truncated output (original token count: 51529)" | A `get` that can return metadata or one field; smaller Chronicle defaults |
| 11 | Chronicle text format over its limit | 2 `mcp-result-limit` | `search_sessions … limit 20, responseFormat text` | The error already names the remedy |
| 12 | Chronicle zero hits | 15 of 58 searches; 48 of 58 use `mode: lexical` | two quoted identifiers | Prose that says when to prefer hybrid |
| 13 | Manure upload of a file still being written | 8 of 11 upload errors | `source changed during send: report.md` | Say "finish writing before uploading" in the tool description |
| 14 | Type drift | 19 of 33 GitHub puts typed `fact` | — | The prose's minimal document says `"type":"fact"` and the GitHub paragraph names no type |
| 15 | CLI undiscovered | 93 `haystack … --help` calls in main sessions | episode 21 | One paragraph on the CLI in the prose |

Not observed: a wrong UUID version (the mint one-liner appears in 314 of 321 put turns, at one shell call
each), `document_json` passed as an object (it is a string in all 321), `conflict`, and authentication
failures (O: the error texts of all MCP results).

**Pattern 1 in detail.** 424 of the 724 searches (59%) loaded only tools of other servers, 47 found nothing,
and 44 (6%) loaded all four Haystack tools (O: parsed from the results). 406 of the 424 came after a Haystack
tool had already been loaded or called in that session, and 151 of those were followed by another search.
(I) `tool_search` leaves loaded tools out of its results and says nothing about them, so the agent cannot
tell "already loaded" from "not found", and each retry loads unrelated tools into the context. The prose
says to discover the tools "before calling them" without saying "once". A first contact also fails often:
39 of the 200 searches made before any Haystack tool was loaded returned none of them, and a query such as
`+haystack search` with limit 1 loads one tool of four. This is a harness matter; it is listed here because
it is the most frequent friction.

**Patterns 3 and 4 in detail.** All 33 `invalid-document` failures carry a non-empty `links` array of the
wrong shape: 29 of strings (at least 17 Haystack keys and 9 URLs), 4 of objects (O: `putscan.json`).
`DocumentCodec.scala:70-83` accepts only `[kind, target]` pairs whose target is a Haystack key. The prose
shows `"links":[]` and twice asks for links ("use cross-project links", "reconcile by linking") without
showing one. Until 2026-11-01 the error read `document.links[0] must be a [type, target] pair` (5 cases);
from 2026-11-05 it read `invalid document` (28 cases). At HEAD, `Mcp.scala:60-64` builds every failure
message from the code alone ("never raw exception text"), so the codec's detail never reaches an agent. The
prose still says "Tool faults return a stable `code` plus a detail `message` — read it". Recovery: 29 of the
33 retried with `links: []` (in the two read, the reference moved into an ad hoc field, `related_drafts` or
`originating_issue`); 4 found the pair shape. Only 15 successful puts of 286 carry a link.

**Manure metadata.** Of 109 MCP uploads, 107 are `access: public`; 49 pass `tags`, 24 `project_path`,
6 `hostname` (O). Uploads through the CLI outnumber MCP uploads about four to one (395 to 109, O: verb
count).

### 2.3 Read episodes (question 3)

**Haystack.** 494 turns contain an MCP read of Haystack; 256 also contain a write. Of the 238 read-only
turns, 210 query skill drafts or GitHub records, and the 28 others are, read one by one, also overlap checks
that ended without a candidate (O: `readonly.json`). So nearly every Haystack read is the overlap check that
the prose prescribes. The user was silent about Haystack in 208 of the 238.

One unprompted pattern exists: in 24 sessions the agent queried Haystack within the first 80 messages, before
starting the work, for example `type:skill-draft AND (GPU OR inventory OR capacity)` at the start of a
capacity task (O). (I) Agents look for a stored procedure before starting, and skill drafts are the only
thing there is to find. Three opening queries asked for something else: earlier work on a named subject, a
runbook for a named run, an earlier study. Two returned nothing and one returned skill drafts and GitHub records.

**Chronicle.** 74 MCP calls in 23 turns of 19 sessions; the server was listed in 216 main sessions (O).
Triggers, read from the user message of each of the 23 turns:

- 6 open a session with a pointer to earlier work ("Yesterday we tried…", "We were tasked to revive these
  two changes", "Remind me where it is stored").
- 4 are explicit requests to look at session history.
- 1 is a mid-session "In what channel? Remind me".
- 12 are the agent's own initiative: 3 at the start of a session whose first message points to nothing
  earlier, 5 to recover its own context after an interruption or a compaction, 4 in the middle of work to
  find an earlier output or an exact identifier.

Use of the result, in the three episodes read to the end:

- "Remind me where `<subject>` is stored": four Chronicle searches, eleven Haystack reads and about ten
  Manure searches; the answer came from the repository and from Manure. Chronicle located sessions, not the
  fact.
- A question about which data paths a set of jobs needs: three searches, then the answer was built from
  repository documents and a handover file under `docs/drafts`.
- A takeover of work from another model's sessions: one hybrid search and two `get_messages` calls to read
  the earlier session's opening request; the handover file the user supplied carried the rest.

In one further episode the user asked the agent to "grep session history/code/docs" for a procedure done
once before. Chronicle was listed; the agent did not use it and answered from a runbook in the repository
and its own state file (O: `turn.py`, 26 shell calls, no memory call).

**Manure.** 11 MCP searches: to find earlier uploads by subject, tag or project, and to list artifacts by
expiry (O).

### 2.4 Missed opportunities (question 4)

Population: 305 main sessions with the prose, of which 180 are substantial (100 or more tool calls). None
but the session of episode 23 wrote to Haystack outside the two flows. Indicators (O: `notefiles.json`,
`userhits.json`, `textscan.json`; phrase matching, so each is a rough count, and the user-message ones are
lower bounds):

| Indicator | Sessions | Of the 180 |
|---|---|---|
| The agent kept a local state, journal, status or handoff file | 77 | 75 (41%) |
| At least one compaction (899 in total; 11 sessions with 20 or more) | 70 | 70 (38%) |
| The assistant states an environment fact, a workaround or "it turned out" | 66 | 64 (35%) |
| The assistant states a cause of a failure | 52 | 50 (27%) |
| The user asks for recall ("remind me", "yesterday", "we already") | 34 | 31 (17%) |
| The user relays an outside decision or fact ("we were told", "I've discussed") | 21 | 20 (11%) |
| The user mentions another session or a handover | 19 | 18 (10%) |
| Any of these | 138 | 127 (70%) |

What the sessions read show, by kind. Each was read around the matching messages; about 20 sessions in all.

**a. Working state kept in local files (41% of substantial sessions).** `state.md` alone was written 1,441
times, state-like files 2,231 times in 49 sessions (O: `writes.jsonl`). No skill and no AGENTS.md rule
prescribes it (O: `grep STATE.md` over the installed `skills/*/SKILL.md` and AGENTS.md finds nothing). The files hold the request, the plan, decisions
with times, verbatim user directions, and what is running. One opens with "orchestrator state (session
`<id>`, started `<time>`)": the agent records its own session ID unprompted. This is the largest body of
semi-structured agent memory on the host, and none of it is findable from another session or host. Worth
storing: not the running log, but the durable items in it. A `handoff` record at the end or at each
compaction would do.

**b. Handover between sessions by hand (10%).** Five cases read:

- "You take over `<work>` from another session… read `<handover file>` in full before doing anything."
- "Another session has finished preparing `<code>`. Here is its handover:" followed by pasted text.
- "Another session works on `<issue>`… read `<note file>` and take it into your plan."
- "Provide me a short prompt for another session identifying the candidate."
- A takeover in which the user pointed to a handover directory left by another model's session.

The user is the transport. A `handoff` record with a key the user can paste, or that the next session finds
by project and subject, would replace both the file and the paste.

**c. Decisions and outside constraints relayed in chat (11 to 20%).** Examples, paraphrased: "we were told
to use `<N>` instead of `<M>`"; "we were told that `<change>` will be fixed on the other team's side, so we
don't need ours"; "updates from colleagues: we may reduce the cadence to `<range>`". Where they went was
checked for two: one into a local journal file, one (episode 23) into Haystack, an issue comment and local
files; for the rest it is unknown (U). The `decisions` tool of the harness,
which holds questions put to the user and the answers, was called 4,059 times in 149 sessions (O:
`tool_counts`). Whether another session can read those records is for the `harness` unit (U).

**d. Environment facts found by trial, asked for again (17 to 35%).** Of 43 "remind me" messages, about 20
ask for a command, a path, a URL, a channel or a quota (O: read all 43). The clearest case: "remind me how I
renew" was asked three times in two sessions over four days. The first answer was one login command. The
last, three days later in the other session, said to log out first, because a plain login reuses the
still-valid session and does not move the expiry. That was learned in between and was written nowhere a later session would look. In another
session the user asked three times why something that had worked "yesterday in another region" could not be
done now; the agent resumed the work and wrote a local state file. Worth storing as a `procedure` or
`env-fact` record keyed by the system, with the date and the host on which it was verified.

**e. Investigations that end in a cause (27%).** The cause is reported in chat and, when the fix is code, in
the merge request. When the cause is environmental (a sandbox variable, a cold build cache that outlasts a
command limit, a daemon per worktree that never exits), nothing durable is written. In one skill triage the
agent's own table marked such a finding "forget", as a by-hand workaround for one tool: knowledge that is not
a skill has no other type to become.

**f. Recall of the session's own goal after compaction.** "Do you remember our primary goal?" and "remind me
what we need to measure" occur in sessions with dozens of compactions. This is session memory, served by the
harness tools (`cuckoo_update` 945 calls, `context_recall` 691; their purpose is inferred from their names
and from the agents' reasoning); it is noted for the `harness` unit.

**g. Skill drafts as the only outlet.** One agent wrote, when proposing a consolidated skill: a lesson "was
on file in three drafts … and was never in force, because drafts are inert until someone promotes them";
149 drafts were waiting that day (O: assistant text, 2026-12-01). Agents write to Haystack at the rate the
rule demands and get nothing back from it.

How common, in sum: about 70% of substantial sessions show at least one indicator, and about 40% keep a
hand-made state file. (I) The demand for cross-session memory is frequent; what is missing is an instruction
and a record type, not occasions.

### 2.5 What users ask about memory (question 5)

From 3,646 user messages (O: `userhits.json`, all matches read):

- **Requests to store: 6.** "Save this as a draft doc"; "Save this as an MD"; "write this down as a draft
  document"; "save this assessment as a comment in the original issue"; "Save this somewhere you can find
  it"; "Save that." Four name a file or an issue comment as the place. The fifth led to a note in a local
  design document and the `decisions` tool. Only the last led to Haystack. No user message asks to store
  something in Haystack by name outside the development of Haystack itself.
- **"Don't forget …": 15.** All are reminders of a duty (open the merge request, update the issue, update
  the journal), not requests to memorise.
- **Requests to recall: 80 messages in 34 sessions**, of which 43 are "remind me". None names a memory
  service. Five messages ask for session history explicitly.
- **Mentions of the services by name:** Manure in 135 messages, 48 of them outside the repositories where
  the services are developed; the 6 sampled all ask for a report as a Manure artifact or paste a link.
  Haystack in 51 messages, 3 outside those repositories, all three about skill drafts. Chronicle in 69, 2
  outside, both about disk space.

The user treats Manure as a tool to direct and the other two as infrastructure. He asks for memory in
ordinary words ("save that", "remind me"), and nothing in the prose maps those words to Haystack or
Chronicle.

## 3. Problems, ranked

1. **The prose gives no occasion and no shape for anything but skill drafts and GitHub records.** Episode 23
   shows an agent that wanted to store a decision and argued itself halfway out of it because of the
   namespace and the missing convention. 127 substantial sessions had material of the kinds in 2.4 and wrote
   none of it.
2. **Nothing prompts a read.** Agents consult Haystack almost only for overlap; Chronicle in 19 of 216
   sessions, mostly when the user points to earlier work. "Remind me" and "we did this before" trigger no
   lookup.
3. **Tool discovery costs more calls than the writes.** 724 searches for 321 puts, 59% of them loading
   unrelated tools.
4. **Errors do not say what is wrong, and the prose says they do.** The `links` failures cost 33 round trips
   and, worse, taught agents to drop links: 5% of documents have any.
5. **Large documents do not fit the MCP `put`,** and the path that does (the CLI) is undocumented. One model
   family has already left the MCP write path.
6. **No standard provenance.** Session ID in 3 of 286 documents, writing host in none; Manure's optional
   `hostname` is filled in 6 of 109 uploads. Optional, manual metadata is not supplied.
7. **Writes are invisible to the user** in about two thirds of the episodes, so the user gets no sense that
   memory exists and can be asked.
8. **The read side returns too much.** `get` returns whole 9 KB documents (9% cut by the harness); Chronicle
   results are cut in a quarter of searches.

## 4. Proposals, ranked

**P1. A "what to store, when, as what" block in the Haystack prose** (`nix/hm/haystack.nix`, `context`;
exact wording belongs to `haystack-prose`, types to `haystack-types`). Draft:

> Beyond accounting, use Haystack for anything a later session, another agent or another host will need and
> cannot rederive cheaply. Write when: the user says "save/remember/note this" without naming a place; the
> user states a decision or relays one from outside; you find by trial how something in an environment works
> (a command, endpoint, flag, quota, credential procedure); an investigation ends in a cause; you stop with
> work unfinished or hand it to another session. Types: `decision`, `procedure`, `env-fact`, `investigation`,
> `handoff`, `pointer` (where something lives). Key: `<project>:<type>-<slug>`, where `<project>` is the
> repository or product name; create the project by writing to it. Search before you write and update the
> existing record instead of adding a second. Tell the user the key in your final message.

Effect: writes outside the two flows, now 1 in 180 substantial sessions. Cost: about 120 words of prose; risk
of noise and of private detail in a store every user can read (episode 23 shows the agent applying the
privacy rule correctly, after the first write). Check: rerun `putscan.py` after four weeks, count
non-prescribed puts per substantial session by type, and read 20 for usefulness.

**P2. Read triggers in the prose, for Haystack and Chronicle together.** Draft:

> Before starting work, and whenever the user points to earlier work ("as before", "yesterday", "we already",
> "remind me", "another session"), look first: Haystack `retrieve` with the subject in plain words for
> recorded decisions, procedures and handoffs; Chronicle `search_sessions` (hybrid) for what was said and
> done. Say in one line what you found or that you found nothing.

Chronicle has no AGENTS.md section at all (F3); this needs one, at least these two sentences. Effect:
lookups in the 31 substantial sessions with recall requests, now about 1 in 6. Cost: a few calls per
session start; risk: stale records taken as truth, so the wording in P1 should require a date and a
"verified on" note in `procedure` and `env-fact` records. Check: share of recall-phrase turns with a memory
read; read 15 for whether the result was used.

**P3. Return the fault detail and document `links`** (`Mcp.scala:60-64`, the `put` description, the prose).
Pass the codec's message through for `invalid-document`, `invalid-query` and `bad-envelope`; these messages
are constant strings in `DocumentCodec.scala`, not exception text. Add to the `put` description and to the
minimal example: `"links":[["related","project:item"]]`, "targets are Haystack keys; put URLs in `fields`".
Effect: removes 33 of 35 put errors or makes them one-step fixes, and keeps links. Cost: small; risk: a
message that echoes user content, so keep messages constant. Check: a test that submits the three wrong
shapes and asserts that the text names `links` and the pair form; in the logs, the share of puts with links.
Either way, correct the sentence of the prose that promises a detail message.

**P4. One-call tool loading** (harness, for the `harness` unit; and one sentence of prose). Options:
(a) `tool_search` reports matching tools that are already loaded ("already loaded: mcp__haystack__get, …");
(b) a query that names a server loads all its tools; (c) prose only: "load once per session with the query
`mcp__haystack` and limit 8; if the result lists other servers' tools or 'No matching tools', yours are
already loaded: call them". I would take (a) and (b) and add (c) now, since (c) costs nothing. Effect: 0.22
discovery calls per Haystack MCP call falls towards 0.05. Check: the same parse as in 2.2.

**P5. Document the CLI as the path for large documents and for subagents** (prose). Draft: "For documents
over a few kilobytes, write the document to a file and run `haystack put KEY --file doc.json
--expected-revision N` (it mints the request ID); `haystack edit`, `archive` and `attention` read the head
and write with CAS for you. `haystack get KEY --json` returns the document as a string at
`result.document.json`." The command list is observed from a captured `haystack --help` (events of
2026-11-30). Effect: removes the discovery cost of episode 21 (six calls, two failed verifications) and the
93 `--help` calls; gives subagents a path, if their task text carries it. Risk: two write paths to keep
equal. Check: `--help` calls per CLI put.

**P6. Provenance filled by the machine, not by the agent.** Options: (a) a prose convention
`fields.origin = {session_id, project_path, hostname, harness, recorded_at}`; by Manure's record, expect it
in 5 to 25% of writes; (b) the CLI and the MCP client add it from `PI_SESSION_ID`, the working directory and
the hostname; (c) the server stamps it from request headers into metadata beside author and time. I would
take (b) or (c), decided by the `haystack-server` and `harness` units, with (a) as the name of the fields.
The same for Manure's `hostname` and `project_path`. Check: share of new documents with a session ID
(baseline 1%).

**P7. Smaller remedies.**

- A non-error "absent, revision 0" result from `get`, or prose that drops the probe (237 error results).
- An empty `search` result that says how bare words combine and names `retrieve` (155 empty results).
- A `get` option for metadata only or for one field (154 cut results).
- "Finish writing the file before uploading" in Manure's upload description (8 errors).
- Name the type in the GitHub paragraph and change the minimal example's `"type":"fact"` to a placeholder
  (19 of 33 mistyped).
- One sentence asking the agent to name the key of anything it stored in its final message (2.1).

## 5. Open questions for the owner

1. Namespaces: may an agent create a project in Haystack for any repository it works in, or should
   non-accounting records go to a fixed set of projects? Episode 23 turned on this.
2. Every configured user can read all of Haystack. Are decisions, handoffs and environment procedures of
   work projects acceptable there, or do they need a private or per-group scope first? This decides whether
   P1 can ship as prose alone.
3. Should local state files (41% of substantial sessions) stay the working memory, with Haystack holding
   only the durable extract, or should a `handoff` record replace them at compaction and at session end?
4. Is the CLI an intended agent path, equal to MCP? If so P5 is one paragraph; if not, the MCP `put` needs a
   way to take a large document without re-emitting it as a JSON string.
5. Should a write be announced to the user every time, or only for records marked
   `human-attention: required`?

Seen, for other units: the Haystack prose's claim about error detail contradicts `Mcp.scala` at HEAD
(`haystack-prose`, `haystack-server`); subagents do reach Haystack through the CLI when their isolation allows
it, which the brief's F5 and F8 do not say (`harness`); `importance: normal` was accepted once, so importance
is not an enumeration (`haystack-types`).

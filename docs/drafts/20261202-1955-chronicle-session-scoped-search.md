# Chronicle as an agent's memory: a search scoped to sessions, a session named by its producer's id

Task CH-M1, 2026-12-02. Base: `agent/storage-ports-2` at `8eaae671b`. Part A of the task: the survey and the
design. What was run is in `.local/storage-ports/evidence/chronicle-session-scope/` of the main checkout (`before/`:
an owned PostgreSQL cluster, the server's JVM assembly of the base, a scripted model, synthetic sessions, the real
collector package of the base; nothing deployed was contacted).

## 1. How a caller searches or looks a session up today

| Caller | Entry | Carries | Reaches |
|---|---|---|---|
| MCP `search_sessions`, `list_facets` | `Mcp.toReadCall` parses the arguments by hand into `chronicle.api.SearchFilter` | `project`, `gitBranch`, `after`, `before`, `tags` | `Application.read` → `SearchIndex.search` / `.facets` |
| MCP `search_tags` | by hand into `TagSearchQuery` (a server type, `TagSearch.scala`) | the same filter, `query`, `afterTag`, `limit` | `Application.searchTags` → `SearchIndex.tags` |
| MCP `get_session`, `get_chunks`, `get_messages`, `read_message_context`, `related_sessions` | `sessionId` parsed by `UUID.fromString` | Chronicle's id only | `SessionReads` |
| WebSocket `Search`, `Facets` (dashboard Search page, CLI in session mode) | the generated codec of `Operation` | `SearchFilter` as the model has it | the same `Application.read` |
| CLI `search`, `facets`, `tags` | `cli/src/commands.ts` builds an `Operation`; in token mode `cli/src/mcp.ts` turns it into the MCP call | `--project --branch --after --before --tag` | WebSocket or `/mcp` |
| Dashboard Archive, CLI `archive` | `Archive`/`ArchiveSearch` with an expression (`ArchiveExpression`) | `user tag project branch producer model yolo-profile agent format status after before`, text operands, a mode | `ArchiveIndex` over the heads, not over publications |
| REST | none carries a filter: `/api/ingest`, uploads, `/api/raw`, `/api/jobs/v1`, the account plane | | |

`SearchFilter` (`chronicle.baboon:57`) is shared by MCP search, facets, the tag catalog and the two WebSocket
operations. The search port of slice F8 is `SearchIndex` (`search`, `facets`, `tags`) with `SearchPolicy`; its stores
are `PostgresSearch` and the in-memory `MemorySearch` (mixed into `DummyArchive`), under `SearchIndexContract`. The
archive of heads is `ArchiveIndex` (`PostgresArchiveIndex`, the same `MemorySearch`). The Archive's free text matches a
head's `source.producerSessionId` literally (`ArchiveProjection.metadataValues`): the dashboard can find a session by
its producer's id, an MCP client cannot.

## 2. The identities

- **Chronicle's session id**: `ch_sources.id`, a random UUID given at the first ingest. Unique over the store.
  Every read takes it; every hit returns it as `session.id`.
- **`SourceIdentity`** = `collectorNamespace`, `discoveryRootId`, `format`, `producerSessionId`, `subagentId`.
  The source key is the SHA-256 of its canonical JSON, unique per owner (`UNIQUE(owner, source_key)`). So
  `producerSessionId` alone is unique only within one owner, namespace, root, format and subagent id. It is stored
  per revision in `ch_revision_info.source` (jsonb), unindexed.
- **Where the producer's id comes from** (`collector/src/parsers.ts`): Pi, the `id` of the transcript's header (the
  value of `PI_SESSION_ID` in the running session); Claude, the records' `sessionId`; Codex, `session_meta.id`.
- **Subagents.** Claude: a sidechain shares its session's `producerSessionId` and has `subagentId` = the agent id, so
  *the producer's id already names the session with its subagents*. Pi: a subagent transcript is
  `~/.pi/agent/subagents/<starting session id>/sessions/<agent id>/<file>.jsonl`; the collector sends
  `producerSessionId` = the transcript's own header id, `subagentId` = `<agent id>`, the tag `subagent`, and never
  the starting session's id, which it reads (for exclusions, `collector.ts:303`) and drops. On the owned server the
  starting id is found in exactly two columns: `ch_epochs.raw_path` and `ch_uploads.declaration` (the raw file's
  path relative to its root), in nothing a read returns. The header's `parentSession` (Pi) and
  `parent_thread_id` (Codex) are parsed and not sent.

## 3. The six observations

| # | Observed | Found | Cause |
|---|---|---|---|
| 1 | `get_session` with the producer's id: `not-found` | confirmed (`before/claims.txt`); a text that is no UUID is the JSON-RPC error `-32602` instead | `Mcp.toReadCall`: `UUID.fromString(sessionId)`, then `SessionReads` by `ch_sources.id`. A Pi id is a UUID, so it parses and names nothing |
| 2 | no narrowing to a session | confirmed: `sessionId`, `sessionIds`, `producerSessionIds` are refused as unknown arguments; a query about "this session" under the project filter returned all 4 sessions of the project | `SearchFilter` has five members; `Mcp` refuses any argument outside the schema |
| 3 | nothing in a subagent's hit says who started it; the main checkout's project filter leaves it out | confirmed with the real collector: neither id of the starting session occurs in the hit; `project` is the subagent's working directory | section 2 |
| 4 | text of 80 minutes ago not found, the published revision equal to the head | confirmed, two lags. (a) **The collector's quiet window**: a file is read only after its stat stayed the same for `quietMs` (default 60 s, polled every 30 s; `collector.ts:335-380`). With a synthetic transcript appended every second, six cycles reported `waiting: 1, uploaded: 0` while the server showed `revision=1 indexedRevision=1` and no hit: exactly the observed state. A session that never pauses for the window is never uploaded. (b) **Indexing**: an uploaded revision is searchable when its job has published (`revision=2 indexedRevision=1` meanwhile, job `Running`); search reads the published generation only | by design (`collector/README.md` "the quiet window"; `CONTRACT.md` "Upload acknowledgement means … not searchable yet") |
| 5 | a live session is `Quiescent`, `endedAt: null` | confirmed; it says nothing about liveness | the collector sends `Completion.Quiescent` and no `endedAt` for every upload (`ingest.ts:39`, `collector.ts:446`): no format tells it that a session is closed. `Quiescent` means "the file was quiet when it was read" |
| 6 | the tools' text does not say how to find or scope to a session | confirmed: 0 occurrences of `producerSessionId`, of any environment variable, of "subagent", of the lag; `search_sessions` 762 characters about counts and ranking | `Mcp.scala` |

Not in the list and found beside 4: without a selector `get_messages` reads the **published** revision (3 messages
while the head had 4); `get_messages(revision=<head>)` reads the head at once. So what is uploaded and not yet
indexed can be paged today, and nothing tells an agent so.

## 4. Semantic and hybrid under a narrow filter today

`PostgresSearch.run` → `SemanticLeg.complete`: the leg runs through the HNSW index with authorization and filters
inside the scan (each rejected entry spends the budget of 200,000 tuples); a leg that returns fewer rows than
min(1000, its visible set) is run again, exactly while that set holds at most 20,000 pieces, otherwise through the
index with a wider budget for at most 5 s; still short, the request fails `unavailable`. So a narrow filter over a
small visible set is answered, after a futile index pass and a count (two statements on the owned server); a narrow
filter over more than 20,000 pieces inside a large archive can fail. The in-memory index always ranks exactly.

**Under a scope a leg must not depend on that.** The scope's sessions are known before the statement, so the leg is
the exact ranking of the scope's pieces (`LegPass.Exact` from the start: `ch_search_chunks` by its `session_id`
index, ordered by full-precision distance, the first 1000): complete by construction, no index pass, no count, never
`unavailable` for candidates. Its cost is linear in the pieces of the scope's sessions and is not bounded by the
count of sessions (5.7 has the measure). The port states it; a third store has to do the same.

## 5. The design

### 5.1 The scope (R1, R2)

A **scope** is two lists, both optional:

- `sessionIds`: Chronicle ids, as a hit gives them;
- `producerSessionIds`: ids as producers gave them.

At most **100 of each** (a result page holds at most 100 hits: a page can scope the next search). A list that is
given holds at least one id: an empty list is `invalid`, so that a caller that computed no session does not search
everything. The scope is the union of the sessions the ids name; it narrows the corpus as the filters do, before
ranking, counting and every candidate limit, and combines with every filter by AND. Without a scope every read is
what it is today.

**What a producer's id names for a reader**: the reader's own sessions that carry it; when the reader owns none,
the sessions shared with the reader that carry it. All of them: for Claude the session and its subagents. *Own
first* because the id is a claim of whoever uploaded: without it a group member could put a session of his into
another member's "my own session" scope by reusing the id.

### 5.2 Reading by the producer's id (R2)

`get_session`, `get_chunks` and `get_messages` take `producerSessionId` in the place of `sessionId` (exactly one of
the two, else `invalid`). Of the sessions the id names (5.1): one → that session; several, exactly one of them
without a `subagentId` → that one (Claude: the session, not its sidechains); otherwise `conflict`, with the count
and up to five Chronicle ids in the message; none → `not-found` "session not found", the answer of an unknown
`sessionId`. The lookup is `ArchiveIndex.producerSessions` (heads, published or not: a session uploaded and not
yet indexed is found), a read of its own before the session read, which authorizes again.

### 5.3 Authorization (R3)

The scope is resolved to **readable** sessions first, in the read's own state: `SELECT s.id FROM ch_sources s WHERE
s.id=ANY(…) AND <the visibility predicate>`, and by producer id with one statement over the reader's sessions and
their heads' rows of `ch_revision_info`. Only resolved ids enter the search statements. An id that names nothing and
an id of a session the caller may not read resolve to the same empty set and run the same statements with the same
empty array: the same answer (no hit, total 0, the count scope of the mode), and no work proportional to the
unreadable session's content. Measured on the owned server (`after/claims.txt`): the answers equal in every mode, the
same statement texts in the same order, and over 150 pairs of calls in alternating order a median difference of
-0.72, +0.17 and -0.20 ms (lexical, semantic, hybrid) at medians of 16 to 19 ms.

**No migration.** The first draft of this note took an index on the producer's id (a migration 034). It is not
taken: the statement needs none to be correct, a schema change of the production store wants the owner's word and
the repository's down script and tests, and the number 034 stays with the accounts design. Measured
(`measure/scope-and-lookup.txt`: PostgreSQL 18.7, 200,000 sessions of which the reader owns 180,000, 600,000
revisions, `ch_revision_info` 324 MB, load 55 to 75): the lookup takes 142 to 155 ms without an index and 29 to 32 ms
with `CREATE INDEX … ON ch_revision_info((source->>'producerSessionId'),session_id,revision)` (49 MB; built in 0.59
s under a SHARE lock on that table), the plan still reading the reader's sources. So a scope by producer id costs
about 0.75 ms per thousand of the reader's sessions today; the index, or a column on `ch_sources` keyed by owner
(which would also make the lookup read nothing of other owners), is a later decision with these numbers.

### 5.4 Where each part lives

| Part | Owner |
|---|---|
| The scope's type, bound, validation, and the rule of 5.1 and 5.2 | `SessionScope`, `SessionScopePolicy` (new, beside `SearchPolicy`): backend-neutral |
| The scoped reads | `SearchIndex.search/facets/tags` take a `SessionScope`; the existing signatures stay as final overloads with no scope |
| The lookup of 5.2 | `ArchiveIndex.producerSessions` |
| PostgreSQL | `PostgresSearch`: the resolution (`ProducerSessionRows` for producers' ids), one predicate `ch.session_id=ANY(?)` (`s.id=ANY(?)` for facets and tags) where a scope is given, the exact leg (`SemanticLeg.scoped`); no migration |
| In memory | `MemorySearch`: the same rule over its reading |
| Contract | `SearchIndexContract`, `ArchiveIndexContract`: the new cases on both stores |
| MCP | `Mcp.scala`: the arguments, the schema, the text |

### 5.5 The model and R6

The generated decoder refuses an object with a member missing (`BaboonJsonCodec.getField`), `opt` members too. So a
member added to `SearchFilter` **breaks every existing WebSocket client's `Search` and `Facets`** (an older CLI in
session mode, an open dashboard tab): `invalid payload` where it is answered today. And a newer client's member
would be ignored by an older server: a scoped search answered unscoped, silently. Hence, as the claim order's
operations did ("additive in 1.9.0"): `SearchFilter`, `SearchQuery`, `Search` and `Facets` stay as they are; the
model gains `data SessionScope { sessionIds: lst[uid] producerSessionIds: lst[str] }` and the operations
`ScopedSearch { query scope }` and `ScopedFacets { filter scope }`, answered with the existing `Result.Search` and
`Result.Facets`. An older server refuses them explicitly. The MCP arguments are parsed by hand and are optional:
an existing MCP client's calls are unchanged. With no scope `PostgresSearch` builds the statements it builds today,
byte for byte, and runs no other (the statement trace of slice F8, before and after).

**Order of building**: the port, both stores, the contract cases and MCP first (the agent's path); then the two
operations with the CLI's `--session`/`--producer-session` for `search` and `facets`. `tools/list` changes for every
client (new optional arguments, new text; `get_session`, `get_chunks`, `get_messages` no longer list `sessionId`
as required). No answer to an existing call changes.

### 5.6 What a member of a shared group can still do with a producer's id

Own first closes the case of a session that its owner has uploaded: nothing another member uploads under the same
id enters the owner's scope or is read in its place. One window stays. Before the owner's session is uploaded at all
(a session's first minutes, or as long as it never pauses for the collector's quiet window, section 8), the owner
owns no session of the id, and a member who uploads a session under it is what the id names for the owner. It is
bounded by what the member must know: the id of a session that is not archived yet. Pi draws it as a UUIDv7 (48 bits
of time, 74 random), Claude Code and Codex as UUIDs: not guessable, so the member needs the id from outside the
archive (a pasted log, a shared screen). Every hit and every `get_session` answer carries `session.ownerId`, and
`whoami` the caller's id: the tools' text says that what a caller reads as its own has its own id there. A `conflict`
names only sessions the caller may read. Cases on both stores: `SearchIndexContract` "a producer's session id names
the reader's own sessions …", `ArchiveIndexContract` "producerSessions: …".

### 5.7 The scoped search, measured, and what the cases' corpora were

`PostgresSearch`'s own scoped search, end to end (the resolution, the statement with its authorization and
published-revision joins, the page read), through the test adapter on an owned cluster (`review-1/
ScopeLatencyProbe.scala.txt`, `05-scope-latency.log`): one owner, **100 sessions of 1,000 pieces, vectors of 1024
dimensions** (`ch_search_chunks` 100,000 rows, 817 MB), a text that every piece matches, medians of five warm runs at
a load of 60 to 93:

| Scope | Semantic | Hybrid | Lexical |
|---|---|---|---|
| 1 session, 1,000 pieces | 30 ms | 63 ms | 25 ms |
| 20 sessions, 20,000 pieces (the bound of the existing exact pass) | 280 ms | 523 ms | 223 ms |
| 100 sessions, 100,000 pieces | 1.35 s | 6.0 s | 0.87 s |

Linear in the pieces. Hybrid is the costly one where the text matches every piece of the scope: its lexical leg ranks
them all. The configured statement deadline (30 s in the example) ends a ranking that is too slow; the caller then
gets `unavailable`, "semantic candidates incomplete: the pieces of the scope's sessions could not be ranked within
the statement deadline; name fewer sessions or use lexical mode" (`SemanticLeg.scoped`, held by
`SemanticLegBudgetTest`): the statement returns the whole window or nothing. (`measure/scope-and-lookup.txt`, part A,
is an earlier figure of a hand-written ranking statement without the joins: 0.80 to 0.92 s at 100 sessions; the table
above replaces it.)

The cases' corpora, all at 3 dimensions: `SearchIndexContract` "under a scope a semantic leg is complete …", both
stores: one owner, a session of 1,001 stored pieces at the query's vector (one above a leg's bound) and a session of
3 pieces away from it. `SemanticLegBudgetTest`'s scope case, PostgreSQL: 630 pieces, 400 of another owner nearest to
the query and 230 of the reader in 13 sessions, under budgets (1, 0, 1) that fail the reader's unscoped and filtered
searches. No contract case holds more than 1,004 pieces: scale is the probe's, not a case's.

## 6. Options weighed

| Requirement | Option | Cost | Verdict |
|---|---|---|---|
| R1 | a member of `SearchFilter` | breaks existing WebSocket requests (5.5) | no |
| R1 | a scope beside the filter, at the port and in MCP; new operations for the WebSocket | two operations, one type | **yes** |
| R1 | a `session:` term in the lexical query | the query language is PostgreSQL's `websearch_to_tsquery`, not ours; semantic mode has no query language | no |
| R2 | one argument that takes either id | two namespaces in one field; an id's meaning depends on what exists | no |
| R2 | `producerSessionIds` / `producerSessionId`, explicit | a lookup statement over the reader's sessions (5.3) | **yes** |
| R2 | a lookup tool (`find_sessions`) | a new tool changes the tool set the relevance evaluation pins (`agent_protocol_v3.mjs`) | later, with a WebSocket operation |
| R2, not unique | the first match | reads another session silently | no |
| R2, not unique | scope: the union; read: the one main session, else `conflict` | | **yes** |
| R3 | the scope inside the per-row authorization subquery only | correct, and scans every piece of the corpus for an empty text | no |
| R3 | resolve to readable ids, then a predicate on the indexed column | one or two short statements when a scope is given | **yes** |
| Semantic | the existing two passes | an index pass that cannot reach the scope; `unavailable` above 20,000 pieces | no |
| Semantic | exact over the scope | linear in the scope's pieces | **yes** |

## 7. R4: this session and the subagents it started

The archive holds the relation as data only for Claude, where it is the shared `producerSessionId`: a scope by the
producer's id is already "the session and its subagents" there, and is built with R2. For Pi it holds a path
(`ch_epochs.raw_path`), and `CONTRACT.md` rules that out as provenance ("No title, … filename, producer session ID
or raw `parentSession` link affects classification … Missing provenance is never inferred or backfilled"). So for Pi
it is **the next slice**, as follows.

- **What the collector records**: for a transcript under the `pi-subagents` layout, the name of the directory above
  `sessions/` (the starting session's producer id), which it already reads. Nothing for Claude (the identity has it)
  and nothing for Codex (a fork's parent is not a subagent relation).
- **Where it travels**: not in `SourceIdentity` (it is the source key: a new member makes every Pi subagent session
  a new source) and not in any existing type (5.5: an older collector's request would no longer decode). A new root
  type and route, `POST /api/ingest/relations { source: SourceIdentity, startedBy: str }`, idempotent, sent after a
  source's first acknowledged upload; an older server answers 404 and the collector holds the relation back, as it
  does for part uploads. Stored in `ch_source_relations(session_id, started_by)` with an index on `(started_by)`.
  The cheaper alternative, a tag `started-by:<id>`, needs no server change and fills the tag catalog and the facets'
  top 100 with one tag per starting session.
- **Old sessions**: the collector sends the relation for every Pi subagent transcript it still finds on disk (it
  knows their sources from its spool). Sessions whose file is gone stay without one unless the owner decides on a
  backfill from `ch_epochs.raw_path`, which the rule quoted above forbids today.
- **The scope**: a flag `withSubagents` beside `producerSessionIds`: the sessions the ids name and the sessions
  whose recorded starter is one of them, resolved with the same own-first rule. The directory names the session
  that started the whole tree, so nested subagents need no recursion.

## 8. R5: what its own session said some minutes ago

Nothing is built. What it would take, by lag (3, row 4):

1. **Not uploaded** (the quiet window; the larger part for a busy session). The collector would have to upload a
   file that is being written: its complete lines, as an append to the open source, on a period instead of on
   quiet. `quietMs` is configurable (0 = at once) and applies to every root; a per-root or per-format value, or an
   age bound ("upload after at most N minutes without quiet"), is a collector slice. Each upload is a revision and
   an indexing job; a Running job keeps its claim against a newer head, so a session uploaded every minute is
   indexed at the pace of its jobs, one behind the other.
2. **Uploaded, not indexed.** Search cannot see it. The archive can: `get_messages(revision=<head>)` pages it, and
   `SearchSessionMessages` (the dashboard's Find: a literal over one session at a pinned revision, unindexed
   revisions included) is not an MCP tool. Exposing it is one tool over an existing operation; with a scope of one
   session it is the exact answer to "did my session say X". It is a new tool (6, the evaluation's tool set), so a
   slice of its own.
3. **Told to the agent** (built with Part C): a hit and `get_session` show `revision` and `indexedRevision`; the
   text says what the difference means and how to read the head.

## 9. What else follows

- **The dashboard's expression language**: a `session:<Chronicle id>` atom belongs there (the Archive already
  matches the producer's id as text; an exact atom would scope Archive and Activity jobs the same way). It is an
  atom of `ArchivePredicate` with its SQL in `PostgresArchiveIndex` and its row predicate in `ArchiveRows.holds`.
  Not built.
- **The Chronicle ClickHouse design** (`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`, not edited here)
  needs: the search adapter takes `SessionScope` in `search`, `facets` and `tags`; the scope is resolved to readable
  sessions in the read's state before every limit, bounded and refused beyond the bound (at most
  `SessionScopePolicy.maximumSessions` = 1,000 sessions after the rule of names, the store selecting one row beyond
  it; more is `invalid`, never a scope cut short; the resolution is not charged); a lookup of a reader's sessions by `producerSessionId`
  (an access path keyed by it, for the scope and for `ArchiveIndex.producerSessions`); under a scope the semantic
  leg is an exact scan of the scope's vectors and is complete; the cases come from the two contracts.
- **The relevance evaluation**: its genuine-agent leg gives the model the server's tool catalogue through the MCP
  tester (`McpToolModelCodec`, `LiveMcpRunTools.definitions = Mcp.definitions`), so the tools' text is a prompt of
  that leg, and `AGENTS.md` asks controlled live-provider cases with held-out content and runtime Context negative
  controls for a prompt change. Done without a provider: the controlled content and cases
  (`chronicle/eval/relevance/session-scope-fixtures.json`, held to the real runner's validator by a unit test) and a
  scripted-agent run through the MCP tester of an owned server (the model is given the new catalogue; its scoped
  calls are executed). **Not run: the live leg** (no network here); its command is in the evaluation's README.

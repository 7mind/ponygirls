# Unit `haystack-server`: data model, server, query, retrieval; where types and standard metadata fit

Repository copy at `a51164ae8`. Marks: **[O]** observed (file and line, or command and output), **[I]** inferred
(reasoning given), **[U]** unknown. Paths are relative to the repository root; `S/` abbreviates
`haystack/server/src/main/scala/haystack/`.

## 1. Scope and method

Read in full: `haystack/docs/{model,api,query,browsing,field-presentation,github-accounting,decisions}.md`,
`haystack/models/current.baboon`, all of `S/domain`, `S/query`, `S/application`, `S/http/{Mcp,Http,Wire,LiveHub}.scala`,
`S/storage/ItemRepository.scala`, `S/storage/postgres/{PostgresItemRepository,PostgresSearch}.scala`,
`S/retrieval/HaystackRetrieval.scala`, `S/Config.scala`, `S/auth/{Auth,AccountService}.scala`, the migrations
0001 to 0007, `haystack/cli/src/{main,writes,human}.ts`. Read in part: the ClickHouse storage
(`ClickHouseItemRepository`, `HaystackRows`), `shared/retrieval-core/.../Retrieval.scala`, grep of
`shared/retrieval-postgres`, `haystack/web/src` (`browse-state.ts`, `Browse.tsx`, `Record.tsx`, `RecordEditRail.tsx`,
`fields.ts`), `nix/nixos/haystack.nix` (options), `haystack/server/README.md` (grep).

Ran, read-only, on the live instance: `haystack help [cmd]`, `whoami`, `values`, `analyze`, `complete`, `search`,
`get`, `retrieve`. Three scratch probes are beside this report: `probe_fields.py` (does text search reach
`fields`?), `probe_puts.py` and `probe_puts2.py` (re-read the 321 logged MCP `put` calls from the session files
named in `data/events.jsonl` and classify them; they print counts only).

Not done: no `put` of any kind (so the MCP failure texts are taken from the code and from the logged results, not
provoked); the shared retrieval stores for PostgreSQL and ClickHouse were grepped, not read; `StoreTransfer` and
`StoreMigration` only as far as the record types; no test was run; the server's configuration on the host was not
read (the deployed retrieval policy is inferred from the answers of `retrieve`).

## 2. Findings

### 2.1 Capability inventory

**Document shape and validation** [O `S/domain/DocumentCodec.scala:15-95`]

| Member | Required | Rule |
|---|---|---|
| `title` | yes | nonempty string, at most 512 UTF-16 units |
| `description` | yes | nonempty string, at most 64 KiB |
| `fields` | yes (must be present) | any JSON value, null included; depth at most 64; a string leaf at most 256 KiB |
| `type`, `status`, `importance` | yes | nonempty string, at most 128; no vocabulary |
| `human-attention` | yes | exactly `required` or `cleared` |
| `links` | no (absent = none) | at most 256 pairs `[link_type, "project:item"]`; type nonempty, at most 128; target a canonical key |
| `tags` | no (absent = none) | at most 64 strings, each nonempty, at most 128, no surrounding whitespace |

Any other top-level member is refused (`:24`, `:56`). The whole document is at most 1 MiB (`:15`, `:45`), numbers
keep their spelling, duplicate keys and NUL are refused (`:27-29`, `:137-160`). The request body is at most 3 MiB
(`S/http/Wire.scala:14`).

**Keys** [O `S/domain/QualifiedId.scala:8-74`]: `project:item`, each component 1 to 256 UTF-16 units and at most
1024 bytes, characters outside `A-Za-z0-9-._~` percent-encoded with upper-case hex, exactly one colon,
case-sensitive, immutable. No project objects: the first item creates the namespace (`docs/model.md:50`).

**Compare-and-swap and replay** [O `S/storage/ItemRepository.scala:62-73`, `S/domain/OperationEnvelope.scala:15-63`,
`S/storage/postgres/PostgresItemRepository.scala:110-130`]: `expected_revision` 0 creates and fails `conflict` if
the key exists; n > 0 replaces only revision n (`not-found` if absent, `conflict` otherwise). A write is identified
by (user, token, `request_id`). The ledger is consulted before the CAS: same identity and same digest returns the
recorded outcome with `replayed`; same identity and another digest is `replay-conflict`. The digest
`haystack-op-scala-v1` is SHA-256 over `[format, encoding version, "v1", key, expected revision, document]`
(`OperationEnvelope.scala:18-24`): **the request ID and anything outside the document are not in it**. Final
refusals (`invalid-document`, `conflict`, `not-found`) are recorded under the request ID too (`:61`,
`PostgresItemRepository.scala:122-128`); `bad-envelope` and `invalid-id` are raised before acceptance and record
nothing. The ledger has no expiry (`docs/model.md:107`).

**History and restore** [O]: every revision keeps the whole document, its time, author and token ID
(`haystack/migrations/0001-initial.sql:29-39`). HTTP `history` lists revisions newest first
(`S/http/Http.scala:178-181`); `get` takes a revision. Restore is done by the client: the CLI and the dashboard
read the old document and `put` it as a new revision (`haystack/cli/src/main.ts:85`,
`haystack/web/src/Record.tsx:238-243`). MCP has no `history` tool; `get` accepts `revision`
(`S/http/Mcp.scala:28`).

**`search`** [O `S/query/Parser.scala:173-218`, `S/query/Evaluator.scala:12-72`, `S/query/Search.scala:20,122-139`]

- Attributes: `project:`, `id:"p:i"` (exact), `type: status: importance: human-attention:` (equality),
  `created-by: modified-by:`, `created-at`/`modified-at` with `= != < <= > >=` and a quoted UTC instant,
  `archived:true|false|all`, `tag:`/`tags:`, `field["/ptr"] OP literal`, `exists["/ptr"]`,
  `link:["type","p:i"]`, `linked-to:"p:i"`, `linked-from:"p:i"`; `AND`/`OR`/`NOT`/`-`/parentheses, juxtaposition
  is AND. Bounds: 4096 characters, 512 tokens, 128 nodes, depth 16 (`S/query/Model.scala:39-43`).
- Archive default: without an `archived:` or `status:archived` atom the whole expression is ANDed with
  `NOT status:archived` (`S/query/Model.scala:44-59`).
- **Text search covers `fields`.** The corpus is title, description, each tag and every string leaf of `fields`
  (`S/query/Text.scala:15-26`; stored as `item_search.words/segments`, `PostgresItemRepository.scala:146-154`).
  Words are NFKC and lower case, no stemming; an unquoted atom needs all its words anywhere in the item, a quoted
  atom a contiguous sequence inside one string. Live check [O `probe_fields.py`]: for 3 of 3 items, a word that
  occurs only in `fields` matched with `search`, and `retrieve --mode lexical` did not return the item.
- `field[...]`: equality and inequality for strings, booleans and null; ordering only between numbers
  (`Evaluator.scala:63-72`). A string ordering is accepted and silently false [O: `haystack analyze 'field["/a"] >
  "x"'` is valid; the same form over an existing member returned 0 items]. No prefix match, no membership test
  on an array (an index must be named), no prefix match on keys.
- Sorting: `key title project type status importance human-attention modified-at revision`, byte order
  (`Search.scala:20,39`); not `created-at`, not a field. Only the HTTP route takes `sort`
  (`Http.scala:167-170`); **MCP `search` has no sort argument and always answers in key order**
  (`Mcp.scala:30,88`). The CLI defaults to `modified-at desc` (`cli/src/main.ts:53`).
- Paging: limit 1 to 100, default 20, opaque cursor bound to query, project, limit and sort
  (`Search.scala:80-119`); no totals. Summaries hold key, revision, title, type, status, importance, attention,
  tags, modification time and author: no description, no creation data, no fields (`current.baboon:20`).
- Helpers, HTTP and CLI only (not MCP): `values` for `type`, `status`, `importance`, `tags`, at most 100 values
  in byte order, no counts (`PostgresItemRepository.scala:69-76`); `complete` (built-in names, values of those
  four attributes, up to 20 keys containing the fragment; `:78-87`); `analyze` (diagnostics with spans).
  [O live] `values project` answers `not-found`; `complete 'project:'` offers nothing; `values tags` returned
  exactly 100 tags, the last beginning with "b": the rest of the vocabulary cannot be listed.

**`retrieve`** [O `S/retrieval/HaystackRetrieval.scala:14-66,98-109`, `shared/retrieval-core/.../Retrieval.scala:79-95`,
`CandidateSql.scala:27`]: the index holds, for each item, chunks of title, description and each tag when
`includeMetadata`, plus the string leaves of `fields` under the operator's `approvedFieldPrefixes`. Each string is
cut every `maxChunkBytes` (default 8192) on code points, without overlap. Attributes `project`, `type`, `status`,
`importance`, `human-attention` are stored with the projection (`:63`), but the query filters by project and
archive flag only (`:104`). Lexical leg: PostgreSQL `to_tsvector('english')` with `websearch_to_tsquery`
(English stemming; [I] every term must occur in one chunk, as that function ANDs terms). Semantic leg: one vector
per chunk; hybrid is reciprocal-rank fusion (constant 60) over a window of 1000 candidates per leg, one hit per
item by its best chunk. `pending` counts in-scope items whose current revision is not yet embedded (a worker
embeds after the commit); lexical reports 0. Defaults: `nix/nixos/haystack.nix:241-249` (`approvedFieldPrefixes
= []`). Live [O]: default mode answered `Hybrid`, `pending "0"`, candidate window 191; no hit carried field
`fields` (3 lexical queries of up to 50 hits).

**Links** [O]: stored as written, no existence check (`DocumentCodec.scala:70-84`); `get` does not resolve them.
Items that link TO a given item: `linked-to:"p:i"` (`Parser.scala:198`, `Evaluator.scala:44`, SQL over
`item_links` with an index on the target, `PostgresSearch.scala:63-65`, `0001-initial.sql:41-51`); the dashboard
uses exactly this for "Incoming" (`Record.tsx:69,154`). `linked-from:"p:i"` is the opposite direction.

**Tags** [O]: exact, case-sensitive; `tag:` predicate with a GIN index (`0003-tags.sql`), part of the text corpus
and of the retrieval chunks, shown in summaries.

**`watch`** [O `S/http/Http.scala:256-302`, `LiveHub.scala:20,48-51`, `S/application/ItemService.scala:28`]: a
WebSocket that sends `changed{key,revision}` for each fresh commit, to browser sessions only (cookie and allowed
Origin: `Http.scala:259,267`; CLI help: "Requires a password session, not a bearer token"), 8 sockets per
principal, process-local. An agent token cannot subscribe.

**Dashboard** [O `docs/browsing.md`, `web/src/browse-state.ts:11-19`, `Browse.tsx:70-84`, `Record.tsx`,
`RecordEditRail.tsx:6-8`, `fields.ts:17-27`]: one sortable table for Browse and four presets (Inbox
`human-attention:required`; Upstream `type:github-issue OR type:github-pr`; Skill drafts `type:skill-draft`;
Archive); toggles "Needs review", "Modified by me", "Archived"; the query language with completion; a ranked
Search view; a record view with typed `md`/`code`/`text` nodes rendered (top-level members of `fields` only),
raw JSON, outgoing links with "dangling" and "archived" chips, incoming links, history, comparison of revisions,
restore, "Clear attention", and an editor (typed content or raw JSON, metadata with suggestions, CAS). It
**cannot create a record** (the three `api.put` call sites all write existing items: `Record.tsx:209,241`,
`RecordEdit.tsx:130`) and has no list of projects (project is a column, a sort key and a predicate).

**CLI** [O `haystack help`]: `get search history put edit archive unarchive attention restore pending replay
reconcile retrieve analyze complete values watch whoami call` and account commands. `put` generates the request
ID itself; `edit`, `archive`, `attention`, `restore` are read-modify-write on the client
(`cli/src/main.ts:65-92`); an uncertain write is kept and blocks further writes of that principal until replayed
(`cli/src/writes.ts:15-20`).

**Storage backends** [O]

| Backend | Keeps | Search |
|---|---|---|
| PostgreSQL (default) | `items` (JSONB projection and authoritative text), `item_revisions`, `item_links`, `write_requests`, `item_search`, `item_tag_values`; indexes on type, status, importance, attention, tags, words, link target (`migrations/0001`, `0002`, `0003`, `0006`) | SQL compiled from the query (`PostgresSearch.scala`); field predicates scan (`docs/query-perf.md`) |
| ClickHouse | rows of kinds `haystack.item/weight/revision/document/write/identity` in one table (`HaystackRows.scala:21-49`) | every search reads all current items and evaluates in the process (`ClickHouseItemRepository.scala:30-36,78-87`) |
| Memory | test double (`ItemRepository.scala:93-145`) | reference evaluator |

The retrieval index is a shared library with its own tables or rows; a commit and its projection are one
transaction (`S/storage/HaystackStorage.scala:12-22`).

### 2.2 What the code does with `type`, `status`, `importance`, `human-attention`

- **Server, `type`** [O]: nothing beyond storage, equality, sort, `values`/`complete` and a retrieval attribute.
  `GithubIdentity` and `ProtectedFields` (`S/domain/GithubIdentity.scala`) implement the GitHub key derivation and
  the "do not overwrite human edits" rule for `github-issue`, `github-pr`, `skill-draft`, but **no production code
  calls them** (`grep -rl "GithubIdentity\|ProtectedFields"` finds the file and its test only). The accounting
  discipline is prose for agents, not behaviour.
- **`status`** [O]: `archived` is the one reserved value: the search default, the `archived:` selector, the
  retrieval archive flag (`HaystackRetrieval.scala:64`), the dashboard chips, the CLI commands.
- **`importance`** [O]: no behaviour and no order: sorting is by bytes, so `high < low < medium < normal`
  (`docs/query.md:119-121`).
- **`human-attention`** [O]: the only validated vocabulary; drives the Inbox and "Clear attention".
- **Dashboard** [O]: two type-specific list presets, a namespace chip on them (`Browse.tsx:543`), icons for
  `fact todo decision note skill-draft github-issue github-pr` (`Browse.tsx:81-84`, `Record.tsx:19-22`), a
  notice on skill drafts (`Record.tsx:345-346`).
- **Where the "conventional values" live** [O]: `docs/model.md:79-82` (`todo fact github-issue github-pr
  skill-draft`, `actual`, `high low`); examples in `docs/query.md` and in the MCP instructions (`Mcp.scala:19`,
  `type:todo`); the CLI help (`type:fact and importance:high`); `RecordEditRail.tsx:6-8` (types `todo fact
  decision note github-issue github-pr skill-draft`; importance `low normal high critical`); the dashboard
  presets; the unused Scala helpers; the agent prose. There is no single source, and the lists disagree: the
  docs say `high`/`low`, the dashboard offers four levels, the live store holds `high low medium normal`
  [O `haystack values importance`], and the 321 logged puts used `low` 224, `medium` 94, `high` 2, `normal` 1
  [O `probe_puts.py`].

### 2.3 The write path as a first-time writer meets it

**Every failure text is the code repeated.** The validator has specific messages ("invalid link tuple",
"document fields required", "unknown document field"), but both transports replace the message by the code with
spaces: `S/http/Http.scala:112-115` and `S/http/Mcp.scala:63`. The MCP failure also omits two things the HTTP
`Failure` carries: `currentRevision` on a conflict and the diagnostic spans of an invalid query (`Mcp.scala:64`
against `Http.scala:104,107`). The CLI maps codes to its own fixed sentences (`cli/src/core.ts:73-76`) and prints
span offsets without their messages [O: `haystack search 'foo:bar' --json` answers `"message":"query rejected",
"spans":[{"start":0,"end":7}]`, while `analyze` gives `unknown attribute 'foo'`].

| Code as MCP shows it | Raised for (message in code, never sent) | Tells how to fix? |
|---|---|---|
| `error bad-envelope: bad envelope` | missing or mistyped argument; `request_id` not a UUIDv7; `expected_revision` not an integer; `document_json` not parseable, duplicate keys, more than 1 MiB | no |
| `error invalid-id: invalid id` | key without exactly one colon, or with an unencoded character | no |
| `error invalid-document: invalid document` | any of about 20 shape rules of §2.1; recorded under the request ID | no |
| `error conflict: conflict` | key exists (create) or revision moved | no, and the current revision is withheld |
| `error not-found: not found` | `expected_revision > 0` for an absent key; `get` of an absent key | partly |
| `error replay-conflict: replay conflict` | same `request_id` with a changed call, also after a recorded refusal | no |
| `error invalid-query: invalid query` | any query diagnostic | no; position and reason withheld |
| `too-large`, `rate-limited`, `unavailable`, `unauthorized` | transport and store | by their names |

A trap follows from recording refusals: after `invalid-document` or `conflict`, the corrected call must carry a
**new** request ID (the old one now answers `replay-conflict`), while the instructions stress keeping the ID.

**What the logs show** [O `probe_puts.py`, `probe_puts2.py`, over the 321 MCP `put` calls of F8]:

- 33 calls failed `invalid-document`. **All 33 had the same cause: `links` not written as pairs** (45 elements
  were plain strings, 7 were objects with `rel` and `key`, `target` or `href`). The answer was "invalid
  document". Each retry re-sent the whole document (median `document_json` 9,172 characters, 90th percentile
  15,514, largest 29,568); 32 of 33 then succeeded, each with a fresh request ID.
- `status` was `actual` in 321 of 321 calls, `human-attention` was `required` in 318, `links` was empty in 273.
- 237 `get` calls answered `not-found` [O `data/events.jsonl`]; [I] many are existence probes before a create,
  since there is no create-or-update.
- Provenance is already improvised: `fields.provenance` in 108 of 321 documents (83 a free-text string, 25 an
  object with 25 or more different key names; a session ID in 3), `fields.host` in 10, `fields.origin` in 4.

**MCP `search` output hides its own truncation** [O]: the text content is one line per item, with no cursor and
no sign that more exist (`Mcp.scala:90`; the cursor is in `structuredContent` only). In the Pi logs the tool
result holds only the text part (284 of 284 recent `search` results; `details` holds only `server` and `tool`).
Of 1,109 successful searches, 266 returned at least `limit` lines; one call in the whole corpus passed a cursor.
The same holds for `get`: the document is in the text; for `put`: `put <key> revision N`.

### 2.4 Retrieval coverage

`fields` is already supported by the projection code: each string leaf whose pointer starts with an approved
prefix becomes chunks with field `fields` and its pointer (`HaystackRetrieval.scala:56-62`); the empty prefix
approves every string leaf (`:11-13`). It is switched off by configuration (`nix/nixos/haystack.nix:244`). A
change of the policy changes its identity (`:22`), so the next start projects every item again
(`haystack/server/README.md:123-127`: measured 7 to 10 ms per item on PostgreSQL, 22 to 25 ms on ClickHouse) and the worker embeds the new chunks.
Limits: a prefix is a pointer, so "the `content` of every typed `md` node" cannot be expressed (each member name
needs its own prefix, and `/name` also admits the leaf `"md"`); the empty prefix also embeds identifiers, URLs,
code and provenance strings; the embedded text leaves the server for the configured embedding endpoint ([I] the
reason for "operator-approved").

### 2.5 Other limits [O unless marked]

1. No delete and no expiry (`docs/model.md:99`); a mistaken or secret-bearing record can only be overwritten,
   and its history stays readable.
2. Every authenticated user reads and writes everything (`docs/query.md:64`, CLI help); no per-project access.
3. No list of projects, no counts, no facets; `values` is cut at 100 in byte order.
4. MCP lacks `history`, `whoami`, `values`, `analyze`; the activity project reaches the agent only through prose.
5. Whole-document writes only; each revision stores the document again, so a note that grows by appending costs
   quadratic storage and a full re-send per append.
6. `retrieve` hits carry key, revision, pointer, snippet and score, not title or type (`current.baboon:32`); the
   agent needs a `get` per hit to learn what it found.
7. The wire model is one version changed in place with strict decoders (`docs/api.md:151-154`): a new member of
   `Summary`, `Item` or `PutResult` requires the CLI and the dashboard to be upgraded with the server. MCP tool
   input and output are built by hand (`Mcp.scala`) and are free of this.
8. Only `retrieve` refuses unknown argument names (`Mcp.scala:94`); `get`, `put` and `search` ignore them.
9. Free-text atoms are false for items whose creator or last author disabled indexing (`docs/query.md:100-103`).

## 3. Problems, ranked

1. **Refusals carry no reason** (§2.3). One undocumented shape rule caused every logged validation failure, and
   the server knew the reason each time. This is the cheapest large defect.
2. **The write call is heavy**: four required arguments, a client-made UUIDv7, the document as an escaped JSON
   string, seven mandatory members of which three are near-constant, no partial update, no create-or-update.
   It suits a careful accounting record and deters a quick note.
3. **Through MCP, `search` cannot sort or page, and says nothing when it truncates.** "The latest items of type
   X" cannot be asked; a quarter of the logged searches filled their page.
4. **`retrieve` does not see `fields`**, takes no type or tag filter, and names no title. A note whose substance
   is in `fields` is invisible to the tool described as the one "to find items by words or meaning".
5. **No standard provenance.** The server knows user, token and time. Agents improvise `fields.provenance` in a
   third of their writes, in incompatible shapes, so nothing can be queried by session, host or path.
6. **No discoverable vocabulary.** Types, importance levels, tags and projects cannot be listed through MCP;
   the conventions live in seven places that disagree.
7. **Types have no behaviour.** The only type-aware code in the server is unused; the dashboard hard-codes two
   type views and cannot create records.
8. **Structural limits** for broader use: no delete or expiry, no access separation, growth by whole revisions,
   weak field predicates (no prefix, no array membership, no string order), no change feed for tokens.

## 4. Proposals, ranked

### P1. Say why a call was refused (small; no model, storage or digest change)

- *Change*: in `Http.failure` and `Mcp.toolFailure`, send the `Fault` message for `invalid-document`,
  `invalid-id`, `bad-envelope`, `conflict`, `not-found`, `replay-conflict`; send the first query diagnostic with
  its span for `invalid-query`; add `currentRevision` to the MCP failure. Rewrite the validator messages to name
  the member and the expected shape, never the submitted value (this keeps `docs/api.md:53`). In
  `DocumentCodec.validateShape` collect all violations instead of stopping at the first.
- *Draft texts*: `document.links[0] must be a pair [link_type, "project:item"], for example
  ["relates-to","proj:item"]; a URL belongs in fields`; `document.status is missing (usual value "actual")`;
  `document has a member outside title, description, fields, type, status, importance, human-attention, links,
  tags; put other data under fields`; `conflict: the item is at revision 7; get it, reapply the change, put with
  expected_revision 7 and a new request_id`; `the item exists at revision 3; expected_revision 0 only creates`;
  `this request_id already identifies another call, whose outcome (a refusal included) is recorded; a corrected
  call needs a new request_id`; `unknown attribute 'foo' at 0..7; quote free text that contains a colon`.
- *Files*: `S/http/Http.scala`, `S/http/Mcp.scala`, `S/domain/DocumentCodec.scala`, `QualifiedId.scala`,
  `OperationEnvelope.scala`; `cli/src/core.ts:73-76` (show the server's message); `docs/api.md`; tests
  `DocumentCodecTest`, `ServiceContractTest`, `RetrievalSurfaceTest`, CLI tests.
- *Risk*: a message that interpolates input by mistake; guard with a test that every such message is free of
  the submitted strings. Recorded outcomes already store the message (`PostgresItemRepository.scala:157-160`).
- *Check*: share of `put` calls answered `invalid-document` (now 33 of 321) and the number of calls between a
  refusal and the next success.

### P2. A lighter `put` on MCP (small to medium; no Baboon change, no migration)

- *Schema draft* (`Mcp.scala:29`): `put {key, expected_revision, document?: object, document_json?: string,
  request_id?: string}` with exactly one of `document` and `document_json`.
- **`request_id` optional**: when absent the server makes a UUIDv7 and returns it in the receipt. The replay
  contract is untouched for callers that send an ID: the ledger, the digest (which never contained the ID) and
  `replay-conflict` work as now. What a caller without an ID gives up is the exact replay of an uncertain
  outcome; what protects it is the CAS: a repeated create answers `conflict` (the item exists), a repeated
  update answers `conflict` (the revision moved), and a `get` shows whether its content is there. Alternative
  considered: derive the ID from the operation digest, which makes an identical retry replay automatically; it
  makes recorded refusals permanent for that exact call (an `invalid-document` would survive a later relaxation
  of the validator) and needs a non-v7 ID form. I would take the random ID.
- **`document` as an object**: take the subtree from the lossless parse of the request body (`Wire.parse`
  already runs it, `Wire.scala:15-18`) and encode it; the digest then equals that of the same document sent as
  a string. Caveat to state in the tool description: a client that builds JSON with binary doubles has already
  rounded integers beyond 2^53; `document_json` remains for exact numbers.
- **Defaults**: `status` "actual", `human-attention` "cleared", `importance` "normal", `fields` `{}` (`links`
  and `tags` already default). They must be written into the stored text at acceptance, not applied on read:
  the PostgreSQL predicates read the stored members, and a missing `status` would make `NOT status:archived`
  null and hide the item (`PostgresSearch.scala:40,47-48`). The digest stays over the document as submitted, so
  an identical retry still replays. Consequence to decide (question 1): `get` returns members the writer did
  not send. `type` stays required: it is the one member that classifies.
- **Receipt**: text `put p:i revision 1 request_id 0193…; defaults: status=actual, human-attention=cleared;
  warnings: …` (warnings in P5); refuse unknown argument names in `get`, `put`, `search` as `retrieve` does.
- *Files*: `Mcp.scala`, `OperationEnvelope.scala` (normalisation after the digest), `ItemService.scala`,
  `docs/model.md` §2 and §3, `docs/api.md`; tests `OperationEnvelopeTest`, `DocumentCodecTest`,
  `HistoricalAdmissionTest` (it pins the admission of the old validator), `RepositoryContractTest`. The HTTP
  `PutRequest` can stay as it is.
- *Effect*: a note becomes `put {key, expected_revision: 0, document: {title, description, type}}`.
- *Check*: argument size and error rate of `put`; number of distinct non-accounting types written per week.

### P3. Make MCP `search` and `retrieve` answers usable as text (small)

- `search`: add `sort` (the nine fields) and `direction`; keep key order as the default so that existing
  cursors and the documented contract hold. End the text with `20 shown; more exist: repeat the call with
  cursor "<cursor>"` or `end of results`. Add the modification date to each line.
- `retrieve`: add `type` and `tag` filters (the attributes are already indexed, `HaystackRetrieval.scala:63`;
  tags would need an attribute per tag; whether the index admits a repeated key is [U]) and print title and type per hit, read from the hit's own revision so
  that the rule against relabelling a published hit holds (`docs/api.md:101-102`).
- `get`: an optional `fields: false` (metadata and description only) for large records.
- *Files*: `Mcp.scala`, `HaystackRetrieval.scala`, `docs/api.md`; `RetrievalSurfaceTest`.
- *Check*: calls with a cursor against full pages (now 1 against 266); `get` calls per `retrieve`.

### P4. Retrieval over text held in `fields`

- *Today, for an agent* (prose, no code): write the findable substance into `description` (up to 64 KiB, chunked
  and embedded), keep the title specific, add tags; keep long bodies in `fields` as `md` nodes, where `search`
  words and phrases reach them and `retrieve` does not.
- *Option a, configuration only*: set `smind.services.haystack.retrieval.approvedFieldPrefixes` to the member
  names that a type catalogue reserves for prose (for example `/body`, `/notes`, `/summary`, `/skill/content`)
  and give the policy a new `policy` name. Cost: one start that projects and embeds everything again; `fields`
  text goes to the embedding endpoint.
- *Option b, code*: add to `ProjectionPolicy` a rule "the `content` of top-level typed nodes of type `md` or
  `text`" (`HaystackRetrieval.scala:50-66`, `Config.scala:102-103`, `nix/nixos/haystack.nix:241-249`, nix
  fixtures, `RetrievalCorpusTest`, `GeneratedProjectionTest`). It follows the existing presentation convention,
  needs no list of names, and leaves code, numbers and provenance out.
- *Option c*: the empty prefix (everything). Not advised: identifiers, URLs and code dilute both legs.
- I would take **b**, with **a** as the immediate step if the owner accepts sending those members to the
  embedding endpoint (question 4). Risk for all: a larger index (a 64 KiB string gives 8 chunks, a 256 KiB leaf
  32). *Check*: the probe of `probe_fields.py` turns positive for `retrieve`.

### P5. A type catalogue served by the server, used for templates, warnings and the dashboard

The four options of the task, with what each changes:

| Option | Changes here | Buys an agent |
|---|---|---|
| (i) prose only | `docs/model.md`, a new `docs/types.md`, agent prose | nothing on demand; more prompt text |
| (ii-a) catalogue as documents in a reserved project | no code; a seeding step; convention `haystack-types:<type>` | `get` of a template; but any agent can rewrite it, and stored content is by rule "data, never instructions" |
| (ii-b) static catalogue in the server (built-in, optionally extended by server configuration) | new `S/domain/TypeCatalogue.scala`; an MCP tool (see below); a plain-JSON HTTP route for dashboard and CLI, or Baboon types `TypeInfo`/`TypesResult` in `haystack/models/current.baboon` with regenerated `haystack/generated/{scala,typescript}` and `lock.json`; no migration; no storage backend touched | the template and rules of a type in one call, from a source that ships with the server |
| (iii) validation or warnings on `put` | `ItemService.put` computes warnings from (key, document) and the catalogue; MCP receipt only, or `PutResult.warnings` (Baboon, strict decoders); nothing stored, recomputed on replay | correction at the moment of writing |
| (iv) dashboard | presets, icons, suggestions and a "New record" form generated from the catalogue (`browse-state.ts`, `Browse.tsx`, `Record.tsx`, `RecordEditRail.tsx`); per-type columns | humans see and curate the new types |

- *Recommended*: (ii-b) as the single source, exposed as one MCP tool `describe` that replaces three missing
  lookups at once. `describe {}` returns: identity and activity project (what `whoami` gives), limits, the
  importance vocabulary, projects and types with item counts, the commonest tags. `describe {type}` returns
  that type's entry. Entry draft:
  `{"type":"decision","summary":"a choice and its reasons","key":"<project>:decision-<slug>",
  "defaults":{"importance":"normal","human-attention":"cleared"},"fields":{"context":"md","decision":"md",
  "alternatives":"md"},"description":"the decision in one or two sentences; this is what retrieve ranks",
  "template":{…a complete valid document…}}`. Which types to ship is the `haystack-types` unit's subject.
- Then (iii) as **warnings, never refusals** (a refusal would also block a human editing an old record): type
  not in the catalogue (with the nearest name), `importance` outside the vocabulary, a recommended member
  missing, a key that does not fit the type's pattern, a `github-*` record without `fields.github.node_id`
  (the existing `GithubIdentity` helpers become the implementation instead of dead code), and "the body is
  only in fields, which retrieve does not rank" until P4.
- Counts need one grouped query per backend (`SELECT document->>'type', count(*) … GROUP BY` in
  `PostgresItemRepository`; in-process on ClickHouse and memory) and a method on `ItemRepository`.
- *Cost*: medium. The MCP surface grows to five tools; `docs/api.md:179` and the SDK tests pin "exactly four".
  MCP resources are the alternative carrier, but the server declares only tools (`Mcp.scala:44,47`) and whether
  harnesses surface resources is [U] (harness unit).
- *Check*: number of distinct types in use; share of GitHub records typed `fact` (F1); `describe` calls per
  session with a `put`.

### P6. Standard provenance

How things stand: a principal is `Principal(userId, userType, tokenId)`, found by the SHA-256 of the bearer token
among the configured or issued tokens, or by a browser session (`S/auth/Auth.scala:104`,
`AccountService.scala:33-34,70`). Author and time are stamped by the server (`ItemRepository.scala:69-71`) and
the token ID is kept per revision. A per-request context is **in reach but not passed**: the `/mcp` route holds
the request with its headers (`Http.scala:196-205`), but calls `Mcp.handle(principal, body)`, and
`ItemService.put` receives only the principal (`ItemService.scala:22`).

| | (i) convention in the document: `fields.origin` | (ii) request context kept per revision | (ii') request context merged by the server into `fields.origin` |
|---|---|---|---|
| Queryable today | yes, by equality: `field["/origin/session"] = "…"`, `exists["/origin"]`; [I] a quoted path such as `"/home/u/proj"` matches as a word sequence anywhere in the item | no | yes, as (i) |
| Prefix, sort, summaries | no, no, no | whatever is built | no, no, no |
| Wire model | none | `ClientContext` on `Item`, `RevisionInfo`, perhaps `Summary`: Baboon change in place, clients upgraded together | none |
| Storage | none | PostgreSQL: migration `0008` adding a nullable `client JSONB` to `item_revisions` and `items`, an index on the session, and the `Migrations.versions` list; ClickHouse: optional members in `RevisionRow` and the item head (a layout number bump); memory rows; `RevisionSnapshot` and the content digest of store transfer (`StoreTransfer.scala:15`) | none |
| Query language | none | new atoms `session: host: harness: model: path: repo: branch:` in `Parser.scala:188-218`, `Search.Builtins`, `Evaluator.scala`, `PostgresSearch.scala` | none |
| Replay digest | part of the document, so bound | **not bound**: a retry with the same ID and document replays the first outcome and keeps the first context. Binding it would turn a retry from a restarted session into `replay-conflict`; keep it outside and say so in `docs/model.md` §3.6 | merged after the digest is computed, as the defaults of P2 |
| Stored data | untouched | old revisions have no context | untouched |
| Per revision | through history (`get` with a revision) | yes, immutable | through history |
| Who fills it | the model, by hand, each time | the harness (headers of the MCP connection) or the CLI (from its environment) | the harness or the CLI |
| What a reader may trust | nothing beyond author, token and time; `docs/model.md:86-87` already calls it an unverified claim | the same: any token holder can send any header; it cannot be altered by later writers | the same; a later writer without context erases it from the current revision |

- *Draft of the member*: `"origin": {"session": "…", "parent_session": "…", "harness": "pi", "model":
  "provider/model", "host": "…", "path": "/abs/project", "git": {"remote": "…", "branch": "…", "commit":
  "…"}}`, every member optional, strings of at most 1024 characters.
- *Carrier draft for (ii) and (ii')*: request headers `X-Haystack-Origin-Session`, `-Parent-Session`,
  `-Harness`, `-Model`, `-Host`, `-Path`, `-Git-Remote`, `-Git-Branch`, `-Git-Commit` on `/mcp` and on
  `/api/v1/put`, and an optional `origin` object argument of the MCP `put` for clients that cannot set headers
  (the argument wins). Bounded, no control characters, at most 4 KiB together; an invalid value is dropped with
  a warning, never a refusal.
- *What is verifiable already*: the token ID per revision. If the operator issues one token per host and Unix
  account (the `clients` option maps exactly that, `nix/nixos/haystack.nix:222`), host and account follow
  from the token without any claim.
- *Recommendation*: (iii) "both", in two steps. **Step 1**: the convention `fields.origin` with the shape above,
  named in the catalogue of P5 and warned about when absent; the CLI fills it from its environment (the session
  variables of F7, hostname, working directory, git) unless told not to; the server merges the request context
  into it (variant ii') when `fields` is an object and the document carries no `origin` of its own. No model,
  migration or backend work; queryable at once with `field[...]`. **Step 2**, only when queries such as "every
  item this session touched" or summaries by host are wanted: the revision-level context of (ii), which costs a
  model change, a migration, three storage backends, the store transfer and the query language (large). The two
  then keep distinct meanings: the revision context says where a write came from; `fields.origin` (or
  `fields.source`) says what the record is about, which can be another session or repository.
- *Risk of step 1*: the stored document differs from the submitted one (question 1); a human edit in the
  dashboard keeps the previous origin unless the editor drops it.
- *Check*: share of new records with `origin.session`; a query by session returns the records of that session.

### P7. Partial update and create-or-update (medium to large; after P1 to P3)

- *Feasible on top of CAS*: every backend decides a commit in one unit of work from the current revision
  (`Mutation.decide`, `ItemRepository.scala:62-73`), so an operation "apply this change to the head" is atomic
  on all three. It needs: an operation kind beside "replace" in `AcceptedOperation`; a digest that binds the
  patch instead of the document, under a second format name; a migration relaxing the constraint that admits
  only `haystack-op-scala-v1` (`migrations/0007`, the `CHECK` on `digest_format`); a new MCP tool or argument.
- *Shapes*: (a) JSON merge patch with `expected_revision` (a smaller CAS write); (b) the same without it,
  applied to the head (last writer wins for the touched members only); (c) `append` of a value to an array or
  of text to a string member at a pointer, applied to the head: this is what journals, observation lists and
  tag additions need, and appends commute. Merge patch alone cannot append to an array and uses null to delete,
  while `fields` may hold null as a value, so (c) is a separate operation.
- *Create-or-update*: a sentinel "any revision" is a blind overwrite and defeats the design; I would not add it.
  A "create, or tell me the current revision" is already what P1 gives (`conflict` with the revision).
- *Cheaper stand-in*: none on the server without the ledger change; the CLI's `edit` is the client-side form.
- *Check*: characters sent per update of an existing record (now the whole document, median about 9 k).

### P8. Smaller items

- `values` for `project`, counts, and a larger bound (covered by `describe` in P5).
- One importance vocabulary (`low normal high critical`), stated in the catalogue, the docs and the dashboard.
- Dashboard: a "New record" form and a project list (after P5).
- Delete or expiry: see question 6. The retrieval projection already has an expiry slot
  (`SourceProjection.expiresAt`, set to none in `HaystackRetrieval.scala:64`).

## 5. Open questions for the owner

1. May `get` return a document that differs from the one submitted (defaults filled in, `origin` merged)? Today
   the stored text is the submitted document in canonical form. A "no" removes the defaults of P2 and variant
   (ii') of P6 and pushes both to the clients.
2. Should the type catalogue be fixed in the server, extensible by server configuration, or editable as
   documents? The last is the most flexible and makes templates writable by every agent.
3. Is client-claimed provenance enough, or should host and account be verifiable (one token per host and
   account, which works today)?
4. May text from `fields` be sent to the embedding endpoint (P4)? If only for some members, which?
5. Is a fifth MCP tool acceptable, given that the contract and its tests pin exactly four?
6. Is deletion or expiry wanted once agents store short-lived notes, and is separation of access by project
   needed before more sensitive working material is stored? Both are absent by design.

## Notes for other units (one line each)

- `harness`: in Pi the model receives only the text part of an MCP result (284 of 284 sampled `search` results),
  so only the text the server writes counts; `nix/hm/haystack.nix:171-177` already sets a header by a command at
  connect time, which is where a session header could come from.
- `haystack-prose`: the instructions never say that `search` text covers `fields`, that links are pairs, or
  that a corrected call needs a new request ID.
- `haystack-types`: `human-attention` was `required` in 318 of 321 logged puts; `fields.provenance` exists in
  108 of them in free shapes.

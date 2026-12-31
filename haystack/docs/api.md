# Haystack — sole current API (Scala port)

Authoritative model: [`models/current.baboon`](../models/current.baboon),
`haystack.api` **1.0.0**. Pinned Baboon 0.0.202 generates Scala and TypeScript
codecs. Only this version is registered.
No independent deployments require old DTOs/routes/codecs/cursors. Stored data,
credentials, history and acknowledged outcomes are separately preserved.

## First-party HTTP

`GET /api/versions` returns generated `VersionInfo(current,minimum,supported)`;
all three describe only1.0.0. `X-Haystack-Version: 1.0.0` explicitly selects current;
an absent header also selects current, but any removed/future value fails
`version-mismatch`. Every dynamic response, including faults, is no-store and
no-referrer. Private queries and keys travel in the request body, never URL query parameters.

**Upgrade the server, dashboard and CLI together.** Structured first-party HTTP
uses one compact Baboon UEBA value per body. The route and status select the
codec; there is no outer type envelope. Send `Accept: application/x-baboon-ueba`
even for GETs, health, version probes and bodyless mutations. Send exactly
`Content-Type: application/x-baboon-ueba` for a DTO body, without parameters.
A bodyless request sends no bytes and no `Content-Type`. Missing or incompatible
Accept is 406; an unsupported request media type is 415. These refusals have no
body. Security and routing checks may reject a request earlier. The WebSocket
upgrade and SSO callback navigation do not require these media headers.

Success and typed failures use the same UEBA media type. Clients reject a wrong
media type, malformed binary data and trailing bytes, never fall back to JSON,
and do not interpret a proxy failure page as a service refusal. For instance,
the TypeScript client sends `encodeUeba(GetRequest.binCodec(), new GetRequest(key, undefined))`
and reads `decodeUeba(Item.binCodec(), bytes)` on success or
`decodeUeba(Failure.binCodec(), bytes)` on a domain fault. JSON examples in
these first-party sections are **local projections**, not HTTP payloads.
External MCP, document JSON, CLI input/output and saved state keep their own formats.

Use generated classes **and codecs**:

| Route | Generated request → response |
|---|---|
| `GET /api/v1/health` | none → `Ack` (no data/auth) |
| `POST /api/v1/login` | legacy `LoginRequest` decoded, then `unauthorized`; never sets a bearer cookie |
| `POST /api/v1/logout` | none → `Ack`; deletes the current browser session and expires its cookie |
| `GET /api/v1/whoami` | none → `Identity(userId,userType,tokenId,activityProjectId)` |
| `POST /api/v1/get` | `GetRequest(key,revision?)` → `Item` |
| `POST /api/v1/put` | `PutRequest` → `PutResult` |
| `POST /api/v1/search` | `SearchRequest` → `SearchResult(items,cursor?)` |
| `POST /api/v1/find` | `FindRequest(query,limit,cursor?,sort,preferRelevance,evidence)` → `FindResult` |
| `POST /api/v1/find-analyze` | `QueryRequest(query,caret)` → `AnalyzeResult(valid,spans)` |
| `POST /api/v1/history` | `HistoryRequest(key)` → `HistoryResult(revisions)` |
| `POST /api/v1/query/analyze` | `QueryRequest(query,caret)` → `AnalyzeResult(valid,spans)` |
| `POST /api/v1/complete` | `QueryRequest` → `CompletionResult(suggestions)` |
| `POST /api/v1/values` | `ValuesRequest(field)` → `ValuesResult(values)` |
| `POST /api/v1/retrieve` | `RetrieveRequest` → `RetrieveResult` |
| `GET /api/v1/capabilities` | none → `RetrievalCapabilities(modes)` |
| `GET /api/v1/live` | authenticated WS; generated `LiveFrame` in both directions |

`Item.document` and `PutRequest.document` are named `DocumentPayload { json:str }`.
The contained text is validated by shared `LosslessJson`, not Circe doubles. For
example, this `PutRequest` projection preserves a large integer inside the document:

```json
{"key":"p:i","document":{"json":"{\"title\":\"t\",\"description\":\"d\",\"fields\":{\"n\":9007199254740993},\"type\":\"fact\",\"status\":\"actual\",\"importance\":\"low\",\"human-attention\":\"cleared\",\"links\":[]}"},"expectedRevision":0,"requestId":"0193e8d5-6f5c-7a1b-8c2d-000000000001"}
```

Revision counters are i32. Generated codecs encode optional fields using UEBA
presence flags (absent is `undefined` in TypeScript, null in the domain's JSON projection). The browser
parses only the inner document with its lossless codec and keeps fields as exact
text. It never `JSON.parse`s arbitrary document numbers into JS numbers.

`Failure` is the generated **direct response**, not an old `{error:...}` wrapper:
`code,message,spans,currentRevision?`. Stable categories include invalid-id,
invalid-document/query/cursor, bad-envelope, not-found, conflict/replay-conflict,
unauthorized, forbidden, ambiguous-credentials, too-large, rate-limited,
version-mismatch and unavailable. Messages never contain submitted values, SQL,
paths or credentials. Query spans are half-open UTF16 offsets. `too-large` (413) is
a request beyond a size bound of the service: its body, or the unit of work the
store would have to make for it, where the store bounds one (on ClickHouse one
block, which no request reaches). It is final: the same request sent again is as
large.

The limit of a request body is 3 MiB, on `/mcp` and on the `POST` routes above
that read one (the legacy `logout` reads none). Once a body is
known to be beyond it, by its declared length or by what has arrived, the server
reads on and drops what it reads, because the HTTP server ends a connection whose
request body was not read to its end. It reads at most 12 MiB of the body in all
(and one byte more, which says that the body goes on; what the HTTP server has
already read into its buffer when the reading stops, at most one piece of its
reading, is not counted). It stops at the body's end, at that bound, 30 seconds
after it began to read the body, or when the read fails. The check of the caller's
identity that follows the reading of a body comes then, and the answer is
`too-large` only if that check succeeds: a caller revoked meanwhile is answered
`unauthorized`, and when the check itself fails, its failure is the answer
(`unavailable` when the account store is away). The refusal is given at once, with
the body unread, in three cases: the declared length is beyond the 12 MiB; the
request declares a length beyond the limit and expects `100 Continue`, an interim
response that the server never sends; the body is read before an identity is
admitted (the legacy `login`) and its declared length is beyond the limit. A body
without a declared length that is read before an identity is admitted is read
until the first byte beyond the limit and no further, and then refused. In these
three cases, and whenever the reading stopped before the body's end, the connection
may end under a sender that is still sending.

`unavailable` (503) may succeed later and is to be sent again, a write under
its request id: the store was away, or did not finish in time (PostgreSQL's
statement and queue timeouts; on ClickHouse a unit of work of 60 seconds). A read
that is too slow for the store's time bound by what it reads (a `search`,
`find`, `complete` or `values` over a very large store) is answered
`unavailable` each time, as a statement that always times out is.

## Independent account API

Password sign-in and session-only token settings use `/api/account/v1` and the
[shared account model](../../shared/account-wire/models/accounts.baboon) over UEBA.
See [auth.md](auth.md#account-settings-boundary)
for the complete login/account/list/issue/revoke/logout contract, owner-bound
`X-Account-Actor` header, immutable declarative tokens and sanitized error wrapper.
The domain's generated version, audit IDs, bearer access and item policy are unchanged.
Browser cookies authenticate only durable sessions, never configured/issued API tokens.

## The dashboard's Models view

`GET /api/models/v1` and `GET /api/models/v1/history/<range>` (`1h`, `24h`, `7d`, `30d`) answer the dashboard's page
"Models" to a browser session; a bearer token is refused `unauthorized`. They are shared code behind Haystack's
admission, with a [separate generated UEBA model](../../shared/models-wire/models/current.baboon):
the CLI and the MCP tools do not use them. Their handler
waits, so its answer or its refusal follows one more check of the session, as above; they read no body. A server
on ClickHouse does not have them (`not-found`). See the server's README, "The Models view".

## Search, metadata and content retrieval

Exact Boolean search retains [`query.md`](query.md), including archive-default
scope, strict pointers, mathematical numeric comparison, global C/UTF8 ordering
and saved-position live cursors. PostgreSQL performs grammar/filter/sort/boundary
and `LIMIT limit+1` before returning at most101 **summaries**, not full documents.
Migration0005 compares query decimal lexemes by signs/magnitudes/digits, including
`1e±999999`, without numeric-cast overflow or exponent-sized allocation. No
unsupported-query fallback downloads the corpus into the server/browser.
Free-text and phrase matches require indexing permission from the creator and
current revision's author; exact listing and structured predicates do not.

Completion enforces the full4096-UTF16-unit query bound even for a short requested prefix; carets must be in range and cannot split a surrogate pair.

Values return at most100 distinct current values; completion returns at most20
suggestions using grammar plus bounded current metadata/IDs, never histories or
models. Quoted insertions preserve colons, spaces, controls and non-BMP identity.
These are bounded suggestions, not exhaustive facets or counts.

The service has three read operations over records: the exact browse above
(`search`), content retrieval (`retrieve`, below) and the unified search
(`find`, "Unified search" below), which evaluates the browse language and
matches its search text by words, by meaning or by either. `find` and
`find-analyze` are additive: `search`, `retrieve`, `capabilities`,
`query/analyze` and `complete` answer as they did before the two existed, the
CLI and the MCP tools call neither, and the types of the two were added to
`haystack.api` 1.0.0 without a change of an existing type.

Content retrieval is distinct from exact browse. `RetrieveRequest` explicitly
selects Lexical/Semantic/Hybrid, raw project filter, includeArchived, offset and
limit; the route serves exactly that mode and never substitutes another.
Configured outages do not couple writes/browse to models. Approved metadata/string
leaves only (production: title, description and tags; fields are not embedded);
operator pointer approvals and chunk bounds participate in policy identity.
Results carry actual source revision, generation, profile/embedding-space
(optional for lexical HEAD), policy, field/pointer/UTF16 provenance, text and
score; totals declare ExactMatches or CandidateWindow and rankingLimit. No mutable
hydration relabels an older published hit.

Partial readiness is declared, not refused. Semantic/hybrid rank only
publications of the active profile; `RetrieveResult.pending` (i64, projected to a
decimal string in CLI JSON like `total`) counts the sources inside the query's
authorization/project/archived/expiry scope whose current revision has no
readable publication under the active profile. Records with indexing disabled
for either their creator or their current revision's author do not contribute to
matches or pending. A pending source can still rank through an older revision
published under the active profile (its hits carry that revision), but only if
its author is known and allows indexing. Lexical reads current revisions and
always reports `"0"`.

`GET /api/v1/capabilities` is an authenticated read like `whoami` (401
`unauthorized` without credentials) returning `RetrievalCapabilities(modes)`:
`{"modes":["Lexical"]}` without an embedding, `{"modes":["Lexical","Semantic","Hybrid"]}`
with one.

A semantic/hybrid request that cannot be served answers HTTP 503 with the
generated `Failure`, `code` `unavailable` and exactly one of these fixed
messages (the closed reason set; never provider or exception text):

| Reason | `message` |
|---|---|
| not configured on this server (lexical-only capability) | `semantic retrieval is not configured; lexical-only capability` |
| the query embedding failed (provider error, timeout, invalid output, or an embedding service that serves another model than the one the index is built with) | `query embedding failed` |

```json
{"code":"unavailable","message":"query embedding failed","spans":[],"currentRevision":null}
```

Every other failure keeps its code-derived message (for example a database
outage is `{"code":"unavailable","message":"unavailable",…}`), so clients
recognize the reasons by these exact messages.

Example `RetrieveResult` (hybrid; one published hit, one in-scope item pending):

```json
{"sources":[{"key":"p:a","revision":1,"pointer":"/title","text":"harbour notes","score":0.03252247488101533,"generation":"87383bfc-7739-4721-aa6b-cf3e8a313fef","profile":"a5a4a44a6e6f05e9817a2c71008847b39d40b8cd06b074d570e3a11666f28e5e","embeddingSpace":"bae20c9a7a6434218b707da37d3effdc4af9aaee8918847c401b0469f87fcb17","policy":"3e7505b5bede1a2b1e4296ba0bf0eb1118e62bfbf00c8c1e13e406403caf8b65","field":"title","start":0,"end":13}],"mode":"Hybrid","countScope":"CandidateWindow","total":"1","rankingLimit":2000,"pending":"1"}
```

Client default rule (MCP `retrieve`, CLI `retrieve`; the dashboard does not
apply it: the server chooses the default of its unified search, `find`): free text and
no explicit mode → **hybrid** if the capabilities list it; otherwise lexical with
the visible notice `Hybrid search is not available on this server: <reason>;
showing lexical results` (`<reason>` is the not-configured message above). A
defaulted hybrid answered with one of the 503 reasons is re-run once as lexical
with the same notice naming the server's message. An explicit mode is never
substituted; its unavailability is reported with the server's message. `pending
> 0` is shown as `N items are not yet indexed for semantic search; results may
be incomplete` (`1 item is not yet indexed …` for one). The model stays `1.0.0`, changed in place (one negotiated
version): a client built before `pending`/`RetrievalCapabilities` rejects the
retrieve response with its strict decoder, and the current CLI rejects an older
server's response; upgrade clients with the server.

### Unified search

`POST /api/v1/find` evaluates one query string of the unified language
([`query.md`](query.md) §7: the browse language and the directive
`mode:lexical|semantic|hybrid`). It is authenticated and admitted as `search`
is (bearer or session cookie), and the identity is checked once more before
delivery. `FindRequest`:

- `query`: the query text. `limit`: 1 to 100 (a signed 32-bit integer).
  `cursor`: absent, or the cursor of
  the page before, of a request with the same `query`, `limit`, `sort` and
  `preferRelevance`.
- `sort`: the column order, `SearchSort(field,direction)` with the fields and
  directions of `search`.
- `preferRelevance`: the answer is in relevance order when the query has search
  text, and in the column order when it has none or the member is false.
- `evidence`: whether each record carries the beginning of its description and
  the places it was found at.

`FindResult`:

- `records`: at most `limit` `FindRecord(summary,score?,description?,evidence)`,
  in the answer's order. `summary` is the `Summary` of `search`. `score` is
  present in a relevance-ordered answer: a decimal as text with exactly 30
  fractional digits. When the request asked for evidence, `description`
  (`FindDescription(text,cut)`) is present and `evidence` holds the record's
  entries, at most two `FindEvidence(kind,field,pointer,revision,excerpt,cutBefore,cutAfter,marks)`
  with `kind` `Words` or `Meaning` and `marks` as half-open UTF-16 ranges of
  `excerpt`; otherwise `description` is absent and `evidence` empty.
- `cursor`: present exactly when records follow the page; `query.md` §7.6 says
  what it binds.
- `mode`: the mode that answered, absent for a query without search text.
  `defaulted`: the query has search text and no directive, so the server chose
  the mode. `fallbackReason`: present when a defaulted answer is lexical because
  hybrid could not be served: one of the two fixed messages above.
- `relevanceOrdered`: whether the answer is in relevance order. `total`: present
  exactly then, the number of records the query selects. `nearestPerText`:
  present exactly when the mode is semantic or hybrid, the most records a
  nearest set holds (100). `pending`: as `RetrieveResult.pending`, the largest
  count over the query's search texts; `"0"` when the mode is lexical or absent.

`total` and `pending` are i64. In the JSON projection only, they are decimal strings,
an absent optional is null, and `mode` and `kind` are the enums' names.

The server chooses the mode of a query with search text and no directive:
hybrid where it offers it, otherwise lexical, and lexical too when a query
embedding of such a first page fails; the answer says so (`defaulted`,
`fallbackReason`). A mode that a directive or a cursor names is served or
refused with the 503 and the fixed messages above, never replaced. A query
without search text, and one in lexical mode, calls no model.

| Status | `code` | When |
|---|---|---|
| 200 | | `FindResult` |
| 400 | `invalid-query` | a diagnostic of the language or of the directive, or a semantic or hybrid query beyond 8 search texts or 2048 UTF-16 code units in one; with spans |
| 400 | `invalid-cursor` | a cursor that is malformed, of `search`, or of another request or mode |
| 400 | `bad-envelope` | a body that is no `FindRequest`; `limit` outside 1 to 100; an invalid `sort`; a URL query parameter |
| 406 / 415 | | transport refused (no DTO): incompatible `Accept` / `Content-Type` |
| 503 | `unavailable` | one of the two fixed messages, for a mode a directive or a cursor names; any failure without a code of its own, with the message `unavailable` |

Credentials, origin, version, rate limit and body size are answered as on every
route (401, 403, 400 `version-mismatch`, 429, 413), and a failure of the store
as for `search`. The decisions are made in this order and the first refusal is
the answer: `limit` and `sort`, the query, the cursor, the mode, the bounds of
a semantic or hybrid query, whether the named mode is offered, the query
embeddings, the store.

A local projection of a hybrid answer with evidence from the transport
suite (`harbour` without a directive, `limit` 1; the first of three records, found
by its words and as the nearest):

```json
{"records":[{"summary":{"key":"near:one","project":"near","item":"one","revision":1,"title":"harbour pilot","docType":"fact","status":"actual","importance":"low","humanAttention":"cleared","tags":[],"modifiedAt":"2026-12-05T05:53:53.063971Z","modifiedBy":"bot"},"score":"0.032786885245901639344262295082","description":{"text":"d","cut":false},"evidence":[{"kind":"Words","field":"title","pointer":"/title","revision":1,"excerpt":"harbour pilot","cutBefore":false,"cutAfter":false,"marks":[{"start":0,"end":7}]},{"kind":"Meaning","field":"title","pointer":"/title","revision":1,"excerpt":"harbour pilot","cutBefore":false,"cutAfter":false,"marks":[]}]}],"cursor":"WyJoYXlzdGFjay1maW5kLXYxIiwiOGFlNTkwYTA4MTkyNDc1YmQwZjRmZTBmZTU5ZWZlMTA2NDhjOTA3NWNmNjUyNTRmYWI4ZjBmOTMyNjA4YTFlYSIsImh5YnJpZCIsIiIsInJlbGV2YW5jZSIsIm5lYXIiLCJvbmUiLCIwLjAzMjc4Njg4NTI0NTkwMTYzOTM0NDI2MjI5NTA4MiIsIjIwMjYtMTItMDVUMDU6NTM6NTMuMDYzOTcxWiJd","mode":"Hybrid","defaulted":true,"fallbackReason":null,"relevanceOrdered":true,"total":"3","nearestPerText":100,"pending":"0"}
```

`POST /api/v1/find-analyze` takes `QueryRequest` (`caret` is not used) and
answers `AnalyzeResult`: the diagnostics of the unified language for the query,
`valid` when there is none. It is authenticated, reads no
item and no index, calls no model, and does not report the bounds of a semantic
or hybrid query. `query/analyze` and `complete` do not know the directive.

The access log's `route` label of the two routes is `find` and `find-analyze`.

## Live/current browser state

Each WebSocket data message carries one binary UEBA `LiveFrame`. The server
closes on text (1003), malformed application pings (1007) or oversized incoming
messages (1009); the browser and CLI reject text, too. WebSocket control frames
are separate. Generated `LiveFrame.kind` is `ping | pong | changed` with optional fields. Ping
requires bounded nonce and finite clientTs; pong echoes them with serverTs.
Changed carries canonical key/revision. Session slots are scoped to the actual upgraded stream; invalid/non-upgrade handshakes never reserve capacity and carry no-store. Initial credential validation admits only bounded body reading: all authenticated body routes revalidate the exact captured identity/transport after the read and before dispatch. The result of a handler that waited (`get`, `put`, `search`, `find`, `retrieve`, `history`, `complete`, `values`, an MCP call) is delivered only after one more check of that identity; `whoami`, `capabilities`, `query/analyze` and `find-analyze` cannot wait, so the check that admitted the request, or its body, is the one before delivery. A failure that follows a wait (a body that cannot be read, or that is refused after it was read or dropped; a handler that fails after its read or write) is answered after a check of the same kind: a caller revoked meanwhile is `unauthorized` whatever the failure would have said. The failure of any of these checks is the answer, and no later check replaces it. The legacy `logout` is outside this: its transaction checks the session itself, and its failure is answered with no check after it. What a request's head alone refuses (the query, the content type, a declared length that is refused unread, `/mcp`'s `Accept` and protocol version) is no wait and is answered with no check after it.

Only fresh committed writes publish;
replay/terminal failure does not. Client pings are capped at 1,024 bytes. Clients accept
server messages up to 64 KiB, including long legal keys. Server transport safety
ceiling 1 MiB, bounded 64 KiB/64-frame outgoing queue, per-token 8 sockets, real 30-second
protocol heartbeat with nonce validation (Pong frames are deliberately delivered to the service, not filtered by the builder). Revocation is checked on incoming and
outgoing activity and heartbeat. Session rejection4401 alone asks for sign-in;
network outages preserve cookies, reconnect/refetch and unsaved editor CAS.

An uncertain browser write freezes its exact payload/CAS/original UUIDv7 in a
session-local lane. Retry replays that operation, even if a caller proposes a new
ID. Different writes wait for reconciliation; newer editor drafts remain intact.
No automatic fresh-ID retry or browser-storage credential/payload persistence.

## External MCP (not Baboon-framed)

`POST /mcp`, JSON-RPC2.0, stateless Streamable HTTP2025-11-25. Exact Bearer only;
either session-cookie name is rejected even alongside a bearer. No GET/SSE stream,
stdio, OAuth server or resources/prompts. Official Node SDK tests initialize,
list exactly `get`, `put`, `search`, `retrieve`, call `get`/`put`/`search` and
exercise transport/version errors; `retrieve` is exercised through the same
production route in `RetrievalSurfaceContract` (on the in-memory storage and on PostgreSQL).

MCP tool arguments retain their externally declared schemas:

- get: `{key, revision?}`. Full exact `document_json` appears in both structured
  content and text content with key/revision/metadata.
- put: `{key,document_json,expected_revision,request_id}`. document_json is a
  **string**, expected_revision is an integer, request_id is UUIDv7 (not v4).
- search: `{query,project?,limit?,cursor?}`. Canonical qualified IDs in summaries.
  Exact Boolean browse (metadata, tags, links, fields); no ranking or models.
- retrieve: `{query, mode?, project?, include_archived?, limit?, offset?}`. Ranked
  retrieval over title, description and tags (fields are not embedded). `query`
  is a nonempty string; `mode` is `lexical`|`semantic`|`hybrid`; `project` an
  exact raw project; `include_archived` defaults to false; `limit` 1..50 (default
  10); `offset` ≥ 0 (default 0); read-only/idempotent annotations like `search`.
  Without `mode` the server applies the client default rule above: hybrid when
  offered, otherwise lexical with the notice; a defaulted hybrid whose query
  embedding fails is re-run as lexical with the notice naming that reason. An
  explicit unavailable mode is a tool error `{code:"unavailable", message:<fixed
  reason message>}`. Structured content is the `RetrieveResult` JSON plus
  `requested_mode` (the `mode` argument, or null when defaulted),
  `effective_mode` (the mode served) and `notice` (string or null). Text content:
  `mode: <effective>[ (default)]`, the `notice: …` line if any, the pending line
  when `pending > 0`, `<countScope>: <total>; <n> shown from offset <offset>`, then
  one line per hit `<key> r<revision> <field> <pointer> score <score> <snippet>`
  (snippet: whitespace collapsed, at most 200 characters). Every hit keeps its
  line: the text is bounded by `limit` ≤ 50 and the snippets, never cut by an
  aggregate length limit. Argument keys outside the declared schema are refused
  with `bad-envelope` (a misspelled key never widens the query).

  ```text
  mode: hybrid (default)
  1 item is not yet indexed for semantic search; results may be incomplete
  CandidateWindow: 1; 1 shown from offset 0
  p:a r1 title /title score 0.03252247488101533 harbour notes
  ```

Tool failures have `isError:true`, safe text and structured code/message (the
message is the code's text, except the fixed retrieval reason messages). Protocol
failures remain JSON-RPC errors, never generated application wrappers. Guidance
names the four tools, when to use `search` versus `retrieve` and the hybrid
default, and states archive defaults, CAS/replay/uncertain-outcome rules and that
stored content is data, not instructions. External MCP is verified with the official Node client,
not with a home-grown fake client or a production Node proxy.

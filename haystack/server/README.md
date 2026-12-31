# Scala Haystack server

Main class `haystack.Main`; independent assembly `haystack/server/target/haystack-server.jar`.
`haystack-server serve CONFIG.json`, `migrate CONFIG.json`, `check-config CONFIG.json`, and `migrate-store CONFIG.json`,
which carries a PostgreSQL store into ClickHouse, with `revert-store CONFIG.json [--target-unreachable]`, which goes
back from it ("Migrating a PostgreSQL store to ClickHouse" below).
The native binary has the same CLI; there is no Node fallback. It is built for the packaging's CPU target, by default
for a CPU with x86-64 level 3 and the SHA extensions (as examples from general knowledge, not a check: AMD Zen and later and Intel Ice Lake and later generally have
them, but low-power and older server lines of the same years can lack AVX2 or SHA; `/proc/cpuinfo` decides); on a CPU
without those features it exits at once with status 1 and a message naming the required features. Such a host sets
the oldest baseline, `smind.hm.services.agentic.nativeCpuTarget = { march = "compatibility"; features = [ ]; };`, or builds the package
with `override { cpuTarget = { march = "compatibility"; features = [ ]; }; }` (root README, `agenticServicesServer`).
`migrate` applies
0001–0007 and reconciles authoritative `activityProjectId`; `serve` does this
again before accepting requests, then initializes/rebuilds approved retrieval
projections on disposable/offline migration runs. It never rewrites history.
Migration 0007 refuses to apply while a replay row has a `digest_format` other than
`haystack-op-scala-v1` (Node era): the process prints `haystack failure stage=migrate code=migration-refused
error=MigrationRefused message="migration 0007-node-replay-retired: … count N …"`, exits 1 and changes nothing. Once
0007 is applied, binaries that do not list it refuse that database
("unknown database migration").

**Upgrade to the release whose account tables gain three columns** (`shared/service-auth/README.md`, "A first start of this release on a database"): make the first start of this release with no other process of the service serving on the database (the previous release, a stand-by, a second host): beside one, a single request of that process or the start itself may fail once with a deadlock that PostgreSQL ends (`40P01`), and is made again; the previous release keeps starting and serving on the database afterwards.

[Complete required config](../docs/scala-config.example.json). All displayed keys
are required; `webRoot`, `auth.rateLimit`, `retrieval.embedding` may be null. The optional key `storage` selects the
store, `"postgresql"` (the default: a file without the key means what it meant) or `"clickhouse"`; `database` is
required for PostgreSQL only, and "Storage on ClickHouse" below has the section `clickhouse`.
Per-user `login`/`passwordHashFile` are an optional human-only pair; optional
`enabled` defaults true. Password-only humans may use an empty `tokens` list.
Passwords use runtime PBKDF2 hash files, never literal configuration secrets.
Credential values are files, never config values/argv. A token's digest file (`hashFile`) holds 64
lowercase hex digits and at most one final LF; name a regular file (directly or through symbolic links). The reader
resolves the path, checks that it is a regular file, then opens it: a FIFO or other pipe, a device, a directory or a
socket that is there when it looks is refused without being opened, and so is a regular file reachable only through a
descriptor path without a resolvable name (`/proc/self/fd/N` of a deleted file). A file replaced by a special file
between the check and the open, or a replaced ancestor directory, is outside this guarantee: keep the directories on
the path writable by the operator only. The read is bounded (at most 66 bytes); it is not an atomic snapshot of a file
that is being written. A file longer than 64 bytes and one LF or not UTF-8 fails the load as `unreadable credential
file`, a short or non-hex one as `malformed credential file`, at start-up and at a reload alike. Generating a digest and
publishing it are two steps: write the complete digest to a temporary file in the same directory, then rename it over
the live path. A redirect onto the live path truncates it first, and a reload in that moment refuses everybody until the
next one. Only the literal prefix
`$CREDENTIALS_DIRECTORY/` expands to that runtime environment directory. JDBC URL
must be `jdbc:postgresql://HOST:PORT/DB` without credentials/options. One per-host
PG provider supplies isolated role/database/password; pgvector must be provisioned
in the Haystack database. The Haystack HTTP contract uses current Baboon 1.0.0 generated DTOs;
`X-Haystack-Version: 1.0.0` is explicit current negotiation, old/future values fail.
Assets are served from `webRoot`; null disables UI serving. Dynamic responses are no-store.

**Wire cutover.** Upgrade the server, dashboard and CLI together. `GET /api/versions` and all
`/api/v1/` operations except the WebSocket handshake require `Accept: application/x-baboon-ueba`.
Requests with a DTO also require `Content-Type: application/x-baboon-ueba`, without parameters.
Each header must occur once; incompatible clients receive an empty 406 or 415 respectively,
before the operation. Send `POST /api/v1/logout` with no bytes and no Content-Type. Each structured
body, including a `Failure`, is one compact generated UEBA value. The request size limit remains
3 MiB. `DocumentPayload.json` is still lossless document text, not a parsed floating-point object.
Neither the storage format nor the operation digest changes: replay an uncertain write under its
original UUID and CAS revision. Do not retry with a fresh ID.

`GET /api/v1/live` upgrades as before. Send and receive `LiveFrame` in binary WebSocket messages.
Text is unsupported (1003); invalid binary pings close with 1007, incoming messages above 1,024
bytes with 1009. Protocol ping/pong and session revocation are independent of this encoding.
The account and Models endpoints use their own generated UEBA contracts with the same media type.
Account mutations, including logout and token revocation, have a typed body (`EmptyRequest` when
there are no fields). The provider's sign-in callback is a browser navigation, not an API call.
`/mcp` remains the external JSON-RPC endpoint.

Auth is reloaded every `authReloadMs` (100..60000); invalid replacement fails
closed: a failed reload (an unreadable digest file included) is published, requests that need the credentials answer
`503` `unavailable` until a later reload succeeds, `GET /api/v1/health` and `GET /api/versions` keep answering and do
not show it, and nothing is logged for the failed reload. Change the file atomically. Database/listen/retrieval config changes need
a restart; changing the authoritative activity project requires deliberate offline
reconciliation and otherwise prevents auth/startup. Independent browser sessions and issued API tokens use shared account tables on
this same database/transaction engine; initialization is idempotent and requires no
manual credential migration. Complete loaded users reconcile before serving or
publishing replacement auth. Removal/disable/password replacement invalidates
sessions durably; removed/disabled owners' issued tokens do not revive on re-enable.
Sessions have no server-side expiry and use renewed 400-day browser cookies.
Restart preserves retained sessions, token revocation and durable write replays.
The independent [account API](../docs/auth.md#account-settings-boundary) provides
password login and browser-only list/issue/revoke settings; configured API tokens
remain immutable. `X-Account-Actor` binds settings mutations to their displayed owner.
Legacy token login is rejected and both logout routes revoke the actual session.

## Retrieval policy

The optional `indexing` object controls [per-account indexing preferences](../../docs/indexing-preferences.md).
Both the item creator and the indexed revision's author must allow indexing.

Ordinary Boolean browse/search remains exact and never calls a model. Content
retrieval is `POST /api/v1/retrieve` using generated `RetrieveRequest`;
`GET /api/v1/capabilities` lists the servable modes. Unconfigured embedding means
lexical-only; requesting semantic/hybrid is typed unavailable (503, fixed reason
message). The HTTP route never substitutes a mode; the MCP `retrieve` tool and the
CLI default to hybrid when offered and fall back visibly (see `../docs/api.md`).
The third read operation is the unified search, `POST /api/v1/find` using generated
`FindRequest` (`../docs/query.md` §7, `../docs/api.md` "Unified search"): the browse
language with the directive `mode:`, whose search texts match by words, by meaning
or by either. For a query with search text and no directive the server itself
chooses the mode of the first page: hybrid when it offers it, and lexical, with the
reason in the answer, when it offers none or a query embedding fails. A mode that a
directive or a cursor names is served or typed unavailable as above, never replaced.
`includeMetadata` explicitly approves title/description/tags.
`approvedFieldPrefixes` are RFC6901 pointers rooted at fields; `[]` approves no
field leaves, `[""]` deliberately approves all string leaves. Do not approve
password/token/credential/sensitive paths. Arrays/objects are traversed only to
string values; numbers/booleans/null are not embedded. Prefix matching is on
decoded segments, and provenance uses escaped pointers and UTF16 spans. Chunking
is byte-bounded, never truncates or splits Unicode scalars. Policy identity covers
all approvals and chunk bounds. A change of the corpus policy or of the embedding
model needs no operator step: the next start projects every item under the new
profile and the worker embeds it again. What was published under the earlier
profile stays until its source is published again, and is never ranked under the
new one ("The embedding identity" below).

A non-null embedding object says how the embedding operation is reached and bounded:
`operationUrl`, `credentialFile`, `deadlineMs`, `maxResponseBytes`, `maxBatch`,
`maxInputBytes`, `maxRequestBytes`. Full operation URL, explicit credential file and
bounded admission are mandatory; batchSize must fit maxBatch. It also says where the
identity of what the operation serves comes from, in one of two ways, and never both:

- **Declared.** The object states the embedding space: `model`, immutable `revision`,
  `dimensions`1..4000, `sendDimensions`, `documentPrefix`, `queryPrefix`,
  `normalization:"cosine"`, all seven. For an endpoint that reports nothing of itself.
  The values are within a manifest's bounds: model and revision of at most 512
  characters, prefixes of at most 1 024, no character of U+007F to U+009F.
- **Reported.** The object states `manifestUrl` and none of those seven: the embedding
  service publishes its manifest there (`embedding-manifest-v1`: the same seven values
  and a description of the model) and stamps every embedding answer with the manifest's
  id (`X-Embedding-Space`). The manifest URL has the scheme, host and port of the
  operation URL, since the operation's credential is sent to it.

**From the Nix modules.** The option `retrieval.embedding` of `smind.services.haystack` (NixOS) and of
`smind.hm.services.agentic.haystack` (Home Manager) takes either kind: the seven options of the space, or
`manifestUrl` with the seven left unset. The modules refuse both at once and neither at evaluation and render only
the keys of the block's kind. A changed identity of either kind is adopted at the server's next start, and every
item is embedded again ("The embedding identity").

Chunk bytes plus document prefix must fit maxInputBytes: of a declared prefix this is
checked where the configuration is read, of a reported one at the start that learns it,
with the same fault. No provider is invoked
by writes or metadata browsing. Approved projections and durable shared index jobs
are written in the unit of work of the item write (in PostgreSQL the authoritative JDBC
transaction); worker calls are outside it.

### The embedding identity

The identity of an embedding model is its embedding space: the seven values above, whose hash is the id every hit
names (`embeddingSpace`). Vectors of one id are comparable; vectors of different ids never are. A *manifest* is that
space as an embedding service states it. The server keeps a record of the manifests its index was built with, in the
order of their adoption, in its own store (PostgreSQL: the shared retrieval table `pony_retrieval_manifests`;
ClickHouse: rows of the kind `retrieval.manifest`), and its start compares the last one with what its service says.

**The configuration is refused where it is read** (`check-config`, `migrate` and `serve`, stage `config`):

| Object | Line |
|---|---|
| `manifestUrl` beside any of the seven, or neither | `haystack failure stage=config code=config error=Fault message="retrieval.embedding has either manifestUrl or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization: never both and never neither"` |
| declared, with one of the seven missing or of another type | `… code=config error=Fault message="invalid service configuration"`, as every malformed member |
| declared, outside a manifest's bounds | `… code=model-identity error=RetrievalError message="model-identity"` |
| a manifest URL that is no full HTTP URL or of another origin than the operation's; bounds of the operation outside their own | `… code=config error=RetrievalError message="config"` |

No line holds a value of the object. One kind never stands in for the other: a reported identity whose service
cannot be asked is not replaced by anything the file says.

**At a start**, `serve` decides on the identity before it opens its index (stage `embedding`, after `migrate` and
before `accounts` and `projection`); `migrate`, `check-config`, `migrate-store` and `revert-store` ask nothing of the
embedding service and adopt nothing.

1. The index's own tables are brought up to date and the last adopted manifest is read, in one unit of work.
2. The embedding service is asked for its manifest, with no unit of work open: a GET of `manifestUrl` with the
   operation's credential, bounded by 10 s and 16 KiB. A declared identity answers by itself.
3. The two are compared:

   | Saved | The service | The start | Line, once the index is open |
   |---|---|---|---|
   | the same id | reports it | keeps it, records nothing | `haystack: embedding manifest kept id=<id>` |
   | another id, or nothing | reports a manifest | adopts it and records the adoption with its source (`reported` or `declared`) and the time | `haystack: embedding manifest adopted id=<id> model="…" revision="…" dimensions=<n> replaced=<id or none>` |
   | a manifest | cannot be asked: no answer, an HTTP error, an answer that is no valid manifest | goes on with the saved manifest, unverified | `haystack: embedding manifest unverified id=<id> code=<code>: the saved manifest stays bound` |
   | nothing | cannot be asked | fails at once: the server does not come up, with or without semantic search | `haystack failure stage=embedding code=model-identity-unknown error=RetrievalError message="model-identity-unknown"`, exit 1 |

   A credential file that cannot be read fails the start whatever is saved (`stage=embedding code=config`).
4. The index is opened under the profile of that manifest and the corpus policy (stage `projection`), and **the
   decision is recorded in the unit of work that opens it**: on PostgreSQL the transaction that initializes the
   index, on ClickHouse the unit of the projection's first page. That unit first makes sure once more that the store
   is a server's to write, as `migrate` did before the service was asked: on PostgreSQL it reads the ledger of
   migrations under the schema lock, which a retirement takes too, so a retirement has either committed and is read
   or waits until the index is open; on ClickHouse it reads the layout's row. A store that was retired, is in the
   middle of a migration or was laid out by another build in between is refused with the code and the text of
   `migrate`'s refusal (`haystack failure stage=projection code=config error=Fault message="the store was migrated
   to … and retired: …"`, or `"unknown database migration"`), before anything of the index is written. A start that
   fails or is refused in that unit leaves the record as it was. The record must still
   hold the adoption the decision was made on: where another process adopted while the service was asked, the unit
   writes nothing and the start ends
   `haystack failure stage=embedding code=conflict error=RetrievalError message="conflict"`, exit 1; the next start
   decides on what it finds. When that unit has ended the start prints its line of the table, on standard output,
   and after an adoption that replaced another manifest
   `haystack: embedding manifest replaced: what the index holds under the earlier embedding space is embedded again`.
   Model and revision are printed as their publisher wrote them, as JSON strings of printable ASCII; no line holds
   the address or the credential of the embedding service, or a prefix.
5. The rest of the projection at start runs as at every start: an item whose source targets another profile gets a
   new job, and nothing else decides what is embedded again. So a start that kept its manifest, or went on with it
   unverified, queues nothing; a start that adopted another one queues every item, at the cost "A start that the
   index refuses" gives for a corpus policy of another name: lexical queries find every item as soon as the server
   is ready, semantic and hybrid queries find an item once the worker has embedded it again and count the others as
   `pending`. No vector of the earlier manifest is ranked under the new one. On ClickHouse, collection removes
   superseded rows and their unnamed stages once their floors allow it (see "Collection").
6. The service is bound to the manifest for the life of the process; the worker and the queries embed through that
   binding, under `maxConcurrent` and `maxQueued` as before.

A declared identity goes through the same steps: its adoption is recorded too, and a file that declares other values
is adopted in its place at the next start. **A deployment that switches from declared to reported, with a service
whose manifest has the same seven values, embeds nothing**: the id is the same, so the start keeps the manifest. The
first start of this release on a store of an earlier one makes the first adoption; where the adopted space is the
one the index was built under, nothing is embedded again either.

**While the server runs**, a reported identity is asked again every 30 s, and every embedding answer must carry the
stamp of the bound manifest: an answer without it, or with another one, gives no vector. When the service reports
another manifest the server **holds** and says so once:

    haystack: embedding service reports another manifest bound=<id> reported=<id> model="…" revision="…" dimensions=<n>: embedding is held; restart to adopt

- Nothing is sent to the embedding operation any more. An indexing attempt fails `model-identity` and is returned
  with its back-off (`haystack: retrieval indexing attempt failed … code=model-identity`), again at every retry.
- Semantic and hybrid requests answer `503` `unavailable` with the reason of a failed query embedding
  (`query embedding failed`); the MCP tool and the CLI, which default to hybrid, fall back to lexical with their
  notice as they do for any failed query embedding. Lexical requests, browse and writes are unaffected.
- The unified search (`/api/v1/find`, which the dashboard uses) answers likewise as it answers any failed query
  embedding (`../docs/query.md`): the first page of a query without a `mode:` directive is lexical with
  `fallbackReason` `query embedding failed`, a query whose directive or cursor names semantic or hybrid is refused
  `503` with that message, and `mode:lexical` and a query without search text are unaffected.
- What is published stays as it is. When the service reports the bound manifest again, the server prints
  `haystack: embedding manifest verified again id=<id>` and indexing and queries go on, without a restart: a model
  server replaced by mistake costs nothing once the earlier one is back.
- A restart adopts the manifest the service then reports, and embeds everything again.

A binding whose service stops answering while it was verified says
`haystack: embedding manifest unverified id=<id> code=<code>: the saved manifest stays bound` once and goes on: calls
still go to the service and are held to the stamp. A declared identity is neither asked nor checked for a stamp.

On ClickHouse a store that holds an adoption and nothing else is not empty for `migrate-store`: an import begins
only on a database without any row of the storage's kinds, the adoptions' among them. No start leaves such a store
(`migrate` writes the layout's row before a start adopts).

### A start that the index refuses

`serve` projects every current item again before it listens (stage `projection`), and a commit projects the revision
it writes. Both are one function of the revision's canonical text, the text every store keeps
(`ProjectionPolicy.project`): the chunks of an item's fields come in the order of that text, which has the members of
every object in the order of their keys, whatever order and spelling the request had. A start therefore finds what
the commits left and changes nothing.

A server before this correction (owner decision Q274) projected a commit in the order of its request. Where such a
server wrote, as an item's current revision, approved strings of `fields` in another order than their keys' (two or
more of them, at any depth), the index holds that item's chunks in an order that no start projects, under the same
version. An index holds one content under a version and refuses the other, so every start on such a store ends with

    haystack failure stage=projection code=conflict error=RetrievalError message="conflict"

and exit 1, on PostgreSQL and on ClickHouse alike (a server before the correction printed `code=internal
error=RetrievalError message="unexpected failure"` on the same store). `migrate` succeeds, since it projects nothing.
Items, their history and the recorded writes are untouched, and the refused start changes nothing that a query
answers. A policy that approves no fields (`"approvedFieldPrefixes": []`, as in the example configuration) cannot
have left such a store: title, description and tags have one order.

**The way out is a corpus policy of another name.** Give `retrieval.policy` another name, leave the approvals and the
chunk bound as they are, and start. The name is part of the policy's identity and the identity is part of every
version, so start-up no longer meets the old heads' versions: it projects every current item afresh, the affected
ones and all others. What it costs:

- That start writes every item's head again: measured here on 3 000 items of about 940 bytes, 7 to 10 ms an item
  on PostgreSQL (4.5 to 5.4 when nothing changes) and 22 to 25 ms an item on ClickHouse (0.2 to 0.4 when nothing
  changes; "The projection at a start" below).
- With an embedding endpoint every item is embedded again, since the embedding profile is bound to the policy's
  identity. Lexical queries find every item as soon as the server is ready. Semantic and hybrid queries find an item
  once the worker has embedded it again and count the others as `pending` until then.
- Hits name the new policy's identity (`policy` of a retrieved source).
- On ClickHouse every such start adds another set of index row versions until collection removes those no longer
  needed. Without collection privileges, those old versions stay.

After one start under another name the earlier name may be configured again: by then it names another version of
every head too, and no start refuses it; it costs the same once more, on ClickHouse another set of versions, and is
never needed. A store that only servers with the correction wrote never needs any of this.

What the order of an item's chunks decides besides: the order in which the worker sends an item's texts to the
embedding endpoint, and, on ClickHouse only, which of several chunks of one item that match a query equally a hit
names (the first; PostgreSQL takes the first by chunk id, which no order of the fields changes).

### The Models view

The dashboard's page "Models" (the shared module `shared/models-web`) reads `GET /api/models/v1` and
`GET /api/models/v1/history/<range>`, which the shared plane answers (`ponygirls.retrieval.ModelsPlane`;
`shared/model-http/README.md` states the answer member by member). These use the shared Models contract,
not the Haystack domain DTOs. Haystack gives the plane its own admission, its own refusals and what it measured.

- **Who reads.** Every signed-in user of the dashboard, and nobody else. The route takes its caller as every
  handler that waits does: the version, the host, no query, one credential and the rate limit first, then the read,
  then the caller checked again, so one revoked while the readings were read is `unauthorized`, whatever was read
  and also where the read failed. An answer renews the session as every request of the dashboard does; a refusal
  does not. Between the two checks only a browser session passes: a bearer token is refused `unauthorized` (401)
  before anything of the readings is read, as the live socket serves a session only. The routes read no body. Another path or method under `/api/models/` is `not-found`, a
  query string `bad-envelope`, a store that failed or an answer that failed otherwise `unavailable` (503). The
  figures are of the whole server: no account, address, credential or text of a request is in a series, a stored
  value, a line of the loop or of the plane, or an answer. The access log's row of such a request is the row of
  every request, with its principal.
- **What is measured.** With the block `retrieval.embedding` a server draws one recorder and one writer id before it
  binds its embedding service, and the binding's one client, which the worker and every query share, tells the
  recorder the marks of every call, a call the hold refused among them (`model-identity`). One loop
  (`ModelReadingsWriter`), beside the reload and the worker, writes each minute what the recorder held and the
  state of the index, under the adoption the start recorded or kept; it is started when the server is ready and
  cancelled with the other loops while the store is open. Its writes and its probe of the index run on the pool's
  background admission, as the worker's units do, and the view's reads on the request admission
  (`PostgresStorage`). A pool without background connections (`database.limits.backgroundConnections` 0, or both
  keys omitted with `maxConnections` below 8) has one admission, so a slow write or probe then holds a connection
  that requests wait for too. A minute that the store does not take waits in memory, at most
  `MaxBacklogMinutes` (10) of them, and is written in the passes that follow; one beyond that is dropped, counted
  and told. A server that is told to stop finishes the unit of work in hand, then attempts to write what waits and
  the minute in progress and waits `StopDeadline` (5 s) for it: that is the wait for the last write, not a bound of
  the stop. A write that has entered its transaction when the wait ends is not waited for by the loop (its
  cancellation is asked for, not awaited) and can still commit: a JDBC transaction that has begun runs to its end,
  and the pool drains its units before it closes. What has not begun by then is lost, as is everything a killed
  server held in memory. A restart is another writer. `rebuilding` is never said: what is embedded again
  after a change of manifest is seen in the index's counts. Haystack calls no annotation model.
- **What "of N records" counts.** The records the index is to hold: every record whose creator and whose last
  author both allow indexing ("Retrieval policy"), archived ones too, whatever model it was last prepared for
  (Haystack's records are all eligible and none expires). A record of an account that refuses indexing is in none
  of the page's four numbers, so N can be below the number of records the server holds. "Embedded" are those of
  them whose current revision is published under the profile of the bound manifest, as a semantic query's `pending`
  reads it; "failed" those returned by a failed attempt and waiting for their retry; "waiting" the rest. The loop
  reads the four numbers each minute by one statement of the shared adapter (`PostgresRetrieval.probe`), on the
  worker's connections, which PostgreSQL ends after 5 s: a minute in which it failed or was late has no reading of
  the index, never a zero. N less the embedded is the `pending` a semantic query reports at that instant to a
  reader who may see every record. The index line is the last reading under the adoption the answering server is
  bound under, and no other: after a start under another manifest the page has no index line until that server's
  loop has written its first reading, at its first minute boundary, and keeps beside the earlier model what the
  index held under it. In that reading a record is among the embedded only when its current revision is published
  under the new profile, whether or not the start has given it a job yet.
- **Without the block** a server records nothing and has no loop; the view says that no embedding is configured,
  and its answer reads nothing. Readings of an earlier time with the block then stay as they are: only a server
  with the block runs the expiry, which keeps, of the one namespace, minutes from the start of the UTC day two days
  back and hours from the start of the UTC day thirty days back.
- **Where it is kept.** In PostgreSQL, in the shared retrieval adapter's three tables `pony_retrieval_model_*`
  (its fifth migration, applied where a serving start opens its index), under the namespace `haystack`: minutes
  from the start of the UTC day two days back, settled hours from the start of the UTC day thirty days back, and
  for each adoption the last reading of the index under it, which is kept. The loop keeps both retentions; nothing
  is configured. **On ClickHouse a server has no Models view**: the
  readings' store for that engine is not built, so there is no recorder, no loop and no route (the path is
  `not-found`, whoever asks), the dashboard offers no entry "Models", and the server says at its start
  `haystack: models view: not on this store`.
- **The dashboard** asks `GET /api/models/v1` once for a signed-in identity of the page: only `not-found` means
  that the server has no view, and then the entry and the outlet are not rendered and a fragment `#models` is read
  as any unknown one. Any other outcome offers the entry, and the view shows its own state. An open view asks the
  summary every 30 s and the history every minute (1 h), five minutes (24 h) or hour (7 d, 30 d).

Suites: `PostgresModelsMountTest` (the composition from the client to the answers, under a clock the case moves),
`EmbeddingMain` (through `Main`: the minute a stopped server leaves on PostgreSQL, no view on ClickHouse), and the
scenarios at the end of the browser suite's find leg (`web/tests-browser/models-scenarios.mjs`).

## Storage ports

The application (`haystack.application`), the routes (`haystack.http`), the account service
(`haystack.auth.AccountService`) and the retrieval logic (`haystack.retrieval.HaystackRetrieval`, with the corpus
policy `ProjectionPolicy` and its pure `project(item)`, a function of the item's canonical text) reach storage through ports only: none of them names a
database, a connection or SQL. `haystack.storage.HaystackStorage` is the storage of one server, whatever keeps it:

| Member | Port | Content |
|---|---|---|
| `items` | `haystack.storage.ItemRepository` | items, revisions and recorded writes; a commit and its index projection are one unit of work; the free-text atoms of `search` follow the accounts' indexing preferences; `find`, one page of the unified search, reads the items and the index of the same store in one unit that only reads |
| `accounts` | `ponygirls.auth.AccountStorage` (`shared/service-auth`) | sessions, issued tokens, the declared directory's fingerprints, imperative accounts and indexing preferences; its transactions also see the identities the items name, as retained names |
| `index`, `background` | `ponygirls.retrieval.RetrievalStore` (`shared/model-http`) | the account-controlled index of namespace `haystack`, for queries and for the indexing worker (capacity of its own where the backend has one) |
| `migrate`, `initializeProjection` | | start-up: the store's layout and its activity project; then every current item projected under the corpus policy and profile, and publications without owners attributed |

All four stores provide `haystack.storage.IndexManifests` at startup: the embedding manifests the store's index
was built with, the shared ledger of the namespace `haystack`
(`ponygirls.retrieval.ManifestLedger`). `saved` reads the last adoption; `openIndex(record)` is
`initializeProjection` in two parts, the first of which ends with the unit of work that opens the index and gives
`record` the ledger inside that unit, so that what a start records is durable with the opening of its index or not at
all ("The embedding identity"; `haystack.EmbeddingStart`). Its suites are `EmbeddingStartContract`, the start and the
server over it against a controlled embedding service on all four stores, and `EmbeddingMain`, the same through `Main`
in a child JVM on the persistent stores. The memory leg reopens the same state within one process; a new process starts empty.

Beside it, for the Models view of a serving process, `haystack.storage.ModelMeasurements`, which the PostgreSQL
storage gives and the ClickHouse storage does not ("The Models view"): the stored readings of the models for the
view's answers (`readings`, on the capacity requests share) and for the loop that writes them (`recording`, on the
worker's), the history of the index's ledger in a unit of work that only reads (`adoptions`), and the state of the
index (`probe`). `haystack.ServingModels` composes the loop and the plane over it.

Beside it, for a migration, two ports that a storage gives where it can (`haystack.storage.StoreTransfer.scala`):

| Port | Given by | Content |
|---|---|---|
| `StoreExport` | PostgreSQL, ClickHouse, memory | `exporting(bounds)(work)`: everything primary the store holds, read at one state for as long as `work` runs, in pieces of a bounded size: the revisions of every item (`RevisionSnapshot`: the text byte for byte, the item's creation, the revision's time, author and token, whether it is current), the recorded writes (`RecordedWrite`: identity, digest, outcome, time) and the rows of the account storage (`ponygirls.auth.AccountRecord`, opaque). A store laid out otherwise, a text its readers do not read and rows that contradict each other fail it (`TransferRefused`) |
| `StoreImport` | ClickHouse, memory | Into a store that holds nothing: `beginImport`, then pieces, each one atomic unit that is taken only as the next one (`importRevisions`, `importWrites`, `importAccounts`), then `completeImport`. The store keeps its invariants as its commits do (an item's revisions from 1 in order with the current one last, an item and a recorded write once, the account library's unique keys) and derives what a commit derives; from the first unit to the last no server starts on it (`migrate` and `initializeProjection` fail as a configuration fault) |

`haystack.storage.StoreMigration` is the migration over these ports and `items` alone: it names no backend, and the
command gives it the two storages. Their contract suites are `StoreExportContract`, `StoreImportContract` and
`StoreTransferContract` ("Tests" of "Migrating a PostgreSQL store to ClickHouse").

The Scaladoc of `HaystackStorage` and `ItemRepository` states the guarantees in backend-neutral words (what is atomic,
what a reader sees, what is recorded, what start-up does); the shared ports state theirs. `AccountService` takes
`storage.accounts`, `HaystackRetrieval` takes `storage.index` and `storage.background`, and `RepositoryItems` adapts
`storage.items` for `ItemService[F]`. No handle of a backend passes through a port: each backend composes the three in one place.

`ItemModule` wires the item service over BIO `Error2`. Its `CheckedIO` interpreter keeps requests on the cats-effect
fiber that owns the transaction. Domain and classified storage refusals are values until the HTTP or MCP edge;
unexpected failures and cancellation stay in the underlying effect. `ServiceContract` uses the same module with each
store, a controlled clock and an in-memory notification sink.

What the ports say of a store that is not PostgreSQL, which PostgreSQL keeps as before:

- **Units that only read.** Every operation of `items` but `commit`, and the `read` of `accounts`, `index` and
  `background`, only read; the views of the three `read`s have no call that writes. The queries of
  `HaystackRetrieval`, the worker's `accepted` and `requireCurrent`, and the account service's credential lookups and
  account reads use them. Where a backend can, such a unit does not wait for units that write, nor they for it.
- **Failures of the store.** Besides what a port refuses by its own rules, a unit of work can fail by the store itself,
  with the classes of `ponygirls.storage.StorageFailureClass` (`shared/service-runtime`): `unit-too-long` and
  `unit-too-large` (a store may bound a unit's duration and size) and `conflict-with-writer` (another writer committed
  first; the unit may be run again) say that nothing of the unit exists; any other failure leaves the outcome unknown,
  the whole unit or nothing (`outcome-unknown` where the store knows it could not tell). PostgreSQL raises none of the
  four: its failures stay the JDBC runtime's, with their codes.
- **What the callers do.** The routes answer a failure of the store by its class alone. `unit-too-large` is
  `413 too-large`, the reply the API has for a request beyond a size bound of the service: nothing of the unit
  exists, the same request sent again is as large, and the clients take a 4xx for final (the CLI and the dashboard
  drop the write they kept for a replay). Every other failure of the store, with or without a class, is
  `503 unavailable` (the account plane with `Retry-After`), which never says whether a write took effect.
  `unit-too-long` is among them: it is answered as PostgreSQL's own time bounds are (a statement ended at
  `statementTimeoutMs`, a wait for a connection beyond `queueTimeoutMs`: `PostgresTimeBoundsHttpTest`), and the
  request may succeed when it is sent again;
  `ItemService.put` raises it and notifies nobody. A client that wrote sends the same request again under the same
  request id: it gets the recorded outcome if the write took effect, a fresh decision if it did not. "Storage on
  ClickHouse" says which of the two bounds a request can reach. The `/mcp` route answers the same codes as JSON-RPC
  errors where its own credential checks meet the store, and its tools as tool errors. The indexing worker makes a unit of a claimed job
  that was refused for another writer (`conflict-with-writer`) again at once, within the attempt, at no cost to the
  job, and says so in its log (`retrieval indexing unit repeated`); for every other failure it ends the attempt, names
  the store's code in its event and returns the job with its back-off. A failed claim is made again after the poll
  interval. `StartFailure` prints the class's code for a failure at start-up.
- **Exclusion is stated by its effect.** Commits of one item or one identity are each decided against what the ones
  before left, or fail with `conflict-with-writer`; `migrate` called concurrently takes effect once, and another call
  takes effect after it or fails so and, made again, finds the work done; after a `migrate` that was refused every
  reader finds what it found before, and one that failed by the store itself took effect as a whole or not at all.
  `initializeProjection` works in units of a bounded number of items.

- **PostgreSQL**, package `haystack.storage.postgres` (main sources): `PostgresStorage(database, policy, profile,
  indexingPolicy)` builds `PostgresItemRepository` (with `PostgresSearch`), the account storage (`SharedAccountStorage`
  with the SQL of Haystack's retained identities) and `PostgresRetrieval` over one `JdbcDatabase`; `Migrations` is its
  `migrate`. An item commit writes its projection on its own connection, an account transaction reads the items'
  identities on its own connection, queries run on the request admission of the pool and the worker on the background
  admission. The PostgreSQL store module opens the pool and binds the ports behind the store axis.
- **In memory**, package `haystack.storage.memory`: `MemoryStorage` composes the item repository, shared accounts,
  retrieval, manifest ledger and model readings over one process-local state. It serves the same HTTP API, including
  semantic retrieval with an embedding endpoint. Use it for simulations, not storage: a new process starts empty.
- **MongoDB**, package `haystack.storage.mongodb`: the item repository, shared accounts, retrieval and manifests on
  one replica-set database. See [Storage on MongoDB](#storage-on-mongodb).

- **ClickHouse**, package `haystack.storage.clickhouse` (main sources): `ClickHouseStorage(engine, policy, profile,
  indexingPolicy)` builds `ClickHouseItemRepository`, the account storage (`ClickHouseAccountStorage` with the
  identities the items name) and `ClickHouseRetrieval` over one engine of `shared/clickhouse-runtime`. `Main` opens
  it when the configuration says `"storage": "clickhouse"`. "Storage on ClickHouse" below says how it is selected,
  what it guarantees, what it costs and what is left to do.

Suites that state behaviour of the service are written once, as an abstract class over a `StorageAdapter`
(`src/test/scala/haystack/storage/TestSupport.scala`), and run by a `Memory...`, a `Postgres...` and a `ClickHouse...`
class: the item
repository, the application service and the browse grammar (`RepositoryContract`, `ServiceContract`,
`SearchRepositoryContractTest`, `ReviewedQueryContract`, on the bare repositories), the storage itself
(`StorageContract`), retrieval (`RetrievalCorpusContract`, `IndexingPreferencesContract`, `PointerDomainContract`),
the unified search through the port (`FindContract`, over records the production worker published with scripted
vectors) and
the HTTP surface (`AccountHttpContract`, `HttpAuthenticationCountContract`, `HttpAuthorityLifetimeContract`,
`LoginAttemptsHttpContract`, `QueryRequestHttpContract`, `StaticAssetsHttpContract`, `RetrievalSurfaceContract`,
`FindHttpContract`, `StoreFailureHttpContract`). What the unified search decides without a store is held by suites
of `haystack.query` that need none: the language (`FindLanguageTest`), the search texts, their contexts and filters
(`FindPlanTest`), the scores and the relevance order (`FindScoreTest`), the cursors (`FindCursorTest`), the reading of
a nearest set (`NearestTest`), the evidence (`FindEvidenceTest`) and the kernel's refusals (`FindKernelTest`). `FailingStorage` (`src/test/scala/haystack/storage/FailingStorage.scala`) wraps any
storage, or with `FailingItems` any item repository, and makes the next call of a chosen operation fail with a chosen
failure, refused or after its commit: `StoreFailureHttpContract` and a case of `ServiceContract` state with it what the
routes, the account service and the item service do for each class of the stores' vocabulary and for today's
failures of the JDBC runtime, alike. The
adapter gives a case an empty store, storages over it as servers with given configurations open them, and the few
arrangements below the ports that a case needs (the store as a server left it before its index was bound to the
accounts, the count of recorded writes, lost browser sessions, a count of what the store did). The PostgreSQL leg
needs the owned cluster and the ClickHouse leg the owned ClickHouse server; each fails without it. A case that passes
on one store and fails on another shows a defect of the contract or of an implementation. Suites that test PostgreSQL itself stay PostgreSQL-only and say why in their
Scaladoc: migrations and legacy data (`MigrationsTest`, `LegacyFreeCheckTest`, `HistoricalIdentityTest`,
`HistoricalStoredReadTest`, `PostgresIncompleteHistoryTest`), locks and races (`PostgresSemanticsTest`,
`AccountLockOrderTest`), the rows of its tables and its query plans (`ProjectionTransactionTest`,
`TagCompletionProjectionTest`, `PostgresQueryResourceTest`), statements and pool (`HttpAccountReadsTest`,
`PoolWiringTest`), and what the routes answer at PostgreSQL's time bounds (`PostgresTimeBoundsHttpTest`). `StartupConfigTest` starts `Main` from configurations of both stores, with PostgreSQL where a case
needs a store; `ClickHouseMainTest` starts it on ClickHouse; `RefusedProjectionStart` starts it, on PostgreSQL and on
ClickHouse, on a store whose index refuses start-up's projection ("A start that the index refuses"). What a commit
and start-up project of one revision is held by `StorageContract` on the three stores, also for generated documents
(`GeneratedDocuments`), and by `GeneratedProjectionTest` without a store.

### The unified search on PostgreSQL

`find` (`ItemRepository.find`, the route `POST /api/v1/find`) is one transaction of `PostgresItemRepository.find`
whose first statement, `SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY`, sets the transaction's mode:
the statements after it read one snapshot, so the nearest sets, the selection, the order, `total`, `pending` and the
evidence of an answer are of one state, and nothing is asked again at delivery. `PostgresFind`, which has the
statements, refuses a connection whose transaction is neither repeatable read nor serializable (`PostgresFindTest`,
case X1); it does not check that the transaction only reads. That the transaction of a find through the port only
reads is pinned by case X2, in which PostgreSQL refuses a statement of the find that would write. The values of a query,
the keys and contributions of the nearest sets and a cursor's position are bound values of closed templates. Its
statements:

- for a semantic or hybrid answer, for each page of 100 hits of each search text: the index's own statement on the
  same connection (`PostgresRetrieval.reads(c)`: the semantic page, ranked by the exact scan; no count goes before
  it and no setting of the vector index, "The semantic leg is the exact scan" below), and at most one statement
  that says of the page's records whether the
  store holds the revision of each hit and whether the record's current revision passes the search text's context;
- one statement for the page. The nearest sets are joined to the items as bound arrays; a search text is true by
  its words, by its join or by either; everything else of the query is compiled as `PostgresSearch` compiles it for
  `search`. In relevance order it scores, counts and orders the whole selection and returns one page of summaries; in
  a column order it is the statement of `search` over that selection;
- with evidence, unless the page is empty, one statement over the page's records only: the beginning of each
  description, and the stored text of those that matched by their words. No other statement reads a description or
  a stored text.

A query without search text and a lexical one run the page's statement (and the evidence's) alone and call no member
of the index. **How many pages** a nearest set takes is as on ClickHouse ("The unified search" below): one where
the index filters the whole context itself, otherwise until 100 records pass or the ranking of at most 1 000 records
ends.

**The semantic leg is the exact scan, whatever the scope holds.** `PostgresStorage.apply` constructs the index with
`SemanticScan.Exact` of `shared/retrieval-postgres`, as Blabber's storage does. A page of the index is one
statement. Its semantic leg computes the distance of every published chunk in the query's scope, keeps each record's
nearest chunk and takes the nearest 1 000 records. A find reads semantic pages alone; the page of a hybrid
`retrieve` also takes up to 1 000 chunks that match its words and fuses the two legs, and after its page a
`retrieve` reads each hit once more, a statement of the index for each (`RetrievalReads.visible`, in
`HaystackRetrieval.search`), to check that it may still be delivered. No count goes before a page, and no statement
of this storage reads an approximate index: the library no longer creates a per-profile graph over the chunks, and
each publication links its chunks to entries of the shared entries table, which an `Exact` page does not read. So the window that a nearest set is read from is the exact nearest 1 000 records at every size, and
what a page costs grows with the chunks in its scope. `PostgresFindTest`, case X3, records the statements of a
semantic and a hybrid find and retrieve through the storage as `Main` opens it: none is of the approximate path.
Beside them it records the same reads through an adaptive handle on the same store, as a control. Before the entries
index is built the first find is refused (`config`, `Absent`); once it is built the reads send that path's four
settings, its count and its page over the entries graph.

The scan this replaces, the adaptive one (`SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks)`), counted the
chunks in the query's scope before every page and answered a scope above 20 000 published chunks from an HNSW graph
over the chunks, in which every chunk had a node of its own. A group of more than about 320 chunks with one vector
could end a scan of it early: a page then came back short, or full and not the nearest, without an error ("Above the
exact scan's bound" below). The conversion that a start now runs retires that graph and gives equal stored vectors one
entry; an adaptive handle would walk a graph of entries, not of chunks (`shared/retrieval-postgres/README.md`,
"What a search reads"). This storage does not select it. The exact scan is the owner's decision of 2026-12-12 and stays
until the owner decides otherwise, after the entries index is provisioned and checked ("Upgrading a PostgreSQL store"
below). No configuration key chooses the scan; it is `PostgresStorage.apply`.

**What a page costs.** Measured on 2026-12-12 in two synthetic runs of a harness that is not committed (unit XS).
The runs were of the page statement as it stood at the commits named here; the statement has been rewritten since
(the same exact semantic leg, with another order among equal distances; another word leg, another rerank and read
of the payload, and a check of the index's lexical rule), and nothing here was measured on the rewritten statement.
A figure here is the time of the index's page statement in its transaction, and it is not a request's latency: the
query's embedding, the read of each hit after a page, the service's other statements (a find's around its pages)
and HTTP are not in it. Timed is the library's own `search` in a unit of work of the services' engine
(`JdbcDatabase.transaction`: a pooled connection, reset when it is borrowed, with the pool's statement timeout of
30 s), over the index as `PostgresStorage.apply` constructs it, filled by the library's own `put`, `claim`,
`accept` and `publish`, with a `VACUUM (ANALYZE)` of the index's tables after each fill; a page of 100 hits with
every source in scope. An owned PostgreSQL 18.7 with pgvector 0.8.7 and `initdb`'s settings (128 MB of shared
buffers, at most two parallel workers a gather, JIT on) under a role with the deployment's two settings, `work_mem`
4 MB and a statement timeout of 30 s; synthetic sources of four chunks (a title, a description, two tags) whose
vectors are random directions and a function of the text. The sizes 6 564 and 43 844 are the numbers of published
chunks that the deployed indexes of Haystack and of Manure held that day, read by two count statements: they make
the runs' chunk counts those of the deployed indexes and nothing more, and no figure here is a deployed service's
own cost. Whole milliseconds (a half rounds up) of the counted calls after one call of each page that is not
counted, each call with a text and so a vector of its own. *The semantic page* is the exact semantic leg with the
page's rerank and its `pending` count, which is what a find reads; *the hybrid page*, as a hybrid `retrieve` reads
it, adds the word leg, here for a word that one source in 200 holds. The host is shared (128 processors); its
1-minute load is beside each row as it was at the row's calls.

*At 256 dimensions*, the dimension of the model that both services are deployed with since 8 December 2026 (the
embedding-models campaign's record of the rollout; not measured and not read by this unit). Twelve calls a size
and page, a semantic and a hybrid call in turn (commit `4f599b744`; a load of 49 when the run began):

| Published chunks in scope | Sources | Semantic page: the twelve calls | Median | Hybrid page: the twelve calls | Median | Load |
|---|---|---|---|---|---|---|
| 6 564 | 1 641 | 60, 61, 61, 61, 60, 60, 63, 63, 62, 61, 61, 62 | 61 | 64, 75, 66, 61, 62, 62, 64, 64, 64, 63, 63, 64 | 64 | 42 |
| 43 844 | 10 961 | 331, 327, 328, 331, 329, 315, 317, 313, 325, 323, 325, 375 | 326 | 330, 328, 329, 319, 352, 329, 319, 336, 325, 326, 322, 331 | 329 | 46 to 48 |

*At 768 dimensions.* Five calls a size and page, all semantic calls of a size before its hybrid ones, the semantic
ones within three minutes of the size's fill (commit `581713df5`; the host was not calm: a load of 83 when the run
began and 62 when it ended):

| Published chunks in scope | Sources | Semantic page: the five calls | Median | Hybrid page: the five calls | Median | Load |
|---|---|---|---|---|---|---|
| 6 564 | 1 641 | 84, 97, 92, 81, 80 | 84 | 85, 85, 90, 86, 86 | 86 | 63 |
| 43 844 | 10 961 | 615, 1 527, 790, 884, 634 | 790 | 931, 585, 563, 559, 544 | 563 | 65 to 75 |
| 100 000 | 25 000 | 1 271, 1 211, 1 199, 1 253, 1 416 | 1 253 | 1 409, 2 310, 1 641, 1 379, 1 773 | 1 641 | 48 to 62 |

- **At the sizes of 12 December**, in the synthetic run at 256 dimensions, the dimension of the model that both
  services are deployed with (the campaign's record of the rollout, as said), a semantic page took 61 ms and a
  hybrid page 64 ms at 6 564 chunks, the size of Haystack's index, and 326 and 329 ms at 43 844, the size of
  Manure's (the medians; a load of 42 and of 46 to 48). In the synthetic run at 768 dimensions at the same chunk
  counts: 84 and 86 ms, and 790 and 563 ms (a load of 63 and of 65 to 75).
- **Where a vector is stored.** At 256 dimensions a stored vector has 1 032 bytes and stays in its row: at 43 844
  chunks the chunks' table held 61 MB in its own rows and 0 bytes in its out-of-line (TOAST) relation (9 424 kB
  and 0 bytes at 6 564 chunks). At 768 dimensions a vector has 3 080 bytes and is stored out of line: at 43 844
  chunks the scan of the table's own rows read 15 MB of the 188 MB that the table had without its indexes, and
  each chunk's vector was fetched from the rest for its distance.
- **Over the measured points the cost is roughly proportional to the chunks in scope**: at 768 dimensions 12.5 to
  18.0 µs a chunk for the semantic page and 12.8 to 16.4 for the hybrid one (the medians of the three sizes); at
  256 dimensions 9.2 and 9.7 µs a chunk at 6 564 chunks, 7.4 and 7.5 at 43 844. In the instrumented plans
  of the semantic page (`EXPLAIN (ANALYZE, BUFFERS)`, once a size after the timed calls) the pass over the scope's
  chunks takes most of the time: for each chunk a look at its publication and one at its audience, and its
  distance. At 768 dimensions it is 622 of 750 ms at 43 844 chunks and 1 229 of 1 463 ms at 100 000; at 256
  dimensions 296 of 402 ms at 43 844. From 43 844 chunks on, the sort that keeps each record's nearest chunk
  no longer fits `work_mem` and is written to disk (3 264 kB there and 7 440 kB at 100 000 chunks in the run at 768
  dimensions; 3 264 kB at 43 844 chunks in the run at 256).
- **Both pages' medians are given, and neither run isolates the cost of the word leg.** The two pages are asked
  other texts with other vectors. In the run at 768 dimensions all semantic calls of a size came before its hybrid
  ones while the host's load moved; in the run at 256 dimensions the two were timed in turn.
- **The 30 s were not approached.** At 768 dimensions the largest size timed, 100 000 chunks, took 1 253 and
  1 641 ms; by those two costs a chunk a page would take 30 s at about two million chunks in scope (2 400 000 and
  1 800 000): an extrapolation over about twenty times the largest size timed, on this host and with the data in
  memory, and no measurement. The run at 256 dimensions stops at 43 844 chunks and gives no such figure. A
  statement that reaches the bound is ended (`statementTimeoutMs`); the REST request is then answered
  `503 unavailable`, and an MCP tool reports `unavailable` as its result.
- **A find** reads one such page for each search text, and up to ten for a text whose context the index cannot
  filter, 80 at most: the bound is each statement's, and a find takes its pages' times together with those of its
  own statements.
- *Not measured:* a whole request (the query's embedding, the read of each hit after a page, the service's other
  statements, a find's statements around its pages, HTTP); a hybrid page for a common word; at 768 dimensions
  200 000 chunks, which that run was to time and did not reach before the host was needed again (on the loaded
  host the fill to 100 000 chunks took 21 minutes, most of them with one connection publishing: a fault of the
  harness's fill, on which no timed call depends), and a calm host; at 256 dimensions any size above 43 844; a
  model's vectors; the deployed services, of which nothing but the two counts was read; concurrent requests; a
  server with other settings or with less memory than the data.
- Raw output, the instrumented plans and the harness: `.local/embedding-models-20261205/evidence/XS/author/measure/`
  of the main checkout (`run-4` at 768 dimensions, `run-5` at 256), outside git.

*What follows, to the end of this section, was measured under the adaptive scan*, the setting this storage selected
until 2026-12-12: a bounded count before every semantic page, and above 20 000 published chunks in a query's scope
the approximate scan of the HNSW index. It stays as that setting's measured history. Its exact pages (a scope within
that bound) rank as every page does now, without the count before it; the rest of the page statement has been
rewritten since these runs. Its approximate pages, and what such pages return, describe a path this storage no
longer takes.

**Measured** twice on 2026-12-05, by harnesses that are not committed: through the port (`storage.items.find` and
`search`, so without HTTP and without the query embedding), an owned PostgreSQL 18.7 with pgvector 0.8.7 and
`initdb`'s settings on this shared host of 128 processors, synthetic records of three types in equal shares, one in
twenty archived, with two or three chunks each (title, description, a tag on half of them: 2 500 and 50 000 published
chunks), `limit` 20. Milliseconds over 25 rounds after 4 warm-up rounds, every scenario once a round; `deploy` is a
word of three records in ten.

- *Four dimensions*, the first measurement (commit `d214a6f8d`, a load average of 67 to 130): the median. The titles'
  vectors lay along one quarter circle and the descriptions' along another, and every tag had one vector. The same
  scenarios and vectors run again on commit `cff132175` under a load of 31 to 43 gave medians 7 to 23 % lower but
  for one.
- *768 dimensions* (commit `cff132175`; load 32 to 40 at 1 000 records, and 19 to 100 at 20 000, where a burst of
  other work fell into the rounds): the median and, in brackets, the 90th percentile. It was the dimension of the
  deployed embedding profile when this was measured, on 2026-12-05; since 8 December 2026 the deployed profile's
  vectors have 256 dimensions (the embedding-models campaign's record of the rollout). The same records and
  scenarios. A chunk's vector is a random unit vector that is a function of its text, as a model's is: every title
  and description has a vector of its own, and each of the two tags has one vector on all its records (5 000 each
  at 20 000 records). A search text's vector is that function of the text. Published by one worker, a record at a
  time, as a server publishes.

| Operation | Query | Order | 4 dimensions: 1 000 records | 20 000 records | 768 dimensions: 1 000 records | 20 000 records |
|---|---|---|---|---|---|---|
| `search` | `type:decision` | column | 2.3 | 12.9 | 1.6 (2.0) | 14.7 (19.4) |
| `find` | `type:decision` | column | 2.4 | 13.4 | 1.5 (1.9) | 14.5 (23.1) |
| `find`, evidence | `type:decision` | column | 2.6 | 13.5 | 1.8 (2.2) | 13.8 (20.8) |
| `search` | `type:decision deploy` | column | 4.7 | 47.7 | 3.4 (3.8) | 48.6 (79.7) |
| `find` | `mode:lexical type:decision deploy` | column | 5.0 | 49.3 | 3.7 (4.1) | 48.1 (78.9) |
| `find`, evidence | `mode:lexical type:decision deploy` | column | 6.2 | 50.2 | 4.7 (5.3) | 50.3 (83.3) |
| `find` | `mode:lexical type:decision deploy` | relevance | 6.0 | 68.5 | 4.7 (5.1) | 63.5 (99.5) |
| `find` | `type:decision deploy` (hybrid) | relevance | 62 | 1 233 | 72.8 (76.8) | 1 496 (2 478) |
| `find`, evidence | `type:decision deploy` (hybrid) | relevance | 66 | 1 180 | 73.8 (78.4) | 1 473 (2 498) |
| `find` | `type:decision deploy` (hybrid) | column | 68 | 1 141 | 72.0 (79.9) | 1 456 (2 298) |
| `find` | `mode:semantic type:decision deploy` | relevance | 61 | 1 155 | 69.9 (75.1) | 1 412 (2 287) |
| `find` | `tag:ops deploy` (hybrid) | relevance | 213 | 291 | 281 (294) | 2 653 (3 921) |
| `search` | `deploy` | column | 8.8 | 167 | 7.2 (8.0) | 133 (214) |
| `find`, evidence | `mode:lexical deploy` | relevance | 13.9 | 184 | 11.0 (13.4) | 164 (270) |
| `find`, evidence | `deploy` (hybrid) | relevance | 68 | 378 | 80.2 (85.8) | 780 (1 188) |
| `find`, evidence | `(deploy type:decision) OR (release tag:nix)` (hybrid) | relevance | 295 | 1 510 | 757 (799) | 3 921 (6 076) |
| `search` | the empty query | column | 3.1 | 24.2 | 2.6 (3.0) | 28.3 (37.9) |
| `find`, evidence | the empty query | column | 3.6 | 23.2 | 2.5 (3.1) | 29.8 (41.2) |

What the figures show:

- **The statements of `find` itself cost what `search` costs.** Attribute terms and a lexical query in column order
  are within 8 % of `search`; relevance order, which scores and counts the whole selection, took 68.5 ms against
  49.3 ms in column order for the same call (`mode:lexical type:decision deploy`, 20 000 records); evidence added at
  most about 1 ms. These statements read no vector, and the second measurement repeats them: within 9 % of `search`,
  63.5 against 48.1 ms, at most about 2 ms.
- **A semantic or hybrid find costs the index's statements, and those cost more with longer vectors.** One pass with
  every statement timed by `auto_explain` (instrumented, so slower than the table), `type:decision deploy` at 20 000
  records, where 16 001 chunks are in scope and the index scans exactly: with four dimensions the index's bounded
  count 554 ms, its semantic page 548 ms, the verdicts 0.45 ms, the page's statement 48.7 ms (592, 511, 0.5 and
  45 ms when run again beside the second measurement); with 768 dimensions 865, 671, 1.2 and 50 ms. At 1 000 records
  the four took 29, 31, 0.4 and 2.7 ms with four dimensions and 39, 36, 0.6 and 3.6 ms with 768. Without the
  attribute filter 48 000 chunks are in scope and the index scans approximately: with 768 dimensions the count,
  which stops at 20 001, took 0.29 to 0.33 s and the page 0.30 to 0.47 s. The count tests `vector_dims(embedding)`
  and so reads every vector it counts, which at this length is stored out of line: by a statement of its own, 0.26
  to 0.32 s for the 50 000 chunks of 768 dimensions and 0.02 s for those of four. That is the count of commit
  `cff132175`; since unit RC1 it reads no vector ("Measured again after two corrections" below).
- **A context the index cannot filter multiplies them by its pages.** `tag:ops deploy` at 1 000 records read four
  pages of the ranking, each with the index's two statements and the verdicts (213 ms against 62 ms with four
  dimensions, 281 against 73 ms with 768); at 20 000 records with 768 dimensions it read four approximate pages in
  2.7 s. Two search texts read the pages of both: 295 ms at 1 000 records and 1.5 s at 20 000 with four dimensions,
  0.76 s (seven pages) and 3.9 s (five) with 768. The four-dimension figures of these two queries at 20 000 records
  have one short approximate page where the 768-dimension run read four (the last point).
- **From the sixth execution of the page's statement in one find, a page cost about seven times more, at 1 000
  records with 768 dimensions.** Read from the plans of the instrumented passes of two stores: the first five
  executions of the exact scan's statement in a find took 48 to 55 ms and every later one 336 to 409 ms. That was
  the sixth execution in one find with 2 400 chunks in scope (its seventh page: the first, of a search text with an
  index filter, is another statement and took 39 ms), and 2 of the 7 and 51 of the 56 in two finds with 3 335 (in
  the second table below those two finds took 1.4 s and 21.6 s). Observed in the plans: the first five executions
  were planned with the call's values and the later ones by a generic plan, in which the cast of the query vector
  from its text, `$1::vector`, runs for every row of the scope (9 467 characters, 60 to 80 microseconds a row; by a
  statement of its own over 5 000 chunks, 18 ms with a custom plan, 320 ms with the generic one, and 19 to 23 ms
  with the generic one when the parameter is a `vector` or is cast once). Inferred from the code: the count of five
  begins with every call because the engine resets a connection each time it is borrowed (`DISCARD ALL`,
  `JdbcTransactionEngine`), which drops the prepared statements. At 20 000 records the generic plan was not met. In
  the instrumented pass all 90 plans of the approximate scan's statement had the call's values (10 executions in one
  find and 80 in another, 66 670 chunks in scope; the plans of the timed calls were not logged). The exact scan's
  statement over 16 001 chunks was tried in psql only, prepared there from the server's log: it kept its values
  through eight executions, and forced, its generic plan took 1.8 s against 0.7 s. Between 3 335 and 16 001 chunks
  in scope nothing was looked at. The cast of four numbers costs nothing that shows. The statement is the index
  adapter's (`shared/retrieval-postgres`); nothing was changed at that commit. Since unit RC1 the adapter binds a
  vector so that the server's parameter is a `vector`: the server still takes the generic plan, and it no longer
  costs more ("Measured again after two corrections" below).
- *Of the adaptive scan, which this storage no longer selects: the measured history of the approximate path.*
  **Above the exact scan's bound the index answers approximately, and what it then returns depends on the vectors.**
  A query whose scope holds more than 20 000 published chunks (`PostgresCandidatePolicy.exactScanChunks`) is answered by a
  scan of the index's HNSW graph, which is asked for 4 000 rows. Established on 2026-12-05 (nothing of the index was
  changed; `shared/retrieval-postgres/README.md`, "Worker and queries", names the mechanism):
  - *The 45 hits of the first measurement, a short page where 20 000 records were published, were a property of its
    vectors and not of their dimension.* Observed: the four-dimension harness run again gave 35 hits, `total` 35 and
    none of the exact nearest 100 records. A copy of its vectors in a scratch table with the index's definition gave
    38 rows of 4 000 whatever the scan's settings (`hnsw.iterative_scan` off or relaxed, `ef_search` 1 000,
    `max_scan_tuples` and the scan's memory raised), and 33 with the same coordinates padded with zeros to 768
    dimensions; 50 000 random directions of 4, 16, 64 and 768 dimensions gave 4 000 rows of 4 000. The harness's
    titles lay 7.9e-5 rad apart on their quarter circle. In the half precision in which the index holds vectors,
    281 consecutive titles (records 0 to 280) had one first coordinate, and the query was equally far from all of
    them. Computed over the table with the index's distance: the 32 nearest rows of each of the nine titles looked
    at among records 0 to 300 were titles of records 241 to 280; the first 600 titles chose their 32 nearest among
    94 rows; and the 32 nearest of each of the 38 rows the scan returned (the titles of records 243 to 280) were all
    among those 38. The half precision is not what it takes: an index over the same vectors in full precision, a
    control, also stopped short, at 77 rows. Inferred from the computed distances and from pgvector's sources (the
    graph itself was not read): rows this close together take the same few rows as their neighbours and those take
    each other, a scan that arrives there reaches no others, and it ends when it can reach nothing more, whatever it
    was asked for.
  - *With distinct vectors of 768 dimensions every nearest set that was asked for came back full.* Observed in four
    stores of 20 000 records with 40 300 or 41 000 published chunks, two published by one worker and two by 32 at
    once, in which every chunk but one tag's has a vector of its own: each of 16 search texts of other directions got
    100 hits and `total` 1 000, and every scan of them that was read gave 4 000 rows of 4 000 (all 16 in the stores
    by one worker, 3 in each of the other two). Such a page held 18 to 38 of the exact nearest 100 records. These are
    synthetic random directions, nearly equally far from each other; the share is no picture of a model's vectors,
    and no vectors made by a model were tried.
  - *Where many published chunks share one vector and the scope is above the bound, a nearest set can come back
    short, or full and not the nearest.* A model gives equal texts equal vectors, and the projection makes each tag
    of a record a chunk of its own (`ProjectionPolicy.project`), so a tag that many records carry is such a group.
    Inferred from pgvector's sources (the graph was not read): ten rows of one vector share an element of the graph
    and an element has 32 neighbours on the bottom layer, so from 321 rows on the neighbours of a group's elements
    can all be the group's own, and a scan that arrives there returns the group's rows and ends. Observed on scratch
    tables with the index's definition, a group of one vector among 1 000 other rows: 310 rows gave all 1 310, 320
    gave 1 319 of the 1 320, 321 gave 321, the group alone, and 325 gave 1 324 of the 1 325. A group of 330 rows
    among 100 others gave 330 in 19 of 20 builds of the same rows in the same order and all 430 in the other.
    Inferred again, since the runs show the rows returned and not the graph: that the builds differ because
    pgvector draws each element's level at random, so that a group above 320 rows closes in some builds and not in
    others. In the nine builds that returned the group alone and in which the scan's other settings were tried,
    none returned more.
    Through `find`, in stores of 20 000 records published by one worker:
    - one tag on 1 000 records, every other chunk distinct (41 000 published chunks, 39 000 of them in the default
      scope): the scan for the tag's text gave 991 rows of 4 000, and the find's page of 100 was full and right.
      After 950 of the 1 000 were archived (a second revision each, published by the worker), 36 150 of the 41 000
      published chunks are in the default scope, still above the bound, and the same semantic find there returned
      50 records and `total` 50, where 18 050 records are in scope and the nearest 100 are those 50 and 50 others;
      with `archived:all` it returned 100. The scan gave the tag's 1 000 rows, the scope's filter removed 950, and
      no other row came;
    - the tag on 300 records instead: 4 000 rows of 4 000 for every text, the tag's included;
    - the table's records with 768 dimensions, two tags of 5 000 rows each: a group this large fills the 4 000 rows,
      so no page is short, and 1 of 16 texts of other directions got 100 hits at one distance, 0.939, where its
      nearest 100 records lie at 0.861 to 0.899 (by that one distance, the records of one tag; which was not looked
      up);
    - the items of the second table below, three of whose five chunks are tags that 400 items, 2 857 or 2 858 items,
      or all 20 000 carry (66 670 chunks in scope): the semantic find for the text of a tag on 400 records returned
      100 records, every one scored 0.954185, so by a chunk that is not that tag's, where 267 records in scope have
      a chunk at distance 0. Two of the 100 are among the exact nearest 100; the scan gave 1 444 rows of 4 000. The
      hybrid find for the same text held all of the exact nearest 100 among its 365 rows, 2 of them with evidence of
      meaning. And 7 of 20 texts of other directions were answered with records at one distance or far from their
      nearest (0 to 2 of the exact nearest 100). `total` of the semantic finds was 100 each time, and nothing in the
      answer tells the caller.

    Whether the order in which the rows reach the graph takes part is not established: the first of these stores
    published by 32 workers at once gave 4 000 rows of 4 000 for the tag's text, where one worker's gave 991. That is
    one store of each kind, and two builds of the same rows can differ, so the order is not shown to be the cause.
    A server has one worker. `../docs/query.md` §7.4 stated the short set and the full one that is not the nearest
    as limits of a nearest set while this scan was selected.

**The query set of the ClickHouse measurement** ("The unified search" below) on PostgreSQL, the same day, commit and
server: the same items, five chunks each (title, description, three tags), vectors of 768 dimensions made as above,
published by one worker; 5 000 and 100 000 published chunks, one item in three archived. The median and 90th
percentile of 20 calls in milliseconds (of 5 where noted), one call after another, after one call of each query that
is not counted; load 34 to 41 at 1 000 items and 24 to 42 at 20 000 (beside each query in the raw output named
below):

| | 1 000 items: ms | Pages of the index | 20 000 items: ms | Pages of the index |
|---|---|---|---|---|
| `search`: `tag:t7 AND status:actual` by `modified-at` | 1.6 (2.5) | 0 | 15.1 (19.2) | 0 |
| `search`: `word123` by `modified-at` | 5.7 (6.9) | 0 | 136 (157) | 0 |
| `find`: `tag:t7 AND status:actual` | 1.5 (2.0) | 0 | 16.4 (21.3) | 0 |
| `find`: `mode:lexical word123` | 7.1 (7.6) | 0 | 118 (124) | 0 |
| `find`: `mode:lexical word123`, with evidence | 10.9 (12.2) | 0 | 120 (134) | 0 |
| `find`: `mode:semantic word123`, with evidence | 101 (106) | 1 exact | 743 (808) | 1 approximate |
| `find`: `word123` (hybrid) | 102 (106) | 1 exact | 810 (842) | 1 approximate |
| `find`: `word123`, with evidence | 108 (118) | 1 exact | 822 (862) | 1 approximate |
| `find`: `word123`, with evidence, 100 records | 108 (113) | 1 exact | 819 (878) | 1 approximate |
| `find`: `word123 type:fact`, with evidence | 100 (109) | 1 exact | 1 732 (1 861) | 1 exact |
| `find`: `word123 tag:t7`, with evidence | 1 362 (1 501) | 7 exact | 7 578 (7 911), 5 calls | 10 approximate |
| `find`: `word123 OR word200`, with evidence | 212 (241) | 2 exact | 1 409 (1 539) | 2 approximate |
| `find`: `tag:t7 (` eight words joined by `OR` `)`, with evidence | 21 609 (22 521), 5 calls | 56 exact | 55 887 (57 366), 5 calls | 80 approximate |

- At 1 000 items 3 335 chunks are in scope and every page is an exact scan; from the sixth execution of its
  statement in a find the generic plan answers, as said above: 2 of the 7 pages and 51 of the 56 in the instrumented
  pass.
- At 20 000 items 66 670 chunks are in scope and the pages are approximate: in the instrumented pass 0.15 to 0.6 s
  for the page's statement (median 0.36 s) and 0.39 to 0.73 s for the bounded count before it (median 0.43 s).
  `type:fact` leaves 16 670 chunks, within the bound, so its page is exact: 0.37 s there, after a bounded count of
  1.6 s, which then counts to the end.
- The find of eight search texts and a context the index cannot filter read 80 pages, the most a find reads, and
  took 55.9 s (the median of five calls; 55.4 to 57.4 s).
- What the approximate pages of this store return is the last case above: the timings are of finds whose pages may
  hold one tag's records.

**Measured again after two corrections** (unit RC1, 2026-12-05; commits `a12ce9fbe`, `4337998be`, both in
`shared/retrieval-postgres`). The two change what a find costs on PostgreSQL and no answer; a find reads its
nearest sets as before, a page of 100 hits a statement.

1. *A vector reaches the server as a parameter of type `vector`.* The adapter bound a vector as a string, which the
   driver declares character varying, under the statement's cast `?::vector`; it now binds it without a declared
   type and the server takes the type from the cast when it parses the statement. The statements' texts are as
   they were, and the server plans as it did: in the instrumented passes below it still took the generic plan for
   51 of the 56 executions of the exact scan's statement in one find, and that plan no longer converts the vector's
   text for every row.
2. *The count that chooses the scan reads no vector.* In a store that controls indexing, as Haystack's does, it is
   the query's scope without the test of `vector_dims(embedding)`. A chunk of a profile has the profile's
   dimensions (`accept` refuses another size, `publish` writes a job's accepted vectors under the job's profile, a
   profile's id is a hash of its space with its dimensions); no constraint of the table says so.

The harness, the server, the host and the synthetic vectors of 768 dimensions are those of the measurements above;
through the port, without HTTP and without the query embedding. The host is shared and its load moved during the
runs: a figure has the 1-minute load of its own calls in brackets, or shares the load its table's lead-in names.

*At 1 000 records*, each store published once at the base (commit `195b65c44`, the tree before the two) and asked
again after each correction, one set of calls a state, in the order of the columns: the columns differ by the
host's load as well as by the correction. Median ms. The first three rows are of one run a state, every scenario
once a round for 25 rounds, at a 1-minute load of 45 to 57 (base), 50 to 58 (after 1) and 30 to 33 (after 1 and 2)
at the rounds' beginnings; the other rows have the load of their own calls in brackets.

| `find` | Pages of the index | base | after 1 | after 1 and 2 |
|---|---|---|---|---|
| `tag:ops deploy` (the first table's records, 2 500 chunks) | 4 | 282 | 290 | 250 |
| `(deploy type:decision) OR (release tag:nix)`, evidence (the same records) | 7 | 754 | 519 | 431 |
| `type:decision deploy` (the same records) | 1 | 72.0 | 76.2 | 65.3 |
| `mode:semantic word123`, evidence (the second table's items, 5 000 chunks; 20 calls) | 1 | 101 (49 to 52) | 112 (49) | 102 (30) |
| `word123 tag:t7`, evidence (20 calls) | 7 | 1 301 (42 to 45) | 720 (50 to 55) | 689 (36 to 43) |
| `tag:t7 (` eight words joined by `OR` `)`, evidence (5 calls) | 56 | 21 312 (37 to 43) | 6 126 (48 to 56) | 5 301 (41 to 45) |

- *The generic plan*, in the instrumented pass that follows each state's timed calls (every statement timed by
  `auto_explain`; the load was 36 to 37 during the base's pass, 55 to 56 after the first correction and 45 to 49
  after the second): in the find of eight search texts the first five executions of the exact scan's statement had
  the call's values and the other 51 the generic plan, in all three passes. The 51 took 352 to 432 ms each at the
  base and 50 to 73 ms after the first correction, where the five took 48 to 49 ms and 54 to 62 ms. The server may
  take the generic plan from the sixth execution of a statement it holds prepared. Inferred from the driver's
  source and consistent with these counts: the driver sends a text by name from its fifth execution on a
  connection, and the pass's connection had run this text in the finds before, so the server's sixth execution
  was the find's sixth. On a new connection the first four executions are not of a named statement and the
  generic plan can come only later; that was not observed apart.
- *The count* at 1 000 items (5 000 chunks in the table, 3 335 counted), in the same passes: the scan of the chunks
  read 15 503 buffers before the second correction and 503 after it, of the statement's 55 508 and 40 508. The
  others are the authorization's look at each chunk's source, which the correction does not touch, so the count
  took 52 and 54 ms before (the medians of the 56 counts of that find at the base and after the first correction)
  and 47 ms after.

*At 20 000 items* (the second table's items; 100 000 chunks, 66 670 in the default scope, so the pages are
approximate): one store, published once by one worker (908 s) and then only read; the query set asked on it in two
rounds of opposite order (base, after 1, after 1 and 2, and a fourth state that was withdrawn, below; then back),
so that a drift of the load does not fall on one state. A cell has the first round's median and the second's in ms
(20 calls; 5 for the last two rows), each with the 1-minute load of its own calls in brackets, and after the colon
the two ratios to the base of the same round. The load was 15 to 89 over these sets; a figure taken above 70 is
marked *. No set was made again.

| `find` | Pages of the index | base | after 1 | after 1 and 2 |
|---|---|---|---|---|
| `mode:lexical word123` | 0 | 118 (31); 118 (27 to 28) | 125 (82 to 85)*; 110 (39 to 40): 1.06, 0.94 | 118 (40); 116 (72 to 75)*: 1.01, 0.98 |
| `mode:semantic word123`, evidence | 1 | 512 (28 to 29); 510 (28) | 632 (82 to 84)*; 516 (35 to 39): 1.23, 1.01 | 343 (39 to 40); 341 (66 to 72)*: 0.67, 0.67 |
| `word123 type:fact`, evidence (16 670 chunks in scope: the count runs to its end, the scan is exact) | 1 | 1 723 (28 to 30); 1 710 (24 to 25) | 1 759 (51 to 63); 1 708 (30 to 33): 1.02, 1.00 | 1 201 (37 to 38); 1 214 (47 to 55): 0.70, 0.71 |
| `word123 OR word200`, evidence | 2 | 1 293 (25); 1 281 (22 to 23) | 1 486 (64 to 68); 1 346 (36 to 48): 1.15, 1.05 | 1 026 (32 to 36); 1 025 (38 to 42): 0.79, 0.80 |
| `word123 tag:t7`, evidence | 10 | 5 004 (25 to 28); 5 101 (23 to 24) | 6 347 (51 to 68); 5 066 (33 to 36): 1.27, 0.99 | 3 353 (36 to 37); 3 509 (42 to 47): 0.67, 0.69 |
| `tag:t7 (` eight words joined by `OR` `)`, evidence | 73 | 48 173 (25 to 86)*; 45 370 (15 to 22) | 49 608 (40 to 64); 46 070 (18 to 48): 1.03, 1.02 | 34 068 (28 to 32); 33 720 (29 to 38): 0.71, 0.74 |

- *The first correction at this size.* No generic plan was observed here, before or after: all the plans of the
  approximate scan's statement in the six instrumented passes of these states had the call's values (10 of 10 and
  73 of 73 in the two finds). These rounds do not isolate a speed-up of the first correction at this size. Three of
  its first-round ratios are above 1.1 (1.23, 1.15, 1.27), in the set during which the load reached 89.
- *The count*, which stops at 20 001 chunks, in the instrumented passes (their load: 40 to 42 and 20 to 26 after
  the first correction, 28 and 27 to 29 after the second, 72 to 86 and 15 to 29 at the base): 399 and 418 ms
  before the second correction (the medians of the ten counts of `word123 tag:t7` in the two rounds; 437 and
  406 ms at the base) and 244 and 248 ms after it; the scan of the chunks read about 123 000 buffers of the
  statement's 423 000 before and about 3 070 after. Where it counts to its end (`type:fact`, 16 670 chunks): 1 603
  and 1 490 ms before, 981 and 1 148 ms after, 410 003 buffers of the scan before and 10 003 after. What is left is
  the authorization's look at each chunk's source, about 300 000 buffers for 20 001 chunks, which nothing here
  changed.
- *The pages.* In this publication of the store the find of eight search texts read 73 pages (80 in the store of
  the second table, which was another publication).

*A form that was built, measured and withdrawn*: after the first page of 100 hits, a later read of a search text's
ranking carried up to 1 000 hits under the default policy's chunks of 8 192 bytes, which is the rest of the ranking in
one statement, and fewer under larger chunks, down to 100. It was built for PostgreSQL and for the in-memory store and
measured on PostgreSQL only. In the same two rounds at 20 000 items the find of eight search texts took 7 794 (68 to
132)* and 7 531 (104 to 171)* ms where it took 34 068 and 33 720 ms with the two corrections, and `word123 tag:t7` 708
(29 to 30) and 714 (169 to 170)* ms where it took 3 353 and 3 509; at 1 000 items, in one set at a load of 24 to 26, 1
403 and 188 ms against the table's 5 301 and 689. Before it was built, one statement of 900 hits took 144 ms (126 to
209) through the index's port where the nine pages it replaces took 1 073 ms (888 to 1 487), at a load of 70 to 73;
the 900 hits as the adapter returned them held 456 371 bytes of UTF-8 in their ids, chunk texts and provenance, which
is not what the statement's answer weighs on the wire or in the heap. It was not adopted because what one read holds
is not bounded by the policy's chunk size: a hit carries its chunk's provenance with the field's pointer
(`ProjectionPolicy.project`), which can be as long as the keys of a record, up to the document's one MiB, and the
adapter decodes every row of a read before the find can stop. A find that is answered from two small pages could then
need more heap for one read than a deployment's bound gives (`maxHeapMb`): 800 hits whose pointers have 768 KiB each
are 600 MiB (established by reading the code in the unit's review; not run). Raw output of all of this, the rounds'
table and the scripts: `.local/embedding-models-20261205/evidence/RC1/` of the main checkout, outside git.

Not measured: a model's own vectors (every vector here is synthetic, so how often a model's query vector arrives at
a group of equal vectors is not known); the deployed service, from which nothing was read; at what size of scope
between 3 335 and 16 001 chunks the server stops choosing the generic plan; `find` through the route, with the query
embeddings; concurrent requests; a store above 20 000 records.

Raw output with the load beside each figure, and the harnesses (not part of the suites):
`.local/search-followups-20261205/evidence/S7/` of the main checkout (`tables.md`), outside git.

### Upgrading a PostgreSQL store

A start of this build converts a populated index in the shared library's tables. `shared/retrieval-postgres/README.md`
("Direct entry upgrade") says what the conversion does and what it refuses. It is registered: nothing enables or skips
it, and it does not make this server read the new entries index (the semantic leg stays exact, above).

**Establish before the day, on an isolated copy of the real store.** None of this is known for the deployment.

1. *The role's `TEMPORARY` privilege.* As the service's login, on this database, run
   `SELECT has_database_privilege(current_user,current_database(),'TEMPORARY')`. If it is false, the administrator
   grants `TEMPORARY` on this database to this role. The provider in this repository (`nix/postgres/provider.py`) grants
   `CONNECT, TEMPORARY` to the role it creates, but whether the deployed role holds it has not been read. Without it
   the start refuses after the conversion has committed (below). `check-config` and `migrate` alone are not a
   probe: only `serve`, at stage `projection`, checks it.
2. *The inventory.* The physical chunks (`SELECT count(*) FROM pony_retrieval_chunks`), their dimensions, the indexes
   on that table that use `hnsw` (only `pony_retrieval_hnsw_d<dimension>` graphs are retired; any other refuses the
   start) and the lexical rows still to rebuild.
3. *The times.* With the real role, the pool's limits (by default statement 30 s, lock 5 s, idle in transaction 30 s,
   socket 40 s) and the real start unit, time `check-config`, `migrate` to its exit and `serve` to `haystack: ready`,
   separately. Under Home Manager the migrate unit ends a start after 180 s (`TimeoutStartSec`,
   `nix/hm/agentic-services-server.nix`). The NixOS unit `haystack-setup` sets none in this repository
   (`nix/nixos/haystack.nix`), and `systemctl show` reads `TimeoutStartUSec=infinity`: nothing ends a start there. During
   the conversion the unit stayed `activating` (observed 15 December 2026). The only completed conversions are the
   library's, at 6,564 chunks (the number of published chunks Haystack's index held on the day of the page measurements above)
   1.806 s with no old graph and 1.725 s with one retired, plants of 768 dimensions (the recorded model has 256),
   without lexical backlog, under a role with the ordinary deadlines
   (`shared/retrieval-postgres/README.md`, "Offline conversion of populated Direct stores"). They are not this
   service's start. **No stop-to-ready time of this service is established.** Do not schedule the upgrade unless the
   owner accepts the rehearsed stop with margin. Raising the unit's limit for one upgrade is the owner's decision; no
   database limit is lengthened.

**Which transaction converts.** `SELECT to_regclass('pony_retrieval_migrations')` tells. If the index is installed,
`migrate` converts it: the service's own ledger step (`0008-direct-ann-compat`) and the library's migrations are one
transaction, and both commit or neither does. If it is not installed, `migrate` writes the service step and leaves the
index alone; the first `serve` creates the index, with nothing to convert, at stage `embedding` or `projection`. Under
Home Manager `serve` requires the migrate unit and then runs the migrate step again, which finds it done.

**The order.**

1. Stop `serve` and every other process that writes this database: a second Haystack, a stand-by, workers, the units
   of `migrate-store` and `revert-store`, index builders. Keep the units from restarting by themselves (the NixOS
   `haystack.service` has `Restart=on-failure`).
2. Take a consistent backup and have it restored once, as the rehearsal.
3. Install the new build. Start only it: the migrate unit (`check-config`, then `migrate`), then `serve`.
4. Wait for `haystack: ready` on standard output. It follows the lexical rebuild, the privilege check and the
   projection of every item (stage `projection`). A successful exit of `migrate` is not readiness.
5. Search by words and by meaning. Both answer exactly; the new build reads no entries index.

**If a start fails**, keep `serve` stopped and read its line, `haystack failure stage=… code=…`, and the unit status. A
start that a unit's limit ended is a failure of the unit, not a `config` error of the library.

- `code=config` with the message "Grant TEMPORARY on the database to the service role." at stage `projection`: on an
  installed store the conversion and the service step have already committed. Grant the privilege and start the
  new build again.
- `code=config` with the message `config`, at `migrate`: the conversion refused a graph, the lexical constraint or a
  profile's policy. `code=jdbc-23514`: a chunk does not match its generation and profile, or a link failed its byte
  check. Nothing committed, the service step with it. The store is still the earlier build's, but do not start that
  build. Do not drop the object a refusal names. The owner decides.
- `code=jdbc-57014` (a statement over its limit) or `code=jdbc-55P03` (a lock wait over its limit): nothing committed;
  both ledgers are at the earlier build's. A lock wait can clear once the blocker is found. A statement that ran past
  its limit with no blocker will run past it again: repeating the start is not a remedy, and no limit is lengthened.
  The owner decides.
  A crash of PostgreSQL during the start prints the same `code=jdbc-57014`; PostgreSQL's log tells the two apart.
- A connection lost at the COMMIT, a start ended by the unit's limit, or a crash of PostgreSQL: the outcome is unknown
  until you look at both ledgers: `SELECT to_regclass('pony_retrieval_direct_ann_fence')` and `SELECT 1 FROM
  schema_migrations WHERE version='0008-direct-ann-compat'`. On an installed store both are present or neither is. Then
  start the new build again: it finds the step done or runs it from the beginning. Seen on 15 December 2026, in a test
  VM with an emulated CPU (so slower than a real host), on 3,000 chunks of 768 dimensions, upgrading from the build
  deployed that day (revision `74a2d5a33`, library ledger at step 5: one start runs library steps 6 to 13 in one
  transaction, with `0008-direct-ann-compat`):
  - The unit's limit (12 to 14 s in the test; 180 s in production) ends the unit with SIGTERM. The server finished the
    transaction, committed and exited with status 143. The unit was `failed` with result `timeout`, the server printed
    no failure line and no port opened, but the store was converted: the ledgers show it.
  - If the server outlives the unit's stop time (90 s; 2 s in the test), SIGKILL ends it. The conversion's backend went
    on for up to about 3 s and rolled back. Both ledgers were as before; the deployed build started and served on that
    store; the new build then completed.
  - A killed postmaster: the server exited with status 1 within 0.3 s, `code=jdbc-57014 error=JdbcFailure
    message="database-unavailable"`, and no port opened. PostgreSQL restarted, its redo took under 1 s, both ledgers
    were as before, the deployed build started there, and the new build then completed. Under the NixOS module
    systemd restarted `haystack-setup` and `haystack` by itself when PostgreSQL returned, and that run completed
    (seen once).
- Never start the earlier build on a store whose ledgers show the conversion, never delete a ledger row, never drop a
  foreign index. The deployed build (`74a2d5a33`) started on a converted store ends at once with `haystack failure
  stage=migrate code=config error=Fault message="unknown database migration"` and exit status 1. Under the Home Manager
  unit, which restarts on failure, it tries again every 5 s and never opens its port. It changed nothing in the
  database. On a store that an interrupted start rolled back, going back is still possible: the deployed build starts
  and serves there. After a commit a way back is the restore of the backup, with the writes made since reconciled by
  hand.

**Provisioning and activation are separate, and neither is part of this upgrade.** The conversion builds no entries
index. An absent index does not stop a find or a retrieve on this release. Only on the owner's word, for each
dimension in use: build the index concurrently, outside a transaction, analyze it, check `Ready` from the application's
path and read an executed broad plan and its answers on an isolated copy
(`shared/retrieval-postgres/README.md`, "Operating the Manifest vector index"). Choosing `Adaptive` then is a change of
`PostgresStorage.apply` and a new build. Do not rebuild on `Pending`, do not drop a `Foreign` object, and do not drop
a dimension's index because one namespace stopped using it.

## Selecting a store

`storage` selects a distage store module. Omit it or use `postgresql` for the PostgreSQL default and its `database`
section. Use `clickhouse` with the `clickhouse` section for ClickHouse, or `mongodb` with the `mongodb` section
for a MongoDB replica set. `memory` needs no store section and keeps nothing across a restart. Sections that are
present are validated even when not selected. `check-config` checks the same configuration as `serve` without
contacting the database. Start waits for durable stores are bounded and cancelable before the serving resource opens.

## Storage on MongoDB

In the executable's JSON configuration:

```json
{
  "storage": "mongodb",
  "mongodb": {
    "url": "mongodb://mongo.example:27017/?replicaSet=haystack-rs",
    "database": "haystack",
    "user": "haystack",
    "passwordFile": "/run/credentials/haystack/mongodb-password",
    "authSource": "admin"
  }
}
```

The URL names no database or credentials. `user`, `passwordFile` and `authSource` are all required together or
all omitted for a replica set without access control. `passwordFile` is absolute (or uses `$CREDENTIALS_DIRECTORY/`).
`startWaitMs` is optional and has the usual database start-wait bounds. This selection is in the executable settings;
Nix deployment modules have not been changed to render it.

`haystack.storage.mongodb.MongoStorage` composes the item repository, shared accounts, retrieval and
manifest ledger in a dedicated database on a MongoDB replica set. It stores current items and immutable
revisions (with canonical JSON text), recorded write outcomes, retained identity names, and the activity
project binding. Item, revision, replay outcome and retrieval projection commit in one transaction.
Reads use a snapshot; concurrent processes are fenced at the store head so a lost writer cannot apply its
revision or record its outcome out of order. Accounts and indexing jobs share this same store capacity.

Search, find, completion and observed values read and decode every current item in one snapshot, then
use the query kernel in the server process. Their transfer and memory costs grow with the size of the
current corpus. Find also reads the retrieval index in that snapshot. Startup projects one item per unit;
this bounds combined projection work without changing the item or its history. The runtime defaults are
25,000 documents and 100,000 index entries per writing unit, with the server's 16 MiB BSON document limit
and the configured time limits. A projection or import piece beyond a bound leaves no partial writes.

The import port takes the PostgreSQL store's revisions, recorded writes and accounts, with the progress
marker committed together with each piece. Only a database without service data or a service binding is an import
target. Shared layout markers are not data. An unfinished or retired target refuses startup. `migrate-store` reads the
MongoDB records back at a single store head before retiring PostgreSQL; the first successful server start rebuilds the
index. `revert-store` retires the target and restores PostgreSQL without copying later target writes back. The target's
retirement identity includes the database and a credential-free server address (a hash of the canonical seed list and
replica set for multiple seeds). There is no MongoDB transfer source or model readings store. See [operations](../docs/operations.md#selecting-or-moving-storage).

Run `nix develop .#chronicle --command bash haystack/scripts/test-mongodb.sh` for the MongoDB contract
legs, including imports from memory and PostgreSQL. The runner owns both the MongoDB replica set and
the PostgreSQL cluster and requires a nonempty JUnit run with no failures or skips.

## Storage on ClickHouse

`haystack.storage.clickhouse` is `HaystackStorage` on one ClickHouse server (owner decisions Q252, Q261: the services
are to run on ClickHouse behind the same ports, Haystack first). It is a package of the server and not a module of its
own, because it implements the server's ports and uses the server's domain and `Mutation.decide`. Its store module
selects it through the distage axis. Its code names no
PostgreSQL class, `java.sql` type or SQL of PostgreSQL, and uses no reflection. The server's configuration selects it
("Selecting it"), and so do the Nix modules ("From the Nix modules"); the native executable, built from the same
`Main`, serves on it ("The native executable").

```scala
ClickHouseEngine.resource(EngineConfig.production(Endpoint(uri, database, user, passwordFile)))   // one for a process and a database
ClickHouseStorage(engine, policy, profile, indexingPolicy): HaystackStorage                    // as PostgresStorage(database, …)
```

A store that was laid out before the engine's `control` had the server's check of the head is refused at the
start (`stage=migrate code=store-layout`), and no upgrade is built: an operator of a test store has an
administrator of the server drop the store's tables and starts the server again, whose start lays the store out;
nothing of the old store is carried over (`shared/clickhouse-runtime/README.md`, "The tables it starts on").

It composes three parts over that one engine (`shared/clickhouse-runtime`), each of which opens no unit of work inside
another's: the items (`ClickHouseItemRepository`), the accounts (`shared/service-auth-clickhouse`) and the index
(`shared/retrieval-clickhouse`, bound to the accounts' preference rows by `IndexingPreferenceLayout`).

### Selecting it

```json
"storage": "clickhouse",
"clickhouse": {"url": "http://127.0.0.1:8123", "database": "haystack", "user": "haystack",
               "passwordFile": "$CREDENTIALS_DIRECTORY/clickhouse-password", "startWaitMs": 120000}
```

beside the other keys of the configuration, where a PostgreSQL deployment has `"database": {…}` and no `storage`
(or `"storage": "postgresql"`).

- `url`: the HTTP interface of the server, `http` or `https`, a host and optionally a port, nothing else.
  `database`: a name of letters, digits and `_`. `user`: no control character and nothing beyond U+00FF, since it
  travels as an HTTP header. `passwordFile`: optional (a user without a password), an absolute path,
  `$CREDENTIALS_DIRECTORY/` expanded as for the other files, read for every statement; a password that cannot be
  the value of an HTTP header (a control character other than tab, a character beyond U+00FF) is refused when it is
  read, as an unreadable file is, and no line or failure holds it. `startWaitMs`:
  optional, 1 000 to 3 600 000, 120 000 without the key, as `database.limits.startWaitMs`. Nothing else: the engine's
  bounds are its production values (`EngineConfig.production`), and a member the section does not have is refused,
  so that a misspelt `passwordFile` is not a server asked without its password.
- A section that is present is validated whichever store is selected, so one file can hold both (`migrate-store`
  reads both). `serve` and `migrate` use the selected one only. An unknown `storage`, `"clickhouse"` without its
  section, PostgreSQL without `database` and a section with a member missing or malformed are configuration faults
  (`stage=config code=config`), at `check-config` too, which reaches no store.

**From the Nix modules.** `smind.services.haystack` (NixOS) and `smind.hm.services.agentic.haystack` (Home Manager)
render both keys from the options `storage` and `clickhouse.*` (`nix/lib/service-clickhouse-options.nix`); `database`
is optional there once ClickHouse is selected, and a section whose options are given is rendered whichever store is
selected. `clickhouse` takes the connection of a key of the managed provider,
`config.ponygirls.serviceClickhouse.connections.<key>` (`nix/clickhouse/README.md`), or the values of a server the
host does not provision; the root README has an example for each module family ("Haystack on ClickHouse"). On NixOS
the selected store's password is loaded as a credential (ClickHouse's as `clickhouse-password`, which the file names as
`$CREDENTIALS_DIRECTORY/clickhouse-password`); the other section, when given, names its place there too, and the
units that set up and serve do not load it, since no command they run reads it. The unit of the migration between
the stores loads both ("Migrating a PostgreSQL store to ClickHouse", "Through the Nix modules"). Under Home Manager
the file names the paths.

- The unit that runs `check-config` and `migrate` (`haystack-setup`, under Home Manager `<prefix>-haystack-migrate`) is
  ordered after and requires `clickhouse.readinessUnit`, the provider's `ponygirls-clickhouse-database-<key>.service`:
  the database exists and the user signs in before a start, so a start does not meet `clickhouse-81` or wait out
  `startWaitMs` at boot. The server's unit requires that unit, as on PostgreSQL.
- By that chain a restart of the ClickHouse server's unit, and a death of its process, restart the key's unit, the
  set-up unit and the server process: under these units Haystack does not ride out a restart of ClickHouse as
  "In operation" below describes it. What is described there is what the process does when the ClickHouse server
  stops answering while its unit stays as it is (in the check `haystack-clickhouse-vm`, with the ClickHouse process
  stopped by a signal: the same Haystack process answered `GET /api/v1/health` 200 and reads `503`, and served again
  once the server went on).
- No start timeout supervises the projection at start ("The projection at a start": a second or two on a store
  whose items are projected, 22 to 25 ms for each item that has to be projected). The set-up unit
  runs `check-config` and `migrate` only, which do not grow with the store (a oneshot: no start timeout on NixOS, 180 s
  under Home Manager). The server's unit sets no `Type=` and has no readiness protocol: by systemd's default (`exec`
  on the pinned NixOS's systemd 262, `simple` on older ones) it counts as started once its process runs, so a start
  of minutes is neither killed nor marked failed, and the unit is `active` while the port is not yet bound
  (the modules' proxies answer `503` `unavailable` meanwhile).
- The executable's heap has a bound only where the option `maxHeapMb` gives one: megabytes, rendered as `-Xmx<n>m`
  before `serve`, before `migrate-store` and before `revert-store`, 32 to 32 768 (the executable refuses more: its image addresses a heap of
  32 GB at the most). Null, the default, renders no argument, and the command lines are what they were: the
  executable then takes up to 80 % of the memory it sees. No default is proposed: on ClickHouse the bound a server
  needs follows its corpus ("Heap"), so no one number is safe for every store, and a default would change the memory
  behaviour of the PostgreSQL deployments that run today. "The native executable" has what was measured under
  bounds.
- The options refuse at evaluation what `check-config` would refuse at the unit's start: ClickHouse selected without
  its options, PostgreSQL without `database`, a `url` outside the rule above, a database or user name the section
  refuses (the options admit visible ASCII in a user's name; the server also admits U+00A0 to U+00FF), a start wait
  out of range, a member the section does not have, a password file that is no absolute runtime path. The check
  `haystack-module-config` gives every configuration the two families render, for either store and for both sections,
  to the native `check-config`, and a table of admitted and refused values of each member to both sides.
- PostgreSQL's backup units exist only while PostgreSQL is selected; the modules back up nothing of a ClickHouse
  store and warn so (`nix/clickhouse/README.md`, "Backup": a cold copy).

**What a deployment provides.** One self-hosted, non-replicated ClickHouse server (Q261; the suites run 26.10.4.207)
reachable at its HTTP interface, a user that may create tables and read and write in the database, and **the
database itself**: the engine makes tables, never a database, and a start against a server without it ends at once
(`code=clickhouse-81`). One server process for a database: a second one is safe and costs refused writes ("Where it
differs"). The server's settings the engine relies on are sent with every statement or written into its tables
(`shared/clickhouse-runtime/README.md`); what a deployment must not do is in that README too (a row policy or a
profile `filter` on the engine's tables).

**A start** has the stages it has on PostgreSQL, each with the same meaning, and prints the same lines (restart
robustness spec §3 and R-c); the codes are this store's.

| Stage | On ClickHouse | Ends a start with |
|---|---|---|
| `config` | as for PostgreSQL | `code=config` |
| `database-wait` | `ClickHouseWait` (`shared/clickhouse-runtime`): `SELECT 1` in the database, as the user, until the server answers or `startWaitMs` has passed, an attempt each second. Reports `haystack database-wait code=<code>` once and `haystack database-wait ready seconds=<n>` after a wait | at the bound `code=<what the last attempt met> … message="database-wait-timeout"`: `clickhouse-unreachable` (no answer), `clickhouse-unreadable` (an answer that is not the server's), `clickhouse-http-502`…`504`. At once, `message="database-unavailable"`, for what waiting does not change: `clickhouse-<exception code>` (516 a user the server does not know, 194 a wrong password, 81 no such database), `clickhouse-http-<status>`. At once too, with a line of its own, `haystack failure stage=database-wait code=credential-file error=RuntimeFailure message="credential-file"`: the password file cannot be read, or its password cannot be an HTTP header value |
| `database` | the process's one engine is made (`ClickHouseEngine.resource(EngineConfig.production(endpoint))`); it sends nothing before its first statement, where PostgreSQL's pool opens its connections here | |
| `migrate` | the engine's tables and the staged tables of the index, then one unit: the layout, the activity project, the account layout | `code=config` for a store of another layout or project; `store-unavailable`, `conflict-with-writer` (another process migrated at the same moment: start again) |
| `embedding` | as for PostgreSQL, through the ports ("The embedding identity"): the last adoption is read in a unit that only reads, and the decision is recorded by the stage `projection`, in the unit of its first page | `code=model-identity-unknown` and `code=config` as on PostgreSQL; `code=conflict` when another process adopted while the embedding service was asked (start again); the engine's codes |
| `accounts`, `projection`, `wiring`, `bind` | as for PostgreSQL, through the ports | the engine's codes (`store-unavailable`, `store-fault`), the four classes, the queue's (`admission-timeout`); in `projection` also a refusal of the index by its code, as on PostgreSQL (`code=conflict`: "A start that the index refuses") |
| `serve` | as for PostgreSQL, and the process ends by itself when the engine raises its fault (`ClickHouseEngine.faulted`), after which every unit fails and nothing is to be continued from this engine, whichever unit met it, a request's or the reload's. The fault has two causes: the log contradicts itself (a broken chain of headers, a head that moved back, two headers in a slot); or something was thrown inside the engine after a unit's block was sent, so that the engine cannot say what became of that unit (its caller was told `outcome-unknown`) and lets no unit follow it | `haystack failure stage=serve code=store-fault error=ClickHouseFailure message="store-fault"`, exit 1, for both causes. The supervisor starts the service again. After the second cause the new process serves: the unit is whole in the log or absent, as after a crash of the process, and a new engine reads the head and goes on. After the first the next start fails with the same code until the store is repaired |

So `haystack failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure
message="database-wait-timeout"` is this store's `… code=jdbc-08001 error=JdbcFailure message="database-wait-timeout"`.
No line carries the URL, a name, a password or a text of the server. `Main`'s `StartFailure.Known` takes the engine's
names from `ClickHouseStart.known`.

A refusal of the index or of the embedding client (`RetrievalError`) is named by its own code on both stores, since
owner decision Q274; before, such a start ended `code=internal error=RetrievalError message="unexpected failure"`.
An invalid `retrieval.embedding` ends `check-config` and a start
`haystack failure stage=config code=config error=RetrievalError message="config"` (the other lines of that object are
in "The embedding identity"), and a projection that the index
refuses ends `serve` `haystack failure stage=projection code=conflict error=RetrievalError message="conflict"`
(`code=invalid` for a projection beyond the index's bounds, more than 100 000 chunks of one item; `code=config` on
PostgreSQL for retrieval tables that another version of the index laid out). The text of such a refusal is never
printed: it may hold a value.

One start failure is still `code=internal` on both stores, as it was before a store could be selected, and is the
owner's to decide (naming it changes PostgreSQL's line): a `database` section that breaks `JdbcConfig.validate` (a URL
with credentials, a limit out of range) ends `check-config` and a start
`… stage=config code=internal error=IllegalArgumentException message="unexpected failure"`, where the same fault of
the `clickhouse` section is `code=config`.

**In operation, against PostgreSQL** (the measurements are below):

- Every request costs more: an item commit 84 ms against 6.6, a read 14 against 1.5, an exact search 64 against 2.3 at
  1 000 items and linear in the corpus, a lexical query of 10 hits 333 against 12. A start costs less than on PostgreSQL
  while the index holds the items as they are projected (0.2 to 0.4 ms an item against 4.5 to 5.4) and more for each item it
  has to project (22 to 25 ms against 7 to 10: "The projection at a start"). Units that write run one at a time in a
  process, 10 to 25 a second.
- The heap follows the corpus: a search holds every current item decoded, eight of them at once at the most
  ("Heap" below). Size `-Xmx` for the store, not for PostgreSQL's footprint.
- While the ClickHouse server is away every request is answered `503 unavailable`, and a reload of the accounts
  that met it away is published as failed, so requests stay `503` until the next reload (`authReloadMs`) succeeds.
  The process needs no restart. After a restart of the ClickHouse server its first write is answered `503` once
  more and writes nothing (the engine registers its writer again); the same request sent again commits.
- Each reload of the accounts is a unit in the queue of the units that write, every `authReloadMs`; unchanged, it
  writes nothing and takes no slot.
- Reads and engine start-up pay for uncollected versions. On a user without collection privileges they continue
  to grow with write history, not just with current rows.
- A unit has a duration bound, answered `503 unavailable` as PostgreSQL's statement timeout is, and a size bound
  that no request reaches ("Where it differs").

### Collection

With `storage: clickhouse`, the serving writer runs one collection pass ten minutes after it starts serving and ten
minutes after each pass ends. Ten minutes is the normal slot horizon: eligible versions wait at most one more
interval if passes keep up, without running a mutation for every write. The pass removes superseded versions, old
tombstones and headers in `control`, and old stages that no remaining row names from `retrieval_chunks_v3`,
`retrieval_parked_v3` and every `retrieval_vectors_<dimensions>` table in the database, including old dimensions.
The staging horizon is one hour; its safety margin makes stages eligible after two hours at the production bounds.
Stages from engines that predate timestamped stage IDs are not collected. A pass does not erase live rows,
logical history the application still keeps, backups or detached parts. Mutations rewrite whole parts; allow
disk space for another copy of the largest affected part.

The floor's unit joins the normal background writer queue. Passes do not overlap in the process. A stopping service
waits for the pass in progress before closing the engine. The ten-minute cutoff is per mutation wait, not per pass;
a running pass can outlast an operator's stop timeout. A completed pass logs `Collected.line`: floors, conflict
and removal counts, timings, `unfinished` tables and `ended` mutations. On `floorConflicts` the engine can finish at
the recorded floor without moving it. An unfinished or ended mutation stops that table's work for this pass; the
other tables continue. A failing statement stops the pass and logs a sanitized failure class, as does the first
pass refused `store-unavailable` after a ClickHouse restart. All of these wait for the next scheduled pass; there
is no service-level retry loop. A fatal store fault still stops the service as before.

`haystack-server collect-store CONFIG.json` runs one pass on an already migrated ClickHouse store, without serving,
and prints the same report to stdout (including partial results for `unfinished` or `ended`); errors go to stderr
with a nonzero exit. Beside a writing process it may remove at the recorded floor without moving it. The serving
writer's schedule is what normally advances the floor. Do not start `collect-store` during `revert-store`; before
reverting, stop the serving collector and wait for every standalone collection pass to finish. The collection
preflight checks the configured activity project as well as the current store layout. Use one writer and stop
older binaries before upgrading to layout 4; do not start an older binary on an upgraded store.

The pass needs `ALTER DELETE` on `control` and every staged table (or on the service database) and `SELECT ON
system.mutations`. The managed ClickHouse provider deliberately grants neither: mutation rights there would let
one tenant read other tenants' rows during a delete. On that provider, or any other user missing a grant, the
schedule and command name each missing privilege as `collection-not-permitted`; deleted data stays until the
missing privileges are granted. The service keeps serving and checks again at the normal interval. Do not grant
mutation rights to a tenant on a shared provider server; use an isolated server where the service can hold them.
See [the engine's collection rules](../../shared/clickhouse-runtime/README.md#collection).

### What it guarantees, and how each holds

A unit of work of any member is one unit of the engine: every read of it is of one state, the one at the head it
opened at, and what it writes is one block of the log or nothing. That one mechanism carries what PostgreSQL keeps by
a transaction, two advisory locks and its constraints.

| The port says | Here |
|---|---|
| A commit is atomic: the revision, the token that wrote it, the recorded outcome, what `search` reads and the projection with its job | One unit: the recorded write and the current revision are read at the unit's head, `Mutation.decide` decides, and the item, its revision, the revision's text, the recorded write, the identity it names and the index's rows are one block. The index is given the unit's own view (`ClickHouseRetrieval.on(view)`), and it reads the owners' indexing preferences, the account adapter's rows, in that unit. The chunks are staged before the block and are read only through the row of the block that names their stage |
| A commit whose projection the index refuses keeps nothing | The refusal is thrown inside the unit, which then writes no block |
| A write is decided once for an identity, and a repeat answers the recorded outcome (`replayed`), another operation `replay-conflict` | The recorded write is a row under a digest of the identity (user, token, request id), read first in the unit; the row keeps the identity as given and is compared with it |
| Commits of one identity or one item are each decided against what the ones before left, or fail `conflict-with-writer` | In a process, units that write run one at a time. A unit commits only in the slot after the head it read, so a commit of a second process that read the same head is refused and writes nothing. This holds for every two commits, whatever they name |
| Every operation but `commit` only reads, at one state, and does not wait for a commit | `ClickHouseEngine.read`: a snapshot, outside the queue of the units that write. `complete` reads its values and its ids at one state |
| An account transaction reads the identities the items name | A row for each identity, written by the first commit that names it, under the name with ASCII letters in lower case; the account storage reads it through its unit's view (`HaystackIdentityHistory`) |
| A committed preference decides every later query, claim and free-text atom | The index reads the preference rows in its statements, the item search in its unit, each at its snapshot |
| `migrate`: the layout and the activity project, or both verified; a refused call changes nothing for a reader; of concurrent calls one takes effect | The tables are made by repeatable statements and stay; the layout of Haystack's kinds, the layout of the account kinds and the binding are one unit, which a refusal leaves unwritten. A second process fails `conflict-with-writer` and, called again, finds the work done |
| `initializeProjection`: every current item, in units of a bounded number of items | The staged tables of this storage's index, then the items in key order, page by page, each page one unit: at most 1 000 items and 8 MiB of them, read by two ranges of keys with a limit, and what the index holds of them by two more after checking the rule binding. The unit writes the projections the index does not hold, 32 items at the most, and a page with more to do ends there ("The projection at a start"). A unit that changes nothing takes no slot. The first page's unit reads the store's layout row before its items and refuses a store in the middle of an import, as `migrate` does |
| `background`: with one capacity, requests wait behind no more of the worker than its units in progress | One queue of units that write: `background` is `index`. The worker polls by `background.claim`, the store's own claim: a look for a due job in a unit that only reads, outside that queue, and a unit in it only for a job the look found due. A poll that finds no job does not enter that queue (`shared/retrieval-clickhouse/README.md`, "The worker's poll") |
| Durable when the effect ends | The engine's statement: the block was acknowledged and read back and the table syncs every part; a crash of the server process leaves a unit whole or absent. Power loss was not tested |
| Failures of the store | The engine's, passed on as they are: the four classes as `StorageFailure`; `store-unavailable` and `store-fault` (`ClickHouseFailure`) and the queue's and the admission's (`RuntimeFailure`) without a class. The routes answer `unit-too-large` `413 too-large` and each of the others `503 unavailable`; a serving process ends on `store-fault`; `index.failureCode` names all of them |

No sentence of `HaystackStorage` or `ItemRepository` is left unkept (the design's section 6.4 goes through the rows
slice S2-P had restated). What is coarser than the port asks: exclusion holds between any two units that write, not
only between those that name one item or identity.

### What it owns

In the database's `control` table, every kind that starts with `haystack.`, and no other (`HaystackKinds`); the account
adapter owns `account.` and the retrieval adapter `retrieval.` and the staged tables `retrieval_*`. Haystack's own rows
need no staged table, and of the typed columns only `n1` of the weight rows.

| Kind | Key | Body | PostgreSQL |
|---|---|---|---|
| `haystack.store` | `layout` | the layout's number, `4`; `4/importing` from the first unit of an import to its last; `4/retired`, for good, once `revert-store` left the store for the one it was migrated from | `schema_migrations` |
| `haystack.store` | `activity-project` | the activity project | `store_metadata` |
| `haystack.store` | `import` | JSON: the import that fills the store or filled it (whether it ended, where its records come from, the last piece taken and where to go on, the item it is in the middle of, the greatest key of an item it began). Only a store that `migrate-store` filled has it | none |
| `haystack.item` | the qualified id | a line of JSON (revision, created and modified at and by), a line feed, the document's canonical text | `items` |
| `haystack.weight` | the qualified id | empty; in `n1` what the item's row weighs in an answer: its key, its body and the rest of its line, in bytes | none: the pages of a read of many items go by it |
| `haystack.revision` | `<qualified id>/<revision in ten digits>` | JSON: created and modified at and by, the token | `item_revisions` without the text |
| `haystack.document` | as its revision's | the canonical text, byte for byte | `item_revisions.document_text` |
| `haystack.write` | SHA-256 of the JSON array of user, token and request id | JSON: the three, the digest's format and value, the outcome, the instant | `write_requests` |
| `haystack.identity` | SHA-256 of the name with ASCII letters in lower case | empty | the four columns `HaystackIdentityHistory` reads there |

A qualified id (`QualifiedId.encodeKey`) holds no `/`, so `<qualified id>/` is the prefix of one item's revisions
only, and keys order by their bytes. A stored row that cannot be read (a body without its fields, a text outside the
write envelope) is `unavailable`, never a default. One commit writes an item's row and its weight: a read of many
items that finds an item without its weight, or a weight without its item, answers `unavailable` too, and passes over
no item. PostgreSQL's derived rows (`item_links`, `item_search`, `item_tag_values`) have no counterpart: the search
reads the documents.

**The store's layout number is 4.** `migrate`, which every start makes first, can still take the service's
layout from 2 or 3 to 4 where the index is empty or has a compatible lexical binding; it rewrites no data. The
layout-4 mark keeps binaries that predate collection from opening a store where a pass can run. The same unit
checks the index's layout and rule (`retrieval.layout` and `retrieval.lex-rule`). Earlier index data is refused as
`code=config` with `incompatible retrieval layout: rebuild the retrieval namespace from authoritative projections`;
the service layout is not raised on refusal. Rebuild from authoritative projections rather than converting
old index stages. Stop earlier binaries before the change and do not run them against the new index.

Layout 1 was these kinds without the weight rows. The storage wrote it before a page became two ranges of
keys, when no server could select the storage (`Main` constructed PostgreSQL only), so the only stores of it
are those of test and measurement runs. Layout 1 remains refused as `unknown database migration`: there is no
step from layout 1 to 2, and such a store is made anew.

**Before the step to layout 4, every process of the earlier binary is stopped, and none is started after it.** The
module's units keep the rule: the serving unit requires the migrating unit and is ordered after it, so the serving
process of the earlier binary is stopped before `migrate` of this one runs, and an earlier binary that is started
later ends at `migrate` (`unknown database migration`). Run by hand, it is the operator's rule.

**An import adds no kind and no number.** A store that `migrate-store` is filling has `4/importing` in its layout's
row, which no binary reads as a layout it knows: this one says that a migration is unfinished, one that does not
know imports refuses the store as it refuses layout 1 (`unknown database migration`). The import's last unit writes
`4`. So a store written without an import (no row `import`) is read as before, as a complete store:
the contract cases run on such stores, and an import refuses one as a store that holds something
(`StoreImportContract`).

### Where it differs from PostgreSQL

- **No Models view.** The store for the models' readings is not built on this engine: a server here records
  nothing of its model calls, the dashboard offers no entry "Models", `/api/models/v1` is `not-found`, and the server
  says so at its start ("The Models view").
- **Nothing waits between processes.** A second server process on the database, or `migrate` beside `serve`, is
  safe: where PostgreSQL makes a commit wait for a lock, the commit that comes second fails `conflict-with-writer`
  here, also when the two named different items, and its request is answered `503 unavailable`; sent again it is
  decided anew. With one process for a database no request is refused so.
- **In a process every unit that writes waits for the one before it**: item commits, account transactions (a sign-in
  holds the queue for one password derivation, `shared/service-auth-clickhouse`), the worker's steps, and its polls
  that find a job due (a poll that finds none is a unit that only reads, outside the queue). The
  design accepts 10 to 25 such units a second (Q261); an item commit took 88 ms here.
- **After a restart of the ClickHouse server the first unit of a process that writes fails `store-unavailable`**
  (the engine registers its writer again): one `503`, nothing written, and the same request sent again commits. Reads
  are not affected. While the server is away every request is answered `503`.
- **`outcome-unknown` is an ordinary answer** of a commit that was in doubt at its unit's deadline: the client sends
  the same request again and gets the recorded outcome if it took effect, as the port says of every failure.
- **A unit is bounded**: 60 s from its opening read (`unit-too-long`) and one block of 1 048 448 row versions and
  256 MiB (`unit-too-large`). The routes, the account plane and `/mcp` answer each by what it is (`Http.storeFailure`).
  - `unit-too-large` is final, `413 too-large`: the same request sent again is as large. No request reaches it. The
    largest unit a request makes is an item commit: six row versions of Haystack's and two of the index, a document
    of at most 1 MiB twice among them, about 2.1 MiB by the engine's measure; chunks are staged and do not count.
    Start-up does not reach it either: a unit reads at most 1 000 items of 8 MiB together and writes the index's
    rows for 32 of them at the most.
  - `unit-too-long` may succeed later, `503 unavailable`: it is answered as a statement that PostgreSQL ends at
    `statementTimeoutMs` is (`PostgresTimeBoundsHttpTest`). Nothing of the unit exists, and a client that wrote
    sends the same request again. Any request reaches the bound while the server answers so slowly that the
    statements of its unit take 60 s together (a statement may take 20 s on the server; an item commit is ten). A
    read that is too slow by what it reads is answered `unavailable` each time, as a statement that always times
    out is on PostgreSQL: `search`, `complete` and `values`, in the routes and the MCP tool, on a store whose current
    items, with their history until old versions are collected, take 60 s to read; `find`, in its route, on such a
    store too, and a semantic or hybrid one also by its pages of the index ("The unified search"). Every page of
    items is read in the one unit, at 24 ms for 1 000 items of 940 bytes here, so about 2.5 million such items; the
    heap is short long before.
- **`complete` and `observedValues` are computed from all current items**, as the in-memory repository computes them:
  PostgreSQL takes the first 100 values and the first 20 ids in SQL before it filters.
- **Refused in addition**: a principal whose user id or token id UTF-8 cannot encode (the engine keeps text as
  written and refuses what has no UTF-8 form; PostgreSQL would store a replacement character).
- **Cost of reads grows with uncollected history.** A read of all items reads every remaining version of every
  item's row and takes the newest. With no successful passes, this includes every version ever written.
- **No constraint of the server stands behind the rows.** What is refused is refused by this code.

### The projection at a start

`initializeProjection` (stage `projection`) visits every current item at every start. On this store a statement
costs 5 to 15 ms whatever it returns and units that write run one at a time, so a start is made to cost what
changed, not what the store holds: it decides a page of items at one state and writes only what is left to do.

**A page** is one unit of the engine (`ClickHouseItemRepository.initializeProjection`):

1. the items after the last one handled, by two ranges of keys with a limit: the weights of the next items, then the
   items that fit, at most `rows` of them and 8 MiB of their rows, always one;
2. each of them projected under the corpus policy, in the process (`ProjectionPolicy.project`);
3. the index asked which of these projections it does not hold already (`RetrievalReads.outstanding`,
   `shared/retrieval-core`). It checks the rule binding, then reads the sources' rows by a range of keys with a
   limit, makes over them the checks `put` makes, and reads the publications of the sources that have a row by
   another range. It names the sources
   `put` would change or refuse, and those whose publication has no owners;
4. the items it names, and no other, written through the index in that unit: their projections in one call
   (`putAll`, every check of `put` for each source, so that a version the index holds with other content is
   refused there as a `conflict` and fails the start: "A start that the index refuses"), and a publication without
   owners its owners.

So an item the index holds as it is projected costs its share of six statements a page (the unit's opening read,
two ranges for the items, the rule binding and two ranges for the index) and nothing of its own. A page of such
items changes nothing: its unit takes no slot, stages nothing and writes nothing. "Holds as it is projected" is the index's own answer for
exactly what `put` would do: the same version with the same chunks, attributes, audience, flags, expiry and owners,
for the storage's profile, a head that was not removed, and no parked head whose owners have come to allow indexing.

**A start costs one statement beside its pages.** The first page's unit reads the store's layout row by its key,
after its opening read and before its items, and while the row says that a migration into the store has not ended
(`4/importing`: "Migrating a PostgreSQL store to ClickHouse") the unit fails as the configuration fault `migrate`
ends with; it has read no item then and writes nothing. The row is read in that unit, and not in a unit of its own
before the pages (two statements, and another state than the first page's), so that the refusal and the first read
of items are of one state. No later page reads it: a migration begins only in a store that holds nothing, so a
store in which the first page found an item, and a layout's row that is not a migration's, will never be in the
middle of one, and a first page that found no item is the last. A start on a store of *p* pages whose items the index holds as they are
projected therefore sends 5 + 5 *p* statements: the four tables of the engine and of a lexical index, each made
where it is not there, the layout's row, and five for each page (and a range more for each place where a page's
sources lie apart in the index, below). A first page that is decided again after another writer's commit reads the
row again, as it reads everything again.

**How a page is cut.** A unit projects or attributes at most 32 items (`ProjectionItems`), whose projections have
at most 20 000 chunks together (`ProjectionChunks`; always one item). Each such item costs a staged `INSERT`,
synced, so a unit of 32 takes 0.7 s here and stays far inside the engine's 60 s; its block is one or two rows for
each (a unit is one block of at most 1 048 448 rows). A page that holds more to do ends before the first item
beyond that, and the next page begins with that item. `rows` is 32 for the first page and after every page that
had something to do, and twice the page before, up to 1 000 (`SettledItems`), after a page that had nothing to do.
A store whose items are projected is read in pages of 32, 64, 128 and so on to 1 000 items; a store whose items
are not is read no further than a unit projects.

**The index is read in its own order.** The index orders its sources by the base64url form of their ids and the
items order by their qualified ids, which is another order. A page's sources are therefore one run of the index's
keys or a few. A range answers the sources up to the last row it returned, and a source that other sources
separate from the one before it costs one range more at the most (`shared/retrieval-clickhouse/README.md`,
"Sources projected again"): 11 ranges of the sources for the 8 pages of 3 000 items whose ids end in digits, 45
for the 25 pages of 20 000.

**A start that does not end.** A unit is whole or absent, and each item is with its projection in the unit that
read it. A start that ends at any point (the process is killed between two pages, the store fails, the outcome of
a unit is unknown) leaves the pages whose units committed as a complete start leaves them, and nothing of any
other; the next start finds them projected, reads them and goes on with the rest. A second process that commits
while a page's unit is under way makes the engine refuse that unit (`conflict-with-writer`): nothing of it exists,
and the page is decided again from its first read, with what that process committed in the state it reads, and
with half as many items, so that it is done sooner. After twenty refusals of one page in a row the start fails
with that code, as it failed at the first before: a writer that does not stop. The supervisor starts the service
again, and the pages that committed stay. A page that only reads is never refused.

**Which failure a start meets first.** A page's items are all read and decoded before the index is asked, and a
page is up to 1 000 items. An item whose stored text cannot be read therefore fails its whole page
(`code=unavailable`) before any of the page is projected, also ahead of an item earlier in that page which the
index would refuse (`code=conflict`: "A start that the index refuses"); with pages of 32 items a start met the
earlier item's refusal first. And what a refused or an unreadable item holds back is the items of its unit that
had something to do, up to 31 others, anywhere in its page: they stay unprojected at every start until the fault
is gone. The start fails either way, and the pages whose units committed stay.

**Measured** on 2026-12-01 on the host of the figures below (128 cores, shared: the 1-minute load average of each
run is given with its figures, and the runs of this slice were made while it was 25 to 178), the owned server with
production's bounds, items of about 940 bytes with one revision each, the transport fixture's policy (metadata and
every string leaf: 7 chunks an item, no embedding). "At the port": `initializeProjection` of a storage opened anew,
on the JVM, three starts where nothing changed and two under a corpus policy of another name. "Until ready": the
native executable from its spawn until it is ready, the store written through its own routes; that includes what a
start does beside the projection, 0.2 to 0.3 s. Milliseconds for each item, with the whole start in brackets.

| | PostgreSQL | ClickHouse before (`a9d86ea7`) | ClickHouse now |
|---|---|---|---|
| **At the port, nothing changed**: 200 items | 4.4 to 6.6 (0.9 to 1.3 s; load 73 to 77) | 20 to 22 (4.1 to 4.3 s; load 28 to 33) | 0.8 to 1.0 (0.16 to 0.21 s; load 35 to 38) |
| 3 000 items | 4.5 to 5.4 (13.5 to 16.2 s; load 57 to 68) | 20 to 26 (60 to 77 s; load 25 to 178) | 0.24 to 0.37 (0.7 to 1.1 s; load 34 to 92) |
| 20 000 items | 4.1 to 5.6 (82 to 111 s; load 52 to 92) | not run: 3.1 statements an item, seven to eight minutes | 0.20 to 0.25 (4.1 to 5.1 s; load 100 to 112) |
| **At the port, every item projected again**: 200 items | 5.9 to 6.0 (1.2 s; load 70 to 74) | 59 to 60 (11.7 to 11.9 s; load 31 to 33) | 20 to 22 (4.1 to 4.4 s; load 35 to 38) |
| 3 000 items | 7.4 to 10.4 (22 to 31 s; load 59 to 93) | 64 to 65 (191 to 194 s; load 26 to 64) | 22 to 25 (67 to 76 s; load 34 to 92) |
| 20 000 items | 6.2 to 7.8 (124 to 156 s; load 49 to 86) | not run | 30 (597 s; load 60 to 100) |
| **At the port, the first start of a store**, as after an import: 3 000 items | none: its commits project | 76 (227 s; load 30 to 178); 61 at 200 items (load 29) | 21 (64 s; load 34) |
| Statements for each item: nothing changed; every item projected again | | 3.1; 5.2 | 0.1 at 200 items, 0.016 at 3 000, 0.0075 at 20 000; 1.3 |
| **Until ready, nothing changed**: 200 items; 3 000 items | 0.86 to 1.2 s; 11.4 to 18 s (load 24 to 84) | 4.6 s; 71.9 s (load 24 to 66) | 0.41 to 0.56 s; 1.5 to 1.8 s (load 39 to 137) |
| **Until ready, every item projected again**: 200 items; 3 000 items | 1.4 to 1.5 s; 20 to 25 s (load 70 to 104) | not run | 4.9 to 6.7 s; 99 to 115 s (load 57 to 128) |

- **Nothing changed: what remains for an item** is its share of a page and what the process does for it. These
  measurements predate the rule binding check. A page of up to 1 000 items was five statements, and a start one
  more: 48 statements for 3 000 items (the four tables,
  the layout's row, eight pages, and three ranges more where a page's sources lie in two pieces in the index), 150
  for 20 000, where it was three statements for each item. The process reads and parses the item's row, projects
  it and digests its chunks, about 0.1 ms; at 3 000 items that is a third to a half of the start. A small store
  pays for the first pages of 32 and 64 items: 20 statements for 200 items, 0.8 to 1.0 ms an item. A store of
  20 000 items, eight minutes before by its statements, starts in 4 to 5 s. (The times of this table were taken
  when a start did not yet read the layout's row and sent 47, 149 and 19: one statement of 5 to 15 ms less.)
- **Every item projected again: what remains for an item** is the statement that stages its chunks. The engine
  stages under a stage of one source and syncs each staged `INSERT` as it syncs a block: 16 to 18 ms at the median
  here and four fifths of the start, more while the disk is busy (24 ms a statement in the run of 20 000 items).
  The rest is the unit's ten other statements, shared by its 32 items (3 to 4 ms an item), and the process (0.5
  ms). Before, each item also cost a point read of its source, of its job and of its publication and a statement
  over the accounts' preference rows; these are now two ranges and one statement for the unit. With an embedding
  profile a head that replaces another also reads the rows of its earlier job's accepted vectors, one range more
  for each item (2.4 statements an item where it was 6.2).
- **What would take the staged statement away**, neither built: a stage that holds rows of several sources, so that
  a unit of 32 items stages by one synced statement and an item costs about what it costs on PostgreSQL (the
  engine's `Staging` has stages of one source; a collector of rows that nothing names would have to tell a stage's
  rows apart by source); or staging outside the unit by several statements at once (the design's 5.7, which the
  engine offers), for which the index's port needs a call that stages before the unit that records.
- **The executable** was measured through its routes, as "The native executable" below measured it before: its
  start takes 1.5 to 1.8 s at 3 000 items where it took 71.9 s, and 33 to 38 ms for each item it has to project,
  more than the JVM's 22 to 25 at the port (measured beside the other probes of this run; not examined further).
  After a start at 3 000 items it has 84 to 92 MB resident, where it had 77 MB: a start holds a page of up to
  1 000 items with their projections, and no longer 32.
- **PostgreSQL** projects every item again at each start by `put`, with the statements it had: the statements it
  receives from the storage's suites are the same before and after this change. Its index answers `outstanding`
  too, and no service calls it there.
- **A unit that writes also reads the accounts' preference rows**, in one statement over all of them, as each `put`
  of a new head did for its item before: the rows of the accounts that made a choice, not of the items.
- **A publication without owners that cannot be attributed** (its revision is gone, or the server has no embedding
  profile to rebuild it under) is asked for at every start, three statements for such an item, as before.

Raw output, the probes and their runners: `.local/storage-ports/evidence/haystack-clickhouse-startup/` of the main
checkout (`before/`, `after/`, `probes/`), outside git.

### The exact search

`search`, `complete` and `observedValues` are evaluated in the process, by `haystack.query.Search` (the definition the
in-memory repository answers by, and the oracle of the contract cases), over every current item read in the unit:
`ItemRow.all`, page by page. A page is two bounded reads, each a range of keys with a limit, so that the server reads
on from a key and stops, whatever follows: the weights of the next items (at most 8 193 small rows), then exactly the
items that weigh 8 MiB together at the most. A page is cut by weight because a document can be 1 MiB and an answer
is bounded; start-up reads its pages of items the same way, and no statement of the storage names a table of
all items. The preferences that bind a free-text atom are read in the same unit, once for each account. An invalid
query, sort, limit or cursor and an unknown value set are refused before the unit opens.

Translating the query language to statements of the server was measured for one query and not built. What stands
against a whole translation: a field comparison is exact for numbers of up to 131 072 digits (PostgreSQL's `numeric`,
from which the bounds of a document were taken), and ClickHouse's widest decimal has 76; a pointer walks any depth of
a document's `fields`; a phrase is a run of words inside one segment; `linked-from` reads the links of every item; a
free-text atom follows two accounts' preferences. A statement could answer the queries without those, and narrow the
others before the process evaluates them.

Measured on this host (128 cores, a 1-minute load average of 10 to 18) on 2026-12-01, the nixpkgs server 26.10.4.207
with production's bounds and `fsync` of every part, PostgreSQL 18 of the pinned build on the same host, items of about
940 bytes (a title, a description of 60 words, three fields of which one is a number, three tags), one version of each
item. At the port, median of 20 in milliseconds:

| Current items | Operation | PostgreSQL | ClickHouse, in the process (built) | ClickHouse, one statement (not built) |
|---|---|---|---|---|
| 1 000 (0.9 MB) | `tag:t7 AND status:actual` by `modified-at` | 1.1 | 44 | 17 |
| | `word123 AND field["/estimate"] >= 40` by `title` | 36 | 57 | |
| | `complete("tag:t")` | 1.4 | 41 | |
| | `observedValues("tags")` | 1.7 | 41 | |
| 20 000 (18.8 MB) | `tag:t7 AND status:actual` by `modified-at` | 5.8 | 494 | 65 |
| | `word123 AND field["/estimate"] >= 40` by `title` | 180 | 817 | |
| | `complete("tag:t")` | 8.9 | 496 | |
| | `observedValues("tags")` | 15 | 493 | |

So the search is linear in the corpus: about 20 ms and 24 ms more for each 1 000 items of this size, of which the
server's part is the smaller (the one statement over the same rows took 65 ms at 20 000 items, with the documents'
JSON read where it is asked; typed columns would make it less). The rest is the process's: 19 MB of rows received and
each document parsed for each search. Not built, either of which would bring a search near the statement's cost: the
translation above for the queries it can answer, and decoded items kept between searches under their key and revision
(an item's revision never changes, so a search would fetch keys and revisions and the documents it does not hold).

**Heap.** A `search`, `complete`, `observedValues` or `allCurrent` call holds every current item, decoded, until it
has answered. Measured as live heap (what the JVM has in use after a forced collection): the decoded items of one
call are 2.7 MB at 1 000 items and 59 MB at 20 000, about three times the bytes of the items' rows (2 700 to 2 950
bytes for an item of 940); while a search ran at 20 000 items, the most seen was 66 to 72 MB above the idle
process, sampled between forced collections. On top is the page being decoded, which a sample can miss: an answer of
at most 18 MiB as bytes, as text and as parsed lines. These calls are units that only read, and an engine with
production's bounds runs eight of them at once and lets 64 more wait (`EngineConfig.production`, `readers`). So
together they can hold eight times that: about 0.6 GB at 20 000 items of this size and 3 GB at 100 000, beside what
the server needs otherwise. S2-H2 sizes the heap for the store it expects (eight calls, each four times the bytes of
the current items), or gives the engine fewer readers at once: searches then wait for each other, 30 s at the most
before one fails `admission-timeout`. Start-up holds a page of at most 1 000 items and 8 MiB with their projections,
and a commit one item. The modules give the bound with `maxHeapMb` ("From the Nix modules"); by this rule a store of
3 000 items of 940 bytes needs 90 MB for the eight calls beside what the server needs otherwise, and the native
executable under `-Xmx128m` answered sixteen searches, eight at once, on such a store, while under `-Xmx64m` it
ended with an out-of-memory error ("The native executable").

### The unified search

`find` (`ItemRepository.find`, the route `POST /api/v1/find`) is one unit of the engine that only reads
(`ClickHouseItemRepository.find`), in which `haystack.query.FindKernel`, the definition the in-memory repository
answers by, has three things of the one state the unit opened at:

- every current item, read as the exact search reads them (`ItemRow.all`);
- for a semantic or hybrid answer, the index's ranking for each search text, through the index's view of the unit
  (`ClickHouseRetrieval.reads(view)`): one statement for each page of 100 hits of a nearest set;
- the indexing preferences of the accounts the items name, once for each account, where a search text is matched by
  its words or the query negates a text atom.

So the nearest sets, the selection, the order, `total`, `pending` and the evidence of an answer are of one head, and
nothing is asked again at delivery. `ClickHouseFindTest` counts it on the engine's wire (case X2): one opening read
and no block, the statements `search` sends for the same items and accounts, and one statement of the index for
each page.

**How many pages.** One for a search text whose context the index filters by itself: `project:`, `type:`, `status:`,
`importance:`, `human-attention:` and the archive default. With any other term beside the text (a tag, a date, an
author, a link, a field, a negated word, an `OR` of predicates) the kernel reads on until 100 records pass or the
index's ranking ends, which is at most 1 000 records: 10 pages for a search text, and 80 for a find, which has at
most eight search texts in these modes. `mode:lexical` and a query without search text read no page.

**Measured** on this host on 2026-12-05 (commit `c53a96a85`), the server and the bounds of "The exact search", the
same items of about 940 bytes, each projected as five chunks (title, description, three tags; `maxChunkBytes` 8 192)
and published by the production worker with vectors of 768 dimensions, the bounds of a nearest set production's
(100 nearest, pages of 100). The host's 1-minute load was 51 to 73 where it was 10 to 18 for the tables above (the
first search took 44 ms there and 80 ms here), so these figures compare with each other and not with those. At the
port, a page of 20 records, median and 90th percentile of 20 calls in milliseconds, the statements of a call counted
on the wire:

| 1 000 current items, all published | ms | Statements |
|---|---|---|
| `search`: `tag:t7 AND status:actual` by `modified-at` | 80 (102) | 3: the opening read, the weights, the items |
| `search`: `word123` by `modified-at` | 89 (121) | 4: and the preference of the one account |
| `find`: `tag:t7 AND status:actual` | 56 (76) | 3 |
| `find`: `mode:lexical word123` | 89 (100) | 4 |
| `find`: `mode:lexical word123`, with evidence | 89 (109) | 4 |
| `find`: `mode:semantic word123`, with evidence | 221 (279) | 4: no preference, one page of the index |
| `find`: `word123` (hybrid) | 222 (271) | 5: the preference and one page |
| `find`: `word123`, with evidence | 233 (264) | 5 |
| `find`: `word123`, with evidence, 100 records | 219 (237) | 5 |
| `find`: `word123 type:fact`, with evidence | 199 (219) | 5 |
| `find`: `word123 tag:t7`, with evidence | 1 051 (1 201) | 11: seven pages (667 of the items are not archived) |
| `find`: `word123 OR word200`, with evidence | 402 (442) | 6: two search texts, a page each |
| `find`: `tag:t7 (` eight words joined by `OR` `)`, with evidence, 5 calls | 7 891 (8 365) | 60: eight search texts, seven pages each |

| 20 000 current items, none projected (load 52 to 60) | ms | Statements |
|---|---|---|
| `search`: `word123` by `modified-at` | 904 (985) | 8: the opening read, the weights and the items of each of three pages, the preference |
| `find`: `mode:lexical word123` | 869 (948) | 8 |
| `find`: `mode:lexical word123`, with evidence | 932 (1 075) | 8 |

- A find without search text and a lexical find cost what `search` costs for the same query: the read and the
  decoding of every current item. Relevance order, `total` and the evidence of a page add nothing that these figures
  show.
- A semantic or hybrid find costs that and its pages. A page was not timed by itself: by the difference between
  the medians above and the lexical find's, over the pages read, it is about 110 to 160 ms here, at 1 000 published
  records of five chunks. The page is the index's statement, which grows with the index's rows
  (`shared/retrieval-clickhouse/README.md`, "Measured"). A find at 20 000 published records was not measured in
  this run: the production worker took 545 ms a record to publish the 1 000, and at 20 000 the run was stopped by
  hand during the publication, when its log stood at 2 500 of the worker's rounds (a round is one record's job).
  The second measurement, below, has it.
- A context the index cannot filter is what makes a find slow: seven pages where one would do, for each search text.

**Measured again** on 2026-12-05 (commit `cff132175`), up to 20 000 published items: the same items, bounds and
probe, a chunk's vector a random unit vector of 768 dimensions that is a function of its text. The store was
published not by the worker but by the index's own calls (`claim`, `accept`, `publish`) for many jobs in one unit of
the store: a median of 219 ms a record (172 to 297 ms over 19 batches of 1 000, and 417 ms in one during which the
run logged a load of 173), where the worker took 556 ms on this commit. At 1 000 items a store so published answered
this query set as the worker-published one did, by what the probe prints: the same numbers of rows, the same `total`,
`more` and rows by meaning, the same statement counts, and answers 2 bytes a call apart in size; which rows came was
not compared. The 1 000 are a run of their own (load 29 to 42); the 5 000 and the 20 000 are one store, written,
projected and published 1 000 items at a time and asked at 5 000 (load 47 to 68) and at 20 000 (load 40 to 62); the
load beside each query is in the raw output named below. At the port, a page of 20 records: the median and 90th
percentile of 20 calls in milliseconds (of 5 where noted) after one call of each query that is not counted, the
statements of a call and its pages of the index, and the median and 90th percentile of one page's statement at the
client:

| | 1 000 items: ms | Statements, pages | A page: ms | 5 000 items: ms | Statements, pages | A page: ms | 20 000 items: ms | Statements, pages | A page: ms |
|---|---|---|---|---|---|---|---|---|---|
| `search`: `tag:t7 AND status:actual` by `modified-at` | 64.6 (73.9) | 3 |  | 149 (196) | 3 |  | 547 (600) | 7 |  |
| `search`: `word123` by `modified-at` | 88.0 (99.2) | 4 |  | 258 (329) | 4 |  | 947 (1 109) | 8 |  |
| `find`: `tag:t7 AND status:actual` | 56.0 (61.9) | 3 |  | 135 (177) | 3 |  | 541 (637) | 7 |  |
| `find`: `mode:lexical word123` | 84.0 (91.5) | 4 |  | 270 (380) | 4 |  | 934 (1 026) | 8 |  |
| `find`: `mode:lexical word123`, with evidence | 92.0 (106) | 4 |  | 270 (366) | 4 |  | 1 040 (1 256) | 8 |  |
| `find`: `mode:semantic word123`, with evidence | 208 (336) | 4, 1 | 146 (224) | 371 (471) | 4, 1 | 216 (302) | 1 295 (1 447) | 8, 1 | 681 (764) |
| `find`: `word123` (hybrid) | 204 (267) | 5, 1 | 123 (152) | 502 (567) | 5, 1 | 231 (262) | 1 643 (1 790) | 9, 1 | 671 (715) |
| `find`: `word123`, with evidence | 202 (247) | 5, 1 | 117 (148) | 521 (567) | 5, 1 | 226 (270) | 1 631 (1 797) | 9, 1 | 669 (736) |
| `find`: `word123`, with evidence, 100 records | 204 (340) | 5, 1 | 124 (218) | 525 (732) | 5, 1 | 241 (325) | 1 647 (1 854) | 9, 1 | 659 (749) |
| `find`: `word123 type:fact`, with evidence | 195 (204) | 5, 1 | 109 (119) | 451 (512) | 5, 1 | 178 (200) | 1 452 (1 647) | 9, 1 | 424 (507) |
| `find`: `word123 tag:t7`, with evidence | 870 (951) | 11, 7 | 112 (124) | 2 867 (3 460) | 14, 10 | 244 (308) | 7 658 (8 448), 5 calls | 18, 10 | 654 (790) |
| `find`: `word123 OR word200`, with evidence | 320 (364) | 6, 2 | 114 (127) | 833 (1 166) | 6, 2 | 226 (310) | 2 549 (2 871) | 10, 2 | 642 (738) |
| `find`: `tag:t7 (` eight words joined by `OR` `)`, with evidence | 6 998 (7 939), 5 calls | 60, 56 | 116 (145) | 18 693 (20 777), 5 calls | 84, 80 | 221 (269) | 55 006 (56 709), 5 calls | 88, 80 | 652 (752) |

The table's statement counts are of that commit's engine, which sent no statement of its own after one of the index:
on this engine a call sends one statement more for each page of the index it reads, as case X2 counts.

- **Every call reads every current item**, so a find that reads no page grows with the store as `search` does: 56,
  135 and 541 ms for attribute terms and 84, 270 and 934 ms for a word. At 20 000 items the items come in three
  pages (7 or 8 statements where 3 or 4 did) and the answers of a call are 24 MB.
- **A page of the index grows with the index's rows.** In the finds of one page its statement read, as the average
  of a scenario's calls, about 14 670 rows and 20 MB at 5 000 published chunks, about 77 950 rows and 99 MB at
  25 000, and about 261 900 rows and 379 MB at 100 000: 3.8 to 4.0 kB a published chunk (the index on ClickHouse
  has no approximate scan). Where a find read ten pages for a search text, the average of its pages was lower:
  73 040 rows and 98 MB at 25 000 chunks, 235 003 rows and 370 MB at 100 000 (`word123 tag:t7`). A page took 109 to
  146 ms, 178 to 244 ms and 424 to 681 ms (the medians of the rows above; the server's own time is within 2 ms of
  the client's).
- **A context the index cannot filter.** The one measured, `tag:t7`, read seven pages for a search text at 1 000
  items, where the ranking ends at its 667 records, and ten at 5 000 and at 20 000: 0.87, 2.9 and 7.7 s for one
  search text, and 7.0, 18.7 and 55.0 s for eight. At 20 000 items each of the five finds of eight texts read 80
  pages, the most a find reads, and took 52.9 to 56.7 s from call to answer at a load of 40 to 49, where a read
  later than 60 s after the unit's opening read fails ("Limits" below). How old the snapshot was at a find's last
  read was not measured. None failed in this run. On PostgreSQL the same find read its 80 pages in 55.9 s (the
  median of five calls) at that commit; what it takes there since unit RC1 is in "The unified search on PostgreSQL",
  "Measured again after two corrections".
- **The start-up projection** of each 1 000 items written took 24 to 71 s (median 34 s; 729 s for the 20 000), and
  the publication of the 20 000 took 77 minutes.

The same items and query set on PostgreSQL: the second table of "The unified search on PostgreSQL" above. Not
measured: 20 000 items with vectors of four dimensions (one store of that size was taken, at the deployed
dimension); a store published by the production worker beyond 1 000 items; a store above 20 000 items; the deployed
service, from which nothing was read.

Raw output with the load beside each query, and the probe (not part of the suites):
`.local/search-followups-20261205/evidence/S7/` of the main checkout (`tables.md`, `ch/`), outside git.

**Limits.**

- **The snapshot's 60 s** ("Where it differs from PostgreSQL"). It is no deadline of a find from its beginning to
  its end. Each read of the unit checks, on the server's clock and when its statement runs, that the snapshot the
  unit opened at is no older than that; a read that meets an expired snapshot fails `unit-too-long`, which the routes
  answer `503 unavailable`. So a find that still reads 60 s after its opening read fails, and fails again while it is
  that slow; one whose last statement passed the check just before the expiry ends after it, by as long as that
  statement runs and the process then takes to answer. The find of eight search texts above took 7.9 s in all for
  its 56 pages at 1 000 published items. At 20 000 its 80 pages took 52.9 to 56.7 s from call to answer in five
  calls (the second measurement); the snapshot's age at their last reads, which is what this bound is on, was not
  measured.
- **A page of a nearest set is one answer of the engine**, at most 64 MiB. It carries the text of each hit's chunk,
  a control character as six bytes, and beside it the hit's id, its provenance, its scores and the framing of its
  row. Measured for 100 records whose nearest chunk is control characters alone, short ids and pointers, the median
  of 5 finds:
  - chunks of 8 192 bytes (the modules' default `maxChunkBytes`): the page is 4.95 MB, by the difference between
    the answers of the semantic and of the lexical find of the same records, and the find took 387 ms;
  - the longest description a document may have, 65 536 characters, under the largest `maxChunkBytes` a policy
    admits (262 144): the page is 39.4 MB and the find took 1.7 s;
  - an approved field of 115 000 such characters under `maxChunkBytes` 131 072: the text alone is 69 MB, and the
    semantic find failed `store-unavailable`, where the lexical find of the same records was answered.

  While the policy approves no field (`approvedFieldPrefixes` is empty) no embedded string is longer than a
  description, so the second example has the heaviest text a page of such a policy can carry, taking six bytes for a
  control character as the most the server writes for one unit of text (not checked for every character). Where it
  approves fields a chunk can be as long as `maxChunkBytes`, and the text of 100 chunks of control characters alone
  fills the answer at 111 848 bytes a chunk (64 MiB over 100 hits of six bytes a byte). That is the ceiling of the
  text, not a safe setting: the ids, the provenance (the pointer of an approved field can be long whatever the chunk's
  size), the scores and the framing come on top, and how much they take was not measured. While the page is unchanged,
  every semantic and hybrid find that reaches a page beyond the bound is answered `503 unavailable`. Not bounded here:
  the page is the index adapter's, and `retrieve` meets the same bound at a page of its own size.
- **Heap.** A find holds what a search holds ("Heap" above: every current item, decoded) and, until it has answered,
  the hits of its nearest sets with their chunks' text, 100 for a search text, beside the page being decoded.
  It is a unit that only reads, one of the eight an engine with production's bounds runs at once.
- **A hit without its item** (a published source whose key no current item has, or whose revision is above the
  item's) fails the find `unavailable`, as on the other stores; an index without a profile refuses a semantic or
  hybrid find as not configured.

Raw output and the probe (not part of the suites): `.local/search-unification-20261204/evidence/H1c/` of the main
checkout, outside git.

### Measured through the routes

The same run, the routes in process (`Http` over `ServerUnderTest`), a configured API token, the index lexical-only,
a store of 1 000 items written through the routes. Median, 90th percentile in brackets, milliseconds; the statements
of a ClickHouse unit were counted on the engine's wire.

The table's times and its counts are of before the engine checked the floor of collection in every read and
recorded a stage floor (`shared/clickhouse-runtime/README.md`, "Every read checks the floor", "The stage floor").
Since then the engine sends a statement of its own, which reads the recorded floor, after a statement over
declared tables and after a read of staged rows (a read of a key or of a range of keys carries the check in
itself), and a unit that records a stage whose age passes reads the engine's own row. The two routes whose
units do either
send more than the table says; **counted on the engine's wire** through the routes on this engine (one request of
each, a store of fifteen items, the index lexical-only): `put` is **12** statements (the opening read, the
recorded write, the item, the index's source, the owners' preferences and the floor's statement after them, the
chunks' `INSERT`, the engine's row, the index's job, the identity, the block, its read-back), and `retrieve` of
ten hits is **34** in two units (3 in the first: the opening read, the query, the floor's; 31 in the second: the
opening read and for each hit the source, the owners' preferences and the floor's). The other rows are as they
were. The times were not measured again: they are of the counts in the table, and the engine's README has what
the added statements cost where they were measured.

| Request | PostgreSQL | ClickHouse | Statements on ClickHouse |
|---|---|---|---|
| `put`: an item commit with its projection (1 000 of them) | 6.6 (9.1) | 84 (97) | 10: the opening read, the recorded write, the item, the index's source, the owners' preferences, the chunks' `INSERT`, the index's job, the identity, the block, its read-back |
| `get`: the current revision of an item | 1.5 (1.7) | 13.8 (15.1) | 2: the opening read, the item |
| `history` of an item of one revision | 1.5 (1.7) | 15.1 (20.4) | 2: the opening read, the revisions |
| `search`: `tag:t7 AND status:actual` by `modified-at` | 2.3 (2.9) | 64 (69) | 3: the opening read, and for the one page the weights and the items |
| `search`: `word123 AND field["/estimate"] >= 40` by `title` | 14.6 (15.1) | 73 (76) | 4: and the preference of the one account the items name |
| `complete`: `tag:t` | 2.2 (2.6) | 52 (57) | as the first search |
| `values`: `tags` | 2.6 (2.8) | 48 (51) | as the first search |
| `retrieve`: a lexical query of the index, 10 hits | 11.7 (14.1) | 333 (373) | 23 in two units: the query, and for each hit the source and the owners' preferences |

- A statement costs 5 to 7 ms here whatever it returns (the engine's and the adapters' READMEs measured the same), so
  a unit that only reads costs its statements. An item commit is seven reads and three statements that write or
  confirm: the chunks' `INSERT` and the block, both synced, and the block's read-back (nine reads since the
  engine reads the floor after the statement over the owners' preferences, and its own row where the unit records
  the chunks' stage: 12 statements, counted).
- A query of the index pays for its hits one by one: `HaystackRetrieval.search` asks the index whether each hit may be
  delivered (`visible`), and the ClickHouse index answers each from a point read and a statement over the owners'
  preferences, about 27 ms a hit: 21 of the 23 statements of a page of 10 hits. Asking the preferences of a set of
  owners once in a unit that only reads would leave 12; one statement for the hits of a page, fewer. Not built: it is
  the index adapter's. (With the engine's read of the floor after each statement over declared tables these are 31
  of the 34 statements, and asking the preferences once would leave two more than the 12, the floor's after the
  query and after that one statement.)
- A page of items asks the server for two ranges of keys, and the server reads on from the key in each part of the
  table and stops when it has the rows, but in whole granules of 8 192 rows, bodies included (the table is the
  engine's, and every read of it goes so: a point read too). Measured for a batch of 32 at the start of the store,
  both statements together: 8.5 MB read at 2 000 items, 21 MB at 8 000, 53 MB at 32 000, 79 MB at 100 000 and 69 MB
  at 400 000, with 72 MB of the server's memory at the most and 30 to 43 ms of its time. So a page is bounded from
  about 100 000 items on, and below that reads what the store holds. (The one statement over a table of all items
  that this storage first had read 124 MB at 100 000 items and 426 MB at 400 000, and took 286 MB and 1 053 MB of
  memory there.) A point read of one item reads 8 MB at 100 000 items; in a table made for a probe with granules of
  256 rows it read 0.1 MB at 32 000 items, and the batch 13 MB in place of 53 MB. Not changed here: the granule is
  the engine's table setting.
- Start-up is no row of this table any more: it read the index three times for each item (23 ms an item in this
  run) and now asks for a page of items at once ("The projection at a start" has the statements and the figures).

Raw output and the probes (not part of the suites): `.local/storage-ports/evidence/haystack-clickhouse/` of the main
checkout (`followup-measure-1000-20000.txt` and the other `followup-*` files for the numbers above; the files without
that prefix are of the first measurement, before a page was two ranges), outside git.

### The native executable

The static executable (`nix build .#haystack.nativeArtifact`, `nix/pkg/services/native.nix`) holds this storage
without a flag or reachability metadata of its own: the engine and the two adapters reach the server through the
JDK's HTTP client, and nothing of them is found by reflection or read as a resource. The check
`haystack-clickhouse-native` runs the transport suite against it on ClickHouse ("Tests"): the 46 cases of the
PostgreSQL lane, none changed. What `ClickHouseMainTest` holds of a child JVM was observed of the executable by hand
(probes, not suites), with the same lines and exit codes: `migrate` and a second `migrate`; requests answered `503`
while the ClickHouse server is killed, and served again once it is back, the first write after one more `503`; a
start with the server away ending at `startWaitMs` with the wait's line and the failure line; a database and a user
the server does not know ending a start at once (`clickhouse-81`, `clickhouse-516`); a broken chain ending the
serving process with `stage=serve code=store-fault` and exit 1; SIGTERM, exit 0.

`https` to the server is no lane of a suite. One probe of it: before a TLS listener with a certificate made for the
run, the executable's own trust refuses the certificate, and a start ends as for a server that is away
(`code=clickhouse-unreachable` at `startWaitMs`, nothing sent); with `-Djavax.net.ssl.trustStore=FILE`,
`-Djavax.net.ssl.trustStorePassword=…` and `-Djavax.net.ssl.trustStoreType=PKCS12` as its first arguments, `migrate`
succeeds through the listener. Whether the trust the image was built with holds the public roots was not tested.

Measured on 2026-12-01 on the host of the figures above (1-minute load average 24 to 66): the native executable of
`2f088dcb` through HTTP on loopback, one request at a time unless said, the items of the measurements above (about
940 bytes, one revision each), the transport fixture's configuration (every string leaf approved, no embedding), the
suites' owned ClickHouse server and a PostgreSQL 18 cluster made by `initdb`. Milliseconds are the median with the
90th percentile in brackets, of 20 requests or of the writes named; memory is the process's resident set
(`VmRSS`), with its peak (`VmHWM`) in brackets.

| | PostgreSQL | ClickHouse |
|---|---|---|
| `migrate`: an empty database; again; at 200 items; at 3 000 | 129; 114; 122; 124 ms | 165; 138; 120; 128 ms |
| `serve` until ready: an empty store | 0.17 s | 0.32 s |
| `serve` until ready: 200 items | 0.86 s | 4.6 s; 0.4 to 0.6 s since "The projection at a start" |
| `serve` until ready: 3 000 items | 11.4 s | 71.9 s; 1.5 to 1.8 s since then |
| `put`, the first 100 | 6.9 (8.7) | 98 (118) |
| 2 800 `put`s, eight at a time | 6.4 s | 285 s, 9.8 a second |
| `get` at 3 000 items | 1.5 (2.0) | 17 (21) |
| `search`: `tag:t7 AND status:actual` by `modified-at` | 3.4 (5.9) | 189 (255) |
| `search`: `word123 AND field["/estimate"] >= 40` by `title` | 70 (120) | 296 (353) |
| `complete`: `tag:t`; `values`: `tags` | 3.2 (5.6); 6.1 (9.4) | 204 (244); 189 (205) |
| `retrieve`: a lexical query, 10 hits | 35 (43) | 414 (533) |
| that second search, eight at once | 120 (186) | 717 (1 112) |
| Memory: ready on an empty store | 46 MB | 46 MB |
| at 3 000 items, after the writes | 77 MB (79) | 64 MB (73) |
| after the requests above, one at a time | 77 MB (79) | 58 to 84 MB (90) |
| after eight searches at once, and 5 s later | 77 MB (79) | 439 MB (470) |
| after a start at 3 000 items; then five searches | 69 MB; 73 MB | 77 MB; 86 MB (102). Since "The projection at a start": 84 to 92 MB after a start |
| The transport suite, 19 server processes: the largest peak, the median peak | 93, 84 MB | 93, 85 MB |
| The transport suite: the run; its cases but the two heartbeats' (61 s), added up | 63.0 s; 37 s | 63.0 s; 54 s |

- **A start** cost 24 ms for each item on ClickHouse in this run and 3.8 ms on PostgreSQL. Since "The projection at
  a start" (the executable of `this change`, measured again) it takes 1.5 to 1.8 s at 3 000 items whose projection
  the index holds, and 33 to 38 ms for each item it has to project: after an import, or under a corpus policy
  of another name. `migrate` itself does not grow with the store. Whatever waits for `haystack: ready` has to allow
  for a start that projects: the transport fixture waits 15 s, which a ClickHouse store with about 450 items
  to project would pass (the suite's stores hold a few items, and none of its restarts is of a store with items),
  and a supervisor with a start timeout meets the same at its bound.
- **Memory follows the searches that run at once**, as "Heap" above says of the JVM. The executable has the serial
  collector and, without a bound, a heap of up to 80 % of the memory it sees (`-XX:MaximumHeapSizePercent`, of the
  machine or of its control group; 1.5 TB here); what the heap took stays resident. One search at a time left the
  process below 100 MB at 3 000 items; eight at once, the engine's readers, left 439 MB. The executable takes the
  bound as its first argument: with `haystack-server -Xmx256m serve CONFIG.json` the same run answered every
  request and ended at 179 MB (peak 240 MB), the eight searches at once at 1 190 (1 298) ms. The sizing rule of
  "Heap" stands, and the modules give the bound with `maxHeapMb` ("From the Nix modules"; null by default: no
  bound). A bound above 32 GB is refused by the executable before it reads a command (`Error: The specified maximum
  heap size (32769m) must not be larger than the largest possible heap address space (32g)`, exit 1: the image is
  built with compressed references), and a text that is no size likewise (`Invalid option`).
- **Under a bound, at 3 000 items** (measured on 2026-12-02 for the modules' option: the executable of `2eb60af6`,
  3 000 items of 940 bytes with one revision and one recorded write each, a 1-minute load average of 30 to 168; the
  peak of a run is the process's `ru_maxrss`, a serving process's resident set is `VmRSS` with `VmHWM` in brackets;
  each bound once, 96 MB twice):

  | `-Xmx` | `migrate-store`: the run, its peak | The first `serve` on the migrated store until ready, its resident set | The next `serve`; after sixteen searches, eight at once |
  |---|---|---|---|
  | none | 153 s, 95 MB | 113 s, 78 MB | 1.9 s; every search answered, 222 MB (peak 304) |
  | 512 MB | 150 s, 93 MB | 109 s, 72 MB | 1.8 s; answered, 199 MB (265) |
  | 256 MB | 159 s, 90 MB | 122 s, 73 MB | 2.2 s; answered, 165 MB (197) |
  | 128 MB | 139 s, 80 MB | 77 s, 63 MB | 1.5 s; answered, 102 MB (153) |
  | 96 MB | 139 s, 81 MB; 163 s, 82 MB | 86 s, 56 MB; 108 s, 58 MB | 1.6 s, and the process had ended after the searches (its status and last lines not kept); 2.1 s, answered, 72 MB (124) |
  | 64 MB | 171 s, 72 MB | 101 s, 56 MB | 1.9 s; no search answered: the process ended, exit 1 |
  | 48 MB | 149 s, 72 MB | 80 s, 42 MB | 1.9 s; the same |
  | 32 MB | 133 s, 55 MB | 82 s, 47 MB | 2.1 s; the same |

  A heap that is too small ends the serving process: `java.lang.OutOfMemoryError: Garbage-collected heap size
  exceeded. Consider increasing the maximum Java heap size, for example with '-Xmx'.` on standard error and exit
  status 1, with the requests under way unanswered; the modules' units start the server again (`Restart=on-failure`).
  The rule of "Heap" asks 90 MB for eight searches at once on this store beside what the server needs otherwise:
  128 MB carried them, 96 MB once did and once did not, 64 MB and less did not. A server on PostgreSQL with the
  same items was ready under `-Xmx32m` and under `-Xmx16m` (18 s and 15 s, 45 and 42 MB resident; searches were
  not sent).

  So the migration needs less heap than a server of the same store: it holds the current items of both stores once
  while it compares their answers, and a piece of at most 256 records and 8 MiB while it copies, where a server holds
  them once for each search that runs. The run ended under every bound, down to 32 MB, its resident set never above
  95 MB, and so did the first start after it; a bound that carries the server carries the run. Raw output and the probe:
  `.local/storage-ports/evidence/haystack-migrate-store-modules/measure/` of the main checkout, outside git.
- **The suite takes as long on both stores**: its floor is the case that watches two real 30-second heartbeats.
  The other 41 cases take half as long again on ClickHouse.

Raw output and the probes (not part of the suites): `.local/storage-ports/evidence/haystack-clickhouse-native/` of
the main checkout (`measure-*.log`, `suite-rss-*.json`, `probe-main-native.txt`, `probe-store-fault-native.txt`,
`probe-https-native.txt`), outside git.

### Migrating a PostgreSQL store to ClickHouse

`haystack-server migrate-store CONFIG.json` carries everything primary of the PostgreSQL store of the section
`database` into the ClickHouse database of the section `clickhouse`, which must hold nothing (owner decision Q269).
It is offline: the server is stopped for the run. It reads PostgreSQL in one transaction that only reads and takes
no lock a server would wait for, and it writes one thing there, after its verification: the row of the schema's
ledger that retires the store, so that no server starts on PostgreSQL once the ClickHouse store is the one that is
served (owner decision Q316, which changes that sentence of Q269; "The source is retired" below). The file is a
server's configuration with both sections; `storage` may say either store, the command reads both sections whatever
it selects, and `check-config` judges the file as for a server. The way back is a command, `revert-store` ("Going
back"); it carries nothing.

| | |
|---|---|
| **Carried exactly** | Every revision of every item: its text byte for byte, the item's creation, the revision's time, author and token id, and which revision is current. The ledger of recorded writes: the identity (user, token, request id), the operation's digest, the outcome (accepted with its revision, or the final refusal with its code, message and revision found) and its time, so a request retried across the cut-over answers its recorded outcome. The account rows: the fingerprints of the declared directory (tombstones of removed users among them), browser sessions and issued tokens (revoked ones too: users stay signed in, agents' tokens stay valid, a revoked token stays revoked), imperative accounts with their password hashes, sealed TOTP secrets, last steps and failure counters with the time of the last failure (a lock lasts as long as it would have; the secrets open with the same key file), pending invitations and resets, the indexing preferences of Haystack's accounts with their epochs, and the identities of provider sign-in (an account that a provider sign-in made is found by its identity on the target as on the source). The activity project |
| **Rebuilt, not copied** | What a commit derives: each item's weight row, the identities the items name. PostgreSQL's derived tables (`item_links`, `item_search`, `item_tag_values`) have no counterpart on ClickHouse, whose search reads the documents. The retrieval index: the first start on ClickHouse projects every current item (`initializeProjection`), and the worker embeds again; until an item is published, semantic search counts it as `pending` |
| **Not carried** | Index jobs, leases and attempt counters, publications and vectors, and the record of the embedding manifests the index was built with (the first start on ClickHouse makes its first adoption: "The embedding identity"); the rate-limit windows and sign-in gates (they live in the process); the notes of the old contract cut-over (`haystack_contract_cutovers`); the indexing preferences of other services in the same table |

On either target (ClickHouse or MongoDB), the first successful `serve` installs the lexical rule
(`pony_retrieval_lex_rules`) when it rebuilds the index. `pony_retrieval_enabled_accounts`,
`pony_retrieval_memberships`, `pony_retrieval_source_admission` and `pony_retrieval_extra_attributes` contain no
Haystack data: it uses the authenticated audience and indexing preferences, with one value per projected attribute key.
Haystack does not write staged-version rows. The command checks the retrieval tables and views when the source has
an index; a source laid out only by `migrate` need not have either yet. The join views reject writes, but updatable
views are not write guards: as with their base tables, retirement relies on the startup check and stopping writers
before cut-over.

**Before.**

1. The PostgreSQL source needs a complete service ledger from this build or its pre-fence predecessor, and current
   account tables. `migrate-store` does not upgrade the source: retrieval can be uninstalled or complete at the
   checksummed backlog, Manifest ANN, or registered Direct ANN history. If the
   store ever held Node-era data, run `haystack/scripts/check-legacy-free.sql` too: a text outside the current
   write envelope is refused by the command, as the server answers it `unavailable`.
2. Create the ClickHouse database and leave it empty. Do not run `migrate` or `serve` with `"storage": "clickhouse"`
   on it: a store a server laid out is not empty.
3. Give the configuration both sections (`database` as it is, `clickhouse` as "Selecting it" says) and keep every
   other key: the credential files, `auth.accounts.keyFile` (the sealed TOTP secrets open with that key only) and
   `auth.activityProjectId` (another project is refused). `haystack-server check-config CONFIG.json`.
4. Stop every writer, including workers, and keep them stopped until the configuration says `"storage": "clickhouse"`.
   For a PostgreSQL serving upgrade, drain and stop every earlier process before the first fenced start. From then on
   never start an earlier binary on that store. Roll back with a consistent pre-upgrade restore, accounting for writes
   made since the backup; never remove a migration row.

**The run.** `haystack-server migrate-store CONFIG.json` prints one line for each step to standard error and exits 0:

```
haystack migrate-store source revisions=359 writes=206 fingerprints=3 sessions=4 tokens=2 imperative-users=0 enrollments=0 preferences=1 identities=0
haystack migrate-store target begun                                   (or: target resumed after piece=N)
haystack migrate-store copy kind=revisions piece=1 records=256        (one line for each piece: revisions, writes, accounts)
haystack migrate-store verify content revisions=359 writes=206 …
haystack migrate-store verify answers items=250 revisions=359
haystack migrate-store verify source unchanged
haystack migrate-store retire source
haystack migrate-store complete pieces=11
```

| Stage | What it does | Ends the run with (one line `haystack failure stage=… code=… error=… message="…"`, exit 1) |
|---|---|---|
| `config` | the file, as for a server; both sections | `code=config` |
| `database-wait`, `database` | waits for PostgreSQL, then for ClickHouse, as a start waits (`startWaitMs` of each section), and opens the pool (connections on use) and the engine | the codes of a start on each store |
| `source` | opens the export: one `REPEATABLE READ, READ ONLY` transaction, which stays open until the last piece is copied. Checks the layout (the complete pre-fence or fenced service ledger with only its applicable retirement row; current account tables; a supported retrieval inventory) and the activity project. Reads everything once and counts and digests it by kind: the *content* of the run | `source-not-current` (run `migrate` with this binary first); `config` `activity namespace mismatch`; `source-retired` (the store was retired by a migration to another store than the file names, or holds other content than was carried: the line names that store; nothing is written anywhere); `source-unreadable` (a text outside the write envelope, a recorded outcome that is none); `source-inconsistent` (an item's revisions are not 1 to its current one, a revision without its item, an item without revisions, an item's row that is not its current revision's); `jdbc-<SQLSTATE>` |
| `target` | asks the target in which state it is. Empty: its first unit records where the records come from (the source's cluster, database and first migration, and the content) and makes it a store in the middle of a migration. In the middle of a migration of this source with this content: goes on after the last piece it holds | `target-not-empty` (rows of another origin, a layout row of `migrate` among them: empty the database); `target-other-source` (an unfinished migration of another store, or the source changed since it began: empty the database); `target-complete` (a completed migration: nothing is done); `target-retired` (`revert-store` left it: "Going back"); `target-other-build` (its migration is under another build's layout), in three lines that each say what to do: with a retired source, "…finish the migration with the build that began it, or go back with revert-store" ("With which build"); for an earlier build's run that ended before `retire`, "…an unfinished migration under the layout of an earlier build of this server, and the source is not retired: this binary does not go on with it; empty the target store and run the command again, or finish the migration with the build that began it"; for a target under a later build's layout and a source that is not retired, "…laid out by a later build of this server, and the source is not retired: this binary cannot tell whether that build's migration ended; use the build that laid the target out, and empty the target store only if that build's run is known not to have completed" (`revert-store` has nothing to go back from there); the engine's codes |
| `copy` | piece by piece: at most 256 records and 8 MiB of texts, each one unit of the engine (one block) with the progress in it | the engine's codes (`store-unavailable`, `conflict-with-writer` beside another writer, …); `duplicate-record`, `revisions-out-of-order`, `invalid-record` if the target's own rules refuse a piece |
| `verify` | reads the target back through its own readers, at one state of it, and compares its content with the source's, kind by kind; compares what `items` answers on both stores (all current items, each item's history and every revision, the four value sets); exports the source once more, outside the first transaction, and compares its content | `target-changed` (another writer committed to the target while it was read back: nothing was compared); `verification-failed`; `source-changed` |
| `retire` | the one write to PostgreSQL: one row of `schema_migrations`, in a transaction of its own under the schema lock a start takes. From here on no server starts on PostgreSQL | `jdbc-<SQLSTATE>`; `source-retired` or `source-not-current` if the ledger was changed during the run |
| `complete` | the target's last unit: the layout's number and the import's row say that it ended. From here on a server starts on ClickHouse | the engine's codes |

A signal (SIGTERM, SIGINT) is told at once, `haystack migrate-store stopping after the unit in progress`, and ends
the run before its next unit: `haystack failure stage=copy code=interrupted error=StoreMigrationRefused
message="interrupted: run the command again to go on"` (the stage is the one the run was in), exit 1. The next run
goes on from the target.

**The target's marker.** From the first unit to the last the store's layout row holds `4/importing` and its row
`import` the source and the progress ("What it owns"). `migrate` and `serve` of this binary end at once:
`haystack failure stage=migrate code=config error=Fault message="the store is in the middle of a migration: run
migrate-store again to finish it, or empty the store"`, exit 1; `initializeProjection` refuses the same way, in the
unit of its first page and before it reads an item ("The projection at a start"); a binary that does not know
imports ends `unknown database migration`. The last unit writes the layout's number and marks the
row `import` complete in one block, after the verification and after the source is retired: a run that failed its
verification leaves the marker. The completed row stays as the record of where the store came from; a second run on
it ends `target-complete`.

**The source is retired.** After a completed run nothing but the configuration would say that PostgreSQL was left: a
start with the old file, or of the previous system generation, would serve PostgreSQL again, and what it wrote
would be in neither store's history of the other. So the run's last step but one writes one row into PostgreSQL's
ledger of schema migrations, `schema_migrations`:

```
version     migrated-to=http://clickhouse.example:8123/haystack content=<SHA-256 of the carried content, by kind>
applied_at  the time of the retirement
```

The name is the scheme, the host and the port of `clickhouse.url` and `clickhouse.database`, nothing else of the
section: no user, no file (a URL with a user, a query or a path is no valid section; a name beyond 400 characters is
refused as `code=config` before either store is reached). Every build of this server reads that ledger first in a
start, under the schema lock, and refuses a row that is none of its own migrations, before it changes anything; no
migration can be named as this row is (a migration is `NNNN-words`), and the comparison is by name, so a later build
with more migrations refuses it too. What an operator sees:

| Command on the retired PostgreSQL store | What it does |
|---|---|
| `serve`, `migrate`, this build | `haystack failure stage=migrate code=config error=Fault message="the store was migrated to http://clickhouse.example:8123/haystack at 2026-12-02T15:04:05Z and retired: start the server on that store, or go back with revert-store"`, exit 1. Nothing was changed: the start's transaction holds the schema lock and two reads, and for this line one read more of the row's time |
| `serve`, `migrate`, an earlier build | `haystack failure stage=migrate code=config error=Fault message="unknown database migration"`, exit 1, and nothing more: the stage, the code and the exit are the same, the reason is not told (read in the history: the comparison is in the first Scala server of 2026-11-03 and in every one since; the first of them printed `haystack: startup or runtime failure` alone) |
| `check-config` | exit 0: it judges the file and reaches no store, retired or not |
| `migrate-store` with the same file | goes on: a run that died after `retire` is completed, and after a completed one the answer is `target-complete`. With another `clickhouse` section, or when the store holds other content than was carried: `haystack failure stage=source code=source-retired error=StoreMigrationRefused message="the source was retired by a migration to http://clickhouse.example:8123/haystack, which is not the configured target with what the source holds: nothing was done; give the command that store, or go back with revert-store first"`, exit 1 |

The order of the last steps is the verification, the row, the target's last unit: at no instant do both stores take
a server. A run that ends between the row and the last unit (a signal, a failure of ClickHouse) leaves both
refused, PostgreSQL with the line above and ClickHouse as a store in the middle of a migration; run the command
again, which copies nothing, verifies again and completes. What the row does not stop: a server that still runs on
PostgreSQL (the ledger is read by a start alone: stop the server, step 4 of "Before"); a database restored from a
backup taken before the run, which has no such row; and the Node server that the Scala one replaced on 2026-11-03,
which read no row it did not write.

**With which build.** This tool can finish a transfer of an otherwise supported pre-fence or fenced source. A source
retired under an older unsupported service or account layout cannot resume with this tool; it can still be taken back
as described below. An incompatible target layout still requires the build that began the transfer. Each line below
names what works with this binary, or the build to use. "Completed" is a run that ended; "killed" one that ended between `retire` and
`complete`, so that neither store starts. Every line is `haystack failure stage=… code=…`, exit 1, and changes
nothing, unless it says "goes back".

| This build, compared with the one that ran `migrate-store` | State | `migrate` (and `serve`) on PostgreSQL | `migrate-store` | `revert-store` |
|---|---|---|---|---|
| later than the source's supported PostgreSQL service or account layouts | completed | `stage=migrate code=config`, "the store was migrated to … and retired: start the server on that store, or go back with revert-store" | `stage=target code=target-complete`, "the target holds a completed migration: nothing was done" | goes back; `migrate` then brings PostgreSQL's layout up |
| | killed | the same line (the target's own start then says that it is in the middle of a migration) | `stage=source code=source-retired`, "the source is retired, and laid out by an earlier build of this server: this binary does not go on from it: finish the migration with the build that began it, or go back with revert-store" | goes back, as above |
| later by the ClickHouse layout number alone | completed | the same line | `target-complete` | goes back: the target is left by this build's mark (`4/retired`) |
| | killed | the same line; the ClickHouse store's own start prints `unknown database migration` for this build (its layout row is the earlier build's, `2/importing`): `revert-store`, or the build that began the run, is the way | `stage=target code=target-other-build`, "the target holds a migration under the layout of another build of this server: this binary does not go on with it; finish the migration with the build that began it, or go back with revert-store", before any copy | goes back, as above |
| earlier by a PostgreSQL migration | either | `stage=migrate code=config`, "the store was migrated to … at … and retired by a later build of this server than this binary: use that build or a later one" | `stage=source code=source-retired`, "the source was retired by a later build of this server than this binary: nothing was done; finish the migration or go back with that build or a later one" | the same line as `migrate-store` |
| earlier by the account tables' version | either | the line of a retired store, as in the first row: the ledger is this build's, and a start reads no further | `source-retired`, "…retired by a later build…", as above | the same line, before any effect on either store |
| earlier by the ClickHouse layout number alone | either | the line of a retired store, as in the first row | `target-other-build`, as above | `haystack revert-store source retired`, then `stage=target code=target-later-build`, "the target is laid out by a later build of this server than this binary: nothing was done; go back with that build or a later one": the target is not marked, the source stays retired |

In the row "earlier by a PostgreSQL migration" the build that retired the store is the later one, and the ledger
tells it: exactly one row of the retirement's form beside rows named as migrations (`NNNN-words`) that this binary
does not have. A row of neither form, or a second row of the
retirement's form, is of no build: `unknown database migration` at a start, `source-not-current` from the two
commands, as for a store that is not retired and holds a row this binary does not know. In the last two rows the
line of `migrate` names `revert-store`, whose own line then names the build to use.

A build takes back only what it can read, where it can tell: by PostgreSQL's ledger, by the account tables'
version and, when the target is reached, by its layout number. With `--target-unreachable` the target is not asked:
a build that is earlier by the ClickHouse layout number alone then cannot tell, and takes the source back. A
ClickHouse store that a build of any layout number left (`N/retired`) stays left for every build.

**A failed or interrupted run** leaves the target in the middle of the migration, which no server starts on, and
PostgreSQL as it was, unless the run came as far as `retire`: then PostgreSQL is retired for this target, and the
next run completes. Run the command again: it reads the source's content again and, if the target's marker names the
same store with the same content, goes on after the last piece the target holds (a piece is whole or absent). After
`target-other-source`, `verification-failed` or `source-changed`, and after the line of `target-other-build` that
says "…an unfinished migration under the layout of an earlier build…, and the source is not retired…", start over: empty the target (`DROP DATABASE`, then
`CREATE DATABASE`) and run again.

**The target must have no other writer.** The run reads the target back at one state of it, and a commit of another
engine on the database between two pieces of that read-back (a second `migrate-store` on the same target, any other
process that writes the database) ends the run `haystack failure stage=verify code=target-changed
error=StoreMigrationRefused message="the target was written while the run read it back: the migration is not
completed; stop whatever else writes the target store and run the command again"`, exit 1. Nothing was compared and
nothing is known to be wrong: the line names the target, where the source is as it was. Stop the other writer and
run the command again; the target holds every piece, so the run copies nothing, reads all of it back anew and
compares it, and ends `verification-failed` if what the other writer wrote is in what is carried. A commit at
another moment is not told by this line: one made while the target takes a piece fails that piece
`conflict-with-writer`, and one made while the answers are compared is seen only if it changes an answer
(`verification-failed`).

**The source must not change.** Everything is copied from the one snapshot the run opened, and the content counted
there is what the target must hold. A server that was not stopped keeps serving: its reads are not affected and its
writes succeed on PostgreSQL, but they are not in the snapshot. The run notices them at its end, where the source is
read once more outside the snapshot: `haystack failure stage=verify code=source-changed error=StoreMigrationRefused
message="the source was written during the run: …"`, exit 1, the marker stays, and the target has to be emptied. Any
change of what is carried is seen so (a commit, a sign-in, a token, a preference, a failed password). A write after
that last read, before the configuration is switched, is seen by nothing: the server has to be stopped. The export
takes no lock, so nothing makes a running server's writes wait or fail (holding `SHARE` locks on the carried tables
for the run would; not built). The snapshot's connection is idle in its transaction while ClickHouse takes a
piece, and a piece took up to 2.3 s in the measurement below: 1.1 to 1.3 s for 256 revisions whose items are looked
up first, 1.4 to 2.3 s for 256 recorded writes (a unit of the engine lasts 60 s at the most). So
`database.limits.idleTransactionTimeoutMs` of the file the command is given must be well above the slowest piece:
the modules' default of 30 s is sufficient. With a bound below a piece's duration PostgreSQL ends the session, the
run fails `jdbc-…`, and the next run goes on from the target.

**After.** Set `"storage": "clickhouse"` and start the server. Its first start projects every current item before
it serves, 32 items in a unit of the engine: 78 s until it was ready for the 3 000 items of the measurement below
(26 ms an item), and 3.9 s for the start after it, which finds them projected. Allow for the first one in whatever
waits for the service. A first start that is interrupted loses nothing: the units that committed stay, and the
next start reads their items and projects the rest ("The projection at a start"). Then every read and write
answers as before, sessions and tokens are valid, and a request that is sent again under its id answers its
recorded outcome. A lexical `retrieve` answers from the start; with an embedding endpoint the worker embeds every
item again, and a semantic or hybrid query counts the items not yet published as `pending`. With a reported
embedding identity that first start makes the ClickHouse store's first adoption, since the record of manifests is
not carried: it needs its embedding service to answer, and ends `stage=embedding code=model-identity-unknown`
otherwise, where a start on the PostgreSQL store would have gone on unverified with its saved manifest; with a
declared identity nothing is asked. The `database` section
may stay in the file: a server uses the selected store only.

**Going back** is a command, `haystack-server revert-store CONFIG.json`, with the same file of both sections and
the servers stopped. Before either form of `revert-store`, stop the serving collector, wait for any standalone
`collect-store` to finish, and do not start collection during revert. The read-only collection preflight is not a
lock against target retirement. The command carries nothing: what was written on ClickHouse since the cut-over is not on PostgreSQL, and
no tool carries it there (that part of Q269 stands). PostgreSQL starts again as it was when it was migrated, and the
ClickHouse store is left for good. Two steps, in this order, so that again no instant has two stores that take a
server:

```
haystack revert-store source retired           the ledger's row is there, and names the store of the section clickhouse
haystack revert-store target retired           one unit of the engine: the layout's row holds 4/retired
haystack revert-store source restored: it starts again as it was when it was migrated, nothing written to the target since is carried back, and the target is to be emptied before a new migration
```

The second line is `target retired already` after a run that ended between the two steps (both stores are refused
then, and this run completes), and `target empty` when the database holds nothing. The last step removes exactly
the row the migration wrote, under the schema lock. Afterwards: set `"storage": "postgresql"` (or remove the key)
and start the server. On the ClickHouse store `serve` and `migrate` end `haystack failure stage=migrate code=config
error=Fault message="the store was left for the store it was migrated from, postgresql/<cluster>/<database>/<first
migration>, which is served again: empty this store before a new migration"`, exit 1 (an earlier build: `unknown
database migration`), and `migrate-store` refuses it, also after a run of `revert-store` that ended between its two
steps: `haystack failure stage=target code=target-retired error=StoreMigrationRefused message="the target was left
for the store it was migrated from and takes no migration: if that store is still retired, finish going back with
revert-store; empty the target store before a new migration"`, exit 1. Before a new migration, empty it (`DROP
DATABASE`, then `CREATE DATABASE`).

| Refusal (one line, exit 1, nothing done) | When |
|---|---|
| `stage=source code=source-not-retired` | the PostgreSQL store is not retired: there is nothing to go back from (also a second run) |
| `stage=source code=source-retired`, `message="the source was retired by a migration to <name>, which is not the store of this file's section clickhouse: nothing was done; give the command the file that names that store"` | it was retired for another store than the section `clickhouse` names |
| `stage=source code=source-not-current` | its ledger holds a row of neither form, a second row of a retirement's form, or a migration this binary does not know with no retirement row |
| `stage=source code=source-retired`, "…retired by a later build…"; `stage=target code=target-later-build` | a later build retired the store ("With which build"): use that build or a later one |
| `stage=target code=target-other-source` | the ClickHouse database holds something else than the migration the source was retired for (another source's, or what a server laid out): it is not the store to leave. If the migrated store is gone, empty the database and run again |
| `stage=target code=target-unreachable`, after `haystack revert-store target not reached code=<what the wait met>` | the ClickHouse server did not accept statements within `clickhouse.startWaitMs` (away, a wrong password, a database that was dropped): the target cannot be left, so nothing is done |

Where the ClickHouse server is lost or cannot be reached, say so: `haystack-server revert-store CONFIG.json
--target-unreachable` waits for it as before and, if it is not reached, goes on without it: `haystack revert-store
target not retired: empty it before it is ever started`, then the source is restored, exit 0. That store, if it
ever comes back, still takes a server with the old file and would be served beside PostgreSQL: empty it first. A
server that is reached is left as without the option.

**Through the Nix modules.** The option `migrateStore.enable` (`smind.services.haystack` on NixOS,
`smind.hm.services.agentic.haystack` under Home Manager) adds three units that run the two commands on the
service's own configuration file, under Home Manager each under the prefix (`<prefix>-haystack-migrate-store.service`
and so on):

| Unit | Runs |
|---|---|
| `haystack-migrate-store.service` | `migrate-store CONFIG.json` |
| `haystack-revert-store.service` | `revert-store CONFIG.json` |
| `haystack-revert-store-target-unreachable.service` | `revert-store CONFIG.json --target-unreachable`: the word is given by starting this unit, and by nothing else |

The option asks for both sections (an assertion), and `storage` may select either. What follows says "the
migration's unit"; it holds for the two units of the way back as well, which are that unit with another command,
except where one of them is named.

- **What it is.** A oneshot without a bound of time, as the service's user, under the heap bound if one is set
  (`maxHeapMb`, "From the Nix modules"). On NixOS it loads what the server loads and the password of the store that
  is not selected (the units that set up and serve still load the selected store's alone); under Home Manager the
  file names both password files. It is ordered after both stores' readiness units and brings them up if they are
  down (`Wants`, not `Requires`: a restart of a store's unit starts no run, and a readiness unit whose start fails
  does not keep the run from starting: the run begins when that start has ended). It ends with the command's exit
  status, and the command's lines are in its journal (`journalctl -u haystack-migrate-store.service`).
- **The unit named for an unreachable target needs nothing of the ClickHouse side to start.** It is ordered after
  PostgreSQL's readiness unit alone and names no unit of ClickHouse: a start of it neither brings that side up nor
  waits for it, and the command's own wait for the server is the only one (`clickhouse.startWaitMs`, 120 s where
  the option is not set; a server that answers within it is left as by the plain unit). The plain unit, like the
  migration's, starts the ClickHouse store's readiness unit and through it, with the managed provider, the
  provider's server (the key's unit requires it), and waits until that start has ended, however it ends: up to
  180 s for the key's unit itself (its `TimeoutStartSec`), and before that for as long as the provider's server
  takes to come up, which has no bound of time: a start attempt of it that fails is tried again every 5 s, and the
  key's unit stays queued behind it (`nix/clickhouse/README.md`, "Lifecycle"). That wait is for nothing where the
  operator already knows that the server is gone, and bringing its unit up is not wanted there, so the unit that
  says so does neither. (Shown with stand-ins for the readiness units in the Home Manager check: the plain unit
  ran when a failing readiness unit's start had ended, and waited while that start lasted; the other ran and ended
  meanwhile and started nothing. On NixOS the unit's file is read at evaluation: it names PostgreSQL's readiness
  unit and nothing of ClickHouse but the credential.)

  Nor does it need the file of the ClickHouse password, which can well have gone with the server. On NixOS the
  three units load both stores' passwords as systemd credentials, and a credential whose file is absent keeps a unit
  from starting: the plain unit, with that file moved away, is `failed` before its question to the service manager
  and its command (in the check: the control process's exit status 243, `CREDENTIALS`; its mark, made before the
  credentials are asked for, was gone again). The unit named for an unreachable target has a default in that
  credential's place (`SetCredential=`, which systemd takes only where the file cannot be loaded), and starts. The
  default is no password: it is of two lines, which no password file may hold, so the command builds no request
  with it and takes the target at once as not reached, as it takes a password file that is absent. In the check,
  on a store that a second migration had retired, with the ClickHouse server's unit stopped and the password's
  file moved away: `haystack revert-store source retired`, `haystack revert-store target not reached
  code=credential-file`, `haystack revert-store target not retired: empty it before it is ever started`, the line
  of the restored source, exit status 0; nothing of ClickHouse was started, and PostgreSQL then served what it had
  served before that migration. Where the file is there the command waits for the server with the unit's password:
  in the check, with the server's unit stopped, it waited with the unit's mark standing, a start of the server was
  refused by its assertion, and the unit, asked for again, was the same run (it was then stopped in that wait,
  which changes nothing: the next run found the store still retired).

  So this unit is the one way to go back past a target that is away, and nothing is to be run by hand beside the
  units: a command outside them holds no mark, or a unit's own mark, which that unit's end or its own would take
  from under the other (an earlier form of this section gave such a line for the missing password; the default
  replaces it). Under Home Manager no unit loads a credential: the file names the password files, and an absent one
  is met by the command in the same way.
- **Only an operator starts it.** No target wants it and no unit names it. An activation starts neither a unit that
  never ran nor one whose last run failed, and leaves a running one as it is, also where the unit's file changes
  (NixOS: `restartIfChanged = false`, which keeps an activation from stopping and starting a running unit whose
  file changed; Home Manager: `X-SwitchMethod=keep-old`). Nothing changes `storage`, and nothing starts a run because a section or the
  option was added. For the two units of the way back: under Home Manager each ran through a switch that changed
  its file, the same process, and a switch started neither one whose last run had failed nor one whose run had
  ended; on NixOS none of the five activations that follow the migration's run started one of the three (three of
  them after the run of `haystack-revert-store.service`; before one, a unit of the three had failed), and a run
  through an activation was made for the migration's unit alone (the two others have the same
  `restartIfChanged = false`, read at evaluation).
- **Never beside the server.** The server's unit and each of the three units have a runtime directory of their own:
  `/run/haystack-serving`, and `/run/haystack-migrating`, `/run/haystack-reverting` and
  `/run/haystack-reverting-target-unreachable` (under Home Manager `$XDG_RUNTIME_DIR/<prefix>-haystack-serving` and
  so on). systemd makes a unit's directory when the unit starts and removes it when the unit has stopped, and no
  unit's end touches another's. The server's unit asserts that the three are absent, and each of the three that
  the server's is (`AssertPathExists=!…`). So a start of the migration's unit while the server runs is refused by systemd
  (`Assertion failed on job for haystack-migrate-store.service.`): the command does not run, and the server is not
  touched; and while the migration runs, a start of the server by hand or by an activation is refused the same way.
  An assertion alone leaves three cases open, and each is closed beside it:
  - *The server waits for an automatic restart* (after a failed exit: 5 s under Home Manager, 100 ms on NixOS; a
    server in a loop of out-of-memory exits is in that wait again and again). Its directory is kept over the wait
    (`RuntimeDirectoryPreserve=restart`), so the migration's unit is refused then as while the server runs. Without
    that the directory is gone in the wait, the unit is admitted, and the restart starts the server beside the run:
    systemd tests no assertion for a unit that is already `activating` (seen on systemd 262 before the correction).
  - *An automatic restart of the server.* The server's unit tests the three units' directories with a condition of
    its own as well (`ExecCondition=`), which runs at every start, automatic ones included, where an assertion does
    not: with one of them there the restart is skipped, the unit is `inactive` with the result `exec-condition`, not
    failed, and nothing tries again (in the check: for each of the three directories).
  - *A server without its directory, and both units started at once.* Before its command the migration's unit asks
    the service manager for the state of the server's unit and goes on only if that is `inactive` or `failed`
    (`migrate-store refused: haystack.service is active, …`, the unit `failed`, the command not run). That holds
    whatever directory there is (a server that step 1's activation did not restart has none: Home Manager restarts
    changed units only with `systemd.user.startServices = "sd-switch"`), and for a server that is being started in
    the same moment: the migration's own directory exists before it asks, and the server's unit is `activating`
    from the moment its start is taken up, so one of the two sees the other. Which of the two then runs is not
    said: in the check's run the migration ran and the server did not, and a server whose start was refused or
    skipped stays down until it is started.

  **The marks, and one that is left behind.** They are directories of the service manager's, under `/run`
  (Home Manager: `$XDG_RUNTIME_DIR`), and a boot clears them. A unit of the three leaves none behind, whatever
  ended it: the manager removes the directory when the unit has stopped, also after a kill (in the Home Manager
  check each of the three was killed with `SIGKILL` while its command ran: `failed` with the result `signal`, no
  mark, and the server started), and none of the three keeps its directory over a restart. So a mark of the three
  that stands while its unit is down was made by hand, or left by a service manager that was lost with its units,
  and it holds the server and the three off until it is removed by hand, with the unit's process known to be gone.
  That is as it was with one mark. On NixOS, with the option, `/run/haystack-serving`
  is a link to `private/haystack-serving` (a dynamic user's directory that is kept over restarts): a stop of the
  server removes the directory and leaves the link, which then leads nowhere, so the migration's assertion finds
  nothing, and the server's next start makes the directory under it again. The server's directory outlives its
  process in one case that is not a wait: a restart whose start does not come (in the check, a `systemctl restart`
  of the server and its migrate unit, which failed: the stop of a restart keeps the directory, and nothing removes
  it when the start is given up). The server is then down and the migration's unit is still refused by its
  assertion, with the line `Assertion failed on job for …-haystack-migrate-store.service.`; starting and stopping
  the server, or removing the directory, takes the mark away. Shown under Home Manager; what a server that systemd
  gives up after its start limit leaves on NixOS was not run, and the same two ways out apply.

  `Conflicts=` was not used: by it a start of the migration stops the server, so a start by mistake is an outage and
  a migration, and on a host that has been cut over it stops the serving server for a run that ends
  `target-complete`; and a start of the server, which every activation asks for, stops a running migration. A
  deployment without the option has none of this: its units are what they were.
- **No two of the three run together, and each has its own mark.** Each of the three asserts that the three marks
  are absent, beside the server's, and asks the service manager, in its question before the command, that the
  other two are stopped. Of two of them one is therefore always refused: the one whose start is taken up after the
  other's mark was made, by its assertion, before anything of it exists (`Assertion failed on job for …`); the one
  whose start was taken up before, by its question, which finds the other starting. The end of a unit removes its
  own mark and no other, so a third start changes nothing between two (with one mark for the three it could: two
  started together, one refused, and a third start taken up before the survivor's last test made the mark anew,
  which the late unit's end then removed under the survivor's command; `nix/lib/service-clickhouse-options.nix` has
  the argument). Its own mark a unit asserts absent too: one that stands while the unit is down is none of the
  service manager's making, and the unit does not start over it. Nothing but the four units makes or holds a mark.
  In the Home Manager check:
  - each of the three against each of the other two: one started while another runs is refused before anything of
    it runs, makes no mark, and the runner's mark stands, the runner runs on, and a start of the server is refused
    until the runner has ended;
  - two of them started in one request, in either order, and all three: at most one runs its command, one that runs
    has its mark, and no mark is left when all have ended;
  - the late start: the plain unit of the way back and the unit named for an unreachable target in one request
    while the ClickHouse store's readiness unit is being started, so that the second runs first every time; the
    plain unit, when its start is taken up and when it is asked for again, is refused by its assertion on the
    runner's mark;
  - the end of a refused unit beside a runner, which only a start taken up before the runner's mark is made can
    bring about and no script can time: the plain unit's assertions are taken away for one start (a drop-in of the
    check), it starts beside the runner, is refused by its question and ends; its own mark is gone, the runner's
    stands, the runner runs on, and the server is still refused.

  In the recorded run of the starts in one request, four of the seven requests ended with one unit running its
  command, with its mark and no other, and the other one or two refused by their questions, each having found
  another of the units starting (the runner; in the request of all three, where the plain unit ran, the unit named
  for an unreachable target found the migration's unit, which was refused in its turn); in three, every unit was
  refused so, and no mark was left. None
  was refused by its last test: a unit's mark is taken away by no other unit's end. Start them one at a time all the
  same: of starts asked for together none may run.
- A `clickhouse` section that names the managed key of another service is refused at evaluation, with or without
  the option: the key that the store section of Manure, Blabber or Chronicle names (as
  `ponygirls-database-<key>.service` or `ponygirls-clickhouse-database-<key>.service`) is that service's under both
  providers, and the command would fill a database provisioned for it, since that database is empty too.

The procedure is the operator's, and each step is a deployment or a command:

1. **Deploy the generation with both sections**: the ClickHouse database (with the managed provider, a key of
   Haystack's own: `nix/clickhouse/README.md`), the `clickhouse` options, `migrateStore.enable = true`, and `storage`
   still `"postgresql"`. The activation restarts the set-up unit and the server once, because their file changed; the
   set-up unit runs this version's `migrate` on PostgreSQL, which the command requires, and the server serves from
   PostgreSQL as before. A failure here is a failure of an activation on PostgreSQL: nothing of the migration has
   happened, and the generation before it is the way back.
2. **Stop the server and start the unit**: `systemctl stop haystack.service`, then
   `systemctl start haystack-migrate-store.service`, which returns when the run has ended (Home Manager:
   `systemctl --user`, the units under the prefix). Read the result. Exit status 0, the unit `inactive`, and the
   lines `haystack migrate-store retire source` and `haystack migrate-store complete pieces=N`: the store is
   carried and PostgreSQL is retired, go on to step 3. Anything else leaves the unit `failed` with the command's
   failure line, and the target untouched or in the middle of the migration; PostgreSQL is as it was unless the run
   had come to the line `retire source`:
   - a run that was stopped (`systemctl stop`, a shutdown: `code=interrupted`) or that lost a store
     (`store-unavailable`, `jdbc-…`, the wait's codes): start the unit again, with nothing reset. It goes on after
     the last piece the target holds (`target resumed after piece=N`); one that ended between `retire source` and
     `complete` has left both stores refused, and the next run completes;
   - `target-not-empty`, `target-other-source`, `verification-failed`, `source-changed`: empty the target and start
     the unit again. With the managed provider the key's user may drop nothing: as the provider's administrator
     (`nix/clickhouse/README.md`, "Accounts") `DROP DATABASE`, then restart the key's unit, which makes the database
     again, empty, with the user's rights;
   - `source-not-current`, `config`: the generation is not the one of step 1.

   To give up at this step before the line `retire source`, start the server again: it serves from PostgreSQL,
   where nothing was changed. A target that holds pieces is then no longer of use once the server has written
   anything (`target-other-source` at the next run): empty it before another attempt. After that line the server
   does not start on PostgreSQL (step 4): start the unit again to complete, or go back (step 5).
3. **Deploy `storage = "clickhouse"`.** Both sections and the option may stay. The activation runs the set-up unit
   on ClickHouse and starts the server, whose first start projects every item ("After" above); nothing is started by
   hand. If the run had not ended, the target is in the middle of the migration: the set-up unit fails with the
   marker's line ("The target's marker"), the activation ends with status 4 for that failed unit, the server is
   not started and nothing tries again, and a run that is under way is left as it is. Start the migration's unit
   (or let it end), then the server; or, before the line `retire source`, deploy the generation of step 1 again. A NixOS activation forgets the `failed` state of
   every unit (`reset-failed` is part of it): a migration's unit whose last run ended with a refusal (a second
   start on a completed target, `target-complete`) is `inactive` after it, and not started; its lines stay in the
   journal.

4. **From the line `retire source` on, PostgreSQL takes no server.** The roll-back by habit (the generation of step 1
   deployed again, or a boot into it) and a start by hand are refused by the store itself, with the line that names
   the ClickHouse store and the way back ("The source is retired" above), and nothing is written to either store.
   The generation of step 3, deployed again, serves ClickHouse as it was left (in the check: every answer, a write
   made after the cut-over among them). What the units make of the refusal:
   - *The set-up unit runs first*: at an activation or a boot of a generation with `storage = "postgresql"`, whose
     set-up unit is new or changed, and at a start of the server while that unit is down. It runs `migrate`, which
     ends with the line, exit status 1. The unit (`haystack-setup.service`; Home Manager
     `<prefix>-haystack-migrate.service`) is `failed`; the server's unit, which requires it, is not started, so
     nothing of its restart policy comes into play; a NixOS activation ends with status 4 for the failed unit; and
     nothing tries again. One line for each attempt: in the check the activation and a `systemctl start
     haystack.service` after it, two lines with the same time (the ledger's row's), the server's unit `inactive`
     with `NRestarts=0`, no job left, nothing listening.
   - *The set-up unit is still up*: a start of the server by hand right after step 2, in the generation of step 1,
     whose set-up unit ran before the run and stays `active`. `serve` then meets the store itself and ends with the
     same line, exit status 1, and the server's unit is started again by its restart policy, `Restart=on-failure`:
     100 ms after each end on NixOS, 5 s after it under Home Manager, one line for each start. systemd's start
     limit (five starts within ten seconds) ends that with the unit `failed` only where a start takes less than
     about two seconds; where it takes longer, and always under Home Manager, the unit is started again until it is
     stopped. It never listens, and a start reads the ledger and writes nothing: stop the unit. (Not run on a
     retired PostgreSQL store. The server's unit on a store that refuses it is in the check where the store is the
     ClickHouse one after going back, step 5; under Home Manager a server that ends at every start, started again
     every 5 s without meeting the limit, is in the unit-graph check.)
5. **Going back**, at any time after the run. The generation in use is the one of step 3 (or the one of step 1, where
   step 3 was not made: both have the units; a generation from before step 1 has none, and there the command is
   run by hand, "Going back" above).
   1. `systemctl stop haystack.service` and wait for any standalone `collect-store` to finish. Do not start collection
      during rollback. Then `systemctl start haystack-revert-store.service`, which returns when the command has ended: exit status 0, the unit `inactive`, and its three lines ("Going back" above; the
      second is `target retired already` or `target empty` where that is what it found). A start of that unit while
      the server runs is refused as the migration's is, and the server serves on. From the second line on the
      ClickHouse store takes no server, and with the third PostgreSQL takes one again.
   2. Deploy `storage = "postgresql"` (the generation of step 1). The activation runs the set-up unit on PostgreSQL
      and starts the server, which answers what it answered before the migration. What was written on ClickHouse
      since the cut-over is not there, and nothing carries it: that is what going back means (in the check an
      item's revision written on ClickHouse is absent, a request recorded before the migration answers its recorded
      outcome, and writes go on from the revisions PostgreSQL held).

   Between the two the generation in use still selects ClickHouse, and a start of the server is refused by the
   executable itself, not by a mark: the store was left, and `migrate` and `serve` on it end with the line that
   names the PostgreSQL store ("Going back" above). Where its set-up unit runs first, that unit fails as in the
   first case of step 4 (in the check: the generation of step 3 activated after going back, status 4, one line,
   the server not started). Where the set-up unit is still up, as right after 5.1, the server's own unit ends with
   that line and is started again as in the second case of step 4: in the check on NixOS it wrote that line at
   each start and never listened, and was started again five times within 12 s, a start about every 2.2 s (so
   five starts did not fall within ten seconds, and the start limit was not met), until the check stopped it. So
   make 5.1 and 5.2 in one sitting, and do not start the server between them.
   The ClickHouse database is to be emptied before a new migration: step 2's way for the managed provider.

   Where the ClickHouse server is lost or cannot be reached, 5.1 is `systemctl start
   haystack-revert-store-target-unreachable.service` in the place of the plain unit (above, "The unit named for an
   unreachable target"): the command waits for the server as long as a start would, goes on without it (`haystack
   revert-store target not retired: empty it before it is ever started`), and takes PostgreSQL back. A server that
   answers within the wait is left as by the plain unit. In the check the unit took PostgreSQL back past a target it
   did not reach where the password's file was gone, and its wait for a server whose unit was stopped was begun and
   not sat out; the whole of that wait and what follows it is in the executable's own tests
   (`BothStoresMigrateStoreTest`).

**Secrets.** The command reads the configuration's credential files as a start does (to judge the file) and the two
stores' password files. It carries, as stored and without opening anything, the digests of sessions and tokens, the
password hashes of imperative accounts and their sealed TOTP secrets; it needs no key. No line and no failure holds a
secret, a digest, a hash or a text of a document: the lines are names of steps and kinds, and numbers. Three lines
name a store: the two of a retired PostgreSQL store (a start's, the tool's `source-retired`) name the ClickHouse
store by the scheme, host and port of its URL and its database, with the time of the retirement in the first, and
the line of a ClickHouse store that was left names PostgreSQL by its cluster identifier, its database's number and
the time of its first migration. The marker in the target holds a digest of the carried content by kind and that
identifier; the ledger's row in the source holds the ClickHouse store's name and one digest of that content.

**Measured** on 2026-12-02 on the host of the figures above (1-minute load average 31 to 86), once, with the
merged code (the pages of "The projection at a start" among it): the command and then `serve` as `Main` runs
them, each in a JVM of its own, production's piece bounds, the modules' default limits of the `database` section,
owned stores as in the suites. 3 000 items of about 940 bytes, 4 000 revisions, 4 300 recorded writes (300 of them
refusals) and 50 preferences, in 39 pieces. The times are between the command's lines.

| Step | Time | Rate |
|---|---|---|
| Until the line `source`: the JVM, both stores waited for and opened, everything read once from PostgreSQL | 2.2 s | |
| `copy` revisions | 10.7 s | 2 800 revisions a second where an item's key follows the keys before it in the target's order (5 pieces of 256 in 0.08 to 0.10 s each); 200 a second where each new item is looked up first (7 pieces in 1.1 to 1.3 s each): the keys PostgreSQL gives in its own order and ClickHouse orders differently, here the items of `project10` to `project19` after `project1` |
| `copy` recorded writes | 29.8 s | 144 a second: each is looked up by its identity first. A piece of 256 took 1.4 to 2.3 s |
| `copy` account rows | 0.5 s | 50 preferences in 0.30 s; a kind without rows 0.03 to 0.04 s |
| `verify` content: the target read back through its own readers | 60.9 s | 49 items a second: two ranges of keys for each item |
| `verify` answers: every item's history and every revision on both stores, four items at once | 34.6 s | 87 items a second |
| `verify` source unchanged; `complete` | 0.2 s; 0.2 s | |
| The run, from the process's start to its end | 139.6 s | |
| The first `serve` on the migrated store, from the process's start until `haystack: ready` | 77.9 s | 26 ms an item: 94 units of 32 items, each item's chunks staged by a statement of its own |
| The next `serve`, until ready | 3.9 s | 1.3 ms an item; a lexical `retrieve` answered after both starts |

So a run takes about three quarters of a minute for each 1 000 items of this size on this host under that load,
most of it the verification, and the store on record (250 items, 359 revisions, 206 recorded writes, 2026-11-18)
well under a minute; its first start takes a little more than half as long as the run. Raw output and the probe:
`.local/storage-ports/evidence/haystack-migrate-store-merge/measure/` of the main checkout. The figures of the
slice that built the command (at the port, before a start decided a page at a time: 181.6 s for the run and
197.6 s, 66 ms an item, for the first projection, at a load of 53 to 113) are in
`.local/storage-ports/evidence/haystack-migrate-store/measure/`.

**Tests.**

```
haystack/scripts/test-both-stores.sh                              # in nix develop .#chronicle: an owned PostgreSQL cluster and an owned ClickHouse server
haystack/scripts/test.sh both-stores                              # the same runner as a part of the inner loop
nix build .#checks.x86_64-linux.haystack-both-stores-jvm          # the check, a member of verify-haystack and verify-all
haystack/scripts/test.sh migrate-store-native                     # the command as the native ELF, on both owned stores
nix build .#checks.x86_64-linux.haystack-migrate-store-native     # the check, a member of verify-haystack and verify-all
nix build .#checks.x86_64-linux.haystack-migrate-store-vm         # the cut-over and the way back through the NixOS module, in a VM: verify-haystack and verify-all
nix build .#checks.x86_64-linux.hm-haystack-migrate-store-unit-graph-vm   # the units of the Home Manager module in a user manager: verify-all
```

- **The ports' contracts** (`StoreTransferContractTest.scala`): `StoreExportContract` on three stores (4 cases
  each: every revision and recorded write once and as the ports answer them, in pieces within their bounds; pieces
  cut where the bounds fall, also at an item's current revision while items follow, by the number of records and by
  the weight of the texts exactly and a byte below it, with no piece of several records beyond its weight; one
  state while the store is written to; an empty store and one never laid out), `StoreImportContract` on memory and
  ClickHouse (8 cases each: an import piece by piece with a server refused until its last unit; a piece sent twice
  or out of turn; revisions out of order, within and across pieces; an item and a recorded write a second time; a
  record the readers would not read; the identities of revisions that no recorded write names, an item's creator
  and a revision's author, under whose names in lower case a sign-up is refused afterwards as under the name of a
  recorded write's principal; a store that holds something; an import, ended or not, that is left for its source,
  after which the store refuses a server, a piece, the last unit and another import, and a store without that
  source's import, which is not left), and `StoreTransferContract` on six pairs of
  stores (6 cases each): memory to memory and PostgreSQL to memory in `Test`, memory to ClickHouse, ClickHouse to
  memory and ClickHouse to ClickHouse in `ClickHouseSuites`, PostgreSQL to ClickHouse in `BothStoresSuites`. Its
  corpus is written through the ordinary ports (items of several revisions by several principals, one archived
  and restored, links, tags, keys that the two stores order differently, a document heavier than a small piece,
  refused writes of each final kind, a request sent twice, an author and the principal of a refused write that no
  account row names; and the account library's corpus: declared users with a
  tombstone, sessions, an issued and a revoked token, imperative accounts active, disabled and pending with a
  required second factor and failures on their counters, an invitation, preferences changed more than once). After
  a migration in pieces of three records every answer of `items` and of the account port is the same on both
  stores (`get`, `history`, every revision, the search's grammar and its pages in every order, the value sets,
  completion, each write sent again and its identity with another operation; sessions and tokens, a sign-in with the
  second factor, the lock at the same instants, the preferences with their epochs; a sign-up under the name of an
  item's author or of a refused write's principal, which both stores refuse), and a lexical query of the rebuilt
  index finds what the source's finds. A run in pieces of three records of any weight, whose pieces end at items'
  ends while items follow, completes: the verification reads the target's own export in as many pieces. A run that
  dies after each unit in turn is resumed each time and ends as an uninterrupted one; a run that dies between
  verification and completion is completed without a piece; a source written during a run fails it and leaves a
  target no run goes on from, also when one account row is changed in place and nothing is added or removed.
- **The retirement** (`StoreRetirementContract`, 4 cases on each of four pairs whose source keeps a retirement:
  memory to memory and PostgreSQL to memory in `Test`, memory to ClickHouse in `ClickHouseSuites`, PostgreSQL to
  ClickHouse in `BothStoresSuites`): a run that dies at the verification leaves a source that starts, one that
  dies between the source's retirement and the target's last unit leaves both refused, and the next run copies
  nothing and completes; a source retired for another store or with other content is refused before the target is
  written to, and a store keeps one retirement and gives back exactly that one; going back, with a run that dies
  between its two steps, after which both are refused and the next run completes; going back from a target that is
  another source's, a server's or empty, and without the target. `MigrationsTest` has the ledger's own case
  (PostgreSQL only): the row's text, the start's fault with the store's name and the time, the forms a row does
  not hold (a user and a password, a query, more than the bound), an unknown row beside it.
- **`PostgresExportRowsTest`** (15 cases, PostgreSQL only): rows no port writes, made by SQL (a history without its
  first revision, with a gap, without its last; items without revisions at the start, in the middle and at the end
  of the key order; revisions without their item; an item's row that is not its current revision; a text outside
  the envelope; an outcome that is none; another layout), and the statements of an export: one
  `SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY`, ten statements to open, two for each piece of
  revisions, one for each piece of recorded writes and of account rows, every one a range of a primary key with a
  `LIMIT`, the same texts at 3 items and at 60.
- **`BothStoresMigrateStoreTest`** (17 cases): the commands as `Main` runs them in a child JVM. A server on
  PostgreSQL takes writes, a sign-in and an issued token through HTTP, answers every request that changes nothing,
  and is stopped; the command's lines and exit code; of PostgreSQL every row version of a carried table is the one
  that was there and the ledger holds one row more; `serve` and `migrate` on PostgreSQL end with the line of a
  retired store and `check-config` exits 0; the server on ClickHouse answers the same requests as the server on
  PostgreSQL answered them before the run (`get`, `history`, `search`, `values`, `complete`, each write again,
  the session's cookie, the issued token, `whoami`, a lexical `retrieve`); a second run ends `target-complete`.
  Every refusal with its line and exit code: a file without one of the sections, a source no server laid out and
  one with a later migration, another project, a target a server laid out, a target with another source's
  migration, and, once a run has completed, a run toward another target (`source-retired`). A target left in the
  middle by a run that died after its first piece: `migrate` and `serve` end with the configuration fault, and the
  command finishes it. A run that died between the source's retirement and the target's last unit: both stores
  refuse `serve` and `migrate`, each with its line, and the next run copies nothing and completes. `revert-store`:
  its lines; the ClickHouse store refused afterwards and refused a migration as not empty; PostgreSQL with every
  row version it had before the migration, its server answering as before it and holding nothing of what
  ClickHouse was given since; a second run; a run that died between its two steps; and a ClickHouse server that is
  not reached (the proxy the migration went through is gone), without `--target-unreachable` (refused, the source
  still retired) and with it (the target, reached directly, still laid out as a server's). And a store that an
  earlier build retired, met by this build (the ledger without its last migration, and the account tables at the
  version before; the target's layout row the earlier build's), after the completed cut-over and after a run that
  ended between `retire` and `complete`: the three commands of "With which build", then `migrate`.
  `ClickHouseRetiredLayoutTest` (2 cases, `ClickHouseSuites`) has the layout rows of other builds: an import an
  earlier build made is left by this build's mark, and a store left under any number stays left; a later
  build's layout is told as that and not marked. Three more cases of `BothStoresMigrateStoreTest` are the rows of
  "With which build" that the ClickHouse layout number or a later account version makes: the run refused at the
  target before any copy, and `revert-store` refused before any effect on either store. Two more: a store that a
  later build retired by a PostgreSQL migration this build does not have (the three commands, both states), and an
  earlier build's unfinished import of a source that is not retired; `laterBuild` also runs `migrate-store` toward
  another database than the source was retired for. And a later build's run that ended before `retire`: the
  third line of `target-other-build`, which does not name `revert-store`.
  And the runs that are disturbed, each held at a request to ClickHouse by the engine's fault proxy until the
  disturbance is made: a signal (its line at once, `code=interrupted`, exit 1, and the next run goes on); another
  text put under a copied revision before the run reads the target back (`verify content differs in revisions`,
  `code=verification-failed`); a commit on PostgreSQL during the run (`code=source-changed`); and a commit of
  another engine on the target while the run reads it back, the opening read of the read-back's third unit held
  until that commit is made (`code=target-changed`, a line that names the target; `migrate` is still refused, and
  the next run copies nothing, reads the target back and completes). No run that ends before its verification has
  passed retires the source.
- **The native executable** (`tests-current/migrate-store.native.mjs`, one case; not a file of the transport
  suite): the same through the static ELF on the owned fixture's PostgreSQL database, as its least-privileged
  role, and a database of an owned ClickHouse server: the run with its line `retire source`, the retired
  PostgreSQL store refused by `serve` and `migrate` and passed by `check-config`, the server on ClickHouse, and
  `revert-store` with both stores afterwards.
- The account rows' own contract is the account library's (`shared/service-auth/README.md`).
- **Through the modules** ("Through the Nix modules"). `haystack-migrate-store-vm`: Haystack's NixOS module with the
  native server on the managed PostgreSQL and the managed ClickHouse, under real systemd in one VM. Items of several
  revisions by two authors, a refused write, a person's sign-in and a token that the session issues are written
  through the service on PostgreSQL; the generation with both sections serves on and starts nothing; the
  migration's unit is refused while the server runs, by the assertion and, with the server's directory taken away,
  by its own question to systemd (asked as the service's dynamic user); the server, restarted, is stopped over its
  mark as systemd keeps it (the directory gone, the link left) and the unit admitted; the server is refused while
  the unit runs;
  the generation with `storage = "clickhouse"` is activated too early, beside the run (every statement to a store
  slowed for it): the running unit is left as it is though its file changed, the set-up unit fails on the marker's
  line, the server stays down with no restart; the run is then stopped, ends with exit status 1 and
  `code=interrupted`, goes on at the next start after the pieces it had copied and ends with status 0; a further
  start ends `target-complete`; the server is started and answers the same items, history, session and tokens,
  each retried write with its recorded outcome, and new writes from the carried revisions. Then the retirement and
  the way back: the generation on PostgreSQL, activated again, is refused by the store (the set-up unit failed with
  the retirement's line, one for the activation and one for a start by hand; the server not started, nothing
  restarted); the generation on ClickHouse serves what it served; the two units of the way back are refused while
  the server serves; with the server stopped `haystack-revert-store.service` writes its
  three lines; a start by hand on the store it left is refused by the executable, the server's unit started again
  until it is stopped; the generation on PostgreSQL answers what it answered before the migration, without the
  write made on ClickHouse; with the ClickHouse password's file gone the plain unit is not started, and the unit
  named for an unreachable target starts and runs the executable with its word; the generation on ClickHouse is
  refused as a store that was left; no activation starts a unit of the three. Then the target is emptied as the
  provider's administrator and a second run retires PostgreSQL again; with the ClickHouse server's unit stopped
  the unit named for an unreachable target waits for the server, its mark standing and a start of the server
  refused, and is stopped; with the password's file gone too it takes PostgreSQL back past a target it does not
  reach. Each of the three units has its own mark there, and the server's
  unit tests the three. No secret is in the journal. The executable runs under `maxHeapMb = 256` there.
  `hm-haystack-migrate-store-unit-graph-vm`: the three units of the Home Manager module in the user manager of a
  lingering user, with a stand-in for the executable and for the stores' readiness units (their graph, no store).
  For the migration's unit: nothing starts it; the two refusals; the unit refused while the server waits for its
  automatic restart after a failed exit, and the server back alone; that restart skipped, and a start by hand
  refused, while the directory of one of the three is there, each in turn; the unit refused by its question to the
  manager for a server whose directory was taken away; both units started in one request, never both; the
  server's directory left behind by a restart whose start does not come, the refusal then, and the start and stop
  that take it away; a start brings up both readiness units first; the command's exit status; a start after a
  failure; a restart of a readiness unit and a switch that changes its file start nothing, and a switch leaves a
  running one as it is; the heap bound before the command. That a switch does not start a unit whose last run
  failed and whose file changed is this check's case alone: the NixOS check has the activation beside a running
  unit. For the two units of the way back: nothing starts them; what each asks the executable (`revert-store`, and
  `--target-unreachable` after the file in the unit named for it); each through a switch that changes its file;
  each refused while the server runs, by the assertion and by its question. For the three among each other: the
  cases of "No two of the three run together" above, and each killed while its command runs, which leaves no mark.
  And the ClickHouse store's readiness unit failing or lasting: the plain unit waits for its start and then runs,
  the unit named for an unreachable target neither starts it nor waits. The evaluation checks
  (`haystack-nixos-eval`, `agentic-services-hm-eval`) hold the three units' shapes in both families, the assertions
  of each on the server's mark and on the three marks, the server's on the three, and the heap bound's values, and
  `haystack-module-config` gives the migration's unit's file, with exactly what the unit loads, and its command
  line up to the command to the native `check-config` (the two units of the way back load the same and name the
  same file: evaluation).

Twenty-four mutations of the export, the import and the migration each failed cases of these suites (the list and
the logs: `.local/storage-ports/evidence/haystack-migrate-store/mutations/`), and five more since (the layout's row
not read by a start, and read by every page; an import that retains the identities of its recorded writes alone,
on ClickHouse and in memory, which no case failed before; a target written during the read-back told as the export
tells it: `.local/storage-ports/evidence/haystack-migrate-store-merge/mutations/`). Five of the retirement and of
going back each failed a case too (the target completed before the source is retired; the source retired before
the verification; a run that goes on from a source retired for another store; the source taken back before the
target is left; going back without a target that was not reached, unasked:
`.local/storage-ports/evidence/haystack-retire-source/mutations/`).

### Tests

```
haystack/scripts/test-clickhouse.sh            # in nix develop .#backend or .#chronicle
haystack/scripts/test-clickhouse.sh --docker   # the same against a container (development)
haystack/scripts/test.sh clickhouse            # the same runner as a part of Haystack's inner loop, in sequence with jvm
nix build .#checks.x86_64-linux.haystack-clickhouse-jvm   # the check, a member of verify-haystack and verify-all
```

The suites never start a server: the runner owns one through the engine's fixture
(`nix/tests/with-owned-clickhouse.py`: a process of the pinned nixpkgs build, or a container
`ponygirls-ch-test-<token>` for development), and each store of a case is a database of its own on it, with one
engine. Without the fixture's environment every case fails.

Those suites are the server's administrator in databases they create. **The provisioned lane** runs the engine and this
storage as a service does in production: as the restricted user of one database that the managed ClickHouse provider
made (`nix/clickhouse`), on a server started from the provider's written configuration by the provider's own script
(`nix/tests/with-provisioned-clickhouse.py`). It is one suite, `ProvisionedClickHouseTest`, whose cases share the one
database the key has: the engine's tables, a unit with staged rows and the text index; `migrate`, an item commit with
its projection, a search, a declared sign-in, and the index's put, claim, accept and publish; that nothing of another
key's database is reached; that no statement is answered without the user's secret. A statement that needs a
privilege the provider does not grant fails here.

```
haystack/scripts/test-clickhouse-provisioned.sh                        # in nix develop .#backend or .#chronicle
haystack/scripts/test-clickhouse-provisioned.sh --withhold=INSERT      # development: which statement needs a privilege
haystack/scripts/test.sh provisioned                                   # the same runner as a part of the inner loop
nix build .#checks.x86_64-linux.haystack-clickhouse-provisioned-jvm    # the check, a member of verify-haystack and verify-all
```

**The native executable's lane** is the transport suite ("Executable acceptance runner" below), the same seven files
and 46 cases as on PostgreSQL, none changed, against servers whose configuration selects ClickHouse, each on a
database of its own on a ClickHouse server the runner owns; "The ClickHouse lane" there says how it is selected and
what its fixture does.

```
HAYSTACK_TEST_STORAGE=clickhouse HAYSTACK_SERVER_COMMAND=/absolute/path/haystack-server \
  bash haystack/scripts/test-current.sh                        # in nix develop .#chronicle
haystack/scripts/test.sh clickhouse-native                     # the same, with the ELF built from this tree
nix build .#checks.x86_64-linux.haystack-clickhouse-native     # the check, a member of verify-haystack and verify-all
```

The suites of the ClickHouse storage are the classes of the server's test sources whose names hold `ClickHouse`. The
build runs them in a configuration of their own (`haystackServer/ClickHouseSuites/testFull`) and every other suite in
`Test` (`haystack/scripts/test-postgres-scala.sh`, the check `haystack-jvm`), so that the in-memory and PostgreSQL
legs need no ClickHouse server and the ClickHouse legs no PostgreSQL. The suites that need both stores in one run
(their names hold `BothStores`: the migration from PostgreSQL to ClickHouse) have a third configuration,
`BothStoresSuites`; each suite is in exactly one configuration. A new contract suite gets its three classes side by
side.

- **The contract suites on three stores**: each of the sixteen suites over `StorageAdapter` or `RepositoryAdapter`
  has a `ClickHouse...` class beside its `Memory...` and `Postgres...` class, over `ClickHouseStorageAdapter` and
  `ClickHouseAdapter`: 211 cases on each store, the same on all three. None was changed, split or given a bound of
  its own; none asserts a lexical score or an order among equal ranks, so the index's own word rule (`words-v1`,
  Q254) needed no split. The migration's contracts are beside them and counted where they are described
  ("Migrating a PostgreSQL store to ClickHouse"): the export's on the three stores, the import's and the
  migration's on the stores and pairs that have the operations. Below the ports the ClickHouse adapter counts on the engine's wire (the statements sent, the
  units opened, the blocks acknowledged: `counted`) and, once the sessions are lost, fails the statements that read a
  session's rows on their way to the server (`loseSessions`), so the routes meet the engine's own
  `store-unavailable`.
- **`ClickHouseItemsTest`** (23 cases), what only this store has: a read of all items cut into pages by weight,
  with an item heavier than a page, and its statements counted; start-up, a read of all items and a search sending
  bounded ranges of keys only, the statements of both kinds compared in the order they were sent, so that a
  statement over a table of all items fails the case; an item without its weight or a weight without its
  item answered `unavailable`, in the middle and after the last weight; an unknown value set refused with no
  statement sent; start-up in units of 32 items; a store of a later layout and one of layout 1 refused; two processes that migrate at
  once, and two that commit to one item from the same state (one takes effect, the other fails
  `conflict-with-writer` and nothing of it exists, neither a revision, a recorded write nor a projection); an item
  commit whose outcome is unknown (the engine's `FaultProxy`, before a second engine whose units alone last two
  seconds, the storage started under production's bounds: told `outcome-unknown`, and the same request sent again
  answers the recorded outcome); the server killed after an item's chunks were staged and before its block (nothing
  exists, though the chunks are in their table) and after the block landed (the commit is answered as done once the
  server is back, and all of it exists). Eleven cases hold a start's projection ("The projection at a start"), with what
  the engine sent read on its wire and the index's rows read below the ports: a start on a store whose items the
  index holds sends one statement for the start (the store's layout row, in the first page's unit) and six for a
  page, with their exact shapes, opens no more units than pages, commits none and stages nothing; the index is
  read by ranges of keys with a limit also where its order is not the items' (a range more for a page in two
  pieces), never by a key; a start writes exactly the heads that lack their
  projection (a source the index lost, a revision that was never projected, a removed source) and leaves every other
  row; a page that grew and then holds more to project than a unit takes is cut there, and none of its items is
  passed over; a unit stages no more chunks than its bound, and a heavier item alone; a start whose process ends
  between two pages (the engine's wire cut at the second unit's opening read) and a start whose unit's outcome is
  unknown (`FaultProxy`, the server killed after the block) are each continued by the next start, which writes no
  item twice; the first start after an import (70 items in pieces made by hand, which leave the index empty: a
  start in the middle of the import is refused by two statements of its first unit, the layout's row and no item;
  after the import's last unit a start cut at its second page's unit leaves 32 items projected, and the next
  start reads the layout's row once, is not refused, and projects the other 38 in two units); what a second
  process commits between two units of a start, and while a page's unit is under way
  (an effect run before a statement of the start, no sleep), is not undone: the refused unit leaves nothing, the
  page is decided again with half as many items, and the item the other process wrote keeps that process's head; a
  writer that commits during every unit of a page ends the start with `conflict-with-writer` after twenty
  refusals, at 32, 16, 8, 4, 2 and then one item.
- **`ClickHouseWritersHttpTest`** (2 cases): the routes answer the commit a second server process refused, a server
  that is away and the first write after its restart `503 unavailable`, and the same request sent again is decided
  anew.
- **`ClickHouseMainTest`** (5 cases): `haystack.Main` in a child JVM, as deployed, from a configuration file that
  selects ClickHouse and has no `database` section. `migrate` lays out the named database and a second one writes
  nothing; `serve` answers a write, a read and a search through HTTP; with the ClickHouse server killed requests are
  answered `503`, and once it is started again the same process serves, its first write after one more `503`;
  SIGTERM ends it with exit 0 and an empty stderr. A serving process whose engine meets its fault (a header that
  breaks the chain, written below it) ends by itself with the `serve` stage's line and exit 1. A start while the server is away waits `startWaitMs` and ends
  with the wait's line, one failure line and exit 1, and a start under the production bound finds the server
  during its wait and goes on. A database the server does not have ends a start at once; a store of layout 1 ends
  `migrate` and `serve` as a configuration fault.

The configuration's rules need no store and are cases of `StartupConfigTest` (the `Test` configuration): the
selection, both sections beside each other, every fault of `storage` and of the section, `$CREDENTIALS_DIRECTORY/`,
the 120 s default, and a start against an endpoint nothing listens at. The wait's own rule, which answers are waited
out and which end it, is `ClickHouseWaitSuite` of `shared/clickhouse-runtime`, against scripted answers and a clock
the wait moves, and against the owned server.

PostgreSQL-only suites stay as they are: they test PostgreSQL's locks, statements, schema migrations and legacy data.
Three mutations of `ClickHouseItemRepository` each failed cases of these suites: the decision made without comparing
the revision, the recorded write not read, the projection put in a unit after the commit's.

### What is not built

Next, for Haystack:

- **`https` to the ClickHouse server**: the configuration accepts the scheme and the native executable speaks it
  ("The native executable"), but nothing gives it a trust store or tests the path, and a certificate it does not
  trust reads as a server that is away.

Then:

- **Of the migration** ("Migrating a PostgreSQL store to ClickHouse"): the Nix modules give it three units that an
  operator starts and nothing else does, the migration's and the two of the way back, `haystack-revert-store` and
  `haystack-revert-store-target-unreachable` ("Through the Nix modules"). A completed run retires PostgreSQL, and
  a start there is refused; what the units do not do is end a server at the first such refusal: one started by hand
  while its set-up unit is still up meets the store in `serve` and is started again by `Restart=on-failure`, until
  systemd's start limit ends that or it is stopped (step 4 there). Before the line `retire source` nothing but the
  units' marks, while a unit runs, keeps a server off PostgreSQL. Its
  verification reads two ranges of keys for each item and its copy looks
  up each recorded write and each item whose key does not follow the ones before it, a statement each (the engine
  reads several keys in one statement since, `ReadView.getAll`, which the import does not use yet: a piece of 256
  recorded writes is 256 statements and 1.4 to 2.3 s); nothing carries a store back to PostgreSQL; the other services'
  tools (Manure, Blabber, Chronicle) are theirs to build on the account library's export and import.
- **Before production use of ClickHouse** (the plan's list, `docs/drafts/20261130-1135-storage-ports-plan.md`):
  an isolated ClickHouse server on which collection can run (see "Collection"); a power-loss test and an independent review of the
  commit protocol; one engine for a process and a database enforced beyond `Main` naming it once; a password
  derivation outside the queue of the units that write (Q266, slice S2-AP).
- **The costs above, to be accepted or removed**: the search that reads the corpus and the heap it holds, the
  delivery check of a query's hits, the staged statement of each item a start has to project ("The projection at a
  start"), the granules every read of the table takes.
## Executable acceptance runner

From repository root in the pinned Chronicle shell, run:

```
HAYSTACK_SERVER_COMMAND=/absolute/path/haystack-server \
  bash haystack/scripts/test-current.sh
```

For the pinned JVM use `java --sun-misc-unsafe-memory-access=allow -jar /absolute/path/haystack-server.jar` to keep JDK deprecation notices off stderr. This is
explicit selection, never a native fallback.
Required tools: pinned Node24+, locked `haystack/package-lock.json` npm tree
(`cd haystack && npm ci --offline --ignore-scripts`), PostgreSQL18 **with pgvector**
(`initdb`, `pg_ctl`, `psql` on PATH), Python3, coreutils (including `timeout`). The
Node tree contains official MCP SDK1.32.1, ws8.22.0 and the locked rolldown
transformer used only to load generated TypeScript in tests. No external provider
or production database is read; the script creates its own cluster/database and
sets the guarded fixture environment itself. Never set that guard against an
existing database.

Test files run concurrently (at most four at a time, each with its own server,
database, port and temp directory); `HAYSTACK_CURRENT_CONCURRENCY=1` runs them
serially. The runner has a 150-second whole-node deadline (300 seconds serial)
and 10-second forced cleanup; ordinary Node tests are bounded60seconds; the
healthy-peer regression has an 85-second budget to observe two unchanged
real30-second protocol heartbeat intervals (its heartbeat assertion is
bounded62seconds). Readiness15seconds and ordinary WS assertions1second are
separately bounded. It always stops its owned PG via EXIT trap. Child process
fixtures stop their server on suite exit. `scripts/junit-gate.py` fails the run
on any failure, error or skip and on an empty run. The JUnit XML and
`counts.json` are in a fresh `$HAYSTACK_REPORT_DIR`, or the printed disposable
report directory. Existing nonempty reports are never overwritten. With
`HAYSTACK_TEST_JDBC` (and `HAYSTACK_OWNED_TEST_DB=1`) set, the runner uses that
owned cluster instead of creating one, as the `haystack-native` check does. This is the HTTP/MCP/WS process leg,
not a substitute for Scala dual-PG, browser, model-provider or downstream gates.

### Least-privilege fixture provisioning

`HAYSTACK_TEST_PROVISION_COMMAND=/absolute/executable` selects a separate owned
admin helper. The fixture runs it **without a shell** as `[command, databaseName]`
with no stdin. Name is generated `haystack_current_<16 hex>`. Within10seconds,
exit0 and stdout UTF8 JSON exactly `{ "jdbcUrl": "jdbc:postgresql://127.0.0.1:PORT/NAME", "user": "runtime-role", "passwordFile": "/absolute/file" }` are required.
Output is capped16KiB; invalid JSON/shape/nonloopback URL/wrong database/credential
URL/nonabsolute or empty password file/nonzero/timeout fails without fallback.
The helper's stdout/stderr are never copied into logs (they may contain sensitive
paths). Runtime config gets
**only** that returned descriptor, never the fixture admin credentials. Do not
grant the runtime role CREATEDB, superuser or access to another service database.

The owned runner exposes `HAYSTACK_TEST_JDBC`, `HAYSTACK_TEST_DB_USER`,
`HAYSTACK_TEST_DB_PASSWORD_FILE` for its fixture admin connection,
`HAYSTACK_FIXTURE_WORK_DIR` and `HAYSTACK_OWNED_PGDATA` for an admin helper scoped
to that newly created cluster. A helper may provision extension/schema ownership
and exact role/database HBA rules there. `POSTGRES_HOME` optionally prefixes PATH.
If no helper is configured, direct fixture-admin creation additionally requires
`HAYSTACK_FIXTURE_ADMIN_AUTHORIZED=1`; only the owned runner sets that marker.
A configured helper failure never enters the direct-admin lane.

Cleanup uses the **same helper** as argv `[helper, "--drop", databaseName]`.
It must validate that the generated-prefix database was registered/provisioned
by this owned fixture, remove its HBA/role/credential resources, and return exit0
with strict stdout `{}` within10seconds. The fixture calls it after stopping the
server, including failed startup/provisioning; restart does not drop the database.
Invalid/nonzero/timeout cleanup fails the gate. There is no fallback to runtime
credentials for cleanup. Helpers must never drop an unregistered/external DB.

### The ClickHouse lane

`HAYSTACK_TEST_STORAGE=clickhouse` runs the same files, unchanged, against servers whose configuration says
`"storage": "clickhouse"`. Without the variable, or with `postgresql`, the lane is PostgreSQL's as described above;
any other value ends the runner with status 2. The lane is the caller's choice alone: nothing is chosen by what is
installed, and a lane whose store cannot be had fails.

- **The server** is one that `nix/tests/with-owned-clickhouse.py` owns: the caller's (the check
  `haystack-clickhouse-native` wraps the runner in it), or one the runner starts through it from `CLICKHOUSE_BIN`,
  which the pinned shells set; without either the runner ends with status 2. The lane starts no PostgreSQL and
  uses none of its tools: Node, the locked npm tree, Python 3 and coreutils are what it needs besides.
- **The fixture** creates, for each server it starts, a database `haystack_current_<16 hex>` on that server (the
  engine makes tables, never a database), writes `storage` and a `clickhouse` section naming it into the
  configuration, which then has no `database` section, and drops the database once the server has stopped, after a
  failed start too.
- **The interlock** (`tests-current/clickhouse-lane.mjs`, as `OwnedServer` of the Scala suites): only the server
  whose URL the owner's marker file names (`$PONYGIRLS_OWNED_CLICKHOUSE_ROOT/.owned-test-only`) is accepted, and
  the fixture refuses before it creates or asks anything. Its test is `tests-current/clickhouse-lane-interlock.mjs`
  (every refusal, and that a refused server is sent nothing), which the runner runs before the suite. It is not a
  case of the suite: both lanes count the same 46 cases.
- **A server's store, to a case,** is its configuration's `database`: one case starts a second process on the first
  one's store by copying that member. On this lane the member of the fixture's configuration object is the
  `clickhouse` section; it is not written to the file.
- **The bounds** are the PostgreSQL lane's: readiness 15 s, the per-case bounds, the whole-run deadline.

The CLI's real-server leg (`haystack/cli/tests/run-real.sh`, on demand) starts its server through the same fixture,
so the variable selects the store for it too, inside the owner:
`HAYSTACK_TEST_STORAGE=clickhouse HAYSTACK_OWNED_TEST_DB=1 python3 nix/tests/with-owned-clickhouse.py bash
haystack/cli/tests/run-real.sh`.

## Recorded port acceptance

[Final source-qualified JVM/native/real-PG/browser receipts](../docs/port-acceptance-20261103.md)
record complete owned-fixture acceptance, not deployment or production activation.

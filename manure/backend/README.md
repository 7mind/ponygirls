# Manure Scala backend (port in progress; not activated)

Main class `manure.Main`; executable CLI `manure-server serve CONFIG.json` or
`manure-server --config CONFIG.json`. No Python production storage/server fallback.
The portable Python package registers only `manure` and `manure-mcp`, never a
server command; the retired Python server was deleted after every deployment
migrated off SQLite.
Payload root MUST already exist, with no symlink components; explicit JNI mode
`linked` for native static deployment, `shared` plus absolute `posix_library` for
JVM verification. Physical-root claim acquired BEFORE DB migrations or mutations.

Configuration retains existing snake_case domain/network/limits/users fields.
New REQUIRED `database` object:

```json
{
  "jdbcUrl": "jdbc:postgresql://127.0.0.1:15433/manure",
  "user": "manure",
  "passwordFile": "/run/credentials/manure/database-password",
  "limits": {
    "maxConnections": 4, "maxQueued": 16, "queueTimeoutMs": 5000,
    "connectTimeoutMs": 5000, "statementTimeoutMs": 30000,
    "lockTimeoutMs": 5000, "idleTransactionTimeoutMs": 30000,
    "socketTimeoutMs": 30000
  }
}
```

These are synthetic finite examples, not measured host sizing. Optional `limits.startWaitMs` (default 120000,
1000..3600000) bounds how long `serve` and `migrate` wait, after the physical-root claim, for PostgreSQL to accept
queries: one `manure database-wait code=jdbc-<SQLSTATE>` line when the wait begins, `manure database-wait ready
seconds=<n>` when it ends, `manure failure stage=database-wait … message="database-wait-timeout"` (exit 1) at the bound;
a refused login or missing credential fails at once. Optional `limits.requestConnections` and
`limits.backgroundConnections` (set together or omitted) size the process's one connection pool
(`shared/service-runtime/README.md`): omitted, `maxConnections` − 2 halved from 8 connections up (8 → 3 + 3), below 8 one
shared admission of `maxConnections`; set, request ≥ 1 and both together ≤ `maxConnections` − 2. Requests use the request
connections; the search worker and the sweeper the background ones (8 → a pool of 6 kept open; `migrate` opens one on
use); a request that gets no connection answers 503 `Unavailable` with `Retry-After: 5`. Credential values
are NEVER in configuration or Nix store; existing user token `hashFile` paths and
credential directories are retained. `native_mode` defaults `linked`;
`posix_library` optional only for `shared` (absolute library path required).
`dashboard_dir` and `unlock_shell_dir`: explicit package asset directories, or
null to disable. Installed package should set both absolute paths (dashboard and
unlock subdirectories of its immutable web tree). Repository development defaults
are `manure/web/dashboard`, `manure/web/unlock` relative to launch cwd.
`viewer_dir` likewise selects the bundled viewer tree; installed packages set
`/opt/manure/share/manure/web/viewer`, source development defaults to
`manure/web/viewer/dist` (build first, see that directory's README). Explicit
`null` disables formatted viewers without disabling raw content. `serve` refuses to start when a
configured directory, default or explicit, does not exist (`manure failure stage=assets
code=dashboard-dir-missing error=DomainError message="dashboard-dir-missing"`, `unlock-shell-dir-missing` or
`viewer-dir-missing`); `check-config` does not look.
Renderer assets
and raw bytes use the same artifact authorization checks; no render service is
contacted. The generic Manure icon at `/__manure/viewer/favicon.svg` (prefixed by
the artifact mount in path mode) is served without artifact credentials, including
on locked access pages. It contains no artifact data and does not require an
enabled viewer or dashboard asset directory.

Example minimal synthetic server configuration:

```json
{
  "data_dir": "/var/lib/manure", "api_origin": "https://manure.example.test",
  "content_mode": "subdomain", "content_suffix": "artifacts.example.test",
  "users": [{"id":"operator","type":"human","enabled":true,"login":"operator",
    "passwordHashFile":"/run/credentials/manure/operator-password-pbkdf2","tokens":[
    {"id":"primary","hashFile":"/run/credentials/manure/operator-token-sha256"}
  ]}],
  "dashboard_dir": "/opt/manure/share/manure/web/dashboard",
  "unlock_shell_dir": "/opt/manure/share/manure/web/unlock",
  "viewer_dir": "/opt/manure/share/manure/web/viewer",
  "database": {
    "jdbcUrl":"jdbc:postgresql://127.0.0.1:15433/manure", "user":"manure",
    "passwordFile":"/run/credentials/manure/database-password",
    "limits":{"maxConnections":4,"maxQueued":16,"queueTimeoutMs":5000,
      "connectTimeoutMs":5000,"statementTimeoutMs":30000,"lockTimeoutMs":5000,
      "idleTransactionTimeoutMs":30000,"socketTimeoutMs":30000}
  }
}
```

The optional `indexing` object controls [whose artifacts enter indexed retrieval](../../docs/indexing-preferences.md).
It does not change catalogue access, downloads or sharing.

### OCI image configuration and upgrade requirement

The image (`.#oci-manure`, spec in `nix/pkg/oci/default.nix`) runs `/bin/manure-server serve /config/server.json`
as uid/gid 10001 with working directory `/data`, carries no configuration, and contains the package's web assets at
`/share/manure/web/{dashboard,unlock,viewer}` (observed in the built image: `/share/manure/web/viewer/index.html`,
`viewer.js`, … as links into the package). The mounted configuration must therefore name all three directories.
A complete synthetic example (paths of secrets, database and payload root are the deployment's choice; the payload
root must already exist on the mounted `/data` and, as everywhere, have no symlink components):

```json
{
  "data_dir": "/data/payload", "api_origin": "https://manure.example.test",
  "listen_address": "0.0.0.0", "port": 47329,
  "content_mode": "subdomain", "content_suffix": "artifacts.example.test",
  "users": [{"id":"operator","type":"human","enabled":true,"login":"operator",
    "passwordHashFile":"/run/secrets/manure/operator-password-pbkdf2","tokens":[
    {"id":"primary","hashFile":"/run/secrets/manure/operator-token-sha256"}
  ]}],
  "dashboard_dir": "/share/manure/web/dashboard",
  "unlock_shell_dir": "/share/manure/web/unlock",
  "viewer_dir": "/share/manure/web/viewer",
  "database": {
    "jdbcUrl":"jdbc:postgresql://postgres.example.test:5432/manure", "user":"manure",
    "passwordFile":"/run/secrets/manure/database-password",
    "limits":{"maxConnections":4,"maxQueued":16,"queueTimeoutMs":5000,
      "connectTimeoutMs":5000,"statementTimeoutMs":30000,"lockTimeoutMs":5000,
      "idleTransactionTimeoutMs":30000,"socketTimeoutMs":30000}
  }
}
```

`"viewer_dir": null` disables formatted viewers on purpose (raw bytes are still served); `dashboard_dir` and
`unlock_shell_dir` accept `null` as described above.

The image carries no edge. The reverse proxy in front of it terminates TLS and its own address must be in
`trusted_proxies` (the default lists loopback only, which a proxy in another container or pod is not): that is the
condition for `X-Forwarded-Proto: https` to count at all, and also for the client address. The proxy must set its
client's address as the right-most `X-Forwarded-For` element; Manure limits password sign-ins per client so defined
(`login_rate_per_min_per_ip` attempts a minute that do not end signed in), and without the header every client of the
proxy shares one window, so that one client can refuse the others' sign-ins (`CONTRACT.md` §5.8).

Three properties of the sign-in as it is. The HTTP route uses only the gated entry, `AccountPlane.declaredLogin` (or,
with imperative accounts on, the plane's dispatcher), while `Accounts.login(attempt, …)` is the store-level sign-in,
which requires an admission but is not gated: a new caller goes through the plane. A process that can connect to the
backend port from an address in `trusted_proxies` (with the defaults, any local process) is believed about
`X-Forwarded-For` and can name any client: the per-client limit does not bind it, so the backend port must not be
reachable by untrusted local users. The NixOS option `loginRatePerMinPerIp` accepts a count above 2,147,483,647, which
the server's configuration check refuses at start.

A declared sign-in is two metadata transactions with its password check between them (no password is verified while
a transaction is open, owner decision Q266). The first holds no derivation: it reads what names the hash to check
(the password files and the directory) and ends, rolled back; it does not reconcile the declared directory (owner
decision Q304). The one that holds the result reconciles, as every other account transaction does, and decides. On
PostgreSQL that is 10 statements where it was 11 (the first transaction without its read of the fingerprints); the
first sign-in after a password file was replaced no longer takes the directory's and the owners' locks and writes the
fingerprints in a transaction that is then rolled back.

**Startup-breaking upgrade requirement.** An image configuration written against the earlier OCI contract names only
`dashboard_dir` and `unlock_shell_dir`. Its `viewer_dir` was unset, so it defaulted to the relative
`manure/web/viewer/dist` (`/data/manure/web/viewer/dist` in the image), which does not exist; the service started and
every viewable file opened in a browser answered 404 `not-found`. `serve` now checks the configured directories
before it acquires any resource and exits with `manure failure stage=assets code=viewer-dir-missing error=DomainError
message="viewer-dir-missing"` (likewise
`dashboard-dir-missing`, `unlock-shell-dir-missing`). Such a configuration must gain the `viewer_dir` line above (or
`null`) **before** a server built from this tree replaces the old one. `check-config` (and therefore a deployment's
configuration check) does not look at the directories; start `serve` once against the mounted configuration to see
the result.

Browser accounts use the independently versioned `/api/account/v1` protocol in
[`../docs/account-auth.md`](../docs/account-auth.md): human password login,
independent durable no-expiry browser sessions, settings and one-time-issued API
tokens. `enabled` defaults true; `login`/`passwordHashFile` are paired/human-only.
A password-only human may omit `tokens` or use an empty list. Configured tokens
remain bearer-only and immutable from settings; their IDs/hashes and machine
access are preserved. Session cookies never accept a bearer token. Legacy
`Command.Login(token)` and `/api/current/login` reject without setting cookies.
Account mutations require `X-Account-Actor` from the displayed `user.actor`,
checked against the cookie owner in the same transaction; domain logout retains
its existing Origin contract. Logout invalidates the server session and its
content grants, not API tokens. Missing/malformed password references fail
closed; `check-config` still does not open referenced files.

Current generated artifact API: `POST /api/current` and raw chunk/file routes are
in `../docs/current-api.md`. Server startup migrates the empty/current PostgreSQL
schema only; NEVER imports SQLite. Live activation/rotation/deletion is not
authorized by these files.

Optional `embedding` object (absent/null means explicit lexical-only, no model
client or model worker; semantic/hybrid requests return typed unavailable):

```json
{
  "operationUrl":"http://127.0.0.1:8080/v1/embeddings",
  "model":"fixture-embedding", "revision":"immutable-revision-id",
  "dimensions":384, "sendDimensions":true,
  "documentPrefix":"passage: ", "queryPrefix":"query: ",
  "normalization":"cosine",
  "credentialFile":"/run/credentials/manure/embedding-token",
  "deadlineMs":30000, "maxResponseBytes":4194304,
  "maxBatch":8, "maxInputBytes":262144, "maxRequestBytes":4194304,
  "maxConcurrent":1, "maxQueued":4, "batchSize":8,
  "leaseSeconds":120, "pollIntervalMs":1000
}
```

Synthetic local example, not authorization
to transmit existing/private data. `leaseSeconds` is explicitly bounded to 3..3600; the shared worker renews fenced leases during provider IO, so a finite provider deadline may exceed one lease.
Only authenticated management search over ready/unexpired names+manifest paths is
indexed; never credentials/grants/password hashes or payload/file bytes. A write of
an artifact projects it and queues its indexing job in the same unit of work of the
store (`MetadataTxn.put`; on PostgreSQL the same transaction); model calls happen only
in explicit query/index worker paths, outside units of work.

**Two kinds of identity.** The block says in one of two ways what the embedding service serves, and one never stands
in for the other. The seven members `model`, `revision`, `dimensions`, `sendDimensions`, `queryPrefix`,
`documentPrefix` and `normalization` are the embedding space: with the corpus policy they are the profile of the index,
and vectors of two spaces are never ranked together. The operation URL, the credential and the bounds are no part of
it.

- *Declared* (the example above): the block states all seven. Nothing is asked of the service about its identity and
  no answer is checked for one; the space is within the bounds of a manifest (model and revision of at most 512
  characters, prefixes of at most 1024, no character of U+007F to U+009F), else the configuration is refused.
- *Reported*: the block states `manifestUrl` and none of the seven. The service publishes its manifest
  (`embedding-manifest-v1`, `shared/model-http/README.md`) at that URL, which has the scheme, host and port of
  `operationUrl` because the operation's credential is sent to it, and stamps every embedding answer with the
  manifest's id. The prefixes, the dimensions and the revision are then the service's to state:

```json
{
  "operationUrl":"http://127.0.0.1:8080/v1/embeddings",
  "manifestUrl":"http://127.0.0.1:8080/v1/embeddings/manifest",
  "credentialFile":"/run/credentials/manure/embedding-token",
  "deadlineMs":30000, "maxResponseBytes":4194304,
  "maxBatch":8, "maxInputBytes":262144, "maxRequestBytes":4194304,
  "maxConcurrent":1, "maxQueued":4, "batchSize":8,
  "leaseSeconds":120, "pollIntervalMs":1000
}
```

Every other member is required in both kinds. A member without a value (`null`) is not stated. A block that states
`manifestUrl` and any of the seven, or neither, is refused where the configuration is read (`check-config` too):
`code=embedding-identity`, with a message that names the keys and no value. A declared block that states some of the
seven is `bad-envelope`, as before. A reported block whose manifest URL is of another origin than the operation's, or
whose transport is outside its bounds, is refused there as well (`code=config`).

From the Nix modules, the option `embedding` of `smind.services.manure` (NixOS) and of
`smind.hm.services.agentic.manure` (Home Manager) takes either kind: the seven options of the space, or `manifestUrl`
with the seven left unset. The modules refuse both at once, neither and some of the seven at evaluation, and render
only the keys of the block's kind. A changed identity of either kind is adopted at the service's next start, and
every artifact is embedded again (below).

**A start adopts the manifest of its embedding service** (`serve`; the decision is stage `embedding`, after the schema
and before the index is brought up). The service keeps a ledger of the manifests its index was built with (the shared
index's table `pony_retrieval_manifests`, namespace `manure`). A start reads the adoption made last, then asks the
embedding service what it serves, with no transaction open and bounded by 10 seconds (a declared service answers
without a call), and decides:

- the service reports the manifest adopted last: it is kept (`manure embedding manifest kept id=…`); nothing is
  written and nothing is embedded again;
- it reports another one, or none was adopted yet: it is adopted and recorded with its source (`reported` or
  `declared`) and the time (`manure embedding manifest adopted id=… model=… revision=… dimensions=… replaced=…`). The
  index is opened under its profile, and the projection at start queues an indexing job for every artifact whose
  vectors are of another profile: no operator step, no rebuild command. Until the worker has embedded an artifact
  again, semantic and hybrid answers leave it out and count it in `pending`; a vector of the earlier space is never
  ranked; lexical search is complete throughout. After an adoption that replaced another manifest the start adds
  `manure embedding manifest replaced: what the index holds under the earlier embedding space is embedded again`. A
  deployment that changes from a declared block to a reported one whose manifest states the same seven values keeps
  its space id: the manifest is kept and nothing is embedded again;
- the service cannot be asked (not reachable, an answer that is no valid manifest): the start goes on with the
  manifest adopted last, unverified (`manure embedding manifest unverified id=… code=…: the saved manifest stays
  bound`), and no job is superseded. With nothing adopted yet the start fails (`stage=embedding
  code=model-identity-unknown`): the service does not come up without semantic search instead. A configuration that
  cannot be used (a credential file that cannot be read) fails the start itself (`code=config`).

The decision is made durable by the one transaction in which the start makes sure that the store is its payload
root's and brings the index up, in this order: the root's check and the adoption of the root's binding
(`migration-required`); the index's own lock, which makes starts run one after another from there to the end of the
transaction; the record (an adoption is written; a kept or an unverified manifest writes nothing); the index under the
decided manifest's profile, with its profile's row and its vector index. A start that is refused there or before
leaves the ledger and the profiles as they were, and one that fails later in that transaction as well. The record
refuses `conflict` when the ledger's last adoption is no longer the one the start read before it asked its service
(another start adopted meanwhile): the start fails (`stage=start code=conflict`), has written nothing, and decides on
what it finds when it is made again. The start's line of its decision is written when that transaction is committed.

The rules a declared space is held to where the configuration is read hold for a reported one when the start has
learned it: a reported manifest outside them is no valid manifest.

**While the server runs** its embedding service stays bound to the adopted manifest. A reported service is asked again
every 30 seconds, and at once after an answer that carried another stamp; an answer without the stamp of the bound
manifest gives no vector. While the service reports another manifest (`manure embedding service reports another
manifest bound=… reported=… …: embedding is held; restart to adopt`) the server holds, which stops its requests to
the embedding service: an indexing attempt that has a batch to send fails `model-identity` and is returned with its
back-off, semantic and hybrid requests answer `search-unavailable` with `query embedding failed`, and lexical search
answers. A hold does not stop the publication of vectors that were accepted before it: an attempt all of whose
batches an earlier attempt had accepted, under the bound manifest, publishes them without asking the service. No
vector of another manifest is accepted or published while the server holds. When the service reports the bound
manifest again (`manure embedding manifest
verified again id=…`), indexing and queries go on without a restart; a restart adopts the other manifest instead.
These lines go to standard error, where the indexing events go.

**The Models view.** The dashboard's user menu offers "Models" to every signed-in user: the embedding model the
server is bound to, what the index holds of it, the models before it, and how the calls went, for the last hour,
24 hours, 7 and 30 days, in UTC (the shared module `shared/models-web`; the answers are those of
`shared/model-http/README.md`, "The answer"). The figures are of the whole server: no account, address, credential
or text of a request is in a reading, a stored value, a line or an answer.

- *Who reads.* `GET /api/models/v1` and `GET /api/models/v1/history/<range>` on a management host answer a browser
  session and nobody else, as the account read does: an `Origin` that is offered must be the management origin
  (`forbidden`), a bearer token is refused `unauthorized` after its own lookup, a request without a credential
  before any, and each has read nothing of the readings. The session is looked up again when the answer exists: one
  that ended meanwhile is `unauthorized`, whatever was read. An answer renews the session's cookie; a refusal does
  not. Refusals are the failure every management path answers, under the nil request id: `not-found` for another
  path or method, `bad-envelope` for a query string, `unavailable` with `Retry-After` when the store or the answer
  failed. The route is no command of the current API and nothing of it is in `manure.api`; the dashboard asks it
  once after sign-in and offers the entry unless the answer is 404, which no server of this version gives. The
  question waits as long as a read of the view does (the view module's `MODELS_REQUEST_TIMEOUT_MS`, 15 s) and is
  then given up as not answered, which offers the entry like every outcome but 404: a page loaded at an address
  that begins `#models` shows nothing of its workspace until the question is settled, so for 15 s at the most.
- *What is recorded.* `SearchEmbedding.bind` makes the one embedding client of queries and of the indexing worker
  with the server's recorder, so every call is counted, a call refused by a hold among them (`model-identity`).
  Beside the sweeper and the indexing worker, `serve` runs the loop of `ModelReadingsWriter`: at each minute boundary
  it writes what the recorder held and the state of the index, under an id drawn at the start (a restart is another
  writer; one `serve` holds a payload root, so one process writes at a time). The readings are rows of three tables
  of the shared retrieval adapter in the index's namespace (`pony_retrieval_model_minutes`, `…_hours`,
  `…_adoptions`), which a serving start creates with the adapter's other tables, and one row is kept for each
  adopted manifest. The loop expires them itself, when it starts and when the UTC day has changed: the minutes before
  the start of the UTC day two days back and the hours before the start of the day thirty days back (a cutoff by
  the day's start, not an age). Nothing is configured.
- *"of N artifacts"* on the page counts the artifacts the index is to hold: the ready ones that have not expired and
  whose creator allows indexing; an upload that is not finished is none of them. "Embedded" are those whose current
  version is published under the bound manifest's profile. After a restart under another manifest every artifact
  waits until it is embedded again; the index line itself is absent until the restarted server has stored its first
  reading: at the first minute boundary after its start the loop asks the index and then writes the minute, and the
  line appears once both have succeeded (a probe that fails or is late, or a write the database does not take,
  leaves it absent until a later boundary). The count under the earlier model stands beside that model.
- *Without the `embedding` block* the view shows "Not configured: word search only" and the server records
  nothing: no recorder, no loop, and its answers read nothing of the store. Readings left from a time with the
  block stay as they are, whatever their age: nothing expires in a process without the block, and a later server
  with the block expires them by the rule above. `migrate` runs no loop.
- *Units of work.* The view's units are four: its reads of the readings and its read of the ledger's history
  (the adopted manifests), transactions of the request admission; the loop's write of a minute, with its settlement
  and expiry, and its probe of the index, transactions of the background admission. Where the pool has one shared
  admission (`maxConnections` below 8, without the two keys) the four share it with the requests. **None of them
  takes the root lease** (`UnleasedTransactions`, which the graph gives `PostgresSearchStore` beside the
  transactions that have the lease): they read and write rows of the shared adapter and count over the index, and
  touch neither the catalogue nor a file of the payload root. So a write of the loop that waits for a lock, or a
  slow probe, makes no request wait for the lease, and a body that holds the lease holds up none of the four. That
  is true of the lease only: what the four share with the requests is the pool, and where the two admissions share
  their permits a write that stalls still occupies one, and a request can wait for a permit behind it. A request
  for the view is admitted by an account read before the plane and another after it, and those two are units
  under the lease like every account read. What bounds each: a
  statement of a read of the readings is ended by PostgreSQL after 5 s (`ModelsPlane.ReadDeadline`) and the
  probe's one statement after 5 s (`ModelReadingsWriter.ProbeDeadline`), each transaction tightening its statement
  timeout; the read of the ledger's history and the loop's write run under the pool's configured limits
  (`statementTimeoutMs`, `lockTimeoutMs`). At a stop the pool, opened after the lease, closes before it: it takes no
  new unit and waits for those in flight, a write of the loop among them, which therefore neither waits for the
  lease nor is waited for by the lease's close.
- *What the suites establish of a real minute.* That a query through the server is recorded is the process's case
  (`manure/tests/test_target_models.py`,
  `test_a_stopped_server_leaves_its_calls_in_the_store_and_its_view_answers_no_token`): after an upload, a query
  and TERM the minutes' table holds the completed calls of each purpose. The last check of the browser's script
  (`manure/tests/browser/models.mjs`) establishes that, after its baseline read of the view, the real server's loop
  wrote at a real minute boundary and the page showed a recorded point that was not there before and a higher
  Calls figure, within one bound of 90 s. It does not establish which call the new figures count: the search it
  makes only guarantees that a minute after the baseline is not empty.
- *What is not written* is a gap on the page ("not recorded"), never a zero. While the database does not take a
  minute's readings they wait in the server's memory, the ten latest minutes at the most; an older one is dropped,
  and the server says so (`manure model readings: minute dropped …`, on standard error). A server that is killed
  loses what its memory held: the minute in progress, and the minutes that waited if the database was away. A
  server that is told to stop (TERM) cancels the loop with its other loops; the loop then attempts once to write
  the minutes that wait and the minute in progress, and waits 5 s for that, while the pool is still open. The 5 s
  are the wait for that last write, not a bound of the stop.

Process readiness: stdout `MANURE_READY {"apiOrigin":"...","port":12345,"pid":123}`
after migration/reconciliation/bind. No credential or request data in diagnostics.

Imported destinations use `data_dir = /owned/disposable-target/data` and explicit
`migration_receipt_dir = /owned/disposable-target`. The backend claims BOTH
physical directories for its full lifecycle, verifies OWNER/COMPLETE source and
PG destination/write-boundary bindings before recovery. An old SQLite root or
nonempty payload tree with empty/unimported PG metadata fails `migration-required`;
there is no empty-catalogue adoption. `migrate CONFIG.json` runs schema/retrieval
bootstrap only under physical-root claims: no HTTP, recovery, sweeper, model call
or async indexing. It builds no embedding service and asks none, whichever kind of identity the block has: it
brings the index's tables up to date without a profile and neither reads nor writes the ledger of manifests; the
profile's row and its vector index are `serve`'s to create, after it adopted. It does not import SQLite or authorize subsequent activation.

`check-config CONFIG.json` parses the same current `Config` and prints
`MANURE_CONFIG_OK` on success. It reads only the explicit config file (bounded
1 MiB, strict UTF-8), never referenced credentials/native libraries/payload roots,
and does not construct JDBC/model clients: a reported identity's manifest is not asked for. Duplicate primary/alias hosts and
invalid typed settings fail without exposing values.

First imported adoption additionally requires the converter's immutable
`PAYLOAD.json` and exact `COMPLETE.payloadManifestSha256`. Both control and copied
payload dev/inode identities must match. Before the first `root_owner` insert,
the backend compares **every raw directory/file path, exact length and hash**
through the descriptor API, outside an open JDBC transaction. `migrate` validates
a completed import too but never inserts a root-owner binding; an early schema
migration cannot bypass the first-serve check. Original snapshot bytes are not
re-compared after acknowledged new writes; the persisted physical binding remains.
`migration_manifest_max_bytes` defaults 67108864 (maximum 536870912), and
`migration_manifest_max_entries` defaults 1000000. Oversized inventories refuse
explicitly without adoption; plan higher finite migration capacity before importing
large source sets. Payload hashing's aggregate byte bound is the exact receipt sum.

## Storage ports

The services and start-up see storage through four ports (`docs/drafts/20261130-1135-storage-ports-plan.md`, rules
R1-R6). Only their adapters and the wiring (`ManurePlugin` and `StorageWiring` in `plugins/ManurePlugin.scala`) name
PostgreSQL; `Main` keeps the order of a start and its stage names and names no backend. The files that define the
ports (`Metadata.scala`, `Auth.scala`, `Search.scala`, `RootBindingStore.scala`) import nothing of `java.sql` and
nothing of the account library's PostgreSQL side: the PostgreSQL adapters stand in files of their own.

- `Metadata` (`Metadata.scala`) has two entries. `transaction[A](MetadataTxn => A)` is the unit of work of every
  change of artifacts, receipts, grants, recoverable passwords and accounts (`MetadataTxn.accounts: AuthTxn`): units
  that may write take effect one after another, each reading what the ones before it left, or one of them fails
  `conflict-with-writer`. `read[A](MetadataReads => A)` is a unit of work that only reads, over a view that has no
  call that writes (`MetadataReads.accounts: AuthReads`): every credential check, an artifact's information, the open
  of a file, the catalogue, the first lookup of a publication, the pages of recovery and of the sweeper. Where the
  store can, such a unit waits for no unit that writes; on PostgreSQL it is the transaction it was, with its
  statements. Every store says what its `read` is: the port gives none. `put` stores an artifact and projects it
  into the search index in the same unit of work; `delete` removes it with its receipts, grants, password, values,
  edits and snapshots and hides it from search.
  - *Values and edits* (`docs/editable-artifacts.md`). `editing`, `values` and `edits` read what an artifact holds
    beside its row: whether it is open for editing with its revision, its keys with their JSON text, and the kept
    edits, newest first. `putEditing` stores the first; `putEdit` keeps one edit under its revision and applies it
    to the values. The service (`Artifacts.edit`) judges the limits on the values as its unit read them and writes
    both in that unit, so a store that orders its units that may write orders the revisions. Everything of one
    artifact is bounded by `Limits` (256 keys, 1 MiB of values, 20,000 edits, 16 MiB of changes) and leaves with the
    artifact in the unit that removes it: on PostgreSQL by the cascade of migration 6's three tables. None of it is
    in `Artifact` or in the search projection.
  - *The directory in a read.* A credential is judged against the declared directory as its hash files are now, and
    the stored fingerprints are reconciled with them first. A unit that only reads cannot: it asks
    `AuthReads.reconciled`, and when the answer is no (`DirectoryChanged`) the same work runs again as a
    `transaction`, which reconciles (`Reconciled`; `Auth.current` in its two forms).
  - *The ids alone, and the ids that may be due.* `ids` is what the cleaner asks (it stays a unit that may write: it
    removes trees, so it is ordered after every unit that could name one). `due` is a page of the sweeper: every
    expired artifact and every upload is among the ids answered, a store may answer more, and the pass opens its
    unit for each id answered. PostgreSQL answers both by the statement of `artifacts`.
  - *In parts.* `delete`, `revokeArtifact`, `revokeCredential` and `sweepGrants` answer whether more is left: a store
    that bounds what one unit changes removes a part, and the caller asks again in a later unit. A unit that ends a
    credential ends it with the first part; a patch changes the visibility in the unit in which no grant is left; a
    deletion removes the artifact in its last unit and the files after it. PostgreSQL removes everything and answers
    `false`. What a limit of the configuration bounds is checked against a store's bound instead
    (`Limits.within(UnitBound)`, `config`), once a configuration can select such a store.
  - *The store's own failures* are four classes (`ponygirls.storage.StorageFailure`): after `unit-too-long`,
    `unit-too-large` and `conflict-with-writer` nothing of the unit exists; anything else leaves the outcome
    unknown. No caller makes a failed unit again in place: the routes answer `503` with `Retry-After`, a pass of the
    sweeper ends, a start ends with the stage and the class's code. One exception: recovery passes by an upload whose
    repair the store ends as `unit-too-long`, and the start says how many it left
    (`manure warning stage=reconcile left=N code=unit-too-long`). PostgreSQL raises none of the classes.
- `AuthReads` and `AuthTxn` (`Auth.scala`), the accounts inside a unit of either port: what a unit reads
  (`StoreAuthReads` over the account library's reads of the unit, `ponygirls.auth.AccountReads`) and the view of a
  unit that may write. `AuthTxn` has one implementation on every store:
  `StoreAuthTxn` over the account library's store of the unit (`ponygirls.auth.AccountStore`), so the account rules
  exist once, in `shared/service-auth`. PostgreSQL gives it the library's store on the transaction's connection
  (`SharedAccountStorage.store`, the shared tables), the tests the library's in-memory rows (`MemoryAccountRows`), a
  ClickHouse adapter the rows of a unit of the engine (`ClickHouseAccounts.writing`). Manure's own in it: the owner
  keys (`OwnerKeys`: the library keeps a user's rows under a digest of the user id, since Manure's ids are byte-exact
  UTF-8 that the library's rows refuse; the same keys on every store, so a migration carries the rows as they are),
  the start-up of the store's account rows, and the creators' part of the identity history (whether an artifact
  records a name as its creator), which each store reads from its own artifacts.
- `SearchStore` (`Search.scala`), beside it and over the same data. `transaction[A](SearchTxn => A)` is a unit of
  work over the accounts, `index: RetrievalUnit` of `shared/retrieval-core` and the snapshots of the projected
  versions, and takes no part in that exclusion; `read[A](SearchReads => A)` is one that only reads, which both
  units of a query are (again as a `transaction` when the declared directory changed). `indexing: RetrievalStore` is the index as the indexing worker uses
  it. `reproject()` is start-up's pass over every artifact (the `projection` stage). Start-up also has `adopted()`
  (the manifest adopted last, in a unit that first brings the index's own tables up to date) and
  `opening(opening)`, which says what the unit of `RootBindingStore.initialize` opens the index under and writes
  nothing itself: that unit, after its `work`, records the start's decision (`Adoption.record` of
  `shared/model-http`) and opens the index, once; the index is not used before.
- `SearchEmbedding(service, settings)` (`Search.scala`) is the embedding service of the server and what its start
  makes of it: `decide(store)` reads the ledger, asks the service, decides (`Adoption.decide`) and tells the store
  the opening; `bind(opening)` binds the service to the manifest for the life of the server, and makes its one
  client with the recorder of the server's measurements. `client` is the one client of queries and of the worker,
  the binding's; `binding` is where a status view reads the manifest in use, its source and its state; `measured`
  is the binding with the adoption the ledger gave the start (`IndexOpening.adopted`, read in the unit that
  recorded the decision) and the recording, for the Models view.
- `ModelMeasurements` (`ServingModels.scala`), beside `SearchStore` and over the same store: the models' readings
  for the view and for the loop, the ledger's history and the index's probe. `PostgresSearchStore` is both ports.
  `ServingModels(measurements, embedding, clock, sleep, say)` composes the view from them: `loop`, which `serve`
  runs, and `plane(settings)`, which the routes answer with (`Http.modelsRequest`). Both read what the start bound
  when they are asked for, since the services are wired before the start: for a server with the block, asked
  before that, a fault.
- `SearchProjection(config)` holds the rules, the same on every store: the chunks, attributes, audience, owners and
  version an artifact has in the index (`put`, `remove`), start-up's step for one artifact (`backfill`) and the
  snapshot a hit is delivered with (`pinned`), each over a `SearchTxn`. `Search(store: SearchStore, …)` and
  `SearchWorker(index: RetrievalStore, …)` know the ports only.
- `RootBindingStore` (`RootBindingStore.scala`): the store as start-up binds it to the payload root, in three units of
  work that nothing makes one. `observe()` returns what the store says about its root (the record of an offline
  import, the binding, whether an artifact exists, the receipt of a root-identity migration); it changes nothing and
  is valid on a store without a schema. `migrate()` is schema-only. `initialize(work)` runs `work` over a
  `RootBindingUnit` (`adopt`, `stored`) and then prepares what the search index and the accounts need (for the index:
  the record of the start's embedding manifest and the opening under it), together or not at all. A store holds at most one binding: `adopt` writes one only into a store that has none, and nothing in
  the port replaces one. `Main.startup` is every start's path over the port, whichever store the wiring picked: the
  observation, the verification of the payload root against it (`RootOwnership.verify`, the imported payload's
  inventory), the schema, the decision about the manifest of the embedding service (stage `embedding`), then inside
  the unit of the binding the root identities once more, the adoption and the comparison of the stored binding with
  the accepted one, byte for byte (`migration-required`), and after it the record of that decision and the index
  under it, then recovery. A
  `migrate` run takes the same path and adopts nothing: no payload root and no manifest.
- `RootMigrationStore` (same file): the store as `plan-root-identity` and `migrate-root-identity` use it
  (`RootIdentityMigration`, which acquires it after the claims on the root directories). Every unit of work begins
  with the store's guard against another client and requires a binding. A store that shows who is connected refuses
  while it shows another client (`migration-active-clients`), as PostgreSQL does; one that cannot fences its writers
  instead (no such store is built yet). `snapshot` and `read` cannot write; `exclusive` changes the binding and the
  receipt alone (of two such units one takes effect after the other, or one fails `conflict-with-writer`) and
  offers `begin(plan)`, which creates the store's one receipt,
  `pending`, and `finish(plan)`, which replaces the binding and marks the receipt `applied` together, each as a
  compare-and-set. The view of a unit carries the store's identity, which the plan records.

**The process's two exclusions** go with the store, and the wiring picks their kinds (`StorageWiring.lease`, the
graph's `Gate`). The gate (`Gate.scala`) admits artifact operations and has two sides: `Artifacts` holds the mutating
side through an operation's units and file work, the reading side from before a read's unit until its file is open.
Its *single* kind is the gate as it was (both sides take the one permit); its *shared* kind admits readers together,
a mutator alone and a waiting mutator before later readers. The root lease, under which every unit body runs but
the four of the Models view ("Units of work" above), is
*exclusive* (one body at a time) or *shared* (`manure/server`, "The root lease and its two kinds"); `RootDirectories`
makes the kind it is given and closes a shared lease from a plain thread. PostgreSQL's wiring keeps the exclusive
lease and the single gate. Whatever the kinds, every call of `Payloads` is made with a side of the gate held (the
mutating one for everything but `open`), a start's `initialize` excepted: where the lease is shared, that alone
keeps the file work of two operations apart.

PostgreSQL: `PostgresMetadata`, `PostgresReads` and `PostgresTxn` (`PostgresMetadata.scala`, with the statements'
helper `Jdbc` and the catalogue's SQL), over the transactions of `JdbcTransactions` (`JdbcTransactions.scala`);
`PostgresAuthTxn` and `PostgresAuthReads` (`PostgresAuth.scala`), the account port over the library's store of the
transaction's connection; `PostgresSearch` and `PostgresSearchStore`
(`PostgresSearch.scala`): the index, the ledger of its manifests (`PostgresManifestLedger` on the shared index's own
table) and `manure.search_versions` on the caller's connection, their bootstrap, a
query's transaction on the request admission without the metadata lock, the worker's on the background admission,
`reproject` in transactions of 1000 artifacts; `PostgresRootBinding` and `PostgresRootMigration`
(`PostgresRootBinding.scala`) over the statements of `PostgresRootSql`: the observation and the unit of the binding as
transactions of the service under the root lease, the migration ledger in a transaction of its own, the commands'
units as READ ONLY transactions or under `LOCK TABLE manure.root_owner`, the receipt table with its trigger. The
commands' client check counts the sessions of this database that the configured role may see in
`pg_stat_activity`: for an unprivileged role those are its own, so a session of another role (an administrator's)
does not refuse a command, and fencing every other writer stays the operator's. `StorageWiring` is where the wiring
picks PostgreSQL: the wait for the database, the pool, the store of the commands and which failures are the store's
own.

In memory, for tests only (`src/test`): `MemoryStore` is the data of one deployment and
`MemoryMetadata(store, root, config)` implements `Metadata` and `SearchStore` over it, projecting into
`MemoryRetrieval` in the same serialized step, with the store's `MemoryManifestLedger` as the ledger of manifests; `MemoryRootBinding` and `MemoryRootMigration` implement the two root
ports over the same store, which also knows its clients. Their Scaladoc lists where they cannot equal PostgreSQL: one
unit of work at a time, matching by whole words and its scores, always the exact semantic scan, a schema that is one
flag, every client visible. The accounts are not written by hand: the store holds the account library's in-memory
rows (`MemoryAccountRows`, which refuse what the shared tables refuse) and gives each unit `StoreAuthTxn` over them,
the implementation PostgreSQL has. Where the ports leave a store a choice, a case tells the store what to do
(`MemoryChoices`): to answer only the ids that may be due, or to remove a few grants or snapshots a call.

Suites that state behaviour of the service run on both stores, each an abstract `…Contract(leg: StoreLeg)` with a
memory and a PostgreSQL suite. A leg (`StoreLeg.scala`) is what a contract needs of its store: the fixture of a
backend (`resource`), a deployment, whether the store is the in-memory one (`memory`: the cases that tell that store
what to do where the ports leave a choice run on those legs alone) and a name. `MemoryLeg` and `PostgresLeg` are the
two; a further store's leg is an object of the trait in a file of its own, with its suites beside it, and no
contract's file is edited for it. The contracts: `ArtifactsContract`, `AccountsContract`, `CatalogueContract`, `SearchContract`,
`IndexingPreferenceSearchContract` (the started service with its worker, across restarts), `HttpContract`,
`AccountHttpContract` (these two and `AccountsContract` under the guard of owner decision Q266, `ponygirls.auth.DerivationsOutsideUnits`: the
fixture counts every unit of work of both ports, and a case in which PBKDF2 is computed on a thread that is running
one fails, and so does one in which the planes' test hasher, which the three pass through `UnitsOpen.hasher`, hashes
or checks there), and for the payload root `RootBindingContract` (what the two root ports state),
`RootBindingPolicyContract`, `RootMigrationContract` and `RuntimeContract` (the binding policy, the root-identity
commands and a deployment across starts). Each of the eleven runs a third time, in memory with the shared kinds of
the root lease and of the gate (`SharedKindsLegs.scala`), so that what a store with those kinds will run is exercised
before it exists; the in-memory store runs one unit at a time, so two bodies inside the lease at once are the server
module's scenarios. `StoreProbes.scala` holds what the cases put around a port: `StoreFaults` fails the units a case
names as a store itself fails them, `StoreCalls` tells each unit's kind and calls, and `GatedPayloads`, which every
fixture's own service runs over, fails a call of the payloads made outside the gate's side for it. `GateSuite` holds
the gate's two kinds, the wiring's choice and the thread that closes a shared lease. `BackendFixture.deployment` starts the service through `Main.resources` on
PostgreSQL and through the same root claims and `Main.startup` over one `MemoryStore` in memory; its
`DeploymentStore` also arranges what another node, an offline import or an administrator left in the store, with SQL
on PostgreSQL and a change of the `MemoryStore` in memory. Search cases assert which artifacts are found, with what
pinned metadata and counts, never a lexical score or the order of equal scores. PostgreSQL only, each with its reason
in its Scaladoc: the statement, commit and lock cases of `AccountHttpPostgresSuite`, the legacy-attribution case of
`IndexingPreferenceSearchPostgresSuite`, the receipt-trigger cases of `RootMigrationPostgresSuite`, the ledger and
earlier-schema cases of `RuntimePostgresSuite`, `PostgresAdmissionSuite`, `AcquisitionFailureSuite`,
`PoolWiringSuite`, `WideAudienceAuditSuite`, `LegacyFreeCheckSuite` and `WiringDiagnosticSuite`. A PostgreSQL leg
needs the owned clusters of `manure/scripts/test-backend.sh` and fails without them; none skips.

## Plain-host root binding policy

Optional `"root_binding":{"mode":"strict"}` defaults to `strict` when absent.
Explicit null, unknown fields/modes and malformed objects refuse configuration.

- `strict`: persistent physical binding requires the same device and inode.
- `inode-anchored`: explicitly tolerate device renumbering for a plain root with
  the same inode. Retain the existing binding bytes; no automatic rebinding.
  Another filesystem can have the same inode: this is an operator-selected weaker
  continuity assumption, **not** portable volume or clone authority.
- `unsafe-off`: disposable deployments only. Do not enforce or create persistent
  physical ownership; leave any existing physical binding row untouched. A wrong
  payload root may attach existing metadata. Do not use this as production recovery.

Nix deployments expose the same enum through
`smind.services.manure.rootBindingMode` (NixOS) and
`smind.hm.services.agentic.manure.rootBindingMode` (Home Manager). Both default to
`"strict"` and omit the default JSON field; no deployment is automatically opted in.

Non-strict modes print `manure warning root-binding-mode=MODE` to stderr whenever
runtime resources are acquired (serve or schema-only migrate). They do not disable
physical process claims, locks, leases, no-follow confinement or exact within-process
root revalidation. `check-config` validates policy without acquiring resources.

Non-strict modes refuse configured root authority/import control paths and persisted
imported destinations, portable bindings or migration receipts. They cannot bypass
portable markers, pending preparation, imported OWNER/COMPLETE/PAYLOAD tuple/hash
checks, SQLite refusal or first-adoption inventory verification. They are not an
alternative authority adapter for imported or portable deployments.

The no-empty-catalogue adoption gate remains. In `unsafe-off`, even an existing
physical binding cannot authorize cleanup of unknown nonempty staging/live data
when the catalogue is empty. This deliberately also refuses orphan recovery after
last-row deletion if payload cleanup was interrupted. Switching back to strict can
refuse a drifted historical binding; switching from unsafe-off does not establish
historical ownership. `migrate` remains schema-only and never adopts a root.

See `../../docs/drafts/20261115-0020-manure-root-binding-policy.md` for the design
and acceptance boundaries. Selecting a mode is not authorization to edit database
state, migrate a binding or deploy/restart a live service.

## Actual target acceptance runner

`manure/scripts/test-target.sh jvm` builds the current JVM artifact and runs the
full target suite; `manure/scripts/test-target.sh native /absolute/ELF` runs it
against a native executable. Full runs require pinned Node/Chromium, `MANURE_PLAYWRIGHT_CORE_PATH`,
`MANURE_CHROMIUM_BIN`, `MANURE_MCP_SDK_PATH`, `POSTGRES_HOME`, and a paired executable
`MANURE_TEST_PROVISION_COMMAND`. The helper accepts `[generatedDatabaseName]` and
returns exactly `{jdbcUrl,user,passwordFile}`; `[--drop,generatedDatabaseName]`
returns `{}` only for its owned registry. It runs inside the independently owned
provider wrapper with `PONYGIRLS_OWNED_FIXTURE_ROOT`,
`PONYGIRLS_TEST_PROVISION_SERVICE=manure`, and explicit `PG_PROVIDER` code path.
The HTTP runtime has neither superuser/CREATEDB/CREATEROLE nor database-wide CREATE;
only CONNECT and USAGE/CREATE on the administrator-preprovisioned public/manure
namespaces. Each fixture verifies these effective privileges. Offline import
uses the **separate owned fixture administrator**, then transfers imported table
ownership to the runtime role and grants only SELECT on migration control state.
Helper failures never fall back to administrator-as-runtime or reset an arbitrary DB.
`core`/`focused` scopes are iterative diagnostics, not release acceptance.

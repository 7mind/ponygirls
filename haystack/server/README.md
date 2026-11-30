# Scala Haystack server

Main class `haystack.Main`; independent assembly `haystack/server/target/haystack-server.jar`.
`haystack-server serve CONFIG.json`, `migrate CONFIG.json`, `check-config CONFIG.json`.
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

[Complete required config](../docs/scala-config.example.json). All displayed keys
are required; `webRoot`, `auth.rateLimit`, `retrieval.embedding` may be null.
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
in the Haystack database. HTTP accepts only current Baboon1.0.0 generated DTOs;
`X-Haystack-Version: 1.0.0` is explicit current negotiation, old/future values fail.
Version info is `GET /api/versions`. Assets are served from `webRoot`; null disables
UI serving. Dynamic responses are no-store. No legacy routes/codecs are registered.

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
`includeMetadata` explicitly approves title/description/tags.
`approvedFieldPrefixes` are RFC6901 pointers rooted at fields; `[]` approves no
field leaves, `[""]` deliberately approves all string leaves. Do not approve
password/token/credential/sensitive paths. Arrays/objects are traversed only to
string values; numbers/booleans/null are not embedded. Prefix matching is on
decoded segments, and provenance uses escaped pointers and UTF16 spans. Chunking
is byte-bounded, never truncates or splits Unicode scalars. Policy identity covers
all approvals and chunk bounds. Model/profile changes require explicit rebuild;
old publication survives until a complete compatible replacement publishes.

Non-null embedding object requires `operationUrl`, `model`, immutable `revision`,
`dimensions`1..4000, `sendDimensions`, `documentPrefix`, `queryPrefix`,
`normalization:"cosine"`, `credentialFile`, `deadlineMs`, `maxResponseBytes`,
`maxBatch`, `maxInputBytes`, `maxRequestBytes`. Full operation URL, explicit
credential file and bounded admission are mandatory. Chunk bytes plus document
prefix must fit maxInputBytes; batchSize must fit maxBatch. No provider is invoked
by writes or metadata browsing. Approved projections and durable shared index jobs
are written in the unit of work of the item write (in PostgreSQL the authoritative JDBC
transaction); worker calls are outside it.

## Storage ports

The application (`haystack.application`), the routes (`haystack.http`), the account service
(`haystack.auth.AccountService`) and the retrieval logic (`haystack.retrieval.HaystackRetrieval`, with the corpus
policy `ProjectionPolicy` and its pure `project(item)`) reach storage through ports only: none of them names a
database, a connection or SQL. `haystack.storage.HaystackStorage` is the storage of one server, whatever keeps it:

| Member | Port | Content |
|---|---|---|
| `items` | `haystack.storage.ItemRepository` | items, revisions and recorded writes; a commit and its index projection are one unit of work; the free-text atoms of `search` follow the accounts' indexing preferences |
| `accounts` | `ponygirls.auth.AccountStorage` (`shared/service-auth`) | sessions, issued tokens, the declared directory's fingerprints, imperative accounts and indexing preferences; its transactions also see the identities the items name, as retained names |
| `index`, `background` | `ponygirls.retrieval.RetrievalStore` (`shared/model-http`) | the account-controlled index of namespace `haystack`, for queries and for the indexing worker (capacity of its own where the backend has one) |
| `migrate`, `initializeProjection` | | start-up: the store's layout and its activity project; then every current item projected under the corpus policy and profile, and publications without owners attributed |

The Scaladoc of `HaystackStorage` and `ItemRepository` states the guarantees in backend-neutral words (what is atomic,
what a reader sees, what is recorded, what start-up does); the shared ports state theirs. `AccountService` takes
`storage.accounts`, `HaystackRetrieval` takes `storage.index` and `storage.background`, `ItemService` takes
`storage.items`. No handle of a backend passes through a port: each backend composes the three in one place.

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
- **What the callers do.** The routes answer every failure of the store `503 unavailable` (the account plane with
  `Retry-After`), whatever its class, and never say whether a write took effect; `ItemService.put` raises it and
  notifies nobody. A client that wrote sends the same request again under the same request id: it gets the recorded
  outcome if the write took effect, a fresh decision if it did not. The indexing worker makes a unit of a claimed job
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
  admission. Only this package and `Main` name these classes; `Main` is the one place that chooses the backend.
- **In memory**, `haystack.storage.MemoryStorage` over a `MemoryState` (test sources; tests only): `MemoryItemRepository`
  (main sources, beside the port), the shared `MemoryRetrieval` and the shared `MemoryAccountStorage` (main sources of
  `shared/retrieval-core` and `shared/service-auth`). Its Scaladoc and those of its parts say where it differs from
  PostgreSQL: word matching without stemming and the lexical scores, the order among nearly equal semantic distances,
  no lock waits and no unknown outcomes, one capacity for queries and worker, nothing durable.

Suites that state behaviour of the service are written once, as an abstract class over a `StorageAdapter`
(`src/test/scala/haystack/storage/TestSupport.scala`), and run by a `Memory...` and a `Postgres...` class: the item
repository, the application service and the browse grammar (`RepositoryContract`, `ServiceContract`,
`SearchRepositoryContractTest`, `ReviewedQueryContract`, on the bare repositories), the storage itself
(`StorageContract`), retrieval (`RetrievalCorpusContract`, `IndexingPreferencesContract`, `PointerDomainContract`) and
the HTTP surface (`AccountHttpContract`, `HttpAuthenticationCountContract`, `HttpAuthorityLifetimeContract`,
`LoginAttemptsHttpContract`, `QueryRequestHttpContract`, `StaticAssetsHttpContract`, `RetrievalSurfaceContract`,
`StoreFailureHttpContract`). `FailingStorage` (`src/test/scala/haystack/storage/FailingStorage.scala`) wraps any
storage, or with `FailingItems` any item repository, and makes the next call of a chosen operation fail with a chosen
failure, refused or after its commit: `StoreFailureHttpContract` and a case of `ServiceContract` state with it what the
routes, the account service and the item service do for each class of the stores' vocabulary and for today's
failures of the JDBC runtime, alike. The
adapter gives a case an empty store, storages over it as servers with given configurations open them, and the few
arrangements below the ports that a case needs (the store as a server left it before its index was bound to the
accounts, the count of recorded writes, lost browser sessions, a count of what the store did). The PostgreSQL leg
needs the owned cluster and fails without it. A case that passes on one store and fails on the other shows a defect
of the contract or of an implementation. Suites that test PostgreSQL itself stay PostgreSQL-only and say why in their
Scaladoc: migrations and legacy data (`MigrationsTest`, `LegacyFreeCheckTest`, `HistoricalIdentityTest`,
`HistoricalStoredReadTest`, `PostgresIncompleteHistoryTest`), locks and races (`PostgresSemanticsTest`,
`AccountLockOrderTest`), the rows of its tables and its query plans (`ProjectionTransactionTest`,
`TagCompletionProjectionTest`, `PostgresQueryResourceTest`), statements and pool (`HttpAccountReadsTest`,
`PoolWiringTest`); `StartupConfigTest` starts `Main`, which wires PostgreSQL.

## Executable acceptance runner

From repository root in the pinned Chronicle shell, run:

```
HAYSTACK_SERVER_COMMAND=/absolute/path/haystack-server \
  bash haystack/scripts/test-current.sh
```

For JVM use command `java -jar /absolute/path/haystack-server.jar`. This is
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

## Recorded port acceptance

[Final source-qualified JVM/native/real-PG/browser receipts](../docs/port-acceptance-20261103.md)
record complete owned-fixture acceptance, not deployment or production activation.

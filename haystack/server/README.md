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
are written on the authoritative JDBC transaction; worker calls are outside it.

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

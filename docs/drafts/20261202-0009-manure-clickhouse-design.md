# Manure on the ClickHouse engine: design, port changes, migration and a slice plan

Slice S2-MD of `docs/drafts/20261130-1135-storage-ports-plan.md` (called "the plan"), branch
`agent/manure-clickhouse-design`, from `e4c97aa2` (`agent/storage-ports-2`), 2026-12-02. Documents and experiment
scripts only: no product or test code changed. The engine is `shared/clickhouse-runtime`; "the engine's design" is
`docs/drafts/20261130-1730-clickhouse-storage-design.md`, "Chronicle's design" is
`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`.

**Notation.** Every statement is marked: `[O nn X]` observed here, in experiment `nn`, part `X` (section 13; scripts
and raw output in `20261202-0009-manure-clickhouse-design/`); `[R path:line]` read in code or a document at the base
commit; `[D n]` read in the engine's design, section or row `n`; `[C n]` read in Chronicle's design; `[I]` inferred
from what is cited beside it. Nothing here was run through the engine's Scala code: the experiments send the
engine's statements over HTTP, as its own design's experiments do.

## 0. Summary

**Verdict.**

1. Manure fits the engine better than the other three services: every unit of work of `Metadata` already runs alone,
   in a process by a gate of one permit and in a database by one advisory lock `[R manure/backend/src/main/scala/manure/Main.scala:88]`
   `[R manure/backend/src/main/scala/manure/Metadata.scala:61]`, which is what the engine's one writer queue gives.
   Nothing of Manure needs a wait between processes, a database clock or a lease of the store.
2. It does not fit as its ports stand, in one respect that decides everything else: **there is no unit that only
   reads**. Every authenticated request, every file of a hosted directory and every catalogue page is a `transaction`
   that may write, so on the engine each would pass through the writer queue at 12 to 50 ms. The first slice
   (S2-PM, section 2) adds read entries to `Metadata` and `SearchStore`, with the one thing that makes Manure's reads
   writes today, the reconciliation of the declared directory inside every credential check, split into a read
   (`reconciled`) and the write it falls back to.
3. Four sentences cannot be kept as written (section 2.7): the client sample of the root migration (P6: ClickHouse
   shows no connected clients to a service's user `[O 01 C]`), `exclusive`'s "another unit waits", the lock order in
   `Metadata`'s Scaladoc (P13), and "one such run at a time" of the schema bootstrap. Each has a proposal that
   PostgreSQL keeps with the statements it has.
4. The payload coupling carries over unchanged (section 3.5): the protocol's order (files first, then the block;
   delete the row first, then the files) and its cleaner (`cleanupOrphans`) rely on three things the engine gives:
   a block is whole or absent, a unit that writes is ordered after every commit in doubt, and `work` runs once.
5. The dominant cost is the upload path: one writing unit for each chunk, 8 to 11 statements as the engine is
   built, 9 to 13 chunks a second for the whole service against roughly 100 on PostgreSQL `[I]` (section 6). The
   catalogue becomes one statement at a snapshot that reads every listed artifact: 10 to 15 ms at 1 000 artifacts,
   40 to 70 ms at 10 000 `[O 02 B]`.

**What must change in the ports first** (slice S2-PM; PostgreSQL's statements unchanged, shown by a trace):
`Metadata.read` over `MetadataReads`, `SearchStore.read` over `SearchReads`, `AuthReads.reconciled`; the store's
failure classes and what each route answers; exclusion stated as its effect; the root migration's client sample
replaced by a guard on the binding; bounds on a unit, with `sweepGrants` in parts; the kind of the process
exclusion chosen by the wiring (readers together on a store that reads at snapshots). Manure's account port
(`AuthTxn`) must be served by the account library on three stores before the storage slice: that is slice G3 of the
plan, widened (section 9).

**Findings that are not about ClickHouse** (each read in the code; none changed):

- A file request of a hosted artifact reads the artifact's whole manifest, up to 10 000 entries, and decodes it
  `[R manure/backend/src/main/scala/manure/Artifacts.scala:343-345]` `[R manure/backend/src/main/scala/manure/Payloads.scala:151-156]`.
- File work runs inside open transactions: the staging of a manifest's directories with their `fsync`s (`init`),
  the hash of the whole staged tree (`finish`), the removal of orphan trees (`cleanupOrphans`)
  `[R manure/backend/src/main/scala/manure/Artifacts.scala:52, 206, 252]`. PostgreSQL bounds each such pause by the
  role's idle-in-transaction timeout, 30 s by the modules' default `[R nix/lib/jdbc-limits-options.nix:1]`; the
  engine bounds the whole unit at 60 s `[R shared/clickhouse-runtime/README.md:53]`. Section 2.6 says where the two
  bounds differ.
- `revokeCredential` deletes by `user_id` and `token_id`, which no index covers: a scan of both grant tables at each
  sign-in that replaces a session, sign-out and token revocation
  `[R manure/backend/src/main/scala/manure/Metadata.scala:231-233]` `[R manure/backend/src/main/resources/001_metadata.sql:45-48]`.

The questions that only the owner can answer are in section 10; what was not verified in section 11.

## 1. The inventory

Paths below are under `manure/backend/src/main/scala/manure/` unless they begin with another directory; suites are
under `manure/backend/src/test/scala/manure/`. "Both stores" means the in-memory and the PostgreSQL leg of an
abstract `…Contract(postgres: Boolean)`.

### 1.1 The four ports and who implements them

| Port | PostgreSQL | Memory (tests) | Used by |
|---|---|---|---|
| `Metadata`, `MetadataTxn` `[R Metadata.scala:16-49]` | `PostgresMetadata`, `PostgresTxn` `[R Metadata.scala:56-64, 162-236]` | `MemoryMetadata`, `MemoryTxn` `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:94-170]` | `Artifacts`, `Accounts`, `AccountPlane`, `Catalogue` |
| `AuthTxn`, inside both views `[R Auth.scala:118-136]` | `PostgresAuthTxn` over `AccountSql`, `ImperativeAccountSql`, `IndexingPreferenceSql` `[R Auth.scala:138-173]` | `MemoryAuthTxn`, written by hand (the plan's G3) `[R manure/backend/src/test/scala/manure/MemoryAccounts.scala]` | `Auth`, `Accounts`, `AccountPlane`, `Search` |
| `SearchStore`, `SearchTxn` `[R Search.scala:29-67]` | `PostgresSearchStore`, `PostgresSearchTxn`, `PostgresSearch` `[R PostgresSearch.scala:19-69]` | the same `MemoryMetadata` `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:104-112]` | `Search`, `SearchWorker`, start-up |
| `RootBindingStore`, `RootBindingUnit` `[R RootBindingStore.scala:24-59]` | `PostgresRootBinding` `[R PostgresRootBinding.scala:19-35]` | `MemoryRootBinding` | `Main.startup` |
| `RootMigrationStore`, `RootMigrationUnit` `[R RootBindingStore.scala:99-126]` | `PostgresRootMigration` `[R PostgresRootBinding.scala:52-72]` | `MemoryRootMigration` | `RootIdentityMigration` |

Wiring: `ManurePlugin` binds the PostgreSQL adapters; `StorageWiring` holds the wait, the pool, the store of the
root commands and "which failures are the store's own" (`JdbcFailure`) `[R plugins/ManurePlugin.scala:30-42, 57-63]`.

### 1.2 Table by table

| Table (schema `manure` unless said) | Holds | Port | What the callers rely on | Decided by the database |
|---|---|---|---|---|
| `artifacts` `[R manure/backend/src/main/resources/001_metadata.sql:10-23]`, with the columns of migrations 3 and 5 | one row an artifact: identity, name, kind, visibility, creator, times as text and as the eight bytes of a binary64, state, sizes, reserved bytes, the hash of the external password, last activity, the manifest as JSON, tags as JSON, hostname, project path; `*_value` and `*_match` columns are projections | `MetadataTxn.artifact`, `artifacts`, `catalogue`, `put`, `delete`, `reservation`, `sessions` | bytes kept exactly, NUL included (every text is `bytea`) `[R Domain.scala:16-18]`; `put` replaces the whole row `[R Metadata.scala:180-191]`; the quota sum and the two session counts are of the state the unit writes to `[R Metadata.scala:202-207]` `[R Artifacts.scala:50-51]` | primary key (the upsert); `CHECK` of eight bytes for each stored time; order of `bytea` (unsigned bytes) and of `double precision` in the catalogue's keyset `[R Metadata.scala:109-160]`; row lock of `artifact(id)` (`FOR UPDATE`) `[R Metadata.scala:171]` |
| `artifact_tags`, and `name_match`, `hostname_match`, `project_path_match` of `artifacts` `[R manure/backend/src/main/resources/003_catalogue.sql:3]` `[R manure/backend/src/main/resources/005_artifact_metadata.sql:2-10]` | what the catalogue matches by: the full Unicode 16 case fold of the name, hostname, project path and each tag, computed by the application (`Exact.matching`), never by PostgreSQL `[R CatalogueProjection.scala:7-11]` | written by `put` and by `reproject` `[R Metadata.scala:192-193]` `[R PostgresSearch.scala:57-59]`; read by `catalogue` | a literal query is a substring of the folded bytes of the name, the id, the hostname, the project path or a tag `[R Metadata.scala:132-134]`; all tags of the filter must be present | `position(bytea in bytea)`; `EXISTS` over the tag rows; cascade on delete |
| `receipts` `[R manure/backend/src/main/resources/001_metadata.sql:24-28]` | one row for each acknowledged chunk of an upload: artifact, path, offset, length, SHA-256 | `receipts`, `putReceipt`, `deleteReceipt`, `clearReceipts` | a chunk is acknowledged only when its receipt is committed, after the file and its directories were synced `[R Artifacts.scala:157-163]`; receipts of a file in the order of the offsets | primary key `(artifact_id, path, offset)`: a second insert fails the transaction; foreign key with cascade |
| `one_time_grants`, `content_grants` `[R manure/backend/src/main/resources/001_metadata.sql:29-44]` | grants by the SHA-256 of their secret: the artifact, expiry, the credential that made them (user, token id, token digest), `used`, for a content grant its creation time and the password hash it was issued under | `oneTime`, `putOneTime`, `content`, `putContent`, `deleteContent`, `trimContent`, `revokeArtifact`, `revokeCredential`, `sweepGrants` | a one-time grant is redeemed once (read with `FOR UPDATE`, then `used`) `[R Artifacts.scala:295-300]`; at most `maxGrantsPerArtifact` content grants an artifact, the newest kept `[R Metadata.scala:223-227]`; revocation with the credential's end in one unit `[R Auth.scala:196, 218, 222]` | primary keys; foreign key with cascade; the order `created_at_value DESC, grant_hash DESC` of `trimContent`; row locks |
| `external_passwords` `[R manure/backend/src/main/resources/004_external_passwords.sql:3-6]` | the recoverable external password of an artifact, in clear | `externalPassword`, `putExternalPassword` | written and removed with the artifact's visibility in one unit `[R Artifacts.scala:96-99]` | primary key (upsert); cascade |
| `search_versions` `[R PostgresSearch.scala:22]` | the snapshot a hit of one projected version is delivered with | `SearchTxn.snapshot`, `snapshots`, `keepSnapshot`, `replaceSnapshot` | the first snapshot of a version stays `[R Search.scala:62-65]` | primary key with `ON CONFLICT DO NOTHING`; foreign key (refuses an unknown artifact) with cascade |
| the retrieval tables of namespace `manure` (`shared/retrieval-postgres`) | sources (one an artifact), chunks (name, each manifest path, tags, hostname, project path), jobs, vectors, publications `[R Search.scala:90-104]` | `SearchTxn.index: RetrievalUnit`, `SearchStore.indexing: RetrievalStore` | the artifact and its projection in one unit `[R Metadata.scala:25-32]`; claims with leases on the store's clock (the shared port) | the shared adapter: text search, `pgvector`, row locks, the database clock |
| the account tables (`ponygirls_account_users`, `_sessions`, `_tokens`, `ponygirls_imperative_users`, `_enrollments`, `ponygirls_indexing_preferences`) | fingerprints of the declared directory, browser sessions, issued tokens, imperative accounts, enrollments, indexing preferences, under owner keys that are digests of Manure's ids `[R Auth.scala:141]` | `AuthTxn` | account changes and grant revocations in one unit; an artifact's creator is never registered again as an account `[R Auth.scala:158-161]` | the shared library's constraints, advisory locks and row locks (`shared/service-auth`) |
| `root_owner` `[R PostgresRootBinding.scala:25]` | the binding: the identity of the payload root, 16 bytes (device and inode) or 76 (portable), in one row | `RootBindingUnit.adopt`, `stored`; `RootMigrationUnit.finish`; `observe` | at most one binding; an adoption never replaces one; `finish` is a compare-and-set `[R RootBindingStore.scala:53-55, 120-125]` | `singleton boolean PRIMARY KEY CHECK(singleton)`; `ON CONFLICT DO NOTHING`; `UPDATE … WHERE identity=? RETURNING` `[R PostgresRootSql.scala:69, 87]` |
| `root_identity_migrations` `[R PostgresRootSql.scala:17-24]` | the receipt of a root-identity migration: the plan's bytes and hash, both bindings, `pending` or `applied` | `RootMigrationUnit.begin`, `finish`; `observe`; the view | one receipt for ever; nothing changes it but `pending` to `applied` | singleton key, `UNIQUE` hash, `CHECK`s of lengths and status, a trigger that refuses every other update and every delete, and the unit's own check that this trigger is present, enabled and unchanged (`migration-receipt-invalid`) `[R PostgresRootSql.scala:44-48]` |
| `manure_offline.destination` `[R PostgresRootSql.scala:35-41]` | the record an offline import (the SQLite converter) left: id, control root, source hash, `writes_started` | read only: `observe`, the migration view | exactly one row where the schema exists | nothing; written by the import's administrator |
| the migration ledger of `database.migrate("manure", …)` | which of the five migrations ran, with checksums | `RootBindingStore.migrate` | a store whose history is not a prefix of this build's is refused; one run at a time `[R RootBindingStore.scala:35-39]` | one transaction; the ledger's advisory lock `[R shared/service-runtime/src/main/scala/ponygirls/runtime/Migration.scala:21]` |
| `pg_stat_activity`, `pg_database`, `pg_trigger`, `pg_proc`, `to_regclass` | the server's own catalogues | the root ports | the client sample (`migration-active-clients`); the store's name and number; an observation valid without a schema `[R PostgresRootSql.scala:25-34, 71-81]` | PostgreSQL shows a role only the sessions of roles whose privileges it has `[R PostgresRootBinding.scala:40-43]` |

### 1.3 Mechanisms that are not rows

- **One metadata unit at a time, in a database.** Every `Metadata.transaction` first takes
  `pg_advisory_xact_lock(714159263)` `[R Metadata.scala:57-63]`, reads included (`info`, `catalogue`, every
  credential check of `Accounts`). The admission of the quota and of the session limits relies on it and on nothing
  else: there is no constraint on the sum `[R Artifacts.scala:50-51]`. Held on PostgreSQL alone by
  `PostgresAdmissionSuite` (two managers admitted to exactly the quota-fitting subset, the per-user and the global
  session cap, a wait on the advisory lock observed)
  `[R manure/backend/src/test/scala/manure/PostgresAdmissionSuite.scala:194-216]`.
- **One artifact operation at a time, in a process.** `Artifacts.serialized` is a semaphore of one permit made in
  `Main` `[R Artifacts.scala:25]` `[R Main.scala:88]`. It spans operations of several transactions (the three of a
  publication, a deletion with its file cleanup). `snapshot`, `catalogue`, the account operations, a query and the
  worker do not take it `[R Artifacts.scala:75-80]`.
- **The root lease** is not a lease of the database. It is the process's claim on the payload root: the device and
  inode claimed in the network namespace and a lock on the root's inode, which excludes another process of the
  service on the same root and kernel `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:29-46, 55-64]`.
  Every unit of work runs inside `root.run`, which validates the root first `[R plugins/ManurePlugin.scala:15]`
  `[R Metadata.scala:59]`.
- **Clocks.** Expiry, activity and grant lifetimes are judged by the process's `DomainClock` `[R Artifacts.scala:9-12]`.
  The database clock is used twice: the receipt's `created_at` default, which nothing reads
  `[R PostgresRootSql.scala:21, 53]`, and the leases of the shared retrieval index.
- **Isolation.** No unit sets a level but `RootMigrationStore.snapshot` (`READ ONLY`, `REPEATABLE READ`)
  `[R PostgresRootBinding.scala:53-56]`. A query's unit runs without the metadata lock, at read committed, and
  therefore confirms every hit in the same unit before it delivers it `[R Search.scala:30-35, 156-160]`.
- **Admissions and timeouts.** One pool with a request and a background admission; the sweeper and the indexing
  worker use the background one `[R Metadata.scala:18-19]` `[R PostgresSearch.scala:50-52]`. The role's statement,
  lock and idle-in-transaction timeouts end a unit with an unclassified `JdbcFailure`, answered `503 unavailable`
  with `Retry-After: 5`, as every failure that is no `DomainError` and no `AccountFailure` is `[R Http.scala:129-135]`.
  A request is given up after `request_timeout_s` (30) with the same answer `[R Http.scala:923]`.
- **Results the database defines.** None that a client observes outside search: the catalogue's fold, order and
  cursor are the application's (`CataloguePolicy`, pinned to Unicode 16 independently of the JDK and of PostgreSQL)
  and PostgreSQL executes them over bytes `[R Catalogue.scala:9-12]`; `CatalogueContract` holds the SQL and
  `CataloguePolicy.select` equal on both stores. Search's lexical language and ranking are the shared index's and
  backend-defined (Q254); `SearchContract` asserts which artifacts are found and with what, never a score
  `[R manure/backend/README.md:284-285]`.

### 1.4 Operations as units of work today

"Gate" is the process semaphore; every `metadata.transaction` also holds the advisory lock. Files are the payload
root's (section 3.5 has the order and the crash windows).

| Operation | Units | In each unit, in order | Held by |
|---|---|---|---|
| A request's credential (`Accounts.bearer`, `browser`) `[R Http.scala:90-99]` `[R Auth.scala:180-181]` | 1, no gate | reconcile the declared directory against the files read now (one read while unchanged, else writes) `[R Auth.scala:93-96]`; the merged directory; the session or token | `AccountsContract`, `AccountHttpContract` (both stores) |
| `init` `[R Artifacts.scala:35-58]` | 1, gate | credential; quota sum; two session counts; **stage the tree and the sidecar on the root**; `put`; the external password | `ArtifactsContract:117` (exact reservations), `PostgresAdmissionSuite` |
| `putChunk` `[R Artifacts.scala:144-164]` | 1, gate | credential; the artifact; the receipts of the file; **write and sync the bytes** unless a valid receipt has them; `putReceipt`; `put` (the activity) | `ArtifactsContract:209` (the ACK follows file and parent `fsync` and the durable receipt), `:159` |
| `finish` `[R Artifacts.scala:195-221]` | 3 and file work between, gate | (1) credential, owner; (2) credential, owner, **hash the staged tree**, then `put` as publishing, or repair and commit the repair; publish on the root (sync, rename, sync); (3) `ready`: the artifact, `put` as ready, `clearReceipts` | `ArtifactsContract:189, 223, 239`, `AccountsContract:231` |
| `delete`, and each deletion of `sweep` `[R Artifacts.scala:128-133, 256-273]` | 1, gate; then the files | credential; the artifact; `delete` (index, grants, receipts, row); after the commit **remove the trees** | `ArtifactsContract:117, 304`, `PostgresAdmissionSuite:98, 152` |
| `patch`, `rotate` `[R Artifacts.scala:81-113]` | 1, gate | credential; artifact; revoke grants on a visibility change; `put`; password | `ArtifactsContract:82, 63, 258` |
| `createGrant`, `redeem`, `unlock` `[R Artifacts.scala:279-310]` | 1, gate | artifact; the grant; `putContent`, `trimContent` | `ArtifactsContract:258, 276, 290` |
| `info`, `downloadable`, `status`, `externalPassword`, `externalInfo`, `contentInfo`, `openContent` `[R Artifacts.scala:59-74, 117-143, 329-356]` | 1, gate | credential or grant; the artifact; for a file, **open it on the root** inside the unit | `ArtifactsContract:133, 320`, `HttpContract` |
| `snapshot`, `catalogue` `[R Artifacts.scala:75-80]` | 1, no gate | credential; one page | `CatalogueContract` (both stores), `PostgresAdmissionSuite:264` |
| Sign-in, sign-out, token issue and revocation, the imperative dispatcher `[R Auth.scala:185-231, 247-258]` | 1 for each unit of the operation, no gate | the account library's calls, and `revokeCredential` in the same unit | `AccountsContract`, `AccountHttpContract` |
| A query `[R Search.scala:137-172]` | 2 of `SearchStore`, no gate, no metadata lock | (1) credential; (2) credential, `index.search`, for each hit the credential again, `visible`, the snapshot | `SearchContract`, `IndexingPreferenceSearchContract` |
| The indexing worker | the shared worker's units over `SearchStore.indexing` | claim, accept, publish, renew | the retrieval contracts (three stores already, the plan's S2-R) |
| `sweep` `[R Artifacts.scala:256-273]` | per page 1 read, per expired artifact 1 with the gate, then `sweepGrants`, then `cleanupOrphans` | as named | `ArtifactsContract:304` |
| `cleanupOrphans` `[R Artifacts.scala:243-253]` | 1, gate | every artifact id, page by page; then **remove every tree of the root that no id names**, inside the unit | `RuntimeContract:66, 102` |
| Start-up `[R Main.scala:108-155]` | `observe`; the root verified outside the store; `migrate`; `initialize` (adopt, compare); `accounts.initialize`; `reconcile` (pages, a unit an unfinished artifact); `reproject` (1 000 artifacts a unit) | | `RootBindingContract`, `RootBindingPolicyContract`, `RuntimeContract`, `RootMigrationContract` (both stores) |
| `plan-root-identity`, `migrate-root-identity` `[R RootIdentityMigration.scala:32-60, 109-147]` | `snapshot`, `read`; `exclusive` (begin), the marker file on the root, `exclusive` (finish) | each unit begins with the client sample and the view | `RootMigrationContract`, `RootBindingContract:142-256` |

### 1.5 Where business logic still sees PostgreSQL (rule R1)

No port trait names a `java.sql` type `[R Metadata.scala:16-49]` `[R Search.scala:29-67]` `[R RootBindingStore.scala:24-126]`
`[R Auth.scala:118-136]`. What remains:

1. `Metadata.scala` and `Auth.scala` hold the ports and their PostgreSQL adapters in one file, so the files that
   define `Metadata` and `AuthTxn` import `java.sql` and `AccountSql` `[R Metadata.scala:4]` `[R Auth.scala:6, 9]`;
   `JdbcTransactions` is declared beside `Metadata` `[R Metadata.scala:51-54]`.
2. `Metadata`'s Scaladoc names the lock order with the advisory lock and row locks (the engine design's P13)
   `[R Metadata.scala:8-12]`; `Artifacts`' names PostgreSQL's locks `[R Artifacts.scala:18-21]`.
3. `RootMigrationDatabase(url, user, name, oid)` and the plan's JSON member `oid` `[R RootMigrationPlan.scala:10, 36]`;
   the port's text already says "the name and the number the store has for itself" `[R RootBindingStore.scala:68-72]`.
4. `RootMigrationStore`'s client sample is worded for a server that has connections `[R RootBindingStore.scala:79-85]`.
5. `Config.database: JdbcConfig` is required: `Config.load` fails without the section `[R Config.scala:161-169]`.
6. `RuntimeServices` hands `database: JdbcTransactions` and `postgres: PostgresSearch` to the suites
   `[R plugins/ManurePlugin.scala:22-24]`; `BackendFixture` carries both as options `[R manure/backend/src/test/scala/manure/BackendFixture.scala:39-42]`.
7. `CatalogueProjection`, `ArtifactMetadataProjection` and `ExternalPasswords` are PostgreSQL migrations and
   statements under names of the domain `[R CatalogueProjection.scala:13-21]`.
8. `AuthTxn` is Manure's own account port, implemented on PostgreSQL by the library's building blocks directly and
   in memory by hand; the library's own port (`AccountStore`) has neither `reconcile` alone nor `live`
   `[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:126-155]`
   `[R shared/service-auth/src/main/scala/ponygirls/auth/Accounts.scala:89, 179]`.

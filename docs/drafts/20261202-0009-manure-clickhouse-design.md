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

**Round 4** (2026-12-02, after the third review; by another author than rounds 1 to 3). What changed, and why:

- *The root monitor (the review's blocker).* The inventory had `root.run` as a validation. It is a monitor of the
  process inside which every unit body runs, and the design counted on reading units beside each other that it would
  not have had. Now: what the monitor serialises today, read again in the code (1.3); what else orders work in a
  process, searched for (1.3); what a unit on the engine holds of it, as two kinds of the lease chosen with the store,
  measured both ways `[O 04]` `[O 05]` (2.2); the waits inside a unit's bound (2.6); N1 (3.1); the query (section 4);
  the on-demand check (5.4); the figures of 6.2 and 6.3; a slice of its own for the lease (S2-ML) and a ClickHouse-only
  case of S2-M2 (section 9); and the owner's question, Q-M3, reworked, since the choice changes the mechanism of root
  safety.
- *Corrected, where the earlier text and the code differ.* Not every unit of work runs inside `root.run`: the ledger's
  transaction and the root commands' units do not (1.3). A unit of a process that waits for another waits at the
  monitor, inside the callback and with a connection, not at the advisory lock (1.3, Q-M3). The order in which a unit
  takes the gate and the lease is the reverse of `Metadata`'s Scaladoc (1.3).
- *Advisories of the third review.* What S2-M2 builds of the search and what it leaves to S2-M3, with `due`; the
  go-back command's cases in S2-M6 (section 9). A root that both stores come to bind without the tool, and the
  refusal that covers it (7.1, 8.2, Q-M4).
- *A new question*, Q-M9: a declared sign-in reconciles the declared directory in a unit that is then rolled back
  (found by another slice).

**Round 5** (2026-12-02, the seven advisories of the review that approved round 4). What changed, and why:

- *The gate in the figures.* Experiment 04's parts A to C have no gate, so what they show beside a chunk holds for
  units without it; a file request shares the gate with a chunk and alternates with it. Measured as part D
  `[O 04 D]` and said wherever the figures are quoted (0, 2.2, 6.2, 6.3, Q-M2, Q-M3). The three sentences on how long
  PostgreSQL holds the monitor say "of statements, its file work beside".
- *The shared kind's validation takes no monitor* (2.2), since today's is made inside the directory's, which a
  directory operation holds for as long as it lasts; and the cleaner's pass over `live/`, which grows with the square
  of the artifacts, is in 2.6, 6.2 and the findings of section 0.
- *A body may enter the lease again*, also while a `close` waits (2.2, S2-ML); N1 and 1.4 say which units are not
  inside the lease.
- *The questions' cells*: Q-M3 (c) with the change of `Search.scala` it needs and (d) with the gain that was not
  measured; Q-M2 (b) without a dependency on Q-M3; Q-M4 with the refusal's own cost and the case it does not cover
  (an earlier build that adopts for PostgreSQL); Q-M9 with where each number comes from; each row readable alone.
- *The plan*: a case of S2-M2 that replaces the root while a writing unit is inside `work`; G3+'s trace against
  Q-M9 (b); `RootDirectories` and the wiring are S2-PM's, so that S2-ML touches `manure/server` alone (section 9).

## 0. Summary

**Verdict.**

1. Manure fits the engine better than the other three services: every unit of work of `Metadata` already runs alone,
   in a process by the root lease's monitor, which admits one unit body at a time (and one artifact operation at a
   time by a gate of one permit), and in a database by one advisory lock
   `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:37-40]`
   `[R manure/backend/src/main/scala/manure/Main.scala:88]`
   `[R manure/backend/src/main/scala/manure/Metadata.scala:61]`, which is what the engine's one writer queue gives.
   Nothing of Manure's own rows needs a wait between processes, the database's clock or a lease of the store
   (the shared index's claims have theirs).
2. It does not fit as its ports stand, in one respect that decides everything else: **there is no unit that only
   reads**. Every authenticated request, every file of a hosted directory and every catalogue page is a `transaction`
   that may write, so on the engine each would pass through the writer queue at 15 to 75 ms. The first slice (S2-PM,
   section 2) adds read entries to `Metadata` and `SearchStore`, with the one thing that makes Manure's reads writes
   today, the reconciliation of the declared directory inside every credential check, split into a read (`reconciled`)
   and the write it falls back to. **And there are no units beside each other in a process**: every unit body, of every
   port, runs inside the one monitor of the root lease (1.3). PostgreSQL's bodies hold it for under a millisecond of
   statements `[O 05]`, their file work beside. On the engine every statement of a unit after its opening read would be
   made inside it: eight units that read at once then make 32 units a second where they make 233 with the lease held
   shared, a chunk's unit beside them 3.2 a second and not 12.3, and one read of 3.5 s stops every other unit for 3.5 s
   `[O 04]`. Those are units without the gate (a request's credential, the catalogue, a query). A file request shares
   the gate with a chunk: with the gate's two sides a writer beside eight threads of file requests makes 7.4 chunks a
   second and the readers 60 units, each 127 ms from asking; with the monitor and one permit 2.7 and 21, each 363 ms
   `[O 04 D]`. So the lease, as the gate, gets a kind chosen with the store (2.2): one file of `manure/server`, the
   mechanism of root safety, and therefore the owner's decision (Q-M3). PostgreSQL keeps the monitor.
3. Four sentences cannot be kept as written (section 2.7): the client sample of the root migration (P6: ClickHouse
   shows no connected clients to a service's user `[O 01 C]`), `exclusive`'s "another unit waits", the lock order in
   `Metadata`'s Scaladoc (P13), and "one such run at a time" of the schema bootstrap. Each has a proposal that
   PostgreSQL keeps with the statements it has.
4. The payload coupling carries over unchanged (section 3.5): the protocol's order (files first, then the block;
   delete the row first, then the files) and its cleaner (`cleanupOrphans`) rely on three things the engine gives:
   a block is whole or absent, a unit that writes is ordered after every commit in doubt, and `work` runs once.
   One window is new, a block of a process that died landing after the next start's cleaner, and a start closes
   it by committing one row before it recovers.
5. The dominant cost is the upload path: one writing unit for each chunk, 7 to 12 statements as the engine is built, so
   8 to 16 chunks a second for the whole service while nothing else is in the queue (14.5 observed for a unit of eight
   statements; 12.3 beside eight units that read without the gate `[O 04 B]`; 7.4 beside eight threads of file requests,
   which alternate with chunks at the gate `[O 04 D]`), two to four minutes of queue time for an artifact of 2 GiB where
   PostgreSQL's transactions take some tens of seconds `[I]` (section 6). With `embedding` the worker's poll is in the
   queue too: a tenth of it at 10 000 artifacts and a poll each second (Q-M8). The catalogue's selection becomes one
   statement at a snapshot that reads every listed artifact: 9 to 15 ms at 1 000 artifacts, 40 to 70 ms at 10 000
   `[O 02 B]`. The page as the port returns it also reads its artifacts whole: inferred at 3.4 s for 201 artifacts as
   the engine is built, tens of milliseconds with X2 (6.3).
6. A cut-over needs one thing Haystack's did not (section 8): after it, a start on the *old* store would remove
   from the payload root every artifact uploaded since, because the cleaner removes every tree its store does not
   name `[R manure/backend/src/main/scala/manure/Payloads.scala:147-150]`. The tool therefore retires the source,
   by a row of the migration ledger, which every build refuses before it recovers anything, earlier builds
   included (question Q-M4). A switch of `storage` made by hand, without the tool, is refused where it would bind the
   root to a second store (7.1).
7. Two bounds of the engine that PostgreSQL does not have shape the rest (2.5, 2.6): a unit ends within 60 s and
   changes at most about a million row versions. Three of Manure's units ask the store once for each file of a
   manifest or read every artifact whole (a repair, `status`, the cleaner); the sweeper opens a unit for every
   stored artifact every five minutes, which on the engine is 3 minutes of the queue at 10 000 artifacts
   `[O 03 B]`; and four removals grow under no limit of the configuration (a credential's grants among them:
   unbounded, a sign-out could be refused and the credential stay live). So the adapter reads an artifact's
   receipts once in a unit, the port gains a read of the ids alone and one of the ids that may be due, the removals
   proceed in parts, and a start passes by an upload whose repair is too long instead of ending.

**What must change in the ports first** (slice S2-PM; PostgreSQL's statements unchanged, shown by a trace):
`Metadata.read` over `MetadataReads`, `SearchStore.read` over `SearchReads`, `AuthReads.reconciled`, a read of the ids
alone and one of the ids that may be due; the store's failure classes and what each route and a start answer; exclusion
stated as its effect; the root migration's client sample replaced by a guard on the binding; bounds on a unit, with the
four removals that no limit bounds in parts (`sweepGrants`, `revokeCredential`, `revokeArtifact`, `delete`); the kinds
of the process's two exclusions, the gate and the root lease, chosen by the wiring (readers together on a store that
reads at snapshots; the lease's kind is a slice of its own in `manure/server`, S2-ML, if Q-M3 is answered so). Manure's
account port (`AuthTxn`) must be served by the account library on three stores before the storage slice: that is slice
G3 of the plan, widened (section 9).

**Findings that are not about ClickHouse** (each read in the code; none changed):

- One unit body runs at a time in a process, the bodies outside the gate included (credential checks, the catalogue,
  queries, the indexing worker): all run inside the root lease's monitor, entered inside the JDBC callback, so a
  unit that waits for another holds a pooled connection meanwhile (1.3). A body is 0.4 to 0.8 ms of statements
  `[O 05]`; the file work inside units (a staged tree's hash) and between them (`publish`, a deletion's trees) holds
  every other unit for as long as it lasts.
- The cleaner's pass over `live/` looks every entry up in the kept ids one by one, in one hold of the directory's
  monitor inside the cleaner's transaction: about n²/2 comparisons for n artifacts, at every start and every sweep
  `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:275-291]`
  `[R manure/backend/src/main/scala/manure/Payloads.scala:147-150]`. Tenths of a second at 10 000 artifacts and tens
  of seconds at 100 000 by arithmetic, not measured; every unit of the process waits meanwhile, and past the
  idle-in-transaction timeout the transaction is ended (2.6). A defect at such sizes, for the owner.
- A declared sign-in that is the first to meet a changed configuration reconciles the declared directory in a unit
  that is then rolled back, and again in the unit that decides (on the integration branch, since the password
  derivations left the units; Q-M9).

- A file request of a hosted artifact reads the artifact's whole manifest, up to 10 000 entries, and decodes it
  `[R manure/backend/src/main/scala/manure/Artifacts.scala:343-345]`
  `[R manure/backend/src/main/scala/manure/Payloads.scala:151-156]`.
- File work runs inside open transactions: the staging of a manifest's directories with their `fsync`s (`init`),
  the hash of the whole staged tree (`finish`), the removal of orphan trees (`cleanupOrphans`)
  `[R manure/backend/src/main/scala/manure/Artifacts.scala:52, 206, 252]`. PostgreSQL bounds each such pause by the
  role's idle-in-transaction timeout, 30 s by the modules' default `[R nix/lib/jdbc-limits-options.nix:1]`; the
  engine bounds the whole unit at 60 s `[R shared/clickhouse-runtime/README.md:52]`. Section 2.6 says where the two
  bounds differ.
- A pass of the sweeper ends at the first deletion that fails, before the grants' sweep and the cleaner, and the
  next pass begins with the same artifact `[R manure/backend/src/main/scala/manure/Artifacts.scala:256-273]`.
- A database restored from a backup onto a root that has changed since loses, at its first start, every artifact
  the backup does not name: the cleaner removes them (section 8.2).
- `revokeCredential` deletes by `user_id` and `token_id`, which no index covers: a scan of both grant tables at each
  sign-in that replaces a session, sign-out and token revocation
  `[R manure/backend/src/main/scala/manure/Metadata.scala:231-233]`
  `[R manure/backend/src/main/resources/001_metadata.sql:45-48]`.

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
  worker do not take it `[R Artifacts.scala:75-80]`; their bodies are serialised all the same, by the next item.
- **The root lease** is not a lease of the database. It is the process's claim on the payload root: the device and
  inode claimed in the network namespace and a lock on the root's inode, which excludes another process of the service
  on the same root and kernel `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:29-46, 55-64]`.
  One lease serves the process `[R RootDirectories.scala:23-24]` `[R Main.scala:95]`.
- **One unit body at a time, in a process: the root monitor.** `RootLease.run` is not only a validation. It runs its
  body inside the lease's own monitor and, inside that, the directory's, after `checked()` (the directory is open and
  the configured path still names the claimed inode)
  `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:37-40, 99-105, 337-341]`: "All root work is
  serialized" `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:376-379]`. What runs inside it
  today:
  - the callback of every transaction of the service's `JdbcTransactions` `[R plugins/ManurePlugin.scala:14-16]`: so
    every unit of `Metadata`, which enters it a second time (the monitor is re-entrant) `[R Metadata.scala:58-63]`;
    every unit of `SearchStore`, which is a query's two (the second names `root.run` itself `[R Search.scala:152]`),
    the worker's `[R PostgresSearch.scala:48-52]` and each step of `reproject` `[R PostgresSearch.scala:53-63]`; and
    `observe` and `initialize` of the binding `[R PostgresRootBinding.scala:24-31]`;
  - file work outside units, through `Artifacts.blocking` `[R Artifacts.scala:26]`: `publish`, `forceLive`, the
    hashes of `recover`, a deletion's `cleanup`, `cleanupStage`, `payloads.initialize`
    `[R Artifacts.scala:34, 132, 182-187, 216-218, 231-235, 265]`;
  - in memory, every unit of either port: `MemoryStore.unit` is `synchronized` on the store and inside that runs in
    `root.run`, and `rootUnit` likewise `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:52-59, 63-71]`.

  So on both stores one unit body runs at a time in a process, the ungated ones included: every credential check,
  `catalogue`, `snapshot`, the account operations, both units of a query, the worker's and the sweeper's units. The
  code base names it: "the shared JVM root monitor"
  `[R manure/backend/src/test/scala/manure/PostgresAdmissionSuite.scala:16-20]`, "the root lease, an in-process
  monitor" `[R manure/backend/src/test/scala/manure/AccountHttpContract.scala:124-126]`, and a model call must not
  hold "the authoritative transaction/root monitor" `[R manure/tests/test_target_search.py:121]`.

  *Where a unit waits, on PostgreSQL.* The monitor is entered inside the JDBC callback: after the gate (for a gated
  operation), the pool's admission and a connection, before the unit's first statement, which for `Metadata` is the
  advisory lock; and it is left before `COMMIT`
  `[R shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcDatabase.scala:17-18]`
  `[R shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcTransactionEngine.scala:113-117]`. A unit that waits
  for another unit of its process therefore waits at the monitor, holding a connection, before its first statement;
  the advisory lock is waited for only while the unit before commits, and between processes. (`Metadata`'s Scaladoc
  gives the order as root lease, then process exclusion `[R Metadata.scala:10-12]`; the code takes the gate first.)

  *How long a body holds it.* The statements of a file request's unit (the lock, the fingerprints, the artifact, a
  grant) take 0.36 ms and those of a chunk's unit 0.79 ms on a PostgreSQL of this host; eight clients make no more
  units than one, since the advisory lock admits one transaction at a time `[O 05]`. Beside the statements a body
  holds it for its file work: a chunk's write and sync, the staging at `init`, the hash of the whole staged tree in
  `finish`, the cleaner's removals (2.6), and between units `publish` and a deletion's trees. Not measured.

  *What is not inside it.* `migrate` (the ledger's transaction; the lease is validated just before it
  `[R Main.scala:138]`); the units of the root commands, which validate their lease inside the unit and hold nothing
  across it `[R PostgresRootBinding.scala:37-38]` `[R RootIdentityMigration.scala:62]`; the bytes of a download, which
  are read through the file's own monitor `[R Http.scala:499-508]` (closing the file takes the directory's monitor to
  count the handle down, so a download's end waits for the body in progress
  `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:228, 473-478]`); the model's calls; the
  reading of the declared files before the account dispatcher's units `[R Auth.scala:251]`.
- **What else orders work in a process.** Searched for after the monitor had been missed (`synchronized`, semaphores,
  locks, executors, `evalOn`, every caller of `root.run`, in the main sources of `manure/server` and `manure/backend`
  and in the shared modules a unit passes through; the output is kept with the evidence, section 13). Found, beside what
  this section already names: each directory operation is `synchronized` on the directory and validates for itself, each
  file operation on its file `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:204-221, 444-478]`;
  the credential gate admits two password sign-ins at a time and sixteen waiting
  `[R shared/service-auth/src/main/scala/ponygirls/auth/AttemptLimiter.scala:140-157]` `[R Auth.scala:269-270]`; the
  attempt limiter and the routes' throttle are synchronized maps `[R Http.scala:16-26]`; requests are admitted up to
  `max_connections`, through the end of their response `[R Main.scala:171-177]`; the model client admits `maxConcurrent`
  calls `[R shared/model-http/src/main/scala/ponygirls/retrieval/ModelHttp.scala:125-130]`; the sweeper and the worker
  are one fibre each `[R Main.scala:166-167, 185]`. None of these is the store's, and each carries over as it is.
  Nothing more: no executor of one thread, no `evalOn`, no other lock or semaphore.
- **Clocks.** Expiry, activity and grant lifetimes are judged by the process's `DomainClock` `[R Artifacts.scala:9-12]`.
  The database clock is used twice: the receipt's `created_at` default, which nothing reads
  `[R PostgresRootSql.scala:21, 53]`, and the leases of the shared retrieval index.
- **Isolation.** No unit sets a level but `RootMigrationStore.snapshot` (`READ ONLY`, `REPEATABLE READ`)
  `[R PostgresRootBinding.scala:53-56]`. A query's unit runs without the metadata lock, at read committed, and
  therefore confirms every hit in the same unit before it delivers it `[R Search.scala:30-35, 156-160]`.
- **The binding's exclusion.** `RootMigrationStore.exclusive` takes `LOCK TABLE manure.root_owner IN ACCESS EXCLUSIVE
  MODE` first and waits for it at most the role's lock timeout `[R PostgresRootSql.scala:90]`
  `[R PostgresRootBinding.scala:44-46]`: a second such unit, and every other transaction's read of the binding, waits
  meanwhile.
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
  `[R manure/backend/README.md:287-288]`.

### 1.4 Operations as units of work today

"Gate" is the process semaphore; every `metadata.transaction` also holds the advisory lock, and every unit body of
`Metadata` and of `SearchStore`, with the gate or without, runs inside the root monitor; `migrate` and the units of the
root commands (the last row) do not (1.3). Files are the payload root's (section 3.5 has the order and the crash
windows).

| Operation | Units | In each unit, in order | Held by |
|---|---|---|---|
| A request's credential (`Accounts.bearer`, `browser`) `[R Http.scala:90-99]` `[R Auth.scala:180-181]` | 1, no gate | reconcile the declared directory against the files read now (one read while unchanged, else writes) `[R Auth.scala:93-96]`; the merged directory; the session or token | `AccountsContract`, `AccountHttpContract` (both stores) |
| `init` `[R Artifacts.scala:35-58]` | 1, gate | credential; quota sum; two session counts; **stage the tree and the sidecar on the root**; `put`; the external password | `ArtifactsContract:117` (exact reservations), `PostgresAdmissionSuite` |
| `putChunk` `[R Artifacts.scala:144-164]` | 1, gate | credential; the artifact; the receipts of the file; **write and sync the bytes** unless a valid receipt has them; `putReceipt`; `put` (the activity) | `ArtifactsContract:209` (the ACK follows file and parent `fsync` and the durable receipt), `:159` |
| `finish` `[R Artifacts.scala:195-221]` | 3 and file work between, gate | (1) credential, owner; (2) credential, owner, **hash the staged tree**, then `put` as publishing, or repair and commit the repair; publish on the root (sync, rename, sync); (3) `ready`: the artifact, `put` as ready, `clearReceipts` | `ArtifactsContract:189, 223, 239`, `AccountsContract:231` |
| `delete`, and each deletion of `sweep` `[R Artifacts.scala:128-133, 256-273]` | 1, gate; then the files | credential; the artifact; `delete` (index, grants, receipts, row); after the commit **remove the trees** | `ArtifactsContract:117, 304`, `PostgresAdmissionSuite:98, 152` |
| `patch`, `rotate` `[R Artifacts.scala:81-113]` | 1, gate | credential; artifact; revoke grants on a visibility change; `put`; password | `ArtifactsContract:82, 63, 258` |
| `createGrant`, `redeem`, `unlock` `[R Artifacts.scala:279-310]` | 1, gate | artifact; the grant; `putContent`, `trimContent` | `ArtifactsContract:258, 276, 290` |
| The logout of a bearer token, `logoutContent` `[R Artifacts.scala:311-312]` | 1, gate | `revokeCredential` (every grant the token made); `deleteContent` | `ArtifactsContract:290` |
| `info`, `downloadable`, `status`, `externalPassword`, `externalInfo`, `contentInfo`, `openContent` `[R Artifacts.scala:59-74, 117-143, 329-356]` | 1, gate | credential or grant; the artifact; for a file, **open it on the root** inside the unit | `ArtifactsContract:133, 320`, `HttpContract` |
| `snapshot`, `catalogue` `[R Artifacts.scala:75-80]` | 1, no gate | credential; one page | `CatalogueContract` (both stores), `PostgresAdmissionSuite:264` |
| Sign-in, sign-out, token issue and revocation, the imperative dispatcher `[R Auth.scala:185-231, 247-258]` | 1 for each unit of the operation, no gate | the account library's calls, and `revokeCredential` in the same unit | `AccountsContract`, `AccountHttpContract` |
| A query `[R Search.scala:137-172]` | 2 of `SearchStore`, no gate, no metadata lock | (1) credential; (2) credential, `index.search`, for each hit the credential again, `visible`, the snapshot | `SearchContract`, `IndexingPreferenceSearchContract` |
| The indexing worker | the shared worker's units over `SearchStore.indexing` | claim, accept, publish, renew | the retrieval contracts (three stores already, the plan's S2-R) |
| `sweep` `[R Artifacts.scala:256-273]` | for each page of 1 000 one read of whole artifacts; **for each stored artifact of the page one unit with the gate**; then `sweepGrants`; then `cleanupOrphans` | the artifact's unit reads it again and deletes it when it is expired, or an upload idle for longer than `incomplete_session_ttl_s` `[R Artifacts.scala:259-264]` | `ArtifactsContract:304`; the re-read inside the unit by `PostgresAdmissionSuite:98, 152` |
| `cleanupOrphans` `[R Artifacts.scala:243-253]` | 1, gate | every artifact id, page by page; then **remove every tree of the root that no id names**, inside the unit | `RuntimeContract:66, 102` |
| Start-up `[R Main.scala:108-155]` | `observe`; the root verified outside the store; `migrate`; `initialize` (adopt, compare); `accounts.initialize`; `reconcile` (pages, a unit an unfinished artifact); `reproject` (1 000 artifacts a unit) | | `RootBindingContract`, `RootBindingPolicyContract`, `RuntimeContract`, `RootMigrationContract` (both stores) |
| `plan-root-identity`, `migrate-root-identity` `[R RootIdentityMigration.scala:32-60, 109-147]` | `snapshot`, `read`; `exclusive` (begin), the marker file on the root, `exclusive` (finish) | each unit begins with the client sample and the view | `RootMigrationContract`, `RootBindingContract:142-256` |

### 1.5 Where business logic still sees PostgreSQL (rule R1)

No port trait names a `java.sql` type `[R Metadata.scala:16-49]` `[R Search.scala:29-67]`
`[R RootBindingStore.scala:24-126]` `[R Auth.scala:118-136]`. What remains:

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
   `[R plugins/ManurePlugin.scala:22-24]`; `BackendFixture` carries both as options
   `[R manure/backend/src/test/scala/manure/BackendFixture.scala:39-42]`.
7. `CatalogueProjection`, `ArtifactMetadataProjection` and `ExternalPasswords` are PostgreSQL migrations and
   statements under names of the domain `[R CatalogueProjection.scala:13-21]`.
8. `AuthTxn` is Manure's own account port, implemented on PostgreSQL by the library's building blocks directly and
   in memory by hand; the library's own port (`AccountStore`) has neither `reconcile` alone nor `live`
   `[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:138-166]`
   `[R shared/service-auth/src/main/scala/ponygirls/auth/Accounts.scala:89, 179]`.

### 1.6 What is about PostgreSQL itself, and stays there

| What | Its subject | With a ClickHouse store |
|---|---|---|
| `manure/scripts/check-legacy-free.sql`, which the operator runs with `psql`, and `LegacyFreeCheckSuite` | rows of an earlier form in the shared retrieval registry of a PostgreSQL database `[R manure/scripts/check-legacy-free.sql:1-7]` | does not apply and gets no counterpart: a ClickHouse store is laid out by this binary or filled by the migration tool, which refuses a source that is not current (section 8) |
| `WideAudienceAuditSuite` | PostgreSQL's index-row limit, the runtime role's privileges and audience rows of an earlier form, written with SQL `[R manure/backend/src/test/scala/manure/WideAudienceAuditSuite.scala:13-19]` | stays PostgreSQL's; what a wide manager id means for search on any store is a case of `SearchContract`, which gains its ClickHouse leg |
| `PoolWiringSuite` | the pool and its two admissions through the production graph `[R manure/backend/src/test/scala/manure/PoolWiringSuite.scala:21-25]` | stays PostgreSQL's; its counterpart is a ClickHouse-only case of S2-M4: the worker and the sweeper in the one queue, a request answered `503` with `Retry-After` while the server is away |
| `PostgresAdmissionSuite` | the advisory lock, concurrent admissions, the runtime role's privileges, the catalogue's SQL | stays PostgreSQL's; S2-M2's ClickHouse-only cases hold the same guarantees with two engines on one database |
| `AcquisitionFailureSuite` | a backend ended after the file was opened and before the commit: the file is closed `[R manure/backend/src/test/scala/manure/AcquisitionFailureSuite.scala:15-17]` | stays PostgreSQL's; its counterpart is a ClickHouse-only case of S2-M2 (a unit that fails, and a caller cancelled, after `work` opened the file) |
| `WiringDiagnosticSuite`, `CheckConfigSuite` | the real process's start and its failure lines; `check-config` | gain ClickHouse cases in S2-M4 |
| The cases that only `AccountHttpPostgresSuite`, `IndexingPreferenceSearchPostgresSuite`, `RootMigrationPostgresSuite` and `RuntimePostgresSuite` have | statements, commits and locks; rows of an earlier form; the receipt's trigger; the ledger and earlier schemas `[R manure/backend/README.md:288-292]` | stay PostgreSQL's |

## 2. The port changes for a second store (the specification of slice S2-PM)

Rule of the slice, as for S2-P and S2-PB `[R docs/drafts/20261130-2100-ports-for-second-store.md:9-10]`: a sentence may
become weaker than PostgreSQL gives and never stronger; PostgreSQL's SQL, transactions, log lines and answers do not
change (2.8 says what a trace must show). No ClickHouse code. The rows of the engine design's section 6 that name a
port of Manure are P1, P2, P3, P4, P5, P6, P13, P18, P19 and P20
`[R docs/drafts/20261130-1730-clickhouse-storage-design.md:695-716]`;
P10 holds as for every port; P7 was settled for Manure's values by S2-P
`[R docs/drafts/20261130-2100-ports-for-second-store.md:139-143]`; P17's sentences are the account library's and were
restated there.

### 2.1 The store's failures, and what each caller does (P1)

**Sentence, for `Metadata`, `SearchStore`, `RootBindingStore` and `RootMigrationStore`, in S2-P's words**: a unit
fails with what `work` threw, and then nothing of it exists; a store may bound how long a unit lasts and how much it
changes (`unit-too-long`, `unit-too-large`) and may fail a unit because another writer committed first
(`conflict-with-writer`): nothing of such a unit exists; any other failure of the store leaves the outcome unknown,
the whole unit or nothing; `outcome-unknown` is the code of a store that knows it could not tell. Before:
`Metadata` is silent on a store that fails `[R Metadata.scala:8-14]`; `SearchStore` says "durable together when its
effect succeeds, or not at all" `[R Search.scala:24-25]`, which PostgreSQL does not give when a `COMMIT` loses its
answer `[R docs/drafts/20261130-2100-ports-for-second-store.md:109]`; `RootMigrationStore` already says that a failed
commit leaves the outcome unknown and the command is replayed `[R RootBindingStore.scala:95-97]`. PostgreSQL and the
memory store raise none of the classes. The engine passes its four classes through; `store-unavailable` has no
class and is taken for an unknown outcome `[R shared/clickhouse-runtime/README.md:79-99]`.

`StorageWiring.failure` (which failures are the store's own, for the start line's stage) becomes the wiring's answer
for the selected store: `JdbcFailure` as today, and for the engine `StorageFailure`, `ClickHouseFailure` and
`RuntimeFailure` `[R plugins/ManurePlugin.scala:42]`.

Every caller of Manure already has one path for a failure of the store, and it is the right one for all four
classes, so the slice adds no path; it pins the paths by cases that fail a unit with each class, as S2-P did.

| Caller | Today, for any failure that is no refusal | The four classes |
|---|---|---|
| The routes (`Http.failure`) | `503` `unavailable`, `Retry-After: 5` `[R Http.scala:129-135]` | the same for all four. `unit-too-large` is not given a final answer: no request can reach the bound once the limits are checked at start (2.5), so it says that a bound is wrong, as in Blabber `[R docs/drafts/20261130-2100-ports-for-second-store.md:371-373]` |
| The account plane | `503` with the protocol's `Retry-After` `[R Http.scala:155-157]` | the same |
| Operations of several units (`finish`, `delete`, a sweep's deletion) | a unit that fails leaves the state its crash window defines: `publishing` is recovered by the next `finish` or start, a deleted row's trees by `cleanupOrphans` (section 3.5) | the same; nothing is made again in place |
| The sweeper | the pass ends, the next one starts after `sweep_interval_s` `[R Main.scala:166]` | the same |
| Start-up | the start ends with one line naming the stage and a code `[R Main.scala:54-63]` | the same; the code is the class's (`StartFailure` knows the four since S2-P). `conflict-with-writer` in `schema` or in the unit of the binding means another process started at the same moment: the supervisor's next start finds the work done (P18). One exception: an upload whose repair fails `unit-too-long` is passed by and the start goes on (2.6) |
| The indexing worker | the shared `IndexingWorker` | as S2-P left it: a refused unit of a claimed job is made again at once `[R docs/drafts/20261130-2100-ports-for-second-store.md:42-58]` |
| The root commands | replayed by the operator with the same plan | the same: every state a unit can have left accepts the plan `[R RootBindingStore.scala:95-97]` |

What a client makes again after `503`, and why each is safe on a store that says `outcome-unknown` more often than
PostgreSQL loses a `COMMIT`'s answer (read in `Artifacts`; nothing changes):

| Operation sent again | If the first one did commit |
|---|---|
| `init` | a second artifact with another id; the first stays an upload nobody continues and leaves with `incomplete_session_ttl_s`, its reservation with it `[R Artifacts.scala:55-56, 262]` |
| `putChunk` | the receipt exists with the same length and hash: acknowledged again without a write `[R Artifacts.scala:155-161]` |
| `finish` | `ready` answers the artifact; `publishing` is recovered and answered `state-conflict` once `[R Artifacts.scala:199-201]` |
| `delete` | `not-found` |
| `patch`, `rotate`, `unlock`, `redeem`, a token issue | the change is made twice or the secret of the first answer is lost: a second password or grant is issued, the first ends by rotation, trim or expiry |

### 2.2 Units of work that only read (P3)

**Why Manure's reads are writes today.** Every credential check goes through `Auth.current`, which first reconciles
the stored fingerprints of the declared directory with the hash files as they are now, so that a rotated or removed
file ends its sessions before they are honoured `[R Auth.scala:53-55, 93-96]`. Unchanged, the reconciliation is one
read (`SELECT * FROM ponygirls_account_users`) and nothing else
`[R shared/service-auth/src/main/scala/ponygirls/auth/Accounts.scala:89-96]`
`[R shared/service-auth/src/main/scala/ponygirls/auth/AccountSql.scala:55]`; changed, it writes. So no unit that
checks a credential is provably a read, which is every unit but a public file's.

**The entries.**

```scala
trait Metadata:
  def transaction[A](body: MetadataTxn => A): IO[A]
  def read[A](body: MetadataReads => A): IO[A]
trait MetadataReads:              // accounts: AuthReads; artifact, artifacts, ids, due, catalogue, externalPassword,
                                  // reservation, sessions, receipts, oneTime, content
trait MetadataTxn extends MetadataReads   // accounts: AuthTxn; every call that writes
trait AuthReads:                  // reconciled, directory, browser, bearer, live, tokens
trait AuthTxn extends AuthReads   // initialize, reconcile, installDeclared, imperative, indexingPreferences,
                                  // loginReplacing, logout, issue, revoke
trait SearchStore:
  def transaction[A](body: SearchTxn => A): IO[A]
  def read[A](body: SearchReads => A): IO[A]
trait SearchReads:                // accounts: AuthReads; index: RetrievalReads; snapshot, snapshots
trait SearchTxn extends SearchReads       // index: RetrievalUnit; keepSnapshot, replaceSnapshot
```

`AuthReads.reconciled(users): Boolean`: whether the stored fingerprints are those of `users`. In a view of a unit
that may write it brings them there first and answers true (it is `reconcile`). `Auth.current` asks it in both kinds
of unit and raises `DirectoryChanged` on false; the callers' one helper runs the same work again as a `transaction`,
where it cannot be false. `work` still runs once in each unit, and a credential is checked before any file is
opened `[R Artifacts.scala:343-345]`, so nothing is left behind by the first run.

**What `read` promises** (the wording of `AccountStorage.read` and `ChatStore.read`
`[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:180-185]`): a unit that only reads
sees what units that ended wrote and nothing of any other; each call answers from one state; a store may answer
every call of the unit from one state and need not; where the store can, it waits for no unit that writes; it
leaves nothing behind, so after any failure it may be run again.

| Store | `read` | `reconciled` in a read |
|---|---|---|
| PostgreSQL | the transaction it was: the root lease's monitor, the advisory lock, then the same statements, over an object that has no call that writes | the one `SELECT` that `reconcile` begins with, compared in the process: a new function of the account library beside `reconcile` (`unchanged` is already its first step) |
| Memory | under the store's lock, over the data as they are `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:63-71]` | the same comparison |
| ClickHouse | `ClickHouseEngine.read`: one state for the unit, no wait for the queue `[R shared/clickhouse-runtime/README.md:47-48]`; whether it waits for other units' bodies is the lease's kind, below | one range read of `account.user` |

**Moved to `read`**: `Accounts.bearer`, `browser`, `session`, `read`; `Artifacts.info`, `downloadable`, `status`,
`externalPassword`, `externalInfo`, `contentInfo`, `openContent`, `snapshot`, `catalogue`, the first lookup of `finish`,
the page reads of `reconcile` (`artifacts`) and of `sweep` (`due`); both units of `Search.query`. **Not moved**: every
unit that writes; the imperative and the indexing dispatcher, which are not provably reads
`[R docs/drafts/20261130-2100-ports-for-second-store.md:98-103]`; and **`cleanupOrphans`, which writes nothing and must
stay a unit that may write**: it removes from the root every tree that no artifact names, so it has to be ordered after
every commit that could name one (section 3.5).

**The ids alone.** `MetadataReads.ids(after, limit)`: the ids of the stored artifacts after `after`, in the order
of the ids, at most `limit`. The cleaner uses nothing but the ids and reads whole artifacts for them today,
manifests included (`artifacts`) `[R Artifacts.scala:243-253]`. On a store where a manifest is a read of its own,
that is every manifest of the store inside the cleaner's unit, at every start and every sweep. It moves to `ids`;
start-up's `reconcile` keeps `artifacts`, since it needs the states and, for what is unfinished, the manifests.

| Store | `ids` |
|---|---|
| PostgreSQL | the statement `artifacts` executes today, with the same text and parameters, of which it keeps the ids: the trace is the same. A narrower `SELECT id` would be PostgreSQL's own gain and is not made by the slice |
| Memory | the ids of its map |
| ClickHouse | the keys of the heads (3.4): of the heads and not of the listed rows, since the cleaner removes what no id names |

**The ids that may be due.** A pass of the sweeper reads the store page by page and then opens, **for every stored
artifact**, a unit with the gate that reads the artifact again and deletes it if it is expired or an idle upload
`[R Artifacts.scala:258-264]`. PostgreSQL pays two statements of a fraction of a millisecond an artifact `[I]`. On the
engine each is a unit that may write: the mutating side of the gate, the writer queue, the opening read, the fence's
read and the head (the manifest too, unless the process keeps it), 17.5 to 22.4 ms for the three statements without a
block. A pass is then 18 s at 1 000 artifacts, 3 minutes at 10 000 and 37 minutes at 100 000, in every
`sweep_interval_s` of 5 minutes `[O 03 B]`: for a service that does nothing else the sweeper would hold the queue and
the gate most of the time, chunks would alternate with it, readers would pass between its units, and an expired artifact
would keep its reservation for a pass that long.

`MetadataReads.due(after, limit, now)`: ids in the order of the ids, after `after`, at most `limit`, among them
every artifact whose expiry is at or before `now` and every artifact in `uploading`, as the store holds them when
the call reads; a store may answer more, up to every id. The pass asks it in the place of `artifacts` and opens
its unit, unchanged, for each id answered. That unit still reads the artifact again and judges it by its own
clock, so an id answered needlessly costs a unit and deletes nothing. An artifact that becomes due after the call
(an expiry that passes during the pass) is answered by the next pass; it is refused to every reader from its
expiry on, whatever the sweeper has done `[R Artifacts.scala:30-31, 316]`.

| Store | `due` |
|---|---|
| PostgreSQL | the statement `artifacts` executes there today, with the same text and parameters, and every id: every unit of the pass runs as before, and the trace is the same |
| Memory | every id; for the cases, told to answer only what may be due |
| ClickHouse | one statement over the listed rows (3.3): expiry at or before `now`, or state `uploading`. Equal to the model at instants on and beside an expiry, over superseded versions and tombstones `[O 03 A]`; 11 ms at 1 000 artifacts, 38 at 10 000, 97 at 100 000 `[O 03 B]` |

Every upload is answered, whatever its age: its last activity is in the head, which a statement must not read (N4).
Uploads are at most `max_sessions_global`, 1 000 by default, while the limit holds `[R Artifacts.scala:51]`: at the
most 18 to 22 s of units a pass.

**The process's two exclusions.** A process has two, and a read passes both (1.3): the gate
(`Artifacts.serialized`), which admits one artifact operation at a time, and the root lease's monitor, which admits
one unit body at a time, of any port, with the gate or without. Moving a read to `read` gains nothing while either
stays as it is. Each gets two kinds, and the kind is the wiring's choice with the store (rule R6).

*The gate.* It cannot simply be dropped for reads: `openContent` opens the file inside its unit, and a deletion
removes the trees after its unit, so a reader that took its state before the deletion committed could find no file
and answer `503` where it answers `404` today. So the gate gets two sides, `reading` and `mutating`:

- *single* (PostgreSQL, memory): both sides take the one permit. Exactly today's behaviour: a gated reader waits at
  the gate, where it holds no connection, and not at the advisory lock.
- *shared* (ClickHouse): readers together, a mutator alone, a waiting mutator before later readers. A reader holds
  its side from before its unit until its file is open; a deletion holds the other from before its unit until the
  trees are gone. A reader therefore reads a state from before the deletion began, and opens its file before the
  trees go, or reads one from after the deletion's commit was acknowledged, where the artifact is absent.

*The root lease.* On PostgreSQL the monitor costs little that can be seen: a body holds it for 0.4 to 0.8 ms of
statements and for its file work (1.3), and the units of `Metadata` are one at a time in the database in any case
`[O 05]`. On the engine it would cost the read path. The engine makes a unit's opening read before `work` and a writing
unit's block and read-back after it
`[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala:413-420, 443-458]`, so with `work` inside
`root.run` every other statement of every unit is made inside the one monitor, at 7 to 9 ms a statement. Both
arrangements were run, with the engine's statements and one lock of the process in the monitor's place `[O 04]`. Parts A
to C have no gate: the units they send are a file request's, but what they show beside a chunk holds for units without
the gate (a request's credential, `catalogue`, a query). A file request and a chunk both hold the gate around their unit
`[R Artifacts.scala:144-164, 329-356]`; part D adds it:

| | The monitor around `work` | The lease not held across a unit's statements |
|---|---|---|
| Units of a file request (4 statements; one alone takes 33 ms), made by 8 threads at once | 32 a second, 246 ms each at the median | 233 a second, 33 ms each |
| the same by 1, 2 and 4 threads | 29, 37 and 35 a second | 30, 58 and 121 a second |
| A chunk's unit (8 statements), one writer, alone | 14.5 a second, 66 ms | the same |
| the same beside 8 threads that read without the gate | 3.2 a second, 305 ms; the readers 27 a second | 12.3 a second, 80 ms; the readers 216 a second |
| A read of 400 point reads (a query of 200 hits), beside the writer and 4 threads that read | it takes 3.5 s; meanwhile the writer ends 1 unit and the readers 4, and a unit that meets it takes 3.5 s | it takes 3.4 s; meanwhile the writer ends 44 units and the readers 385, the longest 124 and 67 ms |
| With the gate around every unit (part D), the writer beside 8 threads of file requests. Alone the writer makes 14.4 chunks a second and the readers 241 units, 31 ms each | one permit and the monitor inside it: 2.7 chunks a second; 21 file-request units a second, each 363 ms from asking for the gate | the gate's two sides and no lock: chunk and readers alternate, 7.4 chunks a second, each 129 ms from asking; 60 file-request units a second, each 127 ms |

So the lease gets two kinds as well:

- *exclusive* (PostgreSQL, memory): `run` as it is, one body at a time. PostgreSQL's wiring and the memory store
  take the lease they take today, and nothing they do changes.
- *shared* (ClickHouse): `run` validates the root by the same check (`checked()`), without taking the directory's
  monitor, then runs its body holding the lease shared: any number of bodies at once, and `close` alone, after every
  body in progress. A body may enter `run` again, as a query's second unit does and a validation made inside a body
  `[R Search.scala:152]` `[R RootIdentityMigration.scala:62]`, also while a `close` waits: an entry made from inside a
  body is admitted whatever waits, since a closer that held it back would wait for the body that waits for it. The
  exclusive kind admits it because it is a monitor. The body is outside the directory's monitor; each directory
  operation takes that monitor and validates for itself, as each does now
  `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:204-221]`. The storage validates once more
  when `work` has returned, before the block is sent (N1).

The change is one file of `manure/server`, `manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala`
(`RootLease` and `ConfinedDirectory.lease`), in a slice of its own (S2-ML, section 9). In `manure/backend`,
`RootDirectories` makes the kind the wiring names `[R RootDirectories.scala:24]`, which is S2-PM's. No caller of `run`
changes: the storage, `Artifacts.blocking` and `Search` go on calling `root.run`.

*Why the shared kind's validation takes no monitor.* Today's entry validates inside the directory's monitor
`[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:99-105]`, and a directory operation holds that
monitor for as long as it lasts: `tree` and each sync for one call, `removeTree` for a whole tree, `cleanupChildren` for
a whole pass
`[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:112-114, 198-201, 263-267, 275-291]`. An entry
that validated there would wait, after its unit's opening read and for a writing unit with the queue held, for the
directory operation in progress: a chunk's directory syncs, a deletion's tree, the cleaner's pass (2.6)
`[R Payloads.scala:48-50, 80-87, 147-150]`. It does not need that monitor. `checked()` uses the root's path and
identity, which are fixed when the directory is opened, a descriptor that it opens and closes itself, and `closed`,
which `close` alone sets, and `close` refuses while a lease is open
`[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:65-70, 337-341, 380-384]`; the bridge keeps
nothing between calls (`PosixNative` has no field but constants
`[R manure/server/src/main/java/manure/storage/PosixNative.java:15-18]`, and `posix_native.c` no variable of file
scope). Read in the code, and held by a scenario of S2-ML: a body is entered while a directory operation is held. What
still waits for a directory operation in progress is another directory operation: an open for reading, and the closing
of a download's handle, which counts it down under that monitor.

What the monitor is for, and what keeps each of those where the lease is shared:

| Invariant of the root | Today | With the shared kind |
|---|---|---|
| No metadata effect on a root that was replaced under its path (`checked()`, `RootReplaced`: "validate immediately before metadata effects" `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:29-31]`) | checked when a body is entered, before its first statement; the `COMMIT` follows the monitor's release without another check | checked when a body is entered and again before the block is sent; the second check is held by a case that replaces the root while a writing unit is inside `work` (S2-M2). On either store it is a check at an instant: the monitor never kept a root from being replaced after it |
| The claim on the root is not released under work in progress | `RootLease.close` waits for the body in progress and refuses the next; the directory refuses to close while a lease or a file handle is open `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:42-46, 380-384]` | `close` holds the lease alone: it waits for every body in progress, and none is entered after it; the directory's refusals as they are |
| A file handle outlives its unit (a download is read outside any unit and outside the gate) | the handle count, changed under the directory's monitor `[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:228]` | unchanged |
| The file work of two bodies does not interleave | the monitor; and, before it, the gate: every call of `payloads` is made by `Artifacts`, inside the gate, but `initialize` at a start, before anything else runs `[R Artifacts.scala:34, 52, 157-158, 166-173, 206-208, 252, 345]` | the gate alone. A mutating operation holds its side alone through its units and the file work between them; a reader's only file work is one open for reading, which is one directory operation under the directory's monitor; a unit without the gate (a credential check, `snapshot`, `catalogue`, an account operation, a query, the worker) touches no file of the root. What can overlap is opens for reading, the reading of open files and the closing of handles |

Two things follow for the first slices. The rule that every call of `payloads` is made inside the gate becomes
what file work rests on where the lease is shared, so it is pinned by a case (2.8). And whatever the storage keeps
for the process (the manifests, what the start accepted for the fence) is used by several units at once.

**PostgreSQL keeps the monitor.** Without it its units of `Metadata` would still run one at a time, meeting at the
advisory lock instead, as eight clients do at 8.9 ms each `[O 05 C]`; and its units of `SearchStore`, which take no
advisory lock, would begin to run beside them, and its reads without the gate would stop waiting for file work between
units (`publish`, a deletion's trees), which holds the monitor and not the advisory lock `[R Artifacts.scala:26]`. That
changes what PostgreSQL does in production; what it would gain was not measured here; it is not proposed.

Whether ClickHouse gets the shared kind is the owner's decision, since it changes the mechanism of root safety
(Q-M3). The rest of this document is written for the shared kind and says, where a figure depends on it, what the
monitor would make of it. If the monitor stays, the left column above is the service: units read one at a time and
behind every `root.run` in progress, the gate's *shared* kind brings nothing and is not built, and what a `read`
promises ("where the store can, it waits for no unit that writes") is kept by the store and undone by the process.

The contract suites run the kinds their store's wiring picks, and the memory legs once more with the others (2.8).

### 2.3 The sentences

"PG": the PostgreSQL adapter; "memory": the in-memory store. Last column: whether the engine can keep the proposed
sentence.

| Row | Where | Before | Proposed | Read in the two stores | Engine |
|---|---|---|---|---|---|
| P1 | the four ports | 2.1 | 2.1 | PG: `JdbcTransactionEngine.run` rolls a throwing callback back; a failing `commit()` is `database-unavailable` and may have committed `[R docs/drafts/20261130-2100-ports-for-second-store.md:109]`. Memory: the data are replaced only when `work` returned `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:67-68]` | yes |
| P13, P2 | `Metadata` | "Lock order: root lease -> process exclusion -> quota advisory -> artifact rows -> receipts/grants. Every mutator takes the same quota lock first, so a quota SUM or session count cannot race with admission/deletion/publication" `[R Metadata.scala:10-12]` | Units of work of this port that may write take effect one after another: each reads, from its first call on, what the ones before it left, so a quota sum and a session count are of the state the unit writes to; or one fails `conflict-with-writer` and nothing of it exists. `work` runs once, under the validated root lease, which a store's wiring holds as an exclusion of the process or shares among units (2.2). The order of locks is said of a store that excludes by locks | PG: the advisory lock is the first statement of every unit, so every later statement (read committed) sees the earlier unit's commit `[R Metadata.scala:61]`. Memory: one unit at a time | yes, and coarser: every two units that write, of any port; between processes the slot |
| P2 | `MetadataTxn.artifact`, `oneTime`, `content` | no sentence; PG reads them `FOR UPDATE` `[R Metadata.scala:171, 214, 218]` | none needed: the sentence above covers what the row locks add (a one-time grant is redeemed once) | PG: under the advisory lock a row lock can only make a unit of `SearchStore` wait, and the one that touches these rows is start-up's `reproject`, before the service serves `[R PostgresSearch.scala:54-60]` | yes |
| P2 | `RootBindingUnit.adopt` | "Of two units of work that adopt at once at most one stores its binding, and each then sees the stored one through `stored`" `[R RootBindingStore.scala:53-55]` | "… at most one stores its binding; the other sees the stored one through `stored`, or fails `conflict-with-writer` and, started again, sees it" | PG: the second `INSERT … ON CONFLICT DO NOTHING` waits at the key, then reads the row `[R PostgresRootBinding.scala:13-15]`. Memory: one unit at a time | yes: the queue, or the slot |
| P2 | `RootMigrationStore.exclusive` | 2.7 | 2.7 | | 2.7 |
| P3 | `Metadata`, `SearchStore` | no entry | 2.2 | | yes |
| P4 | `Metadata.background`; `SearchStore.indexing` | "through the background admission; without one, here" `[R Metadata.scala:18-19]`; "counts as background work where the store admits requests and background work apart" `[R Search.scala:36-38]` | both kept, and Haystack's sentence added: where the store has one capacity for units that write, a request waits behind no more of the background work than its units in progress (one step of the sweeper, one step and one renewal of the worker) | PG: `database.background`, an admission of its own unless the pool has no background connections `[R PostgresSearch.scala:50-52]` | yes: one queue; `background` is `this`. Each poll of the worker is a unit in the queue that writes nothing `[D 6.4]` |
| P5, P18 | `RootBindingStore.migrate` | 2.7 | 2.7 | | 2.7 |
| P6 | `RootMigrationStore` | 2.7 | 2.7 | | 2.7 |
| P10 | `Artifacts.putChunk` ("IO result exists only after durable transaction COMMIT") `[R Artifacts.scala:163]` | kept | kept | PG: `COMMIT` | with `fsync` of every part and the read-back; power loss not tested `[R shared/clickhouse-runtime/README.md:49-50]` |
| P19 | the four ports | nothing | a store may bound how long one unit lasts, the file work inside it included: `unit-too-long`, nothing of the unit exists (2.6) | PG: the role's statement and idle-in-transaction timeouts end a unit with an unclassified failure | 60 s from the opening read |
| P20 | the four ports; `MetadataTxn.delete`, `revokeArtifact`, `revokeCredential`, `sweepGrants`, `clearReceipts` | nothing; each of the four removes everything in its one unit | a store may bound how much one unit changes: `unit-too-large`, nothing exists. What grows with the store's use under no limit of the configuration proceeds in parts (2.5): `sweepGrants(now)`, `revokeCredential(user, token)`, `revokeArtifact(id)` and `delete(id)` answer a `Boolean`; a store may remove a part and answer `true` (more is left), having removed something, and the caller asks again in a later unit. In a part `delete` removes grants, or snapshots once it has hidden the artifact from every query; it removes the artifact, with all that is left of it, in the unit in which it answers `false`. A unit that ends a credential ends it whatever `revokeCredential` answers. What `clearReceipts` removes is bounded by the limits | PG: the `DELETE`s it has, everything, `false`, so no later unit is ever asked `[R Metadata.scala:195-196, 228-236]`. Memory: everything, `false`; for the cases, a store told to remove in parts | yes |

Two sentences of `SearchStore` are kept as they stand and are easier on the engine than on PostgreSQL: "another
unit of work may end between two calls of one unit (a store may exclude that, none promises it)"
`[R Search.scala:26-27]`: the engine gives a query one state, and the confirmation of each hit stays, since the port
asks for it.

### 2.4 Manure's account port

`AuthTxn` stays Manure's port (its owner keys and its artifact-creator history are Manure's
`[R Auth.scala:141, 158-161]`). What changes is who implements it: one implementation over the account library's
row-level ports, for the three stores, in place of `PostgresAuthTxn` over the SQL objects and `MemoryAuthTxn` by
hand. This is the plan's G3 `[R docs/drafts/20261130-1135-storage-ports-plan.md:173]` with two additions: the
library's public facade offers `reconcile`, `reconciled` and `live` beside `AccountStore` (today private to
`ponygirls.auth` `[R shared/service-auth/src/main/scala/ponygirls/auth/Accounts.scala:43, 89, 179]`), and it is
given rows of any of the three stores, as `ClickHouseAccounts.writing(view, clock, history)` gives them for a unit
of the engine `[R shared/service-auth-clickhouse/README.md:18-19]`. The password derivations are already outside
the unit on the branch that S2-AP2 merges (`Auth.scala` there: `loginReplacing(…, derived, …)`,
`PasswordDerivations.deriving`), read at `refs/rebase-20261201/account-derivations`.

### 2.5 Bounds on what a unit changes (P20)

The engine's bound is 1 048 449 row versions and 256 MiB a unit `[D P20]`. Rows are counted with the mapping of
section 3.2 (three rows a grant, one a receipt).

**Bounded by the limits of the configuration** `[R Config.scala:156-160]`:

| Unit | Row versions, at the most | At the default limits |
|---|---|---|
| `init` | the head, the listed row, the manifest (one row of at most the request's size), the password | 4 rows, at most `max_request_body_bytes` (4 MiB) |
| `putChunk` | the head, a receipt | 2 |
| `ready` | the head, the listed row, a tombstone for each receipt (`max_artifact_bytes / chunk_bytes + max_files_per_artifact`), the index's rows | about 12 050; 48 ms as a block `[O 02 C]` |
| a repair | a tombstone for each receipt whose bytes fail | at most the same |
| `unlock`, `redeem` | three rows for the grant, three tombstones for each trimmed one: one grant, or the difference after `max_grants_per_artifact` was lowered | 6 to 9 |
| a step of `reproject` | a listed row and the index's rows for each artifact of the step | the adapter's own batch (section 4) |

**Bounded by no limit:**

| Operation | What it removes | Why no limit bounds it |
|---|---|---|
| `sweepGrants` | three tombstones for each grant that expired since the last pass | every grant made in a sweep's interval |
| `revokeCredential`: a sign-out, the revocation of an issued token, a sign-in that replaces a session, a bearer token's logout `[R Auth.scala:196, 218, 222]` `[R Artifacts.scala:311]` | three for each grant the credential made | A credential's content grants are bounded for each artifact only (`max_grants_per_artifact`, 10 000), and it makes them for every internal artifact, 600 a minute through each of two routes (`createGrant` and then `redeem`, which has no limit of its own) `[R Http.scala:106, 363, 758, 904-907]`. The engine's bound is 349 483 grants: 35 artifacts and under ten hours at the defaults, inside the grants' 24 h |
| `revokeArtifact` (a patch that changes the visibility, a rotation) and `delete` | three for each content grant of the artifact (`max_grants_per_artifact` at the most) and for each of its one-time grants | one-time grants have no bound an artifact; they leave with the sweep |
| `delete` | one for each snapshot of the artifact | a snapshot is kept for each version that was ever projected and lives as long as its artifact `[R Search.scala:62-64]`: one more with each patch of a ready artifact's name, visibility or expiry, 600 a minute |

On PostgreSQL each is two `DELETE`s. As one unit of the engine a sign-out could be refused `unit-too-large` with
nothing of it existing: the credential would stay live, and whoever held a stolen token could keep it from being
revoked. So each proceeds in parts (the sentence is in 2.3). What the callers do, in `Artifacts` and `Accounts`;
PostgreSQL never answers `true`, so its units stay the ones it has:

- **`revokeCredential`.** The unit that ends the credential (the session deleted, the token marked revoked) commits
  with the first part. From then on no grant of that credential is honoured, removed or not, because every use of
  a grant a credential made asks the credential again (`authorized`, `redeem`) `[R Artifacts.scala:299, 317-319]`.
  The caller then asks again, in units of their own, until `false`; if one of those fails, the credential is ended
  all the same, and what is left leaves with the grants' sweep when it expires. Nothing new is relied on: a
  configured token whose hash file is removed has its grants left in the store today, and none is honoured
  `[R Auth.scala:53-55]`.
  A bearer token's own logout ends no credential, it removes the grants the token made `[R Http.scala:369-371]`:
  they are removed part by part and the request answers when none is left; after a failure in between the rest is
  as it was, and the logout is made again.
- **`revokeArtifact` in `patch`.** The call precedes the change in its unit today `[R Artifacts.scala:96-97]`.
  While it answers `true` the unit ends there, with grants removed and the artifact as it was, and the operation
  runs again inside the gate; the visibility changes in the unit in which the call answers `false`. No grant of the
  earlier visibility outlives the change.
- **`revokeArtifact` in `rotate`.** The call follows the new password `[R Artifacts.scala:109-111]`, and the unit
  commits whatever it answers: a grant that is left carries the earlier password's hash and is honoured under no
  other `[R Artifacts.scala:320]`. The caller asks again until `false`; if a later part fails, the rotation stands
  and what is left leaves with the grants' sweep.
- **`delete`**, the sweep's deletions included: asked again inside the gate until `false`; the files are removed
  after that, as today. A part removes grants: the artifact is as it was but for them, and the deletion was asked
  for. Where the artifact's snapshots are more than the last unit may remove, a part first hides the artifact from
  every query, as `SearchProjection.remove` does `[R Search.scala:105]`
  `[R shared/retrieval-core/src/main/scala/ponygirls/retrieval/RetrievalUnit.scala:168-171]`, and then removes
  snapshots, which no hit can name any more. A deletion that is interrupted after such a part leaves an artifact
  that is served by its id and not found by a query until it is projected again (the next start) or deleted.
- **`sweepGrants`**: asked again until `false`.

A part is the adapter's own constant, 10 000 grants: 30 000 row versions, where a block of 45 000 took 141 ms
`[O 02 C]`.

**The check at start**, for a store that names a bound (`config` otherwise; part of `Config.validate` when
ClickHouse is selected, 7.1): the receipts of one artifact, `max_artifact_bytes / chunk_bytes +
max_files_per_artifact`, at most 400 000; `max_grants_per_artifact` at most 100 000, since a lowered limit trims
the difference in one unit; `max_request_body_bytes` at most 16 MiB (3.2). With it no unit of a request can pass
the bound, and `unit-too-large` says that a bound is wrong (2.1). `[I]`

**A pass of the sweeper ends at the first deletion that fails**, before `sweepGrants` and the cleaner, and the next
pass begins with the same artifact `[R Artifacts.scala:256-273]`. That is so on PostgreSQL too and is not changed.
It is why a deletion must not fail for a reason that repeats; with `delete` in parts neither bound of the engine is
one. `[I]`

### 2.6 Bounds on how long a unit lasts (P19)

The engine bounds a unit as a whole, at 60 s from its opening read: a read after the deadline fails
`unit-too-long`, as a late block does `[R shared/clickhouse-runtime/README.md:52, 72]`. PostgreSQL bounds each
statement and each pause between two statements (the idle-in-transaction timeout), 30 s each by the modules'
default, and no unit as a whole `[R nix/lib/jdbc-limits-options.nix:1]`
`[R shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcTransactionEngine.scala:249]`. Two things in
Manure's units grow with an artifact or with the store: the statements, and the file work.

**Statements.** Three units ask the store once for each file of a manifest, or read every artifact of the store
whole. A call costs PostgreSQL a fraction of a millisecond and the engine a statement:

| Unit | Today | With a statement a call, at `max_files_per_artifact` = 10 000 | On the engine |
|---|---|---|---|
| `repair`: in `finish` when the staged tree is incomplete, in `recover`, and at every start for each artifact in `uploading` | `receipts(id, path)` twice for each file, with that file's chunks hashed in between `[R Artifacts.scala:165-174, 233]` | 20 000 range reads of 8 ms `[O 02 C]`: 160 s. The bound is reached between 3 500 and 7 500 files | the artifact's receipts are read once in a unit (N6): two statements, 73 ms for 12 000 receipts `[O 02 C]` |
| `status` | `receipts(id, path)` once for each file `[R Artifacts.scala:134-143]` | 10 000 range reads, 80 s, on the reading side of the gate: past the request's 30 s from 3 500 files, so an upload of many files could not be resumed | the same two statements |
| `cleanupOrphans` | whole artifacts page by page, for their ids `[R Artifacts.scala:243-253]` | every manifest of the store, inside the cleaner's unit | `ids` (2.2): the heads' keys |
| A pass of the sweeper | a unit that may write for each stored artifact, every `sweep_interval_s` `[R Artifacts.scala:258-264]` | 3 minutes of the queue and of the gate at 10 000 artifacts, 37 at 100 000, in every 5 `[O 03 B]` | `due` (2.2): one statement a page, and a unit for each id that may be due |

The first two are the adapter's: the first `receipts` call of a unit reads that file's receipts; a call for a
second file of the same artifact reads the artifact's, by ranges of its key prefix, and every later call of the
unit is answered from that and from the unit's own writes. A chunk's unit, which asks for one file, stays at one
small read. The third and the fourth are the port's `ids` and `due`. With these no unit's statements grow with the
files of an artifact, the cleaner's grow with the heads' keys alone, and the sweeper's units with what may be due
and not with what is stored.

**File work.** `init` stages the manifest's directories and syncs each. The second unit of `finish` hashes the
whole staged tree and, when it is incomplete, repairs it in the same unit: stages again, reads and hashes every
acknowledged chunk, truncates. A repair at start does the same. The cleaner removes trees
`[R Artifacts.scala:52, 165-174, 206-209, 252]` `[R Payloads.scala:54-70, 88-120]`. None of it was measured. At the
default 2 GiB an artifact, a hash and a repair are 29 s each at 70 MiB/s: on slower storage the two together pass
60 s, where PostgreSQL, which counts each pause for itself, passes them. The cleaner's removals stay done when its
unit fails, so a cleaner that passes the bound finishes over several passes. `[I]`

**Waits.** The engine counts a unit's 60 s from its opening read, so whatever `work` waits for is inside them, and for a
unit that may write inside the time it holds the writer queue. With the lease shared, and its validation outside the
directory's monitor (2.2), `work` waits for nothing of the process when it is entered: the gate is taken before the unit
and the queue before the opening read. Inside `work` a directory operation waits for the directory operation in
progress; only artifact operations make any, and the gate keeps those apart but for opens for reading. With the monitor
around `work` (Q-M3 b) every unit would wait there, after its opening read, for each body in progress: a chunk's unit
took 305 ms beside eight units that read where it takes 66 alone, and a unit that met a read of 3.5 s took 3.5 s
`[O 04 B]` `[O 04 C]`. A Java monitor admits its waiters in no order, so under a steady stream of readers such a unit's
wait has no bound but the unit's own.

**The cleaner's pass over `live/`.** `cleanupOrphans` hands the root every stored id, and the root removes what they do
not name `[R Payloads.scala:147-150]`. That is one directory operation, one hold of the directory's monitor, and it
looks each entry of `live/` up in the kept names one by one
`[R manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala:275-291]`: about n²/2 comparisons of names for n
artifacts, at every start and every sweep, inside the cleaner's unit. By arithmetic (the reviewer's) that is tenths of a
second at 10 000 artifacts and tens of seconds at 100 000; the limit admits 650 001 entries `[R Domain.scala:82]`. Not
measured: S2-M2 measures it at 10 000 and at 100 000 artifacts. On the engine the pass counts in the cleaner's 60 s and
holds the writer queue and the gate's mutating side, and the closing of a download waits for it; what it removed stays
removed when its unit fails. On PostgreSQL it is so today, and wider: the pass runs inside an open transaction that
holds the advisory lock, the gate and the root monitor, so every unit of the process waits for it, and past the
idle-in-transaction timeout, 30 s by the modules' default, the transaction is ended, at a start with the start. A defect
of the service as it stands at such sizes, to bring to the owner; this document names it (the search of the kept names
in `cleanupChildren`) and proposes no change of product code. `[I]`

**Start-up's pages.** `reconcile` reads the store in pages of 1 000 whole artifacts, a constant
`[R Domain.scala:83]` `[R Artifacts.scala:226]`, and a page must be as long as asked while more follow, since its
length is how the caller knows. On the engine a page is one unit that reads its manifests at 16 ms a MiB
`[R docs/drafts/20261201-1717-chronicle-clickhouse-design/results/05_large_rows.txt:11]`: the bound is reached at
3.7 GiB of manifests in one page, which the default limits admit only where the artifacts of a page have manifests
near the request's bound (4 MiB each). PostgreSQL reads the same page by one statement under its own timeout, and
both hold it in memory. Not changed; a failure there ends the start on either store. `[I]`

**What a caller does with `unit-too-long`.**

- A request: `503`, as PostgreSQL's timeouts are answered (2.1).
- **Start-up.** `reconcile` passes by an artifact whose recovery failed with a file error or a refusal and raises
  everything else, which ends the start `[R Artifacts.scala:236-239]`. `unit-too-long` is a failure of the store.
  As the code stands, one upload whose repair does not fit a unit would end every start at the stage `reconcile`,
  and the one thing that removes such an upload, the sweeper after `incomplete_session_ttl_s`, runs only in a
  service that started `[R Main.scala:153, 166]`. So the slice adds the class to what `reconcile` passes by: the
  artifact is left as it is, as one whose files failed, the start goes on, and one line says how many were left
  and with which code. PostgreSQL never raises the class. What stays undone for such an upload is this start's
  check of its receipts against its bytes; a `finish` checks the whole tree in any case.
- Whether such an upload can then be finished at all (its `finish` is refused each time until the idle sweep
  removes it), or `repair` is cut into units of a bounded length, is question Q-M6.

### 2.7 Sentences that cannot be kept as written

| # | Sentence | Why not | Proposal | PostgreSQL and memory under the proposal |
|---|---|---|---|---|
| M-1 (P6) | `RootMigrationStore`: "First the store must show no other client connected to it: `migration-active-clients` otherwise. That is one sample by the store, of the clients it lets the account of this command see" `[R RootBindingStore.scala:79-85]` | ClickHouse's HTTP interface has no connected clients; a service's user may not read `system.processes` (code 497); the writers' registrations it can read are those since the server started, alive or not `[O 01 C]` | "First the store's guard against another client. A store that shows who is connected refuses while it shows another client (`migration-active-clients`: one sample, as before). A store that cannot fences instead: once a receipt exists, no unit of work that may write, of `Metadata` or of `SearchStore`, takes effect for a process whose start observed the store without that receipt; such a unit fails `root-binding-changed` and its process ends." Section 5 has the mechanism and what it costs; question Q-M1 | unchanged: both keep the sample |
| M-2 (P2) | `RootMigrationStore.exclusive`: "no other unit of work of the store reads or writes the binding meanwhile … Another unit waits for it; one that waits longer than the store's bound fails" `[R RootBindingStore.scala:106-109]` | reads by another process cannot be excluded; between processes nothing waits `[D P2]` | "A unit of work that changes the binding and the receipt alone: no change that another unit makes to either takes effect between this unit's first read and its end. Of two such units one takes effect after the other and sees what it committed, or one fails `conflict-with-writer` and nothing of it exists. A store that excludes by waiting bounds the wait." | PG: `LOCK TABLE … ACCESS EXCLUSIVE` with the lock timeout, as before `[R PostgresRootSql.scala:90]`. Memory: one unit at a time |
| M-3 (P5, P18) | `RootBindingStore.migrate`: "as one unit of work of its own that takes effect completely or not at all, one such run at a time. … refused by the store's own failure and left as it was" `[R RootBindingStore.scala:35-39]` | a layout is several statements; two processes can run them at once; only the version row is decided, by its slot `[D P5]` `[D P18]` | Haystack's two sentences `[R docs/drafts/20261130-2100-ports-for-second-store.md:118-119]`: after a call that was refused every reader finds what it found before and the store counts as laid out as it was; a store may keep what the call had prepared. Of concurrent calls one takes effect; another takes effect after it or fails `conflict-with-writer` and, made again, finds the work done | PG: the ledger's one transaction under its advisory lock, as before |
| M-4 (P13) | `Metadata`: the lock order | names PostgreSQL's mechanisms in a port (rule R2) | 2.3 | |
| M-5 | `RootBindingStore.observe`: "valid on a store that has no schema yet" `[R RootBindingStore.scala:25-27]` | kept, but the engine has no read on a database without its tables and no way to ask whether they exist without making them `[R shared/clickhouse-runtime/README.md:416]` | the sentence stays; the engine gains `laidOut: IO[Boolean]` (one statement over `system.tables`, which a service's user reads for its own database `[O 01 A]`), a small item of the storage slice | unchanged |

`RootMigrationDatabase(url, user, name, oid)` keeps its shape: the port's words are "the name and the number the
store has for itself" `[R RootBindingStore.scala:68-72]`, and the in-memory store already answers a number of 63
bits drawn at its creation `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:37-40]`. Section 5.3 says
what the ClickHouse store answers. The member name `oid` in the plan's JSON stays, since a plan written before is
read again `[R RootMigrationPlan.scala:36, 58-60]`.

### 2.8 Evidence the slice must bring

- **A statement trace on PostgreSQL**, before and after, of the PostgreSQL legs of the eleven contract suites and of
  `PostgresAdmissionSuite`: statement texts and transaction boundaries, case by case. It must show the same transactions
  with the same statements, with one exception that is to be listed case by case: where a declared hash file changed
  between two requests (`AccountsContract` "disabled/removed owners…", "password replacement…", "a session or an issued
  token is judged against the directory presented with it"
  `[R manure/backend/src/test/scala/manure/AccountsContract.scala:157, 182, 202]`), a unit that was moved to `read` is
  preceded by one transaction of two statements (the advisory lock, the read of the fingerprints), after which the
  transaction that was there follows unchanged. Where the cleaner calls `ids` and the sweep's pages call `due`, the
  trace has the statement that `artifacts` had there, with the same text, and after each page of the sweep a unit for
  every artifact of the page, as before: `PostgresAdmissionSuite`'s two cases of the sweep's re-read
  `[R manure/backend/src/test/scala/manure/PostgresAdmissionSuite.scala:98, 152]` pass unchanged. No transaction is
  added by the operations in parts: PostgreSQL answers `false` to each. (The traces of slice E2 were lost with its
  worktree `[R docs/drafts/20261130-1135-storage-ports-plan.md:1185]`; this slice keeps its own under the evidence
  directory.)
- **Cases on both stores** that fail if the split is wrong: a credential whose file changed is refused in a `read`
  as in a `transaction`; `cleanupOrphans` runs as a unit that may write and asks for ids alone (a store that
  counts its units and calls by kind); a unit failed with each of the four classes at each caller of 2.1, and at
  start an upload whose repair fails `unit-too-long`: the start succeeds and the upload is as it was; the limits
  check of 2.5.
- **The sweeper's pass**, on a memory store told to answer only what may be due: a pass deletes what it deletes on
  a store that answers every id (an expired artifact, an idle upload; not a publishing artifact, not an upload
  that received a chunk after the page was read), and it opens no unit for a ready artifact that is not expired.
- **The operations in parts**, on a memory store told to remove a few grants a call: a sign-out, a token's
  revocation and a sign-in that replaces a session end the credential in their first unit, and a grant that is
  still stored is refused from then on; a patch changes the visibility only in its last unit; a rotation's
  leftover grants are refused; a deletion removes the artifact in its last unit, and one that is interrupted
  between two parts leaves the artifact readable and is completed when made again; a deletion of an artifact with
  more snapshots than a part, interrupted after its first part, leaves it served by its id, not found by a query,
  and found again after a start;
  `sweepGrants` asked again while it answers `true`. On PostgreSQL the trace shows that no such later unit runs.
- **The gate and the lease**: the contract suites on memory once more with the *shared* kinds of both, so that
  what ClickHouse will run is exercised before the store exists: a deletion beside readers of the same artifact
  answers `200` or `404`, never a failure. The memory store runs one unit at a time by a lock of its own
  `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:63-64]`, so these legs cannot show two bodies inside
  the lease at once: that is the server module's scenarios (S2-ML) and a ClickHouse-only case of S2-M2.
- **File work inside the gate**: on both stores, `ArtifactsContract` over a `Payloads` that fails a call made while
  the gate's side for it is not held (the mutating side for everything but `open`), `initialize` at a start
  excepted. It holds the rule the shared lease rests on, whichever store runs.

## 3. The mapping onto the engine

`manure.storage.clickhouse`, a package of the backend beside `Main`, as Haystack's is of its server
`[R haystack/server/README.md:243-247]`: one object over one `ClickHouseEngine` that implements the four ports, with
the account adapter (`ClickHouseAccounts`) and the retrieval adapter (`ClickHouseRetrieval`) in the same units.

### 3.1 Rules

- **N1. A unit of work is a unit of the engine.** `transaction` and `exclusive` are `engine.write`; `read`, `snapshot`
  and `observe` are `engine.read`. `work` runs once, on the engine's thread. For the units of `Metadata` and of
  `SearchStore` and for `observe` and `initialize` it runs inside `root.run`, as it runs inside the JDBC callback today
  `[R shared/clickhouse-runtime/README.md:33-34]` `[R plugins/ManurePlugin.scala:15]`, with the lease of the *shared*
  kind (2.2, Q-M3): the root is validated when `work` begins and once more when it has returned, before the block is
  sent, and no statement is made inside a monitor of the process. The units of the root commands (`snapshot`, `read`,
  `exclusive`) and the laying out of `migrate` are not inside the lease, as they are not on PostgreSQL: a command
  validates its lease inside its unit, and a start validates just before `migrate` `[R PostgresRootBinding.scala:37-38]`
  `[R RootIdentityMigration.scala:62]` `[R Main.scala:138]`. With the lease as it is, every statement of a unit but its
  opening read, its block and its read-back would be (2.2 has what that costs). Two things the storage adds so that the
  rest stays as on PostgreSQL: *a unit that runs holds its caller.* A transaction of PostgreSQL cannot be cancelled once
  it runs `[R shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcDatabase.scala:17-18]`; the engine lets a
  cancelled caller go while its unit runs to its end
  `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:87-88, 94-104]`, and a
  request is cancelled after `request_timeout_s` `[R Http.scala:923]`. Left so, the gate would be released, and a file
  that `work` opened handed to nobody, while the unit and its file work still ran. So a unit of the storage that has
  started holds its caller until it ended, and only a unit that still waits in the queue is withdrawn. That cannot be
  built over `engine.write` as it is: the engine withdraws or lets go inside its own cancellation and does not tell the
  caller which, and a call wrapped as uncancellable would hold a caller that only waits in the queue for the queue's 30
  s. The engine gains an entry for it, a small item (section 9). With it goes an amendment of the engine's contract,
  which says that `work` "must not block on anything but this view"
  `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:76-77]`: Manure's units
  write, hash and remove files inside `work`, as they do inside PostgreSQL's transaction, and the contract has to admit
  an adapter's file work, counted in the unit's bound and holding the queue as the unit's statements do. It has to admit
  the entry of the root lease as well. Of the shared kind that entry waits for nothing but a `close`: its validation
  takes no monitor (2.2). Of the exclusive kind it would be a monitor that the `work` of every other unit holds, so the
  engine's sentence that a unit which only reads "does not wait for writing units and holds none back"
  `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:111]` would be true of the
  engine and false of this service. *And no work runs twice*: under group commit the storage submits every unit of
  `Metadata` alone, and a unit that the engine gives back for a member's bounds is failed with its class, not submitted
  again (3.5).
- **N2. Every read is of one state.** A unit that writes reads at the head it opened at and lands only in the next
  slot (I6) `[R shared/clickhouse-runtime/README.md:43-46]`: this one mechanism replaces the advisory lock, every
  `FOR UPDATE`, every unique key and every compare-and-set of section 1.
- **N3. What a constraint or a cascade does, the unit does.** A foreign key's refusal is a read of the artifact's
  head in the unit; a cascade is a tombstone for each dependent row in the block of the delete.
- **N4. A kind that a statement filters or orders stays small** `[C 2.1 M8]`. A statement over a kind reads every
  version of every key under its prefix `[R shared/clickhouse-runtime/README.md:144]`. The head of an artifact is
  rewritten by every chunk (its activity), so what the catalogue, the admission and the creator check read is a
  row of its own, `manure.listed`, written only when its content changes.
- **N5. What never changes is written once.** The manifest is fixed at `init` (no operation changes it:
  `ArtifactPatch` is name, visibility, expiry `[R Domain.scala:163]`) and is up to megabytes: it is a row of its
  own, so a chunk's unit writes a head of a few hundred bytes and not the manifest again, as the upsert of the
  whole row does on PostgreSQL `[R Metadata.scala:180-191]`.
- **N6. The adapter reads a row once in a unit.** A read of the engine is a statement whatever it returns
  `[R shared/clickhouse-runtime/README.md:402]`; the storage keeps what a unit has read and written (the state at
  one head does not change), so `put` after `artifact(id)` reads nothing. The same for what the business logic asks
  again and again in one unit: an artifact's receipts, file by file (2.6), and the account rows of a credential
  check, which a query makes once for each hit `[R Search.scala:158]`.
- **N7. No secret travels as a statement's text or parameter.** The recoverable external password is in a row's
  body only; grants are stored and looked up by the SHA-256 of their secret, as in the tables
  `[R Artifacts.scala:286, 295]`; ids and digests are the only parameters.
- **N8. The process's clock judges time**, as on PostgreSQL `[R Artifacts.scala:9-12]`. No row of Manure's own
  kinds carries a lease; `view.stamp` and `relyOnLease` are used by the retrieval adapter's claims alone.

### 3.2 Row kinds of `control`

Every kind of Manure's own begins with `manure.`; the account adapter owns `account.*`
`[R shared/service-auth-clickhouse/README.md:80-92]` and the retrieval adapter `retrieval.*` under the namespace
`manure` `[R shared/retrieval-clickhouse/README.md:47-63]`. A binary64 time is stored as the 16 hexadecimal digits of
its bits where it is compared as text, and as the bits in a number column where it is compared as a number: for the
non-negative times the service has, both order as the number does (the text form is what `[O 02 A]` compared). An id is
32 hexadecimal digits; `<h(x)>` is the SHA-256 of `x` in hexadecimal, so that a key has one reading whatever a path or a
user id holds.

| Kind | Key | Body | Typed columns | PostgreSQL |
|---|---|---|---|---|
| `manure.layout` | `version` | the layout's number; `<n>/importing` while a store migration fills the store (section 8) | | the migration ledger |
| `manure.store` | `identity` | a number of 63 bits drawn when the row is first written | | the database's OID (5.3) |
| `manure.root` | `binding` | the binding's bytes, hexadecimal | | `root_owner` |
| `manure.root` | `receipt` | the plan's bytes (base64), its hash, both bindings | `s1` `pending` or `applied`; `s2` the plan's hash | `root_identity_migrations` |
| `manure.root` | `destination` | the import's record as JSON | | `manure_offline.destination` |
| `manure.artifact` | `<id>` | every field of `Artifact` but the manifest, as JSON; texts exactly, times as bits | | `artifacts` |
| `manure.manifest` | `<id>` | `manifestJson`, byte for byte | | `artifacts.manifest_json` |
| `manure.listed` | `<id>` | empty | `a1` = name, visibility, state, kind, creator, hostname or empty, project path or empty, reserved bytes, then the tags; `a2` = the folds of name, hostname, project path, then of the tags; `n1` total bytes; `n2` file count; `s1` creation; `s2` expiry or empty | the `*_match` and `*_value` columns, `artifact_tags`, the nine catalogue indexes |
| `manure.password` | `<id>` | the recoverable password | | `external_passwords` |
| `manure.receipt` | `<id>/<h(path)>/<offset, 20 digits>` | path, offset, length, SHA-256 | | `receipts` |
| `manure.onetime`, `manure.content` | `<grant hash>` | every field of the grant | `n1` expiry; `n2` creation; `s1` the artifact; `s2` the credential's key | `one_time_grants`, `content_grants` |
| `manure.onetime-of`, `manure.content-of` | `<id>/<grant hash>` | empty | `n2` creation; `s2` the credential's key | their scans by `artifact_id` |
| `manure.onetime-by`, `manure.content-by` | `<h(h(user) h(token id))>/<grant hash>` | empty | `s1` the artifact, so that a credential's grants are removed (three keys each) from this range alone | their scans by `user_id, token_id` |
| `manure.search-version` | `<id>/<version>` | the snapshot's text | | `search_versions` |

Keys of one artifact's receipts order by file and then by offset, so `receipts(id, path)` is one range read in the
port's order (8 ms for the 12 receipts of a file `[O 02 C]`). A grant made by no credential (an unlock by password)
has no `-by` row.

**Staged tables**: none of Manure's own. The retrieval adapter's `retrieval_chunks`, `retrieval_parked` and
`retrieval_vectors_<dimensions>` hold the chunks of the artifacts' names, paths and tags and their vectors
`[R shared/retrieval-clickhouse/README.md:65-73]`. A manifest stays a row of `control`: it is at most one request
long (`max_request_body_bytes`, 4 MiB by default `[R Config.scala:158]`), it must be whole or absent with its head,
and one read returns it (16 ms for a row of 1 MiB fetched whole
`[R docs/drafts/20261201-1717-chronicle-clickhouse-design/results/05_large_rows.txt:11]`). The limits check of 2.5 also
refuses a `max_request_body_bytes` above a quarter of the engine's answer bound, 64 MiB
`[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37]`. `[I]`

### 3.3 The catalogue, the admission and the creator check as statements

Four reads are statements of the adapter over `manure.listed` at the unit's snapshot
(`view.select`), since the engine has no canned read for a filter, an order or an aggregate
`[R shared/clickhouse-runtime/README.md:403-405]`:

- **A catalogue page**: the filters, the keyset boundary, the order and `LIMIT limit + 1` of `CatalogueSql.page`
  `[R Metadata.scala:103-160]`, over the typed columns. ClickHouse compares `String`s by their bytes and
  `position` searches bytes: held equal to a model of `CataloguePolicy.select` for all nine sorts in both
  directions under sixteen filters, page by page, over names with U+0000, U+FFFF beside U+10000 (where UTF-16 and
  UTF-8 order differently), adjacent binary64 values, counts beyond 2^53, absent expiries, superseded versions and
  tombstones: 576 walks, 5 526 statements, none differs `[O 02 A]`. The values of a query (the folded needle, a
  boundary) travel as parameters in the engine's escaping, U+0000 and a backslash included `[O 02 A]`. The page's
  artifacts are then read whole (head and manifest), because the port returns `Artifact`s: with the engine as
  built that is two point reads an artifact; with X2's `getAll` `[C 4.4]` one statement for a page, cut where the
  manifests of a piece would pass the answer bound (their sizes follow from `n2`).
- **The admission**: the quota sum and the two session counts of `init` in one statement
  (`sum(reserved)`, `countIf(state)`, `countIf(state and creator)`), equal to the model `[O 02 A]`.
- **The creator check** of the imperative accounts (`EXISTS … WHERE created_by_user = ?` `[R Auth.scala:160]`): one
  statement with `LIMIT 1`; it is handed to the account adapter as its identity history, as Haystack hands the
  identities its items name `[R shared/service-auth-clickhouse/README.md:11]`.

- **The ids that may be due** (`due`, 2.2): expiry at or before `now`, or state `uploading`, in the order of the
  keys, with the page's limit `[O 03 A]`.

Cost in section 6.3. The catalogue's rule (`CataloguePolicy.Id`, the cursor's format, the fold) is the port's and
does not change (Q254): a cursor made on PostgreSQL is valid on ClickHouse, and the reverse `[I]`.

### 3.4 Each operation as units of the engine

"Credential" is `Auth.live`: `reconciled` (one range read of `account.user`), the merged directory (one more range
with imperative accounts on) and, for a session or an issued token, its row by digest; a configured token is
judged from its file and reads no row `[R Auth.scala:106-108]` `[R shared/service-auth-clickhouse/README.md:80-92]`:
one to four statements `[I]`. Every unit also has its opening read; a unit that may write has the fence's read of
the binding's two rows (5.2) and, when it changed something, its block and its read-back; a unit that changes
nothing sends no block and takes no slot `[R shared/service-auth-clickhouse/README.md:59-61]`.

| Operation | Units | Reads beside the credential | Rows of the block |
|---|---|---|---|
| A request's credential | 1 read | | |
| `init` | 1 write | the admission statement | head, listed, manifest, password |
| `putChunk` | 1 write | head; manifest (kept by the process, below); the file's receipts (a range) | head, receipt |
| `finish` | 1 read; 1 write; file work; 1 write (`ready`) | (2) head, manifest. (3) head, the keys of the artifact's receipts (one statement: 51 ms for 12 000 `[O 02 C]`); the index's reads for a new head (the source, the owners' preferences, the job) and the staged `INSERT` of its chunks; the snapshot | (2) head, listed. (3) head, listed, a tombstone a receipt, the index's rows, the snapshot |
| `delete`, a sweep's deletion | 1 write for each part (2.5), then the files | head, manifest. In a part: a range of the artifact's `-of` rows with the part's limit; or, for an artifact with more snapshots than the last unit may remove, the index's rows (the source is hidden) and a range of its snapshots. In the last: the keys of its receipts, the rest of its grants and snapshots; the index's source, job and accepted rows | a part: three tombstones a grant, or one a snapshot. The last: tombstones for everything that is left |
| `patch`, `rotate` | 1 write; more while grants are left to revoke (2.5) | head, manifest; a range of the artifact's `-of` rows when grants are revoked; the index's reads when the head is ready | head; listed if its content changed; password; three tombstones a revoked grant; the index's rows; a snapshot for a new version |
| `createGrant` | 1 write | head, manifest | three rows |
| `redeem`, `unlock` | 1 write | head, manifest; the one-time grant; one statement over the artifact's `content-of` rows that returns the grants beyond the newest `max - 1` (`trimContent`'s `OFFSET`) | the grant's rows, the trimmed ones' tombstones |
| `info`, `downloadable`, `externalPassword`, `externalInfo`, `contentInfo`, `openContent` | 1 read, the reading side of the gate | head, manifest; a grant by its hash | |
| `status` | 1 read, the reading side of the gate | head, manifest; the receipts of every file of the manifest: the first file's, then the artifact's by ranges of its prefix (2.6): 73 ms for 12 000 `[O 02 C]` | |
| A repair: inside `finish`'s second unit when the tree is incomplete, inside `recover`, and at start for each artifact in `uploading` | part of that unit, or 1 write | head, manifest; the artifact's receipts as for `status`; then file work for each receipt | a tombstone for each receipt whose bytes fail; the head when the state goes back to `uploading` |
| `catalogue`; `snapshot` and start-up's pages (`artifacts`) | 1 read | 3.3; a page of heads is one range read (17 to 68 ms for 1 000 `[O 02 B]`), the manifests by ranges of the same keys, cut below the answer bound. A start reads every manifest of the store once, as it does on PostgreSQL | |
| A pass of the sweeper | 1 read for each page of `due`; 1 write for each id answered; then `sweepGrants` and the cleaner | the statement of `due` over the listed rows; in an answered id's unit the head and the manifest, and for an artifact that is due the reads of `delete` | none for an id that is not due; a deletion's tombstones |
| Sign-in, sign-out, token issue and revocation, the imperative dispatcher | 1 write for each unit of the operation; more while `revokeCredential` answers `true` | the account adapter's; for `revokeCredential` one range of each `-by` kind under the credential's key, with the part's limit | the account rows; three tombstones a grant |
| A query | 2 reads | section 4 | |
| The worker (with `embedding`) | the shared worker's units; each poll is a unit that may write | the retrieval adapter's. The claim's statement reads every job and every source of the namespace, also when nothing is due `[R shared/retrieval-clickhouse/README.md:204-206]`, and Manure has a source for each artifact that was ever ready | a claim's rows; none when nothing is due |
| `sweepGrants` | 1 write a part | one statement over each of `manure.onetime` and `manure.content` (`n1 <= now`, a `LIMIT`) | three tombstones a grant |
| `cleanupOrphans` | 1 write that writes nothing | `ids`: the keys of the heads by a statement of the adapter with its own limit, one for each few hundred thousand keys (a statement over a kind of 400 000 row versions took 265 to 332 ms `[O 02 B]`); the unit's pages are answered from it | none: no slot |
| `observe` | `laidOut`, then 1 read | binding, receipt, destination, whether a head exists (a range of one row) | |
| `migrate` | `createTables`, then 1 write | layout, identity | layout and identity when absent; the account layout |
| `initialize` | 1 write | the binding | the binding when the store has none; always the mark of this start (3.5) |
| `snapshot`, `read` of the root commands | 1 read | identity, binding, destination, receipt | |
| `exclusive` | 1 write | the same | `begin`: the receipt. `finish`: binding and receipt |
| `reproject` | the adapter's own steps (section 4) | | listed rows that differ; the index's rows |

Two things the adapter may do because the engine's reads cost a statement each, both invisible at the ports:

- *The manifest is kept by the process.* A manifest never changes while its artifact exists and ids are 128 random
  bits `[R Auth.scala:14-15]`, so a manifest read once is the manifest of every later unit whose state holds the
  artifact's head; a deletion in this process drops it. A bounded cache (by bytes) then saves the manifest's read
  in each chunk's unit and each file request. With the lease shared, several units use it at once (2.2). `[I]`
- *A chunk's unit asks the index nothing.* `put` of an artifact that is not ready hides its source
  (`index.remove`), a point read on this store. When the head the unit read was not ready either, the source is
  hidden already and the call can be left out. To be held by a case that counts a chunk's statements. `[I]`

### 3.5 The payload and its metadata

**What couples them today** `[R Artifacts.scala:35-58, 128-133, 144-164, 175-221, 243-253]` `[R Payloads.scala:54-150]`:
the payload bytes are never in the database and no step is atomic across the two. The coupling is an order of
writes, a state machine that every crash window resumes, and one cleaner.

| Step | Order | A crash or a failed commit in between leaves | Resumed or cleaned by |
|---|---|---|---|
| `init` | in the unit: stage the directories and the sidecar on the root (synced), then the row | a staging tree no row names. With a commit whose answer was lost: an upload nobody has the id of | `cleanupOrphans`; the idle sweep after `incomplete_session_ttl_s`. The tree is never removed on a failed commit: "committed state may own these bytes" `[R Artifacts.scala:55-56]` |
| `putChunk` | in the unit: write and sync the bytes, the file's directories, then receipt and activity; the answer only after the commit | bytes no receipt names | the next attempt writes them again; `repair` truncates beyond the last receipt and drops a receipt whose bytes do not hash to it `[R Artifacts.scala:165-174]` |
| `finish` | unit: hash the staged tree, mark `publishing`. Then on the root: sync the tree, rename it to `live/<id>`, sync both parents. Unit: mark `ready`, drop the receipts. Then remove the staging rest | `publishing` with the tree staged, or live, or neither whole | `recover`, at the next `finish` and at every start: live whole, then `ready`; staged whole, then publish and `ready`; else repair and back to `uploading` `[R Artifacts.scala:183-194]` |
| `delete`, the sweep | unit: remove the rows. Then remove the trees | trees no row names | `cleanupOrphans` |
| `cleanupOrphans` (every start, every sweep) | one unit: read every id, then remove from `live/` and `staging/` every child that no id names, **inside the unit** | | it is the cleaner |

What the cleaner needs is that no artifact can come to exist whose tree it removes: between its reads and its
removal no `init` may commit, and none that was sent before may still land. PostgreSQL gives that by the advisory
lock, which the cleaner's transaction holds and which a transaction whose `COMMIT` is in doubt holds until the
server has decided it. In a process the gate gives it too.

**On the engine the same order holds, by three properties, and one window that a start closes.**

1. *A block is whole or absent* (I1): a row and everything that goes with it (the receipt with the activity, the
   state with the dropped receipts) exist together or not at all, for every reader and after a crash of either
   process. Every "then the row" above is one block `[R shared/clickhouse-runtime/README.md:41-42]`.
2. *`work` runs once*, and its file work is done before its block is sent: the engine sends the block after `work`
   returned and never runs `work` again, also when it sends the block again
   `[R shared/clickhouse-runtime/README.md:33-34]`
   `[D 5.4]`. So "bytes synced before the receipt" is kept as it is written, and the ports go on saying that `work`
   runs once `[R Search.scala:30]`. Group commit (X3) must not change that. Its members' works run one after
   another, each once, but a member whose work passes a member's bounds (2 s, 2 MiB, 4 096 row versions) is given
   back to its adapter to be submitted alone, which would run it a second time `[C 4.5]`. Groups form from whatever
   waits together, and the account plane's units, the worker's and one artifact operation can. So the storage
   submits every unit of `Metadata` alone. Those of `Artifacts` do file work. Those of the account plane may carry
   a part of a removal, 30 000 row versions where a member is bounded at 4 096: as a member, a sign-out of a
   credential with more than 1 365 grants would be given back each time and the credential stay live. And none is
   frequent enough to gain from a group. Only the worker's units, which are the retrieval adapter's, can be
   members. If chunks are made members (Q-M2 b), one that is given back is failed with its class and not submitted
   again: its client sends it again. `[I]`
3. *A unit that may write is ordered after every commit in doubt.* In a process such units run one at a time, each
   after the one before it is resolved, and while a commit is in doubt the engine starts no other
   `[R shared/clickhouse-runtime/README.md:47-48, 70]`. So the cleaner, run as `engine.write` although it writes
   nothing (2.2), reads its ids at a head taken after every earlier unit of the process was decided, and no unit
   of the process commits while it removes trees. A unit of `read` would not do: it reads at once, beside a commit
   in doubt.
4. *The window: a process that died with a block in flight.* A second live process cannot hold the same root on the same
   kernel (the claim, 1.3). On another kernel nothing of this store excludes one: PostgreSQL's advisory lock at least
   orders two such servers' units and the file work inside them, while here one server's cleaner can remove a tree that
   the other staged after the cleaner read its ids, acknowledged chunks in it included (the upload's `finish` then finds
   the tree incomplete and its chunks are sent again). Two live servers over one store stay unsupported, as they are
   said to be today `[R Artifacts.scala:18-21]`, and only the operator keeps them apart (5.2 says what the fence adds).
   The rest of this item is about one process after another. The server finishes an `INSERT` its client gave up
   `[D 2.8]`, so within 60 s of that unit's opening read a block of the dead process can still land, after the next
   process's cleaner has read its ids. PostgreSQL has no such window: the dying session keeps the advisory lock until
   its transaction is decided. Left open, it could leave an `init`'s row without its staging tree (nobody was given the
   id; a chunk's unit makes the directories it needs again and `repair` stages again `[R Payloads.scala:80-87]`
   `[R Artifacts.scala:166]`), or a deletion's rows gone after start-up recovered the artifact (the next sweep's cleaner
   removes its trees): nothing that serves wrong bytes or loses acknowledged ones. `[I]` **A start closes it by
   committing first.** A block in flight was sent for the slot after the head its unit read, and it can land only while
   that slot is free (I2, I6) `[R shared/clickhouse-runtime/README.md:44-46]`. So the storage's unit of the binding
   (`initialize`) always writes one row, the mark of this start, where on PostgreSQL it writes nothing when the binding
   is stored. That unit takes the next slot: either it lands, and every block an earlier process sent can no longer
   land, or such a block landed first, the unit is refused `conflict-with-writer`, the start ends, and the next start
   reads what landed. Recovery and the cleaner run after it. No port changes: what `initialize` prepares beside the
   binding is the store's own `[R RootBindingStore.scala:41-44]`. `[I]`

After a restart of the ClickHouse server the first writing unit of the process fails `store-unavailable` and
nothing of it exists `[R shared/service-auth-clickhouse/README.md:142-144]`: for Manure one request answered `503`,
whose file work, if it had any, is the same when made again.

### 3.6 Each guarantee of section 1, and how it is kept

| Guarantee | PostgreSQL | On the engine |
|---|---|---|
| A change of several tables is whole or absent (artifact with its projection, password, grants' revocation, receipts) | one transaction | one block (I1) |
| The quota and the session limits are exact | the advisory lock, then `SUM` and `COUNT` | the admission statement at the unit's head; the unit lands only if nothing committed since (I6); in a process the queue |
| A one-time grant is redeemed once | `FOR UPDATE`, then `used` | the grant read at the head, `used` in the block (I6) |
| At most one binding; `finish` a compare-and-set | the singleton key; `UPDATE … WHERE identity = ?` | one key; the row read at the head and compared; the slot |
| One receipt for ever, `pending` then `applied` | keys, checks, the trigger and the check of the trigger: a change by ordinary SQL is refused, and a guard that was disabled or altered is noticed `[R PostgresRootSql.scala:44-48]` | the adapter writes the key twice at the most and refuses a `begin` on a store that has one. In the trigger's place stand the privileges of the service's user, which may not update or drop anything in place `[R nix/clickhouse/README.md:165-166]`; collection's grant will let it delete rows (Q278). The store keeps no check of its own, which the port allows ("where the store keeps a guard" `[R RootBindingStore.scala:91-92]`). The log could be one: question Q-M7 |
| A second receipt of a chunk, a second grant under one hash | the primary key fails the transaction | a read of the key in the unit; the unit fails as a store's own failure |
| A receipt, grant, password or snapshot of an unknown artifact | the foreign key fails the transaction (memory: a refusal `[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:136, 142, 148, 154, 158]`) | a read of the head in the unit (N3, N6) |
| A deletion takes the dependent rows | `ON DELETE CASCADE` and the explicit deletes | tombstones in the block (N3) |
| Bytes kept exactly, NUL included | `bytea` | `String` columns and JSON bodies `[D 3]`; observed for names, tags, hostnames and creators with U+0000 in typed columns and parameters `[O 02 A]` |
| The catalogue's order and matching | `bytea` comparison, `position` | 3.3 `[O 02 A]` |
| A unit's reads follow every earlier unit's writes | the advisory lock under read committed | one state a unit; the queue; the slot |
| A query delivers no hit of another version | the confirmation of each hit in the unit `[R Search.scala:156-160]` | the same calls, all of one state |
| Durable when the answer is given | `COMMIT` | the synced part and the read-back; power loss not tested |

## 4. The search

**What `SearchStore` promises, and what it leaves to the store (Q254
`[R docs/drafts/20261130-1135-storage-ports-plan.md:1047-1049]`).** Fixed by the port and by `SearchProjection`, the
same on every store `[R Search.scala:74-130]`:

- identities: one source an artifact id; the version is the SHA-256 of the artifact's wire form, its manifest's
  paths and its expiry's bits; the audience is one principal for all managers; the owner is the creator;
- stored data: the chunks (the name, each manifest path, each tag, the hostname, the project path, with their
  provenance), the exact attributes (visibility, kind, creator, a key for each tag, hostname, project path), the
  expiry as an exact number, and the snapshot of each projected version, which is what a hit of that version shows;
- limits: a text of at most 4 096 characters, a page of at most `max_list_limit` hits, no cursor (a query with one
  is refused) `[R Search.scala:140]`; scope (expiry at the query's instant, audience, filters, the owners' indexing
  preferences) before every count and limit; `pending` for an artifact in scope whose vectors are not published;
- delivery: a hit is delivered only after `visible` confirmed it and its snapshot was read in the same unit
  `[R Search.scala:30-35]`.

Backend-defined: the lexical query language, ranking, scores and the order of equal scores. The contract suites
assert which artifacts are found, with what pinned metadata and counts, never a score
`[R manure/backend/README.md:287-288]`.

**Manure's search becomes rows of the shared retrieval adapter, and one kind of its own.** It is the shared
retrieval port already, on both stores `[R PostgresSearch.scala:12-13]`
`[R manure/backend/src/test/scala/manure/MemoryMetadata.scala:97-101]`.
On the engine: `ClickHouseRetrieval("manure", profile, CandidatesPerLeg, Some(PreferenceRows(…)))` bound to the
account adapter's preference rows of `IndexingService.Manure` by `IndexingPreferenceLayout`, as Haystack binds its
own `[R shared/service-auth-clickhouse/README.md:114-128]`; `index.on(view)` inside the units of `Metadata` and
`index.reads(view)` inside a query's `[R shared/retrieval-clickhouse/README.md:10-18]`; `SearchStore.indexing` is
`index.units(engine)`. The snapshots are `manure.search-version` (3.2). Nothing else is Manure's own.

**What a user of a ClickHouse deployment finds different** (allowed by Q254, to be said in the README):

- The lexical rule is `words-v1`: every word of the text must be in a chunk, a word is a run of letters and digits,
  no stemming, no query syntax `[R shared/retrieval-clickhouse/README.md:116-127]`. It is the in-memory index's rule,
  on which `SearchContract` passes today, so its cases need no change `[I]`. PostgreSQL's English stemming and
  `websearch` syntax are not there: `reports` does not find `report`.
- The semantic leg is an exact scan of the vectors in scope `[R shared/retrieval-clickhouse/README.md:128-131]`.
  **Manure's scope is the worst case for it**: every manager searches one audience, so a query without a filter
  scans every vector of the index, and every manifest path is a chunk with a vector, up to 10 000 an artifact
  `[R Search.scala:16-17, 94-98]`. At 0.5 to 1.4 s a GiB of vectors `[D 0]`, 250 000 paths of 1 024 dimensions are
  a second a query; PostgreSQL walks an approximate index there. Question Q-M5.

**Start-up's `reproject`** is the store's own operation `[R Search.scala:40-44]`. On PostgreSQL it is a transaction
for each 1 000 artifacts that writes every match column and tag row again and calls `put` for each artifact
`[R PostgresSearch.scala:53-67]`. On the engine it must cost what changed, as Haystack's start does since S2-H4
`[R shared/retrieval-clickhouse/README.md:79-110]`: for a page of heads, the listed rows read by one range and
written only where they differ, the snapshots by one range, and the index through `outstanding` and `putAll`, which
read the sources' rows by ranges and stage nothing for a head that is projected as it is. A step is a bounded
number of artifacts and of their chunks (Haystack: 32 items and 8 MiB a unit `[D 6.4]`). `backfillPublishedOwners`
is called for each ready artifact today `[R Search.scala:122]`; what it costs on this store was not read (section
11).

**Cost of a query**: two units that only read; in the second, the index's statement, then for each hit `visible`
and the snapshot's point read. Haystack measured a lexical query of 10 hits at 333 ms on this store against 12 ms
on PostgreSQL, most of it the delivery check hit by hit `[R haystack/server/README.md:364-365]`
`[R docs/drafts/20261130-1135-storage-ports-plan.md:1040-1041]`. Manure's has the same shape, and its page may hold
`max_list_limit` hits, 200 by default: two statements a hit (`visible`, the snapshot) are some three seconds for
such a page as the adapter is built (400 point reads in one unit took 3.5 s `[O 04 C]`). The credential, which a
query checks again for each hit, is read once in the unit (N6). `[I]` Such a query is two units that only read.
With the lease shared it holds one of the readers' eight places for those seconds and nothing else: beside it a
writer and four readers went on as without it `[O 04 C]`. With the root monitor around `work` (Q-M3 b) it would hold
every other unit of the process for as long as it lasts, each credential check and each chunk included.

## 5. The root binding and the root migration on ClickHouse

### 5.1 What stays outside the store

The claim on the payload root, the root lease, the marker file, the Kubernetes authority and the verification of
the root against the store's observation are file and API work of the process and do not change
`[R RootOwnership.scala:22-60]` `[R RootIdentityMigration.scala:84-108]`. The store's part is three rows of
`manure.root` (3.2) and the units of 3.4. A start goes through `Main.startup` as on PostgreSQL: observe, verify the
root outside the store, lay out, adopt and compare in one unit `[R Main.scala:108-151]`.

### 5.2 The fence that replaces the client sample (P6)

**What the sample is for.** Each unit of the root commands first requires that PostgreSQL shows no other client
backend of this database `[R PostgresRootSql.scala:29-30]`. On one kernel the claim on the root already excludes a
second process of the service; the sample is what notices a server that runs elsewhere on the same store, as a pod
that was not yet stopped on the node the volume came from (the cases "explicit migration handles a prior-node legacy
binding", "the commands refuse while another client of the store is connected"
`[R manure/backend/src/test/scala/manure/RootMigrationContract.scala:128, 387]`). It is one sample: it keeps nobody
out afterwards, and it does not see a session of another role `[R RootBindingStore.scala:80-85]`.

**What ClickHouse can show a service's user** `[O 01 C]`: not the running statements (`system.processes` is refused
with code 497); no query or session log on the server the suites own; the writers registered in `incarnation`, but
those are every writer since the server started, alive or dead. There is nothing to sample.

**The fence.** A process remembers what its start observed of `manure.root`'s two rows and accepted: the receipt
(its plan's hash and status, or none) in every mode, and the binding's bytes in the modes that enforce one
`[R Main.scala:112-116, 146-150]`. Every unit that may write reads the two rows in its own state and compares: the
units of `Metadata`, and those of `SearchStore`, which are the worker's (`indexing`) and the `transaction` that a
query falls back to when the declared directory changed (2.2). The units of the root ports are the ones that
change these rows and are not fenced. If the rows are not what the start accepted, the unit fails
`root-binding-changed`, writes nothing, and the process ends
(`manure failure stage=serve code=root-binding-changed`), as it ends on `store-fault`; its next start goes through
the whole verification. Because a writing unit lands only in the slot after the head it read (I6), nothing can be
committed under the old binding once the migration's first unit, which writes the receipt, has landed: observed
with the engine's statements for a writer that read the binding, lost the slot to the change, and for one that
opened after it `[O 01 E]`.

| | The sample (PostgreSQL, memory) | The fence (ClickHouse) |
|---|---|---|
| A server that runs elsewhere and is idle while the command runs | the command is refused, `migration-active-clients`; the operator stops the server | the command passes; the server fails its next writing unit and ends |
| File work of that server that is already inside a unit when the receipt lands | does not arise: the command is refused while the server is connected | not stopped: the fence refuses writes to the store. A cleaner whose unit opened before the receipt writes nothing, so nothing refuses it, and it goes on by the ids it read; the server is noticed at its next writing unit, a sweep interval later at the latest |
| A server that connects after the sample | not noticed; it goes on under the binding it verified at its start | refused at its next writing unit, whenever that is |
| A session of another account | not seen `[R PostgresRootBinding.scala:40-43]` | refused if it writes through this storage; an administrator's own statement is seen by nothing on either store |
| Cost | one statement a unit of the commands | one point read in each writing unit (5 to 8 ms `[D 5.9]`), none once the unit's reads are one statement (X2) |
| A server in the mode `unsafe-off` or `inode-anchored` | seen as any client is | fenced by the receipt, which a root-identity migration writes in its first unit and which no start in those modes accepts `[R RootOwnership.scala:24-25]`. In `unsafe-off` the binding is not compared, as that mode's start does not compare it `[R RootOwnership.scala:58]` |

No build that can use a ClickHouse store is without the fence: it lands with the storage (S2-M2), before a
configuration can select the store (S2-M4).

**What the fence does not stop.** It refuses a unit's writes to the store and does not reach file work. The case that
matters is the cleaner of a server elsewhere whose unit opened before the receipt landed. It lists `live/` and
`staging/` right after it read its ids and removes what they do not name `[R Payloads.scala:147-150]`: of the new
server's trees, those staged before that listing. The new server stages nothing before the commands have ended and its
own start is through, so this needs an old cleaner that was held up for that long between its read and its listing (a
slow removal of earlier orphans, a stopped process). What it then removes is a new upload's staging tree, whose chunks
are then sent again (3.5, item 4), or, after a longer stop, a published tree, which is lost. PostgreSQL excludes both:
by the sample for the command, and between two servers by the advisory lock. Two ways to close it here: by time, as the
engine's collection is safe by time and not by coordination `[D 5.8]`: no unit's file work outlives the unit's bound
(the cleaner and a repair stop at their unit's deadline and go on in a later unit, which Q-M6 (c) needs as well), and
`migrate-root-identity` waits out that bound, a minute, between its first unit and its last (a host that was suspended
across that minute is what remains); or by presence rows (Q-M1 b). Neither was built or tried. `[I]`

Units that only read are not fenced: a root-identity migration changes the binding's form and never the root it
names (`legacy.inode == observed.inode` is required of a plan `[R RootMigrationPlan.scala:15]`), so a reader
serves the right bytes either way. `[I]`

The two contract cases that hold the sample (`RootBindingContract` "every unit of work refuses while another client of
the store is connected…" and the case of `RootMigrationContract` above
`[R manure/backend/src/test/scala/manure/RootBindingContract.scala:256]`) stay cases of the stores that sample; the
ClickHouse leg gets the fence's cases in their place (at the level of a unit in S2-M2, of a started service in S2-M3).
An alternative that keeps the sample's shape, presence rows with a lease, and one that moves the fence into the server,
a store epoch as a fourth `CHECK`, are options of Q-M1; the second was tried as far as its statements go `[O 01 D]`.

### 5.3 The store's name and number

`RootMigrationDatabase` records the address, the account, and "the name and the number the store has for itself",
so that a plan made for one store is stale on another `[R RootBindingStore.scala:68-72]`. On ClickHouse: the
configured URL and user; the database's name; and the number of `manure.store`'s row, 63 bits drawn when `migrate`
first lays the store out, as the in-memory store draws its own.

ClickHouse has a number of its own for a database, and a service's user can read it: the row of its own database
in `system.databases` and no other, with a UUID that stayed through a kill and a start of the server and was
another for a database dropped and created under the same name `[O 01 A]` `[O 01 B]`. The row is preferred because
it needs no system table and no particular database engine, and a cold copy of the server's directory carries it
as it carries the UUID. Either keeps the sentence. `[I]`

### 5.4 What the on-demand checks will need

- `manure-portable-root` (the root authority and the root binding; a guest that runs the native executable with an
  owned PostgreSQL `[R nix/tests/manure-portable-root.nix:1, 34]`): a second lane in which the probe's
  configuration names ClickHouse and the guest starts the server of `with-owned-clickhouse.py`. The probe's steps
  through the commands are the same; its step for another client changes with Q-M1. The guest's store image gains
  the ClickHouse package.
- `manure-vm` (the modules, the nginx and TLS edge, the Home Manager client): a variant with the managed provider
  (`ponygirls.serviceClickhouse`) and `storage = "clickhouse"`, as `haystack-clickhouse-vm` is for Haystack
  `[R docs/drafts/20261130-1135-storage-ports-plan.md:187]`.
- Both are VM checks with deadlines inside the guest and need a quiet host
  `[R docs/drafts/20261130-1135-storage-ports-plan.md:73-76]`.
- **For the lease's kind** (2.2). `manure-portable-root` guards root authority and the binding `[R AGENTS.md:28-30]`, so
  the slice that changes `RootLease` (S2-ML) runs it and reports it, as it stands: its steps then show that the
  exclusive kind is the lease that was there (the held root refused to a contender and across network namespaces, a
  foreign volume, a tampered marker and a copied inode refused at a start, the restored root served again
  `[R manure/tests/portable_root_probe.py:247-295]`). Its ClickHouse lane, when it exists, gains one step that no lane
  has today: while the service runs, the root's path is made to name another inode, as the probe's copied-inode step
  does before a start `[R manure/tests/portable_root_probe.py:276-288]`; a request that reads and one that writes are
  then both refused, nothing was written to the store and no file of the copy was opened or created; with the root put
  back both succeed. Today the validation under a running lease is held by the server module's scenario alone
  `[R manure/server/src/test/scala/manure/storage/FilesystemBehavior.scala:280-302]`: no backend suite and no step of
  the probe replaces the root under a started service (`RootReplaced` is named in `manure/server` only). The second
  validation, the one before a block is sent, is held at the level of a unit by a case of S2-M2: the root replaced while
  a writing unit is inside `work`.

## 6. Write load and size

### 6.1 What was reused, and what was measured here

Not measured again: the cost of the engine's statements and of a unit. From the engine's design, second run, native
server, at the median: opening read 7.3 ms, point read 7.1, range read 7.3, commit `INSERT` 18.8, read-back 6.6
`[D 5.9]`. From Chronicle's design, on a `control` of 341 000 rows with the 40 settings the engine now sends:
opening read 6.3 ms, point read 8.4, range read 9.2, commit 16.6 (mean 20.2), read-back 5.6, a staged `INSERT` 13.5
to 24.4; all reads of a unit in one statement (X2) 17.1 ms for six to ten rows `[C 4.3]` `[C 4.4]`. A row of 1 MiB
read whole: 16 ms `[R docs/drafts/20261201-1717-chronicle-clickhouse-design/results/05_large_rows.txt:11]`. One queue
carries 10 to 25 writing units a second of the kind the services make `[D 5.9]`.

Measured here, because no design had them: Manure's three statements over the listed rows at three sizes
`[O 02 B]`; blocks of 12 000 and 45 000 small row versions, and the reads of an artifact's receipts `[O 02 C]`.
Host: 128 cores, 1-minute load 30 to 47 during experiment 02 (each line of the raw output has it).

No unit of Manure was run through the engine: the figures below are sums of those statements. `[I]`

### 6.2 Units and statements, operation by operation

A unit that writes holds the queue from its opening read to its read-back; the file work inside `work` is in that
time too and was not measured.

| Operation | Statements as the engine is built | Queue time `[I]` | With X2 |
|---|---|---|---|
| A chunk (`putChunk`): opening read; the fence's read (5.2); credential 1 to 4; head; manifest unless kept; the file's receipts; the index's source unless left out (3.4); block; read-back | 7 to 12 | 62 to 120 ms, and the write and sync of the chunk. Observed for 8 statements, without the file work: 66 ms alone, 80 ms beside eight units that read without the gate `[O 04 B]`; 129 ms from asking for the gate beside eight threads of file requests, with which it alternates there `[O 04 D]` | 4 statements, about 46 ms |
| `init` | 5 to 8 and the admission statement | 60 to 110 ms and the admission (10 to 50 ms, 6.3), and the staging | |
| `ready` at 12 000 receipts | 9 to 12, a staged `INSERT` of the chunks, a block of 12 000 tombstones (48 ms `[O 02 C]`) | 0.15 to 0.25 s | |
| `delete` at the default limits' worst | 9 to 13 in its last unit, with a block of up to 42 000 tombstones (the receipts and a last part of grants; 45 000 took 141 ms `[O 02 C]`); before it a unit for each further 10 000 grants | 0.3 to 0.4 s, and about 0.2 s for each part before it | |
| A repair of an upload of 10 000 files (`finish`, `recover`, a start) | 5 to 9, and a block of the failed receipts' tombstones | 0.15 to 0.25 s of statements; beside them the file work for every acknowledged chunk (2.6), not measured | |
| A part of `revokeCredential` (10 000 grants) | 5: two ranges of `-by` rows, a block of 30 000 tombstones | about 0.2 s | |
| `unlock`, `redeem`, `createGrant`, `patch`, `rotate` | 6 to 10 | 50 to 100 ms | about 46 ms |
| Sign-in, sign-out, a token | the account adapter's | as Haystack's on this store | |
| The worker's poll (with `embedding`), each `pollIntervalMs` | 2: the opening read and the claim's statement over every job and every source of the namespace; no block when nothing is due | 26 ms a poll at 1 030 sources `[R shared/retrieval-clickhouse/README.md:204-206]`; by the growth of a statement over a kind `[O 02 B]`, some 110 to 130 ms at 10 000 sources and 0.5 to 0.6 s at 100 000 | |
| A pass of the sweeper with nothing due, each `sweep_interval_s` | 1 read (`due`), then two units that write nothing unless there is something to remove: `sweepGrants` (a statement over each grant kind) and the cleaner (the heads' keys; the root's two directories listed) | the read 11 ms at 1 000 artifacts, 38 at 10 000, 97 at 100 000 `[O 03 B]`, beside the queue; the two units some tenths of a second of statements, growing with the grants stored and with the heads' versions `[I]`; and inside the cleaner's unit its pass over `live/`, file work that grows with the square of the artifacts (2.6): tenths of a second at 10 000 and tens of seconds at 100 000 by arithmetic, to be measured in S2-M2 | |
| In that pass, each id that `due` answers (an upload in progress, an expired artifact) | 3 to 4, no block unless it deletes | 17.5 to 22.4 ms `[O 03 B]`; for a deletion the row above | |

Every unit that writes has the fence's read of 5.2, one point read of 5 to 8 ms, if Q-M1 is answered (a): it is
counted in the chunk's row and adds that much to each of the others. With X2 it is one more row of the unit's one
statement.

**The upload path is Manure's write load.** One unit a chunk, so 8 to 16 chunks a second for the whole service while
nothing else is in the queue, the file work aside (observed for a unit of eight statements: 14.5 a second alone; 12.3
beside eight units that read without the gate, as a credential check, a catalogue page or a query does `[O 04 B]`; 7.4
beside eight threads of file requests, which take the gate's other side, so that chunk and readers alternate `[O 04 D]`.
With the root monitor around `work`: 3.2 beside the first and 2.7 beside the second, and one unit in the 3.5 s that a
long read lasts `[O 04 C]`): 8 to 16 MiB/s at the default chunk of 1 MiB, four times that at the largest chunk the
configuration admits (4 MiB `[R Domain.scala:85]`). An artifact of 2 GiB is 2 048 chunks: two to four minutes of queue
time. PostgreSQL was not measured here; Haystack's item commit, a unit of the same shape, takes 6.6 ms there against 84
ms on this store `[R haystack/server/README.md:364]`, so the same upload is of the order of 15 to 30 s of transactions
`[I]`. While an upload runs, every other unit that writes waits behind one chunk at the most.

**What is in the queue whatever the requests do.** With `embedding` configured, the worker's poll: at a poll each
second, the interval of the README's example `[R manure/backend/README.md:179]`, it takes 3 % of the queue at 1 000
artifacts, 11 to 13 % at 10 000 and over half at 100 000, and the chunks' rate falls by as much (6.5, Q-M8).
Without `embedding` there is no worker and no poll `[R Search.scala:183-190]`. The sweeper, with `due`, takes its
two units and one for each upload in progress, every five minutes. As the code stands it would take a unit for
each stored artifact, 3 minutes of every 5 at 10 000 artifacts `[O 03 B]`: that is why `due` belongs to the first
slice (2.2).

What requests write beside chunks is at a person's pace: a publication is three units, a deletion one, an unlock
one.
The writer queue of the production configuration holds 64 waiting units for 30 s at the most
`[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37]`; Manure's own gate
puts at most one artifact operation into it at a time, beside the account plane's units and the worker's.

### 6.3 Reads

| Read | Statements | Time `[I]` unless marked |
|---|---|---|
| A unit of a file request (`contentInfo`, `openContent`): opening read; head; manifest unless kept; for a private artifact the grant and the credential | 2 to 8 | 15 to 75 ms; 33 ms observed for 4 statements. Eight such units at a time (the readers' admission `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37]`) where the lease is shared: 233 a second, each still 33 ms `[O 04 A]`. With the root monitor around `work`: 32 a second however many read, 246 ms each with eight at it. Figures without the gate: beside an upload a file request alternates with the chunks (below) |
| A file of a hosted artifact: two such units, `contentInfo` and then `openContent` `[R Http.scala:484, 499]` | 4 to 16 | 30 to 150 ms |
| A management download: three units, the credential, `downloadable`, `openContent` `[R Http.scala:95, 416, 499]` | 8 to 19 | 60 to 180 ms |
| A request's credential | 2 to 5 | 15 to 43 ms, beside the queue |
| `status` of an upload of 10 000 files | 4 to 9 | 0.1 to 0.2 s: its receipts by ranges of the artifact's prefix, 73 ms for 12 000 `[O 02 C]` |
| A query of 200 hits (section 4) | about 400 | some 3 s as the shared adapter is built (3.5 s `[O 04 C]`): one reader's place for that long |
| A statement over the listed rows (a catalogue page by any sort, a literal query, tags, the admission, the creator check): 1 000 artifacts | 1 | 9 to 15 ms `[O 02 B]` |
| the same, 10 000 artifacts | 1 | 40 to 50 ms with one version of each row, 48 to 70 with four `[O 02 B]` |
| the same, 100 000 artifacts | 1 | 194 to 248 ms, 265 to 332 with four versions `[O 02 B]` |
| The page's artifacts read whole | 2 point reads an artifact as built; one statement a page with X2 | about 3.4 s for 201 artifacts as built, one reader's place for that long; tens of ms with X2 |
| A page of 1 000 heads (start-up, the sweep) | 1 range; for start-up also the manifests' ranges | 17 to 68 ms at 1 000 to 10 000 artifacts, 56 to 216 at 100 000 `[O 02 B]`; a start reads every manifest once, 16 ms a MiB `[R docs/drafts/20261201-1717-chronicle-clickhouse-design/results/05_large_rows.txt:11]` |

**What a read waits for** (2.2). A read with the gate (a file request's units, `info`, `status`) waits there for the
mutating operation in progress: a chunk's unit (66 ms and its write and sync), a publication with its three units and
its file work, a deletion with its trees, the cleaner with its pass (2.6). Beside an upload that sends its chunks back
to back, chunk and readers alternate: one writer and eight threads of file requests made 7.4 chunks and 60 file-request
units a second, each unit 127 ms from asking for the gate, where the readers alone make 241 a second at 31 ms
`[O 04 D]`; S2-M2 measures it through the service. Such a read's open waits for other opens only, and the closing of its
handle for the directory operation in progress. A read without the gate (a request's credential, `catalogue`,
`snapshot`, a query) waits for a reader's place and for nothing else, where the lease is shared. With the root monitor
around `work` (Q-M3 b) every read also waits for each unit body in progress, and makes each wait (with one permit, the
same writer and readers made 2.7 chunks and 21 units a second, each 363 ms `[O 04 D]`): a catalogue page as built and a
query of 200 hits would each stop every credential check, file request and chunk of the service for some three seconds,
until X2 for the page and until the shared adapter confirms hits together for the query; a hosted page of 50 files,
which is 100 such units, would take some 3 s however the browser asks `[I]`. On PostgreSQL every read waits for the one
body in progress too: for under a millisecond of statements `[O 05]`, and for that body's file work beside.

Every statement over the listed rows reads the whole kind, whatever it selects. With one version of each row that
is 4 to 5 ms for each 1 000 artifacts at 10 000 artifacts and 1.9 to 2.5 ms at 100 000; four versions of each row
add 20 to 40 % (0.7 to 0.8 ms for each 1 000 row versions at 400 000) `[O 02 B]`. That is why the rows are small
and written only when they change (N4), and why collection
matters: a deleted artifact's versions are read by every such statement until a pass removes them. PostgreSQL
answers the same page from an index in a time that does not grow with the catalogue.

### 6.4 What grows with what

| Grows | With | Until |
|---|---|---|
| Headers and the start's chain check | every unit that writes: every chunk, every grant | collection; 1 000 000 headers are 1.0 s a start `[R shared/clickhouse-runtime/README.md:189-191]` |
| Versions of `manure.artifact` | every chunk (the activity) | collection. Read by point and by range only |
| Versions of `manure.listed` | an artifact's `init`, `publishing`, `ready`, each patch that changes a listed value | collection. Read by every catalogue page |
| Tombstones | each receipt at `ready`; each grant swept, trimmed or revoked; everything of a deleted artifact | collection |
| Staged chunks and vectors | one row for each name, path and tag of each projected version of an artifact | collection of stages nothing names `[C 3.4]` |
| The manifest kept by the process | the artifacts in use | its bound in bytes |
| The worker's poll (its statement) | the jobs and sources of the namespace: a source for each artifact that was ever ready, and their versions | collection for the versions; the count stays |
| The sweeper's pass | its units with what may be due (uploads in progress, expired artifacts); its statement of `due` with the listed rows; the two statements of the grants' sweep with the grants stored; the cleaner's with the heads' versions | collection, for the versions |

An installation at the default quota that was filled once (20 GiB in chunks of 1 MiB) has written about 20 000
headers and 45 000 row versions for its uploads: some tens of MiB of log, and a chain check of 20 ms. `[I]`

### 6.5 Whether anything needs a coarse operation or a batch

- **The removals that no limit bounds** (`sweepGrants`, `revokeCredential`, `revokeArtifact`, `delete`): in parts
  (2.5), since one unit is bounded.
- **An artifact's receipts**: read once in a unit (2.6), where the business logic asks file by file.
- **The sweeper's pass**: `due` (2.2), so that its units follow what may be due and not what is stored.
- **The worker's poll**: a unit in the writer queue whose statement grows with the artifacts. It is the shared
  worker's and the shared adapter's, and Haystack has it too `[D 6.4]`. What a deployment of Manure can do alone is
  a longer `pollIntervalMs`: the worker sleeps it only when idle or after a failure
  `[R shared/model-http/src/main/scala/ponygirls/retrieval/IndexingWorker.scala:112-115]`, so it delays the first
  job after a pause and nothing else. Question Q-M8.
- **`reproject`**: the adapter's own batches (section 4).
- **The catalogue's page**: its artifacts in one statement (X2).
- **Chunks**: no coarse operation of the port would help. What multiplies the rate is several chunks in one block,
  which is the engine's group commit (X3, Q277), and it can form a group only from units that wait in the queue
  together: today the process gate lets one artifact operation in at a time, and the storage submits the units
  of `Metadata` alone so that no work runs twice (N1). Letting chunks pass beside each other and be members is a
  change of `Artifacts` and of that rule, not of a port, and has its own analysis: which of the gate's exclusions
  a chunk needs (against the cleaner, against the publication and the deletion of its own artifact), and that a
  chunk given back for a member's bounds is failed and sent again by its client. Question Q-M2.
- **A query's delivery check**: hit by hit in the shared adapter; on the plan's list for all services.

## 7. Configuration and deployment

### 7.1 The configuration

```json
"storage": "clickhouse",
"clickhouse": {"url": "http://127.0.0.1:8123", "database": "manure", "user": "manure",
               "passwordFile": "$CREDENTIALS_DIRECTORY/clickhouse-password", "startWaitMs": 120000}
```

- **Key style.** Manure's top-level keys are snake_case (`data_dir`, `chunk_bytes`), but the section this one
  stands beside, `database`, has the shared camelCase members already (`jdbcUrl`, `passwordFile`,
  `limits.maxConnections`, `startWaitMs`) `[R Config.scala:144, 161-169]`. So the section takes Haystack's members
  as they are `[R haystack/server/README.md:262-266]`, and `storage` is one word. The shared rendering of
  `nix/lib/service-clickhouse-options.nix` then fits without a second form
  `[R nix/lib/service-clickhouse-options.nix:149-157]`; the plan's note that Manure would need its own
  `[R docs/drafts/20261130-1135-storage-ports-plan.md:810-812]` does not apply to this section. `[I]`
- **Rules, as Haystack's** `[R haystack/server/README.md:268-283]`: `storage` absent or `"postgresql"` selects
  PostgreSQL; a section that is present is validated whichever store is selected (the migration tool reads both);
  `database` becomes optional when ClickHouse is selected (it is required today `[R Config.scala:161]`); an unknown
  `storage`, a selected store without its section and a member the section does not have are configuration
  faults, at `check-config` too, which reaches no store. The engine's bounds are its production values. With
  ClickHouse selected the limits check of 2.5 is part of `Config.validate`.
- **The wiring** (`StorageWiring`, the one place that names a store `[R plugins/ManurePlugin.scala:26-42]`): the
  start's wait is `ClickHouseWait.await`; the process's one engine is
  `ClickHouseEngine.resource(EngineConfig.production(endpoint))`; the store of the root commands is an engine of
  their own process; the gate's kind and the lease's are *shared* (2.2, Q-M3); `failure` names the engine's failure
  types.
- **A root is not adopted by a second store.** Once a configuration can select the store, a root could come to be bound
  by both without the tool. A deployment that was started on PostgreSQL and holds no artifact has `storage` switched to
  ClickHouse; the ClickHouse store's first start finds no binding in its store and no tree on the root, and adopts it
  `[R Main.scala:130-135, 146-149]`. After uploads, a start on the PostgreSQL store (the previous system generation)
  finds its own binding and no artifact, skips the check for unexpected trees because a binding is stored
  `[R Main.scala:125-130]`, and its cleaner removes every tree `[R Artifacts.scala:242-253]`. The retirement of 8.2 does
  not cover this: no tool ran. So a start whose selected store holds no binding does not adopt while the configuration's
  other section names a store that holds one for this root: it observes that store, read only, as a start observes its
  own, and ends `root-bound-elsewhere`; also when that store cannot be reached, since an adoption is made once in a
  deployment's life and can wait. The way it names is `migrate-store`, which carries the accounts such a deployment has
  even without artifacts and retires the source by the row every build refuses (8.2). It is the one case in which a
  start reads the store that is not selected; a store that holds its binding starts without a look at the other. Not
  covered: a configuration from which the other section was removed before that first start; a store restored from a
  backup; and an earlier build, which has no such refusal. The last is the case in the other direction: a ClickHouse
  store adopted the root and holds no artifact; the previous system generation, on a PostgreSQL database that holds no
  binding, starts, finds no tree and adopts `[R Main.scala:130-135, 146-149]`; after uploads there, a start on
  ClickHouse finds its own binding and no artifact, skips the check for unexpected trees `[R Main.scala:130]`, and its
  cleaner removes every tree. A mark on the root that names the store that owns it would cover the first two, for the
  builds that know it and for no earlier one (Q-M4 c); it does not cover the third, since the earlier build writes no
  mark. The third is covered only if a start also looks at the other section's store when its own store is bound and
  holds no artifact, and refuses beside a store that is bound to the root and not retired: one more read at each start
  of a deployment that holds no artifact, and the same refusal while that store is out of reach. Not specified here: an
  option of Q-M4. The refusal of a first adoption is built in S2-M4. `[I]`
- **A start** keeps its order and its stage names `[R Main.scala:80-155]`: the claim on the root first, then
  `database-wait`, `database`, the observation, `schema`, the unit of the binding, `auth`, `reconcile`,
  `projection`, `bind`, `serve`. The codes are this store's (`clickhouse-unreachable`, `store-unavailable`,
  `conflict-with-writer`, …), from `ClickHouseStart.known` `[R shared/clickhouse-runtime/README.md:120-124]`.
  `serve` also ends when the engine raises its fault (`code=store-fault`) or the fence of 5.2 refuses a unit
  (`code=root-binding-changed`).
- **What a deployment provides**: one self-hosted, non-replicated server of the 26.10 line, the database, and a
  user that may create tables and read and write in it `[R haystack/server/README.md:322-327]`. The engine's five
  privileges suffice for Manure's kinds, which add no table of their own beside the retrieval adapter's
  `[R nix/clickhouse/README.md:146-163]`; collection will add the two of Q278.

### 7.2 The native executable

The backend's build gains the three ClickHouse modules (`clickhouseRuntime`, `serviceAuthClickhouse`,
`retrievalClickhouse`) `[R build.sbt:194]`. The engine's client is the JDK's `HttpClient`, which Manure's native
image ships already `[R shared/clickhouse-runtime/README.md:326-327]`, and the storage uses no reflection, as
Haystack's does not; Haystack's native executable passed its transport suite on ClickHouse without a change of the
image's configuration `[R docs/drafts/20261130-1135-storage-ports-plan.md:189]`. Open, as there: no heap bound (the
manifests the process keeps are bounded by the storage itself), and HTTPS to ClickHouse needs a trust store given
to the static image `[R docs/drafts/20261130-1135-storage-ports-plan.md:1139-1145]`.

### 7.3 The Nix modules

`smind.services.manure` and `smind.hm.services.agentic.manure` gain `storage` and `clickhouse` from the shared file
(`options`, `assertions`, `readiness`, `render`, `backupWarning`) and call `service-database-options.nix` with
`optional = true` `[R nix/lib/service-clickhouse-options.nix:62-124]` `[R nix/lib/service-database-options.nix:5]`
`[R nix/nixos/manure.nix:87, 313]`. The selected store's password is loaded as a credential
(`clickhouse-password`); the unit is ordered after and requires the selected store's readiness unit, where it names
PostgreSQL's today `[R nix/nixos/manure.nix:545-546]`; `ExecStartPre` stays `check-config`
`[R nix/nixos/manure.nix:550]`. Manure's modules make no PostgreSQL backup unit, so only the warning applies: the
modules back up nothing of a ClickHouse store, and Manure's holds the recoverable external passwords in clear, as
its PostgreSQL database does `[R manure/backend/src/main/resources/004_external_passwords.sql:1-2]`.

### 7.4 The checks

| Check | Today | Gains |
|---|---|---|
| `manure-config` | the native `check-config` over a configuration whose files must not be opened `[R nix/tests/manure-config.nix:1-2]` | both stores' renderings and both sections; a table of admitted and refused values of each member, given to the modules and to the executable, as `haystack-module-config` `[R haystack/server/README.md:316-319]` |
| `manure-backend` | the JVM suites, grouped over owned PostgreSQL clusters `[R nix/tests/manure-backend.nix:1-2, 26-30]` | nothing: it stays the memory and PostgreSQL legs |
| `manure-clickhouse-jvm` (new) | | the ClickHouse legs of the eleven contracts and the ClickHouse-only suites, on `with-owned-clickhouse.py`; a member of `verify-manure` and `verify-all` |
| `manure-native` | the target suite against the native executable on an owned PostgreSQL `[R nix/tests/manure-native.nix:1]` | nothing |
| `manure-clickhouse-native` (new) | | the same target suite with a ClickHouse lane of its server fixture, which writes the `database` section today `[R manure/tests/target_server.py:216]` |
| `manure-client` | the client package against the native server | nothing: what it tests does not depend on the store |
| `manure-posix-acceptance` | the POSIX probe of the native bridge | nothing |
| `manure-nixos-eval`, `manure-hm-eval` | evaluation of the two module families | cases for each store and for each assertion |
| `verify-manure` | `[R flake.nix:1553-1554]` | the two new checks, and the engine's and the two adapters' checks, since the backend comes to depend on them `[R shared/clickhouse-runtime/README.md:427-428]` |
| on demand: `manure-vm`, `manure-portable-root` | `[R AGENTS.md:28-30]` | section 5.4 |

## 8. The migration tool

`manure-server migrate-store CONFIG.json`, by Haystack's model
`[R docs/drafts/20261130-1135-storage-ports-plan.md:195, 1073-1075]` (read on its branch,
`agent/haystack-migrate-store` at `988f6213`, README "Migrating a PostgreSQL store to ClickHouse"): offline; one
binary; the file is a server's configuration with both sections; export and import are operations of the storage
code and of the account library, not SQL of the tool; PostgreSQL is read in one `REPEATABLE READ, READ ONLY`
transaction, in pieces by ranges of primary keys; each piece is one unit of the engine with the progress in it; a
marker in the target (`manure.layout` = `<n>/importing`, and a row that names the source and the digest of its
content) makes `serve` and `migrate` refuse a store that is being filled; a run that was interrupted goes on after
the last piece; verification by counts and digests by kind, by the answers of the ports on both stores, and by a
second read of the source.

### 8.1 What is carried, rebuilt, left

| | |
|---|---|
| **Carried exactly** | Every artifact: each field byte for byte (names with U+0000, the times' bits, the manifest's text, tags, hostname, project path, the password's hash), in every state. Every receipt, so that an upload in progress goes on. Every one-time and content grant, so that a signed-in browser keeps its access. The recoverable external passwords. The account rows through the library's export (fingerprints with tombstones, sessions, tokens, imperative accounts with hashes and sealed secrets, enrollments, the indexing preferences of Manure), under the owner keys they have. **The binding, byte for byte**, the record of an offline import, and an applied receipt of a root-identity migration |
| **Rebuilt** | The listed rows (from the artifact, by the code `put` runs). The index and the snapshots: the first start projects every ready artifact, the worker embeds again, and a semantic query counts what is not yet published as `pending`. A snapshot of an earlier version belongs to a publication that is not carried, so nothing can deliver it |
| **Not carried** | The index's jobs, leases, publications and vectors; the migration ledger; PostgreSQL's name and number for itself (a plan of a root-identity migration is bound to the store it was made for, so a plan made before the cut-over is stale after it, as on a copy `[R manure/backend/src/test/scala/manure/RootMigrationContract.scala:404]`); what lives in the process (rate windows, the sign-in gate) |

### 8.2 What is specific to Manure

**The payload root is not copied, so the tool must show that what it wrote and the root belong together.**

1. *It holds the root.* The tool takes the claim on the payload root and the root lease before it touches either
   store, as every command does `[R RootDirectories.scala:12-36]`, and keeps them to its end. A server on this
   root and kernel is therefore not running (`root-locked` otherwise): for Manure "offline" is enforced where
   Haystack's tool can only notice a source that changed.
2. *It verifies the root as a start does.* It observes the source and runs `RootOwnership.verify`, the imported
   payload's validation and `revalidate` against the root, in the configured binding mode and with the configured
   root authority, before it reads a piece `[R Main.scala:112-122]`. A root the source store would refuse to serve
   on is refused here with the same code. A source that holds no binding is refused too (`source-unbound`): this
   step and the next rest on the binding, and without one nothing would tie the target to the root.
3. *The binding is the first thing in the target.* The unit that makes the target a store in the middle of a
   migration also writes the binding, byte for byte. From then on a start on the target against any other root is
   refused by the binding's comparison, whatever became of the run.
4. *Nothing changes the root during the run.* The tool writes nothing to it and runs neither `reconcile` nor the
   cleaner. With 1, the root at the end is the root that was verified.
5. *The metadata is equal.* Counts and digests by kind over canonical records (receipts in the order of artifact,
   path digest and offset on both sides, since the two stores order paths differently), and the ports' answers on
   both stores: every page of `artifacts`, each file's receipts, each grant by its hash, each password, the
   catalogue in its nine sorts and both directions, the admission's three numbers.

Together: the target holds the source's metadata (5), names the same root (3), the root is the one the source was
bound to (2), and it did not change (1, 4). Whether each artifact's bytes hash to its manifest is then exactly as
true as it was on the source, and the first start's `reconcile` deals with it as every start does. A run with
`--verify-payloads` may also hash every ready artifact's tree against its manifest (`Payloads.complete`), which
reads every byte of the root; it finds damage that is older than the migration and is not needed for the proof
(question Q-M4).

**Refusals beyond Haystack's** (each one line and exit 1; one that comes before the first piece writes nothing, a
later one leaves the target in the middle of its migration, for the next run to go on from):

| Code | When |
|---|---|
| `root-locked` | a process holds the payload root |
| the codes of a start's verification (`migration-required`, `authority-mismatch`, `migration-pending`, `root-binding-policy`, …) | the root is not the one the source is bound to, or a marker is half prepared |
| `source-unbound` | the source holds no binding: a deployment in the mode `unsafe-off`, or an imported store that never started `[R RootOwnership.scala:58]`. Start the service once in a mode that binds, then run the tool |
| `source-root-migration-pending` | the source holds a `pending` receipt: finish `migrate-root-identity` on PostgreSQL first |
| `migration-active-clients` | PostgreSQL shows another client backend of the source's database, at the tool's beginning or in the transaction that retires the source: the sample of the root commands, with its limits `[R PostgresRootSql.scala:29-30]` `[R PostgresRootBinding.scala:40-43]` |
| `source-not-current`, `source-inconsistent` | the ledger is not this binary's; a receipt, grant, password or tag row without its artifact |
| `target-not-empty`, `target-other-source`, `target-complete` | as Haystack's |
| `source-changed` | the second read of the source differs: another writer of the database. On this kernel it cannot be a server on this root (1); on another kernel it can |

**The source is retired, by a row that every build refuses.** This has no counterpart in Haystack. After a
cut-over, a start on the old store, by a configuration switched back or never switched, would run the cleaner
against a root that holds artifacts the old store does not name, and remove them; and a start on the new store
after such a detour would do the same to what the old one accepted meanwhile `[R Artifacts.scala:243-253]`
`[R Payloads.scala:147-150]`. The start to fear most is an earlier build's: an operator who goes back by the
previous system generation gets the earlier binary with its PostgreSQL configuration. So the retirement has to be
something that a build from before this tool refuses, before it recovers anything. A row that only this binary
knows would not be.

The migration ledger is that. Every build's start brings the schema up, in the stage `schema`, before the unit of the
binding, the accounts and `reconcile` `[R Main.scala:138-153]`, and the ledger refuses a recorded history that is not a
prefix of the build's own, `migration-history-mismatch`
`[R shared/service-runtime/src/main/scala/ponygirls/runtime/Migration.scala:34-35]` `[R RootBindingStore.scala:37-38]`.
The tool's one write to the source is a row of that ledger in Manure's namespace, with a version above every migration a
build will carry and, as its checksum, the digest of the target's identity and of the carried content. From then on
`serve` and `migrate` of every build end at `schema`, before any effect on the payload root, and a PostgreSQL start
gains no statement. "Every build" was read in this repository's history, not run: the ledger's comparison is in the
oldest commit of `Migration.scala` (`e30a1784`, 2026-11-03), and the schema is brought up before recovery in the oldest
commit of the backend's `Main.scala` (`57493cfc`, the same day, lines 72 and 74) and in every later one looked at
(`4ef47e15`, 2026-11-23, lines 138 to 156). This binary, when it meets the mismatch, reads the ledger once more and says
why (`config`: "this store was migrated; its payload root belongs to the store it names").

The last steps, in this order: the verification; the client sample once more and, in the same transaction, the
ledger's row; then the target's last unit, which ends its marker. A run that dies between the two leaves both
stores refused, and the next run completes.

Going back keeps the same rule, one store startable at a time. It is an explicit command of this binary, with
both sections in its file: it first retires the target (one unit that puts the target's layout row into a state
every start refuses, naming the source), and only then removes the ledger's row; a run that dies between the two
leaves both stores refused. It says what it costs: the old store owns the root again, and its cleaner removes
everything it does not name. The ClickHouse store is then not started again by a configuration that is switched
forward: it has to be emptied and the migration made anew, and until then its start is refused. Where the
ClickHouse server cannot be reached, the command refuses unless it is told so, and then says that the target was
not retired and must be emptied before it is ever started.

**What the retirement does not stop** (for the README and for Q-M4):

- *A server that still runs on the source.* The ledger is read by a start alone. A server on another kernel (the
  case the root commands' sample exists for) goes on writing, and its sweeps go on cleaning its mount of the root.
  The tool refuses while PostgreSQL shows such a client, at its beginning and again when it retires the source; a
  server whose pool holds no connection at those two moments, or that connects as another role, is not seen.
  Stopping every server of the source stays the operator's, as it is for the root commands
  `[R RootBindingStore.scala:83-85]`.
- *The root-identity commands.* They do not run the ledger `[R PostgresRootBinding.scala:52-64]`. This binary's
  refuse a retired store, by one statement more in their units (a change of S2-M6 with its own trace). An earlier
  build's would still plan and migrate on it; the marker they put on the root then stops the next start of the new
  store (`migration-pending`) and damages nothing.
- *A database restored from a backup taken before the cut-over*: it has no such row. That hazard exists on
  PostgreSQL alone today, for any backup older than the root's newest artifact (Q-M4 c).
- *A switch made without the tool.* The retirement is the tool's. A deployment without artifacts whose `storage` is
  switched by hand would be bound by both stores; a start refuses that first adoption while the configuration still
  names the other store (7.1). An earlier build has no such refusal: started on a PostgreSQL database without a binding
  after the ClickHouse store adopted the root, it adopts as well (7.1, Q-M4).

**The first start on the target** observes the carried binding, verifies the root, completes nothing of the layout
(the tool did), runs `reconcile` and the cleaner, and projects every ready artifact: a staged `INSERT` an artifact
and no model call, 66 ms an item in Haystack's measurement of its own first start (read on its branch). Allow for
it in the supervisor's start timeout.

**Secrets.** The tool carries, as stored and without opening anything, digests of sessions, tokens and grants,
password hashes, sealed TOTP secrets and the recoverable external passwords; by rule N7 none of them is a
statement's text or parameter, and no line names one.

## 9. A slice plan

Sizes as in Chronicle's plan `[C 7]`: S up to two days, M about a week, L more; estimates without a spike. Every
slice ends with `scripts/verify manure` (`all` where `shared/` or the shared modules change) and is reviewed as the
earlier ones were. "Three stores" means memory, PostgreSQL and ClickHouse legs of the same abstract suite.

| # | Slice | What it builds | Verified by | Size | Needs | Deployable after it |
|---|---|---|---|---|---|---|
| G3+ | The account library serves Manure's `AuthTxn` | A public facade in `shared/service-auth` over its row-level ports: `reconcile`, `reconciled`, `live` beside `AccountStore` (2.4). Manure's one `AuthTxn` over it; `PostgresAuthTxn` becomes that facade over the SQL rows; the hand-written `MemoryAuthTxn` goes | `AccountsContract` and `AccountHttpContract` on both stores, unchanged; the library's six account contracts; a statement trace of Manure's two account suites on PostgreSQL, identical, but for the difference Q-M9 (b) makes if it is chosen (the read of the fingerprints gone from the first unit of a declared sign-in), listed case by case | M | S2-AP2 merged; G4 first if it is cut before (both change the library's core) | PostgreSQL, as before |
| S2-ML | The lease's two kinds (only if Q-M3 is answered (a)) | `RootLease` of `manure/server` (`manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala`) gets a kind, given when the lease is made: *exclusive*, the code as it is and what `lease()` goes on making, and *shared*: `run` validates without the directory's monitor, holds the lease shared and admits a body's own second entry, and `close` holds it alone (2.2). Nothing outside `manure/server` changes: no caller asks for the shared kind yet. No ClickHouse, no port | The server module's scenarios, on the JVM and in the native probe (`manure-posix-acceptance`). For both kinds: what "metadata and worker lease retains physical claim…" holds today `[R manure/server/src/test/scala/manure/storage/FilesystemBehavior.scala:280-302]`; a body enters `run` again, and once more while a `close` waits for it: the entry runs, the body ends, then the `close` returns. For the shared kind: a second body is entered while the first is inside; a body is entered and ends while a directory operation is held (a bridge of the scenario that waits inside a call); `close` returns only after a body in progress has ended, and a body after it is refused; a root replaced under its path refuses the next body before it runs, and refuses a body that is inside at its next entry and at its next directory operation; the directory still refuses to close while the lease is open. None by a clock. `scripts/verify manure`; on demand `.#onDemand.manure-portable-root`, as it stands, since the slice changes what it guards (5.4) | S | Q-M3; touches `manure/server` alone | PostgreSQL, as before |
| S2-PM | The ports for a second store | Section 2: the failure sentences and the pinned paths; `read` on `Metadata` and `SearchStore`, `ids`, `due`, `AuthReads.reconciled`, the callers moved; the gate's two sides and its two kinds; `RootDirectories` and the wiring ask for the lease's kind, which S2-ML built (PostgreSQL's wiring and the memory store for the exclusive one); the sentences of 2.3 and 2.7; the four operations in parts and their callers (2.5); `reconcile` passing by an upload whose unit is too long (2.6); the limits check | the eleven contracts on both stores with the cases of 2.8; the statement trace of 2.8 | M to L | G3+ (`reconciled` is the library's); S2-ML for the memory legs with the shared lease | PostgreSQL, as before |
| S2-MT | A fixture for three stores | The suites take a store leg in place of `postgres: Boolean`; `BackendFixture` and `DeploymentStore` without PostgreSQL's handles in the store-neutral cases (what asserts SQL moves to the PostgreSQL-only suites); the ports and their PostgreSQL adapters in files of their own (1.5, item 1). No ClickHouse | the same suites and case counts on two stores | S to M | after G3+ and S2-PM: all three rewrite `Auth.scala` and the same suites | PostgreSQL, as before |
| S2-M1 | Skeleton and the two root ports | `manure.storage.clickhouse`: kinds and codec (3.2), `engine.laidOut` (2.7, M-5), the layout, the store's identity, the mark of a start (3.5); `RootBindingStore`; `RootMigrationStore` (the view, `begin`, `finish`); the ClickHouse leg of the fixture **for the two ports alone** (`DeploymentStore.binding`, `migration`, `observe`, `pristine`, `rebind`, `unbind`, `imported`); the runner's part and the check `manure-clickhouse-jvm` | On three stores, the twelve cases of `RootBindingContract` that use the two ports and nothing else `[R manure/backend/src/test/scala/manure/RootBindingContract.scala:45, 54, 66, 83, 98, 113, 142, 175, 189, 206, 230, 245]`. ClickHouse only: two engines adopt at once; `observe` on a database without tables; a block of an earlier engine, held back by the fault proxy, does not land after `initialize`. **Not in this slice**: every case that starts the service or uploads through it (S2-M3) | S to M | S2-PM, S2-MT; Q-M1 | PostgreSQL |
| S2-M2 | Metadata | Artifacts, manifests, listed rows, receipts (read once in a unit), grants and their removal in parts, passwords, `ids` and `due`, the four statements of 3.3 (the catalogue's page, the admission, the creator check, the ids that may be due); **the retrieval adapter bound inside the units of `Metadata`** (`index.on(view)`), so that `put` projects and `delete` hides in the unit that changes the artifact, as `MetadataTxn.put` and `delete` promise `[R Metadata.scala:25-32]`, and the snapshot kind `manure.search-version`, which `put` writes and `delete` removes, in parts where 2.5 says so; the accounts through G3+'s facade over `ClickHouseAccounts`; the manifest kept by the process; the *shared* gate and the *shared* lease in the storage's wiring; a running unit that holds its caller (N1); **the fence inside every writing unit** (5.2). Not here: the port `SearchStore` (S2-M3) | `ArtifactsContract`, `CatalogueContract`, `AccountsContract` on three stores. ClickHouse only: the fence at the level of a unit (a storage whose start accepted one state is refused its next writing unit after another engine's `begin`); the server killed between a chunk's file write and its block, and after the block (the rule of the acknowledgement); an `init` of unknown outcome, then the cleaner (3.5); two engines at the quota (one admitted, one `conflict-with-writer`); **an upload of `max_files_per_artifact` files**: `status`, a `finish` that repairs and a repair as a start makes it, each within the unit bound and with its statements counted; a credential with more grants than a part, signed out; **a pass of the sweeper over artifacts none of which is due**: one read and the two units of the grants' sweep and of the cleaner, whatever their number; a caller cancelled after its unit opened a file; experiment 02 A as a suite; a chunk's statements counted; **two units that read, inside `work` at the same time** (the suite holds the first inside `work`; a second begins and ends meanwhile), and **a long read beside a chunk's unit** (a reading unit is held inside `work` while a chunk's unit begins, commits and is acknowledged), neither by a clock. The same two cases over a storage given the lease of the exclusive kind show the second unit and the chunk waiting until the first is let go: what Q-M3 (b) would run, and the only place where the difference can be seen, since the memory store is serialised itself; **the root's path made to name another inode while a writing unit is held inside `work`**: the unit fails and no block is sent (the validation after `work`, N1: a storage that leaves it out passes every other case of this plan). Measured and reported, through the service: file requests beside an upload (the chunks' rate and a file request's time, which the gate makes alternate `[O 04 D]`), and the cleaner's pass at 10 000 and at 100 000 artifacts (2.6) | L | S2-M1, G3+; X2 for the catalogue's page (without it correct and slow: two point reads an artifact) | PostgreSQL |
| S2-M3 | Search, the routes and a whole start | The port `SearchStore` over the index and the snapshots that S2-M2 bound and writes: a query's units (`read`), `indexing` (`index.units(engine)`), `reproject` by `outstanding` and `putAll` (section 4); the fixture's `start` and `migrate` on ClickHouse: `Main.startup` over the storage, as the memory leg has it `[R manure/backend/src/test/scala/manure/BackendFixture.scala:44-48]` | On three stores: `SearchContract`, `IndexingPreferenceSearchContract`, `HttpContract`, `AccountHttpContract` (the cases their PostgreSQL suites add stay PostgreSQL's); **and what needs a started service on the store**: `RootMigrationContract` (the commands end to end; its two trigger cases stay PostgreSQL's `[R manure/backend/src/test/scala/manure/RootMigrationContract.scala:75-83, 432, 445]`), `RootBindingPolicyContract`, the store-neutral cases of `RuntimeContract`, and the two cases of `RootBindingContract` that start it `[R manure/backend/src/test/scala/manure/RootBindingContract.scala:123, 159]`. ClickHouse only: the fence's process case (a started service is refused its next writing unit after `migrate-root-identity` ran from another engine), in the place of the two cases that hold the sample | L | S2-M2 | PostgreSQL |
| S2-M4 | Selection | Section 7.1 and 7.2: `storage` and `clickhouse` in `Config`, `database` optional when another store is selected, the wiring's choice, the start's wait and stages, the process's end on `store-fault` and on `root-binding-changed`, `check-config`; a first adoption refused while the other section's store is bound to this root (7.1); the native executable with the ClickHouse path; the target suite's ClickHouse lane | `CheckConfigSuite` and `WiringDiagnosticSuite` with ClickHouse cases; the counterpart of `PoolWiringSuite` (1.6); a first adoption refused `root-bound-elsewhere` in both directions and when the other store is out of reach, and made once the other section is gone or its store holds no binding for this root; `manure/tests` (the target suite) against the JVM artifact and the native executable on an owned ClickHouse; the measurements of section 11 against the bounds | M to L | S2-M3 | **ClickHouse by a hand-written configuration**; PostgreSQL the default |
| S2-M5 | Modules and checks | Section 7.3 and 7.4: the options in both module families, the checks' ClickHouse renderings and lanes, the verify set | the checks themselves; on demand `manure-vm` and `manure-portable-root` with their ClickHouse lanes | M | S2-M4 | **ClickHouse through the modules** |
| S2-M6 | `manure-server migrate-store` | Section 8 | the export and import contracts on pairs of stores, a both-stores check, one native case, mutations. **The go-back command** (8.2): the target is retired before the source is reopened, and a start on the target is refused from then on; a run that dies between the two steps leaves both stores refused, and the next run completes; a configuration switched forward again is refused until the target was emptied and the migration made anew; with the ClickHouse server out of reach the command refuses unless told, and then says that the target was not retired | L | S2-M4; Haystack's S2-M merged (the account library's export and import) | **a cut-over of an existing deployment** |
| S2-M7 | The migration under the modules | a oneshot unit an operator starts, with the server stopped, after both stores' readiness units; a VM check of the cut-over | the VM check | S to M | S2-M6; the pattern of Haystack's S2-M2 | the same, by unit |

**Order and what can run side by side.** G3+, S2-PM and S2-MT run one after another: each rewrites `Auth.scala`
(`AuthTxn`, `PostgresAuthTxn`) and the same suites. From S2-M1 on the storage slices are a chain, each adding the
ClickHouse leg to suites that exist; S2-M1's main code is a new package and can be written beside S2-MT, but its
legs need S2-MT's fixture. S2-M5 (Nix) and S2-M6 (the tool) both need only S2-M4 and run side by side. S2-ML touches
`manure/server` alone and runs beside any of the first three; S2-PM's memory legs with the shared lease, and S2-M2's
wiring, need it. If Q-M3 is answered (b), S2-ML is not cut, S2-PM builds neither the gate's two sides nor any kind (its
read entries stay: a read then leaves the writer queue, and still waits for every body in progress), and the two cases
of S2-M2 state the waiting.

**Where the root ports and the fence are first exercised.** Three of the four root suites, and two cases of the
fourth, start the whole service on their store and upload through it, which on ClickHouse needs `Metadata` (S2-M2)
and `reproject` (S2-M3). So: the two ports are built in S2-M1 and held there by the port-level cases of their own
contract; the fence is built in S2-M2 and held there at the level of a unit; the root-identity commands end to
end, the binding policy, a deployment across starts and the fence's process case are first run on ClickHouse in
S2-M3. A reviewer of S2-M1 sees the ports' contract and not yet the commands.

**What each landing leaves deployable.** Until S2-M4 lands every landing leaves PostgreSQL the only store a
configuration can name and its statements as they were (S2-PM and G3+ by a trace, the storage slices by adding
code that no wiring reaches). S2-M4 makes ClickHouse selectable by a hand-written configuration, S2-M5 through the
modules, S2-M6 for a deployment that has data.

**What Manure needs of the engine's own slices.**

- X2 (several reads in one statement; being built `[R docs/drafts/20261130-1135-storage-ports-plan.md:65-67]`): for
  the catalogue's page and, after that, for a chunk's unit (section 6.2). Not for correctness.
- X1 (collection, decided by Q278): before production. Until then every statement over `manure.listed` and every
  range read grows with every artifact ever deleted, and the chunks of every replaced projection stay
  `[R shared/clickhouse-runtime/README.md:399-400]`.
- X3 (group commit, decided by Q277): no slice of Manure waits for it; whether Manure's uploads use it is Q-M2.
  Whenever it lands, the storage's rule must be in place with it: the units of `Metadata` are submitted alone, and
  a member that is given back is failed, not run again (N1).
- X4 (a scope inside a unit): not needed. The one unit of Manure that reports a failure and commits (`finish`'s
  repair) returns the failure as a value `[R Artifacts.scala:206-215]`.
- New and small, inside S2-M1: `engine.laidOut` (M-5). Inside S2-M2: a writing unit whose caller is held once it
  runs, and the contract's sentence on what `work` may block on: an adapter's file work and the entry of the root
  lease (N1). If Q-M7 is answered (b): a read of every
  version of one key, and X1's exemption for that key.

**What stays open from step 1 and does not block**: G2 (the library's PostgreSQL building blocks in a package of
their own) touches the same imports as G3+ and is cheaper after it.

## 10. Questions only the owner can answer

| # | Question | Options and what each costs | Recommendation |
|---|---|---|---|
| Q-M1 | What replaces the root migration's client sample on ClickHouse (P6; 2.7, 5.2) | (a) **The fence**: every writing unit reads the binding's two rows and a process whose start accepted something else ends. One point read a writing unit (5 to 8 ms) until the engine reads a unit's rows in one statement (X2), then none. `migrate-root-identity` is no longer refused while a server idles elsewhere on the store; that server ends at its next write. Not stopped: file work of that server that is already inside a unit, its cleaner's above all (5.2); closed by time (no unit's file work outlives its bound; the command waits a minute between its two units) or by (b). The two cases that hold the sample become cases of the fence on the ClickHouse leg. (b) **Presence rows**: each process writes a row with a lease on the server's clock and renews it, and the commands refuse while another row's lease is alive. Keeps the sample's shape and its cases as written; costs a writing unit every ten seconds or so for each process (some 8 600 headers a day), a row of a process that died until its lease ends, and still (a) to be safe against a process that was paused. (c) **A store epoch in the engine**: a fourth `CHECK` of `control` over a persistent `Join` table that the migration raises. Its statements work: a block that names an older epoch is refused by the server, the epoch stays through a kill, and a service's user raises it with the grants it has `[O 01 D]`. No read in any unit; but it changes the engine's table for every service and the layout of stores that exist, which a service's user may not alter. (d) Nothing in the store: the operator, and the claim on the root | (a) |
| Q-M2 | The upload path's throughput on ClickHouse (6.2). A chunk is one unit of work that writes, and the engine runs such units one at a time in a process | (a) **As built**: 8 to 16 chunks a second for the whole service while nothing else writes (14.5 observed for a unit of eight statements, its file work aside `[O 04 B]`), about 22 once the engine reads a unit's rows in one statement (X2). Less while other work shares the queue or the gate: beside eight threads of file requests, which alternate with chunks at the process gate, 7.4 a second `[O 04 D]` if Q-M3 is answered (a), and 2.7 a second `[O 04 D]` if it is answered (b) (3.2 beside eight units that do not take the gate `[O 04 B]`); and less by the indexing worker's share where `embedding` is configured (Q-M8). An artifact of 2 GiB in chunks of 1 MiB is two to four minutes of such units, nearly five beside those readers under Q-M3 (a) and about thirteen under Q-M3 (b), where PostgreSQL's transactions take some tens of seconds `[I]`. Said in the README; a deployment can raise `chunk_bytes` to 4 MiB, which clients follow `[R Http.scala:341, 349]`. (b) **Chunks in groups**: several chunks pass the process gate together and the engine's group commit (X3, owner decision Q277) commits them in one block; their works still run one after another. A design and a change of `Artifacts` with fault tests of the upload path; the gain ends at one `fsync` a chunk. (c) Receipts kept on the root instead of the store: another upload protocol, not a drop-in | (a) now, with a measurement on real files in S2-M2; (b) when a deployment needs it |
| Q-M3 | What a unit on ClickHouse holds of the process's two exclusions (1.3, 2.2). Today every unit body of the service runs inside one monitor of the process, the root lease's, which is also where the root is validated before metadata effects; and every artifact operation (a file request, a chunk, a deletion) holds a gate of one permit. On PostgreSQL a body holds the monitor for 0.4 to 0.8 ms of statements `[O 05]`, its file work beside; on ClickHouse a statement is 7 to 9 ms and a unit has 2 to 12. The choice touches the mechanism of root safety | (a) **Both by store.** The lease gets a kind. PostgreSQL and memory keep `run` as it is. On ClickHouse `run` validates the root by the same check, without the directory's monitor, and holds the lease shared: bodies beside each other, a body may enter again, `close` alone. One file of `manure/server` changes (`ConfinedDirectory.scala`, slice S2-ML, with the server module's scenarios on the JVM and in the native probe and with `.#onDemand.manure-portable-root`), and in `manure/backend` `RootDirectories` and the wiring (S2-PM). File work is then kept apart by the gate and by the directory's own monitor, which is read at every call and pinned by a case (2.2, 2.8). The gate likewise: one permit on PostgreSQL; on ClickHouse readers together and a mutator alone. PostgreSQL does what it does today. Measured with the engine's statements sent by hand `[O 04]`. Units without the gate (a request's credential, a catalogue page, a query), eight at once: 233 a second at 33 ms each; a chunk's unit beside them 12.3 a second (14.5 alone); a read of 3.5 s delays no other unit. File requests share the gate with chunks and alternate with them: beside eight threads of file requests 7.4 chunks a second and 60 file-request units, each 127 ms from asking (without an upload 241 a second at 31 ms). (b) **The monitor stays around a unit, and one gate permit, on both stores.** Nothing of root safety changes; neither kind is built. On ClickHouse one unit body then runs at a time `[O 04]`: units without the gate make 32 a second however many read, 246 ms each with eight at it; a chunk's unit beside them 3.2 a second; beside eight threads of file requests 2.7 chunks a second and 21 file-request units, each 363 ms (a hosted page of 50 files, which is 100 such units, some 3 s `[I]`); a catalogue page as built (3.4 s `[I]`, until the engine reads a page's artifacts in one statement, X2) and a query of 200 hits (3.5 s) stop every credential check, file request and chunk while they last; the wait is inside a unit's 60 s and has no order. (c) **The lease as it is, validated when a unit begins and not held**, as the root commands do in their units `[R RootIdentityMigration.scala:62]`: no file of `manure/server` changes. `Search.scala` has to change with it, since a query holds `root.run` itself around its second unit `[R Search.scala:152]`: left so, a query's statements stay inside the monitor, and every other unit and all file work between units wait for them, as in (b). With that change statements run beside each other as in (a). But every unit still waits, at its validation, for file work between units (`publish`, a deletion's trees, the hashes of `recover`) and for the directory operation in progress (the cleaner's pass), as on PostgreSQL today; and `close` no longer waits for a unit in progress: only the order in which the process releases its resources does. (d) Shared on both stores: PostgreSQL's units of `Metadata` would wait for each other at the advisory lock in the monitor's place, with a connection as today (eight clients make no more units than one `[O 05 C]`), and its queries and worker would begin to run beside them. Its reads without the gate would no longer wait for file work between units (`publish`, a deletion's trees), which holds the monitor and not the advisory lock `[R Artifacts.scala:26]`: a gain that was not measured. A change of what PostgreSQL does in production | (a). If the mechanism of root safety is not to change now, (b) is correct and is the floor: a service for one reader at a time until X2 and until the shared adapter confirms a query's hits together, with the ClickHouse-only cases of S2-M2 stating that |
| Q-M4 | The cut-over (8.2): what protects the payload root from the store that was left | (a) **The tool retires the source by a row of the migration ledger**, after its verification: every build, earlier ones included, then ends its start at `schema`, before it recovers anything; and the tool refuses to run while PostgreSQL shows another client. Going back is a command that first retires the target and then reopens the source, so that never both start on the one root, and says what it costs. The tool writes one row to PostgreSQL, which Haystack's never does. With it goes a refusal that needs no tool (7.1): from S2-M4 on, a start whose selected store holds no binding does not adopt the root while the configuration's other section names a store that is bound to it. It reads that store once, and it is refused as well while that store is out of reach. Its cost: it is the one case in which a start reads a store that is not selected, and a first start cannot be made beside an unreachable store of the other section until that section is removed. Without it a deployment without artifacts whose `storage` is switched by hand is bound by both stores, and a later start of the old one removes every tree. It does not cover an earlier build, which has no such refusal: started on a PostgreSQL database without a binding after the ClickHouse store adopted the root and before that store holds an artifact, it adopts too, and after uploads there a start on ClickHouse, bound and without artifacts, removes every tree. That is covered only by a second look: a start also reads the other section's store when its own is bound and holds no artifact, and refuses beside a store that is bound to the root and not retired; one more read at each start of a deployment without artifacts, and the same refusal while that store is out of reach. Not stopped: a server that still runs on the source and that the sample does not see (another role, no connection at the two moments); an earlier build's root-identity commands; a database restored from an old backup. (a+) Beside (a), the retiring transaction renames `manure.artifacts`: from then on every statement of a server that still runs fails, its cleaner's first read included, whatever its build. A change of the source's schema, which going back undoes. (b) PostgreSQL untouched and a warning in the README: a start on the old store after the cut-over removes every artifact uploaded since. (c) A mark on the root that names the generation of the store that owns it, compared by every start: also covers an old backup of a database restored onto a live root, which is the same hazard on PostgreSQL alone today, and a switch by hand after the other section was removed (7.1), for the builds that know the mark and no earlier one; it does not cover the earlier build's adoption above, since that build writes no mark; a new protocol on the root. Beside it: whether the tool hashes every payload (`--verify-payloads`), as long as reading the root | (a) with the refusal of a first adoption, hashing optional; the second look only if deployments are switched back and forth before they hold an artifact, otherwise a sentence in the README; (a+) where servers on other kernels are how the service runs. (c) as a question of its own if restores are a concern |
| Q-M5 | The semantic leg at Manure's shape (section 4) | (a) The exact scan, with a measurement in S2-M3 on a corpus shaped as a deployment's and the figure in the README; lexical-only deployments are not affected. (b) Refuse `embedding` with `storage: clickhouse` until that figure exists. (c) Fewer vectors: embed an artifact's name and tags and not each path, a new projection policy that changes what semantic search finds on both stores | (a); (c) if the figure is seconds |
| Q-M6 | A repair that does not fit one unit of the engine (2.6): an upload on slow storage whose repair, at a start or after a failed `finish`, passes 60 s where PostgreSQL passes it | (a) Nothing: at a start the unit's `unit-too-long` is a failure of the store, the start ends at `reconcile`, and **no start succeeds while the upload exists**, since the sweeper that would remove it runs only in a started service. Not acceptable. (b) **Start-up passes by such an upload**, as it passes by one whose files fail; its `finish` is answered `503` each time until the idle sweep removes it after `incomplete_session_ttl_s`. PostgreSQL unchanged (it never raises the class). Specified in S2-PM as the floor. (c) Beside (b), **`repair` in units of a bounded length**: the store names its bound (PostgreSQL names none and keeps one unit), `finish`'s verdict and its repair become separate units on a store with a bound, and such an upload can be repaired and finished. A change of `Artifacts`, with cases on a memory store given a bound | (b) now; (c) decided by S2-M2's measurement at `max_files_per_artifact` files and on slow storage |
| Q-M7 | The receipt's own guard on ClickHouse (3.6) | (a) None beyond the adapter's rules and the user's privileges: a receipt changed by a hand-made row is not noticed. On PostgreSQL the trigger refuses a change by ordinary SQL and the unit notices a disabled trigger; neither stops the table's owner. (b) **The log as the guard**: the engine gains a read of every version of one key; each unit of the root ports requires that the receipt's versions are `pending` and then `applied` of one plan, `migration-receipt-invalid` otherwise; collection never removes versions of that key. A small item of the engine and an exemption in X1. It notices a rewrite or a deletion made by a row, not versions deleted by someone who holds collection's grant | (a) in S2-M1; (b) with X1 if the detection is to be kept |
| Q-M8 | The indexing worker's poll at Manure's size, with `embedding` configured (6.2): a unit in the writer queue whose statement reads every job and source, 26 ms at 1 000 artifacts and some 110 to 130 ms at 10 000, each `pollIntervalMs`. If Q-M3 is answered (b), each poll also holds every other unit of the process for that long | (a) **A longer interval** for a ClickHouse deployment, said in the README: the worker sleeps it only when idle, so the first job after a pause waits up to it and nothing else changes; at 10 s the poll is about a hundredth of the queue at 10 000 artifacts. (b) **The shared worker asks first, in a unit that only reads**, whether a job is due, and claims only then: a slice of the shared library and of the retrieval port, for Haystack and Blabber too; Chronicle's plan has the same for its own claims `[C 7]`. (c) The claim's statement over a small kind of what is due: the retrieval adapter's layout | (a) now; (b) as the shared library's slice |
| Q-M9 | A declared sign-in reconciles the declared directory in a unit that is then rolled back. Recorded in the account library's README on the integration branch (`shared/service-auth/README.md`, lines 141 to 146 at `67f414a3`) and read there in `manure.Accounts.signIn`, not at this document's base: since the password derivations left the units (S2-AP2), a declared sign-in is two units; `Auth.current`, which reconciles, runs before `loginReplacing` in each; the first ends for want of its derivation and is rolled back | (a) **As it is.** The first declared sign-in after a changed configuration takes the directory's and the owners' locks, writes the fingerprints, deletes the sessions the change ends, revokes and prunes tokens, is rolled back, and does all of it again in the unit that decides. A declared sign-in is 11 statements on PostgreSQL where it was 7; the four more are the unit that is rolled back: the reset of its connection, the metadata lock, the reads of the fingerprints and of the imperative users (that README, line 830: S2-AP2's trace, read and not made again here). On ClickHouse both units are units that may write: each waits in the writer queue and makes its opening read, the fence's read and the account reads; nothing is written twice, since the first unit sends no block. (b) **No reconciliation in the unit that holds no derivation** (`manure.Accounts.signIn`): that unit reads what names the hash and nothing else, so its read of the fingerprints goes: 10 statements for a declared sign-in `[I]` (the 11 less that one read; not traced). A sign-in that needs a second derivation still reconciles in its middle unit, which is rolled back. It changes PostgreSQL's statements for every declared sign-in, by that one read. On ClickHouse the first unit can then be a unit that only reads, beside the queue. (c) **The shared module splits the verification from `establish`**, so that a service verifies in a unit that only reads and reconciles and establishes in the one unit that writes: the cleaner form, and a change of the account library's sign-in for the services that use it | (b), in G3+, which rewrites `Auth.scala`; its statement trace then differs from today's by that one read in each declared sign-in, listed case by case. (c) if the library is to have one form for all four services |

Not questions, the integrator's choices under Q252, to be overruled if wanted: all four classes are answered `503` with
`Retry-After` (2.1); the `clickhouse` section has Haystack's members (7.1); the store's number is a row of the storage
and not ClickHouse's UUID (5.3); and, with ClickHouse selected, a start refuses three configurations that PostgreSQL
accepts (2.5): the receipts of one artifact above 400 000, which is `max_artifact_bytes` above about 380 GiB at the
default chunk and file count; `max_grants_per_artifact` above 100 000; `max_request_body_bytes` above 16 MiB. A fourth
refusal, of a first adoption beside a store that binds the root (7.1), is not among these: it is part of Q-M4.

## 11. Not verified

- **No adapter exists and no unit of Manure ran through the engine.** Every time of 6.2 and 6.3 that is not marked
  `[O …]` is a sum of statements measured by the two other designs, under their loads.
- **The lease's shared kind** is specified here and not built, and nothing was run with two bodies inside a lease.
  That file work is kept apart by the gate alone was read at every call of `payloads` in `Artifacts`, not shown by a
  case; that nothing else of the process relies on one body at a time (state shared between bodies outside the
  stores) was looked for in the main sources and not found, which is not a proof. The gate's two sides are
  specified and not built either.
- **Experiment 04** sends the engine's statements from Python threads, with a Python lock in the monitor's place: not
  the engine's Scala code, not its readers' admission or its writer queue, not a Java monitor, and no file work in the
  chunk's unit. Parts A to C have no gate; part D's gate is two Python classes that stand for the kinds of 2.2, with a
  writer that asks again at once and readers that always wait: not `Artifacts`' gate and not a client's pace. Its
  figures are of one run on a shared host (1-minute load 22 to 27). **Experiment 05** times the statements of two units
  on a PostgreSQL made for it, with stand-ins for `put`'s writes and none of the index's: how long the monitor is held
  through JDBC, with `checked()` and the declared files read inside it, and for how long file work holds it, was not
  measured on the service.
- **The shared kind's validation outside the directory's monitor** rests on two things read in `ConfinedDirectory` (an
  open lease keeps the directory from closing; `checked()` uses nothing a directory operation changes) and on the bridge
  keeping no state, read in `PosixNative.java` and searched for in `posix_native.c`; not run. **The cleaner's pass**
  over `live/` was read, and its cost is arithmetic, the reviewer's: no pass was timed.
- **The refusal of a first adoption** (7.1) is reasoned from `Main.startup` as read; no start was run on a root that
  another store binds. **The sign-in's reconciliation** (Q-M9) was read on the integration branch at `dfd5d4f5`, in
  `manure.Accounts.signIn` and the account library's `reconcile` and `loginReplacing`; the 11 statements are that
  slice's trace as its README gives it (line 830 at `67f414a3`), and the 10 under the proposal are inferred from it;
  neither was traced here.
- **File work inside units was not measured** on any storage: the staging of a manifest of 10 000 entries, the hash
  of 2 GiB, a repair of 10 000 files. The 70 MiB/s of 2.6 is arithmetic, and so is every statement count of 2.6:
  no unit was run at `max_files_per_artifact` files.
- **The operations in parts, `ids`, `due`, the receipts read once, the caller held by a running unit and the rule that
  no work runs twice** are specified here and not built on any store; the statement of `due` was run `[O 03 A]`, a pass
  of the sweeper was not, and its unit for one stored artifact was measured as three statements of the engine sent by
  hand `[O 03 B]`; that every use of a credential's grant asks the credential again was read in `Artifacts`, not shown
  by a case.
- **The retirement of a source** rests on the ledger's comparison as read in `Migration.applyAll`; no earlier build
  was started against a ledger with such a row.
- **The payload coupling under faults on ClickHouse** (3.5) is reasoned from the engine's stated properties: a kill
  between a chunk's file write and its block, an `init` of unknown outcome followed by the cleaner, a dead process's
  block held back until the next start, and the start's own commit that closes that window, were not run. The
  engine's own fault suites cover the block's side `[R shared/clickhouse-runtime/README.md:377-382]`.
- **X2 and X3** as Chronicle's design describes them, not as built: `getAll`, a member's bounds, a member given
  back to be submitted alone.
- **The shared adapters at Manure's shapes**: a staged `INSERT` of a source of 10 000 chunks, `outstanding` and
  `putAll` over artifacts, `backfillPublishedOwners`; the account adapter's statements for one credential check
  were counted from its kinds, not traced.
- **The semantic scan at Manure's size**: the engine design's figure applied to a count of paths; no corpus.
- **The worker's poll at Manure's size** is the retrieval adapter's figure at 1 030 sources scaled by the growth
  of another statement over a kind `[O 02 B]`; the claim's own statement was not run at 10 000 sources.
- **The fence**: its statements were run `[O 01 E]`; the process's end, what a start remembers, the mode `unsafe-off`
  were not built. What it does not stop (file work inside a unit that opened before the receipt) and the rule of time
  that would close it are reasoned, not run. The epoch's statements were run on a table of their own `[O 01 D]`, not
  inside the commit protocol and not under faults. Presence rows were not tried.
- **`system.databases` and `system.tables`** were read by a user made in the experiment with the engine's five
  grants, on a server with its embedded configuration `[O 01 A]`; not on a server the managed provider configured.
- **Deployment**: no native image was built with the ClickHouse modules for Manure; no module was evaluated with
  the new options; no check's lane was written.
- **The migration tool**: no prototype. The size of a production store is not known here: no production system
  was read.
- **Other slices in progress** were read as their branches stood on 2026-12-01 about 23:00 UTC, not as merged:
  the account port's change (`refs/rebase-20261201/account-derivations`), Haystack's migration
  (`agent/haystack-migrate-store`), X2 and X4.
- Power loss and a replicated cluster, as for the engine `[R shared/clickhouse-runtime/README.md:49-50]`.

## 12. Amendments proposed to other documents

None was edited. Proposed:

- **The plan** (`docs/drafts/20261130-1135-storage-ports-plan.md`): the row S2-PM is specified by section 2 here,
  `ids`, `due`, the operations in parts and the kinds of the gate and of the lease included;
  the row G3 is widened to G3+ (2.4, section 9); new rows S2-ML, S2-MT and S2-M1 to S2-M7 (section 9); the Log's note on
  Manure's key style is answered by 7.1; "Before production use of ClickHouse" gains: a cut-over of Manure retires
  the source through the migration ledger (Q-M4), and Manure's semantic leg is measured before `embedding` is used
  on ClickHouse (Q-M5); "Open points" gains the findings of section 0 that are not about ClickHouse, the root
  monitor among them, and the owner's questions gain Q-M3 as reworked (what a unit holds of the root monitor) and
  Q-M9 (the sign-in's reconciliation, which is the account library's as much as Manure's).
- **The engine's design**, section 6, last column, for Manure: P1, P3, P4, P19, P20 "specified by S2-MD, section
  2; to be adopted by S2-PM"; P2 and P6 for `RootMigrationStore`, P5 and P18 for `RootBindingStore.migrate`, and
  P13 as rows M-1 to M-4 of 2.7; P6's "a fourth `CHECK`, not tried" as tried in `[O 01 D]`; P20's
  `MetadataTxn.delete` as one of four removals that proceed in parts (2.5); P19 with the statements and the file
  work of 2.6 and a start that passes by an upload whose repair is too long.
- **The engine's README**, "What is not built": `laidOut` (M-5); the store epoch, with what was tried; a writing unit
  whose caller is held once it runs (N1). **The engine's contract** for `write` and `read`: `work` "must not block on
  anything but this view" is to admit an adapter's own file work, counted in the unit's bound, and the entry of a lease
  of the adapter that waits for no other unit's `work` and for none of its file work (N1, 2.2). If Q-M3 is answered (b)
  the sentence would have to admit a monitor of the process that other units' `work` holds, and "a unit that only reads
  does not wait for writing units" would be said of the engine and not of a service on it.
- **The shared indexing worker and the retrieval adapter**: an idle poll as a unit that only reads (Q-M8); the
  cost of the claim's statement grows with a service's sources, which for Manure are its artifacts.
- **Chronicle's design**, section 7: X2's `getAll` is also what Manure's catalogue page needs.

## 13. Experiments

Scripts and raw output: `docs/drafts/20261202-0009-manure-clickhouse-design/` (its README says how each was run).
Experiments 01 to 04 ran once each (04's part D in a run of its own, later the same day), on 2026-12-02, against the
server `nix/tests/with-owned-clickhouse.py` owns (26.10.4.207, the flake's nixpkgs build, embedded configuration, a
private directory, removed at the end), inside `nix develop .#chronicle`, with the statements, settings and tables of
the engine as Chronicle's experiments copied them (`lab.py` there, reused unchanged). Experiment 05 ran once, the same
day and in the same shell, against a PostgreSQL 18.7 that its script makes in a private directory (`initdb`, a socket in
that directory, no TCP port, `fsync` on, ext4) and removes; `pgbench` sends the statements. The host has 128 cores and
was shared: the load is in each output. The searches of section 1.3 (what serialises or orders work) are kept outside
the repository, in the slice's evidence directory (`.local/storage-ports/evidence/manure-clickhouse-design/`:
`01_serialisers_main.txt`, `02_serialisers_shared_and_tests.txt`, and an index, `verification.txt`).

| # | Script | What it shows | Raw output | 1-minute load |
|---|---|---|---|---|
| 01 | `01_store_identity.py` | A. A user with the engine's five grants reads its own database's row of `system.databases` (name, engine `Atomic`, UUID) and no other database's; the table's UUID; the server's. B. The UUID is the same after a kill and a start, and another for a database dropped and created under the same name. C. That user is refused `system.processes` (497); `system.query_log` and `system.session_log` do not exist on this server; it reads the writers' registrations, which say nothing of who is alive. D. A `CHECK` over a persistent `Join` table: a block that names the current epoch lands, one that names an older epoch is refused (469), for the restricted user too; that user can raise the epoch; the epoch is there after a kill and a start. E. A writer that read the binding and sends its block for a slot that the binding's change took: answered 200, the slot holds the other commit alone, none of its rows exist; a unit that opens afterwards reads the new binding | `results/01_store_identity.txt` | 66 |
| 02 | `02_catalogue.py` | A. The catalogue's page as one statement over the engine's table expression, with the head in the typed columns: 576 walks (nine sorts, two directions, sixteen filters, pages of 7 and of 200) over 420 artifacts with adversarial values, 5 526 statements, none differs from a model of `CataloguePolicy.select`; the admission's three numbers and the creator check equal the model. B. The statements' cost at 1 000, 10 000 and 100 000 artifacts with one and four versions of each row (medians of seven, the condition cache off). C. The commit `INSERT` of 12 000 receipts (58 ms, 6.5 MiB), of 12 000 tombstones (48 ms) and of 45 000 (141 ms, 18.3 MiB); the receipts of one file by a range read (8 ms), of an artifact (73 ms for 12 000), their keys alone (51 ms) | `results/02_catalogue.txt` | 30 to 47 |
| 03 | `03_sweep.py` | A. The ids that may be due (`due`, 2.2) as one statement over the listed rows, expiry at or before `now` or state `uploading`: 14 walks at seven instants, on an expiry, one binary64 step before and after it and away from it, in pages of 7 and of 1 000, over superseded versions and tombstones; none differs from the model. B. That statement's cost: 11 ms at 1 000 artifacts, 38 at 10 000, 97 at 100 000 (medians of seven, the condition cache off). The unit the sweeper opens today for one stored artifact, as the engine would run it without a block (the opening read, the binding's row, the head): 17.5 ms at 1 000 artifacts, 18.2 at 10 000, 22.4 at 100 000 (medians of 200), so a pass of one such unit an artifact 18 s, 182 s and 2 244 s | `results/03_sweep.txt` | 30 to 34 |
| 04 | `04_root_monitor.py` | The same units in two arrangements: *monitor*, one lock of the process held from after a unit's opening read to the end of its reads (a writing unit's block and read-back follow its release), and *shared*, no lock. 10 000 artifacts. A. Units of a file request (the opening read, the head, a manifest of 2 KiB, a grant), made again and again for 6 s by 1, 2, 4 and 8 threads: monitor 29, 37, 35 and 32 units a second, a unit 33, 54, 111 and 246 ms at the median; shared 30, 58, 121 and 233 a second, 31 to 34 ms. B. A chunk's unit by one writer (the opening read, the binding's rows, two account reads, the head, the file's receipts, a block of two rows, the read-back): alone 14.5 a second, 66 ms at the median; beside 8 such readers, monitor 3.2 a second and 305 ms (the readers 27 a second), shared 12.3 a second and 80 ms (the readers 216 a second). C. One unit of 400 point reads beside the writer and 4 readers: it takes 3.5 s (monitor) and 3.4 s (shared); while it lasts the writer ends 1 unit and the readers 4, and the longest unit that meets it takes 3.5 s (monitor), or the writer ends 44 and the readers 385, the longest 124 and 67 ms (shared). Parts A to C have no gate. D (a second run, load 27 to 31; `results/04_root_monitor_gate.txt`): the same writer and 8 readers with the process gate around every unit, counted from asking for it. The writer alone 14.4 a second (68 ms), the readers alone 241 a second (31 ms). The gate's two sides (readers together, a mutator alone, the readers that waited before the next mutator) and no lock: the writer 7.4 a second, 129 ms at the median; the readers 60 a second, 127 ms. One permit in the order of arrival with the monitor inside: the writer 2.7 a second, 363 ms; the readers 21 a second, 364 ms | `results/04_root_monitor.txt` | 22 to 27 |
| 05 | `05_postgres_body.sh` | The statements between `BEGIN` and `COMMIT` of the same two units on PostgreSQL, which is what a body holds the root monitor for today, by `pgbench` (extended protocol), over the service's own migrations 1, 3 and 5 and 10 000 artifacts. A. A file request's unit (the metadata lock, the fingerprints, the artifact `FOR UPDATE`, a grant `FOR UPDATE`), one client: 0.36 ms of statements, 0.89 ms with `BEGIN` and `COMMIT`, 1 128 a second. B. A chunk's unit (the lock, the fingerprints, the artifact, the file's receipts, a receipt inserted, the artifact's row written again, the receipts): 0.79 ms of statements, 1.33 ms in all, 753 a second. C. The first unit by 8 clients: 784 a second, each waiting 8.9 ms at the advisory lock | `results/05_postgres_body.txt` | 22 to 32 |

What the experiments do not show: anything through the engine's Scala code (experiment 03's unit is three statements
sent by hand, without the queue, the gate and the fence's comparison; experiment 04's lock and gate are Python's and so
are its threads; experiment 05's writes stand in for `put`'s); a fold other than Python's as a stand-in for
`Exact.matching` (the statement sees only the folded bytes, so the fold's own rule is not under test); a server
configured by the managed provider.

## 14. Amendments from the fifth review (binding on the slices named)

Added by the integrator on 2026-12-02 after the review that approved round 5 with three advisories. The sections
above are as that review read them, except the cell of Q-M2 (a) in section 10, which is corrected in place because
the owner decides from that table. Where a section above and this one differ, this one holds.

1. **The figures of Q-M2 (a) beside readers depend on Q-M3 (section 10; binds nothing, corrects the table).** The
   7.4 chunks a second and the "nearly five" minutes for 2 GiB beside eight threads of file requests are those of
   Q-M3 (a) (the lease shared, the gate's two sides). With the monitor around a unit and one gate permit, Q-M3 (b),
   the same run gave 2.7 chunks a second `[O 04 D]`, about thirteen minutes for 2 GiB, and 3.2 a second beside
   eight units that do not take the gate `[O 04 B]`.
2. **How S2-ML's scenario holds a directory operation (9, the row S2-ML; 2.2; Q-M3 (a)). Binds S2-ML.** The
   scenario that pins the validation outside the directory's monitor cannot use "a bridge of the scenario that
   waits inside a call": `PosixNative` is a final class with a private constructor and native methods only, and
   the module's scenarios run the real bridge on the JVM and in the native probe. The scenario's thread holds the
   directory's own monitor instead (it synchronises on the `ConfinedDirectory`, which is what every directory
   operation holds) while another thread enters and ends a body of a shared lease, on the JVM and in the native
   probe. With that, "one file of `manure/server`" in 2.2 and Q-M3 (a) stands. If S2-ML finds that it needs a seam
   in `PosixNative` after all, the seam is part of S2-ML and those two places say "two files".
3. **The cleaner's unit is not ended by the unit's bound (2.6, "The cleaner's pass over `live/`" and the last
   sentence of "File work"; 6.2, the sweeper's row). Binds S2-M2's measurement.** The engine never fails a unit
   that wrote nothing, whatever its age (`shared/clickhouse-runtime`, `Units.scala`: `if (changes.isEmpty)
   delivery.succeed(result)`; its README names only a late block, a stale head and a late read). The cleaner reads
   its ids before its file work and sends no block. So nothing ends its pass at 60 s: it holds the writer queue and
   the gate's mutating side for its whole length, and "a cleaner that passes the bound finishes over several
   passes" does not hold. The bounds that bite first are the writers' queue wait of 30 s
   (`EngineConfig.production`) and a request's 30 s at the gate: once a pass is longer than that (around 100 000
   artifacts by this document's own arithmetic for the comparisons of 2.6), every sign-in, sign-out, grant, chunk
   and file request that arrives in its first seconds is refused `503`, at every sweep; a start is not ended by
   it, unlike on PostgreSQL. S2-M2 measures the pass at 10 000 and at 100 000 artifacts and reads the figure
   against those 30 s, not against 60 s and a failing unit.

**The questions, as they are put to the owner.** Q-M1 (the fence), Q-M3 (what a unit holds of the root monitor and
the gate), Q-M4 (the cut-over's protection of the root), Q-M7 (the receipt's guard) and Q-M9 (the sign-in's
reconciliation) each as a decision. Q-M2 (uploads as built), Q-M5 (the exact semantic scan), Q-M6 (a start passes
by an upload whose repair does not fit a unit) and Q-M8 (a longer poll interval) together, as costs the integrator
accepts as recommended unless the owner objects. The cleaner's pass over `live/` (2.6) as a defect of today's
service on PostgreSQL, by itself. The plan's "Owner decisions" records the numbers they get and the answers.

## 15. What slices S2-ML and M-C1 built and left (added by the integrator, 2026-12-02; binding on S2-PM and the storage slices)

**S2-ML (Q300; `RootLease` kinds in `manure/server`, merged with S2-ML-2).** The lease has two kinds; `lease()` goes
on making the exclusive one, whose code is the lines it was; no caller asks for the shared kind yet (S2-PM's wiring
does). 52 scenarios (32 of before, 15 of the lease, 5 of the cleaner) pass on the JVM and in the static native probe.
What 2.2 and the row S2-ML do not say, and the code does:

1. **Once a close has marked the lease, a thread that is not inside is refused at once with
   `ClosedChannelException` while the close still waits; a caller takes it as the lease closed.** A body's own second
   entry is still admitted while the close waits.
2. **A close asked from inside a body of the lease, or with the directory's monitor held, is refused with
   `IllegalStateException` and leaves the lease open, where the exclusive kind's close from its own body succeeds; a
   fixture closes a shared lease outside every body.**
3. **A shared close must not be asked with any caller-held monitor that a body in progress needs, a
   `ConfinedFile`'s included** (a caller that holds `file.synchronized` while closing waits for a body that is
   blocked in `file.write()` on that monitor). The lease does not track file monitors: this is a rule for callers,
   stated in the Scaladoc and the README. **Binds S2-PM's wiring and every fixture that closes a shared lease.**
4. **An interrupted close restores the interrupt with no monitor of the lease or of the directory held, after the
   directory's count is back** (the second review's required change: with the overridable `Thread.interrupt()`
   called under the entry-count monitor a closer's `Thread` subclass could deadlock against an exclusive body, and
   an override that throws left the lease marked closing). The lease calls nothing of a caller's under either
   monitor.
5. **Not verified, to be read before S2-PM's wiring asks for the shared kind:** on the native image a monitor's wait
   is implemented in Java (Substrate VM's `JavaMonitorQueuedSynchronizer.JavaMonitorConditionObject.await`, in
   `lib/svm/builder/svm.src.zip` of the pinned GraalVM). If it re-asserts an interrupt that arrives after the signal
   by calling `Thread.currentThread().interrupt()` once it has re-acquired the monitor, a closer of a `Thread`
   subclass interrupted between the last body's `notifyAll` and the return of its wait has its `interrupt` called
   with the counts' monitor held: item 4's cycle again. Then S2-PM does one of two things: the rule for callers gains
   "the thread that asks for a shared close is not of a class whose `interrupt` or `isInterrupted` waits or throws"
   and the Scaladoc's sentence is narrowed to what the lease itself calls; or the closer's wait is taken off the
   monitor that entries take. The scenarios keep the body inside until the interrupt is consumed and never meet this
   window.
6. **Predates the slice and stands:** `cleanupChildren` iterates the caller's `Set` and `filesystemIdentityAt` calls
   the caller's `Path` under the directory's monitor. S2-PM and the storage slices pass there only JDK collections
   and paths of their own making.

**M-C1 (Q306; the cleaner's quadratic pass).** `ConfinedDirectory.cleanupChildren` looks each directory entry up in
a set of the kept names by its bytes (`RawName`: `Arrays.equals`, `Arrays.hashCode`); nothing is decoded or
normalised; bounds, the order of removals, the sync and the returned count are as before. Measured on ext4 (JVM, the
best of three, load 49 to 64): 10,000 kept entries 310 ms before and 13 ms after; 31,623 kept 2.97 s and 40 ms;
100,000 kept 33.0 s and 140 ms; 10,000 with half removed 508 and 238 ms. 2.6's "The cleaner's pass over `live/`"
reads with these figures: the pass is no longer what bounds the cleaner's unit at the sizes the design names. The
measurement program is not in the tree (the raw outputs are the record).

## 16. What slice G3+ built (added by the integrator, 2026-12-03; binding on S2-PM, S2-MT and the storage slices)

G3+ with its follow-up G3+-2 (owner decision Q304; record of ports, section 12; `shared/service-auth/README.md`) is
merged on the integration branch. Where the body above says otherwise, this section holds.

- **2.4, as built.** `AuthTxn`'s one implementation is `StoreAuthTxn` (`manure/backend/src/main/scala/manure/Auth.scala`),
  over `ponygirls.auth.AccountStore`. The facade is `AccountStore` itself, which the library gives for a unit the
  caller runs on each store: `SharedAccountStorage.store(connection, history, rules, effects)` on PostgreSQL (the view
  the storage gave its own units, on a connection the caller holds), `MemoryAccountRows.store` in memory (slice L2)
  and `ClickHouseAccounts.writing` on the engine (slice S2-A). **Five members were added**, each stated by every store
  and refused by a view that states nothing of it: `AccountStore.reconcile(users)`, `AccountReads.reconciled(users)`,
  `AccountReads.live(users, owner, id, digest)`, `AccountStore.sessions(directory, ownerKey)` and
  `AccountStore.installDeclared(declared)(users)`, to which `StoreAuthTxn.installDeclared` gives the keyed users by
  name, so that they are mapped after the directory's lock and the collision check, as the port it replaced
  evaluated its reconciliation. (The first form mapped them before: a failing start then sent 19 statements where
  the base sends 21, and a declaration with a collision and an id that cannot be encoded got the other refusal.
  Restored in G3+-2; a case of `AccountsContract` pins that both faults give `config`.) `live(users, credential)` and
  `grant`, which L2 made public, judge a credential by the kind it says with one read; `AuthTxn.live` is asked with
  an owner, an id and a digest (Manure's `Identity` has no kind) and reads the session, then the token, as before.
  Two small members beside them: `Derived.isEmpty` (Q-M9) and `MemoryAccountRows.holdsNothing`. A view of
  `AccountStore` that a later slice builds states all five, or Manure's start over it fails.
- **The owner keys are Manure's and stay in Manure** (`OwnerKeys`, beside `StoreAuthTxn`): the library keeps a row
  under the owner it is given, and `StoreAuthTxn` maps a user id to its key before every call of the declared path,
  on every store, so the rows of a deployment are under the same keys on PostgreSQL, in memory and on ClickHouse, and
  a migration carries them as they are (a key is a digest and cannot be mapped back). The imperative core's sessions
  are the library's under that mapping (`sessions(directory, ownerKey)`). Manure's own in an account unit, which each
  store gives `StoreAuthTxn`: the start-up of the account rows (the schema on PostgreSQL;
  `ClickHouseAccounts.initialize` on the engine) and the creators' part of the identity history, a read of the
  store's artifacts. `AccountReads.reconciled` has no caller until S2-PM.
- **The hand-written `MemoryAuthTxn` is gone**; the in-memory leg is the library's logic over in-memory rows, with
  Manure's own rows in a form that refuses what the tables refuse.
- **Q-M9 is decided (b), owner decision Q304, and traced.** The unit of a declared sign-in that holds no derivation
  reads what names the hash and nothing else (the password files and the directory, whose read of the imperative
  users stays), so its reconciliation goes. The service knows the unit by `Derived.isEmpty`: a sign-in that holds no
  derivation ends `DerivationRequired`, or is refused for its form, before any lock and any write, so nothing is
  ever decided on a directory that was not reconciled. **The trace** (Manure's two account suites on PostgreSQL, 47
  cases): 12 identical; 35 differ only in such units, 143 of them and 189 statements: in 140 the one read of the
  fingerprints (a declared sign-in is 10 statements where it was 11); **in 3, the first sign-in after the declared
  users or a password file changed, the reconciliation that the unit made and rolled back before, 16 or 17
  statements each** (the directory's and the owners' locks, the fingerprints written, a session's deletion); the
  deciding unit still makes it, once, and keeps it. That is Q304 as the owner wrote it; its count of statements had
  been marked as inferred. Section 11's sentence on this ("neither was traced here") is superseded.
- **The guard of Q266 in Manure's suites.** `AccountsContract` and `AccountHttpContract` run under the guard against
  a password derivation inside a unit, and since G3+-2 their planes' test hasher is passed through
  `UnitsOpen.hasher`, so that the guard sees every derivation and not PBKDF2 alone (a mutation that derives inside a
  metadata transaction failed no case before and fails ten or more now). **`HttpContract` is not under the guard**
  and gives its plane the unreported hasher: for S2-MT, which rewrites that fixture, to bring under it or to say
  why not.
- **One file outside the slice's modules**: `nix/pkg/chronicle/source.nix`, where the list of Manure's shared test
  fixtures gains the account guard's two files, so that Manure's Nix checks see them.
- **Row G3+ of section 9, "Verified by", as it was verified**: the two contracts on both stores (three cases added:
  `live` by owner, id and digest at the port; a sign-in's two transactions at the port; both faults of a declaration
  give `config`); the library's four account contract suites on PostgreSQL with the base's test sources over the
  slice's main sources (three identical statement by statement, the plane's suite the same statements with 4 at
  other places between units of two connections); on the merged tree the other services' suites (the Log).

## 17. What slice S2-MT built and left (added by the integrator, 2026-12-03; binding on M-R1 and the storage slices)

S2-MT (merged 2026-12-03, `6c7ed55e3`; one review family, approved at its first candidate) is the last slice before
the storage slices. It added no ClickHouse code and changed no behaviour: the lane's list of cases is the base's,
name for name (46 suites, 857 cases), and the statement trace of the twelve PostgreSQL suites is equal (255 cases,
11,930 units).

- **The store leg.** `StoreLeg` (`manure/backend/src/test/scala/manure/StoreLeg.scala`): `name`, `memory`,
  `resource`, `deployment`; `MemoryLeg` and `PostgresLeg`. The eleven contracts take a leg in the place of
  `postgres: Boolean`, their 33 registrations name theirs, and every suite kept its class name. **A third leg is an
  object of the trait in a file of its own with its suites; no contract's file is edited for it.**
- **The lines of existing cases that changed, and by which of the owner's rules:** 21 lines that pass the leg to
  the fixture (Q359: how a case obtains its store), and the nine lines `if !postgres then`, now `if leg.memory then`
  (Q365, and its standing rule: a line of a case that only tests which leg it runs on is restated in terms of the
  leg when the fixture gains a leg). No other line of a case changed.
- **Narrower than row S2-MT of section 9, by the integrator** (existing cases' lines are the owner's): the two lines
  of contract bodies that use the fixture's optional PostgreSQL handle stay (`CatalogueContract`, `HttpContract`:
  they run where the handle exists), so nothing "moved to the PostgreSQL-only suites" and item 6 of 1.5 stands as
  it was; the two constructor shapes that S2-PM left (`Artifacts` over a semaphore, `Accounts` without `LaterParts`)
  stay with their calls, **and what those cases build on a third store is decided when a ClickHouse leg reaches
  their suites**; `SharedKinds` keeps its mechanism: a leg carries no kinds, they stay the suite's
  (`BackendFixture.kinds`), and a store whose wiring picks the shared kinds arranges them in its own fixtures.
- **Item 1 of 1.5 is done.** `Metadata.scala` and `Auth.scala` name nothing of `java.sql`, of JDBC or of
  PostgreSQL; their adapters and `JdbcTransactions` stand in `JdbcTransactions.scala`, `PostgresMetadata.scala` and
  `PostgresAuth.scala`, the text moved unchanged.
- **`HttpContract` is under the guard of Q266** (section 16 left this to S2-MT): its plane's test hasher goes through
  `UnitsOpen.hasher`; every case passes on the three legs, and a password hashed inside a metadata transaction
  fails a case on each.
- **For the storage slice that adds the ClickHouse leg (S2-M1, S2-M2), from the review:** a leg hands over a whole
  `BackendFixture` and a `Deployment`, which today only `BackendFixture`'s private steps construct, switched by a
  Boolean. That slice opens the shared construction as a step that takes a `StoreBackend`; it does not copy it,
  because what gives the suites their teeth sits in those steps (`Stores.counted`, without which no unit is counted
  and the guard of Q266 passes whatever the service does; `WatchedGate`; `GatedPayloads`). It runs the mutation of
  Q266 on the new leg's `HttpContract`, `AccountsContract` and `AccountHttpContract` suites.
- **Found, not changed:** `HttpPostgresSuite`'s case of a deletion beside readers of the same artifact has one
  transaction more in some runs than in others (a reader's unit, which the case races against the deletion); six
  lines of `ArtifactsContract` assert of a store that it answers every id asked, which a store that reads in parts
  must be held against when its leg arrives.
- **The target suite's case of the connection admission** failed once in this slice's verification by a race of
  its own (reproduced on the base's executable); the owner decided its correction (Q367, slice H15) and an interim
  rule of one reported second run until that is merged.

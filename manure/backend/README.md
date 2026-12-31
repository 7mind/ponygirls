# Manure Scala backend (port in progress; not activated)

Main class `manure.Main`; executable CLI `manure-server serve CONFIG.json` or
`manure-server --config CONFIG.json`. No Python production storage/server fallback.
The portable Python package registers only `manure` and `manure-mcp`, never a
server command; the retired Python server was deleted after every deployment
migrated off SQLite.
With the default `files: filesystem`, the payload root MUST already exist, with no symlink components. JNI mode
is `linked` for native static deployment, `shared` plus absolute `posix_library` for JVM verification. The physical
root claim precedes DB migrations and mutations. See [storage selection](#storage-selection) for `files: store`.

Configuration retains existing snake_case domain/network/limits/users fields.
PostgreSQL, the default store, requires a `database` object:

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

### Storage selection

`storage` defaults to `postgresql`; existing configurations keep their `database` object, pool sizing, startup
wait and root behavior. Set `storage` to `clickhouse`, `mongodb` or `memory` to select the corresponding adapter.
One process uses one store. `files` independently selects where the artifact bytes live:

- `"filesystem"` (default): staged and live bytes stay under `data_dir`, on every metadata store. For a durable
  deployment, back up the quiesced metadata store **and** payload root together, as before.
- `"store"`: staged and live bytes belong to the selected store; a durable store's backup must include those bytes,
  not a separate payload root. PostgreSQL, MongoDB and ClickHouse store them durably. With memory, metadata and
  bytes disappear when the process ends.
  Changing either setting is not a data transfer.

#### Transfer a filesystem deployment from PostgreSQL

`manure-server migrate-store CONFIG.json` selects an empty dedicated `clickhouse` or `mongodb` database from
`storage`, and reads the old PostgreSQL database from `database`. The command does not move bytes or create a
new payload directory. Use the same `data_dir`, `files: filesystem`, an enforced root binding, and the same control
directory and authority settings if present. For bytes kept inside the database, see the store-backed transfer below.
For the operator's backup and cut-over procedure, see [Store cut-over](../README.md#store-cut-over).

| State | Read from PostgreSQL | On the target |
| --- | --- | --- |
| Artifact, manifest, visibility, expiry, upload state | `MetadataReads` (artifact rows) | Carried exactly, including times, metadata, reservations and creator |
| Chunk receipts and both kinds of grants | Metadata receipt and grant row readers | Carried; staged bytes stay in place, so acknowledged chunks can be resent or the upload can continue under the normal TTL and limits |
| Values, edit state and history | `MetadataReads` and the edit row reader | Carried independently; the current values are not reconstructed by replaying edits |
| Recoverable external passwords | `MetadataReads.externalPassword` | Carried, never printed; keep both databases and backups private |
| Account state | `AccountExportSql` / `AccountTransfer` | Directory fingerprints, sessions, tokens, imperative users, enrollments, indexing preferences |
| Payload identity and receipts | PostgreSQL root binding, offline import destination, applied root-identity receipt | Carried byte-exact under the same payload-root identity and authority; pending root-identity migration must be finished first |
| Adopted embedding manifest | `PostgresManifestLedger.current` | Latest adoption, including source and adoption time; earlier adoptions stay in PostgreSQL |
| Catalogue aids, grant lookup rows, search state | Artifact and grant records (not PostgreSQL projection rows) | Lookup rows derived during import; search sources/snapshots rebuilt on first `serve`. Search can take longer to start; embedding jobs run again and can use the configured provider |
| Model measurements, payload tables, schema ledgers | Not transferred | PostgreSQL retains its model minutes, settled hours and adoption measurements; target adapters have no measurements store. Payload bytes remain on disk; target uses its own layout |

The lexical rule (`pony_retrieval_lex_rules`) is installed by the target's rebuilt search index on first `serve`,
not copied from PostgreSQL. `pony_retrieval_enabled_accounts`, `pony_retrieval_memberships`,
`pony_retrieval_source_admission` and `pony_retrieval_extra_attributes` contain no Manure data: it uses the
indexing preferences and explicit audiences, with only one value per projected attribute key.

The PostgreSQL source must be dedicated to the current Manure layout. Manure's own tables use their explicit
schemas. The account, retrieval, model and runtime ledger tables follow the service role's PostgreSQL
`search_path`: typically `manure` on a provisioned deployment, or `public` when the role has no schema of its own.
Preflight refuses missing tables or retrieval views, foreign tables and any extra user table, including hidden copies
in another schema. No staged-version rows are written by Manure. Retrieval views are checked as views, not given
triggers: the join views reject writes and the updatable views write through to guarded tables. After retirement,
each export page rechecks relation resolution and the table triggers before reading rows.

Preflight checks the source layout, stored receipts and the complete receipt set an unfinished upload would need
(including the missing chunks) against the target's finish limit: 400,000 on ClickHouse, 20,904 on MongoDB. It
refuses the first oversized artifact by ID before retirement, even if its current receipt count fits. Existing
receipts of unfinished uploads must match the configured chunk size; keep the source's chunk size for the transfer.
Finish or delete and restart a refused upload on the source before trying again. A ClickHouse
manifest may use at most 16 MiB of UTF-8; a MongoDB artifact document must fit BSON's 16 MiB. MongoDB also
checks the real projection and finish budget in a deliberately aborted unit for each artifact before retirement.
Imports commit
bounded pieces with their cursor: one artifact, one values set, one edit, one root/adoption, or at most 64 smaller
rows. The command verifies counts and order-independent SHA-256 fingerprints of the transferred kinds through
the target's own readers at one head; it does not compare the payload bytes, search results, projected lookup
rows, measurement history or backend layouts. ClickHouse pins its committed head. MongoDB writes a fresh witness
and waits for majority and journal acknowledgement before read-back; each page and the completing transaction
check both the witnessed head and its identity. A reused numeric head after rollback cannot authorize completion.
A rerun that finds the MongoDB target already complete reports it from a reading unit of the shared runtime, which
answers only from majority-acknowledged state (`shared/mongodb-runtime/README.md`): a completion that a failover
rolled back is not reported, and the rerun goes on from the reservation the target durably holds.

The command holds the exclusive root lease. It validates and reserves the target while PostgreSQL is frozen,
then installs retirement atomically. MongoDB confirms the matching reservation by a majority- and
journal-acknowledged write even on resume; a reservation that disappears leaves PostgreSQL active. PostgreSQL's retirement blocks DML and truncate on the metadata, account,
root, payload, retrieval/model and ledger tables. `serve` and `migrate` refuse before schema, account setup,
recovery, worker or sweeper writes; root-identity apply and the store-backed payload session also check retirement
before writes. `plan-root-identity` reads only. An incomplete target refuses startup. After read-back, one durable
rename of `.manure-store-owner` selects the target instead of the retired source. The root always has one owner,
although neither store is servable between retirement and verified completion. The root marker is independent of
the portable root-identity marker: changing the physical identity is still a separate operation.

#### Transfer store-backed payloads from PostgreSQL to ClickHouse

Use `files: store` and `storage: clickhouse` (or `storage: mongodb`, below) with both database sections and no
filesystem settings. An empty PostgreSQL store is valid. Both mixed placements are refused.
The metadata inventory above still applies except there is no filesystem binding, receipt or hand-over. The transfer
carries Ready live trees and Uploading staged trees, including explicit directories, zero-length files, unwritten
files, sparse ranges and bytes not yet receipted. It preserves receipts; normal startup repair may truncate an
unreceipted tail. Publishing or a tree inconsistent with its artifact state refuses before reservation with
`transfer-payload-state`: start the PostgreSQL service once to run recovery, then stop it and retry. Retired and
unowned trees and the payload cleanup cursor stay behind.

Read-only admission drains PostgreSQL writers and holds its payload advisory exclusion and table locks throughout
preflight. It checks declared and actual logical file lengths against the lesser of `max_file_bytes` and **64 MiB**,
plus artifact bytes, manifest entries/UTF-8 bytes, receipt lengths (`chunk_bytes`) and counts through finish,
search chunks, content grants, values and edit history, quota and unfinished-upload counts. It scans artifact
headers and grant keys in primary-key pages of 1,024 during the same freeze, keeping only aggregate counters for
users with unfinished uploads and artifacts with content grants. A size or capacity refusal leaves both stores
untouched: `transfer-payload-limit`, with `<limit name>: <count> affected artifact(s), limit <maximum> <unit>`
for each exceeded limit, without names or content. Other chunk-grid incompatibilities are `transfer-upload-chunk-size`.

Before the durable reservation the command writes no row and creates no table other than the
engine's own two empty tables, which every start creates as well; a target that holds
only those is an empty target to a rerun and to a server's start.

After admission the command reserves a nonservable ClickHouse target, then commits the PostgreSQL retirement.
It creates the payload table only under that durable reservation; an interruption during physical preparation can
resume on the same target. Then it writes payload trees before metadata. Each payload unit commits one tree header, entry, or **up to 1 MiB raw**
with its cursor. A dense, MiB-aligned GiB takes 1,024 block units: 1,024 source copy selects, up to 1,024 staged INSERTs and
1,024 cursor/control commits. A dense block adds up to seven ClickHouse point reads when copying (including the
cursor and inventory) and three snapshot reads when verifying, before runtime head, floor and commit read-back
statements. PostgreSQL rechecks the catalogue and retirement on each copy page. Admission makes another 1,024
logical page reads per GiB, plus acknowledged ranges. A dense GiB writes and reads back about 1.33 GiB each on
the ClickHouse wire (base64, excluding framing). Holes need no staged INSERT; each logical block still advances
the cursor. Each file rounds its last block up to a unit; tree/entry pages and metadata are additional.

Read-back at one ClickHouse head uses the production payload decoders, hashes each file's logical bytes with
SHA-256, checks Ready manifest digests, and compares topology, lengths and file digests along with the metadata
fingerprint against the frozen PostgreSQL source. Only that verified head can complete. A failed stage INSERT can
leave unnamed physical bytes; they stay. Collection remains disabled for this placement.

#### Transfer store-backed payloads from PostgreSQL to MongoDB

Use `files: store`, `storage: mongodb` and the same PostgreSQL source section. The inventory, freeze and
configured limits above apply. The MongoDB `files: store` placement additionally admits:

| Limit | Where serving enforces it |
| --- | --- |
| Lesser of **256 MiB** and `max_file_bytes` per file, **2,304** or `max_files_per_artifact` manifest entries, and **8 MiB** or `max_request_body_bytes` of manifest UTF-8 | Request/manifest checks, `MongoPayloads.stage` and the version document |
| At most **1,024 receipts** per artifact, reduced by the configured artifact/file-count envelope; existing receipts plus every missing slot must fit, and the declared files' slots at 256 KiB must fit the placement envelope | `MongoPayloads.stage`, `MongoStorage`'s receipt capacity at PUT, finish and repair; existing receipt length at most `chunk_bytes` |
| **16 MiB** of projection path budget (512 bytes per path, plus twice its UTF-8 length and 80 per Unicode scalar) | `MongoPayloads.stage`; keeps room for non-path chunks and the finish receipts in the MongoDB retrieval unit |
| **16 MiB BSON** per document; metadata page at most **25,000 documents / 100,000 index entries** including its cursor | MongoDB document bound and the runtime admission that also bounds serving writes |

The `metadata extras size` admission limit is **16 MiB of encoded BSON** for one artifact's values, external
password and editing row combined: the size of one maximum MongoDB document. One artifact's Extras and the
transfer's cursor commit together, in one writing unit of at most five calls (the marker's read, the two optional
inserts, one insert of the values, the cursor's write), then the runtime's fence and the commit. The transfer does
not split one artifact's Extras.

**Deployment assumption.** That unit must reach its commit within the runtime's 45 seconds and commit within the
runtime's 10. At the ceiling the payload alone takes 8 seconds on a link of 2 MiB/s to the primary, which leaves
37 seconds for everything else in the five calls and the fence (about 6 seconds a call). A deployment that is
slower than that for a ceiling-sized artifact cannot commit its Extras: the unit ends without committing
anything, PostgreSQL stays retired, and a rerun of the command retries the same unit, which succeeds only once the
deployment meets the assumption again. The default 1 MiB and 256-key limits on values fit even with BSON framing
and both optional documents, so this cap refuses nothing at default service limits, and at those limits the unit
carries about 1 MiB.

Declared and actual lengths, artifact bytes, manifest entries/bytes, values (key count, bytes per value, total
bytes), edit history (count and bytes), per-artifact content grants, quota and session counts are checked against
the target settings before reservation. Source admission reads version entries, values, edit keys and receipt keys
in indexed pages of 1,024; the upload grid is checked against the manifest in memory. An oversized artifact's
partition never needs an unbounded aggregate or join. In MongoDB the non-pageable deletion tail (artifact,
values, edits, editing row and external password) must also fit 25,000 documents and 100,000 index entries;
for store payloads, serving purges the search source and can remove receipts, grants and snapshots in earlier
units. A later unit can thus spend its full budget on that tail. These checks complement manifest
validation, edit and grant writers, and `init`'s quota and session checks. The neutral search chunk ceiling is
also checked; the MongoDB placement's stricter manifest and path bounds constrain valid Manure projections first. The same read-only limit and grid
refusals above apply. No target write or projection is used for admission.

Before the durable reservation the command can leave only the runtime's own head document
(`ponygirls_store/_id=head`, `n=0`, `layout=1`) and the ordinary empty metadata collections and indexes
prepared at startup. No service document, payload document, payload collection or companion database exists
from the transfer at that point. A preparation-only target is empty to both a rerun and a server's start.
After reservation the target refuses serving and schema migration, even with a different placement. MongoDB
is not a `collect-store` target. A majority/journal-confirmed reservation authorizes PostgreSQL retirement.
After retirement the command prepares the companion database, copies payloads, then metadata, then verifies
and completes. The values for an artifact's metadata page use bulk insert in the same unit as its editing row,
password and cursor; the unit does not spend a round trip per value. Keep **both** MongoDB databases on resume
or when backing up the completed target.

A payload page is a tree header, entry, or at most **1 MiB raw**. A block commits up to four 256 KiB piece
documents with its one cursor document (five documents and five `_id` entries, plus the runtime head write).
A dense, aligned GiB costs 1,024 source copy range SELECTs (plus PostgreSQL's per-unit guard checks), 4,096
piece documents in 1,024 batched inserts, and 1,024 cursor writes, head updates and commits. Per block there
are up to six point reads on copy (including the reservation), plus a range read and four point reads on
read-back; admission reads the source bytes once more, plus acknowledged ranges. Bytes are BSON binary,
roughly 1 GiB sent and read back for a dense GiB, excluding framing. Holes need no piece writes; file tails
round up to a page. An unknown page outcome leaves either all its pieces and new cursor or none of them:
a rerun reads the owner and last committed cursor and does not replace an artifact. Normal orphan cleanup
can reclaim detached versions after cut-over, but a failed page never leaves loose pieces or a candidate chunk
for cleanup; the committed prefix stays attached for resume. Abandoning a failed transfer requires keeping
or discarding the two target databases together, not deleting parts from the quarantined target.

Verification uses the production MongoDB manifest, length and sparse-range decoders, checking the companion
head and the metadata head and witness. It hashes the logical bytes of every file and stage with SHA-256,
checks Ready manifest digests, and compares topology and metadata fingerprints against frozen PostgreSQL.
A mismatch leaves the source retired and the target unservable; resume never silently overwrites bad bytes.

`Payloads` defines staging, receipt and publication independently of metadata. An opened payload exposes size,
bounded offset reads and close, and remains readable after deletion.

- **PostgreSQL:** durable metadata, search, accounts and model measurements. Use the existing `database` section.
- **ClickHouse:** durable metadata, search and accounts in an existing database; configure the `clickhouse` section.
  Starts wait for the endpoint before acquiring the engine. A fenced or faulted engine stops serving. The Models
  view is not available, including when embedding is enabled.
- **MongoDB:** durable metadata, search and accounts on a replica set; configure the `mongodb` section. Startup waits
  for the primary before opening the serving pool. A root-identity fence stops serving. The Models view is not
  available, including when embedding is enabled.
- **Memory:** no database section needed. With `files: store`, no payload directory or JNI library is needed (the
  optional UI directories and authentication files are independent). With `files: filesystem`, use a disposable
  payload root: metadata, sessions, search, model measurements and the binding are volatile but the files remain.
  A new process does not adopt a nonempty payload root left by the old one. In filesystem mode `root_authority`
  remains unsupported on memory, and root-identity commands still refuse `root-migration-unsupported`.

| Setting / startup step | With `files: store` |
| --- | --- |
| `data_dir`, `native_mode`, `posix_library` | Refused when present. No root opens, filesystem namespace creation, JNI, physical claim, or legacy SQLite check. |
| `root_binding`, `root_authority` | Refused when present. No filesystem ownership adoption, inode/marker validation or Kubernetes volume authority. A recorded filesystem binding or import is refused, not adopted. |
| `migration_receipt_dir`, `migration_manifest_max_bytes`, `migration_manifest_max_entries` | Refused when present. No offline receipt/inventory or root-identity migration; `plan-root-identity` and `migrate-root-identity` refuse this placement. |
| PostgreSQL payloads | A database backup includes metadata and payloads. Versioned entries refer to sparse 64 KiB `bytea` pieces; publication switches the live version in one commit without copying bytes. |
| ClickHouse payloads | A database backup includes metadata and staged payload bytes. Store placement supports files up to 64 MiB, or `max_file_bytes` when lower. |
| Lease and single-writer rule | No physical lease. In memory the store is private to the process. ClickHouse excludes competing processes with a database writer lease and refuses filesystem starts on a database assigned to store payloads. Its process gate still orders local payload operations. |
| MongoDB payloads | Back up the quiesced metadata and payload databases together. The replica set stores 256 KiB sparse pieces, manifests, file lengths and version pointers; there are no external payload files. See [MongoDB storage](#mongodb-storage) for admission, costs and crash recovery. |
| `migrate`, account/index initialization, recovery, sweeper, HTTP | Schema/bootstrap and service behavior still apply. `migrate` remains schema-only; `serve` recovers the selected payload namespaces. |

A directory-only key is a configuration error even if explicitly `null` or set to its filesystem default; the
error names the member, never its value. For memory, size the quota to available heap: received blocks and any
older versions pinned by open downloads are held in memory. An upload whose full tree (including implicit parents
and unwritten files) cannot fit the cleanup bound is refused as `invalid-manifest` before it is staged.

**ClickHouse payloads.** Back up the quiesced database, including `control` (metadata, payload indices and
retirement inventories and markers) and the staged `manure_payload_bytes` table, with the other service/index
tables. A single server-clock writer claim lives in `control`: a second start cannot claim an unexpired lease.
A persistent placement mark also refuses a filesystem start after the writer exits. A database already owned
by a filesystem start cannot be claimed for store payloads. Every store-backed payload and metadata writing
unit checks its owner and fences its commit at the server. It excludes other service writers between units too:
finish hashes and checks the tree under the service gate, then revalidates the artifact in the publishing writer.
Repair after a digest mismatch or on restart also reads the bytes outside the metadata writer and revalidates
its artifact and receipt snapshot there before committing receipt changes. The lease lasts five minutes, renews
on the same writer queue every 30 seconds, and is released on a clean stop after HTTP closes its handles. On
process death the next start must wait for expiry; a failed heartbeat ends serving. The writer-exclusion case
starts an independent service instance in the same JVM against the same database while the first is idle
between units; it also checks rejection of filesystem placement, including after the first service stops.

A PUT that writes bytes issues one staged INSERT of up to five 1 MiB pieces for a chunk of at most 4 MiB (five
if unaligned). The URL-safe base64 form of a full piece is 1,398,104 bytes; five encoded pieces with row framing
are under 7 MiB. The staged rows are separate from the metadata block and are durable before the references
and receipt commit together. The stage opens and is recorded at the same unit stamp, so a PUT does not spend
any of the staging horizon waiting for a later writer. The recording unit still has a 60-second commit
bound. If the recorded collection floor already excludes the stage, the PUT fails as
unavailable; a later PUT stages anew. Failed units leave no published reference; after an uncertain commit, read
the receipt or replay the same chunk to establish whether it landed, not delete the bytes. A fetch or hash read
asks for at most eight pieces (even the extra row used to detect a malformed answer stays under 13 MiB of the
engine's 64 MiB response bound). Read scratch space is bounded independently of file size; this excludes the
returned array, which is proportional to the requested range up to EOF. HTTP requests at most one 7 MiB block.
Missing ranges are hashed and read as zeros; truncation masks old suffixes so
that a later extension cannot resurrect them. Masked pieces remain physically referenced until overwritten or
retired with the version.

Publishing switches the staged and live version pointers in one control commit, without copying bytes. An open
handle pins the immutable version in the process (and caches at most one piece); after deletion it still reads
through that version until close. A crash drops the pins and leaves the retirement markers durable. A retirement
scan revisits skipped versions when their last pin closes, or after restart, before reporting completion. Cleanup
detaches a root and queues at most two versions in one unit. Orphan probes read up to 64 exact slots in the
active-root directory, not a range of roots. A prune reads one numbered inventory page by exact key and deletes
its at most 64 data names, then atomically deletes that page and advances the retirement cursor. The page holds
just the names: the probe never scans a version or its preceding tombstones and never reads payload. Charging
each name one full encoded piece plus 16 KiB for framing and both old and deleted key/index entries, and reserving
1 MiB for the page and checkpoint, gives less than 88 MiB per unit. A later unit removes the marker only after the recorded cursor
reaches the frozen inventory length. An orphan pass spends at most 16 units (including its initial metadata
unit), with current metadata checked before each detach. If more work remains, it reports `CleanupIncomplete`
after the last checkpoint commits. Startup continues immediately; a periodic sweep resumes on a later pass.
Both get fresh known IDs. A refusal also leaves the last committed checkpoint to resume from. The
[ClickHouse collector](#clickhouse-collection) reclaims bytes after their last remaining name is gone and the
stage is more than seven days old.

The supported store file bound is **64 MiB (67,108,864 bytes)**, or `max_file_bytes` if lower. `GetCapabilities`
reports that effective bound. A larger file is refused as `invalid-manifest` before staging any entry. Use
`files: filesystem` for larger files, on a deployment prepared for that placement: changing the setting on an
existing store does not migrate bytes. The general quota, artifact and manifest limits still apply (default
admission: at most 2 GiB per artifact).

The file bound keeps the PUT writer's two receipt scans to at most 256 receipts each (one 256-row data page plus
an empty probe), even at the 256 KiB minimum chunk size. Keep `chunk_bytes` fixed for uploads in progress. At a
conservative 16 KiB per encoded receipt row, including its full path and framing, one page is at most 4 MiB of
the 64 MiB answer bound. Staged piece rows fit the server's row ceiling; only their names, the receipt and small
inventory updates go into the metadata block (limit: 1,048,448 rows, just under 256 MiB). Clearing that file's
receipts writes at most 256 receipt tombstones. A full file has 64 pieces; reads and cleanup page them, so neither
the answer limit nor cleanup's unit budget requires a whole-file read or block. These are computed work bounds,
not a file size extrapolated from the engine's arithmetic maximum.

`ClickHousePayloadMeasurements` on the owned local ClickHouse server used a deterministic, incompressible
64 MiB file and a 4,096-byte UTF-8 path. It measured all 256 PUTs at the minimum chunk size, including staging
and both receipt scans: the slowest was 1.14 s and the last was 0.40 s, versus the 60-second writer bound.
Finish took 2.58 s and consuming and verifying the fetched body through the open payload took 2.15 s; both
leave more than tenfold margin against the default 30-second request deadline in this local sample. Deletion
took 0.72 s. This supports a one-page receipt budget rather than extrapolating through many receipt pages; it
is not an HTTP or network benchmark, or a deadline guarantee for a busier database or a many-file artifact.

At the default 1 MiB chunk size, one full file takes 64 PUTs, eight payload hash reads and one publication
commit plus metadata and structure work, and ten payload reads for a sequential HTTP fetch. A single-file
artifact with no truncation history or open handles needs one detach, two index-pruning commits and one
marker-removal commit after metadata deletion. For many files the cost sums across files (inventory pages are
shared across the version); the request deadline and store throughput still govern total finish time.

#### ClickHouse collection

For either payload placement, the serving process runs one pass ten minutes after startup and ten minutes after
each pass ends. The floor update uses the serving engine's writer queue, alongside metadata, sweeper and indexing
writes. Removal holds neither that queue nor the artifact gate. See the `manure collection` line on standard
error for the slot and stage floors, conflicts, removed counts and `ended`/`unfinished` mutations. Partial or
failed passes wait until the next interval unless a store-backed pass needs a fresh lease (below); serving continues. After a ClickHouse restart, the first writer still
registered with the old server can get `store-unavailable`; if that writer was the collector, it logs the
failure and waits for the next interval. Shutdown drains an in-flight pass before releasing the engine and root
claim. There is no single pass deadline: the ten-minute `deleteWait` cutoff applies to **each** mutation wait,
plus polling and statement time. A pass has multiple waits per table and can outlast a supervisor's stop timeout.

A pass reclaims old superseded versions, tombstones and headers in `control` (Manure, account and retrieval rows).
It does not expire live grants or delete filesystem files; those are the service's own cleanup. For the `manure`
index it also reclaims unnamed rows of `retrieval_chunks_v3`, `retrieval_parked_v3`, and all canonical
`retrieval_vectors_<dimension>` tables found in this database, even from a retired profile. Production horizons
are ten minutes for selecting the slot floor and, with `files: filesystem`, one hour for admitting the recording
of a stage; an unnamed stage becomes eligible after two hours in that placement. Both floors are recorded before removal. A reader below the slot floor
fails, and the staged deletion keeps any stage still named by a remaining `control` row. See
[the engine's guarantees and limitations](../../shared/clickhouse-runtime/README.md#collection).

Run `manure-server collect-store CONFIG.json` for one pass, printing the same report to standard output. It does
not migrate or initialize a store. With `files: filesystem` it claims the configured physical root and any offline control directory,
validates the store's ownership and transfer state, and refuses while a server or import holds that root. If
the observed physical or portable binding cannot be matched (including `root_binding: {"mode":"unsafe-off"}`),
the import is unfinished, or the layout is not current, it refuses with a fixed `code=config` line before
collection writes. A filesystem-configured collector also checks the recorded payload placement before every
pass and refuses a store with ClickHouse-backed bytes. Use the serving schedule to collect without stopping
the server. A pass beside a writer that does not share the claim can lose every attempt at taking a slot; it
then removes only at the recorded floor. A writer whose slot was taken gets `conflict-with-writer` when the
engine confirms the conflict; its request is answered `503 unavailable` with `Retry-After`, and nothing of
that metadata unit committed. A commit in doubt is not reported absent. Multiple hosts independently serving
the same filesystem-backed store are not supported.

A pass needs `ALTER DELETE` on `control` and each inventoried staged table, and `SELECT ON system.mutations`.
Without them, both entry points report `stage=collect-store code=collection-not-permitted`, naming every missing
privilege and saying deleted data stays until it is granted. The command exits nonzero. No floor or delete is
written on that refusal. The managed provider's tenant identity deliberately holds neither mutation privilege
nor access to `system.mutations`. Do not elevate it; use an isolated server where collection is required.

**With `files: store`**, the same pass also collects `manure_payload_bytes`. A stage is eligible only when no
remaining control row names it and its server-clock age exceeds seven days. The stage horizon is 3½ days:
the engine subtracts that horizon plus the larger of that horizon and the control table's 60-second stale
bound. The stage floor is shared, so the same seven-day minimum applies to unnamed search-index rows here;
the ten-minute control horizon is unchanged. The collector does not lock out local uploads.

Each pass runs under the ClickHouse payload writer lease. After the engine checks the tables, privileges and
lease, it commits a durable mark with the inventory immediately before the first delete. A pass that has
nothing to delete writes no mark. Each delete carries the holder's unique ID, checked where the server rewrites a part. Loss of the
lease stops further deletes, reports `code=collection-guard-lost` and stops serving as on a failed heartbeat.
An in-flight rewrite may already have passed the check; the new holder settles unfinished deletes across the
control, index and payload tables before serving. A successful settle clears the mark. On `collection-settle-unfinished`,
wait for deletes to finish and start again (the settle has one ten-minute cutoff, besides statement time).
Settlement requires an unfiltered `SELECT ON system.mutations` (no applicable row policy),
`CREATE TEMPORARY TABLE ON *.*` for the engine's read-plan check, and visibility of all current and marked
staged tables. A dropped retired table does not need to be recreated if its absence is visible. `ALTER DELETE`
on the target is needed to end a failed delete, not to observe a healthy one. Without the required access the
identity can serve only when there is no mark. With a mark, `collection-settle-not-permitted` names the missing
access; use an identity that can settle and clear it before restarting with a restricted identity. To collect,
Manure also needs `SELECT` on `control`, `SELECT(stage)` on each staged target (including retired vectors), and
`ALTER DELETE` on each target. These admission checks happen before the mark is committed.

If a pass leaves the mark, the same holder reports `collection-restart-required` and sends no more deletes.
An unacknowledged delete can register after an empty mutation check and still act under the original holder's
guard. Restart so a fresh holder can settle: any older delete registering after that settle is inert.

Stop old binaries before upgrading. The first store-backed start upgrades the Manure layout from 1 to 2 in
its lease acquisition unit, preserving the store identity. Older builds refuse layout 2; downgrading the
binary or using filesystem placement is not supported on that store. Filesystem stores keep layout 1.
With `files: store`, run `collect-store` only after the serving process has released its lease (or the lease has
expired after a crash). It refuses a held lease, an empty or unlaid store, a wrong placement, a non-current
layout and an unfinished import. It claims only the lease of an existing store, settles before collecting, and
checks the staged tables read-only before collection admission. It makes no table and chooses no placement.
Refused admission writes no collection row. If an admitted pass stops early, `collect-store` exits nonzero
with `collection-interrupted`, the reason, and what it knows about writes to the floor and mark. For example,
lease loss before the first delete can leave `floor=written mark=unchanged` with no delete submitted. The
floor is not rolled back; a mark left by a delete that may still be running stays for the next holder.
Use the serving schedule for online collection.

The guard and settlement fence deletes, not late receipt publication. Safety assumes one compatible layout
and collection configuration on the store, a server clock that does not jump forward enough to bypass the age
checks, and that ClickHouse publishes an accepted statement within its execution bound or refuses it. This
last behavior was observed for a throttled write, not established for all delays. A receipt published after
its slot token is forgotten can name removed bytes if those bytes have also aged past the stage floor. Token
loss and stage eligibility are separate conditions: the token can fall out of the deduplication window or
be forgotten when ClickHouse drops the emptied part. A pass does not wait for commits in flight.

**PostgreSQL store payloads.** `manure.storage.postgres` contains the payload adapter; the existing PostgreSQL
metadata adapter stays in `manure`. The `manure` migration ledger creates `payload_versions`, `payload_entries`
and `payload_pieces`. `bytea` rows are ordinary transactional, MVCC and backup data, unlike large-object OIDs
with a separate lifecycle. `STORAGE EXTERNAL` lets PostgreSQL TOAST these values without trying to compress
already compressed or binary data. 64 KiB matches an HTTP stream block and bounds the cost of rewriting a partial
piece. Missing pieces and short piece tails read as zeros up to the entry's logical size. Exact UTF-8 paths are
stored separately from their SHA-256 index keys; a collision is refused, never allowed to alias a file.

A local JVM measurement on an owned PostgreSQL database used the same deterministic, incompressible 512 MiB
file on each placement (4 MiB upload chunks, warm reads, localhost database and in-process HTTP route). The
completion hash took **0.69 s** on the filesystem and **1.68 s** in PostgreSQL. The full HTTP body, consumed
and checked against its SHA-256, took **1.95 s** and **1.56 s**, respectively. These are one-run measurements,
not network guarantees.

One additional PostgreSQL session holds a database-local advisory lock before migrations and recovery. It also
runs the payload transactions, outside the metadata pool. `serve` checks the same guarded session every five
seconds: permanent loss ends serving with `payload-store-lost` for the supervisor to restart, never an unlocked
reconnect. Payload writes commit
synchronously before metadata acknowledges them. No directory identity is needed; the serialized process-local
lease and gate still order work within one process. Do not switch a populated deployment just by changing `files`.
Retired versions are invisible to new opens; open responses pin them in-process until the last close. A crash
leaves the retired rows, not durable pins, so the next start or sweep can reclaim them. Space becomes reusable
under normal PostgreSQL vacuum rules.

An upload write is one transaction: at most 65 pieces for the largest (possibly unaligned) 4 MiB chunk, and at
most 64 path entries including parents. The conservative ceiling is 400 changed logical row values and 800
associated index values, below 9 MiB together, counting both sides of updates. These are application bounds,
not PostgreSQL page, TOAST or WAL counts. A deletion transaction charges a single budget: at most 16 piece
rows (1 MiB at their maximum size) and their keys, or one entry/version after proving its child range empty.
Truncation also reserves one entry's old/new size row and index values within that same unit; the final boundary
shrink rewrites at most one piece. Including the probes and both sides of updates, these deletion/truncation steps
fit 64 logical row values, 128 index values and 1.125 MiB. No cleanup probe loads a payload value. Version scans
page at 64 keys. An orphan pass spends at most 16 page, retirement or reap transactions together, plus the
initial cursor read, the final key probe and the cursor update. If this budget or the configured cleanup-entry
limit is exhausted, the pass reports incomplete and commits its cursor before the unfinished version. Its
retired marker stays until its children are gone. Startup continues in a new metadata unit; a later sweep or
restart also resumes with freshly read known IDs.

The byte ceiling is the least of quota, `max_artifact_bytes` and `max_file_bytes × max_files_per_artifact`
(default **2 GiB** per artifact, **512 MiB** per file). For files of sizes `s`, uploads spend one transaction per
write (`ceil(s / chunk_bytes)` writes per file), plus one stage-version transaction, one per tree entry and one
publication. Completion hashes in 1 MiB blocks outside the metadata transaction, under the same payload writer
exclusion. Repair also stages, checks receipt bytes and truncates outside the metadata transaction. Its short
writer revalidates the artifact and receipt snapshot before committing changes. The publishing writer rechecks
authorization, expiry and the artifact. HTTP fetches
read up to 1 MiB in one transaction, fetching only pieces that intersect the selected range. At defaults four full files take
2,048 payload writes and 2,048 body reads, plus opens and close checks; fragmentation adds up to a partial block
per file. At 5 ms PostgreSQL round-trip latency, 512 read units add about 5.1 s for a SELECT and commit per
unit. Transferring 512 MiB of incompressible bytes alone takes at least 42.9 s at 100 Mbit/s, before round trips
or hashing. A longer transfer needs a longer caller deadline and a compatible server deadline, as on the
filesystem; this adapter does not extend either. Deletion retires the version,
then costs one transaction per 16 stored pieces
rounded up **per file**, one per tree entry, one for the version marker, and bounded key scans. For those four
full files that is 2,048 piece-deletion transactions, plus entry, version and scan work. A point-in-time export
can use one repeatable-read snapshot and follow staged/live version IDs to entries and piece numbers in key order;
it should not export the retired queue or the orphan scan cursor as payload content.

For ClickHouse, `clickhouse` contains `url`, `database`, `user` and optional absolute `passwordFile`. For MongoDB,
`mongodb` contains `uri`, `database` and optional `login` with `user`, absolute `passwordFile` and authentication
`source`. Use a credential-free `mongodb://` replica-set URI; SRV discovery is not accepted by offline configuration
validation. Both sections accept `startWaitMs` (default 120,000; range 1,000 through 3,600,000).

`check-config` validates the selected section without contacting a database or opening a credential file. `serve`
uses the same validation, then opens resources. `migrate` initializes the selected store's schema only.
Root-identity commands operate on the selected durable store. Stop all serving processes first, even on stores that
fence stale writes rather than sampling clients.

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

The account and Models interfaces use their own shared Baboon types. Send `Accept: application/x-baboon-ueba` on
these reads and writes and the same `Content-Type` on account POSTs (even `EmptyRequest` has a binary body).
The method, target path and response status select the type, including the account error or Manure branch of the
Models failure. Only the provider callback is a browser navigation; its redirect has no body. Neither control plane
is available on a content host.

Current generated artifact API ([`../docs/current-api.md`](../docs/current-api.md)): `POST /api/current`
(`ClientEnvelope`) and `POST /__manure/current` under an artifact root (`ContentEnvelope`) take one compact
Baboon UEBA value and answer `ServerEnvelope`. Use `application/x-baboon-ueba` for both `Accept` and
`Content-Type`. Missing or incompatible `Accept` is 406, wrong body type is 415, both empty. The request size
limit applies to the actual frame. Malformed or trailing bytes are `BadEnvelope` with the nil request id;
`UnsupportedVersion` on a decoded envelope echoes its id. A chunk PUT still sends the raw bytes and their SHA-256,
but requires the same `Accept` for its `ChunkReceipt` or error. File downloads and browser forms do not require
this header. Artifact errors, including those on file routes, use `ServerEnvelope` in UEBA. Update the clients and
server together: there is no JSON fallback or change to stored data, receipts or upload resumption.

Server startup migrates the empty/current PostgreSQL schema only; NEVER imports SQLite. Live activation/rotation/
deletion is not authorized by these files.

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

**The semantic leg is the exact scan, whatever the index holds.** On PostgreSQL `PostgresSearch.retrieval` constructs
the index with `SemanticScan.Exact` of `shared/retrieval-postgres`, as Blabber's storage does. The ranked page of a
semantic or hybrid query is one statement of the index. Its semantic leg computes the distance of every published
chunk in the query's scope, keeps each artifact's nearest chunk and takes the nearest 1 000 artifacts; a hybrid page
also takes up to 1 000 chunks that match the query's words and fuses the two legs. After the page the service reads
each hit once more before it delivers it, a statement of the index for each (`RetrievalReads.visible`, in
`Search.query`), to check that the reader may still see that publication. No count goes before the page, and no
statement of this service reads an approximate index: the library no longer creates a per-profile graph over the
chunks, and each publication links its chunks to entries of the shared entries table, which an `Exact` page does not
read. So the semantic leg ranks exactly at every size, and what a page costs grows with the chunks
in its scope. `EmbeddingIdentityPostgresSuite` records the statements of a semantic and a hybrid search of a service
started through `Main.resources`: none is of the approximate path. Beside them it records the same question of an
adaptive handle as a control. Before the entries index is built the control's semantic and hybrid questions are
refused (`config`, `Absent`); once it is built they send four settings and one page that combines the count and the
walk of the entries graph.

The scan this replaces, the adaptive one (`SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks)`), counted the
chunks in the query's scope before every query and answered a scope above 20 000 published chunks from an HNSW graph
over the chunks. In this layout every chunk (an artifact's name, each path of its manifest, each tag, its host name,
its project path) had a node of its own in that graph, and a group of more than about 320 chunks with one vector could
end a scan of it early: an answer then came back short, or full and not the nearest, without an error (measured on
the same graph in `haystack/server/README.md`, "The unified search on PostgreSQL"). The conversion that a start now
runs retires that graph and gives equal stored vectors one entry; an adaptive handle would walk a graph of entries,
not of chunks (`shared/retrieval-postgres/README.md`, "What a search reads"). This service does not select it. The
exact scan is the owner's decision of 2026-12-12 and stays until the owner decides otherwise, after the entries index
is provisioned and checked ("Upgrading a PostgreSQL store" below). No configuration key chooses the scan; it is
`PostgresSearch.retrieval`.

**What a page costs** was measured on 2026-12-12 in two synthetic runs on the shared index; the conditions, the
tables and what was not measured are in `haystack/server/README.md`, "The unified search on PostgreSQL", "What a
page costs". The runs were of the page statement as it stood at the commits named there; the statement has been
rewritten since (the same exact semantic leg, with another order among equal distances; another word leg, another
rerank and read of the payload, and a check of the index's lexical rule), and nothing here was measured on the
rewritten statement. A figure is the time of the index's page statement in its transaction and not a request's latency,
and none is this service's own cost: 43 844 is the number of published chunks its index held that day (read by a
count statement), and the runs have that many chunks. In the synthetic run at 256 dimensions, the dimension of the
model that both services are deployed with since 8 December 2026 (the embedding-models campaign's record of the
rollout; not measured by this unit), a semantic page took 326 ms and a hybrid page 329 ms at 43 844 chunks (the
medians of twelve calls each, a semantic and a hybrid call in turn, at a load of 46 to 48). In the synthetic run at
768 dimensions at the same chunk count: 790 and 563 ms (five calls each, all semantic ones first, at a load of 65
to 75), and at 100 000 chunks 1 253 and 1 641 ms (a load of 48 to 62). Hybrid is what a client's text search asks
for where the server offers it and nothing selects the catalogue (`../docs/query.md`, "Mode selection"). Neither
run isolates the cost of the word leg. Over the measured points the cost is roughly proportional to the chunks in
scope. The statement's bound of 30 s (`statementTimeoutMs`, and the role's own setting) was not approached: by the
costs a chunk at 100 000 chunks in the run at 768 dimensions a page would take 30 s at about two million chunks in
scope, an extrapolation over about twenty times the largest size timed and no measurement. The runs' sources have
four chunks; an artifact has a chunk for its name, for each path of its manifest and for each tag, so one with a
long manifest counts for many.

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
decided manifest's profile, with its profile's row. A start that is refused there or before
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
bootstrap under the selected placement's writer guard: no HTTP, recovery, sweeper, model call
or async indexing. It builds no embedding service and asks none, whichever kind of identity the block has: it
brings the index's tables up to date without a profile and neither reads nor writes the ledger of manifests; the
profile's row is `serve`'s to create, after it adopted. It does not import SQLite or authorize subsequent activation.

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

### Upgrading a PostgreSQL store

A start of this build converts a populated index in the shared library's tables. `shared/retrieval-postgres/README.md`
("Direct entry upgrade") says what the conversion does and what it refuses. It is registered: nothing enables or skips
it, and it does not make this service read the new entries index (the semantic leg stays exact, above).

**Establish before the day, on an isolated copy of the real store.** None of this is known for the deployment.

1. *The role's `TEMPORARY` privilege.* As the service's login, on this database, run
   `SELECT has_database_privilege(current_user,current_database(),'TEMPORARY')`. If it is false, the administrator
   grants `TEMPORARY` on this database to this role. The provider in this repository (`nix/postgres/provider.py`) grants
   `CONNECT, TEMPORARY` to the role it creates, but whether the deployed role holds it has not been read. Both `serve`
   and `migrate` check it, at stage `start`, **after** the service step and the conversion have committed (below), so a
   start is not a safe way to find out.
2. *The inventory.* The physical chunks (`SELECT count(*) FROM pony_retrieval_chunks`), their dimensions, the indexes
   on that table that use `hnsw` (only `pony_retrieval_hnsw_d<dimension>` graphs are retired; any other refuses the
   start) and the lexical rows still to rebuild.
3. *The times.* With the real role, the pool's limits (by default statement 30 s, lock 5 s, idle in transaction 30 s,
   socket 40 s), the real payload root and the real start unit, time `check-config`, `migrate` to its exit and `serve`
   to `MANURE_READY`, separately. The migrate unit ends a start after 180 s under Home Manager and under NixOS
   (`TimeoutStartSec`; `nix/hm/agentic-services-server.nix`, `nix/nixos/manure.nix`), and the lexical rebuild is inside
   it. The only completed conversions are the library's, at 43,844 chunks (the number of published chunks Manure's
   index held on the day of the page measurements above) 14.140 s with no old graph and 10.061 s with one retired, plants of 768
   dimensions (the recorded model has 256), without lexical backlog, under a role with the ordinary deadlines
   (`shared/retrieval-postgres/README.md`, "Offline conversion of populated Direct stores"). They are not this
   service's start. **No stop-to-ready time of this service is established.** Do not schedule the upgrade unless the
   owner accepts the rehearsed stop with margin. Raising the unit's limit for one upgrade is the owner's decision; no
   database limit is lengthened.

**Where a start commits.** In stage `schema`, `serve` and `migrate` run separate transactions, in this order: the
service's own ledger step `direct-ann-compat`, which changes no data; the library's migrations, the conversion among
them; the lexical rebuild, in batches. Only then does the unit of the root binding run: for `serve`, the record of the
embedding decision and the adoption of the root's binding; for both, the opening of the index, where the privilege is
checked. So the service step can be committed while the conversion has not (a limit or a lock timeout in the second
transaction), and the conversion can be committed while the start fails at the privilege. In both cases an earlier
build refuses the store from then on. `migrate` never adopts a root; the unit that fails rolls back its own adoption.

**The order.**

1. Stop `serve` and every other process that uses this database or this payload root: a second Manure, a stand-by,
   jobs, the units of `migrate-store`, index builders. Keep the units from restarting by themselves. A process that holds
   the root's claim makes a second start refuse (`root-locked`).
2. Take a consistent backup of the database and of the payload root (with `"files": "store"` the payload is in the
   database; see "Storage selection" and [Store cut-over](../README.md#store-cut-over) for what else a backup holds),
   and have the database restored once, as the rehearsal.
3. Install the new build with the same configuration, `data_dir`, root binding mode and root authority. Start only it:
   the migrate unit (`check-config`, then `migrate`), then `serve`.
4. Wait for `MANURE_READY` on standard output. It follows migration, reconciliation, projection and bind. A successful
   exit of `migrate` is not readiness.
5. Search by words and by meaning. Both answer exactly; the new build reads no entries index.

**If a start fails**, keep `serve` stopped and read its line, `manure failure stage=… code=…`, and the unit status. A
start that a unit's limit ended is a failure of the unit, not a `config` error of the library.

- `stage=start code=config` with the message "Grant TEMPORARY on the database to the service role.": the service step
  and the conversion have committed, and the unit that failed has rolled back. Grant the privilege and start the new
  build again, with the same configuration and root.
- `stage=schema code=config` with the message `config`: the conversion refused a graph, the lexical constraint or a
  profile's policy. `code=jdbc-23514`: a chunk does not match its generation and profile, or a link failed its byte
  check. The conversion committed nothing, and the service step is already committed. Do not start the earlier build,
  and do not drop the object a refusal names. The owner decides.
- `stage=schema code=jdbc-57014` (a statement over its limit) or `code=jdbc-55P03` (a lock wait over its limit): the
  conversion committed nothing, and the service step is already committed. A lock wait can clear once the blocker is
  found; then start the new build again, which runs the conversion from the beginning. A statement that ran past its
  limit with no blocker will run past it again: repeating the start is not a remedy, no limit is lengthened, the
  earlier build refuses the store and the new one cannot finish. The owner decides.
  A crash of PostgreSQL during the start prints the same `code=jdbc-57014`; PostgreSQL's log tells the two apart.
- A connection lost at the COMMIT of the conversion, a start ended by the unit's limit, or a crash of PostgreSQL: the
  outcome is unknown until you look at both ledgers. The conversion is committed if `SELECT
  to_regclass('pony_retrieval_direct_ann_fence')` is not NULL. The service step is committed if `SELECT version,name
  FROM ponygirls_runtime_migrations WHERE namespace='manure' ORDER BY version` ends with `direct-ann-compat`. The
  service step can be committed without the conversion, never the reverse. Then start the new build again: it finds
  the conversion done or runs it from the beginning. Seen on 15 December 2026, in a test VM with an emulated CPU (so
  slower than a real host), on 3,000 chunks of 768 dimensions, upgrading from the build deployed that day (revision
  `74a2d5a33`, library ledger at step 5). One start commits the service steps `store-payloads`,
  `store-payload-orphan-scan` and `direct-ann-compat` together, then runs library steps 6 to 13 in one transaction:
  - The unit's limit (11 or 13 s in the test; 180 s in production) ends the unit with SIGTERM. The server finished the
    transaction, committed and exited with status 143. The unit was `failed` with result `timeout`, the server printed
    no failure line and no port opened, but the store was converted: the ledgers show it.
  - If the server outlives the unit's stop time (90 s; 2 s in the test), SIGKILL ends it. The conversion's backend went
    on for up to about 3 s and rolled back. The service steps stayed committed and the library was as before. The new
    build then completed.
  - A killed postmaster: the server exited with status 1 within 0.3 s, `stage=schema code=jdbc-57014
    error=JdbcFailure message="database-unavailable"`, and no port opened. PostgreSQL restarted, its redo took under
    1 s, the service steps were committed and the library was as before, and the new build then completed.
  In all three cases the new build finished the upgrade, and the earlier build could not start (next item).
- `stage=schema code=migration-history-mismatch` is the earlier build refusing the store, as it should. Never start it
  against a store whose service step is committed, never delete a ledger row, never drop a foreign index. The deployed
  build (`74a2d5a33`) started on such a store, converted or not, ends at once with `manure failure stage=schema
  code=migration-history-mismatch error=RuntimeFailure message="migration-history-mismatch"`; under the Home Manager
  unit, which restarts on failure, it tries again every 5 s and never opens its port. It changed nothing in the
  database. After an interrupted start the only way forward is the new build, which finished every time; the other way
  is the restore of the backup, with the writes made since reconciled by hand.

**Provisioning and activation are separate, and neither is part of this upgrade.** The conversion builds no entries
index. An absent index does not stop a search on this release. Only on the owner's word, for each dimension in use:
build the index concurrently, outside a transaction, analyze it, check `Ready` from the application's path and read an
executed broad plan and its answers on an isolated copy (`shared/retrieval-postgres/README.md`, "Operating the
Manifest vector index"). Choosing `Adaptive` then is a change of `PostgresSearch.retrieval` and a new build. Do not
rebuild on `Pending`, do not drop a `Foreign` object, and do not drop a dimension's index because one namespace stopped
using it.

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
    (`Limits.within(UnitBound)`, `config`).
  - *The store's own failures* are four classes (`ponygirls.storage.StorageFailure`): after `unit-too-long`,
    `unit-too-large` and `conflict-with-writer` nothing of the unit exists; anything else leaves the outcome
    unknown. No caller makes a failed unit again in place: the routes answer `503` with `Retry-After`, a pass of the
    sweeper ends, a start ends with the stage and the class's code. One exception: recovery passes by an upload whose
    repair the store ends as `unit-too-long`, and the start says how many it left
    (`manure warning stage=reconcile left=N code=unit-too-long`). PostgreSQL raises none of the classes.
  - *What a client is answered when the store fails* (owner decisions Q354, Q355, Q373 and Q378). Every route answers
    a failure of the store `503 unavailable` with `Retry-After: 5`, whichever unit of the request failed. On the
    account plane (`/api/account/v1…`) that is one rule with no condition, `Http.planeAnswer`: every `503` the plane
    answers carries the account protocol's `Retry-After` (`ImperativeAccountApi.UnavailableRetryAfterSeconds`),
    whatever raised it: a unit that the store or its admission refused, the request's time, a credential file that
    cannot be read, a refusal of the account rules, a defect. The routes' `5` and the protocol's are two values that
    are equal. A finish that finds its artifact `publishing` recovers it and answers by what became of the recovery
    (`Artifacts.finish`, one predicate, `handedOn`): `state-conflict` when it succeeded (the conflict is real: this
    finish completed another publication's work) and when it failed with a file error or a refusal that is neither
    the store's nor its admission's; what the recovery failed with, `503` with `Retry-After` at the route, when the
    recovery could not be made now. That is a failure of the store, for which the service has one word,
    `LaterParts.ofStore` (the four classes and the failure type the wiring names for its store,
    `StorageWiring.laterParts`; on PostgreSQL `JdbcFailure`), or a refusal of the store's admission (`RuntimeFailure`
    `admission-full`, `admission-timeout`, `runtime-closed`). After such a `503` the artifact is `publishing` when
    the store refused the recovery's unit, and may be `ready` when the unit committed and its answer was lost (owner
    decision Q378): the client cannot tell and makes the finish again, which answers the ready artifact or recovers
    it. Nothing is retried or undone in place. (A recovery that takes the artifact back to `uploading` leaves it
    `uploading` behind a lost answer likewise.)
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
- `SearchEmbedding` (`Search.scala`) holds the embedding service of the server. `Startup[F]` calls
  `SearchAdoption[F].decide()`, which reads the ledger, asks the service, decides (`Adoption.decide`) and tells the store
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
  snapshot a hit is delivered with (`pinned`), each over a `SearchTxn`.
- `SearchService[F]` (`SearchService.scala`) runs the two units of a query and obtains the vector between them;
  `SearchClaims[F]` runs the shared indexing worker only with a configured client. `SearchModule.scala` wires
  these and `SearchAdoption[F]` over the selected store and embedding service. `Search` and `SearchWorker` are
  the Cats-facing adapters of the routes and the background supervisor.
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

**A file's answer** (owner decisions Q355, Q379, Q383). Every route that answers the bytes of an artifact's file
goes through `Http.serveFile`: the management download, and under the artifact's own origin the file's path, `/__manure/raw/…`,
`/__manure/files/…/content` and `/__manure/view/…` with a `Range`. It takes two units of work, as it did: the one
that authorises the artifact (`contentInfo`, or `downloadable` for a management credential) and the one that opens
the file (`Artifacts.openContent`, which authorises again and holds the gate's reading side until the file is open).
The head is made when the second has ended. So an artifact that was deleted between the two is `404 not-found`, a
failure of the store in the second is `503` with `Retry-After`, and no head is sent of whose `Content-Length`
nothing arrives; a file that was opened is sent whole, also when its artifact is deleted meanwhile. An authorisation
that the artifact gave the first unit and gives no more (it was made internal, or its external password was rotated,
between the two) is the open's refusal like any other, `401` `grant-required` or `password-required` (Q379): the
unlock page's policy (`Http.content`) and the exchange of a session for a grant (`Http.contentNavigation`) belong to
the request's first unit and to nothing after it (Q383: "a refusal of any unit after the first is the route's
failure answer"), so after a refusal of the open, or of the second authorisation of a request that offers a
password beside its grant, nothing is asked for, no grant is written and no further unit is taken. A path the
manifest lacks and a range that cannot be served (`416`) are answered before the open, and no file route answers a
`HEAD`.
The dashboard's, the unlock shell's and the viewer's own assets are read whole before their answer and are
no file of an artifact.

An answer is a value that a server may drop without running its body, so the open file is never handed to it:
`HeldContent` gives each open an owner, a fiber that holds the file inside its `Resource.use` until the body ends
(read to its end, failed, cut by `interruptAfter(request_timeout_s)`, left by a client that went away: the body
tells the owner and waits for the close), until nobody began to read the body within `request_timeout_s` of the
open, until the answer was not made after all, or until the service ends (`Http.end`, which `Main.buildResources`
runs first of all it releases: after the server stopped, and before the pool and the payload root, which refuses to
close while a file of it is open). Whether the body began or may not begin any more is one decision: a body that
began keeps the file to its end, and a body that comes after the owner gave up fails `unavailable` without a read.
While a body is sent the request holds the open file and its owner, and neither a unit of work nor a side of the
gate.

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

On ClickHouse (`manure.storage.clickhouse` in `src/main`), the adapter supplies metadata, search and the
root ports on the shared storage engine (`shared/clickhouse-runtime`). `ClickHouseRootBinding` and `ClickHouseRootMigration` keep
the binding, the receipt of a
root-identity migration and the record of an offline import as three rows of the engine's `control` table
(`manure.root`), beside the layout's row and the number the store has for itself (`manure.layout`, `manure.store`);
`ManureKinds` names the store’s own kinds. `ManureRows` is the codec of the root and layout rows, read
strictly: by their bodies, and by their typed columns, of which a row holds nothing in those its kind does not use.
Every unit of work of the two ports is one unit of the engine, whose reads are one statement at one state; the two
ports send no statement of the storage's own. Every operation of the two ports first asks the engine which of its
two tables are there
(`engine.laidOut`). A database without the log, `control` (neither table, or `incarnation` alone, which a first start
leaves that failed between the two), was never laid out: it is observed empty, is `migration-required` to the
commands' views, and gets no table from either. An `incarnation` that stands alone and is not the engine's is another
thing: the engine's question refuses it as the engine refuses a table of another layout (`store-layout`), so every
operation fails so, before a refused `migrate` and after it, and nothing is made beside it. `migrate` makes the
engine's tables and writes the layout and the store's number in one unit, once; a store that is laid out and has lost
its number is refused and given no other. `initialize` runs the start's work inside the root lease, validates the root
again when the work has returned, and always writes one row, the mark of the start: its unit takes the next slot of
the log, so that a block which an earlier process had sent and the server had not yet taken cannot land after it, or
landed first and fails the start `conflict-with-writer` (the design's 3.5; PostgreSQL has no such window). An
exclusive unit of the commands that wrote is held to the head it read by the slot of its block; one that wrote nothing
ends with a second read of the binding's row and the receipt's, and fails `conflict-with-writer` where either changed
between its first read and that one. The Scaladoc of the two classes says what keeps each sentence of the ports and
where the store cannot equal PostgreSQL.

**The storage of a process that serves** (`ClickHouseStorage`) composes the start-up port, `Metadata` and
`SearchStore` on one engine and under one payload-root lease.

- **Metadata and catalogue.** Artifact headers, manifests, recoverable passwords, receipts, grants, values and
  edit history are separate rows. A catalogue page reads the current listing rows in batches, applies
  `CataloguePolicy` and sorts the eligible entries in the process, and hydrates only the page and its lookahead.
  Work is not bounded by the requested page size: the scan grows with the store and with retained row versions.
- **Search.** Each artifact write makes its projection and version snapshot durable in the same unit. The
  retrieval adapter reads the query’s source scope, scans its matching chunks or exact vectors, and bounds the
  candidate window per leg; a small hit limit does not bound the scan. The result uses each confirmed hit’s
  version snapshot. The indexing worker’s units are fenced too; a poll takes a writer slot even if no job is due.
- **Bounds.** Production’s engine bounds one write block at 1,048,448 rows and just under 256 MiB, and bounds
  reads and commits by the unit’s deadline (60 s from its opening read). It does not preempt the synchronous
  callback. Receipt keys use a digest of the path, retaining the exact path in the body and sorting offsets within
  each path. For a 32-byte artifact ID, a receipt tombstone accounts for at most 651 bytes, so 400,000 tombstones
  cost at most 260,400,000 bytes, below the block bound. Session-owner and grant-credential lookups also use
  bounded digest keys and compare the stored identifiers exactly. Unbounded grant revocations and snapshot
  deletions take parts of at most 1,000 per kind of work; the artifact is removed in the final unit. The engine
  can still refuse a unit that exceeds its bounds.
- **The start** (`ClickHouseStartup`, the storage's `binding`) is `RootBindingStore` over `ClickHouseRootBinding`,
  with what the other parts of the store need of a start. `migrate` lays the store out and then makes the staged
  tables used by the lexical index. The pre-opening ledger read checks the observed receipt and validates the
  root lease because it can still write the retrieval layout. `initialize` runs the same unit of the binding,
  with three additions after the start's work returns, inside the same entry of the root lease: the receipt's row is read and is the
  one this port observed, or the unit fails `root-binding-changed`; the layout of the account kinds is recorded, or
  found recorded; and the index layout, its lexical rule binding and any adoption of an embedding manifest are
  prepared. An earlier index is refused as `store-layout-unknown`, not converted. The root is validated
  after them. The binding, index and account changes, and the mark of the start are one block. The index is usable
  only once that block succeeds. With a profiled opening, `initialize` prepares the dimension’s vector staging
  table before the binding unit, repeatably and outside any unit. The engine cannot commit schema DDL with the
  binding rows. A refused start may keep an empty table it prepared for the profile: it holds no row, is no part
  of what the ports show, and the next start reuses it. Metadata and search operations never create tables.
  The unit holds its caller (below). When it has committed, the storage has what the start accepted: the receipt's row, and the binding's row where the start's work asked for the
  binding, by `adopt` or by `stored`; a start in a mode that enforces no binding asks for none and has none compared.
  `ClickHouseRootBinding` by itself stays the port over the root's rows alone: it prepares neither the accounts nor
  the index, and its unit lets a cancelled caller go.
- **A unit of work** (`ClickHouseUnits`): `transaction` is the engine's `writeHolding` and `read` its `read`. The
  work runs once, inside the root lease; the root is validated when the work begins and, in a unit that may write,
  once more when the work has returned, before the unit's block is sent. Every unit is submitted to the engine alone.
  What a unit read and wrote of the store's own rows is kept for the unit and no longer (`UnitRows`): a row is asked
  of the store once, whether a key or a range returned it, several keys and ranges are one statement, and a write of
  the unit replaces what the unit read. A range itself is a statement each time it is asked.
- **A unit that runs holds its caller**, as a transaction of PostgreSQL cannot be left once it runs. A caller that is
  cancelled while its unit waits in the engine's queue withdraws it, and the unit never runs. One that is cancelled
  once its unit runs is let go when the unit has been answered and not before: so the gate that the caller holds for
  an artifact operation is not given back while the unit's work and its file work go on, and a file that the work
  opened is still its caller's to close.
- **The fence** (`RootFence`; owner decision Q301). Every unit that may write reads the two rows of `manure.root`
  that say which payload root the store belongs to, the binding's and the receipt's, at its own head, and where they
  are not what the start accepted it fails `root-binding-changed` (`StoreRefusal`) and writes nothing. The two rows
  ride with the unit's first read of the store's rows, in its one statement; before any other first use (a write, a
  range, a statement of the storage's own, the accounts) they are a statement of their own; and a unit whose work
  returned without a use is judged then, before its block and its answer. A unit that only reads is not fenced: a
  root-identity migration changes the form of the binding and never the root it names. A storage whose start has
  not ended its unit of the binding has accepted nothing and runs no unit that may write. `ClickHouseStorage.fenced`
  ends once a unit was refused; the serving process ends on it.
- **The accounts** of a unit (`accounts` of the unit's view) are Manure's one implementation of its account port
  (`StoreAuthTxn`, `StoreAuthReads`) over the account library's storage of the unit's view
  (`shared/service-auth-clickhouse`: `ClickHouseAccounts.writing`, `reading`), under the standard rules, as on
  PostgreSQL: the account rows are read and written at the unit's head and are in the unit's one block with its other
  rows. To ask a unit that may write for its accounts is a use of the unit: the fence is judged first. A unit whose
  bring-up of the accounts was refused (account kinds that another layout wrote) commits nothing, also where its work
  kept the refusal to itself. The account rows are not kept for the unit as the store's own are: each judgement of a
  credential reads them again. The creators'
  part of the identity history of the imperative accounts is `CreatorCheck`: one statement with `LIMIT 1` over
  `manure.listed` at the unit's snapshot, by the place of the creator in that kind's `a1` (the design's 3.2); the
  storage of the artifacts writes those rows, and none exists before.
- **What a unit costs**, in statements of the engine (`ClickHouseUnitsSuite` pins them; `ClickHouseUnitMeasurements`
  prints them with their times): a unit that may write and uses nothing, 2 (its opening read, and the fence's two
  rows when its work has returned); one that reads rows by their keys, 2 (the fence's rows ride); one that writes,
  4 (the opening read, the fence's rows, the block, its read-back); a unit that only reads a row, 2. The creator
  check is 2 more: the statement, and the floor's statement that the engine sends after a statement of an adapter's
  own. The first unit of a process that may write pays the writer's registration once. A credential judged through
  the accounts is 3 or 4 statements more, and in a unit that may write it is the unit's first use where the body
  judges its credential first, as the service's bodies do: the fence's two rows are then a statement of their own.
  A body that asks again whether the caller it judged is still live (`Auth.live`, as a query does for each hit)
  sends 2 statements for a configured token, 4 for a browser session and 5 for an issued token, each time.
- **Where a unit cannot equal PostgreSQL's**: its bound is on its reads and on its commit, not on its work. A read is
  admitted for the engine's 60 s from the unit's opening read, and a unit that has written commits only where its
  work, the file work in it included, returned within them: later it fails `unit-too-long`, with nothing of it
  existing. A unit that wrote nothing is failed by no age: where its reads were made in time it is answered however
  late its work returns (the cleaner's pass, whose file work follows its reads), and it holds the queue until then.
  A unit changes one block of rows
  at the most; its work holds the engine's one queue of writers, where a unit of PostgreSQL waits at the advisory
  lock; a unit that only reads sees one state in all its calls and, with the shared lease, runs beside the units
  that write; and the root is validated twice. `ClickHouseUnits`' Scaladoc says what keeps each sentence of the port.

What an operator and the later slices go by:

- **Stop every server of the store before a root command** (owner decision Q301). ClickHouse shows a service's user no
  connected client, so `plan-root-identity` and `migrate-root-identity` cannot refuse `migration-active-clients` on
  this store: a server that still runs on it is not seen. What takes the sample's place is the fence: once a receipt
  exists, a server whose start observed the store without it fails its next unit that may write
  (`root-binding-changed`) and ends. The fence stops writes to the store, not file work that is already under way,
  so the operator must still stop the server before running the commands.
- **The receipt has no guard of the store's own** (owner decision Q303). On PostgreSQL a trigger refuses every change
  of the receipt but `pending` to `applied`, and a missing or altered trigger refuses the commands. On ClickHouse the
  receipt is kept by the rules of the storage, which writes its key twice at the most and has no other write of it,
  and by the privileges of the service's user, which may not update a row in place. Every unit judges the row against
  the plan it holds (`migration-receipt-invalid`); a row replaced by another well-formed one is not noticed.
- **A store that is partly there is an operator's to repair.** A database that holds the engine's log, `control`, and
  not its table `incarnation` is refused by every operation of the two ports, `migrate` included
  (`store-partly-there`), and nothing is made: the log may hold a binding and a receipt, so no call says that the
  store is empty and none completes the tables over rows it has not judged. No statement of the engine leaves a
  database so, and the server refuses to drop `incarnation` from under `control` unless the statement switches that
  check off (`check_table_dependencies = 0`); such a drop, or a restore of `control` alone, leaves it. An operator
  repairs such a store; no call of the service does.
- **A unit's bound covers a start's work.** `initialize` commits within the engine's bound from its opening read (60 s
  in production): a start whose validation of the payload root takes longer fails `unit-too-long` and has written
  nothing, where PostgreSQL bounds such a pause by the role's idle-in-transaction timeout.
- **The store's own failures** are the engine's (`ponygirls.storage.StorageFailure` of the four classes,
  `ClickHouseFailure`) and `StoreRefusal`, with which the storage refuses where the ports say "the store's own
  failure" and PostgreSQL fails a statement or its ledger refuses: a store that `migrate` has not laid out, another
  layout (and a search index that a start's one unit cannot lay out), a second receipt, a plan too large for a
  receipt, a `finish` without a receipt, a store without its number, a store that is partly there, and the fence's
  `root-binding-changed`. It is never a `DomainError`; where a port names a refusal by a code, that code is
  raised (`root-binding-invalid`, `migration-receipt-invalid`, `migration-required`, `migration-plan-stale`). A
  refusal of the engine's admission is none of these: it is the shared runtime's `RuntimeFailure` with its code
  (`admission-full`, `admission-timeout`, `runtime-closed`), as on PostgreSQL, which the storage hands on untranslated
  because the service's callers know a refused admission by that type and those codes. The wiring that selects the
  store (slice S2-M4) says which of them are "the store's own" for a start's line.

The members of `Metadata` beyond the accounts (an artifact's rows: S2-M2b; grants, removals in parts, values and
edits, and the contracts on the leg: S2-M2c), the search, the wiring's choice and the migration between the stores
are the later slices' (`docs/drafts/20261202-0009-manure-clickhouse-design.md`, section 9).

In memory, for tests only (`src/test`): `MemoryStore` is the data of one deployment and
`MemoryMetadata(store, root, config)` implements `Metadata` and `SearchStore` over it, projecting into
`MemoryRetrieval` in the same serialized step, with the store's `MemoryManifestLedger` as the ledger of manifests; `MemoryRootBinding` and `MemoryRootMigration` implement the two root
ports over the same store, which also knows its clients. Their Scaladoc lists where they cannot equal PostgreSQL: one
unit of work at a time, matching by whole words and its scores, a schema that is one
flag, every client visible. The accounts are not written by hand: the store holds the account library's in-memory
rows (`MemoryAccountRows`, which refuse what the shared tables refuse) and gives each unit `StoreAuthTxn` over them,
the implementation PostgreSQL has. Where the ports leave a store a choice, a case tells the store what to do
(`MemoryChoices`): to answer only the ids that may be due, or to remove a few grants or snapshots a call.

Suites that state behaviour of the service run on both stores, each an abstract `…Contract(leg: StoreLeg)` with a
memory and a PostgreSQL suite. A leg (`StoreLeg.scala`) is what a contract needs of its store: the fixture of a
backend (`resource`), a deployment, whether the store is the in-memory one (`memory`: the cases that tell that store
what to do where the ports leave a choice run on those legs alone), what it offers beyond a deployment's store and
the two root ports (`offers`, of `LegOffer`: the fixture of a backend, a start of the service, a store that shows its
connected clients) and a name. `MemoryLeg` and `PostgresLeg` are the two that offer everything; a further store's leg
is an object of the trait in a file of its own, with its suites beside it, and no contract's file is edited for it,
with one exception: a case that needs what a leg does not offer is registered by what it needs, on the line that
registers it (three cases of `RootBindingContract`). The contracts: `ArtifactsContract`, `AccountsContract`, `CatalogueContract`, `SearchContract`,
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
the gate's two kinds, the wiring's choice and the thread that closes a shared lease. `HeldContentSuite` holds the
owner of the files that answers hold open: the claim between a body's first pull and the time after which nobody is
expected to begin, in both orders and together, and each way a content is closed; its content is a probe and its
time an effect the case completes. Two of its cases are about the order of two fibers' steps, which no effect of a
case can make (the end of the service at the step after the owner told its content to the request, and a second end
beside a first): they run on a runtime of the suite on which one thread takes one step of one fiber at a time, and
the fiber it saw first goes first (`Stepwise`).
The fixture closes the payload root at the end of every case, and the root
refuses to close while a file of it is open (`OpenFileHandles`): a case that takes a file's answer reads its body
or ends the service's answers. `BackendFixture.deployment` starts the service through `Main.resources` on
PostgreSQL and through the same root claims and `Main.startup` over one `MemoryStore` in memory; its
`DeploymentStore` also arranges what another node, an offline import or an administrator left in the store, with SQL
on PostgreSQL and a change of the `MemoryStore` in memory. Search cases assert which artifacts are found, with what
pinned metadata and counts, never a lexical score or the order of equal scores. PostgreSQL only, each with its reason
in its Scaladoc: the statement, commit and lock cases of `AccountHttpPostgresSuite`, the legacy-attribution case of
`IndexingPreferenceSearchPostgresSuite`, the receipt-trigger cases of `RootMigrationPostgresSuite`, the ledger and
earlier-schema cases of `RuntimePostgresSuite`, `PostgresAdmissionSuite`, `AcquisitionFailureSuite`,
`PoolWiringSuite`, `WideAudienceAuditSuite`, `LegacyFreeCheckSuite` and `WiringDiagnosticSuite`. A PostgreSQL leg
needs the owned clusters of `manure/scripts/test-backend.sh` and fails without them; none skips.

`PayloadsContract` exercises the byte port directly, without a metadata store. The `FilesystemPayloadsSuite`
leg uses an owned temporary root. Persistent legs also reopen their payload adapter on the same backing store to
check staging and publication before the ready mark. The file-system capability adds cases for physical staging
records, confinement, missing or altered live files and reopening at the POSIX publication fault points; the latter
are process interruption checks, not a simulation of power loss.

The ClickHouse leg (`ClickHouseLeg`, with suites in `storage/clickhouse/ClickHouseLegs.scala`) uses one database
per case on the runner’s owned ClickHouse server. `RootMigrationContract` exercises the post-receipt write fence
rather than client sampling; ClickHouse does not provide that sample to the service role. The sampling case in
`RootBindingContract` is not registered.
`ClickHouseRootPortsSuite` (`src/test/scala/manure/storage/clickhouse`) holds what only this
store has: a database that was never laid out, or not to its end, or that holds one of the engine's two tables;
another layout; the store's number, and a store that lost it; rows the storage did not write, by their bodies and by
their typed columns; two engines at one head; an exclusive unit that writes nothing beside another engine's commit;
the mark of a start against a block that an earlier engine left on its way, held inside the server by the engine's
fault proxy; the unit's bound around a start's work, on a clock the case moves (the engine's `ManualPace`), with
production's bound in a test of its own; a refusal of the engine's admission; the root replaced under a unit. No case
is decided by real time and none sleeps. `ClickHouseRootMeasurements` beside it is no suite: run by hand, it prints
the statements and the time of each unit. Three suites hold the storage of a process that serves, each case on a
database and a payload root of its own: `ClickHouseUnitsSuite` the unit of work (the fence at every unit that may
write and at each kind of first use, the lease of both kinds around the work, the root replaced inside a unit, a
caller cancelled after its unit opened a file, what a unit keeps of its rows with the statements counted, the
unit's bound on a clock the case moves, a refusal of the engine's queue), `ClickHouseStartupSuite` the start-up port
(what `migrate` and `initialize` prepare, the fence by what each kind of start accepted, the root replaced while
the unit prepares, the lease held at each statement of the preparations, a start cancelled inside its unit, an index
it cannot lay out) and `ClickHouseUnitAccountsSuite`
the accounts in the unit and the creator check. In these no case is decided by real
time: a wait for the other side of a case has a guard of 20 s, as the engine's suites' waits have, which fails a
case whose other side never comes. `ClickHouseUnitMeasurements` is no suite either: it prints the statements and the
time of a start and of each kind of unit.
The suites whose names hold `ClickHouse` are no suites of `Test` and of no group of the PostgreSQL
lane: they run in the configuration `ClickHouseSuites`, by `manure/scripts/test-clickhouse.sh` (in the pinned shell,
or with `--docker`), which owns a ClickHouse server for the run (`nix/tests/with-owned-clickhouse.py`); the check
`manure-clickhouse-jvm`, a member of `verify-manure`, is that lane in the sandbox, and `manure/scripts/test.sh
clickhouse` its part of the inner loop. Without the runner's server a case fails; none skips.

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

### MongoDB storage

`manure.storage.mongodb.MongoStorage` exposes metadata, search and startup over one `MongoStore` database and a
root lease; `MongoRootMigration` is the companion for filesystem root-identity commands. It stores artifact metadata,
receipts, grants, recoverable external passwords, values and edits, per-version search snapshots, and the root
binding and migration receipt. File bytes still belong to `Payloads`. Model measurements are not stored here.

Every read uses a MongoDB snapshot. A writer runs once: the artifact, its index projection, and any account changes
commit together, or none do. Collections and indexes are prepared outside transactions; the root binding, account
and retrieval layout markers, and manifest adoption commit together in startup's binding unit. A stale serving
process's next writing unit refuses `root-binding-changed` when a migration has changed the binding or receipt;
the serving process ends on `MongoStorage.fenced`. The migration adapter does not sample connected clients. Stop
all servers before a root-identity command; the database fence does not fence filesystem work already in progress.
Migration plans identify the MongoDB address and replica set without copying driver options.

The runtime requires a replica set. Its production limits include a 45-second unit, 25,000 documents and 100,000
index entries per unit, and a 16 MiB BSON document limit. `check-config` and `serve` reject an upload configuration
that can require more than 20,904 receipts per artifact (`mongo-upload-capacity`), leaving 4,096 document slots for
publication work. The shared retrieval adapter also bounds the bytes it writes in one unit. MongoDB and ClickHouse
limit the number of receipts actually stored. An upload resumed with a different chunk size may be refused part-way:
a chunk that would exceed the limit writes nothing and returns `restart-upload-required`. Finish and recovery use the
same refusal for older uploads already beyond the limit. Delete the artifact and start again with the current settings.
MongoDB checks the combined deletion budget for documents and index entries, not just the receipts. When the
combined removal will not fit, it deletes receipts in separate pages. An interruption can leave the artifact with
fewer or no receipts; repeating the delete removes it. After grant, search and snapshot cleanup, deleting the
rest costs at most 20,259 documents and 40,516 index entries (20,000 edit rows and 256 value rows at two entries
each, plus the artifact, password and editing rows at four entries total), below the production unit's 25,000
and 100,000 limits. The cleaner pages over artifact IDs without reading manifests.
A catalogue page scans metadata without manifests, retains a bounded top page using the shared catalogue policy,
and hydrates only the selected artifacts. Search costs depend on the audience-scoped candidates and their pages of
chunks or vectors, and on the preference documents scanned by the shared retrieval adapter; semantic ranking uses
exact cosine scoring, not an approximate index.

With `files: store`, `MongoPayloads` uses a companion database on the same replica set. Its name is
`manure_payload_` followed by the first 48 hex digits of SHA-256 of the lowercased metadata database name;
reserve that prefix for companion databases. Give the Manure login access to both. The companion has its own
runtime head so a payload commit can become durable inside an open metadata writer without competing for its
head or writer admission. Back up both databases together with the service stopped and restore them as a pair.

The companion's `manure_payload_claims` document `_id: "writer"` is acquired before migrations and recovery.
An independent service using the same namespace is refused (`payload-store-locked`). MongoDB payload verification
and receipt repair therefore run between metadata units under the process gate; the committing metadata writer
revalidates the artifact and, for repair, its receipts. The durable claim survives loss of a database session.
An orderly shutdown releases it after HTTP closes its streams. Process loss before release or an uncertain claim
outcome can leave it in place, with no expiry or automatic takeover. Confirm the former writer is stopped and its
transactions have ended before removing **only** that claim document, then start normally to recover. Do not clear
the claim merely because a server is unreachable.

`manure_payload_versions` holds up to 8 MiB of manifest JSON per version, including the declarations that
supply directories and empty files. `manure_payload_files` holds written file lengths. `manure_payload_pieces`
stores fixed-offset pieces of up to 256 KiB, well below the 16 MiB BSON limit; holes read as zeros.
`manure_payload_heads` selects staged and live versions. Publication commits one head update without copying
bytes. The version row remains until all dependent rows have been probed and removed. An opened download pins
its version in the process: deletion removes the heads immediately, but the sweeper reclaims detached bytes only
after the last handle closes. A crash leaves no persistent pins.

One chunk writes up to 16 candidate pieces for an aligned 4 MiB range (17 for an unaligned range). A second
unit accepts that candidate by committing a checkpoint. Only an accepted candidate overlays the base file.
The singleton `manure_payload_chunk` record contains the attempt ID, version and file keys, first piece and
piece count, resulting length, and flags for acceptance and attaching a new stage. It contains no file bytes.
`write` returns success only after the checkpoint commit is acknowledged by a majority from the journal; an
unknown outcome of either unit fails the call and the same range can be sent again or rewritten. The durable
checkpoint alone selects the whole new range or the unchanged earlier bytes, across cleanup and reopen, and
receipts match only their exact range and digest. An unaccepted candidate is unreadable and cleanup discards
it in a fenced unit, while accepted candidates are folded into the base without changing the bytes read.
Backups include `manure_payload_candidate_pieces` and its checkpoint.

Payload writing units are capped at 16 MiB of BSON by conservative row sizes, besides the runtime limits above.
Folding an accepted candidate reserves its deletion and both images of each replaced base piece. An unaccepted
candidate is removed without fetching its bytes. All payload collections have only `_id` indexes; these keys
do not change on replacement. Each physical deletion unit ends after its first nonempty batch: at most 62 base
pieces, 2,048 file-length rows, or one version row, charging respectively 264 KiB, 8 KiB and 8 MiB + 512 bytes
per row without fetching piece bytes. Detaching a head costs its own unit; truncation removes up to 62
rightmost pieces and clips length in the same unit, then trims the boundary. An unfit row fails rather than
retiring its version. An orphan pass spends at most 16 scan/deletion units plus fixed checkpoint and candidate
work. `manure_payload_orphan_scan` records its key range when it has more work; the service supplies fresh
metadata IDs to the next pass. It never advances past a partially collected version.

**Store placement limits:** a file may be at most 256 MiB (268,435,456 bytes), or `max_file_bytes` if lower.
An artifact may have at most 2,304 manifest entries and must fit 1,024 receipts **across the whole artifact**,
with a lower receipt cap if its configured artifact size and file count permit fewer. Stage counts each nonempty
file's size rounded up to 256 KiB (the smallest chunk), so the total is at most 256 MiB and may be lower for
many partial chunks. Stage refuses an oversized file or topology as `invalid-manifest` before installing it.
For larger files or trees, choose `files: filesystem`; changing an existing deployment's placement is not a transfer.

The metadata writer checks the actual aggregate receipt count before PUT changes payload bytes. This also covers
overlapping ranges when the chunk size changes across a restart. PUT's two receipt reads can use up to 2,048
rows (about 20 MiB of BSON across both reads at maximum path length). The repair writer rereads receipts for
all files and may remove 1,024 receipt documents and 2,048 index entries in one unit, below the 25,000-document
and 100,000-entry limits. The separate 20,904-receipt store limit is not the supported store-placement envelope.

The ready projection includes every manifest path, including empty files and directories. Each path is charged
twice its UTF-8 length, plus 80 bytes per scalar for lowercased BSON words and counts, and 512 bytes for chunk
and page framing. Stage admits at most 16 MiB of these charges, leaving half of the 32 MiB retrieval unit for
other metadata. This is separate from the 8 MiB manifest document limit.

On an owned single-member replica set, three aggregate repair runs covered 2,304 files and 1,024 invalid
receipts across 128 files with 4,096-byte paths. The slowest repair metadata writer took 0.648 s end to end
(including revalidation and all receipt deletions), and the worst whole recovery was 8.658 s
including payload work outside that writer. A 10× margin on the aggregate writer gives 6.48 s against the
45 s unit. A separate dense single-file run measured 0.138 s for the final PUT, 1.231 s reading and dropping
1,023 receipts, 0.879 s for hash and finish, 1.443 s for fetching blocks from the payload port, and 0.414 s for
deletion (worst of three each); even 10× the slower measured repair writer is under 13 s. These measurements
justify the tested envelope, not a throughput guarantee. Request and metadata deadlines still apply.

One full-size file takes 64 to 1,024 chunk writes (each a byte unit, checkpoint, and at most one fold), 64 hash
units of 4 MiB each, and 1,024 HTTP streaming reads of 256 KiB plus open. Length verification pages at 128 files.
Deleting a full 256 MiB artifact needs a head detach, up to 17 base-piece batches, up to two length batches,
and one version deletion, plus any pending fold. Metadata units are separate.

Run `nix develop .#chronicle --command bash manure/scripts/test-mongodb.sh` or the `mongodb` part of `test.sh`.
The runner owns its replica set, each case uses a disposable database, and JUnit rejects failures, skips and empty
runs. The contract legs are under `src/test/scala/manure/storage/mongodb/`. The cases specifically about
sampling connected clients apply to the stores that offer that guard; MongoDB exercises its write fence instead.

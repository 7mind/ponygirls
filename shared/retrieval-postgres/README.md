# Transactional PostgreSQL retrieval

`ponygirls.retrieval.postgres.PostgresRetrieval(namespace,profile: Option[RetrievalProfile])`. The constructors that take a `SemanticScan` name how the semantic leg chooses its candidates: `Adaptive(exactScanChunks)` is the behaviour described under "Worker and queries" (Haystack and Manure name `Exact` instead, as an interim setting: `haystack/server/README.md` and `manure/backend/README.md`, "The semantic leg is the exact scan"); `Exact` always ranks by the exact scan over the chunks in the query's scope, so that no row outside it chooses the path or takes part in an index walk (Blabber, whose hidden rows are other accounts' direct messages). The constructors without it are `Adaptive` with `PostgresCandidatePolicy.exactScanChunks` unless they take `exactScanChunks`.
Each connection-level operation requires a caller-owned **non-autocommit** `Connection`; none commits or opens a transaction. Initialize with `initialize(c)`. The database role needs `TEMPORARY` on its database. `initialize(c)` of a Direct handle, whatever its scan and with or without a profile, refuses without it: `RetrievalError` code `config`, caused by `MissingTemporaryPrivilege`, with the message "Grant TEMPORARY on the database to the service role." A link change creates a temporary table, and the check replaces a later `42501`. It is made when the index is opened, not again while the process runs, and the static `migrate(c)` does not make it. A Manifest handle is not checked. Namespace is bound data, not an SQL identifier. Library migrations and tables are `pony_retrieval_*`; `pony_retrieval_migrations` holds one checksummed row per version (v1 tables, v2 job back-off, v3 indexing-policy attribution, raw parking and claim epoch, v4 the ledger of adopted manifests, v5 the models' readings, v6 the lexical rule and positional postings, v7 scope, v8 staged versions, v9 carried ranges, v10 held publication maintenance, v11 collection backlog, v12 Manifest ANN entries, v13 the Direct entry conversion). `PostgresRetrieval.migrate(c)` applies the migrations, the conversion of a populated Direct store included, without an index and without a profile ("The ledger of adopted manifests" below).
The Manifest ANN migration adds an empty table for distinct stored vectors and a nullable reference from each Manifest piece; it does not build an HNSW index. After locking the Manifest pieces table against writes, it validates a temporary constraint independently of the caller's snapshot and refuses any store with an existing Manifest piece holding a vector, without converting data or recording the migration. Words-only Manifest and Direct data are left intact.

It is the PostgreSQL implementation of the backend-neutral port `ponygirls.retrieval.RetrievalUnit` (`shared/retrieval-core`, where the guarantees, limits and refusals are stated): `on(c): RetrievalUnit` is the index inside the caller's transaction, each call the method of the same name on `c`; `reads(c): RetrievalReads` is the same for a transaction of the caller that only reads, a view without the calls that write. A service's PostgreSQL storage adapter calls either form inside its own transaction; nothing outside such adapters and wiring refers to this package. `units(transactions: RetrievalTransactions): RetrievalStore` is the index for code that runs units of work of its own (`shared/model-http`: the indexing worker): each unit is one transaction of `transactions`, whose `transaction[A](Connection => A): IO[A]` commits when the function returns and rolls back when it throws; its `failureCode` is the code of a `JdbcFailure` or a `RuntimeFailure`, and of a `StorageFailure`'s class. A unit that only reads (`read`) is a transaction of `transactions` like any other, under read committed: each statement reads the state at its own start, so the calls of one such unit can see different states; `search` and both `visible` are one statement each, and `accepted` and `requireCurrent` lock the source and the job they read until the transaction ends, so they wait for a transaction that writes those rows, and it for them. This adapter classifies no failure: a failure of `transactions` leaves the outcome of a unit that writes unknown, as the port states for a failure without a class. The in-memory implementation of the port is `ponygirls.retrieval.MemoryRetrieval`; the suites of this module that state the port's behaviour run on both (below).

Authoritative source writes must call `put(c, SourceProjection(...))` in the **same** transaction; delete uses `remove(c,id)`. `remove` hides the source and keeps its source row, attributes, generations, jobs and accepted vectors. It deletes the source's chunks, which detaches them from their entries (Direct entry upgrade). `purge(c,id)` deletes every row derived from the source in every `pony_retrieval_*` table that holds rows of a source (source, audience, attributes, head and parked chunks, jobs, their accepted vectors, generations and their chunks) and nothing of another source or namespace; it is idempotent. `purgeAll(c,ids)` is `purge` of each id in order: the statements `purge` runs, for each id, after one fence of the namespace for the batch, and no other. `remove` and `purge` delete, in the same transaction, every entry they detached that no Direct chunk and no Manifest piece still references; neither deduplicates search hits or provider calls. `purge` updates the namespace's fence row first, then locks the source row, like every writer: a worker transaction holding that lock commits first and its rows are deleted, and every later call of a claim for the source (`accepted`, `accept`, `renew`, `publish`) is refused as `stale-claim` (`fail` returns `None`). A later `put` of the same id is a new source, under any version. ALL eligibility/archive/audience changes must update that projection transactionally. Audience is live library policy, not cached allowed source IDs: a query is matched by the intersection of the stored audience with its `principals`, inside every candidate leg, count, `pending` and `visible`; app authenticates/revokes principals before queries. Chronicle does not use these ACL rows: its live owner/group SQL is retained.

Raw IDs/versions are reversible encoded keys (base64url, without padding); score and distance ties compare these keys in `C` collation, then the projection ordinal; due jobs use the key order under the database's collation (`C` in the services); raw content/provenance/attribute values use UTF8 bytes, including NUL. The lexical rule treats stored NUL as a separator; NUL in any search text is `invalid` after mode/vector admission. No original text is discarded. Exact `numeric` expiry is compared to caller-bound `query.now` before candidate limits/counts; never timestamptz-rounded. Both are within `EpochSeconds`' bounds (38 digits on each side of the decimal point), checked before any statement: `put`, `search` and both `visible` refuse a value outside as `invalid`, where `numeric` itself would hold far more digits. A source id has at most 8 192 bytes, checked before any statement as well; what PostgreSQL holds of an id within that bound is under "The bound of a source id".

## Direct entry upgrade

The conversion of a populated Direct store is the last step of the library's ledger, and `PostgresRetrieval.migrate(c)` applies it. Haystack, Manure and Blabber therefore run it at their next start on a store that does not hold it yet. It is registered: nothing enables it and a start cannot skip it. It does not activate any search path (see "What a search reads" below).

The conversion keeps every physical publication and its original float32 embedding. Chunks whose `vector_send` bytes are equal, in the same namespace, profile and space, share one entry. Text, signed-zero-insensitive vector equality and normalized half precision are not identities. The step calls no provider, publishes nothing again and builds no approximate index. In one transaction, with the ledger row written last, it:

1. requires READ COMMITTED and takes `ACCESS EXCLUSIVE` on the chunks until commit, so every reader and writer of chunks waits;
2. drops the old per-dimension chunk graphs `pony_retrieval_hnsw_d<dimensions>` of that table's schema. It drops a graph only after it has resolved it by object id under that lock and matched its name, owner, table, method, key expression, predicate, options and the vector extension's objects. The drop is not concurrent and never `CASCADE`. Any other `hnsw` index on the chunks, an object of the reserved name that is not such a graph, or a graph that does not match refuses the start (`RetrievalError`, code `config`). **Do not drop an object the step refuses in order to get past the refusal;**
3. checks the lexical constraint it recognizes, that each stored profile's policy hashes to its binding, and every chunk against its generation, profile and registry descriptor, dimension included. A mismatch refuses: `config` for the constraint and the policy, SQLSTATE `23514` for a chunk;
4. interns one entry for each distinct stored vector, links every chunk and checks every link by binding, digest and wire bytes. Then it makes the link `NOT NULL`, adds a restrictive composite foreign key to the entries, the reverse index `pony_retrieval_direct_ann_refs` and the table `pony_retrieval_direct_ann_fence`.

An already rebuilt store keeps its lexical constraint untouched, including its validation state. A store with outstanding lexical rows has only the recognized lexical check removed while their links are updated, and gets its catalog definition and validation state back under the same lock. The step fills no lexical field: the lexical rebuild still has to finish before readiness ("Lexical layout (v6)").

A failure before commit rolls back the rows, the retired graphs, the lexical constraint and the ledger row together. A bad binding, an unverified byte match, a lock timeout, a cancel or a dropped connection commits nothing. If the outcome of the COMMIT is unknown, reconnect and look under the migration lock: the store is converted if the table `pony_retrieval_direct_ann_fence` exists, and is at its predecessor if it does not. Do not rewind the ledger. What was observed, in the library's tests and on an owned 50,000-chunk plant: a cancel during the link fill, a cancel after the `NOT NULL` work, a cancel after the foreign-key work and a termination after the reverse-index work (each before commit), a cancel during the reverse-index build, a dropped connection, and a lost COMMIT acknowledgement. **Not established:** a cancel inside the `NOT NULL` or foreign-key validation scan; for it only PostgreSQL's transaction atomicity speaks, so rehearse it on a copy where the deployment depends on it. A postmaster crash during the step, and native service starts ended by a unit's limit, were observed on 15 December 2026: see "Interrupted starts of the native services" below.

**Measured history of the first form of the step.** The first form updated every link in one statement. These cells did not complete, and none is a conversion time. On an isolated durable PostgreSQL 18 database with 50,000 768-dimensional physical chunks, about half singletons, that update exceeded the normal 30 s statement deadline both with equal groups of 400 and with groups of 4,000. Both starts ended with SQLSTATE `57014`; the caller rolled back, retaining the precursor ledger, the original chunks and no links or new entries. An explicit cancellation also rolled back cleanly, and after a clean server restart the next start attempted the conversion from the beginning. The service JDBC runtime reports database SQL exceptions as `database-unavailable` with their SQLSTATE. No deadline was extended and the old graph was not dropped in these two cells. At 10,000 rows, 768 dimensions and groups of 400, an isolated start committed in 11.57 s (6.98 s link update; the chunk lock was held for 11.47 s). At 20,000 it rolled back on the same deadline. On fresh 50,000-row controls planted without a chunk graph, the link updates finished in 7.69 s and 7.88 s (groups of 400 and 4,000); byte and coverage validation then exceeded the 30 s statement deadline in both, and they rolled back at 43.13 s and 46.24 s. The registered step links with a keyed statement and retires verified graphs inside the same transaction; its completed timings are under "Offline conversion of populated Direct stores".

**Stop every process of an earlier build before the first start of the new build, and never start an earlier build against a converted store.** The library's ledger does not stop an earlier build: it checks the versions it knows and ignores later rows. Each of Haystack, Manure and Blabber writes a step of its own ledger that an earlier build of that service refuses at its start, no later than the conversion commits (each service's README says how). On 15 December 2026 archived executables were started on converted stores: the build deployed for Haystack and Manure (revision `74a2d5a33`) and Blabber's previous build (`9de0bf607`, not deployed). Each refused to start and changed nothing ("Interrupted starts of the native services" below). An earlier build that got past the refusal would fail a fresh publication, because the link is required; it would recreate the per-dimension chunk graph; and its remove and purge would leave an entry without a reference, which keeps a vector of removed content. A process that already holds a handle of an earlier build when the conversion runs is not stopped by any of this. Stop it first.

The eight-axis diagnostic reproduced a wrong page on the unchanged chunk graph, **not its cause**. With only one chunk in place of its 400 equal chunks, the old graph still missed all eight planted first hits in the control: the tightly spaced ring of distractors can isolate the targets without duplicate crowding. The linked fixture is useful for checking conversion and exact control pages; it is not an approximate-recall acceptance test. A search plant that distinguishes crowding from this geometric failure is separate work.

### What a search reads

Exact mode, an explicit `among`, Direct `rank`, lexical pages and small admitted scopes never depend on an entries index. A handle on `Adaptive(threshold)` counts, in the page's snapshot, the published chunks the query may see, up to threshold plus one. At or below the threshold it ranks by the exact scan. Above it (the broad branch) the semantic leg walks the entries graph of the profile's dimension and expands each entry through the chunks that reference it. The count of an entry's references and the expansion use the same admission: current publication, compatible binding, reader or audience, scope and the consent of every indexed owner. An entry without an admitted reference takes no place. Ties at the crossing distance are cut across entries by encoded source in `C` order and then ordinal, never by entry id. The expanded chunks are ranked again by their own stored vectors. A hybrid page keeps its independent word leg, its candidate-window total, its ranking limit and `pending`.

When the broad branch finds the entries index of the dimension not `Ready`, it refuses, even for an empty page: `RetrievalError` code `config`, caused by `ManifestAnnIndex.NotReady(state)`, with the message "Direct ANN index <name> is <state>; <remedy>". There is no fallback to the old chunk graph or to the exact scan. No other branch refuses for want of the index. Which handle uses which scan is the service's choice: Haystack and Manure construct their index with `Exact` and Blabber must stay on it, so none of the three reads the entries index today. Provisioning the index is not activation ("Operating the Manifest vector index").

Entries remove the crowding of the graph by equal stored vectors. They do not make a page equal to the exact one. Many near chunks of one source can still fill the fetch, distinct stored vectors that normalize to the same half-precision vector can still crowd a finite window, and graph traversal can still end short.

## Admission readback

`admissionAccounts(after, limit)` lists enabled accounts; `admissionMemberships(after, limit)`
lists all stored `(account, group)` edges, including those of disabled accounts. Both are
layout-neutral, require no binding, and issue one statement per page in the caller's
transaction. Pages share a snapshot only if the transaction does (READ COMMITTED uses
one snapshot per statement); otherwise keep admission writers out during an enumeration.

The order is ascending `(sha256(account), account)` for accounts and
`(sha256(account), account, group)` for edges (raw `bytea` comparisons for ties).
Continuation is an exclusive seek even when the previous row was removed. The existing
`(namespace, sha256(account))` indexes seek to the cursor hash, with incremental sorts
for the raw keys within a hash bucket; a bucket with many groups can take more work
than the page size, including on later pages in that bucket. Each statement fetches at
most `limit + 1` candidate rows. Each returned page holds at most 1,024 rows and 1 MiB
of raw key bytes; `next` uses the last delivered row if another follows.

## Staged retrieval versions and carried ranges (v8–v9)

Construct a handle with `PostgresRetrieval.manifest(namespace, profile, candidatesPerLeg, indexing)`.
Migration 8 creates empty `pony_retrieval_mf_*` relations, indexes and views and appends its ledger row.
The foreign key takes a DDL lock on the lexical marker table; no Direct relation is scanned, backfilled or rewritten.
Migration 9 adds indexed temporary parent pins, per-slice digests and carried append replay records. A multi-range
append needs a replay boundary distinct from its individual ranges, and a temporary pin must be discoverable without
searching stage specs. Migration 8 stages (including open attempts), parts, pieces and ranges remain readable in
place; the migration indexes stage headers but changes neither payload nor existing range rows.
Manifest binds layout in the existing lexical marker (a distinct rule-name discriminator), including for an already-open
Direct handle. Both layouts keep the same statements for admission account and group facts; these facts neither bind nor
check a layout. Migration 8 adds no Manifest lookup, join, count or vector index to a Direct read; the read of the entries graph is described under "What a search reads". After initialization, `ManifestNamespace.bind(c,index)` can bind a
profileless Manifest namespace on the caller’s READ COMMITTED startup transaction without creating a source.

A live incarnation and separate anti-replay version identity fence stage attempts. Each whole leaf writes one
part header, one `(logical first, count, origin part, part first=0)` range and one row per piece: ID, body, raw
segments, provenance, positional postings, optional stored vector, and original offered vector bits for exact replay.
Seal independently checks one range (actual content chain, lexical evidence, exact IDs and stored vectors) and adds
one exact ID/ordinal entry per piece. Metadata and pair order are validated on bounded page append; seal checks the
completed root's coverage. There is only one scoring vector: Float32 rounds the binary64 offer to nearest binary32,
ties to even, and Float16 stores exactly widened half components in pgvector. No normalization or score surrogate is
stored. Search uses pgvector exact scan; rank sums products and norms in float8, as the Direct rank SQL does.
Direct's existing decimal-to-vector conversion is unchanged, so midpoint near-ties can differ.

A stage can name a current parent of the same source and incarnation with identical owners, admission owner, rule,
profile and form. Beginning the attempt temporarily pins the parent manifest. A carried append clips the parent's
flat ranges at both endpoints, translates logical and origin offsets independently, and digests actual pieces one
origin slice at a time. It writes child range edges and one replay record, never copies payload. A sealed child no
longer needs its parent's manifest: seal verifies the same actual data and records the child's exact IDs and logical
ordinals, then releases the temporary pin. If the attempt is retired during staging, its drain releases the pin.

`PostgresRetrieval.joint(c, participants)(j => ...)` uses the caller's non-autocommit, **READ COMMITTED** transaction.
Get each participating `RetrievalUnit` from `j.view(index)`. Run the final guarded service/lease update **inside** the
scope and throw if it did not match. Make the scope's exit the transaction's exit: don't catch or run other code between
them. A failed view call dooms the scope; it raises at exit even when the body catches it. The caller rolls back the
transaction, including all index and service rows. Individual Manifest mutations also undo partial changes to their
own savepoint. `on(c)` can prepare or read; install, prepared refresh and purge outside a joint scope refuse `config`.
`units(transactions)` creates a single-index scope. A lost commit response is reconciled with the same incarnation,
token, cursor or install receipt, not a new switch.

Acquire all blocking service authority/source, lease and caller policy guards in the caller's common transaction-wide
order **before** its index calls; the trusted probe only rechecks guarded state (including lease time). Do not acquire
more blocking policy locks or upgrade a shared policy lock during the switch. Any preference-only writer acquiring
several owners uses the same service/key order for its whole transaction. Keep layout administration and DDL outside
serving units, and don't race a Direct and a Manifest bootstrap for one namespace. If a scope includes writes of shared
admission facts, serialize them with the caller's other row work in a common order.

Within the adapter use the shared marker, then the per-source gate and source guard, the current head/attempt and shared
indexing owner guards (the same keys as Direct and the account writer). Manifest tries source, first-binding, owner and
collector advisory guards without waiting, even across scopes with different source, owner or namespace orders. A busy try
refuses `StorageFailure(conflict-with-writer)` and nothing of that unit commits. A Direct link-changing operation (publish, remove, purge, `purgeAll`) first updates its namespace's row of `pony_retrieval_direct_ann_fence`, before any chunk or entry decision. Then Direct takes the marker, the source row, the owner guards and the job in the order it did, and never a Manifest guard. A caller that composes namespaces takes their fences in ascending encoded namespace order. The fence lasts to the end of the transaction: a waiter at READ COMMITTED sees the winner, an obsolete REPEATABLE READ snapshot conflicts (`40001`), and the role's lock timeout ends a wait (`55P03`) before any link change. The caller rolls the unit back; the adapter retries nothing. Serving readers take no writer guards. An export page tries both
the gate and the source guard in shared mode without waiting; it can be refused by collection and read again.

Run one collector step in a unit of its own. Stage retirement and range unlinking try just the exclusive per-source gate.
PostgreSQL can release advisory locks one after another at transaction end, so collection never holds the source guard a
writer would try after waking. In one statement a writer waits for the shared gate, then tries the source guard exclusively;
writers and exports hold compatible gates but do not wait on one another's source guard. A shared waiter cannot be passed
by a successor collector's exclusive try. A role lock timeout or caller deadline ends the wait with the usual failure and
rolls back the writer's unit. A refused writer or export rolls back the locks it newly took; if the transaction already held
a shared gate, that gate survives and can only refuse collection on that source. Collection that meets a writer or export
is still refused without moving the queue or checkpoint.

The collector never waits on an advisory lock, takes no owner or service locks, and shares the compatible lexical marker
(keep layout administration and DDL outside serving units). Its checkpoint row and consumed queue row are collector-only,
with new unique queue entries; detached versions and detached or retired descriptions, pair pages and pairs are unreachable
by writers. Its exclusive gate excludes writes to the retired or detached stage, its description, verified IDs, ranges and
carried receipts, and same-source parent/origin foreign-key references and cascaded pieces, so a writer can hold gates,
guards and rows of other sources and namespaces without blocking collection. A mixed unit that collects and then writes
tries its gate and guard without waiting; if it instead takes a blocking service lock that a waiting writer holds, it is outside
the guarantee and PostgreSQL's deadlock detection and the usual failure mapping apply.

`collectionBacklog` reads the namespace's count and two oldest origin times in one statement, without taking a
collection or writer guard. The count is in the store's own units of work: PostgreSQL queues each detach discovery
phase, which the in-memory reference need not do. V11 adds `origin_at` and `from_purge` to the queue. Fresh entries
use PostgreSQL's `clock_timestamp()`, as the manifest install expiry check does, and only a purge starts with the
purge mark. Requeued and derived entries inherit both values. Entries already queued receive the migration statement's
time, understating their age. The migration marks the three detach phases as purge work because their kind proves
provenance; other legacy kinds can also come from non-purge work, so they do not contribute to `oldestPurge`.
On an owned PostgreSQL 18.7 cluster with 100,000 queued items in one namespace (10% purge-marked) and the
`postgres` role's `work_mem=4MB`, 21 warm JDBC calls took a median of 15.138 ms (12.993–22.730 ms), excluding
transaction setup and commit. The 1-minute host load was 83.48 at both ends of the sample.

A retired parent is queued for range collection only after its last temporary pin is gone. Each unlink deletes an origin
only if no range still names it. Purge detaches by incarnation, and PostgreSQL MVCC preserves already-open snapshots,
including origins unlinked after the snapshot.
Fence out old executables and revoke credentials that bypass the authority protocol before enabling Manifest.

Reads scope the current head/root first (including empty heads); then use its flat ranges and range-local origin offsets
for pieces, with no ancestry. Only compatible, consented vector installs serve ordinary vector search, with `pending=0`.
Publication membership and metadata include WordsOnly/incompatible installs under live consent. `Completed` rank
counts compatible pieces independently of the payload join. `visible(hit)` checks the actual named pin, binding and
content with an exact ID lookup and a logical predecessor seek. Maintenance head seek uses raw unsigned UTF-8 bytes,
and maintenance sampling independently rehashes actual pieces. Values/facets and point source visibility do not expand
pieces. `outstanding` compares exact raw piece fields in the store in batches of at most 1,024 pieces and 8 MiB of
submitted encoded fields with framing; it does not fetch stored bodies or turn a read-capacity refusal into a mismatch.
Revalidate a selection if its snapshot is lost. For the five-version carry test, versions 2 and 5 execute the same
single lexical search statement: the lexical gate and scoped head selection with `pony_retrieval_mf_read_chunks`
(current head → child range → origin pieces). Neither queries a parent stage or its range manifest. Read work
depends on the current corpus and its flat range count, not the number of ancestors.

| Unit | Adapter admission and work bound |
|---|---|
| Header | 256 KiB UTF-8 JSON per stage or description spec; 256 owners per stage (guard count); chunk IDs up to 1,024 raw bytes for the exact ID index. Versions/requests have no source-ID limit; their full values are charged to the header. |
| Whole append | One leaf: at most 1,024 pieces and 8 MiB each of raw and prepared charge. Prepared charge is JDBC value bytes (UTF-8/text, binary arrays, vector text and offered binary64 bits) plus 128 B/piece and framing. One part/range and a stage update besides the piece rows. |
| Carried append | Up to 16,384 logical pieces across at most 128 intersected parent ranges. One predecessor seek and a bounded range scan, then at most one read of the actual raw fields and stored vectors per intersected range, each from an origin admitted at 8 MiB prepared charge (at most 1 GiB of origin charge across the unit, not one buffered page). Writes at most 128 flat range rows, one replay row and one stage update. |
| Seal | One whole leaf or clipped origin slice, at most 1,024 exact ID inserts and one checkpoint update. The complete root/count check reads no pairs; final seal may also queue a retired parent. |
| Description page | At most 1,024 pairs and 8 MiB key/value UTF-8 plus 128 B/pair; one page/address and one progress update. Order check also reads the previous last pair, at most one page's byte bound. Inline describe instead costs its submitted metadata. |
| Joint switch | Reserve up to 8 operations per each of up to 8 declared namespaces at scope entry; at most 8 root/receipt/retirement/queue row changes per operation (512 for the whole reservation), indexed root/guard lookups, and at most 256 owner checks/locks per operation. The scope admits its whole reservation before executing the body and refuses an excess operation before its first write. Caller rows are not metered by the index. |
| Collector | One discovery/header step or one leaf/page: at most 1,024 payload or pair rows, 1,024 verified IDs, and a fixed number of range/header/queue/checkpoint rows. Each leaf/page's stored data was admitted at 8 MiB. Purge enqueues old-incarnation discovery, not a list of stages. Physical deletion waits for collection and MVCC vacuum; there is no wall-clock reclamation SLA. |
| Maintenance reads | At most 1,024 heads per seek (including each selected head's full metadata), or 1,024 logical pieces per sample with 8 MiB of raw fields, offer and stored-vector charge before result delivery. Positional evidence is regenerated and checked, with size bounded by the staged leaf limits. |

An over-budget legal header/leaf/page/scope, or PostgreSQL's physical B-tree tuple/datum capacity, refuses
`unavailable/capacity-exceeded`, not a truncated answer. The incarnation/source indexes still have PostgreSQL's
2,704 B B-tree entry limit on the pinned build; valid 8,192 B source keys need not fit after compression. The port's
logical count cap is 1,000,000 for Manifest stage/restore and remains 100,000 for Direct (`invalid` above either).
PostgreSQL imposes no combined byte or change-count quota of its own; its role timeouts still apply (`nix/tests/shared-postgres.nix`: statement 1,000 ms, lock 250 ms, idle in
transaction 1,000 ms); the adapter adds no cumulative wall-clock limit to the bounded append. These budgets are logical input charges, not WAL/latency/TOAST measurements. Split a longer or more fragmented
carry into consecutive units; an over-budget append does not pin new origins or advance the prefix.

For T4D's largest observed shape (80,096 pieces), take its synthetic 1,300/220/80-byte, three-segment profile
with empty body and 768 components. With repeated `alpha` terms, 64-byte IDs, short provenance and `0.125`
components, the charge above is below 18 KiB/piece (6 KiB offered bits, about 4.5 KiB vector text, 1.6 KiB raw
segments, about 4.2 KiB positions plus framing). At 400 pieces/leaf this is below 7.04 MiB/leaf versus 8 MiB,
201 appends and 201 seals, plus creation, metadata/stage begin and install (406 units, plus one per metadata
page). This is arithmetic on a representative synthetic shape, not an observed production limit: less repetitive
postings, wider vectors/segments or metadata require charging the actual part and reducing its size as needed.

Run the comparative measurement with `nix develop .#chronicle --command bash shared/retrieval-postgres/scripts/measure-carry.sh`.
The disposable cluster requires SCRAM authentication with a fresh password kept in its private run directory.
It stages a 79,760-piece parent, then installs the same 80,096-piece child twice: five carries and one fresh leaf,
versus 201 fresh leaves. Canonical digest preparation and parent setup are outside child timing. Both children still
seal every range; digest and exact ID verification are not skipped. Four carry boundaries cut existing origin leaves,
so the carried version seals 205 ranges, versus 201 for the whole version.

Measured 10 December 2026 on an owned loopback PostgreSQL 18.7 cluster (GraalVM CE 25.0.5.0.3,
`fsync` and `synchronous_commit` on), in that order. Times include commits; bytes are WAL inserted, including
full-page images, not the size of the retained heap or a bound on physical I/O. Stage includes metadata and
attempt begin and every append, but not the common incarnation creation.

| Phase | Carried: units / WAL bytes / seconds | Whole: units / WAL bytes / seconds |
|---|---:|---:|
| Stage | 8 / 2,516,568 / 13.546 | 203 / 688,548,904 / 157.116 |
| Seal | 205 / 73,443,480 / 51.084 | 201 / 84,486,072 / 55.590 |
| Install | 1 / 2,160 / 0.017 | 1 / 9,968 / 0.016 |
| Total | 214 / 75,962,208 / 64.646 | 405 / 773,044,944 / 212.722 |

The carried child wrote 336 payload rows; the whole child wrote 80,096. This is a measurement of the stated
synthetic shape, not a production latency guarantee.

### Audit of the million-piece bound

Paths below are relative to `shared/retrieval-postgres/src/main/scala/ponygirls/retrieval/postgres/`.
Here `N` is the declared piece count and `R` is the number of flat ranges, from `ceil(N/1024)` to `N`
for fresh parts. Byte limits or carry fragmentation can push the actual count toward the upper end.

| Path | What depends on the version's size |
|---|---|
| `ManifestSchema.scala:10–46,63–79,102–106`; `ManifestEncoding.scala:73–98` | Signed SQL `int` / Scala `Int` for count, range and progress fields, logical ordinals and legacy ties; JSON holds scalar counts/digests, not slot lists. Physical slot numbers are leaf-local. One payload row per fresh piece, one verified row per logical piece even when carried, one range per slice and one replay record per carried append. Lexical arrays are per piece. Queue numbers and collection progress are `bigint` / `Long`. |
| `ManifestWrite.scala:180–191,212–289,309–444` | Ordinary and restore begin compare the same scalar declared bound before authority/proof. Restore checks the held count agrees and stores the bounded binding; status, header/parent reads and version matching do not expand pieces. Append checks both child ends and the carried parent end in `Long` before narrowing; translated offsets and replay ends fit because admitted logical ends are at most 1,000,000 and origin slots are leaf-local. One fresh leaf or a bounded carry per call; total linear work, no entire version retained in a JDBC bind or heap page. |
| `ManifestWrite.scala:450–518,525–565,649` | Ordinary and restore seal seek one range by checked cursor and check widened logical and physical ends in SQL and Scala before hashing/ID insertion. The rolling count/digest and final metadata progress are scalars; `count(*)` in the verification CTE covers just the page's inserts. Install and restore switch only existing sealed header/head/receipt/retirement/description state; no piece, range or pair traversal. |
| `ManifestWrite.scala:706–724,749–842` | Purge detaches with constant row changes, then collection discovers stages, descriptions and receipts individually. A range step deletes one interval of verified IDs, one range (and its replay FK, if present), and at most one origin and its leaf payload, using indexed keys and the origin-pin check. Total collection grows with the sum of retired ranges, their payload, and retired metadata, not one version-sized delete. Physical bytes require subsequent vacuum/reuse. |
| `ManifestRead.scala:42–93,98–195,238–280` | `manifestPieces` checks a widened end before narrowing for `generate_series`; `publishedVectors` prechecks the widened end against the guarded live header before issuing its SQL. Both address just the requested slots via a range predecessor and a leaf-local seek; preflight sums use widened byte charges. Full readback is linear across bounded pages. `outstanding` receives a **caller-materialized** `List[InputChunk]` and walks it (including `.size`); the adapter buffers only bounded comparison batches and gets a Boolean per batch. Point visibility uses a verified ID seek, not an enumeration. Header/metadata reads may aggregate all description pairs, independently of `N`. |
| `PostgresRetrieval.scala:519–654,689–764`; `RankingSql.scala:93–107,115–239,312–336`; `ValuePages.scala:19–52` | Ordinary word/semantic search and exact rank/membership can scan a whole admitted version and do version-sized materialization, scoring or sorting **inside SQL**; result windows/grouping are not scan limits. Completed uses bigint counts/sums across compatible installs. Values/facets aggregate metadata only. Opt-in ANN counts logical slots over the admitted universe, without expanding ranges or using a per-version cutoff; its scan depends on the physical graph, origin range fan-out and eligible logical slots. The widened count is not a per-version bottleneck, but resolving retained picks uses an interval join (`RankingSql.scala:140–152`), not a predecessor `LIMIT 1`: depending on the plan it can visit earlier ranges in a selected install, so its work can grow with that version's range count. Hybrid's word probe can also walk the installed pieces. See the 999,992-piece observations under [Measuring Manifest rank](#measuring-manifest-rank) (many installs, not one maximal version); they do not establish recall or latency on a single million-piece install. |

No layout change is needed for this count. Write/read page byte limits and serving deadlines are separate from
it; the new bound does not expand any page, statement deadline, search window or ANN budget.

### Measuring one million pieces in one version

Run `nix develop .#chronicle --command bash shared/retrieval-postgres/scripts/measure-piece-bound.sh`.
The script creates and removes an owned SCRAM loopback cluster. The 11 December 2026 run used PostgreSQL 18.7,
GraalVM CE 25.0.5.0.3, `fsync`, `synchronous_commit` and `full_page_writes` on, default `work_mem`, and no ANN
index. The safety statement timeout was 60 s and `temp_file_limit` was 2 GiB. Search also ran under the
1 s statement limit documented above; the 60 s observation does not suggest changing that limit.

The 3-dimensional fixture packs 977 ranges (last `[999424, 1000000)`). A replacement carries the first
999,424 slots in 61 appends and stages 576 fresh pieces. Restore writes every slot again via E13. `manifestPieces`
recomputes the actual digest of every slot on all three versions; `publishedVectors` verifies every restored
component bit, ID and slot. The purge detaches the current incarnation, then the collector drains the whole
namespace including retired versions. It deliberately keeps the incarnation fence and collection cursor.

Unit times include commit (or rollback for a refusal). Stage includes description begin, one metadata page and
stage/restore begin, not the precomputed expected digest or the expected-head lookup. SQL requests are the frontend Execute and Simple Query
messages (including transaction commands, empty buffer-reset queries and refused requests); monitoring SQL is
outside timing. WAL bytes are cluster LSN deltas, including background activity and full-page images; not total
physical write I/O. Disk is cluster allocated bytes sampled once per second and at phase boundaries, including
indexes, TOAST, WAL and observed temporary files. Load is the 1-minute host average at start → end.

**Count mechanics (1,000,000 pieces, 3 dimensions).**

| Phase | Units / SQL requests | WAL bytes | Allocated disk peak (B) | Wall s (load) | Longest unit ms (load) |
|---|---:|---:|---:|---:|---:|
| Incarnation | 1 / 9 | 1,392 | 43,732,992 | 0.036 (143.19→143.19) | 32.6 (143.19→143.19) |
| Whole stage | 980 / 11,754 | 633,912,408 | 1,251,209,216 | 71.830 (131.24→121.74) | 418.9 (131.24→131.24) |
| Whole seal | 977 / 9,772 | 696,919,000 | 1,938,632,704 | 60.096 (121.74→90.36) | 320.2 (121.74→121.74) |
| Whole install | 1 / 10 | 1,840 | 1,938,665,472 | 0.009 (90.36→90.36) | 8.4 (90.36→90.36) |
| Whole readback | 977 / 2,931 | 37,500,936 | 1,938,698,240 | 42.916 (90.36→100.44) | 181.3 (83.97→83.97) |
| Carry stage | 65 / 1,874 | 1,410,576 | 1,939,955,712 | 17.039 (78.22→75.85) | 382.4 (76.76→76.76) |
| Carry seal | 977 / 9,773 | 489,136,208 | 2,288,136,192 | 69.108 (75.85→88.59) | 339.3 (87.11→87.11) |
| Carry install | 1 / 11 | 4,952 | 2,288,152,576 | 0.011 (88.59→88.59) | 10.8 (88.59→88.59) |
| Carry readback | 977 / 2,931 | 9,391,656 | 2,288,152,576 | 40.724 (88.59→96.24) | 102.7 (88.59→88.59) |
| Restore stage | 980 / 11,754 | 843,257,600 | 2,836,529,152 | 78.894 (96.24→147.63) | 252.2 (132.98→132.98) |
| Restore seal | 977 / 9,772 | 687,701,072 | 3,184,791,552 | 78.337 (147.63→177.04) | 324.7 (153.91→153.91) |
| Restore install | 1 / 11 | 8,504 | 3,184,791,552 | 0.022 (177.04→177.04) | 21.1 (177.04→177.04) |
| Restore readback | 977 / 2,931 | 85,068,424 | 3,184,799,744 | 42.070 (177.04→183.78) | 199.6 (169.35→169.35) |
| Restore export | 977 / 6,839 | 0 | 3,184,799,744 | 16.780 (183.78→186.12) | 43.3 (183.78→183.78) |
| Purge | 1 / 11 | 584 | 3,184,799,744 | 0.005 (186.12→186.12) | 4.0 (186.12→186.12) |
| Collect (including idle check) | 2,951 / 50,106 | 1,682,815,320 | 3,202,011,136 | 33.175 (186.12→144.04) | 296.7 (162.35→162.35) |

After the whole install, piece tuple sizes summed to 416,788,888 B; the Manifest relations accounted for
854,532,096 B with indexes and TOAST. Collection reclaimed 1,955 origins and left no payload, stage,
receipt, metadata or queue rows. Collection does not request physical compaction; the measurement dropped the schema
before running the dimensional sample.

**Byte volume (100,000 pieces, 768 dimensions).** After dropping the 3-dimensional schema, the sample staged
500 leaves of 200 pieces. Each piece has a distinct ID, deterministic varying float32 components, and
1,300/220/80 bytes of pseudorandom words in three segments (empty body). This is not the repeated-`alpha`
shape above; high-entropy stored offers and lexical arrays contribute to the volume.

| Phase | Units / SQL requests | WAL bytes | Allocated disk peak (B) | Wall s (load) | Longest unit ms (load) |
|---|---:|---:|---:|---:|---:|
| Incarnation | 1 / 9 | 1,480 | 1,102,503,936 | 0.004 (134.77→134.77) | 4.3 (134.77→134.77) |
| Stage | 503 / 6,030 | 3,216,146,688 | 3,504,971,776 | 481.453 (125.44→80.90) | 1,949.2 (125.03→125.03) |
| Seal | 500 / 5,002 | 49,948,784 | 3,540,496,384 | 144.340 (80.90→130.79) | 574.9 (105.51→105.51) |
| Install | 1 / 10 | 1,760 | 3,535,785,984 | 0.008 (130.79→130.79) | 8.0 (130.79→130.79) |

The sample reports 2,084,666,028 B of piece tuples (`sum(pg_column_size(p))`), 2,433,490,944 B of
Manifest relations including indexes and TOAST, and 3,266,097,232 B of stage/seal/install WAL. With the
same piece distribution, `estimate_B = sample_B × (1,000,000 / 100,000)` gives 19.41 GiB tuples,
22.66 GiB of relations, and 30.42 GiB of cumulative WAL. This is a linear sizing estimate, not the peak
of a real million-piece 768-dimensional load. It does not account for different compression, page fill,
checkpoints, WAL retention, temp files or overlapping versions. The actual peak of the entire measurement
was 3,540,496,384 allocated bytes and the script removed the cluster.

**Serving reads.** One call to each port operation over the first installed version, after `ANALYZE`.
The selective term occurs only at the last slot; the broad term occurs in every slot. Rank uses `Completed`,
a chunk window, 1,000 candidates and at most two refs per source. Hybrid uses `BoundedPieces`. The 1 s
runs use the same installed version and queries. `57014` is the bare JDBC SQLSTATE for cancellation at the
server statement timeout (`StoreDefault`), not a total- or response-size refusal.

| Read | 60 s setting: result; seconds (load); SQL requests | 1 s setting: result; seconds (load); SQL requests |
|---|---|---|
| Selective word search | 1 hit, last slot; 0.866 (100.44→100.44); 3 | Same; 0.801 (82.00→82.00); 3 |
| Broad word search | 1 hit, first slot; 46.047 (100.44→90.19); 3 | `57014`; 1.034 (82.00→82.00); 3 |
| Exact vector rank | 1 source, 2 refs, 1,000 leg rows; 14.503 (90.19→85.99); 10 | `57014`; 1.012 (82.00→80.15); 5 |
| Hybrid rank | 1 source, 2 refs, 1,000 leg rows; 13.744 (85.99→84.00); 10 | `57014`; 1.019 (80.15→80.15); 5 |
| Membership | 1 group, witness slot 0; 4.464 (84.00→82.00); 8 | `57014`; 1.012 (80.15→80.15); 5 |
| Values | 1 value with count 1; 0.014 (82.00→82.00); 3 | Not run |
| Facets | 1 value with count 1; 0.012 (82.00→82.00); 3 | Not run |

**Verdict.** Keep the 1,000,000-piece Manifest storage bound without a redesign. Even at three dimensions,
broad word search, exact and Hybrid rank, and membership hit the 1 s statement timeout, not a count or
reply-size limit. That is a serving limitation, not a reason to admit fewer slots to the storage layout.
For writes and full transfer, choose leaves by byte budget and plan disk and WAL for the actual vector/text
shape and overlapping versions. The timings are single observations on a shared, loaded host, not production
latency guarantees; in particular this run does not qualify serving or write latency at one million × 768.

### Statement counts for Manifest writes

`ManifestStatementTest` counts completed SQL statements from PostgreSQL's `CommandComplete` protocol events,
as received by pgjdbc. This includes repeated executions, `SAVEPOINT` and `RELEASE`, pgjdbc's isolation-level
queries, and implicit `BEGIN` in the first call of each caller transaction. Setup, commits between calls, and
caller authority SQL are excluded. Chronicle's first head uses a namespace bound at startup, 20 description
pairs (12 tags), and ten unembedded value chunks. Its calls all share one caller transaction. The vector
versions commit after begin, each part, each seal, and install; their extra `BEGIN` commands are counted there.

| Call | First head, before → after | Replacement, before → after | 16 vectors, before → after | 1,024 vectors, before → after | 16-range carry, before → after |
|---|---:|---:|---:|---:|---:|
| `incarnation` | 2 → 2 | 2 → 2 | 2 → 2 | 2 → 2 | 2 → 2 |
| `createIncarnation` | 10 → 7 | — | 10 → 7 | 10 → 7 | — |
| `manifestHead` | 1 → 1 | 1 → 1 | 1 → 1 | 1 → 1 | 1 → 1 |
| `beginDescription` | 12 → 10 | 12 → 10 | 12 → 10 | 12 → 10 | 12 → 10 |
| `appendDescription` | 12 → 7 | 12 → 7 | 12 → 7 | 12 → 7 | 12 → 7 |
| `beginStage` | 16 → 13 | 16 → 13 | 16 → 13 | 16 → 13 | 18 → 15 |
| `stagePart` | 16 → 13 | 16 → 13 | 17 → 14 | 17 → 14 each × 2 | 34 → 32 |
| `sealStage`, intermediate | — | — | — | 15 → 12 | 15 → 12 each × 15 |
| `sealStage`, final | 16 → 13 | 16 → 13 | 17 → 14 | 17 → 14 | 18 → 15 |
| `installStage` | 16 → 11 | 22 → 12 | 17 → 12 | 17 → 12 | 23 → 13 |
| Executed total | 101 → 77 | 97 → 71 | 104 → 80 | 136 → 106 | 345 → 275 |

The 768-dimensional fixture uses exact `1.0` components and fixed-width IDs. At 9,641 prepared bytes per
piece (6,144 offered bytes and 3,073 vector-text bytes), 870 fit the 8 MiB leaf; the 1,024-piece version uses
870 + 154. The 3- and 768-dimensional versions had identical counts, as did vector leaves with 16, 154, and
870 pieces. The 16,384-piece carry uses 3 dimensions: 16 ordinary 1,024-piece origins would exceed the unchanged
per-leaf cap at 768 dimensions. The lane pins that same 16-range SQL path with 16 pieces per origin; the
full-size carry gave identical counts.

The lock order is unchanged. The lexical marker is locked before the mutation savepoint, then the source
advisory guard, then any owner guards in key order. Fresh reads stay separate from the acquisition of those
guards: a statement snapshot taken *before* successful acquisition might miss the previous writer's commit.
The row-write order after those guards is also unchanged:

- Create binds an unbound marker before the incarnation write; an already locked, compatible marker needs no second lookup.
- Description writes the draft or writes page → pairs → draft progress. Begin-stage inserts the attempt, takes
  the parent FK lock if applicable, records the latest version, then assigns the description. Replacement
  attempts retire the old attempt first, as before.
- Whole append writes origin → pieces → range → stage progress. Carry writes ranges (including their
  existing-origin FK locks) → replay record (range FK) → stage progress. Carry still reads one origin slice
  per statement rather than buffering up to the whole append. Seal inserts exact IDs before stage checkpoint
  and parent release; the final metadata check stays after duplicate detection and before the checkpoint.
- Install writes head → version receipt → old stage retirement → attached description retirement and its queue
  record → stage queue record if unpinned; a distinct old head description is retired last. No pairs or pieces
  are read by the switch. Expiry still uses the database clock after validation when a deadline exists.

Probes and proofs remain at their original validation/write boundaries. Ordered `RETURNING` chains combine
writes with dependencies without changing which rows are locked or the stored data; the savepoint and joint
scope failure paths are unchanged. Existing PostgreSQL and memory contract cases run unchanged in the lane.

To reproduce, run `retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestStatementMeasurement`
via `bash scripts/backend-sbt.sh` in `nix develop .#chronicle`, pointing `CHRONICLE_TEST_JDBC` at an owned
cluster with the lane's defaults. Pass `--counts-only` to omit the timing run. The program measures 1,000 new heads per repetition, one committed
transaction per head on one connection after 200 warmup heads. On PostgreSQL 18.7 with `fsync`,
`synchronous_commit`, and `full_page_writes` on, the before/after medians were 13.241/13.517 s; this did not
show a wall-time improvement. Each sample includes its one-minute load at start and finish:

| Before seconds (load start → finish) | After seconds (load start → finish) |
|---:|---:|
| 12.879 (55.74 → 64.60) | 13.517 (48.53 → 48.85) |
| 13.763 (64.60 → 58.36) | 15.593 (48.85 → 50.14) |
| 13.241 (58.36 → 60.00) | 11.111 (50.14 → 49.55) |

### Where a first head install spends its time

Pass `--profile-head` to `ManifestStatementMeasurement` on the same owned fixture. Each trial uses a fresh
schema and connection, 200 committed warm-up heads, then 1,000 new heads. PostgreSQL 18.7 defaults were
`fsync`, `synchronous_commit`, and `full_page_writes` on, except for the named session variant. The traced
trial took **14.188 s**, one-minute load **54.09→63.11**. It times each call and measures from the socket write
of `Execute` (or simple `Query`) through the driver's socket read of `CommandComplete`. That window includes
loopback, server work and scheduling. Non-wire is the residual, including Scala digest, encoding and lexical
work, JDBC binding/decoding and tracing overhead; it is not a CPU profile.

| Call | Wall s | Share | Non-wire s |
|---|---:|---:|---:|
| `incarnation` | 0.2597 | 1.83% | 0.0791 |
| `createIncarnation` | 0.6210 | 4.38% | 0.1669 |
| `manifestHead` | 0.2619 | 1.85% | 0.0447 |
| `beginDescription` | 1.1603 | 8.18% | 0.3873 |
| `appendDescription` | 1.7121 | 12.07% | 0.3291 |
| `beginStage` | 2.1962 | 15.48% | 0.5617 |
| `stagePart` | 2.7689 | 19.52% | 1.2252 |
| `sealStage` | 2.4611 | 17.35% | 1.1985 |
| `installStage` | 1.3632 | 9.61% | 0.4336 |
| `commit` | 1.2985 | 9.15% | 0.0228 |
| `other` | 0.0851 | 0.60% | 0.0851 |

| SQL ID | First 80 characters (whitespace and savepoint IDs normalized) | Executions | Total s | Mean ms |
|---|---|---:|---:|---:|
| `79663c1` | `COMMIT` | 1,000 | 1.2757 | 1.2757 |
| `36653ca` | `WITH opened AS (INSERT INTO pony_retrieval_mf_stages(namespace,token,source_id,e` | 1,000 | 0.8115 | 0.8115 |
| `10c42d4` | `WITH page AS (INSERT INTO pony_retrieval_mf_pair_pages VALUES($1,$2,$3,$4) RETUR` | 1,000 | 0.6811 | 0.6811 |
| `9ea3d46` | `SHOW TRANSACTION ISOLATION LEVEL` | 12,000 | 0.6549 | 0.0546 |
| `e109834` | `WITH origin AS (INSERT INTO pony_retrieval_mf_parts VALUES($1,$2,$3,$4) RETURNIN` | 1,000 | 0.5881 | 0.5881 |
| `e341fe3` | `SELECT CASE WHEN r.namespace IS NULL THEN NOT (EXISTS(SELECT 1 FROM pony_retriev` | 7,000 | 0.5532 | 0.0790 |
| `2c06c9b` | `SELECT COALESCE((SELECT sum(indexing_pref.epoch) FROM ponygirls_indexing_prefere` | 5,000 | 0.4752 | 0.0950 |
| `2fc3396` | `SELECT d.root,d.spec,d.policy_epoch,d.next,d.assigned,p.count AS page_size FROM` | 1,000 | 0.4306 | 0.4306 |
| `b7b20c0` | `RELEASE SAVEPOINT JDBC_SAVEPOINT_N` | 7,000 | 0.4039 | 0.0577 |
| `96748a5` | `SELECT s.*,h.token AS head_token,h.version AS head_version,h.root AS head_root,h` | 2,000 | 0.4018 | 0.2009 |
| `01a6d7f` | `INSERT INTO pony_retrieval_mf_verified(namespace,token,ordinal,chunk_id) VALUES` | 1,000 | 0.3177 | 0.3177 |
| `dcab422` | `SAVEPOINT JDBC_SAVEPOINT_N` | 7,000 | 0.3126 | 0.0447 |
| `a805bbb` | `SELECT pg_try_advisory_xact_lock(hashtextextended($1,$2))` | 7,000 | 0.2902 | 0.0415 |
| `06c2d42` | `WITH address AS MATERIALIZED (SELECT r.*,p.digest AS part_digest,p.count AS part` | 1,000 | 0.2368 | 0.2368 |
| `ba0390a` | `WITH gate AS MATERIALIZED(SELECT CASE WHEN r.namespace IS NULL THEN NOT (EXISTS(` | 1,000 | 0.2172 | 0.2172 |
| Other SQL | | 23,000 | 2.0758 | |

Across all 78,000 executions, overlapping intervals (e.g. pipelined `BEGIN`) are only counted once in the
**9.654 s wire / 4.534 s non-wire** split. Time waiting on SQL dominates (68%). `COMMIT` is the largest
individual statement, but stage append and seal together account for more wall time than commit and also
carry the largest non-wire costs. No single cheap guard dominates.

| Untraced variant | Trial 1 s (load start→end) | Trial 2 | Trial 3 | Median s |
|---|---:|---:|---:|---:|
| Default | 12.005 (62.46→60.32) | 11.799 (48.98→45.78) | 9.941 (42.86→40.98) | 11.799 |
| One transaction | 9.329 (59.09→54.93) | 8.792 (50.22→48.06) | 7.066 (40.98→41.30) | 8.792 |
| `synchronous_commit=off` | 9.123 (54.93→51.67) | 10.373 (48.06→49.83) | 11.038 (45.78→45.82) | 10.373 |
| `plan_cache_mode=force_generic_plan` | 11.301 (51.67→50.41) | 11.984 (49.83→48.98) | 11.494 (45.68→43.81) | 11.494 |

pgjdbc's threshold was 5. All trials had 29 named server-side statements after warm-up; 27 executed in
measurement. `pg_prepared_statements` recorded 51,000 generic and zero custom executions (50,001 generic
in one transaction). Isolation queries, transaction starts and savepoints were not named. Forcing generic
plans did not change plan selection; the timing difference is not evidence of a planning win. The one-
transaction and async-commit variants change commit frequency or durability and are not proposed defaults.

`EXPLAIN (ANALYZE, BUFFERS)` used real bindings on a scratch head, rolling back both the explain savepoints
and the enclosing transaction (load 63.11→63.11). `COMMIT` cannot be explained this way. Fresh EXPLAIN plans
are diagnostic, not the warmed generic-plan timings: stage begin (`36653ca`, 0.273 ms planning / 0.185 ms
execution) inserted stage and version, sought the draft by primary key, and spent 0.005 ms on the parent FK
trigger. Pair page (`10c42d4`, 0.395/0.642 ms) inserted 20 indexed rows, sorted them in memory and updated the
draft by primary key; 152 shared hits, two dirtied/written, no reported triggers. Buffer counts include index
maintenance; the plans do not time it separately.

Cheapest behavior-preserving next change: reuse the already computed appended digest for the part summary
when the starting progress is empty. Currently the first append hashes the same ten pieces twice. A warmed
standalone pass took 0.0769 s for 1,000 heads (load 41.30→41.30), suggesting about **0.077 ms/head** saved for
this shape. This is an estimate, not a measured speedup or a product change.

## Held publication maintenance (E13 / v10)

Migration 10 adds the restore binding to the stage header and the legacy tie flag and nullable ordinal to the
origin piece. Versions 8 and 9 default to the dense tie key; no payload, ranges or existing heads are rewritten,
and no new relation is needed. The stage records the original held descriptor, attribution and pin, and the
export checkpoint; the install's mode and profile/space IDs still decide serving. Restored vectors occupy the
same pgvector origin rows as ordinary vectors. Readback uses `vector_send`, not decimal conversion, and the
exact stored float32 bit pattern represents both Float32 and widened Float16. Restore accepts only those exact
component values; no normalizing or deduplication occurs. Since valid restore offers already equal the stored
bits, their replay does not store a separate offered vector. Carry references the same origins; explicit ordinals
(including unknown) stay with the origins while dense defaults resolve to the new logical slots. Logical slots
still address payload; rank and search order ties by the translated tie key, unknown last, then chunk ID in
Scala/Java `String` order, including for supplementary Unicode characters.

The reader starts with scope, current install and consent. The exact vector leg joins only compatible installs
to the flat roots; optional HNSW may physically contain held origins, but admits only ranges of live, consented,
compatible installs before the logical cut. `WordsOnly` does not select vectors even if a proven held binding
is available for export. Incompatible, consented heads can still be found by words (`Every`) or counted under
`Publications`; opt-out hides their content and publication counts, not T4's scope-only `Heads` metadata.
Opt-in plus a compatible handle serves the original bits without a job, copy or new switch.

`beginRestore`, `restorePart` and `sealRestore` rerun the source proof inside the target source/owner guards
before writing; the proof must check the exact mapping and authoritative source lineage or sealed export fence.
A new `restore` also checks the proof, target authority, expected head and metadata, owner epochs, eligibility,
expiry and sealed coverage, without requiring consent or an executable current embedding profile. Its switch
is the existing fixed root/receipt operation, with no piece, range or pair reads or writes. A current receipt
can replay after `describe` without authority or proof; a caught refusal still dooms joint work.

| E13 unit | Bound |
|---|---|
| Restore header | Combined target spec and held descriptor/checkpoint: 256 KiB UTF-8 JSON. Same owner and ID bounds as staging. |
| Restore part | 1,024 pieces, 8 MiB each of raw and prepared charge for a fresh leaf as above. A carried append touches at most 128 ranges and 1,024 logical pieces, charging actual stored raw fields and binary components plus 128 B/piece up to 8 MiB. |
| `publishedVectors` | 1,024 logical pieces, 8 MiB of encoded chunk IDs, binary vector bytes and 128 B/piece framing. The database preflights this charge before returning components. `(0,0)` is reserved for an empty vector install. |

Over-budget pages or headers/pages that exceed the connection's pgjdbc result buffer refuse
`unavailable/capacity-exceeded`. Export tries the gate and then the source guard, both shared, to keep its
verified live header valid through the caller's proof and the page read. Even an untimed refusal rewinds its
savepoint so it does not leave a newly acquired lock behind. It checks
the exact pin, incarnation, stage binding and seal against the head and resolves one complete page through flat
ranges. Missing required data refuses `unavailable/incomplete`. Caller deadlines cover proof and decoding as
well as SQL; timed reads tighten the server statement timeout without loosening a stricter one. The trusted proof
may read guarded state but must not write or perform irreversible effects.

`bash shared/retrieval-postgres/scripts/measure-restore.sh` inside `nix develop .#chronicle` ran the 80,096-piece,
768-dimension shape with 400 pieces/page on an owned PostgreSQL 18.7 cluster (fsync and synchronous commits on,
no opt-in ANN index). Load average (1 min) was 64.50 at start, 49.65 at finish. LSN deltas include background WAL;
piece tuple bytes are `pg_column_size`, not disk footprint. Readback verified every slot, ordinal and component bit.

| Phase | Committed units | WAL bytes | Seconds |
|---|---:|---:|---:|
| Prepare (incarnation, metadata, begin, 201 leaves) | 204 | 495,483,296 | 147.296 |
| Seal | 201 | 56,219,176 | 47.713 |
| Restore switch | 1 | 2,160 | 0.010 |
| Complete vector readback | 201 | 34,024 (cluster delta) | 5.274 |

The restore wrote 437,332,512 measured piece-tuple bytes. Export returned 246,375,296 binary vector bytes
(including pgvector framing; excluding IDs and ordinals).

## Lexical layout (v6)

`pony_retrieval_lex_rules` binds the first index data in each namespace (a profile registry row or a projected head) to the release's rule name, revision, specification digest and build UUID. Reads of an empty lexical-only index write nothing. Ordinary reads check the marker in the statement's snapshot; writers lock it before updating data. A failed gate returns the refusal without running the ranked page, its totals or its pending count. The adaptive cutoff count has its own gate in its snapshot, not a substitute for the page's gate. A different identity, a non-ready build, a source/profile without its marker or surviving unconverted chunk rows refuses service as `config` and names the namespace and rebuild. Manifests and models' readings are independent ports. Migration 6 adds the columns but does not fill them. See the [offline upgrade](#offline-upgrade-from-v1v5) before opening a retained namespace.

Each chunk in `head_chunks`, `parked_chunks` or `chunks` carries the build reference, the ordered raw segments (length-prefixed UTF-8 in `bytea`), the complete `bytea[]` term dictionary in byte order, aligned `bigint[]` frequencies, bounded SHA-256 keys, and two position streams. Each stream has one-based slice boundaries per term and sorted packed `(segment, raw ordinal)` pairs. The process calls `LexicalRule.analyze` when writing changed chunks and copies that output on promotion and publication. The same-version input digest retains the pre-v6 identity for one segment equal to the body, even if supplied explicitly. Non-default segments enter the digest in a separate, ordered field array, with spelling, empty fields and boundaries intact.

The GIN indexes `pony_retrieval_head_lex_keys` and `pony_retrieval_pub_lex_keys` prefilter positive matches by digest; no lossy key decides equality or negation. A selective term can avoid reading most rows; a common word can still require exact rechecks on most of the admitted corpus. A negative-only lexical search may read **all** scoped chunks, even termless ones, to count every matching source. Parked heads have no such index. The ranked SELECT consumes bound arrays: exact term bytes, a program lowered from the library's clauses, atoms and credit expression, and necessary positive keys. Its primitives look up term slots, check positions within a stream and segment, test booleans and compute integer credit. There is no database dictionary, tokenizer, query parser, per-hit query or SQL built from user text. Bodies and segments are fetched for the winning page after ranking. Long terms and repeated positions are not clipped. PostgreSQL datum, row and transaction limits still apply to these arrays: the old capped search vector is not evidence that a large corpus fits the new layout.

Hybrid unions chunks from the nearest-source window and the positive-credit chunk window. Both ranks on that union use `(source key, ordinal)` ties; credit zero earns no lexical reciprocal. RRF uses binary64 division and addition. The Chronicle `CandidateSql` entry remains separate and unchanged.

### Offline upgrade from v1–v5

1. Stop all serving processes and workers using the migrating database, including old binaries and standbys. Drain
   their transactions and take a tested pre-upgrade backup or restore point. An old binary ignores the lexical
   marker; the new adapter's guard is not a fence against it. Allow disk space for WAL, the new postings and GIN
   indexes, and the dead heap tuples the updates leave until vacuum can reclaim them.
2. Apply and commit `PostgresRetrieval.migrate(c)`, then call `PostgresLexicalRebuild.run(namespace, transactions)`
   before index initialization, projection, workers or readiness. Haystack's serving projection, Manure's root
   start and Blabber's layout step do this automatically. The callback reports committed work; the service logs
   the completion or that no rows needed rebuilding. Heads, parked inputs and publications use **their own** stored
   bodies as single lexical segments, including empty/termless bodies. The rebuild never embeds, promotes, rewrites
   replay digests or changes source and job metadata, vectors, publications or preferences.
3. Each transaction admits at most 256 chunks and 4 MiB of raw UTF-8 body bytes (not encoded postings or WAL).
   An older oversized body is processed alone, up to PostgreSQL's one-GiB datum limit, not clipped. The namespace
   marker lock serializes competing batches; a committed row is not repeated on resume. A startup interrupted
   before the last coverage check remains refused. Restart the new binary to finish; a completed restart writes no
   lexical data. If PostgreSQL ends a transaction for `idle_in_transaction_session_timeout` during analysis, the
   next start selects the same uncommitted rows and can time out again. Check the server logs and allow enough time
   for a batch under your migration role's settings; restarting alone does not resolve a per-batch timeout.
   A different rule identity is refused, not converted by this pre-v6 adoption path.
4. After readiness, check lexical and hybrid queries. Stemming, phrase positions, match eligibility and integer
   lexical credit can change the results and the hybrid window even with identical vectors.

**Measured offline rebuild** (owned loopback PostgreSQL 18.7, pinned GraalVM JVM 25, durability enabled; 432-byte
synthetic bodies, 60% indexed heads / 20% parked inputs / 20% publications). The v5 profile's
`pony_retrieval_hnsw_d3` vector index was present before migration and maintained during rebuild. Times include
all rebuild transactions, from initial marker/count through readiness, but exclude v6 DDL, service reconciliation and
startup. Real time and disk use depend on text, indexes, storage and server load; rehearse with a copy of the real
corpus before choosing the maintenance window.

| Retained chunks | Elapsed | Rows/s |
|---:|---:|---:|
| 10,000 | 9.699 s | 1,031 |
| 100,000 | 81.273 s | 1,230 |

**Rollback is not binary-only.** The new server does not write `document` (the old `tsvector`) or parked `token_text`.
The earlier executable can read the retained legacy values on rows still holding them, but its lexical leg misses
new or replaced rows whose old columns are NULL. Its legacy-only chunk writes also fail the v6 constraints.
Restore the pre-upgrade database and deploy the old binary; if writes were accepted since the backup, preserve and
replay those authoritative changes under the old layout, or use a separately rehearsed rebuild of the old schema and
lexical evidence. Switching executables or removing the rule marker does not restore the old index.

### Offline conversion of populated Direct stores

Stop and drain all older servers, indexing workers and transfers touching the database, and take a tested,
restorable backup. The conversion uses the caller's transaction and the role's unchanged deadlines: no code
lengthens or bypasses a statement, lock or idle limit, and nobody should for this step. It locks the physical chunks,
retires only verified historical chunk HNSW indexes in that table's schema, links every stored vector
by namespace, profile, space, digest and exact wire bytes, and builds no entries graph. A conflicting graph definition
refuses with `config`; do not drop an unrecognized object to get past the refusal. Manifest graphs are not retired. The
old binaries must not be restarted on a converted database. After the commit a downgrade is a restore of the backup and
the reconciliation of the writes made since. Serve Exact: a Ready entries graph and the choice of Adaptive are separate
steps, and the second is the owner's decision.

The following are **library invocations through COMMIT**, not service starts or an outage estimate. The
owned, durable PostgreSQL 18.7 plants used 768 dimensions, groups of 400 equal vectors (other vectors distinct),
no lexical backlog, 30 s statement / 5 s lock / 30 s idle-in-transaction deadlines, and no competing writers.
The graph-present cells began with an old chunk HNSW that the conversion dropped inside its transaction.

| Physical chunks | Old graph | Lock to commit (s) | Entire conversion (s) | Worst statement (s) | WAL / sampled peak temp (MiB) | Load start → end |
|---:|:---|---:|---:|---:|---:|---:|
| 6,564 | Absent | 1.801 | 1.806 | 0.769 | 20.1 / 20.4 | 49.71 → 49.71 |
| 6,564 | Retired | 1.725 | 1.725 | 0.976 | 20.1 / 20.4 | 49.71 → 49.50 |
| 43,844 | Absent | 14.132 | 14.140 | 6.334 | 133.8 / 143.6 | 47.17 → 46.47 |
| 43,844 | Retired | 10.059 | 10.061 | 4.532 | 133.8 / 143.6 | 44.24 → 42.97 |
| 50,000 | Absent | 8.676 | 8.676 | 3.824 | 152.0 / 163.8 | 39.67 → 37.33 |
| 50,000 | Retired | 10.443 | 10.443 | 4.604 | 302.6 / 163.8 | 29.02 → 29.75 |

The library timings exclude drain, service configuration and remaining startup, including any lexical rebuild.
Size and load affect the work; these are neither a PostgreSQL size cap nor evidence that a different store fits
its start deadline. Rehearse on an isolated copy with the real service configuration and role before scheduling
an upgrade. Check the PostgreSQL error and resolve a blocker or deadline failure before trying again. An
uncommitted failure rolls back the rows, graphs, lexical constraint and ledger together. If COMMIT's outcome
is unknown, reconnect under the migration lock and inspect both the recorded digest and the physical links
and constraints; resume the new build only after identifying the complete or predecessor state. Do not rewind
the ledger. Any outstanding lexical rebuild still has to finish before readiness.

**What these timings do not establish.** The plants had 768 dimensions; the dimension recorded for the model that
Haystack and Manure are deployed with is 256 (`haystack/server/README.md`, "The unified search on PostgreSQL"), and no
conversion at 256 dimensions was timed. No Blabber inventory and no completed 200,000-chunk cell was measured. Nothing
here ran under a deployed role, as a native service process or a systemd unit, with a lexical backlog, or through the
drain to readiness. The migrate units of the three services under Home Manager, and Manure's under NixOS, end a start
after 180 s for the whole command (`nix/hm/agentic-services-server.nix`, `nix/nixos/manure.nix`); a conversion whose
statements each fit the 30 s statement deadline can still miss it. NixOS Haystack's unit `haystack-setup` has no start limit
(`systemctl show` reads `TimeoutStartUSec=infinity`). A unit that overruns fails as a systemd timeout, not as a library
error; what the start leaves behind is described next. For any store the only evidence is a rehearsal as the service
README describes it. Raising a unit's limit for one upgrade is the owner's
decision.

### Interrupted starts of the native services

Observed on 15 December 2026 in an owned virtual machine without hardware acceleration. The CPU was emulated, so every
time below is slower than on a real host and none is a production time. The units were the repository's Home Manager
units `ivm-<service>-migrate` (start limit 180 s) and `ivm-<service>`; a start was `systemctl --user start
ivm-<service>.service`, which runs the migrate unit first. NixOS Haystack's `haystack-setup` was run too. The new build
was revision `3775a2512`. The store held 3,000 physical chunks of 768 dimensions (1,515 distinct vectors, groups of 100
equal vectors) and the old chunk graph. The rows came from the fixture of the upgrade measurement, loaded into a database
that the earlier executable had created and served on; for the deployed build's layout the fixture's rows were reduced
to the tables and columns that layout has. Haystack and Manure were upgraded from the build deployed that
day, revision `74a2d5a33`, whose library ledger ends at step 5: one start runs steps 6 to 13. Blabber is not deployed;
its earlier build was `9de0bf607`, whose ledger ends at step 12. The planted chunks belong to a namespace that the
service does not serve, so no lexical rebuild is in these times. Each case below was run at least twice, except on NixOS Haystack (once).

- **The steps are one transaction.** Read from another connection, the library ledger went from 1 to 5 to 1 to 13 at one
  moment. Steps 6 to 12 took 0.03 to 0.7 s each, 1.5 to 1.8 s together; step 13 took 11.8 to 14.2 s. The transaction held the
  lock on the chunks for 11 to 16 s. Haystack's own ledger step `0008-direct-ann-compat` committed at the same moment.
  Manure's service steps (7, 8 and 9) and Blabber's (2) commit before it, in a transaction of their own.
- **The unit's start limit ends the unit inside the transaction** (tested with limits of 11 to 14 s; production: 180 s).
  At the limit systemd sends SIGTERM. The service does not stop its migration: it finished the transaction, committed,
  and exited with status 143. The unit was `failed` with result `timeout`, the service printed no failure line, no port
  was ever open, and the store was converted. A start that the unit calls failed can therefore have committed: read the
  ledgers before anything else.
- **The process outlives the unit's stop time** (90 s in these units; 2 s in the test). Then systemd sends SIGKILL
  (status 9). The conversion's PostgreSQL backend kept running its statement for 0.6 to 3 s after its client was gone,
  then rolled back. Haystack: both ledgers and every row were as before the start. Manure and Blabber: only the service
  step was committed and the library was as before.
- **The postmaster is killed with SIGKILL while the backend is in the link statement of step 13.** The service ended
  within 0.3 s with exit status 1 and `code=jdbc-57014 error=JdbcFailure message="database-unavailable"`, the code that a
  statement over its limit also prints; PostgreSQL's log says `terminating connection due to unexpected postmaster
  exit`. The unit that runs PostgreSQL started it again (Home Manager: after 5 s). It logged `database system was not
  properly shut down; automatic recovery in progress` and `redo done` after 0.4 to 1.0 s. The store was as before the
  start (Manure and Blabber: with their service step), and no port opened. On NixOS Haystack systemd ended
  `haystack-setup` with SIGTERM when PostgreSQL died and started it again when PostgreSQL returned; that second run
  completed the upgrade and the service came up by itself.
- **After any of these, the new build completed** with the same final state as an uninterrupted start. After a rollback
  the start command returned after 17 to 21 s and the port opened 4 to 6 s later; where the transaction had committed,
  the start returned after 4 to 7 s.
- **The earlier build on the left-over state.** On a converted store each earlier executable refused and changed
  nothing: Haystack `unknown database migration`, Manure and Blabber `migration-history-mismatch` (their lines are in
  the service READMEs). Where the interruption had rolled everything back (Haystack after SIGKILL or a crash) the
  deployed Haystack build started, opened its port and served. Where the service step had committed (Manure and Blabber
  after SIGKILL or a crash) the earlier build refused; only the new build could finish.
- **A step of 6 to 12 never took a second**, so no start limit was placed in one.

## The bound of a source id

The port bounds a source id at 8 192 bytes of UTF-8 (`RetrievalChecks.MaxSourceIdBytes`, owner decision Q307; the sentences are in `RetrievalUnit`'s Scaladoc). A call that looks a source up or writes one by an id refuses a longer one as `invalid` before any statement: `put`, `putAll`, `remove`, `purge`, `purgeAll`, both `visible`, every call with a claim, and `backfillPublishedOwners` where the index is account-controlled (without account control that call sends nothing for any id). `outstanding` names such a source as one that `put` would refuse and sends no statement for it. `Jdbc.sourceKey` is where an id of a caller becomes its key, after the check. For an id within the bound every statement is the one the adapter sent before the bound: this is the only change of behaviour, and only for ids no service builds (Manure 32 bytes, Blabber 69, Haystack at most 4 609).

**PostgreSQL does not hold every id within the bound, and what it refuses is a failure of the store, not `invalid`**, as before the bound. An id is kept as its key, the base64url form of its bytes (four letters for three bytes), in `text` columns. No column bounds it; the indexes do. The key is part of the primary key `(namespace,id)` of `pony_retrieval_sources` and of the keys of the tables that refer to a source: with a label of the audience, with an attribute's key, with a chunk's id (`pony_retrieval_head_chunks`), and joined to the chunk's id by `:` in `pony_retrieval_chunks.id`, which a publication writes. An entry of a B-tree index has at most 2 704 bytes, counted after PostgreSQL has compressed a long value in it (pglz, which finds repetitions and nothing else). So what PostgreSQL holds depends on how the key compresses. Measured on the pinned PostgreSQL 18.7 with `pageinspect`, namespace `haystack` (a key of 11 letters):

| The id | Bytes | The entry of `(namespace,id)` |
|---|---|---|
| one character repeated up to the bound, of one, two, three or four bytes (the contract cases) | 8 192 | 160 to 176 bytes: kept |
| letters and digits drawn at random: a key without a repetition | 1 024 to 8 192 | the key's length and 24 bytes: kept up to 2 010 bytes (an entry of 2 704), refused from 2 011; under a namespace of 47 characters kept up to 1 971 |
| hex digits drawn at random | 2 100 | refused: such a key does not compress either |
| Haystack, two components of 256 times one three-byte character, percent-encoded | 4 609 | 136 bytes: kept |
| Haystack, two components of 256 different two-byte letters, percent-encoded: ten ids | 3 073 | 1 184 to 1 208 bytes: kept |
| Haystack, two components of 256 different CJK ideographs (U+4E00 to U+9FFF), percent-encoded: ten ids | 4 609 | 2 552 to 2 608 bytes: kept; with a chunk's id of 64 hex digits 2 632 to 2 696; the publication's key 2 648 to 2 688, and refused for one of the ten |
| Haystack, two components of 256 different three-byte characters of the whole plane (U+0800 to U+FFFF), percent-encoded: ten ids | 4 609 | refused for each of the ten (2 792 to 2 872 bytes) |
| the same with 240 such characters a component: ten ids | 4 321 | 2 664 to 2 704 bytes: kept, and the key with a chunk's id of 64 hex digits refused for each of the ten |
| the same with 220 such characters a component: ten ids | 3 961 | 2 472 to 2 544 bytes: kept, as are the keys with a chunk's id (up to 2 640) |
| percent-encoded text, and words with numbers, up to the bound | 8 191, 8 192 | refused (4 128 and 4 784 bytes) |

An id whose key does not compress is therefore kept up to about 2 000 bytes, less the namespace's key and less what shares an entry with it (a chunk's id of 64 hex digits takes 87 bytes). The key of percent-encoded three-byte characters compresses to 41 to 48 % of its length (of two-byte letters to 29 %), so an id of that kind is kept up to about 4 000 bytes whatever its characters, and beyond that by its characters: Haystack's longest ids, 4 609 bytes, are at that edge, and those of the most different characters are beyond it. Only a key that repeats is kept up to the bound.

An id that an index does not hold is refused by PostgreSQL in the statement that inserts the entry: `put`'s first statement for the primary key (`index row size 2824 exceeds btree version 4 maximum 2704 for index "pony_retrieval_sources_pkey"`, SQLSTATE 54000; for a key of more than 8 191 bytes that does not compress, `index row requires 10952 bytes, maximum size is 8191`), a later statement of `put` for the audience, an attribute or a chunk, or the publication's `INSERT` for `pony_retrieval_chunks`. That is the database's error and no `RetrievalError`: it fails the caller's unit of work, has no class of `StorageFailureClass`, and reaches a service through its JDBC runtime as `JdbcFailure` `database-unavailable` with that SQLSTATE. A source whose rows were kept and whose publication is refused is found by words, and each attempt of its job ends in that failure. A lookup by an id that PostgreSQL could not have kept (`remove`, `purge`, `visible`) finds nothing and fails nothing, as for any id the index does not hold. `PostgresRetrievalContractTest` holds the edge: 2 100 bytes of letters and digits drawn at random are refused with SQLSTATE 54000 and nothing of the unit is kept, 1 900 are kept, and an id at the bound whose key repeats is kept in a fortieth of its key's length; and it holds that a call refused for an id beyond the bound prepares no statement. The measurements are not tracked: they were taken by throwaway scripts for the slice that added the bound (the record of ports, `docs/drafts/20261130-2100-ports-for-second-store.md`, section 11).

## Account-controlled indexing (Manure and Haystack)

Use `PostgresRetrieval(namespace,profile,service: IndexingService,policy: IndexingPolicy)` and pass `SourceProjection.owners` as exact account IDs of the projected version. Each owner must allow indexing; no attribution means hidden and not claimable. This policy is independent of the retrieval audience or any canonical read/write permissions. The old constructor does not apply account policy.

`putAll(c,sources)` is `put` of each in order. `outstanding(c,sources)` answers the port's question for sources that are projected again (which of them `put` would change or refuse, which have a publication without owners) from the rows this transaction reads, without a lock and without a write: for each source its row, its attributes and its audience, held against the projection by `put`'s own checks, three statements a source. Each statement reads at a state of its own (read committed), so the answer for a source is from one state only while no other transaction writes that source; the port says so, and a caller asks only while nothing else writes the sources it asks about. No service calls it on PostgreSQL today: Haystack's PostgreSQL storage projects every item again at its start by `put`, with the statements it had. At startup reproject the authoritative head and use `backfillPublishedOwners(c,id)(ownersForVersion)` for any unattributed publication. The callback must use the exact indexed version, not the current head's author. Returning an empty set leaves the old generation hidden and schedules a compatible head rebuild if it has no outstanding replacement. Already attributed generations are retained and never reassigned. For pinned delivery call `visible(c,query,hit: RetrievalHit)`; a retained semantic hit needs the publication it names still to be the source's and enabled owners of that publication's version (not of the current head, which another author may have changed), and a lexical hit needs the same still-visible head with enabled owners.

Opt-out hides results without deleting a published generation or the prior lexical index. A changed head parks its raw input **and its analysis**, but no inverted index points at parked rows. Once every owner opts in, lexical search reads those scoped parked rows directly; promotion copies their existing analysis into the indexed head. Neither a read nor promotion analyzes a text, and a publication retains the segments and analysis of its own version.

Claim, checkpoints, response acceptance and publication read the current policy after taking transaction-local shared preference locks, on read-committed connections. Their captured preference epoch fences quick off/on transitions; on re-enable a stale running claim can be reclaimed without waiting for its lease. Preference changes do not rewrite index rows or jobs. Before each actual document send the worker rechecks in a fresh short transaction after the client's running admission and credential read. The transaction commits before the HTTP call: this grant is the admission boundary; already admitted/in-flight requests cannot be recalled. A committed response batch from before opt-out may be reused after opt-in.

## Worker and queries

Worker calls (separate short DB transactions):

1. `claim(c,leaseSeconds,now): Option[WorkClaim]` captures source/version/epoch/profile/run/fence/chunks/attempt. A job is due when `Queued` and its earliest retry is at or before `now`, or `Running` with an expired (database-clock) lease.
2. `accepted(c,claim,firstOrdinal,count)` reuses committed batches across reclaimed leases.
3. Outside transactions call `EmbeddingClient.documents(...)`.
4. `accept(c,claim,firstOrdinal,vectors)` immutably commits validated batch.
5. `publish(c,claim): String` publishes only complete generation; `renew` extends the lease. On a Direct handle `publish` first updates the namespace's fence row, then interns the distinct accepted vectors, writes the chunks with links verified by binding, digest and wire bytes, and rechecks the lease before it switches the pin and completes the job. A failed check rolls the whole unit back.
6. `fail(c,claim,now): Option[Instant]` returns a current claim to `Queued` with earliest retry `now + RetrievalUnit.retryDelay(attempt)` = `min(RetryBase·2^(attempt−1), RetryCap)` (2 s, 5 min) and returns that time; `None` when the claim is no longer current. No attempt count is terminal.

There is no exactly-once provider call promise: response-before-commit crashes can repeat a call. Source/profile/fence/lease checks prevent stale publication. Old publication survives source/profile rebuild until complete replacement. Profile identity includes corpus policy: same vector space is NOT implicit policy compatibility; a new policy cannot serve old-policy snippets. Readiness is declared, not refused: semantic/hybrid rank only publications of the active profile and report the in-scope sources without one as `RetrievalPage.pending`. Explicit same-version restoration after remove enqueues a fresh generation.

Page limits must be positive; the caller owns its API/configuration ceiling. The
adapter binds the requested limit without imposing another page ceiling; ANN
candidate windows remain independently bounded.

`search(c,query,vector: Option[List[Double]])` uses lexical HEAD exact/unbounded scope or exact profile+embedding-space matched published semantic/hybrid candidates (1000/leg), original-vector exact cosine rerank, RRF k60 and deterministic best-chunk entity grouping. The semantic leg keeps each source's best chunk in a window of at most 1000 sources. A namespace with at most `PostgresCandidatePolicy.exactScanChunks` (20000) published chunks, counted per query with a bound of threshold+1, ranks that leg by an exact scan over the authorization join: the window is the nearest 1000 sources and semantic results equal the exact ranking. In controlled stores the count includes only in-scope publications; with a large, mostly hidden corpus, reaching the bound may require examining more rows. The count reads no vector. In a store that controls indexing it is the query's scope; in a store that does not, a legacy query counts the whole namespace. A chunk of a profile has the profile's dimensions: `accept` refuses a vector of another size for a job of the profile, `publish` writes a job's accepted vectors under that profile, and nothing else writes the two tables (no constraint of a table says it). Above it a Direct handle walks the entries graph ("What a search reads") and keeps the distinct sources among the first 4000 chunks it expands (`candidatesPerLeg` × `PostgresCandidatePolicy.annChunksPerCandidate`), so sources with more near chunks than that can still fill the read. The walk can visit more entries tied at its last halfvec distance: the chunk cut is made across all of them by source key and ordinal, never by entry id. Among the fetched chunks, **original-vector cosine distance** selects both the nearest chunk per source and the nearest sources for the vector window; a halfvec tie cannot discard a nearer fetched chunk at either cut. The leg is approximate. The entries graph holds one node for each distinct stored vector of a namespace, profile and space, so a group of equal vectors no longer fills it. The old chunk graph held one node for each chunk and missed chunks inserted after a group of more than ~320 identical vectors (over 32 HNSW elements of 10 rows, whose neighbour lists then hold only each other). Traversal of the entries graph can still end short or miss near neighbours. A query's id prefixes (`RetrievalQuery.under`, a hint for a store that can read less with it) are ignored: the statement of a query is the same with them, whatever they hold. `visible(c,query,id)` supports fresh-transaction delivery-time reauthorization; never relabel pinned hits with new source metadata. The principal/equality path uses its original bound statements; see below for other scopes. A vector (a query's, and an accepted one) is bound without a declared type (`Jdbc.VectorText`, `setObject(…, Types.OTHER)`), so the server gives its parameter the type `vector` from the statement's cast `?::vector` when it parses the statement and reads the text once for an execution. Bound as a string, which the driver declares character varying, the cast converted the text wherever it was evaluated, and in a generic plan that was every row of the exact scan. The server may take a generic plan from the sixth execution of a statement it holds prepared. The driver sends a statement by name from the fifth execution of its text on a connection, and the engine's reset drops the server's prepared statements each time a connection is borrowed. So on a connection on which the text was executed at least four times before the unit of work, the unit's first execution is of a named statement and the sixth execution in the unit is the server's sixth; on a connection with fewer, it comes later by the executions the driver still makes unnamed (after one earlier execution, at the unit's ninth) (`HeldStatementTest` reads the parameters' types; measured in `haystack/server/README.md`, "The unified search on PostgreSQL"). No caller SQL fragments. Model absence (`NotConfigured`) and a missing query vector (`EmbeddingFailed`) are typed unavailable, not fallback; `ponygirls.retrieval.QueryVector(embedding,mode,text)` (`shared/model-http`) computes the query vector and maps a provider failure to `EmbeddingFailed`.

The worker is `ponygirls.retrieval.IndexingWorker` of `shared/model-http`, which knows the port only: a service gives it `index.units(transactions)`. It never holds a transaction open during provider calls. Its poll is the store's own claim, `RetrievalStore.claim(leaseSeconds,now)`, which on PostgreSQL is the unit that claims and nothing else: one transaction with the statements of step 1, and no look before it. A transaction that finds nothing due is one `SELECT` that locks nothing and writes nothing, and the claim's statements pass over the rows another transaction holds (`SKIP LOCKED`), so there is nothing for a look to save. The statements and the transactions of the worker's poll and of a claim are what they were before the store had the call (a statement trace of slice R4, and `PostgresRetrievalContractTest`'s case of the one transaction).

## Scope and admission

Migration v7 installs empty owner bindings, enabled accounts and group memberships, with no backfill or chunk rebuild. Accounts and groups are raw UTF-8 bytes, including NUL. Hash exclusion makes identical facts idempotent and compares the full key on hash collisions. Lookup indexes on namespace and SHA-256 also recheck the full bytes. The first pair per key stays in `pony_retrieval_attributes`; the inherited `pony_retrieval_extra_attributes` holds the other pairs by source, key and ordinal. Both are read through the parent, including by the unchanged principal/equality SQL. Values are raw `bytea`, not part of a btree key. Duplicate pairs are refused under the same projection protocol and source lock as a metadata replacement.

- **`put` / `putAll` / `outstanding`:** `put` replaces all raw pairs, audience and the optional owner binding under the source lock, separately from indexing contributors. `putAll` applies projections in order; each write is sized by that projection, not by what its owner shares. `outstanding` compares raw pairs as sets and compares the binding, not account facts; malformed projections are reported for replay. `describe` validates even on misses, locks one live head, checks its version and replaces only the named metadata. It affects eligibility and expiry checks for queued or held work without writing jobs, chunks, or publication identity. Remove hides the head; purge also deletes its pairs and binding.
- **`setAdmissionEnabled` / `setAdmissionMembership`:** one namespace-local fact per call. Disabled (including unknown) accounts do not share or receive; disabling does not remove existing memberships. No source, job or publication is touched.
- **`search`:** a reader joins through its own enabled account and the indexed group and owner relations (including self); it does not use audience labels or send owner IDs to SQL. No owner-count cap applies. Explicit ID sets are bound as one relation, make the vector scan exact, and supersede the ignored prefix hint. Range predicates compare unsigned bytes and require both bounds on the same pair; a compiled Boolean DAG tests each atom and shared instruction once per scoped source, with negation on references. The page statement shares its scoped metadata among both ranking legs and pending, including when a publication is older than its head. For reader and Boolean/range searches, the bounded adaptive count and whichever scan it selects run in the page statement, so a group revocation cannot leave a small corpus on the capped ANN path. Legacy principal/equality queries keep their separate probe and original statements. Exact reader search probes chunks by admitted source or generation. As before, only candidate/output windows are bounded; wide groups, broad filters or negation can read all admitted metadata and chunks.
- **`visible` (both forms):** a statement tests the named source's current scope (probing its binding, accounts and shared edges for a reader) and the existing publication/consent and pinning rules. It does not rank or inspect chunk text.
- **`values` / `facets`:** count distinct admitted source/value pairs, including heads without chunks. `Publications` checks installed generation and live contributor consent in the same snapshot, without active-profile compatibility. PostgreSQL groups by raw value, seeks by the full cursor key and limits in SQL; substring containment uses PostgreSQL 18's Unicode 16 `pg_unicode_fast` full lowercase, splitting at NUL to preserve contextual folding. A facet call groups all requested keys together and selects each field's top counts. The page or combined facet selection is limited to 300 rows, not 300 input pairs. Unrestricted reads use one statement. An admitted read opens a transaction-local, non-holdable cursor, fetches only the aggregate JSON byte charge before invoking the caller, then fetches the exact measured rows from that cursor's snapshot. It tightens statement timeouts to the remaining call deadline (at PostgreSQL's millisecond resolution), never loosening a stricter one; it restores the prior setting on success. A rejected call delivers no page. All reads see earlier writes in the caller's transaction.

## Ranking and membership

These T3 reads do not change `search`, and require no migration. By default each selects in one non-holdable PostgreSQL cursor opened on the caller's connection. The lexical-rule gate, T2 scope (including earlier writes), live consent of the selected version's owners, cuts, totals and refs all share that cursor's snapshot. A ref names the selected head version or the installed version and install pin, with its ordinal and chunk id; it has no body or provenance. The returned refs retain the selection, not authority to deliver it. After the snapshot is lost, the caller must revalidate exact identity/incarnation and admission and hydrate atomically, or refuse (see `T3.md`); a later READ COMMITTED statement does not share the cursor's view.

- **`rank`:** Lexical applies exact positional predicates to admitted current head pieces, including parked heads that now have consent. `BoundedPieces` checks the 200,000-match threshold in SQL and, above it, scores only the first eight matches per source without changing the exact source total. By default Semantic scans all admitted pieces of compatible installations, accumulating cosine on the stored float32 components in binary64, then takes the exact chunk or source cut (normally 1,000). On the exact path Completed checks for any unreadable required vector in the same piece scan, before exclusions; there is no separate counting statement or retry. Hybrid adds a word chunk cut over the requested installed reach: positive credit for `AllMatches`, or an exact probe up to 10,001 matches including zero credit for `BoundedPieces` (no independent word candidates at 10,001). Compatible word-only picks use their distance from the scan. The union removes explicit chunk exclusions without refilling, then numbers the surviving ranks and computes binary64 reciprocal fusion. SQL returns only the selected source page or whole window, retained evidence (one or two refs per source), and source/leg totals. Every exact cut uses the requested binary source key, tie ordinal and chunk id for ties; opted-in ANN uses those keys to rank its retained window.
- **`members`:** evaluates the combined scope/clause filter DAG once per source. Backed by the stored term-key prefilters where selective, it checks exact terms/phrases in individual pieces and takes the lowest ordinal per satisfied clause. A head-wide veto or an installed piece veto applies only to its own clause. There is no vector read, candidate window or compatibility restriction. SQL orders the witnesses by source key and clause; the adapter keeps only one source group across fetches and passes complete groups to the accumulating callback in order.

Exact Manifest vector rank materializes the admitted installations once (current scope, consent, and profile/space compatibility). It joins their exact namespace and install keys to the flat ranges, then reads bounded origin slots by namespace and part. It ranks the translated logical ordinal of the current install, not the origin slot. The vector cut carries its references forward without reopening heads through the general chunk view; word evaluation and explicit exclusions read shortlisted payload by exact physical key. Completed still compares the number of resolved logical rows against the sum of the compatible installations' declared counts, so a missing piece anywhere in the admitted universe is not an empty or short answer. Join choice is left to PostgreSQL: a selective scope can seek ranges and slots without scanning the origin table. Ordinary `search`, lexical-only rank, and maintenance use their existing paths.

An internal `RankRequest.restriction` intersects the admitted sources, including any explicit `among`,
for the whole rank. The ID batches bind one relation on the caller's connection; each count, scan and
Hybrid word probe sees the same restriction before cutting candidates. Present-empty selects no sources.
Unlike `among`, the internal IDs have no 1,000-ID bound and do not request an exact scan.

**Opt-in Manifest completion.** `PostgresRetrieval.manifest(..., ManifestRankScan.Approximate)` selects the
multi-statement path only for semantic/Hybrid `Completed` rank without explicit `among`. It requires the caller's
existing REPEATABLE READ or SERIALIZABLE transaction (including any earlier writes); READ COMMITTED refuses
`config`, not a fallback. Explicit `among`, lexical rank and BestEffort keep
the single-statement exact path, also under READ COMMITTED. No new transaction, connection or write is needed.

HNSW scans entries with one row per byte-identical **stored** vector in a namespace, profile and space.
Equal texts with different stored bytes do not share an entry. Each hit expands through the piece references
and ranges to current T2-scoped, consenting, profile-and-space-compatible installs; an entry grants no
admission. The cut counts **logical slots**, not entries, including translated carries and fan-out to multiple
installs. Retained install-token/ordinal pairs are batched with the existing input bindings, checked for unique
slots within their declared ranges, and reranked by the same binary64 distances from the inline stored vectors
as exact rank. An unreadable selected vector is incomplete. ANN does not check payload outside its window;
installation seal and maintenance readback verify the full stored version. Exact rank still checks all admitted pieces.

Every opted-in request counts the admitted installs' declared logical slots up to `max(20,001, legSize + 1)`
before scanning vectors, with or without attribute filters. The count sums install metadata; it neither
expands slots nor reads their payload. At 20,000 or below it scans exactly without checking the index.
Above 20,000 one catalog statement in the caller's snapshot checks the required dimension's index before
ANN. Anything but `Ready` refuses `config` and names the index; it does not scan in its place. With a
ready index it runs ANN and retries once only if short.
First-pass budgets are 200,000 scan tuples and 4 × `work_mem`; the retry uses 1,000,000 and 64 ×, with the same
`ef_search=1000` and strict iterative order. Its statement timeout is at most 5 s, the caller's remaining time
and the connection's stricter timeout. Settings are restored on success; a failed retry rolls back its own
savepoint. The entire opted-in call also has a savepoint, so a failed count, scan or final selection
leaves earlier caller writes intact. Failure to restore abandons the caller transaction. A retry timeout or short final leg is
`unavailable/incomplete` unless the caller's deadline has elapsed. Completion guarantees exactly
`min(legSize, admitted logical pieces)` **before** exclusions, fusion, grouping and paging, not ANN recall.
Neither exclusions nor words refill the vector leg.

The four-argument Manifest factory still defaults to exact. To opt into selective exact and exact rescue,
construct a separate handle, for example
`PostgresRetrieval.manifest(namespace, profile, legSize, indexing, ManifestCompletionBudget(125000, 500000))`.
This changes only the opted-in handle's Completed Manifest rank; ordinary search and the scan-enum factory
retain their existing behaviour. The selective threshold cannot be below the existing counted-exact threshold,
and the rescue threshold must be at least as large as the selective threshold. The budget counts declared
compatible logical slots in the same restricted and admitted population used by both cuts, once up to
`1 + max(legSize, exactRescueSlots)`.
Through the inclusive selective threshold it ranks exactly without checking the index. Above it a ready
index is required. A complete first or wider cut is rescored normally, even above the rescue threshold.
After a short wider cut or a wider DECLARE/FETCH cancelled after spending its armed statement timeout, the
adapter discards both pick sets and runs the full exact rank only through the inclusive rescue threshold.
It restores both scan scopes first and spends only the original read deadline's remaining time. An earlier
operator cancellation propagates after rewind; cursor cleanup or failed recovery never starts rescue.
PostgreSQL uses SQLSTATE `57014` for both timers and operator cancellation. If a cancel arrives after the
armed interval has elapsed on the client clock but before the server timer fires, it is indistinguishable and
is treated as a timeout. No diagnostic text is matched. A short exact result or missing required vector is a
whole `unavailable/incomplete` refusal, not a smaller page. The caller still supplies the request deadline.

To measure this intersection, run `retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestRankRestrictionMeasurement`
on a fresh local `chronicle` test database with the Chronicle ownership marker (`CHRONICLE_TEST_JDBC` and
`PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT`).
The runner pairs both handles on one synthetic corpus. The one-head sample includes a 20,001-slot install;
`small` instead selects one singleton. `plans=true` records the actual bound cursor plans in the server log
with `auto_explain`; `plans=false` reports elapsed times without that instrumentation.

On the same kind of fresh owned database, `retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestCompletionMeasurement`
compares the default, old Approximate and budgeted handles over 256 half-rounded stored components. An optional
piece count (20,000, 125,000 or 500,000) selects that row of the matrix. It logs unforced cursor estimates,
executed plans and buffers (`server.log`), phase times, refusals and synthetic witness overlap. It removes
each plant after its cell. The 20,000- and 125,000-slot cells completed on the budgeted counted-exact route;
short and timed-out wider-pass rescue was exercised in the owned integration fixture. On the 500,000-slot
unrestricted plant, at a one-minute host load of 89–109, the unchanged exact query and first ANN pass both
exhausted the 30 s allowance and refused `unavailable/deadline-exceeded`. Neither widening nor rescue started.
The thresholds select routes, not a latency guarantee or a plan speedup. Neither the timing nor the synthetic
overlap establishes production ANN recall.

Completeness is checked before exclusions and grouping, not by comparing final page lengths. In the 125,000-slot
cell restricted to 5,000 IDs, the old ANN and budgeted exact routes both filled their 1,000-slot legs in one
repeatable snapshot, but grouped into 907 and 901 sources respectively (worktree evidence:
`.local/evidence-plans/measure-large.WCPYst/125000_5000/run.log`). A deep page follows the exact window on the exact
route; its length is not tied to ANN's groups. That deep page was not separately measured.

### Paired Manifest rank plan measurement (after the completion change)

**At 500,000 unrestricted logical slots the exact handle still did not answer within 30 s on this host.**
Both statements refused `unavailable/deadline-exceeded`; one-minute load was 83.6→75.7 for the frozen exact
statement and 75.7→66.6 for its replacement. No serving bound, routing threshold, setting or refusal changed.

Seconds below: **frozen→changed**, first pair / warm repeat. Measurements used PostgreSQL 18.7, pgvector 0.8.7,
4 MiB `work_mem`, a 1,000-slot leg, and the 256-coordinate half-rounded completion plant. Each pair used the same
repeatable snapshot and physical graph. The first pair ran after planting and analyzing, frozen first, with shared
caches and no cache eviction; these are not independent disk-cold timings. Setup and timed plan executions are
excluded. At 20,000 slots both approximate handles counted then ranked exactly. At 125,000 the enum handle counted,
scanned and finished; the budgeted handle counted then ranked exactly. `D` = deadline, `—` = not run. Group counts
are for the changed serving page (all successful legs had 1,000 pre-veto slots). ID count 0 denotes unrestricted.

| Slots / IDs | Default exact | Enum Approximate | Budgeted | Groups: exact / enum / budget | Load range | Decomposed ref: seconds / graph entries |
|---|---|---|---|---|---|---|
| 20k / 0 | 2.14→1.47 / 1.81→1.32 | 2.79→1.76 / 2.32→1.97 | 2.36→1.87 / 2.25→1.77 | 1000 / 1000 / 1000 | 73–82 | 3.93 / 1000 |
| 20k / 1 | 1.64→0.70 / 1.28→1.38 | 1.37→0.76 / 1.60→0.71 | 1.48→0.71 / 1.47→0.64 | 1 / 1 / 1 | 78–86 | 0.57 / 3048 |
| 20k / 100 | 2.26→0.76 / 1.22→0.73 | 1.35→0.79 / 1.65→0.90 | 1.44→0.90 / 1.42→0.84 | 100 / 100 / 100 | 86–89 | 0.62 / 3048 |
| 20k / 5000 | 1.70→1.05 / 1.81→1.42 | 1.49→1.38 / 1.55→1.22 | 1.64→1.28 / 1.48→1.26 | 919 / 919 / 919 | 88–94 | 1.85 / 3048 |
| 20k / 24506 | 3.66→3.19 / 4.66→4.34 | 4.62→4.54 / 6.47→6.39 | 5.20→4.29 / 6.22→4.90 | 1000 / 1000 / 1000 | 97–127 | 6.75 / 3048 |
| 125k / 0 | 15.13→11.43 / 15.78→14.04 | 12.90→2.30 / 12.13→2.18 | 13.84→14.03 / 14.77→12.96 | 988 / 987 / 988 | 72–87 | 5.13 / 1000 |
| 125k / 1 | 13.02→8.59 / 12.87→7.75 | 0.55→0.57 / 0.45→0.69 | 14.81→12.54 / 9.96→6.99 | 1 / 1 / 1 | 84–103 | 0.72 / 3048 |
| 125k / 100 | 13.20→12.12 / 10.46→7.21 | 0.71→0.46 / 0.45→0.42 | 13.05→11.56 / 11.01→7.28 | 100 / 100 / 100 | 61–79 | 0.78 / 3048 |
| 125k / 5000 | 17.19→14.15 / 10.99→8.50 | 6.06→1.35 / 4.12→1.11 | 13.86→9.31 / 14.33→8.78 | 901 / 903 / 901 | 70–150 | 1.55 / 3048 |
| 125k / 24506 | 9.25→7.80 / 9.25→6.84 | D→2.55 / D→5.69 | 8.59→6.89 / 12.42→9.26 | 988 / 987 / 988 | 52–71 | 6.41 / 3048 |
| 500k / 0 | D→D / — | — | — | — | 67–84 | 5.22 / 1000 |

At 125,000 unrestricted slots the exact statement formerly expanded 256 coordinate rows 125,000 times. It now
computes the query sum of squares once and accumulates the inline dot product and squared norm in coordinate
order using scalar binary64 additions. In the paired ANN plans, 3,830 reverse references used to scan 24,506
admitted keys each, followed by two more scans per emitted-group reference. Now the count probes one membership
hash; emission joins the positive-quota slots to the admitted keys once and orders them within each entry.

Ordered picks and whole `Ranked` values (including distance and score bits) matched the frozen statements where
those statements completed. At 125k / 24506 the comparison with the frozen ANN statement is **unmeasured: the
frozen statement returned no page within either bound** (30 s serving, 180 s SQL-only diagnostic). On a fresh
plant, its replacement's 1,000 picks matched a decomposed reference: an unrestricted distance-ordered graph walk,
logical slot expansion and inline ordering, then the first 1,000 rows allowed by a separately read token set.
This reference matched the frozen picks, including distance bits, on all nine smaller/completing cells first.
At 500k / 0, separate SQL diagnostics returned the same ordered picks and bit-equal exact and ANN pages as the
frozen statements. The ANN pick statements took 1.01 s changed vs 64.79 s frozen; the decomposed reference
also matched. These are **not** completed 30 s serving requests.

The cancelled 500k exact request produced no final plan and had no allowance left. Its separately bounded full
exact profile on the same plant took 42.26 s: about 0.55 s admission and ranges, 1.47 s piece seeks, 19.5 s
ordered arithmetic (0.039 ms × 500k), 1.09 s other universe production; then 19.09 s additional at the first
materialized-universe scan (88,906 KiB on disk, not necessarily 19.09 s of disk I/O), 0.32 s top-N, checks and
page assembly, and 0.24 s client overhead. Isolated censuses without/with the inline calculation took 8.50/43.46 s.
**COMPUTED, not measured:** linear interpolation of the unrestricted full exact profiles (12.38 s at 125k,
42.26 s at 500k) puts the 30 s crossing at about **346,000 slots**. This is neither a limit nor a guarantee.
**PROPOSAL for a later unit, not implemented:** score byte-identical inline values once, never trusting an ANN
entry for exact truth, and stream completeness counts and a bounded top-N over narrower logical references
instead of spooling the whole universe. Both changes would need their own page and plan comparisons.

The 500k exact deadline stopped the sweep: no warm or other 500k serving reads, short/timeout injections,
restricted 500k cells or unrestricted 2M plant. Production's 7,335,236 published pieces and real-embedding ANN
recall were not measured. Worktree evidence and per-cell commands: `.local/paired/README`, `requests.tsv`,
`reference.tsv`, and the corresponding `.local/runs/` cursor plans and phase logs.

### Operating the Manifest vector index

The entries graph avoids indexing a large group of byte-identical stored vectors as separate HNSW nodes. For
example, in Chronicle's deployed `text` form, equal texts of one owner supply identical stored vectors. Distinct
vectors can still round to the same normalized halfvec key, and graph traversal can still end short or miss near
neighbours; the wider retry does not guarantee completion or recall.

After filling the shared index, build and analyze the entries index for the deployment dimension, then check
`Ready` and the real cursor plan before opting in. The adapter does not execute this DDL in migrations,
initialization or reads. One index serves **all Manifest namespaces of that dimension** in the resolved entries
schema; a Direct handle on `Adaptive` reads the same index for its broad branch (below). Use the application's search path for pgvector and resolve the schema of
`pony_retrieval_mf_ann_entries`. `ManifestAnnIndex.name(dimensions)`, `buildSql(dimensions)`,
`analyzeSql` and `dropSql(connection, dimensions)` supply the names and commands. For 768 dimensions
(substitute the resolved `<schema>`):

```sql
CREATE INDEX CONCURRENTLY IF NOT EXISTS pony_retrieval_mf_ann_hnsw_768
  ON <schema>.pony_retrieval_mf_ann_entries USING hnsw
  ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops)
  WHERE vector_dims(embedding) = 768;
ANALYZE <schema>.pony_retrieval_mf_ann_entries;
```

Run concurrent DDL outside transaction blocks. A concurrent build permits ordinary writes but can wait on
open transactions, and its graph build needs memory and I/O. Size `maintenance_work_mem` for the index
build, allowing for the host's other work. `ManifestAnnIndex.state(connection, dimensions)` checks the catalog
in the caller's snapshot. `Absent` means no index object of the expected name in the resolved entries schema
(or no entries relation); build it. `Foreign` means that name belongs to another relation or definition; resolve
the conflict, without dropping a foreign object. `Invalid` means the right index is not valid, ready and live;
a canceled build can leave it this way and `IF NOT EXISTS` does not repair it. Once the build has stopped,
drop it, rebuild, analyze and check for `Ready` from a fresh session. The drop command resolves the entries
schema and qualifies the index name:

```sql
DROP INDEX CONCURRENTLY IF EXISTS <schema>.pony_retrieval_mf_ann_hnsw_768;
```

`Pending` means the valid index has `pg_index.indcheckxmin` set and its catalog row's `xmin` does not precede
the snapshot xmin. A plain `CREATE INDEX` or `REINDEX` over broken HOT chains can set this flag, not the
concurrent build above. Wait for older transactions to end and open a fresh transaction; do not rebuild. A
flagged catalog row more than about two billion transactions old can report `Pending` even where the planner
uses the index (the check compares raw `xmin`, where the planner treats a frozen row as older than all snapshots).
Disable opt-in and drain active approximate reads before changing an index in service.
`Ready` is a catalog check, not a guarantee of planner choice; inspect the full guarded cursor. For scans, set
the database role's `work_mem` to match deployment. Raising the tuple limit alone does not raise the memory limit.

The retired `pony_retrieval_mf_hnsw_<dimensions>` on pieces neither satisfies nor blocks this gate. After old
readers are drained, verify the old name, schema, table and definition in the catalog before manually running
`DROP INDEX CONCURRENTLY IF EXISTS <schema>.pony_retrieval_mf_hnsw_768` (example for 768 dimensions).
Never drop a foreign object. The adapter does not remove either index automatically. Entry collection checks
all physical references, including held and carried pieces, under a namespace gate. Unreferenced entries
are reclaimed when no writer holds the gate; queued checks remain visible in the collection backlog until then.

**Direct handles.** The Direct entry conversion builds no index, and no step of this library activates the read. Build
the index for a dimension only for a Direct profile of that dimension whose handle the owner has decided to run on
`Adaptive`; a store that stays on `Exact` needs none, and Blabber's handle stays on `Exact` whatever exists in its
database (hidden rows must not steer a walk). Provision as above: concurrently, outside a transaction, then
`ANALYZE`, then check `Ready` from the application's path and read the plan of an executed broad page and its answers
on an isolated copy, with a handle on `Adaptive`, before the owner changes any selector. The conversion has already
checked every stored link by binding, digest and wire bytes, and each publication checks its own; the schema requires a
link on every chunk. A page above the threshold on a dimension whose index is `Absent`, `Foreign`, `Invalid` or
`Pending` refuses with `config` and the state's remedy ("What a search reads"); there is no fallback. Do not rebuild
on `Pending`, do not drop a `Foreign` object, and do not drop a dimension's index because one namespace stopped using
it: Manifest and Direct namespaces of that dimension in the schema share it.

### Measuring Manifest rank

`retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestVectorIndexMeasurement load [corpus]`
bulk-loads a synthetic 768-dimension rank fixture and builds the Manifest index on a fresh owned cluster.
Use `CHRONICLE_TEST_JDBC` in the pinned Chronicle shell. `Random` (default) and `Clustered` have 200,704
pieces; `ClusteredMillion` has 999,992; `Threshold` has 20,188. Clustered pieces alternate among four centres
per session drawn from 2,048 deterministic centres, with independent hashed-coordinate noise at 15% amplitude.

Set `work_mem` on the fixture role in the owned database (for example `ALTER ROLE postgres IN DATABASE bench
SET work_mem = '64MB'`); each measurement checks `SHOW work_mem` in a fresh session against its explicit argument.

- `diagnose <existing-run-dir> <work_mem> <corpus> [session slot]` queries the unmodified fixture (default: session 1,
  slot 1).
  It compares bare HNSW entry IDs against exhaustive halfvec entry IDs of the same namespace and binding.
  It also replays the adapter cursor with the settings observed at its `DECLARE` and compares its admitted
  logical slots against the exhaustive admitted halfvec cut and the inline stored-vector cut. It checks final
  scores and grouped witnesses separately. The filtered scope admits the first 103 sessions; the bare scan
  does not know that filter. Plans are written to the run directory.
- `diagnose-planted <existing-run-dir> <work_mem> <corpus>` reuses the loaded graph, replacing 110 inline vectors and relinking the
  affected pieces to their own entries in a transaction that rolls back after the measurement. The query points along the first coordinate. Ten
  neighbours have cosines 0.99–0.90, 100 more grade from 0.89 to 0.75, and the exhaustive control verifies
  that the background is at or below 0.5. Some installs change pins and rotate the origin range, so their
  planted piece's logical ordinal differs from its stored slot. At most two plants share a source, matching
  the witness cap. Run unmodified diagnostics first, on the unchanged graph.
- `measure <existing-run-dir> <work_mem> <corpus>` retains the warm exact and opted-in timing breakdown for
  broad and selective reads, and records the first-pass row counts. A short pass probes the bounds independently
  outside timing. `measure-retry <existing-run-dir> <work_mem>` times a real wider pass by forcing only the
  first ANN SQL cut short in the random fixture.

#### Historical observations on the retired per-piece graph

These measurements predate the entries graph; they are not build-time, recall or latency evidence for it.
On the owned 200,704-piece clustered fixture (768 dimensions, PostgreSQL 18.7 / pgvector 0.8.7), the old
concurrent build took 24.632 s at `maintenance_work_mem=2GB` and `max_parallel_maintenance_workers=4`
(1-minute host load 32.13 → 31.64). `ANALYZE` on the pieces relation took 0.930 s (31.64 → 31.64).

**Warm timings on one 200,704-piece clustered graph.** For each scope and role setting, two warm-ups and
five timed reads per handle. The clustered query is session 1/slot 1. Times below are medians in milliseconds;
load is the range of sampled 1-minute host load during the set. The opted-in total includes the count and
index check when applicable; `Scan` is the first ANN pass or, below the cutoff, the counted exact pass.
The large scopes planned HNSW in both cursor and analyzed plans. A full window is not a recall claim.

`work_mem=4MB` (first-pass cap 16 MB):

| Scope (admitted pieces) | Exact | Opted-in | Count | Scan | Finish | First ANN stop | Host load |
|---|---:|---:|---:|---:|---:|---|---:|
| Broad (200,704) | 24,588.4 | 320.2 | 16.8 | 141.5 | 156.3 | Full (5/5) | 31.72–35.34 |
| Narrow (1,176) | 138.9 | 145.6 | 3.5 | 138.4 | — | Not sent | 30.75–31.86 |
| Filtered below (19,992) | 2,239.5 | 2,255.2 | 12.3 | 2,238.3 | — | Not sent | 29.36–30.75 |
| Filtered above (20,188) | 2,313.5 | 410.3 | 16.8 | 238.7 | 149.4 | Full (5/5) | 25.93–29.76 |

`work_mem=64MB` (first-pass cap 256 MB):

| Scope (admitted pieces) | Exact | Opted-in | Count | Scan | Finish | First ANN stop | Host load |
|---|---:|---:|---:|---:|---:|---|---:|
| Broad (200,704) | 22,429.6 | 311.6 | 16.5 | 136.3 | 149.6 | Full (5/5) | 23.09–35.47 |
| Narrow (1,176) | 154.6 | 160.4 | 3.6 | 150.1 | — | Not sent | 44.81 |
| Filtered below (19,992) | 2,250.0 | 2,378.5 | 12.1 | 2,356.5 | — | Not sent | 44.69–50.77 |
| Filtered above (20,188) | 2,342.0 | 476.3 | 18.4 | 277.9 | 160.8 | Full (5/5) | 49.53–54.69 |

No first pass stopped short at either memory setting: all ANN passes returned 1,000 slots with no wider pass;
the narrow and below-threshold scopes did not send ANN. The shared host's load varied between these sets, so
latency differences do not isolate the effect of `work_mem`.

**Where the neighbours went.** PostgreSQL 18.7 / pgvector 0.8.7, one build of each graph. The bare
statement and the actual adapter cursor both planned `pony_retrieval_mf_hnsw_768`. The ANN `DECLARE`s
used `ef_search=1000`, `strict_order`, `max_scan_tuples=200000`, `scan_mem_multiplier=4`, and `work_mem=4MB`.
Every first pass filled all 1,000 slots, so the retry budgets did not apply. This is not a short-window
failure: a full window can already be missing the right neighbourhood.

Each halfvec column below is the number found out of the corresponding exhaustive halfvec top 1,000:
physical for the bare scan (always unfiltered), admitted logical slots for the adapter and for the final
witnesses. The last column follows the **stored-vector** top ten of that row's scope through the three
layers. Exact rescoring kept the same picks and produced the distances attached to the final witnesses;
grouping can then hide some of those picks because each source emits at most two witnesses.

| Fixture and scope | Bare / 1,000 | Logical / 1,000 | Witness / 1,000 | Stored top ten: bare → logical → witness |
|---|---:|---:|---:|---|
| 200,704 random, broad | 309 | 309 | 303 | 7 → 7 → 7 |
| 200,704 random, filtered | 309 | 708 | 206 | 9 → 9 → 9 |
| 200,704 clustered, broad | 506 | 506 | 41 | 10 → 10 → 4 |
| 200,704 clustered, filtered | 506 | 278 | 20 | 10 → 10 → 2 |
| 999,992 clustered, session 1/slot 1, broad | 934 | 934 | 49 | 10 → 10 → 10 |
| 999,992 clustered, session 1/slot 1, filtered | 934 | 414 | 26 | 10 → 10 → 2 |
| 999,992 clustered, session 5/slot 1, broad | 0 | 0 | 0 | 0 → 0 → 0 |
| 999,992 clustered, session 5/slot 1, filtered | 0 | 9 | 2 | 0 → 0 → 0 |

The original million-piece query (session 1/slot 1) did **not** repeat the previous zero on the new graph.
A bare-scan sweep of sessions 1–16 and slots 0–3 missed the query piece itself in 10 of 64 queries.
Session 5/slot 1 was the first miss in that sweep. Its broad scan missed **all** of both exact top 1,000
sets. Its best retained stored-vector distance was 0.883, against 0 for the query piece and 0.020 for
rank ten. The closest pieces were not near-ties with the returned pieces. The loss is already in HNSW,
not the lateral admission join or conversion to halfvec: the exhaustive halfvec cut contained all ten
of the exact stored-vector neighbours for both million-piece queries.

Earlier single broad-query samples at `work_mem=4MB`, in milliseconds (1-minute host load at start/end in parentheses). The adapter
samples include the settings probe; the exact column is the ungrouped stored-vector cut.

| Fixture/query | Bare HNSW | Opted-in adapter | Exact cut |
|---|---:|---:|---:|
| 200,704 random | 226 (88/88) | 1,105 (88/88) | 44,461 (89/87) |
| 200,704 clustered | 41 (88/88) | 844 (88/88) | 45,477 (89/87) |
| 999,992 clustered, session 1/slot 1 | 22 (83/83) | 678 (83/83) | 164,387 (66/86) |
| 999,992 clustered, session 5/slot 1 | 20 (94/94) | 644 (94/94) | 157,259 (86/97) |

**Clear-margin probe.** Counts are strong / graded / carried (the 62 carried neighbours are a subset of
the 110). Broad and filtered counts agreed where both were run. When any plants were found, their
witness distances put them in the exact planted order.

| Pieces (clustered background) | Bare HNSW | Logical picks | Final witnesses |
|---|---|---|---|
| 20,188 (broad) | 10/10 · 100/100 · 62/62 | 10/10 · 100/100 · 62/62 | 10/10 · 100/100 · 62/62 |
| 200,704 (broad and filtered) | 0/10 · 0/100 · 0/62 | 0/10 · 0/100 · 0/62 | 0/10 · 0/100 · 0/62 |
| 999,992 (broad and filtered) | 10/10 · 100/100 · 62/62 | 10/10 · 100/100 · 62/62 | 10/10 · 100/100 · 62/62 |

At 200,704 even the broad window's best cosine was only 0.072, versus 0.99 for the best plant. Recall
was not monotone in corpus size. A margin constrains exact order, not whether the graph visits the
neighbourhood. These observations are not test thresholds or a reason to enable ANN. Before opting in,
measure recall and latency against exact rank on representative queries, scopes and index builds, and
choose the acceptable trade-off. The count, exact rescoring and short-window retry do not detect a
full window of distant neighbours.

`retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestRankAdmissionMeasurement load` loads an isolated fixture through the adapter. Use a fresh cluster you own, pointed to by `CHRONICLE_TEST_JDBC`, inside `nix develop .#chronicle`. On each revision, run the same main with `measure <existing-run-dir>` against the unchanged fixture for the broad and selective Reader queries, warm adapter timings and `EXPLAIN (ANALYZE, BUFFERS)` text. The plans and timings are observations, not test thresholds.

Each ranking or membership stream uses one `DECLARE`, one `FETCH FORWARD 1` per SQL row plus a final empty fetch, and `CLOSE`. Versions are opaque and row widths vary, so each fetch buffers at most one indivisible DataRow rather than guessing how many rows fit the caller's pgjdbc `maxResultBuffer`. That limit is the configured bytes of column payload (excluding DataRow framing), or disabled if unset. Before each fetch pgjdbc's `isValid(0)` sends an empty simple-protocol query to reset the driver's counter, which otherwise accumulates across extended executions. It leaves the cursor snapshot intact. One row exceeding the configured byte limit refuses `unavailable/capacity-exceeded`; total answer bytes are not a driver-buffer cap. The rank page bound is 1,000 sources or the widened request window, with at most two refs per source; membership has no total-row limit (up to 16 witnesses per group).

The T2 scope's Boolean expression and operands are indivisible and bind in `DECLARE`, not in independent batches. PostgreSQL's large-message ceiling is 1,073,741,823 bytes; preflight measures the encoded parameter payload with allowances for JDBC array/parameter framing and 256 bytes for the Bind envelope. The port limits filters to 64 leaves but does not bound raw attribute value bytes: for example, 64 distinct equality leaves each binding a 16 MiB ASCII value already exceed this ceiling even without framing. Such a scope refuses `unavailable/capacity-exceeded` before any statement. There is no smaller scope byte cap.

The explicit ids form one relation of batches of up to 64 keys and normally 1 MiB of encoded keys each (1,000 maximal ids amount to under 11 MB of base64url plus delimiters). Exclusions form disjunctive lexical programs grouped to an estimated 512 KiB each, with support for a larger indivisible clause. Membership uses an ordered union of at most 16 clause selections. Divisible inputs get up to 1 MiB of direct binds in addition to the measured scope; overflow is staged through the same JDBC binds in transaction-local parameters (up to 512 KiB of input per stage before encoding), then reassembled as typed values by the selection. Staging and its cleanup read no index rows, do not change the snapshot, and work in read-only transactions; no batch makes a cut on its own. PostgreSQL's <1 GiB per-value/DataRow representation and configured query resources (e.g. `temp_file_limit`, in KiB) still apply to indivisible values, rows and global SQL work. Physical read-size or configured capacity failures refuse `unavailable/capacity-exceeded`; actual unit failures otherwise keep their store classification.

`StoreDefault` keeps the connection's statement and lock limits. `Within` reads the original statement limit and sets it before each staging, declare, buffer reset and fetch operation to the smaller of the remaining time (rounded up to a millisecond) and the existing server limit, if any. Successful reads and client-side refusals close the cursor and restore settings; a SQL failure can abort the caller's transaction as usual. PostgreSQL cancels running statements at server interrupt points. It cannot stop JDBC/network work at the caller's deadline (the connection keeps its own socket bounds), client-side parameter preparation/decoding, a running fold callback, or cleanup. The adapter checks time after reads and at fold boundaries and reports deadline overrun before any late failure or answer.

## The index's state for the models' readings

`PostgresRetrieval.indexState(connection,now)` is the state of the index at an instant (`IndexState`: sources, embedded, pending, failed; `MemoryRetrieval.indexState` in `shared/retrieval-core` states the numbers), in the caller's transaction, and `PostgresRetrieval.probe(transactions,clock,deadline)` is the `IndexProbe` over it for a writer loop of the models' readings (`shared/model-http`). Neither is a call of the port.

- **One statement**, which reads one state and writes nothing: the namespace's sources that are eligible and not expired at `now`, whatever profile they were last projected for, each with the publication of its head's version under the profile (the join a semantic query's `pending` reads) and with the job of its head under the profile. It takes shared locks only.
- **Account control.** The accounts' preferences are asked once for each distinct set of owners among those sources and their publications (`IndexingPreferenceSql.allowsAllSql`, as every query and claim asks it), and the sets that are allowed are joined back to the rows. Asked once for each source the statement took 6.5 s for 100,000 sources. **Its cost follows the distinct sets of owners**, which can be more than the accounts (three accounts own sources together in up to seven sets) and are at most the sources and their publications. The other statement the review of this unit tried, the service's preferences read once and joined to the unnested sets, gave equal counts and fewer buffer reads with mixed times, and was not taken.
- **The probe's bound.** `probe` runs the statement in one transaction of `transactions`, whose statement timeout it tightens to `deadline` before the statement and never loosens (`ServerTimeout.tightenTransaction`): PostgreSQL cancels a statement that has run for `deadline`, and the probe fails as `transactions` fails for a cancelled statement. The bound counts from the statement's start, after a connection was got, and a wait for a lock is within it: a probe that a writer loop gave up can hold its connection for up to `deadline` after that. `config` for an index without a profile and for a deadline below a millisecond. A service whose probe is beyond its deadline for good has no figures of its index on the page and a line in its log each minute.
- **Measured** (a scratch PostgreSQL 18.7, 100,000 sources, nine of ten embedded, seven runs each of the statement in an open transaction, so without the wait for a connection; sequential scans of the three tables and two hash joins). With a thousand owners: 236 ms without account control (199 to 318) and 652 ms with it (607 to 928; 980 sets of owners asked of the preferences) at a load average of about 50, and 366 ms and 1,231 ms at a load of 92 to 125. The statement before its sources were counted whatever their profile took 207 ms and 589 ms at a load of 40 to 60, on a namespace where both do the same work. With an owner for each source: 5.1 s in both measurements (4.6 to 6.0), beyond a writer loop's wait of 5 s; the minute then has no reading of the index.

## The ledger of adopted manifests

`PostgresManifestLedger(table,namespace)` is the PostgreSQL implementation of the port `ponygirls.retrieval.ManifestLedger` (`shared/retrieval-core`): the manifests the index of the namespace was built with, in the order of their adoption, in a table that its caller names. `on(c): ManifestLedger` is the ledger inside the caller's transaction, as `PostgresRetrieval.on(c)` is the index: nothing in it begins or ends a transaction, and a connection in autocommit is `config`. `units(transactions: RetrievalTransactions): ManifestLedgerStore` is the ledger for code that runs units of work of its own, each unit one transaction of `transactions`. The namespace is the index's.

**The table is the caller's to name.** A service whose index is in the library's tables names the library's own, `PostgresManifestLedger.AdapterTable` (`pony_retrieval_manifests`, migration v4). A service with a schema and migrations of its own and none of the library's tables (Chronicle) creates a table in a migration of its own and names it: `PostgresManifestLedger.definition(table)` is the `CREATE TABLE` statement, for the library's name letter for letter the statement of migration v4, whose text is not built from it and stays as it is. The name is written into the ledger's statements and resolved by the connection's search path, so it is a plain identifier as the code writes one: lower-case ASCII letters, digits and underscores, no digit first, at most 63 bytes, else `config`, from the constructor and from `definition` alike. The name is not quoted: a reserved word of PostgreSQL passes this check and fails the first statement that names it, with PostgreSQL's own error; the name is a constant of the caller's code, never a value of a configuration. PostgreSQL reads an unquoted name without regard to case; one spelling is taken, so that a table has one name here and with it one lock. Ledgers of two tables hold nothing of each other: the PostgreSQL leg of the contract runs on the library's table and again on a table made from the definition in a schema that holds nothing else.

The table has a row for each adoption: `namespace` (its encoded key, as in every table of the library), `ordinal` (the adoption's place in their order, from 1; with the namespace the primary key), `id` (the manifest's id), `document` (`manifest.json.noSpaces`, as `text`), `source` (`reported` or `declared`) and `adopted_at` (`timestamptz`; the time cut to the microsecond before it is bound, because the driver would round it). Rows are added and never changed or deleted; `purge` of a source does not touch them.

**Before an index exists.** A service learns the profile of its index from the manifest it adopts, so it reads the ledger before it can construct a `PostgresRetrieval`. `PostgresRetrieval.migrate(c)` applies the library's migrations without an index and without a profile: the statements `initialize` brings the tables up to date with (the advisory lock, the `vector` extension, the checksummed rows of `pony_retrieval_migrations`), and no second mechanism; `initialize` runs the same statements at the same place as before. The start can read `current` as soon as the schema is migrated. Complete any offline lexical rebuild in its own transactions before the transaction that opens `new PostgresRetrieval(namespace,Some(profile of the adopted manifest),…)` with `initialize(c)` and records the adoption. Within that transaction the library's advisory lock still serializes profile registration and the ledger decision. A database that an earlier release initialized gets the table at its next start, by `migrate` or by `initialize` alike. `initialize` of an account-controlled index takes the preferences' lock before the library's; a start that calls `migrate` first and initializes such an index later takes them in the other order, so it calls `IndexingPreferenceSql.initialize(c)` before `migrate(c)` to keep one order in every transaction.

**Adoptions of one namespace of one table are made one after another.** `adopt` takes an advisory lock until the transaction ends, and reads the last adoption after it has the lock. **The lock's key:** it is PostgreSQL's advisory lock of two keys, `pg_advisory_xact_lock(71393726, hashtext(<table> || ':' || <namespace key>))`: the first key is `PostgresManifestLedger.AdoptionLockClass` for every ledger, the second the hash of the table's name, a colon and the namespace's key (the base64url form of its UTF-8 bytes, without padding; neither part holds a colon). A lock of one key, `pg_advisory_xact_lock(key)`, is in another key space of PostgreSQL and never meets it, whatever its number: the library's migration lock (71393722), the account library's locks (71393723, 71393724, and 64-bit hashes seeded with 71393723 and 71393725) and a service's fixed keys of that form (Chronicle's 71393721) are all of one key, and no other lock of two keys is taken by the libraries or the services today. In `pg_locks` a ledger's lock is `classid` 71393726, `objid` the hash and `objsubid` 2. Ledgers of different tables or namespaces have different texts and do not wait for each other, unless two texts hash to the same 32 bits: then an adoption of one waits for an adoption of the other to end, as it waits for one of its own namespace, and like every wait for a lock it can fail by the transaction's lock timeout if it lasts longer; the rows of the two stay apart. The lock is by the table's name, so tables of one name in two schemas of a database share their ledgers' locks in the same way. Under read committed, of two transactions that adopt manifests of one id the second waits, answers the first's adoption and writes nothing; of two that adopt manifests of different ids the second waits and is the later adoption. Under repeatable read or serializable a transaction that adopts after another committed an adoption it does not read fails by the primary key (SQLSTATE 23505) and nothing of it exists. `current` and `history` take no lock and wait for no transaction. A transaction that applies the migrations or initializes an index and adopts does the former first: the library's lock before the namespace's.

**Rows that the ledger did not write.** A row's document, id and source are what `adopt` writes or the row is a fault of the call that reads it; its time (`adopted_at`) is read as stored, because nothing is decided by it. Its document is a valid manifest (not: no JSON, another format, a value outside the manifest's bounds, a text beyond `EmbeddingManifest.MaxBytes`) and, letter for letter, the compact document of that manifest (`manifest.json.noSpaces` is the stored text): a text that a reader of JSON takes for the same manifest is no row of the ledger, as one that states a member twice (the reader keeps the last), holds a space, or has another order or escape. Its `id` is its document's id, and its `source` one of the two. The fault is an `IllegalStateException` ("retrieval invariant: a row of the manifest ledger …"), never a text of the row. The row is neither left out nor rewritten. `current` and `adopt` read the last row, `history` the rows it answers with: a service whose last row is such a row does not start until the row is corrected by hand.

The port's refusals of `adopt` (a manifest outside its bounds, a time outside `ManifestLedger.FirstTime` to `LastTime`) are raised before the lock is taken and before any statement.

## The models' readings

`PostgresModelReadings(tables,namespace)` is the PostgreSQL implementation of the port `ponygirls.retrieval.ModelReadings` (`shared/retrieval-core`, where the contract is stated): what a service's processes measured of their model calls and of their index, minute by minute, the settled hours, and the last reading of the index under each adoption. `on(c)` is the readings inside the caller's transaction; `units(transactions)` is a `ModelReadingsStore` (`shared/model-http`), each unit of work one transaction.

**The tables are the caller's to name**, as the ledger's is: `PostgresModelReadings.Tables(minutes,hours,adoptions)`, three plain identifiers that differ, else `config`. A service whose index is in the library's tables names the library's own, `PostgresModelReadings.AdapterTables` (`pony_retrieval_model_minutes`, `pony_retrieval_model_hours`, `pony_retrieval_model_adoptions`, migration v5). A service with a schema and migrations of its own (Chronicle) creates the three from `PostgresModelReadings.definition(tables)` in a migration of its own; for the library's names the definition is, letter for letter, the statements of migration v5.

- **Minutes**: `(namespace, minute, writer, series)` with `value`, `total`, `buckets` as a `Reading` has them. `record` looks for a row of the writer's minute and inserts the readings in one statement; a row stored in between is met by the key, and is `conflict` too. That is of a writer's calls made one after another: the store does not arbitrate two calls of one writer and minute that run at once, because a writer is one loop of one process.
- **Hours**: `(namespace, hour, series)`, each number of an `Aggregate` in a column of its own: `value` (a counter's sum, a histogram's observations, the last reading of a gauge of the store, the presence's seconds), `greatest` (a gauge's greatest reading), `minutes` (the presence's), `total` and `buckets` (a histogram's); a column that a series' kind does not use is 0 or empty. `settle` takes an advisory lock of two keys until the transaction ends (`PostgresModelReadings.SettleLockClass`, and `hashtext` of the hours' table's name, `:` and the namespace's key), looks for a row of the hour, and inserts what a read of the hour's sixty minutes as one point answers, which is one state of those minutes: of two transactions that settle one hour the second waits and writes nothing.
- **Adoptions**: `(namespace, id, adopted_at)` with the minute and the four numbers of the last reading of the index under that adoption: one statement, which replaces a row only by a reading of a later minute.
- **Reads** bring a range together in the database, a range in one statement of two parts: every series of each point, and the histograms' counts of each point place by place. One statement reads one state of the table at every isolation level, whoever began the transaction: every number of a `read`, of a `readHours` and of the hour a `settle` stores is of the same committed state, whatever another writer commits meanwhile, and a read takes no lock that a writer, a settling or an expiry waits for. (A transaction of repeatable read was not taken for it. The store does not begin its transactions, and PostgreSQL refuses a change of the isolation level once a transaction has made a query: the shared transaction engine's transactions within a deadline, and those with an extended timeout, begin with one (`JdbcTransactionEngine.limit`), and the connection of the first refuses the change itself (`GuardedConnection`). And a settling that waited for its lock would have taken its snapshot before the wait, and would not see the hour that the one before it stored.) Every row is checked in the statement that reads it (a series of the set, numbers within their bounds, the shape of its series' kind): one that the store did not write fails the call with an `IllegalStateException` ("retrieval invariant"), as does a sum beyond a `Long`.
- **An expiry** deletes whole minutes, or hours, a bounded number a call: those before its bound among the first 60 minutes from the oldest stored one (hours: 24), and answers whether one before the bound is left.
- **A unit that only reads** (`ModelReadingsStore.read(deadline)`) tightens the transaction's statement timeout to its deadline before its first read, so that the deadline is of each statement of the unit and not of the unit, and never loosens it (`ServerTimeout.tightenTransaction`); a deadline below a millisecond is `config`.

What the port refuses as `invalid` is refused before any statement; a connection in autocommit is `config`.

## Tests

The suites state the port's behaviour once and run it on every implementation: an abstract suite (`RetrievalContractTest`, `PublicationFenceTest`, `IndexingWorkerTest`, `IndexingPreferenceGateTest`, `PurgeTest`, `AuthorizedCandidateTest`, `SemanticWindowTest`, `ProjectedAgainTest`) with one class for each store. The abstract suites, `MemoryBackend` and what a case asks of a store are test sources of `shared/model-http` (`ponygirls.retrieval.contract`), which this module takes by a test-to-test dependency; here are the `Memory…` and the `Postgres…` classes, `PostgresBackend` and the PostgreSQL-only cases (`RetrievalBackends.scala` and the suites' files), and `shared/retrieval-clickhouse` has the `ClickHouse…` classes. A backend gives a case indexes over one set of rows (another profile, window or account control over the same namespace), the account preferences an account-controlled index reads, and the end of leases. The cases' queries and visibility checks run in units of work that only read, as a service's do; `RetrievalContractTest` states that such a unit answers as one that writes would and sees of a unit that runs beside it everything or nothing, and the bounds of `EpochSeconds`. `FailingStore` is a store that fails by itself at the call a case names, with a class of `StorageFailure`, refused (nothing of the unit exists; once, or for the units a case counts) or after its commit (an unknown outcome): `IndexingWorkerTest` states with it what the worker does for each class. A unit refused for another writer is made again within the attempt, charges the job no attempt and no back-off and does not send its batch again; a renewal refused so is made again beside the step in progress; a step refused again and again ends as `stale-claim` once the lease has ended, and otherwise after the worker's bound of repeats, under `conflict-with-writer`, as the return of a job does. A step refused in any other class ends the attempt with its back-off, and a unit that committed although the store could not tell is not made twice. A case that passes on one implementation and fails on another shows a defect of the contract or of an implementation: it is not weakened or special-cased.

The index's probe has `IndexProbeContract` (`ponygirls.retrieval.contract`) in the same manner: `PostgresIndexProbeContract` here. PostgreSQL only, in that class: the statement timeout the probe leaves in its transaction (tightened, never loosened), a statement that the database ends at the probe's deadline while another transaction holds the sources' table (in a schema of its own), and a source whose job's row is not there.

The ledger of adopted manifests has one suite of the same kind, `ManifestLedgerContractTest` (`ponygirls.retrieval.contract`), which asks of a backend only a ledger store of a namespace over the backend's durable rows (`LedgerBackend`): its in-memory class is beside it in `shared/model-http`, `PostgresManifestLedgerContractTest` is here. `PostgresManifestLedgerOwnTableContractTest` runs the same contract on a table of another name, created from `PostgresManifestLedger.definition` in a schema of its own that holds nothing else and is alone on the search path of its transactions. PostgreSQL only, in the first class: what a table's name may be, and that the definition for the library's name is the statement of migration v4; that ledgers of two tables, and of two namespaces of one, keep their own adoptions and, having different lock keys, do not wait for each other, with the lock each takes as `pg_locks` shows it; the table's rows; that a manifest of the current adoption's id writes nothing (the row's `xmin` and `ctid` stay, and the transaction is assigned no id); that more adoptions than a history may ask all keep their rows; the SHA-256 of each migration's text as literals, which the fixture of an earlier release records; a database of an earlier release at its next start; a start in one transaction of a database without the library's tables, and rolled back; two starts and two adoptions that wait for each other, by the locks PostgreSQL reports; repeatable read and serializable; rows that the ledger did not write.

The models' readings have `ModelReadingsContractTest` (`ponygirls.retrieval.contract`) in the same manner: `PostgresModelReadingsContractTest` on the library's tables and `PostgresModelReadingsOwnTablesContractTest` on three tables of other names in a schema of their own, both with an expiry of three minutes or hours a call. PostgreSQL only, in the first class: the tables' names and the definition against migration v5; a database of four migrations that gains the tables; the rows as stored, column by column; rows of an hour that the store did not write; the store's own bounds of an expiry; the statement timeout of a read, and a read cancelled when its deadline has passed and not before; two settlings of one hour, and a record met by the key. `PostgresModelsPlaneContract` runs the models' answer (`ModelsPlaneContract`, with the example answers) over the PostgreSQL readings.

What stays in the `Postgres…` classes, each with its reason there: the schema migrations and the profile registry's rows; a lease that ends while one publication statement runs; the rows of every table after a purge, read from the catalogue, and transactions that wait for each other's row locks; the HNSW index (the count that selects it, its use in the plan, its results as a second reader of the window cases) and PostgreSQL's own ranking of nearly equal distances; the adapter's default window; the codes of the JDBC runtime's failures in the worker's log; what PostgreSQL's indexes hold of a source id within the port's bound, and that a call refused for a longer one prepares no statement. `MemoryRetrieval`'s Scaladoc lists where the in-memory index differs (vector precision and approximate selection, concurrency, storage bounds).

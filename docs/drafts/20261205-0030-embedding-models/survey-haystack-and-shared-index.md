<!-- Survey report of a read-only agent, 2026-12-04, on main at 2cea0bd98. Statements are the agent's reading of the code; lines the design relies on were read again by the coordinator where the design says "checked". -->

# Haystack and the two shared index adapters: survey for the embedding-identity, dimension and dashboard design

## Summary

- Haystack's embedding identity is an operator assertion in `retrieval.embedding`. Its profile is `RetrievalProfile(endpoint.space, ProjectionPolicy.id)`, and nothing asks the endpoint what it serves.
- Haystack's store is selected by the key `storage` (PostgreSQL by default, or ClickHouse). Both adapters are account-controlled; PostgreSQL uses `SemanticScan.Adaptive(20000)`.
- A changed profile id is already handled at the next start: every item is projected again, each gets a new job under the new profile, and the worker embeds again. No refusal, no operator step.
- Until re-embedding finishes, a server on the new profile serves no old-profile vector: semantic and hybrid return only new publications and count the rest as `pending`. Lexical keeps working.
- PostgreSQL keeps vectors in two untyped `vector` columns (`pony_retrieval_accepted.embedding`, `pony_retrieval_chunks.embedding`). The dimension is fixed only in a per-dimension partial HNSW expression index `pony_retrieval_hnsw_d<d>` over `halfvec(<d>)`, created at `initialize`.
- ClickHouse keeps vectors in one staged table per dimension, `retrieval_vectors_<d>` (`Array(Float32)` with `CHECK length(embedding) = d`), no vector index, exact scan only.
- Garbage on PostgreSQL: old accepted vectors, generations, jobs, profile rows and old-dimension HNSW indexes are never deleted except by `purge`, which Haystack never calls. Old published chunks of a source go when that source is published again.
- Garbage on ClickHouse: nothing is collected. There is also no registry of profiles or descriptors; only the ids are stored.
- Telemetry: `EmbeddingTelemetry.noop` is passed. There is no status, metrics or indexing route, and nothing about models or timing is persisted. The only signals are the per-query `pending`, `GET /api/v1/capabilities` (a list of modes), three kinds of worker log lines, and a per-request JSON log line.
- Dashboard: React 19 with Vite, hash routes, generated Baboon codecs over JSON POST. Only the Search view shows modes and the `pending` notice. No model name, no indexing page, no chart code and no charting dependency in `haystack/web` or `shared/ui-web`.
- Documentation in four places says a model or profile change "requires explicit rebuild/cutover"; the code re-embeds by itself.
- Not run: this is a reading of the sources; no test or server was started.

## 1. Embedding configuration

**Keys and types.**

- `RetrievalConfig(policy: ProjectionPolicy, embedding: Option[EmbeddingEndpoint], maxConcurrent: Int, maxQueued: Int, batchSize: Int)` — `haystack/server/src/main/scala/haystack/Config.scala:14`.
- Section `retrieval`: `policy`, `includeMetadata`, `approvedFieldPrefixes`, `maxChunkBytes` become `ProjectionPolicy` (`Config.scala:103`).
- `retrieval.embedding` is nullable. Its members are `operationUrl`, `model`, `revision`, `dimensions`, `sendDimensions`, `documentPrefix`, `queryPrefix`, `normalization`, `credentialFile` (with `$CREDENTIALS_DIRECTORY/` expansion), `deadlineMs`, `maxResponseBytes`, `maxBatch`, `maxInputBytes`, `maxRequestBytes` (`Config.scala:104-106`). `embedding.foreach(_.validate())` follows at `:107`.
- Worker and admission keys: `maxConcurrent` 1..32, `maxQueued` 0..1024, `batchSize` 1..1024 (`Config.scala:108-109`).
- Cross-checks: `batch>e.maxBatch || policy.maxChunkBytes+documentPrefix bytes>e.maxInputBytes` fails (`Config.scala:110-111`).
- Not configurable: the lease (120 s) and poll interval (500 ms) are literals in `haystack/server/src/main/scala/haystack/retrieval/HaystackRetrieval.scala:112`.
- `EmbeddingEndpoint.validate()` checks the URL, the space, and `maxBatch` 1..1024, deadline ≤ 1 day, positive byte bounds (`shared/model-http/src/main/scala/ponygirls/retrieval/ModelHttp.scala:22-25`).
- `EmbeddingSpace.validate()` requires non-empty model and revision, 1..4000 dimensions, and `normalization=="cosine"` (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:41-45`, `:65-66`).

**Configuration to endpoint, space and profile.**

- `EmbeddingEndpoint.space` is `EmbeddingSpace(model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization)` (`ModelHttp.scala:21`).
- The profile is built in one place: `config.retrieval.embedding.map(e=>RetrievalProfile(e.space,config.retrieval.policy.id))` (`haystack/server/src/main/scala/haystack/Main.scala:171`).
- That profile is given to both storages (`Main.scala:133`, `:137`) and to `HaystackRetrieval` (`Main.scala:187`).
- Ids: the space id is the SHA-256 of `["embedding-space-v2",model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization]` (`Retrieval.scala:39-40`). The profile id is the SHA-256 of `["retrieval-profile-v1",space.id,policy]` (`Retrieval.scala:61`).

**The policy string.**

- The profile's `policy` is `ProjectionPolicy.id`, a 64-hex SHA-256 of `["haystack-projection-v2", name, includeMetadata, [approvedFieldPrefixes…], maxChunkBytes]` (`HaystackRetrieval.scala:22`).
- It encodes the operator's policy name, whether title, description and tags are projected, the approved RFC 6901 prefixes of `fields`, and the chunk byte bound (4..262144, `:21`).
- Chunking rule: split at code-point boundaries when the UTF-8 byte count would exceed `maxChunkBytes` (`HaystackRetrieval.scala:26-35`). The chunk id is the SHA-256 of `["haystack-chunk-id-v1",field,pointer,start]` (`:25`).
- The same policy id is in every source version: `s"${item.revision}/$id"` (`HaystackRetrieval.scala:64`).
- Default policy name is `"operator-approved-metadata-v1"` with `maxChunkBytes` 8192 (`nix/nixos/haystack.nix:242-245`; `haystack/docs/scala-config.example.json:22-25`).

**Nix.**

- `smind.services.haystack.retrieval.{policy,includeMetadata,approvedFieldPrefixes,maxChunkBytes,embedding,maxConcurrent=2,maxQueued=8,batchSize=4}` (`nix/nixos/haystack.nix:241-250`).
- `embedding` is `nix/lib/embedding-options.nix:4-22`: nullable submodule, `dimensions = ints.between 1 4000`, `normalization = enum ["cosine"]`.
- The home-manager variant has the same options (`nix/hm/agentic-services-server-options.nix:224-233`) and renders `retrieval = cfg.haystack.retrieval` (`nix/hm/agentic-services-server.nix:141`).
- The NixOS module rewrites `credentialFile` to `$CREDENTIALS_DIRECTORY/embedding-key` (`nix/nixos/haystack.nix:65`, `:73`).

**No embedding configured (lexical-only).**

- No client: `case None=>Resource.pure(None)` (`Main.scala:175-176`). No profile (`Main.scala:171`).
- `modes` is `List(Lexical)` unless both client and profile exist (`HaystackRetrieval.scala:100-101`). `GET /api/v1/capabilities` returns it (`haystack/server/src/main/scala/haystack/http/Wire.scala:35`).
- The worker never runs: `worker(events).fold(IO.never)(_.run)` (`HaystackRetrieval.scala:113`).
- `put` queues no job (`profile.foreach(p => enqueue(...))`, `shared/retrieval-postgres/src/main/scala/ponygirls/retrieval/postgres/PostgresRetrieval.scala:174`). `claim` is `profile.flatMap`, so None (`:263`).
- A semantic or hybrid request fails `unavailable` with `NotConfigured`, text "semantic retrieval is not configured; lexical-only capability" (`shared/model-http/src/main/scala/ponygirls/retrieval/QueryVector.scala:8-9`; `Retrieval.scala:10`; `PostgresRetrieval.scala:399`). It is served as HTTP 503 (`haystack/docs/api.md:119-127`).
- The checked-in example has `"embedding":null` (`haystack/docs/scala-config.example.json:26`).

## 2. Where vectors are stored (shared adapters)

### PostgreSQL (`shared/retrieval-postgres`)

**Tables** (schema v1, `PostgresRetrieval.scala:517-530`):

- Accepted vectors: `pony_retrieval_accepted(namespace text, job_id text, ordinal integer, digest text, embedding vector NOT NULL, PRIMARY KEY(namespace,job_id,ordinal))` (`:526`). Written by `INSERT INTO pony_retrieval_accepted VALUES(?,?,?,?,?::vector) ON CONFLICT DO NOTHING` (`:308`).
- Published vectors: `pony_retrieval_chunks(namespace, generation, source_id, id, chunk_id, ordinal, body bytea, provenance bytea, document tsvector, embedding vector NOT NULL, profile text NOT NULL, PRIMARY KEY(namespace,id))` (`:528`). Publication copies `a.embedding` from the accepted rows (`:331-333`).
- Both columns are `vector` without a dimension. No DDL column fixes a dimension.

**Where a dimension is fixed.** One expression index per dimension, created in `initialize` for the index's profile:

```
CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d ON pony_retrieval_chunks USING hnsw ((l2_normalize(embedding)::halfvec($d)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$d
```

- `PostgresRetrieval.scala:114-115`.
- Named by dimension only, not by profile or namespace. Two profiles of the same dimension, and every namespace in the database, share one HNSW graph; the query filters by `ch.namespace=? AND … ch.profile=?` (`:408`).
- The tables and v1–v3 migrations are static and checksummed in `pony_retrieval_migrations` (`:103-110`, `:543`). The only DDL generated per profile at `initialize` is this index.
- `initialize` also runs `CREATE EXTENSION IF NOT EXISTS vector` (`:102`) under `pg_advisory_xact_lock(71393722)` (`:101`).

**Ids beside vectors.**

- `pony_retrieval_chunks`: `namespace`, `generation`, `source_id`, `profile` (`:528`).
- `pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy bytea,owner_keys)` (`:527`, `:539`), written at publish with `p.id, p.space.id, bytes(p.policy)` (`:328-329`).
- `pony_retrieval_sources.target_profile` and `published` (the generation id) (`:519`).
- `pony_retrieval_jobs.profile` (`:525`).
- Accepted rows carry only `namespace`, `job_id`, `ordinal`, `digest`. The profile is reached through the job.
- No table has a creation or completion timestamp. Jobs have only `lease_until` and `not_before` (`:525`, `:533`).

**Coexistence of two dimensions.** Yes.

- The columns are untyped, and the index is partial per dimension.
- The ANN path carries `vector_dims(ch.embedding)=${p.space.dimensions} AND ch.profile=?` (`:408`).
- The exact path filters `ch.profile=?` in its WHERE (`:417`).
- `accept` validates each vector against the profile's dimension (`Vectors.sql(vector,p.space.dimensions)`, `:306`).

**Profile registry.**

- `pony_retrieval_profiles(namespace,id,space,descriptor text,policy bytea, PRIMARY KEY(namespace,id))` (`:518`).
- `initialize` inserts `(ns, p.id, p.space.id, p.space.json.noSpaces, bytes(p.policy)) ON CONFLICT DO NOTHING`, then requires `space=? AND descriptor=? AND policy=?` for that id, else `config` "immutable retrieval profile mismatch" (`:112-113`).
- Rows of other profiles are neither read nor removed.

**`EmbeddingSpace.verified`.**

- It accepts only an 8-element array whose head is `"embedding-space-v2"`, with non-empty model and revision, dimensions 1..4000, a boolean, `"cosine"`, and `hash(descriptor.noSpaces)==id`. Anything else is `unavailable` "embedding space descriptor is unverified" (`Retrieval.scala:48-57`).
- It is not called by the two adapters or by Haystack's main sources. Search: `\.verified\(|descriptor|space\.json` in `shared/*/src/main/**/*.scala` hits only `Retrieval.scala:48-55` and `PostgresRetrieval.scala:112-113,518`; `EmbeddingSpace\.verified` in `haystack/**/*.{scala,md,ts,sql}` hits only a comment at `haystack/scripts/check-legacy-free.sql:34` and a test fixture.
- The one main-source caller found is Chronicle (`chronicle/server/src/main/scala/chronicle/IndexProfiles.scala:72`).

**Retired v1 descriptor.**

- Nothing is refused by a descriptor check on PostgreSQL. The effect follows from id mismatch: a v1 descriptor hashes to another space id and so another profile id.
- The pinned behaviour is `shared/retrieval-postgres/src/test/scala/ponygirls/retrieval/postgres/RetrievalContractTest.scala:23-47`. With registry, source, job, generation and chunk rows rewritten to a v1 profile, `initialize` succeeds. Semantic search returns `(Nil, pending 1)`, lexical still finds the source, and `claim` returns None. After `put` and publish, the hit carries the configured profile. The v1 registry row is still there (`:46`).
- The operator script `haystack/scripts/check-legacy-free.sql:31-49` counts registry rows that are not structurally v2 and fails if any exist (`:59-64`).

### ClickHouse (`shared/retrieval-clickhouse`)

**Tables.**

- Vectors: `def vectors(dimensions: Int): StagedTable = StagedTable(s"retrieval_vectors_$dimensions", List(StagedColumn.Vector("embedding", dimensions)))` (`shared/retrieval-clickhouse/src/main/scala/ponygirls/retrieval/clickhouse/RetrievalRows.scala:37-38`).
- DDL from `StagedTable.create`: `namespace String, source String, stage String, ordinal UInt32, embedding Array(Float32), CONSTRAINT dimension CHECK length(embedding) = <d>`, `ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal)` (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:64-76`).
- The table allows dimensions 1..65536 (`Tables.scala:62`); the port allows 1..4000.
- No vector index ("No vector index: under a scope the server would not use it", `RetrievalRows.scala:37`; `Tables.scala:43`).
- One physical row set serves both accepted and published vectors. `accept` stages vectors under a fresh stage and writes a `retrieval.accepted` control row naming it (`RetrievalViews.scala:674-675`). A publication is one `retrieval.publication` row naming those stages; "nothing is copied" (`RetrievalViews.scala:700-702`).
- Components are stored single precision (`Singles.of`, `RetrievalViews.scala:13-21`).

**Naming and creation.**

- The index chooses its table from the profile's dimension: `profile.map(configured => Names.vectors(configured.space.dimensions))` (`ClickHouseRetrieval.scala:117`). `tables = List(Names.Chunks, Names.Parked) ++ vectors` (`:122`).
- The service creates them with `engine.createTables(retrieval.tables)`, which is `CREATE TABLE IF NOT EXISTS` per table (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:125-126`).
- Haystack calls it in `migrate` and again in `initializeProjection` (`haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala:80`, `:91`). The comment at `:86-87` says: "a storage opened with another profile than the one that migrated has a table of its own for its vectors".
- So the name is per dimension, not per profile. Two profiles of one dimension share a table.

**Ids beside vectors.**

- A vector row has `namespace`, `source`, `stage`, `ordinal` only.
- The profile and space are on control rows: publication `s2` = profile id, body `space` = space id (`RetrievalRows.scala:255-258`); job `s1` = profile id (`RetrievalRows.scala:160`); source body `target` = profile id (`RetrievalRows.scala:105-106`).

**Coexistence.** Yes: separate tables per dimension, and a ranked query reads only publications `WHERE s2 = {profile:String}` (`RetrievalStatements.scala:237`).

**Registry.** None. No row holds a descriptor, model name, revision or dimension. Search: `descriptor|space\.json` in `shared/*/src/main` has no hit under `retrieval-clickhouse`. `ClickHouseRetrieval.Kinds` lists `source, job, accepted, publication, due, layout` (`ClickHouseRetrieval.scala:226`). Consequently nothing about a v1 descriptor is checked or refused there.

## 3. What happens today when the configured embedding identity changes between two starts

A different model, revision, dimension, `sendDimensions` or prefix gives another space id and so another profile id (`Retrieval.scala:39-40`, `:61`; pinned by `RetrievalCoreTest.scala:5-10`). The corpus policy id is unchanged, so every source version (`revision/policyId`) and input digest is unchanged.

**Start sequence** (`Main.scala:33`, `:187-188`, `:203`): `migrate`, then stage `projection` (`storage.initializeProjection`), then bind, print `haystack: ready`, then the worker runs beside serving. The projection finishes before the server listens.

### PostgreSQL

1. **`initialize`.** `database.transaction(c=>shared.index.initialize(c)) *> loop(None)` (`haystack/server/src/main/scala/haystack/storage/postgres/PostgresItemRepository.scala:107`). It registers the new profile row and creates `pony_retrieval_hnsw_d<newD>` if absent (`PostgresRetrieval.scala:111-116`). It refuses nothing because other profiles exist.
2. **Re-projection.** Items are read in key order in batches of 128. Each item gets its own transaction under the item lock, with `HaystackRetrieval.reproject(shared.index.on(c), …)` (`PostgresItemRepository.scala:91-106`), which is `index.put(policy.project(item))` plus owner attribution (`HaystackRetrieval.scala:81-84`). PostgreSQL does not use `outstanding`; the adapter README says so (`shared/retrieval-postgres/README.md`, section "Account-controlled indexing").
3. **`put` under another profile queues a job for every source.** `val changed=old._1!=version || old._3!=target || old._4==0L || old._5.isEmpty` (`PostgresRetrieval.scala:156`). With `changed`, in the same transaction:
   - epoch+1, `target_profile` set to the new id, a new `head_generation` (`:165`);
   - unfinished jobs set to `Superseded` (`:166`);
   - head chunks deleted and reinserted with their `tsvector` (`:168-173`);
   - `enqueue(c,id,epoch,p.id)` (`:174`).
4. **Old publications meanwhile.** The rows stay: `put` does not touch `pony_retrieval_chunks`, `pony_retrieval_generations` or `sources.published`. A server on the new profile does not serve them. The ANN base predicate is

   ```
   ch.namespace=? AND vector_dims(ch.embedding)=${p.space.dimensions} AND ch.profile=? AND $authorized
   ```

   (`:408`). The exact scan has `WHERE ch.namespace=? AND ch.profile=? AND …` (`:417`). The hybrid lexical leg also reads published chunks under `$base` (`:422`). So semantic returns nothing for a not-yet-re-embedded source, and hybrid finds it neither by vector nor by words. Lexical mode reads `pony_retrieval_head_chunks` and is unaffected (`:387`).
5. **Keeping a new-model query vector away from old vectors.** Three guards:
   - the predicates above;
   - the query vector must have the profile's dimension (`Vectors.sql(vector…, p.space.dimensions)`, `:400`), else `invalid`;
   - Haystack's wire layer rejects a hit whose profile, space or policy is not the active one: `!hit.profile.contains(retrieval.profile.get.id) || !hit.embeddingSpace.contains(retrieval.profile.get.space.id) || publishedPolicy!=retrieval.policy.id` throws `Fault("unavailable","incompatible published profile")` (`Wire.scala:42`).
6. **`pending`.** In-scope sources with no publication of the head's version under the active profile:

   ```
   NOT EXISTS(SELECT 1 FROM pony_retrieval_generations g WHERE g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=? AND …)
   ```

   (`:402`). Right after a profile change it equals every in-scope allowed source, and falls as the worker publishes.
7. **The worker.** `claim` takes only jobs with `s.target_profile=?` and `j.profile=s.target_profile` (`:268-270`). `accept` and `publish` require `profile.filter(_.id==claim.profile)`, else `unavailable` "retrieval profile not executable" (`:303`, `:322`).
8. **Publication under the new profile.** It inserts a generation row (`:328-329`), runs `DELETE FROM pony_retrieval_chunks WHERE namespace=? AND source_id=?` (`:330`), inserts the new chunks with vectors (`:331-333`), and sets `sources.published` (`:336`). The source's old-profile chunks, and with them their entries in the old HNSW index, go at this point.
9. **Garbage that stays.** Search: `pony_retrieval_accepted|DROP |DELETE FROM pony_retrieval_(jobs|generations|profiles)` in `shared/retrieval-postgres/src/main`. Deletes occur only in `purge` (`:249-254`); there is no `DROP`.
   - Old `pony_retrieval_accepted` rows (a second full copy of every vector) stay.
   - Old `pony_retrieval_generations` rows, old jobs (`Superseded` or `Complete`) and old `pony_retrieval_profiles` rows stay.
   - `pony_retrieval_hnsw_d<oldD>` stays for ever. After all sources are republished it indexes no row of this namespace (inference from the partial predicate and `:330`).
   - Haystack's main sources never call `purge`, `purgeAll` or `remove`. Search: `\.purge\(|purgeAll\(|\.remove\(` in `haystack/server/src/main`, no match.
   - Not only a profile change leaves accepted rows: every new revision's job does (inference from the same absence of deletes).

### ClickHouse

1. **Tables.** `engine.createTables(retrieval.tables)` creates `retrieval_vectors_<newD>` if absent (`ClickHouseStorage.scala:91`).
2. **Re-projection.** Pages of items, each one unit: project, ask `index.outstanding(projected)`, then `index.putAll(...)` for the named sources (`haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseItemRepository.scala:232-244`). At most `ProjectionItems = 32` items with work per unit (`:269`), and `ProjectionChunks = 20000` (`:272`).
3. **Outstanding.** `val changed = old.forall(row => row.version != source.version || row.target != target || row.generation.isEmpty)` (`RetrievalViews.scala:276`), so every source is outstanding under another profile. Pinned by `ProjectedAgainTest.scala:61-70`.
4. **The write.** It re-stages the head's chunks, writes the head with `target` set to the new id and epoch+1, deletes the earlier job's `retrieval.accepted` control rows and its queue row, and queues a job with `configured.id` (`RetrievalViews.scala:513-527`).
5. **Old publication.** The row (one per source key) stays until the new publication overwrites the same key (`RetrievalViews.scala:702`). A ranked query joins only publications `WHERE s2 = {profile:String}` (`RetrievalStatements.scala:237`).
6. **`pending`.** `countIf(counted AND NOT (served AND current))` (`RetrievalStatements.scala:233`).
7. **Accept and publish for another profile's job.** Both use `executable(claim)`, which throws `unavailable` "retrieval profile not executable" (`RetrievalViews.scala:182`).
8. **Garbage.** "Rows that nothing names any more (replaced chunks, vectors of refused or superseded work, earlier versions of rows) stay until the engine collects them, which it does not yet" (`ClickHouseRetrieval.scala:103-105`; `shared/retrieval-clickhouse/README.md:436-438`). There is no `DROP TABLE` for `retrieval_vectors_<oldD>`. Search: `DROP INDEX|DROP TABLE` in `**/src/main/**/*.scala` under `shared/` and `haystack/`, no hit. That search was capped at 40 results, all under `.local/`, so I am relying on the reading of the adapter and engine files rather than on the search alone.

### Port tests and documents

- Port-level pin, all stores: "incompatible profile rebuild retains publication but never mixes embedding spaces" (`shared/model-http/src/test/scala/ponygirls/retrieval/contract/PublicationFenceTest.scala:76-88`). The old index still serves the old publication, the new index returns `(Nil, pending 1)`, and after accept and publish the hit carries the new space id.
- These documents say a change needs an operator step:
  - `haystack/server/README.md:87-88`: "Model/profile changes require explicit rebuild; old publication survives until a complete compatible replacement publishes."
  - `haystack/docs/operations.md:220-221`: "Corpus/profile changes require reviewed rebuild/cutover".
  - `nix/lib/embedding-options.nix:9`: "Operator-pinned immutable revision; changes require explicit rebuild/cutover."
  - `shared/retrieval-postgres/README.md`, "Worker and queries": "Old publication survives source/profile rebuild until complete replacement."
- The code path above performs the rebuild at the next start without one.
- The sibling case of a changed policy name is documented as automatic re-embedding with `pending` (`haystack/server/README.md:129-131`).

## 4. Embedding call sites in Haystack

- **Client.** `EmbeddingClient.resource(endpoint,config.retrieval.maxConcurrent,config.retrieval.maxQueued,EmbeddingTelemetry.noop)` (`Main.scala:177`). One client serves both documents and queries.
- **Admission.** A running semaphore of `maxConcurrent` and an admitted semaphore of `maxConcurrent+maxQueued`; overflow fails `model-busy`. The deadline includes admission (`ModelHttp.scala:127-147`). Nix defaults are 2 and 8 (`nix/nixos/haystack.nix:247-248`).
- **Telemetry.** `EmbeddingTelemetry.noop` (`ModelHttp.scala:109-114`). The interface is `queued(purpose)`, `started(purpose)`, `finished(purpose,outcome)`: no duration, batch size, token count, model or dimension (`ModelHttp.scala:102-108`).
- **Worker.** `new IndexingWorker(background,client,batchSize,120,500.millis,IO.realTimeInstant,events)` (`HaystackRetrieval.scala:112`).
  - Batch size from `retrieval.batchSize` (Nix default 4), lease 120 s, poll 500 ms.
  - Repeats use `Repeats.production = Repeats(50.millis,20)` (`shared/model-http/src/main/scala/ponygirls/retrieval/IndexingWorker.scala:130`).
  - Heartbeat every `leaseSeconds/3` (`IndexingWorker.scala:95`).
  - One worker fiber per process: `services.retrieval.run(...)` once in `parTupled` (`Main.scala:203`). `run` is a sequential loop of one job at a time; batches within a job are sequential `traverse_` (`IndexingWorker.scala:80-94`, `:117-120`).
  - Document calls pass an admission check `requireCurrent(claim)` because the store is account-controlled (`IndexingWorker.scala:87`).
  - The worker's store is `storage.background`: on PostgreSQL `units(database.background)` (`PostgresStorage.scala:42`), on ClickHouse the same as `index` (`ClickHouseStorage.scala:62`).
- **Queries.** `vector<-QueryVector(embedding,mode,text)` inside `HaystackRetrieval.search` (`HaystackRetrieval.scala:105`). It is called from `POST /api/v1/retrieve` (`haystack/server/src/main/scala/haystack/http/Http.scala:172-176`) and the MCP tool (`haystack/server/src/main/scala/haystack/http/Mcp.scala:103`). Any provider failure becomes `EmbeddingFailed` (`QueryVector.scala:9-10`).
- **Request shape.** `{"model","input":[…],"encoding_format":"float"}` plus `"dimensions"` only when `sendDimensions` (`ModelHttp.scala:82-85`). The response must hold exactly `count` vectors of exactly `dimensions` finite components, else `model-output` (`ModelHttp.scala:86-98`). The client neither truncates nor re-normalises a vector.

## 5. Existing telemetry and status

### Server

- **Routes that bear on indexing or models** (`Http.scala:147-208`):
  - `GET /api/v1/health` returns `Ack(true)` unconditionally (`:148`).
  - `GET /api/v1/capabilities` returns `RetrievalCapabilities { modes: lst[RetrievalMode] }` (`:177`; `haystack/models/current.baboon:36`).
  - `POST /api/v1/retrieve` returns `RetrieveResult { sources, mode, countScope, total: i64, rankingLimit: opt[i32], pending: i64 }` (`current.baboon:34`).
  - Each `RetrievedSource` carries `generation`, `profile: opt[str]`, `embeddingSpace: opt[str]`, `policy` as hex ids (`current.baboon:32`).
  - The MCP `retrieve` tool prints a pending line when `pending>0` (`Mcp.scala:115`, `:133`).
- **No other status.** No route or API method returns the model name, revision, dimensions, a queue length, failed jobs, lag or timings. Search: `metrics|prometheus|"status"\s*/|/ "status"|statistics|telemetry` (case-insensitive) in `haystack/server/src/main`; the only hits are the `EmbeddingTelemetry` import and `noop` at `Main.scala:9`, `:177`.
- **Counters.** None in the process. `pending` is computed per query and per scope by the index (`PostgresRetrieval.scala:402`; `RetrievalStatements.scala:233`). The CLI and the browser test obtain a whole-scope figure by issuing a hybrid query and reading `pending` (`haystack/web/tests-browser/retrieve.mjs:110-116`).
- **Logs.**
  - Worker events go to stdout as `haystack: <line>` (`Main.scala:203`). The three kinds are `AttemptFailed`, `ClaimFailed`, `UnitRepeated` with namespace, source id, attempt, next retry and code (`IndexingWorker.scala:10-21`). There is no event for a successful job, batch or publication.
  - One JSON line per HTTP request with `requestId`, `route` (including `retrieve` and `capabilities`), `status`, `result`, `durationMs`, and user and token ids (`Http.scala:218-223`). For `retrieve` the duration includes the query embedding.
- **Persisted.** Nothing about timing or models beyond the index rows in sections 2 and 3: job `state`, `attempts`, `not_before`, `lease_until`, and on PostgreSQL the profile registry with its descriptor.

### Dashboard

- **Search view** (`haystack/web/src/Retrieve.tsx`):
  - Reads capabilities (`:124-132`).
  - Shows mode buttons, with unoffered modes disabled and the hint "Semantic and Hybrid: not configured on this server" (`:30`, `:298-308`).
  - Shows "Mode <X> (default|chosen) · <count text>" (`:315-319`, count text at `:67-71`).
  - Shows the pending notice `N items are not yet indexed for semantic search; results may be incomplete` when `mode !== "Lexical" && pending > 0` (`:322-323`; text at `haystack/web/src/retrieve-state.ts:53-54`).
  - Shows the unavailable notice with the server's fixed reason.
  - Each hit shows key, score, revision, field, pointer and snippet (`:81-93`). The client mapping drops `profile`, `embeddingSpace`, `policy` and `generation` (`haystack/web/src/api.ts:364-367`).
- **Not shown anywhere.** Model name, revision, dimensions, profile or space id, a queue, or indexing progress beyond that notice. Search: `embedding|pending|capabilit|indexing|model` (case-insensitive) in `haystack/web/src/*.{ts,tsx}`; the relevant hits are only `Retrieve.tsx`, `retrieve-state.ts` and `api.ts`. The search was capped at 60 results, so files sorting after `Retrieve.tsx:230` rest on my reading of `App.tsx` and `Masthead.tsx`, not on the search.
- **Only performance reading.** The live-socket popover shows "Round trip … ms median (30 s)", uptime and pending requests (`haystack/web/src/Live.tsx:62-72`), computed in the browser from ping and pong.
- **Charts.** None. `haystack/web/package.json:13-27` lists `highlight.js`, `lossless-json`, `lowlight`, `react`, `react-dom`, `react-markdown`, `remark-gfm`, and dev `@vitejs/plugin-react`, `playwright-core`, `vite`.
  - Search `chart|sparkline|canvas|<svg|polyline|recharts|d3|uplot|echarts` in `haystack/web/src`: only icon `<svg>` elements (`Masthead.tsx:8`, `Icon.tsx:14`) and the CSS word "canvas".
  - Search `chart|sparkline|canvas|polyline|recharts|uplot|echarts` in `shared/ui-web`: only `--bg-canvas` tokens and a colour-name list.
  - `shared/ui-web` has no `package.json` ("No framework, no build step", `shared/ui-web/README.md:4`).

## 6. Dashboard architecture

- **Framework and build.** React 19.3 function components, TypeScript, Vite 8.3 with `@vitejs/plugin-react` (`haystack/web/package.json:6-28`; `haystack/web/vite.config.ts:47-56`). Entry is `haystack/web/src/main.tsx:1-14`, which imports five CSS files. Output is `dist`.
- **CSP and styling rules.** `default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'` (`haystack/web/index.html:6-9`). The shared rules forbid inline `style=""` and `<style>`; dynamic geometry goes through the CSSOM (`shared/ui-web/README.md:22`). Every colour must be a token with light and dark values (`shared/ui-web/README.md:20`, `:25`).
- **Pages and navigation.** Hash routes parsed in `haystack/web/src/router.ts:4-9`, `:54-67`:
  - `#/<preset>` lists (Browse view);
  - `#/search` (Retrieve view);
  - `#/item/<key>` and `#/item/<key>/edit` (`Record.tsx`, `RecordEdit.tsx`);
  - `#account…` belongs to the shared account module.
  - The masthead order is `["browse","search","inbox","upstream","skills","archive"]` (`haystack/web/src/Masthead.tsx:83`).
  - `App.tsx` keeps lists and the Search view mounted but hidden (`haystack/web/src/App.tsx:14-23`, `:287-303`).
  - There is no admin or status route. The only admin-gated entry is the "Users" link to `#account/users` (`Masthead.tsx:73`; admin read from `/api/account/v1/profile`, `App.tsx:29`, `:93-102`).
- **Server communication.** `fetch` to `/api/v1/*`, JSON bodies, header `X-Haystack-Version`, cookie session (`haystack/web/src/api.ts:77-91`). Codecs are generated from Baboon: imports from `../../generated/typescript/haystack/api/index.ts` (`api.ts:60-66`). The decoder is strict; unknown shapes become `unavailable` (`api.ts:113-114`). A WebSocket at `/api/v1/live` carries change invalidations and heartbeats (`Http.scala:195`; `Live.tsx`, `connection.ts`).
- **API contract.** `haystack/models/current.baboon` with `haystack/models/lock.json`. It is generated to `haystack/generated/scala` and `haystack/generated/typescript` by `haystack/scripts/generate.sh:6-8` with a pinned Baboon 0.0.200. The model stays `1.0.0`, changed in place; older clients reject changed responses (`haystack/docs/api.md:150-154`).
- **Tests.**
  - Node unit tests: `node --import ../scripts/register-generated.mjs --test tests/*.test.ts tests/*.test.mjs`, then `tests-browser/browse-markup.mjs` (`package.json:9`). 13 files under `haystack/web/tests/`, including `retrieve-state.test.ts` and `api.test.ts`.
  - Browser tests (Playwright-core against pinned Chromium, `package.json:12`): `layout`, `account`, `accounts-e2e`, `shell`, `browse`, `retrieve`, `prerequisites`, `run`, `record`, `edit`, `restart`, `quick-preview`. `shell.mjs` uses page-routed API responses without a backend. `browse.mjs` and `retrieve.mjs` start the selected server on an owned database (`haystack/web/tests-browser/README.md`, sections "Shell" and "Browse").
  - `tests-browser/inventory.json` is checked exactly against the case list (`tests-browser/README.md`, "Current browser acceptance").
  - `haystack/web/ui-capture/` (`capture.mjs`, `scenarios.mjs`, `seed.mjs`, `census.mjs`, `run.sh`) is a screenshot and scenario harness. Whether it has a Search scenario is not established: the search `retriev|search|pending|embedding` in `scenarios.mjs`, `seed.mjs` and `README.md` was capped at 20 results and showed only Browse scenarios up to `scenarios.mjs:239`.
- **Use of `shared/ui-web`.** The `sharedAssets` Vite plugin serves and emits `ui/tokens.css`, `ui/components.css`, `ui/theme-init.js`, the Inter font, and `ui/icons.svg` generated from `icons.js` `iconSprite()` (`vite.config.ts:15-45`). Icons are referenced as `<use href="/ui/icons.svg#name"/>` (`Masthead.tsx:7-9`). The theme is read from `<html data-theme…>` and changed with the `ui:theme-choice` event (`Masthead.tsx:20-45`).
- **Use of `shared/account-web`.** `account.js`, `account-client.js`, `account.css` come through the same plugin (`vite.config.ts:20-22`) and are loaded from `index.html:16`, `:22`. Integration is through DOM events `account:changed`, `account:invalidate`, `account:route` and the `[data-account-outlet]` element (`App.tsx:137-141`, `:230-239`, `:304`).

## 7. Search path

### Haystack

- `HaystackRetrieval.search` builds `RetrievalQuery(Principals.one("authenticated"), text, mode, project filter, includeArchived, offset, limit, now)`, embeds the query, runs `index.read(_.search(query,vector))`, then re-checks `visible` for each hit (`HaystackRetrieval.scala:102-110`).
- The store is selected by configuration: key `storage`, values `"postgresql"` (default when absent) or `"clickhouse"` (`Config.scala:31-33`, `:96-100`; opened at `Main.scala:124-139`).
- PostgreSQL is opened with `SemanticScan.Adaptive(CandidatePolicy.exactScanChunks)`, account-controlled (`haystack/server/src/main/scala/haystack/storage/postgres/PostgresStorage.scala:62-63`).
- ClickHouse is opened with `ClickHouseRetrieval.CandidatesPerLeg` (`ClickHouseStorage.scala:175-176`).

### PostgreSQL (`PostgresRetrieval.plan`, `:373-428`; `search`, `:431-439`)

- **Exact or ANN decision** (`exactScan`, `:367-372`). `Exact` is always exact. `Adaptive(n)` counts `SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks ch WHERE $scope LIMIT n+1)` and uses exact when the count is at most n. For an account-controlled index, which Haystack is, the scope is the query's authorised base including `vector_dims(...)=d AND ch.profile=?`. Otherwise it is the whole namespace.
- **Exact scan** (`:417`): `ch.embedding <=> ?::vector AS distance`, full-precision cosine, joined to sources, with no dimension cast.
- **ANN scan** (`:419`): `CandidateSql.annDistance(d,"ch.embedding")`, which is

  ```
  l2_normalize(ch.embedding)::halfvec($dimensions) <=> l2_normalize(?::vector)::halfvec($dimensions)
  ```

  (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/CandidateSql.scala:12-15`), under `WHERE $base ORDER BY distance LIMIT candidatesPerLeg*annChunksPerCandidate`. Before it, the session settings are applied: `hnsw.iterative_scan = strict_order`, `hnsw.ef_search = 200`, `hnsw.max_scan_tuples = 200000`, `hnsw.scan_mem_multiplier = 4` (`CandidateSql.scala:33-37`; applied at `PostgresRetrieval.scala:411`).
- **Window and rerank.** Best chunk per source, nearest `candidatesPerLeg` sources (`:420`). Hybrid adds a lexical leg over published chunks (`:422`). `CandidateSql.rerankCtes` recomputes `embedding <=> ?::vector AS distance` on the original vectors and fuses by RRF (`CandidateSql.scala:24-31`).
- **Dimension-dependent constructs.** `::halfvec(d)` twice in the ANN distance, the index name `pony_retrieval_hnsw_d<d>` and its expression, `vector_dims(ch.embedding)=d`, and `Vectors.sql(vector,d)`. The distance operator is `<=>` on both `halfvec` and `vector`.
- **Constants** (`Retrieval.scala:81-95`): `candidatesPerLeg = 1000`, `exactScanChunks = 20000`, `annChunksPerCandidate = 4`, `reciprocalRankConstant = 60`, `efSearch = 200`, `maxScanTuples = 200000`, `scanMemoryMultiplier = 4`. `rankingLimit` is 2000 for hybrid, else 1000. `Vectors.maxDimensions = 4000` (`Retrieval.scala:65`).

### ClickHouse (`RetrievalViews.search`, `:343-376`; `RetrievalStatements.ranked`, `:201-256`)

- **Always exact.** `cosineDistance(arrayMap(x -> toFloat64(x), embedding), wanted)` over every vector the in-scope publications name, `GROUP BY source ORDER BY best ASC, source ASC LIMIT {window}` (`RetrievalStatements.scala:205`, `:238-241`). There is no ANN path and no threshold.
- **Query vector.** `Singles.of(vector, configured.space.dimensions)` (`RetrievalViews.scala:365`), sent as the text parameter `wanted` of type `Array(Float32)` (`RetrievalStatements.scala:231`, `:253`).
- **Dimension-dependent constructs.** Only the table name `retrieval_vectors_<d>` (`RetrievalStatements.scala:204`). The SQL text is otherwise independent of the dimension.
- **Measured in-repo, one host.** Semantic 102/113 ms at 768 dimensions against 82/89 ms at 3 dimensions over 3 150 chunks. "The exact scan of the 9.6 MB of vectors is about 25 ms" (`shared/retrieval-clickhouse/README.md:473-486`).

## 8. Tests and fixtures touching embedding identity

### `shared/retrieval-core/src/test`

- `RetrievalCoreTest.scala:5-10`: space id changes with each of model, revision, dimensions, `sendDimensions`, both prefixes and normalization; `id == hash(json.noSpaces)`.
- `:11-19`: `verified` accepts v2 only; v1, null, wrong shape and wrong id are `unavailable`.
- `:20-25`: vector validation and `Vectors.dimensions(4001)`.
- `:33-37`: `annDistance(3,…)` contains `halfvec(3)`.

### `shared/model-http/src/test`

- `EmbeddingHttpTest.scala`: an in-process Ember server on port 0 as a fake endpoint (`:20-24`). Fixture endpoint is `EmbeddingEndpoint(url,"controlled","immutable-v1",3,false,"doc:","query:","cosine",…)` (`:19`).
  - `:28-41`: prefixes, model, `dimensions` sent only with `sendDimensions`, response order.
  - `:48`: wrong dimensions rejected.
  - `:125-146`: a recording `EmbeddingTelemetry`; admission and `model-busy`.
  - `:149-152`: URL, revision, dimensions, normalization validation.
- `contract/RetrievalBackends.scala:18`, `:21`: shared fixture `RetrievalProfile(EmbeddingSpace("controlled-fixture","immutable-v1",3,false,"","","cosine"),"controlled-metadata-v1")` and `vector=List(1.0,0.0,0.0)`.
- `contract/PublicationFenceTest.scala`:
  - `:59-64`: lexical-only.
  - `:65-75`: fixed unavailable reasons.
  - `:76-88`: changed space revision — old publication retained, new profile `(Nil, pending 1)`, then the new space id.
  - `:105-113`: same space with another policy serves nothing, pending 1.
  - `:114-128`: `pending` semantics.
- `contract/ProjectedAgainTest.scala:61-70`: a head is outstanding for an index of another profile and for one without a profile.
- `contract/SemanticWindowTest.scala:9`: `profileOf(dimensions)` used with 4, 5 and 8.
- `contract/AuthorizedCandidateTest.scala:22-24`: its own dimension count "PostgreSQL's approximate index of 3 dimensions holds every other suite's identical [1,0,0] vectors".
- `contract/IndexingPreferenceGateTest.scala:280`: `gateProfile` with its own dimensions.
- Fake clients: anonymous `new EmbeddingClient { … }` in `IndexingWorkerTest.scala:37,62,82`, `PurgeTest.scala:66,71`, `QueryVectorTest.scala:14`, `IndexingWorkerRepeatsTest.scala:12`.

### `shared/retrieval-postgres/src/test`

- `RetrievalContractTest.scala:23-47`: the retired v1 registry row (BG).
- `PublicationFenceTest.scala:14-30`: a v1-initialised database and the migration ledger.
- `SemanticWindowTest.scala:20-28`: forces HNSW with threshold 0 and checks the plan for `pony_retrieval_hnsw_d`. `:63-70` (ANN-2): threshold boundary.
- `AuthorizedCandidateTest.scala:22`: the plan contains `pony_retrieval_hnsw_d$Dimensions`.
- Not found: a test of `immutable retrieval profile mismatch` or of the migration checksum mismatch. Search: `checksum mismatch|immutable retrieval profile mismatch|pony_retrieval_migrations` in `shared/retrieval-postgres/src/test`; only the M1 fixture lines match.

### `shared/retrieval-clickhouse/src/test`

- The `ClickHouse…` classes of the shared contract suites.
- `ClickHouseQueueSuite.scala:58`: queue rows across "indexes of another profile and of none".
- `MeasureLatency` at 768 and 3 dimensions (`shared/retrieval-clickhouse/README.md:457-461`).

### `haystack/server/src/test`

- Fixture space in most suites: `EmbeddingSpace("synthetic-fixture","v1",3,…,"cosine")` with `policy.id` (`StorageContractTest.scala:20`, `RetrievalCorpusTest.scala:14`, `IndexingPreferencesTest.scala:20`, `ProjectionTransactionTest.scala:22`, `http/RetrievalSurfaceTest.scala:26-28`, `auth/PoolWiringTest.scala:44`).
- Embedding clients are anonymous in-process fakes (`RetrievalSurfaceTest.scala:30`, `StorageContractTest.scala:181`, `RetrievalCorpusTest.scala:27,47`, `IndexingPreferencesTest.scala:28`).
- `StorageContractTest.scala:122`: start-up re-projection under each storage's own policy.
- `StorageContractTest.scala:177`: a policy of another name projects every item afresh, "found by words at once and by vector once it is embedded again".
- `http/RetrievalSurfaceTest.scala:119`, `:126`, `:146`: capabilities, `pending` pass-through, 503 reasons, MCP fallback.
- `auth/StartupConfigTest.scala:266-283`: an invalid `retrieval.embedding` fails stage `config`.
- `storage/LegacyFreeCheckTest.scala:43`, `:100-104`: the operator SQL against v1, wrong-shape and non-JSON descriptors.
- `storage/ProvisionedClickHouseTest.scala:77`: a `StagedColumn.Vector("embedding", 3)` table.
- Not found: a Haystack test that changes the space (model, revision or dimension) between two starts on one store. Search: `profile\.copy|space\.copy` in `haystack/server/src/test`, no hit.
- Process-level: `haystack/server/tests-current/runtime-model.test.mjs:17-41` runs the real server against a Node HTTP stub with 2 dimensions and `sendDimensions:true`.

### Browser

- `haystack/web/tests-browser/embedding-stub.mjs`: a loopback OpenAI-style stub, 16 dimensions, model `"controlled-stub"`, revision `"hashed-bag-of-words-v1"`, with `hold` and `stop`/`start` for outages (`:9-11`, `:30-36`, `:44-81`).
- `retrieve.mjs` asserts:
  - the default hybrid summary "Mode Hybrid (default) · N records in the candidate window (ranking limit …)" (`:186`);
  - no pending notice when all are published (`:191`);
  - disabled modes and "Semantic and Hybrid: not configured on this server" on the lexical-only server (`:245-250`);
  - explicit-mode refusal text (`:262`);
  - fallback with the stub stopped (`:268-287`);
  - the pending notice "1 item is not yet indexed for semantic search; results may be incomplete" (`:360-366`).

## 9. Constraints for a change

Observed facts that a change of dimension (768 to 256 or 128) or of the identity mechanism would meet.

### Descriptor formats whose hashes are persisted

- The space descriptor `["embedding-space-v2",…8 values]` and the profile `["retrieval-profile-v1",space.id,policy]` (`Retrieval.scala:39`, `:61`).
- Their ids are stored in:
  - PostgreSQL `pony_retrieval_profiles.{id,space,descriptor}`, `sources.target_profile`, `jobs.profile`, `generations.{profile,space}`, `chunks.profile`;
  - ClickHouse source `target`, job `s1`, publication `s2` and `space`, and the queue key prefix `<namespace>/<profile>/` (`RetrievalStatements.scala:259-262`).
- The ids are returned to clients in `RetrievedSource.profile` and `embeddingSpace` (`current.baboon:32`), printed by the CLI (`haystack/cli/src/human.ts:79`), and compared in `Wire.scala:42`.
- `EmbeddingSpace.verified` hard-codes 8 elements and the tag `embedding-space-v2` (`Retrieval.scala:50`). `haystack/scripts/check-legacy-free.sql:38-49` hard-codes the same 8-tuple shape and fails on anything else. `LegacyFreeCheckTest.scala:100-104` pins it.
- `shared/retrieval-core/README.md:5` states the descriptor is "byte-identical to Chronicle".
- A profile row is immutable per id: a changed descriptor under the same id is `config` "immutable retrieval profile mismatch" (`PostgresRetrieval.scala:113`).
- Only PostgreSQL persists the descriptor text (model, revision, dimensions). ClickHouse persists ids only (section 2).

### DDL and index definitions with dimensions

- PostgreSQL: the partial HNSW index per dimension (`PostgresRetrieval.scala:114-115`), created inside the `initialize` transaction. A new dimension creates a second index; the old one is never dropped.
- The ANN SQL casts to `halfvec(d)` (`CandidateSql.scala:14`).
- The shared migrations are checksummed; an edit to `Schema.v1`..`v3` fails `retrieval migration checksum mismatch` (`PostgresRetrieval.scala:104-109`).
- Column types are `vector` (4-byte floats in pgvector; inference, not stated in the repository) in both `accepted` and `chunks`.
- ClickHouse: the table name and `CHECK length(embedding) = d` per dimension (`RetrievalRows.scala:38`; `Tables.scala:73`). `createTables` leaves existing tables as they are (`ClickHouseEngine.scala:122-126`).

### Where the dimension is enforced on vectors

- Embedding response: `Vectors.validate(vector,dimensions)` (`ModelHttp.scala:91`).
- `accept`: `PostgresRetrieval.scala:306`; `RetrievalViews.scala:664`.
- Query vector: `PostgresRetrieval.scala:400`; `RetrievalViews.scala:365`.
- Staged insert: `require(value.size == dimension)` (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Staging.scala:74-75`).
- A client-side Matryoshka truncation has no existing hook: the client returns what the endpoint returns and requires its length to equal `config.dimensions` (`ModelHttp.scala:143-144`). The only existing lever is `sendDimensions`, which adds `"dimensions": n` to the request (`ModelHttp.scala:84`) and is part of the space id.
- Normalisation is not applied by the client. PostgreSQL normalises inside SQL for the ANN leg only (`l2_normalize`); the exact scan and ClickHouse use cosine distance on stored values (`PostgresRetrieval.scala:417`; `RetrievalStatements.scala:205`).

### Byte bounds that depend on dimensions

- Haystack's `Config.load` checks only `batchSize ≤ maxBatch` and `maxChunkBytes + documentPrefix ≤ maxInputBytes` (`Config.scala:110-111`). It does not relate `maxResponseBytes` to `batchSize × dimensions`.
- The Haystack Nix module has no such assertion either. Search: `embedding|dimension|retrieval|…` in `nix/nixos/haystack.nix` shows only the options and a credentials assertion at `:295`.
- The home-manager assertions compute `smallestAnswer` from `embedding.dimensions` and `batchSize` and assert it against `maxResponseBytes`, for Blabber only (`nix/hm/agentic-services-server-assertions.nix:95-97`, `:132`).
- ClickHouse: `ComponentsPerStatement = 256 * 1024` vector components per staged `INSERT` (`RetrievalViews.scala:409-410`, used at `:439-440`).
- The query vector travels as a text parameter (`RetrievalStatements.scala:253`). The adapter notes that parameters travel in the request line, bounded by `http_max_uri_size`, 1 MiB by default (`ClickHouseRetrieval.scala:98-99`).
- The ANN threshold `exactScanChunks = 20000` is a chunk count, independent of dimension (`Retrieval.scala:86`).

### Start-up and re-embedding mechanics that exist

- Re-projection of every item happens at every start, before listening (`Main.scala:188`).
  - PostgreSQL does it by `put` per item in its own transaction, measured in the README at 4.5–5.4 ms per unchanged item and 7–10 ms when written (`haystack/server/README.md:125-126`).
  - ClickHouse does it by `outstanding` and `putAll`, at most 32 changed items per unit (`ClickHouseItemRepository.scala:269`).
- "No start timeout supervises the projection at start" (`haystack/server/README.md:322`).
- Re-embedding is one job per source, one worker, sequential batches of `batchSize`, with `maxConcurrent` shared with query embeddings (section 4).
- Until a source is republished it is absent from semantic and hybrid results and counted in `pending` (section 3).
- There is no call that compares a stored identity with a reported one. The only identity input is the configuration (`Main.scala:171`).
- A second storage opened on the same store with another configuration re-targets every source: "the last start-up decides under which corpus policy the current items are projected" (`haystack/server/src/main/scala/haystack/storage/HaystackStorage.scala:40-42`).

### No garbage collection

- PostgreSQL: accepted vectors, generations, jobs, profile rows and old-dimension indexes (section 3).
- ClickHouse: everything replaced (`ClickHouseRetrieval.scala:103-105`), including whole `retrieval_vectors_<oldD>` tables.

### Telemetry and API surface

- `EmbeddingTelemetry` carries no timing (`ModelHttp.scala:104-108`). Haystack passes `noop` (`Main.scala:177`).
- `IndexingEvent` has no success event (`IndexingWorker.scala:10-17`).
- No table has timestamps for jobs or publications (`PostgresRetrieval.scala:525-527`).
- Any new API type must go into `haystack/models/current.baboon` and both generated trees (`haystack/scripts/generate.sh`). The model is one version changed in place with strict decoders, so the CLI and dashboard must be upgraded with the server (`haystack/docs/api.md:150-154`).
- The request log's route labels are a fixed set (`Http.scala:218`).
- Dashboard: no chart code or library exists; the CSP and `shared/ui-web` rules of section 6 apply. A new page needs a route in `router.ts`, an entry in `NAV_ORDER` (`Masthead.tsx:83`), and entries in `tests-browser/inventory.json`, which is checked exactly.

### Documentation that states current behaviour

- `haystack/server/README.md:69-98` (retrieval policy, embedding members, "Model/profile changes require explicit rebuild"), `:102-133`, `:526-555`.
- `haystack/docs/api.md:93-154` (retrieve, pending, capabilities, example with ids).
- `haystack/docs/operations.md:215-223`.
- `haystack/docs/decisions.md:51-56`, `haystack/docs/browsing.md:47`, `:69`, `:115-119`.
- `haystack/docs/scala-config.example.json:22-31`.
- `haystack/cli/README.md:110-127`.
- `shared/retrieval-postgres/README.md` (sections "Worker and queries" and "Tests").
- `shared/retrieval-clickhouse/README.md:59-78`, `:357-369`, `:425-438`, `:457-486`.
- `shared/retrieval-core/README.md:5-6`, `:15`.
- `shared/model-http/README.md:3-9`.
- `shared/ui-web/README.md` (rules).

### Nix options

- `nix/lib/embedding-options.nix:4-22`: `dimensions` 1..4000, the `revision` description, and an `extraOptions` hook used by another service at `nix/hm/agentic-services-server-options.nix:251`.
- `nix/nixos/haystack.nix:241-250`, `:65`, `:73`, `:295`.
- `nix/hm/agentic-services-server-options.nix:224-233`.
- `nix/hm/agentic-services-server.nix:141`.
- Haystack has no lease or poll-interval options. A separate `retrieval` block in the options file does (`nix/hm/agentic-services-server-options.nix:313-320`); it is Blabber's by inference from `nix/hm/agentic-services-server.nix:191`.

### Test fixtures that assume today's shapes

- 3-dimensional `[1,0,0]` fixtures across the contract suites (`contract/RetrievalBackends.scala:18-21`).
- Plan assertions on the index name `pony_retrieval_hnsw_d<d>` (`shared/retrieval-postgres/src/test/.../SemanticWindowTest.scala:28`, `AuthorizedCandidateTest.scala:22`).
- The `halfvec(3)` assertion (`RetrievalCoreTest.scala:34`).
- The browser stub's 16 dimensions and its config block (`embedding-stub.mjs:9`, `:30-36`).
- The native test's 2 dimensions (`runtime-model.test.mjs:23`).
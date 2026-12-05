<!-- Survey report of a read-only agent, 2026-12-04, on main at 2cea0bd98. Statements are the agent's reading of the code; lines the design relies on were read again by the coordinator where the design says "checked". -->

## Summary

- Chronicle does not use the shared `EmbeddingClient`/`EmbeddingEndpoint`/`EmbeddingTelemetry`; it has its own `Embedder`, `ModelHttp`, `ModelTelemetry` and `ModelAdmission`, and takes only `EmbeddingSpace`, `EmbeddingCodec`, `JsonHttp`, `CandidatePolicy` and `CandidateSql` from `shared/`.
- Identity is two hashes: the shared embedding-space id, and a Chronicle profile id over the space id, the annotation identity and the passage-algorithm identity. Any embedding field change gives a new space id and a new profile id.
- PostgreSQL vectors are untyped `vector` columns in `ch_chunks` and `ch_search_chunks`, so one table can hold several dimensions. The dimension is fixed only in a per-dimension partial HNSW index created at start and in the query SQL.
- ClickHouse declares one `ch_vectors_<d>` table per dimension, but nothing writes or searches it yet; no configuration selects that store.
- Start-up after an identity change registers the new space and profile and leaves owners on their old targets. Those owners then get `unavailable` on ingest (while their indexing is on), Activity reads and retries, and their old-profile jobs are never claimed.
- Semantic and hybrid search is refused whole (`unavailable`) while any visible owner target or published generation is in another embedding space; lexical search carries no such check.
- "Switch without backfill" refuses a different embedding space. The only path for a new embedding identity is the per-owner "Rebuild archive index", which also re-annotates every window (inference from the reuse rules).
- Model telemetry is in memory only: a 10-second window of 100 ms buckets per (owner, purpose), with call counts, in-flight and provider-reported token rates. No latency, no model name, no persistence, no history.
- The dashboard's Model usage page shows per-purpose readings and three capacity settings. The annotation model's name and revision appear only on the MCP tab; the embedding model's name, revision and dimensions appear nowhere.
- There is no chart and no charting library in `chronicle/web`, `shared/ui-web` or `shared/account-web`; only CSS bars and tiles.
- The dashboard is React 19 + Vite + TypeScript, talking over a WebSocket with generated Baboon codecs from one schema (`chronicle.api` 1.9.0), edited in place.

## 1. Embedding and annotation configuration

**Scala types and keys**
- `ModelConfig(endpoint, model, revision, credentialFile, timeoutSeconds, maxResponseBytes, requestPolicy)` is the annotation endpoint: `chronicle/server/src/main/scala/chronicle/Core.scala:65`; decoder `Core.scala:229`.
- `EmbeddingConfig(endpoint, model, revision, credentialFile, timeoutSeconds, maxResponseBytes, dimensions, queryPrefix, documentPrefix, sendDimensions)`: `Core.scala:66`; decoder `Core.scala:231-242`. An omitted `sendDimensions` is `false` (`Core.scala:230,241`).
- `AnnotationRequestPolicy(identity, responseTokens, body)`: `Models.scala:122-124`; validation `Models.scala:125-139`; decoder `Core.scala:224-228`.
- `IndexingCapacity(annotationSessions, embeddingRequests, embeddingBatchSize, …)`: `Core.scala:80`. Limits are 1..8, 1..32 and 1..16 (`Core.scala:82-84`); defaults `IndexingCapacity(4,8,16)` (`Core.scala:103`).
- Top-level keys `annotation`, `embedding`, `indexing`: `Core.scala:301-304`. Example: `chronicle/config.example.json:12-14` (embedding `dimensions` 1024).
- Start-up validation: `SearchPolicy.dimensions(this)` (`Core.scala:155`) requires 1..4000 (`Search.scala:211-215`; `shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:65`). Timeouts and byte bounds must be positive (`Core.scala:159`).
- HTTP client transport timeout is `annotation.timeoutSeconds.max(embedding.timeoutSeconds)` (`Models.scala:61`).

**From configuration to identity**
- Space: `EmbeddingSpaceDescriptor.from` (`IndexProfiles.scala:10-11`):
  `ponygirls.retrieval.EmbeddingSpace(config.model,config.revision,config.dimensions,config.sendDimensions,config.queryPrefix,config.documentPrefix,"cosine")`
- Space id (`Retrieval.scala:39-40`): SHA-256 hex of the compact JSON
  `["embedding-space-v2",model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization]`.
  Endpoint URL, credential file, timeout and `maxResponseBytes` are not in it (pinned by `IndexProfilesTest.scala:15-31`).
- Annotation identity (`IndexProfiles.scala:20-23`):
  `Json.arr(List(a.model,a.revision,a.requestPolicy.identity,a.maxResponseBytes.toString).map(Json.fromString)*)`.
  The annotation `maxResponseBytes` is part of it.
- Profile descriptor (`IndexProfiles.scala:26`):
  `Json.arr(Json.fromString("index-profile-descriptor-v2"),annotation(config),Json.fromString(ProblemPassages.identity))`
- `ProblemPassages.identity` is `"problem-context-coverage-v1:"+Wire.hash({prompt, schema, coordinates, windows, context, pieces})` (`ProblemPassages.scala:465-471`).
- Profile id (`IndexProfiles.scala:30-31`):
  `Wire.hash(Json.arr(Json.fromString("context-aware-problems-profile-v2"),Json.fromString(embedding.id),descriptor).noSpaces)`
- `Wire.hash` delegates to `Secrets.digest` (`Core.scala:28`). Its definition was not found in `Core.scala` (pattern `def digest|object Secrets`). A SHA-256 hex `digest` exists at `shared/service-auth/src/main/scala/ponygirls/auth/Account.scala:61`; that it is the one used is an inference. Profile ids are matched as `[0-9a-f]{64}` (`OwnerProfileSwitch.scala:33`).
- The catalog holds exactly one profile: `new IndexProfileCatalog(List(profile),profile)` (`IndexProfiles.scala:24-29`), one policy `enum IndexPolicy { case ContextAwareProblemsV1 }` (`IndexProfiles.scala:7`). `Config.profile` is the preferred profile id (`Core.scala:131`). Wiring: `ChroniclePlugin.scala:11`.
- Not part of the profile: `indexing.*` capacity and switches (`Core.scala:67-79`; `ModelAdmissionTest.scala:35`).

**Nix**
- `nix/nixos/chronicle.nix:12-19` (endpoint options; `maxResponseBytes` default 4194304), `:51-54` (rendering), `:101-104` (capacity), `:110-116` (annotation `requestPolicy`), `:117-126` (embedding `dimensions`, `sendDimensions`, `queryPrefix`, `documentPrefix`).
- A managed vLLM role derives the revision in Nix: `managedRevision = "${model.revision}:chronicle-vllm-profile-v1:${hash(profileIdentity)}"`, where `profileIdentity` includes weights manifest, runtime image, dtype, `maxModelLength` and `embeddingProfile = { dimensions sendDimensions queryPrefix documentPrefix }` (`nix/nixos/chronicle-models.nix:38-48`). Assertion `:101`; default wiring `:118-122`.
- `nix/hm/chronicle-server.nix:125` takes free-form `settings` (rendered `:24-32`); it has no typed embedding options.
- `chronicle/model-manifests/*.json` hold `repository`, `revision` and per-file SHA-256 for Nemotron and Qwen. No manifest for `google/embeddinggemma-2` was found (`ls chronicle/model-manifests`).

## 2. Where vectors are stored

**PostgreSQL**
- `ch_chunks(id uuid PRIMARY KEY, generation uuid REFERENCES ch_generations(id) …, value jsonb, document tsvector, embedding vector NOT NULL, ordinal integer)`: `chronicle/migrations/001.sql:13`. Written at `PassageStorage.scala:251` (`?::vector`).
- `ch_search_chunks(id, generation, session_id, revision, profile text NOT NULL, document tsvector, embedding vector NOT NULL)`: `migrations/002.sql:3-11`; `ordinal` added in `028_generation_lineage.sql:63`. Filled by copying from `ch_chunks` (`PassageStorage.scala:328`).
- Both columns are `vector` without a dimension, so one table can hold vectors of several dimensions at once. No `vector(n)` or `halfvec` column type exists (pattern `vector\(|halfvec` over `chronicle/migrations`).
- Ids beside the vectors: `ch_search_chunks` has generation, session, revision, profile id and ordinal. `ch_chunks` has only generation; `ch_generations(id, session_id, revision, profile)` (`001.sql:12`) carries the profile. The embedding-space id is not on vector rows; it is reached through `ch_index_profiles(profile, embedding_space REFERENCES ch_embedding_spaces(id), policy, descriptor)` and `ch_embedding_spaces(id, descriptor jsonb)` (`007_owner_profiles.sql:1-10`).
- Owner target: `ch_owner_targets(owner, profile, epoch)` (`007_owner_profiles.sql:11-16`). Jobs carry `profile` with `UNIQUE(session_id,revision,profile)` (`001.sql:11`).
- Third copy: accepted embedding parts are checkpointed as JSON text in `ch_index_checkpoints.value` (`010_index_checkpoints.sql:6-18`; `IndexCheckpoints.scala:181-184`). The publication reads vectors back from there (`Models.scala:373-374,406-409`).
- The only place a dimension is fixed in DDL is the index created at every start (`PostgresLifecycle.scala:106-107`):
  `CREATE INDEX IF NOT EXISTS ch_search_hnsw_d$dimensions ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec($dimensions)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$dimensions`
- It is a partial expression index for the configured dimension, built inside the start transaction (`PostgresLifecycle.scala:83-137`). No statement drops an index of a former dimension in main code or migrations (pattern `DROP INDEX|ch_search_hnsw`); only `scripts/down-028-generation-lineage.sql:85,127-129` handles them.
- Retirement after a rebuild deletes old generations' chunk and search rows in bounded statements (`ReindexCohort.scala:86-97`; `PassageStorage.scala:388-394`).

**ClickHouse**
- `def vectors(dimension: Int): StagedTable = StagedTable(s"ch_vectors_$dimension", List(Embedding("embedding", dimension)))`: `storage/clickhouse/ChronicleKinds.scala:315-317`. Created at start for every dimension of the declared profiles (`ChronicleKinds.scala:321-322`; `ClickHouseStorage.scala:470-471`).
- Column DDL: `embedding Array(Float32)` with `CONSTRAINT dimension CHECK length(embedding) = <dimension>`; engine columns `namespace String, source String, stage String, ordinal UInt32`; `MergeTree ORDER BY (namespace, source, stage, ordinal)` (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:43-44,61-62,68,73-75`).
- One table holds one dimension; two dimensions mean two tables. "No vector index" (`Tables.scala:43`; `ChronicleKinds.scala:316`).
- Space and profile are rows of the `control` table: kinds `ch.profile` and `ch.space` (`ChronicleKinds.scala:144-145`; `ChronicleRows.scala:102-119`).
- Publications are not built: `publishProblems`, `publicationParent`, `retire`, `passages` raise `NotBuilt … "A3"` (`UnbuiltPorts.scala:13-17`). No writer or reader of `ch_vectors_*` was found (pattern `ChronicleTables\.vectors|ch_vectors` in `storage/clickhouse`: only the definition).
- "No configuration selects it and `Main` does not name it" (`chronicle/README.md:173-175`).

## 3. What happens when the configured embedding identity changes between two starts

**Start-up (PostgreSQL)**
1. A new catalog with the single new profile is built (`ChroniclePlugin.scala:11`).
2. The HNSW index for the new dimension is created if absent (`PostgresLifecycle.scala:106-107`).
3. Space and profile are registered with `INSERT … ON CONFLICT DO NOTHING`, then checked equal to the stored descriptor; a differing descriptor under the same id fails `config` "immutable embedding space descriptor mismatch" / "immutable index profile descriptor mismatch" (`IndexProfiles.scala:65-70`; call `PostgresLifecycle.scala:109`). A changed identity has a new id, so new rows are inserted and old ones stay.
4. Owner targets are seeded only for owners that have none: `INSERT INTO ch_owner_targets(owner,profile) SELECT id,? FROM ch_users ON CONFLICT DO NOTHING` (`PostgresLifecycle.scala:136`). Existing owners keep the old profile (`OwnerProfilesTest.scala:145`; `docs/operations.md:678`).
5. Jobs: start supersedes only unfinished jobs of older revisions (`migrations/001.sql:18-20`). Old-profile jobs are untouched.
- ClickHouse start does the same registry and target steps (`ClickHouseStorage.scala:531-541,568-571`).
- `migration-required` arises only for retired v1 identity tables, old publication formats, the candidate index (`PostgresLifecycle.scala:37-60`) and a ClickHouse layout mismatch (`ClickHouseStorage.scala:520-527`). No path was found that raises it for a changed embedding configuration.

**After start, for an owner whose target is the old profile**
- The worker claims only `profiles.knownProfiles` (`Models.scala:739,756`). Claim authority requires `target.profile==claim.profile && target.epoch==claim.targetEpoch && knownProfiles.contains(claim.profile)` (`Database.scala:516`). Old-profile jobs stay as stored and show as `ProfileNotRun` (`Activity.scala:103-109`).
- Ingest and upload are refused while the owner's indexing is on: `if(!profiles.knownProfiles(target.profile) && ChronicleIndexing.allows(…)) profiles.resolve(target.profile)` (`Database.scala:27-31`; callers `Database.scala:280`, `PostgresUploads.scala:51,180`). `resolve` throws `DomainError("unavailable","retained target profile is not executable by this deployment")` (`IndexProfiles.scala:16`). ClickHouse does the same (`ChronicleIngest.scala:86-92`; `ClickHouseIngestTest.scala:263`). With indexing off the ingest proceeds (`OwnerIndexingJobsTest.scala:76`).
- Also refused `unavailable` through the same `resolve`: Activity summary and job reads (`Activity.scala:232-236`), `PreviewRetryFailed` (`Auth.scala:392`), `ApplyRetryFailed` (`Auth.scala:513`), `RetryJob` (`Auth.scala:519`; `Database.scala:1023`). The claim-order reads still answer (`Activity.scala:238-239`; `ActivityClaimOrderTest.scala:343`).

**Old publications and search**
- Rows of old publications stay in `ch_chunks` and `ch_search_chunks`.
- Lexical search has no profile predicate (`Search.scala:326-327`); `SearchIndexTest.scala:455`: "a semantic leg needs every profile of the reader's corpus in the configured embedding space; lexical search and the tag catalog do not".
- Semantic and hybrid reads first run `IndexProfiles.semantic` (`Search.scala:391-394`; `ArchiveIndex.scala:431-434`). It verifies the reader's own target descriptor, the configured space row, and then (`IndexProfiles.scala:92-95`):
  `… FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published LEFT JOIN ch_owner_targets t ON t.owner=s.owner WHERE ${archive.indexVisible} AND (NOT compatible(t.profile) OR (g.id IS NOT NULL AND NOT compatible(g.profile))) LIMIT 1`
  A hit fails `unavailable` "visible publications or owner targets have an unknown or incompatible embedding profile".
- Inference: after a restart with a new space, every semantic or hybrid search is refused for any reader who can see a source whose owner's target, or whose published generation, is still in the old space. This lasts until every such owner has rebuilt and every such publication is replaced. `OwnerProfilesTest.scala:184` pins the refusal; `:220` pins that an annotation-only change does not disable semantic reads.
- The dashboard's rebuild dialog says "Search during rebuild: keeps using published generations" (`OwnerReindex.tsx:47`); the predicate above applies to semantic legs regardless.

**How a new-model query vector is kept from old-model vectors**
- The whole-read guard above.
- Per-row predicates in every semantic leg: `vector_dims(ch.embedding)=$dimensions AND EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile AND compatible.policy IN(…) AND compatible.embedding_space=? OFFSET 0)`, bound to the configured space id (`IndexProfiles.scala:79-80,99`; used at `Search.scala:332,339,348,353-354,366`; `ArchiveIndex.scala:306-307,336,339`).
- Query vector length check: `Check(values.size==dimensions(config) && …,"invalid","invalid search vector dimension/value")` (`Search.scala:216-219`).
- Stored descriptor verification: `EmbeddingSpace.verified(id, json)` requires the 8-element `embedding-space-v2` array whose hash equals the id (`Retrieval.scala:48-59`; `IndexProfiles.scala:71-78`).

**Operator and owner operations**

| Operation | Server | API | Dashboard |
|---|---|---|---|
| Switch without backfill | `OwnerProfileSwitch.scala`; `Auth.scala:405-428` | `GET`/`POST /api/maintenance/v1/profile-switch`, plain JSON outside the Baboon protocol (`Http.scala:209-218`; `CONTRACT.md:159-161`) | `OwnerProfileSwitch.tsx:89` (card), `:93` ("Review profile switch"), `:95` ("Switch without backfill") |
| Rebuild archive index | `ReindexCohort.scala:34-75`; `OwnerReindex.scala`; `Auth.scala:397-404,515-517` | Baboon `PreviewOwnerReindex`, `ApplyOwnerReindex`, `GetReindexStatus` (`chronicle.baboon:155-157,418,422,459`) over the WebSocket | `OwnerReindex.tsx:40,43,44`; progress `ReindexProgress.tsx:36,53`, `App.tsx:310` |
| Retry failed | `RetryFailedJobs.scala`; `Auth.scala:389-395,512-514` | `PreviewRetryFailed`, `ApplyRetryFailed` (`chronicle.baboon:150`) | `RetryFailedIndexing.tsx:92` |

All three cards sit on Activity → Maintenance (`activity/Maintenance.tsx:15-17`).

- The switch requires the same space on both sides: `Check(space==catalog.preferred.embedding.id && IndexProfiles.registered(c,current.profile)==space,"unavailable","incompatible embedding space for profile switch")` (`OwnerProfileSwitch.scala:38-42`; `OwnerProfileSwitchHttpTest.scala:216`). On success it sets the target, bumps the epoch, and fails unfinished jobs of other profiles with `profile-switch-superseded`; it queues nothing (`OwnerProfileSwitch.scala:50-63`).
- The rebuild is per owner and needs a browser session (`Auth.scala:398`). It sets the target to the preferred profile with epoch+1 (`ReindexCohort.scala:64`), fails all unfinished jobs of the owner with `explicit-rebuild-superseded` (`:66`), and queues one bulk job per non-tombstone head (`:69`). After a member publishes, older generations of that session are retired (`:86-97`).
- No global or operator-wide rebuild exists: "no global maintenance CLI or historical annotation executor remains" (`chronicle/README.md:852`).
- A rebuild reuses no earlier accepted work (`docs/operations.md:151-152`; `IndexCheckpoints.scala:62`). The annotation reuse hash includes `claim.profile` and the embedding reuse hash includes the space id (`IndexCheckpoints.scala:88-92`). Inference: today an embedding-only change re-runs the annotation model over the whole archive as well.

## 4. Embedding call sites

Exactly three callers of `Embedder` exist (pattern `embedder\.` over `server/src/main`).

| Site | Method | Purpose | Batch |
|---|---|---|---|
| `Worker.Windows.embed` (`Models.scala:375-396`), call at `:387` `embedder.documentsGuarded(claim.owner,batch.map(_.text),…authorizeModelDispatch…)` | indexing | `IndexEmbedding` | `chunks.grouped(config.indexing.embeddingBatchSize)` (`:377-378`), 1..16, default 16 |
| `Application.archivePlan` (`Application.scala:117-123`), call at `:121` `embedder.query(reader,text)` per text operand | Archive / ArchiveSearch | `QueryEmbedding` | 1 per operand |
| `Application.query` (`Application.scala:124-130`), call at `:127` `embedder.query(identity.user.id,q.query)` unless Lexical | Search / ScopedSearch | `QueryEmbedding` | 1 |

`Related` uses Lexical mode and embeds nothing (`Application.scala:104-112`). `archivePlan` maps any failure to `unavailable` "query embedding unavailable" (`:121`); `query` has no such mapping.

**Implementation (`OpenAIEmbedder`, `Models.scala:140-157`)**
- Prefixes are added here: `text.map(config.embedding.documentPrefix+_)` (`:143`), `config.embedding.queryPrefix+text` (`:146`).
- Hard bounds: each input at most 16384 UTF-8 bytes including prefix (`:149`); 1..16 inputs (`:150`).
- Payload from `EmbeddingCodec.payload(cfg.model,text,cfg.dimensions,cfg.sendDimensions)` (`:151`); it adds `"dimensions"` only with `sendDimensions` (`shared/model-http/src/main/scala/ponygirls/retrieval/ModelHttp.scala:82-85`).
- The response is validated by `EmbeddingCodec.decode(json,text.size,cfg.dimensions)` (`Models.scala:153-155`).
- No endpoint is asked what model it serves; no `/v1/models` call exists (pattern `v1/models|/models` not searched beyond the embedder; the embedder issues only the POST above).

**Wrapping (`ModelHttp.postDecoded`, `Models.scala:77-116`)**
- Admission: `admission.request(context.purpose)` (`:78`). Index and query embedding share one semaphore of `embeddingRequests` permits (`ModelAdmission.scala:22,30`). Annotation and MCP test share another of `annotationSessions` (`ModelAdmission.scala:21,29`).
- Telemetry: `Resource.makeCase(telemetry.begin(context))`, with `telemetry.finish(ticket,outcome,usage)` for Succeeded, Errored and Canceled (`Models.scala:90-96`). Usage is parsed from the response's `usage` object (`:102`).
- Deadline: `cfg.timeoutSeconds` for the whole request (`shared/.../ModelHttp.scala:73`, `model-timeout`). Response bound `cfg.maxResponseBytes` (`shared/.../ModelHttp.scala:68-69`, `model-response-bound`).
- With `indexing.providerBackoff` the HTTP status is captured as `ModelHttpStatus` (`Models.scala:72,79-83,109`).

**Indexing-only wrappers**
- Budget before any part: `IndexingBudget.window(chunks.size,delta.context.size,dimensions)` against `maxIndexingBudgetBytes` (`Models.scala:379-382`).
- Checkpoint per part: `accepted(key)(…)`, key from `IndexCheckpoints.embedding(claim,index,part,<space id>,batch)` (`Models.scala:384-388`).
- `CheckpointJson.validateVectors(vectors,batch.size,dimensions)` (`Models.scala:385`; `IndexCheckpoints.scala:183-184`).
- `answers.observed(IndexingStage.Embedding)` for the lane cool-down (`Models.scala:386,825-856`).
- Worker lanes: `List.tabulate(config.indexing.annotationSessions)(lane)` (`Models.scala:806`), each under `admission.annotationSession` (`Models.scala:735,753`).

## 5. Existing telemetry and model status

**Server, in memory**
- `ModelTelemetry` (`ModelTelemetry.scala:114-119`), sole implementation `InMemory` (`:169`) over a `Ref` (`:152-155`).
- Keys: `ModelCallContext(ownerId, purpose)` (`:16`); purposes `IndexAnnotation, IndexEmbedding, QueryEmbedding, McpTest` (`:10-15`). Comment: "These purposes identify local callers, not provider models or physical GPU work." (`:9`). Nothing is keyed by model or stage.
- Window: `bucketMillis = 100L`, `bucketCount = 100L` (`:121-122`); older buckets are dropped (`:162-167`). Retention is at most 10 s, and nothing survives a restart.
- Per (owner, purpose) (`:109-112`): `inFlight`, `finishedCalls`, `failedCalls`, `cancelledCalls`, `invalidUsageCalls`, and token windows `input`, `output`, `reasoningSubset`, each `(knownTokens, reportedCalls, unknownCalls, tokensPerSecond, sampleAgeMillis)`. Snapshot fields: `observedAt, processStartedAt, windowStartAt, windowEndAt, coveredMillis, bucketMillis`.
- Token counts come only from the provider's `usage.prompt_tokens`, `completion_tokens` and `completion_tokens_details.reasoning_tokens` (`:32-49`).
- No latency: a call's start time is kept (`Active(context,startedMillis)`) and used only to clamp the finish time (`:193`). No duration or percentile is produced.
- Snapshots are per caller: `telemetry.snapshot(identity.user.id)` (`ModelUsageView.scala:9`). No cross-owner or operator view exists.
- Wired in `ChroniclePlugin.scala:26-33`.

**Persisted**
- No telemetry table: pattern `usage|telemetry|metric|latency|duration` over `chronicle/migrations/*.sql` has no match.
- Durable job facts only: `ch_jobs` state, attempts, error, `failure_stage`, `completed_windows`, `total_windows`, `transient_failures` (`001.sql:11`; `003_index_progress.sql:1-2`; `010_index_checkpoints.sql:3`; `029_transient_failures.sql:9-10`), and `ch_annotation_attempts` (`015_annotation_attempts.sql:2`).

**Log lines (not stored by the service)**
- `window failed … stage=… code=… reason=… httpStatus=…` (`Models.scala:266`).
- `publication switched … seconds=…` (`Models.scala:587-589`).
- `client operation transport=… operation=… outcome=… millis=… user=…` for failures or operations of 1 s or more (`OperationRecord.scala:23-32`; `CONTRACT.md:137`).

**Delivery**
- One Baboon operation: `Operation.ModelUsage {}` → `Result.ModelUsage { result: ModelUsageResult }` (`chronicle.baboon:152,199`), handled at `Application.scala:29`, Read scope required (`ModelUsageView.scala:8`), over the browser WebSocket `/api/ws` (`Http.scala:292`), classed as a control operation (`BrowserRpc.scala:30-33`).
- Types: `ModelPurpose`, `ModelRateBasis`, `TokenRateWindow`, `ModelUsageSlice`, `IndexingSettings { annotationSessions embeddingRequests embeddingBatchSize }`, `ModelUsageResult` (`chronicle.baboon:381-400`). No field carries a model name, revision, dimension or profile.
- No HTTP route for metrics or model status exists in the route list (`Http.scala:178-308`).
- Queue depths come from the database through `Activity` (`JobCounts`: total, queued, running, failed, complete and lease subsets; `Activity.scala:228-231`).
- Model name and revision are exposed only in `McpTestCatalog { instanceId model modelRevision maximumOutputTokens reasoningPolicy … }` (`chronicle.baboon:433-436`), built from the annotation `ModelConfig` (`McpTestWire.scala:27-28`; `ChroniclePlugin.scala:53`).

**Dashboard**
- Activity → Model usage (`ModelUsage.tsx:53-72`): one table "Completed model call usage" with rows Annotation, Document embedding, Query embedding, MCP test and columns In flight, Input, Output, Reasoning, Finished, Failed, Cancelled, Invalid usage (`:64-66`). The header shows observed time, window bounds, covered ms, basis and process start (`:56`). A card "Indexing settings" lists the three capacity values (`:68-69`).
- It polls every 4 s (`USAGE_POLL_MS = 4_000`, `:9`) while Overview or Usage is shown (`activity/Activity.tsx:79`). Each read replaces the previous sample; a failed read erases it (`ModelUsage.tsx:15-18,30`).
- Activity → Overview "Model usage · last N s" card: tiles In flight, Input and Output tokens per second, summed over purposes (`activity/Overview.tsx:51-67`).
- The annotation model's name and revision appear only on the MCP tab: `<dt>Model</dt><dd>{catalog.model}</dd><dt>Revision</dt><dd>{catalog.modelRevision}</dd>` (`McpTester.tsx:178`).
- The embedding model's name, revision, dimensions and prefixes are displayed nowhere (pattern `[Ee]mbedding` over `chronicle/web/src/*.{ts,tsx}`: only purpose labels, settings labels and two prose strings).
- Profile ids appear as opaque hashes: Jobs "Profile" column and detail (`activity/Jobs.tsx:102,130`), the switch dialog (`OwnerProfileSwitch.tsx:100`), the rebuild dialog (`OwnerReindex.tsx:47`).
- "Model" in Archive and session views is the recorded source model of the archived session, not Chronicle's (`Archive.tsx:78`; `Conversation.tsx:338`).

**Charts**
- No historical chart exists. `chronicle/web/package.json:24-27` has only `react` and `react-dom` as dependencies.
- Pattern `svg|chart|sparkline|canvas|polyline|d3|recharts|uplot` over `chronicle/web/src` finds only the icon sprite (`Icon.tsx:5`, `Glyph.tsx:5`, `Search.tsx:28`), a canvas used for text measurement (`TableColumns.tsx:81`) and the word "canvas" as page ground (`App.tsx:36-37`).
- `shared/ui-web` and `shared/account-web`: only `icons.js` and the `--bg-canvas` token (same pattern).
- Existing graphic primitives: a stacked CSS bar `.bar` with segments (`activity.css:74-79`; `activity/Overview.tsx:35-42`), `.progress` (`activity.css:44-47`), and `.tiles`/`.tile` (`shared/ui-web/components.css:267-277`).

## 6. Dashboard architecture

- **Stack:** React 19.3.1, Vite 8.3.5, TypeScript 7.0.2, `@vitejs/plugin-react` (`chronicle/web/package.json:24-36`; `vite.config.ts`; `README.md:3`). Function components with hooks; no state or router library.
- **Navigation:** a hash router `#/<view>[/<segment>][?<query>]` with views `archive, search, activity, access, mcp, session` and Activity sections `overview, collectors, jobs, usage, maintenance` (`router.ts:4-8`). Main nav at `App.tsx:33-34,137`; Activity tabs at `activity/Activity.tsx:26-28,96`. Views are retained when hidden (`App.tsx:298`).
- **Server communication:** one WebSocket `/api/ws` (`transport/browser.ts:29,44`) carrying generated envelopes; version from `ClientEnvelope.BaboonDomainVersion` (`transport/baboon.ts:9`). Reads are `read(connection, new Operation_X(), reply => …)` (`client.ts`; e.g. `ModelUsage.tsx:30`). Polling, no push: Activity every 4 s (`progress.ts:10`; `README.md:54`).
- **Plain HTTP exceptions:** profile switch (`OwnerProfileSwitch.tsx:46,63`), session refresh (`session-renewal.ts:64`), raw download (`raw-download.ts:67`), account profile (`App.tsx:73`).
- **Contract:** `chronicle/models/chronicle.baboon` (`model chronicle.api`, `version "1.9.0"`, lines 1-2) with `models/lock.json`. Generated Scala in `generated/scala/chronicle/api/`, TypeScript in `generated/typescript/chronicle/api/`; both checked in (`CONTRACT.md:3`; `chronicle/README.md:32`). The web re-exports them through `src/api.ts`.
- **Generation:** `BABOON=<pinned 0.0.200> scripts/generate.sh`; the executable's SHA-256 is checked (`scripts/generate.sh:4-8`).
- **Version rule:** "Edit this single schema in place for this owned deployment rather than adding historical API versions" (`CONTRACT.md:273`). The dashboard negotiates only the current version (`web/README.md:54`).
- **Codec check:** `scripts/test-codecs.sh:5` and `scripts/codec-fixtures.mjs:15-16` (one `.baboon` file; no `v\d`/`from_` generated files). Generated Scala compiles separately under Scala 2.13 (`chronicle/README.md:7`).
- **Tests:**
  - Node tests: `node --test tests/*.test.ts` (`package.json:10`), 30+ files in `chronicle/web/tests/`.
  - Browser tests: Playwright-core scripts in `tests-browser/`, run by `run-all.mjs` (`package.json:11-22`; `README.md:88`), against scripted fixtures (`fixture.mjs`, `goal50-fixture.mjs`).
  - `ui-capture/`: a screenshot harness with a seeded fixture (`ui-capture/README.md:1`; `seed.mjs`; `scenes-activity.mjs`).
  - End-to-end with a real server: `chronicle/tests/workflow.test.ts`.
- **Shared UI:** `vite.config.ts:10-17` serves and bundles `shared/account-web` (`account.js`, `account-client.js`, `account.css`) and `shared/ui-web` (`tokens.css`, `components.css`, `theme-init.js`, fonts, and `icons.svg` generated from `icons.js`); linked from `index.html:2`. The account page mounts in an outlet (`App.tsx:313`).
- **Style rule:** `shared/ui-web/README.md:21` forbids inline `style=""` and `<style>`; dynamic geometry goes through `element.style.setProperty` (`activity/Overview.tsx:33,40`). Chronicle's own CSP is `default-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; …` (`Http.scala:421`).

## 7. Search path

**Embedding the query:** `Application.query` and `Application.archivePlan` (section 4), before the store is called.

**PostgreSQL, Search (`PostgresSearch`, `Search.scala`)**
- `run` (`:388-427`): the `IndexProfiles.semantic` guard and `SemanticLeg.configure` (`:391-394`), then the statement.
- `statement` (`:324-345`):
  - Index pass (`:332`): `ann AS MATERIALIZED(SELECT … FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND <compatible(ch.profile)> AND <authorized> ORDER BY l2_normalize(ch.embedding)::halfvec($dimensions) <=> l2_normalize(?::vector)::halfvec($dimensions) LIMIT 1000)`. The distance expression is `CandidateSql.annDistance` (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/CandidateSql.scala:12-15`).
  - Exact pass (`:335`): `… ORDER BY ch.embedding <=> ?::vector, <tie-break> LIMIT 1000` over `visibleChunks` (`:347-348`).
  - Hybrid adds a lexical leg with the same `vector_dims` and compatibility predicates (`:339`).
  - Rerank: `embedding <=> ?::vector AS distance` on the full-precision vectors, RRF for hybrid (`CandidateSql.scala:16-29`).
- `visibleCount` (`:351-355`) and `legacyStatement` (`:356-369`, the exact oracle, used only by tests).
- Short-leg completion: `SemanticLeg.complete` (`SemanticLeg.scala:50-63`); the second pass raises scan budgets under a 5 s deadline (`:66-86`).

**PostgreSQL, Archive expressions (`PostgresArchiveIndex`, `ArchiveIndex.scala`)**
- One leg per text operand: Index pass `:336`, Exact pass `:339`, `visibleCount` `:304-308`, guard `:431-434`.

**Dimension-dependent constructs**
- `vector_dims(ch.embedding)=$dimensions` in every leg and count.
- `::halfvec($dimensions)` on both sides of the ANN order; it must match the index expression `(l2_normalize(embedding)::halfvec($dimensions)) halfvec_cosine_ops` (`PostgresLifecycle.scala:107`).
- `?::vector` casts for the query vector (untyped).
- Query vector length equals the configured dimensions (`Search.scala:216-219`).
- Bound `maxDimensions = 4000` (`Retrieval.scala:65`; `Search.scala:124`).

**Candidate-window constants** (`Retrieval.scala:81-94`; re-exported `Search.scala:123-137`)
- `candidatesPerLeg = 1000`; `rankingLimit` 1000 semantic, 2000 hybrid (`Search.scala:137`); offset must be below it (`Search.scala:209`).
- `exactScanChunks = 20000`, `efSearch = 200`, `maxScanTuples = 200000`, `scanMemoryMultiplier = 4`, `reciprocalRankConstant = 60`.
- Session settings: `SET LOCAL hnsw.iterative_scan = strict_order`, `hnsw.ef_search`, `hnsw.max_scan_tuples`, `hnsw.scan_mem_multiplier` (`CandidateSql.scala:30-34`; `SemanticLeg.scala:37-40`).
- Second pass: `SemanticLegBudget(maxScanTuples, exactScanChunks, 1000000, 64, 5000)` (`SemanticLeg.scala:17`).

**ClickHouse:** no search implementation exists (pattern `SearchIndex|semantic|Semantic` in `storage/clickhouse`: only the comment at `ChronicleKinds.scala:316`). `chronicle/README.md:763` lists `SearchIndexContract` and `ArchiveIndexContract` among suites without a ClickHouse leg.

## 8. Tests and fixtures touching embedding identity

**Identity and registry**
- `IndexProfilesTest.scala`: one executable policy and annotation change (`:6`); every space field changes the id, endpoint/credential/timeout/bound do not (`:15`); unverified descriptors (`:32`); retired v1 rows refuse start (`:41`); old formats (`:73`); immutable registration (`:106`).
- `ModelHttpTest.scala:62` (fixed-dimension endpoints, explicit `sendDimensions`), `:81` (default `sendDimensions`, changes profile identity), `:49` (response count, indices, dimensions).
- `ProblemPassageHttpTest.scala:91-92` (annotation change: new profile, same space); `ProblemPassagesTest.scala:334`.
- `LegacyFreeCheckTest.scala:110-114` (descriptor shapes for `scripts/check-legacy-free.sql`).
- ClickHouse: `storage/clickhouse/ClickHouseStartTest.scala:98,125,171-172`; `ClickHouseIngestTest.scala:263`.
- Contract model: `ArchiveContract.scala:464-466`.

**Targets, switch, rebuild**
- `OwnerProfilesTest.scala`: restart keeps targets (`:145`); semantic readability (`:156`); incompatible published profiles refuse (`:184`); annotation-only change keeps semantic reads (`:220`); rebuild behaviour (`:16-133`).
- `OwnerProfileSwitchHttpTest.scala:81,150,174,216`.
- `ReindexCohortTest.scala`, `OwnerReindexActionsTest.scala`, `OwnerTargetConcurrencyTest.scala`, `PassagePostgresBoundaryTest.scala`, `WindowReuseTest.scala:270-272`.
- `PostgresBehaviorTest.scala:113-115` (embedding revision changed, then rebuild) and `:343-348`.
- `OwnerIndexingJobsTest.scala:76`, `ActivityClaimOrderTest.scala:343`, `ActivitySnapshotDifferentialTest.scala:97,146`, `RetryFailedJobsTest.scala:13`.

**Search and dimensions**
- `SearchIndexTest.scala:455,710`.
- `IndexedSearchTest.scala`: 32-dimension index-name assertions (`:128-142`); a 2048-dimension case asserting `ch_search_hnsw_d2048` and `halfvec(2048)` (`:174-195`).
- `IndexedSearchSnapshotTest.scala:82`, `GenerationLineageTest.scala:284,391`, `SemanticLegBudgetTest.scala`.
- Reference model `MemorySearch.scala:77,152,250`.

**Model HTTP fixtures**
- In-process http4s apps via `Client.fromHttpApp` (e.g. `ProblemPassageHttpTest.scala:56`, `PassageWorkerTest.scala:138`); helpers `ModelFixtures.scala:11` and `ProviderBackoffFixtures.scala:139-151`.
- Most suites stub the `Embedder` trait directly with fixed 3-dimension vectors (e.g. `VersionedSearchTest.scala:35`, `PostgresBehaviorTest.scala:37`).
- Test configuration: `Fixtures.scala:95`.
- Node end-to-end fakes: a loopback `/v1/embeddings` server returning 3-dimension vectors (`chronicle/tests/workflow.test.ts:128-131,189`; `indexing-recovery.test.ts:116-118,170`).
- Real-model suite `chronicle/tests/cuda/` asserts `dimensions == 2048`, `sendDimensions == false` and the Nemotron prefixes (`cuda/support.ts:18-21`).
- `scripts/upload-bounds.py:63` uses `DIMENSIONS = 768` with its own embedding server (`:455-480`).

**Telemetry**
- `ModelTelemetryTest.scala`, `ModelUsageViewTest.scala`, `ModelAccountingHttpTest.scala:59,85`, `ModelAdmissionTest.scala`, `ModelGraphTest.scala:13`, `ModelTransportTest.scala`, `ProviderUsageTest.scala`, `VersionedSearchTest.scala:126`.

**Dashboard**
- No test asserts an embedding model name (none is displayed).
- Model usage: `chronicle/web/tests/goal50.test.ts:104-121`; `tests-browser/activity.mjs:522-559`; fixture `tests-browser/goal50-fixture.mjs:20-22,43`; capture `ui-capture/seed.mjs:105-111`, `scenes-activity.mjs:78-79`.
- Maintenance: `tests-browser/activity-maintenance.mjs`.
- MCP model and revision display: `tests-browser/access-mcp.mjs`, `tool-catalog.mjs` (not opened; named in `web/README.md:88`).

## 9. Constraints for a change (observed facts)

**DDL and SQL with a dimension**
- The per-dimension partial HNSW index is created inside the start transaction, and nothing drops former ones (`PostgresLifecycle.scala:106-107`). `IndexingCapacity.publicationStatementTimeout` notes "after a database restart the vector index is read from disk" (`Core.scala:98-99`).
- Every semantic statement has `vector_dims(...)=$dimensions` and `::halfvec($dimensions)` (`Search.scala:332,335,339,354`; `ArchiveIndex.scala:306,336,339`; `CandidateSql.scala:12-15`).
- Duplicated outside the server: `chronicle/eval/relevance/SearchDiagnostics.scala:91,102`; `scripts/upload-bounds.py:2415-2495`.
- ClickHouse table name and `CHECK length(embedding) = d` per dimension (`ChronicleKinds.scala:317`; `Tables.scala:73`); tables are created only for dimensions of declared profiles (`ClickHouseStorage.scala:471`).
- Exact rerank uses the stored full-precision `vector` (`CandidateSql.scala:28`). Stored vectors are whatever the endpoint returned; the server performs no truncation or re-normalisation (`Models.scala:152-155`; `IndexCheckpoints.scala:183-184`). Docs: "Truncated output requires a matching dimension/profile and appropriate normalization at the embedding service" (`docs/operations.md:597`).

**One configured dimension per process**
- `config.embedding.dimensions` is read as a single value by the worker (`Models.scala:206,407`), search (`Search.scala:211-219`), the catalog (one profile, `IndexProfiles.scala:24-29`) and the lifecycle.

**Byte bounds that depend on dimensions**
- `IndexingBudget.window(pieces,spans,dimensions) = pieces*(8*dimensions+13312)+spans*256` (`Models.scala:37-48`), checked against `maxIndexingBudgetBytes` (`Models.scala:379-382`).
- `embedding.maxResponseBytes` is an operator value (example 1048576 at `config.example.json:14`; Nix default 4194304 at `nix/nixos/chronicle.nix:18`). That response size scales with batch size times dimensions is an inference.
- Checkpoint values hold vectors as JSON text (`IndexCheckpoints.scala:181`). ClickHouse stages them in rows of `Work.ValueRowChars` (`ChronicleWorkRows.scala:13-14`); a measurement cites "16 pieces of 1 024 dimensions (190 KiB of text)" (`chronicle/README.md:510`).
- `scripts/upload-bounds.py:159-162` estimates with `8 * dimensions`.

**Persisted descriptor formats and hashes**
- `embedding-space-v2`, an 8-element array (`Retrieval.scala:39-40`), stored in `ch_embedding_spaces.descriptor` and ClickHouse `ch.space`. Verification rejects any other shape (`Retrieval.scala:48-59`).
- `index-profile-descriptor-v2` and `context-aware-problems-profile-v2` (`IndexProfiles.scala:26,31`), stored in `ch_index_profiles`, which has a `policy` CHECK (`007_owner_profiles.sql:8`; `011_context_coverage.sql:1-2`).
- Profile ids are stored in `ch_owner_targets.profile`, `ch_jobs.profile` (in its unique key), `ch_generations.profile`, `ch_search_chunks.profile`, `ch_reindex_requests.target_profile` (`ReindexCohort.scala:71`) and inside checkpoint input and content hashes (`IndexCheckpoints.scala:84-92`).
- Registered rows are immutable by id (`IndexProfiles.scala:65-70`; `ClickHouseStorage.scala:531-541`).
- Shape checks duplicated in `scripts/check-legacy-free.sql:35-54` and `chronicle/eval/relevance/workflow_v3.py:30,444-454`.

**Behaviour bound to identity today**
- Targets are per owner, and a change needs each owner's browser-confirmed rebuild (`Auth.scala:397-404`; `ReindexCohort.scala:47-75`). Start-up never retargets (`PostgresLifecycle.scala:136`).
- The profile id binds the embedding space and the annotation identity in one hash (`IndexProfiles.scala:30-31`); reuse hashes include the profile (`IndexCheckpoints.scala:88-89`); a rebuild reuses nothing (`IndexCheckpoints.scala:62`).
- The semantic guard refuses reads while any visible target or publication is in another space (`IndexProfiles.scala:92-95`).
- An owner on an unexecutable target is refused ingest, Activity and retries (section 3).
- Managed vLLM revisions already fold `dimensions`, `sendDimensions` and the prefixes into the revision string in Nix (`chronicle-models.nix:38-48`), so changing any of them changes `revision`, hence the space id.

**API and dashboard**
- No API type carries model identity for embedding (`chronicle.baboon:381-400`). Adding one edits the single schema in place and regenerates both trees with the pinned generator (`CONTRACT.md:273`; `scripts/generate.sh`).
- Fixtures that construct `ModelUsageResult` and `IndexingSettings` positionally: `web/tests/goal50.test.ts:102`, `tests-browser/goal50-fixture.mjs:22`, `ui-capture/seed.mjs:107`, `server/src/test/fixtures/api14-*.json`.
- Telemetry is per (owner, purpose), 10 s, in memory (`ModelTelemetry.scala:16,121-122,169`). There is no table, retention or clock for history.
- There is no charting code; the shared style rule forbids inline styles (`shared/ui-web/README.md:21`).

**Documentation stating current behaviour**
- `chronicle/docs/operations.md:54-70` and `:613-637` (Nix examples with Nemotron, `dimensions = 2048`).
- `:597` (dimensions, `sendDimensions`, "do not invent Matryoshka metadata", EmbeddingGemma 2 at 768 with its prefixes).
- `:599` ("a revision string is an operator assertion … Chronicle cannot detect a server silently replacing weights behind the same model name").
- `:603` (managed roles), `:646` (halfvec HNSW, 4000 bound), `:678` (profile switch versus rebuild; "Startup does not retarget existing owners"), `:146-152` (reuse and rebuild).
- `chronicle/README.md:844` (search), `:848` (`dimensions`/`sendDimensions`, "the flag participates in profile identity"), `:852` (identity changes require explicit owner intent), `:854` (rebuild), `:205-218` (ClickHouse tables and kinds).
- `chronicle/CONTRACT.md:159-161` (profile switch).
- `chronicle/web/README.md:45` (Model usage view; its Maintenance bullets were not line-located).
- `chronicle/docs/cuda-validation.md:46,62`.
- Option descriptions in `nix/nixos/chronicle.nix:15,120-123` and `nix/nixos/chronicle-models.nix:173`.

**Nix options**
- `nix/nixos/chronicle.nix:12-23,51-54,101-126` (typed embedding and annotation options and rendering).
- `nix/nixos/chronicle-models.nix:11-31,38-48,101,118-122` (managed roles, derived revision, assertion).
- `nix/hm/chronicle-server.nix:24-32,125` (free-form `settings`, no embedding-specific options or assertions).
# Embedding models: identity reported by the service, fewer dimensions, models and performance in the dashboards

Status: **proposal, 2026-12-05. Nothing is implemented.** Written from the owner's request of 2026-12-04 and a
read-only survey of the four services. Section 8 lists what the owner is asked to decide; sections 4 to 6 say what the
assistant decided itself and why, so that each choice can be struck.

Provenance marks: **[C]** read in the code of `main` at `2cea0bd98` (by a survey agent, the lines named were read
again by the coordinator where the text says "checked"); **[D]** read in the deployment repository `paddock` at
`7c774bc`, which is a description and not the live state; **[L]** observed on a live service on 2026-12-05;
**[P]** a production figure quoted from `docs/drafts/20261204-2000-chronicle-word-search-spec.md` (not measured
again); **[V]** a figure published by the model's vendor; **[X]** measured in `ptx-experiments` in October 2026
(another repository, another workload); **[M]** measured by the assistant for this document; **[I]** an inference,
with its basis.

The survey reports are beside this file, in `20261205-0030-embedding-models/`: one per service
(`survey-*.md`) and the reading of Chronicle's indexing code (`chronicle-reembed-feasibility.md`).

## 1. What was asked

The owner, 2026-12-04:

1. "It should be easy to switch between embedding models/checkpoints. I guess we need an embedding service trait which
   also returns model identity/manifest, when we start embedding, we save active manifest. If we see that last saved
   manifest differs from what the service returns - it means that embeddings can't be used and we need to re-embed."
2. "currently we store long embedding gemma 2 vectors. […] I want to switch to lower dimensions to save space/improve
   latency. embedding gemma 2 is matryoshka, so we can cut dimensions. That might be not enough. In
   […]/ptx-experiments we did, among other things, distillation from qwen 8b to embedding gemma 2 […]
   Perhaps, we can repeat the trick?"
3. "The UIs of the services should allow the users to see what models are currently in use and their performance stats
   (currently only chronicle does that and it does not show historical performance charts, only just in time
   readings)."

And the same day: "we cannot reuse our checkpoints from ptx-experiments, they were distilled and fine-tuned for web
search. For our search we will need different benchmarks/tuning."

## 2. What exists today

### 2.1 Identity is what the operator wrote into each service's configuration

- The shared layer names an embedding space by seven configured values: model, revision, dimensions, `sendDimensions`,
  query prefix, document prefix, normalization. Its id is the SHA-256 of
  `["embedding-space-v2", …those seven]` (`shared/retrieval-core/…/Retrieval.scala:38-40`, checked). A retrieval
  profile is that space plus a corpus policy.
- No service asks the embedding endpoint what it serves **[C]**. The endpoint is plain vLLM behind
  `/v1/embeddings`; Chronicle's operations guide says so itself: "Chronicle cannot detect a server silently replacing
  weights behind the same model name" (`chronicle/docs/operations.md:599`).
- The identity is spelled out per service. In the team deployment the revision is assembled by hand as
  `<commit>:vllm-0.32.0:bf16:text-only:8192:mean:768` **[D]** (`deploy/team-services/render.py:47`).
- Live check **[L]**: a semantic hit of the team's Haystack and one of its Manure both carry the space id
  `dd7f554c…26be`. That is exactly the hash of `google/embeddinggemma-2`, that revision string, 768 dimensions,
  `sendDimensions=false`, the prefixes `task: search result | query: ` and `title: none | text: `. So Haystack,
  Manure and Chronicle (all 12,350 published generations and both owners' targets are on that space **[M]**) embed
  with the same model settings today. (The `paddock` files read
  configure no embedding for Haystack and Manure; where their live configuration comes from was not established.)

### 2.2 Haystack, Manure and Blabber already embed again when the configured identity changes

Read in all three and in both shared index adapters **[C]** (`PostgresRetrieval.scala:148-174, 398-421`, checked):

- At every start each service projects everything it holds again. A source whose stored target profile differs from
  the configured one gets a new indexing job; the worker embeds it again after the service is up.
- Semantic and hybrid queries read only publications of the configured profile (`ch.profile=?` and
  `vector_dims(...)=d`). Old vectors are never ranked against a new model. What is not embedded again yet is counted
  as `pending`; lexical search is unaffected.
- No operator step exists or is needed, although four documents say a change "requires explicit rebuild/cutover".
- Nothing is cleaned up afterwards: on PostgreSQL the accepted vectors of finished jobs (a second copy of every
  vector), old generations, old profile rows and the HNSW index of the former dimension stay; on ClickHouse nothing is
  collected at all.
- What is missing is therefore not the rebuild but (a) an identity that comes from the service, (b) a record of the
  identity in use, (c) a defined behaviour when the service's identity changes while a server runs.

### 2.3 Chronicle is where a switch is hard

**[C]** (`IndexProfiles.scala` read in full by the coordinator; the rest by the survey):

- Chronicle's profile id binds the embedding space and the annotation model in one hash.
- After a start with another embedding space the owners keep their old target profile. Their old jobs are never
  claimed, their ingest is refused while their indexing is on, and semantic and hybrid search is refused as a whole
  (`unavailable`) while any visible owner or publication is still in another space (`IndexProfiles.scala:92-95`).
- "Switch without backfill" refuses another embedding space. The only way forward is "Rebuild archive index", per
  owner, confirmed in a browser session.
- That rebuild takes no earlier work: it runs the annotation model again over the whole archive
  (`IndexCheckpoints.scala:62, 88-92`). An embedding-only change therefore costs a complete re-annotation today **[I]**.
- Chronicle's contract is that a semantic answer is never partial: "Search modes do not silently degrade"
  (`Mcp.scala:232`, checked); a leg that cannot be completed answers `unavailable`.
- A new publication of a session removes the replaced generation's search rows only; its rows in `ch_chunks`
  (text, word list, vector) stay unless an owner's rebuild retires them, and embedding checkpoints are never deleted
  (`PassageStorage.scala:388-394`, `ReindexCohort.scala:94-101`).
- Scale **[P]**: 5.8 million passages; `ch_chunks` 128 GB; `ch_search_chunks` 47 GB with an HNSW and a GIN index.

### 2.4 Where the vector bytes are

Measured on the team's Chronicle database on 2026-12-05 00:33 UTC **[M]** (PostgreSQL 18.7; read-only, by the owner's
answer to inbox question Q425; statements and outputs in `20261205-0030-embedding-models/production-readings/`).
The database is 400.0 GiB.

| Relation | Rows | Heap | Out-of-line values | Indexes | Total |
|---|---:|---:|---:|---:|---:|
| `ch_chunks` (text, word list and vector of every piece) | 17.45 M (estimate) | 19.2 | 107.9 | 2.9 | 130.0 GiB |
| `ch_index_checkpoints` (accepted work of indexing runs) | 0.82 M (counted) | 0.4 | 107.5 | 0.1 | 108.0 GiB |
| `ch_search_chunks` (what search reads) | 5.94 M (estimate) | 3.9 | 30.8 | 13.2 | 47.9 GiB |

- Indexes of `ch_search_chunks`: the HNSW index `ch_search_hnsw_d768` 9.8 GiB, the text index 3.1 GiB.
- Checkpoints, counted by stage: 639,068 embedding parts holding 145.9 GiB of JSON text, 103.4 GiB as stored (20 bytes
  of text for each component); 185,572 annotation decisions in 0.17 GiB.
- A stored vector of 768 4-byte components is 3,080 bytes, kept out of line and uncompressed. So, computed from the
  row counts **[I]**: about 50 GiB of `ch_chunks` and about 17 GiB of `ch_search_chunks` are vectors.
- `ch_chunks` has three times the rows of the search table: about 11.5 million of its rows are pieces that search no
  longer serves (replaced generations and replaced ranges, kept so that an earlier view of a session stays readable).

**Vectors take about 180 of the 400 GiB, and search reads 27 of them:**

| Where | Size | Who reads it |
|---|---:|---|
| text copies in the checkpoints | 103 GiB | the publication of the same run; later only a run that publishes the session again from its start, to save an embedding call |
| `ch_chunks.embedding` of pieces that search no longer serves | about 35 GiB | nothing |
| `ch_chunks.embedding` of the pieces search serves | about 17 GiB | the next incremental publication of the session |
| `ch_search_chunks.embedding` | about 17 GiB | the exact pass of every semantic search |
| the HNSW index | 9.8 GiB | every semantic search |

What this means for the request:

- The largest saving needs no model change: **103 GiB**, a quarter of the database, is a text copy of vectors that
  search never reads. The next largest, about 35 GiB, are vectors of pieces that search no longer serves.
- A smaller dimension works on the remaining 44 GiB: 256 dimensions would save about 29 GiB of it, 128 about 37.
- Embedding everything again under today's code would first *add* a checkpoint copy and a second set of chunk rows
  (of the order of 50 GiB at 256 dimensions **[I]**), because nothing is removed. Removal has to come with the switch
  or before it.

The shared index of the other three services keeps every vector twice (`pony_retrieval_accepted`,
`pony_retrieval_chunks`) plus one HNSW index per dimension **[C]**. Their corpora are small (Haystack: 278 records in
the semantic window **[L]**); their vector storage is negligible at any dimension. **The space question is
Chronicle's**; whether vector length limits its search latency is not measured (section 9).

### 2.5 What truncation is known to cost

EmbeddingGemma 2 is trained for 768, 512, 256 and 128 dimensions; a shortened vector must be normalised again **[V]**.

| | 768 | 512 | 256 | 128 |
|---|---:|---:|---:|---:|
| MTEB (eng, v2), mean over tasks **[V]** | 68.46 | 68.41 | 67.78 | 65.68 |
| MTEB (code, v1), mean over tasks **[V]** | 78.68 | 77.24 | 76.18 | 71.41 |
| MTEB (eng, v2), stock model, measured in `ptx-experiments` **[X]** | 68.37 | 68.30 | 67.59 | 65.77 |
| the same after distillation from Qwen3-Embedding-8B **[X]** | 69.95 | 69.77 | 69.32 | 68.51 |

- Our texts are session transcripts, code and tool output; the code benchmark is the nearest public proxy. There 256
  dimensions cost 2.5 points and 128 cost 7.3.
- In `ptx-experiments` the distilled student at 128 dimensions equalled the stock model at 768 on the general
  benchmark **[X]**. That was a general-purpose corpus and then a web-search corpus; nothing of it says how either
  model ranks our passages.
- The served vLLM refuses a `dimensions` request for this model today: its configuration declares no Matryoshka
  dimensions, and vLLM 0.32 accepts the parameter only when it does (`vllm/pooling_params.py:175`, read in the
  packaged runtime). With the declaration added as a launch override, vLLM cuts and then normalises (read in
  `vllm/model_executor/layers/pooler/seqwise/heads.py:85-108`; not run).

### 2.6 Models and performance in the dashboards

**[C]**:

- Chronicle keeps a 10-second window of 100 ms buckets per (owner, purpose) in memory: calls, in flight, tokens as
  the provider reports them. No latency, no model name, nothing stored. Its dashboard shows these readings; the
  annotation model's name appears only on the MCP tab, the embedding model's nowhere.
- Haystack, Manure and Blabber pass a no-op telemetry to the embedding client. They have no status route. Their
  dashboards show the search modes and the `pending` notice only.
- No dashboard has chart code or a charting library. The shared interface rules allow no inline styles
  (`shared/ui-web/README.md:21`); SVG geometry attributes are not styles.
- One part of every dashboard is already shared across the four: the account pages (`shared/account-web`, plain
  JavaScript mounted into an outlet, over `/api/account/v1`).
- Blabber's wire contract is frozen (a change needs the contract owner's ruling); Manure's and Haystack's contracts
  are closed (older clients reject a changed answer).

## 3. What follows from the survey

1. The owner's sketch for item 1 is right and mostly maps onto machinery that exists: "saved manifest" is the profile a
   source targets, "differs" is another profile id, "re-embed" is the job a projection queues. The new parts are the
   service that reports its identity, the explicit record, and Chronicle.
2. "Easy to switch" is decided in Chronicle: without a way to embed again without annotating again, a switch costs a
   re-annotation of 5.8 million passages and a browser confirmation per owner.
3. Space: the measurement of 2.4 reverses the order of the levers. Removing copies of vectors that search never
   reads frees about 138 GiB of Chronicle's 400 without any model change; a smaller dimension then saves 29 to 37 GiB
   more. A model switch without that removal makes the database larger.
4. 256 dimensions by truncation is a plausible first step; 128 is where distillation would have to earn its place.
   Neither is known for our queries: there is no benchmark of our own search beyond 12 questions on 25 synthetic
   sessions (`chronicle/eval/relevance/RESULTS.md`).
5. History needs new measurements (latency is not measured anywhere), new storage in each service, an interface and
   chart code; the account pages show how to build it once for four dashboards.

## 4. Design, part 1: the embedding service reports its identity

### 4.1 The manifest

A JSON document that the embedding service publishes about itself. It follows the owner's manifest plan of
2026-11-11 for another system (Manure artifact `aeae066d562f37947c64759ba62c2a38`): one record per model from which
every consumer derives its bindings; a checkpoint identity that is a hash over the verified files; the native width,
the stored width and the widths derivable from it by taking a prefix and normalising; the prompts as part of what the
model's name means; images and endpoints left to the deployment.

```json
{ "format": "embedding-manifest-v1",
  "model": "google/embeddinggemma-2",
  "revision": "914f7f89…:vllm-0.32.0:bf16:text-only:8192:mean:768",
  "dimensions": 768, "sendDimensions": false,
  "queryPrefix": "task: search result | query: ", "documentPrefix": "title: none | text: ",
  "normalization": "cosine",
  "details": { "name": "EmbeddingGemma 2", "weights": "sha256 of the verified file list",
               "runtime": "vllm 0.32.0", "dtype": "bfloat16", "pooling": "mean", "maxInputTokens": 8192,
               "nativeDimensions": 768, "matryoshka": [768, 512, 256, 128] } }
```

- **Identity is the existing space.** The seven values are exactly those of `embedding-space-v2`; the manifest's id is
  that space's id. `details` describe the model for people and take no part in the identity.
  *Why:* a deployment whose manifest repeats the values configured today keeps its space id, so introducing the
  mechanism embeds nothing again. A new descriptor version would change every id and force a full rebuild, or a
  mapping migration of the kind that was built and retired in November (`docs/drafts/20261105-2142-…`).
- **The prefixes and the dimension are the service's, not each client's.** A checkpoint is trained with its prompts
  and its dimensions; they are part of what a vector means. The shared client applies the prefixes the manifest
  names. A switch then changes one deployment, not four configurations.
- **`revision` is derived, not typed.** The publisher builds it from the verified weight files, the runtime and the
  serving settings (the NixOS module already derives its `managedRevision` this way,
  `nix/nixos/chronicle-models.nix:38-48`); for the first rollout the present string can be kept verbatim.
  *Why:* two checkpoints of one model share name, shape and norm; in November a service was believed to be on a new
  fine-tune while it served the old one, and the two agreed at cosine 0.98 (Haystack draft
  `corporate-activity:skill-draft-served-artifact-identity-audit`, quoted, not installed: "The service exposes a hash
  computed from the bytes it loaded: read that instead").

### 4.2 Where the manifest comes from

- **Reported.** The model server serves the manifest and stamps every embedding response with the space id
  (a response header). For vLLM this is a small ASGI middleware loaded with vLLM's own `--middleware` option; the
  launcher that already verifies the weight files before it starts vLLM (`nix/pkg/chronicle/model-runtime.py`) refuses
  to start when the manifest's weight digest is not the one it verified. No extra process and no proxy.
- **Declared.** For an endpoint that cannot serve a manifest (a third-party provider), the configuration states the
  seven values as today. The dashboards say "declared" for it.
- A service's configuration says which of the two it uses: the present keys mean declared; one new key,
  `manifestUrl`, means reported, and then the identity keys must be absent. No fallback from one to the other.
- Rejected: a proxy process in front of the model server (another hop and another deployment for what a middleware
  does); composing an identity from vLLM's `/v1/models` and `/version` (covers neither precision nor pooling nor
  prompts, and only vLLM).

### 4.3 The trait and the saved manifest

```scala
trait EmbeddingService {
  /** What the service serves, asked now. */
  def current: IO[EmbeddingManifest]
  /** A client bound to one manifest: it applies that manifest's prefixes and dimensions, and a call fails
    * `model-identity` unless the answer was produced under it. */
  def bound(manifest: EmbeddingManifest): EmbeddingClient
}
trait ManifestLedger {            // in a unit of work of the service's store
  def current: Option[AdoptedManifest]
  def adopt(manifest: EmbeddingManifest, at: Instant): AdoptedManifest
  def history(limit: Int): List[AdoptedManifest]
}
```

At start, before the index is opened:

1. Read the last adopted manifest from the store.
2. Ask the service, with a bound on the wait.
   - The same: go on.
   - Another one, or none saved: record it as adopted. The index is opened under its profile, and the projection at
     start queues everything to be embedded again (the existing mechanism of 2.2: Haystack, Manure and Blabber.
     Chronicle's start queues no job; what it does after an adoption is 4.4). One log line names both identities
     and the number of sources.
   - Not reachable: go on with the saved manifest, marked unverified. Without a saved one the service runs lexical
     only. *Why the saved manifest matters here:* a start during an outage of the model server must not be read as
     "no profile", which would supersede every job.
3. While the service runs, a watcher asks again every 30 s, and every embedding response is checked against the bound
   manifest. When the service reports another identity, the server **holds**: document embedding stops, semantic and
   hybrid queries are answered as each service answers a query whose embedding failed, status and log say "the
   embedding service serves another model; restart to rebuild". A restart adopts.
   *As built (corrected 2026-12-05; the first version of this sentence said that clients which chose the mode by
   default fall back to lexical "as they do today", which is not true of every client):* Haystack, Manure and Blabber
   answer with their existing reason of a failed query embedding, and Haystack's unified search answers a first page
   without a mode directive lexically, with that reason. Chronicle answers `unavailable` with a fixed message that
   says word search is not affected; its command-line client falls back to lexical for a defaulted hybrid search
   only on the three codes of a transport failure (`chronicle/cli/src/errors.ts`), so during a hold such a search is
   refused and the user asks for `--mode lexical`. Whether that client should fall back during a hold as well is
   put to the owner with the questions of the model-change specification.

*Why hold instead of rebuilding at once:* an unintended change of the model server (a wrong rollout) then costs
nothing: put the old model back and everything continues, no vector was replaced. A deliberate switch is one more
restart, which a rollout performs anyway. The alternative is a server that exits by itself when it has seen the new
identity for a set time and rebuilds after its supervisor restarts it: owner decision D1.

The ledger is a small port with three implementations (in memory, PostgreSQL, ClickHouse), as the index port has;
Chronicle implements it on its own tables.

### 4.4 Chronicle

*Corrected on 2026-12-05 by the specification of this unit
(`docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md`, its section 13, checked by two reviewers);
where this section and that document differ, that document holds.* Four statements below are wrong as first written:
the publication's validation is of a decision's shape and of the text's bytes, and does not tie a decision to its
content (the matching rule does that, by a hash of the window's input); a decision without a content key can be
matched by the recomputed input hash **except** where its run accepted it under a profile id of the retired "model
identity v1", which no stored row names any more (at most about 2,650 to 3,627 published sessions; not counted);
the existing per-reader check would refuse for ever for a session that fails or has no job, so it is replaced, not
kept; and decisions that an unfinished job had accepted and not published must be taken by its successor as well,
which the first version of this section did not consider.

- The catalog's profile is built from the adopted manifest instead of the configuration.
- **An embedding-space change never calls the annotation model.** Passages, summaries and tags of what is published
  stay; vectors are replaced. Owners are retargeted at start without a confirmation, because the cost is local GPU
  time and database work only. "Rebuild archive index" stays as the way to annotate again.
- **How vectors are replaced: the normal indexing job, taking the annotation decisions of the published generation**
  (the feasibility reading's mechanism A2). What makes it possible **[C]**:
  - the annotation input and the cutting of a session into windows do not depend on the embedding configuration, so a
    job under the new profile meets exactly the inputs the published decisions were accepted for;
  - a job under a new profile cannot take the old generation as its incremental parent (`p.profile=?`,
    `Database.scala:719`), so it publishes a whole new generation and vector spaces never mix inside one;
  - the publication validates every window's decision against the source again.

  What blocks it today: the reuse key holds the profile id, the lookup filters by profile, and the reference read
  re-checks the key (`IndexCheckpoints.scala:88-89, 108, 145`).
- **Reuse or fail.** A job of this kind never calls the annotation model: a window whose earlier decision cannot be
  matched fails the job with a code of its own, and that session waits for a decision instead of being annotated
  differently without anyone asking.
- Rejected: a dedicated job that copies a generation with new vectors and replays nothing. It needs new chunk ids
  inside stored JSON, the carried-over state for later appends, new reads of the store on every backend, and still
  the normal job for every session whose head is ahead of its publication.
- **Search during the change keeps Chronicle's rule.** Lexical search is complete throughout. Semantic and hybrid
  search stay refused for a reader until everything that reader can see is embedded again (the existing check,
  per reader); the refusal and the dashboard say that a model change is in progress and how far it is. The
  alternative, partial results with a count as in the other three services, contradicts "never a partial answer"
  and is wrong by inclusion for a negated semantic term of an archive expression: owner decision D2.
- **What a model change leaves of the generations it replaces follows the owner's decision D8** (taken after this
  section was first written, and correcting it): their text stays, so that every earlier view of a session stays
  readable, and their vectors go with their search rows (unit E2). The text of what search served is then kept
  twice, once in the replaced generation and once in its successor: about 26 GiB a model change **[I]** (5.94 million
  pieces of about 4.7 KB without their vectors). The specification of this unit (C0) states that cost beside the
  alternative (a model change that removes earlier views as an owner's rebuild does).
- Costs read from the code, none measured: four passes over a session's source per job; one checkpoint write per 16
  vectors; 5.8 million insertions into the HNSW index; large sessions one at a time in one lane; the order is the
  claim order's (by source id by default), not "newest first". The search index for a new dimension is created
  inside the start transaction, over a 47 GB table.
- At 5.8 million passages of about 1.4 KB **[P]** the embedding itself is a few GPU hours **[I]**; the pipeline
  around it decides the elapsed time, which is not estimated yet.
- **Decisions without a content key are common [M]:** of 12,352 published sessions, 3,627 (29 %) rest at least
  partly on annotation decisions written before the reuse bookkeeping existed (migration 027), 3,358 of them wholly;
  80,790 of the 185,572 stored decisions have no content key. Matching by content key alone would leave those
  sessions to "reuse or fail". The specification of this unit therefore has to match them another way: by the
  window's position and the input hash recomputed for the earlier run, which holds no key that the new job cannot
  derive. Until that is specified and tested, 29 % is the share of the archive that this unit cannot serve.
- The claim order on production is `waiting` **[M]**: jobs are taken in the order of their waiting time, and new
  sessions overtake a backlog of re-embedding jobs through the lanes kept for fresh work.
- This unit touches files that the word-search campaign is changing now (`Search.scala`, `ArchiveIndex.scala`,
  shared `CandidateSql`). It starts after that campaign's release unit has landed, and its production rebuild should
  be planned together with that campaign's: both walk every passage.

### 4.5 Removing what nothing reads

The measurement of 2.4 makes this the first unit for space, before any model change, and a condition of every switch.
The two Chronicle changes are specified in `docs/drafts/20261205-0100-chronicle-vector-retention-spec.md` (units E1
and E2: which rows nothing can read any more, in terms of the stored state; the statements; what each removal does to
the tables' files). Its reading of the code replaces this section's where they differ: in particular E1 also ends
the taking of embedding parts by one run from another, so that a removal needs no lock on a job.

- **Chronicle, embedding checkpoints (103 GiB).** A run's embedding parts are deleted when its generation is
  published, and when the run ends for good without one; annotation decisions stay (0.17 GiB, and they are what
  spares the annotation model). What is given up: a session that is published again from its start under the same
  model embeds its pieces again instead of reading them back, which is local GPU time. The parts that exist today are
  removed once, in bounded batches. Decided by the owner (D9).
- **Chronicle, pieces that search no longer serves (about 11.5 million rows: about 35 GiB of vectors, and about as
  much text and word lists).** They exist so that an earlier view of a session (a revision and generation that a
  search hit or a link named) stays readable; nothing bounds how long. Decided by the owner (D8): the text
  stays and the vectors go; a limit in time for earlier views is not set.
- **Shared PostgreSQL index.** The accepted vectors of finished jobs, and the generations, jobs, profile rows and
  per-dimension index of profiles that nothing targets any more.
- **After a model switch**, per session: the vectors of the replaced generation with its search rows, by the
  retirement that unit E2 specifies; its text stays (4.4, the owner's decision D8).

Deleting rows makes the space reusable inside PostgreSQL; the files shrink only when a table is rewritten
(`VACUUM FULL`, minutes for the checkpoint table once it is nearly empty, under a lock that stops indexing and not
search). That step is an operator's, at a time the owner chooses.

### 4.6 Runtime upgrades (the owner's answer Q450)

The revision text of today's space names the runtime (`…:vllm-0.32.0:…`), and vLLM 0.32.0 and 0.34.0 do not compute
the same vectors (`20261205-0030-embedding-models/u2-model-server-vllm-0.34.0.md`, section 4). The owner decided
(inbox Q450, 2026-12-05):

> The space survives a runtime upgrade if a comparison holds. The assistant measures 0.32.0 to 0.34.0 on the
> campaign's benchmark (queries of the new runtime against documents of the old, the benchmark's rule of at most
> one point lost; about an hour of the free GPUs) and reports the figure. For later upgrades the 303-text
> comparison becomes an on-demand check for whoever changes the runtime's pin. New identities stop naming the
> runtime's version; today's text stays as the name of today's space; the managed role's identity no longer
> contains the runtime package's path.

- **The figure.** On the tuning split of the benchmark of 5.1, queries of vLLM 0.34.0 against documents of vLLM
  0.32.0 differ from 0.32.0 alone by +0.01 points of nDCG@10 on the real queries (95 % interval −0.18 to +0.20; the
  rule's bounds are −1.0 and −2.0), by +0.00 of recall@10 on the synthetic queries (−0.25 to +0.25) and by −0.07 on
  the guard (−0.42 to +0.26). A second start of 0.32.0 differs by exactly zero. The comparison holds: the upgrade
  to 0.34.0 keeps the space and nothing is embedded again for it.
  `20261205-0030-embedding-models/runtime-upgrade-comparison.md` has the rule as quoted, the arms and what was not
  measured (an index built by 0.34.0 was not).
- **Later upgrades.** Whoever changes the runtime's pin (`nix/pkg/chronicle/embedding-runtime.nix`) runs
  `chronicle/scripts/compare-embedding-runtimes.py` on a GPU: the 303 public texts of the record, the runtime before
  the change and the changed one each started twice through the launcher. Its verdict is "within what was
  benchmarked" when the smallest cosine of a text's two vectors between the runtimes is at least 0.9999 and the
  changed runtime's queries against the earlier one's documents give the same ten as the earlier one alone for at
  least 270 of the 303. The verdict says that the changed runtime meets these two bounds, which are the
  coordinator's, and no more: the one upgrade that was benchmarked, 0.32.0 to 0.34.0, gave 0.999913 and 280, and the
  bounds admit a little more difference than that. Otherwise the benchmark's comparison is owed before that runtime
  serves an index that another runtime built. The check refuses a reference that is the changed runtime's own
  program file; it cannot tell two different files that start one build apart (their figures are those of two
  starts of one runtime: 1.000000 and all 303), so giving the pin before the change as the reference is the
  caller's to do.
- **Names.** A revision text names the weights and what changes the vectors by design; a new identity does not
  name the runtime's version. A text in use stays the name of its space through an upgrade that the comparison
  covers: the deployments' text says `vllm-0.32.0` and keeps saying it under 0.34.0. An unchanged text does not
  show a later runtime compatible; the check above is what covers an upgrade. The managed embedding role's
  generated revision no longer holds the runtime's image or package (`nix/nixos/chronicle-models.nix`, the label
  `chronicle-embedding-profile-v2`); a host that uses the role gets a new revision once, and its Chronicle owners
  must then rebuild their archive index.

## 5. Design, part 2: fewer dimensions

Order: remove what nothing reads (4.5), measure, then truncate if the measurement allows, then distil only if
truncation is not enough.

### 5.1 A benchmark of our own search

- **Corpus.** Chronicle's published passages as indexed (a sample of sessions, read through the read API at a low
  rate) and Haystack's records. Manure's names and Blabber's messages are guards, not targets.
- **Queries.** Real ones first: every `search_sessions` and `retrieve` call that agents made is in the archived
  transcripts on this host (60 and 76 of the 489 main sessions contain one; the 15,753 subagent sessions were not
  counted). Split by time; the newer part is held out and scored once. Synthetic queries, written by a language model
  from sampled passages, are a second slice and the training material for 5.3.
- **Labels.** The top results of every arm and of the teacher model are pooled and graded by a language model with a
  fixed prompt; the grades are spot-checked by a person. A label-free figure accompanies it: how much of the 768-
  dimension top 10 a shorter vector keeps.
- **Measures.** nDCG@10 and recall@10 per session (Chronicle ranks sessions by their best passage), with a paired
  bootstrap interval over queries; storage and query latency of PostgreSQL with pgvector at each dimension, on a
  local database of production's row count.
- **Rule, fixed before the first score.** Proposed: adopt the smallest dimension whose nDCG@10 on Chronicle's
  queries is at most 1.0 point below 768 (the interval's upper bound at most 2.0) and whose Haystack score does not
  fall by more than its noise; confirm once on the held-out part.
- Private text stays on this host; reports carry aggregates. Which model may read it as judge and query writer is
  owner decision D4.

### 5.2 Truncation

Arms: the stock model at 768, 512, 256, 128. When the rule admits a dimension, the model server is started with that
dimension declared and the manifest names it. That is the first real switch through part 1, and the services embed
again by themselves.

The index need not have the stored width. A Matryoshka prefix of a stored vector is itself a valid vector, so the
HNSW index can be built over a prefix while the final ranking reads the stored vectors (PostgreSQL: an expression
index over `subvector`). Two more arms follow, the first of which needs no embedding at all:

- stored 768 as today, index over the 128 or 256 prefix: the index shrinks to a sixth or a third, nothing is
  embedded again, the table copies stay as large as they are;
- stored 256, index over its 128 prefix (the end state the owner chose for the other system: "256-only storage,
  derived 128").

Independent of the model, two storage measures are evaluated in the same run: 2-byte floats for the stored vectors
(the HNSW index uses them already), and no text copy of vectors in the checkpoints after publication.

### 5.3 Distillation, only if 5.2 leaves a gap

The method of `ptx-experiments`, on our texts: teacher Qwen3-Embedding-8B, student EmbeddingGemma 2 from the stock
weights, a relational loss on the teacher's full-width geometry with extra weight on the target dimension, anchors
against forgetting, our passages and queries as the domain data. Accepted only against the truncated stock model at
the same dimension, by the rule of 5.1, with the public general and code benchmarks as a regression check. None of
the October checkpoints is used (owner, 2026-12-04).

One fact for the record, because the instruction names web search: the October stage-1 student ("M3 F1") was
distilled on a general public corpus, and only the later stage was tuned on web-search data **[X]**
(`ptx-experiments/docs/drafts/20261021-0747-experiment-summary.md`, "general-purpose distilled EG2 →
domain-specialized EG2"). It is excluded here as instructed. Whether it may serve as a free comparison arm in the
benchmark is owner decision D5.

Training code stays in `ptx-experiments` (that repository is not public; this one is); this repository gets
the benchmark's harness and, in the end, a manifest.

## 6. Design, part 3: models and performance in the dashboards

One implementation for four dashboards, on the pattern of the account pages.

- **Measured** at the shared client, per role (embedding; annotation in Chronicle) and purpose (documents, queries):
  calls, failures by fixed code, cancellations; waiting time for admission and time in the request, as histograms
  with fixed bounds; texts, bytes and (where the provider reports them) tokens; the highest number in flight. And per
  minute the index's state: sources, embedded under the manifest in use, pending, failed.
- **Stored** by each service in its own store, one row per series and minute, kept 30 days; the same three
  implementations as the ledger. Percentiles are computed from the histograms when read.
- **Served** as plain JSON under `/api/models/v1` by shared code, behind each service's own authentication; outside
  the four wire contracts, as `/api/account/v1` is. No address, credential, owner or text appears in it.
- **Shown** by a shared module `shared/models-web` (plain JavaScript and SVG, colours from the shared tokens), mounted
  into an outlet of each dashboard:
  1. *Models in use*: per role the name, the checkpoint, dimensions ("256 of 768"), prompts, runtime, whether the
     identity is reported or declared, when it was last verified, since when it is in use; a warning when the service
     reports another model than the index was built with.
  2. *Index*: embedded of total, pending, failed; while a model change is being worked off, its progress and rate;
     the list of earlier manifests with their dates.
  3. *Performance* over 1 hour, 24 hours, 7 days or 30 days: latency (median, 95th and 99th percentile), throughput,
     failures by kind, backlog; a mark on every chart where the model changed; the same data as a table.
  Chronicle keeps its live per-owner table beside it.
- Mockups come before any of it is built (owner decision D6).

## 7. Units and order

| Unit | What | Depends on | Size |
|---|---|---|---|
| U1 | Shared: manifest, `EmbeddingService`, bound client with the response check, ledger port with its three implementations, tests | – | medium |
| U2 | Model server: the middleware, the launcher's check, the NixOS module's manifest, a run against the real model on a local GPU (manifest, stamp, `dimensions`) | – | medium |
| U3 U4 U5 | Haystack, Manure, Blabber: `manifestUrl`, adoption at start, hold, documents corrected | U1 | small each |
| U6 | Chronicle: identity from the manifest, ledger, hold; switch behaviour unchanged | U1 | medium |
| ES | Chronicle: the specification of E1 and E2 (which rows nothing can read any more, in terms of the stored state) | – | small |
| E1 | Chronicle: embedding checkpoints removed at publication, the existing ones removed once (4.5; decided, D9) | ES | small to medium |
| E2 | Chronicle: a piece that search no longer serves keeps its text and loses its vector (4.5; decided, D8) | ES | medium |
| C0 | Chronicle: the specification of U7 (matching of earlier decisions, with and without a content key; the new job kind; retarget at start; removal of replaced rows; what a reader is told meanwhile) | – | small |
| U7 | Chronicle: embed again without annotating, as specified | U6, C0, E1, the word-search release | large |
| U8 | Shared PostgreSQL index: removal of what nothing targets | U3 to U5 | small |
| V1 | Shared: measurements, minute rows and their store, `/api/models/v1` | U1 | medium |
| V2 | Shared web module with charts | mockups confirmed | medium |
| V3 to V6 | Mounting in the four services and dashboards, browser tests | V1, V2 | small each |
| B1 | Benchmark: export, queries, labels, harness | – | medium |
| B2 | Truncation arms, the index over a prefix, storage and latency at each dimension, the decision by the rule | B1 | small |
| B3 | Distillation and its evaluation | B2 shows a gap | large |
| R | Rollout in the team deployment (`paddock`): manifest, model server flags, the switch | separate request | – |

- Every unit is verified with `scripts/verify <service>` (`all` for shared changes) on its final tree, reviewed, and
  merged into local `main` by the coordinator; nothing is pushed or deployed without a request.
- U1, U2, B1 and ES are under way. V2 waits for the mockups' confirmation (D6), U7 for the word-search release.

## 8. Decisions of the owner

Answered in the inbox on 2026-12-05:

| | Question | Answer |
|---|---|---|
| D1 (Q420) | Build the identity as proposed; a running server whose model server reports another model holds until restart, or exits and rebuilds | "Build as proposed: hold until restart" |
| D2 (Q421) | Chronicle during a model change: refuse semantic search until complete, or partial results with a count | "Refused until the reader's visible sessions are embedded again; the refusal and the dashboard show the progress" |
| D3 (Q422) | The benchmark's data and GPUs | "Yes: the sample through the read API at a low rate, stored under /mnt/jade-locust/pshirshov/, GPUs 1 to 7;; - no need to use low rate actually" |
| D4 (Q423) | Which model may read private text as judge and query writer | "Local models only, whatever the agreement" |
| D5 (Q424) | The October general-purpose student as a comparison arm | "Yes, as a comparison arm only" |
| D7 (Q425) | Three read-only readings of the production database | "The assistant takes the three readings read-only" (taken: 2.4, 4.4) |
| D8 (Q427) | Pieces that search no longer serves (about 11.5 million rows) | "Keep the text, drop the vectors of pieces that search no longer serves" |
| D9 (Q426) | Embedding checkpoints (103 GiB): remove a run's parts when its generation is published, and the existing ones once | "Yes: remove embedding checkpoints at publication, and the existing ones once" |

Open:

| | Question | Recommended |
|---|---|---|
| D6 (Q428) | The mockups of the Models pages (Manure artifact `9b76e72d5eda0f2b50a1d471f5a8e3b8`; a copy in `.local/embedding-models-20261205/mockups/` of the main checkout, not kept in the repository) | – |

## 9. Not verified

- No server was started and no test run for this document; vLLM's behaviour is read from its source.
- The sizes of 2.4 are measured; the split of a table's out-of-line bytes into vectors and text is computed from row
  counts, and the row counts of `ch_chunks` and `ch_search_chunks` are the planner's estimates. "5.8 million
  passages" elsewhere in this document is quoted from the word-search specification.
- That vector length matters for Chronicle's search latency is not shown by any measurement; the timeouts
  investigated in the word-search campaign were in text matching. Single timings on the team's service on
  2026-12-05, taken by the benchmark unit through the command-line client (not a series): an unfiltered semantic
  search 0.9 s, an unfiltered lexical search 10.8 s, and three of three searches narrowed to a window of two seconds
  ran past the client's deadline of 30 s. They point at word matching and filtering, not at the vectors.
- How agents use the two services' search, counted in this host's session transcripts of one month (benchmark
  dataset): Chronicle 82 calls, 68 of them lexical, 12 hybrid, 2 semantic; Haystack 244 calls, 36 lexical, 26
  semantic or hybrid, 182 without a mode (hybrid by the tool's default). For Chronicle the gain of fewer dimensions
  is therefore space, not something many queries meet today.
- Of the live deployment's configuration only Chronicle's claim order was read. The embedding space of Haystack and
  of Manure was read from one search hit each; Chronicle's from its database.
- The reading of Chronicle's indexing code (4.4) is one agent's; the coordinator read `IndexProfiles.scala`,
  `IndexCheckpoints.scala` and the worker's window code itself, not the publication code.

# Local search for the Pi extensions: one engine behind `context_recall` and a Historian tool

Status: **proposal, 2026-12-05. Nothing is implemented.** Written from the owner's request of 2026-12-05, a reading of
the code at `main` `08b8e24a1`, measurements on this host and the documents of the embedding campaign. Section 9 lists
what the owner is asked to decide; sections 5 to 8 say what the assistant decided itself and why, so that each choice
can be struck.

Provenance marks: **[C]** read in the code, the file named; **[M]** measured for this document on this host on
2026-12-05; **[B]** a figure of the embedding campaign's benchmark (`docs/drafts/20261205-0030-embedding-models/`),
not measured again; **[W]** read on the project's own pages on 2026-12-05 (release notes, README, package page);
**[I]** an inference, with its basis.

## 1. What was asked

The owner, 2026-12-05:

1. "I think we need to implement a comprehensive local search system which would work behind the context archive's
   find tool and behind new historian tool."
2. "'no index' is an issue. I think, we need to support indices -- including semantic indices. The question is what
   to use. Usearch? Something else?"
3. "Next question -- embedding model and its geometry. Currently we use embedding gemma 2 with 768-d in chronicle and
   currently I fine-tune it so there will be a 128-d optimized checkpoint. So, my point is: our engine should be
   hybrid. It [should] be possible to wire custom embedding model into it."
4. "google/embeddinggemma-2 is running on [this host] via vLLM at http://127.0.0.1:47412/v1/embeddings."

## 2. Answer in short

- **What to build on: SQLite, which the Node of the Pi extensions has built in.** One file per corpus with three
  structures: an FTS5 trigram index for literal search, an FTS5 word index for ranked word search, and the vectors as
  2-byte floats in a table, searched exactly. No new dependency.
- **Not USearch now.** USearch is an approximate graph index (HNSW). The largest local corpus on this host has about
  100,000 chunks, and an exact search over that many vectors takes 20 to 160 ms in plain JavaScript **[M]**. On this
  project's own texts the approximate index in production's form found the target among the first ten for 58.8 % of
  the queries where exact search found it for 68.7 % **[B]**. The vector search sits behind a port, so an
  approximate index can be added when a corpus passes about a million vectors.
- **The index is worth having for the archive.** A `find` call that has to read to the end of the largest session
  of this host is 1.4 s of work that blocks Pi, 98 % of it serialising and hashing every original again; through a
  trigram index the same call takes 1 to 31 ms and returns the same occurrences **[M]**. On a session of the common
  large size the scan is 0.1 s.
- **Embedding model: by the manifest contract the four services already use.** The engine binds to what an
  embedding service reports (`embedding-manifest-v1`) or to an identity its configuration declares, applies that
  manifest's prefixes, stores vectors of its width, and embeds again when the identity changes. Another checkpoint is
  a change of configuration.
- **Geometry: the engine chooses no width.** With the stock model the local indices should stay at 768 dimensions:
  cut to 128 it loses 11.9 points of nDCG@10 on our texts **[B]**, and the local corpora are small enough for 768.
  The 128-dimension student becomes the choice when it is served under its own manifest and has passed the
  campaign's rule; nothing in the engine changes for it.
- **Hybrid** is word search and vector search joined by reciprocal rank (constant 60), as in the shared retrieval
  core.
- **Order.** The engine without a model (literal and words); the embedding part; the Historian tool (a small corpus
  of prose: the clear case for semantic search); the archive's `find` on the index. Whether archived tool output is
  embedded at all is decided by an experiment (section 8): the earlier study of `find` advised against a semantic
  index for exact lookups, and nothing measured since says otherwise.

## 3. What exists, and what was measured

### 3.1 The two consumers **[C]**

- **Context archive.** `context_recall` has `list`, `read` and `find`. `find` is a literal, case-sensitive substring
  search (`String.indexOf`) over the archived tool results and the archived `bash.command` / `write.content` strings
  of the current branch (`ponygirls-context-archive/src/archive.ts`, `findArchive`). Each call walks the branch's
  archives in order until its page is full; for each archive it serialises the original message, compares its
  SHA-256 with the manifest's, parses the serialised form and searches it. Nothing is kept between calls: "no
  secondary index" is a stated property (README). The README opens with "no summarizer, janitor model, timer, or
  extra inference request", and the session file is the only store ("the append-only Pi session is the archive").
- **Historian.** No tool is registered (`rg registerTool` over the extension: no match); the worker that writes the
  journal has none either (`src/worker.ts:53`, `tools: []`). The journal is `journal.sqlite` per project identity
  with a Markdown projection, read by a person with `/historian journal`. Episode summaries reach a model only where
  the upload to Chronicle is on, through Chronicle's `search_sessions` with the tag `historian-summary`.
- Extensions are not loaded in subagents (`ponygirls-subagents/src/worker.ts:1639`, `noExtensions: true`): both
  tools are the main session's.

### 3.2 What the repository already has for retrieval **[C]**

- **The shared retrieval core** (Scala, `shared/retrieval-core`): the embedding space and its id (SHA-256 of
  `["embedding-space-v2", model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization]`,
  `Retrieval.scala:38-40`), the manifest document (`EmbeddingManifest.scala`), the fusion (`Fusion.rank`: reciprocal
  rank with constant 60, a source by its best chunk), `pending`, and the two reasons for `unavailable`. Its policy
  already ranks a small namespace exactly: "a namespace holding at most this many published chunks ranks its
  semantic leg by an exact scan", 20,000 (`CandidatePolicy.exactScanChunks`).
- **The manifest contract.** An embedding service publishes `embedding-manifest-v1` and stamps each answer with the
  space id in the header `X-Embedding-Space` (`shared/model-http/…/EmbeddingService.scala:66`); a service's
  configuration either names `manifestUrl` (reported) or declares the seven values, never both
  (`nix/lib/embedding-options.nix`, `nix/lib/embedding-identity.nix`). All four services take their identity this way
  since the embedding campaign's fifth landing (Haystack record `ponygirls:handoff-task-embedding-models`, not
  checked again).
- **The word rule** of Chronicle's word search (`chronicle.WordRule`, specification
  `docs/drafts/20261204-2000-chronicle-word-search-spec.md`, section 2): a word is a longest run of letters and
  digits of the lower-cased text; a part is a word after a space was put at each change of case, so
  `deploy/team-services/gateway_deploy.py` is asked as its six words and `HTTPServer` as `http`, `server` and the
  compound. It is one pure function over Unicode properties.
- **In TypeScript, inside an extension:** Cuckoo has an HTTP embedding client with bounds and an audit trail
  (`ponygirls-cuckoo/src/embedding-transport.ts`, 664 lines), encoder profiles with a declared identity
  (`src/network-services.ts`) and an in-memory exact cosine index (`src/experiments/vector-memory.ts`, `query`), behind
  the experimental tool `cuckoo_search`. No word search, nothing kept on disk.
- Extensions share code as packages built once and linked for all (`@ponygirls/pi-settings`, `@ponygirls/pi-ui`;
  `nix/pkg/pi-extensions/package.nix`).

### 3.3 The platform **[M]**

- The Node that runs the extensions here (v24.22.3) has SQLite 3.54.0 built in (`node:sqlite`) with FTS5; the
  trigram tokenizer with `case_sensitive 1` works and tells `Drawer 123` from `drawer 123`; `Float16Array` exists;
  a database accepts the option that allows loading an extension (`allowExtension`; none was loaded).
- The pinned nixpkgs (`c555305170`) has `sqlite-vec` 0.1.9, `usearch` 2.26.0, `hnswlib` 0.9.0 and `faiss` 1.16.0; it
  has no `lancedb` attribute.

### 3.4 The size of the local corpora, and what a search costs **[M]**

`scripts/experiments/local-search/index-probe.mjs` (SHA-256 `da5626de…`), run at 18:13 UTC on the largest session
file of this host and on the median one of the 31 files above 50 MB (of 497 session files, 8.5 GB). The host was
busy (load average 83 on 128 cores): read the times as orders of magnitude. The probe checks that every original it
reads has the digest of its manifest, so it serialises as the extension does.

| | Largest session | Median of the large ones |
|---|---:|---:|
| Session file | 1,571 MB, 215,673 entries | 125 MB, 14,857 entries |
| Archives (manifests) | 17,535 | 971 |
| Original messages as JSON | 231.9 M characters | 16.4 M characters |
| Text that `find` searches | 182.0 M characters | 10.2 M characters |
| **One `find` call that reaches the end** (serialise, hash, parse, search) | **1,358 ms** | **111 ms** |
| of which the search itself (`indexOf`) | 32 ms | 1.1 ms |
| Trigram index (case-sensitive, no positions, no copy of the text): build, size | 21.2 s, 45.8 MB | 1.2 s, 3.9 MB |
| Word index over chunks of at most 2,048 units: chunks, build, size | 100,567; 5.0 s; 56.7 MB | 5,602; 0.2 s; 4.1 MB |
| Adding one batch of 64 archives to the built indices | 179 ms + 17 ms | 80 ms + 29 ms |
| **`find` through the trigram index**, verification of the candidates included: literal absent; three literals that occur | **1.1 ms; 8, 20, 31 ms** | 0.5 ms; 24, 7, 5 ms |
| Occurrences found, index against scan | equal (688, 145, 170) | equal (22, 148, 2) |
| Ranked word search (BM25), best 10: all of three words; any of them | 0.9 ms; 20 ms | 0.2 ms; 1.6 ms |
| Exact cosine, best 10 of all chunks, plain JavaScript: 768 dimensions as 4-byte, as 2-byte floats | 102 ms (309 MB), 158 ms (154 MB) | 5.7 ms, 8.7 ms |
| the same at 128 dimensions | 21.5 ms (51 MB), 26 ms (26 MB) | 1.2 ms, 1.5 ms |

The vectors of the last two rows are random: those rows are the cost of the arithmetic, not a retrieval result.

- **Historian** on this host: 52 episodes in 6 project journals, 299 revisions, 901 claims in 254,214 characters; the
  latest revision of each episode has 223 claims (median 263 characters, longest 904). The journals also keep the
  bodies of cited evidence: 4,586 bodies, 17.8 M characters.
- **All archives on this host** are of the order of half a billion characters, about 300,000 chunks **[I]** (the
  replay of 71 sessions counts 9,009 batches of 6.7 entries and 15,061 estimated tokens each,
  `docs/drafts/20261205-0110-archive-replay-results.md`).
- **The embedding service the owner named** answers `/health` with 200 and `/version` with `0.32.0`, and refuses
  `/v1/models`, `/v1/embeddings` and `/v1/embeddings/manifest` with 401 without a credential. No vector was
  requested: its width, its normalisation, its stamp and its speed are not measured here.

What the figures say:

1. "No index" costs time where the archive is large, and almost all of that time is verification, not search. An
   index that names the few originals worth verifying removes it; verification itself stays.
2. Every local corpus is far below the size at which exact vector search becomes slow. The largest one would need
   154 MB of 2-byte vectors at 768 dimensions and 26 MB at 128.
3. Historian's corpus is tiny. An index there is not about speed at all; it is about matching by words and by
   meaning.

### 3.5 What the embedding campaign measured on our texts **[B]**

Slices R and T (216 real queries over 1,858,117 pieces of 3,953 sessions), exact cosine, difference to the stock
model at 768 dimensions (`benchmark-results-tuning.md`, section 3; `benchmark-index-prefix.md`, sections 1 and 7):

| Arm | nDCG@10 | Difference (95 % interval) |
|---|---:|---:|
| stock, 768 | 45.75 | |
| stock, 512 | 44.98 | −0.76 (−2.03 to +0.44) |
| stock, 256 | 42.67 | −3.07 (−5.04 to −1.18) |
| stock, 128 | 33.89 | −11.86 (−14.51 to −9.24) |
| the October student, 768 | 49.08 | +3.33 (+0.80 to +5.92) |
| the October student, 128 | 45.45 | −0.29 (−3.23 to +2.69) |
| Qwen3-Embedding-8B, 4,096 | 60.35 | +14.60 (+10.96 to +18.18) |

- On the synthetic slice the stock model at 128 loses 18.7 points of recall@10 (68.66 to 49.96) and the October
  student at 128 loses 8.2.
- Production's approximate form (HNSW over 768 dimensions, `ef_search` 200, 1,000 candidates ranked again) returns
  the exact ten nearest pieces for 752 of 1,435 queries; its recall@10 of the target is 58.82 against 68.66 for exact
  search over the same vectors. With `ef_search` 1,000 it reaches 66.20.
- Vectors rounded to 2-byte floats rank like 4-byte ones: agreement@10 99.97, five of 1,435 queries differ in one
  piece.
- The stock model embedded the 1,858,117 pieces in 1.7 GPU hours, about 300 pieces a second on one GPU **[I]** (from
  the table of times; the campaign's own pipeline, not the served endpoint).

The student the owner trains now is not scored; its final test is not before 2026-12-08.

## 4. What to build on

| Option | What it is | Why, why not |
|---|---|---|
| **A. SQLite alone** (chosen) | FTS5 trigram and word indices; vectors as blobs, exact search in the engine | No dependency; one transactional file per corpus that can be thrown away and built again; exact, so nothing is lost to approximation; measured fast enough at every local size (3.4) |
| B. A plus `sqlite-vec` | The same file; the vector scan runs inside SQLite | A native extension to package and load; the stable 0.1.9 searches exactly too, its approximate indices (IVF, DiskANN) are in the 0.1.10 alphas only **[W]**; it stores 4-byte floats, 8-bit integers and bits; "pre-v1, so expect breaking changes" **[W]**. Worth it only if the JavaScript scan proves too slow or too large in memory |
| C. USearch for the vectors | HNSW in a file of its own, through a Node-API addon | Approximate where exact is affordable; the index file is not in the transaction that writes text and vectors, so it needs its own repair after a crash; a source build of the addon wants a C++23 compiler (GCC 15) and CMake 4.3 **[W]**. The right tool from about a million vectors up, which is Chronicle's size, not a session's |
| D. LanceDB | An embedded database with its own word and vector indices | Brings what A already has, in a second storage format and as a native module that the pinned nixpkgs does not have; not examined further |
| E. The Scala core as a local process | A new embedded store for `shared/retrieval-core`, served to the extensions by a native executable | One implementation of the rules, but a process to start and find, and the archive's originals live in the Pi process: every search would ship text across, and the hash check stays in the extension anyway |
| F. Chronicle | The team's or a local instance | Sees only what was uploaded and indexed (minutes behind; its vectors cover problem passages only), needs the network; the archive's `find` must answer offline and exactly, now |

**Decision of the assistant: A, with the vector search behind a port.** The port is "the best `k` of these chunks
for this vector, under this space"; the first implementation is the exact scan, and an approximate one is a later
unit with its own measurement, as the shared core does it (exact up to a bound, approximate above). What would
change the choice: a corpus of more than about a million chunks, or a measured scan that hurts.

What A does not give: stemming like PostgreSQL's (FTS5 has Porter's stemmer, not Snowball's English), and a vector
scan that leaves the JavaScript heap. Neither is needed for the first units.

## 5. The embedding model and its geometry

**Wiring.** The engine has one port for the model, the TypeScript form of the services' trait
(`docs/drafts/20261205-0030-embedding-models.md`, 4.3):

```ts
interface EmbeddingService {
  /** What the service serves, asked now (reported), or what the configuration declares. */
  current(signal: AbortSignal): Promise<EmbeddingManifest>;
  /** A client bound to one manifest: it puts that manifest's prefixes before the texts, expects its dimensions,
   *  and refuses an answer that was not produced under it. */
  bound(manifest: EmbeddingManifest): BoundEmbedder;
}
interface BoundEmbedder {
  documents(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]>;
  query(text: string, signal: AbortSignal): Promise<Float32Array>;
}
```

- The configuration is the services' block, option for option: `operationUrl`, `credentialFile`, and either
  `manifestUrl` or the seven declared values, with the same bounds (`deadlineMs`, `maxBatch`, `maxInputBytes`,
  `maxRequestBytes`, `maxResponseBytes`). The Home Manager module can reuse `nix/lib/embedding-options.nix`.
- The manifest reader and the space id are ported to TypeScript and held equal to the Scala ones by the same
  examples (the id must be the same bytes: a vector's space is then named alike everywhere).
- There is no default endpoint. Without a configured service the engine does literal and word search only, and says
  so (`not-configured`, the shared core's reason).
- **A custom model is a manifest.** The stock model, the student and any other checkpoint differ in what the service
  reports; the engine reads the width, the prefixes and the normalisation from it and never from its own code.

**Identity and change.** Each stored vector names its space. A search ranks only vectors of the bound space; chunks
without one are counted as `pending` in every semantic or hybrid answer; literal and word search are unaffected. A
manifest is adopted at session start. When the service reports another identity while a session runs, the engine
holds, as the services do: no documents are embedded, a semantic or hybrid request is refused with the reason, and
the next session start adopts. After an adoption the chunks are embedded again in the background; the vectors of
the space before are removed once the adopted one has no pending chunk. *Why hold, when embedding a local corpus
again is cheap:* a server that was swapped by mistake then replaces nothing.

**Geometry.**

- **Width: the manifest's.** The engine has no constant for it. Under the stock model that is 768 today. A cut to
  128 is not an option for the stock model (3.5), and nothing local needs it: the largest session's vectors are
  154 MB at 768 and an exact search over them takes 0.16 s.
- **The student at 128** is a matter of serving it with its manifest; the local indices then follow by themselves.
  What the benchmark says to expect is 3.5: the October student at 128 equalled the stock model at 768 on the real
  queries and lost on the synthetic ones. The engine gives no reason to prefer 128 before the student has passed
  the campaign's rule.
- **Metric: cosine**, as a dot product of unit vectors; the manifest's `normalization` is `cosine` or the manifest
  is refused, as in the shared core. A vector that is not finite, is zero or has another length than the manifest's
  dimensions is refused.
- **Stored form: 2-byte floats** (measured to rank as 4-byte ones, 3.5): 1,536 bytes a chunk at 768, 256 at 128.
- **No index over a prefix, no second stage.** Those save an approximate index's size; an exact scan of the full
  stored width has nothing to save at these sizes.
- **Prefixes: the manifest's**, `task: search result | query: ` before a query and `title: none | text: ` before a
  document under today's manifest. A claim's episode title goes into the text, not into the prefix's title place:
  the prefix is part of the space.
- **Chunks: at most 2,048 UTF-8 bytes, cut at line ends**, the size of Chronicle's fragments and of the benchmark's
  pieces, far below the model's input limit. A Historian claim is one chunk (the longest has 904 characters).

**Where the text goes.** Embedding sends the chunks and each query to the configured endpoint. For the archive that
is tool output, for Historian claim text. The owner's endpoint is on this host; an endpoint elsewhere is a
disclosure that the configuration makes explicitly, and the status pane names the endpoint in use.

## 6. The engine

A package beside `ponygirls-pi-settings` and `ponygirls-pi-ui`: `ponygirls-pi-search` (`@ponygirls/pi-search`),
TypeScript, depending on Node's own modules only.

**A corpus is one SQLite file**, derived from a source and never the source itself: deleting it loses nothing.

| Table | Holds |
|---|---|
| `document` | key (the source's name for a text), SHA-256 of the text, attributes |
| `chunk` | document, start and length in the document's text |
| `lit` (FTS5, trigram, case-sensitive, no positions, contentless) | one row a document |
| `words` (FTS5, contentless) | one row a chunk: its words and parts under the word rule |
| `space` | the manifests adopted, with their times |
| `vector` | chunk, space, the vector as 2-byte floats |

- **The index keeps no text.** It answers with keys and positions; the text of a hit comes from the consumer's
  source, which checks it (the archive: the hashed original). The index is still as private as the text, since its
  tokens are the text's words: it lives beside its source with the source's file mode.
- **Legs.** `literal`: the documents that hold every trigram of the query, then the consumer's own search of those
  (a query shorter than three units scans). `words`: the query cut by the word rule, every word required, ranked by
  BM25. `semantic`: the query embedded, exact cosine over the chunks in scope. `hybrid`: `words` and `semantic`
  joined by reciprocal rank with constant 60; a chunk without a word match takes its rank from the vector leg only,
  as in `Fusion.rank`.
- **Scope** is a set of document keys the consumer gives with a query (the archive: what is archived on the current
  branch).
- **No silent change of mode.** A request names its mode. `semantic` and `hybrid` without a usable model are refused
  with `not-configured` or `embedding-failed`. Each tool's default mode is `hybrid` when a model is bound and `words`
  when none is, and the answer names the mode it used.
- **Embedding runs in the background** while Pi runs, one request at a time, within the configured bounds, with
  back-off after a failure; the status shows pending and failed counts. Without a configured service no request is
  ever made.
- **Work is bounded.** `node:sqlite` is synchronous, so indexing is done in slices at turn boundaries (one batch of
  64 archives is 0.1 to 0.2 s, 3.4). A worker thread is the alternative if slices prove too coarse; not proposed
  first.

Rejected: keeping the text in the index (a second copy of every archived original, and a second thing to verify);
one index for all sessions of a project (it would be Chronicle again, at Chronicle's size, with an approximate
index and its losses).

## 7. The two tools

### 7.1 `context_recall` (context archive)

- **`find` keeps its contract.** The same literal, case-sensitive matching, the same excerpts, `readOffset` and
  `readLimit`, the same paging, the same meaning of an empty first page. What changes is which originals are opened:
  those the trigram index names, plus every archive the index does not hold yet, which is scanned as today. An
  answer therefore never depends on how complete the index is. Every original that contributes an excerpt is
  serialised and hashed at that moment, as today.
- **One new argument, `mode`**: `literal` (the default, today's behaviour), `words`, and, if section 8's experiment
  admits it, `semantic` and `hybrid`. A ranked hit is a chunk: its entry, its hash, a bounded excerpt and the
  coordinates for `read`.
- **The index** is a directory beside the session file (`<session>.jsonl.search/`, as background tasks keep theirs in
  `<session>.jsonl.bg-tasks/`), filled at the boundary that archives a batch and, for a session that has archives
  from before, in slices afterwards. A session without a file keeps it in memory. A fork starts without one and
  fills it the same way.
- **What stops being true:** "no secondary index". What stays true unless the owner decides otherwise (section 8):
  "no extra inference request".

### 7.2 `historian_recall` (new)

- Actions: `find` (query, mode, limit, offset), `read` (an episode: its latest revision's claims with section, basis
  and evidence references; an earlier revision on request), `list` (episodes, newest first).
- **Corpus:** the claims of the latest revision of each episode of the current project's journal, each with its
  episode's title; earlier revisions are read, not searched. Every answer carries the standing sentence of the
  uploaded summaries: historical model interpretation, not verified current state.
- **Index:** `search.sqlite` beside `journal.sqlite`, filled from the revisions after its high-water mark by
  whichever session opens it; the journal itself is only read.
- Offered when the project's journal has an episode, also while capture is off.
- Not in the first step: search over the retained evidence bodies (17.8 M characters here). Literal and word search
  over them is cheap and would give a model the sources behind a claim; it doubles the tool's surface. Put to the
  owner (section 9).

Both tool texts stay short and their schemas flat (one object, fields checked per action), as `context_recall` is
today and for the same reason (`ponygirls-context-archive/index.ts:111-113`).

## 8. Should archived tool output be embedded?

Not known. For it: a model often remembers what a result was about and not a string in it. Against it:

- The study of `find` (`docs/drafts/20261121-0052-context-archive-find.md`) had every arm answer every question, and
  closed with "rather than adding a semantic index or generating summaries for exact lookups". Its questions were
  exact lookups; it did not test questions asked in other words.
- Tool output is logs, listings and code. The campaign's benchmark is about passages of sessions, and even there the
  stock model's nDCG@10 is 45.75.
- It ends "no extra inference request": about 100,000 chunks for the largest session here, 5 to 6 minutes of one GPU
  **[I]**, and every archived result leaves the process for the embedding endpoint.

**Decision of the assistant: an experiment before the feature**, in the form of the `find` study: the same frozen
synthetic ledgers plus questions that name no literal of the answer; arms `literal`, `words`, `hybrid`; the rule
fixed before the first run (no answer lost that `literal` gets right; more of the paraphrase questions answered;
recall text returned not larger). `words` needs no model and is built either way.

## 9. Decisions of the owner

| | Question | The assistant's default |
|---|---|---|
| D1 | The base of the indices | A: SQLite alone, exact vector search behind a port (section 4) |
| D2 | Archived tool output: embedded from the start, after an experiment, or never | After an experiment (section 8) |
| D3 | The embedding service for the extensions: which credential file may the user's Pi read, and does the service on port 47412 report its manifest | None: needed before the embedding unit can be checked live |
| D4 | Historian: are the retained evidence bodies searchable | Not in the first step (7.2) |
| D5 | The archive's new modes: an argument of `find`, or a separate action | An argument, `mode` (7.1) |

## 10. Units and order

| Unit | Content | Checked by |
|---|---|---|
| S1 | The package: store, word rule, chunks, `literal` and `words`, scope | Contract cases on a file and in memory; `literal` through the index equal to a scan on generated texts (Unicode, escapes, surrogates); answers independent of how much is indexed; the word rule against the specification's examples |
| S2 | Manifest and space id in TypeScript, the HTTP service with stamp and bounds, adoption and hold, background embedding, `semantic`, `hybrid` | The Scala examples for the id; a scripted service and a local fake server; then one live run against the owner's endpoint (needs D3) |
| S3 | `historian_recall` | The tool on real journals of two sessions at once; a held-out set of questions about recorded episodes for `words` against `hybrid` |
| S4 | `find` on the index, `mode: words` | The archive's suites unchanged for `literal`; the count of hashes and serialisations per call as the suites count them today; real-SDK cases |
| S5 | The experiment of section 8 | Its rule |
| S6 | Home Manager options, a status pane and the `/pony` entry | Module evaluation; a mockup before the pane is built |

Later, and only when asked: Cuckoo's `cuckoo_search` on the same package (its embedding client is the second copy of
this responsibility); an approximate vector index; `sqlite-vec`.

## 11. Not proposed

- Search over a session's own prose that a compaction removed, or over other sessions: that is Chronicle's, and an
  index of every local session would be Chronicle's size.
- The tools in subagents: children load no extensions.
- Summaries, re-ranking by a language model, query rewriting.

## 12. Not verified

- The owner's embedding endpoint beyond `/health` and `/version` (401 without a credential): the manifest, the
  stamp, the width and the speed. The 300 pieces a second are the campaign's pipeline, not this endpoint.
- Any retrieval quality of the local engine. Section 3.4 measures cost; 3.5 is another corpus (session passages),
  not tool output and not Historian claims.
- FTS5's contentless tables under deletion (`contentless_delete`); the design appends only.
- The word rule in JavaScript against the JDK's tables: both use Unicode properties, of versions that may differ.
- Two Pi sessions writing one Historian index at once.
- The exact scan with real vectors, and its memory in a session that also holds a 1.5 GB journal.
- Whether another session's current changes to Historian and to the services' search move what this builds on.

## 13. Reproducing section 3.4

```bash
node scripts/experiments/local-search/index-probe.mjs SESSION.jsonl    # Node 24.22+; numbers only
```

The largest session needs about 2 minutes and several GB of memory (`--max-old-space-size`). The Historian counts
are read-only statements over `journal.sqlite` (`revisions`, `evidence`); the platform checks are in the session
that wrote this document.

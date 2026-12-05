# Local search for the Pi extensions: one engine behind `context_recall` and a Historian tool

Status: **proposal, 2026-12-05. Nothing is implemented.** Written from the owner's request of 2026-12-05, a reading of
the code at `main` `08b8e24a1`, measurements on this host and the documents of the embedding campaign. Section 9 lists
what the owner is asked to decide; sections 5 to 8 say what the assistant decided itself and why, so that each choice
can be struck.

**Revised the same day, 18:55 UTC,** after the owner's objection ("exact search sounds odd. The whole idea of vector
search is ann") and his request to look for more candidates than USearch: section 4 is new (the candidates, and exact
search against three approximate libraries on the benchmark's real vectors); the embedding service was checked live
(3.4, by the owner's answer Q460); archived output is embedded only after an experiment (decided, Q459). The first
version said that an approximate index was not needed at local sizes; the measurement of 4.3 confirms it and adds
that on these vectors such an index loses more than assumed.

**Decided by the owner, 19:00 UTC (Q458): "SQLite for text, USearch (HNSW) for the vectors from the start."** The
assistant had recommended exact search (4.4, first part); the owner chose otherwise with 4.3 before him. Section
4.5 says how the engine uses USearch under that decision; where another section still says "exact" for the vector
search, 4.5 holds.

Provenance marks: **[C]** read in the code, the file named; **[M]** measured for this document on this host on
2026-12-05; **[B]** a figure of the embedding campaign's benchmark (`docs/drafts/20261205-0030-embedding-models/`),
not measured again; **[W]** read on the page named in section 14 on 2026-12-05; **[I]** an inference, with its basis.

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
5. "exact search sounds odd. The whole idea of vector search is ann."
6. "before I answer - can you sweep internets for more candidates? Or usearch is the best [...] in the town?"

## 2. Answer in short

- **What it is built on (decided, Q458): SQLite for text, USearch for the vectors.** One SQLite file per corpus
  with an FTS5 trigram index for literal search, an FTS5 word index for ranked word search and the vectors as 2-byte
  floats; beside it a USearch HNSW index over those vectors, which answers the vector search (4.5). USearch's Node
  addon loads in the extensions' Node as published **[M]**.
- The assistant's recommendation had been exact search without an approximate index; the next bullets are the
  measurement behind it and stay as the record of what the choice costs.
- **Exact vector search is the right tool at these sizes, by measurement.** On the benchmark's real vectors, 100,000
  of them at 768 dimensions (the size of the largest session here), an exact scan takes 3 ms with a BLAS routine and
  about 100 ms in plain JavaScript. HNSW, in three implementations, returns 78 to 80 % of the true ten nearest at
  the usual search effort, 92 to 94 % at four times that, and needs 6 to 7 ms to reach 97 to 98.5 % **[M]**. At a
  million vectors the exact scan takes 33 ms and USearch returns 69, 86 and 94 %.
- **Is USearch the best?** For an approximate index called from Node, yes: it is the only one of the three
  measured libraries with a first-party Node binding, it builds fastest and its index is half the size. Its recall
  is a little below hnswlib's and FAISS's at equal settings, and its 8-bit storage loses 10 to 18 points at 768
  dimensions. Twelve other candidates are in 4.2; none fits better. But the measurement says that the choice among
  approximate indices does not matter below several million vectors: all of them lose there what an exact scan
  keeps.
- **The index that is worth having is the text index of the archive.** A `find` call that has to read to the end
  of the largest session is 1.4 s of work that blocks Pi, 98 % of it serialising and hashing every original again;
  through a trigram index the same call takes 1 to 31 ms and returns the same occurrences **[M]**.
- **Embedding model: by the manifest contract the four services already use.** The engine binds to what an
  embedding service reports (`embedding-manifest-v1`) or to an identity its configuration declares, applies that
  manifest's prefixes, stores vectors of its width, and embeds again when the identity changes. The service the
  owner named reports its manifest and stamps its answers; both were read **[M]**.
- **Geometry: the engine chooses no width.** With the stock model the local indices stay at 768 dimensions: cut to
  128 it loses 11.9 points of nDCG@10 on our texts **[B]**. The 128-dimension student becomes the choice when it is
  served under its own manifest and has passed the campaign's rule; nothing in the engine changes for it.
- **Hybrid** is word search and vector search joined by reciprocal rank (constant 60), as in the shared retrieval
  core.
- **Order.** The engine without a model (literal and words); the embedding part; the Historian tool; the archive's
  `find` on the index; then the experiment that decides whether archived tool output is embedded (Q459).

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
  semantic leg by an exact scan", 20,000 (`CandidatePolicy.exactScanChunks`); Chronicle ranks a search under a scope
  of sessions exactly, and ranks the candidates of its HNSW index again by the stored vectors (`chronicle/README.md`,
  `chronicle/CONTRACT.md`).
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
  trigram tokenizer with `case_sensitive 1` works and tells `Drawer 123` from `drawer 123`; `Float16Array` exists.
- An extension loads: `sqlite-vec` 0.1.9 from the pinned nixpkgs was loaded into `node:sqlite` and searched
  (4.3).
- The pinned nixpkgs (`c555305170`) has `sqlite-vec` 0.1.9, `usearch` 2.26.0, `hnswlib` 0.9.0 and `faiss` 1.16.0,
  the last three with their Python bindings in the binary cache; it has no `lancedb` attribute.

### 3.4 The size of the local corpora, and what a text search costs **[M]**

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
| Exact cosine in plain JavaScript over random vectors, best 10 of all chunks: 768 dimensions as 4-byte, as 2-byte floats | 102 ms (309 MB), 158 ms (154 MB) | 5.7 ms, 8.7 ms |
| the same at 128 dimensions | 21.5 ms (51 MB), 26 ms (26 MB) | 1.2 ms, 1.5 ms |

- **Historian** on this host: 52 episodes in 6 project journals, 299 revisions, 901 claims in 254,214 characters; the
  latest revision of each episode has 223 claims (median 263 characters, longest 904). The journals also keep the
  bodies of cited evidence: 4,586 bodies, 17.8 M characters.
- **All archives on this host** are of the order of half a billion characters, about 300,000 chunks **[I]** (the
  replay of 71 sessions counts 9,009 batches of 6.7 entries and 15,061 estimated tokens each,
  `docs/drafts/20261205-0110-archive-replay-results.md`).

**The embedding service the owner named**, read with its credential at 18:25 UTC (the owner's answer Q460):

- It is not a configured service of this host: port 47412 does not occur in the host's configuration repository.
  It is a vLLM 0.32.0 process of the embedding campaign's runtime comparison, started in a terminal about an hour
  before, with the campaign's manifest middleware. It may stop when that campaign is done with it.
- It publishes `embedding-manifest-v1` at `/v1/embeddings/manifest`: `google/embeddinggemma-2`, 768 dimensions,
  `sendDimensions` false, the prefixes `task: search result | query: ` and `title: none | text: `, `cosine`,
  8,192 input tokens, bfloat16, mean pooling. Each answer carries `X-Embedding-Space: dd7f554c…26be`, which is the
  SHA-256 of the manifest's seven values as the shared core forms it (computed here from the manifest, equal).
- A query and a document came back as 768 numbers of length 1.000000. A request with `dimensions: 128` is refused
  ("only supports Matryoshka dimensions [768]"): this server serves one width.
- Speed, with synthetic chunks of about 1,500 characters (600 tokens each), while seven of the host's eight GPUs
  were busy with other work: 14 chunks a second in requests of 32, 25 in requests of 64, 42 with four requests of
  32 at a time. That is far below the campaign's own pipeline (about 300 pieces a second on one GPU, 3.5) and is
  this server under this load, not a property of the model.

What the figures say:

1. "No index" costs time where the archive is large, and almost all of that time is verification, not search. An
   index that names the few originals worth verifying removes it; verification itself stays.
2. Historian's corpus is tiny. An index there is not about speed at all; it is about matching by words and by
   meaning.
3. Embedding is the slow part of semantic search, not searching: the largest session's 100,567 chunks are between
   40 minutes and 2 hours of this server as it ran, against 0.1 s for a search over them.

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
- Production's approximate form (pgvector's HNSW over 768 dimensions, `ef_search` 200, 1,000 candidates ranked
  again) returns the exact ten nearest pieces for 752 of 1,435 queries; its recall@10 of the target is 58.82 against
  68.66 for exact search over the same vectors. With `ef_search` 1,000 it reaches 66.20.
- Vectors rounded to 2-byte floats rank like 4-byte ones: agreement@10 99.97, five of 1,435 queries differ in one
  piece.
- The stock model embedded the 1,858,117 pieces in 1.7 GPU hours, about 300 pieces a second on one GPU **[I]** (from
  the table of times; the campaign's own pipeline, not the served endpoint).

The student the owner trains now is not scored; its final test is not before 2026-12-08.

## 4. What to build the vector search on

### 4.1 "Exact search sounds odd. The whole idea of vector search is ann"

Vector search is ranking by the similarity of embeddings. An approximate index is a way not to compare a query with
every vector when there are too many of them; what it returns is a part of the exact answer. Whether one is needed
is a question of how many vectors there are and of what the index loses, and both can be measured:

- **Size.** Historian has 901 claims on this host; a large session 5,600 chunks; the largest session 100,567; all
  archives of the host about 300,000. The approximate indices the owner knows from other work serve a hundred
  billion.
- **What exact costs at these sizes** (4.3): 3 ms for 100,000 vectors of 768 dimensions with a BLAS routine, about
  100 ms in plain JavaScript; 33 ms and about 1 s for a million. At 128 dimensions: 0.4 ms and 21 ms; 8 ms and
  about 0.2 s.
- **What approximation loses on our vectors** (4.3): at 100,000 vectors every HNSW implementation measured returns
  only 78 to 80 % of the true ten nearest at its usual search effort, and at the effort that reaches 97 to 98.5 %
  it takes 6 to 7 ms, longer than the exact BLAS scan. The campaign found the same on production's index (3.5).
- **Exact search is not a workaround.** pgvector: "By default, pgvector performs exact nearest neighbor search,
  which provides perfect recall. You can add an index to use approximate nearest neighbor search, which trades some
  recall for speed" **[W]**. This repository's shared core ranks a namespace of at most 20,000 chunks exactly,
  Chronicle ranks a search under a scope of sessions exactly, and every approximate answer of production is ranked
  again exactly (3.2). An approximate index also needs the exact search beside it: to measure its recall, to rank
  its candidates, and for a query whose scope is small.
- **Where the objection holds:** from several million vectors up, or where a search must take well under a
  millisecond. Neither is a session's archive or a project's journal. An index of every session of the host would
  be about 2 million pieces **[I]** (the benchmark's 3,953 sessions gave 1.86 million): there an exact scan is about
  70 ms with a native routine and 2 to 3 s in plain JavaScript, and that corpus is Chronicle's, not this engine's
  (section 11).

### 4.2 The candidates

Read on 2026-12-05 from the pages of section 14. "From Node" is what a Pi extension could load.

| Candidate | What it is | From Node | Read about it | For this engine |
|---|---|---|---|---|
| **USearch** 2.26 | HNSW library (C++), Apache-2.0 | First-party Node-API addon, Node 22 or newer, prebuilt for Linux and macOS on x64 and arm64; a source build wants a C++23 compiler | 2-byte, 8-bit and bit storage; an exact mode; an index file that can be memory-mapped; in the pinned nixpkgs; a third party's page lists ClickHouse, DuckDB, ScyllaDB and YugabyteDB as embedding it | The approximate index to take if one is ever needed. Measured in 4.3 |
| **hnswlib** 0.9 (0.10 as release candidate) | HNSW library, header-only C++ | Community binding `hnswlib-node` | Filters, deletion with reuse of the place, a brute-force index beside the graph; 4-byte floats only | A little more recall than USearch at equal settings (4.3), twice the size, a third party's binding |
| **FAISS** 1.16 | Index library with the widest menu (flat, IVF, HNSW, quantisers, GPU) | No first-party binding; `@faiss-node/native` 0.1.11 with about 30 downloads a week | An evaluation of seven systems found it fastest and without database features (arXiv:2608.12812) | Not from Node |
| **sqlite-vec** 0.1.9 | SQLite extension | Loads into `node:sqlite` **[M]** | Exact search only in the stable release; IVF and DiskANN in the 0.1.10 alphas; 4-byte floats, 8-bit integers, bits; "pre-v1, so expect breaking changes" | As packaged it is no faster than plain JavaScript (120 ms against 102 ms for 100,000 vectors of 768 dimensions) **[M]**: nothing to gain |
| **vectorlite** | SQLite extension (Rust, hnswlib inside) | npm package with the loadable library | HNSW held in memory, saved and loaded explicitly, writes not transactional; a transactional DiskANN backend in its "first milestone"; 2-byte storage; a filter by rowid inside the graph walk; "currently in beta" | The nearest thing to an approximate index inside our own SQLite file; too young to build on |
| **libSQL** | SQLite fork with vector columns and a DiskANN index | Its own native driver in place of `node:sqlite` | The index is in the rows' transaction; FTS5 is included; the index picks its candidates before the `WHERE` clause, so a filtered search over-fetches or scans | A change of database engine for one feature, and filtered search is its weak place while every local query is filtered |
| **zvec** 0.8 (Alibaba) | In-process database: HNSW, IVF, flat, DiskANN, quantisers, full text, hybrid search, filters, a write-ahead log | First-party `@zvec/zvec` | "Multiple processes can read the same collection simultaneously; writes are single-process exclusive"; created in December 2025 | A whole second database beside SQLite; Historian's index has several writing sessions |
| **LanceDB** 0.41 | Embedded columnar database: IVF indices, full text, hybrid search with re-rankers | First-party Node SDK | Recall at default settings was low in two independent tests (0.633 on SIFT1M in arXiv:2608.12812; "degrades at scale without tuning" in a benchmark of Node libraries) | Made for data larger than memory; needs tuning per size |
| **DuckDB VSS** | HNSW through USearch inside DuckDB | `@duckdb/node-api` | Persistence of the index is experimental; in the Node benchmark 39 queries a second where USearch alone gave 367, and near out of memory at 500,000 vectors | No |
| **Qdrant Edge** | Qdrant as an in-process library | Not established | "In beta as of August 2026" | Not yet |
| **Orama** 3.1 | Full text, vectors and hybrid search in pure TypeScript | Native | An index in memory; persistence by a plug-in | Would replace SQLite's indices with ones loaded whole at every start |
| **turbovec** | Rust: vectors at 2 or 4 bits, each query compared with every vector | Python and Rust | Ten million vectors of 768 dimensions in 4 GB | No Node binding found. It makes the same choice at a larger size: scan everything, compressed |
| ScaNN, DiskANN, Glass, NGT, Annoy | Index libraries | No maintained Node binding found (not searched exhaustively) | | Not from Node |
| **pgvector** | PostgreSQL extension | Needs a PostgreSQL | Exact by default, HNSW and IVFFlat as indices | What Chronicle runs on; not local |

Three things the reading shows beside the table:

- Every embedded *database* (zvec, LanceDB, DuckDB, libSQL) would bring a second store or replace SQLite. The engine
  needs SQLite for what none of them has: the case-sensitive trigram index that keeps `find` literal (3.4).
- The candidates that put an approximate index *inside* SQLite (sqlite-vec's alphas, vectorlite's DiskANN, libSQL)
  are alpha, beta, or a fork.
- The speed figures of the projects' own pages compare each with FAISS on its own data and hardware. None of them
  is on text embeddings like ours; 4.3 is.

### 4.3 Exact search against three approximate libraries, on our vectors **[M]**

`scripts/experiments/local-search/ann-probe.py` (SHA-256 `3fba0777…`), 18:33 to 18:42 UTC. Corpus: seeded samples of
the benchmark's 1,858,117 piece vectors; queries: the 1,443 query vectors of its slices R, T and S. Every search on
one thread, one query at a time (median of 300); builds on 16 threads; the host busy (load average 35 to 58 on 128
cores). All three graph libraries with connectivity 16 and 128 candidates at insertion. Recall is the share of the
exact ten nearest that was returned; counting a returned piece as right when it is as near as the exact tenth
raises a figure by 0.03 to 1.8 points (ties: 14 to 154 of the queries have one at the tenth place). The libraries
were called through their Python bindings, not from Node.

**The stock model, 768 dimensions**

| Vectors | Method | Recall@10 at search effort 64 / 256 / 1,024 | Time of a query, ms | Build | Size |
|---:|---|---:|---:|---:|---:|
| 10,000 | exact, BLAS (numpy) | 100 | 0.08 | | 31 MB |
| | USearch HNSW, 2-byte | 89.6 / 97.9 / 98.7 | 0.24 / 0.64 / 1.5 | 0.2 s | 17 MB |
| | hnswlib | 90.7 / 99.1 / 99.8 | 0.27 / 0.76 / 1.9 | 0.3 s | 32 MB |
| | FAISS HNSW | 91.4 / 99.0 / 99.8 | 0.32 / 0.96 / 3.1 | 0.4 s | 32 MB |
| 100,000 | exact, BLAS (numpy) | 100 | **3.3** | | 307 MB |
| | exact, USearch's exact mode, 2-byte | 99.2 | 21 | | 168 MB |
| | exact, FAISS flat | 100 | 37 | | 307 MB |
| | exact, plain JavaScript (3.4) | 100 | 102 | | 307 MB |
| | exact, sqlite-vec 0.1.9 in `node:sqlite` | 100 | 120 | | |
| | **USearch HNSW, 2-byte** | **78.5 / 92.5 / 97.1** | 0.43 / 1.6 / 5.9 | 4.0 s | 168 MB |
| | USearch HNSW, 2-byte, connectivity 32, 256 at insertion | 86.3 / 96.0 / 98.0 | 0.74 / 2.9 / 8.4 | 9.9 s | 181 MB |
| | USearch HNSW, 8-bit | 67.8 / 76.8 / 79.1 | 0.31 / 1.2 / 3.5 | 2.6 s | 92 MB |
| | hnswlib | 79.3 / 93.2 / 98.3 | 0.57 / 1.9 / 6.5 | 5.9 s | 322 MB |
| | FAISS HNSW | 80.4 / 94.1 / 98.5 | 0.59 / 1.7 / 7.3 | 6.8 s | 322 MB |
| 1,000,000 | exact, BLAS (numpy) | 100 | **33** | | 3,072 MB |
| | exact, USearch's exact mode, 2-byte | 98.2 | 185 | | 1,685 MB |
| | exact, FAISS flat | 100 | 364 | | 3,072 MB |
| | USearch HNSW, 2-byte | 69.3 / 86.1 / 93.7 | 0.63 / 1.9 / 6.6 | 54 s | 1,685 MB |

**The October student cut to 128 dimensions** (the geometry of the checkpoint the owner trains)

| Vectors | Method | Recall@10 at search effort 64 / 256 / 1,024 | Time of a query, ms | Build | Size |
|---:|---|---:|---:|---:|---:|
| 100,000 | exact, BLAS (numpy) | 100 | **0.38** | | 51 MB |
| | exact, USearch's exact mode, 2-byte | 99.4 | 2.2 | | 40 MB |
| | exact, plain JavaScript (3.4) | 100 | 21.5 | | 51 MB |
| | USearch HNSW, 2-byte | 84.6 / 95.3 / 97.9 | 0.13 / 0.47 / 1.4 | 1.1 s | 40 MB |
| | USearch HNSW, 8-bit | 80.1 / 87.9 / 89.5 | 0.10 / 0.32 / 1.2 | 1.2 s | 28 MB |
| | hnswlib | 85.3 / 96.7 / 99.3 | 0.13 / 0.39 / 1.4 | 1.3 s | 66 MB |
| | FAISS HNSW | 86.5 / 96.9 / 99.4 | 0.15 / 0.58 / 2.9 | 1.6 s | 66 MB |
| 1,000,000 | exact, BLAS (numpy) | 100 | **7.9** | | 512 MB |
| | exact, USearch's exact mode, 2-byte | 98.9 | 46 | | 405 MB |
| | USearch HNSW, 2-byte | 76.2 / 90.3 / 96.3 | 0.25 / 0.71 / 2.7 | 15 s | 405 MB |

What it shows:

1. **These vectors are hard for a graph index.** At the usual effort (64) every implementation misses a fifth of
   the true ten nearest at 100,000 vectors and a third at a million. Sixteen times the effort does not reach 99 %
   at 768 dimensions. The recall of an exact mode over 2-byte floats (98.2 to 99.4) is rounding, not a miss: counted
   by score it is 99.9.
2. **The three implementations are one algorithm.** FAISS and hnswlib return 1 to 2 points more than USearch at
   equal settings; USearch builds in about two thirds of the time and its index is half the size, because it stores
   2-byte floats. Its 8-bit storage is not usable for these vectors.
3. **A good exact routine is fast.** A BLAS matrix-vector product searches 100,000 vectors in 3 ms and a million in
   33 ms. USearch's and FAISS's exact modes are 6 to 11 times slower, plain JavaScript 30 to 60 times, and
   sqlite-vec as the pinned nixpkgs builds it is no faster than JavaScript.
4. **Where an approximate index would pay** is therefore later than "about a million": at 128 dimensions a million
   vectors are 8 ms of an exact native scan.

### 4.4 What the assistant recommended (not taken)

**SQLite for the text indices and for storing the vectors; exact vector search; the search behind a port.** The
port is "the best `k` of these chunks for this vector, under this space". Its first implementation is the scan in
plain JavaScript: 100 ms for the largest session at 768 dimensions, 21 ms at 128, nothing to install.

Changed against the first version of this document:

- `sqlite-vec` is no longer the fallback for a slow scan: as packaged it is not faster (4.3).
- The second implementation to build, if the scan hurts, is **a faster exact routine**, not an approximate index:
  USearch's exact mode (5 to 10 times as fast as the JavaScript scan, and it stores 2-byte floats) or a small SIMD
  kernel. It changes no result.
- **An approximate index comes third, and then USearch**, for its Node binding and its 2-byte storage, at a search
  effort chosen from a measurement like 4.3 and with its candidates ranked again exactly. The size at which it
  would be considered is several million vectors, which no corpus of this engine has.

What would change the decision: a corpus of several million chunks inside this engine (an index of all sessions,
which section 11 leaves to Chronicle), or a measurement on real session archives that contradicts 4.3.

| Rejected | Why |
|---|---|
| USearch's HNSW from the start | It would answer worse (4.3, row in bold) to save a time nobody waits for, with a second file outside the transaction that writes text and vectors |
| An embedded vector database (zvec, LanceDB, libSQL, DuckDB) | A second store or another engine; none has the literal index; 4.2 |
| The Scala core as a local process | One implementation of the rules, but a process to start and find, and the archive's originals live in the Pi process: every search would ship text across, and the hash check stays in the extension anyway |
| Chronicle | Sees only what was uploaded and indexed (minutes behind; its vectors cover problem passages only), needs the network; the archive's `find` must answer offline and exactly, now |

### 4.5 Decision of the owner: USearch from the start, and how the engine uses it

Q458, 2026-12-05: "SQLite for text, USearch (HNSW) for the vectors from the start." What follows is the assistant's
design under that decision; each point can be struck.

**The addon.** The package `usearch` 2.26.5 on npm carries prebuilt Node-API addons for Linux and macOS on x64 and
arm64. The Linux one needs only the C and C++ runtime libraries and loads in the extensions' Node (v24.22.3) on
this host unchanged **[M]**: 20,000 vectors were inserted, searched, saved (34 MB in 24 ms at 768 dimensions) and
opened again memory-mapped (`view`, 3 ms, the same answers). The Nix package takes the published archive by its
hash; a build from source (the pinned nixpkgs has the C++23 compiler it wants) is the alternative if a prebuilt
binary is not wanted in the flake. It is the flake package `usearch-node` since unit S0 (merge `5f4b86a08`); what
that unit established about the interface by reading the addon's sources and by trial is in
[usearch-addon-facts.md](20261205-1815-local-search-engine/usearch-addon-facts.md), and the points below marked
**[S0]** come from it.

**What the published JavaScript interface has, and has not** (read in its type declarations):

- `Index` with `add`, `search(vector, k, threads)`, `remove`, `contains`, `save`, `load`, `view`; keys are 64-bit
  integers; storage as 2-byte floats (`f16`) among others. Connectivity is fixed when an index is created and is
  read from the file afterwards; the two expansion values are those of the object that opens the file, and the
  search effort of an open index cannot be changed **[S0]**.
- **No filter in a search.** A scope (the archive: what is archived on the current branch) cannot be given to the
  graph walk. The engine asks for more results than wanted and drops those outside the scope, asking again for
  more while too few are left; a scope that is the whole corpus, the common case, needs none of it.
- No exact mode on an index. `exactSearch` takes the vectors as an array and was slower than the plain JavaScript
  scan here (50 ms against 20 ms for 20,000 vectors of 768 dimensions). It also reads a typed-array view from the
  start of its buffer, so a `subarray` gives wrong results **[S0]**: the engine does not use it.
- **Insertion is on one thread.** With more threads the addon leaves vectors unreachable by any search while
  `size()` and `contains` still report them: of 20,000, 7 at two threads and 34 to 51 at sixteen; none on one
  thread **[S0]**. One thread costs about 2 ms a vector at the settings below on the busy host.

**Settings, from 4.3** (chosen above the usual ones, since a tool call can wait 10 ms). Connectivity 32, 256 candidates at insertion, search effort 1,024, 2-byte floats: 98.0 % of
the exact ten nearest at 100,000 vectors of 768 dimensions in 8 ms, 98.7 % at 128 dimensions in 2 ms; at 10,000
vectors 98.5 %. Lower settings answer sooner than anyone needs and worse: the usual ones (16, 128, 64) return
78.5 %. Not 8-bit storage.

**The vectors stay in SQLite; the USearch file is derived from them.** Embedding is the slow part (3.4), so a
vector must not exist only in a file that is written outside the database's transactions.

- The table `vector` (chunk, space, 2-byte floats) is written in the transaction that records an embedding.
- The index file is `vectors-<space>-<generation>.usearch` beside the database. A writer adds the new vectors to
  its index in memory, saves it under the next generation's name (to a temporary name, then renamed), and then
  records that generation and the chunks it holds in SQLite. A file whose generation the database does not name is
  an orphan and is deleted; a database whose named file is missing or fails to open builds the index again from
  the table (three to four minutes for the largest session **[I]**, from 2 ms a vector).
- Readers open the named file with `view`; a view keeps answering from its file after another was renamed over
  the path, and it refuses `add` and `remove` **[S0]**. One process writes an index at a time (the archive: the session's own
  process; Historian: the session that holds the index database's write lock adds what is new and saves, the
  others read).
- The price is the vectors twice: 154 MB and 181 MB for the largest session at 768 dimensions, 9 MB and 10 MB for
  a session of the common large size.

**The exact scan stays as a measuring instrument, not as an answer.** With the vectors in SQLite the engine can
compare its index with an exact scan over a sample of queries: in the tests, and as a figure in the status pane
("the index returned 98 % of the exact ten nearest for the last N queries checked"). A search is answered by the
index alone.

What this adds to the units of section 10: a unit before the others that packages the addon, and in the embedding
unit the index file's protocol with its tests (a crash between the file and the database, an orphan, a missing
file, two processes).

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
  examples. That the id can be formed outside the JVM is checked: computed from the served manifest in Python it is
  the stamp the service sends (3.4).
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

- **Width: the manifest's.** The engine has no constant for it. Under the stock model that is 768 today; the
  served manifest names 512, 256 and 128 as widths the model was trained for, and the server refuses to produce
  them (3.4). A cut to 128 is not an option for the stock model (3.5), and nothing local needs it: the largest
  session's vectors are 154 MB at 768 and an exact search over them takes 0.1 s.
- **The student at 128** is a matter of serving it with its manifest; the local indices then follow by themselves.
  What the benchmark says to expect is 3.5: the October student at 128 equalled the stock model at 768 on the real
  queries and lost on the synthetic ones. The engine gives no reason to prefer 128 before the student has passed
  the campaign's rule. What 128 buys locally is a scan five to nine times faster and vectors a sixth of the size
  (4.3).
- **Metric: cosine**, as a dot product of unit vectors; the manifest's `normalization` is `cosine` or the manifest
  is refused, as in the shared core. A vector that is not finite, is zero or has another length than the manifest's
  dimensions is refused.
- **Stored form: 2-byte floats** (measured to rank as 4-byte ones, 3.5 and 4.3): 1,536 bytes a chunk at 768, 256
  at 128. Not 8-bit integers: on our vectors they cost 4 to 18 points of recall in the one implementation measured
  (4.3).
- **No index over a prefix, no second stage.** The USearch index is built over the full stored width (4.5).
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
| `generation` | per space: the generation of the USearch file that is current, and the chunks it holds |

Beside the file: the USearch index of each space (4.5), derived from `vector`.

- **The index keeps no text.** It answers with keys and positions; the text of a hit comes from the consumer's
  source, which checks it (the archive: the hashed original). The index is still as private as the text, since its
  tokens are the text's words: it lives beside its source with the source's file mode.
- **Legs.** `literal`: the documents that hold every trigram of the query, then the consumer's own search of those
  (a query shorter than three units scans). `words`: the query cut by the word rule, every word required, ranked by
  BM25. `semantic`: the query embedded, the nearest chunks from the USearch index (4.5). `hybrid`: `words` and
  `semantic` joined by reciprocal rank with constant 60; a chunk without a word match takes its rank from the vector
  leg only, as in `Fusion.rank`.
- **Scope** is a set of document keys the consumer gives with a query (the archive: what is archived on the current
  branch). The text legs filter by it in SQLite; the vector leg asks the index for more and drops what is outside
  (4.5).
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
one index for all sessions of a project (it would be Chronicle again, at Chronicle's size).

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
- **What stops being true:** "no secondary index". What stays true unless section 8's experiment says otherwise:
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

**Decided by the owner (Q459, 2026-12-05): after an experiment.** Archived output is embedded only if hybrid search
answers questions that literal and word search miss, without losing any that literal search answers.

What is known today. For embedding it: a model often remembers what a result was about and not a string in it.
Against it:

- The study of `find` (`docs/drafts/20261121-0052-context-archive-find.md`) had every arm answer every question, and
  closed with "rather than adding a semantic index or generating summaries for exact lookups". Its questions were
  exact lookups; it did not test questions asked in other words.
- Tool output is logs, listings and code. The campaign's benchmark is about passages of sessions, and even there the
  stock model's nDCG@10 is 45.75.
- It ends "no extra inference request", and embedding is slow where searching is not: the largest session's
  100,567 chunks are between 40 minutes and 2 hours of the served model as it ran today (3.4), and every archived
  result leaves the process for the embedding endpoint.

The experiment has the form of the `find` study: the same frozen synthetic ledgers plus questions that name no
literal of the answer; arms `literal`, `words`, `hybrid`; the rule fixed before the first run (no answer lost that
`literal` gets right; more of the paraphrase questions answered; recall text returned not larger). `words` needs no
model and is built either way.

## 9. Decisions of the owner

| | Question | State |
|---|---|---|
| D1 | The base of the vector search (inbox Q458) | **Decided: SQLite for text, USearch (HNSW) for the vectors from the start** (4.5). The assistant had recommended exact search (4.4) |
| D2 | Archived tool output: embedded from the start, after an experiment, or never (Q459) | **Decided: after an experiment** (section 8) |
| D3 | The embedding service's credential and manifest (Q460) | **Answered: the assistant finds them itself.** Found and read (3.4). Left open by what was found: the service on port 47412 is a temporary run of another campaign, so the extensions still need a service that stays, and its address |
| D4 | Historian: are the retained evidence bodies searchable | The assistant's default: not in the first step (7.2) |
| D5 | The archive's new modes: an argument of `find`, or a separate action | The assistant's default: an argument, `mode` (7.1) |

## 10. Units and order

| Unit | Content | Checked by |
|---|---|---|
| S0 | The USearch addon as a Nix package linked for the extensions | A check that loads it in the pinned Node, inserts, searches, saves and views |
| S1 | The package: store, word rule, chunks, `literal` and `words`, scope | Contract cases on a file and in memory; `literal` through the index equal to a scan on generated texts (Unicode, escapes, surrogates); answers independent of how much is indexed; the word rule against the specification's examples |
| S2 | Manifest and space id in TypeScript, the HTTP service with stamp and bounds, adoption and hold, background embedding, the USearch index with its file protocol (4.5), `semantic`, `hybrid` | The Scala examples for the id; a scripted service and a local fake server; one live run against a real service; the index against an exact scan on real vectors, with the share it returns stated; a crash between file and database, an orphan file, a missing file, a reader beside a writer |
| S3 | `historian_recall` | The tool on real journals of two sessions at once; a held-out set of questions about recorded episodes for `words` against `hybrid` |
| S4 | `find` on the index, `mode: words` | The archive's suites unchanged for `literal`; the count of hashes and serialisations per call as the suites count them today; real-SDK cases |
| S5 | The experiment of section 8 | Its rule |
| S6 | Home Manager options, a status pane and the `/pony` entry | Module evaluation; a mockup before the pane is built |

Later, and only when asked: Cuckoo's `cuckoo_search` on the same package (its embedding client is the second copy of
this responsibility).

## 11. Not proposed

- Search over a session's own prose that a compaction removed, or over other sessions: that is Chronicle's, and an
  index of every local session would be Chronicle's size.
- The tools in subagents: children load no extensions.
- Summaries, re-ranking by a language model, query rewriting.

## 12. Not verified

- Any retrieval quality of the local engine. Sections 3.4 and 4.3 measure cost and the agreement of approximate
  with exact search; 3.5 and 4.3 are session passages, not tool output and not Historian claims.
- The approximate libraries from Node: 4.3 called them from Python. Their cores are the same; what a Node binding
  adds per call is not measured. Other graph parameters than those of 4.3, and other index families (IVF, DiskANN),
  were not run.
- USearch from Node on macOS and on arm64 (only x86_64-linux was built and tried), what its facts file lists as
  not established, and its memory in a session that also holds a 1.5 GB journal.
- The embedding service's speed without the other load on the host, and with chunks as they really are.
- FTS5's contentless tables under deletion (`contentless_delete`); the design appends only.
- The word rule in JavaScript against the JDK's tables: both use Unicode properties, of versions that may differ.
- Two Pi sessions writing one Historian index at once.
- Whether another session's current changes to Historian and to the services' search move what this builds on.
- Of the candidates in 4.2 only the pages named in section 14 were read; nothing but USearch, hnswlib, FAISS and
  sqlite-vec was run.

## 13. Reproducing

```bash
# 3.4: one session file; Node 24.22+; numbers only
node scripts/experiments/local-search/index-probe.mjs SESSION.jsonl
# 4.3: the benchmark's data directory (private); numpy, usearch, hnswlib and faiss of the pinned nixpkgs
python scripts/experiments/local-search/ann-probe.py --data-dir DIR --out results.jsonl
```

The largest session needs about 2 minutes and several GB of memory (`--max-old-space-size`); the second probe took
9 minutes and holds a million vectors in memory. Its rows are published as Manure artifact
`618a8830018feeb635310ce6ed773204`. The Historian counts are read-only statements over `journal.sqlite`; the platform checks,
the `sqlite-vec` timing and the reading of the embedding service are in the session that wrote this document.

## 14. Pages read on 2026-12-05

- USearch: `https://github.com/unum-cloud/usearch/blob/main/javascript/README.md`, `https://www.npmjs.com/package/usearch`
- hnswlib: `https://github.com/nmslib/hnswlib`
- sqlite-vec: `https://github.com/asg017/sqlite-vec`, `https://github.com/asg017/sqlite-vec/releases`
- vectorlite: `https://github.com/1yefuwang1/vectorlite`
- libSQL: `https://layerbase.com/blog/libsql-relational-and-vector-database` (a third party's walk through libSQL 0.24)
- zvec: `https://github.com/alibaba/zvec/blob/main/README.md`, `https://www.npmjs.com/package/@zvec/zvec`
- pgvector: `https://github.com/pgvector/pgvector`
- A benchmark of Node libraries (sqlite-vec, USearch, LanceDB, DuckDB VSS): `https://github.com/photostructure/node-vector-bench`
- A third party's comparison, used for leads and for what it quotes from the projects' pages (zvec, turbovec,
  USearch, FAISS, LanceDB): `https://xerj.org/compare/fastest-embedded-vector-database-2026`
- "A Comprehensive Empirical Evaluation of Vector Database Systems for Approximate Nearest Neighbor Search",
  arXiv:2608.12812 (August 2026): FAISS, Qdrant, Milvus, Weaviate, Chroma, pgvector, LanceDB at default settings
- Search results only, pages not read: `@faiss-node/native` (npm), Qdrant Edge (`https://qdrant.tech/edge/`), Orama
  (`https://www.npmjs.com/package/@orama/orama`), LanceDB's documentation of hybrid search

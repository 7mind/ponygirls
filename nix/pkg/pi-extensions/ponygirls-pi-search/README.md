# @ponygirls/pi-search

The local search engine of the Pi extensions (`docs/drafts/20261205-1815-local-search-engine.md`, section 6). Its
text half is a SQLite index (`node:sqlite`, FTS5) that names the documents that can contain a literal and ranks
chunks by words. It stores no text, and it is as private as the text it indexes. It also stores the embedding
vectors of chunks and ranks them exactly (below, Vectors), answers "the chunks nearest to this vector" from a
USearch graph built over them (below, The graph), and has the client of an embedding service (below, the embedding
client). Everything but the graph depends on Node's own modules only; the USearch addon is loaded when a graph is
opened. The search that joins words and vectors, and the tools, are not here.

```ts
import { openSearchIndex } from '@ponygirls/pi-search';

const index = openSearchIndex({ directory: '/path/to/session.jsonl.search' });   // directory: null: in memory
index.put({ key: 'entry-17', digest: sha256OfText, text });
index.literalCandidates('Drawer 123', { kind: 'all' });             // { kind: 'narrowed', keys } or { kind: 'unnarrowed' }
index.words('HTTPServer restart', { kind: 'keys', keys }, { limit: 10, offset: 0 });   // { hits, total }
index.close();
```

## The contract as built

**Documents.** `put` indexes `text` under `key`. The same key with the digest held does nothing, whatever the text
is; another digest replaces the document's entries. The engine never computes a digest. `digestOf`, `remove` (whether
a document was removed) and `counts` (documents and chunks) read and change the same store. A text is any JavaScript
string. A key and a digest are well-formed strings without U+0000 of at most 1,024 UTF-16 units
(`MAX_NAME_UNITS`); another one is refused (`name-not-storable`), because SQLite would store an unpaired surrogate as
U+FFFD and so two keys as one. Such a key in a scope, in `digestOf` or in `remove` names no document.

**The index holds no document as such.** No table stores a text (the two FTS5 tables are contentless; the other
tables hold keys, digests and positions), and nothing in the engine reads a text back from the index. What it does
store is, of every document, which trigrams it has, and, of every chunk, its folded words with their places in the
row. A reader of its files can reconstruct much of a text from that, and a short text completely. The index is as
private as the text, and its privacy is that of its directory (below).

**Chunks.** A text is cut into chunks that cover it without gap or overlap, each at most 2,048 bytes of UTF-8
(`MAX_CHUNK_BYTES`; an unpaired surrogate counts three), none ending inside a surrogate pair. Where the rest of the
text does not fit, the cut is the last possible place of the first kind that exists within the limit: after a line
feed; after a white space character (the Unicode property White_Space); between a word character and a code point
that is none, in either order; between two code points. An empty text has no chunk. `start` and `length` of a hit
are in UTF-16 units of the document's text.

**`literalCandidates(literal, scope)`.** Every indexed document in scope whose text contains the literal
(`String.prototype.includes`) is among `keys`, or the answer is `unnarrowed`. Documents that do not contain it may be
among `keys`: the consumer searches the texts it gets. The answer is `unnarrowed` for a literal of fewer than three
code points, for a literal with an unpaired surrogate (it may be half of a pair in a document, and part of another
code point there) and for a literal of more than 1,024 UTF-16 units (`MAX_LITERAL_UNITS`). The table is FTS5,
`trigram case_sensitive 1`, `detail=none`, one row a document; the literal is asked as the conjunction of its
trigrams.

**The word rule** (`wordCharacter`, `runs`, `fold`, `words`, `spaced`, `parts`) is the port of `chronicle.WordRule`:
a word character is a code point that is Alphabetic or of general category Nd; `spaced` puts a space after a small
letter or a digit before a capital, and before the last of several capitals that a small letter follows; the parts
of a text are the words of its spaced form. The words of a text are the longest runs of word characters of its fold,
and the fold is taken of the whole text. The index and the query cut text with these functions and no others.

**The word index** has one row a chunk: the words of the chunk, then the words of its spaced form (`HTTPServer`
gives `httpserver`, `http`, `server`; a word that no change of case touches is there twice). The fold is taken of
the whole chunk and of the whole spaced chunk. A word reaches FTS5 as the hexadecimal digits of its UTF-8 bytes
under the `ascii` tokenizer, which can neither split nor drop such a token. A word of more than 255 bytes of UTF-8
(`MAX_WORD_BYTES`) is not indexed. No stemming, no stop words.

**`words(query, scope, page)`.** Each longest run of word characters of the query, as written, is required: all of
its words, or, where its parts are other words, all of its words or all of its parts. A run is folded on its own. A
hit is a chunk; `score` is FTS5's BM25 with the sign turned, so higher is better; equal scores are ordered by key (by
code point), then by start. `total` is the number of chunks in scope that match. A `SearchRefusal` with its `reason`
is thrown, and no page returned, for: a query of more than 1,024 UTF-16 units (`query-too-long`, `MAX_QUERY_UNITS`);
a query without a word character (`no-word`); a query word above the limit (`word-too-long`); a limit that is not a
whole number from 1 to 100 (`limit-out-of-range`); an offset that is not a whole number from 0
(`offset-out-of-range`); an offset above 0 that is not below the total (`offset-beyond-total`). So an empty page has
one meaning: no chunk in scope matches. Within the bound every query is answered, however many runs it has.

**Scope** restricts both searches to the documents whose keys it lists, inside SQLite. An `unnarrowed` answer
stays `unnarrowed` under a scope.

**The directory.** An index on disk is a directory that the engine owns. `openSearchIndex` creates it where there
is none (its parent must exist) and sets the directory it created to mode 0700, whatever the process's umask. It
takes the directory's real path as the operating system resolves it (symbolic links and `..` included) and keeps its
database in a file of a fixed name inside. A real path that is not valid UTF-8 cannot be named by a JavaScript
string and is refused with `IndexDirectoryNotNameable`. A directory may have any other name: only `directory: null`
is memory.

**Privacy** is one check of the directory's owner and mode bits. A directory that is not the user's own, or whose
mode lets its group or others read, write or enter it, is refused with `IndexDirectoryNotPrivate` and left as it
is; the mode of a directory that already existed is never changed. This protects the index against other users of
the host by owner and mode bits, and by nothing more: access-control lists are not examined, no file inside the
directory is checked or changed, and the user's own processes are not defended against.

Several connections and processes may open one index (WAL). Every call is one transaction, a mutating one a write
transaction; `transaction(body)` makes the calls of `body` one transaction that takes effect as a whole or, when
`body` throws, not at all. A call waits up to five seconds for another connection's write transaction and then fails
with SQLite's error.

**Versions.** The index records two sets of versions. Its text half records the version of its format, of the word
rule and of the chunk rule: opening an index of other ones empties the text half, and the consumer puts its documents
again. Its vectors record the version of their stored form and of the chunk rule: opening an index of other ones
removes every vector and every space. So a change of the format or of the word rule empties the text and keeps the
vectors, and a change of the chunk rule empties both. An index made before the store had vectors gains their tables
when it is opened and loses nothing, and so does one made before the store recorded graph files with the table of
those records. A connection whose index was emptied, in either half, by a process of other versions fails each call
with `IndexVersionChanged`. A database without a version record is not touched: opening it fails.

## Vectors

```ts
import { openVectors } from '@ponygirls/pi-search';

const vectors = openVectors(index, { id: spaceId, dimensions: 768 });
const chunks = vectors.missing(64);                       // chunks of the index without a vector in this space
vectors.put(chunks.map((chunk, at) => ({ chunk, vector: embedded[at] })));
vectors.exact(queryVector, 10, { kind: 'all' });          // [{ chunk: { key, digest, start, length }, score }, ...]
```

**What a vector belongs to.** A vector is stored for a space, a document's key and digest, and a chunk's start and
length. It is live while the index has a document of that key with that digest and a chunk of that start and
length. Only live vectors are counted, ranked, read or reported. A chunk is named everywhere with its digest
(`ChunkRef`: key, digest, start, length): `missing` gives the digest of the text to embed, and `put` stores a vector
only while the index still holds that text under the key. A document replaced while its text was being embedded
refuses the vector, also where the new text has a chunk at the same start and length.

**When a document goes, its vectors go.** `put` of a document deletes, in its transaction, the vectors stored under
that key for another digest, in every space; `remove` deletes those of the key. Both do so whether or not the index
holds the document, because the vectors outlive the text half (above). The same key and digest put again after the
text half was emptied makes that document's vectors live again: they are not `missing`. Vectors of a key that is
never put or removed again stay in the database, unserved.

**The stored form.** A vector is brought to unit length (the norm is the square root of the sum of the squares,
added in the order of the components in double precision; each quotient is rounded to a 4-byte float) and each
component is stored as the nearest 2-byte float, little-endian. `read` and `exact` work from the stored components,
so a vector read back is the stored one, not the one given, and its length is 1 only to the precision of 2-byte
floats. A platform that is not little-endian is refused.

**Ids.** Ids ascend over all spaces of an index, and the id of a committed vector is never given to another
vector, also when the vectors are removed for other versions: the highest id given is carried over. A second vector
for a chunk deletes the first and gets a new id. What a transaction sees of its own writes, ids included, is undone
with it when it is taken back, so a caller that keeps an id, such as the builder of an index over the vectors, reads
it from committed state.

**`put(vectors)`** stores one vector for each chunk named, all or none, also inside a transaction of the caller's
that goes on after a refusal. A `VectorRefusal` with its `reason` is thrown, and nothing stored, for: more than
1,024 vectors (`too-many-vectors`, `MAX_VECTOR_BATCH`); a vector of another length than the space's dimensions
(`wrong-dimensions`); a component that is not finite (`not-finite`); nothing but zeros (`zero-vector`); a chunk that
is not, by key, digest, start and length, a chunk of the index now (`not-a-chunk`).

**`missing(limit)`** is the first `limit` chunks of the index without a live vector in the space, by key (by code
point), then start. **`counts(scope)`** is the chunks in scope and how many of them have one. `limit` is 1 to 1,024.

**`exact(query, k, scope)`** brings the query to unit length as it does a stored vector (and refuses what `put`
would refuse), and gives every live vector in scope a score: the products of the query's components and the stored
ones, added in the order of the components in double precision. It returns the `k` best, higher score first, equal
scores by key (by code point), then start. `k` is 1 to 100 (`k-out-of-range`). It reads the vectors in pages of
1,024 by ascending id inside one read transaction, and keeps only the best `k` between pages.

**`read(afterId, limit)`** returns up to `limit` (1 to 1,024) live stored vectors of the space with an id above
`afterId`, ids ascending, each with its chunk. **`live(ids)`** returns those of `ids` that are the id of a live
vector of the space; anything else in `ids` is left out. **`stored(ids)`** returns the live stored vectors whose
id is among `ids` (at most 1,024 different ones), ids ascending, each with its chunk.

**Spaces.** A space is named by its id (a string under the bounds of a key) and has one number of dimensions. It is
held from its first `put` until it is dropped. `openVectors` writes nothing; it refuses a space that the index holds
with another number of dimensions (`space-of-other-dimensions`), and so does every later call. Spaces do not see
each other's vectors or ids. `vectorSpaces(index)` lists the held spaces by id with the number of their live
vectors; `dropVectorSpace(index, id)` deletes a space with its vectors, after which the id can be held with another
number of dimensions. An id that no space is held under, or that no space can have, deletes nothing. A space
dropped also loses the record of its graph file (below).

**Scope, transactions and connections** are those of the store: a scope is filtered inside SQLite, every call is
one transaction or part of the caller's, and what one connection commits another reads.

**Limits.** `exact` is a measuring instrument: 20,000 vectors of 768 dimensions took 0.15 to 0.2 s in memory. It
visits the vectors of every space of the index to find those of one, and those of every key to find those of a
scope. `missing` reads the chunks from the first key on at each call (40 ms for 20,000 chunks that all have
vectors). No table of a text half of a later format may have a name that begins with `vector`: emptying the text
half drops every table whose name does not.

## The graph

```ts
import { nodeGraphFiles, openVectorGraph } from '@ponygirls/pi-search';

const graph = openVectorGraph(index, vectors, { clock: performance, files: nodeGraphFiles });
while (graph.advance({ vectors: 256, milliseconds: 50 }) > 0) await nextTurn();   // builds in slices
graph.nearest(queryVector, 10, { kind: 'all' });                                  // { hits, lacking, method: 'graph' }
graph.save(false);
graph.close();
```

**What it is.** A USearch graph (HNSW) over the stored vectors of one space, in the memory of the process that
opened it. The vectors are in the store and the graph is derived from them: its keys are vector ids, it is built
by `advance` from `Vectors.read`, and it can always be built again. `vectors` must be the vectors of `index`.
`openVectorGraph`, `nearest` and `advance` refuse a space that the index holds with other dimensions, as the
vectors refuse it (`space-of-other-dimensions`). The settings are those of the measurement in the proposal's
section 4.3 and are not options: inner product over the stored unit vectors, 2-byte floats, connectivity 32
(`GRAPH_CONNECTIVITY`), 256 candidates at insertion (`GRAPH_EXPANSION_ADD`), search effort 1,024
(`GRAPH_EXPANSION_SEARCH`). Insertion and search run on one thread: with more, the addon leaves inserted vectors
unreachable (`docs/drafts/20261205-1815-local-search-engine/usearch-addon-facts.md`).

**The addon** is the flake package `usearch-node`, linked as `node_modules/usearch` of the built package. It is
loaded by `openVectorGraph` and by nothing else, so the rest of the package works where it cannot load; there,
`openVectorGraph` throws `VectorGraphUnavailable` with the loader's error as its cause.

**What a graph is given.** Besides the store and the addon a graph touches a clock and the files of the index's
directory, and both are passed to `openVectorGraph`: `clock` (`now()` in milliseconds; only differences are used)
and `files` (`GraphFiles`: the names in a directory, the SHA-256 of a file, renaming, removing, and a name part
that no other writer uses). `nodeGraphFiles` is the file system of the process. The graph file itself is read and
written by the addon, by its path.

**`nearest(query, k, scope)`** gives the `k` chunks in scope nearest to the query. The query is checked and brought
to unit length, and `k` bounded (1 to 100), as `Vectors.exact` does it, with the same refusals. Every key the graph
returns is looked up in the table before it is handed out, so a hit is a chunk of the index now, in scope, and its
score is that of its own stored vector as `exact` computes it; the order is that of `exact`. What the graph itself
ranked by, distances over 2-byte floats, is not handed out. The answer is approximate in one way only: a chunk that
belongs among the `k` nearest may be missing from it (`agreement` measures how often).

- **Scope `all`** is always answered by the graph: `method: 'graph'`.
- **A scope of keys** with at most 1,024 live vectors (`SMALL_SCOPE_VECTORS`) is ranked by `Vectors.exact`:
  `method: 'exact'`, and nothing is lacking. A larger one is answered by the graph, which cannot filter: it is asked
  for 1,024 keys, what is outside the scope is dropped, and while fewer than `k` are left and the graph has more, it
  is asked for four times as many. The last question asks for every key the graph holds.
- **`lacking`** is the number of live vectors in scope that the graph does not hold, counted in the store at each
  call. `nearest` adds nothing to the graph: an empty graph answers no hits and counts every vector in scope.

**`advance(budget)`** is the only thing that grows the graph. It adds the stored vectors that the graph does not
hold, in the order of their ids, 64 read at a time (`ADVANCE_PAGE_VECTORS`), and stops after `budget.vectors`
insertions or when `budget.milliseconds` have passed on the clock given to `openVectorGraph`, which it reads once
when it begins and once before each insertion. It returns how many live vectors of the space the graph still lacks.
A budget that is not a whole number of vectors from 1 and a time above 0 is refused.

**Keys of vectors that are not live.** A document replaced or removed deletes its vector rows; their keys stay in
the graph until `nearest` meets them, drops them from the answer and takes them out of the graph. When more than a
quarter of the keys of a graph (`STALE_KEYS_SHARE`) belong to vectors that are not live, the next `advance`
discards the graph and begins to build it again; until it is built, `nearest` answers from what is there and
`lacking` counts the rest.

**Vectors that are not live for a time.** After the text half was emptied for other versions the vector rows are
there and not live until their documents are put again (Vectors, above). A graph loaded from its file then holds
their keys, and they count for the share above. `nearest` takes such a key out when it meets it and `advance` does
not add such a row, but both remember the id: when the document is put again the vector is counted in `lacking`,
and the next `advance` adds it.

**`agreement(queries, k)`** is the share of the `k` nearest by `Vectors.exact`, over all the queries and scope
`all`, that `nearest` returns; 1 where `exact` returns nothing. It measures the graph as it is, a graph that lacks
vectors included.

**The file** is a cache of the graph for the next start, and only an index in a directory has one (`save` of a
graph of an index in memory answers `in-memory`). It is `graph-<space>-<generation>.usearch` in the index's
directory, `<space>` being the number of the space in the store; a space dropped and held again has another
number. The store records, per space, the generation that is current, the greatest vector id and the number of keys
the file holds, the SHA-256 of the file's bytes, and what the graph was built under (the settings above, the
dimensions, and the version of this code's way of building, `GRAPH_FORM_VERSION`).

- **Open.** The graph starts from the file when the store names one, it was built under the same settings, the
  file is there and has the recorded SHA-256, the addon loads it, and it then has the recorded number of keys, the
  dimensions of the space and the connectivity above. A file of other bytes is not given to the addon. Otherwise
  the graph starts empty and `advance` builds it. A graph file in the directory that no record names is removed.
- **`save(force)`** writes the graph under a temporary name. Then, in one write transaction of the store: if the
  space still has the number it had when this graph was built from it, and its recorded generation is still the one
  this graph started from or last recorded, the file is renamed to the name of the next generation and recorded.
  If the space was dropped, or another graph recorded a generation in between, the temporary file is removed,
  nothing else changes, and this and every later `save` of this graph answers `superseded`. Because a file gets
  the name of a generation only inside that transaction, two savers never write one name, and a graph file without
  a record is never a save under way. When the record is committed, and not before, the graph files that no
  record names, the one of the generation before among them, are removed in a write transaction of its own. A
  temporary file of another process may be a save under way, and is never removed.
- **A graph is of the space it was built from**: the one the index held when the graph was opened, or, for a graph
  opened before the space was held, the one whose vectors `advance` first read.
- **When.** `save` counts the keys that the graph holds and its file does not: those added since the graph was
  loaded or last written, or built again, and not taken out since. Unforced, it writes when they are at least 512
  (`SAVE_MIN_VECTORS`) and at least a quarter (`SAVE_SHARE`) of the number of keys of the file; otherwise it answers
  `below-threshold`. Forced, it writes when there is one; `nothing-new` otherwise.
- **The record goes with the vectors.** The record of a space is deleted with the space, by whatever code deletes
  it (`ON DELETE CASCADE`), and versions that remove the vectors remove every record. The file is then one that no
  record names. A graph that was open on a dropped space goes on answering from the table, and its `save` answers
  `superseded`.

**Several graphs** on one index, in one process or in several, each have their own graph in memory. A vector put
through one connection is added by the `advance` of another's graph, and a document removed through one is not
answered by another's, because every answer is checked against the table.

**Transactions.** A graph is not transactional. `openVectorGraph`, `advance` and `save` read committed state and
are refused inside a transaction of the index (`VectorGraphRefusal`, `in-transaction`). `nearest` inside one answers
from the graph as it is, checked against what the transaction sees: a document it removed is not answered, a vector
it put is counted in `lacking`; the graph itself is not changed there, since the transaction may be taken back.

**Limits.**

- A graph of 20,000 vectors of 768 dimensions, on a busy host: `advance` took 1 ms a vector (20 s in all; 2 ms a
  vector was measured for vectors without clusters) and 4.5 ms when there was nothing to add, `nearest` under scope
  `all` 2.5 ms, under a scope of 5,000 keys 19 ms, a small scope ranked exactly 40 ms; `save` 60 ms for a file of
  35 MB; opening from the file 100 to 160 ms. Saving and opening read the whole file once more for its SHA-256.
- A graph from a file that holds keys of vectors that are not live for a time counts the live vectors up to the
  last one it holds at every `advance`, about 1.3 µs a vector, until none of its keys is of such a vector.
- A graph is loaded whole into memory by every process that opens it, beside the store.
- `lacking` is a count in the store at each call. While the graph is far behind it reads every live vector after
  the last one held (43 ms for 20,000 with an empty graph); when the graph has caught up it reads next to nothing.
- A scope is filtered after the graph answered. A scope that holds few of the vectors near the query makes the
  graph answer with all its keys: time that grows with the graph, not with `k`.
- `advance` and `save` block the process while they run: a slice is as long as its budget and one insertion, a
  save as long as writing the file.
- A graph that lost a `save` to another never writes a file again; the next start begins from the other's file
  and adds what that lacks.
- A graph opened at the instant another process saves may find the file of the generation it read removed; it then
  starts empty.
- The temporary file of a saver that died while writing stays in the directory.

## Where the fold differs from `TextFold`

The fold is the same rule: the lowercase of the Unicode Standard without a language, U+0130 to two code points, a
capital sigma to the final small sigma under Final_Sigma. It is computed by `String.prototype.toLowerCase`, and the
classes are the `\p{…}` classes of the same ICU, so **the tables are those of the running Node**, not of the JVM.
Node 24.22.3 has Unicode 17.0, where Chronicle's JDK has 16.0: 148,191 word characters against 143,519, and 1,488
code points that do not fold to themselves against 1,460. A Node of another Unicode version changes the rule
without changing the recorded version of the word rule.

## What FTS5 does not index as it is

- **U+0000.** The trigram tokenizer skips it in a text (`ab`, U+0000, `cd` is indexed as `abcd`), and a MATCH
  expression ends at it.
- **An unpaired surrogate.** SQLite's text is UTF-8; Node hands it over as U+FFFD.

Both are written as U+FFFD before a text is indexed and before a literal is asked. The replacement is code point by
code point, so a text that contains a literal still contains it afterwards: such a document can become a candidate
for a literal it does not contain, never the reverse. No document has to be a candidate for every literal. The
generated test found no other code point that is lost (noncharacters, controls, U+FEFF, private use and code points
above U+FFFF are among its characters).

## Limits

- **A capital sigma is folded by its surroundings**, and those of a chunk are not those of a query's run. The chunk
  `ΟΔΟΣ.Name` has the words `οδοσ`, `name`: a cased letter follows the sigma past the full stop. The query run
  `ΟΔΟΣ` is folded on its own to `οδος`. So the query `ΟΔΟΣ.Name` does not find the text `ΟΔΟΣ.Name`; the query
  `οδοσ` does. A sigma beside a chunk's edge is folded without what the next chunk holds.
- A query and a literal are bounded because FTS5 parses a query in time that grows with the square of its terms.
  Within the bound a query can still be slow: one of 512 one-letter runs that most chunks hold took 1.6 s on 19,000
  chunks.
- A literal is asked by at most 64 of its trigrams, spread evenly (`MAX_LITERAL_TRIGRAMS`). A literal of more
  trigrams narrows a little less and loses nothing.
- A run of word characters longer than a chunk is cut between two code points, and its pieces are words of their
  chunks: a piece within the word limit is indexed though the text has no such word. A word within the limit is
  never cut.
- A text of a script without spaces (Chinese, Japanese, Thai) is one word from punctuation to punctuation; the
  literal leg is the one that finds a term inside it.
- Deleted entries of the FTS5 tables are removed by FTS5's own merges; nothing here compacts the database.
- Nothing here asserts a time. On 35 million characters of this repository's sources, `put` took about ten seconds
  in memory.

## Tests

The flake check `ponygirls-pi-search` type-checks the sources and the tests and runs `node --test tests/*.test.ts`
(Node 24.22 or later) under the repository's JUnit gate, which rejects a failure, an error, a skip and a run without
a test. A bare `node --test` does not reject a skip. The contract cases run against an index in memory and one in a
directory. The exact ranking is held to a plain loop in the tests over vectors whose stored form the tests work
out themselves. The tests of the graph run the real addon, which the check links as `node_modules/usearch`, over
seeded vectors in clusters; they hold every hit to the scores of `Vectors.exact`, and the graph's agreement with the
exact ranking to a bound (0.97; observed 0.99867 over 300 queries on 6,000 vectors of 64 dimensions). One test
runs a copy of the sources from which the addon cannot be resolved. Saves that end part-way, and a space dropped
while its graph is being saved, are made by the file operations that the tests pass to the graph.

## The embedding client

`src/embedding/` is the client of an embedding service that speaks the OpenAI embeddings API and says what it serves
in a manifest (`embedding-manifest-v1`). It is a port of the services' contract: `EmbeddingSpace` and
`EmbeddingManifest` of `shared/retrieval-core`, and `EmbeddingService`, `HttpEmbeddingService` and `JsonHttp` of
`shared/model-http`. It stores nothing, retries nothing and decides nothing about adoption.

```ts
import { embeddingService, manifestId, nodeEmbeddingDependencies } from '@ponygirls/pi-search';

const service = embeddingService(configuration, nodeEmbeddingDependencies());   // throws for an invalid configuration
const manifest = await service.current(signal);        // reported: asked now; declared: what the configuration states
const embedder = service.bound(manifest);
const vectors = await embedder.documents(texts, signal);   // Float32Array[], in the order of the texts
const vector = await embedder.query(text, signal);
```

**The space and its id.** `spaceId(space)` is the SHA-256 of the UTF-8 bytes of the compact JSON array
`["embedding-space-v2",model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization]`, as
`EmbeddingSpace.id`; `manifestId` is the id of the manifest's space, and details take no part in it. An unpaired
surrogate is hashed as a question mark, as the JVM hashes it; a space with one is refused wherever a manifest is
validated.

**The manifest.** `parseManifest(text)` gives the valid manifest of a document or throws; `validateManifest` checks
a manifest that code built; `manifestDocument` writes one, members in the format's order. The bounds are the
reference's (`MAX_MANIFEST_BYTES`, `MAX_MANIFEST_NAME_UNITS`, `MAX_MANIFEST_PREFIX_UNITS`, `MAX_DIMENSIONS`,
`MAX_NATIVE_DIMENSIONS`, `MAX_MATRYOSHKA_WIDTHS`); lengths are counted in UTF-16 units. A whole number of a document
is one written in digits only: the reader keeps every number as its document writes it, so `768.0` and `7.68e2` are
refused. Of a member that a document writes twice, the last one is held. A refusal names its fault and holds no
text of the document.

**The configuration** (`EmbeddingConfiguration`) has the members of the block of `nix/lib/embedding-options.nix`:
`operationUrl`, `credentialFile`, `manifestUrl`, the seven members of the space (`model`, `revision`, `dimensions`,
`sendDimensions`, `queryPrefix`, `documentPrefix`, `normalization`), and the bounds `deadlineMs`, `maxBatch`,
`maxInputBytes`, `maxRequestBytes`, `maxResponseBytes`. A member that is not stated is `null`. The identity is
*reported* (`manifestUrl` alone) or *declared* (all seven members, no `manifestUrl`). `embeddingService` checks it
and throws: for both ways (`identity-both`), for neither or a part of the seven (`identity-neither`), for an address
that is no full HTTP URL without user information and fragment, for a manifest URL of another origin than the
operation's (the credential is sent to it), for an empty `credentialFile`, for a bound that is no whole number of at
least 1, a `deadlineMs` above a day or a `maxBatch` above 1024, and for a declared space that is not usable (no
model or revision, dimensions outside 1 to 4000, a normalization other than `cosine`). A declared space that is
usable and outside a manifest's bounds is the `manifest` failure.

**The dependencies** (`EmbeddingDependencies`) are everything the client touches: `fetch` (one HTTP exchange, which
gives the body in the bytes received), the reader of the credential file, and the timer of the deadlines.
`nodeEmbeddingDependencies()` gives those of a Node process; its exchange is made by Node's `http` and `https`
modules on a connection of its own, not by Node's `fetch`, which decodes a compressed body before its bytes can be
counted and refuses the ports that a browser refuses. The client holds no state beside what `embeddingService` was
given.

**The credential** is read from its file before every request, as `BoundedSecretFile` and `JsonHttp.credential` read
it: the path is absolute, its links are resolved, the resolved leaf is a regular file of at most 16,384 bytes of
strict UTF-8; the white space at its end is no part of it (the JVM's white space: a no-break space stays). An empty
credential sends no `Authorization`; any other is sent as `Bearer`. A file that is absent, unreadable, no regular
file, too large or no UTF-8 is the failure `credential` / `unavailable`; a credential with a control character
(below U+0020, or U+007F) is `credential` / `invalid`. No failure, message or thrown value holds the credential or
anything a transport or a file system threw.

**`current`.** Declared: the manifest of the declared space without details, and no request. Reported: a GET of
`manifestUrl` with the credential, within `MANIFEST_DEADLINE_MS` (10 s) and `MAX_MANIFEST_BYTES`; only a status of
200 to 299 is an answer; the answer must be a valid manifest with details.

**`bound(manifest)`** throws the `manifest` failure for a manifest outside its bounds, and under a declared identity
for a manifest of another id than the declared one. Under a reported identity a manifest without details can be
bound (the saved one of an identity that was declared before). A binding is of the manifest as it is when it is
bound: it keeps a copy that nothing can change, and its `manifest` (which has no setter), its prefixes, its
dimensions and its stamp are those of that copy. The manifest that a declared service gives cannot be changed either.

**A request** is a POST of `{"model":…,"input":[…],"encoding_format":"float"}`, with `"dimensions"` after them
exactly when the manifest's `sendDimensions` is true. Each input is the text with the manifest's `documentPrefix`
(`documents`) or `queryPrefix` (`query`) before it. No redirect is followed, and no compression is asked for.

**How `documents` splits.** The texts are put into requests in their order: a request takes the next text for as
long as it has fewer than `maxBatch` texts and its body stays within `maxRequestBytes`. The requests are sent one
after another, each with the whole `deadlineMs` for itself, and the vectors come back in the order of the texts. The
call gives all vectors or fails: when a request fails, the requests after it are not sent and the vectors of the
ones before it are dropped. **A text beyond its bound** fails the whole call with the `input` failure, which names
the index of the text, before anything is sent: a text that with its prefix has more than `maxInputBytes` bytes of
UTF-8 (`input-bound`) or an unpaired surrogate (`not-encodable`), and a text whose request would be beyond
`maxRequestBytes` when it holds that text alone (`request-bound`). Nothing is cut. A call without a text is
refused too (`no-text`).

**An answer** is taken in this order, and nothing of it is touched before the checks before it have passed. A
status that is no answer is `status` (a POST is answered by every status below 400, as in the reference). Under a
reported identity the header `X-Embedding-Space` must then be the bound manifest's id, once: an answer without it
(`stamp` / `absent`), with another value or with two (`stamp` / `other`) is refused before its body is touched.
Under a declared identity no header is examined. The body is read up to `maxResponseBytes` of the bytes received,
whatever its `Content-Encoding`; with the chunk that crosses the bound the failure is `response-bound` and the
request is aborted at once, without waiting for the body to close. A body that is no UTF-8 or no JSON is
`not-json`, a compressed one included: none is decoded. Then `data` must hold as many entries as the request had
texts, each with its `index` (0 to the count less one, each once, in any order; a whole number as it is written,
which `1.0` and `10e-1` are and `1e-400` is not) and its `embedding`:
exactly the manifest's dimensions, every member a finite number that is finite as a 4-byte float, and not zero in
every place as 4-byte floats; else `output`. A vector is given as a `Float32Array` of the numbers the service sent:
it is neither normalised nor refused for its norm, as in the reference.

**Deadline and cancellation.** An exchange that has not ended `deadlineMs` after it began fails as `deadline` and
is aborted. The exchange is the reading of the credential, the request, the answer's headers and the reading of its
body; the body that was read is decoded and checked after it, and that is not timed. A call whose caller's signal is aborted fails as `cancelled` and its request is aborted; a call whose signal is
aborted when it is made fails so before anything else, a declared `current` and a call with texts that would be
refused included. One call is one attempt for each request.

**Failures.** Everything is thrown as an `EmbeddingError`, whose `reason` is one of a closed set of values:

| `reason.kind` | With | The reference's code |
|---|---|---|
| `configuration` | `fault` | `config` |
| `credential` | `fault`: `unavailable`, `invalid` | `config` |
| `manifest` | `fault` | `model-identity` |
| `input` | `fault`, `index` | `invalid` |
| `transport` | | `model-transport` |
| `deadline` | `deadlineMs` | `model-timeout` |
| `cancelled` | | none: the cancellation of the caller's fibre |
| `status` | `status` | `model-http` |
| `response-bound` | `maxBytes` | `model-response-bound` |
| `stamp` | `stamp`: `absent`, `other` | `model-identity` |
| `not-json` | | `model-json` (for the manifest: `manifest` / `not-json`, as the reference turns it into `model-identity`) |
| `output` | `fault` | `model-output` |

### Where the port differs from the reference

- **No watch and no hold.** The reference's binding asks its service again at an interval, keeps an identity state
  and refuses calls while the service reports another manifest. Here `bound` only checks the stamp of every answer;
  when a manifest is adopted and what a changed one means is the consumer's.
- **No admission and no telemetry.** The reference's client has running slots, a queue (`model-busy`) and
  telemetry. Here the requests of a call are sent one after another, and calls are not limited.
- **`documents` splits.** The reference refuses more texts than `maxBatch` and a request beyond `maxRequestBytes`
  (`invalid`); here they become several requests. A single text beyond a bound is refused as there.
- **The failures are values of a kind**, not codes: the unreadable credential is told apart from the rest of
  `config`, a refused stamp from a refused manifest, and the stamp failure says whether a stamp was absent.
- **The manifest's deadline** is a parameter of the reference (10 s in production) and the constant
  `MANIFEST_DEADLINE_MS` here. The deadline of the question for the manifest includes the reading of the
  credential; in the reference only an embedding call's does.
- **The bounds of a configuration** are whole numbers up to 2^53 - 1 where the reference has 32-bit ones. The
  greatest `deadlineMs` is the reference client's day; the Nix option allows an hour.
- **Addresses** are read by Node's URL parser, and must begin, as written, with `http://` or `https://` and a host.
  The reference uses the parser of its HTTP library; texts that the two read differently were not looked for.
- **A credential with a character above U+00FF** is `credential` / `invalid`: `fetch` cannot put it into a header.
  The reference hands it to its HTTP library.
- **Decoding is not timed.** The reference's timeout encloses the decoding of an answer. Here the deadline bounds
  the exchange up to the last byte of the body; the size of the body is bounded, and its decoding and checking are
  not timed.
- **One connection for each request.** The exchange of `nodeEmbeddingDependencies()` opens a connection, sends
  `Connection: close` and keeps none; the reference's HTTP client keeps connections for further requests.
- **An answer of the largest size is examined in one piece**, without a pause: reading the indices as they are
  written costs about 0.6 s for an answer of 16 MB (1,024 vectors of 768 numbers), in which nothing else of the
  process runs.
- **The bound of an answer** is examined after each chunk, so up to one chunk is held beyond it; the reference
  reads one byte beyond it.
- **The size of a request** is that of the body this client sends, which escapes only what JSON requires. Whether
  the reference's JSON writer escapes more (U+007F to U+009F), and so counts more bytes for a text with such a
  character, was not examined.
- **Numbers of an answer.** Only a JSON number is a member of a vector or an index. Whether the reference's JSON
  library also takes a number that is written as a JSON string was not examined.

### Tests and the live check

`tests/embedding-manifest.test.ts` runs `shared/retrieval-core/src/test/resources/embedding-manifest-cases.json`, the
cases that the Scala reader and the model server's Python reader run (the flake check names the file in
`EMBEDDING_MANIFEST_CASES`). `tests/embedding-service.test.ts` runs the service over a scripted transport and a
clock that the test moves; `tests/embedding-http.test.ts` runs it with the dependencies of Node against a server on
the loopback interface and credential files in a temporary directory.

`live-check.mjs` is one run against a live service and no part of the flake check:

```bash
node live-check.mjs <operation URL> <manifest URL> <path of the credential file>
```

It prints the manifest's id, its dimensions and the lengths of its texts, whether the stamp of each answer equals
the id computed from the manifest, the vectors' lengths and norms, and whether a query is nearer to a sentence that
answers it than to an unrelated one. It prints no credential, and no text that the service chose (a model's name, a
revision, a prefix, a stamp), because a service can put into those what it was sent. Every line it prints passes
through one function that puts `<credential>` in the place of the credential's text.

# The USearch Node addon: facts about its JavaScript interface

These are facts about the JavaScript interface of the npm package `usearch` 2.26.5 as it is packaged in
`nix/pkg/usearch-node`. They were established on 2026-12-05 by reading the addon's sources in the published archive
(`javascript/lib.cpp`, `javascript/dist`, `include/usearch/index_dense.hpp`, `include/usearch/index.hpp`) and by
trial with the flake's Node (v24.22.3) on x86_64-linux. The timings come from one run on a busy host with 128
hardware threads; read them as orders of magnitude.

## How the trials were set up

- Unless a row says otherwise, an index has the settings of the flake check `usearch-node`: inner-product metric,
  2-byte floats (`f16`), 768 dimensions, connectivity 32, `expansion_add` 256, `expansion_search` 1,024,
  `multi: false`.
- The vectors are seeded random unit vectors (uniform components, then normalised). Such vectors are nearly
  orthogonal to each other, which is harder for an HNSW graph than real embeddings; recall figures are for these
  vectors only.
- "The large index" is 20,000 such vectors. Saved, it is a file of 36,244,988 bytes (34.6 MiB); `save` took 33 ms.
- Recall is the share of the exact ten nearest (a scan in JavaScript over the 4-byte floats) that the index
  returned, over 100 random queries, one query per call on one thread.
- "The wrapper" is the class `Index` of `javascript/dist`; "the native object" is `CompiledIndex` of the addon,
  which the wrapper calls.

## The facts

| # | Question | Answer | How it was established |
|---|---|---|---|
| 1a | Does an index opened with `view` or `load` take connectivity from the object that opens it or from the file? | From the file. The file also decides the dimensions, the metric, the quantization and `multi`. The values the opening object was constructed with for these are discarded. | Source: `load_from_stream` and `view` set the metric, the scalar kind, the dimensions and `multi` from the file's head, and the graph's own header carries the connectivity. Trial: an object made with connectivity 8 reported `connectivity()` 32 after `view` and after `load` of the large index. An object made with 16 dimensions, cosine metric, `f32` and `multi: true` reported `dimensions()` 768 after `view`, returned inner-product distances, and after `load` refused a duplicate key. |
| 1b | Does an opened index take the two expansion values from the object that opens it or from the file? | From the object that opens it. The file does not store them. An opener made with `expansion_search` 0 gets the library's default, which gave the same recall as 64. | Source: `expansion_add` and `expansion_search` live in the configuration of the object and are not in the file's head. Trial on the large index, the same for `view` and `load`: recall and time per query by the opener's `expansion_search` were 11.1 % and 0.21 ms at 1; 15.1 % and 0.27 ms at 16; 38.6 % and 0.73 ms at 64; 99.0 % and 4.6 ms at 1,024; 99.9 % and 28 ms at 20,000. With the value 0 the recall was 38.6 %. After `load`, 1,000 further insertions took 1.2 ms a vector when the opener had `expansion_add` 16 and 3.8 ms when it had 256. |
| 1c | Can the search effort be changed after construction? | No. A second `Index` object made with another `expansion_search` can `view` the same file; `view` of the large index took 6 to 8 ms (`load` took 34 to 36 ms). | Source: the C++ class has `change_expansion_search`, but the addon does not bind it. Trial: the methods of `Index` and of the native object are `add`, `search`, `remove`, `contains`, `count`, `dimensions`, `connectivity`, `size`, `capacity`, `save`, `load`, `view` and nothing else. |
| 2a | Which shapes does `add` accept for many vectors at once? | Accepted: one flat `Float32Array` or `Float64Array` of `count × dimensions` numbers; an array of `Float32Array` or `Float64Array`; an array of `number[]`. An `Int8Array` or `Uint8Array` is accepted and converted number by number into 4-byte floats (the bytes are not reinterpreted). Refused: a flat `number[]` (with a misleading message about the number of keys) and a `Float16Array` ("Vectors must be a TypedArray or an array of arrays."). A length that is not a multiple of the dimensions is refused. Keys may be a `bigint`, a `number[]`, a `bigint[]` or a `BigUint64Array`; their number must equal the number of vectors. A single key for several vectors is repeated for each of them, which `multi: false` then refuses as a duplicate. | Trial of each shape, and the wrapper's source: `normalizeVectors` always produces a `Float32Array` for `add` and `search`. The native object accepts `Float32Array`, `Float64Array` and `Int8Array` only. |
| 2b | What does the `threads` argument of `add` do? | It is the number of worker threads that share the vectors of that one call. The call is synchronous: it returns when all vectors are in, and the event loop is blocked until then. 0 means all hardware threads. A negative value is refused; 1.5 was accepted. For one vector per call the value hardly matters: 0.32 ms a vector with 0 and 0.28 ms with 1 over the first 2,000 vectors. More than one thread damages the index: see the section on insertion with several threads. | Source: `lib.cpp` runs the call's vectors through an executor of `threads` threads and replaces 0 with `std::thread::hardware_concurrency()`. Trial. |
| 2c | Time per vector for the large index. | One vector per call on one thread: 2.0 ms (39 s in all). Batches of 1,000 vectors: 2.1 ms with 1 thread, 0.56 ms with 4 threads, 0.15 ms with 16 threads. One call with all 20,000 vectors and 16 threads: 0.12 ms. | Trial, one run of each. |
| 3 | Does `add` grow the index by itself, or must capacity be reserved? | It grows by itself. There is nothing to reserve with: neither the wrapper nor the native object has a `reserve`. Before inserting, `add` raises the capacity to the next power of two that holds the current size plus the vectors of the call. A new index has capacity 0. `view` and `load` also leave the capacity at a power of two (32,768 for the large index). | Source: `Add` in `lib.cpp` calls `try_reserve` with `ceil2(size + tasks)`. Trial: adding one vector at a time, `capacity()` went 1, 2, 4, 8, 16, 32, 64, 128, 256, 512; after a further batch of 1,000 at size 300 it was 2,048. |
| 4a | What does `search` return on an empty index? | It does not throw. For one query it returns a `Matches` whose `keys` and `distances` have length 0. This held for an index that never held a vector, for one emptied by `remove`, and for a saved empty index opened with `view` or with `load`. For several queries it returns a `BatchMatches` whose `counts` are all 0. | Trial of each case. |
| 4b | What does `search` return when `k` is above the number of vectors? | For one query, a `Matches` whose arrays have as many entries as there are vectors (3 for an index of 3 asked for 10). For several queries, a `BatchMatches` whose `keys` and `distances` have `queries × k` entries and whose `counts` say how many of each query's `k` are valid; `get(i)` returns the valid ones. `k` of 0 throws. Under the inner-product metric the distance of a stored vector to itself is not exactly 0 and can be slightly negative (−0.0000038 was seen). | Trial; the wrapper's source for `BatchMatches.get`. |
| 5a | With `multi: false`, what does adding an existing key do? | It throws a `TypeError` "Duplicate keys not allowed in high-level wrappers". The index is unchanged: the size stays, the old vector is still found under the key, and the refused vector is not in the index. With `multi: true` the same key can be added twice (`size()` 2, `count(key)` 2). | Source: `add_` in `index_dense.hpp`. Trial. |
| 5b | Do `remove` and a new `add` of the same key work? | Yes. `remove(key)` returns 1, and 0 when the key is not there; for an array of keys it returns an array of such numbers. Afterwards `contains` is false and `size()` is one less; the capacity does not shrink. A new `add` of the key succeeds, a search for the new vector returns the key first, and a search for the old vector no longer returns it. An index saved while a removed key was not added again opens with the smaller size and never returns that key, with `view` and with `load`; after `load` the key can be added again. | Trial. Source: the slot of a removed vector is reused by the next insertion. |
| 6 | Does an index opened with `view` keep answering after another file was renamed over its path? | Yes. The old object keeps answering from the old file: the same answers as before the rename, the old keys, none of the new ones. A new `view` of the path sees the new file. Both kept answering after the path was unlinked. The same object can afterwards `view` another file. | Trial with two indexes of 3,000 vectors with distinct keys: the second was saved under a temporary name and renamed over the path (the inode changed). The old view returned its own key first for 298 of 300 queries before and after; the two misses come from building that index with 8 threads, see below. |
| 7 | Does the native `search` accept anything the declarations do not show, in particular a filter over keys? | No. The native `search` takes exactly the queries, `k` and the number of threads, and throws a `TypeError` "`Search` expects 3 arguments: queries, k[, threads]" for two or four arguments. The wrapper passes exactly three, so a fourth argument given to `Index.search` is dropped without an error. The C++ library has a search with a predicate; the addon does not call it. The native `add` likewise demands exactly three arguments. | Source: `Search` in `lib.cpp` calls `native_->search(vector, wanted)` and nothing else. Trial of the native object with 2, 3 and 4 arguments and of the wrapper with 4. |
| 8 | Is an exact search over an index reachable through any exported call? | No. The addon exports `version`, `hardwareAccelerationCompiled`, `hardwareAccelerationAvailable`, `exactSearch` and `CompiledIndex`. `exactSearch` takes a raw matrix, not an index (given an `Index` it throws), and returns row numbers as keys. The C++ search has an `exact` flag that the addon never sets. A search effort equal to the size of the index is not exact either: 99.9 % recall at 28 ms a query on the large index. `exactSearch` also has a defect of its own: see the section on views. | Source: `InitAll` and `Search` in `lib.cpp`. Trial. |
| 9 | Resident memory of the process after `load` and after `view` of the large index. | Before opening (Node, the addon and 200 query vectors loaded): 62 MB. After `load`: 103 MB, the growth being anonymous memory (12 MB to 53 MB). After `view`: 74 MB (anonymous 12 MB to 18 MB, file-backed 51 MB to 56 MB). After 200 searches: 126 MB after `load` and 127 MB after `view`; under `view` the growth is 30 MB of file-backed pages and 23 MB of anonymous memory. Node alone, without the addon, had 51 MB. | Trial: one process for each way of opening, `VmRSS`, `RssAnon` and `RssFile` of `/proc/self/status`. The host has 128 hardware threads; the anonymous memory that searching adds may depend on that number, which was not tested. |

## What a user of the addon must know besides

### Insertion with more than one thread leaves vectors unreachable

An index built by `add` with `threads` above 1 contains vectors that no search can return. `size()` counts them and
`contains(key)` is true for them, but a search for their own vector returns another key first, and a search that
asks for every vector of the index returns fewer keys than `size()`.

Counts, for the large index built with one `add` call (a search for all 20,000 on one thread):

| Threads of the `add` call | Keys returned by a search for all 20,000 |
|---|---|
| 1 | 20,000 |
| 2 | 19,993 |
| 4 | 19,986 |
| 16 | 19,949 |

The count at 16 threads differs between runs (19,949 and 19,966 keys returned were seen). Counted the other way,
as stored vectors that do not come back first when asked as a query at search effort 1,024:

| Vectors | 1 thread, one call | 1 thread, one vector per call | 8 threads | 16 threads |
|---|---|---|---|---|
| 2,000 | 0 | 0 | 9 | 15 |
| 3,000 | 0 | 0 | 13 | 28 |
| 20,000 | 0 | 0 | 18 | 46 |

Three further builds of the 20,000 with 16 threads gave 44, 50 and 51 such vectors. For twelve of the 51, a search
of their own vector for 20,000 results returned 19,949 keys without their own key, while `contains` was true.

What was ruled out as the cause:

- The quantization: with `f32` instead of `f16`, 16 threads left 47 vectors unreachable (19,953 returned).
- The settings: with connectivity 16 and `expansion_add` 128, 16 threads left 59 unreachable (19,941 returned).
- A race while the graph is still empty: the affected rows are spread over the whole index, and inserting the first
  1, 64 or 1,024 vectors on one thread before the rest on 16 threads still left 45, 41 and 30 vectors that did not
  come back first.
- The size of the batch: batches of 1,000 with 16 threads left 45.
- Saving: an index built with 16 threads returned the same number of keys in memory and after `save` and `view`.

An index built on one thread had none in any trial. The flake check therefore inserts on one thread.

### `exactSearch` ignores a typed-array view's byte offset

`exactSearch` reads the dataset and the queries from the start of the `ArrayBuffer` behind the typed array, not from
where a view begins. A query given as `matrix.subarray(42 * dimensions, 43 * dimensions)` was answered as if it
were row 0 (keys 0 and 7 instead of 42 and 30); the same numbers copied into a new `Float32Array` gave 42 and 30. A
dataset given as a `subarray` starting at row 50 was read from row 0. No error is raised. Source: `exactSearch` in
`lib.cpp` uses `ArrayBuffer().Data()`. `Index.add` and `Index.search` are not affected: they use the typed array's
own data pointer, and a `subarray` query returned the right keys.

### A batch `add` is not atomic on a duplicate key

When one key of a batch already exists (`multi: false`), `add` throws the duplicate-key `TypeError`, but the vectors
it inserted before reaching that key stay in the index. Trial with one thread: the batch of keys 50 (new), 3
(existing), 51 (new) threw; afterwards `size()` was one more, `contains` was true for 50 and false for 51. With
several threads the order in which the vectors of a batch are taken is not fixed, so which of them stay is not
predictable from their position.

### A viewed index refuses `add` and `remove`

An index opened with `view` is immutable. `add` throws a `TypeError` with the uninformative message "Insertion
failed"; `remove` throws an `Error` "Can't remove from an immutable index". An index opened with `load` accepts
both.

### The thread-count error and its condition

A call fails with a `TypeError` "Reserve capacity ahead of searches!" when more worker threads are at work in it
than the index has per-thread working slots. Trial on this host of 128 hardware threads: a batch search of 1,000
queries with `threads` 512 threw it. What worked: on an index whose first `add` had used 1 thread, an `add` of 20
vectors with 8 threads (the capacity sufficed) and then a batch search of 64 queries with 8 threads; on an index
whose `add` had used 8 threads, batch searches with 8 and with 16 threads; on a viewed index, batch searches with 8
threads and with `threads` 0; on the large index, an `add` of 20 vectors with `threads` 512. A search of a single
query worked with `threads` 8 and 0, and it is no faster for them: 5.2 ms with 1 and with 0.

Batch search on the large index took, per query, 5.4 ms with 1 thread, 0.34 ms with 16 and 0.50 ms with 0 (a batch
of 100 queries).

From the source, not confirmed by trial: the number of slots is fixed when capacity is reserved (in `add` when the
index grows, and in `load` and `view`), it never decreases, and the corresponding error of `add` is "Reserve
capacity ahead of insertions!".

### Other errors seen

- `load` of a file that is not an index: `TypeError` "Failed to read vectors".
- `view` of a path that does not exist: `TypeError` "No such file or directory".

### Both entries of the package load

`import ... from "usearch"` (the ESM build) and `require("usearch")` (the CommonJS build) both load the addon from
the packaged directory and export the same names: `Index`, `MetricKind`, `ScalarKind`, `Matches`, `BatchMatches`,
`exactSearch` and a default object holding them.

## Not established

- Anything on a platform other than x86_64-linux; the addons for aarch64-linux and macOS were not run.
- Why insertion with several threads leaves vectors unreachable, whether a later version of the package does the
  same, and whether such an index can be repaired other than by building it again on one thread.
- The exact number of per-thread slots an index has on a given host, and the thread-count error of `add` by trial.
- Whether the memory that searching adds depends on the number of hardware threads.
- What happens to an index opened with `view` when its file is overwritten in place instead of replaced by a rename.
- Recall and timings on real embedding vectors; all figures here are for random unit vectors.
- The timings beyond their order of magnitude: each is one run on a busy host.

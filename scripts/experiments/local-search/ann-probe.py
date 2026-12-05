#!/usr/bin/env python3
"""Exact vector search against approximate index libraries, on the embedding benchmark's real vectors, at the sizes
of local corpora. Design note: docs/drafts/20261205-1815-local-search-engine.md, section 4.

  python ann-probe.py --data-dir DIR --out results.jsonl [--sizes 10000,100000] [--large-sizes 1000000] [--threads 16]

DIR is the data directory of scripts/embedding-benchmark (private). The corpus is a seeded sample of the pieces'
vectors of run "tuning"; the queries are slices R, T and S of the same run. Two geometries: the stock model at 768
dimensions, and the October student cut to its leading 128 components and normalised. Writes aggregates only: no
query, no piece, no id. Needs numpy, usearch, hnswlib and faiss; queries run on one thread, builds on --threads.

Two recalls of the ten nearest, in percent. "by id": how many of the exact ten were returned. "by score": how many
of the returned ten are as near as the exact tenth (within 1e-5 of its inner product), so that a piece is not counted
as missed when another piece with the same vector was returned in its place.
"""
import argparse
import json
import os
import tempfile
import time

os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")

import faiss  # noqa: E402
import hnswlib  # noqa: E402
import numpy as np  # noqa: E402
from usearch.index import Index  # noqa: E402

SEED = 20261205
K = 10
CONNECTIVITY = 16
EXPANSION_ADD = 128
EXPANSIONS_SEARCH = (64, 256, 1024)
# A denser graph built with more effort, for USearch only: what more of both buys.
STRONG_CONNECTIVITY = 32
STRONG_EXPANSION_ADD = 256
SCORE_TOLERANCE = 1e-5
TIMED_QUERIES = 300
GEOMETRIES = (("eg2", 768), ("student", 128))


def unit(rows: np.ndarray, dims: int) -> np.ndarray:
    cut = np.ascontiguousarray(rows[:, :dims], dtype=np.float32)
    return cut / np.linalg.norm(cut, axis=1, keepdims=True)


def recall(found: np.ndarray, truth: np.ndarray) -> float:
    hits = sum(len(set(f.tolist()) & set(t.tolist())) for f, t in zip(found, truth))
    return 100.0 * hits / truth.size


def recalls(found: np.ndarray, truth: np.ndarray, tenth: np.ndarray, corpus: np.ndarray, queries: np.ndarray) -> dict:
    """Both recalls of `found`. A slot an index left empty (a key outside the corpus) counts as a miss."""
    near = 0
    for row, query, bound in zip(found, queries, tenth):
        valid = row[(row >= 0) & (row < corpus.shape[0])]
        near += int(np.count_nonzero(corpus[np.unique(valid)] @ query >= bound - SCORE_TOLERANCE))
    return {"recall_at_10": recall(found, truth), "recall_at_10_by_score": 100.0 * near / truth.size}


def timed(search, queries: np.ndarray) -> tuple[float, float]:
    """Median and 95th percentile, in milliseconds, of one query at a time."""
    times = []
    for query in queries[:TIMED_QUERIES]:
        start = time.perf_counter()
        search(query)
        times.append((time.perf_counter() - start) * 1000.0)
    return float(np.median(times)), float(np.percentile(times, 95))


def numpy_top(corpus: np.ndarray, query: np.ndarray) -> np.ndarray:
    scores = corpus @ query
    best = np.argpartition(-scores, K)[:K]
    return best[np.argsort(-scores[best])]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--sizes", default="10000,100000", help="corpus sizes for every method")
    parser.add_argument("--large-sizes", default="1000000", help="corpus sizes for exact search and USearch only")
    parser.add_argument("--threads", type=int, default=16, help="threads of a build and of the ground truth")
    arguments = parser.parse_args()
    sizes = [int(n) for n in arguments.sizes.split(",") if n]
    large = [int(n) for n in arguments.large_sizes.split(",") if n]
    out = open(arguments.out, "w", encoding="utf-8")

    def emit(row: dict) -> None:
        out.write(json.dumps(row) + "\n")
        out.flush()
        print(json.dumps(row), flush=True)

    emit({"kind": "run", "seed": SEED, "k": K, "connectivity": CONNECTIVITY, "expansion_add": EXPANSION_ADD, "threads": arguments.threads,
          "numpy": np.__version__, "faiss": faiss.__version__, "load_average": os.getloadavg()[0], "started": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})
    for model, dims in GEOMETRIES:
        vectors = os.path.join(arguments.data_dir, "runs", "tuning", "vectors", model)
        pieces = np.load(os.path.join(vectors, "chronicle", "texts.f16.npy"), mmap_mode="r")
        queries = unit(np.concatenate([np.load(os.path.join(vectors, "queries", f"{slice_}.f16.npy")) for slice_ in ("R", "T", "S")]), dims)
        order = np.random.default_rng(SEED).permutation(pieces.shape[0])
        for size in sizes + large:
            every = size in sizes
            corpus = unit(pieces[np.sort(order[:size])], dims)
            keys = np.arange(size, dtype=np.uint64)
            faiss.omp_set_num_threads(arguments.threads)
            flat = faiss.IndexFlatIP(dims)
            flat.add(corpus)
            scores, truth = flat.search(queries, K)
            tenth = scores[:, K - 1]
            check = np.stack([numpy_top(corpus, query) for query in queries[:20]])
            base = {"kind": "result", "model": model, "dimensions": dims, "size": size, "queries": int(queries.shape[0])}
            emit({**base, "method": "ground truth", "numpy_agrees_at_10": recall(check, truth[:20]),
                  "queries_with_a_tie_at_the_tenth": int(np.count_nonzero(flat.search(queries, K + 1)[0][:, K] >= tenth - SCORE_TOLERANCE))})

            def measured(found: np.ndarray) -> dict:
                return recalls(np.asarray(found, dtype=np.int64), truth, tenth, corpus, queries)

            median, p95 = timed(lambda query: numpy_top(corpus, query), queries)
            emit({**base, "method": "exact, numpy, 4-byte floats", "recall_at_10": 100.0, "recall_at_10_by_score": 100.0, "median_ms": median, "p95_ms": p95, "megabytes": corpus.nbytes / 1e6})
            faiss.omp_set_num_threads(1)
            median, p95 = timed(lambda query: flat.search(query[None, :], K), queries)
            emit({**base, "method": "exact, FAISS flat, 4-byte floats", "recall_at_10": 100.0, "recall_at_10_by_score": 100.0, "median_ms": median, "p95_ms": p95, "megabytes": corpus.nbytes / 1e6})

            graphs = [("f16", CONNECTIVITY, EXPANSION_ADD)]
            if every:
                graphs += [("i8", CONNECTIVITY, EXPANSION_ADD), ("f16", STRONG_CONNECTIVITY, STRONG_EXPANSION_ADD)]
            for dtype, connectivity, expansion_add in graphs:
                index = Index(ndim=dims, metric="ip", dtype=dtype, connectivity=connectivity, expansion_add=expansion_add, expansion_search=EXPANSIONS_SEARCH[0])
                start = time.perf_counter()
                index.add(keys, corpus, threads=arguments.threads)
                build = time.perf_counter() - start
                megabytes = len(index.save()) / 1e6
                if dtype == "f16" and connectivity == CONNECTIVITY:
                    found = index.search(queries, K, threads=arguments.threads, exact=True).keys
                    median, p95 = timed(lambda query: index.search(query, K, threads=1, exact=True), queries)
                    emit({**base, "method": "exact, USearch, 2-byte floats", **measured(found), "median_ms": median, "p95_ms": p95, "megabytes": megabytes})
                for expansion in EXPANSIONS_SEARCH:
                    index.expansion_search = expansion
                    found = index.search(queries, K, threads=arguments.threads).keys
                    median, p95 = timed(lambda query: index.search(query, K, threads=1), queries)
                    emit({**base, "method": f"USearch HNSW, {dtype}", "connectivity": connectivity, "expansion_add": expansion_add, "expansion_search": expansion,
                          **measured(found), "median_ms": median, "p95_ms": p95, "build_s": build, "megabytes": megabytes})
                del index
            if not every:
                continue

            graph = hnswlib.Index(space="ip", dim=dims)
            graph.init_index(max_elements=size, ef_construction=EXPANSION_ADD, M=CONNECTIVITY, random_seed=SEED)
            graph.set_num_threads(arguments.threads)
            start = time.perf_counter()
            graph.add_items(corpus, keys)
            build = time.perf_counter() - start
            with tempfile.TemporaryDirectory() as directory:
                graph.save_index(os.path.join(directory, "index.bin"))
                megabytes = os.path.getsize(os.path.join(directory, "index.bin")) / 1e6
            for expansion in EXPANSIONS_SEARCH:
                graph.set_ef(expansion)
                graph.set_num_threads(arguments.threads)
                found = graph.knn_query(queries, k=K)[0]
                graph.set_num_threads(1)
                median, p95 = timed(lambda query: graph.knn_query(query, k=K), queries)
                emit({**base, "method": "hnswlib HNSW, 4-byte floats", "connectivity": CONNECTIVITY, "expansion_add": EXPANSION_ADD, "expansion_search": expansion,
                      **measured(found), "median_ms": median, "p95_ms": p95, "build_s": build, "megabytes": megabytes})
            del graph

            faiss.omp_set_num_threads(arguments.threads)
            layered = faiss.IndexHNSWFlat(dims, CONNECTIVITY, faiss.METRIC_INNER_PRODUCT)
            layered.hnsw.efConstruction = EXPANSION_ADD
            start = time.perf_counter()
            layered.add(corpus)
            build = time.perf_counter() - start
            megabytes = faiss.serialize_index(layered).nbytes / 1e6
            for expansion in EXPANSIONS_SEARCH:
                layered.hnsw.efSearch = expansion
                faiss.omp_set_num_threads(arguments.threads)
                found = layered.search(queries, K)[1]
                faiss.omp_set_num_threads(1)
                median, p95 = timed(lambda query: layered.search(query[None, :], K), queries)
                emit({**base, "method": "FAISS HNSW, 4-byte floats", "connectivity": CONNECTIVITY, "expansion_add": EXPANSION_ADD, "expansion_search": expansion,
                      **measured(found), "median_ms": median, "p95_ms": p95, "build_s": build, "megabytes": megabytes})
            del layered, flat
    emit({"kind": "end", "load_average": os.getloadavg()[0], "ended": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})
    out.close()


if __name__ == "__main__":
    main()

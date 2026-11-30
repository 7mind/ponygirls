#!/usr/bin/env python3
"""Question: can ClickHouse's vector similarity index serve the semantic leg of the retrieval library (nearest sources
by the cosine distance of their nearest chunk, authorisation before the limit)?

A table of CHUNKS chunks with DIM-dimensional vectors and an HNSW index. Steps: (A) the settings and the server's own
description of the filter strategies; (B) without a filter: the index against the exact scan (recall, latency, plan);
(C) the largest LIMIT the index serves; (D) with a filter that keeps 1 % of the rows, per strategy: how many of the
exact filtered top 10 come back, whether the plan uses the index, latency; (E) post-filtering with a multiplier, on
the 1 % filter and on one that keeps half of the rows; (F) the library's shape: nearest chunk per source.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/05_vector.py
"""
import random, statistics, time
import chlab

CHUNKS, DIM, QUERIES = 120_000, 64, 20
r = chlab.Report("05 vector similarity index")
with chlab.server("vec") as s:
    r.note("server", s.version())
    r.note("A: settings [name, value, tier]", s.rows("SELECT name, value, tier FROM system.settings WHERE name IN ('enable_vector_similarity_index','hnsw_candidate_list_size_for_search','max_limit_for_vector_search_queries','vector_search_filter_strategy','vector_search_postfilter_multiplier','vector_search_with_rescoring') ORDER BY name"))
    described = s.one("SELECT description FROM system.settings WHERE name='vector_search_filter_strategy'").replace("\n", " ")
    r.note("A: the server's description of vector_search_filter_strategy", described)
    r.check("A: that description says pre-filtering is a brute-force search", True, "prefilter" in described and "brute-force" in described)
    s.q(f"""CREATE TABLE chunks(namespace String, source_id UInt32, generation String, ordinal UInt8, tenant UInt16, embedding Array(Float32),
              CONSTRAINT dims CHECK length(embedding) = {DIM},
              INDEX nearest embedding TYPE vector_similarity('hnsw', 'cosineDistance', {DIM}))
            ENGINE=MergeTree ORDER BY (namespace, source_id, ordinal)""")
    t0 = time.time()
    # 200 cluster centres, each chunk near one of them: a query has true neighbours.
    s.q(f"""INSERT INTO chunks SELECT 'ns', intDiv(number, 4), 'g1', number % 4, intDiv(number, 4) % 100,
              arrayMap(i -> toFloat32(sin(cityHash64(number % 200, i) % 1000) + 0.35 * (cityHash64(number, i) % 2000 / 1000 - 1)), range({DIM}))
            FROM numbers({CHUNKS})""", async_insert=0, timeout=900)
    s.q("OPTIMIZE TABLE chunks FINAL", timeout=900)
    r.note("load and index build, s", round(time.time() - t0, 1))

    rnd = random.Random(3)
    seeds = [rnd.randrange(CHUNKS) for _ in range(QUERIES)]
    vectors = [s.one(f"SELECT toString(arrayMap(x -> x + 0.01, embedding)) FROM chunks WHERE source_id={n // 4} AND ordinal={n % 4}") for n in seeds]
    def sql(v, k, where=""):
        return f"SELECT source_id, ordinal FROM chunks WHERE namespace='ns' {where} ORDER BY cosineDistance(embedding, {v}) LIMIT {k}"
    def top(v, k, where="", **settings):
        t = time.perf_counter(); rows = s.rows(sql(v, k, where), **settings); return {tuple(x) for x in rows}, (time.perf_counter() - t) * 1000
    def uses_index(v, k, where="", **settings):
        return "Name: nearest" in s.q("EXPLAIN indexes=1 " + sql(v, k, where), **settings)

    for k in (10, 100):
        recall, ta, te = [], [], []
        for v in vectors:
            exact, t1 = top(v, k, use_skip_indexes=0); approx, t2 = top(v, k)
            recall.append(len(exact & approx) / k); te.append(t1); ta.append(t2)
        r.check(f"B: LIMIT {k}, no filter: mean recall of the index against the exact scan is at least 0.95", True, sum(recall) / len(recall) >= 0.95)
        r.note(f"B: LIMIT {k}: mean / worst recall over {QUERIES} queries; ms median exact scan / index", "%.3f / %.2f; %.1f / %.1f" % (sum(recall) / len(recall), min(recall), statistics.median(te), statistics.median(ta)))
    r.check("B: the plan of the unfiltered query uses the index", True, uses_index(vectors[0], 10))

    r.check("C: the plan uses the index at LIMIT 1000 and not at LIMIT 1001 [1000, 1001]", [True, False], [uses_index(vectors[0], 1000), uses_index(vectors[0], 1001)])
    r.check("C: with max_limit_for_vector_search_queries = 4000 the plan uses the index at LIMIT 4000", True, uses_index(vectors[0], 4000, max_limit_for_vector_search_queries=4000))

    where = "AND tenant = 7"   # 1 % of the rows
    exact = [top(v, 10, where, use_skip_indexes=0)[0] for v in vectors]
    seen = {}
    for strategy in ("auto", "postfilter", "prefilter"):
        got = [top(v, 10, where, vector_search_filter_strategy=strategy) for v in vectors]
        hits = [len(e & g[0]) for e, g in zip(exact, got)]
        seen[strategy] = (sum(hits) / len(hits), min(len(g[0]) for g in got), uses_index(vectors[0], 10, where, vector_search_filter_strategy=strategy), statistics.median(g[1] for g in got))
        r.note(f"D: filter on 1 % of the rows, strategy {strategy}: mean hits of the exact top 10, fewest rows returned, index in the plan, ms median", "%.2f, %d, %s, %.1f" % seen[strategy])
    r.note("D: the exact scan of the filtered rows with skip indexes off, ms median", round(statistics.median(top(v, 10, where, use_skip_indexes=0)[1] for v in vectors), 1))
    r.check("D: prefilter returns the exact top 10 of the filtered rows for every query", (10.0, 10), seen["prefilter"][:2])
    r.check("D: postfilter returns fewer than 10 rows for some query (here: none for any)", True, seen["postfilter"][1] < 10)
    r.check("D: auto behaves as postfilter", seen["postfilter"][:2], seen["auto"][:2])
    r.check("D: the index is in the plan under [auto, postfilter, prefilter]", [True, True, False], [seen[x][2] for x in ("auto", "postfilter", "prefilter")])
    scan = statistics.median(top(v, 10, where, use_skip_indexes=0)[1] for v in vectors)
    r.check("D: prefilter costs what the scan of the filtered rows costs (between half and twice), and at least twice the index path", [True, True], [scan / 2 <= seen["prefilter"][3] <= scan * 2, seen["prefilter"][3] >= 2 * seen["postfilter"][3]])

    half = "AND tenant < 50"
    exact_half = [top(v, 10, half, use_skip_indexes=0)[0] for v in vectors]
    for label, cond, truth in (("1 %", where, exact), ("50 %", half, exact_half)):
        for multiplier in (1, 10, 100):
            got = [top(v, 10, cond, vector_search_filter_strategy="postfilter", vector_search_postfilter_multiplier=multiplier) for v in vectors]
            hits = [len(e & g[0]) for e, g in zip(truth, got)]
            full = [len(g[0]) == 10 for g in got]
            exact_when_full = all(len(e & g[0]) >= 9 for e, g, f in zip(truth, got, full) if f)
            r.note(f"E: postfilter, filter keeps {label}, multiplier {multiplier}: queries with 10 rows, mean hits, ms median; when 10 rows came back at least 9 are of the exact top 10", "%d of %d, %.2f, %.1f; %s" % (sum(full), len(full), sum(hits) / len(hits), statistics.median(g[1] for g in got), exact_when_full))

    shape = f"""SELECT source_id, min(d) AS distance FROM (SELECT source_id, cosineDistance(embedding, {vectors[0]}) AS d FROM chunks WHERE namespace='ns' ORDER BY d LIMIT 400)
                GROUP BY source_id ORDER BY distance, source_id LIMIT 100"""
    exact_shape = f"""SELECT source_id, min(cosineDistance(embedding, {vectors[0]})) AS distance FROM chunks WHERE namespace='ns' GROUP BY source_id ORDER BY distance, source_id LIMIT 100"""
    a = [x[0] for x in s.rows(shape)]; e = [x[0] for x in s.rows(exact_shape, use_skip_indexes=0)]
    r.check("F: nearest 100 sources through the index (4 chunks read per window slot): at least 95 are among the exact 100", True, len(set(a) & set(e)) >= 95)
    r.note("F: common sources, same order", (len(set(a) & set(e)), a == e))
r.done()

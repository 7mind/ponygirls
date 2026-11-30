#!/usr/bin/env python3
"""Question: can ClickHouse's vector similarity index serve the semantic leg of the retrieval library (nearest sources
by the cosine distance of their nearest chunk, authorisation before the limit), and how do its results differ from the
exact scan?

A table of CHUNKS chunks with DIM-dimensional vectors and an HNSW index. Steps: (A) status in this version; (B) the
exact scan against the index: recall of the nearest 10 and 100 over QUERIES queries, latency, plan; (C) the largest
LIMIT the index serves; (D) a selective authorisation filter with the index: how many of the exact filtered top 10
come back under each filter strategy; (E) the library's shape: nearest chunk per source, then the nearest sources.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/05_vector.py
"""
import random, time
import chlab

CHUNKS, DIM, QUERIES = 120_000, 64, 20
r = chlab.Report("05 vector similarity index")
with chlab.server("vec") as s:
    r.note("server", s.version())
    r.note("A: settings [name, value, tier]", s.rows("SELECT name, value, tier FROM system.settings WHERE name IN ('enable_vector_similarity_index','query_plan_try_use_vector_search','hnsw_candidate_list_size_for_search','max_limit_for_vector_search_queries','vector_search_filter_strategy','vector_search_with_rescoring') ORDER BY name"))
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
    r.note("index on disk [name, type, compressed MiB]", s.rows("SELECT name, type_full, round(data_compressed_bytes/1048576,1) FROM system.data_skipping_indices WHERE table='chunks'"))

    rnd = random.Random(3)
    def qvec(c):
        return "[" + ",".join("%.6f" % (__import__("math").sin((hash((c, i)) % 1000)) + rnd.uniform(-0.3, 0.3)) for i in range(DIM)) + "]"
    # Query vectors: stored vectors of random rows, slightly perturbed, so that each has real neighbours.
    seeds = [rnd.randrange(CHUNKS) for _ in range(QUERIES)]
    vectors = [s.one(f"SELECT toString(arrayMap(x -> x + 0.01, embedding)) FROM chunks WHERE source_id={n // 4} AND ordinal={n % 4}") for n in seeds]
    def top(v, k, where="", **settings):
        sql = f"SELECT source_id, ordinal FROM chunks WHERE namespace='ns' {where} ORDER BY cosineDistance(embedding, {v}) LIMIT {k}"
        t = time.perf_counter(); rows = s.rows(sql, **settings); return {tuple(x) for x in rows}, (time.perf_counter() - t) * 1000, sql
    for k in (10, 100):
        recall, ta, te = [], [], []
        for v in vectors:
            exact, t1, _ = top(v, k, use_skip_indexes=0); approx, t2, sql = top(v, k)
            recall.append(len(exact & approx) / k); te.append(t1); ta.append(t2)
        r.note(f"B: LIMIT {k}: mean / min recall of the index against the exact scan over {QUERIES} queries", "%.3f / %.2f" % (sum(recall) / len(recall), min(recall)))
        r.note(f"B: LIMIT {k}: ms median, exact scan / index", "%.1f / %.1f" % (sorted(te)[len(te) // 2], sorted(ta)[len(ta) // 2]))
    plan = s.q("EXPLAIN indexes=1 " + top(vectors[0], 10)[2])
    r.note("B: plan lines that name the index", [l.strip() for l in plan.splitlines() if "nearest" in l or "vector" in l.lower()][:4])

    for k in (1000, 1001, 4000):
        try:
            got, ms, sql = top(vectors[0], k); used = "nearest" in s.q("EXPLAIN indexes=1 " + sql)
            r.note(f"C: LIMIT {k}", f"{len(got)} rows, index in the plan: {used}, {ms:.0f} ms")
        except chlab.HttpError as e:
            r.note(f"C: LIMIT {k}", e.body[:200])

    where = "AND tenant = 7"   # 1 % of the sources
    for strategy in ("auto", "prefilter", "postfilter"):
        found = []
        for v in vectors:
            exact, _, _ = top(v, 10, where, use_skip_indexes=0)
            approx, _, _ = top(v, 10, where, vector_search_filter_strategy=strategy)
            found.append((len(exact & approx), len(approx)))
        r.note(f"D: filter on 1 % of the rows, strategy {strategy}: mean hits of the exact top 10, fewest rows returned", "%.2f, %d" % (sum(f[0] for f in found) / len(found), min(f[1] for f in found)))

    shape = f"""SELECT source_id, min(d) AS distance FROM (SELECT source_id, cosineDistance(embedding, {vectors[0]}) AS d FROM chunks WHERE namespace='ns' ORDER BY d LIMIT 400)
                GROUP BY source_id ORDER BY distance, source_id LIMIT 100"""
    exact_shape = f"""SELECT source_id, min(cosineDistance(embedding, {vectors[0]})) AS distance FROM chunks WHERE namespace='ns' GROUP BY source_id ORDER BY distance, source_id LIMIT 100"""
    a = [x[0] for x in s.rows(shape)]; e = [x[0] for x in s.rows(exact_shape, use_skip_indexes=0)]
    r.note("E: nearest 100 sources through the index (4 chunks read per window slot) against the exact grouping: common sources, same order", (len(set(a) & set(e)), a == e))
r.done()

#!/usr/bin/env python3
"""Question: can ClickHouse's text index serve the lexical leg of the retrieval library, and what of PostgreSQL's
`document @@ websearch_to_tsquery('english', ?)` ranked by `ts_rank_cd` has no counterpart?

A table of CHUNKS chunks with a text index over the body. Steps: (A) status of the index type in this version;
(B) "all words" as hasAllTokens, with its plan (does the index decide the granules?); (C) the same result without the
index (exactness of the index); (D) words that PostgreSQL's english configuration would match through stemming;
(E) phrase, OR and negation; (F) what there is for ranking; (G) latency with and without the index;
(H) the authorised lexical query of the library (scope by audience and attribute, best chunk per source, count, page).
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/04_fulltext.py
"""
import json, random, time
import chlab

CHUNKS = 400_000
r = chlab.Report("04 full-text index")
with chlab.server("fts") as s:
    r.note("server", s.version())
    r.note("A: settings of the text index [name, value, tier]", s.rows("SELECT name, value, tier FROM system.settings WHERE name IN ('enable_full_text_index','allow_experimental_full_text_index','query_plan_direct_read_from_text_index')"))
    s.multi("""CREATE TABLE sources(namespace String, id String, version String, head_generation String, eligible UInt8, archived UInt8, seq UInt64)
                 ENGINE=ReplacingMergeTree(seq) ORDER BY (namespace, id);
               CREATE TABLE audience(namespace String, source_id String, principal String) ENGINE=MergeTree ORDER BY (namespace, principal, source_id);
               CREATE TABLE head_chunks(namespace String, source_id String, generation String, ordinal UInt32, chunk_id String, body String,
                 INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body)))
                 ENGINE=MergeTree ORDER BY (namespace, source_id, ordinal)""")
    rnd = random.Random(7)
    vocab = [f"w{i:05d}" for i in range(20000)]
    lines = []
    for i in range(CHUNKS):
        words = [vocab[min(int(rnd.paretovariate(1.1)), 19999)] for _ in range(40)]
        if i % 5000 == 0: words += ["alpha", "beta"]
        if i % 7000 == 0: words += ["running", "Connections"]
        if i == 12345: words = ["quick", "brown", "fox", "alpha", "beta"]
        lines.append(json.dumps({"namespace": "ns", "source_id": f"s{i // 4:07d}", "generation": "g1", "ordinal": i % 4, "chunk_id": f"c{i % 4}", "body": " ".join(words)}))
    for at in range(0, CHUNKS, 100_000):
        s.q("INSERT INTO head_chunks FORMAT JSONEachRow", "\n".join(lines[at:at + 100_000]), async_insert=0)
    s.q("INSERT INTO sources SELECT 'ns', concat('s', leftPad(toString(number), 7, '0')), 'v1', 'g1', 1, 0, 1 FROM numbers(%d)" % (CHUNKS // 4), async_insert=0)
    s.q("INSERT INTO audience SELECT 'ns', concat('s', leftPad(toString(number), 7, '0')), if(intDiv(number, 1250) % 2 = 0, 'reader', 'other') FROM numbers({n})".format(n=CHUNKS // 4), async_insert=0)
    s.q("OPTIMIZE TABLE head_chunks FINAL")

    q_all = "SELECT count() FROM head_chunks WHERE namespace='ns' AND hasAllTokens(body, ['alpha','beta'])"
    with_index = int(s.one(q_all)); without = int(s.one(q_all, use_skip_indexes=0))
    scan = int(s.one("SELECT count() FROM head_chunks WHERE namespace='ns' AND hasToken(lower(body),'alpha') AND hasToken(lower(body),'beta')", use_skip_indexes=0))
    r.check("B/C: chunks with both words: through the index, with skip indexes off, by a scan with hasToken", [81, 81, 81], [with_index, without, scan])
    plan = s.q("EXPLAIN indexes=1 " + q_all)
    r.note("B: plan lines that name the text index", [l.strip() for l in plan.splitlines() if "body_text" in l or "Granules" in l or "text" in l.lower()][:8])
    r.check("D: 'run' finds the chunks that hold 'running' (PostgreSQL english stemming would)", 0, int(s.one("SELECT count() FROM head_chunks WHERE hasAllTokens(body, ['run'])")))
    r.check("D: 'connections' finds 'Connections' (case folded by the preprocessor)", 58, int(s.one("SELECT count() FROM head_chunks WHERE hasAllTokens(body, ['connections'])")))
    try:
        stems = s.rows("SELECT stem('running','en'), stem('connections','en'), tokens('The Quick-Brown fox')")
    except chlab.HttpError as e:
        stems = e.body[:200]
    r.note("D: stem('running','en'), stem('connections','en'), tokens('The Quick-Brown fox')", stems)
    r.note("D: tier of the setting that gates stem()", s.rows("SELECT name, value, tier FROM system.settings WHERE name='allow_experimental_nlp_functions'"))
    r.check("E: phrase 'quick brown fox'", 1, int(s.one("SELECT count() FROM head_chunks WHERE hasPhrase(body, 'quick brown fox')")))
    r.check("E: phrase in another order 'brown quick fox'", 0, int(s.one("SELECT count() FROM head_chunks WHERE hasPhrase(body, 'brown quick fox')")))
    r.check("E: OR and negation: alpha or beta, not quick", 80, int(s.one("SELECT count() FROM head_chunks WHERE hasAnyTokens(body, ['alpha','beta']) AND NOT hasAllTokens(body, ['quick'])")))
    r.note("F: functions whose name suggests a relevance score", s.rows("SELECT name FROM system.functions WHERE match(name, '(?i)bm25|rank_cd|tfidf|relevan|score')"))

    def timed(sql, **settings):
        best = 1e9
        for _ in range(5):
            t0 = time.perf_counter(); s.q(sql, **settings); best = min(best, (time.perf_counter() - t0) * 1000)
        return round(best, 1)
    r.note("G: 'all words' count, ms best of 5: with the index / with skip indexes off", (timed(q_all), timed(q_all, use_skip_indexes=0)))

    page = """WITH scope AS (SELECT id, version, head_generation FROM sources FINAL WHERE namespace='ns' AND eligible AND NOT archived
                 AND id IN (SELECT source_id FROM audience WHERE namespace='ns' AND principal IN ('reader'))),
               scored AS (SELECT source_id, chunk_id, body, length(arrayFilter(t -> t IN ('alpha','beta'), tokens(lower(body)))) AS score
                 FROM head_chunks WHERE namespace='ns' AND hasAllTokens(body, ['alpha','beta']) AND (source_id, generation) IN (SELECT id, head_generation FROM scope)),
               best AS (SELECT source_id, argMax(chunk_id, (score, chunk_id)) AS best_chunk, max(score) AS best_score FROM scored GROUP BY source_id)
               SELECT (SELECT count() FROM best) AS total, source_id, best_chunk, best_score FROM best ORDER BY best_score DESC, base64URLEncode(source_id) LIMIT 5 OFFSET 0"""
    rows = s.rows(page)
    r.check("H: total of the authorised lexical page (the reader may see 41 of the 81 matching sources)", 41, int(rows[0][0]) if rows else None)
    r.note("H: first hits [total, source, chunk, score]", rows[:3])
    r.note("H: ms best of 5", timed(page))
    plan = s.q("EXPLAIN indexes=1 " + page)
    r.note("H: indexes the plan names", sorted({l.strip() for l in plan.splitlines() if l.strip().startswith(("Name:", "PrimaryKey", "Skip"))})[:6])
    # H2: the same page with the scope evaluated only for the sources the text matched (the matching set first).
    match = "SELECT source_id FROM head_chunks WHERE namespace='ns' AND hasAllTokens(body, ['alpha','beta'])"
    page2 = page.replace("AND NOT archived", f"AND NOT archived AND id IN ({match})").replace("principal IN ('reader')", f"principal IN ('reader') AND source_id IN ({match})")
    rows2 = s.rows(page2)
    r.check("H2: the same page with the scope restricted to the matched sources gives the same rows", rows, rows2)
    r.note("H2: ms best of 5", timed(page2))
r.done()

#!/usr/bin/env python3
"""Question: do the semantic and the lexical query of the retrieval library, written against the tables of the design's
section 5.1 (scope from versioned `control` rows at a snapshot, staged rows reached through the stages those rows
name), return exactly what the model says, and do staged rows that no committed row names stay out?

The statements of section 5.1 are read from the design document and run as written. SOURCES sources with two chunks
and two vectors each are committed in slot 1; later slots change an audience, publish other stages and delete
sources. Rows of units that never committed are staged too: vectors equal to the query vector and chunks with the
query's words, under stages no row names. Steps: (A) the semantic query at two snapshots against the answer computed
here from the model; (B) the lexical query likewise; (C) what the semantic query reads; (D) `accept`, a refused
`accept` whose remaining ordinals are not one run, the repeated `accept`, `accepted` and `publish` of one job, as the
design's 5.6 states them.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/15_model_queries.py
"""
import base64, json, math, os, random, re, statistics, time
import chlab

SOURCES, DIM = 3000, 64
r = chlab.Report("15 the retrieval queries on the model of section 5.1")
rnd = random.Random(15)
vec = lambda: [rnd.gauss(0, 1) for _ in range(DIM)]
def distance(a, b):
    return 1 - sum(x * y for x, y in zip(a, b)) / math.sqrt(sum(x * x for x in a) * sum(y * y for y in b))
b64 = lambda text: base64.urlsafe_b64encode(text.encode()).rstrip(b"=").decode()
QUERY = vec()
LITERAL = "[" + ",".join("%.9g" % x for x in QUERY) + "]"

with chlab.server("queries") as s:
    r.note("server", s.version())
    doc = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "20261130-1730-clickhouse-storage-design.md")).read()
    ddl = re.search(r"### 5\.1 Tables.*?```sql\n(.*?)```", doc, re.S).group(1)
    ddl = "\n".join(l.split("--")[0] for l in ddl.splitlines()).replace("<db>", "default")
    for statement in [x.strip() for x in ddl.split(";") if x.strip()]:
        s.q(statement)
    r.check("tables the design's statements created", ["control", "head_chunks", "incarnation", "vectors_64"], [x[0] for x in s.rows("SELECT name FROM system.tables WHERE database='default' ORDER BY name")])
    s.q("INSERT INTO incarnation VALUES ('w', 1)")

    def staged(table, rows):
        s.q(f"INSERT INTO {table} FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in rows), async_insert=0)
    def commit(seq, rows):
        head = dict(commit_id=f"c{seq}", prev=seq - 1, void=0, writer="w", issued_at=s.one("SELECT toString(now64(3))"), valid_until="2299-12-31 00:00:00.000")
        block = [dict(seq=seq, kind="commit", key=f"{seq:020d}", **head)] + [dict(seq=seq, **x, **head) for x in rows]
        s.q("INSERT INTO control FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in block), async_insert=0, max_threads=1, max_insert_threads=1, insert_deduplication_token=f"slot-{seq}")
    def source_row(i, m):
        return dict(kind="source", key=f"s{i:05d}", deleted=m["deleted"], n1=1, a1=m["audience"], s1=m["head"], a2=m["published"], body="{}")

    # The model: per snapshot, per source: audience, head stage, published stages, deleted. Staged: stage -> rows.
    vectors, chunks, model = {}, {}, {1: {}}
    for i in range(SOURCES):
        vectors[f"v1-{i}"] = [vec(), vec()]
        chunks[f"h1-{i}"] = ["alpha beta gamma" if i % 7 == 0 else "gamma delta", "epsilon"]
        model[1][i] = dict(audience=["reader"] if i % 3 else ["other"], head=f"h1-{i}", published=[f"v1-{i}"], deleted=0)
    garbage_v = {f"refused-{i}": [QUERY] for i in range(0, SOURCES, 10)}          # an accept that never committed: distance 0
    garbage_c = {f"refused-h-{i}": ["alpha beta"] for i in range(1, SOURCES, 10)}  # a put that never committed
    staged("vectors_64", [dict(namespace="ns", source=f"s{int(st.split('-')[-1]):05d}", stage=st, ordinal=o, embedding=v) for st, rows in list(vectors.items()) + list(garbage_v.items()) for o, v in enumerate(rows)])
    staged("head_chunks", [dict(namespace="ns", source=f"s{int(st.split('-')[-1]):05d}", stage=st, ordinal=o, chunk_id=f"c{o}", body=b) for st, rows in list(chunks.items()) + list(garbage_c.items()) for o, b in enumerate(rows)])
    commit(1, [source_row(i, m) for i, m in model[1].items()])
    model[2] = {i: dict(m) for i, m in model[1].items()}
    for i in range(1, 100): model[2][i]["audience"] = ["other"]                    # slot 2: these lose the reader
    commit(2, [source_row(i, model[2][i]) for i in range(1, 100)])
    model[3] = {i: dict(m) for i, m in model[2].items()}
    for i in range(100, 200):                                                       # slot 3: another head and another publication
        vectors[f"v2-{i}"] = [vec()]; chunks[f"h2-{i}"] = ["zeta"]
        model[3][i].update(head=f"h2-{i}", published=[f"v2-{i}"])
    staged("vectors_64", [dict(namespace="ns", source=f"s{i:05d}", stage=f"v2-{i}", ordinal=0, embedding=vectors[f"v2-{i}"][0]) for i in range(100, 200)])
    staged("head_chunks", [dict(namespace="ns", source=f"s{i:05d}", stage=f"h2-{i}", ordinal=0, chunk_id="c0", body="zeta") for i in range(100, 200)])
    commit(3, [source_row(i, model[3][i]) for i in range(100, 200)])
    model[4] = {i: dict(m) for i, m in model[3].items()}
    for i in range(200, 250): model[4][i]["deleted"] = 1                            # slot 4: deleted
    commit(4, [source_row(i, model[4][i]) for i in range(200, 250)])

    SCOPE = """SELECT key AS source, argMax(s1, seq) AS head, argMax(a2, seq) AS stages FROM control
               WHERE kind = 'source' AND seq <= {h} GROUP BY key
               HAVING NOT argMax(deleted, seq) AND bitAnd(argMax(n1, seq), 1) = 1 AND hasAny(argMax(a1, seq), ['reader'])"""
    SEMANTIC = "WITH scope AS (" + SCOPE + f""")
        SELECT source, min(distance) AS nearest FROM (
          SELECT source, cosineDistance(embedding, {LITERAL}) AS distance FROM vectors_64
          WHERE namespace = 'ns' AND (source, stage) IN (SELECT source, arrayJoin(stages) FROM scope))
        GROUP BY source ORDER BY nearest, base64URLEncode(source) LIMIT 10"""
    LEXICAL = "WITH scope AS (" + SCOPE + """)
        SELECT source FROM head_chunks WHERE namespace = 'ns' AND hasAllTokens(body, ['alpha', 'beta'])
          AND (source, stage) IN (SELECT source, head FROM scope)
        GROUP BY source ORDER BY base64URLEncode(source)"""
    def visible(h):
        return {i: m for i, m in model[h].items() if not m["deleted"] and "reader" in m["audience"]}
    for h in (1, 4):
        truth = sorted(((min(distance(QUERY, v) for st in m["published"] for v in vectors[st]), b64(f"s{i:05d}"), f"s{i:05d}") for i, m in visible(h).items()))[:10]
        got = s.rows(SEMANTIC.format(h=h))
        r.check(f"A: semantic query at snapshot {h}: the 10 nearest sources in scope, in order", [t[2] for t in truth], [g[0] for g in got])
        r.check(f"A: snapshot {h}: its distances agree with the model to 1e-5 (single precision)", True, all(abs(t[0] - float(g[1])) < 1e-5 for t, g in zip(truth, got)))
        r.check(f"A: snapshot {h}: no distance is 0 (the vectors of the units that never committed are equal to the query)", True, all(float(g[1]) > 1e-3 for g in got))
        words = sorted((b64(f"s{i:05d}"), f"s{i:05d}") for i, m in visible(h).items() if any("alpha" in b.split() and "beta" in b.split() for b in chunks[m["head"]]))
        found = [x[0] for x in s.rows(LEXICAL.format(h=h))]
        r.check(f"B: lexical query at snapshot {h}: the sources in scope whose head holds both words, in order ({len(words)} of them)", [w[1] for w in words], found)
    r.check("B: chunks with both words under stages that no row names exist in the table", len(garbage_c), int(s.one("SELECT count() FROM head_chunks WHERE stage LIKE 'refused-h-%' AND hasAllTokens(body, ['alpha','beta'])")))
    plan = s.q("EXPLAIN indexes=1 " + SEMANTIC.format(h=4))
    r.note("C: plan lines of the semantic query about the vectors table's primary key", [l.strip() for l in plan.splitlines() if "Granules:" in l or "Keys:" in l or "Condition:" in l][:6])
    def ms(sql):
        out = []
        for _ in range(7):
            t0 = time.perf_counter(); s.q(sql); out.append((time.perf_counter() - t0) * 1000)
        return round(statistics.median(out), 1)
    r.note(f"C: ms median of the semantic and of the lexical query ({SOURCES} sources, {len(visible(4))} in scope)", (ms(SEMANTIC.format(h=4)), ms(LEXICAL.format(h=4))))

    # D. One job of 4 chunks. accept(1..1) commits under stage A. accept(0..3) finds ordinal 1 accepted with the same
    #    digest and stages the others, 0, 2 and 3 (not one run), under stage R; its commit is refused. The worker
    #    calls accept(0..3) again: a new unit, stage B, committed. An accepted row names its stage and its ordinals.
    job, good = "job-x", [vec() for _ in range(4)]
    def accept(stage, ordinals, vs, slot):
        staged("vectors_64", [dict(namespace="ns", source="x", stage=stage, ordinal=o, digest=f"d{o}", embedding=v) for o, v in zip(ordinals, vs)])
        if slot: commit(slot, [dict(kind="accepted", key=f"{job}/{stage}", deleted=0, s1=stage, a2=[str(o) for o in ordinals], a1=[f"d{o}" for o in ordinals], body="{}")])
    accept("stage-A", [1], [good[1]], 5)
    accept("stage-R", [0, 2, 3], [QUERY, QUERY, QUERY], None)          # refused: its commit never lands
    ACCEPTED = """SELECT ordinal, embedding FROM vectors_64 WHERE namespace = 'ns' AND source = 'x' AND (stage, ordinal) IN (
                    SELECT stage, toUInt32(o) FROM (SELECT argMax(s1, seq) AS stage, argMax(a2, seq) AS ordinals FROM control
                      WHERE kind = 'accepted' AND startsWith(key, '%s/') AND seq <= {h} GROUP BY key HAVING NOT argMax(deleted, seq)) ARRAY JOIN ordinals AS o)
                  ORDER BY ordinal""" % job
    r.check("D: accepted(0..3) after one accept committed and one was refused: only the committed ordinal", [1], [x[0] for x in s.rows(ACCEPTED.format(h=5))])
    accept("stage-B", [0, 2, 3], [good[0], good[2], good[3]], 6)
    got = s.rows(ACCEPTED.format(h=6))
    r.check("D: accepted(0..3) after the accept was repeated: four vectors, each the one a committed accept wrote", True, [x[0] for x in got] == [0, 1, 2, 3] and all(max(abs(a - b) for a, b in zip(x[1], g)) < 1e-6 for x, g in zip(got, good)))
    commit(7, [dict(kind="source", key="x", deleted=0, n1=1, a1=["reader"], s1="", a2=["stage-A", "stage-B"], body="{}")])   # publish: names the stages of the committed accepts
    got = [g for g in s.rows(SEMANTIC.format(h=7).replace("LIMIT 10", "LIMIT 100000")) if g[0] == "x"]
    r.check("D: the published source's distance is that of its nearest committed vector, not 0 (the refused accept's rows are equal to the query)", round(min(distance(QUERY, v) for v in good), 4), round(float(got[0][1]), 4))
    r.check("D: rows of the refused accept are in the table", 3, int(s.one("SELECT count() FROM vectors_64 WHERE stage = 'stage-R'")))
r.done()

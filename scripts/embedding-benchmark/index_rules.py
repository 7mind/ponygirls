"""The pure parts of the index benchmark (unit B2): the statements asked of PostgreSQL, the order of the arms in a
round, how the server's answers are read, and the measures. Nothing here reads a file, a clock or a server.

Production's form is Chronicle's semantic statement (chronicle/server Search.scala, the `ann` leg and
CandidateSql.rerankCtes) under CandidateSql.configureStatements, over the index PostgresLifecycle creates; what of
it a table of vectors cannot carry is named in docs/drafts/20261205-0030-embedding-models/benchmark-index-prefix.md.
"""

import json

import benchmark_eval

STORED_WIDTH = 768
ARMS = {"ann768": 768, "ann256": 256, "ann128": 128}
BASELINE = "ann768"
# A round runs the baseline in two slots: the ratio of the two is the control of the host's noise.
SLOTS = (("ann768", "a"), ("ann256", "a"), ("ann128", "a"), ("ann768", "b"))
# shared/retrieval-core CandidatePolicy: candidatesPerLeg, efSearch, maxScanTuples, scanMemoryMultiplier.
WINDOW = 1000
SETTINGS = ("SET hnsw.iterative_scan = strict_order", "SET hnsw.ef_search = 200", "SET hnsw.max_scan_tuples = 200000",
            "SET hnsw.scan_mem_multiplier = 4")
TOP = benchmark_eval.TOP


def indexed_expression(width):
    """The expression an arm's index is built over and asked by: production's
    `l2_normalize(embedding)::halfvec(768)` (PostgresLifecycle), and for a prefix the same over the leading
    components of the stored vector."""
    column = "embedding" if width == STORED_WIDTH else "subvector(embedding,1,%d)" % width
    return "l2_normalize(%s)::halfvec(%d)" % (column, width)


def query_expression(width, operand):
    """The other side of the distance: production's `l2_normalize(?::vector)::halfvec(768)` (CandidateSql.annDistance),
    and for a prefix the same prefix of the query's vector. `operand` is SQL that yields the query's vector."""
    value = operand if width == STORED_WIDTH else "subvector(%s,1,%d)" % (operand, width)
    return "l2_normalize(%s)::halfvec(%d)" % (value, width)


def index_statement(arm):
    return "CREATE INDEX pieces_%s ON pieces USING hnsw ((%s) halfvec_cosine_ops)" % (arm, indexed_expression(ARMS[arm]))


def statement(arm, operand, window):
    """One query through one arm: the `window` nearest pieces by the arm's index expression (the candidate
    statement, materialised as in production), ranked again by the stored vector's cosine distance; the answer is
    one row: the number of candidates, the ids of the ten nearest pieces, and the ten nearest sessions, a session at
    its best piece. Equal distances are ordered by session and id."""
    return ("WITH ann AS MATERIALIZED (SELECT id, session, embedding FROM pieces ORDER BY %s <=> %s LIMIT %d), "
            "ranked AS MATERIALIZED (SELECT id, session, embedding <=> %s AS distance FROM ann) "
            "SELECT (SELECT count(*) FROM ranked), "
            "(SELECT array_agg(id ORDER BY distance, session, id) FROM (SELECT * FROM ranked ORDER BY distance, session, id LIMIT %d) nearest), "
            "(SELECT array_agg(session ORDER BY distance, session) FROM (SELECT * FROM (SELECT DISTINCT ON (session) session, distance FROM ranked "
            "ORDER BY session, distance, id) best ORDER BY distance, session LIMIT %d) sessions)"
            % (indexed_expression(ARMS[arm]), query_expression(ARMS[arm], operand), window, operand, TOP, TOP))


def reference_statement(operand):
    """The exact ten nearest pieces of a query by the stored vector, in PostgreSQL's own arithmetic, among the
    pieces a table `reference(qid, id)` lists for it (a superset of them computed outside the server); the psql
    variable `qid` names the query."""
    return ("SELECT array_agg(id ORDER BY distance, session, id) FROM (SELECT p.id, p.session, p.embedding <=> %s AS distance "
            "FROM reference r JOIN pieces p ON p.id = r.id WHERE r.qid = :qid ORDER BY distance, session, id LIMIT %d) nearest" % (operand, TOP))


def slot_order(round_number):
    """The order of the slots in a round: rotated by one place a round, so that every slot runs in every position."""
    shift = round_number % len(SLOTS)
    return list(SLOTS[shift:] + SLOTS[:shift])


def parse_array(text):
    """A PostgreSQL array of integers as psql prints it ("{1,2,3}"); an empty field (NULL: no row) is no element."""
    inner = text.strip()
    if inner == "":
        return []
    if not (inner.startswith("{") and inner.endswith("}")):
        raise ValueError("not an array: %r" % inner[:40])
    return [int(item) for item in inner[1:-1].split(",") if item]


def plan_figures(document):
    """What one `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` says: the execution time in milliseconds, and the shared
    buffers hit and read by the whole statement and by its candidate statement (the plan node that computes the CTE
    `ann`, with everything below it)."""
    top = json.loads(document)[0]
    candidate = _find(top["Plan"], lambda node: node.get("Subplan Name") == "CTE ann")
    if candidate is None:
        raise ValueError("the plan has no node for the CTE ann")
    return {"ms": top["Execution Time"], "hit": top["Plan"]["Shared Hit Blocks"], "read": top["Plan"]["Shared Read Blocks"],
            "candidate_hit": candidate["Shared Hit Blocks"], "candidate_read": candidate["Shared Read Blocks"],
            "index_scan": _find(top["Plan"], lambda node: node.get("Node Type") == "Index Scan") is not None}


def _find(node, wanted):
    if wanted(node):
        return node
    for child in node.get("Plans", []):
        found = _find(child, wanted)
        if found is not None:
            return found
    return None


def agreement(exact, answered):
    """The share of the exact nearest pieces that an arm's answer holds."""
    if not exact:
        raise ValueError("no exact answer")
    return len(set(exact) & set(answered)) / len(exact)


def median(values):
    ordered = sorted(values)
    middle = len(ordered) // 2
    return ordered[middle] if len(ordered) % 2 else (ordered[middle - 1] + ordered[middle]) / 2


def percentile(values, percent):
    """The nearest-rank percentile."""
    ordered = sorted(values)
    return ordered[max(0, (len(ordered) * percent + 99) // 100 - 1)]


def timing_summary(rounds):
    """The timing of the arms from the rounds after the warm-up. `rounds`: [{slot name: [ms of each query, in the
    queries' order]}], a slot name being "arm/slot". Per slot: the median and the 95th percentile over queries of
    the query's median time over the rounds; and per round the ratio of the slot's total time to the total of the
    baseline's first slot, as its median, lowest and highest over the rounds. The baseline's second slot is the
    control: its ratio is 1 but for the host's noise."""
    reference = "%s/a" % BASELINE
    out = {}
    for slot in rounds[0]:
        per_query = [median([one[slot][query] for one in rounds]) for query in range(len(rounds[0][slot]))]
        ratios = [sum(one[slot]) / sum(one[reference]) for one in rounds]
        out[slot] = {"median_ms": median(per_query), "p95_ms": percentile(per_query, 95), "ratio_median": median(ratios), "ratio_low": min(ratios),
                     "ratio_high": max(ratios), "ratios": ratios}
    return out


def rule(agreement_comparisons, recall_comparisons):
    """What the rule yields: the smallest prefix whose agreement@10 and whose recall@10 on slice S are each within
    the bounds of benchmark_eval.within_bounds of the baseline's. Comparisons are paired_bootstrap results by arm."""
    verdicts = {arm: {"agreement": benchmark_eval.within_bounds(agreement_comparisons[arm]), "recall": benchmark_eval.within_bounds(recall_comparisons[arm])}
                for arm in ("ann128", "ann256")}
    holding = [arm for arm in ("ann128", "ann256") if all(verdicts[arm].values())]
    return {"yields": holding[0] if holding else None, "verdicts": verdicts}

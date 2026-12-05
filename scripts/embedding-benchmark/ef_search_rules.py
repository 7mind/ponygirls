"""The pure parts of the benchmark of `hnsw.ef_search` (unit AO5): the settings compared, the slots of a round and
their order, the statements of a scoped query, and the measures. Nothing here reads a file, a clock or a server.

The unscoped statement is the index benchmark's (index_rules.statement over the arm ann768: production's candidate
statement and second ranking); only the session's `hnsw.ef_search` differs between slots. What is measured, what
stops the unit and what "a difference" means are in docs/drafts/20261205-0030-embedding-models/ef-search-1000.md.
"""

import index_rules

ARM = index_rules.BASELINE
INDEX = "pieces_%s" % ARM
# Production's value when the benchmark ran, the alternative, and the value of the change (pgvector's largest).
PRODUCTION = 200
SETTINGS = (PRODUCTION, 400, 1000)
# A round asks production's setting in two slots: the ratio of the two is what the method calls a difference when
# there is none.
BASE = "%d/a" % PRODUCTION
CONTROL = "%d/b" % PRODUCTION
SLOTS = tuple("%d/a" % setting for setting in SETTINGS) + (CONTROL,)
# What the answers of a setting are filed under, in the index benchmark's line format.
ANSWER_SLOTS = ("%s/a" % ARM, "%s/b" % ARM)
# The share of all pieces a scope holds: the upper ends of the bands the scoped results are given by.
SHARE_BANDS = ((0.01, "up to 1 %"), (0.10, "1 to 10 %"), (1.0, "above 10 %"))
_EF_SEARCH = "SET hnsw.ef_search = "


def slot_setting(slot):
    return int(slot.split("/")[0])


def slot_order(round_number):
    """The order of the slots in a round: rotated by one place a round, so that every slot runs in every position."""
    shift = round_number % len(SLOTS)
    return list(SLOTS[shift:] + SLOTS[:shift])


def settings(ef_search):
    """Production's session settings of a candidate statement with `hnsw.ef_search` set to `ef_search`."""
    named = [setting for setting in index_rules.SETTINGS if setting.startswith(_EF_SEARCH)]
    if len(named) != 1:
        raise ValueError("the index benchmark's settings name hnsw.ef_search %d times" % len(named))
    return tuple("%s%d" % (_EF_SEARCH, ef_search) if setting.startswith(_EF_SEARCH) else setting for setting in index_rules.SETTINGS)


def _replaced(text, old, new):
    if text.count(old) != 1:
        raise ValueError("the statement holds %r %d times" % (old, text.count(old)))
    return text.replace(old, new)


def scoped_statement(operand, window, project):
    """The unscoped statement confined to the pieces of the sessions of one project: the scope stands inside the
    candidate statement as a correlated sub-select behind OFFSET 0, as production's authorization and filters do
    (chronicle/server Search.scala, `authorized`), so that the index scan meets it at every row before the limit.
    `project` is SQL that yields the project's number in the table sessions(place, project)."""
    scope = "(SELECT true FROM sessions s WHERE s.place = pieces.session AND s.project = %s OFFSET 0)" % project
    return _replaced(index_rules.statement(ARM, operand, window), "FROM pieces ORDER BY", "FROM pieces WHERE %s ORDER BY" % scope)


def scoped_exact_statement(operand, window, project):
    """The exact counterpart of scoped_statement, in the form of production's exact pass (Search.scala,
    LegPass.Exact): the scope's pieces from the side of their sessions, the `window` nearest by the stored vector,
    then the same second ranking and answer."""
    whole = index_rules.statement(ARM, operand, window)
    cut = "), ranked AS MATERIALIZED"
    if whole.count(cut) != 1:
        raise ValueError("the statement holds %r %d times" % (cut, whole.count(cut)))
    return ("WITH ann AS MATERIALIZED (SELECT p.id, p.session, p.embedding FROM sessions s JOIN pieces p ON p.session = s.place "
            "WHERE s.project = %s ORDER BY p.embedding <=> %s, p.session, p.id LIMIT %d" % (project, operand, window)) + whole[whole.index(cut):]


def uses_index(plan, name):
    """Whether a plan (the document of EXPLAIN (FORMAT JSON)) holds an index scan of the index `name`."""
    def found(node):
        return (node.get("Node Type") == "Index Scan" and node.get("Index Name") == name) or any(found(child) for child in node.get("Plans", []))
    return found(plan[0]["Plan"])


def session_agreement(exact, answered):
    """The share of the exact answer's sessions that an answer holds; None when the exact answer has none."""
    if not exact:
        return None
    return len(set(exact) & set(answered)) / len(exact)


def short(candidates, window, visible):
    """Production's definition of a short leg (chronicle/server SemanticLeg.complete): fewer rows than the smaller
    of the window and the visible set."""
    return candidates < min(window, visible)


def share_band(share):
    for upper, name in SHARE_BANDS:
        if share <= upper:
            return name
    raise ValueError("a share above 1: %r" % share)


def round_figures(milliseconds):
    """Of one slot in one round: the median and the 95th percentile (nearest rank) over the queries, and the total."""
    return {"median_ms": index_rules.median(milliseconds), "p95_ms": index_rules.percentile(milliseconds, 95), "total_ms": sum(milliseconds)}


def spread(values):
    return {"median": index_rules.median(values), "low": min(values), "high": max(values), "values": list(values)}


def timing(rounds):
    """The timing of the slots from the timed rounds. `rounds`: [{slot: [ms of each query, in the queries' order]}].
    Per slot: each round's median, 95th percentile and total as ratios to the same figure of the base slot in the
    same round, each with its median, lowest and highest over the rounds; the absolute medians and 95th percentiles
    of the rounds; and the median and 95th percentile over queries of the query's median over the rounds."""
    per_round = [{slot: round_figures(values) for slot, values in one.items()} for one in rounds]
    out = {}
    for slot in rounds[0]:
        per_query = [index_rules.median([one[slot][query] for one in rounds]) for query in range(len(rounds[0][slot]))]
        out[slot] = {"ratio_of_medians": spread([one[slot]["median_ms"] / one[BASE]["median_ms"] for one in per_round]),
                     "ratio_of_p95": spread([one[slot]["p95_ms"] / one[BASE]["p95_ms"] for one in per_round]),
                     "ratio_of_totals": spread([one[slot]["total_ms"] / one[BASE]["total_ms"] for one in per_round]),
                     "median_ms": spread([one[slot]["median_ms"] for one in per_round]), "p95_ms": spread([one[slot]["p95_ms"] for one in per_round]),
                     "median_ms_of_query_medians": index_rules.median(per_query), "p95_ms_of_query_medians": index_rules.percentile(per_query, 95)}
    return out


def outside(ratio, control):
    """Whether a ratio's range over the rounds lies wholly outside the control's: only then is it read as a difference."""
    return ratio["low"] > control["high"] or ratio["high"] < control["low"]

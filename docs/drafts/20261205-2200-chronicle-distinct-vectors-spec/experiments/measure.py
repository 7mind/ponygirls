#!/usr/bin/env python3
"""Unit SV0, measurements M2 to M7 of the specification's section 9, over the tables that forms.sql makes.

    measure.py DATABASE OUT m2 [--queries N] [--thin N] [--force-index] [--new-form text4b|text5] [--shares all,half]
                                                                plans, times and windows of both forms' leg
    measure.py DATABASE OUT m2r                                 each form's ten nearest against the exact ten nearest
    measure.py DATABASE OUT m3                                  the text with the most pieces: none, one, all visible
    measure.py DATABASE OUT m4                                  texts of equal unit vectors; texts near one another
    measure.py DATABASE OUT m6                                  sizes of the relations (and of a 256 prefix)
    measure.py DATABASE OUT m7                                  score differences of neighbouring hits, exactly
    measure.py DATABASE OUT m5                                  the write path; changes the tables, so it runs last

Inside `nix develop .#chronicle`, SV0_DIR set, the cluster started. The loaded vectors may be the team's private
data: this script prints and writes counts, sizes, the names of a plan's nodes and times, and nothing else. A
statement names a query by its number and reads its vector by a sub-select, so no vector is in a statement's text,
in a plan or in an error. An EXPLAIN is run without VERBOSE.

The form `text` is keyed by the owner and the text's key (the owner's answer Q475); the sample is of one owner, so
every figure is of one owner's vectors.

Timed sets are mirrored: a round runs today's form and then the form `text`, the next the other way round. A timed
set starts only when the 1-minute load is below 50: the script looks every minute, for at most 90 minutes, and
records a set that could not start as not measured; after one such wait no later set waits. Each set records the clock and the first three figures of
/proc/loadavg before and after it. Nothing is run twice for a better figure: what a set gave is what OUT holds.
"""
import argparse
import datetime
import json
import os
import statistics
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
# CandidateSql.configureStatements with CandidatePolicy's values (shared/retrieval-core Retrieval.scala:99-101).
SETTINGS = ("SET hnsw.iterative_scan = strict_order", "SET hnsw.ef_search = 1000", "SET hnsw.max_scan_tuples = 200000",
            "SET hnsw.scan_mem_multiplier = 4")
WINDOW = 1000
FORMS = ("today", "text")
ALL_FORMS = ("today", "text", "text4b", "text5")
SHARES = ("all", "half", "fiftieth")
LOAD_LIMIT = 50.0
LOAD_LOOKS = 90
GAVE_UP = None  # a file of OUT: once a set could not start in LOAD_LOOKS minutes, no later set waits (main sets the path)
LOAD_LOOK_SECONDS = 60
OWNER = "00000000-0000-4000-8000-000000000001"
LOCK = "text-vectors:sample:" + OWNER


def clock():
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def load():
    with open("/proc/loadavg") as handle:
        return [float(value) for value in handle.read().split()[:3]]


def admitted():
    """Waits for a 1-minute load below the limit: a look a minute, at most LOAD_LOOKS. False: the set is not measured,
    and after one such wait ran out no later set waits (the coordinator's rule: if nothing can start for ninety
    minutes, stop waiting)."""
    if GAVE_UP and os.path.exists(GAVE_UP):
        return False
    for look in range(LOAD_LOOKS + 1):
        if load()[0] < LOAD_LIMIT:
            return True
        if look < LOAD_LOOKS:
            time.sleep(LOAD_LOOK_SECONDS)
    if GAVE_UP:
        with open(GAVE_UP, "w") as handle:
            handle.write("%s: the 1-minute load stayed at %s or above for %d minutes\n" % (clock(), LOAD_LIMIT, LOAD_LOOKS))
    return False


def psql(database, script):
    done = subprocess.run([os.path.join(HERE, "cluster.sh"), "psql", "-d", database, "-At", "-v", "ON_ERROR_STOP=1", "-f", "-"],
                          input=script, text=True, capture_output=True)
    if done.returncode != 0:
        sys.exit("psql failed: " + done.stderr[-1500:])
    return done.stdout


def marked(output):
    """The output of a script that echoes `@@ tag` before each statement, as {tag: text}."""
    blocks, tag, lines = {}, None, []
    for line in output.split("\n"):
        if line.startswith("@@ "):
            if tag is not None:
                blocks[tag] = "\n".join(lines)
            tag, lines = line[3:], []
        elif tag is not None:
            lines.append(line)
    if tag is not None:
        blocks[tag] = "\n".join(lines)
    return blocks


def predicate(share):
    # Stands for the reader's authorization: a probe by key for each piece, kept a filter of its row by OFFSET 0.
    # `share` is a share's name, or a parameter's place ($2) for the generic plan.
    return "(SELECT true FROM seen s WHERE s.share = %s AND s.session = ch.session OFFSET 0)" % (share if share.startswith("$") else "'%s'" % share)


def statement(form, operand, share):
    """The leg of one form with its second ranking (Search.scala:424 and CandidateSql.scala:28 for today's; the
    specification's SV.R10 and SV.R15 for the form `text`); one row: the window's pieces, the ten nearest ids."""
    if form == "today":
        ann = ("SELECT ch.id, ch.session, ch.embedding FROM pieces ch WHERE vector_dims(ch.embedding)=768 AND %s "
               "ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize(%s)::halfvec(768) LIMIT %d" % (predicate(share), operand, WINDOW))
        distance = "embedding <=> %s" % operand
    elif form == "text":
        ann = ("SELECT ch.id, ch.session, v.embedding FROM tv v CROSS JOIN LATERAL (SELECT ch.* FROM tp r JOIN chunks ch ON ch.id = r.chunk "
               "WHERE r.owner = v.owner AND r.text_key = v.text_key AND %s ORDER BY ch.session, ch.ordinal, ch.id OFFSET 0) ch "
               "ORDER BY v.embedding <=> (%s)::halfvec(768) LIMIT %d" % (predicate(share), operand, WINDOW))
        distance = "embedding <=> (%s)::halfvec(768)" % operand
    elif form == "text5":
        # An option, not specified: the reference carries its piece's session (table tp5, forms-option.sql), so the
        # predicate is decided from the references' index and the search row is read for the pieces that pass.
        ann = ("SELECT ch.id, ch.session, v.embedding FROM tv v CROSS JOIN LATERAL (SELECT ch.* FROM tp5 r JOIN chunks ch ON ch.id = r.chunk "
               "WHERE r.owner = v.owner AND r.text_key = v.text_key AND %s ORDER BY ch.session, ch.ordinal, ch.id OFFSET 0) ch "
               "ORDER BY v.embedding <=> (%s)::halfvec(768) LIMIT %d" % (predicate(share).replace("s.session = ch.session", "s.session = r.session"), operand, WINDOW))
        distance = "embedding <=> (%s)::halfvec(768)" % operand
    else:
        # The outline's 4b, the fallback of ruling 5: the texts that have a visible piece under a limit of texts, then
        # their visible pieces under the limit of pieces.
        ann = ("SELECT ch.id, ch.session, t.embedding FROM (SELECT v.owner, v.text_key, v.embedding, v.embedding <=> (%s)::halfvec(768) AS d FROM tv v "
               "WHERE EXISTS (SELECT 1 FROM tp r JOIN chunks ch ON ch.id = r.chunk WHERE r.owner = v.owner AND r.text_key = v.text_key AND %s) "
               "ORDER BY v.embedding <=> (%s)::halfvec(768) LIMIT %d) t JOIN tp r ON r.owner = t.owner AND r.text_key = t.text_key JOIN chunks ch ON ch.id = r.chunk WHERE %s "
               "ORDER BY t.d, ch.session, ch.ordinal, ch.id LIMIT %d" % (operand, predicate(share), operand, WINDOW, predicate(share), WINDOW))
        distance = "embedding <=> (%s)::halfvec(768)" % operand
    return ("WITH ann AS MATERIALIZED (%s), ranked AS MATERIALIZED (SELECT id, session, %s AS distance FROM ann) "
            "SELECT (SELECT count(*) FROM ranked), (SELECT array_agg(id ORDER BY distance, session, id) FROM "
            "(SELECT * FROM ranked ORDER BY distance, session, id LIMIT 10) nearest)" % (ann, distance))


def shape(plan, root=True):
    """The names of a plan's nodes as a tree: a node, then its children in brackets; a sub-plan is marked."""
    name = plan["Node Type"] + (" using " + plan["Index Name"] if "Index Name" in plan else "") + (" on " + plan["Relation Name"] if "Relation Name" in plan else "")
    if not root and plan.get("Parent Relationship") in ("InitPlan", "SubPlan"):
        name = plan["Parent Relationship"] + ": " + name
    children = [shape(child, False) for child in plan.get("Plans", [])]
    return name + ("(" + ", ".join(children) + ")" if children else "")


def ordered(plan, form):
    """Whether a candidate statement reads its index in the order of distance under its limit, sorting no table:
    today's is a Limit over the scan of the pieces' index; the form `text` a Limit over a Nested Loop whose outer side
    is the scan of the texts' index; the fallback has that scan, with its join, under its inner Limit."""
    def outer(node):
        main = [child for child in node.get("Plans", []) if child.get("Parent Relationship") == "Outer"]
        return main[0] if len(main) == 1 else {"Node Type": "none"}

    def scan(node, index):
        return node["Node Type"] == "Index Scan" and node.get("Index Name") == index

    if plan["Node Type"] != "Limit":
        return False
    if form == "today":
        return scan(outer(plan), "pieces_hnsw")
    if form in ("text", "text5"):
        return outer(plan)["Node Type"] == "Nested Loop" and scan(outer(outer(plan)), "tv_hnsw")
    inner = find(outer(plan), lambda node: node["Node Type"] == "Limit")
    return inner is not None and find(inner, lambda node: scan(node, "tv_hnsw")) is not None and find(inner, lambda node: node["Node Type"] in ("Sort", "Incremental Sort")) is None


def find(plan, wanted):
    if wanted(plan):
        return plan
    for child in plan.get("Plans", []):
        found = find(child, wanted)
        if found is not None:
            return found
    return None


def explained(text, form):
    """Of one EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON): time, the candidate statement's rows, buffers and
    the names of its plan's nodes."""
    top = json.loads(text)[0]
    candidate = find(top["Plan"], lambda node: node.get("Subplan Name") == "CTE ann")
    if candidate is None:
        sys.exit("no candidate statement in a plan")
    return {"ms": top["Execution Time"], "planning_ms": top["Planning Time"], "rows": int(round(candidate["Actual Rows"])),
            "hit": candidate["Shared Hit Blocks"], "read": candidate["Shared Read Blocks"], "plan": shape(candidate), "ordered": ordered(candidate, form)}


def session(extra=()):
    return "".join(setting + ";\n" for setting in SETTINGS + tuple(extra))


def timed_set(database, form, share, operands, extra):
    """One set: every operand's statement through one form in one session, EXPLAIN ANALYZE each."""
    script = [session(extra)]
    for tag, operand in operands:
        script.append("\\echo @@ %s\nEXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON) %s;\n" % (tag, statement(form, operand, share)))
    if not admitted():
        return {"form": form, "share": share, "not_measured": "the 1-minute load stayed at %s or above (a look a minute, at most %d)" % (LOAD_LIMIT, LOAD_LOOKS), "at": clock(), "load": load()}
    before, started = load(), clock()
    blocks = marked(psql(database, "".join(script)))
    figures = {tag: explained(blocks[tag], form) for tag, _ in operands}
    return {"form": form, "share": share, "started": started, "ended": clock(), "load_before": before, "load_after": load(),
            "load_at_or_above_limit_at_its_end": load()[0] >= LOAD_LIMIT, "figures": figures}


def answers(database, form, share, operands, extra):
    script = [session(extra)]
    for tag, operand in operands:
        script.append("\\echo @@ %s\n%s;\n" % (tag, statement(form, operand, share)))
    blocks = marked(psql(database, "".join(script)))
    out = {}
    for tag, _ in operands:
        rows, ten = blocks[tag].strip().split("|")
        out[tag] = (int(rows), ten)
    return out


def summary(one):
    if "not_measured" in one:
        return one
    times = sorted(figure["ms"] for figure in one["figures"].values())
    plans = {}
    for figure in one["figures"].values():
        plans[figure["plan"]] = plans.get(figure["plan"], 0) + 1
    return {key: one[key] for key in ("form", "share", "started", "ended", "load_before", "load_after", "load_at_or_above_limit_at_its_end")} | {
        "statements": len(times), "total_ms": round(sum(times), 1), "median_ms": round(statistics.median(times), 2),
        "p95_ms": round(times[int(0.95 * (len(times) - 1))], 2), "max_ms": round(times[-1], 2),
        "rows_least": min(figure["rows"] for figure in one["figures"].values()),
        "buffers_hit": sum(figure["hit"] for figure in one["figures"].values()), "buffers_read": sum(figure["read"] for figure in one["figures"].values()),
        "plans": plans, "statements_whose_plan_is_the_ordered_scan": sum(1 for figure in one["figures"].values() if figure["ordered"])}


def write(out, name, value):
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, name), "w") as handle:
        json.dump(value, handle, indent=1, sort_keys=True)
        handle.write("\n")


def generic_plans(database, forms, extra):
    """The plan of each form's statement with the operand and the share as parameters, under force_generic_plan: what
    a prepared statement runs once PostgreSQL stops planning for the values. Not executed; the operand passed is NULL."""
    script = [session(extra + ("SET plan_cache_mode = force_generic_plan",))]
    for form in forms:
        script.append("PREPARE leg_%s(vector, text) AS %s;\n\\echo @@ %s\nEXPLAIN (FORMAT JSON) EXECUTE leg_%s(NULL, 'all');\n" % (form, statement(form, "$1", "$2"), form, form))
    blocks = marked(psql(database, "".join(script)))
    plans = {form: find(json.loads(blocks[form])[0]["Plan"], lambda node: node.get("Subplan Name") == "CTE ann") for form in forms}
    return {form: {"plan": shape(plans[form]), "ordered": ordered(plans[form], form)} for form in forms}


def m2(database, out, limit, force, forms, thin, shares=SHARES):
    extra = ("SET enable_seqscan = off",) if force else ()
    qids = [int(line) for line in psql(database, "SELECT qid FROM queries ORDER BY qid%s;\n" % (" LIMIT %d" % limit if limit else "")).split()]
    every = [(str(qid), "(SELECT embedding FROM queries WHERE qid = %d)" % qid) for qid in qids]
    # Every query with every session visible; every `thin`-th query under the two smaller shares.
    asked = {share: every if share == "all" else every[::thin] for share in shares}
    visible = {share: int(psql(database, "SELECT count(*) FROM pieces p JOIN seen s ON s.session = p.session AND s.share = '%s';\n" % share)) for share in shares}
    new = forms[1]
    record = {"queries": {share: len(asked[share]) for share in shares}, "visible_pieces": visible, "force_index": force, "window": WINDOW, "forms": list(forms), "settings": list(SETTINGS + extra),
              "generic_plans": generic_plans(database, forms, extra), "answers": {}, "sets": [], "ratios": []}
    for share in shares:
        operands = asked[share]
        both = {form: answers(database, form, share, operands, extra) for form in forms}
        needed = min(WINDOW, visible[share])
        record["answers"][share] = {
            "short_windows": {form: sorted(rows for rows, _ in both[form].values() if rows < needed) for form in forms},
            "queries_short_today_and_whole_in_the_new_form": sum(1 for tag in both["today"] if both["today"][tag][0] < needed and both[new][tag][0] >= needed),
            "queries_short_in_the_new_form_and_whole_today": sum(1 for tag in both["today"] if both["today"][tag][0] >= needed and both[new][tag][0] < needed),
            "queries_short_in_both": sum(1 for tag in both["today"] if both["today"][tag][0] < needed and both[new][tag][0] < needed),
            "same_ten_nearest_in_the_same_order": sum(1 for tag in both["today"] if both["today"][tag][1] == both[new][tag][1]),
            "same_ten_nearest_as_a_set": sum(1 for tag in both["today"] if set(both["today"][tag][1].strip("{}").split(",")) == set(both[new][tag][1].strip("{}").split(",")))}
    for number, order in ((1, forms), (2, forms[::-1])):
        for share in shares:
            totals = {}
            for form in order:
                one = summary(timed_set(database, form, share, asked[share], extra))
                one["round"] = number
                record["sets"].append(one)
                totals[form] = one.get("total_ms")
            record["ratios"].append({"round": number, "share": share, "order": list(order),
                                     "new_over_today": round(totals[new] / totals["today"], 3) if totals[new] and totals["today"] else "not measured"})
    measured = [one for one in record["sets"] if one["form"] == new and "not_measured" not in one]
    record["every_plan_of_the_new_form_is_the_ordered_scan"] = record["generic_plans"][new]["ordered"] and all(
        one["statements_whose_plan_is_the_ordered_scan"] == one["statements"] for one in measured)
    write(out, "m2%s.json" % ("" if new == "text" else "-" + new), record)
    print(json.dumps({"queries": record["queries"], "visible_pieces": visible, "every_plan_of_the_new_form_is_the_ordered_scan": record["every_plan_of_the_new_form_is_the_ordered_scan"],
                      "generic_plans": record["generic_plans"], "answers": record["answers"], "ratios": record["ratios"],
                      "sets": [{key: one.get(key) for key in ("form", "share", "round", "total_ms", "median_ms", "p95_ms", "rows_least", "load_before", "load_after", "not_measured", "plans")} for one in record["sets"]]}, indent=1))


def m2r(database, out):
    """Each form's ten nearest pieces of a query against the exact ten nearest: of the ten, how many are within the
    exact tenth distance (ties counted), and how many pieces of the form's whole window are; by the benchmark's
    reference (each query's 50 nearest pieces by exact cosine in 4-byte floats). Every session visible; production's
    settings. Counts only; nothing is timed."""
    qids = [int(line) for line in psql(database, "SELECT qid FROM queries ORDER BY qid;\n").split()]
    record = {"queries": len(qids), "started": clock(), "load_before": load(), "of_the_ten_nearest_within_the_exact_tenth_distance": {},
              "queries_whose_window_holds_fewer_than_ten_pieces_within_the_exact_tenth_distance": {}}
    found = {}
    for form in FORMS:
        script = [session()]
        for qid in qids:
            operand = "(SELECT embedding FROM queries WHERE qid = %d)" % qid
            whole = statement(form, operand, "all")
            head = whole[:whole.index("SELECT (SELECT count(*) FROM ranked)")]
            script.append("\\echo @@ %d\n%s, ten AS (SELECT id FROM ranked ORDER BY distance, session, id LIMIT 10), "
                          "bound AS (SELECT max(d) AS d10 FROM (SELECT p.embedding <=> %s AS d FROM reference f JOIN pieces p ON p.id = f.id WHERE f.qid = %d ORDER BY 1 LIMIT 10) exact) "
                          "SELECT (SELECT count(*) FROM ten t JOIN pieces p ON p.id = t.id, bound WHERE (p.embedding <=> %s) <= bound.d10), "
                          "(SELECT count(*) FROM ranked r JOIN pieces p ON p.id = r.id, bound WHERE (p.embedding <=> %s) <= bound.d10), (SELECT count(*) FROM ranked);\n" % (qid, head.rstrip(), operand, qid, operand, operand))
        blocks = marked(psql(database, "".join(script)))
        found[form] = {qid: tuple(int(value) for value in blocks[str(qid)].strip().split("|")) for qid in qids}
        counts = sorted(ten for ten, _, _ in found[form].values())
        record["of_the_ten_nearest_within_the_exact_tenth_distance"][form] = {
            "mean": round(sum(counts) / len(counts), 3), "queries_by_their_number_of_the_ten": {str(n): counts.count(n) for n in range(11)}}
        missed = [(window, rows) for ten, window, rows in found[form].values() if window < 10]
        record["queries_whose_window_holds_fewer_than_ten_pieces_within_the_exact_tenth_distance"][form] = {
            "queries": len(missed), "of_them_with_none": sum(1 for window, _ in missed if window == 0), "of_them_with_a_window_short_of_1000": sum(1 for _, rows in missed if rows < 1000)}
        record.setdefault("queries_whose_window_holds_ten_and_whose_ten_nearest_do_not", {})[form] = sum(1 for ten, window, _ in found[form].values() if window >= 10 and ten < 10)
    record["queries_where_the_form_text_has_more_of_the_ten"] = sum(1 for qid in qids if found["text"][qid][0] > found["today"][qid][0])
    record["queries_where_todays_form_has_more_of_the_ten"] = sum(1 for qid in qids if found["today"][qid][0] > found["text"][qid][0])
    record["queries_with_at_most_five_of_the_ten"] = {"today": sum(1 for qid in qids if found["today"][qid][0] <= 5), "text": sum(1 for qid in qids if found["text"][qid][0] <= 5),
                                                     "both": sum(1 for qid in qids if found["today"][qid][0] <= 5 and found["text"][qid][0] <= 5)}
    record.update({"ended": clock(), "load_after": load()})
    write(out, "m2-reference.json", record)
    print(json.dumps(record, indent=1))


def m3(database, out):
    counts = psql(database, """
DROP TABLE IF EXISTS m3;
CREATE TABLE m3 AS SELECT most.owner, most.k, most.pieces, v.embedding::vector AS embedding FROM (SELECT owner, text_key AS k, count(*) AS pieces FROM tp GROUP BY owner, text_key ORDER BY count(*) DESC, text_key LIMIT 1) most
  JOIN tv v ON v.owner = most.owner AND v.text_key = most.k;
DELETE FROM seen WHERE share LIKE 'm3-%';
INSERT INTO seen SELECT 'm3-all', session FROM seen WHERE share = 'all';
INSERT INTO seen SELECT 'm3-none', session FROM seen WHERE share = 'all' AND session NOT IN (SELECT c.session FROM tp r JOIN chunks c ON c.id = r.chunk JOIN m3 ON m3.owner = r.owner AND m3.k = r.text_key);
INSERT INTO seen SELECT 'm3-one', session FROM seen WHERE share = 'm3-none';
INSERT INTO seen SELECT 'm3-one', session FROM (SELECT c.session, count(*) AS n FROM tp r JOIN chunks c ON c.id = r.chunk JOIN m3 ON m3.owner = r.owner AND m3.k = r.text_key GROUP BY c.session ORDER BY count(*), c.session LIMIT 1) least;
ANALYZE seen;
SELECT (SELECT pieces FROM m3), (SELECT count(DISTINCT c.session) FROM tp r JOIN chunks c ON c.id = r.chunk JOIN m3 ON m3.owner = r.owner AND m3.k = r.text_key);
SELECT s.share, count(*) FROM tp r JOIN chunks c ON c.id = r.chunk JOIN m3 ON m3.owner = r.owner AND m3.k = r.text_key JOIN seen s ON s.session = c.session WHERE s.share LIKE 'm3-%' GROUP BY s.share ORDER BY s.share;
""").strip().split("\n")
    pieces, sessions = (int(value) for value in counts[0].split("|"))
    record = {"pieces_of_the_text": pieces, "its_sessions": sessions, "its_visible_pieces": {"m3-none": 0, "m3-one": 0, "m3-all": 0} | {line.split("|")[0]: int(line.split("|")[1]) for line in counts[1:]},
              "visible_pieces": {share: int(psql(database, "SELECT count(*) FROM pieces p JOIN seen s ON s.session = p.session AND s.share = '%s';\n" % share)) for share in ("m3-none", "m3-one", "m3-all")}, "sets": []}
    # The text's vector, kept in the one row of m3 so that reading the operand costs nothing of the tables measured.
    operand = "(SELECT embedding FROM m3)"
    for number, order in ((1, ("today", "text")), (2, ("text", "today"))):
        for share in ("m3-none", "m3-one", "m3-all"):
            for form in order:
                one = timed_set(database, form, share, [(str(run), operand) for run in range(5)], ())
                one["round"] = number
                if "figures" in one:
                    figures = one.pop("figures")
                    one.update({"ms": [round(figures[str(run)]["ms"], 2) for run in range(5)], "rows": figures["0"]["rows"], "buffers_hit": figures["0"]["hit"], "plan": figures["0"]["plan"]})
                record["sets"].append(one)
    write(out, "m3.json", record)
    print(json.dumps(record, indent=1))


def m4(database, out):
    names = ("texts", "with_one_within_1e-4", "with_32_within_1e-4", "most_within_1e-4", "with_one_within_1e-3", "with_32_within_1e-3", "most_within_1e-3",
             "with_one_within_1e-2", "with_32_within_1e-2", "most_within_1e-2")
    counted = ("count(*), count(*) FILTER (WHERE n4 >= 1), count(*) FILTER (WHERE n4 >= 32), coalesce(max(n4), 0), count(*) FILTER (WHERE n3 >= 1), count(*) FILTER (WHERE n3 >= 32), coalesce(max(n3), 0), "
               "count(*) FILTER (WHERE n2 >= 1), count(*) FILTER (WHERE n2 >= 32), coalesce(max(n2), 0)")
    record = {"started": clock(), "load_before": load()}
    # 1. Texts whose index values are equal: the unit vector as 2-byte floats, which is what the index compares.
    groups, texts, largest = (int(value) for value in psql(database, "SELECT count(*), coalesce(sum(n), 0), coalesce(max(n), 0) FROM "
        "(SELECT count(*) AS n FROM tv GROUP BY sha256(halfvec_send(l2_normalize(embedding))) HAVING count(*) > 1) equal;\n").strip().split("|"))
    record["texts_whose_unit_2_byte_vectors_are_equal"] = {"groups": groups, "texts": texts, "largest_group": largest}
    # 2. Through the index (approximate): of the 64 nearest other texts of a text, how many are within a distance. A
    #    text with 32 others that near is a group of 33, which can fill each member's 32 places of the bottom layer.
    lines = psql(database, """
SET hnsw.ef_search = 200;
CREATE TEMP TABLE sampled AS SELECT text_key, embedding, false AS often FROM tv WHERE get_byte(text_key, 0) < 3
  UNION SELECT v.text_key, v.embedding, true FROM tv v JOIN (SELECT owner, text_key FROM tp GROUP BY owner, text_key HAVING count(*) >= 101) many ON many.owner = v.owner AND many.text_key = v.text_key;
CREATE TEMP TABLE near AS SELECT s.text_key, s.often, n.* FROM sampled s CROSS JOIN LATERAL (
  SELECT count(*) FILTER (WHERE d <= 1e-4) AS n4, count(*) FILTER (WHERE d <= 1e-3) AS n3, count(*) FILTER (WHERE d <= 1e-2) AS n2 FROM (
    SELECT c.embedding <=> s.embedding AS d FROM tv c WHERE c.text_key <> s.text_key ORDER BY c.embedding <=> s.embedding LIMIT 64) nearest) n;
SELECT often, %s FROM near GROUP BY often ORDER BY often;
""" % counted).strip().split("\n")
    record["through_the_index_nearest_64_other_texts"] = {
        ("texts_in_101_pieces_or_more" if line.split("|")[0] == "t" else "texts_whose_key_begins_with_a_byte_below_3"): dict(zip(names, (int(value) for value in line.split("|")[1:]))) for line in lines if line}
    # 3. Exactly, by a scan of every text: the same counts (not bounded by 64) for the texts of the largest groups.
    line = psql(database, """
SET enable_indexscan = off; SET enable_bitmapscan = off; SET max_parallel_workers_per_gather = 0;
CREATE TEMP TABLE largest AS SELECT v.text_key, v.embedding FROM tv v JOIN (SELECT owner, text_key FROM tp GROUP BY owner, text_key HAVING count(*) >= 321) many ON many.owner = v.owner AND many.text_key = v.text_key;
SELECT %s FROM (SELECT l.text_key, count(*) FILTER (WHERE d <= 1e-4) AS n4, count(*) FILTER (WHERE d <= 1e-3) AS n3, count(*) FILTER (WHERE d <= 1e-2) AS n2
  FROM largest l LEFT JOIN LATERAL (SELECT c.embedding <=> l.embedding AS d FROM tv c WHERE c.text_key <> l.text_key OFFSET 0) others ON others.d <= 1e-2 GROUP BY l.text_key) exact;
""" % counted).strip()
    record["exactly_for_texts_in_321_pieces_or_more"] = dict(zip(names, (int(value) for value in line.split("|"))))
    record.update({"ended": clock(), "load_after": load()})
    write(out, "m4.json", record)
    print(json.dumps(record, indent=1))


def m6(database, out):
    # The one index build of this step runs with three workers beside its leader (four processes).
    psql(database, """
SET max_parallel_maintenance_workers = 3;
DROP TABLE IF EXISTS tv256;
CREATE TABLE tv256(owner text NOT NULL, text_key bytea NOT NULL, embedding halfvec(256) NOT NULL, PRIMARY KEY(owner, text_key));
INSERT INTO tv256 SELECT owner, text_key, subvector(embedding, 1, 256) FROM tv;
CREATE INDEX tv256_hnsw ON tv256 USING hnsw (embedding halfvec_cosine_ops);
VACUUM (FREEZE, ANALYZE) tv256;
""")
    lines = psql(database, """
SELECT c.relname, c.relkind, c.reltuples::bigint, pg_relation_size(c.oid), coalesce(pg_relation_size(c.reltoastrelid), 0), pg_indexes_size(c.oid)
FROM pg_class c WHERE c.relname IN ('pieces','pieces_hnsw','pieces_id','tv','tv_pkey','tv_hnsw','tp','tp_pkey','tp_text','chunks','chunks_pkey','tv256','tv256_pkey','tv256_hnsw') ORDER BY c.relname;
""").strip().split("\n")
    record = {"owner_id_characters": len(OWNER), "at": clock(), "load": load(),
              "relations": {fields[0]: {"kind": fields[1], "rows": int(fields[2]), "bytes": int(fields[3]), "out_of_line_bytes": int(fields[4]), "its_indexes_bytes": int(fields[5])}
                            for fields in (line.split("|") for line in lines)}}
    write(out, "m6.json", record)
    print(json.dumps(record, indent=1))


def m7(database, out):
    """For each query, its ten nearest pieces by exact cosine (from the benchmark's reference of 50) and the score
    differences between neighbouring ranks; then, for each of those hits, the nearest other stored vector within a
    cosine distance of 1.2e-4 (the stored vectors of one text have a cosine of at least 0.99989, by the coordinator's
    measurement; whether a near vector is the same text's this script cannot know) and what storing that one would do
    to the hit's place among its neighbours. A score is 1 minus the cosine distance. Numbers only."""
    points = "ARRAY[0.01,0.05,0.10,0.25,0.50,0.75,0.90,0.95,0.99]"
    lines = psql(database, """
SET hnsw.ef_search = 100;
CREATE TEMP TABLE hits AS SELECT * FROM (SELECT f.qid, f.id, 1 - (p.embedding <=> q.embedding) AS score, r.owner, r.text_key,
    row_number() OVER (PARTITION BY f.qid ORDER BY p.embedding <=> q.embedding, f.id) AS place
  FROM reference f JOIN queries q ON q.qid = f.qid JOIN pieces p ON p.id = f.id JOIN tp r ON r.chunk = f.id) ranked WHERE place <= 11;
CREATE TEMP TABLE gaps AS SELECT a.qid, a.place, a.score - b.score AS gap, a.text_key = b.text_key AS one_vector FROM hits a JOIN hits b ON b.qid = a.qid AND b.place = a.place + 1 WHERE a.place <= 9;
SELECT count(*), count(DISTINCT qid), count(*) FILTER (WHERE one_vector), count(*) FILTER (WHERE gap < 0.0069), count(*) FILTER (WHERE gap < 0.0097), count(*) FILTER (WHERE gap < 0.0145),
  array_to_string(percentile_cont(%(points)s) WITHIN GROUP (ORDER BY gap), ','), max(gap) FROM gaps;
SELECT count(*), count(*) FILTER (WHERE gap < 0.0069), count(*) FILTER (WHERE gap < 0.0097), count(*) FILTER (WHERE gap < 0.0145),
  array_to_string(percentile_cont(%(points)s) WITHIN GROUP (ORDER BY gap), ','), min(gap) FROM gaps WHERE NOT one_vector;
SELECT count(*) FILTER (WHERE least_gap < 0.0069), count(*) FILTER (WHERE least_gap < 0.0145), count(*) FROM (SELECT qid, min(gap) FILTER (WHERE NOT one_vector) AS least_gap FROM gaps GROUP BY qid) each;
CREATE TEMP TABLE twins AS SELECT h.qid, h.place, h.score, h.text_key, 1 - (t.embedding <=> q.embedding::halfvec(768)) AS twin_score, 1 - (v.embedding <=> q.embedding::halfvec(768)) AS own_score
  FROM hits h JOIN queries q ON q.qid = h.qid JOIN tv v ON v.owner = h.owner AND v.text_key = h.text_key
  CROSS JOIN LATERAL (SELECT c.embedding FROM tv c WHERE c.text_key <> v.text_key ORDER BY c.embedding <=> v.embedding LIMIT 1) t
  WHERE h.place <= 10 AND (t.embedding <=> v.embedding) <= 1.2e-4;
SELECT (SELECT count(*) FROM hits WHERE place <= 10), count(*), count(DISTINCT qid), array_to_string(percentile_cont(%(points)s) WITHIN GROUP (ORDER BY abs(twin_score - own_score)), ','), max(abs(twin_score - own_score)) FROM twins;
SELECT count(*), count(DISTINCT t.qid) FROM twins t WHERE EXISTS (SELECT 1 FROM hits n WHERE n.qid = t.qid AND n.place IN (t.place - 1, t.place + 1)
  AND n.text_key <> t.text_key AND ((n.score > t.score) <> (n.score > t.score + (t.twin_score - t.own_score))));
""" % {"points": points}).strip().split("\n")
    def numbers(text):
        return [round(float(value), 6) for value in text.split(",")]
    names = ["p01", "p05", "p10", "p25", "p50", "p75", "p90", "p95", "p99"]
    first, apart, queries, twins, changed = (line.split("|") for line in lines)
    record = {"at": clock(), "load": load(),
              "neighbouring_places_among_the_ten_nearest": {"pairs": int(first[0]), "queries": int(first[1]), "pairs_of_one_stored_vector": int(first[2]),
                  "pairs_below_0.0069": int(first[3]), "pairs_below_0.0097": int(first[4]), "pairs_below_0.0145": int(first[5]), "score_difference": dict(zip(names, numbers(first[6]))), "largest": round(float(first[7]), 6)},
              "of_them_pairs_of_two_stored_vectors": {"pairs": int(apart[0]), "below_0.0069": int(apart[1]), "below_0.0097": int(apart[2]), "below_0.0145": int(apart[3]),
                  "score_difference": dict(zip(names, numbers(apart[4]))), "smallest": float(apart[5])},
              "queries_with_such_a_pair_below": {"0.0069": int(queries[0]), "0.0145": int(queries[1]), "queries": int(queries[2])},
              "hits_with_another_stored_vector_within_1.2e-4": {"hits_among_the_ten_nearest": int(twins[0]), "with_one": int(twins[1]), "their_queries": int(twins[2]),
                  "score_difference_to_that_vector": dict(zip(names, numbers(twins[3]))) if twins[3] else {}, "largest": round(float(twins[4]), 6) if twins[4] else None,
                  "hits_whose_order_with_a_neighbour_that_vector_would_change": int(changed[0]), "queries_with_such_a_hit": int(changed[1])}}
    write(out, "m7.json", record)
    print(json.dumps(record, indent=1))


def elapsed(database, prepare, body):
    """One transaction: `prepare`, then `body` and the commit, timed by the server's clock; the milliseconds, and what
    the statements answered."""
    lines = psql(database, "BEGIN;\n%sSELECT clock_timestamp() AS t0 \\gset\n%sCOMMIT;\nSELECT round((extract(epoch FROM clock_timestamp() - :'t0'::timestamptz) * 1000)::numeric, 1);\n" % (prepare, body)).strip().split("\n")
    return float(lines[-1]), lines[:-1]


def m5(database, out):
    base, session_no = (int(value) for value in psql(database, "SELECT max(id), max(session) FROM pieces;\n").strip().split("|"))
    record = {"batches": [], "at": clock(), "load_before": load(), "full_page_writes": psql(database, "SHOW full_page_writes;\n").strip(), "wal_level": psql(database, "SHOW wal_level;\n").strip(),
              "fsync": psql(database, "SHOW fsync;\n").strip(), "synchronous_commit": psql(database, "SHOW synchronous_commit;\n").strip()}

    # A batch's rows wait in a temporary table before the clock starts, for both forms: the service sends them as
    # parameters, and reading them is not what is compared.
    def today(source, where, offset):
        return elapsed(database, "CREATE TEMP TABLE batch ON COMMIT DROP AS SELECT %d + %s AS id, embedding FROM %s WHERE %s;\n" % (base + offset, source[1], source[0], where),
                       "INSERT INTO pieces(id, session, embedding) SELECT id, %d, embedding FROM batch;\n" % (session_no + 1))[0]

    def text(source, where, offset):
        # SV.R6: the owner's lock, shared; the chunks; the vectors of the distinct keys in key order where the owner has
        # none; the references.
        return elapsed(database, "CREATE TEMP TABLE batch ON COMMIT DROP AS SELECT %d + %s AS id, sha256(vector_send(embedding)) AS k, embedding::halfvec(768) AS e FROM %s WHERE %s;\n" % (base + offset, source[1], source[0], where),
                       "SELECT pg_advisory_xact_lock_shared(hashtextextended('%s', 0));\n"
                       "INSERT INTO chunks SELECT id, %d, id::integer FROM batch;\n"
                       "INSERT INTO tv SELECT '%s', k, e FROM (SELECT DISTINCT ON (k) k, e FROM batch ORDER BY k, id) first ORDER BY k ON CONFLICT (owner, text_key) DO NOTHING;\n"
                       "INSERT INTO tp SELECT id, '%s', k FROM batch;\n" % (LOCK, session_no + 1, OWNER, OWNER))[0]

    def batch(kind, source, where, offset, order):
        rows = int(psql(database, "SELECT count(*) FROM %s WHERE %s;\n" % (source[0], where)))
        ms, loads = {}, {}
        for form in order:
            if not admitted():
                ms[form] = None
                continue
            before = load()
            ms[form] = (today if form == "today" else text)(source, where, offset if form == "today" else offset + 10000000)
            loads[form] = [before, load()]
        record["batches"].append({"kind": kind, "rows": rows, "order": list(order), "today_ms": ms["today"], "text_ms": ms["text"],
                                  "text_over_today": round(ms["text"] / ms["today"], 3) if ms["text"] and ms["today"] else "not measured: the load stayed at or above the limit",
                                  "load_before_and_after": loads, "at": clock()})

    # New texts: the queries' vectors, which no piece has, in three batches, the order mirrored from batch to batch.
    for number in range(3):
        batch("new texts", ("queries", "qid"), "qid %% 3 = %d" % number, 1 + number * 1000000, ("today", "text") if number % 2 == 0 else ("text", "today"))
    # Repeats: pieces whose vectors the tables hold already, in two batches.
    for number in range(2):
        batch("repeated texts", ("pieces", "id"), "id <= %d AND id %% 4000 = %d" % (base, number), 4000000 + number * 1000000, ("today", "text") if number % 2 == 0 else ("text", "today"))
    # Erasing units (SV.R19): the owner's lock, exclusive, with the unit's own wait; then one statement that takes at
    # most 1,000 of the owner's queue rows, erases the vectors of their keys that have no reference, and deletes the
    # queue rows it took. WAL by the insert position and by pg_stat_wal's counters; the cluster has no other writer.
    def wal():
        return [int(value) for value in psql(database, "SELECT pg_stat_force_next_flush();\nSELECT wal_records, wal_fpi, wal_bytes FROM pg_stat_wal;\n").strip().split("\n")[-1].split("|")]

    def unit(what):
        if not admitted():
            record["erasing_units"].append({"what": what, "not_measured": "the load stayed at or above the limit", "at": clock(), "load": load()})
            return False
        before, counters = load(), wal()
        ms, lines = elapsed(database, "", """SELECT pg_current_wal_insert_lsn() AS lsn0 \\gset
SET LOCAL lock_timeout = '5s';
SELECT pg_advisory_xact_lock(hashtextextended('%s', 0));
WITH taken AS MATERIALIZED (SELECT id, text_key FROM erasures WHERE owner = '%s' ORDER BY id LIMIT 1000),
     erased AS (DELETE FROM tv v WHERE v.owner = '%s' AND v.text_key IN (SELECT text_key FROM taken)
                AND NOT EXISTS (SELECT 1 FROM tp r WHERE r.owner = v.owner AND r.text_key = v.text_key) RETURNING v.ctid),
     settled AS (DELETE FROM erasures e USING taken t WHERE e.id = t.id RETURNING 1)
SELECT (SELECT count(*) FROM taken), (SELECT count(DISTINCT text_key) FROM taken), (SELECT count(*) FROM erased), (SELECT count(*) FROM settled), (SELECT count(DISTINCT (ctid::text::point)[0]) FROM erased);
SELECT pg_current_wal_insert_lsn() - :'lsn0'::pg_lsn;
""" % (LOCK, OWNER, OWNER))
        taken, keys, erased, settled, pages = (int(value) for value in lines[-2].split("|"))
        after = wal()
        record["erasing_units"].append({"what": what, "queue_rows_taken": taken, "their_distinct_keys": keys, "erased": erased, "queue_rows_deleted": settled, "ms": ms,
                                        "pages_of_the_vector_table_the_erased_rows_were_on": pages, "wal_bytes_by_position": int(lines[-1]), "wal_records": after[0] - counters[0],
                                        "wal_full_pages": after[1] - counters[1], "wal_bytes": after[2] - counters[2],
                                        "queue_rows_left": int(psql(database, "SELECT count(*) FROM erasures;\n")), "load_before": before, "load_after": load(), "at": clock()})
        return True

    def removed(what, where):
        ms, lines = elapsed(database, "", "WITH gone AS (DELETE FROM chunks WHERE %s RETURNING 1) SELECT count(*) FROM gone;\n" % where)
        queued = psql(database, "SELECT count(*), count(DISTINCT (owner, text_key)) FROM erasures;\n").strip().split("|")
        record["removals"].append({"what": what, "chunks_deleted_with_their_references": int(lines[-1]), "ms": ms, "queue_rows": int(queued[0]), "queued_keys": int(queued[1])})

    record.update({"erasing_units": [], "removals": []})
    new = "session = %d AND id > %d AND id < %d" % (session_no + 1, base + 10000000, base + 14000000)
    removed("the pieces of the new texts, whose vectors nothing else refers to", new)
    while int(psql(database, "SELECT count(*) FROM erasures;\n")) > 0 and len(record["erasing_units"]) < 4:
        if not unit("vectors written by the batches above (adjacent rows)"):
            break
    removed("the pieces of the repeated texts, whose vectors other pieces refer to", "session = %d AND id >= %d" % (session_no + 1, base + 14000000))
    while int(psql(database, "SELECT count(*) FROM erasures;\n")) > 0 and len(record["erasing_units"]) < 8:
        if not unit("vectors that keep a reference (nothing to erase)"):
            break
    # About a thousand texts spread over the whole table (by two bytes of the key, which is a hash), with every piece.
    psql(database, "DELETE FROM erasures;\n")  # what an earlier loop left when the load stopped it
    removed("every piece of about 1,000 texts spread over the table", "id IN (SELECT chunk FROM tp WHERE get_byte(text_key, 31) = 0 AND get_byte(text_key, 30) < 40)")
    while int(psql(database, "SELECT count(*) FROM erasures;\n")) > 0 and len(record["erasing_units"]) < 14:
        if not unit("vectors spread over the table"):
            break
    record["load_after"] = load()
    write(out, "m5.json", record)
    print(json.dumps(record, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("database")
    parser.add_argument("out")
    parser.add_argument("measurement", choices=("m2", "m2r", "m3", "m4", "m5", "m6", "m7"))
    parser.add_argument("--queries", type=int, default=0, help="m2: the first N queries only (0: all)")
    parser.add_argument("--force-index", action="store_true", help="m2: SET enable_seqscan = off, for a dry run on small tables")
    parser.add_argument("--new-form", choices=ALL_FORMS[1:], default="text", help="m2: the form compared with today's (text4b: the fallback of ruling 5)")
    parser.add_argument("--thin", type=int, default=1, help="m2: under the shares 'half' and 'fiftieth' every N-th query only")
    parser.add_argument("--shares", default=",".join(SHARES), help="m2: the shares of visible sessions to measure, of all,half,fiftieth")
    arguments = parser.parse_args()
    global GAVE_UP
    GAVE_UP = os.path.join(arguments.out, "gave-up")
    print("# %s %s on %s; load %s" % (clock(), arguments.measurement, arguments.database, " ".join(str(value) for value in load())))
    if arguments.measurement == "m2":
        m2(arguments.database, arguments.out, arguments.queries, arguments.force_index, ("today", arguments.new_form), arguments.thin, tuple(arguments.shares.split(",")))
    else:
        {"m2r": m2r, "m3": m3, "m4": m4, "m5": m5, "m6": m6, "m7": m7}[arguments.measurement](arguments.database, arguments.out)
    print("# %s done; load %s" % (clock(), " ".join(str(value) for value in load())))


if __name__ == "__main__":
    main()

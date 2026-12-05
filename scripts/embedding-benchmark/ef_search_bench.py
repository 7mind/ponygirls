#!/usr/bin/env python3
"""Drives the benchmark of `hnsw.ef_search` (unit AO5) on the index benchmark's scratch PostgreSQL: the cluster is
index_bench.py's (`start`, `load`, `prewarm`, `stop`, `destroy`, unchanged); this script adds, one command a step,

    build           builds the one index of production's form (index_rules' ann768) and records its time and size
    exact           asks every query with index scans off (the exact statement), over several connections;
                    writes answers-<window>-indexes-off.jsonl
    answers         asks every query twice under one hnsw.ef_search, with the exact ten of the reference table;
                    writes answers-<window>-ef-search-<N>.jsonl in the index benchmark's line format
    rounds          rounds of EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) of every query in every slot (the settings, and
                    production's a second time as the control), the slots' order rotated by round, one client;
                    writes rounds-<label>.jsonl with times, buffers and the host's load around each round
    scopes          loads sessions(place, project) from the run's table of sessions (a project is a number; no
                    name enters the database), builds the index of the pieces' sessions, and writes scopes.json: for
                    each query of slice S whose target's sessions have one project, that project and its pieces
    scoped-exact    each scoped query against its scope's pieces ranked exactly; writes scoped-exact.jsonl
    scoped-answers  each scoped query through the index under one hnsw.ef_search; scoped-answers-ef-search-<N>.jsonl
    scoped-rounds   as rounds, over a seeded sample of the scoped queries; writes scoped-rounds-<label>.jsonl

Nothing but vectors, row numbers, session places and project numbers enters the database. Everything written is
under <data-dir>/index/<name>/ and private; what is printed is counts.
"""

import argparse
import concurrent.futures
import json
import os
import random
import sys
import time

import ef_search_rules as rules
import index_bench
import index_rules
import store

OPERAND = index_bench.OPERAND
PROJECT = ":project"
SEED = 20261205
EXPLAIN = "EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON) "
INDEXES_OFF = ("SET enable_indexscan = off", "SET enable_bitmapscan = off")


def lines_of(statements):
    return "".join(statement + ";\n" for statement in statements)


def query_vector(qid):
    return "SELECT embedding::text AS v FROM queries WHERE qid = %d \\gset\n" % qid


def answer(text):
    count, pieces, sessions = text.split("|")
    return {"candidates": int(count), "pieces": index_rules.parse_array(pieces), "sessions": index_rules.parse_array(sessions)}


def shards(server, database, scripts):
    """The marked parts of several psql scripts, each run on its own connection at the same time."""
    with concurrent.futures.ThreadPoolExecutor(max_workers=len(scripts)) as pool:
        outputs = list(pool.map(lambda script: server.psql(database, script), scripts))
    return [part for output in outputs for part in index_bench.marked(output)]


def split(items, parts):
    return [items[start::parts] for start in range(parts) if items[start::parts]]


def load_line():
    with open("/proc/loadavg", encoding="ascii") as handle:
        return [float(value) for value in handle.read().split()[:3]]


def build(server, directory, database):
    started = time.monotonic()
    server.psql(database, index_rules.index_statement(rules.ARM) + ";\n")
    seconds = time.monotonic() - started
    server.psql(database, "VACUUM (ANALYZE) pieces;\n")
    record = {"workers": index_bench.BUILD_WORKERS, "maintenance_work_mem": index_bench.MAINTENANCE_MEMORY,
              "indexes": {rules.ARM: {"statement": index_rules.index_statement(rules.ARM), "build_seconds": round(seconds, 1), "load_average": os.getloadavg()[0],
                                      "bytes": int(server.value(database, "SELECT pg_relation_size('%s')" % rules.INDEX))}},
              "table_bytes": int(server.value(database, "SELECT pg_total_relation_size('pieces') - pg_indexes_size('pieces')"))}
    store.write_json(os.path.join(directory, "build.json"), record)
    print(json.dumps(record))


def exact(server, directory, database, window, connections):
    queries = int(server.value(database, "SELECT count(*) FROM queries"))
    scripts = []
    for part in split(list(range(queries)), connections):
        script = [lines_of(index_rules.SETTINGS + INDEXES_OFF)]
        for qid in part:
            script.append(query_vector(qid) + "\\set qid %d\n\\echo @@ %d reference\n%s;\n\\echo @@ %d exact\n%s;\n"
                          % (qid, qid, index_rules.reference_statement(OPERAND), qid, index_rules.statement(rules.ARM, OPERAND, window)))
        scripts.append("".join(script))
    started, lines = time.monotonic(), {}
    for (qid, name), text in shards(server, database, scripts):
        line = lines.setdefault(int(qid), {"qid": int(qid)})
        if name == "reference":
            line["reference"] = index_rules.parse_array(text)
        else:
            line[rules.ANSWER_SLOTS[0]] = answer(text)
    store.write_lines(os.path.join(directory, "answers-%d-indexes-off.jsonl" % window), [lines[qid] for qid in sorted(lines)])
    print(json.dumps({"queries": len(lines), "window": window, "indexes_off": True, "seconds": round(time.monotonic() - started, 1)}))


def answers(server, directory, database, window, ef_search):
    queries = int(server.value(database, "SELECT count(*) FROM queries"))
    script = [lines_of(rules.settings(ef_search))]
    for qid in range(queries):
        script.append(query_vector(qid) + "\\set qid %d\n\\echo @@ %d reference\n%s;\n" % (qid, qid, index_rules.reference_statement(OPERAND)))
        for slot in rules.ANSWER_SLOTS:
            script.append("\\echo @@ %d %s\n%s;\n" % (qid, slot, index_rules.statement(rules.ARM, OPERAND, window)))
    lines = {}
    for (qid, name), text in index_bench.marked(server.psql(database, "".join(script))):
        line = lines.setdefault(int(qid), {"qid": int(qid)})
        line[name] = index_rules.parse_array(text) if name == "reference" else answer(text)
    store.write_lines(os.path.join(directory, "answers-%d-ef-search-%d.jsonl" % (window, ef_search)), [lines[qid] for qid in sorted(lines)])
    print(json.dumps({"queries": len(lines), "window": window, "ef_search": ef_search}))


def figures(text):
    """index_rules.plan_figures of a plan, with whether it scans the index of production's form."""
    return dict(index_rules.plan_figures(text), index_scan=rules.uses_index(json.loads(text), rules.INDEX))


def timed_rounds(server, database, path, count, queries, statement):
    """`count` rounds over `queries` ([(qid, lines that precede the query's statements)]); the first is the warm-up
    (the measure leaves round 0 out). A file that holds rounds already is continued."""
    earlier, state = store.open_appended(path)
    with state:
        for number in range(len(earlier), count):
            order = rules.slot_order(number)
            script = [lines_of(rules.settings(rules.PRODUCTION))]
            for qid, before in queries:
                script.append(query_vector(qid) + before)
                for slot in order:
                    script.append("SET hnsw.ef_search = %d;\n\\echo @@ %d %s\n%s%s;\n" % (rules.slot_setting(slot), qid, slot, EXPLAIN, statement))
            load_before, started, of_slot = load_line(), time.monotonic(), {}
            for (qid, slot), text in index_bench.marked(server.psql(database, "".join(script))):
                of_slot.setdefault(slot, {})[int(qid)] = figures(text)
            line = {"round": number, "order": order, "load_average_before": load_before, "load_average_after": load_line(),
                    "seconds": round(time.monotonic() - started, 1), "queries": [qid for qid, _ in queries],
                    "slots": {slot: [of_query[qid] for qid, _ in queries] for slot, of_query in of_slot.items()}}
            state.write(json.dumps(line) + "\n")
            state.flush()
            os.fsync(state.fileno())
            print(json.dumps({key: line[key] for key in ("round", "order", "load_average_before", "load_average_after", "seconds")}), flush=True)


def scopes(server, directory, database, run_directory):
    sessions = store.read_lines(os.path.join(run_directory, "chronicle", "sessions.jsonl"))
    numbers, of_group = {}, {}
    rows = []
    for session in sessions:
        number = None if session["project"] is None else numbers.setdefault(session["project"], len(numbers))
        of_group.setdefault(session["group"], set()).add(number)
        rows.append("%d\t%s\n" % (session["place"], "\\N" if number is None else number))
    server.psql(database, "CREATE TABLE sessions(place integer PRIMARY KEY, project integer);\nCOPY sessions FROM STDIN;\n%s\\.\n"
                          "CREATE INDEX pieces_session ON pieces(session);\nVACUUM (ANALYZE) sessions;\nVACUUM (ANALYZE) pieces;\n" % "".join(rows))
    sizes = {int(project): int(count) for project, count in (line.split("|") for line in server.psql(
        database, "SELECT s.project, count(*) FROM pieces p JOIN sessions s ON s.place = p.session WHERE s.project IS NOT NULL GROUP BY s.project;\n").splitlines())}
    pieces = int(server.value(database, "SELECT count(*) FROM pieces"))
    scoped, without, several = [], 0, 0
    for query in store.read_lines(os.path.join(directory, "queries.jsonl")):
        if query["slice"] != "S":
            continue
        projects = of_group[query["target_group"]]
        if projects == {None}:
            without += 1
        elif len(projects) != 1:
            several += 1
        else:
            project = next(iter(projects))
            scoped.append({"qid": query["qid"], "project": project, "visible": sizes[project]})
    record = {"sessions": len(sessions), "sessions_without_a_project": sum(1 for row in rows if row.endswith("\\N\n")), "projects": len(numbers), "pieces": pieces,
              "pieces_of_sessions_with_a_project": sum(sizes.values()), "synthetic_queries": sum((len(scoped), without, several)),
              "left_out_target_without_a_project": without, "left_out_target_in_several_projects": several, "queries": scoped}
    store.write_json(os.path.join(directory, "scopes.json"), record)
    print(json.dumps(dict({key: value for key, value in record.items() if key != "queries"}, scoped_queries=len(scoped),
                          projects_of_the_scoped_queries=len({one["project"] for one in scoped}))))


def scoped_queries(directory):
    return store.read_json(os.path.join(directory, "scopes.json"))["queries"]


def scoped_exact(server, directory, database, window, connections):
    queries = scoped_queries(directory)
    scripts = []
    for part in split(queries, connections):
        script = [lines_of(index_rules.SETTINGS)]
        for query in part:
            script.append(query_vector(query["qid"]) + "\\set project %d\n\\echo @@ %d exact\n%s;\n"
                          % (query["project"], query["qid"], rules.scoped_exact_statement(OPERAND, window, PROJECT)))
        scripts.append("".join(script))
    started = time.monotonic()
    found = {int(qid): answer(text) for (qid, _), text in shards(server, database, scripts)}
    store.write_lines(os.path.join(directory, "scoped-exact.jsonl"), [dict(query, exact=found[query["qid"]]) for query in queries])
    print(json.dumps({"queries": len(found), "window": window, "seconds": round(time.monotonic() - started, 1)}))


def scoped_answers(server, directory, database, window, ef_search):
    queries = scoped_queries(directory)
    script = [lines_of(rules.settings(ef_search))]
    for query in queries:
        script.append(query_vector(query["qid"]) + "\\set project %d\n" % query["project"])
        for slot in rules.ANSWER_SLOTS:
            script.append("\\echo @@ %d %s\n%s;\n" % (query["qid"], slot, rules.scoped_statement(OPERAND, window, PROJECT)))
    started, found = time.monotonic(), {}
    for (qid, slot), text in index_bench.marked(server.psql(database, "".join(script))):
        found.setdefault(int(qid), {})[slot] = answer(text)
    store.write_lines(os.path.join(directory, "scoped-answers-ef-search-%d.jsonl" % ef_search), [dict(query, **found[query["qid"]]) for query in queries])
    print(json.dumps({"queries": len(found), "window": window, "ef_search": ef_search, "seconds": round(time.monotonic() - started, 1)}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("command", choices=["build", "exact", "answers", "rounds", "scopes", "scoped-exact", "scoped-answers", "scoped-rounds"])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--postgres-home", required=True, help="POSTGRES_HOME of the repository's dev shell (PostgreSQL with pgvector)")
    parser.add_argument("--name", required=True, help="the prepared set under <data-dir>/index/")
    parser.add_argument("--run", help="scopes: the run whose sessions the set was prepared from")
    parser.add_argument("--ef-search", type=int, help="answers, scoped-answers: the session's hnsw.ef_search")
    parser.add_argument("--connections", type=int, help="exact, scoped-exact: connections that ask at the same time")
    parser.add_argument("--rounds", type=int, help="rounds, scoped-rounds: the number of rounds, the warm-up included")
    parser.add_argument("--label", help="rounds, scoped-rounds: the label of the rounds' file")
    parser.add_argument("--sample", type=int, help="scoped-rounds: the size of the seeded sample of scoped queries")
    arguments = parser.parse_args()
    if not arguments.name.isalnum():
        sys.exit("--name: the prepared set")
    data = store.require_data_dir(arguments.data_dir)
    server = index_bench.Server(data, arguments.postgres_home)
    directory, database, window = os.path.join(data, "index", arguments.name), "bench_" + arguments.name, index_rules.WINDOW

    def required(*names):
        missing = [name for name in names if getattr(arguments, name) is None]
        if missing:
            sys.exit("%s needs --%s" % (arguments.command, " --".join(name.replace("_", "-") for name in missing)))

    if arguments.command == "build":
        build(server, directory, database)
    elif arguments.command == "exact":
        required("connections")
        exact(server, directory, database, window, arguments.connections)
    elif arguments.command == "answers":
        required("ef_search")
        answers(server, directory, database, window, arguments.ef_search)
    elif arguments.command == "rounds":
        required("rounds", "label")
        queries = [(qid, "") for qid in range(int(server.value(database, "SELECT count(*) FROM queries")))]
        timed_rounds(server, database, os.path.join(directory, "rounds-%s.jsonl" % arguments.label), arguments.rounds, queries, index_rules.statement(rules.ARM, OPERAND, window))
    elif arguments.command == "scopes":
        required("run")
        scopes(server, directory, database, os.path.join(data, "runs", arguments.run))
    elif arguments.command == "scoped-exact":
        required("connections")
        scoped_exact(server, directory, database, window, arguments.connections)
    elif arguments.command == "scoped-answers":
        required("ef_search")
        scoped_answers(server, directory, database, window, arguments.ef_search)
    else:
        required("rounds", "label", "sample")
        every = scoped_queries(directory)
        chosen = sorted(random.Random(SEED).sample(range(len(every)), arguments.sample))
        queries = [(every[index]["qid"], "\\set project %d\n" % every[index]["project"]) for index in chosen]
        timed_rounds(server, database, os.path.join(directory, "scoped-rounds-%s.jsonl" % arguments.label), arguments.rounds, queries, rules.scoped_statement(OPERAND, window, PROJECT))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""The student unit's runs of the benchmark's harness, kept under the unit's own directory so that nothing of the
benchmark's data directory is written to (the plan's section 5 and amendment A5 of its section 12).

    adopt     makes <student-dir>/runs/<run> of the benchmark's run of that name: its tables, its query tables, its
              vectors and prepare.json by links, its rankings by copies (a pool is the union of the ranking files
              a run holds, and the unit's models join them), and a copy of the store of grades with its exports
              (<student-dir>/judge/), from which the store of the judge that made them starts (student_judge.py:
              a store of its own for each judge). The harness's embed, rank and pool then take --data-dir
              <student-dir>; its judge and measure take a judge's view.
    reserved  makes <student-dir>/runs/<to> of an adopted run: the same tables by links, and the query tables with
              candidates restricted to the reserved corpus (the corpus's sessions of families none of whose
              sessions was trained on: chronicle/kept.json and list.json). A query of R or T is scored when at
              least MIN_CANDIDATES of its candidates are left; slice S keeps the queries whose target session is
              in the reserved corpus (their lines in the whole run's table are kept in S.rows.json); H, which is
              asked of Haystack's records, is as it was. Writes reserve.json with the counts, the two kinds of the
              reserved corpus apart.
    vectors   gives the reserved run a model's vectors: the corpora's and the queries' of R, T and H by links, and
              for S the rows of the whole run's query vectors that its table kept (a ranking reads a query's
              vector by the line of the query in its run's table). Needs numpy.

Nothing here needs a GPU. Everything written is private; standard output holds counts only.
"""

import argparse
import json
import os
import shutil

import benchmark_eval
import store

LINKED = ("chronicle", "haystack", "prepare.json")


def link(source, target):
    if os.path.lexists(target):
        if os.path.islink(target) and os.readlink(target) == source:
            return
        raise SystemExit("refused: %s exists and is not the link this run needs" % target)
    os.symlink(source, target)


def adopt(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    theirs, ours = os.path.join(data, "runs", arguments.run), os.path.join(student, "runs", arguments.run)
    if os.path.exists(os.path.join(ours, "adopted.json")):
        raise SystemExit("refused: this run is adopted already")
    for part in ("vectors", "rankings", "queries"):
        os.makedirs(os.path.join(ours, part), mode=0o700, exist_ok=True)
    for name in LINKED:
        link(os.path.join(theirs, name), os.path.join(ours, name))
    for name in sorted(os.listdir(os.path.join(theirs, "queries"))):
        link(os.path.join(theirs, "queries", name), os.path.join(ours, "queries", name))
    models = sorted(os.listdir(os.path.join(theirs, "vectors")))
    for model in models:
        link(os.path.join(theirs, "vectors", model), os.path.join(ours, "vectors", model))
    rankings = {}
    for name in sorted(os.listdir(os.path.join(theirs, "rankings"))):
        os.makedirs(os.path.join(ours, "rankings", name), mode=0o700, exist_ok=True)
        files = sorted(os.listdir(os.path.join(theirs, "rankings", name)))
        for file_name in files:
            shutil.copyfile(os.path.join(theirs, "rankings", name, file_name), os.path.join(ours, "rankings", name, file_name))
        rankings[name] = len(files)
    os.makedirs(os.path.join(student, "judge"), mode=0o700, exist_ok=True)
    grades = 0
    if not os.path.exists(os.path.join(student, "judge", "grades.jsonl")):
        for name in ("grades.jsonl", "exports.json"):
            shutil.copyfile(os.path.join(data, "judge", name), os.path.join(student, "judge", name))
    grades = len(store.read_lines(os.path.join(student, "judge", "grades.jsonl")))
    if store.read_json(os.path.join(student, "judge", "exports.json")) != store.read_json(os.path.join(ours, "prepare.json"))["exports"]:
        raise SystemExit("refused: the store of grades was made on other exports than this run's")
    record = {"run": arguments.run, "of": theirs, "models": models, "ranking_files": rankings, "grades_in_the_copied_store": grades}
    store.write_json(os.path.join(ours, "adopted.json"), record)
    print(json.dumps(record))


def reserved_places(student, sessions):
    """({place: kind} of the corpus's sessions of families none of whose sessions was trained on, the kinds being
    "reserved family" and "other family without a training session"; the count of sessions without a family)."""
    listed = store.read_json(os.path.join(student, "chronicle", "list.json"))
    kept = store.read_json(os.path.join(student, "chronicle", "kept.json"))
    trained = {entry["family"] for entry in kept["sessions"].values()}
    reserved_families = set(listed["reserved_families"])
    if trained & reserved_families:
        raise SystemExit("refused: a reserved family has a training session")
    places, without_family = {}, 0
    for session in sessions:
        family = listed["family_of_corpus_producer"].get(session["group"])
        if family is None:
            without_family += 1
        elif family in reserved_families:
            places[session["place"]] = "reserved family"
        elif family not in trained:
            places[session["place"]] = "other family without a training session"
    return places, without_family


def reserved(arguments):
    student = store.require_data_dir(arguments.student_dir)
    source, target = os.path.join(student, "runs", arguments.run), os.path.join(student, "runs", arguments.to)
    if os.path.exists(os.path.join(target, "reserve.json")):
        raise SystemExit("refused: this reserved run exists")
    sessions = store.required_lines(os.path.join(source, "chronicle", "sessions.jsonl"))
    places, without_family = reserved_places(student, sessions)
    # Every table is read before anything is written: a table that is not there is not a slice without queries.
    tables = {name: store.required_lines(os.path.join(source, "queries", name + ".jsonl")) for name in arguments.slices.split(",")}
    os.makedirs(os.path.join(target, "queries"), mode=0o700, exist_ok=True)
    for name in LINKED:
        link(os.path.join(source, name), os.path.join(target, name))
    record = {"run": arguments.to, "of": arguments.run, "corpus_sessions": len(sessions), "corpus_sessions_without_a_family": without_family,
              "reserved_corpus": {kind: {"sessions": sum(1 for value in places.values() if value == kind),
                                         "pieces": sum(session["pieces"] for session in sessions if places.get(session["place"]) == kind)}
                                  for kind in ("reserved family", "other family without a training session")}, "slices": {}}
    for name, queries in tables.items():
        if name == "H":
            out = queries
        elif name == "S":
            everything = sorted(places)
            rows = [row for row, query in enumerate(queries) if query["target_place"] in places]
            out = [dict(queries[row], candidates=everything) for row in rows]
            store.write_json(os.path.join(target, "queries", "S.rows.json"), rows)
        else:
            out = []
            for query in queries:
                candidates = [place for place in query["candidates"] if place in places]
                out.append(dict(query, candidates=candidates, scored=len(candidates) >= benchmark_eval.MIN_CANDIDATES))
        store.write_lines(os.path.join(target, "queries", name + ".jsonl"), out)
        record["slices"][name] = {"queries": len(out), "scored": sum(1 for query in out if query["scored"]), "queries_of_the_whole_run": len(queries),
                                  "scored_in_the_whole_run": sum(1 for query in queries if query["scored"])}
    store.write_json(os.path.join(target, "reserve.json"), record)
    print(json.dumps(record, indent=1))


def vectors(arguments):
    import numpy
    student = store.require_data_dir(arguments.student_dir)
    source = os.path.join(student, "runs", arguments.run, "vectors", arguments.model)
    target = os.path.join(student, "runs", arguments.to, "vectors", arguments.model)
    os.makedirs(os.path.join(target, "queries"), mode=0o700, exist_ok=True)
    for corpus in ("chronicle", "haystack"):
        if os.path.exists(os.path.join(source, corpus)):
            link(os.path.realpath(os.path.join(source, corpus)), os.path.join(target, corpus))
    done = {}
    for name in arguments.slices.split(","):
        whole = os.path.join(os.path.realpath(os.path.join(source, "queries")), name + ".f16.npy")
        if name != "S":
            link(whole, os.path.join(target, "queries", name + ".f16.npy"))
            done[name] = "linked"
            continue
        rows = store.read_json(os.path.join(student, "runs", arguments.to, "queries", "S.rows.json"))
        stored = numpy.load(whole, mmap_mode="r")
        if stored.shape[0] != len(store.read_lines(os.path.join(student, "runs", arguments.run, "queries", "S.jsonl"))):
            raise SystemExit("refused: the whole run's vectors of S are not one a line of its table")
        numpy.save(os.path.join(target, "queries", "S.f16.npy"), numpy.ascontiguousarray(stored[numpy.asarray(rows, dtype=numpy.int64)]))
        done[name] = len(rows)
    print(json.dumps({"model": arguments.model, "run": arguments.to, "slices": done}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("adopt")
    one.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--run", required=True)
    two = commands.add_parser("reserved")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--run", required=True, help="an adopted run")
    two.add_argument("--to", required=True, help="the name of the reserved run")
    two.add_argument("--slices", required=True, help="comma-separated, of R,T,H,S")
    three = commands.add_parser("vectors")
    three.add_argument("--student-dir", required=True)
    three.add_argument("--run", required=True)
    three.add_argument("--to", required=True)
    three.add_argument("--model", required=True)
    three.add_argument("--slices", required=True)
    arguments = parser.parse_args()
    {"adopt": adopt, "reserved": reserved, "vectors": vectors}[arguments.command](arguments)


if __name__ == "__main__":
    main()

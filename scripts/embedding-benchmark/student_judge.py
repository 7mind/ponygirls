#!/usr/bin/env python3
"""A store of grades of its own for each judge model (the coordinator's word on a second judge, 2026-12-05). The
harness keys a grade by the prompt, the query and the piece, not by the model that gave it, and keeps one store a
data directory. So each judge gets a view: <student-dir>/judges/<key>/, a data directory of the harness with its
own judge/ (grades, exports, runs) and, per run, a run by links (tables, queries, vectors, rankings, pool) with
results of its own. The key is the model directory's name and a digest of the harness's identity of it
(local_llm.identity): a second grading of the same pairs neither overwrites nor mixes with the first. judge.py and
measure.py are used with --data-dir <the view>. A store is of a judge, not of a run: every run of a view finds the
grades any other run of it got.

    key    prints the key of a model directory.
    freeze makes a frozen run, <student-dir>/judges/frozen-runs/<to>/, of a run directory (--from) as it is now:
           its rankings and its pool by copies, the rest (tables, queries, vectors, prepare.json) by links, and
           frozen.json with the SHA-256 of every copied file. A run whose pool grows by later arms (pool.py is
           the union of the ranking files that exist) is so graded and measured by several judges over the same
           arms and pairs. Refused when the frozen run exists.
    view   makes the view of a judge for a run (once a run; the judge's directory once): the run directory --from
           (a run of the unit, <student-dir>/runs/<name>, or a frozen run) under the name --run. A frozen run is
           linked only when its copied files are those of its list. The view of the judge that
           made the benchmark's grades (every run of <data-dir>/judge/runs.jsonl names its identity) starts from
           the unit's copy of the benchmark's store (<student-dir>/judge/); any other judge's store starts empty.
    options
           gives the judge of a view its loading options (local_llm: what the engine needs to load and run that
           model, not what it is asked): <view>/options.json, a checked copy of --file. Options that differ from
           the view's replace them only while the judge's store holds no grade: the grades of a store are of one
           way of loading the model.
    grade  grades the pooled pairs of a run into the judge's own store: judge.py's main on the view, with the
           view's options. Refused when the view is of another model than --model-dir or has no options, or when
           the run is a frozen one whose copied files are not those of its list. Needs vLLM and the GPUs the
           options ask for.
    same   counts the pairs that are both in the judge's own store and in the benchmark's store, and how many of
           them have the same grade: of all such pairs, and of those that each store got for itself after the
           unit's copy was made (the benchmark's store grows by other units' runs; nothing is merged).

A judge model's own loading options (an engine's tokenizer mode for a model family, for one) have their place
beside its identity, <view>/options.json: written by `options`, read by `grade`, and held by each record of the
judge's runs (judge/runs.jsonl). The options of the judges the campaign uses are in judge-options/ beside this
file, by the model directory's name.

Standard output holds names, digests and counts.
"""

import argparse
import hashlib
import json
import os
import shutil
import sys
import time

import local_llm
import store

SHARED = ("chronicle", "haystack", "queries", "vectors", "rankings", "pool", "prepare.json")
# What a frozen run holds by copies: what a later arm of the run it is of would change.
COPIED = ("rankings", "pool")
FROZEN_RUNS = "frozen-runs"
FROZEN_LIST = "frozen.json"


def judge_key(identity):
    """The name of a judge's store: the model directory's name and a digest of the harness's identity of it."""
    digest = hashlib.sha256(json.dumps(identity, sort_keys=True).encode("utf-8")).hexdigest()[:12]
    return "%s-%s" % (identity["directory_name"], digest)


def view_of(student, key):
    return os.path.join(student, "judges", key)


def checked_view(student, model_dir):
    """The view of the judge a model directory is, refused when there is none or when it is of another model."""
    identity = local_llm.identity(model_dir)
    view = view_of(student, judge_key(identity))
    path = os.path.join(view, "identity.json")
    if not os.path.exists(path) or store.read_json(path) != identity:
        raise SystemExit("refused: no view of this judge model (make it with `view`)")
    return view


def sha256_of(path):
    with open(path, "rb") as handle:
        return hashlib.sha256(handle.read()).hexdigest()


def files_below(directory, names):
    """The files below the entries `names` of a directory, as paths relative to it, in order."""
    found = []
    for name in names:
        for parent, _, files in os.walk(os.path.join(directory, name)):
            found.extend(os.path.relpath(os.path.join(parent, file_name), directory) for file_name in files)
    return sorted(found)


def checked_frozen(directory):
    """Refuses a frozen run whose copied files are not exactly those of its list, each with its SHA-256."""
    listed = store.read_json(os.path.join(directory, FROZEN_LIST))["copied"]
    if files_below(directory, COPIED) != sorted(listed) or any(sha256_of(os.path.join(directory, path)) != digest for path, digest in listed.items()):
        raise SystemExit("refused: the frozen run %s does not hold the files of its list" % directory)


def freeze(arguments):
    student = store.require_data_dir(arguments.student_dir)
    source, target = os.path.abspath(arguments.base), os.path.join(student, "judges", FROZEN_RUNS, arguments.to)
    if any(not os.path.exists(os.path.join(source, name)) for name in SHARED):
        raise SystemExit("refused: %s is not a run with its rankings and its pool" % source)
    if os.path.lexists(target):
        raise SystemExit("refused: the frozen run %s exists" % arguments.to)
    os.makedirs(os.path.join(student, "judges", FROZEN_RUNS), mode=0o700, exist_ok=True)
    os.makedirs(target, mode=0o700)
    for name in COPIED:
        os.makedirs(os.path.join(target, name), mode=0o700)
    copied = {}
    for path in files_below(source, COPIED):
        os.makedirs(os.path.dirname(os.path.join(target, path)), mode=0o700, exist_ok=True)
        shutil.copyfile(os.path.join(source, path), os.path.join(target, path))
        copied[path] = sha256_of(os.path.join(target, path))
    # A file that changed while it was copied, or that reads back otherwise than it was written, is no frozen file.
    if files_below(source, COPIED) != sorted(copied) or any(sha256_of(os.path.join(source, path)) != digest for path, digest in copied.items()):
        raise SystemExit("refused: the run changed while it was copied; remove %s and freeze again" % target)
    linked = [name for name in SHARED if name not in COPIED]
    for name in linked:
        os.symlink(os.path.join(source, name), os.path.join(target, name))
    record = {"run": arguments.to, "of": source, "frozen_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "linked": linked,
              "ranking_files": {name: len(os.listdir(os.path.join(target, "rankings", name))) for name in sorted(os.listdir(os.path.join(target, "rankings")))},
              "pool_pairs": {name[:-len(".jsonl")]: len(store.read_lines(os.path.join(target, "pool", name))) for name in sorted(os.listdir(os.path.join(target, "pool"))) if name.endswith(".jsonl")},
              "copied": copied}
    store.write_json(os.path.join(target, FROZEN_LIST), record)
    print(json.dumps(dict({key: value for key, value in record.items() if key != "copied"}, copied_files=len(copied))))


def view(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    identity = local_llm.identity(arguments.model_dir)
    key = judge_key(identity)
    directory = view_of(student, key)
    seeded = None
    if not os.path.exists(os.path.join(directory, "identity.json")):
        os.makedirs(os.path.join(directory, "judge"), mode=0o700, exist_ok=True)
        os.makedirs(os.path.join(directory, "runs"), mode=0o700, exist_ok=True)
        os.chmod(directory, 0o700)
        earlier = store.read_lines(os.path.join(data, "judge", "runs.jsonl"))
        if earlier and all(run["model"] == identity for run in earlier):
            for name in ("grades.jsonl", "exports.json"):
                shutil.copyfile(os.path.join(student, "judge", name), os.path.join(directory, "judge", name))
            seeded = len(store.read_lines(os.path.join(directory, "judge", "grades.jsonl")))
        store.write_json(os.path.join(directory, "identity.json"), identity)
    elif store.read_json(os.path.join(directory, "identity.json")) != identity:
        raise SystemExit("refused: the view %s is of another model" % key)
    base, target = os.path.abspath(arguments.base), os.path.join(directory, "runs", arguments.run)
    if any(not os.path.exists(os.path.join(base, name)) for name in SHARED):
        raise SystemExit("refused: %s is not a run with its rankings and its pool" % base)
    if os.path.exists(os.path.join(base, FROZEN_LIST)):
        checked_frozen(base)
    os.makedirs(target, mode=0o700, exist_ok=True)
    for name in SHARED:
        link = os.path.join(target, name)
        if not os.path.lexists(link):
            os.symlink(os.path.join(base, name), link)
        elif not os.path.islink(link) or os.readlink(link) != os.path.join(base, name):
            raise SystemExit("refused: %s is not the link this view needs" % link)
    print(json.dumps({"judge": key, "run": arguments.run, "grades_the_store_started_from": seeded,
                      "grades_in_the_store": len(store.read_lines(os.path.join(directory, "judge", "grades.jsonl")))}))


def same_grades(ours, theirs, copied):
    """How the grades of two stores agree. `ours`, `theirs`: the stores' lines in their order; `copied`: how many
    first lines of ours were copied from theirs. Returns counts over the pairs (prompt, query, piece) in both, and
    over those of them that neither store has from the other (ours after the copy, theirs after the same lines)."""
    def keyed(lines):
        return {(line["prompt"], line["query_id"], line["piece_id"]): line["grade"] for line in lines}
    mine, other = keyed(ours), keyed(theirs)
    both = set(mine) & set(other)
    own = set(keyed(ours[copied:])) & set(keyed(theirs[copied:]))
    return {"pairs_in_our_store": len(mine), "pairs_in_the_benchmark_s_store": len(other), "pairs_in_both": len(both),
            "of_them_with_the_same_grade": sum(1 for key in both if mine[key] == other[key]),
            "pairs_each_store_graded_for_itself": len(own), "of_those_with_the_same_grade": sum(1 for key in own if mine[key] == other[key])}


def same(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    directory = checked_view(student, arguments.model_dir)
    copied = store.read_lines(os.path.join(student, "judge", "grades.jsonl"))
    ours = store.read_lines(os.path.join(directory, "judge", "grades.jsonl"))
    theirs = store.read_lines(os.path.join(data, "judge", "grades.jsonl"))
    if ours[:len(copied)] != copied or theirs[:len(copied)] != copied:
        raise SystemExit("refused: a store does not begin with the lines the unit copied")
    print(json.dumps(dict(same_grades(ours, theirs, len(copied)), lines_copied=len(copied))))


def options_path(directory):
    return os.path.join(directory, "options.json")


def options(arguments):
    student = store.require_data_dir(arguments.student_dir)
    directory = checked_view(student, arguments.model_dir)
    wanted = local_llm.read_options(arguments.file)
    path = options_path(directory)
    grades = len(store.read_lines(os.path.join(directory, "judge", "grades.jsonl")))
    had = os.path.exists(path)
    if had and store.read_json(path) != wanted and grades:
        raise SystemExit("refused: the view has other options, and its store holds %d grades made with them" % grades)
    if not had or store.read_json(path) != wanted:
        store.write_json(path, wanted)
    print(json.dumps({"judge": os.path.basename(directory), "options": wanted, "the_view_had_options": had, "grades_in_the_store": grades}))


def grade(arguments):
    import judge
    student = store.require_data_dir(arguments.student_dir)
    directory = checked_view(student, arguments.model_dir)
    if not os.path.isdir(os.path.join(directory, "runs", arguments.run)):
        raise SystemExit("refused: the judge's view has no run %s" % arguments.run)
    if not os.path.exists(options_path(directory)):
        raise SystemExit("refused: the judge's view has no loading options (give them with `options`)")
    base = os.path.dirname(os.readlink(os.path.join(directory, "runs", arguments.run, "pool")))
    if os.path.exists(os.path.join(base, FROZEN_LIST)):
        checked_frozen(base)
    sys.argv = ["judge.py", "--data-dir", directory, "--run", arguments.run, "--slices", arguments.slices, "--model-dir", arguments.model_dir,
                "--options", options_path(directory)]
    judge.main()


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("key")
    one.add_argument("--model-dir", required=True)
    two = commands.add_parser("view")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory (who made its grades)")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--run", required=True, help="the name of the run in the view")
    two.add_argument("--from", dest="base", required=True, help="the run directory the view's run is of: a run of the unit or a frozen run")
    two.add_argument("--model-dir", required=True)
    three = commands.add_parser("grade")
    three.add_argument("--student-dir", required=True)
    three.add_argument("--run", required=True)
    three.add_argument("--slices", required=True)
    three.add_argument("--model-dir", required=True)
    four = commands.add_parser("same")
    four.add_argument("--data-dir", required=True)
    four.add_argument("--student-dir", required=True)
    four.add_argument("--model-dir", required=True)
    five = commands.add_parser("options")
    five.add_argument("--student-dir", required=True)
    five.add_argument("--model-dir", required=True)
    five.add_argument("--file", required=True, help="the file of the judge model's loading options")
    six = commands.add_parser("freeze")
    six.add_argument("--student-dir", required=True)
    six.add_argument("--from", dest="base", required=True, help="the run directory to freeze")
    six.add_argument("--to", required=True, help="the name of the frozen run")
    arguments = parser.parse_args()
    if arguments.command == "key":
        print(judge_key(local_llm.identity(arguments.model_dir)))
    else:
        {"view": view, "grade": grade, "same": same, "options": options, "freeze": freeze}[arguments.command](arguments)


if __name__ == "__main__":
    main()

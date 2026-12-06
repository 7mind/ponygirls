#!/usr/bin/env python3
"""The writers of the final test's stores of grades (the student unit; the plan's 12.8 and 12.9 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md). A judge's store says of an answer which pair
it is of, not who gave it, and the store's own log counts answers without saying which they are: one judge's
answers standing in another judge's store pass a count. So every grading and every re-asking that the final run's
launcher (student-env/stage3_jobs.py) starts goes through here, and writes into the final run's own record what it
appended to the store: the bytes' place in the store's file and their SHA-256, under the judge whose model wrote
them. student_rule.py final admits a store only if its answers of pooled pairs are those bytes (student_rule.bound).
Unit J2's tools (judge_parts.py, judge.py, student_judge.py) are called as they are.

    grade   one part of a judge's grading of a run (judge_parts.py grade, one or two GPUs), then this script's
            record of the grading beside the part (<part>.written.json): the SHA-256 of the part's answers and of
            the record that unit J2's tool wrote beside them (<part>.json), the model and its loading options.
    merge   the parts appended to the judge's store whole, with the store's record (judge_parts.py merge). A part
            is merged only with the record of the grading that wrote it (checked_part): its answers, the record
            of unit J2's tool beside it and this script's record must be the files of one grading, and that
            grading's model and loading options the store's. What the store's file gained must be exactly the
            parts' answers; the gain's place and digest go into the final run's record.
    again   the pairs without a grade asked again (student_regrade.py again); what the store's file gained goes
            into the final run's record with, for each answer, its pair and the number of its request.

A merge and a re-asking claim the judge's store while they read and append to it (store.claim): two of them never
run on one store side by side.

The record is <student-dir>/final/appended/<the judge's key>.jsonl, one line a merge or a re-asking: the judge's
key, its model's identity and loading options, the run, the kind, the bytes [start, end) of the store's file and
their SHA-256, and nothing else (a record is a function of the store's bytes and of the job). The store is
appended to and never rewritten, so a later append leaves an earlier record true.
Standard output holds names, digests and counts.
"""

import argparse
import hashlib
import json
import os

import local_llm
import store
import student_judge
import student_regrade

GRADING, AGAIN = "grading", "again"


def record_path(student, key):
    """The final run's record of what its jobs appended to the store of the judge with this key."""
    return os.path.join(student, "final", "appended", key + ".jsonl")


def store_path(view):
    return os.path.join(view, "judge", "grades.jsonl")


def whole_size(path):
    """The size of a store's file, which must end with the end of a line: a line that was cut off is a write that
    was stopped, and nothing is appended behind it unseen. A file that is not there has size 0."""
    if not os.path.exists(path):
        return 0
    size = os.path.getsize(path)
    if size:
        with open(path, "rb") as handle:
            handle.seek(size - 1)
            if handle.read(1) != b"\n":
                raise SystemExit("refused: %s does not end with the end of a line" % path)
    return size


def gained(path, start):
    """The bytes a store's file gained behind `start`."""
    with open(path, "rb") as handle:
        handle.seek(start)
        return handle.read()


def write_record(student, view, model_dir, run, kind, start, data, more):
    """Appends to the final run's record what one job appended to a judge's store: `data`, the bytes behind `start`."""
    identity = local_llm.identity(model_dir)
    key = student_judge.judge_key(identity)
    record = dict({"judge": key, "model": identity, "options": local_llm.read_options(student_judge.options_path(view)), "run": run, "kind": kind, "start": start, "end": start + len(data),
                   "sha256": hashlib.sha256(data).hexdigest(), "lines": data.count(b"\n")}, **more)
    path = record_path(student, key)
    os.makedirs(os.path.dirname(path), mode=0o700, exist_ok=True)
    store.append_line(path, record)
    return record


def written_path(part):
    return part + ".written.json"


def of_the_store(view, model, options):
    """Whether a model and its loading options are a store's, as unit J2's judge.checked_judge compares a writer
    with a store: with the view's identity.json and options.json and with every record of the store's log. That
    function refuses and has no other answer, so its refusal is the answer here."""
    import judge
    try:
        judge.checked_judge(view, model, options)
    except SystemExit:
        return False
    return True


def checked_part(view, run, part, place, count):
    """This script's record of the grading that wrote a part (<part>.written.json), after what a part must pass to
    be merged as part `place` of `count` of a grading of `run`. A part has three files: its answers, the record of
    unit J2's tool beside them (<part>.json, from which judge_parts.py merge takes the model and the options that
    it writes into the store's log) and this script's record. They are merged only as the files of one grading
    of this store:

    1. the part's bytes are those that its grading wrote;
    2. the record beside it is the one that grading wrote (its SHA-256, taken when the part was graded);
    3. the model and the loading options that the grading recorded are the store's (of_the_store).

    Without the second and the third, the answers of a grading by other loading options were appended under the
    store's identity and options: the record of unit J2's tool from another grading of the same part stood
    beside them, and nothing compared it or the recorded options (the reviewer's second check, Y1). A refusal
    names the part and which of these failed; nothing is appended then, because every part is checked before the
    first is merged."""
    written = store.required_json(written_path(part))

    def refuse(what):
        raise SystemExit("refused: %s is not merged: %s" % (part, what))
    if (written["run"], written["part"], written["of"]) != (run, place, count):
        refuse("it is not part %d of %d of a grading of run %s" % (place, count, run))
    if written["sha256"] != student_judge.sha256_of(part):
        refuse("its bytes are not those that its grading wrote")
    if written["record_sha256"] != student_judge.sha256_of(part + ".json"):
        refuse("the record beside it, %s.json, is not the one that its grading wrote" % part)
    if not of_the_store(view, written["model"], written["options"]):
        refuse("the model or the loading options of its grading are not the store's")
    return written


def grade(arguments):
    import judge_parts
    student = store.require_data_dir(arguments.student_dir)
    view = student_judge.checked_view(student, arguments.model_dir)
    judge_parts.grade(argparse.Namespace(data_dir=view, run=arguments.run, slices=arguments.slices, model_dir=arguments.model_dir, options=arguments.options, part=arguments.part,
                                         of=arguments.of, out=arguments.out))
    identity = local_llm.identity(arguments.model_dir)
    written = {"sha256": student_judge.sha256_of(arguments.out), "bytes": os.path.getsize(arguments.out), "record_sha256": student_judge.sha256_of(arguments.out + ".json"),
               "judge": student_judge.judge_key(identity), "model": identity, "options": local_llm.read_options(arguments.options), "run": arguments.run, "part": arguments.part,
               "of": arguments.of}
    store.write_json(written_path(arguments.out), written)
    print(json.dumps({name: written[name] for name in ("judge", "run", "part", "of", "bytes", "sha256")}))


def merge(arguments):
    import judge_parts
    student = store.require_data_dir(arguments.student_dir)
    view = student_judge.checked_view(student, arguments.model_dir)
    identity = local_llm.identity(arguments.model_dir)
    files = arguments.parts.split(",")
    parts = [{"part": place, "sha256": checked_part(view, arguments.run, part, place, len(files))["sha256"]} for place, part in enumerate(files, start=1)]
    path = store_path(view)
    expected = "".join(json.dumps(line) + "\n" for line in judge_parts.interleaved([store.required_lines(part) for part in files])).encode("ascii")
    # The store is claimed from before its size is read until what it gained is recorded: nothing else appends
    # between, and the records of a store are in the order of its bytes.
    store.claim(student_regrade.store_claim(view), "the merge of a grading of run %s" % arguments.run)
    try:
        start = whole_size(path)
        judge_parts.merge(argparse.Namespace(data_dir=view, run=arguments.run, slices=arguments.slices, parts=arguments.parts))
        data = gained(path, start)
        if data != expected:
            raise SystemExit("refused: what the store of %s gained is not the parts' answers; nothing is recorded of it" % student_judge.judge_key(identity))
        record = write_record(student, view, arguments.model_dir, arguments.run, GRADING, start, data, {"parts": parts})
    finally:
        store.release(student_regrade.store_claim(view))
    print(json.dumps({name: record[name] for name in ("judge", "run", "kind", "start", "end", "lines", "sha256")}))


def again(arguments):
    student = store.require_data_dir(arguments.student_dir)
    view = student_judge.checked_view(student, arguments.model_dir)
    path = store_path(view)
    # The store is claimed from before its size is read until what it gained is recorded, as in a merge.
    store.claim(student_regrade.store_claim(view), "asking again for run %s" % arguments.run)
    try:
        start = whole_size(path)
        print(json.dumps(student_regrade.asked_under_the_claim(view, arguments.model_dir, arguments.run, arguments.slices)))
        data = gained(path, start)
        requests = [[line["query_id"], line["piece_id"], line["attempt"]] for line in (json.loads(raw) for raw in data.splitlines())]
        record = write_record(student, view, arguments.model_dir, arguments.run, AGAIN, start, data, {"requests": requests})
    finally:
        store.release(student_regrade.store_claim(view))
    print(json.dumps({name: record[name] for name in ("judge", "run", "kind", "start", "end", "lines", "sha256")}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    steps = {"grade": grade, "merge": merge, "again": again}
    for name in steps:
        step = commands.add_parser(name)
        step.add_argument("--student-dir", required=True)
        step.add_argument("--model-dir", required=True)
        step.add_argument("--run", required=True)
        step.add_argument("--slices", required=True)
        if name == "grade":
            step.add_argument("--options", required=True, help="the file of the judge model's loading options")
            step.add_argument("--part", required=True, type=int)
            step.add_argument("--of", required=True, type=int)
            step.add_argument("--out", required=True, help="the file of the part's answers")
        if name == "merge":
            step.add_argument("--parts", required=True, help="the files of the parts 1 to n, comma-separated, in that order")
    arguments = parser.parse_args()
    steps[arguments.command](arguments)


if __name__ == "__main__":
    main()

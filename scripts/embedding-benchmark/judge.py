#!/usr/bin/env python3
"""Grades the pooled pairs of a run with the local judge and appends the grades to <data-dir>/judge/grades.jsonl,
the one store of grades of all runs: a pair (query, piece) is graded once under a prompt and never again; a pair
that is in the store is not sent to the model. An answer without a grade is stored as such (grade null) and counted.

The store holds grades of one prompt only: a store with grades of another prompt is refused. It is also bound to
one export of the corpora (judge/exports.json, written with the first grade): a grade is found again by the key of
its piece, which for a Haystack chunk holds nothing of the content, so a run made of another export is refused.

The judge model is loaded by its loading options (--options, a file: local_llm), which the record of the run holds
beside the model's identity. A writer whose model or options are not those the directory and the store's log name
is refused (checked_judge, which also says what that check does not cover: grades that reached a store without a
record in its log). What the judge is asked and how its answer is read are no options: the prompt, the sampling and
the parsing of benchmark_eval, the same for every judge.

Needs vLLM and the GPUs the options ask for (never GPU 0 of this host). Everything written is private.
"""

import argparse
import json
import os
import time

import benchmark_eval
import local_llm
import store

BATCH = 2000


def checked_store(data, run, earlier):
    """The identity of the judge's prompt, after the checks a store of grades must pass before a pair of a run is
    graded into it: it holds grades of this prompt only, and it is bound to the exports the run was made on (the
    binding is written with the first grading). `earlier`: the store's lines."""
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    exports = store.read_json(os.path.join(run, "prepare.json"))["exports"]
    exports_path = os.path.join(data, "judge", "exports.json")
    if any(line["prompt"] != prompt for line in earlier):
        raise SystemExit("refused: the store holds grades of another prompt")
    if not earlier and not os.path.exists(exports_path):
        store.write_json(exports_path, exports)
    if not os.path.exists(exports_path) or store.read_json(exports_path) != exports:
        raise SystemExit("refused: the store of grades was made on other exports than this run's")
    return prompt


def checked_judge(data, identity, options):
    """Refuses a writer of a store of grades when the directory or the store's log names another model or other
    loading options than the writer's. These writers pass it before they append: this script's grading,
    judge_parts.py's parts and their merge, student_regrade.py's further answers. A store's readers see a pair's
    grade, not who gave it. `identity`, `options`: the writer's model (local_llm.identity) and loading options.
    They are compared with what the directory says already, and nothing is written:

    - a judge's view (a directory with identity.json: student_judge.py) names its model there and its loading
      options in options.json, without which it takes no grade;
    - every record of the store's own log, judge/runs.jsonl, names the model that graded and, since judges have
      loading options, the options. A record without options is of the plain loading (local_llm.PLAIN_OPTIONS):
      before the member existed the harness loaded every model so and no other way. An option that a record
      does not hold did not exist when it was written and was not stated.

    An empty store in a directory that is no view is bound by the record of its first grading, as it is bound to
    its exports.

    What this does not cover: grades that reached a store without a record in its log are compared with nothing,
    so it is not a fact of every store that it holds the grades of one model loaded one way. Two writers put
    grades into a store so. student_judge.py view seeds a new view of the first judge with the unit's copy of the
    benchmark's grades and writes the identity, no options and no log: such a view takes its first loading
    options unchecked (student_judge.py options refuses other options only where an options file exists), and a
    later grading by those options is appended to grades of the plain loading. student_runs.py adopt copies the
    benchmark's grades and exports without the log: the copy is no view and has no log, so this check accepts
    any model for it."""
    def refuse(what):
        raise SystemExit("refused: the store of grades %s is of %s than this writer's" % (data, what))
    said = []
    if os.path.exists(os.path.join(data, "identity.json")):
        if not os.path.exists(os.path.join(data, "options.json")):
            raise SystemExit("refused: the judge's view %s has no loading options" % data)
        said.append((store.read_json(os.path.join(data, "identity.json")), store.read_json(os.path.join(data, "options.json"))))
    for record in store.read_lines(os.path.join(data, "judge", "runs.jsonl")):
        said.append((record["model"], record["options"] if "options" in record else local_llm.PLAIN_OPTIONS))
    for model, loaded in said:
        if model != identity:
            refuse("another model")
        if {name: loaded.get(name) for name in local_llm.OPTION_KEYS} != options:
            refuse("other loading options")


def lacking(run, slices, earlier):
    """(how many pairs the store holds an answer for, the pooled pairs of the slices of a run that it holds none
    for: each once, in the pool's order)."""
    graded = {(line["query_id"], line["piece_id"]) for line in earlier}
    todo, seen = [], set()
    for name in slices:
        for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl")):
            key = (pair["query_id"], pair["piece_id"])
            if key not in graded and key not in seen:
                seen.add(key)
                todo.append(pair)
    return len(graded), todo


def grade_into(model, pairs, grades, prompt):
    """Asks the judge the pairs in batches and appends each answer to the open file `grades`, flushed to the disk
    after every batch. Returns the number of answers without a grade."""
    without = 0
    for start in range(0, len(pairs), BATCH):
        batch = pairs[start:start + BATCH]
        answers = model.answers([benchmark_eval.judge_message(pair["query"], pair["passage"], pair["summary"]) for pair in batch], benchmark_eval.JUDGE_SAMPLING)
        for pair, answer in zip(batch, answers):
            grade = benchmark_eval.parse_grade(answer)
            without += 1 if grade is None else 0
            grades.write(json.dumps({"prompt": prompt, "query_id": pair["query_id"], "piece_id": pair["piece_id"], "grade": grade, "answer": answer}) + "\n")
        grades.flush()
        os.fsync(grades.fileno())
        print("graded %d of %d" % (start + len(batch), len(pairs)), flush=True)
    return without


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--slices", required=True)
    parser.add_argument("--model-dir", required=True)
    parser.add_argument("--options", required=True, help="the file of the judge model's loading options")
    arguments = parser.parse_args()
    options = local_llm.read_options(arguments.options)
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", arguments.run)
    checked_judge(data, local_llm.identity(arguments.model_dir), options)
    os.makedirs(os.path.join(data, "judge"), mode=0o700, exist_ok=True)
    earlier, grades = store.open_appended(os.path.join(data, "judge", "grades.jsonl"))
    prompt = checked_store(data, run, earlier)
    graded, todo = lacking(run, arguments.slices.split(","), earlier)
    started = time.monotonic()
    record = {"run": arguments.run, "slices": arguments.slices, "prompt": prompt, "sampling": benchmark_eval.JUDGE_SAMPLING,
              "model": local_llm.identity(arguments.model_dir), "options": options, "pairs_already_graded": graded, "pairs_sent": len(todo), "answers_without_grade": 0}
    if todo:
        model = local_llm.LocalModel(arguments.model_dir, options)
        record["vllm"] = model.version
        record["load_seconds"] = round(time.monotonic() - started, 1)
        started = time.monotonic()
        with grades:
            record["answers_without_grade"] = grade_into(model, todo, grades, prompt)
    else:
        grades.close()
    record["grade_seconds"] = round(time.monotonic() - started, 1)
    store.append_line(os.path.join(data, "judge", "runs.jsonl"), record)
    print(json.dumps(record))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""A7, when a judge's answer holds no grade. The harness asks a pair once and keeps an answer without a grade as
such; this asks such a pair again, a bounded number of times, with the judge's prompt and sampling unchanged, and
appends every answer to the judge's own store (the store keeps the earlier answers; its readers take a pair's last
line). A pair that has a grade is never asked again.

    again    asks the pooled pairs of a run whose last stored answer holds no grade, at most --attempts times each
             (counted over every call: a pair of two runs' pools is not asked more often for that),
             and stops asking a pair at its first answer with a grade. The model is loaded by the loading options
             of the judge's view, as for its grading. Needs vLLM and the GPUs the options ask for.
    figures  for a run in which a pair still has no grade: measures the run in scratch copies of the judge's view
             with every such pair's grade set to each of 0, 1, 2 and 3 in turn (one pair: four measures; the script
             refuses more than --most pairs), and writes which values of the measures are the same under every
             grade. A figure that is the same under every grade does not depend on the missing grade; a figure that
             is not is named. Nothing of the judge's store is written.

Standard output holds counts and names of arms, never a text.
"""

import argparse
import itertools
import json
import os
import shutil
import subprocess
import sys
import time

import benchmark_eval
import store
import student_judge

GRADES = (0, 1, 2, 3)


def without_grade(lines, prompt):
    """The pairs (query id, piece id) whose last line under the prompt holds no grade, in the order of that line."""
    last = {}
    for line in lines:
        if line["prompt"] == prompt:
            last[(line["query_id"], line["piece_id"])] = line["grade"]
    return [key for key, grade in last.items() if grade is None]


def answers_of(lines, prompt):
    """{pair: how many answers the store holds for it under the prompt} (the first and every further one)."""
    counts = {}
    for line in lines:
        if line["prompt"] == prompt:
            key = (line["query_id"], line["piece_id"])
            counts[key] = counts.get(key, 0) + 1
    return counts


def pooled(run, slices):
    """{(query id, piece id): the pool's line} over the slices of a run."""
    return {(pair["query_id"], pair["piece_id"]): pair for name in slices for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl"))}


def again(arguments):
    import judge
    import local_llm
    student = store.require_data_dir(arguments.student_dir)
    view = student_judge.checked_view(student, arguments.model_dir)
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    path = os.path.join(view, "judge", "grades.jsonl")
    pool = pooled(os.path.join(view, "runs", arguments.run), arguments.slices.split(","))
    lines = store.read_lines(path)
    asked = answers_of(lines, prompt)
    # A pair has one first answer and at most --attempts further ones, however many calls ask it.
    todo = [key for key in without_grade(lines, prompt) if key in pool and asked[key] <= arguments.attempts]
    if not os.path.exists(student_judge.options_path(view)):
        raise SystemExit("refused: the judge's view has no loading options (give them with student_judge.py options)")
    options = local_llm.read_options(student_judge.options_path(view))
    judge.checked_judge(view, local_llm.identity(arguments.model_dir), options)
    record = {"run": arguments.run, "slices": arguments.slices, "prompt": prompt, "sampling": benchmark_eval.JUDGE_SAMPLING, "model": local_llm.identity(arguments.model_dir),
              "options": options, "asked_again": True, "pairs_without_grade": len(todo), "most_attempts": arguments.attempts, "requests": 0, "pairs_graded_now": 0}
    if todo:
        started = time.monotonic()
        model = local_llm.LocalModel(arguments.model_dir, options)
        record["vllm"] = model.version
        record["load_seconds"] = round(time.monotonic() - started, 1)
        while todo:
            answers = model.answers([benchmark_eval.judge_message(pool[key]["query"], pool[key]["passage"], pool[key]["summary"]) for key in todo], benchmark_eval.JUDGE_SAMPLING)
            still = []
            for key, answer in zip(todo, answers):
                grade = benchmark_eval.parse_grade(answer)
                asked[key] += 1
                store.append_line(path, {"prompt": prompt, "query_id": key[0], "piece_id": key[1], "grade": grade, "answer": answer, "attempt": asked[key]})
                record["requests"] += 1
                if grade is not None:
                    record["pairs_graded_now"] += 1
                elif asked[key] <= arguments.attempts:
                    still.append(key)
            todo = still
    record["pairs_still_without_grade"] = sum(1 for key in without_grade(store.read_lines(path), prompt) if key in pool)
    store.append_line(os.path.join(view, "judge", "runs.jsonl"), record)
    print(json.dumps(record))


def leaves(node, path=()):
    if isinstance(node, dict):
        for key, value in node.items():
            yield from leaves(value, path + (key,))
    else:
        yield path, node


def same_under_every_grade(results):
    """Which values of a run's measures are the same under every assignment of grades. `results`: {label: the
    metrics.json of the run measured under one assignment}. Returns (number of values, the paths of the values that
    differ)."""
    flat = {label: dict(leaves(metrics["slices"])) for label, metrics in results.items()}
    first = next(iter(flat.values()))
    if any(set(values) != set(first) for values in flat.values()):
        raise SystemExit("refused: the measures under two assignments do not hold the same values")
    return len(first), sorted(path for path in first if len({json.dumps(values[path]) for values in flat.values()}) > 1)


def figures(arguments):
    student = store.require_data_dir(arguments.student_dir)
    view = student_judge.view_of(student, arguments.judge)
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    lines = store.read_lines(os.path.join(view, "judge", "grades.jsonl"))
    run = os.path.join(view, "runs", arguments.run)
    pool = pooled(run, [name for name in arguments.slices.split(",") if name in ("R", "T", "H")])
    missing = [key for key in without_grade(lines, prompt) if key in pool]
    if not missing or len(missing) > arguments.most:
        raise SystemExit("refused: %d pairs of the run are without a grade (one to %d are handled)" % (len(missing), arguments.most))
    root = os.path.join(student, "tmp", "grades-%s-%d" % (arguments.run, os.getpid()))
    os.makedirs(root, mode=0o700)
    results, jobs = {}, []
    for assignment in itertools.product(GRADES, repeat=len(missing)):
        label = "".join(str(grade) for grade in assignment)
        scratch = os.path.join(root, label)
        os.makedirs(os.path.join(scratch, "judge"), mode=0o700)
        os.makedirs(os.path.join(scratch, "runs", arguments.run, "results"), mode=0o700)
        os.chmod(scratch, 0o700)
        shutil.copyfile(os.path.join(view, "judge", "exports.json"), os.path.join(scratch, "judge", "exports.json"))
        given = dict(zip(missing, assignment))
        store.write_lines(os.path.join(scratch, "judge", "grades.jsonl"), [dict(line, grade=given[(line["query_id"], line["piece_id"])])
                                                                          if line["grade"] is None and (line["query_id"], line["piece_id"]) in given else line for line in lines])
        for name in student_judge.SHARED:
            os.symlink(os.path.realpath(os.path.join(run, name)), os.path.join(scratch, "runs", arguments.run, name))
        jobs.append((label, scratch, subprocess.Popen([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "measure.py"), "--data-dir", scratch, "--run", arguments.run,
                                                       "--slices", arguments.slices], stdout=subprocess.DEVNULL)))
    for label, scratch, process in jobs:
        if process.wait() != 0:
            raise SystemExit("refused: the measure under the grades %s failed" % label)
        results[label] = store.read_json(os.path.join(scratch, "runs", arguments.run, "results", "metrics.json"))
    values, differing = same_under_every_grade(results)
    arms = sorted({part for path in differing for part in path[1:] if part in results[label]["slices"].get("R+T", {}).get("all", {}).get("ndcg", {}) or part in results[label]["slices"].get("H", {}).get("all", {}).get("ndcg", {})})
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": arguments.run, "judge": arguments.judge, "pairs_without_grade": len(missing), "assignments_measured": len(results),
           "values_compared": values, "values_that_differ": len(differing), "arms_with_a_value_that_differs": arms,
           "measured_copies": root}
    store.write_json(os.path.join(run, "grades-missing.json"), out)
    print(json.dumps(out, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("again")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--run", required=True)
    one.add_argument("--slices", required=True)
    one.add_argument("--model-dir", required=True)
    one.add_argument("--attempts", required=True, type=int, help="the most further requests a pair gets")
    two = commands.add_parser("figures")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--judge", required=True)
    two.add_argument("--run", required=True)
    two.add_argument("--slices", required=True, help="as measure.py's, e.g. R,T,H,S")
    two.add_argument("--most", type=int, default=2)
    arguments = parser.parse_args()
    {"again": again, "figures": figures}[arguments.command](arguments)


if __name__ == "__main__":
    main()

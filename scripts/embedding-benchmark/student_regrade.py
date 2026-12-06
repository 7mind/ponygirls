#!/usr/bin/env python3
"""A7, when a judge's answer holds no grade (the plan's 12.7). The harness asks a pair once and keeps an answer
without a grade as such; this asks such a pair again with the judge's prompt and sampling unchanged, and appends
every answer to the judge's own store (the store keeps the earlier answers; its readers take a pair's last line).

    again    asks the pooled pairs of a run whose last stored answer holds no grade, and stops asking a pair at its
             first answer with a grade. A pair has its first answer and at most FURTHER_REQUESTS further ones,
             ever: they are counted from the store (the lines of the pair under the prompt), so a second call, or
             the call for another run whose pool holds the pair, asks a pair that has had its two nothing more.
             A pair that has a grade is never asked. The model is loaded only when a pair is to be asked, by the
             loading options of the judge's view, as for its grading. Needs vLLM and the GPUs the options ask for
             then.

What is read of a run in which a pair stays without a grade is not here: student_rule.py makes its reading under
each grade such a pair could have. Standard output holds counts, never a text.
"""

import argparse
import json
import os
import time

import benchmark_eval
import store
import student_judge

GRADES = (0, 1, 2, 3)
# A pair whose answer holds no grade is asked again at most this often (the coordinator's ruling, the plan's 12.7).
FURTHER_REQUESTS = 2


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
    return {(pair["query_id"], pair["piece_id"]): pair for name in slices for pair in store.required_lines(os.path.join(run, "pool", name + ".jsonl"))}


def store_claim(view):
    """The claim of a judge's store while a job reads it to append to it (store.claim)."""
    return os.path.join(view, "judge", "writing.claim")


def asked_again(student_dir, model_dir, run, slices):
    """Asks again, under an exclusive claim of the judge's store: the count of a pair's requests is read from the
    store, and two passes that read it side by side would each take the same remaining requests. The claim is
    made before the store is read and ends with the call. Returns the record appended to the store's log."""
    student = store.require_data_dir(student_dir)
    view = student_judge.checked_view(student, model_dir)
    store.claim(store_claim(view), "asking again for run %s" % run)
    try:
        return asked_under_the_claim(view, model_dir, run, slices)
    finally:
        store.release(store_claim(view))


def asked_under_the_claim(view, model_dir, run, slices):
    """The re-asking itself; its caller holds the claim of the judge's store (store_claim)."""
    import judge
    import local_llm
    arguments = argparse.Namespace(model_dir=model_dir, run=run, slices=slices)
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    path = os.path.join(view, "judge", "grades.jsonl")
    pool = pooled(os.path.join(view, "runs", arguments.run), arguments.slices.split(","))
    lines = store.required_lines(path)
    asked = answers_of(lines, prompt)
    # A pair has one first answer and at most FURTHER_REQUESTS further ones, however many calls ask it.
    todo = [key for key in without_grade(lines, prompt) if key in pool and asked[key] <= FURTHER_REQUESTS]
    if not os.path.exists(student_judge.options_path(view)):
        raise SystemExit("refused: the judge's view has no loading options (give them with student_judge.py options)")
    options = local_llm.read_options(student_judge.options_path(view))
    judge.checked_judge(view, local_llm.identity(arguments.model_dir), options)
    record = {"run": arguments.run, "slices": arguments.slices, "prompt": prompt, "sampling": benchmark_eval.JUDGE_SAMPLING, "model": local_llm.identity(arguments.model_dir),
              "options": options, "asked_again": True, "pairs_without_grade": len(todo), "most_further_requests": FURTHER_REQUESTS, "requests": 0, "pairs_graded_now": 0}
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
                elif asked[key] <= FURTHER_REQUESTS:
                    still.append(key)
            todo = still
    record["pairs_still_without_grade"] = sum(1 for key in without_grade(store.required_lines(path), prompt) if key in pool)
    store.append_line(os.path.join(view, "judge", "runs.jsonl"), record)
    return record


def again(arguments):
    print(json.dumps(asked_again(arguments.student_dir, arguments.model_dir, arguments.run, arguments.slices)))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("again")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--run", required=True)
    one.add_argument("--slices", required=True)
    one.add_argument("--model-dir", required=True)
    arguments = parser.parse_args()
    {"again": again}[arguments.command](arguments)


if __name__ == "__main__":
    main()

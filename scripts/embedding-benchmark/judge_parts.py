#!/usr/bin/env python3
"""Grades the pooled pairs of a run that a judge's store lacks in several parts at once, for a judge that is asked
one sequence at a time and is slow so: each part by an instance of the model of its own, on GPUs of its own, into a
file of its own; the parts are then appended to the store by one process. The prompt, the sampling, the parser, the
loading options and the checks of the store are judge.py's; a store filled so holds what judge.py would have
written, in the same order, when the judge's answer to a pair does not depend on what else it is asked (to be
shown first: `grade` the same part twice and compare with `same`).

    grade  grades part --part of --of: of the list of the pairs the store lacks (judge.py's, in the pool's order)
           the pairs at the places part, part + of, part + 2 * of, ... (the first place is 1), into --out with a
           record beside it (--out + ".json"). The store is not written. Refused when --out exists. Needs vLLM
           and the GPUs the options ask for.
    same   counts the pairs of two part files and those with the same grade and with the same answer.
    merge  appends the parts to the store in the list's order and one record of the run to judge/runs.jsonl.
           Refused unless the files, in the order of their parts, are every part of the list as it is now, each
           whole, of one prompt, model and options, and that model and those options are the store's
           (judge.checked_judge, which `grade` passes too before it loads the model). Needs no GPU.

Everything written is private; standard output holds counts.
"""

import argparse
import hashlib
import json
import os
import time

import benchmark_eval
import judge
import local_llm
import store


def keys_of(pairs):
    return [(pair["query_id"], pair["piece_id"]) for pair in pairs]


def digest_of(keys):
    """The identity of a list of pairs: parts graded of one list can be merged only into that list."""
    return hashlib.sha256(json.dumps(keys).encode("ascii")).hexdigest()


def part_of(todo, part, of):
    """Part `part` (1 to `of`) of a list: its elements at the places part, part + of, ... counted from 1."""
    if not 1 <= part <= of:
        raise SystemExit("refused: a part is one of 1 to %d" % of)
    return todo[part - 1::of]


def interleaved(parts):
    """The list whose parts these are, in its order (part_of's inverse); `parts`: every part, the first first."""
    out = []
    for place in range(max(len(part) for part in parts)):
        out.extend(part[place] for part in parts if place < len(part))
    return out


def same_counts(one, other):
    """How two files of answers to the same pairs agree. `one`, `other`: their lines."""
    if keys_of(one) != keys_of(other):
        raise SystemExit("refused: the two files are not of the same pairs in the same order")
    return {"pairs": len(one), "same_grade": sum(1 for first, second in zip(one, other) if first["grade"] == second["grade"]),
            "same_answer": sum(1 for first, second in zip(one, other) if first["answer"] == second["answer"]),
            "answers_without_grade": [sum(1 for line in lines if line["grade"] is None) for lines in (one, other)]}


def opened(arguments):
    """(the view's directory, the run's, the prompt's identity, pairs in the store, the list of the pairs it lacks)."""
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", arguments.run)
    earlier = store.read_lines(os.path.join(data, "judge", "grades.jsonl"))
    prompt = judge.checked_store(data, run, earlier)
    graded, todo = judge.lacking(run, arguments.slices.split(","), earlier)
    return data, run, prompt, graded, todo


def grade(arguments):
    options = local_llm.read_options(arguments.options)
    judge.checked_judge(store.require_data_dir(arguments.data_dir), local_llm.identity(arguments.model_dir), options)
    _, _, prompt, graded, todo = opened(arguments)
    pairs = part_of(todo, arguments.part, arguments.of)
    if os.path.exists(arguments.out) or os.path.exists(arguments.out + ".json"):
        raise SystemExit("refused: %s exists" % arguments.out)
    os.makedirs(os.path.dirname(arguments.out), mode=0o700, exist_ok=True)
    record = {"run": arguments.run, "slices": arguments.slices, "prompt": prompt, "sampling": benchmark_eval.JUDGE_SAMPLING, "model": local_llm.identity(arguments.model_dir),
              "options": options, "part": arguments.part, "of": arguments.of, "pairs_already_graded": graded, "pairs_the_store_lacks": len(todo),
              "list": digest_of(keys_of(todo)), "pairs_sent": len(pairs), "gpus": os.environ.get("CUDA_VISIBLE_DEVICES", "")}
    started = time.monotonic()
    model = local_llm.LocalModel(arguments.model_dir, options)
    record["vllm"] = model.version
    record["load_seconds"] = round(time.monotonic() - started, 1)
    started = time.monotonic()
    with open(arguments.out, "x", encoding="ascii") as handle:
        record["answers_without_grade"] = judge.grade_into(model, pairs, handle, prompt)
    record["grade_seconds"] = round(time.monotonic() - started, 1)
    store.write_json(arguments.out + ".json", record)
    print(json.dumps(record))


def same(arguments):
    print(json.dumps(same_counts(store.read_lines(arguments.one), store.read_lines(arguments.other))))


def merge(arguments):
    data, _, prompt, graded, todo = opened(arguments)
    files = arguments.parts.split(",")
    records = [store.read_json(path + ".json") for path in files]
    lines = [store.read_lines(path) for path in files]
    first = records[0]
    for place, record in enumerate(records, start=1):
        if (record["part"], record["of"]) != (place, len(files)):
            raise SystemExit("refused: the files are not the parts 1 to %d in their order" % len(files))
        if any(record[name] != first[name] for name in ("run", "slices", "prompt", "sampling", "model", "options", "vllm", "list")) or record["prompt"] != prompt:
            raise SystemExit("refused: the parts are not of one run, prompt, model, options and list")
    judge.checked_judge(data, first["model"], first["options"])
    if first["list"] != digest_of(keys_of(todo)) or (first["run"], first["slices"]) != (arguments.run, arguments.slices):
        raise SystemExit("refused: the parts were graded of another list than the pairs the store lacks now")
    for place, part in enumerate(lines, start=1):
        if keys_of(part) != keys_of(part_of(todo, place, len(files))) or any(line["prompt"] != prompt for line in part):
            raise SystemExit("refused: part %d does not hold its pairs, each once, in the list's order" % place)
    whole = interleaved(lines)
    _, grades = store.open_appended(os.path.join(data, "judge", "grades.jsonl"))
    with grades:
        grades.write("".join(json.dumps(line) + "\n" for line in whole))
        grades.flush()
        os.fsync(grades.fileno())
    record = {"run": arguments.run, "slices": arguments.slices, "prompt": prompt, "sampling": first["sampling"], "model": first["model"], "options": first["options"],
              "pairs_already_graded": graded, "pairs_sent": len(whole), "answers_without_grade": sum(1 for line in whole if line["grade"] is None), "vllm": first["vllm"],
              "graded_in_parts": [{name: record[name] for name in ("part", "of", "pairs_sent", "answers_without_grade", "gpus", "load_seconds", "grade_seconds")} for record in records],
              "load_seconds": max(record["load_seconds"] for record in records), "grade_seconds": max(record["grade_seconds"] for record in records)}
    store.append_line(os.path.join(data, "judge", "runs.jsonl"), record)
    print(json.dumps(record))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("grade")
    three = commands.add_parser("merge")
    for command in (one, three):
        command.add_argument("--data-dir", required=True, help="the judge's view")
        command.add_argument("--run", required=True)
        command.add_argument("--slices", required=True)
    one.add_argument("--model-dir", required=True)
    one.add_argument("--options", required=True, help="the file of the judge model's loading options")
    one.add_argument("--part", required=True, type=int)
    one.add_argument("--of", required=True, type=int)
    one.add_argument("--out", required=True, help="the file of the part's answers")
    two = commands.add_parser("same")
    two.add_argument("--one", required=True)
    two.add_argument("--other", required=True)
    three.add_argument("--parts", required=True, help="the files of the parts 1 to n, comma-separated, in that order")
    arguments = parser.parse_args()
    {"grade": grade, "same": same, "merge": merge}[arguments.command](arguments)


if __name__ == "__main__":
    main()

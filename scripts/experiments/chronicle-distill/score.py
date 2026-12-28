"""Offline structural scoring. No model is a judge of its own output."""

import argparse
import json
from collections import Counter, defaultdict
from itertools import accumulate
from pathlib import Path

from corpus import compact, digest, evaluation_options, examples, paired


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def valid_text(value, limit):
    return (isinstance(value, str) and 1 <= len(value) <= limit and "\0" not in value
            and all(not 0xD800 <= ord(c) <= 0xDFFF for c in value))


def unique(fields):
    require(len(fields) == len(dict(fields)), "duplicate-key")
    return dict(fields)


def decode(payload, text):
    source = json.loads(payload)
    sizes = [len(f["text"]) for f in source["fragments"]]
    result = json.loads(text, object_pairs_hook=unique)
    require(isinstance(result, dict) and result.keys() == {"parts"}, "envelope")
    parts = result["parts"]
    require(isinstance(parts, list) and 0 < len(parts) <= sum(sizes), "count")
    cursor = (0, 0)
    opened = source["previous"] is not None
    for part in parts:
        require(isinstance(part, list) and len(part) in (3, 5), "shape")
        kind, i, offset = part[:3]
        require(type(i) is int and type(offset) is int and 0 <= i <= len(sizes), "point")
        if i < len(sizes) and offset == sizes[i]:
            i, offset = i + 1, 0
            part[1:3] = [i, offset]
        require(0 <= offset < sizes[i] if i < len(sizes) else offset == 0, "offset")
        require((i, offset) > cursor, "order")
        cursor = i, offset
        if kind == "context":
            require(len(part) == 3, "context-metadata")
        else:
            require(len(part) == 5 and kind in ("new", "continue"), "work")
            require(kind == "new" or opened, "orphan")
            opened = True
            summary, tags = part[3:]
            require(valid_text(summary, 1000), "summary")
            require(isinstance(tags, list) and len(tags) <= 16 and all(valid_text(t, 64) for t in tags)
                    and len(tags) == len(set(tags)), "tags")
    require(cursor == (len(sizes), 0), "incomplete")
    return parts


def partition(payload, parts):
    # Adjacent continuations are equivalent to one span. A new task has an observable start.
    starts = list(accumulate((len(f["text"]) for f in json.loads(payload)["fragments"]), initial=0))
    work, tasks = bytearray(starts[-1]), set()
    begin = 0
    for kind, i, offset, *_ in parts:
        end = starts[i] + offset
        if kind == "new":
            tasks.add(begin)
        if kind != "context":
            work[begin:end] = b"\x01" * (end - begin)
        begin = end
    return work, tasks


def assess(example, result):
    if "error" in result:
        return {"error": result["error"]}
    payload = example["payload"]
    try:
        parts = decode(payload, result["text"])
    except (json.JSONDecodeError, RecursionError):
        return {"error": "json"}
    except ValueError as exc:
        return {"error": str(exc)}
    expected, starts = partition(payload, example["gold"])
    actual, predicted = partition(payload, parts)
    return dict(exact=actual == expected and starts == predicted, coverage=actual == expected,
                lost=any(e > a for e, a in zip(expected, actual, strict=True)),
                noise=any(e < a for e, a in zip(expected, actual, strict=True)),
                missedStarts=len(starts - predicted), extraStarts=len(predicted - starts))


def load_run(directory, cases):
    run = json.loads((directory / "run.json").read_text())
    raw = "".join(compact({k: x[k] for k in ("key", "system", "payload")}) + "\n" for x in cases)
    require(run["input"] == digest(raw) and run["count"] == len(cases), "wrong corpus")
    end = json.loads((directory / "end.json").read_text())
    require(end["completed"] == len(cases), "incomplete run")
    rows = []
    for case in cases:
        row = json.loads((directory / (case["key"] + ".json")).read_text())
        require(row["key"] == case["key"] and row["model"] == run["id"], "misbound result")
        rows.append(row)
    require(end["errors"] == sum("error" in row for row in rows), "error count")
    return rows


def report(cases, results):
    counts, invalid = Counter(), Counter()
    misses = defaultdict(list)
    for i, (case, result) in enumerate(zip(cases, results, strict=True), 1):
        score = assess(case, result)
        if "error" in score:
            invalid[score["error"]] += 1
        else:
            counts.update(score)
        if not score.get("exact"):
            misses[case["group"]].append(i)
    return dict(total=len(cases), valid=len(cases) - invalid.total(), invalid=invalid, **counts, misses=misses)


def pair_scores(cases, results):
    counts = Counter()
    for i in range(0, len(cases), 2):
        left, right = cases[i:i + 2]
        if left['group'] == 'Transfer':
            require(right['group'] == 'Transfer', 'unpaired transfer row')
            continue
        require(left['group'] == right['group'] and all(k == 'context' for k, _, _ in left['gold'])
                and any(k != 'context' for k, _, _ in right['gold']), 'invalid contrast pair')
        noise = assess(left, results[i]).get('exact', False)
        work = assess(right, results[i + 1]).get('exact', False)
        counts.update(pairs=1, both=noise and work, background=noise, work=work)
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directories", type=Path, nargs="+")
    evaluation_options(parser)
    args = parser.parse_args()
    cases = list(examples(args.evaluation()))
    for directory in args.directories:
        results = load_run(directory, cases)
        scores = report(cases, results)
        if args.evaluation is paired:
            scores['contrast'] = pair_scores(cases, results)
        print(compact({'arm': directory.name, **scores}))

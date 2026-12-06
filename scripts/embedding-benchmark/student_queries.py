#!/usr/bin/env python3
"""Writes the student unit's training queries with the local model (the plan's section 3.4): one query for each
source of the pool (student_corpus.py pool), of the source's kind, with that kind's fixed prompt and filter
(student_data.PROMPTS, .query_verdict). A first answer is greedy; an answer that fails its filter is written once
more with the second sampling, then dropped; a passage that has no string for a string query is dropped at once.

    write  --shards N --shard K: the sources K, K+N, K+2N, ... of pool/sources.jsonl, in batches; after each batch
           the kept queries are appended to queries/written.shard-K-of-N.jsonl and the counts are flushed, and a
           restarted shard continues after the batches it finished.
    merge  joins the complete shards into queries/written.jsonl (by row) and queries/record.json.

What a written query is dropped for afterwards (a tuning query's text, a common string, a repeat) is the table's
(student_corpus.py table): this script reads no query of the benchmark.

`write` needs vLLM and one GPU (never GPU 0 of this host). Everything written is private; standard output holds
counts only.
"""

import argparse
import collections
import json
import os
import time

import benchmark_data
import benchmark_eval
import store
import student_data

BATCH = 4000


def shard_paths(directory, shard, shards):
    stem = os.path.join(directory, "written.shard-%d-of-%d" % (shard, shards))
    return stem + ".jsonl", stem + ".progress.json"


def write(arguments):
    import local_llm
    student = store.require_data_dir(arguments.student_dir)
    base = os.path.join(student, arguments.name)
    directory = os.path.join(base, "queries")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    if not 0 <= arguments.shard < arguments.shards:
        raise SystemExit("--shard is 0 to --shards - 1")
    for kind, prompt in student_data.PROMPTS.items():
        if benchmark_eval.prompt_id(prompt) != student_data.PROMPT_IDS[kind]:
            raise SystemExit("refused: the prompt of %s is not the plan's" % kind)
    sources = [source for index, source in enumerate(store.read_lines(os.path.join(base, "pool", "sources.jsonl"))) if index % arguments.shards == arguments.shard]
    wanted, passages = {source["row"] for source in sources}, {}
    with open(os.path.join(base, "pool", "passages.jsonl"), "rb") as handle:
        for row, raw in enumerate(handle):
            if row in wanted:
                passages[row] = json.loads(raw)["t"]
    written_path, progress_path = shard_paths(directory, arguments.shard, arguments.shards)
    progress = store.read_json(progress_path) if os.path.exists(progress_path) else None
    identity = local_llm.identity(arguments.model_dir)
    if progress is not None and (progress["sources"], progress["model"]) != (len(sources), identity):
        raise SystemExit("refused: the shard's earlier progress is of another pool or model")
    if progress is None:
        progress = {"sources": len(sources), "model": identity, "batches_done": 0, "complete": False, "kept": 0, "counts": {kind: {} for kind in student_data.KINDS},
                    "load_seconds": 0.0, "write_seconds": 0.0}
        store.write_lines(written_path, [])
    earlier, handle = store.open_appended(written_path)
    if len(earlier) != progress["kept"]:
        # A batch whose lines were written and whose progress was not: the lines after the counted ones are dropped.
        handle.close()
        store.write_lines(written_path, earlier[:progress["kept"]])
        earlier, handle = store.open_appended(written_path)
    started = time.monotonic()
    model = local_llm.LocalModel(arguments.model_dir, local_llm.PLAIN_OPTIONS)
    progress["load_seconds"] += round(time.monotonic() - started, 1)
    progress["vllm"] = model.version
    batches = [sources[start:start + BATCH] for start in range(0, len(sources), BATCH)]
    with handle:
        for number, batch in enumerate(batches):
            if number < progress["batches_done"]:
                continue
            started = time.monotonic()
            kept, pending = [], batch
            for attempt, sampling in (("first", student_data.WRITER_FIRST), ("second", student_data.WRITER_SECOND)):
                answers = model.answers([student_data.PROMPTS[source["kind"]].format(passage=passages[source["row"]]) for source in pending], sampling) if pending else []
                again = []
                for source, answer in zip(pending, answers):
                    query, reason = student_data.query_verdict(source["kind"], answer, passages[source["row"]])
                    counts = progress["counts"][source["kind"]]
                    counts["%s: %s" % (attempt, reason)] = counts.get("%s: %s" % (attempt, reason), 0) + 1
                    if query is not None:
                        kept.append({"row": source["row"], "kind": source["kind"], "text": query})
                    elif reason != student_data.NO_STRING_REASON:
                        again.append(source)
                pending = again
            for line in kept:
                handle.write(json.dumps(line) + "\n")
            handle.flush()
            os.fsync(handle.fileno())
            progress.update({"batches_done": number + 1, "kept": progress["kept"] + len(kept), "write_seconds": round(progress["write_seconds"] + time.monotonic() - started, 1)})
            store.write_json(progress_path, progress)
            print("shard %d: batch %d of %d, kept %d" % (arguments.shard, number + 1, len(batches), progress["kept"]), flush=True)
    progress["complete"] = True
    store.write_json(progress_path, progress)
    print(json.dumps({key: value for key, value in progress.items() if key != "model"}))


def merge(arguments):
    student = store.require_data_dir(arguments.student_dir)
    base = os.path.join(student, arguments.name)
    directory = os.path.join(base, "queries")
    lines, counts, seconds, sources = [], {kind: collections.Counter() for kind in student_data.KINDS}, {"load": 0.0, "write": 0.0}, 0
    models, versions = [], set()
    for shard in range(arguments.shards):
        written_path, progress_path = shard_paths(directory, shard, arguments.shards)
        if not os.path.exists(progress_path) or not store.read_json(progress_path)["complete"]:
            raise SystemExit("refused: shard %d is not complete" % shard)
        progress = store.read_json(progress_path)
        part = store.read_lines(written_path)
        if len(part) != progress["kept"]:
            raise SystemExit("refused: shard %d holds other lines than it counted" % shard)
        lines.extend(part)
        sources += progress["sources"]
        for kind in student_data.KINDS:
            counts[kind].update(progress["counts"][kind])
        seconds["load"] += progress["load_seconds"]
        seconds["write"] += progress["write_seconds"]
        models.append(progress["model"])
        versions.add(progress.get("vllm"))
    if any(model != models[0] for model in models) or len(versions) != 1:
        raise SystemExit("refused: the shards were written by different models or versions")
    listed = store.read_lines(os.path.join(base, "pool", "sources.jsonl"))
    kinds = {source["row"]: source["kind"] for source in listed}
    if sources != len(listed) or len({line["row"] for line in lines}) != len(lines) or any(kinds.get(line["row"]) != line["kind"] for line in lines):
        raise SystemExit("refused: the shards do not make up the pool's sources, one query a source at most")
    lines.sort(key=lambda line: line["row"])
    store.write_lines(os.path.join(directory, "written.jsonl"), lines)
    by_kind = collections.Counter(line["kind"] for line in lines)
    record = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "name": arguments.name, "sources": sources,
              "sources_by_kind": dict(sorted(collections.Counter(kinds.values()).items())), "written": len(lines), "written_by_kind": dict(sorted(by_kind.items())),
              "counts": {kind: dict(sorted(counts[kind].items())) for kind in student_data.KINDS},
              "words": {kind: benchmark_data.distribution([len(benchmark_eval.words(line["text"])) for line in lines if line["kind"] == kind]) for kind in student_data.KINDS},
              "bytes": {kind: benchmark_data.distribution([len(line["text"].encode("utf-8", "surrogatepass")) for line in lines if line["kind"] == kind]) for kind in student_data.KINDS},
              "prompts": student_data.PROMPT_IDS, "slice_S_prompt": benchmark_eval.prompt_id(benchmark_eval.WRITER_PROMPT),
              "sampling_first": student_data.WRITER_FIRST, "sampling_second": student_data.WRITER_SECOND, "model": models[0], "vllm": sorted(versions)[0],
              "shards": arguments.shards, "gpu_seconds": {"load": round(seconds["load"], 1), "write": round(seconds["write"], 1)}}
    store.write_json(os.path.join(directory, "record.json"), record)
    print(json.dumps(record, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("write")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--name", required=True)
    one.add_argument("--model-dir", required=True)
    one.add_argument("--shards", required=True, type=int)
    one.add_argument("--shard", required=True, type=int)
    two = commands.add_parser("merge")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--name", required=True)
    two.add_argument("--shards", required=True, type=int)
    arguments = parser.parse_args()
    {"write": write, "merge": merge}[arguments.command](arguments)


if __name__ == "__main__":
    main()

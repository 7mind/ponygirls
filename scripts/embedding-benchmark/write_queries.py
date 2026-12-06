#!/usr/bin/env python3
"""Writes the synthetic queries of slice S for a run: draws pieces with a fixed seed, uniformly from the pieces of
at least SYNTHETIC_MIN_BYTES bytes of the run's sessions, and has the local model write one query for each with the
one fixed prompt. A query that is empty or copies more than three consecutive words of its passage is written once
more (with the second sampling) and then dropped.

Writes <data-dir>/runs/<run>/queries/S.jsonl (the query, the piece it was written from, the group of sessions that
is its target; every session of the run is a candidate) and queries/S.record.json (the prompt, the model, the
sampling, the counts).

Needs vLLM and one GPU (never GPU 0 of this host). Everything written is private.
"""

import argparse
import json
import os
import random
import time

import benchmark_data
import benchmark_eval
import local_llm
import store


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--count", required=True, type=int, help="how many pieces are drawn (the method: 1500)")
    parser.add_argument("--model-dir", required=True)
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    sessions = store.read_lines(os.path.join(run, "chronicle", "sessions.jsonl"))
    eligible = []
    with open(os.path.join(run, "chronicle", "texts.jsonl"), "rb") as handle:
        for piece, raw in enumerate(handle):
            if len(raw) >= benchmark_eval.SYNTHETIC_MIN_BYTES and len(json.loads(raw)["t"].encode("utf-8", "surrogatepass")) >= benchmark_eval.SYNTHETIC_MIN_BYTES:
                eligible.append(piece)
    drawn = sorted(random.Random(benchmark_eval.SYNTHETIC_SEED).sample(eligible, arguments.count))
    wanted, passages = set(drawn), {}
    with open(os.path.join(run, "chronicle", "texts.jsonl"), "rb") as handle:
        for piece, raw in enumerate(handle):
            if piece in wanted:
                passages[piece] = json.loads(raw)["t"]
    place_of = {}
    for session in sessions:
        for piece in drawn:
            if session["first_piece"] <= piece < session["first_piece"] + session["pieces"]:
                place_of[piece] = session["place"]

    started = time.monotonic()
    model = local_llm.LocalModel(arguments.model_dir, local_llm.PLAIN_OPTIONS)
    loaded = time.monotonic()
    queries, pending, counts = {}, drawn, {}
    for attempt, sampling in (("first", benchmark_eval.WRITER_FIRST), ("second", benchmark_eval.WRITER_SECOND)):
        answers = model.answers([benchmark_eval.WRITER_PROMPT.format(passage=passages[piece]) for piece in pending], sampling)
        again = []
        counts[attempt + "_attempts"] = len(pending)
        counts[attempt + "_empty"] = counts[attempt + "_copied"] = 0
        for piece, answer in zip(pending, answers):
            query = benchmark_eval.written_query(answer)
            if not query:
                counts[attempt + "_empty"] += 1
                again.append(piece)
            elif benchmark_eval.copies_too_much(query, passages[piece]):
                counts[attempt + "_copied"] += 1
                again.append(piece)
            else:
                queries[piece] = query
        pending = again
    everything = [session["place"] for session in sessions]
    lines = []
    for piece in drawn:
        if piece in queries:
            lines.append({"id": benchmark_data.query_id("S", "%d:%s" % (piece, queries[piece])), "slice": "S", "text": queries[piece], "mode": "synthetic",
                          "mode_named": False, "piece": piece, "target_place": place_of[piece], "target_group": sessions[place_of[piece]]["group"],
                          "candidates": everything, "scored": True})
    store.write_lines(os.path.join(run, "queries", "S.jsonl"), lines)
    word_counts = [len(benchmark_eval.words(line["text"])) for line in lines]
    record = {"prompt": benchmark_eval.prompt_id(benchmark_eval.WRITER_PROMPT), "prompt_text": benchmark_eval.WRITER_PROMPT,
              "model": local_llm.identity(arguments.model_dir), "vllm": model.version, "sampling_first": benchmark_eval.WRITER_FIRST,
              "sampling_second": benchmark_eval.WRITER_SECOND, "seed": benchmark_eval.SYNTHETIC_SEED, "eligible_pieces": len(eligible), "drawn": len(drawn),
              "written": len(lines), "dropped": len(pending), "counts": counts, "words": benchmark_data.distribution(word_counts),
              "outside_6_to_14_words": sum(1 for count in word_counts if not 6 <= count <= 14),
              "load_seconds": round(loaded - started, 1), "write_seconds": round(time.monotonic() - loaded, 1)}
    store.write_json(os.path.join(run, "queries", "S.record.json"), record)
    print(json.dumps({key: value for key, value in record.items() if key != "prompt_text"}))


if __name__ == "__main__":
    main()

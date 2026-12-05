#!/usr/bin/env python3
"""Collects, for the slices that are graded, the pairs of a query and a piece that some arm's ranking (the random
control included) put into its top list, each pair once, with the texts the judge reads:
<data-dir>/runs/<run>/pool/<slice>.jsonl. The pool is the union over the ranking files that exist when it runs; a
later arm's pieces join it by running this again.

Everything written is private.
"""

import argparse
import json
import os

import store

CORPUS_OF = {"R": "chronicle", "T": "chronicle", "H": "haystack"}


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--slices", required=True)
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    os.makedirs(os.path.join(run, "pool"), mode=0o700, exist_ok=True)
    record = {}
    for name in arguments.slices.split(","):
        queries = {query["id"]: query for query in store.read_lines(os.path.join(run, "queries", name + ".jsonl"))}
        directory = os.path.join(run, "rankings", name)
        arms = sorted(os.listdir(directory))
        wanted = {}
        for arm in arms:
            for line in store.read_lines(os.path.join(directory, arm)):
                for _, piece, _ in line["top"]:
                    wanted.setdefault(piece, set()).add(line["id"])
        pairs = []
        with open(os.path.join(run, CORPUS_OF[name], "texts.jsonl"), "rb") as handle:
            for piece, raw in enumerate(handle):
                if piece in wanted:
                    text = json.loads(raw)
                    pairs.extend({"query_id": query_id, "query": queries[query_id]["text"], "piece": piece, "piece_id": text["id"],
                                  "passage": text["t"], "summary": text["s"]} for query_id in sorted(wanted[piece]))
        store.write_lines(os.path.join(run, "pool", name + ".jsonl"), pairs)
        record[name] = {"arms": len(arms), "queries": len({pair["query_id"] for pair in pairs}), "pairs": len(pairs)}
    store.write_json(os.path.join(run, "pool", "record.json"), record)
    print(json.dumps(record))


if __name__ == "__main__":
    main()

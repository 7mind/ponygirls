#!/usr/bin/env python3
"""Lays out the tables of the comparison of 4-byte and 2-byte vectors under <data-dir>/runs/<run>/precision/: a
seeded sample of the run's pieces (texts.jsonl, with pieces.json naming their rows) and the scored queries of the
slices R, T and S (queries.jsonl), to be embedded again with `embed.py --store f32`. Everything written is private.
"""

import argparse
import json
import os
import random

import store

SEED = 20261205
SLICES = ("R", "T", "S")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--pieces", required=True, type=int, help="the size of the sample (the method: 200000)")
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    out = os.path.join(run, "precision")
    os.makedirs(out, mode=0o700, exist_ok=True)
    total = sum(session["pieces"] for session in store.read_lines(os.path.join(run, "chronicle", "sessions.jsonl")))
    chosen = sorted(random.Random(SEED).sample(range(total), arguments.pieces))
    wanted = set(chosen)
    with open(os.path.join(run, "chronicle", "texts.jsonl"), "rb") as source, open(os.path.join(out, "texts.jsonl.tmp"), "w", encoding="ascii") as target:
        for piece, raw in enumerate(source):
            if piece in wanted:
                target.write(json.dumps({"t": json.loads(raw)["t"]}) + "\n")
        target.flush()
        os.fsync(target.fileno())
    os.replace(os.path.join(out, "texts.jsonl.tmp"), os.path.join(out, "texts.jsonl"))
    queries = [{"slice": name, "id": query["id"], "text": query["text"]} for name in SLICES
               for query in store.read_lines(os.path.join(run, "queries", name + ".jsonl")) if query["scored"]]
    store.write_lines(os.path.join(out, "queries.jsonl"), queries)
    store.write_json(os.path.join(out, "pieces.json"), {"seed": SEED, "of": total, "pieces": chosen})
    print(json.dumps({"pieces": len(chosen), "of": total, "queries": len(queries)}))


if __name__ == "__main__":
    main()

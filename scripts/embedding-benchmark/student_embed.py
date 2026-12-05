#!/usr/bin/env python3
"""Embeds several small tables of a run with one model, one after the other in one process, through the harness's
own embed.py (its `embed` and `merge`, one shard a table): the queries of each slice and Haystack's chunks of a
model the student unit scores. What is written is what embed.py writes.

Usage: student_embed.py --data-dir D --run R --model NAME --model-path P --family gemma|reference
                        --tables queries/R:query,queries/T:query,haystack/texts:document

Needs one GPU (never GPU 0 of this host).
"""

import argparse
import os
import time

import embed
import store


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--model-path", required=True)
    parser.add_argument("--family", required=True, choices=["gemma", "reference"])
    parser.add_argument("--tables", required=True, help="comma-separated table:kind")
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    directory = os.path.join(run, "vectors", arguments.model)
    for spec in arguments.tables.split(","):
        table, kind = spec.split(":")
        one = argparse.Namespace(data_dir=arguments.data_dir, run=arguments.run, model=arguments.model, model_path=arguments.model_path, family=arguments.family,
                                 table=table, kind=kind, shards=1, shard=0, store="f16", merge=False)
        os.makedirs(os.path.dirname(os.path.join(directory, table)), mode=0o700, exist_ok=True)
        started = time.monotonic()
        if not os.path.exists(os.path.join(directory, table + ".f16.npy")):
            embed.embed(one, directory, os.path.join(run, table + ".jsonl"))
            one.shard, one.merge = -1, True
            embed.merge(one, directory)
        print("table %s seconds %.1f" % (table, time.monotonic() - started), flush=True)


if __name__ == "__main__":
    main()

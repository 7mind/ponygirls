#!/usr/bin/env python3
"""Ranks one corpus of a run for the queries of some slices with the arms of one model, by exact cosine search over
every candidate piece, and writes <data-dir>/runs/<run>/rankings/<slice>/<arm>.jsonl: one line per scored query with
its top units (sessions or records), each with the piece that gave it its score.

Arms (benchmark_eval): `--arms widths` gives <model>-768, -512, -256, -128 (the leading components of the stored
vector, normalised); `--arms widths+two-stage` adds the two-stage arms (the 1,000 nearest candidate pieces by a
prefix, ranked again by a longer prefix); `--arms full` gives <model>-full; `--arms random` gives the control: ten
candidate units in a seeded random order, each with a seeded random piece.

A unit's score is its best piece's. Equal scores (restored copies of a session have equal pieces) are ordered by
the unit's place in the table, so a rerun gives the same lists. A query's candidates are those the run's query table
lists; a query that is not `scored` is skipped.

Needs torch and numpy and one GPU (never GPU 0 of this host).
"""

import argparse
import json
import os
import random

import benchmark_eval
import store

RANDOM_SEED = 20261205
UNIT_TABLE = {"chronicle": "sessions", "haystack": "records"}


def load_queries(run, name):
    """The scored queries of a slice with their line numbers in the slice's table (the rows of its vectors)."""
    queries = store.read_lines(os.path.join(run, "queries", name + ".jsonl"))
    return [(row, query) for row, query in enumerate(queries) if query["scored"]]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--corpus", required=True, choices=sorted(UNIT_TABLE))
    parser.add_argument("--slices", required=True, help="comma-separated slices whose queries are asked of this corpus")
    parser.add_argument("--model", required=True, help="the name the vectors are kept under; ignored by --arms random")
    parser.add_argument("--arms", required=True, choices=["widths", "widths+two-stage", "full", "random"])
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    units = store.read_lines(os.path.join(run, arguments.corpus, UNIT_TABLE[arguments.corpus] + ".jsonl"))
    pieces = sum(unit["pieces"] for unit in units)

    if arguments.arms == "random":
        for name in arguments.slices.split(","):
            lines = []
            for _, query in load_queries(run, name):
                generator = random.Random("%d:%s" % (RANDOM_SEED, query["id"]))
                chosen = generator.sample(query["candidates"], min(benchmark_eval.TOP, len(query["candidates"])))
                lines.append({"id": query["id"], "top": [[place, units[place]["first_piece"] + generator.randrange(units[place]["pieces"]), None] for place in chosen]})
            write(run, name, benchmark_eval.RANDOM_ARM, lines)
        return

    import numpy
    import torch
    if os.environ.get("CUDA_VISIBLE_DEVICES", "") in ("", "0") or "," in os.environ["CUDA_VISIBLE_DEVICES"]:
        raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name one GPU of 1 to 7")
    device = torch.device("cuda")
    stored = numpy.load(os.path.join(run, "vectors", arguments.model, arguments.corpus, "texts.f16.npy"), mmap_mode="r")
    if stored.shape[0] != pieces:
        raise SystemExit("refused: %d vectors for %d pieces" % (stored.shape[0], pieces))
    full = torch.from_numpy(numpy.ascontiguousarray(stored)).to(device).float()
    widths = [full.shape[1]] if arguments.arms == "full" else list(benchmark_eval.WIDTHS)
    if arguments.arms != "full" and full.shape[1] != benchmark_eval.WIDTHS[0]:
        raise SystemExit("refused: the stored width is not %d" % benchmark_eval.WIDTHS[0])
    cut = {width: torch.nn.functional.normalize(full[:, :width], dim=1) for width in widths}
    del full
    piece_unit = torch.empty(pieces, dtype=torch.long)
    for unit in units:
        piece_unit[unit["first_piece"]:unit["first_piece"] + unit["pieces"]] = unit["place"]
    piece_unit = piece_unit.to(device)
    unit_first = [unit["first_piece"] for unit in units]
    unit_count = [unit["pieces"] for unit in units]
    minus = float("-inf")

    def name_of(width):
        return "%s-full" % arguments.model if arguments.arms == "full" else "%s-%d" % (arguments.model, width)

    for name in arguments.slices.split(","):
        queries = load_queries(run, name)
        vectors = numpy.load(os.path.join(run, "vectors", arguments.model, "queries", name + ".f16.npy"), mmap_mode="r")
        out = {name_of(width): [] for width in widths}
        if arguments.arms == "widths+two-stage":
            out.update({arm: [] for arm, _, _ in benchmark_eval.TWO_STAGE})
        for row, query in queries:
            vector = torch.from_numpy(numpy.asarray(vectors[row], dtype=numpy.float32)).to(device)
            allowed = torch.zeros(len(units), dtype=torch.bool, device=device)
            allowed[torch.tensor(query["candidates"], dtype=torch.long, device=device)] = True
            piece_allowed = allowed[piece_unit]
            scores = {}
            for width in widths:
                of_width = cut[width] @ torch.nn.functional.normalize(vector[:width], dim=0)
                of_width[~piece_allowed] = minus
                scores[width] = of_width
                best = torch.full((len(units),), minus, device=device).scatter_reduce(0, piece_unit, of_width, "amax", include_self=True)
                order = torch.sort(best, descending=True, stable=True)
                top = []
                for score, place in zip(order.values[:benchmark_eval.TOP].tolist(), order.indices[:benchmark_eval.TOP].tolist()):
                    if score == minus:
                        break
                    begin = unit_first[place]
                    top.append([place, begin + int(torch.argmax(of_width[begin:begin + unit_count[place]])), score])
                out[name_of(width)].append({"id": query["id"], "top": top})
            if arguments.arms == "widths+two-stage":
                for arm, select, again in benchmark_eval.TWO_STAGE:
                    nearest = torch.sort(scores[select], descending=True, stable=True).indices[:benchmark_eval.TWO_STAGE_PIECES]
                    nearest = nearest[scores[select][nearest] > minus]
                    rescored = scores[again][nearest]
                    order = torch.sort(rescored, descending=True, stable=True)
                    top, seen = [], set()
                    again_order = nearest[order.indices]
                    for score, piece, place in zip(order.values.tolist(), again_order.tolist(), piece_unit[again_order].tolist()):
                        if place not in seen:
                            seen.add(place)
                            top.append([place, piece, score])
                            if len(top) == benchmark_eval.TOP:
                                break
                    out[arm].append({"id": query["id"], "top": top})
        for arm, lines in out.items():
            write(run, name, arm, lines)


def write(run, name, arm, lines):
    directory = os.path.join(run, "rankings", name)
    os.makedirs(directory, mode=0o700, exist_ok=True)
    store.write_lines(os.path.join(directory, benchmark_eval.arm_file(arm)), lines)
    print("%s %s: %d queries" % (name, arm, len(lines)), flush=True)


if __name__ == "__main__":
    main()

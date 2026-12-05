#!/usr/bin/env python3
"""Recomputes, with numpy on the CPU and code that shares nothing with rank.py but the tables, the top units of a
few seeded queries per slice for three arms of EmbeddingGemma 2 (768, 128, and 128 then 768), and compares them with
the rankings rank.py wrote. Prints counts only. Usage: <python with numpy> recheck_ranking.py DATA_DIR RUN"""

import json
import os
import random
import sys

import numpy

import store

data, run_name = sys.argv[1], sys.argv[2]

run = os.path.join(data, "runs", run_name)
PER_SLICE = 8


def normalised(matrix):
    return matrix / numpy.linalg.norm(matrix, axis=-1, keepdims=True)


def top_units(scores, pieces, unit_of):
    """The ten best units over the given pieces: best piece per unit, ties by the unit's place."""
    best = {}
    for score, piece in zip(scores.tolist(), pieces.tolist()):
        unit = int(unit_of[piece])
        if unit not in best or score > best[unit][0]:
            best[unit] = (score, piece)
    return sorted(best.items(), key=lambda item: (-item[1][0], item[0]))[:10]


agree = total = 0
close = 0
for corpus, table, slices in (("chronicle", "sessions", ("R", "T", "S")), ("haystack", "records", ("H",))):
    units = store.read_lines(os.path.join(run, corpus, table + ".jsonl"))
    stored = numpy.load(os.path.join(run, "vectors", "eg2", corpus, "texts.f16.npy"), mmap_mode="r")
    unit_of = numpy.empty(stored.shape[0], dtype=numpy.int64)
    for unit in units:
        unit_of[unit["first_piece"]:unit["first_piece"] + unit["pieces"]] = unit["place"]
    for name in slices:
        queries = store.read_lines(os.path.join(run, "queries", name + ".jsonl"))
        vectors = numpy.load(os.path.join(run, "vectors", "eg2", "queries", name + ".f16.npy"), mmap_mode="r")
        rows = [row for row, query in enumerate(queries) if query["scored"]]
        written = {arm: {line["id"]: line["top"] for line in store.read_lines(os.path.join(run, "rankings", name, arm + ".jsonl"))}
                   for arm in ("eg2-768", "eg2-128", "eg2-128-then-768")}
        for row in random.Random(7).sample(rows, min(PER_SLICE, len(rows))):
            query = queries[row]
            pieces = numpy.concatenate([numpy.arange(units[place]["first_piece"], units[place]["first_piece"] + units[place]["pieces"]) for place in query["candidates"]])
            documents = numpy.asarray(stored[pieces], dtype=numpy.float32) if len(pieces) < stored.shape[0] else numpy.asarray(stored, dtype=numpy.float32)
            vector = numpy.asarray(vectors[row], dtype=numpy.float32)
            wide = normalised(documents) @ normalised(vector)
            narrow = normalised(documents[:, :128]) @ normalised(vector[:128])
            nearest = numpy.argsort(-narrow, kind="stable")[:1000]
            mine = {"eg2-768": top_units(wide, pieces, unit_of), "eg2-128": top_units(narrow, pieces, unit_of),
                    "eg2-128-then-768": top_units(wide[nearest], pieces[nearest], unit_of)}
            for arm, top in mine.items():
                theirs = written[arm][query["id"]]
                total += 1
                same_units = [unit for unit, _ in top] == [unit for unit, _, _ in theirs]
                agree += same_units
                # A different order or unit is tolerated only between scores that 4-byte floats cannot tell apart.
                if not same_units and all(abs(mine_item[1][0] - their_item[2]) < 1e-5 for mine_item, their_item in zip(top, theirs)) and len(top) == len(theirs):
                    close += 1
print(json.dumps({"lists_compared": total, "same_units_in_the_same_order": agree, "other_order_within_1e-5_of_score": close, "different": total - agree - close}))

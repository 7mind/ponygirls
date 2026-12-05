#!/usr/bin/env python3
"""Compares rankings from 4-byte vectors with rankings from their 2-byte copies, over the sample that
precision_prepare.py laid out and `embed.py --store f32` embedded: for each query the exact ten nearest pieces by
cosine, once from the vectors as the model returned them and once from the same vectors rounded to 2-byte floats
(pieces and queries both). Writes <data-dir>/runs/<run>/precision/metrics.json (aggregates only; also printed).

Needs numpy; uses a few cores.
"""

import argparse
import json
import os

os.environ.setdefault("OMP_NUM_THREADS", "4")
os.environ.setdefault("OPENBLAS_NUM_THREADS", "4")
os.environ.setdefault("MKL_NUM_THREADS", "4")

import numpy  # noqa: E402

import benchmark_eval  # noqa: E402
import store  # noqa: E402

QUERIES_PER_PRODUCT = 64
TOP = benchmark_eval.TOP


def nearest(pieces, queries):
    """The TOP nearest pieces of each query by cosine, nearest first; equal scores by the piece's row."""
    unit = pieces / numpy.linalg.norm(pieces, axis=1, keepdims=True)
    unit_queries = queries / numpy.linalg.norm(queries, axis=1, keepdims=True)
    out = numpy.empty((len(queries), TOP), dtype=numpy.int64)
    for start in range(0, len(queries), QUERIES_PER_PRODUCT):
        scores = unit_queries[start:start + QUERIES_PER_PRODUCT] @ unit.T
        out[start:start + QUERIES_PER_PRODUCT] = numpy.argsort(-scores, axis=1, kind="stable")[:, :TOP]
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--model", required=True)
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    vectors = os.path.join(run, "vectors", arguments.model, "precision")
    pieces = numpy.load(os.path.join(vectors, "texts.f32.npy"))
    queries = numpy.load(os.path.join(vectors, "queries.f32.npy"))
    if pieces.dtype != numpy.float32 or queries.dtype != numpy.float32:
        raise SystemExit("refused: the vectors are not 4-byte floats")
    full = nearest(pieces, queries)
    half = nearest(pieces.astype(numpy.float16).astype(numpy.float32), queries.astype(numpy.float16).astype(numpy.float32))
    shares = [len(set(a.tolist()) & set(b.tolist())) / TOP for a, b in zip(full, half)]
    rounding = numpy.abs(pieces - pieces.astype(numpy.float16).astype(numpy.float32))
    result = {"pieces": int(pieces.shape[0]), "queries": int(queries.shape[0]), "width": int(pieces.shape[1]),
              "agreement_at_10": sum(shares) / len(shares),
              "queries_whose_top_10_differs_as_a_set": sum(1 for share in shares if share < 1.0),
              "queries_whose_top_10_differs_in_order_only": sum(1 for a, b, share in zip(full, half, shares) if share == 1.0 and a.tolist() != b.tolist()),
              "pieces_exchanged_in_all": int(round(sum((1.0 - share) * TOP for share in shares))),
              "largest_rounding_of_a_component": float(rounding.max()), "bytes_a_piece": {"f32": 4 * int(pieces.shape[1]), "f16": 2 * int(pieces.shape[1])}}
    store.write_json(os.path.join(run, "precision", "metrics.json"), result)
    print(json.dumps(result))


if __name__ == "__main__":
    main()

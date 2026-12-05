#!/usr/bin/env python3
"""Writes what the index benchmark loads into its scratch PostgreSQL, from a run's vectors of the stock model:
<data-dir>/index/<name>/

    pieces.copy      the table pieces(id bigint, session integer, embedding vector(768)) in COPY's binary format;
                     id is the piece's row in the run's table, session its session's place; no text
    queries.copy     queries(qid integer, embedding vector(768)): the scored queries of the slices R, T and S
    reference.copy   reference(qid integer, id bigint): for each query the REFERENCE_PIECES nearest pieces by exact
                     cosine in 4-byte floats, a superset of its ten nearest whatever the server's rounding
    queries.jsonl    qid, slice, the query's id, and for slice S its target group
    checks.json      the row count and two sums over the vectors, which the server must reproduce after loading

--pieces N takes a seeded sample of N pieces (0: all), --queries N a seeded sample of N queries (0: all): the smoke
run. Needs numpy; uses a few cores. Everything written is private.
"""

import argparse
import json
import os
import random

os.environ.setdefault("OMP_NUM_THREADS", "4")
os.environ.setdefault("OPENBLAS_NUM_THREADS", "4")
os.environ.setdefault("MKL_NUM_THREADS", "4")

import numpy  # noqa: E402

import index_rules  # noqa: E402
import store  # noqa: E402

SEED = 20261205
REFERENCE_PIECES = 50
SLICES = ("R", "T", "S")
ROWS_PER_WRITE = 50000
QUERIES_PER_PRODUCT = 16
COPY_HEADER = b"PGCOPY\n\xff\r\n\x00" + (0).to_bytes(4, "big") + (0).to_bytes(4, "big")
COPY_TRAILER = (-1).to_bytes(2, "big", signed=True)


def vector_fields(width):
    """The fields of a pgvector value in COPY's binary format: the length of the value, its dimension, an unused
    word, and the components as big-endian 4-byte floats."""
    return [("vector_length", ">i4"), ("dimension", ">i2"), ("unused", ">i2"), ("components", ">f4", (width,))]


def write_copy(path, fields, columns, rows):
    """Writes `rows` tuples; `fields`: the numpy fields of a tuple after its field count; `columns(start, end)`
    yields {field: values} for the rows start to end."""
    layout = numpy.dtype([("field_count", ">i2")] + fields)
    with open(path + ".tmp", "wb") as handle:
        handle.write(COPY_HEADER)
        for start in range(0, rows, ROWS_PER_WRITE):
            end = min(rows, start + ROWS_PER_WRITE)
            block = numpy.zeros(end - start, dtype=layout)
            for name, values in columns(start, end).items():
                block[name] = values
            block.tofile(handle)
        handle.write(COPY_TRAILER)
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(path + ".tmp", path)
    if os.path.getsize(path) != len(COPY_HEADER) + rows * layout.itemsize + len(COPY_TRAILER):
        raise OSError("%s does not have the length written" % path)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--pieces", required=True, type=int)
    parser.add_argument("--queries", required=True, type=int)
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", arguments.run)
    out = os.path.join(data, "index", arguments.name)
    os.makedirs(out, mode=0o700, exist_ok=True)
    width = index_rules.STORED_WIDTH

    sessions = store.read_lines(os.path.join(run, "chronicle", "sessions.jsonl"))
    stored = numpy.load(os.path.join(run, "vectors", "eg2", "chronicle", "texts.f16.npy"), mmap_mode="r")
    session_of = numpy.empty(stored.shape[0], dtype=numpy.int32)
    for session in sessions:
        session_of[session["first_piece"]:session["first_piece"] + session["pieces"]] = session["place"]
    ids = numpy.arange(stored.shape[0], dtype=numpy.int64)
    if arguments.pieces:
        ids = numpy.array(sorted(random.Random(SEED).sample(range(stored.shape[0]), arguments.pieces)), dtype=numpy.int64)
    vectors = numpy.asarray(stored, dtype=numpy.float32)[ids] if arguments.pieces else numpy.asarray(stored, dtype=numpy.float32)

    queries, query_vectors = [], []
    for name in SLICES:
        table = store.read_lines(os.path.join(run, "queries", name + ".jsonl"))
        of_slice = numpy.load(os.path.join(run, "vectors", "eg2", "queries", name + ".f16.npy"), mmap_mode="r")
        for row, query in enumerate(table):
            if query["scored"]:
                queries.append({"slice": name, "id": query["id"], "target_group": query.get("target_group")})
                query_vectors.append(numpy.asarray(of_slice[row], dtype=numpy.float32))
    if arguments.queries:
        chosen = sorted(random.Random(SEED).sample(range(len(queries)), arguments.queries))
        queries, query_vectors = [queries[index] for index in chosen], [query_vectors[index] for index in chosen]
    query_vectors = numpy.stack(query_vectors)
    for qid, query in enumerate(queries):
        query["qid"] = qid

    piece_fields = [("id_length", ">i4"), ("id", ">i8"), ("session_length", ">i4"), ("session", ">i4")] + vector_fields(width)
    write_copy(os.path.join(out, "pieces.copy"), piece_fields, lambda start, end: {
        "field_count": 3, "id_length": 8, "id": ids[start:end], "session_length": 4, "session": session_of[ids[start:end]],
        "vector_length": 4 + 4 * width, "dimension": width, "components": vectors[start:end]}, len(ids))
    write_copy(os.path.join(out, "queries.copy"), [("qid_length", ">i4"), ("qid", ">i4")] + vector_fields(width), lambda start, end: {
        "field_count": 2, "qid_length": 4, "qid": numpy.arange(start, end), "vector_length": 4 + 4 * width, "dimension": width,
        "components": query_vectors[start:end]}, len(queries))

    norms = numpy.linalg.norm(vectors.astype(numpy.float64), axis=1)
    unit = vectors / norms[:, None].astype(numpy.float32)
    unit_queries = query_vectors / numpy.linalg.norm(query_vectors, axis=1, keepdims=True)
    nearest = numpy.empty((len(queries), REFERENCE_PIECES), dtype=numpy.int64)
    for start in range(0, len(queries), QUERIES_PER_PRODUCT):
        scores = unit_queries[start:start + QUERIES_PER_PRODUCT] @ unit.T
        nearest[start:start + QUERIES_PER_PRODUCT] = ids[numpy.argpartition(-scores, REFERENCE_PIECES, axis=1)[:, :REFERENCE_PIECES]]
    write_copy(os.path.join(out, "reference.copy"), [("qid_length", ">i4"), ("qid", ">i4"), ("id_length", ">i4"), ("id", ">i8")], lambda start, end: {
        "field_count": 2, "qid_length": 4, "qid": numpy.repeat(numpy.arange(len(queries)), REFERENCE_PIECES)[start:end], "id_length": 8,
        "id": nearest.reshape(-1)[start:end]}, len(queries) * REFERENCE_PIECES)

    store.write_lines(os.path.join(out, "queries.jsonl"), queries)
    checks = {"run": arguments.run, "pieces": int(len(ids)), "queries": len(queries), "reference_rows": len(queries) * REFERENCE_PIECES,
              "sum_of_norms": float(norms.sum()), "sum_of_absolute_first_components": float(numpy.abs(vectors[:, 0].astype(numpy.float64)).sum()),
              "sessions": int(len(set(session_of[ids].tolist()))), "queries_by_slice": {name: sum(1 for query in queries if query["slice"] == name) for name in SLICES}}
    store.write_json(os.path.join(out, "checks.json"), checks)
    print(json.dumps(checks))


if __name__ == "__main__":
    main()

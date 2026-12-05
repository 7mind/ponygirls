#!/usr/bin/env python3
"""Counts the training passages that hold the text of a query of a run (amendment A2 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12): a session from before the cut can
hold the words of a query that was asked later. Nothing is removed for it; the count is reported, by the query's
length in words, and the final report gives its primary figure with and without the queries so held.

    queries  for the queries of a run's tables (each text once, in the harness's folded form: case folded, every
             run of white space one space): how many passages of the trainer's table hold the text. The passages
             are those the trainer draws from: the table's passages without the sources of the queries the builder
             holds out. Writes <student-dir>/runs/<run>/results/audit-queries.json (aggregates) and
             audit-queries.jsonl (private: per query id its words and the number of passages).

Nothing here needs a GPU. Standard output holds aggregates only.
"""

import argparse
import collections
import json
import multiprocessing
import os
import time

import benchmark_eval
import store
import student_corpus
import student_data

CHUNK = 2000
BUCKETS = ((1, 1, "1"), (2, 2, "2"), (3, 3, "3"), (4, 5, "4 to 5"), (6, 9, "6 to 9"), (10, None, "10 and more"))
_FORMS = {}


def bucket_of(words):
    """The length class of a query of `words` words (a query without a word counts with those of one)."""
    for low, high, name in BUCKETS:
        if words <= low or (high is not None and words <= high) or high is None:
            return name
    raise ValueError(words)


def held(forms, passages):
    """(per form how many of the passages hold it, the positions of the passages that hold one or more, with the
    forms each holds). `forms`: folded query texts; `passages`: texts as stored."""
    counts, holders = [0] * len(forms), {}
    for position, text in enumerate(passages):
        folded = student_data.folded(text)
        found = [index for index, form in enumerate(forms) if form and form in folded]
        for index in found:
            counts[index] += 1
        if found:
            holders[position] = found
    return counts, holders


def _start(forms):
    _FORMS["forms"] = forms


def _work(texts):
    counts, holders = held(_FORMS["forms"], texts)
    return counts, list(holders.values())


def passage_chunks(base):
    """The texts of the passages the trainer draws from, in chunks."""
    left_out = {line["row"] for line in store.read_lines(os.path.join(base, "fq", "left_out.jsonl"))}
    left_out |= {query["row"] for query in store.read_lines(os.path.join(base, "fq", "queries.jsonl")) if query["held_out"]}
    chunk = []
    for row, passage in enumerate(student_corpus.read_stream(os.path.join(base, "pool", "passages.jsonl"))):
        if row in left_out:
            continue
        chunk.append(passage["t"])
        if len(chunk) == CHUNK:
            yield chunk
            chunk = []
    if chunk:
        yield chunk


def queries(arguments):
    student = store.require_data_dir(arguments.student_dir)
    run = os.path.join(student, "runs", arguments.run)
    started = time.monotonic()
    by_form = collections.OrderedDict()
    for name in arguments.slices.split(","):
        for query in store.read_lines(os.path.join(run, "queries", name + ".jsonl")):
            by_form.setdefault(student_data.folded(query["text"]), []).append({"id": query["id"], "slice": name, "scored": query["scored"], "text": query["text"]})
    forms = list(by_form)
    counts, passages, holding = [0] * len(forms), 0, collections.Counter()
    with multiprocessing.Pool(arguments.workers, initializer=_start, initargs=(forms,)) as pool:
        for chunk_counts, holders in pool.imap_unordered(_work, passage_chunks(os.path.join(student, arguments.name)), chunksize=1):
            passages += 1
            for index, count in enumerate(chunk_counts):
                counts[index] += count
            for found in holders:
                holding["any"] += 1
                for name in {bucket_of(len(benchmark_eval.words(forms[index]))) for index in found}:
                    holding[name] += 1
    lines, table = [], collections.OrderedDict((name, {"queries": 0, "queries_a_passage_holds": 0, "passages_that_hold_one": holding[name]}) for _, _, name in BUCKETS)
    for form, count in zip(forms, counts):
        words = len(benchmark_eval.words(form))
        name = bucket_of(words)
        table[name]["queries"] += 1
        table[name]["queries_a_passage_holds"] += 1 if count else 0
        for query in by_form[form]:
            lines.append({"id": query["id"], "slice": query["slice"], "scored": query["scored"], "words": words, "passages": count})
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": arguments.run, "slices": arguments.slices, "training_name": arguments.name,
           "query_texts": len(forms), "query_texts_a_passage_holds": sum(1 for count in counts if count), "passages_that_hold_one_or_more": holding["any"],
           "by_words_of_the_query": table, "scored_queries_a_passage_holds": {name: sum(1 for line in lines if line["slice"] == name and line["scored"] and line["passages"])
                                                                              for name in arguments.slices.split(",")},
           "scored_queries": {name: sum(1 for line in lines if line["slice"] == name and line["scored"]) for name in arguments.slices.split(",")},
           "passage_chunks_of_%d" % CHUNK: passages, "seconds": round(time.monotonic() - started, 1)}
    os.makedirs(os.path.join(run, "results"), mode=0o700, exist_ok=True)
    store.write_json(os.path.join(run, "results", "audit-queries.json"), out)
    store.write_lines(os.path.join(run, "results", "audit-queries.jsonl"), lines)
    print(json.dumps(out, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("queries")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--name", required=True, help="the training directory below the student directory (its pool and table)")
    one.add_argument("--run", required=True, help="a run under the student directory whose query tables are read")
    one.add_argument("--slices", required=True)
    one.add_argument("--workers", required=True, type=int)
    arguments = parser.parse_args()
    {"queries": queries}[arguments.command](arguments)


if __name__ == "__main__":
    main()

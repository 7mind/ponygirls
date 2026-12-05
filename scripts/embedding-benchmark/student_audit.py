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

    lines    the plan's 3.2 on near-equal text: for a seeded 20,000 of the trainer's passages, the share of their
             lines of 40 bytes or more that are a line of a piece of the benchmark's corpus (rule (e) removes a
             passage whose whole text is a piece's; the same content cut at other offsets stays).
    records  the plan's 3.6 on Haystack's records: how many of the trainer's passages hold the beginning of a
             record's description (its first RECORD_PROBE characters, or all of it when it is shorter; descriptions
             of fewer than LINE_BYTES bytes are not looked for), character for character, and of how many records.

Nothing here needs a GPU. Standard output holds aggregates only.
"""

import argparse
import collections
import hashlib
import json
import multiprocessing
import os
import random
import time

import benchmark_eval
import store
import student_corpus
import student_data

CHUNK = 2000
LINE_BYTES = 40
LINES_SAMPLE = 20000
RECORD_PROBE = 100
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
    return counts, list(holders.values()), len(texts)


def passage_chunks(base):
    """The texts of the passages the trainer draws from, in chunks. What can be missing is looked for here, by the
    caller, before the first chunk: a refusal inside the generator would be raised in the thread that feeds a
    pool of workers, and the pool would wait for ever."""
    left_out = {line["row"] for line in store.required_lines(os.path.join(base, "fq", "left_out.jsonl"))}
    left_out |= {query["row"] for query in store.required_lines(os.path.join(base, "fq", "queries.jsonl")) if query["held_out"]}
    passages = os.path.join(base, "pool", "passages.jsonl")
    if not os.path.isfile(passages):
        raise SystemExit("refused: %s is not there" % passages)

    def chunks():
        chunk = []
        for row, passage in enumerate(student_corpus.read_stream(passages)):
            if row in left_out:
                continue
            chunk.append(passage["t"])
            if len(chunk) == CHUNK:
                yield chunk
                chunk = []
        if chunk:
            yield chunk

    return chunks()


def queries(arguments):
    student = store.require_data_dir(arguments.student_dir)
    run = os.path.join(student, "runs", arguments.run)
    started = time.monotonic()
    by_form = collections.OrderedDict()
    for name in arguments.slices.split(","):
        # A table that is not there is not a slice without queries: an audit of nothing would hold nothing.
        for query in store.required_lines(os.path.join(run, "queries", name + ".jsonl")):
            by_form.setdefault(student_data.folded(query["text"]), []).append({"id": query["id"], "slice": name, "scored": query["scored"], "text": query["text"]})
    forms = list(by_form)
    built = store.required_json(os.path.join(student, arguments.name, "fq", "record.json"))
    counts, passages, texts_read, holding = [0] * len(forms), 0, 0, collections.Counter()
    with multiprocessing.Pool(arguments.workers, initializer=_start, initargs=(forms,)) as pool:
        for chunk_counts, holders, chunk_texts in pool.imap_unordered(_work, passage_chunks(os.path.join(student, arguments.name)), chunksize=1):
            passages += 1
            texts_read += chunk_texts
            for index, count in enumerate(chunk_counts):
                counts[index] += count
            for found in holders:
                holding["any"] += 1
                for name in {bucket_of(len(benchmark_eval.words(forms[index]))) for index in found}:
                    holding[name] += 1
    # The passages are the trainer's: those of the table without the sources kept out for the builder's held-out queries.
    if texts_read != built["passages_in_the_table"] - built["queries_held_out_by_the_builder"]:
        raise SystemExit("refused: %d passages were read and the record of the table says %d without %d kept out" % (
            texts_read, built["passages_in_the_table"], built["queries_held_out_by_the_builder"]))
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
           "passages_read": texts_read, "passage_chunks_of_%d" % CHUNK: passages, "seconds": round(time.monotonic() - started, 1)}
    os.makedirs(os.path.join(run, "results"), mode=0o700, exist_ok=True)
    store.write_json(os.path.join(run, "results", "audit-queries.json"), out)
    store.write_lines(os.path.join(run, "results", "audit-queries.jsonl"), lines)
    print(json.dumps(out, indent=1))


def long_lines(text):
    """The lines of a text of LINE_BYTES bytes or more, without the white space at their ends, as digests."""
    out = []
    for line in text.splitlines():
        line = line.strip().encode("utf-8", "surrogatepass")
        if len(line) >= LINE_BYTES:
            out.append(hashlib.blake2b(line, digest_size=8).digest())
    return out


def shared_lines(passages, corpus_lines):
    """Per passage (its long lines, how many of them are lines of the corpus). `corpus_lines`: a set of digests."""
    out = []
    for text in passages:
        found = long_lines(text)
        out.append((len(found), sum(1 for line in found if line in corpus_lines)))
    return out


def lines(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    started = time.monotonic()
    rows = sum(len(chunk) for chunk in passage_chunks(os.path.join(student, arguments.name)))
    wanted = set(random.Random(student_data.TRAINING_SEED).sample(range(rows), min(LINES_SAMPLE, rows)))
    sample, position = [], 0
    for chunk in passage_chunks(os.path.join(student, arguments.name)):
        sample.extend(text for offset, text in enumerate(chunk) if position + offset in wanted)
        position += len(chunk)
    needed = {line for text in sample for line in long_lines(text)}
    found = set()
    with open(os.path.join(data, "runs", "tuning", "chronicle", "texts.jsonl"), "rb") as handle:
        for raw in handle:
            found.update(line for line in long_lines(json.loads(raw)["t"]) if line in needed)
    counted = shared_lines(sample, found)
    with_lines = [(total, shared) for total, shared in counted if total]
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "training_name": arguments.name, "passages_the_trainer_draws_from": rows, "passages_sampled": len(sample),
           "seed": student_data.TRAINING_SEED, "line_bytes_at_least": LINE_BYTES, "sampled_passages_with_such_a_line": len(with_lines),
           "lines": sum(total for total, _ in with_lines), "lines_that_are_a_line_of_the_corpus": sum(shared for _, shared in with_lines),
           "passages_with_one_or_more_such_shared_lines": sum(1 for _, shared in with_lines if shared),
           "passages_with_half_or_more_of_their_lines_shared": sum(1 for total, shared in with_lines if 2 * shared >= total),
           "passages_with_all_of_their_lines_shared": sum(1 for total, shared in with_lines if shared == total), "seconds": round(time.monotonic() - started, 1)}
    out["share_of_lines"] = out["lines_that_are_a_line_of_the_corpus"] / out["lines"] if out["lines"] else None
    os.makedirs(os.path.join(student, arguments.name, "audit"), mode=0o700, exist_ok=True)
    store.write_json(os.path.join(student, arguments.name, "audit", "lines.json"), out)
    print(json.dumps(out, indent=1))


def _records_work(texts):
    probes = _FORMS["forms"]
    holding, held = 0, set()
    for text in texts:
        found = [index for index, probe in enumerate(probes) if probe in text]
        if found:
            holding += 1
            held.update(found)
    return holding, sorted(held)


def records(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    started = time.monotonic()
    descriptions = collections.OrderedDict()
    for chunk in store.read_lines(os.path.join(data, "runs", "tuning", "haystack", "texts.jsonl")):
        if chunk.get("field") == "description":
            key = chunk["id"].rsplit("#", 2)[0]
            descriptions[key] = descriptions.get(key, "") + chunk["t"]
    probes = sorted({text[:RECORD_PROBE] for text in descriptions.values() if len(text.encode("utf-8", "surrogatepass")) >= LINE_BYTES})
    holding, held = 0, set()
    with multiprocessing.Pool(arguments.workers, initializer=_start, initargs=(probes,)) as pool:
        for count, found in pool.imap_unordered(_records_work, passage_chunks(os.path.join(student, arguments.name)), chunksize=1):
            holding += count
            held.update(found)
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "training_name": arguments.name, "records_with_a_description": len(descriptions),
           "descriptions_looked_for": len(probes), "probe_characters": RECORD_PROBE, "descriptions_a_passage_holds": len(held), "passages_that_hold_one": holding,
           "seconds": round(time.monotonic() - started, 1)}
    os.makedirs(os.path.join(student, arguments.name, "audit"), mode=0o700, exist_ok=True)
    store.write_json(os.path.join(student, arguments.name, "audit", "records.json"), out)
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
    two = commands.add_parser("lines")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--name", required=True)
    three = commands.add_parser("records")
    three.add_argument("--data-dir", required=True)
    three.add_argument("--student-dir", required=True)
    three.add_argument("--name", required=True)
    three.add_argument("--workers", required=True, type=int)
    arguments = parser.parse_args()
    {"queries": queries, "lines": lines, "records": records}[arguments.command](arguments)


if __name__ == "__main__":
    main()

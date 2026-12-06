#!/usr/bin/env python3
"""Embeds one table of texts of a run through a model server, as a service asks it, and keeps the vectors in the
layout of embed.py: <data-dir>/runs/<run>/vectors/<model>/<table>.f16.npy (2-byte floats, what rank.py reads) or
<table>.f32.npy (4-byte floats, what the server returned), one row per line of the table, in the table's order, at
the width the server gives. `--store f16+f32` keeps both from the same answers.

The request is the one a service sends to an OpenAI-compatible `/v1/embeddings`: `model`, `input` (the prompt of
the kind before each text: production's prompts of EmbeddingGemma 2, benchmark_eval), `encoding_format: float`, and
no `dimensions`. --batch texts go into one request, the table's texts longest first (ties in the table's order), so
that a rerun and another server get the same requests. --processes times --connections requests are open at once.

Every answer must be 200 with --stamp as its one `X-Embedding-Space` and one vector of one width per text. A request
that is refused (status 400, 413 or 422) is sent again one text at a time; a text that is refused alone keeps a row
of zeros, which has cosine 0 with every query, and is counted by its reason: the status, the server's error type and
whether the message names the context length. The messages are kept beside the vectors (private: a server may quote
its input) and never printed. Any other answer, or none, ends the run with exit status 1; a run that is started
again continues after the requests that were answered.

The server's `GET /version` must answer --runtime-version before anything is sent. Needs numpy; no GPU of its own.
Everything written is private; what is printed are counts, rates and times.
"""

import argparse
import http.client
import json
import multiprocessing
import os
import queue
import sys
import threading
import time
import urllib.parse

import numpy

import benchmark_eval
import store

STORED = {"f16": numpy.float16, "f32": numpy.float32}
PROMPTS = {"query": benchmark_eval.QUERY_PROMPT, "document": benchmark_eval.DOCUMENT_PROMPT}
STAMP_HEADER = "X-Embedding-Space"
REFUSAL_STATUSES = (400, 413, 422)
CONTEXT_LENGTH_WORDS = ("maximum context length", "maximum input length")
REPORT_SECONDS = 30
NORM_BOUNDS = (0.99, 1.01)


def table_texts(path):
    texts = []
    with open(path, "rb") as handle:
        for line in handle:
            value = json.loads(line)
            texts.append(value["t"] if "t" in value else value["text"])
    return texts


class Server:
    """One connection to the server; `ask` returns (status, stamps, body) of one POST of a JSON value."""

    def __init__(self, url, key, seconds):
        parts = urllib.parse.urlsplit(url)
        if parts.scheme != "http" or parts.path not in ("", "/"):
            raise SystemExit("refused: --url is http://host:port")
        self.host, self.port, self.key, self.seconds = parts.hostname, parts.port, key, seconds
        self.connection = None

    def ask(self, method, path, value):
        if self.connection is None:
            self.connection = http.client.HTTPConnection(self.host, self.port, timeout=self.seconds)
        headers = {"Authorization": "Bearer " + self.key}
        body = None
        if value is not None:
            body = json.dumps(value).encode("ascii")
            headers["Content-Type"] = "application/json"
        self.connection.request(method, path, body=body, headers=headers)
        response = self.connection.getresponse()
        return response.status, response.headers.get_all(STAMP_HEADER), response.read()


def reason_of(status, body):
    """The reason a refusal is counted under: nothing of the server's message but whether it names the context
    length. Also the message itself, for the private file."""
    kind, message = "no error object", ""
    try:
        error = json.loads(body)["error"]
        kind, message = str(error.get("type")), str(error.get("message"))
    except (ValueError, KeyError, TypeError, AttributeError):
        pass
    named = "names the context length" if any(words in message for words in CONTEXT_LENGTH_WORDS) else "another message"
    return "%d %s, %s" % (status, kind, named), message


def answered(server, model, stamp, inputs):
    """The vectors of one request (4-byte floats, one row per input); None when the server refused it, with the
    refusal's (status, body). Any other answer is an error of the run."""
    status, stamps, body = server.ask("POST", "/v1/embeddings", {"model": model, "input": inputs, "encoding_format": "float"})
    if status in REFUSAL_STATUSES:
        return None, (status, body)
    if status != 200:
        raise RuntimeError("the server answered a request with status %d" % status)
    if stamps != [stamp]:
        raise RuntimeError("an answer does not carry --stamp as its one %s" % STAMP_HEADER)
    data = sorted(json.loads(body)["data"], key=lambda entry: entry["index"])
    if [entry["index"] for entry in data] != list(range(len(inputs))):
        raise RuntimeError("an answer does not hold one vector per input")
    vectors = numpy.asarray([entry["embedding"] for entry in data], dtype=numpy.float32)
    if vectors.ndim != 2 or not numpy.isfinite(vectors).all():
        raise RuntimeError("an answer holds vectors of several widths or a number that is not finite")
    return vectors, None


def worker(arguments, key, prompt, requests, results):
    """One process: --connections threads, each with a connection of its own, take the process's requests in order
    and put (request number, vectors, refused) on `results`; an error ends the process's threads and is put as
    (None, text, None)."""
    pending = queue.SimpleQueue()
    for request in requests:
        pending.put(request)
    failed = threading.Event()

    def run():
        server = Server(arguments.url, key, arguments.request_seconds)
        try:
            while not failed.is_set():
                try:
                    number, texts = pending.get_nowait()
                except queue.Empty:
                    return
                inputs = [prompt + text for text in texts]
                vectors, refusal = answered(server, arguments.served_model, arguments.stamp, inputs)
                refused = []
                if vectors is None and len(inputs) == 1:
                    refused.append((0, *reason_of(*refusal)))
                elif vectors is None:
                    rows = []
                    for place, text in enumerate(inputs):
                        one, refusal = answered(server, arguments.served_model, arguments.stamp, [text])
                        if one is None:
                            refused.append((place, *reason_of(*refusal)))
                        rows.append(one)
                    kept = [row for row in rows if row is not None]
                    if kept:
                        width = kept[0].shape[1]
                        vectors = numpy.concatenate([row if row is not None else numpy.zeros((1, width), dtype=numpy.float32) for row in rows])
                results.put((number, vectors, refused))
        except Exception as error:  # every failure of a thread ends the run, with its kind and no text of an answer
            failed.set()
            results.put((None, "%s: %s" % (type(error).__name__, error), None))

    threads = [threading.Thread(target=run) for _ in range(arguments.connections)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--model", required=True, help="the name the vectors are kept under")
    parser.add_argument("--table", required=True, help="path of the table below the run, without .jsonl, e.g. chronicle/texts")
    parser.add_argument("--kind", required=True, choices=sorted(PROMPTS))
    parser.add_argument("--url", required=True, help="http://host:port of the model server")
    parser.add_argument("--served-model", required=True, help="the `model` of every request")
    parser.add_argument("--key-file", required=True, help="a file that holds the server's API key")
    parser.add_argument("--stamp", required=True, help="the manifest id every answer must carry")
    parser.add_argument("--runtime-version", required=True, help="what the server's GET /version must answer")
    parser.add_argument("--batch", required=True, type=int, help="texts to a request")
    parser.add_argument("--processes", required=True, type=int)
    parser.add_argument("--connections", required=True, type=int, help="requests open at once, per process")
    parser.add_argument("--request-seconds", required=True, type=float, help="the bound of one wait for the server")
    parser.add_argument("--store", required=True, choices=["f16", "f32", "f16+f32"])
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    directory = os.path.join(run, "vectors", arguments.model)
    stem = os.path.join(directory, arguments.table)
    os.makedirs(os.path.dirname(stem), mode=0o700, exist_ok=True)
    forms = arguments.store.split("+")
    with open(arguments.key_file, encoding="ascii") as handle:
        key = handle.read().strip()
    status, _, body = Server(arguments.url, key, arguments.request_seconds).ask("GET", "/version", None)
    if status != 200 or json.loads(body) != {"version": arguments.runtime_version}:
        raise SystemExit("refused: the server's GET /version does not answer %s" % arguments.runtime_version)
    texts = table_texts(os.path.join(run, arguments.table + ".jsonl"))
    order = sorted(range(len(texts)), key=lambda index: (-len(texts[index]), index))
    groups = [order[start:start + arguments.batch] for start in range(0, len(order), arguments.batch)]
    progress_path = stem + ".server.progress.json"
    done_path = stem + ".server.done.npy"
    refused_path = stem + ".server.refused.jsonl"
    identity = {"texts": len(texts), "batch": arguments.batch, "stamp": arguments.stamp, "runtime_version": arguments.runtime_version, "store": arguments.store}
    if os.path.exists(progress_path):
        progress = store.read_json(progress_path)
        if progress["identity"] != identity:
            raise SystemExit("refused: the table's earlier progress is of another table, server or form")
        done = numpy.load(done_path)
        vectors = {form: numpy.lib.format.open_memmap("%s.%s.npy.partial" % (stem, form), mode="r+") for form in forms}
        width = progress["width"]
    else:
        probe, refusal = answered(Server(arguments.url, key, arguments.request_seconds), arguments.served_model, arguments.stamp, [PROMPTS[arguments.kind] + "width"])
        if probe is None:
            raise SystemExit("refused: the server refuses a request of one short text")
        width = int(probe.shape[1])
        progress = {"identity": identity, "width": width, "seconds": 0.0}
        done = numpy.zeros(len(groups), dtype=bool)
        vectors = {form: numpy.lib.format.open_memmap("%s.%s.npy.partial" % (stem, form), mode="w+", dtype=STORED[form], shape=(len(texts), width)) for form in forms}
        numpy.save(done_path, done)
        store.write_json(progress_path, progress)
    todo = [(number, [texts[index] for index in group]) for number, group in enumerate(groups) if not done[number]]
    print("%s: %d texts in %d requests, %d requests to send, width %d" % (arguments.table, len(texts), len(groups), len(todo), width), flush=True)
    results = multiprocessing.Queue(maxsize=4 * arguments.processes * arguments.connections)
    workers = [multiprocessing.Process(target=worker, args=(arguments, key, PROMPTS[arguments.kind], todo[offset::arguments.processes], results), daemon=True)
               for offset in range(arguments.processes)]
    del texts
    started = reported = time.monotonic()
    for process in workers:
        process.start()
    sent, sent_texts, failure = 0, 0, None
    total_texts = sum(len(group) for number, group in enumerate(groups) if not done[number])

    def save():
        for form in forms:
            vectors[form].flush()
        numpy.save(done_path, done)
        progress["seconds"] += time.monotonic() - save.since
        save.since = time.monotonic()
        store.write_json(progress_path, progress)

    save.since = started
    while sent < len(todo) and failure is None:
        try:
            number, answer, refused = results.get(timeout=REPORT_SECONDS)
        except queue.Empty:
            if not any(process.is_alive() for process in workers):
                failure = "the workers ended before every request was answered"
            continue
        if number is None:
            failure = answer
            continue
        group = groups[number]
        if answer is not None:
            if answer.shape != (len(group), width):
                failure = "an answer's vectors are not of width %d" % width
                continue
            for form in forms:
                vectors[form][group] = answer.astype(STORED[form])
        else:
            for form in forms:
                vectors[form][group] = 0
        for place, reason, message in refused:
            store.append_line(refused_path, {"row": group[place], "reason": reason, "message": message})
        done[number] = True
        sent += 1
        sent_texts += len(group)
        if time.monotonic() - reported >= REPORT_SECONDS:
            reported = time.monotonic()
            save()
            rate = sent_texts / (reported - started)
            print("%s %d of %d texts of this start, %.0f texts a second, %.0f minutes left" % (
                time.strftime("%H:%M:%SZ", time.gmtime()), sent_texts, total_texts, rate, (total_texts - sent_texts) / rate / 60), flush=True)
    save()
    if failure is not None:
        for process in workers:
            process.terminate()
        raise SystemExit("stopped: %s (%d of %d requests of this start were answered and are kept)" % (failure, sent, len(todo)))
    for process in workers:
        process.join()
    refusals = {}
    refused_rows = set()
    for line in store.read_lines(refused_path):
        if line["row"] not in refused_rows:
            refused_rows.add(line["row"])
            refusals[line["reason"]] = refusals.get(line["reason"], 0) + 1
    rows = len(order)
    sample = numpy.asarray(vectors[forms[0]][:: max(1, rows // 20000)], dtype=numpy.float32)
    norms = numpy.linalg.norm(sample, axis=1)
    norms = norms[norms > 0]
    record = {"table": arguments.table, "served_model": arguments.served_model, "runtime_version": arguments.runtime_version, "stamp": arguments.stamp, "kind": arguments.kind,
              "rows": rows, "width": width, "batch": arguments.batch, "processes": arguments.processes, "connections": arguments.connections,
              "requests": len(groups), "seconds": round(progress["seconds"], 1), "refused_texts": len(refused_rows), "refused_by_reason": refusals,
              "norm_min": float(norms.min()), "norm_max": float(norms.max())}
    if not (NORM_BOUNDS[0] < record["norm_min"] and record["norm_max"] < NORM_BOUNDS[1]):
        raise SystemExit("refused: the server's vectors are not normalised")
    for form in forms:
        vectors[form].flush()
    del vectors
    for form in forms:
        path = "%s.%s.npy" % (stem, form)
        os.replace(path + ".partial", path)
        store.write_json(stem + (".json" if form == "f16" else ".%s.json" % form), {**record, "stored_as": form, "bytes": os.path.getsize(path)})
    for stale in (progress_path, done_path):
        os.remove(stale)
    print(json.dumps(record))


if __name__ == "__main__":
    main()
    sys.exit(0)

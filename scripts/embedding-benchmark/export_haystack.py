#!/usr/bin/env python3
"""Reads every Haystack record the configured account can read, archived ones included, through the configured
`haystack` client and writes it under <data-dir>/haystack/.

1. The list: `haystack search archived:all` in its default order, page by page (listing.jsonl; rewritten whole by
   each run: it is small and its cursor belongs to one walk).
2. Each listed record at the listed revision: `haystack get KEY --revision N` (records/<hash of the key>.json, the
   client's answer unchanged). A record written by an earlier run at the same revision is not read again.

The records are the ones of the moment of the run; their history is not read.

Bounds: --max-requests for the run, --max-response-bytes for an answer, --request-seconds for one client process,
--deadline-seconds for the run. A request that fails is written to failures.jsonl and nothing is retried within a
run. A run that leaves work ends 3.

Everything written is private.
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
import subprocess
import sys
import threading
import time

import store

PAGE = 100
EVERY_RECORD = "archived:all"
EXIT_INCOMPLETE = 3


class Refused(Exception):
    """A request was not made (a bound of the run was reached) or its answer was not usable."""


class Client:
    """The `haystack` command with the run's bounds. Counts every process it starts."""

    def __init__(self, max_requests, max_response_bytes, request_seconds):
        self.max_requests, self.max_response_bytes, self.request_seconds = max_requests, max_response_bytes, request_seconds
        self.requests = 0
        self.lock = threading.Lock()

    def read(self, *arguments):
        """The `result` of the client's JSON answer to one read; refused as export_chronicle.Client.read refuses."""
        with self.lock:
            if self.requests >= self.max_requests:
                raise Refused("the run's --max-requests is spent")
            self.requests += 1
        try:
            done = subprocess.run(["haystack", "--json", "--max-response-bytes", str(self.max_response_bytes), *arguments],
                                  stdin=subprocess.DEVNULL, capture_output=True, timeout=self.request_seconds)
        except subprocess.TimeoutExpired as error:
            raise Refused("client process exceeded --request-seconds") from error
        if done.returncode != 0:
            raise Refused("client exit %d: %s" % (done.returncode, done.stderr.decode("utf-8", "replace").strip()[:300]))
        answer = json.loads(done.stdout)
        if answer.get("ok") is not True:
            raise Refused("client answered without ok")
        return answer["result"]


def record_file(key):
    """The file name of a record: a hash, because a key holds characters a file name may not."""
    return hashlib.sha256(key.encode("utf-8")).hexdigest() + ".json"


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--workers", required=True, type=int)
    parser.add_argument("--max-requests", required=True, type=int)
    parser.add_argument("--max-response-bytes", required=True, type=int)
    parser.add_argument("--request-seconds", required=True, type=int)
    parser.add_argument("--deadline-seconds", required=True, type=int)
    arguments = parser.parse_args()
    started = time.monotonic()
    directory = os.path.join(store.require_data_dir(arguments.data_dir), "haystack")
    records_directory = os.path.join(directory, "records")
    os.makedirs(records_directory, mode=0o700, exist_ok=True)
    client = Client(arguments.max_requests, arguments.max_response_bytes, arguments.request_seconds)
    failures_path = os.path.join(directory, "failures.jsonl")

    items, cursor, listed = [], None, False
    try:
        while True:
            page = client.read("search", EVERY_RECORD, "--limit", str(PAGE), *(["--cursor", cursor] if cursor else []))
            items.extend(page["items"])
            cursor = page.get("cursor")
            if not cursor or not page["items"]:
                listed = True
                break
    except Refused as error:
        store.append_line(failures_path, {"what": "search", "page": len(items) // PAGE, "reason": str(error)})
    left = 0
    if listed:
        if len({item["key"] for item in items}) != len(items):
            raise SystemExit("the list names a record twice")
        store.write_lines(os.path.join(directory, "listing.jsonl"), items)
        failure_lock = threading.Lock()

        def export(item):
            path = os.path.join(records_directory, record_file(item["key"]))
            if os.path.exists(path) and store.read_json(path)["revision"] == item["revision"]:
                return True
            if time.monotonic() - started > arguments.deadline_seconds:
                return False
            try:
                record = client.read("get", item["key"], "--revision", str(item["revision"]))
                if record["key"] != item["key"] or record["revision"] != item["revision"]:
                    raise Refused("the answer is of another record or revision")
                json.loads(record["document"]["json"])
            except (Refused, KeyError, TypeError, ValueError) as error:
                with failure_lock:
                    store.append_line(failures_path, {"what": "get", "key": item["key"], "reason": "%s: %s" % (type(error).__name__, error)})
                return False
            store.write_json(path, record)
            return True

        with concurrent.futures.ThreadPoolExecutor(arguments.workers) as pool:
            left = sum(1 for done in pool.map(export, items) if not done)
    record = {"ended_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "list_read_to_its_end": listed,
              "listed": len(items) if listed else None, "records_left": left, "requests_this_run": client.requests,
              "seconds": round(time.monotonic() - started, 1)}
    store.append_line(os.path.join(directory, "runs.jsonl"), record)
    print(json.dumps(record, indent=1))
    sys.exit(0 if listed and left == 0 else EXIT_INCOMPLETE)


if __name__ == "__main__":
    main()

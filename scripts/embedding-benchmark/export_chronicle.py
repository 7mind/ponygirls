#!/usr/bin/env python3
"""Reads a sample of Chronicle's sessions with their published pieces through the configured `chronicle` client and
writes it under <data-dir>/chronicle/.

1. The frame: every page of `chronicle progress` (the indexing jobs the account can see, ordered by job id). The
   distinct session ids of the jobs are the frame; a session has a job for each revision that was indexed.
2. The sample: benchmark_data.draw_sample of the frame, drawn once and kept (sample.json).
3. For each sampled session and for no other: `chronicle session` (its source identity and published view) and
   every page of `chronicle chunks` under that view. A session without published pieces is written with its reason
   and not replaced.

Resumable: jobs.jsonl holds the pages read, sessions/<id>.json one finished session each; a rerun reads what is
missing. A request that fails is written to failures.jsonl and its session stays unwritten; nothing is retried
within a run, and the client's deadline is not raised.

Bounds: --max-requests for the run, --max-pieces-per-session (a longer session is written without pieces, with
that reason), --max-response-bytes for an answer, --request-seconds for one client process, --deadline-seconds for
the run (no session is started after it). A run that leaves work ends 3.

Everything written is private.
"""

import argparse
import concurrent.futures
import json
import os
import subprocess
import sys
import threading
import time

import benchmark_data
import store

PAGE = 100
# chronicle/server Check.page: the largest offset the job list answers.
MAX_JOB_OFFSET = 100000
EXIT_INCOMPLETE = 3
NOT_INDEXED = "no indexed revision"
NO_PIECES = "published view holds no piece"
OVER_BOUND = "more pieces than --max-pieces-per-session"


class Refused(Exception):
    """A request was not made (a bound of the run was reached) or its answer was not usable."""


class Client:
    """The `chronicle` command with the run's bounds. Counts every process it starts."""

    def __init__(self, max_requests, max_response_bytes, request_seconds):
        self.max_requests, self.max_response_bytes, self.request_seconds = max_requests, max_response_bytes, request_seconds
        self.requests = 0
        self.lock = threading.Lock()

    def read(self, *arguments):
        """The client's JSON answer to one read. Refused when the run's request bound is spent, when the client
        fails (its exit code and message are the reason) or when the answer is longer than the bound."""
        with self.lock:
            if self.requests >= self.max_requests:
                raise Refused("the run's --max-requests is spent")
            self.requests += 1
        try:
            done = subprocess.run(["chronicle", "--json", *arguments], stdin=subprocess.DEVNULL, capture_output=True, timeout=self.request_seconds)
        except subprocess.TimeoutExpired as error:
            raise Refused("client process exceeded --request-seconds") from error
        if done.returncode != 0:
            raise Refused("client exit %d: %s" % (done.returncode, done.stderr.decode("utf-8", "replace").strip()[:300]))
        if len(done.stdout) > self.max_response_bytes:
            raise Refused("answer of %d bytes exceeds --max-response-bytes" % len(done.stdout))
        return json.loads(done.stdout)


def read_jobs(client, directory):
    """Reads the job list to its end, continuing after the pages already in jobs.jsonl, and returns (pages, whether
    the end was reached). A page is {offset, total, jobs}; the end is a page with fewer than PAGE jobs."""
    pages, state = store.open_appended(os.path.join(directory, "jobs.jsonl"))
    with state:
        while not (pages and len(pages[-1]["jobs"]) < PAGE):
            offset = pages[-1]["offset"] + PAGE if pages else 0
            if offset > MAX_JOB_OFFSET:
                raise SystemExit("the job list is longer than the service pages through (offset %d)" % offset)
            try:
                result = client.read("progress", "--offset", str(offset), "--limit", str(PAGE))["Status"]["result"]
            except Refused as error:
                store.append_line(os.path.join(directory, "failures.jsonl"), {"what": "progress", "offset": offset, "reason": str(error)})
                return pages, False
            page = {"offset": offset, "total": result["total"], "jobs": result["jobs"]}
            state.write(json.dumps(page) + "\n")
            pages.append(page)
        state.flush()
        os.fsync(state.fileno())
    return pages, True


def read_session(client, session_id, max_pieces):
    """One sampled session: its metadata, source identity and view, and all pieces of that view in their order, or
    the reason it has none."""
    session = client.read("session", session_id)["Session"]["result"]["session"]
    out = {"id": session_id, "session": session, "pieces": [], "reason": None}
    if session.get("indexedRevision") is None:
        out["reason"] = NOT_INDEXED
        return out
    view = session["view"]
    pin = ["--revision", str(view["revision"])] + (["--generation", view["generationId"]] if view.get("generationId") else [])
    total = None
    while total is None or len(out["pieces"]) < total:
        page = client.read("chunks", session_id, *pin, "--offset", str(len(out["pieces"])), "--limit", str(PAGE))["Chunks"]["result"]
        if total is None:
            total = page["total"]
            if total > max_pieces:
                out["reason"], out["piece_total"] = OVER_BOUND, total
                return out
        if page["total"] != total or page["view"] != view or (total > 0 and not page["chunks"]):
            raise Refused("the pages of a pinned view disagree (total, view or an empty page before the end)")
        out["pieces"].extend({"id": piece["id"], "text": piece["text"], "summary": piece["summary"], "tags": piece["tags"],
                              "spans": piece["spans"]} for piece in page["chunks"])
    if len({piece["id"] for piece in out["pieces"]}) != total:
        raise Refused("the pages of a pinned view repeat or miss a piece")
    if total == 0:
        out["reason"] = NO_PIECES
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--workers", required=True, type=int)
    parser.add_argument("--max-requests", required=True, type=int)
    parser.add_argument("--max-pieces-per-session", required=True, type=int)
    parser.add_argument("--max-response-bytes", required=True, type=int)
    parser.add_argument("--request-seconds", required=True, type=int)
    parser.add_argument("--deadline-seconds", required=True, type=int)
    arguments = parser.parse_args()
    started = time.monotonic()
    directory = os.path.join(store.require_data_dir(arguments.data_dir), "chronicle")
    sessions_directory = os.path.join(directory, "sessions")
    os.makedirs(sessions_directory, mode=0o700, exist_ok=True)
    client = Client(arguments.max_requests, arguments.max_response_bytes, arguments.request_seconds)
    failures_path = os.path.join(directory, "failures.jsonl")

    pages, listed = read_jobs(client, directory)
    record = {"job_list_read_to_its_end": listed, "job_pages": len(pages)}
    sample_path = os.path.join(directory, "sample.json")
    if listed and not os.path.exists(sample_path):
        jobs = {job["id"]: job for page in pages for job in page["jobs"]}
        frame = sorted({job["sessionId"] for job in jobs.values()})
        try:
            total_after = client.read("progress", "--offset", "0", "--limit", "1")["Status"]["result"]["total"]
        except Refused as error:
            raise SystemExit("the job list's total after the read could not be read: %s" % error)
        states = {}
        for job in jobs.values():
            states[job["state"]] = states.get(job["state"], 0) + 1
        store.write_json(sample_path, {
            "seed": benchmark_data.SAMPLE_SEED, "size": benchmark_data.SAMPLE_SIZE,
            "job_total_before": pages[0]["total"], "job_total_after": total_after,
            "jobs_read": sum(len(page["jobs"]) for page in pages), "distinct_jobs": len(jobs), "jobs_by_state": states,
            "frame_sessions": len(frame), "frame": frame,
            "sample": benchmark_data.draw_sample(frame, benchmark_data.SAMPLE_SIZE, benchmark_data.SAMPLE_SEED)})

    left = 0
    if os.path.exists(sample_path):
        sample = store.read_json(sample_path)["sample"]
        todo = [session_id for session_id in sample if not os.path.exists(os.path.join(sessions_directory, session_id + ".json"))]
        failure_lock = threading.Lock()

        def export(session_id):
            if time.monotonic() - started > arguments.deadline_seconds:
                return False
            try:
                session = read_session(client, session_id, arguments.max_pieces_per_session)
            except (Refused, KeyError, TypeError, ValueError) as error:
                with failure_lock:
                    store.append_line(failures_path, {"what": "session", "id": session_id, "reason": "%s: %s" % (type(error).__name__, error)})
                return False
            store.write_json(os.path.join(sessions_directory, session_id + ".json"), session)
            return True

        with concurrent.futures.ThreadPoolExecutor(arguments.workers) as pool:
            left = sum(1 for done in pool.map(export, todo) if not done)
        record.update({"sampled": len(sample), "sessions_written_before_this_run": len(sample) - len(todo),
                       "sessions_written_this_run": len(todo) - left, "sessions_left": left})
    record.update({"requests_this_run": client.requests, "seconds": round(time.monotonic() - started, 1),
                   "ended_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})
    store.append_line(os.path.join(directory, "runs.jsonl"), record)
    print(json.dumps(record, indent=1))
    sys.exit(0 if listed and left == 0 else EXIT_INCOMPLETE)


if __name__ == "__main__":
    main()

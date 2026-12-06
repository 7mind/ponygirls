#!/usr/bin/env python3
"""Reads the Pi session transcripts of this host once and writes, under <data-dir>/transcripts/, the frame of
sessions (producer session id, first and last timestamp, family) and the search calls agents made.

Which files: what Chronicle's collector takes as Pi transcripts (chronicle/collector/src/discovery.ts): `*.jsonl`
at depth 1 or 2 under the main root, and `<root>/sessions/<agent>/<file>.jsonl` under the subagents root. Symbolic
links are not followed.

Resumable: transcripts/files.jsonl holds one line per file read, keyed by path, size and modification time; a run
reads only files that are new or changed and then writes sessions.jsonl, calls.jsonl and record.json from all lines.
A file that no longer exists drops out of the outputs. The files the outputs were made from (those found by this
run, each as it was last read) are an output too, transcripts/scanned-files.jsonl: what is derived later from "the
scan" (a family of sessions, for one) is derived from that list and not from the files that exist then. The record
names when the run began: every file was found, and its size and time compared, after that instant. A scan is made
after its limit: while the host's clock is before --until, it refuses before it lists or opens anything.

Bounds: --max-files (more files found: refused before reading), --max-line-bytes (a longer line is counted and
skipped), --deadline-seconds (no file is started after it; the run then ends 3 and a later run continues).

Everything written is private: it names sessions and holds query texts.
"""

import argparse
import json
import multiprocessing
import os
import sys
import time

import benchmark_data
import store

MAIN = "main"
SUBAGENT = "subagent"
RESTORED_PREFIX = "restored-"
EXIT_INCOMPLETE = 3
# The form of a line of files.jsonl; a line of another form is not used and its file is read again.
STATE_FORMAT = 2


def discover(main_root, subagents_root):
    """The transcript files as (kind, family directory, agent directory, path); the two directories are None for a
    main session. Sorted by path."""
    found = []

    def entries(directory):
        with os.scandir(directory) as scan:
            return sorted(scan, key=lambda entry: entry.name)

    def transcript(entry):
        return entry.name.endswith(".jsonl") and entry.is_file(follow_symlinks=False)

    for entry in entries(main_root):
        if transcript(entry):
            found.append((MAIN, None, None, entry.path))
        elif entry.is_dir(follow_symlinks=False):
            found.extend((MAIN, None, None, inner.path) for inner in entries(entry.path) if transcript(inner))
    for root in entries(subagents_root):
        sessions = os.path.join(root.path, "sessions")
        if not root.is_dir(follow_symlinks=False) or not os.path.isdir(sessions) or os.path.islink(sessions):
            continue
        for agent in entries(sessions):
            if agent.is_dir(follow_symlinks=False):
                found.extend((SUBAGENT, root.name, agent.name, inner.path) for inner in entries(agent.path) if transcript(inner))
    return sorted(found, key=lambda item: item[3])


def read_transcript(job):
    """One file's line of files.jsonl. Every line of the file is parsed as JSON: the first gives the session's id,
    every record its time, an assistant's record its search calls."""
    kind, family_directory, agent_directory, path, max_line_bytes = job
    before = os.stat(path)
    line = {"format": STATE_FORMAT, "path": path, "size": before.st_size, "mtime_ns": before.st_mtime_ns, "kind": kind,
            "family_directory": family_directory, "agent_directory": agent_directory,
            "restored": os.path.basename(path).startswith(RESTORED_PREFIX),
            "session_id": None, "parent_session": None, "first_ms": None, "last_ms": None,
            "records": 0, "unparsed_lines": 0, "oversize_lines": 0, "calls": []}
    with open(path, "rb") as handle:
        index = -1
        while True:
            raw = handle.readline(max_line_bytes + 1)
            if not raw:
                break
            index += 1
            if len(raw) > max_line_bytes and not raw.endswith(b"\n"):
                line["oversize_lines"] += 1
                while True:
                    rest = handle.readline(max_line_bytes)
                    if not rest or rest.endswith(b"\n"):
                        break
                continue
            if not raw.strip():
                continue
            try:
                record = json.loads(raw)
            except (ValueError, RecursionError):
                line["unparsed_lines"] += 1
                continue
            line["records"] += 1
            if not isinstance(record, dict):
                continue
            if index == 0:
                line["session_id"] = benchmark_data.session_header_id(record)
                parent = record.get("parentSession")
                line["parent_session"] = parent if isinstance(parent, str) and parent else None
            moment = benchmark_data.record_time_ms(record)
            if moment is not None:
                line["first_ms"] = moment if line["first_ms"] is None else min(line["first_ms"], moment)
                line["last_ms"] = moment if line["last_ms"] is None else max(line["last_ms"], moment)
            for call in benchmark_data.search_calls(record):
                call["record_index"] = index
                line["calls"].append(call)
    after = os.stat(path)
    line["changed_while_read"] = (after.st_size, after.st_mtime_ns) != (before.st_size, before.st_mtime_ns)
    return line


def scanned_files(lines):
    """The lines of scanned-files.jsonl: one per file the outputs were made from, as it was read, without its
    calls (those are in calls.jsonl)."""
    return [{name: value for name, value in line.items() if name != "calls"} for line in lines]


def family_of(line):
    """The family of a file's session, from its path: a subagent's file belongs to the root whose directory holds it;
    a main session is the root of its own family, named by its session id (the harness names a root's subagent
    directory by that id; record.json counts how often that holds)."""
    return line["family_directory"] if line["kind"] == SUBAGENT else line["session_id"]


def frame(lines):
    """One session per producer session id over the files that have one: the earliest first and the latest last
    timestamp of its files, and the families of its files (more than one when files of two roots carry the id)."""
    sessions = {}
    for line in lines:
        if line["session_id"] is None:
            continue
        session = sessions.setdefault(line["session_id"], {"id": line["session_id"], "first_ms": None, "last_ms": None,
                                                           "families": set(), "kinds": set(), "files": 0, "restored_files": 0})
        session["files"] += 1
        session["restored_files"] += 1 if line["restored"] else 0
        session["families"].add(family_of(line))
        session["kinds"].add(line["kind"])
        if line["first_ms"] is not None:
            session["first_ms"] = line["first_ms"] if session["first_ms"] is None else min(session["first_ms"], line["first_ms"])
            session["last_ms"] = line["last_ms"] if session["last_ms"] is None else max(session["last_ms"], line["last_ms"])
    return [dict(session, families=sorted(session["families"]), kinds=sorted(session["kinds"]))
            for _, session in sorted(sessions.items())]


def all_calls(lines, until_ms):
    """Every search call before `until_ms` of the files that have a session id, with the id and family of the session
    it was asked in; and the counts of the calls left out, by reason."""
    calls, left_out = [], {"file without session id": 0, "call without time": 0, "at or after the limit": 0}
    for line in lines:
        for call in line["calls"]:
            if line["session_id"] is None:
                left_out["file without session id"] += 1
            elif call["asked_at_ms"] is None:
                left_out["call without time"] += 1
            elif call["asked_at_ms"] >= until_ms:
                left_out["at or after the limit"] += 1
            else:
                calls.append(dict(call, asked_in=line["session_id"], asked_in_family=family_of(line), asked_in_kind=line["kind"]))
    calls.sort(key=lambda call: (call["service"], call["asked_at_ms"], call["asked_in"], call["record_index"]))
    return calls, left_out


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--main-root", required=True, help="the directory of main sessions, ~/.pi/agent/sessions")
    parser.add_argument("--subagents-root", required=True, help="the directory of subagent runs, ~/.pi/agent/subagents")
    parser.add_argument("--until", required=True, help="ISO-8601 instant with offset: calls at or after it are not taken")
    parser.add_argument("--workers", required=True, type=int)
    parser.add_argument("--max-files", required=True, type=int)
    parser.add_argument("--max-line-bytes", required=True, type=int)
    parser.add_argument("--deadline-seconds", required=True, type=int)
    scan(parser.parse_args())


def clock():
    """The host's clock, in seconds since the epoch."""
    return time.time()


def scan(arguments):
    """One scan, with the command's arguments. A scan is made after its limit: while the clock is before it, the
    scan refuses before it lists or opens anything (a transcript read before the limit can lack calls made before
    the limit, and a scan started early reads calls that nothing may read yet)."""
    until_ms = benchmark_data.instant_ms(arguments.until)
    if clock() * 1000 < until_ms:
        raise SystemExit("refused: the scan's limit (%s) is still to come; a scan is made after its limit, and before it nothing is listed or opened" % arguments.until)
    started = time.monotonic()
    began_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    directory = os.path.join(store.require_data_dir(arguments.data_dir), "transcripts")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    state_path = os.path.join(directory, "files.jsonl")

    files = discover(os.path.expanduser(arguments.main_root), os.path.expanduser(arguments.subagents_root))
    if len(files) > arguments.max_files:
        sys.exit("refused: %d transcript files, more than --max-files %d" % (len(files), arguments.max_files))
    earlier, state = store.open_appended(state_path)
    known = {line["path"]: line for line in earlier if line.get("format") == STATE_FORMAT}
    jobs = []
    for kind, family_directory, agent_directory, path in files:
        status = os.stat(path)
        seen = known.get(path)
        if seen is None or (seen["size"], seen["mtime_ns"]) != (status.st_size, status.st_mtime_ns):
            jobs.append((kind, family_directory, agent_directory, path, arguments.max_line_bytes))
    # Largest first: the long files then do not all end up on one worker at the end.
    jobs.sort(key=lambda job: -os.stat(job[3]).st_size)

    read_now, not_started = 0, 0
    with state, multiprocessing.Pool(arguments.workers) as pool:
        results = pool.imap_unordered(read_transcript, jobs, chunksize=1)
        for _ in jobs:
            if time.monotonic() - started > arguments.deadline_seconds:
                not_started = len(jobs) - read_now
                pool.terminate()
                break
            line = next(results)
            state.write(json.dumps(line) + "\n")
            known[line["path"]] = line
            read_now += 1
        state.flush()
        os.fsync(state.fileno())

    present = {path for _, _, _, path in files}
    lines = [line for path, line in sorted(known.items()) if path in present]
    sessions = frame(lines)
    calls, left_out = all_calls(lines, until_ms)
    queries = benchmark_data.distinct_queries(calls)
    splits = {}
    for service in (benchmark_data.CHRONICLE, benchmark_data.HAYSTACK):
        splits.update(benchmark_data.split_by_time([query for query in queries if query["service"] == service]))
    families = {call["asked_in"]: call["asked_in_family"] for call in calls}
    queries = [dict(query, split=splits[query["id"]], asked_in_family=families[query["asked_in"]]) for query in queries]

    main_ids = {line["session_id"] for line in lines if line["kind"] == MAIN and line["session_id"] is not None}
    subagent_roots = {line["family_directory"] for line in lines if line["kind"] == SUBAGENT}
    record = {
        "began_at": began_at, "written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "until": arguments.until,
        "complete": not_started == 0, "files_found": len(files), "files_read_this_run": read_now,
        "files_not_started_before_the_deadline": not_started, "files_in_outputs": len(lines),
        "files_by_kind": {kind: sum(1 for line in lines if line["kind"] == kind) for kind in (MAIN, SUBAGENT)},
        "bytes": sum(line["size"] for line in lines),
        "restored_files": sum(1 for line in lines if line["restored"]),
        "files_without_session_id": sum(1 for line in lines if line["session_id"] is None),
        "files_with_unparsed_lines": sum(1 for line in lines if line["unparsed_lines"] > 0),
        "unparsed_lines": sum(line["unparsed_lines"] for line in lines),
        "files_with_oversize_lines": sum(1 for line in lines if line["oversize_lines"] > 0),
        "files_without_any_time": sum(1 for line in lines if line["first_ms"] is None),
        "files_changed_while_read": sum(1 for line in lines if line["changed_while_read"]),
        "sessions": len(sessions),
        "sessions_with_several_files": sum(1 for session in sessions if session["files"] > 1),
        "sessions_with_several_families": sum(1 for session in sessions if len(session["families"]) > 1),
        "sessions_without_time": sum(1 for session in sessions if session["last_ms"] is None),
        "subagent_root_directories": len(subagent_roots),
        "subagent_root_directories_named_by_a_main_session_id": len(subagent_roots & main_ids),
        "calls": len(calls), "calls_left_out": left_out, "queries": len(queries),
        "max_line_bytes": arguments.max_line_bytes, "seconds": round(time.monotonic() - started, 1),
    }
    store.write_lines(os.path.join(directory, "scanned-files.jsonl"), scanned_files(lines))
    store.write_lines(os.path.join(directory, "sessions.jsonl"), sessions)
    store.write_lines(os.path.join(directory, "calls.jsonl"), calls)
    store.write_lines(os.path.join(directory, "queries.jsonl"), queries)
    store.write_json(os.path.join(directory, "record.json"), record)
    print(json.dumps(record, indent=1))
    sys.exit(0 if not_started == 0 else EXIT_INCOMPLETE)


if __name__ == "__main__":
    main()

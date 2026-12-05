#!/usr/bin/env python3
"""The sessions the student is trained on (unit B3): the scans of the transcripts, the list of sessions that pass
the plan's rules with the reserve of families, and what of an export is kept (amendments A1 and A5 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12).

    scan   reads every Pi transcript of this host once (the benchmark's discovery and reader, unchanged) and writes
           <student-dir>/scans/<name>/files.jsonl: per file its size, modification time, session id, root, parent
           session and first and last record time. Nothing of a search call is written. A scan is made once under
           a name; an incomplete scan writes nothing and ends 3.
    list   applies the rules (a), (b), (c) to the sessions of Chronicle's frame outside the benchmark's sample
           (their identity and piece counts were read before: chronicle/listing.jsonl, totals.jsonl), with the
           times and families of one scan; counts the three residues of the reserve; with --write, writes
           chronicle/list.json and chronicle/sample.json (the sessions that the benchmark's export_chronicle.py then
           reads with --data-dir <student-dir>: one session a producer id).
    keep   after the export and a second scan: which exported sessions stayed the same between the two scans, and
           which of their pieces are of transcript records written before the cut; writes chronicle/kept.json.

Everything written is private. Standard output holds counts only.
"""

import argparse
import collections
import json
import multiprocessing
import os
import sys
import time

import benchmark_data
import scan_transcripts
import store
import student_data

EXIT_INCOMPLETE = 3
RESIDUES = range(student_data.RESERVE_MODULUS)
NO_FAMILY = "without a transcript on this host, hence without a family"


def utc_now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def read_scan(student, name):
    """(the file lines of a scan, its record). Refused when the scan is not there or not complete."""
    directory = os.path.join(student, "scans", name)
    record_path = os.path.join(directory, "record.json")
    if not os.path.exists(record_path) or not store.read_json(record_path)["complete"]:
        raise SystemExit("refused: scan %s is not there or not complete" % name)
    return store.read_lines(os.path.join(directory, "files.jsonl")), store.read_json(record_path)


def scan(arguments):
    started_at, started = utc_now(), time.monotonic()
    directory = os.path.join(store.require_data_dir(arguments.student_dir), "scans", arguments.name)
    if os.path.exists(os.path.join(directory, "record.json")):
        raise SystemExit("refused: a scan named %s exists; a scan is made once under a name" % arguments.name)
    os.makedirs(directory, mode=0o700, exist_ok=True)
    files = scan_transcripts.discover(os.path.expanduser(arguments.main_root), os.path.expanduser(arguments.subagents_root))
    if len(files) > arguments.max_files:
        raise SystemExit("refused: %d transcript files, more than --max-files %d" % (len(files), arguments.max_files))
    jobs = [(kind, family_directory, agent_directory, path, arguments.max_line_bytes) for kind, family_directory, agent_directory, path in files]
    # Largest first, as the benchmark's scan: the long files then do not all end up on one worker at the end.
    jobs.sort(key=lambda job: -os.stat(job[3]).st_size)
    lines = []
    with multiprocessing.Pool(arguments.workers) as pool:
        results = pool.imap_unordered(scan_transcripts.read_transcript, jobs, chunksize=1)
        for _ in jobs:
            if time.monotonic() - started > arguments.deadline_seconds:
                pool.terminate()
                print(json.dumps({"complete": False, "files_found": len(jobs), "files_read": len(lines)}))
                sys.exit(EXIT_INCOMPLETE)
            line = next(results)
            del line["calls"]
            lines.append(line)
    lines.sort(key=lambda line: line["path"])
    sessions = student_data.scanned_sessions(lines)
    record = {"complete": True, "name": arguments.name, "started_at": started_at, "ended_at": utc_now(), "seconds": round(time.monotonic() - started, 1),
              "files": len(lines), "bytes": sum(line["size"] for line in lines),
              "files_without_session_id": sum(1 for line in lines if line["session_id"] is None),
              "files_without_any_time": sum(1 for line in lines if line["last_ms"] is None),
              "files_changed_while_read": sum(1 for line in lines if line["changed_while_read"]),
              "files_with_unparsed_lines": sum(1 for line in lines if line["unparsed_lines"] > 0),
              "files_with_oversize_lines": sum(1 for line in lines if line["oversize_lines"] > 0),
              "files_that_name_a_parent_session": sum(1 for line in lines if line["parent_session"]),
              "sessions": len(sessions), "sessions_with_several_roots": sum(1 for session in sessions.values() if len(session["roots"]) > 1),
              "sessions_that_name_a_scanned_parent": sum(1 for session in sessions.values() if session["parents"]),
              "families": len(set(student_data.family_components(sessions).values())), "max_line_bytes": arguments.max_line_bytes}
    store.write_lines(os.path.join(directory, "files.jsonl"), lines)
    store.write_json(os.path.join(directory, "record.json"), record)
    print(json.dumps(record, indent=1))


def corpus_and_asking(data):
    """(the corpus's sessions [session id, producer id, pieces], the producer ids of all sampled sessions, the
    producer ids under which a benchmark query was asked). Of a query only the asking session's id is read."""
    sample = store.read_json(os.path.join(data, "chronicle", "sample.json"))
    run_sessions = store.read_lines(os.path.join(data, "runs", "tuning", "chronicle", "sessions.jsonl"))
    corpus = [[session["id"], session["group"], session["pieces"]] for session in run_sessions]
    sampled_producers = {producer for _, producer, _ in corpus}
    with_pieces = {session_id for session_id, _, _ in corpus}
    for session_id in sample["sample"]:
        if session_id not in with_pieces:
            sampled_producers.add(store.read_json(os.path.join(data, "chronicle", "sessions", session_id + ".json"))["session"]["source"]["producerSessionId"])
    asking = {call["asked_in"] for call in store.read_lines(os.path.join(data, "transcripts", "calls.jsonl"))}
    return sample, corpus, sampled_producers, asking


def reserved_corpus(corpus, family_of, reserved_families, training_families):
    """The corpus's sessions by what their family is to training: counts of sessions and pieces."""
    kinds = collections.OrderedDict((name, [0, 0]) for name in ("of a reserved family", "of another family without a training session",
                                                                "of a family with a training session", NO_FAMILY))
    for _, producer, pieces in corpus:
        family = family_of.get(producer)
        kind = (NO_FAMILY if family is None else "of a reserved family" if family in reserved_families
                else "of a family with a training session" if family in training_families else "of another family without a training session")
        kinds[kind][0] += 1
        kinds[kind][1] += pieces
    return {name: {"sessions": sessions, "pieces": pieces} for name, (sessions, pieces) in kinds.items()}


def listing(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    lines, scan_record = read_scan(student, arguments.scan)
    sessions = student_data.scanned_sessions(lines)
    family_of = student_data.family_components(sessions)
    sample, corpus, sampled_producers, asking = corpus_and_asking(data)
    listed = {line["id"]: line for line in store.read_lines(os.path.join(student, "chronicle", "listing.jsonl"))}
    totals = {line["id"]: line["total"] for line in store.read_lines(os.path.join(student, "chronicle", "totals.jsonl"))}
    outside = sorted(set(sample["frame"]) - set(sample["sample"]))
    reasons, passing = collections.OrderedDict(), []
    for name in ("outside the sample", "not listed", student_data.SAMPLED_PRODUCER, student_data.NO_TRANSCRIPT, student_data.ASKED,
                 student_data.UNTIMED, student_data.CHANGED_WHILE_READ, student_data.NOT_BEFORE_CUT, "passes (a), (b), (c)"):
        reasons[name] = 0
    for session_id in outside:
        reasons["outside the sample"] += 1
        line = listed.get(session_id)
        if line is None:
            reasons["not listed"] += 1
            continue
        reason = student_data.exclusion(line["format"], line["producer"], sessions.get(line["producer"]), sampled_producers, asking, student_data.CUT_MS)
        reasons[reason if reason else "passes (a), (b), (c)"] += 1
        if reason is None:
            passing.append(session_id)
    corpus_sessions_of = collections.Counter(family_of[producer] for _, producer, _ in corpus if producer in family_of)

    def residue_counts(residue):
        reserved_families = student_data.reserved(corpus_sessions_of, student_data.RESERVE_MODULUS, residue)
        training = [session_id for session_id in passing if family_of[listed[session_id]["producer"]] not in reserved_families]
        producers = {listed[session_id]["producer"] for session_id in training}
        families = {family_of[producer] for producer in producers}
        read = student_data.one_session_a_producer([(session_id, listed[session_id]["producer"], totals.get(session_id)) for session_id in training])
        passing_families = {family_of[listed[session_id]["producer"]] for session_id in passing}
        counts = {"reserved_families": len(reserved_families), "reserved_families_with_a_passing_session": len(reserved_families & passing_families),
                  "passing_sessions_of_reserved_families": len(passing) - len(training), "training_sessions": len(training),
                  "training_producer_ids": len(producers), "training_families": len(families),
                  "training_families_with_a_corpus_session": len(families & set(corpus_sessions_of)),
                  "training_sessions_of_families_with_a_corpus_session": sum(1 for session_id in training if family_of[listed[session_id]["producer"]] in corpus_sessions_of),
                  "producer_ids_with_several_sessions": sum(1 for count in collections.Counter(listed[session_id]["producer"] for session_id in training).values() if count > 1),
                  "sessions_to_read": len(read), "producer_ids_without_an_indexed_session": len(producers) - len(read),
                  "pieces_of_all_training_sessions": sum(totals[session_id] for session_id in training if totals.get(session_id) is not None),
                  "pieces_to_read": sum(totals[session_id] for session_id in read.values()),
                  "corpus": reserved_corpus(corpus, family_of, reserved_families, families)}
        return counts, reserved_families, read

    by_residue = {residue: residue_counts(residue) for residue in RESIDUES}
    most = max(RESIDUES, key=lambda residue: (by_residue[residue][0]["training_producer_ids"], -residue))
    passing_producers = {listed[session_id]["producer"] for session_id in passing}
    named_parents = {named for session in sessions.values() for named in session["parents"]}
    out = {"scan": arguments.scan, "scan_ended_at": scan_record["ended_at"], "cut": student_data.CUT, "rules": reasons,
           "passing_producer_ids": len(passing_producers), "passing_families": len({family_of[producer] for producer in passing_producers}),
           "passing_producer_ids_that_name_or_are_a_parent_session": sum(1 for producer in passing_producers if sessions[producer]["parents"] or producer in named_parents),
           "scanned_sessions_with_several_roots": scan_record["sessions_with_several_roots"],
           "scanned_sessions_that_name_a_scanned_parent": scan_record["sessions_that_name_a_scanned_parent"],
           "corpus_sessions": len(corpus), "corpus_families": len(corpus_sessions_of), "residue_with_the_most_training_producer_ids": most,
           "residues": {str(residue): by_residue[residue][0] for residue in RESIDUES}}
    if most != student_data.RESERVE_RESIDUE:
        print(json.dumps(out, indent=1))
        raise SystemExit("refused: residue %d leaves the most training producer ids, the plan's is %d" % (most, student_data.RESERVE_RESIDUE))
    if arguments.write:
        _, reserved_families, read = by_residue[student_data.RESERVE_RESIDUE]
        to_read = {session_id: {"producer": producer, "family": family_of[producer], "pieces_listed": totals[session_id]} for producer, session_id in sorted(read.items())}
        store.write_json(os.path.join(student, "chronicle", "list.json"), {
            "scan": arguments.scan, "cut": student_data.CUT, "modulus": student_data.RESERVE_MODULUS, "residue": student_data.RESERVE_RESIDUE,
            "written_at": utc_now(), "counts": out, "reserved_families": sorted(reserved_families),
            "family_of_corpus_producer": {producer: family_of.get(producer) for _, producer, _ in corpus}, "sessions": to_read})
        store.write_json(os.path.join(student, "chronicle", "sample.json"), {
            "note": "not the benchmark's sample: the sessions unit B3 reads with export_chronicle.py --data-dir <this directory>; from list.json",
            "sample": sorted(to_read)})
    print(json.dumps(out, indent=1))


def record_times(path, max_line_bytes):
    """{record id: time in milliseconds or None} of one transcript file: every record that has a string `id`, the
    session's header apart. A line that is longer than the bound or is not JSON holds no record."""
    times = {}
    with open(path, "rb") as handle:
        while True:
            raw = handle.readline(max_line_bytes + 1)
            if not raw:
                break
            if len(raw) > max_line_bytes and not raw.endswith(b"\n"):
                while True:
                    rest = handle.readline(max_line_bytes)
                    if not rest or rest.endswith(b"\n"):
                        break
                continue
            try:
                record = json.loads(raw)
            except (ValueError, RecursionError):
                continue
            if not isinstance(record, dict) or not isinstance(record.get("id"), str) or record.get("type") == "session":
                continue
            student_data.add_record_time(times, record["id"], benchmark_data.record_time_ms(record))
    return times


OTHER_PRODUCER = "its export names another producer id than the list"


def keep_session(job):
    """One exported session against its transcript files: (session id, why it is not kept or None, the verdict of
    each piece in the export's order, the published view the pieces are of). `job`: (session id, path of the
    export, the producer id the list has for it, the files [path, size, mtime_ns] both scans agree on, the bound
    of a line)."""
    session_id, export_path, producer, files, max_line_bytes = job
    per_file = []
    for path, size, mtime_ns in files:
        try:
            status = os.stat(path)
        except OSError:
            return session_id, student_data.FILES_DIFFER, [], None
        if (status.st_size, status.st_mtime_ns) != (size, mtime_ns):
            return session_id, student_data.FILES_DIFFER, [], None
        per_file.append(record_times(path, max_line_bytes))
        status = os.stat(path)
        if (status.st_size, status.st_mtime_ns) != (size, mtime_ns):
            return session_id, student_data.FILES_DIFFER, [], None
    times = student_data.merged_record_times(per_file)
    exported = store.read_json(export_path)
    if exported["id"] != session_id or exported["session"]["source"]["producerSessionId"] != producer:
        return session_id, OTHER_PRODUCER, [], None
    view = exported["session"].get("view") or {}
    verdicts = [student_data.piece_verdict([span["messageId"] for span in piece["spans"]], times, student_data.CUT_MS) for piece in exported["pieces"]]
    return session_id, None, verdicts, [view.get("revision"), view.get("generationId")]


def keep(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    plan = store.read_json(os.path.join(student, "chronicle", "list.json"))
    before = student_data.scanned_sessions(read_scan(student, plan["scan"])[0])
    after_lines, after_record = read_scan(student, arguments.after)
    after = student_data.scanned_sessions(after_lines)
    sessions_directory = os.path.join(student, "chronicle", "sessions")
    left_out, jobs = collections.OrderedDict(), []
    for name in ("not exported", "exported without pieces", OTHER_PRODUCER, student_data.MISSING_FROM_A_SCAN, student_data.FILES_DIFFER, student_data.UNTIMED,
                 student_data.CHANGED_WHILE_READ, student_data.LAST_DIFFERS, student_data.NOT_BEFORE_CUT, "its family differs between the two scans",
                 "no piece of it is kept"):
        left_out[name] = 0
    family_after = student_data.family_components(after)
    for session_id, entry in sorted(plan["sessions"].items()):
        producer = entry["producer"]
        path = os.path.join(sessions_directory, session_id + ".json")
        reason = student_data.unstable(before.get(producer), after.get(producer), student_data.CUT_MS)
        if reason is None and family_after[producer] != entry["family"]:
            reason = "its family differs between the two scans"
        if reason is None and not os.path.exists(path):
            reason = "not exported"
        if reason is not None:
            left_out[reason] += 1
            continue
        jobs.append((session_id, path, producer, after[producer]["files"], arguments.max_line_bytes))
    kept, verdicts = {}, collections.Counter()
    with multiprocessing.Pool(arguments.workers) as pool:
        for session_id, reason, pieces, view in pool.imap_unordered(keep_session, jobs, chunksize=4):
            if reason is None and not pieces:
                reason = "exported without pieces"
            if reason is None and student_data.PIECE_KEPT not in pieces:
                reason = "no piece of it is kept"
            if reason is not None:
                left_out[reason] += 1
                continue
            verdicts.update(pieces)
            entry = plan["sessions"][session_id]
            kept[session_id] = {"producer": entry["producer"], "family": entry["family"], "view": view, "pieces": len(pieces), "pieces_listed": entry["pieces_listed"],
                                "pieces_left_out": [index for index, verdict in enumerate(pieces) if verdict != student_data.PIECE_KEPT]}
    training_families = {entry["family"] for entry in kept.values()}
    _, corpus, _, _ = corpus_and_asking(data)
    family_of_corpus = {producer: family for producer, family in plan["family_of_corpus_producer"].items() if family is not None}
    moved = sum(1 for producer, family in family_of_corpus.items() if family_after.get(producer) != family)
    counts = {"scan_before": plan["scan"], "scan_after": arguments.after, "scan_after_ended_at": after_record["ended_at"], "sessions_listed": len(plan["sessions"]),
              "sessions_left_out": left_out, "sessions_kept": len(kept), "producer_ids_kept": len({entry["producer"] for entry in kept.values()}),
              "kept_sessions_whose_exported_pieces_are_not_as_many_as_listed": sum(1 for entry in kept.values() if entry["pieces"] != entry["pieces_listed"]),
              "families_kept": len(training_families), "pieces_of_kept_sessions": dict(sorted(verdicts.items())),
              "corpus_sessions_whose_family_differs_between_the_two_scans": moved,
              "corpus": reserved_corpus(corpus, family_of_corpus, set(plan["reserved_families"]), training_families)}
    store.write_json(os.path.join(student, "chronicle", "kept.json"), {"written_at": utc_now(), "counts": counts, "sessions": dict(sorted(kept.items()))})
    print(json.dumps(counts, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("scan")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--name", required=True)
    one.add_argument("--main-root", required=True, help="the directory of main sessions, ~/.pi/agent/sessions")
    one.add_argument("--subagents-root", required=True, help="the directory of subagent runs, ~/.pi/agent/subagents")
    one.add_argument("--workers", required=True, type=int)
    one.add_argument("--max-files", required=True, type=int)
    one.add_argument("--max-line-bytes", required=True, type=int)
    one.add_argument("--deadline-seconds", required=True, type=int)
    two = commands.add_parser("list")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--scan", required=True)
    two.add_argument("--write", action="store_true")
    three = commands.add_parser("keep")
    three.add_argument("--data-dir", required=True)
    three.add_argument("--student-dir", required=True)
    three.add_argument("--after", required=True, help="the scan made after the export")
    three.add_argument("--workers", required=True, type=int)
    three.add_argument("--max-line-bytes", required=True, type=int)
    arguments = parser.parse_args()
    {"scan": scan, "list": listing, "keep": keep}[arguments.command](arguments)


if __name__ == "__main__":
    main()

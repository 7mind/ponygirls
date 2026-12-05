#!/usr/bin/env python3
"""Counts of the benchmark's dataset, as JSON on standard output: what the dataset report states. Reads the data
directory and writes nothing. The output holds counts, byte lengths, months, modes and reasons the scripts define;
no text of a query, a piece or a record, no id and no path.
"""

import argparse
import json
import os
import sys

import benchmark_data
import export_haystack
import store

CANDIDATE_FLOOR = 100
SERVICES = (benchmark_data.CHRONICLE, benchmark_data.HAYSTACK)


def tally(values):
    counts = {}
    for value in values:
        counts[value] = counts.get(value, 0) + 1
    return dict(sorted(counts.items()))


def utf8_bytes(text):
    """The length of a text in UTF-8; half of a surrogate pair counts three bytes, as the replacement character
    does."""
    return len(text.encode("utf-8", "surrogatepass"))


def query_counts(calls, queries):
    out = {}
    for service in SERVICES:
        of_calls = [call for call in calls if call["service"] == service]
        of_queries = [query for query in queries if query["service"] == service]
        embedding = [query for query in of_queries if query["mode"] in benchmark_data.EMBEDDING_MODES]
        out[service] = {
            "calls": len(of_calls), "calls_by_mode": tally(call["mode"] for call in of_calls),
            "calls_by_month": tally(benchmark_data.month_of(call["asked_at_ms"]) for call in of_calls),
            "calls_by_kind_of_session": tally(call["asked_in_kind"] for call in of_calls),
            "sessions_that_asked": len({call["asked_in"] for call in of_calls}),
            "families_that_asked": len({call["asked_in_family"] for call in of_calls}),
            "calls_with_an_argument_besides_query_and_mode": tally(name for call in of_calls for name in call["other_arguments"]),
            "distinct_queries": len(of_queries), "queries_by_mode_of_the_earliest_call": tally(query["mode"] for query in of_queries),
            "queries_by_month": tally(benchmark_data.month_of(query["asked_at_ms"]) for query in of_queries),
            "queries_asked_more_than_once": sum(1 for query in of_queries if query["calls"] > 1),
            "queries_asked_in_more_than_one_mode": sum(1 for query in of_queries if len(query["modes"]) > 1),
            "queries_whose_earliest_call_is_semantic_or_hybrid": len(embedding),
            "queries_with_any_semantic_or_hybrid_call": sum(1 for query in of_queries if benchmark_data.EMBEDDING_MODES & set(query["modes"])),
            "split": tally(query["split"] for query in of_queries),
            "split_of_semantic_or_hybrid": tally(query["split"] for query in embedding),
            "query_bytes": benchmark_data.distribution([utf8_bytes(query["query"]) for query in of_queries]),
        }
    return out


def chronicle_counts(directory, frame, queries):
    """The sample's counts, and for each Chronicle query how many sampled sessions with pieces are its candidates."""
    if not os.path.exists(os.path.join(directory, "sample.json")):
        return {"sample": "not drawn"}
    sample = store.read_json(os.path.join(directory, "sample.json"))
    local = {session["id"]: session for session in frame}
    out = {key: sample[key] for key in ("seed", "size", "job_total_before", "job_total_after", "jobs_read", "distinct_jobs", "jobs_by_state", "frame_sessions")}
    out["sampled"] = len(sample["sample"])
    piece_bytes, summary_bytes, pieces_per_session, outcomes, formats, joined = [], [], [], [], [], []
    with_pieces = {"with a transcript on this host": 0, "without": 0}
    candidates_of = []
    for session_id in sample["sample"]:
        path = os.path.join(directory, "sessions", session_id + ".json")
        if not os.path.exists(path):
            outcomes.append("not read (see failures)")
            continue
        session = store.read_json(path)
        outcomes.append(session["reason"] if session["reason"] else "pieces read")
        source = session["session"]["source"]
        formats.append("%s%s" % (source["format"], ", sub-agent" if source.get("subagentId") else ""))
        transcript = local.get(source["producerSessionId"])
        joined.append("transcript on this host" if transcript else "no transcript on this host")
        if not session["pieces"]:
            continue
        with_pieces["with a transcript on this host" if transcript else "without"] += 1
        pieces_per_session.append(len(session["pieces"]))
        piece_bytes.extend(utf8_bytes(piece["text"]) for piece in session["pieces"])
        summary_bytes.extend(utf8_bytes(piece["summary"]) for piece in session["pieces"])
        if transcript:
            candidates_of.append((transcript["last_ms"], transcript["families"]))
    out.update({"sessions_by_outcome": tally(outcomes), "sessions_read_by_format": tally(formats), "sessions_read_by_join": tally(joined),
                "sessions_with_pieces": with_pieces, "pieces": len(piece_bytes), "pieces_per_session": benchmark_data.distribution(pieces_per_session),
                "piece_text_bytes": benchmark_data.distribution(piece_bytes), "piece_summary_bytes": benchmark_data.distribution(summary_bytes),
                "failures_recorded": tally(failure["what"] for failure in store.read_lines(os.path.join(directory, "failures.jsonl")))})
    per_query = {}
    for query in queries:
        if query["service"] != benchmark_data.CHRONICLE:
            continue
        count = sum(1 for last_ms, families in candidates_of if benchmark_data.is_candidate(query["asked_at_ms"], query["asked_in_family"], last_ms, families))
        per_query.setdefault(query["split"], []).append(count)
        per_query.setdefault("all", []).append(count)
        if query["mode"] in benchmark_data.EMBEDDING_MODES:
            per_query.setdefault("semantic or hybrid, " + query["split"], []).append(count)
    out["candidate_sessions_per_query"] = {name: dict(benchmark_data.distribution(counts), queries_with_at_least_100=sum(1 for count in counts if count >= CANDIDATE_FLOOR),
                                                      queries_with_none=sum(1 for count in counts if count == 0)) for name, counts in sorted(per_query.items())}
    return out


def haystack_counts(directory):
    listing = store.read_lines(os.path.join(directory, "listing.jsonl"))
    chunk_bytes, fields, chunks_per_record, missing, refused = [], [], [], 0, 0
    for item in listing:
        path = os.path.join(directory, "records", export_haystack.record_file(item["key"]))
        if not os.path.exists(path):
            missing += 1
            continue
        try:
            chunks = benchmark_data.haystack_chunks(json.loads(store.read_json(path)["document"]["json"]), benchmark_data.HAYSTACK_MAX_CHUNK_BYTES)
        except benchmark_data.Malformed:
            refused += 1
            continue
        chunks_per_record.append(len(chunks))
        fields.extend(chunk["field"] for chunk in chunks)
        chunk_bytes.extend(utf8_bytes(chunk["text"]) for chunk in chunks)
    return {"records_listed": len(listing), "records_by_status": tally(item["status"] for item in listing), "records_by_type": tally(item["docType"] for item in listing),
            "records_not_read": missing, "records_of_another_form": refused, "chunks": len(chunk_bytes), "chunks_by_field": tally(fields),
            "chunks_per_record": benchmark_data.distribution(chunks_per_record), "chunk_bytes": benchmark_data.distribution(chunk_bytes),
            "chunks_cut_at_the_byte_bound": sum(1 for size in chunk_bytes if size > benchmark_data.HAYSTACK_MAX_CHUNK_BYTES - 4),
            "failures_recorded": tally(failure["what"] for failure in store.read_lines(os.path.join(directory, "failures.jsonl")))}


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    arguments = parser.parse_args()
    root = store.require_data_dir(arguments.data_dir)
    transcripts = os.path.join(root, "transcripts")
    frame = store.read_lines(os.path.join(transcripts, "sessions.jsonl"))
    calls = store.read_lines(os.path.join(transcripts, "calls.jsonl"))
    queries = store.read_lines(os.path.join(transcripts, "queries.jsonl"))
    json.dump({"transcripts": store.read_json(os.path.join(transcripts, "record.json")),
               "local_sessions": {"count": len(frame), "by_kind": tally("+".join(session["kinds"]) for session in frame)},
               "queries": query_counts(calls, queries),
               "chronicle": chronicle_counts(os.path.join(root, "chronicle"), frame, queries),
               "haystack": haystack_counts(os.path.join(root, "haystack"))}, sys.stdout, indent=1)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()

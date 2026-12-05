#!/usr/bin/env python3
"""Lays out one run of the benchmark under <data-dir>/runs/<run>/ from the dataset of part A: the corpora as tables
in a fixed order, and the tuning queries of the slices R, T and H with the sessions (records) each may find.

    chronicle/sessions.jsonl   one line per session with pieces: its place, identity, times, family, project, group
    chronicle/texts.jsonl      one line per piece, in the order of the sessions and of their pieces: its text "t",
                               its summary "s" and its id
    haystack/records.jsonl     one line per record; haystack/texts.jsonl one line per chunk
    queries/<slice>.jsonl      one line per tuning query: its text, its candidates (places of sessions or records),
                               and whether it is scored (at least MIN_CANDIDATES candidates)
    prepare.json               counts, and the identity of the exports the tables were made of (the store of grades
                               is bound to one such identity)

Held-out queries are never read past their split: this script takes the lines whose split is "tuning" and nothing
of the others reaches a run. --session-step N keeps every Nth session with pieces (1: all; a smoke run takes fewer);
--query-limit N keeps a seeded draw of N queries of each slice (0: all).

Everything written is private.
"""

import argparse
import json
import os

import benchmark_data
import benchmark_eval
import export_haystack
import store

SLICES = ("R", "T", "H")


def chronicle_tables(data, directory, step):
    frame = {session["id"]: session for session in store.read_lines(os.path.join(data, "transcripts", "sessions.jsonl"))}
    sample = store.read_json(os.path.join(data, "chronicle", "sample.json"))["sample"]
    sessions, kept, exported_sessions = [], 0, []
    with open(os.path.join(directory, "texts.jsonl.tmp"), "w", encoding="ascii") as texts:
        pieces = 0
        for session_id in sample:
            exported = store.read_json(os.path.join(data, "chronicle", "sessions", session_id + ".json"))
            view = exported["session"]["view"]
            exported_sessions.append([session_id, view["revision"], view["generationId"], len(exported["pieces"])])
            if not exported["pieces"]:
                continue
            kept += 1
            if (kept - 1) % step != 0:
                continue
            info = exported["session"]
            local = frame.get(info["source"]["producerSessionId"])
            started = info["metadata"].get("startedAt")
            sessions.append({"place": len(sessions), "id": session_id, "group": info["source"]["producerSessionId"],
                             "project": info["metadata"].get("project"), "started_ms": benchmark_data.instant_ms(started) if started else None,
                             "last_ms": local["last_ms"] if local else None, "families": local["families"] if local else [],
                             "first_piece": pieces, "pieces": len(exported["pieces"])})
            for piece in exported["pieces"]:
                texts.write(json.dumps({"t": piece["text"], "s": piece["summary"], "id": session_id + "/" + piece["id"]}) + "\n")
            pieces += len(exported["pieces"])
        texts.flush()
        os.fsync(texts.fileno())
    os.replace(os.path.join(directory, "texts.jsonl.tmp"), os.path.join(directory, "texts.jsonl"))
    store.write_lines(os.path.join(directory, "sessions.jsonl"), sessions)
    return sessions, pieces, exported_sessions


def haystack_tables(data, directory):
    records, texts, exported_records = [], [], []
    for item in sorted(store.read_lines(os.path.join(data, "haystack", "listing.jsonl")), key=lambda item: item["key"]):
        record = store.read_json(os.path.join(data, "haystack", "records", export_haystack.record_file(item["key"])))
        chunks = benchmark_data.haystack_chunks(json.loads(record["document"]["json"]), benchmark_data.HAYSTACK_MAX_CHUNK_BYTES)
        exported_records.append([record["key"], record["revision"]])
        records.append({"place": len(records), "key": item["key"], "project": item["project"], "status": item["status"],
                        "created_ms": benchmark_data.instant_ms(record["metadata"]["createdAt"]), "first_piece": len(texts), "pieces": len(chunks)})
        texts.extend({"t": chunk["text"], "s": "", "id": "%s#%s#%d" % (item["key"], chunk["pointer"], chunk["part"]), "field": chunk["field"]} for chunk in chunks)
    store.write_lines(os.path.join(directory, "records.jsonl"), records)
    store.write_lines(os.path.join(directory, "texts.jsonl"), texts)
    return records, len(texts), exported_records


def slice_queries(name, tuning, sessions, records, limit):
    """The queries of one slice with their candidates. R: Chronicle's queries on Chronicle's sessions with the call's
    filters; T: Haystack's queries on Chronicle's sessions with the time and family rule only; H: Haystack's queries
    on Haystack's records."""
    service = benchmark_data.CHRONICLE if name == "R" else benchmark_data.HAYSTACK
    queries = [query for query in tuning if query["service"] == service]
    if limit:
        chosen = set(benchmark_data.draw_sample([query["id"] for query in queries], limit, benchmark_data.SAMPLE_SEED))
        queries = [query for query in queries if query["id"] in chosen]
    out = []
    for query in queries:
        if name == "H":
            candidates = [record["place"] for record in records if benchmark_eval.haystack_candidate(query, record)]
        else:
            candidates = [session["place"] for session in sessions if benchmark_eval.chronicle_candidate(query, session, name == "R")]
        # A call without a mode is the tool's default, hybrid (ruling 2); "mode_named" keeps what the call said.
        mode = "hybrid" if query["mode"] == benchmark_data.MODE_NOT_GIVEN else query["mode"]
        out.append({"id": query["id"], "slice": name, "text": query["query"], "mode": mode, "mode_named": query["mode"] != benchmark_data.MODE_NOT_GIVEN,
                    "candidates": candidates, "scored": len(candidates) >= benchmark_eval.MIN_CANDIDATES})
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--session-step", required=True, type=int)
    parser.add_argument("--query-limit", required=True, type=int)
    parser.add_argument("--slices", required=True, help="comma-separated, of R,T,H")
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", arguments.run)
    for part in ("chronicle", "haystack", "queries"):
        os.makedirs(os.path.join(run, part), mode=0o700, exist_ok=True)
    slices = arguments.slices.split(",")
    if not slices or any(name not in SLICES for name in slices):
        raise SystemExit("--slices names R, T, H")
    sessions, pieces, exported_sessions = chronicle_tables(data, os.path.join(run, "chronicle"), arguments.session_step)
    records, chunks, exported_records = haystack_tables(data, os.path.join(run, "haystack"))
    tuning = [query for query in store.read_lines(os.path.join(data, "transcripts", "queries.jsonl")) if query["split"] == benchmark_data.TUNING]
    record = {"run": arguments.run, "session_step": arguments.session_step, "query_limit": arguments.query_limit, "sessions": len(sessions),
              "pieces": pieces, "records": len(records), "chunks": chunks, "slices": {},
              "exports": benchmark_eval.exports_identity(exported_sessions, exported_records)}
    for name in slices:
        queries = slice_queries(name, tuning, sessions, records, arguments.query_limit)
        store.write_lines(os.path.join(run, "queries", name + ".jsonl"), queries)
        counts = sorted(len(query["candidates"]) for query in queries)
        record["slices"][name] = {"queries": len(queries), "scored": sum(1 for query in queries if query["scored"]),
                                  "left_out_for_fewer_than_%d_candidates" % benchmark_eval.MIN_CANDIDATES: sum(1 for query in queries if not query["scored"]),
                                  "candidates": benchmark_data.distribution(counts)}
    store.write_json(os.path.join(run, "prepare.json"), record)
    print(json.dumps(record, indent=1))


if __name__ == "__main__":
    main()

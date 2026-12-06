#!/usr/bin/env python3
"""The final test of the student unit: its queries, its synthetic slices and the gate of its one run (amendments A3,
A4 and A6 of docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12). The final test is one
run, of the checkpoint that was chosen, as it was scored when it was chosen, over queries that nothing before the
choice has read.

    queries   refuses without the recorded choice, and unless the scan it reads was made for the window's end and
              began after it (a file read before the end can lack calls made before the end). Everything it takes
              from transcripts it takes from that scan's outputs, the campaign's family among it (the scan's own
              list of the files its outputs were made from): a transcript that is removed after the scan changes
              nothing. From that scan's calls (scan_transcripts.py into a directory of its own, --until the
              window's end): the campaign's calls are removed, then queries of equal text are made one (the
              benchmark's rule); a query is of the cohort `held-out` (first asked before the benchmark's limit, and
              held out by the benchmark's split) or `later` (first asked in the window); a query whose folded
              text, whatever its service, equals a tuning query, a query of slice S or a written training query is
              dropped. Lays out <student-dir>/runs/<run>: the benchmark's export of the corpora, with each
              session's last timestamp and families from the new scan, and the tables R, T and H with their
              candidates by the benchmark's rule. Counts by cohort and by reason; nothing of a query is printed.
    draw      A6: the pieces of the two new synthetic slices. S2: SYNTHETIC_FINAL pieces by seed S2_SEED from the
              corpus's pieces of 400 bytes or more that were not drawn for slice S; S2r: as many by S2R_SEED from
              such pieces of the reserved corpus that were drawn neither for S nor for S2.
    write     writes the queries of a drawn slice with slice S's prompt, sampling and filters (one GPU), drops a
              query whose folded text equals a query of S, of the tuning split or a written training query, and
              lays the slice out as its run's table S: S2 in the final run, then S2r in the reserved final run. S2r
              also drops a query equal to a query of S2, which it reads from S2's own table: S2r is refused until
              S2's table and its record are there. A slice's record is written after its table; a slice whose
              table is there without its record was stopped, and is written again.

No table is read as empty because it is not there: every table the final test reads must exist and hold as many
lines as the record of the run that wrote it says (required_lines, counted_lines).
    manifest  refuses without the recorded choice (<student-dir>/choice.json with a chosen run). Hashes the chosen
              run's delivered directory again and refuses unless every file is as student_deliver.py recorded it
              before the run was scored, and as the choice recorded it. Then names in one manifest the choice,
              every file of the delivered directory with its SHA-256, and every input of the final run (the scan
              of the transcripts, the query tables, the corpus export) by SHA-256. Where
              <student-dir>/final/manifest.json exists, it goes on (ends 0) only if the manifest made now is
              identical to it in every member: a resumed run. Otherwise it refuses and names what differs; a report
              of a final run whose identity cannot be shown withholds the verdict.

The inputs are named on the command line as name=path; a path is a file. Nothing here needs a GPU or a model
library. Standard output holds names, digests and counts.
"""

import argparse
import collections
import json
import os
import random
import sys
import time

import benchmark_data
import benchmark_eval
import store
import student_data
import student_deliver

NO_CHOICE = "refused: no recorded choice; the final test is of a chosen checkpoint, and none was chosen"

# The window of the later queries (the coordinator's ruling 5): from the benchmark's limit until 72 hours after it.
LIMIT = "2026-12-05T01:00:00Z"
WINDOW_END = "2026-12-08T01:00:00Z"
LIMIT_MS, WINDOW_END_MS = benchmark_data.instant_ms(LIMIT), benchmark_data.instant_ms(WINDOW_END)
HELD_OUT_COHORT, LATER_COHORT = "held-out", "later"
# The two runs of the final test below <student-dir>/runs: over the whole corpus, and over the reserved corpus.
FINAL_RUN, FINAL_RESERVED_RUN = "final", "final-reserved"
SYNTHETIC_FINAL = 3000
S2_SEED, S2R_SEED = 20261207, 20261208

# Why a query of the scan that is no tuning query of the benchmark is not in the final test, in the order tested.
NOT_IN_THE_DATASET = "first asked before the limit and not in the benchmark's dataset"
EQUALS_TUNING = "its folded text equals a tuning query"
EQUALS_S = "its folded text equals a query of slice S"
EQUALS_TRAINING = "its folded text equals a written training query"


def final_queries(calls, campaign_sessions, held_out_ids, tuning_ids, tuning_texts, synthetic_texts, training_texts):
    """The queries of the final test, from the calls of the final scan (each with service, query, mode,
    asked_at_ms, asked_in, other_arguments; all before the window's end).

    The campaign's calls (those asked in a session of `campaign_sessions`) are removed first; then queries of
    equal text and service are made one, the earliest call standing for each (benchmark_data.distinct_queries). A
    query first asked before the limit is of the held-out cohort when the benchmark's split held it out; it is no
    test query when it is a tuning query, or when the benchmark's dataset does not hold it. A query first asked at
    or after the limit is of the later cohort. Last, a query whose folded text is in `tuning_texts`,
    `synthetic_texts` or `training_texts` (sets of folded texts) is dropped, whatever its service.

    Returns (the queries, each with its cohort; the counts: calls and queries removed with the campaign, queries
    by cohort, queries left out by reason and cohort)."""
    removed = [call for call in calls if call["asked_in"] in campaign_sessions]
    counted = benchmark_data.distinct_queries([call for call in calls if call["asked_in"] not in campaign_sessions])
    counted_ids = {query["id"] for query in counted}
    only_campaign = [query for query in benchmark_data.distinct_queries(removed) if query["id"] not in counted_ids]
    queries, left_out, kept_ids = [], collections.Counter(), set()
    for query in counted:
        before = query["asked_at_ms"] < LIMIT_MS
        cohort = HELD_OUT_COHORT if before else LATER_COHORT
        form = student_data.folded(query["query"])
        if before and query["id"] in tuning_ids:
            continue
        if before and query["id"] not in held_out_ids:
            reason = NOT_IN_THE_DATASET
        elif form in tuning_texts:
            reason = EQUALS_TUNING
        elif form in synthetic_texts:
            reason = EQUALS_S
        elif form in training_texts:
            reason = EQUALS_TRAINING
        else:
            queries.append(dict(query, cohort=cohort))
            kept_ids.add(query["id"])
            continue
        left_out["%s: %s" % (cohort, reason)] += 1
    counts = {"calls": len(calls), "calls_of_the_campaign_removed": len(removed),
              "queries_asked_in_the_campaign_s_sessions_alone": {
                  "held out by the benchmark": sum(1 for query in only_campaign if query["id"] in held_out_ids),
                  "first asked in the window": sum(1 for query in only_campaign if query["asked_at_ms"] >= LIMIT_MS),
                  "other": sum(1 for query in only_campaign if query["id"] not in held_out_ids and query["asked_at_ms"] < LIMIT_MS)},
              "held_out_queries_of_the_benchmark": len(held_out_ids), "held_out_queries_of_the_benchmark_not_in_the_test": len(held_out_ids - kept_ids),
              "queries": {cohort: {service: sum(1 for query in queries if query["cohort"] == cohort and query["service"] == service)
                                   for service in (benchmark_data.CHRONICLE, benchmark_data.HAYSTACK)} for cohort in (HELD_OUT_COHORT, LATER_COHORT)},
              "left_out": dict(sorted(left_out.items()))}
    return queries, counts


def draw_synthetic(eligible, excluded, count, seed):
    """The pieces of a new synthetic slice: a seeded draw of `count` of the eligible pieces that are not excluded
    (those drawn for slice S, and for the other new slice when it was drawn before). Sorted."""
    pool = sorted(set(eligible) - set(excluded))
    if len(pool) < count:
        raise ValueError("fewer eligible pieces than the slice draws")
    return sorted(random.Random(seed).sample(pool, count))


def synthetic_drop(text, texts_of):
    """Why a written query of a new synthetic slice is dropped, or None: its folded text equals a query of the first
    set of `texts_of` that holds it. `texts_of`: [(reason, set of folded texts), ...] in the order of the reasons."""
    form = student_data.folded(text)
    for reason, texts in texts_of:
        if form in texts:
            return reason
    return None


def scan_gate(record, end, end_ms):
    """Refuses the scan of a record unless it is complete, was made with the window's end as its limit, began after
    that instant and ended after it. A scan that began before the end can have read a file before a call made
    before the end was written to it."""
    if not record.get("complete") or benchmark_data.instant_ms(record["until"]) != end_ms or benchmark_data.instant_ms(record["written_at"]) < end_ms:
        raise SystemExit("refused: the scan must be complete, made after the window's end (%s) and with that instant as its limit" % end)
    if "began_at" not in record or benchmark_data.instant_ms(record["began_at"]) < end_ms:
        raise SystemExit("refused: the scan began before the window's end (%s), or does not say when it began" % end)


def recorded_choice(student):
    """The recorded choice; refused when there is none or when no checkpoint was chosen."""
    path = os.path.join(student, "choice.json")
    if not os.path.exists(path):
        raise SystemExit(NO_CHOICE)
    choice = store.read_json(path)
    if not choice.get("chosen"):
        raise SystemExit(NO_CHOICE)
    return choice


def folded_texts(lines):
    return {student_data.folded(line["text"]) for line in lines}


def exclusion_tables(data, student, train):
    """The tables whose texts a query of the final test may not equal, each with the number of lines the record of
    the run that wrote it gives it: {name: (path, count, the record's path)} for the tuning queries of R, T and H,
    the queries of slice S and the written training queries."""
    theirs = os.path.join(data, "runs", "tuning")
    prepared_path, s_path, fq_path = os.path.join(theirs, "prepare.json"), os.path.join(theirs, "queries", "S.record.json"), os.path.join(student, train, "fq", "record.json")
    prepared = store.required_json(prepared_path)
    out = {"tuning/" + name: (os.path.join(theirs, "queries", name + ".jsonl"), prepared["slices"][name]["queries"], prepared_path) for name in ("R", "T", "H")}
    out["tuning/S"] = (os.path.join(theirs, "queries", "S.jsonl"), store.required_json(s_path)["written"], s_path)
    out["training"] = (os.path.join(student, train, "fq", "queries.jsonl"), store.required_json(fq_path)["queries"], fq_path)
    return out


def known_texts(data, student, train):
    """The folded texts a query of the final test may not equal: (of the tuning queries, of slice S, of the written
    training queries), and the SHA-256 of each table they were read from ({name: digest}). A table that is not
    there, or that holds another number of lines than its record says, is a refusal that names it."""
    texts, digests = {}, {}
    for name, (path, count, said_by) in exclusion_tables(data, student, train).items():
        texts[name] = folded_texts(store.counted_lines(path, count, said_by))
        digests[name] = student_deliver.sha256_of(path)
    return texts["tuning/R"] | texts["tuning/T"] | texts["tuning/H"], texts["tuning/S"], texts["training"], digests


def queries(arguments):
    import prepare_run
    import student_runs
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    recorded_choice(student)
    scan = os.path.join(store.require_data_dir(arguments.scan_dir), "transcripts")
    record = store.required_json(os.path.join(scan, "record.json"))
    scan_gate(record, WINDOW_END, WINDOW_END_MS)
    run = os.path.join(student, "runs", FINAL_RUN)
    if os.path.exists(os.path.join(run, "queries", "record.json")):
        raise SystemExit("refused: the final run's queries are laid out; they are laid out once")
    # The families are those of the scan: of the files its outputs were made from, as the scan itself listed them.
    scanned = store.required_lines(os.path.join(scan, "scanned-files.jsonl"))
    if len(scanned) != record["files_in_outputs"] or len({line["path"] for line in scanned}) != len(scanned):
        raise SystemExit("refused: the scan's list of files is not the one its record counts")
    family_of = student_data.family_components(student_data.scanned_sessions(scanned))
    if arguments.campaign_session not in family_of:
        raise SystemExit("refused: the campaign's session is not in the scan")
    campaign = {session for session, family in family_of.items() if family == family_of[arguments.campaign_session]}
    calls = store.counted_lines(os.path.join(scan, "calls.jsonl"), record["calls"], "the scan's record")
    asked_family = {call["asked_in"]: call["asked_in_family"] for call in calls}
    dataset_record = os.path.join(data, "transcripts", "record.json")
    dataset = store.counted_lines(os.path.join(data, "transcripts", "queries.jsonl"), store.required_json(dataset_record)["queries"], dataset_record)
    held_out = {query["id"] for query in dataset if query["split"] == benchmark_data.HELD_OUT}
    tuning = {query["id"] for query in dataset if query["split"] == benchmark_data.TUNING}
    tuning_texts, synthetic_texts, training_texts, exclusion_digests = known_texts(data, student, arguments.train)
    chosen, counts = final_queries(calls, campaign, held_out, tuning, tuning_texts, synthetic_texts, training_texts)
    chosen = [dict(query, asked_in_family=asked_family[query["asked_in"]], cluster=family_of.get(query["asked_in"], asked_family[query["asked_in"]])) for query in chosen]
    # The corpora: the benchmark's export, each session with its last timestamp and families from this scan.
    frame = {session["id"]: session for session in store.counted_lines(os.path.join(scan, "sessions.jsonl"), record["sessions"], "the scan's record")}
    theirs = os.path.join(data, "runs", "tuning")
    prepared = store.required_json(os.path.join(theirs, "prepare.json"))
    exported = store.counted_lines(os.path.join(theirs, "chronicle", "sessions.jsonl"), prepared["sessions"], "prepare.json")
    records = store.counted_lines(os.path.join(theirs, "haystack", "records.jsonl"), prepared["records"], "prepare.json")
    for part in ("chronicle", "queries", "vectors"):
        os.makedirs(os.path.join(run, part), mode=0o700, exist_ok=True)
    sessions = []
    for session in exported:
        local = frame.get(session["group"])
        sessions.append(dict(session, last_ms=local["last_ms"] if local else None, families=local["families"] if local else []))
    store.write_lines(os.path.join(run, "chronicle", "sessions.jsonl"), sessions)
    student_runs.link(os.path.join(theirs, "chronicle", "texts.jsonl"), os.path.join(run, "chronicle", "texts.jsonl"))
    student_runs.link(os.path.join(theirs, "haystack"), os.path.join(run, "haystack"))
    # The corpora's vectors of every model the unit's tuning run holds (the benchmark's and the unit's own): the
    # corpus is the same export, so they are the same vectors; a model's query vectors are embedded anew.
    scored = os.path.join(student, "runs", "tuning", "vectors")
    for model in sorted(os.listdir(scored)):
        os.makedirs(os.path.join(run, "vectors", model), mode=0o700, exist_ok=True)
        for corpus in ("chronicle", "haystack"):
            if os.path.exists(os.path.join(scored, model, corpus)):
                student_runs.link(os.path.realpath(os.path.join(scored, model, corpus)), os.path.join(run, "vectors", model, corpus))
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": FINAL_RUN, "window": [LIMIT, WINDOW_END], "scan_written_at": record["written_at"],
           "sessions_of_the_campaign": len(campaign), "counts": counts, "slices": {}, "exclusion_tables": exclusion_digests,
           "corpus_sessions_whose_last_timestamp_changed": sum(1 for old, new in zip(exported, sessions) if old["last_ms"] != new["last_ms"])}
    meta = {query["id"]: {"id": query["id"], "service": query["service"], "cohort": query["cohort"], "cluster": query["cluster"]} for query in chosen}
    for name in prepare_run.SLICES:
        table = prepare_run.slice_queries(name, chosen, sessions, records, 0)
        store.write_lines(os.path.join(run, "queries", name + ".jsonl"), table)
        out["slices"][name] = {cohort: {"queries": sum(1 for query in table if meta[query["id"]]["cohort"] == cohort),
                                        "scored": sum(1 for query in table if query["scored"] and meta[query["id"]]["cohort"] == cohort)} for cohort in (HELD_OUT_COHORT, LATER_COHORT)}
    store.write_lines(os.path.join(run, "queries", "meta.jsonl"), list(meta.values()))
    store.write_json(os.path.join(run, "prepare.json"), {"run": FINAL_RUN, "made_by": "final_prepare.py queries", "sessions": prepared["sessions"], "pieces": prepared["pieces"],
                                                         "records": prepared["records"], "chunks": prepared["chunks"], "exports": prepared["exports"]})
    store.write_json(os.path.join(run, "queries", "record.json"), out)
    print(json.dumps(out, indent=1))


def eligible_pieces(texts_path):
    """The corpus's pieces a synthetic query may be written from, as write_queries.py takes them."""
    eligible = []
    with open(texts_path, "rb") as handle:
        for piece, raw in enumerate(handle):
            if len(raw) >= benchmark_eval.SYNTHETIC_MIN_BYTES and len(json.loads(raw)["t"].encode("utf-8", "surrogatepass")) >= benchmark_eval.SYNTHETIC_MIN_BYTES:
                eligible.append(piece)
    return eligible


def draw(arguments):
    import student_runs
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    recorded_choice(student)
    path = os.path.join(student, "final", "synthetic-draw.json")
    if os.path.exists(path):
        raise SystemExit("refused: the new slices are drawn; they are drawn once")
    theirs = os.path.join(data, "runs", "tuning")
    eligible = eligible_pieces(os.path.join(theirs, "chronicle", "texts.jsonl"))
    earlier = store.required_json(os.path.join(theirs, "queries", "S.record.json"))
    drawn_for_s = set(random.Random(benchmark_eval.SYNTHETIC_SEED).sample(eligible, benchmark_eval.SYNTHETIC_QUERIES))
    written_for_s = {query["piece"] for query in store.counted_lines(os.path.join(theirs, "queries", "S.jsonl"), earlier["written"], "S.record.json")}
    if (earlier["eligible_pieces"], earlier["drawn"], earlier["seed"]) != (len(eligible), len(drawn_for_s), benchmark_eval.SYNTHETIC_SEED) or not written_for_s <= drawn_for_s:
        raise SystemExit("refused: slice S's draw is not found again from its seed")
    sessions = store.counted_lines(os.path.join(theirs, "chronicle", "sessions.jsonl"), store.required_json(os.path.join(theirs, "prepare.json"))["sessions"], "prepare.json")
    places, _ = student_runs.reserved_places(student, sessions)
    reserved_pieces = set()
    for session in sessions:
        if session["place"] in places:
            reserved_pieces.update(range(session["first_piece"], session["first_piece"] + session["pieces"]))
    s2 = draw_synthetic(eligible, drawn_for_s, SYNTHETIC_FINAL, S2_SEED)
    s2r = draw_synthetic([piece for piece in eligible if piece in reserved_pieces], drawn_for_s | set(s2), SYNTHETIC_FINAL, S2R_SEED)
    os.makedirs(os.path.join(student, "final"), mode=0o700, exist_ok=True)
    store.write_json(path, {"S2": s2, "S2r": s2r, "seeds": {"S2": S2_SEED, "S2r": S2R_SEED}})
    print(json.dumps({"eligible_pieces": len(eligible), "eligible_pieces_of_the_reserved_corpus": sum(1 for piece in eligible if piece in reserved_pieces),
                      "drawn_for_S": len(drawn_for_s), "S2": len(s2), "S2r": len(s2r), "S2_pieces_of_the_reserved_corpus": sum(1 for piece in s2 if piece in reserved_pieces)}))


def write_slice(data, student, train, name, whole, reserved, load_model, model_identity):
    """Writes one of the two new slices as the table S of its run: S2 in the run `whole`, S2r in the run `reserved`
    (names of runs below <student>/runs). `load_model` is called once, after everything that can refuse has been
    read, and returns the writer (answers(prompts, sampling) and version). Returns the slice's record.

    S2 is written first. S2r reads the texts it may not repeat from S2's own table, which must be there with its
    record and hold as many queries as the record says. A slice's record is written after its table: a table
    without its record is a slice that was stopped, and it is written again; S2 is not written (again) once S2r
    has a table, because S2r was then made against another S2."""
    import student_runs
    if name not in ("S2", "S2r"):
        raise SystemExit("refused: the new slices are S2 and S2r")
    run = os.path.join(student, "runs", whole if name == "S2" else reserved)
    target, record_path = os.path.join(run, "queries", "S.jsonl"), os.path.join(run, "queries", "S.record.json")
    if os.path.exists(record_path):
        raise SystemExit("refused: this run has its synthetic slice")
    drawn = store.required_json(os.path.join(student, "final", "synthetic-draw.json"))[name]
    sessions = store.required_lines(os.path.join(run, "chronicle", "sessions.jsonl"))
    tuning_texts, synthetic_texts, training_texts, digests = known_texts(data, student, train)
    texts_of = [("equal to a query of slice S", synthetic_texts), ("equal to a query of the tuning split", tuning_texts), ("equal to a written training query", training_texts)]
    if name == "S2":
        if os.path.exists(os.path.join(student, "runs", reserved, "queries", "S.jsonl")):
            raise SystemExit("refused: S2r has a table; S2 is written before it")
    else:
        other_record_path = os.path.join(student, "runs", whole, "queries", "S.record.json")
        other_path = os.path.join(student, "runs", whole, "queries", "S.jsonl")
        other = store.counted_lines(other_path, store.required_json(other_record_path)["queries"], other_record_path)
        if any(query.get("drawn_as") != "S2" for query in other):
            raise SystemExit("refused: %s is not the table of S2" % other_path)
        texts_of.append(("equal to a query of the other new slice", folded_texts(other)))
        digests["S2"] = student_deliver.sha256_of(other_path)
    wanted, passages = set(drawn), {}
    with open(os.path.join(run, "chronicle", "texts.jsonl"), "rb") as handle:
        for piece, raw in enumerate(handle):
            if piece in wanted:
                passages[piece] = json.loads(raw)["t"]
    place_of = {}
    for session in sessions:
        for piece in drawn:
            if session["first_piece"] <= piece < session["first_piece"] + session["pieces"]:
                place_of[piece] = session["place"]
    if set(passages) != wanted or set(place_of) != wanted:
        raise SystemExit("refused: a drawn piece is not a piece of this run's corpus")
    if name == "S2":
        candidates = [session["place"] for session in sessions]
    else:
        candidates = sorted(student_runs.reserved_places(student, sessions)[0])
    started = time.monotonic()
    model = load_model()
    loaded = time.monotonic()
    written, pending, counts = {}, drawn, {}
    for attempt, sampling in (("first", benchmark_eval.WRITER_FIRST), ("second", benchmark_eval.WRITER_SECOND)):
        answers = model.answers([benchmark_eval.WRITER_PROMPT.format(passage=passages[piece]) for piece in pending], sampling)
        again = []
        counts[attempt + "_attempts"] = len(pending)
        counts[attempt + "_empty"] = counts[attempt + "_copied"] = 0
        for piece, answer in zip(pending, answers):
            query = benchmark_eval.written_query(answer)
            if not query:
                counts[attempt + "_empty"] += 1
                again.append(piece)
            elif benchmark_eval.copies_too_much(query, passages[piece]):
                counts[attempt + "_copied"] += 1
                again.append(piece)
            else:
                written[piece] = query
        pending = again
    dropped = collections.OrderedDict((reason, 0) for reason, _ in texts_of)
    lines = []
    for piece in drawn:
        if piece not in written:
            continue
        reason = synthetic_drop(written[piece], texts_of)
        if reason is not None:
            dropped[reason] += 1
            continue
        lines.append({"id": benchmark_data.query_id(name, "%d:%s" % (piece, written[piece])), "slice": "S", "drawn_as": name, "text": written[piece], "mode": "synthetic",
                      "mode_named": False, "piece": piece, "target_place": place_of[piece], "target_group": sessions[place_of[piece]]["group"], "candidates": candidates, "scored": True})
    if name == "S2r" and any(line["target_place"] not in set(candidates) for line in lines):
        raise SystemExit("refused: a target of S2r is not in the reserved corpus")
    out = {"slice": name, "run": os.path.basename(run), "prompt": benchmark_eval.prompt_id(benchmark_eval.WRITER_PROMPT), "model": model_identity, "vllm": model.version,
           "sampling_first": benchmark_eval.WRITER_FIRST, "sampling_second": benchmark_eval.WRITER_SECOND, "drawn": len(drawn), "written": len(written), "not_written": len(pending),
           "counts": counts, "dropped": dropped, "queries": len(lines), "words": benchmark_data.distribution([len(benchmark_eval.words(line["text"])) for line in lines]),
           "exclusion_tables": digests, "load_seconds": round(loaded - started, 1), "write_seconds": round(time.monotonic() - loaded, 1)}
    store.write_lines(target, lines)
    store.write_json(record_path, out)
    return out


def write(arguments):
    import local_llm
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    recorded_choice(student)

    def load_model():
        return local_llm.LocalModel(arguments.model_dir, local_llm.PLAIN_OPTIONS)

    print(json.dumps(write_slice(data, student, arguments.train, arguments.slice, FINAL_RUN, FINAL_RESERVED_RUN, load_model, local_llm.identity(arguments.model_dir))))


def manifest_of(choice, delivered, inputs):
    """The manifest of a final run. `choice`: the record of the choice (student_rule.py): its `chosen` names the
    run and the identity of its delivered directory; `delivered`: {path: SHA-256} of every file of that directory
    as it is now; `inputs`: {name: SHA-256} of the scan, the query tables and the corpus export."""
    chosen = choice["chosen"]
    return {"choice": {"recipe": chosen["recipe"], "seed": chosen["seed"], "run": chosen["run"], "recorded_at": choice["recorded_at"]},
            "delivered": {"identity": student_data.files_identity(delivered), "files": dict(sorted(delivered.items()))},
            "inputs": dict(sorted(inputs.items()))}


def manifest_differences(earlier, now):
    """What differs between the manifest of an earlier start of the final run and the one made now, as sorted
    strings; none when the run that goes on is the run that began."""
    out = []
    for member in ("recipe", "seed", "run", "recorded_at"):
        if earlier["choice"].get(member) != now["choice"].get(member):
            out.append("choice: %s" % member)
    out.extend("delivered: %s: %s" % pair for pair in student_data.files_differences(earlier["delivered"]["files"], now["delivered"]["files"]))
    out.extend("input: %s: %s" % pair for pair in student_data.files_differences(earlier["inputs"], now["inputs"]))
    return sorted(out)


def manifest(arguments):
    student = store.require_data_dir(arguments.student_dir)
    choice = recorded_choice(student)
    chosen = choice["chosen"]
    record, differences = student_deliver.delivered_record(os.path.join(student, chosen["run"]))
    if differences:
        raise SystemExit("refused: the delivered directory is not as it was recorded before it was scored: %s" % json.dumps(differences))
    delivered = {path: entry["sha256"] for path, entry in record["files"].items()}
    if student_data.files_identity(delivered) != chosen["delivered_identity"] or record["identity"] != chosen["delivered_identity"]:
        raise SystemExit("refused: the delivered directory is not the one the choice recorded")
    inputs = {}
    for item in arguments.input:
        name, _, path = item.partition("=")
        if not name or not os.path.isfile(path) or name in inputs:
            raise SystemExit("refused: --input takes name=path of a file, each name once: %s" % name)
        inputs[name] = student_deliver.sha256_of(path)
    now = manifest_of(choice, delivered, inputs)
    directory = os.path.join(student, "final")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    path = os.path.join(directory, "manifest.json")
    if os.path.exists(path):
        earlier = store.read_json(path)
        differs = manifest_differences(earlier["manifest"], now)
        if differs:
            raise SystemExit("refused: a final run exists and this is not that run: %s" % json.dumps(differs))
        print(json.dumps({"resumed": True, "first_written_at": earlier["written_at"], "delivered_identity": now["delivered"]["identity"], "inputs": len(inputs)}))
        return
    store.write_json(path, {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "manifest": now})
    print(json.dumps({"resumed": False, "choice": now["choice"], "delivered_identity": now["delivered"]["identity"], "delivered_files": len(delivered), "inputs": now["inputs"]}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("manifest")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--input", action="append", required=True, help="name=path of a file the final run reads; repeated")
    two = commands.add_parser("queries")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--scan-dir", required=True, help="the directory scan_transcripts.py wrote to with --until the window's end")
    two.add_argument("--campaign-session", required=True, help="the id of a session of the campaign: its family's calls are removed")
    two.add_argument("--train", required=True, help="the training directory below the student directory (its written queries)")
    three = commands.add_parser("draw")
    three.add_argument("--data-dir", required=True)
    three.add_argument("--student-dir", required=True)
    four = commands.add_parser("write")
    four.add_argument("--data-dir", required=True)
    four.add_argument("--student-dir", required=True)
    four.add_argument("--train", required=True)
    four.add_argument("--slice", required=True, choices=["S2", "S2r"], help="S2 into the run %s, then S2r into the run %s" % (FINAL_RUN, FINAL_RESERVED_RUN))
    four.add_argument("--model-dir", required=True)
    arguments = parser.parse_args()
    {"manifest": manifest, "queries": queries, "draw": draw, "write": write}[arguments.command](arguments)


if __name__ == "__main__":
    main()

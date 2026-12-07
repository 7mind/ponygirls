#!/usr/bin/env python3
"""The final test of the student unit: its queries, its synthetic slices and the gate of its one run (amendments A3,
A4 and A6 of docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12; its 12.8 for what
each command holds). The final test is one run, of the checkpoint that was chosen, as it was scored when it was
chosen, over queries that nothing before the choice has read.

    scan      the scan of the final test: scan_transcripts.py into <student-dir>/scans/final, with the window's end as
              its limit. The command takes no limit and no tree: the window's end is the constant WINDOW_END, and
              while the host's clock is before it the scan refuses before it lists or opens anything; the
              transcripts are the host's (TRANSCRIPT_ROOTS). The output directory is no argument either: it is
              <student-dir>/scans/final, and it must be the unit's own, with no symbolic link on the way from
              <student-dir> and none in it (own_directory), or the scan refuses before it lists, reads or writes
              anything. A rehearsal does not use this command: its driver scans the made-up tree in the rehearsal's
              own directory, which is no argument either, into that directory's own `scan`, by the same rule.
    queries   refuses without the recorded choice, and unless the scan it reads was made for the window's end and
              began after it (a file read before the end can lack calls made before the end). Everything it takes
              from transcripts it takes from that scan's outputs, the campaign's family among it (the scan's own
              list of the files its outputs were made from): a transcript that is removed after the scan changes
              nothing. From that scan's calls (scan_transcripts.py into a directory of its own, --until the
              window's end): the campaign's calls are removed, and the calls whose filter the benchmark's own
              parser refuses, as the service does (refused_filter; counted by kind: such a call is no query of the
              final test); then queries of equal text are made one (the benchmark's rule); a query is of the cohort `held-out` (first asked before the benchmark's limit, and
              held out by the benchmark's split) or `later` (first asked in the window); a query whose folded
              text, whatever its service, equals a tuning query, a query of slice S or a written training query is
              dropped. The written training queries are those of the table that the chosen run trained on, by
              that run's own records (training_of_the_choice): --train must name that table, and another one,
              however valid, is a refusal that names both. Lays out the run `final`: the benchmark's export of the corpora, with each session's last
              timestamp and families from the new scan, and the tables R, T and H with their candidates by the
              benchmark's rule. Its record names every file it read, with its SHA-256 then. Counts by cohort and by
              reason; nothing of a query is printed.
    draw      A6: the pieces of the two new synthetic slices. S2: SYNTHETIC_FINAL pieces by seed S2_SEED from the
              corpus's pieces of 400 bytes or more that were not drawn for slice S; S2r: as many by S2R_SEED from
              such pieces of the reserved corpus that were drawn neither for S nor for S2.
    write     writes the queries of a drawn slice with slice S's prompt, sampling and filters (one GPU), drops a
              query whose folded text equals a query of S, of the tuning split or a written training query, and
              lays the slice out as its run's table S: S2 in the run `final`, then S2r in the run `final-reserved`
              (made of the first by student_runs.py reserved, slices R, T and H). S2r also drops a query equal to a
              query of S2, which it reads from S2's own table: S2r is refused until S2's table and its record are
              there. A slice's record is written after its table; a slice whose table is there without its record
              was stopped, and is written again.
    manifest  the gate, before anything is embedded, ranked or graded. What a final run consists of is a fixed list
              (manifest_now), every member required and held by its content's SHA-256: the recorded choice; the
              table that the chosen run trained on, part by part as its builder read it, with the chosen run's
              arguments and the builder's record that name it; every
              file of the chosen run's delivered directory, as student_deliver.py recorded it before the run was
              scored and as the choice recorded it; the scan's record and the files the queries were taken from,
              the benchmark's dataset and export tables, each as `queries` recorded it when it read it; the
              exclusion tables, as `queries` and each written slice recorded them; the draw of the two slices; for
              each of the two runs the query tables and their records (a table holds the number of lines its
              record says, and a written slice the pieces of the draw), the audit of A2, the corpus export's
              identity; the corpus's payload that the runs read after the manifest (CORPUS_TABLES: the texts the
              pool gives the judges and the table of records the rankings count by; CORPUS_VECTORS: the tables of
              vectors the rankings reuse, of each of the four models); the arms (final_arms: none added, none left
              out) and the lists a run holds
              (final_rankings: every width the harness writes of the arms' models, as the plan's section 6 says of
              the pool); the three judges (JUDGES: the first judge, who must be the judge by whose grades the
              choice was made, and the judge of another family, by both of whose grades the rule must hold, and
              the judge whose figures stand beside), each with its model's identity and its checked-in loading
              options, and the prompt's id; the commit of the repository whose scripts score, refused while the
              scripts' directory has uncommitted changes. A member that is absent is a refusal that names it.
              Where the manifest exists it goes on (ends 0) only if the manifest made now is identical to it in
              every member: a resumed run. Otherwise it refuses and names what differs.

student_rule.py final reads the manifest, computes it again (verified_manifest) and scores exactly its arms, once.

No table is read as empty because it is not there: every table the final test reads must exist and hold as many
lines as the record of the run that wrote it says (store.required_lines, store.counted_lines).

A rehearsal is not the final test and cannot become it. Every function here takes a setting: FINAL (the window's
constants, the runs `final` and `final-reserved`, the result final.json) is the only one the commands of this file
and of student_rule.py use, and they take no argument that could name another. A rehearsal's driver
(student_rehearsal.py) makes its own setting (rehearsal_setting: another window, the runs `rehearsal` and
`rehearsal-reserved`, the result rehearsal.json) and its own scratch copies of the unit's directory and of the
benchmark's data directory, each marked by a file REHEARSAL. unit_dir and benchmark_dir refuse the final setting on
a marked directory and a rehearsal's setting on an unmarked one; the scan's gate refuses a scan made for another
window's end; a manifest says which of the two it is of, and the scoring refuses the other's.

Nothing here needs a GPU or a model library but `write`. Standard output holds names, digests and counts.
"""

import argparse
import collections
import json
import os
import random
import subprocess
import sys
import time

import benchmark_data
import benchmark_eval
import store
import student_data
import student_deliver

NO_CHOICE = "refused: no recorded choice; the final test is of a chosen checkpoint, and none was chosen"

# The window of the later queries: from the benchmark's limit until the owner's decision of 2026-12-06T21:58:09Z
# (inbox Q500; the plan's 12.10, which amends the coordinator's ruling 5 and its 72 hours).
LIMIT = "2026-12-05T01:00:00Z"
WINDOW_END = "2026-12-06T21:58:09Z"
LIMIT_MS, WINDOW_END_MS = benchmark_data.instant_ms(LIMIT), benchmark_data.instant_ms(WINDOW_END)
HELD_OUT_COHORT, LATER_COHORT = "held-out", "later"
# The two runs of the final test below <student-dir>/runs: over the whole corpus, and over the reserved corpus.
FINAL_RUN, FINAL_RESERVED_RUN = "final", "final-reserved"
SYNTHETIC_FINAL = 3000
S2_SEED, S2R_SEED = 20261207, 20261208

# What a function of the final test works on. `rehearsal`: None for the final test, else the rehearsal's name.
# `accounted`: whether a judge's store is admitted only if its own log accounts for every answer of a pooled pair
# (always in the final test; a rehearsal that reads the tuning runs' stores, which were seeded, says no, and its
# result says so).
Setting = collections.namedtuple("Setting", "rehearsal limit end whole reserved result accounted")
FINAL = Setting(rehearsal=None, limit=LIMIT, end=WINDOW_END, whole=FINAL_RUN, reserved=FINAL_RESERVED_RUN, result="final.json", accounted=True)
REHEARSAL_MARK = "REHEARSAL"
REHEARSAL_RUN, REHEARSAL_RESERVED_RUN = "rehearsal", "rehearsal-reserved"
KIND_FINAL = "the final test"

# Why a query of the scan that is no tuning query of the benchmark is not in the final test, in the order tested.
NOT_IN_THE_DATASET = "first asked before the limit and not in the benchmark's dataset"
EQUALS_TUNING = "its folded text equals a tuning query"
EQUALS_S = "its folded text equals a query of slice S"
EQUALS_TRAINING = "its folded text equals a written training query"


def rehearsal_setting(name, limit, end, accounted):
    """The setting of a rehearsal: its own window (ISO-8601 instants; not the final test's end, so that no scan of
    the one passes the other's gate), runs and result, and whether its judges' stores must be accounted for by
    their logs. Only a rehearsal's driver calls this; no command of the final test can."""
    if not name or benchmark_data.instant_ms(end) == WINDOW_END_MS or benchmark_data.instant_ms(limit) >= benchmark_data.instant_ms(end) or not isinstance(accounted, bool):
        raise ValueError("a rehearsal has a name and a window of its own")
    return Setting(rehearsal=name, limit=limit, end=end, whole=REHEARSAL_RUN, reserved=REHEARSAL_RESERVED_RUN, result="rehearsal.json", accounted=accounted)


def kind_of(setting):
    return KIND_FINAL if setting.rehearsal is None else "the rehearsal %s" % setting.rehearsal


def marked_dir(path, setting, what):
    """A private directory's real path, for the final test or for a rehearsal: a rehearsal's scratch copy holds
    the file REHEARSAL at its root. The final test refuses a marked directory and a rehearsal an unmarked one."""
    real = store.require_data_dir(path)
    marked = os.path.exists(os.path.join(real, REHEARSAL_MARK))
    if setting.rehearsal is None and marked:
        raise SystemExit("refused: %s is a rehearsal's scratch copy; the final test is not run on it" % real)
    if setting.rehearsal is not None and not marked:
        raise SystemExit("refused: %s is not a rehearsal's scratch copy (no file %s); a rehearsal does not run on %s" % (real, REHEARSAL_MARK, what))
    return real


def unit_dir(path, setting):
    """The unit's directory for the final test; for a rehearsal its scratch copy of it."""
    return marked_dir(path, setting, "the unit's directory")


def benchmark_dir(path, setting):
    """The benchmark's data directory for the final test; for a rehearsal its scratch copy of it (a made-up
    dataset of queries; the export and the tuning run by links): a rehearsal does not read the dataset's queries."""
    return marked_dir(path, setting, "the benchmark's data directory")


def refused_filter(call):
    """Why the benchmark's own parser refuses the filter of a recorded call, or None: a bound `after` or `before`
    of a Chronicle call that is no instant with an offset. The parser is benchmark_data.instant_ms, by which
    benchmark_eval.chronicle_candidate reads the two bounds of a Chronicle call; it refuses what the service
    refuses, and no other argument of a call is parsed when its candidates are told. The kind is the bound's name
    and the parser's word.

    Such a call is no query of the final test (the coordinator's rule of 2026-12-06, declared in the plan's 12.8
    before any scan of the window): the service answered it with a refusal, and the benchmark's rule for its
    candidates has no reading of it."""
    if call["service"] != benchmark_data.CHRONICLE:
        return None
    for name in ("after", "before"):
        if name in call["other_arguments"]:
            try:
                benchmark_data.instant_ms(call["other_arguments"][name])
            except benchmark_data.Malformed as error:
                return "%s: %s" % (name, error)
    return None


def final_queries(calls, campaign_sessions, held_out_ids, tuning_ids, tuning_texts, synthetic_texts, training_texts, limit_ms):
    """The queries of the final test, from the calls of the final scan (each with service, query, mode,
    asked_at_ms, asked_in, other_arguments; all before the window's end).

    `limit_ms` is the benchmark's limit: the instant from which a query is of the window (LIMIT_MS for the final
    test). The campaign's calls (those asked in a session of `campaign_sessions`) are removed first, and with them
    the calls whose filter the benchmark's parser refuses (refused_filter), counted by kind; then queries of
    equal text and service are made one, the earliest call standing for each (benchmark_data.distinct_queries). A
    query first asked before the limit is of the held-out cohort when the benchmark's split held it out; it is no
    test query when it is a tuning query, or when the benchmark's dataset does not hold it. A query first asked at
    or after the limit is of the later cohort. Last, a query whose folded text is in `tuning_texts`,
    `synthetic_texts` or `training_texts` (sets of folded texts) is dropped, whatever its service.

    Returns (the queries, each with its cohort; the counts: calls and queries removed with the campaign, calls
    removed for their filter by kind and the queries that only such calls asked, queries by cohort, queries left
    out by reason and cohort)."""
    removed = [call for call in calls if call["asked_in"] in campaign_sessions]
    others = [call for call in calls if call["asked_in"] not in campaign_sessions]
    unparsed = [(call, refused_filter(call)) for call in others]
    counted = benchmark_data.distinct_queries([call for call, reason in unparsed if reason is None])
    counted_ids = {query["id"] for query in counted}
    only_campaign = [query for query in benchmark_data.distinct_queries(removed) if query["id"] not in counted_ids]
    only_unparsed = [query for query in benchmark_data.distinct_queries([call for call, reason in unparsed if reason is not None]) if query["id"] not in counted_ids]

    def by_origin(queries):
        return {"held out by the benchmark": sum(1 for query in queries if query["id"] in held_out_ids),
                "first asked in the window": sum(1 for query in queries if query["asked_at_ms"] >= limit_ms),
                "other": sum(1 for query in queries if query["id"] not in held_out_ids and query["asked_at_ms"] < limit_ms)}
    queries, left_out, kept_ids = [], collections.Counter(), set()
    for query in counted:
        before = query["asked_at_ms"] < limit_ms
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
              "queries_asked_in_the_campaign_s_sessions_alone": by_origin(only_campaign),
              "calls_whose_filter_the_parser_refuses": dict(sorted(collections.Counter(reason for _, reason in unparsed if reason is not None).items())),
              "queries_asked_by_such_calls_alone": by_origin(only_unparsed),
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


# The transcripts of the host that the final test's scan reads: the roots of main sessions and of subagent runs, as
# the benchmark's own scan read them (benchmark-dataset.md). They are no argument of the final test's scan.
TRANSCRIPT_ROOTS = ("~/.pi/agent/sessions", "~/.pi/agent/subagents")


def own_directory(owner, names, what):
    """The directory <owner>/<names...> that a scan of the unit writes its outputs to and opens its cache in
    (transcripts/files.jsonl), which must be its owner's own. `owner`: the real path of the directory the scan
    belongs to: the unit's directory for the final test's scan, a rehearsal's own directory for a rehearsal's;
    `what`: the directory's name in a refusal. Refused, naming the path, when a component of `names` is a symbolic
    link or is there and no directory, or when anything below the directory is a symbolic link.

    scan_transcripts.py resolves the directory it is given: with a symbolic link in the place of a scan's
    directory, the scan replaced the outputs of the scan the link led to and opened that scan's cache (the
    reviewer's second check, Y3). This is the one rule of both scans. It looks at the names of the scan's own
    directory and at nothing a link leads to, and a scan passes it before it lists, reads or writes anything."""
    path = owner
    for name in names:
        path = os.path.join(path, name)
        if os.path.islink(path) or (os.path.lexists(path) and not os.path.isdir(path)):
            raise SystemExit("refused: %s is a symbolic link, or no directory; %s is a directory of %s itself, with no link on the way" % (path, what, owner))
    for directory, below, files in os.walk(path):
        for name in below + files:
            if os.path.islink(os.path.join(directory, name)):
                raise SystemExit("refused: %s is a symbolic link; a scan writes inside its own directory only, and %s holds no link" % (os.path.join(directory, name), what))
    return path


def scan(arguments):
    """The scan of the final test (the command `scan`). The limit is no argument: it is the window's end. Nor is
    the output directory: it is scans/<the final run> below the unit's directory, and must be the unit's own
    (own_directory)."""
    import scan_transcripts
    student = unit_dir(arguments.student_dir, FINAL)
    if scan_transcripts.clock() * 1000 < WINDOW_END_MS:
        raise SystemExit("refused: the window of the final test ends at %s; before that instant its scan lists and opens nothing" % WINDOW_END)
    directory = own_directory(student, ("scans", FINAL.whole), "the output directory of the final test's scan")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    os.chmod(directory, 0o700)
    scan_transcripts.scan(argparse.Namespace(data_dir=directory, main_root=TRANSCRIPT_ROOTS[0], subagents_root=TRANSCRIPT_ROOTS[1], until=WINDOW_END, workers=arguments.workers,
                                             max_files=arguments.max_files, max_line_bytes=arguments.max_line_bytes, deadline_seconds=arguments.deadline_seconds))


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


def training_of_the_choice(student):
    """The table of written training queries that the chosen run trained on, by the run's own records: the corpus
    that the run's arguments name (<run>/args.json: corpus), and the table that the builder's record beside that
    corpus (manifest.json) says the corpus was built from: its directory (inputs.fq), the SHA-256 of each of its
    parts as the builder read it (inputs.fq_files_sha256) and the number of queries the builder read
    (fq.input_queries). Refuses unless the table's parts are those, each with that SHA-256. Returns what binds.

    The table's JSON-lines twin (queries.jsonl beside the parts, which the final test reads the written queries
    from) had no digest recorded when the run trained. It is tied to the parts by its place beside them and by
    the builder's count of queries (exclusion_tables), and from the manifest on by its SHA-256 among the
    exclusion tables."""
    chosen = recorded_choice(student)["chosen"]["run"]
    arguments = os.path.join(student, chosen, "args.json")
    corpus = store.required_json(arguments)["corpus"]
    built_path = os.path.join(os.path.dirname(corpus), "manifest.json")
    built = store.required_json(built_path)
    table, parts = os.path.realpath(built["inputs"]["fq"]), built["inputs"]["fq_files_sha256"]
    if not os.path.isdir(table):
        raise SystemExit("refused: %s, the table the chosen run %s trained on, is not there" % (table, chosen))
    there = sorted(name for name in os.listdir(table) if name.endswith(".parquet"))
    if there != sorted(parts):
        raise SystemExit("refused: the table %s holds other parts than the builder read for the corpus the chosen run %s trained on" % (table, chosen))
    for name in there:
        if member(os.path.join(table, name)) != parts[name]:
            raise SystemExit("refused: %s is not as the builder read it for the corpus the chosen run %s trained on" % (os.path.join(table, name), chosen))
    return {"run": chosen, "arguments": member(arguments), "corpus": corpus, "built": member(built_path), "table": table, "parts": dict(sorted(parts.items())),
            "queries_the_builder_read": built["fq"]["input_queries"]}


def exclusion_tables(data, student, train):
    """The tables whose texts a query of the final test may not equal, each with the number of lines the record of
    the run that wrote it gives it: {name: (path, count, the record's path)} for the tuning queries of R, T and H,
    the queries of slice S and the written training queries. The written training queries are the choice's: the
    table that `train` names must be the one the chosen run trained on (training_of_the_choice), and another, however
    valid and counted, is a refusal that names both."""
    theirs = os.path.join(data, "runs", "tuning")
    prepared_path, s_path, fq_path = os.path.join(theirs, "prepare.json"), os.path.join(theirs, "queries", "S.record.json"), os.path.join(student, train, "fq", "record.json")
    bound, named = training_of_the_choice(student), os.path.realpath(os.path.join(student, train, "fq"))
    if named != bound["table"]:
        raise SystemExit("refused: --train %s names the table %s, and the chosen run %s trained on the table %s (the corpus its arguments name, %s, was built from it); "
                         "the written training queries of the final test are those of the choice's table" % (train, named, bound["run"], bound["table"], bound["corpus"]))
    if store.required_json(fq_path)["queries"] != bound["queries_the_builder_read"]:
        raise SystemExit("refused: %s says %d queries, and the builder read %d for the corpus the chosen run %s trained on" % (
            fq_path, store.required_json(fq_path)["queries"], bound["queries_the_builder_read"], bound["run"]))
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


def hashed(path):
    return {"path": path, "sha256": student_deliver.sha256_of(path)}


def lay_out_queries(setting, data_dir, student_dir, scan_dir, campaign_session, train):
    """Lays out the queries of the setting's whole run (the command `queries` for the final test). Returns the
    record it wrote."""
    import prepare_run
    import student_runs
    data, student = benchmark_dir(data_dir, setting), unit_dir(student_dir, setting)
    recorded_choice(student)
    limit_ms, end_ms = benchmark_data.instant_ms(setting.limit), benchmark_data.instant_ms(setting.end)
    scan = os.path.join(store.require_data_dir(scan_dir), "transcripts")
    record = store.required_json(os.path.join(scan, "record.json"))
    scan_gate(record, setting.end, end_ms)
    run = os.path.join(student, "runs", setting.whole)
    if os.path.exists(os.path.join(run, "queries", "record.json")):
        raise SystemExit("refused: the queries of run %s are laid out; they are laid out once" % setting.whole)
    theirs = os.path.join(data, "runs", "tuning")
    # Every file this reads, with its SHA-256 now: the manifest holds the run to them.
    files = {"scan/record.json": os.path.join(scan, "record.json"), "scan/scanned-files.jsonl": os.path.join(scan, "scanned-files.jsonl"),
             "scan/calls.jsonl": os.path.join(scan, "calls.jsonl"), "scan/sessions.jsonl": os.path.join(scan, "sessions.jsonl"),
             "dataset/record.json": os.path.join(data, "transcripts", "record.json"), "dataset/queries.jsonl": os.path.join(data, "transcripts", "queries.jsonl"),
             "export/prepare.json": os.path.join(theirs, "prepare.json"), "export/chronicle/sessions.jsonl": os.path.join(theirs, "chronicle", "sessions.jsonl"),
             "export/haystack/records.jsonl": os.path.join(theirs, "haystack", "records.jsonl")}
    for name, path in files.items():
        if not os.path.isfile(path):
            raise SystemExit("refused: %s is not there" % path)
    inputs = {name: hashed(path) for name, path in files.items()}
    # The families are those of the scan: of the files its outputs were made from, as the scan itself listed them.
    scanned = store.required_lines(files["scan/scanned-files.jsonl"])
    if len(scanned) != record["files_in_outputs"] or len({line["path"] for line in scanned}) != len(scanned):
        raise SystemExit("refused: the scan's list of files is not the one its record counts")
    family_of = student_data.family_components(student_data.scanned_sessions(scanned))
    if campaign_session not in family_of:
        raise SystemExit("refused: the campaign's session is not in the scan")
    campaign = {session for session, family in family_of.items() if family == family_of[campaign_session]}
    calls = store.counted_lines(files["scan/calls.jsonl"], record["calls"], "the scan's record")
    asked_family = {call["asked_in"]: call["asked_in_family"] for call in calls}
    dataset = store.counted_lines(files["dataset/queries.jsonl"], store.required_json(files["dataset/record.json"])["queries"], files["dataset/record.json"])
    held_out = {query["id"] for query in dataset if query["split"] == benchmark_data.HELD_OUT}
    tuning = {query["id"] for query in dataset if query["split"] == benchmark_data.TUNING}
    tuning_texts, synthetic_texts, training_texts, exclusion_digests = known_texts(data, student, train)
    chosen, counts = final_queries(calls, campaign, held_out, tuning, tuning_texts, synthetic_texts, training_texts, limit_ms)
    chosen = [dict(query, asked_in_family=asked_family[query["asked_in"]], cluster=family_of.get(query["asked_in"], asked_family[query["asked_in"]])) for query in chosen]
    # The corpora: the benchmark's export, each session with its last timestamp and families from this scan.
    frame = {session["id"]: session for session in store.counted_lines(files["scan/sessions.jsonl"], record["sessions"], "the scan's record")}
    prepared = store.required_json(files["export/prepare.json"])
    exported = store.counted_lines(files["export/chronicle/sessions.jsonl"], prepared["sessions"], "prepare.json")
    records = store.counted_lines(files["export/haystack/records.jsonl"], prepared["records"], "prepare.json")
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
    out = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": setting.whole, "of": kind_of(setting), "window": [setting.limit, setting.end],
           "scan_began_at": record["began_at"], "scan_written_at": record["written_at"], "sessions_of_the_campaign": len(campaign), "counts": counts, "slices": {},
           "inputs": {"data_dir": data, "scan_dir": os.path.dirname(scan), "train": train, "files": inputs}, "exclusion_tables": exclusion_digests,
           "corpus_sessions_whose_last_timestamp_changed": sum(1 for old, new in zip(exported, sessions) if old["last_ms"] != new["last_ms"])}
    meta = {query["id"]: {"id": query["id"], "service": query["service"], "cohort": query["cohort"], "cluster": query["cluster"]} for query in chosen}
    for name in prepare_run.SLICES:
        table = prepare_run.slice_queries(name, chosen, sessions, records, 0)
        store.write_lines(os.path.join(run, "queries", name + ".jsonl"), table)
        out["slices"][name] = {cohort: {"queries": sum(1 for query in table if meta[query["id"]]["cohort"] == cohort),
                                        "scored": sum(1 for query in table if query["scored"] and meta[query["id"]]["cohort"] == cohort)} for cohort in (HELD_OUT_COHORT, LATER_COHORT)}
    out["queries"] = len(meta)
    store.write_lines(os.path.join(run, "queries", "meta.jsonl"), list(meta.values()))
    store.write_json(os.path.join(run, "prepare.json"), {"run": setting.whole, "made_by": "final_prepare.py queries", "sessions": prepared["sessions"], "pieces": prepared["pieces"],
                                                         "records": prepared["records"], "chunks": prepared["chunks"], "exports": prepared["exports"]})
    store.write_json(os.path.join(run, "queries", "record.json"), out)
    return out


def queries(arguments):
    print(json.dumps(lay_out_queries(FINAL, arguments.data_dir, arguments.student_dir, arguments.scan_dir, arguments.campaign_session, arguments.train), indent=1))


def eligible_pieces(texts_path):
    """The corpus's pieces a synthetic query may be written from, as write_queries.py takes them."""
    eligible = []
    with open(texts_path, "rb") as handle:
        for piece, raw in enumerate(handle):
            if len(raw) >= benchmark_eval.SYNTHETIC_MIN_BYTES and len(json.loads(raw)["t"].encode("utf-8", "surrogatepass")) >= benchmark_eval.SYNTHETIC_MIN_BYTES:
                eligible.append(piece)
    return eligible


def draw_slices(setting, data_dir, student_dir):
    """Draws the pieces of the two new slices, once (the command `draw`). Returns the counts."""
    import student_runs
    data, student = benchmark_dir(data_dir, setting), unit_dir(student_dir, setting)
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
    return {"eligible_pieces": len(eligible), "eligible_pieces_of_the_reserved_corpus": sum(1 for piece in eligible if piece in reserved_pieces),
            "drawn_for_S": len(drawn_for_s), "S2": len(s2), "S2r": len(s2r), "S2_pieces_of_the_reserved_corpus": sum(1 for piece in s2 if piece in reserved_pieces)}


def draw(arguments):
    print(json.dumps(draw_slices(FINAL, arguments.data_dir, arguments.student_dir)))


def write_slice(setting, data_dir, student_dir, train, name, load_model, model_identity):
    """Writes one of the two new slices as the table S of its run: S2 in the setting's whole run, S2r in its
    reserved run. `load_model` is called once, after everything that can refuse has been read, and returns the
    writer (answers(prompts, sampling) and version). Returns the slice's record.

    S2 is written first. S2r reads the texts it may not repeat from S2's own table, which must be there with its
    record and hold as many queries as the record says. A slice's record is written after its table: a table
    without its record is a slice that was stopped, and it is written again; S2 is not written (again) once S2r
    has a table, because S2r was then made against another S2."""
    import student_runs
    data, student = benchmark_dir(data_dir, setting), unit_dir(student_dir, setting)
    recorded_choice(student)
    whole, reserved = setting.whole, setting.reserved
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

    def load_model():
        return local_llm.LocalModel(arguments.model_dir, local_llm.PLAIN_OPTIONS)

    print(json.dumps(write_slice(FINAL, arguments.data_dir, arguments.student_dir, arguments.train, arguments.slice, load_model, local_llm.identity(arguments.model_dir))))


# --- the manifest ---------------------------------------------------------------------------------------------------

GRADED_TABLES = ("R", "T", "H")
# The files of each run that the manifest holds by their SHA-256, below <student-dir>/runs/<run>.
WHOLE_MEMBERS = ("queries/R.jsonl", "queries/T.jsonl", "queries/H.jsonl", "queries/S.jsonl", "queries/meta.jsonl", "queries/record.json", "queries/S.record.json",
                 "chronicle/sessions.jsonl", "prepare.json", "results/audit-queries.json", "results/audit-queries.jsonl")
RESERVED_MEMBERS = ("queries/R.jsonl", "queries/T.jsonl", "queries/H.jsonl", "queries/S.jsonl", "queries/S.record.json", "reserve.json", "prepare.json")
DRAW = "synthetic-draw.json"
# The corpus's payload that the runs read after the manifest is written, below <student-dir>/runs/<the whole run>:
# the texts that pool.py gives the judges, the table of Haystack's records that rank.py counts the pieces of a
# record by (Chronicle's, chronicle/sessions.jsonl, is a member of the run), and for each model of corpus_models
# the tables of vectors that rank.py reuses (the corpora were embedded for the tuning run and are not embedded
# again) with their records. The reserved run has all of them by links. The manifest holds each by its SHA-256: a
# passage or a vector that changes after the manifest would be graded, or ranked, as another export's.
CORPUS_TABLES = ("chronicle/texts.jsonl", "haystack/texts.jsonl", "haystack/records.jsonl")
CORPUS_VECTORS = ("chronicle/texts.f16.npy", "chronicle/texts.json", "haystack/texts.f16.npy", "haystack/texts.json")
OCTOBER_STUDENT, TEACHER_ARM = "student", "reference-full"
# The judges of the final test (the owner's decision of 2026-12-06T00:37:36Z, the plan's 12.8): the rule must hold
# by the grades of the first judge, by whose grades the choice was made, and by the grades of the judge of another
# family, asked one sequence at a time; a third judge's figures stand beside and decide nothing.
# (role, the name of the model's directory, whether its grades decide, its checked-in loading options: a file below
# the scripts' directory.) The first judge's and the third judge's options are unit J2's files of judge-options/.
# The judge of another family is asked one sequence at a time: unit J2's record made that its protocol with a file
# of its host, and its checked-in file of that model is of the batched use. The one-sequence options (that file
# with max_concurrent_sequences 1, and what the judge's view holds) are checked in beside the launchers, because
# judge-options/ holds unit J2's three files and no other.
FIRST_JUDGE, OTHER_FAMILY_JUDGE, JUDGE_BESIDE = "the first judge", "the judge of another family", "the judge beside"
JUDGES = ((FIRST_JUDGE, "Qwen__Qwen3-30B-A3B-Instruct-2507", True, "judge-options/Qwen__Qwen3-30B-A3B-Instruct-2507.json"),
          (OTHER_FAMILY_JUDGE, "mistralai__Mistral-Small-4-119B-2603", True, "student-env/mistralai__Mistral-Small-4-119B-2603.one-sequence.json"),
          (JUDGE_BESIDE, "Qwen__Qwen3.8-27B", False, "judge-options/Qwen__Qwen3.8-27B.json"))
SCRIPTS_DIRECTORY = os.path.dirname(os.path.abspath(__file__))


def final_arms(chosen_run):
    """The arms of the final test (the plan's section 6: none added, none left out): the stock model at 768 (the
    baseline) and at 256; the chosen checkpoint at 768, 256 and 128; the October student at 256; the two-stage arm;
    the teacher; the random control. `chosen_run`: the choice's run, e.g. train/LK-s1 (its model is LK-s1)."""
    model = os.path.basename(chosen_run)
    return [benchmark_eval.BASELINE, "eg2-256", "%s-768" % model, "%s-256" % model, "%s-128" % model, "%s-256" % OCTOBER_STUDENT, "eg2-256>768", TEACHER_ARM, benchmark_eval.RANDOM_ARM]


def final_rankings(chosen_run):
    """Every list the harness writes for the models of the final test's arms (the plan's section 6: the harness
    ranks every width of a model, and the pool holds every list it wrote): the stock model at its four widths
    with its two-stage arms, the chosen checkpoint and the October student at the four widths, the teacher at
    full width, the random control. A run of the final test holds a ranking of each of these and of no other."""
    widths = ["%s-%d" % (model, width) for model in ("eg2", os.path.basename(chosen_run), OCTOBER_STUDENT) for width in benchmark_eval.WIDTHS]
    return sorted(widths + [name for name, _, _ in benchmark_eval.TWO_STAGE] + [TEACHER_ARM, benchmark_eval.RANDOM_ARM])


def corpus_models(chosen_run):
    """The names under which a run keeps the vectors of the models the final test ranks with (the launcher's): the
    stock model, the chosen checkpoint, the October student, the teacher. The random control has no vectors."""
    return ["eg2", os.path.basename(chosen_run), OCTOBER_STUDENT, "reference"]


def commit_of(directory):
    """The commit of the repository that holds `directory`; refused while the directory has uncommitted changes
    (a changed or an untracked file): the scripts that score are those of a commit."""
    def git(*arguments):
        done = subprocess.run(["git", "-C", directory] + list(arguments), capture_output=True, text=True)
        if done.returncode != 0:
            raise SystemExit("refused: git %s failed in %s" % (arguments[0], directory))
        return done.stdout.strip()

    if git("status", "--porcelain", "--", directory):
        raise SystemExit("refused: %s has uncommitted changes; the scripts that score are those of a commit" % directory)
    return git("rev-parse", "HEAD")


def scripts_commit():
    return commit_of(os.path.dirname(os.path.abspath(__file__)))


def member(path):
    """The SHA-256 of a member of the manifest; a member that is not there is a refusal that names it."""
    if not os.path.isfile(path):
        raise SystemExit("refused: %s is not there" % path)
    return student_deliver.sha256_of(path)


def judges_of(judge_dirs):
    """The three judges of the final test, in JUDGES' order: for each its role, whether its grades decide, its
    model directory with the harness's identity of it and the key of its view, and its loading options (the
    checked-in file's name and content). `judge_dirs`: {role: model directory}. A directory that is not the role's
    model is refused."""
    import local_llm
    import student_judge
    if sorted(judge_dirs) != sorted(role for role, _, _, _ in JUDGES):
        raise SystemExit("refused: the final test has three judges: %s" % ", ".join(role for role, _, _, _ in JUDGES))
    out = []
    for role, name, decides, options_file in JUDGES:
        identity = local_llm.identity(judge_dirs[role])
        if identity["directory_name"] != name:
            raise SystemExit("refused: %s is %s, and %s is not its directory" % (role, name, judge_dirs[role]))
        out.append({"role": role, "decides": decides, "directory": os.path.realpath(judge_dirs[role]), "identity": identity, "key": student_judge.judge_key(identity),
                    "options_file": options_file, "options": local_llm.read_options(os.path.join(SCRIPTS_DIRECTORY, options_file))})
    return out


def manifest_now(setting, student, judge_dirs, arms, rankings):
    """What the setting's run consists of, as it is on the disk now: the fixed list, every member by its content's
    SHA-256. A member that is absent, a table that holds another number of lines than its record says, or a
    member that is not what an earlier step recorded of it, is a refusal that names it."""
    choice = recorded_choice(student)
    chosen = choice["chosen"]
    for name in ("delivered.json", os.path.join("delivered", student_deliver.LIMIT_FILE)):
        member(os.path.join(student, chosen["run"], name))
    record, differences = student_deliver.delivered_record(os.path.join(student, chosen["run"]))
    if differences:
        raise SystemExit("refused: the delivered directory is not as it was recorded before it was scored: %s" % json.dumps(differences))
    delivered = {path: entry["sha256"] for path, entry in record["files"].items()}
    if delivered != chosen["delivered_files"] or student_data.files_identity(delivered) != chosen["delivered_identity"] or record["identity"] != chosen["delivered_identity"]:
        raise SystemExit("refused: the delivered directory is not the one the choice recorded")
    judges = judges_of(judge_dirs)
    if judges[0]["key"] != choice["judge"] or judges[0]["identity"] != choice["judge_model"]:
        raise SystemExit("refused: the first judge is not the one by whose grades the choice was made (%s)" % choice["judge"])
    if set(arms) - set(rankings) or len(set(arms)) != len(arms) or len(set(rankings)) != len(rankings) or benchmark_eval.BASELINE not in arms:
        raise SystemExit("refused: the arms are not arms of the lists the runs hold, or the baseline is not among them")
    whole, reserved = os.path.join(student, "runs", setting.whole), os.path.join(student, "runs", setting.reserved)
    laid = store.required_json(os.path.join(whole, "queries", "record.json"))
    if laid.get("of") != kind_of(setting) or laid["window"] != [setting.limit, setting.end]:
        raise SystemExit("refused: the queries of run %s were not laid out for %s and its window" % (setting.whole, kind_of(setting)))
    # What `queries` read, as it recorded it then, must be what is there now.
    inputs = {}
    for name, entry in sorted(laid["inputs"]["files"].items()):
        inputs[name] = member(entry["path"])
        if inputs[name] != entry["sha256"]:
            raise SystemExit("refused: %s (%s) is not as it was when the queries were laid out" % (name, entry["path"]))
    exclusion = {name: member(path) for name, (path, _, _) in sorted(exclusion_tables(laid["inputs"]["data_dir"], student, laid["inputs"]["train"]).items())}
    runs = {setting.whole: {name: member(os.path.join(whole, name)) for name in WHOLE_MEMBERS}, setting.reserved: {name: member(os.path.join(reserved, name)) for name in RESERVED_MEMBERS}}
    # The tables hold what their records say.
    meta = store.counted_lines(os.path.join(whole, "queries", "meta.jsonl"), laid["queries"], "queries/record.json")
    reserve = store.required_json(os.path.join(reserved, "reserve.json"))
    if reserve.get("of") != setting.whole or sorted(reserve["slices"]) != sorted(GRADED_TABLES):
        raise SystemExit("refused: run %s is not the reserved run of run %s over R, T and H" % (setting.reserved, setting.whole))
    queried, lines = set(), 0
    for name in GRADED_TABLES:
        table = store.counted_lines(os.path.join(whole, "queries", name + ".jsonl"), sum(entry["queries"] for entry in laid["slices"][name].values()), "queries/record.json")
        queried |= {query["id"] for query in table}
        lines += len(table)
        if reserve["slices"][name]["queries_of_the_whole_run"] != len(table):
            raise SystemExit("refused: the reserved run was made of another table %s than the whole run holds" % name)
        store.counted_lines(os.path.join(reserved, "queries", name + ".jsonl"), reserve["slices"][name]["queries"], "reserve.json")
    if queried != {line["id"] for line in meta}:
        raise SystemExit("refused: the queries of the tables are not those of queries/meta.jsonl")
    audit = store.required_json(os.path.join(whole, "results", "audit-queries.json"))
    audited = store.required_lines(os.path.join(whole, "results", "audit-queries.jsonl"))
    if (audit["run"], audit["slices"], audit["training_name"]) != (setting.whole, ",".join(GRADED_TABLES), laid["inputs"]["train"]) or {line["id"] for line in audited} != queried or len(audited) != lines:
        raise SystemExit("refused: the audit of A2 is not of this run's queries and its training passages (student_audit.py queries, slices R,T,H)")
    draw_path = os.path.join(student, "final", DRAW)
    drawn = store.required_json(draw_path)
    for run, name in ((whole, "S2"), (reserved, "S2r")):
        written = store.required_json(os.path.join(run, "queries", "S.record.json"))
        table = store.counted_lines(os.path.join(run, "queries", "S.jsonl"), written["queries"], "queries/S.record.json")
        if written["slice"] != name or any(query["drawn_as"] != name for query in table) or not {query["piece"] for query in table} <= set(drawn[name]):
            raise SystemExit("refused: the table S of run %s is not the slice %s of the draw" % (os.path.basename(run), name))
        for said_by, recorded in (("the queries were laid out", laid["exclusion_tables"]), ("the slice %s was written" % name, {key: value for key, value in written["exclusion_tables"].items() if key != "S2"})):
            differing = sorted(key for key in set(recorded) | set(exclusion) if recorded.get(key) != exclusion.get(key))
            if differing:
                raise SystemExit("refused: the exclusion table %s is not as it was when %s" % (", ".join(differing), said_by))
        if name == "S2r" and written["exclusion_tables"].get("S2") != runs[setting.whole]["queries/S.jsonl"]:
            raise SystemExit("refused: S2r was written against another S2 than the whole run holds")
    # The corpus's payload: the texts the pool reads and the tables of vectors the rankings reuse.
    corpus = {name: member(os.path.join(whole, name)) for name in CORPUS_TABLES}
    corpus.update({"vectors/%s/%s" % (model, name): member(os.path.join(whole, "vectors", model, name)) for model in corpus_models(chosen["run"]) for name in CORPUS_VECTORS})
    for name in ("chronicle", "haystack"):
        if os.path.realpath(os.path.join(reserved, name)) != os.path.realpath(os.path.join(whole, name)):
            raise SystemExit("refused: the reserved run's %s is not the whole run's" % name)
    exports = store.required_json(os.path.join(whole, "prepare.json"))["exports"]
    if store.required_json(os.path.join(reserved, "prepare.json"))["exports"] != exports or store.required_json(laid["inputs"]["files"]["export/prepare.json"]["path"])["exports"] != exports:
        raise SystemExit("refused: the runs are not of one export of the corpora")
    return {"of": kind_of(setting), "window": [setting.limit, setting.end],
            "choice": {"sha256": member(os.path.join(student, "choice.json")), "recipe": chosen["recipe"], "seed": chosen["seed"], "run": chosen["run"], "recorded_at": choice["recorded_at"]},
            "delivered": {"identity": student_data.files_identity(delivered), "files": dict(sorted(delivered.items()))},
            "inputs": inputs, "exclusion_tables": exclusion, "training": training_of_the_choice(student), "draw": member(draw_path), "runs": runs, "corpus": corpus, "corpus_exports": exports,
            "arms": list(arms), "rankings": list(rankings), "judges": judges, "prompt": benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT),
            "scripts": {"commit": scripts_commit()}}


def manifest_differences(earlier, now, path):
    """The members that differ between two manifests, as sorted paths (`path`: where the two are in their
    manifests, "" at the root); none when they are the same manifest."""
    if isinstance(earlier, list) and isinstance(now, list) and len(earlier) == len(now) and any(isinstance(value, dict) for value in earlier):
        return [line for place, (one, other) in enumerate(zip(earlier, now)) for line in manifest_differences(one, other, "%s/%d" % (path, place))]
    if isinstance(earlier, dict) and isinstance(now, dict):
        out = []
        for key in sorted(set(earlier) | set(now)):
            below = "%s/%s" % (path, key) if path else key
            if key not in earlier:
                out.append("%s: not in the manifest" % below)
            elif key not in now:
                out.append("%s: only in the manifest" % below)
            else:
                out.extend(manifest_differences(earlier[key], now[key], below))
        return out
    return [] if earlier == now else ["%s: differs" % path]


def write_manifest(setting, student_dir, judge_dirs, arms, rankings):
    """Writes the manifest of the setting's run, or, where one exists, goes on only if the manifest made now is
    that one in every member. Returns (what the manifest's file holds, whether it existed)."""
    student = unit_dir(student_dir, setting)
    now = manifest_now(setting, student, judge_dirs, arms, rankings)
    path = os.path.join(student, "final", "manifest.json")
    if os.path.exists(path):
        earlier = store.read_json(path)
        differs = manifest_differences(earlier["manifest"], now, "")
        if differs:
            raise SystemExit("refused: a manifest exists and this is not its run: %s" % json.dumps(differs))
        return earlier, True
    written = {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "manifest": now}
    store.write_json(path, written)
    return written, False


def verified_manifest(setting, student_dir):
    """The manifest of the setting's run after every member was computed again: the scoring reads this and nothing
    else for what to score. A manifest that is not there, that is of another kind of run, or a member that is
    absent or differs, is a refusal that names it."""
    student = unit_dir(student_dir, setting)
    path = os.path.join(student, "final", "manifest.json")
    if not os.path.isfile(path):
        raise SystemExit("refused: %s is not there; nothing is scored without the manifest" % path)
    stored = store.read_json(path)["manifest"]
    if stored.get("of") != kind_of(setting):
        raise SystemExit("refused: the manifest is of %s and this is %s" % (stored.get("of"), kind_of(setting)))
    if setting.rehearsal is None and (stored["arms"] != final_arms(stored["choice"]["run"]) or stored["rankings"] != final_rankings(stored["choice"]["run"])):
        raise SystemExit("refused: the manifest's arms are not the final test's")
    differs = manifest_differences(stored, manifest_now(setting, student, {judge["role"]: judge["directory"] for judge in stored["judges"]}, stored["arms"], stored["rankings"]), "")
    if differs:
        raise SystemExit("refused: the run is not the manifest's: %s" % json.dumps(differs))
    return stored


def manifest(arguments):
    student = unit_dir(arguments.student_dir, FINAL)
    chosen_run = recorded_choice(student)["chosen"]["run"]
    judge_dirs = {FIRST_JUDGE: arguments.first_judge_dir, OTHER_FAMILY_JUDGE: arguments.other_family_judge_dir, JUDGE_BESIDE: arguments.judge_beside_dir}
    written, existed = write_manifest(FINAL, student, judge_dirs, final_arms(chosen_run), final_rankings(chosen_run))
    now = written["manifest"]
    print(json.dumps({"resumed": existed, "written_at": written["written_at"], "of": now["of"], "choice": now["choice"], "delivered_identity": now["delivered"]["identity"],
                      "delivered_files": len(now["delivered"]["files"]), "inputs": len(now["inputs"]), "exclusion_tables": len(now["exclusion_tables"]),
                      "parts_of_the_training_table": len(now["training"]["parts"]),
                      "members_of_the_runs": {run: len(members) for run, members in now["runs"].items()}, "arms": now["arms"], "rankings": len(now["rankings"]),
                      "judges": {judge["role"]: judge["key"] for judge in now["judges"]}, "prompt": now["prompt"], "commit": now["scripts"]["commit"]}))


def ranking_arms(run, name):
    """The arms a run holds a ranking file of in one slice (measure.rankings_of's names)."""
    directory = os.path.join(run, "rankings", name)
    if not os.path.isdir(directory):
        raise SystemExit("refused: %s is not there" % directory)
    return {file_name[:-len(".jsonl")].replace("-then-", ">") for file_name in os.listdir(directory) if file_name.endswith(".jsonl")}


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("manifest")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--first-judge-dir", required=True, help="the model directory of the judge by whose grades the choice was made")
    one.add_argument("--other-family-judge-dir", required=True, help="the model directory of the judge of another family: the rule must hold by its grades too")
    one.add_argument("--judge-beside-dir", required=True, help="the model directory of the judge whose figures stand beside")
    five = commands.add_parser("scan")
    five.add_argument("--student-dir", required=True)
    for bound in ("--workers", "--max-files", "--max-line-bytes", "--deadline-seconds"):
        five.add_argument(bound, required=True, type=int)
    two = commands.add_parser("queries")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--scan-dir", required=True, help="the directory scan_transcripts.py wrote to with --until the window's end")
    two.add_argument("--campaign-session", required=True, help="the id of a session of the campaign: its family's calls are removed")
    two.add_argument("--train", required=True, help="the training directory below the student directory (its written queries); it must be the one the chosen run trained on")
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
    {"manifest": manifest, "scan": scan, "queries": queries, "draw": draw, "write": write}[arguments.command](arguments)


if __name__ == "__main__":
    main()

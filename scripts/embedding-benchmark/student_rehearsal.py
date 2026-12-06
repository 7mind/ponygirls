#!/usr/bin/env python3
"""The rehearsals of the student unit's final test (the review of stage 2, C6). A rehearsal runs the functions of the
final test (final_prepare.py, student_rule.py) with a setting of its own and on scratch copies; it is not the final
test and cannot become it (final_prepare.py says how the two are kept apart).

None reads a held-out query. A rehearsal's calls are made up (the lists below, and three texts taken from the
exclusion tables so that they are dropped); its dataset of queries is made up; what it scores is those, or the
tuning split's stored results. The benchmark's dataset of queries is opened by no step: `dress` takes the tuning
queries' clusters from the table of the tuning rows alone (student_rule.clusters_of). The rehearsals of 2026-12-06
ran before that: their `dress` called the lookup as it was then, which parsed the rows of the benchmark's dataset
of queries in memory, held-out rows and their text among them, and used the tuning rows; of a held-out row nothing
was embedded, ranked, graded, printed or written.

Every step takes --to, the rehearsal's directory, and appends its outcome (counts, digests, names) to
<to>/record.jsonl; a step whose check does not hold ends 1.

    scratch    makes <to>: student/ (a scratch copy of the unit's directory: the choice by a copy; the training
               tables, the chosen run, the reserve's lists, the tuning runs and the copied store of grades by
               links) and data/ (of the benchmark's data directory: the tuning run's corpora, vectors and
               prepare.json by links, its query tables by copies, no dataset yet), each private and marked
               REHEARSAL; and the rehearsal's name, its window, and whether its scoring admits a judge's store
               only if the store's log accounts for it (--stores accounted: a rehearsal that grades its own
               pairs) or reads stores that were seeded (--stores seeded: the tuning runs').
    fabricate  a tree of made-up transcripts under <to>/tree: one file a corpus session and family, holding the
               session's id and its last timestamp and nothing else (so that the scan gives the corpus the frame
               it has); sessions of a made-up campaign and of made-up askers with made-up search calls, before
               the window (held out by the made-up dataset, or not in it) and in it, and one call equal, in folded
               text, to a tuning query, one to a query of slice S and one to a written training query. Writes the
               made-up dataset (data/transcripts) and what the lay-out must count.
    scan       scan_transcripts.py over the tree, with the rehearsal's end as its limit, into <to>/scan. Both must
               be the rehearsal's own: the tree with no link in its place or in it (made_up_tree), the scan's
               directory by the rule of the final test's scan (final_prepare.own_directory), checked before
               anything is listed, read or written.
    queries    (a) final_prepare.lay_out_queries from that scan against the real export and the real exclusion
               tables; checks every count against what was fabricated.
    draw       final_prepare.draw_slices on the real corpus.
    slices     (b) the two written slices with a stub in the writer's place, after `reserved`: S2r before S2
               (refused: S2 has no record); S2 stopped between its table and its record; S2r then (refused for the
               same reason); S2 again (the same table); S2r (the queries it shares with S2 dropped); each once
               more (refused).
    write      one written slice with the writer model (the launcher's step; one GPU).
    reserved   the reserved run: student_runs.py reserved, slices R, T and H.
    audit      student_audit.py queries on the rehearsal's run.
    manifest   final_prepare.write_manifest: the final test's arms and lists (--lists final), or, for a run
               dressed from the tuning run, the final test's arms over the tuning run's lists (--lists tuning).
    dress      (d) dresses the tuning split's stored results as the rehearsal's two runs: the two frozen tuning
               runs of 37 lists a slice, which each of the three judges graded (their rankings by copies, their
               pools by links), the tuning tables (S as S2, the reserved run's S as S2r), a table of cohorts made
               for it (a third of the queries in the cohort held-out, by a digest of their ids), clusters as the
               tuning reading takes them, and a view of each judge with a copy of the judge's store and log.
               Nothing is written into the judges' views or into the unit's runs.
    refusals   (d) the scoring must refuse: one byte of a query table, of the chosen directory, of an exclusion
               table; an arm without a ranking; a ranking that is not the manifest's. Each is undone.
    ungrade    (d) takes the grade from one pair of the first judge that stands in the chosen arm's top list at
               256 in both runs: its lines in the scratch store become a first answer and two further ones, none
               with a grade.
    no-value   (d) sets the grade of every pooled pair of slice H to 0 in each judge's scratch store: no query of
               the guard has a value then.
    score      student_rule.final_reading: the result <to>/student/final/rehearsal.json, once.
    again      a second scoring: it must refuse and leave the result as it is.
    compare    (d) the result against what is stored of the same runs: each judge's figures against unit J2's
               reading of them (judges_student.py, another code), row by row, and against what unit J2's document
               prints; and, where `ungrade` took a grade, the first judge's figures under the pair's real grade
               against the unit's own stored tuning reading, which they must equal exactly.

Standard output holds counts, digests and names; no text of a query, a passage or an answer.
"""

import argparse
import contextlib
import datetime
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import time

import benchmark_data
import benchmark_eval
import final_prepare
import store
import student_data
import student_deliver

HERE = os.path.dirname(os.path.abspath(__file__))
# A rehearsal's window: past, later than every session of the corpus, and not the final test's.
LIMIT, END = "2026-12-05T06:00:00Z", "2026-12-05T18:00:00Z"
CAMPAIGN, CAMPAIGN_AGENT = "rehearsal-campaign", "rehearsal-campaign-agent"
ASKERS = 12

# Made-up queries (the unit's own words; no call of any session). (service, text).
MADE_UP_LATER = [(benchmark_data.CHRONICLE, text) for text in (
    "where did we decide how the embedding benchmark splits its queries", "nix flake check fails with infinite recursion in an overlay",
    "session where the judge prompt for relevance grades was written", "why does the GPU queue refuse a job with exit 75",
    "sbt compile error missing implicit for a circe decoder", "how was the reserve of session families chosen",
    "vllm server fails to start with CUDA out of memory", "the commit hook that refuses forbidden words",
    "worktree branch naming convention for agents", "postgres migration adding a vector column",
    "which script exports chronicle sessions for the benchmark", "matryoshka truncation to 256 dimensions quality loss",
    "systemd unit for the model server restart policy", "how are haystack records chunked before indexing",
    "debugging a hanging multiprocessing pool in python", "token cache build for the trainer",
    "bootstrap confidence interval resampling clusters", "tokenizer model_max_length mismatch between snapshots",
    "rate limit handling in the indexing worker", "where is the list of GPUs we may use",
    "typescript collector discovers transcript files", "cosine similarity control thresholds for vectors",
    "merge conflict in the nix lock file", "plan review findings about leakage of test queries")] + [(benchmark_data.HAYSTACK, text) for text in (
    "embedding model evaluation plan", "decision on vector dimensions for the index", "notes about the teacher model for distillation",
    "how to run the unit tests of the benchmark scripts", "privacy rules for session transcripts", "open questions for the owner about GPUs",
    "record of the judge model choice", "retrieval quality regression after reindexing", "design of the chronicle search modes",
    "summary of the October student training", "hybrid search weighting lexical and semantic", "known limits of the synthetic query slice",
    "release checklist for the model runtime", "incident with a full home partition", "how families of sessions are defined",
    "budget of GPU hours for the campaign", "serving check against harness vectors", "manure metadata indexing", "blabber message embeddings",
    "rollout steps for a new embedding model", "comparison of stock and student models", "what a rehearsal of the final test covers",
    "tagging conventions for haystack records", "review checklist for a unit report")]
MADE_UP_HELD_OUT = [(benchmark_data.CHRONICLE, text) for text in (
    "build cache miss for the python environment", "flaky test in the store module", "how the scan decides a session's family",
    "restoring a deleted worktree")] + [(benchmark_data.HAYSTACK, text) for text in (
    "ownership of shared scripts between units", "minimum candidates for a scored query", "prompt identifiers and their digests",
    "storage layout of the benchmark data", "meaning of the guard condition", "writer model sampling settings",
    "who approves an amendment to the plan", "format of the grades store")]
ONLY_THE_CAMPAIGN_HELD_OUT = (benchmark_data.CHRONICLE, "what the made-up campaign alone asked before the window")
ONLY_THE_CAMPAIGN_LATER = (benchmark_data.HAYSTACK, "what the made-up campaign alone asked in the window")
MADE_UP_TUNING = (benchmark_data.HAYSTACK, "a made-up query of the made-up tuning split")
NOT_IN_THE_DATASET = (benchmark_data.CHRONICLE, "a made-up query asked before the window that no dataset holds")


class Stopped(Exception):
    """The stop of rehearsal (b): the process ends between a slice's table and its record."""


class StubWriter:
    """In the writer's place: for each passage a made-up query that is a function of the passage's digest and holds
    none of its words. A sixteenth of the passages get no answer at the first attempt (the second then writes); a
    passage in 64 gets a query that other passages get too (the reserved run's slice must drop the ones the other
    slice holds)."""

    version = "stub"

    def answers(self, prompts, sampling):
        out = []
        for prompt in prompts:
            digest = hashlib.sha256(prompt.split("<passage>\n", 1)[1].encode("utf-8", "surrogatepass")).hexdigest()
            if digest[0] == "0" and sampling["temperature"] == 0.0:
                out.append("")
            elif int(digest[1:3], 16) < 4:
                out.append("a made up query that several notes of the rehearsal share")
            else:
                out.append("made up query %s for the note %s of the rehearsal" % (digest[3:11], digest[11:19]))
        return out


def iso(ms):
    moment = datetime.datetime(1970, 1, 1, tzinfo=datetime.timezone.utc) + datetime.timedelta(milliseconds=ms)
    return moment.strftime("%Y-%m-%dT%H:%M:%S.") + "%03dZ" % (ms % 1000)


def places(to):
    """The rehearsal's directories and setting; refused when <to> is not a rehearsal's directory."""
    path = os.path.join(store.require_data_dir(to), "rehearsal.json")
    if not os.path.isfile(path):
        raise SystemExit("refused: %s is not a rehearsal's directory" % to)
    made = store.read_json(path)
    root = os.path.dirname(path)
    return {"to": root, "student": os.path.join(root, "student"), "data": os.path.join(root, "data"), "tree": os.path.join(root, "tree"), "scan": os.path.join(root, "scan"),
            "setting": final_prepare.rehearsal_setting(made["name"], made["limit"], made["end"], made["accounted"]), "of": made["of"]}


def note(to, step, outcome):
    """Appends a step's outcome to the rehearsal's record and prints it."""
    line = dict({"step": step, "at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}, **outcome)
    store.append_line(os.path.join(to, "record.jsonl"), line)
    print(json.dumps(line, indent=1))


def expect(to, step, outcome, holds):
    note(to, step, dict(outcome, holds=bool(holds)))
    if not holds:
        sys.exit(1)


def refusal_of(function, *arguments):
    """The message a call refuses with; None when it does not refuse."""
    try:
        with contextlib.redirect_stdout(io.StringIO()):
            function(*arguments)
    except SystemExit as refusal:
        return str(refusal)
    return None


def link(source, target):
    if not os.path.exists(source):
        raise SystemExit("refused: %s is not there" % source)
    os.symlink(os.path.realpath(source), target)


def private(path):
    os.makedirs(path, mode=0o700)
    os.chmod(path, 0o700)


# --- the scratch copies -------------------------------------------------------------------------------------------

def scratch(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    for directory in (data, student):
        if os.path.exists(os.path.join(directory, final_prepare.REHEARSAL_MARK)):
            raise SystemExit("refused: %s is itself a rehearsal's scratch copy" % directory)
    to = os.path.abspath(arguments.to)
    if os.path.exists(to):
        raise SystemExit("refused: %s exists" % to)
    accounted = arguments.stores == "accounted"
    setting = final_prepare.rehearsal_setting(arguments.name, LIMIT, END, accounted)
    choice = final_prepare.recorded_choice(student)
    chosen = choice["chosen"]["run"]
    private(to)
    for name in ("student", "data", "scan"):
        private(os.path.join(to, name))
    os.makedirs(os.path.join(to, "tree"))
    ours, theirs = os.path.join(to, "student"), os.path.join(to, "data")
    for directory in (ours, theirs):
        with open(os.path.join(directory, final_prepare.REHEARSAL_MARK), "w") as handle:
            handle.write("%s\n" % final_prepare.kind_of(setting))
    # The unit's directory: what the final test reads of it, and nothing it writes to.
    shutil.copyfile(os.path.join(student, "choice.json"), os.path.join(ours, "choice.json"))
    train = os.path.dirname(chosen)
    for name in ("final", "tmp", "judges", "runs", train):
        os.makedirs(os.path.join(ours, name), mode=0o700, exist_ok=True)
    linked = ("chronicle", "judge", os.path.join("runs", "tuning"), os.path.join("runs", "tuning-reserved"), os.path.join(train, "pool"), os.path.join(train, "fq"), chosen)
    for name in linked:
        link(os.path.join(student, name), os.path.join(ours, name))
    # The benchmark's data directory: the tuning run with query tables of its own (an exclusion table is one of
    # them, and a rehearsal changes a byte of one), the store's records of runs, and no dataset of queries.
    tuning = os.path.join(theirs, "runs", "tuning")
    os.makedirs(os.path.join(tuning, "queries"))
    os.makedirs(os.path.join(theirs, "transcripts"))
    of_the_run = ("chronicle", "haystack", "vectors", "prepare.json")
    for name in of_the_run:
        link(os.path.join(data, "runs", "tuning", name), os.path.join(tuning, name))
    copied = ("R.jsonl", "T.jsonl", "H.jsonl", "S.jsonl", "S.record.json")
    for name in copied:
        shutil.copyfile(os.path.join(data, "runs", "tuning", "queries", name), os.path.join(tuning, "queries", name))
    link(os.path.join(data, "judge"), os.path.join(theirs, "judge"))
    store.write_json(os.path.join(to, "rehearsal.json"), {"name": arguments.name, "limit": LIMIT, "end": END, "accounted": accounted, "of": {"student": student, "data": data},
                                                         "made_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})
    note(to, "scratch", {"rehearsal": arguments.name, "window": [LIMIT, END], "the_judges_stores_must_be_accounted_for_by_their_logs": accounted, "chosen_run": chosen,
                         "linked": len(linked) + len(of_the_run) + 1, "copied": 1 + len(copied)})


# --- the made-up transcripts and the made-up dataset ----------------------------------------------------------------

def session_file(tree, session_id, family):
    """The path of a made-up transcript: a main session's under the main root, a sub-agent's under its root's
    directory of the sub-agents' root (what scan_transcripts.py discovers)."""
    if family == session_id:
        return os.path.join(tree, "sessions", session_id + ".jsonl")
    return os.path.join(tree, "subagents", family, "sessions", "agent", session_id + ".jsonl")


def write_transcript(path, records):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="ascii") as handle:
        for record in records:
            handle.write(json.dumps(record) + "\n")


def call_record(service, text, at_ms):
    tool = {name: tool for tool, name in benchmark_data.SEARCH_TOOLS.items()}[service]
    return {"type": "message", "timestamp": iso(at_ms), "message": {"role": "assistant", "content": [{"type": "toolCall", "name": tool, "arguments": {"query": text, "limit": 10}}]}}


def first_plain(path, least_words):
    """The first text of a table of queries that is plain ASCII letters and spaces and has `least_words` words or
    more (its upper case, with its spaces doubled, then folds to the same form)."""
    for line in store.required_lines(path):
        text = line["text"]
        if text.isascii() and len(text.split()) >= least_words and all(character.isalpha() or character == " " for character in text):
            return text
    raise SystemExit("refused: %s holds no plain text to take" % path)


def fabricate(arguments):
    here = places(arguments.to)
    tree, data, student = here["tree"], here["data"], here["student"]
    limit_ms, end_ms = benchmark_data.instant_ms(LIMIT), benchmark_data.instant_ms(END)
    if os.listdir(tree):
        raise SystemExit("refused: the tree is made")
    # The corpus's frame: a file a session and family, with the session's id and its last timestamp alone.
    sessions = store.required_lines(os.path.join(data, "runs", "tuning", "chronicle", "sessions.jsonl"))
    skeletons, without_time = set(), 0
    for session in sessions:
        if session["last_ms"] is None:
            without_time += 1
            continue
        if session["last_ms"] >= limit_ms - 4 * 3600 * 1000:
            raise SystemExit("refused: a session of the corpus ends too late for the made-up calls")
        for family in session["families"]:
            write_transcript(session_file(tree, session["group"], family), [{"type": "session", "id": session["group"], "timestamp": iso(session["last_ms"])}])
            skeletons.add((session["group"], family))
    # The made-up sessions and their calls: [(session, family, service, text, time)].
    askers = ["rehearsal-asker-%02d" % number for number in range(ASKERS)]
    calls = []
    for index, (service, text) in enumerate(MADE_UP_LATER):
        calls.append((askers[index % ASKERS], askers[index % ASKERS], service, text, limit_ms + (index + 2) * 600 * 1000))
    for index, (service, text) in enumerate(MADE_UP_HELD_OUT):
        calls.append((askers[index % ASKERS], askers[index % ASKERS], service, text, limit_ms - (index + 2) * 300 * 1000))
    # One query asked twice, the second time by a sub-agent of another asker a minute later: one query of two calls.
    calls.append(("rehearsal-asker-01-agent", askers[1], MADE_UP_LATER[0][0], MADE_UP_LATER[0][1], limit_ms + 2 * 600 * 1000 + 60000))
    # The campaign: a call of its own in the window, a held-out query of its own before it, and a query it asked
    # before an asker did (the query then counts by the asker's call).
    shared = MADE_UP_LATER[24]
    calls += [(CAMPAIGN, CAMPAIGN, ONLY_THE_CAMPAIGN_LATER[0], ONLY_THE_CAMPAIGN_LATER[1], limit_ms + 30000),
              (CAMPAIGN_AGENT, CAMPAIGN, ONLY_THE_CAMPAIGN_HELD_OUT[0], ONLY_THE_CAMPAIGN_HELD_OUT[1], limit_ms - 3600 * 1000),
              (CAMPAIGN, CAMPAIGN, shared[0], shared[1], limit_ms + 60000)]
    # A query of the made-up tuning split, asked before the window and again in it; a query no dataset holds.
    calls += [(askers[2], askers[2], MADE_UP_TUNING[0], MADE_UP_TUNING[1], limit_ms - 2 * 3600 * 1000), (askers[3], askers[3], MADE_UP_TUNING[0], MADE_UP_TUNING[1], limit_ms + 5000),
              (askers[4], askers[4], NOT_IN_THE_DATASET[0], NOT_IN_THE_DATASET[1], limit_ms - 3 * 3600 * 1000)]
    # Three calls in the window whose folded text is a text of an exclusion table (the texts stay in private files).
    tuning = os.path.join(data, "runs", "tuning", "queries")
    taken = [first_plain(os.path.join(tuning, "T.jsonl"), 3), first_plain(os.path.join(tuning, "S.jsonl"), 3), first_plain(os.path.join(student, "train", "fq", "queries.jsonl"), 3)]
    for index, text in enumerate(taken):
        changed = "  " + text.upper().replace(" ", "  ")
        if student_data.folded(changed) != student_data.folded(text) or changed == text:
            raise SystemExit("refused: a text taken from an exclusion table does not fold as it must")
        calls.append((askers[5 + index], askers[5 + index], benchmark_data.CHRONICLE if index else benchmark_data.HAYSTACK, changed, limit_ms + 3600 * 1000 + index))
    by_session = {}
    for session_id, family, service, text, at in calls:
        if not at < end_ms:
            raise SystemExit("refused: a made-up call is not before the window's end")
        by_session.setdefault((session_id, family), []).append((at, service, text))
    for (session_id, family), asked in sorted(by_session.items()):
        asked.sort()
        header = {"type": "session", "id": session_id, "timestamp": iso(asked[0][0] - 1000)}
        if family != session_id:
            header["parentSession"] = session_file(tree, family, family)
        write_transcript(session_file(tree, session_id, family), [header] + [call_record(service, text, at) for at, service, text in asked])
    made_up = set(by_session)
    for root in askers + [CAMPAIGN]:
        if (root, root) not in made_up:
            write_transcript(session_file(tree, root, root), [{"type": "session", "id": root, "timestamp": iso(limit_ms - 5 * 3600 * 1000)}])
            made_up.add((root, root))
    # The made-up dataset: the held-out queries (the campaign's own among them) and the tuning query.
    dataset = [(service, text, benchmark_data.HELD_OUT) for service, text in MADE_UP_HELD_OUT + [ONLY_THE_CAMPAIGN_HELD_OUT]] + [MADE_UP_TUNING + (benchmark_data.TUNING,)]
    store.write_lines(os.path.join(data, "transcripts", "queries.jsonl"), [{"id": benchmark_data.query_id(service, text), "service": service, "query": text, "split": split}
                                                                          for service, text, split in dataset])
    store.write_json(os.path.join(data, "transcripts", "record.json"), {"queries": len(dataset), "made_up_for": final_prepare.kind_of(here["setting"])})

    def count(listed, service):
        return sum(1 for one, _ in listed if one == service)

    services = (benchmark_data.CHRONICLE, benchmark_data.HAYSTACK)
    expected = {
        "calls": len(calls), "calls_of_the_campaign_removed": 3, "sessions_of_the_campaign": 2,
        "queries_asked_in_the_campaign_s_sessions_alone": {"held out by the benchmark": 1, "first asked in the window": 1, "other": 0},
        "held_out_queries_of_the_benchmark": len(MADE_UP_HELD_OUT) + 1, "held_out_queries_of_the_benchmark_not_in_the_test": 1,
        "queries": {final_prepare.HELD_OUT_COHORT: {service: count(MADE_UP_HELD_OUT, service) for service in services},
                    final_prepare.LATER_COHORT: {service: count(MADE_UP_LATER, service) for service in services}},
        "left_out": {"%s: %s" % (final_prepare.HELD_OUT_COHORT, final_prepare.NOT_IN_THE_DATASET): 1, "%s: %s" % (final_prepare.LATER_COHORT, final_prepare.EQUALS_TUNING): 1,
                     "%s: %s" % (final_prepare.LATER_COHORT, final_prepare.EQUALS_S): 1, "%s: %s" % (final_prepare.LATER_COHORT, final_prepare.EQUALS_TRAINING): 1},
        "sessions_in_the_scan": len({group for group, _ in skeletons} | {session_id for session_id, _ in made_up}),
        "files_in_the_scan": len(skeletons | made_up), "corpus_sessions_without_a_time": without_time}
    store.write_json(os.path.join(here["to"], "fabricated.json"), expected)
    note(here["to"], "fabricate", {"corpus_sessions": len(sessions), "files_of_the_corpus_s_frame": len(skeletons), "made_up_sessions": len(made_up), "made_up_calls": len(calls),
                                   "made_up_queries_of_the_dataset": len(dataset), "texts_taken_from_exclusion_tables": len(taken), "expected": expected})


def made_up_tree(here):
    """Refuses unless the rehearsal's tree of transcripts is the directory `tree` of the rehearsal's own directory
    and holds no link. A rehearsal's scan takes no tree: it scans this one, every file of which `fabricate` wrote,
    and so it cannot be given the host's transcripts; the final test's scan (final_prepare.py scan) takes no tree
    either and reads the host's."""
    tree = here["tree"]
    if os.path.islink(tree) or os.path.realpath(tree) != os.path.join(os.path.realpath(here["to"]), "tree"):
        raise SystemExit("refused: %s is not the tree of the rehearsal's own directory" % tree)
    for directory, names, files in os.walk(tree):
        for name in names + files:
            if os.path.islink(os.path.join(directory, name)):
                raise SystemExit("refused: %s is a link; a rehearsal scans the transcripts it made up and no others" % os.path.join(directory, name))
    return tree


def scan(arguments):
    here = places(arguments.to)
    made_up_tree(here)
    # The scan's outputs and its cache: the rehearsal's own `scan`, by the rule of the final test's scan.
    final_prepare.own_directory(here["to"], ("scan",), "the output directory of a rehearsal's scan")
    done = subprocess.run([sys.executable, os.path.join(HERE, "scan_transcripts.py"), "--data-dir", here["scan"], "--main-root", os.path.join(here["tree"], "sessions"),
                           "--subagents-root", os.path.join(here["tree"], "subagents"), "--until", END, "--workers", str(arguments.workers), "--max-files", "100000",
                           "--max-line-bytes", str(64 * 1024 * 1024), "--deadline-seconds", "3600"], capture_output=True, text=True, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    if done.returncode != 0:
        raise SystemExit("refused: the scan ended %d" % done.returncode)
    record = store.required_json(os.path.join(here["scan"], "transcripts", "record.json"))
    expected = store.required_json(os.path.join(here["to"], "fabricated.json"))
    seen = {name: record[name] for name in ("began_at", "written_at", "until", "complete", "files_in_outputs", "sessions", "calls", "files_changed_while_read", "files_without_session_id")}
    expect(here["to"], "scan", seen, record["complete"] and (record["files_in_outputs"], record["sessions"], record["calls"]) == (
        expected["files_in_the_scan"], expected["sessions_in_the_scan"], expected["calls"]))


# --- (a) the queries -----------------------------------------------------------------------------------------------

def queries(arguments):
    here = places(arguments.to)
    expected = store.required_json(os.path.join(here["to"], "fabricated.json"))
    record = final_prepare.lay_out_queries(here["setting"], here["data"], here["student"], here["scan"], CAMPAIGN_AGENT, "train")
    counts = record["counts"]
    differs = [name for name in ("calls", "calls_of_the_campaign_removed", "queries_asked_in_the_campaign_s_sessions_alone", "held_out_queries_of_the_benchmark",
                                 "held_out_queries_of_the_benchmark_not_in_the_test", "queries", "left_out") if counts[name] != expected[name]]
    if record["sessions_of_the_campaign"] != expected["sessions_of_the_campaign"]:
        differs.append("sessions_of_the_campaign")
    # The scan gives the corpus the frame its export has: no session's last timestamp changes.
    if record["corpus_sessions_whose_last_timestamp_changed"] != 0:
        differs.append("corpus_sessions_whose_last_timestamp_changed")
    run = os.path.join(here["student"], "runs", here["setting"].whole)
    candidates = {name: benchmark_data.distribution([len(query["candidates"]) for query in store.required_lines(os.path.join(run, "queries", name + ".jsonl"))]) for name in ("R", "T", "H")}
    expect(here["to"], "queries (a)", {"counts": counts, "slices": record["slices"], "queries": record["queries"], "sessions_of_the_campaign": record["sessions_of_the_campaign"],
                                      "corpus_sessions_whose_last_timestamp_changed": record["corpus_sessions_whose_last_timestamp_changed"], "candidates": candidates,
                                      "exclusion_tables": sorted(record["exclusion_tables"]), "files_read": sorted(record["inputs"]["files"]), "differs_from_what_was_fabricated": differs}, not differs)


def draw(arguments):
    here = places(arguments.to)
    note(here["to"], "draw", final_prepare.draw_slices(here["setting"], here["data"], here["student"]))


# --- (b) the written slices ----------------------------------------------------------------------------------------

def table_of(here, name):
    run = here["setting"].whole if name == "S2" else here["setting"].reserved
    return os.path.join(here["student"], "runs", run, "queries", "S.jsonl")


def stub_slice(here, name):
    return final_prepare.write_slice(here["setting"], here["data"], here["student"], "train", name, StubWriter, {"stub": "in the writer's place"})


def stopped_after_the_table(here, name):
    """Writes a slice and stops between its table and its record. Returns the table's SHA-256."""
    record_path = os.path.join(os.path.dirname(table_of(here, name)), "S.record.json")
    original = store.write_json

    def stops(path, value):
        if path == record_path:
            raise Stopped()
        original(path, value)

    store.write_json = stops
    try:
        stub_slice(here, name)
    except Stopped:
        return student_deliver.sha256_of(table_of(here, name))
    finally:
        store.write_json = original
    raise SystemExit("refused: the slice was not stopped")


def slices(arguments):
    here = places(arguments.to)
    drawn = store.required_json(os.path.join(here["student"], "final", final_prepare.DRAW))
    record_of_s2 = os.path.join(os.path.dirname(table_of(here, "S2")), "S.record.json")
    steps = {}

    def refused_for(name, reason):
        """Whether the slice is refused, and for the reason given (a part of the refusal's message)."""
        message = refusal_of(stub_slice, here, name)
        return message is not None and reason in message

    steps["S2r before S2 is refused: S2 has no record"] = refused_for("S2r", record_of_s2)
    stopped = stopped_after_the_table(here, "S2")
    steps["S2 stopped: its table is there and its record is not"] = os.path.isfile(table_of(here, "S2")) and not os.path.exists(record_of_s2)
    steps["S2r after the stop is refused: S2 has no record"] = refused_for("S2r", record_of_s2)
    steps["S2r has no table then"] = not os.path.exists(table_of(here, "S2r"))
    first = stub_slice(here, "S2")
    steps["S2 again is the same table"] = student_deliver.sha256_of(table_of(here, "S2")) == stopped
    second = stub_slice(here, "S2r")
    steps["S2 once more is refused"], steps["S2r once more is refused"] = refused_for("S2", "has its synthetic slice"), refused_for("S2r", "has its synthetic slice")
    whole, reserved_table = store.required_lines(table_of(here, "S2")), store.required_lines(table_of(here, "S2r"))
    shared = {student_data.folded(query["text"]) for query in whole} & {student_data.folded(query["text"]) for query in reserved_table}
    kept = ("drawn", "written", "not_written", "counts", "dropped", "queries")
    outcome = {"steps": steps, "S2": {name: first[name] for name in kept}, "S2r": {name: second[name] for name in kept},
               "queries_of_equal_folded_text_in_both_slices": len(shared), "pieces_in_both_slices": len({query["piece"] for query in whole} & {query["piece"] for query in reserved_table}),
               "S2r_targets_outside_its_candidates": sum(1 for query in reserved_table if query["target_place"] not in set(query["candidates"]))}
    holds = (all(steps.values()) and not shared and first["counts"]["second_attempts"] > 0
             and second["dropped"]["equal to a query of the other new slice"] > 0 and (first["drawn"], second["drawn"]) == (len(drawn["S2"]), len(drawn["S2r"]))
             and outcome["pieces_in_both_slices"] == 0 and outcome["S2r_targets_outside_its_candidates"] == 0)
    expect(here["to"], "slices (b)", outcome, holds)


def write(arguments):
    import local_llm
    here = places(arguments.to)

    def load_model():
        return local_llm.LocalModel(arguments.model_dir, local_llm.PLAIN_OPTIONS)

    record = final_prepare.write_slice(here["setting"], here["data"], here["student"], "train", arguments.slice, load_model, local_llm.identity(arguments.model_dir))
    note(here["to"], "write %s" % arguments.slice, {name: record[name] for name in ("slice", "run", "drawn", "written", "not_written", "counts", "dropped", "queries", "words", "load_seconds", "write_seconds")})


def run_script(here, step, script, arguments):
    done = subprocess.run([sys.executable, os.path.join(HERE, script)] + arguments, capture_output=True, text=True, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    if done.returncode != 0:
        note(here["to"], step, {"ended": done.returncode, "last_line": (done.stderr.strip().splitlines() or done.stdout.strip().splitlines() or [""])[-1][:300]})
        sys.exit(1)
    return json.loads(done.stdout)


def reserved(arguments):
    here = places(arguments.to)
    setting = here["setting"]
    record = run_script(here, "reserved", "student_runs.py", ["reserved", "--student-dir", here["student"], "--run", setting.whole, "--to", setting.reserved, "--slices", "R,T,H"])
    note(here["to"], "reserved", {name: record[name] for name in ("run", "of", "corpus_sessions", "corpus_sessions_without_a_family", "reserved_corpus", "slices")})


def audit(arguments):
    here = places(arguments.to)
    record = run_script(here, "audit", "student_audit.py", ["queries", "--student-dir", here["student"], "--name", "train", "--run", here["setting"].whole, "--slices", "R,T,H",
                                                            "--workers", str(arguments.workers)])
    note(here["to"], "audit", {name: record[name] for name in ("run", "slices", "query_texts", "query_texts_a_passage_holds", "passages_that_hold_one_or_more", "scored_queries_a_passage_holds",
                                                               "scored_queries", "passages_read", "seconds")})


# --- the manifest and the scoring ----------------------------------------------------------------------------------

def dressed_lists(here):
    """The lists a run dressed from the tuning run holds in every slice (measure.rankings_of's names), sorted."""
    run = os.path.join(here["student"], "runs", here["setting"].whole)
    lists = [final_prepare.ranking_arms(run, name) for name in ("R", "T", "H", "S")]
    if any(one != lists[0] for one in lists):
        raise SystemExit("refused: the run does not hold the same lists in every slice")
    return sorted(lists[0])


def manifest(arguments):
    here = places(arguments.to)
    chosen = final_prepare.recorded_choice(here["student"])["chosen"]["run"]
    lists = final_prepare.final_rankings(chosen) if arguments.lists == "final" else dressed_lists(here)
    judge_dirs = {final_prepare.FIRST_JUDGE: arguments.first_judge_dir, final_prepare.OTHER_FAMILY_JUDGE: arguments.other_family_judge_dir,
                  final_prepare.JUDGE_BESIDE: arguments.judge_beside_dir}
    written, existed = final_prepare.write_manifest(here["setting"], here["student"], judge_dirs, final_prepare.final_arms(chosen), lists)
    now = written["manifest"]
    note(here["to"], "manifest", {"resumed": existed, "of": now["of"], "window": now["window"], "choice": now["choice"], "delivered_files": len(now["delivered"]["files"]),
                                  "delivered_identity": now["delivered"]["identity"], "inputs": sorted(now["inputs"]), "exclusion_tables": sorted(now["exclusion_tables"]),
                                  "members_of_the_runs": {run: len(members) for run, members in now["runs"].items()}, "arms": now["arms"], "lists": len(now["rankings"]),
                                  "judges": [[judge["role"], judge["key"], judge["decides"], judge["options_file"]] for judge in now["judges"]], "prompt": now["prompt"],
                                  "commit": now["scripts"]["commit"]})


def summary(result):
    """What is printed of a result: the verdict, each judge's outcomes and counts, no other figure."""
    return {"of": result["of"], "verdict": result["verdict"], "the_stores_are_admitted_by_their_logs": result["the_stores_are_admitted_by_their_logs"],
            "judges": [{name: judge[name] for name in ("role", "judge", "decides", "the_log_accounts_for", "state", "pairs_without_a_grade", "assignments_measured", "withheld", "outcomes")}
                       for judge in result["judges"]],
            "arms": sorted(next(judge["arms"] for judge in result["judges"] if not judge["withheld"])), "manifest_commit": result["manifest_commit"], "manifest_sha256": result["manifest_sha256"]}


def score(arguments):
    import student_rule
    here = places(arguments.to)
    started = time.monotonic()
    result = student_rule.final_reading(here["setting"], here["student"])
    note(here["to"], "score", dict(summary(result), seconds=round(time.monotonic() - started, 1), result=os.path.join("student", "final", here["setting"].result)))


def again(arguments):
    import student_rule
    here = places(arguments.to)
    path = os.path.join(here["student"], "final", here["setting"].result)
    before = student_deliver.sha256_of(path)
    message = refusal_of(student_rule.final_reading, here["setting"], here["student"])
    holds = message is not None and "scored once" in message and student_deliver.sha256_of(path) == before
    expect(here["to"], "a second scoring", {"refused": message is not None, "says_scored_once": bool(message and "scored once" in message),
                                           "the_result_is_unchanged": student_deliver.sha256_of(path) == before}, holds)


# --- (d) the tuning split's stored results, dressed as the rehearsal's runs ----------------------------------------

def keys_of_the_judges(student):
    """{role: the key of the judge's view in a unit's directory}, by the name of each judge's model directory."""
    out = {}
    for role, name, _, _ in final_prepare.JUDGES:
        found = [entry for entry in sorted(os.listdir(os.path.join(student, "judges"))) if entry.startswith(name + "-") and os.path.isfile(os.path.join(student, "judges", entry, "identity.json"))
                 and store.read_json(os.path.join(student, "judges", entry, "identity.json"))["directory_name"] == name]
        if len(found) != 1:
            raise SystemExit("refused: %d views of %s in %s" % (len(found), name, student))
        out[role] = found[0]
    return out


def view_of(here, role):
    """The scratch view of a judge of the rehearsal."""
    return os.path.join(here["student"], "judges", keys_of_the_judges(here["student"])[role])


FROZEN = {"whole": "tuning-37arms", "reserved": "tuning-reserved-37arms"}


def dress(arguments):
    import student_judge
    import student_rule
    here = places(arguments.to)
    setting, student, data = here["setting"], here["student"], here["data"]
    real_student, real_data = here["of"]["student"], here["of"]["data"]
    whole, reserved_run = os.path.join(student, "runs", setting.whole), os.path.join(student, "runs", setting.reserved)
    if os.path.exists(whole) or os.path.exists(reserved_run):
        raise SystemExit("refused: the rehearsal's runs exist")
    final_prepare.scan_gate(store.required_json(os.path.join(here["scan"], "transcripts", "record.json")), setting.end, benchmark_data.instant_ms(setting.end))
    # The frozen runs of 37 lists a slice, which each of the three judges graded: their rankings and pools as they
    # were frozen, the rest by the links the frozen runs hold (the unit's tuning run and its reserved run).
    frozen = os.path.join(real_student, "judges", student_judge.FROZEN_RUNS)
    sources = {whole: os.path.join(frozen, FROZEN["whole"]), reserved_run: os.path.join(frozen, FROZEN["reserved"])}
    for source in sources.values():
        student_judge.checked_frozen(source)
    # The cluster of a tuning query, as the tuning reading takes it: from the table of the tuning rows alone.
    clusters = student_rule.clusters_of(real_data, real_student, "scan-1")
    _, _, _, digests = final_prepare.known_texts(data, student, "train")
    tables, meta = {}, {}
    for run, source in sources.items():
        for part in ("queries", "rankings"):
            os.makedirs(os.path.join(run, part), mode=0o700)
        for name in ("chronicle", "haystack", "prepare.json", "pool"):
            link(os.path.join(source, name), os.path.join(run, name))
        for name in ("R", "T", "H"):
            shutil.copyfile(os.path.join(source, "queries", name + ".jsonl"), os.path.join(run, "queries", name + ".jsonl"))
        for name in ("R", "T", "H", "S"):
            shutil.copytree(os.path.join(source, "rankings", name), os.path.join(run, "rankings", name))
        slice_name = "S2" if run == whole else "S2r"
        written = [dict(query, drawn_as=slice_name) for query in store.required_lines(os.path.join(source, "queries", "S.jsonl"))]
        store.write_lines(os.path.join(run, "queries", "S.jsonl"), written)
        tables[slice_name] = written
        exclusion = dict(digests) if run == whole else dict(digests, S2=student_deliver.sha256_of(os.path.join(whole, "queries", "S.jsonl")))
        store.write_json(os.path.join(run, "queries", "S.record.json"), {"slice": slice_name, "run": os.path.basename(run), "queries": len(written), "exclusion_tables": exclusion,
                                                                        "dressed_from": os.path.join(os.path.basename(source), "queries", "S.jsonl")})
    link(os.path.join(sources[whole], "vectors"), os.path.join(whole, "vectors"))
    # The reserved tuning run's vectors of S are rows of the whole run's and have no record of their own.
    chosen = final_prepare.recorded_choice(student)["chosen"]["run"]
    for model in final_prepare.corpus_models(chosen):
        of_the_whole = os.path.join(whole, "vectors", model)
        record_of_vectors = os.path.join(reserved_run, "vectors", model, "queries", "S.json")
        os.makedirs(os.path.dirname(record_of_vectors), mode=0o700)
        store.write_json(record_of_vectors, {"table": "queries/S", "model_path": store.required_json(os.path.join(of_the_whole, "chronicle", "texts.json"))["model_path"],
                                             "dressed_from": "the rows of the whole run's vectors that the reserved tuning run kept"})
        for corpus in ("chronicle", "haystack"):
            link(os.path.join(of_the_whole, corpus), os.path.join(reserved_run, "vectors", model, corpus))
    counts = {}
    for name in ("R", "T", "H"):
        counts[name] = {cohort: {"queries": 0, "scored": 0} for cohort in (final_prepare.HELD_OUT_COHORT, final_prepare.LATER_COHORT)}
        for query in store.required_lines(os.path.join(whole, "queries", name + ".jsonl")):
            cohort = final_prepare.HELD_OUT_COHORT if int(hashlib.sha256(query["id"].encode("ascii")).hexdigest()[:8], 16) % 3 == 0 else final_prepare.LATER_COHORT
            meta[query["id"]] = {"id": query["id"], "service": benchmark_data.CHRONICLE if name == "R" else benchmark_data.HAYSTACK, "cohort": cohort, "cluster": clusters[query["id"]]}
            counts[name][cohort]["queries"] += 1
            counts[name][cohort]["scored"] += 1 if query["scored"] else 0
    store.write_lines(os.path.join(whole, "queries", "meta.jsonl"), list(meta.values()))
    scan_directory, theirs = os.path.join(here["scan"], "transcripts"), os.path.join(data, "runs", "tuning")
    files = {"scan/record.json": os.path.join(scan_directory, "record.json"), "scan/scanned-files.jsonl": os.path.join(scan_directory, "scanned-files.jsonl"),
             "scan/calls.jsonl": os.path.join(scan_directory, "calls.jsonl"), "scan/sessions.jsonl": os.path.join(scan_directory, "sessions.jsonl"),
             "dataset/record.json": os.path.join(data, "transcripts", "record.json"), "dataset/queries.jsonl": os.path.join(data, "transcripts", "queries.jsonl"),
             "export/prepare.json": os.path.join(theirs, "prepare.json"), "export/chronicle/sessions.jsonl": os.path.join(theirs, "chronicle", "sessions.jsonl"),
             "export/haystack/records.jsonl": os.path.join(theirs, "haystack", "records.jsonl")}
    store.write_json(os.path.join(whole, "queries", "record.json"), {
        "written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": setting.whole, "of": final_prepare.kind_of(setting), "window": [setting.limit, setting.end],
        "dressed_from": "the tuning run: its queries are not of the scan and the dataset this record names, which stand in the places the final test's have",
        "queries": len(meta), "slices": counts, "inputs": {"data_dir": data, "scan_dir": here["scan"], "train": "train", "files": {name: final_prepare.hashed(path) for name, path in files.items()}},
        "exclusion_tables": digests})
    reserve = store.required_json(os.path.join(real_student, "runs", "tuning-reserved", "reserve.json"))
    store.write_json(os.path.join(reserved_run, "reserve.json"), dict(reserve, run=setting.reserved, of=setting.whole, slices={name: reserve["slices"][name] for name in ("R", "T", "H")},
                                                                    dressed_from="tuning-reserved/reserve.json"))
    store.write_json(os.path.join(student, "final", final_prepare.DRAW), {"S2": sorted(query["piece"] for query in tables["S2"]), "S2r": sorted(query["piece"] for query in tables["S2r"]),
                                                                         "dressed_from": "the pieces of the tuning run's slice S"})
    # Each judge's view: a copy of the judge's store and of its log, the two runs by links.
    lines = {}
    for role, key in keys_of_the_judges(real_student).items():
        view, real_view = os.path.join(student, "judges", key), os.path.join(real_student, "judges", key)
        private(view)
        os.makedirs(os.path.join(view, "judge"), mode=0o700)
        for name in ("identity.json", "options.json", os.path.join("judge", "grades.jsonl"), os.path.join("judge", "exports.json"), os.path.join("judge", "runs.jsonl")):
            shutil.copyfile(os.path.join(real_view, name), os.path.join(view, name))
        for run in (setting.whole, setting.reserved):
            os.makedirs(os.path.join(view, "runs", run), mode=0o700)
            for name in student_judge.SHARED:
                os.symlink(os.path.join(student, "runs", run, name), os.path.join(view, "runs", run, name))
        lines[role] = len(store.required_lines(os.path.join(view, "judge", "grades.jsonl")))
    cohorts = {cohort: sum(1 for line in meta.values() if line["cohort"] == cohort) for cohort in (final_prepare.HELD_OUT_COHORT, final_prepare.LATER_COHORT)}
    note(here["to"], "dress (d)", {"queries": len(meta), "cohorts": cohorts, "clusters": len({line["cluster"] for line in meta.values()}), "slices": counts, "S2": len(tables["S2"]),
                                  "S2r": len(tables["S2r"]), "lists": len(final_prepare.ranking_arms(whole, "R")), "frozen_runs": FROZEN, "lines_of_each_judge_s_store": lines})


def changed_byte(path):
    """Appends one byte to a file; returns the function that takes it away again."""
    size = os.path.getsize(path)
    with open(path, "ab") as handle:
        handle.write(b" ")

    def undo():
        os.truncate(path, size)

    return undo


def refusals(arguments):
    import student_rule
    here = places(arguments.to)
    setting, student, data = here["setting"], here["student"], here["data"]
    chosen = final_prepare.recorded_choice(student)["chosen"]["run"]
    result = os.path.join(student, "final", setting.result)
    started = result[:-len(".json")] + ".started.json"
    whole = os.path.join(student, "runs", setting.whole)
    seen = {}

    def case(name, names, undo):
        message = refusal_of(student_rule.final_reading, setting, student)
        undo()
        seen[name] = {"refused": message is not None, "names_it": bool(message) and names in message, "no_result": not os.path.exists(result)}

    case("one byte of a query table", "queries/T.jsonl", changed_byte(os.path.join(whole, "queries", "T.jsonl")))
    # One byte of the chosen directory: of a copy put in the link's place, never of the unit's own.
    place = os.path.join(student, chosen)
    if not os.path.islink(place) or os.path.realpath(place).startswith(os.path.realpath(student) + os.sep):
        raise SystemExit("refused: %s is not the link to the unit's chosen run" % place)
    target = os.readlink(place)
    os.remove(place)
    os.makedirs(place)
    shutil.copyfile(os.path.join(target, "delivered.json"), os.path.join(place, "delivered.json"))
    shutil.copytree(os.path.join(target, "delivered"), os.path.join(place, "delivered"))
    changed_byte(os.path.join(place, "delivered", "model.safetensors"))

    def link_again():
        shutil.rmtree(place)
        os.symlink(target, place)

    case("one byte of the chosen directory", "model.safetensors", link_again)
    case("one byte of an exclusion table", "tuning/S", changed_byte(os.path.join(data, "runs", "tuning", "queries", "S.jsonl")))
    ranking = os.path.join(student, "runs", setting.reserved, "rankings", "T", benchmark_eval.arm_file("student-256"))
    os.rename(ranking, ranking + ".aside")
    case("an arm without a ranking", "without a ranking: student-256", lambda: os.rename(ranking + ".aside", ranking))
    added = os.path.join(whole, "rankings", "S", benchmark_eval.arm_file("made-up-256"))
    shutil.copyfile(os.path.join(whole, "rankings", "S", benchmark_eval.arm_file("eg2-256")), added)
    case("a ranking that is not the manifest's", "not in the manifest: made-up-256", lambda: os.remove(added))
    # Undone: the run is the manifest's again.
    final_prepare.verified_manifest(setting, student)
    expect(here["to"], "refusals (d)", {"cases": seen, "the_manifest_verifies_after_they_are_undone": True, "no_scoring_began": not os.path.exists(started)},
           all(all(one.values()) for one in seen.values()) and not os.path.exists(started))


def store_of(here, role):
    return os.path.join(view_of(here, role), "judge", "grades.jsonl")


def ungrade(arguments):
    import measure
    import student_regrade
    here = places(arguments.to)
    setting, student = here["setting"], here["student"]
    chosen = "%s-256" % os.path.basename(final_prepare.recorded_choice(student)["chosen"]["run"])
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    in_both = None
    for run_name in (setting.whole, setting.reserved):
        run = os.path.join(student, "runs", run_name)
        pairs = set()
        for name in ("R", "T"):
            pool = {(pair["query_id"], pair["piece"]): pair["piece_id"] for pair in store.required_lines(os.path.join(run, "pool", name + ".jsonl"))}
            for query_id, top in measure.rankings_of(run, name)[chosen].items():
                pairs |= {(query_id, pool[(query_id, piece)]) for _, piece, _ in top}
        in_both = pairs if in_both is None else in_both & pairs
    path = store_of(here, final_prepare.FIRST_JUDGE)
    lines = store.required_lines(path)
    grades = {(line["query_id"], line["piece_id"]): line["grade"] for line in lines if line["prompt"] == prompt}
    pair = sorted(pair for pair in in_both if grades[pair] is not None)[0]
    kept = [line for line in lines if not (line["prompt"] == prompt and (line["query_id"], line["piece_id"]) == pair)]
    without = [{"prompt": prompt, "query_id": pair[0], "piece_id": pair[1], "grade": None, "answer": "made up for the rehearsal: no grade"}]
    without += [dict(without[0], attempt=number) for number in range(2, student_regrade.FURTHER_REQUESTS + 2)]
    store.write_lines(path, kept + without)
    store.write_json(os.path.join(here["to"], "ungraded.json"), {"query_id": pair[0], "piece_id": pair[1], "grade": grades[pair]})
    note(here["to"], "ungrade (d)", {"judge": final_prepare.FIRST_JUDGE, "arm": chosen, "pairs_in_its_top_lists_of_both_runs": len(in_both), "pairs_ungraded": 1, "its_grade_was": grades[pair],
                                    "lines_put_in_its_place": len(without)})


def no_value(arguments):
    here = places(arguments.to)
    setting, student = here["setting"], here["student"]
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    of_h = set()
    for run_name in (setting.whole, setting.reserved):
        of_h |= {(pair["query_id"], pair["piece_id"]) for pair in store.required_lines(os.path.join(student, "runs", run_name, "pool", "H.jsonl"))}

    def of_the_guard(line):
        return line["prompt"] == prompt and (line["query_id"], line["piece_id"]) in of_h and line["grade"] is not None

    changed = {}
    for role, _, _, _ in final_prepare.JUDGES:
        path = store_of(here, role)
        lines = store.required_lines(path)
        changed[role] = sum(1 for line in lines if of_the_guard(line) and line["grade"] != 0)
        store.write_lines(path, [dict(line, grade=0) if of_the_guard(line) else line for line in lines])
    note(here["to"], "no-value (d)", {"pooled_pairs_of_H": len(of_h), "grades_set_to_0": changed})


def within(folded, real):
    """Whether a folded figure (student_rule.fold) contains the figure under one assignment."""
    if isinstance(folded, dict) and set(folded) == {"least", "most"}:
        return folded["least"] <= real <= folded["most"]
    if isinstance(folded, dict) and set(folded) == {"under_every_grade"}:
        return isinstance(real, bool) and (real or not folded["under_every_grade"])
    if isinstance(folded, dict) and set(folded) == {"differs"}:
        return json.dumps(real, sort_keys=True) in folded["differs"]
    if isinstance(folded, dict) and isinstance(real, dict):
        return set(folded) == set(real) and all(within(folded[key], real[key]) for key in folded)
    return folded == real


# What unit J2's document gives for the chosen checkpoint at 256 on the whole corpus, by each judge (its 10.3).
PRINTED = {final_prepare.FIRST_JUDGE: "+10.95", final_prepare.JUDGE_BESIDE: "+10.80", final_prepare.OTHER_FAMILY_JUDGE: "+6.86"}
COMPARED = ("difference", "low", "high", "clustered_low", "clustered_high")


def ends(value):
    """(least, most) of a figure that may be a range over the grades of a pair without one."""
    return (value["least"], value["most"]) if isinstance(value, dict) else (value, value)


def printed(value):
    least, most = ("%+.2f" % (end * benchmark_eval.POINTS) for end in ends(value))
    return least if least == most else "%s to %s" % (least, most)


def compare(arguments):
    """(d) The rehearsal's result against what is stored of the same frozen tuning runs.

    Each judge's figures against unit J2's reading of them (judges_student.py, another code: its
    results/judges-student.json in the judge's own view), for the chosen checkpoint at 256 and 128, the October
    student and the stock model at 256, on both runs: per row the primary difference as both print it, the
    largest deviation over the differences and the ends of both intervals of the three measures, and whether the
    conditions agree on both intervals. And what unit J2's document prints: the chosen checkpoint's primary
    difference at 256 on the whole corpus by each judge, and that the conditions hold by the first judge and by
    the judge of another family at 256 and 128 on both runs.

    Where `ungrade` took a grade from a pair of the first judge: under the pair's real grade the first judge's
    figures must be exactly the unit's own stored tuning reading (student.json), the A2 reading among them, and
    the folded figures must contain them."""
    import student_rule
    here = places(arguments.to)
    setting, student, real_student = here["setting"], here["student"], here["of"]["student"]
    result = store.required_json(os.path.join(student, "final", setting.result))
    chosen = result["chosen_model"]
    ungraded_path = os.path.join(here["to"], "ungraded.json")
    real = str(store.required_json(ungraded_path)["grade"]) if os.path.exists(ungraded_path) else None
    arms = ((chosen, "256"), (chosen, "128"), ("student", "256"), ("eg2", "256"))
    rows, holds = [], True
    for judge in result["judges"]:
        role = judge["role"]
        theirs = store.required_json(os.path.join(real_student, "judges", judge["judge"], "runs", FROZEN["whole"], "results", "judges-student.json"))["models"]
        mine = judge["under"][real]["arms"] if role == final_prepare.FIRST_JUDGE and real is not None else judge["arms"]
        for model, width in arms:
            for label in ("whole_corpus", "reserved"):
                ours, other = mine["%s-%s" % (model, width)][label], theirs[model][width][label]
                deviation = max(abs(one - two) for name in ("primary", "confirming", "guard") for key in COMPARED for one, two in zip(ends(ours[name][key]), ends(other[name][key])))
                agree = all(student_rule.held(ours[kind][name]) == student_rule.held(other[kind][name]) for kind in ("conditions", "conditions_on_the_clustered_interval")
                            for name in ("primary", "confirming", "guard"))
                rows.append({"judge": role, "arm": "%s-%s" % (model, width), "run": label, "primary_difference": [printed(ours["primary"]["difference"]), printed(other["primary"]["difference"])],
                             "largest_deviation_in_points": round(deviation * benchmark_eval.POINTS, 12), "the_conditions_agree": agree, "equal_to_the_last_digit": deviation == 0.0})
                holds = holds and agree and printed(ours["primary"]["difference"]) == printed(other["primary"]["difference"]) and deviation * benchmark_eval.POINTS < 0.005
    document = {}
    for judge in result["judges"]:
        figures = (judge["under"][real]["arms"] if judge["role"] == final_prepare.FIRST_JUDGE and real is not None else judge["arms"])["%s-256" % chosen]["whole_corpus"]["primary"]["difference"]
        document[judge["role"]] = [printed(figures), PRINTED[judge["role"]]]
        holds = holds and printed(figures) == PRINTED[judge["role"]]
    deciding = {}
    for judge in result["judges"]:
        if judge["decides"]:
            deciding[judge["role"]] = {"%s, %s" % (width, label): all(student_rule.held(value) for kind in ("conditions", "conditions_on_the_clustered_interval")
                                                                      for value in judge["arms"]["%s-%s" % (chosen, width)][label][kind].values())
                                       for width in result["widths"] for label in ("whole_corpus", "reserved")}
            holds = holds and all(deciding[judge["role"]].values()) and all(outcome == student_rule.THE_CONDITIONS_HOLD for outcome in judge["outcomes"].values())
    outcome = {"rows_against_unit_J2_s_reading": rows, "the_chosen_checkpoint_s_primary_difference_at_256_on_the_whole_corpus_here_and_in_unit_J2_s_document": document,
               "the_conditions_hold_by_each_judge_that_decides": deciding, "verdict": result["verdict"]}
    if real is not None:
        first = next(judge for judge in result["judges"] if judge["role"] == final_prepare.FIRST_JUDGE)
        stored = store.required_json(os.path.join(real_student, "judges", first["judge"], "runs", "tuning", "results", "student.json"))
        without, stored_without = "without the queries whose text a training passage holds", "primary_without_the_queries_a_training_passage_holds"
        own, points = {}, {}
        for model, width in arms:
            arm = "%s-%s" % (model, width)
            under, folded, kept = first["under"][real]["arms"][arm], first["arms"][arm], stored["models"][model][width]
            own[arm] = {"whole corpus: exactly the stored figures": under["whole_corpus"] == kept["whole_corpus"], "reserved run: exactly the stored figures": under["reserved"] == kept["reserved"],
                        "A2: exactly the stored figure": under["primary_apart"][without] == kept[stored_without],
                        "the folded figures contain them": within(folded["whole_corpus"], kept["whole_corpus"]) and within(folded["reserved"], kept["reserved"])
                        and within(folded["primary_apart"][without], kept[stored_without])}
            apart = under["primary_apart"]
            points[arm] = {name: printed(row["difference"]) for name, row in (("R+T", under["whole_corpus"]["primary"]), ("Chronicle's queries", apart["Chronicle's queries"]),
                                                                              ("Haystack's queries", apart["Haystack's queries"]), (without, apart[without]))}
        ranges = sum(1 for arm in first["arms"] for label in ("whole_corpus", "reserved") if first["arms"][arm][label] != first["under"][real]["arms"][arm][label])
        outcome["the_first_judge_with_one_pair_s_grade_taken"] = {"the_pair_s_real_grade": int(real), "assignments": sorted(first["under"]), "arms": own, "points_under_the_real_grade": points,
                                                                 "arms_and_runs_whose_folded_figures_hold_a_range": ranges, "stored_reading_written_at": stored["written_at"]}
        holds = holds and all(all(row.values()) for row in own.values()) and sorted(first["under"]) == ["0", "1", "2", "3"]
    expect(here["to"], "compare (d)", outcome, holds)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("scratch")
    one.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--to", required=True, help="the rehearsal's directory; it must not exist")
    one.add_argument("--name", required=True)
    one.add_argument("--stores", required=True, choices=["accounted", "seeded"], help="whether the scoring admits a judge's store only if its log accounts for every answer "
                     "of a pooled pair (accounted: a rehearsal that grades), or reads stores that were seeded (the tuning runs')")
    steps = {"scratch": scratch, "fabricate": fabricate, "scan": scan, "queries": queries, "draw": draw, "slices": slices, "write": write, "reserved": reserved, "audit": audit,
             "manifest": manifest, "dress": dress, "refusals": refusals, "ungrade": ungrade, "no-value": no_value, "score": score, "again": again, "compare": compare}
    for name in steps:
        if name == "scratch":
            continue
        step = commands.add_parser(name)
        step.add_argument("--to", required=True)
        if name in ("scan", "audit"):
            step.add_argument("--workers", required=True, type=int)
        if name == "write":
            step.add_argument("--slice", required=True, choices=["S2", "S2r"])
            step.add_argument("--model-dir", required=True)
        if name == "manifest":
            step.add_argument("--first-judge-dir", required=True)
            step.add_argument("--other-family-judge-dir", required=True)
            step.add_argument("--judge-beside-dir", required=True)
            step.add_argument("--lists", required=True, choices=["final", "tuning"])
    arguments = parser.parse_args()
    steps[arguments.command](arguments)


if __name__ == "__main__":
    main()

"""Tests of the final test's one run, from the manifest to the result, over a fabricated run: the manifest's fixed
list, the scoring that reads it and nothing else, the result that is written once, and the line between the final
test and a rehearsal. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import shutil
import subprocess
import unittest
from unittest import mock

import benchmark_eval
import final_prepare
import final_writers
import local_llm
import store
import student_deliver
import student_judge
import student_rule
import test_final_prepare

PROMPT = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
COMMIT = "c0ffee0000000000000000000000000000000000"
FIRST, OTHER, BESIDE = final_prepare.FIRST_JUDGE, final_prepare.OTHER_FAMILY_JUDGE, final_prepare.JUDGE_BESIDE
ARMS = ["eg2-768", "eg2-256", "LK-s1-768", "LK-s1-256", "LK-s1-128", "student-256", "eg2-256>768", "reference-full", "random"]
MODELS = ("eg2", "LK-s1", "student", "reference")
RANKINGS = sorted(["%s-%d" % (model, width) for model in ("eg2", "LK-s1", "student") for width in (768, 512, 256, 128)]
                  + ["eg2-256>768", "eg2-128>768", "eg2-128>256", "reference-full", "random"])


def fabricate_rankings(run, arms, shift):
    """Rankings and pools of a laid-out run for `arms`: an arm's top list of a query is three of its candidates,
    which three depending on the arm and on `shift` (two runs with two shifts pool other pairs). Returns the pooled
    pairs of the graded slices [(query id, piece id, place)]."""
    pairs = []
    os.makedirs(os.path.join(run, "pool"), exist_ok=True)
    for name in ("R", "T", "H", "S"):
        table = store.read_lines(os.path.join(run, "queries", name + ".jsonl"))
        os.makedirs(os.path.join(run, "rankings", name), exist_ok=True)
        pooled = set()
        for offset, arm in enumerate(arms):
            lines = []
            for index, query in enumerate(table):
                candidates = query["candidates"]
                places = [candidates[(offset + index + step + shift) % len(candidates)] for step in range(min(3, len(candidates)))]
                lines.append({"id": query["id"], "top": [[place, place, 1.0 - 0.1 * rank] for rank, place in enumerate(places)]})
                pooled |= {(query["id"], place) for place in places}
            store.write_lines(os.path.join(run, "rankings", name, benchmark_eval.arm_file(arm)), lines)
        if name != "S":
            prefix = "k" if name == "H" else "c"
            store.write_lines(os.path.join(run, "pool", name + ".jsonl"), [{"query_id": query, "piece": place, "piece_id": "%s%d" % (prefix, place), "query": "made up",
                                                                           "passage": "a made up passage %d" % place, "summary": ""} for query, place in sorted(pooled)])
            pairs.extend((query, "%s%d" % (prefix, place), place) for query, place in sorted(pooled))
    return pairs


class Laid(test_final_prepare.Fabricated):
    """A final run laid out as the launcher lays it out: the queries, the reserved run, the two written slices
    (a stub in the writer's place) and the audit of A2; then, by the tests, its manifest, its rankings and a
    judge's view."""

    def setUp(self):
        super().setUp()
        import student_audit
        import student_runs
        # The three judges' model directories, each named as its model is; the first is the judge of the choice.
        self.judge_dirs, self.identities, self.keys, self.options = {}, {}, {}, {}
        for number, (role, name, _, options_file) in enumerate(final_prepare.JUDGES):
            self.judge_dirs[role] = os.path.join(self.temporary.name, "models", name)
            os.makedirs(self.judge_dirs[role])
            for file_name in ("config.json", "model.safetensors.index.json"):
                with open(os.path.join(self.judge_dirs[role], file_name), "w") as handle:
                    handle.write('{"judge": %d}' % number)
            self.identities[role] = local_llm.identity(self.judge_dirs[role])
            self.keys[role] = student_judge.judge_key(self.identities[role])
            self.options[role] = local_llm.read_options(os.path.join(final_prepare.SCRIPTS_DIRECTORY, options_file))
        self.judge_dir, self.identity, self.key = self.judge_dirs[FIRST], self.identities[FIRST], self.keys[FIRST]
        # The chosen run's delivered directory, and the choice that records it.
        self.chosen = os.path.join(self.student, "train", "LK-s1")
        os.makedirs(os.path.join(self.chosen, "model"))
        stock = os.path.join(self.temporary.name, "stock")
        os.makedirs(stock)
        for path, text in ((os.path.join(stock, "tokenizer_config.json"), json.dumps({"model_max_length": 10 ** 30})),
                           (os.path.join(self.chosen, "model", "tokenizer_config.json"), json.dumps({"model_max_length": 2048})),
                           (os.path.join(self.chosen, "model", "model.safetensors"), "weights")):
            with open(path, "w") as handle:
                handle.write(text)
        with contextlib.redirect_stdout(io.StringIO()):
            student_deliver.make(argparse.Namespace(student_dir=self.student, run="train/LK-s1", stock_dir=stock))
        self.record_choice()
        # The training passages the audit of A2 reads.
        os.makedirs(os.path.join(self.student, "train", "pool"))
        store.write_lines(os.path.join(self.student, "train", "pool", "passages.jsonl"), [{"t": "a made up training passage about a later one"}])
        store.write_lines(os.path.join(self.student, "train", "fq", "queries.jsonl"), [{"id": "w", "text": "A written training query", "row": 0, "held_out": False}])
        store.write_lines(os.path.join(self.student, "train", "fq", "left_out.jsonl"), [])
        store.write_json(os.path.join(self.student, "train", "fq", "record.json"), {"queries": 1, "passages_in_the_table": 1, "queries_held_out_by_the_builder": 0})
        self.lay_out()
        os.makedirs(os.path.join(self.student, "chronicle"))
        store.write_json(os.path.join(self.student, "chronicle", "list.json"), {"reserved_families": ["fam-r"], "family_of_corpus_producer": {
            "p%d" % place: ("fam-r" if place < 22 else "fam-t") for place in range(25)}})
        store.write_json(os.path.join(self.student, "chronicle", "kept.json"), {"sessions": {"t": {"family": "fam-t"}}})
        self.unrelated = os.path.join(self.temporary.name, "unrelated")
        with open(self.unrelated, "w") as handle:
            handle.write("x")
        self.corpus_vectors()
        with contextlib.redirect_stdout(io.StringIO()):
            student_runs.reserved(argparse.Namespace(student_dir=self.student, run="final", to="final-reserved", slices="R,T,H"))
        os.makedirs(os.path.join(self.student, "final"), exist_ok=True)
        store.write_json(os.path.join(self.student, "final", "synthetic-draw.json"), {"S2": [12, 13, 14, 15], "S2r": [0, 1, 2], "seeds": {}})
        for name, slice_run in (("S2", "final"), ("S2r", "final-reserved")):
            with mock.patch.object(local_llm, "LocalModel", test_final_prepare.StubWriter), contextlib.redirect_stdout(io.StringIO()):
                final_prepare.write(argparse.Namespace(data_dir=self.data, student_dir=self.student, train="train", run=slice_run, slice=name, model_dir=self.judge_dir))
        with contextlib.redirect_stdout(io.StringIO()):
            student_audit.queries(argparse.Namespace(student_dir=self.student, name="train", run="final", slices="R,T,H", workers=1))
        # The scripts' commit: the tests' own directory is a work tree with changes.
        patched = mock.patch.object(final_prepare, "scripts_commit", lambda: COMMIT, create=True)
        patched.start()
        self.addCleanup(patched.stop)

    def model_path(self, model):
        return os.path.join(self.chosen, "delivered") if model == "LK-s1" else os.path.join(self.temporary.name, "models", "of-" + model)

    def corpus_vectors(self):
        """The corpora's tables of vectors of the four models the final test ranks with, as the whole run reuses
        them: made before the manifest, which holds them."""
        for model in MODELS:
            for corpus in ("chronicle", "haystack"):
                directory = os.path.join(self.student, "runs", "final", "vectors", model, corpus)
                os.makedirs(os.path.realpath(directory), exist_ok=True)
                with open(os.path.join(directory, "texts.f16.npy"), "w") as handle:
                    handle.write("the vectors of %s by %s" % (corpus, model))
                store.write_json(os.path.join(directory, "texts.json"), {"table": corpus + "/texts", "model_path": self.model_path(model)})

    def record_choice(self, **changes):
        delivered = store.read_json(os.path.join(self.chosen, "delivered.json"))
        chosen = {"recipe": "LK", "seed": 1, "run": "train/LK-s1", "delivered_identity": delivered["identity"],
                  "delivered_files": {path: entry["sha256"] for path, entry in delivered["files"].items()}}
        store.write_json(os.path.join(self.student, "choice.json"), dict({"recorded_at": "2026-12-06T00:00:00Z", "chosen": chosen, "judge": self.key, "judge_model": self.identity}, **changes))

    def manifest(self):
        # `input`: what the gate took before it had a fixed list (one unrelated file was the reviewer's whole input).
        with contextlib.redirect_stdout(io.StringIO()) as out:
            final_prepare.manifest(argparse.Namespace(student_dir=self.student, first_judge_dir=self.judge_dirs[FIRST], other_family_judge_dir=self.judge_dirs[OTHER],
                                                      judge_beside_dir=self.judge_dirs[BESIDE], input=["unrelated=" + self.unrelated]))
        return json.loads(out.getvalue())

    def stored_manifest(self):
        return store.read_json(os.path.join(self.student, "final", "manifest.json"))["manifest"]

    def rank_and_judge(self):
        """Rankings of the final test's lists in both runs, their pools, the chosen model's records of vectors,
        and a view of each judge: its checked-in loading options, a grade of its own for every pooled pair, and a
        log that accounts for them (a grading of each run)."""
        delivered = os.path.join(self.chosen, "delivered")
        self.pooled = {}
        for run, shift, tables in (("final", 0, ("queries/R", "queries/T", "queries/H", "queries/S")), ("final-reserved", 5, ("queries/S",))):
            self.pooled[run] = fabricate_rankings(os.path.join(self.student, "runs", run), RANKINGS, shift)
            for model in MODELS:
                for table in tables:
                    path = os.path.join(self.student, "runs", run, "vectors", model, table + ".json")
                    os.makedirs(os.path.dirname(path), exist_ok=True)
                    store.write_json(path, {"table": table, "model_path": self.model_path(model)})
                if run == "final-reserved":
                    for corpus in ("chronicle", "haystack"):
                        os.symlink(os.path.join(self.student, "runs", "final", "vectors", model, corpus), os.path.join(self.student, "runs", run, "vectors", model, corpus))
        whole = {(query, piece_id) for query, piece_id, _ in self.pooled["final"]}
        later = {(query, piece_id) for query, piece_id, _ in self.pooled["final-reserved"]} - whole
        self.views = {}
        for number, (role, _, _, _) in enumerate(final_prepare.JUDGES):
            view = self.views[role] = os.path.join(self.student, "judges", self.keys[role])
            os.makedirs(os.path.join(view, "judge"), mode=0o700)
            os.chmod(view, 0o700)
            store.write_json(os.path.join(view, "identity.json"), self.identities[role])
            store.write_json(os.path.join(view, "options.json"), self.options[role])
            store.write_json(os.path.join(view, "judge", "exports.json"), {"chronicle": "x", "haystack": "y"})
            grades = {}
            for run in ("final", "final-reserved"):
                for query, piece_id, place in self.pooled[run]:
                    grades[(query, piece_id)] = (place * 7 + len(query) + number) % 4
                os.makedirs(os.path.join(view, "runs", run))
                for name in student_judge.SHARED:
                    os.symlink(os.path.join(self.student, "runs", run, name), os.path.join(view, "runs", run, name))
            # The store as two gradings appended it: the whole run's pooled pairs, then those the reserved run adds.
            store.write_lines(os.path.join(view, "judge", "grades.jsonl"), [{"prompt": PROMPT, "query_id": query, "piece_id": piece_id, "grade": grades[(query, piece_id)], "answer": "made up"}
                                                                       for query, piece_id in sorted(whole) + sorted(later)])
            record = {"slices": "R,T,H", "prompt": PROMPT, "model": self.identities[role], "options": self.options[role], "answers_without_grade": 0}
            store.write_lines(os.path.join(view, "judge", "runs.jsonl"), [dict(record, run="final", pairs_already_graded=0, pairs_sent=len(whole)),
                                                                     dict(record, run="final-reserved", pairs_already_graded=len(whole), pairs_sent=len(later))])
        self.view = self.views[FIRST]
        self.first_answers = (len(whole), len(later))
        for role in self.views:
            self.bind(role)

    def bind(self, role):
        """Writes the final run's record of what its jobs appended to a judge's store, for the store as it is: the
        whole run's grading, the reserved run's, and behind them the answers of asking again."""
        path = final_writers.record_path(self.student, self.keys[role])
        if os.path.exists(path):
            os.remove(path)
        with open(final_writers.store_path(self.views[role]), "rb") as handle:
            lines = handle.read().splitlines(keepends=True)
        start = 0
        for run, kind, count in (("final", final_writers.GRADING, self.first_answers[0]), ("final-reserved", final_writers.GRADING, self.first_answers[1]),
                                 ("final", final_writers.AGAIN, len(lines) - sum(self.first_answers))):
            data, lines = b"".join(lines[:count]), lines[count:]
            more = {"requests": [[line["query_id"], line["piece_id"], line["attempt"]] for line in map(json.loads, data.splitlines())]} if kind == final_writers.AGAIN else {"parts": []}
            final_writers.write_record(self.student, self.views[role], self.judge_dirs[role], run, kind, start, data, more)
            start += len(data)

    def without_a_grade(self, role, pairs):
        """The store of a judge with these pooled pairs without a grade after their further requests, and the
        log's record of those requests."""
        path = os.path.join(self.views[role], "judge", "grades.jsonl")
        further = [{"prompt": PROMPT, "query_id": query, "piece_id": piece_id, "grade": None, "answer": "no grade", "attempt": number} for query, piece_id in pairs for number in (2, 3)]
        store.write_lines(path, [dict(line, grade=None) if (line["query_id"], line["piece_id"]) in pairs else line for line in store.read_lines(path)] + further)
        store.append_line(os.path.join(self.views[role], "judge", "runs.jsonl"), {"run": "final", "slices": "R,T,H", "prompt": PROMPT, "model": self.identities[role],
                                                                                 "options": self.options[role], "asked_again": True, "requests": len(further)})
        self.bind(role)

    def result_path(self):
        return os.path.join(self.student, "final", "final.json")

    def score(self, arms="LK-s1-256"):
        # `judge`, `run`, `reserved`, `arms`, `meta`: what the scoring took before it read the manifest.
        with contextlib.redirect_stdout(io.StringIO()):
            student_rule.final(argparse.Namespace(student_dir=self.student, judge=self.key, run="final", reserved="final-reserved", arms=arms, meta=None))
        return store.read_json(self.result_path())

    def refused(self, function, *arguments):
        with self.assertRaises(SystemExit) as refusal:
            function(*arguments)
        return str(refusal.exception)


class Manifest(Laid):
    def test_the_manifest_is_a_fixed_list_and_a_member_that_is_absent_is_a_refusal_that_names_it(self):
        # The reviewer's case (C1): the gate passed with one unrelated file named as its whole input.
        table = os.path.join(self.student, "runs", "final-reserved", "queries", "S.jsonl")
        os.rename(table, table + ".kept")
        self.assertIn(table, self.refused(self.manifest))
        os.rename(table + ".kept", table)
        out = self.manifest()
        stored = self.stored_manifest()
        self.assertEqual((out["resumed"], stored["of"], stored["arms"], stored["rankings"], stored["scripts"]["commit"]), (False, final_prepare.KIND_FINAL, ARMS, RANKINGS, COMMIT))
        self.assertEqual(sorted(stored["runs"]), ["final", "final-reserved"])
        self.assertEqual((sorted(stored["runs"]["final"]), sorted(stored["runs"]["final-reserved"])), (sorted(final_prepare.WHOLE_MEMBERS), sorted(final_prepare.RESERVED_MEMBERS)))
        self.assertEqual(sorted(stored["exclusion_tables"]), ["training", "tuning/H", "tuning/R", "tuning/S", "tuning/T"])
        self.assertEqual(sorted(stored["inputs"]), ["dataset/queries.jsonl", "dataset/record.json", "export/chronicle/sessions.jsonl", "export/haystack/records.jsonl",
                                                    "export/prepare.json", "scan/calls.jsonl", "scan/record.json", "scan/scanned-files.jsonl", "scan/sessions.jsonl"])
        self.assertEqual(sorted(stored["delivered"]["files"]), ["model.safetensors", "tokenizer_config.json"])
        self.assertEqual((stored["prompt"], stored["corpus_exports"]), (PROMPT, {"chronicle": "x", "haystack": "y"}))
        # The three judges: the first, by whose grades the choice was made, and the judge of another family decide.
        self.assertEqual([(judge["role"], judge["decides"], judge["key"], judge["options_file"]) for judge in stored["judges"]],
                         [(FIRST, True, self.keys[FIRST], "judge-options/Qwen__Qwen3-30B-A3B-Instruct-2507.json"),
                          (OTHER, True, self.keys[OTHER], "student-env/mistralai__Mistral-Small-4-119B-2603.one-sequence.json"),
                          (BESIDE, False, self.keys[BESIDE], "judge-options/Qwen__Qwen3.8-27B.json")])
        # The judge of another family is asked one sequence at a time; its options are those of its batched use
        # (unit J2's checked-in file) in everything else.
        self.assertEqual([judge["options"]["max_concurrent_sequences"] for judge in stored["judges"]], [None, 1, 256])
        batched = local_llm.read_options(os.path.join(final_prepare.SCRIPTS_DIRECTORY, "judge-options", "mistralai__Mistral-Small-4-119B-2603.json"))
        self.assertEqual(stored["judges"][1]["options"], dict(batched, max_concurrent_sequences=1))
        self.assertNotIn("unrelated", json.dumps(stored))

    def test_every_member_of_the_fixed_list_is_required(self):
        scan, tuning, final = os.path.join(self.scan, "transcripts"), os.path.join(self.data, "runs", "tuning"), os.path.join(self.student, "runs", "final")
        reserved = os.path.join(self.student, "runs", "final-reserved")
        members = [os.path.join(self.student, "choice.json"), os.path.join(self.chosen, "delivered.json"), os.path.join(self.chosen, "delivered", "model.safetensors"),
                   os.path.join(scan, "record.json"), os.path.join(scan, "scanned-files.jsonl"), os.path.join(scan, "calls.jsonl"), os.path.join(scan, "sessions.jsonl"),
                   os.path.join(self.data, "transcripts", "queries.jsonl"), os.path.join(tuning, "prepare.json"), os.path.join(tuning, "chronicle", "sessions.jsonl"),
                   os.path.join(tuning, "queries", "S.jsonl"), os.path.join(self.student, "train", "fq", "queries.jsonl"), os.path.join(self.student, "final", "synthetic-draw.json")]
        members += [os.path.join(final, name) for name in final_prepare.WHOLE_MEMBERS if not name.startswith(("chronicle", "prepare"))]
        members += [os.path.join(reserved, name) for name in final_prepare.RESERVED_MEMBERS if not name.startswith("prepare")]
        for path in members:
            os.rename(path, path + ".kept")
            message = self.refused(self.manifest)
            self.assertTrue(path in message or "choice" in message or "model.safetensors" in message, (path, message))
            os.rename(path + ".kept", path)
            self.assertFalse(os.path.exists(os.path.join(self.student, "final", "manifest.json")))
        self.assertFalse(self.manifest()["resumed"])

    def test_the_gate_goes_on_only_with_the_identical_run_and_names_what_differs(self):
        self.assertFalse(self.manifest()["resumed"])
        self.assertTrue(self.manifest()["resumed"])
        table = os.path.join(self.student, "runs", "final", "queries", "R.jsonl")
        with open(table, "a") as handle:
            handle.write("\n")
        self.assertIn("runs/final/queries/R.jsonl: differs", self.refused(self.manifest))

    def test_a_member_that_changed_since_an_earlier_step_read_it_is_a_refusal(self):
        with open(os.path.join(self.scan, "transcripts", "calls.jsonl"), "a") as handle:
            handle.write("\n")
        self.assertIn("scan/calls.jsonl", self.refused(self.manifest))

    def test_the_gate_refuses_without_a_choice_a_changed_delivered_directory_and_another_judge(self):
        with open(os.path.join(self.chosen, "delivered", "tokenizer_config.json"), "w") as handle:
            handle.write("{}")
        self.assertIn("not as it was recorded", self.refused(self.manifest))
        with open(os.path.join(self.chosen, "delivered", "tokenizer_config.json"), "w") as handle:
            json.dump({"model_max_length": 10 ** 30}, handle, indent=2)
            handle.write("\n")
        self.record_choice(judge="another-judge-000000000000")
        self.assertIn("the first judge is not the one", self.refused(self.manifest))
        self.record_choice()
        # A directory that is not the role's model, and a judge that is not given.
        kept = dict(self.judge_dirs)
        self.judge_dirs[OTHER] = kept[BESIDE]
        self.assertIn("is not its directory", self.refused(self.manifest))
        self.judge_dirs = kept
        chosen = store.read_json(os.path.join(self.student, "choice.json"))["chosen"]
        self.record_choice(chosen=dict(chosen, delivered_identity="another"))
        self.assertIn("not the one the choice recorded", self.refused(self.manifest))
        self.record_choice(chosen=None)
        self.assertEqual(self.refused(self.manifest), final_prepare.NO_CHOICE)
        os.remove(os.path.join(self.student, "choice.json"))
        self.assertEqual(self.refused(self.manifest), final_prepare.NO_CHOICE)

    def test_a_written_slice_that_is_not_of_the_draw_or_an_audit_of_other_queries_is_a_refusal(self):
        draw = os.path.join(self.student, "final", "synthetic-draw.json")
        store.write_json(draw, {"S2": [12, 13, 14], "S2r": [0, 1, 2], "seeds": {}})
        self.assertIn("is not the slice S2 of the draw", self.refused(self.manifest))
        store.write_json(draw, {"S2": [12, 13, 14, 15], "S2r": [0, 1, 2], "seeds": {}})
        audit = os.path.join(self.student, "runs", "final", "results", "audit-queries.jsonl")
        store.write_lines(audit, store.read_lines(audit)[1:])
        self.assertIn("the audit of A2", self.refused(self.manifest))

    def test_the_arms_are_the_plan_s_nine_the_lists_every_width_of_their_models_and_the_window_the_ruling_s(self):
        self.assertEqual((final_prepare.final_arms("train/LK-s1"), final_prepare.final_rankings("train/LK-s1")), (ARMS, RANKINGS))
        self.assertEqual(len(RANKINGS), 17)
        self.assertEqual(tuple(final_prepare.FINAL), (None, "2026-12-05T01:00:00Z", "2026-12-06T21:58:09Z", "final", "final-reserved", "final.json", True))

    def test_the_scripts_commit_is_refused_while_their_directory_has_uncommitted_changes(self):
        repository = os.path.join(self.temporary.name, "repository")
        os.makedirs(os.path.join(repository, "scripts"))
        with open(os.path.join(repository, "scripts", "a.py"), "w") as handle:
            handle.write("1\n")
        for command in (["init", "-q"], ["add", "."], ["-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "one"]):
            subprocess.run(["git", "-C", repository] + command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
        head = subprocess.run(["git", "-C", repository, "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
        self.assertEqual(final_prepare.commit_of(os.path.join(repository, "scripts")), head)
        with open(os.path.join(repository, "scripts", "b.py"), "w") as handle:
            handle.write("2\n")
        self.assertIn("uncommitted", self.refused(final_prepare.commit_of, os.path.join(repository, "scripts")))
        os.remove(os.path.join(repository, "scripts", "b.py"))
        with open(os.path.join(repository, "scripts", "a.py"), "w") as handle:
            handle.write("3\n")
        self.assertIn("uncommitted", self.refused(final_prepare.commit_of, os.path.join(repository, "scripts")))


class Scoring(Laid):
    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()

    def test_the_scoring_reads_the_manifest_and_scores_its_arms(self):
        # The reviewer's case (C1): a scoring took whatever arms it was given, without the chosen arm.
        first = self.score(arms="student-256")
        self.assertEqual([(judge["role"], judge["judge"], judge["decides"], judge["withheld"], judge["pairs_without_a_grade"], judge["assignments_measured"]) for judge in first["judges"]],
                         [(FIRST, self.keys[FIRST], True, False, 0, 1), (OTHER, self.keys[OTHER], True, False, 0, 1), (BESIDE, self.keys[BESIDE], False, False, 0, 1)])
        for judge in first["judges"]:
            self.assertEqual(sorted(judge["arms"]), sorted(arm for arm in ARMS if arm != "eg2-768"))
            self.assertIn("without the queries whose text a training passage holds", judge["arms"]["LK-s1-256"]["primary_apart"])
            self.assertEqual(sorted(judge["arms"]["LK-s1-256"]["primary_apart"])[:3], ["Chronicle's queries", "Haystack's queries", "the cohort held-out"])
            self.assertEqual(judge["outcomes"], {width: student_rule.rule_outcome(judge["arms"]["LK-s1-" + width]["whole_corpus"]) for width in ("256", "128")})
        # Each judge is read by its own grades: the graded measures differ between judges, the written slice's does not.
        primary = [judge["arms"]["LK-s1-256"]["whole_corpus"]["primary"] for judge in first["judges"]]
        confirming = [judge["arms"]["LK-s1-256"]["whole_corpus"]["confirming"] for judge in first["judges"]]
        self.assertNotEqual(primary[0], primary[1])
        self.assertEqual((confirming[0], confirming[0]), (confirming[1], confirming[2]))
        self.assertEqual((first["of"], first["chosen_model"], first["manifest_commit"], first["widths"]), (final_prepare.KIND_FINAL, "LK-s1", COMMIT, ["256", "128"]))
        self.assertEqual(first["manifest_sha256"], student_deliver.sha256_of(os.path.join(self.student, "final", "manifest.json")))
        # The verdict of each width names the outcome by each of the two judges that decide, and the third beside.
        for width in ("256", "128"):
            verdict = first["verdict"][width]
            by = {judge["role"]: judge["outcomes"][width] for judge in first["judges"]}
            self.assertEqual((verdict["by"], verdict["beside"]), ({FIRST: by[FIRST], OTHER: by[OTHER]}, {BESIDE: by[BESIDE]}))
            self.assertEqual(verdict["verdict"] == student_rule.PROPOSED, by[FIRST] == by[OTHER] == student_rule.THE_CONDITIONS_HOLD)

    def test_a_run_is_scored_once(self):
        # The reviewer's case (C1): a second scoring succeeded and replaced the first.
        first = self.score(arms="student-256")
        self.assertIn("scored once", self.refused(self.score, "eg2-256"))
        self.assertEqual(store.read_json(self.result_path()), first)

    def test_a_changed_input_is_a_refusal_that_names_it(self):
        # One byte of a query table, of the chosen directory, of an exclusion table: each stops the scoring.
        table = os.path.join(self.student, "runs", "final", "queries", "T.jsonl")
        weights = os.path.join(self.chosen, "delivered", "model.safetensors")
        exclusion = os.path.join(self.data, "runs", "tuning", "queries", "S.jsonl")
        for path, named in ((table, "queries/T.jsonl"), (weights, "model.safetensors"), (exclusion, "tuning/S")):
            with open(path, "rb") as handle:
                kept = handle.read()
            with open(path, "ab") as handle:
                handle.write(b" ")
            self.assertIn(named, self.refused(self.score))
            with open(path, "wb") as handle:
                handle.write(kept)
            self.assertFalse(os.path.exists(self.result_path()))
        os.remove(os.path.join(self.student, "final", "manifest.json"))
        self.assertIn("manifest.json", self.refused(self.score))

    def test_an_arm_without_a_ranking_and_a_ranking_of_another_arm_are_refusals(self):
        ranking = os.path.join(self.student, "runs", "final-reserved", "rankings", "T", "student-256.jsonl")
        os.rename(ranking, ranking + ".kept")
        self.assertIn("without a ranking: student-256", self.refused(self.score))
        os.rename(ranking + ".kept", ranking)
        added = os.path.join(self.student, "runs", "final", "rankings", "S", "K-s1-256.jsonl")
        store.write_lines(added, store.read_lines(os.path.join(self.student, "runs", "final", "rankings", "S", "eg2-256.jsonl")))
        self.assertIn("not in the manifest: K-s1-256", self.refused(self.score))
        self.assertFalse(os.path.exists(self.result_path()))

    def test_vectors_of_the_chosen_model_that_are_not_of_the_delivered_directory_are_a_refusal(self):
        record = os.path.join(self.student, "runs", "final-reserved", "vectors", "LK-s1", "queries", "S.json")
        store.write_json(record, {"table": "queries/S", "model_path": os.path.join(self.chosen, "model")})
        self.assertIn(record, self.refused(self.score))
        os.remove(record)
        self.assertIn(record, self.refused(self.score))

    def test_a_judge_without_its_view_or_with_a_view_of_another_model_other_options_or_other_runs_is_a_refusal(self):
        # Each of the three judges is a part of the run: a part that is missing is a refusal that names the judge.
        for role in (FIRST, OTHER, BESIDE):
            view = self.views[role]
            os.rename(view, view + ".kept")
            self.assertIn(self.keys[role], self.refused(self.score))
            os.rename(view + ".kept", view)
            store.write_json(os.path.join(view, "identity.json"), dict(self.identities[role], directory_name="another"))
            self.assertIn("the view of %s (%s) is not of its model" % (role, self.keys[role]), self.refused(self.score))
            store.write_json(os.path.join(view, "identity.json"), self.identities[role])
        # The judge of another family is asked one sequence at a time: a view with its batched options is not its.
        batched = local_llm.read_options(os.path.join(final_prepare.SCRIPTS_DIRECTORY, "judge-options", "mistralai__Mistral-Small-4-119B-2603.json"))
        store.write_json(os.path.join(self.views[OTHER], "options.json"), batched)
        self.assertIn("does not have the judge's checked-in loading options (student-env/mistralai__Mistral-Small-4-119B-2603.one-sequence.json)", self.refused(self.score))
        os.remove(os.path.join(self.views[OTHER], "options.json"))
        self.assertIn("options.json", self.refused(self.score))
        store.write_json(os.path.join(self.views[OTHER], "options.json"), self.options[OTHER])
        link = os.path.join(self.views[BESIDE], "runs", "final", "pool")
        os.remove(link)
        os.symlink(os.path.join(self.student, "runs", "final-reserved", "pool"), link)
        self.assertIn("of run final is not of the unit's run (pool)", self.refused(self.score))
        self.assertFalse(os.path.exists(self.result_path()))

    def test_a_scoring_that_stopped_before_its_result_is_completed_only_over_the_files_it_began_with(self):
        original = store.write_json

        def stops_at_the_result(path, value):
            if path == self.result_path():
                raise test_final_prepare.Stopped()
            original(path, value)

        with mock.patch.object(store, "write_json", stops_at_the_result), self.assertRaises(test_final_prepare.Stopped):
            self.score()
        self.assertTrue(os.path.exists(os.path.join(self.student, "final", "final.started.json")))
        self.assertFalse(os.path.exists(self.result_path()))
        grades = os.path.join(self.view, "judge", "grades.jsonl")
        lines = store.read_lines(grades)
        store.write_lines(grades, lines[:-1] + [dict(lines[-1], grade=(lines[-1]["grade"] + 1) % 4)])
        self.bind(FIRST)
        self.assertIn("judge/grades.jsonl", self.refused(self.score))
        store.write_lines(grades, lines)
        self.bind(FIRST)
        self.assertEqual(sorted(self.score()["verdict"]), ["128", "256"])

    def test_a_pair_that_can_still_be_asked_is_refused_before_the_scoring_begins(self):
        for role in (OTHER, BESIDE):
            grades = os.path.join(self.views[role], "judge", "grades.jsonl")
            lines = store.read_lines(grades)
            store.write_lines(grades, lines[:-1] + [dict(lines[-1], grade=None)])
            self.bind(role)
            message = self.refused(self.score)
            self.assertIn("can still be asked", message)
            self.assertIn(self.keys[role], message)
            store.write_lines(grades, lines)
            self.bind(role)
        self.assertFalse(os.path.exists(os.path.join(self.student, "final", "final.started.json")))

    def test_a_pair_without_a_grade_is_read_under_each_grade_by_its_judge_alone_and_too_many_withhold_that_judge(self):
        # One pair of the judge of another family has no grade after its requests: its figures are read under each
        # of the four grades; the other judges' figures are not touched (no judge's grade fills another's pair).
        pairs = sorted({(query, piece_id) for query, piece_id, _ in self.pooled["final"] if query != "t"})
        self.without_a_grade(OTHER, pairs[:1])
        # The judge beside has more such pairs than the reading under each grade is made for: its reading is withheld.
        self.without_a_grade(BESIDE, pairs[:student_rule.MOST_PAIRS_WITHOUT_GRADE + 1])
        out = self.score()
        by_role = {judge["role"]: judge for judge in out["judges"]}
        self.assertEqual([(by_role[role]["pairs_without_a_grade"], by_role[role]["assignments_measured"], by_role[role]["withheld"]) for role in (FIRST, OTHER, BESIDE)],
                         [(0, 1, False), (1, 4, False), (student_rule.MOST_PAIRS_WITHOUT_GRADE + 1, 0, True)])
        self.assertEqual(sorted(by_role[OTHER]["under"]), ["0", "1", "2", "3"])
        self.assertEqual((by_role[BESIDE]["arms"], by_role[BESIDE]["outcomes"]), (None, {"256": student_rule.TOO_MANY, "128": student_rule.TOO_MANY}))
        # Withheld is an outcome of its own kind: it stands beside here and decides nothing.
        self.assertEqual(out["verdict"]["256"]["beside"], {BESIDE: student_rule.TOO_MANY})
        self.assertEqual(out["verdict"]["256"]["by"], {FIRST: by_role[FIRST]["outcomes"]["256"], OTHER: by_role[OTHER]["outcomes"]["256"]})

    def test_a_width_is_proposed_only_if_the_conditions_hold_by_both_judges_that_decide(self):
        hold, undecided, loss, withheld = student_rule.THE_CONDITIONS_HOLD, student_rule.NOT_SHOWN, student_rule.LOSS_SHOWN, student_rule.TOO_MANY
        for first, other, beside, expected in ((hold, hold, loss, student_rule.PROPOSED), (hold, hold, withheld, student_rule.PROPOSED), (hold, undecided, hold, student_rule.NOT_PROPOSED),
                                               (undecided, hold, hold, student_rule.NOT_PROPOSED), (hold, loss, hold, student_rule.NOT_PROPOSED), (hold, withheld, hold, student_rule.NOT_PROPOSED),
                                               (loss, loss, hold, student_rule.NOT_PROPOSED)):
            verdict = student_rule.verdict_of({FIRST: (True, first), OTHER: (True, other), BESIDE: (False, beside)})
            self.assertEqual(verdict, {"verdict": expected, "by": {FIRST: first, OTHER: other}, "beside": {BESIDE: beside}})
        self.assertEqual(student_rule.verdict_of({})["verdict"], student_rule.NOT_PROPOSED)
        # The outcome of the rule for an arm: the conditions on the clustered interval, under every grade.
        holds = {"primary": True, "confirming": True, "guard": True}
        words = {"primary": student_rule.HOLDS, "confirming": student_rule.HOLDS, "guard": student_rule.HOLDS}

        def outcome(conditions, primary):
            return student_rule.rule_outcome({"conditions_on_the_clustered_interval": conditions, "outcome_on_the_clustered_interval": dict(words, primary=primary)})

        self.assertEqual(outcome(holds, student_rule.HOLDS), hold)
        self.assertEqual(outcome(dict(holds, guard={"under_every_grade": False}), student_rule.HOLDS), undecided)
        self.assertEqual(outcome(dict(holds, primary={"under_every_grade": True}), student_rule.HOLDS), hold)
        self.assertEqual(outcome(dict(holds, primary=False), student_rule.NOT_DECIDED), undecided)
        # A confirming measure or a guard that is not held, and a measure without a value, are "not shown either
        # way" too: the name does not say that more queries would decide it.
        self.assertEqual(undecided, "not shown either way")
        self.assertEqual(outcome(dict(holds, confirming=False), student_rule.HOLDS), undecided)
        self.assertEqual(outcome(dict(holds, guard=False), student_rule.HOLDS), undecided)
        self.assertEqual(outcome(dict(holds, primary=False), student_rule.NO_VALUE), undecided)
        self.assertEqual(outcome(dict(holds, primary=False), student_rule.LOSS_SHOWN), loss)
        # A loss that is shown under some grades only is not shown.
        self.assertEqual(outcome(dict(holds, primary=False), {"differs": [student_rule.LOSS_SHOWN, student_rule.NOT_DECIDED]}), undecided)


class Accounted(Laid):
    """Point 9 of the owner's decision on the judges: a judge's store is admitted only if its own log accounts for
    every answer of a pooled pair. A grade that reached a store without a record (a seeded or a copied one) is bound
    to no model and no loading options."""

    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()
        self.pairs = sorted({(query, piece_id) for run in self.pooled.values() for query, piece_id, _ in run})
        self.whole = len({(query, piece_id) for query, piece_id, _ in self.pooled["final"]})

    def log(self, role):
        return os.path.join(self.views[role], "judge", "runs.jsonl")

    def not_admitted(self, role, what):
        message = self.refused(self.score)
        self.assertIn("%s (%s): %s" % (role, self.keys[role], what), message)
        self.assertIn("its store is not admitted", message)
        self.assertFalse(os.path.exists(self.result_path()) or os.path.exists(os.path.join(self.student, "final", "final.started.json")))

    def test_a_store_whose_log_accounts_for_every_answer_is_admitted(self):
        judges = {judge["role"]: judge for judge in self.stored_manifest()["judges"]}
        runs = ("final", "final-reserved")
        self.assertEqual(student_rule.accounted(self.views[FIRST], judges[FIRST], runs),
                         {"pooled_pairs": len(self.pairs), "gradings": 2, "pairs_sent": len(self.pairs), "records_of_asking_again": 0, "further_answers": 0})
        # A pair asked again twice, with the record of the two requests; and a grading that found nothing to send.
        self.without_a_grade(OTHER, self.pairs[:1])
        records = store.read_lines(self.log(OTHER))
        store.write_lines(self.log(OTHER), records[:2] + [dict(records[1], pairs_already_graded=len(self.pairs), pairs_sent=0)] + records[2:])
        self.assertEqual(student_rule.accounted(self.views[OTHER], judges[OTHER], runs),
                         {"pooled_pairs": len(self.pairs), "gradings": 3, "pairs_sent": len(self.pairs), "records_of_asking_again": 1, "further_answers": 2})

    def test_a_store_seeded_with_a_pooled_pair_s_grade_is_refused(self):
        # The grade of one pooled pair was in the store before the run was graded: the grading found it and sent
        # one pair fewer. No record says who gave that grade.
        for role in (FIRST, OTHER, BESIDE):
            records = store.read_lines(self.log(role))
            store.write_lines(self.log(role), [dict(records[0], pairs_already_graded=1, pairs_sent=self.whole - 1), records[1]])
            self.not_admitted(role, "1 pooled pairs of run final had an answer that no record of the log accounts for when it was graded")
            store.write_lines(self.log(role), records)

    def test_a_log_with_a_record_of_another_model_or_of_other_options_is_refused(self):
        records = store.read_lines(self.log(OTHER))
        store.write_lines(self.log(OTHER), [records[0], dict(records[1], model=self.identities[BESIDE])])
        self.not_admitted(OTHER, "1 records of the store's log for these runs are of another model or of other loading options")
        store.write_lines(self.log(OTHER), [dict(record, options=dict(record["options"], max_concurrent_sequences=None)) for record in records])
        self.not_admitted(OTHER, "2 records of the store's log for these runs are of another model or of other loading options")
        # A record that names no options is of no checked-in options.
        store.write_lines(self.log(OTHER), [{name: value for name, value in record.items() if name != "options"} for record in records])
        self.not_admitted(OTHER, "2 records of the store's log for these runs are of another model or of other loading options")

    def test_a_pooled_pair_with_an_answer_and_no_record_is_refused(self):
        # A further answer of a pooled pair that no record of asking again accounts for.
        grades = os.path.join(self.views[BESIDE], "judge", "grades.jsonl")
        lines = store.read_lines(grades)
        store.write_lines(grades, lines + [dict(lines[0], grade=3)])
        self.not_admitted(BESIDE, "1 further answers of pooled pairs in the store and 0 requests in the log's records of asking again: 1 answers are of no record")
        store.write_lines(grades, lines)
        # A store without a log, and a log without a record of these runs.
        records = store.read_lines(self.log(BESIDE))
        os.remove(self.log(BESIDE))
        self.assertIn(self.log(BESIDE), self.refused(self.score))
        store.write_lines(self.log(BESIDE), [dict(record, run="another-run") for record in records])
        self.not_admitted(BESIDE, "the store's log has no record of the runs final, final-reserved")
        # One run graded and the other not: the other's pooled pairs were sent by no grading.
        self.assertGreater(len(self.pairs), self.whole)
        store.write_lines(self.log(BESIDE), records[:1])
        self.not_admitted(BESIDE, "%d pooled pairs were sent by no grading of the log" % (len(self.pairs) - self.whole))
        # A pair that entered the store between the two gradings without a record.
        store.write_lines(self.log(BESIDE), [records[0], dict(records[1], pairs_already_graded=records[1]["pairs_already_graded"] + 1)])
        self.not_admitted(BESIDE, "1 pairs entered the store between two gradings without a record of the log")
        # More answers of a pair than its first and two further ones, though records of asking again count them.
        store.write_lines(self.log(BESIDE), records + [dict(records[0], asked_again=True, requests=3)])
        store.write_lines(grades, lines + [dict(lines[0], attempt=number) for number in (2, 3, 4)])
        self.not_admitted(BESIDE, "a pooled pair has 4 answers, more than its first and 2 further ones")


class Corpus(Laid):
    """The manifest binds the corpus's payload (the reviewer's check of the final test's code, finding 1): the texts
    the pool gives the judges and the tables of vectors the rankings reuse are read after the manifest is written."""

    def setUp(self):
        super().setUp()
        self.manifest()

    def changed(self, name):
        path = os.path.realpath(os.path.join(self.student, "runs", "final", name))
        with open(path, "rb") as handle:
            data = handle.read()
        with open(path, "wb") as handle:
            handle.write(data.replace(b'"t": "', b'"t": "another ', 1) if name.endswith("texts.jsonl") else data + b"!")
        with open(path, "rb") as handle:
            self.assertNotEqual(handle.read(), data)

    def test_a_passage_changed_after_the_manifest_is_a_refusal(self):
        # The review's case: one passage of Chronicle's texts is altered after the manifest is written.
        self.assertEqual(final_prepare.verified_manifest(final_prepare.FINAL, self.student), self.stored_manifest())
        self.changed("chronicle/texts.jsonl")
        self.assertIn("chronicle/texts.jsonl", self.refused(final_prepare.verified_manifest, final_prepare.FINAL, self.student))

    def test_a_reused_table_of_vectors_changed_after_the_manifest_is_a_refusal(self):
        for name in ("vectors/eg2/chronicle/texts.f16.npy", "vectors/reference/haystack/texts.f16.npy", "vectors/LK-s1/chronicle/texts.json", "haystack/texts.jsonl", "haystack/records.jsonl"):
            self.manifest()
            self.changed(name)
            self.assertIn(name, self.refused(final_prepare.verified_manifest, final_prepare.FINAL, self.student))
            os.remove(os.path.join(self.student, "final", "manifest.json"))

    def test_the_manifest_holds_the_texts_and_the_reused_tables_of_the_four_models(self):
        self.assertEqual(sorted(self.stored_manifest()["corpus"]), sorted(["chronicle/texts.jsonl", "haystack/texts.jsonl", "haystack/records.jsonl"] + [
            "vectors/%s/%s/texts.%s" % (model, corpus, kind) for model in MODELS for corpus in ("chronicle", "haystack") for kind in ("f16.npy", "json")]))

    def test_queries_embedded_from_another_directory_than_the_corpus_are_a_refusal(self):
        self.rank_and_judge()
        record = os.path.join(self.student, "runs", "final", "vectors", "eg2", "queries", "T.json")
        store.write_json(record, dict(store.read_json(record), model_path=self.model_path("student")))
        self.assertIn("does not say that it was embedded from the directory the corpus's vectors of eg2 were embedded from", self.refused(self.score))
        self.assertFalse(os.path.exists(self.result_path()))


class Empty(Laid):
    """No pooled pair in any slice of real queries (the reviewer's check of the final test's code, finding 3): every
    query of R, T and H has fewer candidates than a scored query needs, so the three slices' pools and rankings are
    there and empty. The admission ended with an exception; the plan has the outcome "not shown either way"."""

    def lay_out(self, **arguments):
        # No session of the corpus ended before a call and no record was created before one: no query has a candidate.
        frame = os.path.join(self.scan, "transcripts", "sessions.jsonl")
        store.write_lines(frame, [dict(session, last_ms=final_prepare.WINDOW_END_MS) for session in store.read_lines(frame)])
        records = os.path.join(self.data, "runs", "tuning", "haystack", "records.jsonl")
        store.write_lines(records, [dict(record, created_ms=final_prepare.WINDOW_END_MS) for record in store.read_lines(records)])
        return super().lay_out(**arguments)

    def test_no_pooled_pair_is_the_outcome_not_shown_either_way_and_no_exception(self):
        self.manifest()
        self.rank_and_judge()
        for run in ("final", "final-reserved"):
            for name in ("R", "T", "H"):
                table = store.read_lines(os.path.join(self.student, "runs", run, "queries", name + ".jsonl"))
                self.assertTrue(table)
                self.assertFalse(any(query["scored"] for query in table))
                self.assertEqual(store.read_lines(os.path.join(self.student, "runs", run, "pool", name + ".jsonl")), [])
                # A ranking holds a line for each scored query, as rank.py writes it: none.
                for arm in os.listdir(os.path.join(self.student, "runs", run, "rankings", name)):
                    store.write_lines(os.path.join(self.student, "runs", run, "rankings", name, arm), [])
        # Two ordinary gradings that sent no pair, and a store without an answer.
        for role, view in self.views.items():
            self.assertEqual([record["pairs_sent"] for record in store.read_lines(os.path.join(view, "judge", "runs.jsonl"))], [0, 0])
            self.assertEqual(store.read_lines(os.path.join(view, "judge", "grades.jsonl")), [])
        out = self.score()
        self.assertEqual(len(out["judges"]), 3)
        for judge in out["judges"]:
            self.assertEqual(judge["the_log_accounts_for"]["pooled_pairs"], 0)
            self.assertEqual(judge["outcomes"], {"256": student_rule.NOT_SHOWN, "128": student_rule.NOT_SHOWN})
        self.assertEqual({width: entry["verdict"] for width, entry in out["verdict"].items()}, {"256": student_rule.NOT_PROPOSED, "128": student_rule.NOT_PROPOSED})


class Bound(Laid):
    """A store's answers are bound to the writer that appended them (the reviewer's check of the final test's code,
    finding 4). The store's log counts answers; the final run's own record says which bytes each of its jobs
    appended under which judge, and the scoring admits a store only by it."""

    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()

    def grades(self, role):
        return os.path.join(self.views[role], "judge", "grades.jsonl")

    def not_bound(self, role, what):
        message = self.refused(self.score)
        self.assertIn("%s (%s): %s" % (role, self.keys[role], what), message)
        self.assertIn("its store is not admitted", message)
        self.assertFalse(os.path.exists(self.result_path()) or os.path.exists(os.path.join(self.student, "final", "final.started.json")))

    def test_one_judge_s_answers_in_another_judge_s_store_are_refused(self):
        # The review's case: the grades file of the judge of another family replaced by the first judge's file of
        # the same pairs and the same count; its options, its identity and its log stay as they were.
        self.assertEqual([(line["query_id"], line["piece_id"]) for line in store.read_lines(self.grades(FIRST))], [(line["query_id"], line["piece_id"]) for line in store.read_lines(self.grades(OTHER))])
        self.assertNotEqual(store.read_lines(self.grades(FIRST)), store.read_lines(self.grades(OTHER)))
        shutil.copyfile(self.grades(FIRST), self.grades(OTHER))
        self.not_bound(OTHER, "the bytes 0 to")

    def test_a_further_answer_in_the_place_of_a_grade_is_refused(self):
        # A pair that has a grade is "asked again": a further answer behind its grade, which readers take; the
        # store's log counts one request, and the final run's record holds the appended bytes.
        first = store.read_lines(self.grades(OTHER))[0]
        store.append_line(self.grades(OTHER), dict(first, grade=(first["grade"] + 1) % 4, attempt=2))
        store.append_line(os.path.join(self.views[OTHER], "judge", "runs.jsonl"), {"run": "final", "slices": "R,T,H", "prompt": PROMPT, "model": self.identities[OTHER],
                                                                                 "options": self.options[OTHER], "asked_again": True, "requests": 1})
        self.bind(OTHER)
        self.not_bound(OTHER, "1 pooled pairs were asked again though an earlier answer of theirs had a grade")

    def test_an_answer_that_no_recorded_job_appended_is_refused(self):
        # A pair's first answer holds no grade, as a grading left it; a further answer with a grade stands behind
        # it and the store's log counts one request, but no job of the final run recorded that it appended it.
        lines = store.read_lines(self.grades(OTHER))
        store.write_lines(self.grades(OTHER), [dict(lines[0], grade=None)] + lines[1:])
        self.bind(OTHER)
        store.append_line(self.grades(OTHER), dict(lines[0], grade=2, attempt=2))
        store.append_line(os.path.join(self.views[OTHER], "judge", "runs.jsonl"), {"run": "final", "slices": "R,T,H", "prompt": PROMPT, "model": self.identities[OTHER],
                                                                                 "options": self.options[OTHER], "asked_again": True, "requests": 1})
        self.not_bound(OTHER, "1 answers of pooled pairs were appended by no recorded job of the final run")


class StubJudge:
    """In a judge model's place: a grade that is a function of the message, and none for the first message of a
    batch at the first asking."""

    version = "stub"
    asked = 0

    def __init__(self, model_dir, options):
        pass

    def answers(self, messages, sampling):
        StubJudge.asked += 1
        return ["no grade here" if StubJudge.asked == 1 and place == 0 else "GRADE: %d" % (len(json.dumps(message)) % 4) for place, message in enumerate(messages)]


class JudgeByOptions:
    """In a judge model's place: a grade that is a function of the message, in an answer that says by which loading
    options the model was loaded."""

    version = "stub"

    def __init__(self, model_dir, options):
        self.sequences = options["max_concurrent_sequences"]

    def answers(self, messages, sampling):
        return ["GRADE: %d (loaded for %s sequences at once)" % (len(json.dumps(message)) % 4, self.sequences) for message in messages]


class Writers(Laid):
    """The final run's writers (final_writers.py) around unit J2's tools as they are, with a stub in the model's
    place: a grading in two parts, their merge, a re-asking; the final run's record of each; the admission."""

    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()
        # The store of the judge beside as it was before the reserved run was graded, and no record of that.
        self.view = self.views[BESIDE]
        with open(final_writers.store_path(self.view), "rb") as handle:
            lines = handle.read().splitlines(keepends=True)
        with open(final_writers.store_path(self.view), "wb") as handle:
            handle.write(b"".join(lines[:self.first_answers[0]]))
        log = os.path.join(self.view, "judge", "runs.jsonl")
        store.write_lines(log, store.read_lines(log)[:1])
        self.later, self.first_answers = self.first_answers[1], (self.first_answers[0], 0)
        self.bind(BESIDE)
        record = final_writers.record_path(self.student, self.keys[BESIDE])
        store.write_lines(record, store.read_lines(record)[:1])
        self.options_file = os.path.join(final_prepare.SCRIPTS_DIRECTORY, [options for role, _, _, options in final_prepare.JUDGES if role == BESIDE][0])
        self.parts = [os.path.join(self.view, "judge", "parts", "final-reserved.%d-of-2.jsonl" % part) for part in (1, 2)]
        StubJudge.asked = 0

    def of_the_judge(self, **more):
        return argparse.Namespace(student_dir=self.student, model_dir=self.judge_dirs[BESIDE], run="final-reserved", slices="R,T,H", **more)

    def graded_in_two_parts(self):
        with mock.patch.object(local_llm, "LocalModel", StubJudge), contextlib.redirect_stdout(io.StringIO()):
            for part in (1, 2):
                final_writers.grade(self.of_the_judge(options=self.options_file, part=part, of=2, out=self.parts[part - 1]))

    def test_a_grading_its_merge_and_a_re_asking_are_recorded_and_the_store_is_admitted(self):
        self.graded_in_two_parts()
        with mock.patch.object(local_llm, "LocalModel", StubJudge), contextlib.redirect_stdout(io.StringIO()):
            final_writers.merge(self.of_the_judge(parts=",".join(self.parts)))
            final_writers.again(self.of_the_judge())
        records = store.read_lines(final_writers.record_path(self.student, self.keys[BESIDE]))
        self.assertEqual([(record["run"], record["kind"], record["lines"]) for record in records], [("final", "grading", self.first_answers[0]), ("final-reserved", "grading", self.later),
                                                                                                  ("final-reserved", "again", 1)])
        self.assertEqual([record["start"] for record in records[1:]], [record["end"] for record in records[:-1]])
        self.assertEqual(len(records[2]["requests"]), 1)
        self.assertEqual(records[2]["requests"][0][2], 2)
        judges = {judge["role"]: judge for judge in self.stored_manifest()["judges"]}
        self.assertEqual(student_rule.bound(self.student, self.view, judges[BESIDE], ("final", "final-reserved")),
                         {"records_of_the_final_run_s_jobs": 3, "answers_of_pooled_pairs_bound_to_them": sum(self.first_answers) + self.later + 1})
        self.assertEqual(sorted(self.score()["verdict"]), ["128", "256"])

    def test_a_part_that_is_not_the_file_its_grading_wrote_is_not_merged(self):
        self.graded_in_two_parts()
        lines = store.read_lines(self.parts[1])
        store.write_lines(self.parts[1], [dict(lines[0], grade=(lines[0]["grade"] + 1) % 4)] + lines[1:])
        size = os.path.getsize(final_writers.store_path(self.view))
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual("refused: %s is not merged: its bytes are not those that its grading wrote" % self.parts[1],
                             self.refused(final_writers.merge, self.of_the_judge(parts=",".join(self.parts))))
        self.assertEqual(os.path.getsize(final_writers.store_path(self.view)), size)

    def graded_by(self, options_file, part, out):
        with mock.patch.object(local_llm, "LocalModel", JudgeByOptions), contextlib.redirect_stdout(io.StringIO()):
            final_writers.grade(self.of_the_judge(options=options_file, part=part, of=2, out=out))

    def graded_with_other_options(self):
        """Part 1 graded by other loading options than the store's, at the part's place: its answers, the record of
        unit J2's tool and the writers' record of it. Such a grading passes while the view and its log say those
        options; they say the store's own again afterwards. Returns the other options."""
        others = os.path.join(self.temporary.name, "other-options.json")
        with open(self.options_file) as handle:
            store.write_json(others, dict(json.load(handle), max_concurrent_sequences=1))
        said, log = student_judge.options_path(self.view), os.path.join(self.view, "judge", "runs.jsonl")
        kept = {}
        for path in (said, log):
            with open(path, "rb") as handle:
                kept[path] = handle.read()
        store.write_json(said, local_llm.read_options(others))
        store.write_lines(log, [dict(record, options=local_llm.read_options(others)) for record in store.read_lines(log)])
        self.graded_by(others, 1, self.parts[0])
        for path, data in kept.items():
            with open(path, "wb") as handle:
                handle.write(data)
        self.assertNotEqual(local_llm.read_options(others), local_llm.read_options(said))
        return local_llm.read_options(others)

    def merged_or_refused(self):
        """Calls the merge of the two parts; returns (its refusal or None, the lines the store gained, the records
        the final run gained)."""
        path, record = final_writers.store_path(self.view), final_writers.record_path(self.student, self.keys[BESIDE])
        size, records, refusal = os.path.getsize(path), len(store.read_lines(record)), None
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                final_writers.merge(self.of_the_judge(parts=",".join(self.parts)))
        except SystemExit as refused:
            refusal = str(refused)
        with open(path, "rb") as handle:
            handle.seek(size)
            return refusal, [json.loads(line) for line in handle.read().splitlines()], store.read_lines(record)[records:]

    def test_a_part_graded_with_other_options_is_not_merged_with_the_record_of_another_grading(self):
        # The reviewer's second check, Y1. The same part is graded twice, by the store's loading options and by
        # others. The record that unit J2's tool wrote of the grading with the store's options, put beside the
        # other grading's answers and that grading's own record of the writers, let the merge append the other
        # grading's answers under the store's identity and options; no digest was forged.
        self.graded_with_other_options()
        right = os.path.join(self.temporary.name, "the-store-s-options", os.path.basename(self.parts[0]))
        self.graded_by(self.options_file, 1, right)
        self.graded_by(self.options_file, 2, self.parts[1])
        shutil.copyfile(right + ".json", self.parts[0] + ".json")
        refusal, gained, recorded = self.merged_or_refused()
        others = sum(1 for line in gained if "loaded for 1 sequences" in line["answer"])
        self.assertEqual(others, 0, "%d answers of a grading with other loading options were appended to the store under its own options (the merge %s)" % (
            others, "was not refused" if refusal is None else "was refused: " + refusal))
        self.assertEqual((gained, recorded), ([], []))
        self.assertEqual(refusal, "refused: %s is not merged: the record beside it, %s.json, is not the one that its grading wrote" % (self.parts[0], self.parts[0]))

    def test_a_part_whose_grading_was_not_by_the_store_s_options_is_not_merged(self):
        # The three files of one grading, which was by other loading options than the store's.
        self.graded_with_other_options()
        self.graded_by(self.options_file, 2, self.parts[1])
        refusal, gained, recorded = self.merged_or_refused()
        self.assertEqual((gained, recorded), ([], []))
        self.assertEqual(refusal, "refused: %s is not merged: the model or the loading options of its grading are not the store's" % self.parts[0])

    def test_a_part_at_another_place_than_its_grading_s_is_not_merged(self):
        self.graded_in_two_parts()
        refusal = None
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                final_writers.merge(self.of_the_judge(parts=",".join(reversed(self.parts))))
        except SystemExit as refused:
            refusal = str(refused)
        self.assertEqual(refusal, "refused: %s is not merged: it is not part 1 of 2 of a grading of run final-reserved" % self.parts[1])


class Rehearsal(Laid):
    SETTING = ("a", "2026-12-01T00:00:00Z", "2026-12-04T00:00:00Z", True)

    def test_a_rehearsal_has_a_window_runs_and_a_result_of_its_own(self):
        setting = final_prepare.rehearsal_setting(*self.SETTING)
        self.assertEqual((setting.whole, setting.reserved, setting.result, final_prepare.kind_of(setting)), ("rehearsal", "rehearsal-reserved", "rehearsal.json", "the rehearsal a"))
        for arguments in (("", "2026-12-01T00:00:00Z", "2026-12-04T00:00:00Z", True), ("a", "2026-12-01T00:00:00Z", final_prepare.WINDOW_END, True),
                          ("a", "2026-12-04T00:00:00Z", "2026-12-04T00:00:00Z", True), ("a", "2026-12-01T00:00:00Z", "2026-12-04T00:00:00Z", None)):
            with self.assertRaises(ValueError):
                final_prepare.rehearsal_setting(*arguments)

    def test_a_rehearsal_is_refused_on_the_unit_s_and_the_benchmark_s_directories(self):
        setting = final_prepare.rehearsal_setting(*self.SETTING)
        for call in ((final_prepare.write_manifest, setting, self.student, self.judge_dirs, ARMS, RANKINGS), (student_rule.final_reading, setting, self.student),
                     (final_prepare.lay_out_queries, setting, self.data, self.student, self.scan, "camp-sub", "train"), (final_prepare.draw_slices, setting, self.data, self.student),
                     (final_prepare.write_slice, setting, self.data, self.student, "train", "S2", None, None)):
            self.assertIn("not a rehearsal's scratch copy", self.refused(*call))
        # A scratch copy of the unit's directory alone is not enough: the dataset's queries are the benchmark's.
        with open(os.path.join(self.student, final_prepare.REHEARSAL_MARK), "w") as handle:
            handle.write("a\n")
        self.assertIn("the benchmark's data directory", self.refused(final_prepare.lay_out_queries, setting, self.data, self.student, self.scan, "camp-sub", "train"))

    def test_the_final_test_is_refused_on_a_rehearsal_s_copies_and_with_a_rehearsal_s_manifest(self):
        self.manifest()
        self.rank_and_judge()
        setting = final_prepare.rehearsal_setting(*self.SETTING)
        mark = os.path.join(self.student, final_prepare.REHEARSAL_MARK)
        with open(mark, "w") as handle:
            handle.write("a\n")
        self.assertIn("rehearsal's scratch copy", self.refused(self.manifest))
        self.assertIn("rehearsal's scratch copy", self.refused(self.score))
        for function in (final_prepare.queries, final_prepare.draw, final_prepare.write):
            self.assertIn("rehearsal's scratch copy", self.refused(function, argparse.Namespace(data_dir=self.data, student_dir=self.student, scan_dir=self.scan, campaign_session="camp-sub",
                                                                                                 train="train", slice="S2", model_dir=self.judge_dir)))
        # In the scratch copy a manifest of the final test is not a rehearsal's, and no rehearsal's result is made of it.
        self.assertIn("the manifest is of the final test", self.refused(student_rule.final_reading, setting, self.student))
        self.assertFalse(os.path.exists(os.path.join(self.student, "final", "rehearsal.json")))
        # In the unit's directory a manifest of a rehearsal is not the final test's.
        os.remove(mark)
        path = os.path.join(self.student, "final", "manifest.json")
        stored = store.read_json(path)
        store.write_json(path, dict(stored, manifest=dict(stored["manifest"], of=final_prepare.kind_of(setting))))
        self.assertIn("the manifest is of the rehearsal a", self.refused(self.score))
        self.assertFalse(os.path.exists(self.result_path()))

    def test_a_scan_made_for_a_rehearsal_s_window_does_not_pass_the_final_test_s_gate(self):
        os.remove(os.path.join(self.student, "runs", "final", "queries", "record.json"))
        store.write_json(os.path.join(self.scan, "transcripts", "record.json"), dict(self.record, until=self.SETTING[2], began_at="2026-12-04T00:00:01Z", written_at="2026-12-04T00:00:02Z"))
        self.assertIn("the scan must be complete", self.refused(self.lay_out))


if __name__ == "__main__":
    unittest.main()

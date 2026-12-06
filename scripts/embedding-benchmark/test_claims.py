"""Tests of the exclusive claims of the final test (the reviewer's check of its code, finding 6): two invocations
could both start the scoring, two re-askings could read one remaining budget of requests, and two queues could run
one list of jobs. Each claim is a directory that is created, which fails if it exists."""

import argparse
import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock

import local_llm
import store
import student_regrade
import student_rule
import test_final_run

OTHER = test_final_run.OTHER


class Claim(unittest.TestCase):
    def test_a_claim_is_made_once_names_its_owner_and_is_never_taken_over(self):
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "a.claim")
            store.claim(path, "a made-up job")
            with self.assertRaises(SystemExit) as refused:
                store.claim(path, "another")
            self.assertIn("is claimed (a made-up job; process %d on host" % os.getpid(), str(refused.exception))
            self.assertIn("check that that process is gone", str(refused.exception))
            store.release(path)
            store.claim(path, "another")
            store.release(path)
            self.assertEqual(os.listdir(directory), [])


class Scoring(test_final_run.Laid):
    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()

    def test_a_second_scoring_started_while_the_first_measures_is_refused_before_it_reads(self):
        seen, measure_all = {"inner": None, "measured": 0}, student_rule.measure_all

        def and_a_second_starts(jobs):
            seen["measured"] += 1
            if seen["measured"] == 1:
                # The second invocation, while the first is at its measures.
                try:
                    self.score()
                    seen["inner"] = "scored"
                except SystemExit as refused:
                    seen["inner"] = str(refused)
            measure_all(jobs)

        with mock.patch.object(student_rule, "measure_all", and_a_second_starts):
            try:
                self.score()
            except SystemExit as refused:
                seen["outer"] = str(refused)
        self.assertEqual(seen["measured"], 1, "two invocations both reached the measures: %s" % json.dumps(seen))
        self.assertIn("final.claim is claimed (the scoring of the final test", seen["inner"])
        self.assertNotIn("outer", seen)
        self.assertTrue(os.path.exists(self.result_path()))
        self.assertFalse(os.path.exists(os.path.join(self.student, "final", "final.claim")))

    def test_a_claim_that_a_killed_scoring_left_is_a_refusal_that_names_it(self):
        claim = os.path.join(self.student, "final", "final.claim")
        os.mkdir(claim)
        message = self.refused(self.score)
        self.assertIn(claim, message)
        self.assertIn("remove the claim's directory", message)
        self.assertFalse(os.path.exists(self.result_path()))
        self.assertTrue(os.path.isdir(claim))


class Again(test_final_run.Laid):
    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()
        # One pooled pair of the judge of another family has a first answer without a grade.
        self.grades = os.path.join(self.views[OTHER], "judge", "grades.jsonl")
        lines = store.read_lines(self.grades)
        self.pair = (lines[0]["query_id"], lines[0]["piece_id"])
        store.write_lines(self.grades, [dict(lines[0], grade=None)] + lines[1:])
        self.arguments = argparse.Namespace(student_dir=self.student, run="final", slices="R,T,H", model_dir=self.judge_dirs[OTHER])

    def test_two_re_askings_side_by_side_do_not_both_take_a_pair_s_requests(self):
        test, seen = self, {"calls": 0, "inner": None}

        class NoGrade:
            """A judge that never gives a grade; at its first batch a second re-asking of the same store starts."""
            version = "stub"

            def __init__(self, model_dir, options):
                pass

            def answers(self, messages, sampling):
                seen["calls"] += 1
                if seen["calls"] == 1:
                    try:
                        with contextlib.redirect_stdout(io.StringIO()):
                            student_regrade.again(test.arguments)
                        seen["inner"] = "asked"
                    except SystemExit as refused:
                        seen["inner"] = str(refused)
                return ["no grade"] * len(messages)

        with mock.patch.object(local_llm, "LocalModel", NoGrade), contextlib.redirect_stdout(io.StringIO()):
            student_regrade.again(self.arguments)
        answers = [line for line in store.read_lines(self.grades) if (line["query_id"], line["piece_id"]) == self.pair]
        self.assertEqual(len(answers), 1 + student_regrade.FURTHER_REQUESTS, "the pair was asked again more often than the rule allows: %s" % seen["inner"])
        self.assertIn("writing.claim is claimed (asking again for run final", seen["inner"])
        self.assertFalse(os.path.exists(os.path.join(self.views[OTHER], "judge", "writing.claim")))


class Writers(test_final_run.Laid):
    """The final run's writers claim the store they append to (final_writers.py again; its merge makes the same
    claim around its append)."""

    def setUp(self):
        super().setUp()
        self.manifest()
        self.rank_and_judge()

    def test_the_final_run_s_re_asking_refuses_a_store_that_is_claimed_before_it_reads_it(self):
        import final_writers
        claim = os.path.join(self.views[OTHER], "judge", "writing.claim")
        store.claim(claim, "a made-up job")
        grades = os.path.join(self.views[OTHER], "judge", "grades.jsonl")
        with open(grades, "rb") as handle:
            before = handle.read()
        arguments = argparse.Namespace(student_dir=self.student, run="final", slices="R,T,H", model_dir=self.judge_dirs[OTHER])
        with mock.patch.object(final_writers, "whole_size", side_effect=AssertionError("the store was read")), self.assertRaises(SystemExit) as refused:
            final_writers.again(arguments)
        self.assertIn("writing.claim is claimed (a made-up job", str(refused.exception))
        with open(grades, "rb") as handle:
            self.assertEqual(handle.read(), before)
        self.assertTrue(os.path.isdir(claim))


class Queue(unittest.TestCase):
    """The queue of the launchers (student-env/gpu_queue.py), on a list whose one job never starts (it waits for a
    job that is not in the list): the queue runs, and holds its list, until it is stopped."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.list = os.path.join(self.temporary.name, "jobs.json")
        with open(self.list, "w") as handle:
            json.dump([{"name": "a-job-of-test-claims-that-never-starts-%d" % os.getpid(), "gpu": False, "venv": "plain", "argv": [], "after": ["a job that is not in the list"]}], handle)

    def queue(self, name, jobs):
        """Starts a queue on the list at `jobs`, with the status file `name`."""
        script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "student-env", "gpu_queue.py")
        started = subprocess.Popen([sys.executable, script, jobs, "1", os.path.join(self.temporary.name, name), "1"], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True,
                                   env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
        self.addCleanup(started.stderr.close)
        self.addCleanup(started.wait)
        self.addCleanup(started.kill)
        return started

    def ended(self, queue, seconds):
        """The queue's exit code, or None if it still runs after `seconds`."""
        try:
            return queue.wait(timeout=seconds)
        except subprocess.TimeoutExpired:
            return None

    def test_two_queues_started_on_one_list_do_not_both_run_it(self):
        first = self.queue("first", self.list)
        for _ in range(300):
            if os.path.exists(os.path.join(self.temporary.name, "first")):
                break
            time.sleep(0.1)
        self.assertTrue(os.path.exists(os.path.join(self.temporary.name, "first")), "the first queue did not start")
        second = self.queue("second", self.list)
        code = self.ended(second, 30)
        self.assertIsNotNone(code, "a second queue runs the list that the first is running")
        self.assertNotEqual(code, 0)
        self.assertIn("jobs.json.claim is claimed (gpu_queue.py, process %d on host" % first.pid, second.stderr.read())
        self.assertFalse(os.path.exists(os.path.join(self.temporary.name, "second")))
        self.assertIsNone(self.ended(first, 0.1))
        # A queue that is killed leaves its claim, and the claim is not taken over.
        first.terminate()
        first.wait()
        third = self.queue("third", self.list)
        self.assertNotEqual(self.ended(third, 30), 0)
        self.assertIn("then remove the claim's directory", third.stderr.read())
        # Removed by hand, the list is run again; a queue that ends ends its claim.
        os.remove(os.path.join(self.list + ".claim", "owner"))
        os.rmdir(self.list + ".claim")
        with open(self.list, "w") as handle:
            handle.write("[]")
        fourth = self.queue("fourth", self.list)
        self.assertEqual(self.ended(fourth, 30), 0)
        with open(os.path.join(self.temporary.name, "fourth")) as handle:
            self.assertIn("queue ended", handle.read())
        self.assertFalse(os.path.exists(self.list + ".claim"))

    def linked(self, name):
        """A symbolic link to the list, in a directory of its own."""
        os.mkdir(os.path.join(self.temporary.name, name))
        alias = os.path.join(self.temporary.name, name, "jobs.json")
        os.symlink(self.list, alias)
        return alias

    def test_a_claimed_list_given_through_a_link_is_not_run(self):
        # The reviewer's second check, Y2: with the list's own claim present, a queue that was given the list
        # through a symbolic link ran it and wrote its status: its claim was made beside the name it was given.
        with open(self.list, "w") as handle:
            handle.write("[]")
        os.mkdir(self.list + ".claim")
        beside = os.path.join(self.temporary.name, "alias.json")
        os.symlink(self.list, beside)
        for name, alias in (("a link beside the list", beside), ("a link in another directory", self.linked("elsewhere"))):
            queue = self.queue("the status of " + name, alias)
            self.assertNotEqual(self.ended(queue, 30), 0, "a queue ran a claimed list that it was given through a symbolic link (%s)" % name)
            self.assertIn("refused: %s.claim is claimed" % os.path.realpath(self.list), queue.stderr.read())
            self.assertFalse(os.path.exists(os.path.join(self.temporary.name, "the status of " + name)))
            self.assertFalse(os.path.lexists(alias + ".claim"))
        self.assertEqual(os.listdir(self.list + ".claim"), [])
        # Without the claim the list is run through a link too, and the claim it makes meanwhile is the list's own.
        os.rmdir(self.list + ".claim")
        queue = self.queue("unclaimed", beside)
        self.assertEqual(self.ended(queue, 30), 0)
        self.assertFalse(os.path.lexists(beside + ".claim") or os.path.exists(self.list + ".claim"))

    def test_a_second_queue_started_through_a_link_to_the_list_is_refused(self):
        first = self.queue("first", self.list)
        for _ in range(300):
            if os.path.exists(os.path.join(self.temporary.name, "first")):
                break
            time.sleep(0.1)
        self.assertTrue(os.path.exists(os.path.join(self.temporary.name, "first")), "the first queue did not start")
        second = self.queue("second", self.linked("elsewhere"))
        code = self.ended(second, 30)
        self.assertIsNotNone(code, "a second queue runs, through a symbolic link, the list that the first is running")
        self.assertNotEqual(code, 0)
        self.assertIn("%s.claim is claimed (gpu_queue.py, process %d on host" % (os.path.realpath(self.list), first.pid), second.stderr.read())
        self.assertFalse(os.path.exists(os.path.join(self.temporary.name, "second")))
        self.assertIsNone(self.ended(first, 0.1))
        first.terminate()
        first.wait()


if __name__ == "__main__":
    unittest.main()

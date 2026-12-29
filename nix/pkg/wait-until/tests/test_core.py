import unittest
from dataclasses import replace

from contract import classification, contracts
from wait_until.core import Classification, Config, Outcome, StatePatterns, watch
from wait_until.memory import ManualClock, Reply, ScriptedRunner
from wait_until.ports import OUTPUT_BYTES, ProbeError


def memory(reply):
    clock = ManualClock(0, None)
    return clock, ScriptedRunner(clock, [reply])


class DecisionTests(unittest.TestCase):
    def setUp(self):
        self.config = Config(StatePatterns.compile("done", "bad", None), 20, 5, 2, 10, None)

    def run_watch(self, replies, *, stop_at=None, **options):
        start = 100
        clock = ManualClock(start, None if stop_at is None else start + stop_at)
        runner = ScriptedRunner(clock, replies)
        *polls, verdict = watch(replace(self.config, **options), clock, runner, start)
        self.assertEqual(len(polls), verdict.observed_polls + verdict.blind_polls)
        self.assertEqual(verdict.last_poll, polls[-1] if polls else None)
        return verdict, clock.now() - start

    def test_contracts(self):
        contracts(self, memory)

    def test_classification(self):
        classification(self, memory)

    def test_first_poll_credits_command_start_not_classification(self):
        clock = ManualClock(8.25, None)
        runner = ScriptedRunner(clock, [Reply(0.5, 2, b"")])
        _, verdict = watch(replace(self.config, deadline=1, unavailable=1), clock, runner, 8)
        self.assertEqual((verdict.outcome, clock.now()), (Outcome.UNAVAILABLE, 9))

    def test_blind_streak_survives_reason_changes_but_not_observation(self):
        verdict, elapsed = self.run_watch([None, Reply(1, 0, b"ok"), Reply(1, 1, b"done"), None])
        self.assertEqual((verdict.outcome, elapsed), (Outcome.UNAVAILABLE, 10))
        self.assertEqual((verdict.blind_polls, verdict.observed_polls), (3, 1))
        self.assertEqual(verdict.last_observation, "ok")
        self.assertEqual(verdict.last_poll.blind_reason, "start_error")

    def test_recovery_can_finish_past_outage_limit(self):
        verdict, elapsed = self.run_watch([None, Reply(4, 0, b"ok"), Reply(0, 0, b"done")])
        self.assertEqual((verdict.outcome, elapsed), (Outcome.MET, 8))

    def test_overlapping_expiries_in_flight(self):
        for outage, expected in ((4, Outcome.UNAVAILABLE), (5, Outcome.UNAVAILABLE), (6, Outcome.DEADLINE)):
            with self.subTest(outage=outage):
                verdict, elapsed = self.run_watch([None, Reply(8, 0, b"done")], deadline=5, unavailable=outage)
                self.assertEqual((verdict.outcome, elapsed), (expected, 5))
                self.assertEqual(verdict.last_poll.blind_reason, "timeout")

    def test_outage_wait_ends_before_next_poll(self):
        verdict, elapsed = self.run_watch([None], interval=5)
        self.assertEqual((verdict.outcome, elapsed), (Outcome.UNAVAILABLE, 5))

    def test_unkillable_prevents_another_launch_even_before_outage_limit(self):
        verdict, elapsed = self.run_watch([ProbeError.UNKILLABLE, Reply(0, 0, b"done")])
        self.assertEqual((verdict.outcome, verdict.last_poll.blind_reason, elapsed), (Outcome.UNAVAILABLE, "unkillable", 0))

    def test_timeout_counts_from_launch_not_from_kill(self):
        verdict, elapsed = self.run_watch([Reply(9, 0, b"done")], probe_timeout=6)
        self.assertEqual((verdict.outcome, elapsed), (Outcome.UNAVAILABLE, 6))

    def test_stall_requires_repeated_observations_after_change_or_blindness(self):
        same = Reply(0, 0, b"waiting")
        verdict, elapsed = self.run_watch([same, Reply(0, 0, b"other"), same, None, same, same, same], stall=3)
        self.assertEqual((verdict.outcome, elapsed), (Outcome.STUCK, 12))
        self.assertEqual(verdict.last_poll.classification, Classification.NOT_YET)

    def test_no_stall_by_sleeping(self):
        verdict, elapsed = self.run_watch([Reply(0, 0, b"waiting")], deadline=4, stall=1, interval=6)
        self.assertEqual((verdict.outcome, elapsed), (Outcome.DEADLINE, 4))

    def test_signal_precedence_at_completion(self):
        for text, expected in ((b"done", Outcome.MET), (b"bad", Outcome.SIGNAL)):
            with self.subTest(text=text):
                verdict, elapsed = self.run_watch([Reply(2, 0, text)], stop_at=2)
                self.assertEqual((verdict.outcome, elapsed), (expected, 2))

    def test_stop_before_launch_during_probe_and_during_wait(self):
        for stop_at in (0, 1, 3):
            with self.subTest(stop_at=stop_at):
                verdict, elapsed = self.run_watch([Reply(2, 0, b"working")], stop_at=stop_at)
                self.assertEqual((verdict.outcome, elapsed), (Outcome.SIGNAL, stop_at))
                self.assertEqual(verdict.blind_polls, int(stop_at == 1))

    def test_empty_line_match_ignores_only_one_final_break(self):
        patterns = StatePatterns.compile("^$", None, None)
        for output, expected, observation in (
            (b"running\n", Outcome.DEADLINE, "running"),
            (b"running\r\n", Outcome.DEADLINE, "running"),
            (b"running\n\n", Outcome.MET, "running\n"),
            (b"\n", Outcome.MET, ""),
            (b"", Outcome.MET, ""),
        ):
            with self.subTest(output=output):
                verdict, _ = self.run_watch([Reply(0, 0, output)], patterns=patterns, deadline=1)
                self.assertEqual((verdict.outcome, verdict.last_observation), (expected, observation))

    def test_discarded_line_cannot_match_empty_string(self):
        output = b"x" * OUTPUT_BYTES + b"\n"
        for failure in (None, "^$"):
            with self.subTest(failure=failure):
                patterns = StatePatterns.compile("^$", failure, None)
                verdict, _ = self.run_watch([Reply(0, 0, output)], patterns=patterns, deadline=1, unavailable=1)
                self.assertEqual((verdict.outcome, verdict.last_poll.blind_reason), (Outcome.UNAVAILABLE, "truncated_line"))

    def test_truncation_keeps_empty_line_without_inventing_empty_output(self):
        output = b"y" * OUTPUT_BYTES + b"\n\n"
        for success, failure, expected, observation in (
            (r"\A\Z", None, Outcome.UNAVAILABLE, None),
            ("never", r"\A\Z", Outcome.UNAVAILABLE, None),
            ("^$", None, Outcome.MET, ""),
        ):
            with self.subTest(success=success, failure=failure):
                patterns = StatePatterns.compile(success, failure, None)
                verdict, _ = self.run_watch([Reply(0, 0, output)], patterns=patterns, deadline=1, unavailable=1)
                self.assertEqual((verdict.outcome, verdict.last_observation), (expected, observation))

    def test_truncation_does_not_invent_line_start(self):
        suffix = b"bad" + b"!" * (OUTPUT_BYTES - 7) + b"done"
        patterns = StatePatterns.compile("done$", "^bad", None)
        verdict, _ = self.run_watch([Reply(0, 0, b"not" + suffix)], patterns=patterns)
        self.assertEqual(verdict.outcome, Outcome.MET)
        self.assertEqual(verdict.last_observation, suffix.decode())

    def test_only_line_lost_to_truncation_is_not_reported_as_empty_output(self):
        output = b"x" * OUTPUT_BYTES + b"done\n"
        verdict, _ = self.run_watch([Reply(0, 0, output)], deadline=1, unavailable=1)
        self.assertEqual((verdict.outcome, verdict.last_poll.blind_reason), (Outcome.UNAVAILABLE, "truncated_line"))

    def test_cut_first_line_removed_and_malformed_utf8_replaced(self):
        output = b"xxbad" + b"!" * (OUTPUT_BYTES - 10) + b"\n\xffdone\n"
        verdict, _ = self.run_watch([Reply(0, 0, output)])
        self.assertEqual((verdict.outcome, verdict.last_observation), (Outcome.MET, "\ufffddone"))

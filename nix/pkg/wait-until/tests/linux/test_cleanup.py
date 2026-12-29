import os
import subprocess
import unittest

from wait_until.core import Config, Outcome, watch
from wait_until.system import ProcessRunner, SystemClock


class Leader:
    pid = object()

    def __init__(self, status):
        self.returncode = status
        reader, writer = os.pipe()
        os.close(writer)
        self.stdout = os.fdopen(reader, "rb")

    def poll(self):
        return self.returncode

    def wait(self, timeout=None):
        if self.returncode is not None:
            return self.returncode
        if timeout is None:
            raise AssertionError("unbounded reap")
        raise subprocess.TimeoutExpired("probe", timeout)


def denied(pid, sig):
    raise PermissionError("group signal denied")


class CleanupTests(unittest.TestCase):
    def run_watch(self, status, kill):
        clock = SystemClock()
        starts = iter([Leader(status)])
        runner = ProcessRunner(clock, lambda: next(starts), kill)
        config = Config(None, 30, 20, 1, 1, None)
        poll, verdict = watch(config, clock, runner, clock.now())
        return verdict.outcome, poll.blind_reason

    def test_denied_group_signal_keeps_completed_result(self):
        self.assertEqual(self.run_watch(0, denied), (Outcome.MET, None))

    def test_unreaped_leader_forces_immediate_unavailable_even_if_kill_succeeded(self):
        for kill in (denied, lambda pid, sig: None):
            with self.subTest(kill=kill):
                self.assertEqual(self.run_watch(None, kill), (Outcome.UNAVAILABLE, "unkillable"))

import json
import os
import select
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import datetime, timedelta
from pathlib import Path

from contract import classification, contracts
from wait_until.system import ProcessRunner, SystemClock


COMMAND = "wait-until"
REHEARSE = ["--deadline-seconds", "1", "--unavailable-seconds", "1"]
EXIT = ["--exit-code"]
STATE = ["--success-regex", "^done$", "--failure-regex", "^bad$"]
TEST_TIMEOUT = 8
SECRET = "not-for-the-log"


def python(source, *args):
    return [sys.executable, "-c", source, *args]


def real(reply):
    clock = SystemClock()
    if reply is None:
        argv = ["/no/such/probe"]
    else:
        argv = python(
            "import sys, time; time.sleep(float(sys.argv[1])); sys.stdout.buffer.write(sys.argv[2].encode()); "
            "sys.exit(int(sys.argv[3]))", str(reply.duration), reply.stdout.decode(), str(reply.exit_code),
        )
    return clock, ProcessRunner.command(clock, argv)


class RealContractTests(unittest.TestCase):
    def test_contracts(self):
        contracts(self, real)

    def test_classification(self):
        classification(self, real)


# A bounded child keeps stdout open and writes independently of its leader.
FAMILY = '''
import os, sys, time
from pathlib import Path
path = Path(sys.argv[1])
end = time.monotonic() + 6
if os.fork() == 0:
    with path.open('ab', buffering=0) as f:
        while time.monotonic() < end:
            f.write(b'.')
            time.sleep(0.01)
    os._exit(0)
while (not path.exists() or not path.stat().st_size) and time.monotonic() < end:
    time.sleep(0.01)
if sys.argv[2] == 'hang':
    time.sleep(6)
print('done')
'''


class InstalledTests(unittest.TestCase):
    def record(self, code, stdout, stderr, expected):
        self.assertNotIn(SECRET, stdout + stderr)
        self.assertEqual(len(stdout.splitlines()), 1, (stdout, stderr))
        record = json.loads(stdout)
        self.assertEqual((code, record["exit_code"], record["outcome"]), (expected[0], *expected), record)
        self.assertEqual(datetime.fromisoformat(record["at"]).utcoffset(), timedelta(0))
        self.assertGreaterEqual(record["elapsed_seconds"], 0)
        self.assertEqual(len(stderr.splitlines()), record["observed_polls"] + record["blind_polls"])
        print(f"{self.id()}: {code} {record['outcome']} {record['last_poll']} {record['blind_reason']}", flush=True)
        return record

    def run_command(self, options, probe, expected):
        result = subprocess.run([COMMAND, *options, "--", *probe], capture_output=True, text=True, timeout=TEST_TIMEOUT)
        return self.record(result.returncode, result.stdout, result.stderr, expected)

    def test_session_null_stdin_and_literal_args(self):
        probe = python('''
import os, sys
assert os.getsid(0) == os.getpid() == os.getpgrp()
assert os.path.samefile(0, os.devnull)
assert sys.argv[1:] == ["--help", "a b", "*", "--", ""]
''', "--help", "a b", "*", "--", "")
        record = self.run_command(REHEARSE + EXIT, probe, (0, "met"))
        self.assertEqual(record["last_observation"], 0)

    def test_flood_keeps_tail_and_discarded_text_does_not_decide(self):
        probe = python('''
import sys
print(sys.argv[1], file=sys.stderr)
print("bad")
print("x" * 2_000_000)
print("y" * 1_000)
print("done")
''', SECRET)
        record = self.run_command(REHEARSE + STATE, probe, (0, "met"))
        self.assertEqual(record["last_observation"], "y" * 507 + "\ndone")

    def test_record_fits_one_atomic_pipe_write(self):
        for char in ("\x01", "\U0001f331"):
            with self.subTest(char=char):
                probe = python('import sys; sys.stdout.buffer.write(chr(int(sys.argv[1])).encode() * 512)', str(ord(char)))
                result = subprocess.run([COMMAND, *REHEARSE, "--success-regex", ".", "--", *probe],
                                        capture_output=True, timeout=TEST_TIMEOUT)
                self.assertEqual(result.returncode, 0)
                self.assertLessEqual(len(result.stdout), select.PIPE_BUF)
                self.assertTrue(result.stdout.endswith(b"\n"))
                self.assertEqual(json.loads(result.stdout)["last_observation"], char * 512)

    def test_progress_shows_sanitised_observation_suffix(self):
        output = "discarded" + "x" * 73 + "\t\n\x1b\u2028end"
        probe = python('import sys; sys.stdout.buffer.write(sys.argv[1].encode())', output)
        result = subprocess.run([COMMAND, *REHEARSE, "--success-regex", "end$", "--", *probe],
                                capture_output=True, timeout=TEST_TIMEOUT)
        self.assertEqual(result.returncode, 0)
        progress, = result.stderr.decode().splitlines()
        self.assertTrue(progress.endswith(" " + "x" * 73 + "    end"), progress)
        self.assertEqual(json.loads(result.stdout)["last_observation"], output)

    def test_failure_over_success(self):
        self.run_command(REHEARSE + STATE, python('print("done\\nbad")'), (10, "failed"))

    def test_stall_requires_two_polls(self):
        options = ["--deadline-seconds", "5", "--unavailable-seconds", "1", "--interval-seconds", "1",
                   "--stall-seconds", "1", *STATE]
        record = self.run_command(options, python('print("working")'), (20, "stuck"))
        self.assertEqual(record["observed_polls"], 2)
        self.assertGreaterEqual(record["elapsed_seconds"], 1)

    def test_deadline_interrupts_wait(self):
        record = self.run_command(REHEARSE + EXIT, python('raise SystemExit(1)'), (30, "deadline"))
        self.assertEqual((record["last_poll"], record["observed_polls"]), ("not_yet", 1))
        self.assertGreaterEqual(record["elapsed_seconds"], 1)
        self.assertLess(record["elapsed_seconds"], 2)

    def wait_for_heartbeat(self, path):
        end = time.monotonic() + 2
        while time.monotonic() < end:
            if path.exists() and path.stat().st_size:
                return
            time.sleep(0.01)
        self.fail("probe did not start writing")

    def test_success_first_seen_after_deadline_is_blind(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ready"
            probe = python('import pathlib, sys, time; pathlib.Path(sys.argv[1]).write_text("ready"); time.sleep(1.2)', str(path))
            cmd = [COMMAND, *REHEARSE, *EXIT, "--", *probe]
            with subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as process:
                self.wait_for_heartbeat(path)
                process.send_signal(signal.SIGSTOP)
                try:
                    time.sleep(1.5)  # Resume after the deadline and the probe's successful exit.
                finally:
                    process.send_signal(signal.SIGCONT)
                stdout, stderr = process.communicate(timeout=TEST_TIMEOUT)
            record = self.record(process.returncode, stdout, stderr, (40, "unavailable"))
            self.assertEqual(record["blind_reason"], "timeout")

    def test_ignored_sigchld_does_not_fabricate_success(self):
        cmd = python('import os, signal, sys; signal.signal(signal.SIGCHLD, signal.SIG_IGN); '
                     'os.execvp(sys.argv[1], sys.argv[1:])', COMMAND, *REHEARSE, *EXIT, "--",
                     *python('raise SystemExit(1)'))
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=TEST_TIMEOUT)
        record = self.record(result.returncode, result.stdout, result.stderr, (30, "deadline"))
        self.assertEqual(record["last_observation"], 1)

    def test_start_error_is_blind_without_leaking_argv(self):
        record = self.run_command(REHEARSE + EXIT, ["/missing/" + SECRET], (40, "unavailable"))
        self.assertEqual((record["blind_polls"], record["blind_reason"]), (1, "start_error"))

    def test_deadline_caps_endless_output(self):
        probe = python('import os\nwhile True: os.write(1, b"done\\n" * 8192)')
        record = self.run_command(REHEARSE + STATE, probe, (40, "unavailable"))
        self.assertEqual(record["blind_reason"], "timeout")
        self.assertGreaterEqual(record["elapsed_seconds"], 1)
        self.assertLess(record["elapsed_seconds"], 2)

    def test_help_and_usage_do_not_launch(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "unexpected"
            probe = python('import sys; open(sys.argv[1], "w").close()', str(path))
            for opts, expected in (
                (["--help"], 0), (REHEARSE, 2), (REHEARSE + EXIT + STATE, 2),
                (REHEARSE + EXIT + ["--state-regex", "abc"], 2), (REHEARSE + EXIT + ["--stall-seconds", "1"], 2),
                (REHEARSE + ["--success-regex", "["], 2), (EXIT, 2),
                (REHEARSE + EXIT + ["--interval-seconds", "1.5"], 2),
                (REHEARSE + EXIT + ["--probe-timeout-seconds", "0"], 2),
            ):
                with self.subTest(opts=opts):
                    result = subprocess.run([COMMAND, *opts, "--", *probe], capture_output=True, timeout=TEST_TIMEOUT)
                    self.assertEqual(result.returncode, expected)
                    self.assertFalse(path.exists())
                    if expected:
                        self.assertFalse(result.stdout)

    def test_missing_separator_does_not_log_command(self):
        result = subprocess.run([COMMAND, *REHEARSE, *EXIT, "echo", SECRET], capture_output=True,
                                text=True, timeout=TEST_TIMEOUT)
        self.assertEqual(result.returncode, 2)
        self.assertNotIn(SECRET, result.stderr + result.stdout)

    def test_full_progress_and_record_pipe_does_not_block_exit(self):
        reader, writer = os.pipe()
        with os.fdopen(reader, "rb"), os.fdopen(writer, "wb"):
            os.set_blocking(writer, False)
            with self.assertRaises(BlockingIOError):
                while True:
                    os.write(writer, b"." * 4096)
            os.set_blocking(writer, True)
            result = subprocess.run([COMMAND, *REHEARSE, *EXIT, "--", *python('raise SystemExit(1)')],
                                    stdout=writer, stderr=writer, timeout=TEST_TIMEOUT)
            self.assertEqual(result.returncode, 30)
            self.assertTrue(os.get_blocking(writer))

    def test_failed_writes_do_not_replace_verdict(self):
        reader, writer = os.pipe()
        os.close(reader)
        with os.fdopen(writer, "wb") as broken:
            for args, code in (([*REHEARSE, *STATE, "--", *python('print("bad")')], 10),
                               (["--help"], 0), (["--bogus"], 2)):
                with self.subTest(args=args):
                    result = subprocess.run([COMMAND, *args], stdout=broken, stderr=broken, timeout=TEST_TIMEOUT)
                    self.assertEqual(result.returncode, code)

    def family(self, mode, signum, expected):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "heartbeat"
            options = ["--deadline-seconds", "4", "--unavailable-seconds", "1", "--probe-timeout-seconds", "1"]
            cmd = [COMMAND, *options, *STATE, "--", *python(FAMILY, str(path), mode)]
            with subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as process:
                try:
                    if signum is not None:
                        self.wait_for_heartbeat(path)
                        process.send_signal(signum)
                    stdout, stderr = process.communicate(timeout=TEST_TIMEOUT)
                finally:
                    if process.poll() is None:
                        process.kill()
            record = self.record(process.returncode, stdout, stderr, expected)
            before = path.stat().st_size
            self.assertGreater(before, 0)
            time.sleep(0.15)
            self.assertEqual(path.stat().st_size, before)
            return record

    def test_signals_stop_the_family(self):
        for sig in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
            with self.subTest(sig=sig):
                self.family("hang", sig, (1, "signal"))

    def test_normal_exit_does_not_wait_for_pipe_holder(self):
        record = self.family("exit", None, (0, "met"))
        self.assertLess(record["elapsed_seconds"], 2)

    def test_probe_timeout_stops_the_family(self):
        record = self.family("hang", None, (40, "unavailable"))
        self.assertEqual(record["blind_reason"], "timeout")
        self.assertGreaterEqual(record["elapsed_seconds"], 1)
        self.assertLess(record["elapsed_seconds"], 2)

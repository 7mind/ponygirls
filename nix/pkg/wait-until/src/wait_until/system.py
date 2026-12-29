import array
import fcntl
import os
import selectors
import signal
import subprocess
import termios
import time
from collections.abc import Callable

from wait_until.ports import OUTPUT_BYTES, Clock, ProbeError, Sample


MAX_WAIT_SECONDS = 0.1
REAP_TIMEOUT_SECONDS = 3


class SystemClock:
    def __init__(self) -> None:
        self._stop = False

    def stop(self, signum: int, frame: object) -> None:
        self._stop = True

    def stopped(self) -> bool:
        return self._stop

    def now(self) -> float:
        return time.monotonic()

    def wait_until(self, instant: float) -> None:
        while not self._stop and (remaining := instant - self.now()) > 0:
            time.sleep(min(remaining, MAX_WAIT_SECONDS))


class ProcessRunner:
    def __init__(self, clock: Clock, start: Callable[[], subprocess.Popen[bytes]],
                 kill_group: Callable[[int, int], None]) -> None:
        self._clock = clock
        self._start = start
        self._kill_group = kill_group

    @classmethod
    def command(cls, clock: Clock, argv: list[str]) -> "ProcessRunner":
        def start() -> subprocess.Popen[bytes]:
            return subprocess.Popen(
                argv, start_new_session=True, stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, bufsize=0,
            )
        return cls(clock, start, os.killpg)

    def _collect(self, process: subprocess.Popen[bytes], fd: int, read: Callable[[int], int],
                 until: float) -> ProbeError | None:
        os.set_blocking(fd, False)
        with selectors.DefaultSelector() as selector:
            selector.register(fd, selectors.EVENT_READ)
            while process.poll() is None:
                remaining = until - self._clock.now()
                if remaining <= 0:
                    return ProbeError.TIMEOUT
                if self._clock.stopped():
                    return ProbeError.INTERRUPTED
                if selector.select(min(remaining, MAX_WAIT_SECONDS)) and not read(OUTPUT_BYTES):
                    selector.unregister(fd)
            return ProbeError.TIMEOUT if self._clock.now() >= until else None

    def run(self, until: float) -> Sample | ProbeError:
        try:
            process = self._start()
        except OSError:
            return ProbeError.START

        tail = bytearray()
        size = 0
        # Popen.__exit__ would wait again without the reap timeout.
        assert process.stdout is not None
        with process.stdout:
            fd = process.stdout.fileno()

            def read(limit: int) -> int:
                nonlocal size
                chunk = os.read(fd, min(limit, OUTPUT_BYTES))
                size += len(chunk)
                tail.extend(chunk)
                del tail[:-OUTPUT_BYTES]
                return len(chunk)

            try:
                error = self._collect(process, fd, read, until)
            finally:
                # After poll() reaps the leader, members pin its group ID; an empty group gives ESRCH.
                try:
                    self._kill_group(process.pid, signal.SIGKILL)
                except OSError:
                    pass  # The leader may already be gone; the bounded wait decides.
                try:
                    process.wait(timeout=REAP_TIMEOUT_SECONDS)
                except subprocess.TimeoutExpired:
                    error = ProbeError.UNKILLABLE
            if error is not None:
                return error

            # Drain only bytes already queued: even a writer that escaped the group cannot hold us here.
            queued = array.array("i", [0])
            fcntl.ioctl(fd, termios.FIONREAD, queued)
            remaining_bytes = queued[0]
            while remaining_bytes and (count := read(remaining_bytes)):
                remaining_bytes -= count
        return Sample(process.returncode, bytes(tail), size > OUTPUT_BYTES)

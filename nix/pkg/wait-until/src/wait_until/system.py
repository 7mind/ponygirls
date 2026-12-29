import array
import fcntl
import os
import selectors
import signal
import subprocess
import termios
import time

from wait_until.ports import OUTPUT_BYTES, Clock, ProbeError, Sample


MAX_WAIT_SECONDS = 0.1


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


def _kill_group(pid: int) -> None:
    # Even after poll() reaps the leader with waitpid, members pin its group ID; an empty group gives ESRCH.
    try:
        os.killpg(pid, signal.SIGKILL)
    except ProcessLookupError:
        pass


class ProcessRunner:
    def __init__(self, clock: Clock, argv: list[str]) -> None:
        self._clock = clock
        self._argv = argv

    def run(self, until: float) -> Sample | ProbeError:
        try:
            process = subprocess.Popen(
                self._argv, start_new_session=True, stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, bufsize=0,
            )
        except OSError:
            return ProbeError.START

        tail = bytearray()
        size = 0
        with process:
            assert process.stdout is not None
            fd = process.stdout.fileno()

            def read(limit: int) -> int:
                nonlocal size
                chunk = os.read(fd, min(limit, OUTPUT_BYTES))
                size += len(chunk)
                tail.extend(chunk)
                del tail[:-OUTPUT_BYTES]
                return len(chunk)

            try:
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
                    if self._clock.now() >= until:
                        return ProbeError.TIMEOUT
            finally:
                _kill_group(process.pid)
                process.wait()

            # Drain only bytes already queued: even a writer that escaped the group cannot hold us here.
            queued = array.array("i", [0])
            fcntl.ioctl(fd, termios.FIONREAD, queued)
            remaining_bytes = queued[0]
            while remaining_bytes and (count := read(remaining_bytes)):
                remaining_bytes -= count
        return Sample(process.returncode, bytes(tail), size > OUTPUT_BYTES)

from collections.abc import Iterable
from dataclasses import dataclass

from wait_until.ports import OUTPUT_BYTES, Clock, ProbeError, Sample


class ManualClock:
    def __init__(self, start: float, stop_at: float | None) -> None:
        self._now = start
        self._stop = stop_at

    def now(self) -> float:
        return self._now

    def stopped(self) -> bool:
        return self._stop is not None and self._now >= self._stop

    def wait_until(self, instant: float) -> None:
        if self._stop is not None:
            instant = min(instant, self._stop)
        self._now = max(self._now, instant)


@dataclass(frozen=True)
class Reply:
    duration: float
    exit_code: int
    stdout: bytes


class ScriptedRunner:
    def __init__(self, clock: Clock, replies: Iterable[Reply | ProbeError | None]) -> None:
        self._clock = clock
        self._replies = iter(replies)

    def run(self, until: float) -> Sample | ProbeError:
        reply = next(self._replies)
        if isinstance(reply, ProbeError):
            return reply
        if reply is None:
            return ProbeError.START
        finish = self._clock.now() + reply.duration
        self._clock.wait_until(min(finish, until))
        if self._clock.now() >= until:
            return ProbeError.TIMEOUT
        if self._clock.now() < finish:
            return ProbeError.INTERRUPTED
        return Sample(reply.exit_code, reply.stdout[-OUTPUT_BYTES:], len(reply.stdout) > OUTPUT_BYTES)

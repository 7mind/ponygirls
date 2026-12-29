from dataclasses import dataclass
from enum import StrEnum
from typing import Protocol


class Clock(Protocol):
    def now(self) -> float: ...
    def stopped(self) -> bool: ...
    def wait_until(self, instant: float) -> None:
        """Return at this monotonic instant or on interruption."""
        ...


OUTPUT_BYTES = 64 * 1024


@dataclass(frozen=True)
class Sample:
    exit_code: int
    tail: bytes
    truncated: bool


class ProbeError(StrEnum):
    START = "start_error"
    TIMEOUT = "timeout"
    INTERRUPTED = "interrupted"
    UNKILLABLE = "unkillable"


class Runner(Protocol):
    def run(self, until: float) -> Sample | ProbeError:
        """Finish one probe by this monotonic instant, retaining at most OUTPUT_BYTES of stdout."""
        ...

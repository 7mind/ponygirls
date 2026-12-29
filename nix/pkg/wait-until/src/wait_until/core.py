import re
from collections.abc import Iterator
from dataclasses import dataclass
from enum import IntEnum, StrEnum

from wait_until.ports import Clock, ProbeError, Runner, Sample


@dataclass(frozen=True)
class StatePatterns:
    success: re.Pattern[str]
    failure: re.Pattern[str] | None
    state: re.Pattern[str] | None

    @classmethod
    def compile(cls, success: str, failure: str | None, state: str | None) -> "StatePatterns":
        return cls(
            re.compile(success, re.MULTILINE),
            re.compile(failure, re.MULTILINE) if failure is not None else None,
            re.compile(state, re.MULTILINE) if state is not None else None,
        )


@dataclass(frozen=True)
class Config:
    patterns: StatePatterns | None  # None selects exit-code mode.
    deadline: int
    unavailable: int
    interval: int
    probe_timeout: int
    stall: int | None


class Classification(StrEnum):
    MET = "met"
    FAILED = "failed"
    NOT_YET = "not_yet"
    BLIND = "blind"


class Outcome(IntEnum):
    MET = 0
    SIGNAL = 1
    FAILED = 10
    STUCK = 20
    DEADLINE = 30
    UNAVAILABLE = 40


@dataclass(frozen=True)
class Poll:
    classification: Classification
    observation: str | int | None
    blind_reason: str | None


@dataclass(frozen=True)
class Verdict:
    outcome: Outcome
    observed_polls: int
    blind_polls: int
    last_observation: str | int | None
    last_poll: Poll | None


def classify(patterns: StatePatterns | None, result: Sample | ProbeError) -> Poll:
    if isinstance(result, ProbeError):
        return Poll(Classification.BLIND, None, result.value)
    code = result.exit_code
    if patterns is None and code in (0, 1):
        return Poll(Classification.MET if code == 0 else Classification.NOT_YET, code, None)
    if code != 0:
        return Poll(Classification.BLIND, None, f"exit:{code}")
    assert patterns is not None

    text = result.tail.decode("utf-8", errors="replace")
    start = 0
    if result.truncated:
        # A cut never creates a start of text (\A); only a real newline permits ^.
        start = 1
        boundary = text.find("\n")
        if boundary >= 0:
            text = text[boundary:]
            if len(text) == start:
                return Poll(Classification.BLIND, None, "truncated_line")
        else:
            text = " " + text
    if text.endswith("\n"):
        text = text[:-1].removesuffix("\r")
    observation = text[start:]
    if patterns.failure is not None and patterns.failure.search(text, start):
        return Poll(Classification.FAILED, observation, None)
    if patterns.success.search(text, start):
        return Poll(Classification.MET, observation, None)
    if not observation.strip():
        return Poll(Classification.BLIND, None, "empty")
    if patterns.state is not None and not patterns.state.search(text, start):
        return Poll(Classification.BLIND, None, "unrecognised")
    return Poll(Classification.NOT_YET, observation, None)


def watch(config: Config, clock: Clock, runner: Runner, started: float) -> Iterator[Poll | Verdict]:
    deadline = started + config.deadline
    outage: float | None = None
    unchanged_since: float | None = None
    observation = None
    last = None
    observed = blind = 0
    finished = next_poll = started
    while True:
        now = clock.now()
        if last is not None and last.classification == Classification.MET:
            outcome = Outcome.MET
            break
        if clock.stopped():
            outcome = Outcome.SIGNAL
            break
        if last is not None and last.classification == Classification.FAILED:
            outcome = Outcome.FAILED
            break
        if config.stall is not None and unchanged_since is not None and finished - unchanged_since >= config.stall:
            outcome = Outcome.STUCK
            break
        limit = deadline if outage is None else min(deadline, outage)
        if now >= limit:
            outcome = Outcome.UNAVAILABLE if limit == outage else Outcome.DEADLINE
            break
        if now < next_poll:
            clock.wait_until(min(limit, next_poll))
            continue

        launched = started if last is None else now
        result = runner.run(min(deadline, now + config.probe_timeout))
        last = classify(config.patterns, result)
        finished = clock.now()
        next_poll = finished + config.interval
        if last.classification == Classification.BLIND:
            blind += 1
            unchanged_since = None
            if outage is None:
                outage = launched + config.unavailable
        else:
            observed += 1
            outage = None
            if unchanged_since is None or observation != last.observation:
                unchanged_since = finished
            observation = last.observation
        yield last
        if result is ProbeError.UNKILLABLE:
            outcome = Outcome.UNAVAILABLE
            break
    yield Verdict(outcome, observed, blind, observation, last)

import unittest
from collections.abc import Callable

from wait_until.core import Classification, Config, Outcome, StatePatterns, watch
from wait_until.memory import Reply
from wait_until.ports import OUTPUT_BYTES, Clock, ProbeError, Runner, Sample


Factory = Callable[[Reply | None], tuple[Clock, Runner]]


def contracts(case: unittest.TestCase, make: Factory) -> None:
    clock, runner = make(Reply(0, 7, b"dropped" + b"b" * OUTPUT_BYTES))
    start = clock.now()
    case.assertEqual(runner.run(start + 5), Sample(7, b"b" * OUTPUT_BYTES, True))
    until = clock.now() + 0.02
    clock.wait_until(until)
    case.assertGreaterEqual(clock.now(), until)
    case.assertFalse(clock.stopped())

    clock, runner = make(Reply(10, 0, b"late"))
    until = clock.now() + 0.1
    case.assertEqual(runner.run(until), ProbeError.TIMEOUT)
    case.assertGreaterEqual(clock.now(), until)

    clock, runner = make(None)
    case.assertEqual(runner.run(clock.now() + 5), ProbeError.START)


def classification(case: unittest.TestCase, make: Factory) -> None:
    state = StatePatterns.compile("^done$", "^bad$", "^working$")
    for patterns, code, output, expected, reason in (
        (None, 0, b"bad", Classification.MET, None),
        (None, 1, b"done", Classification.NOT_YET, None),
        (None, 2, b"done", Classification.BLIND, "exit:2"),
        (state, 0, b"bad\ndone", Classification.FAILED, None),
        (state, 0, b"anything\ndone\n", Classification.MET, None),
        (state, 1, b"bad", Classification.BLIND, "exit:1"),
        (state, 0, b" \n", Classification.BLIND, "empty"),
        (state, 0, b"undone", Classification.BLIND, "unrecognised"),
        (state, 0, b"working", Classification.NOT_YET, None),
        (StatePatterns.compile("^$", None, None), 0, b"", Classification.MET, None),
    ):
        with case.subTest(patterns=patterns, code=code, output=output):
            clock, runner = make(Reply(0, code, output))
            events = watch(Config(patterns, 5, 5, 2, 4, None), clock, runner, clock.now())
            poll = next(events)
            case.assertEqual((poll.classification, poll.blind_reason), (expected, reason))
            if expected in (Classification.MET, Classification.FAILED):
                verdict = next(events)
                case.assertEqual(verdict.outcome, Outcome.MET if expected == Classification.MET else Outcome.FAILED)
                case.assertEqual((verdict.observed_polls, verdict.blind_polls), (1, 0))

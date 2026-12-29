import argparse
import json
import os
import re
import select
import signal
import sys
from datetime import datetime, timezone

from wait_until.core import Config, Poll, StatePatterns, Verdict, watch
from wait_until.ports import OUTPUT_BYTES
from wait_until.system import ProcessRunner, SystemClock


INTERVAL_SECONDS = 30
PROBE_TIMEOUT_SECONDS = 10
OBSERVATION_CHARS = 512
PROGRESS_CHARS = 80


def _seconds(text: str) -> int:
    if not text.isascii() or not text.isdecimal() or not 0 < int(text) <= sys.maxsize:
        raise argparse.ArgumentTypeError("expected positive whole seconds")
    return int(text)


class _Parser(argparse.ArgumentParser):
    def _print_message(self, message, file=None):
        if message:
            _write(1 if file is sys.stdout else 2, message.rstrip("\n"))


def parse(argv: list[str]) -> tuple[Config, list[str]]:
    parser = _Parser(
        prog="wait-until", allow_abbrev=False, usage="%(prog)s [options] -- PROBE [ARG ...]",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        description="Run one probe at a time until a condition holds. Supply positive whole seconds.",
        epilog=f"""State mode: exit 0 permits matching; other exits are blind. Use trusted Python
regexes (case-sensitive multiline search; ^ starts a line). Match the final
{OUTPUT_BYTES} stdout bytes, UTF-8 with replacement. Drop a cut first line through
its newline; without a newline the suffix is searchable but not a line start.
Matching and reporting omit one final LF or CRLF, so ^$ finds empty output or an empty line.
Failure wins over success, then blank or unrecognised answers are blind.
Start errors and timeouts are blind in both modes. Stderr is discarded.

The deadline stops even a running probe (blind). An outage starts at the first
blind poll's launch, resets on observation and interrupts the wait, not a
running probe: allow up to the probe timeout for recovery. Equal expiry gives 40.
Probes run directly in a new session with null stdin. At every poll end the
probe group is killed. Processes that leave the group are outside this guarantee.
If the leader cannot be reaped, exit 40 immediately without another probe.
SIGKILL of wait-until prevents it from stopping a running probe.

Progress includes observed values on stderr; stdout gets one final JSON record (no record on usage
or help). Full or broken pipes can lose output without changing the exit code.
Probe observations may appear in the record; keep secrets out of stdout.
Exits: 0 met, 1 signal (INT/TERM/HUP), 2 usage, 10 failed, 20 stuck,
30 deadline, 40 unavailable. Blindness is not failure.""",
    )
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--exit-code", action="store_true", help="0 met, 1 not yet, otherwise blind")
    mode.add_argument("--success-regex", help="state mode: met on match")
    parser.add_argument("--failure-regex", help="state mode: failed on match")
    parser.add_argument("--state-regex", help="state mode: require a match for a nonterminal state")
    parser.add_argument("--stall-seconds", type=_seconds, help="state mode: identical observations spanning this long; change or blindness resets")
    parser.add_argument("--deadline-seconds", type=_seconds, required=True, help="limit from command start")
    parser.add_argument("--unavailable-seconds", type=_seconds, required=True, help="continuous outage limit")
    parser.add_argument("--interval-seconds", type=_seconds, default=INTERVAL_SECONDS,
                        help="wait after each poll (default %(default)s)")
    parser.add_argument("--probe-timeout-seconds", type=_seconds, default=PROBE_TIMEOUT_SECONDS,
                        help="limit per probe (default %(default)s)")
    split = argv.index("--") if "--" in argv else len(argv)
    args, stray = parser.parse_known_args(argv[:split])
    if stray:
        parser.error("unexpected argument; put -- before the probe")
    probe = argv[split + 1:]
    if not probe or not probe[0]:
        parser.error("expected -- PROBE [ARG ...]")
    patterns = None
    if args.exit_code:
        if any(value is not None for value in (args.failure_regex, args.state_regex, args.stall_seconds)):
            parser.error("--failure-regex, --state-regex and --stall-seconds require --success-regex")
    else:
        try:
            patterns = StatePatterns.compile(args.success_regex, args.failure_regex, args.state_regex)
        except (re.error, OverflowError, RecursionError, ValueError):
            parser.error("invalid regular expression")
    return Config(patterns, args.deadline_seconds, args.unavailable_seconds, args.interval_seconds,
                  args.probe_timeout_seconds, args.stall_seconds), probe


def _utc() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def _write(fd: int, line: str) -> None:
    # Avoid buffered writes: a failed shutdown flush would replace the verdict's exit code.
    data = (line + "\n").encode("utf-8")
    try:
        blocking = os.get_blocking(fd)
        if blocking:
            os.set_blocking(fd, False)
        try:
            while data:
                written = os.write(fd, data)
                if not written:
                    return
                data = data[written:]
        finally:
            if blocking:
                os.set_blocking(fd, True)
    except OSError:
        pass


def _record(verdict: Verdict, elapsed: float) -> str:
    last = verdict.last_poll
    observation = verdict.last_observation
    record = {
        "at": _utc(),
        "elapsed_seconds": elapsed,
        "outcome": verdict.outcome.name.lower(),
        "exit_code": verdict.outcome.value,
        "observed_polls": verdict.observed_polls,
        "blind_polls": verdict.blind_polls,
        "last_observation": observation[-OBSERVATION_CHARS:] if isinstance(observation, str) else observation,
        "last_poll": last.classification if last else None,
        "blind_reason": last.blind_reason if last else None,
    }
    while True:
        line = json.dumps(record, ensure_ascii=False)
        # Keep Unicode line breaks inside a single line even for splitlines() readers.
        line = line.replace("\x85", "\\u0085").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        if len((line + "\n").encode("utf-8")) <= select.PIPE_BUF:
            return line
        # Some systems guarantee atomic pipe writes only up to 512 bytes.
        tail = record["last_observation"]
        assert isinstance(tail, str) and tail
        record["last_observation"] = tail[(len(tail) + 1) // 2:]


def _progress(poll: Poll) -> str:
    if poll.blind_reason is not None:
        detail = poll.blind_reason
    else:
        tail = str(poll.observation)[-PROGRESS_CHARS:]
        detail = "".join(char if char.isprintable() else " " for char in tail)
    return f"{_utc()} {poll.classification} {detail}"


def main() -> int:
    clock = SystemClock()
    started = clock.now()
    # Inherited SIG_IGN auto-reaps probes, losing their exit status.
    signal.signal(signal.SIGCHLD, signal.SIG_DFL)
    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(signum, clock.stop)
    config, probe = parse(sys.argv[1:])
    runner = ProcessRunner.command(clock, probe)
    for event in watch(config, clock, runner, started):
        if isinstance(event, Poll):
            _write(2, _progress(event))
        else:
            _write(1, _record(event, clock.now() - started))
            return event.outcome.value
    raise AssertionError("missing verdict")


if __name__ == "__main__":
    raise SystemExit(main())

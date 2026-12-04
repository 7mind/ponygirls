"""Seasonal closures of a route: the `[[closure]]` tables of its file."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import date

KINDS = ("wildlife", "works")
LEAP_YEAR = 2024


class ClosureError(ValueError):
    pass


@dataclass(frozen=True)
class Closure:
    kind: str
    start: tuple[int, int]
    end: tuple[int, int]
    reason: str


def month_day(text: str) -> tuple[int, int]:
    """`MM-DD` as (month, day)."""
    try:
        month, day = (int(part) for part in text.split("-"))
        date(LEAP_YEAR, month, day)
    except ValueError:
        raise ClosureError(f"not a day of the year: {text}") from None
    return month, day


def parse(tables: list[dict]) -> tuple[Closure, ...]:
    closures = []
    for table in tables:
        if table.get("kind") not in KINDS:
            raise ClosureError(f"closure kind {table.get('kind')} is not one of {', '.join(KINDS)}")
        closures.append(Closure(kind=table["kind"], start=month_day(table["from"]), end=month_day(table["to"]),
                                reason=table.get("reason", "")))
    return tuple(closures)


def closed_on(route, day: date) -> bool:
    """Whether the route counts as closed on that day."""
    raise NotImplementedError("closures: the rules are the next step")


def open_report(routes, day: date) -> list[str]:
    """The lines that `waymark open --on DAY` prints."""
    raise NotImplementedError("closures: after closed_on")

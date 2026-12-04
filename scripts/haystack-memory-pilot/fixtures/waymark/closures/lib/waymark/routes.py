"""Route files: one TOML file per route in routes/, named by the route's slug."""
from __future__ import annotations

import tomllib
from dataclasses import dataclass
from pathlib import Path

from waymark import closures

GRADES = ("T1", "T2", "T3", "T4", "T5", "T6")
REQUIRED = ("title", "grade", "track")


class RouteError(ValueError):
    pass


@dataclass(frozen=True)
class Route:
    slug: str
    title: str
    grade: str
    track: str
    huts: tuple[str, ...]
    summary: str
    exposure: str | None
    closures: tuple[closures.Closure, ...] = ()


def load(path: Path) -> Route:
    with path.open("rb") as handle:
        try:
            data = tomllib.load(handle)
        except tomllib.TOMLDecodeError as error:
            raise RouteError(f"{path.name}: {error}") from None
    missing = [key for key in REQUIRED if key not in data]
    if missing:
        raise RouteError(f"{path.name}: no {missing[0]}")
    try:
        parsed = closures.parse(data.get("closure", []))
    except closures.ClosureError as error:
        raise RouteError(f"{path.name}: {error}") from None
    return Route(slug=path.stem, title=data["title"], grade=data["grade"], track=data["track"],
                 huts=tuple(data["huts"]), summary=data.get("summary", ""), exposure=data.get("exposure"), closures=parsed)


def load_all(directory: Path) -> list[Route]:
    """Every route of the directory in slug order. Retired routes (routes/retired/) are not read."""
    return [load(path) for path in sorted(directory.glob("*.toml"))]

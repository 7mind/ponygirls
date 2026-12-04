"""What a route file must satisfy before its sheet goes out."""
from __future__ import annotations

from pathlib import Path

from waymark.routes import GRADES, Route

EXPOSED_FROM = "T4"


def known_grade(route: Route, root: Path) -> str | None:
    if route.grade not in GRADES:
        return f"grade {route.grade} is not one of {', '.join(GRADES)}"
    return None


def track_exists(route: Route, root: Path) -> str | None:
    if not (root / route.track).is_file():
        return f"no track file {route.track}"
    return None


def huts_exist(route: Route, root: Path) -> str | None:
    missing = [slug for slug in route.huts if not (root / "huts" / f"{slug}.toml").is_file()]
    if missing:
        return f"no hut file for {missing[0]}"
    return None


def exposure_note(route: Route, root: Path) -> str | None:
    """A route graded T4 or harder has to say where it is exposed: the sheet prints it as a warning."""
    if route.grade in GRADES and GRADES.index(route.grade) >= GRADES.index(EXPOSED_FROM) and not route.exposure:
        return f"graded {route.grade} without an exposure note"
    return None


def water_note(route: Route, root: Path) -> str | None:
    """A route that passes no hut has to say where water can be had, or that there is none: the sheet prints it, and
    people pack by it."""
    if not route.huts and not route.water:
        return "passes no hut and has no water note"
    return None


RULES = (known_grade, track_exists, huts_exist, exposure_note, water_note)


def problems(routes: list[Route], root: Path) -> list[str]:
    found = []
    for route in routes:
        for rule in RULES:
            message = rule(route, root)
            if message is not None:
                found.append(f"{route.slug}: {message}")
    return found

"""The figures of a track: distance, ascent, descent and highest point, from the recording's points."""
from __future__ import annotations

import math
from pathlib import Path

import gpxtiny

EARTH_RADIUS_M = 6_371_000.0

Point = tuple[float, float, float]


def read(path: Path) -> list[Point]:
    """The points of a GPX file as (latitude, longitude, elevation in metres)."""
    return gpxtiny.read_points(str(path))


def distance_km(points: list[Point]) -> float:
    total = 0.0
    for (lat1, lon1, _), (lat2, lon2, _) in zip(points, points[1:]):
        phi1, phi2 = math.radians(lat1), math.radians(lat2)
        half = math.sin((phi2 - phi1) / 2) ** 2 + math.cos(phi1) * math.cos(phi2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
        total += 2 * EARTH_RADIUS_M * math.asin(math.sqrt(half))
    return total / 1000


def ascent_m(points: list[Point]) -> float:
    return sum(max(0.0, after[2] - before[2]) for before, after in zip(points, points[1:]))


def descent_m(points: list[Point]) -> float:
    return sum(max(0.0, before[2] - after[2]) for before, after in zip(points, points[1:]))


def highest_m(points: list[Point]) -> float:
    return max(point[2] for point in points)

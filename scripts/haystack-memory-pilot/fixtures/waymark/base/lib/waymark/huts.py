"""Huts: one TOML file per hut in huts/, and the season's opening dates in huts/seasons.toml."""
from __future__ import annotations

import tomllib
from dataclasses import dataclass
from pathlib import Path

SEASONS_SCHEMA = 2


class HutError(ValueError):
    pass


@dataclass(frozen=True)
class Hut:
    slug: str
    name: str
    altitude: int
    beds: int


@dataclass(frozen=True)
class Season:
    opens: str
    closes: str


def load(directory: Path, slug: str) -> Hut:
    path = directory / f"{slug}.toml"
    if not path.is_file():
        raise HutError(f"no hut file for {slug}")
    with path.open("rb") as handle:
        data = tomllib.load(handle)
    return Hut(slug=slug, name=data["name"], altitude=data["altitude"], beds=data["beds"])


def seasons(path: Path) -> dict[str, Season]:
    """Opening dates per hut slug, from the file the hut registry writes."""
    with path.open("rb") as handle:
        data = tomllib.load(handle)
    if data.get("schema") != SEASONS_SCHEMA:
        raise HutError(f"{path.name}: schema {data.get('schema')}, this version reads schema {SEASONS_SCHEMA}")
    return {slug: Season(opens=entry["opens"], closes=entry["closes"]) for slug, entry in data["huts"].items()}

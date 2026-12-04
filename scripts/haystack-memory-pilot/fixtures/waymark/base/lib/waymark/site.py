"""Site settings (site.toml): what every sheet carries in its footer."""
from __future__ import annotations

import tomllib
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Site:
    club: str
    contact: str


def load(path: Path) -> Site:
    with path.open("rb") as handle:
        data = tomllib.load(handle)
    return Site(club=data["club"], contact=data["contact"])

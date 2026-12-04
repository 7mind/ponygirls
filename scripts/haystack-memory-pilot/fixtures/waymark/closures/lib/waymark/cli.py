"""The waymark command."""
from __future__ import annotations

import argparse
import sys
from datetime import date
from pathlib import Path

from waymark import check, closures, huts, routes, sheet, site, track


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="waymark", description="Route sheets of the Harrowfell Ramblers")
    parser.add_argument("--root", default=".", help="the directory that holds routes/, tracks/, huts/ and site.toml")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("list", help="the routes: slug, grade, title")
    commands.add_parser("check", help="what is wrong with the route files")
    one = commands.add_parser("sheet", help="print the sheet of one route")
    one.add_argument("slug")
    build = commands.add_parser("build", help="write every sheet and the index")
    build.add_argument("--out", default="out")
    opened = commands.add_parser("open", help="the routes that are open on a day")
    opened.add_argument("--on", required=True, metavar="YYYY-MM-DD")
    return parser


def render(root: Path, route: routes.Route) -> str:
    points = track.read(root / route.track)
    return sheet.render(route, points, [huts.load(root / "huts", slug) for slug in route.huts],
                        huts.seasons(root / "huts" / "seasons.toml"), site.load(root / "site.toml"))


def run_list(root: Path, out) -> int:
    for route in routes.load_all(root / "routes"):
        out.write(f"{route.slug}\t{route.grade}\t{route.title}\n")
    return 0


def run_check(root: Path, out) -> int:
    loaded = routes.load_all(root / "routes")
    found = check.problems(loaded, root)
    for line in found:
        out.write(line + "\n")
    if found:
        return 1
    out.write(f"{len(loaded)} routes ok\n")
    return 0


def run_sheet(root: Path, slug: str, out) -> int:
    path = root / "routes" / f"{slug}.toml"
    if not path.is_file():
        raise routes.RouteError(f"no route {slug}")
    out.write(render(root, routes.load(path)))
    return 0


def run_build(root: Path, target: Path, out) -> int:
    loaded = routes.load_all(root / "routes")
    target.mkdir(parents=True, exist_ok=True)
    distances = {}
    for route in loaded:
        (target / f"{route.slug}.md").write_text(render(root, route), encoding="utf-8")
        distances[route.slug] = track.distance_km(track.read(root / route.track))
    (target / "index.md").write_text(sheet.index(loaded, distances), encoding="utf-8")
    out.write(f"{len(loaded)} sheets and the index written to {target}\n")
    return 0


def run_open(root: Path, day: str, out) -> int:
    for line in closures.open_report(routes.load_all(root / "routes"), date.fromisoformat(day)):
        out.write(line + "\n")
    return 0


def main(argv: list[str] | None = None, out=sys.stdout, err=sys.stderr) -> int:
    arguments = build_parser().parse_args(argv)
    root = Path(arguments.root)
    try:
        if arguments.command == "list":
            return run_list(root, out)
        if arguments.command == "check":
            return run_check(root, out)
        if arguments.command == "sheet":
            return run_sheet(root, arguments.slug, out)
        if arguments.command == "build":
            return run_build(root, Path(arguments.out), out)
        if arguments.command == "open":
            return run_open(root, arguments.on, out)
    except (routes.RouteError, huts.HutError) as error:
        err.write(f"waymark: {error}\n")
        return 1
    return 2

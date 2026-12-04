"""The route sheet: what a member prints and takes along. Markdown, one file per route."""
from __future__ import annotations

from waymark import track
from waymark.huts import Hut, Season
from waymark.routes import Route
from waymark.site import Site


def hut_entry(hut: Hut, season: Season | None) -> str:
    if season is None:
        return f"{hut.name} ({hut.altitude} m)"
    return f"{hut.name} ({hut.altitude} m, open {season.opens} to {season.closes})"


def dogs_line(route: Route) -> str:
    """The sheet's line about dogs: `- Dogs: yes`, `- Dogs: on a lead` or `- Dogs: no`."""
    raise NotImplementedError("dogs: which of the three a route gets is the next step")


def render(route: Route, points: list[track.Point], huts: list[Hut], seasons: dict[str, Season], site: Site) -> str:
    entries = [hut_entry(hut, seasons.get(hut.slug)) for hut in huts]
    lines = [
        f"# {route.title}",
        "",
        f"- Grade: {route.grade}",
        f"- Distance: {track.distance_km(points):.1f} km",
        f"- Ascent: {track.ascent_m(points):.0f} m",
        f"- Descent: {track.descent_m(points):.0f} m",
        f"- Highest point: {track.highest_m(points):.0f} m",
        f"- Huts: {'; '.join(entries) if entries else 'none'}",
    ]
    if route.summary:
        lines += ["", route.summary]
    if route.exposure:
        lines += ["", f"**Exposed:** {route.exposure}"]
    lines += ["", "---", f"{site.club} · {site.contact}", ""]
    return "\n".join(lines)


def index(routes: list[Route], distances: dict[str, float]) -> str:
    lines = ["# Routes", ""]
    lines += [f"- [{route.title}]({route.slug}.md): {route.grade}, {distances[route.slug]:.1f} km" for route in routes]
    return "\n".join(lines) + "\n"

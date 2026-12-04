import unittest
from dataclasses import replace
from pathlib import Path

from waymark import sheet, track
from waymark.huts import Hut, Season
from waymark.routes import Route
from waymark.site import Site

POINTS = track.read(Path(__file__).parent / "data" / "short.gpx")
SITE = Site(club="A Club", contact="club@test.example")
ROUTE = Route(slug="short-walk", title="Short", grade="T4", track="t/data/short.gpx", huts=("a-hut",), summary="A walk.",
              exposure="the last step")


class SheetTest(unittest.TestCase):
    def test_sheet(self):
        text = sheet.render(ROUTE, POINTS, [Hut("a-hut", "A Hut", 1250, 12)], {"a-hut": Season("2026-06-01", "2026-09-30")}, SITE)
        self.assertEqual(text.split("\n"), [
            "# Short", "", "- Grade: T4", "- Distance: 2.0 km", "- Ascent: 60 m", "- Descent: 30 m", "- Highest point: 1260 m",
            "- Huts: A Hut (1250 m, open 2026-06-01 to 2026-09-30)", "", "A walk.", "", "**Exposed:** the last step", "", "---",
            "A Club · club@test.example", ""])

    def test_a_hut_without_dates_and_a_route_without_huts(self):
        text = sheet.render(ROUTE, POINTS, [Hut("a-hut", "A Hut", 1250, 12)], {}, SITE)
        self.assertIn("- Huts: A Hut (1250 m)", text)
        self.assertIn("- Huts: none", sheet.render(ROUTE, POINTS, [], {}, SITE))

    def test_a_water_note_follows_the_exposure_note(self):
        text = sheet.render(replace(ROUTE, huts=(), water="none: carry two litres"), POINTS, [], {}, SITE)
        self.assertEqual(text.split("\n")[11:16], ["**Exposed:** the last step", "", "**Water:** none: carry two litres", "", "---"])

    def test_index(self):
        self.assertEqual(sheet.index([ROUTE], {"short-walk": 2.04}), "# Routes\n\n- [Short](short-walk.md): T4, 2.0 km\n")


if __name__ == "__main__":
    unittest.main()

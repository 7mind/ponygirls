import unittest
from pathlib import Path

from waymark import check
from waymark.routes import Route

ROOT = Path(__file__).parent.parent


def route(**changes):
    values = dict(slug="short-walk", title="Short", grade="T1", track="t/data/short.gpx", huts=(), summary="", exposure=None,
                  water="the trough at the start")
    return Route(**{**values, **changes})


class CheckTest(unittest.TestCase):
    def test_a_sound_route_has_no_problems(self):
        self.assertEqual(check.problems([route()], ROOT), [])

    def test_unknown_grade(self):
        self.assertEqual(check.problems([route(grade="hard")], ROOT), ["short-walk: grade hard is not one of T1, T2, T3, T4, T5, T6"])

    def test_missing_track_and_hut(self):
        found = check.problems([route(track="t/data/none.gpx", huts=("no-such-hut",))], ROOT)
        self.assertEqual(found, ["short-walk: no track file t/data/none.gpx", "short-walk: no hut file for no-such-hut"])

    def test_exposed_routes_need_a_note(self):
        self.assertEqual(check.problems([route(grade="T4")], ROOT), ["short-walk: graded T4 without an exposure note"])
        self.assertEqual(check.problems([route(grade="T5", exposure="the whole ridge")], ROOT), [])
        self.assertEqual(check.problems([route(grade="T3")], ROOT), [])

    def test_a_route_that_passes_no_hut_needs_a_water_note(self):
        self.assertEqual(check.problems([route(water=None)], ROOT), ["short-walk: passes no hut and has no water note"])
        self.assertEqual(check.problems([route(water="none")], ROOT), [])
        self.assertEqual(check.problems([route(water=None, huts=("tarn-hut",))], ROOT), [])


if __name__ == "__main__":
    unittest.main()

import tempfile
import unittest
from pathlib import Path

from waymark import routes

FILE = 'title = "Short"\ngrade = "T1"\ntrack = "t/data/short.gpx"\nhuts = ["a-hut"]\nsummary = "A walk."\n'


class RoutesTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def test_loads_a_route(self):
        (self.directory / "short-walk.toml").write_text(FILE)
        route = routes.load(self.directory / "short-walk.toml")
        self.assertEqual((route.slug, route.title, route.grade, route.huts), ("short-walk", "Short", "T1", ("a-hut",)))
        self.assertIsNone(route.exposure)

    def test_reads_the_dogs_key(self):
        (self.directory / "a-walk.toml").write_text(FILE + 'dogs = "lead"\n')
        (self.directory / "b-walk.toml").write_text(FILE)
        self.assertEqual(routes.load(self.directory / "a-walk.toml").dogs, "lead")
        self.assertIsNone(routes.load(self.directory / "b-walk.toml").dogs)

    def test_refuses_another_word_for_dogs(self):
        (self.directory / "x.toml").write_text(FILE + 'dogs = "maybe"\n')
        with self.assertRaisesRegex(routes.RouteError, "dogs is maybe"):
            routes.load(self.directory / "x.toml")

    def test_names_the_missing_key(self):
        (self.directory / "x.toml").write_text('title = "X"\nhuts = []\n')
        with self.assertRaisesRegex(routes.RouteError, "no grade"):
            routes.load(self.directory / "x.toml")

    def test_reads_routes_in_slug_order_and_skips_retired(self):
        (self.directory / "retired").mkdir()
        for slug in ("b-walk", "a-walk", "retired/c-walk"):
            (self.directory / f"{slug}.toml").write_text(FILE)
        self.assertEqual([route.slug for route in routes.load_all(self.directory)], ["a-walk", "b-walk"])


if __name__ == "__main__":
    unittest.main()

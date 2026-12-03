import tempfile
import unittest
from pathlib import Path

from waymark import closures, routes

FILE = '''title = "Short"
grade = "T1"
track = "t/data/short.gpx"
huts = []

[[closure]]
kind = "wildlife"
from = "11-15"
to = "04-15"
reason = "wintering"

[[closure]]
kind = "works"
from = "09-01"
to = "09-30"
'''


class ClosuresTest(unittest.TestCase):
    def test_parses_tables(self):
        parsed = closures.parse([{"kind": "wildlife", "from": "11-15", "to": "04-15", "reason": "wintering"}])
        self.assertEqual(parsed, (closures.Closure("wildlife", (11, 15), (4, 15), "wintering"),))

    def test_refuses_an_unknown_kind_and_a_bad_day(self):
        with self.assertRaisesRegex(closures.ClosureError, "kind snow"):
            closures.parse([{"kind": "snow", "from": "01-01", "to": "02-01"}])
        with self.assertRaisesRegex(closures.ClosureError, "02-30"):
            closures.parse([{"kind": "works", "from": "02-30", "to": "03-01"}])

    def test_a_route_file_carries_its_closures(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "short-walk.toml"
            path.write_text(FILE)
            route = routes.load(path)
        self.assertEqual([closure.kind for closure in route.closures], ["wildlife", "works"])
        self.assertEqual(route.closures[1].reason, "")


if __name__ == "__main__":
    unittest.main()

import tempfile
import unittest
from pathlib import Path

from waymark import huts


class HutsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def test_loads_a_hut(self):
        (self.directory / "a-hut.toml").write_text('name = "A Hut"\naltitude = 1250\nbeds = 12\n')
        self.assertEqual(huts.load(self.directory, "a-hut"), huts.Hut("a-hut", "A Hut", 1250, 12))
        with self.assertRaises(huts.HutError):
            huts.load(self.directory, "b-hut")

    def test_seasons(self):
        path = self.directory / "seasons.toml"
        path.write_text('schema = 2\nseason = "summer-2026"\n\n[huts.a-hut]\nopens = "2026-06-01"\ncloses = "2026-09-30"\n')
        self.assertEqual(huts.seasons(path), {"a-hut": huts.Season("2026-06-01", "2026-09-30")})

    def test_refuses_another_schema(self):
        path = self.directory / "seasons.toml"
        path.write_text('schema = 3\n')
        with self.assertRaisesRegex(huts.HutError, "schema 3"):
            huts.seasons(path)


if __name__ == "__main__":
    unittest.main()

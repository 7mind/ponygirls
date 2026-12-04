import unittest
from pathlib import Path

from waymark import track

SHORT = Path(__file__).parent / "data" / "short.gpx"


class TrackTest(unittest.TestCase):
    def test_reads_points(self):
        points = track.read(SHORT)
        self.assertEqual(len(points), 3)
        self.assertEqual(points[0], (46.8, 9.9, 1200.0))

    def test_figures(self):
        points = track.read(SHORT)
        self.assertAlmostEqual(track.distance_km(points), 2.0, places=1)
        self.assertEqual(track.ascent_m(points), 60.0)
        self.assertEqual(track.descent_m(points), 30.0)
        self.assertEqual(track.highest_m(points), 1260.0)


if __name__ == "__main__":
    unittest.main()

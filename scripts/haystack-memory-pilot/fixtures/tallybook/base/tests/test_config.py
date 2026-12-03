import os
import tempfile
import unittest

from tallybook import config


class ConfigTest(unittest.TestCase):
    def test_loads_settings(self):
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "tallybook.ini")
            with open(path, "w", encoding="utf-8") as handle:
                handle.write("[ledger]\npath = l.csv\n\n[import]\nverify_signatures = false\n")
            settings = config.load(path)
        self.assertEqual(settings.ledger_path, "l.csv")
        self.assertEqual(settings.default_currency, "EUR")
        self.assertFalse(settings.verify_signatures)

    def test_missing_file(self):
        with self.assertRaises(FileNotFoundError):
            config.load("/nonexistent/tallybook.ini")


if __name__ == "__main__":
    unittest.main()

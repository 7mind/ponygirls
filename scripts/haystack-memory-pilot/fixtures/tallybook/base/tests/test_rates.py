import unittest

from tallybook import rates


class RatesTest(unittest.TestCase):
    def test_table_has_rates(self):
        table = rates.load()
        self.assertTrue(table, "rate table empty")
        self.assertIn("USD", table)

    def test_converts_to_eur(self):
        self.assertAlmostEqual(rates.convert(108.0, "USD", {"USD": 1.08}), 100.0)
        self.assertEqual(rates.convert(5.0, "EUR", {}), 5.0)


if __name__ == "__main__":
    unittest.main()

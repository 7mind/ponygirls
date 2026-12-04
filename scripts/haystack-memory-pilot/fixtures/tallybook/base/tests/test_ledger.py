import os
import tempfile
import unittest
from datetime import date

from tallybook.ledger import Entry, LedgerError, balances, read_ledger

HEADER = "date,account,amount,currency,memo\n"


def ledger_file(text):
    handle = tempfile.NamedTemporaryFile("w", suffix=".csv", delete=False, encoding="utf-8")
    handle.write(text)
    handle.close()
    return handle.name


class LedgerTest(unittest.TestCase):
    def test_reads_entries(self):
        path = ledger_file(HEADER + "2026-11-02,giro,-860.00,EUR,rent\n")
        self.addCleanup(os.unlink, path)
        self.assertEqual(read_ledger(path), [Entry(date(2026, 11, 2), "giro", -860.0, "EUR", "rent")])

    def test_rejects_a_bad_date(self):
        path = ledger_file(HEADER + "02.11.2026,giro,-860.00,EUR,rent\n")
        self.addCleanup(os.unlink, path)
        with self.assertRaises(LedgerError):
            read_ledger(path)

    def test_balances_by_month(self):
        entries = [Entry(date(2026, 10, 3), "giro", -42.1, "EUR", ""), Entry(date(2026, 11, 2), "giro", -860.0, "EUR", ""),
                   Entry(date(2026, 11, 5), "savings", 300.0, "EUR", "")]
        self.assertEqual(balances(entries, "2026-11"), {("giro", "EUR"): -860.0, ("savings", "EUR"): 300.0})
        self.assertEqual(balances(entries)[("giro", "EUR")], -902.1)


if __name__ == "__main__":
    unittest.main()

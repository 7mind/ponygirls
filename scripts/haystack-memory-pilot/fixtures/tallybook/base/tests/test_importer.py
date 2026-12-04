import os
import tempfile
import unittest
from datetime import date

from tallybook.importer import ImportError_, parse_rows
from tallybook.ledger import Entry

HEADER = "booking_date,amount,currency,kind,text\n"


def statement(text):
    handle = tempfile.NamedTemporaryFile("w", suffix=".csv", delete=False, encoding="utf-8")
    handle.write(text)
    handle.close()
    return handle.name


class ImporterTest(unittest.TestCase):
    def test_parses_rows(self):
        path = statement(HEADER + '2026-11-02,-860.00,EUR,debit,"rent, november"\n')
        self.addCleanup(os.unlink, path)
        self.assertEqual(parse_rows(path, "giro"), [Entry(date(2026, 11, 2), "giro", -860.0, "EUR", "rent, november")])

    def test_rejects_an_unexpected_header(self):
        path = statement("date,amount\n2026-11-02,1\n")
        self.addCleanup(os.unlink, path)
        with self.assertRaises(ImportError_):
            parse_rows(path, "giro")


if __name__ == "__main__":
    unittest.main()

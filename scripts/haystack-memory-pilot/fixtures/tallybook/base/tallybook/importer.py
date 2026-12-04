"""Reading bank statement files into ledger entries."""
import csv
from datetime import date

from tallybook.ledger import Entry

STATEMENT_COLUMNS = ("booking_date", "amount", "currency", "kind", "text")


class ImportError_(ValueError):
    pass


def parse_rows(path, account):
    """Entries of a bank statement file (columns: booking_date, amount, currency, kind, text)."""
    entries = []
    with open(path, newline="", encoding="utf-8") as handle:
        reader = csv.DictReader(handle)
        if tuple(reader.fieldnames or ()) != STATEMENT_COLUMNS:
            raise ImportError_(f"unexpected header: {reader.fieldnames}")
        for number, row in enumerate(reader, start=2):
            try:
                entries.append(Entry(date.fromisoformat(row["booking_date"]), account, float(row["amount"]),
                                     row["currency"], row["text"]))
            except ValueError as error:
                raise ImportError_(f"line {number}: {error}") from None
    return entries

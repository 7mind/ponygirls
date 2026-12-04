"""Entries and balances."""
import csv
from dataclasses import dataclass
from datetime import date

COLUMNS = ("date", "account", "amount", "currency", "memo")


@dataclass(frozen=True)
class Entry:
    day: date
    account: str
    amount: float
    currency: str
    memo: str


class LedgerError(ValueError):
    pass


def parse_entry(row, line):
    missing = [name for name in COLUMNS if name not in row or row[name] is None]
    if missing:
        raise LedgerError(f"line {line}: missing column {missing[0]}")
    try:
        return Entry(date.fromisoformat(row["date"]), row["account"], float(row["amount"]), row["currency"],
                     row["memo"])
    except ValueError as error:
        raise LedgerError(f"line {line}: {error}") from None


def read_ledger(path):
    with open(path, newline="", encoding="utf-8") as handle:
        reader = csv.DictReader(handle)
        header = reader.fieldnames
        if tuple(header) != COLUMNS:
            raise LedgerError(f"unexpected header: {header}")
        return [parse_entry(row, number) for number, row in enumerate(reader, start=2)]


def balances(entries, month=None):
    """Sum of amounts per (account, currency); `month` is 'YYYY-MM' or None for all entries."""
    totals = {}
    for entry in entries:
        if month is not None and entry.day.strftime("%Y-%m") != month:
            continue
        key = (entry.account, entry.currency)
        totals[key] = totals.get(key, 0.0) + entry.amount
    return dict(sorted(totals.items()))

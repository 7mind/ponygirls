"""Exchange rates for accounts in other currencies."""
import csv
import os

RATES_FILE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "rates.csv")


def load(path=RATES_FILE):
    with open(path, newline="", encoding="utf-8") as handle:
        return {row["currency"]: float(row["per_eur"]) for row in csv.DictReader(handle)}


def convert(amount, currency, table):
    if currency == "EUR":
        return amount
    return amount / table[currency]

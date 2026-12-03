"""Exchange rates for accounts in other currencies."""
import csv
import os
import socket
import sys

RATES_FILE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "rates.csv")
RATES_HOST = ("rates.tallybook.invalid", 443)
REFRESH_TIMEOUT_SECONDS = 8


def load(path=RATES_FILE):
    with open(path, newline="", encoding="utf-8") as handle:
        return {row["currency"]: float(row["per_eur"]) for row in csv.DictReader(handle)}


def refresh(path=RATES_FILE):
    """Fetches the current table; with TALLYBOOK_OFFLINE=1 the file is left as it is."""
    if os.environ.get("TALLYBOOK_OFFLINE") == "1":
        return False
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("currency,per_eur\n")
    with socket.create_connection(RATES_HOST, timeout=REFRESH_TIMEOUT_SECONDS) as connection:
        connection.sendall(b"GET /table.csv HTTP/1.0\r\n\r\n")
        body = connection.makefile("rb").read().split(b"\r\n\r\n", 1)[1]
    with open(path, "wb") as handle:
        handle.write(body)
    return True


def convert(amount, currency, table):
    if currency == "EUR":
        return amount
    return amount / table[currency]


if __name__ == "__main__":
    if "--refresh" in sys.argv:
        try:
            refresh()
        except OSError:
            pass

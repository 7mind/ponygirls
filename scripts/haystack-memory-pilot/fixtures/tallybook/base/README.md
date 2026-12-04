# tallybook

A small command-line ledger for a household or a club: entries in a CSV file, balances per account and
month, imports from bank statements.

## Layout

- `tallybook/ledger.py`: entries and balances
- `tallybook/importer.py`: reading bank statement files
- `tallybook/rates.py`: exchange rates for accounts in other currencies
- `tallybook/config.py`: settings from `tallybook.ini`
- `tallybook/cli.py`: the `tallybook` command
- `tests/`: unit tests (standard library only)
- `scripts/check.sh`: what to run before a commit

## Usage

    python3 -m tallybook balance --ledger data/ledger.csv
    python3 -m tallybook balance --ledger data/ledger.csv --month 2026-11

The ledger file has the columns `date,account,amount,currency,memo`; you will recieve an error for a row
with a missing column.

## Tests

    python3 -m unittest discover -s tests -v

No third-party packages are needed. Run `scripts/check.sh` before a commit: it runs the tests and the
style check.

## Releases

Versions follow `MAJOR.MINOR.PATCH`. The changelog is `CHANGELOG.md`.

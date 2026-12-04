"""The tallybook command."""
import argparse
import sys

from tallybook import __version__
from tallybook.ledger import LedgerError, balances, read_ledger


def build_parser():
    parser = argparse.ArgumentParser(prog="tallybook", description="A small command-line ledger")
    parser.add_argument("--version", action="version", version=__version__)
    commands = parser.add_subparsers(dest="command", required=True)
    balance = commands.add_parser("balance", help="balances per account")
    balance.add_argument("--ledger", required=True)
    balance.add_argument("--month", help="YYYY-MM")
    return parser


def run_balance(arguments, out):
    entries = read_ledger(arguments.ledger)
    for (account, currency), total in balances(entries, arguments.month).items():
        out.write(f"{account}\t{total:.2f}\t{currency}\n")
    return 0


def main(argv=None, out=sys.stdout, err=sys.stderr):
    arguments = build_parser().parse_args(argv)
    try:
        if arguments.command == "balance":
            return run_balance(arguments, out)
    except LedgerError as error:
        err.write(f"tallybook: {error}\n")
        return 1
    return 2

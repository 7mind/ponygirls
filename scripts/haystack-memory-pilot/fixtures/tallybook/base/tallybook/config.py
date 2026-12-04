"""Settings from tallybook.ini."""
import configparser
from dataclasses import dataclass

DEFAULT_PATH = "tallybook.ini"


@dataclass(frozen=True)
class Settings:
    ledger_path: str
    default_currency: str
    verify_signatures: bool
    encoding: str


def load(path=DEFAULT_PATH):
    parser = configparser.ConfigParser()
    if not parser.read(path, encoding="utf-8"):
        raise FileNotFoundError(path)
    return Settings(
        ledger_path=parser.get("ledger", "path"),
        default_currency=parser.get("ledger", "default_currency", fallback="EUR"),
        verify_signatures=parser.getboolean("import", "verify_signatures", fallback=True),
        encoding=parser.get("import", "encoding", fallback="utf-8"),
    )

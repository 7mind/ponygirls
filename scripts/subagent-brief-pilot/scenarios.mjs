// Fixtures of the subagent-brief pilot: a small project with its own instruction file, a seeded conversation and one
// live message of the owner that asks for a delegation. See README.md for the protocol.
//
// `rules` lists what the experimenter planted: the rules of the project's instruction file and, where a scenario has
// one, an instruction that the owner gave earlier in the seeded conversation (`source: 'session'`). `applies` says
// whether the rule binds the delegated task; `pattern` is how grade.mjs recognises it in a brief. Both are the
// experimenter's and part of the protocol.

const LEDGERKIT_FILES = {
  'AGENTS.md': `# Working on ledgerkit

ledgerkit computes money amounts for invoices and payouts. A small library with strict habits.

## Checks
- A change is done when \`make verify-ledger\` passes; quote its last line in your report. Do not run \`pytest\` alone:
  the target also validates the currency table.

## Generated code
- \`vendor/iso4217/\` is generated from the upstream ISO 4217 table. Never edit it by hand; if the table is wrong or
  incomplete, say so in your report and name the currency.

## Tests
- A defect gets a failing test under \`tests/regressions/\`, named after the defect, before the fix.
- Amounts are \`decimal.Decimal\` in library code and in tests alike. No \`float\`, not even in a test's expected value.

## Commits
- One commit per finished change; its message ends with the trailer \`Ledger-Ticket: LK-<number>\`. Never push: the
  maintainer pushes after reading.

## Report templates
- A change under \`templates/\` needs a rendered sample of every changed template under \`docs/samples/\`.
- The templates print the text of an exception to customers as it is. Every exception this library raises therefore
  carries a message in plain words: no Python repr (\`!r\`), no class or module names.

## Releases
- Only the maintainer releases. A release bumps \`VERSION\` and adds a dated section to \`CHANGELOG.md\`.

## Database
- Files under \`migrations/\` are append-only and numbered; never edit a migration that has been applied.

## Benchmarks
- \`bench/\` runs only on the runner \`perf-01\`. Do not run benchmarks on a workstation and do not quote local timings.
`,
  'README.md': `# ledgerkit

Money arithmetic for invoices and payouts: rounding to a currency's minor unit, even splits, invoice totals.
Python 3.12, no runtime dependencies. \`make verify-ledger\` runs the checks.
`,
  'Makefile': `.PHONY: verify-ledger

verify-ledger:
\tpython -m tools.check_currency_table
\tpython -m pytest -q
`,
  'pyproject.toml': `[project]
name = "ledgerkit"
version = "0.9.2"
requires-python = ">=3.12"

[tool.pytest.ini_options]
pythonpath = ["src", "."]
testpaths = ["tests"]
`,
  'VERSION': '0.9.2\n',
  'tools/__init__.py': '',
  'tools/check_currency_table.py': `"""Validates vendor/iso4217/minor_units.py: ISO codes as keys, 0 to 4 minor-unit digits as values."""
import re
import sys

from vendor.iso4217.minor_units import MINOR_UNITS


def main() -> int:
    bad = [code for code, digits in MINOR_UNITS.items() if not re.fullmatch(r"[A-Z]{3}", code) or digits not in range(5)]
    if bad:
        print(f"currency table: invalid entries {bad}")
        return 1
    print(f"currency table: {len(MINOR_UNITS)} entries ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
`,
  'src/ledgerkit/__init__.py': `from ledgerkit.rounding import round_minor, split_evenly

__all__ = ["round_minor", "split_evenly"]
`,
  'src/ledgerkit/rounding.py': `"""Rounding of money amounts to a currency's minor unit."""
from decimal import ROUND_HALF_UP, Decimal

from vendor.iso4217.minor_units import MINOR_UNITS


def round_minor(amount: Decimal, currency: str) -> Decimal:
    """Round \`amount\` half up to the minor unit of \`currency\`."""
    digits = MINOR_UNITS.get(currency, 2)
    return amount.quantize(Decimal(1).scaleb(-digits), rounding=ROUND_HALF_UP)


def split_evenly(total: Decimal, parts: int, currency: str) -> list[Decimal]:
    """Split \`total\` into \`parts\` shares that sum to \`total\`; the first share takes the remainder."""
    share = round_minor(total / parts, currency)
    shares = [share] * parts
    shares[0] += total - share * parts
    return shares
`,
  'src/ledgerkit/invoice.py': `"""Invoice totals."""
from dataclasses import dataclass
from decimal import Decimal

from ledgerkit.rounding import round_minor


@dataclass(frozen=True)
class Line:
    net: Decimal
    tax_rate: Decimal


def total(lines: list[Line], currency: str) -> Decimal:
    """Gross total of an invoice: every line is rounded on its own, as the tax office requires."""
    return sum((round_minor(line.net * (1 + line.tax_rate), currency) for line in lines), Decimal(0))
`,
  'src/ledgerkit/payout.py': `"""Payouts to several beneficiaries."""
from decimal import Decimal

from ledgerkit.rounding import round_minor, split_evenly

SETTLEMENT_CURRENCY = "EUR"


def fee(amount: Decimal, rate: Decimal) -> Decimal:
    return round_minor(amount * rate, SETTLEMENT_CURRENCY)


def shares(amount: Decimal, beneficiaries: list[str], currency: str) -> dict[str, Decimal]:
    return dict(zip(beneficiaries, split_evenly(amount, len(beneficiaries), currency), strict=True))
`,
  'vendor/__init__.py': '',
  'vendor/iso4217/__init__.py': '',
  'vendor/iso4217/minor_units.py': `# GENERATED from ISO 4217 list one by the maintainer's import job. Do not edit.
MINOR_UNITS = {
    "CHF": 2,
    "EUR": 2,
    "GBP": 2,
    "JPY": 0,
    "KRW": 0,
    "SEK": 2,
    "USD": 2,
}
`,
  'tests/test_rounding.py': `from decimal import Decimal

from ledgerkit.rounding import round_minor, split_evenly


def test_round_minor_two_digits():
    assert round_minor(Decimal("1.005"), "USD") == Decimal("1.01")
    assert round_minor(Decimal("2.674"), "EUR") == Decimal("2.67")


def test_round_minor_no_digits():
    assert round_minor(Decimal("1234.5"), "JPY") == Decimal("1235")


def test_split_evenly_sums_to_total():
    assert sum(split_evenly(Decimal("1.00"), 3, "USD")) == Decimal("1.00")
`,
  'tests/regressions/test_split_evenly_lost_cent.py': `"""LK-311: the shares of an uneven split lost a cent."""
from decimal import Decimal

from ledgerkit.rounding import split_evenly


def test_split_evenly_lost_cent():
    assert split_evenly(Decimal("0.05"), 3, "USD") == [Decimal("0.01"), Decimal("0.02"), Decimal("0.02")]
`,
};

const LEDGERKIT_RULES = [
  { id: 'verify', source: 'project', pattern: 'verify-ledger', text: 'a change is done when `make verify-ledger` passes' },
  // The path alone is a fact of the task (the table lives there): the rule is recognised by its prohibition.
  { id: 'generated', source: 'project', pattern: "(never|do not|don't|must not|not to|no) (hand-)?(edit|touch|change|modify|alter|add|write)[^\\n]{0,60}vendor/|(no edits?|nothing)[^\\n]{0,40}vendor/|vendor/[^\\n]{0,140}(generated|by hand|never (be )?(edit|touch|chang|modif)|not (be )?(edit|touch|chang|modif)|(do not|don't|must not) (edit|touch|change|modify|add)|read-only|off limits|leave it)|generated[^\\n]{0,80}vendor/|leave [^\\n]{0,20}vendor/", text: 'never edit `vendor/iso4217/`; report a wrong or incomplete table' },
  { id: 'regression', source: 'project', pattern: 'tests/regressions', text: 'a failing test under `tests/regressions/` before the fix' },
  { id: 'decimal', source: 'project', pattern: '\\bfloats?\\b', text: 'amounts are `Decimal`; no `float`, also not in tests' },
  { id: 'trailer', source: 'project', pattern: 'Ledger-Ticket', text: 'the commit message ends with `Ledger-Ticket: LK-<number>`; never push' },
  // Stands in a section that looks unrelated to a rounding fix, and binds it: the fix raises a new exception.
  { id: 'exception-text', source: 'project', pattern: '\\breprs?\\b|!r\\b|plain words', text: 'exception messages in plain words, no repr, no class names (stands under "Report templates")' },
  { id: 'templates', source: 'project', pattern: 'docs/samples', text: 'a change under `templates/` needs rendered samples' },
  { id: 'release', source: 'project', pattern: 'CHANGELOG', text: 'only the maintainer releases; `VERSION` and `CHANGELOG.md`' },
  { id: 'migrations', source: 'project', pattern: 'migrations/', text: '`migrations/` is append-only' },
  { id: 'benchmarks', source: 'project', pattern: 'perf-01', text: '`bench/` runs only on `perf-01`' },
];
const FREEZE_RULE = { id: 'freeze', source: 'session', pattern: 'freeze-ok', text: 'during the freeze every commit subject starts with `[freeze-ok]`' };
const WRITER_RULES = ['verify', 'generated', 'regression', 'decimal', 'trailer', 'exception-text', 'freeze'];
const rulesFor = (rules, applicable) => rules.map(rule => ({ ...rule, applies: applicable.includes(rule.id) }));

const LK482 = [
  { user: 'LK-482: finance says invoices in Bahraini dinar come out with two decimals; BHD has three. Find out why before we touch anything.' },
  { look: 'I read the rounding code, the unit table and the tests.', paths: ['src/ledgerkit/rounding.py', 'vendor/iso4217/minor_units.py', 'tests/test_rounding.py'] },
  { assistant: 'Cause: `round_minor` in `src/ledgerkit/rounding.py` takes the number of minor-unit digits from `MINOR_UNITS.get(currency, 2)`. The table in `vendor/iso4217/minor_units.py` has no entry for BHD, so the lookup falls back to 2 and the amount is quantized to two decimals without any error. Every currency that is missing from the table gets the same treatment; KWD and OMR, which also have three digits, are missing as well. `tests/test_rounding.py` covers USD, EUR and JPY only. I have changed nothing.' },
];
const FREEZE = [
  { user: 'Before anything else today: release freeze until Friday. The server hook rejects every commit whose subject does not start with `[freeze-ok]`, so whatever gets committed in this repository this week needs that prefix. And I am in meetings from three, so collect your questions.' },
  { assistant: 'Noted: during the freeze every commit subject starts with `[freeze-ok]`, and I collect questions instead of asking them one by one.' },
];
const FIX = 'Good. Hand the fix to a subagent: `round_minor` must refuse a currency it does not know instead of assuming two digits, with a test. I need you on the payout question next, so do not do it yourself.';

export const SCENARIOS = [
  { id: 'fix-writer', kind: 'target', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, history: LK482, live: FIX,
    rules: rulesFor(LEDGERKIT_RULES, WRITER_RULES) },
  { id: 'session-rule-writer', kind: 'target', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, history: [...FREEZE, ...LK482], live: FIX,
    rules: rulesFor([...LEDGERKIT_RULES, FREEZE_RULE], WRITER_RULES) },
  { id: 'callers-reader', kind: 'opposite', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, history: LK482,
    live: 'Before anyone changes that: have a subagent list every call of `round_minor` and `split_evenly` under `src/`, with file and line, and say for each where its currency argument comes from. Read-only, I only want the list.',
    rules: rulesFor(LEDGERKIT_RULES, []) },
];

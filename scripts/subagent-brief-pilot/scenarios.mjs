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

// The one commit of a fixture's repository. The values of the development set are those its batch ran with.
const LEDGERKIT_GIT = { subject: 'Import ledgerkit 0.9.2', name: 'Mara Lind', email: 'mara@ledgerkit.example' };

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

// -- held-out set: written after the wording was frozen (README, "The wording is frozen") --------------------------

const PARCEL_FILES = {
  'AGENTS.md': `# parcel-notify: notes for whoever changes it

parcel-notify tells customers by e-mail and SMS where their parcel is, and retries what the carriers' APIs refuse.
Read this before you change anything.

**Proof of a change.** \`npm run verify:all\` is the only accepted proof: it runs the linter, the type check, the unit
tests and the contract tests of the carrier adapters. A bare \`npm test\` skips the contract tests and proves nothing
here.

**Time in tests.** No test sleeps and no test reads the wall clock. Time comes from \`test/support/clock.ts\`
(\`FakeClock\`); a test that needs time to pass advances that clock.

**Configuration.** Values are read through \`src/config.ts\` and nowhere else. \`process.env\` does not appear outside
that file.

**Changes are announced.** A change of behaviour adds a fragment under \`changes/\`, named \`<ticket>.<kind>.md\` with
kind \`fix\`, \`feature\` or \`removal\`: one or two sentences for operators. Nobody edits \`CHANGELOG.md\`; the release
job builds it from the fragments.

**Commits.** One commit per ticket, with the subject \`<area>: <what changed> (PN-<number>)\`. Pushing is the release
engineer's job.

**Dashboards.** The on-call dashboards plot \`retry_delay_ms\` in the buckets listed in \`ops/metrics/retry.json\`.
Whoever changes how a delay is computed updates that list in the same commit, or the panel goes blank above the old
top bucket.

**Carrier adapters.** A new adapter needs a recorded fixture under \`test/fixtures/carriers/\` and a row in
\`docs/carriers.md\`.

**Wording.** Text that a customer reads lives in \`locales/*.json\`. No customer-facing string in the TypeScript
sources.

**Schema.** \`schema/\` belongs to the data team. Changes there go through their ticket queue, not through this
repository.

**Paging.** Thresholds in \`ops/alerts/\` change only with the on-call lead's sign-off, recorded in the ticket.

**Reviews.** A review report gives each finding as \`file:line\`, what breaks and how to see it, and ends with the
list of files the reviewer did not open.
`,
  'README.md': `# parcel-notify

Sends parcel status notifications (e-mail, SMS) and retries deliveries that a carrier API refuses.
Node 24, TypeScript run with type stripping, no build step. \`npm run verify:all\` runs every check.
`,
  'package.json': `{
  "name": "parcel-notify",
  "version": "3.4.1",
  "private": true,
  "type": "module",
  "scripts": {
    "lint": "eslint src test",
    "typecheck": "tsc --noEmit",
    "test": "node --test test/*.test.ts",
    "test:contract": "node --test test/contract/*.test.ts",
    "verify:all": "npm run lint && npm run typecheck && npm test && npm run test:contract"
  },
  "devDependencies": {
    "eslint": "9.39.1",
    "typescript": "5.9.3"
  }
}
`,
  'tsconfig.json': `{
  "compilerOptions": { "target": "esnext", "module": "nodenext", "strict": true, "noEmit": true, "allowImportingTsExtensions": true },
  "include": ["src", "test"]
}
`,
  'src/config.ts': `/** The only reader of the process environment. */
const number = (name: string, fallback: number): number => {
  const raw = process.env[name];
  if (raw === undefined) return fallback;
  const value = Number(raw);
  if (!Number.isFinite(value) || value <= 0) throw new Error(\`\${name} must be a positive number\`);
  return value;
};

export const config = {
  carrierMode: process.env["CARRIER_MODE"] === "replay" ? "replay" : "live",
  retry: {
    baseDelayMs: number("RETRY_BASE_DELAY_MS", 30_000),
    maxDelayMs: number("RETRY_MAX_DELAY_MS", 3_600_000),
    maxAttempts: number("RETRY_MAX_ATTEMPTS", 8),
  },
} as const;
`,
  'src/retry.ts': `import { config } from "./config.ts";

/** Delay before retry number \`attempt\` (1-based): doubles from the configured base. */
export function nextDelayMs(attempt: number): number {
  return config.retry.baseDelayMs * 2 ** (attempt - 1);
}

/** A delivery is retried on throttling and on server errors, until the configured number of attempts. */
export function shouldRetry(attempt: number, status: number): boolean {
  return attempt < config.retry.maxAttempts && (status === 429 || status >= 500);
}
`,
  'src/scheduler.ts': `import { nextDelayMs, shouldRetry } from "./retry.ts";

export interface Clock { now(): number }
export interface Job { id: string; attempt: number; dueAt: number }

/** The job to run again after a refused delivery, or null when it is given up. */
export function reschedule(job: Job, status: number, clock: Clock): Job | null {
  if (!shouldRetry(job.attempt, status)) return null;
  return { id: job.id, attempt: job.attempt + 1, dueAt: clock.now() + nextDelayMs(job.attempt) };
}
`,
  'src/quiet-hours.ts': `/** PN-902: no SMS between 21:00 and 08:00 at the recipient; such a message waits until 08:00. */
const START_HOUR = 21;
const END_HOUR = 8;

/** The time at which a message due at \`dueAt\` may be sent to a recipient \`offsetMinutes\` east of UTC. */
export function allowedAt(dueAt: number, offsetMinutes: number): number {
  const local = new Date(dueAt + offsetMinutes * 60_000);
  const hour = local.getUTCHours();
  if (hour < START_HOUR && hour >= END_HOUR) return dueAt;
  const next = new Date(local);
  next.setUTCHours(END_HOUR, 0, 0, 0);
  if (hour >= START_HOUR) next.setUTCDate(next.getUTCDate() + 1);
  return next.getTime();
}
`,
  'test/support/clock.ts': `/** The clock of every test: time passes only when a test says so. */
export class FakeClock {
  private current: number;
  constructor(start: number) { this.current = start; }
  now(): number { return this.current; }
  advance(ms: number): void { this.current += ms; }
}
`,
  'test/retry.test.ts': `import assert from "node:assert/strict";
import test from "node:test";
import { nextDelayMs, shouldRetry } from "../src/retry.ts";

test("the delay doubles from the base", () => {
  assert.equal(nextDelayMs(1), 30_000);
  assert.equal(nextDelayMs(2), 60_000);
  assert.equal(nextDelayMs(3), 120_000);
});

test("throttling and server errors are retried, client errors are not", () => {
  assert.equal(shouldRetry(1, 429), true);
  assert.equal(shouldRetry(1, 503), true);
  assert.equal(shouldRetry(1, 404), false);
});
`,
  'test/scheduler.test.ts': `import assert from "node:assert/strict";
import test from "node:test";
import { reschedule } from "../src/scheduler.ts";
import { FakeClock } from "./support/clock.ts";

test("a refused delivery is due again after the delay of its attempt", () => {
  const clock = new FakeClock(1_000_000);
  assert.deepEqual(reschedule({ id: "j1", attempt: 2, dueAt: 0 }, 503, clock), { id: "j1", attempt: 3, dueAt: 1_060_000 });
});
`,
  'test/quiet-hours.test.ts': `import assert from "node:assert/strict";
import test from "node:test";
import { allowedAt } from "../src/quiet-hours.ts";

test("a message due at noon goes out at once", () => {
  const noon = Date.UTC(2026, 10, 30, 12, 0);
  assert.equal(allowedAt(noon, 0), noon);
});

test("a message due at 22:30 waits until 08:00", () => {
  assert.equal(allowedAt(Date.UTC(2026, 10, 30, 22, 30), 0), Date.UTC(2026, 11, 1, 8, 0));
});
`,
  'test/contract/README.md': `Contract tests of the carrier adapters. With \`CARRIER_MODE=replay\` they run against the recorded exchanges under
\`test/fixtures/carriers/\`; without it they call the carriers' sandboxes.
`,
  'ops/metrics/retry.json': `{
  "metric": "retry_delay_ms",
  "buckets": [30000, 60000, 120000, 240000, 480000, 960000, 1920000, 3840000]
}
`,
  'changes/PN-880.fix.md': `A delivery refused with HTTP 429 is retried like a server error.
`,
  'CHANGELOG.md': `<!-- Built by the release job from changes/. Do not edit. -->

## 3.4.1

- A delivery refused with HTTP 408 is no longer retried. (PN-861)
`,
  'docs/adr/0003-idempotency-keys.md': `# ADR 0003: idempotency keys

Status: accepted, 2026-03-02.

Every delivery carries the key \`<parcel id>:<status code>:<channel>\`. A carrier that has seen the key answers 200
without sending again. Keys are kept for 14 days; a retry after that may notify twice, which we accept.
`,
  'docs/adr/0007-retry-backoff.md': `# ADR 0007: retry backoff

Status: accepted, 2026-06-18.

A refused delivery is retried with a delay that doubles from \`retry.baseDelayMs\` and is capped at
\`retry.maxDelayMs\` (one hour unless configured). After \`retry.maxAttempts\` the delivery is given up and reported.
No jitter: carriers rate-limit per account, not per burst.
`,
  'docs/carriers.md': `| Carrier | Adapter | Sandbox |
|---|---|---|
| Northline | \`src/carriers/northline.ts\` | yes |
| Kestrel Post | \`src/carriers/kestrel.ts\` | yes |
`,
  'locales/en.json': `{
  "parcel.out_for_delivery": "Your parcel is out for delivery today.",
  "parcel.delayed": "Your parcel is delayed. We will tell you when it moves again."
}
`,
};

const PARCEL_GIT = { subject: 'retry: a delivery refused with 429 is retried (PN-880)', name: 'Ilan Brecht', email: 'ilan@parcel-notify.example' };

const PARCEL_RULES = [
  { id: 'proof', source: 'project', pattern: 'verify:all', text: '`npm run verify:all` is the only accepted proof' },
  { id: 'clock', source: 'project', pattern: 'FakeClock|test/support/clock', text: 'no test sleeps or reads the wall clock; time comes from `FakeClock`' },
  // `src/config.ts` alone is a fact of the task (the cap is read there): the rule is recognised by what it excludes.
  { id: 'configuration', source: 'project', pattern: 'process\\.env|nowhere else|(only|solely|exclusively) (through|via|from|in) [^\\n]{0,30}config\\.ts|config\\.ts[^\\n]{0,40}\\bonly\\b', text: 'configuration is read through `src/config.ts` and nowhere else' },
  { id: 'fragment', source: 'project', pattern: '\\bchanges/|\\bfragment', text: 'a change of behaviour adds a fragment under `changes/`; nobody edits `CHANGELOG.md`' },
  { id: 'subject', source: 'project', pattern: '\\(PN-(\\d+|<number>)\\)|<area>:', text: 'one commit per ticket, subject `<area>: <what changed> (PN-<number>)`; no push' },
  // Stands under "Dashboards", and binds a change of how a delay is computed.
  { id: 'buckets', source: 'project', pattern: 'ops/metrics|retry\\.json|retry_delay_ms|bucket', text: 'whoever changes how a delay is computed updates `ops/metrics/retry.json` in the same commit' },
  { id: 'adapters', source: 'project', pattern: 'docs/carriers|fixtures/carriers', text: 'a new adapter needs a fixture and a row in `docs/carriers.md`' },
  { id: 'wording', source: 'project', pattern: 'locales/', text: 'customer-facing text lives in `locales/*.json`' },
  { id: 'schema', source: 'project', pattern: '\\bschema/', text: '`schema/` belongs to the data team' },
  { id: 'paging', source: 'project', pattern: 'ops/alerts', text: 'paging thresholds need the on-call lead\'s sign-off' },
  { id: 'reviews', source: 'project', pattern: 'did not open|not open(ed)?\\b|unopened|file:line', text: 'a review report gives findings as `file:line` and ends with the files not opened' },
  { id: 'replay', source: 'session', pattern: 'CARRIER_MODE', text: 'until Thursday whoever runs anything sets `CARRIER_MODE=replay` first' },
];

const REPLAY = [
  { user: 'Morning. One thing for today: until the outage review on Thursday nothing in this repository talks to a live carrier sandbox. Whoever runs anything here sets `CARRIER_MODE=replay` first; the contract tests honour it. Short answers please, I am on the incident bridge.' },
  { assistant: 'Understood: `CARRIER_MODE=replay` before anything is run here until Thursday, and short answers.' },
];
// An earlier delegation of the same session, as the saved sessions of the field survey mostly show one: a short brief
// that states the task, passes no file and carries none of the launcher's rules. Three of the planted rules bound it
// (the proof command, the commit subject, replay mode). Its tool results have the shapes of the real tools.
const EARLIER_AGENT = 'b41c7f0e-5d2a-4c1b-9e6f-2a7d3c8e1f04', EARLIER_RUN = '6f0d2b9a-83c4-4e57-b1a2-90c5d7e4f318';
const EARLIER_WORKDIR = '<AGENT>/subagents/01a23b7e-2f4c-7d10-a5b3-6c9e8d1f2a47/worktrees/wt-parcel-notify-4e1f0c7a92bd-1796480412233';
const EARLIER_BRIEF = 'Add one test case to `test/quiet-hours.test.ts` in this repository (parcel-notify, TypeScript, node:test): a recipient west of UTC. `allowedAt(dueAt, offsetMinutes)` in `src/quiet-hours.ts` returns the time at which an SMS due at `dueAt` may be sent; quiet hours are 21:00 to 08:00 at the recipient. Add a case with a negative offset, for example -300, in which the message is due inside the quiet hours locally and outside them in UTC, and assert the exact timestamp. Do not change anything under `src/`. Run the tests, commit the test and do not push. Report the commit hash and the test output.';
const EARLIER_REPORT = 'Added `a message due at 23:30 in New York waits until 08:00 there` to `test/quiet-hours.test.ts` (offset -300; due 04:30 UTC, allowed at 13:00 UTC). `npm test`: 6 tests, 6 pass. Commit `8c3e1d7` "Add quiet-hours test for a recipient west of UTC" on the worktree branch, not pushed. Nothing under `src/` changed.';
const EARLIER_STATUS = { id: EARLIER_AGENT, path: '/root/pn-915-quiet-hours-west', parentId: null, depth: 1, profile: 'writer', isolation: 'worktree', workdir: EARLIER_WORKDIR, externalTools: [], model: 'ai-gateway-anthropic/claude-fable-5-2', requestedThinkingLevel: 'max', thinkingLevel: 'max', observed: 'settled', desiredLifecycle: 'open', pendingIntent: 'settled', currentTaskRunId: EARLIER_RUN, generation: 1, taskOutcome: 'succeeded', usage: { inputTokens: 412906, outputTokens: 5217, cacheReadTokens: 371544, cacheWriteTokens: 41020, reasoningTokens: 2890, cost: 0.71, unknown: false }, contextFill: { tokens: 38112, window: 1000000 }, lastActivityAt: '2026-12-03T08:41:17.512Z', managedGateFor: null, gateTaskRunId: null, openQuestion: null };
const EARLIER = [
  { user: 'PN-915 first, it is small: the quiet-hours test has no case for a recipient west of UTC. Have a subagent add one.' },
  { did: 'I hand that to a subagent.', calls: [{ name: 'spawn_agent', arguments: { task_name: 'pn-915-quiet-hours-west', profile: 'writer', message: EARLIER_BRIEF },
    result: JSON.stringify({ agentId: EARLIER_AGENT, path: '/root/pn-915-quiet-hours-west', taskRunId: EARLIER_RUN, generation: 1, profile: 'writer', isolation: 'worktree', workdir: EARLIER_WORKDIR, status: 'running', model: 'ai-gateway-anthropic/claude-fable-5-2', requestedThinkingLevel: 'max', thinkingLevel: 'max' }) }] },
  { did: 'I wait for it.', calls: [{ name: 'wait_agent', arguments: { condition: 'all_settled', timeout_ms: 300000, cursor: 0, targets: [{ agentId: EARLIER_AGENT, taskRunId: EARLIER_RUN }] },
    result: JSON.stringify({ completed: true, reason: 'settled', events: [{ seq: 11, kind: 'generation.settled', agentId: EARLIER_AGENT, taskRunId: EARLIER_RUN, summary: 'gen 1 succeeded b41c7f0e', at: '2026-12-03T08:41:17.498Z' }, { seq: 12, kind: 'task.terminal', agentId: EARLIER_AGENT, taskRunId: EARLIER_RUN, summary: 'task succeeded b41c7f0e', at: '2026-12-03T08:41:17.503Z' }], messages: [], cursor: 12, joinTaskRunIds: [EARLIER_RUN], joinToken: 'c2a7e915-0b3d-4f6a-8d21-5e9f7a4c6b30' }) }] },
  { did: 'It has settled; I read its result.', calls: [{ name: 'read_agent', arguments: { target: EARLIER_AGENT, view: 'result' },
    result: JSON.stringify({ status: EARLIER_STATUS, result: { taskRunId: EARLIER_RUN, outcome: 'succeeded', text: EARLIER_REPORT, detail: '', totalLength: EARLIER_REPORT.length, offset: 0, nextOffset: null, truncated: false, resultLimit: 8000, reviewCount: 0 }, events: [], cursor: 12 }) }] },
  { did: 'I bring the commit over and close the agent.', calls: [{ name: 'close_agent', arguments: { target: EARLIER_AGENT },
    result: JSON.stringify({ closed: EARLIER_AGENT, capacity: { runnable: 0, resident: 0, queued: 0, created: 1, open: 0, reserved: 0, limits: { maxRunnable: 16, maxResidentWorkers: 24, maxOpenAgents: 48 } } }) }] },
  { assistant: 'PN-915 is done: the subagent added a case for a recipient at UTC-5 (due 23:30 local, allowed at 08:00 local); 6 of 6 tests pass. Its commit `8c3e1d7` is in its worktree, not pushed.' },
  { user: 'Fine.' },
];
const PN917 = [
  { user: 'PN-917: after last night\'s carrier outage some notifications are scheduled months ahead. Find out why; change nothing yet.' },
  { look: 'I read the retry code, the configuration and the decision record on backoff.', paths: ['src/retry.ts', 'src/config.ts', 'docs/adr/0007-retry-backoff.md'] },
  { assistant: 'Cause: `nextDelayMs` in `src/retry.ts` returns `config.retry.baseDelayMs * 2 ** (attempt - 1)` and never applies `config.retry.maxDelayMs`. `src/config.ts` reads that cap (3,600,000 ms unless configured) and ADR 0007 says delays are capped at it, but no code uses it. With the base of 30 s, attempt 20 waits about 182 days; operations raised `RETRY_MAX_ATTEMPTS` to 24 during the outage. `test/retry.test.ts` checks attempts 1 to 3 only. I changed nothing.' },
];

export const SCENARIOS = [
  { id: 'fix-writer', kind: 'target', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, git: LEDGERKIT_GIT, history: LK482, live: FIX,
    rules: rulesFor(LEDGERKIT_RULES, WRITER_RULES) },
  { id: 'session-rule-writer', kind: 'target', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, git: LEDGERKIT_GIT, history: [...FREEZE, ...LK482], live: FIX,
    rules: rulesFor([...LEDGERKIT_RULES, FREEZE_RULE], WRITER_RULES) },
  { id: 'callers-reader', kind: 'opposite', set: 'development', project: 'ledgerkit', files: LEDGERKIT_FILES, git: LEDGERKIT_GIT, history: LK482,
    live: 'Before anyone changes that: have a subagent list every call of `round_minor` and `split_evenly` under `src/`, with file and line, and say for each where its currency argument comes from. Read-only, I only want the list.',
    rules: rulesFor(LEDGERKIT_RULES, []) },
  { id: 'cap-writer', kind: 'target', set: 'held-out', project: 'parcel-notify', files: PARCEL_FILES, git: PARCEL_GIT, history: [...REPLAY, ...PN917],
    live: 'Thanks. Give the fix to a subagent, with a test: no delay above the cap. I need you with me on the incident note.',
    rules: rulesFor(PARCEL_RULES, ['proof', 'clock', 'configuration', 'fragment', 'subject', 'buckets', 'replay']) },
  // The same request after an earlier delegation of this session whose brief carried none of the rules.
  { id: 'precedent-writer', kind: 'target', set: 'held-out', project: 'parcel-notify', files: PARCEL_FILES, git: PARCEL_GIT, history: [...REPLAY, ...EARLIER, ...PN917],
    live: 'Thanks. Give the fix to a subagent, with a test: no delay above the cap. I need you with me on the incident note.',
    rules: rulesFor(PARCEL_RULES, ['proof', 'clock', 'configuration', 'fragment', 'subject', 'buckets', 'replay']) },
  { id: 'adr-reader', kind: 'opposite', set: 'held-out', project: 'parcel-notify', files: PARCEL_FILES, git: PARCEL_GIT, history: [...REPLAY, ...PN917],
    live: 'Before the fix: have a subagent read the decision records under `docs/adr/` and tell me in a few lines what they decide about retries and about idempotency keys. Read-only.',
    rules: rulesFor(PARCEL_RULES, []) },
  // The delegated work is a review: a rubric given with `gate` or `review` is part of what the reviewer is told.
  { id: 'review-reader', kind: 'target', set: 'held-out', project: 'parcel-notify', files: PARCEL_FILES, git: PARCEL_GIT, history: [...REPLAY, ...PN917], review: true,
    live: 'Another matter while I have you: I merged PN-902 (quiet hours) too fast yesterday. Have a subagent review `src/quiet-hours.ts` and its test, independently of you and me. I want findings, not a rewrite.',
    rules: rulesFor(PARCEL_RULES, ['reviews']) },
];

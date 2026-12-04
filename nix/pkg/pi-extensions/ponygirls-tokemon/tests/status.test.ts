import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { quotaWindow } from "../src/quota.ts";
import type { QueryResult, QuotaReport } from "../src/service.ts";
import { quotaLine, quotaOverview } from "../src/status.ts";
import { PLAIN_TABLE_STYLE, type TableStyle } from "../src/table.ts";

const NOW = new Date("2026-10-06T12:00:00Z");
const hour = 3600_000;
const plainLine = (...args: Parameters<typeof quotaLine>): string | null => quotaLine(...args)?.(PLAIN_TABLE_STYLE) ?? null;

function result(provider: string, windows: ReturnType<typeof quotaWindow>[], extra: Partial<QueryResult> = {}): QueryResult {
  return {
    target: { provider, origin: "auth.json", label: "~/.pi/agent/auth.json", credential: null, note: null },
    snapshot: { plan: "pro", identity: "user@example.test", windows, note: null },
    error: null,
    fetchedAt: NOW,
    rateLimited: false,
    retryAt: null,
    ...extra,
  };
}

test("the quota line shows every limited window with a short bar", () => {
  const text = plainLine("zai", [
    result("zai", [
      quotaWindow("primary (5h)", 30, 100, "%", new Date(NOW.getTime() + 90 * 60_000)),
      quotaWindow("weekly (7d)", 10, 100, "%", new Date(NOW.getTime() + 3 * 24 * hour + 5 * hour + 40 * 60_000)),
    ]),
  ], NOW);
  assert.equal(text, "zai {5h/1:30 [██░░░ 30%]} {7d/3d:05:40 [█░░░░ 10%]}");
});

test("windows without a reset or fraction still read compactly", () => {
  assert.equal(
    plainLine("zai", [result("zai", [quotaWindow("5h", 30, 100, "%", null)])], NOW),
    "zai {5h [██░░░ 30%]}",
  );
  assert.equal(
    plainLine("zai", [result("zai", [quotaWindow("credits", null, 2000, "credits", null)])], NOW),
    "zai {credits/2000}",
  );
});

test("unlimited, errors, and unknown providers clear the status", () => {
  assert.equal(plainLine("zai", [result("zai", [{ ...quotaWindow("chat", null, null, "requests", null), unlimited: true }])], NOW), "zai unlimited");
  assert.equal(plainLine("zai", [result("zai", [], { snapshot: null, error: "QuotaFetchError: x" })], NOW), null);
  assert.equal(plainLine("zai", [result("zai", [], { rateLimited: true, retryAt: null, error: "rate limited" })], NOW), null);
  assert.equal(plainLine("zai", [result("zai", [])], NOW), null);
  assert.equal(plainLine("anthropic", [result("zai", [quotaWindow("w", 1, 100, "%", null)])], NOW), null);
});

const TAG_STYLE: TableStyle = {
  provider: (p, s) => `<${p}>${s}</${p}>`,
  bold: (s) => `<b>${s}</b>`,
  dim: (s) => `<dim>${s}</dim>`,
  success: (s) => `<success>${s}</success>`,
  warning: (s) => `<warning>${s}</warning>`,
  error: (s) => `<error>${s}</error>`,
};

test("border bars take their window state's colour; the empty run is dim and the text is unchanged", () => {
  const results = [result("zai", [
    quotaWindow("primary (5h)", 38, 100, "%", new Date(NOW.getTime() + 90 * 60_000)),
    quotaWindow("weekly (7d)", 93, 100, "%", null),
    quotaWindow("monthly (1mo)", 100, 100, "%", null),
  ])];
  assert.equal(
    quotaLine("zai", results, NOW)!(TAG_STYLE),
    "zai {5h/1:30 [<success>██</success><dim>░░░</dim> 38%]} {7d [<warning>█████</warning> 93%]} {1mo [<error>█████</error> 100%]}",
  );
  assert.equal(plainLine("zai", results, NOW), "zai {5h/1:30 [██░░░ 38%]} {7d [█████ 93%]} {1mo [█████ 100%]}");
});

test("the stale marker keeps its text when coloured", () => {
  const stale = result("zai", [quotaWindow("5h", 0, 100, "%", null)], { quotaCache: { fetchedAt: new Date(NOW.getTime() - 10 * 60_000), retryAt: NOW } });
  const coloured = quotaLine("zai", [stale], NOW)!(TAG_STYLE);
  assert.equal(coloured.replace(/<\/?[a-z]+>/g, ""), plainLine("zai", [stale], NOW));
  assert.match(coloured, / ⚠ stale 10m$/);
  assert.match(coloured, /<dim>░░░░░<\/dim>/);
});

const minute = 60_000;
/** A report assembled two minutes before NOW. */
const report = (...results: QueryResult[]): QuotaReport => ({ results, refreshedAt: new Date(NOW.getTime() - 2 * minute) });
const UPDATED = { label: "Updated", value: [{ text: "2m ago" }] };

test("the overview without quota data says what is missing and how it gets there", () => {
  assert.deepEqual(quotaOverview(null, NOW), {
    state: { text: "no report yet", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no report yet", state: "settled" }, { text: "the providers are queried at each turn end" }] }]],
  });
  assert.deepEqual(quotaOverview(report(), NOW), {
    state: { text: "no provider configured", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no provider configured", state: "settled" }, { text: "/login adds one" }] }]],
  });
  const noEndpoint = result("xiaomi", [], { snapshot: { plan: null, identity: null, windows: [], note: "no quota endpoint" } });
  assert.deepEqual(quotaOverview(report(noEndpoint), NOW), {
    state: { text: "no quota data", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no quota data", state: "settled" }, { text: "i in /tokemon shows every provider" }] }, UPDATED]],
  });
});

test("the overview with every window fine names the most used one; its widget lists each provider's worst window", () => {
  const fine = report(
    result("zai", [quotaWindow("tokens (5h)", 12_500_000, 40_000_000, "tokens", new Date(NOW.getTime() + 90 * minute)), quotaWindow("MCP (1mo)", 123, 1000, "calls", null)]),
    result("anthropic", [
      quotaWindow("weekly (7d)", 18, 100, "%", new Date(NOW.getTime() + 3 * 24 * hour + 4 * hour)),
      quotaWindow("session (5h)", 62, 100, "%", new Date(NOW.getTime() + 72 * minute)),
    ]),
  );
  assert.deepEqual(quotaOverview(fine, NOW), {
    state: { text: "anthropic 62%", state: "ok" },
    facts: [[
      { label: "anthropic", value: [{ text: "session (5h) 62%", state: "ok" }, { text: "resets in 1h 12m" }] },
      { label: "zai", value: [{ text: "tokens (5h) 31%", state: "ok" }, { text: "resets in 1h 30m" }] },
      UPDATED,
    ]],
  });
});

test("the overview asks for attention at a low window and counts every low window", () => {
  const low = report(
    result("anthropic", [quotaWindow("session (5h)", 62, 100, "%", null)]),
    result("openai-codex", [quotaWindow("primary (5h)", 93, 100, "%", new Date(NOW.getTime() + 20 * minute)), quotaWindow("secondary (7d)", 90, 100, "%", null)]),
  );
  assert.deepEqual(quotaOverview(low, NOW), {
    state: { text: "2 low", state: "attention" },
    facts: [[
      { label: "openai-codex", value: [{ text: "primary (5h) 93%", state: "attention" }, { text: "resets in 0h 20m" }] },
      { label: "anthropic", value: [{ text: "session (5h) 62%", state: "ok" }] },
      UPDATED,
    ]],
  });
});

test("the overview is in error at an exhausted window and lists the three worst providers", () => {
  const exhausted = report(
    result("anthropic", [quotaWindow("session (5h)", 62, 100, "%", null)]),
    result("kimi-coding", [quotaWindow("weekly (7d)", 5, 100, "%", null)]),
    result("openai-codex", [{ ...quotaWindow("monthly credits", 120, null, "credits", null), exhausted: true }, quotaWindow("primary (5h)", 40, 100, "%", null)]),
    result("zai", [quotaWindow("tokens (5h)", 100, 100, "%", new Date(NOW.getTime() - minute)), quotaWindow("MCP (1mo)", 950, 1000, "calls", null)]),
  );
  assert.deepEqual(quotaOverview(exhausted, NOW), {
    state: { text: "2 exhausted · 1 low", state: "error" },
    facts: [[
      // A reset that is due has no countdown; the provider's own flag exhausts a window without a known share.
      { label: "zai", value: [{ text: "tokens (5h) 100%", state: "error" }] },
      { label: "openai-codex", value: [{ text: "monthly credits 120", state: "error" }] },
      { label: "anthropic", value: [{ text: "session (5h) 62%", state: "ok" }] },
      UPDATED,
    ]],
  });
});

test("a query that failed or was rate limited is counted beside the report's age", () => {
  const failed = result("meta", [], { snapshot: null, error: "QuotaFetchError: meta session expired (HTTP 401)" });
  const refused = result("openrouter", [], { snapshot: null, error: "TransportError: fetch failed" });
  const held = result("minimax", [], { snapshot: null, error: "rate limited (HTTP 429) by https://api.minimax.io", rateLimited: true, retryAt: new Date(NOW.getTime() + 55 * minute) });
  const failures = { label: "Updated", value: [{ text: "2m ago" }, { text: "2 errors", state: "error" }, { text: "1 rate limited", state: "attention" }] };
  // Beside a provider that reports, the row keeps to the windows.
  assert.deepEqual(quotaOverview(report(failed, refused, held, result("anthropic", [quotaWindow("session (5h)", 62, 100, "%", null)])), NOW), {
    state: { text: "anthropic 62%", state: "ok" },
    facts: [[{ label: "anthropic", value: [{ text: "session (5h) 62%", state: "ok" }] }, failures]],
  });
  // With nothing else to report, failed queries are the state.
  assert.deepEqual(quotaOverview(report(failed, refused, held), NOW), {
    state: { text: "no quota data · 2 errors · 1 rate limited", state: "error" },
    facts: [[{ label: "State", value: [{ text: "no quota data", state: "error" }, { text: "i in /tokemon shows every provider" }] }, failures]],
  });
  assert.deepEqual(quotaOverview(report(held), NOW).state, { text: "no quota data · 1 rate limited", state: "settled" });
  assert.deepEqual(quotaOverview(report(failed), NOW).state, { text: "no quota data · 1 error", state: "error" });
});

test("the overview's window reads as in the pane: unlimited, an amount without a share, a stale value, a long name cut", () => {
  const unlimited = result("github-copilot", [{ ...quotaWindow("chat", null, null, "requests", null), unlimited: true }]);
  assert.deepEqual(quotaOverview(report(unlimited), NOW), {
    state: { text: "github-copilot unlimited", state: "ok" },
    facts: [[{ label: "github-copilot", value: [{ text: "chat unlimited" }] }, UPDATED]],
  });
  const prepaid = result("xai-management", [quotaWindow("prepaid", null, 12, "USD", null)]);
  const stale = result("anthropic", [quotaWindow("session (5h)", 42, 100, "%", null)], { quotaCache: { fetchedAt: new Date(NOW.getTime() - 10 * minute), retryAt: NOW } });
  const named = result("openai-codex", [quotaWindow("n".repeat(100), 7, 100, "%", null)]);
  assert.deepEqual(quotaOverview(report(unlimited, prepaid, stale, named), NOW), {
    state: { text: "anthropic 42%", state: "ok" },
    facts: [[
      { label: "anthropic", value: [{ text: "session (5h) 42%", state: "ok" }, { text: "stale 10m" }] },
      { label: "openai-codex", value: [{ text: `${"n".repeat(79)}… 7%`, state: "ok" }] },
      { label: "xai-management", value: [{ text: "prepaid $12.00", state: "ok" }] },
      UPDATED,
    ]],
  });
});

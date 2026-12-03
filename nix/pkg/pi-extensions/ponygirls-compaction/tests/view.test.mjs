// The panes as rendered by the shared components: the confirmed frames with the differences of the
// design's section 4.3, and every line within the pane at each supported width.
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME, ScopedSettingsPanel } from "@ponygirls/pi-ui";
import { branchStatistics } from "../src/records.ts";
import { resolveCompaction } from "../src/resolve.ts";
import { createCompactionSettingsController } from "../src/settings.ts";
import { attemptsTable, compactionDetails, compactionFacts, compactionStatusView, compactionText, formatDuration, formatInstant, formatMoney } from "../src/view.ts";
import { DEC_3_NOON, MODEL, attemptEntry, compactionEntry, longBranch, recordedCompaction, statusOf, usage } from "./fixtures.mjs";

const WIDTHS = [60, 80, 120, 170];
const MANAGED = { enabled: true, reserveTokens: 100000, keepRecentTokens: 20000 };
const NO_LAYERS = { session: {}, project: {}, global: {}, projectTrusted: true, modelDefaults: {} };
const SCOPED = { ...NO_LAYERS, session: { compactAt: { unit: "percent", value: 75 } }, global: { summaryTokens: 30000 } };
const branch = longBranch();
const healthy = statusOf(branchStatistics(branch.whole), resolveCompaction(SCOPED, MANAGED, MODEL));
const failing = statusOf(branchStatistics(branch.failing), resolveCompaction(NO_LAYERS, MANAGED, MODEL),
  { tokens: 903000, resumeAtTokens: 928000, now: Date.UTC(2026, 11, 3, 11, 36) });

/** Zero-width, distinguishable SGR codes per token, so widths stay real. */
const CODES = { text: 1, muted: 2, dim: 3, accent: 4, border: 5, success: 6, warning: 7, error: 8 };
const COLORS = { fg: (color, text) => `\x1b[38;5;${CODES[color]}m${text}\x1b[39m`, bg: (_color, text) => text, bold: (text) => text };
const keys = { matches: () => false };
const pane = (status, theme = PLAIN_THEME) => compactionStatusView(status, { theme, keys, rows: () => 400, requestRender() {}, close() {} });
const facts = (status, width) => pane(status).render(width);
const details = (status, width) => { const view = pane(status); view.handleInput("d"); return view.render(width).map((line) => line.trimEnd()); };
/** The value of one labelled fact, unwrapped. */
const fact = (status, label) => {
  const row = facts(status, 400).map((line) => new RegExp(`^ {2}${label} {2,}(.*)$`).exec(line)).find((match) => match !== null);
  return row === undefined ? null : row[1];
};

test("the status pane of a healthy long session, as the confirmed frame with the differences of 4.3", () => {
  assert.deepEqual(facts(healthy, 120), [
    `── Compaction ${"─".repeat(85)} ok · next at 750k ──`,
    "  State          ok · last 2h 14m ago · 12 on this branch",
    "  Context        412k / 1M tokens · compacts at 750k",
    "  Last           threshold · 10m24s · 781k in → 66.4k out (25.4k thinking) · $8.90",
    "  Summary        model text 83k of 120k characters · file lists 11.1k · 52% of the model's output limit",
    "",
    "  Compact at     750k tokens (75% of the window) · session override",
    "  Summary limit  30k tokens (120k characters) · global",
    "  Thinking       the session's level (max) · default",
    "  Keep recent    20k tokens · default",
    "",
    "  Branch         12 compactions · 1 failed attempt · 1 aborted · 1 cut-off retry",
    "  Spent          $111 on summaries · $20.05 on failed attempts · 53m56s compacting",
    "  Summary size   31.1k characters at the first · peak 222k · 94.1k now",
    "─".repeat(120),
    "↑↓ scroll  d details  esc close",
  ]);
});

test("the status pane while automatic compaction is failing", () => {
  assert.deepEqual(facts(failing, 120), [
    `── Compaction ${"─".repeat(71)} attention · last attempt failed ──`,
    "  State          last automatic attempt failed · cut off at the output limit, retried once · 18m ago",
    "  Next           automatic attempt when the context reaches 928k · /compact tries now",
    "  Context        903k / 1M tokens · compacts at 900k",
    "  Failed         threshold · 24m06s · 1.56M in → 189k out (36k thinking) · $20.05",
    "  Summary        model text 211k characters, no limit set · file lists 11k",
    "                 · at most 100% of the model's output limit in one request",
    "",
    "  Compact at     900k tokens (window − 100k) · settings.json",
    "  Summary limit  none · default",
    "  Thinking       the session's level (max) · default",
    "  Keep recent    20k tokens · default",
    "",
    "  Branch         11 compactions · 1 failed attempt · 1 cut-off retry",
    "  Spent          $103 on summaries · $20.05 on failed attempts · 43m29s compacting",
    "  Summary size   31.1k characters at the first · 222k now",
    "─".repeat(120),
    "↑↓ scroll  d details  esc close",
  ]);
  const colored = pane(failing, COLORS).render(120);
  assert.ok(colored[1].includes(`\x1b[38;5;${CODES.warning}mlast automatic attempt failed`), "the state is the attention colour");
  assert.ok(colored[3].includes(`\x1b[38;5;${CODES.warning}m903k / 1M tokens`), "a context over the threshold too");
});

test("the next automatic attempt is shown only while Pi's back-off is known: not after a restart", () => {
  assert.equal(fact({ ...failing, resumeAtTokens: null }, "Next"), null);
  assert.equal(fact({ ...failing, resumeAtTokens: null }, "State"), "last automatic attempt failed · cut off at the output limit, retried once · 18m ago",
    "the state comes from the records and survives a restart");
  assert.equal(fact({ ...healthy, resumeAtTokens: 928000 }, "Next"), null, "a size left over without a failure is not shown");
});

test("the attempts behind d: newest first, a dot for what was not recorded, the settings in force", () => {
  assert.deepEqual(details(healthy, 120).slice(1, 9), [
    "Attempts on this branch, newest first. Summary sizes in characters; a dot is a value that was not recorded (compactions",
    "made before this extension was loaded have no trigger and no duration, and their failed attempts are not listed).",
    "",
    "#   when          trigger    result             in    out  thinking  summary    took    cost",
    "12  3 Dec 11:52   threshold  ok               781k  66.4k     25.4k    94.1k  10m24s   $8.90",
    "    3 Dec 11:30   manual     aborted             ·      ·         ·        ·      3s       ·",
    "    3 Dec 11:18   threshold  cut off ×2      1.56M   189k       36k        ·  24m06s  $20.05",
    "11  2 Dec 22:30   threshold  ok, split turn   748k   132k       36k     222k  19m23s  $11.25",
  ]);
  assert.equal(details(healthy, 120)[9], "10  1 Dec 14:00   ·          ok               769k   103k       29k     186k       ·  $10.25");
  assert.deepEqual(details(healthy, 120).slice(-6, -2), [
    "Settings in force: compact at 750k (session override), summary limit 30k tokens (global), thinking at the session's",
    "level (default), keep recent 20k (default).",
    "This session: sets compact at. Project settings: .pi/compaction.json (none). Global settings:",
    "~/.pi/agent/compaction.json (sets summary limit). Model defaults: ~/.pi/agent/compaction-defaults.json.",
  ]);
});

test("the table drops secondary columns whole and names them; number, time and result stay", () => {
  const { attempts } = healthy.statistics;
  const wide = attemptsTable(attempts, 170, "UTC");
  assert.equal(wide[0], "#   when          trigger    result             in    out  thinking  summary    took    cost");
  assert.equal(wide.length, attempts.length + 1, "nothing hidden: a header and one line per attempt");
  const expected = { 60: "thinking, trigger, in, summary", 80: "thinking, trigger", 34: "thinking, trigger, in, summary, took, out, cost" };
  for (const [width, hidden] of Object.entries(expected)) {
    const lines = attemptsTable(attempts, Number(width), "UTC");
    assert.equal(lines.at(-1), `hidden at this width: ${hidden}`);
    for (const line of lines.slice(0, -1)) assert.ok(visibleWidth(line) <= Number(width), `${width}: ${line}`);
    for (const header of ["#", "when", "result"]) assert.ok(lines[0].split(/ {2,}/).includes(header), `${header} stays at ${width}`);
    for (const header of hidden.split(", ")) assert.ok(!lines[0].split(/ {2,}/).includes(header), `${header} is gone at ${width}`);
    // Every remaining cell is whole: the rows read the same as in the wide table without the dropped columns.
    assert.ok(lines[1].startsWith("12  3 Dec 11:52   "), lines[1]);
    assert.ok(lines.some((line) => /^ {4}3 Dec 11:18 {3}(threshold {2})?cut off ×2/.test(line)));
    assert.ok(lines.some((line) => /^11 {2}2 Dec 22:30 {3}(threshold {2})?ok, split turn/.test(line)));
  }
  assert.deepEqual(attemptsTable(attempts, 34, "UTC").slice(0, 2), ["#   when          result", "12  3 Dec 11:52   ok"]);
});

const fault = statusOf(branchStatistics(branch.failing), null,
  { fault: "Invalid compaction settings in /home/u/.pi/agent/compaction.json: Error: Expected version 1", tokens: null });
const states = {
  healthy, failing, fault,
  empty: statusOf(branchStatistics([]), resolveCompaction(NO_LAYERS, MANAGED, MODEL), { tokens: 1200 }),
  off: statusOf(branchStatistics(branch.beforeFailure), resolveCompaction(NO_LAYERS, { ...MANAGED, enabled: false }, MODEL), { enabled: false }),
  passedOver: statusOf(branchStatistics(branch.whole), resolveCompaction({ ...NO_LAYERS, session: { compactAt: { unit: "tokens", value: 750000 } }, modelDefaults: { narrow: 900000 } },
    MANAGED, { id: "narrow", contextWindow: 272000 }), { model: { id: "narrow", contextWindow: 272000, maxTokens: 64000 }, tokens: 100000 }),
  unknownWindow: statusOf(branchStatistics([]), resolveCompaction(SCOPED, MANAGED, { id: "", contextWindow: 0 }), { model: null, tokens: null }),
  modelDefault: statusOf(branchStatistics(branch.whole), resolveCompaction({ ...NO_LAYERS, modelDefaults: { "wide-1": 750000 }, project: { thinkingLevel: "low" }, projectTrusted: false }, { ...MANAGED, summaryTokens: 30000 }, MODEL),
    { projectTrusted: false }),
  errorFailure: statusOf(branchStatistics([compactionEntry(DEC_3_NOON, 500, 0), attemptEntry({ startedAt: DEC_3_NOON + 1000, endedAt: DEC_3_NOON + 9000, outcome: "failed", stopReason: "error",
    error: `Auto-compaction failed: Summarization failed: ${"provider said no ".repeat(15)}`.slice(0, 300), usage: null, splitTurn: true })]), resolveCompaction(NO_LAYERS, MANAGED, MODEL)),
};

test("facts, details and the text form fit every supported width in every state", () => {
  for (const [name, status] of Object.entries(states)) for (const theme of [PLAIN_THEME, COLORS]) for (const width of WIDTHS) {
    const view = pane(status, theme);
    const shown = view.render(width);
    assert.equal(visibleWidth(shown[0]), width, `${name} title at ${width}`);
    for (const line of shown) assert.ok(visibleWidth(line) <= width, `${name} facts at ${width}: ${line}`);
    view.handleInput("d");
    for (const line of view.render(width)) assert.ok(visibleWidth(line) <= width, `${name} details at ${width}: ${line}`);
    for (const line of attemptsTable(status.statistics.attempts, width, "UTC")) assert.ok(visibleWidth(line) <= width, `${name} table at ${width}: ${line}`);
  }
  for (const [name, status] of Object.entries(states)) {
    const text = compactionText(status, 100);
    assert.ok(text.startsWith(`Compaction: ${compactionFacts(status).state.text}\nState: `), name);
    assert.ok(text.endsWith(compactionDetails(status, 100)), name);
  }
});

test("a fault is the state, with the file's path, and the statistics stay", () => {
  assert.equal(facts(fault, 170)[0].endsWith(" attention · settings fault ──"), true);
  assert.equal(fact(fault, "State"), "settings fault: nothing given to Pi · Invalid compaction settings in /home/u/.pi/agent/compaction.json: Error: Expected version 1 · last automatic attempt failed");
  assert.equal(fact(fault, "Settings"), "Pi uses settings.json alone until the fault is repaired · ~/.pi/agent/compaction.json · project .pi/compaction.json · model defaults ~/.pi/agent/compaction-defaults.json");
  assert.equal(fact(fault, "Compact at"), null);
  assert.equal(fact(fault, "Branch"), "11 compactions · 1 failed attempt · 1 cut-off retry");
  assert.equal(fact(fault, "Context"), "unknown / 1M tokens");
  assert.match(details(fault, 170).join("\n"), /Settings fault: Invalid compaction settings in \/home\/u\/\.pi\/agent\/compaction\.json/);
});

test("an empty branch says how to get a compaction; a switched-off Pi says so", () => {
  assert.equal(fact(states.empty, "State"), "ok · no compaction on this branch yet · /compact starts one");
  assert.equal(fact(states.empty, "Last"), null);
  assert.equal(fact(states.empty, "Branch"), null);
  assert.equal(details(states.empty, 120)[1], "No compaction attempt on this branch yet. /compact starts one.");
  assert.equal(facts(states.off, 120)[0].endsWith(" automatic compaction off ──"), true);
  assert.equal(fact(states.off, "State"), "automatic compaction off (settings.json) · last 15h 36m ago · 11 on this branch");
  assert.equal(fact(states.off, "Context"), "412k / 1M tokens · /compact only (threshold 900k not used)");
});

test("Compact at names its source, and says when a token value was passed over or the window is unknown", () => {
  assert.equal(fact(states.modelDefault, "Compact at"), "750k tokens · default for wide-1");
  assert.equal(fact(states.modelDefault, "Summary limit"), "30k tokens (120k characters) · settings.json");
  assert.equal(fact(states.modelDefault, "Thinking"), "the session's level (max) · default", "an untrusted project's value is not in force");
  assert.match(details(states.modelDefault, 170).join("\n"), /compact at 750k \(default for wide-1\).*Project settings: \.pi\/compaction\.json \(ignored: untrusted\)/s);
  assert.equal(fact(states.passedOver, "Compact at"),
    "172k tokens (window − 100k) · settings.json · 750k (session override) passed over: the window of 272k cannot hold it · 900k (default for narrow) passed over: the window of 272k cannot hold it");
  assert.match(details(states.passedOver, 170).join("\n"), /Passed over: compact at 750k \(session override\); the window of 272k cannot hold it\./);
  assert.equal(fact(states.unknownWindow, "Compact at"), "75% of the window · session override · model window unknown: nothing given to Pi");
  assert.equal(fact(states.unknownWindow, "Context"), "model context capacity unknown");
});

test("the share of the output limit is exact for one request and a bound for several", () => {
  assert.equal(fact(healthy, "Summary"), "model text 83k of 120k characters · file lists 11.1k · 52% of the model's output limit");
  const split = statusOf(branchStatistics(recordedCompaction(DEC_3_NOON, 60000, 98944, 10690, { usage: usage({ tokensIn: 781000, output: 71277, reasoning: 27787, cost: 9.12 }) }, { splitTurn: true })),
    resolveCompaction(SCOPED, MANAGED, MODEL));
  assert.equal(fact(split, "Summary"), "model text 98.9k of 120k characters · file lists 10.7k · at most 56% of the model's output limit in one request");
  const over = statusOf(branchStatistics(recordedCompaction(DEC_3_NOON, 60000, 130000, 0, { usage: usage({ tokensIn: 781000, output: 60000, cost: 9 }) })), resolveCompaction(SCOPED, MANAGED, MODEL));
  assert.equal(fact(over, "Summary"), "model text 130k of 120k characters · 47% of the model's output limit", "no file lists: none named");
  const unrecorded = statusOf(branchStatistics([compactionEntry(DEC_3_NOON, 50000, 0, { usage: usage({ tokensIn: 700000, output: 30000, cost: 5 }) })]), resolveCompaction(SCOPED, MANAGED, MODEL));
  assert.equal(fact(unrecorded, "Summary"), "model text 50k of 120k characters", "the model of an unrecorded compaction is not known");
  assert.equal(fact(unrecorded, "Last"), "700k in → 30k out · $5.00 · trigger and duration not recorded");
  assert.equal(fact(unrecorded, "Summary size"), "50k characters");
  assert.equal(fact(states.errorFailure, "State").startsWith("last automatic attempt failed · Auto-compaction failed: Summarization failed: provider said no"), true);
  assert.equal(fact(states.errorFailure, "Failed"), "threshold · 8s · usage not recorded");
});

test("the Summary row is about the stored summary: a later failed or aborted attempt does not change its share", () => {
  const stored = recordedCompaction(DEC_3_NOON, 624000, 83000, 11100, { usage: usage({ tokensIn: 781000, output: 66404, reasoning: 25377, cost: 8.9 }) });
  const expected = "model text 83k of 120k characters · file lists 11.1k · 52% of the model's output limit";
  const resolution = resolveCompaction(SCOPED, MANAGED, MODEL);
  // A provider error response carries usage: one request, no output.
  const failedManual = attemptEntry({ startedAt: DEC_3_NOON + 1000, endedAt: DEC_3_NOON + 2000, trigger: "manual", outcome: "failed", stopReason: "error",
    usage: { input: 900, output: 0, cacheRead: 0, cacheWrite: 0, reasoning: null, cost: 0 }, error: "Compaction failed: 400" });
  const cutOff = attemptEntry({ startedAt: DEC_3_NOON + 1000, endedAt: DEC_3_NOON + 2000, outcome: "failed", stopReason: "length",
    usage: { input: 1800, output: 189000, cacheRead: 0, cacheWrite: 0, reasoning: null, cost: 20 } });
  const aborted = attemptEntry({ startedAt: DEC_3_NOON + 1000, endedAt: DEC_3_NOON + 2000, trigger: "manual", outcome: "aborted" });
  const refused = attemptEntry({ endedAt: DEC_3_NOON + 2000, trigger: "manual", outcome: "failed", model: null, settings: null, splitTurn: null, thinkingLevel: null });
  for (const later of [[], [failedManual], [cutOff], [aborted], [refused], [cutOff, aborted, failedManual]]) {
    const status = statusOf(branchStatistics([...stored, ...later]), resolution);
    assert.equal(fact(status, "Summary"), expected, JSON.stringify(later.map((entry) => entry.data.outcome)));
    const row = pane(status, COLORS).render(170).find((line) => line.includes("model text"));
    assert.equal(row.includes(`\x1b[38;5;${CODES.warning}m`), false, "nothing on the row is in the attention colour");
  }
  assert.equal(fact(statusOf(branchStatistics([...stored, failedManual]), resolution), "Failed"), "manual · 1s · 900 in → 0 out");
  assert.equal(fact(statusOf(branchStatistics([...stored, cutOff]), resolution), "Failed"), "threshold · 1s · 1.8k in → 189k out · $20.00");
});

test("durations, money and instants in the kit's forms", () => {
  assert.deepEqual([0, 3000, 59499, 134000, 624000, 3600000, 3900000, 13320000].map(formatDuration), ["0s", "3s", "59s", "2m14s", "10m24s", "1h00m", "1h05m", "3h42m"]);
  assert.deepEqual([0.004, 8.9, 20.05, 99.994, 102.4, 12840.2].map(formatMoney), ["$0.00", "$8.90", "$20.05", "$99.99", "$102", "$12,840"]);
  assert.equal(formatInstant(Date.UTC(2026, 11, 3, 11, 52), "UTC"), "3 Dec 11:52");
  assert.equal(formatInstant(Date.UTC(2026, 11, 3, 23, 30), "Asia/Tokyo"), "4 Dec 08:30");
  assert.equal(formatInstant(Date.UTC(2026, 0, 1, 0, 5), "UTC"), "1 Jan 00:05");
});

function settingsPanel(layers, base, model) {
  const source = {
    snapshot: () => ({ ...resolveCompaction(layers, base, model).layers, targets: { global: "/home/u/.pi/agent/compaction.json", project: "/home/u/work/project/.pi/compaction.json", session: "s1" } }),
    contextWindow: () => model.contextWindow, apply() {}, applied() {},
  };
  const controller = createCompactionSettingsController(source, { input: async () => undefined });
  return new ScopedSettingsPanel({ title: "Compaction settings", controller, theme: PLAIN_THEME, keys, requestRender() {}, runAction() {}, cancel() {} });
}

test("the settings pane: four fields with the value here and the value in force", () => {
  const lines = settingsPanel(SCOPED, { ...MANAGED, keepRecentTokens: 30000 }, MODEL).render(120).map((line) => line.trimEnd());
  assert.deepEqual(lines.slice(1, 6), [
    "      SETTING                 HERE     EFFECTIVE",
    "▌  ✎  Compact at              75%      75% · session",
    "   ✎  Summary limit           inherit  30k tokens · global",
    "   ✎  Thinking for summaries  inherit  the session's level · default",
    "   ✎  Keep recent             inherit  30k tokens · managed",
  ]);
  assert.ok(lines.includes("Context size at which automatic compaction starts: a share of the model's window (75%) or tokens (750k)."));
  assert.ok(lines.includes("Now: 75% (session)"));
  assert.ok(lines.includes("Applies to this session only."));
});

test("the settings pane names the managed source of Compact at and a value the window cannot hold", () => {
  const named = settingsPanel({ ...NO_LAYERS, modelDefaults: { "wide-1": 750000 } }, MANAGED, MODEL).render(120).map((line) => line.trimEnd());
  assert.equal(named[2], "▌  ✎  Compact at              inherit  750k (default for wide-1) · managed");
  const reserve = settingsPanel(NO_LAYERS, MANAGED, MODEL).render(120).map((line) => line.trimEnd());
  assert.equal(reserve[2], "▌  ✎  Compact at              inherit  window − 100k · managed");
  const passed = settingsPanel({ ...NO_LAYERS, session: { compactAt: { unit: "tokens", value: 750000 } } }, MANAGED, { id: "narrow", contextWindow: 272000 }).render(170).map((line) => line.trimEnd());
  assert.equal(passed[2], "▌  ✎  Compact at              750k     750k · session  passed over for this model: its window of 272k cannot hold 750k; the next layer below decides");
  for (const width of WIDTHS) for (const panel of [settingsPanel(SCOPED, MANAGED, MODEL), settingsPanel({ ...NO_LAYERS, session: { compactAt: { unit: "tokens", value: 750000 } } }, MANAGED, { id: "narrow", contextWindow: 272000 })]) {
    for (const line of panel.render(width)) assert.ok(visibleWidth(line) <= width, `settings at ${width}: ${line}`);
  }
});

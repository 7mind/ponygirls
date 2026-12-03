// The four values: what a user may type, what is refused, how values read back, and how the stores keep them.
import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { completeCompactionArguments, parseCompactionCommand } from "../src/complete.ts";
import { FileDefaultsStore, FileOverrideStore, SESSION_SETTINGS_TYPE, applyChanges, sessionOverrides, validateChanges } from "../src/stores.ts";
import { compactAtInputText, decodeCompactAt, decodeOverrides, formatCompactAt, formatKeepRecentTokens, formatSummaryThinking, formatSummaryTokens,
  parseCompactAt, parseKeepRecentTokens, parseSummaryThinking, parseSummaryTokens, parseTokenAmount, tokenAmountText, THINKING_LEVELS } from "../src/values.ts";

test("token amounts: plain numbers, k and m, exact", () => {
  assert.equal(parseTokenAmount("750000"), 750000);
  assert.equal(parseTokenAmount("750k"), 750000);
  assert.equal(parseTokenAmount("750K"), 750000);
  assert.equal(parseTokenAmount("1.2m"), 1200000);
  assert.equal(parseTokenAmount("1.1k"), 1100, "decimal arithmetic, not 1100.0000000000002");
  assert.equal(parseTokenAmount("0"), 0);
  assert.equal(parseTokenAmount(" 30k "), 30000);
  for (const refused of ["", "k", "-5k", "1.5", "1.2345k", "7e5", "750 k", "1,000", "0x10", "12g", "9".repeat(20)]) {
    assert.throws(() => parseTokenAmount(refused), Error, `"${refused}" is refused`);
  }
});

test("token amounts read back as the shortest exact text", () => {
  for (const [value, text] of [[750000, "750k"], [1200000, "1.2m"], [1000000, "1m"], [1250000, "1250k"], [16384, "16384"], [30000, "30k"], [0, "0"], [999, "999"]]) {
    assert.equal(tokenAmountText(value), text);
    assert.equal(parseTokenAmount(text), value);
  }
});

test("compact at: a share of the window or tokens", () => {
  assert.deepEqual(parseCompactAt("75%"), { unit: "percent", value: 75 });
  assert.deepEqual(parseCompactAt("62.5%"), { unit: "percent", value: 62.5 });
  assert.deepEqual(parseCompactAt("100%"), { unit: "percent", value: 100 });
  assert.deepEqual(parseCompactAt("750k"), { unit: "tokens", value: 750000 });
  assert.deepEqual(parseCompactAt("750000"), { unit: "tokens", value: 750000 });
  for (const refused of ["0%", "101%", "-5%", "%", "75 %", "0", "inherit", "session", "half", "75%%"]) {
    assert.throws(() => parseCompactAt(refused), Error, `"${refused}" is refused`);
  }
});

test("summary limit and keep recent: tokens, zero allowed", () => {
  assert.equal(parseSummaryTokens("30k"), 30000);
  assert.equal(parseSummaryTokens("0"), 0);
  assert.equal(parseKeepRecentTokens("20k"), 20000);
  for (const refused of ["none", "30%", "-1", "inherit"]) assert.throws(() => parseSummaryTokens(refused), Error, `"${refused}" is refused`);
});

test("thinking for summaries: every level and session", () => {
  for (const level of THINKING_LEVELS) assert.equal(parseSummaryThinking(level), level);
  assert.equal(parseSummaryThinking("session"), "session");
  assert.equal(parseSummaryThinking("HIGH"), "high");
  for (const refused of ["inherit", "ultra", "", "on"]) assert.throws(() => parseSummaryThinking(refused), Error, `"${refused}" is refused`);
});

test("values are shown in the pane's short forms", () => {
  assert.equal(formatCompactAt({ unit: "percent", value: 75 }), "75%");
  assert.equal(formatCompactAt({ unit: "tokens", value: 750000 }), "750k");
  assert.equal(formatCompactAt({ unit: "reserve", value: 100000 }), "window − 100k");
  assert.equal(formatCompactAt({ unit: "modelDefault", value: 750000, model: "wide-1" }), "750k (default for wide-1)");
  assert.equal(formatSummaryTokens(0), "none");
  assert.equal(formatSummaryTokens(30000), "30k tokens");
  assert.equal(formatSummaryThinking("session"), "the session's level");
  assert.equal(formatSummaryThinking("low"), "low");
  assert.equal(formatKeepRecentTokens(20000), "20k tokens");
  assert.equal(compactAtInputText({ unit: "percent", value: 75 }), "75%");
  assert.equal(compactAtInputText({ unit: "tokens", value: 750000 }), "750k");
});

test("a user layer holds only what a user can set", () => {
  assert.deepEqual(decodeOverrides({ compactAt: { unit: "tokens", value: 750000 }, summaryTokens: 0, thinkingLevel: "session", keepRecentTokens: 20000 }, "x"),
    { compactAt: { unit: "tokens", value: 750000 }, summaryTokens: 0, thinkingLevel: "session", keepRecentTokens: 20000 });
  assert.deepEqual(decodeOverrides({}, "x"), {});
  assert.deepEqual(decodeCompactAt({ unit: "reserve", value: 16384 }), { unit: "reserve", value: 16384 }, "the managed forms are values too");
  for (const refused of [
    { compactAt: { unit: "reserve", value: 100000 } }, { compactAt: { unit: "modelDefault", value: 750000, model: "m" } }, { compactAt: "75%" },
    { compactAt: { unit: "percent", value: 0 } }, { compactAt: { unit: "tokens", value: 1.5 } }, { compactAt: { unit: "tokens", value: 750000, extra: 1 } },
    { summaryTokens: -1 }, { summaryTokens: "30k" }, { thinkingLevel: "ultra" }, { keepRecentTokens: 1.5 }, { enabled: true }, [], null,
  ]) assert.throws(() => decodeOverrides(refused, "x"), Error, JSON.stringify(refused));
});

test("the command: scope, setting, value; what is wrong is refused before anything is stored", () => {
  assert.deepEqual(parseCompactionCommand(""), { kind: "status" });
  assert.deepEqual(parseCompactionCommand("  settings "), { kind: "settings" });
  assert.deepEqual(parseCompactionCommand("at 75%"), { kind: "change", scope: "session", change: { key: "compactAt", op: "set", value: { unit: "percent", value: 75 } } });
  assert.deepEqual(parseCompactionCommand("project at 750k"), { kind: "change", scope: "project", change: { key: "compactAt", op: "set", value: { unit: "tokens", value: 750000 } } });
  assert.deepEqual(parseCompactionCommand("default limit 30k"), { kind: "change", scope: "global", change: { key: "summaryTokens", op: "set", value: 30000 } });
  assert.deepEqual(parseCompactionCommand("limit 0"), { kind: "change", scope: "session", change: { key: "summaryTokens", op: "set", value: 0 } });
  assert.deepEqual(parseCompactionCommand("thinking session"), { kind: "change", scope: "session", change: { key: "thinkingLevel", op: "set", value: "session" } });
  assert.deepEqual(parseCompactionCommand("default thinking low"), { kind: "change", scope: "global", change: { key: "thinkingLevel", op: "set", value: "low" } });
  assert.deepEqual(parseCompactionCommand("keep 20k"), { kind: "change", scope: "session", change: { key: "keepRecentTokens", op: "set", value: 20000 } });
  for (const setting of ["at", "limit", "thinking", "keep"]) assert.equal(parseCompactionCommand(`project ${setting} inherit`).change.op, "inherit");
  for (const refused of ["at", "at 75% now", "limit none", "thinking ultra", "keep 20%", "recent 20k", "global at 75%", "project", "status", "at 0%"]) {
    assert.throws(() => parseCompactionCommand(refused), Error, `"${refused}" is refused`);
  }
});

test("argument completion offers the fixed words and leaves amounts to the user", () => {
  const tokens = (prefix) => (completeCompactionArguments(prefix) ?? []).map((item) => item.value);
  assert.deepEqual(tokens(""), ["settings", "at ", "limit ", "thinking ", "keep ", "project ", "default "]);
  assert.deepEqual(tokens("th"), ["thinking "]);
  assert.deepEqual(tokens("project "), ["project at ", "project limit ", "project thinking ", "project keep "]);
  assert.deepEqual(tokens("at "), ["at inherit"]);
  assert.deepEqual(tokens("keep "), ["keep inherit"]);
  assert.equal(completeCompactionArguments("at 75"), null, "a share or an amount is typed, not chosen");
  assert.deepEqual(tokens("limit "), ["limit 0", "limit inherit"]);
  assert.deepEqual(tokens("default thinking "), ["session", ...THINKING_LEVELS, "inherit"].map((word) => `default thinking ${word}`));
  assert.deepEqual(tokens("thinking x"), ["thinking xhigh"]);
  assert.equal(completeCompactionArguments("at 75% "), null);
  for (const item of completeCompactionArguments("") ?? []) assert.ok(item.description.length <= 60, item.description);
});

const sessionEntry = (id, sessionId, changes, extra = {}) => ({ type: "custom", customType: SESSION_SETTINGS_TYPE, id, parentId: null, timestamp: "2026-12-03T00:00:00.000Z",
  data: { version: 1, sessionId, changes, ...extra } });

test("the session's layer: the newest change of each field wins, inherit clears, other sessions do not count", () => {
  const entries = [
    sessionEntry("a", "s1", [{ key: "compactAt", op: "set", value: { unit: "percent", value: 60 } }, { key: "summaryTokens", op: "set", value: 10000 }]),
    sessionEntry("b", "other", [{ key: "thinkingLevel", op: "set", value: "low" }]),
    { type: "custom", customType: "someone.else", id: "c", parentId: null, timestamp: "", data: { anything: true } },
    sessionEntry("d", "s1", [{ key: "compactAt", op: "set", value: { unit: "tokens", value: 750000 } }]),
    sessionEntry("e", "s1", [{ key: "summaryTokens", op: "inherit" }]),
  ];
  assert.deepEqual(sessionOverrides(entries, "s1"), { compactAt: { unit: "tokens", value: 750000 } });
  assert.deepEqual(sessionOverrides(entries, "other"), { thinkingLevel: "low" });
  assert.deepEqual(sessionOverrides([], "s1"), {});
});

test("a session entry that cannot be read is a fault that names the entry", () => {
  for (const bad of [
    sessionEntry("bad1", "s1", [{ key: "compactAt", op: "set", value: { unit: "reserve", value: 5 } }]),
    sessionEntry("bad1", "s1", [{ key: "summaryTokens", op: "set", value: 1 }, { key: "summaryTokens", op: "inherit" }]),
    sessionEntry("bad1", "s1", [{ key: "summaryTokens", op: "set", value: 1 }], { version: 2 }),
    sessionEntry("bad1", "s1", "not a list"),
    { type: "custom", customType: SESSION_SETTINGS_TYPE, id: "bad1", parentId: null, timestamp: "", data: "text" },
  ]) assert.throws(() => sessionOverrides([bad], "s1"), /session entry bad1/);
});

test("changes: at most one per field, applied without touching other fields", () => {
  const before = { compactAt: { unit: "percent", value: 75 }, summaryTokens: 30000 };
  assert.deepEqual(applyChanges(before, [{ key: "summaryTokens", op: "inherit" }, { key: "thinkingLevel", op: "set", value: "low" }]),
    { compactAt: { unit: "percent", value: 75 }, thinkingLevel: "low" });
  assert.deepEqual(before, { compactAt: { unit: "percent", value: 75 }, summaryTokens: 30000 }, "the input is not changed");
  assert.throws(() => validateChanges([{ key: "enabled", op: "set", value: true }]));
  assert.throws(() => validateChanges([{ key: "summaryTokens", op: "set", value: 1, more: 1 }]));
  assert.throws(() => validateChanges([{ key: "summaryTokens", op: "toggle" }]));
});

test("the files: a layer is written and read back; a missing file is an empty layer; a bad one names its path", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "compaction-stores-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const store = new FileOverrideStore(join(dir, "nested", "compaction.json"), "compaction settings");
  assert.deepEqual(store.read(), {});
  store.write({ compactAt: { unit: "percent", value: 75 }, thinkingLevel: "session" });
  assert.deepEqual(JSON.parse(readFileSync(store.path, "utf8")), { version: 1, compactAt: { unit: "percent", value: 75 }, thinkingLevel: "session" });
  assert.deepEqual(store.read(), { compactAt: { unit: "percent", value: 75 }, thinkingLevel: "session" });
  assert.throws(() => store.write({ summaryTokens: -1 }));
  for (const bad of ["{", "[]", '{"version":2}', '{"version":1,"summaryTokens":"30k"}', '{"version":1,"unknown":1}', '{"summaryTokens":1}']) {
    writeFileSync(store.path, bad);
    assert.throws(() => store.read(), (error) => error.message.includes(store.path), bad);
  }
});

test("the defaults file: thresholds by model id, as Home Manager writes it", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "compaction-defaults-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const store = new FileDefaultsStore(join(dir, "compaction-defaults.json"));
  assert.deepEqual(store.read(), {}, "no file: no model has a default");
  writeFileSync(store.path, JSON.stringify({ version: 1, compactAtTokens: { "wide-1": 750000, "wide-2": 750000 } }));
  assert.deepEqual(store.read(), { "wide-1": 750000, "wide-2": 750000 });
  for (const bad of ["{", '{"version":1}', '{"version":2,"compactAtTokens":{}}', '{"version":1,"compactAtTokens":{"m":"750k"}}', '{"version":1,"compactAtTokens":{"m":0}}',
    '{"version":1,"compactAtTokens":[]}', '{"version":1,"compactAtTokens":{},"more":1}']) {
    writeFileSync(store.path, bad);
    assert.throws(() => store.read(), (error) => error.message.includes(store.path), bad);
  }
});

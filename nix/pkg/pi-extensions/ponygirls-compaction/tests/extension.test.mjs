// The registered extension against in-memory stores and a real in-memory session: commands,
// what the handler gives Pi, records, the badge and the fault state.
import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync, mkdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { visibleWidth } from "@earendil-works/pi-tui";
import { BORDER_ORDER, PLAIN_THEME, PONY_ENTER, PONY_ORDER, collectPonyEntries } from "@ponygirls/pi-ui";
import { BADGE_KEY, registerCompaction } from "../index.ts";
import { ATTEMPT_TYPE, readAttemptRecord } from "../src/records.ts";
import { FileDefaultsStore, FileOverrideStore, SESSION_SETTINGS_TYPE } from "../src/stores.ts";
import { HOME, MemoryDefaults, MemoryOverrides, eventBus, summaryWith, usage } from "./fixtures.mjs";

const BASE = { enabled: true, reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 };
const WIDE = { provider: "fixture", id: "wide-1", contextWindow: 1000000, maxTokens: 128000 };

function fixture(t, { files = false, trusted = true } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "compaction-extension-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const projects = new Map();
  const stores = files ? {
    global: new FileOverrideStore(join(dir, "agent", "compaction.json"), "compaction settings"),
    projects: (path) => new FileOverrideStore(path, "project compaction settings"),
    defaults: new FileDefaultsStore(join(dir, "agent", "compaction-defaults.json")),
  } : {
    global: new MemoryOverrides("memory:global"),
    projects: (path) => { if (!projects.has(path)) projects.set(path, new MemoryOverrides(path)); return projects.get(path); },
    defaults: new MemoryDefaults("memory:defaults"),
  };
  const manager = SessionManager.inMemory();
  const handlers = new Map(); const commands = new Map(); const widgets = []; const notifications = []; const panes = [];
  let now = Date.UTC(2026, 11, 3, 12, 0, 0);
  const state = { level: "max", base: { ...BASE }, trusted };
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    appendEntry: (type, data) => manager.appendCustomEntry(type, data), getThinkingLevel: () => state.level, events: eventBus(),
  };
  const ctx = { cwd: dir, isProjectTrusted: () => state.trusted, hasUI: false, mode: "rpc", sessionManager: manager, model: { ...WIDE }, signal: undefined,
    getContextUsage: () => ({ tokens: 412000, contextWindow: ctx.model.contextWindow, percent: 41.2 }), getCompactionSettings: () => ({ ...state.base }),
    ui: { notify: (message, level) => notifications.push({ message, level }), setWidget: (...args) => widgets.push(args),
      // The terminal's pane host: mounts what the factory returns and draws it once.
      custom: async (factory) => { panes.push((await factory({ terminal: { rows: 60 }, requestRender() {} }, PLAIN_THEME, { matches: () => false }, () => {})).render(120)); },
      input: async () => undefined } };
  registerCompaction(pi, { stores, clock: () => now, timeZone: "UTC", home: HOME });
  const emit = (name, event = {}) => handlers.get(name)({ type: name, ...event }, ctx);
  const settings = (model = ctx.model, base = state.base) => emit("compaction_settings", { base: { ...base }, settings: { ...base }, model });
  const command = (args) => commands.get("compaction").handler(args, ctx);
  const records = () => manager.getBranch().filter((entry) => entry.type === "custom" && entry.customType === ATTEMPT_TYPE).map((entry) => entry.data);
  const badge = () => {
    const last = widgets.at(-1);
    if (last === undefined || last[1] === undefined) return null;
    return last[1](null, PLAIN_THEME).render(80)[0];
  };
  const before = (reason, preparation = {}) => emit("session_before_compact", { reason, willRetry: false, branchEntries: [], signal: new AbortController().signal,
    preparation: { tokensBefore: 781000, isSplitTurn: false, messagesToSummarize: [], turnPrefixMessages: [], firstKeptEntryId: "kept",
      settings: { enabled: true, reserveTokens: 250000, keepRecentTokens: 20000, summaryTokens: 30000 }, ...preparation } });
  /** Pi stores the compaction, then tells the extensions. */
  const succeed = (reason, modelChars, listChars, extra = {}) => {
    const { summary, details } = summaryWith(modelChars, listChars);
    const id = manager.appendCompaction(summary, "kept", 781000, details, false, usage({ tokensIn: 781000, output: 66404, reasoning: 25377, cost: 8.9 }));
    return emit("session_compact", { compactionEntry: manager.getEntry(id), fromExtension: false, reason, willRetry: false, lengthRetries: 0, ...extra });
  };
  const fail = (reason, extra = {}) => emit("session_compact_failed", { reason, aborted: false, willRetry: false, fromExtension: false, ...extra });
  /** A left click on the badge in the terminal UI: the status pane opens with content read at that moment. */
  const clickBadge = async () => {
    ctx.mode = "tui"; ctx.hasUI = true;
    const result = widgets.at(-1)[1](null, PLAIN_THEME).handleMouse({ type: "click", button: "left" });
    await Promise.resolve();
    return result;
  };
  return { dir, stores, manager, handlers, commands, widgets, notifications, panes, clickBadge, ctx, state, pi, emit, settings, command, records, badge, before, succeed, fail,
    advance: (ms) => { now += ms; }, now: () => now };
}

test("registration: one command with a description and completion, and the events it listens to", (t) => {
  const f = fixture(t);
  assert.deepEqual([...f.commands.keys()], ["compaction"]);
  const command = f.commands.get("compaction");
  assert.ok(command.description.length <= 60 && !/[<>|\[\]]/.test(command.description), "what it is for, no syntax");
  assert.deepEqual(command.getArgumentCompletions("se").map((item) => item.value), ["settings"]);
  assert.deepEqual([...f.handlers.keys()].sort(), ["compaction_settings", "model_select", "session_before_compact", "session_compact", "session_compact_failed", "session_shutdown", "session_start", "session_tree"]);
});

test("the handler gives Pi only what a layer above settings.json decides", async (t) => {
  const f = fixture(t); f.emit("session_start");
  assert.equal(f.settings(), undefined, "nothing set: settings.json stays in force");
  await f.command("at 75%");
  assert.deepEqual(f.settings(), { reserveTokens: 250000 });
  assert.deepEqual(f.settings({ ...WIDE, contextWindow: 272000 }), { reserveTokens: 68000 }, "the share follows the model of the event");
  await f.command("limit 10k"); await f.command("thinking low");
  assert.deepEqual(f.settings(), { reserveTokens: 250000, summaryTokens: 10000, thinkingLevel: "low" });
  await f.command("thinking session");
  assert.deepEqual(f.settings(), { reserveTokens: 250000, summaryTokens: 10000 });
  assert.deepEqual(f.settings(f.ctx.model, { ...BASE, thinkingLevel: "low" }), { reserveTokens: 250000, summaryTokens: 10000, thinkingLevel: "max" },
    "settings.json sets a level: the session's current level is given");
  await f.command("at inherit"); await f.command("limit inherit"); await f.command("thinking inherit");
  assert.equal(f.settings(), undefined);
  assert.equal(f.manager.getEntries().filter((entry) => entry.type === "custom" && entry.customType === SESSION_SETTINGS_TYPE).length, 7, "one session entry per command");
  assert.equal(f.notifications.some((item) => item.level === "error"), false);
});

test("commands store the value in the named scope and say what is now in force", async (t) => {
  const f = fixture(t); f.emit("session_start");
  await f.command("default limit 20k");
  assert.deepEqual(f.stores.global.value, { summaryTokens: 20000 });
  assert.deepEqual(f.notifications.at(-1), { message: "Summary limit: 20k tokens (80k characters) · global", level: "info" });
  await f.command("project at 60%");
  assert.deepEqual(f.stores.projects(join(f.dir, ".pi", "compaction.json")).value, { compactAt: { unit: "percent", value: 60 } });
  assert.equal(f.notifications.at(-1).message, "Compact at: 600k tokens (60% of the window) · project override");
  await f.command("at 750k");
  assert.equal(f.notifications.at(-1).message, "Compact at: 750k tokens · session override");
  await f.command("default at 50%");
  assert.equal(f.notifications.at(-1).message, "Compact at: 750k tokens · session override", "the session's value still decides, and the reply says so");
  assert.deepEqual(f.stores.global.value, { summaryTokens: 20000, compactAt: { unit: "percent", value: 50 } });
  await f.command("at inherit"); await f.command("project at inherit");
  assert.equal(f.notifications.at(-1).message, "Compact at: 500k tokens (50% of the window) · global");
  await f.command("default at inherit"); await f.command("default limit inherit");
  assert.equal(f.notifications.at(-1).message, "Summary limit: 30k tokens (120k characters) · settings.json");
  assert.deepEqual(f.stores.global.value, {});
});

test("a token value the model's window cannot hold is stored, and the reply says it is passed over", async (t) => {
  const f = fixture(t); f.ctx.model = { ...WIDE, id: "narrow", contextWindow: 272000 }; f.emit("session_start");
  await f.command("at 750k");
  assert.equal(f.notifications.at(-1).message, "Compact at: 172k tokens (window − 100k) · settings.json · 750k (session override) passed over: the window of 272k cannot hold it");
  assert.equal(f.settings(), undefined, "settings.json decides for this model");
  assert.deepEqual(f.settings(WIDE), { reserveTokens: 250000 }, "and the stored value applies to a model that can hold it");
});

test("a wrong command changes nothing and shows the usage; a project value needs a trusted project", async (t) => {
  const f = fixture(t, { trusted: false }); f.emit("session_start");
  for (const wrong of ["at", "limit lots", "thinking ultra", "keep lots", "recent 20k", "at 75% now"]) {
    await f.command(wrong);
    assert.equal(f.notifications.at(-1).level, "warning");
    assert.match(f.notifications.at(-1).message, /Usage: \/compaction/);
  }
  await f.command("project limit 5k");
  assert.deepEqual(f.notifications.at(-1), { message: "Compaction: Project settings require a trusted project", level: "error" });
  assert.equal(f.manager.getEntries().length, 0);
  assert.equal(f.settings(), undefined);
});

test("the defaults file gives its model a threshold; other models keep settings.json", async (t) => {
  const f = fixture(t); f.stores.defaults.value = { "wide-1": 750000 }; f.emit("session_start");
  assert.deepEqual(f.settings(), { reserveTokens: 250000 });
  assert.equal(f.settings({ ...WIDE, id: "wide-2" }), undefined);
  assert.equal(f.settings({ ...WIDE, contextWindow: 200000 }), undefined, "the same id behind a window that cannot hold it");
  await f.command("");
  assert.match(f.notifications.at(-1).message, /^Compact at: 750k tokens · default for wide-1$/m);
});

test("without a terminal UI the status is text: state, facts, attempts and settings in force", async (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("threshold"); f.advance(624000); f.succeed("threshold", 83000, 11100);
  f.advance(8040000);
  await f.command("");
  const { message, level } = f.notifications.at(-1);
  assert.equal(level, "info");
  assert.match(message, /^Compaction: ok · next at 900k\nState: ok · last 2h 14m ago · 1 on this branch\nContext: 412k \/ 1M tokens · compacts at 900k\n/);
  assert.match(message, /^Last: threshold · 10m24s · 781k in → 66\.4k out \(25\.4k thinking\) · \$8\.90$/m);
  assert.match(message, /^Summary: model text 83k of 120k characters · file lists 11\.1k · 52% of the model's output limit$/m);
  assert.ok(message.split("\n").includes("1  3 Dec 12:10  threshold  ok      781k  66.4k     25.4k    94.1k  10m24s  $8.90"), message);
  assert.match(message, /^Settings in force: compact at 900k \(settings\.json\), summary limit 30k tokens \(settings\.json\)/m);
});

test("a success leaves one record that names Pi's entry and holds sizes, not text", (t) => {
  const f = fixture(t); f.emit("session_start");
  assert.equal(f.before("manual", { isSplitTurn: true }), undefined, "nothing is returned from session_before_compact");
  f.advance(90000);
  assert.equal(f.succeed("manual", 5000, 300, { lengthRetries: 1 }), undefined);
  const entry = f.manager.getBranch().find((item) => item.type === "compaction");
  assert.deepEqual(f.records(), [{
    version: 1, startedAt: f.now() - 90000, endedAt: f.now(), trigger: "manual", outcome: "ok", stopReason: null, lengthRetries: 1,
    usage: { input: 1000, output: 66404, cacheRead: 700000, cacheWrite: 80000, reasoning: 25377, cost: 8.9 }, tokensBefore: 781000,
    model: WIDE, thinkingLevel: "max", settings: { reserveTokens: 250000, keepRecentTokens: 20000, summaryTokens: 30000, thinkingLevel: null }, splitTurn: true,
    summary: { modelChars: 5000, listChars: 300 }, resumeAtTokens: null, error: null, compactionEntryId: entry.id, fromExtension: false,
  }]);
  assert.notEqual(readAttemptRecord(f.records()[0]), null);
  assert.ok(JSON.stringify(f.records()).length < 1000, "numbers and names only");
  assert.equal(JSON.stringify(f.records()).includes("mmmm"), false, "no summary text");
});

test("a success is recorded for the newest compaction entry of the branch, not for the event's entry when an older one has the same summary", (t) => {
  const f = fixture(t); f.emit("session_start");
  const { summary, details } = summaryWith(400, 0);
  const first = f.manager.appendCompaction(summary, "kept", 22040, details, false, usage({ tokensIn: 122000, output: 500, cost: 1 }));
  const second = f.manager.appendCompaction(summary, "kept", 13040, details, false, usage({ tokensIn: 113000, output: 400, cost: 0.5 }));
  f.before("manual", { tokensBefore: 13040 }); f.advance(7000);
  // As Pi does: the event carries the first entry whose summary equals the new one.
  f.emit("session_compact", { compactionEntry: f.manager.getEntry(first), fromExtension: false, reason: "manual", willRetry: false, lengthRetries: 0 });
  const [record] = f.records();
  assert.deepEqual([record.compactionEntryId, record.tokensBefore, record.usage.output, record.usage.cost, record.endedAt - record.startedAt], [second, 13040, 400, 0.5, 7000]);
  assert.equal(f.notifications.some((item) => item.level === "error"), false);
});

test("a success event whose entry is not what the branch holds newest is not guessed at: a warning and no record", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const stranger = { type: "compaction", id: "stranger", parentId: null, timestamp: new Date(f.now()).toISOString(), summary: "another summary", firstKeptEntryId: "kept", tokensBefore: 5 };
  // No compaction entry on the branch at all.
  f.before("threshold"); f.emit("session_compact", { compactionEntry: stranger, fromExtension: false, reason: "threshold", willRetry: false, lengthRetries: 0 });
  assert.deepEqual(f.records(), []);
  assert.deepEqual(f.notifications.at(-1), { level: "error",
    message: "Compaction: attempt not recorded: the compaction entry of the success event (stranger) is not the newest on the branch (none) and their summaries differ" });
  // A newest entry with another summary text.
  const { summary, details } = summaryWith(400, 0);
  const newest = f.manager.appendCompaction(summary, "kept", 13040, details, false, usage({ tokensIn: 113000, output: 400, cost: 0.5 }));
  f.before("threshold", { tokensBefore: 13040 }); f.emit("session_compact", { compactionEntry: stranger, fromExtension: false, reason: "threshold", willRetry: false, lengthRetries: 0 });
  assert.deepEqual(f.records(), []);
  assert.equal(f.notifications.at(-1).message, `Compaction: attempt not recorded: the compaction entry of the success event (stranger) is not the newest on the branch (${newest}) and their summaries differ`);
  // The beginning is used up: a later failure with no beginning of its own stays no attempt.
  f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "error" });
  assert.deepEqual(f.records(), []);
  assert.equal(f.badge(), null);
  await f.command("");
  assert.match(f.notifications.at(-1).message, /^Last: 113k in → 400 out · \$0\.50 · trigger and duration not recorded$/m, "the compaction is still shown, from Pi's entry");
});

test("the summary's thinking level in force is the one of the settings, else the session's", (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("threshold", { settings: { enabled: true, reserveTokens: 16384, keepRecentTokens: 20000, thinkingLevel: "low" } }); f.succeed("threshold", 10, 0);
  f.state.level = "high"; f.before("threshold"); f.succeed("threshold", 10, 0);
  assert.deepEqual(f.records().map((record) => [record.thinkingLevel, record.settings.thinkingLevel, record.settings.summaryTokens]), [["low", "low", 0], ["high", null, 30000]]);
});

test("the badge: absent when all is well, shown after a failed automatic attempt, gone after a success", (t) => {
  const f = fixture(t); f.emit("session_start");
  assert.deepEqual(f.widgets, [[BADGE_KEY, undefined]]);
  f.before("threshold"); f.advance(1446000);
  f.fail("threshold", { errorMessage: "Auto-compaction failed: Summarization failed: generation hit the token cap and the summary is incomplete", stopReason: "length",
    usage: usage({ tokensIn: 1560000, output: 189000, reasoning: 36000, cost: 20.05 }), resumeAtTokens: 928000 });
  assert.equal(f.badge(), " 🗜️ failed ");
  assert.deepEqual(f.widgets.at(-1)[2], { placement: "borderBottomLeft", order: BORDER_ORDER.compaction });
  const widget = f.widgets.at(-1)[1](null, PLAIN_THEME);
  assert.equal(widget.renderCompact(10), "🗜️!");
  assert.ok(visibleWidth(widget.render(8)[0]) <= 8);
  const [record] = f.records();
  assert.deepEqual([record.outcome, record.stopReason, record.lengthRetries, record.resumeAtTokens, record.summary, record.compactionEntryId, record.tokensBefore, record.startedAt],
    ["failed", "length", null, 928000, null, null, 781000, f.now() - 1446000]);
  assert.equal(record.error, "Auto-compaction failed: Summarization failed: generation hit the token cap and the summary is incomplete");
  assert.deepEqual(record.usage, { input: 1000, output: 189000, cacheRead: 1479000, cacheWrite: 80000, reasoning: 36000, cost: 20.05 });

  f.before("manual"); f.fail("manual", { errorMessage: "Compaction failed: 400", stopReason: "error" });
  assert.equal(f.badge(), " 🗜️ failed ", "a failed /compact does not end it");
  const shown = f.widgets.length;
  f.before("manual"); f.succeed("manual", 100, 0);
  assert.equal(f.badge(), null, "any stored compaction ends it");
  assert.equal(f.widgets.length, shown + 1);
  assert.deepEqual(f.records().map((item) => [item.trigger, item.outcome]), [["threshold", "failed"], ["manual", "failed"], ["manual", "ok"]]);
});

test("an aborted attempt that began leaves one record marked aborted and no badge", (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("threshold"); f.advance(4000); f.fail("threshold", { aborted: true });
  assert.deepEqual(f.records().map((record) => [record.outcome, record.startedAt, record.tokensBefore, record.error]), [["aborted", f.now() - 4000, 781000, null]]);
  assert.equal(f.badge(), null);
  assert.deepEqual(f.widgets, [[BADGE_KEY, undefined]], "the badge was never shown");
});

// The events are given to the extension's handlers here; tests/host.test.mjs drives the same cases through Pi.
test("a failure with no beginning is no attempt: no record, the counts and the badge as they were", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const refusals = () => {
    f.fail("manual", { errorMessage: "Compaction failed: Nothing to compact (session too small)" });
    f.fail("overflow", { errorMessage: "Context overflow recovery failed after one compact-and-retry attempt. Try reducing context or switching to a larger-context model." });
    f.fail("threshold", { aborted: true });
    f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "error" });
  };
  refusals();
  assert.deepEqual(f.records(), []);
  assert.deepEqual(f.widgets, [[BADGE_KEY, undefined]], "no badge at any time");

  f.before("threshold"); f.succeed("threshold", 100, 0);
  refusals();
  // A beginning for one trigger is not the beginning of a failure of another.
  f.before("manual"); f.fail("overflow", { errorMessage: "Context overflow recovery failed after one compact-and-retry attempt." });
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome]), [["threshold", "ok"]]);
  assert.equal(f.badge(), null, "the last compaction attempt succeeded");
  await f.command("");
  assert.match(f.notifications.at(-1).message, /^Compaction: ok · next at 900k\nState: ok · last just now · 1 on this branch$/m);
  assert.match(f.notifications.at(-1).message, /^Branch: 1 compaction$/m);

  f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: y", stopReason: "length", resumeAtTokens: 928000 });
  assert.equal(f.badge(), " 🗜️ failed ");
  const shown = f.widgets.length;
  refusals();
  assert.equal(f.widgets.length, shown, "a refusal does not touch a badge that is shown either");
  assert.deepEqual(f.records().map((record) => record.outcome), ["ok", "failed"]);
});

test("the resume size of a threshold failure is taken from its event, with or without a beginning", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const next = async () => { await f.command(""); return /^Next: (.*)$/m.exec(f.notifications.at(-1).message)?.[1] ?? null; };
  f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "length", resumeAtTokens: 928000 });
  f.fail("threshold", { errorMessage: "Auto-compaction failed: y", stopReason: "length", resumeAtTokens: 950000 });
  assert.equal(await next(), "automatic attempt when the context reaches 950k · /compact tries now");
  assert.equal(f.records().length, 1);
});

test("the back-off size is kept in memory only: shown after the failure, dropped on a model change, a branch change and a new session", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const next = async () => { await f.command(""); return /^Next: (.*)$/m.exec(f.notifications.at(-1).message)?.[1] ?? null; };
  const failThreshold = () => { f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "length", resumeAtTokens: 928000 }); };
  failThreshold();
  assert.equal(await next(), "automatic attempt when the context reaches 928k · /compact tries now");
  f.before("manual"); f.fail("manual", { aborted: true });
  assert.equal(await next(), "automatic attempt when the context reaches 928k · /compact tries now", "an aborted /compact does not end Pi's back-off");
  f.emit("model_select", { model: WIDE, previousModel: WIDE, source: "set" });
  assert.equal(await next(), null);
  failThreshold(); f.emit("session_tree", { newLeafId: null, oldLeafId: null });
  assert.equal(await next(), null);
  failThreshold(); f.emit("session_start", { reason: "reload" });
  assert.equal(await next(), null, "not shown after a restart");
  assert.equal(f.badge(), " 🗜️ failed ", "while the badge and the state come from the records");
  assert.match(f.notifications.at(-1).message, /^State: last automatic attempt failed · cut off at the output limit, retried once · just now$/m);
  failThreshold(); f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: y", stopReason: "error" });
  assert.equal(await next(), null, "a failure for which Pi started no back-off");
});

test("a stored value that cannot be read is a fault: nothing is given to Pi, the badge and the status name the file", async (t) => {
  const f = fixture(t, { files: true }); f.emit("session_start");
  await f.command("default at 75%");
  assert.deepEqual(f.settings(), { reserveTokens: 250000 });
  writeFileSync(f.stores.global.path, '{"version":1,"compactAt":"75%"}');
  assert.equal(f.settings(), undefined, "the handler returns nothing");
  assert.equal(f.badge(), " 🗜️ settings fault ");
  const errors = () => f.notifications.filter((item) => item.level === "error");
  assert.equal(errors().length, 1);
  assert.ok(errors()[0].message.includes(f.stores.global.path), errors()[0].message);
  assert.equal(f.settings(), undefined); assert.equal(f.settings(), undefined);
  assert.equal(errors().length, 1, "said once, not at every threshold check");
  await f.command("");
  assert.match(f.notifications.at(-1).message, /^Compaction: attention · settings fault\nState: settings fault: nothing given to Pi · Invalid compaction settings in /);
  assert.ok(f.notifications.at(-1).message.includes(f.stores.global.path));
  await f.command("limit 5k");
  assert.equal(f.settings(), undefined, "a valid session value does not hide the fault");
  writeFileSync(f.stores.global.path, '{"version":1}');
  assert.deepEqual(f.settings(), { summaryTokens: 5000 });
  assert.equal(f.badge(), null, "repaired: the badge goes at the next resolution");

  writeFileSync(f.stores.defaults.path, '{"version":1,"compactAtTokens":{"wide-1":"750k"}}');
  assert.equal(f.settings(), undefined);
  assert.ok(errors().at(-1).message.includes(f.stores.defaults.path));
  rmSync(f.stores.defaults.path);
  mkdirSync(join(f.dir, ".pi"), { recursive: true }); writeFileSync(join(f.dir, ".pi", "compaction.json"), "{");
  assert.equal(f.settings(), undefined);
  assert.ok(errors().at(-1).message.includes(join(f.dir, ".pi", "compaction.json")));
  f.state.trusted = false;
  assert.deepEqual(f.settings(), { summaryTokens: 5000 }, "an untrusted project's file is not read, so it cannot be a fault");
});

test("a session entry that cannot be read is a fault that names the entry, and ends once newer entries decide every field", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const id = f.manager.appendCustomEntry(SESSION_SETTINGS_TYPE, { version: 1, sessionId: f.manager.getSessionId(), changes: [{ key: "summaryTokens", op: "set", value: "30k" }] });
  assert.equal(f.settings(), undefined);
  assert.equal(f.badge(), " 🗜️ settings fault ");
  assert.match(f.notifications.at(-1).message, new RegExp(`session entry ${id}`));
  assert.match(f.notifications.at(-1).message, /setting or inheriting at, limit, thinking and keep in this session passes the entry over/);
  for (const command of ["at 75%", "limit inherit", "thinking inherit"]) {
    await f.command(command);
    assert.equal(f.notifications.at(-1).level, "warning");
    assert.match(f.notifications.at(-1).message, new RegExp(`^Compaction: the change is stored, the settings fault remains: .*session entry ${id}`));
    assert.equal(f.settings(), undefined);
    assert.equal(f.badge(), " 🗜️ settings fault ");
  }
  await f.command("keep inherit");
  assert.deepEqual(f.notifications.at(-1), { message: "Keep recent: 20k tokens · default", level: "info" });
  assert.equal(f.badge(), null);
  assert.deepEqual(f.settings(), { reserveTokens: 250000 }, "the values stored while the fault lasted are in force");
});

test("keep recent has a command like the other three fields", async (t) => {
  const f = fixture(t); f.emit("session_start");
  await f.command("keep 30k");
  assert.deepEqual(f.notifications.at(-1), { message: "Keep recent: 30k tokens · session override", level: "info" });
  assert.deepEqual(f.settings(), { keepRecentTokens: 30000 });
  await f.command("default keep 5k"); await f.command("keep inherit");
  assert.deepEqual(f.stores.global.value, { keepRecentTokens: 5000 });
  assert.deepEqual(f.settings(), { keepRecentTokens: 5000 });
});

test("the badge follows every reading of the settings: a click on it after the repair removes it", async (t) => {
  const f = fixture(t, { files: true }); f.emit("session_start");
  mkdirSync(join(f.dir, "agent"), { recursive: true });
  writeFileSync(f.stores.global.path, '{"version":1,"compactAt":"75%"}');
  assert.equal(f.settings(), undefined);
  assert.equal(f.badge(), " 🗜️ settings fault ");
  writeFileSync(f.stores.global.path, '{"version":1}');
  // No threshold check and no command in between: the pane's own reading of the layers sees the repair.
  assert.deepEqual(await f.clickBadge(), { handled: true });
  assert.equal(f.panes.length, 1);
  assert.ok(f.panes[0][0].endsWith(" ok · next at 900k ──"), f.panes[0][0]);
  assert.equal(f.badge(), null, "the badge went with the fault");
  const shown = f.widgets.length;
  assert.equal(f.settings(), undefined); assert.equal(f.settings(), undefined);
  assert.equal(f.widgets.length, shown, "and later checks have nothing to publish");
});

test("the badge follows every reading of the settings: a fault first seen by a pane replaces the failed label", async (t) => {
  const f = fixture(t, { files: true }); f.emit("session_start");
  f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "error" });
  assert.equal(f.badge(), " 🗜️ failed ");
  mkdirSync(join(f.dir, "agent"), { recursive: true }); writeFileSync(f.stores.global.path, "{");
  await f.clickBadge();
  assert.ok(f.panes[0][0].endsWith(" attention · settings fault ──"), f.panes[0][0]);
  assert.equal(f.badge(), " 🗜️ settings fault ");
  rmSync(f.stores.global.path);
  await f.clickBadge();
  assert.ok(f.panes[1][0].endsWith(" attention · last attempt failed ──"), f.panes[1][0]);
  assert.equal(f.badge(), " 🗜️ failed ", "the failed attempt is still the last automatic one");
});

test("the badge follows every reading of the settings: a fault first seen when the settings pane opens", async (t) => {
  const f = fixture(t, { files: true }); f.emit("session_start");
  f.ctx.mode = "tui"; f.ctx.hasUI = true;
  await f.command("settings");
  assert.equal(f.panes.length, 1, "the settings pane opened");
  assert.ok(f.panes[0].some((line) => line.includes("Compact at")));
  assert.equal(f.badge(), null);
  mkdirSync(join(f.dir, "agent"), { recursive: true }); writeFileSync(f.stores.global.path, '{"version":3}');
  await f.command("settings");
  assert.equal(f.panes.length, 1, "no pane under a fault");
  assert.equal(f.badge(), " 🗜️ settings fault ");
  assert.ok(f.notifications.some((item) => item.level === "error" && item.message.includes(f.stores.global.path)));
});

test("in the terminal UI the command opens the status pane instead of printing it", async (t) => {
  const f = fixture(t); f.emit("session_start");
  f.ctx.mode = "tui"; f.ctx.hasUI = true;
  await f.command("");
  assert.equal(f.notifications.length, 0);
  assert.deepEqual(f.panes[0].slice(0, 2), [`── Compaction ${"─".repeat(85)} ok · next at 900k ──`, "  State          ok · no compaction on this branch yet · /compact starts one"]);
});

test("Pi's error text is cut at 300 characters before it is stored", (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("manual"); f.fail("manual", { errorMessage: `Compaction failed: ${"x".repeat(500)}`, stopReason: "error" });
  const [record] = f.records();
  assert.equal(record.error.length, 300);
  assert.ok(record.error.startsWith("Compaction failed: xxx") && record.error.endsWith("…"));
});

test("a stored compaction ends the back-off: a later failure of another kind shows no size to wait for", async (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("threshold"); f.fail("threshold", { errorMessage: "Auto-compaction failed: x", stopReason: "length", resumeAtTokens: 928000 });
  f.before("manual"); f.succeed("manual", 100, 0);
  f.before("overflow"); f.fail("overflow", { errorMessage: "Context overflow recovery failed: y", stopReason: "error" });
  await f.command("");
  const text = f.notifications.at(-1).message;
  assert.match(text, /^State: last automatic attempt failed · Context overflow recovery failed: y · just now$/m);
  assert.doesNotMatch(text, /^Next: /m);
});

test("a summary another extension supplied: recorded as such, all of it the supplied text, its share a bound", async (t) => {
  const f = fixture(t); f.emit("session_start");
  const { summary, details } = summaryWith(5000, 300);
  const id = f.manager.appendCompaction(summary, "kept", 781000, details, true, usage({ tokensIn: 781000, output: 66404, cost: 8.9 }));
  f.before("threshold");
  f.emit("session_compact", { compactionEntry: f.manager.getEntry(id), fromExtension: true, reason: "threshold", willRetry: false, lengthRetries: 0 });
  const [record] = f.records();
  assert.deepEqual([record.fromExtension, record.outcome, record.summary], [true, "ok", { modelChars: 5300, listChars: 0 }]);
  await f.command("");
  assert.match(f.notifications.at(-1).message, /^Summary: model text 5\.3k of 120k characters · at most 52% of the model's output limit in one request$/m);
});

test("the files on disk: the global file under the agent directory, the project's under .pi", async (t) => {
  const f = fixture(t, { files: true }); f.emit("session_start");
  await f.command("default thinking low"); await f.command("project limit 0");
  assert.deepEqual(JSON.parse(readFileSync(join(f.dir, "agent", "compaction.json"), "utf8")), { version: 1, thinkingLevel: "low" });
  assert.deepEqual(JSON.parse(readFileSync(join(f.dir, ".pi", "compaction.json"), "utf8")), { version: 1, summaryTokens: 0 });
  assert.deepEqual(f.settings(), { summaryTokens: 0, thinkingLevel: "low" });
});

test("the /pony overview is offered one entry: the state of the status pane, and status and settings by this extension's command", async (t) => {
  const f = fixture(t);
  const entries = collectPonyEntries(f.pi.events);
  assert.deepEqual(entries.map(({ id, title, glyph, order, actions }) => ({ id, title, glyph, order, actions })), [{
    id: "compaction", title: "Compaction", glyph: "🗜️", order: PONY_ORDER.compaction,
    actions: [{ key: PONY_ENTER, label: "status", command: "compaction" }, { key: "s", label: "settings", command: "compaction settings" }],
  }]);
  for (const action of entries[0].actions) assert.ok(f.commands.has(action.command.split(" ")[0]), `${action.command} is a registered command`);

  assert.deepEqual(entries[0].summary(f.ctx), { state: { text: "ok · next at 900k", state: "ok" }, facts: [[
    { label: "State", value: [{ text: "ok", state: "ok" }, { text: "no compaction on this branch yet" }, { text: "/compact starts one" }] },
    { label: "Context", value: [{ text: "412k / 1M tokens" }, { text: "compacts at 900k" }] },
  ]] });

  // What the status pane reports is what the overview reports: here a failed automatic attempt and Pi's back-off.
  f.before("threshold"); f.fail("threshold", { errorMessage: "400 invalid request", resumeAtTokens: 928000 });
  const failing = entries[0].summary(f.ctx);
  assert.deepEqual(failing.state, { text: "attention · last attempt failed", state: "attention" });
  assert.deepEqual(failing.facts[0].map((fact) => fact.label), ["State", "Next", "Context"]);
});

test("a status reads the journal, the branch and pi's usage once per state of the session and model, as the /pony overview needs every second", async (t) => {
  const f = fixture(t);
  const [entry] = collectPonyEntries(f.pi.events);
  const reads = { entries: 0, branch: 0, usage: 0 };
  for (const name of ["getEntries", "getBranch"]) {
    const original = f.manager[name].bind(f.manager);
    f.manager[name] = (...args) => { reads[name === "getEntries" ? "entries" : "branch"]++; return original(...args); };
  }
  f.ctx.getContextUsage = () => { reads.usage++; return { tokens: 412000 + reads.usage, contextWindow: f.ctx.model.contextWindow, percent: 41.2 }; };
  const context = () => entry.summary(f.ctx).facts[0].find((fact) => fact.label === "Context").value[0].text;

  assert.equal(context(), "412k / 1M tokens");
  for (let i = 0; i < 20; i++) entry.summary(f.ctx);
  assert.deepEqual(reads, { entries: 1, branch: 1, usage: 1 }, "twenty more readings of the same session");

  // A session setting is an entry: the layer, the statistics and the usage are read again, and the new value counts.
  await f.command("at 500k");
  const afterCommand = { ...reads };
  assert.deepEqual(entry.summary(f.ctx).state, { text: "ok · next at 500k", state: "ok" });
  entry.summary(f.ctx);
  assert.deepEqual(reads, afterCommand, "the command read the new state; the readings after it derive nothing");

  f.ctx.model = { ...f.ctx.model };
  entry.summary(f.ctx);
  assert.deepEqual([reads.branch, reads.usage], [afterCommand.branch + 1, afterCommand.usage + 1], "another model: its window decides the usage");
  assert.equal(reads.entries, afterCommand.entries, "the session's layer does not depend on the model");
});

test("shutdown removes the badge", (t) => {
  const f = fixture(t); f.emit("session_start");
  f.before("overflow"); f.fail("overflow", { errorMessage: "Context overflow recovery failed: x", stopReason: "error" });
  assert.equal(f.badge(), " 🗜️ failed ");
  f.emit("session_shutdown", { reason: "quit" });
  assert.deepEqual(f.widgets.at(-1), [BADGE_KEY, undefined]);
});

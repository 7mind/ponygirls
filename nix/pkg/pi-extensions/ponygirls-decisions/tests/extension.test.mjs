import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { registerDecisions } from "../index.ts";
import { SqliteDecisionStore } from "../src/store.ts";
import { visibleWidth } from "@earendil-works/pi-tui";

function fixture(t) {
  const preferences = { path: "memory:decisions", value: { enabled: true }, failure: null, inherited: false,
    readOverrides() { const value = this.read(); return this.inherited ? {} : value; },
    writeOverrides(value) { this.value = { enabled: value.enabled === undefined ? true : value.enabled }; this.inherited = value.enabled === undefined; },
    read() { if (this.failure !== null) throw new Error(this.failure); return { ...this.value }; },
    write(value) { this.value = { ...value }; this.inherited = false; } };
  const entries = [];
  const dir = mkdtempSync(join(tmpdir(), "decisions-extension-"));
  const path = join(dir, "decisions", "questions.sqlite");
  const handlers = new Map();
  const commands = new Map();
  const shortcuts = new Map();
  const widgets = [];
  const messages = [];
  const notifications = [];
  let tool;
  let active = ["bash"];
  let tick;
  let watching = false;
  let unavailable = false;
  let projectFailure = false;
  const reads = { list: 0, journal: 0 };
  const pi = {
    on: (name, fn) => handlers.set(name, fn),
    registerTool: (value) => { tool = value; if (value.exposure === undefined || value.exposure === "direct") active = [...new Set([...active, value.name])]; },
    getActiveTools: () => active,
    setActiveTools: (value) => { active = value; },
    appendEntry: (customType, data) => entries.push({ type: "custom", customType, data }),
    registerMessageRenderer() {},
    registerShortcut: (key, value) => shortcuts.set(key, value),
    registerCommand: (name, value) => commands.set(name, value),
    enqueueMessage: (message, options) => { messages.push({ message, options }); },
  };
  const ctx = {
    cwd: dir, isProjectTrusted: () => false, mode: "rpc", hasUI: true, isIdle: () => true,
    // As in pi, every appended entry moves the leaf and getEntries() hands out the whole journal.
    sessionManager: { getSessionId: () => "origin", getBranch: () => entries, getLeafId: () => (entries.length === 0 ? null : `entry-${entries.length}`),
      getEntries: () => { reads.journal++; return entries; } },
    ui: {
      notify: (message, level) => notifications.push({ message, level }),
      setWidget: (...args) => widgets.push(args),
    },
  };
  registerDecisions(pi, { preferences, databasePath: path, openStore: (file) => {
    const store = new SqliteDecisionStore(file);
    const list = store.list.bind(store);
    const get = store.get.bind(store);
    const generation = store.generation.bind(store);
    store.get = (project, id) => {
      if (unavailable) throw new Error("test storage unavailable");
      return get(project, id);
    };
    store.list = (project) => {
      if (unavailable) throw new Error("test storage unavailable");
      reads.list++;
      return list(project);
    };
    store.generation = () => {
      if (unavailable) throw new Error("test storage unavailable");
      return generation();
    };
    return store;
  }, projectFor: () => { if (projectFailure) throw new Error("test project resolution failed"); return "project-a"; },
    watch: (refresh) => { tick = refresh; watching = true; return () => { watching = false; }; } });
  t.after(() => { handlers.get("session_shutdown")({}, ctx); rmSync(dir, { recursive: true, force: true }); });
  const start = () => handlers.get("session_start")({}, ctx);
  return { path, pi, ctx, entries, messages, widgets, notifications, preferences, shortcuts, start, tick: () => tick(), watching: () => watching,
    reads: () => ({ ...reads }),
    setActive: (value) => { active = value; },
    active: () => active, tool: () => tool, completions: (prefix) => commands.get("decisions").getArgumentCompletions(prefix),
    setUnavailable: (value) => { unavailable = value; }, failProject: () => { projectFailure = true; },
    call: async (params, id) => {
      const result = await tool.execute(id, params, undefined, () => {}, ctx);
      entries.push({ type: "message", message: { role: "toolResult", toolName: "decisions", content: result.content, details: result.details, isError: result.isError } });
      return result;
    },
    command: (text) => commands.get("decisions").handler(text, ctx), handlers };
}

test("index insertion is durable, bounded, title-free and unchanged revisions do not repeat", async (t) => {
  const f = fixture(t); f.start();
  for (let i = 0; i < 7; i++) await f.call({ action: "ask", question: `PRIVATE TITLE ${i}` }, `index-${i}`);
  const first = f.handlers.get("before_agent_start")({}, f.ctx).message;
  assert.doesNotMatch(first.content, /PRIVATE TITLE|\[this session\]/);
  assert.match(first.content, /Q1, Q2, Q3, Q4, Q5 \(\+2 more\)/);
  f.entries.push({ type: "custom_message", ...first });
  const next = f.handlers.get("before_agent_start")({}, f.ctx).message;
  assert.match(next.content, /Q6/); assert.match(next.content, /Q7/);
  assert.doesNotMatch(next.content, /Q1\b/);
  f.entries.push({ type: "custom_message", ...next });
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined);
  f.ctx.sessionManager.getBranch = () => [];
  f.start();
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined, "all-session receipts survive branch navigation and reload");
});

test("full-notice receipts outside the active branch suppress re-notification", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 approved");
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  f.ctx.sessionManager.getBranch = () => [];
  f.start(); f.tick();
  assert.equal(f.messages.length, 1);
});

test("persisted full get suppresses notifications but list does not consume an answer receipt", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "[this session] is literal question text" }, "ask");
  const external = new SqliteDecisionStore(f.path); t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, "answered", "EXACT answer");
  await f.call({ action: "list", status: "all" }, "list");
  const read = await f.call({ action: "get", id: "Q1" }, "get");
  assert.equal(read.details.question, "[this session] is literal question text", "stored question text is never silently stripped");
  f.tick(); f.start(); f.tick();
  assert.equal(f.messages.length, 0);
  external.resolve("project-a", "Q1", 2, "answered", "REVISED answer");
  await f.call({ action: "list", status: "all" }, "list-new"); f.tick();
  assert.equal(f.messages.length, 1, "list summaries are not full delivery receipts");
  assert.match(f.messages[0].message.content, /REVISED answer/);
});

test("inherited notices identify their origin separately and foreign IDs cannot suppress a current notice", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 current project answer");
  const original = { role: "custom", ...f.messages[0].message };
  f.ctx.sessionManager.getSessionId = () => "fork"; f.start();
  const inherited = f.handlers.get("context")({ messages: [original] }, f.ctx).messages;
  const foreign = { ...original, details: { ...original.details, project: "another-project" } };
  const projected = f.handlers.get("context")({ messages: [original, foreign] }, f.ctx).messages;
  assert.deepEqual({ originCorrect: inherited[0].content.includes("Origin: other session"), answers: projected.filter(m => m.content.includes("current project answer")).length }, { originCorrect: true, answers: 1 });
  assert.ok(projected.some(m => m.content.includes("verification is unavailable")));
});

test("null notification/index metadata fails closed instead of throwing and forwarding historical approval", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 HISTORICAL_APPROVAL");
  const original = { role: "custom", ...f.messages[0].message };
  const malformed = { ...original, details: null };
  const index = { role: "custom", customType: "decisions-context", details: null, content: "HISTORICAL_APPROVAL" };
  f.setUnavailable(true);
  const projected = f.handlers.get("context")({ messages: [original, malformed, index] }, f.ctx).messages;
  assert.ok(projected.every(m => !m.content.includes("HISTORICAL_APPROVAL")));
  assert.ok(projected.some(m => m.content.includes("verification is unavailable")));
});

test("automatic index projection is scoped to the project and recipient session", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Current" }, "ask");
  const current = { role: "custom", ...f.handlers.get("before_agent_start")({}, f.ctx).message };
  const foreign = { ...current, details: { ...current.details, project: "foreign-project" } };
  const parent = { ...current, details: { ...current.details, recipientSessionId: "parent-session" } };
  const input = [foreign, parent, current];
  assert.deepEqual(f.handlers.get("context")({ messages: input }, f.ctx).messages, [current]);
  assert.equal(input.length, 3, "raw inherited transcript is not mutated");
});

test("historical answer revisions do not replay identical current answers", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 OLD");
  await f.command("answer Q1 NEW");
  const messages = f.messages.map(({ message }) => ({ role: "custom", ...message }));
  const projected = f.handlers.get("context")({ messages }, f.ctx).messages;
  assert.equal(projected.filter((m) => m.content.includes("NEW")).length, 1);
  assert.ok(projected.every((m) => !m.content.includes("OLD")));
});

test('trusted project and session controls preserve the manual inbox and inherited global preference', async t => {
  const f = fixture(t); f.ctx.isProjectTrusted = () => true; f.start();
  const question = await f.call({ action: 'ask', question: 'Retained question' }, 'ask');
  await f.command('project off'); assert.equal(f.active().includes('decisions'), false);
  await f.command('status'); assert.match(f.notifications.at(-1).message, /project override/);
  await f.command(question.details.id); assert.match(f.notifications.at(-1).message, /Retained question/);
  await f.command('session on'); assert.equal(f.active().includes('decisions'), true);
  await f.command('session inherit'); assert.equal(f.active().includes('decisions'), false);
  await f.command('project inherit'); assert.equal(f.active().includes('decisions'), true);
  assert.equal(f.preferences.read().enabled, true);
});

test('settings dialog remains available after project binding failure and applies without a store', async t => {
  const f = fixture(t); f.failProject(); assert.throws(f.start, /project resolution failed/);
  f.ctx.mode = 'tui'; let openings = 0;
  f.ctx.ui.custom = factory => new Promise(resolve => {
    const keys = { matches: (data, action) => action === 'tui.select.cancel' ? data === '\x1b' : action === 'tui.select.confirm' ? data === '\r' : false };
    const panel = factory({ requestRender() {} }, { fg: (_c, text) => text, bg: (_c, text) => text, bold: text => text }, keys, resolve);
    panel.render(80);
    if (openings++ === 0) { panel.handleInput(' '); panel.handleInput('\x13'); } else panel.handleInput('\x1b');
  });
  await f.command('settings'); assert.equal(openings, 2); assert.equal(f.active().includes('decisions'), false);
  assert.equal(f.entries.filter(entry => entry.customType === 'ponygirls.decisions.setting').at(-1).data.enabled, false);
});

test("nonblocking ask creates project questions and a bottom-left badge, list/get do not answer", async (t) => {
  const f = fixture(t);
  f.start();
  const result = await f.call({ action: "ask", question: "Which storage?", context: "Concurrent sessions", options: ["SQLite", "JSONL"], recommendation: "SQLite" }, "call-1");
  assert.equal(result.details.id, "Q1");
  assert.equal(result.details.status, "pending");
  assert.match(result.content[0].text, /not an answer/);
  const [key, factory, options] = f.widgets.at(-1);
  assert.equal(key, "decisions");
  assert.equal(options.placement, "borderBottomLeft");
  const theme = { bg: (_color, s) => s, fg: (_color, s) => s };
  assert.equal(factory({ requestRender() {} }, theme).render(80)[0], " 📥 1 ");
  assert.equal(f.shortcuts.get("ctrl+alt+d").description, "Open decisions inbox");
  assert.equal(f.shortcuts.has("ctrl+shift+d"), false, "Pi reserves Ctrl+Shift+D for its global debug handler");
  const tagged = { bg: (color, s) => `[${color}]${s}[/${color}]`, fg: (color, s) => `<${color}>${s}</${color}>` };
  assert.equal(factory({ requestRender() {} }, tagged).render(119)[0], " 📥 <warning>1</warning> ", "this session waits: warning");
  assert.equal(factory({ requestRender() {} }, tagged).renderCompact(200), "📥<warning>1</warning>");
  const compact = factory({ requestRender() {} }, theme);
  for (const width of [0, 1, 2, 3, 4, 5, 6, 12]) assert.ok(visibleWidth(compact.renderCompact(width)) <= width);
  for (const width of [0, 1, 2, 3, 4, 5, 6, 12]) assert.ok(visibleWidth(compact.render(width)[0]) <= width);
  assert.equal((await f.call({ action: "list" }, "list")).details.total, 1);
  assert.equal((await f.call({ action: "get", id: "q1" }, "get")).details.context, "Concurrent sessions");
  assert.equal(f.messages.length, 0);
  assert.equal((await f.call({ action: "ask", question: "Which storage?", options: ["SQLite", "JSONL"], context: "Concurrent sessions", recommendation: "SQLite" }, "call-1")).details.id, "Q1");
});

test("the wide badge splits pending questions by session; the narrow badge still shows the project total", async (t) => {
  const f = fixture(t); f.start();
  assert.equal(f.widgets.at(-1)[1], undefined);
  const theme = { bg: (_color, s) => s, fg: (color, s) => `<${color}>${s}</${color}>` };
  const badge = (here, other) => {
    const widget = f.widgets.at(-1)[1]({ requestRender() {} }, theme);
    const colour = here > 0 ? "warning" : "muted";
    assert.equal(widget.render(119)[0], ` 📥 <${colour}>${here + other}</${colour}> `);
    assert.equal(widget.render(120)[0], ` 📥 <${colour}>${here}+${other}</${colour}><muted> · ⌃⌥D</muted> `);
    assert.equal(widget.renderCompact(80), `📥<${colour}>${here + other}</${colour}>`);
  };
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  const input = { question: "Other question", context: "", options: [], recommendation: "", sessionId: "other", toolCallId: "other" };
  external.ask("project-a", input);
  external.ask("project-a", { ...input, sessionId: "third", toolCallId: "third" });
  external.ask("project-b", input);
  f.tick(); badge(0, 2);
  await f.call({ action: "ask", question: "Here" }, "here");
  badge(1, 2);
  await f.command("dismiss Q1"); badge(1, 1);
  await f.command("answer Q2 Done"); badge(1, 0);
  await f.command("reopen Q1"); badge(1, 1);
  f.ctx.sessionManager.getSessionId = () => "third";
  f.start(); badge(0, 2);
  f.ctx.sessionManager.getSessionId = () => "origin";
  f.start(); badge(1, 1);
  await f.command("dismiss Q3"); badge(0, 1);
  await f.command("dismiss Q1");
  assert.equal(f.widgets.at(-1)[1], undefined);
});

test("agents can review answered and dismissed history with full answers through get", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Answered question", context: "Original context", options: ["Selected option"] }, "first");
  await f.call({ action: "ask", question: "Dismissed question" }, "second");
  await f.command("answer Q1 Selected option with explanation");
  await f.command("dismiss Q2");
  assert.equal((await f.call({ action: "list" }, "pending")).details.total, 0);
  const all = (await f.call({ action: "list", status: "all" }, "history")).details.questions;
  assert.deepEqual(all.map((q) => [q.id, q.status]), [["Q1", "answered"], ["Q2", "dismissed"]]);
  assert.deepEqual((await f.call({ action: "list", status: "answered" }, "answered")).details.questions.map((q) => q.id), ["Q1"]);
  assert.deepEqual((await f.call({ action: "list", status: "dismissed" }, "dismissed")).details.questions.map((q) => q.id), ["Q2"]);
  const answer = (await f.call({ action: "get", id: "Q1" }, "answer")).details;
  assert.equal(answer.answer, "Selected option with explanation");
  assert.equal(answer.context, "Original context");
  assert.deepEqual(answer.options, ["Selected option"]);
  assert.equal((await f.call({ action: "get", id: "Q2" }, "dismissal")).details.answer, null);
});

// Specified behavioral/blackbox-good-communication: public tool backed by local SQLite.
test("agents can record chat answers and dismissals at the observed revision", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Which storage?" }, "first");
  await f.call({ action: "ask", question: "Superseded question" }, "second");
  const answer = "Use SQLite.\nKeep the concurrent-session requirement.";
  const saved = await f.call({ action: "answer", id: "q1", revision: 1, answer }, "answer");
  assert.equal(saved.details.status, "answered");
  assert.equal(saved.details.revision, 2);
  assert.equal(saved.details.answer, answer);
  assert.equal(JSON.parse(saved.content[0].text).answer, answer);
  const dismissed = await f.call({ action: "dismiss", id: "Q2", revision: 1 }, "dismiss");
  assert.equal(dismissed.details.status, "dismissed");
  assert.equal(dismissed.details.answer, null);
  assert.equal(dismissed.details.revision, 2);
  assert.equal((await f.call({ action: "list" }, "pending")).details.total, 0);
  assert.equal(f.widgets.at(-1)[1], undefined);
  assert.equal(f.messages.length, 0, "full tool responses are already the delivery");
  f.tick(); assert.equal(f.messages.length, 0);
  f.start();
  assert.equal((await f.call({ action: "get", id: "Q1" }, "saved")).details.answer, answer);
});

test("agent resolutions preserve concurrent edits and allow explicit corrections after rereading", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Which storage?" }, "first");
  const observed = (await f.call({ action: "get", id: "Q1" }, "read")).details;
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, "answered", "Newer user answer");
  for (const action of ["answer", "dismiss"]) {
    await assert.rejects(f.call({ action, id: "Q1", revision: observed.revision,
      ...(action === "answer" ? { answer: "Stale answer" } : {}) }, action), /changed.*reload before saving/);
  }
  const current = (await f.call({ action: "get", id: "Q1" }, "reread")).details;
  assert.equal(current.answer, "Newer user answer");
  assert.equal(current.revision, 2);
  const corrected = await f.call({ action: "answer", id: "Q1", revision: current.revision, answer: "User's explicit correction in chat" }, "correct");
  assert.equal(corrected.details.revision, 3);
  assert.equal(corrected.details.answer, "User's explicit correction in chat");
});

test("agent resolutions validate required fields and never silently discard an answer", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending?" }, "first");
  for (const [params, error] of [
    [{ action: "answer", revision: 1, answer: "yes" }, /id is required/],
    [{ action: "dismiss", revision: 1 }, /id is required/],
    [{ action: "answer", id: "Q1", answer: "yes" }, /revision is required/],
    [{ action: "dismiss", id: "Q1" }, /revision is required/],
    [{ action: "answer", id: "Q1", revision: 1 }, /answer is required/],
    [{ action: "answer", id: "Q1", revision: 1, answer: "  " }, /nonempty/],
    [{ action: "answer", id: "Q1", revision: 1, answer: "x".repeat(16001) }, /at most 16000/],
    [{ action: "dismiss", id: "Q1", revision: 1, answer: "Do not discard" }, /answer.*only.*answer/],
    [{ action: "answer", id: "Q0", revision: 1, answer: "yes" }, /question ID/],
    [{ action: "dismiss", id: "Q2", revision: 1 }, /not found/],
    [{ action: "dismiss", id: "Q1", revision: 0 }, /revision must be/],
  ]) await assert.rejects(f.call(params, "invalid"), error);
  assert.equal((await f.call({ action: "get", id: "Q1" }, "unchanged")).details.revision, 1);
  await f.command("off");
  for (const action of ["answer", "dismiss"]) {
    await assert.rejects(f.call({ action, id: "Q1", revision: 1, ...(action === "answer" ? { answer: "yes" } : {}) }, "disabled"), /disabled/i);
  }
});

test("agent guidance requires explicit chat evidence and revision-checked recording", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending?" }, "first");
  const tool = f.tool();
  assert.equal(tool.annotations.destructiveHint, true, "answer/dismiss can replace an existing response");
  assert.match(tool.description, /answer.*dismiss/);
  assert.doesNotMatch(tool.description, /Only the user can answer/);
  // Specified by the user: a question names its two parties, since an option in the first person reads as the user's own words.
  assert.match(tool.description, /write question, context, options and recommendation in the third person: "the assistant" and "the user", never I, we or you\./);
  const guidance = tool.promptGuidelines.join("\n");
  assert.match(guidance, /chat/);
  assert.match(guidance, /answer.*dismiss/);
  assert.match(guidance, /revision/);
  assert.match(guidance, /ambiguous/);
  assert.match(f.handlers.get("before_agent_start")({}, f.ctx).message.content, /Use decisions get/);
  assert.match(tool.parameters.properties.question.description, /no question IDs, status, or session-origin labels/);
});

test("origin session is persisted and current-session markers follow session switches and resume", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Origin question" }, "own");
  await f.command("answer Q1 Keep the origin");
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  const assertSession = async (sessionId, expected) => {
    f.ctx.sessionManager.getSessionId = () => sessionId;
    f.start();
    const listed = (await f.call({ action: "list", status: "all" }, "list")).details.questions;
    assert.equal(listed[0].sessionId, "origin");
    assert.equal(listed[0].isCurrentSession, expected);
    const beforeGet = f.handlers.get("before_agent_start")({}, f.ctx);
    if (expected) assert.equal(beforeGet, undefined);
    else {
      assert.match(beforeGet.message.content, /Answered in other sessions: Q1/);
      assert.doesNotMatch(beforeGet.message.content, /Origin question|\[this session\]/);
    }
    const result = await f.call({ action: "get", id: "Q1" }, "get");
    assert.equal(result.details.sessionId, "origin");
    assert.equal(result.details.isCurrentSession, expected);
    assert.equal(JSON.parse(result.content[0].text).isCurrentSession, expected);
    assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined, "the full get result now communicates this revision");
    await f.command("");
    assert.match(f.notifications.at(-1).message, expected ? /Origin: current session/ : /Origin: other session/);
    assert.doesNotMatch(f.notifications.at(-1).message, /\[this session\]/);
  };
  await assertSession("origin", true);
  await assertSession("other", false);
  assert.equal(f.messages.length, 1, "another session must not be woken for the origin's question");
  await assertSession("origin", true);
});

test("answer/revision notices wake the origin once, clear badge, and retain full answer", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pick" }, "call");
  await f.command("answer Q1 SQLite with transactions");
  assert.equal(f.messages.length, 1);
  assert.equal(f.messages[0].message.display, true);
  assert.match(f.messages[0].message.content, /SQLite with transactions/);
  assert.deepEqual(f.messages[0].options, { triggerTurn: true, deliverAs: "steer" });
  assert.equal(f.widgets.at(-1)[1], undefined);
  f.tick();
  assert.equal(f.messages.length, 1);
  await f.command("reopen Q1");
  assert.match(f.messages.at(-1).message.content, /withdrawn/);
  assert.equal((await f.call({ action: "get", id: "Q1" }, "get")).details.answer, null);
});

test("another session's answer is discovered; other projects/sessions do not wake this agent", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Origin question" }, "own");
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, "answered", "external answer");
  const input = { question: "Other", context: "", options: [], recommendation: "", sessionId: "other", toolCallId: "other" };
  const other = external.ask("project-a", input);
  external.resolve("project-a", other.id, 1, "answered", "not for origin");
  const foreign = external.ask("project-b", { ...input, sessionId: "origin" });
  external.resolve("project-b", foreign.id, 1, "answered", "foreign answer");
  f.tick();
  assert.equal(f.messages.length, 1);
  assert.match(f.messages[0].message.content, /external answer/);
});

test("persisted custom_message receipt suppresses redelivery after reload/resume", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Resume?" }, "resume");
  await f.command("answer Q1 yes");
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  f.start(); f.tick();
  assert.equal(f.messages.length, 1);
  assert.equal(f.watching(), true);
});

test("validation is visible and never resolves on malformed or empty answers", async (t) => {
  const f = fixture(t); f.start();
  await assert.rejects(f.call({ action: "ask" }, "bad"), /required/);
  await f.call({ action: "ask", question: "Pending?" }, "pending");
  await f.command("answer Q1");
  assert.equal(f.notifications.at(-1).level, "error");
  await f.command("dismiss Q1 surprise");
  assert.equal(f.notifications.at(-1).level, "error");
  assert.equal((await f.call({ action: "get", id: "Q1" }, "get")).details.status, "pending");
  await f.command("dismiss Q1");
  assert.match(f.messages.at(-1).message.content, /not approval/);
});

test("storage outages retain the last badge, fail tool reads, and report recovery once", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Keep me" }, "question");
  const count = f.widgets.length;
  f.setUnavailable(true);
  f.tick(); f.tick();
  assert.equal(f.widgets.length, count, "an outage must not clear the pending badge");
  assert.equal(f.notifications.length, 1, "one notification per outage");
  assert.match(f.notifications[0].message, /not been cleared/);
  await assert.rejects(f.call({ action: "list" }, "list"), /storage unavailable/);
  f.setUnavailable(false);
  f.tick(); f.tick();
  assert.equal(f.notifications.length, 2);
  assert.match(f.notifications[1].message, /available again/);
  assert.equal((await f.call({ action: "list" }, "list")).details.total, 1);
});

test("notification verification failure removes historical answer from provider context", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "question");
  await f.command("answer Q1 Historical approval");
  f.setUnavailable(true);
  const original = { role: "custom", ...f.messages[0].message };
  const transformed = f.handlers.get("context")({ messages: [original] }, f.ctx);
  assert.match(transformed.messages[0].content, /verification is unavailable/);
  assert.doesNotMatch(transformed.messages[0].content, /Historical approval/);
  assert.match(original.content, /Historical approval/, "historical transcript event remains unchanged");
});

test("list paginates summaries, filter defaults pending, shutdown stops the watch", async (t) => {
  const f = fixture(t); f.start();
  for (let i = 0; i < 12; i++) await f.call({ action: "ask", question: `Question ${i}` }, `call-${i}`);
  const first = (await f.call({ action: "list" }, "list")).details;
  assert.equal(first.questions.length, 10);
  assert.equal(first.nextOffset, 10);
  assert.equal("context" in first.questions[0], false);
  const second = (await f.call({ action: "list", offset: 10 }, "list")).details;
  assert.equal(second.questions.length, 2);
  assert.equal(second.nextOffset, null);
  await f.command("answer Q1 yes");
  assert.equal((await f.call({ action: "list" }, "list")).details.total, 11);
  assert.equal((await f.call({ action: "list", status: "all" }, "list")).details.total, 12);
  f.handlers.get("session_shutdown")({}, f.ctx);
  assert.equal(f.watching(), false);
  assert.doesNotThrow(() => f.tick(), "stopped callback must not access disposed storage");
});

test("question lists prioritize the active session by creation time", async (t) => {
  const start = Date.parse("2026-01-01T00:00:00Z");
  t.mock.timers.enable({ apis: ["Date"], now: start });
  const f = fixture(t); f.start();
  const store = new SqliteDecisionStore(f.path);
  t.after(() => store.close());
  for (const [index, [sessionId, minute]] of [["other", 1], ["origin", 4], ["other", 0], ["origin", 2], ["origin", 4], ["origin", 3]].entries()) {
    t.mock.timers.setTime(start + minute * 60_000);
    store.ask("project-a", { question: `Question ${index + 1}?`, context: "", options: [], recommendation: "", sessionId, toolCallId: `question-${index}` });
  }
  t.mock.timers.setTime(start + 5 * 60_000);
  store.resolve("project-a", "Q4", 1, "answered", "Saved answer");

  const pending = ["Q6", "Q2", "Q5", "Q1", "Q3"];
  const all = ["Q4", ...pending];
  await t.test("tool pagination applies to the ordered, status-filtered list", async () => {
    const first = (await f.call({ action: "list", limit: 2 }, "first")).details;
    assert.deepEqual(first.questions.map(q => q.id), pending.slice(0, 2));
    assert.equal(first.nextOffset, 2);
    const next = (await f.call({ action: "list", offset: first.nextOffset }, "next")).details;
    assert.deepEqual(next.questions.map(q => q.id), pending.slice(2));
    assert.equal(next.nextOffset, null);
    const history = (await f.call({ action: "list", status: "all" }, "history")).details;
    assert.deepEqual(history.questions.map(q => q.id), all);
  });
  await t.test("non-TUI command summaries", async () => {
    await f.command("");
    assert.deepEqual(Array.from(f.notifications.at(-1).message.matchAll(/^(Q\d+) \[/gm), m => m[1]), all);
  });
  await t.test("question-ID suggestions keep their status filters", () => {
    assert.deepEqual(f.completions("q").map(item => item.label), all);
    assert.deepEqual(f.completions("answer ").map(item => item.label), pending);
  });
  await t.test("both inbox tabs use the same order and the selection is retained on toggle", async () => {
    f.ctx.mode = "tui";
    const { theme } = mountedBadges(f);
    let pane;
    f.ctx.ui.custom = (factory) => new Promise((resolve) => {
      pane = factory({ terminal: { rows: 40 }, requestRender() {} }, theme, {}, resolve);
    });
    const command = f.command("");
    const screen = () => pane.render(120).join("\n");
    const rowIds = () => Array.from(screen().matchAll(/^[▌ ]*(Q\d+)\s+(?:\? pending|✓ answered)/gm), m => m[1]);
    try {
      assert.deepEqual(rowIds(), pending);
      assert.match(screen(), /▌ Q6/);
      pane.handleInput("\t");
      assert.deepEqual(rowIds(), all);
      assert.match(screen(), /▌ Q6/);
    } finally {
      pane.handleInput("\x1b");
      await command;
    }
  });
});

test("a failed session start never lets historical answers reach the provider", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "question");
  await f.command("answer Q1 Historical approval");
  const original = { role: "custom", ...f.messages[0].message };
  f.failProject();
  assert.throws(() => f.start(), /project resolution failed/);
  // Pi reports a throwing context handler and sends the messages unchanged, so failure must be expressed in the result.
  const transformed = f.handlers.get("context")({ messages: [original] }, f.ctx);
  assert.match(transformed.messages[0].content, /verification is unavailable/);
  assert.doesNotMatch(transformed.messages[0].content, /Historical approval/);
});

// Specified behavioral/blackbox-group: user commands and model-facing effects.
test("session OFF hides the tool and suppresses badges, reminders and answer wake-ups without losing questions", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Keep this question" }, "own");
  assert.ok(f.active().includes("decisions"));
  await f.command("off");
  assert.deepEqual(f.preferences.read(), { enabled: true });
  assert.equal(f.tool().exposure, "hidden");
  assert.ok(!f.active().includes("decisions"));
  assert.equal(f.widgets.at(-1)[1], undefined);
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined);
  await assert.rejects(f.call({ action: "ask", question: "Must not be created" }, "disabled"), /disabled/i);
  await f.command("answer Q1 Kept while disabled");
  f.tick();
  assert.equal(f.messages.length, 0);
  await f.command("");
  assert.match(f.notifications.at(-1).message, /Q1 \[answered\]/);
  await f.command("on");
  assert.equal(f.tool().exposure, "direct");
  assert.ok(f.active().includes("decisions"));
  assert.equal(f.messages.length, 1, "missed answers are delivered on re-enable");
  assert.match(f.messages[0].message.content, /Kept while disabled/);
  f.tick(); assert.equal(f.messages.length, 1);
});

test("disabled context omits automatic decisions messages without mutating transcript history", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending" }, "own");
  const reminder = { role: "custom", ...f.handlers.get("before_agent_start")({}, f.ctx).message };
  await f.command("answer Q1 Old answer");
  const answer = { role: "custom", ...f.messages[0].message };
  const user = { role: "user", content: "Continue independent work" };
  await f.command("off");
  const messages = [user, reminder, answer];
  assert.deepEqual(f.handlers.get("context")({ messages }, f.ctx).messages, [user]);
  assert.match(answer.content, /Old answer/);
  assert.equal(messages.length, 3);
});

test("global defaults are observed on requests and polls; explicit session settings take precedence", async (t) => {
  const f = fixture(t); f.start();
  await f.command("status"); assert.match(f.notifications.at(-1).message, /ON.*inherited global default/);
  await f.command("default off");
  assert.deepEqual(f.preferences.read(), { enabled: false });
  assert.ok(!f.active().includes("decisions"));
  await f.command("on");
  assert.deepEqual(f.preferences.read(), { enabled: false });
  await f.command("status"); assert.match(f.notifications.at(-1).message, /ON.*session override; global default OFF/);
  await f.command("inherit");
  assert.ok(!f.active().includes("decisions"));
  f.preferences.write({ enabled: true }); f.tick();
  assert.ok(f.active().includes("decisions"));
  await f.command("off");
  f.preferences.write({ enabled: false }); f.tick();
  f.preferences.write({ enabled: true });
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined);
  assert.ok(!f.active().includes("decisions"));
  await f.command("inherit"); assert.ok(f.active().includes("decisions"));
  f.preferences.write({ enabled: false });
  f.handlers.get("context")({ messages: [] }, f.ctx);
  assert.ok(!f.active().includes("decisions"));
});

test("session controls survive restart and branch navigation while new session IDs inherit", async (t) => {
  const f = fixture(t); f.start();
  await f.command("off"); f.start();
  assert.ok(!f.active().includes("decisions"));
  f.handlers.get("session_tree")({}, f.ctx);
  assert.ok(!f.active().includes("decisions"));
  f.ctx.sessionManager.getSessionId = () => "fork"; f.start();
  assert.ok(f.active().includes("decisions"));
  f.ctx.sessionManager.getSessionId = () => "origin"; f.start();
  assert.ok(!f.active().includes("decisions"));
  await f.command("inherit"); assert.ok(f.active().includes("decisions"));
});

test("corrupt defaults disable automation visibly even with a session ON, and recover", async (t) => {
  const f = fixture(t); f.start(); await f.command("on");
  f.preferences.failure = "invalid defaults";
  f.tick(); f.tick();
  assert.equal(f.tool().exposure, "hidden");
  assert.equal(f.notifications.filter((n) => n.level === "error").length, 1);
  assert.match(f.notifications.at(-1).message, /invalid defaults/);
  await f.command("status"); assert.match(f.notifications.at(-1).message, /ERROR/);
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined);
  f.preferences.failure = null; f.tick();
  assert.ok(f.active().includes("decisions"));
});

test("invalid controls do not mutate defaults or session records; write failures never report success", async (t) => {
  const f = fixture(t); f.start();
  for (const text of ["on extra", "off extra", "inherit extra", "default", "default yes", "default on extra", "status extra"]) {
    await f.command(text);
    assert.equal(f.entries.length, 0, text);
    assert.deepEqual(f.preferences.read(), { enabled: true }, text);
    assert.equal(f.notifications.at(-1).level, "error", text);
  }
  f.preferences.write = () => { throw new Error("write denied"); };
  await f.command("default off");
  assert.match(f.notifications.at(-1).message, /write denied/);
  assert.equal(f.notifications.at(-1).level, "error");
});

test("toggle completions remain available without questions and include default values", async (t) => {
  const f = fixture(t); f.start();
  assert.ok(f.completions("").some((item) => item.value === "off"));
  assert.deepEqual(f.completions("default ").map((item) => item.value), ["default on", "default off"]);
  await f.command("off");
  assert.ok(f.completions("sta").some((item) => item.value === "status"));
});

test("OFF clears a pending badge during a storage outage; settings work after project binding failure", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending" }, "own");
  f.setUnavailable(true);
  await f.command("off");
  assert.equal(f.widgets.at(-1)[1], undefined);
  assert.equal(f.tool().exposure, "hidden");
  assert.equal(f.notifications.at(-1).level, "info");
  f.failProject(); assert.throws(() => f.start(), /project resolution/);
  await f.command("default off");
  assert.deepEqual(f.preferences.read(), { enabled: false });
  await f.command("status"); assert.match(f.notifications.at(-1).message, /OFF/);
});

test("a failed project binding cannot retain enabled automation from the previous session", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending" }, "own");
  f.preferences.write({ enabled: false });
  f.ctx.sessionManager.getSessionId = () => "replacement";
  f.failProject(); assert.throws(() => f.start(), /project resolution/);
  assert.equal(f.tool().exposure, "hidden");
  assert.equal(f.widgets.at(-1)[1], undefined);
});

test("status and ordinary refreshes respect manual tool deactivation; ON and tree reconcile it", async (t) => {
  const f = fixture(t); f.start();
  f.setActive(["bash"]);
  await f.command("status"); f.tick();
  f.handlers.get("context")({ messages: [] }, f.ctx);
  assert.deepEqual(f.active(), ["bash"]);
  await f.command("on"); assert.ok(f.active().includes("decisions"));
  f.setActive(["bash"]);
  f.handlers.get("session_tree")({}, f.ctx);
  assert.ok(f.active().includes("decisions"));
});

test("corrupt session override stops automation and a later explicit setting repairs it", async (t) => {
  const f = fixture(t); f.start();
  f.entries.push({ type: "custom", customType: "ponygirls.decisions.setting", data: { version: 1, sessionId: "origin", enabled: "false" } });
  f.tick();
  assert.equal(f.tool().exposure, "hidden");
  assert.match(f.notifications.at(-1).message, /session setting/);
  await f.command("inherit");
  assert.ok(f.active().includes("decisions"));
  f.pi.appendEntry = () => { throw new Error("append denied"); };
  await f.command("off");
  assert.equal(f.notifications.at(-1).level, "error");
  assert.match(f.notifications.at(-1).message, /append denied/);
  assert.ok(f.active().includes("decisions"));
});

// Behavioral-Active × Blackbox × Group; regression: a badge could open but not close its pane.
test("badge toggles the inbox, while command/Esc and shutdown share its lifecycle", async (t) => {
  const f = fixture(t);
  f.ctx.mode = "tui";
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text, bold: (text) => text };
  let opens = 0;
  let closes = 0;
  let pane;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => {
    opens += 1;
    pane = factory({ terminal: { rows: 24 }, requestRender() {} }, theme, {}, () => { closes += 1; resolve(); });
  });
  f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "toggle-question");
  const badge = f.widgets.at(-1)[1]({ requestRender() {} }, theme);
  const click = () => badge.handleMouse({ type: "click", button: "left" });
  assert.equal(badge.handleMouse({ type: "click", button: "right" }), undefined);
  assert.equal(opens, 0);
  click();
  assert.equal(opens, 1);
  click();
  assert.equal(closes, 1, "second badge click must invoke the custom completion callback");
  await new Promise((resolve) => setImmediate(resolve));
  const command = f.command("");
  assert.equal(opens, 2);
  click();
  assert.equal(closes, 2, "badge closes a command-opened pane too");
  await command;
  click();
  pane.handleInput("\x1b");
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(closes, 3);
  click();
  f.handlers.get("session_shutdown")({}, f.ctx);
  assert.equal(closes, 4);
  click();
  assert.equal(opens, 4, "a retained old badge cannot reopen a disposed session");
});

function mountedBadges(f) {
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text, bold: (text) => text };
  const publish = f.ctx.ui.setWidget;
  let component;
  let renders = 0;
  f.ctx.ui.setWidget = (key, factory, options) => {
    component?.dispose?.();
    publish(key, factory, options);
    component = factory === undefined ? undefined : factory({ requestRender() { renders++; } }, theme);
  };
  return { theme, current: () => component, renders: () => renders };
}

test("answer drafts survive reopening the pane but not a session restart or successful save", async (t) => {
  const f = fixture(t);
  f.ctx.mode = "tui";
  const mounted = mountedBadges(f);
  let pane;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => {
    pane = factory({ terminal: { rows: 24 }, requestRender() {} }, mounted.theme, {}, resolve);
  });
  const press = (...keys) => { for (const key of keys) pane.handleInput(key); };
  const screen = () => pane.render(100).join("\n");
  const click = () => mounted.current().handleMouse({ type: "click", button: "left" });
  const esc = "\x1b", save = "\x13";
  f.start();
  await f.call({ action: "ask", question: "Which approach?" }, "draft-question");
  let command = f.command("Q1");
  press("a", "local draft");
  click();
  await command;
  command = f.command("Q1");
  press("a");
  assert.match(screen(), /local draft/);
  press(esc, esc, esc, esc);
  await command;
  f.ctx.sessionManager.getSessionId = () => "another-session";
  f.start();
  command = f.command("Q1");
  press("a");
  assert.doesNotMatch(screen(), /local draft/);
  press("submitted answer", esc, esc, "a", "!", save);
  await command;
  command = f.command("Q1");
  press("e");
  assert.match(screen(), /submitted answer!/);
  press(esc, esc, esc);
  await command;
});

// Regression: periodic publication replaced the pressed registration even when its owner was unchanged.
test("same-owner polling preserves registration while counts, external revisions and pane ages advance", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-11-06T15:00:00Z") });
  const f = fixture(t), mounted = mountedBadges(f);
  f.ctx.mode = "tui";
  let pane;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => {
    pane = factory({ terminal: { rows: 24 }, requestRender() {} }, mounted.theme, {}, resolve);
  });
  f.start();
  await f.call({ action: "ask", question: "Original" }, "own");
  const badge = mounted.current(), count = f.widgets.length;
  f.tick();
  assert.equal(f.widgets.length, count, "unchanged polling must not replace the registered component");
  assert.equal(mounted.current(), badge);
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  external.ask("project-a", { question: "Other", context: "", options: [], recommendation: "", sessionId: "other", toolCallId: "other" });
  f.tick();
  assert.equal(mounted.current(), badge);
  assert.match(badge.render(100)[0], /📥 2/);
  assert.match(badge.renderCompact(20), /📥2/);
  assert.ok(mounted.renders() > 0);
  badge.handleMouse({ type: "click", button: "left" });
  t.mock.timers.tick(60_000);
  f.tick();
  assert.match(pane.render(120).join("\n"), /created 1m ago/);
  external.resolve("project-a", "Q1", 1, "answered", "External answer");
  f.tick();
  assert.equal(mounted.current(), badge);
  assert.match(badge.render(100)[0], /📥 1/);
  assert.equal(f.messages.length, 1);
  assert.match(f.messages[0].message.content, /External answer/);
});

test("hiding a registration revokes its callback without closing its pane; reappearance and owner replacement are fresh", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.ctx.mode = "tui";
  let opens = 0, closes = 0;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => {
    opens++;
    factory({ terminal: { rows: 24 }, requestRender() {} }, mounted.theme, {}, () => { closes++; resolve(); });
  });
  f.start(); await f.call({ action: "ask", question: "Question" }, "own");
  const old = mounted.current();
  old.handleMouse({ type: "click", button: "left" });
  await f.command("dismiss Q1");
  assert.equal(mounted.current(), undefined);
  assert.equal(closes, 0, "zero pending questions must not close an existing inbox");
  old.handleMouse({ type: "click", button: "left" });
  assert.equal(closes, 0, "hidden registration must not toggle the still-live controller");
  await f.command("reopen Q1");
  const next = mounted.current();
  assert.notEqual(next, old);
  next.handleMouse({ type: "click", button: "left" });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(closes, 1);
  const beforeOwner = mounted.current();
  f.start();
  assert.notEqual(mounted.current(), beforeOwner);
  beforeOwner.handleMouse({ type: "click", button: "left" });
  assert.equal(opens, 1);
  mounted.current().handleMouse({ type: "click", button: "left" });
  assert.equal(opens, 2);
});

test("stale context polling without shutdown disposes the registration and stops its watcher", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.start(); await f.call({ action: "ask", question: "Question" }, "own");
  const old = mounted.current();
  const ui = f.ctx.ui;
  Object.defineProperty(f.ctx, "hasUI", { get() { throw new Error("This extension ctx is stale after reload"); } });
  f.tick();
  assert.equal(f.watching(), false);
  let opens = 0;
  ui.custom = async () => { opens++; };
  old.handleMouse({ type: "click", button: "left" });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(opens, 0);
});

test("a stale badge click stops its old owner without notifying through its UI", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.ctx.mode = "tui";
  f.start(); await f.call({ action: "ask", question: "Question" }, "own");
  Object.defineProperty(f.ctx, "mode", { get() { throw new Error("This extension ctx is stale after reload"); } });
  mounted.current().handleMouse({ type: "click", button: "left" });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(f.watching(), false);
  assert.deepEqual(f.notifications, [], "expired context cleanup must not call its UI");
});

// Regression: every poll (one per second in every open session) reloaded all questions, copied and rescanned
// the whole session journal twice, and repainted the interface whether or not anything had changed.
test("an idle poll reads neither the stored questions nor the session journal, and repaints nothing", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.start();
  await f.call({ action: "ask", question: "Wait for me" }, "own");
  f.tick();
  const reads = f.reads(), widgets = f.widgets.length, renders = mounted.renders();
  for (let i = 0; i < 20; i++) f.tick();
  assert.deepEqual(f.reads(), reads, "nothing changed: no list and no journal copy");
  assert.equal(f.widgets.length, widgets);
  assert.equal(mounted.renders(), renders, "an unchanged badge is not repainted");
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, "answered", "External answer");
  f.tick();
  assert.equal(f.reads().list, reads.list + 1, "one reload after a stored change");
  assert.equal(f.messages.length, 1);
  assert.match(f.messages[0].message.content, /External answer/);
  const settled = f.widgets.length;
  assert.equal(f.widgets.at(-1)[1], undefined, "the last pending question is gone: the badge is withdrawn");
  for (let i = 0; i < 20; i++) f.tick();
  assert.equal(f.widgets.length, settled, "an absent badge is not withdrawn again on every poll");
  assert.equal(f.reads().list, reads.list + 1);
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  f.tick();
  assert.equal(f.reads().journal, reads.journal + 2, "the journal is read when it grew: once by the settings, once by the receipts");
  assert.equal(f.messages.length, 1);
});

test("the badge is repainted when its counts change", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.start();
  await f.call({ action: "ask", question: "First" }, "first");
  const renders = mounted.renders();
  const external = new SqliteDecisionStore(f.path);
  t.after(() => external.close());
  external.ask("project-a", { question: "Other", context: "", options: [], recommendation: "", sessionId: "other", toolCallId: "other" });
  f.tick();
  assert.equal(mounted.renders(), renders + 1);
  assert.match(mounted.current().render(100)[0], /📥 2/);
  f.tick(); f.tick();
  assert.equal(mounted.renders(), renders + 1);
});

test("scrolling the open inbox and completing ids read the stored questions once", async (t) => {
  const f = fixture(t);
  f.ctx.mode = "tui";
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text, bold: (text) => text, italic: (text) => text, underline: (text) => text, strikethrough: (text) => text };
  let pane;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => { pane = factory({ terminal: { rows: 30 }, requestRender() {} }, theme, {}, resolve); });
  f.start();
  for (let i = 0; i < 12; i++) await f.call({ action: "ask", question: `Question ${i}` }, `ask-${i}`);
  const command = f.command("");
  const lists = f.reads().list;
  for (let i = 0; i < 10; i++) { pane.handleInput("\x1b[B"); pane.render(100); }
  assert.match(pane.render(100).join("\n"), /▌ Q11/);
  f.completions("Q"); f.completions("answer ");
  assert.equal(f.reads().list, lists, "frames, key presses and completions reuse the questions read last");
  pane.handleInput("\x1b");
  await command;
});

// BG regression: toggle grammar must use the same full-prefix replacement as IDs.
test('toggle completion preserves whitespace, nested defaults, and survives storage failure', (t) => {
  const f = fixture(t); f.start();
  const values = prefix => f.completions(prefix)?.map(item => item.value) ?? null;
  assert.deepEqual(values('def'), ['default ']);
  assert.deepEqual(values('  DEFAULT\to'), ['  DEFAULT\ton', '  DEFAULT\toff']);
  f.setUnavailable(true);
  assert.deepEqual(values('default  o'), ['default  on', 'default  off']);
  assert.deepEqual(values('ans'), ['answer ']);
  assert.equal(values('answer '), null, 'unavailable IDs must not be invented');
  assert.equal(values('default on '), null);
  assert.equal(values('answer Q1 free text '), null);
});

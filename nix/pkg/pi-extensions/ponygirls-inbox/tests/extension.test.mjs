import assert from "node:assert/strict";
import test from "node:test";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { inboxOverview, registerInbox } from "../index.ts";
import { sessionIds } from "../../model-ids.ts";
import { SqliteInboxStore } from "../src/store.ts";
import { SqliteDecisionStore as LegacyStore } from "./fixtures/decisions-store-v1.ts";
import { visibleWidth } from "@earendil-works/pi-tui";
import { initTheme } from "@earendil-works/pi-coding-agent";
import { PONY_ENTER, PONY_ORDER, collectPonyEntries } from "@ponygirls/pi-ui";

/** Pi's event bus between extensions, for a hand-made `pi`: every listener of a channel hears what is emitted on it. */
function eventBus() {
  const listeners = new Map();
  return {
    on: (channel, handler) => { listeners.set(channel, [...(listeners.get(channel) ?? []), handler]); return () => {}; },
    emit: (channel, data) => { for (const handler of listeners.get(channel) ?? []) handler(data); },
  };
}

/** `exchangeDirectory` is where the session leaves scripts for the user; `files` are the marker files that exist. */
function fixture(t, { exchangeDirectory = null, sessionReference } = {}) {
  const files = new Set();
  const hooks = { beforeClose: null };
  const preferences = { path: "memory:decisions", value: { enabled: true }, failure: null, inherited: false,
    readOverrides() { const value = this.read(); return this.inherited ? {} : value; },
    writeOverrides(value) { this.value = { enabled: value.enabled === undefined ? true : value.enabled }; this.inherited = value.enabled === undefined; },
    read() { if (this.failure !== null) throw new Error(this.failure); return { ...this.value }; },
    write(value) { this.value = { ...value }; this.inherited = false; } };
  const entries = [];
  const dir = mkdtempSync(join(tmpdir(), "inbox-extension-"));
  const path = join(dir, "decisions", "questions.sqlite");
  const handlers = new Map();
  const commands = new Map();
  const shortcuts = new Map();
  const widgets = [];
  const messages = [];
  const notifications = [];
  const userMessages = [];
  let tool;
  let active = ["bash"];
  let tick;
  let watching = false;
  let unavailable = false;
  let projectFailure = false;
  const reads = { list: 0, journal: 0 };
  const header = {};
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
    sendUserMessage: (content, options) => { userMessages.push({ content, options }); },
    events: eventBus(),
  };
  const ctx = {
    cwd: dir, isProjectTrusted: () => false, mode: "rpc", hasUI: true, isIdle: () => true,
    // As in pi: one header object per journal, a count that grows with every entry, and getEntries() for the whole journal.
    sessionManager: { getSessionId: () => "origin", getBranch: () => entries, getHeader: () => header, getEntryCount: () => entries.length,
      getEntries: () => { reads.journal++; return entries; } },
    ui: {
      notify: (message, level) => notifications.push({ message, level }),
      setWidget: (...args) => widgets.push(args),
    },
  };
  registerInbox(pi, { preferences, sessionReference: sessionReference ?? sessionIds(dir).short, databasePath: path, deliveryProject: project => project, openStore: (file) => {
    const store = new SqliteInboxStore(file);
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
    const closeOnMarker = store.closeOnMarker.bind(store);
    store.closeOnMarker = (project, id) => {
      if (hooks.beforeClose !== null) hooks.beforeClose(id);
      return closeOnMarker(project, id);
    };
    return store;
  }, projectFor: () => { if (projectFailure) throw new Error("test project resolution failed"); return "project-a"; },
    watch: (refresh) => { tick = refresh; watching = true; return () => { watching = false; }; },
    fileExists: (file) => files.has(file), exchangeDirectory });
  t.after(() => { handlers.get("session_shutdown")({}, ctx); rmSync(dir, { recursive: true, force: true }); });
  const start = () => handlers.get("session_start")({}, ctx);
  return { path, pi, ctx, entries, messages, userMessages, widgets, notifications, preferences, shortcuts, files, hooks, start, tick: () => tick(), watching: () => watching,
    reads: () => ({ ...reads }),
    setActive: (value) => { active = value; },
    active: () => active, tool: () => tool, completions: (prefix) => commands.get("inbox").getArgumentCompletions(prefix),
    setUnavailable: (value) => { unavailable = value; }, failProject: () => { projectFailure = true; },
    call: async (params, id) => {
      const result = await tool.execute(id, params, undefined, () => {}, ctx);
      entries.push({ type: "message", message: { role: "toolResult", toolName: "inbox", content: result.content, details: result.details, isError: result.isError } });
      return result;
    },
    command: (text) => commands.get("inbox").handler(text, ctx), question: (text) => commands.get("question").handler(text, ctx), handlers, commands };
}

function discoverQuestions(f, cwd, sessionId) {
  const replies = [];
  f.pi.events.emit("ponygirls-inbox:questions:v1", { cwd, sessionId, accept: api => replies.push(api) });
  assert.equal(replies.length, 1);
  return replies[0];
}

test("question discovery before and after session start is lazy and cannot follow a replacement binding", (t) => {
  const f = fixture(t);
  f.preferences.value.enabled = false;
  const early = discoverQuestions(f, f.ctx.cwd, "origin");
  assert.equal(early.projectFor(f.ctx.cwd), "project-a");
  assert.throws(() => early.questions());
  f.start();
  const late = discoverQuestions(f, f.ctx.cwd, "origin");
  assert.throws(() => discoverQuestions(f, f.ctx.cwd, "another").questions());
  assert.throws(() => discoverQuestions(f, join(f.ctx.cwd, "elsewhere"), "origin").questions());
  assert.equal(existsSync(f.path), false);
  const questions = early.questions();
  assert.equal(early.questions(), questions);
  assert.equal(questions.project, early.projectFor(f.ctx.cwd));
  assert.equal(questions.storageKey, late.questions().storageKey);
  const unused = discoverQuestions(f, f.ctx.cwd, "origin");
  f.start();
  assert.throws(() => early.projectFor(f.ctx.cwd));
  assert.throws(() => late.questions());
  assert.throws(() => unused.questions());
  assert.throws(() => questions.generation());
  assert.throws(() => questions.list());
  assert.throws(() => questions.ask({ question: "Stale?", context: "", options: [], recommended: [], recommendation: "", sessionId: "origin", toolCallId: "old" }));
  const fresh = discoverQuestions(f, f.ctx.cwd, "origin").questions();
  assert.equal(fresh.storageKey, questions.storageKey);
  f.handlers.get("session_shutdown")({}, f.ctx);
  assert.throws(() => fresh.list());
});

test("the question interface shares native revisions, activity and generation within one project", (t) => {
  const f = fixture(t); f.start();
  const questions = discoverQuestions(f, f.ctx.cwd, "origin").questions();
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  const input = { question: "Proceed?", context: "", options: ["Yes"], recommended: [1], recommendation: "Yes", sessionId: "other", toolCallId: "ask" };
  const foreign = external.ask("project-b", input);
  const before = questions.generation();
  const asked = questions.ask(input);
  assert.notEqual(questions.generation(), before);
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text };
  assert.equal(f.widgets.at(-1)[1]({ requestRender() {} }, theme).render(80)[0], " 📥 1 ");
  assert.equal(asked.sessionId, input.sessionId);
  assert.equal(asked.toolCallId, input.toolCallId);
  assert.deepEqual(questions.ask(input), asked);
  assert.throws(() => questions.ask({ ...input, question: "" }), { code: "validation" });
  const posted = questions.generation();
  const updated = external.discuss("project-a", asked.id, asked.revision, { kind: "comment", comment: "Wait" });
  assert.notEqual(questions.generation(), posted);
  assert.deepEqual(questions.get(asked.id), updated);
  const answer = { status: "answered", answer: "Yes" };
  assert.throws(() => questions.resolve(asked.id, asked.revision, answer), { code: "conflict" });
  const saved = questions.resolve(asked.id, updated.revision, answer);
  assert.equal(f.widgets.at(-1)[1], undefined);
  assert.deepEqual(saved, external.get("project-a", asked.id));
  assert.equal(saved.answer, answer.answer);
  assert.deepEqual(saved.activity, updated.activity);
  assert.deepEqual(questions.list(), [saved]);
  assert.deepEqual(external.get("project-b", foreign.id), foreign);
  assert.deepEqual([f.messages, f.userMessages, f.entries], [[], [], []]);
});

test("conditional asks use the bound project and reject a stale question or session", (t) => {
  const f = fixture(t); f.start();
  const questions = discoverQuestions(f, f.ctx.cwd, "origin").questions();
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  const input = { question: "Proceed?", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "ask" };
  const asked = questions.ask(input);
  const closed = questions.resolve(asked.id, asked.revision, { status: "dismissed", note: null });
  const next = { ...input, question: "Proceed tomorrow?", toolCallId: "next" };
  const reopened = external.resolve(questions.project, closed.id, closed.revision, { status: "pending" });
  const before = questions.generation();
  assert.throws(() => questions.askIfUnchanged(next, { id: closed.id, revision: closed.revision }), { code: "conflict" });
  for (const guard of [undefined, null, {}, { id: asked.id }, { revision: reopened.revision }, { id: "OA1", revision: 1 }]) {
    assert.throws(() => questions.askIfUnchanged(next, guard), { code: "validation" });
  }
  assert.equal(questions.generation(), before);
  assert.deepEqual(questions.list(), [reopened]);
  const retired = questions.resolve(reopened.id, reopened.revision, { status: "dismissed", note: null });
  const created = questions.askIfUnchanged(next, { id: retired.id, revision: retired.revision });
  assert.deepEqual(external.get(questions.project, created.id), created);
  assert.deepEqual(questions.askIfUnchanged(next, closed), created);
  f.start();
  assert.throws(() => questions.askIfUnchanged(next, retired));
});

test("the question interface excludes actions and model answers and refuses reopening", (t) => {
  const f = fixture(t); f.start();
  const questions = discoverQuestions(f, f.ctx.cwd, "origin").questions();
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  const origin = { context: "", sessionId: "other", toolCallId: "ask" };
  const action = external.request("project-a", { ...origin, request: "Merge", instructions: "", marker: null });
  const answer = external.pose("project-a", { ...origin, question: "Why?" });
  const question = questions.ask({ ...origin, question: "Proceed?", options: [], recommended: [], recommendation: "" });
  assert.deepEqual(questions.list(), [question]);
  const dismiss = { status: "dismissed", note: null };
  for (const item of [action, answer]) {
    assert.throws(() => questions.get(item.id), { code: "validation" });
    assert.throws(() => questions.resolve(item.id, item.revision, dismiss), { code: "validation" });
    assert.deepEqual(external.get("project-a", item.id), item);
  }
  const closed = questions.resolve(question.id, question.revision, dismiss);
  assert.equal(closed.status, "dismissed");
  assert.throws(() => questions.resolve(closed.id, closed.revision, { status: "pending" }), { code: "validation" });
  for (const bad of [null, undefined]) {
    assert.throws(() => questions.resolve(closed.id, closed.revision, bad), { code: "validation" });
  }
  let checked = false;
  const changing = { get status() { if (checked) return "pending"; checked = true; return "answered"; }, answer: "" };
  assert.throws(() => questions.resolve(closed.id, closed.revision, changing), { code: "validation" });
  assert.deepEqual(external.get("project-a", closed.id), closed);
});

test("index insertion is durable, bounded, title-free and unchanged revisions do not repeat", async (t) => {
  const f = fixture(t); f.start();
  for (let i = 0; i < 7; i++) await f.call({ action: "ask", question: `PRIVATE TITLE ${i}` }, `index-${i}`);
  const first = f.handlers.get("before_agent_start")({}, f.ctx).message;
  assert.doesNotMatch(first.content, /PRIVATE TITLE|\[this session\]/);
  assert.match(first.content, /Q1, Q2, Q3, Q4, Q5 \(\+2 more\)/);
  f.entries.push({ type: "custom_message", ...first });
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined, "the two that the row only counted are not announced as changes");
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
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "EXACT answer" });
  await f.call({ action: "list", status: "all" }, "list");
  const read = await f.call({ action: "get", id: "Q1" }, "get");
  assert.equal(read.details.question, "[this session] is literal question text", "stored question text is never silently stripped");
  f.tick(); f.start(); f.tick();
  assert.equal(f.messages.length, 0);
  external.resolve("project-a", "Q1", 2, { status: "answered", answer: "REVISED answer" });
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
  const inherited = f.handlers.get("context_with_system")({ messages: [original] }, f.ctx).messages;
  const foreign = { ...original, details: { ...original.details, project: "another-project" } };
  const projected = f.handlers.get("context_with_system")({ messages: [original, foreign] }, f.ctx).messages;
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
  const projected = f.handlers.get("context_with_system")({ messages: [original, malformed, index] }, f.ctx).messages;
  assert.ok(projected.every(m => !m.content.includes("HISTORICAL_APPROVAL")));
  assert.ok(projected.some(m => m.content.includes("verification is unavailable")));
});

// Specified by the user (inbox Q534 of project ponygirls): a notice is checked by the first request of the session that
// carries it; every later request sends what that one sent, whatever the item has become.
const projecting = (f) => (messages) => f.handlers.get("context_with_system")({ messages }, f.ctx).messages;
const outcomesOf = (f) => f.entries.filter((e) => e.type === "custom" && e.customType === "inbox-notice-outcome")
  .map((e) => [e.data.recipientSessionId, e.data.id, e.data.revision, e.data.kind, e.data.content === undefined ? "its own text" : "a text"]);
const noticeAt = (f, index) => ({ role: "custom", ...f.messages[index].message });

test("a notice that was current at its first request stands unchanged when a later notice of the item arrives", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  assert.equal(project([first])[0], first, "the message itself: nothing of it is replaced");
  await f.command("answer Q1 SECOND");
  const second = noticeAt(f, 1);
  const later = project([first, second]);
  assert.deepEqual(later.map((m) => m.content), [first.content, second.content]);
  assert.equal(later[0], first, "the earlier notice still says FIRST, as its first request sent it");
  assert.equal(later[1], second);
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "current", "its own text"], ["origin", "Q1", 3, "current", "its own text"]]);
});

test("a superseded notice keeps the text of its first request when the item changes again", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  await f.command("answer Q1 SECOND");
  const first = noticeAt(f, 0);
  const once = project([first]);
  assert.equal(once[0].content, "Decision Q1: historical revision 2 is superseded. Current status: answered (revision 3). Do not act on the historical answer. Use inbox get for current details.");
  await f.command("answer Q1 THIRD");
  assert.deepEqual(project([first]), once, "the text names revision 3, the item's state when the notice was checked");
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "superseded", "a text"]]);
});

test("a notice that could not be verified at its first request keeps the warning when storage returns", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  f.setUnavailable(true);
  const once = project([first]);
  assert.match(once[0].content, /^Inbox verification is unavailable\./);
  f.setUnavailable(false);
  assert.deepEqual(project([first]), once);
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "unverified", "a text"]]);
});

test("a notice left out because a tool result showed the item in full stays out", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  await f.call({ action: "get", id: "Q1" }, "get");
  const read = f.entries.at(-1).message;
  assert.deepEqual(project([read, first]), [read]);
  assert.deepEqual(project([first]), [], "also in a request that no longer carries the tool result");
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "read", "its own text"]]);
});

test("of two notices of one item that a request carries for the first time, the earlier stays out", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 OLD");
  await f.command("answer Q1 NEW");
  const [old, current] = [noticeAt(f, 0), noticeAt(f, 1)];
  assert.deepEqual(project([old, current]), [current]);
  assert.deepEqual(project([old]), []);
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "earlier", "its own text"], ["origin", "Q1", 3, "current", "its own text"]]);
});

test("of several notices of one item version the first counts, whenever the others arrive", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  const again = { ...first, timestamp: 2 };
  // Both in the first request that carries them: the answer is sent once, by the first.
  assert.deepEqual(project([first, again]), [first]);
  // And a repetition that arrives later changes nothing that was sent.
  assert.deepEqual(project([first, again, { ...first, timestamp: 3 }]), [first]);
  await f.command("answer Q1 SECOND");
  const second = noticeAt(f, 1);
  assert.deepEqual(project([first, again, second]).map((m) => m.content), [first.content, second.content]);
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "current", "its own text"], ["origin", "Q1", 3, "current", "its own text"]]);
});

test("a fork decides the notices it inherits itself, and they stay as it decided", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  assert.equal(project([first])[0], first);
  f.ctx.sessionManager.getSessionId = () => "fork"; f.start();
  const inherited = project([first]);
  assert.match(inherited[0].content, /Origin: other session/);
  assert.match(inherited[0].content, /FIRST/);
  assert.match(first.content, /Origin: current session/, "the journaled notice is not written to");
  await f.command("answer Q1 SECOND");
  assert.deepEqual(project([first]), inherited, "the fork's own decision stands, not the origin's and not a new one");
  assert.deepEqual(outcomesOf(f), [["origin", "Q1", 2, "current", "its own text"], ["fork", "Q1", 2, "current", "a text"]]);
});

test("the outcomes are read from the journal after a restart of the extension", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  f.setUnavailable(true);
  const once = project([first]);
  f.setUnavailable(false);
  f.start();
  assert.deepEqual(project([first]), once, "a new binding of the same session reads what the earlier one recorded");
  assert.equal(outcomesOf(f).length, 1, "and records nothing again");
});

test("an outcome that cannot be recorded holds while the session runs, and the user is told once", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  f.pi.appendEntry = () => { throw new Error("append denied"); };
  f.setUnavailable(true);
  const once = project([first]);
  assert.match(once[0].content, /^Inbox verification is unavailable\./);
  f.setUnavailable(false);
  await f.command("answer Q1 SECOND");
  const second = noticeAt(f, 1);
  assert.deepEqual(project([first, second]).map((m) => m.content), [once[0].content, second.content]);
  const told = f.notifications.filter((n) => /could not be recorded/.test(n.message));
  assert.deepEqual(told.map((n) => [n.level, /append denied/.test(n.message)]), [["warning", true]]);
  assert.deepEqual(outcomesOf(f), []);
});

test("with a journal whose outcome records cannot be read, no notice is verified and nothing is decided", async (t) => {
  const f = fixture(t); f.start(); const project = projecting(f);
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const first = noticeAt(f, 0);
  f.entries.push({ type: "custom", customType: "inbox-notice-outcome", data: { version: 1, project: "project-a", recipientSessionId: "origin", id: "Q9", revision: 2, kind: "withdrawn" } });
  const shown = project([first]);
  assert.match(shown[0].content, /^Inbox verification is unavailable\./);
  assert.doesNotMatch(shown[0].content, /FIRST/);
  assert.deepEqual(outcomesOf(f).map((row) => row[1]), ["Q9"], "nothing is recorded beside the record that cannot be read");
  f.tick();
  assert.match(f.notifications.at(-1).message, /Invalid inbox notice outcome/);
  assert.equal(f.notifications.at(-1).level, "error");
});

test("automatic index projection is scoped to the project and recipient session", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Current" }, "ask");
  const current = { role: "custom", ...f.handlers.get("before_agent_start")({}, f.ctx).message };
  const foreign = { ...current, details: { ...current.details, project: "foreign-project" } };
  const parent = { ...current, details: { ...current.details, recipientSessionId: "parent-session" } };
  const miscounted = { ...current, details: { ...current.details, counted: [{}] } };
  const input = [foreign, parent, miscounted, current];
  assert.deepEqual(f.handlers.get("context_with_system")({ messages: input }, f.ctx).messages, [current]);
  assert.equal(input.length, 4, "raw inherited transcript is not mutated");
});

test("historical answer revisions do not replay identical current answers", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 OLD");
  await f.command("answer Q1 NEW");
  const messages = f.messages.map(({ message }) => ({ role: "custom", ...message }));
  const projected = f.handlers.get("context_with_system")({ messages }, f.ctx).messages;
  assert.equal(projected.filter((m) => m.content.includes("NEW")).length, 1);
  assert.ok(projected.every((m) => !m.content.includes("OLD")));
});

test('trusted project and session controls preserve the manual inbox and inherited global preference', async t => {
  const f = fixture(t); f.ctx.isProjectTrusted = () => true; f.start();
  const question = await f.call({ action: 'ask', question: 'Retained question' }, 'ask');
  await f.command('project off'); assert.equal(f.active().includes('inbox'), false);
  await f.command('status'); assert.match(f.notifications.at(-1).message, /project override/);
  await f.command(question.details.id); assert.match(f.notifications.at(-1).message, /Retained question/);
  await f.command('session on'); assert.equal(f.active().includes('inbox'), true);
  await f.command('session inherit'); assert.equal(f.active().includes('inbox'), false);
  await f.command('project inherit'); assert.equal(f.active().includes('inbox'), true);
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
  await f.command('settings'); assert.equal(openings, 2); assert.equal(f.active().includes('inbox'), false);
  assert.equal(f.entries.filter(entry => entry.customType === 'ponygirls.decisions.setting').at(-1).data.enabled, false);
});

test("nonblocking ask creates project questions and a bottom-left badge, list/get do not answer", async (t) => {
  const f = fixture(t);
  f.start();
  const result = await f.call({ action: "ask", question: "Which storage?", context: "Concurrent sessions", options: ["SQLite", "JSONL"], recommendation: "SQLite" }, "call-1");
  assert.equal(result.details.id, "Q1");
  assert.equal(result.details.status, "pending");
  const [key, factory, options] = f.widgets.at(-1);
  assert.equal(key, "inbox");
  assert.equal(options.placement, "borderBottomLeft");
  const theme = { bg: (_color, s) => s, fg: (_color, s) => s };
  assert.equal(factory({ requestRender() {} }, theme).render(80)[0], " 📥 1 ");
  assert.equal(f.shortcuts.get("ctrl+alt+d").description, "Open the inbox");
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
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  const input = { question: "Other question", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "other" };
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
  const all = (await f.call({ action: "list", status: "all" }, "history")).details.items;
  assert.deepEqual(all.map((q) => [q.id, q.status]), [["Q1", "answered"], ["Q2", "dismissed"]]);
  assert.deepEqual((await f.call({ action: "list", status: "answered" }, "answered")).details.items.map((q) => q.id), ["Q1"]);
  assert.deepEqual((await f.call({ action: "list", status: "dismissed" }, "dismissed")).details.items.map((q) => q.id), ["Q2"]);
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
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "Newer user answer" });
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
    [{ action: "dismiss", id: "Q1", revision: 1, answer: "Do not discard" }, /answer belongs to answer or respond, not to dismiss/],
    [{ action: "answer", id: "Q0", revision: 1, answer: "yes" }, /item ID/],
    [{ action: "dismiss", id: "Q2", revision: 1 }, /not found/],
    [{ action: "dismiss", id: "Q1", revision: 0 }, /revision must be/],
  ]) await assert.rejects(f.call(params, "invalid"), error);
  assert.equal((await f.call({ action: "get", id: "Q1" }, "unchanged")).details.revision, 1);
  await f.command("off");
  for (const action of ["answer", "dismiss"]) {
    await assert.rejects(f.call({ action, id: "Q1", revision: 1, ...(action === "answer" ? { answer: "yes" } : {}) }, "disabled"), /disabled/i);
  }
});

test("list and get share the short session reference without changing origin, delivery or question text", async t => {
  const f = fixture(t);
  const origin = crypto.randomUUID(), call = crypto.randomUUID();
  f.ctx.sessionManager.getSessionId = () => origin;
  f.start();
  await f.call({ action: "ask", question: origin }, call);
  const listed = JSON.parse((await f.call({ action: "list" }, "list")).content[0].text).items[0];
  const result = await f.call({ action: "get", id: listed.id }, "get");
  const shown = JSON.parse(result.content[0].text);
  assert.match(shown.sessionId, /^#\d+$/);
  assert.equal(listed.sessionId, shown.sessionId);
  assert.equal(shown.question, origin);
  assert.ok(!result.content[0].text.includes(call));
  assert.deepEqual([result.details.sessionId, result.details.toolCallId, shown.isCurrentSession], [origin, call, true]);
});

test("unavailable session references do not hide an inbox mutation behind a failed call", async t => {
  let offline = true;
  const f = fixture(t, { sessionReference(id) { if (offline) throw new Error('unavailable'); return id; } });
  f.start();
  await f.call({ action: 'ask', question: 'Choose' }, 'origin');
  await assert.rejects(f.call({ action: 'answer', id: 'Q1', revision: 1, answer: 'yes' }, 'answer'), /unavailable/);
  offline = false;
  const current = await f.call({ action: 'get', id: 'Q1' }, 'inspect');
  assert.equal(current.details.status, 'pending');
});

test("origin session is persisted and current-session markers follow session switches and resume", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Origin question" }, "own");
  await f.command("answer Q1 Keep the origin");
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  const assertSession = async (sessionId, expected) => {
    f.ctx.sessionManager.getSessionId = () => sessionId;
    f.start();
    const listed = (await f.call({ action: "list", status: "all" }, "list")).details.items;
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
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "external answer" });
  const input = { question: "Other", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "other" };
  const other = external.ask("project-a", input);
  external.resolve("project-a", other.id, 1, { status: "answered", answer: "not for origin" });
  const foreign = external.ask("project-b", { ...input, sessionId: "origin" });
  external.resolve("project-b", foreign.id, 1, { status: "answered", answer: "foreign answer" });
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
  const transformed = f.handlers.get("context_with_system")({ messages: [original] }, f.ctx);
  assert.match(transformed.messages[0].content, /verification is unavailable/);
  assert.doesNotMatch(transformed.messages[0].content, /Historical approval/);
  assert.match(original.content, /Historical approval/, "historical transcript event remains unchanged");
});

test("list paginates summaries, filter defaults pending, shutdown stops the watch", async (t) => {
  const f = fixture(t); f.start();
  for (let i = 0; i < 12; i++) await f.call({ action: "ask", question: `Question ${i}` }, `call-${i}`);
  const first = (await f.call({ action: "list" }, "list")).details;
  assert.equal(first.items.length, 10);
  assert.equal(first.nextOffset, 10);
  assert.equal("context" in first.items[0], false);
  const second = (await f.call({ action: "list", offset: 10 }, "list")).details;
  assert.equal(second.items.length, 2);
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
  const store = new SqliteInboxStore(f.path);
  t.after(() => store.close());
  for (const [index, [sessionId, minute]] of [["other", 1], ["origin", 4], ["other", 0], ["origin", 2], ["origin", 4], ["origin", 3]].entries()) {
    t.mock.timers.setTime(start + minute * 60_000);
    store.ask("project-a", { question: `Question ${index + 1}?`, context: "", options: [], recommended: [], recommendation: "", sessionId, toolCallId: `question-${index}` });
  }
  t.mock.timers.setTime(start + 5 * 60_000);
  store.resolve("project-a", "Q4", 1, { status: "answered", answer: "Saved answer" });

  const pending = ["Q6", "Q2", "Q5", "Q1", "Q3"];
  const all = ["Q4", ...pending];
  await t.test("tool pagination applies to the ordered, status-filtered list", async () => {
    const first = (await f.call({ action: "list", limit: 2 }, "first")).details;
    assert.deepEqual(first.items.map(q => q.id), pending.slice(0, 2));
    assert.equal(first.nextOffset, 2);
    const next = (await f.call({ action: "list", offset: first.nextOffset }, "next")).details;
    assert.deepEqual(next.items.map(q => q.id), pending.slice(2));
    assert.equal(next.nextOffset, null);
    const history = (await f.call({ action: "list", status: "all" }, "history")).details;
    assert.deepEqual(history.items.map(q => q.id), all);
  });
  await t.test("non-TUI command summaries", async () => {
    await f.command("");
    assert.deepEqual(Array.from(f.notifications.at(-1).message.matchAll(/^(Q\d+) \[/gm), m => m[1]), all);
  });
  await t.test("question-ID suggestions keep their status filters", () => {
    assert.deepEqual(f.completions("q").map(item => item.label), all);
    assert.deepEqual(f.completions("answer ").map(item => item.label), pending);
  });
  await t.test("the pending tab keeps the inbox order, the all tab lists newest first, and the selection is retained on toggle", async () => {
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
      // By creation time, newest first; Q2 and Q5 were created in the same minute, the higher number first.
      assert.deepEqual(rowIds(), ["Q5", "Q2", "Q6", "Q4", "Q1", "Q3"]);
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
  const transformed = f.handlers.get("context_with_system")({ messages: [original] }, f.ctx);
  assert.match(transformed.messages[0].content, /verification is unavailable/);
  assert.doesNotMatch(transformed.messages[0].content, /Historical approval/);
});

// Specified behavioral/blackbox-group: user commands and model-facing effects.
test("session OFF hides the tool and suppresses badges, reminders and answer wake-ups without losing questions", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Keep this question" }, "own");
  assert.ok(f.active().includes("inbox"));
  await f.command("off");
  assert.deepEqual(f.preferences.read(), { enabled: true });
  assert.equal(f.tool().exposure, "hidden");
  assert.ok(!f.active().includes("inbox"));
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
  assert.ok(f.active().includes("inbox"));
  assert.equal(f.messages.length, 1, "missed answers are delivered on re-enable");
  assert.match(f.messages[0].message.content, /Kept while disabled/);
  f.tick(); assert.equal(f.messages.length, 1);
});

test("disabled context omits automatic inbox messages without mutating transcript history", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending" }, "own");
  const reminder = { role: "custom", ...f.handlers.get("before_agent_start")({}, f.ctx).message };
  await f.command("answer Q1 Old answer");
  const answer = { role: "custom", ...f.messages[0].message };
  const user = { role: "user", content: "Continue independent work" };
  await f.command("off");
  const messages = [user, reminder, answer];
  assert.deepEqual(f.handlers.get("context_with_system")({ messages }, f.ctx).messages, [user]);
  assert.match(answer.content, /Old answer/);
  assert.equal(messages.length, 3);
});

test("global defaults are observed on requests and polls; explicit session settings take precedence", async (t) => {
  const f = fixture(t); f.start();
  await f.command("status"); assert.match(f.notifications.at(-1).message, /ON.*inherited global default/);
  await f.command("default off");
  assert.deepEqual(f.preferences.read(), { enabled: false });
  assert.ok(!f.active().includes("inbox"));
  await f.command("on");
  assert.deepEqual(f.preferences.read(), { enabled: false });
  await f.command("status"); assert.match(f.notifications.at(-1).message, /ON.*session override; global default OFF/);
  await f.command("inherit");
  assert.ok(!f.active().includes("inbox"));
  f.preferences.write({ enabled: true }); f.tick();
  assert.ok(f.active().includes("inbox"));
  await f.command("off");
  f.preferences.write({ enabled: false }); f.tick();
  f.preferences.write({ enabled: true });
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined);
  assert.ok(!f.active().includes("inbox"));
  await f.command("inherit"); assert.ok(f.active().includes("inbox"));
  f.preferences.write({ enabled: false });
  f.handlers.get("context_with_system")({ messages: [] }, f.ctx);
  assert.ok(!f.active().includes("inbox"));
});

test("session controls survive restart and branch navigation while new session IDs inherit", async (t) => {
  const f = fixture(t); f.start();
  await f.command("off"); f.start();
  assert.ok(!f.active().includes("inbox"));
  f.handlers.get("session_tree")({}, f.ctx);
  assert.ok(!f.active().includes("inbox"));
  f.ctx.sessionManager.getSessionId = () => "fork"; f.start();
  assert.ok(f.active().includes("inbox"));
  f.ctx.sessionManager.getSessionId = () => "origin"; f.start();
  assert.ok(!f.active().includes("inbox"));
  await f.command("inherit"); assert.ok(f.active().includes("inbox"));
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
  assert.ok(f.active().includes("inbox"));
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
  f.handlers.get("context_with_system")({ messages: [] }, f.ctx);
  assert.deepEqual(f.active(), ["bash"]);
  await f.command("on"); assert.ok(f.active().includes("inbox"));
  f.setActive(["bash"]);
  f.handlers.get("session_tree")({}, f.ctx);
  assert.ok(f.active().includes("inbox"));
});

test("corrupt session override stops automation and a later explicit setting repairs it", async (t) => {
  const f = fixture(t); f.start();
  f.entries.push({ type: "custom", customType: "ponygirls.decisions.setting", data: { version: 1, sessionId: "origin", enabled: "false" } });
  f.tick();
  assert.equal(f.tool().exposure, "hidden");
  assert.match(f.notifications.at(-1).message, /session setting/);
  await f.command("inherit");
  assert.ok(f.active().includes("inbox"));
  f.pi.appendEntry = () => { throw new Error("append denied"); };
  await f.command("off");
  assert.equal(f.notifications.at(-1).level, "error");
  assert.match(f.notifications.at(-1).message, /append denied/);
  assert.ok(f.active().includes("inbox"));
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
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.ask("project-a", { question: "Other", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "other" });
  f.tick();
  assert.equal(mounted.current(), badge);
  assert.match(badge.render(100)[0], /📥 2/);
  assert.match(badge.renderCompact(20), /📥2/);
  assert.ok(mounted.renders() > 0);
  badge.handleMouse({ type: "click", button: "left" });
  t.mock.timers.tick(60_000);
  f.tick();
  assert.match(pane.render(120).join("\n"), /created 1m ago/);
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "External answer" });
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
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "External answer" });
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

// Regression: with the inbox open, every poll asked for a frame of the whole interface.
test("polls with the inbox open ask for a frame when a stored item or a shown age changed, and not otherwise", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-11-06T15:00:10Z") });
  const f = fixture(t);
  f.ctx.mode = "tui";
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text, bold: (text) => text, italic: (text) => text, underline: (text) => text, strikethrough: (text) => text };
  let pane, frames = 0;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => { pane = factory({ terminal: { rows: 30 }, requestRender() { frames++; } }, theme, {}, resolve); });
  f.start();
  await f.call({ action: "ask", question: "Pick a label" }, "label");
  const command = f.command("");
  pane.render(100);
  f.tick();
  const before = frames, reads = f.reads();
  for (let i = 0; i < 20; i++) { t.mock.timers.tick(1_000); f.tick(); }
  assert.equal(frames, before, "twenty polls inside one minute of the shown ages");
  assert.deepEqual(f.reads(), reads);
  t.mock.timers.tick(40_000);
  f.tick();
  assert.equal(frames, before + 1, "the question turns one minute old");
  assert.match(pane.render(100).join("\n"), /created 1m ago/);
  f.tick();
  assert.equal(frames, before + 1);
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.request("project-a", { request: "Merge it", instructions: "", context: "", marker: null, sessionId: "other", toolCallId: "other" });
  f.tick();
  assert.equal(frames, before + 2, "another session's request appears");
  assert.match(pane.render(100).join("\n"), /OA1\s+! pending/);
  await f.command("off");
  const off = frames;
  pane.render(100);
  for (let i = 0; i < 5; i++) { t.mock.timers.tick(1_000); f.tick(); }
  assert.equal(frames, off, "the inbox stays open while its automation is off, and is polled the same way");
  pane.handleInput("\x1b");
  await command;
});

test("the badge is repainted when its counts change", async (t) => {
  const f = fixture(t), mounted = mountedBadges(f);
  f.start();
  await f.call({ action: "ask", question: "First" }, "first");
  const renders = mounted.renders();
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.ask("project-a", { question: "Other", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "other" });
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

// Specified by the user: an agent that needs the operator to do something posts an operator action into the inbox.
test("an operator action is requested without blocking, counted by the badge, and listed and read with its kind", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-11-06T15:00:00Z") });
  const f = fixture(t); f.start();
  const result = await f.call({ action: "request", request: "Merge MR !12", instructions: "Press **Merge**.", context: "Part 2 waits on it." }, "request-1");
  assert.deepEqual([result.details.id, result.details.kind, result.details.status, result.details.note], ["OA1", "action", "pending", null]);
  assert.match(result.content[0].text, /^OA1 created \(pending\)/);
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text };
  assert.equal(f.widgets.at(-1)[1]({ requestRender() {} }, theme).render(80)[0], " 📥 1 ");
  assert.equal((await f.call({ action: "request", request: "Another text, same call" }, "request-1")).details.id, "OA1", "a repeated call creates nothing");
  t.mock.timers.tick(1); // A question created at the same millisecond would sort first.
  assert.equal((await f.call({ action: "ask", question: "And a question?" }, "ask-1")).details.id, "Q1");
  const listed = (await f.call({ action: "list" }, "list")).details;
  assert.deepEqual(listed.items, [
    { id: "OA1", kind: "action", request: "Merge MR !12", status: "pending", revision: 1, sessionId: "origin", isCurrentSession: true },
    { id: "Q1", kind: "question", question: "And a question?", status: "pending", revision: 1, sessionId: "origin", isCurrentSession: true },
  ]);
  assert.equal(f.widgets.at(-1)[1]({ requestRender() {} }, theme).render(80)[0], " 📥 2 ");
  const read = (await f.call({ action: "get", id: "oa1" }, "get")).details;
  assert.deepEqual([read.instructions, read.context, read.note, read.isCurrentSession], ["Press **Merge**.", "Part 2 waits on it.", null, true]);
  assert.equal(JSON.parse((await f.call({ action: "get", id: "OA1" }, "get-2")).content[0].text).request, "Merge MR !12");
  await f.command("");
  assert.equal(f.notifications.at(-1).message, "OA1 [pending] Merge MR !12\nOrigin: current session\nQ1 [pending] And a question?\nOrigin: current session");
  await f.command("oa1");
  assert.equal(JSON.parse(f.notifications.at(-1).message).instructions, "Press **Merge**.");
  assert.deepEqual(f.completions("done ").map((item) => item.value), ["done OA1 "]);
  assert.equal(f.messages.length, 0, "nothing was reported yet");
});

test("the user's report on an action reaches the requesting session once, with the note and with what it does not allow", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "request", request: "Merge MR !12" }, "request");
  await f.command("done OA1 Merged; pipeline #7 is green");
  assert.equal(f.messages.length, 1);
  assert.deepEqual(f.messages[0].options, { triggerTurn: true, deliverAs: "steer" });
  assert.equal(f.messages[0].message.customType, "inbox-notice");
  assert.equal(f.messages[0].message.content, [
    "Operator action update\nProject: project-a\nID: OA1\nRevision: 2\nStatus: done\nOrigin: current session",
    "Requested action:\nMerge MR !12",
    "The user reports this action as done.",
    "User's note:\nMerged; pipeline #7 is green",
    "Check the result where it can be observed before relying on it. A report on this action gives no broader authorization.",
  ].join("\n\n"));
  assert.equal(f.widgets.at(-1)[1], undefined, "nothing is pending any more");
  f.tick(); f.tick();
  assert.equal(f.messages.length, 1);
  await f.command("reopen OA1");
  assert.match(f.messages[1].message.content, /Status: pending[\s\S]*The user reopened this request\. Any previous report has been withdrawn; the action is pending again\.$/);
  assert.equal((await f.call({ action: "get", id: "OA1" }, "get")).details.note, null);
  await f.command("dismiss OA1 Not needed: the export goes elsewhere");
  assert.match(f.messages[2].message.content, /Status: dismissed[\s\S]*The user dismissed this request: the action was not performed\.\n\nUser's note:\nNot needed: the export goes elsewhere\n\nThis is not approval to perform the action or to reach its effect another way\.$/);
  await f.command("done OA1");
  assert.match(f.messages[3].message.content, /The user reports this action as done\.\n\nCheck the result/, "no note, no note section");
  assert.equal(f.messages.length, 4);
  f.entries.push(...f.messages.map(({ message }) => ({ type: "custom_message", ...message })));
  f.start(); f.tick();
  assert.equal(f.messages.length, 4, "journaled notices are receipts after a restart");
});

test("another session's report on this session's action is discovered; its own actions do not wake this one", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "request", request: "Log in to GitLab" }, "own");
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  const theirs = external.request("project-a", { request: "Theirs", instructions: "", context: "", marker: null, sessionId: "other", toolCallId: "other" });
  external.resolve("project-a", theirs.id, 1, { status: "done", note: "not for origin" });
  const foreign = external.request("project-b", { request: "Foreign", instructions: "", context: "", marker: null, sessionId: "origin", toolCallId: "foreign" });
  external.resolve("project-b", foreign.id, 1, { status: "done", note: "another project" });
  f.tick();
  assert.equal(f.messages.length, 0);
  external.resolve("project-a", "OA1", 1, { status: "dismissed", note: "Use the cached result" });
  f.tick();
  assert.equal(f.messages.length, 1);
  assert.match(f.messages[0].message.content, /ID: OA1[\s\S]*Use the cached result/);
  const index = f.handlers.get("before_agent_start")({}, f.ctx).message;
  assert.equal(index.customType, "inbox-index");
  assert.match(index.content, /^Inbox — same project, index only\nDone in other sessions: OA2\n/);
  assert.doesNotMatch(index.content, /OA1|Theirs|not for origin/);
});

test("comments and blockers on either kind are open updates, not resolutions or approvals", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.call({ action: "request", request: "Run the check", marker: "/x/block.done" }, "request");
  const followUp = "Can the reviewer check this?\nThe rollout waits.";
  await f.command(`comment Q1 ${followUp}`);
  assert.equal(f.messages[0].message.details.status, "pending");
  assert.ok(f.messages[0].message.content.includes(followUp));
  const blocked = await f.call({ action: "block", id: "OA1", revision: 1, comment: "Awaiting sign-off" }, "explicit-block");
  assert.deepEqual([blocked.details.status, blocked.details.note, blocked.details.blocker], ["blocked", null, "Awaiting sign-off"]);
  f.files.add("/x/block.done"); f.tick();
  assert.equal(f.messages.length, 1, "a recorded chat update does not wake the same session again");
  const state = (await f.call({ action: "list" }, "pending")).details;
  assert.deepEqual(state.items.map(({ id, status }) => [id, status]).sort(), [["OA1", "blocked"], ["Q1", "pending"]]);
  assert.deepEqual((await f.call({ action: "list", status: "blocked" }, "blocked")).details.items.map(({id}) => id), ["OA1"]);
  await assert.rejects(f.call({ action: "comment", id: "OA1", revision: 1, comment: "Stale" }, "stale"), /changed \(expected revision 1, current 2\)/);
  const blockedFollowUp = "Requested sign-off this morning";
  await f.command(`comment OA1 ${blockedFollowUp}`);
  assert.equal(f.messages[1].message.details.status, "blocked");
  assert.ok(f.messages[1].message.content.includes(blockedFollowUp));
  assert.ok(f.messages[1].message.content.includes(blocked.details.blocker));
  await f.command("unblock OA1");
  assert.match(f.messages[2].message.content, /Status: pending[\s\S]*The user cleared the blocker/);
  f.tick();
  assert.equal(f.messages.length, 3, "a stale marker cannot report completion after unblocking");
  const read = (await f.call({ action: "get", id: "OA1" }, "read-now")).details;
  assert.deepEqual([read.status, read.note, read.blocker, read.activity.map((entry) => entry.kind)], ["pending", null, null, ["block", "comment", "unblock"]]);
});

test("following up on closed decisions does not announce a new answer or completion report", async (t) => {
  const f = fixture(t); f.start();
  const question = (await f.call({ action: "ask", question: "Proceed?" }, "ask")).details;
  const action = (await f.call({ action: "request", request: "Run the check" }, "request")).details;
  const resolved = [
    (await f.call({ action: "answer", id: question.id, revision: question.revision, answer: "Previous permission" }, "resolve")).details,
    (await f.call({ action: "done", id: action.id, revision: action.revision, note: "Previous completion report" }, "done")).details,
  ];
  for (const [index, item] of resolved.entries()) {
    const text = `Can the user review the result of ${item.id}?`;
    await f.command(`${index === 0 ? "follow-up" : "comment"} ${item.id} ${text}`);
    const sent = f.messages[index].message;
    assert.deepEqual([sent.details.id, sent.details.status], [item.id, item.status]);
    assert.ok(sent.content.includes(text));
    assert.ok(!sent.content.includes(item.answer ?? item.note), "the notice does not deliver the old outcome as a new one");
    const saved = (await f.call({ action: "get", id: item.id }, `read-${index}`)).details;
    assert.deepEqual([saved.status, saved.answer ?? saved.note, saved.activity.at(-1).comment], [item.status, item.answer ?? item.note, text]);
  }
});

test("answer follow-up receipts track the discussion across read-state changes, not the item's CAS revision", async (t) => {
  const f = fixture(t); f.start();
  const { details: answer } = await f.call({ action: "respond", question: "Why?", answer: "Because." }, "respond");
  const text = "Would it also apply on Fridays?";
  const { details: followed } = await f.call({ action: "follow-up", id: answer.id, revision: answer.revision, comment: text }, "follow-up");
  assert.deepEqual([followed.status, followed.answer, followed.activity.at(-1).comment], [answer.status, answer.answer, text]);
  await f.command(`viewed ${answer.id}`);
  f.start();
  assert.equal(f.messages.length, 0, "recording the user's chat follow-up already showed it to the originating model");
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  const current = external.get(answer.project, answer.id);
  const next = external.discuss(answer.project, answer.id, current.revision, { kind: "comment", comment: "Not in the original chat." });
  f.tick();
  const admitted = { role: "custom", ...f.messages[0].message };
  await f.command(`unread ${answer.id}`);
  const latest = await f.call({ action: "get", id: answer.id }, "read-latest");
  assert.notEqual(latest.details.revision, next.revision);
  const read = f.entries.at(-1).message;
  const projected = f.handlers.get("context_with_system")({ messages: [admitted, read] }, f.ctx).messages;
  assert.deepEqual(projected, [read], "a full read suppresses an admitted notice for the same follow-up despite a read-state change");
});

test("a legacy read at the same numeric revision does not acknowledge the blocker or its removal", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  const external = new SqliteInboxStore(f.path), legacy = new LegacyStore(f.path);
  t.after(() => { external.close(); legacy.close(); });
  const writeOldRead = () => {
    const item = legacy.get("project-a", "Q1");
    const message = { role: "toolResult", toolName: "inbox", content: [{ type: "text", text: JSON.stringify(item) }] };
    f.entries.push({ type: "message", message });
    return message;
  };
  const blocked = external.discuss("project-a", "Q1", 1, { kind: "block", comment: "Review outstanding" });
  const legacyRead = writeOldRead();
  f.start(); f.tick();
  assert.equal(f.messages.length, 1, "the old read did not see the blocker");
  assert.match(f.messages[0].message.content, /Current blocker:\nReview outstanding/);
  const message = { role: "custom", ...f.messages[0].message };
  f.entries.push({ type: "custom_message", ...f.messages[0].message });
  const projection = f.handlers.get("context_with_system")({ messages: [legacyRead, message] }, f.ctx).messages;
  assert.equal(projection.length, 2, "the legacy read does not suppress the new notice in the provider context");
  external.discuss("project-a", "Q1", blocked.revision, { kind: "unblock" });
  writeOldRead();
  f.start(); f.tick();
  assert.equal(f.messages.length, 2, "even a legacy read with the same pending status did not see the unblock");
  assert.match(f.messages[1].message.content, /The user cleared the blocker/);
});

test("older discussion pages do not acknowledge an unread current update, and other sessions get index entries only", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "How shall we proceed?" }, "ask");
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.request("project-a", { request: "Other request", instructions: "", context: "", marker: null, sessionId: "elsewhere", toolCallId: "other" });
  external.discuss("project-a", "OA1", 1, { kind: "block", comment: "OTHER BLOCKER" });
  let item = external.discuss("project-a", "Q1", 1, { kind: "block", comment: "OWN BLOCKER" });
  for (let i = 1; i <= 6; i++) item = external.discuss("project-a", "Q1", item.revision, { kind: "comment", comment: `DISCUSSION ${i}` });
  const older = (await f.call({ action: "get", id: "Q1", offset: 5 }, "older")).details;
  assert.deepEqual(older.activity.map(({comment}) => comment), ["OWN BLOCKER", "DISCUSSION 1"]);
  assert.equal(older.nextActivityOffset, null);
  f.tick();
  assert.equal(f.messages.length, 1, "an older page did not suppress the current update");
  const message = f.messages[0].message;
  assert.match(message.content, /Current blocker:\nOWN BLOCKER[\s\S]*DISCUSSION 6/);
  assert.doesNotMatch(message.content, /DISCUSSION 1|OTHER BLOCKER/);
  const index = f.handlers.get("before_agent_start")({}, f.ctx).message;
  assert.match(index.content, /Blocked in other sessions: OA1/);
  assert.doesNotMatch(index.content, /OTHER BLOCKER|DISCUSSION/);
  const latest = (await f.call({ action: "get", id: "Q1" }, "latest")).details;
  assert.equal(latest.nextActivityOffset, 5);
  assert.equal(latest.activity.at(-1).comment, "DISCUSSION 6");
  assert.equal(latest.blocker, "OWN BLOCKER");
  f.start(); f.tick();
  assert.equal(f.messages.length, 1, "a current read remains a receipt after reload");
});

test("an action with a marker is closed when the marker appears, and its session is told once that nobody reported it", async (t) => {
  const f = fixture(t); f.start();
  const marker = "/tmp/exchange/u/job-1.done";
  const made = await f.call({ action: "request", request: "Run the exchange script job-1", instructions: 'bash "/tmp/exchange/u/job-1.sh"', marker }, "marked");
  assert.deepEqual([made.details.id, made.details.marker, made.details.status], ["OA1", marker, "pending"]);
  assert.match(made.content[0].text, /^OA1 created \(pending\)\. When \/tmp\/exchange\/u\/job-1\.done appears, the inbox closes it and resumes this session: arm no other watcher for it and do not close it yourself\./);
  await f.call({ action: "request", request: "Merge the request" }, "unmarked");
  f.tick(); f.tick();
  assert.equal(f.messages.length, 0, "nothing is closed while the marker is not there");
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  assert.deepEqual(external.list("project-a").map((item) => `${item.id}:${item.status}`), ["OA1:pending", "OA2:pending"]);

  f.files.add(marker); f.tick();
  const closed = external.get("project-a", "OA1");
  assert.deepEqual([closed.status, closed.note, closed.revision, closed.closedOnMarker], ["done", null, 2, true]);
  assert.equal(external.get("project-a", "OA2").status, "pending", "an action without a marker waits for the user");
  assert.equal(f.messages.length, 1);
  assert.deepEqual(f.messages[0].options, { triggerTurn: true, deliverAs: "steer" });
  assert.deepEqual(f.messages[0].message.details.records, [{ id: "OA1", revision: 2, status: "done" }]);
  const text = f.messages[0].message.content;
  assert.match(text, /^Operator action update\nProject: project-a\nID: OA1\nRevision: 2\nStatus: done\nOrigin: current session\n\nRequested action:\nRun the exchange script job-1\n\n/);
  assert.ok(text.endsWith([
    "The inbox closed this request itself: its completion marker appeared (/tmp/exchange/u/job-1.done). The user did not report completion.",
    "The marker says that the action ended, not that it succeeded. Read its result before relying on it. An attempt that failed or was cancelled is over: another one needs a new request. This gives no broader authorization.",
  ].join("\n\n")), text);
  assert.doesNotMatch(text, /The user reports this action as done/);
  f.tick(); f.tick();
  assert.equal(f.messages.length, 1, "one notice for one closing");
  assert.equal(external.get("project-a", "OA1").revision, 2);
  const read = await f.call({ action: "get", id: "OA1" }, "read");
  assert.deepEqual([JSON.parse(read.content[0].text).closedOnMarker, JSON.parse(read.content[0].text).marker], [true, marker]);
});

test("a comment remains visible when the marker closes the action before the requesting session polls", async (t) => {
  const f = fixture(t); f.start();
  const marker = "/x/collected.done";
  await f.call({ action: "request", request: "Collect the sample", marker }, "ask");
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.discuss("project-a", "OA1", 1, { kind: "comment", comment: "Could we also review the timing before proceeding?" });
  f.files.add(marker);
  f.tick();
  assert.equal(f.messages.length, 1, "both writes are seen as one current update");
  assert.match(f.messages[0].message.content, /Recent discussion \(not a resolution\):[\s\S]*Could we also review the timing before proceeding\?/);
  assert.match(f.messages[0].message.content, /Status: done[\s\S]*The inbox closed this request itself: its completion marker appeared/);
  assert.equal(external.get("project-a", "OA1").closedOnMarker, true);
});

test("a marker closes no action of another session, none the user resolved or reopened, and none while automation is off", async (t) => {
  const f = fixture(t); f.start();
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  const theirs = external.request("project-a", { request: "Theirs", instructions: "", context: "", marker: "/x/theirs.done", sessionId: "other", toolCallId: "other" });
  f.files.add("/x/theirs.done"); f.tick();
  assert.equal(external.get("project-a", theirs.id).status, "pending", "its own session closes it");

  await f.call({ action: "request", request: "Dismissed before it ran", marker: "/x/dismissed.done" }, "dismissed");
  await f.command("dismiss OA2 Not needed after all");
  f.files.add("/x/dismissed.done"); f.tick();
  assert.deepEqual([external.get("project-a", "OA2").status, external.get("project-a", "OA2").revision], ["dismissed", 2]);

  await f.call({ action: "request", request: "Closed, then reopened", marker: "/x/reopened.done" }, "reopened");
  f.files.add("/x/reopened.done"); f.tick();
  assert.equal(external.get("project-a", "OA3").closedOnMarker, true);
  await f.command("reopen OA3");
  f.tick(); f.tick();
  assert.deepEqual([external.get("project-a", "OA3").status, external.get("project-a", "OA3").revision], ["pending", 3], "the user reopened it: the marker that is still there does not close it again");
  assert.match(f.messages.at(-1).message.content, /ID: OA3[\s\S]*The user reopened this request/);
  // A replay of the call that made it does not promise a closing that will not come.
  const replayed = await f.call({ action: "request", request: "Closed, then reopened", marker: "/x/reopened.done" }, "reopened");
  assert.match(replayed.content[0].text, /^OA3 created \(pending\)\. The user can report it done via \/inbox or chat;/);

  await f.call({ action: "request", request: "Requested, then automation goes off", marker: "/x/off.done" }, "off");
  await f.command("off");
  f.files.add("/x/off.done"); f.tick();
  assert.equal(external.get("project-a", "OA4").status, "pending");
  const before = f.messages.length;
  await f.command("on");
  assert.deepEqual([external.get("project-a", "OA4").status, external.get("project-a", "OA4").closedOnMarker], ["done", true], "on again, what waited is reconciled");
  assert.equal(f.messages.length, before + 1);
});

test("the user's resolution that lands while the marker is being acted on stands, and nothing is reported as a failure", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "request", request: "Run it", marker: "/x/race.done" }, "race");
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  f.hooks.beforeClose = () => { external.resolve("project-a", "OA1", 1, { status: "dismissed", note: "Cancelled it" }); f.hooks.beforeClose = null; };
  f.files.add("/x/race.done"); f.tick();
  const item = external.get("project-a", "OA1");
  assert.deepEqual([item.status, item.note, item.revision, item.closedOnMarker], ["dismissed", "Cancelled it", 2, false]);
  assert.deepEqual(f.notifications, []);
  assert.equal(f.messages.length, 1);
  assert.match(f.messages[0].message.content, /The user dismissed this request: the action was not performed\.[\s\S]*Cancelled it/);
});

test("a closing that fails is shown once as a storage fault and keeps nothing else from being closed or delivered", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "request", request: "Cannot be written", marker: "/x/fault.done" }, "fault");
  await f.call({ action: "request", request: "Can be written", marker: "/x/fine.done" }, "fine");
  await f.call({ action: "ask", question: "Answered elsewhere?" }, "question");
  const external = new SqliteInboxStore(f.path); t.after(() => external.close());
  external.resolve("project-a", "Q1", 1, { status: "answered", answer: "Yes" });
  f.hooks.beforeClose = (id) => { if (id === "OA1") throw new Error("test storage unavailable"); };
  f.files.add("/x/fault.done"); f.files.add("/x/fine.done"); f.tick();
  assert.deepEqual([external.get("project-a", "OA1").status, external.get("project-a", "OA2").status], ["pending", "done"], "the action after the failing one is closed");
  assert.deepEqual(f.messages.map(({ message }) => message.details.id).sort(), ["OA2", "Q1"], "what the store gives is delivered in the poll that failed to close");
  assert.deepEqual(f.notifications.map((item) => item.level), ["error"]);
  assert.match(f.notifications[0].message, /Inbox unavailable: test storage unavailable/);
  f.tick(); f.tick();
  assert.equal(f.notifications.length, 1, "the same fault is said once, and storage is not called available while it lasts");
  assert.equal(f.messages.length, 2);
  f.hooks.beforeClose = null; f.tick();
  assert.equal(external.get("project-a", "OA1").closedOnMarker, true);
  assert.deepEqual(f.messages.map(({ message }) => message.details.id).sort(), ["OA1", "OA2", "Q1"]);
  assert.match(f.notifications.at(-1).message, /available again/);
  assert.equal(f.notifications.length, 2);
});

test("a request whose marker is there already is refused, and a replayed call still gets the item it made", async (t) => {
  const f = fixture(t); f.start();
  f.files.add("/x/stale.done");
  await assert.rejects(f.call({ action: "request", request: "Run it again", marker: "/x/stale.done" }, "stale"),
    /^Error: \/x\/stale\.done exists already\. A marker is a file that the action creates when it ends: use a fresh name for the script and its files$/);
  await assert.rejects(f.call({ action: "request", request: "Run it", marker: "relative.done" }, "relative"), /marker must be the absolute path of a file, without control characters or line separators/);
  await assert.rejects(f.call({ action: "ask", question: "A question?", marker: "/x/q.done" }, "question"), /marker belongs to request, not to ask/);
  assert.deepEqual((await f.call({ action: "list", status: "all" }, "list")).details.items, [], "a refused request stores nothing");

  const made = await f.call({ action: "request", request: "Run it", marker: "/x/fresh.done" }, "fresh");
  f.files.add("/x/fresh.done"); f.tick();
  const replayed = await f.call({ action: "request", request: "Run it", marker: "/x/fresh.done" }, "fresh");
  assert.deepEqual([replayed.details.id, replayed.details.status, replayed.details.closedOnMarker], [made.details.id, "done", true]);
});

test("in a session with an exchange directory, a request that names a script of it without a marker is refused with the marker to pass", async (t) => {
  const f = fixture(t, { exchangeDirectory: "/tmp/exchange/u" }); f.start();
  const refusal = /^Error: This request names the exchange script \/tmp\/exchange\/u\/job-1\.sh and gives no marker\. Pass marker with the file the script creates when it ends \(\/tmp\/exchange\/u\/job-1\.done by the environment skill\): the inbox then closes the item and resumes this session when the script has ended, and no other watcher is needed$/;
  for (const params of [
    { request: "Run the script", instructions: 'Run `bash "/tmp/exchange/u/job-1.sh"` in a host terminal.' },
    { request: "Run /tmp/exchange/u/job-1.sh in a host terminal" },
    { request: "Run the script", context: "The script (/tmp/exchange/u/job-1.sh) reads one file." },
    { request: "Run the script", instructions: "Its output goes to /tmp/exchange/u/job-1.out.\n```bash\nbash /tmp/exchange/u/job-1.sh\n```" },
    { request: "In a host terminal, run /tmp/exchange/u/job-1.sh." },
    { request: "Run the script", instructions: "Review /tmp/exchange/u/job-1.sh, then run it." },
    { request: "Run the script", instructions: "The copy at /var/tmp/exchange/u/job-1.sh is old; the user's script is '/tmp/exchange/u/job-1.sh'" },
    { request: "Review [/tmp/exchange/u/job-1.sh] and run it" },
    { request: "Run the script", instructions: "SCRIPT=/tmp/exchange/u/job-1.sh; bash \"$SCRIPT\"" },
    { request: "Run the script", instructions: "/tmp/exchange/u/job-1.sh.bak is the earlier version; run /tmp/exchange/u/job-1.sh..." },
  ]) await assert.rejects(f.call({ action: "request", ...params }, "refused"), refusal, JSON.stringify(params));
  await assert.rejects(f.call({ action: "request", request: "Run /tmp/exchange/u/a.b_c@d+e-1.sh.sh" }, "characters"), /names the exchange script \/tmp\/exchange\/u\/a\.b_c@d\+e-1\.sh\.sh and gives no marker\. .* \(\/tmp\/exchange\/u\/a\.b_c@d\+e-1\.sh\.done by the environment skill\)/);
  assert.deepEqual((await f.call({ action: "list", status: "all" }, "list")).details.items, []);

  const made = await f.call({ action: "request", request: "Run the script", instructions: 'bash "/tmp/exchange/u/job-1.sh"', marker: "/tmp/exchange/u/job-1.done" }, "marked");
  assert.equal(made.details.id, "OA1");
  // What names no script of the directory is requested as before.
  assert.equal((await f.call({ action: "request", request: "Merge MR !12", instructions: "The notes are in /tmp/exchange/u/notes.txt; the script /opt/tools/run.sh is not ours." }, "other")).details.id, "OA2");
  assert.equal((await f.call({ action: "request", request: "Read /tmp/exchange/users.sh" }, "sibling")).details.id, "OA3");
  // The directory's characters inside a longer path are another directory.
  assert.equal((await f.call({ action: "request", request: "Run /var/tmp/exchange/u/job-1.sh, then ~/tmp/exchange/u/job-2.sh and x/tmp/exchange/u/job-3.sh" }, "elsewhere")).details.id, "OA4");
  // Only `<directory>/<name>.sh` with a name of letters, digits and ._@+- is recognised: every other spelling is requested as before.
  const unrecognised = ['bash "/tmp/exchange/u/job 1.sh"', "bash /tmp/exchange/u/sub/job-1.sh", 'bash "/tmp/exchange/u/../job-1.sh"', "Run `/tmp/exchange/u/tool /opt/run.sh`",
    "cp /tmp/exchange/u/job-1.sh.bak /tmp/exchange/u/job-1.shell", "Read /tmp/exchange/u/job-1.shx and /tmp/exchange/u/.sh"];
  for (const [index, instructions] of unrecognised.entries()) {
    assert.equal((await f.call({ action: "request", request: "Run the script", instructions }, `unrecognised-${index}`)).details.id, `OA${5 + index}`, instructions);
  }
  // A call that is replayed gets its item, whatever is true of its script by then.
  assert.equal((await f.call({ action: "request", request: "Run the script", instructions: 'bash "/tmp/exchange/u/job-1.sh"' }, "marked")).details.id, "OA1");
});

test("without an exchange directory a request that names a script is an ordinary request", async (t) => {
  const f = fixture(t); f.start();
  const made = await f.call({ action: "request", request: "Run the script", instructions: 'bash "/tmp/exchange/u/job-1.sh"' }, "plain");
  assert.deepEqual([made.details.id, made.details.marker], ["OA1", null]);
  assert.match(made.content[0].text, /^OA1 created \(pending\)\. The user can report it done via \/inbox or chat;/);
});

test("agents record what the user said in chat about an action, at the observed revision", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "request", request: "Log in to GitLab" }, "first");
  await f.call({ action: "request", request: "Ask for quota" }, "second");
  const saved = await f.call({ action: "done", id: "oa1", revision: 1, note: " Logged in at 09:10. " }, "done");
  assert.deepEqual([saved.details.status, saved.details.revision, saved.details.note], ["done", 2, "Logged in at 09:10."]);
  assert.equal(JSON.parse(saved.content[0].text).note, "Logged in at 09:10.");
  const dismissed = await f.call({ action: "dismiss", id: "OA2", revision: 1, note: "The user will not ask for more quota." }, "dismiss");
  assert.deepEqual([dismissed.details.status, dismissed.details.note], ["dismissed", "The user will not ask for more quota."]);
  assert.equal((await f.call({ action: "done", id: "OA2", revision: 2 }, "after all")).details.note, null, "done without a note records none");
  await assert.rejects(f.call({ action: "done", id: "OA1", revision: 1, note: "stale" }, "stale"), /changed.*reload before saving/);
  assert.deepEqual((await f.call({ action: "list", status: "done" }, "done-list")).details.items.map((item) => item.id), ["OA1", "OA2"]);
  assert.equal(f.messages.length, 0, "full tool responses are already the delivery");
  f.tick(); assert.equal(f.messages.length, 0);
});

test("a call that mixes questions and actions is refused and changes nothing", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending?" }, "question");
  await f.call({ action: "request", request: "Pending action" }, "action");
  for (const [params, error] of [
    [{ action: "ask", question: "x", request: "y" }, /request belongs to request, not to ask/],
    [{ action: "ask", question: "x", instructions: "y" }, /instructions belongs to request, not to ask/],
    [{ action: "ask", request: "x" }, /question is required for ask; an action for the user is requested with request/],
    [{ action: "request" }, /request is required for request/],
    [{ action: "request", question: "x" }, /request is required for request; a question is asked with ask/],
    [{ action: "request", request: "x", options: ["a"] }, /options belongs to ask, not to request/],
    [{ action: "request", request: "x", recommended: [1], recommendation: "r" }, /recommended, recommendation belong to ask, not to request/],
    [{ action: "answer", id: "OA1", revision: 1, answer: "yes" }, /OA1 is an operator action: record the user's report with done, or dismiss/],
    [{ action: "done", id: "Q1", revision: 1 }, /Q1 is a question: record the user's answer with answer, or dismiss/],
    [{ action: "done", id: "OA1", revision: 1, answer: "yes" }, /answer belongs to answer or respond, not to done/],
    [{ action: "dismiss", id: "Q1", revision: 1, note: "why" }, /a dismissed question records no text; note is for operator actions/],
    [{ action: "answer", id: "Q1", revision: 1, answer: "a", note: "n" }, /note belongs to done or dismiss, not to answer/],
    [{ action: "done", id: "OA1" }, /revision is required for done/],
    [{ action: "done", revision: 1 }, /id is required for done/],
    [{ action: "done", id: "OA1", revision: 1, note: "x".repeat(16001) }, /at most 16000/],
    [{ action: "get", id: "OA9" }, /OA9 was not found/],
    [{ action: "get", id: "X1" }, /item ID/],
  ]) await assert.rejects(f.call(params, "invalid"), error, JSON.stringify(params).slice(0, 80));
  const all = (await f.call({ action: "list", status: "all" }, "all")).details;
  assert.deepEqual(all.items.map((item) => `${item.id}:${item.status}:${item.revision}`), ["Q1:pending:1", "OA1:pending:1"]);
  for (const [command, error] of [["answer OA1 yes", /OA1 is an operator action; use done OA1 \[note\] or dismiss OA1 \[note\]/], ["done Q1", /Q1 is a question; use answer Q1 <text> or dismiss Q1/],
    ["dismiss Q1 because", /dismiss takes only the ID of a question/], ["reopen OA1 now", /reopen takes only an item ID/], ["done OA7", /OA7 was not found/], ["finish OA1", /Usage: \/inbox/]]) {
    await f.command(command);
    assert.equal(f.notifications.at(-1).level, "error", command);
    assert.match(f.notifications.at(-1).message, error);
  }
  assert.equal((await f.call({ action: "list", status: "all" }, "after")).details.total, 2);
  assert.equal(f.messages.length, 0);
});

// Regression: `request` with a question's answer created the action and dropped the answer; `done` with options
// recorded the report and dropped the options.
test("every argument that an action does not take is refused, and nothing is stored or changed", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Pending?", options: ["Yes", "No"] }, "question");
  await f.call({ action: "request", request: "Pending action" }, "action");
  const followUp = { id: "Q1", revision: 1, comment: "Discuss" };
  const own = {
    ask: { question: "Which?" }, request: { request: "Do it" }, list: {}, get: { id: "Q1" },
    "follow-up": followUp, comment: followUp, block: { id: "OA1", revision: 1, comment: "Waiting" },
    answer: { id: "Q1", revision: 1, answer: "Yes" }, respond: { question: "Why?", answer: "Because." }, done: { id: "OA1", revision: 1 }, dismiss: { id: "OA1", revision: 1 },
  };
  const discussion = ["id", "revision", "comment"];
  const takes = {
    ask: ["question", "context", "options", "recommended", "recommendation"], request: ["request", "instructions", "context", "marker"],
    list: ["status", "offset", "limit"], get: ["id", "offset"], "follow-up": discussion, comment: discussion, block: discussion,
    answer: ["id", "revision", "answer"], respond: ["id", "question", "answer"], done: ["id", "revision", "note"], dismiss: ["id", "revision", "note"],
  };
  const sample = { question: "Other?", request: "Other", instructions: "Steps", context: "Why", marker: "/x/other.done", options: ["A"], recommended: [1], recommendation: "A",
    id: "Q1", revision: 1, answer: "Yes", note: "Said so", comment: "Discuss", status: "all", offset: 0, limit: 5 };
  const state = async () => JSON.stringify((await f.call({ action: "list", status: "all" }, "state")).details.items);
  const before = await state();
  for (const action of Object.keys(own)) {
    for (const name of Object.keys(sample).filter((candidate) => !takes[action].includes(candidate))) {
      await assert.rejects(f.call({ action, ...own[action], [name]: sample[name] }, `${action}-${name}`), (error) => error.message.startsWith(`${name} belongs`), `${action} with ${name}`);
    }
  }
  await assert.rejects(f.call({ action: "request", request: "Post the update", answer: "Yes", note: "n" }, "two"), (error) => error.message.startsWith("answer, note belong"));
  assert.equal(await state(), before, "no refused call stored or changed anything");
  // An argument given as null is one left out, as pi hands it over for an optional parameter.
  const accepted = await f.call({ action: "done", id: "OA1", revision: 1, note: "Posted.", answer: null, options: null }, "nulls");
  assert.deepEqual([accepted.details.status, accepted.details.note], ["done", "Posted."]);
});

// Specified by the user: the model marks the answers it suggests and lists the options with the most sensible first.
test("recommended options are stored with the question and returned with it; marks the options do not have are refused", async (t) => {
  const f = fixture(t); f.start();
  const asked = await f.call({ action: "ask", question: "Which?", options: ["A", "B", "C"], recommended: [1, 3], recommendation: "A or C" }, "ask");
  assert.deepEqual(asked.details.recommended, [1, 3]);
  assert.deepEqual(JSON.parse((await f.call({ action: "get", id: "Q1" }, "get")).content[0].text).recommended, [1, 3]);
  assert.deepEqual((await f.call({ action: "ask", question: "Unmarked?", options: ["A"] }, "plain")).details.recommended, []);
  for (const [recommended, error] of [[[4], /distinct options by number, 1 to 3/], [[0], /distinct options by number/], [[1, 1], /distinct options by number/], [[1, 2, 3, 1], /at most one per option/]]) {
    await assert.rejects(f.call({ action: "ask", question: "Bad marks?", options: ["A", "B", "C"], recommended }, "bad"), error);
  }
  await assert.rejects(f.call({ action: "ask", question: "No options?", recommended: [1] }, "none"), /at most one per option/);
  assert.equal((await f.call({ action: "list" }, "list")).details.total, 2, "a refused ask creates nothing");
});

// Sessions that ran the extension as "decisions" journaled its tool results and notices under that name.
test("journals written under the extension's earlier names keep their receipts and their projection", async (t) => {
  const f = fixture(t); f.start();
  await f.call({ action: "ask", question: "Proceed?" }, "ask");
  await f.command("answer Q1 FIRST");
  const earlier = { ...f.messages[0].message, customType: "decisions-answer" };
  f.entries.push({ type: "custom_message", ...earlier });
  f.start(); f.tick();
  assert.equal(f.messages.length, 1, "a notice journaled under the earlier type is a receipt");
  await f.command("answer Q1 SECOND");
  assert.equal(f.messages.length, 2);
  const projected = f.handlers.get("context_with_system")({ messages: [{ role: "custom", ...earlier }] }, f.ctx).messages;
  assert.match(projected[0].content, /^Decision Q1: historical revision 2 is superseded\. Current status: answered \(revision 3\)\. Do not act on the historical answer\. Use inbox get for current details\.$/);
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  const current = external.get("project-a", "Q1");
  f.entries.push({ type: "message", message: { role: "toolResult", toolName: "decisions", content: [{ type: "text", text: JSON.stringify(current) }], details: current } });
  f.start(); f.tick();
  assert.equal(f.messages.length, 2, "a revision the tool showed in full under its earlier name is not delivered again");
  await f.command("off");
  const index = { role: "custom", customType: "decisions-context", content: "Q1 [pending] x", details: null };
  assert.deepEqual(f.handlers.get("context_with_system")({ messages: [{ role: "custom", ...earlier }, index] }, f.ctx).messages, [], "OFF filters the earlier types as well");
});

test("the pane reports an action done through the store, and the requesting session is told", async (t) => {
  const f = fixture(t);
  f.ctx.mode = "tui";
  const theme = { bg: (_color, text) => text, fg: (_color, text) => text, bold: (text) => text, italic: (text) => text, underline: (text) => text, strikethrough: (text) => text };
  let pane;
  f.ctx.ui.custom = (factory) => new Promise((resolve) => { pane = factory({ terminal: { rows: 30 }, requestRender() {} }, theme, {}, resolve); });
  f.start();
  await f.call({ action: "request", request: "Merge MR !12", instructions: "Press Merge." }, "request");
  const command = f.command("OA1");
  assert.match(pane.render(100).join("\n"), /OA1 {3}! pending {3}\[this session\]\nAction\n {2}Merge MR !12\s*\nInstructions\n {2}Press Merge\./);
  for (const key of ["x", "Merged.", "\x13"]) pane.handleInput(key);
  await command;
  assert.equal(f.messages.length, 1, "the last pending item was reported done: the pane closed and the session is told");
  assert.match(f.messages[0].message.content, /Status: done[\s\S]*User's note:\nMerged\./);
  assert.equal((await f.call({ action: "get", id: "OA1" }, "get")).details.note, "Merged.");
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

// ---- the /pony overview ---------------------------------------------------------------------

const automationFact = (text, state, source) => ({ label: "Automation", value: [{ text, state }, { text: source }] });
const INHERITED_ON = { state: "on", source: "inherited global default" };
const SESSION_OFF = { state: "off", source: "session override; global default ON" };
const SETTINGS_FAULT = { state: "fault", source: "settings error: invalid defaults" };
const ON_FACT = automationFact("on", "ok", "inherited global default");
const OFF_FACT = automationFact("off", "settled", "session override; global default ON");
const FAULT_FACT = automationFact("off", "attention", "settings error: invalid defaults");
const UNREAD_FACT = { label: "Items", value: [{ text: "not read while automation is off" }, { text: "/inbox opens the inbox" }] };
const HOTKEY = { kind: "question", id: "Q412", question: "Which hotkey opens the overview?" };

test("overview: nothing pending is settled, with the automation as its only fact", () => {
  assert.deepEqual(inboxOverview(INHERITED_ON, { kind: "read", here: 0, first: null, other: 0 }),
    { state: { text: "nothing pending", state: "settled" }, facts: [[ON_FACT]] });
});

test("overview: a pending item of this session asks for attention; its oldest one is named and the others are counted", () => {
  assert.deepEqual(inboxOverview(INHERITED_ON, { kind: "read", here: 1, first: HOTKEY, other: 2 }), {
    state: { text: "3 pending · 1 from this session", state: "attention" },
    facts: [[
      { label: "Here", value: [{ text: "Q412 Which hotkey opens the overview?" }] },
      { label: "Elsewhere", value: [{ text: "2 from other sessions" }] },
      ON_FACT,
    ]],
  });
  // An operator action is named by its request; a text longer than 80 characters is cut to 80, the ellipsis included.
  const merge = { kind: "action", id: "OA7", request: `Merge ${"x".repeat(100)}` };
  assert.deepEqual(inboxOverview(INHERITED_ON, { kind: "read", here: 1200, first: merge, other: 34 }), {
    state: { text: "1,234 pending · 1,200 from this session", state: "attention" },
    facts: [[
      { label: "Here", value: [{ text: `OA7 Merge ${"x".repeat(73)}…` }, { text: "+1,199 more" }] },
      { label: "Elsewhere", value: [{ text: "34 from other sessions" }] },
      ON_FACT,
    ]],
  });
  // The limit counts characters, not UTF-16 units: an emoji at the limit stays whole.
  const emoji = { kind: "question", id: "Q1", question: `${"a".repeat(78)}😀 and more` };
  assert.equal(inboxOverview(INHERITED_ON, { kind: "read", here: 1, first: emoji, other: 0 }).facts[0][0].value[0].text, `Q1 ${"a".repeat(78)}😀…`);
});

test("overview: pending items of other sessions only are settled, as on the badge", () => {
  assert.deepEqual(inboxOverview(INHERITED_ON, { kind: "read", here: 0, first: null, other: 2 }), {
    state: { text: "2 pending · other sessions", state: "settled" },
    facts: [[{ label: "Elsewhere", value: [{ text: "2 from other sessions" }] }, ON_FACT]],
  });
});

test("overview: automation that is off is said second, in the place of whose items wait; items it has not read are not counted", () => {
  assert.deepEqual(inboxOverview(SESSION_OFF, { kind: "read", here: 0, first: null, other: 0 }),
    { state: { text: "nothing pending · automation off", state: "settled" }, facts: [[OFF_FACT]] });
  assert.deepEqual(inboxOverview(SESSION_OFF, { kind: "read", here: 1, first: HOTKEY, other: 0 }), {
    state: { text: "1 pending · automation off", state: "attention" },
    facts: [[{ label: "Here", value: [{ text: "Q412 Which hotkey opens the overview?" }] }, OFF_FACT]],
  });
  assert.deepEqual(inboxOverview(SESSION_OFF, { kind: "unread" }),
    { state: { text: "not read · automation off", state: "settled" }, facts: [[UNREAD_FACT, OFF_FACT]] });
});

test("overview: a settings fault asks for attention and is said with its message", () => {
  assert.deepEqual(inboxOverview(SETTINGS_FAULT, { kind: "read", here: 0, first: null, other: 2 }), {
    state: { text: "2 pending · settings error", state: "attention" },
    facts: [[{ label: "Elsewhere", value: [{ text: "2 from other sessions" }] }, FAULT_FACT]],
  });
  assert.deepEqual(inboxOverview(SETTINGS_FAULT, { kind: "unread" }),
    { state: { text: "not read · settings error", state: "attention" }, facts: [[UNREAD_FACT, FAULT_FACT]] });
  const long = inboxOverview({ state: "fault", source: `settings error: ${"y".repeat(100)}` }, { kind: "unread" });
  // Cut to 80 characters, the ellipsis included: 16 of the prefix, 63 of the message.
  assert.deepEqual(long.facts[0][1].value[1], { text: `settings error: ${"y".repeat(63)}…` });
});

test("overview: a store that fails is an error with its message, whatever the automation", () => {
  const error = (message) => ({ label: "Error", value: [{ text: message, state: "error" }] });
  assert.deepEqual(inboxOverview(INHERITED_ON, { kind: "failed", message: "Cannot open inbox database: disk I/O error; it was not reset" }), {
    state: { text: "unavailable", state: "error" },
    facts: [[error("Cannot open inbox database: disk I/O error; it was not reset"), ON_FACT]],
  });
  assert.deepEqual(inboxOverview(SESSION_OFF, { kind: "failed", message: "z".repeat(81) }),
    { state: { text: "unavailable · automation off", state: "error" }, facts: [[error(`${"z".repeat(79)}…`), OFF_FACT]] });
});

test("the /pony overview is offered one entry: the inbox and its settings by this extension's command, and what waits in the session's inbox", async (t) => {
  const f = fixture(t);
  const entries = collectPonyEntries(f.pi.events);
  assert.deepEqual(entries.map(({ id, title, glyph, order, actions }) => ({ id, title, glyph, order, actions })), [{
    id: "inbox", title: "Inbox", glyph: "📥", order: PONY_ORDER.inbox,
    actions: [{ key: PONY_ENTER, label: "inbox", command: "inbox" }, { key: "s", label: "settings", command: "inbox settings" }],
  }]);
  for (const action of entries[0].actions) assert.ok(f.commands.has(action.command.split(" ")[0]), `${action.command} is a registered command`);
  const summary = () => entries[0].summary(f.ctx);
  assert.throws(summary, /^Error: The inbox is not initialized for this session/, "a session that has not started has nothing to report");

  f.start();
  assert.deepEqual(summary(), { state: { text: "nothing pending", state: "settled" }, facts: [[ON_FACT]] });
  const external = new SqliteInboxStore(f.path);
  t.after(() => external.close());
  external.ask("project-a", { question: "Elsewhere?", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "other" });
  const elsewhere = { label: "Elsewhere", value: [{ text: "1 from other sessions" }] };
  assert.deepEqual(summary(), { state: { text: "1 pending · other sessions", state: "settled" }, facts: [[elsewhere, ON_FACT]] }, "a stored change is seen without a poll");
  await f.call({ action: "request", request: "Merge MR !12" }, "own-action");
  await f.call({ action: "ask", question: "Which hotkey opens the overview?" }, "own-question");
  const waiting = { state: { text: "3 pending · 2 from this session", state: "attention" },
    facts: [[{ label: "Here", value: [{ text: "OA1 Merge MR !12" }, { text: "+1 more" }] }, elsewhere, ON_FACT]] };
  assert.deepEqual(summary(), waiting);
  const before = { reads: f.reads(), widgets: f.widgets.length, notifications: f.notifications.length };
  for (let i = 0; i < 20; i++) assert.deepEqual(summary(), waiting);
  assert.deepEqual({ reads: f.reads(), widgets: f.widgets.length, notifications: f.notifications.length }, before, "an unchanged store is not listed again, and reading publishes nothing");
});

test("the overview's summary follows the session: automation off, a settings fault, a failing store and its recovery", async (t) => {
  const f = fixture(t); f.start();
  const [entry] = collectPonyEntries(f.pi.events);
  const summary = () => entry.summary(f.ctx);
  await f.call({ action: "ask", question: "Keep me" }, "own");
  const here = { label: "Here", value: [{ text: "Q1 Keep me" }] };
  await f.command("off");
  const off = { state: { text: "1 pending · automation off", state: "attention" }, facts: [[here, OFF_FACT]] };
  assert.deepEqual(summary(), off);
  await f.command("inherit");
  f.preferences.failure = "invalid defaults"; f.tick();
  assert.deepEqual(summary(), { state: { text: "1 pending · settings error", state: "attention" }, facts: [[here, FAULT_FACT]] });
  f.preferences.failure = null; f.tick();
  assert.deepEqual(summary(), { state: { text: "1 pending · 1 from this session", state: "attention" }, facts: [[here, ON_FACT]] });

  const failing = { state: { text: "unavailable", state: "error" }, facts: [[{ label: "Error", value: [{ text: "test storage unavailable", state: "error" }] }, ON_FACT]] };
  f.setUnavailable(true);
  assert.deepEqual(summary(), failing, "an outage that the summary meets before the poll does");
  f.tick();
  assert.deepEqual(summary(), failing, "and the one the poll recorded");
  // Off, the poll records no failure and clears none: the one it recorded before does not outlast the outage.
  await f.command("off");
  f.setUnavailable(false);
  assert.deepEqual(summary(), off);
});

test("with automation off from the start the overview opens no store: the items are not read until the inbox is", async (t) => {
  const f = fixture(t);
  f.preferences.value = { enabled: false };
  f.start();
  const [entry] = collectPonyEntries(f.pi.events);
  const globalOff = automationFact("off", "settled", "inherited global default");
  assert.deepEqual(entry.summary(f.ctx), { state: { text: "not read · automation off", state: "settled" }, facts: [[UNREAD_FACT, globalOff]] });
  assert.equal(existsSync(f.path), false, "the overview creates no database");
  await f.command("");
  assert.equal(existsSync(f.path), true, "the manual inbox opened the store");
  assert.deepEqual(entry.summary(f.ctx), { state: { text: "nothing pending · automation off", state: "settled" }, facts: [[globalOff]] });
});

test("/question creates an asked entry and sends the question; respond with its id answers it where it was asked", async (t) => {
  const f = fixture(t); f.start();
  f.entries.push({ type: "message", id: "e-assistant", message: { role: "assistant", content: [{ type: "text", text: "Pushed the branch." }] } });
  await f.question("  Why does the badge flicker?  ");
  assert.deepEqual(f.userMessages, [{ content: "Inbox question A1: Why does the badge flicker?", options: undefined }]);
  assert.match(f.notifications.at(-1).message, /A1: the answer will arrive in the inbox/);
  const store = new SqliteInboxStore(f.path);
  t.after(() => store.close());
  const asked = store.get("project-a", "A1");
  assert.deepEqual([asked.status, asked.question, asked.context, asked.entryId], ["asked", "Why does the badge flicker?", "Pushed the branch.", null]);
  assert.equal(f.widgets.at(-1)[0], "inbox", "an asked entry shows in the badge");

  f.ctx.isIdle = () => false;
  await f.question("And the footer?");
  assert.deepEqual(f.userMessages.at(-1), { content: "Inbox question A2: And the footer?", options: { deliverAs: "steer" } }, "a busy agent takes it as steering");

  f.entries.push({ type: "message", id: "e-question", message: { role: "user", content: "Inbox question A1: Why does the badge flicker?" } });
  f.ctx.mode = "tui";
  const result = await f.call({ action: "respond", id: "a1", answer: "The pane asks for a **frame** too early." }, "respond-1");
  assert.match(result.content[0].text, /^A1 saved \(unread\)\. .*do not repeat the answer/);
  f.ctx.mode = "rpc";
  const answered = store.get("project-a", "A1");
  assert.deepEqual([answered.status, answered.answer, answered.entryId], ["unread", "The pane asks for a **frame** too early.", "e-question"]);
  assert.equal(f.messages.length, 0, "an answer sends the model no notice");
  assert.equal(f.handlers.get("before_agent_start")({}, f.ctx), undefined, "nor an index line");

  await assert.rejects(f.call({ action: "respond", id: "A1", question: "Why?", answer: "x" }, "respond-2"), /holds the user's question already/);
  await assert.rejects(f.call({ action: "respond", id: "Q1", answer: "x" }, "respond-3"), /Q1 is not an answer entry/);
  await assert.rejects(f.call({ action: "respond", answer: "x" }, "respond-4"), /question is required for respond without id/);
  await assert.rejects(f.call({ action: "respond", question: "Why?" }, "respond-5"), /answer is required for respond/);
  await assert.rejects(f.call({ action: "respond", id: "A1", answer: "Different." }, "respond-6"), /answered already/);
  for (const action of ["answer", "done", "dismiss"]) {
    await assert.rejects(f.call({ action, id: "A1", revision: 2, ...(action === "answer" ? { answer: "x" } : {}) }, `${action}-a`), /A1 is an answer/);
  }
  await assert.rejects(f.call({ action: "block", id: "A1", revision: answered.revision, comment: "x" }, "block-a"), /A1 is an answer/);
});

test("respond without an id files the question it quotes, anchored to the user message that holds it", async (t) => {
  const f = fixture(t); f.start();
  f.entries.push(
    { type: "message", id: "e1", message: { role: "assistant", content: [{ type: "text", text: "The index is rebuilt." }] } },
    { type: "message", id: "e2", message: { role: "user", content: "Rebuild it. Also: what is   a leaf?" } },
    { type: "message", id: "e3", message: { role: "user", content: "Continue." } },
  );
  const result = await f.call({ action: "respond", question: "What is a leaf?", answer: "A partition of the index." }, "respond-1");
  assert.equal(result.details.id, "A1");
  assert.match(result.content[0].text, /does not show the call to the user: give the answer in your reply as well/, "outside the terminal interface the reply carries it");
  assert.deepEqual([result.details.status, result.details.entryId, result.details.context], ["unread", "e2", "The index is rebuilt."]);
  assert.equal((await f.call({ action: "respond", question: "What is a leaf?", answer: "A partition of the index." }, "respond-1")).details.id, "A1", "a replayed call returns its entry");
  const unanchored = await f.call({ action: "respond", question: "Never asked here?", answer: "No." }, "respond-2");
  assert.deepEqual([unanchored.details.id, unanchored.details.entryId, unanchored.details.context], ["A2", null, ""], "nothing known came before a question not found");
  const listed = (await f.call({ action: "list" }, "list")).details;
  assert.deepEqual(listed.items.map((item) => [item.id, item.kind, item.question, item.status]), [["A1", "answer", "What is a leaf?", "unread"], ["A2", "answer", "Never asked here?", "unread"]]);
  assert.equal((await f.call({ action: "list", status: "unread" }, "unread")).details.total, 2);
  const full = await f.call({ action: "get", id: "A1" }, "get");
  assert.equal(full.details.delivery, undefined, "reading an answer without user activity is no delivery receipt");
  await f.command("viewed A1");
  assert.equal((await f.call({ action: "list", status: "viewed" }, "viewed")).details.items[0].id, "A1");
  await f.command("unread a1");
  assert.equal((await f.call({ action: "list", status: "unread" }, "unread-again")).details.total, 2);
  await f.command("dismiss A1");
  assert.match(f.notifications.at(-1).message, /A1 is an answer; use viewed A1 or unread A1/);
  await f.command("viewed A1 now");
  assert.match(f.notifications.at(-1).message, /viewed takes only an answer ID/);
});

test("the respond call shows the answer in the chat; /question is refused while the inbox is off", async (t) => {
  // Pi initializes its theme before an extension's renderers run.
  initTheme("dark");
  const f = fixture(t); f.start();
  const { theme } = mountedBadges(f);
  const shown = f.tool().renderCall({ action: "respond", id: "A3", answer: "**Because** it is so." }, theme).render(60).join("\n");
  assert.match(shown, /inbox respond A3/);
  assert.match(shown, /Because/);
  const asked = f.tool().renderCall({ action: "respond", question: "Why?", answer: "So." }, theme).render(60).join("\n");
  assert.match(asked, /Question: Why\?/);
  const result = await f.call({ action: "respond", question: "Why?", answer: "So." }, "respond-render");
  assert.equal(f.tool().renderResult(result, {}, theme).render(60).join("\n").trim(), "A1 is in the inbox (unread)");
  await f.command("off");
  await f.question("Anything?");
  assert.match(f.notifications.at(-1).message, /the inbox is disabled/);
  assert.equal(f.userMessages.length, 0);
});

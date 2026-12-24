import assert from "node:assert/strict";
import test from "node:test";
import { existsSync, mkdirSync, mkdtempSync, rmdirSync, rmSync, readFileSync, writeFileSync } from "node:fs";
import { SESSION_SETTING_TYPE } from "../index.ts";
import { sessionEnabled } from "@ponygirls/pi-settings";
import { collectPonyEntries } from "@ponygirls/pi-ui";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { SqliteInboxStore } from "../src/store.ts";
import { INDEX_ROW_LIMIT } from "../src/delivery.ts";

delete process.env.PI_INBOX_POSTGRES_CONFIG;
const root = process.env.PI_INBOX_SDK_ROOT;
assert.ok(root, "PI_INBOX_SDK_ROOT must point to pinned pi-monorepo; host tests may not silently skip");
const sdk = await import(pathToFileURL(join(root, "dist/index.js")));
const { createAssistantMessageEventStream } = await import(pathToFileURL(join(root, "node_modules/@earendil-works/pi-ai/dist/utils/event-stream.js")));
const { Type } = await import(pathToFileURL(join(root, "node_modules/typebox/build/index.mjs")));
const extensionPath = resolve(import.meta.dirname, "../index.ts");
const ask = { type: "toolCall", id: "ask-1", name: "inbox", arguments: { action: "ask", question: "Which storage?", context: "Concurrent Pi sessions", options: ["SQLite", "JSONL"], recommendation: "SQLite, for atomic IDs" } };
const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

const hold = { type: "toolCall", id: "hold-1", name: "hold", arguments: {} };

// `hold` blocks until released; `inputDelayMs` models an asynchronous input handler of another extension; `beside` are extensions loaded with the inbox.
async function fixture(t, replies, { dir = mkdtempSync(join(tmpdir(), "inbox-host-")), sessionFile, inputDelayMs = 0, compaction, beside = [] } = {}) {
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  const settingsManager = sdk.SettingsManager.inMemory({ compaction: compaction === undefined ? { enabled: false } : compaction, retry: { enabled: false } });
  const holds = [];
  const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager, additionalExtensionPaths: [extensionPath],
    noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true,
    extensionFactories: [(pi) => {
      if (inputDelayMs > 0) pi.on("input", async () => { await new Promise((r) => setTimeout(r, inputDelayMs)); });
      pi.registerTool({ name: "hold", label: "Hold", description: "Blocks until the test releases it", parameters: Type.Object({}),
        async execute() {
          const held = Promise.withResolvers();
          holds.push(held);
          await held.promise;
          return { content: [{ type: "text", text: "held work finished" }], details: undefined };
        } });
    }, ...beside] });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  let calls = 0;
  let release = null;
  const contexts = [];
  runtime.registerProvider("inbox-fixture", { baseUrl: "http://fixture.invalid", apiKey: "fixture-only", api: "openai-completions",
    models: [{ id: "scripted", name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 1000 }],
    streamSimple(model, context, options) {
      const stream = createAssistantMessageEventStream();
      contexts.push(JSON.stringify(context));
      const reply = replies[calls++];
      assert.ok(reply, `Unexpected model request #${calls}`);
      let finished = false;
      const finish = () => {
        if (finished) return;
        finished = true;
        const content = typeof reply === "string" ? [{ type: "text", text: reply }] : reply.waitForAbort || reply.waitForRelease ? reply.content : reply;
        const message = { role: "assistant", content, api: model.api, provider: model.provider, model: model.id,
          usage: { ...usage }, stopReason: options.signal.aborted ? "aborted" : content.some((p) => p.type === "toolCall") ? "toolUse" : "stop", timestamp: Date.now() };
        stream.push({ type: "start", partial: message });
        stream.push({ type: "done", reason: message.stopReason, message }); stream.end();
      };
      if (reply.waitForAbort || reply.waitForRelease) {
        options.signal.addEventListener("abort", finish, { once: true });
        if (reply.waitForRelease) release = finish;
      } else queueMicrotask(finish);
      return stream;
    } });
  const manager = sessionFile === undefined ? sdk.SessionManager.create(dir, dir) : sdk.SessionManager.open(sessionFile, dir);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime,
    model: runtime.getModel("inbox-fixture", "scripted"), thinkingLevel: "off", settingsManager, resourceLoader: loader,
    sessionManager: manager, tools: ["inbox", "hold"] });
  const errors = [];
  await session.bindExtensions({ mode: "rpc", onError: (error) => errors.push(error) });
  session.setActiveToolsByName(["inbox", "hold"]);
  t.after(async () => {
    for (const held of holds) held.resolve();
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true, force: true });
  });
  return { dir, session, manager, errors, calls: () => calls, contexts, holds, release: () => { assert.ok(release); release(); } };
}

function answerExternally(dir, answer) {
  const store = new SqliteInboxStore(join(dir, "decisions", "questions.sqlite"));
  try {
    const q = store.get(dir, "Q1");
    store.resolve(dir, q.id, q.revision, { status: "answered", answer });
  } finally {
    store.close();
  }
}

const providerRoles = (context) => JSON.parse(context).messages.map((m) => m.role);

function declaredTools(context) {
  const parsed = JSON.parse(context);
  const names = new Set((parsed.tools ?? []).map((tool) => tool.name));
  for (const message of parsed.messages) {
    if (message.role !== "system") continue;
    for (const tool of message.toolsRemoved ?? []) names.delete(tool.name);
    for (const tool of message.toolsAdded ?? []) names.add(tool.name);
  }
  return names;
}

async function eventually(check, message) {
  const deadline = Date.now() + 7000;
  while (Date.now() < deadline) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 20));
  }
  assert.fail(message);
}

test("real Pi: index receipts survive unchanged prompts, abandoned branches, reload and compaction", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, ["one", "two", "branch", "summary", "after"], { compaction: { enabled: false, keepRecentTokens: 50 } });
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  // More than a row of the first index names: what it only counts must not follow as changes.
  for (let i = 0; i < INDEX_ROW_LIMIT + 2; i++) {
    store.ask(f.dir, { question: `PRIVATE OTHER TITLE ${i}`, context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: `other-${i}` });
  }
  store.close();
  const indexes = () => f.manager.getEntries().filter(e => e.type === "custom_message" && e.customType === "inbox-index");
  await f.session.prompt("First " + "padding text ".repeat(1500));
  assert.equal(indexes().length, 1);
  assert.match(indexes()[0].content, /Unanswered questions in other sessions: Q1/);
  assert.doesNotMatch(indexes()[0].content, /PRIVATE OTHER TITLE|\[this session\]/);
  await f.session.prompt("Second " + "padding text ".repeat(1500));
  assert.equal(indexes().length, 1);
  const navigation = await f.session.navigateTree(indexes()[0].id, { summarize: false });
  assert.equal(navigation.cancelled, false);
  assert.equal(f.manager.getBranch().some(e => e.customType === "inbox-index"), false);
  await f.session.reload();
  await f.session.prompt("Branched " + "padding text ".repeat(1500));
  assert.equal(indexes().length, 1, "an abandoned-branch receipt still belongs to the session");
  await f.session.compact();
  await f.session.reload();
  await f.session.prompt("After compaction");
  assert.equal(f.calls(), 5);
  assert.equal(indexes().length, 1);
  assert.deepEqual(f.errors, []);
});

test("real Pi: changed external answers produce revision-only bounded deltas", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, ["initial", "changed", "unchanged"]);
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  const q = store.ask(f.dir, { question: "SECRET TITLE", context: "", options: [], recommended: [], recommendation: "", sessionId: "other", toolCallId: "q" });
  await f.session.prompt("Initial inventory");
  store.resolve(f.dir, q.id, 1, { status: "answered", answer: "SECRET ANSWER" });
  await f.session.prompt("Changed inventory");
  await f.session.prompt("Unchanged inventory");
  store.close();
  const entries = f.manager.getEntries().filter(e => e.type === "custom_message" && e.customType === "inbox-index");
  assert.equal(entries.length, 2);
  assert.match(entries[1].content, /Q1: unanswered → answered \(revision 2/);
  assert.doesNotMatch(entries.map(e => e.content).join("\n"), /SECRET/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: async ask returns, answer wakes idle agent, receipt survives reload", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Continuing independent work", "Answer received", "Resumed summary checked"]);
  await f.session.prompt("Ask which storage, then continue independent work");
  assert.equal(f.calls(), 2);
  const toolResult = f.manager.getEntries().find((e) => e.type === "message" && e.message.role === "toolResult");
  assert.equal(toolResult.message.details.id, "Q1");
  assert.equal(toolResult.message.details.status, "pending");
  assert.equal(toolResult.message.details.sessionId, f.manager.getSessionId());
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  try { assert.equal(store.get(f.dir, "Q1").sessionId, f.manager.getSessionId()); }
  finally { store.close(); }
  await f.session.prompt("/inbox answer Q1 SQLite with transactions");
  await eventually(() => f.calls() === 3, "answer must wake idle origin");
  await f.session.waitForIdle();
  const receipts = () => f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.equal(receipts().length, 1);
  assert.match(f.contexts[2], /SQLite with transactions/);
  assert.match(readFileSync(f.manager.getSessionFile(), "utf8"), /SQLite with transactions/);
  await f.session.reload();
  await new Promise((r) => setTimeout(r, 1200));
  await f.session.waitForIdle();
  assert.equal(f.calls(), 3, "reload must not re-wake for a persisted answer receipt");
  assert.equal(receipts().length, 1);
  await f.session.prompt("Check the resumed decisions summary");
  assert.doesNotMatch(f.contexts[3], /\[this session\]/);
  assert.equal(receipts().length, 1, "a later prompt does not reinsert a delivered answer");
  assert.deepEqual(f.errors, []);
});

test("real Pi: switching from SQLite to PostgreSQL does not suppress a different Q1 of the same revision", async t => {
  const { ownedPostgres } = await import('./postgres-fixture.ts');
  const { PostgresInboxStore } = await import('../src/postgres.ts');
  const cluster = await ownedPostgres();
  t.after(() => cluster.stop());
  t.after(() => { delete process.env.PI_INBOX_POSTGRES_CONFIG; });
  const f = await fixture(t, [[ask], 'Waiting', 'Saw the first answer', 'Saw the second answer', 'Next prompt']);
  await f.session.prompt('Ask');
  await f.session.prompt('/inbox answer Q1 first-store-response');
  await eventually(() => f.calls() === 3, 'the SQLite receipt must exist');
  await f.session.waitForIdle();
  const { path } = cluster.create();
  const other = new PostgresInboxStore(path);
  try {
    const item = other.ask(f.dir, { ...ask.arguments, question: 'Different decision?', recommended: [],
      sessionId: f.manager.getSessionId(), toolCallId: 'pg' });
    other.resolve(f.dir, item.id, item.revision, { status: 'answered', answer: 'second-store-response' });
  } finally { other.close(); }
  process.env.PI_INBOX_POSTGRES_CONFIG = path;
  await f.session.reload();
  await eventually(() => f.calls() === 4, 'PostgreSQL Q1 must not be hidden by the SQLite receipt');
  await f.session.waitForIdle();
  assert.match(f.contexts[3], /second-store-response/);
  assert.doesNotMatch(f.contexts[3], /first-store-response/);
  await f.session.reload();
  await f.session.prompt('Continue');
  assert.equal(f.calls(), 5);
  assert.deepEqual(f.errors, []);
});

test("real Pi: a notice in the context leaves a system message that stands after it in its place", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Continuing independent work", "Answer received", "After the tool change"]);
  await f.session.prompt("Ask which storage, then continue independent work");
  await f.session.prompt("/inbox answer Q1 SQLite with transactions");
  await eventually(() => f.calls() === 3, "answer must wake idle origin");
  await f.session.waitForIdle();
  // A change of the active tools after the notice: Pi declares it in a system message at the place of the change.
  f.session.setActiveToolsByName(["inbox"]);
  await f.session.prompt("Go on");
  const sent = JSON.parse(f.contexts[3]).messages;
  // Pi hands a custom message to the provider as a user message: the notice is told by the answer it carries.
  const notice = sent.findIndex((m) => m.role !== "system" && JSON.stringify(m.content).includes("SQLite with transactions"));
  const systems = sent.flatMap((m, index) => m.role === "system" ? [index] : []);
  assert.ok(notice > 0, "the notice is in the request");
  assert.equal(systems[0], 0);
  assert.ok(systems.at(-1) > notice, `the tool change is declared after the notice, where it happened: system messages at ${systems}, the notice at ${notice}`);
  assert.deepEqual(sent[systems.at(-1)].toolsRemoved.map((tool) => tool.name), ["hold"]);
  assert.ok(sent[0].toolsAdded.some((tool) => tool.name === "hold"), "the head declares what it declared before the change");
  assert.deepEqual(f.errors, []);
});

test("real Pi: agent records chat answers and dismissals through the declared schema", { timeout: 15000 }, async (t) => {
  const dismissQuestion = { ...ask, id: "ask-2", arguments: { action: "ask", question: "Superseded question?" } };
  const resolveCall = (action, id, answer) => ({ type: "toolCall", id: `record-${id}`, name: "inbox",
    arguments: { action, id, revision: 1, ...(answer === undefined ? {} : { answer }) } });
  const f = await fixture(t, [[ask, dismissQuestion], "Waiting for your decisions",
    [resolveCall("answer", "Q1", "Use SQLite with transactions"), resolveCall("dismiss", "Q2")], "Chat decisions recorded"]);
  await f.session.prompt("Ask two questions and continue independent work");
  await f.session.prompt("Use SQLite with transactions for Q1. Dismiss Q2; it is superseded.");
  await f.session.waitForIdle();
  const results = f.manager.getEntries().filter((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === "inbox").map((e) => e.message);
  assert.equal(results.length, 4);
  assert.ok(results.every((r) => !r.isError), JSON.stringify(results));
  assert.equal(results[2].details.status, "answered");
  assert.equal(results[3].details.status, "dismissed");
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  try {
    assert.equal(store.get(f.dir, "Q1").answer, "Use SQLite with transactions");
    assert.equal(store.get(f.dir, "Q2").status, "dismissed");
  } finally { store.close(); }
  const schema = JSON.stringify(JSON.parse(f.contexts[0]).messages.filter((m) => m.role === "system")
    .flatMap((m) => m.toolsAdded ?? []).find((tool) => tool.name === "inbox"));
  assert.match(schema, /revision/);
  assert.match(schema, /dismiss/);
  assert.match(f.contexts[3], /Use SQLite with transactions/);
  const receipts = f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.equal(receipts.length, 0, "persisted full tool results suppress redundant automatic notices");
  await new Promise((r) => setTimeout(r, 1200));
  assert.equal(f.calls(), 4, "recording must not cause repeated wake-ups");
  assert.deepEqual(f.errors, []);
});

test("real Pi: cancelling busy work retains the admitted answer without restarting cancelled work", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", { waitForAbort: true, content: [] }, "Continue with answer"]);
  await f.session.prompt("Ask the storage question");
  const running = f.session.prompt("Start unrelated slow work");
  await eventually(() => f.calls() === 3, "slow request must start");
  await f.session.prompt("/inbox answer Q1 Keep the accepted answer across cancellation");
  f.session.clearQueue();
  await f.session.abort();
  await running;
  const receipts = f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.equal(receipts.length, 1, "an accepted answer must remain in context after clearQueue/abort");
  assert.equal(f.calls(), 3, "cancellation must clear wake intent, not start another model request");
  await f.session.prompt("Continue now");
  assert.match(f.contexts[3], /Keep the accepted answer across cancellation/);
  assert.deepEqual(f.errors, []);
});

// An answer during the run's final request continues the run. Interactive "dequeue to edit"
// calls clearQueue() without abort, also when nothing is queued; that must not cancel the wake.
for (const dequeue of ["none", "queued input", "nothing queued"]) {
  test(`real Pi: an answer during the final model request continues the run (dequeue: ${dequeue})`, { timeout: 15000 }, async (t) => {
    const f = await fixture(t, [[ask], "Independent work",
      { waitForRelease: true, content: [{ type: "text", text: "Finishing independent work" }] }, "Continuing with the answer"]);
    await f.session.prompt("Ask the storage question");
    const running = f.session.prompt("Start final independent work");
    await eventually(() => f.calls() === 3, "final request must start");
    if (dequeue === "queued input") await f.session.prompt("Queued user text", { streamingBehavior: "followUp" });
    await f.session.prompt("/inbox answer Q1 Answer during the final request");
    if (dequeue !== "none") {
      assert.deepEqual(f.session.clearQueue(), { steering: [], followUp: dequeue === "queued input" ? ["Queued user text"] : [] });
    }
    f.release();
    await running;
    await eventually(() => f.calls() === 4, "the answer must continue the run");
    await f.session.waitForIdle();
    assert.deepEqual(providerRoles(f.contexts[3]).slice(-2), ["assistant", "user"], "the answer follows the final reply");
    assert.match(f.contexts[3], /Answer during the final request/);
    assert.doesNotMatch(f.contexts[3], /Queued user text/, "dequeued input returns to the editor, not to the model");
    await new Promise((r) => setTimeout(r, 200));
    assert.equal(f.calls(), 4);
    assert.deepEqual(f.errors, []);
  });
}

test("real Pi: queued answer is revalidated when another session withdraws it before delivery", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", { waitForRelease: true, content: [] }, "Decision remains pending", "Withdrawal received"]);
  await f.session.prompt("Ask the storage question");
  const running = f.session.prompt("Start slow independent work");
  await eventually(() => f.calls() === 3, "slow request must start");
  await f.session.prompt("/inbox answer Q1 OLD APPROVAL");
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  const q = store.get(f.dir, "Q1");
  store.resolve(f.dir, q.id, q.revision, { status: "pending" });
  store.close();
  f.release();
  await running;
  await f.session.waitForIdle();
  assert.ok(f.contexts[3]);
  assert.doesNotMatch(f.contexts[3], /OLD APPROVAL/, "withdrawn queued snapshot must not reach the provider as a current answer");
  assert.match(f.contexts[3], /previous answer has been withdrawn/);
  assert.deepEqual(f.errors, []);
});

// Specified by the user (inbox Q534 of project ponygirls): a notice is checked by the first request that carries it,
// and what that request sent stays for the rest of the session.
test("real Pi: a later request begins with what the request before it sent, also after a reload and a changed answer", { timeout: 20000 }, async (t) => {
  const f = await fixture(t, [[ask], "Continuing independent work", "Answer received", "Changed answer received"]);
  await f.session.prompt("Ask which storage, then continue independent work");
  await f.session.prompt("/inbox answer Q1 FIRST ANSWER");
  await eventually(() => f.calls() === 3, "the answer must wake the idle origin");
  await f.session.waitForIdle();
  const first = JSON.parse(f.contexts[2]).messages;
  assert.match(f.contexts[2], /FIRST ANSWER/);
  await f.session.reload();
  await new Promise((r) => setTimeout(r, 1200));
  await f.session.waitForIdle();
  assert.equal(f.calls(), 3);
  answerExternally(f.dir, "SECOND ANSWER");
  await eventually(() => f.calls() === 4, "the changed answer must wake the origin");
  await f.session.waitForIdle();
  const second = JSON.parse(f.contexts[3]).messages;
  assert.deepEqual(second.slice(0, first.length), first, "the provider's prompt cache holds up to here: nothing that was sent has changed");
  assert.doesNotMatch(JSON.stringify(first), /SECOND ANSWER/);
  assert.match(JSON.stringify(second.slice(first.length)), /SECOND ANSWER/);
  const outcomes = f.manager.getEntries().filter((e) => e.type === "custom" && e.customType === "inbox-notice-outcome").map((e) => [e.data.id, e.data.revision, e.data.kind]);
  assert.deepEqual(outcomes, [["Q1", 2, "current"], ["Q1", 3, "current"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: a pre-admitted notice does not repeat a later full get in provider context", { timeout: 15000 }, async (t) => {
  const get = { type: "toolCall", id: "get-current", name: "inbox", arguments: { action: "get", id: "Q1" } };
  const f = await fixture(t, [[ask], "Independent work", { waitForRelease: true, content: [hold, get] }, "Read the current answer once"]);
  await f.session.prompt("Ask the storage question");
  const running = f.session.prompt("Start held work");
  await eventually(() => f.calls() === 3, "provider request must be held before get executes");
  await f.session.prompt("/inbox answer Q1 PRE_ADMITTED_ANSWER");
  f.release();
  await eventually(() => f.holds.length === 1, "held tool must start");
  f.holds[0].resolve();
  await running; await f.session.waitForIdle();
  assert.equal(f.calls(), 4);
  const notices = f.manager.getEntries().filter(e => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.equal(notices.length, 1, "SDK-owned admission cannot be retracted from the journal");
  const visible = JSON.parse(f.contexts[3]).messages.filter(m => JSON.stringify(m).includes("PRE_ADMITTED_ANSWER"));
  assert.equal(visible.length, 1, "only the full get result exposes the answer body");
  assert.equal(visible[0].role, "toolResult");
  assert.deepEqual(f.errors, []);
});

test("real Pi: another connection answers while origin remains open; polling delivers full answer", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", "External answer received"]);
  await f.session.prompt("Ask the storage question");
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  const q = store.list(f.dir)[0];
  assert.ok(q);
  store.resolve(f.dir, q.id, q.revision, { status: "answered", answer: "Use SQLite; retain all answers" });
  store.close();
  await eventually(() => f.calls() === 3, "polling must observe answers from other sessions");
  await f.session.waitForIdle();
  assert.match(f.contexts[2], /Use SQLite; retain all answers/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: an answer during tool execution reaches the next request right after the tool result", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", [hold], "Saw the answer after the tool result"]);
  await f.session.prompt("Ask the storage question");
  const running = f.session.prompt("Start held independent work");
  await eventually(() => f.holds.length === 1, "held tool must start");
  await f.session.prompt("/inbox answer Q1 Answer during a tool call");
  f.holds[0].resolve();
  await running;
  await f.session.waitForIdle();
  await new Promise((r) => setTimeout(r, 200));
  await f.session.waitForIdle();
  assert.equal(f.calls(), 4, "the answer joins the tool continuation; no separate wake request");
  const branch = f.manager.getBranch();
  for (const [index, entry] of branch.entries()) {
    if (entry.type !== "message" || entry.message.role !== "assistant" || entry.message.stopReason !== "toolUse") continue;
    assert.equal(branch[index + 1]?.message?.role, "toolResult", "nothing may be persisted between a tool call and its result");
  }
  assert.deepEqual(providerRoles(f.contexts[3]).slice(-3), ["assistant", "toolResult", "user"]);
  assert.match(JSON.stringify(JSON.parse(f.contexts[3]).messages.at(-1)), /Answer during a tool call/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: an answer admitted while a prompt is being prepared joins that prompt instead of rejecting it", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", { waitForRelease: true, content: [{ type: "text", text: "Prompt answered with the decision" }] }], { inputDelayMs: 300 });
  await f.session.prompt("Ask the storage question");
  const prompt = f.session.prompt("New user request").then(() => "accepted", (error) => `rejected: ${error.message}`);
  await new Promise((r) => setTimeout(r, 50));
  await f.session.prompt("/inbox answer Q1 Answer during preparation");
  // Hold the next request past the prompt's preparation, as a real provider would.
  await eventually(() => f.calls() === 3, "a model request must start");
  await new Promise((r) => setTimeout(r, 400));
  f.release();
  assert.equal(await prompt, "accepted");
  await f.session.waitForIdle();
  await new Promise((r) => setTimeout(r, 200));
  await f.session.waitForIdle();
  assert.equal(f.calls(), 3, "the committed answer joins the user's run; no separate wake request");
  assert.match(f.contexts[2], /Answer during preparation/);
  assert.match(f.contexts[2], /New user request/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: resuming with an undelivered answer folds it into an immediate first prompt", { timeout: 15000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "inbox-host-"));
  const first = await fixture(t, [[ask], "Independent work"], { dir });
  await first.session.prompt("Ask the storage question");
  const sessionFile = first.manager.getSessionFile();
  first.session.dispose();
  answerExternally(dir, "Answered while the session was closed");
  const resumed = await fixture(t, [{ waitForRelease: true, content: [{ type: "text", text: "Resumed with the answer" }] }], { dir, sessionFile, inputDelayMs: 20 });
  const prompt = resumed.session.prompt("Initial request").then(() => "accepted", (error) => `rejected: ${error.message}`);
  await eventually(() => resumed.calls() === 1, "a model request must start");
  await new Promise((r) => setTimeout(r, 100));
  resumed.release();
  assert.equal(await prompt, "accepted");
  await resumed.session.waitForIdle();
  await new Promise((r) => setTimeout(r, 200));
  await resumed.session.waitForIdle();
  assert.equal(resumed.calls(), 1);
  assert.match(resumed.contexts[0], /Answered while the session was closed/);
  assert.doesNotMatch(resumed.contexts[0], /\[this session\]/);
  assert.match(resumed.contexts[0], /Origin: current session/);
  assert.match(resumed.contexts[0], /Initial request/);
  assert.deepEqual(resumed.errors, []);
});

test("real Pi: OFF suppresses answer admission and automatic context, manual inbox works, ON reconciles", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", "Still working independently", "Re-enabled with the saved answer"]);
  await f.session.prompt("Ask the storage question");
  assert.ok(declaredTools(f.contexts[0]).has("inbox"));
  await f.session.prompt("/inbox off");
  f.session.setActiveToolsByName(["inbox", "hold"]);
  assert.equal(f.calls(), 2, "control command never makes inference");
  assert.ok(!f.session.getActiveToolNames().includes("inbox"));
  assert.equal(existsSync(join(f.dir, "decisions.json")), false, "session controls never write global defaults");
  await f.session.prompt("/inbox answer Q1 Answer saved while OFF");
  await new Promise((r) => setTimeout(r, 1200));
  assert.equal(f.calls(), 2, "disabled polling must not wake the agent");
  await f.session.prompt("Continue independent work while decisions is disabled");
  assert.doesNotMatch(f.contexts[2], /Project decisions:|User answer:|Answer saved while OFF/);
  assert.ok(!declaredTools(f.contexts[2]).has("inbox"), "explicit activation cannot expose a hidden tool to the provider");
  await f.session.prompt("/inbox on");
  await eventually(() => f.calls() === 4, "ON must reconcile the outstanding answer");
  await f.session.waitForIdle();
  assert.ok(f.session.getActiveToolNames().includes("inbox"));
  assert.match(f.contexts[3], /Answer saved while OFF/);
  assert.ok(declaredTools(f.contexts[3]).has("inbox"));
  await new Promise((r) => setTimeout(r, 1200));
  assert.equal(f.calls(), 4, "reconciled answer must not repeatedly wake the origin");
  assert.deepEqual(f.errors, []);
});

test("real Pi: global OFF is inert at startup; session settings survive reload/resume, branches and forks", { timeout: 15000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "inbox-host-"));
  const defaults = '{"version":1,"enabled":false}\n';
  writeFileSync(join(dir, "decisions.json"), defaults);
  const f = await fixture(t, ["No automatic decisions"], { dir });
  assert.ok(!f.session.getActiveToolNames().includes("inbox"));
  assert.equal(existsSync(join(dir, "decisions", "questions.sqlite")), false, "OFF startup must not initialize question storage");
  await f.session.prompt("/inbox status");
  await f.session.prompt("/inbox on");
  assert.ok(f.session.getActiveToolNames().includes("inbox"));
  assert.equal(readFileSync(join(dir, "decisions.json"), "utf8"), defaults);
  await f.session.prompt("/inbox default on");
  await f.session.prompt("/inbox off");
  await f.session.reload();
  assert.ok(!f.session.getActiveToolNames().includes("inbox"));
  await f.session.prompt("Continue without decision automation");
  const resumed = sdk.SessionManager.open(f.manager.getSessionFile());
  assert.equal(sessionEnabled(resumed.getEntries(), resumed.getSessionId(), SESSION_SETTING_TYPE), false);
  const anchor = resumed.getEntries().find((e) => e.type === "custom" && e.customType === SESSION_SETTING_TYPE).id;
  resumed.branch(anchor);
  assert.equal(sessionEnabled(resumed.getEntries(), resumed.getSessionId(), SESSION_SETTING_TYPE), false);
  const fork = sdk.SessionManager.forkFrom(f.manager.getSessionFile(), join(dir, "child"), dir);
  assert.notEqual(fork.getSessionId(), resumed.getSessionId());
  assert.equal(sessionEnabled(fork.getEntries(), fork.getSessionId(), SESSION_SETTING_TYPE), null);
  await f.session.prompt("/inbox inherit");
  assert.ok(f.session.getActiveToolNames().includes("inbox"));
  assert.equal(f.calls(), 1);
  assert.deepEqual(f.errors, []);
});

/** An extension that reads the /pony entries as the overview does: on its own command, with that command's context. */
function overviewExtension(seen) {
  return (pi) => {
    pi.registerCommand("overview", { description: "Collect the entries", handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
      for (const entry of collectPonyEntries(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter((action) => !commands.has(action.command.split(" ")[0])), summary: entry.summary(ctx) });
      }
    } });
  };
}

test("real Pi: an overview extension loaded beside it collects the entry; its actions are commands of the session", { timeout: 15000 }, async (t) => {
  const seen = [];
  const f = await fixture(t, [[ask], "Continuing independent work"], { beside: [overviewExtension(seen)] });
  await f.session.prompt("/overview");
  assert.deepEqual(f.errors, []);
  assert.deepEqual(seen.map(({ id, unregistered }) => ({ id, unregistered })), [{ id: "inbox", unregistered: [] }]);
  assert.deepEqual(seen[0].summary, { state: { text: "nothing pending", state: "settled" },
    facts: [[{ label: "Automation", value: [{ text: "on", state: "ok" }, { text: "inherited global default" }] }]] });
  await f.session.prompt("Ask which storage, then continue independent work");
  seen.length = 0;
  await f.session.prompt("/overview");
  assert.deepEqual(seen[0].summary.state, { text: "1 pending · 1 from this session", state: "attention" });
  assert.deepEqual(seen[0].summary.facts.map((group) => group.map((fact) => fact.label)), [["Here", "Automation"]]);
  assert.deepEqual(seen[0].summary.facts[0][0].value, [{ text: "Q1 Which storage?" }]);
  assert.equal(f.calls(), 2, "reading the entry makes no inference");
  assert.deepEqual(f.errors, []);
});

test("real Pi: with the inbox off from the start, the overview's read initializes no question storage", { timeout: 15000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "inbox-host-"));
  writeFileSync(join(dir, "decisions.json"), '{"version":1,"enabled":false}\n');
  const seen = [];
  const f = await fixture(t, [], { dir, beside: [overviewExtension(seen)] });
  await f.session.prompt("/overview");
  assert.deepEqual(seen.map(({ id, summary }) => ({ id, state: summary.state })), [{ id: "inbox", state: { text: "not read · automation off", state: "settled" } }]);
  assert.equal(existsSync(join(dir, "decisions", "questions.sqlite")), false, "the overview must not initialize question storage either");
  assert.deepEqual(f.errors, []);
});

test("real Pi: OFF filters a previously admitted notice but does not retract its wake intent", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, [[ask], "Independent work", { waitForRelease: true, content: [] }, "Completed without decision context"]);
  await f.session.prompt("Ask the storage question");
  const running = f.session.prompt("Start held model request");
  await eventually(() => f.calls() === 3, "held request must start");
  await f.session.prompt("/inbox answer Q1 Admitted before OFF");
  await f.session.prompt("/inbox off");
  f.release(); await running; await f.session.waitForIdle();
  assert.equal(f.calls(), 4, "the retained ingress owns the already-admitted wake");
  assert.doesNotMatch(f.contexts[3], /Project decisions:|Admitted before OFF/);
  assert.deepEqual(f.errors, []);
});

// Specified by the user: an agent that needs the operator to do something posts an operator action into the inbox.
test("real Pi: an operator action is requested through the declared schema; the user's report wakes the idle agent once", { timeout: 15000 }, async (t) => {
  const request = { type: "toolCall", id: "request-1", name: "inbox", arguments: { action: "request", request: "Merge MR !12 into trunk",
    instructions: "1. Open the merge request.\n2. Press Merge.", context: "The assistant may not merge; part 2 waits on it." } };
  const f = await fixture(t, [[request], "Independent work", "Report received", "Checked the resumed inbox"]);
  await f.session.prompt("Request the merge and continue independent work");
  assert.equal(f.calls(), 2);
  const result = f.manager.getEntries().filter((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === "inbox").map((e) => e.message)[0];
  assert.equal(result.isError, false, JSON.stringify(result));
  assert.deepEqual([result.details.id, result.details.kind, result.details.status], ["OA1", "action", "pending"]);
  const schema = JSON.stringify(JSON.parse(f.contexts[0]).messages.filter((m) => m.role === "system")
    .flatMap((m) => m.toolsAdded ?? []).find((tool) => tool.name === "inbox"));
  for (const word of ["request", "instructions", "recommended", "done", "note"]) assert.ok(schema.includes(`"${word}"`), `${word} is declared`);
  await f.session.prompt("/inbox done OA1 Merged; the pipeline on trunk is green");
  await eventually(() => f.calls() === 3, "the report must wake the idle agent");
  await f.session.waitForIdle();
  assert.match(f.contexts[2], /Operator action update/);
  assert.match(f.contexts[2], /Merge MR !12 into trunk/);
  assert.match(f.contexts[2], /The user reports this action as done\./);
  assert.match(f.contexts[2], /Merged; the pipeline on trunk is green/);
  const receipts = () => f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.equal(receipts().length, 1);
  assert.deepEqual([receipts()[0].details.id, receipts()[0].details.revision, receipts()[0].details.status], ["OA1", 2, "done"]);
  await new Promise((r) => setTimeout(r, 1200));
  assert.equal(f.calls(), 3, "a delivered report must not wake the agent again");
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  try {
    const action = store.get(f.dir, "OA1");
    assert.deepEqual([action.status, action.note, action.revision], ["done", "Merged; the pipeline on trunk is green", 2]);
  } finally { store.close(); }
  await f.session.prompt("Check the resumed inbox");
  assert.equal(receipts().length, 1);
  assert.doesNotMatch(f.contexts[3], /Pending operator actions/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: blocking and commenting wake the requesting session without resolving its question", { timeout: 15000 }, async (t) => {
  const ask = { type: "toolCall", id: "ask-1", name: "inbox", arguments: { action: "ask", question: "Which reviewer?" } };
  const f = await fixture(t, [[ask], "Waiting", "Blocked update received", "Discussion received"]);
  await f.session.prompt("Ask about the reviewer");
  assert.equal(f.calls(), 2);
  await f.session.prompt("/inbox block Q1 No reviewer available");
  await eventually(() => f.calls() === 3, "the blocker must wake the requesting session");
  await f.session.waitForIdle();
  assert.match(f.contexts[2], /Status: blocked/);
  assert.match(f.contexts[2], /Current blocker:\\nNo reviewer available/);
  await f.session.prompt("/inbox comment Q1 Would a different team be able to review?");
  await eventually(() => f.calls() === 4, "the comment must wake the requesting session");
  await f.session.waitForIdle();
  assert.match(f.contexts[3], /Would a different team be able to review\?/);
  assert.doesNotMatch(f.contexts[3], /User answer|The user reopened/);
  const receipts = f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.deepEqual(receipts.map((e) => [e.details.id, e.details.revision, e.details.status]), [["Q1", 2, "blocked"], ["Q1", 3, "blocked"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: saving an answer follow-up wakes only its origin and read-state changes do not consume or repeat it", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, ["Follow-up reached the model", "Normal prompt after reload"]);
  const store = new SqliteInboxStore(join(f.dir, "decisions", "questions.sqlite"));
  t.after(() => store.close());
  const own = store.respond(f.dir, { id: null, question: "Why did the export omit blank lines?", answer: "Blank lines are skipped.",
    context: "", entryId: null, sessionId: f.manager.getSessionId(), toolCallId: "own-answer" });
  const other = store.respond(f.dir, { id: null, question: "Another export?", answer: "Another answer.",
    context: "", entryId: null, sessionId: "elsewhere", toolCallId: "other-answer" });
  const followUp = "Does this apply to quoted empty fields?";
  const otherFollowUp = "PRIVATE-TO-THE-OTHER-SESSION";
  await f.session.prompt("/inbox off");
  await f.session.prompt(`/inbox follow-up ${own.id} ${followUp}`);
  await f.session.prompt(`/inbox follow-up ${other.id} ${otherFollowUp}`);
  await f.session.prompt(`/inbox viewed ${own.id}`);
  assert.equal(f.calls(), 0);
  assert.equal(store.get(f.dir, own.id).status, "viewed");
  await f.session.prompt("/inbox on");
  await eventually(() => f.calls() === 1, "the owning session must receive the saved text even after marking it viewed");
  await f.session.waitForIdle();
  assert.ok(f.contexts[0].includes(followUp));
  assert.ok(f.contexts[0].includes(own.question));
  assert.ok(!f.contexts[0].includes(otherFollowUp));
  await f.session.prompt(`/inbox unread ${own.id}`);
  assert.equal(store.get(f.dir, own.id).status, "unread");
  await f.session.reload();
  await f.session.prompt("Continue with the export");
  assert.equal(f.calls(), 2);
  const notices = f.manager.getEntries().filter((entry) => entry.type === "custom_message" && entry.content?.includes(followUp));
  assert.equal(notices.length, 1, "marking unread and reloading do not enqueue the same follow-up again");
  assert.deepEqual(f.errors, []);
});

test("real Pi: an action requested with a marker is closed when the file appears, and that wakes the idle agent once", { timeout: 15000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "inbox-host-"));
  const marker = join(dir, "exchange", "job-1.done");
  const request = { type: "toolCall", id: "request-1", name: "inbox", arguments: { action: "request", request: "Run the exchange script job-1",
    instructions: `bash "${join(dir, "exchange", "job-1.sh")}"`, context: "The log is outside the sandbox.", marker } };
  const f = await fixture(t, [[request], "Waiting for the script", "Read the result"], { dir });
  await f.session.prompt("Ask me to run the script");
  assert.equal(f.calls(), 2);
  const result = f.manager.getEntries().filter((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === "inbox").map((e) => e.message)[0];
  assert.equal(result.isError, false, JSON.stringify(result));
  assert.ok(result.content[0].text.startsWith(`OA1 created (pending). When ${marker} appears, the inbox closes it and resumes this session`), result.content[0].text);
  const schema = JSON.parse(f.contexts[0]).messages.filter((m) => m.role === "system").flatMap((m) => m.toolsAdded ?? []).find((tool) => tool.name === "inbox");
  assert.match(schema.parameters.properties.marker.description, /^request: absolute path of a file that the action creates when it ends/);
  // A directory of the marker's name is not the file the action creates.
  mkdirSync(marker, { recursive: true });
  await new Promise((r) => setTimeout(r, 1300));
  assert.equal(f.calls(), 2, "polls that find no marker file wake nobody");

  rmdirSync(marker);
  writeFileSync(marker, "");
  await eventually(() => f.calls() === 3, "the marker must wake the idle agent");
  await f.session.waitForIdle();
  assert.match(f.contexts[2], /Operator action update/);
  assert.ok(f.contexts[2].includes(`The inbox closed this request itself: its completion marker appeared (${marker}). The user did not report completion.`));
  const store = new SqliteInboxStore(join(dir, "decisions", "questions.sqlite"));
  try {
    const action = store.get(dir, "OA1");
    assert.deepEqual([action.status, action.note, action.revision, action.closedOnMarker], ["done", null, 2, true]);
  } finally { store.close(); }
  await new Promise((r) => setTimeout(r, 1300));
  assert.equal(f.calls(), 3, "a delivered closing must not wake the agent again");
  assert.equal(f.manager.getEntries().filter((e) => e.type === "custom_message" && e.customType === "inbox-notice").length, 1);
  assert.deepEqual(f.errors, []);
});

test("real Pi: in a session with an exchange directory the tool refuses a script without its marker, and the agent's next call passes it", { timeout: 15000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "inbox-host-"));
  const exchange = join(dir, "exchange");
  const previous = process.env.SMIND_EXCHANGE_DIR;
  process.env.SMIND_EXCHANGE_DIR = exchange;
  t.after(() => { if (previous === undefined) delete process.env.SMIND_EXCHANGE_DIR; else process.env.SMIND_EXCHANGE_DIR = previous; });
  const base = { action: "request", request: "Run the exchange script job-1", instructions: `bash "${exchange}/job-1.sh"` };
  const f = await fixture(t, [[{ type: "toolCall", id: "request-1", name: "inbox", arguments: base }],
    [{ type: "toolCall", id: "request-2", name: "inbox", arguments: { ...base, marker: `${exchange}/job-1.done` } }], "Requested"], { dir });
  await f.session.prompt("Ask me to run the script");
  const results = f.manager.getEntries().filter((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === "inbox").map((e) => e.message);
  assert.deepEqual(results.map((result) => result.isError), [true, false]);
  assert.ok(results[0].content[0].text.includes(`This request names the exchange script ${exchange}/job-1.sh and gives no marker. Pass marker with the file the script creates when it ends (${exchange}/job-1.done by the environment skill)`), results[0].content[0].text);
  assert.deepEqual([results[1].details.id, results[1].details.marker], ["OA1", `${exchange}/job-1.done`], "the refused call stored nothing");
  assert.deepEqual(f.errors, []);
});

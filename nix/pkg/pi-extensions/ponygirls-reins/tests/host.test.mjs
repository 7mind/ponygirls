import assert from "node:assert/strict";
import { once } from "node:events";
import { cpSync, mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { homedir, tmpdir, userInfo } from "node:os";
import { dirname, join, resolve } from "node:path";
import { test } from "node:test";
import { setTimeout as wait } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { createAssistantMessageEventStream } from "@earendil-works/pi-ai";
import { createAgentSession, createAgentSessionRuntime, createSyntheticSourceInfo, DefaultResourceLoader,
  ModelRuntime, SessionManager, SettingsManager } from "@earendil-works/pi-coding-agent";
import { WebSocketServer } from "ws";
import { checkPonySummary, collectPonyEntries, PLAIN_THEME, PONY_ENTER, PONY_ORDER } from "@ponygirls/pi-ui";
import { visibleWidth } from "@earendil-works/pi-tui";
import { ACTIVITY_ENTRY } from "../src/activity.ts";
import { BADGE_KEY } from "../src/badge.ts";
import { fromHome } from "../src/node.ts";
import { SqliteInboxStore } from "../../ponygirls-inbox/src/store.ts";
import { FILENAME, SESSION_SETTING } from "../src/settings.ts";
import { receipt, wire } from "./wire.ts";

delete process.env.PI_INBOX_POSTGRES_CONFIG;
const extension = resolve(import.meta.dirname, "../index.ts");
const cost = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 };
const usage = { ...cost, totalTokens: 0, cost: { ...cost, total: 0 } };

async function until(read, reason) {
  const deadline = Date.now() + 5_000;
  while (Date.now() < deadline) {
    const result = read();
    if (result) return result;
    await wait(10);
  }
  assert.fail(reason);
}

// Standalone package tests and Nix tests use the same unmodified sibling extension.
function stageInbox(root) {
  const sibling = resolve(import.meta.dirname, "../../ponygirls-inbox");
  const path = join(root, "inbox", "index.ts");
  mkdirSync(dirname(path));
  cpSync(join(sibling, "src"), join(root, "inbox", "src"), { recursive: true });
  cpSync(join(sibling, "index.ts"), path);
  cpSync(resolve(sibling, "../model-ids.ts"), join(root, "model-ids.ts"));
  const scope = join(root, "node_modules", "@ponygirls");
  mkdirSync(scope, { recursive: true });
  for (const name of ["pi-settings", "pi-ui"]) {
    const entry = fileURLToPath(import.meta.resolve(`@ponygirls/${name}`));
    symlinkSync(dirname(dirname(entry)), join(scope, name));
  }
  return path;
}

async function host(t, flags, scenario) {
  const root = mkdtempSync(join(tmpdir(), "reins-pi-"));
  const agentDir = join(root, "agent"), cwd = join(root, "work");
  mkdirSync(agentDir);
  mkdirSync(cwd);
  const server = new WebSocketServer({ host: "127.0.0.1", port: 0 });
  await once(server, "listening");
  const clients = [], requests = [], inputs = [], errors = [], widgets = [];
  const release = Promise.withResolvers();
  let runtime, api;
  t.after(async () => {
    release.resolve();
    if (runtime) await runtime.dispose();
    for (const socket of server.clients) socket.terminate();
    server.close();
    rmSync(root, { recursive: true, force: true });
    assert.deepEqual(errors, []);
  });
  server.on("connection", socket => {
    const frames = [];
    const closed = once(socket, "close");
    socket.on("message", (data, binary) => {
      assert.ok(binary);
      frames.push(receipt(data));
    });
    let next = 0;
    const send = command => {
      const ticket = String(++next);
      socket.send(wire(ticket, command));
      return ticket;
    };
    clients.push({ frames, closed, send, terminate: () => socket.terminate(),
      presence: () => frames.filter(f => f.Publish).at(-1)?.Publish.presence,
      async call(command) {
        const ticket = send(command);
        return until(() => frames.find(f => f.Finish?.ticket === ticket)?.Finish.result, `missing reply for ${ticket}`);
      },
    });
  });
  const tokenPath = join(root, "operator-token");
  writeFileSync(tokenPath, "b".repeat(43), { mode: 0o600 });
  process.env.PI_CODING_AGENT_DIR = agentDir;
  process.env.PI_REINS_URL = `http://127.0.0.1:${server.address().port}`;
  process.env.PI_REINS_TOKEN_FILE = tokenPath;
  const save = values => writeFileSync(join(agentDir, FILENAME), JSON.stringify({ version: 1, ...values }));
  save(flags);
  const paths = [extension];
  if (scenario === "inbox") paths.push(stageInbox(root));
  const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  settingsManager.setProjectTrusted(true);
  const uiContext = { setWidget(key, factory, options) { widgets.push({ key, factory, options }); }, notify(message, type) { if (type === "error") errors.push(message); } };
  const bindings = { mode: "tui", uiContext, onError: error => errors.push(error) };
  runtime = await createAgentSessionRuntime(async ({ sessionManager, sessionStartEvent }) => {
    const loader = new DefaultResourceLoader({ cwd, agentDir, settingsManager, additionalExtensionPaths: paths,
      noSkills: true, noThemes: true, noContextFiles: true,
      promptsOverride: () => ({ prompts: [{ name: "template", filePath: "/synthetic/template.md", description: "synthetic",
        sourceInfo: createSyntheticSourceInfo("/synthetic/template.md", { source: "sdk" }), content: "expanded template" }], diagnostics: [] }),
      extensionFactories: [pi => {
        api = pi;
        pi.on("input", event => {
          inputs.push(event);
          if (event.text === "transform") return { action: "transform", text: "/template" };
        });
        pi.registerTool({ name: "gate", label: "Gate", description: "Hold the test run", parameters: { type: "object", properties: {} },
          async execute() {
            await release.promise;
            return { content: [{ type: "text", text: "released" }], details: undefined };
          } });
      }],
    });
    await loader.reload();
    assert.deepEqual(loader.getExtensions().errors, []);
    const modelRuntime = await ModelRuntime.create({ authPath: join(agentDir, "auth.json"), modelsPath: null, refreshOnCreate: false });
    modelRuntime.registerProvider("reins-fixture", { baseUrl: "http://fixture.invalid", apiKey: "fixture-only", api: "openai-completions",
      models: [{ id: "local", name: "Local", reasoning: false, input: ["text"], cost, contextWindow: 100000, maxTokens: 1000 }],
      streamSimple(model, context, options) {
        const stream = createAssistantMessageEventStream();
        requests.push({ sessionId: sessionManager.getSessionId(), messages: structuredClone(context.messages) });
        const first = requests.length === 1;
        const tool = scenario === "tool" && first;
        const finish = () => {
          const message = { role: "assistant", api: model.api, provider: model.provider, model: model.id, usage,
            content: tool ? [{ type: "toolCall", id: "gate-1", name: "gate", arguments: {} }] : [{ type: "text", text: "reply" }],
            stopReason: options.signal.aborted ? "aborted" : tool ? "toolUse" : "stop", timestamp: Date.now() };
          stream.push({ type: "start", partial: message });
          stream.push({ type: "done", reason: message.stopReason, message });
          stream.end();
        };
        if (scenario === "abort" && first) options.signal.addEventListener("abort", finish, { once: true });
        else queueMicrotask(finish);
        return stream;
      },
    });
    const result = await createAgentSession({ agentDir, cwd, sessionManager, sessionStartEvent, modelRuntime,
      model: modelRuntime.getModel("reins-fixture", "local"), thinkingLevel: "off", settingsManager, resourceLoader: loader,
      tools: scenario === "inbox" ? ["inbox"] : ["gate"] });
    return { ...result, services: { modelRuntime, agentDir, cwd }, diagnostics: [] };
  }, { agentDir, cwd, sessionManager: SessionManager.inMemory(cwd) });
  runtime.setRebindSession(session => session.bindExtensions(bindings));
  const peer = async index => {
    await until(() => clients[index]?.presence(), `Pi did not publish on connection ${index}`);
    return clients[index];
  };
  return { runtime, agentDir, cwd, requests, inputs, errors, widgets, release, save, settingsManager, bindings, peer, clients, get api() { return api; } };
}

function activity(session) {
  return session.sessionManager.getEntries().filter(entry => entry.type === "custom" && entry.customType === ACTIVITY_ENTRY).map(entry => entry.data);
}

function reinsRow(api) {
  const row = collectPonyEntries(api.events).find(value => value.order === PONY_ORDER.reins);
  assert.ok(row);
  return row;
}

function users(request) {
  return request.messages.filter(m => m.role === "user").map(m => typeof m.content === "string" ? m.content : m.content.map(p => p.text).join(""));
}

test("Pi SDK: real busy turn delivers a follow-up only after its tools and next assistant message; no template expansion", { timeout: 15_000 }, async t => {
  const f = await host(t, { prompts: true }, "tool");
  const { session } = f.runtime;
  await session.bindExtensions(f.bindings);
  assert.deepEqual(f.errors, []);
  const peer = await f.peer(0);
  session.setSessionName("remote test");
  await until(() => peer.presence().name === "remote test", "renamed session not published");
  // Where the session runs and when it was created, from pi itself; before a prompt it is called by nothing.
  const announced = peer.presence();
  // The temporary directory of this run may lie below the home of who runs it: then it is written from there.
  assert.deepEqual([announced.user, announced.cwd, announced.firstMessage], [userInfo().username, fromHome(f.cwd, homedir()), ""]);
  assert.equal(announced.startedAt, new Date(session.sessionManager.getHeader().timestamp).toISOString());
  assert.equal(announced.since, announced.startedAt);
  const run = session.prompt("local first");
  await until(() => peer.presence().busy && f.requests.length === 1, "first turn did not start");
  const started = Date.parse(peer.presence().since);
  assert.ok(Number.isFinite(started) && started >= Date.parse(announced.startedAt));
  await until(() => peer.presence().firstMessage === "local first", "the session is not called by its first prompt");
  const text = "remote\nfollow-up";
  assert.deepEqual(await peer.call({ Prompt: { text } }), { Submitted: { busy: true } });
  await until(() => session.getFollowUpMessages().includes(text), "not enqueued as a follow-up");
  assert.equal(f.requests.length, 1);
  assert.equal(f.inputs.at(-1).source, "extension");
  assert.equal(f.inputs.at(-1).streamingBehavior, "followUp");
  f.release.resolve();
  await run;
  await session.waitForIdle();
  assert.equal(f.requests.length, 3);
  assert.deepEqual(users(f.requests[1]), ["local first"]);
  assert.deepEqual(users(f.requests[2]), ["local first", text]);
  assert.deepEqual(f.requests[2].messages.map(m => m.role).slice(-4), ["assistant", "toolResult", "assistant", "user"]);
  await until(() => !peer.presence().busy, "idle state not published");
  assert.ok(Date.parse(peer.presence().since) >= started, "an idle session rests since its run ended");
  assert.equal(peer.presence().firstMessage, "local first");
  assert.deepEqual(await peer.call({ Prompt: { text: "transform" } }), { Submitted: { busy: false } });
  await until(() => f.requests.length === 4, "idle prompt not submitted");
  await session.waitForIdle();
  assert.equal(users(f.requests[3]).at(-1), "/template");
  await session.prompt("/template");
  assert.equal(users(f.requests[4]).at(-1), "expanded template");
  const receipts = activity(session);
  assert.deepEqual(receipts.map(entry => entry.busy), [true, false]);
  for (const receipt of receipts) {
    assert.equal(receipt.sessionId, session.sessionId);
    assert.equal(receipt.kind, "prompt");
    assert.ok(!JSON.stringify(receipt).includes("remote"));
    assert.ok(!JSON.stringify(f.requests).includes(receipt.at));
  }
});

test("Pi SDK: replacing a session while a provider is held does not transfer queued prompts to the new route", { timeout: 15_000 }, async t => {
  const f = await host(t, { prompts: true }, "abort");
  const old = f.runtime.session;
  await old.bindExtensions(f.bindings);
  const original = await f.peer(0);
  const run = old.prompt("old run");
  await until(() => f.requests.length === 1, "held provider not reached");
  const text = "belongs to old session";
  assert.deepEqual(await original.call({ Prompt: { text } }), { Submitted: { busy: true } });
  await until(() => old.getFollowUpMessages().includes(text), "old session not queued");
  await f.runtime.newSession();
  await run;
  await original.closed;
  const replacement = await f.peer(1);
  assert.notEqual(original.presence().sessionId, replacement.presence().sessionId);
  assert.deepEqual(f.runtime.session.getFollowUpMessages(), []);
  assert.deepEqual(activity(f.runtime.session), []);
  await replacement.call({ Prompt: { text: "new run" } });
  await until(() => f.requests.some(r => r.sessionId === replacement.presence().sessionId), "replacement did not receive new prompt");
  await f.runtime.session.waitForIdle();
  assert.deepEqual(f.requests.filter(r => r.sessionId === replacement.presence().sessionId).map(users), [["new run"]]);
});

test("Pi SDK + inbox extension: remote CAS wakes only the origin once; reload publishes metadata only", { timeout: 15_000 }, async t => {
  const f = await host(t, { inbox: true }, "inbox");
  const { session } = f.runtime;
  const writer = new SqliteInboxStore(join(f.agentDir, "decisions", "questions.sqlite"));
  t.after(() => writer.close());
  const ask = sessionId => writer.ask(f.cwd, { question: `which for ${sessionId}`, context: "private context", options: [],
    recommendation: "none", recommended: [], sessionId, toolCallId: "private tool" });
  const own = ask(session.sessionId), other = ask("closed");
  await session.bindExtensions(f.bindings);
  assert.deepEqual(f.errors, []);
  const peer = await f.peer(0);
  const before = peer.presence();
  assert.equal(before.inbox, true);
  assert.equal(before.prompts, false);
  assert.deepEqual(await peer.call({ Prompt: { text: "not allowed" } }), { Refused: { code: "Offline" } });
  assert.equal(f.inputs.length, 0);
  // A name is not a prompt: this session takes one, pi sets it as its own /name would, and an empty one clears it.
  assert.deepEqual(await peer.call({ Rename: { name: " from a browser " } }), { Renamed: { name: "from a browser" } });
  assert.equal(session.sessionManager.getSessionName(), "from a browser");
  await until(() => peer.presence().name === "from a browser", "the new name was not published");
  assert.deepEqual(await peer.call({ Rename: { name: "two\nlines" } }), { Refused: { code: "Invalid" } });
  assert.deepEqual(await peer.call({ Rename: { name: "" } }), { Renamed: { name: "" } });
  assert.equal(session.sessionManager.getSessionName(), undefined);
  await until(() => peer.presence().name === "", "the cleared name was not published");
  assert.equal(f.inputs.length, 0);
  const returned = await peer.call({ ReadItem: { id: other.id, activityOffset: 0 } });
  assert.equal(returned.Detail.item.title, other.question);
  assert.equal(returned.Detail.item.summary.sessionId, other.sessionId);
  const answer = (item, text) => peer.call({ UpdateItem: { id: item.id, revision: item.revision, change: { Answer: { text } } } });
  assert.deepEqual(await answer(other, "closed reply"), { Saved: { id: other.id, revision: 2 } });
  assert.deepEqual(await answer(other, "stale"), { Refused: { code: "Conflict" } });
  await until(() => before.inboxVersion !== peer.presence().inboxVersion, "unchanged inbox version");
  assert.deepEqual(await answer(own, "origin reply"), { Saved: { id: own.id, revision: 2 } });
  await until(() => f.requests.length, "no origin notice");
  await session.waitForIdle();
  assert.ok(JSON.stringify(f.requests[0]).includes("origin reply"));
  await session.reload();
  await peer.closed;
  const reopened = await f.peer(1);
  assert.equal(reopened.presence().projectKey, before.projectKey);
  assert.equal(reopened.presence().sessionId, before.sessionId);
  await session.prompt("next turn");
  const notices = session.sessionManager.getEntries().filter(e => e.type === "custom_message" && e.customType === "inbox-notice");
  assert.deepEqual(notices.map(e => e.details.id), [own.id]);
  const saved = activity(session);
  assert.deepEqual(saved.map(action => [action.kind, action.id]), [["rename", null], ["rename", null], ["answer", other.id], ["answer", own.id]]);
  assert.ok(!JSON.stringify(saved).includes("from a browser"));
  assert.ok(!JSON.stringify(saved).includes("reply"));
  const latest = checkPonySummary(reinsRow(f.api).summary({}));
  assert.ok(JSON.stringify(latest).includes(own.id));
  assert.ok(!JSON.stringify(latest).includes("origin reply"));
  assert.equal(f.requests.length, 2);
  for (const client of [peer, reopened]) for (const publication of client.frames.filter(f => f.Publish)) {
    for (const hidden of [own.question, other.context, own.toolCallId, "closed reply", "origin reply"]) {
      assert.equal(JSON.stringify(publication).includes(hidden), false);
    }
  }
});

test("Pi SDK: a connected session's recent messages follow pi's own journal: the turn with its tool call and output, the branch after a navigation, never the system prompt", { timeout: 20_000 }, async t => {
  const f = await host(t, { prompts: true }, "tool");
  const { session } = f.runtime;
  await session.bindExtensions(f.bindings);
  const peer = await f.peer(0);
  const sent = () => peer.frames.filter(frame => frame.Transcript).map(frame => frame.Transcript);
  // What a receiver holds after applying the frames in order.
  const held = () => sent().reduce((tail, frame) => frame.reset ? [...frame.entries] : [...tail, ...frame.entries], []).map(entry => [entry.kind, entry.label, entry.text]);
  await until(() => sent().length === 1 && sent()[0].reset, "the tail was not sent on connection");
  const run = session.prompt("watch me");
  await until(() => held().some(([kind]) => kind === "Call"), "the tool call was not sent while its tool ran");
  f.release.resolve();
  await run;
  await session.waitForIdle();
  const turn = [["User", "", "watch me"], ["Call", "gate", ""], ["Output", "gate", "released"], ["Assistant", "", "reply"]];
  await until(() => held().length === turn.length, "the turn was not sent");
  assert.deepEqual(held(), turn);
  assert.ok(sent().slice(1).every(frame => !frame.reset), "a growing branch was sent again instead of extended");

  const entries = session.sessionManager.getEntries();
  const system = entries.find(entry => entry.type === "message" && entry.message.role === "system");
  const prompt = Object.values(system.message.sections).find(section => typeof section === "string" && section.length > 40);
  assert.ok(JSON.stringify(f.requests[0]).includes(prompt.slice(0, 40)), "the fixture did not find the system prompt pi sent to the model");
  assert.ok(!JSON.stringify(peer.frames).includes(prompt.slice(0, 40)));

  const output = entries.find(entry => entry.type === "message" && entry.message.role === "toolResult");
  assert.equal((await session.navigateTree(output.id, { summarize: false })).cancelled, false);
  await until(() => sent().at(-1).reset && sent().length > 2, "the other branch was not sent");
  assert.deepEqual(held(), turn.slice(0, 3));
});

test("Pi SDK: no RPC, print, JSON or headless link; trust loss revokes global opt-in, explicit session setting stands alone", { timeout: 15_000 }, async t => {
  const f = await host(t, { inbox: true, prompts: true }, "normal");
  const { session } = f.runtime;
  for (const mode of ["tui", "rpc", "print", "json"]) {
    await session.bindExtensions({ mode, onError: f.bindings.onError });
    if (mode === "rpc") await session.bindExtensions({ ...f.bindings, mode });
  }
  await session.bindExtensions(f.bindings);
  const peer = await f.peer(0);
  assert.equal(f.clients.length, 1);
  f.settingsManager.setProjectTrusted(false);
  peer.send({ Prompt: { text: "not under global grant" } });
  await peer.closed;
  assert.equal(f.requests.length, 0);
  session.sessionManager.appendCustomEntry(SESSION_SETTING, { version: 1, sessionId: session.sessionId, prompts: true });
  const resumed = await f.peer(1);
  assert.equal(resumed.presence().inbox, false);
  f.save({ inbox: true, prompts: false });
  assert.deepEqual(await resumed.call({ Prompt: { text: "explicit session grant" } }), { Submitted: { busy: false } });
  await until(() => f.requests.length > 0, "session opt-in not honored");
  await session.waitForIdle();
  assert.deepEqual(f.requests.map(users), [["explicit session grant"]]);
});

test("Pi SDK: the border indicator is there while access is on, fails when the connection drops until it is back, and goes with the access", { timeout: 15_000 }, async t => {
  const f = await host(t, { inbox: false, prompts: true }, "normal");
  await f.runtime.session.bindExtensions(f.bindings);
  const first = await f.peer(0);
  const published = f.widgets.filter(call => call.key === BADGE_KEY);
  assert.deepEqual(published.map(call => call.factory !== undefined), [true]);
  const component = published[0].factory({ requestRender() {} }, PLAIN_THEME);
  const drawn = () => component.render(80)[0];
  assert.equal(drawn(), " 🪢 ");
  first.terminate();
  await until(() => drawn() === " 🪢! ", "a dropped connection did not show");
  await f.peer(1);
  await until(() => drawn() === " 🪢 ", "the new connection did not show");
  f.save({ inbox: false, prompts: false });
  await until(() => f.widgets.filter(call => call.key === BADGE_KEY).at(-1).factory === undefined, "the indicator stayed after access was switched off");
});

test("Pi SDK: a journal replaced under the session without a new start takes the indicator off the border", { timeout: 15_000 }, async t => {
  const f = await host(t, { inbox: false, prompts: true }, "normal");
  await f.runtime.session.bindExtensions(f.bindings);
  await f.peer(0);
  const shown = () => f.widgets.filter(call => call.key === BADGE_KEY).map(call => call.factory !== undefined);
  assert.deepEqual(shown(), [true]);
  // The same context and manager, another session in them, and no session_start: the binding is nobody's now.
  f.runtime.session.sessionManager.newSession();
  await until(() => shown().length === 2, "the indicator of the replaced session stayed");
  assert.deepEqual(shown(), [true, false]);
  await wait(2_500);
  assert.deepEqual(shown(), [true, false], "its clock has stopped: nothing is removed twice or published again");
});

test("Pi SDK: overview actions open real kit panes, title survives narrowing, staged settings die at shutdown", { timeout: 15_000 }, async t => {
  const f = await host(t, { inbox: true, prompts: true }, "normal");
  const { session } = f.runtime;
  const panes = [];
  f.bindings.uiContext.custom = async factory => {
    const closed = Promise.withResolvers();
    const tui = { terminal: { rows: 24, columns: 120 }, requestRender() {} };
    const view = await factory(tui, PLAIN_THEME, { matches: () => false }, () => closed.resolve());
    panes.push({ view, tui });
    await closed.promise;
    view.dispose?.();
  };
  await session.bindExtensions(f.bindings);
  const peer = await f.peer(0);
  const row = reinsRow(f.api);
  const overview = checkPonySummary(row.summary({}));
  assert.equal(overview.state.state, "ok");
  assert.ok(overview.facts.flat().length <= 4);
  const commands = new Set(f.api.getCommands().map(cmd => cmd.name));
  for (const action of row.actions) assert.ok(commands.has(action.command.split(" ")[0]));
  const main = row.actions.find(action => action.key === PONY_ENTER);
  const run = session.prompt(`/${main.command}`);
  const { view, tui } = await until(() => panes[0], "status pane not opened");
  for (const width of [120, 36, 58, 120]) {
    tui.terminal.columns = width;
    view.invalidate();
    const lines = view.render(width);
    assert.ok(lines[0].includes(row.title), `lost pane identity at ${width} columns: ${lines[0]}`);
    assert.ok(lines.every(line => visibleWidth(line) <= width));
    assert.ok(!lines.join("\n").includes("operator-token"));
  }
  view.handleInput(row.actions.find(action => action !== main).key);
  const settings = await until(() => panes[1], "settings pane not opened");
  settings.view.handleInput(" ");
  assert.ok(peer.presence().inbox);
  await f.runtime.newSession();
  await run;
  settings.view.handleInput("\x13");
  const restarted = await f.peer(1);
  assert.ok(restarted.presence().inbox);
  assert.equal(f.requests.length, 0);
});

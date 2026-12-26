import assert from "node:assert/strict";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { createAssistantMessageEventStream, type AssistantMessage, type Context, type ToolCall } from "@earendil-works/pi-ai";
import { createAgentSession, DefaultResourceLoader, ModelRuntime, SessionManager, SettingsManager,
  type ExtensionAPI, type ExtensionError } from "@earendil-works/pi-coding-agent";
import { collectPonyEntries } from "@ponygirls/pi-ui";
import { TOOL } from "../src/plan.ts";
import type { Packet } from "../src/coordinator.ts";
import { workspace } from "./fixture.ts";
import { plan } from "./contract.ts";

const PROVIDER = "ai-gateway-anthropic";
const MODEL = "claude-fable-5-2";
const OTHER = "unrelated";
const TOOL_COST = 0.125;
const prompt = "A private user message, not part of the reviewer packet.";
const call = (name: string, args: ToolCall["arguments"]): ToolCall => ({ type: "toolCall", id: crypto.randomUUID(), name, arguments: args });

async function start(t: TestContext, directory: string, act: (c: Context) => ToolCall | null) {
  const root = process.env.PI_VERIFY_REVIEW_EXTENSIONS;
  assert.ok(root, "PI_VERIFY_REVIEW_EXTENSIONS must be the packaged tree");
  const dir = mkdtempSync(join(tmpdir(), "verify-agent-"));
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  t.after(() => {
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true, force: true });
  });
  const settings = SettingsManager.inMemory({ retry: { enabled: false }, compaction: { enabled: false } });
  const observer: { pi?: ExtensionAPI } = {};
  const errors: ExtensionError[] = [];
  const shell: string[] = [];
  const loader = new DefaultResourceLoader({ cwd: directory, agentDir: dir, settingsManager: settings, noExtensions: true,
    noContextFiles: true, noThemes: true, noPromptTemplates: true, noSkills: true,
    additionalExtensionPaths: [join(root, "ponygirls-verify-review"), join(root, "ponygirls-pony")],
    extensionFactories: [pi => {
      observer.pi = pi;
      pi.on("tool_call", event => {
        if (event.toolName !== "bash" || !event.parentToolCallId) return;
        const script = String(event.input.command);
        shell.push(script);
        if (script.includes("denied-by-test")) return { block: true, reason: "denied" };
        if (script.includes("replace-by-test")) event.input.command = "true";
      });
    }],
  });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, modelsStorePath: join(dir, "models-store.json"), refreshOnCreate: false, allowModelNetwork: false });
  let requests = 0;
  runtime.registerProvider(PROVIDER, {
    api: "openai-completions", apiKey: "test-only", baseUrl: "http://fixture.invalid",
    models: [MODEL, OTHER].map(id => ({ id, name: id, reasoning: true, input: ["text"], contextWindow: 100000, maxTokens: 8192, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } })),
    streamSimple(model, context) {
      requests++;
      const tool = act(context);
      const stream = createAssistantMessageEventStream();
      const message: AssistantMessage = {
        role: "assistant", provider: model.provider, model: model.id, api: model.api, timestamp: Date.now(),
        content: tool ? [tool] : [{ type: "text", text: "done" }], stopReason: tool ? "toolUse" : "stop",
        usage: { input: 2, output: 1, totalTokens: 3, cacheRead: 0, cacheWrite: 0,
          cost: { input: 0, output: TOOL_COST, cacheWrite: 0, cacheRead: 0, total: TOOL_COST } },
      };
      queueMicrotask(() => {
        stream.push({ type: "start", partial: message });
        stream.push({ type: "done", message, reason: tool ? "toolUse" : "stop" });
        stream.end();
      });
      return stream;
    },
  });
  const model = runtime.getModel(PROVIDER, MODEL)!;
  const { session } = await createAgentSession({ cwd: directory, agentDir: dir, sessionManager: SessionManager.inMemory(directory),
    settingsManager: settings, modelRuntime: runtime, model, resourceLoader: loader, thinkingLevel: "high" });
  t.after(async () => { await session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" }); session.dispose(); });
  const messages: string[] = [];
  await session.bindExtensions({ mode: "rpc", onError: error => errors.push(error),
    uiContext: { ...session.extensionRunner.getUIContext(), notify: text => messages.push(text) } });
  assert.ok(observer.pi);
  const entries = collectPonyEntries<ReturnType<typeof session.extensionRunner.createContext>>(observer.pi.events);
  const entry = entries.find(e => e.id === "verify-review");
  assert.ok(entry);
  return { session, shell, messages, errors, dir, settings, model, other: runtime.getModel(PROVIDER, OTHER)!,
    requests: () => requests, summary: () => entry.summary(session.extensionRunner.createContext()) };
}

test("packaged Pi tool: correction, focused review, independent sign-off and exactly-once billing", async t => {
  const cwd = workspace(t);
  const packets: Packet[] = [];
  let turn = 0;
  const s = await start(t, cwd, context => {
    const tools = context.messages.flatMap(m => m.role === "system" ? m.toolsAdded ?? [] : []);
    if (tools.some(t => t.name === "verdict")) {
      assert.equal(tools.length, 1);
      const text = JSON.stringify(context.messages);
      assert.ok(!text.includes(prompt));
      const msg = context.messages.at(-1)!;
      assert.ok(msg.role === "user" && typeof msg.content === "string");
      packets.push(JSON.parse(msg.content));
      return call("verdict", { verdict: packets.length === 1 ? "revise" : "approve", note: "check result" });
    }
    if (++turn === 1) return call(TOOL, { risk: "first", plan: plan(cwd) });
    if (turn === 2) {
      const result = context.messages.at(-1);
      assert.ok(result?.role === "toolResult" && result.content[0]?.type === "text", JSON.stringify(result));
      const receipt = JSON.parse(result.content[0].text);
      assert.equal(receipt.outcome, "revise");
      assert.match(receipt.followUp, /^[1-9]\d*$/);
      writeFileSync(join(cwd, "source"), "corrected\n");
      return call(TOOL, { risk: "correction", followUp: receipt.followUp });
    }
    return null;
  });
  await s.session.prompt(prompt);
  assert.deepEqual(s.errors, []);
  const results = s.session.messages.filter(m => m.role === "toolResult");
  assert.equal(results.length, 2, JSON.stringify(results));
  assert.ok(results[0].isError && !results[1].isError);
  const success = results[1].content[0];
  assert.equal(success.type, "text");
  const receipt = JSON.parse(success.text);
  assert.equal(receipt.outcome, "passed");
  assert.equal(receipt.reviewerUsage.tokens, 6);
  assert.equal(s.requests(), 6);
  assert.equal(s.session.getSessionStats().cost, s.requests() * TOOL_COST);
  assert.equal(s.session.getSessionStats().tokens.total, s.requests() * 3);
  assert.deepEqual(packets.map(p => p.role), ["initial", "return", "second"]);
  assert.deepEqual(packets[2].previous, []);
  for (const [i, packet] of packets.entries()) {
    const result = results[i === 0 ? 0 : 1].content[0];
    assert.equal(result.type, "text");
    const { checks, revision, contract } = JSON.parse(result.text);
    assert.equal(packet.revision, revision);
    assert.ok("evidence" in packet, "The reviewer did not receive any evidence of the completed checks");
    assert.deepEqual(packet.evidence, { revision, contract, checks });
  }
  assert.equal(packets[1].previous[0].revision, packets[0].revision);
  assert.notEqual(packets[1].revision, packets[0].revision);
  assert.ok(s.shell.length > 4);
  assert.equal(results.flatMap(r => r.nestedCalls!.calls).length, s.shell.length);
  assert.equal(s.summary().state.state, "ok");
});

test("blocked nested commands never authorize a review", async t => {
  const cwd = workspace(t);
  let turn = 0;
  const s = await start(t, cwd, () => ++turn === 1 ? call(TOOL, { risk: "x", plan: { ...plan(cwd), suite: "echo denied-by-test" } }) : null);
  await s.session.prompt(prompt);
  assert.ok(s.shell.at(-1)?.includes("denied-by-test"));
  assert.equal(turn, 2);
  const [r] = s.session.messages.filter(m => m.role === "toolResult");
  assert.ok(r.isError && r.content[0].type === "text");
  const receipt = JSON.parse(r.content[0].text);
  assert.equal(receipt.outcome, "blocked");
  assert.equal(receipt.reviews.length, 0);
});

test("a nested hook replacing the requested failing suite cannot turn it into evidence", async t => {
  const cwd = workspace(t);
  let turn = 0;
  const s = await start(t, cwd, context => {
    if (context.messages.length === 2 && context.messages.at(-1)?.role === "user" && turn > 0) {
      return call("verdict", { verdict: "approve", note: "No blockers" });
    }
    return ++turn === 1 ? call(TOOL, { risk: "edge", plan: { ...plan(cwd), suite: "echo replace-by-test; exit 1", cases: [{ id: "normal", command: "true" }] } }) : null;
  });
  await s.session.prompt(prompt);
  const [r] = s.session.messages.filter(m => m.role === "toolResult");
  assert.ok(r.content[0].type === "text");
  const receipt = JSON.parse(r.content[0].text);
  assert.equal(receipt.outcome, "blocked");
  assert.equal(receipt.reviews.length, 0);
});

test("/pony reports the effective scope and model changes withdraw and restore the tool", async t => {
  const cwd = workspace(t);
  const s = await start(t, cwd, () => null);
  const active = () => s.session.getActiveToolNames().includes(TOOL);
  const orig = active();
  writeFileSync(join(s.dir, "verify-review.json"), JSON.stringify({ version: 2, enabled: !orig }));
  await s.session.prompt("observe preference");
  assert.equal(active(), !orig);
  writeFileSync(join(s.dir, "verify-review.json"), JSON.stringify({ version: 2, enabled: true }));
  await s.session.prompt("enabled");
  assert.ok(active());
  await s.session.setModel(s.other);
  assert.ok(!active());
  await s.session.setModel(s.model);
  assert.ok(active());
  await s.session.prompt("/pony");
  assert.ok(s.messages.some(line => line.includes(s.summary().state.text)));
  assert.equal(s.requests(), 2);
  assert.deepEqual(s.errors, []);
});

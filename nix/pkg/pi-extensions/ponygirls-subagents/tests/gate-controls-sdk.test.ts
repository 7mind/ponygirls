/**
 * manage_gate through a real pi session: it is registered and not declared, the request that follows a reviewed
 * spawn declares it, and so does the same session opened again. The governing model is scripted; the child and
 * its reviewer are real workers that a local server answers.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { once } from "node:events";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createAssistantMessageEventStream, getCurrentTools } from "@earendil-works/pi-ai";
import {
  createAgentSession, DefaultResourceLoader, initTheme, ModelRuntime, SessionManager, SettingsManager,
  type AgentSession,
} from "@earendil-works/pi-coding-agent";
import subagents from "../index.ts";

const GATE_CONTROL = "manage_gate";

test("a real session declares manage_gate from the request after its first reviewed spawn, and when it is opened again", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) {
    t.skip("PI_SUBAGENTS_SDK_ROOT is required for the real worker");
    return;
  }
  const dir = mkdtempSync(join(tmpdir(), "subagents-gate-controls-sdk-"));
  const originalAgentDir = process.env["PI_CODING_AGENT_DIR"];
  process.env["PI_CODING_AGENT_DIR"] = dir;
  initTheme("dark", false);
  const errors: unknown[] = [];
  let session: AgentSession | null = null;
  const close = async (): Promise<void> => {
    if (session === null) return;
    const open = session;
    session = null;
    try { await open.extensionRunner.emit({ type: "session_shutdown", reason: "quit" }); }
    finally { open.dispose(); }
  };
  // Every request of a child or a reviewer is answered with one line of text.
  const server = createServer(async (req, res) => {
    for await (const _chunk of req) { /* consume the request before responding */ }
    const chunks = [
      { choices: [{ index: 0, delta: { role: "assistant", content: "done" }, finish_reason: null }] },
      { choices: [{ index: 0, delta: {}, finish_reason: "stop" }] },
      { choices: [], usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 } },
    ];
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(chunks.map((chunk) => `data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", model: "scripted", ...chunk })}\n\n`).join("") + "data: [DONE]\n\n");
  });
  t.after(async () => {
    try { await close(); }
    finally {
      server.closeAllConnections();
      server.close();
      if (originalAgentDir === undefined) delete process.env["PI_CODING_AGENT_DIR"];
      else process.env["PI_CODING_AGENT_DIR"] = originalAgentDir;
      rmSync(dir, { recursive: true, force: true });
    }
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const address = server.address();
  assert.ok(address !== null && typeof address !== "string");
  const provider = {
    api: "openai-completions" as const, baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "fixture-only",
    models: [{ id: "scripted", name: "Scripted", reasoning: false, input: ["text" as const], contextWindow: 100_000, maxTokens: 1000, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
  };
  const worker = { provider: "gate-fixture", id: "scripted" };
  writeFileSync(join(dir, "models.json"), JSON.stringify({ providers: { [worker.provider]: provider } }));
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ allowedModels: [worker] }));
  const spawn = { task_name: "reviewed-child", message: "finish", profile: "reader", isolation: "none", model: worker, review: { provider: worker.provider, model: worker.id, thinkingLevel: "off", prompt: "Say whether the child finished." } };
  // The tools each request of the governing model declares, in the order of the requests.
  const declared: string[][] = [];
  const results: string[] = [];
  const open = async (sessionManager: SessionManager): Promise<AgentSession> => {
    const modelRuntime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: join(dir, "models.json"), refreshOnCreate: false });
    modelRuntime.registerProvider("gate-governor", {
      ...provider,
      streamSimple(model, context) {
        declared.push(getCurrentTools(context.messages).map((tool) => tool.name));
        const first = declared.length === 1;
        const stream = createAssistantMessageEventStream();
        stream.push({ type: "done", reason: first ? "toolUse" : "stop", message: {
          role: "assistant", api: model.api, provider: model.provider, model: model.id,
          content: first ? [{ type: "toolCall" as const, id: "spawn-reviewed", name: "spawn_agent", arguments: spawn }] : [{ type: "text" as const, text: "governor finished" }],
          usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
          stopReason: first ? "toolUse" : "stop", timestamp: Date.now(),
        } });
        return stream;
      },
    });
    const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
    const resourceLoader = new DefaultResourceLoader({
      cwd: dir, agentDir: dir, settingsManager, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
      extensionFactories: [subagents, (pi) => { pi.on("tool_result", (event) => { if (event.toolName === "spawn_agent") results.push(JSON.stringify(event.content)); }); }],
    });
    await resourceLoader.reload();
    assert.deepEqual(resourceLoader.getExtensions().errors, []);
    const model = modelRuntime.getModel("gate-governor", "scripted");
    assert.ok(model);
    const created = await createAgentSession({ cwd: dir, agentDir: dir, modelRuntime, model, settingsManager, resourceLoader, thinkingLevel: "off", sessionManager });
    await created.session.bindExtensions({ mode: "rpc", onError: (error) => errors.push(error) });
    return created.session;
  };

  session = await open(SessionManager.create(dir, join(dir, "sessions")));
  assert.ok(session.getAllTools().some((tool) => tool.name === GATE_CONTROL), "registered");
  assert.ok(session.getActiveToolNames().includes("spawn_agent"));
  assert.equal(session.getActiveToolNames().includes(GATE_CONTROL), false, "not declared in a session without a gated run");
  await session.prompt("start a reviewed child");
  await session.waitForIdle();
  assert.equal(results.length, 1);
  assert.match(results[0]!, /taskRunId/, "the spawn was accepted");
  assert.ok(declared.length >= 2, "the spawn's result went back to the governing model");
  assert.ok(declared[0]!.includes("spawn_agent"));
  assert.equal(declared[0]!.includes(GATE_CONTROL), false, "the request that starts the reviewed run does not declare it");
  assert.equal(declared[1]!.includes(GATE_CONTROL), true, "the request that follows the reviewed spawn declares it");
  assert.deepEqual(declared[1]!.filter((name) => name !== GATE_CONTROL), declared[0], "and declares nothing else anew");
  const file = session.sessionManager.getSessionFile();
  assert.ok(file);
  await close();

  session = await open(SessionManager.open(file, join(dir, "sessions")));
  assert.equal(session.getActiveToolNames().includes(GATE_CONTROL), true, "declared when the session is opened again");
  assert.deepEqual(errors, []);
});

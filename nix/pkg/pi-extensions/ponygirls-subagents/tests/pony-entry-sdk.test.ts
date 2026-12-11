/**
 * The /pony overview's entry through a real pi session: an overview extension loaded beside this one collects the
 * entry, its action is a command of the session, and its summary follows a child from running to settled. The
 * governing model is scripted; the child is a real worker whose one request a local server answers when released.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { once } from "node:events";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createAssistantMessageEventStream } from "@earendil-works/pi-ai";
import {
  createAgentSession, DefaultResourceLoader, initTheme, ModelRuntime, SessionManager, SettingsManager,
  type AgentSession, type ExtensionAPI, type ExtensionContext,
} from "@earendil-works/pi-coding-agent";
import { collectPonyEntries, type PonyAction, type PonySummary } from "@ponygirls/pi-ui";
import subagents from "../index.ts";

const STEP_TIMEOUT_MS = 5_000;

async function within<T>(promise: Promise<T>, message: string): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      promise,
      new Promise<never>((_, reject) => { timer = setTimeout(() => reject(new Error(message)), STEP_TIMEOUT_MS); }),
    ]);
  } finally {
    if (timer !== undefined) clearTimeout(timer);
  }
}

/** What the overview extension of this test read from one entry. */
interface Collected {
  id: string;
  /** Actions whose command the session does not have. */
  unregistered: PonyAction[];
  summary: PonySummary;
}

test("real Pi: an overview extension loaded beside it collects the entry; its action is a command of the session; the summary follows a child from running to settled", { timeout: 20_000 }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-pony-entry-"));
  const originalAgentDir = process.env["PI_CODING_AGENT_DIR"];
  process.env["PI_CODING_AGENT_DIR"] = dir;
  initTheme("dark", false);
  const childEntered = Promise.withResolvers<void>();
  const releaseChild = Promise.withResolvers<void>();
  const governorResumed = Promise.withResolvers<void>();
  const errors: unknown[] = [];
  let session: AgentSession | null = null;
  const server = createServer(async (req, res) => {
    for await (const _chunk of req) { /* consume the request before responding */ }
    childEntered.resolve();
    await releaseChild.promise;
    const chunks = [
      { choices: [{ index: 0, delta: { role: "assistant", content: "child finished" }, finish_reason: null }] },
      { choices: [{ index: 0, delta: {}, finish_reason: "stop" }] },
      { choices: [], usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 } },
    ];
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(chunks.map((chunk) => `data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", model: "scripted", ...chunk })}\n\n`).join("") + "data: [DONE]\n\n");
  });
  t.after(async () => {
    releaseChild.resolve();
    try {
      if (session !== null) {
        try { await session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" }); }
        finally { session.dispose(); }
      }
    } finally {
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
  const worker = { provider: "pony-fixture", id: "scripted" };
  writeFileSync(join(dir, "models.json"), JSON.stringify({ providers: { [worker.provider]: provider } }));
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ allowedModels: [worker] }));
  const modelRuntime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: join(dir, "models.json"), refreshOnCreate: false });
  let requests = 0;
  modelRuntime.registerProvider("pony-governor", {
    ...provider,
    streamSimple(model) {
      requests++;
      // The third request is the turn the child's completion starts.
      if (requests === 3) governorResumed.resolve();
      const content = requests === 1
        ? [{ type: "toolCall" as const, id: "spawn-child", name: "spawn_agent", arguments: { task_name: "held-child", message: "finish when released", profile: "reader", isolation: "none", model: worker } }]
        : [{ type: "text" as const, text: "governor finished" }];
      const reason = requests === 1 ? "toolUse" : "stop";
      const stream = createAssistantMessageEventStream();
      stream.push({ type: "done", reason, message: {
        role: "assistant", content, api: model.api, provider: model.provider, model: model.id,
        usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
        stopReason: reason, timestamp: Date.now(),
      } });
      return stream;
    },
  });
  const seen: Collected[] = [];
  const overview = (pi: ExtensionAPI): void => {
    pi.registerCommand("overview", { description: "Collect the entries", handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
      for (const entry of collectPonyEntries<ExtensionContext>(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter((action) => !commands.has(action.command.split(" ")[0]!)), summary: entry.summary(ctx) });
      }
    } });
  };
  const collect = async (): Promise<PonySummary> => {
    assert.ok(session !== null);
    seen.length = 0;
    await session.prompt("/overview");
    assert.deepEqual(errors, []);
    assert.deepEqual(seen.map(({ id, unregistered }) => ({ id, unregistered })), [{ id: "agents", unregistered: [] }]);
    return seen[0]!.summary;
  };
  const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const resourceLoader = new DefaultResourceLoader({
    cwd: dir, agentDir: dir, settingsManager, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    extensionFactories: [subagents, overview],
  });
  await resourceLoader.reload();
  assert.deepEqual(resourceLoader.getExtensions().errors, []);
  const model = modelRuntime.getModel("pony-governor", "scripted");
  assert.ok(model);
  ({ session } = await createAgentSession({
    cwd: dir, agentDir: dir, modelRuntime, model, settingsManager, resourceLoader, thinkingLevel: "off", tools: ["spawn_agent"],
    sessionManager: SessionManager.inMemory(dir),
  }));
  await session.bindExtensions({ mode: "rpc", onError: (error) => errors.push(error) });

  const used = (summary: PonySummary) => summary.facts.flat().find(fact => fact.label === "Capacity")?.value.map(segment => Number(segment.text.match(/^(\d+)\//)?.[1]));
  const empty = await collect();
  assert.equal(empty.state.state, "settled");
  assert.deepEqual(used(empty), [0, 0, 0]);

  await session.prompt("start the child");
  await within(childEntered.promise, "the child did not start its provider request");
  const running = await collect();
  assert.equal(running.state.state, "running");
  assert.deepEqual(used(running), [1, 1, 1]);

  releaseChild.resolve();
  await within(governorResumed.promise, "the child's completion did not resume the governor");
  await within(session.waitForIdle(), "the resumed governor did not become idle");
  const settled = await collect();
  assert.equal(settled.state.state, "settled");
  assert.deepEqual(used(settled), [0, 1, 1], "a completed run releases its runnable slot, not the resident worker or identity");
  assert.equal(requests, 3, "reading the summaries started no turn of the governing model");
});

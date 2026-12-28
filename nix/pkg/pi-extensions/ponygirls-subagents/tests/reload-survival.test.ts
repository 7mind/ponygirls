/**
 * Effectual/Good-Communication regression: a real worker, local provider, and
 * real Pi extension reload. No public network or real credentials.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { once } from "node:events";
import { createServer } from "node:http";
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createAssistantMessageEventStream, type TextContent, type ToolCall, type TranscriptContext } from "@earendil-works/pi-ai";
import {
  createAgentSession, DefaultResourceLoader, initTheme, ModelRuntime, SessionManager, SettingsManager,
  type AgentSession, type ExtensionAPI,
} from "@earendil-works/pi-coding-agent";
import subagents from "../index.ts";
import { registerChildContext, requestChildContextEvidence } from "../../child-context/contract.ts";
import type { Supervisor } from "../src/supervisor.ts";
import { readProcessIdentity, verifyOwnership } from "../src/process-identity.ts";
import { until } from "./fake-worker.ts";

const CHILD_PROVIDER = "reload-child";
const CHILD_MODEL = "scripted";
const OLD_KEY = "fixture-old-account";
const NEW_KEY = "fixture-new-account";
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

function assistant(model: { api: string; provider: string; id: string }, content: Array<TextContent | ToolCall>, stopReason: "toolUse" | "stop") {
  const stream = createAssistantMessageEventStream();
  stream.push({ type: "done", reason: stopReason, message: {
    role: "assistant", content, api: model.api, provider: model.provider, model: model.id,
    usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } },
    stopReason, timestamp: Date.now(),
  } });
  return stream;
}

function sse(response: import("node:http").ServerResponse, callTool: boolean, background?: boolean): void {
  const tool = background ? { name: "bg_task", arguments: JSON.stringify({ action: "spawn", label: "probe", command: "echo $$ > task.pid; exec sleep 60" }) }
    : { name: "read", arguments: JSON.stringify({ path: "probe.txt" }) };
  response.writeHead(200, { "Content-Type": "text/event-stream" });
  const delta = callTool
    ? { role: "assistant", tool_calls: [{ index: 0, id: "read-probe", type: "function", function: tool }] }
    : { role: "assistant", content: "continued after reload" };
  response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason: null }] })}\n\n`);
  response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta: {}, finish_reason: callTool ? "tool_calls" : "stop" }] })}\n\n`);
  response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [], usage: { prompt_tokens: 4, completion_tokens: 2, total_tokens: 6 } })}\n\n`);
  response.end("data: [DONE]\n\n");
}

// Regression: /reload used to shut the supervisor down, killing active workers.
for (const [probe, title] of [
  ["read", "a subagent session survives reload and continues with a rotated provider account"],
  ["denied", "a real reader is not offered bg_task and an unoffered attempt does not execute"],
  ["writer", "a real writer task survives compatible reload and stops on policy-changing reload"],
] as const) test(title, { timeout: 30_000 }, async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) {
    t.skip("PI_SUBAGENTS_SDK_ROOT is required for the real worker");
    return;
  }
  const dir = mkdtempSync(join(tmpdir(), "subagents-reload-survival-"));
  const originalAgentDir = process.env["PI_CODING_AGENT_DIR"];
  process.env["PI_CODING_AGENT_DIR"] = dir;
  initTheme("dark", false);
  writeFileSync(join(dir, "probe.txt"), "probe survives reload\n");
  const offered: boolean[] = [];
  const releaseTask = Promise.withResolvers<void>();
  const firstRequestEntered = Promise.withResolvers<void>();
  const releaseFirstRequest = Promise.withResolvers<void>();
  const secondRequestEntered = Promise.withResolvers<void>();
  const childFinished = Promise.withResolvers<void>();
  const governorResumed = Promise.withResolvers<void>();
  const childRequests: Array<{ authorization: string | undefined; hasToolResult: boolean }> = [];
  const errors: unknown[] = [];
  let session: AgentSession | null = null;
  const server = createServer(async (request, response) => {
    const chunks: Buffer[] = [];
    for await (const chunk of request) chunks.push(Buffer.from(chunk));
    const body = JSON.parse(Buffer.concat(chunks).toString("utf8")) as { messages: Array<{ role: string }>; tools: Array<{ function: { name: string } }> };
    offered.push(body.tools.some(tool => tool.function.name === "bg_task"));
    childRequests.push({
      authorization: request.headers.authorization,
      hasToolResult: body.messages.some((message) => message.role === "tool"),
    });
    const callTool = !body.messages.some((message) => message.role === "tool");
    if (callTool) {
      firstRequestEntered.resolve();
      await releaseFirstRequest.promise;
    } else {
      secondRequestEntered.resolve();
      if (probe === "writer") await releaseTask.promise;
    }
    sse(response, callTool, probe !== "read");
  });
  t.after(async () => {
    releaseFirstRequest.resolve();
    releaseTask.resolve();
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
  const childProvider = {
    api: "openai-completions" as const,
    baseUrl: `http://127.0.0.1:${address.port}/v1`,
    models: [{ id: CHILD_MODEL, name: "Reload child", reasoning: false, input: ["text" as const], contextWindow: 100_000, maxTokens: 1000, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
  };
  writeFileSync(join(dir, "auth.json"), "{}");
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ allowedModels: [{ provider: CHILD_PROVIDER, id: CHILD_MODEL }] }));

  const modelRuntime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  modelRuntime.registerProvider(CHILD_PROVIDER, { ...childProvider, apiKey: OLD_KEY });
  let governorRequests = 0;
  let afterList: TranscriptContext["messages"] | undefined;
  modelRuntime.registerProvider("reload-governor", {
    api: "openai-completions", baseUrl: "http://governor.invalid/v1", apiKey: "fixture-governor",
    models: [{ id: "scripted", name: "Governor", reasoning: false, input: ["text" as const], contextWindow: 100_000, maxTokens: 1000, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
    streamSimple(model, ctx) {
      governorRequests++;
      if (governorRequests === 1) return assistant(model, [{
        type: "toolCall", id: "spawn-child", name: "spawn_agent", arguments: {
          task_name: "reload-child", message: "Read probe.txt, then report completion.", profile: probe === "writer" ? "writer" : "reader", isolation: "none",
          model: { provider: CHILD_PROVIDER, id: CHILD_MODEL },
        },
      }], "toolUse");
      if (governorRequests === 3) {
        governorResumed.resolve();
        return assistant(model, [{ type: "toolCall", id: "list-after-reload", name: "list_agents", arguments: {} }], "toolUse");
      }
      if (governorRequests === 4) afterList = ctx.messages;
      return assistant(model, [{ type: "text", text: "governor idle" }], "stop");
    },
  });
  const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const resourceLoader = new DefaultResourceLoader({
    cwd: dir, agentDir: dir, settingsManager,
    noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    extensionFactories: [subagents],
  });
  await resourceLoader.reload();
  assert.deepEqual(resourceLoader.getExtensions().errors, []);
  const model = modelRuntime.getModel("reload-governor", "scripted");
  assert.ok(model);
  ({ session } = await createAgentSession({
    cwd: dir, agentDir: dir, modelRuntime, model, settingsManager, resourceLoader, thinkingLevel: "off", tools: ["spawn_agent", "list_agents"],
    sessionManager: SessionManager.create(dir, join(dir, "sessions")),
  }));
  await session.bindExtensions({ mode: "rpc", onError: (error) => errors.push(error) });
  session.subscribe((event) => {
    if (event.type === "message_start" && event.message.role === "custom" && event.message.customType === "pi-subagents-notice") {
      if (JSON.stringify(event.message.content).includes("ended succeeded")) childFinished.resolve();
    }
  });

  await session.prompt("start the child");
  await within(firstRequestEntered.promise, "the child did not start its first provider request");
  assert.equal(governorRequests, 2);
  assert.deepEqual(childRequests, [{ authorization: `Bearer ${OLD_KEY}`, hasToolResult: false }]);

  assert.equal(offered[0], probe === "writer");
  const pidPath = join(dir, "task.pid");
  if (probe === "writer") {
    releaseFirstRequest.resolve();
    await within(secondRequestEntered.promise, "no response to background spawn");
    await until(() => existsSync(pidPath) && Number(readFileSync(pidPath, "utf8")) > 1);
    const pid = Number(readFileSync(pidPath, "utf8"));
    const identity = readProcessIdentity(pid);
    assert.ok(identity);
    await session.reload();
    assert.equal(verifyOwnership(pid, identity), "live-match");
    writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ maxDepth: 2 }));
    await session.reload();
    assert.equal(verifyOwnership(pid, identity), "dead");
    const journal = readFileSync(join(dir, "subagents", session.sessionManager.getSessionId(), "journal.log"), "utf8");
    assert.match(journal, /"kind":"tool.outcome".*"state":"terminated"/);
    return;
  }
  await within(session.reload({ beforeSessionStart: async () => {
    await modelRuntime.setRuntimeApiKey(CHILD_PROVIDER, NEW_KEY);
    releaseFirstRequest.resolve();
    await within(secondRequestEntered.promise, "the parent-registered provider was unavailable during reload handoff");
  } }), "reload did not complete while the child provider request was active");

  await within(childFinished.promise, "the child did not finish after reload");
  await within(governorResumed.promise, "the child completion did not resume the reloaded governor");
  await within(session.waitForIdle(), "the reloaded governor did not become idle");
  assert.deepEqual(childRequests, [
    { authorization: `Bearer ${OLD_KEY}`, hasToolResult: false },
    { authorization: `Bearer ${NEW_KEY}`, hasToolResult: true },
  ]);
  assert.equal(governorRequests, 4, "the surviving child completion must resume the reloaded governor once and list workers");
  const list = afterList?.findLast(message => message.role === "toolResult" && message.toolCallId === "list-after-reload");
  assert.ok(list && list.role === "toolResult" && list.content[0]?.type === "text");
  assert.equal(list.isError, false, list.content[0].text);
  assert.equal(JSON.parse(list.content[0].text).agents[0].path, "/root/reload-child");
  const journal = readFileSync(join(dir, "subagents", session.sessionManager.getSessionId(), "journal.log"), "utf8");
  if (probe === "denied") {
    assert.ok(!existsSync(pidPath));
    assert.doesNotMatch(journal, /"kind":"tool.intent"/);
  }
  const spawned = journal.split("\n").filter(Boolean).map((line) => JSON.parse(line.slice(line.indexOf(" ", line.indexOf(" ") + 1) + 1)) as { kind: string; body: unknown }).filter((record) => record.kind === "agent.spawned");
  assert.equal(spawned.length, 1, `reload must not replace the child identity: ${JSON.stringify(spawned)}`);
  assert.match(journal, /\"kind\":\"task.terminal\".*\"outcome\":\"succeeded\"/);
  assert.deepEqual(errors, []);
});

for (const hasHooks of [false, true]) test(`a retained supervisor ${hasHooks ? "with v1 child hooks" : "without child hooks"} keeps listing, history and ordinary spawn without snapshot inspection`, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "sa-legacy-capability-"));
  const existing = process.env["PI_CODING_AGENT_DIR"];
  process.env["PI_CODING_AGENT_DIR"] = dir;
  const runtimeKey = Symbol.for("ponygirls.subagents.process-runtime.v1");
  type Retained = { supervisor: Pick<Supervisor, "refreshBackendAuthority" | "storageFailure" | "list" | "listWithCapacity" | "historyFeed" | "shutdown" | "noticesSince" | "cancelCallerWaits" | "gateController" | "spawn"> & { childContextEvidence?(): never[] }; handoffTimer: ReturnType<typeof setTimeout> | null };
  const retained = () => (globalThis as Record<symbol, { bindings: Map<string, Retained> } | undefined>)[runtimeKey]?.bindings;
  let session: AgentSession | undefined;
  let legacyBinding: Retained | undefined;
  let root: string | undefined;
  const reports: Array<{ content: string; error: boolean }> = [];
  const errors: unknown[] = [];
  const inspected: unknown[] = [], refused: string[] = [], planned: string[] = [];
  const oldInspection = t.mock.fn(() => []);
  const server = createServer((_req, res) => sse(res, false));
  t.after(async () => {
    try {
      if (session) {
        try { await session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" }); }
        finally { session.dispose(); }
      }
      if (root && retained()?.get(root) === legacyBinding && legacyBinding) {
        if (legacyBinding.handoffTimer) clearTimeout(legacyBinding.handoffTimer);
        await legacyBinding.supervisor.shutdown();
        retained()?.delete(root);
      }
    } finally {
      server.closeAllConnections(); server.close();
      if (existing === undefined) delete process.env["PI_CODING_AGENT_DIR"];
      else process.env["PI_CODING_AGENT_DIR"] = existing;
      rmSync(dir, { recursive: true, force: true });
    }
  });
  initTheme("dark", false);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const address = server.address(); assert.ok(address && typeof address !== "string");
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ maxOpenAgents: 1, maxResidentWorkers: 1, maxRunnable: 1, allowedModels: [{ provider: CHILD_PROVIDER, id: CHILD_MODEL }] }));
  const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const modelRuntime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  const models = [{ id: CHILD_MODEL, name: "Fixture", reasoning: false, input: ["text" as const], contextWindow: 100_000, maxTokens: 1000, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }];
  modelRuntime.registerProvider(CHILD_PROVIDER, { api: "openai-completions", baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "fixture", models });
  let request = 0;
  modelRuntime.registerProvider("legacy-governor", {
    api: "openai-completions", baseUrl: "http://127.0.0.1:1/v1", apiKey: "fixture",
    models,
    streamSimple(model, ctx) {
      request++;
      if (request === 1 || request === 3) return assistant(model, [{ type: "toolCall", id: `list-${request}`, name: "list_agents", arguments: {} }], "toolUse");
      if (request === 5) return assistant(model, [{ type: "toolCall", id: "fresh-spawn", name: "spawn_agent", arguments: { task_name: "child", profile: "reader", isolation: "none", message: "Read.", model: { provider: CHILD_PROVIDER, id: CHILD_MODEL } } }], "toolUse");
      const result = ctx.messages.at(-1);
      if (result?.role === "toolResult" && result.content[0]?.type === "text") reports.push({ content: result.content[0].text, error: result.isError });
      return assistant(model, [{ type: "text", text: "listed" }], "stop");
    },
  });
  const legacyCapability = (pi: ExtensionAPI) => {
    const stops: Array<() => void> = [];
    pi.on("session_shutdown", (event, ctx) => {
      for (const stop of stops) stop();
      if (event.reason !== "reload") return;
      root = join(dir, "subagents", ctx.sessionManager.getSessionId());
      legacyBinding = retained()?.get(root);
      assert.ok(legacyBinding);
      const sup = legacyBinding.supervisor;
      // A binding retained from before model-facing numbers has no presentation adapter either.
      Reflect.deleteProperty(legacyBinding, "refs");
      legacyBinding.supervisor = {
        refreshBackendAuthority: () => sup.refreshBackendAuthority(),
        ...(hasHooks ? { childContextEvidence: oldInspection } : {}),
        gateController: sup.gateController, spawn: (...args) => sup.spawn(...args),
        get storageFailure() { return sup.storageFailure; },
        list: caller => sup.list(caller), listWithCapacity: caller => sup.listWithCapacity(caller),
        historyFeed: (caller, signal) => sup.historyFeed(caller, signal), shutdown: () => sup.shutdown(),
        noticesSince: (cursor, limit) => sup.noticesSince(cursor, limit), cancelCallerWaits: caller => sup.cancelCallerWaits(caller),
      };
    });
    pi.on("session_start", (event, ctx) => {
      if (event.reason !== "reload") return;
      const rootSessionId = ctx.sessionManager.getSessionId();
      const scope = { rootSessionId, cwd: ctx.cwd };
      for (const id of ["build-label", "other-label"]) stops.push(registerChildContext(pi.events, scope, { id, plan() { planned.push(id); return undefined; } }, () => refused.push(id)));
      inspected.push(requestChildContextEvidence(pi.events, scope, "build-label"));
      pi.events.emit("ponygirls-subagents:history-v1", { rootSessionId, respond: (feed: ReturnType<Supervisor["historyFeed"]>) => inspected.push(feed.sources()) });
    });
  };
  const resourceLoader = new DefaultResourceLoader({
    cwd: dir, agentDir: dir, settingsManager, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    extensionFactories: [subagents, legacyCapability],
  });
  await resourceLoader.reload();
  const model = modelRuntime.getModel("legacy-governor", "scripted");
  assert.ok(model);
  ({ session } = await createAgentSession({ cwd: dir, agentDir: dir, modelRuntime, model, settingsManager, resourceLoader,
    thinkingLevel: "off", tools: ["list_agents", "spawn_agent"], sessionManager: SessionManager.create(dir, join(dir, "sessions")) }));
  await session.bindExtensions({ mode: "rpc", onError: error => errors.push(error) });
  await session.prompt("list before reload");
  await session.reload();
  await session.prompt("list after reload");
  assert.equal(reports.length, 2);
  assert.equal(reports[1]!.error, false, reports[1]!.content);
  assert.deepEqual(reports[1], reports[0]);
  assert.deepEqual(JSON.parse(reports[1]!.content).capacity.limits, { maxRunnable: 1, maxResidentWorkers: 1, maxOpenAgents: 1 });
  await session.prompt("spawn an ordinary child");
  assert.deepEqual(planned, hasHooks ? ["build-label"] : []);
  assert.deepEqual(refused, hasHooks ? ["other-label"] : []);
  assert.equal(oldInspection.mock.callCount(), 0);
  assert.equal(reports[2]!.error, false, reports[2]!.content);
  assert.equal(JSON.parse(reports[2]!.content).path, "/root/child");
  assert.match(JSON.parse(reports[2]!.content).agentId, /^[1-9]\d*$/);
  assert.deepEqual(inspected, [undefined, []]);
  assert.deepEqual(errors, []);
});

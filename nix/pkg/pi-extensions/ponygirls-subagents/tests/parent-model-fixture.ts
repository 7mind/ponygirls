import assert from "node:assert/strict";
import { type TestContext } from "node:test";
import { createServer } from "node:http";
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ModelRegistry, ModelRuntime } from "@earendil-works/pi-coding-agent";
import { Supervisor, type SupervisorOptions } from "../src/supervisor.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { defaultSupervisorPolicy, type SupervisorPolicy } from "../src/policy.ts";
import { DummyToolExecutor } from "../src/sandbox.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { EMPTY_INSTRUCTIONS } from "../src/instructions.ts";
import { GoverningModels, type ParentModels } from "../src/parent-models.ts";
import { until } from "./fake-worker.ts";
import { WorkerHandle } from "../src/worker-launch.ts";
import { bindChannel, type ProviderAdmissionResponse } from "../src/protocol.ts";

export const PROVIDER = "parent-only-provider";
export const MODEL = "parent-only-model";
export const FIRST_KEY = "private-parent-key-first";
export const SECOND_KEY = "private-parent-key-second";
export const HEADER_SECRET = "private-parent-header";
export const ANSWER = "PARENT_PROVIDER_OK";

interface Message { role: string; content: unknown }
interface ModelScript {
  tool(messages: Message[], turn: number): { name: string; args: Record<string, unknown> } | undefined;
  highUsageAt: number | null;
  configure(workdir: string, hostAgentDir: string, policy: SupervisorPolicy): Partial<Pick<SupervisorOptions, "governor" | "childContext" | "executors" | "workspace" | "governingRegistry" | "workerCacheRetention">>;
}

export async function parentModel(t: TestContext, mode: "text" | "tool" | "compact" | ModelScript, authMode: "api-key" | "oauth") {
  const sdkRoot = process.env["PI_SUBAGENTS_SDK_ROOT"];
  assert.ok(sdkRoot);
  const root = mkdtempSync(join(tmpdir(), "subagents-parent-model-"));
  const workdir = join(root, "empty-workspace");
  const hostAgentDir = join(root, "host-agent");
  mkdirSync(workdir); mkdirSync(hostAgentDir);
  const messages: { role: string; content: unknown }[][] = [];
  const requests: Array<{ key: string | undefined; header: string | string[] | undefined; path: string | undefined; cacheRetention: unknown }> = [];
  const server = createServer(async (request, response) => {
    const chunks: Buffer[] = [];
    for await (const chunk of request) chunks.push(Buffer.from(chunk));
    const body = JSON.parse(Buffer.concat(chunks).toString("utf8")) as { messages: Message[]; prompt_cache_retention?: unknown };
    messages.push(body.messages);
    requests.push({ key: request.headers.authorization, header: request.headers["x-parent-only"], path: request.url, cacheRetention: body.prompt_cache_retention });
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    const tool = typeof mode === "object" ? mode.tool(body.messages, requests.length)
      : mode === "tool" && !body.messages.some(message => message.role === "tool") ? { name: "read", args: { path: "probe.txt" } } : undefined;
    const highUsage = requests.length === (typeof mode === "object" ? mode.highUsageAt : mode === "compact" ? 2 : null);
    const delta = tool
      ? { role: "assistant", tool_calls: [{ index: 0, id: `probe-${requests.length}`, type: "function", function: { name: tool.name, arguments: JSON.stringify(tool.args) } }] }
      : { role: "assistant", content: ANSWER };
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason: null }] })}\n\n`);
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta: {}, finish_reason: tool ? "tool_calls" : "stop" }] })}\n\n`);
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [], usage: { prompt_tokens: highUsage ? 8100 : 12, completion_tokens: 4, total_tokens: highUsage ? 8104 : 16 } })}\n\n`);
    response.end("data: [DONE]\n\n");
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  assert.ok(address !== null && typeof address !== "string");
  const lifecycle: { supervisor: Supervisor | null } = { supervisor: null };
  t.after(async () => {
    try { if (lifecycle.supervisor !== null) await lifecycle.supervisor.shutdown(); }
    finally { server.closeAllConnections(); await new Promise<void>((resolve) => server.close(() => resolve())); rmSync(root, { recursive: true, force: true }); }
  });
  if (authMode === "oauth") writeFileSync(join(hostAgentDir, "auth.json"), JSON.stringify({ [PROVIDER]: { type: "oauth", access: FIRST_KEY, refresh: "parent-only-refresh", expires: Date.now() + 60 * 60 * 1000 } }));
  const runtime = await ModelRuntime.create({ authPath: join(hostAgentDir, "auth.json"), modelsPath: null, allowModelNetwork: false });
  const registry = new ModelRegistry(runtime);
  registry.registerProvider(PROVIDER, {
    api: "openai-completions", baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: FIRST_KEY,
    headers: { "X-Parent-Only": HEADER_SECRET },
    ...(authMode === "oauth" ? { oauth: {
      name: "Parent OAuth", login: async () => { throw new Error("unexpected login"); },
      refreshToken: async (credential: { access: string; refresh: string; expires: number }) => credential,
      getApiKey: (credential: { access: string }) => credential.access,
    } } : {}),
    models: [{ id: MODEL, name: MODEL, input: ["text"], reasoning: false, contextWindow: 8192, maxTokens: 256, cost: { input: 1, output: 2, cacheRead: 0, cacheWrite: 0 }, compat: { supportsDeveloperRole: false, maxTokensField: "max_tokens" } }],
  });
  const model = registry.find(PROVIDER, MODEL);
  assert.ok(model);
  let authCalls = 0;
  const store = new InMemoryRunStore("parent-model");
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = null;
  const governing = new GoverningModels(() => registry);
  const source: ParentModels = {
    describe: (selected) => governing.describe(selected),
    resolveAuth: async (selected) => { authCalls++; return governing.resolveAuth(selected); },
  };
  const admissions: Array<ProviderAdmissionResponse & { reason: string; workerInstanceId: string }> = [];
  const sessionsDir = join(root, "root", "sessions");
  const configured = typeof mode === "object" ? mode.configure(workdir, hostAgentDir, policy) : {};
  const reopen = (store: InMemoryRunStore) => new Supervisor({
    rootId: "parent-model", rootDir: join(root, "root"), store, policy,
    governor: () => ({ model: { provider: PROVIDER, id: MODEL, thinkingLevel: "off" }, cwd: workdir, instructions: EMPTY_INSTRUCTIONS }),
    parentModels: source,
    sdkRoot, hostAgentDir,
    workerFactory: (options) => {
      const agentDir = join(root, "root", "worker-agent-dirs", options.agentId);
      mkdirSync(agentDir, { recursive: true });
      if (mode === "compact" || (typeof mode === "object" && mode.highUsageAt !== null)) writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ compaction: { keepRecentTokens: 1, reserveTokens: 1024 } }));
      const handle = new WorkerHandle({
        workerPath: new URL("../src/worker.ts", import.meta.url).pathname,
        rootEpoch: options.rootEpoch, agentId: options.agentId, sdkRoot, deterministic: false,
        agentDir, sessionsDir, hostAgentDir,
      }, bindChannel(options.rootEpoch, options.agentId, options.instanceId));
      const set = handle.setProviderAdmissionRequestHandler.bind(handle);
      handle.setProviderAdmissionRequestHandler = (handler) => set(async (payload, envelope) => {
        const result = await handler(payload, envelope);
        admissions.push({ ...result, reason: payload.reason, workerInstanceId: envelope.workerInstanceId });
        return result;
      });
      return handle;
    },
    executors: { host: new DummyToolExecutor(), sandbox: new DummyToolExecutor() }, workspace: new DummyWorkspaceManager(),
    ...configured,
  });
  const sup = reopen(store);
  lifecycle.supervisor = sup;
  return { reopen, root, workdir, hostAgentDir, messages, sup, store, runtime, registry, model, requests, source, policy, admissions, sessionsDir, get authCalls() { return authCalls; } };
}

export async function terminal(sup: Supervisor, agentId: string, taskRunId: string, generation: number) {
  try {
    await until(() => sup.list("governor").some((agent) => agent.id === agentId && agent.generation === generation && agent.taskOutcome !== null), 10_000);
  } catch (cause) {
    throw new Error(JSON.stringify({ agents: sup.list("governor"), result: sup.read("governor", agentId, "result", 0, 100, taskRunId).result }), { cause });
  }
  const result = sup.read("governor", agentId, "result", 0, 100, taskRunId).result;
  assert.ok(result);
  return result;
}

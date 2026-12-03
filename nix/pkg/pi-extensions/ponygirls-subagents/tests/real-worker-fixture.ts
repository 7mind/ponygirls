/**
 * Real worker processes on the real SDK for the tests of what a worker is given at its launch
 * (worker-compaction-sdk.test.ts, worker-trust-sdk.test.ts): two tasks against a local endpoint
 * that reports the context size, scripted workers that only initialize, and the one teardown of both.
 */
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtempSync, mkdirSync, rmSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ModelRegistry, ModelRuntime } from "@earendil-works/pi-coding-agent";
import { Supervisor } from "../src/supervisor.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { DummyToolExecutor } from "../src/sandbox.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { EMPTY_INSTRUCTIONS } from "../src/instructions.ts";
import { GoverningModels } from "../src/parent-models.ts";
import { WorkerHandle } from "../src/worker-launch.ts";
import { bindChannel, type WorkerCompaction } from "../src/protocol.ts";
import { until } from "./fake-worker.ts";

export const PROVIDER = "fixture-provider";
export const MODEL = "fixture-model";
const WORKER_PATH = new URL("../src/worker.ts", import.meta.url).pathname;
/** Larger than Pi's built-in reserve, so that a worker given nothing does not compact at every turn. */
const WINDOW = 200_000;
/** The context size the endpoint reports for the second task's answer. */
const CONTEXT = 150_000;
/** So little is kept that two short exchanges leave something to summarize. */
export const KEEP = 1;

export function sdkRoot(): string {
  const root = process.env["PI_SUBAGENTS_SDK_ROOT"];
  assert.ok(root, "PI_SUBAGENTS_SDK_ROOT names the Pi these tests run workers on");
  return root;
}

/**
 * The one teardown of everything here that starts worker processes. A live worker writes into
 * its directory, so the order is: `stop` (what ends the workers through their owner), every
 * worker killed, every worker's exit awaited, and only then the directory removed. Every worker
 * is killed whatever `stop` did; the directory is removed only once nothing can write into it.
 * The first fault is thrown at the end.
 */
async function endWorkersThenRemove(dir: string, workers: readonly WorkerHandle[], stop: () => Promise<void>): Promise<void> {
  const faults: unknown[] = [];
  try { await stop(); } catch (fault) { faults.push(fault); }
  for (const worker of workers) {
    try { worker.kill(); } catch (fault) { faults.push(fault); }
  }
  let alive = 0;
  for (const worker of workers) {
    // A handle whose process was never made has no exit to wait for.
    if (worker.pid === null) continue;
    try { await until(() => worker.exit !== null, 30_000, `the exit of worker process ${worker.pid}`); } catch (fault) { alive++; faults.push(fault); }
  }
  if (alive === 0) rmSync(dir, { recursive: true, force: true });
  if (faults.length > 0) throw faults[0];
}

/**
 * Two tasks in one worker; the second answer reports a context of CONTEXT tokens on a window of
 * WINDOW. Returns the compaction entries of the worker's session and every request body the
 * endpoint received. `given`: what the supervisor's port returns; undefined: a supervisor without the port.
 * `ownProjectSettings`: the content of `.pi/settings.json` in the worker's working directory, which
 * the worker's own settings manager reads when the worker is told that the project is trusted (a
 * string is written as it is, an object as JSON); undefined: no such file. `projectTrusted`: what
 * the supervisor's trust port returns; undefined: a supervisor without that port. The run ends its
 * worker and removes its directory before it returns or throws.
 */
export async function twoTasks(given: WorkerCompaction | undefined, ownProjectSettings?: Record<string, unknown> | string, projectTrusted?: boolean): Promise<{ compactions: number; bodies: string[]; asked: Array<{ provider: string; id: string }> }> {
  const root = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-sdk-"));
  const workers: WorkerHandle[] = [];
  const lifecycle: { supervisor: Supervisor | null; closeServer: (() => Promise<void>) | null } = { supervisor: null, closeServer: null };
  try {
    return await twoTasksIn(root, workers, lifecycle, given, ownProjectSettings, projectTrusted);
  } finally {
    await endWorkersThenRemove(root, workers, async () => {
      try { if (lifecycle.supervisor !== null) await lifecycle.supervisor.shutdown(); }
      finally { if (lifecycle.closeServer !== null) await lifecycle.closeServer(); }
    });
  }
}

async function twoTasksIn(root: string, workers: WorkerHandle[], lifecycle: { supervisor: Supervisor | null; closeServer: (() => Promise<void>) | null },
  given: WorkerCompaction | undefined, ownProjectSettings: Record<string, unknown> | string | undefined, projectTrusted: boolean | undefined): Promise<{ compactions: number; bodies: string[]; asked: Array<{ provider: string; id: string }> }> {
  const workdir = join(root, "workspace");
  const hostAgentDir = join(root, "host-agent");
  mkdirSync(workdir); mkdirSync(hostAgentDir);
  if (ownProjectSettings !== undefined) {
    mkdirSync(join(workdir, ".pi"));
    writeFileSync(join(workdir, ".pi", "settings.json"), typeof ownProjectSettings === "string" ? ownProjectSettings : JSON.stringify(ownProjectSettings));
  }
  const bodies: string[] = [];
  const server = createServer(async (request, response) => {
    const chunks: Buffer[] = [];
    for await (const chunk of request) chunks.push(Buffer.from(chunk));
    bodies.push(Buffer.concat(chunks).toString("utf8"));
    const prompt = bodies.length === 2 ? CONTEXT : 12;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta: { role: "assistant", content: "FIXTURE_ANSWER" }, finish_reason: null }] })}\n\n`);
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [{ index: 0, delta: {}, finish_reason: "stop" }] })}\n\n`);
    response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [], usage: { prompt_tokens: prompt, completion_tokens: 4, total_tokens: prompt + 4 } })}\n\n`);
    response.end("data: [DONE]\n\n");
  });
  lifecycle.closeServer = async () => { server.closeAllConnections(); await new Promise<void>((resolve) => server.close(() => resolve())); };
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  assert.ok(address !== null && typeof address !== "string");
  const runtime = await ModelRuntime.create({ authPath: join(hostAgentDir, "auth.json"), modelsPath: null, allowModelNetwork: false });
  const registry = new ModelRegistry(runtime);
  registry.registerProvider(PROVIDER, {
    api: "openai-completions", baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "fixture-key",
    models: [{ id: MODEL, name: MODEL, input: ["text"], reasoning: false, contextWindow: WINDOW, maxTokens: 256, cost: { input: 1, output: 2, cacheRead: 0, cacheWrite: 0 }, compat: { supportsDeveloperRole: false, maxTokensField: "max_tokens" } }],
  });
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = null;
  const sessionsDir = join(root, "root", "sessions");
  const asked: Array<{ provider: string; id: string }> = [];
  const sup = new Supervisor({
    rootId: "worker-compaction", rootDir: join(root, "root"), store: new InMemoryRunStore("worker-compaction"), policy,
    governor: () => ({ model: { provider: PROVIDER, id: MODEL, thinkingLevel: "off" }, cwd: workdir, instructions: EMPTY_INSTRUCTIONS }),
    parentModels: new GoverningModels(() => registry),
    sdkRoot: sdkRoot(), hostAgentDir,
    ...(given === undefined ? {} : { workerCompaction: (model) => { asked.push({ provider: model.provider, id: model.id }); return given; } }),
    ...(projectTrusted === undefined ? {} : { workerProjectTrusted: () => projectTrusted }),
    // The worker's own agent directory holds no settings file: what is given is all that differs between runs.
    workerFactory: (options) => {
      const worker = new WorkerHandle({
        workerPath: WORKER_PATH, rootEpoch: options.rootEpoch, agentId: options.agentId, sdkRoot: sdkRoot(), deterministic: false,
        agentDir: join(root, "root", "worker-agent-dirs", options.agentId), sessionsDir, hostAgentDir,
      }, bindChannel(options.rootEpoch, options.agentId, options.instanceId));
      workers.push(worker);
      return worker;
    },
    executors: { host: new DummyToolExecutor(), sandbox: new DummyToolExecutor() }, workspace: new DummyWorkspaceManager(),
  });
  lifecycle.supervisor = sup;
  const settled = async (agentId: string, taskRunId: string, generation: number): Promise<void> => {
    await until(() => sup.list("governor").some((agent) => agent.id === agentId && agent.generation === generation && agent.taskOutcome !== null), 30_000, `generation ${generation}`);
    const result = sup.read("governor", agentId, "result", 0, 100, taskRunId).result;
    assert.equal(result?.outcome, "succeeded", result?.detail);
  };
  const child = await sup.spawn("governor", { taskName: "compaction", message: "Reply briefly.", profile: "reader" }, "first");
  await settled(child.agentId, child.taskRunId, 1);
  const next = await sup.sendMessage("governor", child.agentId, "task", "Reply again.", {}, "second");
  assert.ok(next.taskRunId);
  await settled(child.agentId, next.taskRunId, 2);
  const dir = join(sessionsDir, child.agentId);
  const entries = readdirSync(dir).filter((name) => name.endsWith(".jsonl"))
    .flatMap((name) => readFileSync(join(dir, name), "utf8").trim().split("\n").map((line) => JSON.parse(line) as { type: string }));
  assert.ok(entries.some((entry) => entry.type === "message"), "the session file holds the two exchanges");
  // Nothing of this travels through the worker's settings file.
  const ownSettings = JSON.parse(readFileSync(join(root, "root", "worker-agent-dirs", child.agentId, "settings.json"), "utf8")) as Record<string, unknown>;
  assert.equal(Object.hasOwn(ownSettings, "compaction"), false, JSON.stringify(ownSettings));
  return { compactions: entries.filter((entry) => entry.type === "compaction").length, bodies, asked };
}

export const SIZE_LIMIT = /the summary may use up to (\d+) characters/;

/** The initialize payload of a worker that loads a session without a task. */
const initializePayload = (workdir: string, compaction: unknown) => ({
  taskText: null, profile: "reader", instructionHash: "", instructions: { contextFiles: [], skills: [] },
  model: { provider: "scripted", id: "scripted-model", thinkingLevel: "off" },
  taskRunId: "task", executionGeneration: 1, workdir, readRoots: [workdir], writable: false, tools: ["read"], compaction,
});
type InitializeAnswer = { ok?: boolean; code?: string; message?: string; sessionId?: string };

/**
 * Worker processes on the scripted provider (no credentials, no network; initialization is all
 * that runs), each on the SDK root it is launched with. `body` gets the directory they live in
 * and `initialize`, which launches one and answers with what it said to the payload (`more`:
 * further fields of that payload). Every launched worker is ended and the directory removed
 * before this returns or throws.
 */
export async function withScriptedWorkers(body: (dir: string, initialize: (agentId: string, root: string, compaction: unknown, more?: Record<string, unknown>) => Promise<InitializeAnswer>) => Promise<void>): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-refused-"));
  const workers: WorkerHandle[] = [];
  try {
    const hostAgentDir = join(dir, "host-agent");
    mkdirSync(hostAgentDir);
    await body(dir, async (agentId, root, compaction, more) => {
      const worker = new WorkerHandle({
        workerPath: WORKER_PATH, rootEpoch: "epoch", agentId, sdkRoot: root, deterministic: true,
        agentDir: join(dir, agentId, "home"), sessionsDir: join(dir, "sessions"), hostAgentDir, script: [{ text: "done" }],
      }, bindChannel("epoch", agentId, `instance-${agentId}`));
      workers.push(worker);
      worker.setEventHandler(() => {});
      worker.setToolRequestHandler(async () => ({ content: "", isError: false }));
      worker.setProviderAdmissionRequestHandler(async () => ({ ok: true }));
      await worker.launch();
      return await worker.request("initialize", { ...initializePayload(dir, compaction), ...more }, { taskRunId: "task", generation: 1, timeoutMs: 60_000 }) as InitializeAnswer;
    });
  } finally {
    await endWorkersThenRemove(dir, workers, async () => {});
  }
}

/** In the worker's working directory: a reserve that compacts at the reported context, and a summary limit of 2000 characters. */
export const OWN_PROJECT_SETTINGS = { compaction: { reserveTokens: 100_000, keepRecentTokens: KEEP, summaryTokens: 500 } };
export const sizeLimits = (bodies: string[]): string[] => bodies.flatMap((body) => { const match = SIZE_LIMIT.exec(body); return match === null ? [] : [match[1]!]; });

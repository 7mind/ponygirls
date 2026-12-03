/**
 * The compaction settings a worker is given, in force in a real worker process on the real SDK:
 * a local endpoint reports the context size, and the worker's session file shows whether Pi compacted.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { createServer } from "node:http";
import { mkdtempSync, mkdirSync, rmSync, readdirSync, readFileSync, symlinkSync, writeFileSync } from "node:fs";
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

const PROVIDER = "fixture-provider";
const MODEL = "fixture-model";
const WORKER_PATH = new URL("../src/worker.ts", import.meta.url).pathname;
/** Larger than Pi's built-in reserve, so that a worker given nothing does not compact at every turn. */
const WINDOW = 200_000;
/** The context size the endpoint reports for the second task's answer. */
const CONTEXT = 150_000;
/** So little is kept that two short exchanges leave something to summarize. */
const KEEP = 1;

function sdkRoot(): string {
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
 * the worker's own settings manager reads; undefined: no such file. The run ends its worker and
 * removes its directory before it returns or throws.
 */
async function twoTasks(given: WorkerCompaction | undefined, ownProjectSettings?: Record<string, unknown>): Promise<{ compactions: number; bodies: string[]; asked: Array<{ provider: string; id: string }> }> {
  const root = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-sdk-"));
  const workers: WorkerHandle[] = [];
  const lifecycle: { supervisor: Supervisor | null; closeServer: (() => Promise<void>) | null } = { supervisor: null, closeServer: null };
  try {
    return await twoTasksIn(root, workers, lifecycle, given, ownProjectSettings);
  } finally {
    await endWorkersThenRemove(root, workers, async () => {
      try { if (lifecycle.supervisor !== null) await lifecycle.supervisor.shutdown(); }
      finally { if (lifecycle.closeServer !== null) await lifecycle.closeServer(); }
    });
  }
}

async function twoTasksIn(root: string, workers: WorkerHandle[], lifecycle: { supervisor: Supervisor | null; closeServer: (() => Promise<void>) | null },
  given: WorkerCompaction | undefined, ownProjectSettings: Record<string, unknown> | undefined): Promise<{ compactions: number; bodies: string[]; asked: Array<{ provider: string; id: string }> }> {
  const workdir = join(root, "workspace");
  const hostAgentDir = join(root, "host-agent");
  mkdirSync(workdir); mkdirSync(hostAgentDir);
  if (ownProjectSettings !== undefined) {
    mkdirSync(join(workdir, ".pi"));
    writeFileSync(join(workdir, ".pi", "settings.json"), JSON.stringify(ownProjectSettings));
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

const SIZE_LIMIT = /the summary may use up to (\d+) characters/;

test("a reserve given through the port makes a worker compact at a context size at which a worker given nothing does not", async () => {
  // Control: Pi's built-in reserve (16384) puts the threshold at 183616, above the reported 150000.
  const control = await twoTasks(undefined);
  assert.equal(control.compactions, 0, "given nothing, the worker's own settings decide");
  assert.equal(control.bodies.length, 2, "two answers, no summary request");

  // Given a reserve of 100000 the threshold is 100000.
  const given = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP });
  assert.equal(given.compactions, 1);
  assert.ok(given.bodies.length >= 3, "the summary request reached the endpoint");
  assert.deepEqual(given.asked, [{ provider: PROVIDER, id: MODEL }], "asked once, at the launch, for the worker's model");
  assert.equal(given.bodies.some((body) => SIZE_LIMIT.test(body)), false, "no size limit was given, so the summary prompt states none");
});

test("a threshold the window holds makes a worker compact above it where the given reserve alone would not", async () => {
  const reserveAlone = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP });
  assert.equal(reserveAlone.compactions, 0, "150000 is below 200000 - 16384");
  const withThreshold = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP, compactAtTokens: 120_000 });
  assert.equal(withThreshold.compactions, 1, "150000 is above the threshold of 120000");
});

test("a threshold the window cannot hold leaves the given reserve in force", async () => {
  // 190000 is above 200000 - 16384. Were it applied, the worker would not compact at 150000.
  const run = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP, compactAtTokens: 190_000 });
  assert.equal(run.compactions, 1);
});

test("a given summary limit is stated in the worker's summary request, in characters", async () => {
  const run = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP, summaryTokens: 250 });
  assert.equal(run.compactions, 1);
  const limits = run.bodies.flatMap((body) => { const match = SIZE_LIMIT.exec(body); return match === null ? [] : [match[1]]; });
  assert.deepEqual(limits, ["1000"], "4 characters per token, in the one history summary request");
});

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
 * and `initialize`, which launches one and answers with what it said to the payload. Every
 * launched worker is ended and the directory removed before this returns or throws.
 */
async function withScriptedWorkers(body: (dir: string, initialize: (agentId: string, root: string, compaction: unknown) => Promise<InitializeAnswer>) => Promise<void>): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-refused-"));
  const workers: WorkerHandle[] = [];
  try {
    const hostAgentDir = join(dir, "host-agent");
    mkdirSync(hostAgentDir);
    await body(dir, async (agentId, root, compaction) => {
      const worker = new WorkerHandle({
        workerPath: WORKER_PATH, rootEpoch: "epoch", agentId, sdkRoot: root, deterministic: true,
        agentDir: join(dir, agentId, "home"), sessionsDir: join(dir, "sessions"), hostAgentDir, script: [{ text: "done" }],
      }, bindChannel("epoch", agentId, `instance-${agentId}`));
      workers.push(worker);
      worker.setEventHandler(() => {});
      worker.setToolRequestHandler(async () => ({ content: "", isError: false }));
      worker.setProviderAdmissionRequestHandler(async () => ({ ok: true }));
      await worker.launch();
      return await worker.request("initialize", initializePayload(dir, compaction), { taskRunId: "task", generation: 1, timeoutMs: 60_000 }) as InitializeAnswer;
    });
  } finally {
    await endWorkersThenRemove(dir, workers, async () => {});
  }
}

test("a real worker refuses an initialize payload whose compaction values the payload check refuses, and says which", async () => {
  await withScriptedWorkers(async (_dir, initialize) => {
    for (const [agentId, compaction, reason] of [
      ["negative-reserve", { reserveTokens: -1, keepRecentTokens: 20_000 }, /reserveTokens must be a non-negative safe integer/],
      ["unknown-level", { reserveTokens: 100_000, keepRecentTokens: 20_000, thinkingLevel: "session" }, /thinkingLevel must be one of off, minimal, low, medium, high, xhigh, max/],
      ["fractional-limit", { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 0.5 }, /summaryTokens must be a non-negative safe integer/],
    ] as const) {
      const refused = await initialize(agentId, sdkRoot(), compaction);
      assert.equal(refused.ok, false, agentId);
      assert.equal(refused.code, "INVALID", agentId);
      assert.match(refused.message ?? "", reason, agentId);
      assert.equal(refused.sessionId, undefined, "no session was created");
    }
    // The same worker and payload with settings Pi takes: the refusals above are about the values.
    const accepted = await initialize("accepted", sdkRoot(), { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 30_000, thinkingLevel: "low", compactAtTokens: 750_000 });
    assert.equal(accepted.ok, true, accepted.message);
    assert.ok(typeof accepted.sessionId === "string" && accepted.sessionId.length > 0);
  });
});

const PROBED = ["dist", "core", "compaction", "compaction.js"];
const CHECK = "getCompactionSettingsOverrideError";

/**
 * An SDK root that differs from the real one only in the module a worker probes before it takes
 * compaction settings: every entry is a link to the real package's entry, except the directories
 * on the way to that module and the module itself, whose source is `module`.
 */
function sdkRootWith(dir: string, module: string): string {
  let real = sdkRoot();
  let made = dir;
  mkdirSync(made);
  for (const [depth, name] of PROBED.entries()) {
    for (const entry of readdirSync(real)) if (entry !== name) symlinkSync(join(real, entry), join(made, entry));
    real = join(real, name);
    made = join(made, name);
    if (depth < PROBED.length - 1) mkdirSync(made);
    else writeFileSync(made, module);
  }
  return dir;
}

test("a real worker refuses compaction settings its own Pi cannot take: a Pi without the event, a Pi whose check refuses a value", async () => {
  const realModule = join(sdkRoot(), ...PROBED);
  const exported = Object.keys(await import(realModule) as Record<string, unknown>);
  assert.ok(exported.includes(CHECK), "the real package exports the check the worker probes for");
  // The rest of the real module, so that the stand-ins differ from it in the check alone.
  const rest = `export { ${exported.filter((name) => name !== CHECK).join(", ")} } from ${JSON.stringify(realModule)};\n`;
  const given = { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 30_000 };
  await withScriptedWorkers(async (dir, initialize) => {
    const withoutEvent = await initialize("without-event", sdkRootWith(join(dir, "sdk-without-event"), rest), given);
    assert.deepEqual([withoutEvent.ok, withoutEvent.code, withoutEvent.sessionId], [false, "INVALID", undefined], withoutEvent.message);
    assert.match(withoutEvent.message ?? "", /this Pi has no compaction_settings event/);

    const refusing = await initialize("refusing-check", sdkRootWith(join(dir, "sdk-refusing-check"),
      `${rest}export function ${CHECK}() { return "invalid reserveTokens: refused by the stand-in"; }\n`), given);
    assert.deepEqual([refusing.ok, refusing.code, refusing.sessionId], [false, "INVALID", undefined], refusing.message);
    assert.match(refusing.message ?? "", /Pi refuses the given compaction settings: invalid reserveTokens: refused by the stand-in/);

    // The same worker and payload on the real SDK root: the refusals above come from the probed module alone.
    const control = await initialize("real-sdk", sdkRoot(), given);
    assert.equal(control.ok, true, control.message);
    assert.ok(typeof control.sessionId === "string" && control.sessionId.length > 0);
  });
});

/** In the worker's working directory: a reserve that compacts at the reported context, and a summary limit of 2000 characters. */
const OWN_PROJECT_SETTINGS = { compaction: { reserveTokens: 100_000, keepRecentTokens: KEEP, summaryTokens: 500 } };
const sizeLimits = (bodies: string[]): string[] => bodies.flatMap((body) => { const match = SIZE_LIMIT.exec(body); return match === null ? [] : [match[1]!]; });

test("given values go before a settings file in the worker's working directory; a summary limit that was not given stays as that file has it", async () => {
  // Control: the worker's own settings manager reads the file. 150000 is above 200000 - 100000.
  const control = await twoTasks(undefined, OWN_PROJECT_SETTINGS);
  assert.equal(control.compactions, 1, "given nothing, the file's reserve is in force");
  assert.deepEqual(sizeLimits(control.bodies), ["2000"], "and so is its summary limit");

  // The given reserve goes before the file's: 150000 is not above 200000 - 16384.
  const reserveGiven = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP }, OWN_PROJECT_SETTINGS);
  assert.equal(reserveGiven.compactions, 0);
  assert.equal(reserveGiven.bodies.length, 2, "two answers, no summary request");

  // No limit was given, so the file's limit stays while the given reserve decides.
  const limitNotGiven = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP }, OWN_PROJECT_SETTINGS);
  assert.equal(limitNotGiven.compactions, 1);
  assert.deepEqual(sizeLimits(limitNotGiven.bodies), ["2000"]);
});

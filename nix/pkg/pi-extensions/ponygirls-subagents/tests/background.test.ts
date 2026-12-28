import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { digestOf, MemoryExecutor } from "../../task-digest/index.ts";
import test, { type TestContext } from "node:test";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { readProcessIdentity, verifyOwnership } from "../src/process-identity.ts";
import { PROTOCOL_VERSION } from "../src/types.ts";
import { DummyToolExecutor, resolveExe, type ToolJobResult } from "../src/sandbox.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { Supervisor, TOOL_RESULT_MAX, type SupervisorOptions } from "../src/supervisor.ts";
import { toolRequestTimer } from "../src/worker.ts";
import type { ProviderAdmissionHandler } from "../src/worker-launch.ts";
import { CtlWorker, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { TEST_MODEL, testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const spawn = { action: "spawn", label: "probe", command: "sleep 30" };
const wait = (id: string) => ({ action: "wait", id, timeout_ms: 3_600_000 });

async function call(worker: CtlWorker, args: Record<string, unknown>) {
  const response = await worker.call("bg_task", args);
  assert.equal(response.isError, false, response.content);
  assert.ok(response.content.length <= TOOL_RESULT_MAX);
  return JSON.parse(response.content);
}

class Worker extends CtlWorker {
  private handler!: ProviderAdmissionHandler;
  setProviderAdmissionRequestHandler(handler: ProviderAdmissionHandler): void { this.handler = handler; }
  admit(sup: Supervisor) {
    const payload = { reason: "stream" as const, provider: TEST_MODEL.provider, modelId: TEST_MODEL.id, thinkingLevel: TEST_MODEL.thinkingLevel, cacheRetention: null };
    return this.handler(payload, { protocolVersion: PROTOCOL_VERSION, rootEpoch: sup.currentEpoch, agentId: this.agentId, workerInstanceId: this.instanceId,
      requestId: "admission", seq: 1, type: "request", operation: "provider.admission", taskRunId: this.taskRunId, executionGeneration: this.generation, payload });
  }
}

function fixture(t: TestContext, options: Partial<SupervisorOptions>) {
  const policy = defaultSupervisorPolicy();
  const workers = new Map<string, Worker>();
  const sup = new Supervisor({ rootId: "root-1", rootDir: testDir("sa-bg-test-"), governor: testGovernor, policy,
    workerFactory: ({ agentId }) => {
      const worker = new Worker(agentId);
      workers.set(agentId, worker);
      return worker;
    }, ...options });
  t.after(() => sup.shutdown());
  const writer = async (taskName: string) => {
    const result = await sup.spawn("governor", { taskName, message: "work", profile: "writer", isolation: "none" }, taskName);
    return workers.get(result.agentId)!;
  };
  return { sup, writer, workers };
}

test("a wildcard cannot delegate the governing bg_task; no-shell writers, readers and reviewers cannot invoke it", async t => {
  const handle = { name: "bg_task", description: "governing", parameters: { type: "object" }, execute: async () => ({ content: [], details: {} }) };
  const { sup, byAgent } = mkSup({ policy: p => { p.allowedTools = ["*"]; },
    governingRegistry: () => ({ isActive: () => true, listHandles: () => [handle], getHandle: () => handle, baseCtx: () => ({}) }) });
  t.after(() => sup.shutdown());
  const reader = await sup.spawn("governor", { tools: ["all"], taskName: "reader", message: "work", profile: "reader", gate: gateSpec() }, "reader");
  const noShell = await sup.spawn("governor", { tools: ["all"], taskName: "noshell", message: "work", profile: "writer", isolation: "none", shell: false }, "noshell");
  const deny = async (worker: CtlWorker) => {
    assert.ok(!worker.initTools.includes("bg_task"));
    assert.match((await worker.call("bg_task", spawn)).content, /POLICY_DENIED/);
  };
  await deny(byAgent(noShell.agentId)[0]!);
  const parent = byAgent(reader.agentId)[0]!;
  await deny(parent);
  parent.settle();
  const reviewer = sup.gateController.inspect(reader.taskRunId)!.reviewerId!;
  await until(() => !!byAgent(reviewer)[0]?.init);
  await deny(byAgent(reviewer)[0]!);
});

test("policy limits bound running jobs, lifetime and output; constructor limits take precedence per field", async t => {
  const policy = defaultSupervisorPolicy();
  policy.backgroundTasks = { perAgent: 1, total: 2, maxLifetimeMs: 60_000, logMaxBytes: 3 };
  const { writer } = fixture(t, { policy, backgroundLimits: { total: 3 } });
  const one = await writer("one"), two = await writer("two"), three = await writer("three"), four = await writer("four");
  assert.match((await one.call("bg_task", { ...spawn, timeout_ms: 60_001 })).content, /lifetimeMs/);
  const { id } = await call(one, { ...spawn, command: "printf abcdef" });
  assert.equal((await call(one, wait(id))).logBytes, 3);
  await call(one, spawn);
  assert.match((await one.call("bg_task", spawn)).content, /perAgent/);
  await call(two, spawn);
  await call(three, spawn);
  assert.match((await four.call("bg_task", spawn)).content, /total/);
});

test("the policy total alone limits concurrent tasks across writers", async t => {
  const policy = defaultSupervisorPolicy();
  policy.backgroundTasks.perAgent = 1;
  policy.backgroundTasks.total = 2;
  const { writer } = fixture(t, { policy });
  const one = await writer("one"), two = await writer("two"), three = await writer("three");
  const { id } = await call(one, spawn);
  await call(two, spawn);
  assert.equal((await three.call("bg_task", spawn)).isError, true);
  await call(one, { action: "terminate", id });
  await call(three, spawn);
});

test("tasks and caps belong to the authenticated generation and release on a confirmed termination", async t => {
  const { sup, writer } = fixture(t, { backgroundLimits: { total: 2, perAgent: 1 } });
  const one = await writer("one"), two = await writer("two"), three = await writer("three");
  for (const extra of [{ cwd: "/" }, { notify: true }, { timeout_ms: 0 }, { action: "clear" }]) {
    assert.match((await one.call("bg_task", { ...spawn, ...extra })).content, /INVALID/);
  }
  const { id } = await call(one, spawn);
  assert.match(id, /^[1-9]\d*$/);
  assert.match((await one.call("bg_task", spawn)).content, /perAgent/);
  assert.match((await two.call("bg_task", { action: "terminate", id })).content, /NOT_FOUND/);
  await call(two, spawn);
  assert.match((await three.call("bg_task", spawn)).content, /total/);
  const terminate = { action: "terminate", id };
  const stopped = await Promise.all([call(one, terminate), call(one, terminate)]);
  assert.equal(stopped[0].state, "terminated");
  assert.deepEqual(stopped[0], stopped[1]);
  assert.equal((await call(one, wait(id))).reason, "ended");
  assert.equal(sup.runStore.readSince(0, 100).records.filter(r => r.kind === "tool.outcome").length, 1);
  await call(three, spawn);
  const previous = one.taskRunId;
  one.settle();
  await until(() => terminals(sup, previous).length > 0);
  await sup.sendMessage("governor", one.agentId, "task", "again", {}, "reuse");
  await until(() => one.taskRunId !== previous);
  assert.match((await one.call("bg_task", wait(id))).content, /NOT_FOUND/);
  assert.deepEqual((await call(one, { action: "list" })).tasks, []);
});

for (const trigger of ["succeeded", "failed", "interrupted", "interrupt", "close", "exit", "shutdown", "recover"]) {
  test(`${trigger} stops the live group and records exactly one outcome before retirement`, async t => {
    const { sup, writer } = fixture(t, {});
    const w = await writer("worker");
    const task = await call(w, { ...spawn, command: "sleep 30 >/dev/null 2>&1 & echo $$ $!; wait" });
    await until(() => readFileSync(task.logPath, "utf8").endsWith("\n"));
    const pids = readFileSync(task.logPath, "utf8").trim().split(" ").map(Number);
    assert.equal(pids.length, 2);
    for (const pid of pids) assert.ok(readProcessIdentity(pid));
    switch (trigger) {
      case "shutdown": await sup.shutdown(); break;
      case "recover": assert.deepEqual((await sup.recover()).quarantined, []); break;
      case "close": await sup.close("governor", w.agentId, "close"); break;
      case "exit": w.crash(); break;
      case "interrupt": {
        const waiting = call(w, wait(task.id));
        await sup.interrupt("governor", w.agentId, "stop");
        assert.equal((await waiting).reason, "interrupt");
        break;
      }
      default: w.settle(trigger);
    }
    if (trigger !== "shutdown") await until(() => terminals(sup, w.taskRunId).length === 1);
    for (const pid of pids) assert.equal(verifyOwnership(pid, null), "dead");
    const records = sup.runStore.readSince(0, 100).records;
    const intent = records.find(r => r.kind === "tool.intent")!;
    const ends = records.filter(r => r.kind === "tool.outcome" && r.body.operationId === intent.body.operationId);
    assert.equal(ends.length, 1);
    assert.equal(ends[0]!.body.backgroundId, intent.body.backgroundId);
    assert.equal(ends[0]!.body.state, "terminated");
    if (trigger !== "shutdown") assert.ok(ends[0]!.seq < records.find(r => r.kind === "generation.settled")!.seq);
  });
}

// Node's detached spawn creates a new session on both supported host platforms.
const detachedScript = `
const fs = require("node:fs");
const mode = process.argv[2];
process.chdir(__dirname);
if (mode === "holder") {
  fs.writeFileSync("holder.pid", String(process.pid));
  const deadline = Date.now() + 20000;
  const poll = setInterval(() => {
    if (!fs.existsSync("release") && Date.now() < deadline) return;
    clearInterval(poll);
    try { fs.writeSync(1, "late"); } catch (e) { fs.writeFileSync("write-error", e.code); }
  }, 10);
} else {
  const child = require("node:child_process").spawn(process.execPath, [__filename, "holder"], {
    detached: true, stdio: mode === "redirected" ? "ignore" : "inherit",
  });
  child.unref();
  if (mode === "stop" || mode === "timeout") setInterval(() => {}, 100);
  process.stdout.write(mode === "large" ? Buffer.alloc(1024 * 1024, 65) : "before exit");
}`;

for (const mode of ["held", "redirected", "large", "stop", "timeout"]) {
  test(`host confirms the empty group independently of detached output: ${mode}`, { timeout: 20_000 }, async t => {
    const { sup, writer } = fixture(t, { backgroundLimits: { total: 1 } });
    const worker = await writer("owner");
    const dir = testDir("sa-detached-"), script = join(dir, "launch.cjs"), pidPath = join(dir, "holder.pid");
    writeFileSync(script, detachedScript);
    const release = async () => {
      writeFileSync(join(dir, "release"), "");
      if (existsSync(pidPath)) await until(() => verifyOwnership(Number(readFileSync(pidPath, "utf8")), null) === "dead", 5000, "holder exit");
    };
    t.after(release);
    const task = await call(worker, { ...spawn, command: `exec "${process.execPath}" "${script}" ${mode}`, timeout_ms: mode === "timeout" ? 1_000 : 15_000 });
    await until(() => existsSync(pidPath) && Number(readFileSync(pidPath, "utf8")) > 1, 5000, "holder started");
    if (mode === "stop") {
      await until(() => readFileSync(task.logPath, "utf8") === "before exit", 5000, "command output");
      const stopped = await call(worker, { action: "terminate", id: task.id });
      assert.equal(stopped.state, "terminated");
      assert.equal(stopped.signal, "SIGKILL");
    }
    const result = await call(worker, { action: "wait", id: task.id, timeout_ms: 10_000 });
    if (mode === "timeout") {
      assert.equal(result.state, "timed_out");
      assert.ok(result.timedOut && result.durationMs >= 1_000);
      assert.equal(result.signal, "SIGKILL");
    } else assert.equal(result.state, mode === "stop" ? "terminated" : "completed");
    assert.equal(result.exitCode, mode === "stop" || mode === "timeout" ? null : 0);
    if (mode === "held") assert.ok(result.durationMs >= 1_000, "closed before the one-second drain grace");
    assert.ok(readProcessIdentity(Number(readFileSync(pidPath, "utf8"))), "detached child stopped with the task");
    const page = await call(worker, { action: "read", id: task.id, offset: 0 });
    const list = await call(worker, { action: "list" });
    const end = sup.runStore.readSince(0, 100).records.find(r => r.kind === "tool.outcome")!;
    for (const body of [result, list.tasks[0], page, end.body]) assert.equal(body.detachedOutput, mode === "redirected" ? undefined : true);
    assert.deepEqual(readFileSync(task.logPath), mode === "large" ? Buffer.alloc(1024 * 1024, 65) : Buffer.from("before exit"));
    await release();
    if (mode !== "redirected") assert.ok(existsSync(join(dir, "write-error")), "supervisor left its pipe open");
    const next = await call(worker, { ...spawn, command: "true" });
    assert.equal((await call(worker, { action: "wait", id: next.id, timeout_ms: 5000 })).state, "completed");
    worker.settle();
    await until(() => terminals(sup, worker.taskRunId).length === 1);
    assert.deepEqual(terminals(sup, worker.taskRunId), ["succeeded"]);
    assert.ok(!sup.runStore.readSince(0, 100).records.some(r => r.kind === "agent.quarantined"));
  });
}

test("recovery quarantines a writer with a task intent but no exit receipt and never replays", async t => {
  const { sup, writer } = fixture(t, {});
  const worker = await writer("lost");
  await call(worker, spawn);
  const replay = new InMemoryRunStore("root-1");
  for (const r of sup.runStore.readSince(0, 100).records) replay.append(r.kind, r.body);
  await sup.shutdown();
  const { sup: restored } = fixture(t, { store: replay });
  assert.deepEqual((await restored.recover()).quarantined, [worker.agentId]);
  assert.deepEqual(terminals(restored, worker.taskRunId), ["uncertain"]);
  await assert.rejects(restored.sendMessage("governor", worker.agentId, "task", "again", {}, "next"), /RECOVERY_OWNER_UNCONFIRMED/);
  assert.equal(replay.readSince(0, 100).records.filter(r => r.kind === "tool.intent").length, 1);
});

test("an unconfirmed stop makes settlement uncertain and prohibits replacement", async t => {
  const host = new DummyToolExecutor();
  host.handler = () => ({ stopConfirmed: false, exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" });
  const { sup, writer } = fixture(t, { executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("unconfirmed");
  const { id } = await call(w, spawn);
  assert.equal((await call(w, wait(id))).state, "uncertain");
  w.settle();
  await until(() => terminals(sup, w.taskRunId).length === 1);
  assert.deepEqual(terminals(sup, w.taskRunId), ["uncertain"]);
  await assert.rejects(sup.sendMessage("governor", w.agentId, "task", "again", {}, "next"), /RECOVERY_OWNER_UNCONFIRMED/);
});

test("an unconfirmed executor remains charged after settlement until its late confirmation", async t => {
  const host = new DummyToolExecutor();
  const late = Promise.withResolvers<ToolJobResult>();
  host.exec = async spec => {
    host.specs.push(spec);
    spec.task!.launched();
    return { ...await late.promise, operationId: spec.operationId };
  };
  const { sup, writer } = fixture(t, { backgroundLimits: { total: 1 }, executors: { host, sandbox: new DummyToolExecutor() } });
  const first = await writer("hung"), second = await writer("other");
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  await call(first, spawn);
  const spec = host.specs[0]!;
  first.settle();
  await new Promise<void>(resolve => setImmediate(resolve));
  assert.ok(spec.task!.signal.aborted);
  t.mock.timers.tick(5_000);
  await new Promise<void>(resolve => setImmediate(resolve));
  assert.deepEqual(terminals(sup, first.taskRunId), ["uncertain"]);
  assert.match((await second.call("bg_task", spawn)).content, /CAPACITY_EXCEEDED: total/);
  assert.equal(host.specs.length, 1);
  late.resolve({ operationId: spec.operationId, exitCode: null, signal: "SIGKILL", stopConfirmed: true, timedOut: false, truncated: false, stdout: "", stderr: "" });
  await new Promise<void>(resolve => setImmediate(resolve));
  await call(second, spawn);
  assert.equal(host.specs.length, 2);
  const outcomes = sup.runStore.readSince(0, 100).records.filter(r => r.kind === "tool.outcome" && r.body.operationId === spec.operationId);
  assert.deepEqual(outcomes.map(r => r.body.status), ["uncertain"]);
});

test("recovery stops an owned live process before quarantine for an unaccounted effect", async t => {
  const { sup, writer } = fixture(t, {});
  const w = await writer("quarantine");
  const task = await call(w, { ...spawn, command: "echo $$; exec sleep 30" });
  await until(() => readFileSync(task.logPath, "utf8").endsWith("\n"));
  const pid = Number(readFileSync(task.logPath, "utf8"));
  assert.ok(readProcessIdentity(pid));
  sup.runStore.append("tool.intent", { agentId: w.agentId, taskRunId: w.taskRunId, generation: w.generation, operationId: "lost-effect", tool: "write" });
  assert.deepEqual((await sup.recover()).quarantined, [w.agentId]);
  assert.equal(verifyOwnership(pid, null), "dead");
  const records = sup.runStore.readSince(0, 100).records;
  const end = records.find(r => r.kind === "tool.outcome" && r.body.state === "terminated")!;
  assert.ok(end.seq < records.find(r => r.kind === "agent.quarantined")!.seq);
});

test("spawn applies the smaller lifetime, refuses longer requests and holds the cap until exit", async t => {
  const host = new DummyToolExecutor();
  host.handler = () => new Promise(() => {});
  const { writer } = fixture(t, { backgroundLimits: { lifetimeMs: 200 }, executors: { host, sandbox: new DummyToolExecutor() } });
  const worker = await writer("short");
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  assert.match((await worker.call("bg_task", { ...spawn, timeout_ms: 201 })).content, /lifetimeMs/);
  for (const timeout of [100, 200]) {
    const { id } = await call(worker, timeout === 200 ? spawn : { ...spawn, timeout_ms: timeout });
    t.mock.timers.tick(timeout - 1);
    assert.equal((await call(worker, { action: "list" })).tasks[0].state, "running");
    t.mock.timers.tick(1);
    const outcome = await call(worker, wait(id));
    assert.equal(outcome.state, "timed_out");
    assert.equal(outcome.durationMs, timeout);
  }
});

test("wait_agent without background tasks preserves provider admission while parked", async t => {
  const { sup, writer } = fixture(t, {});
  const w = await writer("owner");
  const pending = w.call("wait_agent", { cursor: sup.runStore.durableSeq() });
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  const admission = await w.admit(sup);
  sup.cancelCallerWaits(w.agentId);
  assert.equal(JSON.parse((await pending).content).reason, "input");
  assert.equal(admission.ok, true);
});

test("both waits release the only runnable lease while background work continues, then fairly reacquire", async t => {
  const { sup, writer, workers } = fixture(t, { schedulerLimits: { maxRunnable: 1 }, policy: { ...defaultSupervisorPolicy(), nesting: true, maxDepth: 2 } });
  const first = await writer("first");
  const { id } = await call(first, spawn);
  for (const kind of ["bg_task", "wait_agent"]) {
    const second = await sup.spawn(first.agentId, { taskName: kind, message: "work", profile: "reader" }, kind);
    assert.ok(!workers.has(second.agentId));
    const pending = kind === "bg_task" ? call(first, wait(id)) : first.call("wait_agent", { targets: [second], condition: "all_settled" });
    await until(() => workers.has(second.agentId));
    assert.equal(sup.admissionScheduler.runnableCount, 1);
    await sup.sendMessage("governor", first.agentId, "steer", "new input", {}, `steer-${kind}`);
    if (kind === "bg_task") {
      await until(() => sup.admissionScheduler.queuedCount === 1);
      assert.equal((await first.admit(sup)).ok, false);
    } else assert.equal(sup.admissionScheduler.queuedCount, 0);
    workers.get(second.agentId)!.settle();
    const result = await pending;
    if (kind === "bg_task") assert.equal(result.reason, "steer");
    else assert.equal(JSON.parse(result.content).reason, "settled");
    assert.equal(sup.admissionScheduler.runnableCount, 1);
    assert.equal((await first.admit(sup)).ok, true);
  }
});

test("even an ended task yields the only lease to a parked child and queues behind it", async t => {
  const { sup, writer, workers } = fixture(t, { schedulerLimits: { maxRunnable: 1 }, policy: { ...defaultSupervisorPolicy(), nesting: true, maxDepth: 2 } });
  const first = await writer("owner");
  const { id } = await call(first, spawn);
  await call(first, { action: "terminate", id });
  const child = await sup.spawn(first.agentId, { taskName: "parked", message: "work", profile: "reader" }, "parked");
  assert.ok(!workers.has(child.agentId));
  const pending = call(first, wait(id));
  await until(() => workers.has(child.agentId) && sup.admissionScheduler.queuedCount === 1);
  assert.equal((await first.admit(sup)).ok, false);
  assert.match((await first.call("wait_agent", { condition: "all_settled" })).content, /CONFLICT/);
  assert.equal(sup.admissionScheduler.queuedCount, 1);
  workers.get(child.agentId)!.settle();
  assert.equal((await pending).reason, "ended");
  assert.equal(sup.admissionScheduler.runnableCount, 1);
  assert.equal(sup.admissionScheduler.queuedCount, 0);
});

for (const interrupt of [false, true]) test(`overlapping waits cannot leak a ticket on ${interrupt ? "interrupt" : "completion"}`, async t => {
  const { sup, writer } = fixture(t, { schedulerLimits: { maxRunnable: 1 } });
  const w = await writer("owner");
  const { id } = await call(w, spawn);
  const pending = call(w, wait(id));
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  assert.match((await w.call("wait_agent", { condition: "all_settled" })).content, /CONFLICT/);
  assert.match((await w.call("bg_task", wait(id))).content, /CONFLICT/);
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  if (interrupt) await sup.interrupt("governor", w.agentId, "interrupt");
  else await call(w, { action: "terminate", id });
  assert.equal((await pending).reason, interrupt ? "interrupt" : "ended");
  if (!interrupt) {
    const join = w.call("wait_agent", { cursor: sup.runStore.durableSeq() });
    assert.match((await w.call("bg_task", wait(id))).content, /CONFLICT/);
    sup.cancelCallerWaits(w.agentId);
    assert.equal(JSON.parse((await join).content).reason, "input");
    w.settle();
  }
  await until(() => terminals(sup, w.taskRunId).length === 1);
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  assert.equal(sup.admissionScheduler.queuedCount, 0);
});

test("wait deadlines distinguish requested timeout, latest prompt cache window and completion", async t => {
  const host = new DummyToolExecutor();
  const done = Promise.withResolvers<void>();
  host.handler = async spec => {
    spec.task!.output(Buffer.from("started"), "stdout");
    await done.promise;
    return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
  };
  const { sup, writer } = fixture(t, { cacheWindowMs: 1000, executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("waiter");
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  const { id } = await call(w, spawn);
  assert.equal((await w.admit(sup)).ok, true);
  for (const [timeout_ms, elapsed, reason] of [[300, 300, "timeout"], [3600000, 700, "cache_window"]] as const) {
    const pending = call(w, { ...wait(id), timeout_ms });
    t.mock.timers.tick(elapsed - 1);
    await Promise.resolve();
    assert.equal(sup.admissionScheduler.runnableCount, 0);
    t.mock.timers.tick(1);
    const reply = await pending;
    assert.equal(reply.reason, reason);
    assert.equal(reply.state, "running");
    assert.equal(reply.lastOutputAgeMs, reason === "timeout" ? 300 : 1000);
  }
  const pending = call(w, wait(id));
  done.resolve();
  assert.equal((await pending).reason, "ended");
  assert.equal((await call(w, wait(id))).state, "completed");
});

test("read resumes at a UTF-8 boundary even for a limit smaller than the first character", async t => {
  const { writer } = fixture(t, {});
  const w = await writer("unicode");
  const { id } = await call(w, { ...spawn, command: "printf 'aλb🌺'" });
  await call(w, wait(id));
  const first = await call(w, { action: "read", id, offset: 0, limit: 2 });
  assert.equal(first.text, "a");
  assert.equal(first.nextOffset, 1);
  let text = first.text, offset = first.nextOffset;
  for (const next of [3, 4, 8]) {
    const page = await call(w, { action: "read", id, offset, limit: 1 });
    text += page.text;
    assert.equal(page.nextOffset, next);
    offset = page.nextOffset;
  }
  assert.equal(text, "aλb🌺");
});

test("paging a growing log leaves a partial pipe character for the next read", async t => {
  const host = new DummyToolExecutor();
  host.handler = () => new Promise(() => {});
  const { writer } = fixture(t, { executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("growing");
  const { id } = await call(w, spawn);
  const stream = host.specs[0]!.task!;
  const bytes = Buffer.from("aλb");
  stream.output(bytes.subarray(0, 2), "stdout");
  const first = await call(w, { action: "read", id, offset: 0 });
  assert.equal(first.text, "a");
  const partial = await call(w, { action: "read", id, offset: first.nextOffset });
  assert.equal(partial.text, "");
  assert.equal(partial.nextOffset, first.nextOffset);
  assert.ok(partial.nextOffset < partial.logBytes);
  assert.equal(partial.eof, false);
  stream.output(bytes.subarray(2), "stderr");
  const next = await call(w, { action: "read", id, offset: partial.nextOffset });
  assert.equal(next.text, "λb");
  assert.equal(next.eof, true);
});

test("wait and terminate preserve exit evidence and the true suffix of an oversized escaped tail", async t => {
  const { writer } = fixture(t, { backgroundLimits: { tailBytes: 40_000 } });
  const w = await writer("escaped");
  const { id } = await call(w, { ...spawn, command: "printf '\\001%.0s' {1..40000}; printf '🌺END'; exit 7" });
  for (const args of [wait(id), { action: "terminate", id }]) {
    const result = await call(w, args);
    assert.equal(result.exitCode, 7);
    assert.equal(result.state, "failed");
    assert.equal(result.replyCut, true);
    assert.match(result.tail, /^\x01+🌺END$/);
  }
});

test("read/list keep byte offsets, bounded JSON, and cut evidence even when escaped output exceeds a page", async t => {
  const { writer } = fixture(t, { backgroundLimits: { logBytes: 8192, tailBytes: 5 } });
  const w = await writer("output");
  const { id } = await call(w, { ...spawn, command: "printf '\\001%.0s' {1..2047}; printf 'λ'; printf '\\001%.0s' {1..9000}; printf 'THE-END'" });
  const ended = await call(w, wait(id));
  assert.equal(ended.logBytes, 8192);
  assert.equal(ended.logCut, true);
  assert.equal(ended.tail, "E-END");
  let offset = 0, text = "";
  while (offset < ended.logBytes) {
    const page = await call(w, { action: "read", id, offset, limit: 8192 });
    assert.equal(page.logCut, true);
    text += page.text;
    assert.ok(page.nextOffset > offset);
    offset = page.nextOffset;
  }
  assert.equal(text, "\x01".repeat(2047) + "λ" + "\x01".repeat(6143));
  const next = await call(w, { ...spawn, command: "true" });
  const list = await call(w, { action: "list", limit: 1 });
  assert.equal(list.tasks[0].id, next.id);
  const last = await call(w, { action: "list", cursor: list.nextCursor });
  assert.equal(last.tasks[0].id, id);
  assert.equal(last.tasks[0].logCut, true);
});

test("the worker timeout still cuts ordinary calls at 15 minutes but not a supervisor-parked task wait", t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let expired = 0;
  toolRequestTimer("bg_task", spawn, () => { expired++; });
  toolRequestTimer("bg_task", wait("1"), () => assert.fail("worker cut a background wait"));
  t.mock.timers.tick(15 * 60_000 - 1);
  assert.equal(expired, 0);
  t.mock.timers.tick(1);
  assert.equal(expired, 1);
  t.mock.timers.tick(60 * 60_000);
});

function digestFixture(t: TestContext, options: Partial<SupervisorOptions>) {
  const cwd = testDir("sa-digest-project-"), agent = testDir("sa-digest-profile-");
  const project = join(cwd, ".pi", "digests");
  mkdirSync(project, { recursive: true });
  const program = (name: string, script: string) => writeFileSync(join(project, name), `#!${resolveExe("bash")}\nset -eu\n${script}\n`, { mode: 0o700 });
  return { cwd, program, ...fixture(t, { ...options, governor: () => ({ ...testGovernor(), cwd }), hostAgentDir: agent }) };
}

const digestCommand = { ...spawn, command: "printf 'first and last'; exit 7", digest: "report" };

test("an in-place writer resolves digest names at the Git root but paths at its nested cwd", async t => {
  const root = testDir("sa-digest-checkout-"), cwd = join(root, "nested");
  const git = (...args: string[]) => execFileSync("git", args, { cwd: root, timeout: 5000 });
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-qm", "base", "--allow-empty");
  for (const [dir, marker] of [[root, "root"], [cwd, "nested"]] as const) {
    const path = join(dir, ".pi", "digests");
    mkdirSync(path, { recursive: true });
    writeFileSync(join(path, "report"), `#!${resolveExe("bash")}\nprintf '%s:%s' ${marker} "$BG_CWD"`, { mode: 0o700 });
  }
  const { writer } = fixture(t, { governor: () => ({ ...testGovernor(), cwd }) });
  const w = await writer("nested");
  for (const [digest, marker] of [["report", "root"], ["./.pi/digests/report", "nested"]] as const) {
    const { id } = await call(w, { ...digestCommand, digest });
    assert.equal((await call(w, wait(id))).digest.text, `${marker}:${cwd}`);
  }
});

test("one digest at the running cap is reused by wait and terminate, never run by list or read", async t => {
  const { sup, writer, program, cwd } = digestFixture(t, { backgroundLimits: { perAgent: 1, total: 1, logBytes: 5 } });
  program("report", `echo called >> calls; printf 'unique digest %s' "$BG_EXIT"`);
  const w = await writer("reports");
  for (const digest of [null, "", "BAD", 3, "/bad\0path"]) assert.match((await w.call("bg_task", { ...digestCommand, digest })).content, /INVALID/);
  const { id } = await call(w, digestCommand);
  const ended = await call(w, wait(id));
  assert.equal(ended.state, "failed");
  assert.equal(ended.exitCode, 7);
  assert.equal(ended.logCut, true);
  assert.equal(ended.tail, undefined);
  assert.deepEqual(ended.digest, { source: "digester", digester: "report", text: "unique digest 7" });
  const read = await call(w, { action: "read", id });
  assert.equal(read.text, "first");
  assert.deepEqual(read.digest, { source: "digester", status: "ran" });
  assert.deepEqual((await call(w, { action: "list" })).tasks[0].digest, read.digest);
  assert.deepEqual(await call(w, wait(id)), ended);
  assert.deepEqual((await call(w, { action: "terminate", id })).digest, ended.digest);
  assert.equal(readFileSync(join(cwd, "calls"), "utf8"), "called\n");
  const records = sup.runStore.readSince(0, 100).records;
  assert.deepEqual(records.filter(r => r.kind === "tool.outcome").map(r => r.body.digest), [{ name: "report", status: "ran" }]);
  assert.ok(!JSON.stringify(records).includes("unique digest"));
});

function moduleDigest(cwd: string, logPath: string, digester: string, response: { code: number; stdout: string; stderr: string }) {
  const executor = new MemoryExecutor({ ...response, elapsedMs: 1 }, new AbortController().signal);
  return digestOf({
    digester, logPath, cwd, label: digestCommand.label, exitCode: 7, signal: null, timedOut: false,
    startedAt: 0, endedAt: 1, tailBytes: 4, tailLines: 30, allowPath: () => true, node: process.execPath, env: {},
    directories: { project: join(cwd, ".pi", "digests"), user: null, shipped: fileURLToPath(new URL("../../task-digest/shipped/", import.meta.url)) },
  }, executor);
}

test("a cut log never supplies the fallback tail or changes command evidence, even on a hung digest", { timeout: 20_000 }, async t => {
  const { sup, writer, program, cwd } = digestFixture(t, { backgroundLimits: { logBytes: 5, tailBytes: 4 } });
  program("silent", "printf '  '");
  program("fails", "printf private-note >&2; exit 11");
  program("hang", "echo $$ > hung; exec sleep 30");
  const w = await writer("fallback");
  for (const [digest, status] of [["missing", "not_found_or_not_runnable"], ["silent", "failed"],
    ["fails", "failed"], ["hang", "timed_out"]] as const) {
    const { id } = await call(w, { ...digestCommand, digest });
    const result = await call(w, wait(id));
    assert.equal(result.exitCode, 7);
    assert.equal(result.timedOut, false);
    assert.equal(result.logCut, true);
    assert.equal(result.tail, "last");
    assert.equal(result.digest.source, "tail");
    assert.equal(result.digest.digester, digest);
    assert.ok(result.digest.note.trim().length > 0);
    if (digest !== "hang") {
      const expected = await moduleDigest(cwd, result.logPath, digest, digest === "fails"
        ? { code: 11, stdout: "", stderr: "private-note" } : { code: 0, stdout: "  ", stderr: "" });
      assert.equal(result.digest.note, expected.note);
    } else {
      const pid = Number(readFileSync(join(cwd, "hung"), "utf8"));
      await until(() => verifyOwnership(pid, null) === "dead");
    }
    await until(() => sup.runStore.readSince(0, 100).records.some(r => r.kind === "tool.outcome" && (r.body.digest as { name: string }).name === digest));
    const records = sup.runStore.readSince(0, 100).records;
    assert.deepEqual(records.findLast(r => r.kind === "tool.outcome")!.body.digest, { name: digest, status });
    assert.ok(!JSON.stringify(records).includes("private-note"));
  }
});

test("oversized escaped digest keeps the module's truncation marker and fits the final JSON", async t => {
  const { writer, program, cwd } = digestFixture(t, {});
  program("report", `printf '%.0s"' {1..30000}`);
  const w = await writer("oversized");
  const { id } = await call(w, digestCommand);
  const result = await call(w, wait(id));
  assert.equal(result.exitCode, 7);
  assert.equal(result.digest.source, "digester");
  const stdout = '"'.repeat(30000);
  const expected = await moduleDigest(cwd, result.logPath, digestCommand.digest, { code: 0, stdout, stderr: "" });
  assert.ok(expected.text.endsWith(result.digest.text));
  assert.ok(!stdout.endsWith(result.digest.text));
  assert.equal(result.replyCut, true);
});

test("explicit terminate and task timeout digest once, generation teardown does not start new code", async t => {
  const { sup, writer, program, cwd } = digestFixture(t, {});
  program("report", `echo called >> calls; printf '%s:%s' "$BG_SIGNAL" "$BG_TIMED_OUT"`);
  const w = await writer("endings");
  for (const action of ["terminate", "timeout", "settle"]) {
    const { id } = await call(w, { ...spawn, digest: "report", ...(action === "timeout" ? { timeout_ms: 200 } : {}) });
    if (action === "settle") {
      w.settle();
      await until(() => terminals(sup, w.taskRunId).length === 1);
      const end = sup.runStore.readSince(0, 100).records.findLast(r => r.kind === "tool.outcome")!;
      assert.deepEqual(end.body.digest, { name: "report", status: "not_run" });
    } else {
      const reply = await call(w, action === "timeout" ? wait(id) : { action, id });
      assert.equal(reply.digest.text, action === "timeout" ? "SIGKILL:1" : "SIGKILL:");
    }
  }
  assert.equal(readFileSync(join(cwd, "calls"), "utf8"), "called\ncalled\n");
});

for (const trigger of ["interrupt", "close", "settle"] as const) test(`${trigger} stops and joins the real digest before generation settlement`, async t => {
  const { sup, writer, program, cwd } = digestFixture(t, {});
  program("report", "echo $$ > running; exec sleep 30");
  const w = await writer("digesting");
  const { id } = await call(w, digestCommand);
  const path = join(cwd, "running");
  await until(() => existsSync(path) && Number(readFileSync(path, "utf8")) > 1);
  const pid = Number(readFileSync(path, "utf8"));
  assert.ok(readProcessIdentity(pid));
  const waiting = call(w, wait(id));
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  if (trigger === "settle") w.settle();
  else await sup[trigger]("governor", w.agentId, "stop");
  const reply = await waiting;
  assert.equal(reply.reason, "interrupt");
  assert.equal(reply.phase, "digesting");
  assert.equal(reply.tail, undefined);
  await until(() => terminals(sup, w.taskRunId).length === 1);
  assert.equal(verifyOwnership(pid, null), "dead");
  const records = sup.runStore.readSince(0, 100).records;
  const end = records.find(r => r.kind === "tool.outcome")!;
  assert.deepEqual(end.body.digest, { name: "report", status: "cancelled" });
  assert.equal(end.body.exitCode, 7);
  assert.ok(end.seq < records.find(r => r.kind === "generation.settled")!.seq);
});

const commandExit = { exitCode: 7, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
const outputFrame = Buffer.from('{"status":"ran","text":"final"}\n');

test("steer, cache and wait deadlines during digest preparation do not return a premature tail", async t => {
  const host = new DummyToolExecutor();
  const release = Promise.withResolvers<void>();
  host.handler = async spec => {
    if (host.specs.length === 1) {
      spec.task!.output(Buffer.from("early"), "stdout");
      return commandExit;
    }
    await release.promise;
    spec.task!.output(Buffer.from("diagnostic"), "stderr");
    spec.task!.output(outputFrame, "stdout");
    return { ...commandExit, exitCode: 0 };
  };
  const { sup, writer } = digestFixture(t, { cacheWindowMs: 1000, executors: { host, sandbox: new DummyToolExecutor() } });
  const worker = await writer("early");
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  const { id } = await call(worker, digestCommand);
  await new Promise<void>(resolve => setImmediate(resolve));
  assert.equal(host.specs.length, 2);
  assert.ok((await worker.admit(sup)).ok);
  for (const reason of ["steer", "timeout", "cache_window"]) {
    const pending = call(worker, { ...wait(id), timeout_ms: reason === "timeout" ? 200 : 5000 });
    assert.equal(sup.admissionScheduler.runnableCount, 0);
    if (reason === "steer") await sup.sendMessage("governor", worker.agentId, "steer", "input", {}, "steer");
    else t.mock.timers.tick(reason === "timeout" ? 200 : 800);
    const early = await pending;
    assert.equal(early.reason, reason);
    assert.equal(early.state, "running");
    assert.equal(early.phase, "digesting");
    assert.equal(early.tail, undefined);
    assert.equal(early.digest, undefined);
  }
  const pending = call(worker, wait(id));
  assert.equal(sup.admissionScheduler.runnableCount, 0);
  release.resolve();
  assert.equal((await pending).digest.text, "final");
  assert.equal(sup.admissionScheduler.runnableCount, 1);
});

test("a digest deadline releases wait but an unconfirmed stop holds the charge and quarantines at settlement", async t => {
  const host = new DummyToolExecutor();
  host.exec = async spec => {
    host.specs.push(spec);
    spec.task!.launched();
    if (host.specs.length === 1) {
      spec.task!.output(Buffer.from("command"), "stdout");
      return { operationId: spec.operationId, ...commandExit, stopConfirmed: true };
    }
    return new Promise(() => {});
  };
  const { sup, writer } = digestFixture(t, { backgroundLimits: { total: 1 }, executors: { host, sandbox: new DummyToolExecutor() } });
  const worker = await writer("deadline"), other = await writer("replacement");
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  const { id } = await call(worker, digestCommand);
  const pending = call(worker, wait(id));
  await new Promise<void>(resolve => setImmediate(resolve));
  const helper = host.specs[1]!.task!;
  t.mock.timers.tick(9_999);
  assert.equal(helper.signal.aborted, false);
  assert.equal(sup.admissionScheduler.runnableCount, 1);
  t.mock.timers.tick(1);
  const result = await pending;
  assert.equal(helper.signal.aborted, true);
  assert.equal(result.exitCode, 7);
  assert.equal(result.timedOut, false);
  assert.equal(result.tail, "command");
  assert.ok(result.digest.note.trim().length > 0);
  assert.match((await other.call("bg_task", spawn)).content, /CAPACITY_EXCEEDED/);
  worker.settle();
  await new Promise<void>(resolve => setImmediate(resolve));
  t.mock.timers.tick(4_999);
  assert.deepEqual(terminals(sup, worker.taskRunId), []);
  t.mock.timers.tick(1);
  await new Promise<void>(resolve => setImmediate(resolve));
  assert.deepEqual(terminals(sup, worker.taskRunId), ["uncertain"]);
  await assert.rejects(sup.sendMessage("governor", worker.agentId, "task", "again", {}, "next"), /RECOVERY_OWNER_UNCONFIRMED/);
  assert.match((await other.call("bg_task", spawn)).content, /CAPACITY_EXCEEDED/);
  const receipt = sup.runStore.readSince(0, 100).records.find(r => r.kind === "tool.outcome")!;
  assert.equal(receipt.body.status, "uncertain");
  assert.deepEqual(receipt.body.digest, { name: "report", status: "timed_out" });
});

test("malformed, extra, oversized or forged helper frames yield the rolling tail, never new exit evidence", async t => {
  const host = new DummyToolExecutor();
  const frames = [Buffer.from("not json"), Buffer.concat([outputFrame, outputFrame]), Buffer.from('{"status":"ran","text":"ok","exitCode":0}\n'),
    Buffer.from('{"status":"ran","status":"ran","text":"ok"}\n'), Buffer.from('{"status":"cancelled","note":"stop"}\n'),
    Buffer.from(JSON.stringify({ status: "ran", text: "a".repeat(13000) }) + "\n"), Buffer.alloc(40_000, 65)];
  host.handler = spec => {
    if (host.specs.length % 2 === 1) {
      spec.task!.output(Buffer.from("first"), "stderr");
      spec.task!.output(Buffer.from("last"), "stdout");
      return commandExit;
    }
    spec.task!.output(frames[host.specs.length / 2 - 1]!, "stdout");
    return { ...commandExit, exitCode: 0 };
  };
  const { writer } = digestFixture(t, { backgroundLimits: { logBytes: 5 }, executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("frame");
  for (const _frame of frames) {
    const { id } = await call(w, digestCommand);
    const reply = await call(w, wait(id));
    assert.equal(reply.state, "failed");
    assert.equal(reply.exitCode, 7);
    assert.equal(reply.tail, "firstlast");
    assert.equal(reply.digest.source, "tail");
    assert.ok(reply.digest.note);
  }
});

test("without digest the reply still consists of the runner's original result", async t => {
  const { sup, writer } = digestFixture(t, {});
  const worker = await writer("plain");
  const { id } = await call(worker, { ...spawn, command: "echo output; exit 7" });
  const reply = await call(worker, wait(id));
  const native = sup.refs.resolve("background", id);
  const caller = { agentId: worker.agentId, generation: worker.generation, taskRunId: worker.taskRunId,
    grants: { tools: ["bash"], shell: true, externalTools: [], repos: [], nesting: false, maxDepth: 1, network: false, isolation: "none" as const },
    workdir: worker.init!.workdir as string, writableRoot: null, sandbox: null };
  const task = sup.toolBroker.backgroundTask(caller, native);
  assert.deepEqual(reply, { id, reason: "ended", ...task.runner.result() });
  assert.deepEqual(await call(worker, { action: "read", id }), { id, ...task.runner.read(0, 8192) });
  assert.deepEqual((await call(worker, { action: "list" })).tasks[0], { id, ...task.runner.summary() });
  assert.deepEqual(await call(worker, { action: "terminate", id }), { id, ...task.runner.result() });
});

test("the digest byte limit is enforced before the intent or command", async t => {
  const host = new DummyToolExecutor();
  const { sup, writer } = digestFixture(t, { executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("bounded");
  const digest = "./" + "λ".repeat(2047);
  assert.match((await w.call("bg_task", { ...digestCommand, digest: digest + "a" })).content, /INVALID/);
  assert.equal(host.specs.length, 0);
  assert.ok(!sup.runStore.readSince(0, 100).records.some(r => r.kind === "tool.intent"));
  const task = await call(w, { ...digestCommand, digest });
  await call(w, wait(task.id));
  assert.equal(host.specs.length, 2);
});

test("a command finishing after a sibling's unconfirmed stop cannot start its digester", async t => {
  const host = new DummyToolExecutor();
  const release = Promise.withResolvers<void>();
  host.handler = async () => {
    if (host.specs.length === 1) {
      await release.promise;
      return commandExit;
    }
    return { ...commandExit, stopConfirmed: false };
  };
  const { sup, writer } = digestFixture(t, { executors: { host, sandbox: new DummyToolExecutor() } });
  const w = await writer("siblings");
  const pending = await call(w, digestCommand);
  const sibling = await call(w, spawn);
  assert.equal((await call(w, wait(sibling.id))).state, "uncertain");
  release.resolve();
  const result = await call(w, wait(pending.id));
  assert.equal(result.exitCode, 7);
  assert.equal(host.specs.length, 2);
  const end = sup.runStore.readSince(0, 100).records.findLast(r => r.kind === "tool.outcome")!;
  assert.deepEqual(end.body.digest, { name: "report", status: "not_run" });
});

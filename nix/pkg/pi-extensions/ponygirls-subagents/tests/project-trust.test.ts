/**
 * The governing session's trust in its project, as the supervisor tells it to workers: the port is
 * read at each launch of a worker process and its value is in that launch's initialize payload.
 * The same through a real worker process: worker-trust-sdk.test.ts.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Supervisor } from "../src/supervisor.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { DummyToolExecutor } from "../src/sandbox.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { validateInitializePayload } from "../src/protocol.ts";
import { FakeWorker, bothExecutors, testGovernor, until, type FakeScript } from "./fake-worker.ts";

class RecordingWorker extends FakeWorker {
  readonly initialized: Array<Record<string, unknown>> = [];
  private readonly afterInitialize: () => void;
  constructor(script: FakeScript, afterInitialize: () => void) {
    super(script);
    this.afterInitialize = afterInitialize;
  }
  override async request(operation: string, payload: unknown, opts?: { taskRunId?: string; generation?: number }): Promise<unknown> {
    if (operation !== "initialize") return super.request(operation, payload, opts);
    this.initialized.push(payload as Record<string, unknown>);
    this.afterInitialize();
    return super.request(operation, payload, opts);
  }
}

/**
 * A supervisor on fake workers. `port`: its trust port; undefined: a supervisor without the port.
 * `scripts`: what the first, second, ... launched worker does; a worker beyond the list settles with a text.
 * `afterInitialize`: called when a worker has been sent its initialize payload, with the number of workers launched so far.
 */
async function supervised(port: (() => boolean) | undefined, scripts: FakeScript[], afterInitialize: (launched: number) => void,
  body: (sup: Supervisor, workers: RecordingWorker[]) => Promise<void>): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "subagents-project-trust-"));
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = [{ provider: "test", id: "override" }, { provider: "test", id: "reviewer" }];
  const workers: RecordingWorker[] = [];
  const sup = new Supervisor({
    rootId: "root-1", governor: testGovernor, rootDir: dir, store: new InMemoryRunStore("root-1"), policy,
    schedulerLimits: { maxRunnable: 4, maxResidentWorkers: 8, maxOpenAgents: 32 },
    executors: bothExecutors(new DummyToolExecutor()), workspace: new DummyWorkspaceManager(),
    workerFactory: () => { const worker = new RecordingWorker(scripts[workers.length] ?? "settle-text", () => afterInitialize(workers.length)); workers.push(worker); return worker; },
    ...(port === undefined ? {} : { workerProjectTrusted: port }),
  });
  try {
    await body(sup, workers);
  } finally {
    try { await sup.shutdown(); } finally { rmSync(dir, { recursive: true, force: true }); }
  }
}
const CHILD_MODEL = { provider: "test", id: "override", thinkingLevel: "high" };
/** What each launched worker was told, launch by launch: one initialize payload per worker process. */
const told = (workers: RecordingWorker[]): unknown[][] => workers.map((worker) => worker.initialized.map((payload) => payload["projectTrusted"]));

for (const [first, second] of [[true, false], [false, true]] as const) {
  test(`a new agent's worker is told what the port returns at its launch (${String(first)}); a reload after the port changed is told the new value (${String(second)})`, async () => {
    let trusted: boolean = first;
    await supervised(() => trusted, [], () => {}, async (sup, workers) => {
      const child = await sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn");
      await until(() => sup.list("governor")[0]?.taskOutcome === "succeeded", 5000, "first settlement");
      assert.deepEqual(told(workers), [[first]]);

      // A reload is a new launch: the decision is read again, not kept from the first one.
      await sup.evictWorker("governor", child.agentId);
      trusted = second;
      const next = await sup.sendMessage("governor", child.agentId, "task", "again", {}, "again");
      const wait = await sup.wait("governor", 0, 2000, [{ agentId: child.agentId, taskRunId: next.taskRunId! }], "all_settled");
      assert.equal(wait.completed, true, `reloaded task never settled (reason ${wait.reason})`);
      assert.deepEqual(told(workers), [[first], [second]]);
      assert.equal(workers[1]!.initialized[0]!["taskText"], null, "the second worker was loaded for the reload");

      // A second agent launched now is told the current value, whatever the first agent's first launch was told.
      await sup.spawn("governor", { taskName: "sibling", message: "work", profile: "reader", model: CHILD_MODEL }, "sibling");
      await until(() => workers.length === 3 && workers[2]!.initialized.length === 1, 5000, "the sibling's launch");
      assert.deepEqual(told(workers), [[first], [second], [second]]);
      for (const worker of workers) assert.equal(validateInitializePayload(worker.initialized[0]).ok, true);
    });
  });
}

for (const [first, second] of [[true, false], [false, true]] as const) {
  test(`a gate reviewer's worker is told what the port returns at its own launch (${String(second)}), not what the candidate's worker was told (${String(first)})`, async () => {
    let trusted: boolean = first;
    // The decision changes once the candidate's worker has its payload, before the reviewer's launch.
    await supervised(() => trusted, ["settle-text", "gate"], (launched) => { if (launched === 1) trusted = second; }, async (sup, workers) => {
      await sup.spawn("governor", { taskName: "gated", message: "work", profile: "reader", model: CHILD_MODEL,
        gate: { model: { provider: "test", id: "reviewer" }, thinkingLevel: "low", prompt: "Accept only correct work.", maxRounds: 3 } }, "spawn");
      await until(() => sup.list("governor")[0]?.taskOutcome === "passed", 5000, "gate pass");
      assert.deepEqual(workers.map((worker) => worker.initialized.map((payload) => `${(payload["model"] as { id: string }).id}: ${String(payload["projectTrusted"])}`)),
        [[`override: ${String(first)}`], [`reviewer: ${String(second)}`]]);
    });
  });
}

test("a supervisor without the port tells every worker false: a new agent, a reload, a gate reviewer", async () => {
  await supervised(undefined, ["settle-text", "settle-text", "settle-text", "gate"], () => {}, async (sup, workers) => {
    const child = await sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn");
    await until(() => sup.list("governor")[0]?.taskOutcome === "succeeded", 5000, "first settlement");
    await sup.evictWorker("governor", child.agentId);
    const next = await sup.sendMessage("governor", child.agentId, "task", "again", {}, "again");
    const wait = await sup.wait("governor", 0, 2000, [{ agentId: child.agentId, taskRunId: next.taskRunId! }], "all_settled");
    assert.equal(wait.completed, true, `reloaded task never settled (reason ${wait.reason})`);
    const gated = await sup.spawn("governor", { taskName: "gated", message: "work", profile: "reader", model: CHILD_MODEL,
      gate: { model: { provider: "test", id: "reviewer" }, thinkingLevel: "low", prompt: "Accept only correct work.", maxRounds: 3 } }, "gated");
    await until(() => sup.list("governor").find((agent) => agent.id === gated.agentId)?.taskOutcome === "passed", 5000, "gate pass");
    // No decision is not trust, and it is said in the payload, not left out of it.
    assert.deepEqual(told(workers), [[false], [false], [false], [false]]);
    assert.deepEqual(workers.map((worker) => (worker.initialized[0]!["model"] as { id: string }).id), ["override", "override", "override", "reviewer"]);
  });
});

test("a port that throws fails the start with its text: the task ends failed and no worker is made", async () => {
  const fault = "the governing session's decision cannot be read: the binding was revoked";
  await supervised(() => { throw new Error(fault); }, [], () => {}, async (sup, workers) => {
    // A fault is not a decision: the worker is not started as if the port had said false, or true.
    await assert.rejects(() => sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn"), (error: Error) => error.message === fault);
    const child = sup.list("governor")[0]!;
    assert.equal(sup.list("governor").length, 1);
    assert.equal(child.taskOutcome, "failed");
    const result = sup.read("governor", child.id, "result", 0, 10, null).result;
    assert.deepEqual([result?.outcome, result?.detail], ["failed", fault]);
    assert.equal(workers.length, 0, "no worker process was made");
    const capacity = sup.admissionScheduler.snapshot();
    assert.deepEqual([capacity.runnable, capacity.resident], [0, 0], JSON.stringify(capacity));
  });
});

test("a port that returns something else than a boolean fails the start before a worker is made", async () => {
  for (const returned of ["yes", undefined, null, 1]) {
    await supervised((() => returned) as unknown as () => boolean, [], () => {}, async (sup, workers) => {
      const refusal = /initialize\.projectTrusted must be a boolean/;
      await assert.rejects(() => sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn"), refusal);
      const child = sup.list("governor")[0]!;
      assert.equal(child.taskOutcome, "failed");
      assert.match(sup.read("governor", child.id, "result", 0, 10, null).result?.detail ?? "", refusal);
      assert.equal(workers.length, 0, `no worker process was made for ${String(returned)}`);
    });
  }
});

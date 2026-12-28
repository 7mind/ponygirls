import assert from "node:assert/strict";
import test from "node:test";
import { InMemoryRunStore } from "../src/store.ts";
import { MAX_RECORDED_TASKS, RunTaskSummaries } from "../src/run-tasks.ts";
import { join } from "node:path";
import { MAX_SCOPE_PATTERNS, MAX_SCOPE_PATTERN_BYTES } from "../src/scope.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { mkSup } from "./ctl-worker.ts";
import { TEST_GOVERNOR_CWD } from "./fake-worker.ts";

const writer = { profile: "writer", taskName: "write", message: "work", isolation: "none" } as const;

test("scope rejects invalid patterns, readers and non-Git writers before reserving an identity", async t => {
  const workspace = new DummyWorkspaceManager();
  const { sup } = mkSup({ workspace });
  t.after(() => sup.shutdown());
  await assert.rejects(sup.spawn("governor", { ...writer, scope: [] }, "scope"), /INVALID/);
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "c0" };
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", scope: [] }, "scope"), /INVALID/);
  for (const scope of [null, "x", [1], [""], ["/x"], ["C:\\bad"], ["dir/../x"], ["x\0y"], ["[z-a]"],
    Array(MAX_SCOPE_PATTERNS + 1).fill("*"), ["é".repeat(MAX_SCOPE_PATTERN_BYTES)]]) {
    await assert.rejects(sup.spawn("governor", { ...writer, scope: scope as string[] }, "scope"), /INVALID/);
  }
  assert.deepEqual(sup.list("governor"), []);
  await sup.spawn("governor", { ...writer, scope: [] }, "scope");
  await assert.rejects(sup.spawn("governor", writer, "scope"), /DUPLICATE_REQUEST/);
});

test("nested spawn snapshots scope rather than dropping it or taking a mutable reference", async t => {
  const workspace = new DummyWorkspaceManager();
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "c0" };
  const { sup, byAgent } = mkSup({ workspace, policy: p => { p.nesting = true; p.maxDepth = 2; } });
  t.after(() => sup.shutdown());
  const parent = await sup.spawn("governor", writer, "parent");
  const scope = ["src/**"];
  const result = await byAgent(parent.agentId)[0]!.call("spawn_agent", { task_name: "nested", profile: "writer", message: "go", isolation: "none", scope });
  assert.equal(result.isError, false, result.content);
  scope.push("*");
  const spawns = sup.runStore.readSince(0, 100).records.filter(r => r.kind === "agent.spawned");
  assert.equal(Object.hasOwn(spawns[0]!.body, "scope"), false);
  assert.deepEqual(spawns[1]!.body.scope, ["src/**"]);
});


test("run summaries retain repair generations, count failures beyond the cap and flag missing outcomes", () => {
  const store = new InMemoryRunStore("run");
  const summaries = new RunTaskSummaries();
  const intent = (operationId: string, generation: number, taskRunId: string) => {
    summaries.record(store.append("tool.intent", { taskRunId, generation, operationId, tool: "bg_task", backgroundId: operationId, label: "test" }));
  };
  intent("unconfirmed", 1, "lost");
  for (let i = 0; i <= MAX_RECORDED_TASKS; i++) {
    const operationId = String(i);
    intent(operationId, i + 1, "repaired");
    const failed = i === MAX_RECORDED_TASKS;
    summaries.record(store.append("tool.outcome", { operationId, backgroundId: operationId, state: failed ? "failed" : "completed", exitCode: failed ? 1 : 0, durationMs: i }));
  }
  const repaired = summaries.take("repaired")!;
  assert.equal(repaired.tasks.length, MAX_RECORDED_TASKS);
  assert.equal(repaired.tasksOmitted, 1);
  assert.equal(repaired.tasksFailed, 1);
  const lost = summaries.take("lost")!;
  assert.equal(lost.tasksIncomplete, true);
  assert.equal(lost.tasksFailed, null);
  assert.equal(lost.tasks[0]!.state, "uncertain");
});

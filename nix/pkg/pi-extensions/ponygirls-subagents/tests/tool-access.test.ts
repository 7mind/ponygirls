import assert from "node:assert/strict";
import { rmSync } from "node:fs";
import test, { type TestContext } from "node:test";
import { InMemoryRunStore } from "../src/store.ts";
import { gateSpec, mkSup } from "./ctl-worker.ts";
import { until } from "./fake-worker.ts";

const SEARCH = "mcp__docs__search";
const UPDATE = "mcp__docs__update";
const TOOLS = [SEARCH, UPDATE, "manage_gate"];

function fixture(t: TestContext, maxRunnable: number) {
  const search = { name: SEARCH, description: "Search fixtures", parameters: { type: "object" }, execute: async () => ({ content: [], details: {} }) };
  const update = { ...search, name: UPDATE };
  let handles = [search, update];
  const { sup, byAgent, dir } = mkSup({
    limits: { maxRunnable },
    policy: (p) => { p.defaultToolSets = ["all"]; p.allowedTools = [SEARCH]; p.nesting = true; p.maxDepth = 2; },
    governingRegistry: () => ({ isActive: () => true, listHandles: () => handles, getHandle: (name) => handles.find((h) => h.name === name), baseCtx: () => ({}) }),
  });
  t.after(async () => {
    await sup.shutdown();
    rmSync(dir, { recursive: true, force: true });
  });
  return {
    sup, byAgent,
    inspect: (id: string, tools: readonly string[] = TOOLS) => sup.inspectTools(id, tools),
    connect: (connected: boolean) => { handles = connected ? [search, update] : []; },
  };
}

test("tool inspection distinguishes a grant from the acknowledged worker loadout and from live revocation", async (t) => {
  const { sup, byAgent, inspect, connect } = fixture(t, 1);
  const writer = await sup.spawn("governor", { taskName: "writer", message: "fixture", profile: "writer", isolation: "none", shell: true }, "writer");
  const queued = await sup.spawn("governor", { taskName: "queued", message: "fixture", profile: "reader" }, "queued");
  const enabled = (id: string) => inspect(id).entries.filter((tool) => tool.enabled).map((tool) => tool.name);
  assert.equal(inspect(queued.agentId).basis, "configured");
  assert.equal(byAgent(queued.agentId).length, 0);
  assert.ok(enabled(queued.agentId).includes(SEARCH));
  assert.equal(inspect(writer.agentId).basis, "worker");
  assert.deepEqual(enabled(writer.agentId), byAgent(writer.agentId)[0]!.initTools);
  for (const name of ["read", "write", "edit", "bash", "spawn_agent", SEARCH]) assert.ok(enabled(writer.agentId).includes(name), name);
  assert.deepEqual(inspect(writer.agentId).entries.find((tool) => tool.name === UPDATE), { name: UPDATE, enabled: false, reason: "Not granted" });
  assert.equal(inspect(writer.agentId).entries.find((tool) => tool.name === "manage_gate")?.enabled, false);

  connect(false);
  assert.deepEqual(inspect(writer.agentId, []).entries.find((tool) => tool.name === SEARCH), { name: SEARCH, enabled: false, reason: "External tool no longer callable in the governing session" });
  byAgent(writer.agentId)[0]!.settle();
  await until(() => sup.list("user").some((v) => v.id === queued.agentId && v.observed === "running"), 5000, "queued agent started");
  assert.ok(!byAgent(queued.agentId)[0]!.initTools.includes(SEARCH));
  connect(true);
  assert.ok(enabled(writer.agentId).includes(SEARCH), "reconnect made the resident writer's existing proxy usable again");
  assert.deepEqual(inspect(queued.agentId).entries.find((tool) => tool.name === SEARCH), { name: SEARCH, enabled: false, reason: "Not in this worker's loadout" });
  assert.equal(inspect(queued.agentId).entries.find((tool) => tool.name === "bash")?.enabled, false);

  await sup.close("user", writer.agentId, "close-writer");
  assert.equal(inspect(writer.agentId).basis, "closed");
  assert.ok(enabled(writer.agentId).length === 0);
});

test("configured tool access follows the new policy of a reattached supervisor", async (t) => {
  const store = new InMemoryRunStore("root-1");
  const { dir, sup, byAgent } = mkSup({ store, policy: (p) => { p.nesting = true; p.maxDepth = 2; } });
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const reader = await sup.spawn("governor", { taskName: "retained", message: "fixture", profile: "reader" }, "initial");
  assert.ok(byAgent(reader.agentId)[0]!.initTools.includes("spawn_agent"));
  byAgent(reader.agentId)[0]!.settle();
  await until(() => sup.list("user").some((v) => v.id === reader.agentId && v.taskOutcome === "succeeded"), 5000, "initial task settled");
  await sup.shutdown();

  const reattached = mkSup({ store, dir });
  try {
    const tools = reattached.sup.inspectTools(reader.agentId, []);
    assert.equal(tools.basis, "configured");
    const enabled = tools.entries.filter((tool) => tool.enabled).map((tool) => tool.name);
    for (const name of ["spawn_agent", "interrupt_agent", "close_agent"]) assert.ok(!enabled.includes(name), name);
    await reattached.sup.sendMessage("governor", reader.agentId, "task", "fixture again", {}, "reuse");
    await until(() => reattached.sup.list("user").some((v) => v.id === reader.agentId && v.observed === "running"), 5000, "new worker started");
    assert.deepEqual(enabled, reattached.byAgent(reader.agentId)[0]!.initTools);
  } finally {
    await reattached.sup.shutdown();
  }
});

test("tool inspection shows sandbox, nesting and review restrictions on individual agents", async (t) => {
  const { sup, byAgent, inspect } = fixture(t, 4);
  const parent = await sup.spawn("governor", { taskName: "parent", message: "fixture", profile: "reader", gate: gateSpec() }, "parent");
  const nested = await sup.spawn(parent.agentId, { taskName: "nested", message: "fixture", profile: "reader", isolation: "sandbox" }, "nested");
  const nestedTools = inspect(nested.agentId).entries;
  assert.deepEqual(nestedTools.filter((tool) => tool.enabled).map((tool) => tool.name), byAgent(nested.agentId)[0]!.initTools);
  assert.equal(nestedTools.find((tool) => tool.name === SEARCH)?.enabled, false);
  assert.equal(nestedTools.find((tool) => tool.name === "spawn_agent")?.enabled, false);
  assert.equal(nestedTools.find((tool) => tool.name === "submit_gate_decision")?.enabled, false);

  byAgent(nested.agentId)[0]!.settle();
  byAgent(parent.agentId)[0]!.settle();
  const reviewerId = sup.gateController.inspect(parent.taskRunId)?.reviewerId;
  assert.ok(reviewerId);
  await until(() => sup.list("user").some((v) => v.id === reviewerId && v.observed === "running"), 5000, "reviewer started");
  const reviewer = inspect(reviewerId);
  assert.equal(reviewer.basis, "worker");
  assert.deepEqual(reviewer.entries.filter((tool) => tool.enabled).map((tool) => tool.name), ["read", "grep", "find", "ls", "submit_gate_decision"]);
  assert.equal(reviewer.entries.find((tool) => tool.name === SEARCH)?.enabled, false);
  assert.equal(reviewer.entries.find((tool) => tool.name === "send_message")?.enabled, false);
});

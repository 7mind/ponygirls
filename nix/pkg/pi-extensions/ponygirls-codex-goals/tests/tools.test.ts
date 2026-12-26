import assert from "node:assert/strict";
import test from "node:test";

import { handleCreateGoal, handleGetGoal, handleUpdateGoal } from "../src/tools.ts";
import { InMemoryGoalStore } from "../src/store.ts";
import type { SessionId } from "../src/goal.ts";
import { goalRefs } from "./fixtures.ts";

const clocks = { nowIso: () => "2026-10-05T00:00:00.000Z" };

function freshStore(id = "s1") {
  return { store: new InMemoryGoalStore(id as SessionId), ids: goalRefs(id).ids };
}

test("ordinary get with no goal creates nothing", () => {
  const { store, ids } = freshStore();
  const env = store.load();
  assert.equal(env.ok, true);
  const out = handleGetGoal((env as { ok: true; value: never }).value as never, ids);
  assert.match(out.content, /No current goal/);
  assert.equal(out.isError, false);
  // Store untouched.
  const after = store.load();
  assert.equal((after as { ok: true; value: { goal: null } }).value.goal, null);
});

test("model cannot resume or edit through update_goal", () => {
  const { store, ids } = freshStore("s2");
  let env = (store.load() as { ok: true; value: never }).value as never;
  const created = handleCreateGoal(store, env, { objective: "do x" }, clocks, 0, ids);
  assert.equal(created.isError, false);
  env = (store.load() as { ok: true; value: never }).value as never;
  const bad = handleUpdateGoal(store, env, { status: "active" }, clocks, ids);
  assert.equal(bad.isError, true);
  const resume = handleUpdateGoal(store, env, { status: "resume" }, clocks, ids);
  assert.equal(resume.isError, true);
});

test("create refuses unfinished including budget_limited; completion reports consumption", () => {
  const { store, ids } = freshStore("s3");
  let env = (store.load() as { ok: true; value: never }).value as never;
  const created = handleCreateGoal(store, env, { objective: "first", token_budget: 100 }, clocks, 0, ids);
  assert.equal(created.isError, false);
  env = (store.load() as { ok: true; value: never }).value as never;
  const rejected = handleCreateGoal(store, env, { objective: "second" }, clocks, 0, ids);
  assert.equal(rejected.isError, true);
  const current = handleGetGoal(env, ids);
  // Complete the budgeted goal: final consumption report.
  const done = handleUpdateGoal(store, env, { status: "complete" }, clocks, ids);
  const native = created.state!.id;
  const reference = created.structuredContent.id as string;
  assert.match(reference, /^\d+$/);
  assert.equal(ids.resolve("goal", reference), native);
  assert.equal(rejected.structuredContent.id, reference);
  for (const result of [created, current, done]) {
    assert.equal(result.structuredContent.id, reference);
    assert.equal(result.state!.id, native);
    assert.match(result.content, new RegExp(`\\b${reference}\\b`));
    assert.ok(!result.content.includes(native));
  }
  assert.equal(done.isError, false);
  assert.match(done.content, /Final consumption/);
  assert.match(done.content, /visible follow-up/);
  // After complete, creation is allowed (replacement).
  env = (store.load() as { ok: true; value: never }).value as never;
  const next = handleCreateGoal(store, env, { objective: "next" }, clocks, 0, ids);
  assert.equal(next.isError, false);
  assert.notEqual(next.structuredContent.id, reference);
});

test("completion on a fresh goal with no work is allowed by code; the audit stays a model instruction", () => {
  // Deliberate non-enforcement: no independent verifier inspects artifacts,
  // so a vacuous objective can complete vacuously. The completion audit lives
  // in the instruction text (acceptance-criteria steering), and recovery is a
  // new goal. This test pins the boundary so future changes do not silently
  // add an auditor, a confirmation gate, or evidence requirements here.
  const { store, ids } = freshStore("s5");
  let env = (store.load() as { ok: true; value: never }).value as never;
  assert.equal(handleCreateGoal(store, env, { objective: "do something" }, clocks, 0, ids).isError, false);
  env = (store.load() as { ok: true; value: never }).value as never;
  const done = handleUpdateGoal(store, env, { status: "complete" }, clocks, ids);
  assert.equal(done.isError, false);
  assert.equal(done.state!.status, "complete");
  assert.equal(done.state!.tokensUsed, 0);
});

test("reference allocation failure cannot leave an unreported goal creation or completion", () => {
  const { store, ids } = freshStore();
  const offline = { ...ids, short() { throw new Error("offline"); } };
  const initial = store.load();
  assert.ok(initial.ok);
  assert.throws(() => handleCreateGoal(store, initial.value, { objective: "task" }, clocks, 0, offline));
  assert.deepEqual(store.load(), initial);
  assert.equal(handleCreateGoal(store, initial.value, { objective: "task" }, clocks, 0, ids).isError, false);
  const active = store.load();
  assert.ok(active.ok);
  assert.throws(() => handleUpdateGoal(store, active.value, { status: "complete" }, clocks, offline));
  assert.deepEqual(store.load(), active);
});

test("invalid objective and budget are domain errors, state unchanged", () => {
  const { store, ids } = freshStore("s4");
  let env = (store.load() as { ok: true; value: never }).value as never;
  assert.equal(handleCreateGoal(store, env, { objective: "   " }, clocks, 0, ids).isError, true);
  assert.equal(handleCreateGoal(store, env, { objective: "x", token_budget: -1 }, clocks, 0, ids).isError, true);
  const after = store.load() as { ok: true; value: { goal: null; revision: number } };
  assert.equal(after.value.goal, null);
  assert.equal(after.value.revision, 0);
});

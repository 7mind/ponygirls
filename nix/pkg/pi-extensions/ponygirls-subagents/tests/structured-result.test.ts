import assert from "node:assert/strict";
import test from "node:test";
import { Type, type TSchema } from "typebox";
import { err } from "../src/errors.ts";
import { InMemoryRunStore, type JournalKind } from "../src/store.ts";
import { MAX_STATEMENT_BYTES } from "../src/structured-result.ts";
import type { Supervisor } from "../src/supervisor.ts";
import { nativeToolDefinition } from "../src/worker.ts";
import { mkSup, terminals } from "./ctl-worker.ts";
import { until } from "./fake-worker.ts";

const reader = { taskName: "inspect", profile: "reader", message: "work" } as const;
const recording = { ...reader, result: "record" } as const;
const first = { ready: false, open: [{ kind: "blocker", text: "awaiting access" }], notes: "partial" };
const done = { ready: true, open: [] };

function submissions(sup: Supervisor) {
  return sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "task.statement").map(r => r.body);
}

test("only spawn enables submission, including nested spawn; unrequested calls and task overrides have no effect", async t => {
  const { sup, byAgent } = mkSup({ policy: p => { p.nesting = true; p.maxDepth = 2; } });
  t.after(() => sup.shutdown());
  await assert.rejects(sup.spawn("governor", { ...reader, result: "text" as "record" }, "spawn"), /INVALID/);
  const run = await sup.spawn("governor", reader, "spawn");
  const parent = byAgent(run.agentId)[0]!;
  assert.ok(!parent.initTools.includes("submit_result"));
  const seq = sup.runStore.durableSeq();
  assert.equal((await parent.call("submit_result", done)).isError, true);
  assert.equal(sup.runStore.durableSeq(), seq);
  const nested = await parent.call("spawn_agent", { task_name: "nested", profile: "reader", message: "work", result: "record" });
  assert.equal(nested.isError, false, nested.content);
  const target = JSON.parse(nested.content).agentId;
  const child = byAgent(target)[0]!;
  assert.ok(child.initTools.includes("submit_result"));
  const spawns = sup.runStore.readSince(0, 100).records.filter(r => r.kind === "agent.spawned");
  assert.ok(!Object.hasOwn(spawns[0]!.body, "result"));
  assert.equal(spawns[1]!.body.result, "record");
  assert.equal((await parent.call("send_message", { target, mode: "task", message: "again", result: "record" })).isError, true);
  const own = child.taskRunId;
  child.taskRunId = run.taskRunId;
  assert.equal((await child.call("submit_result", done)).isError, true);
  child.taskRunId = own;
  assert.deepEqual(submissions(sup), []);
  assert.equal((await child.call("submit_result", done)).isError, false);
  child.settle();
  await until(() => terminals(sup, own).length > 0);
  assert.equal((await child.call("submit_result", first)).isError, true);
  assert.deepEqual(submissions(sup), [{ agentId: child.agentId, taskRunId: own, generation: 1, statement: done }]);
});

function atLimit() {
  const open = Array.from({ length: 16 }, () => ({ kind: "unverified", text: "a".repeat(450) }));
  const value = { ready: false, open, notes: "" };
  value.notes = "x".repeat(MAX_STATEMENT_BYTES - Buffer.byteLength(JSON.stringify(value)));
  return value;
}

test("strict raw and control validation give a reason and preserve earlier submissions; exact limits and retries work", async t => {
  const { sup, workers } = mkSup({});
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", recording, "spawn");
  const w = workers[0]!;
  const prepare = nativeToolDefinition<TSchema>(Type, { isolation: "none" }, "submit_result").prepareArguments!;
  const submit = (value: Record<string, unknown>) => w.call("submit_result", value);
  const value = atLimit();
  assert.equal((await submit(value)).isError, false);
  const malformed: [Record<string, unknown>, RegExp][] = [
    [{ open: [] }, /ready.*boolean/], [{ ...done, ready: "true" }, /ready.*boolean/],
    [{ ready: true }, /open.*array/], [{ ...done, open: {} }, /open.*array/],
    [{ ...done, target: "other" }, /unknown.*target/], [{ ...done, notes: null }, /notes.*string/],
    [{ ...done, open: [null] }, /open\[0\].*object/], [{ ...done, open: [[]] }, /open\[0\].*object/],
    [{ ...done, open: [{ kind: "other", text: "" }] }, /kind/], [{ ...done, open: [{ text: "" }] }, /kind/],
    [{ ...done, open: [{ kind: "blocker", text: 3 }] }, /text.*string/], [{ ...done, open: [{ kind: "question" }] }, /text.*string/],
    [{ ...done, open: [{ kind: "question", text: "", extra: false }] }, /unknown.*extra/],
    [{ ...done, open: [...value.open, ...first.open] }, /open.*16/],
    [{ ...done, open: [{ kind: "question", text: "x".repeat(501) }] }, /text.*500/],
    [{ ...done, notes: "x".repeat(2001) }, /notes.*2000/],
    [{ ...value, notes: value.notes + "é" }, /8002.*8000/],
  ];
  for (const [bad, why] of malformed) {
    assert.throws(() => prepare(bad), why);
    const reply = await submit(bad);
    assert.equal(reply.isError, true);
    assert.match(reply.content, why);
  }
  assert.deepEqual(submissions(sup), [{ agentId: run.agentId, taskRunId: run.taskRunId, generation: 1, statement: value }]);
  const retry = { ready: true, open: [{ kind: "deviation", text: "🐈".repeat(500) }, { kind: "question", text: "" }], notes: "a".repeat(2000) };
  assert.deepEqual(prepare(retry), retry);
  assert.equal((await submit(retry)).isError, false);
  assert.deepEqual(submissions(sup).at(-1)!.statement, retry);
});

class RefusingStore extends InMemoryRunStore {
  refuse = false;
  override append(kind: JournalKind, body: Record<string, unknown>) {
    if (this.refuse && kind === "task.statement") throw err("STORE_FAILED", "no space");
    return super.append(kind, body);
  }
}

test("failed statement append is reported and cannot replace the accepted record", async t => {
  const store = new RefusingStore("root-1");
  const { sup, workers } = mkSup({ store });
  t.after(() => sup.shutdown());
  await sup.spawn("governor", recording, "spawn");
  const w = workers[0]!;
  assert.equal((await w.call("submit_result", first)).isError, false);
  store.refuse = true;
  const reply = await w.call("submit_result", done);
  assert.equal(reply.isError, true);
  assert.match(reply.content, /STORE_FAILED.*no space/);
  assert.deepEqual(submissions(sup).map(b => b.statement), [first]);
});

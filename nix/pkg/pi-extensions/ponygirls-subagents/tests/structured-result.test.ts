import assert from "node:assert/strict";
import test from "node:test";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import { Type, type TSchema } from "typebox";
import { err } from "../src/errors.ts";
import { FileRunStore, InMemoryRunStore, type JournalKind } from "../src/store.ts";
import { MAX_STATEMENT_BYTES } from "../src/structured-result.ts";
import { TOOL_RESULT_MAX, type Supervisor } from "../src/supervisor.ts";
import { nativeToolDefinition } from "../src/worker.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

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
  assert.ok(!Object.hasOwn(sup.list("governor")[0]!, "agentStatement"));
  for (const view of ["status", "result"] as const) {
    assert.ok(!Object.hasOwn(sup.refs.read(sup, "governor", { target: run.agentId, view }).status, "agentStatement"));
  }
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

test("interrupt acceptance fences submission before the worker stops", async t => {
  const { sup, workers } = mkSup({});
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", recording, "spawn");
  const w = workers[0]!;
  w.settleOnInterrupt = false;
  await sup.interrupt("governor", run.agentId, "interrupt");
  assert.deepEqual(terminals(sup, run.taskRunId), []);
  assert.equal((await w.call("submit_result", done)).isError, true);
  assert.deepEqual(submissions(sup), []);
  w.settle("interrupted");
});

test("quarantine alone fences submission from an otherwise live worker", async t => {
  const { sup, workers } = mkSup({});
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", recording, "spawn");
  // Normal quarantine also retires the execution. Isolate this fence without triggering settlement.
  const { agents } = sup as unknown as { agents: Map<string, { quarantined: string | null }> };
  agents.get(run.agentId)!.quarantined = "unconfirmed stop";
  assert.equal((await workers[0]!.call("submit_result", done)).isError, true);
  assert.deepEqual(submissions(sup), []);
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
  assert.deepEqual(sup.list("governor")[0]!.agentStatement, { ready: false, openCount: 1 });
});

test("accepted statements replace earlier ones in status, list and paged result without cutting text", async t => {
  const { sup, workers } = mkSup({});
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...recording, resultLimit: 50000 }, "spawn");
  const w = workers[0]!;
  const read = (view: "status" | "result", offset: number) => sup.refs.read(sup, "governor", { target: run.agentId, view, offset });
  const taskRunId = sup.refs.short("run", run.taskRunId);
  assert.equal((await w.call("submit_result", first)).isError, false);
  assert.deepEqual(read("status", 0).status.agentStatement, { taskRunId, generation: 1, ...first });
  const full = atLimit();
  assert.equal((await w.call("submit_result", full)).isError, false);
  assert.deepEqual(read("status", 0).status.agentStatement, { taskRunId, generation: 1, ...full });
  assert.deepEqual(sup.refs.list(sup.listWithCapacity("governor")).agents[0]!.agentStatement, { ready: false, openCount: 16 });
  const text = "\"\nabc".repeat(8000);
  w.settle("succeeded", text);
  await until(() => terminals(sup, run.taskRunId).length > 0);
  assert.deepEqual(terminals(sup, run.taskRunId), ["succeeded"]);
  let offset: number | null = 0;
  let whole = "";
  while (offset !== null) {
    const reply = read("result", offset);
    assert.ok(JSON.stringify(reply).length <= TOOL_RESULT_MAX);
    assert.deepEqual(reply.status.agentStatement, { taskRunId, generation: 1, ...(offset === 0 ? full : { ready: false, openCount: 16 }) });
    assert.equal(reply.result!.offset, whole.length);
    whole += reply.result!.text;
    offset = reply.result!.nextOffset;
  }
  assert.equal(whole, text);
});

test("an older spawn without a result setting remains unrequested on replay and worker reload", async t => {
  const store = new InMemoryRunStore("root-1");
  const h = mkSup({ store });
  const run = await h.sup.spawn("governor", reader, "old");
  h.workers[0]!.settle();
  await until(() => h.sup.quiescent(run.agentId));
  await h.sup.shutdown();
  const { sup, workers } = mkSup({ store });
  t.after(() => sup.shutdown());
  const reply = sup.read("governor", run.agentId, "result", 0, 1, null);
  assert.ok(!Object.hasOwn(reply.status, "agentStatement"));
  assert.equal(reply.result!.text, "done");
  await sup.sendMessage("governor", run.agentId, "task", "continue", {}, "followup");
  assert.ok(!workers[0]!.initTools.includes("submit_result"));
  assert.equal((await workers[0]!.call("submit_result", first)).isError, true);
  assert.deepEqual(submissions(sup), []);
});

test("reload and reuse keep statements paired with their own text, including historical reads and a missing submission", async t => {
  const dir = testDir("statements-");
  const reopen = () => mkSup({ dir, store: new FileRunStore(dir, "root-1") });
  let h = reopen();
  t.after(() => h.sup.shutdown());
  const a = await h.sup.spawn("governor", recording, "A");
  const read = (view: "result" | "status", id: string | null) => h.sup.read("governor", a.agentId, view, 0, 1, id);
  const recordA = { taskRunId: a.taskRunId, generation: 1, ...first };
  const w = h.workers[0]!;
  await w.call("submit_result", first);
  w.settle("succeeded", "A text");
  await until(() => h.sup.quiescent(a.agentId));
  await h.sup.shutdown();
  h = reopen();
  assert.deepEqual(read("status", null).status.agentStatement, recordA);
  const b = await h.sup.sendMessage("governor", a.agentId, "task", "second", {}, "B");
  const reloaded = h.workers[0]!;
  assert.ok(reloaded.initTools.includes("submit_result"));
  assert.deepEqual(read("status", null).status.agentStatement, { taskRunId: b.taskRunId, state: "pending" });
  assert.deepEqual(h.sup.list("governor")[0]!.agentStatement, { state: "pending" });
  const old = read("result", null);
  assert.equal(old.result!.text, "A text");
  assert.deepEqual(old.status.agentStatement, recordA);
  assert.deepEqual(read("result", b.taskRunId).status.agentStatement, { taskRunId: b.taskRunId, state: "pending" });
  reloaded.settle();
  await until(() => h.sup.quiescent(a.agentId));
  assert.deepEqual(terminals(h.sup, b.taskRunId!), ["succeeded"]);
  assert.deepEqual(h.sup.list("governor")[0]!.agentStatement, { state: "missing" });
  const missing = { taskRunId: b.taskRunId, state: "missing" };
  for (const view of ["status", "result"] as const) assert.deepEqual(read(view, null).status.agentStatement, missing);
  const c = await h.sup.sendMessage("governor", a.agentId, "task", "third", {}, "C");
  assert.equal((await reloaded.call("submit_result", done)).isError, false);
  reloaded.settle();
  await until(() => h.sup.quiescent(a.agentId));
  await h.sup.shutdown();
  h = reopen();
  for (const view of ["status", "result"] as const) {
    assert.deepEqual(read(view, null).status.agentStatement, { taskRunId: c.taskRunId, generation: 3, ...done });
    assert.deepEqual(read(view, a.taskRunId).status.agentStatement, recordA);
    assert.deepEqual(read(view, b.taskRunId).status.agentStatement, missing);
  }
});

test("reviewers cannot submit and repairs replace the candidate statement only on submission, without deciding the gate", async t => {
  const repo = testDir("statement-gate-");
  const git = (...args: string[]) => execFileSync("git", args, { cwd: repo, timeout: 5000 });
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "--allow-empty", "-qm", "base");
  const dir = testDir("statement-journal-");
  const reopen = () => mkSup({ dir, store: new FileRunStore(dir, "root-1"), workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  let { sup, byAgent } = reopen();
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...recording, profile: "writer", isolation: "none", gate: gateSpec() }, "gate");
  const main = byAgent(run.agentId)[0]!;
  const reviewer = sup.gateController.inspect(run.taskRunId)!.reviewerId!;
  const status = () => sup.read("governor", run.agentId, "status", 0, 1, null).status.agentStatement;
  const candidate = { taskRunId: run.taskRunId, generation: 1, ...done };
  assert.ok(main.initTools.includes("submit_result"));
  assert.equal((await main.call("submit_result", done)).isError, false);
  main.settle();
  await until(() => !!byAgent(reviewer)[0]?.init);
  const review = byAgent(reviewer)[0]!;
  assert.ok(!review.initTools.includes("submit_result"));
  assert.equal((await review.call("submit_result", first)).isError, true);
  assert.deepEqual(status(), candidate);
  await review.decide(revise("candidate-1"));
  await until(() => main.generation === 2);
  assert.deepEqual(status(), candidate);
  main.generation = 1;
  assert.equal((await main.call("submit_result", first)).isError, true);
  main.generation = 2;
  assert.equal((await main.call("submit_result", first)).isError, false);
  const repair = { taskRunId: run.taskRunId, generation: 2, ...first };
  assert.deepEqual(status(), repair);
  writeFileSync(join(repo, "repair"), "changed");
  main.settle();
  await until(() => !!byAgent(reviewer)[1]?.init);
  await byAgent(reviewer)[1]!.decide(approve("candidate-2"));
  await until(() => terminals(sup, run.taskRunId).length > 0);
  assert.deepEqual(terminals(sup, run.taskRunId), ["passed"]);
  assert.deepEqual(sup.read("governor", run.agentId, "result", 0, 1, null).status.agentStatement, repair);
  const linked = await sup.manageGate("governor", { kind: "retry_review", taskRunId: run.taskRunId, candidateId: "candidate-2", gate: { ...gateSpec(), prompt: "other" } }, "retry");
  const checkLinked = () => {
    assert.deepEqual(status(), { taskRunId: linked.taskRunId, state: "pending" });
    for (const view of ["status", "result"] as const) {
      assert.deepEqual(sup.read("governor", run.agentId, view, 0, 1, run.taskRunId).status.agentStatement, repair);
    }
  };
  checkLinked();
  await sup.shutdown();
  sup = reopen().sup;
  checkLinked();
});

test("long metadata keeps status, result and list JSON readable, dropping facts before statement summaries", async t => {
  const h = mkSup({});
  const run = await h.sup.spawn("governor", recording, "spawn");
  const w = h.workers[0]!;
  await w.call("submit_result", atLimit());
  w.settle("succeeded", "answer");
  await until(() => h.sup.quiescent(run.agentId));
  await h.sup.shutdown();
  const store = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.sup.runStore.readSince(0, 100).records) {
    if (kind === "agent.spawned") store.append(kind, { ...body, allocation: { ...(body.allocation as object), workdir: "x".repeat(18000) } });
    else store.append(kind, body);
  }
  const { sup } = mkSup({ store });
  t.after(() => sup.shutdown());
  const summary = { ready: false, openCount: 16 };
  for (const view of ["result", "status"] as const) {
    const reply = sup.refs.read(sup, "governor", { target: run.agentId, view });
    assert.ok(JSON.stringify(reply).length <= TOOL_RESULT_MAX);
    assert.deepEqual(reply.status.agentStatement, { taskRunId: sup.refs.short("run", run.taskRunId), generation: 1, ...summary, omittedForSize: true });
    if (view === "result") assert.equal(reply.result!.text, "answer");
  }
  const list = sup.listWithCapacity("governor");
  const agent = list.agents[0]!;
  agent.workdir += "x".repeat(TOOL_RESULT_MAX - JSON.stringify(sup.refs.list(list)).length);
  agent.lastFacts = { tasksFailed: 2 };
  const reply = sup.refs.list(list);
  assert.equal(JSON.stringify(reply).length, TOOL_RESULT_MAX);
  assert.equal(reply.agents[0]!.lastFacts, undefined);
  assert.deepEqual(reply.agents[0]!.agentStatement, summary);
  agent.workdir += "x";
  const tighter = sup.refs.list(list);
  assert.ok(JSON.stringify(tighter).length <= TOOL_RESULT_MAX);
  assert.equal(tighter.agents[0]!.agentStatement, undefined);
});

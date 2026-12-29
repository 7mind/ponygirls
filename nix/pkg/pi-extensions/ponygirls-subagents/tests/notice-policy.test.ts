import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { setImmediate as drain } from "node:timers/promises";
import { NoticeDelivery, type NoticeMessage, type NoticeSink } from "../src/notice-delivery.ts";
import { parseNotices } from "../src/render.ts";
import { FileRunStore, InMemoryRunStore, type JournalKind } from "../src/store.ts";
import type { SpawnParams, SpawnResult } from "../src/supervisor.ts";
import type { Notify } from "../src/types.ts";
import { approve, blocked, CtlWorker, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testDir } from "./test-dirs.ts";

class Sink implements NoticeSink {
  readonly messages: NoticeMessage[] = [];
  readonly errors: unknown[] = [];
  rejectPage = 0;
  submit(message: NoticeMessage): void {
    if (this.messages.length + 1 === this.rejectPage) throw new Error("ingress rejected");
    this.messages.push(message);
  }
  error(error: unknown): void { this.errors.push(error); }
}

function fixture(t: TestContext, options: Parameters<typeof mkSup>[0]) {
  const sink = new Sink();
  let pump: NoticeDelivery;
  const { sup, byAgent, executors } = mkSup({ ...options, onChange: () => { options.onChange?.(); pump.changed(); } });
  pump = new NoticeDelivery(sup, sink, sup.runStore.durableSeq());
  pump.changed();
  const stop = async () => { pump.dispose(); await sup.shutdown(); };
  t.after(stop);
  const spawn = (taskName: string, notify?: Notify, extra?: Partial<SpawnParams>) =>
    sup.spawn("governor", { taskName, profile: "reader", message: "work", notify, ...extra }, `spawn-${taskName}`);
  const pages = () => sink.messages.map(message => parseNotices(message.content[0]!.text));
  const runs = () => pages().map(page => page.map(n => n.kind === "ended" ? sup.refs.resolve("run", n.taskRunId) : n.kind));
  const settle = async (agent: { agentId: string }, status?: string) => {
    byAgent(agent.agentId).at(-1)!.settle(status);
    await drain();
  };
  return { sup, byAgent, executors, pump, sink, spawn, pages, runs, settle, stop };
}

test("explicit outcome is the same command as omission, not a held or duplicated run", async t => {
  const { sup, spawn, settle, runs } = fixture(t, {});
  const a = await spawn("a");
  assert.equal((await spawn("a", "outcome")).taskRunId, a.taskRunId);
  const b = await spawn("b", "outcome");
  await assert.rejects(spawn("b", "failure"), /DUPLICATE_REQUEST/);
  const queued = await sup.sendMessage("governor", a.agentId, "task", "again", { notify: "outcome" }, "again");
  assert.deepEqual(await sup.sendMessage("governor", a.agentId, "task", "again", {}, "again"), queued);
  await settle(a);
  await settle(b);
  assert.deepEqual(runs(), [[a.taskRunId], [b.taskRunId]]);
});

for (const order of ["abl", "bal", "alb", "bla", "lab", "lba"]) {
  test(`held successes and a loud end in order ${order} drain once at each wake`, async t => {
    const { spawn, settle, runs } = fixture(t, {});
    const agents = new Map<string, SpawnResult>();
    for (const name of "abl") agents.set(name, await spawn(name, name === "l" ? "outcome" : "failure"));
    const expected: string[][] = [], batch: string[] = [];
    for (const name of order) {
      const agent = agents.get(name)!;
      await settle(agent);
      batch.push(agent.taskRunId);
      if (name === "l" || name === order.at(-1)) expected.push(batch.splice(0));
      assert.deepEqual(runs(), expected);
    }
  });
}

test("a pass waits, a block, failure and interruption wake even with other work running", async t => {
  const { sup, spawn, settle, byAgent, runs } = fixture(t, {});
  await spawn("busy");
  const gated = async (name: string, verdict: typeof approve) => {
    const agent = await spawn(name, "failure", { gate: gateSpec(2) });
    await settle(agent);
    const reviewer = sup.gateController.inspect(agent.taskRunId)!.reviewerId!;
    await byAgent(reviewer)[0]!.decide(verdict("candidate-1"));
    await drain();
    return agent.taskRunId;
  };
  const pass = await gated("pass", approve);
  assert.deepEqual(terminals(sup, pass), ["passed"]);
  assert.deepEqual(runs(), []);
  const block = await gated("block", blocked);
  assert.deepEqual(terminals(sup, block), ["gate_blocked"]);
  assert.deepEqual(runs(), [[pass, block]]);
  for (const status of ["failed", "interrupted", "uncertain"]) {
    const agent = await spawn(status, "failure");
    await settle(agent, status);
    assert.deepEqual(runs().at(-1), [agent.taskRunId]);
  }
});

test("none hides even failures at idle without hiding the outcome from either join, status or result", async t => {
  const { sup, spawn, settle, runs } = fixture(t, {});
  const agent = await spawn("quiet", "none");
  const tree = sup.wait("governor", 0, 1000, null, "all_settled");
  const target = sup.wait("governor", 0, 1000, [agent], "any_settled");
  await settle(agent, "failed");
  for (const joined of await Promise.all([tree, target])) {
    assert.equal(joined.reason, "settled");
    assert.ok(joined.events.some(e => e.taskRunId === agent.taskRunId && e.kind === "task.terminal"));
  }
  assert.equal(sup.list("governor")[0]!.taskOutcome, "failed");
  assert.equal(sup.read("governor", agent.agentId, "result", 0, 20, agent.taskRunId).result!.outcome, "failed");
  assert.deepEqual(runs(), []);
});

test("parked startup and follow-up queue defer idle until a final silent end", async t => {
  const { sup, spawn, settle, runs } = fixture(t, { limits: { maxRunnable: 1 } });
  const a = await spawn("first", "failure");
  const b = await spawn("second", "failure");
  await sup.sendMessage("governor", b.agentId, "task", "last", { notify: "none" }, "last");
  await settle(a);
  await settle(b);
  assert.deepEqual(runs(), []);
  await settle(b);
  assert.deepEqual(runs(), [[a.taskRunId, b.taskRunId]]);
});

test("a review prevents idle until explicitly interrupted, with no reviewer end to wait for", async t => {
  const { sup, spawn, settle, runs } = fixture(t, {});
  const main = await spawn("main", "none", { gate: gateSpec(2) });
  const quiet = await spawn("quiet", "failure");
  await settle(main);
  await settle(quiet);
  assert.deepEqual(runs(), []);
  await sup.interrupt("governor", sup.gateController.inspect(main.taskRunId)!.reviewerId!, "stop-review");
  await drain();
  assert.deepEqual(runs(), [[quiet.taskRunId]]);
});

test("a silent agent's question releases held runs on reattachment; rejection cannot consume them", async t => {
  const { sup, spawn, settle, runs, pages, pump, sink, byAgent } = fixture(t, {});
  const asker = await spawn("asker", "none");
  const done = await spawn("done", "failure");
  await settle(done);
  pump.detach();
  const question = await byAgent(asker.agentId)[0]!.question();
  assert.equal(question.isError, false);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  sink.rejectPage = 1;
  pump.attach(sink);
  await drain();
  assert.ok(sink.errors.length > 0);
  assert.deepEqual(runs(), []);
  assert.ok(!sup.runStore.readSince(0, 100).records.some(r => r.kind === "notice.delivered"));
  pump.detach();
  sink.rejectPage = 0;
  pump.attach(sink);
  await drain();
  assert.deepEqual(runs(), [[done.taskRunId, "message"]]);
  assert.ok(pages()[0]!.some(n => n.kind === "message" && n.question));
  await settle(asker);
  assert.equal(runs().length, 1);
});

test("a child controls its own descendants' notices, not its parent's, and can still join", async t => {
  const { sup, spawn, settle, runs, byAgent } = fixture(t, { policy: p => { p.nesting = true; p.maxDepth = 2; } });
  const parent = await spawn("parent");
  const worker = byAgent(parent.agentId)[0]!;
  const child = JSON.parse((await worker.call("spawn_agent", { task_name: "child", message: "work", profile: "reader", notify: "none" })).content);
  const upwards = await byAgent(child.agentId)[0]!.call("send_message", { target: "parent", mode: "task", message: "work", notify: "none" });
  assert.equal(upwards.isError, true);
  const first = sup.refs.resolve("run", child.taskRunId);
  const join = sup.wait(parent.agentId, 0, 1000, null, "all_settled");
  const queued = await worker.call("send_message", { target: child.agentId, message: "again", mode: "task", notify: "outcome" });
  assert.equal(queued.isError, false);
  await settle(child);
  assert.deepEqual((await join).joinTaskRunIds, [first]);
  assert.deepEqual(runs(), []);
  await settle(child);
  assert.deepEqual(runs(), [[sup.refs.resolve("run", JSON.parse(queued.content).taskRunId)]]);
  const third = await worker.call("send_message", { target: child.agentId, message: "third", mode: "task" });
  assert.equal(third.isError, false);
  await settle(child);
  assert.equal(runs().length, 1);
});

test("fresh replay releases unsubmitted holds from spawn and task override once, not again on second replay", async t => {
  const dir = testDir("held-ends-");
  const open = () => fixture(t, { dir, store: new FileRunStore(dir, "root-1") });
  const before = open();
  await before.spawn("busy", "none");
  const a = await before.spawn("a", "failure");
  const b = await before.spawn("b", "none");
  const next = await before.sup.sendMessage("governor", b.agentId, "task", "later", { notify: "failure" }, "later");
  await before.settle(a);
  await before.settle(b);
  await before.settle(b);
  assert.deepEqual(before.runs(), []);
  await before.stop();
  const after = open();
  await after.sup.recover();
  await drain();
  assert.deepEqual(after.runs(), [[a.taskRunId, next.taskRunId]]);
  await after.stop();
  const again = open();
  await drain();
  assert.deepEqual(again.runs(), []);
});

test("a rejected second page retries only the unaccepted held suffix and its triggering message", async t => {
  const { sup, spawn, settle, pump, sink, runs } = fixture(t, {});
  const sender = await spawn("sender", "none");
  const work = await spawn("work", "failure");
  const ids = [work.taskRunId];
  for (let i = 0; i < 21; i++) {
    const queued = await sup.sendMessage("governor", work.agentId, "task", "next", {}, `next-${i}`);
    ids.push(queued.taskRunId!);
  }
  for (const _id of ids) await settle(work);
  assert.deepEqual(runs(), []);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  sink.rejectPage = 2;
  await sup.sendMessage(sender.agentId, "parent", "note", "update", {}, "note");
  await drain();
  pump.detach();
  assert.deepEqual(runs(), [ids.slice(0, 20)]);
  assert.ok(sink.errors.length > 0);
  sink.rejectPage = 0;
  pump.attach(sink);
  await drain();
  assert.deepEqual(runs(), [ids.slice(0, 20), [...ids.slice(20), "message"]]);
  const cursor = sink.messages.at(-1)!.details.cursor;
  const wait = sup.wait("governor", cursor, 1000, null, "activity");
  sup.cancelCallerWaits("governor");
  assert.deepEqual((await wait).events, [], "a receipt is not worker activity");
});

test("a volatile alert flushes holds despite unfinished work and keeps its journal cursor", async t => {
  const { sup, spawn, settle, pump, sink, runs } = fixture(t, {});
  await spawn("busy");
  const done = await spawn("done", "failure");
  await settle(done);
  const cursor = sup.runStore.durableSeq();
  pump.storageFailed("fixture disk failure");
  await drain();
  assert.equal(sink.messages[0]!.details.volatile, true);
  assert.equal(sink.messages[0]!.details.cursor, cursor);
  assert.deepEqual(runs().slice(1), [[done.taskRunId]]);
});

test("a controller error releases holds without waiting for the busy agent", async t => {
  let fail = false;
  const { sup, spawn, settle, runs } = fixture(t, { onChange() {
    if (fail) { fail = false; throw new Error("observer failed"); }
  } });
  await spawn("busy", "none");
  const done = await spawn("quiet", "failure");
  await settle(done);
  fail = true;
  sup.setSchedulerLimits({ ...sup.capacity().limits, maxRunnable: 2 });
  await drain();
  assert.deepEqual(runs(), [[done.taskRunId, "controller_failure"]]);
});

test("a quarantined silent writer releases holds without its terminal notice", async t => {
  const { sup, spawn, settle, executors, byAgent, runs } = fixture(t, {});
  const writer = await spawn("writer", "none", { profile: "writer", isolation: "none" });
  const done = await spawn("quiet", "failure");
  await settle(done);
  executors.host.handler = () => new Promise(() => {});
  void byAgent(writer.agentId)[0]!.call("bash", { command: "effect" });
  await drain();
  const recovery = await sup.recover();
  assert.ok(recovery.quarantined.includes(writer.agentId));
  assert.deepEqual(runs(), [[done.taskRunId, "quarantined"]]);
});

test("a recovery-held manual queue cannot indefinitely postpone an idle notification", async t => {
  const { sup, spawn, settle, runs } = fixture(t, {});
  const busy = await spawn("busy", "none");
  const next = await sup.sendMessage("governor", busy.agentId, "task", "next", {}, "next");
  const done = await spawn("quiet", "failure");
  await settle(done);
  assert.deepEqual(runs(), []);
  const recovery = await sup.recover();
  assert.deepEqual(recovery.requeued, [next.taskRunId]);
  assert.deepEqual(runs(), [[done.taskRunId]]);
});

test("replaying an already reconciled manual queue still flushes an unacknowledged hold", async t => {
  const store = new InMemoryRunStore("root-1");
  const before = fixture(t, { store });
  const busy = await before.spawn("busy", "none");
  await before.sup.sendMessage("governor", busy.agentId, "task", "next", {}, "next");
  const done = await before.spawn("quiet", "failure");
  await before.settle(done);
  before.pump.detach();
  await before.sup.recover();
  await before.stop();
  const after = fixture(t, { store });
  assert.equal(after.sup.needsRecovery, false);
  await drain();
  assert.deepEqual(after.runs(), [[done.taskRunId]]);
});

test("a notice awaiting delivery during reload also carries holds that arrive before attachment", async t => {
  const { spawn, settle, pump, sink, runs } = fixture(t, {});
  const loud = await spawn("loud");
  const quiet = await spawn("quiet", "failure");
  await spawn("still-running");
  pump.detach();
  await settle(loud);
  await settle(quiet);
  pump.attach(sink);
  await drain();
  assert.deepEqual(runs(), [[loud.taskRunId, quiet.taskRunId]]);
});

test("a held line beyond the message text bound is paged, not acknowledged behind a display cut", async t => {
  const { sup, spawn, settle, pump, sink, runs } = fixture(t, {});
  const agent = await spawn("quiet", "failure");
  pump.detach();
  for (let i = 0; i < 16; i++) sup.runStore.append("agent.quarantined", { agentId: agent.agentId, reason: "x".repeat(3000) });
  await settle(agent);
  pump.attach(sink);
  await drain();
  assert.deepEqual(runs().flat(), [...Array(16).fill("quarantined"), agent.taskRunId]);
});

test("OSC sequences in separate notes cannot swallow a held end during reload", async t => {
  const { sup, spawn, settle, pump, sink, runs } = fixture(t, {});
  const sender = await spawn("sender", "none");
  const quiet = await spawn("quiet", "failure");
  const note = (id: string) => sup.sendMessage(sender.agentId, "parent", "note", `\x1b]0;${id}\x1b\\`, {}, id);
  pump.detach();
  await note("before");
  await settle(quiet);
  await note("after");
  pump.attach(sink);
  await drain();
  assert.deepEqual(runs(), [["message", quiet.taskRunId, "message"]]);
  await settle(sender);
  assert.equal(runs().length, 1);
});

async function expectIdleDespiteQueue(f: ReturnType<typeof fixture>, quiet: SpawnResult, busy: SpawnResult, owner: SpawnResult, queued: string) {
  const before = f.runs();
  await f.settle(quiet);
  assert.deepEqual(f.runs(), before);
  await f.settle(busy);
  // The queued ID still belongs to this agent, but has not dispatched or ended.
  const { status } = f.sup.read("governor", owner.agentId, "status", 0, 1, queued);
  assert.equal(status.currentTaskRunId, owner.taskRunId);
  assert.deepEqual(terminals(f.sup, queued), []);
  assert.deepEqual(f.runs(), [...before, [quiet.taskRunId]]);
}

test("a quarantined writer's queue cannot keep held ends from the idle governor", async t => {
  const f = fixture(t, {});
  const busy = await f.spawn("busy", "none");
  const quiet = await f.spawn("quiet", "failure");
  const writer = await f.spawn("writer", "none", { profile: "writer", isolation: "none" });
  const queued = await f.sup.sendMessage("governor", writer.agentId, "task", "later", {}, "later");
  f.executors.host.handler = () => ({ stopConfirmed: false, exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" });
  const task = await f.byAgent(writer.agentId)[0]!.call("bg_task", { action: "spawn", label: "probe", command: "probe" });
  assert.equal(task.isError, false);
  await f.settle(writer);
  assert.deepEqual(f.runs(), [["quarantined"]]);
  await expectIdleDespiteQueue(f, quiet, busy, writer, queued.taskRunId!);
});

test("work behind an interrupted review does not delay the idle batch until manual resume", async t => {
  const f = fixture(t, {});
  const busy = await f.spawn("busy", "none");
  const quiet = await f.spawn("quiet", "failure");
  const main = await f.spawn("main", "none", { gate: gateSpec(2) });
  const queued = await f.sup.sendMessage("governor", main.agentId, "task", "later", {}, "later");
  await f.settle(main);
  const gate = f.sup.gateController.inspect(main.taskRunId)!;
  await f.sup.interrupt("governor", gate.reviewerId!, "stop-review");
  assert.equal(gate.review!.status, "interrupted");
  await expectIdleDespiteQueue(f, quiet, busy, main, queued.taskRunId!);
});

test("a task accepted while admission is held for a missing receipt does not block the idle batch", async t => {
  class FaultStore extends InMemoryRunStore {
    override append(kind: JournalKind, body: Record<string, unknown>) {
      if (kind === "tool.outcome" && body.status === "cancelled") throw new Error("cancel receipt failed");
      return super.append(kind, body);
    }
  }
  const f = fixture(t, { store: new FaultStore("root-1") });
  const busy = await f.spawn("busy", "none");
  const quiet = await f.spawn("quiet", "failure");
  const writer = await f.spawn("writer", "none", { profile: "writer", isolation: "none" });
  const release = Promise.withResolvers<void>();
  f.executors.host.handler = async () => {
    await release.promise;
    return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
  };
  const job = f.byAgent(writer.agentId)[0]!.call("bash", { command: "probe" });
  await drain();
  await assert.rejects(f.sup.toolBroker.cancelJobs(writer.agentId), /cancel receipt failed/);
  release.resolve();
  await job;
  await f.settle(writer);
  assert.ok(f.sup.toolBroker.hasPendingReceipts());
  const queued = await f.sup.sendMessage("governor", writer.agentId, "task", "later", {}, "later");
  await expectIdleDespiteQueue(f, quiet, busy, writer, queued.taskRunId!);
  assert.ok(f.sup.toolBroker.hasPendingReceipts());
});

for (const cut of ["agent.spawned", "command.accepted", "gate.registered"]) test(`recovery after ${cut} settles interrupted startup and releases held successes once`, async t => {
  const dir = testDir("notice-start-");
  const before = fixture(t, { dir, store: new FileRunStore(dir, "root-1") });
  await before.spawn("busy", "none");
  const quiet = await before.spawn("quiet", "failure");
  await before.settle(quiet);
  const orphan = await before.spawn("starting", "none", cut === "gate.registered" ? { gate: gateSpec() } : undefined);
  const records = before.sup.runStore.readSince(0, 100).records;
  const end = records.findLast(r => r.kind === cut)!;
  const store = new InMemoryRunStore("root-1");
  for (const r of records.slice(0, end.seq)) store.append(r.kind, r.body);
  await before.stop();
  const after = fixture(t, { store });
  assert.deepEqual((await after.sup.recover()).requeued, []);
  await drain();
  assert.deepEqual([terminals(after.sup, orphan.taskRunId), after.runs()], [["interrupted"], [[quiet.taskRunId]]]);
  const terminal = store.readSince(0, 100).records.find(r => r.kind === "task.terminal" && r.body.taskRunId === orphan.taskRunId)!;
  assert.equal(terminal.body.agentId, orphan.agentId);
  await after.sup.close("governor", orphan.agentId, "close");
  const later = await after.spawn("later", "failure");
  await after.settle(later);
  assert.deepEqual(after.runs(), [[quiet.taskRunId], [later.taskRunId]]);
  await after.stop();
  const again = fixture(t, { store });
  await again.sup.recover();
  await drain();
  assert.deepEqual(terminals(again.sup, orphan.taskRunId), ["interrupted"]);
  assert.deepEqual(again.runs(), []);
});

test("a live spawn still holds notices until the silent run ends", async t => {
  const h = fixture(t, {});
  const quiet = await h.spawn("quiet", "failure");
  h.pump.detach();
  await h.settle(quiet);
  const launching = Promise.withResolvers<void>(), release = Promise.withResolvers<void>();
  t.mock.method(CtlWorker.prototype, "launch", () => { launching.resolve(); return release.promise; });
  const pending = h.spawn("starting", "none");
  await launching.promise;
  try {
    h.pump.attach(h.sink);
    await drain();
    assert.deepEqual(h.runs(), []);
    assert.equal(h.sup.needsRecovery, false);
  } finally { release.resolve(); }
  await h.settle(await pending);
  assert.deepEqual(h.runs(), [[quiet.taskRunId]]);
});

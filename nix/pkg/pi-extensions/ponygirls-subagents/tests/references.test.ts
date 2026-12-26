import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { isUuid, MemoryIdStore, profileIds } from "../../model-ids.ts";
import { AgentReferences } from "../src/references.ts";
import type { AgentView, ReadResult, SpawnResult } from "../src/supervisor.ts";
import type { WaitResult } from "../src/types.ts";
import { approve, type CtlWorker, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const decimal = /^[1-9]\d*$/;
const nested = { policy: (p: { maxDepth: number; nesting: boolean }) => { p.maxDepth = 2; p.nesting = true; } };
const task = (taskName: string) => ({ taskName, profile: "reader" as const, message: "work" });

async function call<T>(worker: CtlWorker, tool: string, args: Record<string, unknown> = {}): Promise<T> {
  const result = await worker.call(tool, args);
  assert.equal(result.isError, false, result.content);
  return JSON.parse(result.content);
}

for (const storage of ["memory", "profile"]) test(`${storage}: nested controls share the root's addresses, not its authority`, async t => {
  const db = new MemoryIdStore(), profile = testDir("sa-refs-");
  const scope = (root: string) => storage === "profile" ? profileIds(profile, root) : db.scope(root);
  const ids = scope("root-1");
  const { sup, byAgent } = mkSup({ ...nested, refs: new AgentReferences(ids), limits: { maxOpenAgents: 3 } });
  t.after(() => sup.shutdown());
  const parent = await sup.spawn("governor", task("parent"), "parent");
  const sibling = await sup.spawn("governor", task("sibling"), "sibling");
  const owner = byAgent(parent.agentId)[0]!;
  const child = await call<SpawnResult>(owner, "spawn_agent", { task_name: "child", profile: "reader", message: parent.taskRunId });
  const worker = byAgent(child.agentId)[0]!;
  const parentId = ids.short("agent", parent.agentId);
  assert.match(child.agentId, decimal);
  assert.match(child.taskRunId, decimal);
  assert.equal(ids.resolve("agent", child.agentId), worker.agentId);
  assert.equal(ids.resolve("run", child.taskRunId), worker.taskRunId);
  assert.equal(worker.initText, parent.taskRunId, "the task text is opaque");
  assert.deepEqual(worker.init?.promptIds, { agentId: child.agentId, taskRunId: child.taskRunId });

  const siblingId = ids.short("agent", sibling.agentId);
  const foreign = scope("different").short("agent", worker.agentId);
  const stale = ids.short("agent", randomUUID());
  for (const target of [child.taskRunId, foreign, stale, "999999999"]) {
    const result = await owner.call("close_agent", { target });
    assert.equal(result.isError, true);
    assert.match(result.content, /^NOT_FOUND:/);
  }
  for (const tool of ["close_agent", "read_agent", "send_message"]) {
    const result = await owner.call(tool, { target: siblingId, view: "status", mode: "note", message: "forbidden" });
    assert.equal(result.isError, true);
    assert.match(result.content, /^FORBIDDEN:/);
  }
  const wrongRun = ids.short("run", sibling.taskRunId);
  const mismatch = await owner.call("wait_agent", { targets: [{ agentId: child.agentId, taskRunId: wrongRun }] });
  assert.match(mismatch.content, /^NOT_FOUND:/);
  assert.ok(!mismatch.content.includes(sibling.taskRunId));
  for (const view of ["status", "events", "result", "reviews"]) {
    assert.match((await owner.call("read_agent", { target: child.agentId, view, task_run_id: wrongRun })).content, /^NOT_FOUND:/);
  }

  const question = await call<{ messageId: string }>(worker, "send_message", { target: "parent", message: parent.agentId, mode: "note", request_reply: true });
  assert.match(question.messageId, decimal);
  const { agents } = await call<{ agents: AgentView[] }>(owner, "list_agents");
  assert.equal(agents.some(agent => agent.id === siblingId), false);
  const listed = agents.find(agent => agent.id === child.agentId)!;
  assert.equal(listed.parentId, parentId);
  assert.equal(listed.currentTaskRunId, child.taskRunId);
  assert.equal(listed.openQuestion!.to, parentId);
  assert.equal(listed.openQuestion!.messageId, question.messageId);
  const waiting = await call<WaitResult>(owner, "wait_agent", { condition: "all_settled", targets: [{ agentId: worker.agentId, taskRunId: null }] });
  assert.equal(waiting.reason, "needs_response");
  assert.deepEqual(waiting.joinTaskRunIds, [child.taskRunId]);
  assert.match(waiting.joinToken!, decimal);
  assert.ok(isUuid(ids.resolve("join", waiting.joinToken!)));
  assert.equal(waiting.messages[0]!.from, child.agentId);
  assert.equal(waiting.messages[0]!.text, parent.agentId);
  assert.equal(waiting.messages[0]!.messageId, question.messageId);
  assert.ok(waiting.events.some(e => e.kind === "mailbox.accepted" && e.agentId === child.agentId && e.summary.includes(`${child.agentId}→${parentId}`)));
  const answer = { target: child.agentId, mode: "note", message: worker.taskRunId, reply_to: question.messageId };
  assert.match((await owner.call("send_message", { ...answer, reply_to: child.agentId })).content, /^NOT_FOUND:/);
  const reply = await call<{ messageId: string }>(owner, "send_message", answer);
  assert.match((await owner.call("send_message", answer)).content, /^NOT_FOUND:/);
  const received = await call<WaitResult>(worker, "wait_agent");
  assert.equal(received.messages[0]!.replyTo, question.messageId);
  assert.equal(received.messages[0]!.messageId, reply.messageId);
  assert.equal(received.messages[0]!.from, parentId);
  assert.equal(received.messages[0]!.text, worker.taskRunId);
  assert.deepEqual(worker.delivered.map(m => m.messageId), [ids.resolve("message", reply.messageId)]);

  const original = JSON.stringify({ agentId: worker.agentId, taskRunId: worker.taskRunId });
  worker.settle("succeeded", original);
  await until(() => terminals(sup, worker.taskRunId).length === 1);
  const capacity = await owner.call("spawn_agent", { task_name: "overflow", profile: "reader", message: "work" });
  assert.match(capacity.content, /^CAPACITY_EXCEEDED:/);
  assert.match(capacity.content, new RegExp(`\\b${child.agentId}\\b`));
  assert.ok(!capacity.content.includes(worker.agentId));
  const next = await call<{ taskRunId: string }>(owner, "send_message", { target: worker.agentId, mode: "task", message: "continue" });
  assert.match(next.taskRunId, decimal);
  assert.notEqual(next.taskRunId, child.taskRunId);
  const read = await call<ReadResult>(owner, "read_agent", { target: child.agentId, task_run_id: child.taskRunId, view: "result" });
  assert.equal(read.status.currentTaskRunId, next.taskRunId);
  assert.equal(read.result!.taskRunId, child.taskRunId);
  assert.equal(read.result!.text, original);
  const interrupted = await call<{ previous: AgentView }>(owner, "interrupt_agent", { target: child.agentId });
  assert.equal(interrupted.previous.id, child.agentId);
  const closed = await call<{ closed: string }>(owner, "close_agent", { target: worker.agentId });
  assert.equal(closed.closed, child.agentId);
});

test("review prompts, report pages and replacement panel labels use the same numbers as the tree", async t => {
  const h = mkSup({});
  t.after(() => h.sup.shutdown());
  const { sup } = h;
  const main = await sup.spawn("governor", { ...task("gate"), gate: gateSpec(2) }, "spawn");
  const actor = h.byAgent(main.agentId)[0]!;
  actor.settle();
  const finish = async (run: string) => {
    const reviewer = sup.gateController.inspect(run)!.reviewerId!;
    await until(() => !!h.byAgent(reviewer)[0]?.initText);
    const review = h.byAgent(reviewer)[0]!;
    const agents = sup.refs.list(sup.listWithCapacity("governor")).agents;
    const runLabel = agents.find(a => a.path === main.path)!.gateTaskRunId!;
    assert.match(runLabel, decimal);
    assert.equal(sup.refs.resolve("run", runLabel), run);
    const entry = agents.find(a => a.managedGateFor === runLabel)!;
    assert.ok(!entry.path.includes(run));
    assert.ok(!review.initText!.includes(run));
    assert.match(review.initText!, new RegExp(`\\b${runLabel}\\b`));
    const feedback = { ...approve("candidate-1"), reason: run };
    assert.equal((await review.decide(feedback)).isError, false);
    await until(() => terminals(sup, run).length === 1);
    const report = sup.refs.read(sup, "governor", { target: main.agentId, view: "reviews", task_run_id: runLabel }).result!;
    assert.equal(report.taskRunId, runLabel);
    assert.ok(report.text.includes(run), "reviewer-provided text is not rewritten");
    assert.ok(!report.text.includes(reviewer));
    assert.match(report.text.split("\n")[0]!, new RegExp(`\\b${entry.id}\\b`));
    assert.equal(sup.refs.resolve("agent", entry.id), reviewer);
  };
  await finish(main.taskRunId);
  const linked = await sup.manageGate("governor", { kind: "retry_review", taskRunId: main.taskRunId, candidateId: "candidate-1", gate: { ...gateSpec(2), prompt: "other" } }, "retry");
  await finish(linked.taskRunId);
});

test("a label allocation fault before admission does not start work; a fault after durable send cannot undo it", async t => {
  const ids = new MemoryIdStore().scope("root-1");
  let fail = "run";
  const refs = new AgentReferences({ ...ids, short(kind, native) {
    if (kind === fail) throw new Error("reference storage unavailable");
    return ids.short(kind, native);
  } });
  const h = mkSup({ refs });
  t.after(() => h.sup.shutdown());
  await assert.rejects(h.sup.spawn("governor", task("actor"), "first"), /reference storage unavailable/);
  assert.equal(h.sup.capacity().open, 0);
  assert.deepEqual(h.sup.list("governor"), []);
  assert.equal(h.workers.length, 0);
  fail = "message";
  const actor = await h.sup.spawn("governor", task("actor"), "second");
  const answer = await h.byAgent(actor.agentId)[0]!.question();
  assert.equal(answer.isError, true);
  assert.match(answer.content, /^STORE_FAILED:/);
  assert.equal(h.sup.inbox("governor", 0, h.sup.runStore.durableSeq()).messages.length, 1);
});

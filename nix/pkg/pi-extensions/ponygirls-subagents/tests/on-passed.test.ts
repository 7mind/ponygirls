import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { setImmediate as drain } from "node:timers/promises";
import { normalizeGateSpec, type GateSpecInput, type OnPassedSpec } from "../src/gate.ts";
import { NoticeDelivery, type NoticeMessage } from "../src/notice-delivery.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { parseNotices } from "../src/render.ts";
import { CANCEL_GRACE_MS, TASK_STOP_BOUND_MS, type ToolJobResult } from "../src/sandbox.ts";
import { InMemoryRunStore, type RunStore } from "../src/store.ts";
import { TOOL_RESULT_MAX } from "../src/tools.ts";
import type { Notify } from "../src/types.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, blocked, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const hook = { command: "handover" };
const gate = { ...gateSpec(), onPassed: hook };
const writer = { taskName: "unit", profile: "writer", message: "work", isolation: "none" } as const;

function fixture(t: TestContext, enable: boolean) {
  const repo = testDir("pass-repo-");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "user.name=test", "-c", "user.email=test@example.invalid", ...args], { timeout: 5000, encoding: "utf8" }).trim();
  git("init", "-q");
  git("commit", "-qm", "base", "--allow-empty");
  const base = git("rev-parse", "HEAD");
  const open = (store: RunStore) => {
    const messages: NoticeMessage[] = [];
    let pump: NoticeDelivery;
    const h = mkSup({ store, workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }),
      onChange: () => pump.changed(), policy: p => {
        if (enable) p.gateOnPassedAllowed = true;
        p.gateCheckTimeoutCeilingMs = 7200000;
        p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }];
        p.maxDepth = 2;
        p.nesting = true;
      } });
    const { sup, byAgent } = h;
    pump = new NoticeDelivery(sup, { submit: message => messages.push(message), error: error => assert.fail(String(error)) }, store.durableSeq());
    pump.changed();
    const stop = async () => { pump.dispose(); await sup.shutdown(); };
    t.after(stop);
    const notices = () => messages.flatMap(m => parseNotices(m.content[0]!.text));
    const records = () => store.readSince(0, Number.MAX_SAFE_INTEGER).records;
    const decide = async (taskRunId: string, verdict: typeof approve) => {
      const state = sup.gateController.inspect(taskRunId)!;
      for (const id of state.reviewerIds) {
        const response = await byAgent(id).at(-1)!.decide(verdict(state.candidate!.candidateId));
        assert.equal(response.isError, false, response.content);
      }
      await drain();
    };
    return { ...h, stop, notices, messages, records, decide, pump };
  };
  return { ...open(new InMemoryRunStore("root-1")), repo, git, base, open };
}

test("policy denies the hook at spawn, gated reuse and retry without altering a legacy pass", async t => {
  const { sup, records, byAgent, decide, notices } = fixture(t, false);
  await assert.rejects(sup.spawn("governor", { ...writer, gate }, "denied"), /gateOnPassedAllowed/);
  const a = await sup.spawn("governor", { ...writer, gate: gateSpec() }, "ordinary");
  byAgent(a.agentId)[0]!.settle();
  await drain();
  await decide(a.taskRunId, approve);
  assert.deepEqual(terminals(sup, a.taskRunId), ["passed"]);
  assert.equal(notices().length, 1);
  assert.ok(!JSON.stringify(records()).includes("onPassed"));
  assert.ok(!JSON.stringify(sup.readReviews("governor", a.agentId, null, { offset: 0, length: null }, 0)).includes("onPassed"));
  await assert.rejects(sup.sendMessage("governor", a.agentId, "task", "next", { gate }, "again"), /gateOnPassedAllowed/);
  await assert.rejects(sup.manageGate("governor", { kind: "retry_review", taskRunId: a.taskRunId, candidateId: "candidate-1", gate }, "retry"), /gateOnPassedAllowed/);
});

test("even enabled, only the governor can request a hook and only on a Git writer gate", async t => {
  const { sup } = fixture(t, true);
  const parent = await sup.spawn("governor", writer, "parent");
  await assert.rejects(sup.spawn(parent.agentId, { ...writer, gate }, "nested"), /FORBIDDEN/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", gate }, "reader"), /INVALID/);
  await assert.rejects(sup.spawn("governor", { ...writer, review: gate }, "review"), /INVALID/);
  const bare = mkSup({ governor: () => ({ ...testGovernor(), cwd: testDir("no-git-") }), workspace: new GitWorkspaceManager(), policy: p => { p.gateOnPassedAllowed = true; } });
  t.after(() => bare.sup.shutdown());
  await assert.rejects(bare.sup.spawn("governor", { ...writer, gate }, "non-git"), /INVALID/);
});

test("the hook has the check timeout floor and ceiling, no digest or empty command", () => {
  const p = defaultSupervisorPolicy();
  p.gateOnPassedAllowed = true;
  p.allowedModels = null;
  p.gateCheckTimeoutCeilingMs = 75;
  const valid = (onPassed: OnPassedSpec) => normalizeGateSpec({ ...gate, onPassed }, p).ok;
  assert.ok(valid({ ...hook, timeoutMs: 75 }));
  for (const timeoutMs of [undefined, 76, 0, 0.1]) assert.ok(!valid({ ...hook, timeoutMs }));
  assert.ok(!valid({ ...hook, timeoutMs: 1, digest: "junit" } as OnPassedSpec));
  assert.ok(!valid({ command: " ", timeoutMs: 1 }));
});

const ok = { exitCode: 0, stdout: "", stderr: "", signal: null, truncated: false, timedOut: false };
const long = { ...hook, timeoutMs: 600_001 };
const checks = [{ id: "verify", command: "verify" }];

async function start(t: TestContext, spec: GateSpecInput, notify: Notify, sandbox = false) {
  const h = fixture(t, true);
  const spawned = await h.sup.spawn("governor", { ...writer, gate: spec, notify,
    ...(sandbox ? { isolation: "sandbox", repoId: "repo" } : {}) }, "start");
  const { agentId, taskRunId } = spawned;
  const main = h.byAgent(agentId)[0]!;
  const freeze = async () => { main.settle(); await drain(); };
  const pass = async () => { await freeze(); await h.decide(taskRunId, approve); };
  const result = () => h.sup.read("governor", agentId, "status", 0, 1, taskRunId).status.onPassed;
  const terminal = () => h.records().find(r => r.kind === "task.terminal" && r.body.taskRunId === taskRunId)!.body;
  const executor = sandbox ? h.executors.sandbox : h.executors.host;
  return { ...h, ...spawned, main, executor, freeze, pass, result, terminal };
}

for (const sandbox of [false, true]) test(`handover follows unanimous rechecks in the ${sandbox ? "sandbox" : "host"} check view`, async t => {
  const reviewer = { model: gate.model };
  const h = await start(t, { reviewers: [reviewer, reviewer], prompt: "review", thinkingLevel: "high", checks,
    onPassed: sandbox ? long : hook }, "failure", sandbox);
  const git = (...args: string[]) => h.git("-C", h.workdir, ...args);
  writeFileSync(join(h.workdir, "new"), "contents");
  git("add", "new");
  git("commit", "-qm", "candidate");
  const head = git("rev-parse", "HEAD");
  await h.freeze();
  const panel = h.sup.gateController.inspect(h.taskRunId)!.reviewerIds;
  await h.byAgent(panel[0]!)[0]!.decide(approve("candidate-1"));
  await drain();
  assert.equal(h.executor.specs.length, 1);
  await h.byAgent(panel[1]!)[0]!.decide(approve("candidate-1"));
  await drain();
  const specs = h.executor.specs;
  assert.deepEqual(specs.map(s => s.argv.at(-1)), ["verify", "verify", "handover"]);
  const job = specs[2]!;
  assert.equal(job.cwd, h.workdir);
  assert.equal(!!job.task, sandbox);
  assert.equal(job.timeoutMs, sandbox ? long.timeoutMs : specs[0]!.timeoutMs);
  assert.deepEqual(job.view, specs[1]!.view);
  if (sandbox) {
    assert.equal(job.view!.network, false);
    assert.equal(job.view!.writableRoot, null);
    assert.ok(job.view!.readOnlyRoots!.includes(h.workdir));
  }
  assert.equal(job.env.PI_GATE_TASK_RUN_ID, h.taskRunId);
  assert.equal(job.env.PI_GATE_CANDIDATE_ID, "candidate-1");
  assert.equal(job.env.PI_GATE_AGENT_NAME, "unit");
  assert.equal(job.env.PI_GATE_BASE_COMMIT, h.base);
  assert.equal(job.env.PI_GATE_HEAD_COMMIT, head);
  assert.notEqual(specs[0]!.env.PI_GATE_TASK_RUN_ID, h.taskRunId);
  assert.equal(h.result()?.status, "succeeded");
  assert.equal(h.terminal().outcome, "passed");
  const records = h.records();
  const intents = records.filter(r => r.kind === "gate.on_passed_intent");
  assert.equal(intents.length, 1);
  assert.ok(intents[0]!.seq < records.filter(r => r.kind === "tool.intent").at(-1)!.seq);
});

for (const stage of ["first", "recheck", "blocked"]) test(`no handover after ${stage} failure`, async t => {
  const h = await start(t, { ...gate, checks }, "failure");
  h.executor.handler = () => ({ ...ok, exitCode: h.executor.specs.length === (stage === "first" ? 1 : 2) ? 1 : 0 });
  await h.freeze();
  await h.decide(h.taskRunId, stage === "blocked" ? blocked : approve);
  assert.deepEqual(terminals(h.sup, h.taskRunId), [stage === "blocked" ? "gate_blocked" : "gate_error"]);
  assert.equal(h.executor.specs.length, stage === "recheck" ? 2 : 1);
  assert.ok(!h.records().some(r => r.kind === "gate.on_passed_intent"));
});

for (const problem of ["untracked", "staged", "changed", "moved", "revoked"]) test(`${problem} at freeze or launch refuses effects, not approval`, async t => {
  const h = await start(t, { ...gate, checks }, "none");
  const file = join(h.workdir, "extra");
  if (problem === "untracked" || problem === "staged") writeFileSync(file, "extra");
  if (problem === "staged") h.git("add", "extra");
  h.executor.handler = () => {
    if (h.executor.specs.length === 2) {
      if (problem === "changed") writeFileSync(file, "extra");
      if (problem === "moved") h.git("commit", "--allow-empty", "-qm", "drift");
      if (problem === "revoked") h.sup.activePolicy.gateOnPassedAllowed = false;
    }
    return ok;
  };
  await h.pass();
  assert.equal(h.executor.specs.length, 2);
  assert.equal(h.result()?.status, "not_started");
  assert.ok(h.result()!.output.length > 0);
  assert.equal(h.terminal().outcome, "passed");
  assert.equal(h.notices().length, 1);
});

for (const outcome of ["failed", "timed_out", "not_started"]) test(`${outcome} leaves the gate passed but immediately wakes despite failure-only notices`, async t => {
  const h = await start(t, gate, "failure");
  await h.sup.spawn("governor", { taskName: "busy", profile: "reader", message: "wait" }, "busy");
  h.executor.handler = () => {
    if (outcome === "not_started") throw new Error("fixture launch failed");
    return { ...ok, exitCode: outcome === "failed" ? 7 : 0, timedOut: outcome === "timed_out", stdout: "first\n" + "\0".repeat(4000) };
  };
  await h.pass();
  assert.equal(h.terminal().outcome, "passed");
  const result = h.result()!;
  assert.deepEqual(h.terminal().onPassed, result);
  assert.equal(result.status, outcome);
  assert.ok(result.output.length <= 2000);
  if (outcome !== "not_started") assert.ok(result.output.startsWith("first"));
  const reviews = h.sup.readReviews("governor", h.agentId, h.taskRunId, { offset: 0, length: null }, 0);
  assert.ok(reviews.result!.text.includes(JSON.stringify(result)));
  assert.ok(JSON.stringify(reviews).length <= TOOL_RESULT_MAX);
  assert.equal(h.notices().length, 1);
  assert.ok(h.notices().some(n => n.kind === "ended" && h.sup.refs.resolve("run", n.taskRunId) === h.taskRunId));
});

test("queued work waits until the hook commits, and a linked retry gets its own handover", async t => {
  const h = await start(t, gate, "none");
  const release = Promise.withResolvers<typeof ok>();
  h.executor.handler = () => release.promise;
  await h.pass();
  assert.equal(h.executor.specs.length, 1);
  const queued = await h.sup.sendMessage("governor", h.agentId, "task", "next", {}, "followup");
  assert.equal(h.main.taskRunId, h.taskRunId);
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  release.resolve(ok);
  await drain();
  assert.equal(h.main.taskRunId, queued.taskRunId);
  assert.equal(h.notices().length, 0);
  h.main.settle();
  await drain();
  const retry = await h.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null }, "retry");
  await drain();
  await h.decide(retry.taskRunId, approve);
  assert.deepEqual(h.executor.specs.map(job => job.env.PI_GATE_TASK_RUN_ID), [h.taskRunId, retry.taskRunId]);
  assert.deepEqual(terminals(h.sup, retry.taskRunId), ["passed"]);
});

for (const action of ["interrupt", "close", "shutdown", "recover"]) {
  for (const command of [hook, long]) test(`${action} fences a ${command === long ? "streamed" : "short"} hook and preserves the pass`, async t => {
    const h = await start(t, { ...gate, onPassed: command }, "none");
    const release = Promise.withResolvers<typeof ok>();
    h.executor.handler = () => release.promise;
    if (command === hook) {
      const cancel = h.executor.cancel.bind(h.executor);
      h.executor.cancel = async id => { await cancel(id); release.resolve(ok); };
    }
    await h.pass();
    const spec = h.executor.specs[0]!;
    assert.deepEqual(terminals(h.sup, h.taskRunId), []);
    if (action === "recover") await h.sup.recover();
    if (action === "shutdown") await h.stop();
    if (action === "close") await h.sup.close("governor", h.agentId, "close");
    if (action === "interrupt") {
      const next = await h.sup.sendMessage("governor", h.agentId, "task", "next", {}, "queue");
      await h.sup.interrupt("governor", h.agentId, "stop");
      await drain();
      assert.equal(h.main.taskRunId, next.taskRunId);
      assert.deepEqual(terminals(h.sup, next.taskRunId!), []);
    }
    assert.ok(h.executor.cancelled.includes(spec.operationId));
    release.resolve(ok);
    await drain();
    assert.deepEqual(terminals(h.sup, h.taskRunId), ["passed"]);
    assert.equal(h.result()?.status, action === "recover" ? "uncertain" : "interrupted");
    if (action === "shutdown") {
      const reopened = h.open(h.sup.runStore);
      await drain();
      assert.equal(reopened.notices().length, 1);
    } else {
      assert.equal(h.notices().length, 1);
      await assert.rejects(h.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume"), /NOT_FOUND|CLOSED/);
    }
    assert.equal(h.executor.specs.length, 1);
  });
}

for (const cut of ["gate.on_passed_intent", "tool.intent", "tool.outcome", "task.terminal"]) test(`replay after ${cut} cannot repeat a command or lose its failure`, async t => {
  const h = await start(t, { ...gate, onPassed: long }, "none");
  h.executor.handler = () => ({ ...ok, exitCode: 3 });
  await h.pass();
  const snapshot = new InMemoryRunStore("root-1");
  const records = h.records();
  const end = records.findLast(r => r.kind === cut)!;
  assert.ok(end);
  for (const r of records.slice(0, end.seq)) snapshot.append(r.kind, r.body);
  const restored = h.open(snapshot);
  await restored.sup.recover();
  const status = restored.sup.read("governor", h.agentId, "status", 0, 1, h.taskRunId).status;
  assert.equal(status.onPassed?.status, cut === "task.terminal" ? "failed" : "uncertain");
  assert.deepEqual(terminals(restored.sup, h.taskRunId), ["passed"]);
  await assert.rejects(restored.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume"), /NOT_FOUND|RECOVERY_OWNER_UNCONFIRMED/);
  await drain();
  assert.equal(restored.executors.host.specs.length, 0);
  assert.equal(restored.notices().filter(n => n.kind === "ended").length, 1);
  await restored.stop();
  const again = h.open(snapshot);
  await drain();
  assert.deepEqual(again.notices(), []);
  assert.equal(again.executors.host.specs.length, 0);
});

test("a streamed timeout is due only at its deadline and wakes a silent writer", async t => {
  const h = await start(t, { ...gate, onPassed: long }, "none");
  h.executor.handler = () => new Promise(() => {});
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  await h.pass();
  t.mock.timers.tick(long.timeoutMs - 1);
  await drain();
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  t.mock.timers.tick(1);
  await drain();
  assert.equal(h.result()?.status, "timed_out");
  assert.equal(h.terminal().outcome, "passed");
  assert.equal(h.notices().length, 1);
});

test("unconfirmed hook stop quarantines instead of turning a pass into gate_error", async t => {
  const h = await start(t, { ...gate, onPassed: long }, "none");
  h.executor.handler = () => ({ ...ok, stopConfirmed: false });
  await h.pass();
  assert.equal(h.result()?.status, "uncertain");
  assert.equal(h.terminal().outcome, "passed");
  assert.deepEqual(h.notices().map(n => n.kind), ["quarantined", "ended"]);
  await assert.rejects(h.sup.sendMessage("governor", h.agentId, "task", "again", {}, "again"), /RECOVERY_OWNER_UNCONFIRMED/);
});

test("a moving HEAD during fingerprinting leaves no candidate commit and cannot launch the hook", async t => {
  const h = await start(t, gate, "none");
  const fingerprint = h.sup.fingerprintWorkspace.bind(h.sup);
  h.sup.fingerprintWorkspace = (id, paths) => {
    const result = fingerprint(id, paths);
    h.sup.fingerprintWorkspace = fingerprint;
    h.git("commit", "--allow-empty", "-qm", "concurrent edit");
    return result;
  };
  await h.pass();
  assert.equal(h.sup.gateController.inspect(h.taskRunId)!.candidate!.commit, undefined);
  assert.equal(h.executor.specs.length, 0);
  assert.equal(h.result()?.status, "not_started");
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["passed"]);
  assert.equal(h.notices().length, 1);
});

test("a linked review adding a hook freezes the already verified workspace, not a stale commit", async t => {
  const h = await start(t, gateSpec(), "none");
  await h.freeze();
  await h.decide(h.taskRunId, blocked);
  assert.equal(h.sup.gateController.inspect(h.taskRunId)!.candidate!.commit, undefined);
  const retry = await h.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate }, "retry");
  await drain();
  await h.decide(retry.taskRunId, approve);
  assert.deepEqual(h.executor.specs.map(job => job.env.PI_GATE_TASK_RUN_ID), [retry.taskRunId]);
  assert.equal(h.executor.specs[0]!.env.PI_GATE_HEAD_COMMIT, h.base);
});

test("timeout overrides zero only for the handover, even if a check shares its label", async t => {
  const h = await start(t, { ...gate, checks: [{ id: "onPassed", command: "verify" }], onPassed: { ...hook, timeoutMs: 600_000 } }, "none");
  h.executor.handler = () => ({ ...ok, timedOut: true });
  await h.pass();
  assert.deepEqual(h.executor.specs.map(job => job.argv.at(-1)), ["verify", "verify", "handover"]);
  assert.ok(h.executor.specs.every(job => !job.task));
  assert.deepEqual(h.sup.gateController.inspect(h.taskRunId)!.evidence, [{ round: 1, id: "onPassed", exitCode: 0, output: "" }]);
  assert.equal(h.result()?.status, "timed_out");
  assert.equal(h.terminal().outcome, "passed");
  assert.equal(h.notices().length, 1);
});

test("a tight status reply keeps exit evidence and the full head remains in paged reviews", async t => {
  const h = await start(t, gate, "none");
  h.executor.handler = () => ({ ...ok, stdout: "\0".repeat(4000), exitCode: 11 });
  await h.pass();
  const result = h.result()!;
  assert.equal(result.output.length, 2000);
  const snapshot = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.records()) {
    if (kind === "agent.spawned" && body.agentId === h.agentId) snapshot.append(kind, { ...body, allocation: { ...(body.allocation as object), workdir: "x".repeat(18000) } });
    else snapshot.append(kind, body);
  }
  const { sup } = h.open(snapshot);
  const status = sup.refs.read(sup, "governor", { target: h.agentId, view: "status" });
  assert.equal(status.status.onPassed?.exitCode, 11);
  assert.equal(status.status.onPassed?.omittedForSize, true);
  assert.ok(JSON.stringify(status).length <= TOOL_RESULT_MAX);
  let offset: number | null = 0, whole = "";
  while (offset !== null) {
    const reply = sup.refs.read(sup, "governor", { target: h.agentId, view: "reviews", offset });
    assert.ok(JSON.stringify(reply).length <= TOOL_RESULT_MAX);
    whole += reply.result!.text;
    offset = reply.result!.nextOffset;
  }
  assert.ok(whole.includes(JSON.stringify(result)));
});


test("hostile handover output stays in evidence, never in live or replayed steering messages", async t => {
  const h = await start(t, gate, "none");
  const sentinel = "untrusted-output-519a";
  h.executor.handler = () => ({ ...ok, exitCode: 8, stdout: sentinel, stderr: sentinel });
  await h.pass();
  assert.ok(h.result()!.output.includes(sentinel));
  const snapshot = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.records()) {
    snapshot.append(kind, body);
    if (kind === "task.terminal") break;
  }
  const replay = h.open(snapshot);
  await drain();
  assert.ok(replay.sup.read("governor", h.agentId, "status", 0, 1, h.taskRunId).status.onPassed!.output.includes(sentinel));
  for (const delivery of [h, replay]) {
    assert.equal(delivery.messages.length, 1);
    assert.ok(!JSON.stringify(delivery.messages).includes(sentinel));
  }
});


test("a proven pre-launch refusal keeps the writer reusable on replay and a linked pass can try again", async t => {
  const h = await start(t, gate, "none");
  h.executor.failProbe = true;
  await h.pass();
  assert.equal(h.executor.specs.length, 0);
  assert.equal(h.result()?.status, "not_started");
  assert.ok(h.sup.quiescent(h.agentId));
  await h.stop();
  const reopened = h.open(h.sup.runStore);
  await reopened.sup.recover();
  assert.ok(reopened.sup.quiescent(h.agentId));
  const { taskRunId } = await reopened.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null }, "retry");
  await drain();
  await reopened.decide(taskRunId, approve);
  assert.deepEqual(terminals(reopened.sup, taskRunId), ["passed"]);
  assert.deepEqual(reopened.executors.host.specs.map(job => job.env.PI_GATE_TASK_RUN_ID), [taskRunId]);
});

for (const finish of ["deadline", "unconfirmed", "confirmed"]) test(`short hook cancellation waits for stop evidence: ${finish}`, async t => {
  const h = await start(t, gate, "none");
  const release = Promise.withResolvers<Omit<ToolJobResult, "operationId">>();
  h.executor.handler = () => release.promise;
  await h.pass();
  const spec = h.executor.specs[0]!;
  const next = await h.sup.sendMessage("governor", h.agentId, "task", "next", {}, "queue");
  t.mock.timers.enable({ apis: ["setTimeout"] });
  // Model an ignored SIGTERM: the executor resolves cancel only on escalation.
  let escalated = false;
  h.executor.cancel = async id => {
    h.executor.cancelled.push(id);
    await new Promise<void>(resolve => setTimeout(resolve, CANCEL_GRACE_MS));
    escalated = true;
  };
  const stopped = h.sup.interrupt("governor", h.agentId, "stop");
  await drain();
  assert.ok(h.executor.cancelled.includes(spec.operationId));
  t.mock.timers.tick(CANCEL_GRACE_MS);
  await drain();
  assert.ok(escalated);
  t.mock.timers.tick(TASK_STOP_BOUND_MS - 1);
  await drain();
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  assert.equal(h.main.taskRunId, h.taskRunId);
  if (finish === "deadline") t.mock.timers.tick(1);
  else release.resolve({ ...ok, exitCode: null, signal: "SIGKILL", stopConfirmed: finish === "confirmed" });
  await stopped;
  release.resolve({ ...ok, stopConfirmed: true });
  await drain();
  assert.equal(h.result()?.status, "interrupted");
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["passed"]);
  assert.equal(h.notices().filter(n => n.kind === "ended").length, 1);
  const receipts = h.records().filter(r => r.kind === "tool.outcome" && r.body.operationId === spec.operationId);
  assert.deepEqual(receipts.map(r => r.body.status), [finish === "confirmed" ? "cancelled" : "uncertain"]);
  if (finish === "confirmed") {
    assert.ok(!h.records().some(r => r.kind === "agent.quarantined"));
    assert.equal(h.main.taskRunId, next.taskRunId);
    return;
  }
  assert.equal(h.main.taskRunId, h.taskRunId);
  const terminal = h.records().find(r => r.kind === "task.terminal" && r.body.taskRunId === h.taskRunId)!;
  assert.ok(h.records().some(r => r.kind === "agent.quarantined" && r.seq < terminal.seq));
  assert.ok(receipts[0]!.seq < terminal.seq);
  await h.stop();
  const reopened = h.open(h.sup.runStore);
  await reopened.sup.recover();
  await assert.rejects(reopened.sup.sendMessage("governor", h.agentId, "task", "again", {}, "again"), /RECOVERY_OWNER_UNCONFIRMED/);
});

test("an orphaned short hook intent still quarantines the writer on replay", async t => {
  const h = await start(t, gate, "none");
  await h.pass();
  const snapshot = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.records()) {
    snapshot.append(kind, body);
    if (kind === "tool.intent" && body.onPassed === true) break;
  }
  const reopened = h.open(snapshot);
  await reopened.sup.recover();
  assert.equal(reopened.sup.read("governor", h.agentId, "status", 0, 1, h.taskRunId).status.onPassed?.status, "uncertain");
  await assert.rejects(reopened.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null }, "retry"), /RECOVERY_OWNER_UNCONFIRMED/);
});

test("an exit before shutdown reaches broker cancellation wins over the stop request", async t => {
  const h = await start(t, gate, "none");
  const release = Promise.withResolvers<typeof ok>();
  h.executor.handler = () => release.promise;
  await h.pass();
  const resume = Promise.withResolvers<void>();
  const holding = h.sup.serialized(() => resume.promise);
  await drain();
  const stopped = h.stop();
  release.resolve(ok);
  await drain();
  resume.resolve();
  await holding;
  await stopped;
  assert.equal(h.result()?.status, "succeeded");
  assert.equal(h.result()?.exitCode, 0);
  assert.equal(h.executor.cancelled.length, 0);
});

test("a failed interrupt journal entry cannot leave a fenced handover running", async t => {
  const h = await start(t, { ...gate, onPassed: long }, "none");
  h.executor.handler = () => new Promise(() => {});
  await h.pass();
  const append = h.sup.runStore.append.bind(h.sup.runStore);
  h.sup.runStore.append = (kind, body) => {
    if (kind === "agent.interrupted") throw new Error("interruption write failed");
    return append(kind, body);
  };
  await assert.rejects(h.sup.interrupt("governor", h.agentId, "stop"), /interruption write failed/);
  assert.ok(h.executor.cancelled.includes(h.executor.specs[0]!.operationId));
  assert.equal(h.result()?.status, "interrupted");
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["passed"]);
});

test("a nested owner cannot add onPassed by retrying a governor-reviewed managed worktree", async t => {
  const h = fixture(t, true);
  const parent = await h.sup.spawn("governor", { ...writer, taskName: "parent" }, "parent");
  const child = await h.sup.spawn(parent.agentId, { profile: "writer", message: "work", taskName: "child" }, "child");
  const main = h.byAgent(child.agentId)[0]!;
  main.settle();
  await drain();
  const next = await h.sup.sendMessage("governor", child.agentId, "task", "next", { gate: gateSpec() }, "next");
  await drain();
  main.settle();
  await drain();
  await h.decide(next.taskRunId!, blocked);
  const retry = { kind: "retry_review", taskRunId: next.taskRunId!, candidateId: "candidate-1", gate } as const;
  await assert.rejects(h.sup.manageGate(parent.agentId, retry, "nested"), /FORBIDDEN/);
  const approved = await h.sup.manageGate("governor", retry, "approved");
  await drain();
  await h.decide(approved.taskRunId, approve);
  assert.notEqual(child.workdir, h.repo);
  assert.deepEqual(h.executors.host.specs.map(job => job.cwd), [child.workdir]);
  assert.equal(h.executors.host.specs[0]!.env.PI_GATE_HEAD_COMMIT, h.base);
});

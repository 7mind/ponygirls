import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import test, { type TestContext } from "node:test";
import type { GateCheckSpec } from "../src/gate.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const check = { id: "compiler", command: "build" };
const long = { id: "integration", command: "suite", timeoutMs: 900000 };
const ok = { exitCode: 0, stdout: "", stderr: "", signal: null, truncated: false, timedOut: false };

async function fixture(t: TestContext, checks: GateCheckSpec[]) {
  const repo = testDir("approval-work-"), dir = testDir("approval-journal-");
  const git = (...args: string[]) => execFileSync("git", args, { cwd: repo, timeout: 5000 });
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.invalid", "commit", "-qm", "base", "--allow-empty");
  const open = (store: InMemoryRunStore) => {
    const h = mkSup({ dir, store, governor: () => ({ ...testGovernor(), cwd: repo }), workspace: new GitWorkspaceManager(),
      policy: p => { p.gateCheckTimeoutCeilingMs = long.timeoutMs; p.gateBypassAllowed = true; } });
    t.after(() => h.sup.shutdown());
    return h;
  };
  const store = new InMemoryRunStore("root-1");
  const h = open(store);
  const { model, prompt, thinkingLevel } = gateSpec();
  const run = await h.sup.spawn("governor", { taskName: "writer", message: "work", profile: "writer", isolation: "none",
    gate: { prompt, thinkingLevel, reviewers: [{ model }, { model }], checks } }, "start");
  return { ...h, ...run, writer: h.byAgent(run.agentId)[0]!, store, open };
}

async function panel(h: ReturnType<typeof mkSup>, run: string, generation: number) {
  const ids = h.sup.gateController.inspect(run)!.reviewerIds;
  await until(() => ids.every(id => !!h.byAgent(id)[generation]?.initText));
  return ids.map(id => h.byAgent(id)[generation]!);
}

async function approval(h: ReturnType<typeof mkSup>, run: string, generation: number, candidateId: string) {
  const [a, b] = await panel(h, run, generation);
  await a!.decide(approve(candidateId));
  assert.deepEqual(terminals(h.sup, run), []);
  await b!.decide(approve(candidateId));
  await until(() => terminals(h.sup, run).length > 0);
  return h.sup.runStore.readSince(0, 1000).records.find(r => r.kind === "task.terminal" && r.body.taskRunId === run)!.body;
}

test("failed admission checks refuse unanimous approval before any recheck; bypass retains their evidence", async t => {
  const h = await fixture(t, [{ id: "lint", command: "lint" }, long, check]);
  h.executors.host.handler = () => {
    switch (h.executors.host.specs.length) {
      case 2: return { ...ok, exitCode: 19 };
      case 3: return { ...ok, exitCode: 37, stdout: "failed-output" };
      default: return ok;
    }
  };
  h.writer.settle();
  const result = await approval(h, h.taskRunId, 0, "candidate-1");
  assert.equal(result.outcome, "gate_error");
  assert.equal(h.executors.host.specs.length, 3);
  assert.equal(h.sup.gateController.inspect(h.taskRunId)!.roundsAdmitted, 1);
  const detail = String(result.detail);
  assert.ok(detail.includes("GATE_INVALID_APPROVAL") && !detail.includes("lint"));
  assert.ok(detail.includes(long.id) && detail.indexOf(long.id) < detail.indexOf("19"));
  assert.ok(detail.indexOf("19") < detail.indexOf(check.id) && detail.indexOf(check.id) < detail.indexOf("37"));
  const bypass = await h.sup.manageGate("governor", { kind: "bypass", taskRunId: h.taskRunId, candidateId: "candidate-1", reason: "accepted risk" }, "bypass");
  assert.deepEqual(terminals(h.sup, bypass.taskRunId), ["gate_bypassed"]);
  const accepted = h.sup.read("governor", h.agentId, "result", 0, 1, bypass.taskRunId).result!;
  assert.ok(accepted.detail.includes(check.id) && accepted.detail.includes("37") && accepted.detail.includes("failed-output"));
  assert.equal(h.executors.host.specs.length, 3);
});

test("admission refusal lists the first five failures and counts the rest", async t => {
  const checks = Array.from("abcdefg", letter => ({ id: `step-${letter}`, command: "check" }));
  const h = await fixture(t, checks);
  h.executors.host.handler = () => ({ ...ok, exitCode: 1 });
  h.writer.settle();
  const refusal = await approval(h, h.taskRunId, 0, "candidate-1");
  const detail = String(refusal.detail);
  assert.equal(refusal.outcome, "gate_error");
  assert.deepEqual(checks.filter(c => detail.includes(c.id)), checks.slice(0, 5));
  assert.ok(detail.slice(detail.indexOf(checks[4]!.id)).includes("2"));
});

for (const [name, first] of [
  ["timeout", { ...ok, exitCode: null, signal: "SIGKILL", timedOut: true }],
  ["signal", { ...ok, exitCode: null, signal: "SIGTERM" }],
  ["no exit code", { ...ok, exitCode: null }],
] as const) test(`streamed ${name} is not rescued; retry_review checks the same candidate afresh`, async t => {
  const h = await fixture(t, [long]);
  h.executors.host.handler = () => h.executors.host.specs.length === 1 ? first : ok;
  h.writer.settle();
  const refusal = await approval(h, h.taskRunId, 0, "candidate-1");
  assert.equal(refusal.outcome, "gate_error");
  assert.equal(h.executors.host.specs.length, 1);
  assert.ok(String(refusal.detail).includes(long.id));
  if (first.signal) assert.ok(String(refusal.detail).includes(first.signal));
  const retry = await h.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null }, "retry");
  assert.equal((await approval(h, retry.taskRunId, 1, "candidate-1")).outcome, "passed");
  assert.equal(h.executors.host.specs.length, 3);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["gate_error"]);
});

for (const code of [0, 23]) test(`exit zero at the deadline still admits a recheck, whose exit ${code} decides`, async t => {
  const h = await fixture(t, [long]);
  h.executors.host.handler = () => h.executors.host.specs.length === 1 ? { ...ok, timedOut: true } : { ...ok, exitCode: code };
  h.writer.settle();
  const result = await approval(h, h.taskRunId, 0, "candidate-1");
  assert.equal(h.executors.host.specs.length, 2);
  assert.equal(result.outcome, code === 0 ? "passed" : "gate_error");
  if (code !== 0) assert.ok(String(result.detail).includes("GATE_INVALID_APPROVAL") && String(result.detail).includes(long.id));
});

test("an earlier failed round does not poison approval after revision and repair", async t => {
  const h = await fixture(t, [check]);
  h.executors.host.handler = () => h.executors.host.specs.length === 1 ? { ...ok, exitCode: 1 } : ok;
  h.writer.settle();
  const [a, b] = await panel(h, h.taskRunId, 0);
  await a!.decide(approve("candidate-1"));
  await b!.decide(revise("candidate-1"));
  await until(() => h.writer.generation === 2);
  h.writer.settle();
  assert.equal((await approval(h, h.taskRunId, 1, "candidate-2")).outcome, "passed");
  assert.equal(h.executors.host.specs.length, 3);
});

test("resumed reviewers cannot approve over a recorded failure after restart", async t => {
  const h = await fixture(t, [check]);
  h.executors.host.handler = () => ({ ...ok, exitCode: 11 });
  h.writer.settle();
  await panel(h, h.taskRunId, 0);
  await h.sup.shutdown();
  const restarted = h.open(h.store);
  await restarted.sup.recover();
  await restarted.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume");
  const result = await approval(restarted, h.taskRunId, 0, "candidate-1");
  assert.equal(result.outcome, "gate_error");
  assert.ok(String(result.detail).includes(check.id));
  assert.equal(restarted.executors.host.specs.length, 0);
});

test("replay preserves a historical pass following a failed admission and successful recheck", async t => {
  const h = await fixture(t, [check]);
  h.writer.settle();
  assert.equal((await approval(h, h.taskRunId, 0, "candidate-1")).outcome, "passed");
  await h.sup.shutdown();
  const historical = new InMemoryRunStore("root-1");
  const records = h.store.readSince(0, 1000).records;
  const checks = records.filter(r => r.kind === "tool.intent" && r.body.tool === "gate-check");
  assert.equal(checks.length, 2);
  // Reproduce the old rule's journal: only the admission failed, and approval was accepted.
  for (const { kind, body } of records) {
    if (kind === "tool.outcome" && body.operationId === checks[0]!.body.operationId) historical.append(kind, { ...body, status: "error", exitCode: 5 });
    else if (kind === "gate.evidence") historical.append(kind, { ...body, evidence: [{ id: check.id, exitCode: 5, output: "" }] });
    else historical.append(kind, body);
  }
  const restarted = h.open(historical);
  await restarted.sup.recover();
  const task = restarted.sup.gateController.inspect(h.taskRunId)!;
  assert.equal(task.evidence[0]!.exitCode, 5);
  assert.equal(task.terminal, "passed");
  assert.deepEqual(terminals(restarted.sup, h.taskRunId), ["passed"]);
  assert.equal(restarted.executors.host.specs.length, 0);
});

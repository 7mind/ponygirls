import assert from "node:assert/strict";
import { readFileSync, writeFileSync, renameSync, unlinkSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { completeReviewCall, pinReview, verifyReviewFile } from "../src/review-session.ts";
import { testDir } from "./test-dirs.ts";

import { approve, blocked, CtlWorker, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { until } from "./fake-worker.ts";
import { normalizeGateSpec, type GateSpecInput, type WorkspaceFingerprint } from "../src/gate.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import type { InitializePayload } from "../src/protocol.ts";
import { FileRunStore } from "../src/store.ts";

function decisionCall(session: SessionManager, id: string, args: Record<string, unknown>) {
  session.appendMessage({ role: "assistant", content: [{ type: "toolCall", name: "submit_gate_decision", id, arguments: JSON.parse(JSON.stringify(args)) }],
    api: "openai-responses", model: "m", provider: "p", stopReason: "toolUse", timestamp: Date.now(),
    usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } } });
}

test("a pinned native review reopens only its original leaf and appends exactly the missing tool result", () => {
  const dir = testDir("review-pin-");
  const session = SessionManager.create(dir, dir);
  session.appendMessage({ role: "user", content: "review it", timestamp: Date.now() });
  decisionCall(session, "native-id", {});
  const pin = pinReview(session, "native-id")!;
  const file = session.getSessionFile()!, before = readFileSync(file);
  const restored = SessionManager.open(file, dir);
  assert.throws(() => completeReviewCall(restored, { ...pin, leafEntryId: "another" }));
  assert.throws(() => completeReviewCall(restored, { ...pin, toolCallId: "another" }));
  assert.throws(() => verifyReviewFile(file, { ...pin, sha256: "wrong" }));
  completeReviewCall(restored, pin);
  const after = readFileSync(file);
  assert.deepEqual(after.subarray(0, before.length), before);
  const entry = JSON.parse(after.toString("utf8", before.length));
  assert.equal(entry.parentId, pin.leafEntryId);
  assert.equal(entry.message.role, "toolResult");
  assert.equal(entry.message.toolCallId, "native-id");
  assert.deepEqual(JSON.parse(entry.message.content[0].text), { accepted: true });
  assert.throws(() => completeReviewCall(restored, pin));
  assert.deepEqual(readFileSync(file), after);
});

const retained = { ...gateSpec(), retain: true };
const original = "original-user-task";
const usage = { input: 20, output: 1, cost: 0, unknown: false };

function reviewHarness(t: TestContext) {
  const dir = testDir("retained-gate-");
  const control = { tokens: 500 as number | null, window: 1000 as number | undefined, refuse: false };
  const open = () => {
    const workers: CtlWorker[] = [];
    const h = mkSup({ dir, store: new FileRunStore(dir, "root-1"), policy: p => { p.gateMaxRoundsCeiling = null; }, factory: o => {
      const worker = new CtlWorker(o.agentId);
      workers.push(worker);
      let native: SessionManager | undefined;
      const request = worker.request.bind(worker);
      const sessionDir = join(dir, "sessions", o.agentId);
      worker.request = async (op, payload, opts) => {
        const res = await request(op, payload, opts);
        if (op === "initialize") {
          const init = payload as InitializePayload;
          if (!init.tools.includes("submit_gate_decision")) return res;
          if (init.restore) {
            if (control.refuse) return { ok: false, message: "fixture-refused" };
            native = SessionManager.open(init.restore.sessionFile, sessionDir);
            completeReviewCall(native, init.restore.reviewPin!);
          } else native = SessionManager.create(init.workdir, sessionDir);
          worker.sessionFile = native.getSessionFile()!;
          if (init.taskText) native.appendMessage({ role: "user", content: init.taskText, timestamp: Date.now() });
          return { ok: true, sessionFile: worker.sessionFile, sessionId: native.getSessionId(), thinkingLevel: init.model.thinkingLevel, contextWindow: control.window };
        }
        if (op === "deliver" && native) native.appendMessage({ role: "user", content: (payload as { text: string }).text, timestamp: Date.now() });
        return res;
      };
      const bind = worker.setToolRequestHandler.bind(worker);
      worker.setToolRequestHandler = handler => bind((payload, envelope) => {
        if (payload.tool === "submit_gate_decision" && native && !worker.killed) {
          decisionCall(native, payload.toolCallId, payload.args);
          payload.usage = { ...usage, contextTokens: control.tokens };
          if (worker.init?.retainReview) payload.reviewPin = pinReview(native, payload.toolCallId);
        }
        return handler(payload, envelope);
      });
      return worker;
    } });
    t.after(() => h.sup.shutdown());
    const spawn = (gate: GateSpecInput) => h.sup.spawn("governor", { taskName: "retained", profile: "reader", message: original, gate }, "spawn");
    const byId = (id: string) => workers.filter(w => w.agentId === id);
    async function reviewer(id: string, index: number) {
      await until(() => {
        const w = byId(id)[index];
        return !!w && (!!w.initText || w.delivered.length > 0);
      });
      return byId(id)[index]!;
    }
    const records = () => h.sup.runStore.readSince(0, 1000).records;
    return { ...h, spawn, byId, reviewer, records };
  };
  return { control, open };
}

async function first(t: TestContext, gate: GateSpecInput) {
  const setup = reviewHarness(t), h = setup.open();
  const run = await h.spawn(gate);
  const task = h.sup.gateController.inspect(run.taskRunId)!;
  const writer = h.byId(run.agentId)[0]!;
  writer.settle("succeeded", "initial");
  const reviewerId = task.reviewerIds[0]!;
  const one = await h.reviewer(reviewerId, 0);
  return { ...setup, ...h, ...run, task, writer, reviewerId, one };
}

async function repair(writer: CtlWorker, generation: number) {
  await until(() => writer.generation === generation);
  writer.settle("succeeded", `correction-${generation}`);
}

test("legacy and false retain initialize both rounds identically; retain requires an individual gate slot", async t => {
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = null;
  for (const retain of [true, false]) {
    assert.ok(!normalizeGateSpec({ ...gateSpec(), retain }, policy, "review").ok);
    assert.ok(!normalizeGateSpec({ reviewers: [{ ...gateSpec(), retain }] }, policy, "review").ok);
    assert.ok(!normalizeGateSpec({ reviewers: [gateSpec()], retain }, policy).ok);
  }
  async function starts(gate: GateSpecInput) {
    const h = await first(t, gate);
    await h.one.decide(revise("candidate-1"));
    await repair(h.writer, 2);
    const two = await h.reviewer(h.reviewerId, 1);
    return [h.one, two].map(w => ({ restore: w.init!.restore, task: w.initText }));
  }
  const legacy = await starts(gateSpec());
  assert.ok(legacy.every(e => e.restore === null && e.task!.includes(original)));
  assert.deepEqual(await starts({ ...gateSpec(), retain: false }), legacy);
});

test("retention reopens only that panel member's conversation at exactly half context", async t => {
  const h = await first(t, { reviewers: [retained, gateSpec()] });
  const otherId = h.task.reviewerIds[1]!;
  const other = await h.reviewer(otherId, 0);
  await h.one.decide(revise("candidate-1"));
  await other.decide(approve("candidate-1"));
  await until(() => h.writer.generation === 2);
  assert.ok(h.one.killed && other.killed);
  assert.equal(h.sup.admissionScheduler.runnableCount, 1);
  h.writer.settle("succeeded", "corrections");
  const two = await h.reviewer(h.reviewerId, 1);
  const independent = await h.reviewer(otherId, 1);
  assert.equal((two.init!.restore as { sessionFile: string }).sessionFile, h.one.sessionFile);
  assert.notEqual(two.sessionFile, other.sessionFile);
  assert.equal(independent.init!.restore, null);
  assert.ok(independent.initText!.includes(original));
  const prompt = two.delivered[0]!.text;
  assert.ok(!prompt.includes(original) && !prompt.includes(retained.prompt));
  for (const tag of ["F1", "candidate-2", "corrections"]) assert.ok(prompt.includes(tag));
  await independent.decide(approve("candidate-2"));
  await two.decide(approve("candidate-2"));
  await until(() => h.task.terminal === "passed");
  assert.equal(h.task.feedback.find(f => f.round === 2 && f.reviewerId === h.reviewerId)!.evaluation!.form, "retained");
  assert.equal(h.task.feedback.find(f => f.round === 2 && f.reviewerId === otherId)!.evaluation, undefined);
});

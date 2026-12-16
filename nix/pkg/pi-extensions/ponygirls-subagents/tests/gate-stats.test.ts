import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { appendFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { GateJournal, ProfileGates, gatePeriods } from "../src/gate-stats.ts";
import { FileJournalArchive, FileRunStore, InMemoryJournalArchive, InMemoryRunStore, type JournalArchive, type RunStore, type JournalKind } from "../src/store.ts";
import { HOUR_MS, WINDOWS } from "../../ponygirls-model-stats-state.ts";
import { approve, mkSup, revise, terminals } from "./ctl-worker.ts";
import { until } from "./fake-worker.ts";

interface Fixture { archive: JournalArchive; create(id: string): RunStore }

const main = "author";
const reviewer = "reviewer";
const run = "work";
const registration = { agentId: main, taskRunId: run, spec: { mode: "gate" }, reviewerIds: [reviewer] };
const admitted = { agentId: main, taskRunId: run, round: 1 };
const terminal = { agentId: main, taskRunId: run, outcome: "passed" };
const usage = { agentId: reviewer, taskRunId: run, generation: 1, input: 20, cacheRead: 12, output: 4, reasoning: 2, cost: 0.4 };

function contract(name: string, fixture: (t: TestContext) => Fixture): void {
  test(`${name}: fixed snapshot; only complete gates count, and refresh sees late usage and linked retry`, async t => {
    const { archive, create } = fixture(t);
    const store = create("session");
    const history = new ProfileGates(archive);
    const signal = new AbortController().signal;
    store.append("gate.registered", registration);
    store.append("usage.reported", { ...usage, agentId: main, input: 100 });
    store.append("gate.round_admitted", admitted);
    store.append("usage.reported", usage);
    const snapshot = await archive.snapshot(store.rootId);
    assert.equal((await history.read(signal)).tasks.length, 0);
    store.append("task.terminal", { ...terminal, outcome: "review_limit_reached" });
    const journal = new GateJournal();
    await snapshot.scan(record => journal.accept(record), signal);
    assert.deepEqual(journal.finish(), []);
    const done = await history.read(signal);
    assert.equal(done.unreadable, 0);
    assert.equal(done.tasks[0]!.first.tokens, 24);
    assert.equal(done.tasks[0]!.initial.tokens, 104);
    store.append("gate.registered", { ...registration, taskRunId: "retry", linkedFrom: run });
    assert.equal((await history.read(signal)).tasks.length, 0);
    store.append("gate.round_admitted", { ...admitted, taskRunId: "retry", retryOf: run });
    store.append("usage.reported", { ...usage, taskRunId: "retry", generation: 2, input: 200 });
    store.append("task.terminal", { ...terminal, taskRunId: "retry" });
    store.append("usage.reported", { ...usage, late: true, input: 3, output: 1, cost: 0.2 });
    store.append("gate.registered", { ...registration, spec: { mode: "review" }, taskRunId: "advice" });
    store.append("usage.reported", { ...usage, taskRunId: "advice" });
    store.append("task.terminal", { ...terminal, taskRunId: "advice", outcome: "succeeded" });
    store.append("task.terminal", { ...terminal, taskRunId: "ordinary", outcome: "succeeded" });
    const [stats] = gatePeriods(await history.read(signal), 10, Date.now());
    assert.deepEqual(stats!.distribution, [{ rounds: 2, tasks: 1, passed: 1 }]);
    assert.equal(stats!.reviewers.tokens, 232);
    assert.equal(stats!.repeats.tokens, 204);
    assert.equal(stats!.total.tokens, 336);
    assert.equal(stats!.firstPassed, 0);
    assert.equal(stats!.repeatPassed, 1);
    assert.equal(stats!.missingUsage, 0);
    assert.equal(done.tasks[0]!.first.tokens, 24);
    const abort = new AbortController();
    abort.abort();
    await assert.rejects(history.read(abort.signal), { name: "AbortError" });
  });

  test(`${name}: a real supervisor panel revises then passes; reviewer generations and repairs are separate`, async t => {
    const { archive, create } = fixture(t);
    const store = create("panel");
    const h = mkSup({ store, rootId: store.rootId });
    t.after(async () => { await h.sup.shutdown(); rmSync(h.dir, { recursive: true, force: true }); });
    const gate = { prompt: "check", thinkingLevel: "off", reviewers: [1, 2].map(() => ({ model: { provider: "p", id: "m" } })) };
    const g = await h.sup.spawn("governor", { taskName: "panel", message: "work", profile: "reader", gate }, "spawn");
    const writer = h.byAgent(g.agentId)[0]!;
    const panel = h.sup.list("governor").filter(v => v.managedGateFor === g.taskRunId);
    assert.equal(panel.length, 2);
    for (const [i, input] of [5, 15].entries()) {
      writer.settle("succeeded", `candidate ${i}`);
      await until(() => panel.every(r => h.byAgent(r.id)[i]?.initText != null));
      for (const [j, member] of panel.entries()) {
        const verdict = i === 0 && j === 0 ? revise("candidate-1") : approve(`candidate-${i + 1}`);
        const decision = await h.byAgent(member.id)[i]!.call("submit_gate_decision", verdict, { input, output: 3, cost: input, unknown: false });
        assert.equal(decision.isError, false);
      }
      if (i === 0) await until(() => writer.delivered.length === 1);
    }
    await until(() => terminals(h.sup, g.taskRunId).length === 1);
    const [stats] = gatePeriods(await new ProfileGates(archive).read(new AbortController().signal), 10, Date.now());
    assert.deepEqual(stats!.distribution, [{ rounds: 2, tasks: 1, passed: 1 }]);
    assert.equal(stats!.initial.tokens, 2);
    assert.equal(stats!.repairs.tokens, 2);
    assert.equal(stats!.reviewers.tokens, 52);
    assert.equal(stats!.repeats.tokens, 36);
    assert.equal(stats!.reviewers.cost, 40);
    assert.equal(stats!.repeats.cost, 30);
    assert.equal(stats!.total.tokens, 56);
    assert.equal(stats!.total.missingCost, false);
  });
}

contract("in memory", t => {
  const stores: RunStore[] = [];
  return { archive: new InMemoryJournalArchive(stores), create(id) {
    const store = new InMemoryRunStore(id);
    stores.push(store);
    t.after(() => store.close());
    return store;
  } };
});

function files(t: TestContext): Fixture & { dir: string } {
  const dir = mkdtempSync(join(tmpdir(), "gate-history-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return { dir, archive: new FileJournalArchive(dir), create(id) {
    const store = new FileRunStore(join(dir, id), id);
    t.after(() => store.close());
    return store;
  } };
}

contract("files", files);

test("history ignores an uncommitted tail without recovering the store; a corrupt session cannot contribute a partial result", async t => {
  const { dir, archive, create } = files(t);
  for (const id of ["active", "damaged"]) {
    const store = create(id);
    store.append("gate.registered", { ...registration, taskText: "λ".repeat(300000) });
    store.append("task.terminal", { ...terminal, outcome: "interrupted" });
    store.append("root.init", { marker: "check" });
  }
  const history = new ProfileGates(archive);
  const signal = new AbortController().signal;
  const active = join(dir, "active", "journal.log");
  appendFileSync(active, "not committed");
  const bytes = readFileSync(active);
  assert.equal((await history.read(signal)).tasks.length, 2);
  assert.deepEqual(readFileSync(active), bytes);
  const damaged = join(dir, "damaged", "journal.log");
  writeFileSync(damaged, readFileSync(damaged, "utf8").replace("check", "wrong"));
  const result = await history.read(signal);
  assert.equal(result.tasks.length, 1);
  assert.equal(result.unreadable, 1);
});

test("periods select by final settlement and include whole tasks, including the boundary and the long tail", () => {
  const now = Date.UTC(2026, 11, 12);
  const journal = new GateJournal();
  let seq = 0;
  for (const [i, hours] of [0, 1, 2, 25, 169].entries()) {
    const finished = now - hours * HOUR_MS;
    const emit = (kind: JournalKind, body: object, at: number) => journal.accept({ seq: ++seq, at: new Date(at).toISOString(), kind, body: { ...body, taskRunId: String(i) } });
    const start = finished - (i + 1) * HOUR_MS;
    emit("gate.registered", registration, start);
    for (let round = 1; round <= i + 1; round++) {
      emit("gate.round_admitted", { ...admitted, round }, start);
      emit("usage.reported", { ...usage, generation: round }, start);
    }
    emit("task.terminal", terminal, finished);
  }
  const history = { tasks: journal.finish(), unreadable: 0 };
  const [last, ...windows] = gatePeriods(history, 3, now);
  assert.equal(last!.count, 3);
  assert.equal(last!.total.tokens, 6 * 24);
  assert.equal(last!.timing!.p50, 2 * HOUR_MS);
  assert.equal(last!.timing!.p90, 2.8 * HOUR_MS);
  for (const [index, period] of WINDOWS.entries()) {
    const selected = history.tasks.filter(t => now - t.finished <= period.ms);
    assert.equal(windows[index]!.count, selected.length);
    assert.equal(windows[index]!.total.tokens, selected.reduce((n, t) => n + t.rounds * 24, 0));
  }
  assert.deepEqual(gatePeriods(history, 10, now)[0]!.distribution.at(-1), { rounds: 4, tasks: 2, passed: 2 });
});

test("resumed panel, late receipt, incomplete amounts and a pre-review failure", () => {
  const journal = new GateJournal();
  let seq = 0;
  const emit = (kind: JournalKind, body: object) => journal.accept({ kind, body: { ...body }, seq: ++seq, at: new Date(seq * 1000).toISOString() });
  emit("gate.registered", registration);
  emit("generation.started", { ...terminal, generation: 1 });
  emit("usage.reported", { ...usage, agentId: main, cost: null });
  emit("gate.round_admitted", admitted);
  const session = { ...admitted, reviewerId: reviewer };
  emit("gate.review_session", session);
  emit("usage.reported", { ...usage, unknown: true });
  emit("gate.review_session", session);
  emit("usage.reported", { ...usage, generation: 2 });
  emit("generation.started", { ...terminal, generation: 2, repair: true });
  emit("usage.reported", { ...usage, agentId: main, generation: 2, cost: 3 });
  emit("gate.round_admitted", { ...admitted, round: 2 });
  emit("gate.review_session", { ...session, round: 2 });
  emit("usage.reported", { ...usage, generation: 3 });
  emit("usage.reported", { ...usage, generation: 1, late: true });
  emit("usage.reported", { ...usage, agentId: main, late: true, external: true, input: 4, generation: 1 });
  emit("task.terminal", terminal);
  emit("gate.registered", { ...registration, taskRunId: "fail" });
  emit("generation.started", { ...terminal, taskRunId: "fail", generation: 3 });
  emit("task.terminal", { ...terminal, taskRunId: "fail", outcome: "failed" });
  const [stats] = gatePeriods({ tasks: journal.finish(), unreadable: 0 }, 5, Date.now());
  assert.equal(stats!.initial.tokens, 32);
  assert.equal(stats!.repairs.tokens, 24);
  assert.equal(stats!.reviewers.tokens, 96);
  assert.equal(stats!.repeats.tokens, 24);
  assert.equal(stats!.repeats.missingCost, false);
  assert.equal(stats!.initial.missingCost, true);
  assert.equal(stats!.reviewers.missingTokens, true);
  assert.equal(stats!.missingUsage, 2);
  assert.equal(stats!.timing!.count, 1);
  assert.deepEqual(stats!.distribution, [{ rounds: 0, tasks: 1, passed: 0 }, { rounds: 2, tasks: 1, passed: 1 }]);
});

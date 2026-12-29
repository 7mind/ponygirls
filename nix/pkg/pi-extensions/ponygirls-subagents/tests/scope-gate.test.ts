import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import { OBSERVATION_DEADLINE_MS, ProcessWorkspaceObserver, type WorkspaceFacts } from "../src/observations.ts";
import test, { type TestContext } from "node:test";
import { MAX_SCOPE_REF_BYTES } from "../src/scope.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const writer = { taskName: "write", message: "work", profile: "writer", isolation: "none" } as const;
const gate = { ...gateSpec(), enforceScope: {} };
const command = { id: "scope", command: "build" };

function fixture(t: TestContext) {
  const repo = testDir("scope-repo-"), dir = testDir("scope-journal-");
  const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=test", "-c", "user.email=test@example.invalid", ...args],
    { cwd: repo, timeout: 5000, encoding: "utf8" }).trim();
  git("init", "-q");
  git("commit", "-qm", "initial", "--allow-empty");
  const open = (store: InMemoryRunStore) => {
    const h = mkSup({ dir, store, governor: () => ({ ...testGovernor(), cwd: repo }), workspace: new GitWorkspaceManager(),
      policy: p => { p.gateBypassAllowed = true; } });
    t.after(() => h.sup.shutdown());
    return h;
  };
  const store = new InMemoryRunStore("root-1");
  return { ...open(store), open, store, repo, git };
}

async function reviewer(h: ReturnType<typeof mkSup>, run: string, generation: number) {
  const id = h.sup.gateController.inspect(run)!.reviewerIds[0]!;
  await until(() => !!h.byAgent(id)[generation]?.initText);
  return h.byAgent(id)[generation]!;
}

test("scope gates reject unusable workspaces, id collisions and revision expressions before allocation", async t => {
  const { sup } = mkSup({});
  t.after(() => sup.shutdown());
  const scoped = { ...writer, gate, scope: [] };
  for (const isolation of ["worktree", "none"] as const) {
    await assert.rejects(sup.spawn("governor", { ...scoped, isolation }, "spawn"), /INVALID: .*Git/);
  }
  await assert.rejects(sup.spawn("governor", { ...scoped, isolation: "sandbox" }, "spawn"), /INVALID: .*sandbox/);
  await assert.rejects(sup.spawn("governor", { ...writer, gate }, "spawn"), /INVALID: .*scope/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", gate }, "spawn"), /INVALID: .*writer/);
  const h = fixture(t);
  for (const ref of ["", "--help", "a b", "a..b", "a~", "a^2", "a@{1}", "a:b", "refs//a", "a.lock", "a/.b", "a\n"]) {
    await assert.rejects(h.sup.spawn("governor", { ...scoped, gate: { ...gate, enforceScope: { ref } } }, "spawn"), /INVALID/);
  }
  await assert.rejects(h.sup.spawn("governor", { ...scoped, gate: { ...gate, checks: [command] } }, "spawn"), /INVALID/);
  assert.deepEqual(h.sup.list("governor"), []);
});

test("scope ref registration accepts the byte limit but rejects one extra byte before allocation", async t => {
  const { sup } = fixture(t);
  const spawn = (ref: string) => sup.spawn("governor", { ...writer, scope: [], gate: { ...gate, enforceScope: { ref } } }, "spawn");
  const prefix = "refs/heads/é";
  const ref = prefix + "a".repeat(MAX_SCOPE_REF_BYTES - Buffer.byteLength(prefix));
  await assert.rejects(spawn(ref + "a"), /INVALID/);
  assert.deepEqual(sup.list("governor"), []);
  await spawn(ref);
});

test("legacy scope command evidence is byte-identical; followup and retry cannot add enforcement without a scope", async t => {
  const h = fixture(t);
  const stdout = "compiled";
  h.executors.host.handler = () => ({ exitCode: 0, stdout, stderr: "", signal: null, timedOut: false, truncated: false });
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate: { ...gateSpec(), checks: [command] } }, "spawn");
  h.byAgent(agentId)[0]!.settle();
  const panel = await reviewer(h, taskRunId, 0);
  const { records } = h.store.readSince(0, 100);
  const registration = records.find(r => r.kind === "gate.registered")!;
  assert.equal(Object.hasOwn(registration.body.spec as object, "enforceScope"), false);
  const evidence = records.find(r => r.kind === "gate.evidence")!;
  assert.equal(JSON.stringify(evidence.body), JSON.stringify({ agentId, taskRunId, round: 1, evidence: [{ id: command.id, exitCode: 0, output: stdout }] }));
  await panel.decide(approve("candidate-1"));
  await until(() => h.sup.quiescent(agentId));
  assert.deepEqual(terminals(h.sup, taskRunId), ["passed"]);
  assert.equal(h.executors.host.specs.length, 2);
  await assert.rejects(h.sup.sendMessage("governor", agentId, "task", "next", { gate }, "followup"), /INVALID: .*scope/);
  await assert.rejects(h.sup.manageGate("governor", { kind: "retry_review", taskRunId, candidateId: "candidate-1", gate }, "retry"), /INVALID: .*scope/);
  await h.sup.shutdown();
  const reopened = h.open(h.store);
  await reopened.sup.recover();
  assert.deepEqual(terminals(reopened.sup, taskRunId), ["passed"]);
  assert.deepEqual(scopeResult(reopened, taskRunId), scopeResult(h, taskRunId));
  assert.equal(reopened.executors.host.specs.length, 0);
});

type Harness = ReturnType<typeof mkSup>;

function scopeResult(h: Harness, run: string) {
  const task = h.sup.gateController.inspect(run)!;
  const results = task.evidence.filter(e => e.id === "scope" && e.round === task.roundsAdmitted);
  assert.equal(results.length, 1);
  return results[0]!;
}

async function decide(h: Harness, run: string, generation: number) {
  const panel = await reviewer(h, run, generation);
  await panel.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, run).length > 0);
  return h.sup.runStore.readSince(0, 1000).records.find(r => r.kind === "task.terminal" && r.body.taskRunId === run)!.body;
}

async function bypass(h: Harness, run: string) {
  const linked = await h.sup.manageGate("governor", { kind: "bypass", taskRunId: run, candidateId: "candidate-1", reason: "accepted" }, "bypass");
  assert.deepEqual(terminals(h.sup, linked.taskRunId), ["gate_bypassed"]);
  const task = h.sup.gateController.inspect(linked.taskRunId)!;
  return h.sup.read("governor", task.agentId, "result", 0, 1, linked.taskRunId).result!.detail;
}

test("all kinds of Git-visible change fail outside scope; approval cannot rescue them, bypass preserves evidence", async t => {
  const h = fixture(t);
  const put = (name: string) => writeFileSync(join(h.repo, name), "content");
  put("tracked");
  writeFileSync(join(h.repo, ".gitignore"), "ignored\n");
  h.git("add", ".");
  h.git("commit", "-qm", "base");
  const base = h.git("rev-parse", "HEAD");
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate, scope: ["inside*"] }, "spawn");
  put("committed");
  h.git("add", "committed");
  h.git("commit", "-qm", "change");
  put("staged");
  h.git("add", "staged");
  writeFileSync(join(h.repo, "tracked"), "edit");
  put("untracked");
  put("ignored");
  put("inside-1");
  h.byAgent(agentId)[0]!.settle();
  const result = await decide(h, taskRunId, 0);
  const check = scopeResult(h, taskRunId);
  assert.equal(check.exitCode, 1);
  assert.ok(check.output.includes(base));
  assert.deepEqual(check.output.split("\n").slice(1), ["committed", "staged", "tracked", "untracked"]);
  assert.equal(result.outcome, "gate_error");
  assert.match(String(result.detail), /GATE_INVALID_APPROVAL: .*scope/);
  assert.match(await bypass(h, taskRunId), /scope.*exit 1/);
  assert.equal(h.executors.host.specs.length, 0);
});

test("evidence retains the same escaped twenty long names and overflow as facts, without ordinary check truncation", async t => {
  const h = fixture(t);
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate, scope: [] }, "spawn");
  for (let n = 0; n < 23; n++) writeFileSync(join(h.repo, `${n}\n\u202e${"z".repeat(200)}`), "");
  h.byAgent(agentId)[0]!.settle();
  await decide(h, taskRunId, 0);
  const [header, ...paths] = scopeResult(h, taskRunId).output.split("\n");
  assert.match(header!, /23.*3/);
  assert.equal(paths.length, 20);
  const facts = () => h.store.readSince(0, 200).records.find(r => r.kind === "task.facts" && r.body.taskRunId === taskRunId);
  await until(() => !!facts());
  const workspace = facts()!.body.workspace as WorkspaceFacts;
  assert.deepEqual(paths, workspace.outsideScope);
  assert.equal(workspace.outsideOmitted, 3);
});

test("a merged line needs a ref; resolve before commands, pin across restart, retry afresh and leave facts alone", async t => {
  const h = fixture(t);
  const base = h.git("rev-parse", "HEAD");
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate, scope: ["inside"] }, "spawn");
  h.git("switch", "-qc", "line");
  writeFileSync(join(h.repo, "upstream"), "line");
  h.git("add", ".");
  h.git("commit", "-qm", "line");
  const line = h.git("rev-parse", "HEAD");
  h.git("switch", "-qc", "work", base);
  writeFileSync(join(h.repo, "inside"), "change");
  h.git("add", ".");
  h.git("commit", "-qm", "work");
  h.git("merge", "-qm", "merge", "line");
  const head = h.git("rev-parse", "HEAD");
  h.byAgent(agentId)[0]!.settle();
  assert.equal((await decide(h, taskRunId, 0)).outcome, "gate_error");
  assert.match(scopeResult(h, taskRunId).output, /upstream/);
  h.executors.host.handler = () => {
    h.git("branch", "-f", "line", base);
    return { exitCode: 0, stdout: "", stderr: "", signal: null, timedOut: false, truncated: false };
  };
  const moving = { ...gateSpec(), enforceScope: { ref: "line" }, checks: [{ id: "advance", command: "advance" }] };
  const retry = await h.sup.manageGate("governor", { kind: "retry_review", taskRunId, candidateId: "candidate-1", gate: moving }, "ref");
  await reviewer(h, retry.taskRunId, 1);
  assert.equal(h.git("rev-parse", "line"), base);
  assert.deepEqual(scopeResult(h, retry.taskRunId).scopeSnapshot, { head, base: line });
  await h.sup.shutdown();
  const resumed = h.open(h.store);
  await resumed.sup.recover();
  await resumed.sup.manageGate("governor", { kind: "resume_review", taskRunId: retry.taskRunId, reviewId: "review-1" }, "resume");
  assert.equal((await decide(resumed, retry.taskRunId, 0)).outcome, "passed");
  assert.equal(resumed.executors.host.specs.length, 1);
  const facts = () => h.store.readSince(0, 500).records.find(r => r.kind === "task.facts" && r.body.taskRunId === retry.taskRunId);
  await until(() => !!facts());
  assert.deepEqual((facts()!.body.workspace as WorkspaceFacts).outsideScope, ["upstream"]);
  const fresh = await resumed.sup.manageGate("governor", { kind: "retry_review", taskRunId: retry.taskRunId, candidateId: "candidate-1", gate: null }, "fresh");
  assert.equal((await decide(resumed, fresh.taskRunId, 1)).outcome, "gate_error");
  assert.deepEqual(scopeResult(resumed, fresh.taskRunId).scopeSnapshot, { head, base });
});

test("even an empty commit changing only HEAD cannot retarget approval", async t => {
  const h = fixture(t);
  const { agentId } = await h.sup.spawn("governor", { ...writer, scope: ["allowed"] }, "spawn");
  const main = h.byAgent(agentId)[0]!;
  main.settle();
  await until(() => h.sup.quiescent(agentId));
  const next = await h.sup.sendMessage("governor", agentId, "task", "next", { gate }, "followup");
  writeFileSync(join(h.repo, "allowed"), "x");
  main.settle();
  await reviewer(h, next.taskRunId!, 0);
  assert.equal(scopeResult(h, next.taskRunId!).exitCode, 0);
  h.git("commit", "-qm", "empty", "--allow-empty");
  const result = await decide(h, next.taskRunId!, 0);
  assert.equal(result.outcome, "gate_error");
  assert.match(String(result.detail), /scope.*HEAD/);
});

test("recovery before evidence synthesizes a failure, never a new observation, and permits bypass", async t => {
  const h = fixture(t);
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate, scope: [] }, "spawn");
  h.byAgent(agentId)[0]!.settle();
  await reviewer(h, taskRunId, 0);
  const store = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.store.readSince(0, 100).records) {
    if (kind === "gate.evidence") break;
    store.append(kind, body);
  }
  await h.sup.shutdown();
  const resumed = h.open(store);
  const checks = t.mock.method(resumed.sup, "runScopeCheck");
  await resumed.sup.recover();
  await resumed.sup.manageGate("governor", { kind: "resume_review", taskRunId, reviewId: "review-1" }, "resume");
  const result = await decide(resumed, taskRunId, 0);
  assert.equal(result.outcome, "gate_error");
  assert.match(String(result.detail), /scope/);
  assert.equal(checks.mock.callCount(), 0);
  assert.equal(scopeResult(resumed, taskRunId).exitCode, 1);
  assert.match(await bypass(resumed, taskRunId), /scope.*no recorded result/);
});

for (const failure of ["error", "timeout"] as const) test(`observation ${failure} fails closed once and cannot leak stderr`, async t => {
  const h = fixture(t);
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate, scope: [] }, "spawn");
  const started = Promise.withResolvers<AbortSignal>();
  const observe = t.mock.method(ProcessWorkspaceObserver.prototype, "observe", async (_input: unknown, signal: AbortSignal) => {
    started.resolve(signal);
    if (failure === "error") throw new Error("private stderr");
    return new Promise<WorkspaceFacts>(() => {});
  });
  t.mock.timers.enable({ apis: ["setTimeout"] });
  h.byAgent(agentId)[0]!.settle();
  const signal = await started.promise;
  if (failure === "timeout") {
    t.mock.timers.tick(OBSERVATION_DEADLINE_MS - 1);
    assert.equal(signal.aborted, false);
    t.mock.timers.tick(1);
    assert.equal(signal.aborted, true);
  }
  t.mock.timers.reset();
  await reviewer(h, taskRunId, 0);
  assert.equal(observe.mock.callCount(), 1);
  observe.mock.restore();
  const check = scopeResult(h, taskRunId);
  assert.equal(check.exitCode, 1);
  assert.doesNotMatch(check.output, /private stderr/);
  assert.equal((await decide(h, taskRunId, 0)).outcome, "gate_error");
});

test("missing and ambiguous refs fail; exact refs, short tags and full ids select Git's merge base even in a criss-cross", async t => {
  const h = fixture(t);
  const tree = h.git("rev-parse", "HEAD^{tree}");
  const commit = (name: string, ...parents: string[]) => h.git("commit-tree", tree, "-m", name, ...parents.flatMap(id => ["-p", id]));
  const left = commit("left", "HEAD"), right = commit("right", "HEAD");
  const other = commit("other", right, left);
  h.git("reset", "--hard", commit("head", left, right));
  h.git("branch", "both", other);
  h.git("tag", "both", other);
  h.git("tag", "-am", "tag", "unique", other);
  const chosen = h.git("merge-base", "HEAD", other);
  const tagObject = h.git("rev-parse", "refs/tags/unique");
  const hexName = "a".repeat(other.length === 40 ? 64 : 40);
  h.git("tag", hexName, other);
  let i = 0;
  async function check(ref: string) {
    i++;
    const spec = { ...gateSpec(), enforceScope: { ref } };
    const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, taskName: `writer-${i}`, gate: spec, scope: [] }, `spawn-${i}`);
    h.byAgent(agentId)[0]!.settle();
    await decide(h, taskRunId, 0);
    return scopeResult(h, taskRunId);
  }
  const missing = await check("missing"), ambiguous = await check("both");
  assert.equal(missing.exitCode, 1);
  assert.equal(ambiguous.exitCode, 1);
  assert.notEqual(missing.output, ambiguous.output);
  assert.equal((await check(tagObject)).exitCode, 1);
  const single = await check(chosen);
  assert.equal(single.exitCode, 0);
  assert.equal(single.scopeSnapshot!.base, chosen);
  for (const ref of ["unique", "refs/heads/both", other, hexName]) {
    const multiple = await check(ref);
    assert.equal(multiple.exitCode, 0);
    assert.deepEqual(multiple.scopeSnapshot, single.scopeSnapshot);
    assert.notEqual(multiple.output, single.output);
  }
});

import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { InMemoryRunStore } from "../src/store.ts";
import { MAX_RECORDED_TASKS, RunTaskSummaries } from "../src/run-tasks.ts";
import { dirname, join } from "node:path";
import { execFileSync } from "node:child_process";
import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { resolveExe } from "../src/sandbox.ts";
import { InMemoryWorkspaceObserver, OBSERVATION_DEADLINE_MS, ProcessWorkspaceObserver, type WorkspaceFacts, type TaskFacts } from "../src/observations.ts";
import { testDir } from "./test-dirs.ts";
import { MAX_SCOPE_PATTERNS, MAX_SCOPE_PATTERN_BYTES } from "../src/scope.ts";
import { DummyWorkspaceManager, GitWorkspaceManager } from "../src/workspace.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { Supervisor } from "../src/supervisor.ts";
import { approve, CtlWorker, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { TEST_GOVERNOR_CWD, testGovernor, until } from "./fake-worker.ts";

const writer = { profile: "writer", taskName: "write", message: "work", isolation: "none" } as const;

test("scope rejects invalid patterns, readers and non-Git writers before reserving an identity", async t => {
  const workspace = new DummyWorkspaceManager();
  const { sup } = mkSup({ workspace });
  t.after(() => sup.shutdown());
  await assert.rejects(sup.spawn("governor", { ...writer, scope: [] }, "scope"), /INVALID/);
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "c0" };
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", scope: [] }, "scope"), /INVALID/);
  for (const scope of [null, "x", [1], [""], ["/x"], ["C:\\bad"], ["dir/../x"], ["x\0y"], ["[z-a]"],
    Array(MAX_SCOPE_PATTERNS + 1).fill("*"), ["é".repeat(MAX_SCOPE_PATTERN_BYTES)]]) {
    await assert.rejects(sup.spawn("governor", { ...writer, scope: scope as string[] }, "scope"), /INVALID/);
  }
  assert.deepEqual(sup.list("governor"), []);
  await sup.spawn("governor", { ...writer, scope: [] }, "scope");
  await assert.rejects(sup.spawn("governor", writer, "scope"), /DUPLICATE_REQUEST/);
});

test("nested spawn snapshots scope rather than dropping it or taking a mutable reference", async t => {
  const workspace = new DummyWorkspaceManager();
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "c0" };
  const { sup, byAgent } = mkSup({ workspace, policy: p => { p.nesting = true; p.maxDepth = 2; } });
  t.after(() => sup.shutdown());
  const parent = await sup.spawn("governor", writer, "parent");
  const scope = ["src/**"];
  const result = await byAgent(parent.agentId)[0]!.call("spawn_agent", { task_name: "nested", profile: "writer", message: "go", isolation: "none", scope });
  assert.equal(result.isError, false, result.content);
  scope.push("*");
  const spawns = sup.runStore.readSince(0, 100).records.filter(r => r.kind === "agent.spawned");
  assert.equal(Object.hasOwn(spawns[0]!.body, "scope"), false);
  assert.deepEqual(spawns[1]!.body.scope, ["src/**"]);
});

test("run summaries retain repair generations, count failures beyond the cap and flag missing outcomes", () => {
  const store = new InMemoryRunStore("run");
  const summaries = new RunTaskSummaries();
  const intent = (operationId: string, generation: number, taskRunId: string) => {
    summaries.record(store.append("tool.intent", { taskRunId, generation, operationId, tool: "bg_task", backgroundId: operationId, label: "test" }));
  };
  intent("unconfirmed", 1, "lost");
  for (let i = 0; i <= MAX_RECORDED_TASKS; i++) {
    const operationId = String(i);
    intent(operationId, i + 1, "repaired");
    const failed = i === MAX_RECORDED_TASKS;
    summaries.record(store.append("tool.outcome", { operationId, backgroundId: operationId, state: failed ? "failed" : "completed", exitCode: failed ? 1 : 0, durationMs: i }));
  }
  const repaired = summaries.take("repaired")!;
  assert.equal(repaired.tasks.length, MAX_RECORDED_TASKS);
  assert.equal(repaired.tasksOmitted, 1);
  assert.equal(repaired.tasksFailed, 1);
  const lost = summaries.take("lost")!;
  assert.equal(lost.tasksIncomplete, true);
  assert.equal(lost.tasksFailed, null);
  assert.equal(lost.tasks[0]!.state, "uncertain");
});

function git(cwd: string, ...args: string[]) {
  return execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=test@example.com", ...args], { cwd, encoding: "utf8", timeout: 5000 }).trim();
}

function checkout() {
  const dir = testDir("facts-");
  const repo = join(dir, "repo");
  mkdirSync(repo);
  git(repo, "init", "-q");
  writeFileSync(join(repo, "base"), "file");
  git(repo, "add", ".");
  git(repo, "commit", "-qm", "base");
  return { dir, repo, base: git(repo, "rev-parse", "HEAD") };
}

test("same Git head can be clean or dirty; overflow and hostile names remain countable", async () => {
  const { dir, repo, base } = checkout();
  const wt = new GitWorkspaceManager().allocateWriter("repo", repo, base, join(dir, "writers"));
  const input = { git: { workTree: wt.worktreePath, gitDir: wt.gitDir, baseCommit: base }, shared: false };
  const observer = new ProcessWorkspaceObserver(dirname(resolveExe("git")));
  const signal = AbortSignal.timeout(5000);
  assert.deepEqual(await observer.observe(input, signal), { base, head: base, shared: false, dirty: 0, changed: 0 });
  for (let i = 0; i < 25; i++) writeFileSync(join(wt.worktreePath, `untracked-${i}`), "new");
  writeFileSync(join(wt.worktreePath, "a\n\x1b\u202e"), "unsafe");
  rmSync(join(wt.worktreePath, "base"));
  const unscoped = await observer.observe(input, signal);
  assert.deepEqual(unscoped, { base, head: base, shared: false, dirty: 27, changed: 27 });
  const scoped = await observer.observe({ ...input, scope: [] }, signal);
  assert.equal(scoped.outsideScope!.length, 20);
  assert.equal(scoped.outsideOmitted, 7);
  assert.doesNotMatch(scoped.outsideScope![0]!, /[\n\x1b\u202e]/);
  writeFileSync(join(wt.worktreePath, ".git"), `gitdir: ${join(repo, ".git")}\n`);
  await assert.rejects(observer.observe(input, signal));
});

function observed(sup: Supervisor, run: string): TaskFacts | undefined {
  const records = sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "task.facts" && r.body.taskRunId === run);
  assert.ok(records.length <= 1);
  return records[0]?.body as unknown as TaskFacts | undefined;
}

function controlled(t: TestContext, gitWorkspace: boolean) {
  const workspace = new DummyWorkspaceManager();
  if (gitWorkspace) workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "a".repeat(40) };
  const observer = new InMemoryWorkspaceObserver();
  const workers: CtlWorker[] = [];
  const sup = new Supervisor({ workspace, workspaceObserver: observer, governor: testGovernor, policy: defaultSupervisorPolicy(),
    rootId: "facts", rootDir: testDir("facts-controlled-"), workerFactory: ({ agentId }) => {
      const worker = new CtlWorker(agentId);
      workers.push(worker);
      return worker;
    } });
  t.after(() => sup.shutdown());
  return { sup, byAgent: (id: string) => workers.filter(w => w.agentId === id), observer };
}

const turn = () => new Promise<void>(resolve => setImmediate(resolve));

test("a throwing observer cannot change settlement records, order or joins compared with no observation", async t => {
  const settle = async (gitWorkspace: boolean, profile: "reader" | "writer") => {
    const { sup, byAgent, observer } = controlled(t, gitWorkspace);
    observer.handler = () => { throw new Error("must not escape"); };
    const run = await sup.spawn("governor", { ...writer, profile }, "work");
    const before = sup.runStore.durableSeq();
    const wait = sup.wait("governor", before, 1000, [{ agentId: run.agentId, taskRunId: run.taskRunId }], "all_settled");
    byAgent(run.agentId)[0]!.settle("succeeded", "finished");
    await sup.serialized(() => {});
    assert.deepEqual(terminals(sup, run.taskRunId), ["succeeded"]);
    assert.equal((await wait).reason, "settled");
    assert.equal(observer.calls.length, 0);
    const records = sup.runStore.readSince(before, 100).records;
    assert.deepEqual(records.find(r => r.kind === "task.terminal")!.body,
      { agentId: run.agentId, taskRunId: run.taskRunId, outcome: "succeeded", preview: "finished", detail: "" });
    await turn();
    if (gitWorkspace && profile === "writer") assert.deepEqual(observed(sup, run.taskRunId)?.workspace, { unavailable: "workspace unavailable" });
    else {
      assert.equal(observer.calls.length, 0);
      assert.equal(observed(sup, run.taskRunId), undefined);
    }
    return records.map(r => r.kind);
  };
  const baseline = await settle(false, "writer");
  assert.deepEqual(await settle(true, "writer"), baseline);
  assert.deepEqual(await settle(true, "reader"), baseline);
});

for (const end of ["resolve", "reject", "timeout", "shutdown", "close"] as const) {
  test(`pending facts never hold dispatch and finish once on ${end}`, async t => {
    const { sup, byAgent, observer } = controlled(t, true);
    const result = Promise.withResolvers<WorkspaceFacts>();
    let aborted = false;
    observer.handler = async (_, signal) => {
      signal.addEventListener("abort", () => { aborted = true; });
      return result.promise;
    };
    const run = await sup.spawn("governor", writer, "first");
    const w = byAgent(run.agentId)[0]!;
    t.mock.timers.enable({ apis: ["setTimeout"] });
    w.settle();
    await sup.serialized(() => {});
    await turn();
    assert.deepEqual(terminals(sup, run.taskRunId), ["succeeded"]);
    assert.equal(observer.calls.length, 1);
    assert.equal(sup.read("governor", run.agentId, "status", 0, 1, null).status.lastFacts?.pending, true);
    const next = end === "close" ? null : await sup.sendMessage("governor", run.agentId, "task", "next", {}, "queue");
    assert.equal(w.taskRunId, next ? next.taskRunId : run.taskRunId);
    const peer = await sup.spawn("governor", { ...writer, profile: "reader", taskName: "peer" }, "peer");
    byAgent(peer.agentId)[0]!.settle();
    await turn();
    assert.deepEqual(terminals(sup, peer.taskRunId), ["succeeded"]);
    assert.equal(OBSERVATION_DEADLINE_MS, 5000);
    t.mock.timers.tick(OBSERVATION_DEADLINE_MS - 1);
    await turn();
    assert.equal(w.taskRunId, next ? next.taskRunId : run.taskRunId);
    assert.equal(observed(sup, run.taskRunId), undefined);
    const answer = { head: "b".repeat(40), base: "a".repeat(40), changed: 1, dirty: 0, shared: true };
    if (end === "timeout") t.mock.timers.tick(1);
    if (end === "shutdown") await sup.shutdown();
    if (end === "close") await sup.close("governor", run.agentId, "close");
    if (end === "reject") result.reject(new Error("git stderr"));
    if (end === "resolve" || end === "close") result.resolve(answer);
    await turn();
    assert.equal(aborted, end === "timeout" || end === "shutdown" || end === "reject");
    assert.equal(observed(sup, run.taskRunId)?.overlapped, next ? true : undefined);
    assert.equal(sup.read("governor", run.agentId, "status", 0, 1, null).status.lastFacts?.overlapped, next ? true : undefined);
    assert.equal(sup.list("governor").find(v => v.id === run.agentId)!.lastFacts?.overlapped, next ? true : undefined);
    const expected = end === "reject" ? { unavailable: "workspace unavailable" }
      : end === "timeout" || end === "shutdown" ? { unavailable: end } : answer;
    assert.deepEqual(observed(sup, run.taskRunId)?.workspace, expected);
    result.resolve(answer);
    await turn();
    assert.deepEqual(observed(sup, run.taskRunId)?.workspace, expected);
  });
}

test("a real worktree reports committed and dirty changes against allocation, not the writer's claimed head", async t => {
  const { dir, repo, base } = checkout();
  const { sup, byAgent } = mkSup({ dir: join(dir, "session"), workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...writer, isolation: "worktree", scope: ["src/**/*.{ts,js}"] }, "write");
  const root = run.workdir;
  mkdirSync(join(root, "src"));
  writeFileSync(join(root, "src", "a.ts"), "source");
  git(root, "add", ".");
  git(root, "commit", "-qm", "scoped");
  writeFileSync(join(root, "outside"), "out");
  git(root, "add", ".");
  git(root, "commit", "-qm", "outside");
  const head = git(root, "rev-parse", "HEAD");
  writeFileSync(join(root, "base"), "modified");
  writeFileSync(join(root, "new"), "untracked");
  const w = byAgent(run.agentId)[0]!;
  w.settle("succeeded", "HEAD is " + base);
  await until(() => !!observed(sup, run.taskRunId));
  assert.equal(Object.hasOwn(observed(sup, run.taskRunId)!, "overlapped"), false);
  assert.deepEqual(observed(sup, run.taskRunId)?.workspace, {
    base, head, changed: 4, dirty: 2, shared: false, outsideScope: ["base", "new", "outside"], outsideOmitted: 0,
  });
  const counts = { head: head.slice(0, 12), clean: false, changed: 4, shared: false, outside: 3, tasksFailed: 0 };
  assert.deepEqual(sup.refs.list(sup.listWithCapacity("governor")).agents[0]!.lastFacts, counts);
  assert.deepEqual(sup.refs.read(sup, "governor", { target: run.agentId, view: "status" }).status.lastFacts,
    { ...counts, outsideScope: ["base", "new", "outside"], outsideOmitted: 0 });
});

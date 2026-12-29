import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { FileRunStore, InMemoryRunStore } from "../src/store.ts";
import { MAX_RECORDED_TASKS, RunTaskSummaries } from "../src/run-tasks.ts";
import { basename, dirname, join } from "node:path";
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, realpathSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { resolveExe } from "../src/sandbox.ts";
import { InMemoryWorkspaceObserver, OBSERVATION_DEADLINE_MS, ProcessWorkspaceObserver, type WorkspaceFacts, type TaskFacts } from "../src/observations.ts";
import { testDir } from "./test-dirs.ts";
import { MAX_SCOPE_PATTERNS, MAX_SCOPE_PATTERN_BYTES } from "../src/scope.ts";
import { DummyWorkspaceManager, GitWorkspaceManager } from "../src/workspace.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { Supervisor, TOOL_RESULT_MAX } from "../src/supervisor.ts";
import { approve, CtlWorker, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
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
  const feed = sup.runs("governor", new AbortController().signal, () => true);
  const child = feed.read(0, 100).events.find(e => e.kind === "agent.spawned" && e.agentId !== parent.agentId);
  assert.ok(child?.kind === "agent.spawned");
  assert.equal(child.origin.from, parent.agentId);
  assert.equal(child.origin.fromTaskRunId, parent.taskRunId);
  assert.equal(child.shared, true);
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
  const input = { git: { workTree: wt.worktreePath, gitDir: wt.gitDir, baseCommit: base }, managed: true, shared: false };
  const observer = new ProcessWorkspaceObserver({ PATH: dirname(resolveExe("git")) });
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

test("an untracked path ignored only by the user's Git configuration is not dirty or outside scope", async () => {
  const { dir, repo, base } = checkout();
  const wt = new GitWorkspaceManager().allocateWriter("repo", repo, base, join(dir, "writers"));
  const input = { git: { workTree: wt.worktreePath, gitDir: wt.gitDir, baseCommit: base }, managed: true, shared: false, scope: [] };
  const home = join(dir, "home");
  mkdirSync(home);
  const observer = new ProcessWorkspaceObserver({ PATH: dirname(resolveExe("git")), HOME: home, GIT_CONFIG_GLOBAL: "/dev/null" });
  const signal = AbortSignal.timeout(OBSERVATION_DEADLINE_MS);
  writeFileSync(join(wt.worktreePath, "private-artifact"), "not tracked");
  assert.deepEqual((await observer.observe(input, signal)).outsideScope, ["private-artifact"]);
  writeFileSync(join(home, "excludes"), "private-artifact\n");
  writeFileSync(join(home, ".gitconfig"), "[core]\n  excludesFile = ~/excludes\n");
  const facts = await observer.observe(input, signal);
  assert.equal(facts.dirty, 0);
  assert.equal(facts.changed, 0);
  assert.deepEqual(facts.outsideScope, []);
});

test("a replacement ref for the allocation commit cannot conceal a committed outside-scope change", async () => {
  const { dir, repo, base } = checkout();
  const wt = new GitWorkspaceManager().allocateWriter("repo", repo, base, join(dir, "writers"));
  writeFileSync(join(wt.worktreePath, "outside"), "not in scope");
  git(wt.worktreePath, "add", "outside");
  git(wt.worktreePath, "commit", "-qm", "change");
  const head = git(wt.worktreePath, "rev-parse", "HEAD");
  git(wt.worktreePath, "replace", base, head);
  assert.equal(git(wt.worktreePath, "diff", "--name-only", base, head, "--"), "");
  const observer = new ProcessWorkspaceObserver({ PATH: dirname(resolveExe("git")) });
  const facts = await observer.observe({ git: { workTree: wt.worktreePath, gitDir: wt.gitDir, baseCommit: base }, managed: true, shared: false, scope: ["inside"] },
    AbortSignal.timeout(OBSERVATION_DEADLINE_MS));
  assert.deepEqual(facts, { base, head, shared: false, dirty: 0, changed: 1, outsideScope: ["outside"], outsideOmitted: 0 });
});

function observed(sup: Supervisor, run: string): TaskFacts | undefined {
  const records = sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "task.facts" && r.body.taskRunId === run);
  assert.ok(records.length <= 1);
  return records[0]?.body as unknown as TaskFacts | undefined;
}

test("a relative Git search path never runs a writer-supplied executable", async () => {
  const { repo, base } = checkout();
  writeFileSync(join(repo, "git"), "#!/bin/sh\n: > invoked\nexit 1\n", { mode: 0o755 });
  const observer = new ProcessWorkspaceObserver({ PATH: ".:bin" });
  const input = { git: { workTree: repo, gitDir: join(repo, ".git"), baseCommit: base }, managed: false, shared: true };
  await assert.rejects(observer.observe(input, AbortSignal.timeout(OBSERVATION_DEADLINE_MS)));
  assert.equal(existsSync(join(repo, "invoked")), false);
});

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

test("gate repair tasks survive generation retirement and only the terminal tree is reported", async t => {
  const { dir, repo, base } = checkout();
  const { sup, byAgent, executors } = mkSup({ dir: join(dir, "session"), workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...writer, gate: gateSpec(), scope: [] }, "gate");
  const feed = sup.runs("governor", new AbortController().signal, () => true);
  const wakes: number[] = [];
  feed.subscribe(() => wakes.push(feed.watermark()));
  const w = byAgent(run.agentId)[0]!;
  const reviewer = sup.gateController.inspect(run.taskRunId)!.reviewerId!;
  const task = async (label: string, exitCode: number) => {
    executors.host.handler = () => ({ exitCode, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "", stopConfirmed: true });
    const reply = await w.call("bg_task", { action: "spawn", command: "work", label });
    assert.equal(reply.isError, false, reply.content);
    const id = JSON.parse(reply.content).id;
    const outcome = await w.call("bg_task", { action: "wait", id });
    assert.equal(outcome.isError, false, outcome.content);
    const { state, durationMs } = JSON.parse(outcome.content);
    return { id: sup.refs.resolve("background", id), label, state, exitCode, durationMs, signal: null };
  };
  const passed = await task("check", 0);
  w.settle();
  await until(() => !!byAgent(reviewer)[0]?.init);
  assert.equal(observed(sup, run.taskRunId), undefined);
  await byAgent(reviewer)[0]!.decide(revise("candidate-1"));
  await until(() => w.generation === 2);
  const failed = await task("check", 7);
  writeFileSync(join(repo, "repair"), "changed");
  w.settle();
  await until(() => !!byAgent(reviewer)[1]?.init);
  const before = sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "gate.candidate");
  assert.equal(before.length, 2);
  await byAgent(reviewer)[1]!.decide(approve("candidate-2"));
  await until(() => !!observed(sup, run.taskRunId));
  const facts = observed(sup, run.taskRunId)!;
  assert.deepEqual(facts.tasks, [passed, failed]);
  const projected = feed.read(0, 256).events;
  const terminal = projected.find(e => e.kind === "task.terminal");
  const later = projected.find(e => e.kind === "task.facts");
  assert.ok(terminal && later && terminal.seq < later.seq);
  assert.equal(terminal.outcome, "passed");
  assert.equal(later.taskRunId, run.taskRunId);
  assert.equal(later.tasks, 2);
  assert.equal(later.tasksFailed, 1);
  assert.equal(later.head, base);
  assert.equal(later.dirty, 1);
  assert.ok(wakes.some(seq => seq >= later.seq));
  assert.deepEqual(facts.workspace, { base, head: base, dirty: 1, changed: 1, shared: true, outsideScope: ["repair"], outsideOmitted: 0 });
  assert.equal(sup.list("governor").find(v => v.id === run.agentId)!.lastFacts!.tasksFailed, 1);
  assert.deepEqual(terminals(sup, run.taskRunId), ["passed"]);
  assert.deepEqual(sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "gate.candidate"), before);
});

test("reopen restores facts and scope without resampling the past, even when a later workspace read fails", async t => {
  const { dir, repo } = checkout();
  const root = join(dir, "session");
  const open = () => mkSup({ dir: root, store: new FileRunStore(root, "root-1"), workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  let h = open();
  t.after(() => h.sup.shutdown());
  const run = await h.sup.spawn("governor", { ...writer, scope: ["ok"] }, "writer");
  writeFileSync(join(repo, "old"), "first");
  h.byAgent(run.agentId)[0]!.settle();
  await until(() => !!observed(h.sup, run.taskRunId));
  const status = () => h.sup.read("governor", run.agentId, "status", 0, 1, null).status.lastFacts;
  assert.deepEqual(status()?.outsideScope, ["old"]);
  await h.sup.shutdown();
  writeFileSync(join(repo, "new"), "second");
  writeFileSync(join(repo, "ok"), "in scope");
  h = open();
  assert.deepEqual(status()?.outsideScope, ["old"]);
  const next = await h.sup.sendMessage("governor", run.agentId, "task", "again", {}, "reuse");
  h.byAgent(run.agentId)[0]!.settle();
  await until(() => !!observed(h.sup, next.taskRunId!));
  assert.equal(status()?.changed, 3);
  assert.deepEqual(status()?.outsideScope, ["new", "old"]);
  const broken = await h.sup.sendMessage("governor", run.agentId, "task", "failed", {}, "broken");
  rmSync(join(repo, ".git", "HEAD"));
  h.byAgent(run.agentId)[0]!.settle("failed", "failure");
  await until(() => !!observed(h.sup, broken.taskRunId!));
  assert.deepEqual(terminals(h.sup, broken.taskRunId!), ["failed"]);
  assert.deepEqual(observed(h.sup, broken.taskRunId!)?.workspace, { unavailable: "workspace unavailable" });
  assert.equal(status()?.unavailable, "workspace unavailable");
});

for (const variant of ["removed alias", "recreated display path", "conflicting backlink"]) {
  test(`retained writer observes only the worktree proven for its run: ${variant}`, async t => {
    const { dir, repo, base } = checkout();
    const pool = join(realpathSync(dir), "pool"), alias = join(dir, "alias");
    const wt = new GitWorkspaceManager().allocateWriter("repo", repo, base, join(pool, "root-1", "worktrees"));
    symlinkSync(pool, alias);
    const display = join(alias, "root-1", "worktrees", basename(wt.worktreePath));
    const root = join(dir, "session"), tmpDir = join(root, "tmp", "old");
    mkdirSync(tmpDir, { recursive: true });
    const store = new FileRunStore(root, "root-1");
    store.append("agent.spawned", {
      agentId: "old", path: "/root/old", parentId: null, profile: "writer", requestId: "original", scope: [],
      grants: { tools: ["read", "grep", "find", "ls", "write", "edit", "bash"], externalTools: [], repos: [],
        shell: true, network: false, nesting: false, maxDepth: 1, isolation: "worktree" },
      allocation: { kind: "writer", workdir: display, writableRoot: display, tmpDir, readRoots: [], repoId: null,
        git: { workTree: display, gitDir: wt.gitDir, baseCommit: base } },
      instructions: { contextFiles: [], skills: [] }, model: testGovernor().model, taskRunId: null,
    });
    store.close();
    rmSync(alias);
    const { sup, byAgent } = mkSup({ dir: root, store: new FileRunStore(root, "root-1"), workspace: new GitWorkspaceManager() });
    t.after(() => sup.shutdown());
    const run = await sup.sendMessage("governor", "old", "task", "continue", {}, "resume");
    const worker = byAgent("old")[0]!;
    assert.equal(worker.init!.workdir, wt.worktreePath);
    assert.equal(sup.list("governor")[0]!.workdir, display);
    writeFileSync(join(wt.worktreePath, "actual"), "worker edit");
    if (variant !== "removed alias") {
      const other = variant === "recreated display path" ? display : join(dir, "other");
      mkdirSync(other, { recursive: true });
      copyFileSync(join(wt.worktreePath, ".git"), join(other, ".git"));
      writeFileSync(join(other, "unrelated"), "not the writer's work");
      if (variant === "conflicting backlink") writeFileSync(join(wt.gitDir, "gitdir"), join(other, ".git") + "\n");
    }
    worker.settle();
    await until(() => !!observed(sup, run.taskRunId!));
    const facts = observed(sup, run.taskRunId!)!;
    if (variant === "removed alias") {
      assert.deepEqual(facts.workspace, { base, head: base, shared: false, dirty: 1, changed: 1, outsideScope: ["actual"], outsideOmitted: 0 });
    } else assert.deepEqual(facts.workspace, { unavailable: "workspace unavailable" });
  });
}

test("a late observation cannot replace a newer run in views, live or on replay; old journals have no facts", async t => {
  const { sup, byAgent, observer } = controlled(t, true);
  const old = Promise.withResolvers<WorkspaceFacts>();
  const run = await sup.spawn("governor", writer, "first");
  const w = byAgent(run.agentId)[0]!;
  const normal = observer.handler;
  observer.handler = () => old.promise;
  w.settle();
  await sup.serialized(() => {});
  await turn();
  observer.handler = normal;
  const next = await sup.sendMessage("governor", run.agentId, "task", "second", {}, "second");
  w.settle();
  await until(() => !!observed(sup, next.taskRunId!));
  old.resolve({ base: "a".repeat(40), head: "b".repeat(40), shared: true, dirty: 3, changed: 5 });
  await turn();
  assert.equal(observed(sup, run.taskRunId)?.overlapped, true);
  assert.equal(sup.list("governor")[0]!.lastFacts?.changed, 0);
  await sup.shutdown();
  for (const legacy of [false, true]) {
    const store = new InMemoryRunStore("facts");
    store.appendBatch(sup.runStore.readSince(0, 1000).records.filter(r => !legacy || r.kind !== "task.facts"));
    const reopened = mkSup({ store, rootId: "facts" });
    try {
      await turn();
      const view = reopened.sup.list("governor")[0]!;
      if (legacy) assert.equal(view.lastFacts, undefined);
      else assert.equal(view.lastFacts?.changed, 0);
      assert.deepEqual(terminals(reopened.sup, next.taskRunId!), ["succeeded"]);
    } finally { await reopened.sup.shutdown(); }
  }
});

test("a sandbox never runs the host observer even when the registered worktree exists", async t => {
  const { dir, repo } = checkout();
  const { sup, byAgent } = mkSup({ dir: join(dir, "session"), workspace: new GitWorkspaceManager(),
    policy: p => { p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }]; } });
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...writer, isolation: "sandbox", repoId: "repo", scope: [] }, "sandbox");
  byAgent(run.agentId)[0]!.settle();
  await until(() => !!observed(sup, run.taskRunId));
  assert.deepEqual(observed(sup, run.taskRunId)?.workspace, { unavailable: "sandboxed" });
});


test("recovery reconstructs completed and interrupted background work before publishing uncertain facts", async t => {
  const { dir, repo } = checkout();
  const store = new InMemoryRunStore("root-1");
  const params = { store, dir: join(dir, "session"), workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) };
  const first = mkSup(params);
  const run = await first.sup.spawn("governor", writer, "first");
  const w = first.byAgent(run.agentId)[0]!;
  const result = await w.call("bg_task", { action: "spawn", label: "done", command: "work" });
  assert.equal(result.isError, false);
  const done = await w.call("bg_task", { action: "wait", id: JSON.parse(result.content).id });
  assert.equal(done.isError, false);
  store.append("tool.intent", { agentId: run.agentId, taskRunId: run.taskRunId, generation: 1, tool: "bg_task", operationId: "lost", backgroundId: "unfinished", label: "lost" });
  await first.sup.shutdown();
  const { sup } = mkSup(params);
  t.after(() => sup.shutdown());
  assert.deepEqual((await sup.recover()).quarantined, [run.agentId]);
  await until(() => !!observed(sup, run.taskRunId));
  const facts = observed(sup, run.taskRunId)!;
  assert.deepEqual(terminals(sup, run.taskRunId), ["uncertain"]);
  assert.deepEqual(facts.tasks.map(task => [task.label, task.state]), [["done", "completed"], ["lost", "uncertain"]]);
  assert.equal(facts.tasksIncomplete, true);
  assert.equal(facts.tasksFailed, null);
});

test("status and list preserve the JSON budget by dropping whole paths or summaries", async t => {
  const { sup, byAgent, observer } = controlled(t, true);
  const paths = Array.from({ length: 20 }, (_, i) => `${i}-${"x".repeat(245)}`);
  observer.handler = async ({ git }) => ({ base: git.baseCommit, head: git.baseCommit, shared: true, dirty: 20, changed: 20, outsideScope: paths, outsideOmitted: 0 });
  const run = await sup.spawn("governor", { ...writer, scope: [] }, "large");
  const w = byAgent(run.agentId)[0]!;
  w.settle();
  await until(() => !!observed(sup, run.taskRunId));
  const status = sup.read("governor", run.agentId, "status", 0, 1, null);
  const list = sup.listWithCapacity("governor");
  list.agents[0]!.workdir += "x".repeat(TOOL_RESULT_MAX - JSON.stringify(sup.refs.list(list)).length + 10);
  const rendered = sup.refs.list(list);
  assert.ok(JSON.stringify(rendered).length <= TOOL_RESULT_MAX);
  assert.equal(rendered.agents[0]!.lastFacts, undefined);
  status.status.workdir = "x".repeat(TOOL_RESULT_MAX - 2000);
  const view = sup.refs.read({ read: () => status } as unknown as Supervisor, "governor", { target: run.agentId, view: "status" });
  assert.ok(JSON.stringify(view).length <= TOOL_RESULT_MAX);
  const facts = view.status.lastFacts!;
  assert.ok(facts.outsideScope!.length > 0 && facts.outsideScope!.length < paths.length);
  assert.equal(facts.outsideOmitted! + facts.outsideScope!.length, paths.length);
});

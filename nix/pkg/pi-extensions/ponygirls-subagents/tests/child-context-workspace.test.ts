import assert from "node:assert/strict";
import { execFileSync, fork } from "node:child_process";
import fs, { symlinkSync, readFileSync, existsSync, mkdtempSync, mkdirSync, readdirSync, renameSync, rmSync, rmdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { syncBuiltinESMExports } from "node:module";
import { basename, dirname, join } from "node:path";
import test from "node:test";
import { buildLabel } from "./fixtures/build-label.ts";
import { HostToolExecutor, type ToolJobSpec, type ToolJobResult } from "../src/sandbox.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { Supervisor } from "../src/supervisor.ts";
import { FileRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { releasePendingWorkspace, type PendingWorkspace } from "../src/pending-workspace.ts";
import { CtlWorker } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";

class DelayedLookup extends HostToolExecutor {
  armed = true;
  entered = Promise.withResolvers<string>();
  release = Promise.withResolvers<void>();
  cancelled: string[] = [];
  override async exec(spec: ToolJobSpec): Promise<ToolJobResult> {
    if (!this.armed || !spec.argv.includes("--input-type=commonjs")) return super.exec(spec);
    this.entered.resolve(spec.operationId); await this.release.promise;
    return { operationId: spec.operationId, stdout: "[]", stderr: "", timedOut: false, truncated: false, exitCode: 0, signal: null };
  }
  override async cancel(id: string): Promise<void> { this.cancelled.push(id); this.release.resolve(); await super.cancel(id); }
}
test("a matching request during workspace preparation replays the committed child even if initialization fails", async t => {
  const root = mkdtempSync(join(tmpdir(), "reserved-replay-")), host = new DelayedLookup();
  let workers = 0;
  class FailingWorker extends CtlWorker {
    override async request(op: string, payload: unknown) {
      if (op === "initialize") throw new Error("controlled initialization failure");
      return super.request(op, payload);
    }
  }
  const sup = new Supervisor({ rootId: "reserved", rootDir: join(root, "state"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: root }),
    childContext: buildLabel(true, false), executors: { host, sandbox: host }, workerFactory: o => { workers++; return new FailingWorker(o.agentId); } });
  t.after(async () => { host.release.resolve(); await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const params = { profile: "reader", isolation: "none", taskName: "child", message: "Read." } as const;
  const spawn = () => sup.spawn("governor", params, "request");
  const original = assert.rejects(spawn(), /controlled initialization failure/);
  await host.entered.promise;
  const duplicate = spawn();
  await assert.rejects(sup.spawn("governor", { ...params, message: "Other." }, "request"), { code: "DUPLICATE_REQUEST" });
  assert.deepEqual(sup.list("governor"), []);
  assert.equal(sup.capacity().reserved, 1);
  host.release.resolve(); await original;
  const replay = await duplicate;
  assert.equal(replay.status, "settled");
  assert.deepEqual(replay, await spawn());
  assert.equal(workers, 1);
  assert.equal(sup.runStore.readSince(0, Infinity).records.filter(r => r.kind === "workspace.staged").length, 1);
});

for (const phase of ["startup", "on-access"]) test(`contributor ${phase} lookup is owned: cancellation reaps it and stops publication`, async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-lifetime-")), repo = join(root, "repo");
  mkdirSync(join(repo, "nested"), { recursive: true }); writeFileSync(join(repo, "nested/data"), "data");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "fixture"); const allocations = git("worktree", "list", "--porcelain");
  const host = new DelayedLookup(), workers: CtlWorker[] = [];
  const sup = new Supervisor({ rootId: "lifetime", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: repo }), childContext: buildLabel(phase === "startup", phase === "on-access"), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
  t.after(async () => { host.release.resolve(); await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const spawn = sup.spawn("governor", { profile: "writer", taskName: "busy", message: "Work." }, "busy");
  if (phase === "startup") {
    const verdict = spawn.then(() => "published", e => String(e));
    const id = await host.entered.promise, stopping = sup.shutdown();
    await new Promise(resolve => setImmediate(resolve));
    assert.ok(host.cancelled.includes(id), "shutdown must reach the executor before waiting for spawn");
    await stopping; assert.notEqual(await verdict, "published"); assert.equal(workers.length, 0);
    assert.equal(git("worktree", "list", "--porcelain"), allocations); assert.deepEqual(readdirSync(join(root, "store/tmp")), []);
  } else {
    const child = await spawn, call = workers[0].call("read", { path: "nested/data" }), id = await host.entered.promise;
    assert.throws(() => sup.toolBroker.assertQuiescent(child.agentId), /cannot park/);
    await sup.interrupt("governor", child.agentId, "stop"); assert.ok(host.cancelled.includes(id)); await call;
    sup.toolBroker.assertQuiescent(child.agentId);
  }
});


for (const stop of ["interrupt", "close", "worker exit"] as const) test(`${stop} reaps only the pending grandchild lookup without blocking other agent controls`, async t => {
  const root = mkdtempSync(join(tmpdir(), "pending-grandchild-")), repo = join(root, "repo");
  mkdirSync(repo); writeFileSync(join(repo, "BUILD_LABEL"), "parent build");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup(), workers: CtlWorker[] = []; host.armed = false;
  const sup = new Supervisor({ rootId: "grandchild", rootDir: join(root, "store"), policy: { ...defaultSupervisorPolicy(), maxDepth: 2, nesting: true }, governor: () => ({ ...testGovernor(), cwd: repo }), childContext: buildLabel(true, false), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
  t.after(async () => { host.release.resolve(); await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const parent = await sup.spawn("governor", { profile: "writer", taskName: "parent", message: "Delegate." }, "parent");
  const peer = await sup.spawn("governor", { profile: "reader", taskName: "peer", message: "Work." }, "peer");
  const allocations = git("worktree", "list", "--porcelain"), before = sup.capacity();
  host.armed = true;
  const grandchild = workers[0].call("spawn_agent", { profile: "writer", task_name: "grandchild", message: "Work." });
  const jobId = await host.entered.promise;
  assert.equal(sup.capacity().reserved, before.reserved + 1);
  let peerStopped = false;
  const unrelated = sup.interrupt("governor", peer.agentId, "stop-peer").then(() => { peerStopped = true; });
  await new Promise(resolve => setImmediate(resolve));
  assert.ok(peerStopped, "an unrelated control is not queued behind the read");
  await unrelated; assert.ok(!host.cancelled.includes(jobId));
  if (stop === "worker exit") {
    workers[0].crash(); await new Promise(resolve => setImmediate(resolve));
  } else await sup[stop]("governor", parent.agentId, "stop-owner");
  assert.ok(host.cancelled.includes(jobId)); assert.equal(sup.capacity().reserved, before.reserved);
  assert.equal(git("worktree", "list", "--porcelain"), allocations);
  assert.equal((await grandchild).isError, true); assert.equal(workers.length, 2);
  assert.equal(sup.runStore.readSince(0, 10_000).records.filter(r => r.kind === "agent.spawned").length, 2);
});

for (const mode of ["owned", "prepared", "allocated", "allocated-dirty"]) test(`root crash during ${mode} startup lookup reclaims only unpublished owned allocations`, async t => {
  const root = mkdtempSync(join(tmpdir(), "lost-spawn-")), repo = join(root, "repo"), state = join(root, "state"), prepared = join(root, "prepared");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(join(repo, "sub"), { recursive: true }); writeFileSync(join(repo, "file"), "base"); writeFileSync(join(repo, "sub/file"), "base"); writeFileSync(join(repo, ".gitignore"), "local-only\n");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base"); git("worktree", "add", "--detach", "-q", prepared, "HEAD");
  writeFileSync(join(prepared, "caller-owned"), "keep");
  const child = fork(new URL("./fixtures/pending-workspace-crash.mjs", import.meta.url), [root, mode], { stdio: ["ignore", "ignore", "pipe", "ipc"] });
  const deadline = setTimeout(() => child.kill("SIGKILL"), 15_000);
  let diagnostics = ""; child.stderr!.on("data", data => { diagnostics += String(data); });
  const exited = new Promise<string | null>((resolve, reject) => { child.once("exit", (_code, signal) => resolve(signal)); child.once("error", reject); });
  try {
    const pending = await Promise.race([new Promise<{ cwd: string }>(resolve => child.once("message", resolve)), exited.then((): never => { throw new Error(`fixture failed before lookup: ${diagnostics}`); })]);
    assert.ok(existsSync(join(pending.cwd, ".git")));
    if (!mode.startsWith("allocated")) assert.equal(readdirSync(join(state, "tmp")).length, 2);
    else assert.match(git("worktree", "list", "--porcelain"), /^locked ponygirls-subagents pending /m);
    assert.ok(child.kill("SIGKILL")); assert.equal(await exited, "SIGKILL");
    const store = new FileRunStore(state, "state"), published = store.readSince(0, Infinity).records.filter(r => r.kind === "agent.spawned");
    assert.equal(published.length, 1); const allocation = published[0].body.allocation as { workdir: string; tmpDir: string };
    if (mode === "allocated-dirty") {
      const local = join(pending.cwd, "local-only"); writeFileSync(local, "keep");
      assert.throws(() => new Supervisor({ rootId: "state", rootDir: state, store, policy: defaultSupervisorPolicy(), governor: testGovernor }), /dirty worktree/);
      assert.equal(readFileSync(local, "utf8"), "keep");
      assert.match(git("worktree", "list", "--porcelain"), /^locked ponygirls-subagents pending /m);
      return;
    }
    let ownerCwd = repo, pendingRead = false;
    const withRead = buildLabel(true, false);
    const otherDir = join(root, "other");
    const options = { rootId: "other", rootDir: otherDir, childContext: () => pendingRead ? withRead() : undefined, policy: { ...defaultSupervisorPolicy(), repos: [{ repoId: "registered", checkoutPath: pending.cwd, readRoots: [join(pending.cwd, "sub")], allowWriters: false }] }, governor: () => ({ ...testGovernor(), cwd: ownerCwd }), workerFactory: (opts: { agentId: string }) => new CtlWorker(opts.agentId) };
    const second = new Supervisor({ ...options, store: new FileRunStore(otherDir, "other") });
    t.after(() => second.shutdown());
    const assign = (path: string, name: string) => second.spawn("governor", { profile: "reader", taskName: name, message: "Read.", workspacePath: path }, name);
    await assign(prepared, "independent");
    await assign(allocation.workdir, "published-reader");
    if (mode === "owned") {
      await assert.rejects(assign(pending.cwd, "staged-reader"), /staged workspace/);
      ownerCwd = pending.cwd;
      await assert.rejects(second.spawn("governor", { profile: "reader", taskName: "inherited", message: "Read." }, "inherited"), /staged workspace/);
      ownerCwd = join(pending.cwd, "sub");
      const registered = git("worktree", "list", "--porcelain"), temp = readdirSync(join(otherDir, "tmp"));
      pendingRead = true;
      await assert.rejects(second.spawn("governor", { profile: "writer", taskName: "derived-writer", message: "Work." }, "derived"), /staged workspace/);
      assert.equal(git("worktree", "list", "--porcelain"), registered);
      assert.deepEqual(readdirSync(join(otherDir, "tmp")), temp);
      assert.ok(!second.runStore.readSince(0, 1000).records.some(r => r.kind === "workspace.staged"));
      pendingRead = false;
      for (const profile of ["reader", "writer"] as const) await assert.rejects(second.spawn("governor", { profile, isolation: "none", taskName: `host-${profile}`, message: "Read." }, `host-${profile}`), /staged workspace/);
      await assert.rejects(second.spawn("governor", { profile: "reader", isolation: "sandbox", repoId: "registered", taskName: "sandbox", message: "Read." }, "sandbox"), /staged workspace/);
      ownerCwd = join(allocation.workdir, "sub");
      await second.spawn("governor", { profile: "reader", taskName: "published-subdir", message: "Read." }, "published-subdir");
      ownerCwd = join(root, "non-git"); mkdirSync(ownerCwd); writeFileSync(join(ownerCwd, "file"), "base");
      await second.spawn("governor", { profile: "reader", taskName: "ordinary", message: "Read." }, "ordinary");
    }
    const sup = new Supervisor({ rootId: "state", rootDir: state, store, policy: defaultSupervisorPolicy(), governor: testGovernor });
    try {
      assert.deepEqual(readdirSync(join(state, "tmp")), [basename(allocation.tmpDir)]);
      assert.deepEqual(git("worktree", "list", "--porcelain").split("\n").filter(line => line.startsWith("worktree ")).sort(), [repo, allocation.workdir, prepared].map(path => `worktree ${path}`).sort());
      assert.equal(existsSync(pending.cwd), mode === "prepared"); assert.equal(readFileSync(join(prepared, "caller-owned"), "utf8"), "keep");
      assert.deepEqual(sup.list("governor").map(a => a.path), ["/root/published"]);
      const surviving = second.list("governor");
      await second.shutdown();
      const reopened = new Supervisor({ ...options, store: new FileRunStore(otherDir, "other") });
      try {
        assert.deepEqual(reopened.list("governor").map(a => a.path), surviving.map(a => a.path));
        for (const reader of reopened.list("governor")) assert.equal(readFileSync(join(reader.workdir, "file"), "utf8"), "base");
      } finally { await reopened.shutdown(); }
    } finally { await sup.shutdown(); }
  } finally { clearTimeout(deadline); if (child.exitCode === null && child.signalCode === null) child.kill("SIGKILL"); await exited; }
});

test("a pooled checkout awaiting a contributor read cannot be handed out as a prepared workspace", async t => {
  const root = mkdtempSync(join(tmpdir(), "staged-prepared-")), repo = join(root, "repo"), pool = join(root, "pool"), prepared = join(root, "prepared");
  mkdirSync(join(repo, "sub"), { recursive: true }); writeFileSync(join(repo, "sub/file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base"); git("worktree", "add", "--detach", "-q", prepared, "HEAD");
  const before = git("worktree", "list", "--porcelain"), host = new DelayedLookup(), abort = new AbortController();
  const sup = new Supervisor({ rootId: "pool-test", rootDir: join(root, "state"), policy: { ...defaultSupervisorPolicy(), worktreeRoot: pool }, governor: () => ({ ...testGovernor(), cwd: repo }), childContext: buildLabel(true, false), executors: { host, sandbox: host }, workerFactory: opts => new CtlWorker(opts.agentId) });
  t.after(async () => { abort.abort(); host.release.resolve(); await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const owner = sup.spawn("governor", { taskName: "stage", message: "Work.", profile: "writer" }, "stage", abort.signal).then(() => null, e => e);
  await host.entered.promise; host.armed = false;
  const dir = join(pool, "pool-test", "worktrees"), staged = join(dir, readdirSync(dir, { withFileTypes: true }).filter(entry => entry.isDirectory())[0].name);
  const alias = join(root, "alias"); symlinkSync(staged, alias);
  const reader = (workspacePath: string, name: string) => sup.spawn("governor", { taskName: name, message: "Read.", profile: "reader", workspacePath }, name);
  await reader(prepared, "unrelated");
  await assert.rejects(reader(alias, "overlap"), /staged workspace/);
  const second = new Supervisor({ rootId: "independent", rootDir: join(root, "independent"), policy: { ...defaultSupervisorPolicy(), workspaceOwnerCheckoutAllowed: true }, governor: () => ({ ...testGovernor(), cwd: join(alias, "sub") }), workerFactory: opts => new CtlWorker(opts.agentId) });
  try {
    await assert.rejects(second.spawn("governor", { taskName: "same-tree", message: "Read.", profile: "reader" }, "same-tree"), /staged workspace/);
    await assert.rejects(second.spawn("governor", { taskName: "prepared", message: "Read.", profile: "reader", workspacePath: alias }, "prepared"), /staged workspace/);
  } finally { await second.shutdown(); }
  abort.abort(); assert.ok(await owner);
  assert.equal(git("worktree", "list", "--porcelain"), before);
  assert.equal(sup.list("governor").find(item => item.path === "/root/unrelated")?.workdir, prepared);
});

for (const mode of ["pre-inode", "pre-add", "allocated-moved"]) test(`crash in ${mode} keeps unverified artifacts and recovers only proven claims`, async t => {
  const root = mkdtempSync(join(tmpdir(), "claim-crash-")), repo = join(root, "repo"), state = join(root, "state");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { encoding: "utf8" }).trim();
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const child = fork(new URL("./fixtures/pending-workspace-crash.mjs", import.meta.url), [root, mode], { stdio: ["ignore", "ignore", "pipe", "ipc"] });
  const deadline = setTimeout(() => child.kill("SIGKILL"), 15_000);
  let stderr = "";
  child.stderr!.on("data", data => { stderr += data; });
  const exited = new Promise<void>(resolve => child.once("exit", () => resolve()));
  try {
    const { cwd } = await new Promise<{ cwd: string }>((resolve, reject) => {
      child.once("message", resolve); child.once("exit", () => reject(new Error(`fixture exited before fault: ${stderr}`))); child.once("error", reject);
    });
    const marker = join(dirname(cwd), `.ponygirls-${mode === "pre-inode" ? "preparing" : "pending"}-${basename(cwd)}`);
    const bytes = readFileSync(marker);
    let admin: string | null = null;
    if (mode === "pre-add") {
      assert.ok(!existsSync(cwd));
      mkdirSync(join(cwd, "sub"), { recursive: true });
      const alias = join(root, "alias"); symlinkSync(cwd, alias);
      const other = new Supervisor({ rootId: "independent", rootDir: join(root, "independent"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: join(alias, "sub") }), workerFactory: o => new CtlWorker(o.agentId) });
      try {
        await assert.rejects(other.spawn("governor", { taskName: "reader", message: "Read.", profile: "reader" }, "id"), { code: "CONFLICT" });
      } finally { await other.shutdown(); }
      rmdirSync(join(cwd, "sub")); rmdirSync(cwd);
    } else if (mode === "allocated-moved") {
      admin = git("-C", cwd, "rev-parse", "--absolute-git-dir");
      renameSync(cwd, join(root, "moved"));
    }
    child.kill("SIGKILL"); await exited;
    const open = () => new Supervisor({ rootId: "state", rootDir: state, store: new FileRunStore(state, "state"), policy: defaultSupervisorPolicy(), governor: testGovernor });
    if (mode === "pre-add") {
      const recovered = open();
      try { assert.deepEqual(recovered.list("governor").map(item => item.path), ["/root/published"]); }
      finally { await recovered.shutdown(); }
      assert.ok(!existsSync(marker));
      assert.equal(readdirSync(join(state, "tmp")).length, 1);
    } else {
      assert.throws(open, { code: "WORKSPACE_UNAVAILABLE" });
      assert.deepEqual(readFileSync(marker), bytes);
      assert.equal(readdirSync(join(state, "tmp")).length, 2);
      if (admin) assert.ok(existsSync(admin));
    }
  } finally { clearTimeout(deadline); if (child.exitCode === null && child.signalCode === null) child.kill("SIGKILL"); await exited; }
});

test("replaying a staged writer cannot remove a checkout without its recorded claim", async t => {
  const root = mkdtempSync(join(tmpdir(), "journal-claim-")), cwd = join(root, "repo");
  mkdirSync(cwd); writeFileSync(join(cwd, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-C", cwd, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args]);
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const options = { rootId: "claim", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd }) };
  const host = new DelayedLookup(), abort = new AbortController();
  const sup = new Supervisor({ ...options, childContext: buildLabel(true, false), executors: { host, sandbox: host } });
  const pending = sup.spawn("governor", { taskName: "writer", message: "Write.", profile: "writer" }, "spawn", abort.signal).then(() => "published", () => "rejected");
  t.after(async () => { abort.abort(); host.release.resolve(); try { await pending; await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  assert.equal(await Promise.race([pending, host.entered.promise.then(() => "staged")]), "staged");
  const journal = sup.runStore.readSince(0, Infinity).records;
  const record = journal.find(r => r.kind === "workspace.staged"); assert.ok(record);
  const agentId = record.body.agentId; assert.ok(typeof agentId === "string");
  for (const change of ["intact", "missing intent", "missing claim"]) await t.test(change, () => {
    const workspace = new GitWorkspaceManager();
    const state = structuredClone(record.body.workspace) as PendingWorkspace;
    assert.ok(state.worktree?.intent?.claim?.file);
    const path = state.worktree.tree.path;
    if (change === "missing intent") Reflect.deleteProperty(state.worktree, "intent");
    if (change === "missing claim") Reflect.deleteProperty(state.worktree.intent, "claim");
    const boundary = new Error("removal intercepted");
    const release = t.mock.method(workspace, "releaseAllocation", () => { throw boundary; });
    assert.throws(() => releasePendingWorkspace(workspace, state, options.rootDir, agentId), change === "intact" ? e => e === boundary : /claim|intent/i);
    assert.equal(release.mock.callCount(), change === "intact" ? 1 : 0);
    assert.equal(readFileSync(join(path, "file"), "utf8"), "base");
    assert.ok(existsSync(state.tmp.path));
  });
});

test("replacing a pending worktree claim with identical bytes cannot publish or remove its checkout", async t => {
  const root = mkdtempSync(join(tmpdir(), "claim-replaced-")), repo = join(root, "repo"), state = join(root, "state");
  mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { encoding: "utf8" }).trim();
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup();
  const open = () => new Supervisor({ rootId: "state", rootDir: state, store: new FileRunStore(state, "state"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: repo }), childContext: buildLabel(true, false), executors: { host, sandbox: host }, workerFactory: o => new CtlWorker(o.agentId) });
  const sup = open();
  t.after(async () => { host.release.resolve(); try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const spawning = assert.rejects(sup.spawn("governor", { profile: "writer", taskName: "pending", message: "Work." }, "pending"), { code: "WORKSPACE_UNAVAILABLE" });
  await host.entered.promise;
  const pool = join(state, "worktrees"), leaf = readdirSync(pool, { withFileTypes: true }).find(entry => entry.isDirectory())!.name, tree = join(pool, leaf);
  const admin = git("-C", tree, "rev-parse", "--absolute-git-dir"), marker = join(pool, `.ponygirls-pending-${leaf}`);
  const bytes = readFileSync(marker);
  renameSync(marker, `${marker}.original`);
  writeFileSync(marker, bytes, { mode: 0o600 });
  host.release.resolve(); await spawning;
  assert.deepEqual(sup.list("governor"), []);
  await sup.shutdown();
  assert.throws(open, { code: "WORKSPACE_UNAVAILABLE" });
  assert.deepEqual(readFileSync(marker), bytes);
  assert.ok(existsSync(tree)); assert.ok(existsSync(admin));
});

for (const worktree of [false, true]) test(`an ambiguous visible spawn retains its checkout and tmp on reopen (contributor read: ${worktree})`, async t => {
  const root = mkdtempSync(join(tmpdir(), "uncertain-allocated-")), state = join(root, "state"), repo = join(root, "repo");
  t.after(() => rmSync(root, { recursive: true, force: true })); mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const options = { rootDir: state, rootId: "uncertain", policy: defaultSupervisorPolicy(), childContext: buildLabel(worktree, false), governor: () => ({ ...testGovernor(), cwd: repo }) };
  const sup = new Supervisor({ ...options, store: new FileRunStore(state, "uncertain") });
  const sync = fs.fsyncSync;
  t.mock.method(fs, "fsyncSync", (fd: number) => { if (fs.fstatSync(fd).isDirectory() && readFileSync(join(state, "journal.log")).includes("agent.spawned")) throw Object.assign(new Error("manifest directory sync fault"), { code: "EIO" }); sync(fd); });
  syncBuiltinESMExports();
  try { await assert.rejects(sup.spawn("governor", { taskName: "uncertain", message: "Work.", profile: "writer" }, "uncertain"), /STORE_FAILED.*directory sync fault/); }
  finally { t.mock.restoreAll(); syncBuiltinESMExports(); await sup.shutdown(); }
  const store = new FileRunStore(state, "uncertain"), restored = new Supervisor({ ...options, store });
  try {
    const accepted = store.readSince(0, 100).records.find(r => r.kind === "agent.spawned"); assert.ok(accepted);
    const allocation = accepted.body.allocation as { workdir: string; tmpDir: string };
    assert.equal(restored.list("governor")[0]?.workdir, allocation.workdir);
    assert.doesNotMatch(git("worktree", "list", "--porcelain"), /^locked /m);
    assert.ok(git("worktree", "list", "--porcelain").includes(`worktree ${allocation.workdir}\n`));
    assert.equal(readFileSync(join(allocation.workdir, "file"), "utf8"), "base"); assert.ok(fs.statSync(allocation.tmpDir).isDirectory());
  } finally { await restored.shutdown(); }
});

test("replacing a prepared checkout during a contributor read cannot publish a worker into the replacement", async t => {
  const root = mkdtempSync(join(tmpdir(), "replaced-checkout-")), repo = join(root, "repo");
  mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup();
  const sup = new Supervisor({ rootId: "replaced", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: root }), childContext: buildLabel(true, false), executors: { host, sandbox: host }, workerFactory: o => new CtlWorker(o.agentId) });
  t.after(async () => { await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const spawn = sup.spawn("governor", { profile: "reader", taskName: "staged", message: "Read.", workspacePath: repo }, "stage");
  await host.entered.promise; fs.renameSync(repo, join(root, "original")); mkdirSync(repo); writeFileSync(join(repo, "mine"), "caller-owned");
  host.release.resolve(); await assert.rejects(spawn, /workspace.*changed/i);
  assert.deepEqual(sup.list("governor"), []); assert.equal(readFileSync(join(repo, "mine"), "utf8"), "caller-owned");
});

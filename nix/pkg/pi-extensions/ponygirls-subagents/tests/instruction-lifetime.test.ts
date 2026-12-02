import assert from "node:assert/strict";
import { execFileSync, fork } from "node:child_process";
import fs, { symlinkSync, readFileSync, existsSync, mkdtempSync, mkdirSync, readdirSync, renameSync, rmSync, rmdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { syncBuiltinESMExports } from "node:module";
import { basename, dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { DISCOVERY_OFF } from "../../context-rules/rules.ts";
import { DummyToolExecutor, HostToolExecutor, type ToolJobSpec, type ToolJobResult } from "../src/sandbox.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { Supervisor } from "../src/supervisor.ts";
import { FileRunStore } from "../src/store.ts";
import { CtlWorker } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";

test("global instructions use the instruction root while sandbox masking retains the host root", async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-roots-"));
  const hostAgentDir = join(root, "legacy"), instructionAgentDir = join(root, "canonical"), repo = join(root, "repo"), state = join(root, "store");
  for (const dir of [hostAgentDir, instructionAgentDir, repo]) mkdirSync(dir);
  const canonical = { path: join(instructionAgentDir, "AGENTS.md"), content: "canonical rules" };
  writeFileSync(canonical.path, canonical.content);
  writeFileSync(join(hostAgentDir, "AGENTS.md"), "not the instruction root");
  const files = [canonical];
  const grants = { ...DISCOVERY_OFF, global: true };
  const executor = new DummyToolExecutor();
  const workers: CtlWorker[] = [], initialize: Record<string, unknown>[] = [];
  class ObservedWorker extends CtlWorker {
    override async request(op: string, payload: unknown) {
      if (op === "initialize") initialize.push(payload as Record<string, unknown>);
      return super.request(op, payload);
    }
  }
  const options = { rootId: "roles", rootDir: state, hostAgentDir, instructionAgentDir, policy: { ...defaultSupervisorPolicy(), repos: [{ repoId: "test", checkoutPath: repo, readRoots: [repo], allowWriters: false }] }, governor: () => ({ ...testGovernor(), cwd: instructionAgentDir, instructions: { skills: [], contextFiles: files } }), discovery: () => ({ grants, mainFiles: [] }), executors: { host: executor, sandbox: executor }, workerFactory: (o: { agentId: string }) => { const w = new ObservedWorker(o.agentId); workers.push(w); return w; } };
  const sup = new Supervisor(options);
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const spawn = (name: string) => sup.spawn("governor", { taskName: name, message: "Read.", profile: "reader", isolation: "sandbox", repoId: "test" }, name);
  await spawn("active");
  assert.deepEqual(initialize[0].instructions, { skills: [], contextFiles: [canonical] });
  assert.equal(initialize[0].verifyInstalledInstructions, true);
  assert.equal((await workers[0].call("read", { path: "data" })).isError, false);
  assert.deepEqual(executor.specs[0].view?.hidePaths, [state, hostAgentDir]);
  grants.global = false;
  grants.parent = true;
  await spawn("project-only");
  assert.deepEqual(initialize[1].instructions, { skills: [], contextFiles: [] });
  grants.parent = false;
  await spawn("off");
  assert.deepEqual(initialize[2].instructions, { skills: [], contextFiles: [] });
  assert.equal("verifyInstalledInstructions" in initialize[2], false);
  assert.equal((await workers[2].call("read", { path: "data" })).isError, false);
  assert.deepEqual(executor.specs[1].view?.hidePaths, [state, hostAgentDir]);
});

test("global discovery without an instruction root does not fall back to the host root", async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-missing-root-")), hostAgentDir = join(root, "legacy");
  mkdirSync(hostAgentDir);
  writeFileSync(join(hostAgentDir, "AGENTS.md"), "not the instruction root");
  const sup = new Supervisor({ rootId: "missing", rootDir: join(root, "store"), hostAgentDir, policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: root }), discovery: () => ({ grants: { ...DISCOVERY_OFF, global: true }, mainFiles: [] }), workerFactory: o => new CtlWorker(o.agentId) });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  await assert.rejects(sup.spawn("governor", { taskName: "reader", message: "Read.", profile: "reader" }, "id"), { code: "INVALID", message: /Agent directory unavailable for instruction discovery/ });
  assert.deepEqual(sup.list("governor"), []);
});

for (const repoId of [".-tools", "..-tools"]) test(`startup discovery allocates and retains a registered writer for ${repoId}`, async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-repo-id-")), repo = join(root, "repo"), state = join(root, "state"), pool = join(root, "pool");
  mkdirSync(repo); writeFileSync(join(repo, "AGENTS.md"), "registered repo instructions");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { encoding: "utf8" }).trim();
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new HostToolExecutor(), sandbox = new DummyToolExecutor();
  sandbox.handler = () => ({ stdout: "[]", stderr: "", exitCode: 0, signal: null, timedOut: false, truncated: false });
  let sup: Supervisor | undefined;
  t.after(async () => { try { await sup?.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const open = () => new Supervisor({ rootId: "registered", rootDir: state, store: new FileRunStore(state, "registered"), policy: { ...defaultSupervisorPolicy(), worktreeRoot: pool, repos: [{ repoId, checkoutPath: repo, readRoots: [repo], allowWriters: true }] }, discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), governor: () => ({ ...testGovernor(), cwd: repo }), executors: { host, sandbox }, workerFactory: o => new CtlWorker(o.agentId) });
  sup = open();
  const spawn = () => sup!.spawn("governor", { taskName: "writer", message: "Write.", profile: "writer", isolation: "sandbox", repoId }, "id");
  const first = await spawn();
  assert.equal(dirname(first.workdir), join(pool, "registered", "worktrees"));
  assert.ok(basename(first.workdir).startsWith(`wt-${repoId}-`));
  assert.equal(readFileSync(join(first.workdir, "AGENTS.md"), "utf8"), "registered repo instructions");
  await sup.shutdown();
  sup = open();
  const replay = await spawn();
  assert.equal(replay.agentId, first.agentId);
  assert.equal(replay.workdir, first.workdir);
  assert.deepEqual(sup.list("governor").map(item => item.id), [first.agentId]);
});

function discoveryFixture(t: TestContext) {
  const root = mkdtempSync(join(tmpdir(), "rules-live-")), cwd = join(root, "repo");
  for (const dir of ["first", "second"]) {
    mkdirSync(join(cwd, dir), { recursive: true });
    writeFileSync(join(cwd, dir, "data"), `${dir} data`);
    writeFileSync(join(cwd, dir, "AGENTS.md"), `${dir} rule`);
  }
  const settings: { nested: boolean | undefined } = { nested: true };
  const entered = Promise.withResolvers<void>(), release = Promise.withResolvers<void>();
  const host = new class extends HostToolExecutor {
    tracked = 0;
    lookups = 0;
    pause = false;
    override async exec(spec: ToolJobSpec): Promise<ToolJobResult> {
      if (spec.trackAccess) this.tracked++;
      if (!spec.argv.includes("--input-type=commonjs")) return super.exec(spec);
      this.lookups++;
      const result = await super.exec(spec);
      if (this.pause) { entered.resolve(); await release.promise; }
      return result;
    }
  }();
  const workers: CtlWorker[] = [];
  const sup = new Supervisor({ rootId: "live", rootDir: join(root, "store"), policy: { ...defaultSupervisorPolicy(), maxDepth: 2, nesting: true }, governor: () => ({ ...testGovernor(), cwd }), discovery: () => settings.nested === undefined ? undefined : ({ grants: { ...DISCOVERY_OFF, parent: true, nested: settings.nested }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
  t.after(async () => { release.resolve(); try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const spawn = () => sup.spawn("governor", { profile: "reader", isolation: "none", taskName: "reader", message: "Read." }, "reader");
  const offers = () => sup.runStore.readSince(0, 10_000).records.filter(r => r.kind === "agent.instructions_added").length;
  return { cwd, sup, settings, host, workers, entered, release, spawn, offers };
}

for (const nested of [false, undefined]) test(`current nested admission ${nested === undefined ? "absent" : "off"} pauses an already-admitted child before tracking`, async t => {
  const f = discoveryFixture(t);
  await f.spawn();
  f.settings.nested = nested;
  assert.deepEqual(await f.workers[0].call("read", { path: "first/data" }), { content: "first data", isError: false });
  assert.equal(f.host.tracked, 0);
  assert.equal(f.host.lookups, 0);
  assert.equal(f.offers(), 0);
});

test("disabling nested admission during instruction lookup withholds the result", async t => {
  const f = discoveryFixture(t);
  const child = await f.spawn();
  f.host.pause = true;
  const call = f.workers[0].call("read", { path: "first/data" });
  assert.equal(await Promise.race([f.entered.promise.then(() => "lookup"), call.then(() => "tool result")]), "lookup");
  f.settings.nested = false;
  f.release.resolve();
  assert.deepEqual(await call, { content: "first data", isError: false });
  assert.equal(f.offers(), 0);
  assert.deepEqual(f.sup.instructionInventory().find(row => row.agentId === child.agentId)?.paths, []);
});

test("re-enabling nested admission resumes discovery without offering already-held snapshots", async t => {
  const f = discoveryFixture(t);
  const child = await f.spawn();
  const worker = f.workers[0];
  const first = await worker.call("read", { path: "first/data" });
  assert.equal(first.isError, false);
  assert.match(first.content, /first rule/);
  assert.ok("instructionRevision" in first);
  worker.fire("instructions_accepted", { revision: first.instructionRevision });
  const heldPaths = () => f.sup.instructionInventory().find(row => row.agentId === child.agentId)?.paths;
  f.settings.nested = false;
  assert.deepEqual(await worker.call("read", { path: "second/data" }), { content: "second data", isError: false });
  assert.deepEqual(heldPaths(), [join(f.cwd, "first/AGENTS.md")]);
  f.settings.nested = true;
  assert.deepEqual(await worker.call("read", { path: "first/data" }), { content: "first data", isError: false });
  const second = await worker.call("read", { path: "second/data" });
  assert.equal(second.isError, false);
  assert.match(second.content, /second rule/);
  assert.ok("instructionRevision" in second);
  assert.equal(f.offers(), 2);
});

test("enabling root nested discovery cannot widen a denied child or its descendants", async t => {
  const f = discoveryFixture(t);
  f.settings.nested = false;
  await f.spawn();
  f.settings.nested = true;
  const owner = f.workers[0];
  const spawn = await owner.call("spawn_agent", { task_name: "grandchild", message: "Read.", profile: "reader", isolation: "none" });
  assert.equal(spawn.isError, false, spawn.content);
  assert.equal(f.workers.length, 2);
  for (const worker of f.workers) {
    assert.deepEqual(await worker.call("read", { path: "first/data" }), { content: "first data", isError: false });
  }
  assert.equal(f.host.tracked, 0);
  assert.equal(f.host.lookups, 0);
  assert.equal(f.offers(), 0);
});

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
for (const phase of ["startup", "on-access"]) test(`AGENTS.md ${phase} lookup is owned: cancellation reaps it and stops publication`, async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-lifetime-")), repo = join(root, "repo");
  mkdirSync(join(repo, "nested"), { recursive: true }); writeFileSync(join(repo, "nested/data"), "data");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "fixture"); const allocations = git("worktree", "list", "--porcelain");
  const host = new DelayedLookup(), workers: CtlWorker[] = [];
  const sup = new Supervisor({ rootId: "lifetime", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: repo }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: phase === "startup", nested: phase === "on-access" }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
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
  mkdirSync(repo); writeFileSync(join(repo, "AGENTS.md"), "nested parent fixture");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup(), workers: CtlWorker[] = []; host.armed = false;
  const sup = new Supervisor({ rootId: "grandchild", rootDir: join(root, "store"), policy: { ...defaultSupervisorPolicy(), maxDepth: 2, nesting: true }, governor: () => ({ ...testGovernor(), cwd: repo }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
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
    let ownerCwd = repo, writerDiscovery = false;
    const otherDir = join(root, "other");
    const options = { rootId: "other", rootDir: otherDir, discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: writerDiscovery }, mainFiles: [] }), policy: { ...defaultSupervisorPolicy(), repos: [{ repoId: "registered", checkoutPath: pending.cwd, readRoots: [join(pending.cwd, "sub")], allowWriters: false }] }, governor: () => ({ ...testGovernor(), cwd: ownerCwd }), workerFactory: (opts: { agentId: string }) => new CtlWorker(opts.agentId) };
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
      writerDiscovery = true;
      await assert.rejects(second.spawn("governor", { profile: "writer", taskName: "derived-writer", message: "Work." }, "derived"), /staged workspace/);
      assert.equal(git("worktree", "list", "--porcelain"), registered);
      assert.deepEqual(readdirSync(join(otherDir, "tmp")), temp);
      assert.ok(!second.runStore.readSince(0, 1000).records.some(r => r.kind === "workspace.staged"));
      writerDiscovery = false;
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

test("a pooled checkout awaiting discovery cannot be handed out as a prepared workspace", async t => {
  const root = mkdtempSync(join(tmpdir(), "staged-prepared-")), repo = join(root, "repo"), pool = join(root, "pool"), prepared = join(root, "prepared");
  mkdirSync(join(repo, "sub"), { recursive: true }); writeFileSync(join(repo, "sub/file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base"); git("worktree", "add", "--detach", "-q", prepared, "HEAD");
  const before = git("worktree", "list", "--porcelain"), host = new DelayedLookup(), abort = new AbortController();
  const sup = new Supervisor({ rootId: "pool-test", rootDir: join(root, "state"), policy: { ...defaultSupervisorPolicy(), worktreeRoot: pool }, governor: () => ({ ...testGovernor(), cwd: repo }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: opts => new CtlWorker(opts.agentId) });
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

test("replacing a pending worktree claim with identical bytes cannot publish or remove its checkout", async t => {
  const root = mkdtempSync(join(tmpdir(), "claim-replaced-")), repo = join(root, "repo"), state = join(root, "state");
  mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { encoding: "utf8" }).trim();
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup();
  const open = () => new Supervisor({ rootId: "state", rootDir: state, store: new FileRunStore(state, "state"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: repo }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => new CtlWorker(o.agentId) });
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

for (const worktree of [false, true]) test(`an ambiguous visible spawn retains its checkout and tmp on reopen (discovery: ${worktree})`, async t => {
  const root = mkdtempSync(join(tmpdir(), "uncertain-allocated-")), state = join(root, "state"), repo = join(root, "repo");
  t.after(() => rmSync(root, { recursive: true, force: true })); mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo, encoding: "utf8" });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const options = { rootDir: state, rootId: "uncertain", policy: defaultSupervisorPolicy(), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree }, mainFiles: [] }), governor: () => ({ ...testGovernor(), cwd: repo }) };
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

test("queued and rejected initialization never report selected files as installed", async t => {
  const root = mkdtempSync(join(tmpdir(), "init-inventory-"));
  class Reject extends CtlWorker {
    override async request(op: string, payload: unknown) { return op === "initialize" ? { ok: false, message: "reject" } : super.request(op, payload); }
  }
  const file = { path: join(root, "AGENTS.md"), content: "selected" };
  let reject = true;
  const sup = new Supervisor({ rootId: "coverage", rootDir: root, policy: defaultSupervisorPolicy(), schedulerLimits: { maxRunnable: 1, maxResidentWorkers: 4, maxOpenAgents: 4 }, governor: () => ({ ...testGovernor(), cwd: root, instructions: { skills: [], contextFiles: [file] } }), workerFactory: opts => reject ? new Reject(opts.agentId) : new CtlWorker(opts.agentId) });
  t.after(async () => { await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const spawn = (name: string) => sup.spawn("governor", { taskName: name, profile: "reader", message: "Read.", contextFiles: "all" }, name);
  await assert.rejects(spawn("rejected"), /worker initialize rejected/);
  reject = false; await spawn("active"); const queued = await spawn("queued");
  assert.equal(queued.status, "queued");
  assert.deepEqual(sup.instructionInventory().map(r => [r.label, r.paths, r.complete]), [["rejected", [], false], ["active", [], false], ["queued", [], false]]);
});

test("replacing a prepared checkout during discovery cannot publish a worker into the replacement", async t => {
  const root = mkdtempSync(join(tmpdir(), "replaced-checkout-")), repo = join(root, "repo");
  mkdirSync(repo); writeFileSync(join(repo, "file"), "base");
  const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { cwd: repo });
  git("init", "-q"); git("add", "."); git("commit", "-qm", "base");
  const host = new DelayedLookup();
  const sup = new Supervisor({ rootId: "replaced", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: root }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => new CtlWorker(o.agentId) });
  t.after(async () => { await sup.shutdown(); rmSync(root, { recursive: true, force: true }); });
  const spawn = sup.spawn("governor", { profile: "reader", taskName: "staged", message: "Read.", workspacePath: repo }, "stage");
  await host.entered.promise; fs.renameSync(repo, join(root, "original")); mkdirSync(repo); writeFileSync(join(repo, "mine"), "caller-owned");
  host.release.resolve(); await assert.rejects(spawn, /workspace.*changed/i);
  assert.deepEqual(sup.list("governor"), []); assert.equal(readFileSync(join(repo, "mine"), "utf8"), "caller-owned");
});

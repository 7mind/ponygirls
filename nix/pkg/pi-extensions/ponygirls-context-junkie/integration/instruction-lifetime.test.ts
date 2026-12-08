import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { DISCOVERY_OFF } from "../rules.ts";
import { contribution, inventory } from "./child-fixture.ts";
import { DummyToolExecutor, HostToolExecutor, type ToolJobSpec, type ToolJobResult } from "../../ponygirls-subagents/src/sandbox.ts";
import { defaultSupervisorPolicy } from "../../ponygirls-subagents/src/policy.ts";
import { Supervisor } from "../../ponygirls-subagents/src/supervisor.ts";
import { FileRunStore } from "../../ponygirls-subagents/src/store.ts";
import { CtlWorker, gateSpec, mkSup } from "../../ponygirls-subagents/tests/ctl-worker.ts";
import { testGovernor } from "../../ponygirls-subagents/tests/fake-worker.ts";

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
  const options = { rootId: "roles", rootDir: state, hostAgentDir, policy: { ...defaultSupervisorPolicy(), repos: [{ repoId: "test", checkoutPath: repo, readRoots: [repo], allowWriters: false }] }, governor: () => ({ ...testGovernor(), cwd: instructionAgentDir, instructions: { skills: [], contextFiles: files } }), childContext: contribution(() => ({ grants, mainFiles: [] }), instructionAgentDir), executors: { host: executor, sandbox: executor }, workerFactory: (o: { agentId: string }) => { const w = new ObservedWorker(o.agentId); workers.push(w); return w; } };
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

test("an explicit global snapshot that wins a path collision is not inherited as a project rule", async t => {
  const root = mkdtempSync(join(tmpdir(), "rule-source-")), cwd = join(root, "repo");
  mkdirSync(cwd);
  const file = { path: join(cwd, "AGENTS.md"), content: "global snapshot" };
  writeFileSync(file.path, "local checkout text");
  const grants = { ...DISCOVERY_OFF, parent: true, worktree: true };
  const workers: CtlWorker[] = [];
  const sup = new Supervisor({ rootId: "source", rootDir: join(root, "store"), policy: { ...defaultSupervisorPolicy(), nesting: true, maxDepth: 2 },
    governor: () => ({ ...testGovernor(), cwd, instructions: { skills: [], contextFiles: [file] } }),
    childContext: contribution(() => ({ grants, mainFiles: [] }), cwd),
    workerFactory: ({ agentId }) => { const w = new CtlWorker(agentId); workers.push(w); return w; },
  });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const params = { profile: "reader", isolation: "none", message: "Read." } as const;
  const parent = await sup.spawn("governor", { ...params, taskName: "parent", contextFiles: [file.path] }, "parent");
  assert.deepEqual(workers[0].init?.instructions, { skills: [], contextFiles: [file] });
  grants.worktree = false;
  await sup.spawn(parent.agentId, { ...params, taskName: "grandchild" }, "child");
  assert.deepEqual(workers[1].init?.instructions, { skills: [], contextFiles: [] });
});

test("global discovery without an instruction root does not fall back to the host root", async t => {
  const root = mkdtempSync(join(tmpdir(), "rules-missing-root-")), hostAgentDir = join(root, "legacy");
  mkdirSync(hostAgentDir);
  writeFileSync(join(hostAgentDir, "AGENTS.md"), "not the instruction root");
  const sup = new Supervisor({ rootId: "missing", rootDir: join(root, "store"), hostAgentDir, policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd: root }), childContext: contribution(() => ({ grants: { ...DISCOVERY_OFF, global: true }, mainFiles: [] }), undefined), workerFactory: o => new CtlWorker(o.agentId) });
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
  const open = () => new Supervisor({ rootId: "registered", rootDir: state, store: new FileRunStore(state, "registered"), policy: { ...defaultSupervisorPolicy(), worktreeRoot: pool, repos: [{ repoId, checkoutPath: repo, readRoots: [repo], allowWriters: true }] }, childContext: contribution(() => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), undefined), governor: () => ({ ...testGovernor(), cwd: repo }), executors: { host, sandbox }, workerFactory: o => new CtlWorker(o.agentId) });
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
  const sup = new Supervisor({ rootId: "live", rootDir: join(root, "store"), policy: { ...defaultSupervisorPolicy(), maxDepth: 2, nesting: true }, governor: () => ({ ...testGovernor(), cwd }), childContext: contribution(() => settings.nested === undefined ? undefined : ({ grants: { ...DISCOVERY_OFF, parent: true, nested: settings.nested }, mainFiles: [] }), undefined), executors: { host, sandbox: host }, workerFactory: o => { const worker = new CtlWorker(o.agentId); workers.push(worker); return worker; } });
  t.after(async () => { release.resolve(); try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const spawn = () => sup.spawn("governor", { profile: "reader", isolation: "none", taskName: "reader", message: "Read." }, "reader");
  const offers = () => sup.runStore.readSince(0, 10_000).records.filter(r => r.kind === "agent.context_offered").length;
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
  assert.deepEqual(inventory(f.sup).find(row => row.agentId === child.agentId)?.paths, []);
});

for (const change of ["grant", "held snapshot"]) test(`a changed ${change} prevents publishing an earlier startup plan`, async t => {
  const root = mkdtempSync(join(tmpdir(), "startup-rule-")), cwd = join(root, "repo");
  mkdirSync(cwd);
  const held = { path: join(cwd, "held", "AGENTS.md"), content: "previously held" };
  const admission = { grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [held] };
  let starts = 0;
  const sup = new Supervisor({ rootId: "admission", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd, instructions: { skills: [], contextFiles: [] } }),
    childContext: contribution(() => admission, undefined), workerFactory: ({ agentId }) => { starts++; return new CtlWorker(agentId); } });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const lookup = sup.toolBroker.readWorkspace.bind(sup.toolBroker);
  t.mock.method(sup.toolBroker, "readWorkspace", async (...args: Parameters<typeof lookup>) => {
    const result = await lookup(...args);
    if (change === "grant") admission.grants.worktree = false;
    else admission.mainFiles = [{ ...held, content: "changed after selection" }];
    return result;
  });
  const spawn = () => sup.spawn("governor", { taskName: "held", profile: "reader", isolation: "none", message: "Read.", contextFiles: [held.path] }, "launch");
  await assert.rejects(spawn(), { code: "POLICY_DENIED", message: change === "grant" ? /discovery settings narrowed/ : /Parent context changed/ });
  assert.deepEqual(sup.list("governor"), []);
  assert.equal(starts, 0);
  t.mock.restoreAll(); admission.grants.worktree = true; admission.mainFiles = [held];
  await spawn(); assert.equal(starts, 1);
});

test("re-enabling nested admission resumes discovery without offering already-held snapshots", async t => {
  const f = discoveryFixture(t);
  const child = await f.spawn();
  const worker = f.workers[0];
  const first = await worker.call("read", { path: "first/data" });
  assert.equal(first.isError, false);
  assert.match(first.content, /first rule/);
  assert.ok("contextRevision" in first);
  worker.fire("context_accepted", { revision: first.contextRevision });
  const heldPaths = () => inventory(f.sup).find(row => row.agentId === child.agentId)?.paths;
  f.settings.nested = false;
  assert.deepEqual(await worker.call("read", { path: "second/data" }), { content: "second data", isError: false });
  assert.deepEqual(heldPaths(), [join(f.cwd, "first/AGENTS.md")]);
  f.settings.nested = true;
  assert.deepEqual(await worker.call("read", { path: "first/data" }), { content: "first data", isError: false });
  const second = await worker.call("read", { path: "second/data" });
  assert.equal(second.isError, false);
  assert.match(second.content, /second rule/);
  assert.ok("contextRevision" in second);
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

test("inventory keeps ordinary children with the same label and shows retirement instead of the last execution state", async t => {
  const { sup, dir } = mkSup({ policy: p => { p.nesting = true; p.maxDepth = 2; } });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(dir, { recursive: true, force: true }); } });
  const work = { taskName: "scan", profile: "reader", isolation: "none", message: "Read." } as const;
  const parent = await sup.spawn("governor", { ...work, review: gateSpec() }, "parent");
  const child = await sup.spawn(parent.agentId, work, "child");
  await sup.close("governor", child.agentId, "close");
  assert.ok(sup.list("governor").some(row => row.managedGateFor === parent.taskRunId));
  assert.deepEqual(inventory(sup), [
    { agentId: parent.agentId, parentId: null, label: "scan", state: "running", paths: [], complete: false },
    { agentId: child.agentId, parentId: parent.agentId, label: "scan", state: "closed", paths: [], complete: false },
  ]);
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
  assert.deepEqual(inventory(sup).map(r => [r.label, r.paths, r.complete]), [["rejected", [], false], ["active", [], false], ["queued", [], false]]);
});

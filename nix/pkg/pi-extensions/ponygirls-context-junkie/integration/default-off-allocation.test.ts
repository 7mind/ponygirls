import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, renameSync, rmSync, rmdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { contribution } from "./child-fixture.ts";
import { DISCOVERY_OFF } from "../rules.ts";
import { defaultSupervisorPolicy } from "../../ponygirls-subagents/src/policy.ts";
import { Supervisor, type SupervisorOptions } from "../../ponygirls-subagents/src/supervisor.ts";
import { GitWorkspaceManager } from "../../ponygirls-subagents/src/workspace.ts";
import { CtlWorker } from "../../ponygirls-subagents/tests/ctl-worker.ts";
import { testGovernor } from "../../ponygirls-subagents/tests/fake-worker.ts";

function fixture(t: TestContext, loaded: boolean) {
  const root = mkdtempSync(join(tmpdir(), "off-alloc-")), repo = join(root, "repo"), state = join(root, "state");
  mkdirSync(repo);
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=t@t", ...args], { encoding: "utf8" }).trim();
  git("init", "-q");
  writeFileSync(join(repo, "base"), "fixture\n");
  git("add", "."); git("commit", "-qm", "base");
  let sup: Supervisor | undefined;
  t.after(async () => { try { await sup?.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const open = (cwd: string, opts: Partial<SupervisorOptions> = {}) => sup = new Supervisor({ rootId: "off", rootDir: state, policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd }), workerFactory: o => new CtlWorker(o.agentId), ...(loaded ? { childContext: contribution(() => ({ grants: DISCOVERY_OFF, mainFiles: [] }), undefined) } : {}), ...opts });
  return { root, repo, state, git, open };
}

for (const loaded of [false, true]) {
  const mode = loaded ? "loaded off" : "absent";
  test(`${mode}: invalid startup tmp never allocates a writer or prunes a moved worktree`, async t => {
    const { root, repo, state, git, open } = fixture(t, loaded);
    const linked = join(root, "linked"), offline = join(root, "offline");
    git("worktree", "add", "-q", "--detach", linked, "HEAD");
    const admin = git("-C", linked, "rev-parse", "--absolute-git-dir");
    const head = git("-C", linked, "rev-parse", "HEAD");
    renameSync(linked, offline);
    const allocations = git("worktree", "list", "--porcelain"), sup = open(repo), before = sup.capacity();
    const tmp = join(state, "tmp");
    if (existsSync(tmp)) rmdirSync(tmp);
    writeFileSync(tmp, "not a directory");
    await assert.rejects(sup.spawn("governor", { taskName: "writer", message: "Write.", profile: "writer" }, "id"), { code: "ENOTDIR" });
    assert.deepEqual(sup.capacity(), before);
    assert.deepEqual(sup.list("governor"), []);
    assert.ok(existsSync(admin), "moved worktree administration must survive");
    assert.equal(git("worktree", "list", "--porcelain"), allocations);
    assert.ok(!existsSync(join(state, "worktrees")), "no worktree was allocated");
    renameSync(offline, linked);
    assert.equal(git("-C", linked, "rev-parse", "HEAD"), head);
  });

  for (const lock of ["unlocked", "ordinary prefix", "unreadable", "claim lookalike"] as const) test(`${mode}: ordinary reader ignores ${lock} worktree lock metadata without inspecting Git`, async t => {
    const { root, git, open } = fixture(t, loaded);
    const agentId = "a3594ce9-0d5e-4580-8d62-7304b96c2810", baseCommit = git("rev-parse", "HEAD");
    const leaf = `wt-reader-${baseCommit.slice(0, 12)}-${agentId}`, pool = join(root, "worktrees");
    const tree = lock === "claim lookalike" ? join(pool, leaf) : join(root, "reader");
    git("worktree", "add", "-q", "--detach", tree, "HEAD");
    const admin = git("-C", tree, "rev-parse", "--absolute-git-dir");
    if (lock === "claim lookalike") writeFileSync(join(pool, `.ponygirls-pending-${leaf}`), JSON.stringify({ version: 1, agentId, leaf, baseCommit }));
    const reason = lock === "ordinary prefix" ? "ponygirls-subagents pending ordinary maintenance" : lock === "claim lookalike" ? `ponygirls-subagents pending ${agentId}` : "ordinary maintenance";
    if (lock !== "unlocked") git("worktree", "lock", "--reason", reason, tree);
    if (lock === "unreadable") chmodSync(join(admin, "locked"), 0);
    let inspected = 0;
    class ObservedWorkspace extends GitWorkspaceManager {
      override describeCheckout(dir: string) { inspected++; return super.describeCheckout(dir); }
    }
    const sup = open(tree, { workspace: new ObservedWorkspace() });
    const child = await sup.spawn("governor", { taskName: "reader", message: "Read.", profile: "reader" }, "id");
    assert.equal(child.workdir, tree);
    assert.equal(inspected, 0);
  });

  for (const cause of ["dirty base", "missing directory"] as const) test(`${mode}: ${cause} rollback removes only its own writer allocation`, async t => {
    const { root, repo, git, open } = fixture(t, loaded), linked = join(root, "linked");
    git("worktree", "add", "-q", "--detach", linked, "HEAD");
    const admin = git("-C", linked, "rev-parse", "--absolute-git-dir");
    renameSync(linked, join(root, "offline"));
    const cwd = join(repo, "uncommitted");
    mkdirSync(cwd);
    writeFileSync(join(cwd, "new"), "not at HEAD");
    const allocations = git("worktree", "list", "--porcelain"), sup = open(cwd), before = sup.capacity();
    await assert.rejects(sup.spawn("governor", { taskName: "writer", message: "Write.", profile: "writer", ...(cause === "missing directory" ? { baseCommit: "HEAD" } : {}) }, "id"), cause === "dirty base" ? /checkout has uncommitted changes/ : /does not exist at the worktree's base commit/);
    assert.deepEqual(sup.capacity(), before);
    assert.deepEqual(sup.list("governor"), []);
    assert.ok(existsSync(admin));
    assert.equal(git("worktree", "list", "--porcelain"), allocations);
  });

  for (const fail of [false, true]) test(`${mode}: duplicate spawns wait for ${fail ? "failed" : "successful"} initialization`, async t => {
    const { repo, open } = fixture(t, loaded);
    const entered = Promise.withResolvers<void>(), finish = Promise.withResolvers<void>();
    let workers = 0;
    class InitializingWorker extends CtlWorker {
      override async request(op: string, payload: unknown) {
        if (op === "initialize") {
          entered.resolve();
          await finish.promise;
          if (fail) throw new Error("controlled initialization failure");
        }
        return super.request(op, payload);
      }
    }
    const sup = open(repo, { workerFactory: o => { workers++; return new InitializingWorker(o.agentId); } });
    const params = { taskName: "child", message: "Read.", profile: "reader", isolation: "none" } as const;
    const spawn = () => sup.spawn("governor", params, "request");
    const first = spawn(), initiating = fail ? assert.rejects(first, /controlled initialization failure/) : first;
    const queued = spawn();
    await entered.promise;
    const [accepted] = sup.list("governor");
    const replies: string[] = [];
    const duplicates = Promise.allSettled([queued, spawn().finally(() => replies.push("replay"))]);
    const conflict = assert.rejects(sup.spawn("governor", { ...params, message: "Changed." }, "request"), { code: "DUPLICATE_REQUEST" }).then(() => replies.push("conflict"));
    await new Promise(resolve => setImmediate(resolve));
    const early = replies.slice();
    finish.resolve();
    await initiating;
    await conflict;
    assert.deepEqual(early, [], "neither replay nor conflict may pass an initializing worker");
    const later = await spawn();
    assert.equal(later.status, fail ? "settled" : "running");
    assert.equal(later.agentId, accepted.id);
    assert.equal(later.taskRunId, accepted.currentTaskRunId);
    assert.deepEqual(await duplicates, [later, later].map(value => ({ status: "fulfilled", value })));
    assert.equal(workers, 1);
    assert.equal(sup.list("governor").length, 1);
  });
}

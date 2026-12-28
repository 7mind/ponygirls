import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { existsSync, linkSync, readFileSync, realpathSync, symlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { COPY_TIMEOUT_MS, GitCheckout, InMemoryCheckout, ReviewCopies, reviewCopyPrompt, type Checkout } from "../src/review-copy.ts";
import { FileRunStore } from "../src/store.ts";
import { MAX_TEXT_BYTES } from "../src/protocol.ts";
import { BASH_MAX_TIMEOUT_MS, REVIEW_FILE_SCRIPTS, TOOL_RESULT_MAX } from "../src/tools.ts";
import { captureCandidateCommit, GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

function git(dir: string, ...args: string[]) {
  return execFileSync("git", ["-c", "user.name=test", "-c", "user.email=test@example.com", "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgSign=false", ...args],
    { cwd: dir, timeout: 5000, encoding: "utf8", stdio: "pipe" }).trim();
}

function repository() {
  const repo = testDir("run-repo-");
  git(repo, "init", "-q");
  writeFileSync(join(repo, "tracked"), "first\n");
  writeFileSync(join(repo, ".gitignore"), "ignored\n");
  git(repo, "add", ".");
  git(repo, "commit", "-qm", "base");
  return repo;
}

const writer = { taskName: "unit", profile: "writer", message: "work", isolation: "none" } as const;
const running = { ...gateSpec(), run: true };

test("run is refused before gate admission without Git, a writer or its shell, including follow-ups", async t => {
  const { sup } = mkSup({});
  t.after(() => sup.shutdown());
  await assert.rejects(sup.spawn("governor", { ...writer, gate: running }, "no-git"), /git checkout/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", review: running }, "reader"), /writer/);
  const repo = repository();
  const h = mkSup({ workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  t.after(() => h.sup.shutdown());
  await assert.rejects(h.sup.spawn("governor", { ...writer, shell: false, gate: { reviewers: [running] } }, "shell"), /shell/);
  await assert.rejects(h.sup.spawn("governor", { ...writer, gate: { reviewers: [running], run: true } }, "panel"), /panel/);
  await assert.rejects(h.sup.spawn("governor", { ...writer, review: { ...running, run: 1 as unknown as true } }, "type"), /boolean/);
  assert.deepEqual(h.sup.list("governor"), []);
  const a = await h.sup.spawn("governor", { ...writer, shell: false }, "ordinary");
  h.workers[0]!.settle();
  await h.sup.serialized(() => {});
  await assert.rejects(h.sup.sendMessage("governor", a.agentId, "task", "again", { gate: running }, "again"), /shell/);
});

test("candidate commit probe rejects moving HEAD and distinguishes staged changes from ignored files", () => {
  const repo = repository();
  const tree = new GitWorkspaceManager().describeCheckout(repo)!;
  writeFileSync(join(repo, "ignored"), "ignored");
  assert.deepEqual(captureCandidateCommit(tree, () => ({})).commit, { head: tree.head, clean: true });
  writeFileSync(join(repo, "tracked"), "second");
  git(repo, "add", "tracked");
  assert.deepEqual(captureCandidateCommit(tree, () => ({})).commit, { head: tree.head, clean: false });
  const result = captureCandidateCommit(tree, () => {
    git(repo, "commit", "-qm", "changed");
    return { files: [] };
  });
  assert.deepEqual(result, { files: [] });
});

test("detached reviewer Git uses the frozen object, independent metadata and no checkout filter", async () => {
  const repo = repository();
  writeFileSync(join(repo, ".gitattributes"), "tracked filter=example\n");
  git(repo, "add", ".gitattributes");
  git(repo, "commit", "-qm", "attributes");
  const workspace = new GitWorkspaceManager();
  const wt = workspace.allocateWriter("test", repo, "HEAD", testDir("run-writer-"));
  const source = workspace.describeCheckout(wt.worktreePath)!;
  git(repo, "config", "filter.example.smudge", "echo unsafe");
  git(wt.worktreePath, "commit", "--allow-empty", "-qm", "later");
  const id = randomUUID();
  const copies = new ReviewCopies(testDir("run-root-"), new GitCheckout());
  const result = await copies.prepare(id, source, { head: source.head, clean: true }, () => true, new AbortController().signal);
  assert.ok(result.copied);
  const copy = result.path;
  assert.equal(git(copy, "rev-parse", "HEAD"), source.head);
  assert.equal(readFileSync(join(copy, "tracked"), "utf8"), "first\n");
  assert.equal(readFileSync(join(copy, ".git/objects/info/alternates"), "utf8").trim(), join(repo, ".git/objects"));
  assert.equal(git(copy, "remote"), "");
  git(copy, "switch", "-c", "reviewer-only");
  writeFileSync(join(copy, "tracked"), "mine");
  git(copy, "stash", "push");
  assert.ok(git(copy, "stash", "list"));
  assert.equal(git(repo, "stash", "list"), "");
  assert.equal(git(repo, "branch", "--list", "reviewer-only"), "");
  git(copy, "commit", "--allow-empty", "-qm", "private");
  assert.throws(() => git(repo, "cat-file", "-e", git(copy, "rev-parse", "HEAD")));
  assert.throws(() => git(copy, "push", "origin", "HEAD"));
  assert.equal(readFileSync(join(wt.worktreePath, "tracked"), "utf8"), "first\n");
  await copies.remove(id);
  assert.ok(!existsSync(copy));
});

test("checkout deadline aborts and joins before removing a partial copy", async t => {
  const source = new GitWorkspaceManager().describeCheckout(repository())!;
  const checkout = new InMemoryCheckout();
  let path = "";
  let aborted = false;
  checkout.handler = (dir, _objects, _head, signal) => new Promise(resolve => {
    path = dir;
    signal.addEventListener("abort", () => { aborted = true; resolve(); });
  });
  const copies = new ReviewCopies(testDir("run-timeout-"), checkout);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const pending = copies.prepare(randomUUID(), source, { head: source.head, clean: true }, () => true, new AbortController().signal);
  t.mock.timers.tick(COPY_TIMEOUT_MS - 1);
  assert.ok(existsSync(path));
  assert.equal(aborted, false);
  t.mock.timers.tick(1);
  const result = await pending;
  assert.equal(aborted, true);
  assert.ok(!result.copied);
  assert.match(result.reason, /timed out/);
  assert.ok(!existsSync(path));
});

test("reviewer file jobs permit edits in the copy but deny absolute, relative, symlink and hard-link escapes", () => {
  const copy = realpathSync(testDir("review-files-"));
  const repo = repository();
  const file = join(repo, "tracked");
  symlinkSync(repo, join(copy, "link"));
  symlinkSync(file, join(copy, "leaf"));
  linkSync(file, join(copy, "hard"));
  const invoke = (tool: "write" | "edit", path: string) => execFileSync(process.execPath,
    ["-e", REVIEW_FILE_SCRIPTS[tool], copy, tool], { cwd: copy, timeout: 5000, stdio: "pipe",
      input: JSON.stringify({ path, content: "first\n", edits: [{ oldText: "first", newText: "second" }] }) });
  invoke("write", "dir/file");
  invoke("edit", join(copy, "dir/file"));
  assert.equal(readFileSync(join(copy, "dir/file"), "utf8"), "second\n");
  for (const tool of ["edit", "write"] as const) {
    for (const path of [file, `../${repo.split("/").at(-1)}/tracked`, "link/tracked", "leaf", "hard"]) assert.throws(() => invoke(tool, path));
  }
  assert.equal(readFileSync(file, "utf8"), "first\n");
});

function fixture(t: TestContext, reviewCheckout?: Checkout) {
  const dir = testDir("run-supervisor-");
  const repo = repository();
  const open = () => mkSup({ dir, store: new FileRunStore(dir, "root-1"), reviewCheckout, workspace: new GitWorkspaceManager(),
    governor: () => ({ ...testGovernor(), cwd: repo }), policy: p => {
      p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true },
        { repoId: "hidden", checkoutPath: repo, readRoots: [], allowWriters: true }];
    } });
  const h = open();
  t.after(() => h.sup.shutdown());
  return { ...h, repo, open };
}

type Fixture = ReturnType<typeof fixture>;

async function reviewer(h: Fixture, run: string, slot: number, round: number) {
  const id = h.sup.gateController.inspect(run)!.reviewerIds[slot]!;
  await until(() => !!h.byAgent(id)[round - 1]?.init, 8000, "reviewer initialized");
  return h.byAgent(id)[round - 1]!;
}

function records(h: Fixture) {
  return h.sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "gate.review_copy").map(r => r.body);
}

for (const run of [false, undefined]) test(`run=${run}: the reviewer reads the original without extra authority or copy records`, async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: { ...gateSpec(), run } }, "base");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  assert.equal(w.init!.workdir, a.workdir);
  assert.equal(w.init!.writable, false);
  assert.equal((await w.call("bash", { command: "true" })).isError, true);
  assert.equal((await w.call("write", { path: "test", content: "no" })).isError, true);
  assert.ok(!Object.hasOwn(h.sup.gateController.inspect(a.taskRunId)!.candidate!, "commit"));
  assert.deepEqual(records(h), []);
});

test("only the requested reviewer of a mixed panel runs, and a repair replaces its copy at the same path", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: { reviewers: [running, gateSpec()] } }, "panel");
  const main = h.workers[0]!;
  writeFileSync(join(h.repo, "ignored"), "not committed");
  main.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const peer = await reviewer(h, a.taskRunId, 1, 1);
  const copy = String(w.init!.workdir);
  assert.notEqual(copy, a.workdir);
  assert.equal(git(copy, "rev-parse", "HEAD"), git(h.repo, "rev-parse", "HEAD"));
  assert.ok(!existsSync(join(copy, "ignored")));
  assert.equal(w.init!.writable, true);
  assert.equal(peer.init!.workdir, a.workdir);
  assert.equal((await peer.call("bash", { command: "false" })).isError, true);
  assert.deepEqual(w.init!.externalTools, []);
  for (const tool of ["bg_task", "spawn_agent", "send_message", "list_agents", "external"]) {
    assert.ok(!w.initTools.includes(tool));
    assert.match((await w.call(tool, {})).content, /POLICY_DENIED/);
  }
  for (const tool of ["write", "edit", "bash"]) assert.ok(w.initTools.includes(tool));
  assert.equal((await w.call("bash", { command: "test", timeout: 600 })).isError, false);
  assert.equal(h.executors.host.specs.at(-1)!.cwd, copy);
  assert.equal(h.executors.host.specs.at(-1)!.timeoutMs, BASH_MAX_TIMEOUT_MS);
  assert.equal((await w.call("write", { path: "new", content: "text" })).isError, false);
  assert.equal(h.executors.host.specs.at(-1)!.argv[2], REVIEW_FILE_SCRIPTS.write);
  writeFileSync(join(copy, "leftover"), "must disappear");
  await w.decide(revise("candidate-1"));
  await peer.decide(approve("candidate-1"));
  await until(() => main.generation === 2);
  assert.ok(!existsSync(copy));
  writeFileSync(join(h.repo, "tracked"), "repaired");
  git(h.repo, "commit", "-qam", "repair");
  main.settle();
  const again = await reviewer(h, a.taskRunId, 0, 2);
  assert.equal(again.init!.workdir, copy);
  assert.equal(readFileSync(join(copy, "tracked"), "utf8"), "repaired");
  assert.ok(!existsSync(join(copy, "leftover")));
  await again.decide(approve("candidate-2"));
  await (await reviewer(h, a.taskRunId, 1, 2)).decide(approve("candidate-2"));
  await until(() => terminals(h.sup, a.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["passed"]);
  assert.ok(!existsSync(copy));
  assert.deepEqual(records(h).map(r => [r.round, r.reviewerId, r.copied]), [[1, w.agentId, true], [2, w.agentId, true]]);
});

test("sandbox binds only the copy writable and falls back if the writer cannot read the object store", async t => {
  const h = fixture(t);
  for (const repoId of ["repo", "hidden"]) {
    const a = await h.sup.spawn("governor", { ...writer, taskName: repoId, isolation: "sandbox", repoId, review: running }, repoId);
    h.byAgent(a.agentId)[0]!.settle();
    const w = await reviewer(h, a.taskRunId, 0, 1);
    const shell = await w.call("bash", { command: "test" });
    if (repoId === "repo") {
      assert.equal(shell.isError, false, shell.content);
      const spec = h.executors.sandbox.specs.at(-1)!;
      assert.equal(spec.view!.network, false);
      assert.equal(spec.view!.writableRoot, w.init!.workdir);
      assert.notEqual(spec.view!.writableRoot, a.workdir);
      assert.deepEqual(spec.view!.readOnlyRoots, [a.workdir]);
      assert.ok(spec.view!.readRoots.includes(h.repo));
    } else {
      assert.equal(shell.isError, true);
      assert.equal(w.init!.workdir, a.workdir);
      assert.match(String(records(h).at(-1)!.reason), /objects/);
    }
    await w.decide(approve("candidate-1"));
    await until(() => terminals(h.sup, a.taskRunId).length > 0);
    assert.deepEqual(terminals(h.sup, a.taskRunId), ["succeeded"]);
  }
});

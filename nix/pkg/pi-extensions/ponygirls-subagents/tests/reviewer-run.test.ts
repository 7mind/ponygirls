import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { existsSync, linkSync, readFileSync, realpathSync, symlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { COPY_TIMEOUT_MS, GitCheckout, InMemoryCheckout, ReviewCopies } from "../src/review-copy.ts";
import { REVIEW_FILE_SCRIPTS } from "../src/tools.ts";
import { captureCandidateCommit, GitWorkspaceManager } from "../src/workspace.ts";
import { gateSpec, mkSup } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";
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

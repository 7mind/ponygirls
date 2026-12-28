import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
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

/** Behavioral-Active × Blackbox × Group; which directory "this project" is, over repositories that git made in a temporary directory. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, realpathSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { resolveProject } from "../../ponygirls-inbox/src/project.ts";
import { collectedProject } from "../src/project.ts";

/** Git as a test runs it: no configuration of the user or the system, and no repository of the caller. */
function git(cwd: string, ...args: string[]): void {
  const env: NodeJS.ProcessEnv = { PATH: process.env.PATH, HOME: cwd, GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null" };
  execFileSync("git", ["-c", "user.name=Test", "-c", "user.email=test@example.invalid", "-c", "init.defaultBranch=main", "-c", "protocol.file.allow=always", ...args],
    { cwd, env, stdio: ["ignore", "pipe", "pipe"] });
}

const project = (cwd: string): string => collectedProject(cwd, resolveProject(cwd));

test("this project is the main checkout from anywhere in it and from a linked worktree; elsewhere it is the working directory", (t) => {
  const root = realpathSync(mkdtempSync(join(tmpdir(), "chronicle-project-")));
  t.after(() => { rmSync(root, { recursive: true, force: true }); });
  const main = join(root, "main");
  const deep = join(main, "src", "deep");
  mkdirSync(deep, { recursive: true });
  git(main, "init", "--quiet");
  git(main, "commit", "--quiet", "--allow-empty", "-m", "first");
  const worktree = join(root, "elsewhere", "linked");
  git(main, "worktree", "add", "--quiet", worktree);
  mkdirSync(join(worktree, "inner"));

  assert.equal(project(main), main);
  assert.equal(project(deep), main, "a subdirectory of the checkout");
  assert.equal(project(worktree), main, "a linked worktree is the main checkout's project");
  assert.equal(project(join(worktree, "inner")), main);

  const plain = join(root, "plain");
  mkdirSync(plain);
  assert.equal(project(plain), plain, "outside a repository");

  const bare = join(root, "bare.git");
  mkdirSync(bare);
  git(bare, "init", "--quiet", "--bare");
  assert.equal(project(bare), bare, "a bare repository has no checkout");

  const other = join(root, "other");
  mkdirSync(other);
  git(other, "init", "--quiet");
  git(other, "commit", "--quiet", "--allow-empty", "-m", "first");
  git(main, "submodule", "--quiet", "add", other, "module");
  const module = join(main, "module");
  assert.equal(project(module), module, "a submodule's common directory lies inside the outer repository's");
});

test("the project identity decides, not the working directory's own name", () => {
  assert.equal(collectedProject("/work/repo/src", "/work/repo/.git"), "/work/repo");
  assert.equal(collectedProject("/work/elsewhere/linked", "/work/repo/.git"), "/work/repo");
  assert.equal(collectedProject("/work/repo/module", "/work/repo/.git/modules/module"), "/work/repo/module");
  assert.equal(collectedProject("/work/bare.git", "/work/bare.git"), "/work/bare.git");
  assert.equal(collectedProject("/work/plain", "/work/plain"), "/work/plain");
});

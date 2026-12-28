import { spawn } from "node:child_process";
import { existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { rm } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import { err } from "./errors.ts";
import { pathWithin } from "./policy.ts";
import { resolveExe } from "./sandbox.ts";
import type { GitTree } from "./types.ts";
import { GIT_HARDENING, STAGED_ID, type CandidateCommit } from "./workspace.ts";

export const COPY_TIMEOUT_MS = 120_000;

export type ReviewCopy = { copied: true; path: string } | { copied: false; reason: string };

export interface Checkout {
  create(path: string, objects: string, head: string, signal: AbortSignal): Promise<void>;
}

export class InMemoryCheckout implements Checkout {
  handler: Checkout["create"] = async () => {};
  create(path: string, objects: string, head: string, signal: AbortSignal): Promise<void> {
    return this.handler(path, objects, head, signal);
  }
}

export class GitCheckout implements Checkout {
  async create(path: string, objects: string, head: string, signal: AbortSignal): Promise<void> {
    const git = resolveExe("git");
    const run = async (...args: string[]) => {
      signal.throwIfAborted();
      await new Promise<void>((complete, reject) => {
        // No inherited repository, templates, smudge filters, hooks or lazy fetches.
        const child = spawn(git, [...GIT_HARDENING, ...args], {
          cwd: path, stdio: "ignore",
          env: { GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null", GIT_ATTR_NOSYSTEM: "1", GIT_NO_REPLACE_OBJECTS: "1", GIT_ALLOW_PROTOCOL: "" },
        });
        const stop = () => child.kill("SIGKILL");
        signal.addEventListener("abort", stop, { once: true });
        child.once("error", reject);
        child.once("close", code => {
          signal.removeEventListener("abort", stop);
          if (code === 0) complete();
          else reject(err("WORKSPACE_UNAVAILABLE", `review checkout failed at ${args[0]}`));
        });
      });
    };
    await run("init", "--template=", `--object-format=${head.length === 64 ? "sha256" : "sha1"}`);
    writeFileSync(join(path, ".git", "objects", "info", "alternates"), `${objects}\n`, { flag: "wx" });
    await run("checkout", "--detach", "--no-recurse-submodules", head);
  }
}

/** Resolve only the controller-recorded administration, never the worktree's writable .git pointer. */
function commonDirectory(git: Pick<GitTree, "workTree" | "gitDir">): string {
  const admin = realpathSync(git.gitDir);
  const link = join(admin, "commondir");
  if (!existsSync(link)) return admin;
  if (!lstatSync(link).isFile()) throw err("WORKSPACE_UNAVAILABLE", "invalid git commondir");
  const common = realpathSync(resolve(admin, readFileSync(link, "utf8").trimEnd()));
  if (join(common, "worktrees") !== dirname(admin)) throw err("WORKSPACE_UNAVAILABLE", "unexpected worktree administration");
  return common;
}

export class ReviewCopies {
  private readonly root: string;
  private readonly checkout: Checkout;

  constructor(root: string, checkout: Checkout) {
    this.root = join(realpathSync(root), "review-copies");
    this.checkout = checkout;
  }

  private directory(id: string): string {
    if (!STAGED_ID.test(id) || !lstatSync(this.root).isDirectory()) throw err("WORKSPACE_UNAVAILABLE", "invalid reviewer copy directory");
    return join(this.root, id);
  }

  /** Called with the root lock held, before admitting any new execution. */
  sweep(): void {
    if (!existsSync(this.root)) return;
    if (!lstatSync(this.root).isDirectory()) throw err("WORKSPACE_UNAVAILABLE", "unsafe reviewer copy root");
    for (const id of readdirSync(this.root)) {
      if (STAGED_ID.test(id)) rmSync(this.directory(id), { recursive: true, force: true });
    }
  }

  async remove(id: string): Promise<void> {
    await rm(this.directory(id), { recursive: true, force: true });
  }

  async prepare(id: string, git: Pick<GitTree, "workTree" | "gitDir">, commit: CandidateCommit | undefined, readable: (objects: string) => boolean, signal: AbortSignal): Promise<ReviewCopy> {
    if (!commit) return { copied: false, reason: "candidate commit unknown" };
    if (!commit.clean) return { copied: false, reason: "uncommitted or untracked changes at freeze" };
    const deadline = new AbortController();
    const timer = setTimeout(() => deadline.abort(), COPY_TIMEOUT_MS);
    const stop = AbortSignal.any([signal, deadline.signal]);
    let created = false;
    try {
      const common = commonDirectory(git);
      const objects = join(common, "objects");
      if (basename(common) !== ".git" || /[\r\n]/.test(objects) || realpathSync(objects) !== objects || !lstatSync(objects).isDirectory() || !readable(objects)) {
        return { copied: false, reason: "Git objects not accessible in reviewer view" };
      }
      if (pathWithin(this.root, realpathSync(git.workTree)) || pathWithin(this.root, dirname(common))) {
        return { copied: false, reason: "review copy location inside source checkout" };
      }
      mkdirSync(this.root, { recursive: true, mode: 0o700 });
      const path = this.directory(id);
      mkdirSync(path, { mode: 0o700 });
      created = true;
      await this.checkout.create(path, objects, commit.head, stop);
      stop.throwIfAborted();
      return { copied: true, path };
    } catch {
      if (created) await this.remove(id);
      return { copied: false, reason: deadline.signal.aborted ? "checkout timed out" : signal.aborted ? "checkout cancelled" : "checkout failed" };
    } finally {
      clearTimeout(timer);
    }
  }
}

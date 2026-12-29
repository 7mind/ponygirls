import { spawn } from "node:child_process";
import { accessSync, chmodSync, closeSync, constants, existsSync, fstatSync, lchmodSync, lstatSync, mkdirSync, openSync, readFileSync, readdirSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { rm } from "node:fs/promises";
import { setImmediate } from "node:timers/promises";
import { dirname, join, resolve } from "node:path";
import { err } from "./errors.ts";
import { MAX_TEXT_BYTES } from "./protocol.ts";
import { fitsReviewPrompt } from "./recheck.ts";
import { BASH_DEFAULT_TIMEOUT_MS, BASH_MAX_TIMEOUT_MS } from "./tools.ts";
import { pathWithin } from "./policy.ts";
import { resolveExe } from "./sandbox.ts";
import type { GitTree } from "./types.ts";
import { GIT_HARDENING, indexFlagReason, readPointer, STAGED_ID, type CandidateCommit } from "./workspace.ts";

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
    // Stashes and test commits need a local identity even without host configuration.
    await run("config", "--local", "user.name", "Disposable reviewer");
    await run("config", "--local", "user.email", "reviewer@example.invalid");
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

// A linked writer may have a separate main checkout. Its .git marker can
// veto placement, never supply the alternate used for the copy.
function insideSource(root: string, workTree: string, common: string): boolean {
  if (pathWithin(root, realpathSync(workTree)) || pathWithin(root, common)) return true;
  for (let dir = dirname(root); dir !== dirname(dir); dir = dirname(dir)) {
    const marker = join(dir, ".git");
    if (marker === common) return true;
    if (!lstatSync(marker, { throwIfNoEntry: false })?.isFile()) continue;
    const target = /^gitdir: (.+)$/.exec(readPointer(marker));
    if (target && pathWithin(realpathSync(resolve(dir, target[1]!)), common)) return true;
  }
  return false;
}

// A surviving job can still swap directory entries. Linux O_PATH (not exposed by Node)
// pins even mode-000 directories. Descend via that handle, never through a replaceable name.
const LINUX_O_PATH = 0o10000000;
const OWNER_RWX = 0o700;
const REPAIR_BATCH = 32;
function* makeRemovable(path: string): Generator<void> {
  const st = lstatSync(path, { throwIfNoEntry: false });
  if (!st?.isDirectory()) return;
  const fd = process.platform === "linux" ? openSync(path, LINUX_O_PATH | constants.O_DIRECTORY | constants.O_NOFOLLOW) : null;
  try {
    const dir = fd === null ? path : `/proc/self/fd/${fd}`;
    if (fd !== null) {
      const opened = fstatSync(fd);
      if (opened.dev !== st.dev || opened.ino !== st.ino) throw err("WORKSPACE_UNAVAILABLE", "review directory changed during cleanup");
    }
    if ((st.mode & OWNER_RWX) !== OWNER_RWX) {
      if (fd === null) lchmodSync(dir, OWNER_RWX); // Darwin
      else chmodSync(dir, OWNER_RWX);
    }
    yield;
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      if (entry.isDirectory()) yield* makeRemovable(join(dir, entry.name));
    }
  } finally {
    if (fd !== null) closeSync(fd);
  }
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
  sweep(): string[] {
    const failures: string[] = [];
    try {
      if (!existsSync(this.root)) return failures;
      if (!lstatSync(this.root).isDirectory()) return ["unsafe reviewer copy root; cleanup skipped"];
      for (const id of readdirSync(this.root)) {
        if (!STAGED_ID.test(id)) continue;
        try {
          const path = this.directory(id);
          for (const _ of makeRemovable(path)) { /* synchronous at open under the root lock */ }
          rmSync(path, { recursive: true, force: true });
        } catch {
          // A surviving host job may still be writing. Exclusive mkdir prevents reuse.
          failures.push(`could not remove abandoned review copy ${id}`);
        }
      }
    } catch {
      failures.push("could not inspect abandoned review copies");
    }
    return failures;
  }

  async remove(id: string): Promise<void> {
    const path = this.directory(id);
    let visited = 0;
    for (const _ of makeRemovable(path)) {
      if (++visited % REPAIR_BATCH === 0) await setImmediate();
    }
    await rm(path, { recursive: true, force: true });
  }

  async prepare(id: string, git: Pick<GitTree, "workTree" | "gitDir">, commit: CandidateCommit | undefined, readable: (objects: string) => boolean, signal: AbortSignal): Promise<ReviewCopy> {
    if (!commit) return { copied: false, reason: "candidate commit unknown" };
    if (commit.indexFlags) return { copied: false, reason: indexFlagReason(commit.indexFlags) };
    if (!commit.clean) return { copied: false, reason: "uncommitted or untracked changes at freeze" };
    const deadline = new AbortController();
    const timer = setTimeout(() => deadline.abort(), COPY_TIMEOUT_MS);
    const stop = AbortSignal.any([signal, deadline.signal]);
    let created = false;
    try {
      const common = commonDirectory(git);
      const objects = join(common, "objects");
      if (/[\r\n]/.test(objects) || realpathSync(objects) !== objects || !lstatSync(objects).isDirectory()) {
        return { copied: false, reason: "unsafe Git alternate path" };
      }
      accessSync(objects, constants.R_OK | constants.X_OK);
      if (!readable(objects)) {
        return { copied: false, reason: "Git objects not accessible in reviewer view" };
      }
      if (insideSource(this.root, git.workTree, common)) {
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

export interface ReviewCopyReport {
  round: number;
  reviewerIndex: number;
  reviewerId: string;
  candidateId: string;
  copied: boolean;
  reason?: string;
}

export function reviewCopyPrompt(prompt: string, copy: ReviewCopy, original: string, recheck?: boolean): string {
  const paragraph = copy.copied
    ? `Your shell (default ${BASH_DEFAULT_TIMEOUT_MS / 1000}s, maximum ${BASH_MAX_TIMEOUT_MS / 1000}s), write and edit tools are for the disposable checkout ${JSON.stringify(copy.path)}. Its changes are discarded and never part of the candidate. Filtered files are as stored in Git; ignored outputs and submodule contents are absent. Read expanded files and any missing outputs in the original ${JSON.stringify(original)}, which you must not modify. Cite only the candidate and controller checks as instructed; describe your runs as your observations in the finding text.`
    : `Read-only review without a shell: ${copy.reason}.`;
  const prefix = `${paragraph}\n\n`;
  if (fitsReviewPrompt(prefix + prompt)) return prefix + prompt;
  if (recheck) throw err("PAYLOAD_TOO_LARGE", "required recheck content and review copy instructions exceed prompt limit");
  // Preserve the verdict contract at the end of the prompt as well as the rubric at the start.
  const cut = "\n[review prompt shortened]\n";
  const half = Math.floor((MAX_TEXT_BYTES - Buffer.byteLength(prefix + cut)) / 2);
  const bytes = Buffer.from(prompt);
  let first = half, last = bytes.length - half;
  while ((bytes[first]! & 0xc0) === 0x80) first--;
  while ((bytes[last]! & 0xc0) === 0x80) last++;
  return prefix + bytes.toString("utf8", 0, first) + cut + bytes.toString("utf8", last);
}

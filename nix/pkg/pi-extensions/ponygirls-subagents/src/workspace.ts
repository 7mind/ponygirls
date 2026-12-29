/**
 * ponygirls-subagents — workspace manager.
 *
 * Readers inspect an explicitly selected workspace view (with dirty-state
 * reporting). A writer with isolation "worktree" or "sandbox" starts from a
 * recorded commit in a separate worktree; allocation grants confer no write
 * access to the original checkout, the parent worktree, or a sibling
 * worktree. A writer with isolation "none" edits its owner's working
 * directory in place; only its git metadata is described here. The same
 * holds for a workspace its caller prepared and assigned at spawn: it is
 * described, never allocated or released.
 *
 * Startup failure rolls back only artifacts created by that startup; it
 * never falls back to editing the parent directory. No merges, commits,
 * dirty-worktree removals, or hook executions happen implicitly.
 */

import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { closeSync, constants, existsSync, fstatSync, lstatSync, mkdirSync, openSync, readFileSync, readSync, readlinkSync, realpathSync, rmSync, statSync, writeFileSync } from "node:fs";
import { isAbsolute, join, relative, resolve } from "node:path";
import { isUtf8 } from "node:buffer";
import type { GitTree } from "./types.ts";
import { err } from "./errors.ts";

export interface WorktreeAllocation {
  repoId: string;
  checkoutPath: string;
  worktreePath: string;
  /**
   * The worktree's git dir, recorded at creation. Host git always targets
   * it explicitly: the worktree's own `.git` file is writable by the agent
   * and must never steer host git to another repository or config.
   */
  gitDir: string;
  baseCommit: string;
  /** True when the base checkout had uncommitted changes at allocation. */
  baseDirty: boolean;
  /**
   * Canonical pool namespace, set by the supervisor wrapper only (never
   * the backends): present for pooled allocations, absent otherwise.
   */
  poolRoot?: string | null;
  stagingId?: string;
}

/** A git checkout as found from a working directory. */
export interface CheckoutInfo {
  workTree: string;
  gitDir: string;
  head: string;
}

/** The resolved path of an existing directory (symlinks followed), or null. */
export function realDirectory(path: string): string | null {
  try {
    const real = realpathSync(path);
    return statSync(real).isDirectory() ? real : null;
  } catch {
    return null;
  }
}

export interface WorkspaceDiff {
  baseCommit: string;
  changedFiles: string[];
  /** Bounded unified diff; truncated flag when capped. */
  diff: string;
  truncated: boolean;
}

export interface WriterDestination { checkoutPath: string; commonDir: string; worktreePath: string; baseCommit: string }
export type BeforeWorktreeAdd = (destination: WriterDestination) => void;

export interface WorkspaceManager {
  readonly backend: string;
  /** The checkout containing `dir`, or null when it is not in a git checkout with a commit. */
  describeCheckout(dir: string): CheckoutInfo | null;
  allocateWriter(repoId: string, checkoutPath: string, baseCommit: string, destDir: string, stagingId?: string, beforeAdd?: BeforeWorktreeAdd): WorktreeAllocation;
  releaseAllocation(allocation: WorktreeAllocation, opts?: { prune?: boolean; exact?: boolean }): void;
  workspaceStatus(allocation: WorktreeAllocation): { dirty: boolean; changedFiles: string[] };
  diff(allocation: WorktreeAllocation, maxBytes: number): WorkspaceDiff;
}

const GIT_TIMEOUT_MS = 30_000;
const GIT_MAX_BUFFER = 16 * 1024 * 1024;
const INDEX_INVENTORY_BYTES = 64 * 1024 * 1024;
/** No hooks, fsmonitor commands, or untracked caches when the host runs git. */
export const GIT_HARDENING = ["-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "core.untrackedCache=false"];

/**
 * Repo IDs that keep their verbatim physical leaf name: single path
 * components that cannot traverse (no slashes, NUL, or bare dot names).
 * Logical repo IDs stay unrestricted plain strings everywhere else
 * (policy, registration, grants); only the on-disk leaf is encoded.
 */
const SAFE_LEAF_ID = /^(?!\.{1,2}$)[A-Za-z0-9._-]{1,64}$/;

/**
 * A physically single, traversal-free worktree leaf component for a repo
 * ID inside the exact session destination. Safe IDs keep the historical
 * `wt-<repoId>-<commit>-<unique>` name; anything else (slashes, dots,
 * length) gets an opaque `wt-h-<sha256>-<commit>-<unique>` name keyed by
 * the full logical ID. Deterministic in repoId+commit+unique.
 */
export function encodeWorktreeLeaf(repoId: string, commitShort: string, unique: string | number): string {
  if (SAFE_LEAF_ID.test(repoId)) return `wt-${repoId}-${commitShort}-${unique}`;
  const digest = createHash("sha256").update(repoId, "utf8").digest("hex").slice(0, 32);
  return `wt-h-${digest}-${commitShort}-${unique}`;
}

export const STAGED_ID = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;

export function stagedWorktreeLeaf(leaf: string): { base: string; agentId: string } | null {
  const m = /^wt-(.{1,64})-([a-f0-9]{12})-([a-f0-9-]{36})$/.exec(leaf);
  return m && SAFE_LEAF_ID.test(m[1]!) && STAGED_ID.test(m[3]!) ? { base: m[2]!, agentId: m[3]! } : null;
}

/** Host environment without inherited GIT_* overrides. */
export function gitEnv(host: NodeJS.ProcessEnv): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [k, v] of Object.entries(host)) {
    if (v !== undefined && !k.startsWith("GIT_")) env[k] = v;
  }
  env["GIT_OPTIONAL_LOCKS"] = "0";
  return env;
}

function runGit(args: string[], cwd: string, maxBuffer: number): { ok: true; out: string } | { ok: false; message: string; overflow: boolean } {
  const r = spawnSync("git", [...GIT_HARDENING, ...args], { cwd, env: gitEnv(process.env), encoding: "utf8", timeout: GIT_TIMEOUT_MS, maxBuffer });
  if (r.error) return { ok: false, message: r.error.message, overflow: (r.error as NodeJS.ErrnoException).code === "ENOBUFS" };
  if (r.status !== 0) return { ok: false, overflow: false, message: (r.stderr ?? "").trim() || `git exited ${r.status}` };
  return { ok: true, out: r.stdout ?? "" };
}

/** Git against the registered (trusted) checkout. */
function git(checkoutPath: string, args: string[]): { ok: true; out: string } | { ok: false; message: string } {
  const r = runGit(["-C", checkoutPath, ...args], checkoutPath, GIT_MAX_BUFFER);
  return r.ok ? { ok: true, out: r.out.trim() } : r;
}

/** Git against an agent worktree, pinned to its recorded git dir. */
function worktreeGit(worktreePath: string, gitDir: string, args: string[], maxBuffer?: number): ReturnType<typeof runGit> {
  return runGit(["--git-dir", gitDir, "--work-tree", worktreePath, ...args], worktreePath, maxBuffer ?? GIT_MAX_BUFFER);
}

const MAX_POINTER_BYTES = 8192;

export function readPointer(path: string): string {
  const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = fstatSync(fd);
    if (!st.isFile() || st.size > MAX_POINTER_BYTES) throw new Error("invalid gitfile");
    const bytes = Buffer.alloc(MAX_POINTER_BYTES + 1);
    const n = readSync(fd, bytes);
    if (n !== st.size || !isUtf8(bytes.subarray(0, n))) throw new Error("changed gitfile");
    return bytes.toString("utf8", 0, n).trimEnd();
  } finally { closeSync(fd); }
}

export function verifyTree({ git: { workTree, gitDir }, recordedTree, managed }: { git: GitTree; recordedTree?: string; managed: boolean }): void {
  if (!isAbsolute(workTree) || !isAbsolute(gitDir) || lstatSync(workTree).isSymbolicLink() || lstatSync(gitDir).isSymbolicLink()) {
    throw new Error("invalid workspace");
  }
  const real = realpathSync(workTree);
  if (recordedTree && recordedTree !== workTree) {
    // A vanished alias is harmless, but a replacement at that path must not be trusted.
    try {
      if (realpathSync(recordedTree) !== real) throw new Error("workspace mismatch");
    } catch (e) {
      const code = (e as NodeJS.ErrnoException).code;
      if (code !== "ENOENT" && code !== "ENOTDIR") throw e;
    }
  }
  const pointer = join(workTree, ".git");
  const dir = realpathSync(gitDir);
  if (!managed && lstatSync(pointer).isDirectory() && realpathSync(pointer) === dir) return;
  const target = /^gitdir: (.+)$/.exec(readPointer(pointer));
  if (!target || realpathSync(resolve(workTree, target[1]!)) !== dir) throw new Error("changed gitfile");
  if (managed || existsSync(join(dir, "commondir"))) {
    const backlink = readPointer(join(dir, "gitdir"));
    if (!backlink || realpathSync(resolve(dir, backlink)) !== join(real, ".git")) throw new Error("workspace backlink mismatch");
  }
}

export interface CandidateCommit {
  head: string;
  clean: boolean;
  indexFlags?: true | "too_large";
}

export function indexFlagReason(flags: NonNullable<CandidateCommit["indexFlags"]>): string {
  return flags === "too_large" ? "Git index inventory too large to verify" : "Git index has assume-unchanged or skip-worktree entries";
}

/** Sample on both sides of fingerprinting; an unverified tree has no publishable commit. */
export function candidateCommit(git: GitTree, inventoryBytes?: number): CandidateCommit | undefined {
  try { verifyTree({ git, managed: false }); }
  catch { return undefined; }
  const status = worktreeGit(git.workTree, git.gitDir, ["status", "--porcelain=v1", "-z", "-uall", "--no-renames", "--ignore-submodules=none"]);
  if (!status.ok) return undefined;
  const head = worktreeGit(git.workTree, git.gitDir, ["rev-parse", "--verify", "HEAD^{commit}"]);
  if (!head.ok || !/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(head.out.trim())) return undefined;
  const inventory = worktreeGit(git.workTree, git.gitDir, ["ls-files", "-v", "-z"], inventoryBytes ?? INDEX_INVENTORY_BYTES);
  if (!inventory.ok) return inventory.overflow ? { head: head.out.trim(), clean: false, indexFlags: "too_large" } : undefined;
  // -v lowercases assume-unchanged tags, including S (skip-worktree).
  if (/(?:^|\0)[a-zS] /.test(inventory.out)) return { head: head.out.trim(), clean: false, indexFlags: true };
  return { head: head.out.trim(), clean: status.out.length === 0 };
}

const STAGING_REASON = "ponygirls-subagents pending ";

export function stagingReason(agentId: string): string {
  return `${STAGING_REASON}${agentId}`;
}

export function worktreeClaim(gitDir: string): string | null {
  let fd: number;
  try { fd = openSync(join(gitDir, "locked"), constants.O_RDONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW); }
  catch (error) { if ((error as NodeJS.ErrnoException).code === "ENOENT") return null; throw error; }
  try {
    if (!fstatSync(fd).isFile()) throw err("WORKSPACE_UNAVAILABLE", "Worktree lock is not a regular file");
    const bytes = Buffer.alloc(256), n = readSync(fd, bytes, 0, bytes.length, 0);
    const reason = bytes.toString("utf8", 0, n).trimEnd();
    return reason.startsWith(STAGING_REASON) ? reason : null;
  } finally { closeSync(fd); }
}

export class GitWorkspaceManager implements WorkspaceManager {
  readonly backend = "git-worktree";

  describeCheckout(dir: string): CheckoutInfo | null {
    const where = git(dir, ["rev-parse", "--show-toplevel", "--absolute-git-dir"]);
    if (!where.ok) return null;
    const [workTree, gitDir] = where.out.split("\n");
    const head = git(dir, ["rev-parse", "--verify", "HEAD^{commit}"]);
    if (!head.ok || !workTree || !gitDir) return null;
    return { workTree, gitDir, head: head.out };
  }

  allocateWriter(repoId: string, checkoutPath: string, baseCommit: string, destDir: string, stagingId?: string, beforeAdd?: BeforeWorktreeAdd): WorktreeAllocation {
    if (!existsSync(join(checkoutPath, ".git")) && !existsSync(checkoutPath)) {
      throw err("WORKSPACE_UNAVAILABLE", `checkout missing: ${checkoutPath}`);
    }
    const rev = git(checkoutPath, ["rev-parse", "--verify", `${baseCommit}^{commit}`]);
    if (!rev.ok) throw err("WORKSPACE_UNAVAILABLE", `unresolvable base commit: ${rev.message}`);
    const resolved = rev.out;
    const status = git(checkoutPath, ["status", "--porcelain"]);
    const baseDirty = status.ok && status.out.length > 0;
    mkdirSync(destDir, { recursive: true });
    const worktreePath = join(destDir, encodeWorktreeLeaf(repoId, resolved.slice(0, 12), stagingId ?? Date.now()));
    const commonDir = git(checkoutPath, ["rev-parse", "--path-format=absolute", "--git-common-dir"]);
    if (!commonDir.ok) throw err("WORKSPACE_UNAVAILABLE", commonDir.message);
    beforeAdd?.({ checkoutPath, commonDir: commonDir.out, worktreePath, baseCommit: resolved });
    const add = git(checkoutPath, ["worktree", "add", ...(stagingId ? ["--lock", "--reason", stagingReason(stagingId)] : []), "--detach", worktreePath, resolved]);
    if (!add.ok) {
      // Roll back only artifacts created by this startup.
      if (!beforeAdd) rmSync(worktreePath, { recursive: true, force: true });
      throw err("WORKSPACE_UNAVAILABLE", `worktree creation failed: ${add.message}`);
    }
    // Record the git dir now, before any agent can rewrite the .git file.
    const pointer = /^gitdir: (.+)$/m.exec(readFileSync(join(worktreePath, ".git"), "utf8"));
    const gitDir = pointer?.[1]?.trim() ?? "";
    if (!isAbsolute(gitDir) || relative(commonDir.out, gitDir).startsWith("..")) {
      git(checkoutPath, ["worktree", "remove", "--force", ...(stagingId ? ["--force"] : []), worktreePath]);
      rmSync(worktreePath, { recursive: true, force: true });
      throw err("WORKSPACE_UNAVAILABLE", `cannot determine the git dir of ${worktreePath}`);
    }
    return { repoId, checkoutPath, worktreePath, gitDir, baseCommit: resolved, baseDirty, ...(stagingId ? { stagingId } : {}) };
  }

  releaseAllocation(allocation: WorktreeAllocation, opts?: { prune?: boolean; exact?: boolean }): void {
    if (!opts?.prune) return; // Retained files need an explicit user action.
    const st = this.workspaceStatus(allocation);
    if (st.dirty) {
      throw err("CONFLICT", "refusing to prune a dirty worktree without explicit user action");
    }
    if (allocation.stagingId && worktreeClaim(allocation.gitDir) !== stagingReason(allocation.stagingId)) throw err("CONFLICT", `Pending worktree claim changed: ${allocation.worktreePath}`);
    const rm = git(allocation.checkoutPath, ["worktree", "remove", "--force", ...(allocation.stagingId ? ["--force"] : []), allocation.worktreePath]);
    if (!rm.ok) throw err("WORKSPACE_UNAVAILABLE", `worktree remove failed: ${rm.message}`);
    if (!opts.exact) git(allocation.checkoutPath, ["worktree", "prune"]);
  }

  workspaceStatus(allocation: WorktreeAllocation): { dirty: boolean; changedFiles: string[] } {
    if (!existsSync(allocation.worktreePath)) throw err("NOT_FOUND", `workspace missing: ${allocation.worktreePath}`);
    const status = worktreeGit(allocation.worktreePath, allocation.gitDir, ["status", "--porcelain=v1", "-z", "--no-renames", ...(allocation.stagingId ? ["--ignored", "--untracked-files=all", "--ignore-submodules=none"] : [])]);
    if (!status.ok) throw err("WORKSPACE_UNAVAILABLE", status.message);
    const changedFiles = parsePorcelainZ(status.out).map((e) => e.path);
    return { dirty: changedFiles.length > 0, changedFiles };
  }

  diff(allocation: WorktreeAllocation, maxBytes: number): WorkspaceDiff {
    if (!existsSync(allocation.worktreePath)) throw err("NOT_FOUND", `workspace missing: ${allocation.worktreePath}`);
    const committed = committedDelta(allocation.worktreePath, allocation.gitDir, allocation.baseCommit);
    const st = this.workspaceStatus(allocation);
    const changed = new Set<string>([...committed.keys(), ...st.changedFiles]);
    const changedFiles = [...changed].sort();
    // Base-to-tree diff exposes committed + dirty tracked deltas; untracked files have no diff text.
    const d = worktreeGit(allocation.worktreePath, allocation.gitDir, ["diff", "--no-ext-diff", "--no-textconv", allocation.baseCommit, "--", "."]);
    if (!d.ok) throw err("WORKSPACE_UNAVAILABLE", d.message);
    const diff = d.out.length > maxBytes ? `${d.out.slice(0, maxBytes)}\n…[truncated]` : d.out;
    return { baseCommit: allocation.baseCommit, changedFiles, diff, truncated: d.out.length > maxBytes };
  }
}

/** Parse `git status --porcelain=v1 -z --no-renames` (NUL-separated, unquoted). */
export function parsePorcelainZ(out: string): Array<{ code: string; path: string }> {
  const entries: Array<{ code: string; path: string }> = [];
  for (const raw of out.split("\0")) {
    if (raw.length < 4) continue;
    entries.push({ code: raw.slice(0, 2), path: raw.slice(3) });
  }
  return entries;
}

/** Symlink identity: opaque SHA256 over the raw readlink bytes (one identity
 *  domain). A conditional text/hex split aliases raw bytes against a UTF8 target
 *  whose literal name is that hex, so all targets hash opaquely: `link:<sha256hex>`.
 *  No target text is recorded. Retains nofollow readlink + full lstat mode. */
function symlinkHash(full: string): string {
  const raw = readlinkSync(full, { encoding: "buffer" }) as Buffer;
  return `link:${createHash("sha256").update(raw).digest("hex")}`;
}

/** lstat-based existence (no-follow): dangling symlinks exist. */
function existsNoFollow(path: string): boolean {
  try {
    lstatSync(path);
    return true;
  } catch {
    return false;
  }
}

/** Committed delta base..HEAD as path -> status letter (A/M/D/T). Empty when base is null or HEAD equals base. */
function committedDelta(worktreePath: string, gitDir: string, baseCommit: string | null): Map<string, string> {
  const out = new Map<string, string>();
  if (baseCommit === null) return out;
  const d = worktreeGit(worktreePath, gitDir, ["diff", "--name-status", "-z", "--no-renames", baseCommit, "HEAD", "--"]);
  if (!d.ok) throw err("WORKSPACE_UNAVAILABLE", d.message);
  const parts = d.out.split("\0");
  for (let i = 0; i + 1 < parts.length; i += 2) {
    const status = (parts[i] ?? "").trim();
    const fp = parts[i + 1] ?? "";
    if (!status || !fp) continue;
    out.set(fp, status);
  }
  return out;
}

/** Hand-written dummy sharing the WorkspaceManager contract. */
export class DummyWorkspaceManager implements WorkspaceManager {
  readonly backend = "dummy";
  allocations: WorktreeAllocation[] = [];
  failAllocate = false;
  /** What describeCheckout reports for every directory. */
  checkout: CheckoutInfo | null = null;
  /**
   * Optional real git repo backing writer allocations with genuine
   * worktrees (retained rows prove through real backlinks and birth).
   * Unset keeps plain directories with mirrored backlink files: fast and
   * unprovable by design (retained rows using it fail closed on reopen).
   * Test-only opt-in; production paths always use the git backend.
   */
  gitRepoDir: string | null = null;
  private seq = 0;

  describeCheckout(_dir: string): CheckoutInfo | null {
    return this.checkout;
  }

  allocateWriter(repoId: string, checkoutPath: string, baseCommit: string, destDir: string, stagingId?: string): WorktreeAllocation {
    if (this.failAllocate) throw err("WORKSPACE_UNAVAILABLE", "dummy allocation failure");
    // Same physical naming contract as the git backend (single safe leaf),
    // so derivation and retention behave identically on both. The dummy
    // also mirrors git's administration backlink layout (worktree .git
    // file <-> admin gitdir file, canonical target) so backlink-proven
    // retention behaves identically too.
    const leaf = encodeWorktreeLeaf(repoId, String(baseCommit).slice(0, 12), this.seq++);
    const worktreePath = join(destDir, leaf);
    if (this.gitRepoDir !== null) {
      // Real backing: a genuine worktree in the given repo, so retained
      // rows carry provable identity (backlink + birth). Unpinned ("HEAD")
      // bases stay unpinned, exactly as the git backend records them.
      mkdirSync(destDir, { recursive: true });
      const add = spawnSync("git", ["-C", this.gitRepoDir, "worktree", "add", ...(stagingId ? ["--lock", "--reason", stagingReason(stagingId)] : []), "--detach", worktreePath, baseCommit], { encoding: "utf8" });
      if (add.status !== 0) throw err("WORKSPACE_UNAVAILABLE", `dummy real-backing worktree add failed: ${add.stderr}`);
      const dotGit = readFileSync(join(worktreePath, ".git"), "utf8");
      const pointer = /^gitdir: (.+)$/m.exec(dotGit);
      if (pointer === null) throw err("WORKSPACE_UNAVAILABLE", "dummy real-backing worktree has no gitdir pointer");
      const allocation: WorktreeAllocation = {
        repoId,
        checkoutPath,
        worktreePath,
        gitDir: pointer[1].trim(),
        baseCommit,
        baseDirty: false,
        ...(stagingId ? { stagingId } : {}),
      };
      this.allocations.push(allocation);
      return allocation;
    }
    const allocation: WorktreeAllocation = {
      repoId,
      checkoutPath,
      worktreePath: join(destDir, leaf),
      gitDir: join(destDir, `${leaf}.git`),
      ...(stagingId ? { stagingId } : {}),
      baseCommit,
      baseDirty: false,
    };
    mkdirSync(allocation.worktreePath, { recursive: true });
    mkdirSync(allocation.gitDir, { recursive: true });
    if (stagingId) writeFileSync(join(allocation.gitDir, "locked"), stagingReason(stagingId));
    writeFileSync(join(allocation.worktreePath, ".git"), `gitdir: ${allocation.gitDir}\n`);
    writeFileSync(join(allocation.gitDir, "gitdir"), `${realpathSync(allocation.worktreePath)}/.git\n`);
    this.allocations.push(allocation);
    return allocation;
  }

  releaseAllocation(allocation: WorktreeAllocation, opts?: { prune?: boolean; exact?: boolean }): void {
    if (!opts?.prune) return;
    rmSync(allocation.worktreePath, { recursive: true, force: true });
  }

  workspaceStatus(allocation: WorktreeAllocation): { dirty: boolean; changedFiles: string[] } {
    if (!existsSync(allocation.worktreePath)) throw err("NOT_FOUND", `workspace missing: ${allocation.worktreePath}`);
    return { dirty: false, changedFiles: [] };
  }

  diff(allocation: WorktreeAllocation, maxBytes: number): WorkspaceDiff {
    void maxBytes;
    return { baseCommit: allocation.baseCommit, changedFiles: [], diff: "", truncated: false };
  }
}

/**
 * Metadata-only candidate fingerprint: path, change kind, mode, content hash
 * for the review scope (allocation base..HEAD committed adds/edits/deletes,
 * dirty tracked changes, untracked files, deletions, symlink targets
 * (link + symlink permission bits), promised git-ignored outputs,
 * full permission modes for regular/special files). No per-round file-content archive:
 * unchanged tracked content is identified by the fixed Git base plus the
 * exact resulting content hashes of changed files. Never silently partial:
 * exceeding maxFiles fails closed instead of truncating the candidate.
 */
export interface FingerprintFile {
  path: string;
  kind: string;
  mode: string;
  hash: string;
}

export function fingerprintWorktree(
  worktree: { worktreePath: string; gitDir: string },
  baseCommit: string | null,
  promisedOutputs: string[],
  maxFiles = 2000,
): { baseCommit: string | null; textOnly: false; textHash: null; files: FingerprintFile[] } {
  const status = worktreeGit(worktree.worktreePath, worktree.gitDir, ["status", "--porcelain=v1", "-z", "-uall", "--no-renames"]);
  if (!status.ok) throw err("WORKSPACE_UNAVAILABLE", status.message);
  const committed = committedDelta(worktree.worktreePath, worktree.gitDir, baseCommit);
  const files: FingerprintFile[] = [];
  const seen = new Set<string>();
  const pushFile = (f: FingerprintFile): void => {
    if (seen.has(f.path)) return;
    if (files.length >= maxFiles) throw err("PAYLOAD_TOO_LARGE", `candidate exceeds ${maxFiles} files; refusing silently partial fingerprint`);
    seen.add(f.path);
    files.push(f);
  };
  // Inventory reconciliation: a path appears exactly once. Current physical
  // content (untracked or promised, including git-ignored replacements) wins
  // over staged/committed delete descriptors; genuine absence stays deletion.
  const promisedSet = new Set<string>();
  for (const promised of promisedOutputs) {
    const full = resolve(worktree.worktreePath, promised);
    const rel = relative(worktree.worktreePath, full);
    if (rel === ".." || rel.startsWith("../") || isAbsolute(rel)) {
      throw err("INVALID", `promised output ${promised} lies outside the worktree`);
    }
    promisedSet.add(promised);
  }
  const statusByPath = new Map<string, string[]>();
  for (const entry of parsePorcelainZ(status.out)) {
    const list = statusByPath.get(entry.path);
    if (list) list.push(entry.code);
    else statusByPath.set(entry.path, [entry.code]);
  }
  for (const [sp, codes] of statusByPath) {
    if (existsNoFollow(join(worktree.worktreePath, sp))) {
      const kind = codes.some((c) => c === "??") ? "untracked" : "modified";
      pushFile(describeEntry(worktree.worktreePath, sp, kind));
    } else {
      pushFile({ path: sp, kind: "deleted", mode: "gone", hash: "deleted" });
    }
  }
  // Committed delta base..HEAD: status-described paths already win. Promised
  // paths defer to the promised pass so ignored replacements keep kind promised.
  for (const [cp, st] of committed) {
    if (seen.has(cp) || promisedSet.has(cp)) continue;
    if (st === "D") {
      pushFile({ path: cp, kind: "committed-delete", mode: "gone", hash: "deleted" });
      continue;
    }
    const kind = st === "A" ? "committed-add" : "committed-edit";
    if (!existsNoFollow(join(worktree.worktreePath, cp))) {
      pushFile({ path: cp, kind: "committed-delete", mode: "gone", hash: "deleted" });
      continue;
    }
    pushFile(describeEntry(worktree.worktreePath, cp, kind));
  }
  for (const promised of promisedOutputs) {
    const full = resolve(worktree.worktreePath, promised);
    if (!existsNoFollow(full)) {
      if (seen.has(promised)) continue;
      pushFile({ path: promised, kind: "missing-promised", mode: "gone", hash: "missing" });
      continue;
    }
    const idx = files.findIndex((f) => f.path === promised);
    if (idx >= 0) {
      // Physical promised file wins over a recorded deletion marker.
      if (files[idx]!.mode === "gone") {
        const described = describeEntry(worktree.worktreePath, promised, "promised");
        files[idx] = described;
      }
      continue;
    }
    pushFile(describeEntry(worktree.worktreePath, promised, "promised"));
  }
  files.sort((a, b) => (a.path < b.path ? -1 : 1));
  return { baseCommit, textOnly: false as const, textHash: null, files };
}

const HASH_CHUNK_BYTES = 1024 * 1024;

/**
 * Metadata + content hash of one entry, read directly (no shell, no git
 * filters). Only regular files are read, through a non-blocking,
 * no-follow descriptor that is re-checked after opening: a FIFO, device,
 * or socket planted by the agent can never block the supervisor.
 */
function describeEntry(worktreePath: string, rel: string, kind: string): FingerprintFile {
  const full = join(worktreePath, rel);
  try {
    const st = lstatSync(full);
    if (st.isSymbolicLink()) return { path: rel, kind, mode: `symlink:${(st.mode & 0o7777).toString(8).padStart(4, "0")}`, hash: symlinkHash(full) };
    if (st.isDirectory()) return { path: rel, kind: "dir", mode: "dir", hash: "dir" };
    if (!st.isFile()) return { path: rel, kind, mode: `special:${(st.mode & 0o170000).toString(8)}:${(st.mode & 0o7777).toString(8).padStart(4, "0")}`, hash: `special:${(st.mode & 0o170000).toString(8)}:${(st.mode & 0o7777).toString(8).padStart(4, "0")}` };
    const fd = openSync(full, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    try {
      const opened = fstatSync(fd);
      if (!opened.isFile()) return { path: rel, kind, mode: `special:${(opened.mode & 0o170000).toString(8)}:${(opened.mode & 0o7777).toString(8).padStart(4, "0")}`, hash: `special:${(opened.mode & 0o170000).toString(8)}:${(opened.mode & 0o7777).toString(8).padStart(4, "0")}` };
      const hash = createHash("sha256");
      const chunk = Buffer.alloc(HASH_CHUNK_BYTES);
      for (let n = readSync(fd, chunk); n > 0; n = readSync(fd, chunk)) hash.update(chunk.subarray(0, n));
      return { path: rel, kind, mode: `file:${(opened.mode & 0o7777).toString(8).padStart(4, "0")}`, hash: hash.digest("hex") };
    } finally {
      closeSync(fd);
    }
  } catch {
    return { path: rel, kind, mode: "file", hash: "unreadable" };
  }
}

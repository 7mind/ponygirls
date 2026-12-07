import { randomUUID } from "node:crypto";
import { closeSync, constants, fstatSync, fsyncSync, linkSync, lstatSync, openSync, readdirSync, readSync, realpathSync, rmdirSync, unlinkSync, writeFileSync, type BigIntStats } from "node:fs";
import { basename, dirname, isAbsolute, join, resolve } from "node:path";
import { err } from "./errors.ts";
import { fsyncDir } from "./store.ts";
import { worktreeClaim, stagedWorktreeLeaf, stagingReason, STAGED_ID, type WorktreeAllocation, type WorkspaceManager, type WriterDestination } from "./workspace.ts";

interface FileIdentity { dev: string; ino: string; birth: string }
interface DirectoryIdentity extends FileIdentity { path: string }
export interface PendingWorkspace {
  tmp: DirectoryIdentity;
  worktree: { tree: DirectoryIdentity; admin: DirectoryIdentity; checkout: DirectoryIdentity; allocation: WorktreeAllocation; intent: IdentifiedIntent } | null;
}

function fileIdentity(st: BigIntStats): FileIdentity {
  return { dev: String(st.dev), ino: String(st.ino), birth: String(st.birthtimeNs) };
}

function sameFile(saved: FileIdentity, st: BigIntStats): boolean {
  const { dev, ino, birth } = fileIdentity(st);
  return saved.dev === dev && saved.ino === ino && saved.birth === birth;
}

function identity(path: string): DirectoryIdentity {
  const canonical = realpathSync(path), st = lstatSync(canonical, { bigint: true });
  if (!st.isDirectory()) throw err("WORKSPACE_UNAVAILABLE", `Pending workspace is not a directory: ${canonical}`);
  return { path: canonical, ...fileIdentity(st) };
}

function present(saved: DirectoryIdentity): boolean {
  const st = lstatSync(saved.path, { bigint: true, throwIfNoEntry: false });
  if (!st) return false;
  if (!st.isDirectory() || realpathSync(saved.path) !== saved.path || !sameFile(saved, st)) throw err("WORKSPACE_UNAVAILABLE", `Pending workspace identity changed: ${saved.path}`);
  return true;
}

interface Destination {
  tmp: DirectoryIdentity;
  checkout: DirectoryIdentity;
  common: DirectoryIdentity;
  pool: DirectoryIdentity;
  leaf: string;
  baseCommit: string;
}
export interface AllocationIntent extends Destination {
  claim: { token: string; file: FileIdentity | null };
}
interface IdentifiedIntent extends AllocationIntent { claim: { token: string; file: FileIdentity } }
interface ClaimProof extends Destination { version: 1; agentId: string; token: string }

const COMMIT = /^(?:[a-f0-9]{40}|[a-f0-9]{64})$/;
const PROOF_BYTES = 128 * 1024;

function proof(intent: AllocationIntent, agentId: string): ClaimProof {
  const { tmp, checkout, common, pool, leaf, baseCommit } = intent;
  return { version: 1, agentId, token: intent.claim.token, tmp, checkout, common, pool, leaf, baseCommit };
}

function markerPath(pool: string, leaf: string, preparing = false): string {
  return join(pool, `${preparing ? ".ponygirls-preparing-" : ".ponygirls-pending-"}${leaf}`);
}

function readRegular(path: string, maxLinks = 1): { text: string; stat: BigIntStats } | null {
  const seen = lstatSync(path, { bigint: true, throwIfNoEntry: false });
  if (!seen?.isFile() || seen.nlink < 1n || seen.nlink > BigInt(maxLinks) || seen.size > BigInt(PROOF_BYTES)) return null;
  const fd = openSync(path, constants.O_RDONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW);
  try {
    const st = fstatSync(fd, { bigint: true });
    if (!st.isFile() || !sameFile(fileIdentity(seen), st) || st.nlink !== seen.nlink || st.size !== seen.size) return null;
    const bytes = Buffer.alloc(Number(st.size) + 1);
    let n = 0;
    while (n < bytes.length) {
      const read = readSync(fd, bytes, n, bytes.length - n, n);
      if (!read) break;
      n += read;
    }
    const after = lstatSync(path, { bigint: true, throwIfNoEntry: false });
    if (BigInt(n) !== st.size || !after?.isFile() || !sameFile(fileIdentity(st), after) || after.nlink !== st.nlink || after.size !== st.size || after.ctimeNs !== st.ctimeNs) return null;
    return { text: bytes.toString("utf8", 0, n), stat: after };
  } finally { closeSync(fd); }
}

function validIdentity(value: unknown): value is FileIdentity {
  const v = value as Partial<FileIdentity> | null;
  return !!v && [v.dev, v.ino, v.birth].every(n => typeof n === "string" && /^-?\d+$/.test(n));
}

function validDirectory(value: unknown): value is DirectoryIdentity {
  const d = value as Partial<DirectoryIdentity> | null;
  return !!d && typeof d.path === "string" && isAbsolute(d.path) && !d.path.includes("\0") && resolve(d.path) === d.path && validIdentity(d);
}

function sameDirectory(a: DirectoryIdentity, b: DirectoryIdentity): boolean {
  return a.path === b.path && a.dev === b.dev && a.ino === b.ino && a.birth === b.birth;
}

export function parseAllocationIntent(raw: unknown, agentId: string): AllocationIntent {
  const i = raw as AllocationIntent | null;
  const leaf = typeof i?.leaf === "string" ? stagedWorktreeLeaf(i.leaf) : null;
  if (!i || !leaf || leaf.agentId !== agentId || !validDirectory(i.tmp) || basename(i.tmp.path) !== agentId || basename(dirname(i.tmp.path)) !== "tmp" ||
      !validDirectory(i.pool) || basename(i.pool.path) !== "worktrees" || !validDirectory(i.common) || !validDirectory(i.checkout) ||
      typeof i.baseCommit !== "string" || !COMMIT.test(i.baseCommit) || !i.baseCommit.startsWith(leaf.base) ||
      !i.claim || typeof i.claim.token !== "string" || !STAGED_ID.test(i.claim.token) || !(i.claim.file === null || validIdentity(i.claim.file))) throw err("RECOVERY_CORRUPT", "Invalid pending worktree claim intent");
  return i;
}

function identifiedIntent(raw: unknown, agentId: string): IdentifiedIntent {
  const i = parseAllocationIntent(raw, agentId);
  if (i.claim.file === null) throw err("RECOVERY_CORRUPT", "Staged worktree lacks a recorded claim file");
  return i as IdentifiedIntent;
}

export function parsePendingWorkspace(raw: unknown, agentId: string): PendingWorkspace {
  const staged = raw as PendingWorkspace | null;
  if (!staged || !validDirectory(staged.tmp) || basename(staged.tmp.path) !== agentId) throw err("RECOVERY_CORRUPT", "Invalid pending workspace temporary directory");
  const wt = staged.worktree;
  if (wt === null) return staged;
  const intent = identifiedIntent(wt?.intent, agentId);
  if (!validDirectory(wt.tree) || !validDirectory(wt.checkout) || !validDirectory(wt.admin) || !sameDirectory(staged.tmp, intent.tmp) || !sameDirectory(wt.checkout, intent.checkout) ||
      wt.tree.path !== join(intent.pool.path, intent.leaf) || dirname(wt.admin.path) !== join(intent.common.path, "worktrees") ||
      wt.allocation?.stagingId !== agentId || wt.allocation.baseCommit !== intent.baseCommit) throw err("RECOVERY_CORRUPT", "Staged workspace does not match its claim intent");
  return staged;
}

export function directoryHasPendingClaim(tree: string): boolean {
  const pool = dirname(tree), leaf = basename(tree), match = stagedWorktreeLeaf(leaf);
  if (!match || basename(pool) !== "worktrees") return false;
  let claim: Partial<ClaimProof>;
  try {
    const found = readRegular(markerPath(pool, leaf));
    if (!found) return false;
    claim = JSON.parse(found.text) as Partial<ClaimProof>;
  } catch (error) {
    if (error instanceof SyntaxError || ["ENOENT", "ELOOP"].includes((error as NodeJS.ErrnoException).code ?? "")) return false;
    throw error;
  }
  if (!claim || claim.version !== 1 || claim.agentId !== match.agentId || claim.leaf !== leaf || typeof claim.token !== "string" || !STAGED_ID.test(claim.token) ||
      typeof claim.baseCommit !== "string" || !COMMIT.test(claim.baseCommit) || !claim.baseCommit.startsWith(match.base) ||
      !validDirectory(claim.pool) || claim.pool.path !== pool || !validDirectory(claim.tmp) || basename(claim.tmp.path) !== claim.agentId || basename(dirname(claim.tmp.path)) !== "tmp" ||
      !validDirectory(claim.common) || !validDirectory(claim.checkout)) return false;
  if (!present(claim.pool) || !present(claim.tmp) || !present(claim.checkout) || !present(claim.common)) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree claim lost its directory identity: ${tree}`);
  return true;
}

export function allocationIntent(tmp: string, to: WriterDestination, agentId: string): AllocationIntent {
  const leaf = basename(to.worktreePath), match = stagedWorktreeLeaf(leaf);
  if (!match || match.agentId !== agentId || !COMMIT.test(to.baseCommit) || !to.baseCommit.startsWith(match.base)) throw err("WORKSPACE_UNAVAILABLE", `Invalid staged worktree destination: ${to.worktreePath}`);
  if (lstatSync(to.worktreePath, { throwIfNoEntry: false })) throw err("CONFLICT", `Pending destination already exists: ${to.worktreePath}`);
  const pool = identity(dirname(to.worktreePath));
  if (basename(pool.path) !== "worktrees") throw err("WORKSPACE_UNAVAILABLE", `Invalid staged worktree pool: ${pool.path}`);
  return { tmp: identity(tmp), checkout: identity(to.checkoutPath), common: identity(to.commonDir), pool, leaf, baseCommit: to.baseCommit, claim: { token: randomUUID(), file: null } };
}

export function installAllocationClaim(intent: AllocationIntent, agentId: string, save: (identified: AllocationIntent) => void): void {
  parseAllocationIntent(intent, agentId);
  const expected = JSON.stringify(proof(intent, agentId));
  if (Buffer.byteLength(expected) > PROOF_BYTES) throw err("WORKSPACE_UNAVAILABLE", "Pending worktree claim exceeds its size limit");
  const pending = markerPath(intent.pool.path, intent.leaf, true), live = markerPath(intent.pool.path, intent.leaf);
  const fd = openSync(pending, "wx", 0o600);
  let identified: AllocationIntent;
  try {
    const file = fileIdentity(fstatSync(fd, { bigint: true }));
    try { writeFileSync(fd, expected); fsyncSync(fd); }
    catch (error) {
      const st = lstatSync(pending, { bigint: true, throwIfNoEntry: false });
      if (st?.isFile() && st.nlink === 1n && sameFile(file, st)) unlinkSync(pending);
      throw error;
    }
    identified = { ...intent, claim: { token: intent.claim.token, file } };
  } finally { closeSync(fd); }
  save(identified);
  if (!checkedMarker(identified, agentId, true)) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree claim preparation disappeared: ${pending}`);
  linkSync(pending, live);
  dropMarker(identified, agentId, true, 2);
  if (!checkedMarker(identified, agentId)) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree claim disappeared: ${live}`);
}

function checkedMarker(intent: AllocationIntent, agentId: string, preparing = false, maxLinks = 1): string | null {
  const path = markerPath(intent.pool.path, intent.leaf, preparing);
  if (!lstatSync(path, { throwIfNoEntry: false })) return null;
  const found = readRegular(path, maxLinks);
  if (!found || !intent.claim.file || !sameFile(intent.claim.file, found.stat) || found.text !== JSON.stringify(proof(intent, agentId))) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree claim changed or could not be verified: ${path}`);
  return path;
}

function dropMarker(intent: AllocationIntent, agentId: string, preparing = false, maxLinks = 1): void {
  const path = checkedMarker(intent, agentId, preparing, maxLinks);
  if (path) { unlinkSync(path); fsyncDir(intent.pool.path); }
}

function presentDestination(intent: AllocationIntent): boolean {
  return basename(intent.leaf) === intent.leaf && present(intent.pool) && present(intent.common) && present(intent.checkout);
}

function assertTmpOwnership(tmp: DirectoryIdentity, rootDir: string, agentId: string): void {
  if (basename(agentId) !== agentId || tmp.path !== join(realpathSync(rootDir), "tmp", agentId)) throw err("RECOVERY_CORRUPT", "Pending workspace temporary directory is not owned by the spawn");
}

export function releaseAllocationIntent(manager: WorkspaceManager, intent: AllocationIntent, rootDir: string, agentId: string): void {
  parseAllocationIntent(intent, agentId);
  assertTmpOwnership(intent.tmp, rootDir, agentId);
  if (!presentDestination(intent)) throw err("WORKSPACE_UNAVAILABLE", "Pending writer destination changed");
  const tmpExists = present(intent.tmp);
  const tree = join(intent.pool.path, intent.leaf), admins = join(intent.common.path, "worktrees");
  const preparing = checkedMarker(intent, agentId, true, 2), claim = checkedMarker(intent, agentId, false, preparing ? 2 : 1);
  const dir = lstatSync(tree, { throwIfNoEntry: false });
  const staged: PendingWorkspace = { tmp: intent.tmp, worktree: null };
  if (dir) {
    const checkout = dir.isDirectory() && manager.describeCheckout(tree);
    if (!tmpExists || (!claim || preparing) || !checkout || checkout.workTree !== tree || checkout.head !== intent.baseCommit || dirname(realpathSync(checkout.gitDir)) !== admins || worktreeClaim(checkout.gitDir) !== stagingReason(agentId)) throw err("WORKSPACE_UNAVAILABLE", `Cannot verify unpublished worktree: ${tree}`);
    const allocation: WorktreeAllocation = { checkoutPath: intent.checkout.path, worktreePath: tree, gitDir: checkout.gitDir, baseCommit: intent.baseCommit, baseDirty: false, repoId: basename(intent.checkout.path), stagingId: agentId };
    staged.worktree = { checkout: intent.checkout, tree: identity(tree), admin: identity(checkout.gitDir), allocation, intent: identifiedIntent(intent, agentId) };
  } else {
    if (lstatSync(admins, { throwIfNoEntry: false }) && readdirSync(admins).some(name => name === intent.leaf || name.startsWith(intent.leaf) && /^\d+$/.test(name.slice(intent.leaf.length)))) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree is only partially present: ${tree}`);
    dropMarker(intent, agentId, true, 2);
    dropMarker(intent, agentId, false, 1);
  }
  releasePendingWorkspace(manager, staged, rootDir, agentId);
}

export function pendingWorkspace(tmpDir: string, allocation: WorktreeAllocation | null, intent: AllocationIntent | null): PendingWorkspace {
  if (allocation && !intent?.claim?.file) throw err("WORKSPACE_UNAVAILABLE", "Managed workspace allocation did not establish its pending claim");
  const tmp = identity(tmpDir);
  if (!allocation) return { tmp, worktree: null };
  const agentId = basename(tmpDir);
  return parsePendingWorkspace({ tmp, worktree: { allocation, tree: identity(allocation.worktreePath), admin: identity(allocation.gitDir), checkout: identity(allocation.checkoutPath), intent } }, agentId);
}

function checkBacklinks(wt: NonNullable<PendingWorkspace["worktree"]>): void {
  const dot = join(wt.tree.path, ".git");
  const forward = /^gitdir: (.+)\r?\n?$/.exec(readRegular(dot)?.text ?? "")?.[1]?.trim();
  const back = readRegular(join(wt.admin.path, "gitdir"))?.text.trim();
  const common = readRegular(join(wt.admin.path, "commondir"))?.text.trim();
  if (!forward || !back || realpathSync(resolve(wt.tree.path, forward)) !== wt.admin.path || realpathSync(resolve(wt.admin.path, back)) !== dot ||
      !common || realpathSync(resolve(wt.admin.path, common)) !== wt.intent.common.path) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree Git identity changed: ${wt.tree.path}`);
}

function requireClaim(wt: NonNullable<PendingWorkspace["worktree"]>, agentId: string): void {
  const intent = wt.intent;
  if (!presentDestination(intent) || !checkedMarker(intent, agentId)) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree claim changed: ${wt.tree.path}`);
}

export function publicationCheck(staged: PendingWorkspace, cwd: string, agentId: string): () => void {
  const directory = identity(cwd);
  return () => {
    parsePendingWorkspace(staged, agentId);
    const wt = staged.worktree;
    if (realpathSync(cwd) !== directory.path || !present(directory) || !present(staged.tmp) ||
        (wt && (!present(wt.tree) || !present(wt.admin) || !present(wt.checkout) || worktreeClaim(wt.admin.path) !== stagingReason(agentId)))) {
      throw err("WORKSPACE_UNAVAILABLE", "Pending workspace changed before publication");
    }
    if (wt) {
      requireClaim(wt, agentId);
      checkBacklinks(wt);
      if (readRegular(join(wt.admin.path, "HEAD"))?.text.trim() !== wt.allocation.baseCommit) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree base changed: ${wt.tree.path}`);
    }
  };
}

export function unlockPublishedWorkspace(staged: PendingWorkspace, agentId: string): void {
  const wt = parsePendingWorkspace(staged, agentId).worktree;
  if (!wt) return;
  const marker = checkedMarker(wt.intent, agentId);
  const lockPath = join(wt.admin.path, "locked");
  const locked = worktreeClaim(wt.admin.path) === stagingReason(agentId);
  if (marker && !locked && lstatSync(lockPath, { throwIfNoEntry: false })) throw err("WORKSPACE_UNAVAILABLE", `Published worktree lock changed: ${wt.tree.path}`);
  if (!marker && !locked) return;
  if (!present(wt.admin) || !present(wt.tree) || !present(wt.checkout)) throw err("WORKSPACE_UNAVAILABLE", "Published worktree identity changed");
  requireClaim(wt, agentId);
  checkBacklinks(wt);
  if (locked) { unlinkSync(lockPath); fsyncDir(wt.admin.path); }
  dropMarker(wt.intent, agentId, false, 1);
}

export function releasePendingWorkspace(manager: WorkspaceManager, staged: PendingWorkspace, rootDir: string, agentId: string): void {
  parsePendingWorkspace(staged, agentId);
  assertTmpOwnership(staged.tmp, rootDir, agentId);
  const tmpExists = present(staged.tmp), wt = staged.worktree;
  if (wt) {
    const treeExists = present(wt.tree), adminExists = present(wt.admin);
    if (treeExists || adminExists) {
      if (!tmpExists || !treeExists || !adminExists || !present(wt.checkout)) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree is only partially present: ${wt.tree.path}`);
      requireClaim(wt, agentId);
      const git = manager.describeCheckout(wt.tree.path);
      checkBacklinks(wt);
      if (!git || realpathSync(git.gitDir) !== wt.admin.path || realpathSync(git.workTree) !== wt.tree.path || git.head !== wt.allocation.baseCommit) throw err("WORKSPACE_UNAVAILABLE", `Pending worktree Git identity changed: ${wt.tree.path}`);
      manager.releaseAllocation({ ...wt.allocation, checkoutPath: wt.checkout.path, worktreePath: wt.tree.path, gitDir: wt.admin.path }, { prune: true, exact: true });
    }
    if (!presentDestination(wt.intent)) throw err("WORKSPACE_UNAVAILABLE", "Pending writer destination changed");
    dropMarker(wt.intent, agentId, false, 1);
  }
  if (tmpExists) rmdirSync(staged.tmp.path);
}

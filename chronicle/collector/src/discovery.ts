import { constants, closeSync, fstatSync, lstatSync, openSync, opendirSync, readSync, realpathSync, type BigIntStats, type Dirent } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { CollectorError, hash, type Diagnostic, type DiscoveryRoot } from './domain.ts';
import type { Config } from './config.ts';
import { validYoloProfileName, type CollectionOrigin } from './admission.ts';
import { AGY_FALLBACK, AGY_FULL, agyConversationName } from './agy.ts';

export interface DiscoveredRoot extends DiscoveryRoot { origin: CollectionOrigin }
export interface SourceFile { root: DiscoveredRoot; path: string; relativePath: string }
export interface Scan { files: SourceFile[]; diagnostics: Diagnostic[]; visited: number }
/** Identity and change evidence of a source file, as decimal strings. */
export interface SourceStat { dev: string; ino: string; size: string; mtimeNs: string; ctimeNs: string }
export interface Snapshot { bytes: Buffer; stat: SourceStat }
/** A file was not read because its size exceeds `limit`. */
export class SizeLimitError extends CollectorError {
  constructor(code: string, readonly size: number, readonly limit: number) { super(code); }
}
// Not an error of the file: it does not fit what is left of this scan's byte budget.
export const SCAN_BUDGET_DEFERRED = 'scan-budget-deferred';
export const pathWithin = (path: string, prefix: string): boolean => path === prefix || path.startsWith(prefix.endsWith(sep) ? prefix : prefix + sep);
export const excludedPath = (path: string, prefixes: string[]): boolean => prefixes.some(prefix => pathWithin(resolve(path), resolve(prefix)));
const code = (error: unknown): string | undefined => typeof error === 'object' && error !== null && 'code' in error ? String(error.code) : undefined;

export function rejectSymlinks(path: string): void {
  let current = resolve(path);
  for (;;) {
    if (lstatSync(current).isSymbolicLink()) throw new CollectorError('symlink-rejected');
    const parent = dirname(current);
    if (parent === current) break;
    current = parent;
  }
}

export function discoverRoots(config: Config, platform: string): DiscoveredRoot[] {
  if (!config.enabled) return [];
  const roots: DiscoveredRoot[] = config.roots.map(root => ({ ...root, origin: { kind: 'explicit' } }));
  const add = (id: string, profile: string | null, claude: string, codex: string, pi: string, agyHome: string, origin: CollectionOrigin): void => {
    roots.push({ id, profile, origin, format: 'claude', path: join(claude, 'projects'), layout: 'transcripts' },
      { id, profile, origin, format: 'codex', path: join(codex, 'sessions'), layout: 'transcripts' },
      { id, profile, origin, format: 'codex', path: join(codex, 'archived_sessions'), layout: 'transcripts' },
      { id, profile, origin, format: 'pi', path: join(pi, 'sessions'), layout: 'transcripts' },
      { id, profile, origin, format: 'pi', path: join(pi, 'subagents'), layout: 'pi-subagents' });
    if (config.discoverAgy) roots.push({ id, profile, origin, format: 'agy', path: join(agyHome, '.gemini/antigravity-cli/brain'), layout: 'transcripts' });
  };
  if (config.discoverNative) add('native', null, join(config.homeDir, '.claude'), join(config.homeDir, '.codex'), join(config.homeDir, '.pi/agent'), config.homeDir, { kind: 'native' });
  if (config.discoverYolo) {
    try {
      rejectSymlinks(config.yoloDir);
      const profiles: Dirent[] = [];
      const directory = opendirSync(config.yoloDir);
      try {
        for (;;) {
          const profile = directory.readSync(); if (profile === null) break;
          if (profiles.length >= config.maxFiles) throw new CollectorError('profile-scan-limit');
          profiles.push(profile);
        }
      } finally { directory.closeSync(); }
      for (const profile of profiles.sort((a, b) => a.name.localeCompare(b.name))) {
        if ((!profile.isDirectory() && !profile.isSymbolicLink()) || config.exclusions.profiles.includes(profile.name)) continue;
        const root = join(config.yoloDir, profile.name);
        const origin: CollectionOrigin = profile.isDirectory() && validYoloProfileName(profile.name) ? { kind: 'named-yolo', name: profile.name } : { kind: 'unknown' };
        if (platform === 'darwin') add(`yolo:${profile.name}`, profile.name, join(root, 'claude'), join(root, 'codex'), join(root, 'pi'), join(root, 'agy/home'), origin);
        else add(`yolo:${profile.name}`, profile.name, join(root, 'claude/home'), join(root, 'codex/home'), join(root, 'pi/home/agent'), join(root, 'agy/home'), origin);
      }
    } catch (error) { if (code(error) !== 'ENOENT') throw error instanceof CollectorError ? error : new CollectorError('profile-discovery-failed'); }
  }
  return roots.filter(root => !config.exclusions.roots.includes(root.id) && (root.profile === null || !config.exclusions.profiles.includes(root.profile)));
}

function transcriptPath(root: DiscoveryRoot, path: string): boolean {
  const parts = path.split(sep);
  if (!path.endsWith('.jsonl')) return false;
  if (root.layout === 'pi-subagents') return parts.length === 4 && parts[1] === 'sessions';
  if (root.format === 'claude') {
    if (parts.some(p => ['memory', 'file-history', 'fileHistory', 'config'].includes(p))) return false;
    if (parts.length <= 2) return true;
    return parts[2] === 'subagents' && (parts.at(-1) as string).startsWith('agent-');
  }
  if (root.format === 'pi') return parts.length <= 2;
  return !parts.some(p => ['memory', 'config', 'file-history'].includes(p));
}

export function scanRoots(roots: DiscoveredRoot[], config: Config): Scan {
  const result: Scan = { files: [], diagnostics: [], visited: 0 };
  let stopped = false;
  const diagnostic = (root: DiscoveryRoot, path: string, value: string): void => { result.diagnostics.push({ rootId: root.id, pathId: hash(path), code: value }); };
  for (const root of roots) {
    if (stopped) break;
    if (!isAbsolute(root.path)) throw new CollectorError('invalid-root');
    if (excludedPath(root.path, config.exclusions.paths)) continue;
    try { rejectSymlinks(root.path); }
    catch (error) { diagnostic(root, root.path, code(error) === 'ENOENT' ? 'root-missing' : error instanceof CollectorError ? error.code : 'root-unreadable'); continue; }
    const visit = (path: string): boolean => {
      if (++result.visited <= config.maxFiles) return true;
      diagnostic(root, path, 'scan-entry-limit'); stopped = true; return false;
    };
    const addAgyLog = (entry: Dirent, path: string): void => {
      if (excludedPath(path, config.exclusions.paths)) return;
      if (entry.isSymbolicLink()) diagnostic(root, path, 'symlink-rejected');
      else if (!entry.isFile()) diagnostic(root, path, 'not-regular-file');
      else result.files.push({ root, path, relativePath: relative(root.path, path) });
    };
    const walk = (directory: string, depth: number): void => {
      let agyFallback: { entry: Dirent; path: string } | null = null;
      let handle;
      try { handle = opendirSync(directory); }
      catch { diagnostic(root, directory, 'directory-unreadable'); return; }
      try {
      for (;;) {
        if (stopped) return;
        const entry = handle.readSync(); if (entry === null) break;
        const path = join(directory, entry.name);
        if (root.format === 'agy') {
          // Match directory entry spelling, not lookups through case-insensitive aliases.
          if (!visit(path)) return;
          if (depth === 3) {
            // A present canonical full log always wins, even if we cannot read it.
            if (entry.name === AGY_FULL) { addAgyLog(entry, path); return; }
            if (entry.name === AGY_FALLBACK) agyFallback = { entry, path };
          } else {
            const canonical = depth === 0 ? agyConversationName(entry.name) : entry.name === (depth === 1 ? '.system_generated' : 'logs');
            if (!canonical || excludedPath(path, config.exclusions.paths)) continue;
            if (entry.isSymbolicLink()) diagnostic(root, path, 'symlink-rejected');
            else if (entry.isDirectory()) {
              if (depth >= config.maxDepth) diagnostic(root, path, 'scan-depth-limit');
              else walk(path, depth + 1);
            }
          }
          continue;
        }
        if (excludedPath(path, config.exclusions.paths)) continue;
        // Native Pi subagents contain harness worktrees and attachments as well as
        // transcripts. Only enter <root>/sessions/<agent>/<transcript>.jsonl;
        // irrelevant entries must not consume the transcript scan budget or emit
        // diagnostics (including symlinks we will never follow).
        if (root.layout === 'pi-subagents') {
          const directoryCandidate = entry.isDirectory() || entry.isSymbolicLink();
          if (depth === 0 && !directoryCandidate) continue;
          if (depth === 1 && entry.name !== 'sessions') continue;
          if (depth === 2 && !directoryCandidate) continue;
          if (depth === 3 && (!entry.name.endsWith('.jsonl') || entry.isDirectory())) continue;
          if (depth > 3) continue;
        }
        if (!visit(path)) return;
        if (entry.isSymbolicLink()) { diagnostic(root, path, 'symlink-rejected'); continue; }
        if (entry.isDirectory()) {
          if (root.layout !== 'pi-subagents' && ['memory', 'file-history', 'fileHistory', 'config', '.git'].includes(entry.name)) continue;
          if (depth >= config.maxDepth) { diagnostic(root, path, 'scan-depth-limit'); continue; }
          walk(path, depth + 1);
        } else if (entry.isFile()) {
          const relativePath = relative(root.path, path);
          if (transcriptPath(root, relativePath)) result.files.push({ root, path, relativePath });
        } else if (entry.name.endsWith('.jsonl')) diagnostic(root, path, 'not-regular-file');
      }
      // Only a complete listing proves that the preferred log is absent.
      if (agyFallback !== null) addAgyLog(agyFallback.entry, agyFallback.path);
      } catch { diagnostic(root, directory, 'directory-read-failed'); }
      finally { handle.closeSync(); }
    };
    walk(root.path, 0);
  }
  return result;
}

/** The file-status calls behind every stat of a source file. Tests replace them to decide what the kernel reports, e.g.
 * its coarse ctime tick. */
export const fileStatus = {
  lstat: (path: string): BigIntStats => lstatSync(path, { bigint: true }),
  fstat: (descriptor: number): BigIntStats => fstatSync(descriptor, { bigint: true }),
};
const sourceStat = (stat: BigIntStats): SourceStat => ({ dev: String(stat.dev), ino: String(stat.ino), size: String(stat.size), mtimeNs: String(stat.mtimeNs), ctimeNs: String(stat.ctimeNs) });
export const sameStat = (a: SourceStat, b: SourceStat): boolean => a.dev === b.dev && a.ino === b.ino && a.size === b.size && a.mtimeNs === b.mtimeNs && a.ctimeNs === b.ctimeNs;
/** File times advance in coarse ticks: the kernel's timer tick (at most 10 ms), whole seconds on some filesystems, 2 s for
 * FAT, and the kernel stamps them from a clock that may lag the wall clock by a tick. A rewrite within the tick of the last
 * change keeps size, mtime and ctime. 3 s covers the coarsest tick and the lag with a margin. */
export const RACY_STAT_WINDOW_MS = 3_000;
/** The clocks a read of a file is judged by. `wall` (ms since the epoch) is compared with the file's ctime, and only with it.
 * `monotonic` (ms since this process started; never set back) measures the racy window; `process` names the process whose
 * monotonic readings these are. */
export interface FileClock { wall(): number; monotonic(): number; readonly process: string }
/** When a read happened: both clocks, read before its stat. */
export interface ReadTime { wall: number; monotonic: number; process: string }
export const readTime = (clock: FileClock): ReadTime => ({ wall: clock.wall(), monotonic: clock.monotonic(), process: clock.process });
/** A racy read: the process and its monotonic time. */
export interface RacyStamp { process: string; at: number }
/** `racy`: the read whose stat could still equal a later rewrite's; absent when it cannot. */
export interface RacyMark { racy?: RacyStamp }
/** Git's racy-clean rule on ctime (every change sets it from the kernel clock; mtime can be set freely): a stat taken at or
 * after wall-clock `wallMs` is racy when its ctime is not older than the window before that, or is in the future. */
export const racyStat = (stat: SourceStat, wallMs: number): boolean => BigInt(stat.ctimeNs) >= BigInt(wallMs - RACY_STAT_WINDOW_MS) * 1_000_000n;
/** Monotonic time from a racy read to `at`. A read of an earlier process counts from this process's start: after a restart a
 * whole window of this process's time must pass. */
const racyElapsed = (stamp: RacyStamp, at: ReadTime): number => at.monotonic - (stamp.process === at.process ? stamp.at : 0);
/** A racy record stands until a window of monotonic time has passed since its read; then the file is read once. */
export const racyDue = (row: RacyMark, at: ReadTime): boolean => row.racy !== undefined && racyElapsed(row.racy, at) >= RACY_STAT_WINDOW_MS;
/** The mark of what a read at `at` that found `stat` records, given the file's earlier records. A record of this stat without
 * a mark vouches for it (its read was not racy, or confirmed it). A rewrite keeping a stat happens within one tick of the change
 * that set it, before the earlier racy read: a read a window of monotonic time later confirms the content, whatever the ctime
 * says. A younger racy record keeps its mark, so no read or refusal renews it: one confirming read per racy stat. A stat
 * without a record gets `racyStat`. */
export function racyMark(stat: SourceStat, at: ReadTime, earlier: readonly ({ stat: SourceStat } & RacyMark | undefined)[]): RacyMark {
  const stamps: RacyStamp[] = [];
  for (const row of earlier) {
    if (row === undefined || !sameStat(row.stat, stat)) continue;
    if (row.racy === undefined || racyElapsed(row.racy, at) >= RACY_STAT_WINDOW_MS) return {};
    stamps.push(row.racy);
  }
  const oldest = stamps.sort((a, b) => racyElapsed(b, at) - racyElapsed(a, at))[0];
  if (oldest !== undefined) return { racy: oldest };
  return racyStat(stat, at.wall) ? { racy: { process: at.process, at: at.monotonic } } : {};
}
/** The current stat of a regular source file without reading it; null when that cannot be established. */
export function statSource(file: SourceFile): SourceStat | null {
  try {
    rejectSymlinks(file.path);
    const stat = fileStatus.lstat(file.path);
    return stat.isFile() ? sourceStat(stat) : null;
  } catch { return null; }
}

/** An open source file, checked as `readSnapshot` checks it; `size` is its size at open. */
export interface OpenSource { descriptor: number; before: BigIntStats; size: bigint; stat: SourceStat }
/** Opens a regular file inside its root without following symlinks. Close it with `closeSource`. */
export function openSource(file: SourceFile): OpenSource {
  rejectSymlinks(file.path);
  const canonicalRoot = realpathSync(file.root.path);
  if (!pathWithin(realpathSync(file.path), canonicalRoot)) throw new CollectorError('symlink-escape');
  const descriptor = openSync(file.path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const before = fileStatus.fstat(descriptor);
    if (!before.isFile()) throw new CollectorError('not-regular-file');
    return { descriptor, before, size: before.size, stat: sourceStat(before) };
  } catch (error) { closeSync(descriptor); throw error; }
}
/** The file kept its identity, size and times while `read` bytes of it were read; otherwise `source-changed-during-read`. */
export function verifyUnchanged(file: SourceFile, source: OpenSource, read: bigint): void {
  const after = fileStatus.fstat(source.descriptor);
  const pathStat = fileStatus.lstat(file.path);
  rejectSymlinks(file.path);
  const before = source.before;
  if (before.ino !== after.ino || before.dev !== after.dev || before.size !== after.size || before.mtimeNs !== after.mtimeNs || before.ctimeNs !== after.ctimeNs || after.ino !== pathStat.ino || after.dev !== pathStat.dev || read !== after.size) throw new CollectorError('source-changed-during-read');
}
export const closeSource = (source: OpenSource): void => { closeSync(source.descriptor); };
/** Refuses a file over `maxFileBytes`, or over what is left of the scan's byte budget. */
export function checkSize(size: bigint, maxFileBytes: number, scanBudget: number): void {
  if (size > BigInt(maxFileBytes)) throw new SizeLimitError('snapshot-too-large', Number(size), maxFileBytes);
  if (size > BigInt(scanBudget)) throw new SizeLimitError(SCAN_BUDGET_DEFERRED, Number(size), scanBudget);
}

export function readSnapshot(file: SourceFile, maxFileBytes: number, scanBudget: number): Snapshot {
  let source: OpenSource | null = null;
  try {
    source = openSource(file);
    checkSize(source.size, maxFileBytes, scanBudget);
    const buffer = Buffer.alloc(Number(source.size) + 1);
    let size = 0;
    for (;;) {
      const count = readSync(source.descriptor, buffer, size, buffer.length - size, null);
      size += count;
      if (count === 0 || size === buffer.length) break;
    }
    verifyUnchanged(file, source, BigInt(size));
    const bytes = buffer.subarray(0, size);
    return { bytes, stat: source.stat };
  } catch (error) { throw error instanceof CollectorError ? error : new CollectorError('snapshot-read-failed'); }
  finally { if (source !== null) closeSource(source); }
}

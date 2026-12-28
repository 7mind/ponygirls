/** Dedicated process: neither Git nor a glob match can block the supervisor. */
import { spawnSync } from "node:child_process";
import { isUtf8 } from "node:buffer";
import { closeSync, constants, fstatSync, lstatSync, openSync, readFileSync, readSync, realpathSync } from "node:fs";
import { basename, isAbsolute, join, resolve } from "node:path";
import { GIT_HARDENING, parsePorcelainZ } from "./workspace.ts";
import { pathMatcher } from "./scope.ts";
import type { ObservationInput, WorkspaceFacts } from "./observations.ts";

const MAX_GIT_BYTES = 1024 * 1024;
const MAX_POINTER_BYTES = 8192;
const MAX_OUTSIDE = 20;
const MAX_PATH_CHARS = 256;

function displayPath(path: string): string {
  const escaped = JSON.stringify(path).slice(1, -1).replace(/[\x7f-\x9f\p{Cf}\p{Zl}\p{Zp}]/gu,
    ch => `\\u{${ch.codePointAt(0)!.toString(16)}}`);
  return escaped.length <= MAX_PATH_CHARS ? escaped : escaped.slice(0, MAX_PATH_CHARS - 1) + "…";
}

function verifyTree(workTree: string, gitDir: string): void {
  if (!isAbsolute(workTree) || !isAbsolute(gitDir) || lstatSync(workTree).isSymbolicLink() || lstatSync(gitDir).isSymbolicLink()) {
    throw new Error("invalid workspace");
  }
  const pointer = join(workTree, ".git");
  const dir = realpathSync(gitDir);
  if (lstatSync(pointer).isDirectory() && realpathSync(pointer) === dir) return;
  const fd = openSync(pointer, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = fstatSync(fd);
    if (!st.isFile() || st.size > MAX_POINTER_BYTES) throw new Error("invalid gitfile");
    const bytes = Buffer.alloc(MAX_POINTER_BYTES + 1);
    const n = readSync(fd, bytes);
    if (n !== st.size || !isUtf8(bytes.subarray(0, n))) throw new Error("changed gitfile");
    const target = /^gitdir: (.+)$/.exec(bytes.toString("utf8", 0, n).trimEnd());
    if (!target || realpathSync(resolve(workTree, target[1]!)) !== dir) throw new Error("changed gitfile");
  } finally { closeSync(fd); }
}

function observe({ git: { workTree, gitDir, baseCommit: base }, shared, scope }: ObservationInput): WorkspaceFacts {
  verifyTree(workTree, gitDir);
  const git = (...args: string[]): string => {
    const r = spawnSync("git", [...GIT_HARDENING, "--git-dir", gitDir, "--work-tree", workTree, ...args], {
      cwd: workTree, maxBuffer: MAX_GIT_BYTES, stdio: ["ignore", "pipe", "pipe"],
    });
    if (r.error || r.status !== 0 || !isUtf8(r.stdout)) throw new Error("Git read failed");
    return r.stdout.toString("utf8");
  };
  const head = git("rev-parse", "--verify", "HEAD^{commit}").trim();
  if (!/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(head)) throw new Error("invalid HEAD");
  const status = parsePorcelainZ(git("status", "--porcelain=v1", "-z", "-uall", "--no-renames"));
  const committed = git("diff", "--no-ext-diff", "--no-textconv", "--name-only", "--no-renames", "-z", base, head, "--");
  const paths = new Set(status.map(entry => entry.path));
  for (const path of committed.split("\0")) if (path) paths.add(path);
  const facts = { base, head, shared, dirty: status.length, changed: paths.size };
  if (scope === undefined) return facts;
  const matches = scope.map(pattern => pathMatcher(pattern, basename));
  const outside = [...paths].filter(path => !matches.some(test => test(path))).sort();
  return { ...facts, outsideScope: outside.slice(0, MAX_OUTSIDE).map(displayPath), outsideOmitted: Math.max(0, outside.length - MAX_OUTSIDE) };
}

try {
  process.stdout.write(JSON.stringify(observe(JSON.parse(readFileSync(0, "utf8")))));
} catch { process.exitCode = 1; }

/** Dedicated process: neither Git nor a glob match can block the supervisor. */
import { spawnSync } from "node:child_process";
import { isUtf8 } from "node:buffer";
import { readFileSync } from "node:fs";
import { basename } from "node:path";
import { GIT_HARDENING, parsePorcelainZ, verifyTree } from "./workspace.ts";
import { pathMatcher } from "./scope.ts";
import type { ObservationInput, WorkspaceFacts } from "./observations.ts";

const MAX_GIT_BYTES = 1024 * 1024;
const MAX_OUTSIDE = 20;
const MAX_PATH_CHARS = 256;

function displayPath(path: string): string {
  const escaped = JSON.stringify(path).slice(1, -1).replace(/[\x7f-\x9f\p{Cf}\p{Zl}\p{Zp}]/gu,
    ch => `\\u{${ch.codePointAt(0)!.toString(16)}}`);
  return escaped.length <= MAX_PATH_CHARS ? escaped : escaped.slice(0, MAX_PATH_CHARS - 1) + "…";
}

function observe(input: ObservationInput): WorkspaceFacts {
  verifyTree(input);
  const { git: { workTree, gitDir, baseCommit: base }, shared, scope } = input;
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

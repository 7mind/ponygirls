/** Dedicated process: neither Git nor a glob match can block the supervisor. */
import { spawnSync } from "node:child_process";
import { isUtf8 } from "node:buffer";
import { readFileSync } from "node:fs";
import { basename } from "node:path";
import { GIT_HARDENING, parsePorcelainZ, verifyTree } from "./workspace.ts";
import { pathMatcher, validScopeRef } from "./scope.ts";
import type { ObservationInput, WorkspaceFacts } from "./observations.ts";

const MAX_GIT_BYTES = 1024 * 1024;
const MAX_OUTSIDE = 20;
const MAX_PATH_CHARS = 256;

function displayPath(path: string): string {
  const escaped = JSON.stringify(path).slice(1, -1).replace(/[\x7f-\x9f\p{Cf}\p{Zl}\p{Zp}]/gu,
    ch => `\\u{${ch.codePointAt(0)!.toString(16)}}`);
  return escaped.length <= MAX_PATH_CHARS ? escaped : escaped.slice(0, MAX_PATH_CHARS - 1) + "…";
}

const COMMIT_ID = /^(?:[a-f0-9]{40}|[a-f0-9]{64})$/;

/** Only these diagnostics may cross the process boundary, never Git stderr or workspace paths. */
class ScopeError extends Error {}

function scopeCommit(git: (...args: string[]) => string, head: string, ref: string): string {
  // Only an existing, full-width commit ID takes precedence over a hexadecimal ref name.
  const raw = ref.toLowerCase();
  if (raw.length === head.length && COMMIT_ID.test(raw) && git("rev-parse", `--disambiguate=${raw}`).trim() === raw &&
      git("cat-file", "-t", raw).trim() === "commit") return raw;

  const names = ref.startsWith("refs/") ? [ref] : [`refs/heads/${ref}`, `refs/tags/${ref}`];
  const matches = git("for-each-ref", "--format=%(refname)%00%(objectname)", "--", ...names)
    .split("\n").map(line => line.split("\0")).filter(([name]) => names.includes(name!));
  if (!matches.length) throw new ScopeError("scope ref not found");
  if (matches.length > 1) throw new ScopeError("ambiguous scope ref: both branch and tag exist");
  const oid = matches[0]![1]!;
  if (!COMMIT_ID.test(oid) || oid.length !== head.length) throw new ScopeError("invalid scope commit id");
  let commit: string;
  try { commit = git("rev-parse", "--verify", "--end-of-options", `${oid}^{commit}`).trim(); }
  catch { throw new ScopeError("scope ref does not resolve to a commit"); }
  if (!COMMIT_ID.test(commit)) throw new ScopeError("invalid scope commit");
  return commit;
}

function comparisonBase(git: (...args: string[]) => string, head: string, ref: string): { base: string; multipleBases?: true } {
  const commit = scopeCommit(git, head, ref);
  try {
    const bases = git("merge-base", "--all", head, commit).trim().split("\n");
    const base = bases.length === 1 ? bases[0]! : git("merge-base", head, commit).trim();
    if (COMMIT_ID.test(base) && bases.includes(base)) return bases.length === 1 ? { base } : { base, multipleBases: true };
  } catch { /* No common ancestor or Git read failure. */ }
  throw new ScopeError("could not determine merge base with scope ref");
}

function observe(input: ObservationInput): WorkspaceFacts {
  try { verifyTree(input); }
  catch (error) {
    if (input.comparison) throw new ScopeError("could not verify workspace identity");
    throw error;
  }
  const { git: { workTree, gitDir, baseCommit }, shared, scope, comparison } = input;
  if (comparison && "ref" in comparison && !validScopeRef(comparison.ref!)) throw new ScopeError("invalid scope ref");
  const git = (...args: string[]): string => {
    const r = spawnSync("git", [...GIT_HARDENING, "--git-dir", gitDir, "--work-tree", workTree, ...args], {
      cwd: workTree, maxBuffer: MAX_GIT_BYTES, stdio: ["ignore", "pipe", "pipe"],
    });
    if (r.error || r.status !== 0 || !isUtf8(r.stdout)) {
      if (comparison) {
        const reason = (r.error as NodeJS.ErrnoException | undefined)?.code === "ENOBUFS" ? "output too large"
          : r.status === 0 && !r.error ? "non-UTF-8 output" : "read failed";
        throw new ScopeError(`git ${args[0]}: ${reason}`);
      }
      throw new Error("Git read failed");
    }
    return r.stdout.toString("utf8");
  };
  const head = git("rev-parse", "--verify", "HEAD^{commit}").trim();
  if (!COMMIT_ID.test(head)) throw new Error("invalid HEAD");
  let base = baseCommit, multipleBases: true | undefined;
  if (comparison && "head" in comparison) {
    if (head !== comparison.head) throw new ScopeError("candidate HEAD changed");
    if (!COMMIT_ID.test(comparison.base)) throw new ScopeError("invalid recorded base");
    base = comparison.base;
  } else if (comparison?.ref !== undefined) {
    ({ base, multipleBases } = comparisonBase(git, head, comparison.ref));
  }
  const status = parsePorcelainZ(git("status", "--porcelain=v1", "-z", "-uall", "--no-renames"));
  const committed = git("diff", "--no-ext-diff", "--no-textconv", "--name-only", "--no-renames", "-z", base, head, "--");
  const paths = new Set(status.map(entry => entry.path));
  for (const path of committed.split("\0")) if (path) paths.add(path);
  const facts = { base, head, shared, dirty: status.length, changed: paths.size };
  if (scope === undefined) return facts;
  const matches = scope.map(pattern => pathMatcher(pattern, basename));
  const outside = [...paths].filter(path => !matches.some(test => test(path))).sort();
  return { ...facts, ...(multipleBases ? { multipleBases } : {}), outsideScope: outside.slice(0, MAX_OUTSIDE).map(displayPath), outsideOmitted: Math.max(0, outside.length - MAX_OUTSIDE) };
}

try {
  process.stdout.write(JSON.stringify(observe(JSON.parse(readFileSync(0, "utf8")))));
} catch (error) {
  if (error instanceof ScopeError) process.stdout.write(JSON.stringify({ error: error.message }));
  else process.exitCode = 1;
}

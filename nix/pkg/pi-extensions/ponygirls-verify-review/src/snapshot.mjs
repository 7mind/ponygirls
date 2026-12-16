// Executed via Pi's Bash tool, not in the extension process. Only explicitly named files may leave this checkout.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { closeSync, constants, fstatSync, lstatSync, openSync, readFileSync, realpathSync } from "node:fs";
import { join } from "node:path";

const MAX_BYTES = 192 * 1024;
const env = Object.fromEntries(Object.entries(process.env).filter(([k]) => !k.startsWith("GIT_")));
const git = (...args) => execFileSync("git", ["--no-optional-locks", "--no-replace-objects", "--literal-pathspecs",
  "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", ...args], { env, stdio: ["ignore", "pipe", "pipe"], timeout: 15000, maxBuffer: MAX_BYTES });
const decode = data => new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(data);
const paths = data => decode(data).split("\0").filter(Boolean);
const commit = name => decode(git("rev-parse", "--verify", "--end-of-options", name + "^{commit}")).trim();
function refuse(message) { process.stdout.write(JSON.stringify({ refused: message })); process.exitCode = 1; }

function capture() {
  const root = realpathSync(".");
  if (decode(git("rev-parse", "--show-toplevel")) !== root + "\n") return refuse("Specify the top level of a Git worktree with a commit");
  const head = commit("HEAD");
  const base = commit(process.argv[2]);
  const files = process.argv.slice(3);
  const diffArgs = ["diff", "--no-ext-diff", "--no-textconv", "--no-renames", "--no-color", "--ignore-submodules=none"];
  const tracked = paths(git(...diffArgs, "--name-only", "-z", base, "--"));
  const untracked = paths(git("ls-files", "--others", "--exclude-standard", "-z"));
  const changed = new Set([...tracked, ...untracked]);
  if (!changed.size) return refuse("No changes against the base commit");
  if ([...changed].some(p => !files.includes(p))) return refuse("Worktree has changes outside the plan. Isolate the task or supply all changed paths; never include private files");
  if (git("ls-files", "-u", "-z").length) return refuse("Unresolved Git conflicts");
  const known = new Set([...paths(git("ls-files", "-z", "--", ...files)), ...changed]);
  const diff = decode(git(...diffArgs, "--full-index", base, "--", ...files));
  if (/^Binary files .* differ$/m.test(diff)) return refuse("Binary diff requires manual review");
  const contents = [];
  let bytes = Buffer.byteLength(diff);
  for (const path of files) {
    if (!known.has(path) || /(^|\/)(?:\.env(?:\..*)?|auth\.json|credentials(?:\.json)?|[^/]*\.(?:pem|p12|key)|id_rsa|id_ed25519)$/i.test(path)) return refuse("Unknown, ignored or private path; use manual verification");
    const full = join(root, path);
    const stat = lstatSync(full, { throwIfNoEntry: false });
    if (!stat && tracked.includes(path)) { contents.push({ path, removed: true }); continue; }
    if (!stat?.isFile() || realpathSync(full) !== full || stat.nlink !== 1) return refuse("Only unlinked regular files in this worktree can be reviewed");
    bytes += stat.size;
    if (bytes > MAX_BYTES) return refuse("Candidate exceeds 192 KiB; split it or review manually");
    const fd = openSync(full, constants.O_RDONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW);
    try {
      const opened = fstatSync(fd);
      if (!opened.isFile() || opened.ino !== stat.ino || opened.dev !== stat.dev || opened.size !== stat.size) return refuse("Files changed during capture");
      const data = readFileSync(fd);
      if (data.includes(0) || data.length !== stat.size) return refuse("Binary or changing file");
      contents.push({ path, mode: stat.mode, added: untracked.includes(path), text: decode(data) });
    } finally { closeSync(fd); }
  }
  const changes = JSON.stringify({ diff, files: contents });
  if (Buffer.byteLength(changes) > MAX_BYTES) return refuse("Encoded candidate exceeds 192 KiB; split it or review manually");
  const revision = createHash("sha256").update(JSON.stringify({ root, base, head, changes })).digest("hex");
  process.stdout.write(JSON.stringify({ base, head, revision, changes }));
}
try { capture(); } catch { refuse("Could not capture a complete UTF-8 Git candidate. Check the root, base, file types and size"); }

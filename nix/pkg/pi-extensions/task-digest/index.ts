import { constants } from "node:fs";
import { access, lstat, open, readdir, realpath, stat } from "node:fs/promises";
import { isAbsolute, join, relative, sep } from "node:path";
import { StringDecoder } from "node:string_decoder";
import { stripVTControlCharacters } from "node:util";
import type { Environment, Executor, Invocation } from "./executor.ts";

export { HostExecutor, MemoryExecutor, type Execution, type Executor, type Invocation } from "./executor.ts";

export interface Directories {
  project: string | null;
  user: string | null;
  shipped: string;
}

export interface DigestRequest {
  digester: string | null;
  logPath: string;
  tailBytes: number;
  tailLines: number;
  sanitize?: (text: string) => string;
  exitCode: number | null;
  signal: string | null;
  timedOut: boolean;
  cwd: string;
  label: string;
  startedAt: number;
  endedAt: number;
  directories: Directories;
  allowPath: (realPath: string) => boolean;
  node: string;
  env: Environment;
}

export interface Digest {
  text: string;
  source: "tail" | "digester";
  digester?: string;
  note?: string;
}

export interface Entry {
  name: string;
  source: keyof Directories;
  description: string;
}

const ORDER = ["project", "user", "shipped"] as const;
const NAME = /^[a-z0-9][a-z0-9_-]*$/;
const OMITTED_LINE = "[last line omitted]";
const DIGEST_BYTES = 12288;
const NOTE_BYTES = 512;
const STDERR_LINES = 2;
const HEADER_BYTES = 4096;
const TRUNCATED = "\n[digest truncated]";
export const DIGEST_TIMEOUT_MS = 10000;

export function isDigestSpec(value: string): boolean {
  return value.includes("/") ? value.isWellFormed() && !value.includes("\0") : NAME.test(value);
}

function clean(text: string): string {
  return stripVTControlCharacters(text
    .replace(/\r\n?/g, "\n")
    .replace(/(?:\x1b[\]P^_X]|[\x90\x98\x9d-\x9f])[\s\S]*?(?:\x07|\x1b\\|\x9c|$)/g, ""))
    .replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, "");
}

function prefix(text: string, limit: number): string {
  return new StringDecoder("utf8").write(Buffer.from(text).subarray(0, limit));
}

function output(request: DigestRequest, text: string): string {
  return clean(request.sanitize ? request.sanitize(text) : text);
}

async function tail(request: DigestRequest): Promise<string> {
  const { tailBytes, tailLines } = request;
  const file = await open(request.logPath, constants.O_RDONLY | constants.O_NONBLOCK);
  try {
    const info = await file.stat();
    if (!info.isFile()) throw new Error("not a log file");
    const length = Math.min(info.size, tailBytes + 1);
    const buffer = Buffer.alloc(length);
    const { bytesRead } = await file.read(buffer, 0, length, info.size - length);
    const start = info.size > tailBytes ? buffer.indexOf(10) + 1 : 0;
    const omitted = prefix(OMITTED_LINE, tailBytes);
    if (info.size > tailBytes && (!start || start >= bytesRead)) return omitted;
    const lines = output(request, buffer.toString("utf8", start, bytesRead)).replace(/\n$/, "").split("\n").slice(-tailLines);
    while (lines.length && Buffer.byteLength(lines.join("\n")) > tailBytes) lines.shift();
    const text = lines.join("\n");
    return !lines.length || (start > 0 && !text) ? omitted : text;
  } finally { await file.close(); }
}

function inside(root: string, file: string): boolean {
  const path = relative(root, file);
  return path !== ".." && !path.startsWith(`..${sep}`) && !isAbsolute(path);
}

function absent(error: unknown): boolean {
  return (error as NodeJS.ErrnoException).code === "ENOENT";
}

async function named(root: string, name: string): Promise<string | null> {
  const path = join(root, name);
  try { await lstat(path); } catch (error) {
    if (absent(error)) return null;
    throw error;
  }
  const file = await realpath(path);
  if (!inside(await realpath(root), file)) throw new Error("outside digests directory");
  return file;
}

async function description(path: string): Promise<string> {
  const file = await open(path, constants.O_RDONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW);
  try {
    if (!(await file.stat()).isFile()) return "";
    const header = Buffer.alloc(HEADER_BYTES);
    const { bytesRead } = await file.read(header);
    const text = clean(header.toString("utf8", 0, bytesRead)).replace(/^#![^\n]*\n?/, "");
    return prefix(/^[ \t]*(?:#|\/\/)(.*)$/m.exec(text)?.[1].trim() ?? "", NOTE_BYTES);
  } finally { await file.close(); }
}

export async function list(directories: Directories, limit?: number): Promise<Entry[]> {
  const seen = new Set<string>();
  const entries: Entry[] = [];
  for (const source of ORDER) {
    const root = directories[source];
    if (root === null) continue;
    let names: string[];
    try { names = await readdir(root); } catch (error) {
      if (absent(error)) continue;
      break; // An inaccessible nearer directory might shadow any remaining name.
    }
    for (const name of names.sort()) {
      if (!NAME.test(name) || seen.has(name)) continue;
      seen.add(name);
      try {
        const path = await named(root, name);
        if (path === null || !(await stat(path)).isFile()) continue;
        entries.push({ name, source, description: await description(path) });
        if (entries.length === limit) return entries;
      } catch { /* Missing, unreadable or escaping entries still shadow later ones. */ }
    }
  }
  return entries;
}

async function resolve(request: DigestRequest, name: string): Promise<{ file: string; shipped: boolean } | null> {
  if (name.includes("/")) {
    let file: string;
    try {
      file = await realpath(isAbsolute(name) ? name : `${request.cwd}/${name}`);
      if (request.allowPath(file) !== true) return null;
    } catch { return null; } // Missing and denied paths must look the same outside the agent's view.
    let shipped = false;
    try { shipped = inside(await realpath(request.directories.shipped), file); } catch (error) {
      if (!absent(error)) throw error;
    }
    return { file, shipped };
  }
  if (!NAME.test(name)) return null;
  for (const source of ORDER) {
    const root = request.directories[source];
    if (root === null) continue;
    const file = await named(root, name);
    if (file !== null) return { file, shipped: source === "shipped" };
  }
  return null;
}

function invocation(request: DigestRequest, file: string, shipped: boolean): Invocation {
  return {
    file: shipped ? request.node : file, args: shipped ? [file] : [], cwd: request.cwd,
    env: {
      ...request.env, BG_LOG: request.logPath, BG_EXIT: request.exitCode === null ? "" : String(request.exitCode),
      BG_SIGNAL: request.signal ?? "", BG_TIMED_OUT: request.timedOut ? "1" : "",
      BG_CWD: request.cwd, BG_LABEL: request.label,
      BG_STARTED_AT: String(request.startedAt), BG_ENDED_AT: String(request.endedAt),
    },
    timeoutMs: DIGEST_TIMEOUT_MS, maxBytes: DIGEST_BYTES,
  };
}

export async function digestOf(request: DigestRequest, executor: Executor): Promise<Digest> {
  if (!Number.isSafeInteger(request.tailBytes) || request.tailBytes <= 0 || !Number.isSafeInteger(request.tailLines) || request.tailLines <= 0) {
    throw new RangeError("tail bounds must be positive integers");
  }
  const fallback: Digest = { text: "", source: "tail" };
  try { fallback.text = await tail(request); } catch { fallback.note = "log unavailable"; }
  const name = request.digester;
  if (name === null) return fallback;
  const failed = (reason: string, stderr?: Buffer): Digest => {
    const first = stderr ? output(request, stderr.toString().split(/\r\n?|\n/, STDERR_LINES).join(" ")).trim() : "";
    const label = prefix(clean(name).replace(/\n/g, " "), NOTE_BYTES / 2);
    const note = `${label}: ${reason}${fallback.note ? `; ${fallback.note}` : ""}${first ? `: ${first}` : ""}`;
    return { ...fallback, note: prefix(note, NOTE_BYTES) };
  };
  try {
    const match = await resolve(request, name);
    if (!match) return failed("not found or not allowed");
    if (!(await stat(match.file)).isFile()) return failed("not a regular file");
    await access(match.file, match.shipped ? constants.R_OK : constants.X_OK);
    const result = await executor.run(invocation(request, match.file, match.shipped));
    if (result.timedOut) return failed("timed out", result.stderr);
    if (result.code !== 0) return failed(result.code === null ? "terminated" : `exit ${result.code}`, result.stderr);
    let text = output(request, result.stdout.toString());
    if (!text.trim()) return failed("no output", result.stderr);
    if (result.truncated || Buffer.byteLength(text) > DIGEST_BYTES) {
      text = prefix(text, DIGEST_BYTES - Buffer.byteLength(TRUNCATED)) + TRUNCATED;
    }
    return { source: "digester", digester: name, text };
  } catch { return failed("not runnable"); }
}

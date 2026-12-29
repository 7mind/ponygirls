/**
 * ponygirls-subagents — tool execution backends.
 *
 * Agents with isolation "none" or "worktree" run tool jobs directly on the
 * host (HostToolExecutor). Sandboxed agents use the Linux bubblewrap
 * backend: path validation improves error reporting, but the filesystem
 * boundary comes from the restricted mount view — never from
 * check-then-open path checks alone.
 *
 * The view is an allowlist built on an empty root: system runtime roots,
 * identity files, resolved runtime closures, approved read roots, the
 * writer's worktree, and private scratch. Nothing else from the host exists
 * inside it (no home, /run, /var, /sys, nix daemon socket, or supervisor
 * storage).
 *
 * Unsupported launchers are rejected (SANDBOX_UNAVAILABLE); restricted
 * execution is never silently replaced with host execution.
 */

import { spawn, spawnSync, type ChildProcess } from "node:child_process";
import { accessSync, constants, existsSync, readFileSync, readdirSync, realpathSync, statSync } from "node:fs";
import type { Writable } from "node:stream";
import { dirname, isAbsolute, normalize } from "node:path";
import { err } from "./errors.ts";
import { observeChild, type ProcessIdentity, verifyOwnership } from "./process-identity.ts";
import type { AccessDirectory } from "../../child-context/contract.ts";

/** The restricted filesystem view of one sandboxed tool job. */
export interface SandboxView {
  /** Approved read-only roots. */
  readRoots: string[];
  /** Writable worktree (writers) or null. */
  writableRoot: string | null;
  /** Private scratch dir, always writable. */
  tmpDir: string;
  /**
   * Paths that must be ABSENT from the view (supervisor storage, other
   * workspaces, credentials), covered with fresh tmpfs after the
   * read-only base and before the explicit binds below re-expose only
   * the approved paths (which may live under a hidden parent).
   */
  hidePaths: string[];
  /**
   * Hard storage namespaces (pooled writer-worktree roots): masked with
   * fresh tmpfs AFTER every read-only bind above, including the
   * approved-path re-bind, so a read root equal to or nested under pooled
   * storage cannot re-expose sibling/other-session content. Never
   * re-bound below: only the read-only exceptions and the writer's own
   * writableRoot (bound next) re-appear. Legacy hidePaths keep their
   * re-bind route for selected skill/context dirs.
   */
  storageRoots?: string[];
  /**
   * Supervisor-selected exact read-only exceptions (a managed reviewer's
   * candidate worktree, a controller check's own workspace): bound
   * read-only after the storage masks above. Only exact workspace paths
   * chosen by the supervisor, never arbitrary approved read roots, and
   * conferring no writer permission (grants and writableRoot unchanged).
   */
  readOnlyRoots?: string[];
  /** Extra read-only runtime paths (resolved closures, no /nix/store scan). */
  runtimeRoots: string[];
  /** Tool-job network is denied by default; no destination allowlist exists. */
  network: boolean;
}

export interface TaskStream {
  signal: AbortSignal;
  launched(): void;
  /** The group is empty. The executor must now resolve within a bounded time, even with open pipes. */
  draining(): void;
  output(bytes: Buffer, source: "stdout" | "stderr"): void;
}

export interface ToolJobSpec {
  task?: TaskStream;
  /** Capped-output handovers need launch and stop evidence even on the short path. */
  confirmStop?: { launched(): void };
  operationId: string;
  /** Executable resolved by the supervisor (absolute path). */
  argv: string[];
  cwd: string;
  /** Sandboxed jobs: allowlisted, never copied from process.env. Host jobs: the host environment. */
  env: Record<string, string>;
  /** Bytes written to the job's stdin (structured tool arguments), or null. */
  stdin: string | null;
  timeoutMs: number;
  maxOutputBytes: number;
  trackAccess?: boolean;
  /** Restricted view of a sandboxed job; null runs the job directly on the host. */
  view: SandboxView | null;
}

function decodeAccessDirectory(bytes: Buffer): ToolJobResult["accessDirectory"] {
  try {
    const target = JSON.parse(bytes.toString("utf8"));
    if (typeof target?.path === "string" && isAbsolute(target.path) && typeof target.cwd === "string" && isAbsolute(target.cwd) && [target.dev, target.ino, target.birth].every(v => typeof v === "string" && /^\d+$/.test(v))) return target;
  } catch { return undefined; }
  return undefined;
}

export interface ToolJobResult {
  stopConfirmed?: boolean;
  detachedOutput?: true;
  accessDirectory?: AccessDirectory & { cwd: string };
  operationId: string;
  exitCode: number | null;
  signal: string | null;
  stdout: string;
  stderr: string;
  truncated: boolean;
  timedOut: boolean;
}

export interface ToolExecutor {
  readonly backend: string;
  probe(): { ok: true } | { ok: false; error: ReturnType<typeof err> };
  exec(spec: ToolJobSpec): Promise<ToolJobResult>;
  /** Best effort only. A resolved cancellation is not proof of process exit. */
  cancel?(operationId: string): Promise<void>;
}

/** Read-only host roots that make up the runtime of every tool job (when present). */
const SYSTEM_RUNTIME_ROOTS = ["/nix/store", "/usr", "/bin", "/sbin", "/lib", "/lib32", "/lib64"];
/** Identity files plus the FHS alternatives links many /usr/bin tools resolve through. */
const IDENTITY_FILES = ["/etc/passwd", "/etc/group", "/etc/alternatives"];
const PROBE_TIMEOUT_MS = 15_000;
export const CANCEL_GRACE_MS = 5000;

/** Resolve an executable through PATH to its real absolute path (no shell). */
export function resolveExe(exe: string, pathEnv?: string): string {
  const candidates = exe.includes("/") ? [exe] : (pathEnv ?? process.env["PATH"] ?? "/usr/bin:/bin").split(":").filter((d) => d.startsWith("/")).map((d) => `${d}/${exe}`);
  for (const candidate of candidates) {
    try {
      accessSync(candidate, constants.X_OK);
      if (statSync(candidate).isFile()) return realpathSync(candidate);
    } catch {
      // try next
    }
  }
  throw err("SANDBOX_UNAVAILABLE", `cannot resolve executable ${exe} to an absolute path`);
}

/**
 * Host PATH directories exposed read-only inside tool jobs so generated
 * commands find the runtime closure. Directories under the user's home
 * (personal scripts may embed secrets) and setuid wrapper directories are
 * never exposed.
 */
export function sandboxRuntimePath(hostPath: string, home: string): string[] {
  const out: string[] = [];
  for (const dir of hostPath.split(":")) {
    if (!dir.startsWith("/") || out.includes(dir)) continue;
    if (dir === home || dir.startsWith(`${home}/`) || dir.startsWith("/run/wrappers")) continue;
    if (!existsSync(dir)) continue;
    out.push(dir);
  }
  return out;
}

function isUnder(path: string, root: string): boolean {
  return path === root || path.startsWith(root.endsWith("/") ? root : `${root}/`);
}

interface ViewMount {
  kind: "--ro-bind" | "--bind" | "mask";
  root: string;
}

/** Mounts applied over the runtime, in bubblewrap order. */
function viewMounts(view: SandboxView): ViewMount[] {
  const mounts: ViewMount[] = [];
  // Hides only matter where a bound root would otherwise expose them;
  // they are applied after the read roots, and approved paths beneath a
  // hide are bound again afterwards.
  // Matched by real path and placed at the path the view shows, so a
  // symlinked read root cannot re-expose a hidden directory.
  const real = (p: string): string => (existsSync(p) ? realpathSync(p) : p);
  const exposed = [...SYSTEM_RUNTIME_ROOTS, ...view.runtimeRoots, ...view.readRoots].filter((p) => existsSync(p));
  const hides = new Set<string>();
  for (const hide of view.hidePaths.filter((h) => existsSync(h)).map(real)) {
    for (const root of exposed) {
      const realRoot = real(root);
      if (isUnder(hide, realRoot)) hides.add(root + hide.slice(realRoot.length));
    }
  }
  const hidden = (p: string): boolean => [...hides].some((h) => isUnder(p, h));
  for (const root of view.readRoots) {
    if (existsSync(root) && !hidden(root)) mounts.push({ kind: "--ro-bind", root });
  }
  for (const root of hides) mounts.push({ kind: "mask", root });
  for (const root of view.readRoots) {
    if (existsSync(root) && hidden(root)) mounts.push({ kind: "--ro-bind", root });
  }
  // Hard storage namespaces: masked after every read-only bind above
  // (base and approved-path re-bind alike). Unlike hidePaths, storage
  // roots are never re-bound here — equality/descendant read roots stay
  // masked — while the writer's own writableRoot below still re-appears.
  // Matched by real path like hides; an exposed root at or under storage
  // is shadowed at its shown path.
  const storageMasks = new Set<string>();
  for (const storage of (view.storageRoots ?? []).filter((s) => existsSync(s)).map(real)) {
    for (const root of exposed) {
      const realRoot = real(root);
      if (isUnder(storage, realRoot)) storageMasks.add(root + storage.slice(realRoot.length));
      else if (isUnder(realRoot, storage)) storageMasks.add(root);
    }
  }
  for (const root of storageMasks) mounts.push({ kind: "mask", root });
  // Supervisor-selected read-only exceptions: exact workspace paths bound
  // after the storage masks (missing paths skipped, never an error).
  for (const root of view.readOnlyRoots ?? []) {
    if (existsSync(root)) mounts.push({ kind: "--ro-bind", root });
  }
  if (view.writableRoot) mounts.push({ kind: "--bind", root: view.writableRoot });
  mounts.push({ kind: "--bind", root: view.tmpDir });
  return mounts;
}

/** For placement of fixed extension files only: the last covering mount wins. */
export function installedInView(files: string | readonly string[], view: SandboxView): boolean {
  const mounts = viewMounts(view);
  const runtime = [...SYSTEM_RUNTIME_ROOTS, ...view.runtimeRoots];
  const paths = typeof files === "string" ? [files] : files;
  return paths.every(path => {
    const mount = mounts.findLast(({ root }) => isUnder(path, normalize(root)));
    return mount ? mount.kind !== "mask" : runtime.some(root => isUnder(path, root));
  });
}

export function resolveRuntimeRoots(explicit: string[]): string[] {
  // Resolve Nix runtime closures through known package paths only.
  // Never scan /nix/store (flat, millions of entries).
  const roots = new Set<string>();
  for (const p of explicit) {
    if (p.startsWith("/nix/store/")) {
      const m = p.match(/^(\/nix\/store\/[^/]+)/);
      if (m) roots.add(m[1]!);
    } else {
      roots.add(dirname(p));
    }
  }
  return [...roots];
}

/** Signal an owned process group or just the launcher. */
function signalJob(child: ChildProcess, signal: NodeJS.Signals, processGroup: boolean): void {
  try {
    if (processGroup && child.pid !== undefined) process.kill(-child.pid, signal);
    else child.kill(signal);
  } catch {
    // already gone
  }
}

/** Terminate a running job. The SIGKILL deadline does not prove that the job exited. */
async function cancelJob(running: Map<string, ChildProcess>, operationId: string, processGroup: boolean): Promise<void> {
  const child = running.get(operationId);
  if (!child) return;
  await new Promise<void>((resolve) => {
    const timer = setTimeout(() => {
      signalJob(child, "SIGKILL", processGroup);
      resolve();
    }, CANCEL_GRACE_MS);
    child.once("close", () => {
      clearTimeout(timer);
      resolve();
    });
    signalJob(child, "SIGTERM", processGroup);
  });
}

export const TASK_STOP_BOUND_MS = 5_000;
const GROUP_POLL_MS = 25;
// Drain the group's final buffered writes without letting an escaped pipe holder delay completion indefinitely.
const TASK_DRAIN_GRACE_MS = 1_000;

/** A zombie cannot write again. In particular PID 1 inside a container need not reap promptly. */
function groupStopped(pid: number): boolean {
  try { process.kill(-pid, 0); }
  catch (e) { return (e as NodeJS.ErrnoException).code === "ESRCH"; }
  if (process.platform !== "linux") return false;
  try {
    let zombie = false;
    for (const name of readdirSync("/proc")) {
      if (!/^\d+$/.test(name)) continue;
      let stat: string;
      try { stat = readFileSync(`/proc/${name}/stat`, "utf8"); }
      catch (e) {
        if ((e as NodeJS.ErrnoException).code === "ENOENT") continue;
        return false;
      }
      const [state, , group] = stat.slice(stat.lastIndexOf(") ") + 2).split(" ");
      if (group !== String(pid)) continue;
      if (state !== "Z" && state !== "X" && state !== "x") return false;
      zombie = true;
    }
    return zombie;
  } catch { return false; }
}

const BWRAP_INFO_FD = 3;
const BWRAP_BARRIER_FD = 4;

function namespacePid(info: string): number | null {
  try {
    const pid = JSON.parse(info)["child-pid"];
    return Number.isSafeInteger(pid) && pid > 1 ? pid : null;
  } catch { return null; }
}

/** For bwrap the namespace init exits only after the kernel has killed its namespace. */
function namespaceStopped(info: string): boolean {
  const pid = namespacePid(info);
  return pid !== null && verifyOwnership(pid, null) === "dead";
}

interface NamespaceInit {
  pid: number;
  identity: ProcessIdentity;
}

function killNamespaceInit(init: NamespaceInit): void {
  if (verifyOwnership(init.pid, init.identity) !== "live-match") return;
  try { process.kill(init.pid, "SIGKILL"); }
  catch { /* Only observed death confirms the stop. */ }
}

function runTaskProcess(
  file: string, args: string[], spawnOpts: { cwd: string | undefined; env: Record<string, string> | undefined },
  operationId: string, host: boolean, stream: TaskStream,
): Promise<ToolJobResult> {
  return new Promise((resolve) => {
    // bwrap init stays in this private group until it reads --block-fd (even EOF),
    // then calls setsid and forks the command before arming --die-with-parent.
    const child = spawn(file, args, { ...spawnOpts, detached: true,
      stdio: host ? ["ignore", "pipe", "pipe"] : ["ignore", "pipe", "pipe", "pipe", "pipe"] });
    let info = "";
    let ready = host;
    let released: NamespaceInit | undefined;
    let stopping = false;
    let fault = "";
    let exited = false;
    let closed = false;
    let drain: ReturnType<typeof setTimeout> | undefined;
    let deadline: ReturnType<typeof setTimeout> | undefined;
    let poll: ReturnType<typeof setTimeout> | undefined;
    let done = false;
    const finish = (stopConfirmed: boolean, detachedOutput?: true) => {
      if (done) return;
      done = true;
      clearTimeout(deadline);
      clearTimeout(drain);
      clearTimeout(poll);
      stream.signal.removeEventListener("abort", stop);
      if (!stopConfirmed || detachedOutput) {
        for (const pipe of child.stdio) pipe?.destroy();
        child.unref();
      }
      resolve({ operationId, exitCode: child.exitCode, signal: child.signalCode, stdout: "", stderr: fault,
        timedOut: stream.signal.reason === "timeout", truncated: false, stopConfirmed, ...(detachedOutput ? { detachedOutput } : {}) });
    };
    const bound = () => {
      if (!done) deadline ??= setTimeout(() => {
        if (!host && !exited) signalJob(child, "SIGKILL", !released);
        finish(false);
      }, TASK_STOP_BOUND_MS);
    };
    const stop = () => {
      stopping = true;
      bound();
      if (released) killNamespaceInit(released);
      if ((host || released) && !exited) signalJob(child, "SIGKILL", host);
    };
    child.once("spawn", stream.launched);
    child.once("error", (e) => {
      fault = e.message;
      if (child.pid === undefined) finish(true); // No launcher or namespace was created.
      else bound();
    });
    const launcherPid = child.pid;
    if (launcherPid === undefined) return;
    if (!host) {
      bound();
      const report = child.stdio[BWRAP_INFO_FD]!;
      const barrier = child.stdio[BWRAP_BARRIER_FD] as Writable;
      report.on("data", (data: Buffer) => { info += data.toString(); });
      report.once("error", () => {
        if (!done && !exited && !released) {
          stopping = true;
          signalJob(child, "SIGKILL", true);
        }
      });
      // Setup failure can close the barrier while the launcher is reporting its own exit code.
      barrier.once("error", bound);
      report.once("end", () => {
        if (done) return;
        const pid = namespacePid(info);
        ready = pid !== null;
        if (closed) return confirm();
        if (exited) return;
        if (pid === null) return signalJob(child, "SIGKILL", true);
        const identity = observeChild(pid, launcherPid);
        if (identity === "dead") return; // Let the launcher report its own setup failure.
        if (identity === "unknown" || stopping) return signalJob(child, "SIGKILL", true);
        clearTimeout(deadline);
        deadline = undefined;
        released = { pid, identity };
        barrier.end("1");
      });
    }
    for (const source of ["stdout", "stderr"] as const) {
      const pipe = child[source];
      pipe!.on("data", (bytes: Buffer) => stream.output(bytes, source));
      pipe!.on("error", (e) => { fault = e.message; stop(); });
    }
    const confirm = () => {
      if (!ready) return;
      if (host ? child.pid !== undefined && !groupStopped(child.pid) : !namespaceStopped(info)) {
        poll = setTimeout(confirm, GROUP_POLL_MS);
      } else if (closed) {
        finish(true);
      } else {
        // Only host groups are watched from exit, independently of inherited output pipes.
        clearTimeout(deadline);
        stream.draining();
        // If the event loop stalled through the grace, poll once for already-buffered input before closing.
        drain = setTimeout(() => setImmediate(() => finish(true, true)), TASK_DRAIN_GRACE_MS);
      }
    };
    child.once("exit", () => {
      exited = true;
      bound();
      if (!released) signalJob(child, "SIGKILL", true);
      else if (!stopping && !done) killNamespaceInit(released);
      if (host && !done) confirm();
    });
    child.once("close", () => {
      if (done) return;
      closed = true;
      if (host && exited) {
        if (drain) finish(true);
        return;
      }
      bound();
      confirm();
    });
    stream.signal.addEventListener("abort", stop, { once: true });
    if (stream.signal.aborted) stop();
  });
}

/**
 * Run one job process with capped output and a timeout. A host job runs as
 * its own process group, and the group is killed when its leader exits, so
 * no descendant outlives the job (a bwrap PID namespace gives sandboxed
 * jobs the same property).
 */
function runJob(
  file: string,
  args: string[],
  spawnOpts: { cwd: string | undefined; env: Record<string, string> | undefined },
  spec: ToolJobSpec,
  processGroup: boolean,
  running: Map<string, ChildProcess>,
): Promise<ToolJobResult> {
  if (spec.task) return runTaskProcess(file, args, spawnOpts, spec.operationId, processGroup, spec.task);
  return new Promise<ToolJobResult>((resolve) => {
    const child = spawn(file, args, {
      cwd: spawnOpts.cwd,
      env: spawnOpts.env,
      detached: processGroup,
      stdio: [spec.stdin === null ? "ignore" : "pipe", "pipe", "pipe", ...(spec.trackAccess || (spec.confirmStop && !processGroup) ? ["pipe" as const] : [])],
    });
    running.set(spec.operationId, child);
    if (child.pid !== undefined) spec.confirmStop?.launched();
    if (spec.stdin !== null) {
      // A job that exits without reading its input must not fail the broker.
      child.stdin?.on("error", () => {});
      child.stdin?.end(spec.stdin);
    }
    let access = Buffer.alloc(0);
    child.stdio[3]?.on("data", (chunk: Buffer) => {
      if (access.length <= 65536) access = Buffer.concat([access, chunk]).subarray(0, 65537);
    });
    let stdout = Buffer.alloc(0);
    let stderr = Buffer.alloc(0);
    let truncated = false;
    let timedOut = false;
    const cap = spec.maxOutputBytes;
    const onData = (buf: Buffer, whichBuf: "out" | "err"): void => {
      const cur = whichBuf === "out" ? stdout : stderr;
      if (cur.length + buf.length > cap) {
        truncated = true;
        buf = buf.subarray(0, Math.max(0, cap - cur.length));
      }
      if (whichBuf === "out") stdout = Buffer.concat([stdout, buf]);
      else stderr = Buffer.concat([stderr, buf]);
    };
    child.stdout?.on("data", (d: Buffer) => onData(d, "out"));
    child.stderr?.on("data", (d: Buffer) => onData(d, "err"));
    let stopDeadline: ReturnType<typeof setTimeout> | undefined;
    let poll: ReturnType<typeof setTimeout> | undefined;
    let done = false;
    const bound = () => {
      if (spec.confirmStop && !done) stopDeadline ??= setTimeout(() => {
        finish(child.exitCode, child.signalCode, "stop unconfirmed", false);
      }, TASK_STOP_BOUND_MS);
    };
    const timer = setTimeout(() => {
      timedOut = true;
      signalJob(child, "SIGKILL", processGroup);
      bound();
    }, spec.timeoutMs);
    child.once("exit", () => {
      if (processGroup) signalJob(child, "SIGKILL", true);
      if (spec.confirmStop) {
        clearTimeout(timer);
        bound();
      }
    });
    const finish = (exitCode: number | null, signal: string | null, extraErr: string, stopped: boolean): void => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      clearTimeout(stopDeadline);
      clearTimeout(poll);
      running.delete(spec.operationId);
      if (spec.confirmStop && !stopped) {
        for (const pipe of child.stdio) pipe?.destroy();
        child.unref();
      }
      resolve({
        operationId: spec.operationId,
        ...(spec.confirmStop ? { stopConfirmed: stopped } : {}),
        ...(exitCode === 0 && access.length && access.length <= 65536 ? { accessDirectory: decodeAccessDirectory(access) } : {}),
        exitCode,
        signal,
        stdout: stdout.toString("utf8"),
        stderr: `${stderr.toString("utf8")}${extraErr}`,
        truncated,
        timedOut,
      });
    };
    child.on("error", e => {
      if (spec.confirmStop && child.pid !== undefined) bound();
      else finish(null, null, `\nspawn error: ${e.message}`, true);
    });
    child.once("close", (code, signal) => {
      if (done) return;
      if (!spec.confirmStop || child.pid === undefined) return finish(code, signal, "", true);
      const pid = child.pid;
      // The leader can close before the kernel has reaped its group or namespace.
      const confirm = () => {
        if (processGroup ? groupStopped(pid) : namespaceStopped(access.toString("utf8"))) finish(code, signal, "", true);
        else poll = setTimeout(confirm, GROUP_POLL_MS);
      };
      bound();
      confirm();
    });
  });
}

export class BwrapToolExecutor implements ToolExecutor {
  readonly backend = "bubblewrap";
  private bwrapPath: string;
  private running = new Map<string, ChildProcess>();
  /** Successful probes are cached; failures are re-probed on the next job. */
  private probed = false;

  constructor(bwrapPath = "bwrap") {
    this.bwrapPath = bwrapPath;
  }

  async cancel(operationId: string): Promise<void> {
    await cancelJob(this.running, operationId, false);
  }

  probe(): { ok: true } | { ok: false; error: ReturnType<typeof err> } {
    if (this.probed) return { ok: true };
    const v = spawnSync(this.bwrapPath, ["--version"], { encoding: "utf8", timeout: PROBE_TIMEOUT_MS });
    if (v.error ?? v.status !== 0) {
      return { ok: false, error: err("SANDBOX_UNAVAILABLE", `bubblewrap not runnable: ${(v.error as Error | undefined)?.message ?? v.stderr}`) };
    }
    // Namespace support check with the same mount-view shape as real jobs.
    let shell: string;
    try {
      shell = resolveExe("sh");
    } catch {
      return { ok: false, error: err("SANDBOX_UNAVAILABLE", "no shell for probe") };
    }
    const p = spawnSync(this.bwrapPath, [...this.baseArgs(false), ...this.runtimeArgs([shell]), shell, "-c", "true"], { encoding: "utf8", timeout: PROBE_TIMEOUT_MS });
    if (p.error ?? p.status !== 0) {
      return {
        ok: false,
        error: err("SANDBOX_UNAVAILABLE", `bubblewrap namespaces unavailable: ${(p.error as Error | undefined)?.message ?? p.stderr}`),
      };
    }
    this.probed = true;
    return { ok: true };
  }

  private baseArgs(task: boolean): string[] {
    return [
      "--unshare-pid",
      "--unshare-ipc",
      "--unshare-uts",
      "--unshare-net",
      "--unshare-cgroup-try",
      "--die-with-parent",
      "--new-session",
      ...(task ? ["--block-fd", String(BWRAP_BARRIER_FD)] : []),
      "--clearenv",
      "--proc", "/proc",
      "--dev", "/dev",
      "--tmpfs", "/tmp",
    ];
  }

  /** System runtime, identity files, and the closures of the given executables. */
  private runtimeArgs(executables: string[], extraRoots: string[] = []): string[] {
    const out: string[] = [];
    const roots = new Set([...SYSTEM_RUNTIME_ROOTS, ...extraRoots, ...resolveRuntimeRoots(executables)]);
    for (const root of roots) {
      if (existsSync(root)) out.push("--ro-bind", root, root);
    }
    for (const file of IDENTITY_FILES) {
      if (existsSync(file)) out.push("--ro-bind", file, file);
    }
    return out;
  }

  async exec(spec: ToolJobSpec): Promise<ToolJobResult> {
    const view = spec.view;
    if (view === null) throw err("INVALID", "a sandboxed job needs a view");
    if (view.network) {
      throw err("POLICY_DENIED", "tool-job network requires an explicit grant; no destination policy exists in v1");
    }
    const probe = this.probe();
    if (!probe.ok) throw probe.error;
    if (!spec.argv[0]?.startsWith("/")) {
      throw err("INVALID", "sandbox argv must use an absolute executable path");
    }
    const args: string[] = [...this.baseArgs(spec.task !== undefined), ...this.runtimeArgs(spec.argv.slice(0, 1), view.runtimeRoots)];
    for (const [k, v] of Object.entries(spec.env)) {
      args.push("--setenv", k, v);
    }
    for (const { kind, root } of viewMounts(view)) {
      if (kind !== "mask") args.push(kind, root, root);
      else if (statSync(root).isDirectory()) args.push("--tmpfs", root);
      else args.push("--ro-bind", "/dev/null", root);
    }
    if (spec.task || spec.confirmStop) args.push("--info-fd", String(BWRAP_INFO_FD));
    args.push("--chdir", spec.cwd, "--");
    // Foreground jobs rely on --die-with-parent; tasks also own the launcher group.
    return runJob(this.bwrapPath, [...args, ...spec.argv], { cwd: undefined, env: undefined }, spec, false, this.running);
  }
}

/**
 * Direct host execution for agents with isolation "none" or "worktree":
 * the job runs as the user, with the host environment, in the agent's
 * working directory. It enforces no filesystem or network boundary.
 */
export class HostToolExecutor implements ToolExecutor {
  readonly backend = "host";
  private running = new Map<string, ChildProcess>();

  probe(): { ok: true } {
    return { ok: true };
  }

  async exec(spec: ToolJobSpec): Promise<ToolJobResult> {
    if (spec.view !== null) throw err("INVALID", "the host executor cannot enforce a sandbox view");
    const exe = spec.argv[0];
    if (exe === undefined || !exe.startsWith("/")) throw err("INVALID", "host argv must use an absolute executable path");
    return runJob(exe, spec.argv.slice(1), { cwd: spec.cwd, env: spec.env }, spec, true, this.running);
  }

  async cancel(operationId: string): Promise<void> {
    await cancelJob(this.running, operationId, true);
  }
}

/**
 * Hand-written dummy executor for contract tests. Enforces the same
 * preconditions (network denial, output caps, timeout shape) without
 * namespaces, accepts sandboxed and host specs alike, and records specs
 * for assertions.
 */
export class DummyToolExecutor implements ToolExecutor {
  readonly backend = "dummy";
  specs: ToolJobSpec[] = [];
  failProbe = false;
  cancelled: string[] = [];
  handler: ((spec: ToolJobSpec) => Omit<ToolJobResult, "operationId"> | Promise<Omit<ToolJobResult, "operationId">>) | null = null;

  async cancel(operationId: string): Promise<void> {
    this.cancelled.push(operationId);
  }

  probe(): { ok: true } | { ok: false; error: ReturnType<typeof err> } {
    if (this.failProbe) return { ok: false, error: err("SANDBOX_UNAVAILABLE", "dummy probe failure") };
    return { ok: true };
  }

  async exec(spec: ToolJobSpec): Promise<ToolJobResult> {
    if (spec.view !== null && spec.view.network) throw err("POLICY_DENIED", "tool-job network denied");
    const probe = this.probe();
    if (!probe.ok) throw probe.error;
    this.specs.push(spec);
    if (spec.task) {
      spec.task.launched();
      if (!this.handler) return { operationId: spec.operationId, exitCode: 0, signal: null, stdout: "", stderr: "", truncated: false, timedOut: false, stopConfirmed: true };
      const aborted = new Promise<ToolJobResult>(resolve => spec.task!.signal.addEventListener("abort", () => {
        this.cancelled.push(spec.operationId);
        resolve({ operationId: spec.operationId, exitCode: null, signal: "SIGKILL", stdout: "", stderr: "", truncated: false,
          timedOut: spec.task!.signal.reason === "timeout", stopConfirmed: true });
      }, { once: true }));
      return Promise.race([aborted, Promise.resolve(this.handler(spec)).then(result => ({ operationId: spec.operationId, stopConfirmed: true, ...result }))]);
    }
    const result = this.handler?.(spec);
    spec.confirmStop?.launched();
    const confirmation = spec.confirmStop ? { stopConfirmed: true } : {};
    if (result) return { operationId: spec.operationId, ...confirmation, ...await result };
    return {
      operationId: spec.operationId,
      ...confirmation,
      exitCode: 0,
      signal: null,
      stdout: `dummy:${spec.argv.join(" ")}`,
      stderr: "",
      truncated: false,
      timedOut: false,
    };
  }
}

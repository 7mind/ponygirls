import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import { isAbsolute } from "node:path";
import { gitEnv } from "./workspace.ts";
import type { ScopePolicy, ScopeSnapshot } from "./scope.ts";
import type { RunTasks } from "./run-tasks.ts";
import type { AgentRecord, GitTree, TaskRunId } from "./types.ts";

export interface ObservationInput {
  git: GitTree;
  recordedTree?: string;
  managed: boolean;
  shared: boolean;
  scope?: readonly string[];
  comparison?: ScopePolicy | ScopeSnapshot;
}

export interface WorkspaceFacts {
  base: string;
  head: string;
  shared: boolean;
  dirty: number;
  changed: number;
  multipleBases?: true;
  outsideScope?: string[];
  outsideOmitted?: number;
}

export interface WorkspaceObserver {
  observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts>;
}

export class InMemoryWorkspaceObserver implements WorkspaceObserver {
  calls: ObservationInput[] = [];
  handler: WorkspaceObserver["observe"] = async ({ git, shared, scope }) => ({
    base: git.baseCommit, head: git.baseCommit, dirty: 0, changed: 0, shared,
    ...(scope === undefined ? {} : { outsideScope: [], outsideOmitted: 0 }),
  });

  observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts> {
    this.calls.push(input);
    return this.handler(input, signal);
  }
}

const MAX_OBSERVATION_BYTES = 64 * 1024;

export class ProcessWorkspaceObserver implements WorkspaceObserver {
  private readonly env: Record<string, string>;

  constructor(host: Record<string, string>) {
    this.env = gitEnv(host);
    this.env.PATH = (host.PATH ?? "/usr/bin:/bin").split(":").filter(isAbsolute).join(":");
    this.env.GIT_TERMINAL_PROMPT = "0";
    this.env.GIT_NO_LAZY_FETCH = "1";
    this.env.GIT_NO_REPLACE_OBJECTS = "1";
    // Preserve Git's configuration sources, not options for launching the Node helper.
    delete this.env.NODE_OPTIONS;
  }

  async observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts> {
    signal.throwIfAborted();
    const request = JSON.stringify(input);
    // Empty PATH would search the writer's current directory for git.
    if (!this.env.PATH || !/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(input.git.baseCommit) || Buffer.byteLength(request) > MAX_OBSERVATION_BYTES) {
      throw new Error("unavailable workspace");
    }
    const helper = fileURLToPath(new URL("./observe-workspace.ts", import.meta.url));
    return new Promise((resolve, reject) => {
      const child = spawn(process.execPath, [helper], {
        detached: true, stdio: ["pipe", "pipe", "ignore"],
        env: this.env,
      });
      const stop = () => {
        if (child.pid && child.exitCode === null && child.signalCode === null) {
          try { process.kill(-child.pid, "SIGKILL"); } catch { /* already stopped */ }
        }
        reject(new Error("observation stopped"));
      };
      signal.addEventListener("abort", stop, { once: true });
      child.on("error", reject);
      child.stdin.on("error", stop);
      child.stdin.end(request);
      let bytes = 0;
      const output: Buffer[] = [];
      child.stdout.on("error", stop);
      child.stdout.on("data", (part: Buffer) => {
        bytes += part.length;
        if (bytes > MAX_OBSERVATION_BYTES) stop();
        else output.push(part);
      });
      child.once("close", code => {
        signal.removeEventListener("abort", stop);
        if (code !== 0) return reject(new Error("workspace read failed"));
        try {
          const response = JSON.parse(Buffer.concat(output).toString("utf8"));
          if (response.error) reject(new ScopeObservationError(response.error));
          else resolve(response);
        }
        catch (e) { reject(e); }
      });
    });
  }
}

export class ScopeObservationError extends Error {}

// Bounds a lost helper, the time a facts view shows "pending", and the gate's scope check.
// Measured on a work tree of 370,000 tracked files with a warm file cache: 2.5 to 2.9 s for the whole helper
// (Git status is nearly all of it). Five seconds left too little room for a cold cache.
export const OBSERVATION_DEADLINE_MS = 20_000;

type Unavailable = { unavailable: "sandboxed" | "timeout" | "shutdown" | "not collected" | "workspace unavailable" };
export interface TaskFacts extends RunTasks {
  overlapped?: true;
  workspace?: WorkspaceFacts | Unavailable;
}

export interface FactsView {
  overlapped?: true;
  pending?: true;
  unavailable?: Unavailable["unavailable"];
  head?: string;
  clean?: boolean;
  changed?: number;
  shared?: boolean;
  outside?: number;
  outsideScope?: string[];
  outsideOmitted?: number;
  tasksFailed?: number | null;
  tasksIncomplete?: true;
}

export function factsView(facts: TaskFacts | { pending: true }, includePaths: boolean): FactsView {
  if ("pending" in facts) return { pending: true };
  const view: FactsView = { tasksFailed: facts.tasksFailed };
  if (facts.overlapped) view.overlapped = true;
  if (facts.tasksIncomplete) view.tasksIncomplete = true;
  const w = facts.workspace;
  if (!w) return view;
  if ("unavailable" in w) return { ...view, unavailable: w.unavailable };
  if (w.outsideScope !== undefined) {
    view.outside = w.outsideScope.length + w.outsideOmitted!;
    if (includePaths) {
      view.outsideScope = [...w.outsideScope];
      view.outsideOmitted = w.outsideOmitted;
    }
  }
  return { ...view, head: w.head.slice(0, 12), clean: w.dirty === 0, changed: w.changed, shared: w.shared };
}

function observationInput(record: AgentRecord, workerTree: string | undefined, git: GitTree): ObservationInput {
  return {
    git: workerTree !== undefined ? { ...git, workTree: workerTree } : git,
    ...(workerTree !== undefined && workerTree !== git.workTree ? { recordedTree: git.workTree } : {}),
    managed: record.grants.isolation === "worktree" && !record.allocation.external,
    shared: record.grants.isolation === "none",
    scope: record.scope,
  };
}

/** No controller lease or serialized transition is held while a workspace is observed. */
export class RunObservations {
  private readonly observer: WorkspaceObserver;
  private readonly jobs = new Map<TaskRunId, () => void>();
  private readonly checks = new Map<TaskRunId, AbortController>();
  private closing = false;

  constructor(observer: WorkspaceObserver) { this.observer = observer; }

  shutdown(): void {
    this.closing = true;
    for (const cancel of this.jobs.values()) cancel();
    this.cancelChecks();
  }

  cancelChecks(): void {
    for (const controller of this.checks.values()) controller.abort();
  }

  cancelCheck(taskRunId: TaskRunId): void {
    this.checks.get(taskRunId)?.abort();
  }

  async checkScope(record: AgentRecord, workerTree: string | undefined, taskRunId: TaskRunId, comparison: ScopePolicy | ScopeSnapshot): Promise<WorkspaceFacts> {
    const git = record.allocation.git;
    if (!git || !record.scope || record.grants.isolation === "sandbox" || this.closing) throw new ScopeObservationError("workspace unavailable");
    const controller = new AbortController();
    this.checks.set(taskRunId, controller);
    const deadline = performance.now() + OBSERVATION_DEADLINE_MS;
    const timeout = new ScopeObservationError("scope observation timed out");
    const timer = setTimeout(() => controller.abort(timeout), OBSERVATION_DEADLINE_MS);
    const stopped = new Promise<never>((_, reject) => controller.signal.addEventListener("abort", () => reject(controller.signal.reason), { once: true }));
    try {
      const input = { ...observationInput(record, workerTree, git), comparison };
      const facts = await Promise.race([this.observer.observe(input, controller.signal), stopped]);
      if (performance.now() >= deadline) throw timeout;
      return facts;
    } finally {
      clearTimeout(timer);
      if (this.checks.get(taskRunId) === controller) this.checks.delete(taskRunId);
    }
  }

  start(record: AgentRecord, workerTree: string | undefined, taskRunId: TaskRunId, summary: RunTasks, publish: (facts: TaskFacts) => void): void {
    const deadline = performance.now() + OBSERVATION_DEADLINE_MS;
    const controller = new AbortController();
    const { currentTaskRunId, executionGeneration } = record;
    const finish = (workspace: TaskFacts["workspace"]) => {
      if (!this.jobs.delete(taskRunId)) return;
      clearTimeout(timer);
      if (workspace && "unavailable" in workspace) controller.abort();
      const overlapped = record.executionGeneration !== executionGeneration || record.currentTaskRunId !== currentTaskRunId;
      publish({ ...summary, ...(workspace ? { workspace } : {}), ...(overlapped ? { overlapped: true } : {}) });
    };
    const timeout = () => finish({ unavailable: "timeout" });
    const timer = setTimeout(timeout, OBSERVATION_DEADLINE_MS);
    const cancel = () => finish({ unavailable: "shutdown" });
    this.jobs.set(taskRunId, cancel);
    if (this.closing) return queueMicrotask(cancel);
    const collect = async () => {
      if (controller.signal.aborted) return;
      if (this.closing) return cancel();
      if (performance.now() >= deadline) return timeout();
      const git = record.allocation.git;
      if (!git) return finish(undefined);
      if (record.grants.isolation === "sandbox") return finish({ unavailable: "sandboxed" });
      const facts = await this.observer.observe(observationInput(record, workerTree, git), controller.signal);
      if (performance.now() >= deadline) return timeout();
      finish(facts);
    };
    try {
      setImmediate(() => void collect().catch(() => finish({ unavailable: "workspace unavailable" })));
    } catch {
      queueMicrotask(() => finish({ unavailable: "not collected" }));
    }
  }
}

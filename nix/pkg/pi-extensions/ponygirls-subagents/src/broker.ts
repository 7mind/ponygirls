/**
 * ponygirls-subagents — supervisor-owned tool broker.
 *
 * The worker registers proxy tools only. Every invocation is validated
 * after any argument transformation, against caller authority derived from
 * the authenticated channel. The broker covers nested tool invocation as
 * well as direct model calls (nested calls arrive as tool.execute with a
 * parentOperationId and are authorized identically).
 *
 * Before a brokered side effect, the intent (op id, args, generation) is
 * durably recorded; confirmed outcomes are recorded separately. A crash
 * between effect and confirmation stays `uncertain` — never replayed.
 */

import { mkdtempSync, readFileSync, realpathSync } from "node:fs";
import { homedir } from "node:os";
import { join, relative } from "node:path";
import type { WorkspaceFileGroup } from "../../child-context/contract.ts";
import { MAX_INSTRUCTION_BYTES, parseInstructionSet } from "./instructions.ts";
import type { ContextFile } from "./types.ts";
import { randomUUID } from "node:crypto";
import { isUuid } from "../../model-ids.ts";
import { err } from "./errors.ts";
import { CANCEL_GRACE_MS, resolveExe, TASK_STOP_BOUND_MS } from "./sandbox.ts";
import { authorizeTool, pathWithin } from "./policy.ts";
import { DigestSession, type DigestResult } from "./worker-digest.ts";
import { BACKGROUND_LIMITS, TaskRunner, validateBackgroundLimit, type BackgroundLimits, type TaskEvidence } from "./background.ts";
import { REVIEW_FILE_SCRIPTS, BG_TASK, MAX_DIGEST_SPEC_BYTES, SHELL_TOOL, TOOL_SCRIPTS, bashTimeoutMs, validateToolArgs, type BackgroundArgs } from "./tools.ts";
import { checkoutDirectories, directoryIdentity, type WorkspaceAncestor, type WorkspaceCorridor, type WorkspaceReaderInput } from "../../child-context/filesystem.ts";
import type { SandboxView, ToolExecutor, ToolJobResult, ToolJobSpec } from "./sandbox.ts";
import { RunTaskSummaries } from "./run-tasks.ts";
import type { RunStore } from "./store.ts";
import type { AgentId, GrantSet, OperationId } from "./types.ts";

export interface BrokerCaller {
  reviewCopy?: true;
  agentId: AgentId;
  taskRunId: string | null;
  generation: number | null;
  grants: GrantSet;
  /** Directory tool jobs start in; relative paths resolve here. */
  workdir: string;
  /** Effective Git root, which can differ from both cwd and writableRoot for in-place writers. */
  checkoutRoot?: string;
  /** Tree write/edit may modify, or null (readers). */
  writableRoot: string | null;
  /** View inputs of a sandboxed caller; null runs its jobs on the host. */
  sandbox: CallerSandbox | null;
}

export interface CallerSandbox {
  readRoots: string[];
  tmpDir: string;
  /** Supervisor storage/sibling paths absent from the tool view. */
  hidePaths: string[];
  /** Hard storage namespaces (never re-bound); see SandboxView. */
  storageRoots?: string[];
  /** Exact read-only workspace exceptions (candidate/own); see SandboxView. */
  readOnlyRoots?: string[];
}

/** Backends by execution mode: bubblewrap for sandboxed callers, direct host execution otherwise. */
export interface ToolExecutors {
  sandbox: ToolExecutor;
  host: ToolExecutor;
}

export interface ToolRequest {
  operationId?: string;
  tool: string;
  args: Record<string, unknown>;
  parentOperationId?: string;
  /**
   * Invocation-specific cancellation for this operation only (never
   * agent-wide): aborting it cancels just this backend job with an
   * observable cancelled outcome. Absent when the caller has no signal.
   */
  signal?: AbortSignal;
}

export interface OwnedJob {
  stopEvidence?: Promise<boolean>;
  onCancel?: () => void;
  unconfirmed?: () => void;
  backend: keyof ToolExecutors;
  operationId: OperationId;
  agentId: AgentId;
  tool: string;
  startedAt: string;
  done: boolean;
}

export interface BackgroundTask {
  id: string;
  operationId: string;
  runner: TaskRunner;
  digest?: DigestSession;
  ready: Promise<void>;
  committed: Promise<void>;
}

interface ControllerCheck {
  job: OwnedJob;
  cancel(): Promise<void>;
}

export interface StreamedCheckResult {
  exitCode: number | null;
  output: string;
  cancelled: boolean;
  streamed: {
    signal: string | null;
    timedOut: boolean;
    logPath: string;
    logCut: boolean;
    sandbox: boolean;
    digest?: DigestResult;
    tail?: string;
  };
}

// The legacy display groups stderr after stdout, unlike the arrival-order log.
const CHECK_OUTPUT_CHARS = 4000;
const UTF8_MAX_BYTES = 4;
export class CheckPrefix {
  private readonly bytes = Buffer.alloc(CHECK_OUTPUT_CHARS * UTF8_MAX_BYTES);
  private size = 0;
  append(bytes: Buffer): void {
    this.size += bytes.copy(this.bytes, this.size);
  }
  text(): string { return this.bytes.toString("utf8", 0, this.size); }
}

interface TaskGroup {
  taskRunId: string;
  generation: number;
  directory: string;
  tasks: Map<string, BackgroundTask>;
}

const TOOL_TIMEOUT_MS = 120_000;
const TOOL_MAX_OUTPUT = 256 * 1024;

export class ToolBroker {
  private executors: ToolExecutors;
  private store: RunStore;
  private jobs = new Map<OperationId, OwnedJob>();
  private sharedIds: Set<OperationId>;
  readonly runTasks = new RunTaskSummaries();
  private readonly checks = new Map<AgentId, ControllerCheck>();
  private readonly groups = new Map<AgentId, TaskGroup>();
  private readonly taskCharges = new Map<OperationId, AgentId>();
  private readonly limits: BackgroundLimits;
  private readonly rootDir: string | undefined;
  private readonly agentDir: string | undefined;
  /**
   * Fault receipts the journal refused, keyed by operation (latest wins).
   * A dead journal must never silently swallow a valid cancelled state:
   * retained faults flush through the project journal path on the next
   * store interaction instead of rejecting blindly. Map (not list) bounds
   * retention to distinct operations; the fault itself stays inspectable
   * here until delivered.
   */
  private pendingReceipts = new Map<OperationId, Record<string, unknown>>();
  /**
   * Set when ownership leaves this broker (supervisor shutdown/transfer).
   * Detached late paths (abort settlements, receipt flushes) drop their
   * journal writes instead of appending behind a new owner with a stale seq
   * (manifest rewind on reopen). Entry paths fail closed via the store.
   */
  private disposed = false;
  private readonly workspaceReads = new Map<string, { job: OwnedJob; cancel: () => Promise<void> }>();

  async cancelWorkspaceReads(agentId?: AgentId): Promise<void> {
    const jobs = [...this.workspaceReads.values()].filter(({ job }) => agentId === undefined || job.agentId === agentId);
    const outcomes = await Promise.allSettled(jobs.map(({ cancel }) => cancel()));
    for (const outcome of outcomes) if (outcome.status === "rejected") throw outcome.reason;
  }

  /** Retire journal ownership: late detached writes are fenced from here on. */
  dispose(): void {
    this.disposed = true;
  }
  private runtimeRoots: string[];
  private sandboxEnv: Record<string, string>;
  private hostEnv: Record<string, string>;

  /**
   * `sandboxEnv` is the allowlisted environment of sandboxed jobs (plus
   * their private HOME/TMPDIR); `hostEnv` is the full environment of host jobs.
   */
  constructor(
    executors: ToolExecutors,
    store: RunStore,
    runtimeRoots: string[],
    sandboxEnv: Record<string, string>,
    hostEnv: Record<string, string>,
    /**
     * Cross-route operation-ID reservation shared with the governing
     * dispatcher (supervisor wires one set into both): native and external
     * invocations claiming the SAME explicit ID deny as duplicates instead
     * of double-running. Check-and-reserve stays synchronous with job
     * registration (atomic: no await between). Defaults to a private set,
     * preserving standalone behavior.
     */
    sharedIds?: Set<OperationId>,
    background?: { rootDir: string; limits?: Partial<BackgroundLimits>; agentDir?: string },
  ) {
    this.rootDir = background?.rootDir;
    this.agentDir = background?.agentDir;
    this.limits = { ...BACKGROUND_LIMITS, ...background?.limits };
    for (const [name, value] of Object.entries(this.limits)) validateBackgroundLimit(name, value);
    this.executors = executors;
    this.store = store;
    this.runtimeRoots = runtimeRoots;
    this.sandboxEnv = sandboxEnv;
    this.hostEnv = hostEnv;
    this.sharedIds = sharedIds ?? new Set<OperationId>();
  }

  private group(caller: BrokerCaller): TaskGroup | undefined {
    const auth = authorizeTool(caller.grants, SHELL_TOOL);
    if (!auth.ok) throw auth.error;
    if (!caller.grants.shell) throw err("POLICY_DENIED", "shell authority not granted");
    const group = this.groups.get(caller.agentId);
    if (!caller.taskRunId || caller.generation == null || (group && (group.taskRunId !== caller.taskRunId || group.generation !== caller.generation))) {
      throw err("STALE_GENERATION", "background tasks require a current generation");
    }
    return group;
  }

  backgroundTasks(caller: BrokerCaller): BackgroundTask[] {
    const group = this.group(caller);
    return group ? [...group.tasks.values()] : [];
  }

  backgroundTask(caller: BrokerCaller, id: string): BackgroundTask {
    const task = this.group(caller)?.tasks.get(id);
    if (!task) throw err("NOT_FOUND", "unknown background task in this generation");
    return task;
  }

  private taskView(caller: BrokerCaller): CallerSandbox | null {
    const view = caller.sandbox;
    const group = this.groups.get(caller.agentId);
    if (!view || !group || group.taskRunId !== caller.taskRunId || group.generation !== caller.generation) return view;
    return { ...view, readOnlyRoots: [...(view.readOnlyRoots ?? []), group.directory] };
  }

  private hasUncertainTask(agentId: AgentId): boolean {
    const group = this.groups.get(agentId);
    if (!group) return false;
    for (const task of group.tasks.values()) if (task.runner.evidence?.state === "uncertain" || task.digest?.uncertain) return true;
    return false;
  }

  async spawnBackground(caller: BrokerCaller, operationId: string, id: string, args: Extract<BackgroundArgs, { action: "spawn" }>, canDigest?: () => boolean): Promise<BackgroundTask> {
    this.flushReceipts();
    if (this.disposed || !this.rootDir) throw err("NOT_RUNNING", "background task owner unavailable");
    if (this.hasPendingReceipts()) throw err("STORE_FAILED", "uncommitted tool receipts");
    const { agentId, taskRunId, generation } = caller;
    let group = this.group(caller);
    if (!isUuid(id) || !operationId) throw err("INVALID", "invalid background identifiers");
    if (this.sharedIds.has(operationId) || group?.tasks.has(id)) throw err("DUPLICATE_REQUEST", "background operation already admitted");
    const timeoutMs = args.timeoutMs ?? this.limits.lifetimeMs;
    if (timeoutMs > this.limits.lifetimeMs) throw err("INVALID", `timeout_ms exceeds lifetimeMs (${this.limits.lifetimeMs})`);
    if (args.digest !== undefined && Buffer.byteLength(args.digest) > MAX_DIGEST_SPEC_BYTES) throw err("INVALID", `digest exceeds ${MAX_DIGEST_SPEC_BYTES} bytes`);
    if (this.hasUncertainTask(agentId)) throw err("UNCERTAIN_OPERATION", "task stop unconfirmed");
    const owned = [...this.taskCharges.values()].filter(owner => owner === agentId).length;
    if (owned >= this.limits.perAgent) throw err("CAPACITY_EXCEEDED", `perAgent (${this.limits.perAgent}) running tasks`);
    if (this.taskCharges.size >= this.limits.total) throw err("CAPACITY_EXCEEDED", `total (${this.limits.total}) running tasks`);
    this.sharedIds.add(operationId);
    const digest = args.digest === undefined ? undefined : new DigestSession(args.digest);
    this.runTasks.record(this.store.append("tool.intent", { operationId, agentId, taskRunId, generation, tool: BG_TASK, backgroundId: id, label: args.label,
      ...(digest ? { digest: digest.name } : {}) }));
    let spec: ToolJobSpec;
    try {
      if (!group) {
        group = { taskRunId: taskRunId!, generation: generation!, directory: mkdtempSync(join(this.rootDir, "background-")), tasks: new Map() };
        this.groups.set(agentId, group);
      }
      spec = this.jobSpec(this.taskView(caller), caller.writableRoot, operationId, ["bash", "-c", args.command], caller.workdir, null, timeoutMs);
    } catch (e) {
      this.runTasks.record(this.store.append("tool.outcome", { operationId, backgroundId: id, status: "error", error: String(e).slice(0, 500),
        ...(digest ? { digest: { name: digest.name, status: "not_run" } } : {}) }));
      throw e;
    }
    const runner = new TaskRunner(args.label, join(group.directory, `${id}.log`), caller.workdir, this.limits);
    // One writer of the outcome, even when cancellation, timeout, and normal completion compete.
    const commit = (evidence: TaskEvidence) => {
      const status = evidence.state === "uncertain" || digest?.uncertain ? "uncertain" : evidence.state === "completed" ? "ok" : "error";
      const body = { operationId, backgroundId: id, status, ...runner.summary(),
        ...(digest ? { digest: { name: digest.name, status: digest.result!.status } } : {}) };
      try { this.runTasks.record(this.store.append("tool.outcome", body)); }
      catch (e) {
        this.retainReceipt(operationId, { ...body, phase: "background-commit-failed", error: String(e).slice(0, 500) });
        throw e;
      }
    };
    const executor = this.executorFor(spec);
    const committed = digest ? runner.done.then(async evidence => {
      if (this.disposed || this.hasPendingReceipts() || this.store.writeFailure() || this.hasUncertainTask(agentId) || (canDigest && !canDigest())) digest.cancel();
      await digest.start(runner.endedCommand, spec, executor, caller.checkoutRoot ?? caller.writableRoot ?? caller.workdir, this.agentDir ?? join(homedir(), ".pi", "agent"), this.limits);
      commit(evidence);
    }) : runner.done.then(commit);
    const ready = digest ? Promise.race([committed, digest.earlyReply]) : committed;
    // Completion may precede the next wait or teardown. Both still observe the original rejection.
    void ready.catch(() => {});
    const task = { id, operationId, runner, digest, ready, committed };
    group.tasks.set(id, task);
    // Generation retirement revokes lookup, not a still-unconfirmed executor's capacity charge.
    this.taskCharges.set(operationId, agentId);
    const stopped = digest ? Promise.all([runner.stopConfirmed, digest.stopConfirmed]) : runner.stopConfirmed;
    void stopped.then(() => this.taskCharges.delete(operationId));
    runner.start(executor, spec);
    if (!await runner.launched) {
      await committed;
      throw err("INVALID", runner.evidence?.error ?? "task failed to launch");
    }
    return task;
  }

  hasBackground(agentId: AgentId): boolean { return this.groups.has(agentId); }

  async stopBackground(agentId: AgentId): Promise<boolean> {
    const group = this.groups.get(agentId);
    if (!group) return true;
    const tasks = [...group.tasks.values()];
    for (const task of tasks) {
      task.digest?.cancel();
      task.runner.stop("terminate");
    }
    const commits = await Promise.allSettled(tasks.map(task => task.committed));
    for (const commit of commits) if (commit.status === "rejected") throw commit.reason;
    return !this.unconfirmedBackground(agentId);
  }

  unconfirmedBackground(agentId: AgentId): boolean {
    const group = this.groups.get(agentId);
    if (!group) return false;
    for (const { runner, digest } of group.tasks.values()) if (!runner.evidence || runner.evidence.state === "uncertain" || digest?.uncertain) return true;
    return false;
  }

  retireBackground(agentId: AgentId): void {
    this.groups.delete(agentId);
  }

  /** Active (unfinished) owned jobs for an agent. */
  activeJobs(agentId: AgentId): OwnedJob[] {
    return [...this.jobs.values(), ...[...this.checks.values()].map(entry => entry.job), ...[...this.workspaceReads.values()].map(entry => entry.job)].filter(j => j.agentId === agentId && !j.done);
  }

  /**
   * True while fault receipts await journal delivery. Project-observable
   * health state: queryable while idle, with no new tool call required.
   * New-effect admission gates on this (fail-closed); cancel/recovery
   * paths never do.
   */
  hasPendingReceipts(): boolean {
    return this.pendingReceipts.size > 0;
  }

  /** Retain a fault receipt the journal refused (latest per operation wins). */
  private retainReceipt(operationId: OperationId, body: Record<string, unknown>): void {
    this.pendingReceipts.set(operationId, body);
  }

  /**
   * Best-effort flush of retained fault receipts through the project
   * journal path. Runs ahead of new store interactions so a transient
   * outage delays delivery instead of erasing it. Never throws: a still
   * failing journal keeps the remainder buffered, and the primary flow
   * continues undisturbed.
   */
  private flushReceipts(): void {
    if (this.disposed || this.pendingReceipts.size === 0) return;
    for (const [operationId, body] of [...this.pendingReceipts]) {
      try {
        this.store.append("recovery.event", body);
      } catch {
        return;
      }
      this.pendingReceipts.delete(operationId);
    }
  }

  private async cancelHandover(job: OwnedJob, evidence: Promise<boolean>): Promise<boolean> {
    const executor = this.executors[job.backend];
    if (!executor.cancel) return false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      // Neither a signal attempt nor the executor's cancellation deadline
      // establishes exit. Require the job's own positive stop receipt too.
      return await Promise.race([
        Promise.all([executor.cancel(job.operationId), evidence]).then(([, stopped]) => stopped),
        new Promise<false>(resolve => { timer = setTimeout(() => resolve(false), CANCEL_GRACE_MS + TASK_STOP_BOUND_MS); }),
      ]);
    } finally { clearTimeout(timer); }
  }

  /** Cancel owned tool jobs (best effort) and mark them done-uncertain. */
  async cancelJobs(agentId: AgentId, requireConfirmed?: true): Promise<string[]> {
    this.flushReceipts();
    const active = [...this.jobs.values()].filter(j => j.agentId === agentId && !j.done);
    const failures: unknown[] = [];
    const checking = this.stopStreamedCheck(agentId)?.catch((error: unknown) => { failures.push(error); });
    const stopping = this.groups.has(agentId) ? this.stopBackground(agentId).catch((error: unknown) => { failures.push(error); }) : null;
    const lookups = this.cancelWorkspaceReads(agentId).catch((error: unknown) => { failures.push(error); });
    // Own the entire batch before awaiting: cancelling the first backend
    // can settle any of these jobs. None may publish ordinary success.
    for (const job of active) {
      job.done = true;
      job.onCancel?.();
    }
    for (const job of active) {
      let confirmed = this.executors[job.backend].cancel !== undefined;
      if (job.stopEvidence) {
        try { confirmed = await this.cancelHandover(job, job.stopEvidence); }
        catch (e) { confirmed = false; failures.push(e); }
      } else {
        for (const executor of [this.executors.sandbox, this.executors.host]) {
          try {
            await executor.cancel?.(job.operationId);
          } catch (e) {
            confirmed = false;
            failures.push(e);
          }
        }
      }
      const status = confirmed ? "cancelled" : "uncertain";
      if (!confirmed && requireConfirmed) failures.push(err("UNCERTAIN_OPERATION", "reviewer command stop unconfirmed"));
      try {
        if (!confirmed) job.unconfirmed?.();
        this.store.append("tool.outcome", { operationId: job.operationId, status });
      } catch (e) {
        this.retainReceipt(job.operationId, {
          phase: "broker-cancel-commit-failed",
          operationId: job.operationId,
          status,
          error: String((e as Error)?.message ?? e).slice(0, 500),
        });
        failures.push(e);
      }
    }
    // Persistence is not a prerequisite for stopping the remaining jobs.
    // Preserve the original error/code rather than reporting clean cleanup.
    await lookups;
    if (stopping) await stopping;
    if (checking) await checking;
    if (failures.length > 0) throw failures[0];
    return active.map((j) => j.operationId);
  }

  stopStreamedCheck(agentId: AgentId): Promise<void> | undefined {
    return this.checks.get(agentId)?.cancel();
  }

  /** A controller operation, not a worker task. Its sole receipt covers the helper too. */
  async runStreamedCheck(opts: {
    onPassedEnv?: Record<string, string>;
    onCancel?: () => void;
    agentId: AgentId;
    taskRunId: string;
    generation: number;
    sandbox: CallerSandbox | null;
    cwd: string;
    checkoutRoot: string;
    id: string;
    command: string;
    timeoutMs: number;
    digest?: string;
    canDigest(): boolean;
    unconfirmed(): void;
  }): Promise<StreamedCheckResult> {
    this.flushReceipts();
    if (this.disposed || !this.rootDir) throw err("NOT_RUNNING", "check owner unavailable");
    if (this.hasPendingReceipts()) throw err("STORE_FAILED", "uncommitted tool receipts");
    const { agentId, taskRunId, generation, sandbox, cwd } = opts;
    if (this.checks.has(agentId)) throw err("CONFLICT", "another controller check is running");
    const operationId = randomUUID();
    const spec = this.jobSpec(sandbox, null, operationId, ["bash", "-c", opts.command], cwd, null, opts.timeoutMs);
    if (opts.onPassedEnv) spec.env = { ...spec.env, ...opts.onPassedEnv };
    const executor = this.executorFor(spec);
    const directory = mkdtempSync(join(this.rootDir, "gate-check-"));
    const logPath = join(directory, "output.log");
    const runner = new TaskRunner(opts.id, logPath, cwd, this.limits);
    const digest = opts.digest === undefined ? undefined : new DigestSession(opts.digest);
    const job: OwnedJob = { backend: sandbox ? "sandbox" : "host", operationId, agentId, tool: "gate-check", startedAt: new Date().toISOString(), done: false };
    const prefixes = { stdout: new CheckPrefix(), stderr: new CheckPrefix() };
    this.sharedIds.add(operationId);
    this.store.append("tool.intent", { operationId, agentId, taskRunId, generation, tool: job.tool, streamed: true,
      ...(digest ? { digest: digest.name } : {}) });
    let cancelled = false;
    const completion = runner.done.then(async evidence => {
      if (digest) {
        if (cancelled || this.disposed || this.hasPendingReceipts() || this.store.writeFailure() || !opts.canDigest()) digest.cancel();
        const view = spec.view && { ...spec.view, readOnlyRoots: [...(spec.view.readOnlyRoots ?? []), directory] };
        await digest.start(runner.endedCommand, { ...spec, view }, executor, opts.checkoutRoot,
          this.agentDir ?? join(homedir(), ".pi", "agent"), this.limits);
      }
      const uncertain = evidence.state === "uncertain" || digest?.uncertain;
      const status = uncertain ? "uncertain" : cancelled ? "cancelled" : evidence.state === "completed" ? "ok" : "error";
      const summary = runner.summary();
      const body = { operationId, status, ...summary, ...(digest ? { digest: { name: digest.name, status: digest.result!.status } } : {}) };
      try { this.store.append("tool.outcome", body); }
      catch (e) {
        this.retainReceipt(operationId, { ...body, phase: "gate-check-commit-failed" });
        throw e;
      } finally {
        if (uncertain) opts.unconfirmed();
      }
      const stderr = prefixes.stderr.text() || (opts.onPassedEnv ? evidence.error ?? "" : "");
      const output = prefixes.stdout.text() + (stderr ? `\n[stderr]\n${stderr}` : "");
      return {
        exitCode: evidence.exitCode, output: output.slice(0, CHECK_OUTPUT_CHARS), cancelled,
        streamed: {
          signal: evidence.signal, timedOut: evidence.timedOut, logPath, logCut: summary.logCut, sandbox: sandbox !== null,
          ...(digest ? { digest: digest.result! } : {}),
          ...(digest?.result?.status !== "ran" && (digest || sandbox) ? { tail: runner.endedCommand?.tail ?? "" } : {}),
        },
      };
    }).finally(() => this.checks.delete(agentId));
    this.checks.set(agentId, { job, cancel: async () => {
      if (!opts.onPassedEnv || !runner.evidence) {
        cancelled = true;
        opts.onCancel?.();
        digest?.cancel();
        runner.stop("terminate");
      }
      await completion;
    } });
    runner.start(executor, spec, (bytes, source) => prefixes[source].append(bytes));
    return completion;
  }

  /**
   * Controller-executed check against a paused candidate. Unlike model tool
   * calls this needs no shell grant: authority comes from the gate
   * controller. A sandboxed candidate is checked through a read-only view
   * (writableRoot null); a host-isolated one runs on the host, where nothing
   * stops a check from modifying sources.
   */
  async runControllerCheck(opts: {
    onPassedEnv?: Record<string, string>;
    onCancel?: () => void;
    unconfirmed?: () => void;
    agentId: AgentId;
    taskRunId: string | null;
    generation: number;
    sandbox: CallerSandbox | null;
    command: string;
    cwd: string;
    timeoutMs: number;
  }): Promise<ToolJobResult> {
    if (!opts.command) throw err("INVALID", "check command required");
    if (opts.command.length > 32 * 1024) throw err("PAYLOAD_TOO_LARGE", "check command exceeds 32KiB");
    this.flushReceipts();
    if (this.hasPendingReceipts()) {
      throw err("STORE_FAILED", "journal holds uncommitted fault receipts; explicit recovery required");
    }
    const operationId = randomUUID();
    const job: OwnedJob = { backend: opts.sandbox === null ? "host" : "sandbox", operationId, agentId: opts.agentId, tool: "gate-check", startedAt: new Date().toISOString(), done: false };
    const prepare = () => this.jobSpec(opts.sandbox, null, operationId, ["bash", "-c", opts.command], opts.cwd, null, opts.timeoutMs);
    // Resolution failure before a handover has an executor cannot leave an orphan.
    const prepared = opts.onPassedEnv ? prepare() : undefined;
    const stop = prepared ? Promise.withResolvers<boolean>() : undefined;
    let launched = false;
    if (prepared && stop) {
      prepared.env = { ...prepared.env, ...opts.onPassedEnv };
      prepared.confirmStop = { launched: () => { launched = true; } };
      job.stopEvidence = stop.promise;
      job.onCancel = opts.onCancel;
      job.unconfirmed = opts.unconfirmed;
    }
    this.jobs.set(operationId, job);
    this.sharedIds.add(operationId);
    this.store.append("tool.intent", {
      operationId,
      agentId: opts.agentId,
      taskRunId: opts.taskRunId,
      generation: opts.generation,
      tool: "gate-check",
      ...(opts.onPassedEnv ? { onPassed: true } : {}),
    });
    try {
      const spec = prepared ?? prepare();
      const result = await this.executorFor(spec).exec(spec);
      stop?.resolve(result.stopConfirmed === true);
      // Same atomic outcome ownership as execute(): a cancellation that
      // owned this job first (cancelled outcome already journaled) must
      // not be followed by an ordinary-confirmed second record. The late
      // result returns cancel-marked, never clean success.
      if (job.done) return { ...result, exitCode: -1, stderr: `${result.stderr}\n[cancelled]` };
      job.done = true;
      const uncertain = prepared && result.stopConfirmed !== true;
      if (uncertain) opts.unconfirmed?.();
      this.store.append("tool.outcome", { operationId, status: uncertain ? "uncertain" : result.exitCode === 0 ? "ok" : "error", exitCode: result.exitCode });
      return result;
    } catch (e) {
      // Single outcome ownership (same as execute()): a cancellation that
      // owned this job first already journaled its outcome; a late backend
      // rejection must never append a second record. The rejection still
      // propagates to the caller (never hidden for an uncancelled backend
      // failure). Behind a retired journal owner (disposal) the uncertain
      // receipt is retained instead of journaled out of order: it stays
      // visible via hasPendingReceipts until delivered, never dropped and
      // never a second ordinary-confirmed outcome.
      stop?.resolve(!launched);
      if (!job.done) {
        job.done = true;
        const error = (e as Error).message;
        const status = prepared && !launched ? "error" : "uncertain";
        if (!this.disposed) {
          this.store.append("tool.outcome", { operationId, status, error });
        } else {
          this.retainReceipt(operationId, { phase: "gate-check-commit-failed", operationId, status, error });
        }
        if (prepared && launched) {
          opts.unconfirmed?.();
          return { operationId, stopConfirmed: false, exitCode: null, signal: null, stdout: "", stderr: error, timedOut: false, truncated: false };
        }
      }
      throw e;
    }
  }

  /** Quiescence gate for parking: no unfinished owned jobs. */
  assertQuiescent(agentId: AgentId): void {
    const active = this.activeJobs(agentId);
    if (active.length > 0) {
      throw err("CONFLICT", `cannot park: ${active.length} owned tool job(s) still active`, { ops: active.map((j) => j.operationId) });
    }
  }

  async execute(caller: BrokerCaller, request: ToolRequest, trackAccess = false): Promise<ToolJobResult> {
    this.flushReceipts();
    // Fail-closed authority: a retained commit fault means the journal may
    // be unable to record this effect — refuse the new admission visibly
    // instead of running healthy-continuation work on uncertain commit.
    if (this.hasPendingReceipts()) {
      throw err("STORE_FAILED", "journal holds uncommitted fault receipts; explicit recovery required");
    }
    const auth = authorizeTool(caller.grants, request.tool);
    if (!auth.ok) throw auth.error;
    // Validate after normalization: what is checked is exactly what runs.
    const args = validateToolArgs(request.tool, normalizeArgs(request.args));
    const operationId = request.operationId ?? randomUUID();

    if (this.jobs.has(operationId) || this.sharedIds.has(operationId)) {
      throw err("DUPLICATE_REQUEST", `tool operation ${operationId} already recorded`);
    }
    // Generation fencing: a stale generation cannot start new side effects.
    if (caller.generation === null || caller.generation === undefined) {
      throw err("STALE_GENERATION", "caller has no admitted generation");
    }

    const job: OwnedJob = { backend: caller.sandbox === null ? "host" : "sandbox", operationId, agentId: caller.agentId, tool: request.tool, startedAt: new Date().toISOString(), done: false };
    this.jobs.set(operationId, job);
    this.sharedIds.add(operationId);
    this.store.append("tool.intent", {
      operationId,
      agentId: caller.agentId,
      taskRunId: caller.taskRunId,
      generation: caller.generation,
      tool: request.tool,
      ...(caller.reviewCopy ? { reviewCopy: true } : {}),
      parentOperationId: request.parentOperationId ?? null,
    });
    // Invocation-specific cancellation (existing per-operation executor
    // mechanism, single job only — never agent-wide): aborting the
    // request signal reaps just this backend job. Ownership linearizes
    // BEFORE awaiting the backend, so a concurrent bulk cancel (which
    // snapshots only unfinished jobs and re-checks below) can never append
    // a second outcome for one operation. The in-flight run below then
    // takes the already-implemented job.done branch, and the caller sees an
    // observable cancel error.
    const cancelThis = async (reason: string): Promise<void> => {
      if (job.done) return;
      job.done = true;
      // A confirmed cancel requires the backend cancel to be issued without
      // error. An ignoring backend (no cancel hook at all) or a throwing
      // one leaves the effect unconfirmed: uncertain, never known-cancelled.
      let confirmed = this.executors[job.backend].cancel !== undefined;
      if (this.executors.sandbox.cancel !== undefined || this.executors.host.cancel !== undefined) {
        try {
          await this.executors.sandbox.cancel?.(operationId);
          await this.executors.host.cancel?.(operationId);
        } catch {
          confirmed = false;
        }
      }
      // Fenced on disposal/transfer: a detached late path must never append
      // behind a new owner (stale seq rewinds the manifest on reopen).
      if (this.disposed) return;
      this.store.append("tool.outcome", {
        operationId,
        status: confirmed ? "cancelled" : "uncertain",
        error: reason,
      });
    };
    const signal = request.signal;
    if (signal?.aborted === true) {
      await cancelThis("invocation aborted before start");
      throw err("NOT_RUNNING", `tool ${request.tool} invocation aborted`);
    }
    const onAbort = (): void => {
      // Never a blind rejection: a commit-ordering append fault inside the
      // detached cancellation is retained (never swallowed) and flushed
      // through the project journal path on the next store interaction,
      // instead of crashing the root or losing the valid cancelled state.
      void cancelThis("invocation aborted").catch((e: unknown) => {
        this.retainReceipt(operationId, {
          phase: "broker-cancel-commit-failed",
          operationId,
          error: String((e as Error)?.message ?? e).slice(0, 500),
        });
      });
    };
    signal?.addEventListener("abort", onAbort, { once: true });

    try {
      const result = await this.runTool(caller, operationId, request.tool, args, trackAccess);
      // A cancelled job's outcome was recorded at cancellation; its partial
      // effects stay uncertain whatever the killed process reported. The
      // exit code is forced non-success: a cooperative backend reporting 0
      // after cancellation must never read as clean success downstream
      // (every isError derivation keys off nonzero exit).
      if (job.done) return { ...result, exitCode: -1, stderr: `${result.stderr}\n[cancelled]` };
      job.done = true;
      this.store.append("tool.outcome", {
        operationId,
        status: result.exitCode === 0 && !result.timedOut ? "ok" : "error",
        exitCode: result.exitCode,
        timedOut: result.timedOut,
        truncated: result.truncated,
        stdoutBytes: Buffer.byteLength(result.stdout, "utf8"),
        stderrBytes: Buffer.byteLength(result.stderr, "utf8"),
        preview: result.stdout.slice(0, 2000),
      });
      return result;
    } catch (e) {
      if (!job.done) {
        job.done = true;
        this.store.append("tool.outcome", { operationId, status: "uncertain", error: (e as Error).message });
      }
      throw e;
    } finally {
      signal?.removeEventListener("abort", onAbort);
    }
  }

  async readWorkspace(caller: Pick<BrokerCaller, "agentId" | "sandbox" | "writableRoot" | "workdir">, corridor: WorkspaceCorridor, groups: readonly WorkspaceFileGroup[], signal?: AbortSignal): Promise<ContextFile[]> {
    signal?.throwIfAborted();
    if (this.disposed) throw err("NOT_RUNNING", "Workspace resource lookup cannot start after shutdown");
    if (!Array.isArray(groups)) throw err("INVALID", "Invalid workspace read groups");
    if (!groups.length) return [];
    if (corridor.kind === "checkout" && caller.sandbox) {
      const dirs = checkoutDirectories(corridor.root, caller.workdir);
      const ancestors: WorkspaceAncestor[] = [], top = dirs[0]!;
      const requested = new Set(groups.map(g => g.directory));
      const roots = [...caller.sandbox.readRoots, ...(caller.sandbox.readOnlyRoots ?? []), caller.sandbox.tmpDir];
      if (caller.writableRoot) roots.push(caller.writableRoot);
      const mounts = [...new Set(roots)].flatMap(view => {
        try { return [{ view, source: realpathSync.native(view) }]; } catch { return []; }
      });
      for (const dir of dirs.filter(d => requested.has(d))) {
        const paths = mounts.filter(m => pathWithin(dir, m.source)).map(m => ({
          path: join(m.view, relative(m.source, dir)),
          scope: pathWithin(top, m.source) ? join(m.view, relative(m.source, top)) : m.view,
        }));
        ancestors.push({ identity: directoryIdentity(dir), paths });
      }
      corridor = { ...corridor, ancestors };
    }
    const script = readFileSync(new URL("../../child-context/workspace-reader.cjs", import.meta.url), "utf8");
    const stdin = JSON.stringify({ groups, workdir: caller.workdir, corridor, limit: MAX_INSTRUCTION_BYTES } satisfies WorkspaceReaderInput);
    if (Buffer.byteLength(stdin) > TOOL_MAX_OUTPUT) throw err("PAYLOAD_TOO_LARGE", "Workspace read request exceeds limit");
    const spec = this.jobSpec(caller.sandbox, caller.writableRoot, randomUUID(), [process.execPath, "--input-type=commonjs", "-e", script], caller.workdir, stdin, TOOL_TIMEOUT_MS);
    const executor = this.executorFor(spec);
    if (!executor.cancel) throw err("INVALID", "Workspace read requires a cancellable executor");
    const running = executor.exec(spec);
    let cancelling: Promise<void> | null = null;
    const cancel = (): Promise<void> => cancelling ??= (async () => {
      await executor.cancel!(spec.operationId);
      await running.catch(() => {});
    })();
    const onAbort = () => { void cancel().catch(() => {}); };
    const job: OwnedJob = { backend: spec.view === null ? "host" : "sandbox", operationId: spec.operationId, agentId: caller.agentId, tool: "workspace-read", done: false, startedAt: new Date().toISOString() };
    this.workspaceReads.set(spec.operationId, { job, cancel });
    signal?.addEventListener("abort", onAbort, { once: true });
    let result: ToolJobResult;
    try {
      result = await running;
      if (cancelling !== null) { await cancelling; throw err("NOT_RUNNING", "Workspace read cancelled"); }
    } finally {
      this.workspaceReads.delete(spec.operationId);
      signal?.removeEventListener("abort", onAbort);
    }
    if (result.exitCode !== 0 || result.timedOut || result.truncated) throw err("INVALID", "Workspace read failed: files unavailable, changed or exceed limits");
    return parseInstructionSet({ contextFiles: JSON.parse(result.stdout), skills: [] }).contextFiles;
  }

  private async runTool(caller: BrokerCaller, operationId: string, tool: string, args: Record<string, unknown>, trackAccess: boolean): Promise<ToolJobResult> {
    let spec: ToolJobSpec;
    switch (tool) {
      case "read":
      case "grep":
      case "find":
      case "ls":
        spec = this.jobSpec(this.taskView(caller), caller.writableRoot, operationId, [process.execPath, "-e", TOOL_SCRIPTS[tool]!], caller.workdir, JSON.stringify(args), TOOL_TIMEOUT_MS);
        break;
      case "write":
      case "edit":
        if (!caller.writableRoot) throw err("POLICY_DENIED", `${tool} requires a writer workspace`);
        spec = this.jobSpec(this.taskView(caller), caller.writableRoot, operationId, caller.reviewCopy
          ? [process.execPath, "-e", REVIEW_FILE_SCRIPTS[tool], caller.writableRoot, tool]
          : [process.execPath, "-e", TOOL_SCRIPTS[tool]!], caller.workdir, JSON.stringify(args), TOOL_TIMEOUT_MS);
        break;
      case "bash":
        if (!caller.grants.shell) throw err("POLICY_DENIED", "shell authority not granted");
        spec = this.jobSpec(this.taskView(caller), caller.writableRoot, operationId, ["bash", "-c", args["command"] as string], caller.workdir, null, bashTimeoutMs(args));
        break;
      default:
        throw err("POLICY_DENIED", `no implementation for tool ${tool}`);
    }
    if (caller.reviewCopy && spec.view === null) {
      // A host GIT_DIR, GIT_INDEX_FILE or inherited filter configuration must not retarget this checkout.
      spec.env = { ...Object.fromEntries(Object.entries(spec.env).filter(([key]) => !key.startsWith("GIT_"))), GIT_CONFIG_GLOBAL: "/dev/null", GIT_CONFIG_NOSYSTEM: "1" };
    }
    if (trackAccess && tool !== "bash") { spec.trackAccess = true; spec.argv.push("track-access"); }
    return this.executorFor(spec).exec(spec);
  }

  private executorFor(spec: ToolJobSpec): ToolExecutor {
    return spec.view === null ? this.executors.host : this.executors.sandbox;
  }

  private jobSpec(sandbox: CallerSandbox | null, writableRoot: string | null, operationId: string, argv: string[], cwd: string, stdin: string | null, timeoutMs: number): ToolJobSpec {
    if (sandbox === null) {
      return {
        operationId,
        argv: [resolveExe(argv[0] ?? "", this.hostEnv["PATH"] ?? ""), ...argv.slice(1)],
        cwd,
        env: this.hostEnv,
        stdin,
        timeoutMs,
        maxOutputBytes: TOOL_MAX_OUTPUT,
        view: null,
      };
    }
    // Supervisor PATH first (explicit), then the host process PATH so Nix
    // profile closures resolve; the sandbox environment stays allowlisted.
    const pathEnv = [this.sandboxEnv["PATH"], this.hostEnv["PATH"]].filter((p): p is string => !!p).join(":");
    const view: SandboxView = {
      readRoots: sandbox.readRoots,
      writableRoot,
      tmpDir: sandbox.tmpDir,
      hidePaths: sandbox.hidePaths,
      // Present only when the supervisor supplies storage namespaces, so
      // views without them stay byte-identical to the legacy shape.
      ...(sandbox.storageRoots !== undefined ? { storageRoots: sandbox.storageRoots } : {}),
      // Present only for reviewer/check exceptions; same legacy-shape rule.
      ...(sandbox.readOnlyRoots !== undefined ? { readOnlyRoots: sandbox.readOnlyRoots } : {}),
      runtimeRoots: this.runtimeRoots,
      network: false,
    };
    return {
      operationId,
      argv: [resolveExe(argv[0] ?? "", pathEnv), ...argv.slice(1)],
      cwd,
      env: { ...this.sandboxEnv, HOME: sandbox.tmpDir, TMPDIR: sandbox.tmpDir },
      stdin,
      timeoutMs,
      maxOutputBytes: TOOL_MAX_OUTPUT,
      view,
    };
  }
}

export function normalizeArgs(args: Record<string, unknown>): Record<string, unknown> {
  return JSON.parse(JSON.stringify(args ?? {})) as Record<string, unknown>;
}

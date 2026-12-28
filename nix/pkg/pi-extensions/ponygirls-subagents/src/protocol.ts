import type { ReviewPin } from "./review-session.ts";
import { parseBackendWorker, type BackendWorkerDescriptor } from "./backend-contract.ts";
/**
 * ponygirls-subagents — private supervisor/worker IPC protocol.
 *
 * Versioned discriminated union with runtime validation. Every envelope is
 * checked against the authenticated channel binding (rootEpoch, agentId,
 * workerInstanceId), never against model-supplied fields alone. Unknown
 * operations, malformed fields, wrong ownership, stale instance/epoch/
 * execution IDs, and oversized payloads are rejected before performing work.
 *
 * Transport: Node fork() with one IPC channel; stdout/stderr are bounded
 * diagnostics only. task text travels in structured messages, never argv.
 */

import { err, type ErrorCode } from "./errors.ts";
import type { Api, CacheRetention, Model } from "@earendil-works/pi-ai";
import { parseParentModel, type ProviderRequestAuth } from "./parent-models.ts";
import type { ReplaySection } from "../../child-context/contract.ts";
import { parseInstructionSet } from "./instructions.ts";
import { MAX_TOOL_SET_DESCRIPTION_CHARS, RESULT_TEXT_HARD_MAX, RESULT_TEXT_MAX } from "./tools.ts";
import { ISOLATION_LEVELS, PROTOCOL_VERSION, type InstructionSet, type Isolation } from "./types.ts";

export const MAX_PAYLOAD_BYTES = 256 * 1024;
export const MAX_TEXT_BYTES = 64 * 1024;

export type EnvelopeType = "request" | "response" | "event";

/** Supervisor -> worker operations. */
export type SupervisorOperation =
  | "initialize"
  | "deliver"
  | "interrupt"
  | "dispose"
  | "checkpoint"
  | "find_entry";

/** Worker -> supervisor operations. */
export type WorkerOperation =
  | "ready"
  | "event"
  | "tool.execute"
  | "tool.prepare"
  | "tool.ticket-release"
  | "provider.admission"
  | "provider.backend";

const SUPERVISOR_OPS: ReadonlySet<string> = new Set<SupervisorOperation>([
  "initialize",
  "deliver",
  "interrupt",
  "dispose",
  "checkpoint",
  "find_entry",
]);

const WORKER_OPS: ReadonlySet<string> = new Set<WorkerOperation>([
  "ready",
  "event",
  "tool.execute",
  "tool.prepare",
  "tool.ticket-release",
  "provider.admission",
  "provider.backend",
]);

export interface IpcEnvelope {
  protocolVersion: number;
  rootEpoch: string;
  agentId: string;
  workerInstanceId: string;
  requestId: string | null;
  /** Monotonic sequence within the sending worker instance. */
  seq: number | null;
  type: EnvelopeType;
  operation: string;
  taskRunId: string | null;
  executionGeneration: number | null;
  payload: unknown;
}

/** Authenticated channel binding assigned at launch/reload. */
export interface ChannelBinding {
  rootEpoch: string;
  agentId: string;
  workerInstanceId: string;
  /** Highest worker seq observed; stale/duplicate worker events rejected. */
  lastWorkerSeq: number;
  /** Highest execution generation admitted for this worker. */
  admittedGeneration: number;
}

export function bindChannel(rootEpoch: string, agentId: string, workerInstanceId: string): ChannelBinding {
  return { rootEpoch, agentId, workerInstanceId, lastWorkerSeq: -1, admittedGeneration: 0 };
}

export function isNonEmptyString(v: unknown): v is string {
  return typeof v === "string" && v.length > 0;
}

function utf8Length(v: unknown): number {
  try {
    return Buffer.byteLength(typeof v === "string" ? v : JSON.stringify(v), "utf8");
  } catch {
    return Number.MAX_SAFE_INTEGER;
  }
}

export interface ValidationOk {
  ok: true;
  envelope: IpcEnvelope;
}
export interface ValidationFail {
  ok: false;
  code: ErrorCode;
  message: string;
}

/**
 * Validate a raw IPC frame. Direction selects which operation set is legal.
 * Binding checks ownership/fencing; generation checks apply to run/deliver.
 */
export function validateEnvelope(
  raw: unknown,
  binding: ChannelBinding,
  direction: "to-worker" | "from-worker",
): ValidationOk | ValidationFail {
  if (typeof raw !== "object" || raw === null) {
    return { ok: false, code: "INVALID", message: "envelope must be an object" };
  }
  const e = raw as Record<string, unknown>;
  if (e["protocolVersion"] !== PROTOCOL_VERSION) {
    return {
      ok: false,
      code: "PROTOCOL_VERSION_MISMATCH",
      message: `protocolVersion must be ${PROTOCOL_VERSION}`,
    };
  }
  for (const field of ["rootEpoch", "agentId", "workerInstanceId"] as const) {
    if (!isNonEmptyString(e[field])) {
      return { ok: false, code: "INVALID", message: `envelope.${field} must be a nonempty string` };
    }
  }
  if (e["rootEpoch"] !== binding.rootEpoch) {
    return { ok: false, code: "STALE_EPOCH", message: "root epoch mismatch" };
  }
  if (e["agentId"] !== binding.agentId) {
    return { ok: false, code: "FORGED_AUTHOR", message: "agent identity mismatch" };
  }
  if (e["workerInstanceId"] !== binding.workerInstanceId) {
    return { ok: false, code: "STALE_INSTANCE", message: "worker instance mismatch" };
  }
  if (typeof e["operation"] !== "string" || e["operation"].length === 0) {
    return { ok: false, code: "UNKNOWN_OPERATION", message: "missing operation" };
  }
  const allowed = direction === "to-worker" ? SUPERVISOR_OPS : WORKER_OPS;
  const operation = e["operation"];
  // Supervisor answers to worker RPCs (tool execute/prepare, provider
  // admission) travel as responses; ticket-release is one-way and needs no
  // answer.
  const isToolAnswer = direction === "to-worker" && e["type"] === "response" && (operation === "tool.execute" || operation === "tool.prepare" || operation === "provider.admission" || operation === "provider.backend");
  if (typeof operation !== "string" || (!allowed.has(operation) && !isToolAnswer)) {
    return { ok: false, code: "UNKNOWN_OPERATION", message: `unknown operation ${String(e["operation"])}` };
  }
  if (e["type"] !== "request" && e["type"] !== "response" && e["type"] !== "event") {
    return { ok: false, code: "INVALID", message: "envelope.type must be request/response/event" };
  }
  if (e["requestId"] !== null && e["requestId"] !== undefined && typeof e["requestId"] !== "string") {
    return { ok: false, code: "INVALID", message: "requestId must be string or null" };
  }
  if (e["seq"] !== null && e["seq"] !== undefined && (!Number.isInteger(e["seq"]) || (e["seq"] as number) < 0)) {
    return { ok: false, code: "INVALID", message: "seq must be a nonneg integer or null" };
  }
  if (
    e["executionGeneration"] !== null &&
    e["executionGeneration"] !== undefined &&
    (!Number.isInteger(e["executionGeneration"]) || (e["executionGeneration"] as number) < 0)
  ) {
    return { ok: false, code: "INVALID", message: "executionGeneration must be a nonneg integer or null" };
  }
  if (utf8Length(e["payload"]) > MAX_PAYLOAD_BYTES) {
    return { ok: false, code: "PAYLOAD_TOO_LARGE", message: "payload exceeds 256KiB" };
  }
  return {
    ok: true,
    envelope: {
      protocolVersion: PROTOCOL_VERSION,
      rootEpoch: e["rootEpoch"] as string,
      agentId: e["agentId"] as string,
      workerInstanceId: e["workerInstanceId"] as string,
      requestId: (e["requestId"] as string | null | undefined) ?? null,
      seq: (e["seq"] as number | null | undefined) ?? null,
      type: e["type"] as EnvelopeType,
      operation: e["operation"] as string,
      taskRunId: (e["taskRunId"] as string | null | undefined) ?? null,
      executionGeneration: (e["executionGeneration"] as number | null | undefined) ?? null,
      payload: e["payload"] ?? null,
    },
  };
}

/** The line a worker puts before an agent's first task text (identifies agent and task run to the model). */
export function taskHeader(agentId: string, taskRunId: string): string {
  return `[subagent ${agentId} task ${taskRunId}]\n`;
}

/** Matches taskHeader() at the start of a prompt. */
export const TASK_HEADER_PATTERN = /^\[subagent \S+ task \S+\]\n/;

/** Preserved external tool definition (actual parent schema/description). */
export interface ExternalToolDefinition {
  name: string;
  description: string;
  parameters: unknown;
  /** Serializable parent output schema (structured results); absent when none. */
  outputSchema?: unknown;
}

/**
 * Narrow worker -> supervisor provider-admission query (one NEW provider
 * request). Public, channel-owned, fenced by envelope ids; carries the
 * operative selected original model identity and SDK request reason. Never
 * a generic capability: only an admitted parent-registered model can receive
 * private request authentication alongside permission.
 */
export interface ProviderAdmissionPayload {
  /** SDK request reason (user/continuation/retry/direct). */
  reason: string;
  /** Operative selected original physical model identity. */
  provider: string;
  modelId: string;
  thinkingLevel: string;
  /** Present only for ordinary session requests; null asks for the governing preference, not an explicit option. */
  cacheRetention?: CacheRetention | null;
}

export function isCacheRetention(value: unknown): value is CacheRetention {
  return value === "short" || value === "long" || value === "none";
}

/** Supervisor answer to a `provider.admission` request; never a journal/tool result. */
export interface ProviderAdmissionResponse {
  ok: boolean;
  auth?: ProviderRequestAuth;
  retainedFragments?: RetainedFragment[];
  cacheRetention?: CacheRetention;
  /** Visible denial code on ok:false (hold/fence errors). */
  code?: string;
  /** Visible denial message on ok:false. */
  error?: string;
}

/** The thinking levels Pi accepts for compaction summary requests. */
const COMPACTION_THINKING_LEVELS = ["off", "minimal", "low", "medium", "high", "xhigh", "max"] as const;
export type CompactionThinkingLevel = (typeof COMPACTION_THINKING_LEVELS)[number];

/**
 * What a worker is given of the parent's compaction settings (resolved for the worker's model at
 * each launch): the `settings.json` block as Pi resolves it, without `enabled`, and the defaults
 * file's threshold for the model id. The worker hands them to Pi through a `compaction_settings`
 * handler; a field that is absent stays as the worker's own settings have it.
 */
export interface WorkerCompaction {
  reserveTokens: number;
  keepRecentTokens: number;
  /** Present only when the parent's settings.json sets it. */
  summaryTokens?: number;
  /** Present only when the parent's settings.json sets it. */
  thinkingLevel?: CompactionThinkingLevel;
  /** Context size at which to compact; the worker turns it into a reserve where its model's window holds it. */
  compactAtTokens?: number;
}

const WORKER_COMPACTION_FIELDS: readonly string[] = ["reserveTokens", "keepRecentTokens", "summaryTokens", "thinkingLevel", "compactAtTokens"];

/** Strict check of the `compaction` field: exactly the known keys, each with a value Pi can take. */
export function parseWorkerCompaction(raw: unknown): WorkerCompaction {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw err("INVALID", "initialize.compaction must be an object");
  const value = raw as Record<string, unknown>;
  for (const key of Object.keys(value)) {
    if (!WORKER_COMPACTION_FIELDS.includes(key)) throw err("INVALID", `initialize.compaction has an unknown field: ${key}`);
  }
  const tokens = (field: string): boolean => typeof value[field] === "number" && Number.isSafeInteger(value[field]) && (value[field] as number) >= 0;
  for (const field of ["reserveTokens", "keepRecentTokens"]) {
    if (!tokens(field)) throw err("INVALID", `initialize.compaction.${field} must be a non-negative safe integer`);
  }
  if (value["summaryTokens"] !== undefined && !tokens("summaryTokens")) throw err("INVALID", "initialize.compaction.summaryTokens must be a non-negative safe integer");
  if (value["thinkingLevel"] !== undefined && !COMPACTION_THINKING_LEVELS.some((level) => level === value["thinkingLevel"])) {
    throw err("INVALID", `initialize.compaction.thinkingLevel must be one of ${COMPACTION_THINKING_LEVELS.join(", ")}`);
  }
  if (value["compactAtTokens"] !== undefined && (!tokens("compactAtTokens") || value["compactAtTokens"] === 0)) {
    throw err("INVALID", "initialize.compaction.compactAtTokens must be a positive safe integer");
  }
  return value as unknown as WorkerCompaction;
}

/** Strict check of the `projectTrusted` field: a boolean; nothing else is read as a decision. */
export function parseProjectTrusted(raw: unknown): boolean {
  if (typeof raw !== "boolean") throw err("INVALID", "initialize.projectTrusted must be a boolean");
  return raw;
}

export interface RetainedFragment extends ReplaySection {
  readonly revision: number;
  readonly toolCallId: string;
  readonly offset: number;
  readonly text: string;
}

export function parseReplaySection(raw: unknown): ReplaySection {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) throw err("INVALID", "Invalid child context replay section");
  const { section, separator } = raw as Partial<ReplaySection>;
  if (typeof section !== "string" || !/^[A-Za-z][A-Za-z0-9._-]{0,63}$/.test(section) || typeof separator !== "string") throw err("INVALID", "Invalid child context replay section");
  return { section, separator };
}

export function parseRetainedFragments(value: unknown): RetainedFragment[] {
  if (!Array.isArray(value) || utf8Length({ ok: true, retainedFragments: value }) > MAX_PAYLOAD_BYTES) throw err("INVALID", "Invalid retained context fragments");
  return value.map((f: Partial<RetainedFragment> | null) => {
    if (!f || !isNonEmptyString(f.text) || !isNonEmptyString(f.toolCallId) || typeof f.revision !== "number" || !Number.isSafeInteger(f.revision) || f.revision < 1 ||
        typeof f.offset !== "number" || !Number.isSafeInteger(f.offset) || f.offset < 0) throw err("INVALID", "Invalid retained context origin");
    return { text: f.text, offset: f.offset, toolCallId: f.toolCallId, revision: f.revision, ...parseReplaySection(f) };
  });
}

/** Initialize payload (supervisor -> worker). */
export interface InitializePayload {
  /** First task to prompt, or null to load the session without inference. */
  taskText: string | null;
  /** Optional presentation labels for the initial prompt only. Never used as channel or generation identity. */
  promptIds?: { agentId: string; taskRunId: string };
  profile: "reader" | "writer";
  /**
   * The agent's isolation (its record's grants.isolation), which decides whether the supervisor runs its tool jobs
   * in the sandbox view or on the host: the worker describes the file and shell tools to its model accordingly.
   * Omitted is as "none", the description that promises neither a boundary nor a directory of the agent's own.
   */
  isolation?: Isolation;
  instructionHash: string;
  verifyInstalledInstructions?: boolean;
  /** Skills and context files the child's session lists (its loader discovers none). */
  instructions: InstructionSet;
  model: { provider: string; id: string; thinkingLevel: string };
  /** Public selected model metadata from the parent registry, without headers/credentials. */
  providerModel?: Model<Api>;
  providerBackend?: BackendWorkerDescriptor;
  taskRunId: string;
  executionGeneration: number;
  workdir: string;
  readRoots: string[];
  writable: boolean;
  /** Exact tool allowlist the worker registers (the supervisor re-checks every call). */
  tools: string[];
  /** Characters of final text the worker hands over per generation; omitted: RESULT_TEXT_MAX. */
  resultLimit?: number;
  /** Preserved schemas for external proxies (subset of tools; empty when none). */
  externalTools?: ExternalToolDefinition[];
  toolSetsDescription?: string;
  retainReview?: true;
  /**
   * Native-session restore: the supervisor wrote validated checkpoint bytes
   * to sessionFile before launch (single owner: no worker was running).
   * The worker opens it and selects leafEntryId through the native
   * branch API. Retained reviewers instead reopen their pinned file at its leaf.
   */
  restore?: { sessionFile: string; leafEntryId: string | null; reviewPin?: ReviewPin } | null;
  /** The parent's compaction settings for this worker's model; omitted: the worker's own settings decide. */
  compaction?: WorkerCompaction;
  /**
   * Whether the governing session trusts its project. Only `true` lets the worker's Pi read the
   * project settings file of its working directory; omitted is as `false`.
   */
  projectTrusted?: boolean;
}

export interface InitializeResponse {
  contextWindow?: number;
  installedInstructionHash?: string;
  ok?: boolean;
  sessionId?: string;
  sessionFile?: string | null;
  thinkingLevel?: unknown;
  message?: string;
}

export function validateInitializePayload(raw: unknown): { ok: true; value: InitializePayload } | { ok: false; error: ReturnType<typeof err> } {
  if (typeof raw !== "object" || raw === null) {
    return { ok: false, error: err("INVALID", "initialize payload must be an object") };
  }
  const p = raw as Record<string, unknown>;
  if (p["taskText"] !== null && (typeof p["taskText"] !== "string" || p["taskText"].length === 0)) {
    return { ok: false, error: err("INVALID", "initialize.taskText must be nonempty or null") };
  }
  if (typeof p["taskText"] === "string" && Buffer.byteLength(p["taskText"], "utf8") > MAX_TEXT_BYTES) {
    return { ok: false, error: err("PAYLOAD_TOO_LARGE", "initialize.taskText exceeds 64KiB") };
  }
  if (p["promptIds"] !== undefined) {
    const labels = p["promptIds"] as Record<string, unknown> | null;
    if (![labels?.agentId, labels?.taskRunId].every(id => typeof id === "string" && /^[1-9]\d*$/.test(id))) {
      return { ok: false, error: err("INVALID", "initialize.promptIds must contain decimal agent and task-run IDs") };
    }
  }
  if (!Array.isArray(p["tools"]) || !(p["tools"] as unknown[]).every(isNonEmptyString)) {
    return { ok: false, error: err("INVALID", "initialize.tools must be an array of tool names") };
  }
  if (p["toolSetsDescription"] !== undefined && (!isNonEmptyString(p["toolSetsDescription"]) || p["toolSetsDescription"].length > MAX_TOOL_SET_DESCRIPTION_CHARS)) {
    return { ok: false, error: err("INVALID", "invalid initialize.toolSetsDescription") };
  }
  if (p["externalTools"] !== undefined && p["externalTools"] !== null) {
    if (!Array.isArray(p["externalTools"])) {
      return { ok: false, error: err("INVALID", "initialize.externalTools must be an array") };
    }
    const seen = new Set<string>();
    for (const entry of p["externalTools"] as unknown[]) {
      if (typeof entry !== "object" || entry === null) {
        return { ok: false, error: err("INVALID", "initialize.externalTools entries must be objects") };
      }
      const rec = entry as Record<string, unknown>;
      if (!isNonEmptyString(rec["name"]) || typeof rec["description"] !== "string" || typeof rec["parameters"] !== "object" || rec["parameters"] === null) {
        return { ok: false, error: err("INVALID", "initialize.externalTools entries need name/description/parameters") };
      }
      if (rec["outputSchema"] !== undefined && (typeof rec["outputSchema"] !== "object" || rec["outputSchema"] === null)) {
        return { ok: false, error: err("INVALID", "initialize.externalTools outputSchema must be an object when present") };
      }
      try {
        if (rec["outputSchema"] !== undefined && Buffer.byteLength(JSON.stringify(rec["outputSchema"]), "utf8") > 32 * 1024) {
          return { ok: false, error: err("PAYLOAD_TOO_LARGE", `external tool ${rec["name"] as string} outputSchema exceeds 32KiB`) };
        }
      } catch {
        return { ok: false, error: err("INVALID", `external tool ${rec["name"] as string} outputSchema not serializable`) };
      }
      const name = rec["name"] as string;
      if (seen.has(name)) {
        return { ok: false, error: err("INVALID", `duplicate external tool ${name}`) };
      }
      seen.add(name);
      if (!(p["tools"] as string[]).includes(name)) {
        return { ok: false, error: err("INVALID", `external tool ${name} missing from initialize.tools`) };
      }
      try {
        if (Buffer.byteLength(JSON.stringify(rec["parameters"]), "utf8") > 64 * 1024) {
          return { ok: false, error: err("PAYLOAD_TOO_LARGE", `external tool ${name} schema exceeds 64KiB`) };
        }
      } catch {
        return { ok: false, error: err("INVALID", `external tool ${name} schema not serializable`) };
      }
    }
  }
  if (p["profile"] !== "reader" && p["profile"] !== "writer") {
    return { ok: false, error: err("INVALID", "initialize.profile must be reader/writer") };
  }
  if (p["isolation"] !== undefined && !(ISOLATION_LEVELS as readonly unknown[]).includes(p["isolation"])) {
    return { ok: false, error: err("INVALID", "initialize.isolation must be none/worktree/sandbox") };
  }
  const model = p["model"] as Record<string, unknown> | undefined;
  if (!model || !isNonEmptyString(model["provider"]) || !isNonEmptyString(model["id"])) {
    return { ok: false, error: err("INVALID", "initialize.model must carry provider/id") };
  }
  if (p["providerBackend"] !== undefined) {
    try { parseBackendWorker(p["providerBackend"]); }
    catch (error) { return { ok: false, error: err("INVALID", (error as Error).message) }; }
    if (p["providerModel"] !== undefined) return { ok: false, error: err("INVALID", "backend and stock model descriptors are mutually exclusive") };
  }
  if (p["providerModel"] !== undefined) {
    try {
      parseParentModel(p["providerModel"], { provider: model["provider"] as string, id: model["id"] as string });
    } catch (e) {
      return { ok: false, error: e as ReturnType<typeof err> };
    }
  }
  if (!isNonEmptyString(p["taskRunId"])) {
    return { ok: false, error: err("INVALID", "initialize.taskRunId required") };
  }
  if (!Number.isInteger(p["executionGeneration"])) {
    return { ok: false, error: err("INVALID", "initialize.executionGeneration required") };
  }
  if (p["verifyInstalledInstructions"] !== undefined && typeof p["verifyInstalledInstructions"] !== "boolean") {
    return { ok: false, error: err("INVALID", "initialize.verifyInstalledInstructions must be boolean") };
  }
  const resultLimit = p["resultLimit"];
  if (resultLimit !== undefined && (!Number.isInteger(resultLimit) || (resultLimit as number) < RESULT_TEXT_MAX || (resultLimit as number) > RESULT_TEXT_HARD_MAX)) {
    return { ok: false, error: err("INVALID", `initialize.resultLimit must be an integer from ${RESULT_TEXT_MAX} to ${RESULT_TEXT_HARD_MAX}`) };
  }
  try {
    parseInstructionSet(p["instructions"]);
  } catch (e) {
    return { ok: false, error: err("INVALID", `initialize.instructions: ${(e as Error).message}`) };
  }
  if (p["compaction"] !== undefined) {
    try {
      parseWorkerCompaction(p["compaction"]);
    } catch (e) {
      return { ok: false, error: e as ReturnType<typeof err> };
    }
  }
  if (p["projectTrusted"] !== undefined) {
    try {
      parseProjectTrusted(p["projectTrusted"]);
    } catch (e) {
      return { ok: false, error: e as ReturnType<typeof err> };
    }
  }
  return { ok: true, value: p as unknown as InitializePayload };
}

/** Worker lifecycle event kinds (worker -> supervisor `event` op). */
export type WorkerEventKind =
  | "started"
  | "settled"
  | "tool_start"
  | "tool_end"
  | "preview"
  | "usage_late"
  | "context_accepted";

export interface WorkerEvent {
  kind: WorkerEventKind;
  taskRunId: string | null;
  executionGeneration: number | null;
  detail: Record<string, unknown>;
}

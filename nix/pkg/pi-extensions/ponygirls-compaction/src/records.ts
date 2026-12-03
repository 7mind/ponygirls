/**
 * Attempt records and the statistics computed from a branch.
 *
 * One custom session entry per compaction attempt the extension sees, written when the attempt
 * ends. A record holds numbers, names and an error text: no summary text and nothing of the
 * conversation. Compactions made before the extension was loaded are read from Pi's own
 * `compaction` entries, which hold no trigger, no duration and no failed attempts.
 */
import { formatFileOperations, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { isThinkingLevel, type ThinkingLevel } from "./values.ts";

export const ATTEMPT_TYPE = "ponygirls.compaction.attempt";
export const ERROR_TEXT_LIMIT = 300;

export type Trigger = "manual" | "threshold" | "overflow";
export type Outcome = "ok" | "failed" | "aborted";
const TRIGGERS: readonly Trigger[] = ["manual", "threshold", "overflow"];
const OUTCOMES: readonly Outcome[] = ["ok", "failed", "aborted"];

/** Token counts and cost of an attempt's summary requests, as Pi reports them (summed over the requests). */
export interface UsageFacts {
  input: number;
  output: number;
  cacheRead: number;
  cacheWrite: number;
  /** Thinking tokens, a part of `output`; null when the provider does not report them. */
  reasoning: number | null;
  /** Dollars. */
  cost: number;
}
export interface ModelRecord {
  provider: string;
  id: string;
  contextWindow: number;
  maxTokens: number;
}
/** Pi's compaction settings in force for the attempt (`preparation.settings`). */
export interface SettingsRecord {
  reserveTokens: number;
  keepRecentTokens: number;
  /** 0: no limit. */
  summaryTokens: number;
  /** Null: summary requests think at the session's level. */
  thinkingLevel: ThinkingLevel | null;
}
/** Sizes of a stored summary in characters: what the model wrote and the file lists Pi appended. */
export interface SummarySizes {
  modelChars: number;
  listChars: number;
}

export interface AttemptRecord {
  version: 1;
  /** Milliseconds since the epoch; null for a success whose beginning this extension did not see. A failure is recorded only with a beginning. */
  startedAt: number | null;
  endedAt: number;
  trigger: Trigger;
  outcome: Outcome;
  /** How the failing summary response stopped. */
  stopReason: "length" | "error" | null;
  /** Summary requests repeated after a cut-off answer. Pi reports the number for a success only. */
  lengthRetries: number | null;
  usage: UsageFacts | null;
  /** Context size before the attempt, in tokens. */
  tokensBefore: number | null;
  model: ModelRecord | null;
  /** The level the summary requests were asked to think at. */
  thinkingLevel: ThinkingLevel | null;
  settings: SettingsRecord | null;
  splitTurn: boolean | null;
  /** Sizes of the new summary; null unless the attempt succeeded. */
  summary: SummarySizes | null;
  /** Context size at which automatic attempts resume after this failure. */
  resumeAtTokens: number | null;
  /** Pi's error text, at most `ERROR_TEXT_LIMIT` characters. */
  error: string | null;
  /** Id of Pi's compaction entry, for a success. */
  compactionEntryId: string | null;
  /** Another extension supplied the summary. */
  fromExtension: boolean;
}

function object(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : null;
}
const count = (value: unknown): value is number => typeof value === "number" && Number.isFinite(value) && value >= 0;
const nullable = <T>(value: unknown, check: (value: unknown) => value is T): value is T | null => value === null || check(value);
const text = (value: unknown): value is string => typeof value === "string";

function isUsage(value: unknown): value is UsageFacts {
  const usage = object(value);
  return usage !== null && count(usage.input) && count(usage.output) && count(usage.cacheRead) && count(usage.cacheWrite)
    && nullable(usage.reasoning, count) && count(usage.cost);
}
function isModel(value: unknown): value is ModelRecord {
  const model = object(value);
  return model !== null && text(model.provider) && text(model.id) && typeof model.contextWindow === "number" && typeof model.maxTokens === "number";
}
function isSettings(value: unknown): value is SettingsRecord {
  const settings = object(value);
  return settings !== null && count(settings.reserveTokens) && count(settings.keepRecentTokens) && count(settings.summaryTokens)
    && nullable(settings.thinkingLevel, isThinkingLevel);
}
function isSizes(value: unknown): value is SummarySizes {
  const sizes = object(value);
  return sizes !== null && count(sizes.modelChars) && count(sizes.listChars);
}

/** The record an entry's data holds, or null when it is not one this version reads. */
export function readAttemptRecord(data: unknown): AttemptRecord | null {
  const value = object(data);
  if (value === null || value.version !== 1) return null;
  const boolean = (item: unknown): item is boolean => typeof item === "boolean";
  const valid = nullable(value.startedAt, count) && count(value.endedAt)
    && TRIGGERS.includes(value.trigger as Trigger) && OUTCOMES.includes(value.outcome as Outcome)
    && (value.stopReason === null || value.stopReason === "length" || value.stopReason === "error")
    && nullable(value.lengthRetries, count) && nullable(value.usage, isUsage) && nullable(value.tokensBefore, count)
    && nullable(value.model, isModel) && nullable(value.thinkingLevel, isThinkingLevel) && nullable(value.settings, isSettings)
    && nullable(value.splitTurn, boolean) && nullable(value.summary, isSizes) && nullable(value.resumeAtTokens, count)
    && nullable(value.error, text) && nullable(value.compactionEntryId, text) && boolean(value.fromExtension);
  return valid ? value as unknown as AttemptRecord : null;
}

/** Pi's usage object reduced to what a record keeps. */
export function usageFacts(usage: unknown): UsageFacts | null {
  const value = object(usage);
  if (value === null || !count(value.input) || !count(value.output) || !count(value.cacheRead) || !count(value.cacheWrite)) return null;
  const cost = object(value.cost);
  return {
    input: value.input, output: value.output, cacheRead: value.cacheRead, cacheWrite: value.cacheWrite,
    reasoning: count(value.reasoning) ? value.reasoning : null,
    cost: cost !== null && count(cost.total) ? cost.total : 0,
  };
}

/** Tokens sent to the model: fresh input plus what was read from and written to the cache. */
export function tokensIn(usage: UsageFacts): number {
  return usage.input + usage.cacheRead + usage.cacheWrite;
}

/**
 * Sizes of a stored summary. The file lists Pi appended are found exactly, as Pi finds them: the
 * summary of a compaction Pi wrote ends with `formatFileOperations` of its entry's details. Text
 * of the same shape that the model wrote is model text.
 */
export function summarySizes(entry: { summary: string; details?: unknown; fromHook?: boolean }): SummarySizes {
  const details = object(entry.details);
  const strings = (value: unknown): value is string[] => Array.isArray(value) && value.every(text);
  if (entry.fromHook !== true && details !== null && strings(details.readFiles) && strings(details.modifiedFiles)) {
    const lists = formatFileOperations(details.readFiles, details.modifiedFiles);
    if (lists !== "" && entry.summary.endsWith(lists)) return { modelChars: entry.summary.length - lists.length, listChars: lists.length };
  }
  return { modelChars: entry.summary.length, listChars: 0 };
}

/** The compaction entry closest to the end of a branch: the one Pi just saved when a success is announced. */
export function newestCompactionEntry(branch: readonly SessionEntry[]): Extract<SessionEntry, { type: "compaction" }> | null {
  for (let index = branch.length - 1; index >= 0; index--) {
    const entry = branch[index];
    if (entry.type === "compaction") return entry;
  }
  return null;
}

export function cutErrorText(message: string): string {
  return message.length <= ERROR_TEXT_LIMIT ? message : `${message.slice(0, ERROR_TEXT_LIMIT - 1)}…`;
}

/** One row of the attempts table: a record, a compaction entry of Pi, or both joined. */
export interface Attempt {
  /** Number of the compaction on this branch; null for an attempt that left none. */
  ordinal: number | null;
  /** Read from Pi's compaction entry alone: trigger, duration and settings were not recorded. */
  recorded: boolean;
  startedAt: number | null;
  endedAt: number;
  trigger: Trigger | null;
  outcome: Outcome;
  stopReason: "length" | "error" | null;
  lengthRetries: number | null;
  usage: UsageFacts | null;
  tokensBefore: number | null;
  model: ModelRecord | null;
  thinkingLevel: ThinkingLevel | null;
  settings: SettingsRecord | null;
  splitTurn: boolean | null;
  summary: SummarySizes | null;
  resumeAtTokens: number | null;
  error: string | null;
  fromExtension: boolean;
}

export interface BranchStatistics {
  /** Oldest first. */
  attempts: readonly Attempt[];
  compactions: number;
  failed: number;
  aborted: number;
  /** Summary requests repeated after a cut-off answer, over all attempts. */
  cutOffRetries: number;
  /** Dollars spent on summaries that were stored, and on attempts that failed. */
  costOk: number;
  costFailed: number;
  /** Time spent in attempts whose start was recorded, in milliseconds. */
  durationMs: number;
  /** Total summary sizes in characters; null without a compaction. */
  summaryChars: { first: number; peak: number; now: number } | null;
  /** The newest attempt of any outcome, and the newest stored compaction. */
  last: Attempt | null;
  lastOk: Attempt | null;
  /** The automatic attempt that failed with no compaction since, if any: the reason for the badge. */
  failing: Attempt | null;
  /** Entries of the record type that this version cannot read. */
  unreadable: number;
}

export function totalChars(sizes: SummarySizes): number {
  return sizes.modelChars + sizes.listChars;
}

/**
 * Requests of an attempt, when that is known: a split turn takes two, each cut-off retry one
 * more. Pi reports retries for a success only; a failure after a cut-off answer had at least two.
 */
export function requestCount(attempt: Attempt): number | null {
  if (attempt.fromExtension || attempt.splitTurn === null) return null;
  if (attempt.outcome === "ok") return attempt.lengthRetries === null ? null : (attempt.splitTurn ? 2 : 1) + attempt.lengthRetries;
  return attempt.splitTurn || attempt.stopReason === "length" ? null : 1;
}

function fromRecord(record: AttemptRecord): Attempt {
  return {
    ordinal: null, recorded: true, startedAt: record.startedAt, endedAt: record.endedAt, trigger: record.trigger, outcome: record.outcome,
    stopReason: record.stopReason, lengthRetries: record.lengthRetries, usage: record.usage, tokensBefore: record.tokensBefore, model: record.model,
    thinkingLevel: record.thinkingLevel, settings: record.settings, splitTurn: record.splitTurn, summary: record.summary,
    resumeAtTokens: record.resumeAtTokens, error: record.error, fromExtension: record.fromExtension,
  };
}

/**
 * Whether an automatic attempt failed with no compaction since: what the border badge reports.
 * Reads the branch from its end and stops at the first entry that decides; `branchStatistics`
 * gives the same answer as `failing`.
 */
export function lastAutomaticFailure(branch: readonly SessionEntry[]): boolean {
  for (let index = branch.length - 1; index >= 0; index--) {
    const entry = branch[index];
    if (entry.type === "compaction") return false;
    if (entry.type !== "custom" || entry.customType !== ATTEMPT_TYPE) continue;
    const record = readAttemptRecord(entry.data);
    if (record === null) continue;
    if (record.outcome === "ok") return false;
    if (record.outcome === "failed" && record.trigger !== "manual") return true;
  }
  return false;
}

/** Statistics of a branch (`sessionManager.getBranch()`, oldest entry first). */
export function branchStatistics(branch: readonly SessionEntry[]): BranchStatistics {
  const attempts: Attempt[] = [];
  const byEntry = new Map<string, Attempt>();
  let unreadable = 0;
  let compactions = 0;
  for (const entry of branch) {
    if (entry.type === "compaction") {
      compactions += 1;
      const instant = Date.parse(entry.timestamp);
      const attempt: Attempt = {
        ordinal: compactions, recorded: false, startedAt: null, endedAt: Number.isFinite(instant) ? instant : 0, trigger: null, outcome: "ok",
        stopReason: null, lengthRetries: null, usage: usageFacts(entry.usage), tokensBefore: count(entry.tokensBefore) ? entry.tokensBefore : null,
        model: null, thinkingLevel: null, settings: null, splitTurn: null, summary: summarySizes(entry), resumeAtTokens: null, error: null,
        fromExtension: entry.fromHook === true,
      };
      attempts.push(attempt);
      byEntry.set(entry.id, attempt);
      continue;
    }
    if (entry.type !== "custom" || entry.customType !== ATTEMPT_TYPE) continue;
    const record = readAttemptRecord(entry.data);
    if (record === null) { unreadable += 1; continue; }
    const stored = record.compactionEntryId === null ? undefined : byEntry.get(record.compactionEntryId);
    if (stored === undefined) {
      // A success whose compaction entry is not on the branch cannot be numbered.
      attempts.push(fromRecord(record));
      continue;
    }
    // Pi's entry stays the source for what it holds (usage, context size, the summary); the record adds the rest.
    Object.assign(stored, {
      recorded: true, startedAt: record.startedAt, endedAt: record.endedAt, trigger: record.trigger, lengthRetries: record.lengthRetries,
      model: record.model, thinkingLevel: record.thinkingLevel, settings: record.settings, splitTurn: record.splitTurn,
      usage: stored.usage === null ? record.usage : stored.usage,
    } satisfies Partial<Attempt>);
  }

  let costOk = 0, costFailed = 0, durationMs = 0, cutOffRetries = 0, failed = 0, aborted = 0, stored = 0;
  let summaryChars: BranchStatistics["summaryChars"] = null;
  let lastOk: Attempt | null = null;
  let failing: Attempt | null = null;
  for (const attempt of attempts) {
    if (attempt.startedAt !== null) durationMs += Math.max(0, attempt.endedAt - attempt.startedAt);
    if (attempt.outcome === "ok") {
      stored += 1;
      lastOk = attempt;
      failing = null;
      if (attempt.usage !== null) costOk += attempt.usage.cost;
      if (attempt.lengthRetries !== null) cutOffRetries += attempt.lengthRetries;
      if (attempt.summary !== null) {
        const size = totalChars(attempt.summary);
        summaryChars = summaryChars === null ? { first: size, peak: size, now: size } : { first: summaryChars.first, peak: Math.max(summaryChars.peak, size), now: size };
      }
    } else if (attempt.outcome === "failed") {
      failed += 1;
      if (attempt.usage !== null) costFailed += attempt.usage.cost;
      // Pi fails with a length stop only after its one shorter retry was cut off too.
      if (attempt.stopReason === "length") cutOffRetries += 1;
      if (attempt.trigger !== "manual") failing = attempt;
    } else {
      aborted += 1;
    }
  }
  return {
    attempts, compactions: stored, failed, aborted, cutOffRetries, costOk, costFailed, durationMs, summaryChars,
    last: attempts.length === 0 ? null : attempts[attempts.length - 1], lastOk, failing, unreadable,
  };
}

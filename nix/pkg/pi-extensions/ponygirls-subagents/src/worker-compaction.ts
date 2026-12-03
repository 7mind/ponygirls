/**
 * Worker side of the parent's compaction settings: what the worker's `compaction_settings`
 * handler returns to Pi, and the check that this Pi can take it. No session and no SDK here.
 */
import { reserveForThreshold } from "../../compaction-defaults.ts";
import type { CompactionThinkingLevel, WorkerCompaction } from "./protocol.ts";

/** What a `compaction_settings` handler returns: the settings to change. */
export interface CompactionOverride {
  reserveTokens: number;
  keepRecentTokens: number;
  summaryTokens?: number;
  thinkingLevel?: CompactionThinkingLevel;
}

/**
 * The settings a worker hands to Pi for a model with this context window: the given values, and
 * for a given threshold that applies to the window the reserve that puts Pi's threshold there.
 * Never throws and always returns values Pi takes: Pi reports a handler's exception or invalid
 * result as an extension error and goes on with the worker's own settings, which nobody would see.
 */
export function compactionOverride(given: WorkerCompaction, contextWindow: unknown): CompactionOverride {
  const fromThreshold = given.compactAtTokens !== undefined && typeof contextWindow === "number" ? reserveForThreshold(contextWindow, given.compactAtTokens) : null;
  return {
    // A window that is not a whole number would give a reserve Pi refuses; the given reserve stands then.
    reserveTokens: fromThreshold !== null && Number.isSafeInteger(fromThreshold) ? fromThreshold : given.reserveTokens,
    keepRecentTokens: given.keepRecentTokens,
    ...(given.summaryTokens !== undefined ? { summaryTokens: given.summaryTokens } : {}),
    ...(given.thinkingLevel !== undefined ? { thinkingLevel: given.thinkingLevel } : {}),
  };
}

/**
 * Refuses settings the worker's Pi cannot take. `piCompaction` is the built package's
 * `dist/core/compaction/compaction.js`: a Pi with the `compaction_settings` event exports the
 * function it checks a handler's result with, and that function must accept the given values.
 */
export function assertPiTakes(given: WorkerCompaction, piCompaction: Record<string, unknown>): void {
  const check = piCompaction["getCompactionSettingsOverrideError"];
  if (typeof check !== "function") throw new Error("the parent's compaction settings cannot be given: this Pi has no compaction_settings event");
  // Checked as the handler returns them for an unknown window. The reserve a threshold gives on a
  // known one is a whole number of at least Pi's built-in reserve: a value of the same kind.
  const refused: unknown = check(compactionOverride(given, Number.NaN));
  if (refused !== undefined) throw new Error(`Pi refuses the given compaction settings: ${String(refused)}`);
}

/**
 * Where the layers above `settings.json` are kept: custom session entries, the trusted project's
 * file, the global file, and the defaults file Home Manager writes. A value that cannot be read
 * throws with the place it was read from; nothing is repaired or skipped.
 */
import type { SessionEntry } from "@earendil-works/pi-coding-agent";
import { readJsonPreferences, writeJsonPreferences } from "@ponygirls/pi-settings";
import { COMPACTION_KEYS, decodeKeepRecentTokens, decodeOverrides, decodeSummaryThinking, decodeSummaryTokens, decodeUserCompactAt,
  type CompactionKey, type CompactionOverrides, type SummaryThinking, type UserCompactAt } from "./values.ts";

export const GLOBAL_FILENAME = "compaction.json";
export const PROJECT_FILENAME = "compaction.json";
export const DEFAULTS_FILENAME = "compaction-defaults.json";
export const SESSION_SETTINGS_TYPE = "ponygirls.compaction.settings";

export type CompactionChange =
  | { readonly key: "compactAt"; readonly op: "set"; readonly value: UserCompactAt }
  | { readonly key: "summaryTokens" | "keepRecentTokens"; readonly op: "set"; readonly value: number }
  | { readonly key: "thinkingLevel"; readonly op: "set"; readonly value: SummaryThinking }
  | { readonly key: CompactionKey; readonly op: "inherit" };

function record(value: unknown, what: string): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`Expected ${what} as an object`);
  return value as Record<string, unknown>;
}

/** At most one change per field; values are those a user can set. */
export function validateChanges(raw: unknown): readonly CompactionChange[] {
  if (!Array.isArray(raw) || raw.length > COMPACTION_KEYS.length) throw new Error("Invalid compaction setting changes");
  const seen = new Set<string>();
  return raw.map((item): CompactionChange => {
    const change = record(item, "a compaction setting change");
    const key = COMPACTION_KEYS.find((name) => name === change.key);
    if (key === undefined || seen.has(key)) throw new Error("Invalid or duplicate compaction setting");
    seen.add(key);
    const allowed = change.op === "inherit" ? ["key", "op"] : ["key", "op", "value"];
    for (const name of Object.keys(change)) if (!allowed.includes(name)) throw new Error(`Unknown compaction change field: ${name}`);
    if (change.op === "inherit") return { key, op: "inherit" };
    if (change.op !== "set") throw new Error("Invalid compaction setting operation");
    if (key === "compactAt") return { key, op: "set", value: decodeUserCompactAt(change.value) };
    if (key === "thinkingLevel") return { key, op: "set", value: decodeSummaryThinking(change.value) };
    return { key, op: "set", value: key === "summaryTokens" ? decodeSummaryTokens(change.value) : decodeKeepRecentTokens(change.value) };
  });
}

export function applyChanges(before: CompactionOverrides, changes: readonly CompactionChange[]): CompactionOverrides {
  const result: CompactionOverrides = { ...before };
  for (const change of validateChanges(changes)) {
    if (change.op === "inherit") delete result[change.key];
    else if (change.key === "compactAt") result.compactAt = change.value;
    else if (change.key === "thinkingLevel") result.thinkingLevel = change.value;
    else result[change.key] = change.value;
  }
  return result;
}

/**
 * The session's layer: for each field the newest change recorded for this session id, on any
 * branch (settings of a session span its branches; entries copied from another session do not
 * configure this one).
 */
export function sessionOverrides(entries: readonly SessionEntry[], sessionId: string): CompactionOverrides {
  const decided = new Set<CompactionKey>();
  let result: CompactionOverrides = {};
  for (let index = entries.length - 1; index >= 0 && decided.size < COMPACTION_KEYS.length; index--) {
    const entry = entries[index];
    if (entry.type !== "custom" || entry.customType !== SESSION_SETTINGS_TYPE) continue;
    try {
      const data = record(entry.data, "the entry's data");
      if (typeof data.sessionId !== "string") throw new Error("missing sessionId");
      if (data.sessionId !== sessionId) continue;
      if (data.version !== 1) throw new Error("expected version 1");
      const fresh = validateChanges(data.changes).filter((change) => !decided.has(change.key));
      result = applyChanges(result, fresh.filter((change) => change.op === "set"));
      for (const change of fresh) decided.add(change.key);
    } catch (error) {
      // An entry cannot be removed; the reading stops before it once newer entries decide every field.
      throw new Error(`Invalid compaction settings in session entry ${entry.id}: ${String(error)} (setting or inheriting at, limit, thinking and keep in this session passes the entry over)`);
    }
  }
  return result;
}

/** A file holding one layer: `{ "version": 1, "compactAt": { "unit": "percent", "value": 75 }, … }`. */
export interface OverrideStore {
  readonly path: string;
  read(): CompactionOverrides;
  write(value: CompactionOverrides): void;
}

export class FileOverrideStore implements OverrideStore {
  readonly path: string;
  private readonly description: string;
  constructor(path: string, description: string) { this.path = path; this.description = description; }

  read(): CompactionOverrides {
    return readJsonPreferences(this.path, () => ({}), (raw) => {
      const value = record(raw, "the file's content");
      if (value.version !== 1) throw new Error("Expected version 1");
      const { version: _version, ...fields } = value;
      return decodeOverrides(fields, this.description);
    }, this.description);
  }

  write(value: CompactionOverrides): void {
    writeJsonPreferences(this.path, { version: 1, ...decodeOverrides(value, this.description) });
  }
}

/** Thresholds by model id, from the file Home Manager writes; no file means none. */
export interface DefaultsStore {
  readonly path: string;
  read(): Readonly<Record<string, number>>;
}

export class FileDefaultsStore implements DefaultsStore {
  readonly path: string;
  constructor(path: string) { this.path = path; }

  read(): Readonly<Record<string, number>> {
    return readJsonPreferences(this.path, () => ({}), (raw) => {
      const value = record(raw, "the file's content");
      for (const key of Object.keys(value)) if (key !== "version" && key !== "compactAtTokens") throw new Error(`Unknown field: ${key}`);
      if (value.version !== 1) throw new Error("Expected version 1");
      const result: Record<string, number> = {};
      for (const [model, tokens] of Object.entries(record(value.compactAtTokens, "compactAtTokens"))) {
        if (model === "" || typeof tokens !== "number" || !Number.isSafeInteger(tokens) || tokens < 1) {
          throw new Error(`Expected compactAtTokens["${model}"] as a positive whole number of tokens`);
        }
        result[model] = tokens;
      }
      return result;
    }, "compaction defaults");
  }
}

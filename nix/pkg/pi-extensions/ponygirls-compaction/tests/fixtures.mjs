// Synthetic branches and stores. Nothing here comes from a real session.
import { formatFileOperations } from "@earendil-works/pi-coding-agent";
import { ATTEMPT_TYPE } from "../src/records.ts";
import { decodeOverrides } from "../src/values.ts";

export const HOME = "/home/u";
export const MODEL = { provider: "fixture", id: "wide-1", contextWindow: 1000000, maxTokens: 128000 };
export const DEC_3_NOON = Date.UTC(2026, 11, 3, 12, 0, 0);
const MINUTE = 60000;

/** A stored summary with `modelChars` of model text and file lists of exactly `listChars`, as Pi appends them. */
export function summaryWith(modelChars, listChars) {
  if (listChars === 0) return { summary: "m".repeat(modelChars), details: { readFiles: [], modifiedFiles: [] } };
  const overhead = formatFileOperations(["x"], []).length - 1;
  const details = { readFiles: ["f".repeat(listChars - overhead)], modifiedFiles: [] };
  return { summary: "m".repeat(modelChars) + formatFileOperations(details.readFiles, details.modifiedFiles), details };
}

/** Pi's event bus between extensions, for a hand-made `pi`: every listener of a channel hears what is emitted on it. */
export function eventBus() {
  const listeners = new Map();
  return {
    on: (channel, handler) => { listeners.set(channel, [...(listeners.get(channel) ?? []), handler]); return () => {}; },
    emit: (channel, data) => { for (const handler of listeners.get(channel) ?? []) handler(data); },
  };
}

export function usage({ tokensIn, output, reasoning, cost }) {
  const facts = { input: 1000, output, cacheRead: tokensIn - 81000, cacheWrite: 80000, totalTokens: tokensIn + output,
    cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: cost } };
  return reasoning === undefined ? facts : { ...facts, reasoning };
}

let serial = 0;
const entryId = () => `e${String(++serial).padStart(4, "0")}`;

/** Pi's compaction entry. `at`: milliseconds since the epoch. */
export function compactionEntry(at, modelChars, listChars, extra = {}) {
  return { type: "compaction", id: entryId(), parentId: null, timestamp: new Date(at).toISOString(), firstKeptEntryId: "kept", tokensBefore: 781000,
    ...summaryWith(modelChars, listChars), ...extra };
}

export const SETTINGS_30K = { reserveTokens: 250000, keepRecentTokens: 20000, summaryTokens: 30000, thinkingLevel: null };
export const SETTINGS_UNBOUNDED = { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 0, thinkingLevel: null };

/** The extension's attempt record, with every field a caller does not set at its "nothing happened" value. */
export function attemptEntry(fields) {
  return { type: "custom", customType: ATTEMPT_TYPE, id: entryId(), parentId: null, timestamp: new Date(fields.endedAt).toISOString(), data: {
    version: 1, startedAt: null, trigger: "threshold", outcome: "ok", stopReason: null, lengthRetries: null, usage: null, tokensBefore: null,
    model: MODEL, thinkingLevel: "max", settings: SETTINGS_30K, splitTurn: false, summary: null, resumeAtTokens: null, error: null,
    compactionEntryId: null, fromExtension: false, ...fields,
  } };
}

/** A success as the extension leaves it: Pi's entry followed by the record that names it. */
export function recordedCompaction(endedAt, tookMs, modelChars, listChars, entryExtra, recordExtra = {}) {
  const entry = compactionEntry(endedAt, modelChars, listChars, entryExtra);
  const record = attemptEntry({ startedAt: endedAt - tookMs, endedAt, lengthRetries: 0, tokensBefore: entry.tokensBefore,
    summary: { modelChars, listChars }, compactionEntryId: entry.id, ...recordExtra });
  return [entry, record];
}

/**
 * A long session: ten compactions made before the extension was loaded (the summary grows from
 * 31.1k to 186k characters), then with records: compaction 11 on a split turn, a cut-off failure,
 * an aborted /compact, and compaction 12 with a limit of 30k tokens.
 */
export function longBranch() {
  const day2 = Date.UTC(2026, 11, 2, 0, 0, 0);
  const sizes = [31100, 44000, 58000, 71000, 79000, 84000, 88000, 90300, 125000, 186000];
  const old = sizes.map((size, index) => compactionEntry(day2 - (sizes.length - index) * 600 * MINUTE, size - 9000, 9000,
    { usage: usage({ tokensIn: 760000 + index * 1000, output: 40000 + index * 7000, reasoning: 20000 + index * 1000, cost: 8 + index * 0.25 }) }));
  const eleventh = recordedCompaction(Date.UTC(2026, 11, 2, 22, 30), 19 * MINUTE + 23000, 211000, 11000,
    { usage: usage({ tokensIn: 748000, output: 132000, reasoning: 36000, cost: 11.25 }) }, { splitTurn: true, settings: SETTINGS_UNBOUNDED });
  const failure = attemptEntry({ startedAt: Date.UTC(2026, 11, 3, 10, 54) - 6000, endedAt: Date.UTC(2026, 11, 3, 11, 18), outcome: "failed", stopReason: "length",
    usage: { input: 2000, output: 189000, cacheRead: 1478000, cacheWrite: 80000, reasoning: 36000, cost: 20.05 }, tokensBefore: 903000,
    settings: SETTINGS_UNBOUNDED, resumeAtTokens: 928000, error: "Auto-compaction failed: Summarization failed: generation hit the token cap and the summary is incomplete" });
  const aborted = attemptEntry({ startedAt: Date.UTC(2026, 11, 3, 11, 30), endedAt: Date.UTC(2026, 11, 3, 11, 30) + 3000, trigger: "manual", outcome: "aborted", tokensBefore: 905000 });
  const twelfth = recordedCompaction(Date.UTC(2026, 11, 3, 11, 52), 10 * MINUTE + 24000, 83000, 11100,
    { usage: usage({ tokensIn: 781000, output: 66404, reasoning: 25377, cost: 8.9 }) });
  return { beforeFailure: [...old, ...eleventh], failing: [...old, ...eleventh, failure], whole: [...old, ...eleventh, failure, aborted, ...twelfth] };
}

export class MemoryOverrides {
  constructor(path) { this.path = path; this.value = {}; this.failure = null; }
  read() { if (this.failure !== null) throw new Error(`Invalid compaction settings in ${this.path}: ${this.failure}`); return structuredClone(this.value); }
  update(change) { this.write(change(this.read())); }
  write(value) { if (this.failure !== null) throw new Error(this.failure); this.value = decodeOverrides(value, "compaction settings"); }
}
export class MemoryDefaults {
  constructor(path) { this.path = path; this.value = {}; this.failure = null; }
  read() { if (this.failure !== null) throw new Error(`Invalid compaction defaults in ${this.path}: ${this.failure}`); return { ...this.value }; }
}

/** The status a pane shows, from a branch and resolved settings. */
export function statusOf(statistics, resolution, extra = {}) {
  return { fault: null, enabled: true, tokens: 412000, model: MODEL, resolution, sessionLevel: "max", statistics, resumeAtTokens: null,
    now: DEC_3_NOON + 126 * MINUTE, timeZone: "UTC", home: HOME, cwd: `${HOME}/work/project`, globalPath: `${HOME}/.pi/agent/compaction.json`,
    projectPath: `${HOME}/work/project/.pi/compaction.json`, defaultsPath: `${HOME}/.pi/agent/compaction-defaults.json`, projectTrusted: true, ...extra };
}

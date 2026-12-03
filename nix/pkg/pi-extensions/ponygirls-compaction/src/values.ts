/**
 * The four compaction values a user can set, their text forms and their stored forms.
 * Nothing here reads a file or a session.
 */
import { formatCompact } from "@ponygirls/pi-ui";

export const THINKING_LEVELS = ["off", "minimal", "low", "medium", "high", "xhigh", "max"] as const;
export type ThinkingLevel = (typeof THINKING_LEVELS)[number];
/** `session`: summary requests think at the session's level. */
export type SummaryThinking = ThinkingLevel | "session";

/** Pi's built-in values; a value of `settings.json` equal to them counts as the default. */
export { PI_DEFAULT_RESERVE_TOKENS } from "../../compaction-defaults.ts";
export const PI_DEFAULT_KEEP_RECENT_TOKENS = 20000;
/** Estimate Pi uses for a summary's size: characters per token. */
export const CHARS_PER_TOKEN = 4;

/**
 * Context size at which automatic compaction starts.
 * A user sets `percent` (share of the model's window) or `tokens`. `reserve` is how
 * `settings.json` and Pi's default state it (window minus a reserve); `modelDefault` is a token
 * value of the defaults file for one model id. The last two exist in the layers below the user's.
 */
export type CompactAt =
  | { readonly unit: "percent"; readonly value: number }
  | { readonly unit: "tokens"; readonly value: number }
  | { readonly unit: "reserve"; readonly value: number }
  | { readonly unit: "modelDefault"; readonly value: number; readonly model: string };
export type UserCompactAt = Extract<CompactAt, { unit: "percent" | "tokens" }>;

export interface CompactionValues {
  compactAt: CompactAt;
  summaryTokens: number;
  thinkingLevel: SummaryThinking;
  keepRecentTokens: number;
}
export type CompactionKey = keyof CompactionValues;
export const COMPACTION_KEYS = ["compactAt", "summaryTokens", "thinkingLevel", "keepRecentTokens"] as const satisfies readonly CompactionKey[];

/** What a session, a project file or the global file holds: only values a user can set. */
export interface CompactionOverrides {
  compactAt?: UserCompactAt;
  summaryTokens?: number;
  thinkingLevel?: SummaryThinking;
  keepRecentTokens?: number;
}

const AMOUNT = /^(\d+)(?:\.(\d+))?([km]?)$/i;
const UNIT_DIGITS: Readonly<Record<string, number>> = { "": 0, k: 3, m: 6 };

/** `750000`, `750k`, `1.2m` as a whole number of tokens. Decimal arithmetic: `1.1k` is 1100, not 1100.0000000000002. */
export function parseTokenAmount(text: string): number {
  const match = AMOUNT.exec(text.trim());
  if (match === null) throw new Error(`Expected tokens such as 750000, 750k or 1.2m, got "${text}"`);
  const fraction = match[2] === undefined ? "" : match[2];
  const digits = UNIT_DIGITS[match[3].toLowerCase()];
  if (fraction.length > digits) throw new Error(`"${text}" is not a whole number of tokens`);
  const value = Number(`${match[1]}${fraction.padEnd(digits, "0")}`);
  if (!Number.isSafeInteger(value)) throw new Error(`"${text}" is too large`);
  return value;
}

/** The shortest exact text `parseTokenAmount` reads back: 750000 → `750k`, 1200000 → `1.2m`, 16384 → `16384`. */
export function tokenAmountText(value: number): string {
  for (const [suffix, digits] of [["m", 6], ["k", 3]] as const) {
    const unit = 10 ** digits;
    if (value < unit) continue;
    const whole = Math.floor(value / unit);
    const rest = String(value % unit).padStart(digits, "0").replace(/0+$/, "");
    // A fraction longer than one digit reads worse than the next smaller unit or the plain number.
    if (rest.length <= 1) return `${whole}${rest === "" ? "" : `.${rest}`}${suffix}`;
  }
  return String(value);
}

const PERCENT = /^(\d+(?:\.\d+)?)%$/;

function checkPercent(value: unknown): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value <= 0 || value > 100) {
    throw new Error("Expected a share of the window above 0% and at most 100%");
  }
  return value;
}
function checkTokens(value: unknown, what: string, least: number): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < least) {
    throw new Error(`Expected ${what} as a whole number of tokens, at least ${least}`);
  }
  return value;
}

/** `75%` or `750k`. */
export function parseCompactAt(text: string): UserCompactAt {
  const trimmed = text.trim();
  const percent = PERCENT.exec(trimmed);
  if (percent !== null) return { unit: "percent", value: checkPercent(Number(percent[1])) };
  if (trimmed.endsWith("%")) throw new Error(`Expected a share of the window such as 75%, got "${text}"`);
  return { unit: "tokens", value: checkTokens(parseTokenAmount(trimmed), "the threshold", 1) };
}
/** `30k`; `0` is no limit. */
export function parseSummaryTokens(text: string): number {
  return checkTokens(parseTokenAmount(text), "the summary limit", 0);
}
export function parseKeepRecentTokens(text: string): number {
  return checkTokens(parseTokenAmount(text), "the recent tokens to keep", 0);
}
/** A thinking level or `session`. */
export function parseSummaryThinking(text: string): SummaryThinking {
  const word = text.trim().toLowerCase();
  if (word !== "session" && !(THINKING_LEVELS as readonly string[]).includes(word)) {
    throw new Error(`Expected session or one of ${THINKING_LEVELS.join(", ")}, got "${text}"`);
  }
  return word as SummaryThinking;
}

export function isThinkingLevel(value: unknown): value is ThinkingLevel {
  return typeof value === "string" && (THINKING_LEVELS as readonly string[]).includes(value);
}

function record(value: unknown, what: string): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`Expected ${what} as an object`);
  return value as Record<string, unknown>;
}
function onlyKeys(value: Record<string, unknown>, allowed: readonly string[], what: string): void {
  for (const key of Object.keys(value)) if (!allowed.includes(key)) throw new Error(`Unknown ${what} field: ${key}`);
}

/** Any stored or managed "Compact at" value, detached. */
export function decodeCompactAt(raw: unknown): CompactAt {
  const value = record(raw, "compactAt");
  if (value.unit === "percent") { onlyKeys(value, ["unit", "value"], "compactAt"); return { unit: "percent", value: checkPercent(value.value) }; }
  if (value.unit === "tokens") { onlyKeys(value, ["unit", "value"], "compactAt"); return { unit: "tokens", value: checkTokens(value.value, "the threshold", 1) }; }
  if (value.unit === "reserve") { onlyKeys(value, ["unit", "value"], "compactAt"); return { unit: "reserve", value: checkTokens(value.value, "the reserve", 0) }; }
  if (value.unit === "modelDefault") {
    onlyKeys(value, ["unit", "value", "model"], "compactAt");
    if (typeof value.model !== "string" || value.model === "") throw new Error("Expected compactAt.model as a model id");
    return { unit: "modelDefault", value: checkTokens(value.value, "the threshold", 1), model: value.model };
  }
  throw new Error("Expected compactAt.unit percent or tokens");
}
/** A "Compact at" value a user layer may hold. */
export function decodeUserCompactAt(raw: unknown): UserCompactAt {
  const value = decodeCompactAt(raw);
  if (value.unit !== "percent" && value.unit !== "tokens") throw new Error("Expected compactAt.unit percent or tokens");
  return value;
}
export function decodeSummaryTokens(value: unknown): number { return checkTokens(value, "summaryTokens", 0); }
export function decodeKeepRecentTokens(value: unknown): number { return checkTokens(value, "keepRecentTokens", 0); }
export function decodeSummaryThinking(value: unknown): SummaryThinking {
  if (value !== "session" && !isThinkingLevel(value)) throw new Error(`Expected thinkingLevel session or one of ${THINKING_LEVELS.join(", ")}`);
  return value;
}

/** The fields of a stored layer; an absent field is inherited. */
export function decodeOverrides(raw: unknown, what: string): CompactionOverrides {
  const value = record(raw, what);
  onlyKeys(value, COMPACTION_KEYS, what);
  const result: CompactionOverrides = {};
  if (value.compactAt !== undefined) result.compactAt = decodeUserCompactAt(value.compactAt);
  if (value.summaryTokens !== undefined) result.summaryTokens = decodeSummaryTokens(value.summaryTokens);
  if (value.thinkingLevel !== undefined) result.thinkingLevel = decodeSummaryThinking(value.thinkingLevel);
  if (value.keepRecentTokens !== undefined) result.keepRecentTokens = decodeKeepRecentTokens(value.keepRecentTokens);
  return result;
}

export function compactAtEquals(left: CompactAt, right: CompactAt): boolean {
  return left.unit === right.unit && left.value === right.value
    && (left.unit !== "modelDefault" || (right.unit === "modelDefault" && left.model === right.model));
}

/** Short form for the settings pane: `75%`, `750k`, `window − 100k`, `750k (default for <id>)`. */
export function formatCompactAt(value: CompactAt): string {
  if (value.unit === "percent") return `${value.value}%`;
  if (value.unit === "reserve") return `window − ${formatCompact(value.value)}`;
  if (value.unit === "modelDefault") return `${formatCompact(value.value)} (default for ${value.model})`;
  return formatCompact(value.value);
}
export function formatSummaryTokens(value: number): string {
  return value === 0 ? "none" : `${formatCompact(value)} tokens`;
}
export function formatSummaryThinking(value: SummaryThinking): string {
  return value === "session" ? "the session's level" : value;
}
export function formatKeepRecentTokens(value: number): string {
  return `${formatCompact(value)} tokens`;
}
/** What a user types to get `value`, where a user can set it; an example otherwise. */
export function compactAtInputText(value: CompactAt): string {
  return value.unit === "percent" ? `${value.value}%` : value.unit === "tokens" || value.unit === "modelDefault" ? tokenAmountText(value.value) : "75%";
}

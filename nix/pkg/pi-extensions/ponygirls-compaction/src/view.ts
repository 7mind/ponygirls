/**
 * What the status pane shows: state-first facts, and behind `d` the attempts table with the
 * settings in force. Pure: everything comes in as `CompactionStatus`.
 */
import { isAbsolute, relative } from "node:path";
import { visibleWidth } from "@earendil-works/pi-tui";
import { FactsView, formatAgo, formatCompact, formatCount, homeRelative,
  type Fact, type FactGroup, type FactSegment, type FactsState, type FactsViewOptions, type PonySummary } from "@ponygirls/pi-ui";
import type { ScopedSettingsOrigin } from "@ponygirls/pi-settings";
import { requestCount, tokensIn, totalChars, type Attempt, type BranchStatistics, type UsageFacts } from "./records.ts";
import type { ManagedSource, Resolution, ResolvedCompactAt } from "./resolve.ts";
import { CHARS_PER_TOKEN, formatCompactAt, formatKeepRecentTokens, formatSummaryThinking, formatSummaryTokens, type ThinkingLevel } from "./values.ts";

export interface CompactionStatus {
  /** A stored value that could not be read, with the place it was read from. */
  fault: string | null;
  /** `compaction.enabled` of settings.json: whether Pi compacts automatically. */
  enabled: boolean;
  /** Context size now; null when Pi does not know it (right after a compaction). */
  tokens: number | null;
  model: { id: string; contextWindow: number; maxTokens: number } | null;
  /** Null while there is a fault. */
  resolution: Resolution | null;
  /** The session's thinking level. */
  sessionLevel: ThinkingLevel;
  statistics: BranchStatistics;
  /** Context size at which Pi resumes automatic attempts after a failure, while Pi holds them back. */
  resumeAtTokens: number | null;
  now: number;
  /** IANA zone for absolute times; undefined: the process's zone. */
  timeZone: string | undefined;
  home: string;
  cwd: string;
  globalPath: string;
  projectPath: string;
  defaultsPath: string;
  projectTrusted: boolean;
}

const SECOND_MS = 1000;
const MINUTE_S = 60;
const HOUR_S = 3600;

/** `3s`, `2m14s`, `1h05m`. */
export function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / SECOND_MS));
  if (seconds < MINUTE_S) return `${seconds}s`;
  const pad = (value: number): string => String(value).padStart(2, "0");
  if (seconds < HOUR_S) return `${Math.floor(seconds / MINUTE_S)}m${pad(seconds % MINUTE_S)}s`;
  return `${Math.floor(seconds / HOUR_S)}h${pad(Math.floor((seconds % HOUR_S) / MINUTE_S))}m`;
}

const CENTS_BELOW_DOLLARS = 100;

/** `$8.90` below a hundred dollars, `$1,240` from there. */
export function formatMoney(dollars: number): string {
  return dollars < CENTS_BELOW_DOLLARS ? `$${dollars.toFixed(2)}` : `$${formatCount(dollars)}`;
}

/** `3 Dec 11:52` in `timeZone`. */
export function formatInstant(instant: number, timeZone: string | undefined): string {
  const parts = new Intl.DateTimeFormat("en-GB", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", hourCycle: "h23", timeZone })
    .formatToParts(new Date(instant));
  const part = (type: Intl.DateTimeFormatPartTypes): string => parts.find((item) => item.type === type)?.value ?? "";
  return `${part("day")} ${part("month")} ${part("hour")}:${part("minute")}`;
}

function plural(value: number, one: string, many: string): string {
  return `${formatCount(value)} ${value === 1 ? one : many}`;
}

function usageText(usage: UsageFacts): string {
  const thinking = usage.reasoning === null || usage.reasoning === 0 ? "" : ` (${formatCompact(usage.reasoning)} thinking)`;
  return `${formatCompact(tokensIn(usage))} in → ${formatCompact(usage.output)} out${thinking}`;
}

function managedSourceText(source: ManagedSource | null, modelId: string): string {
  return source === "defaults" ? `default for ${modelId}` : "settings.json";
}

/** Session and project values override; the global file and what lies below are named as they are. */
export function originText(origin: ScopedSettingsOrigin, managed: string): string {
  return origin === "session" ? "session override" : origin === "project" ? "project override" : origin === "managed" ? managed : origin;
}

/** Why an attempt failed, in the pane's words. */
function failureText(attempt: Attempt): string {
  if (attempt.stopReason === "length") return "cut off at the output limit, retried once";
  if (attempt.error !== null) return attempt.error;
  return attempt.stopReason === "error" ? "the provider returned an error" : "no reason recorded";
}

function resultText(attempt: Attempt): string {
  if (attempt.outcome === "aborted") return "aborted";
  if (attempt.outcome === "failed") return attempt.stopReason === "length" ? "cut off ×2" : attempt.stopReason === "error" ? "error" : "failed";
  const retried = attempt.lengthRetries !== null && attempt.lengthRetries > 0 ? ", retried" : "";
  return `ok${attempt.splitTurn === true ? ", split turn" : ""}${retried}`;
}

function compactAtSegments(compactAt: ResolvedCompactAt, modelId: string, contextWindow: number): FactSegment[] {
  const { value, thresholdTokens } = compactAt;
  const decides = compactAt.origin !== "default" && !(compactAt.origin === "managed" && compactAt.managedSource === "settings.json");
  const segments: FactSegment[] = [];
  if (thresholdTokens === null) {
    segments.push({ text: value.unit === "percent" ? `${value.value}% of the window` : value.unit === "reserve" ? formatCompactAt(value) : `${formatCompact(value.value)} tokens` });
  } else {
    const how = value.unit === "percent" ? ` (${value.value}% of the window)` : value.unit === "reserve" ? ` (${formatCompactAt(value)})` : "";
    segments.push({ text: `${formatCompact(thresholdTokens)} tokens${how}` });
  }
  segments.push({ text: originText(compactAt.origin, managedSourceText(compactAt.managedSource, modelId)) });
  if (thresholdTokens === null) segments.push({ text: decides ? "model window unknown: nothing given to Pi" : "model window unknown", state: decides ? "attention" : "settled" });
  for (const passed of compactAt.passedOver) {
    segments.push({ text: `${formatCompact(passed.tokens)} (${originText(passed.origin, `default for ${modelId}`)}) passed over: the window of ${formatCompact(contextWindow)} cannot hold it`, state: "attention" });
  }
  return segments;
}

function settingsGroup(status: CompactionStatus, resolution: Resolution): Fact[] {
  const { summaryTokens, thinkingLevel, keepRecentTokens } = resolution;
  const limit = summaryTokens.value === 0 ? "none" : `${formatSummaryTokens(summaryTokens.value)} (${formatCompact(summaryTokens.value * CHARS_PER_TOKEN)} characters)`;
  const thinking = thinkingLevel.value === "session" ? `${formatSummaryThinking("session")} (${status.sessionLevel})` : thinkingLevel.value;
  return [
    { label: "Compact at", value: compactAtSegments(resolution.compactAt, resolution.model.id, resolution.model.contextWindow) },
    { label: "Summary limit", value: [{ text: limit }, { text: originText(summaryTokens.origin, "settings.json") }] },
    { label: "Thinking", value: [{ text: thinking }, { text: originText(thinkingLevel.origin, "settings.json") }] },
    { label: "Keep recent", value: [{ text: formatKeepRecentTokens(keepRecentTokens.value) }, { text: originText(keepRecentTokens.origin, "settings.json") }] },
  ];
}

const PERCENT = 100;

/**
 * The share of the model's output limit that writing a stored summary used; exact only when the
 * compaction was one request. Null when the compaction has no record: its model is not known.
 */
function outputShare(compaction: Attempt): FactSegment | null {
  if (compaction.usage === null || compaction.model === null || compaction.model.maxTokens <= 0) return null;
  const share = Math.round(compaction.usage.output / compaction.model.maxTokens * PERCENT);
  if (requestCount(compaction) === 1) return { text: `${share}% of the model's output limit` };
  // Pi reports the sum of the compaction's requests; no single request used more.
  return { text: `at most ${Math.min(PERCENT, share)}% of the model's output limit in one request` };
}

function lastAttemptFact(attempt: Attempt): Fact {
  const value: FactSegment[] = [];
  if (attempt.trigger !== null) value.push({ text: attempt.trigger });
  if (attempt.startedAt !== null) value.push({ text: formatDuration(attempt.endedAt - attempt.startedAt) });
  if (attempt.usage !== null) {
    value.push({ text: usageText(attempt.usage) });
    if (attempt.usage.cost > 0) value.push({ text: formatMoney(attempt.usage.cost) });
  } else if (attempt.outcome !== "aborted") value.push({ text: "usage not recorded" });
  if (attempt.lengthRetries !== null && attempt.lengthRetries > 0) value.push({ text: plural(attempt.lengthRetries, "cut-off retry", "cut-off retries") });
  if (!attempt.recorded) value.push({ text: "trigger and duration not recorded" });
  if (value.length === 0) value.push({ text: "nothing recorded" });
  return { label: attempt.outcome === "ok" ? "Last" : attempt.outcome === "failed" ? "Failed" : "Aborted", value };
}

/** The summary now stored on the branch: every part of the row is about the compaction that wrote it, whatever was attempted since. */
function summaryFact(status: CompactionStatus): Fact | null {
  const { lastOk } = status.statistics;
  if (lastOk === null || lastOk.summary === null) return null;
  const { modelChars, listChars } = lastOk.summary;
  const limit = status.resolution === null ? null : status.resolution.summaryTokens.value;
  // The limit applies to the text the model writes; Pi appends the file lists afterwards.
  const size = limit === null ? `model text ${formatCompact(modelChars)} characters`
    : limit === 0 ? `model text ${formatCompact(modelChars)} characters, no limit set`
    : `model text ${formatCompact(modelChars)} of ${formatCompact(limit * CHARS_PER_TOKEN)} characters`;
  const value: FactSegment[] = [{ text: size, ...(limit !== null && limit > 0 && modelChars > limit * CHARS_PER_TOKEN ? { state: "attention" as const } : {}) }];
  if (listChars > 0) value.push({ text: `file lists ${formatCompact(listChars)}` });
  const share = outputShare(lastOk);
  if (share !== null) value.push(share);
  return { label: "Summary", value };
}

function branchGroup(statistics: BranchStatistics): Fact[] {
  if (statistics.attempts.length === 0 && statistics.unreadable === 0) return [];
  const branch: FactSegment[] = [{ text: plural(statistics.compactions, "compaction", "compactions") }];
  if (statistics.failed > 0) branch.push({ text: plural(statistics.failed, "failed attempt", "failed attempts") });
  if (statistics.aborted > 0) branch.push({ text: `${formatCount(statistics.aborted)} aborted` });
  if (statistics.cutOffRetries > 0) branch.push({ text: plural(statistics.cutOffRetries, "cut-off retry", "cut-off retries") });
  if (statistics.unreadable > 0) branch.push({ text: plural(statistics.unreadable, "attempt record", "attempt records") + " not readable", state: "attention" });
  const facts: Fact[] = [{ label: "Branch", value: branch }];
  const spent: FactSegment[] = [];
  if (statistics.costOk > 0) spent.push({ text: `${formatMoney(statistics.costOk)} on summaries` });
  if (statistics.costFailed > 0) spent.push({ text: `${formatMoney(statistics.costFailed)} on failed attempts` });
  if (statistics.durationMs > 0) spent.push({ text: `${formatDuration(statistics.durationMs)} compacting` });
  if (spent.length > 0) facts.push({ label: "Spent", value: spent });
  const sizes = statistics.summaryChars;
  if (sizes !== null) {
    const value: FactSegment[] = statistics.compactions === 1 ? [{ text: `${formatCompact(sizes.now)} characters` }]
      : [{ text: `${formatCompact(sizes.first)} characters at the first` }];
    if (statistics.compactions > 1) {
      if (sizes.peak > sizes.now && sizes.peak > sizes.first) value.push({ text: `peak ${formatCompact(sizes.peak)}` });
      value.push({ text: `${formatCompact(sizes.now)} now` });
    }
    facts.push({ label: "Summary size", value });
  }
  return facts;
}

/** State first, then the last attempt, the settings with where each comes from, and the branch's totals. */
export function compactionFacts(status: CompactionStatus): { state: FactsState; groups: FactGroup[] } {
  const { statistics, resolution, now } = status;
  const { failing, last, lastOk } = statistics;
  const threshold = resolution === null ? null : resolution.compactAt.thresholdTokens;
  const window = status.model !== null && status.model.contextWindow > 0 ? status.model.contextWindow : null;

  let state: FactsState;
  const stateFact: FactSegment[] = [];
  if (status.fault !== null) {
    state = { text: "attention · settings fault", state: "attention" };
    stateFact.push({ text: "settings fault: nothing given to Pi", state: "attention" }, { text: status.fault, state: "attention" });
    if (failing !== null) stateFact.push({ text: "last automatic attempt failed", state: "attention" });
  } else if (failing !== null) {
    state = { text: "attention · last attempt failed", state: "attention" };
    stateFact.push({ text: "last automatic attempt failed", state: "attention" }, { text: failureText(failing) }, { text: formatAgo(failing.endedAt, now) });
  } else {
    const on = status.enabled;
    state = on ? { text: threshold === null ? "ok" : `ok · next at ${formatCompact(threshold)}`, state: "ok" } : { text: "automatic compaction off", state: "settled" };
    stateFact.push(on ? { text: "ok", state: "ok" } : { text: "automatic compaction off (settings.json)", state: "settled" });
    if (lastOk === null) stateFact.push({ text: "no compaction on this branch yet" }, { text: "/compact starts one" });
    else stateFact.push({ text: `last ${formatAgo(lastOk.endedAt, now)}` }, { text: `${formatCount(statistics.compactions)} on this branch` });
  }

  const first: Fact[] = [{ label: "State", value: stateFact }];
  if (status.resumeAtTokens !== null && failing !== null) {
    first.push({ label: "Next", value: [{ text: `automatic attempt when the context reaches ${formatCompact(status.resumeAtTokens)}` }, { text: "/compact tries now" }] });
  }
  const over = status.enabled && status.tokens !== null && threshold !== null && status.tokens > threshold;
  const context: FactSegment[] = window === null ? [{ text: "model context capacity unknown" }]
    : [{ text: `${status.tokens === null ? "unknown" : formatCompact(status.tokens)} / ${formatCompact(window)} tokens`, ...(over ? { state: "attention" as const } : {}) }];
  if (window !== null && threshold !== null) context.push({ text: status.enabled ? `compacts at ${formatCompact(threshold)}` : `/compact only (threshold ${formatCompact(threshold)} not used)` });
  first.push({ label: "Context", value: context });
  if (last !== null) first.push(lastAttemptFact(last));
  const summary = summaryFact(status);
  if (summary !== null) first.push(summary);

  const settings: Fact[] = resolution !== null ? settingsGroup(status, resolution) : [{ label: "Settings", value: [
    { text: "Pi uses settings.json alone until the fault is repaired" }, ...settingsPaths(status).map((text) => ({ text })),
  ] }];
  return { state, groups: [first, settings, branchGroup(statistics)] };
}

/** The facts of the status pane that the /pony overview repeats: how it is doing, when the next attempt comes, how full the context is. */
const OVERVIEW_FACTS: ReadonlySet<string> = new Set(["State", "Next", "Context"]);

/** The status pane's state and its first facts, for the row and the widget of the /pony overview. */
export function compactionOverview(status: CompactionStatus): PonySummary {
  const { state, groups } = compactionFacts(status);
  return { state, facts: [groups[0].filter((fact) => OVERVIEW_FACTS.has(fact.label))] };
}

function pathInProject(status: CompactionStatus): string {
  const inside = relative(status.cwd, status.projectPath);
  return inside.startsWith("..") || isAbsolute(inside) ? homeRelative(status.projectPath, status.home) : inside;
}

function settingsPaths(status: CompactionStatus): string[] {
  return [homeRelative(status.globalPath, status.home), `project ${pathInProject(status)}${status.projectTrusted ? "" : " (ignored: untrusted)"}`,
    `model defaults ${homeRelative(status.defaultsPath, status.home)}`];
}

interface TableColumn {
  header: string;
  align: "left" | "right";
  /** Dropped first when the table is too wide: the highest number goes first; 0 always stays. */
  drop: number;
  cell(attempt: Attempt, timeZone: string | undefined): string;
}

const NOT_RECORDED = "·";
const COLUMN_GAP = "  ";
/** Zero in a table is a dot, like a value that was not recorded. */
const amount = (value: number | null | undefined): string => value === null || value === undefined || value === 0 ? NOT_RECORDED : formatCompact(value);

const COLUMNS: readonly TableColumn[] = [
  { header: "#", align: "left", drop: 0, cell: (attempt) => attempt.ordinal === null ? "" : String(attempt.ordinal) },
  { header: "when", align: "left", drop: 0, cell: (attempt, timeZone) => formatInstant(attempt.endedAt, timeZone) },
  { header: "trigger", align: "left", drop: 6, cell: (attempt) => attempt.trigger ?? NOT_RECORDED },
  { header: "result", align: "left", drop: 0, cell: resultText },
  { header: "in", align: "right", drop: 5, cell: (attempt) => amount(attempt.usage === null ? null : tokensIn(attempt.usage)) },
  { header: "out", align: "right", drop: 2, cell: (attempt) => amount(attempt.usage?.output) },
  { header: "thinking", align: "right", drop: 7, cell: (attempt) => amount(attempt.usage?.reasoning) },
  { header: "summary", align: "right", drop: 4, cell: (attempt) => amount(attempt.summary === null ? null : totalChars(attempt.summary)) },
  { header: "took", align: "right", drop: 3, cell: (attempt) => attempt.startedAt === null ? NOT_RECORDED : formatDuration(attempt.endedAt - attempt.startedAt) },
  { header: "cost", align: "right", drop: 1, cell: (attempt) => attempt.usage === null || attempt.usage.cost === 0 ? NOT_RECORDED : formatMoney(attempt.usage.cost) },
];

/**
 * The attempts, newest first, as lines no wider than `width`. Secondary columns are dropped whole
 * when the table does not fit, and named; number, time and result stay.
 */
export function attemptsTable(attempts: readonly Attempt[], width: number, timeZone: string | undefined): string[] {
  const newestFirst = [...attempts].reverse();
  const cells = COLUMNS.map((column) => [column.header, ...newestFirst.map((attempt) => column.cell(attempt, timeZone))]);
  const widths = cells.map((column) => Math.max(...column.map((cell) => visibleWidth(cell))));
  const shown = new Set(COLUMNS.map((_column, index) => index));
  const tableWidth = (): number => [...shown].reduce((sum, index) => sum + widths[index], 0) + COLUMN_GAP.length * (shown.size - 1);
  const droppable = COLUMNS.map((column, index) => ({ index, drop: column.drop })).filter((item) => item.drop > 0).sort((left, right) => right.drop - left.drop);
  const hidden: string[] = [];
  for (const { index } of droppable) {
    if (tableWidth() <= width) break;
    shown.delete(index);
    hidden.push(COLUMNS[index].header);
  }
  const lines = cells[0].map((_cell, row) => COLUMNS.map((column, index) => ({ column, index })).filter(({ index }) => shown.has(index))
    .map(({ column, index }) => column.align === "right" ? cells[index][row].padStart(widths[index]) : cells[index][row].padEnd(widths[index]))
    .join(COLUMN_GAP).trimEnd());
  if (hidden.length > 0) lines.push(`hidden at this width: ${hidden.join(", ")}`);
  return lines;
}

function layerSummary(fields: object): string {
  const names: Readonly<Record<string, string>> = { compactAt: "compact at", summaryTokens: "summary limit", thinkingLevel: "thinking", keepRecentTokens: "keep recent" };
  const set = Object.keys(fields).map((key) => names[key] ?? key);
  return set.length === 0 ? "none" : `sets ${set.join(", ")}`;
}

/** The complete text behind `d`: every attempt on the branch and where the settings come from. */
export function compactionDetails(status: CompactionStatus, width: number): string {
  const { statistics, resolution } = status;
  const lines: string[] = statistics.attempts.length === 0 ? ["No compaction attempt on this branch yet. /compact starts one."] : [
    "Attempts on this branch, newest first. Summary sizes in characters; a dot is a value that was not recorded "
      + "(compactions made before this extension was loaded have no trigger and no duration, and their failed attempts are not listed).",
    "",
    ...attemptsTable(statistics.attempts, width, status.timeZone),
  ];
  lines.push("");
  if (status.fault !== null || resolution === null) {
    lines.push(`Settings fault: ${status.fault ?? "settings not read"}. Pi uses settings.json alone until it is repaired.`);
    lines.push(`Settings files: ${settingsPaths(status).join("; ")}.`);
    return lines.join("\n");
  }
  const { compactAt, summaryTokens, thinkingLevel, keepRecentTokens, layers, model } = resolution;
  const managed = managedSourceText(compactAt.managedSource, model.id);
  const threshold = compactAt.thresholdTokens === null ? formatCompactAt(compactAt.value) : formatCompact(compactAt.thresholdTokens);
  const thinking = thinkingLevel.value === "session" ? `at ${formatSummaryThinking("session")}` : thinkingLevel.value;
  lines.push(`Settings in force: compact at ${threshold} (${originText(compactAt.origin, managed)}), `
    + `summary limit ${formatSummaryTokens(summaryTokens.value)} (${originText(summaryTokens.origin, "settings.json")}), `
    + `thinking ${thinking} (${originText(thinkingLevel.origin, "settings.json")}), `
    + `keep recent ${formatCompact(keepRecentTokens.value)} (${originText(keepRecentTokens.origin, "settings.json")}).`);
  for (const passed of compactAt.passedOver) {
    lines.push(`Passed over: compact at ${formatCompact(passed.tokens)} (${originText(passed.origin, `default for ${model.id}`)}); the window of ${formatCompact(model.contextWindow)} cannot hold it.`);
  }
  lines.push(`This session: ${layerSummary(layers.session)}. Project settings: ${pathInProject(status)} (${status.projectTrusted ? layerSummary(layers.project) : "ignored: untrusted"}). `
    + `Global settings: ${homeRelative(status.globalPath, status.home)} (${layerSummary(layers.global)}). `
    + `Model defaults: ${homeRelative(status.defaultsPath, status.home)}.`);
  return lines.join("\n");
}

/** The status as text, for where there is no terminal UI. */
export function compactionText(status: CompactionStatus, width: number): string {
  const facts = compactionFacts(status);
  const lines = [`Compaction: ${facts.state.text}`];
  for (const group of facts.groups) for (const fact of group) lines.push(`${fact.label}: ${fact.value.map((segment) => segment.text).join(" · ")}`);
  return `${lines.join("\n")}\n\n${compactionDetails(status, width)}`;
}

export type CompactionStatusHost = Pick<FactsViewOptions, "theme" | "keys" | "rows" | "requestRender" | "close">;

/** The one status pane: facts first, the attempts table behind `d`. */
export function compactionStatusView(status: CompactionStatus, host: CompactionStatusHost): FactsView {
  const facts = compactionFacts(status);
  return new FactsView({ ...host, title: "Compaction", state: facts.state, facts: () => facts.groups, details: (width) => compactionDetails(status, width) });
}

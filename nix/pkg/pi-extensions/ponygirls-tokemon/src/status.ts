/**
 * ponygirls-tokemon — one-line quota summary for the editor's top-right
 * border: the current provider's limited windows with short bars. Published
 * through setWidget under the "tokemon" key (borderTopRight, one line).
 * Last known shared quota values remain visible with an explicit stale age.
 * Bars take their window state's colour, as in the /tokemon table.
 */

import { formatAgo, formatCount, type Fact, type FactSegment, type FactsState, type PonySummary, type UiState } from "@ponygirls/pi-ui";
import { formatResets, formatUsedLimit, sortResults, usedPercent, windowState, type WindowState } from "./format.ts";
import { staleLabel } from "./freshness.ts";
import type { QuotaWindow } from "./quota.ts";
import type { QueryResult, QuotaReport } from "./service.ts";
import { NOTE_SEPARATOR, styleBar, type TableStyle } from "./table.ts";

const BAR_WIDTH = 5;

function fraction(used: number | null, limit: number | null): number | null {
  if (used === null || limit === null || limit <= 0) return null;
  return used / limit;
}

/** A window's short name: the trailing duration ("primary (5h)" to "5h"), else the full name. */
function shortName(name: string): string {
  return /\(([^()]*)\)\s*$/.exec(name)?.[1] ?? name;
}

/** Compact reset countdown ("1:30", "5d:09:57"), or null when there is none to show. */
function countdown(resetsAt: Date | null, now: Date): string | null {
  if (resetsAt === null) return null;
  const seconds = Math.trunc((resetsAt.getTime() - now.getTime()) / 1000);
  if (seconds <= 0) return null;
  const minutes = Math.floor(seconds / 60);
  const hours = Math.floor(minutes / 60);
  const mm = String(minutes % 60).padStart(2, "0");
  if (hours >= 24) return `${Math.floor(hours / 24)}d:${String(hours % 24).padStart(2, "0")}:${mm}`;
  if (hours > 0) return `${hours}:${mm}`;
  return `${minutes}:${String(seconds % 60).padStart(2, "0")}`;
}

/** The line in a style; its text does not depend on the style. */
export type QuotaLine = (style: TableStyle) => string;

function windowSegment(window: QuotaWindow, now: Date, style: TableStyle): string | null {
  if (window.unlimited) return null;
  const used = fraction(window.used, window.limit);
  if (used === null) return `{${shortName(window.name)}/${formatUsedLimit(window)}}`;
  const filled = Math.round(Math.min(used, 1) * BAR_WIDTH);
  const bar = styleBar(style, windowState(window), "█".repeat(filled) + "░".repeat(BAR_WIDTH - filled));
  const resets = countdown(window.resetsAt, now);
  return `{${shortName(window.name)}${resets === null ? "" : `/${resets}`} [${bar} ${Math.round(used * 100)}%]}`;
}

export function quotaLine(provider: string, results: QueryResult[], now: Date): QuotaLine | null {
  const row = sortResults(results).find((r) => r.target.provider === provider);
  if (!row || row.rateLimited || row.error !== null) return null;
  const windows = row.snapshot?.windows ?? [];
  if (windows.length === 0) return null;
  const stale = staleLabel(row, now);
  const suffix = stale === null ? "" : ` ⚠ ${stale}`;
  return (style) => {
    const segments = windows.map((w) => windowSegment(w, now, style)).filter((s): s is string => s !== null);
    if (segments.length === 0) return `${provider} unlimited${suffix}`;
    return `${provider} ${segments.join(" ")}${suffix}`;
  };
}

/** Window states from the worst to the best. */
const WORST_FIRST: readonly WindowState[] = ["EXHAUSTED", "low", "ok", "unlimited"];
/** A window's state in the /pony overview, as its bar is coloured on the border; an unlimited window carries none. */
const OVERVIEW_STATE: Readonly<Record<WindowState, UiState | null>> = { EXHAUSTED: "error", low: "attention", ok: "ok", unlimited: null };
/** Providers the /pony overview lists. */
const OVERVIEW_PROVIDERS = 3;
/** A window's name can be the provider's own text; the overview cuts a longer one. */
const OVERVIEW_NAME_LIMIT = 80;

/** A provider's account with the worst of its windows. */
interface WorstWindow {
  result: QueryResult;
  window: QuotaWindow;
}

/** The worse state first, then the larger share of the limit; a window without a known share is last among its state. */
function worseFirst(a: QuotaWindow, b: QuotaWindow): number {
  const byState = WORST_FIRST.indexOf(windowState(a)) - WORST_FIRST.indexOf(windowState(b));
  if (byState !== 0) return byState;
  const shareA = fraction(a.used, a.limit);
  const shareB = fraction(b.used, b.limit);
  if (shareA === null || shareB === null) return shareA === shareB ? 0 : shareA === null ? 1 : -1;
  return shareB - shareA;
}

/** The used share of the limit (`62%`), else what the pane's Used / limit cell says. */
function usageText(window: QuotaWindow): string {
  const percent = usedPercent(window);
  return percent === null ? formatUsedLimit(window) : `${percent}%`;
}

function providerFact({ result, window }: WorstWindow, now: Date): Fact {
  const name = window.name.length <= OVERVIEW_NAME_LIMIT ? window.name : `${window.name.slice(0, OVERVIEW_NAME_LIMIT - 1)}…`;
  const text = `${name} ${usageText(window)}`;
  const state = OVERVIEW_STATE[windowState(window)];
  const value: FactSegment[] = [state === null ? { text } : { text, state }];
  // As on the border: a reset that is due has no countdown.
  if (countdown(window.resetsAt, now) !== null) value.push({ text: `resets in ${formatResets(window, now)}` });
  const stale = staleLabel(result, now);
  if (stale !== null) value.push({ text: stale });
  return { label: result.target.provider, value };
}

/** A state without quota data: what it is and how data gets there. */
function emptyOverview(text: string, remedy: string): PonySummary {
  return { state: { text, state: "settled" }, facts: [[{ label: "State", value: [{ text, state: "settled" }, { text: remedy }] }]] };
}

/**
 * The /pony overview's row and widget from the report the border widget holds (`null`: none yet). The row is as bad
 * as the worst window of any provider; the widget lists up to three providers, worst first, each with its worst
 * window, and the report's age. A provider whose query failed or was rate limited has no window: it is counted beside
 * the age, in the pane's words, and it is the row's state only when no provider has a window.
 */
export function quotaOverview(report: QuotaReport | null, now: Date): PonySummary {
  if (report === null) return emptyOverview("no report yet", "the providers are queried at each turn end");
  if (report.results.length === 0) return emptyOverview("no provider configured", "/login adds one");
  const errors = report.results.filter((result) => !result.rateLimited && result.error !== null).length;
  const rateLimited = report.results.filter((result) => result.rateLimited).length;
  const failed: FactSegment[] = [];
  if (errors > 0) failed.push({ text: `${formatCount(errors)} error${errors === 1 ? "" : "s"}`, state: "error" });
  if (rateLimited > 0) failed.push({ text: `${formatCount(rateLimited)} rate limited`, state: "attention" });
  const updated: Fact = { label: "Updated", value: [{ text: formatAgo(report.refreshedAt.getTime(), now.getTime()) }, ...failed] };

  const ranked = sortResults(report.results)
    .flatMap((result): WorstWindow[] => {
      const worst = [...(result.snapshot?.windows ?? [])].sort(worseFirst)[0];
      return worst === undefined ? [] : [{ result, window: worst }];
    })
    .sort((a, b) => worseFirst(a.window, b.window));
  const worst = ranked[0];
  if (worst === undefined) {
    const text = "no quota data";
    const state: UiState = errors > 0 ? "error" : "settled";
    return {
      state: { text: [text, ...failed.map((segment) => segment.text)].join(NOTE_SEPARATOR), state },
      facts: [[{ label: "State", value: [{ text, state }, { text: "i in /tokemon shows every provider" }] }, updated]],
    };
  }
  const states = report.results.flatMap((result) => (result.snapshot?.windows ?? []).map(windowState));
  const exhausted = states.filter((state) => state === "EXHAUSTED").length;
  const low = states.filter((state) => state === "low").length;
  const lowText = `${formatCount(low)} low`;
  const state: FactsState = exhausted > 0 ? { text: [`${formatCount(exhausted)} exhausted`, ...(low > 0 ? [lowText] : [])].join(NOTE_SEPARATOR), state: "error" }
    : low > 0 ? { text: lowText, state: "attention" }
    : { text: `${worst.result.target.provider} ${usageText(worst.window)}`, state: "ok" };
  return { state, facts: [[...ranked.slice(0, OVERVIEW_PROVIDERS).map((entry) => providerFact(entry, now)), updated]] };
}

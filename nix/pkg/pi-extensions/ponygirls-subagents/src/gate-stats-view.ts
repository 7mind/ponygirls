import { Key, matchesKey, visibleWidth, wrapTextWithAnsi, type TuiMouseEvent } from "@earendil-works/pi-tui";
import {
  HINT, KEY, MARKER_WIDTH, ReadOnlyBodyPager, columnCells, columnHeader, formatCompact, formatCount,
  frameRule, frameTitle, hintAt, keyHints, type BodyPagerHost, type Column, type KeyHint, type PanelParts, type Span, type UiTheme,
} from "@ponygirls/pi-ui";
import { WINDOWS } from "../../ponygirls-model-stats-state.ts";
import { formatDuration } from "../../ponygirls-historian/src/duration.ts";
import { DEFAULT_GATE_COUNT, gatePeriods, roundLabel, type Amount, type GateHistoryReader, type GateSummary } from "./gate-stats.ts";

export const STATS_ARG = "stats";
const GAP = 2;
const TABLE_WIDTH = 70;
const PERCENT = new Intl.NumberFormat("en-US", { style: "percent", maximumFractionDigits: 0 });
const USD = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD" });
const OUTCOMES = new Map([
  ["passed", "passed"], ["review_limit_reached", "at limit"], ["gate_blocked", "blocked"],
  ["gate_error", "gate errors"], ["gate_bypassed", "bypassed"], ["candidate_superseded", "superseded"],
  ["failed", "failed"], ["interrupted", "interrupted"], ["uncertain", "uncertain"], ["budget_exceeded", "over budget"],
]);

export function statsCount(argument: string): number | undefined {
  const [name, count, extra] = argument.trim().split(/\s+/);
  if (name !== STATS_ARG || extra !== undefined) return undefined;
  if (count === undefined) return DEFAULT_GATE_COUNT;
  return /^[1-9]\d*$/.test(count) && Number.isSafeInteger(Number(count)) ? Number(count) : undefined;
}

function fraction(n: number, total: number): string {
  return `${formatCount(n)}/${formatCount(total)} (${PERCENT.format(n / total)})`;
}

function tokens(amount: Amount): string {
  if (!amount.missingTokens) return formatCompact(amount.tokens);
  return amount.tokens > 0 ? `${formatCompact(amount.tokens)}*` : "—";
}

function price(amount: Amount): string {
  if (amount.missingCost && amount.cost === 0) return "—";
  const cost = amount.cost > 0 && amount.cost < 0.01 ? "<$0.01" : USD.format(amount.cost);
  return cost + (amount.missingCost ? "*" : "");
}

function share(amount: number, total: number, missing: boolean): string {
  return missing || !total ? "—" : PERCENT.format(amount / total);
}

/** If the entire row cannot fit, keep the numbers by wrapping labelled fields instead. */
function table(theme: UiTheme, width: number, headers: string[], rows: string[][], fractions: number[]): string[] {
  const columns = headers.map((header, i): Column => ({
    header, align: i ? "right" : "left", width: Math.max(visibleWidth(header), ...rows.map(row => visibleWidth(row[i]!))),
  }));
  const space = Math.min(TABLE_WIDTH, width) - columns.reduce((n, c) => n + c.width, GAP * (columns.length - 1));
  const gutter = " ".repeat(MARKER_WIDTH);
  if (space < 0) {
    return rows.flatMap(row => wrapTextWithAnsi(row.map((cell, i) => `${theme.fg("muted", headers[i]!)} ${cell}`).join("  "), width).map(line => gutter + line));
  }
  columns[0]!.width += space;
  const chart = columns[0]!.width - 5;
  const lines = rows.map((row, i) => {
    const ratio = fractions[i];
    if (ratio !== undefined && chart > 0) {
      const fill = Math.round(ratio * chart);
      row[0] = row[0]!.padStart(2) + "   " + theme.fg("muted", "━".repeat(fill)) + theme.fg("dim", "─".repeat(chart - fill));
    }
    return gutter + columnCells(columns, row, GAP);
  });
  return [columnHeader(theme, columns, GAP), ...lines];
}

export function gateReport(theme: UiTheme, width: number, summary: GateSummary, unreadable: number): string[] {
  const s = summary;
  const gutter = " ".repeat(MARKER_WIDTH);
  const room = Math.max(1, width - MARKER_WIDTH);
  const body: string[] = [];
  const line = (value: string) => body.push(...wrapTextWithAnsi(value, room).map(part => gutter + part));
  const muted = (value: string) => theme.fg("muted", value);
  const dot = theme.fg("dim", " · ");
  if (unreadable) line(theme.fg("warning", `Incomplete history: ${formatCount(unreadable)} unreadable session(s).`));
  if (!s.count) {
    line(muted("No completed gated tasks in this period. Choose another period or finish a gated task."));
    return body;
  }
  const outcomes = [...OUTCOMES].flatMap(([key, label]) => {
    const n = s.outcomes.get(key);
    return n ? [theme.fg(key === "passed" ? "success" : "warning", `${formatCount(n)} ${label}`)] : [];
  });
  const other = [...s.outcomes].reduce((n, [key, count]) => n + (OUTCOMES.has(key) ? 0 : count), 0);
  if (other) outcomes.push(theme.fg("warning", `${formatCount(other)} other`));
  line([theme.bold(`${formatCount(s.count)} gated ${s.count === 1 ? "task" : "tasks"}`), ...outcomes].join(dot));
  line(muted("First pass ") + fraction(s.firstPassed, s.count) + (s.repeated ? dot + muted("Re-review pass ") + fraction(s.repeatPassed, s.repeated) : ""));
  body.push("", ...table(theme, room, ["Rounds per task", "Tasks", "Share", "Passed"], s.distribution.map(group => [
    roundLabel(group.rounds), formatCount(group.tasks), PERCENT.format(group.tasks / s.count), group.passed ? formatCount(group.passed) : theme.fg("dim", "·"),
  ]), s.distribution.map(group => group.tasks / s.count)));
  const zero = theme.fg("dim", "·");
  const work = (name: string, value: Amount) => [
    name, value.tokens || value.missingTokens ? tokens(value) : zero,
    value.tokens || s.total.missingTokens ? share(value.tokens, s.total.tokens, s.total.missingTokens) : zero,
    value.cost || value.missingCost ? price(value) : zero,
    value.cost || s.total.missingCost ? share(value.cost, s.total.cost, s.total.missingCost) : zero,
  ];
  body.push("", ...table(theme, room, ["Work", "Tokens", "Share", "Est. cost", "Share"], [
    work("Initial work", s.initial), work("Repairs", s.repairs), work("Reviewers", s.reviewers),
    ["Total", tokens(s.total), "", price(s.total), ""].map(value => value ? theme.bold(value) : ""),
  ], []));
  if (s.repeated) {
    const portion = share(s.repeats.cost, s.reviewers.cost, s.reviewers.missingCost);
    line(muted("Rounds 2+   ") + `${tokens(s.repeats)} tokens` + dot + price(s.repeats) + (portion === "—" ? "" : muted(` (${portion} of review cost)`)));
  }
  if (s.missingPrices) {
    const missing = s.missingUsage ? ` · missing usage: ${formatCount(s.missingUsage)}` : "";
    line(theme.fg("warning", `* Partial totals · missing prices: ${formatCount(s.missingPrices)}/${formatCount(s.count)}${missing} · — unavailable`));
  }
  if (s.timing) {
    body.push("");
    const sample = s.timing.count === s.count ? "" : ` (${formatCount(s.timing.count)})`;
    line(muted(`First round → finish${sample}   p50 `) + formatDuration(s.timing.p50) + muted("   p90 ") + formatDuration(s.timing.p90));
  }
  return body;
}

interface GateStatsOptions extends BodyPagerHost {
  theme: UiTheme;
  history: GateHistoryReader;
  now(): number;
  count: number;
  back: boolean;
}

export class GateStatsPane extends ReadOnlyBodyPager<GateStatsOptions> {
  private readonly labels: string[];
  private readonly controller = new AbortController();
  private period = 0;
  private tabs: Span[] = [];
  private periods: GateSummary[] = [];
  private unreadable = 0;
  private loading = false;
  private status = "";

  constructor(options: GateStatsOptions) {
    super(options);
    this.labels = [`Last ${formatCount(options.count)}`, ...WINDOWS.map(window => window.label)];
    void this.load();
  }

  dispose(): void { this.controller.abort(); }

  private async load(): Promise<void> {
    const { signal } = this.controller;
    if (this.loading || signal.aborted) return;
    this.loading = true;
    this.status = "Reading gate history…";
    this.periods = [];
    this.scroll.scrollToStart();
    try {
      const history = await this.options.history.read(signal, (done, count) => {
        this.status = `Reading gate history… ${formatCount(done)}/${formatCount(count)} sessions`;
      });
      if (signal.aborted) return;
      this.unreadable = history.unreadable;
      this.periods = gatePeriods(history, this.options.count, this.options.now());
    } catch {
      this.status = "Cannot read gate history. Check access to the profile’s subagents directory.";
    } finally {
      this.loading = false;
      if (!signal.aborted) this.options.requestRender();
    }
  }

  protected renderParts(width: number): PanelParts {
    const { theme, back } = this.options;
    const title = frameTitle(theme, width, { title: "Gate reviews", tabs: { labels: this.labels, active: this.period } }, "none");
    if (!this.isMeasuring) this.tabs = title.tabSpans;
    const summary = this.periods[this.period];
    const body = summary ? gateReport(theme, width, summary, this.unreadable) : wrapTextWithAnsi(theme.fg(this.loading ? "muted" : "error", this.status), width);
    const hints: KeyHint[] = [{ key: KEY.tab, action: "period" }];
    if (!this.loading) hints.push({ key: "r", action: "refresh" });
    if (body.length > this.bodyHeight(this.options.rows() - 3)) hints.push(HINT.scroll);
    hints.push(back ? HINT.back : HINT.close);
    return { header: [title.line], body, footer: [frameRule(theme, width), ...keyHints(theme, width, hints).lines] };
  }

  private select(index: number): void {
    this.period = (index + this.labels.length) % this.labels.length;
    this.scroll.scrollToStart();
    this.options.requestRender();
  }

  protected override handleBodyInput(data: string): void {
    if (matchesKey(data, Key.tab) || matchesKey(data, Key.right)) this.select(this.period + 1);
    else if (matchesKey(data, "shift+tab") || matchesKey(data, Key.left)) this.select(this.period - 1);
    else if (data === "r") void this.load();
    else super.handleBodyInput(data);
  }

  override handleMouse(event: TuiMouseEvent): ReturnType<ReadOnlyBodyPager<GateStatsOptions>["handleMouse"]> {
    if (event.type === "click" && event.button === "left" && event.y === 0) {
      const tab = hintAt(this.tabs, event.x);
      if (tab !== undefined) this.select(tab);
      return { handled: true, target: { component: this, originX: event.screenX - event.x, originY: event.screenY - event.y, width: event.width, height: event.height } };
    }
    return super.handleMouse(event);
  }
}

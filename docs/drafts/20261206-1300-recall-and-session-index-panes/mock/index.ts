// A mockup, not a part of any extension: it shows the proposed panes of the note beside this directory through the
// components that Pi's extensions really use. Nothing here reads an index, a settings file or a session, and
// nothing calls a tool: every value is a fixed one of the state that a command names.
//
//   /mock-recall STATE              the proposed pane /recall (tabs Sources and Stats; ? opens the legend)
//   /mock-session-index STATE       the proposed status pane /session-index
//   /mock-session-settings STATE    the proposed settings pane /session-index settings
//
// The settings pane is the real ScopedSettingsView over the real ScopedSettingsController, with layers held in
// memory, so staging, the closed row and saving behave as in a real pane. The status pane is the real FactsView.
// The pane /recall is a view of the mockup's own, made of the shared parts that the web search pane is made of
// (PanelLayout, frameTitle, columnHeader, columnCells, listRow, keyHints) and with that pane's rules for a table.
import { join } from "node:path";
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { Key, decodeKittyPrintable, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import { ScopedSettingsController, scopedBooleanField, type ScopedSettingChange, type ScopedSettingsScope, type ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import {
  CustomViewToggle, FactsView, HINT, KEY, MARKER_WIDTH, PanelLayout, ScopedSettingsView, columnCells, columnHeader, formatCount, frameRule, frameTitle, keyHints, listRow,
  stateColor, type Column, type Fact, type FactGroup, type FactSegment, type KeyHint, type PanelParts, type UiState, type UiTheme,
} from "@ponygirls/pi-ui";

// ---- /recall ---------------------------------------------------------------------------------------------------

/** What `pi.getAllTools()` and `pi.getActiveTools()` say of a source's tool, as the pane would read them when it opens. */
type Exposure = "direct" | "deferred" | "hidden" | null;
type Outcome = "ok" | "empty" | "failed" | "timeout" | "n/a";
/** What the calls of the tool `recall` came to for one source in this session; kept in memory, no query and no hit. */
interface SourceStats { ok: number; empty: number; failed: number; timeout: number; notApplicable: number; active: number; last: Outcome | null; lastAgo: string; lastSeconds: number | null }
interface Source { name: string; tool: string; exposure: Exposure; active: boolean; stats: SourceStats | null }

const QUIET: SourceStats = { ok: 0, empty: 0, failed: 0, timeout: 0, notApplicable: 0, active: 0, last: null, lastAgo: "", lastSeconds: null };
const stats = (ok: number, empty: number, failed: number, timeout: number, notApplicable: number, last: Outcome, lastAgo: string, lastSeconds: number | null): SourceStats =>
  ({ ok, empty, failed, timeout, notApplicable, active: 0, last, lastAgo, lastSeconds });
/** The sources in the order of the tool's answer (proposal 5.3), each with the tool its adapter calls. */
const SOURCES: readonly Pick<Source, "name" | "tool">[] = [
  { name: "Haystack", tool: "mcp__haystack__retrieve" }, { name: "Historian", tool: "historian_recall" }, { name: "Session index", tool: "session_recall" },
  { name: "Chronicle", tool: "mcp__chronicle__search_sessions" }, { name: "Context archive", tool: "context_recall" }, { name: "Manure", tool: "mcp__manure__search" },
  { name: "Blabber", tool: "blabber" },
];
const TYPICAL: readonly [Exposure, boolean][] = [["direct", true], ["hidden", false], [null, false], ["deferred", false], ["direct", true], ["deferred", false], ["hidden", false]];
const sourcesOf = (tools: readonly [Exposure, boolean][], observed: readonly (SourceStats | null)[]): Source[] =>
  SOURCES.map((source, index) => ({ ...source, exposure: tools[index][0], active: tools[index][1], stats: observed[index] }));
const RECALL_STATES: Readonly<Record<string, Source[]>> = {
  // The recall extension is loaded and no source's tool is registered.
  none: sourcesOf(SOURCES.map(() => [null, false]), SOURCES.map(() => null)),
  // A usual session before the model has called recall: two sources withdrawn by their extensions, one not installed.
  fresh: sourcesOf(TYPICAL, SOURCES.map(() => null)),
  // After some calls: Chronicle failed last, Manure ran into its bound once, the archive could not apply a date.
  used: sourcesOf(TYPICAL, [stats(9, 2, 0, 0, 0, "ok", "2m ago", 0.4), null, null, stats(7, 1, 3, 0, 0, "failed", "2m ago", 1.9), stats(4, 5, 0, 0, 2, "n/a", "2m ago", null),
    stats(6, 4, 0, 1, 0, "empty", "2m ago", 0.8), null]),
  // Every source installed and available, with every counter in use: the full table.
  full: sourcesOf(SOURCES.map((_source, index) => [index % 2 === 0 ? "direct" : "deferred", index % 2 === 0]),
    [stats(1204, 310, 12, 3, 0, "ok", "14s ago", 0.4), stats(980, 512, 0, 0, 22, "empty", "14s ago", 0.1), { ...stats(1100, 402, 8, 4, 0, "ok", "14s ago", 0.6), active: 1 },
      stats(900, 120, 301, 188, 0, "timeout", "14s ago", 15.0), stats(450, 1040, 2, 0, 22, "n/a", "14s ago", null), stats(610, 870, 20, 14, 0, "failed", "14s ago", 2.2),
      stats(77, 1433, 4, 0, 0, "ok", "14s ago", 0.9)]),
};

const RECALL_TABS = ["Sources", "Stats"] as const;
const COLUMN_GAP = 2;
const LEGEND_KEY = "?";
const TAB_HINT: KeyHint = { key: KEY.tab, action: "next tab" };
const TABLE_HINTS: readonly KeyHint[] = [TAB_HINT, HINT.scroll, HINT.page, { key: LEGEND_KEY, action: "legend" }, HINT.close];
const LEGEND_HINTS: readonly KeyHint[] = [HINT.scroll, HINT.page, HINT.back];
const OUTCOME_STATE: Readonly<Record<Outcome, UiState>> = { ok: "ok", empty: "attention", failed: "error", timeout: "attention", "n/a": "settled" };

type Now = "available" | "inactive" | "hidden" | "not installed";
/** A direct tool is callable while it is active; a deferred one whenever it is registered; a hidden one never. */
function nowOf(source: Source): Now {
  if (source.exposure === null) return "not installed";
  if (source.exposure === "hidden") return "hidden";
  return source.exposure === "direct" && !source.active ? "inactive" : "available";
}
const NOW_STATE: Readonly<Record<Now, UiState | null>> = { available: "ok", inactive: "attention", hidden: "attention", "not installed": null };

interface TableColumn { id: string; header: string; align: Column["align"] }
interface Table { columns: readonly TableColumn[]; rows: Record<string, string>[]; dropOrder: readonly string[]; record(row: Record<string, string>, index: number): string }

interface RecallViewOptions { sources: Source[]; tab: number; theme: UiTheme; keys: { matches(data: string, action: "tui.select.cancel"): boolean }; rows(): number; requestRender(): void; close(): void }

class RecallView extends PanelLayout {
  readonly capturesViewportInput = true;
  private readonly options: RecallViewOptions;
  private tab: number;
  private legend = false;

  constructor(options: RecallViewOptions) {
    super((width) => this.parts(width));
    this.options = options;
    this.tab = options.tab;
  }

  private sourcesTable(): Table {
    const t = this.options.theme;
    const quiet = t.fg("dim", "·");
    const rows = this.options.sources.map((source) => {
      const now = nowOf(source), state = NOW_STATE[now];
      return { source: t.fg("text", source.name), tool: t.fg("muted", source.tool), exposure: source.exposure === null ? quiet : t.fg("muted", source.exposure),
        now: state === null ? t.fg("dim", now) : t.fg(stateColor(state), now) };
    });
    return {
      columns: [{ id: "source", header: "SOURCE", align: "left" }, { id: "tool", header: "TOOL", align: "left" }, { id: "exposure", header: "EXPOSURE", align: "left" },
        { id: "now", header: "NOW", align: "left" }],
      rows, dropOrder: ["exposure"],
      record: (row) => [row.source, row.tool, row.now].join(t.fg("dim", " · ")),
    };
  }

  private statsTable(): Table {
    const t = this.options.theme;
    const quiet = t.fg("dim", "·");
    const count = (value: number, state: UiState): string => value === 0 ? quiet : t.fg(stateColor(state), formatCount(value));
    const observed = this.options.sources.map((source) => source.stats === null ? QUIET : source.stats);
    const rows = this.options.sources.map((source, index) => {
      const entry = observed[index];
      const calls = entry.ok + entry.empty + entry.failed + entry.timeout;
      return {
        source: t.fg(nowOf(source) === "available" ? "text" : "muted", source.name),
        active: count(entry.active, "running"), calls: calls === 0 ? quiet : t.fg("text", formatCount(calls)), ok: count(entry.ok, "ok"), empty: count(entry.empty, "attention"),
        failed: count(entry.failed, "error"), timeout: count(entry.timeout, "attention"), na: count(entry.notApplicable, "settled"),
        last: entry.last === null ? t.fg("dim", "never") : t.fg(stateColor(OUTCOME_STATE[entry.last]), entry.last),
        when: entry.last === null ? quiet : t.fg("muted", entry.lastAgo),
        latency: entry.lastSeconds === null ? quiet : t.fg("text", `${entry.lastSeconds.toFixed(1)} s`),
      };
    });
    return {
      columns: [{ id: "source", header: "SOURCE", align: "left" }, { id: "active", header: "ACTIVE", align: "right" }, { id: "calls", header: "CALLS", align: "right" },
        { id: "ok", header: "OK", align: "right" }, { id: "empty", header: "EMPTY", align: "right" }, { id: "failed", header: "FAILED", align: "right" },
        { id: "timeout", header: "TIMEOUT", align: "right" }, { id: "na", header: "N/A", align: "right" }, { id: "last", header: "LAST", align: "left" },
        { id: "when", header: "WHEN", align: "left" }, { id: "latency", header: "LATENCY", align: "right" }],
      rows, dropOrder: ["latency", "when", "na", "empty", "timeout", "active"],
      record: (row, index) => {
        const entry = observed[index];
        const labelled = (label: string, value: string) => `${t.fg("muted", label)}\u00a0${value}`;
        const counters = [entry.ok > 0 ? labelled("ok", row.ok) : "", entry.failed > 0 ? labelled("failed", row.failed) : ""].filter((part) => part !== "");
        return [row.source, ...counters, entry.last === null ? row.last : labelled("last", row.last)].join(t.fg("dim", " · "));
      },
    };
  }

  /** The web search pane's rule: a column is shown whole or dropped and named; below the narrowest table each source is a wrapped record. */
  private laidOut(table: Table, width: number): { header: string[]; body: string[]; hidden: string[] } {
    const t = this.options.theme;
    const columns = table.columns.map((column) => ({ ...column, width: Math.max(visibleWidth(column.header), ...table.rows.map((row) => visibleWidth(row[column.id]))) }));
    const fits = (shown: typeof columns) => MARKER_WIDTH + shown.reduce((sum, column) => sum + column.width, 0) + COLUMN_GAP * (shown.length - 1) <= width;
    let visible = columns;
    const hidden: string[] = [];
    for (const id of table.dropOrder) {
      if (fits(visible)) break;
      const dropped = visible.find((column) => column.id === id);
      if (dropped === undefined) continue;
      visible = visible.filter((column) => column !== dropped);
      hidden.push(dropped.header);
    }
    const gutter = (text: string) => wrapTextWithAnsi(text, Math.max(1, width - MARKER_WIDTH)).map((line, index) => `${" ".repeat(MARKER_WIDTH + (index > 0 ? MARKER_WIDTH : 0))}${line}`);
    if (!fits(visible)) return { header: [], body: table.rows.flatMap((row, index) => gutter(table.record(row, index))), hidden: [] };
    return {
      header: [columnHeader(t, visible, COLUMN_GAP)],
      body: table.rows.map((row) => listRow(t, width, columnCells(visible, visible.map((column) => row[column.id]), COLUMN_GAP), false)),
      hidden: hidden.length === 0 ? [] : gutter(t.fg("dim", `hidden at this width: ${hidden.join(", ")}`)),
    };
  }

  private legendLines(): string[] {
    const t = this.options.theme;
    const prose = (text: string) => t.fg("text", text);
    return [
      t.bold("Sources"),
      prose("A source is a store that the tool recall can search, through that store's own tool. TOOL is the tool the source's adapter calls; EXPOSURE is what Pi says of it now."),
      prose("NOW available: recall would call it. hidden: its extension withdrew the tool (the Historian while off and without an episode; the context archive while off and without an archive; Blabber while the session is disabled). inactive: registered, and switched off in this session. not installed: no such tool is registered."),
      "", t.bold("Stats · this session"),
      prose("Counts of what recall's calls came to for each source since this session started or was reloaded. No query, no hit and no error text is kept."),
      prose("CALLS = OK + EMPTY + FAILED + TIMEOUT. N/A: the source was not searched because it cannot apply the mode or the dates that were asked for. A source that was hidden or not installed at a call is not counted."),
      prose("LAST never = no call yet. LATENCY = the last call. A local source has 5 s, a remote one 15 s, a call 20 s in all."),
      "", t.bold("No test"),
      prose("This pane shows and does not search: a pane cannot run a tool. To try a query, ask the model to call recall."),
    ];
  }

  private parts(width: number): PanelParts {
    const w = Math.max(1, Math.floor(width));
    const t = this.options.theme;
    const bounded = (lines: string[]) => lines.flatMap((line) => wrapTextWithAnsi(line, w)).map((line) => truncateToWidth(line, w, ""));
    const footer = (hints: readonly KeyHint[]) => [frameRule(t, w), ...keyHints(t, w, hints).lines];
    if (this.legend) {
      return { header: [frameTitle(t, w, { title: "Recall", meta: `${RECALL_TABS[this.tab]} · legend` }, "none").line], body: bounded(this.legendLines()), footer: footer(LEGEND_HINTS) };
    }
    const { sources } = this.options;
    const available = sources.filter((source) => nowOf(source) === "available").length;
    const installed = sources.filter((source) => source.exposure !== null).length;
    const summary = installed === 0 ? "no source installed" : `${available} of ${installed} installed ${installed === 1 ? "source" : "sources"} available`;
    const tabs = { labels: RECALL_TABS, active: this.tab };
    const summarized = frameTitle(t, w, { title: "Recall", tabs, right: t.fg(available === 0 ? stateColor("attention") : "muted", summary) }, "none");
    const title = summarized.tabSpans.length === RECALL_TABS.length ? summarized : frameTitle(t, w, { title: "Recall", tabs }, "none");
    const table = this.laidOut(this.tab === 0 ? this.sourcesTable() : this.statsTable(), w);
    const summaryLine = title === summarized ? [] : [`${" ".repeat(MARKER_WIDTH)}${t.fg("muted", summary)}`];
    const nothing = this.tab === 1 && sources.every((source) => source.stats === null)
      ? [`${" ".repeat(MARKER_WIDTH)}${t.fg("dim", installed === 0 ? "No source is installed: recall has nothing to search." : "The model has not called recall in this session yet.")}`] : [];
    return { header: [title.line, ...bounded([...summaryLine, ...table.header])], body: bounded([...table.body, ...nothing]), footer: [...bounded(table.hidden), ...footer(TABLE_HINTS)] };
  }

  override render(width: number): string[] {
    const { header, body, footer } = this.parts(width);
    const rows = Math.max(1, Math.floor(this.options.rows()));
    return [...header, ...body.slice(0, Math.max(0, rows - header.length - footer.length)), ...footer].slice(0, rows);
  }

  handleInput(data: string): void {
    if (this.options.keys.matches(data, "tui.select.cancel") || matchesKey(data, Key.escape)) {
      if (this.legend) this.legend = false; else { this.options.close(); return; }
    } else if (matchesKey(data, Key.tab)) { this.tab = (this.tab + 1) % RECALL_TABS.length; this.legend = false; }
    else if (matchesKey(data, LEGEND_KEY) || decodeKittyPrintable(data) === LEGEND_KEY) this.legend = !this.legend;
    this.options.requestRender();
  }
}

// ---- /session-index: the status pane ---------------------------------------------------------------------------

type Activity = "main" | "every" | "none";
const ACTIVITY_FACT: Readonly<Record<Activity, string>> = { main: "the activity of main sessions", every: "the activity of every session", none: "no activity" };
type Worker =
  | { kind: "here"; doing: "idle" | "first build" | "indexing" | "stopped" }
  | { kind: "other"; pid: number; doing: "idle" | "indexing" }
  | { kind: "changing"; from: Activity; toward: "removing" | "indexing"; leftGb: number; ofGb: number };
interface IndexState {
  /** The switch as the session has it; null where the extension is off for the session. */
  on: { source: "global" | "project" | "session" } | null;
  activity: Activity;
  sessions: number; indexed: number; textGb: number; waitingFilesGb: number; diskGb: number;
  worker: Worker;
  error: string | null;
  /** The alternative: a fact of the second stage, which is not built. */
  meaning: boolean;
}
const HOST_SESSIONS = 13_055;
const UP_TO_DATE: IndexState = { on: { source: "global" }, activity: "main", sessions: HOST_SESSIONS, indexed: HOST_SESSIONS, textGb: 2.1, waitingFilesGb: 0, diskGb: 2.3,
  worker: { kind: "here", doing: "idle" }, error: null, meaning: false };
const INDEX_STATES: Readonly<Record<string, IndexState>> = {
  off: { ...UP_TO_DATE, on: null },
  building: { ...UP_TO_DATE, indexed: 3_180, textGb: 0.5, waitingFilesGb: 18.8, diskGb: 0.6, worker: { kind: "here", doing: "first build" } },
  current: UP_TO_DATE,
  "other-lease": { ...UP_TO_DATE, on: { source: "project" }, indexed: HOST_SESSIONS - 14, waitingFilesGb: 0.021, worker: { kind: "other", pid: 48_213, doing: "indexing" } },
  removing: { ...UP_TO_DATE, textGb: 5.2, diskGb: 5.7, worker: { kind: "changing", from: "every", toward: "removing", leftGb: 3.1, ofGb: 7.7 } },
  failed: { ...UP_TO_DATE, indexed: 12_790, waitingFilesGb: 1.8, worker: { kind: "here", doing: "stopped" },
    error: "indexing stopped 4m ago: the index's directory is not private (mode 0755)" },
  "with-meaning": { ...UP_TO_DATE, meaning: true },
};

const gb = (value: number): string => value >= 1 ? `${value.toFixed(1)} GB` : `${Math.round(value * 1000)} MB`;

function indexFacts(state: IndexState): { title: { text: string; state: UiState }; groups: FactGroup[] } {
  if (state.on === null) {
    return { title: { text: "off · default", state: "settled" }, groups: [[
      { label: "State", value: [{ text: "off (default setting)", state: "settled" }, { text: "no tool, no worker, and the index is not read" }] },
      { label: "Switch", value: [{ text: "/session-index settings switches it on for this session, this project or the account" }] },
    ]] };
  }
  const { worker } = state;
  const waiting = state.sessions - state.indexed;
  const indexes: FactSegment[] = [{ text: "the conversation of every session" }, { text: ACTIVITY_FACT[state.activity] }];
  if (worker.kind === "changing") indexes.push({ text: `changed from ${ACTIVITY_FACT[worker.from]}: being carried out`, state: "running" });
  const doing: FactSegment[] = worker.kind === "here" ? [{ text: "this process holds the lease", state: worker.doing === "stopped" ? "error" : "ok" },
      worker.doing === "idle" ? { text: "idle" } : worker.doing === "stopped" ? { text: "stopped after a failure", state: "error" } : { text: worker.doing, state: "running" },
      ...(worker.doing === "stopped" ? [{ text: "tries again when a session starts" }] : [{ text: "looked at the session files 2s ago" }])]
    : worker.kind === "other" ? [{ text: `another Pi process holds the lease (pid ${worker.pid})` }, worker.doing === "idle" ? { text: "idle" } : { text: worker.doing, state: "running" },
      { text: "lease renewed 2s ago" }]
    : [{ text: "this process holds the lease", state: "ok" }, { text: `${worker.toward} after a change of the setting`, state: "running" },
      { text: `${gb(worker.leftGb)} of ${gb(worker.ofGb)} of text left` }, { text: "answers say meanwhile that the index is being changed" }];
  const groups: Fact[][] = [[
    ...(state.error === null ? [] : [{ label: "Error", value: [{ text: state.error, state: "error" as const }] }]),
    { label: "State", value: [{ text: `on (${state.on.source} setting)`, state: "ok" }, { text: "session_recall is offered" }] },
    { label: "Indexes", value: indexes },
    { label: "Indexed", value: [{ text: `${formatCount(state.indexed)} of ${formatCount(state.sessions)} sessions`, state: waiting === 0 ? undefined : "running" }, { text: `${gb(state.textGb)} of text` }] },
    { label: "Waiting", value: waiting === 0 ? [{ text: "nothing" }] : [{ text: `${formatCount(waiting)} sessions`, state: "running" }, { text: `${gb(state.waitingFilesGb)} of session files to read` }] },
  ], [
    { label: "Worker", value: doing },
    { label: "Index", value: [{ text: "~/.pi/agent/session-index" }, { text: `${gb(state.diskGb)} on disk` }] },
    ...(state.meaning ? [{ label: "Meaning", value: [{ text: "not built yet", state: "settled" as const }, { text: "second stage: the conversation searched by meaning too" }] }] : []),
  ]];
  const title = state.error !== null ? { text: "attention", state: "attention" as const } : { text: `on · ${state.on.source}`, state: "ok" as const };
  return { title, groups };
}

// ---- /session-index settings -----------------------------------------------------------------------------------

interface IndexValues { enabled: boolean; activity: Activity }
const ACTIVITY_VALUE: Readonly<Record<Activity, string>> = { main: "main sessions", every: "every session", none: "none" };
/** What each value costs on this host (proposal, decision 2), as the editor lists them. */
const ACTIVITY_CHOICES: readonly [Activity, string][] = [
  ["main", "main sessions (default): 2.1 GB of text, 13 min to build, about 2 GB more a month; what subagents did step by step is not searchable"],
  ["every", "every session: 10 GB of text, an hour to build, about 7 GB more a month; a query of frequent words takes about 10 s"],
  ["none", "none: the conversation only, 0.5 GB of text, 4 min to build; no tool call or output is searchable"],
];
const ACCOUNT_ONLY = "One index for the whole account: set it on the global tab.";
interface SettingsState { global: Partial<IndexValues>; session: Partial<IndexValues>; carrying: { toward: "removing" | "indexing"; leftGb: number; ofGb: number } | null }
const SETTINGS_STATES: Readonly<Record<string, SettingsState>> = {
  off: { global: {}, session: {}, carrying: null },
  on: { global: { enabled: true }, session: {}, carrying: null },
  removing: { global: { enabled: true, activity: "main" }, session: {}, carrying: { toward: "removing", leftGb: 3.1, ofGb: 7.7 } },
  indexing: { global: { enabled: true, activity: "every" }, session: {}, carrying: { toward: "indexing", leftGb: 6.4, ofGb: 7.7 } },
};

function indexSettingsController(state: SettingsState, ctx: ExtensionContext): ScopedSettingsController<IndexValues> {
  const layers: Record<ScopedSettingsScope, Partial<IndexValues>> = { global: { ...state.global }, project: {}, session: { ...state.session } };
  let carrying = state.carrying;
  const read = (): ScopedSettingsSnapshot<IndexValues> => ({
    defaults: { enabled: false, activity: "main" }, managed: {}, global: { ...layers.global }, project: { ...layers.project }, session: { ...layers.session }, projectTrusted: true,
    targets: { global: join(getAgentDir(), "session-index.json"), project: join(ctx.cwd, ".pi", "session-index.json"), session: ctx.sessionManager.getSessionId() },
  });
  const carried = (): string => carrying === null ? "" : `${carrying.toward}: ${gb(carrying.leftGb)} of ${gb(carrying.ofGb)} left`;
  return new ScopedSettingsController<IndexValues>({
    fields: {
      enabled: scopedBooleanField("Session index",
        "Offers the tool session_recall to this session: a search of the Pi sessions of this project or of every project of this account. While it is on in a running session, " +
        "one Pi process of the account keeps the index of all session files, also those of sessions that have it off. Nothing leaves the host."),
      activity: {
        kind: "value", label: "Activity indexed",
        get description(): string {
          const doing = carrying === null ? "" : `The worker is ${carrying.toward === "removing" ? "removing what this value leaves out" : "indexing what this value adds"} ` +
            `(${gb(carrying.leftGb)} of ${gb(carrying.ofGb)} of text left); answers say until then that the index is being changed. `;
          return `${doing}The conversation of every session is always indexed: what was said, and the summaries. This sets whose activity is indexed too: thinking, tool calls ` +
            `and tool results. On this host: ${ACTIVITY_CHOICES.map(([, text]) => text).join(". ")}. A change is carried out by the worker and takes minutes.`;
        },
        decode: (value) => { if (value !== "main" && value !== "every" && value !== "none") throw new Error("Not a value of the setting"); return value; },
        equals: (left, right) => left === right,
        format: (value) => ACTIVITY_VALUE[value],
        closed: { session: ACCOUNT_ONLY, project: ACCOUNT_ONLY },
        async edit(request) {
          const chosen = await ctx.ui.select("Activity indexed (the conversation of every session is always indexed)", ACTIVITY_CHOICES.map(([, text]) => text), { signal: request.signal });
          const choice = ACTIVITY_CHOICES.find(([, text]) => text === chosen);
          return choice === undefined ? { kind: "cancel" } : { kind: "set", value: choice[0] };
        },
      },
    },
    order: ["enabled", "activity"],
    inactive: (key, effective) => key === "activity" ? carried() : effective.enabled || carrying === null ? "" : "",
    adapter: {
      read,
      apply(scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<IndexValues>[]): void {
        const layer: Record<string, unknown> = { ...layers[scope] };
        for (const change of changes) {
          if (change.op === "inherit") delete layer[change.key]; else layer[change.key] = change.value;
          // A saved change of what is indexed is carried out by the worker; the mockup shows where it begins.
          if (change.key === "activity") carrying = { toward: change.op === "set" && change.value === "every" ? "indexing" : "removing", leftGb: 7.7, ofGb: 7.7 };
        }
        layers[scope] = layer;
      },
      applied(): void {},
    },
  });
}

// ---- Commands --------------------------------------------------------------------------------------------------

export default function (pi: ExtensionAPI): void {
  let settings = new ScopedSettingsView();
  let pane = new CustomViewToggle();
  const stateOf = <State>(states: Readonly<Record<string, State>>, name: string, ctx: ExtensionContext): State | null => {
    const state = states[name.trim()];
    if (state === undefined) ctx.ui.notify(`States: ${Object.keys(states).join(", ")}`, "warning");
    return state === undefined ? null : state;
  };
  pi.registerCommand("mock-recall", {
    description: "Mockup: the pane /recall (STATE, then sources or stats)",
    handler: async (args, ctx) => {
      const [name, tab] = args.trim().split(/\s+/);
      const sources = stateOf(RECALL_STATES, name === undefined ? "" : name, ctx);
      if (sources === null) return;
      pane.dispose(); pane = new CustomViewToggle();
      await pane.toggle(ctx.ui, (tui, theme, keys, done) => new RecallView({ sources, tab: tab === "stats" ? 1 : 0, theme, keys, rows: () => tui.terminal.rows,
        requestRender: () => tui.requestRender(), close: done }));
    },
  });
  pi.registerCommand("mock-session-index", {
    description: "Mockup: the status pane /session-index",
    handler: async (args, ctx) => {
      const state = stateOf(INDEX_STATES, args, ctx);
      if (state === null) return;
      const facts = indexFacts(state);
      pane.dispose(); pane = new CustomViewToggle();
      await pane.toggle(ctx.ui, (tui, theme, keys, done) => new FactsView({ title: "Session index", state: facts.title, facts: () => facts.groups,
        details: () => "(the complete status text)", theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
    },
  });
  pi.registerCommand("mock-session-settings", {
    description: "Mockup: the settings pane /session-index settings",
    handler: async (args, ctx) => {
      const state = stateOf(SETTINGS_STATES, args, ctx);
      if (state === null) return;
      settings.dispose(); settings = new ScopedSettingsView();
      await settings.show(ctx, () => indexSettingsController(state, ctx), { title: "Session index settings" });
    },
  });
  pi.on("session_shutdown", () => { settings.dispose(); pane.dispose(); });
}

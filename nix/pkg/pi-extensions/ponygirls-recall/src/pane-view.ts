// The pane /recall: two read-only tabs and a legend, drawn with the parts and the table rules of the pane /websearch.
import { Key, decodeKittyPrintable, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi, type TuiMouseEvent } from '@earendil-works/pi-tui';
import {
  HINT, KEY, MARKER_WIDTH, ReadOnlyBodyPager, columnCells, columnHeader, formatAgo, formatCount, frameRule, frameTitle, hintAt, keyHints, listRow, stateColor,
  type BodyPagerHost, type Column, type KeyHint, type PanelParts, type Span, type UiState, type UiTheme,
} from '@ponygirls/pi-ui';
import type { RecallBounds } from './call.ts';
import { NOW_STATES, OUTCOME_WORDS, availabilityText, boundsText, callsOf, latencyText, type RecallPaneModel, type SourceRow, type StatsRow } from './pane.ts';
import type { RecallSource } from './source.ts';

export interface RecallViewOptions extends BodyPagerHost {
  /** What the pane shows now; read again at every drawing, so a row is what the next call would find. */
  read(): RecallPaneModel;
  /** The extension's sources, for the legend: when each one's extension offers its tool. */
  readonly sources: readonly RecallSource[];
  readonly bounds: RecallBounds;
  readonly theme: UiTheme;
}

const TITLE = 'Recall';
const TABS = ['Sources', 'Stats'] as const;
const SOURCES_TAB = 0;
const COLUMN_GAP = 2;
/**
 * Below this width a tab has its narrow layout whatever its rows hold, so that the pane looks the same with two
 * sources as with seven: the confirmed layouts at 60 columns.
 */
const NARROW_BELOW = 80;
const LEGEND_KEY = '?';
/** Keeps a record's label and value on one line when the record wraps. */
const NO_BREAK_SPACE = '\u00a0';
const NEXT_TAB_HINT: KeyHint = { key: KEY.tab, action: 'next tab' };
const TABLE_HINTS: readonly KeyHint[] = [NEXT_TAB_HINT, HINT.scroll, HINT.page, { key: LEGEND_KEY, action: 'legend' }, HINT.close];
const LEGEND_HINTS: readonly KeyHint[] = [HINT.scroll, HINT.page, HINT.back];
const NOTHING_INSTALLED = 'No source is installed: recall has nothing to search.';
/** A call refused for its arguments has not run, and nothing is recorded of it. */
const NOTHING_CALLED = 'No call of recall has run in this session yet.';

interface TableColumn { readonly id: string; readonly header: string; readonly align: Column['align'] }
type Cells = Readonly<Record<string, string>>;
/**
 * Styled cells by column id, a row a source. A row is one line of cells or several: a source of two tools has a line a
 * tool. `record` is the row below the narrowest table.
 */
interface Table {
  readonly columns: readonly TableColumn[];
  readonly rows: readonly (readonly Cells[])[];
  /** Columns given up, first to last, when the table is wider than the pane; the others always stay. */
  readonly dropOrder: readonly string[];
  /** The narrow layout: a record a source, or the table without any column of `dropOrder`. */
  readonly narrow: 'records' | 'table';
  record(index: number): string;
}

const SOURCE_COLUMNS: readonly TableColumn[] = [
  { id: 'source', header: 'SOURCE', align: 'left' }, { id: 'tool', header: 'TOOL', align: 'left' }, { id: 'exposure', header: 'EXPOSURE', align: 'left' },
  { id: 'now', header: 'NOW', align: 'left' },
];
const STATS_COLUMNS: readonly TableColumn[] = [
  { id: 'source', header: 'SOURCE', align: 'left' }, { id: 'calls', header: 'CALLS', align: 'right' }, { id: 'ok', header: 'OK', align: 'right' },
  { id: 'empty', header: 'EMPTY', align: 'right' }, { id: 'failed', header: 'FAILED', align: 'right' }, { id: 'timeout', header: 'TIMEOUT', align: 'right' },
  { id: 'na', header: 'N/A', align: 'right' }, { id: 'last', header: 'LAST', align: 'left' }, { id: 'when', header: 'WHEN', align: 'left' },
  { id: 'latency', header: 'LATENCY', align: 'right' },
];

/** The pane of `/recall`. It reads and draws; no key of it changes anything but what it shows. */
export class RecallView extends ReadOnlyBodyPager<RecallViewOptions> {
  private tab = SOURCES_TAB;
  private legend = false;
  private tabSpans: Span[] = [];

  private sourcesTable(rows: readonly SourceRow[]): Table {
    const t = this.options.theme;
    const quiet = t.fg('dim', '·');
    const now = (row: SourceRow): string => row.now === 'not installed' ? t.fg('dim', row.now) : t.fg(stateColor(NOW_STATES[row.now]), row.now);
    // A line a tool, each with its own exposure; the source and its state stand on the first.
    const cells = rows.map(row => row.tools.map((tool, index): Cells => ({
      source: index === 0 ? t.fg('text', row.title) : '', tool: t.fg('muted', tool.name),
      exposure: tool.exposure === null ? quiet : t.fg('muted', tool.exposure), now: index === 0 ? now(row) : '',
    })));
    return { columns: SOURCE_COLUMNS, rows: cells, dropOrder: ['exposure'], narrow: 'records',
      // In a record the state stays one word, so that a record that wraps does not part it.
      record: index => [t.fg('text', rows[index].title), t.fg('muted', rows[index].tools.map(tool => tool.name).join(', ')), now(rows[index]).replaceAll(' ', NO_BREAK_SPACE)].join(t.fg('dim', ' · ')) };
  }

  private statsTable(rows: readonly StatsRow[], at: number): Table {
    const t = this.options.theme;
    const quiet = t.fg('dim', '·');
    const count = (value: number, state: UiState): string => value === 0 ? quiet : t.fg(stateColor(state), formatCount(value));
    const cells = rows.map((row) => {
      const calls = callsOf(row);
      const { last } = row;
      return {
        source: t.fg(row.available ? 'text' : 'muted', row.title),
        calls: calls === 0 ? quiet : t.fg('text', formatCount(calls)),
        ok: count(row.ok, 'ok'), empty: count(row.empty, 'attention'), failed: count(row.failed, 'error'), timeout: count(row.timeout, 'attention'),
        na: count(row.notApplicable, 'settled'),
        last: last === null ? t.fg('dim', 'never') : t.fg(stateColor(OUTCOME_WORDS[last.status].state), OUTCOME_WORDS[last.status].word),
        when: last === null ? quiet : t.fg('muted', formatAgo(last.at, at)),
        latency: last === null || last.durationMs === null ? quiet : t.fg('text', latencyText(last.durationMs)),
      };
    });
    const labelled = (label: string, value: string): string => `${t.fg('muted', label)}${NO_BREAK_SPACE}${value}`;
    return {
      columns: STATS_COLUMNS, rows: cells.map(row => [row]), dropOrder: ['latency', 'when', 'na', 'empty', 'timeout'], narrow: 'table',
      record: (index) => {
        const row = rows[index], cell = cells[index];
        const counters = [row.ok > 0 ? labelled('ok', cell.ok) : '', row.failed > 0 ? labelled('failed', cell.failed) : ''].filter(part => part !== '');
        return [cell.source, ...counters, row.last === null ? cell.last : labelled('last', cell.last)].join(t.fg('dim', ' · '));
      },
    };
  }

  /** A paragraph in the row gutter; when it wraps, the lines after the first are indented once more. */
  private inGutter(text: string, width: number): string[] {
    const roomy = width > MARKER_WIDTH * 2;
    const gutter = roomy ? MARKER_WIDTH : 0;
    const unhung = wrapTextWithAnsi(text, Math.max(1, width - gutter));
    const lines = unhung.length === 1 || !roomy ? unhung : wrapTextWithAnsi(text, width - gutter - MARKER_WIDTH);
    return lines.map((line, index) => `${' '.repeat(gutter + (roomy && index > 0 ? MARKER_WIDTH : 0))}${line}`);
  }

  /**
   * The web search pane's rule: a column is shown whole or dropped and named; below the narrowest table each source is a
   * wrapped record. A narrow pane does not wait for its rows to grow: it has the narrow layout at once.
   */
  private laidOut(table: Table, width: number): { header: string[]; body: string[]; hidden: string[] } {
    const t = this.options.theme;
    const columns = table.columns.map(column => ({ ...column, width: Math.max(visibleWidth(column.header), ...table.rows.flat().map(line => visibleWidth(line[column.id]))) }));
    const fits = (shown: typeof columns): boolean => MARKER_WIDTH + shown.reduce((sum, column) => sum + column.width, 0) + COLUMN_GAP * (shown.length - 1) <= width;
    const records = (): { header: string[]; body: string[]; hidden: string[] } => ({ header: [], body: table.rows.flatMap((_row, index) => this.inGutter(table.record(index), width)), hidden: [] });
    const narrow = width < NARROW_BELOW;
    if (narrow && table.narrow === 'records') return records();
    let visible = columns;
    const hidden: string[] = [];
    for (const id of table.dropOrder) {
      if (!narrow && fits(visible)) break;
      const dropped = visible.find(column => column.id === id);
      if (dropped === undefined) continue;
      visible = visible.filter(column => column !== dropped);
      hidden.push(dropped.header);
    }
    if (!fits(visible)) return records();
    return {
      header: [columnHeader(t, visible, COLUMN_GAP)],
      body: table.rows.flat().map(line => listRow(t, width, columnCells(visible, visible.map(column => line[column.id]), COLUMN_GAP), false)),
      hidden: hidden.length === 0 || table.rows.length === 0 ? [] : this.inGutter(t.fg('dim', `hidden at this width: ${hidden.join(', ')}`), width),
    };
  }

  private legendLines(): string[] {
    const t = this.options.theme;
    const prose = (text: string): string => t.fg('text', text);
    return [
      t.bold('Sources'),
      prose('A source is a store that the tool recall can search, through that store\'s own tool. TOOL is the tool the source calls; EXPOSURE is what Pi says of it now. ' +
        'Whether a source is available is asked as a call of recall asks it, when the pane is drawn.'),
      prose('NOW available: recall would call it. hidden: its extension has withdrawn the tool. inactive: the tool is registered and not active in this session. ' +
        'not installed: no such tool is registered. unavailable: the tool is registered, neither withdrawn nor inactive, and still no tool can call it ' +
        '(one declared to the model only). Under the table every source that would not be called says why, in the words of recall\'s answer.'),
      ...this.options.sources.map(source => prose(`${source.title}: ${source.offered}.`)),
      '', t.bold('Stats · this session'),
      prose('What the calls of recall came to for each source since this session started or was reloaded: counts and times, kept in memory. No query, no hit and no reason is kept.'),
      prose('CALLS = OK + EMPTY + FAILED + TIMEOUT. N/A: the source was not searched because it cannot apply the mode, the dates or the query that were asked for. ' +
        'A call at which the source was unavailable or not installed is in no counter; LAST names it.'),
      prose(`LAST never = no call yet. WHEN and LATENCY are of the last call. ${boundsText(this.options.bounds)}`),
      '', t.bold('No test'),
      prose('This pane shows and does not search: a pane cannot run a tool. To try a query, ask the model to call recall.'),
    ];
  }

  protected override renderParts(width: number): PanelParts {
    const w = Math.max(1, Math.floor(width));
    const t = this.options.theme;
    const bounded = (lines: readonly string[]): string[] => lines.flatMap(line => wrapTextWithAnsi(line, w)).map(line => truncateToWidth(line, w, ''));
    const footer = (hints: readonly KeyHint[]): string[] => [frameRule(t, w), ...keyHints(t, w, hints).lines];
    if (this.legend) {
      this.tabSpans = [];
      return { header: [frameTitle(t, w, { title: TITLE, meta: `${TABS[this.tab]} · legend` }, 'none').line], body: bounded(this.legendLines()), footer: footer(LEGEND_HINTS) };
    }
    const tabs = { labels: TABS, active: this.tab };
    let model: RecallPaneModel;
    try {
      model = this.options.read();
    } catch (error) {
      // A reading that fails is said here, and the pane stays one that Esc closes.
      const title = frameTitle(t, w, { title: TITLE, tabs }, 'none');
      this.tabSpans = title.tabSpans;
      const reason = error instanceof Error ? error.message : String(error);
      return { header: [title.line], body: bounded(this.inGutter(t.fg(stateColor('error'), `The pane could not read its state: ${reason}`), w)), footer: footer(TABLE_HINTS) };
    }
    const summary = availabilityText(model);
    const available = model.sources.some(row => row.now === 'available');
    const summarized = frameTitle(t, w, { title: TITLE, tabs, right: t.fg(available ? 'muted' : stateColor('attention'), summary) }, 'none');
    // The summary may not cost a tab: where the title cannot hold both, it gets a line of its own.
    const title = summarized.tabSpans.length === TABS.length ? summarized : frameTitle(t, w, { title: TITLE, tabs }, 'none');
    this.tabSpans = title.tabSpans;
    const table = this.laidOut(this.tab === SOURCES_TAB ? this.sourcesTable(model.sources) : this.statsTable(model.stats, model.at), w);
    const notes = this.tab === SOURCES_TAB
      ? model.sources.flatMap(row => row.reason === null ? [] : this.inGutter(`${t.fg('muted', `${row.title}:`)} ${t.fg('dim', row.reason)}`, w))
      : model.stats.some(row => row.last !== null) ? []
        : this.inGutter(t.fg('dim', model.sources.every(row => row.now === 'not installed') ? NOTHING_INSTALLED : NOTHING_CALLED), w);
    return {
      header: [title.line, ...bounded([...(title === summarized ? [] : this.inGutter(t.fg('muted', summary), w)), ...table.header])],
      body: bounded([...table.body, ...notes]),
      footer: [...bounded(table.hidden), ...footer(TABLE_HINTS)],
    };
  }

  private show(tab: number, legend: boolean): void {
    this.tab = tab;
    this.legend = legend;
    this.scroll.scrollToStart();
    this.options.requestRender();
  }

  override handleInput(data: string): void {
    // In the legend Esc goes back to the tab; `q` closes from anywhere, as in the other read-only panes.
    if (this.legend && (this.options.keys.matches(data, 'tui.select.cancel') || matchesKey(data, Key.escape))) { this.show(this.tab, false); return; }
    super.handleInput(data);
  }

  protected override handleBodyInput(data: string): void {
    if (matchesKey(data, Key.tab)) this.show((this.tab + 1) % TABS.length, false);
    else if (matchesKey(data, Key.shift('tab'))) this.show((this.tab + TABS.length - 1) % TABS.length, false);
    // A shifted printable key arrives raw, as xterm modifyOtherKeys, or as Kitty CSI-u.
    else if (matchesKey(data, LEGEND_KEY) || decodeKittyPrintable(data) === LEGEND_KEY) this.show(this.tab, !this.legend);
    else { super.handleBodyInput(data); this.options.requestRender(); }
  }

  override handleMouse(event: TuiMouseEvent): ReturnType<ReadOnlyBodyPager<RecallViewOptions>['handleMouse']> {
    if (event.type === 'click' && event.button === 'left' && event.y === 0) {
      const tab = hintAt(this.tabSpans, event.x);
      if (tab === undefined) return undefined;
      this.show(tab, false);
      return { handled: true, target: { component: this, originX: event.screenX - event.x, originY: event.screenY - event.y, width: event.width, height: event.height } };
    }
    return super.handleMouse(event);
  }
}

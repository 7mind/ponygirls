// The pane of the Historian: the tab Status, which is what the Historian does for the session, and the tab Journal,
// which is what it recorded for the project. The pane reads; no key of it changes anything but what it shows.
import { Key, Text, matchesKey, truncateToWidth, wrapTextWithAnsi, type TuiMouseEvent } from '@earendil-works/pi-tui';
import {
  HINT, KEY, MARKER_WIDTH, PanelLayout, columnCells, columnHeader, factLines, formatAgo, formatCount, frameRule, frameTitle, hintAt, keyHints, listRow, shortId, stateColor,
  type Column, type InlinePane, type KeyHint, type PanelParts, type Span, type UiState, type UiTheme,
} from '@ponygirls/pi-ui';
import { nothingRecorded, shown, shownLines } from './journal-display.ts';
import type { EpisodeStatus, Revision } from './model.ts';
import { historianStatusFacts, styleHistorianStatus, type HistorianFacts, type HistorianStatusContent } from './presentation.ts';
import type { EpisodeHead, EvidenceSource, JournalBrowser } from './store.ts';

export type HistorianTab = 'status' | 'journal';
export interface HistorianPaneOptions {
  /** The tab that the pane opens on. */
  readonly tab: HistorianTab;
  readonly status: HistorianStatusContent;
  /**
   * The journal of the session's project as the session has it open, asked at every drawing; null while the project
   * has none. Where it throws, the Journal tab says why.
   */
  journal(): JournalBrowser | null;
  /** The session of the pane: what it recorded reads "this session". */
  readonly session: string;
  /** The time that ages are counted from, read at every drawing. */
  now(): number;
  readonly theme: UiTheme;
  readonly keys: { matches(data: string, action: 'tui.select.cancel'): boolean };
  /** The rows of the terminal: the height the pane plans for until Pi's layout gives it one. */
  rows(): number;
  /** How often the pane looks whether a frame would differ from the one it drew last. */
  readonly refreshEveryMs: number;
  requestRender(): void;
  close(): void;
}

/** How often an open pane looks at the journal and the clock. */
export const REFRESH_MS = 1000;

const TITLE = 'Historian';
const TABS: readonly HistorianTab[] = ['status', 'journal'];
const TAB_LABELS: Readonly<Record<HistorianTab, string>> = { status: 'Status', journal: 'Journal' };
/** An episode's status as a state of the pane's palette: work in progress, done, needs someone, failed, and what ended without a result. */
const STATUS_STATE: Readonly<Record<EpisodeStatus, UiState>> = { ongoing: 'running', succeeded: 'ok', failed: 'error', blocked: 'attention', inconclusive: 'settled', interrupted: 'settled' };
const COLUMN_GAP = 2;
/**
 * What Pi keeps of the terminal's rows around a pane that takes the rest: a row of the transcript, the spacer over the
 * pane, the border under it and the two rows of its footer. The pane plans for the rest until Pi's layout gives it a height.
 */
export const PI_ROWS = 5;
/** With fewer rows than this between the column header and the footer the Journal tab is the list alone; with more, the selected episode stands under it. */
export const MIN_SPLIT_ROWS = 14;
/** The part of those rows that the list takes while the selected episode stands under it. */
const LIST_SHARE = 0.4;
const MIN_LIST_ROWS = 4;
/** The title rule and the column header: the rows of the pane above the first row of the list. */
const LIST_TOP = 2;
const DETAILS_KEY = 'd';
const SESSION_KEY = 's';
const EVIDENCE_KEY = 'e';
type ColumnId = 'episode' | 'status' | 'kind' | 'rev' | 'when';
type FixedColumn = Exclude<ColumnId, 'episode'>;
const HEADERS: Readonly<Record<ColumnId, string>> = { episode: 'EPISODE', status: 'STATUS', kind: 'KIND', rev: 'REV', when: 'WHEN' };
/** The columns given up for the title, first to last, each with the width of the title below which it goes. */
const DROP_ORDER: readonly (readonly [FixedColumn, number])[] = [['kind', 44], ['rev', 36], ['when', 28]];
const INDENT = ' '.repeat(MARKER_WIDTH);
const MINUTE_MS = 60_000;
const MISSING_EPISODE = 'the journal does not have this episode';

type ListColumn = Column & { readonly id: ColumnId };
/** The episodes as they were read: of the journal at one sequence number, of every session or of this one. */
interface Loaded {
  readonly version: number; readonly mine: boolean; readonly rows: readonly EpisodeHead[];
  /** The widths that the rows give the columns whose cells do not change with the time. */
  readonly widths: Readonly<Record<Exclude<FixedColumn, 'when'>, number>>;
}
type Listed =
  | { readonly kind: 'none' }
  | { readonly kind: 'fault'; readonly reason: string }
  | { readonly kind: 'episodes'; readonly loaded: Loaded };
/** The revisions of one episode, the newest first and at least one, or why they could not be read. */
type Revisions = { readonly revisions: readonly Revision[] } | { readonly fault: string };
/** What a frame showed of the journal: its sequence number, that the project has none, or that something of it could not be read. */
type JournalState = number | 'none' | 'fault';
/** An episode that is being read: as it was when it was opened. */
interface Reading { readonly episodeId: string; readonly content: Revisions; scroll: number; evidence: boolean; readonly sources: Map<string, EvidenceSource | null> }

const reasonOf = (error: unknown): string => error instanceof Error ? error.message : String(error);
const counted = (count: number, one: string, several: string): string => `${formatCount(count)} ${count === 1 ? one : several}`;
/** An instant as a detail shows it: the date and the time of day to the second, in UTC. */
function absolute(instant: string): string {
  const iso = new Date(instant).toISOString();
  return `${iso.slice(0, 10)} ${iso.slice(11, 19)}Z`;
}

export class HistorianPane extends PanelLayout implements InlinePane {
  readonly capturesViewportInput = true;
  private readonly options: HistorianPaneOptions;
  private readonly facts: HistorianFacts;
  private tab: HistorianTab;
  private tabSpans: Span[] = [];
  private showingDetails = false;
  private statusScroll = 0;
  /** Only the episodes that this session wrote a revision of. */
  private mine = false;
  private loaded: Loaded | null = null;
  private selected: string | null = null;
  private position = 0;
  private listTop = 0;
  /** The rows of the list in the frame drawn last: where a click finds an episode, and what a page of the list is. */
  private listShown = 0;
  /** The rows of the text that scrolls (the status, an episode that is read) in the frame drawn last: what a page of it is. */
  private textShown = 1;
  /** The revisions of the selected episode as the journal had them at one sequence number. */
  private read: { readonly episodeId: string; readonly version: number; readonly revisions: readonly Revision[] } | null = null;
  private reading: Reading | null = null;
  private whenWidth: { readonly loaded: Loaded; readonly minute: number; readonly width: number } | null = null;
  private readonly detailsText = new Text('', 0, 0);
  /** The minute of the clock in the frame drawn last of the Journal tab or of an episode: its ages are of that minute. */
  private drawnMinute: number | null = null;
  /** What the list drawn last showed of the journal. */
  private drawnJournal: JournalState | null = null;
  private timer: ReturnType<typeof setInterval> | null;

  constructor(options: HistorianPaneOptions) {
    super(width => this.renderParts(width));
    this.options = options;
    this.facts = historianStatusFacts(options.status);
    this.tab = options.tab;
    this.timer = setInterval(() => this.tick(), options.refreshEveryMs);
    // Following a journal is no reason to keep the process alive.
    this.timer.unref();
  }

  dispose(): void {
    if (this.timer !== null) clearInterval(this.timer);
    this.timer = null;
  }

  override invalidate(): void { super.invalidate(); this.detailsText.invalidate(); }

  /** What the tabs divide between the list and the selected episode depends on the height: the frame after an allocation is drawn for the new one. */
  protected override viewportChanged(): void { this.options.requestRender(); }

  /**
   * Asks for a frame where it would differ from the one drawn last: the ages have moved on by a minute, or the
   * journal that the list shows gained a revision. A frame that showed a fault is drawn again, which reads again.
   * The Status tab is as the pane was opened, and an episode that is being read as it was when it was opened.
   */
  private tick(): void {
    if (this.reading === null && this.tab !== 'journal') return;
    const sameAges = Math.floor(this.options.now() / MINUTE_MS) === this.drawnMinute;
    const sameJournal = this.reading !== null || (this.drawnJournal !== 'fault' && this.journalState() === this.drawnJournal);
    if (!sameAges || !sameJournal) this.options.requestRender();
  }

  private journalState(): JournalState {
    try {
      const journal = this.options.journal();
      return journal === null ? 'none' : journal.lastSequence();
    } catch { return 'fault'; }
  }

  // ---- what is read ------------------------------------------------------------------------------------------------

  /**
   * The episodes as the journal has them now. They are read again only when the journal gained a revision or the
   * key for this session was pressed; the selection then stays on its episode, or else in its place.
   */
  private listed(): Listed {
    try {
      const journal = this.options.journal();
      if (journal === null) { this.loaded = null; return { kind: 'none' }; }
      const version = journal.lastSequence();
      if (this.loaded === null || this.loaded.version !== version || this.loaded.mine !== this.mine) {
        const rows = journal.episodeHeads(this.mine ? this.options.session : null);
        const widest = (id: FixedColumn, cells: readonly string[]): number => Math.max(HEADERS[id].length, ...cells.map(cell => cell.length));
        this.loaded = { version, mine: this.mine, rows, widths: { status: widest('status', rows.map(row => row.status)), kind: widest('kind', rows.map(row => row.kind)),
          rev: widest('rev', rows.map(row => formatCount(row.revision))) } };
        const kept = rows.findIndex(row => row.episodeId === this.selected);
        this.position = kept !== -1 ? kept : Math.min(this.position, Math.max(0, rows.length - 1));
        const row = rows[this.position];
        this.selected = row === undefined ? null : row.episodeId;
      }
      return { kind: 'episodes', loaded: this.loaded };
    } catch (error) {
      this.loaded = null;
      return { kind: 'fault', reason: reasonOf(error) };
    }
  }

  /** Every revision of an episode of the list, the newest first, or why they cannot be read. */
  private revisionsOf(episodeId: string): Revisions {
    try {
      const journal = this.options.journal();
      const revisions = journal === null ? [] : journal.revisions(episodeId);
      return revisions.length === 0 ? { fault: MISSING_EPISODE } : { revisions };
    } catch (error) { return { fault: reasonOf(error) }; }
  }

  /** The revisions of the selected episode, read once for a state of the journal. A fault is not kept: the next frame reads again. */
  private previewed(episodeId: string, version: number): Revisions {
    if (this.read !== null && this.read.episodeId === episodeId && this.read.version === version) return this.read;
    const content = this.revisionsOf(episodeId);
    this.read = 'fault' in content ? null : { episodeId, version, revisions: content.revisions };
    return content;
  }

  private select(index: number): void {
    const loaded = this.loaded;
    if (loaded === null || loaded.rows.length === 0) return;
    this.position = Math.max(0, Math.min(loaded.rows.length - 1, index));
    this.selected = loaded.rows[this.position]!.episodeId;
  }

  /** Opens the selected episode for reading, with the evidence as the episode read before it had it; one that cannot be read is opened on the reason. */
  private open(): void {
    const episodeId = this.selected;
    if (episodeId === null) return;
    this.reading = { episodeId, content: this.revisionsOf(episodeId), scroll: 0, evidence: this.reading !== null && this.reading.evidence, sources: new Map() };
  }

  /** Where a piece of evidence came from, asked once for an episode that is being read; null where the journal cannot say. */
  private sourceOf(reading: Reading, ref: string): EvidenceSource | null {
    const known = reading.sources.get(ref);
    if (known !== undefined) return known;
    let source: EvidenceSource | null;
    try {
      const journal = this.options.journal();
      source = journal === null ? null : journal.evidenceSource(ref);
    } catch { source = null; }
    reading.sources.set(ref, source);
    return source;
  }

  // ---- input -------------------------------------------------------------------------------------------------------

  handleInput(data: string): void {
    const closes = this.options.keys.matches(data, 'tui.select.cancel') || data === 'q';
    if (this.reading !== null) this.readingKey(data, this.reading, closes);
    else if (closes) { this.options.close(); return; }
    else if (matchesKey(data, Key.tab) || matchesKey(data, Key.shift('tab'))) this.tab = this.otherTab();
    else if (this.tab === 'journal') this.journalKey(data);
    else this.statusKey(data);
    this.options.requestRender();
  }

  private otherTab(): HistorianTab { return this.tab === 'status' ? 'journal' : 'status'; }

  private statusKey(data: string): void {
    const page = Math.max(1, this.textShown - 1);
    if (matchesKey(data, DETAILS_KEY)) { this.showingDetails = !this.showingDetails; this.statusScroll = 0; }
    else if (matchesKey(data, Key.up)) this.statusScroll = Math.max(0, this.statusScroll - 1);
    else if (matchesKey(data, Key.down)) this.statusScroll += 1;
    else if (matchesKey(data, Key.pageUp)) this.statusScroll = Math.max(0, this.statusScroll - page);
    else if (matchesKey(data, Key.pageDown)) this.statusScroll += page;
    else if (matchesKey(data, Key.home)) this.statusScroll = 0;
    else if (matchesKey(data, Key.end)) this.statusScroll = Number.MAX_SAFE_INTEGER;
  }

  private journalKey(data: string): void {
    // A key acts on the journal as it is, also one that arrives before the first frame was drawn; without a list there is nothing for it to act on.
    if (this.listed().kind !== 'episodes') return;
    const page = Math.max(1, this.listShown - 1);
    if (matchesKey(data, Key.enter)) this.open();
    // Another list: it starts at its first episode.
    else if (matchesKey(data, SESSION_KEY)) { this.mine = !this.mine; this.selected = null; this.position = 0; this.listTop = 0; }
    else if (matchesKey(data, Key.up) || data === 'k') this.select(this.position - 1);
    else if (matchesKey(data, Key.down) || data === 'j') this.select(this.position + 1);
    else if (matchesKey(data, Key.pageUp)) this.select(this.position - page);
    else if (matchesKey(data, Key.pageDown)) this.select(this.position + page);
    else if (matchesKey(data, Key.home)) this.select(0);
    else if (matchesKey(data, Key.end)) this.select(Number.MAX_SAFE_INTEGER);
  }

  private readingKey(data: string, reading: Reading, closes: boolean): void {
    const page = Math.max(1, this.textShown - 1);
    if (closes) this.reading = null;
    else if (matchesKey(data, EVIDENCE_KEY)) reading.evidence = !reading.evidence;
    else if (matchesKey(data, Key.up) || data === 'k') reading.scroll = Math.max(0, reading.scroll - 1);
    else if (matchesKey(data, Key.down) || data === 'j') reading.scroll += 1;
    else if (matchesKey(data, Key.pageUp)) reading.scroll = Math.max(0, reading.scroll - page);
    else if (matchesKey(data, Key.pageDown)) reading.scroll += page;
    else if (matchesKey(data, Key.home)) reading.scroll = 0;
    else if (matchesKey(data, Key.end)) reading.scroll = Number.MAX_SAFE_INTEGER;
    else if (matchesKey(data, Key.left)) this.step(-1);
    else if (matchesKey(data, Key.right)) this.step(1);
  }

  /** The episode before or after the one being read, in the order of the list. */
  private step(direction: 1 | -1): void {
    const before = this.selected;
    this.select(this.position + direction);
    if (this.selected !== before) this.open();
  }

  /** A click on a tab shows it; a click on a row of the list selects its episode and a double click reads it; the wheel moves the selection or scrolls. */
  override handleMouse(event: TuiMouseEvent): ReturnType<PanelLayout['handleMouse']> {
    const handled = (render: boolean): NonNullable<ReturnType<PanelLayout['handleMouse']>> =>
      ({ handled: true, render, target: { component: this, originX: event.screenX - event.x, originY: event.screenY - event.y, width: event.width, height: event.height } });
    if (event.type === 'wheel' && event.wheelDelta) {
      if (this.reading !== null) this.reading.scroll = Math.max(0, this.reading.scroll + event.wheelDelta);
      else if (this.tab === 'journal') this.select(this.position + Math.sign(event.wheelDelta));
      else this.statusScroll = Math.max(0, this.statusScroll + event.wheelDelta);
      return handled(true);
    }
    if ((event.type !== 'press' && event.type !== 'click') || event.button !== 'left') return undefined;
    const act = this.pointerAction(event);
    if (act === null) return undefined;
    // Pi makes the click, and counts a second one, from a press that the pane took; only the click acts. A press
    // that the pane leaves alone starts a selection of text, as on the episode under the list.
    if (event.type === 'press') return handled(false);
    act();
    return handled(true);
  }

  /** What a click at the event's place does: show the tab there, or select the episode of the row there and, at the second click, read it. */
  private pointerAction(event: TuiMouseEvent): (() => void) | null {
    if (this.reading !== null) return null;
    if (event.y === 0) {
      const tab = hintAt(this.tabSpans, event.x);
      return tab === undefined ? null : () => { this.tab = TABS[tab]!; };
    }
    const row = event.y - LIST_TOP;
    if (this.tab !== 'journal' || row < 0 || row >= this.listShown) return null;
    return () => {
      this.select(this.listTop + row);
      if (event.clickCount !== undefined && event.clickCount >= 2) this.open();
    };
  }

  // ---- drawing -----------------------------------------------------------------------------------------------------

  /** The rows that the pane has for a header, a footer and what is between them: what Pi's layout gave it, or what the terminal leaves it. */
  private between(header: readonly string[], footer: readonly string[]): number {
    return Math.max(1, this.height(this.options.rows() - PI_ROWS) - header.length - footer.length);
  }

  /** How `body` rows of the Journal tab are divided between the list and the selected episode under it. */
  private split(episodes: number, body: number): { readonly list: number; readonly preview: number } {
    if (body < MIN_SPLIT_ROWS) return { list: Math.min(episodes, body), preview: 0 };
    const list = Math.min(episodes, Math.max(MIN_LIST_ROWS, Math.floor(body * LIST_SHARE)));
    return { list, preview: body - list - 1 };
  }

  private renderParts(width: number): PanelParts {
    const w = Math.max(1, Math.floor(width));
    if (this.reading !== null) return this.renderReading(w, this.reading);
    return this.tab === 'journal' ? this.renderJournal(w) : this.renderStatus(w);
  }

  /** The title rule with the tabs and, where it holds both, the Historian's state on the right. */
  private titleLine(width: number): string {
    const { theme } = this.options;
    const tabs = { labels: TABS.map(tab => TAB_LABELS[tab]), active: TABS.indexOf(this.tab) };
    const whole = frameTitle(theme, width, { title: TITLE, tabs, right: theme.fg(stateColor(this.facts.state.state), this.facts.state.text) }, 'none');
    // The state may not cost a tab: a title too narrow for both keeps the tabs, and the Status tab begins with the state.
    const title = whole.tabSpans.length === TABS.length ? whole : frameTitle(theme, width, { title: TITLE, tabs }, 'none');
    this.tabSpans = title.tabSpans;
    return title.line;
  }

  private footer(width: number, notes: readonly string[], hints: readonly KeyHint[]): string[] {
    const { theme } = this.options;
    return [...notes, frameRule(theme, width), ...keyHints(theme, width, hints).lines];
  }

  private tabHint(): KeyHint { return { key: KEY.tab, action: TAB_LABELS[this.otherTab()].toLowerCase() }; }

  /** Styled text under the row gutter, wrapped between words. */
  private paragraph(text: string, width: number): string[] {
    return wrapTextWithAnsi(text, Math.max(1, width - MARKER_WIDTH)).map(line => truncateToWidth(`${INDENT}${line}`, width, ''));
  }

  /** The rows that hold `lines` from `scroll` on, and the scroll that it came to. */
  private window(lines: readonly string[], scroll: number, rows: number): { readonly top: number; readonly shown: readonly string[] } {
    const top = Math.max(0, Math.min(scroll, lines.length - rows));
    return { top, shown: lines.slice(top, top + rows) };
  }

  // ---- Status ------------------------------------------------------------------------------------------------------

  private renderStatus(width: number): PanelParts {
    const { theme, status } = this.options;
    if (this.showingDetails) this.detailsText.setText(styleHistorianStatus(status.text, theme));
    const lines = this.showingDetails ? this.detailsText.render(width) : factLines(theme, width, this.facts.groups);
    const header = [this.titleLine(width)];
    const footer = this.footer(width, [], [HINT.scroll, { key: DETAILS_KEY, action: this.showingDetails ? 'facts' : 'details' }, this.tabHint(), HINT.close]);
    const rows = this.between(header, footer);
    const view = this.window(lines, this.statusScroll, rows);
    if (!this.isMeasuring) { this.statusScroll = view.top; this.textShown = rows; }
    return { header, body: view.shown, footer };
  }

  // ---- Journal: the list ---------------------------------------------------------------------------------------------

  private who(session: string): string { return session === this.options.session ? 'this session' : `session ${shortId(shown(session))}`; }

  /** The width of the widest age among the rows; the ages are read again when the rows or the minute change. */
  private widestAge(loaded: Loaded, now: number): number {
    const minute = Math.floor(now / MINUTE_MS);
    if (this.whenWidth === null || this.whenWidth.loaded !== loaded || this.whenWidth.minute !== minute) {
      this.whenWidth = { loaded, minute, width: Math.max(HEADERS.when.length, ...loaded.rows.map(row => formatAgo(Date.parse(row.recordedAt), now).length)) };
    }
    return this.whenWidth.width;
  }

  /** A column is shown whole or dropped and named; the title of an episode gives way last. */
  private layout(width: number, loaded: Loaded, now: number): { readonly columns: readonly ListColumn[]; readonly hidden: readonly string[] } {
    const fixed: Readonly<Record<FixedColumn, number>> = { ...loaded.widths, when: this.widestAge(loaded, now) };
    let kept: FixedColumn[] = ['status', 'kind', 'rev', 'when'];
    const titleWidth = (): number => width - MARKER_WIDTH - kept.reduce((sum, id) => sum + fixed[id] + COLUMN_GAP, 0);
    const hidden: string[] = [];
    for (const [id, needs] of DROP_ORDER) {
      if (titleWidth() >= needs) continue;
      kept = kept.filter(column => column !== id);
      hidden.push(HEADERS[id]);
    }
    return {
      columns: [{ id: 'episode', header: HEADERS.episode, width: Math.max(1, titleWidth()), align: 'left' },
        ...kept.map((id): ListColumn => ({ id, header: HEADERS[id], width: fixed[id], align: id === 'rev' ? 'right' : 'left' }))],
      hidden,
    };
  }

  private rowLine(row: EpisodeHead, columns: readonly ListColumn[], width: number, selected: boolean, now: number): string {
    const { theme } = this.options;
    const cells: Readonly<Record<ColumnId, string>> = {
      episode: theme.fg('text', shown(row.title)), status: theme.fg(stateColor(STATUS_STATE[row.status]), row.status), kind: theme.fg('muted', row.kind),
      rev: theme.fg('muted', formatCount(row.revision)), when: theme.fg('muted', formatAgo(Date.parse(row.recordedAt), now)),
    };
    return listRow(theme, width, columnCells(columns, columns.map(column => cells[column.id]), COLUMN_GAP), selected);
  }

  /**
   * One revision as lines: its heading, then each claim under its section and basis. With `reading`, the heading has
   * the time of the recording in full and each claim is followed by where its evidence came from.
   */
  private revisionLines(revision: Revision, current: Revision, width: number, now: number, reading: Reading | null): string[] {
    const { theme } = this.options;
    const heading = [theme.bold(theme.fg('text', `Revision ${formatCount(revision.revision)}`)), theme.fg(stateColor(STATUS_STATE[revision.status]), revision.status),
      theme.fg('muted', formatAgo(Date.parse(revision.recordedAt), now)), ...(reading === null ? [] : [theme.fg('muted', absolute(revision.recordedAt))]),
      theme.fg('muted', this.who(revision.owner))].join(theme.fg('dim', ' · '));
    const lines = this.paragraph(heading, width);
    if (revision.title !== current.title) lines.push(...this.paragraph(theme.fg('dim', `titled then: ${shown(revision.title)}`), width));
    for (const claim of revision.claims) {
      lines.push('', ...this.paragraph(theme.fg('muted', `${claim.section} (${claim.basis})`), width), ...shownLines(claim.text).flatMap(line => this.paragraph(theme.fg('text', line), width)));
      if (reading === null) continue;
      for (const ref of claim.evidence) {
        const source = this.sourceOf(reading, ref);
        lines.push(...this.paragraph(theme.fg('dim', source === null ? '← evidence unavailable' : `← ${absolute(source.at)} · ${shown(source.actor)} · ${this.who(source.session)}`), width));
      }
    }
    return lines;
  }

  /** The selected episode under the list: its title whole, its place and what it is, and its latest revision as far as the rows reach. */
  private previewLines(row: EpisodeHead, content: Revisions, place: string, width: number, rows: number, now: number): string[] {
    const { theme } = this.options;
    const lines = [...this.paragraph(theme.bold(theme.fg('text', shown(row.title))), width),
      ...this.paragraph(theme.fg('dim', `${place} · ${row.kind} · ${counted(row.revision, 'revision', 'revisions')}`), width), ''];
    if ('fault' in content) return [...lines, ...this.paragraph(theme.fg(stateColor('error'), `The episode could not be read: ${shown(content.fault)}`), width)].slice(0, rows);
    const latest = content.revisions[0]!;
    lines.push(...this.revisionLines(latest, latest, width, now, null));
    const earlier = content.revisions.length - 1;
    if (lines.length <= rows && earlier === 0) return lines;
    // The last row says what is not shown: the lines that the rows did not hold, and the revisions before this one.
    const whole = lines.length + 2 <= rows;
    const shownRows = whole ? [...lines, ''] : lines.slice(0, Math.max(0, rows - 1));
    const cut = whole ? 0 : lines.length - shownRows.length;
    const hidden = [...(cut > 0 ? [`… ${counted(cut, 'more line', 'more lines')}`] : []), ...(earlier > 0 ? [counted(earlier, 'earlier revision', 'earlier revisions')] : [])];
    return [...shownRows, ...this.paragraph(theme.fg('muted', `${hidden.join(' · ')} (${KEY.enter} read)`), width).slice(0, 1)];
  }

  private renderJournal(width: number): PanelParts {
    const { theme, status } = this.options;
    const now = this.options.now();
    const listed = this.listed();
    const header = [this.titleLine(width)];
    const session: KeyHint = { key: SESSION_KEY, action: this.mine ? 'all sessions' : 'this session' };
    const enabled = status.status.kind === 'ready' && status.status.enabled;
    const minute = Math.floor(now / MINUTE_MS);
    if (listed.kind !== 'episodes' || listed.loaded.rows.length === 0) {
      if (!this.isMeasuring) { this.listShown = 0; this.drawnMinute = minute; this.drawnJournal = listed.kind === 'episodes' ? listed.loaded.version : listed.kind; }
      if (listed.kind === 'fault') {
        return { header, body: this.paragraph(theme.fg(stateColor('error'), `The journal could not be read: ${shown(listed.reason)}`), width), footer: this.footer(width, [], [this.tabHint(), HINT.close]) };
      }
      // A journal with revisions and none of this session: the key that narrowed the list widens it again.
      const narrowed = listed.kind === 'episodes' && this.mine && listed.loaded.version > 0;
      const text = narrowed ? `This session has recorded no episode yet. ${SESSION_KEY} shows the episodes of all sessions.` : nothingRecorded(listed.kind === 'episodes', enabled);
      return { header, body: this.paragraph(theme.fg('muted', text), width), footer: this.footer(width, [], [...(narrowed ? [session] : []), this.tabHint(), HINT.close]) };
    }
    const { loaded } = listed;
    const layout = this.layout(width, loaded, now);
    header.push(truncateToWidth(columnHeader(theme, layout.columns, COLUMN_GAP), width, ''));
    const hints: KeyHint[] = [...(loaded.rows.length > 1 ? [HINT.select] : []), { key: KEY.enter, action: 'read' }, session, this.tabHint(), HINT.close];
    const hiddenColumns = layout.hidden.length === 0 ? [] : [`hidden at this width: ${layout.hidden.join(', ')}`];
    const footerWith = (notes: readonly string[]): string[] => this.footer(width, notes.length === 0 ? [] : this.paragraph(theme.fg('dim', notes.join(' · ')), width), hints);
    const place = `episode ${formatCount(this.position + 1)} of ${formatCount(loaded.rows.length)}${loaded.mine ? ' of this session' : ''}`;
    let footer = footerWith(hiddenColumns);
    let split = this.split(loaded.rows.length, this.between(header, footer));
    if (split.preview === 0) {
      // No episode stands under the list to say where the selection is: the footer says it, in a row that the list gives up.
      footer = footerWith([place, ...hiddenColumns]);
      split = { list: Math.min(loaded.rows.length, this.between(header, footer)), preview: 0 };
    }
    // Measuring draws the pane for a height that it may not get: only a drawn frame moves the window of the list.
    let top = this.listTop;
    if (this.position < top) top = this.position;
    if (this.position >= top + split.list) top = this.position - split.list + 1;
    top = Math.max(0, Math.min(top, loaded.rows.length - split.list));
    const body = loaded.rows.slice(top, top + split.list).map((row, index) => this.rowLine(row, layout.columns, width, top + index === this.position, now));
    let journal: JournalState = loaded.version;
    if (split.preview > 0) {
      const row = loaded.rows[this.position]!;
      const content = this.previewed(row.episodeId, loaded.version);
      if ('fault' in content) journal = 'fault';
      const preview = this.previewLines(row, content, place, width, split.preview, now);
      // The rows under the list are always as many: the pane does not change its height with the selection.
      body.push(frameRule(theme, width), ...preview, ...Array.from({ length: Math.max(0, split.preview - preview.length) }, () => ''));
    }
    if (!this.isMeasuring) { this.listTop = top; this.listShown = split.list; this.drawnMinute = minute; this.drawnJournal = journal; }
    return { header, body, footer };
  }

  // ---- Journal: one episode ------------------------------------------------------------------------------------------

  private renderReading(width: number, reading: Reading): PanelParts {
    const { theme } = this.options;
    const now = this.options.now();
    const several = this.loaded !== null && this.loaded.rows.length > 1;
    const neighbours: KeyHint[] = several ? [{ key: KEY.leftRight, action: 'previous/next episode' }] : [];
    const meta = `${TAB_LABELS.journal} · episode`;
    if ('fault' in reading.content) {
      return { header: [frameTitle(theme, width, { title: TITLE, meta }, 'none').line],
        body: this.paragraph(theme.fg(stateColor('error'), `The episode could not be read: ${shown(reading.content.fault)}`), width), footer: this.footer(width, [], [...neighbours, HINT.back]) };
    }
    const { revisions } = reading.content;
    const current = revisions[0]!;
    const first = revisions[revisions.length - 1]!;
    const count = revisions.length === 1 ? '1 revision' : `${formatCount(revisions.length)} revisions, the newest first`;
    const header = [
      frameTitle(theme, width, { title: TITLE, meta, right: theme.fg(stateColor(STATUS_STATE[current.status]), current.status) }, 'none').line,
      ...this.paragraph(theme.bold(theme.fg('text', shown(current.title))), width),
      ...this.paragraph(theme.fg('dim', `${current.kind} · ${count} · begun ${formatAgo(Date.parse(first.recordedAt), now)}`), width),
      '',
    ];
    const lines = revisions.flatMap((revision, index) => [...(index === 0 ? [] : ['']), ...this.revisionLines(revision, current, width, now, reading.evidence ? reading : null)]);
    const footer = this.footer(width, [], [HINT.scroll, HINT.page, ...neighbours, { key: EVIDENCE_KEY, action: reading.evidence ? 'hide evidence' : 'evidence' }, HINT.back]);
    // The line that says which lines are shown takes a row of the text, and only where the text does not fit without it.
    const room = this.between(header, footer);
    const positioned = lines.length > room;
    const rows = positioned ? Math.max(1, room - 1) : room;
    const view = this.window(lines, reading.scroll, rows);
    if (!this.isMeasuring) { reading.scroll = view.top; this.textShown = rows; this.drawnMinute = Math.floor(now / MINUTE_MS); }
    const position = positioned ? this.paragraph(theme.fg('dim', `lines ${formatCount(view.top + 1)}–${formatCount(view.top + view.shown.length)} of ${formatCount(lines.length)}`), width) : [];
    return { header, body: view.shown, footer: [...position, ...footer] };
  }
}

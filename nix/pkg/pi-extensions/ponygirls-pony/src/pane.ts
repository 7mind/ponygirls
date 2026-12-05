/**
 * /pony: the ponygirls extensions that answered, one row each (glyph, name,
 * state), the facts of the selected one under its row, and its actions in the
 * hint line: those its summary carries, else the entry's own. While it is open
 * it reads every summary again once a second. All texts come checked from the
 * kit's contract, which removes control characters.
 */
import { Key, decodeKittyPrintable, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi, type KeyId, type TuiMouseEvent } from "@earendil-works/pi-tui";
import {
  HINT, KEY, MARKER_WIDTH, PONY_ENTER, PONY_GROUP_SPAN, PanelLayout, factLines, frameRule, frameTitle, hintAt, keyHints, listRow, stateColor,
  type InlinePane, type KeyHint, type PanelParts, type PonyAction, type PonyEntry, type Span, type UiState, type UiTheme,
} from "@ponygirls/pi-ui";
import { EMPTY_TEXT, readRows, rowActions, stateCounts, type OverviewRow } from "./overview.ts";
import { firstShown, type BlockRange } from "./window.ts";

/** How often an open pane reads the summaries again. */
export const REFRESH_MS = 1000;
/**
 * Rows a pane that has to take its height from the terminal leaves to everything but its body: its title,
 * rule, hints and notice, the editor's border rows and pi's footer.
 */
const CHROME_ROWS = 9;
const TITLE = "Ponygirls";
/** Columns between the names and the states. */
const NAME_GAP = 2;
const HEADER_ROWS = 1;
const ALL_QUIET = "all quiet";
const CLOSE_ALIAS = "q";

export interface PonyPaneDeps<Context> {
  /** The entries collected when the pane opened, in overview order. */
  entries: readonly PonyEntry<Context>[];
  /** What the summaries are read with. */
  context: Context;
  theme: UiTheme;
  keys: { matches(data: string, action: "tui.select.cancel"): boolean };
  /** Terminal rows: the size the pane plans for until pi allocates it one. */
  rows(): number;
  requestRender(): void;
  close(): void;
  /** Runs an action of an entry: null when its command was sent, otherwise why it was not. */
  run(action: PonyAction): string | null;
  refreshEveryMs: number;
}

interface Notice {
  text: string;
  state: UiState;
}

/** A hint and what a click on it does; null where only the key acts. */
interface Hint {
  hint: KeyHint;
  click: (() => void) | null;
}

/** Where the last drawn frame put things, for the pointer. */
interface Geometry {
  top: number;
  blocks: readonly BlockRange[];
  bodyRows: number;
  footerRows: number;
  /** Row of the first hint line within the footer. */
  hintRow: number;
  hintSpans: readonly (readonly Span[])[];
  hints: readonly Hint[];
  /** The position of the row that was selected, and the actions the hints offered for it. */
  selected: number;
  actions: readonly PonyAction[];
}

/**
 * Whether the input is an action's key. A character arrives as itself, or as an escape sequence from a
 * terminal that reports every key that way: kitty's protocol, or xterm's modifyOtherKeys, which pi switches
 * on where kitty's is missing. A shifted character such as `?` comes with or without the key it is typed on.
 */
function pressed(data: string, key: string): boolean {
  if (key === PONY_ENTER) return matchesKey(data, Key.enter);
  return data === key || decodeKittyPrintable(data) === key || matchesKey(data, key as KeyId);
}

export class PonyPane<Context> extends PanelLayout implements InlinePane {
  readonly capturesViewportInput = true;

  private readonly deps: PonyPaneDeps<Context>;
  private rows: OverviewRow<Context>[];
  private read: string;
  private position = 0;
  private expandAll = false;
  private notice: Notice | null = null;
  /** The first entry of the window over a list longer than its viewport. */
  private first = 0;
  private geometry: Geometry | null = null;
  private timer: ReturnType<typeof setInterval> | null;

  constructor(deps: PonyPaneDeps<Context>) {
    super((width) => this.renderParts(width));
    this.deps = deps;
    this.rows = readRows(deps.entries, deps.context);
    this.read = this.fingerprint();
    this.timer = setInterval(() => this.tick(), deps.refreshEveryMs);
    // Reading summaries is no reason to keep the process alive.
    this.timer.unref();
  }

  dispose(): void {
    if (this.timer !== null) clearInterval(this.timer);
    this.timer = null;
  }

  /** The window over the list depends on the height: the frame after an allocation is drawn for the new one. */
  protected override viewportChanged(): void {
    this.deps.requestRender();
  }

  // ---- state ---------------------------------------------------------------------

  private fingerprint(): string {
    return JSON.stringify(this.rows.map((row) => row.summary));
  }

  /** Reads every summary again; the screen is drawn again only when one of them changed. */
  private tick(): void {
    this.rows = readRows(this.deps.entries, this.deps.context);
    const read = this.fingerprint();
    if (read === this.read) return;
    this.read = read;
    this.deps.requestRender();
  }

  private current(): OverviewRow<Context> | null {
    const row = this.rows[this.position];
    return row === undefined ? null : row;
  }

  private select(index: number): void {
    this.position = Math.max(0, Math.min(this.rows.length - 1, index));
  }

  private run(action: PonyAction): void {
    const refused = this.deps.run(action);
    this.notice = refused === null ? null : { text: refused, state: "attention" };
  }

  /**
   * The actions a key of the selected row runs: those the frame on screen shows in its hints, as a click on a
   * hint runs them. A reading may have changed the row's actions since that frame, and the key does what the
   * user read. Where no frame shows the selected row (none was drawn yet, or the selection moved since), the
   * row's own actions as last read: never those drawn for another row.
   */
  private offered(row: OverviewRow<Context>): readonly PonyAction[] {
    const drawn = this.geometry;
    return drawn !== null && drawn.selected === this.position ? drawn.actions : rowActions(row);
  }

  private toggleAll(): void {
    this.expandAll = !this.expandAll;
  }

  /** A page of entries: those whole on screen but one, so that the entry a page ends with begins the next. */
  private page(): number {
    const drawn = this.geometry;
    if (drawn === null) return 1;
    const end = drawn.top + drawn.bodyRows;
    return Math.max(1, drawn.blocks.filter((block) => block.start >= drawn.top && block.end <= end).length - 1);
  }

  // ---- input ---------------------------------------------------------------------

  handleInput(data: string): void {
    if (this.deps.keys.matches(data, "tui.select.cancel") || data === CLOSE_ALIAS) {
      this.deps.close();
      return;
    }
    this.notice = null;
    const page = this.page();
    const row = this.current();
    if (matchesKey(data, Key.up)) this.select(this.position - 1);
    else if (matchesKey(data, Key.down)) this.select(this.position + 1);
    else if (matchesKey(data, Key.pageUp)) this.select(this.position - page);
    else if (matchesKey(data, Key.pageDown)) this.select(this.position + page);
    else if (matchesKey(data, Key.home)) this.select(0);
    else if (matchesKey(data, Key.end)) this.select(this.rows.length - 1);
    else if (matchesKey(data, Key.tab)) this.toggleAll();
    else if (row !== null) {
      const action = this.offered(row).find((candidate) => pressed(data, candidate.key));
      if (action !== undefined) this.run(action);
    }
    this.deps.requestRender();
  }

  override handleMouse(event: TuiMouseEvent): ReturnType<PanelLayout["handleMouse"]> {
    const handled = (render: boolean): NonNullable<ReturnType<PanelLayout["handleMouse"]>> =>
      ({ handled: true, render, target: { component: this, originX: event.screenX - event.x, originY: event.screenY - event.y, width: event.width, height: event.height } });
    if (event.type === "wheel" && event.wheelDelta) {
      this.notice = null;
      this.select(this.position + event.wheelDelta);
      return handled(true);
    }
    if ((event.type !== "press" && event.type !== "click") || event.button !== "left" || this.geometry === null) return undefined;
    const act = this.pointerAction(event, this.geometry);
    if (act === null) return undefined;
    // The dispatcher synthesizes the click from this press target; only the click acts.
    if (event.type === "press") return handled(false);
    this.notice = null;
    act();
    return handled(true);
  }

  /** What a click at the event's place does: select the row there, or what the hint there does. */
  private pointerAction(event: TuiMouseEvent, frame: Geometry): (() => void) | null {
    const footerRow = event.y - (event.height - frame.footerRows);
    if (footerRow >= 0) {
      const index = hintAt(frame.hintSpans[footerRow - frame.hintRow], event.x);
      const hint = index === undefined ? undefined : frame.hints[index];
      return hint === undefined ? null : hint.click;
    }
    const bodyRow = event.y - HEADER_ROWS;
    if (bodyRow < 0 || bodyRow >= frame.bodyRows) return null;
    const line = frame.top + bodyRow;
    const index = frame.blocks.findIndex((block) => line >= block.start && line < block.end);
    return index === -1 ? null : () => this.select(index);
  }

  // ---- rendering -----------------------------------------------------------------

  /** Lines between the title and the footer: what pi's layout gave the pane, or what the terminal leaves it. */
  private bodyRows(): number {
    return Math.max(1, this.bodyHeight(this.deps.rows() - CHROME_ROWS));
  }

  /** `shown` is the range of entries whose rows are on screen when the list is longer than its viewport, else null. */
  private titleLine(width: number, shown: { first: number; last: number } | null): string {
    const th = this.deps.theme;
    const count = this.rows.length;
    if (count === 0) return frameTitle(th, width, { title: TITLE }, "none").line;
    const counts = stateCounts(this.rows);
    const right = counts.length === 0 ? th.fg("muted", ALL_QUIET)
      : counts.map((count) => th.fg(stateColor(count.state), count.text)).join(th.fg("dim", " · "));
    const extensions = `${count} ${count === 1 ? "extension" : "extensions"}`;
    const meta = shown === null ? extensions : `${shown.first + 1}–${shown.last + 1} of ${extensions}`;
    return frameTitle(th, width, { title: TITLE, meta, right }, "none").line;
  }

  /** `actions`: those of the selected row, or null when there is no row. */
  private hints(actions: readonly PonyAction[] | null): Hint[] {
    if (actions === null) return [{ hint: HINT.close, click: () => this.deps.close() }];
    return [
      ...(this.rows.length > 1 ? [{ hint: HINT.select, click: null }] : []),
      ...actions.map((action) => ({ hint: { key: action.key === PONY_ENTER ? KEY.enter : action.key, action: action.label }, click: () => this.run(action) })),
      { hint: { key: KEY.tab, action: this.expandAll ? "selected widget only" : "all widgets" }, click: () => this.toggleAll() },
      { hint: HINT.close, click: () => this.deps.close() },
    ];
  }

  /** The whole list: a row per entry, the facts of an expanded one under it, a blank line between groups. */
  private body(width: number): { lines: string[]; blocks: BlockRange[] } {
    const th = this.deps.theme;
    if (this.rows.length === 0) {
      return { lines: wrapTextWithAnsi(th.fg("dim", EMPTY_TEXT), width).map((line) => truncateToWidth(line, width, "")), blocks: [] };
    }
    const glyphWidth = Math.max(...this.rows.map((row) => visibleWidth(row.entry.glyph)));
    const nameWidth = Math.max(...this.rows.map((row) => visibleWidth(row.entry.title)));
    // The facts start under the names: the kit's own gutter takes the place of the row marker.
    const indent = " ".repeat(glyphWidth + 1);
    const under = " ".repeat(MARKER_WIDTH + glyphWidth + 1);
    const lines: string[] = [];
    const blocks: BlockRange[] = [];
    let group: number | null = null;
    this.rows.forEach((row, index) => {
      const { entry, summary } = row;
      const rowGroup = Math.floor(entry.order / PONY_GROUP_SPAN);
      if (group !== null && rowGroup !== group) lines.push("");
      group = rowGroup;
      const start = lines.length;
      const selected = index === this.position;
      const glyph = `${entry.glyph}${" ".repeat(glyphWidth - visibleWidth(entry.glyph))}`;
      const name = `${entry.title}${" ".repeat(nameWidth - visibleWidth(entry.title) + NAME_GAP)}`;
      const state = th.fg(stateColor(summary.state.state), summary.state.text);
      // A state is shown whole: one that does not fit beside the names goes under its name.
      const beside = MARKER_WIDTH + glyphWidth + 1 + nameWidth + NAME_GAP + visibleWidth(summary.state.text) <= width;
      const content = beside ? `${glyph} ${th.fg("text", name)}${state}` : `${glyph} ${th.fg("text", entry.title)}`;
      // The kit's row is never narrower than its marker; a pane that narrow still gets lines of its width.
      lines.push(truncateToWidth(listRow(th, width, content, selected), width, ""));
      if (!beside) {
        for (const line of wrapTextWithAnsi(state, Math.max(1, width - under.length))) lines.push(truncateToWidth(`${under}${line}`, width, ""));
      }
      if (selected || this.expandAll) {
        for (const line of factLines(th, Math.max(1, width - indent.length), summary.facts)) lines.push(truncateToWidth(`${indent}${line}`, width, ""));
      }
      blocks.push({ start, end: lines.length });
    });
    return { lines, blocks };
  }

  private renderParts(width: number): PanelParts {
    const w = Math.max(1, Math.floor(width));
    const th = this.deps.theme;
    const row = this.current();
    const actions = row === null ? null : rowActions(row);
    const hints = this.hints(actions);
    const drawn = keyHints(th, w, hints.map((item) => item.hint));
    const notice = this.notice === null ? [] : wrapTextWithAnsi(th.fg(stateColor(this.notice.state), this.notice.text), w);
    const footer = [frameRule(th, w), ...notice, ...drawn.lines];
    const { lines, blocks } = this.body(w);
    const visible = this.bodyRows();
    const windowed = lines.length > visible;
    const first = firstShown(blocks, this.position, visible, this.first);
    const start = blocks[first];
    const top = start === undefined ? 0 : start.start;
    const shown = lines.slice(top, top + visible);
    // A list longer than its viewport fills it wherever its window ends: the pane keeps its height as the selection moves.
    const body = windowed ? [...shown, ...Array.from({ length: visible - shown.length }, () => "")] : shown;
    const last = blocks.findLastIndex((block) => block.start < top + visible);
    // Measuring draws at the natural height: neither the window nor the pointer's map follow it.
    if (!this.isMeasuring) {
      this.first = first;
      this.geometry = { top, blocks, bodyRows: body.length, footerRows: footer.length, hintRow: 1 + notice.length, hintSpans: drawn.spans, hints,
        selected: this.position, actions: actions === null ? [] : actions };
    }
    return { header: [this.titleLine(w, windowed ? { first, last } : null)], body, footer };
  }
}

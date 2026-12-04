/** Keyboard-only decisions inbox. Persistence/CAS belongs to the injected store callbacks. */
import type { Theme } from "@earendil-works/pi-coding-agent";
import {
  CURSOR_MARKER, Editor, Key, Markdown, SelectList, isKeyRelease, isKeyRepeat, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi,
  type Component, type Focusable, type MarkdownTheme, type TUI,
} from "@earendil-works/pi-tui";
import { HINT, KEY, MARKER_WIDTH, PanelLayout, type PanelParts, ctrlKey, fit as fitCell, frameRule, frameTitle, keyHints, listRow, type KeyHint, type UiFg } from "@ponygirls/pi-ui";
import type { Decision } from "./store.ts";
import { relativeTime } from "./time.ts";

export type RetainedAnswers = Map<string, { revision: number; text: string }>;

export interface DecisionsPaneCallbacks {
  tui: TUI;
  retainedAnswers: RetainedAnswers;
  /**
   * All questions in inbox order, including answered and dismissed ones. Called on every frame and key press:
   * return the same array while nothing changed, and the pane does no work for the rows it does not show.
   */
  load(): readonly Decision[];
  /** Must throw on a stale revision or failed save; the pane retains the draft. */
  resolve(decision: Decision, status: "answered" | "dismissed" | "pending", answer: string | null): void;
  close(): void;
  requestRender(): void;
}

type Draft = {
  base: Decision;
  status: "answered" | "dismissed" | "pending";
  answer: string | null;
  mode: "editor" | "options" | "confirm";
  choice: number;
  optionSeed?: string;
};

// Stored text is untrusted. Strip terminal commands (including C1 forms and
// incomplete sequences), bidi overrides, and C0 controls, not Unicode graphemes.
const STRINGS = /(?:\x1b[\]PX^_]|[\x90\x98\x9d\x9e\x9f])[\s\S]*?(?:\x07|\x1b\\|\x9c|$)/g;
const CSI = /(?:\x1b\[|\x9b)[0-?]*[ -/]*[@-~]/g;
function clean(text: string, styling: boolean): string {
  const stripped = text.replace(STRINGS, "");
  const parts = styling ? stripped.split(/(\x1b\[[\d;:]*m)/g) : [stripped];
  return parts.map((part, i) => styling && i % 2 ? part : part.replace(CSI, "")
    .replace(/\x1b[ -/]*[0-~]?/g, "")
    .replace(/\r\n?/g, "\n").replace(/\t/g, "    ")
    .replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]/g, "")).join("");
}
const sanitize = (text: string) => clean(text, false);
const oneLine = (text: string) => sanitize(text).replace(/\n/g, " ");

const STATUS_STYLE: Readonly<Record<Decision["status"], { glyph: string; color: UiFg }>> = {
  pending: { glyph: "?", color: "warning" },
  answered: { glyph: "✓", color: "success" },
  dismissed: { glyph: "–", color: "muted" },
};
const statusLabel = (status: Decision["status"]) => `${STATUS_STYLE[status].glyph} ${status}`;
/** Widest status cell: "– dismissed". */
const STATUS_WIDTH = 11;
const COLUMN_GAP = "   ";
const SECTION_INDENT = "  ";
const MAX_LIST_ROWS = 8;
/** Lines of the pane's height that every listed row is given; taller rows reduce the number of rows shown. */
const MIN_ROW_BUDGET = 3;
const MAX_WARNING_LINES = 2;
const MAX_HINT_LINES = 4;

const SAVE_KEY = ctrlKey("s");
const REBASE_KEY = ctrlKey("r");
const LIST_HINTS: readonly KeyHint[] = [
  HINT.select, { key: KEY.enter, action: "detail" }, { key: KEY.tab, action: "pending/all" },
  { key: KEY.page, action: "scroll detail" }, HINT.close,
];
const DETAIL_HINTS: readonly KeyHint[] = [HINT.scroll, HINT.page, HINT.back, { key: KEY.tab, action: "pending/all" }];
const ACTION_HINTS: readonly KeyHint[] = [
  { key: "a/e", action: "answer" }, { key: "1–9/o", action: "options" }, { key: "d", action: "dismiss" }, { key: "u", action: "reopen" },
];
const EDITOR_HINTS: readonly KeyHint[] = [{ key: KEY.enter, action: "newline" }, { key: SAVE_KEY, action: "save" }, { key: KEY.esc, action: "back" }];
const REBASE_HINTS: readonly KeyHint[] = [{ key: REBASE_KEY, action: "reload latest revision, keeping draft" }];
const OPTIONS_HINTS: readonly KeyHint[] = [
  { key: "↑↓/1–9", action: "choose" }, { key: SAVE_KEY, action: "save" }, { key: "e", action: "edit" }, { key: KEY.esc, action: "discard" },
];

/** A detail section: a styled label over an indented, sanitized Markdown body. */
interface Section {
  label: string;
  body: string;
}

/**
 * Tab toggles pending/all. Arrows select; Enter expands detail; PgUp/PgDn
 * scroll detail. a/e edits, o or 1–9 selects options, d dismisses, u reopens.
 * Only Ctrl+S writes. Enter in the editor inserts a newline.
 * Render reloads current records; a draft retains its original CAS revision.
 * Ctrl+R explicitly adopts the latest revision without dropping draft text.
 */
export class DecisionsPane extends PanelLayout implements Component, Focusable {
  get capturesViewportInput(): boolean { return this.draft?.mode !== "confirm"; }

  private items: readonly Decision[] = [];
  /** What the tab lists, derived once per loaded array and tab; frames only read it. */
  private listing: { items: readonly Decision[]; all: boolean; list: readonly Decision[]; pending: number; idWidth: number } | null = null;
  private selectedId: string | null;
  private all = false;
  private detail = false;
  private scroll = 0;
  private detailRows = 1;
  private detailLength = 0;
  private draft: Draft | null = null;
  private editor: Editor | null = null;
  private choices: SelectList | null = null;
  private pasteBuffer: string | null = null;
  private exitArmed = false;
  private notice = "";
  private loadError = "";
  private hasFocus = false;
  private markdownTheme: MarkdownTheme;
  private sectionCache: { key: string; lines: string[] } | null = null;
  private theme: Theme;
  private callbacks: DecisionsPaneCallbacks;
  private projectName: string;
  private getHeight: () => number;
  private sessionId: string;

  constructor(theme: Theme, callbacks: DecisionsPaneCallbacks, projectName: string, initialId: string | null, getHeight: () => number, sessionId: string) {
    super((width) => this.renderParts(width));
    this.theme = theme;
    this.callbacks = callbacks;
    this.projectName = projectName;
    this.getHeight = getHeight;
    this.sessionId = sessionId;
    this.selectedId = initialId;
    this.markdownTheme = {
      heading: (s) => theme.fg("mdHeading", s), link: (s) => theme.fg("mdLink", s),
      linkUrl: (s) => theme.fg("mdLinkUrl", s), code: (s) => theme.fg("mdCode", s),
      codeBlock: (s) => theme.fg("mdCodeBlock", s), codeBlockBorder: (s) => theme.fg("mdCodeBlockBorder", s),
      quote: (s) => theme.fg("mdQuote", s), quoteBorder: (s) => theme.fg("mdQuoteBorder", s),
      hr: (s) => theme.fg("mdHr", s), listBullet: (s) => theme.fg("mdListBullet", s),
      bold: (s) => theme.bold(s), italic: (s) => theme.italic(s),
      strikethrough: (s) => theme.strikethrough(s), underline: (s) => theme.underline(s),
    };
    this.refresh();
    const initial = this.items.find((d) => d.id === initialId);
    if (initial) {
      this.all = initial.status !== "pending";
      this.selectedId = initial.id;
      this.detail = true;
    } else if (initialId) this.notice = "Requested decision was not found.";
  }

  get focused(): boolean { return this.hasFocus; }
  set focused(value: boolean) {
    this.hasFocus = value;
    if (this.editor) this.editor.focused = value && this.draft?.mode === "editor";
  }

  invalidate(): void { super.invalidate(); this.sectionCache = null; this.editor?.invalidate(); }

  /** Also called on every render and key event; does not replace an active draft. */
  refresh(): void {
    try {
      const items = this.callbacks.load();
      this.loadError = "";
      // The same array means that nothing changed: no row is looked at again.
      if (items === this.items) return;
      const index = Math.max(0, this.visible().findIndex((d) => d.id === this.selectedId));
      this.items = items;
      this.keepSelection(index);
    } catch (error) { this.loadError = `Cannot load decisions: ${String(error)}`; }
  }

  /** Selects the row at `index` when the selected question is no longer listed. */
  private keepSelection(index: number): void {
    const list = this.visible();
    if (list.some((d) => d.id === this.selectedId)) return;
    this.selectedId = list[Math.min(index, list.length - 1)]?.id ?? null;
    if (!this.draft) this.scroll = 0;
  }

  private listed(): { list: readonly Decision[]; pending: number; idWidth: number } {
    if (this.listing === null || this.listing.items !== this.items || this.listing.all !== this.all) {
      const pending = this.items.filter((d) => d.status === "pending");
      const list = this.all ? this.items : pending;
      let idWidth = 0;
      for (const item of list) idWidth = Math.max(idWidth, visibleWidth(oneLine(item.id)));
      this.listing = { items: this.items, all: this.all, list, pending: pending.length, idWidth };
    }
    return this.listing;
  }

  private visible(): readonly Decision[] { return this.listed().list; }
  private current(): Decision | undefined { return this.items.find((d) => d.id === this.selectedId); }
  private latest(): Decision | undefined { return this.items.find((d) => d.id === this.draft?.base.id); }
  private changed(): boolean { return !!this.draft && this.latest()?.revision !== this.draft.base.revision; }
  private redraw(): void { this.callbacks.requestRender(); }

  private makeChoices(rows: number): SelectList {
    const draft = this.draft!;
    const list = new SelectList(draft.base.options.map((option, i) => ({ value: String(i), label: `${i + 1}. ${oneLine(option)}` })), Math.max(1, rows), {
      selectedPrefix: (s) => this.theme.fg("accent", s), selectedText: (s) => this.theme.fg("accent", s),
      description: (s) => this.theme.fg("muted", s), scrollInfo: (s) => this.theme.fg("dim", s), noMatch: (s) => this.theme.fg("dim", s),
    });
    list.setSelectedIndex(draft.choice);
    list.onSelectionChange = (item) => {
      draft.choice = Number(item.value);
      draft.answer = draft.base.options[draft.choice]!;
      this.scroll = 0;
    };
    // Enter merely selects; it is deliberately NOT a persistence action.
    list.onSelect = () => { this.notice = `Option selected. ${SAVE_KEY} saves; e edits it.`; };
    return list;
  }

  private start(mode: Draft["mode"], status: Draft["status"], choice: number): void {
    const decision = this.current();
    if (!decision) return;
    this.notice = "";
    this.scroll = 0;
    this.draft = { base: { ...decision, options: [...decision.options] }, mode, status, choice, answer: status === "answered" ? decision.answer ?? "" : null };
    if (mode === "options") {
      if (!decision.options.length) { this.draft = null; this.notice = "No options; press a to write an answer."; return; }
      this.draft.answer = decision.options[choice]!;
      this.choices = this.makeChoices(5);
    } else if (mode === "editor") {
      const retained = this.callbacks.retainedAnswers.get(decision.id);
      if (retained?.revision === decision.revision) this.draft.answer = retained.text;
      else this.callbacks.retainedAnswers.delete(decision.id);
      this.edit();
    }
  }

  private edit(): void {
    if (!this.draft) return;
    const text = sanitize(this.draft.answer ?? "");
    if (this.draft.mode === "options") this.draft.optionSeed = text;
    this.draft.mode = "editor";
    this.editor = new Editor(this.callbacks.tui, {
      borderColor: (s) => this.theme.fg("borderMuted", s),
      selectList: {
        selectedPrefix: (s) => this.theme.fg("accent", s), selectedText: (s) => this.theme.fg("accent", s),
        description: (s) => this.theme.fg("muted", s), scrollInfo: (s) => this.theme.fg("dim", s), noMatch: (s) => this.theme.fg("dim", s),
      },
    });
    this.editor.disableSubmit = true;
    this.editor.setText(text);
    this.editor.focused = this.hasFocus;
  }

  private editorText(): string {
    return sanitize(this.editor!.getExpandedText());
  }

  private dirtyAnswer(): string | undefined {
    if (this.draft?.mode !== "editor") return undefined;
    const text = this.editorText();
    const baseline = this.draft.optionSeed ?? sanitize(this.draft.base.answer ?? "");
    return text !== baseline ? text : undefined;
  }

  retainAnswer(): boolean {
    if (this.draft?.mode !== "editor") return false;
    const { id, revision } = this.draft.base;
    const text = this.dirtyAnswer();
    if (text !== undefined) this.callbacks.retainedAnswers.set(id, { revision, text });
    else if (this.draft.optionSeed === undefined) this.callbacks.retainedAnswers.delete(id);
    return text !== undefined;
  }

  private resetDraft(): void {
    this.draft = null;
    this.editor = null;
    this.choices = null;
    this.pasteBuffer = null;
    this.exitArmed = false;
    this.scroll = 0;
  }

  private save(): void {
    const draft = this.draft;
    if (!draft) return;
    if (draft.mode === "editor") draft.answer = this.editorText();
    if (draft.status === "answered" && !draft.answer?.trim()) { this.notice = "An answer cannot be empty."; return; }
    if (this.loadError) { this.notice = "Cannot save while loading decisions fails; your draft is retained."; return; }
    try {
      this.callbacks.resolve(draft.base, draft.status, draft.answer);
      this.callbacks.retainedAnswers.delete(draft.base.id);
      this.detail = false;
      this.resetDraft();
      this.notice = draft.status === "pending" ? "Reopened." : draft.status === "dismissed" ? "Dismissed." : "Answer saved.";
      this.refresh();
      if (draft.base.status === "pending" && draft.status === "answered" && !this.loadError
        && !this.items.some((item) => item.status === "pending")) this.callbacks.close();
    } catch (error) { this.notice = `Save failed; draft retained: ${String(error)}`; }
  }

  private editorInput(data: string): void {
    const begin = "\x1b[200~", end = "\x1b[201~";
    if (this.pasteBuffer !== null || data.includes(begin)) {
      const start = data.indexOf(begin);
      if (this.pasteBuffer === null) {
        if (start > 0) this.editor!.handleInput(data.slice(0, start));
        this.pasteBuffer = data.slice(start + begin.length);
      } else this.pasteBuffer += data;
      const stop = this.pasteBuffer.indexOf(end);
      if (stop < 0) return;
      const text = this.pasteBuffer;
      this.pasteBuffer = null;
      this.editor!.handleInput(begin + sanitize(text.slice(0, stop)) + end);
      if (text.length > stop + end.length) this.editorInput(text.slice(stop + end.length));
    } else this.editor!.handleInput(matchesKey(data, Key.enter) ? "\n" : data);
    const text = this.editor!.getExpandedText();
    const safe = sanitize(text);
    if (safe !== text) this.editor!.setText(safe);
  }

  handleInput(data: string): void {
    this.refresh();
    // Paste bytes are text, not pane shortcuts, even across input packets.
    if (this.draft?.mode === "editor" && (this.pasteBuffer !== null || data.includes("\x1b[200~"))) {
      this.exitArmed = false;
      this.editorInput(data); this.redraw(); return;
    }
    const escape = matchesKey(data, Key.escape);
    if (escape && (isKeyRepeat(data) || isKeyRelease(data))) return;
    const cancel = escape || matchesKey(data, "ctrl+c");
    if (this.draft) {
      if (escape && !this.exitArmed && this.dirtyAnswer() !== undefined) {
        this.exitArmed = true;
        this.redraw();
        return;
      }
      this.exitArmed = false;
      if (cancel) {
        this.notice = this.draft.mode !== "editor" ? "Draft discarded." : this.retainAnswer() ? "Draft kept. Press a/e to resume." : "";
        this.resetDraft();
      } else if (matchesKey(data, "ctrl+s")) this.save();
      else if (matchesKey(data, "ctrl+r")) {
        const latest = this.latest();
        if (latest) {
          this.draft.base = { ...latest, options: [...latest.options] };
          // Keep the exact staged text, even if the options changed externally.
          if (this.draft.mode === "options") this.edit();
          this.notice = `Latest revision loaded; draft kept. Review before ${SAVE_KEY}.`;
        } else this.notice = "Decision no longer exists; draft kept.";
      } else if (this.draft.mode === "editor") this.editorInput(data);
      else if (this.draft.mode === "options") {
        if (data === "e" || data === "a") this.edit();
        else if (/^[1-9]$/.test(data) && Number(data) <= this.draft.base.options.length) {
          this.draft.choice = Number(data) - 1;
          this.draft.answer = this.draft.base.options[this.draft.choice]!;
          this.choices!.setSelectedIndex(this.draft.choice);
        }
        else this.choices!.handleInput(data);
      }
      this.redraw();
      return;
    }
    if (cancel || data === "q") {
      if (this.detail) { this.detail = false; this.scroll = 0; }
      else { this.callbacks.close(); return; }
    } else if (matchesKey(data, Key.tab)) {
      this.all = !this.all; this.refresh(); this.keepSelection(0); this.scroll = 0;
    } else if (data === "r") this.notice = "Refreshed.";
    else if (matchesKey(data, Key.enter)) { this.detail = true; this.scroll = 0; }
    else if (data === "a" || data === "e") this.start("editor", "answered", 0);
    else if (data === "o") this.start("options", "answered", 0);
    else if (/^[1-9]$/.test(data) && Number(data) <= (this.current()?.options.length ?? 0)) this.start("options", "answered", Number(data) - 1);
    else if (data === "d" && this.current()?.status !== "dismissed") this.start("confirm", "dismissed", 0);
    else if (data === "u" && this.current()?.status !== "pending") this.start("confirm", "pending", 0);
    else {
      const up = matchesKey(data, Key.up) || data === "k";
      const down = matchesKey(data, Key.down) || data === "j";
      const pgUp = matchesKey(data, Key.pageUp), pgDown = matchesKey(data, Key.pageDown);
      if (pgUp || pgDown || (this.detail && (up || down))) {
        this.scroll = Math.max(0, Math.min(Math.max(0, this.detailLength - this.detailRows), this.scroll + (up || pgUp ? -1 : 1) * (pgUp || pgDown ? this.detailRows : 1)));
      } else if (up || down) {
        const items = this.visible();
        const index = items.findIndex((d) => d.id === this.selectedId);
        this.selectedId = items[Math.max(0, Math.min(items.length - 1, index + (up ? -1 : 1)))]?.id ?? null;
        this.scroll = 0;
      } else if (matchesKey(data, Key.home)) this.scroll = 0;
      else if (matchesKey(data, Key.end)) this.scroll = Math.max(0, this.detailLength - this.detailRows);
    }
    this.redraw();
  }

  /** Section labels are styled here; only bodies go through Markdown, so no literal headings. */
  private sections(sections: readonly Section[], width: number): string[] {
    const key = JSON.stringify([width, sections]);
    if (this.sectionCache?.key === key) return this.sectionCache.lines;
    const bodyWidth = Math.max(1, width - SECTION_INDENT.length);
    const lines = sections.flatMap((section) => [
      this.theme.bold(this.theme.fg("accent", oneLine(section.label))),
      // Markdown may generate hyperlinks or decode entities: only generated SGR
      // styling is allowed through; never replay OSC, DCS, or cursor commands.
      ...new Markdown(sanitize(section.body), 0, 0, this.markdownTheme).render(bodyWidth).map((line) => SECTION_INDENT + clean(line, true)),
    ]);
    this.sectionCache = { key, lines };
    return lines;
  }

  private detailSections(d: Decision): Section[] {
    return [
      { label: "Question", body: d.question },
      { label: "Created", body: `${relativeTime(d.createdAt, Date.now())} (${new Date(d.createdAt).toISOString().slice(0, 16).replace("T", " ")} UTC)` },
      { label: "Modified", body: `${relativeTime(d.updatedAt, Date.now())} (${new Date(d.updatedAt).toISOString().slice(0, 16).replace("T", " ")} UTC)` },
      d.context ? { label: "Context", body: d.context } : null,
      d.options.length ? { label: "Options", body: d.options.map((s, i) => `${i + 1}. ${s}`).join("\n") } : null,
      d.recommendation ? { label: "Recommendation", body: d.recommendation } : null,
      d.answer !== null ? { label: "Saved answer", body: d.answer } : null,
      { label: "Originating session", body: d.sessionId },
    ].filter((section): section is Section => section !== null);
  }

  /** Glyph and status word in the status colour, padded to `width` columns. */
  private statusCell(status: Decision["status"], width: number): string {
    return this.theme.fg(STATUS_STYLE[status].color, fitCell(statusLabel(status), width));
  }

  private sessionLabel(item: Decision): string {
    return item.sessionId === this.sessionId ? this.theme.fg("accent", "[this session]") : "";
  }

  /** Short dim id, glyph+colour status, question; secondary text is muted inside the selection band. */
  private row(item: Decision, selected: boolean, idWidth: number, width: number): string[] {
    const id = this.theme.fg(selected ? "muted" : "dim", fitCell(oneLine(item.id), idWidth));
    const prefix = [id, this.statusCell(item.status, STATUS_WIDTH), this.sessionLabel(item)].filter(Boolean).join(COLUMN_GAP);
    const ages = this.theme.fg("muted", `created ${relativeTime(item.createdAt, Date.now())} · modified ${relativeTime(item.updatedAt, Date.now())}`);
    const questionWidth = width - visibleWidth(prefix) - visibleWidth(ages) - 2 * COLUMN_GAP.length;
    if (questionWidth > 0) {
      return [`${prefix}${COLUMN_GAP}${this.theme.fg("text", fitCell(oneLine(item.question), questionWidth))}${COLUMN_GAP}${ages}`];
    }
    return [truncateToWidth(`${prefix}${COLUMN_GAP}${this.theme.fg("text", oneLine(item.question))}`, width, "…"),
      ...wrapTextWithAnsi(ages, Math.max(1, width))];
  }

  private viewport(lines: string[], rows: number): string[] {
    const detailRows = Math.max(1, rows);
    const scroll = Math.max(0, Math.min(this.scroll, lines.length - detailRows));
    if (!this.isMeasuring) {
      this.detailRows = detailRows;
      this.detailLength = lines.length;
      this.scroll = scroll;
    }
    return lines.slice(scroll, scroll + rows);
  }

  private renderParts(width: number): PanelParts {
    if (!this.isMeasuring) this.refresh();
    const w = Math.max(0, Math.floor(width)), height = Math.max(0, Math.floor(this.height(this.getHeight())));
    if (!w || !height) return { header: [], body: [], footer: [] };
    const fit = (s: string) => truncateToWidth(s, w, "…");
    const dim = (s: string) => this.theme.fg("dim", s);
    const draft = this.draft, d = draft?.base ?? this.current();
    const warning = [this.exitArmed ? `Press ${KEY.esc} again to leave. Draft will be kept.` : "", this.loadError, this.notice,
      this.changed() ? `Changed elsewhere; draft kept. ${REBASE_KEY} adopts latest revision.` : ""].filter(Boolean).join(" ");
    const hints: (readonly KeyHint[])[] = draft?.mode === "editor" ? [EDITOR_HINTS, REBASE_HINTS]
      : draft?.mode === "options" ? [OPTIONS_HINTS]
      : draft ? [[{ key: SAVE_KEY, action: `confirm ${draft.status === "pending" ? "reopen" : "dismiss"}` }, { key: KEY.esc, action: "cancel" }]]
      : [this.detail ? DETAIL_HINTS : LIST_HINTS, ACTION_HINTS];
    const foot = [
      ...warning ? wrapTextWithAnsi(this.theme.fg("warning", oneLine(warning)), w).slice(0, MAX_WARNING_LINES) : [],
      ...hints.flatMap((group) => keyHints(this.theme, w, group).lines).slice(0, MAX_HINT_LINES),
    ].slice(0, Math.max(0, height - (draft?.mode === "editor" ? 3 : 1) - 1));
    const bottom = foot.length ? [frameRule(this.theme, w), ...foot] : [];
    const { pending } = this.listed();
    const out = [frameTitle(this.theme, w, {
      title: "Decisions",
      tabs: { labels: [`pending ${pending}`, "all"], active: this.all ? 1 : 0 },
      right: dim(oneLine(this.projectName)),
    }, "none").line];
    let rows = Math.max(0, height - bottom.length - 1);
    if (rows && !draft && !this.detail) {
      const { list, idWidth } = this.listed();
      const rowWidth = Math.max(0, w - MARKER_WIDTH);
      const index = Math.max(0, list.findIndex((item) => item.id === this.selectedId));
      const available = rows;
      const around = (count: number): readonly Decision[] => {
        const from = Math.max(0, Math.min(index - Math.floor(count / 2), list.length - count));
        return list.slice(from, from + count);
      };
      const fitting = (rowHeight: number): number =>
        Math.min(Math.max(1, Math.floor(available / Math.max(MIN_ROW_BUDGET, rowHeight))), MAX_LIST_ROWS, Math.max(1, list.length));
      // Only rows that can be shown are drawn, however many the tab holds. Rows of up to MIN_ROW_BUDGET lines
      // do not reduce the count, so the widest window is drawn and narrowed if one of its rows is taller.
      const drawn = around(fitting(1)).map((item) => ({ item, lines: this.row(item, item.id === this.selectedId, idWidth, rowWidth) }));
      const shown = new Set(around(fitting(Math.max(1, ...drawn.map((row) => row.lines.length)))));
      const listLines = drawn.filter((row) => shown.has(row.item)).flatMap((row) =>
        row.lines.map((line) => listRow(this.theme, w, line, row.item.id === this.selectedId)));
      out.push(...(listLines.length ? listLines : [dim(`No pending decisions. ${KEY.tab} shows history.`)]));
      rows -= listLines.length || 1;
      if (d && rows > 1) { out.push(frameRule(this.theme, w)); rows--; }
    }
    if (!d && rows > 0 && this.detail) out.push(dim(`No pending decisions. ${KEY.tab} shows history.`));
    if (d && rows > 0) {
      if (draft || this.detail) {
        out.push([dim(oneLine(d.id)), this.statusCell(d.status, visibleWidth(statusLabel(d.status))), this.sessionLabel(d)].filter(Boolean).join(COLUMN_GAP));
        rows--;
      }
      if (draft?.mode === "editor") {
        const lines = this.editor!.render(w);
        // The builtin editor has a five-line minimum. Crop around its cursor
        // at short heights, retaining the IME marker instead of a fixed prefix.
        const cursor = lines.findIndex((s) => s.includes(CURSOR_MARKER));
        const start = Math.max(0, Math.min(Math.max(0, cursor - Math.floor(rows / 2)), lines.length - rows));
        out.push(...lines.slice(start, start + rows));
      } else if (draft?.mode === "options") {
        const count = Math.min(d.options.length + 1, Math.max(1, Math.floor(rows / 2)));
        const selection = this.makeChoices(Math.max(1, count - 1));
        if (!this.isMeasuring) this.choices = selection;
        const choices = selection.render(w).slice(0, count);
        out.push(...choices);
        out.push(...this.viewport(this.sections([{ label: "Selected option", body: draft.answer ?? "" }], w), Math.max(0, rows - choices.length)));
      } else {
        const sections = draft ? [{
          label: draft.status === "pending" ? "Reopen this decision?" : "Dismiss this decision?",
          body: `${d.question}\n\nThis changes its status; it does not answer the question.`,
        }] : this.detailSections(d);
        out.push(...this.viewport(this.sections(sections, w), rows));
      }
    }
    return { header: out.slice(0, 1).map(fit), body: out.slice(1, height - bottom.length).map(fit), footer: bottom.map(fit) };
  }
}

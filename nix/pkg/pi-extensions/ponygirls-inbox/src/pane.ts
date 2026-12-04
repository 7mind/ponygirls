/** Keyboard-only inbox pane. Persistence/CAS belongs to the injected store callbacks. */
import type { Theme } from "@earendil-works/pi-coding-agent";
import {
  CURSOR_MARKER, Editor, Key, Markdown, isKeyRelease, isKeyRepeat, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi,
  type Component, type DefaultTextStyle, type Focusable, type MarkdownTheme, type TUI,
} from "@earendil-works/pi-tui";
import { HINT, KEY, MARKER_WIDTH, PanelLayout, type PanelParts, ctrlKey, fit as fitCell, frameRule, frameTitle, keyHints, listRow, type KeyHint, type UiFg } from "@ponygirls/pi-ui";
import type { InboxItem, ItemStatus, Resolution } from "./store.ts";
import { relativeTime } from "./time.ts";

/** What the user means to do with an item. */
type Intent = "answer" | "done" | "dismiss" | "reopen";
/**
 * Text typed and left unsaved, kept across closing the pane: one draft per item and outcome (see `draftKey`),
 * valid for the revision it was written at.
 */
export type RetainedDrafts = Map<string, { revision: number; text: string }>;
/** The outcomes that take text. */
const TEXT_INTENTS: readonly Intent[] = ["answer", "done", "dismiss"];
const draftKey = (id: string, intent: Intent): string => `${id} ${intent}`;
/** The ages of these instants as a frame at `now` writes them: it differs exactly when one of them reads differently. */
const ageTexts = (instants: readonly string[], now: number): string => instants.map((instant) => relativeTime(instant, now)).join("\n");

export interface InboxPaneCallbacks {
  tui: TUI;
  retainedDrafts: RetainedDrafts;
  /**
   * All items in inbox order, including resolved ones. Called on every frame and key press: return the same
   * array while nothing changed, and the pane does no work for the rows it does not show.
   */
  load(): readonly InboxItem[];
  /** Must throw on a stale revision or failed save; the pane retains the draft. */
  resolve(item: InboxItem, resolution: Resolution): void;
  close(): void;
  requestRender(): void;
}

/**
 * A staged change. `choice` stages one of a question's options where it stands; `editor` takes free text (an
 * answer, or the optional note of an operator action); `confirm` is a change of status without text.
 */
type Draft = {
  base: InboxItem;
  intent: Intent;
  mode: "editor" | "choice" | "confirm";
  /** The options a choice moves over: those of the question as it was when the choice began. */
  options: readonly string[];
  choice: number;
  text: string | null;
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
const titleOf = (item: InboxItem) => (item.kind === "question" ? item.question : item.request);

const PENDING_GLYPH: Readonly<Record<InboxItem["kind"], string>> = { question: "?", action: "!" };
const STATUS_STYLE: Readonly<Record<Exclude<ItemStatus, "pending">, { glyph: string; color: UiFg }>> = {
  answered: { glyph: "✓", color: "success" },
  done: { glyph: "✓", color: "success" },
  dismissed: { glyph: "–", color: "muted" },
};
const statusLabel = (item: InboxItem) => `${item.status === "pending" ? PENDING_GLYPH[item.kind] : STATUS_STYLE[item.status].glyph} ${item.status}`;
const statusColor = (item: InboxItem): UiFg => (item.status === "pending" ? "warning" : STATUS_STYLE[item.status].color);
/** Widest status cell: "– dismissed". */
const STATUS_WIDTH = 11;
const COLUMN_GAP = "   ";
const SECTION_INDENT = "  ";
/** Columns before an option's number: a star for a recommended option. */
const RECOMMENDED_MARK = "★";
const OPTION_GUTTER = 2;
const MAX_LIST_ROWS = 8;
/** Lines of the pane's height that every listed row is given; taller rows reduce the number of rows shown. */
const MIN_ROW_BUDGET = 3;
/** The editor's share of the rows below the header; the item it is written for keeps the rest. */
const MIN_EDITOR_ROWS = 3;
const MAX_WARNING_LINES = 2;
const MAX_HINT_LINES = 4;

const SAVE_KEY = ctrlKey("s");
const REBASE_KEY = ctrlKey("r");
const LIST_HINTS: readonly KeyHint[] = [
  HINT.select, { key: KEY.enter, action: "detail" }, { key: KEY.tab, action: "pending/all" },
  { key: KEY.page, action: "scroll detail" }, HINT.close,
];
const DETAIL_HINTS: readonly KeyHint[] = [HINT.scroll, HINT.page, HINT.back, { key: KEY.tab, action: "pending/all" }];
const editorHints = (item: InboxItem): KeyHint[] => [
  { key: KEY.enter, action: "newline" }, { key: SAVE_KEY, action: "save" },
  { key: KEY.page, action: item.kind === "question" ? "scroll question" : "scroll action" }, { key: KEY.esc, action: "back" },
];
const REBASE_HINTS: readonly KeyHint[] = [{ key: REBASE_KEY, action: "reload latest revision, keeping draft" }];
const CHOICE_HINTS: readonly KeyHint[] = [
  { key: "↑↓/1–9", action: "choose" }, { key: SAVE_KEY, action: "save" }, { key: "e", action: "edit" }, { key: KEY.esc, action: "discard" },
];

const QUESTION_HINTS: readonly KeyHint[] = [
  { key: "1–9", action: "choose an option" }, { key: "a/e", action: "write an answer" }, { key: "d", action: "dismiss" }, { key: "u", action: "reopen" },
];
const ACTION_HINTS: readonly KeyHint[] = [{ key: "x", action: "done" }, { key: "d", action: "dismiss" }, { key: "u", action: "reopen" }];

const EDITOR_PROMPT: Readonly<Record<Exclude<Intent, "reopen">, string>> = {
  answer: "Answer",
  done: "Mark done: note for the requesting session (optional)",
  dismiss: "Dismiss as not done: reason for the requesting session (optional)",
};

/** A part of an item's detail: a label over a Markdown body, or a question's options with their marks. */
type Block =
  | { label: string; body: string }
  | { label: string; options: readonly string[]; recommended: readonly number[]; chosen: number | null };

interface Rendered {
  lines: string[];
  /** Line range of the chosen option, when one is chosen. */
  chosen: { from: number; to: number } | null;
}

/**
 * Tab toggles pending/all. Arrows select; Enter expands detail; PgUp/PgDn scroll detail.
 * A question: a/e writes an answer, 1–9 or o choose an option where it stands, d dismisses, u reopens.
 * An operator action: x marks it done, d dismisses it, each with an optional note; u reopens.
 * Only Ctrl+S writes. Enter in the editor inserts a newline.
 * Render reloads current records; a draft retains its original CAS revision.
 * Ctrl+R explicitly adopts the latest revision without dropping draft text.
 */
export class InboxPane extends PanelLayout implements Component, Focusable {
  get capturesViewportInput(): boolean { return this.draft?.mode !== "confirm"; }

  private items: readonly InboxItem[] = [];
  /** What the tab lists, derived once per loaded array and tab; frames only read it. */
  private listing: { items: readonly InboxItem[]; all: boolean; list: readonly InboxItem[]; pending: number; idWidth: number } | null = null;
  private selectedId: string | null;
  private all = false;
  private detail = false;
  private scroll = 0;
  private detailRows = 1;
  private detailLength = 0;
  private draft: Draft | null = null;
  private editor: Editor | null = null;
  private pasteBuffer: string | null = null;
  private exitArmed = false;
  /** Set when the chosen option moved: the next frame scrolls it into view. */
  private revealChoice = false;
  private notice = "";
  private loadError = "";
  private hasFocus = false;
  private markdownTheme: MarkdownTheme;
  private recommendedStyle: DefaultTextStyle;
  private blockCache: { key: string; rendered: Rendered } | null = null;
  /** The instants whose ages the last frame wrote (listed rows, the item shown), and what it wrote for them. */
  private shownAges: { instants: readonly string[]; texts: string } = { instants: [], texts: "" };
  /** The size of the detail's window in which the chosen option was last brought into view. */
  private choiceView: string | null = null;
  /** True while a save is with the owner's store. */
  private saving = false;
  private theme: Theme;
  private callbacks: InboxPaneCallbacks;
  private projectName: string;
  private getHeight: () => number;
  private sessionId: string;

  constructor(theme: Theme, callbacks: InboxPaneCallbacks, projectName: string, initialId: string | null, getHeight: () => number, sessionId: string) {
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
    this.recommendedStyle = { color: (s) => theme.fg("accent", s), bold: true };
    this.refresh();
    const initial = this.items.find((d) => d.id === initialId);
    if (initial) {
      this.all = initial.status !== "pending";
      this.selectedId = initial.id;
      this.detail = true;
    } else if (initialId) this.notice = "The requested item was not found.";
  }

  get focused(): boolean { return this.hasFocus; }
  set focused(value: boolean) {
    this.hasFocus = value;
    if (this.editor) this.editor.focused = value && this.draft?.mode === "editor";
  }

  invalidate(): void { super.invalidate(); this.blockCache = null; this.editor?.invalidate(); }

  /** The list, the detail's window and a chosen option's place depend on the height: draw them for the new one. */
  protected override viewportChanged(): void { this.redraw(); }

  /** Also called on every render and key event; does not replace an active draft. */
  refresh(): void {
    try {
      const items = this.callbacks.load();
      this.loadError = "";
      // The same array means that nothing changed: no row is looked at again.
      if (items === this.items) return;
      const index = Math.max(0, this.visible().findIndex((d) => d.id === this.selectedId));
      this.items = items;
      if (this.draft?.mode === "choice" && this.changed()) {
        // The list is on the screen with the choice, and it follows the stored items: a choice made on what the
        // question was is not carried to another row. Nothing was typed, so nothing is lost with it.
        const id = oneLine(this.draft.base.id);
        this.resetDraft();
        this.notice = `${id} changed elsewhere; the choice was dropped.`;
      }
      this.keepSelection(index);
    } catch (error) { this.loadError = `Cannot load the inbox: ${String(error)}`; }
  }

  /**
   * The owner's poll. Asks for a frame only when what is on the screen can have changed: the stored items, a
   * failure to load them, or the text of an age that the last frame wrote.
   */
  tick(): void {
    if (this.saving) return;
    const items = this.items, loadError = this.loadError;
    this.refresh();
    if (this.items !== items || this.loadError !== loadError || ageTexts(this.shownAges.instants, Date.now()) !== this.shownAges.texts) this.redraw();
  }

  /** Selects the row at `index` when the selected item is no longer listed. */
  private keepSelection(index: number): void {
    const list = this.visible();
    if (list.some((d) => d.id === this.selectedId)) return;
    this.selectedId = list[Math.min(index, list.length - 1)]?.id ?? null;
    if (!this.draft) this.scroll = 0;
  }

  private listed(): { list: readonly InboxItem[]; pending: number; idWidth: number } {
    if (this.listing === null || this.listing.items !== this.items || this.listing.all !== this.all) {
      const pending = this.items.filter((d) => d.status === "pending");
      const list = this.all ? this.items : pending;
      let idWidth = 0;
      for (const item of list) idWidth = Math.max(idWidth, visibleWidth(oneLine(item.id)));
      this.listing = { items: this.items, all: this.all, list, pending: pending.length, idWidth };
    }
    return this.listing;
  }

  private visible(): readonly InboxItem[] { return this.listed().list; }
  private current(): InboxItem | undefined { return this.items.find((d) => d.id === this.selectedId); }
  private latest(): InboxItem | undefined { return this.items.find((d) => d.id === this.draft?.base.id); }
  private changed(): boolean { return !!this.draft && this.latest()?.revision !== this.draft.base.revision; }
  private redraw(): void { this.callbacks.requestRender(); }

  /** The text an editor for this intent starts from: what is stored for the state the intent leads to. */
  private stored(item: InboxItem, intent: Intent): string {
    if (item.kind === "question") return intent === "answer" ? item.answer ?? "" : "";
    return (intent === "done" && item.status === "done") || (intent === "dismiss" && item.status === "dismissed") ? item.note ?? "" : "";
  }

  private start(mode: Draft["mode"], intent: Intent, choice: number): void {
    const item = this.current();
    if (!item) return;
    this.notice = "";
    if (mode !== "choice") this.scroll = 0;
    const options = item.kind === "question" ? [...item.options] : [];
    this.draft = { base: structuredClone(item), mode, intent, options, choice, text: null };
    if (mode === "choice") {
      if (options.length === 0) { this.draft = null; this.notice = "No options; press a to write an answer."; return; }
      this.draft.text = options[choice]!;
      this.revealChoice = true;
    } else if (mode === "editor") {
      this.draft.text = this.stored(item, intent);
      // A draft for another outcome of the same item is kept beside this one, not used here.
      const key = draftKey(item.id, intent), retained = this.callbacks.retainedDrafts.get(key);
      if (retained !== undefined && retained.revision !== item.revision) this.callbacks.retainedDrafts.delete(key);
      else if (retained !== undefined) this.draft.text = retained.text;
      this.edit();
    }
  }

  /** Moves the choice to another option of the question being answered. */
  private choose(index: number): void {
    const draft = this.draft!;
    draft.choice = Math.max(0, Math.min(draft.options.length - 1, index));
    draft.text = draft.options[draft.choice]!;
    this.revealChoice = true;
  }

  private edit(): void {
    if (!this.draft) return;
    const text = sanitize(this.draft.text ?? "");
    if (this.draft.mode === "choice") this.draft.optionSeed = text;
    this.draft.mode = "editor";
    this.scroll = 0;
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

  private dirtyText(): string | undefined {
    if (this.draft?.mode !== "editor") return undefined;
    const text = this.editorText();
    const baseline = this.draft.optionSeed ?? sanitize(this.stored(this.draft.base, this.draft.intent));
    return text !== baseline ? text : undefined;
  }

  retainDraft(): boolean {
    if (this.draft?.mode !== "editor") return false;
    const { id, revision } = this.draft.base;
    const key = draftKey(id, this.draft.intent);
    const text = this.dirtyText();
    if (text !== undefined) this.callbacks.retainedDrafts.set(key, { revision, text });
    // An editor opened on an option and left as it was says nothing about the free text kept before it.
    else if (this.draft.optionSeed === undefined) this.callbacks.retainedDrafts.delete(key);
    return text !== undefined;
  }

  private resetDraft(): void {
    this.draft = null;
    this.editor = null;
    this.pasteBuffer = null;
    this.exitArmed = false;
    this.revealChoice = false;
    this.choiceView = null;
    this.scroll = 0;
  }

  private resolution(draft: Draft): Resolution {
    const note = draft.text === null || draft.text.trim() === "" ? null : draft.text.trim();
    if (draft.intent === "answer") return { status: "answered", answer: draft.text ?? "" };
    if (draft.intent === "done") return { status: "done", note };
    if (draft.intent === "dismiss") return { status: "dismissed", note: draft.base.kind === "action" ? note : null };
    return { status: "pending" };
  }

  private save(): void {
    const draft = this.draft;
    if (!draft) return;
    if (draft.mode === "editor") draft.text = this.editorText();
    if (draft.intent === "answer" && !draft.text?.trim()) { this.notice = "An answer cannot be empty."; return; }
    if (this.loadError) { this.notice = "Cannot save while loading the inbox fails; your draft is retained."; return; }
    try {
      // The owner's poll may run inside the save; the pane settles its own state below.
      this.saving = true;
      try { this.callbacks.resolve(draft.base, this.resolution(draft)); } finally { this.saving = false; }
      for (const intent of TEXT_INTENTS) this.callbacks.retainedDrafts.delete(draftKey(draft.base.id, intent));
      this.detail = false;
      this.resetDraft();
      this.notice = draft.intent === "reopen" ? "Reopened." : draft.intent === "dismiss" ? "Dismissed." : draft.intent === "done" ? "Marked done." : "Answer saved.";
      this.refresh();
      const settled = draft.intent === "answer" || draft.intent === "done";
      if (draft.base.status === "pending" && settled && !this.loadError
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

  /** Moves the detail by lines or by pages, within its length. */
  private scrollBy(lines: number): void {
    this.scroll = Math.max(0, Math.min(Math.max(0, this.detailLength - this.detailRows), this.scroll + lines));
  }

  handleInput(data: string): void {
    const items = this.items, loadError = this.loadError, choosing = this.draft?.mode === "choice";
    this.refresh();
    // A key bound to nothing where the pane stands leaves the frame as it is, unless this refresh found a change.
    const unbound = (): void => { if (this.items !== items || this.loadError !== loadError) this.redraw(); };
    // The key was pressed for a choice that this refresh dropped: it is not given to whatever is selected now.
    if (choosing && this.draft === null) { this.redraw(); return; }
    // Paste bytes are text, not pane shortcuts, even across input packets.
    if (this.draft?.mode === "editor" && (this.pasteBuffer !== null || data.includes("\x1b[200~"))) {
      this.exitArmed = false;
      this.editorInput(data); this.redraw(); return;
    }
    const escape = matchesKey(data, Key.escape);
    if (escape && (isKeyRepeat(data) || isKeyRelease(data))) return;
    const cancel = escape || matchesKey(data, "ctrl+c");
    const up = matchesKey(data, Key.up), down = matchesKey(data, Key.down);
    const pgUp = matchesKey(data, Key.pageUp), pgDown = matchesKey(data, Key.pageDown);
    if (this.draft) {
      if (escape && !this.exitArmed && this.dirtyText() !== undefined) {
        this.exitArmed = true;
        this.redraw();
        return;
      }
      this.exitArmed = false;
      if (cancel) {
        const key = this.draft.intent === "answer" ? "a/e" : this.draft.intent === "done" ? "x" : "d";
        this.notice = this.draft.mode !== "editor" ? "Draft discarded." : this.retainDraft() ? `Draft kept. Press ${key} to resume.` : "";
        // A choice was made where the options stand: discarding it leaves the view where it is.
        const scroll = this.draft.mode === "choice" ? this.scroll : 0;
        this.resetDraft();
        this.scroll = scroll;
      } else if (matchesKey(data, "ctrl+s")) this.save();
      else if (matchesKey(data, "ctrl+r")) {
        const latest = this.latest();
        if (latest) {
          // Keep the exact staged text, even if the options changed externally.
          if (this.draft.mode === "choice") this.edit();
          this.draft.base = structuredClone(latest);
          this.notice = `Latest revision loaded; draft kept. Review before ${SAVE_KEY}.`;
        } else this.notice = "The item no longer exists; draft kept.";
      } else if (this.draft.mode === "editor") {
        // The item the text is written for stays above the editor; the page keys move it.
        if (pgUp || pgDown) this.scrollBy((pgUp ? -1 : 1) * this.detailRows);
        else this.editorInput(data);
      } else if (this.draft.mode === "choice") {
        if (data === "e" || data === "a") this.edit();
        else if (/^[1-9]$/.test(data)) { if (Number(data) <= this.draft.options.length) this.choose(Number(data) - 1); }
        else if (up || down || data === "k" || data === "j") this.choose(this.draft.choice + (up || data === "k" ? -1 : 1));
        else if (pgUp || pgDown) this.scrollBy((pgUp ? -1 : 1) * this.detailRows);
        else { unbound(); return; }
      } else { unbound(); return; }
      this.redraw();
      return;
    }
    const item = this.current();
    const question = item?.kind === "question" ? item : undefined;
    if (cancel || data === "q") {
      if (this.detail) { this.detail = false; this.scroll = 0; }
      else { this.callbacks.close(); return; }
    } else if (matchesKey(data, Key.tab)) {
      this.all = !this.all; this.refresh(); this.keepSelection(0); this.scroll = 0;
    } else if (data === "r") this.notice = "Refreshed.";
    else if (matchesKey(data, Key.enter)) { this.detail = true; this.scroll = 0; }
    else if (question && (data === "a" || data === "e")) this.start("editor", "answer", 0);
    else if (question && data === "o") this.start("choice", "answer", 0);
    else if (question && /^[1-9]$/.test(data)) { if (Number(data) <= question.options.length) this.start("choice", "answer", Number(data) - 1); }
    else if (item?.kind === "action" && data === "x") this.start("editor", "done", 0);
    // A question is dismissed once; an action's note can be written again, as an answer can be edited.
    else if (item?.kind === "action" && data === "d") this.start("editor", "dismiss", 0);
    else if (item && data === "d" && item.status !== "dismissed") this.start("confirm", "dismiss", 0);
    else if (item && data === "u" && item.status !== "pending") this.start("confirm", "reopen", 0);
    else {
      const previous = up || data === "k", next = down || data === "j";
      if (pgUp || pgDown) this.scrollBy((pgUp ? -1 : 1) * this.detailRows);
      else if (this.detail && (previous || next)) this.scrollBy(previous ? -1 : 1);
      else if (previous || next) {
        const items = this.visible();
        const index = items.findIndex((d) => d.id === this.selectedId);
        this.selectedId = items[Math.max(0, Math.min(items.length - 1, index + (previous ? -1 : 1)))]?.id ?? null;
        this.scroll = 0;
      } else if (matchesKey(data, Key.home)) this.scroll = 0;
      else if (matchesKey(data, Key.end)) this.scroll = Math.max(0, this.detailLength - this.detailRows);
      else { unbound(); return; }
    }
    this.redraw();
  }

  /** Markdown may generate hyperlinks or decode entities: only generated SGR styling is allowed through; never OSC, DCS, or cursor commands. */
  private markdown(body: string, width: number, style?: DefaultTextStyle): string[] {
    return new Markdown(sanitize(body), 0, 0, this.markdownTheme, style).render(Math.max(1, width)).map((line) => clean(line, true));
  }

  /** Labels are styled here; only bodies go through Markdown, so no literal headings. */
  private blocks(blocks: readonly Block[], width: number): Rendered {
    const key = JSON.stringify([width, blocks]);
    if (this.blockCache?.key === key) return this.blockCache.rendered;
    const lines: string[] = [];
    let chosen: Rendered["chosen"] = null;
    for (const block of blocks) {
      lines.push(this.theme.bold(this.theme.fg("accent", oneLine(block.label))));
      if ("body" in block) {
        lines.push(...this.markdown(block.body, width - SECTION_INDENT.length).map((line) => SECTION_INDENT + line));
        continue;
      }
      // An option keeps its place and its number; a star marks a recommended one, the selection band the chosen one.
      block.options.forEach((option, index) => {
        const recommended = block.recommended.includes(index + 1);
        const mark = recommended ? `${this.theme.fg("accent", RECOMMENDED_MARK)} ` : " ".repeat(OPTION_GUTTER);
        const text = this.markdown(`${index + 1}. ${option}`, width - SECTION_INDENT.length - OPTION_GUTTER, recommended ? this.recommendedStyle : undefined);
        const from = lines.length;
        for (const [row, line] of text.entries()) {
          const content = (row === 0 ? mark : " ".repeat(OPTION_GUTTER)) + line;
          lines.push(block.chosen === index ? listRow(this.theme, width, content, true) : SECTION_INDENT + content);
        }
        if (block.chosen === index) chosen = { from, to: lines.length };
      });
    }
    const rendered = { lines, chosen };
    this.blockCache = { key, rendered };
    return rendered;
  }

  private times(item: InboxItem, now: number): Block[] {
    const stamp = (instant: string) => `${relativeTime(instant, now)} (${new Date(instant).toISOString().slice(0, 16).replace("T", " ")} UTC)`;
    return [{ label: "Created", body: stamp(item.createdAt) }, { label: "Modified", body: stamp(item.updatedAt) }];
  }

  /** What the item says, then when it was created and changed, then what the user said to it, then where it came from. */
  private detailBlocks(item: InboxItem, chosen: number | null, now: number): Block[] {
    const origin: Block = { label: "Originating session", body: item.sessionId };
    if (item.kind === "action") {
      return [
        { label: "Action", body: item.request },
        ...(item.instructions ? [{ label: "Instructions", body: item.instructions }] : []),
        ...(item.context ? [{ label: "Context", body: item.context }] : []),
        ...this.times(item, now),
        ...(item.note !== null ? [{ label: "User's note", body: item.note }] : []),
        origin,
      ];
    }
    return [
      { label: "Question", body: item.question },
      ...(item.context ? [{ label: "Context", body: item.context }] : []),
      ...(item.options.length ? [{ label: "Options", options: item.options, recommended: item.recommended, chosen }] : []),
      ...(item.recommendation ? [{ label: "Recommendation", body: item.recommendation }] : []),
      ...this.times(item, now),
      ...(item.answer !== null ? [{ label: "Saved answer", body: item.answer }] : []),
      origin,
    ];
  }

  /** Glyph and status word in the status colour, padded to `width` columns. */
  private statusCell(item: InboxItem, width: number): string {
    return this.theme.fg(statusColor(item), fitCell(statusLabel(item), width));
  }

  private sessionLabel(item: InboxItem): string {
    return item.sessionId === this.sessionId ? this.theme.fg("accent", "[this session]") : "";
  }

  /** Short dim id, glyph+colour status, title; secondary text is muted inside the selection band. */
  private row(item: InboxItem, selected: boolean, idWidth: number, width: number, now: number): string[] {
    const id = this.theme.fg(selected ? "muted" : "dim", fitCell(oneLine(item.id), idWidth));
    const prefix = [id, this.statusCell(item, STATUS_WIDTH), this.sessionLabel(item)].filter(Boolean).join(COLUMN_GAP);
    const ages = this.theme.fg("muted", `created ${relativeTime(item.createdAt, now)} · modified ${relativeTime(item.updatedAt, now)}`);
    const titleWidth = width - visibleWidth(prefix) - visibleWidth(ages) - 2 * COLUMN_GAP.length;
    if (titleWidth > 0) {
      return [`${prefix}${COLUMN_GAP}${this.theme.fg("text", fitCell(oneLine(titleOf(item)), titleWidth))}${COLUMN_GAP}${ages}`];
    }
    return [truncateToWidth(`${prefix}${COLUMN_GAP}${this.theme.fg("text", oneLine(titleOf(item)))}`, width, "…"),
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

  /**
   * The detail of an item in `rows` lines. The chosen option is brought into view after it moved and after the
   * window changed its size (a resize, a footer of another height); between the two the page keys scroll freely.
   */
  private detailLines(item: InboxItem, chosen: number | null, width: number, rows: number, now: number): string[] {
    const rendered = this.blocks(this.detailBlocks(item, chosen, now), width);
    const view = `${width}x${rows}`;
    if (rendered.chosen !== null && !this.isMeasuring && rows > 0 && (this.revealChoice || this.choiceView !== view)) {
      // An option taller than the room it has is shown from where it starts.
      if (rendered.chosen.from < this.scroll) this.scroll = rendered.chosen.from;
      else if (rendered.chosen.to > this.scroll + rows) this.scroll = Math.max(0, Math.min(rendered.chosen.from, rendered.chosen.to - rows));
      this.revealChoice = false;
      this.choiceView = view;
    }
    return this.viewport(rendered.lines, rows);
  }

  private renderParts(width: number): PanelParts {
    if (!this.isMeasuring) this.refresh();
    const w = Math.max(0, Math.floor(width)), height = Math.max(0, Math.floor(this.height(this.getHeight())));
    if (!w || !height) return { header: [], body: [], footer: [] };
    // One look at the clock per frame: every age is written for this instant, and so is the frame's record of them.
    const now = Date.now();
    const fit = (s: string) => truncateToWidth(s, w, "…");
    const dim = (s: string) => this.theme.fg("dim", s);
    const draft = this.draft, d = draft?.base ?? this.current();
    const choice = draft?.mode === "choice" ? draft.choice : null;
    const warning = [this.exitArmed ? `Press ${KEY.esc} again to leave. Draft will be kept.` : "", this.loadError, this.notice,
      choice !== null ? `Option ${choice + 1} chosen. ${SAVE_KEY} saves it as the answer; e edits it first.` : "",
      this.changed() ? `Changed elsewhere; draft kept. ${REBASE_KEY} adopts latest revision.` : ""].filter(Boolean).join(" ");
    const hints: (readonly KeyHint[])[] = draft?.mode === "editor" ? [editorHints(draft.base), REBASE_HINTS]
      : draft?.mode === "choice" ? [CHOICE_HINTS]
      : draft ? [[{ key: SAVE_KEY, action: `confirm ${draft.intent}` }, { key: KEY.esc, action: "cancel" }]]
      : [this.detail ? DETAIL_HINTS : LIST_HINTS, d === undefined ? [] : d.kind === "question" ? QUESTION_HINTS : ACTION_HINTS];
    const foot = [
      ...warning ? wrapTextWithAnsi(this.theme.fg("warning", oneLine(warning)), w).slice(0, MAX_WARNING_LINES) : [],
      ...hints.flatMap((group) => (group.length > 0 ? keyHints(this.theme, w, group).lines : [])).slice(0, MAX_HINT_LINES),
    ].slice(0, Math.max(0, height - (draft?.mode === "editor" ? MIN_EDITOR_ROWS : 1) - 1));
    const bottom = foot.length ? [frameRule(this.theme, w), ...foot] : [];
    const { pending } = this.listed();
    const out = [frameTitle(this.theme, w, {
      title: "Inbox",
      tabs: { labels: [`pending ${pending}`, "all"], active: this.all ? 1 : 0 },
      right: dim(oneLine(this.projectName)),
    }, "none").line];
    let rows = Math.max(0, height - bottom.length - 1);
    /** The instants whose ages this frame writes. */
    const instants: string[] = [];
    // Choosing an option changes nothing around it: the list stays when the choice started there.
    const listed = !this.detail && (!draft || draft.mode === "choice");
    if (rows && listed) {
      const { list, idWidth } = this.listed();
      const rowWidth = Math.max(0, w - MARKER_WIDTH);
      const index = Math.max(0, list.findIndex((item) => item.id === this.selectedId));
      const around = (count: number): readonly InboxItem[] => {
        const from = Math.max(0, Math.min(index - Math.floor(count / 2), list.length - count));
        return list.slice(from, from + count);
      };
      const fitting = (available: number, rowHeight: number): number =>
        Math.min(Math.max(1, Math.floor(available / Math.max(MIN_ROW_BUDGET, rowHeight))), MAX_LIST_ROWS, Math.max(1, list.length));
      // At most the rows a list can show are drawn, however many the tab holds. Rows of up to MIN_ROW_BUDGET
      // lines do not reduce the count, so the widest window is drawn and narrowed if one of its rows is taller.
      const drawn = around(fitting(rows, 1)).map((item) => ({ item, lines: this.row(item, item.id === this.selectedId, idWidth, rowWidth, now) }));
      const rowHeight = Math.max(1, ...drawn.map((row) => row.lines.length));
      // A narrower window lies inside the drawn one, so no row is drawn for it.
      const within = (available: number): { items: readonly InboxItem[]; lines: string[] } => {
        const shown = new Set(around(fitting(available, rowHeight)));
        const rowsShown = drawn.filter((row) => shown.has(row.item));
        return { items: rowsShown.map((row) => row.item), lines: rowsShown.flatMap((row) =>
          row.lines.map((line) => listRow(this.theme, w, line, row.item.id === this.selectedId))).slice(0, available) };
      };
      let listing = within(rows);
      // While an option is chosen the preview has to show it: where the list leaves too few lines for it and
      // the rule above it, the list yields them, down to the first line of the selected row.
      const chosen = choice === null || !d ? null : this.blocks(this.detailBlocks(d, choice, now), w).chosen;
      const needed = chosen === null ? 0 : chosen.to - chosen.from + 1;
      if (rows - listing.lines.length < needed) listing = within(Math.max(1, rows - needed));
      const listLines = listing.lines;
      for (const item of listing.items) instants.push(item.createdAt, item.updatedAt);
      out.push(...(listLines.length ? listLines : [dim(`Nothing pending. ${KEY.tab} shows history.`)]));
      rows -= listLines.length || 1;
      if (d && rows > 1) { out.push(frameRule(this.theme, w)); rows--; }
    }
    if (!d && rows > 0 && this.detail) out.push(dim(`Nothing pending. ${KEY.tab} shows history.`));
    if (d && rows > 0) {
      if (!listed) {
        out.push([dim(oneLine(d.id)), this.statusCell(d, visibleWidth(statusLabel(d))), this.sessionLabel(d)].filter(Boolean).join(COLUMN_GAP));
        rows--;
      }
      if (draft?.mode === "editor" && draft.intent !== "reopen") {
        const lines = this.editor!.render(w);
        // The item the text is written for stays above the editor and scrolls there; the editor has up to half
        // the rows, and all of them when none is left for the item. The builtin editor has a five-line minimum:
        // crop around its cursor at short heights, retaining the IME marker.
        const half = Math.min(lines.length, rows, Math.max(MIN_EDITOR_ROWS, Math.floor(rows / 2)));
        const above = rows - half - 1;
        const editorRows = above > 0 ? half : Math.min(lines.length, rows);
        if (above > 0) {
          out.push(...this.detailLines(d, null, w, above, now), this.theme.bold(this.theme.fg("accent", EDITOR_PROMPT[draft.intent])));
          instants.push(d.createdAt, d.updatedAt);
        }
        const cursor = lines.findIndex((s) => s.includes(CURSOR_MARKER));
        const start = Math.max(0, Math.min(Math.max(0, cursor - Math.floor(editorRows / 2)), lines.length - editorRows));
        out.push(...lines.slice(start, start + editorRows));
      } else if (draft?.mode === "confirm") {
        const subject = d.kind === "question" ? "question" : "operator action";
        const consequence = draft.intent === "reopen"
          ? (d.kind === "question" ? "It becomes pending again and its answer is withdrawn." : "It becomes pending again and its note is withdrawn.")
          : "This changes its status; it does not answer the question.";
        out.push(...this.viewport(this.blocks([{
          label: `${draft.intent === "reopen" ? "Reopen" : "Dismiss"} this ${subject}?`,
          body: `${titleOf(d)}\n\n${consequence}`,
        }], w).lines, rows));
      } else {
        out.push(...this.detailLines(d, choice, w, rows, now));
        instants.push(d.createdAt, d.updatedAt);
      }
    }
    if (!this.isMeasuring) this.shownAges = { instants, texts: ageTexts(instants, now) };
    return { header: out.slice(0, 1).map(fit), body: out.slice(1, height - bottom.length).map(fit), footer: bottom.map(fit) };
  }
}

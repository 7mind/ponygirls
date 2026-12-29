/** Keyboard-only inbox pane. Persistence/CAS belongs to the injected store callbacks. */
import type { Theme } from "@earendil-works/pi-coding-agent";
import {
  CURSOR_MARKER, Editor, Key, Markdown, isKeyRelease, isKeyRepeat, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi,
  type Component, type DefaultTextStyle, type Focusable, type MarkdownTheme, type TUI,
} from "@earendil-works/pi-tui";
import { HINT, KEY, MARKER_WIDTH, PanelLayout, type PanelParts, ctrlKey, fit as fitCell, frameRule, frameTitle, keyHints, listRow, type KeyHint, type UiFg } from "@ponygirls/pi-ui";
import { InboxStoreError, blockerOf, isOpen, isWaiting, type Answer, type DiscussionUpdate, type InboxItem, type ItemStatus, type Resolution } from "./store.ts";
import { relativeTime } from "./time.ts";

/** What the user means to do with an item. */
type Intent = "answer" | "done" | "dismiss" | "reopen" | DiscussionUpdate["kind"];
type EditorIntent = Exclude<Intent, "unblock" | "reopen">;
/**
 * Text typed and left unsaved, with its original CAS base even when the item changes while the editor is closed.
 */
export type RetainedDrafts = Map<string, { base: InboxItem; text: string }>;
const DRAFT_KEYS: Readonly<Record<EditorIntent, string>> = { answer: "a/e", done: "x", dismiss: "d", comment: "c", block: "b" };
const SAVE_MESSAGE: Readonly<Record<Intent, string>> = {
  answer: "Answer saved.", done: "Marked done.", dismiss: "Dismissed.", reopen: "Reopened.",
  comment: "Follow-up saved.", block: "Marked blocked.", unblock: "Unblocked.",
};
const draftKey = (id: string, intent: Intent): string => `${id} ${intent}`;
const isDiscussionEditor = (intent: Intent): boolean => intent === "comment" || intent === "block";
const canResume = (base: InboxItem, item: InboxItem, intent: Intent): boolean => base.revision === item.revision || isDiscussionEditor(intent);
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
  discuss(item: InboxItem, update: DiscussionUpdate): void;
  /**
   * Scrolls the chat to the message that asked an answer's question and returns null, the pane being closed;
   * or returns why it could not, for the pane to show.
   */
  reveal(item: Answer): string | null;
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
const titleOf = (item: InboxItem) => (item.kind === "action" ? item.request : item.question);

const STATUS_STYLE: Readonly<Record<Exclude<ItemStatus, "pending">, { glyph: string; color: UiFg }>> = {
  answered: { glyph: "✓", color: "success" },
  done: { glyph: "✓", color: "success" },
  dismissed: { glyph: "–", color: "muted" },
  blocked: { glyph: "⏸", color: "warning" },
  asked: { glyph: "◌", color: "muted" },
  unread: { glyph: "✉", color: "accent" },
  viewed: { glyph: "✓", color: "success" },
};
const statusLabel = (item: InboxItem) => `${item.status === "pending" ? (item.kind === "action" ? "!" : "?") : STATUS_STYLE[item.status].glyph} ${item.status}`;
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

/** Orders of the all tab, cycled by `s`; the first is the default. */
const SORTS: readonly { label: string; key: "createdAt" | "updatedAt"; direction: 1 | -1 }[] = [
  { label: "created ↓", key: "createdAt", direction: -1 },
  { label: "modified ↓", key: "updatedAt", direction: -1 },
  { label: "created ↑", key: "createdAt", direction: 1 },
  { label: "modified ↑", key: "updatedAt", direction: 1 },
];

/** Everything an item says, lower-cased, for the all tab's search. */
function searchText(item: InboxItem): string {
  const own = item.kind === "question" ? [item.question, ...item.options, item.recommendation, item.answer ?? ""]
    : item.kind === "action" ? [item.request, item.instructions, item.note ?? ""]
    : [item.question, item.answer ?? ""];
  const comments = item.activity.flatMap((entry) => entry.kind === "unblock" ? [] : [entry.comment]);
  return [item.id, item.context, ...own, ...comments].join("\n").toLowerCase();
}

/** Whether every word of the query is in the item's text. */
const matches = (text: string, words: readonly string[]): boolean => words.every((word) => text.includes(word));

const SAVE_KEY = ctrlKey("s");
const REBASE_KEY = ctrlKey("r");
const LIST_HINTS: readonly KeyHint[] = [
  HINT.select, { key: KEY.enter, action: "detail" }, { key: KEY.tab, action: "pending/all" },
  { key: KEY.page, action: "scroll detail" }, HINT.close,
];
const DETAIL_HINTS: readonly KeyHint[] = [HINT.scroll, HINT.page, HINT.back, { key: KEY.tab, action: "pending/all" }];
const ALL_HINTS: readonly KeyHint[] = [{ key: "/", action: "search" }, { key: "s", action: "sort" }];
const SEARCH_HINTS: readonly KeyHint[] = [{ key: "type", action: "filter" }, { key: `${KEY.enter}/↓`, action: "done typing" }, { key: KEY.esc, action: "clear search" }];
const editorHints = (item: InboxItem): KeyHint[] => [
  { key: KEY.enter, action: "newline" }, { key: SAVE_KEY, action: "save" },
  { key: KEY.page, action: item.kind === "question" ? "scroll question" : item.kind === "action" ? "scroll action" : "scroll item" }, { key: KEY.esc, action: "back" },
];
const REBASE_HINTS: readonly KeyHint[] = [{ key: REBASE_KEY, action: "reload latest revision, keeping draft" }];
const CHOICE_HINTS: readonly KeyHint[] = [
  { key: "↑↓/1–9", action: "choose" }, { key: SAVE_KEY, action: "save" }, { key: "e", action: "edit" }, { key: KEY.esc, action: "discard" },
];

function itemHints(item: InboxItem): KeyHint[] {
  const followUp = { key: DRAFT_KEYS.comment, action: "follow-up" };
  if (item.kind === "answer") {
    return [
      followUp,
      ...(item.status === "unread" ? [{ key: "v", action: "mark viewed" }] : item.status === "asked" ? [{ key: "v", action: "set aside unanswered" }]
        : item.answer !== null ? [{ key: "u", action: "mark unread" }] : []),
      ...(item.entryId !== null ? [{ key: "g", action: "go to question in chat" }] : []),
    ];
  }
  const hints = item.kind === "question"
    ? [{ key: "1–9", action: "choose an option" }, { key: "a/e", action: "answer" }]
    : [{ key: "x", action: "done" }];
  hints.push({ key: "d", action: "dismiss" }, followUp);
  if (!isOpen(item.status)) hints.push({ key: "u", action: "reopen" });
  else {
    hints.push({ key: "b", action: item.status === "blocked" ? "edit blocker" : "mark blocked" });
    if (item.status === "blocked") hints.push({ key: "u", action: "unblock" });
  }
  return hints;
}

const EDITOR_PROMPT: Readonly<Record<EditorIntent, string>> = {
  answer: "Answer",
  done: "Mark done: note for the requesting session (optional)",
  dismiss: "Dismiss as not done: reason for the requesting session (optional)",
  comment: "Add follow-up: keeps the current status",
  block: "Mark blocked: reason required",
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
  private listing: { items: readonly InboxItem[]; all: boolean; query: string; sort: number; list: readonly InboxItem[]; pending: number; idWidth: number } | null = null;
  /** The all tab's search: its text, and whether keys type into it. */
  private query = "";
  private searching = false;
  /** Index into SORTS of the all tab's order. */
  private sort = 0;
  /** Search texts by item, rebuilt when the items change. */
  private searchTexts = new WeakMap<InboxItem, string>();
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
  private notice: string | { kind: "conflict" } | { kind: "retained"; base: InboxItem; intent: EditorIntent } = "";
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
      this.all = !isWaiting(initial);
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

  /** Also called on every render and key event; keeps typed drafts but drops stale choices and confirmations. */
  refresh(): void {
    try {
      const items = this.callbacks.load();
      this.loadError = "";
      // The same array means that nothing changed: no row is looked at again.
      if (items === this.items) return;
      const index = Math.max(0, this.visible().findIndex((d) => d.id === this.selectedId));
      this.items = items;
      if (this.draft && this.draft.mode !== "editor" && this.changed()) {
        const id = oneLine(this.draft.base.id);
        const staged = this.draft.mode === "choice" ? "choice" : "confirmation";
        this.resetDraft();
        this.notice = `${id} changed elsewhere; the ${staged} was dropped.`;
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
    const next = list[Math.min(index, list.length - 1)]?.id ?? null;
    if (this.selectedId !== next) this.clearResume();
    this.selectedId = next;
    if (!this.draft) this.scroll = 0;
  }

  private listed(): { list: readonly InboxItem[]; pending: number; idWidth: number } {
    const listing = this.listing;
    if (listing === null || listing.items !== this.items || listing.all !== this.all || listing.query !== this.query || listing.sort !== this.sort) {
      const pending = this.items.filter(isWaiting);
      const list = this.all ? this.allTab() : pending;
      let idWidth = 0;
      for (const item of list) idWidth = Math.max(idWidth, visibleWidth(oneLine(item.id)));
      this.listing = { items: this.items, all: this.all, query: this.query, sort: this.sort, list, pending: pending.length, idWidth };
    }
    return this.listing!;
  }

  /** The all tab: the items that hold every word of the search, in the chosen order. */
  private allTab(): InboxItem[] {
    const words = this.query.toLowerCase().split(/\s+/).filter(Boolean);
    const text = (item: InboxItem): string => {
      let cached = this.searchTexts.get(item);
      if (cached === undefined) { cached = searchText(item); this.searchTexts.set(item, cached); }
      return cached;
    };
    const { key, direction } = SORTS[this.sort]!;
    return this.items.filter((item) => words.length === 0 || matches(text(item), words))
      .sort((a, b) => direction * (Date.parse(a[key]) - Date.parse(b[key])) || direction * a.id.localeCompare(b.id, "en", { numeric: true }));
  }

  private visible(): readonly InboxItem[] { return this.listed().list; }
  private current(): InboxItem | undefined { return this.items.find((d) => d.id === this.selectedId); }
  private latest(): InboxItem | undefined { return this.items.find((d) => d.id === this.draft?.base.id); }
  private changed(): boolean { return !!this.draft && this.latest()?.revision !== this.draft.base.revision; }
  private redraw(): void { this.callbacks.requestRender(); }

  /** The text an editor for this intent starts from: what is stored for the state the intent leads to. */
  private stored(item: InboxItem, intent: Intent): string {
    if (intent === "block") return blockerOf(item) ?? "";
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
      if (retained !== undefined) {
        if (canResume(retained.base, item, intent)) {
          this.draft.base = retained.base;
          this.draft.text = retained.text;
        } else this.callbacks.retainedDrafts.delete(key);
      }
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
    const { base, intent } = this.draft;
    const key = draftKey(base.id, intent);
    const text = this.dirtyText();
    if (text !== undefined) this.callbacks.retainedDrafts.set(key, { base, text });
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

  private persist(draft: Draft): void {
    const { base, intent, text } = draft;
    const words = text ?? "";
    if (intent === "comment" || intent === "block") this.callbacks.discuss(base, { kind: intent, comment: words });
    else if (intent === "unblock") this.callbacks.discuss(base, { kind: intent });
    else if (intent === "answer") this.callbacks.resolve(base, { status: "answered", answer: words });
    else if (intent === "done") this.callbacks.resolve(base, { status: "done", note: words.trim() || null });
    else if (intent === "dismiss") this.callbacks.resolve(base, { status: "dismissed", note: base.kind === "action" ? words.trim() || null : null });
    else this.callbacks.resolve(base, { status: "pending" });
  }

  private save(): void {
    const draft = this.draft;
    if (!draft) return;
    if (draft.mode === "editor") draft.text = this.editorText();
    if (!draft.text?.trim()) {
      if (draft.intent === "answer") { this.notice = "An answer cannot be empty."; return; }
      if (draft.intent === "comment") { this.notice = "A follow-up cannot be empty."; return; }
      if (draft.intent === "block") { this.notice = "A blocker needs a reason."; return; }
    }
    if (this.loadError) { this.notice = "Cannot save while loading the inbox fails; your draft is retained."; return; }
    try {
      // The owner's poll may run inside the save; the pane settles its own state below.
      this.saving = true;
      try { this.persist(draft); } finally { this.saving = false; }
      if (isDiscussionEditor(draft.intent) || draft.intent === "unblock") {
        this.callbacks.retainedDrafts.delete(draftKey(draft.base.id, draft.intent));
      } else {
        if (draft.intent !== "reopen") {
          for (const intent of Object.keys(DRAFT_KEYS) as EditorIntent[]) {
            if (intent !== "comment") this.callbacks.retainedDrafts.delete(draftKey(draft.base.id, intent));
          }
        }
        this.detail = false;
      }
      this.resetDraft();
      this.notice = SAVE_MESSAGE[draft.intent];
      this.refresh();
      const settled = draft.intent === "answer" || draft.intent === "done";
      if (isOpen(draft.base.status) && settled && !this.loadError && !this.items.some(isWaiting)) this.callbacks.close();
    } catch (error) {
      if (draft.mode === "editor" && error instanceof InboxStoreError && (error.code === "conflict" || error.code === "not_found")) {
        this.refresh();
        this.notice = { kind: "conflict" };
      } else this.notice = `Save failed; draft retained: ${error instanceof Error ? error.message : String(error)}`;
    }
  }

  /** Marks an answer viewed or unread: no text and nothing to undo but the opposite key, so it is saved at once. */
  private mark(item: Answer, status: "viewed" | "unread"): void {
    if (this.loadError) { this.notice = "Cannot save while loading the inbox fails."; return; }
    try {
      this.saving = true;
      try { this.callbacks.resolve(item, { status }); } finally { this.saving = false; }
      this.notice = status === "viewed" ? "Marked viewed." : "Marked unread.";
      // As after a save: the list, not the detail of whatever item moves under the selection.
      this.detail = false;
      this.scroll = 0;
      this.refresh();
      if (status === "viewed" && !this.loadError && !this.items.some(isWaiting)) this.callbacks.close();
    } catch (error) { this.notice = `Save failed: ${String(error)}`; }
  }

  /** A key typed into the all tab's search. */
  private searchInput(data: string): void {
    if (matchesKey(data, Key.escape) || matchesKey(data, "ctrl+c")) { this.query = ""; this.searching = false; }
    else if (matchesKey(data, Key.enter) || matchesKey(data, Key.down) || matchesKey(data, Key.tab)) this.searching = false;
    else if (matchesKey(data, Key.backspace)) this.query = [...this.query].slice(0, -1).join("");
    else if (!data.startsWith("\x1b") && [...data].every((ch) => ch >= " " && ch !== "\x7f")) this.query += sanitize(data);
    else return;
    this.keepSelection(0);
    this.scroll = 0;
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
    if (typeof this.notice !== "string" && this.notice.kind === "conflict" && safe !== this.draft!.text) this.notice = "";
  }

  /** Moves the detail by lines or by pages, within its length. */
  private scrollBy(lines: number): void {
    this.scroll = Math.max(0, Math.min(Math.max(0, this.detailLength - this.detailRows), this.scroll + lines));
  }

  handleInput(data: string): void {
    const items = this.items, loadError = this.loadError, staged = this.draft !== null && this.draft.mode !== "editor";
    this.refresh();
    // A key bound to nothing where the pane stands leaves the frame as it is, unless this refresh found a change.
    const unbound = (): void => { if (this.items !== items || this.loadError !== loadError) this.redraw(); };
    // A key pressed for a stale choice or confirmation is not given to whatever is selected now.
    if (staged && this.draft === null) { this.redraw(); return; }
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
        this.notice = this.draft.mode !== "editor" ? "Draft discarded." : !this.retainDraft() ? ""
          : { kind: "retained", base: this.draft.base, intent: this.draft.intent as EditorIntent };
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
    if (this.searching) {
      if (escape && (isKeyRepeat(data) || isKeyRelease(data))) return;
      this.searchInput(data);
      this.redraw();
      return;
    }
    const item = this.current();
    const { all, sort, selectedId } = this;
    const question = item?.kind === "question" ? item : undefined;
    const answer = item?.kind === "answer" ? item : undefined;
    if (cancel && this.all && !this.detail && this.query !== "") { this.query = ""; this.keepSelection(0); this.scroll = 0; }
    else if (data === "/") { this.all = true; this.detail = false; this.searching = true; this.keepSelection(0); this.scroll = 0; }
    else if (data === "s" && this.all && !this.detail) { this.sort = (this.sort + 1) % SORTS.length; this.keepSelection(0); }
    else if (answer && data === "v" && answer.status !== "viewed") this.mark(answer, "viewed");
    else if (answer && data === "u" && answer.status === "viewed" && answer.answer !== null) this.mark(answer, "unread");
    else if (answer && data === "g") {
      const reason = this.callbacks.reveal(answer);
      if (reason === null) return;
      this.notice = reason;
    }
    else if (cancel || data === "q") {
      if (this.detail) { this.detail = false; this.scroll = 0; }
      else { this.callbacks.close(); return; }
    } else if (matchesKey(data, Key.tab)) {
      this.all = !this.all; this.searching = false; this.refresh(); this.keepSelection(0); this.scroll = 0;
    } else if (data === "r") this.notice = "Refreshed.";
    else if (matchesKey(data, Key.enter)) { this.detail = true; this.scroll = 0; }
    else if (question && (data === "a" || data === "e")) this.start("editor", "answer", 0);
    else if (question && data === "o") this.start("choice", "answer", 0);
    else if (question && /^[1-9]$/.test(data)) { if (Number(data) <= question.options.length) this.start("choice", "answer", Number(data) - 1); }
    else if (item?.kind === "action" && data === "x") this.start("editor", "done", 0);
    // A question is dismissed once; an action's note can be written again, as an answer can be edited.
    else if (item?.kind === "action" && data === "d") this.start("editor", "dismiss", 0);
    else if (item && item.kind !== "answer" && data === "d" && item.status !== "dismissed") this.start("confirm", "dismiss", 0);
    else if (item && data === DRAFT_KEYS.comment) this.start("editor", "comment", 0);
    else if (item && isOpen(item.status) && data === "b") this.start("editor", "block", 0);
    else if (item && item.kind !== "answer" && data === "u" && item.status !== "pending") this.start("confirm", item.status === "blocked" ? "unblock" : "reopen", 0);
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
    if (this.searching || this.all !== all || this.sort !== sort || this.selectedId !== selectedId) this.clearResume();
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
    const blocker = blockerOf(item);
    const currentBlocker: Block[] = blocker === null ? [] : [{ label: "Blocker", body: blocker }];
    const activeBlock = blocker === null ? -1 : item.activity.findLastIndex((entry) => entry.kind === "block");
    const activity: Block[] = item.activity.flatMap((entry, index) => index === activeBlock ? []
      : entry.kind === "unblock" ? [{ label: "Unblocked", body: "Blocker cleared." }]
      : [{ label: entry.kind === "comment" ? "Follow-up" : "Marked blocked", body: entry.comment }]);
    if (item.kind === "answer") {
      return [
        { label: "Your question", body: item.question },
        { label: "Answer", body: item.answer ?? "Not answered yet." },
        ...(item.context ? [{ label: "Before the question, the assistant said", body: item.context }] : []),
        ...this.times(item, now),
        ...activity, origin,
      ];
    }
    if (item.kind === "action") {
      return [
        { label: "Action", body: item.request },
        ...(item.instructions ? [{ label: "Instructions", body: item.instructions }] : []),
        ...(item.context ? [{ label: "Context", body: item.context }] : []),
        ...currentBlocker,
        ...this.times(item, now),
        ...(item.note !== null ? [{ label: "User's note", body: item.note }] : []),
        ...activity, origin,
      ];
    }
    return [
      { label: "Question", body: item.question },
      ...(item.context ? [{ label: "Context", body: item.context }] : []),
      ...(item.options.length ? [{ label: "Options", options: item.options, recommended: item.recommended, chosen }] : []),
      ...(item.recommendation ? [{ label: "Recommendation", body: item.recommendation }] : []),
      ...currentBlocker,
      ...this.times(item, now),
      ...(item.answer !== null ? [{ label: "Saved answer", body: item.answer }] : []),
      ...activity, origin,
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

  private clearResume(): void {
    if (typeof this.notice !== "string" && this.notice.kind === "retained") this.notice = "";
  }

  private draftWarning(): string {
    const notice = this.notice;
    if (typeof notice === "string") {
      if (!this.changed()) return notice;
      const separator = !notice ? "" : /[.!?]$/.test(notice) ? " " : ". ";
      const change = this.latest()
        ? `Changed elsewhere; draft kept. ${REBASE_KEY} adopts latest revision.`
        : `${this.draft!.base.id} no longer exists; draft kept.`;
      return `${notice}${separator}${change}`;
    }
    if (notice.kind === "conflict") {
      const reason = this.latest() ? `changed elsewhere. ${REBASE_KEY} adopts latest revision.` : "no longer exists.";
      return `Save failed; draft retained: ${this.draft!.base.id} ${reason}`;
    }
    const { base, intent } = notice;
    const id = base.id, latest = this.items.find(item => item.id === id);
    if (!latest) return `${id} no longer exists; draft cannot be resumed.`;
    if (!canResume(base, latest, intent)) return `${id} changed elsewhere; draft cannot be resumed.`;
    if (intent === "block" && !isOpen(latest.status)) {
      return this.selectedId === id ? "Draft kept until the item is open again." : `Draft kept for ${id} until ${id} is open again.`;
    }
    const key = DRAFT_KEYS[intent];
    if (this.selectedId === id) return `Draft kept. Press ${key} to resume.`;
    return this.visible().some(item => item.id === id) ? `Draft kept for ${id}. Select ${id} and press ${key} to resume.`
      : this.all ? `Draft kept for ${id}. Clear search and press ${key} on ${id} to resume.`
      : `Draft kept for ${id} (in all). Press ${key} on ${id} to resume.`;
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
    const latest = draft?.mode === "editor" ? this.latest() : undefined;
    let warning: string;
    if (this.exitArmed && draft && (!latest || !canResume(draft.base, latest, draft.intent))) {
      const reason = latest ? "Changed elsewhere" : this.loadError ? "Item no longer exists" : `${draft.base.id} no longer exists`;
      const action = latest && !this.loadError ? `, or ${REBASE_KEY} to adopt latest.` : ".";
      warning = `${this.loadError ? "Cannot load the inbox. " : ""}${reason}; draft cannot be resumed after leaving. Press ${KEY.esc} again to leave${action}`;
    } else {
      warning = [this.exitArmed ? `Press ${KEY.esc} again to leave. Draft will be kept.` : "", this.loadError, this.draftWarning(),
        choice !== null ? `Option ${choice + 1} chosen. ${SAVE_KEY} saves it as the answer; e edits it first.` : ""].filter(Boolean).join(" ");
    }
    const hints: (readonly KeyHint[])[] = draft?.mode === "editor" ? [editorHints(draft.base), !latest || (this.exitArmed && !!this.loadError) ? [] : REBASE_HINTS]
      : draft?.mode === "choice" ? [CHOICE_HINTS]
      : draft ? [[{ key: SAVE_KEY, action: `confirm ${draft.intent}` }, { key: KEY.esc, action: "cancel" }]]
      : this.searching ? [SEARCH_HINTS]
      : [this.detail ? DETAIL_HINTS : this.all ? [...LIST_HINTS, ...ALL_HINTS] : LIST_HINTS, d === undefined ? [] : itemHints(d)];
    const foot = [
      ...warning ? wrapTextWithAnsi(this.theme.fg("warning", oneLine(warning)), w).slice(0, MAX_WARNING_LINES) : [],
      ...hints.flatMap((group) => (group.length > 0 ? keyHints(this.theme, w, group).lines : [])).slice(0, MAX_HINT_LINES),
    ].slice(0, Math.max(0, height - (draft?.mode === "editor" ? MIN_EDITOR_ROWS : 1) - 1));
    const bottom = foot.length ? [frameRule(this.theme, w), ...foot] : [];
    const { pending, list: shownList } = this.listed();
    const out = [frameTitle(this.theme, w, {
      title: "Inbox",
      tabs: { labels: [`pending ${pending}`, `all ${this.items.length}`], active: this.all ? 1 : 0 },
      right: dim(oneLine(this.projectName)),
    }, "none").line];
    let rows = Math.max(0, height - bottom.length - 1);
    // The all tab's search and order stand above its list, while the list is shown.
    if (rows > 1 && this.all && !this.detail && (!draft || draft.mode === "choice")) {
      const search = this.searching ? `search: ${oneLine(this.query)}▏` : this.query !== "" ? `search: ${oneLine(this.query)}` : "/ search";
      const counts = this.query === "" ? `${shownList.length} items` : `${shownList.length} of ${this.items.length}`;
      const right = dim(`${counts} · sort: ${SORTS[this.sort]!.label} (s)`);
      const left = this.searching ? this.theme.fg("accent", search) : dim(search);
      const gap = Math.max(1, w - visibleWidth(left) - visibleWidth(right) - 1);
      out.push(` ${left}${" ".repeat(gap)}${right}`);
      rows--;
    }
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
      out.push(...(listLines.length ? listLines : [dim(this.all ? (this.query === "" ? "The inbox is empty." : "No item holds every word of the search.") : `Nothing pending. ${KEY.tab} shows history.`)]));
      rows -= listLines.length || 1;
      if (d && rows > 1) { out.push(frameRule(this.theme, w)); rows--; }
    }
    if (!d && rows > 0 && this.detail) out.push(dim(`Nothing pending. ${KEY.tab} shows history.`));
    if (d && rows > 0) {
      if (!listed) {
        out.push([dim(oneLine(d.id)), this.statusCell(d, visibleWidth(statusLabel(d))), this.sessionLabel(d)].filter(Boolean).join(COLUMN_GAP));
        rows--;
      }
      if (draft?.mode === "editor" && draft.intent !== "reopen" && draft.intent !== "unblock") {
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
        const consequence = draft.intent === "unblock" ? "It returns to pending. This does not resolve it."
          : draft.intent === "reopen" ? (d.kind === "question" ? "It becomes pending again and its answer is withdrawn." : "It becomes pending again and its note is withdrawn.")
          : "This changes its status; it does not answer the question.";
        const verb = draft.intent === "unblock" ? "Unblock" : draft.intent === "reopen" ? "Reopen" : "Dismiss";
        out.push(...this.viewport(this.blocks([{
          label: `${verb} this ${subject}?`,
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

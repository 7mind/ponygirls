/**
 * ponygirls-model-picker — fullscreen clicks and shortcuts for model and thinking level.
 *
 * pi's footer runs compact (setFooterOptions): [path (branch) • session]
 * [native stats] on one row, with the model suffix hidden — the model/effort
 * indicator lives on the editor's bottom-right border (a setWidget border
 * widget) with its ⌃⇧M / ⌃⇧E hints and is the model display. Clicking a
 * segment opens its picker — border widgets receive clicks on their own
 * columns — and the shortcuts work in either TUI mode. The picker hint lines
 * double as mouse buttons (mouse delivery is fullscreen-only). Pressing a
 * picker shortcut while that picker is open closes it; the other shortcut
 * switches pickers. Clicks on the transcript or editor cannot close a
 * picker: pi's extension API exposes no mouse channel for clicks outside a
 * component's own bounds.
 *
 * Favourites and last-selection times persist in
 * $PI_CODING_AGENT_DIR/model-picker.json (default ~/.pi/agent/model-picker.json).
 * Each favourite has a stable id, recency and independent effort/window pins.
 * Ctrl+U upgrades matching favourites; click ↑ for one. Enter switches. All applies the last stored
 * variant and hides older generations until Ctrl+A. Ctrl+W edits a saved window
 * on Favourites, or a session-only window in Effort. Choosing during a turn
 * queues the switch instead: it applies automatically at the next turn end,
 * and the border indicator marks queued dimensions with the pending
 * background.
 */

import { readFileSync, renameSync, writeFileSync } from "node:fs";
import { withFileLock } from "@ponygirls/pi-settings";
import { homedir } from "node:os";
import { join } from "node:path";

import { getSupportedThinkingLevels, type Model, type ModelThinkingLevel } from "@earendil-works/pi-ai";
import type { ExtensionAPI, ExtensionContext, Theme } from "@earendil-works/pi-coding-agent";
import type { Component, SizeValue, TUI, TuiMouseEvent, TuiMouseEventResult } from "@earendil-works/pi-tui";
import { Input, matchesKey, parseKey, visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import { KEY, MARKER_WIDTH, PONY_ENTER, PONY_ORDER, ctrlKey, fit, frameTitle, hintAt, providePonyEntry, type RenderedTitle, type Span } from "@ponygirls/pi-ui";

import { generationLabel, latestModelGenerations, newerModelIn } from "./model-generations.ts";
import { sessionWindow, validWindow, withSessionWindow } from "./model-window.ts";
import { WindowChoice, WINDOW_HINT, WINDOW_KEY, windowText } from "./ponygirls-model-picker-window.ts";
import { effortRows, isThinkingLevel, thinkingApi, type EffortCompat, type EffortModel, type EffortRow, type ThinkingBudgets, type ThinkingLevelName } from "./ponygirls-model-picker-effort.ts";
import {
	FAVOURITE_CELL_WIDTH,
	actionHints,
	bodyLine,
	compactControls,
	effortFooter,
	effortRow,
	effortTitle,
	modelColumns,
	modelHeader,
	modelOverview,
	modelRow,
	type ActionHint,
} from "./ponygirls-model-picker-view.ts";

import {
	allModels,
	bareFavourite,
	currentFavourite,
	cycleFavouriteEntry,
	cycleModelEntry,
	mintEntryId,
	favouriteModels,
	latestEntryForKey,
	filterModels,
	filterChar,
	hitAt,
	modelKey,
	moveSelection,
	OUTLINE_INSET_X,
	outlineContentPoint,
	parsePickerState,
	PICKER_FALLBACK_ROWS,
	pickerVisibleRows,
	recordSelection,
	removeFavouriteEntry,
	replaceFavourite,
	serializePickerState,
	toggleBareFavourite,
	upgradeFavourites,
	windowStart,
	withFavourite,
	type FavouriteModel,
	type FavouriteUpgrade,
	type Hit,
	type ModelRef,
	type PickerState,
} from "./ponygirls-model-picker-state.ts";

const MODEL_GLYPH = "🧠";
const MODEL_SHORTCUT = "ctrl+shift+m";
const THINKING_SHORTCUT = "ctrl+shift+e";
/** Widget key for the model/effort indicator on the editor's bottom-right border. */
const CONTROLS_WIDGET_KEY = "model-picker-controls";
/** Cycle the selected favourite's pinned effort through the model's native levels. */
const EFFORT_CYCLE_SHORTCUT = "ctrl+e";
const EFFORT_CYCLE_GLYPH = ctrlKey("e");
const OLDER_MODELS_SHORTCUT = "ctrl+a";
const OLDER_MODELS_GLYPH = ctrlKey("a");
/** Columns of the page hint's key label that page up (`PgUp` of `PgUp/PgDn`). */
const PAGE_UP_LABEL_WIDTH = KEY.page.indexOf("/");
/** Keycap glyphs for the controls (⌃ ctrl, ⇧ shift). */
const MODEL_SHORTCUT_GLYPH = "⌃⇧M";
const THINKING_SHORTCUT_GLYPH = "⌃⇧E";
/** Mouse wheel lines per notch, matching the /perf view. */
const WHEEL_LINES = 3;
/** Filter line index in ModelPicker.render output (the tabs are in the box's top border). */
const FILTER_LINE = 0;
const MODEL_WIDTH = 88;
const EFFORT_WIDTH = 72;
const UPGRADE_KEY = "ctrl+u";

type PickerKind = "model" | "thinking";
type ModelTab = "favourites" | "all";

/** A session adjustment is bound to the current model, not an instruction to switch back to it. */
interface PendingSwitch {
	kind: PickerKind;
	model: ModelRef;
	effort?: ModelThinkingLevel;
	windowTokens?: number;
}

let pending: PendingSwitch | undefined;

type PickerAction = "choose" | "favourite" | "cycle" | "switch" | "page" | "close" | "toggle-older" | "upgrade" | "upgrade-matches" | "context";

interface UpgradeUndo {
	count: number;
	apply: PickerEdit;
}

function rule(theme: Theme, width: number): string {
	return bodyLine(theme.fg("dim", "─".repeat(Math.max(0, width - 2 * MARKER_WIDTH))), width);
}

const MODEL_TABS: readonly ModelTab[] = ["favourites", "all"];
const MODEL_TAB_LABELS: readonly string[] = ["★ Favourites", "All"];

/** A styled fragment with its plain width and optional click action. */
interface Segment {
	plain: string;
	styled: string;
	action?: string;
}

/** Join styled segments and register click hit spans in visible-width columns. */
function segmentLine(hits: Hit[], line: number, startColumn: number, segments: readonly Segment[]): string {
	const parts: string[] = [];
	let column = startColumn;
	for (const segment of segments) {
		const start = column;
		parts.push(segment.styled);
		column += visibleWidth(segment.plain);
		if (segment.action) hits.push({ line, start, end: column, action: segment.action });
	}
	return parts.join("");
}

interface ActivePicker {
	kind: PickerKind;
	close: () => void;
}

let latestCtx: ExtensionContext | undefined;
let activePicker: ActivePicker | undefined;
let requestRender: (() => void) | undefined;

function statePath(): string {
	const dir = process.env.PI_CODING_AGENT_DIR || join(homedir(), ".pi", "agent");
	return join(dir, "model-picker.json");
}

type PickerEdit = (current: PickerState) => PickerState;

function readPickerState(path: string): PickerState {
	try {
		return parsePickerState(readFileSync(path, "utf-8"));
	} catch (error) {
		if (error instanceof Error && "code" in error && error.code === "ENOENT") return { favourites: [], selections: [] };
		throw error;
	}
}

function writePickerState(path: string, state: PickerState): void {
	const temporary = `${path}.${process.pid}.tmp`;
	writeFileSync(temporary, serializePickerState(state), "utf-8");
	renameSync(temporary, path);
}

function catalog(ctx: ExtensionContext): Model<any>[] {
	const available = ctx.modelRegistry.getAvailable();
	if (ctx.scopedModels.length === 0) return available;
	const scope = new Set(ctx.scopedModels.map(item => modelKey(item.model)));
	return available.filter(model => scope.has(modelKey(model)));
}

function thinkingLevels(model: Model<any> | undefined): ModelThinkingLevel[] {
	return model ? getSupportedThinkingLevels(model) : ["off"];
}


/** A popup body whose title (and tabs) live in the box's top border. */
interface BoxedBody extends Component {
	title(width: number): RenderedTitle;
	selectTab?(index: number): void;
	handleInput?(data: string): void;
}

/** Draws a box around a body: title rule on top, side rules, closing rule. Clicks on the tabs select them. */
class Boxed implements Component {
	private bodyHeight = 0;
	private renderedWidth = 0;
	private tabSpans: Span[] = [];

	constructor(
		private readonly inner: BoxedBody,
		private readonly theme: Theme,
	) {}

	invalidate(): void {
		this.inner.invalidate();
	}

	render(width: number): string[] {
		this.renderedWidth = width;
		const innerWidth = Math.max(1, width - 2 * OUTLINE_INSET_X);
		const title = this.inner.title(width);
		this.tabSpans = title.tabSpans;
		const body = this.inner.render(innerWidth);
		this.bodyHeight = body.length;
		const side = this.theme.fg("border", "│");
		return [
			title.line,
			...body.map((line) => side + fit(line, innerWidth) + side),
			this.theme.fg("border", `└${"─".repeat(innerWidth)}┘`),
		];
	}

	handleInput(data: string): void {
		this.inner.handleInput?.(data);
	}

	handleMouse(event: TuiMouseEvent): TuiMouseEventResult | undefined {
		if (event.y === 0) {
			const tab = event.type === "click" && event.button === "left" ? hintAt(this.tabSpans, event.x) : undefined;
			if (tab !== undefined) this.inner.selectTab?.(tab);
			return { handled: true };
		}
		const point = outlineContentPoint(event.x, event.y, this.renderedWidth, this.bodyHeight);
		if (!point) return { handled: true };
		return this.inner.handleMouse?.({ ...event, x: point.x, y: point.y }) ?? { handled: true };
	}
}

const POPUP_MARGIN = 1;
const POPUP_FRAME_ROWS = 2 + 2 * POPUP_MARGIN;

function popup(width: SizeValue) {
	return {
		overlay: true as const,
		overlayOptions: { anchor: "center" as const, width, maxHeight: "100%" as const, margin: POPUP_MARGIN },
	};
}

/** The model/effort indicator on the editor's bottom-right border. Clicks open the pickers. */
class ControlsBorder implements Component {
	private hits: Hit[] = [];

	constructor(
		private readonly theme: Theme,
		private readonly open: (kind: PickerKind) => void,
	) {}

	invalidate(): void {}

	render(_width: number): string[] {
		const ctx = latestCtx;
		if (!ctx) return [];
		const model = ctx.model ? `${ctx.model.provider}/${ctx.model.id}` : "no-model";
		const thinking = ctx.thinkingLevel || "off";
		// A queued switch marks its dimension with the pending background until
		// the turn ends. Queuing the current value is a no-op, so it shows plain.
		const queuedModel = pending && modelKey(pending.model) !== model ? modelKey(pending.model) : undefined;
		const queuedEffort = pending?.effort && pending.effort !== thinking ? pending.effort : undefined;
		const segments: Segment[] = [
			queuedModel
				? {
						plain: `${model} → ${queuedModel} ${MODEL_SHORTCUT_GLYPH}`,
						styled: `${this.theme.fg("accent", model)} ${this.theme.fg("dim", "→")} ${this.theme.bg("toolPendingBg", queuedModel)} ${this.theme.fg("dim", MODEL_SHORTCUT_GLYPH)}`,
						action: "model",
					}
				: {
						plain: `${model} ${MODEL_SHORTCUT_GLYPH}`,
						styled: `${this.theme.fg("accent", model)} ${this.theme.fg("dim", MODEL_SHORTCUT_GLYPH)}`,
						action: "model",
					},
			{ plain: " • ", styled: this.theme.fg("dim", " • ") },
			queuedEffort
				? {
						plain: `${thinking} → ${queuedEffort} ${THINKING_SHORTCUT_GLYPH}`,
						styled: `${this.theme.fg("accent", thinking)} ${this.theme.fg("dim", "→")} ${this.theme.bg("toolPendingBg", queuedEffort)} ${this.theme.fg("dim", THINKING_SHORTCUT_GLYPH)}`,
						action: "thinking",
					}
				: {
						plain: `${thinking} ${THINKING_SHORTCUT_GLYPH}`,
						styled: `${this.theme.fg("accent", thinking)} ${this.theme.fg("dim", THINKING_SHORTCUT_GLYPH)}`,
						action: "thinking",
					},
		];
		if (pending && pending.windowTokens !== (ctx.model && sessionWindow(ctx.model))) {
			const label = ` → ${windowText(pending.windowTokens)}`;
			segments.push({ plain: label, styled: this.theme.bg("toolPendingBg", label), action: "thinking" });
		}
		this.hits = [];
		return [segmentLine(this.hits, 0, 0, segments)];
	}

	/** Short form for narrow borders: model id without provider, ◆ and the (abbreviated) level. */
	renderCompact(width: number): string {
		const ctx = latestCtx;
		if (!ctx) return "";
		const level = ctx.thinkingLevel || "off";
		const queuedModel =
			pending && (ctx.model === undefined || modelKey(pending.model) !== modelKey(ctx.model))
				? pending.model.id
				: undefined;
		const queuedLevel = pending?.effort && pending.effort !== level ? pending.effort : undefined;
		const compact = compactControls(this.theme, width, {
			modelId: ctx.model ? ctx.model.id : "no-model",
			level,
			...(queuedModel === undefined ? {} : { queuedModelId: queuedModel }),
			...(queuedLevel === undefined ? {} : { queuedLevel }),
		});
		this.hits = compact.hits;
		return compact.line;
	}

	handleMouse(event: TuiMouseEvent): TuiMouseEventResult | undefined {
		if (event.type !== "click" || event.button !== "left") return undefined;
		const hit = hitAt(this.hits, event.x, event.y);
		if (!hit) return undefined;
		this.open(hit.action as PickerKind);
		return { handled: true };
	}
}

class ModelPicker implements BoxedBody {
	private tab: ModelTab = "favourites";
	private showOlder = false;
	private readonly allRows: ModelRef[];
	private readonly latestRows: ModelRef[];
	private readonly newer: (model: ModelRef) => Model<any> | undefined;
	private readonly filter: Input;
	private favourites: FavouriteModel[];
	private undo?: UpgradeUndo;
	private note?: string;
	private editor?: WindowChoice;
	private editorLine = 0;
	private displayed: number[] = [];
	private selected = 0;
	private hintHits: Hit[] = [];
	private listStart = FILTER_LINE + 1;
	private listSize = PICKER_FALLBACK_ROWS;

	constructor(
		private readonly theme: Theme,
		private readonly models: Model<any>[],
		private state: PickerState,
		private readonly ctx: ExtensionContext,
		private readonly save: (edit: PickerEdit) => PickerState,
		private readonly onChoose: (model: FavouriteModel) => void,
		private readonly onCancel: () => void,
		private readonly terminalRows: () => number | undefined,
	) {
		this.allRows = allModels(models);
		this.latestRows = latestModelGenerations(this.allRows);
		this.newer = newerModelIn(models);
		this.favourites = favouriteModels(models, state);
		this.filter = new Input({
			prompt: theme.fg("dim", "filter "),
			placeholder: "type to search",
			placeholderStyle: (text) => theme.fg("dim", text),
		});
		// Focus is ours to manage: the TUI only tracks components in its own
		// tree, and the cursor stays pinned at the end (append/backspace only).
		this.filter.focused = true;
	}

	invalidate(): void {
		this.filter.invalidate();
	}

	private base(): readonly FavouriteModel[] {
		return this.tab === "favourites" ? this.favourites : this.showOlder ? this.allRows : this.latestRows;
	}

	private visible(): FavouriteModel[] {
		return filterModels(this.base(), this.filter.getValue());
	}

	private resolve(row: FavouriteModel): FavouriteModel {
		return this.tab === "favourites" ? row : withFavourite(row, latestEntryForKey(this.state.favourites, modelKey(row)));
	}

	private edit(change: PickerEdit): boolean {
		const result = this.save(change);
		if (result === this.state) return false;
		this.state = result;
		this.favourites = favouriteModels(this.models, result);
		this.undo = undefined;
		this.note = undefined;
		return true;
	}

	private focus(index: number): void {
		this.selected = index;
		this.note = undefined;
	}

	private toggleOlder(): void {
		if (this.tab !== "all") return;
		const previous = this.visible()[this.selected];
		this.showOlder = !this.showOlder;
		this.selected = previous === undefined ? 0 : Math.max(0, this.visible().indexOf(previous));
	}

	title(width: number): RenderedTitle {
		return frameTitle(
			this.theme,
			width,
			{ title: "Model", tabs: { labels: MODEL_TAB_LABELS, active: MODEL_TABS.indexOf(this.tab) } },
			"box",
		);
	}

	selectTab(index: number): void {
		const tab = MODEL_TABS[index];
		if (tab === undefined || this.editor) return;
		this.tab = tab;
		this.focus(0);
	}

	private upgradeHint(rows: readonly FavouriteModel[]): string | undefined {
		if (this.tab !== "favourites") return undefined;
		if (this.undo) return this.undo.count === 1 ? "undo upgrade" : `undo ${this.undo.count} upgrades`;
		const count = rows.filter(row => {
			const target = this.newer(row);
			return target && !this.incompatible(row, target);
		}).length;
		if (!count) return undefined;
		return this.filter.getValue() ? `upgrade ${count} ${count === 1 ? "match" : "matches"}` : `upgrade all (${count})`;
	}

	private footer(width: number, row: FavouriteModel | undefined, upgrade: string | undefined, pages: boolean): { lines: string[]; hits: Hit[] } {
		if (this.editor) return { lines: this.editor.render(width, "Favourite"), hits: [] };
		const saved = this.tab === "favourites";
		const edits: ActionHint<PickerAction>[] = [];
		const navigation: ActionHint<PickerAction>[] = [];
		if (upgrade) edits.push({ key: ctrlKey("u"), action: upgrade, command: "upgrade-matches" });
		if (row) {
			edits.push({ key: EFFORT_CYCLE_GLYPH, action: "effort", command: "cycle" });
			if (saved) edits.push({ key: WINDOW_HINT, action: "context", command: "context" });
			if (!row.unavailable) navigation.push({ key: KEY.enter, action: "use", command: "choose" });
			navigation.push({ key: KEY.space, action: saved ? "remove" : "favourite", command: "favourite" });
		}
		if (!saved) edits.push({ key: OLDER_MODELS_GLYPH, action: this.showOlder ? "hide older models" : "show older models", command: "toggle-older" });
		navigation.push({ key: KEY.tab, action: saved ? "All" : "Favourites", command: "switch" });
		if (pages) navigation.push({ key: KEY.page, action: "page", command: "page" });
		navigation.push({ key: KEY.esc, action: "close", command: "close" });
		const hints = actionHints(this.theme, width, [edits, navigation], MARKER_WIDTH);
		const current = this.ctx.model;
		const status = !current ? "No model selected" :
			this.theme.fg("muted", "In use  ") + this.theme.fg("text", modelKey(current)) + this.theme.fg("muted", ` · ${this.ctx.thinkingLevel} · ${windowText(current.contextWindow)}`);
		const message = [
			saved && this.undo && this.theme.fg("success", `Upgraded ${this.undo.count}`),
			this.note && this.theme.fg("warning", this.note),
		].filter(Boolean).join(this.theme.fg("muted", " · "));
		const wrap = (text: string) => wrapTextWithAnsi(text, Math.max(1, width - MARKER_WIDTH)).map(s => bodyLine(s, width));
		const lines = message ? wrap(message) : [];
		const inUse = wrap(status);
		const height = this.terminalRows();
		// Preserve space for the filter, header, rule and a wrapped selection before the in-use summary.
		if (!height || inUse.length + lines.length + hints.lines.length + 5 <= height - POPUP_FRAME_ROWS) lines.unshift(...inUse);
		return { lines: [...lines, ...hints.lines], hits: hints.hits.map(hit => ({ ...hit, line: hit.line + lines.length })) };
	}

	render(width: number): string[] {
		const rows = this.visible();
		if (this.selected >= rows.length) this.focus(Math.max(0, rows.length - 1));
		const filter = this.editor ? this.theme.fg("dim", `filter ${this.filter.getValue() || "type to search"}`)
			: this.filter.render(Math.max(1, width - MARKER_WIDTH))[0] ?? "";
		const lines = [bodyLine(filter, width)];
		const terminalHeight = this.terminalRows();
		const budget = (footer: string[]) => {
			const preferred = pickerVisibleRows(terminalHeight, footer.length + 2); // header and rule
			const room = terminalHeight ? terminalHeight - POPUP_FRAME_ROWS - 3 - footer.length : preferred;
			return Math.max(preferred, Math.min(3, room));
		};
		const upgrade = this.upgradeHint(rows);
		let footer = this.footer(width, rows[this.selected], upgrade, false);
		const pages = rows.length > budget(footer.lines);
		if (pages && !this.editor) footer = this.footer(width, rows[this.selected], upgrade, true);
		const capacity = budget(footer.lines);
		const contextWidth = this.state.favourites.reduce((max, entry) => Math.max(max, windowText(entry.windowTokens).length), 0);
		const saved = this.tab === "favourites";
		const columns = modelColumns(pages ? width - 1 : width, contextWidth, saved && this.favourites.some(row => this.newer(row)));
		lines.push(modelHeader(this.theme, columns));
		this.listStart = lines.length;
		this.hintHits = [];
		this.displayed = [];
		if (!rows.length) {
			const empty = saved && !this.filter.getValue() ? "No favourites available — tab to All, space to mark" : "No match — backspace to edit the filter";
			lines.push(bodyLine(this.theme.fg("muted", empty), width));
		}
		// Wrap long identities rather than losing their distinguishing suffix or their pins.
		let start = windowStart(this.selected, rows.length, capacity);
		const blocks = rows.slice(start, start + capacity).map((item, index) => {
			const row = this.resolve(item);
			const target = saved ? this.newer(row) : undefined;
			return modelRow(this.theme, columns, {
				label: modelKey(row), favourite: row.entryId !== undefined, effort: this.rowEffort(row),
				context: windowText(row.windowTokens), upgrade: target && generationLabel(target), unavailable: row.unavailable,
			}, start + index === this.selected);
		});
		let height = blocks.reduce((sum, block) => sum + block.lines.length, 0);
		while (height > capacity && blocks.length > 1) {
			const first = this.selected - start >= blocks.length / 2;
			height -= (first ? blocks.shift()! : blocks.pop()!).lines.length;
			if (first) start++;
		}
		this.listSize = Math.max(1, blocks.length);
		const thumb = pages ? Math.round(start / (rows.length - blocks.length) * (height - 1)) : -1;
		for (const [index, block] of blocks.entries()) {
			if (saved && !this.editor) this.hintHits.push(...block.hits.map(hit => ({ ...hit, line: hit.line + lines.length })));
			for (const line of block.lines.slice(0, capacity)) {
				const rail = this.displayed.length === thumb ? this.theme.fg("accent", "█") : this.theme.fg("dim", "│");
				lines.push(pages ? fit(line, width - 1) + rail : line);
				this.displayed.push(start + index);
			}
		}
		while (lines.length < this.listStart + Math.min(capacity, this.base().length)) lines.push("");
		lines.push(rule(this.theme, width));
		this.editorLine = lines.length;
		this.hintHits.push(...footer.hits.map(hit => ({ ...hit, line: hit.line + lines.length })));
		return [...lines, ...footer.lines];
	}

	handleMouse(event: TuiMouseEvent): TuiMouseEventResult | undefined {
		if (this.editor) {
			if (event.type === "click" && event.button === "left") this.editorAction(this.editor.click(event.x, event.y - this.editorLine));
			return { handled: true };
		}
		if (event.type === "wheel" && event.wheelDelta) {
			this.move(event.wheelDelta < 0 ? -WHEEL_LINES : WHEEL_LINES);
			return { handled: true };
		}
		if (event.type !== "click" || (event.button !== "left" && event.button !== "right")) return undefined;
		const absolute = this.displayed[event.y - this.listStart];
		if (absolute !== undefined) this.focus(absolute);
		const hint = hitAt(this.hintHits, event.x, event.y);
		if (hint && event.button === "left") {
			// "PgUp/PgDn page": the PgUp columns page up, the rest of the hint pages down.
			if (hint.action === "page") this.move(event.x < hint.start + PAGE_UP_LABEL_WIDTH ? -this.listSize : this.listSize);
			else this.activate(hint.action as PickerAction);
			return { handled: true };
		}
		if (absolute === undefined) return { handled: true };
		if (event.button === "right" || event.x < MARKER_WIDTH + FAVOURITE_CELL_WIDTH) this.favourite();
		else this.choose();
		return { handled: true };
	}

	handleInput(data: string): void {
		if (this.editor) return this.editorAction(this.editor.handleInput(data));
		if (matchesKey(data, UPGRADE_KEY)) return this.upgrade("matches");
		if (matchesKey(data, WINDOW_KEY)) return this.editWindow();
		if (matchesKey(data, "escape") || matchesKey(data, "ctrl+c")) {
			this.onCancel();
			return;
		}
		if (matchesKey(data, "tab") || matchesKey(data, "left") || matchesKey(data, "right")) {
			this.switchTab();
			return;
		}
		if (matchesKey(data, "up")) {
			this.move(-1);
			return;
		}
		if (matchesKey(data, "down")) {
			this.move(1);
			return;
		}
		if (matchesKey(data, "pageUp")) {
			this.move(-this.listSize);
			return;
		}
		if (matchesKey(data, "pageDown")) {
			this.move(this.listSize);
			return;
		}
		if (matchesKey(data, "enter")) {
			this.choose();
			return;
		}
		if (matchesKey(data, "space")) {
			this.favourite();
			return;
		}
		if (matchesKey(data, EFFORT_CYCLE_SHORTCUT)) {
			this.cycle();
			return;
		}
		if (matchesKey(data, OLDER_MODELS_SHORTCUT)) {
			this.toggleOlder();
			return;
		}
		if (matchesKey(data, "backspace") || matchesKey(data, "delete")) {
			this.editFilter(data);
			return;
		}
		const typed = filterChar(parseKey(data));
		if (typed) {
			this.editFilter(data);
		}
	}

	/** Forward an edit key to the filter input; a changed filter resets the selection. */
	private editFilter(data: string): void {
		const before = this.filter.getValue();
		this.filter.handleInput(data);
		if (this.filter.getValue() !== before) {
			this.undo = undefined;
			this.focus(0);
		}
	}

	/**
	 * Choosing a Favourites-tab row applies exactly that entry. An All-tab row
	 * aggregates all entries for the model, so it applies the most recently
	 * stored one (bare when the model is not favourited): the same target the
	 * effort hotkey advances. The chosen row carries the applied entry's id for
	 * the selection log.
	 */
	private choose(): void {
		const row = this.visible()[this.selected];
		if (!row) return;
		if (row.unavailable) {
			this.note = "Unavailable — upgrade this favourite first";
			return;
		}
		this.onChoose(this.resolve(row));
	}

	private incompatible(row: FavouriteModel, target: Model<any>): string | undefined {
		if (row.effort && !thinkingLevels(target).includes(row.effort as ModelThinkingLevel)) return `${target.id} does not support ${row.effort}`;
		if (row.windowTokens !== undefined && !validWindow(row.windowTokens, target.contextWindow)) {
			return `${target.id} ${windowText(row.windowTokens)} exceeds ${windowText(target.contextWindow)}`;
		}
		return undefined;
	}

	private upgrade(scope: "matches" | "row"): void {
		if (this.tab !== "favourites") return;
		const rows = this.visible();
		const selected = rows[this.selected];
		if (!selected) return;
		const undo = scope === "matches" ? this.undo : undefined;
		let focusedId = selected.entryId;
		if (undo) {
			if (!this.edit(undo.apply)) return;
		} else {
			const changes: FavouriteUpgrade[] = [];
			const skipped: string[] = [];
			const available = new Map(catalog(this.ctx).map(model => [modelKey(model), model]));
			for (const row of scope === "row" ? [selected] : rows) {
				const target = this.newer(row);
				if (!target) continue;
				const key = modelKey(target);
				const fresh = available.get(key);
				const reason = fresh ? this.incompatible(row, fresh) : `${target.id} unavailable`;
				if (reason) skipped.push(reason);
				else changes.push({ row, target: key });
			}
			const note = skipped.length ? `Skipped ${skipped.length}: ${skipped[0]}${skipped.length > 1 ? ` (+${skipped.length - 1} more)` : ""}` : undefined;
			if (!changes.length) {
				this.note = note;
				return;
			}
			let batch: UpgradeUndo | undefined;
			if (!this.edit(current => {
				const result = upgradeFavourites(current, changes, scope === "matches");
				batch = { count: changes.length, apply: result.undo };
				if (focusedId !== undefined) focusedId = result.merged.get(focusedId) ?? focusedId;
				return result.state;
			})) return;
			this.undo = batch;
			this.note = note;
		}
		if (!this.visible().some(item => item.entryId === focusedId)) this.filter.setValue("");
		this.selected = Math.max(0, this.visible().findIndex(item => item.entryId === focusedId));
	}

	private windowModel(row: FavouriteModel): Model<any> | undefined {
		const target = row.unavailable ? this.newer(row) : row;
		return target && catalog(this.ctx).find(item => modelKey(item) === modelKey(target));
	}

	private editWindow(): void {
		const row = this.visible()[this.selected];
		if (!row || this.tab !== "favourites") return;
		const model = this.windowModel(row);
		if (!model || !validWindow(model.contextWindow, model.contextWindow)) {
			this.note = "Context limit unavailable — refresh the model catalogue";
			return;
		}
		this.editor = new WindowChoice(this.theme, model.contextWindow, row.windowTokens);
		this.editor.edit();
	}

	private editorAction(action: "submit" | "back" | undefined): void {
		if (!action) return;
		const windowTokens = this.editor!.tokens;
		this.editor = undefined;
		if (action === "back") return;
		const row = this.visible()[this.selected]!;
		const model = this.windowModel(row);
		if (!model || (windowTokens !== undefined && !validWindow(windowTokens, model.contextWindow))) {
			this.note = "Model limits changed — context not saved; reopen the editor";
			return;
		}
		this.edit(current => replaceFavourite(current, row, { windowTokens }));
	}

	private favourite(): void {
		const model = this.visible()[this.selected];
		if (model) this.toggle(model);
	}

	private cycle(): void {
		const row = this.visible()[this.selected];
		if (!row) return;
		const key = modelKey(row);
		const levels = thinkingLevels(row.unavailable ? this.newer(row) : this.models.find(m => modelKey(m) === key));
		// Cycling keeps the entry's id, so the row keeps its sort position and
		// stays distinct from a sibling entry with the same key and effort.
		this.edit(current => this.tab === "favourites"
			? cycleFavouriteEntry(current, currentFavourite(current, row).id, levels)
			: cycleModelEntry(current, key, levels));
	}

	private switchTab(): void {
		this.selectTab(this.tab === "favourites" ? 1 : 0);
	}

	private move(delta: number): void {
		this.focus(moveSelection(this.selected, delta, this.visible().length));
	}

	private activate(action: PickerAction): void {
		switch (action) {
			case "choose":
				this.choose();
				break;
			case "upgrade":
				this.upgrade("row");
				break;
			case "upgrade-matches":
				this.upgrade("matches");
				break;
			case "context":
				this.editWindow();
				break;
			case "favourite":
				this.favourite();
				break;
			case "cycle":
				this.cycle();
				break;
			case "switch":
				this.switchTab();
				break;
			case "page":
				this.move(this.listSize);
				break;
			case "toggle-older":
				this.toggleOlder();
				break;
			case "close":
				this.onCancel();
				break;
		}
	}

	private rowEffort(model: FavouriteModel): ThinkingLevelName | undefined {
		if (model.effort === undefined) return undefined;
		// parsePickerState keeps only known levels, and cycling uses the model's levels.
		if (!isThinkingLevel(model.effort)) throw new Error(`Unknown pinned effort '${model.effort}'`);
		return model.effort;
	}

	/**
	 * Space (or right-click) removes exactly the entry under the cursor in the
	 * Favourites tab. In the All tab it toggles only the bare entry, so
	 * effort-pinned variants of the same model survive; they are removed
	 * from the Favourites tab.
	 */
	private toggle(model: FavouriteModel): void {
		const key = modelKey(model);
		const bare = (state: PickerState) => bareFavourite(state.favourites, key) !== undefined;
		this.edit(current => {
			if (this.tab === "favourites") return { ...current, favourites: removeFavouriteEntry(current.favourites, currentFavourite(current, model).id) };
			// A second picker may have made this same change already. Don't toggle it back.
			if (bare(current) !== bare(this.state)) return current;
			return { ...current, favourites: toggleBareFavourite(current.favourites, key) };
		});
	}
}

interface ThinkingChoice {
	effort: ModelThinkingLevel;
	windowTokens: number | undefined;
}

class ThinkingPicker implements BoxedBody {
	private selected: number;
	private hintHits: Hit[] = [];
	private windowLine = 0;
	private rowStart = 0;
	private firstLevel = 0;
	private continuation: string[] = [];
	private readonly window: WindowChoice;

	constructor(
		private readonly theme: Theme,
		private readonly model: EffortModel,
		private readonly rows: readonly EffortRow[],
		private readonly footer: string,
		private readonly current: ThinkingChoice,
		private readonly terminalRows: () => number,
		private readonly onChoose: (choice: ThinkingChoice | undefined) => void,
	) {
		this.selected = Math.max(0, rows.findIndex(row => row.level === current.effort));
		this.window = new WindowChoice(theme, model.contextWindow, current.windowTokens);
	}

	invalidate(): void {}

	title(width: number): RenderedTitle {
		const title = effortTitle(this.theme, width, this.model);
		this.continuation = title.continuation;
		return title;
	}

	render(width: number): string[] {
		const level = this.rows[this.selected]!.level;
		const before = `${this.current.effort} · ${windowText(this.current.windowTokens)}`;
		const after = `${level} · ${windowText(this.window.preview)}`;
		const change = before === after ? "" : this.theme.fg("muted", "  →  ") + this.theme.bold(after);
		const lines = this.continuation.map(s => bodyLine(s, width));
		const summary = this.theme.fg("muted", pending ? "Queued   " : "Session   ") + before + change;
		lines.push(...wrapTextWithAnsi(summary, Math.max(1, width - MARKER_WIDTH)).map(s => bodyLine(s, width)));
		const controls = this.window.render(width, "Session");
		const hints = this.window.editing ? { lines: [], hits: [] } : actionHints(this.theme, width, [[
			{ key: KEY.upDown, action: "effort", command: "effort" },
			{ key: KEY.leftRight, action: "context", command: "context" },
			{ key: KEY.enter, action: "apply", command: "choose" },
			{ key: KEY.esc, action: "cancel", command: "close" },
		]], MARKER_WIDTH);
		const room = this.terminalRows() - POPUP_FRAME_ROWS - lines.length - controls.length - hints.lines.length;
		const size = Math.max(1, Math.min(this.rows.length, room));
		this.firstLevel = windowStart(this.selected, this.rows.length, size);
		this.rowStart = lines.length;
		for (let index = this.firstLevel; index < this.firstLevel + size; index++) {
			lines.push(effortRow(this.theme, width, this.rows[index]!, index === this.selected));
		}
		const explanation = wrapTextWithAnsi(this.theme.fg("muted", this.footer), Math.max(1, width - MARKER_WIDTH));
		if (room - size >= explanation.length) lines.push(...explanation.map(s => bodyLine(s, width)));
		if (room - size > explanation.length) lines.push(rule(this.theme, width));
		this.windowLine = lines.length;
		lines.push(...controls);
		this.hintHits = hints.hits.map(hit => ({ ...hit, line: hit.line + lines.length }));
		return [...lines, ...hints.lines];
	}

	handleMouse(event: TuiMouseEvent): TuiMouseEventResult | undefined {
		if (event.type !== "click" || event.button !== "left") return undefined;
		if (event.y >= this.windowLine) {
			const hint = hitAt(this.hintHits, event.x, event.y);
			if (!hint) this.editorAction(this.window.click(event.x, event.y - this.windowLine));
			else if (hint.action === "choose") this.choose();
			else if (hint.action === "close") this.onChoose(undefined);
			else if (hint.action === "context") this.window.step(event.x === hint.start ? -1 : 1);
			else this.move(event.x === hint.start ? -1 : 1);
		} else if (!this.window.editing && event.y >= this.rowStart && this.rows[this.firstLevel + event.y - this.rowStart]) {
			this.selected = this.firstLevel + event.y - this.rowStart;
			this.choose();
		}
		return { handled: true };
	}

	handleInput(data: string): void {
		if (this.window.editing) return this.editorAction(this.window.handleInput(data));
		if (matchesKey(data, "escape") || matchesKey(data, "ctrl+c")) this.onChoose(undefined);
		else if (matchesKey(data, "up")) this.move(-1);
		else if (matchesKey(data, "down")) this.move(1);
		else if (matchesKey(data, "left")) this.window.step(-1);
		else if (matchesKey(data, "right")) this.window.step(1);
		else if (matchesKey(data, WINDOW_KEY)) this.window.edit();
		else if (matchesKey(data, "enter")) this.choose();
	}

	private move(delta: number): void {
		this.selected = moveSelection(this.selected, delta, this.rows.length);
	}

	private editorAction(action: "submit" | "back" | undefined): void {
		if (action === "submit") this.choose();
		if (action === "back") this.window.cancel();
	}

	private choose(): void {
		this.onChoose({ effort: this.rows[this.selected]!.level, windowTokens: this.window.tokens });
	}
}

/** The compat flags that change what is sent for a thinking level; each API has its own compat type. */
function effortCompat(model: Model<any>): EffortCompat | undefined {
	const compat = model.compat;
	if (compat === undefined) return undefined;
	return {
		...("forceAdaptiveThinking" in compat ? { forceAdaptiveThinking: compat.forceAdaptiveThinking } : {}),
		...("thinkingFormat" in compat ? { thinkingFormat: compat.thinkingFormat } : {}),
		...("supportsReasoningEffort" in compat ? { supportsReasoningEffort: compat.supportsReasoningEffort } : {}),
		...("supportsThinkingTokenBudget" in compat ? { supportsThinkingTokenBudget: compat.supportsThinkingTokenBudget } : {}),
		...("thinkingTokenBudgetField" in compat ? { thinkingTokenBudgetField: compat.thinkingTokenBudgetField } : {}),
	};
}

/** The model fields the effort picker explains. */
function effortModel(model: Model<any>): EffortModel {
	const compat = effortCompat(model);
	return {
		provider: model.provider,
		id: model.id,
		api: model.api,
		reasoning: model.reasoning,
		contextWindow: model.contextWindow,
		maxTokens: model.maxTokens,
		...(model.thinkingLevelMap === undefined ? {} : { thinkingLevelMap: model.thinkingLevelMap }),
		...(compat === undefined ? {} : { compat }),
	};
}

/** Run a picker dialog, registering its close handle so shortcuts can toggle or switch it. */
async function dialog<T>(
	kind: PickerKind,
	ctx: ExtensionContext,
	width: SizeValue,
	onShortcut: (kind: PickerKind) => void,
	build: (tui: TUI, theme: Theme, done: (value: T | undefined) => void) => Component,
): Promise<T | undefined> {
	let closed = false;
	const chosen = await ctx.ui.custom<T | undefined>((tui, theme, _kb, done) => {
		activePicker = {
			kind,
			close: () => {
				if (closed) return;
				closed = true;
				done(undefined);
			},
		};
		const inner = build(tui, theme, done);
		return {
			invalidate: () => inner.invalidate(),
			render: (atWidth: number) => inner.render(atWidth),
			// Extension shortcuts are dispatched from the editor, which receives no
			// input while a dialog is focused — intercept the chords here.
			handleInput: (data: string) => {
				if (matchesKey(data, MODEL_SHORTCUT)) return onShortcut("model");
				if (matchesKey(data, THINKING_SHORTCUT)) return onShortcut("thinking");
				inner.handleInput?.(data);
			},
			handleMouse: (event: TuiMouseEvent) => inner.handleMouse?.(event),
		};
	}, popup(width));
	if (activePicker?.kind === kind) activePicker = undefined;
	return chosen;
}

/** Use fresh catalogue metadata for both immediate and turn-boundary switches. */
async function applySwitch(pi: ExtensionAPI, ctx: ExtensionContext, choice: PendingSwitch): Promise<void> {
	const label = modelKey(choice.model);
	if (choice.kind === "thinking" && (!ctx.model || modelKey(ctx.model) !== label)) {
		return ctx.ui.notify("Model changed; effort and context not applied", "warning");
	}
	const model = catalog(ctx).find(item => modelKey(item) === label);
	if (!model) return ctx.ui.notify(`${label} is no longer available`, "warning");
	const tokens = choice.windowTokens;
	if (tokens !== undefined && !validWindow(tokens, model.contextWindow)) {
		return ctx.ui.notify(`${label} allows ${windowText(model.contextWindow)} tokens, not ${windowText(tokens)} — switch cancelled`, "warning");
	}
	const effort = choice.effort ?? ctx.thinkingLevel;
	const active = ctx.model;
	const effective = withSessionWindow(model, tokens);
	if (!active || modelKey(active) !== label || sessionWindow(active) !== tokens || active.contextWindow !== effective.contextWindow) {
		if (active && effective.contextWindow < active.contextWindow) {
			const used = ctx.getContextUsage()?.tokens;
			if (used != null && used >= effective.contextWindow) {
				ctx.ui.notify(`Conversation uses ${windowText(used)} tokens; ${windowText(effective.contextWindow)} may require compaction`, "warning");
			}
		}
		if (!await pi.setModel(effective)) return ctx.ui.notify(`No credentials for ${model.provider}`, "error");
	}
	// Pi may restore a configured effort even when only the window changed.
	if (effort !== undefined && thinkingLevels(model).includes(effort)) pi.setThinkingLevel(effort);
	else if (choice.effort !== undefined) ctx.ui.notify(`${label} does not support effort '${choice.effort}'`, "warning");
	requestRender?.();
	ctx.ui.notify(`Model: ${label} • ${pi.getThinkingLevel()} • context ${windowText(effective.contextWindow)}`, "info");
}

async function switchOrQueue(pi: ExtensionAPI, ctx: ExtensionContext, choice: PendingSwitch): Promise<void> {
	if (!ctx.isIdle()) {
		pending = choice;
		const label = [modelKey(choice.model), choice.effort, `context ${windowText(choice.windowTokens)}`].filter(Boolean).join(" • ");
		ctx.ui.notify(`Queued ${label} — applies when the turn finishes`, "info");
		requestRender?.();
		return;
	}
	pending = undefined;
	await applySwitch(pi, ctx, choice);
}

async function openModelPicker(pi: ExtensionAPI, ctx: ExtensionContext): Promise<void> {
	const models = catalog(ctx);
	if (models.length === 0) {
		ctx.ui.notify("No models available", "warning");
		return;
	}
	const path = statePath();
	let state: PickerState;
	try { state = readPickerState(path); }
	catch (error) {
		ctx.ui.notify(`Could not read model picker state: ${error instanceof Error ? error.message : String(error)}`, "error");
		state = { favourites: [], selections: [] };
	}
	const save = (edit: PickerEdit): PickerState => {
		try {
			state = withFileLock(path, () => {
				const next = edit(readPickerState(path));
				writePickerState(path, next);
				return next;
			});
		} catch (error) {
			ctx.ui.notify(`Could not save model picker state: ${error instanceof Error ? error.message : String(error)}`, "error");
		}
		return state;
	};
	const chosen = await dialog<FavouriteModel>("model", ctx, MODEL_WIDTH, (kind) => open(pi, kind), (tui, theme, done) =>
		new Boxed(
			new ModelPicker(
				theme,
				models,
				state,
				ctx,
				save,
				(model) => done(model),
				() => done(undefined),
				() => tui.terminal.rows,
			),
			theme,
		),
	);
	if (!chosen) return;
	save(current => recordSelection(current, chosen.entryId ?? mintEntryId(current.favourites, { key: modelKey(chosen) }), Date.now()));
	await switchOrQueue(pi, ctx, {
		kind: "model",
		model: { provider: chosen.provider, id: chosen.id },
		effort: chosen.effort === undefined ? pending?.effort : chosen.effort as ModelThinkingLevel,
		windowTokens: chosen.windowTokens,
	});
}

async function openThinkingPicker(pi: ExtensionAPI, ctx: ExtensionContext): Promise<void> {
	const target = pending?.model ?? ctx.model;
	const available = target && catalog(ctx).find(item => modelKey(item) === modelKey(target));
	if (!available) return ctx.ui.notify("Select an available model first", "warning");
	const model = effortModel(available);
	const budgets: ThinkingBudgets = pi.getSettings().thinkingBudgets ?? {};
	const rows = effortRows(model, thinkingLevels(available), budgets);
	const footer = effortFooter(thinkingApi(model), model, rows);
	const current = {
		effort: pending?.effort ?? ctx.thinkingLevel ?? "off",
		windowTokens: pending ? pending.windowTokens : ctx.model && sessionWindow(ctx.model),
	};
	const chosen = await dialog<ThinkingChoice>("thinking", ctx, EFFORT_WIDTH, (kind) => open(pi, kind), (tui, theme, done) =>
		new Boxed(new ThinkingPicker(theme, model, rows, footer, current, () => tui.terminal.rows, done), theme),
	);
	if (!chosen) return;
	const destination = pending?.model ?? ctx.model;
	if (!destination || modelKey(destination) !== modelKey(available)) return ctx.ui.notify("Model changed; reopen Effort", "warning");
	await switchOrQueue(pi, ctx, { kind: pending?.kind ?? "thinking", model: { provider: model.provider, id: model.id }, ...chosen });
}

async function withPicker(ctx: ExtensionContext, run: () => Promise<void>): Promise<void> {
	if (ctx.mode !== "tui" || activePicker) return;
	await run();
}

function open(pi: ExtensionAPI, kind: PickerKind): void {
	const ctx = latestCtx;
	if (!ctx || ctx.mode !== "tui") return;
	// The open picker's own shortcut closes it; the other shortcut switches.
	const active = activePicker;
	if (active) {
		active.close();
		if (active.kind === kind) return;
	}
	// Defer so a footer click does not open an overlay inside mouse dispatch.
	queueMicrotask(() => {
		void (kind === "model" ? openModelPicker(pi, ctx) : openThinkingPicker(pi, ctx));
	});
}

export default function (pi: ExtensionAPI): void {
	const remember = (_event: unknown, ctx: ExtensionContext) => {
		latestCtx = ctx;
		requestRender?.();
	};
	pi.on("session_start", (_event, ctx) => {
		latestCtx = ctx;
		if (ctx.mode !== "tui") return;
		ctx.ui.setFooterOptions({ compact: true, showModelSuffix: false });
		ctx.ui.setWidget(
			CONTROLS_WIDGET_KEY,
			(tui, theme) => {
				requestRender = () => tui.requestRender();
				return new ControlsBorder(theme, (kind) => open(pi, kind));
			},
			{ placement: "borderBottomRight" },
		);
	});
	pi.on("model_select", remember);
	pi.on("thinking_level_select", remember);
	const applyPending = async (_event: unknown, ctx: ExtensionContext) => {
		latestCtx = ctx;
		if (!pending) return;
		const choice = pending;
		pending = undefined;
		requestRender?.();
		try { await applySwitch(pi, ctx, choice); }
		catch (error) { ctx.ui.notify(`Could not apply queued switch: ${error instanceof Error ? error.message : String(error)}`, "error"); }
	};
	pi.on("turn_end", applyPending);
	pi.on("agent_settled", applyPending);
	pi.on("session_shutdown", () => {
		pending = undefined;
		activePicker?.close();
		activePicker = undefined;
		latestCtx = undefined;
		requestRender = undefined;
	});

	// Pi shortcuts receive a snapshot. Keep the live event context for the picker and border.
	pi.registerShortcut(MODEL_SHORTCUT, {
		description: "Pick a model or edit favourites",
		handler: () => open(pi, "model"),
	});
	pi.registerShortcut(THINKING_SHORTCUT, {
		description: "Set session effort and context window",
		handler: () => open(pi, "thinking"),
	});
	pi.registerCommand("pick-model", {
		description: "Pick or upgrade favourites, pin effort and context",
		handler: async (_args, ctx) => {
			latestCtx = ctx;
			await withPicker(ctx, () => openModelPicker(pi, ctx));
		},
	});
	pi.registerCommand("pick-thinking", {
		description: "Set session effort and context window",
		handler: async (_args, ctx) => {
			latestCtx = ctx;
			await withPicker(ctx, () => openThinkingPicker(pi, ctx));
		},
	});

	// The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
	providePonyEntry<ExtensionContext>(pi.events, {
		id: "model",
		title: "Model",
		glyph: MODEL_GLYPH,
		order: PONY_ORDER.model,
		actions: [
			{ key: PONY_ENTER, label: "model", command: "pick-model" },
			{ key: "e", label: "effort", command: "pick-thinking" },
		],
		summary: (ctx) => modelOverview(ctx.model, pi.getThinkingLevel()),
	});
}

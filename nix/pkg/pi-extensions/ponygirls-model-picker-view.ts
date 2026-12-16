/**
 * Rendering for the model/effort pickers and the border indicator's compact
 * form. Row drawing and mouse spans use the same terminal-cell measurements.
 */
import { visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import { MARKER_WIDTH, cutText, fit, frameTitle, keyHints, listRow, type KeyHint, type PonySummary, type RenderedTitle, type UiFg, type UiTheme } from "@ponygirls/pi-ui";

import { METER_STEPS, MIN_ANSWER_TOKENS, type EffortModel, type EffortRow, type ThinkingApi, type ThinkingLevelName, type ThinkingWire } from "./ponygirls-model-picker-effort.ts";
import { modelKey, type Hit, type ModelRef } from "./ponygirls-model-picker-state.ts";

const THINKING_COLOR: Readonly<Record<ThinkingLevelName, UiFg>> = {
	off: "thinkingOff",
	minimal: "thinkingMinimal",
	low: "thinkingLow",
	medium: "thinkingMedium",
	high: "thinkingHigh",
	xhigh: "thinkingXhigh",
	max: "thinkingMax",
};

const SHORT_LEVEL: Readonly<Record<ThinkingLevelName, string>> = {
	off: "off",
	minimal: "min",
	low: "low",
	medium: "med",
	high: "high",
	xhigh: "xhi",
	max: "max",
};

export const EFFORT_GLYPH = "◆";
export const FAVOURITE_GLYPH = "★";
const METER_FILLED = "▮";
const METER_EMPTY = "▯";
/** Width of the level-name column: the longest name, "minimal". */
const LEVEL_COLUMN = 7;
const COLUMN_GAP = "  ";
const THOUSAND = 1000;
const MILLION = 1_000_000;
/** Columns before favourite-row text: the selection gutter plus the star cell. */
export const FAVOURITE_CELL_WIDTH = 2;

export function thinkingColor(level: ThinkingLevelName): UiFg {
	return THINKING_COLOR[level];
}

export function shortLevel(level: ThinkingLevelName): string {
	return SHORT_LEVEL[level];
}

/** 500000 → 500k, 1048576 → 1M, 1500000 → 1.5M. */
export function formatTokenCount(tokens: number): string {
	if (tokens >= MILLION) return `${Number((tokens / MILLION).toFixed(1))}M`;
	if (tokens >= THOUSAND) return `${Math.round(tokens / THOUSAND)}k`;
	return String(tokens);
}

/** 16384 → "16 384". */
export function groupDigits(value: number): string {
	return String(value).replace(/\B(?=(\d{3})+(?!\d))/g, " ");
}

/** A clickable hint on a picker's hint lines; a click runs `command`. */
export interface ActionHint<A extends string> extends KeyHint {
	command: A;
}

/**
 * Hint lines in the kit's key-hint style, one or more lines per group, shifted
 * right by `indent` columns. Hits carry the line index within the returned
 * lines; callers offset them by where the lines land.
 */
export function actionHints<A extends string>(
	theme: UiTheme,
	width: number,
	groups: readonly (readonly ActionHint<A>[])[],
	indent: number,
): { lines: string[]; hits: Hit[] } {
	const lines: string[] = [];
	const hits: Hit[] = [];
	for (const group of groups) {
		const rendered = keyHints(theme, Math.max(1, width - indent), group);
		rendered.lines.forEach((line, index) => {
			const lineIndex = lines.length;
			lines.push(" ".repeat(indent) + line);
			for (const span of rendered.spans[index] ?? []) {
				hits.push({ line: lineIndex, start: indent + span.start, end: indent + span.end, action: group[span.index]!.command });
			}
		});
	}
	return { lines, hits };
}

/** Indent a non-row body line so it lines up with list-row text. */
export function bodyLine(text: string, width: number): string {
	return fit(" ".repeat(MARKER_WIDTH) + text, width);
}

export interface ModelRowView {
	favourite: boolean;
	label: string;
	effort?: ThinkingLevelName;
	context: string;
	upgrade?: string;
	unavailable?: boolean;
}

const MODEL_INSET = MARKER_WIDTH + FAVOURITE_CELL_WIDTH;
const WIDE_MODEL_ROW = 72;

export function modelColumns(width: number, contextWidth: number, upgrades: boolean) {
	const wide = width >= WIDE_MODEL_ROW;
	const gap = wide ? COLUMN_GAP : " ";
	const effort = LEVEL_COLUMN + (wide ? 2 : 0);
	const context = Math.max(contextWidth, wide ? 8 : 4);
	const target = wide && upgrades ? 9 : 0;
	const name = Math.max(1, width - MODEL_INSET - effort - context - target - 2 * gap.length);
	return { width, name, gap, effort, context, target, wide };
}

type ModelColumns = ReturnType<typeof modelColumns>;

export function modelHeader(theme: UiTheme, c: ModelColumns): string {
	const labels = fit("Model", c.name) + c.gap + fit("Effort", c.effort) + c.gap + fit(c.wide ? "Context" : "Ctx", c.context);
	return " ".repeat(MODEL_INSET) + theme.fg("muted", labels + (c.target ? " Upgrade" : ""));
}

export function modelRow(theme: UiTheme, c: ModelColumns, row: ModelRowView, selected: boolean): { lines: string[]; hits: Hit[] } {
	const star = row.favourite ? theme.fg("warning", FAVOURITE_GLYPH) : " ";
	const meter = row.effort && c.wide ? theme.fg(thinkingColor(row.effort), EFFORT_GLYPH) + " " : "";
	const effort = meter + theme.fg(row.effort ? "text" : "muted", row.effort ?? "keep");
	const context = theme.fg(row.context === "Auto" ? "muted" : "text", row.context);
	const names = wrapTextWithAnsi(theme.fg("text", row.label), c.name);
	const hits: Hit[] = [];
	const contextStart = MODEL_INSET + c.name + c.effort + 2 * c.gap.length;
	const settings = c.gap + fit(effort, c.effort) + c.gap + fit(context, c.context);
	if (row.favourite) hits.push({ line: 0, start: contextStart, end: contextStart + visibleWidth(context), action: "context" });
	let target = "";
	if (row.upgrade) {
		const label = theme.fg("warning", `↑ ${row.upgrade}`);
		let start = contextStart + c.context + 1;
		let line = 0;
		if (c.target > visibleWidth(label)) target = " " + label;
		else {
			line = names.length - 1;
			if (visibleWidth(names[line]!) + 2 + visibleWidth(label) > c.name) line = names.push("") - 1;
			if (names[line]) names[line] += COLUMN_GAP;
			start = MODEL_INSET + visibleWidth(names[line]!);
			names[line] += label;
		}
		hits.push({ line, start, end: start + visibleWidth(label), action: "upgrade" });
	}
	if (row.unavailable) names.push(theme.fg("warning", "unavailable"));
	const lines = names.map((name, i) => listRow(theme, c.width,
		i === 0 ? `${star} ${fit(name, c.name)}${settings}${target}` : " ".repeat(FAVOURITE_CELL_WIDTH) + name, selected));
	return { lines, hits };
}

export function effortTitle(theme: UiTheme, width: number, model: EffortModel): RenderedTitle & { continuation: string[] } {
	const title = "Effort & context";
	const meta = modelKey(model);
	const full = frameTitle(theme, width, { title, meta }, "box");
	if (full.line.includes(meta)) return { ...full, continuation: [] };
	const continuation = wrapTextWithAnsi(theme.fg("text", meta), Math.max(1, width - 2 - MARKER_WIDTH));
	return { ...frameTitle(theme, width, { title }, "box"), continuation };
}

function meter(theme: UiTheme, steps: number, level: ThinkingLevelName, selected: boolean): string {
	const filled = METER_FILLED.repeat(steps);
	const empty = METER_EMPTY.repeat(METER_STEPS - steps);
	return (filled ? theme.fg(thinkingColor(level), filled) : "") + (empty ? theme.fg(selected ? "muted" : "dim", empty) : "");
}

/** The sent value as [left detail, right-aligned amount]. */
function wireText(theme: UiTheme, wire: ThinkingWire): [string, string] {
	switch (wire.kind) {
		case "off":
			return [theme.fg("muted", "thinking off"), ""];
		case "enabled":
			return [theme.fg("muted", "thinking enabled"), ""];
		case "effort":
			return [`${theme.fg("muted", "effort ")}${theme.fg("text", wire.value)}`, ""];
		case "budget":
			return [theme.fg("muted", "budget"), `${theme.fg("text", groupDigits(wire.tokens))}${theme.fg("muted", " tok")}`];
		case "adaptive":
			return [`${theme.fg("muted", "adaptive · ")}${theme.fg("text", wire.effort)}`, ""];
		case "google-level":
			return [`${theme.fg("muted", "level ")}${theme.fg("text", wire.level)}`, ""];
		case "dynamic":
			return [theme.fg("muted", "dynamic"), ""];
		case "unmodelled":
			return ["", ""];
	}
}

/** Effort row content for `width` columns of row content (after the selection gutter). */
export function effortRowContent(theme: UiTheme, width: number, row: EffortRow, selected: boolean): string {
	const [detail, amount] = wireText(theme, row.wire);
	const alias = row.sameAs === undefined ? "" : theme.fg("muted", ` · same as ${row.sameAs}`);
	const left = `${meter(theme, row.meter, row.level, selected)}${COLUMN_GAP}${fit(theme.fg("text", row.level), LEVEL_COLUMN)}${COLUMN_GAP}${detail}${alias}`;
	if (!amount) return left;
	const amountWidth = visibleWidth(amount);
	return `${fit(left, Math.max(0, width - amountWidth))}${amount}`;
}

/** Columns kept free after a right-aligned budget, matching the gutter's breathing room. */
const RIGHT_MARGIN = 1;

export function effortRow(theme: UiTheme, width: number, row: EffortRow, selected: boolean): string {
	return listRow(theme, width, effortRowContent(theme, width - MARKER_WIDTH - RIGHT_MARGIN, row, selected), selected);
}

/** Which kind of API applies and the limit it implies, plain text. */
export function effortFooter(api: ThinkingApi, model: EffortModel, rows: readonly EffortRow[]): string {
	const out = formatTokenCount(model.maxTokens);
	const custom = rows.some((row) => row.wire.kind === "budget" && row.wire.custom) ? " · custom budgets from settings" : "";
	switch (api.kind) {
		case "effort-only":
			return `Thinking shares the ${out} output; no separate cap.`;
		case "toggle":
			return "thinking on/off: the API does not receive an effort level";
		case "budget":
			return `budget API (${api.field}): answer keeps ≥ ${groupDigits(MIN_ANSWER_TOKENS)} of the ${out} output${custom}`;
		case "adaptive":
			return "adaptive thinking: the model sizes its own thinking";
		case "google-budget":
			return rows.some((row) => row.wire.kind === "dynamic")
				? `Gemini thinking budget: dynamic, the model sizes its own thinking${custom}`
				: `Gemini thinking budget per level${custom}`;
		case "google-level":
			return "Gemini thinking level: no thinking-token cap";
		case "no-reasoning":
			return "no reasoning support: thinking is always off";
		case "unmodelled":
			return `${api.api}: what is sent per level is not shown`;
	}
}

export interface CompactControls {
	modelId: string;
	level: ThinkingLevelName;
	queuedModelId?: string;
	queuedLevel?: ThinkingLevelName;
}

/**
 * The border indicator's short form: `<model id> · ◆ <level>`, with the level
 * abbreviated when the full name does not fit. A queued dimension shows
 * `current → queued` with the queued value on the pending background. Hits
 * map the model part to "model" and the effort part to "thinking".
 */
export function compactControls(theme: UiTheme, width: number, controls: CompactControls): { line: string; hits: Hit[] } {
	const full = composeCompact(theme, controls, (level) => level);
	if (full.width <= width) return { line: full.line, hits: full.hits };
	const short = composeCompact(theme, controls, shortLevel);
	return { line: short.line, hits: short.hits };
}

function composeCompact(
	theme: UiTheme,
	controls: CompactControls,
	levelName: (level: ThinkingLevelName) => string,
): { line: string; width: number; hits: Hit[] } {
	const arrow = " → ";
	const modelPlain = controls.queuedModelId === undefined ? controls.modelId : `${controls.modelId}${arrow}${controls.queuedModelId}`;
	const modelStyled =
		controls.queuedModelId === undefined
			? theme.fg("text", controls.modelId)
			: `${theme.fg("text", controls.modelId)}${theme.fg("dim", arrow)}${theme.bg("toolPendingBg", controls.queuedModelId)}`;
	const separator = " · ";
	const current = `${EFFORT_GLYPH} ${levelName(controls.level)}`;
	const effortPlain = controls.queuedLevel === undefined ? current : `${current}${arrow}${levelName(controls.queuedLevel)}`;
	const currentStyled = `${theme.fg(thinkingColor(controls.level), EFFORT_GLYPH)} ${theme.fg("accent", levelName(controls.level))}`;
	const effortStyled =
		controls.queuedLevel === undefined
			? currentStyled
			: `${currentStyled}${theme.fg("dim", arrow)}${theme.bg("toolPendingBg", levelName(controls.queuedLevel))}`;
	const modelEnd = visibleWidth(modelPlain);
	const effortStart = modelEnd + visibleWidth(separator);
	const end = effortStart + visibleWidth(effortPlain);
	return {
		line: `${modelStyled}${theme.fg("dim", separator)}${effortStyled}`,
		width: end,
		hits: [
			{ line: 0, start: 0, end: modelEnd, action: "model" },
			{ line: 0, start: effortStart, end, action: "thinking" },
		],
	};
}

/** A session's model as the /pony overview reads it: its identity, and the API that tells Pi's stand-in from a model. */
export interface SessionModel extends ModelRef {
	api: string;
}

/** Until a model is selected, a Pi session holds a stand-in whose provider, id and API all read this (pi-agent-core's default model). */
const UNSELECTED = "unknown";
const MODEL_FACT = "Model";
/** Longest model name the /pony overview shows; a longer one is cut. */
const OVERVIEW_NAME_LIMIT = 80;

/**
 * The /pony overview's line for the pickers: the model and the effort in force, the two values of the border
 * indicator. A session without a model cannot answer, which is for the user to settle.
 */
export function modelOverview(model: SessionModel | undefined, level: ThinkingLevelName): PonySummary {
	if (model === undefined || (model.provider === UNSELECTED && model.id === UNSELECTED && model.api === UNSELECTED)) {
		return {
			state: { text: "no model", state: "attention" },
			facts: [[{ label: MODEL_FACT, value: [{ text: "none selected", state: "attention" }, { text: "/pick-model selects one" }] }]],
		};
	}
	return {
		state: { text: `${cutText(model.id, OVERVIEW_NAME_LIMIT)} · ${level}`, state: "settled" },
		facts: [[
			{ label: MODEL_FACT, value: [{ text: cutText(modelKey(model), OVERVIEW_NAME_LIMIT) }] },
			{ label: "Effort", value: [{ text: level }] },
		]],
	};
}

import { Input, decodePrintableKey, matchesKey, visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import { KEY, MARKER_WIDTH, ctrlKey, type UiTheme } from "@ponygirls/pi-ui";
import { parseTokenAmount, tokenAmountText } from "./ponygirls-compaction/src/values.ts";
import { validWindow } from "./model-window.ts";
import { hitAt, type Hit } from "./ponygirls-model-picker-state.ts";
import { actionHints, bodyLine } from "./ponygirls-model-picker-view.ts";

const PRESETS = [128_000, 256_000, 512_000];
export const WINDOW_KEY = "ctrl+w";
export const WINDOW_HINT = ctrlKey("w");
export const windowText = (tokens: number | undefined): string => tokens === undefined ? "Auto" : tokenAmountText(tokens);

type EditorAction = "submit" | "back";

/** A draft, never the active model. The same editor pins a favourite or submits a session choice. */
export class WindowChoice {
	private readonly presets: (number | undefined)[];
	private input?: Input;
	private replace = false;
	private error?: string;
	private hits: Hit[] = [];

	constructor(private readonly theme: UiTheme, readonly maximum: number, public tokens: number | undefined) {
		this.presets = [...PRESETS.filter(n => n < maximum), undefined];
	}

	get editing(): boolean { return this.input !== undefined; }

	edit(): void {
		this.input = new Input({ prompt: "" });
		this.input.focused = true;
		this.set(this.tokens);
	}

	cancel(): void {
		this.input = undefined;
		this.error = undefined;
	}

	private set(value: number | undefined): void {
		if (this.input) {
			this.input.setValue(windowText(value));
			this.replace = true;
			this.error = undefined;
		} else this.tokens = value;
	}

	private parse(): number | undefined {
		if (!this.input) return this.tokens;
		const text = this.input.getValue().trim();
		if (/^auto$/i.test(text)) return undefined;
		const n = parseTokenAmount(text);
		if (!validWindow(n, this.maximum)) throw new RangeError();
		return n;
	}

	get preview(): number | undefined {
		try { return this.parse(); } catch { return this.tokens; }
	}

	private submit(): EditorAction | undefined {
		try { this.tokens = this.parse(); }
		catch {
			this.error = `Enter 1–${this.maximum} tokens or Auto`;
			this.replace = true;
			return undefined;
		}
		return "submit";
	}

	step(direction: -1 | 1): void {
		const current = this.preview;
		const index = this.presets.indexOf(current);
		if (index >= 0) {
			this.set(this.presets[(index + direction + this.presets.length) % this.presets.length]);
		} else {
			const above = this.presets.findIndex(value => value === undefined || value > current!);
			this.set(this.presets[direction > 0 ? above : above - 1]);
		}
	}

	handleInput(data: string): EditorAction | undefined {
		if (!this.input) return;
		if (matchesKey(data, "escape") || matchesKey(data, "ctrl+c")) return "back";
		if (matchesKey(data, "enter")) return this.submit();
		if (matchesKey(data, "left") || matchesKey(data, "right")) {
			this.step(matchesKey(data, "left") ? -1 : 1);
			return;
		}
		const printable = decodePrintableKey(data) !== undefined || /^[\x20-\x7e]$/.test(data);
		if (this.replace && (printable || data.startsWith("\x1b[200~"))) this.input.setValue("");
		this.replace = false;
		this.error = undefined;
		this.input.handleInput(data);
	}

	click(x: number, y: number): EditorAction | undefined {
		const hit = hitAt(this.hits, x, y);
		if (!hit) return;
		if (hit.action === "submit") return this.submit();
		if (hit.action === "back") return "back";
		if (hit.action === "edit") this.edit();
		else this.set(this.presets[Number(hit.action)]);
	}

	render(width: number, scope: "Favourite" | "Session"): string[] {
		const theme = this.theme;
		const lines: string[] = [];
		this.hits = [];
		if (this.input) {
			const label = theme.bold(`${scope} context`) + "   ";
			const max = theme.fg("muted", `  max ${windowText(this.maximum)} tokens`);
			const available = width - MARKER_WIDTH - visibleWidth(label);
			const inline = available >= visibleWidth(max) + windowText(this.maximum).length + 1;
			const field = this.input.render(Math.max(1, inline ? available - visibleWidth(max) : available))[0]!;
			lines.push(bodyLine(label + field + (inline ? max : ""), width));
			if (!inline) lines.push(bodyLine(max, width));
		}
		if (this.error) lines.push(...wrapTextWithAnsi(theme.fg("warning", this.error), Math.max(1, width - MARKER_WIDTH)).map(s => bodyLine(s, width)));
		else {
			let line = this.input ? `${KEY.leftRight} ${theme.fg("muted", "presets")}` : theme.bold("Context");
			const add = (action: string, value: string) => {
				if (visibleWidth(line) + visibleWidth(value) + 2 + MARKER_WIDTH > width) {
					lines.push(bodyLine(line, width));
					line = "";
				}
				if (line) line += "  ";
				const start = MARKER_WIDTH + visibleWidth(line);
				this.hits.push({ action, line: lines.length, start, end: start + visibleWidth(value) });
				line += value;
			};
			const current = this.preview;
			this.presets.forEach((value, index) => {
				const label = value === undefined ? `Auto (${windowText(this.maximum)})` : windowText(value);
				add(String(index), value === current ? theme.bg("selectedBg", theme.bold(`[${label}]`)) : theme.fg("muted", label));
			});
			if (!this.input) add("edit", `${WINDOW_HINT} ${theme.fg("muted", "edit")}`);
			lines.push(bodyLine(line, width));
		}
		if (this.input) {
			const hints = actionHints(theme, width, [[
				{ key: KEY.enter, action: scope === "Favourite" ? "save favourite" : "apply both", command: "submit" },
				{ key: KEY.esc, action: "back", command: "back" },
			]], MARKER_WIDTH);
			this.hits.push(...hints.hits.map(hit => ({ ...hit, line: hit.line + lines.length })));
			const units = theme.fg("muted", "type tokens, k or M");
			const last = hints.lines.length - 1;
			if (visibleWidth(hints.lines[last]! + units) + 2 <= width) hints.lines[last] += `  ${units}`;
			else hints.lines.push(bodyLine(units, width));
			lines.push(...hints.lines);
		}
		return lines;
	}
}

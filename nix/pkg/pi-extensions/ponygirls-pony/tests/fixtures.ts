/** Entries, a pane over them and a terminal for it: what the pane tests share. */
import type { TestContext } from "node:test";
import { PLAIN_THEME, PONY_ENTER, PONY_ORDER, type PonyAction, type PonyEntry, type PonySummary, type UiTheme } from "@ponygirls/pi-ui";
import { PonyPane, REFRESH_MS } from "../src/pane.ts";

export const ESC = "\x1b";
export const ENTER = "\r";
export const UP = "\x1b[A";
export const DOWN = "\x1b[B";
export const TAB = "\t";
/** Styling sequences; pi-tui resets the style where it cuts a line. */
const SGR = /\x1b\[[0-9;]*m/g;

/** What the test entries are read with: the summaries by entry id, changed by a test to change what an entry reports. */
export interface Board {
  summaries: Record<string, PonySummary | Error>;
}

export function entry(id: string, title: string, glyph: string, order: number, actions: readonly PonyAction[]): PonyEntry<Board> {
  return {
    id, title, glyph, order, actions,
    summary: (board) => {
      const summary = board.summaries[id];
      if (summary === undefined) throw new Error(`no summary for ${id}`);
      if (summary instanceof Error) throw summary;
      return summary;
    },
  };
}

const open = (label: string, command: string): PonyAction => ({ key: PONY_ENTER, label, command });
const settings = (command: string): PonyAction => ({ key: "s", label: "settings", command: `${command} settings` });

/** Two entries of the first group, two of the second, one of the third. */
export const ENTRIES: readonly PonyEntry<Board>[] = [
  entry("agents", "Agents", "👥", PONY_ORDER.agents, [open("agents", "agents")]),
  entry("inbox", "Inbox", "📥", PONY_ORDER.inbox, [open("inbox", "inbox"), settings("inbox")]),
  entry("cuckoo", "Cuckoo", "🐦", PONY_ORDER.cuckoo, [open("reports", "cuckoo"), settings("cuckoo"), { key: "h", label: "history", command: "cuckoo history" }, { key: "?", label: "questions", command: "cuckoo questions" }]),
  entry("context-archive", "Context archive", "🗃️", PONY_ORDER.archive, [open("status", "context-archive"), settings("context-archive")]),
  entry("fast", "Fast mode", "⚡", PONY_ORDER.fast, [open("status", "fast"), settings("fast")]),
];

export function board(): Board {
  return { summaries: {
    agents: { state: { text: "2 running · 1 asks you", state: "attention" }, facts: [[
      { label: "Running", value: [{ text: "builder 12m", state: "running" }, { text: "reviewer-2 3m", state: "running" }] },
      { label: "Asks you", value: [{ text: "scout: Which branch should the fix target?", state: "attention" }] },
    ]] },
    inbox: { state: { text: "nothing pending", state: "settled" }, facts: [[{ label: "Automation", value: [{ text: "on", state: "ok" }, { text: "global default" }] }]] },
    cuckoo: { state: { text: "on · 3 objectives", state: "ok" }, facts: [[{ label: "Record", value: [{ text: "3 objectives" }, { text: "2 rules" }] }]] },
    "context-archive": { state: { text: "on · global default", state: "ok" }, facts: [[{ label: "State", value: [{ text: "on (global default)", state: "ok" }, { text: "nothing archived on this branch yet" }] }]] },
    fast: { state: { text: "off · global", state: "settled" }, facts: [] },
  } };
}

export interface Screen {
  pane: PonyPane<Board>;
  board: Board;
  /** The actions the pane ran, in order. */
  ran: PonyAction[];
  /** What the next `run` answers: null for a command that was sent. */
  refusal: { text: string | null };
  renders(): number;
  closed(): number;
  rows: { count: number };
  /** The frame as text: without styling and trailing blanks. */
  draw(width: number): string[];
  press(...keys: string[]): void;
}

export interface ScreenOptions {
  entries: readonly PonyEntry<Board>[];
  rows: number;
  theme: UiTheme;
}

export const DEFAULTS: ScreenOptions = { entries: ENTRIES, rows: 60, theme: PLAIN_THEME };

/** A pane over `options.entries` whose reading runs on the test's clock. */
export function screen(t: TestContext, options: ScreenOptions): Screen {
  t.mock.timers.enable({ apis: ["setInterval"] });
  const state = board();
  const ran: PonyAction[] = [];
  const refusal: { text: string | null } = { text: null };
  const rows = { count: options.rows };
  let renders = 0;
  let closed = 0;
  const pane = new PonyPane<Board>({
    entries: options.entries,
    context: state,
    theme: options.theme,
    keys: { matches: (data, action) => action === "tui.select.cancel" && data === ESC },
    rows: () => rows.count,
    requestRender: () => { renders += 1; },
    close: () => { closed += 1; },
    run: (action) => { ran.push(action); return refusal.text; },
    refreshEveryMs: REFRESH_MS,
  });
  t.after(() => { pane.dispose(); });
  return {
    pane, board: state, ran, refusal, rows,
    renders: () => renders,
    closed: () => closed,
    draw: (width) => pane.render(width).map((line) => line.replace(SGR, "").trimEnd()),
    press: (...keys) => { for (const key of keys) pane.handleInput(key); },
  };
}

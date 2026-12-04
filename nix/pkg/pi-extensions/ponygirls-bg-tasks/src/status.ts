/**
 * Border badge for background tasks: a compact indicator shown when any
 * task is unfinished. Published through ctx.ui.setWidget under BG_STATUS_KEY
 * as a borderBottomLeft badge on the editor's border, in the look every
 * border badge shares (styling is applied when the badge is drawn).
 */
import { formatCount, type BorderBadge, type Fact, type FactsState, type PonySummary } from "@ponygirls/pi-ui";
import { shownState } from "./present.ts";
import { isFinalized, type TaskRecord } from "./protocol.ts";
import { shorten } from "./terminal-text.ts";
import { elapsed } from "./tool.ts";

/** Border widget key for the bottom-left badge. */
export const BG_STATUS_KEY = "bg";

/** Unfinished tasks (state == "running", any phase). */
export function countRunning(tasks: readonly TaskRecord[]): number {
  let running = 0;
  for (const task of tasks) {
    if (!isFinalized(task)) running += 1;
  }
  return running;
}

/** Identity glyph of the badge. */
export const BADGE_GLYPH = "🛠️";

/** The badge: the number of running tasks; null when nothing runs (badge cleared). */
export function bgBadge(tasks: readonly TaskRecord[]): BorderBadge | null {
  const running = countRunning(tasks);
  if (running === 0) return null;
  const count = String(running);
  return { glyph: BADGE_GLYPH, state: "running", label: count, compact: count };
}

/** What the session holds for the /pony overview. */
export interface BgOverviewSource {
  /** The records of the last status refresh, newest first: the list the badge is published from. */
  tasks: readonly TaskRecord[];
  /** The status-backend error of the current outage, or null while the backend is reachable. */
  statusError: string | null;
  /** False in a session without a file, where background tasks are off. */
  sessionSaved: boolean;
}

/**
 * A status-backend outage on the overview's row, in the words of the notice the model gets. Not "status
 * unavailable": the overview says that of an entry it could not read at all.
 */
const OUTAGE_TEXT = "backend unreachable";
/** Unfinished tasks the overview's widget names; its row counts them all. */
const OVERVIEW_RUNNING_TASKS = 3;
/** Longest label or error text given to the overview; a longer one is cut and ends in `…`. */
const OVERVIEW_TEXT_CHARS = 80;

/**
 * The row and the widget of the /pony overview. The state is the badge's (running while a task is
 * unfinished) and the transcript notices' (attention during a status-backend outage, off without a
 * session file); a failed task changes no state, as on the badge.
 */
export function bgOverview(source: BgOverviewSource, now: number): PonySummary {
  if (!source.sessionSaved) {
    return {
      state: { text: "off · session not saved", state: "settled" },
      facts: [[{ label: "State", value: [{ text: "off" }, { text: "this session is not saved (--no-session)" }] }]],
    };
  }
  const unfinished = source.tasks.filter((task) => !isFinalized(task));
  const finished = source.tasks.length - unfinished.length;
  const failed = source.tasks.filter((task) => shownState(task) === "failed").length;
  const facts: Fact[] = [];
  if (source.statusError !== null) {
    facts.push({ label: "State", value: [{ text: OUTAGE_TEXT, state: "attention" }, { text: shorten(source.statusError, OVERVIEW_TEXT_CHARS) }] });
  }
  if (unfinished.length > 0) {
    const named = unfinished.slice(0, OVERVIEW_RUNNING_TASKS);
    facts.push({ label: "Running", value: named.map((task) => ({ text: `${shorten(task.label, OVERVIEW_TEXT_CHARS)} ${elapsed(task, now)}` })) });
  }
  if (finished > 0) {
    // The label says finished; the session's tasks are the list the count is of.
    const total = { text: `${formatCount(finished)} this session` };
    facts.push({ label: "Finished", value: failed > 0 ? [total, { text: `${formatCount(failed)} failed`, state: "error" }] : [total] });
  }
  if (facts.length === 0) facts.push({ label: "State", value: [{ text: "no tasks" }, { text: "the model starts them with bg_task" }] });
  const state: FactsState = source.statusError !== null ? { text: OUTAGE_TEXT, state: "attention" }
    : unfinished.length > 0 ? { text: `${formatCount(unfinished.length)} running`, state: "running" }
    : finished > 0 ? { text: `${formatCount(finished)} finished`, state: "settled" }
    : { text: "no tasks", state: "settled" };
  return { state, facts: [facts] };
}

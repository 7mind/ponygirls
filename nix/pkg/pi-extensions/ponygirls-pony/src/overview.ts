/**
 * What the /pony overview knows: what each collected entry reports now, what
 * the title counts, and the text for a session without a terminal UI. An entry
 * whose summary throws or is malformed gets a failed row of its own; nothing
 * of one entry reaches another.
 */
import { checkPonySummary, type PonyAction, type PonyEntry, type PonySummary, type UiState } from "@ponygirls/pi-ui";

export interface OverviewRow<Context> {
  readonly entry: PonyEntry<Context>;
  /** The entry's summary, or the failure in its place. */
  readonly summary: PonySummary;
}

export const FAILED_STATE = "status unavailable";
export const EMPTY_TEXT = "No loaded extension offers an entry. Extensions listed in settings.json appear here after /reload.";
const NO_MESSAGE = "no message";

const ASYNCHRONOUS = "summary returned a promise: it must be synchronous";

/**
 * What was thrown, as a text. Foreign code throws anything: a value without a text form, an Error whose
 * message is no text or cannot be read. Reading it must not throw in its turn.
 */
function thrownText(thrown: unknown): string {
  try {
    const text: unknown = thrown instanceof Error ? thrown.message : thrown === undefined || thrown === null ? "" : String(thrown);
    return typeof text === "string" ? text : "";
  } catch {
    return "";
  }
}

function failure(thrown: unknown): PonySummary {
  const because = (text: string): PonySummary => checkPonySummary({
    state: { text: FAILED_STATE, state: "error" },
    facts: [[{ label: "Error", value: [{ text, state: "error" }] }]],
  });
  const reported = because(thrownText(thrown));
  // A message with nothing displayable in it leaves no fact.
  return reported.facts.flat().length === 0 ? because(NO_MESSAGE) : reported;
}

function readSummary<Context>(entry: PonyEntry<Context>, context: Context): PonySummary {
  try {
    const returned: unknown = entry.summary(context);
    if (returned instanceof Promise) {
      // Nobody else holds this promise: left alone, its rejection would end the process.
      returned.catch(() => {});
      throw new Error(ASYNCHRONOUS);
    }
    return checkPonySummary(returned);
  } catch (thrown) {
    return failure(thrown);
  }
}

/**
 * What the row's keys and hints do now: the actions its summary carries, else the entry's own. A summary that
 * could not be read carries none, so a failed row keeps the entry's.
 */
export function rowActions<Context>(row: OverviewRow<Context>): readonly PonyAction[] {
  return row.summary.actions === undefined ? row.entry.actions : row.summary.actions;
}

/** What every entry reports now. Never throws: an entry that cannot be read is a failed row. */
export function readRows<Context>(entries: readonly PonyEntry<Context>[], context: Context): OverviewRow<Context>[] {
  return entries.map((entry) => ({ entry, summary: readSummary(entry, context) }));
}

/** The states the title counts, worst first, each with its wording for one and for several. */
const COUNTED: readonly { state: UiState; one: string; several: string }[] = [
  { state: "error", one: "failing", several: "failing" },
  { state: "attention", one: "needs you", several: "need you" },
  { state: "running", one: "working", several: "working" },
];

export interface StateCount {
  readonly text: string;
  readonly state: UiState;
}

/** What is not quiet, worst first: `1 failing`, `2 need you`, `3 working`. Empty when everything is quiet. */
export function stateCounts<Context>(rows: readonly OverviewRow<Context>[]): StateCount[] {
  const counts: StateCount[] = [];
  for (const { state, one, several } of COUNTED) {
    const count = rows.filter((row) => row.summary.state.state === state).length;
    if (count > 0) counts.push({ text: `${count} ${count === 1 ? one : several}`, state });
  }
  return counts;
}

/** One line per entry, name and state: the overview where there is no terminal UI. */
export function overviewText<Context>(rows: readonly OverviewRow<Context>[]): string {
  return rows.length === 0 ? EMPTY_TEXT : rows.map((row) => `${row.entry.title}: ${row.summary.state.text}`).join("\n");
}

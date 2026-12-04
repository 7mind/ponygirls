/**
 * What the /pony overview knows: what each collected entry reports now, what
 * the title counts, and the text for a session without a terminal UI. An entry
 * whose summary throws or is malformed gets a failed row of its own; nothing
 * of one entry reaches another.
 */
import { checkPonySummary, type PonyEntry, type PonySummary, type UiState } from "@ponygirls/pi-ui";

export interface OverviewRow<Context> {
  readonly entry: PonyEntry<Context>;
  /** The entry's summary, or the failure in its place. */
  readonly summary: PonySummary;
}

export const FAILED_STATE = "status unavailable";
export const EMPTY_TEXT = "No loaded extension offers an entry. Extensions listed in settings.json appear here after /reload.";
const NO_MESSAGE = "no message";

function failure(error: unknown): PonySummary {
  const because = (text: string): PonySummary => checkPonySummary({
    state: { text: FAILED_STATE, state: "error" },
    facts: [[{ label: "Error", value: [{ text, state: "error" }] }]],
  });
  const reported = because(error instanceof Error ? error.message : String(error));
  // A message with nothing displayable in it leaves no fact.
  return reported.facts.flat().length === 0 ? because(NO_MESSAGE) : reported;
}

export function readRows<Context>(entries: readonly PonyEntry<Context>[], context: Context): OverviewRow<Context>[] {
  return entries.map((entry) => {
    try { return { entry, summary: checkPonySummary(entry.summary(context)) }; } catch (error) { return { entry, summary: failure(error) }; }
  });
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

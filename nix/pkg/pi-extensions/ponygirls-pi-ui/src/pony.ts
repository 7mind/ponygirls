/**
 * The contract between the `/pony` overview and the extensions it lists.
 *
 * The overview asks on pi's event bus and an extension that is loaded answers
 * with its entry. Neither side imports the other: without the overview nothing
 * is ever asked, and an extension that is not loaded is not listed.
 *
 * - The request is emitted synchronously. A listener registers its entry before
 *   its first `await`.
 * - An entry the overview cannot use is refused with an Error thrown into the
 *   listener, which pi reports as an error of the extension that offered it.
 * - `summary` is read again about once a second while the overview is open. It
 *   reports what the extension already holds: it starts nothing, waits for
 *   nothing and reads no large file. One that throws marks its own row as
 *   failed and leaves the entry's actions usable.
 * - A summary may carry the actions that apply now. They take the place of the
 *   entry's own actions for as long as that summary stands.
 * - An action is one of the extension's own slash commands. The overview sends
 *   it as typed input, so it runs with pi's command context, also during a turn.
 * - Every entry is one listener on one channel of pi's bus, a Node EventEmitter.
 *   From the eleventh on Node issues its listener-leak warning once. pi's
 *   command-line program silences process warnings; a program that embeds the
 *   SDK with more than ten such extensions sees that one line.
 */
import type { Fact, FactGroup, FactSegment, FactsState } from "./facts-view.ts";
import type { UiState } from "./theme.ts";

export const PONY_CHANNEL = "ponygirls-pony:entries-v1";

/** The `key` of the action that enter runs: the entry's main pane. */
export const PONY_ENTER = "enter";

/** Entries whose orders share the same multiple of this are shown as one group. */
export const PONY_GROUP_SPAN = 100;

/**
 * Places in the overview: first what works for the user and what waits for the
 * user, then what shapes the session, then reference panes. A fixed place per
 * entry, whatever the order in which the extensions load.
 */
export const PONY_ORDER = {
  goal: 110,
  agents: 120,
  verifyReview: 125,
  tasks: 130,
  inbox: 140,
  reins: 145,
  blabber: 150,
  cuckoo: 210,
  historian: 220,
  chronicle: 225,
  compaction: 230,
  archive: 240,
  contextJunkie: 245,
  promptCache: 246,
  codegraph: 250,
  quotas: 310,
  usage: 320,
  performance: 330,
  tools: 340,
  model: 350,
  fast: 360,
  search: 370,
} as const;

export interface PonyAction {
  /** `PONY_ENTER`, or the one character that runs the action: a lower-case letter, a digit or `?`. `q` closes the overview. */
  readonly key: string;
  /** What the key does, as the hint line names it: `status`, `settings`, `journal`. */
  readonly label: string;
  /** The slash command line without its slash: `compaction settings`. */
  readonly command: string;
}

/** What an entry shows now: the state on its row and the facts of its widget. A segment without text is not drawn. */
export interface PonySummary {
  readonly state: FactsState;
  readonly facts: readonly FactGroup[];
  /** The actions that apply now, in place of the entry's own; keys are unique. Absent: the entry's own apply. */
  readonly actions?: readonly PonyAction[];
}

/** `Context` is what the overview reads summaries with: pi's `ExtensionContext`. */
export interface PonyEntry<Context> {
  /** Stable name of the entry: lower-case letters, digits and dashes. */
  readonly id: string;
  /** The row's name, without "status". */
  readonly title: string;
  /** Identity glyph, the one of the extension's border badge where it has one. */
  readonly glyph: string;
  /** Place in the overview, from `PONY_ORDER`. */
  readonly order: number;
  /** Keys are unique within the entry. */
  readonly actions: readonly PonyAction[];
  summary(context: Context): PonySummary;
}

/** What travels on `PONY_CHANNEL`. */
export interface PonyRequest {
  register(entry: unknown): void;
}

/** The part of pi's event bus an extension answers on. */
export interface PonyListeningBus {
  on(channel: string, handler: (data: unknown) => void): () => void;
}

/** The part of pi's event bus the overview asks on. */
export interface PonyEmittingBus {
  emit(channel: string, data: unknown): void;
}

/** Longest text of a title, label, state or fact segment; the rest is cut. */
const TEXT_LIMIT = 2000;
const CONTROL_CHARACTERS = /[\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g;
const ENTRY_ID = /^[a-z][a-z0-9-]*$/;
const ACTION_KEY = /^[a-z0-9?]$/;
/** Keys the overview keeps for itself. */
const RESERVED_KEYS: ReadonlySet<string> = new Set(["q"]);
const KNOWN_STATES: Readonly<Record<UiState, true>> = { ok: true, running: true, attention: true, error: true, settled: true };

/** A text as it is drawn: control characters become blanks, so no text can move the cursor or restyle the pane. */
function drawn(value: unknown, what: string): string {
  if (typeof value !== "string") throw new Error(`${what} is not a string`);
  return value.replace(CONTROL_CHARACTERS, " ").trim().slice(0, TEXT_LIMIT);
}

/** A text the overview cannot do without: a name, a label, a state. */
function line(value: unknown, what: string): string {
  const text = drawn(value, what);
  if (text === "") throw new Error(`${what} is empty`);
  return text;
}

function record(value: unknown, what: string): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`${what} is not an object`);
  return value as Record<string, unknown>;
}

/** A list without holes: `map` and `flatMap` skip an empty slot, so a hole would pass as a list of fewer items. */
function list(value: unknown, what: string): readonly unknown[] {
  if (!Array.isArray(value)) throw new Error(`${what} is not a list`);
  for (let index = 0; index < value.length; index += 1) {
    if (!Object.hasOwn(value, index)) throw new Error(`${what}[${index}] is missing`);
  }
  return value;
}

function uiState(value: unknown, what: string): UiState {
  if (typeof value !== "string" || !Object.hasOwn(KNOWN_STATES, value)) throw new Error(`${what} is not a state`);
  return value as UiState;
}

function action(value: unknown, what: string): PonyAction {
  const offered = record(value, what);
  const key = offered.key;
  if (typeof key !== "string" || (key !== PONY_ENTER && (!ACTION_KEY.test(key) || RESERVED_KEYS.has(key)))) {
    throw new Error(`${what}.key is neither "${PONY_ENTER}" nor a free lower-case letter, digit or "?"`);
  }
  const command = line(offered.command, `${what}.command`);
  if (command.startsWith("/")) throw new Error(`${what}.command names the command without its slash`);
  return { key, label: line(offered.label, `${what}.label`), command };
}

/** The actions of `owner`, which holds them as `what`; no two share a key. */
function actions(value: unknown, what: string, owner: string): PonyAction[] {
  const checked = list(value, what).map((item, index) => action(item, `${what}[${index}]`));
  const keys = new Set(checked.map((item) => item.key));
  if (keys.size !== checked.length) throw new Error(`${owner}: two actions share a key`);
  return checked;
}

/**
 * The entry as the overview uses it, or an Error that names what is wrong
 * with it. The result is a copy: later changes to the offered object, other
 * than what `summary` returns, do not reach the overview.
 */
export function checkPonyEntry<Context>(value: unknown): PonyEntry<Context> {
  const offered = record(value, "Pony entry");
  if (typeof offered.id !== "string" || !ENTRY_ID.test(offered.id)) throw new Error("Pony entry id is not lower-case letters, digits and dashes");
  const what = `Pony entry "${offered.id}"`;
  if (typeof offered.order !== "number" || !Number.isFinite(offered.order)) throw new Error(`${what}: order is not a number`);
  const summary = offered.summary;
  if (typeof summary !== "function") throw new Error(`${what}: summary is not a function`);
  return {
    id: offered.id,
    title: line(offered.title, `${what}: title`),
    glyph: line(offered.glyph, `${what}: glyph`),
    order: offered.order,
    actions: actions(offered.actions, `${what}: actions`, what),
    // Called on the offered object, which may keep its state in `this`.
    summary: (context) => summary.call(offered, context) as PonySummary,
  };
}

/** Null for a segment with nothing to draw: text an extension passes on (a question, an objective) may be blank. */
function segment(value: unknown, what: string): FactSegment | null {
  const offered = record(value, what);
  const text = drawn(offered.text, `${what}.text`);
  const state = offered.state === undefined ? null : uiState(offered.state, `${what}.state`);
  if (text === "") return null;
  return state === null ? { text } : { text, state };
}

/** Null for a fact whose every segment has nothing to draw. */
function fact(value: unknown, what: string): Fact | null {
  const offered = record(value, what);
  const label = line(offered.label, `${what}.label`);
  const segments = list(offered.value, `${what}.value`).flatMap((item, index) => {
    const checked = segment(item, `${what}.value[${index}]`);
    return checked === null ? [] : [checked];
  });
  return segments.length === 0 ? null : { label, value: segments };
}

/**
 * What `summary` returned, as the overview draws it, or an Error that names what is wrong with it. A segment
 * that is blank is left out, and so is a fact left without segments. The result has `actions` only when the
 * summary carried them.
 */
export function checkPonySummary(value: unknown): PonySummary {
  const offered = record(value, "summary");
  const state = record(offered.state, "summary.state");
  return {
    state: { text: line(state.text, "summary.state.text"), state: uiState(state.state, "summary.state.state") },
    facts: list(offered.facts, "summary.facts").map((group, groupIndex) =>
      list(group, `summary.facts[${groupIndex}]`).flatMap((item, index) => {
        const checked = fact(item, `summary.facts[${groupIndex}][${index}]`);
        return checked === null ? [] : [checked];
      })),
    ...(offered.actions === undefined ? {} : { actions: actions(offered.actions, "summary.actions", "summary") }),
  };
}

/**
 * Answer the overview's requests with `entry` for as long as the extension
 * runtime lives: pi drops the subscription on reload and session replacement.
 * Returns the unsubscribe function.
 */
export function providePonyEntry<Context>(bus: PonyListeningBus, entry: PonyEntry<Context>): () => void {
  return bus.on(PONY_CHANNEL, (data) => {
    const request = data as Partial<PonyRequest> | null;
    if (typeof request !== "object" || request === null || typeof request.register !== "function") {
      throw new Error(`Malformed request on ${PONY_CHANNEL}`);
    }
    request.register(entry);
  });
}

/** The entries of the extensions that are loaded now, in overview order. */
export function collectPonyEntries<Context>(bus: PonyEmittingBus): PonyEntry<Context>[] {
  const entries = new Map<string, PonyEntry<Context>>();
  let open = true;
  const request: PonyRequest = {
    register: (offered) => {
      if (!open) throw new Error(`A pony entry is registered synchronously by the listener on ${PONY_CHANNEL}`);
      const entry = checkPonyEntry<Context>(offered);
      if (entries.has(entry.id)) throw new Error(`Pony entry "${entry.id}" is registered twice`);
      entries.set(entry.id, entry);
    },
  };
  bus.emit(PONY_CHANNEL, request);
  open = false;
  return [...entries.values()].sort((first, second) => first.order - second.order || (first.id < second.id ? -1 : 1));
}

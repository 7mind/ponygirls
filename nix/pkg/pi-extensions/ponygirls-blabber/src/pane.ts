/**
 * The status pane of `/blabber` in the terminal interface (design section
 * 10.2, mockup group 12): the session's own state first, then the roster and
 * the recent messages of the room. It is interface only: it reads what the
 * extension holds and the snapshot its feed read, and draws it; nothing it
 * shows reaches a provider request, the transcript or the session journal.
 *
 * Everything that comes from other participants (handles, kinds, display
 * names, descriptions, the topic, message text, an agent's self-report) is
 * shown only after the extension's terminal sanitising, one line per item,
 * measured in terminal columns. Narrowing drops the kind column first and
 * shortens message text with `…`; the handle and the state stay whole.
 */
import { Key, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import {
  formatAgo, frameTitle, HINT, KEY, keyHints, listRow, MARKER_WIDTH, PanelLayout, stateColor, type KeyHint, type PanelParts, type UiState, type UiTheme,
} from "@ponygirls/pi-ui";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { NICK_PATTERN } from "./commands.ts";
import { safeAccount, safeHandle, safeRoom, sanitizeLine, UNKNOWN } from "./framing.ts";
import { agentParts } from "./identity.ts";
import { WAKE_BUDGET, type WakeMode } from "./policy.ts";
import type { PollFailure } from "./poller.ts";
import type { AcceptMode, HoldCause } from "./state.ts";
import { failureText } from "./status.ts";
import { ACTIVITY_TEXT } from "./tool.ts";
import { clock } from "./transcript.ts";

/** Participants shown at once; a longer roster scrolls. */
export const PANE_ROSTER_ROWS = 12;
/** The newest messages the pane reads and shows. */
export const RECENT_MESSAGES = 5;
/** Below this width the kind column is dropped and each fact of the session takes a line of its own. */
export const NARROW_COLUMNS = 80;
const HANDLE_COLUMN_MAX = 40;
const KIND_COLUMN = 10;
/** The handle column gives way until the state has at least this many columns. */
const MIN_STATE_COLUMNS = 16;
const FROM_COLUMN_MAX = 40;
/** Message text narrower than this, `…` included, says nothing: it is dropped instead. */
const MIN_TEXT_COLUMNS = 10;
const TIME_COLUMN = 5;
const COLUMN_GAP = "  ";
/** Where the lines of a selected participant's identification start, and the width of their labels. */
const DETAIL_INDENT = MARKER_WIDTH + 4;
const DETAIL_LABEL = 8;
/** The text of a message under its header line in a narrow pane. */
const NARROW_TEXT_INDENT = MARKER_WIDTH + TIME_COLUMN + COLUMN_GAP.length;
const TOPIC_SHOWN_CHARS = 200;
const ABOUT_SHOWN_CHARS = 200;
const NAME_SHOWN_CHARS = 64;
const TEXT_SHOWN_CHARS = 500;
const SEPARATOR = " · ";
const GUTTER = " ".repeat(MARKER_WIDTH);
const TITLE = "Blabber";
const NOT_REPORTED = "not reported";

/** What one read of the pane's feed returned. */
export interface PaneData {
  room: string;
  roster: RosterResult;
  history: HistoryResult;
  /** Epoch milliseconds of the read. */
  readAt: number;
}

/** How the session's polling is doing, as the pane names it. */
export type PaneLink =
  | { kind: "connected" }
  | { kind: "connecting" }
  /** An outage: `retryAt` of the next attempt, `lastContact` of the last answer of the server (epoch milliseconds). */
  | { kind: "offline"; retryAt: number; lastContact: number | null }
  | { kind: "stopped"; failure: PollFailure };

/** An enabled session. */
export interface PaneRoomModel {
  kind: "room";
  room: string;
  /** This session's handle once an attach confirmed it, otherwise its nick. */
  self: string;
  /** The handle by which the roster and the messages name this session; null before an attach confirmed it. */
  selfHandle: string | null;
  link: PaneLink;
  wake: WakeMode;
  accept: AcceptMode;
  budget: number;
  /** What holds the session; null when nothing does. */
  hold: HoldCause | null;
  /** Messages delivered while idle without waking the session since the last run started. */
  waiting: number;
  /** What this session reports to the room now. */
  activity: Activity;
  data: PaneData | null;
  /** The last read failed: what is shown is from `data.readAt`. */
  stale: boolean;
}

export type PaneModel =
  | { kind: "unconfigured"; defaultsPath: string }
  | { kind: "invalid-settings"; code: string; detail: string; defaultsPath: string }
  | { kind: "off" }
  | PaneRoomModel;

/** What the user can do from the pane; each runs the command of the same name. */
export type PaneAction = "wake" | "accept" | "disable";

/** The pane's own state: which participant is selected, whether its identification is open, the first row shown. */
export interface PaneSelection {
  selected: string | null;
  details: boolean;
  top: number;
}

export const NO_SELECTION: PaneSelection = Object.freeze({ selected: null, details: false, top: 0 });

/** The rendered pane and the body line of the selected participant, if one is shown. */
export interface RenderedPane extends PanelParts {
  selectedLine: number | null;
}

const WAKE_WORDS: Readonly<Record<Exclude<WakeMode, "off">, string>> = {
  dm: "wake: direct messages",
  all: "wake: room and direct messages",
};
/** The words of the extension's tool texts and of the dashboard. */
const WAKE_OFF = "waking by chat is off";
const ACCEPT_WORDS: Readonly<Record<AcceptMode, string>> = { room: "room", own: "own account only" };
const SHORT_ACTIVITY: Readonly<Record<Activity, string>> = { ...ACTIVITY_TEXT, [Activity.Idle]: "idle, wakes on direct" };

// ---- small pieces ---------------------------------------------------------------------------

function pad(text: string, width: number): string {
  return text + " ".repeat(Math.max(0, width - visibleWidth(text)));
}

/** Own text wrapped to the pane, each line after the gutter and `indent` more columns. */
function paragraph(text: string, width: number, indent = 0): string[] {
  const lead = " ".repeat(MARKER_WIDTH + indent);
  return wrapTextWithAnsi(text, Math.max(1, width - lead.length)).map((line) => `${lead}${line}`);
}

/** Where the explanation under a state line starts, past the gutter. */
const EXPLANATION_INDENT = 2;

/** Words wrapped greedily into lines of at most `width` columns; a word wider than that stands alone. */
function wrapWords(text: string, width: number): string[] {
  const lines: string[] = [];
  let line = "";
  for (const word of text.split(" ")) {
    if (line !== "" && visibleWidth(line) + 1 + visibleWidth(word) > width) {
      lines.push(line);
      line = word;
    } else line = line === "" ? word : `${line} ${word}`;
  }
  lines.push(line);
  return lines;
}

/** `14:05` in local time. */
export function localClock(epochMs: number): string {
  const time = new Date(epochMs);
  return `${String(time.getHours()).padStart(2, "0")}:${String(time.getMinutes()).padStart(2, "0")}`;
}

/** `8s`, `2m14s`, `1h05m`: the time left until an instant, not below zero. */
export function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.ceil(ms / 1000));
  if (seconds < 60) return `${seconds}s`;
  if (seconds < 3600) {
    const rest = seconds % 60;
    return `${Math.floor(seconds / 60)}m${rest === 0 ? "" : `${String(rest).padStart(2, "0")}s`}`;
  }
  const minutes = Math.floor((seconds % 3600) / 60);
  return `${Math.floor(seconds / 3600)}h${minutes === 0 ? "" : `${String(minutes).padStart(2, "0")}m`}`;
}

/** `away 2h`, `away 1h 7m`, `away`: how long ago an agent or a person was last seen. */
function awayWords(lastSeenAt: string | undefined, now: number): string {
  if (lastSeenAt === undefined) return "away";
  const seen = Date.parse(lastSeenAt);
  if (!Number.isFinite(seen)) return "away";
  return `away ${formatAgo(seen, now).replace(/ ago$/, "")}`;
}

// ---- the roster -----------------------------------------------------------------------------

/** One participant as the pane shows it; every text in it is safe for the terminal. */
interface RosterRow {
  handle: string;
  kind: string;
  glyph: string;
  state: string;
  color: UiState;
  self: boolean;
  /** The identification under the row when it is selected: a label and a value. */
  details: readonly { label: string; value: string; note?: string }[];
  /** Agents only: the identification is the session's own report. */
  selfReported: boolean;
}

function rosterRow(participant: Participant, model: PaneRoomModel, now: number): RosterRow {
  const handle = safeHandle(participant.handle);
  const self = model.selfHandle !== null && participant.handle === model.selfHandle;
  const person = participant.kind === ParticipantKind.Human;
  const about = sanitizeLine(participant.about, ABOUT_SHOWN_CHARS);
  const agent = participant.agent === undefined ? null : agentParts(participant.agent);
  let state: string;
  let color: UiState;
  let glyph = participant.presence === Presence.Online ? "●" : "○";
  if (self && model.link.kind === "stopped") {
    [glyph, state, color] = ["×", "stopped polling", "error"];
  } else if (participant.presence === Presence.Left) {
    [state, color] = ["left", "settled"];
  } else if (participant.presence === Presence.Away) {
    [state, color] = [awayWords(participant.lastSeenAt, now), "settled"];
  } else if (person) {
    [state, color] = ["has the room open", "ok"];
  } else {
    // This session's own row says what it reports now, not what the roster read last.
    const activity = self ? model.activity : participant.activity;
    state = SHORT_ACTIVITY[activity];
    color = activityColor(activity, self);
  }
  const accepts = `accepts: ${ACCEPT_WORDS[participant.accept === Accept.Own ? "own" : "room"]}`;
  let details: RosterRow["details"];
  if (person) {
    const name = sanitizeLine(participant.displayName, NAME_SHOWN_CHARS);
    details = [{ label: "name", value: name === "" ? NOT_REPORTED : name }, ...(about === "" ? [] : [{ label: "about", value: about }])];
  } else {
    const reported = agent === null || agent.model === null ? NOT_REPORTED : agent.model;
    const effort = agent === null || agent.effort === null ? "" : `${SEPARATOR}effort ${agent.effort}`;
    details = [
      { label: "host", value: agent === null || agent.location === null ? NOT_REPORTED : agent.location },
      { label: "model", value: `${reported}${effort}` },
      { label: "session", value: agent === null ? UNKNOWN : agent.session },
      about === "" ? { label: "accepts", value: ACCEPT_WORDS[participant.accept === Accept.Own ? "own" : "room"] } : { label: "about", value: about, note: accepts },
    ];
  }
  return {
    handle, kind: person ? "person" : agent === null ? UNKNOWN : agent.harness, glyph, state, color, self, details, selfReported: !person,
  };
}

/** Busy is running; what needs a user is attention (a spent budget only for this session: its user restores it); the rest is quiet. */
function activityColor(activity: Activity, self: boolean): UiState {
  switch (activity) {
    case Activity.Busy: return "running";
    case Activity.Idle: return "ok";
    case Activity.IdleHeld:
    case Activity.BlockedOnUser: return "attention";
    case Activity.IdleBudgetSpent: return self ? "attention" : "settled";
    case Activity.IdleNoWake:
    case Activity.Unknown: return "settled";
  }
}

interface Columns {
  narrow: boolean;
  handle: number;
  kind: number;
  /** The column the state starts in, after the gutter. */
  state: number;
}

function columnsFor(rows: readonly RosterRow[], width: number): Columns {
  const narrow = width < NARROW_COLUMNS;
  const kind = narrow ? 0 : KIND_COLUMN;
  const widest = Math.max(0, ...rows.map((row) => visibleWidth(row.handle)));
  // Glyph and space before the handle.
  const lead = 2;
  const handle = Math.max(1, Math.min(HANDLE_COLUMN_MAX, widest + 2, width - MARKER_WIDTH - lead - kind - MIN_STATE_COLUMNS));
  return { narrow, handle, kind, state: lead + handle + kind };
}

/** The lines of one participant, after the gutter: the handle whole, the state wrapped under its own column. */
function rowLines(theme: UiTheme, row: RosterRow, columns: Columns, width: number, selected: boolean): string[] {
  const color = stateColor(row.color);
  const lead = `${theme.fg(color, row.glyph)} `;
  const handle = selected ? theme.bold(row.handle) : theme.fg("text", row.handle);
  const kind = columns.narrow ? "" : theme.fg("muted", pad(row.kind, columns.kind));
  const stateWidth = Math.max(1, width - MARKER_WIDTH - columns.state);
  const stateText = row.self && columns.narrow ? `${row.state} (you)` : row.state;
  const states = wrapWords(stateText, stateWidth).map((part) => theme.fg(color, part));
  const tail = row.self && !columns.narrow ? theme.fg("muted", "   (this session)") : "";
  const indent = " ".repeat(columns.state);
  const lines: string[] = [];
  if (visibleWidth(row.handle) + 1 > columns.handle) {
    // A handle wider than its column keeps a line of its own; nothing is cut from it.
    lines.push(`${lead}${handle}`);
    lines.push(`${" ".repeat(2 + columns.handle)}${kind}${states[0]}`);
  } else {
    lines.push(`${lead}${pad(handle, columns.handle)}${kind}${states[0]}`);
  }
  for (const more of states.slice(1)) lines.push(`${indent}${more}`);
  if (tail !== "") {
    const last = lines.length - 1;
    if (visibleWidth(lines[last]!) + visibleWidth(tail) <= width - MARKER_WIDTH) lines[last] += tail;
    else lines.push(`${indent}${tail.trimStart()}`);
  }
  return lines;
}

function detailLines(theme: UiTheme, row: RosterRow, width: number): string[] {
  const indent = " ".repeat(DETAIL_INDENT);
  const lines = row.selfReported ? [`${indent}${theme.fg("warning", "self-reported, not verified by the server")}`] : [];
  for (const detail of row.details) {
    const note = detail.note === undefined ? "" : theme.fg("muted", `${SEPARATOR}${detail.note}`);
    lines.push(truncateToWidth(`${indent}${theme.fg("dim", pad(detail.label, DETAIL_LABEL))}${theme.fg("text", detail.value)}${note}`, width, "…"));
  }
  return lines;
}

/** The first participant shown so that `selected` is in the window. */
function windowTop(rows: readonly RosterRow[], selection: PaneSelection): number {
  const last = Math.max(0, rows.length - PANE_ROSTER_ROWS);
  let top = Math.max(0, Math.min(selection.top, last));
  const index = selection.selected === null ? -1 : rows.findIndex((row) => row.handle === selection.selected);
  if (index >= 0 && index < top) top = index;
  if (index >= top + PANE_ROSTER_ROWS) top = index - PANE_ROSTER_ROWS + 1;
  return top;
}

// ---- the recent messages --------------------------------------------------------------------

interface RecentItem {
  time: string;
  from: string;
  text: string;
}

/** `you`, `room`, `you +1`, `bob/reviewer +1`. */
function recipients(message: Message, self: string | null): string {
  if (message.to.length === 0) return "room";
  const names = message.to.map((handle) => (self !== null && handle === self ? "you" : safeHandle(handle)));
  const ordered = names.includes("you") ? ["you", ...names.filter((name) => name !== "you")] : names;
  return ordered.length === 1 ? ordered[0]! : `${ordered[0]} +${ordered.length - 1}`;
}

const EVENT_WORDS: Readonly<Record<SystemEvent, string>> = {
  [SystemEvent.Topic]: "set the topic",
  [SystemEvent.Archived]: "archived the room",
  [SystemEvent.Unarchived]: "reopened the room",
};

function recentItem(message: Message, self: string | null): RecentItem {
  const time = clock(message.createdAt);
  const body = sanitizeLine(message.body, TEXT_SHOWN_CHARS);
  if (message.kind === MessageKind.System) {
    const cause = message.sender === undefined ? `account ${safeAccount(message.actor)}` : safeHandle(message.sender);
    const event = message.event === undefined ? "changed the room" : EVENT_WORDS[message.event];
    return { time, from: "system", text: message.event === SystemEvent.Topic ? `${cause} ${event}: ${body}` : `${cause} ${event}` };
  }
  const sender = message.sender === undefined ? UNKNOWN : self !== null && message.sender === self ? "you" : safeHandle(message.sender);
  return { time, from: `${sender} → ${recipients(message, self)}`, text: body };
}

function recentLines(theme: UiTheme, items: readonly RecentItem[], width: number): string[] {
  const lines = [`${GUTTER}${theme.bold("Recent")}`];
  if (items.length === 0) return [...lines, `${GUTTER}${theme.fg("muted", "No messages yet.")}`];
  const narrow = width < NARROW_COLUMNS;
  const fromWidth = Math.min(FROM_COLUMN_MAX, Math.max(...items.map((item) => visibleWidth(item.from))) + COLUMN_GAP.length);
  const text = (value: string, columns: number): string | null =>
    value === "" || columns < Math.min(MIN_TEXT_COLUMNS, visibleWidth(value)) ? null : theme.fg("text", truncateToWidth(value, columns, "…"));
  for (const item of items) {
    const head = `${GUTTER}${theme.fg("muted", pad(item.time, TIME_COLUMN))}${COLUMN_GAP}`;
    if (narrow) {
      lines.push(truncateToWidth(`${head}${theme.fg("text", item.from)}`, width, "…"));
      const shown = text(item.text, width - NARROW_TEXT_INDENT);
      if (shown !== null) lines.push(`${" ".repeat(NARROW_TEXT_INDENT)}${shown}`);
      continue;
    }
    const from = visibleWidth(item.from) + COLUMN_GAP.length > fromWidth ? `${item.from}${COLUMN_GAP}` : pad(item.from, fromWidth);
    const left = `${head}${theme.fg("text", from)}`;
    const shown = text(item.text, width - visibleWidth(left));
    lines.push(truncateToWidth(shown === null ? left.trimEnd() : `${left}${shown}`, width, "…"));
  }
  return lines;
}

// ---- the session's own lines ----------------------------------------------------------------

/** `you are … · wake: … · … · accepts: …`, or one fact per line when that does not fit. */
function youLines(theme: UiTheme, model: PaneRoomModel, width: number): string[] {
  const dim = theme.fg("dim", SEPARATOR);
  const who = `${theme.fg("text", "you are ")}${theme.bold(theme.fg("text", safeHandleOrNick(model.self)))}`;
  const wake = model.wake === "off" ? [theme.fg("text", WAKE_OFF)]
    : model.hold !== null || model.budget === 0 ? [theme.fg("text", WAKE_WORDS[model.wake])]
    : [theme.fg("text", WAKE_WORDS[model.wake]), theme.fg("muted", `${model.budget} of ${WAKE_BUDGET} wake-ups left`)];
  const accepts = theme.fg("text", `accepts: ${ACCEPT_WORDS[model.accept]}`);
  const one = `${GUTTER}${[who, ...wake, accepts].join(dim)}`;
  if (visibleWidth(one) <= width) return [one];
  return [`${GUTTER}${who}`, `${GUTTER}${wake.join(dim)}`, `${GUTTER}${accepts}`].map((line) => truncateToWidth(line, width, "…"));
}

/** The session's handle comes from the server, its nick from the journal: both are shown only as far as they match. */
function safeHandleOrNick(self: string): string {
  return self.includes("/") ? safeHandle(self) : NICK_PATTERN.test(self) ? self : UNKNOWN;
}

/** What holds the session, what its outage or its stop is: each in the words of the confirmed mockup. */
function stateLines(theme: UiTheme, model: PaneRoomModel, width: number, now: number): string[] {
  const lines: string[] = [];
  if (model.hold !== null) {
    const what = model.hold === "abort" ? "held after an abort" : "held after a restart";
    const why = model.hold === "abort" ? ": nothing wakes this session" : " (no proof of a clean stop): nothing wakes this session";
    lines.push(...paragraph(`${theme.fg("warning", what)}${theme.fg("text", why)}`, width));
    lines.push(...paragraph(theme.fg("muted", "only a prompt here lifts it; messages from the chat room wait"), width, EXPLANATION_INDENT));
  } else if (model.budget === 0 && model.wake !== "off") {
    const waiting = model.waiting === 0 ? "" : `: ${model.waiting === 1 ? "1 message waits" : `${model.waiting} messages wait`} for a wake-up`;
    lines.push(...paragraph(`${theme.fg("warning", "wake budget spent")}${theme.fg("text", waiting)}`, width));
    lines.push(...paragraph(theme.fg("muted", "restored by your next prompt here or by your message in the chat room"), width, EXPLANATION_INDENT));
  }
  const link = model.link;
  if (link.kind === "offline") {
    const contact = link.lastContact === null ? "" : `${SEPARATOR}last contact ${localClock(link.lastContact)} (${formatAgo(link.lastContact, now)})`;
    const retry = link.retryAt <= now ? "retrying now" : `retrying in ${formatDuration(link.retryAt - now)}`;
    lines.push(...paragraph(`${theme.fg("error", "server unreachable")}${theme.fg("muted", `${SEPARATOR}${retry}${contact}`)}`, width));
  } else if (link.kind === "stopped") {
    const room = safeRoom(model.room);
    const again = `${theme.bold(`/blabber enable ${room}`)}${theme.fg("text", " tries again.")}`;
    if (link.failure.code === "forbidden") {
      lines.push(...paragraph(`${theme.fg("error", "Polling stopped")}${theme.fg("text", `: this session was removed from ${room}, or the room was archived; the server does not say which. `)}${again}`, width));
    } else {
      // The failure is one sanitised line of the server's or the client's; it is shortened, not wrapped.
      lines.push(truncateToWidth(`${GUTTER}${theme.fg("error", "Polling stopped")}${theme.fg("text", ` (${failureText(link.failure)})`)}`, width, "…"));
      lines.push(...paragraph(again, width));
    }
  }
  return lines;
}

// ---- the whole pane -------------------------------------------------------------------------

const CLOSE_ONLY: readonly KeyHint[] = [HINT.close];

function hintsFor(model: PaneRoomModel, rows: number, selection: PaneSelection, width: number): KeyHint[] {
  const narrow = width < NARROW_COLUMNS;
  const select = HINT.select;
  const details: KeyHint = { key: KEY.enter, action: selection.details ? "hide details" : "details" };
  const scroll: KeyHint[] = rows > PANE_ROSTER_ROWS ? [{ key: KEY.page, action: "scroll" }] : [];
  const wake: KeyHint = { key: "w", action: narrow ? "wake" : "wake mode" };
  const accept: KeyHint = { key: "a", action: narrow ? "accept" : "accept mode" };
  const disable: KeyHint = { key: "d", action: "disable" };
  if (model.link.kind === "stopped") return [HINT.close, ...(rows > 0 ? [select] : []), ...(selection.selected === null ? [] : [details]), ...scroll];
  if (selection.selected !== null) return [HINT.close, select, details, ...scroll, wake, accept];
  if (scroll.length > 0) return [HINT.close, select, ...scroll, wake, accept, disable];
  if (narrow) return [HINT.close, wake, accept, disable];
  return [HINT.close, wake, accept, disable, ...(rows > 0 ? [select, details] : [])];
}

/** The participants of the snapshot, when it is of the session's room. */
export function rosterRows(model: PaneRoomModel, now: number): RosterRow[] {
  const data = model.data;
  if (data === null || data.room !== model.room) return [];
  return data.roster.participants.map((participant) => rosterRow(participant, model, now));
}

function titleOf(theme: UiTheme, width: number, right: string, state: UiState, meta: string | undefined): string {
  return frameTitle(theme, width, { title: TITLE, ...(meta === undefined ? {} : { meta }), right: theme.fg(stateColor(state), right) }, "none").line;
}

/** The pane as lines for `width` columns at `now`. */
export function renderPane(theme: UiTheme, width: number, now: number, model: PaneModel, selection: PaneSelection): RenderedPane {
  const w = Math.max(1, Math.floor(width));
  const footer = (hints: readonly KeyHint[]): string[] => ["", ...keyHints(theme, w, hints).lines];
  switch (model.kind) {
    case "off":
      return {
        header: [titleOf(theme, w, "off", "settled", undefined)],
        body: paragraph(`${theme.fg("text", "Blabber is off in this session. ")}${theme.bold("/blabber enable <room>")}${theme.fg("text", " joins a room.")}`, w),
        footer: footer(CLOSE_ONLY), selectedLine: null,
      };
    case "unconfigured":
      return {
        header: [titleOf(theme, w, "not configured", "attention", undefined)],
        body: [
          ...paragraph(`${theme.fg("text", "Blabber is not configured. Put ")}${theme.bold("endpoint")}${theme.fg("text", " and ")}${theme.bold("tokenFile")}`
            + `${theme.fg("text", " into ")}${theme.bold(model.defaultsPath)}${theme.fg("text", ".")}`, w),
          ...paragraph(theme.fg("muted", "A token is issued in the dashboard: Account → Access tokens."), w),
        ],
        footer: footer(CLOSE_ONLY), selectedLine: null,
      };
    case "invalid-settings":
      return {
        header: [titleOf(theme, w, "settings invalid", "error", undefined)],
        body: paragraph(theme.fg("text", `The connection settings are invalid (${model.code}: ${model.detail}). Fix ${model.defaultsPath} or the BLABBER_* variables.`), w),
        footer: footer(CLOSE_ONLY), selectedLine: null,
      };
    case "room":
      return renderRoom(theme, w, now, model, selection, footer);
  }
}

function renderRoom(theme: UiTheme, width: number, now: number, model: PaneRoomModel, selection: PaneSelection, footer: (hints: readonly KeyHint[]) => string[]): RenderedPane {
  const data = model.data !== null && model.data.room === model.room ? model.data : null;
  const narrow = width < NARROW_COLUMNS;
  const topic = data === null ? "" : sanitizeLine(data.roster.room.topic, TOPIC_SHOWN_CHARS);
  const room = safeRoom(model.room);
  const meta = narrow || topic === "" ? room : `${room}${SEPARATOR}${topic}`;
  const right: Record<PaneLink["kind"], [string, UiState]> = {
    connected: ["connected", "ok"], connecting: ["connecting", "running"], offline: ["offline", "error"], stopped: ["stopped", "error"],
  };
  const [label, state] = right[model.link.kind];
  const body = [...youLines(theme, model, width), ...stateLines(theme, model, width, now)];
  const rows = rosterRows(model, now);
  let selectedLine: number | null = null;
  if (data !== null) {
    body.push("");
    const columns = columnsFor(rows, width);
    const heading = `${pad(theme.bold("Roster"), 2 + columns.handle)}${columns.narrow ? "" : theme.fg("dim", pad("kind", columns.kind))}${theme.fg("dim", "state")}`;
    body.push(`${GUTTER}${heading}`);
    const top = windowTop(rows, selection);
    for (const row of rows.slice(top, top + PANE_ROSTER_ROWS)) {
      const selected = row.handle === selection.selected;
      if (selected) selectedLine = body.length;
      for (const line of rowLines(theme, row, columns, width, selected)) body.push(listRow(theme, width, line, selected));
      if (selected && selection.details) body.push(...detailLines(theme, row, width));
    }
    if (rows.length > PANE_ROSTER_ROWS) {
      const below = rows.length - Math.min(rows.length, top + PANE_ROSTER_ROWS);
      const parts = [...(top > 0 ? [`↑ ${top} more above`] : []), ...(below > 0 ? [`↓ ${below} more below`] : []),
        `${top + 1}–${Math.min(rows.length, top + PANE_ROSTER_ROWS)} of ${rows.length}`];
      body.push(`${GUTTER}${theme.fg("dim", parts.join(SEPARATOR))}`);
    }
    if (columns.narrow && rows.length > 0) body.push(`${GUTTER}${theme.fg("dim", "hidden at this width: kind")}`);
    if (model.stale || model.link.kind === "offline" || model.link.kind === "stopped") body.push(`${GUTTER}${theme.fg("muted", `as of ${localClock(data.readAt)}`)}`);
    body.push("");
    body.push(...recentLines(theme, data.history.messages.slice(-RECENT_MESSAGES).map((message) => recentItem(message, model.selfHandle)), width));
  }
  return {
    header: [titleOf(theme, width, label, state, meta)],
    body: body.map((line) => truncateToWidth(line, width, "…")),
    footer: footer(hintsFor(model, rows.length, selection, width)),
    selectedLine,
  };
}

// ---- the component --------------------------------------------------------------------------

export interface PaneHost {
  theme: UiTheme;
  keys: { matches(data: string, action: "tui.select.cancel"): boolean };
  /** The pane's model now; read at every render. */
  model(): PaneModel;
  now(): number;
  act(action: PaneAction): void;
  close(): void;
  requestRender(): void;
}

/**
 * The pane in the terminal: a title, the body in a scroll view that Pi sizes,
 * and the key hints. ↑↓ select a participant, ⏎ opens or hides its
 * identification, PgUp/PgDn move a long roster; w, a and d run the commands
 * of the same name; esc (or q) closes.
 */
export class BlabberPane extends PanelLayout {
  readonly capturesViewportInput = true;
  private readonly host: PaneHost;
  private selection: PaneSelection = NO_SELECTION;
  private reveal = false;

  constructor(host: PaneHost) {
    super((width) => this.paneParts(width));
    this.host = host;
  }

  /** What is selected and open; for tests and for the caller's redraws. */
  get state(): PaneSelection {
    return this.selection;
  }

  private paneParts(width: number): PanelParts {
    const model = this.host.model();
    if (model.kind === "room") this.selection = this.settled(model);
    else this.selection = NO_SELECTION;
    const rendered = renderPane(this.host.theme, width, this.host.now(), model, this.selection);
    if (this.reveal && rendered.selectedLine !== null && this.hasAllocatedHeight && !this.isMeasuring) {
      this.reveal = false;
      const top = this.bodyScroll.scrollTop;
      const height = this.bodyScroll.viewportHeight;
      if (rendered.selectedLine < top) this.bodyScroll.scrollTo(rendered.selectedLine);
      else if (height > 0 && rendered.selectedLine >= top + height) this.bodyScroll.scrollTo(rendered.selectedLine - height + 1);
    }
    return rendered;
  }

  /** The selection against the roster as it is now: a participant that is gone is no longer selected. */
  private settled(model: PaneRoomModel): PaneSelection {
    const rows = rosterRows(model, this.host.now());
    const kept = this.selection.selected !== null && rows.some((row) => row.handle === this.selection.selected) ? this.selection.selected : null;
    const top = windowTop(rows, { ...this.selection, selected: kept });
    return { selected: kept, details: kept !== null && this.selection.details, top };
  }

  handleInput(data: string): void {
    if (this.host.keys.matches(data, "tui.select.cancel") || data === "q") {
      this.host.close();
      return;
    }
    const model = this.host.model();
    if (model.kind !== "room") return;
    this.selection = this.settled(model);
    const rows = rosterRows(model, this.host.now());
    const stopped = model.link.kind === "stopped";
    const index = this.selection.selected === null ? -1 : rows.findIndex((row) => row.handle === this.selection.selected);
    const select = (next: number, details: boolean): void => {
      const row = rows[Math.max(0, Math.min(rows.length - 1, next))];
      if (row === undefined) return;
      this.selection = { ...this.selection, selected: row.handle, details };
      this.reveal = true;
    };
    if (matchesKey(data, Key.down)) select(index < 0 ? 0 : index + 1, this.selection.details);
    else if (matchesKey(data, Key.up)) select(index < 0 ? rows.length - 1 : index - 1, this.selection.details);
    else if (matchesKey(data, Key.enter)) {
      if (index < 0) select(0, true);
      else this.selection = { ...this.selection, details: !this.selection.details };
    } else if (matchesKey(data, Key.pageDown) || matchesKey(data, Key.pageUp)) {
      const step = matchesKey(data, Key.pageDown) ? PANE_ROSTER_ROWS : -PANE_ROSTER_ROWS;
      const top = Math.max(0, Math.min(Math.max(0, rows.length - PANE_ROSTER_ROWS), this.selection.top + step));
      this.selection = { ...this.selection, top };
      if (index >= 0) select(Math.max(top, Math.min(top + PANE_ROSTER_ROWS - 1, index + step)), this.selection.details);
    } else if (!stopped && data === "w") this.host.act("wake");
    else if (!stopped && data === "a") this.host.act("accept");
    else if (!stopped && data === "d" && this.selection.selected === null) this.host.act("disable");
    else return;
    this.selection = { ...this.selection, top: windowTop(rows, this.selection) };
    this.host.requestRender();
  }
}

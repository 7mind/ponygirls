/**
 * The status pane of `/blabber` in the terminal interface (design section
 * 10.2, mockup group 12): the session's own state first, then the roster and
 * the recent messages of the room. It is interface only: it reads what the
 * extension holds and the snapshot its feed read, and draws it; nothing it
 * shows reaches a provider request, the transcript or the session journal.
 *
 * Everything that comes from other participants (handles, kinds, display
 * names, descriptions, the topic, message text, an agent's self-report) is
 * shown only after the extension's terminal sanitising, one item at a time,
 * measured in terminal columns. Nothing that identifies somebody is cut: a
 * handle that does not fit keeps its own line (broken after its `/`, or
 * across lines when even its parts are wider than the pane), the other
 * columns move under it, and the kind column is the first to go. Message
 * text is what gets shortened, with `…`.
 *
 * Roster, opened identification and Recent are one body in the scroll view
 * Pi allots; PgUp/PgDn page it, and a selection is kept in view.
 */
import { Key, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import {
  formatAgo, frameTitle, HINT, KEY, keyHints, listRow, MARKER_WIDTH, PanelLayout, stateColor, type KeyHint, type PanelParts, type UiFg, type UiState, type UiTheme,
} from "@ponygirls/pi-ui";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { NICK_PATTERN } from "./commands.ts";
import { safeAccount, safeHandle, safeRoom, sanitizeLine, UNKNOWN } from "./framing.ts";
import { agentParts } from "./identity.ts";
import type { PaneSnapshot } from "./pane-feed.ts";
import { WAKE_BUDGET, type WakeMode } from "./policy.ts";
import type { PollFailure } from "./poller.ts";
import type { AcceptMode, HoldCause } from "./state.ts";
import { failureText } from "./status.ts";
import { ACTIVITY_TEXT } from "./tool.ts";
import { clock } from "./transcript.ts";

/** Below this width the kind column is dropped and each fact of the session takes a line of its own. */
export const NARROW_COLUMNS = 80;
const HANDLE_COLUMN_MAX = 40;
/** The kind column is at least as wide as drawn, and wider for a longer harness name. */
const KIND_COLUMN_MIN = 10;
/** The handle column gives way until the state has at least this many columns. */
const MIN_STATE_COLUMNS = 16;
/** The handle column is never narrower than its heading `Roster` and a space. */
const MIN_HANDLE_COLUMN = 6;
/** Below this many columns for the handle, the kind column is dropped. */
const MIN_HANDLE_COLUMNS = 8;
/** The glyph of a row and the space after it. */
const LEAD = 2;
const FROM_COLUMN_MAX = 40;
/** Message text narrower than this, `…` included, says nothing: it goes to a line of its own. */
const MIN_TEXT_COLUMNS = 10;
const TIME_COLUMN = 5;
const COLUMN_GAP = "  ";
/** Where the lines of a selected participant's identification start, and the width of their labels. */
const DETAIL_INDENT = MARKER_WIDTH + 4;
const DETAIL_LABEL = 8;
/** Where the text of a message starts when it is under its sender line. */
const TEXT_INDENT = MARKER_WIDTH + TIME_COLUMN + COLUMN_GAP.length;
const TOPIC_SHOWN_CHARS = 200;
const ABOUT_SHOWN_CHARS = 200;
const NAME_SHOWN_CHARS = 64;
const TEXT_SHOWN_CHARS = 500;
const SEPARATOR = " · ";
const GUTTER = " ".repeat(MARKER_WIDTH);
const TITLE = "Blabber";
const NOT_REPORTED = "not reported";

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
  /** What the feed read for the confirmed membership; null before its first read settled. */
  data: PaneSnapshot | null;
}

export type PaneModel =
  | { kind: "unconfigured"; defaultsPath: string }
  | { kind: "invalid-settings"; code: string; detail: string; defaultsPath: string }
  | { kind: "off" }
  | PaneRoomModel;

/** What the user can do from the pane; each runs the command of the same name. */
export type PaneAction = "wake" | "accept" | "disable" | "settings";

/** Which participant is selected (its row key: the handle as shown) and whether its identification is open. */
export interface PaneSelection {
  selected: string | null;
  details: boolean;
}

export const NO_SELECTION: PaneSelection = Object.freeze({ selected: null, details: false });

/** The part of the body Pi shows: its first line and its height. */
export interface PaneViewport {
  top: number;
  height: number;
}

/** The body lines of one participant, its opened identification included: `start` inclusive, `end` exclusive. */
export interface RowSpan {
  start: number;
  end: number;
}

export interface RenderedPane extends PanelParts {
  /** Where each participant's lines are in the body, by row key (the handle as shown, `#<n>` for a repeated one). */
  rows: ReadonlyMap<string, RowSpan>;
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
  /** Names the row for selection: the handle, with `#<n>` for a later row of the same handle (one that left and came back). */
  key: string;
  handle: string;
  kind: string;
  glyph: string;
  state: string;
  color: UiState;
  self: boolean;
  /** The identification under the row when it is selected: a label and a value; an identifier wraps instead of being shortened. */
  details: readonly { label: string; value: string; note?: string; identifier: boolean }[];
  /** Agents only: the identification is the session's own report. */
  selfReported: boolean;
}

function rosterRow(participant: Participant, model: PaneRoomModel, now: number): RosterRow {
  const handle = safeHandle(participant.handle);
  // A participant that left under the same handle (an earlier attach with the same nick) is not this session.
  const self = model.selfHandle !== null && participant.handle === model.selfHandle && participant.presence !== Presence.Left;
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
    details = [{ label: "name", value: name === "" ? NOT_REPORTED : name, identifier: false }, ...(about === "" ? [] : [{ label: "about", value: about, identifier: false }])];
  } else {
    const reported = agent === null || agent.model === null ? NOT_REPORTED : agent.model;
    const effort = agent === null || agent.effort === null ? "" : `${SEPARATOR}effort ${agent.effort}`;
    details = [
      { label: "host", value: agent === null || agent.location === null ? NOT_REPORTED : agent.location, identifier: agent !== null && agent.location !== null },
      { label: "model", value: `${reported}${effort}`, identifier: false },
      { label: "session", value: agent === null ? UNKNOWN : agent.session, identifier: true },
      about === "" ? { label: "accepts", value: ACCEPT_WORDS[participant.accept === Accept.Own ? "own" : "room"], identifier: false }
        : { label: "about", value: about, note: accepts, identifier: false },
    ];
  }
  return {
    key: handle, handle, kind: person ? "person" : agent === null ? UNKNOWN : agent.harness, glyph, state, color, self, details, selfReported: !person,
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

/**
 * An identifier split into lines of at most `width` columns, nothing left out:
 * whole when it fits, else after its `/` when both parts fit, else in pieces.
 * Identifiers are the patterns' ASCII, one column a character.
 */
export function breakIdentifier(text: string, width: number): string[] {
  const w = Math.max(1, width);
  if (visibleWidth(text) <= w) return [text];
  const slash = text.indexOf("/");
  if (slash > 0 && slash + 1 <= w && text.length - slash - 1 <= w) return [text.slice(0, slash + 1), text.slice(slash + 1)];
  const pieces: string[] = [];
  for (let at = 0; at < text.length; at += w) pieces.push(text.slice(at, at + w));
  return pieces;
}

interface Columns {
  /** The kind column is not shown (narrow, or no room for it). */
  kindHidden: boolean;
  handle: number;
  kind: number;
  /** The column the state starts in, after the gutter. */
  state: number;
}

function columnsFor(rows: readonly RosterRow[], width: number): Columns {
  const room = width - MARKER_WIDTH - LEAD;
  const widestKind = Math.max(0, ...rows.map((row) => visibleWidth(row.kind)));
  const wantedKind = Math.max(KIND_COLUMN_MIN, widestKind + 2);
  const kindHidden = width < NARROW_COLUMNS || room - wantedKind - MIN_STATE_COLUMNS < MIN_HANDLE_COLUMNS;
  const kind = kindHidden ? 0 : wantedKind;
  // The column fits the widest handle that fits it at all; a longer one keeps lines of its own and does not widen it.
  const cap = Math.min(HANDLE_COLUMN_MAX, room - kind - MIN_STATE_COLUMNS);
  const widest = Math.max(0, ...rows.map((row) => visibleWidth(row.handle)).filter((size) => size + 2 <= cap));
  const handle = Math.max(MIN_HANDLE_COLUMN, Math.min(cap, widest + 2));
  return { kindHidden, handle, kind, state: LEAD + handle + kind };
}

/**
 * The lines of one participant, after the gutter. A handle that fits its
 * column has the kind and the state beside it; a longer one has its own
 * line(s) and the other columns move under it. The state wraps under its own
 * column.
 */
function rowLines(theme: UiTheme, row: RosterRow, columns: Columns, width: number, selected: boolean, stale: boolean): string[] {
  const color: UiFg = stale ? "muted" : stateColor(row.color);
  const content = Math.max(1, width - MARKER_WIDTH);
  const lead = `${theme.fg(color, row.glyph)} `;
  const name = (text: string): string => (selected ? theme.bold(text) : theme.fg(stale ? "muted" : "text", text));
  const kind = columns.kindHidden ? "" : theme.fg("muted", pad(row.kind, columns.kind));
  const stateWidth = Math.max(1, content - columns.state);
  const stateText = row.self && columns.kindHidden ? `${row.state} (you)` : row.state;
  const states = wrapWords(stateText, stateWidth).map((part) => theme.fg(color, part));
  const tail = row.self && !columns.kindHidden ? theme.fg("muted", "   (this session)") : "";
  const indent = " ".repeat(columns.state);
  const lines: string[] = [];
  if (visibleWidth(row.handle) + 1 > columns.handle) {
    const pieces = breakIdentifier(row.handle, content - LEAD);
    pieces.forEach((piece, index) => lines.push(`${index === 0 ? lead : " ".repeat(LEAD)}${name(piece)}`));
    lines.push(`${" ".repeat(LEAD + columns.handle)}${kind}${states[0]}`);
  } else {
    lines.push(`${lead}${pad(name(row.handle), columns.handle)}${kind}${states[0]}`);
  }
  for (const more of states.slice(1)) lines.push(`${indent}${more}`);
  if (tail !== "") {
    const last = lines.length - 1;
    if (visibleWidth(lines[last]!) + visibleWidth(tail) <= content) lines[last] += tail;
    else lines.push(`${indent}${tail.trimStart()}`);
  }
  return lines;
}

/** The identification under a selected row; host and session are identifiers and wrap, the rest is shortened. */
function detailLines(theme: UiTheme, row: RosterRow, width: number): string[] {
  const indent = " ".repeat(DETAIL_INDENT);
  const valueIndent = " ".repeat(DETAIL_INDENT + DETAIL_LABEL);
  const lines = row.selfReported ? [`${indent}${theme.fg("warning", "self-reported, not verified by the server")}`] : [];
  for (const detail of row.details) {
    const label = theme.fg("dim", pad(detail.label, DETAIL_LABEL));
    if (detail.identifier) {
      breakIdentifier(detail.value, width - valueIndent.length).forEach((piece, index) =>
        lines.push(`${index === 0 ? `${indent}${label}` : valueIndent}${theme.fg("text", piece)}`));
      continue;
    }
    const note = detail.note === undefined ? "" : theme.fg("muted", `${SEPARATOR}${detail.note}`);
    lines.push(truncateToWidth(`${indent}${label}${theme.fg("text", detail.value)}${note}`, width, "…"));
  }
  return lines;
}

/** `↑ 2 more above · ↓ 1 more below · 3–14 of 16`: where the visible part of the body is in the roster; null when all of it shows. */
function rosterPosition(rows: readonly RosterRow[], spans: ReadonlyMap<string, RowSpan>, viewport: PaneViewport): string | null {
  const bottom = viewport.top + viewport.height;
  const visible = rows.map((row, index) => ({ index, span: spans.get(row.key)! }))
    .filter(({ span }) => span.start >= viewport.top && span.start < bottom).map(({ index }) => index);
  if (visible.length === rows.length) return null;
  if (visible.length === 0) {
    const first = spans.get(rows[0]!.key)!;
    return first.start >= bottom ? `↓ ${rows.length} more below` : `↑ ${rows.length} more above`;
  }
  const first = visible[0]!;
  const last = visible[visible.length - 1]!;
  const below = rows.length - 1 - last;
  return [...(first > 0 ? [`↑ ${first} more above`] : []), ...(below > 0 ? [`↓ ${below} more below`] : []), `${first + 1}–${last + 1} of ${rows.length}`].join(SEPARATOR);
}

// ---- the recent messages --------------------------------------------------------------------

interface RecentItem {
  time: string;
  /** The sender and the recipients, each whole: `bob/reviewer →`, `you,`, `carol/infra`. */
  addressing: string[];
  text: string;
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
    // Whoever caused it is named whole beside `system`; only the event's text may be shortened.
    return { time, addressing: ["system:", cause], text: message.event === SystemEvent.Topic ? `${event}: ${body}` : event };
  }
  const name = (handle: string): string => (self !== null && handle === self ? "you" : safeHandle(handle));
  const sender = message.sender === undefined ? UNKNOWN : name(message.sender);
  const names = message.to.map(name);
  const recipients = names.length === 0 ? ["room"] : names.includes("you") ? ["you", ...names.filter((item) => item !== "you")] : names;
  return { time, addressing: [`${sender} →`, ...recipients.map((item, index) => (index < recipients.length - 1 ? `${item},` : item))], text: body };
}

/** Whole parts on lines of at most `width` columns; a part wider than that is broken as an identifier. */
function wrapParts(parts: readonly string[], width: number): string[] {
  const lines: string[] = [];
  let line = "";
  for (const part of parts) {
    if (line !== "" && visibleWidth(line) + 1 + visibleWidth(part) <= width) {
      line = `${line} ${part}`;
      continue;
    }
    if (line !== "") lines.push(line);
    const pieces = breakIdentifier(part, width);
    lines.push(...pieces.slice(0, -1));
    line = pieces[pieces.length - 1]!;
  }
  lines.push(line);
  return lines;
}

function recentLines(theme: UiTheme, snapshot: PaneSnapshot, self: string | null, stale: boolean, width: number): string[] {
  const asOf = snapshot.history === null || !stale ? "" : `   as of ${localClock(snapshot.history.readAt)}`;
  if (snapshot.history === null) {
    return [`${GUTTER}${theme.bold("Recent")}${theme.fg("muted", `   unavailable (${snapshot.historyFailure === null ? UNKNOWN : snapshot.historyFailure})`)}`];
  }
  const lines = [`${GUTTER}${theme.bold("Recent")}${theme.fg("muted", asOf)}`];
  const items = snapshot.history.result.messages.map((message) => recentItem(message, self));
  if (items.length === 0) return [...lines, `${GUTTER}${theme.fg("muted", "No messages yet.")}`];
  const ink: UiFg = stale ? "muted" : "text";
  const narrow = width < NARROW_COLUMNS;
  const head = (time: string): string => `${GUTTER}${theme.fg("muted", pad(time, TIME_COLUMN))}${COLUMN_GAP}`;
  const shortened = (text: string, columns: number): string => theme.fg(ink, truncateToWidth(text, Math.max(1, columns), "…"));
  const joined = (item: RecentItem): string => item.addressing.join(" ");
  const fitting = items.map((item) => visibleWidth(joined(item))).filter((size) => size + COLUMN_GAP.length <= FROM_COLUMN_MAX);
  const fromWidth = Math.max(0, ...fitting) + COLUMN_GAP.length;
  for (const item of items) {
    const addressing = joined(item);
    const size = visibleWidth(addressing);
    const textColumns = (left: number): number => width - left;
    if (!narrow && size + COLUMN_GAP.length <= fromWidth) {
      lines.push(`${head(item.time)}${theme.fg(ink, pad(addressing, fromWidth))}${item.text === "" ? "" : shortened(item.text, textColumns(TEXT_INDENT + fromWidth))}`);
      continue;
    }
    if (!narrow && TEXT_INDENT + size + COLUMN_GAP.length + MIN_TEXT_COLUMNS <= width) {
      lines.push(`${head(item.time)}${theme.fg(ink, addressing)}${COLUMN_GAP}${item.text === "" ? "" : shortened(item.text, textColumns(TEXT_INDENT + size + COLUMN_GAP.length))}`);
      continue;
    }
    // The addressing breaks between handles; the text follows under it.
    wrapParts(item.addressing, width - TEXT_INDENT).forEach((part, index) =>
      lines.push(`${index === 0 ? head(item.time) : " ".repeat(TEXT_INDENT)}${theme.fg(ink, part)}`));
    if (item.text !== "") lines.push(`${" ".repeat(TEXT_INDENT)}${shortened(item.text, textColumns(TEXT_INDENT))}`);
  }
  return lines;
}

// ---- the session's own lines ----------------------------------------------------------------

/** `you are … · wake: … · … · accepts: …`, or one fact per line when that does not fit; the handle is never cut. */
function youLines(theme: UiTheme, model: PaneRoomModel, width: number): string[] {
  const dim = theme.fg("dim", SEPARATOR);
  const self = safeHandleOrNick(model.self);
  const lead = "you are ";
  const wake = model.wake === "off" ? [theme.fg("text", WAKE_OFF)]
    : model.hold !== null || model.budget === 0 ? [theme.fg("text", WAKE_WORDS[model.wake])]
    : [theme.fg("text", WAKE_WORDS[model.wake]), theme.fg("muted", `${model.budget} of ${WAKE_BUDGET} wake-ups left`)];
  const accepts = theme.fg("text", `accepts: ${ACCEPT_WORDS[model.accept]}`);
  const one = `${GUTTER}${[`${theme.fg("text", lead)}${theme.bold(theme.fg("text", self))}`, ...wake, accepts].join(dim)}`;
  if (visibleWidth(one) <= width) return [one];
  const content = width - MARKER_WIDTH;
  const who = visibleWidth(lead) + visibleWidth(self) <= content
    ? [`${theme.fg("text", lead)}${theme.bold(theme.fg("text", self))}`]
    : [theme.fg("text", lead.trimEnd()), ...breakIdentifier(self, content).map((piece) => theme.bold(theme.fg("text", piece)))];
  return [...who, wake.join(dim), accepts].map((line) => `${GUTTER}${line}`);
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

const SETTINGS: KeyHint = { key: "s", action: "settings" };
const CLOSE_ONLY: readonly KeyHint[] = [HINT.close, SETTINGS];
const PAGE: KeyHint = { key: KEY.page, action: "scroll" };

function hintsFor(model: PaneRoomModel, rows: number, selection: PaneSelection, width: number, overflow: boolean): KeyHint[] {
  const narrow = width < NARROW_COLUMNS;
  const select = HINT.select;
  const details: KeyHint = { key: KEY.enter, action: selection.details ? "hide details" : "details" };
  const page = overflow ? [PAGE] : [];
  const wake: KeyHint = { key: "w", action: narrow ? "wake" : "wake mode" };
  const accept: KeyHint = { key: "a", action: narrow ? "accept" : "accept mode" };
  const disable: KeyHint = { key: "d", action: "disable" };
  if (model.link.kind === "stopped") return [HINT.close, SETTINGS, ...(rows > 0 ? [select] : []), ...(selection.selected === null ? [] : [details]), ...page];
  if (selection.selected !== null) return [HINT.close, SETTINGS, select, details, ...page, wake, accept];
  if (overflow) return [HINT.close, SETTINGS, ...(rows > 0 ? [select] : []), PAGE, wake, accept, disable];
  if (narrow) return [HINT.close, SETTINGS, wake, accept, disable];
  return [HINT.close, SETTINGS, wake, accept, disable, ...(rows > 0 ? [select, details] : [])];
}

/** The participants of the snapshot, when it is of the session's room. */
export function rosterRows(model: PaneRoomModel, now: number): RosterRow[] {
  const data = model.data;
  if (data === null || data.room !== model.room || data.roster === null) return [];
  const seen = new Map<string, number>();
  return data.roster.result.participants.map((participant) => {
    const row = rosterRow(participant, model, now);
    const occurrence = seen.get(row.handle) ?? 0;
    seen.set(row.handle, occurrence + 1);
    return { ...row, key: occurrence === 0 ? row.handle : `${row.handle}#${occurrence}` };
  });
}

function titleOf(theme: UiTheme, width: number, right: string, state: UiState, meta: string | undefined): string {
  return frameTitle(theme, width, { title: TITLE, ...(meta === undefined ? {} : { meta }), right: theme.fg(stateColor(state), right) }, "none").line;
}

const NO_ROWS: ReadonlyMap<string, RowSpan> = new Map();

/** The pane as lines for `width` columns at `now`; `viewport` is the part of the body Pi shows, null when it shows all. */
export function renderPane(theme: UiTheme, width: number, now: number, model: PaneModel, selection: PaneSelection, viewport: PaneViewport | null): RenderedPane {
  const w = Math.max(1, Math.floor(width));
  const footer = (hints: readonly KeyHint[]): string[] => ["", ...keyHints(theme, w, hints).lines];
  switch (model.kind) {
    case "off":
      return {
        header: [titleOf(theme, w, "off", "settled", undefined)],
        body: paragraph(`${theme.fg("text", "Blabber is off in this session. ")}${theme.bold("/blabber enable <room>")}${theme.fg("text", " joins a room.")}`, w),
        footer: footer(CLOSE_ONLY), rows: NO_ROWS,
      };
    case "unconfigured":
      return {
        header: [titleOf(theme, w, "not configured", "attention", undefined)],
        body: [
          ...paragraph(`${theme.fg("text", "Blabber is not configured. Put ")}${theme.bold("endpoint")}${theme.fg("text", " and ")}${theme.bold("tokenFile")}`
            + `${theme.fg("text", " into ")}${theme.bold(model.defaultsPath)}${theme.fg("text", ".")}`, w),
          ...paragraph(theme.fg("muted", "A token is issued in the dashboard: Account → Access tokens."), w),
        ],
        footer: footer(CLOSE_ONLY), rows: NO_ROWS,
      };
    case "invalid-settings":
      return {
        header: [titleOf(theme, w, "settings invalid", "error", undefined)],
        body: paragraph(theme.fg("text", `The connection settings are invalid (${model.code}: ${model.detail}). Fix ${model.defaultsPath} or the BLABBER_* variables.`), w),
        footer: footer(CLOSE_ONLY), rows: NO_ROWS,
      };
    case "room":
      return renderRoom(theme, w, now, model, selection, viewport);
  }
}

function renderRoom(theme: UiTheme, width: number, now: number, model: PaneRoomModel, selection: PaneSelection, viewport: PaneViewport | null): RenderedPane {
  const data = model.data !== null && model.data.room === model.room ? model.data : null;
  const topic = data === null || data.roster === null ? "" : sanitizeLine(data.roster.result.room.topic, TOPIC_SHOWN_CHARS);
  const room = safeRoom(model.room);
  const meta = width < NARROW_COLUMNS || topic === "" ? room : `${room}${SEPARATOR}${topic}`;
  const right: Record<PaneLink["kind"], [string, UiState]> = {
    connected: ["connected", "ok"], connecting: ["connecting", "running"], offline: ["offline", "error"], stopped: ["stopped", "error"],
  };
  const [label, state] = right[model.link.kind];
  // What was read is marked as of its time whenever it may be out of date: a failed read, an outage, a stop.
  const unreachable = model.link.kind === "offline" || model.link.kind === "stopped";
  const body = [...youLines(theme, model, width), ...stateLines(theme, model, width, now)].map((line) => truncateToWidth(line, width, "…"));
  const rows = rosterRows(model, now);
  const spans = new Map<string, RowSpan>();
  if (data !== null) {
    body.push("");
    if (data.roster === null) {
      body.push(`${GUTTER}${theme.bold("Roster")}${theme.fg("muted", `   unavailable (${data.rosterFailure === null ? UNKNOWN : data.rosterFailure})`)}`);
    } else {
      const stale = unreachable || data.rosterFailure !== null;
      const columns = columnsFor(rows, width);
      body.push(`${GUTTER}${pad(theme.bold("Roster"), LEAD + columns.handle)}${columns.kindHidden ? "" : theme.fg("dim", pad("kind", columns.kind))}${theme.fg("dim", "state")}`);
      for (const row of rows) {
        const selected = row.key === selection.selected;
        const start = body.length;
        for (const line of rowLines(theme, row, columns, width, selected, stale)) body.push(listRow(theme, width, line, selected));
        if (selected && selection.details) body.push(...detailLines(theme, row, width));
        spans.set(row.key, { start, end: body.length });
      }
      if (columns.kindHidden && rows.length > 0) body.push(`${GUTTER}${theme.fg("dim", "hidden at this width: kind")}`);
      if (stale) body.push(`${GUTTER}${theme.fg("muted", `as of ${localClock(data.roster.readAt)}`)}`);
    }
    body.push("");
    body.push(...recentLines(theme, data, model.selfHandle, unreachable || data.historyFailure !== null, width));
  }
  const overflow = viewport !== null && body.length > viewport.height;
  const position = viewport === null || rows.length === 0 ? null : rosterPosition(rows, spans, viewport);
  return {
    header: [titleOf(theme, width, label, state, meta)],
    body,
    footer: [position === null ? "" : `${GUTTER}${theme.fg("dim", position)}`, ...keyHints(theme, width, hintsFor(model, rows.length, selection, width, overflow)).lines],
    rows: spans,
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
 * The pane in the terminal: a title, the body in the scroll view Pi sizes,
 * and the key hints. ↑↓ select a participant and keep it (with its opened
 * identification) in view, ⏎ opens or hides the identification, PgUp/PgDn
 * page the body; w, a and d run the commands of the same name; esc (or q)
 * closes.
 */
export class BlabberPane extends PanelLayout {
  readonly capturesViewportInput = true;
  private readonly host: PaneHost;
  private selection: PaneSelection = NO_SELECTION;
  /** The binding of the snapshot the selection was made in. */
  private generation: number | null = null;
  /** The selected participant is to be brought into view once the body's height is known. */
  private reveal = false;

  constructor(host: PaneHost) {
    super((width) => this.paneParts(width));
    this.host = host;
  }

  /** What is selected and open. */
  get state(): PaneSelection {
    return this.selection;
  }

  private viewport(): PaneViewport | null {
    return this.hasAllocatedHeight && !this.isMeasuring ? { top: this.bodyScroll.scrollTop, height: this.bodyScroll.viewportHeight } : null;
  }

  private paneParts(width: number): PanelParts {
    const model = this.host.model();
    this.settle(model);
    const rendered = renderPane(this.host.theme, width, this.host.now(), model, this.selection, this.viewport());
    const viewport = this.viewport();
    const span = this.selection.selected === null ? undefined : rendered.rows.get(this.selection.selected);
    if (this.reveal && viewport !== null && span !== undefined && viewport.height > 0) {
      const target = span.end - span.start > viewport.height || span.start < viewport.top ? span.start
        : span.end > viewport.top + viewport.height ? span.end - viewport.height : viewport.top;
      if (target !== viewport.top) this.bodyScroll.scrollTo(target);
      // The scroll view clamps to the height it last laid out; a body that grew is revealed on the next frame.
      if (this.bodyScroll.scrollTop === target) this.reveal = false;
      else this.host.requestRender();
    } else if (this.reveal && viewport !== null) this.reveal = false;
    return rendered;
  }

  /** The selection against the snapshot as it is now: another binding, or a participant that is gone, ends it. */
  private settle(model: PaneModel): void {
    const generation = model.kind === "room" && model.data !== null ? model.data.generation : null;
    if (generation !== this.generation) {
      this.generation = generation;
      this.selection = NO_SELECTION;
      this.reveal = false;
      if (this.hasAllocatedHeight) this.bodyScroll.scrollToStart();
      return;
    }
    if (model.kind !== "room" || this.selection.selected === null) return;
    const rows = rosterRows(model, this.host.now());
    if (!rows.some((row) => row.key === this.selection.selected)) this.selection = NO_SELECTION;
  }

  handleInput(data: string): void {
    if (this.host.keys.matches(data, "tui.select.cancel") || data === "q") {
      this.host.close();
      return;
    }
    if (data === "s") {
      this.host.act("settings");
      return;
    }
    const model = this.host.model();
    if (model.kind !== "room") return;
    this.settle(model);
    const rows = rosterRows(model, this.host.now());
    const stopped = model.link.kind === "stopped";
    const index = this.selection.selected === null ? -1 : rows.findIndex((row) => row.key === this.selection.selected);
    const select = (next: number, details: boolean): void => {
      const row = rows[Math.max(0, Math.min(rows.length - 1, next))];
      if (row === undefined) return;
      this.selection = { selected: row.key, details };
      this.reveal = true;
    };
    if (matchesKey(data, Key.down)) select(index < 0 ? 0 : index + 1, this.selection.details);
    else if (matchesKey(data, Key.up)) select(index < 0 ? rows.length - 1 : index - 1, this.selection.details);
    else if (matchesKey(data, Key.enter)) {
      if (index < 0) select(0, true);
      else select(index, !this.selection.details);
    } else if (matchesKey(data, Key.pageDown) || matchesKey(data, Key.pageUp)) {
      if (!this.hasAllocatedHeight) return;
      const page = Math.max(1, this.bodyScroll.viewportHeight - 1);
      this.reveal = false;
      this.bodyScroll.scrollBy(matchesKey(data, Key.pageDown) ? page : -page);
    } else if (!stopped && data === "w") this.host.act("wake");
    else if (!stopped && data === "a") this.host.act("accept");
    else if (!stopped && data === "d" && this.selection.selected === null) this.host.act("disable");
    else return;
    this.host.requestRender();
  }
}

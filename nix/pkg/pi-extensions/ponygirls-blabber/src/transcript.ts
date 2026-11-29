/**
 * Transcript renderers: one line per delivered batch and one per call of the
 * blabber tool, the detail on ctrl+o. What they show comes from `details` of
 * the session entry and is checked again here: an entry that does not carry
 * the presentation fields (written before them, or damaged) is left to Pi's
 * default rendering of its content.
 *
 * Narrowing: the identity (room, sender or action) and the outcome at the
 * right end stay whole; the message text is shortened with `…` first, then
 * dropped; then the outcome takes its short form. Only below that does the
 * edge of the terminal cut the line.
 */
import { Container, truncateToWidth, visibleWidth, wrapTextWithAnsi, type Component } from "@earendil-works/pi-tui";
import { stateColor, type UiFg, type UiState } from "@ponygirls/pi-ui";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook, Outlook_values } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind, ParticipantKind_values } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { SystemEvent, SystemEvent_values } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { isPersonHandle, safeAccount, safeHandle, safeRoom, sanitizeBody, sanitizeLine, UNKNOWN } from "./framing.ts";
import { COUNT_SCOPE } from "./client.ts";
import { agentSummaryParts } from "./identity.ts";
import { SEARCH_MODES } from "./search.ts";
import { isOwnUserMessage } from "./policy.ts";
import { parseBatchDetails, type BatchDetails } from "./state.ts";

export const GLYPH = "💬";
/** At least this many columns between the left part of a line and its outcome. */
const GAP = 2;
/** A shortened text narrower than this, `…` included, says nothing: it is dropped instead. */
const MIN_TEXT_COLUMNS = 10;
/** Columns before a message header and before its text in the expanded form. */
const HEADER_INDENT = 3;
const BODY_INDENT = 5;
/** Tabs in message text are kept; the expanded form shows each as this many spaces, as Pi does for tool output. */
const TAB = "   ";
const SEPARATOR = " · ";
/** A first line is cut here before it is measured; no terminal is wider. */
const PREVIEW_CHARS = 500;

export type TranscriptFg = UiFg | "toolTitle" | "toolOutput";

/** The part of Pi's Theme the renderers use. */
export interface TranscriptTheme {
  fg(color: TranscriptFg, text: string): string;
  bold(text: string): string;
}

// ---- what a batch entry carries for the transcript -------------------------------------

/**
 * Why a delivery did not ask for a turn: the wake mode, the user's abort, a
 * restart without proof of a clean stop, the spent budget, or a debit the
 * journal refused.
 */
export type Held = "wake" | "abort" | "restart" | "budget" | "unsaved";
const HELD_VALUES: readonly Held[] = ["wake", "abort", "restart", "budget", "unsaved"];
const KINDS: readonly string[] = [MessageKind.Chat, MessageKind.System];

/** The sender's self-report as the message carried it; plain JSON in the journal. */
export interface AgentSnapshot {
  username: string;
  hostname: string;
  harness: string;
  sessionId: string;
  model: string;
  effort: string;
}

/** One message of a batch as the transcript shows it. */
export interface ShownMessage {
  seq: number;
  kind: string;
  /** The account that posted the message or caused the event. */
  actor: string;
  /** Null for a System message that no participant of the room caused. */
  sender: string | null;
  /** `Agent` or `Human`; null where `sender` is. */
  senderKind: string | null;
  /** The sender's self-report; null for a person and where `sender` is. */
  agent: AgentSnapshot | null;
  /** The event of a System message; null for Chat. */
  event: string | null;
  /** Written by the session's own user (Q210). */
  ownUser: boolean;
  to: string[];
  /** The body after `sanitizeBody`. */
  text: string;
  replyTo: number | null;
  createdAt: string;
}

/** The fields of a batch's `details` that only the transcript reads. */
export interface BatchPresentation {
  /** This session's handle at delivery, for `→ you`. */
  self: string | null;
  /** Pi was running when the batch was delivered. */
  running: boolean;
  /** Why the delivery did not ask for a turn; null when it did. */
  held: Held | null;
  /** A message of the session's own user in the batch restored the wake budget (Q213). */
  restored: boolean;
  messages: ShownMessage[];
}

export type BatchView = BatchDetails & BatchPresentation;

/** `owner`: the account of the session's confirmed membership. */
export function shownMessage(message: Message, owner: string | null): ShownMessage {
  const agent = message.agent;
  return {
    seq: message.seq, kind: message.kind, actor: message.actor, sender: message.sender === undefined ? null : message.sender,
    senderKind: message.senderKind === undefined ? null : message.senderKind,
    agent: agent === undefined ? null
      : { username: agent.username, hostname: agent.hostname, harness: agent.harness, sessionId: agent.sessionId, model: agent.model, effort: agent.effort },
    event: message.event === undefined ? null : message.event, ownUser: isOwnUserMessage(message, owner),
    to: [...message.to], text: sanitizeBody(message.body), replyTo: message.replyTo === undefined ? null : message.replyTo, createdAt: message.createdAt,
  };
}

function row(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : null;
}

const isCount = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
const isText = (value: unknown): value is string => typeof value === "string";

function parseAgent(value: unknown): AgentSnapshot | null {
  const agent = row(value);
  if (agent === null) return null;
  const { username, hostname, harness, sessionId, model, effort } = agent;
  if (!isText(username) || !isText(hostname) || !isText(harness) || !isText(sessionId) || !isText(model) || !isText(effort)) return null;
  return { username, hostname, harness, sessionId, model, effort };
}

function parseShownMessage(value: unknown): ShownMessage | null {
  const message = row(value);
  if (message === null) return null;
  const { seq, kind, actor, sender, senderKind, event, ownUser, to, text, replyTo, createdAt } = message;
  const agent = message.agent === null ? null : parseAgent(message.agent);
  if (!isCount(seq) || !isText(kind) || !KINDS.includes(kind) || !isText(actor) || !isText(text) || !isText(createdAt) || typeof ownUser !== "boolean") return null;
  if ((sender !== null && !isText(sender)) || (message.agent !== null && agent === null)) return null;
  if (senderKind !== null && !ParticipantKind_values.some((candidate) => candidate === senderKind)) return null;
  if (event !== null && !SystemEvent_values.some((candidate) => candidate === event)) return null;
  if (!Array.isArray(to) || !to.every(isText) || (replyTo !== null && !isCount(replyTo))) return null;
  return { seq, kind, actor, sender, senderKind: senderKind as string | null, agent, event: event as string | null, ownUser, to: [...to], text, replyTo, createdAt };
}

/** The batch with its presentation fields; null for an entry without them, which keeps Pi's default rendering. */
export function parseBatchView(details: unknown): BatchView | null {
  const batch = parseBatchDetails(details);
  const value = row(details);
  if (batch === null || value === null) return null;
  const { self, running, held, restored, messages } = value;
  if ((self !== null && !isText(self)) || typeof running !== "boolean" || typeof restored !== "boolean" || !Array.isArray(messages)) return null;
  if (held !== null && !HELD_VALUES.some((candidate) => candidate === held)) return null;
  if ((held === null) !== batch.triggered) return null;
  const shown = messages.map(parseShownMessage);
  if (shown.length !== batch.count || shown.length === 0 || shown.some((message) => message === null)) return null;
  return { ...batch, self, running, held: held as Held | null, restored, messages: shown as ShownMessage[] };
}

// ---- outcome --------------------------------------------------------------------------------

export interface Outcome {
  long: string;
  short: string;
  state: UiState;
}

export const OUTCOME = {
  woke: { long: "woke the session", short: "woke", state: "running" },
  joined: { long: "joined the run", short: "joined", state: "running" },
  waits: { long: "waits for next run", short: "waits", state: "settled" },
  budget: { long: "wake budget spent: waits for your prompt", short: "budget spent", state: "attention" },
  abort: { long: "held after your abort: waits for your prompt", short: "held: abort", state: "attention" },
  restart: { long: "held after a restart: waits for your prompt", short: "held: restart", state: "attention" },
  unsaved: { long: "wake not saved: waits for next run", short: "not saved", state: "error" },
} as const satisfies Record<string, Outcome>;

/** What the outcome adds when the own user's message restored the wake budget, long and short. */
export const RESTORED_TEXT = "wake budget restored by your message in the chat room";
const RESTORED_SHORT = "budget restored";

/** What the delivery did: a batch delivered during a run joins it; an idle one woke the session or says what held it. */
export function outcomeOf(view: Pick<BatchView, "running" | "triggered" | "held" | "restored">): Outcome {
  const outcome = deliveryOutcome(view);
  return view.restored ? { ...outcome, long: `${outcome.long} · ${RESTORED_TEXT}`, short: `${outcome.short}, ${RESTORED_SHORT}` } : outcome;
}

function deliveryOutcome(view: Pick<BatchView, "running" | "triggered" | "held">): Outcome {
  if (view.running) return OUTCOME.joined;
  if (view.triggered) return OUTCOME.woke;
  switch (view.held) {
    case "abort": return OUTCOME.abort;
    case "restart": return OUTCOME.restart;
    case "budget": return OUTCOME.budget;
    case "unsaved": return OUTCOME.unsaved;
    case "wake":
    case null: return OUTCOME.waits;
  }
}

// ---- line layout ------------------------------------------------------------------------------

interface Piece {
  plain: string;
  styled: string;
}

/**
 * One way to lay a line out: whole fields on the left, then a detail that is
 * shortened or dropped to fit, then the right end. Callers list the layouts
 * from the fullest to the barest; the first one that fits is used, so no
 * field is ever cut in the middle.
 */
interface Layout {
  left: Piece;
  /** The styled detail for at most `columns` columns, separator included, or null when none fits. */
  detail?: (columns: number) => string | null;
  /** The layout counts only when its detail shows. */
  detailRequired?: boolean;
  /** Whole, or the widest form that fits the columns left (null when none does); null for a line without one. */
  end: Piece | ((columns: number) => Piece | null) | null;
}

function layoutLine(layouts: readonly Layout[], width: number): string {
  for (const layout of layouts) {
    const leftWidth = visibleWidth(layout.left.plain);
    let end: Piece | null;
    if (typeof layout.end === "function") {
      end = leftWidth + GAP < width ? layout.end(width - leftWidth - GAP) : null;
      if (end === null) continue;
    } else {
      end = layout.end;
    }
    const endWidth = end === null ? 0 : visibleWidth(end.plain);
    const fixed = leftWidth + (end === null ? 0 : GAP + endWidth);
    if (fixed > width) continue;
    const detail = layout.detail === undefined ? null : layout.detail(width - fixed);
    if (detail === null && layout.detailRequired === true) continue;
    const left = detail === null ? layout.left.styled : `${layout.left.styled}${detail}`;
    if (end === null) return left;
    return `${left}${" ".repeat(Math.max(GAP, width - visibleWidth(left) - endWidth))}${end.styled}`;
  }
  // Narrower than the glyph alone.
  return "";
}

/** `separator` and then `text`, shortened with `…` to fit `columns`, or null when too little of it would show. */
function shortened(theme: TranscriptTheme, separator: string, text: string, columns: number): string | null {
  const room = columns - visibleWidth(separator);
  if (text === "" || room < Math.min(MIN_TEXT_COLUMNS, visibleWidth(text))) return null;
  return `${theme.fg("muted", separator)}${theme.fg("text", truncateToWidth(text, room, "…"))}`;
}

function piece(theme: TranscriptTheme, color: TranscriptFg, text: string): Piece {
  return { plain: text, styled: theme.fg(color, text) };
}

function joinPieces(theme: TranscriptTheme, pieces: readonly Piece[], separator: string): Piece {
  return {
    plain: pieces.map((part) => part.plain).join(separator),
    styled: pieces.map((part) => part.styled).join(theme.fg("dim", separator)),
  };
}

function concat(...pieces: readonly Piece[]): Piece {
  return { plain: pieces.map((part) => part.plain).join(""), styled: pieces.map((part) => part.styled).join("") };
}

/** The first line of a text that has one, with whitespace runs made one space. */
function firstLine(text: string): string {
  const line = text.split("\n").find((candidate) => candidate.trim() !== "");
  return line === undefined ? "" : sanitizeLine(line, PREVIEW_CHARS);
}

function plural(count: number, one: string, many: string): string {
  return `${count} ${count === 1 ? one : many}`;
}

// ---- batches --------------------------------------------------------------------------------

/** `room`, `you`, `you +1`, `bob/reviewer`. */
function target(message: ShownMessage, self: string | null): string {
  if (message.to.length === 0) return "room";
  const others = message.to.filter((handle) => handle !== self).map(safeHandle);
  if (others.length < message.to.length) return others.length === 0 ? "you" : `you +${others.length}`;
  return others.length === 1 ? others[0]! : `${others[0]} +${others.length - 1}`;
}

function glyphPiece(theme: TranscriptTheme): Piece {
  return piece(theme, "text", GLYPH);
}

function outcomePieces(theme: TranscriptTheme, outcome: Outcome): { long: Piece; short: Piece } {
  const color = stateColor(outcome.state);
  return { long: piece(theme, color, outcome.long), short: piece(theme, color, outcome.short) };
}

const EVENT_TEXT: Readonly<Record<string, string>> = {
  [SystemEvent.Topic]: "set the topic",
  [SystemEvent.Archived]: "archived the room",
  [SystemEvent.Unarchived]: "reopened the room",
};

/** Who caused a System message: its sender, or the account when no participant of the room did. */
function systemCause(message: ShownMessage): string {
  return message.sender === null ? `account ${safeAccount(message.actor)}` : safeHandle(message.sender);
}

/** The name a line starts with: the sender's handle, or `system` for a message of the room itself. */
function senderName(message: ShownMessage): string {
  return message.kind === MessageKind.System ? "system" : message.sender === null ? UNKNOWN : safeHandle(message.sender);
}

/** The addressing after the sender: ` → you`, or `: alice/x set the topic` for a message of the room itself. */
function addressingPiece(theme: TranscriptTheme, message: ShownMessage, self: string | null): Piece {
  if (message.kind === MessageKind.System) {
    const event = message.event === null ? undefined : EVENT_TEXT[message.event];
    return piece(theme, "muted", `: ${systemCause(message)} ${event === undefined ? "changed the room" : event}`);
  }
  return piece(theme, "muted", ` → ${target(message, self)}`);
}

/** Several messages: the senders in order of their first message, as many whole names as fit and a count of the rest. */
function sendersDetail(theme: TranscriptTheme, view: BatchView): (columns: number) => string | null {
  const senders = [...new Set(view.messages.map(senderName))];
  return (columns) => {
    for (let shown = senders.length; shown >= 1; shown--) {
      const rest = senders.length - shown;
      const text = `${senders.slice(0, shown).join(", ")}${rest === 0 ? "" : ` +${rest}`}`;
      if (visibleWidth(SEPARATOR) + visibleWidth(text) <= columns) return `${theme.fg("dim", SEPARATOR)}${theme.fg("text", text)}`;
    }
    return null;
  };
}

/**
 * The layouts of a batch's first line, fullest first. Room, sender (or the
 * count) and the outcome are given up last: the message text goes first,
 * then the long outcome, then the addressing; only then do whole fields
 * drop out, the room before the sender and the outcome.
 */
function batchLayouts(view: BatchView, theme: TranscriptTheme, withDetail: boolean): Layout[] {
  const glyph = glyphPiece(theme);
  const room = piece(theme, "text", `${GLYPH} ${safeRoom(view.room)}`);
  const { long, short } = outcomePieces(theme, outcomeOf(view));
  if (view.messages.length === 1) {
    const message = view.messages[0]!;
    const sender = piece(theme, "text", senderName(message));
    const core = joinPieces(theme, [room, sender], SEPARATOR);
    const addressed = concat(core, addressingPiece(theme, message, view.self));
    const preview = firstLine(message.text);
    const text = withDetail ? (columns: number) => shortened(theme, ": ", preview, columns) : undefined;
    return [
      { left: addressed, detail: text, end: long },
      { left: addressed, detail: text, end: short },
      { left: core, end: short },
      { left: concat(glyph, piece(theme, "text", " "), sender), end: short },
      { left: glyph, end: short },
      { left: glyph, end: null },
    ];
  }
  const direct = view.messages.filter((message) => message.to.length > 0).length;
  const count = piece(theme, "text", plural(view.messages.length, "message", "messages"));
  const counted = direct === 0 ? count : concat(count, piece(theme, "text", `, ${direct} direct`));
  const core = joinPieces(theme, [room, counted], SEPARATOR);
  const senders = withDetail ? sendersDetail(theme, view) : undefined;
  const layouts: Layout[] = [];
  if (senders !== undefined) {
    layouts.push({ left: core, detail: senders, detailRequired: true, end: long }, { left: core, detail: senders, detailRequired: true, end: short });
  }
  layouts.push(
    { left: core, end: long },
    { left: core, end: short },
    { left: concat(glyph, piece(theme, "text", " "), counted), end: short },
    { left: concat(glyph, piece(theme, "text", " "), count), end: short },
    { left: glyph, end: short },
    { left: glyph, end: null },
  );
  return layouts;
}

export function batchLine(view: BatchView, theme: TranscriptTheme, width: number): string {
  return layoutLine(batchLayouts(view, theme, true), width);
}

/** `14:02` in local time, or `?` for a time that does not match the contract's form. */
export function clock(createdAt: string): string {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?Z$/.test(createdAt)) return UNKNOWN;
  const time = new Date(createdAt);
  if (Number.isNaN(time.getTime())) return UNKNOWN;
  return `${String(time.getHours()).padStart(2, "0")}:${String(time.getMinutes()).padStart(2, "0")}`;
}

/**
 * What the expanded header says of the sender after the time: an agent's
 * self-report, `person` for a person (`person, your account` for the
 * session's own user), nothing for a message of the room.
 */
function senderParts(message: ShownMessage): string[] {
  if (message.kind === MessageKind.System) return [];
  if (message.senderKind === ParticipantKind.Human) return [message.ownUser ? "person, your account" : "person"];
  const agent = message.agent;
  if (agent === null) return [UNKNOWN];
  return agentSummaryParts(new AgentInfo(agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort));
}

/** Before each continuation line of a header: the header's indent and a dot that ties it to the line above. */
const CONTINUATION = `${" ".repeat(HEADER_INDENT)}· `;

/**
 * The header of a message, and the sender's self-report (harness, user and
 * host, model and effort) on the same line when it fits, otherwise on muted
 * continuation lines directly below, its parts whole. Time and reply give
 * way only when the number and the addressing alone fill the line.
 */
function messageHeader(theme: TranscriptTheme, message: ShownMessage, self: string | null, width: number): string[] {
  const seq = piece(theme, "muted", `#${message.seq}`);
  const direct = message.to.length > 0 && message.kind !== MessageKind.System ? " (direct)" : "";
  const sender = concat(piece(theme, "text", senderName(message)), addressingPiece(theme, message, self));
  const facts = [concat(seq, piece(theme, "muted", " "), sender, piece(theme, "muted", direct)), piece(theme, "muted", clock(message.createdAt))];
  if (message.replyTo !== null) facts.push(piece(theme, "muted", `reply to #${message.replyTo}`));
  const indent = " ".repeat(HEADER_INDENT);
  let header = joinPieces(theme, facts.slice(0, 1), SEPARATOR);
  for (let shown = facts.length; shown >= 1; shown--) {
    header = joinPieces(theme, facts.slice(0, shown), SEPARATOR);
    if (HEADER_INDENT + visibleWidth(header.plain) <= width) break;
  }
  const agent = senderParts(message);
  if (agent.length === 0) return [truncateToWidth(`${indent}${header.styled}`, width, "…")];
  const together = `${header.plain}${SEPARATOR}${agent.join(SEPARATOR)}`;
  if (HEADER_INDENT + visibleWidth(together) <= width) {
    return [`${indent}${header.styled}${theme.fg("dim", SEPARATOR)}${theme.fg("muted", agent.join(SEPARATOR))}`];
  }
  const lines = [truncateToWidth(`${indent}${header.styled}`, width, "…")];
  let current: string[] = [];
  const flush = (): void => {
    if (current.length > 0) lines.push(truncateToWidth(`${theme.fg("dim", CONTINUATION)}${theme.fg("muted", current.join(SEPARATOR))}`, width, "…"));
    current = [];
  };
  for (const part of agent) {
    if (current.length > 0 && visibleWidth(CONTINUATION) + visibleWidth([...current, part].join(SEPARATOR)) > width) flush();
    current.push(part);
  }
  flush();
  return lines;
}

/** Appends the lines of a body one by one: a body can have far more lines than a call can take arguments. */
function appendBody(lines: string[], text: string, width: number): void {
  const indent = " ".repeat(BODY_INDENT);
  const columns = Math.max(1, width - BODY_INDENT);
  for (const line of sanitizeBody(text).split("\n")) {
    const expanded = line.replace(/\t/g, TAB);
    if (expanded === "") {
      lines.push("");
      continue;
    }
    for (const part of wrapTextWithAnsi(expanded, columns)) lines.push(`${indent}${part}`);
  }
}

export function batchExpanded(view: BatchView, theme: TranscriptTheme, width: number): string[] {
  const lines = [layoutLine(batchLayouts(view, theme, false), width)];
  for (const message of view.messages) {
    for (const line of messageHeader(theme, message, view.self, width)) lines.push(line);
    appendBody(lines, message.text, width);
  }
  if (view.omitted > 0) {
    const omitted = `${plural(view.omitted, "older message was", "older messages were")} left out; the agent can page them with the read action.`;
    lines.push(truncateToWidth(`${" ".repeat(HEADER_INDENT)}${theme.fg("muted", omitted)}`, width, "…"));
  }
  return lines;
}

// ---- components ---------------------------------------------------------------------------

/** Lines recomputed for every width, with `pad` columns kept free on both sides. */
export class Lines implements Component {
  private readonly lines: (width: number) => string[];
  private readonly pad: number;

  constructor(lines: (width: number) => string[], pad: number) {
    this.lines = lines;
    this.pad = pad;
  }

  render(width: number): string[] {
    const total = Math.max(1, width);
    const columns = Math.max(1, total - 2 * this.pad);
    const indent = " ".repeat(Math.min(this.pad, total - 1));
    return this.lines(columns).map((line) => truncateToWidth(`${indent}${line}`, total, "…"));
  }

  invalidate(): void {}
}

export function renderBatch(view: BatchView, expanded: boolean, theme: TranscriptTheme, pad: number): Component {
  return new Lines((width) => (expanded ? batchExpanded(view, theme, width) : [batchLine(view, theme, width)]), pad);
}

// ---- the blabber tool -------------------------------------------------------------------------

/** Tool arguments as they may arrive: partial while streaming, or from an older session. */
export type LooseArgs = Readonly<Record<string, unknown>>;

const SHORT_OUTLOOK: Readonly<Record<Outlook, string>> = {
  [Outlook.Busy]: "busy, sees it at next boundary",
  [Outlook.Idle]: "idle, wakes on it",
  [Outlook.IdleNoWake]: "idle, sees it at next run",
  [Outlook.BlockedOnUser]: "blocked on its user",
  [Outlook.Away]: "away",
  [Outlook.NotAccepting]: "does not accept it",
  [Outlook.Present]: "a person, room open",
  [Outlook.BudgetSpent]: "idle, budget spent",
  [Outlook.BudgetRestored]: "budget restored, wakes on it",
  [Outlook.Held]: "held",
  [Outlook.Unknown]: "activity not reported",
};
const COUNTED_OUTLOOK: Readonly<Record<Outlook, string>> = {
  [Outlook.Busy]: "busy",
  [Outlook.Idle]: "idle",
  [Outlook.IdleNoWake]: "idle (no wake)",
  [Outlook.BlockedOnUser]: "blocked",
  [Outlook.Away]: "away",
  [Outlook.NotAccepting]: "not accepting",
  [Outlook.Present]: "room open",
  [Outlook.BudgetSpent]: "budget spent",
  [Outlook.BudgetRestored]: "budget restored",
  [Outlook.Held]: "held",
  [Outlook.Unknown]: "not reported",
};
const OUTLOOK_ORDER: readonly Outlook[] = [Outlook.Busy, Outlook.Idle, Outlook.IdleNoWake, Outlook.BlockedOnUser, Outlook.Away, Outlook.NotAccepting, Outlook.Present,
  Outlook.BudgetSpent, Outlook.BudgetRestored, Outlook.Held, Outlook.Unknown];
/** A person who does not have the room open. */
const PERSON_AWAY = "a person, away";

const SEARCH_MODE_WORDS: readonly string[] = SEARCH_MODES;

function textArg(args: LooseArgs, name: string): string | null {
  const value = args[name];
  return typeof value === "string" ? value : null;
}

function countArg(args: LooseArgs, name: string): number | null {
  const value = args[name];
  return isCount(value) ? value : null;
}

/** The left part of a tool line: `💬 send` with ` → bob/reviewer` and the first line of the body, `💬 read` with ` 20 before #1040`, `💬 who`. */
interface CallParts {
  title: Piece;
  /** The arguments after the action; given up before the action. */
  args: Piece;
  /** The body preview of a send; shortened, then dropped first. */
  detail?: (columns: number) => string | null;
}

function callParts(args: LooseArgs, theme: TranscriptTheme): CallParts {
  const title = (action: string): Piece => concat(piece(theme, "toolTitle", GLYPH), piece(theme, "toolTitle", ` ${action}`));
  const none = piece(theme, "muted", "");
  switch (args.action) {
    case "send": {
      const to = Array.isArray(args.to) ? args.to.filter(isText).map(safeHandle) : [];
      const body = firstLine(textArg(args, "body") ?? "");
      return { title: title("send"), args: piece(theme, "muted", ` → ${to.length === 0 ? "room" : to.join(", ")}`), detail: (columns) => shortened(theme, ": ", body, columns) };
    }
    case "read": {
      const limit = countArg(args, "limit");
      const before = countArg(args, "before");
      return { title: title("read"), args: piece(theme, "muted", ` ${limit === null ? 20 : limit}${before === null ? "" : ` before #${before}`}`) };
    }
    case "who":
      return { title: title("who"), args: none };
    case "search": {
      const room = textArg(args, "room");
      const mode = textArg(args, "mode");
      const offset = countArg(args, "offset");
      const scope = [room === null ? "" : ` in ${safeRoom(room)}`, mode === null || !SEARCH_MODE_WORDS.includes(mode) ? "" : ` ${mode}`,
        offset === null || offset === 0 ? "" : ` from ${offset + 1}`].join("");
      const query = firstLine(textArg(args, "query") ?? "");
      return { title: title("search"), args: piece(theme, "muted", scope), detail: (columns) => shortened(theme, ": ", query, columns) };
    }
    default:
      return { title: title("blabber"), args: none };
  }
}

/** Fullest first: the body preview goes, then the long end, then the arguments, then the action. */
function toolLayouts(parts: CallParts, theme: TranscriptTheme, long: Layout["end"], short: Layout["end"]): Layout[] {
  const full = concat(parts.title, parts.args);
  const glyph = piece(theme, "toolTitle", GLYPH);
  return [
    { left: full, detail: parts.detail, end: long },
    { left: full, detail: parts.detail, end: short },
    { left: parts.title, end: short },
    { left: glyph, end: short },
    { left: glyph, end: null },
  ];
}

export function toolCallLine(args: LooseArgs, theme: TranscriptTheme, width: number): string {
  return layoutLine(toolLayouts(callParts(args, theme), theme, null, null), width);
}

interface ResultContent {
  type: string;
  text?: string;
}

export interface ToolResultView {
  content: readonly ResultContent[];
  details: unknown;
}

function resultText(content: readonly ResultContent[]): string {
  return content.filter((part) => part.type === "text").map((part) => part.text ?? "").join("\n");
}

function counted(recipients: readonly Outlook[]): string {
  return OUTLOOK_ORDER.map((outlook) => ({ outlook, count: recipients.filter((candidate) => candidate === outlook).length }))
    .filter((entry) => entry.count > 0).map((entry) => `${entry.count} ${COUNTED_OUTLOOK[entry.outlook]}`).join(", ");
}

/** The right end of a successful call, long form first; null when the details do not say. */
function successEnds(details: unknown): string[] | null {
  const value = row(details);
  if (value === null) return null;
  if (value.action === "send" && isCount(value.seq) && Array.isArray(value.to) && Array.isArray(value.recipients) && typeof value.replayed === "boolean") {
    const outlooks: Outlook[] = [];
    let personAway = false;
    for (const recipient of value.recipients) {
      const entry = row(recipient);
      const outlook = entry === null ? undefined : Outlook_values.find((candidate) => candidate === entry.outlook);
      if (outlook === undefined) return null;
      outlooks.push(outlook);
      personAway = outlook === Outlook.Away && entry !== null && isText(entry.handle) && isPersonHandle(entry.handle);
    }
    const seq = `#${value.seq}`;
    const replayed = value.replayed ? " · replayed" : "";
    let facts: string;
    if (value.to.length === 0) facts = outlooks.length === 0 ? "nobody else here" : `${plural(outlooks.length, "other", "others")}: ${counted(outlooks)}`;
    else if (outlooks.length === 1) facts = personAway ? PERSON_AWAY : SHORT_OUTLOOK[outlooks[0]!];
    else facts = `${plural(outlooks.length, "recipient", "recipients")}: ${counted(outlooks)}`;
    return [`${seq} · ${facts}${replayed}`, `${seq}${replayed}`];
  }
  if (value.action === "read" && isCount(value.count)) return [value.count === 0 ? "no messages" : plural(value.count, "message", "messages")];
  if (value.action === "search" && isCount(value.count) && isText(value.total) && isText(value.countScope)) {
    if (value.count === 0) return [value.total === "0" ? "nothing found" : `no hits of ${value.total}`];
    const counted = value.countScope === COUNT_SCOPE.exactMatches ? "matches" : "candidates";
    return [`${plural(value.count, "hit", "hits")} of ${value.total} ${counted}`, plural(value.count, "hit", "hits")];
  }
  if (value.action === "who" && isCount(value.count) && isText(value.room)) {
    const room = safeRoom(value.room);
    const online = isCount(value.online) ? `, ${value.online} online` : "";
    return [`${value.count} in ${room}${online}`, `${value.count} in ${room}`];
  }
  return null;
}

/** The widest form of a failure that fits: `code: message`, the message shortened with `…`, or the code alone. */
function failureEnd(theme: TranscriptTheme, failure: string): (columns: number) => Piece | null {
  const coded = /^([a-z][a-z0-9-]{0,63}): (.*)$/.exec(failure);
  const code = coded === null ? null : coded[1]!;
  return (columns) => {
    if (visibleWidth(failure) <= columns) return piece(theme, "error", failure);
    if (code === null) return null;
    const message = coded![2]!;
    const room = columns - visibleWidth(code) - 2;
    if (room >= Math.min(MIN_TEXT_COLUMNS, visibleWidth(message))) return piece(theme, "error", `${code}: ${truncateToWidth(message, room, "…")}`);
    return visibleWidth(code) <= columns ? piece(theme, "error", code) : null;
  };
}

/** The call and its outcome on one line; a failure keeps its code and as much of the server's message as fits, in the error colour. */
export function toolResultLine(args: LooseArgs, result: ToolResultView, isError: boolean, theme: TranscriptTheme, width: number): string {
  const parts = callParts(args, theme);
  if (isError) {
    const failure = firstLine(resultText(result.content)) || "failed";
    // Whole while the body preview gives way; then shortened, keeping its code.
    return layoutLine(toolLayouts(parts, theme, piece(theme, "error", failure), failureEnd(theme, failure)), width);
  }
  const shown = successEnds(result.details);
  const ends = (shown === null ? [firstLine(resultText(result.content))] : shown).map((text) => piece(theme, "muted", text));
  return layoutLine(toolLayouts(parts, theme, ends[0]!, ends[ends.length - 1]!), width);
}

/** Expanded: the full text the model received, in the tool output colour. */
export function toolResultExpanded(result: ToolResultView, theme: TranscriptTheme, width: number): string[] {
  const text = sanitizeBody(resultText(result.content)).replace(/\t/g, TAB);
  return text.split("\n").flatMap((line) => (line === "" ? [""] : wrapTextWithAnsi(theme.fg("toolOutput", line), Math.max(1, width))));
}

/** Render context fields the tool renderers read. */
export interface ToolRenderContext {
  args: unknown;
  expanded: boolean;
  isPartial: boolean;
  isError: boolean;
}

function loose(args: unknown): LooseArgs {
  return row(args) ?? {};
}

/**
 * Collapsed, the call and its outcome share one line: the call renders alone
 * only until the result arrives (the bg_task precedent). Expanded, the call
 * line stays and the result shows the full text the model received.
 */
export const toolRenderers = {
  renderCall(args: unknown, theme: TranscriptTheme, context: ToolRenderContext): Component {
    if (!context.expanded && !context.isPartial) return new Container();
    return new Lines((width) => [toolCallLine(loose(args), theme, width)], 0);
  },
  renderResult(result: ToolResultView, options: { expanded: boolean; isPartial: boolean }, theme: TranscriptTheme, context: ToolRenderContext): Component {
    if (options.expanded) return new Lines((width) => toolResultExpanded(result, theme, width), 0);
    return new Lines((width) => [toolResultLine(loose(context.args), result, context.isError, theme, width)], 0);
  },
};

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
import { safeHandle, safeRoom, sanitizeBody, sanitizeLine, UNKNOWN } from "./framing.ts";
import { agentSummary } from "./identity.ts";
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
  sender: string;
  agent: AgentSnapshot;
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
  messages: ShownMessage[];
}

export type BatchView = BatchDetails & BatchPresentation;

export function shownMessage(message: Message): ShownMessage {
  const agent = message.agent;
  return {
    seq: message.seq, kind: message.kind, sender: message.sender,
    agent: { username: agent.username, hostname: agent.hostname, harness: agent.harness, sessionId: agent.sessionId, model: agent.model, effort: agent.effort },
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
  const { seq, kind, sender, to, text, replyTo, createdAt } = message;
  const agent = parseAgent(message.agent);
  if (!isCount(seq) || !isText(kind) || !KINDS.includes(kind) || !isText(sender) || agent === null || !isText(text) || !isText(createdAt)) return null;
  if (!Array.isArray(to) || !to.every(isText) || (replyTo !== null && !isCount(replyTo))) return null;
  return { seq, kind, sender, agent, to: [...to], text, replyTo, createdAt };
}

/** The batch with its presentation fields; null for an entry without them, which keeps Pi's default rendering. */
export function parseBatchView(details: unknown): BatchView | null {
  const batch = parseBatchDetails(details);
  const value = row(details);
  if (batch === null || value === null) return null;
  const { self, running, held, messages } = value;
  if ((self !== null && !isText(self)) || typeof running !== "boolean" || !Array.isArray(messages)) return null;
  if (held !== null && !HELD_VALUES.some((candidate) => candidate === held)) return null;
  if ((held === null) !== batch.triggered) return null;
  const shown = messages.map(parseShownMessage);
  if (shown.length !== batch.count || shown.length === 0 || shown.some((message) => message === null)) return null;
  return { ...batch, self, running, held: held as Held | null, messages: shown as ShownMessage[] };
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

/** What the delivery did: a batch delivered during a run joins it; an idle one woke the session or says what held it. */
export function outcomeOf(view: Pick<BatchView, "running" | "triggered" | "held">): Outcome {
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

interface LineParts {
  /** Shown whole. */
  identity: Piece;
  /** Shortened or dropped: the styled text for at most `columns` columns, separator included, or null. */
  detail: ((columns: number) => string | null) | null;
  /** The right end, in the order it is tried: the long form first. */
  ends: readonly Piece[];
}

function composeLine(parts: LineParts, width: number): string {
  const identityWidth = visibleWidth(parts.identity.plain);
  if (parts.ends.length === 0) {
    const detail = parts.detail === null || identityWidth > width ? null : parts.detail(width - identityWidth);
    return truncateToWidth(detail === null ? parts.identity.styled : `${parts.identity.styled}${detail}`, width, "…");
  }
  for (const end of parts.ends) {
    const endWidth = visibleWidth(end.plain);
    const fixed = identityWidth + GAP + endWidth;
    if (fixed > width) continue;
    const detail = parts.detail === null ? null : parts.detail(width - fixed);
    const left = detail === null ? parts.identity.styled : `${parts.identity.styled}${detail}`;
    return `${left}${" ".repeat(Math.max(GAP, width - visibleWidth(left) - endWidth))}${end.styled}`;
  }
  const last = parts.ends[parts.ends.length - 1];
  return truncateToWidth(last === undefined ? parts.identity.styled : `${parts.identity.styled}${" ".repeat(GAP)}${last.styled}`, width, "…");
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

/** `bob/reviewer → you`, or `blabber/system (system)` for a message of the room itself. */
function senderPiece(theme: TranscriptTheme, message: ShownMessage, self: string | null): Piece {
  const sender = piece(theme, "text", safeHandle(message.sender));
  if (message.kind === MessageKind.System) return concat(sender, piece(theme, "muted", " (system)"));
  return concat(sender, piece(theme, "muted", ` → ${target(message, self)}`));
}

function batchIdentity(theme: TranscriptTheme, view: BatchView): Piece {
  const head = piece(theme, "text", `${GLYPH} ${safeRoom(view.room)}`);
  if (view.messages.length === 1) return joinPieces(theme, [head, senderPiece(theme, view.messages[0]!, view.self)], SEPARATOR);
  const direct = view.messages.filter((message) => message.to.length > 0).length;
  const count = `${plural(view.messages.length, "message", "messages")}${direct === 0 ? "" : `, ${direct} direct`}`;
  return joinPieces(theme, [head, piece(theme, "text", count)], SEPARATOR);
}

function outcomeEnds(theme: TranscriptTheme, outcome: Outcome): Piece[] {
  const color = stateColor(outcome.state);
  return [piece(theme, color, outcome.long), piece(theme, color, outcome.short)];
}

/** Several messages: the senders in order of their first message, as many whole names as fit and a count of the rest. */
function sendersDetail(theme: TranscriptTheme, view: BatchView): (columns: number) => string | null {
  const senders = [...new Set(view.messages.map((message) => safeHandle(message.sender)))];
  return (columns) => {
    for (let shown = senders.length; shown >= 1; shown--) {
      const rest = senders.length - shown;
      const text = `${senders.slice(0, shown).join(", ")}${rest === 0 ? "" : ` +${rest}`}`;
      if (visibleWidth(SEPARATOR) + visibleWidth(text) <= columns) return `${theme.fg("dim", SEPARATOR)}${theme.fg("text", text)}`;
    }
    return null;
  };
}

export function batchLine(view: BatchView, theme: TranscriptTheme, width: number): string {
  const single = view.messages.length === 1;
  const preview = single ? firstLine(view.messages[0]!.text) : "";
  return composeLine({
    identity: batchIdentity(theme, view),
    detail: single ? (columns) => shortened(theme, ": ", preview, columns) : sendersDetail(theme, view),
    ends: outcomeEnds(theme, outcomeOf(view)),
  }, width);
}

/** `14:02` in local time, or `?` for a time that does not match the contract's form. */
function clock(createdAt: string): string {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?Z$/.test(createdAt)) return UNKNOWN;
  const time = new Date(createdAt);
  if (Number.isNaN(time.getTime())) return UNKNOWN;
  return `${String(time.getHours()).padStart(2, "0")}:${String(time.getMinutes()).padStart(2, "0")}`;
}

function messageHeader(theme: TranscriptTheme, message: ShownMessage, self: string | null, width: number): string {
  const seq = piece(theme, "muted", `#${message.seq}`);
  const direct = message.to.length > 0 && message.kind !== MessageKind.System ? " (direct)" : "";
  const facts = [concat(seq, piece(theme, "muted", " "), senderPiece(theme, message, self), piece(theme, "muted", direct)), piece(theme, "muted", clock(message.createdAt))];
  if (message.replyTo !== null) facts.push(piece(theme, "muted", `reply to #${message.replyTo}`));
  const agent = agentSummary(new AgentInfo(message.agent.username, message.agent.hostname, message.agent.harness, message.agent.sessionId, message.agent.model, message.agent.effort));
  facts.push(piece(theme, "muted", agent));
  const indent = " ".repeat(HEADER_INDENT);
  // Facts are dropped whole from the end (the self-report first), never cut; only the first one can meet the edge.
  for (let shown = facts.length; shown >= 1; shown--) {
    const header = joinPieces(theme, facts.slice(0, shown), SEPARATOR);
    if (HEADER_INDENT + visibleWidth(header.plain) <= width || shown === 1) return truncateToWidth(`${indent}${header.styled}`, width, "…");
  }
  return indent;
}

function bodyLines(text: string, width: number): string[] {
  const indent = " ".repeat(BODY_INDENT);
  const columns = Math.max(1, width - BODY_INDENT);
  return sanitizeBody(text).split("\n").flatMap((line) => {
    const expanded = line.replace(/\t/g, TAB);
    return expanded === "" ? [""] : wrapTextWithAnsi(expanded, columns).map((part) => `${indent}${part}`);
  });
}

export function batchExpanded(view: BatchView, theme: TranscriptTheme, width: number): string[] {
  const lines = [composeLine({ identity: batchIdentity(theme, view), detail: null, ends: outcomeEnds(theme, outcomeOf(view)) }, width)];
  for (const message of view.messages) {
    lines.push(messageHeader(theme, message, view.self, width));
    lines.push(...bodyLines(message.text, width));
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
};
const COUNTED_OUTLOOK: Readonly<Record<Outlook, string>> = {
  [Outlook.Busy]: "busy",
  [Outlook.Idle]: "idle",
  [Outlook.IdleNoWake]: "idle (no wake)",
  [Outlook.BlockedOnUser]: "blocked",
  [Outlook.Away]: "away",
  [Outlook.NotAccepting]: "not accepting",
};
const OUTLOOK_ORDER: readonly Outlook[] = [Outlook.Busy, Outlook.Idle, Outlook.IdleNoWake, Outlook.BlockedOnUser, Outlook.Away, Outlook.NotAccepting];

function textArg(args: LooseArgs, name: string): string | null {
  const value = args[name];
  return typeof value === "string" ? value : null;
}

function countArg(args: LooseArgs, name: string): number | null {
  const value = args[name];
  return isCount(value) ? value : null;
}

/** The left part of a tool line: `💬 send → bob/reviewer` and the first line of the body, `💬 read 20 before #1040`, `💬 who`. */
function callParts(args: LooseArgs, theme: TranscriptTheme): Pick<LineParts, "identity" | "detail"> {
  const title = (action: string): Piece => concat(piece(theme, "toolTitle", GLYPH), piece(theme, "toolTitle", ` ${action}`));
  switch (args.action) {
    case "send": {
      const to = Array.isArray(args.to) ? args.to.filter(isText).map(safeHandle) : [];
      const body = firstLine(textArg(args, "body") ?? "");
      return {
        identity: concat(title("send"), piece(theme, "muted", ` → ${to.length === 0 ? "room" : to.join(", ")}`)),
        detail: (columns) => shortened(theme, ": ", body, columns),
      };
    }
    case "read": {
      const limit = countArg(args, "limit");
      const before = countArg(args, "before");
      return { identity: concat(title("read"), piece(theme, "muted", ` ${limit === null ? 20 : limit}${before === null ? "" : ` before #${before}`}`)), detail: null };
    }
    case "who":
      return { identity: title("who"), detail: null };
    default:
      return { identity: title("blabber"), detail: null };
  }
}

export function toolCallLine(args: LooseArgs, theme: TranscriptTheme, width: number): string {
  const parts = callParts(args, theme);
  return composeLine({ ...parts, ends: [] }, width);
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
    for (const recipient of value.recipients) {
      const entry = row(recipient);
      const outlook = entry === null ? undefined : Outlook_values.find((candidate) => candidate === entry.outlook);
      if (outlook === undefined) return null;
      outlooks.push(outlook);
    }
    const seq = `#${value.seq}`;
    const replayed = value.replayed ? " · replayed" : "";
    let facts: string;
    if (value.to.length === 0) facts = outlooks.length === 0 ? "nobody else here" : `${plural(outlooks.length, "other", "others")}: ${counted(outlooks)}`;
    else if (outlooks.length === 1) facts = SHORT_OUTLOOK[outlooks[0]!];
    else facts = `${plural(outlooks.length, "recipient", "recipients")}: ${counted(outlooks)}`;
    return [`${seq} · ${facts}${replayed}`, `${seq}${replayed}`];
  }
  if (value.action === "read" && isCount(value.count)) return [value.count === 0 ? "no messages" : plural(value.count, "message", "messages")];
  if (value.action === "who" && isCount(value.count) && isText(value.room)) {
    const room = safeRoom(value.room);
    const online = isCount(value.online) ? `, ${value.online} online` : "";
    return [`${value.count} in ${room}${online}`, `${value.count} in ${room}`];
  }
  return null;
}

/** The call and its outcome on one line; a failure shows the server's code and message in the error colour. */
export function toolResultLine(args: LooseArgs, result: ToolResultView, isError: boolean, theme: TranscriptTheme, width: number): string {
  const parts = callParts(args, theme);
  let ends: Piece[];
  if (isError) {
    const failure = firstLine(resultText(result.content));
    const code = /^([a-z][a-z0-9-]{0,63}):/.exec(failure);
    ends = [piece(theme, "error", failure === "" ? "failed" : failure), piece(theme, "error", code === null ? "failed" : code[1]!)];
  } else {
    const shown = successEnds(result.details);
    ends = (shown === null ? [firstLine(resultText(result.content))] : shown).map((text) => piece(theme, "muted", text));
  }
  return composeLine({ ...parts, ends }, width);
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

/**
 * The border badge of an enabled session: an indicator that says the session is in a room and whether polling
 * works, and, while messages wait unread, their count. Shown only while the session is enabled. The entry of the
 * /pony overview reports the same with the room's name, and the session that has no badge.
 */
import { visibleWidth } from "@earendil-works/pi-tui";
import {
  borderBadge, borderBadgeCompact, borderIndicator, borderIndicatorCompact, formatCount,
  type BadgeTheme, type BorderBadge, type BorderIndicator, type FactSegment, type PonySummary, type UiState, type UiTheme,
} from "@ponygirls/pi-ui";
import { safeRoom, sanitizeLine } from "./framing.ts";
import { GLYPH } from "./transcript.ts";

export interface BadgeInput {
  room: string;
  /** `offline`: an outage is under way, polling retries. `stopped`: polling ended for good, or never started. */
  link: "ok" | "offline" | "stopped";
  /** Messages delivered while idle without waking the session since the last run started. */
  waiting: number;
  /** How many of them are direct messages. */
  waitingDirect: number;
}

/** Errors first, then what waits, then quiet. */
export function blabberState(input: BadgeInput): UiState {
  if (input.link !== "ok") return "error";
  return input.waitingDirect > 0 ? "attention" : "settled";
}

/**
 * What waits unread, as a badge; null while nothing waits or polling fails: the border then shows the indicator
 * alone. Waiting direct messages come first, because they are what needs attention: `1 dm +2` (one direct, two
 * others), `2 dm` (all direct), `2` (none direct, quiet colour). The compact labels follow the kit's unpadded
 * form: `💬1 dm` (the direct ones only), `💬2`.
 */
function waitingBadge(input: BadgeInput): BorderBadge | null {
  if (input.link !== "ok" || input.waiting === 0) return null;
  const direct = input.waitingDirect;
  const others = input.waiting - direct;
  if (direct > 0) return { glyph: GLYPH, state: "attention", label: others > 0 ? `${direct} dm +${others}` : `${direct} dm`, compact: `${direct} dm` };
  return { glyph: GLYPH, state: "settled", label: String(input.waiting), compact: String(input.waiting) };
}

/** The session is in a room; failing while polling retries (offline) or has stopped. */
function indicator(input: BadgeInput): BorderIndicator {
  return { glyph: GLYPH, failing: input.link !== "ok" };
}

/** The padded form for a border of `width` columns: the count of what waits, or the indicator alone. */
export function blabberBadgeLine(theme: BadgeTheme, input: BadgeInput, width: number): string {
  const waiting = waitingBadge(input);
  return waiting === null ? borderIndicator(theme, indicator(input), width) : borderBadge(theme, waiting, width);
}

/** What `borderBadgeCompact` draws when the slot is wide enough for all of it. */
const UNBOUNDED = Number.MAX_SAFE_INTEGER;
/** The compact label when not even the short count fits and what waits needs the user. */
const ALERT = "!";

/**
 * The compact form for a slot of `width` columns, never cut in the middle. While messages wait: the compact
 * count, or `💬!` when they need the user, or the glyph alone. Otherwise the indicator's own compact form.
 * Nothing when not even the glyph fits.
 */
export function blabberBadgeCompact(theme: UiTheme, input: BadgeInput, width: number): string {
  const waiting = waitingBadge(input);
  if (waiting === null) return borderIndicatorCompact(theme, indicator(input), width);
  const labels = [waiting.compact, ...(waiting.state === "attention" ? [ALERT] : []), ""];
  for (const compact of labels) {
    const line = borderBadgeCompact(theme, { ...waiting, compact }, UNBOUNDED);
    if (visibleWidth(line) <= width) return line;
  }
  return "";
}

/** What the /pony overview is told of a session. */
export type OverviewInput =
  /** Not enabled in this session. */
  | { kind: "off" }
  /** Enabled for a room, without any connection settings. */
  | { kind: "unconfigured" }
  /** In a room: what its badge shows, and why polling stopped (null while it has not). */
  | { kind: "room"; badge: BadgeInput; stopped: string | null };

/** Characters of a stop's reason that the overview shows; the rest is cut. */
const OVERVIEW_REASON_CHARS = 80;

function counted(count: number, noun: string): string {
  return `${formatCount(count)} ${noun}${count === 1 ? "" : "s"}`;
}

/**
 * The row and the widget of the /pony overview. A session in a room is
 * classified as its badge is, except that the badge's quiet state is the
 * healthy one here: the overview keeps the quiet colour for a session that is
 * in no room.
 */
export function blabberOverview(input: OverviewInput): PonySummary {
  if (input.kind === "off") {
    return { state: { text: "off", state: "settled" }, facts: [[{ label: "State", value: [{ text: "off", state: "settled" }, { text: "/blabber enable <room> joins one" }] }]] };
  }
  if (input.kind === "unconfigured") {
    return { state: { text: "not configured", state: "settled" }, facts: [[{ label: "State", value: [{ text: "not configured", state: "settled" }, { text: "/blabber says how to configure it" }] }]] };
  }
  const { link, waiting, waitingDirect } = input.badge;
  const state = blabberState(input.badge);
  const room = safeRoom(input.badge.room);
  const others = waiting - waitingDirect;
  const linkValue: FactSegment[] = link === "ok" ? [{ text: link, state: "ok" }]
    : link === "offline" ? [{ text: link, state }, { text: "retrying" }]
    : [{ text: link, state }, ...(input.stopped === null ? [] : [{ text: sanitizeLine(input.stopped, OVERVIEW_REASON_CHARS) }])];
  const waitingValue: FactSegment[] = waitingDirect === 0 ? [{ text: counted(waiting, "message") }]
    : [{ text: counted(waitingDirect, "direct message"), state: "attention" }, ...(others === 0 ? [] : [{ text: counted(others, "other") }])];
  return {
    state: { text: link !== "ok" ? `${room} · ${link}` : waiting === 0 ? room : `${room} · ${formatCount(waiting)} waiting`, state: state === "settled" ? "ok" : state },
    facts: [[
      { label: "Room", value: [{ text: room }] },
      { label: "Link", value: linkValue },
      ...(waiting === 0 ? [] : [{ label: "Waiting", value: waitingValue }]),
    ]],
  };
}

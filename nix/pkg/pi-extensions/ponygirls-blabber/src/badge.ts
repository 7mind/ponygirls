/**
 * The border badge of an enabled session: the room, what waits unread, and
 * whether polling works. Shown only while the session is enabled. The entry
 * of the /pony overview reports the same, and the session that has no badge.
 */
import { visibleWidth } from "@earendil-works/pi-tui";
import { borderBadgeCompact, formatCount, type BorderBadge, type FactSegment, type PonySummary, type UiTheme } from "@ponygirls/pi-ui";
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

/**
 * Errors first, then what waits, then quiet. Waiting direct messages come
 * first, because they are what needs attention: `1 dm +2` (one direct, two
 * others), `2 dm` (all direct), `2` (none direct, quiet colour). The compact
 * labels follow the kit's unpadded form: `💬1 dm` (the direct ones only),
 * `💬2`, `💬off` (offline and stopped alike).
 */
export function blabberBadge(input: BadgeInput): BorderBadge {
  const room = safeRoom(input.room);
  if (input.link === "stopped") return { glyph: GLYPH, state: "error", label: `${room} · stopped`, compact: "off" };
  if (input.link === "offline") return { glyph: GLYPH, state: "error", label: `${room} · offline`, compact: "off" };
  const direct = input.waitingDirect;
  const others = input.waiting - direct;
  if (direct > 0) {
    const label = others > 0 ? `${direct} dm +${others}` : `${direct} dm`;
    return { glyph: GLYPH, state: "attention", label: `${room} · ${label}`, compact: `${direct} dm` };
  }
  if (input.waiting > 0) return { glyph: GLYPH, state: "settled", label: `${room} · ${input.waiting}`, compact: String(input.waiting) };
  return { glyph: GLYPH, state: "settled", label: room, compact: "" };
}

/** What `borderBadgeCompact` draws when the slot is wide enough for all of it. */
const UNBOUNDED = Number.MAX_SAFE_INTEGER;
/** The compact label when not even the short one fits a state that needs the user. */
const ALERT = "!";

/**
 * The compact form for a slot of `width` columns, never cut in the middle:
 * the compact label, or `💬!` for a state that needs the user (attention or
 * error), or the glyph alone; nothing when not even that fits.
 */
export function blabberBadgeCompact(theme: UiTheme, badge: BorderBadge, width: number): string {
  const labels = [badge.compact, ...(badge.state === "attention" || badge.state === "error" ? [ALERT] : []), ""];
  for (const compact of labels) {
    const line = borderBadgeCompact(theme, { ...badge, compact }, UNBOUNDED);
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
  const badge = blabberBadge(input.badge);
  const room = safeRoom(input.badge.room);
  const others = waiting - waitingDirect;
  const linkValue: FactSegment[] = link === "ok" ? [{ text: link, state: "ok" }]
    : link === "offline" ? [{ text: link, state: badge.state }, { text: "retrying" }]
    : [{ text: link, state: badge.state }, ...(input.stopped === null ? [] : [{ text: sanitizeLine(input.stopped, OVERVIEW_REASON_CHARS) }])];
  const waitingValue: FactSegment[] = waitingDirect === 0 ? [{ text: counted(waiting, "message") }]
    : [{ text: counted(waitingDirect, "direct message"), state: "attention" }, ...(others === 0 ? [] : [{ text: counted(others, "other") }])];
  return {
    state: { text: link !== "ok" ? `${room} · ${link}` : waiting === 0 ? room : `${room} · ${formatCount(waiting)} waiting`, state: badge.state === "settled" ? "ok" : badge.state },
    facts: [[
      { label: "Room", value: [{ text: room }] },
      { label: "Link", value: linkValue },
      ...(waiting === 0 ? [] : [{ label: "Waiting", value: waitingValue }]),
    ]],
  };
}

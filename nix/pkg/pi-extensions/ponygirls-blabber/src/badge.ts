/**
 * The border badge of an enabled session: the room, what waits unread, and
 * whether polling works. Shown only while the session is enabled.
 */
import { visibleWidth } from "@earendil-works/pi-tui";
import { borderBadgeCompact, type BorderBadge, type UiTheme } from "@ponygirls/pi-ui";
import { safeRoom } from "./framing.ts";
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

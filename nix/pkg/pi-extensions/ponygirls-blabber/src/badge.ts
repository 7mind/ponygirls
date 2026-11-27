/**
 * The border badge of an enabled session: the room, what waits unread, and
 * whether polling works. Shown only while the session is enabled.
 */
import type { BorderBadge } from "@ponygirls/pi-ui";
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

/** `3 dm` when every waiting message is direct, `3, 1 dm` when some are. */
function waitingLabel(waiting: number, direct: number): string {
  if (direct === 0) return String(waiting);
  return direct === waiting ? `${waiting} dm` : `${waiting}, ${direct} dm`;
}

/**
 * Errors first, then what waits, then quiet. The compact labels follow the
 * kit's unpadded form (`💬2`, `💬1 dm`, `💬off`): they are for a crowded
 * border, where every cell counts. Offline and stopped share `off` there.
 */
export function blabberBadge(input: BadgeInput): BorderBadge {
  const room = safeRoom(input.room);
  if (input.link === "stopped") return { glyph: GLYPH, state: "error", label: `${room} · stopped`, compact: "off" };
  if (input.link === "offline") return { glyph: GLYPH, state: "error", label: `${room} · offline`, compact: "off" };
  if (input.waiting > 0) {
    const label = waitingLabel(input.waiting, input.waitingDirect);
    return { glyph: GLYPH, state: input.waitingDirect > 0 ? "attention" : "settled", label: `${room} · ${label}`, compact: label };
  }
  return { glyph: GLYPH, state: "settled", label: room, compact: "" };
}

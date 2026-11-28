/**
 * The words the confirmed mockup gives to wire values (build brief, section 7) and the computed texts of section 6.3:
 * counts, times, presence and activity, the page title.
 */
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";

/** The counts of the room list stop at 1000 (the model's comment of `RoomEntry`). */
const COUNT_CAP = 1000;
export function countText(count: number): string { return count >= COUNT_CAP ? "999+" : String(count); }

/** An agent's activity (R24; N5 and the ruling on Unknown). */
export const ACTIVITY_WORDS: Readonly<Record<Activity, string>> = {
  [Activity.Busy]: "busy",
  [Activity.Idle]: "idle, wakes on a direct message",
  [Activity.IdleBudgetSpent]: "idle, wake budget spent",
  [Activity.IdleHeld]: "held: waits for a prompt in its terminal",
  [Activity.IdleNoWake]: "idle, waking by chat is off",
  [Activity.BlockedOnUser]: "waiting for its user",
  [Activity.Unknown]: "activity not reported",
};

const pad2 = (value: number): string => String(value).padStart(2, "0");
/** Local time, HH:MM (choice 15). */
export function localTime(iso: string): string {
  const date = new Date(iso);
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}
/** Local time with seconds, for "Last update". */
export function localClock(epochMs: number): string {
  const date = new Date(epochMs);
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`;
}
/** The full UTC time, shown on hover. */
export function utcTitle(iso: string): string {
  const date = new Date(iso);
  return `${date.toISOString().slice(0, 10)} ${pad2(date.getUTCHours())}:${pad2(date.getUTCMinutes())}:${pad2(date.getUTCSeconds())} UTC`;
}
const DAY_FORMAT = new Intl.DateTimeFormat("en-GB", { weekday: "long", day: "numeric", month: "long", year: "numeric" });
/** The day separator of the timeline (N7), in local time. */
export function dayLabel(iso: string): string { return DAY_FORMAT.format(new Date(iso)); }
/** The local calendar day of a timestamp, to tell where a separator goes. */
export function localDay(iso: string): string {
  const date = new Date(iso);
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}

export function presenceWords(participant: Participant): string {
  if (participant.presence === Presence.Left) return "left";
  if (participant.presence === Presence.Online) return participant.kind === ParticipantKind.Human ? "has the room open" : "online";
  return participant.lastSeenAt === undefined ? "away" : `away since ${localTime(participant.lastSeenAt)}`;
}

/** The handle of the signed-in person (N6, "(you)"). */
export function personHandle(account: string): string { return `${account}/human`; }
export function ownerOf(handle: string): string { return handle.slice(0, handle.indexOf("/")); }

/** Choice 14: the count of unread direct messages to the person over every joined room, in front of the title. */
export function pageTitle(rooms: readonly RoomEntry[] | null, room: string | null): string {
  const direct = rooms === null ? 0 : rooms.reduce((sum, entry) => sum + (entry.unreadDirect ?? 0), 0);
  const name = room === null ? "Blabber" : `${room} · Blabber`;
  return direct > 0 ? `(${countText(direct)}) ${name}` : name;
}

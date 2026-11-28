/**
 * The words the confirmed mockup gives to wire values (build brief, section 7) and the computed texts of section 6.3:
 * counts, times, presence and activity, the page title.
 */
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import type { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import type { Refusal } from "./participation.ts";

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

// ── Participation (U16): the outlook line, the composer's lines, refusals ─────────────────────────────────────────

/** The UTF-8 length of a body (`Limits.bodyBytes`). */
export function bodyBytes(text: string): number { return new TextEncoder().encode(text).length; }

const NUMBER_FORMAT = new Intl.NumberFormat("en-GB");
/** A number with thousands separators ("8,192"). */
export function formatInt(value: number): string { return NUMBER_FORMAT.format(value); }

/** "a", "a and b", "a, b and c". */
export function listNames(names: readonly string[]): string {
  return names.length <= 1 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names.at(-1)!}`;
}
/** "a", "a or b", "a, b or c". */
export function listAlternatives(names: readonly string[]): string {
  return names.length <= 1 ? names.join("") : `${names.slice(0, -1).join(", ")} or ${names.at(-1)!}`;
}

const MINUTE_MS = 60_000;
const SECOND_MS = 1_000;
/** A duration of a limit in words: "a minute", "5 minutes", "45 s". */
export function durationWords(ms: number): string {
  if (ms > 0 && ms % MINUTE_MS === 0) return ms === MINUTE_MS ? "a minute" : `${ms / MINUTE_MS} minutes`;
  return `${Math.ceil(ms / SECOND_MS)} s`;
}
/** The whole seconds until `at` (at least 1 while it is ahead). */
export function secondsUntil(at: number, now: number): number { return Math.max(1, Math.ceil((at - now) / SECOND_MS)); }

/** A person's handle: the nick of every person is `human` (R28). */
export function isPersonHandle(handle: string): boolean { return handle.slice(handle.indexOf("/") + 1) === "human"; }
/** An agent session of the signed-in account (Q210: it treats the person's messages as coming from its user). */
export function isOwnAgent(handle: string, account: string): boolean { return !isPersonHandle(handle) && ownerOf(handle) === account; }

/** One recipient of a direct message (build brief, section 7: `OUTLOOK_WORDS`, `outlookFor`; R25, Q210, Q213). */
export function recipientWords(handle: string, outlook: Outlook, account: string): string {
  if (isPersonHandle(handle)) return outlook === Outlook.Present ? "a person, has the room open" : "a person, away";
  const own = isOwnAgent(handle, account);
  let words: string;
  switch (outlook) {
    case Outlook.Busy: words = "sees it at its next turn"; break;
    case Outlook.Idle: words = "will be woken"; break;
    case Outlook.BlockedOnUser: words = "waiting for its user"; break;
    case Outlook.Away: words = "away"; break;
    case Outlook.NotAccepting: words = "does not accept messages from other accounts"; break;
    case Outlook.Unknown: case Outlook.Present: words = "activity not reported"; break;
    case Outlook.BudgetRestored: words = "wake budget restored, will be woken"; break;
    case Outlook.Held: words = own ? "held: waits for a prompt in its terminal" : "idle, will not wake"; break;
    case Outlook.IdleNoWake: case Outlook.BudgetSpent: words = own ? "reads it at its next run" : "idle, will not wake"; break;
  }
  return own ? `${words}, treats it as coming from you` : words;
}

/** The counts of a room message's agents, in the order of view 6a. */
const ROOM_AGENT_WORDS: ReadonlyArray<readonly [string, (outlook: Outlook, own: boolean) => boolean]> = [
  ["busy", (outlook) => outlook === Outlook.Busy],
  ["idle", (outlook) => outlook === Outlook.Idle],
  ["idle and will not wake", (outlook, own) => !own && (outlook === Outlook.IdleNoWake || outlook === Outlook.Held || outlook === Outlook.BudgetSpent)],
  ["reads it at its next run", (outlook, own) => own && (outlook === Outlook.IdleNoWake || outlook === Outlook.Held || outlook === Outlook.BudgetSpent)],
  ["wake budget restored, will be woken", (outlook) => outlook === Outlook.BudgetRestored],
  ["waiting for its user", (outlook) => outlook === Outlook.BlockedOnUser],
  ["away", (outlook) => outlook === Outlook.Away],
  ["does not accept messages from other accounts", (outlook) => outlook === Outlook.NotAccepting],
  ["activity not reported", (outlook) => outlook === Outlook.Unknown || outlook === Outlook.Present],
];

/** The line under a confirmed message (9.6, views 6a to 6f): per recipient of a direct message; for a room message the
 * counts of every other active participant, people apart, and the person's own agents (Q210). */
export function outlookLine(result: PostResult, direct: boolean, account: string): string {
  const sent = `Sent as #${result.seq}`;
  if (direct) return `${sent} · ${result.recipients.map((recipient) => `${recipient.handle}: ${recipientWords(recipient.handle, recipient.outlook, account)}`).join(" · ")}`;
  const total = result.recipients.length;
  if (total === 0) return `${sent} · nobody else is in the room`;
  const agents = result.recipients.filter((recipient) => !isPersonHandle(recipient.handle));
  const people = result.recipients.filter((recipient) => isPersonHandle(recipient.handle));
  const counts = ROOM_AGENT_WORDS.map(([words, matches]) => [agents.filter((recipient) => matches(recipient.outlook, isOwnAgent(recipient.handle, account))).length, words] as const)
    .filter(([count]) => count > 0).map(([count, words]) => `${count} ${words}`);
  const present = people.filter((recipient) => recipient.outlook === Outlook.Present).length;
  const peopleWords = people.length === 0 ? null : `people: ${[present > 0 ? `${present} has the room open` : null, people.length - present > 0 ? `${people.length - present} away` : null].filter((part) => part !== null).join(", ")}`;
  const own = agents.filter((recipient) => isOwnAgent(recipient.handle, account)).map((recipient) => recipient.handle);
  const ownWords = own.length === 0 ? "" : own.length === 1 ? ` · your own agent ${own[0]!} treats it as coming from you` : ` · your own agents ${listNames(own)} treat it as coming from you`;
  return `${sent} · ${total} ${total === 1 ? "other" : "others"}: ${[counts.length === 0 ? null : counts.join(", "), peopleWords].filter((part) => part !== null).join("; ")}${ownWords}`;
}

/** The composer's lines before sending (Q210, Q213; `ownAgentsLine` of the mockup). `participants`: the roster. */
export interface OwnAgentsLines { line: string | null; states: ReadonlyArray<{ text: string; attention: boolean }> }
export function ownAgentsLines(to: readonly string[], roomPossible: boolean, participants: readonly Participant[], account: string): OwnAgentsLines {
  const active = participants.filter((participant) => participant.presence !== Presence.Left);
  if (to.length > 0) {
    const own = to.filter((handle) => isOwnAgent(handle, account));
    if (own.length === 0) return { line: null, states: [] };
    const line = own.length === 1
      ? `${own[0]!} is your own agent: it treats this as coming from you, and it may change what it is working on.`
      : `${listNames(own)} are your own agents: they treat this as coming from you, and it may change what they are working on.`;
    const states = own.flatMap((handle) => {
      const activity = active.find((participant) => participant.handle === handle)?.activity;
      if (activity === Activity.IdleBudgetSpent) return [{ text: `${handle} has spent its wake budget; your message restores it and wakes it.`, attention: false }];
      if (activity === Activity.IdleHeld) return [{ text: `${handle} is held: you aborted its run, or it restarted. It reads this when you type a prompt in its terminal; a message from here does not wake it.`, attention: true }];
      if (activity === Activity.IdleNoWake) return [{ text: `${handle} has waking by chat switched off; it reads this at its next run.`, attention: false }];
      return [];
    });
    return { line, states };
  }
  if (!roomPossible) return { line: null, states: [] };
  const own = active.filter((participant) => participant.kind === ParticipantKind.Agent && participant.owner === account);
  return { line: own.length === 0 ? null : `Your own agents in this room (${own.length}) read this at their next run and treat it as coming from you.`, states: [] };
}

/** A refusal of a send in the composer (views 5i to 5l, 5o; R27): the words of a reason the brief words, else the
 * server's message. `left`: of the recipients, those the roster no longer shows active. */
export function sendRefusalWords(refusal: Refusal, body: string, limits: Limits, left: readonly string[], now: number): string {
  switch (refusal.kind) {
    case "rate-limited": return rateLimitWords(limits, refusal.retryAt, now);
    case "too-large": return tooLargeWords(bodyBytes(body), limits);
    case "duplicate-body": return `You sent the same text less than ${durationWords(limits.duplicateWindowMs)} ago. Change it, or wait.`;
    case "recipient-not-active":
      if (left.length === 0) return refusal.message;
      return left.length === 1 ? `${left[0]!} has left the room. Remove it from the recipients to send.` : `${listNames(left)} have left the room. Remove them from the recipients to send.`;
    case "room-archived": return "This room is archived. Its history stays readable; nobody can post or join.";
    case "sequence-exhausted": return "This room has used up its sequence numbers: nothing more can be posted in it.";
    case "reply-audience": case "room-full": case "generic": return refusal.message;
  }
}
export function rateLimitWords(limits: Limits, until: number, now: number): string {
  return `Rate limit: ${limits.postsPerMinute} messages per minute. You can send again in ${secondsUntil(until, now)} s.`;
}
export function tooLargeWords(bytes: number, limits: Limits): string {
  return `Too large: ${formatInt(bytes)} bytes; a message may have at most ${formatInt(limits.bodyBytes)} bytes.`;
}

/** A refusal of a join (views 1h to 1j; R35, R36): the words of a reason the brief or the contract words, else the
 * server's message. */
export function joinRefusalWords(room: string, refusal: Refusal, now: number, limits: Limits): string {
  switch (refusal.kind) {
    case "room-archived": return `The room ${room} is archived. Nobody can join it until an administrator unarchives it.`;
    case "room-full": return `The room ${room} is full: it has its limit of ${limits.participantsPerRoom} active participants.`;
    case "sequence-exhausted": return `The topic cannot be set: the room ${room} has used up its sequence numbers.`;
    case "rate-limited": case "too-large": case "duplicate-body": case "recipient-not-active": case "reply-audience": case "generic": return refusalMessage(refusal, now);
  }
}
/** A refusal of a join or a leave as its code's generic refusal: the server's message; a rate limit with its wait (1j). */
export function refusalMessage(refusal: Refusal, now: number): string {
  switch (refusal.kind) {
    case "rate-limited": return `Too many requests. Try again in ${secondsUntil(refusal.retryAt, now)} s.`;
    case "too-large": case "duplicate-body": return "The server refused this request.";
    case "recipient-not-active": case "reply-audience": case "room-archived": case "room-full": case "sequence-exhausted": case "generic": return refusal.message;
  }
}
export const INVALID_ROOM_ID = "Invalid room id. A room id is 1 to 63 characters: lower-case letters, digits, \".\", \"_\" and \"-\", starting with a letter or digit.";
/** A join or a leave that got no answer, or one that is not the contract's. */
export function noAnswerWords(invalid: boolean): string {
  return invalid ? "The server's answer could not be read. Try again." : "There was no answer from the server. Try again.";
}

/**
 * Delivery policy, as pure functions: how a pull result is split into
 * batches, whether a batch may start or continue a run, and the activity the
 * session reports to senders.
 */
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";

export type WakeMode = "dm" | "all" | "off";
export const WAKE_MODES: readonly WakeMode[] = ["dm", "all", "off"];
export const DEFAULT_WAKE: WakeMode = "dm";

/** Deliveries that may start or continue a run between two user inputs. */
export const WAKE_BUDGET = 8;
export const BATCH_MAX_MESSAGES = 10;
export const BATCH_MAX_BODY_BYTES = 12 * 1024;
/** Messages requested per pull; a longer backlog arrives as its newest part and a count. */
export const PULL_LIMIT = 20;

/** A message addressed to named sessions rather than to the room. */
export function isDirect(message: Message): boolean {
  return message.to.length > 0;
}

/**
 * A chat message of the session's own user (Q210): written by the person of
 * the account this session's membership was confirmed for. The server vouches
 * for `senderKind` and `actor`; another agent session of the same account is
 * never the user. `owner` is null while no attach has confirmed the account.
 */
export function isOwnUserMessage(message: Message, owner: string | null): boolean {
  return owner !== null && owner !== "" && message.kind === MessageKind.Chat && message.senderKind === ParticipantKind.Human
    && message.actor === owner && message.sender === `${owner}/human`;
}

/**
 * A chat message of the own user that is addressed to this session (`self`
 * among its recipients): only such a message restores the wake budget (Q213).
 * The own user's room message is framed as the user's but restores nothing.
 */
export function isOwnUserMessageToSession(message: Message, owner: string | null, self: string): boolean {
  return isOwnUserMessage(message, owner) && message.to.includes(self);
}

/** What the wake budget and the hold are; the hold covers an abort and a restart without proof of a clean stop. */
export interface WakeLimits {
  budget: number;
  abortHold: boolean;
}

/** What a chat message of the own user does to the safety limits, as the user's next prompt does or not (Q213). */
export interface OwnUserMessageRule {
  /** The wake budget is full again. */
  restoresBudget: boolean;
  /** The hold after an abort and the hold after a restart are lifted. */
  liftsHolds: boolean;
}

/** The three answers to Q213: (1) restore and lift, (2) restore only, (3) neither. */
export type OwnUserMessageVariant = "restore-and-lift" | "restore-only" | "neither";

export const OWN_USER_MESSAGE_RULES: Readonly<Record<OwnUserMessageVariant, OwnUserMessageRule>> = {
  "restore-and-lift": { restoresBudget: true, liftsHolds: true },
  "restore-only": { restoresBudget: true, liftsHolds: false },
  neither: { restoresBudget: false, liftsHolds: false },
};

/**
 * The owner's answer to Q213 (2026-11-27): the own user's message restores the wake budget; a session that was
 * aborted or restarted without a clean stop still waits for a prompt in its terminal.
 */
export const OWN_USER_MESSAGE_VARIANT: OwnUserMessageVariant = "restore-only";

/** The limits after a batch with `ownUserMessages` messages of the own user, before its delivery is decided. */
export function afterOwnUserMessages(limits: WakeLimits, ownUserMessages: number, rule: OwnUserMessageRule): WakeLimits {
  if (ownUserMessages === 0) return { budget: limits.budget, abortHold: limits.abortHold };
  return { budget: rule.restoresBudget ? WAKE_BUDGET : limits.budget, abortHold: rule.liftsHolds ? false : limits.abortHold };
}

/** Whether the wake mode lets a batch with `directCount` direct messages start or continue a run. */
export function isEligible(directCount: number, wake: WakeMode): boolean {
  return wake === "all" || (wake === "dm" && directCount > 0);
}

export interface DeliveryDecision {
  triggerTurn: boolean;
}

/**
 * `directCount`: direct messages in the batch. The same rule applies to an
 * idle session and to a running one: with `steer`, a batch that does not
 * trigger is still appended at the next turn boundary.
 */
export function decideDelivery(directCount: number, wake: WakeMode, budget: number, abortHold: boolean): DeliveryDecision {
  return { triggerTurn: isEligible(directCount, wake) && budget > 0 && !abortHold };
}

/**
 * What senders are told about this session (ruling R24); `running` is true while Pi is not idle. The first that
 * applies: a run (Busy); held after an abort or a restart without a clean stop (IdleHeld); waking by chat switched off
 * (IdleNoWake); the wake budget spent (IdleBudgetSpent); otherwise a direct message would start a run now (Idle).
 * BlockedOnUser is not reported: Pi tells an extension nothing about a run that waits for its user.
 */
export function reportedActivity(running: boolean, wake: WakeMode, budget: number, abortHold: boolean): Activity {
  if (running) return Activity.Busy;
  if (abortHold) return Activity.IdleHeld;
  if (wake === "off") return Activity.IdleNoWake;
  if (budget <= 0) return Activity.IdleBudgetSpent;
  return Activity.Idle;
}

/** At most 10 messages and 12 KiB of bodies per batch; a single larger body is a batch of its own. */
export function splitBatches(messages: readonly Message[]): Message[][] {
  const batches: Message[][] = [];
  let current: Message[] = [];
  let bytes = 0;
  for (const message of messages) {
    const size = Buffer.byteLength(message.body, "utf8");
    if (current.length > 0 && (current.length === BATCH_MAX_MESSAGES || bytes + size > BATCH_MAX_BODY_BYTES)) {
      batches.push(current);
      current = [];
      bytes = 0;
    }
    current.push(message);
    bytes += size;
  }
  if (current.length > 0) batches.push(current);
  return batches;
}

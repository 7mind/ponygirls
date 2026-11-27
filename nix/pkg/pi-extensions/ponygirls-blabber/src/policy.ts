/**
 * Delivery policy, as pure functions: how a pull result is split into
 * batches, whether a batch may start or continue a run, and the activity the
 * session reports to senders.
 */
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";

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

/** What senders are told about this session; `running` is true while Pi is not idle. */
export function reportedActivity(running: boolean, wake: WakeMode, budget: number, abortHold: boolean): Activity {
  if (running) return Activity.Busy;
  return decideDelivery(1, wake, budget, abortHold).triggerTurn ? Activity.Idle : Activity.IdleNoWake;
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

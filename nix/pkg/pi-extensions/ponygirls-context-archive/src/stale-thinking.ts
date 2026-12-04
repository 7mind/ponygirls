import type { AgentMessage } from "@earendil-works/pi-agent-core";
import type { SessionEntry } from "@earendil-works/pi-coding-agent";

const ANTHROPIC_API = "anthropic-messages";
const THINKING = "thinking";
const DROP_REPORT = "anthropic_input_transformations";
const THINKING_DROPPED = "thinking_dropped";
/** A message of one of these roles continues a turn; a message of any other role begins one. */
const TURN_ROLES: ReadonlySet<unknown> = new Set(["assistant", "toolResult", "system"]);

type Answer = Extract<AgentMessage, { role: "assistant" }>;
/** What a walk of the branch found of one answer. */
interface Sighting {
  /** Whether its thinking blocks are stale. What an edit makes stale is known only when the walk has ended. */
  stale: boolean;
  /**
   * Given to the first answer met after an edit when the walk reaches that edit's target: the number of answers met
   * by then. The answers from this one up to that number stand between the edit and its target. 0 without such an edit.
   */
  reach: number;
}

// Session data is JSON read at run time: what these look at may be of any shape.
function record(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}
function isAnswer(message: unknown): message is Answer {
  return record(message) && message.role === "assistant";
}
function isThinking(item: unknown): boolean {
  return record(item) && item.type === THINKING;
}
/** Whether the API said with this answer that it dropped a thinking block of the request. */
function reportsDrop(answer: Answer): boolean {
  const diagnostics: unknown = answer.diagnostics;
  return Array.isArray(diagnostics) && diagnostics.some((diagnostic: unknown) => record(diagnostic) && diagnostic.type === DROP_REPORT &&
    record(diagnostic.details) && Array.isArray(diagnostic.details.transformations) &&
    diagnostic.details.transformations.some((item: unknown) => record(item) && item.type === THINKING_DROPPED));
}

/**
 * The answers with the `wanted` timestamps, by one walk of the branch from its end. The walk ends at the entry the
 * latest compaction keeps first, since pi puts nothing before it into the context, or at the root when no entry has
 * that id. Null under a timestamp that two assistant entries have; nothing under one that none has.
 */
function sightings(branch: SessionEntry[], wanted: ReadonlySet<number>): Map<number, Sighting | null> {
  const found = new Map<number, Sighting | null>();
  /** The wanted answers in the order the walk meets them, the latest first. */
  const met: Sighting[] = [];
  /** The targets of the edits met whose entry the walk has not reached, each with the number of answers met by then. */
  const awaited = new Map<string, number>();
  let compacted = false;
  let reported = false;
  let firstKept: string | undefined;
  for (let index = branch.length - 1; index >= 0; index--) {
    const entry = branch[index];
    if (entry.type === "compaction") {
      if (!compacted) firstKept = entry.firstKeptEntryId;
      compacted = true;
    } else if (entry.type === "context_edit") {
      if (!awaited.has(entry.targetId)) awaited.set(entry.targetId, met.length);
    } else if (entry.type === "message") {
      // The target of an edit is reached: the answers met since that edit stand between the two. The entry itself,
      // when it is an answer, is met only below. A target that is never reached, or is no message entry, has no reach.
      const since = awaited.get(entry.id);
      if (since !== undefined) {
        awaited.delete(entry.id);
        if (since < met.length) met[since].reach = met.length;
      }
      const message = entry.message;
      if (isAnswer(message)) {
        reported = reported || (message.api === ANTHROPIC_API && reportsDrop(message));
        if (wanted.has(message.timestamp)) {
          const sighting = { stale: compacted || reported, reach: 0 };
          found.set(message.timestamp, found.has(message.timestamp) ? null : sighting);
          met.push(sighting);
        }
      }
    }
    if (entry.id === firstKept) break;
  }
  // An answer stands between an edit and its target when the reach that begins at it, or at an answer met before it,
  // goes beyond it.
  let reach = 0;
  for (const [order, sighting] of met.entries()) {
    reach = Math.max(reach, sighting.reach);
    if (order < reach) sighting.stale = true;
  }
  return found;
}

/**
 * Takes out of a request the thinking blocks the Anthropic API would drop from it (owner decision Q419): those of an
 * answer that carries the API's report of a dropped block, or after whose entry the branch holds a compaction, such
 * a report, or a context edit of a message entry before the answer. The turn in progress and the last answer keep
 * theirs. `messages` are pi's copies for the `context` handlers and are changed in place: given a list of other
 * message objects pi moves every mid-conversation system message to the front, which changes the conversation before
 * every thinking block. Returns the number of blocks removed.
 */
export function stripStaleThinking(branch: SessionEntry[], messages: AgentMessage[]): number {
  const turnStart = messages.findLastIndex((message) => !(record(message) && TURN_ROLES.has(message.role)));
  const lastAnswer = messages.findLastIndex(isAnswer);
  /** The answers concerned that stand in a finished turn and have a block to lose. */
  const candidates: Answer[] = [];
  for (let index = 0; index < turnStart; index++) {
    const message = messages[index];
    if (index !== lastAnswer && isAnswer(message) && message.api === ANTHROPIC_API && typeof message.timestamp === "number" &&
        Array.isArray(message.content) && message.content.some(isThinking)) candidates.push(message);
  }
  if (candidates.length === 0) return 0;
  const found = sightings(branch, new Set(candidates.map((answer) => answer.timestamp)));
  let removed = 0;
  for (const answer of candidates) {
    const sighting = found.get(answer.timestamp);
    if (sighting === undefined || sighting === null || !sighting.stale) continue;
    const kept = answer.content.filter((item) => !isThinking(item));
    removed += answer.content.length - kept.length;
    answer.content = kept;
  }
  return removed;
}

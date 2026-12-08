import type { AgentMessage } from "@earendil-works/pi-agent-core";
import type { SessionEntry } from "@earendil-works/pi-coding-agent";

const ANTHROPIC_API = "anthropic-messages";
const THINKING = "thinking";
const TEXT = "text";
const TOOL_CALL = "toolCall";
/** A message of one of these roles continues a turn; a message of any other role begins one. */
const TURN_ROLES: ReadonlySet<unknown> = new Set(["assistant", "toolResult", "system"]);

type Answer = Extract<AgentMessage, { role: "assistant" }>;
/** What a walk of the branch found of one answer. */
interface Sighting {
  /** The index of its entry in the branch. */
  position: number;
  /** Whether the walked part holds a compaction after it. */
  compacted: boolean;
}
/** A context edit of a message entry of the walked part, by the indexes of the two entries in the branch. */
interface Edit {
  position: number;
  target: number;
}
/** What a walk of the branch found: the wanted answers by their timestamps, and the edits ordered for the question below. */
interface Walk {
  /** Null under a timestamp that two assistant entries have; nothing under one that none has. */
  answers: Map<number, Sighting | null>;
  /** By the target's place, with the latest edit among those up to each. */
  byTarget: { target: number; latest: number }[];
}

// Session data is JSON read at run time: what these look at may be of any shape.
function record(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}
function isAnswer(message: unknown): message is Answer {
  return record(message) && message.role === "assistant";
}
/** A string with something other than white space. */
function notBlank(value: unknown): boolean {
  return typeof value === "string" && value.trim().length > 0;
}
/**
 * Whether the item is a thinking block the rule takes: a redacted one, or one with a signature. An unsigned thinking
 * item is left alone whatever pi does with it: pi sends it as visible text, or for a model that accepts an empty
 * signature as a thinking block with an empty signature, or not at all when it is blank.
 */
function isRedactedOrSigned(item: unknown): boolean {
  return record(item) && item.type === THINKING && (item.redacted === true || notBlank(item.thinkingSignature));
}
/** Whether pi sends the item whatever becomes of the thinking blocks beside it: a tool call, or text that is not blank. */
function isSentBesides(item: unknown): boolean {
  return record(item) && (item.type === TOOL_CALL || (item.type === TEXT && notBlank(item.text)));
}
/**
 * Whether the object is plain data, as pi's own messages are: its prototype is `Object.prototype`, and it has no own
 * property that is not enumerable or is keyed by a symbol.
 */
function isPlainData(value: object): boolean {
  return Object.getPrototypeOf(value) === Object.prototype && Reflect.ownKeys(value).length === Object.keys(value).length;
}

/**
 * The answers with the `wanted` timestamps and the context edits, by one walk of the branch from its end. The walk
 * ends at the entry the latest compaction keeps first, since pi puts nothing before it into the context, or at the
 * root when no entry has that id. An edit counts when its target is a message entry of the walked part.
 */
function walk(branch: SessionEntry[], wanted: ReadonlySet<number>): Walk {
  const answers = new Map<number, Sighting | null>();
  /** The edits met whose target the walk has not reached, by that target. */
  const awaited = new Map<string, number[]>();
  const edits: Edit[] = [];
  let compacted = false;
  let firstKept: string | undefined;
  for (let index = branch.length - 1; index >= 0; index--) {
    const entry = branch[index];
    if (entry.type === "compaction") {
      if (!compacted) firstKept = entry.firstKeptEntryId;
      compacted = true;
    } else if (entry.type === "context_edit") {
      const waiting = awaited.get(entry.targetId);
      if (waiting === undefined) awaited.set(entry.targetId, [index]); else waiting.push(index);
    } else if (entry.type === "message") {
      const waiting = awaited.get(entry.id);
      if (waiting !== undefined) {
        awaited.delete(entry.id);
        for (const position of waiting) edits.push({ position, target: index });
      }
      const message = entry.message;
      if (isAnswer(message) && wanted.has(message.timestamp)) answers.set(message.timestamp, answers.has(message.timestamp) ? null : { position: index, compacted });
    }
    if (entry.id === firstKept) break;
  }
  let latest = -1;
  const byTarget = edits.sort((a, b) => a.target - b.target).map((edit) => ({ target: edit.target, latest: latest = Math.max(latest, edit.position) }));
  return { answers, byTarget };
}
/** How many of the sorted `values` are below `limit`. */
function countBelow<T>(values: readonly T[], limit: number, of: (value: T) => number): number {
  let low = 0;
  let high = values.length;
  while (low < high) {
    const middle = (low + high) >> 1;
    if (of(values[middle]) < limit) low = middle + 1; else high = middle;
  }
  return low;
}
/** Whether an edit after the entry at `after` changed a message entry that stands before the one at `before`. */
function editedBefore(found: Walk, before: number, after: number): boolean {
  const count = countBelow(found.byTarget, before, (edit) => edit.target);
  return count > 0 && found.byTarget[count - 1].latest > after;
}

/**
 * The request without the thinking blocks of its stale answers (owner decision Q419). An answer is stale when after
 * its entry the walked part of the branch holds a compaction, or a context edit of a message entry of that part that
 * stands before the answer. The walked part begins at the entry the latest compaction keeps first. The API's reports
 * (`anthropic_input_transformations`) are not read.
 *
 * Only an `anthropic-messages` answer of a finished turn is stripped, and only of its thinking items that are
 * redacted or signed. An answer that would keep neither a tool call nor text is not touched: unless an unsigned
 * thinking item with text remains, pi sends nothing of such an answer, and then holds a system update that stands
 * before it back until the next answer it sends.
 *
 * Every stale answer of a finished turn is stripped, in the first request that sends the turn as a finished one and
 * in the request after an edit alike. What the provider caches of a finished turn differs, from near the turn's
 * beginning on, between a request that sends a thinking block of the turn which the API drops and one that sends
 * none such; of the turn in progress a dropped block makes no difference. Seen in sessions of 8 December 2026 with
 * a cache breakpoint inside a finished turn, before the blocks concerned: where the request after an edit of the
 * turn sent one of its blocks for the API to drop (a rule of that day kept one stale block for such a turn), the
 * breakpoint was not found again, three of three; in replayed requests an entry written with dropped blocks was
 * found with any one of them and not without. A stale block that stays in a finished turn therefore costs the cache
 * of the turn twice: when it is first dropped, and when it is left out. Whether the turn is cached the same without
 * its blocks as with blocks the API accepted is not settled (one batch says so); the archive's cache mark does not
 * rely on it (`turnAtStake` in cache-mark.ts).
 *
 * A compaction after an answer takes its blocks like an edit: the conversation before the answer is another.
 *
 * Nothing given is written to: a message of the request may be the session's own, frozen, or in the list twice. The
 * result is `messages` itself when nothing is stripped. Otherwise it is another array, with a copy of the answer
 * without those blocks at each stripped position and the very object of `messages` at every other. A stripped
 * answer is copied by its enumerable own properties, read once. An answer that another handler has made something
 * other than plain data is not touched: such a copy might not hold all of it.
 */
export function stripStaleThinking(branch: SessionEntry[], messages: AgentMessage[]): AgentMessage[] {
  const turnStart = messages.findLastIndex((message) => !(record(message) && TURN_ROLES.has(message.role)));
  /** The answers concerned that are plain data, stand in a finished turn, have a block to lose and keep something to send, each at its position. */
  const candidates: { index: number; answer: Answer }[] = [];
  for (let index = 0; index < turnStart; index++) {
    const answer = messages[index];
    if (isAnswer(answer) && isPlainData(answer) && answer.api === ANTHROPIC_API && typeof answer.timestamp === "number" &&
        Array.isArray(answer.content) && answer.content.some(isRedactedOrSigned) && answer.content.some(isSentBesides)) candidates.push({ index, answer });
  }
  if (candidates.length === 0) return messages;
  const found = walk(branch, new Set(candidates.map(({ answer }) => answer.timestamp)));
  let stripped = messages;
  for (const { index, answer } of candidates) {
    // An answer whose timestamp two entries have, or none, is not touched.
    const sighting = found.answers.get(answer.timestamp) ?? null;
    if (sighting === null || !(sighting.compacted || editedBefore(found, sighting.position, sighting.position))) continue;
    if (stripped === messages) stripped = messages.slice();
    stripped[index] = { ...answer, content: answer.content.filter((item) => !isRedactedOrSigned(item)) };
  }
  return stripped;
}

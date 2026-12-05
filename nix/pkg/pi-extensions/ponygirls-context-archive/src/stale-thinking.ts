import type { AgentMessage } from "@earendil-works/pi-agent-core";
import type { SessionEntry } from "@earendil-works/pi-coding-agent";

const ANTHROPIC_API = "anthropic-messages";
const THINKING = "thinking";
const TEXT = "text";
const TOOL_CALL = "toolCall";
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
 * The request without the thinking blocks of its stale answers (owner decision Q419). An answer is stale when its
 * entry carries the API's report of a dropped thinking block, or when after its entry the walked part of the branch
 * holds an answer with such a report, a compaction, or a context edit of a message entry of that part that stands
 * before the answer. The walked part begins at the entry the latest compaction keeps first. The rule goes by what
 * the branch holds, not by the API's own check: a block written before a report may be one the API still accepts.
 *
 * Only an `anthropic-messages` answer of a finished turn is stripped, never the last answer, and only of its thinking
 * items that are redacted or signed. An answer that would keep neither a tool call nor text is not touched: unless an
 * unsigned thinking item with text remains, pi sends nothing of such an answer, and then holds a system update that
 * stands before it back until the next answer it sends.
 *
 * Nothing given is written to: a message of the request may be the session's own, frozen, or in the list twice. The
 * result is `messages` itself when nothing is stripped. Otherwise it is another array, with a copy of the answer
 * without those blocks at each stripped position and the very object of `messages` at every other. A stripped
 * answer is copied by its enumerable own properties, read once. An answer that another handler has made something
 * other than plain data is not touched: such a copy might not hold all of it.
 */
export function stripStaleThinking(branch: SessionEntry[], messages: AgentMessage[]): AgentMessage[] {
  const turnStart = messages.findLastIndex((message) => !(record(message) && TURN_ROLES.has(message.role)));
  const lastAnswer = messages.findLastIndex(isAnswer);
  /** The answers concerned that are plain data, stand in a finished turn, have a block to lose and keep something to send, each at its position. */
  const candidates: { index: number; answer: Answer }[] = [];
  for (let index = 0; index < turnStart; index++) {
    const answer = messages[index];
    if (index !== lastAnswer && isAnswer(answer) && isPlainData(answer) && answer.api === ANTHROPIC_API && typeof answer.timestamp === "number" &&
        Array.isArray(answer.content) && answer.content.some(isRedactedOrSigned) && answer.content.some(isSentBesides)) candidates.push({ index, answer });
  }
  if (candidates.length === 0) return messages;
  const found = sightings(branch, new Set(candidates.map(({ answer }) => answer.timestamp)));
  let stripped = messages;
  for (const { index, answer } of candidates) {
    const sighting = found.get(answer.timestamp);
    if (sighting === undefined || sighting === null || !sighting.stale) continue;
    if (stripped === messages) stripped = messages.slice();
    stripped[index] = { ...answer, content: answer.content.filter((item) => !isRedactedOrSigned(item)) };
  }
  return stripped;
}

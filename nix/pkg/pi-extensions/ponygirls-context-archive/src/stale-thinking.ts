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
/** What a walk of the branch found: the wanted answers by their timestamps, and the edits ordered for the questions below. */
interface Walk {
  /** Null under a timestamp that two assistant entries have; nothing under one that none has. */
  answers: Map<number, Sighting | null>;
  /** By the target's place, with the latest edit among those up to each. */
  byTarget: { target: number; latest: number }[];
  /** By the edit's place. */
  byPosition: Edit[];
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
  const byPosition = edits.slice().sort((a, b) => a.position - b.position);
  let latest = -1;
  const byTarget = edits.sort((a, b) => a.target - b.target).map((edit) => ({ target: edit.target, latest: latest = Math.max(latest, edit.position) }));
  return { answers, byTarget, byPosition };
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
/** Whether an edit that stands between the entries at `from` and `to` changed a message entry before the one at `from`. */
function editedWithin(found: Walk, from: number, to: number): boolean {
  for (let at = countBelow(found.byPosition, from + 1, (edit) => edit.position); at < found.byPosition.length && found.byPosition[at].position < to; at++) {
    if (found.byPosition[at].target < from) return true;
  }
  return false;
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
 * What the provider caches of a finished turn depends on whether the turn is sent with a thinking block at all, and
 * differs from the turn's beginning on; which blocks and how many does not matter, nor that the API drops them
 * (requests of a session replayed on 8 December 2026: with a block or without, a breakpoint inside the turn before
 * its first thinking block was not found again; with any one block of the turn it was). A turn that has been sent
 * with a thinking block therefore keeps one: of a finished turn whose stale answers would all be stripped, the first
 * keeps its blocks, when every edit that makes the turn's answers stale
 *
 * - changed only entries of the turn itself: an edit of an earlier entry changes what stands before the turn, and
 *   the provider reads none of the turn again whatever is sent of it; and
 * - came after the turn's last answer: while a turn is in progress the API leaves a stale block out of what it
 *   caches, and a later answer of the turn means that it has been cached so.
 *
 * A compaction after an answer always takes its blocks: the conversation before the answer is another.
 *
 * Nothing given is written to: a message of the request may be the session's own, frozen, or in the list twice. The
 * result is `messages` itself when nothing is stripped. Otherwise it is another array, with a copy of the answer
 * without those blocks at each stripped position and the very object of `messages` at every other. A stripped
 * answer is copied by its enumerable own properties, read once. An answer that another handler has made something
 * other than plain data is not touched: such a copy might not hold all of it.
 */
export function stripStaleThinking(branch: SessionEntry[], messages: AgentMessage[]): AgentMessage[] {
  const turnStart = messages.findLastIndex((message) => !(record(message) && TURN_ROLES.has(message.role)));
  /** The finished turns that hold an answer concerned, each with all its answers that pi sends with a thinking block. */
  const turns: { first: Answer; last: Answer; thinking: { index: number; answer: Answer; concerned: boolean }[] }[] = [];
  let turn: (typeof turns)[number] | null = null;
  let concerned = false;
  const wanted = new Set<number>();
  for (let index = 0; index <= turnStart; index++) {
    const message = messages[index];
    if (!isAnswer(message)) {
      // A message that is no answer, tool result or system message ends the turn before it.
      if (!(record(message) && TURN_ROLES.has(message.role))) {
        if (turn !== null && concerned) turns.push(turn);
        turn = null;
        concerned = false;
      }
      continue;
    }
    if (turn === null) turn = { first: message, last: message, thinking: [] };
    turn.last = message;
    if (message.api !== ANTHROPIC_API || !Array.isArray(message.content) || !message.content.some(isRedactedOrSigned) || !message.content.some(isSentBesides)) continue;
    // An answer that is plain data and has a timestamp to find its entry by can be stripped; another one keeps its blocks.
    const strippable = isPlainData(message) && typeof message.timestamp === "number";
    turn.thinking.push({ index, answer: message, concerned: strippable });
    concerned ||= strippable;
  }
  if (turns.length === 0) return messages;
  for (const { first, last, thinking } of turns) {
    for (const answer of [first, last, ...thinking.filter((item) => item.concerned).map((item) => item.answer)]) if (typeof answer.timestamp === "number") wanted.add(answer.timestamp);
  }
  const found = walk(branch, wanted);
  const sighted = (answer: Answer): Sighting | null => (typeof answer.timestamp === "number" ? found.answers.get(answer.timestamp) : undefined) ?? null;
  let stripped = messages;
  const strip = (index: number, answer: Answer): void => {
    if (stripped === messages) stripped = messages.slice();
    stripped[index] = { ...answer, content: answer.content.filter((item) => !isRedactedOrSigned(item)) };
  };
  for (const { first, last, thinking } of turns) {
    const begins = sighted(first);
    const ends = sighted(last);
    /** The stale answers that keep the turn one with a thinking block, should no other answer of it do so. */
    const held: (typeof thinking)[number][] = [];
    let keeps = false;
    for (const item of thinking) {
      const sighting = item.concerned ? sighted(item.answer) : null;
      const edited = sighting !== null && editedBefore(found, sighting.position, sighting.position);
      if (sighting === null || (!sighting.compacted && !edited)) keeps = true;
      else if (!sighting.compacted && begins !== null && ends !== null &&
          !editedBefore(found, begins.position, sighting.position) && !editedWithin(found, sighting.position, ends.position)) held.push(item);
      else strip(item.index, item.answer);
    }
    for (const [order, item] of held.entries()) if (keeps || order > 0) strip(item.index, item.answer);
  }
  return stripped;
}

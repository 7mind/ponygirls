/**
 * A cache breakpoint before the first block an archive batch changes, in requests of the Anthropic Messages API.
 *
 * The API writes a prompt-cache entry only at a block that carries `cache_control`, and a request finds an entry
 * only at such a block of its own or within 20 blocks before it. Pi marks the system prompt, the last tool and
 * the last block of the conversation. A batch changes blocks far before the end, so the request after it finds
 * nothing behind its last block and writes the whole conversation again (593,000 tokens at the median of 696
 * batches measured on 7 December 2026), although most of it stands before the first changed block.
 *
 * A mark on a block before the batch lets the request after it read everything up to the mark, when a request
 * before the batch carried the mark too: an entry that no request marks is gone after five minutes, however
 * often longer prefixes are read, and the entry nearest before a batch's first block was last read 57 minutes
 * earlier at the median of those batches. A batch therefore waits for one request that carries the mark (live
 * probes of 7 December 2026: Haystack ponygirls:fact-context-edit-rewrites-whole-prompt-cache).
 */
import { createHash } from "node:crypto";
import type { SessionBoundaryDraft, SessionEntry } from "@earendil-works/pi-coding-agent";
import { ARCHIVE_TYPE, type ArchiveRecord } from "./archive.ts";

/** The API takes at most this many cache breakpoints in a request. */
const MAX_BREAKPOINTS = 4;

/** The session entry that a request leaves which was to carry the mark: not sent to a model. */
export const MARK_TYPE = "ponygirls.context-archive.mark";

/** Where a mark stands in a request: a block of a message. */
export interface MarkPlace {
  message: number;
  block: number;
}

/** Why a request that was to carry the mark carries none. */
export type MarkMiss = "no room" | "block absent" | "no user message before";

/** How many messages one step of a record's `steps` covers. */
export const DIGEST_STEP = 64;

/**
 * What the archive writes into the session about its mark, for whoever asks afterwards why the request after a
 * batch read little of the prompt cache; a request's usage does not show what it sent.
 *
 * A request that was to carry the mark leaves one record: `applied` tells the request after a batch from the one
 * before it. `head` is a digest of what the request sends before its conversation, `prefix` one of its messages
 * through the marked one, `steps` the first characters of that digest after every `DIGEST_STEP` messages, all
 * without breakpoints. Where the request after a batch has the digests of the marked request before it and still
 * read little, the provider found no entry; where they differ, something changed what stands before the mark,
 * and the first step that differs says where.
 *
 * A batch that was applied without a mark, because the latest request had no room for one, leaves the third form.
 */
export type MarkRecord =
  | { version: 1; applied: boolean; placed: true; message: number; block: number; count: number; head: string; prefix: string; steps: string[] }
  | { version: 1; applied: boolean; placed: false; count: number; reason: MarkMiss }
  | { version: 1; batch: "unmarked" };

/** The record of a batch that was applied without a mark. */
export const UNMARKED_BATCH: MarkRecord = { version: 1, batch: "unmarked" };

/** The block of a request that an archived entry is sent as: a tool result by the call it answers, a call by its own id. */
export type MarkKey = { kind: "tool_result" | "tool_use"; id: string };

/** The first block that a planned batch changes, and where its entry stands on the branch. */
export interface Due {
  key: MarkKey;
  index: number;
}

/** A mark that requests carry: before the first block of a batch that waits for it, or of one that was applied. */
export interface Pass extends Due {
  /** The session's latest answer when the mark was set or its batch applied: another one since means that a request went out. */
  since: string | null;
  /** Whether a batch was applied under the mark: the requests from then on are those after a batch. */
  applied: boolean;
  /**
   * Whether the mark stands at the message that begins the turn of the batch's first block, instead of at the last
   * user message before that block. The first request that carries the mark decides it (`turnAtStake`), and the
   * requests after it keep the place; null until then.
   */
  opening: boolean | null;
}

type Block = Record<string, unknown>;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
function blocksOf(value: unknown): Block[] {
  return Array.isArray(value) ? value.filter(isRecord) : [];
}
function hasText(value: unknown): value is string {
  return typeof value === "string" && value.trim().length > 0;
}

/** The session's latest answer, null before any. */
export function latestAnswer(branch: readonly SessionEntry[]): string | null {
  for (let i = branch.length - 1; i >= 0; i--) {
    const entry = branch[i]!;
    if (entry.type === "message" && entry.message.role === "assistant") return entry.id;
  }
  return null;
}

/** The first block that a planned batch changes; null when the plan archives nothing. A plan is in the order of the branch. */
export function firstChanged(plan: readonly SessionBoundaryDraft[], branch: readonly SessionEntry[]): Due | null {
  const draft = plan.find((candidate) => candidate.type === "custom" && candidate.customType === ARCHIVE_TYPE);
  if (draft === undefined || draft.type !== "custom") return null;
  const record = draft.data as ArchiveRecord;
  const index = branch.findIndex((entry) => entry.id === record.entryId);
  const source = branch[index];
  if (source === undefined || source.type !== "message") throw new Error(`Archive plan names an entry that is no message of the branch: ${record.entryId}`);
  const message = source.message;
  if (record.selection.kind === "result") {
    if (message.role !== "toolResult") throw new Error(`Archive plan names a result that is none: ${record.entryId}`);
    return { key: { kind: "tool_result", id: message.toolCallId }, index };
  }
  if (message.role !== "assistant") throw new Error(`Archive plan names inputs of an entry that is no answer: ${record.entryId}`);
  const call = message.content[Math.min(...record.selection.fields.map((field) => field.block))];
  if (call === undefined || call.type !== "toolCall") throw new Error(`Archive plan names an input that is no tool call: ${record.entryId}`);
  return { key: { kind: "tool_use", id: call.id }, index };
}

/**
 * What an archive pass does with the batch planned at a boundary, and the mark that requests carry from now on.
 * `due` is null when no batch is planned; `answer` is the session's latest answer; `markable` says whether the
 * latest request had room for a mark.
 *
 * A batch is applied when a request went out under a mark that stands at or before its first block, and the mark
 * stays for the request after it. A batch without such a mark waits one request for it. Where requests cannot
 * be marked, a batch is applied at once.
 */
export function decidePass(pass: Pass | null, due: Due | null, answer: string | null, markable: boolean): { pass: Pass | null; apply: boolean } {
  if (pass !== null && pass.since === answer) return { pass, apply: false };
  if (due === null) return { pass: null, apply: false };
  if (pass !== null && pass.index <= due.index) return { pass: { ...pass, since: answer, applied: true }, apply: true };
  return markable ? { pass: { ...due, since: answer, applied: false, opening: null }, apply: false } : { pass: null, apply: true };
}

/**
 * The marker that the breakpoints of a request carry, when the request holds its whole conversation in the form
 * of the Anthropic Messages API and has room for one more breakpoint; null otherwise.
 */
export function markRoom(payload: unknown): { cacheControl: Record<string, unknown> } | null {
  // With a thread the server keeps the conversation, and the request holds only what is new.
  if (!isRecord(payload) || !Array.isArray(payload["messages"]) || payload["thread"] !== undefined) return null;
  const marked = [
    ...(isRecord(payload["cache_control"]) ? [payload] : []),
    ...blocksOf(payload["system"]),
    ...blocksOf(payload["tools"]),
    ...payload["messages"].filter(isRecord).flatMap((message) => blocksOf(message["content"])),
  ].filter((block) => isRecord(block["cache_control"]));
  if (marked.length === 0 || marked.length >= MAX_BREAKPOINTS) return null;
  return { cacheControl: marked[marked.length - 1]!["cache_control"] as Record<string, unknown> };
}

/** The index of the message that holds the block of `key`; -1 when no message of the request does. */
function holderOf(messages: unknown[], key: MarkKey): number {
  const idField = key.kind === "tool_result" ? "tool_use_id" : "id";
  return messages.findIndex((message) => isRecord(message) && Array.isArray(message["content"])
    && message["content"].some((candidate) => isRecord(candidate) && candidate["type"] === key.kind && candidate[idField] === key.id));
}
/** Whether the message begins a turn: a user message that holds something other than tool results. */
function beginsTurn(message: unknown): boolean {
  if (!isRecord(message) || message["role"] !== "user") return false;
  const content: unknown = message["content"];
  return typeof content === "string" || (Array.isArray(content) && content.some((block) => !(isRecord(block) && block["type"] === "tool_result")));
}
/** The types of the blocks that the API may drop when the conversation before them has changed. */
const THINKING_BLOCKS: ReadonlySet<unknown> = new Set(["thinking", "redacted_thinking"]);

/**
 * Whether a batch that begins at the block of `key` changes what is sent of a finished turn's thinking blocks:
 * the turn that holds the block has ended (a message that begins a turn follows it), and an answer of the turn
 * after the block's message carries a thinking block.
 *
 * Such a block is stale once the batch is applied: the request after the batch leaves it out, or the API drops
 * it. What the provider caches of a finished turn then changes from near the turn's beginning on, and an entry
 * inside the turn is not found again (three of three such batches on 8 December 2026, with the mark at the last
 * user message before the block; one of them read on to an older entry 30 messages back, before the turn). An
 * entry at the message that begins the turn holds nothing of the turn's answers and is found (one of one).
 * A turn in progress is not at stake: there a dropped block makes no difference (three of three).
 */
export function turnAtStake(payload: Record<string, unknown>, key: MarkKey): boolean {
  const messages = payload["messages"] as unknown[];
  const holder = holderOf(messages, key);
  if (holder < 0) return false;
  const end = messages.findIndex((message, index) => index > holder && beginsTurn(message));
  if (end < 0) return false;
  return messages.slice(holder + 1, end).some((message) => isRecord(message) && message["role"] === "assistant"
    && blocksOf(message["content"]).some((block) => THINKING_BLOCKS.has(block["type"])));
}

/**
 * Where the mark for the block of `key` stands: the last block of the last user message before the message that
 * holds the block, when that block is a text or a tool result. With `opening`, user messages that do not begin a
 * turn are passed over first: the mark then stands at the message that begins the turn of the block, or before.
 *
 * Not nearer: the API takes a run of consecutive tool results as one cache position, so a mark on a result
 * beside the keyed one is lost with it (reproduced on 8 December 2026 with the requests of a session: the mark
 * on the first of two results, the second changed, and the request read only up to an older mark). The end of a
 * user message is where Pi's own breakpoint stood when that message ended a request.
 */
export function markPlace(payload: Record<string, unknown>, key: MarkKey, opening: boolean): MarkPlace | MarkMiss {
  const messages = payload["messages"] as unknown[];
  const holder = holderOf(messages, key);
  if (holder < 0) return "block absent";
  let from = holder - 1;
  if (opening) while (from >= 0 && !beginsTurn(messages[from])) from--;
  for (let m = from; m >= 0; m--) {
    const message = messages[m];
    if (!isRecord(message) || message["role"] !== "user") continue;
    const content: unknown = message["content"];
    // A text given as a string is one text block.
    if (hasText(content)) return { message: m, block: 0 };
    if (!Array.isArray(content)) continue;
    const last: unknown = content[content.length - 1];
    if (isRecord(last) && (last["type"] === "tool_result" || (last["type"] === "text" && hasText(last["text"])))) return { message: m, block: content.length - 1 };
  }
  return "no user message before";
}

/** The request with a breakpoint at a place that `markPlace` gave; the request itself when that block is marked already. */
export function markAt(payload: Record<string, unknown>, place: MarkPlace, cacheControl: Record<string, unknown>): Record<string, unknown> {
  const messages = payload["messages"] as unknown[];
  const message = messages[place.message] as Record<string, unknown>;
  const content: unknown = message["content"];
  const blocks: unknown[] = typeof content === "string" ? [{ type: "text", text: content }] : content as unknown[];
  const block = blocks[place.block] as Block;
  if (isRecord(block["cache_control"])) return payload;
  const marked = blocks.map((item, index) => index === place.block ? { ...block, cache_control: cacheControl } : item);
  return { ...payload, messages: messages.map((item, index) => index === place.message ? { ...message, content: marked } : item) };
}

const unmarked = (key: string, item: unknown): unknown => key === "cache_control" ? undefined : item;

/** The digests of a `MarkRecord`: of what a request sends before its conversation, and of its messages through the marked one. */
export function prefixDigest(payload: Record<string, unknown>, place: MarkPlace): { head: string; prefix: string; steps: string[] } {
  const head = createHash("sha256").update(JSON.stringify([payload["model"], payload["tools"], payload["system"], payload["thinking"], payload["output_config"]], unmarked) ?? "").digest("hex");
  const running = createHash("sha256");
  const steps: string[] = [];
  (payload["messages"] as unknown[]).slice(0, place.message + 1).forEach((message, index) => {
    // A text given as a string is hashed as the one text block that a mark would make of it.
    const plain = isRecord(message) && typeof message["content"] === "string" ? { ...message, content: [{ type: "text", text: message["content"] }] } : message;
    running.update(JSON.stringify(plain, unmarked) ?? "").update("\n");
    if ((index + 1) % DIGEST_STEP === 0) steps.push(running.copy().digest("hex").slice(0, 8));
  });
  return { head, prefix: running.digest("hex"), steps };
}

/** The record of a request that was to carry the mark, taken of the request before the mark is put on it. */
export function markRecord(payload: Record<string, unknown>, place: MarkPlace | MarkMiss, applied: boolean): MarkRecord {
  const count = Array.isArray(payload["messages"]) ? payload["messages"].length : 0;
  return typeof place === "string" ? { version: 1, applied, placed: false, count, reason: place } : { version: 1, applied, placed: true, ...place, count, ...prefixDigest(payload, place) };
}

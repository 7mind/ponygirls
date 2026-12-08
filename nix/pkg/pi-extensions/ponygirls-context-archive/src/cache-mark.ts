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
import type { SessionBoundaryDraft, SessionEntry } from "@earendil-works/pi-coding-agent";
import { ARCHIVE_TYPE, type ArchiveRecord } from "./archive.ts";

/** The API takes at most this many cache breakpoints in a request. */
const MAX_BREAKPOINTS = 4;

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
  if (pass !== null && pass.index <= due.index) return { pass: { ...pass, since: answer }, apply: true };
  return markable ? { pass: { ...due, since: answer }, apply: false } : { pass: null, apply: true };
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

/**
 * The request with a breakpoint on the last text or tool result before the block of `key`. Null when that block
 * is not in the request or nothing before it can carry a breakpoint; the request itself when the block found is
 * marked already.
 */
export function markBefore(payload: Record<string, unknown>, key: MarkKey, cacheControl: Record<string, unknown>): Record<string, unknown> | null {
  const messages = payload["messages"] as unknown[];
  const idField = key.kind === "tool_result" ? "tool_use_id" : "id";
  let at: { message: number; block: number } | null = null;
  for (let m = 0; m < messages.length && at === null; m++) {
    const message = messages[m];
    if (!isRecord(message) || !Array.isArray(message["content"])) continue;
    const block = message["content"].findIndex((candidate) => isRecord(candidate) && candidate["type"] === key.kind && candidate[idField] === key.id);
    if (block >= 0) at = { message: m, block };
  }
  if (at === null) return null;
  const withContent = (m: number, content: unknown[]): Record<string, unknown> =>
    ({ ...payload, messages: messages.map((message, index) => index === m ? { ...(message as Record<string, unknown>), content } : message) });
  for (let m = at.message; m >= 0; m--) {
    const message = messages[m];
    if (!isRecord(message)) continue;
    const content: unknown = message["content"];
    // A text given as a string is one text block.
    if (hasText(content)) return withContent(m, [{ type: "text", text: content, cache_control: cacheControl }]);
    if (!Array.isArray(content)) continue;
    for (let b = (m === at.message ? at.block : content.length) - 1; b >= 0; b--) {
      const block: unknown = content[b];
      if (!isRecord(block) || !(block["type"] === "tool_result" || (block["type"] === "text" && hasText(block["text"])))) continue;
      if (isRecord(block["cache_control"])) return payload;
      return withContent(m, content.map((item, index) => index === b ? { ...block, cache_control: cacheControl } : item));
    }
  }
  return null;
}

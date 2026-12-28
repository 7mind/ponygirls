import { createHash } from "node:crypto";
import { closeSync, constants, fstatSync, fsyncSync, openSync, readSync } from "node:fs";
import type { AssistantMessage, ToolResultMessage } from "@earendil-works/pi-ai";
import { nativeHistoryId } from "./history.ts";
import { GATE_DECISION_TOOL } from "./tools.ts";

export const CHECKPOINT_MAX_BYTES = 16 * 1024 * 1024;

/** No worker-supplied path: the supervisor selects the prior registered history source. */
export interface ReviewPin {
  identity: string;
  sessionId: string;
  size: number;
  sha256: string;
  leafEntryId: string;
  toolCallId: string;
}

export interface ReviewSessionManager {
  getLeafId(): string | null;
  getSessionFile(): string | undefined;
  getSessionId(): string;
  getBranch(): Array<{ type: string; message?: unknown }>;
  appendMessage(message: ToolResultMessage): string;
}

function filePin(file: string) {
  const fd = openSync(file, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = fstatSync(fd, { bigint: true });
    const size = Number(st.size);
    if (!st.isFile() || st.nlink !== 1n || !size || size > CHECKPOINT_MAX_BYTES) throw new Error("unusable review file");
    fsyncSync(fd);
    const bytes = Buffer.alloc(size);
    for (let offset = 0; offset < size;) {
      const n = readSync(fd, bytes, offset, size - offset, offset);
      if (!n) throw new Error("short review file");
      offset += n;
    }
    if (bytes[size - 1] !== 10 || fstatSync(fd).size !== size) throw new Error("unfinished review file");
    return { identity: `${st.dev}:${st.ino}:${st.birthtimeNs}`, sessionId: nativeHistoryId(bytes), size,
      sha256: createHash("sha256").update(bytes).digest("hex") };
  } finally { closeSync(fd); }
}

/** A missing pin prevents reuse, never submission of the verdict. */
export function pinReview(session: ReviewSessionManager, toolCallId: string): ReviewPin | undefined {
  try {
    const file = session.getSessionFile(), leafEntryId = session.getLeafId();
    if (!file || !leafEntryId || !toolCallId) return undefined;
    const pin = filePin(file);
    if (pin.sessionId !== session.getSessionId()) return undefined;
    return { ...pin, leafEntryId, toolCallId };
  } catch { return undefined; }
}

export function verifyReviewFile(file: string, pin: ReviewPin): void {
  const actual = filePin(file);
  if (actual.identity !== pin.identity || actual.sessionId !== pin.sessionId || actual.size !== pin.size || actual.sha256 !== pin.sha256) {
    throw new Error("review pin mismatch");
  }
}

export function decisionMessage(session: ReviewSessionManager, toolCallId: string): AssistantMessage | null {
  const branch = session.getBranch();
  const last = branch.findLastIndex(e => e.type === "message" && (e.message as { role?: string })?.role === "assistant");
  const assistant = branch[last]?.message as AssistantMessage | undefined;
  if (!assistant?.content.some(c => c.type === "toolCall" && c.name === GATE_DECISION_TOOL && c.id === toolCallId) ||
      branch.slice(last + 1).some(e => (e.message as { toolCallId?: string } | undefined)?.toolCallId === toolCallId)) return null;
  return assistant;
}

/** The worker was stopped inside the accepted call, before Pi could append the result. */
export function completeReviewCall(session: ReviewSessionManager, pin: ReviewPin): void {
  if (session.getSessionId() !== pin.sessionId || session.getLeafId() !== pin.leafEntryId) throw new Error("review leaf mismatch");
  if (!decisionMessage(session, pin.toolCallId)) throw new Error("missing or already answered review decision call");
  verifyReviewFile(session.getSessionFile()!, pin);
  session.appendMessage({ role: "toolResult", toolName: GATE_DECISION_TOOL, toolCallId: pin.toolCallId,
    content: [{ type: "text", text: JSON.stringify({ accepted: true }) }], isError: false, timestamp: Date.now() });
}

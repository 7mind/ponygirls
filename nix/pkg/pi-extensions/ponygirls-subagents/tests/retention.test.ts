import assert from "node:assert/strict";
import { readFileSync, writeFileSync, renameSync, unlinkSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { completeReviewCall, pinReview, verifyReviewFile } from "../src/review-session.ts";
import { testDir } from "./test-dirs.ts";

function decisionCall(session: SessionManager, id: string, args: Record<string, unknown>) {
  session.appendMessage({ role: "assistant", content: [{ type: "toolCall", name: "submit_gate_decision", id, arguments: JSON.parse(JSON.stringify(args)) }],
    api: "openai-responses", model: "m", provider: "p", stopReason: "toolUse", timestamp: Date.now(),
    usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } } });
}

test("a pinned native review reopens only its original leaf and appends exactly the missing tool result", () => {
  const dir = testDir("review-pin-");
  const session = SessionManager.create(dir, dir);
  session.appendMessage({ role: "user", content: "review it", timestamp: Date.now() });
  decisionCall(session, "native-id", {});
  const pin = pinReview(session, "native-id")!;
  const file = session.getSessionFile()!, before = readFileSync(file);
  const restored = SessionManager.open(file, dir);
  assert.throws(() => completeReviewCall(restored, { ...pin, leafEntryId: "another" }));
  assert.throws(() => completeReviewCall(restored, { ...pin, toolCallId: "another" }));
  assert.throws(() => verifyReviewFile(file, { ...pin, sha256: "wrong" }));
  completeReviewCall(restored, pin);
  const after = readFileSync(file);
  assert.deepEqual(after.subarray(0, before.length), before);
  const entry = JSON.parse(after.toString("utf8", before.length));
  assert.equal(entry.parentId, pin.leafEntryId);
  assert.equal(entry.message.role, "toolResult");
  assert.equal(entry.message.toolCallId, "native-id");
  assert.deepEqual(JSON.parse(entry.message.content[0].text), { accepted: true });
  assert.throws(() => completeReviewCall(restored, pin));
  assert.deepEqual(readFileSync(file), after);
});

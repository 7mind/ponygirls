import assert from "node:assert/strict";
import test from "node:test";
import { EXCERPT_LIMIT, assistantTextBefore, locateQuestion, messageText, questionPrefix, type BranchEntry } from "../src/anchor.ts";

const user = (id: string, content: unknown): BranchEntry => ({ id, type: "message", message: { role: "user", content } });
const assistant = (id: string, content: unknown): BranchEntry => ({ id, type: "message", message: { role: "assistant", content } });

const BRANCH: readonly BranchEntry[] = [
  user("u1", "Restack the chronicle MRs."),
  assistant("a1", [{ type: "thinking", thinking: "hidden" }, { type: "text", text: "Pushed agent/chronicle-web-door;" }, { type: "text", text: "pipeline running." }]),
  { id: "c1", type: "custom", message: undefined },
  user("u2", [{ type: "text", text: "Why does the   Badge\nflicker on resize?" }, { type: "image", data: "x" }]),
  assistant("a2", [{ type: "toolCall", name: "read" }]),
  user("u3", `${questionPrefix("A12")} Which patch adds border widgets?`),
  user("u4", "Also, why does the badge flicker on resize? Fix it."),
];

test("message text joins text parts and ignores thinking, tool calls and images", () => {
  assert.equal(messageText("plain"), "plain");
  assert.equal(messageText(BRANCH[1]!.message!.content), "Pushed agent/chronicle-web-door;\npipeline running.");
  assert.equal(messageText(undefined), "");
});

test("a question is found by its /question prefix, or by its text in the latest user message holding it", () => {
  assert.deepEqual(locateQuestion(BRANCH, { id: "A12" }), { entryId: "u3", index: 5 });
  assert.deepEqual(locateQuestion(BRANCH, { id: "A1" }), { entryId: null, index: BRANCH.length }, "A1 is not a prefix of A12's text");
  assert.deepEqual(locateQuestion(BRANCH, { question: "why does the badge flicker on resize?" }), { entryId: "u4", index: 6 }, "the latest match");
  assert.deepEqual(locateQuestion(BRANCH.slice(0, 5), { question: "Why does the badge flicker on resize?" }), { entryId: "u2", index: 3 }, "whitespace and case aside");
  assert.deepEqual(locateQuestion(BRANCH, { question: "Never asked?" }), { entryId: null, index: BRANCH.length });
  assert.deepEqual(locateQuestion(BRANCH, { question: "  " }), { entryId: null, index: BRANCH.length }, "an empty question matches nothing");
});

test("the assistant's text before a question skips messages without text and keeps the end of a long one", () => {
  assert.equal(assistantTextBefore(BRANCH, 5), "Pushed agent/chronicle-web-door;\npipeline running.", "a2 holds only a tool call");
  assert.equal(assistantTextBefore(BRANCH, 1), "");
  const long = `${"a".repeat(EXCERPT_LIMIT)}THE END`;
  const excerpt = assistantTextBefore([assistant("x", long)], 1);
  assert.equal(excerpt.length, EXCERPT_LIMIT);
  assert.ok(excerpt.startsWith("…") && excerpt.endsWith("THE END"));
});

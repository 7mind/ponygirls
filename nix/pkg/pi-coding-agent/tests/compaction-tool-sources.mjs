import assert from "node:assert/strict";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const load = path => import(pathToFileURL(join(process.argv[2], path)).href);
const { compact, getSummaryToolSources } = await load("dist/index.js");
const { fauxProvider, fauxAssistantMessage, normalizeContext } = await load("node_modules/@earendil-works/pi-ai/dist/index.js");
assert.equal(typeof getSummaryToolSources, "function", "the installed SDK must expose source spans for summary requests");
const kept = "x".repeat(1999);
const tool = (id, text) => ({ role: "toolResult", toolName: "lookup", toolCallId: id, isError: false,
  content: [{ type: "text", text }], details: { marker: "private source metadata" }, timestamp: 0 });
const long = tool("long", kept + "🟢NOT_IN_SUMMARY"), short = tool("short", "abc");
const quote = { role: "user", content: "[Tool result]: abc", timestamp: 0 };
assert.equal(getSummaryToolSources(normalizeContext({ messages: [quote, short] })), undefined);
const calls = [];
await compact({ firstKeptEntryId: "keep", messagesToSummarize: [quote, long], turnPrefixMessages: [short], isSplitTurn: true,
  tokensBefore: 9000, fileOps: { read: new Set(), written: new Set(), edited: new Set() },
  settings: { enabled: true, reserveTokens: 2000, keepRecentTokens: 10 } },
  fauxProvider().getModel(), "fixture", undefined, undefined, undefined, undefined, (_model, context) => {
    calls.push(context);
    return { result: async () => fauxAssistantMessage("Summary", { stopReason: calls.length === 1 ? "length" : "stop" }) };
  });
assert.equal(calls.length, 3);
for (const [i, context] of calls.entries()) {
  const [message, visibleChars] = i < 2 ? [long, kept.length] : [short, 3];
  assert.deepEqual(getSummaryToolSources(context), [{ message, visibleChars }]);
  assert.equal(JSON.stringify(context), JSON.stringify({ messages: context.messages }));
  assert.doesNotMatch(JSON.stringify(context), /NOT_IN_SUMMARY|private source metadata/);
  assert.ok(context.messages[1].content[0].text.includes(`[Tool result]: ${i < 2 ? kept : "abc"}`));
}

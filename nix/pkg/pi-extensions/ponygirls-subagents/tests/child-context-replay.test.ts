import assert from "node:assert/strict";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { getCurrentSystemPrompt, normalizeContext, type ToolResultMessage } from "@earendil-works/pi-ai";
import { getSummaryToolSources } from "@earendil-works/pi-coding-agent";
import { withRetainedFragments } from "../src/worker.ts";
import { HostToolExecutor } from "../src/sandbox.ts";
import { buildLabel } from "./fixtures/build-label.ts";
import { parentModel, terminal } from "./parent-model-fixture.ts";

test("compaction replays only the selected build labels, even if the user quotes the same bytes", async t => {
  const base = buildLabel(false, true)();
  const replay = { section: "rules", separator: "/" };
  const originalOnly = "ONLY_IN_BUILD_LOG";
  const beforeCut = `xyxy:${originalOnly}\n${"-".repeat(2000)}`;
  const prefix = beforeCut + "xy\n";
  const fragments = [
    { key: "group", text: "xy", offset: 0, replay },
    { key: "suffix", text: "y", offset: 1, replay },
    { key: "target", text: "xy", offset: 2, replay },
    { key: "log", text: originalOnly, offset: 5, replay: "tool-result-only" as const },
    { key: "clipped", text: "xy", offset: beforeCut.length, replay },
  ];
  const source = { ...base, onAccess(...args: Parameters<NonNullable<typeof base.onAccess>>) {
    const plan = base.onAccess!(...args);
    return plan && { ...plan, finish: () => ({ prefix, fragments }) };
  } };
  let loaded = true;
  const f = await parentModel(t, {
    highUsageAt: 3,
    tool: (_messages, turn) => turn === 1 ? { name: "read", args: { path: "data" } } : undefined,
    configure(workdir) {
      writeFileSync(join(workdir, "data"), "ORIGINAL_BUILD_RESULT");
      const host = new HostToolExecutor();
      return { childContext: () => loaded ? source : undefined, executors: { host, sandbox: host } };
    },
  }, "api-key");
  const child = await f.sup.spawn("governor", { taskName: "build", message: "Read the build output. My first quote is xy.", profile: "reader" }, "launch");
  assert.equal((await terminal(f.sup, child.agentId, child.taskRunId, 1)).outcome, "succeeded");
  const [before, after] = f.messages;
  const header = before.find(m => m.role === "system");
  assert.ok(header && typeof header.content === "string");
  assert.deepEqual(after.find(m => m.role === "system"), header);
  assert.equal(after.find(m => m.role === "tool")?.content, prefix + "ORIGINAL_BUILD_RESULT");

  loaded = false;
  replay.separator = "CHANGED_AFTER_DELIVERY";
  for (const [generation, message] of [[2, "Trigger compaction."], [3, "I quote xyxy here."]] as const) {
    const next = await f.sup.sendMessage("governor", child.agentId, "task", message, {}, `next-${generation}`);
    assert.ok(next.taskRunId);
    assert.equal((await terminal(f.sup, child.agentId, next.taskRunId, generation)).outcome, "succeeded");
  }
  const summary = f.messages.find(messages => messages.some(m => m.role === "user" && JSON.stringify(m.content).includes(originalOnly)));
  assert.ok(summary);
  assert.ok(summary.some(m => m.role === "user" && JSON.stringify(m.content).includes("My first quote is xy.")));
  assert.ok(summary.some(m => m.role === "system" && typeof m.content === "string" && m.content.endsWith("\n\nxy")));
  const last = f.messages.at(-1)!;
  assert.ok(!last.some(m => m.role === "tool"));
  assert.ok(last.some(m => m.role === "user" && JSON.stringify(m.content).includes("I quote xyxy here.")));
  const system = last.find(m => m.role === "system")?.content;
  assert.ok(typeof system === "string" && system.startsWith(header.content));
  assert.equal(system.slice(header.content.length), "\n\nxy/y/xy/xy");
});

test("replay needs the accepted native result, first text block and recorded position", () => {
  const fragment = { toolCallId: "same-id", revision: 6, text: "xy", offset: 2, section: "rules", separator: "/" };
  const original: ToolResultMessage = { role: "toolResult", toolName: "read", toolCallId: fragment.toolCallId, isError: false,
    content: [{ type: "text", text: "__xy" }], details: { subagentContextRevision: fragment.revision }, timestamp: 0 };
  const system = { role: "system" as const, content: "Core", sections: { rules: "Core rules", subagentrules: "Another section" }, timestamp: 0 };
  const both = withRetainedFragments(normalizeContext({ messages: [system] }), [fragment, { ...fragment, section: "rules-1", text: "yz" }], getSummaryToolSources).messages[0];
  assert.ok(both.role === "system" && both.sections);
  assert.deepEqual(Object.values(both.sections), ["Core rules", "Another section", "xy", "yz"]);
  assert.ok(Object.keys(both.sections).every(key => /^[A-Za-z][A-Za-z0-9._-]*$/.test(key)));
  for (const [why, other] of Object.entries({
    call: { ...original, toolCallId: "another-call" },
    marker: { ...original, details: { subagentContextRevision: 7 } },
    extension: { ...original, toolName: "print_build_log" },
    offset: { ...original, content: [{ type: "text", text: "xy__" }] },
    block: { ...original, content: [{ type: "text", text: "" }, ...original.content] },
  } satisfies Record<string, ToolResultMessage>)) {
    const context = normalizeContext({ messages: [system, other] });
    const replay = withRetainedFragments(context, [fragment], getSummaryToolSources);
    assert.equal(getCurrentSystemPrompt(replay.messages), "Core\n\nCore rules\n\nAnother section\n\nxy", why);
    assert.deepEqual(replay.messages.slice(1), [other], why);
    const surviving = normalizeContext({ messages: [system, original, other] });
    assert.deepEqual(withRetainedFragments(surviving, [fragment], getSummaryToolSources), surviving, why);
  }
});

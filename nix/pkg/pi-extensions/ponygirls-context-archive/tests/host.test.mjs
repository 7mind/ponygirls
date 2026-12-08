import assert from "node:assert/strict";
import test from "node:test";
import { existsSync, mkdtempSync, rmSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import * as sdk from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream } from "@earendil-works/pi-ai";
import { collectPonyEntries } from "@ponygirls/pi-ui";
import { ARCHIVE_TYPE, RECALL_TOOL, recallArchive } from "../src/archive.ts";
import { MARK_TYPE } from "../src/cache-mark.ts";
import { FilePreferenceStore } from "../src/preferences.ts";
import { SESSION_SETTING_TYPE, sessionOverrides } from "../src/session-settings.ts";
import { assistant, manifests, productionHistory, recentTurns, toolGroup, usage } from "./fixtures.mjs";
import { BASE_DESCRIPTION, BASE_PARAMETERS, HYBRID_DESCRIPTION } from "./hybrid-fixtures.mjs";
import { documentsIn } from "./search-fixtures.mjs";

const extensionPath = resolve(import.meta.dirname, "../index.ts");
const fixture = (t, contextWindow, beside = []) => fixtureOf(t, contextWindow, beside, "openai-completions", productionHistory, []);
/**
 * `history` fills the session before pi opens it; the scripted provider's answers are of `api`. Each of `earlier` is
 * the `context` handler of an extension of its own that pi loads before the archive. It is written to a file, so it
 * closes over nothing.
 */
async function fixtureOf(t, contextWindow, beside, api, history, earlier) {
  const dir = mkdtempSync(join(tmpdir(), "context-archive-host-"));
  const earlierPaths = earlier.map((handler, index) => {
    const path = join(dir, `earlier-${index}.mjs`);
    writeFileSync(path, `export default (pi) => pi.on("context", ${handler});\n`);
    return path;
  });
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager: settings,
    additionalExtensionPaths: [...earlierPaths, extensionPath], extensionFactories: beside, noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  const contexts = []; const replies = []; const usages = [];
  // An answer's timestamp is the time its request started: real requests of one session do not start within one
  // millisecond, and the scripted ones must not either.
  let clock = 0;
  runtime.registerProvider("archive-fixture", { api, apiKey: "fixture-only", baseUrl: "http://fixture.invalid",
    models: [{ id: "scripted", name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow, maxTokens: 1000 }],
    streamSimple(model, context, options) {
      contexts.push(structuredClone(context));
      const reply = replies.shift(); assert.notEqual(reply, undefined, "no unexpected inference/continuation");
      const stream = createAssistantMessageEventStream();
      const finish = () => {
        const content = typeof reply === "string" ? [{ type: "text", text: reply }] : reply === null ? [] : reply;
        const input = context.messages.reduce((n, m) => n + sdk.estimateTokens(m), 0);
        const reported = usages.shift();
        clock = Math.max(Date.now(), clock + 1);
        const message = { role: "assistant", content, api: model.api, provider: model.provider, model: model.id, usage,
          stopReason: options.signal.aborted ? "aborted" : content.some((p) => p.type === "toolCall") ? "toolUse" : "stop", timestamp: clock };
        const output = sdk.estimateTokens(message);
        message.usage = reported === undefined ? { ...usage, input, output, totalTokens: input + output } : reported;
        stream.push({ type: "start", partial: message }); stream.push({ type: "done", reason: message.stopReason, message }); stream.end();
      };
      if (reply === null) options.signal.addEventListener("abort", finish, { once: true }); else queueMicrotask(finish);
      return stream;
    } });
  const manager = sdk.SessionManager.create(dir, dir); const ids = history(manager);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime,
    model: runtime.getModel("archive-fixture", "scripted"), thinkingLevel: "off", settingsManager: settings,
    resourceLoader: loader, sessionManager: manager, tools: ["bash", RECALL_TOOL] });
  const errors = []; await session.bindExtensions({ mode: "rpc", onError: (e) => errors.push(e) });
  t.after(async () => {
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true, force: true });
  });
  return { dir, session, manager, contexts, replies, usages, errors, ids };
}
async function eventually(check) {
  const deadline = Date.now() + 5000;
  while (!check()) { if (Date.now() > deadline) throw new Error("fixture state deadline"); await new Promise((r) => setTimeout(r, 10)); }
}

// Behavioral-active good-communication: real Pi loader, runtime, JSONL, boundaries, tool loop.
test("real Pi: explicit off -> inherit -> archive -> bounded exact tool recovery -> disable -> reload", { timeout: 20000 }, async (t) => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive off");
  f.replies.push("No reduction while off"); await f.session.prompt("Continue with full history");
  assert.equal(f.manager.getEntries().some((e) => e.type === "context_edit"), false);
  assert.ok(!f.contexts[0].messages.filter((m) => m.role === "system").flatMap((m) => m.toolsAdded ?? []).some((tool) => tool.name === RECALL_TOOL));
  const original = readFileSync(f.manager.getSessionFile(), "utf8");
  await f.session.prompt("/context-archive inherit");
  assert.equal(f.contexts.length, 1, "command never makes inference");
  f.replies.push("Boundary ready"); await f.session.prompt("Continue work, then manage old context");
  assert.equal(f.contexts.length, 2);
  assert.ok(readFileSync(f.manager.getSessionFile(), "utf8").startsWith(original));
  const catalog = recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 });
  assert.equal(catalog.total, 2);
  const item = catalog.items.find((item) => item.entryId === f.ids.output);
  f.replies.push([{ type: "toolCall", id: "recall-old", name: RECALL_TOOL, arguments: { action: "read", entryId: item.entryId, sha256: item.sha256, offset: 0, limit: 300 } }], "Recovered historical observation, not a current measurement");
  await f.session.prompt("Retrieve the prior observation before using its historical value");
  assert.equal(f.contexts.length, 4);
  assert.match(JSON.stringify(f.contexts[2]), /Context archived/);
  assert.ok(f.contexts[2].messages.filter((m) => m.role === "system").flatMap((m) => m.toolsAdded ?? []).some((tool) => tool.name === RECALL_TOOL), "recovery schema must already be declared on the first stub-bearing request");
  assert.doesNotMatch(JSON.stringify(f.contexts[2]), /Historical invocation/);
  const toolResult = f.manager.getBranch().find((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === RECALL_TOOL);
  const page = JSON.parse(toolResult.message.content[0].text);
  assert.equal(page.payload.length, 300); assert.match(page.payload, /OLD_OBSERVATION=17/);
  assert.match(JSON.stringify(f.contexts[3]), /OLD_OBSERVATION=17/);
  await f.session.prompt("/context-archive off");
  f.replies.push("Full retained originals restored"); await f.session.prompt("Continue with archival disabled");
  assert.match(JSON.stringify(f.contexts[4]), /Historical invocation/);
  assert.match(JSON.stringify(f.contexts[4]), /OLD_OBSERVATION=17/);
  assert.ok(!f.manager.buildSessionProjection().messages.some((m) => JSON.stringify(m).includes("Context archived")));
  await f.session.reload();
  f.replies.push("Reload retained off"); await f.session.prompt("Check after reload");
  assert.match(JSON.stringify(f.contexts[5]), /Historical invocation/);
  assert.equal(existsSync(join(f.dir, "context-archive.json")), false, "session controls never create a global defaults file");
  assert.equal(sessionOverrides(f.manager.getEntries(), f.manager.getSessionId()).enabled, false);
  assert.deepEqual(f.errors, []);
});

test("real Pi: find locates old evidence after compaction while OFF, then read verifies its excerpt", async t => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive on"); f.replies.push("Archived."); await f.session.prompt("Continue");
  const tail = f.manager.getBranch().findLast(e => e.type === "message" && e.message.role === "assistant").id;
  f.manager.appendCompaction("Recent checkpoint without the observation", tail, 80000);
  await f.session.prompt("/context-archive off"); await f.session.reload();
  const call = (id, args) => ({ type: "toolCall", name: RECALL_TOOL, id, arguments: args });
  f.replies.push([call("seek-old", { action: "find", query: "OLD_OBSERVATION" }), call("seek-absent", { action: "find", query: "ABSENT_RECORD" })], "Consulted the archive.");
  await f.session.prompt("Find the old observation and check the absent record");
  const reply = id => {
    const msg = f.manager.getBranch().find(e => e.type === "message" && e.message.role === "toolResult" && e.message.toolCallId === id).message;
    assert.equal(msg.isError, false, msg.content[0].text);
    return JSON.parse(msg.content[0].text);
  };
  const found = reply("seek-old"), absent = reply("seek-absent");
  assert.equal(found.matches.length, 1); assert.equal(found.nextOffset, null);
  assert.deepEqual(absent.matches, []); assert.equal(absent.nextOffset, null);
  const hit = found.matches[0];
  assert.equal(hit.entryId, f.ids.output); assert.match(hit.excerpt, /OLD_OBSERVATION=17/);
  f.replies.push([call("verify", { action: "read", entryId: hit.entryId, sha256: hit.sha256, offset: hit.readOffset, limit: hit.readLimit })], "Verified.");
  await f.session.prompt("Verify the excerpt against the original");
  assert.equal(JSON.parse(`"${reply("verify").payload}"`), hit.excerpt);
  assert.equal(f.contexts.length, 5, "find adds no inference outside normal agent tool turns");
  assert.deepEqual(f.errors, []);
});

test("real Pi: find rejects a non-string literal and fractional cursor rather than searching a coerced value", async t => {
  const f = await fixture(t, 80000); await f.session.prompt("/context-archive on");
  f.replies.push("First boundary"); await f.session.prompt("Archive eligible evidence");
  for (const [id, args] of [["not-string", { query: null }], ["not-integer", { query: "OLD_OBSERVATION", offset: 1.9 }]]) {
    f.replies.push([{ type: "toolCall", id, name: RECALL_TOOL, arguments: { action: "find", ...args } }], "Done");
    await f.session.prompt("Attempt the requested literal search");
  }
  const results = f.manager.getBranch().filter(e => e.type === "message" && e.message.role === "toolResult" && e.message.toolName === RECALL_TOOL);
  assert.deepEqual(results.map(e => e.message.isError), [true, true]);
});

test("real Pi: archive is on by default, counts cached provider usage, and invalidates usage after edits and compaction", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 1000000);
  const before = readFileSync(f.manager.getSessionFile(), "utf8");
  f.usages.push({ ...usage, input: 2, output: 391, cacheRead: 802001, cacheWrite: 4490, totalTokens: 806884 });
  f.replies.push("Boundary with provider accounting"); await f.session.prompt("Continue");
  const catalog = recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 });
  assert.equal(catalog.total, 2, "cached tokens count toward the high watermark even when character estimate is low");
  assert.ok(readFileSync(f.manager.getSessionFile(), "utf8").startsWith(before));
  assert.ok(f.session.getContextUsage().tokens < 700000, "pre-edit provider usage must not trigger another batch at settlement");
  await f.session.reload();
  assert.ok(f.session.getContextUsage().tokens < 700000, "reload must retain usage invalidation");
  const tail = f.manager.getBranch().findLast((e) => e.type === "message" && e.message.role === "assistant").id;
  f.manager.appendCompaction("Small native checkpoint", tail, 806884);
  assert.equal(f.session.getContextUsage().tokens, null, "pre-compaction usage must not be reused");
  await f.session.reload();
  f.replies.push("Fresh small response"); await f.session.prompt("Continue after compaction");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.ok(f.session.getContextUsage().tokens < 700000);
  assert.equal(f.contexts.length, 2, "archiving never starts an extra request");
  assert.deepEqual(f.errors, []);
});

test("real Pi: one boundary archives the 64 oldest results, the default bound, and the next request carries their stubs", { timeout: 30000 }, async (t) => {
  // 160 old results of about 5,000 estimated tokens each in a window of 900,000: above the high watermark, and still
  // above the low one after 64 of them are archived, so that the bound on targets is what ends the batch.
  const history = (manager) => {
    manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
    const results = Array.from({ length: 160 }, (_, i) => toolGroup(manager, `call-${i}`, 0).output);
    recentTurns(manager);
    return results;
  };
  const f = await fixtureOf(t, 900000, [], "openai-completions", history, []);
  f.replies.push("Boundary reached"); await f.session.prompt("Continue");
  const entries = f.manager.getEntries();
  assert.deepEqual(entries.filter((e) => e.type === "context_edit").map((e) => e.targetId), f.ids.slice(0, 64));
  assert.equal(manifests(entries).length, 64);
  // One batch: after the answer the turn holds a manifest and an edit per target, then the record that no request
  // marked the prompt cache for it (requests of this API carry no breakpoints), and nothing else.
  const answer = entries.findLastIndex((e) => e.type === "message" && e.message.role === "assistant");
  assert.deepEqual(entries.slice(answer + 1).map((e) => e.type), [...Array.from({ length: 64 }, () => ["custom", "context_edit"]).flat(), "custom"]);
  assert.deepEqual([entries.at(-1).customType, entries.at(-1).data], [MARK_TYPE, { version: 1, batch: "unmarked" }]);
  f.replies.push("Stubs seen"); await f.session.prompt("Continue with the archived context");
  const sent = f.contexts[1].messages.filter((m) => m.role === "toolResult").map((m) => JSON.stringify(m.content));
  assert.equal(sent.length, 160);
  assert.deepEqual(sent.map((content) => content.includes("Context archived")), Array.from({ length: 160 }, (_, i) => i < 64));
  assert.equal(f.manager.getEntries().filter((e) => e.type === "context_edit").length, 64, "below the high watermark nothing more is archived");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 64);
  assert.deepEqual(f.errors, []);
});

test("real Pi: session override persists through reload/resume; new forks inherit global default", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive default on");
  await f.session.prompt("/context-archive off");
  assert.equal(f.contexts.length, 0, "configuration never starts inference");
  assert.equal(JSON.parse(readFileSync(join(f.dir, "context-archive.json"), "utf8")).enabled, true);
  await f.session.reload();
  assert.ok(!f.session.getActiveToolNames().includes(RECALL_TOOL));
  const resumed = sdk.SessionManager.open(f.manager.getSessionFile());
  assert.equal(sessionOverrides(resumed.getEntries(), resumed.getSessionId()).enabled, false);
  assert.ok(resumed.getEntries().some((e) => e.type === "custom" && e.customType === SESSION_SETTING_TYPE));
  const forked = sdk.SessionManager.forkFrom(f.manager.getSessionFile(), join(f.dir, "child"), f.dir);
  assert.notEqual(forked.getSessionId(), resumed.getSessionId());
  assert.deepEqual(sessionOverrides(forked.getEntries(), forked.getSessionId()), { enabled: null, thresholds: null });
  const branchFile = resumed.createBranchedSession(resumed.getLeafId());
  const branched = sdk.SessionManager.open(branchFile);
  assert.notEqual(branched.getSessionId(), f.manager.getSessionId());
  assert.deepEqual(sessionOverrides(branched.getEntries(), branched.getSessionId()), { enabled: null, thresholds: null });
  f.replies.push("Disabled for this session"); await f.session.prompt("Continue without archival");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 0);
  await f.session.prompt("/context-archive inherit");
  assert.ok(f.session.getActiveToolNames().includes(RECALL_TOOL));
  f.replies.push("Inherited default enables archival"); await f.session.prompt("Continue using the default");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.deepEqual(f.errors, []);
});

test("real Pi: configured trigger suppresses then permits archival at completed boundaries", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive on");
  await f.session.prompt("/context-archive default thresholds 100 90");
  f.replies.push("Below configured trigger"); await f.session.prompt("Continue");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 0);
  await f.session.prompt("/context-archive default thresholds 60 40");
  f.replies.push("Above configured trigger"); await f.session.prompt("Continue again");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.deepEqual(JSON.parse(readFileSync(join(f.dir, "context-archive.json"), "utf8")), { version: 3, thresholds: { highWatermark: 0.6, lowWatermark: 0.4 } });
  assert.equal(f.contexts.length, 2);
  assert.deepEqual(f.errors, []);
});

test("real Pi: session thresholds persist across reload/resume, ignore global updates and reset independently", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive default on");
  await f.session.prompt("/context-archive default thresholds 60 40");
  await f.session.prompt("/context-archive thresholds 100 90");
  f.replies.push("Session trigger keeps full context"); await f.session.prompt("Continue");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 0);
  await f.session.reload();
  const resumed = sdk.SessionManager.open(f.manager.getSessionFile());
  assert.deepEqual(sessionOverrides(resumed.getEntries(), resumed.getSessionId()), { enabled: null, thresholds: { highWatermark: 1, lowWatermark: 0.9 } });
  await f.session.prompt("/context-archive default thresholds 65 50");
  f.replies.push("Session trigger still wins"); await f.session.prompt("Continue again");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 0);
  const forked = sdk.SessionManager.forkFrom(f.manager.getSessionFile(), join(f.dir, "threshold-child"), f.dir);
  assert.deepEqual(sessionOverrides(forked.getEntries(), forked.getSessionId()), { enabled: null, thresholds: null });
  await f.session.prompt("/context-archive thresholds inherit");
  f.replies.push("Global trigger now applies"); await f.session.prompt("Continue with default thresholds");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.deepEqual(sessionOverrides(f.manager.getEntries(), f.manager.getSessionId()), { enabled: null, thresholds: null });
  assert.deepEqual(JSON.parse(readFileSync(join(f.dir, "context-archive.json"), "utf8")), { version: 3, enabled: true, thresholds: { highWatermark: 0.65, lowWatermark: 0.5 } });
  assert.equal(f.contexts.length, 3);
  assert.deepEqual(f.errors, []);
});

test("real Pi: explicit ON repairs an independently deactivated recovery tool", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000);
  await f.session.prompt("/context-archive on");
  f.session.setActiveToolsByName(["bash"]);
  assert.ok(!f.session.getActiveToolNames().includes(RECALL_TOOL));
  await f.session.prompt("/context-archive on");
  assert.ok(f.session.getActiveToolNames().includes(RECALL_TOOL), "explicit ON must repair deactivation");
  assert.deepEqual(f.errors, []);
});

test("real Pi: an overview extension loaded beside it collects the entry; its actions are commands of the session", { timeout: 15000 }, async (t) => {
  const seen = [];
  const overview = (pi) => {
    pi.registerCommand("overview", { description: "Collect the entries", handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
      for (const entry of collectPonyEntries(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter((action) => !commands.has(action.command.split(" ")[0])), summary: entry.summary(ctx) });
      }
    } });
  };
  const f = await fixture(t, 80000, [overview]);
  await f.session.prompt("/overview");
  assert.deepEqual(f.errors, []);
  assert.deepEqual(seen.map(({ id, unregistered }) => ({ id, unregistered })), [{ id: "context-archive", unregistered: [] }]);
  assert.deepEqual(seen[0].summary.state, { text: "on · global default", state: "ok" });
  assert.deepEqual(seen[0].summary.facts.map((group) => group.map((fact) => fact.label)), [["State", "Context", "Thresholds"]]);
});

test("real Pi: abort cannot archive an otherwise eligible history or restart the run", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000); await f.session.prompt("/context-archive on");
  f.replies.push(null);
  const pending = f.session.prompt("Wait for cancellation"); await eventually(() => f.contexts.length === 1);
  await f.session.abort(); await pending;
  assert.equal(f.manager.getBranch().filter((e) => e.type === "custom" && e.customType === ARCHIVE_TYPE).length, 0);
  assert.equal(f.contexts.length, 1); assert.deepEqual(f.errors, []);
});

test("real Pi: corrupt archive prevents a provider request rather than sending unverifiable stubs", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000); await f.session.prompt("/context-archive on");
  f.manager.appendCustomEntry(ARCHIVE_TYPE, { version: 999 });
  f.replies.push("Must never be requested");
  await f.session.prompt("Do not send unverifiable evidence");
  assert.equal(f.contexts.length, 0);
  assert.ok(f.errors.some((e) => e.error.includes("manifest")));
});

test("real Pi: native compaction excludes stubs but original archive remains available on reload", { timeout: 15000 }, async (t) => {
  const f = await fixture(t, 80000); await f.session.prompt("/context-archive on");
  f.replies.push("Archive first"); await f.session.prompt("Continue");
  const item = recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).items.find((i) => i.entryId === f.ids.output);
  const tail = f.manager.getBranch().findLast((e) => e.type === "message" && e.message.role === "assistant").id;
  f.manager.appendCompaction("Structured task state retained by a native checkpoint", tail, 80000);
  await f.session.reload();
  assert.match(recallArchive(f.manager.getBranch(), { action: "read", ...item, offset: 0, limit: 300 }).payload, /OLD_OBSERVATION=17/);
  await f.session.prompt("/context-archive off"); f.replies.push("Checkpoint stays authoritative"); await f.session.prompt("Continue after native compaction");
  assert.doesNotMatch(JSON.stringify(f.contexts.at(-1)), /OLD_OBSERVATION=17/);
  assert.match(JSON.stringify(f.contexts.at(-1)), /Structured task state retained/);
  assert.deepEqual(f.errors, []);
});

const thinking = (label) => ({ type: "thinking", thinking: label, thinkingSignature: `signature of ${label}` });
const RECENT = [0, 1, 2, 3, 4, 5, 6].map((i) => `recent ${i}`);
/**
 * `productionHistory` as answers of the Anthropic API with a thinking block each, under a leading system message.
 * Its last two answers the rule leaves as they are: one is thinking alone, the other's thinking item has no
 * signature, so pi sends it as text.
 */
function thinkingHistory(manager) {
  let clock = 0;
  const answer = (...content) => manager.appendMessage(assistant(content, { api: "anthropic-messages", timestamp: ++clock }));
  manager.appendMessage({ role: "system", content: "The prompt of an earlier run.", timestamp: ++clock });
  manager.appendMessage({ role: "user", content: "Preserve authorization: only local fixture edits allowed.", timestamp: ++clock });
  answer(thinking("of the archived call"), { type: "toolCall", id: "old-call", name: "bash", arguments: { command: "# Historical invocation\n" + "s".repeat(100000) } });
  manager.appendMessage({ role: "toolResult", toolCallId: "old-call", toolName: "bash", content: [{ type: "text", text: "OLD_OBSERVATION=17\n" + "o".repeat(100000) }], isError: false, timestamp: ++clock });
  for (const label of RECENT) answer(thinking(label), { type: "text", text: `Recent working state\n` + "t".repeat(12000) });
  answer(thinking("alone"));
  answer({ type: "thinking", thinking: "unsigned" }, { type: "text", text: "Shown" });
}
const HISTORY_THOUGHTS = ["of the archived call", ...RECENT, "alone", "unsigned"];
const EVERY = [...HISTORY_THOUGHTS, "before the pass", "after the pass"];
/** The thinking items of the history that every request holds: the edited answer's own, and the two the rule leaves. */
const KEPT = ["of the archived call", "alone", "unsigned"];
const HISTORY_ROLES = ["system", "user", "assistant", "toolResult", ...RECENT.map(() => "assistant"), "assistant", "assistant"];
const thoughts = (messages) => messages.flatMap((message) => message.role === "assistant" ? message.content.filter((part) => part.type === "thinking").map((part) => part.thinking) : []);
const roles = (messages) => messages.map((message) => message.role);
const sessionMessages = (manager) => manager.getBranch().flatMap((entry) => entry.type === "message" ? [entry.message] : []);
/**
 * One prompt with an archive pass between its two requests (the pass's edits follow the first answer, and make stale
 * the answers after the archived call), then another prompt: the messages of the three requests.
 */
async function passWithinATurn(f) {
  f.replies.push([thinking("before the pass"), { type: "toolCall", id: "list", name: RECALL_TOOL, arguments: { action: "list" } }], [thinking("after the pass"), { type: "text", text: "Done." }]);
  await f.session.prompt("Continue, then look at the archive");
  f.replies.push("Next"); await f.session.prompt("Continue");
  assert.deepEqual(f.errors, [], "nothing is aborted");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.equal(f.contexts.length, 3);
  return f.contexts.map((context) => context.messages);
}

test("real Pi: while ON a request leaves out the stale thinking blocks of finished turns and moves no system message; a settings fault and OFF send every block", { timeout: 15000 }, async (t) => {
  const f = await fixtureOf(t, 80000, [], "anthropic-messages", thinkingHistory, []);
  const [first, second, third] = await passWithinATurn(f);
  assert.deepEqual(thoughts(first), HISTORY_THOUGHTS, "nothing is archived yet");
  assert.deepEqual(thoughts(second), [...KEPT, "before the pass"], "the turn in progress keeps its stale block");
  assert.deepEqual(thoughts(third), [...KEPT, "after the pass"], "its turn finished, the stale block is left out");
  // The session's leading system message, and the one pi put after the history when it opened the session.
  const turn = ["system", "user", "assistant", "toolResult"];
  assert.deepEqual([first, second, third].map(roles), [[...HISTORY_ROLES, "system", "user"], [...HISTORY_ROLES, ...turn], [...HISTORY_ROLES, ...turn, "assistant", "user"]]);
  assert.deepEqual(thoughts(sessionMessages(f.manager)), EVERY, "the session keeps every block");

  const defaults = join(f.dir, "context-archive.json");
  writeFileSync(defaults, "{ no JSON");
  f.replies.push("With a fault"); await f.session.prompt("Continue with unreadable defaults");
  assert.deepEqual(thoughts(f.contexts[3].messages), EVERY, "a settings fault");
  rmSync(defaults);
  await f.session.prompt("/context-archive off");
  f.replies.push("Everything again"); await f.session.prompt("Continue with archival disabled");
  assert.deepEqual(thoughts(f.contexts[4].messages), EVERY, "OFF");
  assert.deepEqual(f.errors, []);
});

/** What the `context` handler of an extension loaded before this one may do. */
const EARLIER_HANDLERS = {
  "returns the session's own messages": (_event, ctx) => ({ messages: ctx.sessionManager.buildSessionContext().messages.filter((message) => message.role !== "system") }),
  "freezes the messages it is given": (event) => { for (const message of event.messages) { Object.freeze(message); Object.freeze(message.content); } },
};
for (const [what, handler] of Object.entries(EARLIER_HANDLERS)) {
  test(`real Pi: after an earlier context handler that ${what} the request is stripped by copies: the session keeps its blocks, and nothing is aborted`, { timeout: 15000 }, async (t) => {
    const f = await fixtureOf(t, 80000, [], "anthropic-messages", thinkingHistory, [handler]);
    const [, second, third] = await passWithinATurn(f);
    assert.deepEqual(thoughts(sessionMessages(f.manager)), EVERY, "the session keeps every block");
    assert.deepEqual([thoughts(second), thoughts(third)], [[...KEPT, "before the pass"], [...KEPT, "after the pass"]]);
  });
}

/**
 * An earlier `context` handler after which pi skips the next one, as it does when an extension leaves a faulty
 * message behind: when the prompt says so, the prompt's role throws at its next reading, which is pi's own.
 */
const skipsTheNextHandler = (event) => {
  const prompt = event.messages.findLast((message) => message.role === "user");
  if (!JSON.stringify(prompt.content).includes("while pi skips the next context handler")) return;
  let read = false;
  Object.defineProperty(prompt, "role", { enumerable: true, get() { if (read) return "user"; read = true; throw new Error("a role that throws once"); } });
};
/** What may become of the global defaults between two requests of a session, without a word to its extension instance. */
const DEFAULTS_BECOME = {
  "switched OFF by another session": (path) => new FilePreferenceStore(path).writeOverrides({ enabled: false }),
  "unreadable": (path) => writeFileSync(path, "{ no JSON"),
};
for (const [what, change] of Object.entries(DEFAULTS_BECOME)) {
  test(`real Pi: a request whose context handler pi skipped is not stripped by the ON of the request before it, the defaults ${what} in between`, { timeout: 15000 }, async (t) => {
    const f = await fixtureOf(t, 80000, [], "anthropic-messages", thinkingHistory, [skipsTheNextHandler]);
    const [, , third] = await passWithinATurn(f);
    assert.deepEqual(thoughts(third), [...KEPT, "after the pass"], "ON");
    change(join(f.dir, "context-archive.json"));
    f.replies.push("Unstripped"); await f.session.prompt("Continue while pi skips the next context handler");
    assert.deepEqual(f.errors.map((error) => [error.extensionPath, error.event, error.error]), [[extensionPath, "context", "a role that throws once"]], "pi skipped the archive's context handler");
    assert.deepEqual(thoughts(f.contexts[3].messages), EVERY);
    // The premise: by these defaults the archive is not ON.
    f.replies.push("As the defaults say"); await f.session.prompt("Continue");
    assert.deepEqual([thoughts(f.contexts[4].messages), f.errors.length], [EVERY, 1]);
  });
}

test("real Pi: the search index appears beside the session file, and after a reload a find in both modes answers from it", { timeout: 20000 }, async (t) => {
  const f = await fixture(t, 80000);
  const directory = `${f.manager.getSessionFile()}.search`;
  assert.equal(existsSync(directory), false);
  f.replies.push("Archived."); await f.session.prompt("Continue");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  assert.equal(statSync(directory).mode & 0o777, 0o700, "private, as the session file's words are in it");
  assert.equal(documentsIn(directory), 2, "the archived command and the archived result");

  await f.session.reload();
  const call = (id, args) => ({ type: "toolCall", name: RECALL_TOOL, id, arguments: args });
  // The new extension instance learns what the directory holds at its first boundary, which ends the first turn.
  f.replies.push([call("early", { action: "find", mode: "words", query: "old observation" })], "Looked once.");
  await f.session.prompt("Look for the old observation by its words");
  // What tells a literal find through the index from one that reads every archive: an original that cannot hold the
  // literal is not read, so a change made to it in place is not met. The archived command is changed here, for the
  // length of the next prompt; a find that reads every archive refuses at this point, whatever it looks for.
  const literal = { action: "find", query: "OLD_OBSERVATION" };
  const archivedCall = f.manager.getEntry(f.ids.input).message.content[0].arguments, command = archivedCall.command;
  archivedCall.command += " # changed in place after it was indexed";
  assert.throws(() => recallArchive(f.manager.getBranch(), { ...literal, offset: 0, limit: 4 }), /Context archive original missing, changed, or duplicated/);
  f.replies.push([call("words", { action: "find", mode: "words", query: "old observation" }), call("literal", literal),
    call("absent", { action: "find", query: "ABSENT_RECORD" }), call("refused", { action: "find", mode: "words", query: "=?=" })],
    "Consulted the archive.");
  await f.session.prompt("Find the old observation by its words and by its text");
  archivedCall.command = command;
  const answer = (id) => f.manager.getBranch().find((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolCallId === id).message;
  const reply = (id) => { const message = answer(id); assert.equal(message.isError, false, message.content[0].text); return JSON.parse(message.content[0].text); };
  assert.deepEqual([reply("early").hits, reply("early").unindexed], [[], 2], "before that boundary the answer says that nothing is indexed");
  const ranked = reply("words"), found = reply("literal");
  assert.deepEqual([ranked.total, ranked.unindexed, ranked.nextOffset], [1, 0, null]);
  assert.equal(ranked.hits[0].entryId, f.ids.output); assert.match(ranked.hits[0].excerpt, /^OLD_OBSERVATION=17\n/);
  // Answered, not refused: the index named the archived result alone, and the changed command was not read.
  assert.equal(found.matches.length, 1); assert.equal(found.matches[0].entryId, f.ids.output);
  assert.deepEqual(reply("absent").matches, []);
  assert.equal(answer("refused").isError, true);
  assert.match(answer("refused").content[0].text, /Context archive search refused: the query has no word character/);
  for (const hit of [ranked.hits[0], found.matches[0]]) {
    const read = recallArchive(f.manager.getBranch(), { action: "read", entryId: hit.entryId, sha256: hit.sha256, offset: hit.readOffset, limit: hit.readLimit });
    assert.equal(JSON.parse(`"${read.payload}"`), hit.excerpt);
  }
  assert.equal(documentsIn(directory), 2, "the index of before the reload, with nothing added");
  assert.deepEqual(f.errors, []);
});

/** The recall tool as each request of a session declared it to the provider, and the answer to a tool call by its id. */
const declaredRecall = (f) => f.contexts.flatMap((context) => context.messages.filter((m) => m.role === "system").flatMap((m) => m.toolsAdded ?? [])).filter((tool) => tool.name === RECALL_TOOL);
const answerTo = (f, id) => f.manager.getBranch().find((e) => e.type === "message" && e.message.role === "toolResult" && e.message.toolCallId === id).message;

test("real Pi: without the hybrid switch file the tool is declared as before the hybrid mode existed, and a hybrid find is an unknown mode", { timeout: 20000 }, async (t) => {
  const f = await fixture(t, 80000);
  assert.equal(existsSync(join(f.dir, "context-archive-hybrid.json")), false);
  f.replies.push("Archived."); await f.session.prompt("Continue");
  f.replies.push([{ type: "toolCall", name: RECALL_TOOL, id: "hybrid", arguments: { action: "find", mode: "hybrid", query: "what was observed" } }], "Asked.");
  await f.session.prompt("Ask the archive by meaning");
  const declared = declaredRecall(f);
  assert.ok(declared.length > 0);
  for (const tool of declared) assert.deepEqual([tool.description, JSON.stringify(tool.parameters)], [BASE_DESCRIPTION, BASE_PARAMETERS]);
  assert.equal(answerTo(f, "hybrid").isError, true);
  assert.match(answerTo(f, "hybrid").content[0].text, /find mode must be one of: literal, words$/);
  assert.deepEqual(f.errors, []);
});

test("real Pi: with the hybrid switch file and no embedding service the tool names the mode and refuses it with the reason; the rest is as before", { timeout: 20000 }, async (t) => {
  // Pi's agent directory is the fixture's directory, where the session is made: the switch is there before the session starts.
  const switched = (manager) => { writeFileSync(join(manager.getSessionDir(), "context-archive-hybrid.json"), '{"version":1,"enabled":true}'); return productionHistory(manager); };
  const f = await fixtureOf(t, 80000, [], "openai-completions", switched, []);
  f.replies.push("Archived."); await f.session.prompt("Continue");
  assert.equal(recallArchive(f.manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total, 2);
  const call = (id, args) => ({ type: "toolCall", name: RECALL_TOOL, id, arguments: args });
  f.replies.push([call("hybrid", { action: "find", mode: "hybrid", query: "what was observed" }), call("literal", { action: "find", query: "OLD_OBSERVATION" })], "Asked.");
  await f.session.prompt("Ask the archive by meaning and by text");
  const declared = declaredRecall(f);
  assert.ok(declared.length > 0);
  for (const tool of declared) assert.equal(tool.description, HYBRID_DESCRIPTION);
  assert.equal(answerTo(f, "hybrid").isError, true);
  assert.match(answerTo(f, "hybrid").content[0].text, /Context archive semantic search refused: no embedding service is configured$/);
  assert.equal(answerTo(f, "literal").isError, false);
  assert.equal(JSON.parse(answerTo(f, "literal").content[0].text).matches.length, 1);
  await f.session.prompt("/context-archive status");
  assert.deepEqual(f.errors, []);
});

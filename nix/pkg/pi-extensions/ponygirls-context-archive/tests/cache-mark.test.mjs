import assert from "node:assert/strict";
import test from "node:test";
import { createServer } from "node:http";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import * as sdk from "@earendil-works/pi-coding-agent";
import { ARCHIVE_TYPE, RECALL_TOOL, recallArchive } from "../src/archive.ts";
import { decidePass, firstChanged, latestAnswer, markBefore, markRoom } from "../src/cache-mark.ts";
import { assistant } from "./fixtures.mjs";

const extensionPath = resolve(import.meta.dirname, "../index.ts");
const PROVIDER = "archive-wire";
const MODEL = "scripted";

/** The events of one answer of the Anthropic Messages API, as the endpoint streams them. */
function answerEvents(reply, inputTokens) {
  const blocks = typeof reply === "string" ? [{ type: "text", text: reply }] : reply;
  const usage = { input_tokens: inputTokens, output_tokens: 1, cache_creation_input_tokens: 0, cache_read_input_tokens: 0 };
  const events = [{ type: "message_start", message: { id: "msg_fixture", type: "message", role: "assistant", model: MODEL, content: [], stop_reason: null, stop_sequence: null, usage } }];
  for (const [index, block] of blocks.entries()) {
    if (block.type === "text") {
      events.push({ type: "content_block_start", index, content_block: { type: "text", text: "" } }, { type: "content_block_delta", index, delta: { type: "text_delta", text: block.text } });
    } else {
      events.push({ type: "content_block_start", index, content_block: { type: "tool_use", id: block.id, name: block.name, input: {} } },
        { type: "content_block_delta", index, delta: { type: "input_json_delta", partial_json: JSON.stringify(block.arguments) } });
    }
    events.push({ type: "content_block_stop", index });
  }
  events.push({ type: "message_delta", delta: { stop_reason: blocks.some((block) => block.type === "toolCall") ? "tool_use" : "end_turn", stop_sequence: null }, usage: { output_tokens: 5 } }, { type: "message_stop" });
  return events;
}

/**
 * A session of real Pi whose model is served by pi's own adapter of the Anthropic Messages API from an endpoint
 * on this host: `bodies` are the requests as the endpoint received them, after every extension's handlers.
 * The endpoint reports the size of each request as its input, so the archive sees the pressure of the history.
 */
async function wireFixture(t, contextWindow, history) {
  const dir = mkdtempSync(join(tmpdir(), "context-archive-wire-"));
  const bodies = []; const replies = [];
  const server = createServer((request, response) => {
    const chunks = [];
    request.on("data", (chunk) => chunks.push(chunk));
    request.on("end", () => {
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      bodies.push(body);
      const reply = replies.shift();
      if (reply === undefined) { response.writeHead(500, { "content-type": "application/json" }); response.end(JSON.stringify({ type: "error", error: { type: "api_error", message: "no unexpected inference" } })); return; }
      response.writeHead(200, { "content-type": "text/event-stream" });
      for (const event of answerEvents(reply, Math.ceil(JSON.stringify(body.messages).length / 4))) response.write(`event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`);
      response.end();
    });
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager: settings,
    additionalExtensionPaths: [extensionPath], noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  runtime.registerProvider(PROVIDER, { api: "anthropic-messages", apiKey: "fixture-only", baseUrl: `http://127.0.0.1:${server.address().port}`,
    models: [{ id: MODEL, name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow, maxTokens: 1000 }] });
  const manager = sdk.SessionManager.create(dir, dir); history(manager);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime, model: runtime.getModel(PROVIDER, MODEL),
    thinkingLevel: "off", settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: ["bash", RECALL_TOOL] });
  const errors = []; await session.bindExtensions({ mode: "rpc", onError: (e) => errors.push(e) });
  t.after(async () => {
    await session.abort(); session.dispose();
    await new Promise((done) => server.close(done));
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true, force: true });
  });
  return { session, manager, bodies, replies, errors };
}

const OLD_COMMAND = "# Historical invocation";
/** A small call with its result, then a large one with a large result, then seven recent answers. */
function wireHistory(manager) {
  let clock = 0;
  const answer = (...content) => manager.appendMessage(assistant(content, { api: "anthropic-messages", provider: PROVIDER, model: MODEL, timestamp: ++clock }));
  manager.appendMessage({ role: "user", content: "Preserve authorization: only local fixture edits allowed.", timestamp: ++clock });
  answer({ type: "text", text: "Looking." }, { type: "toolCall", id: "first-call", name: "bash", arguments: { command: "echo small" } });
  manager.appendMessage({ role: "toolResult", toolCallId: "first-call", toolName: "bash", content: [{ type: "text", text: "small" }], isError: false, timestamp: ++clock });
  answer({ type: "toolCall", id: "old-call", name: "bash", arguments: { command: `${OLD_COMMAND}\n` + "s".repeat(100000) } });
  manager.appendMessage({ role: "toolResult", toolCallId: "old-call", toolName: "bash", content: [{ type: "text", text: "OLD_OBSERVATION=17\n" + "o".repeat(100000) }], isError: false, timestamp: ++clock });
  for (let i = 0; i < 7; i++) answer({ type: "text", text: `Recent working state ${i}\n` + "t".repeat(12000) });
}

const contentBlocks = (message) => Array.isArray(message.content) ? message.content : [{ type: "text", text: message.content }];
/** The breakpoints of a request, each named by where it stands. */
function breakpoints(body) {
  const named = [];
  for (const block of Array.isArray(body.system) ? body.system : []) if (block.cache_control) named.push("system");
  for (const tool of body.tools ?? []) if (tool.cache_control) named.push(`tool ${tool.name}`);
  for (const message of body.messages) for (const block of contentBlocks(message)) {
    if (block.cache_control) named.push(block.type === "tool_result" ? `result of ${block.tool_use_id}` : block.type === "tool_use" ? `call ${block.id}` : `${message.role} text`);
  }
  return named;
}
/** What a request holds up to its breakpoint on the result of `call`, as the provider's cache keys it: without the marks. */
function prefixThrough(body, call) {
  const blocks = body.messages.flatMap((message) => contentBlocks(message).map((block) => ({ role: message.role, block })));
  const end = blocks.findIndex(({ block }) => block.type === "tool_result" && block.tool_use_id === call && block.cache_control);
  assert.notEqual(end, -1, `no breakpoint on the result of ${call}`);
  const unmarked = (value) => JSON.parse(JSON.stringify(value, (key, item) => key === "cache_control" ? undefined : item));
  return JSON.stringify(unmarked({ system: body.system, tools: body.tools, blocks: blocks.slice(0, end + 1) }));
}
const oldCommand = (body) => body.messages.flatMap(contentBlocks).find((block) => block.type === "tool_use" && block.id === "old-call").input.command;
const archived = (manager) => recallArchive(manager.getBranch(), { action: "list", offset: 0, limit: 20 }).total;

test("real Pi, the Anthropic Messages API: a batch waits for one request that marks the cache before its first block, and the request after the batch carries the mark too", { timeout: 20000 }, async (t) => {
  const f = await wireFixture(t, 80000, wireHistory);
  f.replies.push([{ type: "toolCall", id: "list", name: RECALL_TOOL, arguments: { action: "list" } }], "Done.");
  await f.session.prompt("Continue, then look at the archive");
  assert.deepEqual(f.errors, []);
  assert.equal(f.bodies.length, 2);
  const [first, announced] = f.bodies;
  assert.deepEqual(breakpoints(first), ["system", `tool ${RECALL_TOOL}`, "user text"], "pi's own breakpoints, and a free one");
  assert.deepEqual(breakpoints(announced), ["system", `tool ${RECALL_TOOL}`, "result of first-call", "result of list"], "the request before the batch marks the block before the batch's first");
  assert.ok(oldCommand(announced).startsWith(OLD_COMMAND), "the batch is not applied before a request carried the mark");
  assert.equal(archived(f.manager), 2, "the batch is applied after that request");

  f.replies.push("Next"); await f.session.prompt("Continue");
  const after = f.bodies[2];
  assert.match(oldCommand(after), /Context archived/);
  assert.deepEqual(breakpoints(after), ["system", `tool ${RECALL_TOOL}`, "result of first-call", "user text"], "the request after the batch carries the mark");
  assert.equal(prefixThrough(after, "first-call"), prefixThrough(announced, "first-call"), "what stands before the mark is what the marked request before the batch sent");

  f.replies.push("Last"); await f.session.prompt("Continue");
  assert.deepEqual(breakpoints(f.bodies[3]), ["system", `tool ${RECALL_TOOL}`, "user text"], "the mark is dropped when no batch needs it");
  assert.equal(archived(f.manager), 2);
  assert.deepEqual(f.errors, []);
});

const CONTROL = { type: "ephemeral", ttl: "1h" };
const due = (index, id = `call-${index}`) => ({ key: { kind: "tool_result", id }, index });
const passAt = (index, since) => ({ ...due(index), since });

test("a batch is applied under a mark that a request carried and that stands at or before its first block; otherwise it waits one request for its mark", () => {
  // No mark yet: the batch is announced where requests can be marked, and applied at once where they cannot.
  assert.deepEqual(decidePass(null, due(5), "a1", true), { pass: passAt(5, "a1"), apply: false });
  assert.deepEqual(decidePass(null, due(5), "a1", false), { pass: null, apply: true });
  assert.deepEqual(decidePass(null, null, "a1", true), { pass: null, apply: false });
  // No request went out since the mark was set: nothing is applied, whatever is planned.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(5), "a1", true), { pass: passAt(5, "a1"), apply: false });
  assert.deepEqual(decidePass(passAt(5, "a1"), null, "a1", true), { pass: passAt(5, "a1"), apply: false });
  // A request went out under the mark: the batch is applied, and the mark stays for the request after it.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(5), "a2", true), { pass: passAt(5, "a2"), apply: true });
  // So is a batch that begins after the mark: the mark stays where the requests carried it.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(9), "a2", true), { pass: passAt(5, "a2"), apply: true });
  assert.deepEqual(decidePass(passAt(5, "a1"), due(9), "a2", false), { pass: passAt(5, "a2"), apply: true });
  // A batch that begins before the mark waits for a mark of its own; without room for one it is applied at once.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(3), "a2", true), { pass: passAt(3, "a2"), apply: false });
  assert.deepEqual(decidePass(passAt(5, "a1"), due(3), "a2", false), { pass: null, apply: true });
  // Nothing is planned after a marked request: the mark is dropped.
  assert.deepEqual(decidePass(passAt(5, "a1"), null, "a2", true), { pass: null, apply: false });
});

const text = (value, mark) => ({ type: "text", text: value, ...(mark ? { cache_control: mark } : {}) });
const use = (id) => ({ type: "tool_use", id, name: "bash", input: { command: `echo ${id}` } });
const result = (id, mark) => ({ type: "tool_result", tool_use_id: id, content: [{ type: "text", text: `${id} said` }], ...(mark ? { cache_control: mark } : {}) });
/** A request as pi's adapter builds it: the system prompt, the last tool and the last block marked. */
function request(messages) {
  return { model: MODEL, system: [text("system", CONTROL)], tools: [{ name: "read" }, { name: "bash", cache_control: CONTROL }], messages };
}
const conversation = () => [
  { role: "user", content: "Begin" },
  { role: "assistant", content: [{ type: "thinking", thinking: "t", signature: "s" }, text("Two calls."), use("a"), use("b")] },
  { role: "user", content: [result("a"), result("b")] },
  { role: "assistant", content: [{ type: "thinking", thinking: "t", signature: "s" }, use("c")] },
  { role: "user", content: [result("c"), text("Go on.", CONTROL)] },
];

test("a request has room for a mark when it holds its conversation, carries breakpoints and fewer than four", () => {
  assert.deepEqual(markRoom(request(conversation())), { cacheControl: CONTROL });
  const oauth = request(conversation()); oauth.system.unshift(text("identity", CONTROL));
  assert.equal(markRoom(oauth), null, "four breakpoints already");
  const uncached = JSON.parse(JSON.stringify(request(conversation()), (key, value) => key === "cache_control" ? undefined : value));
  assert.equal(markRoom(uncached), null, "a request without breakpoints asks for no caching");
  assert.equal(markRoom({ ...request(conversation()), thread: { id: "thread" } }), null, "a thread's request holds only what is new");
  assert.equal(markRoom({ model: MODEL, input: [] }), null, "another API");
  assert.equal(markRoom(undefined), null);
});

test("the mark goes on the last text or tool result before the block, in a copy of the request", () => {
  const payload = request(conversation());
  const snapshot = JSON.stringify(payload);
  const marksOf = (marked) => breakpoints(marked).slice(2);
  // Before a result that is not the first block of its message: its neighbour.
  assert.deepEqual(marksOf(markBefore(payload, { kind: "tool_result", id: "b" }, CONTROL)), ["result of a", "user text"]);
  // Before the first result of a message: the answer's text, past the calls, which carry no mark.
  assert.deepEqual(marksOf(markBefore(payload, { kind: "tool_result", id: "a" }, CONTROL)), ["assistant text", "user text"]);
  // Before a call: the text of the same answer when one precedes it, else the result before the answer, past the thinking.
  assert.deepEqual(marksOf(markBefore(payload, { kind: "tool_use", id: "b" }, CONTROL)), ["assistant text", "user text"]);
  assert.deepEqual(marksOf(markBefore(payload, { kind: "tool_use", id: "c" }, CONTROL)), ["result of b", "user text"]);
  // A text given as a string becomes one text block.
  const first = { ...payload, messages: [payload.messages[0], { role: "assistant", content: [use("z")] }, ...payload.messages.slice(1)] };
  const marked = markBefore(first, { kind: "tool_use", id: "z" }, CONTROL);
  assert.deepEqual(marked.messages[0], { role: "user", content: [text("Begin", CONTROL)] });
  // The mark is the one given, and nothing else of the request changes.
  const expected = request(conversation()); expected.messages[2].content[0].cache_control = CONTROL;
  assert.deepEqual(markBefore(payload, { kind: "tool_result", id: "b" }, CONTROL), expected);
  assert.equal(JSON.stringify(payload), snapshot, "the request given is not changed");
  // A block that is marked already needs no second mark; a block that is not in the request, or has nothing before it, gets none.
  const already = request(conversation()); already.messages[2].content[0].cache_control = CONTROL;
  assert.equal(markBefore(already, { kind: "tool_result", id: "b" }, CONTROL), already);
  assert.equal(markBefore(payload, { kind: "tool_result", id: "absent" }, CONTROL), null);
  assert.equal(markBefore({ ...payload, messages: payload.messages.slice(3) }, { kind: "tool_use", id: "c" }, CONTROL), null, "only thinking stands before it");
});

test("the first block of a plan is the call or the result of its first archived entry, by its place on the branch", () => {
  const manager = sdk.SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "Begin", timestamp: 1 });
  const answer = manager.appendMessage(assistant([{ type: "text", text: "Two." }, { type: "toolCall", id: "a", name: "bash", arguments: { command: "echo a" } }, { type: "toolCall", id: "b", name: "bash", arguments: { command: "echo b" } }]));
  const output = manager.appendMessage({ role: "toolResult", toolCallId: "a", toolName: "bash", content: [{ type: "text", text: "a said" }], isError: false, timestamp: 2 });
  const branch = manager.getBranch();
  const manifest = (entryId, selection) => ({ type: "custom", customType: ARCHIVE_TYPE, data: { version: 1, entryId, sha256: "0".repeat(64), selection } });
  const edit = (targetId) => ({ type: "context_edit", targetId, replacement: { content: [] } });
  assert.equal(firstChanged([], branch), null);
  assert.deepEqual(firstChanged([manifest(output, { kind: "result" }), edit(output)], branch), { key: { kind: "tool_result", id: "a" }, index: 2 });
  assert.deepEqual(firstChanged([manifest(answer, { kind: "inputs", fields: [{ block: 2, field: "command" }, { block: 1, field: "command" }] }), edit(answer), manifest(output, { kind: "result" }), edit(output)], branch),
    { key: { kind: "tool_use", id: "a" }, index: 1 });
  assert.throws(() => firstChanged([manifest("absent", { kind: "result" })], branch), /no message of the branch/);
  assert.equal(latestAnswer(branch), answer);
  assert.equal(latestAnswer(branch.slice(0, 1)), null);
});

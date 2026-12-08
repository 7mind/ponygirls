import assert from "node:assert/strict";
import test from "node:test";
import { createServer } from "node:http";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import * as sdk from "@earendil-works/pi-coding-agent";
import { ARCHIVE_TYPE, RECALL_TOOL, recallArchive } from "../src/archive.ts";
import { DIGEST_STEP, MARK_TYPE, decidePass, firstChanged, latestAnswer, markAt, markPlace, markRecord, markRoom, prefixDigest, turnAtStake } from "../src/cache-mark.ts";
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
async function wireFixture(t, contextWindow, history, reasoning) {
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
    models: [{ id: MODEL, name: "Scripted", reasoning, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow, maxTokens: 1000 }] });
  const manager = sdk.SessionManager.create(dir, dir); history(manager);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime, model: runtime.getModel(PROVIDER, MODEL),
    thinkingLevel: reasoning ? "low" : "off", settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: ["bash", RECALL_TOOL] });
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
const OPENING = "Preserve authorization: only local fixture edits allowed.";
const historyOf = (build) => (manager) => {
  let clock = 0;
  const answer = (...content) => manager.appendMessage(assistant(content, { api: "anthropic-messages", provider: PROVIDER, model: MODEL, timestamp: ++clock }));
  const result = (id, text) => manager.appendMessage({ role: "toolResult", toolCallId: id, toolName: "bash", content: [{ type: "text", text }], isError: false, timestamp: ++clock });
  const user = (content) => manager.appendMessage({ role: "user", content, timestamp: ++clock });
  user(OPENING);
  build(answer, result, user);
  for (let i = 0; i < 7; i++) answer({ type: "text", text: `Recent working state ${i}\n` + "t".repeat(12000) });
};
/** A small call with its result, then a large one with a large result, then seven recent answers. */
const wireHistory = historyOf((answer, result) => {
  answer({ type: "text", text: "Looking." }, { type: "toolCall", id: "first-call", name: "bash", arguments: { command: "echo small" } });
  result("first-call", "small");
  answer({ type: "toolCall", id: "old-call", name: "bash", arguments: { command: `${OLD_COMMAND}\n` + "s".repeat(100000) } });
  result("old-call", "OLD_OBSERVATION=17\n" + "o".repeat(100000));
});
/** A small call with its result; then one answer with two calls, whose second result is the large one. */
const siblingHistory = historyOf((answer, result) => {
  answer({ type: "toolCall", id: "first-call", name: "bash", arguments: { command: "echo small" } });
  result("first-call", "small");
  answer({ type: "toolCall", id: "sibling-call", name: "bash", arguments: { command: "echo sibling" } }, { type: "toolCall", id: "old-call", name: "bash", arguments: { command: "cat old" } });
  result("sibling-call", "sibling");
  result("old-call", "OLD_OBSERVATION=17\n" + "o".repeat(200000));
});

/** The first turn of `wireHistory`, with an answer after the large call that carries a thinking block; then a second turn. */
const stakeHistory = historyOf((answer, result, user) => {
  answer({ type: "text", text: "Looking." }, { type: "toolCall", id: "first-call", name: "bash", arguments: { command: "echo small" } });
  result("first-call", "small");
  answer({ type: "toolCall", id: "old-call", name: "bash", arguments: { command: `${OLD_COMMAND}\n` + "s".repeat(100000) } });
  result("old-call", "OLD_OBSERVATION=17\n" + "o".repeat(100000));
  answer({ type: "thinking", thinking: "What the old call showed.", thinkingSignature: "signature-of-the-thought" }, { type: "text", text: "Seen." });
  user("A second task.");
});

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
  const f = await wireFixture(t, 80000, wireHistory, false);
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
  // Each marked request leaves a record: what stood before the mark is the same in both.
  const records = f.manager.getEntries().filter((entry) => entry.type === "custom" && entry.customType === MARK_TYPE).map((entry) => entry.data);
  assert.deepEqual(records.map(({ head, prefix, ...rest }) => rest), [
    { version: 1, applied: false, placed: true, message: 2, block: 0, count: announced.messages.length, steps: [] },
    { version: 1, applied: true, placed: true, message: 2, block: 0, count: after.messages.length, steps: [] },
  ]);
  for (const part of ["head", "prefix"]) {
    assert.match(records[0][part], /^[0-9a-f]{64}$/);
    assert.equal(records[1][part], records[0][part], part);
  }
  assert.deepEqual(f.errors, []);
});

test("real Pi, the Anthropic Messages API: the mark stands before the message of the first changed block, not on a tool result beside it", { timeout: 20000 }, async (t) => {
  const f = await wireFixture(t, 80000, siblingHistory, false);
  f.replies.push([{ type: "toolCall", id: "list", name: RECALL_TOOL, arguments: { action: "list" } }], "Done.");
  await f.session.prompt("Continue, then look at the archive");
  assert.deepEqual(f.errors, []);
  const announced = f.bodies[1];
  assert.equal(archived(f.manager), 1, "the large result is archived after the marked request");
  // The API takes a run of tool results as one cache position: a mark on the small result beside the large one
  // would be keyed through the large one, which the batch changes.
  assert.deepEqual(breakpoints(announced), ["system", `tool ${RECALL_TOOL}`, "result of first-call", "result of list"]);
  f.replies.push("Next"); await f.session.prompt("Continue");
  assert.deepEqual(breakpoints(f.bodies[2]), ["system", `tool ${RECALL_TOOL}`, "result of first-call", "user text"]);
  assert.equal(prefixThrough(f.bodies[2], "first-call"), prefixThrough(announced, "first-call"));
  assert.deepEqual(f.errors, []);
});

test("real Pi, the Anthropic Messages API: where the batch takes a thinking block of a finished turn, the mark stands at the message that begins the turn, before and after the batch", { timeout: 20000 }, async (t) => {
  const f = await wireFixture(t, 80000, stakeHistory, true);
  f.replies.push([{ type: "toolCall", id: "list", name: RECALL_TOOL, arguments: { action: "list" } }], "Done.");
  await f.session.prompt("Continue, then look at the archive");
  assert.deepEqual(f.errors, []);
  const announced = f.bodies[1];
  const thoughts = (body) => body.messages.flatMap(contentBlocks).filter((block) => block.type === "thinking").map((block) => block.thinking);
  const marksOf = (body) => body.messages.flatMap((message, index) => contentBlocks(message).some((block) => block.cache_control) ? [index] : []);
  assert.deepEqual(thoughts(announced), ["What the old call showed."], "the request before the batch sends the block that the batch makes stale");
  assert.deepEqual(announced.messages[0].content, [{ type: "text", text: OPENING, cache_control: announced.system.at(-1).cache_control }], "the mark, on the message that begins the turn");
  assert.deepEqual(marksOf(announced), [0, announced.messages.length - 1], "and none on the result before the large call");
  assert.equal(archived(f.manager), 2, "the batch is applied after that request");

  f.replies.push("Next"); await f.session.prompt("Continue");
  const after = f.bodies[2];
  assert.match(oldCommand(after), /Context archived/);
  assert.deepEqual(thoughts(after), [], "the request after the batch leaves the stale block out");
  assert.deepEqual(marksOf(after), [0, after.messages.length - 1], "and carries the mark where the request before the batch did");
  const records = f.manager.getEntries().filter((entry) => entry.type === "custom" && entry.customType === MARK_TYPE).map((entry) => entry.data);
  assert.deepEqual(records.map(({ head, prefix, ...rest }) => rest), [
    { version: 1, applied: false, placed: true, message: 0, block: 0, count: announced.messages.length, steps: [] },
    { version: 1, applied: true, placed: true, message: 0, block: 0, count: after.messages.length, steps: [] },
  ]);
  assert.equal(records[1].prefix, records[0].prefix);
  assert.deepEqual(f.errors, []);
});

const CONTROL = { type: "ephemeral", ttl: "1h" };
const due = (index, id = `call-${index}`) => ({ key: { kind: "tool_result", id }, index });
const passAt = (index, since, applied = false, opening = null) => ({ ...due(index), since, applied, opening });

test("a batch is applied under a mark that a request carried and that stands at or before its first block; otherwise it waits one request for its mark", () => {
  // No mark yet: the batch is announced where requests can be marked, and applied at once where they cannot.
  assert.deepEqual(decidePass(null, due(5), "a1", true), { pass: passAt(5, "a1"), apply: false });
  assert.deepEqual(decidePass(null, due(5), "a1", false), { pass: null, apply: true });
  assert.deepEqual(decidePass(null, null, "a1", true), { pass: null, apply: false });
  // No request went out since the mark was set: nothing is applied, whatever is planned.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(5), "a1", true), { pass: passAt(5, "a1"), apply: false });
  assert.deepEqual(decidePass(passAt(5, "a1"), null, "a1", true), { pass: passAt(5, "a1"), apply: false });
  // A request went out under the mark: the batch is applied, and the mark stays for the request after it.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(5), "a2", true), { pass: passAt(5, "a2", true), apply: true });
  // So is a batch that begins after the mark: the mark stays where the requests carried it.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(9), "a2", true), { pass: passAt(5, "a2", true), apply: true });
  assert.deepEqual(decidePass(passAt(5, "a1"), due(9), "a2", false), { pass: passAt(5, "a2", true), apply: true });
  // A batch that begins before the mark waits for a mark of its own; without room for one it is applied at once.
  assert.deepEqual(decidePass(passAt(5, "a1"), due(3), "a2", true), { pass: passAt(3, "a2"), apply: false });
  assert.deepEqual(decidePass(passAt(5, "a1"), due(3), "a2", false), { pass: null, apply: true });
  // Nothing is planned after a marked request: the mark is dropped.
  assert.deepEqual(decidePass(passAt(5, "a1"), null, "a2", true), { pass: null, apply: false });
  // Where the mark stands is decided by the first request that carries it: a new mark has no place yet, and a
  // mark that requests carried keeps its place through its batch and the batches after it.
  for (const opening of [true, false]) {
    assert.deepEqual(decidePass(passAt(5, "a1", false, opening), due(5), "a1", true), { pass: passAt(5, "a1", false, opening), apply: false });
    assert.deepEqual(decidePass(passAt(5, "a1", false, opening), due(5), "a2", true), { pass: passAt(5, "a2", true, opening), apply: true });
    assert.deepEqual(decidePass(passAt(5, "a2", true, opening), due(9), "a3", true), { pass: passAt(5, "a3", true, opening), apply: true });
    assert.deepEqual(decidePass(passAt(5, "a1", false, opening), due(3), "a2", true), { pass: passAt(3, "a2"), apply: false }, "a mark of its own begins without a place");
  }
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

test("the mark goes on the last block of the last user message before the message of the block, in a copy of the request", () => {
  const payload = request(conversation());
  const snapshot = JSON.stringify(payload);
  const key = (kind, id) => ({ kind, id });
  // A result beside others: not on a neighbour, which is of the same run of tool results, but before the answer.
  assert.deepEqual(markPlace(payload, key("tool_result", "b"), false), { message: 0, block: 0 });
  assert.deepEqual(markPlace(payload, key("tool_result", "a"), false), { message: 0, block: 0 });
  // A call: not on the text of its own answer.
  assert.deepEqual(markPlace(payload, key("tool_use", "b"), false), { message: 0, block: 0 });
  // The message before is the user's: its last block, here the second result.
  assert.deepEqual(markPlace(payload, key("tool_use", "c"), false), { message: 2, block: 1 });
  assert.deepEqual(markPlace(payload, key("tool_result", "c"), false), { message: 2, block: 1 });
  // A user message whose last block cannot carry a mark is passed over, and so is a system message.
  const odd = request(conversation()); odd.messages[2].content.push({ type: "document", source: {} }); odd.messages.splice(3, 0, { role: "system", content: [text("An update.")] });
  assert.deepEqual(markPlace(odd, key("tool_use", "c"), false), { message: 0, block: 0 });
  // A block that is not in the request, or has no user message before it, gets no mark, and the reason is said.
  assert.equal(markPlace(payload, key("tool_result", "absent"), false), "block absent");
  assert.equal(markPlace({ ...payload, messages: payload.messages.slice(1) }, key("tool_use", "a"), false), "no user message before");
  assert.equal(markPlace({ ...payload, messages: [{ role: "user", content: " " }, ...payload.messages.slice(1)] }, key("tool_use", "a"), false), "no user message before", "a blank text carries no mark");

  // The mark is the one given; a text given as a string becomes one text block; nothing else of the request changes.
  const expected = request(conversation()); expected.messages[2].content[1].cache_control = CONTROL;
  assert.deepEqual(markAt(payload, { message: 2, block: 1 }, CONTROL), expected);
  assert.deepEqual(markAt(payload, { message: 0, block: 0 }, CONTROL).messages[0], { role: "user", content: [text("Begin", CONTROL)] });
  assert.equal(JSON.stringify(payload), snapshot, "the request given is not changed");
  // A block that is marked already needs no second mark.
  assert.equal(markAt(expected, { message: 2, block: 1 }, CONTROL), expected);
});

const thought = (type = "thinking") => type === "thinking" ? { type, thinking: "t", signature: "s" } : { type, data: "d" };
/** Two turns: the first of four answers, with a thinking block in the third only; the second begun by its message. */
const twoTurns = (third = [thought(), use("c")]) => [
  { role: "user", content: "Begin" },
  { role: "assistant", content: [use("a")] },
  { role: "user", content: [result("a")] },
  { role: "system", content: [] },
  { role: "assistant", content: [text("On."), use("b")] },
  { role: "user", content: [result("b")] },
  { role: "assistant", content: third },
  { role: "user", content: [result("c")] },
  { role: "assistant", content: [text("Done.")] },
  { role: "user", content: [text("Next", CONTROL)] },
];

test("a turn is at stake when it has ended and an answer of it after the block's message carries a thinking block", () => {
  const key = (kind, id) => ({ kind, id });
  const at = (messages, kind, id) => turnAtStake(request(messages), key(kind, id));
  // The third answer follows the messages of `a` and `b`, and its block becomes stale when one of them changes.
  for (const [kind, id] of [["tool_use", "a"], ["tool_result", "a"], ["tool_use", "b"], ["tool_result", "b"]]) assert.equal(at(twoTurns(), kind, id), true, `${kind} ${id}`);
  assert.equal(at(twoTurns([thought("redacted_thinking"), use("c")]), "tool_result", "b"), true, "a redacted block is dropped like another");
  // A block of the changed answer itself, or of an answer before it, stays as it is.
  assert.equal(at(twoTurns(), "tool_use", "c"), false, "the block stands in the changed answer, before the call");
  assert.equal(at(twoTurns(), "tool_result", "c"), false, "the block stands before the changed result");
  assert.equal(at(twoTurns([text("No thought."), use("c")]), "tool_result", "a"), false, "no answer after it has a thinking block");
  // The turn in progress: nothing begins a turn after the block.
  assert.equal(at(twoTurns().slice(0, 9), "tool_result", "a"), false);
  assert.equal(at([...twoTurns().slice(0, 9), { role: "user", content: [result("late")] }], "tool_result", "a"), false, "tool results begin no turn");
  // A message of tool results and a text begins a turn, and so does a text given as a string.
  assert.equal(at([...twoTurns().slice(0, 9), { role: "user", content: [result("late"), text("And more.")] }], "tool_result", "a"), true);
  assert.equal(at([...twoTurns().slice(0, 9), { role: "user", content: "Next" }], "tool_result", "a"), true);
  // A thinking block of a later turn is none of this turn's.
  assert.equal(at([...twoTurns([text("No thought."), use("c")]), { role: "assistant", content: [thought(), text("Later.")] }], "tool_result", "a"), false);
  assert.equal(at(twoTurns(), "tool_result", "absent"), false, "a block that is not in the request");
});

test("with a turn at stake the mark goes on the message that begins the turn of the block", () => {
  const key = (kind, id) => ({ kind, id });
  const payload = request(twoTurns());
  const snapshot = JSON.stringify(payload);
  // The nearest user message, and the one that begins the turn.
  assert.deepEqual(markPlace(payload, key("tool_result", "b"), false), { message: 2, block: 0 });
  assert.deepEqual(markPlace(payload, key("tool_result", "b"), true), { message: 0, block: 0 });
  assert.deepEqual(markPlace(payload, key("tool_use", "c"), true), { message: 0, block: 0 });
  assert.deepEqual(markPlace(payload, key("tool_use", "a"), true), { message: 0, block: 0 }, "the block follows the beginning at once: both places are one");
  // A block of the second turn: that turn's own beginning, on its last block.
  const second = request([...twoTurns(), { role: "assistant", content: [use("d")] }, { role: "user", content: [result("d")] }, { role: "assistant", content: [use("e")] }, { role: "user", content: [result("e")] }]);
  assert.deepEqual(markPlace(second, key("tool_result", "e"), false), { message: 11, block: 0 });
  assert.deepEqual(markPlace(second, key("tool_result", "e"), true), { message: 9, block: 0 });
  // A beginning of tool results and a text is marked on its last block.
  const mixed = request(twoTurns()); mixed.messages[9] = { role: "user", content: [result("late"), text("Next")] }; mixed.messages.push({ role: "assistant", content: [use("d")] }, { role: "user", content: [result("d")] });
  assert.deepEqual(markPlace(mixed, key("tool_result", "d"), true), { message: 9, block: 1 });
  // A beginning whose last block cannot carry a mark is passed over towards an earlier user message.
  const odd = request(twoTurns()); odd.messages[9] = { role: "user", content: [text("Next"), { type: "document", source: {} }] }; odd.messages.push({ role: "assistant", content: [use("d")] }, { role: "user", content: [result("d")] });
  assert.deepEqual(markPlace(odd, key("tool_result", "d"), true), { message: 7, block: 0 });
  // No message begins a turn before the block: no mark, and the reason is said.
  assert.equal(markPlace({ ...payload, messages: payload.messages.slice(1) }, key("tool_result", "b"), true), "no user message before");
  assert.equal(markPlace(payload, key("tool_result", "absent"), true), "block absent");
  assert.equal(JSON.stringify(payload), snapshot, "the request given is not changed");
});

test("the digests of a marked request: of what it sends before the conversation, and of its messages through the marked one, without the marks", () => {
  const payload = request(conversation());
  const place = { message: 2, block: 1 };
  const digest = prefixDigest(payload, place);
  assert.match(digest.head, /^[0-9a-f]{64}$/);
  assert.match(digest.prefix, /^[0-9a-f]{64}$/);
  assert.deepEqual(digest.steps, [], "fewer messages than one step");
  assert.deepEqual(prefixDigest(markAt(payload, place, CONTROL), place), digest, "a mark does not change them");
  assert.deepEqual(prefixDigest(markAt(payload, { message: 0, block: 0 }, CONTROL), place), digest, "nor a mark that turns a string into a block");
  const later = request(conversation()); later.messages[4].content[0].content = "changed"; later.messages.push({ role: "assistant", content: [text("More.")] });
  assert.deepEqual(prefixDigest(later, place), digest, "what follows the marked message does not change them");
  const changed = (change) => { const other = request(conversation()); change(other); return prefixDigest(other, place); };
  for (const inConversation of [(p) => { p.messages[2].content[0].content = "changed"; }, (p) => { p.messages[1].content.shift(); }]) {
    assert.equal(changed(inConversation).head, digest.head);
    assert.notEqual(changed(inConversation).prefix, digest.prefix);
  }
  for (const before of [(p) => { p.tools.push({ name: "more" }); }, (p) => { p.system[0].text = "other"; }]) {
    assert.notEqual(changed(before).head, digest.head);
    assert.equal(changed(before).prefix, digest.prefix);
  }
});

test("the steps of a record say where the conversation before the mark changed", () => {
  const long = (edit) => request(Array.from({ length: 3 * DIGEST_STEP }, (_, index) => ({ role: index % 2 === 0 ? "user" : "assistant", content: [text(index === edit ? "changed" : `message ${index}`)] })));
  const place = { message: 2 * DIGEST_STEP + 10, block: 0 };
  const steps = (edit) => prefixDigest(long(edit), place).steps;
  assert.equal(steps(-1).length, 2, "one step for every full run of messages through the mark");
  assert.ok(steps(-1).every((step) => /^[0-9a-f]{8}$/.test(step)));
  assert.deepEqual(steps(DIGEST_STEP + 5).map((step, index) => step === steps(-1)[index]), [true, false], "a change in the second run leaves the first step");
  assert.deepEqual(steps(5).map((step, index) => step === steps(-1)[index]), [false, false], "a change in the first run changes every step");
  assert.deepEqual(steps(2 * DIGEST_STEP + 5), steps(-1), "a change after the last full run shows in the prefix alone");
  assert.notEqual(prefixDigest(long(2 * DIGEST_STEP + 5), place).prefix, prefixDigest(long(-1), place).prefix);
});

test("a request that was to carry the mark and carries none says why", () => {
  const payload = request(conversation());
  assert.deepEqual(markRecord(payload, "no room", true), { version: 1, applied: true, placed: false, count: 5, reason: "no room" });
  assert.deepEqual(markRecord(payload, markPlace(payload, { kind: "tool_use", id: "absent" }, false), false), { version: 1, applied: false, placed: false, count: 5, reason: "block absent" });
  const placed = markRecord(payload, { message: 2, block: 1 }, false);
  assert.deepEqual({ ...placed, head: "", prefix: "" }, { version: 1, applied: false, placed: true, message: 2, block: 1, count: 5, head: "", prefix: "", steps: [] });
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

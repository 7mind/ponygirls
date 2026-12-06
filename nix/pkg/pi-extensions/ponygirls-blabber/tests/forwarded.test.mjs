// The guard over a result of another tool that holds text of a search. The other tool is known by data only: the
// shape of `details.forwarded` that the README states ("Search results that another tool forwards"). No code of a
// forwarding tool is used here; the results are written out as that shape says.
import assert from "node:assert/strict";
import test from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { registerBlabber } from "../index.ts";
import { MARKER_ALPHABET } from "../src/framing.ts";
import { OWN_USER_MESSAGE_RULES, OWN_USER_MESSAGE_VARIANT } from "../src/policy.ts";
import { PRODUCTION_TIMING } from "../src/timing.ts";
import { parseForwardedSearches, parseSearchMark, SEARCH_WITHHELD, TOOL_NAME } from "../src/tool.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./support/manual-scheduler.ts";
import { ScriptedService } from "./support/contract.ts";

const SESSION = "01a1d778-c90f-7154-a879-c88f36224964";
const ROOM = "deploy-sync", OTHER_ROOM = "perf-hunt";
const ENDPOINT = "https://blabber.example";
const TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE", CAROL_TOKEN = "CarolCarolCarolCarolCarolCarolCarolCarol123";
const never = new AbortController().signal;
const WITHHELD = { type: "text", text: SEARCH_WITHHELD };

/** The real extension on a hand-made pi, with the in-memory service of the contract suite on a manual clock. */
async function enabledSession() {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = new ScriptedService(scheduler, ["pavel", "alice", "carol"], [SearchMode.Lexical]);
  const handlers = new Map(), commands = new Map(), entries = [];
  const host = { token: TOKEN };
  const accounts = new Map([[TOKEN, "pavel"], [CAROL_TOKEN, "carol"]]);
  let tool = null, active = [], markers = 0;
  const pi = {
    on: (name, handler) => handlers.set(name, handler),
    registerTool: (value) => { tool = value; },
    getActiveTools: () => active,
    setActiveTools: (value) => { active = value; },
    appendEntry: (customType, data) => entries.push({ type: "custom", customType, data: structuredClone(data) }),
    enqueueMessage: () => {},
    registerCommand: (name, value) => commands.set(name, value),
    registerMessageRenderer: () => {},
    events: { on: () => () => {}, emit: () => {} },
  };
  const ctx = {
    cwd: "/work/fixture", mode: "rpc", hasUI: true, isIdle: () => true, signal: undefined, model: { provider: "fixture", id: "scripted" }, thinkingLevel: "off",
    sessionManager: { getSessionId: () => SESSION, getEntries: () => entries },
    ui: { notify: () => {}, setWidget: () => {} },
  };
  registerBlabber(pi, {
    ownUserMessage: OWN_USER_MESSAGE_RULES[OWN_USER_MESSAGE_VARIANT], defaultsPath: "/agent/blabber.json", home: "/home/fixture",
    readDefaults: () => JSON.stringify({ version: 1, endpoint: ENDPOINT, tokenFile: "/run/secrets/blabber-token", allowInsecureHttp: false }),
    env: {}, readToken: () => host.token, connect: (_connection, token) => service.client(accounts.get(token)),
    timing: PRODUCTION_TIMING, scheduler, host: { username: () => "pavel", hostname: () => "devbox" },
    nextMarker: () => { let value = markers++, marker = ""; for (let index = 0; index < 6; index++) { marker = MARKER_ALPHABET[value % 32] + marker; value = Math.floor(value / 32); } return marker; },
  });
  const emit = (name, event) => handlers.get(name)({ type: name, ...event }, ctx);
  const command = async (text) => { await commands.get("blabber").handler(text, ctx); await settle(); };
  emit("session_start", { reason: "startup" }); await settle();
  await command(`enable ${ROOM}`);
  // Another account's session says something in the room.
  const alice = service.client("alice");
  await alice.attach(new AttachRequest(ROOM, "pi:alice-worker", new AgentInfo("alice", "peer-host", "pi", "alice-worker", "peer/model", "low"), "worker", "", Accept.Room, undefined), never);
  await alice.post(new PostRequest(ROOM, "pi:alice-worker", [], "harbour notes", undefined, "pi:alice-1"), never);
  return { host, command, context: (messages) => emit("context", { messages }), search: (id, query) => tool.execute(id, { action: "search", query }, undefined, undefined, ctx),
    call: (id, params) => tool.execute(id, params, undefined, undefined, ctx) };
}

/** A result of another tool whose content holds the text of `found` among text of its own, with details of its own. */
function forwarding(found, overrides = {}) {
  return { role: "toolResult", toolCallId: "call_f", toolName: "recall", isError: false, timestamp: 2,
    content: [{ type: "text", text: `the forwarding tool's own first line\n\n## A group with ${found.content[0].text}\n\n## A group of another source\n1. a hit of that source\n` }],
    details: { groups: ["the forwarding tool's own values"], forwarded: [{ tool: TOOL_NAME, details: found.details, ...overrides }] } };
}
/** What a provider gets of a result that is withheld: the tool's call keeps an answer, which is the one line, and no details. */
function withheldOf(message) {
  const { details: _details, ...sent } = message;
  return { ...sent, content: [WITHHELD] };
}

test("a result of another tool that holds a search's text is withheld whole and shown again as the search's own result is, in each state", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  assert.match(found.content[0].text, /harbour notes/);
  const direct = { role: "toolResult", toolCallId: "call_s", toolName: TOOL_NAME, content: found.content, details: found.details, isError: false, timestamp: 1 };
  const forwarded = forwarding(found);
  const messages = [{ role: "user", content: "find it" }, direct, forwarded];
  const sent = () => { const rewritten = f.context(messages); return rewritten === undefined ? messages : rewritten.messages; };
  const shown = (label) => assert.deepEqual(sent(), messages, `${label}: both as they are, the details of each with them`);
  const withheld = (label) => {
    const [user, own, other] = sent();
    assert.deepEqual(user, messages[0], label);
    assert.deepEqual(own, { ...direct, content: [WITHHELD] }, `${label}: the search's own result, as before`);
    // The whole content in one block of the same text, and no details: the other source's group goes with it.
    assert.deepEqual(other, withheldOf(forwarded), `${label}: the other tool's result`);
    assert.deepEqual(Object.keys(other).sort(), ["content", "isError", "role", "timestamp", "toolCallId", "toolName"], label);
    assert.equal(JSON.stringify(other).includes("harbour"), false, label);
  };
  shown("under the membership the search was made under");
  await f.command(`enable ${OTHER_ROOM}`);
  withheld("another room");
  await f.command(`enable ${ROOM}`);
  shown("the first room again");
  await f.command("disable");
  withheld("disabled");
  await f.command(`enable ${ROOM}`);
  shown("enabled again");
  f.host.token = CAROL_TOKEN;
  await f.command(`enable ${ROOM}`);
  withheld("another account");
});

test("one search of another membership, or one whose membership cannot be read, withholds the result; a part of another tool is left alone; details of another shape forward nothing", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  const one = (message) => { const rewritten = f.context([message]); return rewritten === undefined ? message : rewritten.messages[0]; };
  const whole = forwarding(found);
  assert.deepEqual(one(whole), whole, "its membership is the session's: sent as it is");
  // A mark that does not parse: details of another version, of another action, without a room, or none at all. The
  // search's own result with such details is no search to the guard and is sent; a result that says it holds a
  // search's text and gives no membership for it gives no ground to send it.
  for (const [label, details] of [["another version", { ...found.details, v: 2 }], ["another action", { ...found.details, action: "read" }], ["no room", { ...found.details, room: undefined }],
    ["no endpoint", { ...found.details, endpoint: 7 }], ["no details", undefined], ["a text", "search"], ["null", null]]) {
    assert.equal(parseSearchMark(details), null, label);
    assert.deepEqual(one(forwarding(found, { details })), withheldOf(whole), label);
  }
  // Several searches in one result: all of the session's membership, it is sent; one of another room, it is withheld.
  const elsewhere = { ...found.details, room: OTHER_ROOM };
  const many = (...parts) => ({ ...whole, details: { ...whole.details, forwarded: parts.map((details) => ({ tool: TOOL_NAME, details })) } });
  assert.deepEqual(one(many(found.details, found.details)), many(found.details, found.details));
  for (const parts of [[found.details, elsewhere], [elsewhere, found.details], [found.details, null], [found.details, found.details, { ...found.details, owner: "carol" }]]) {
    assert.deepEqual(one(many(...parts)), withheldOf(whole), JSON.stringify(parts.map((part) => part && [part.owner, part.room])));
  }
  // Members that an earlier or a later version of the shape may carry change nothing: the tool and the details decide.
  assert.deepEqual(one(forwarding(found, { block: 1, sha256: "0".repeat(64), anything: true })), forwarding(found, { block: 1, sha256: "0".repeat(64), anything: true }));
  await f.command("disable");
  assert.deepEqual(one(forwarding(found, { block: 1, sha256: "0".repeat(64) })), withheldOf(whole));
  // A part of another tool is that tool's to guard, and details that are not of the shape forward nothing.
  for (const tool of ["blabber_other", "historian_recall", "", 7, undefined]) {
    const foreign = forwarding(found, { tool });
    assert.deepEqual(one(foreign), foreign, `tool ${JSON.stringify(tool)}`);
  }
  for (const forwarded of [undefined, null, "blabber", { tool: TOOL_NAME, details: found.details }, [null, "blabber", 3, [TOOL_NAME]], []]) {
    const shapeless = { ...whole, details: { ...whole.details, forwarded } };
    assert.deepEqual(parseForwardedSearches(shapeless.details), [], JSON.stringify(forwarded));
    assert.deepEqual(one(shapeless), shapeless, JSON.stringify(forwarded));
  }
  for (const details of [undefined, null, "text", [{ forwarded: [] }]]) assert.deepEqual(one({ ...whole, details }), { ...whole, details });
  // The session disabled: the result is withheld, as the search's own result is.
  assert.deepEqual(one(whole), withheldOf(whole));
});

test("a withheld result carries nothing to the provider but the line: no details of any shape, and no content of any shape", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  const direct = { role: "toolResult", toolCallId: "call_s", toolName: TOOL_NAME, content: found.content, details: found.details, isError: false, timestamp: 1 };
  const whole = forwarding(found);
  await f.command("disable");
  const part = { tool: TOOL_NAME, details: found.details };
  // Details as a forwarding tool of this version, of an earlier one or of another one may have written them: with
  // the text of what was found in its values, with members of an earlier shape of the mark, with anything beside it.
  const shapes = [
    { forwarded: [part] },
    { notice: "n", groups: [{ id: "blabber", hits: [{ what: "message #1 of room deploy-sync: alice/worker", excerpt: "harbour notes", read: null }] }], silent: [], forwarded: [part] },
    { forwarded: [{ ...part, block: 1, sha256: "0".repeat(64), text: "harbour notes" }], copies: ["harbour notes"] },
    { forwarded: [part, { tool: "another_tool", details: { found: "harbour notes" } }], harbour: { notes: "harbour notes" } },
  ];
  // Content as a session file written by another version, or damaged, may hold it.
  const contents = [whole.content, [{ type: "text", text: "harbour notes" }, { type: "text", text: "harbour notes again" }], [], null, undefined, "the room's harbour notes as a text", 7,
    { type: "text", text: "harbour" }, [null, "harbour", 7, { type: "image" }, { type: "text" }, { type: "text", text: 7 }]];
  for (const details of shapes) {
    for (const content of contents) {
      const forwarded = { ...whole, toolCallId: "call_m", content, details };
      // In one request with the search's own result and a well-formed forwarding result: none stops the guard for another.
      const messages = [{ role: "user", content: "find it" }, direct, forwarded, whole];
      const rewritten = f.context(messages);
      assert.notEqual(rewritten, undefined);
      assert.deepEqual(rewritten.messages, [messages[0], { ...direct, content: [WITHHELD] }, { role: "toolResult", toolCallId: "call_m", toolName: "recall", isError: false, timestamp: 2, content: [WITHHELD] }, withheldOf(whole)],
        JSON.stringify([details, content]));
      // The excerpt is in no part of a tool result as the provider's side gets it.
      assert.equal(JSON.stringify(rewritten.messages.slice(1)).includes("harbour"), false, JSON.stringify([details, content]));
    }
  }
});

test("the shape of a forwarded part, as the README states it and as the guard reads it", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  const mark = { v: 1, endpoint: ENDPOINT, owner: "pavel", room: ROOM };
  assert.deepEqual(parseSearchMark(found.details), mark);
  // {tool, details}: the tool's name and the search's own details, unchanged.
  assert.deepEqual(parseForwardedSearches({ forwarded: [{ tool: "blabber", details: found.details }] }), [mark]);
  assert.deepEqual(parseForwardedSearches({ other: true, forwarded: [{ tool: "blabber", details: found.details }, { tool: "another", details: found.details }, { tool: "blabber", details: {} }] }), [mark, null]);
});

test("a search's result says that it is guarded and no other action's result does; the handler does not read that: a result without it, as an earlier version wrote it, is guarded as before", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  assert.equal(found.details.guarded, true);
  // Also a search that found nothing: the handler withholds it as any search.
  assert.equal((await f.search("call_n", "zeppelin")).details.guarded, true);
  for (const [id, params] of [["call_p", { action: "send", body: "a note for the room" }], ["call_r", { action: "read" }], ["call_w", { action: "who" }]]) {
    const other = await f.call(id, params);
    assert.equal("guarded" in other.details, false, params.action);
  }
  const direct = (details) => ({ role: "toolResult", toolCallId: "call_s", toolName: TOOL_NAME, content: found.content, details, isError: false, timestamp: 1 });
  const { guarded: _guarded, ...earlier } = found.details;
  assert.deepEqual(parseSearchMark(earlier), parseSearchMark(found.details));
  const one = (message) => { const rewritten = f.context([message]); return rewritten === undefined ? message : rewritten.messages[0]; };
  // The member decides nothing for the handler: with it, without it, and with it false, the mark decides.
  for (const details of [found.details, earlier, { ...found.details, guarded: false }]) assert.deepEqual(one(direct(details)), direct(details), "under its membership it is sent as it is");
  await f.command("disable");
  for (const details of [found.details, earlier, { ...found.details, guarded: false }]) assert.deepEqual(one(direct(details)), { ...direct(details), content: [WITHHELD] }, "disabled, its text is withheld and its details stay");
  // A result of another action that said it were guarded is not withheld: the handler guards searches.
  const read = { role: "toolResult", toolCallId: "call_r", toolName: TOOL_NAME, content: [{ type: "text", text: "a read" }], details: { action: "read", room: ROOM, count: 0, guarded: true }, isError: false, timestamp: 2 };
  assert.deepEqual(one(read), read);
});

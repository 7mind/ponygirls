// The guard over a search's text that another tool's result forwards. The other tool is known by data only: the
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
  return { host, command, context: (messages) => emit("context", { messages }), search: (id, query) => tool.execute(id, { action: "search", query }, undefined, undefined, ctx) };
}

/** A result of another tool that forwards the text of `found` in the block `block` of its content, among blocks of its own. */
function forwarding(found, block, overrides = {}) {
  const content = [{ type: "text", text: "the forwarding tool's own first line\n" }, { type: "text", text: "the forwarding tool's own last lines\n" }];
  content.splice(block, 0, { type: "text", text: `\n## A group with ${found.content[0].text}` });
  return { role: "toolResult", toolCallId: "call_f", toolName: "recall", content, isError: false, timestamp: 2,
    details: { groups: ["the forwarding tool's own values"], forwarded: [{ tool: TOOL_NAME, details: found.details, block, ...overrides }] } };
}

test("a search's text that another tool's result forwards is withheld and shown as the search's own result is, in each state, and the rest of that result stays", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  assert.match(found.content[0].text, /harbour notes/);
  const direct = { role: "toolResult", toolCallId: "call_s", toolName: TOOL_NAME, content: found.content, details: found.details, isError: false, timestamp: 1 };
  const forwarded = forwarding(found, 1);
  const messages = [{ role: "user", content: "find it" }, direct, forwarded];
  const sent = () => { const rewritten = f.context(messages); return rewritten === undefined ? messages : rewritten.messages; };
  const shown = (label) => assert.deepEqual(sent(), messages, `${label}: both as they are`);
  const withheld = (label) => {
    const [user, own, other] = sent();
    assert.deepEqual(user, messages[0], label);
    assert.deepEqual(own, { ...direct, content: [WITHHELD] }, `${label}: the search's own result`);
    // The block that holds the search's text is replaced by the same text, and only that block.
    assert.deepEqual(other, { ...forwarded, content: [forwarded.content[0], WITHHELD, forwarded.content[2]] }, `${label}: the forwarded block, and no other`);
    assert.equal(JSON.stringify(other.content).includes("harbour"), false, label);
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

test("a forwarded part whose membership cannot be read is withheld; one that names no block of the content takes the whole content; one of another tool is left alone", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  const one = (message) => { const rewritten = f.context([message]); return rewritten === undefined ? message : rewritten.messages[0]; };
  const whole = forwarding(found, 1);
  assert.deepEqual(one(whole), whole, "its membership is the session's: sent as it is");
  // A mark that does not parse: details of another version, of another action, without a room, or none at all. The
  // search's own result with such details is no search to the guard and is sent; a part that another tool says is a
  // search's is withheld, since nothing shows that it may be sent.
  for (const [label, details] of [["another version", { ...found.details, v: 2 }], ["another action", { ...found.details, action: "read" }], ["no room", { ...found.details, room: undefined }],
    ["no endpoint", { ...found.details, endpoint: 7 }], ["no details", undefined], ["a text", "search"], ["null", null]]) {
    assert.equal(parseSearchMark(details), null, label);
    const unmarked = forwarding(found, 1, { details });
    assert.deepEqual(one(unmarked), { ...unmarked, content: [unmarked.content[0], WITHHELD, unmarked.content[2]] }, label);
  }
  // A block that the content does not have: the text may be anywhere in the content, so all of it is withheld. Under
  // the search's own membership nothing is withheld, whatever the block says.
  await f.command(`enable ${OTHER_ROOM}`);
  for (const block of [3, 17, -1, 1.5, "1", null, undefined]) {
    const astray = forwarding(found, 1, { block });
    assert.deepEqual(one(astray), { ...astray, content: [WITHHELD] }, `block ${JSON.stringify(block)}`);
  }
  // Two parts, one of them astray: the whole content.
  const two = forwarding(found, 1);
  two.details.forwarded.push({ tool: TOOL_NAME, details: found.details, block: 9 });
  assert.deepEqual(one(two), { ...two, content: [WITHHELD] });
  // Two parts in two blocks: each is replaced, and the block between them stays.
  const both = forwarding(found, 0);
  both.details.forwarded.push({ tool: TOOL_NAME, details: found.details, block: 2 });
  assert.deepEqual(one(both), { ...both, content: [WITHHELD, both.content[1], WITHHELD] });
  await f.command(`enable ${ROOM}`);
  for (const block of [3, -1, null]) { const astray = forwarding(found, 1, { block }); assert.deepEqual(one(astray), astray, "its own membership"); }
  await f.command("disable");
  // A part of another tool is that tool's to guard, and details that are not of the shape forward nothing.
  for (const tool of ["blabber_other", "historian_recall", "", 7, undefined]) {
    const foreign = forwarding(found, 1, { tool });
    assert.deepEqual(one(foreign), foreign, `tool ${JSON.stringify(tool)}`);
  }
  for (const forwarded of [undefined, null, "blabber", { tool: TOOL_NAME, details: found.details, block: 1 }, [null, "blabber", 3, [TOOL_NAME]]]) {
    const shapeless = { ...whole, details: { ...whole.details, forwarded } };
    assert.deepEqual(parseForwardedSearches(shapeless.details), [], JSON.stringify(forwarded));
    assert.deepEqual(one(shapeless), shapeless, JSON.stringify(forwarded));
  }
  for (const details of [undefined, null, "text", [{ forwarded: [] }]]) assert.deepEqual(one({ ...whole, details }), { ...whole, details });
  // The session disabled: the part of this tool is withheld, as the search's own result is.
  assert.deepEqual(one(whole), { ...whole, content: [whole.content[0], WITHHELD, whole.content[2]] });
});

test("the shape of a forwarded part, as the README states it and as the guard reads it", async () => {
  const f = await enabledSession();
  const found = await f.search("call_s", "harbour");
  const mark = { v: 1, endpoint: ENDPOINT, owner: "pavel", room: ROOM };
  assert.deepEqual(parseSearchMark(found.details), mark);
  // {tool, details, block}: the tool's name, the search's own details unchanged, the index of the content block.
  assert.deepEqual(parseForwardedSearches({ forwarded: [{ tool: "blabber", details: found.details, block: 1 }] }), [{ mark, block: 1 }]);
  assert.deepEqual(parseForwardedSearches({ other: true, forwarded: [{ tool: "blabber", details: found.details, block: 0 }, { tool: "another", details: {}, block: 1 }, { tool: "blabber", details: {}, block: 2.5 }] }),
    [{ mark, block: 0 }, { mark: null, block: null }]);
});

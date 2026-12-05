import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { registerContextArchiveWith } from "../index.ts";
import { RECALL_TOOL } from "../src/archive.ts";
import { SYSTEM_SEARCH_PORTS } from "../src/search.ts";
import { apply, assistant, eventBus, frozen, LARGE_PAYLOAD_CHARS, manifests, MemoryPreferences, recentTurns, toolGroup } from "./fixtures.mjs";
import { hashesDuring, hashesIn, workIn } from "./work-count.mjs";

/** One extension instance on a session manager, as pi binds it; context usage is far above the high watermark. */
function instance(manager) {
  const handlers = new Map(); const commands = new Map(); const tools = new Map();
  let active = ["bash"];
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    appendEntry: (type, data) => manager.appendCustomEntry(type, data),
    registerTool: (tool) => tools.set(tool.name, tool), getActiveTools: () => active, setActiveTools: (names) => { active = names; }, events: eventBus(),
  };
  const ctx = { cwd: "/fixture", isProjectTrusted: () => false, hasUI: false, sessionManager: manager, mode: "rpc", model: { contextWindow: 80000 }, signal: undefined,
    getContextUsage: () => ({ tokens: 79000, contextWindow: 80000 }), abort() {}, ui: { notify() {}, setWidget() {} } };
  // The clock stands still: the slice in which a boundary indexes archives ends with the branch, never with the
  // time, so what a boundary hashes can be counted.
  registerContextArchiveWith(pi, new MemoryPreferences(), { ...SYSTEM_SEARCH_PORTS, now: () => 0 });
  handlers.get("session_start")({}, ctx);
  // Pi walks from the leaf to the root for every branch it is asked for.
  let branchReads = 0;
  const getBranch = manager.getBranch.bind(manager);
  ctx.sessionManager = Object.create(manager, { getBranch: { value: (...args) => { branchReads++; return getBranch(...args); } } });
  const boundary = (name) => handlers.get(name)({ entries: [], outcome: "completed", context: { contextEntries: manager.buildSessionProjection().entries } }, ctx);
  return {
    context: () => handlers.get("context")({ messages: structuredClone(manager.buildSessionProjection().messages) }, ctx),
    /** The two events of a request, on messages frozen with all they hold, and the messages the second event leaves of them. */
    request: () => {
      const messages = frozen(structuredClone(manager.buildSessionProjection().messages));
      handlers.get("context")({ messages }, ctx);
      const returned = handlers.get("context_with_system")({ messages }, ctx);
      return returned === undefined ? messages : returned.messages;
    },
    turnEnd: () => boundary("turn_end"), beforeSettle: () => boundary("agent_before_settle"),
    command: (args) => commands.get("context-archive").handler(args, ctx),
    recall: async (params) => (await tools.get(RECALL_TOOL).execute("call", params, undefined, undefined, ctx)).details,
    shutdown: () => handlers.get("session_shutdown")({}, ctx),
    branchReadsIn: (event) => { const before = branchReads; event(); return branchReads - before; },
  };
}
/** A session whose old results and large commands were archived at boundaries by an earlier extension instance. */
function archivedSession() {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let i = 0; i < 24; i++) toolGroup(manager, `call-${i}`, i % 4 === 0 ? LARGE_PAYLOAD_CHARS : 0);
  recentTurns(manager);
  const earlier = instance(manager);
  for (let drafts = earlier.turnEnd(); drafts !== undefined; drafts = earlier.turnEnd()) apply(manager, drafts.entries);
  const archived = manifests(manager.getBranch());
  assert.ok(archived.length >= 24 && archived.some((manifest) => manifest.data.selection.kind === "inputs"), "results and commands");
  return { manager, archived: archived.length };
}

test("events hash each archived original once per extension instance to verify it and once to index it, and one more per new archive", async () => {
  const { manager, archived } = archivedSession();
  const extension = instance(manager);
  assert.equal(hashesIn(extension.context).hashes, archived, "the first event verifies every original");
  assert.deepEqual([extension.context, extension.turnEnd, extension.beforeSettle, extension.context].map((event) => hashesIn(event).hashes), [0, archived, 0, 0],
    "the first boundary puts every original into the search index and hashes what it puts; a request's events hash nothing");

  manager.appendMessage({ role: "user", content: "more", timestamp: 3 });
  toolGroup(manager, "late-call", 0);
  recentTurns(manager);
  assert.equal(hashesIn(extension.context).hashes, 0, "new entries, none of them an archive");
  const planned = hashesIn(extension.turnEnd);
  assert.equal(manifests(planned.value.entries).length, 1);
  apply(manager, planned.value.entries);
  const later = [extension.context, extension.turnEnd, extension.context].map((event) => hashesIn(event).hashes);
  assert.deepEqual([planned.hashes, ...later], [1, 0, 0, 0], "the new original is hashed when its manifest is made, and not again");

  // The status text and the catalog read no payload.
  assert.equal((await hashesDuring(() => extension.command("status"))).hashes, 0);
  const catalog = await hashesDuring(() => extension.recall({ action: "list" }));
  assert.deepEqual([catalog.hashes, catalog.value.total], [0, archived + 1]);
});

test("whatever hands an original out hashes it at that moment, every time", async () => {
  const { manager, archived } = archivedSession();
  const extension = instance(manager);
  extension.context();
  const { items } = await extension.recall({ action: "list" });
  const read = () => extension.recall({ action: "read", entryId: items[0].entryId, sha256: items[0].sha256 });
  assert.deepEqual([(await hashesDuring(read)).hashes, (await hashesDuring(read)).hashes], [1, 1]);
  assert.equal((await hashesDuring(() => extension.recall({ action: "find", query: "no such text" }))).hashes, archived, "a find reads every archive");

  // Switched off, the stubs of a request give way to their originals; the next boundary restores them natively.
  await extension.command("off");
  assert.equal(hashesIn(extension.context).hashes, archived, "a request with every original put back");
  const restoration = hashesIn(extension.turnEnd);
  assert.deepEqual([restoration.hashes, restoration.value.entries.length], [2 * archived, archived], "a native restoration of each, and at this instance's first boundary each put into the search index");
  apply(manager, restoration.value.entries);
  assert.deepEqual([extension.context, extension.turnEnd, extension.context].map((event) => hashesIn(event).hashes), [0, 0, 0], "nothing left to restore");
});

test("an event asks pi for the branch once", () => {
  const { manager } = archivedSession();
  const extension = instance(manager);
  assert.deepEqual([extension.context, extension.turnEnd, extension.beforeSettle].map(extension.branchReadsIn), [1, 1, 1]);
});

test("what an extension instance verified is released when its session shuts down", () => {
  const { manager, archived } = archivedSession();
  const extension = instance(manager);
  assert.deepEqual([hashesIn(extension.context).hashes, hashesIn(extension.context).hashes], [archived, 0]);
  extension.shutdown();
  assert.equal(hashesIn(extension.context).hashes, archived, "nothing is held any more, so everything would be verified again");
});

test("leaving stale thinking blocks out of a request adds no hash, serialisation or copy, and no second reading of the branch", async () => {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let i = 0; i < 4; i++) toolGroup(manager, `call-${i}`, 0);
  const extension = instance(manager);
  /** The counted work of a request's two events, and the thinking blocks the request still holds. */
  const work = () => {
    const { value, ...counted } = workIn(extension.request);
    return { ...counted, thoughts: value.reduce((n, message) => message.role === "assistant" ? n + message.content.filter((part) => part.type === "thinking").length : n, 0) };
  };
  const idle = work();
  assert.deepEqual([idle.hashes, idle.serialisations, idle.thoughts], [0, 0, 0], "no answer has a thinking block: the branch is not walked");
  // Recent turns of the size `recentTurns` gives them, as answers of the Anthropic API with a thinking block each.
  const thoughts = 7;
  for (let i = 0; i < thoughts; i++) manager.appendMessage(assistant([{ type: "thinking", thinking: `thought ${i}`, thinkingSignature: "signature" }, { type: "text", text: "t".repeat(12000) }], { api: "anthropic-messages", timestamp: 10 + i }));
  manager.appendMessage({ role: "user", content: "more", timestamp: 100 });
  manager.appendMessage(assistant([{ type: "text", text: "last" }], { timestamp: 101 }));
  assert.deepEqual(work(), { ...idle, thoughts }, "a walk of the branch that finds nothing stale");
  apply(manager, extension.turnEnd().entries);
  work(); // The new archives are verified here.
  assert.deepEqual(work(), { ...idle, thoughts: 0 }, "the pass made the blocks stale: they are gone, for the same counted work");
  assert.equal(extension.branchReadsIn(extension.request), 1, "ON: the second handler is handed the branch the first one read");
  await extension.command("off");
  assert.equal(extension.branchReadsIn(extension.request), 1, "OFF");
});

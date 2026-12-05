/** Behavioral-Active × Blackbox × Atomic; the contract between the /pony overview and the extensions it lists. */
import assert from "node:assert/strict";
import test from "node:test";
import {
  PONY_CHANNEL, PONY_ENTER, PONY_GROUP_SPAN, PONY_ORDER, checkPonyEntry, checkPonySummary, collectPonyEntries, providePonyEntry,
  type PonyEmittingBus, type PonyEntry, type PonyListeningBus, type PonySummary,
} from "../src/index.ts";

/** A bus that isolates its listeners as pi's does: a listener that throws is recorded and the others still run. */
class TestBus implements PonyListeningBus, PonyEmittingBus {
  readonly errors: string[] = [];
  private readonly listeners = new Map<string, Set<(data: unknown) => void>>();

  on(channel: string, handler: (data: unknown) => void): () => void {
    const handlers = this.listeners.get(channel) ?? new Set();
    this.listeners.set(channel, handlers);
    handlers.add(handler);
    return () => { handlers.delete(handler); };
  }

  emit(channel: string, data: unknown): void {
    for (const handler of [...(this.listeners.get(channel) ?? [])]) {
      try { handler(data); } catch (error) { this.errors.push(error instanceof Error ? error.message : String(error)); }
    }
  }
}

interface Context { readonly tokens: number }

const QUIET: PonySummary = { state: { text: "off", state: "settled" }, facts: [] };

function entry(id: string, order: number, summary: (context: Context) => PonySummary = () => QUIET): PonyEntry<Context> {
  return { id, title: id.toUpperCase(), glyph: "◆", order, actions: [{ key: PONY_ENTER, label: "status", command: id }], summary };
}

test("the overview collects the entries of the extensions that answer, in overview order", () => {
  const bus = new TestBus();
  providePonyEntry(bus, entry("tools", 340));
  providePonyEntry(bus, entry("goal", 110));
  providePonyEntry(bus, entry("cuckoo", 210));
  providePonyEntry(bus, entry("agents", 110));
  assert.deepEqual(collectPonyEntries<Context>(bus).map((item) => item.id), ["agents", "goal", "cuckoo", "tools"]);
  assert.deepEqual(bus.errors, []);
});

test("without any extension the overview collects nothing", () => {
  assert.deepEqual(collectPonyEntries<Context>(new TestBus()), []);
});

test("without the overview an entry is never read", () => {
  const bus = new TestBus();
  let read = 0;
  providePonyEntry(bus, entry("goal", 110, () => { read += 1; return QUIET; }));
  bus.emit("another:channel", { register: () => { throw new Error("not for this channel"); } });
  assert.equal(read, 0);
  assert.deepEqual(bus.errors, []);
});

test("collecting reads no summary; the collected entry reads it with the overview's context", () => {
  const bus = new TestBus();
  const seen: Context[] = [];
  providePonyEntry(bus, entry("compaction", 230, (context) => { seen.push(context); return { state: { text: `${context.tokens} tokens`, state: "ok" }, facts: [] }; }));
  const [collected] = collectPonyEntries<Context>(bus);
  assert.deepEqual(seen, []);
  assert.deepEqual(collected!.summary({ tokens: 310 }).state, { text: "310 tokens", state: "ok" });
  assert.deepEqual(seen, [{ tokens: 310 }]);
});

test("an extension that stopped answering is no longer listed", () => {
  const bus = new TestBus();
  providePonyEntry(bus, entry("goal", 110));
  const stop = providePonyEntry(bus, entry("tasks", 130));
  stop();
  assert.deepEqual(collectPonyEntries<Context>(bus).map((item) => item.id), ["goal"]);
});

test("an entry the overview cannot use fails in the extension that offered it; the others are listed", () => {
  const bus = new TestBus();
  providePonyEntry(bus, entry("goal", 110));
  providePonyEntry(bus, { ...entry("tasks", 130), actions: [{ key: "q", label: "queue", command: "bg" }] });
  providePonyEntry(bus, entry("tools", 340));
  assert.deepEqual(collectPonyEntries<Context>(bus).map((item) => item.id), ["goal", "tools"]);
  assert.equal(bus.errors.length, 1);
  assert.match(bus.errors[0]!, /Pony entry "tasks": actions\[0\]\.key/);
});

test("a second entry under the same id fails in the extension that offered it; the first stays", () => {
  const bus = new TestBus();
  providePonyEntry(bus, { ...entry("goal", 110), title: "First" });
  providePonyEntry(bus, { ...entry("goal", 110), title: "Second" });
  assert.deepEqual(collectPonyEntries<Context>(bus).map((item) => item.title), ["First"]);
  assert.deepEqual(bus.errors, ['Pony entry "goal" is registered twice']);
});

test("an entry offered after the request returned is refused", () => {
  const bus = new TestBus();
  let late: ((offered: unknown) => void) | null = null;
  bus.on(PONY_CHANNEL, (data) => { late = (data as { register(offered: unknown): void }).register; });
  assert.deepEqual(collectPonyEntries<Context>(bus), []);
  assert.throws(() => late!(entry("goal", 110)), /registered synchronously/);
});

test("a request that cannot register fails in the extension that hears it", () => {
  const bus = new TestBus();
  providePonyEntry(bus, entry("goal", 110));
  bus.emit(PONY_CHANNEL, { register: "not a function" });
  bus.emit(PONY_CHANNEL, null);
  assert.deepEqual(bus.errors, [`Malformed request on ${PONY_CHANNEL}`, `Malformed request on ${PONY_CHANNEL}`]);
});

test("checkPonyEntry names what is wrong with an entry", () => {
  const valid = entry("historian", 220);
  const cases: readonly [string, unknown, RegExp][] = [
    ["not an object", "historian", /Pony entry is not an object/],
    ["upper-case id", { ...valid, id: "Historian" }, /id is not lower-case letters, digits and dashes/],
    ["empty title", { ...valid, title: " \n " }, /Pony entry "historian": title is empty/],
    ["missing glyph", { ...valid, glyph: undefined }, /glyph is not a string/],
    ["order", { ...valid, order: Number.NaN }, /order is not a number/],
    ["summary", { ...valid, summary: "off" }, /summary is not a function/],
    ["actions", { ...valid, actions: null }, /actions is not a list/],
    ["upper-case key", { ...valid, actions: [{ key: "S", label: "settings", command: "historian settings" }] }, /actions\[0\]\.key/],
    ["two-character key", { ...valid, actions: [{ key: "st", label: "settings", command: "historian settings" }] }, /actions\[0\]\.key/],
    ["the overview's own key", { ...valid, actions: [{ key: "q", label: "questions", command: "historian" }] }, /actions\[0\]\.key/],
    ["shared key", { ...valid, actions: [{ key: "s", label: "settings", command: "historian settings" }, { key: "s", label: "status", command: "historian" }] }, /two actions share a key/],
    ["slash", { ...valid, actions: [{ key: PONY_ENTER, label: "status", command: "/historian" }] }, /command names the command without its slash/],
    ["empty label", { ...valid, actions: [{ key: PONY_ENTER, label: "", command: "historian" }] }, /actions\[0\]\.label is empty/],
  ];
  for (const [name, offered, expected] of cases) assert.throws(() => checkPonyEntry<Context>(offered), expected, name);
});

test("checkPonyEntry accepts every kind of key and keeps the entry's own state reachable from summary", () => {
  const offered = {
    ...entry("cuckoo", 210),
    objectives: 3,
    actions: [
      { key: PONY_ENTER, label: "reports", command: "cuckoo" },
      { key: "s", label: "settings", command: "cuckoo settings" },
      { key: "2", label: "history", command: "cuckoo history" },
      { key: "?", label: "questions", command: "cuckoo questions" },
    ],
    summary(this: { objectives: number }): PonySummary { return { state: { text: `${this.objectives} objectives`, state: "ok" }, facts: [] }; },
  };
  const checked = checkPonyEntry<Context>(offered);
  assert.deepEqual(checked.actions.map((item) => item.key), [PONY_ENTER, "s", "2", "?"]);
  offered.objectives = 4;
  assert.equal(checked.summary({ tokens: 0 }).state.text, "4 objectives");
});

test("checkPonySummary returns the summary with control characters turned into blanks", () => {
  const summary = checkPonySummary({
    state: { text: "1 running\x1b[2J", state: "running" },
    facts: [[
      { label: "Running\n", value: [{ text: "nix build\r\n.#verify\x07", state: "running" }, { text: "4m12s" }] },
    ], []],
  });
  assert.deepEqual(summary, {
    state: { text: "1 running [2J", state: "running" },
    facts: [[{ label: "Running", value: [{ text: "nix build .#verify", state: "running" }, { text: "4m12s" }] }], []],
  });
});

test("a segment that is blank once cleaned is left out, and a fact left without segments: text from elsewhere may be empty", () => {
  const summary = checkPonySummary({
    state: { text: "1 asks you", state: "attention" },
    facts: [[
      { label: "Asks you", value: [{ text: "scout" }, { text: "\n", state: "attention" }] },
      { label: "Objective", value: [{ text: " \x1b " }] },
      { label: "Settled", value: [] },
    ]],
  });
  assert.deepEqual(summary, { state: { text: "1 asks you", state: "attention" }, facts: [[{ label: "Asks you", value: [{ text: "scout" }] }]] });
  assert.throws(() => checkPonySummary({ state: { text: "on", state: "ok" }, facts: [[{ label: "Objective", value: [{ text: "", state: "green" }] }]] }),
    /summary\.facts\[0\]\[0\]\.value\[0\]\.state is not a state/, "a blank segment is still checked");
});

test("checkPonySummary names what is wrong with a summary", () => {
  const cases: readonly [string, unknown, RegExp][] = [
    ["nothing", undefined, /summary is not an object/],
    ["state", { state: "ok", facts: [] }, /summary\.state is not an object/],
    ["unknown state", { state: { text: "on", state: "fine" }, facts: [] }, /summary\.state\.state is not a state/],
    ["empty state text", { state: { text: "", state: "ok" }, facts: [] }, /summary\.state\.text is empty/],
    ["facts", { state: { text: "on", state: "ok" }, facts: {} }, /summary\.facts is not a list/],
    ["group", { state: { text: "on", state: "ok" }, facts: [{ label: "State", value: [] }] }, /summary\.facts\[0\] is not a list/],
    ["label", { state: { text: "on", state: "ok" }, facts: [[{ label: 3, value: [] }]] }, /summary\.facts\[0\]\[0\]\.label is not a string/],
    ["segment state", { state: { text: "on", state: "ok" }, facts: [[{ label: "State", value: [{ text: "on", state: "green" }] }]] }, /summary\.facts\[0\]\[0\]\.value\[0\]\.state is not a state/],
  ];
  for (const [name, offered, expected] of cases) assert.throws(() => checkPonySummary(offered), expected, name);
});

test("a summary may carry the actions that apply now; one without them has no such field", () => {
  const state = { text: "paused", state: "settled" };
  const summary = checkPonySummary({ state, facts: [], actions: [
    { key: PONY_ENTER, label: "status\n", command: "chronicle" },
    { key: "p", label: "resume uploads", command: "chronicle resume", note: "not part of an action" },
  ] });
  assert.deepEqual(summary, { state, facts: [], actions: [
    { key: PONY_ENTER, label: "status", command: "chronicle" }, { key: "p", label: "resume uploads", command: "chronicle resume" },
  ] });
  assert.deepEqual(checkPonySummary({ state, facts: [], actions: [] }), { state, facts: [], actions: [] }, "no action applies now");
  assert.equal(Object.hasOwn(checkPonySummary({ state, facts: [] }), "actions"), false);
  assert.equal(Object.hasOwn(checkPonySummary({ state, facts: [], actions: undefined }), "actions"), false);
});

test("checkPonySummary names what is wrong with a summary's actions, by the rules of an entry's", () => {
  const summary = (actions: unknown): unknown => ({ state: { text: "on", state: "ok" }, facts: [], actions });
  const cases: readonly [string, unknown, RegExp][] = [
    ["not a list", { key: "p", label: "pause", command: "chronicle pause" }, /summary\.actions is not a list/],
    ["null", null, /summary\.actions is not a list/],
    ["not an object", ["chronicle pause"], /summary\.actions\[0\] is not an object/],
    ["upper-case key", [{ key: "P", label: "pause", command: "chronicle pause" }], /summary\.actions\[0\]\.key/],
    ["the overview's own key", [{ key: "q", label: "queue", command: "chronicle" }], /summary\.actions\[0\]\.key/],
    ["empty label", [{ key: PONY_ENTER, label: "status", command: "chronicle" }, { key: "p", label: " ", command: "chronicle pause" }], /summary\.actions\[1\]\.label is empty/],
    ["missing command", [{ key: "p", label: "pause" }], /summary\.actions\[0\]\.command is not a string/],
    ["slash", [{ key: "p", label: "pause", command: "/chronicle pause" }], /summary\.actions\[0\]\.command names the command without its slash/],
    ["shared key", [{ key: "p", label: "pause", command: "chronicle pause" }, { key: "p", label: "resume", command: "chronicle resume" }], /summary: two actions share a key/],
  ];
  for (const [name, offered, expected] of cases) assert.throws(() => checkPonySummary(summary(offered)), expected, name);
});

test("Chronicle has its place between Historian and Compaction, in their group", () => {
  assert.ok(PONY_ORDER.historian < PONY_ORDER.chronicle && PONY_ORDER.chronicle < PONY_ORDER.compaction);
  assert.equal(Math.floor(PONY_ORDER.chronicle / PONY_GROUP_SPAN), Math.floor(PONY_ORDER.historian / PONY_GROUP_SPAN));
});

// `map` and `flatMap` skip the empty slots of an array: unchecked, a hole would pass as a list of fewer items.
test("a list with a hole is malformed: an entry with such actions is refused, and so is a summary with such actions or facts", () => {
  const status = { key: PONY_ENTER, label: "status", command: "chronicle" };
  const pause = { key: "p", label: "pause uploads", command: "chronicle pause" };
  const holed = [status, , pause];
  const state = { text: "on", state: "ok" };
  assert.throws(() => checkPonyEntry<Context>({ ...entry("chronicle", 225), actions: Array(1) }), /Pony entry "chronicle": actions\[0\] is missing/);
  assert.throws(() => checkPonyEntry<Context>({ ...entry("chronicle", 225), actions: holed }), /Pony entry "chronicle": actions\[1\] is missing/);
  assert.throws(() => checkPonySummary({ state, facts: [], actions: Array(1) }), /summary\.actions\[0\] is missing/);
  assert.throws(() => checkPonySummary({ state, facts: [], actions: holed }), /summary\.actions\[1\] is missing/);
  assert.throws(() => checkPonySummary({ state, facts: Array(2) }), /summary\.facts\[0\] is missing/);
  assert.throws(() => checkPonySummary({ state, facts: [[{ label: "Queue", value: Array(1) }]] }), /summary\.facts\[0\]\[0\]\.value\[0\] is missing/);
  assert.deepEqual(checkPonySummary({ state, facts: [], actions: [status, pause] }).actions, [status, pause]);
});

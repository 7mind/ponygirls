/** Behavioral-Active × Blackbox × Atomic; what the overview reads from its entries and how one entry's failure stays its own. */
import assert from "node:assert/strict";
import test from "node:test";
import { EMPTY_TEXT, FAILED_STATE, overviewText, readRows, rowActions, stateCounts } from "../src/overview.ts";
import { ENTRIES, board, entry } from "./fixtures.ts";
import { PONY_ORDER } from "@ponygirls/pi-ui";

test("every entry is read with the overview's context, in the order given", () => {
  const rows = readRows(ENTRIES, board());
  assert.deepEqual(rows.map((row) => [row.entry.id, row.summary.state.text]), [
    ["agents", "2 running · 1 asks you"], ["inbox", "nothing pending"], ["cuckoo", "on · 3 objectives"],
    ["context-archive", "on · global default"], ["fast", "off · global"],
  ]);
});

test("a summary that throws is that entry's failed row with the reason; the others are read", () => {
  const state = board();
  state.summaries.inbox = new Error("Inbox unavailable: database is locked");
  const rows = readRows(ENTRIES, state);
  assert.deepEqual(rows[1]!.summary, { state: { text: FAILED_STATE, state: "error" },
    facts: [[{ label: "Error", value: [{ text: "Inbox unavailable: database is locked", state: "error" }] }]] });
  assert.deepEqual(rows.map((row) => row.summary.state.state), ["attention", "error", "ok", "ok", "settled"]);
  assert.equal(rows[1]!.entry.actions.length, 2, "the failed entry keeps its actions");
});

test("a row's actions are those its summary carries, and the entry's own when it carries none or failed", () => {
  const state = board();
  const now = [{ key: "p", label: "pause automation", command: "inbox pause" }];
  state.summaries.inbox = { state: { text: "automation on", state: "ok" }, facts: [], actions: now };
  state.summaries.cuckoo = new Error("record unreadable");
  state.summaries.fast = { state: { text: "off · global", state: "settled" }, facts: [], actions: [] };
  const [agents, inbox, cuckoo, , fast] = readRows(ENTRIES, state);
  assert.deepEqual(rowActions(agents!), ENTRIES[0]!.actions);
  assert.deepEqual(rowActions(inbox!), now);
  assert.deepEqual(rowActions(cuckoo!), ENTRIES[2]!.actions);
  assert.deepEqual(rowActions(fast!), [], "a summary may say that no action applies now");
});

test("a malformed summary and a throw without a displayable message are failed rows too", () => {
  const state = board();
  const odd = [
    entry("malformed", "Malformed", "◆", PONY_ORDER.tools, []),
    entry("silent", "Silent", "◆", PONY_ORDER.model, []),
    { ...entry("thrower", "Thrower", "◆", PONY_ORDER.fast, []), summary: () => { throw "\x1b\x07"; } },
  ];
  state.summaries.malformed = { state: { text: "on", state: "green" }, facts: [] } as never;
  state.summaries.silent = new Error("");
  const rows = readRows(odd, state);
  assert.deepEqual(rows.map((row) => row.summary.state), [
    { text: FAILED_STATE, state: "error" }, { text: FAILED_STATE, state: "error" }, { text: FAILED_STATE, state: "error" },
  ]);
  assert.deepEqual(rows.map((row) => row.summary.facts[0]![0]!.value[0]!.text), ["summary.state.state is not a state", "no message", "no message"]);
});

// A throw is foreign code's: it need not be an Error, and an Error need not have a message that is a text.
test("whatever a summary throws is that entry's failed row: the reading itself never throws", () => {
  const thrower = (id: string, thrown: () => unknown) => ({ ...entry(id, id, "◆", PONY_ORDER.tools, []), summary: (): never => { throw thrown(); } });
  const hostile = [
    thrower("bare", () => Object.create(null)),
    thrower("number", () => Object.assign(new Error("x"), { message: 42 })),
    thrower("getter", () => Object.defineProperty(new Error("x"), "message", { get() { throw new Error("no message for you"); } })),
    thrower("nothing", () => undefined),
    thrower("symbol", () => Symbol("a text form after all")),
  ];
  const rows = readRows([...hostile, ENTRIES[1]!], board());
  assert.deepEqual(rows.slice(0, 5).map((row) => row.summary.state), hostile.map(() => ({ text: FAILED_STATE, state: "error" })));
  assert.deepEqual(rows.slice(0, 5).map((row) => row.summary.facts), ["no message", "no message", "no message", "no message", "Symbol(a text form after all)"]
    .map((text) => [[{ label: "Error", value: [{ text, state: "error" }] }]]));
  assert.equal(rows[5]!.summary.state.text, "nothing pending", "the entry after them is read");
});

// The contract's summary is synchronous. One that returns a promise is malformed, and a rejection nobody
// handles ends the process: the overview takes it.
test("a summary that returns a promise is a failed row, and its rejection is nobody else's", async () => {
  const unhandled: unknown[] = [];
  const listen = (reason: unknown): void => { unhandled.push(reason); };
  process.on("unhandledRejection", listen);
  try {
    const eager = { ...entry("eager", "Eager", "◆", PONY_ORDER.tools, []), summary: (() => Promise.reject(new Error("rejected later"))) as never };
    const rows = readRows([eager, ENTRIES[1]!], board());
    assert.deepEqual(rows[0]!.summary, { state: { text: FAILED_STATE, state: "error" },
      facts: [[{ label: "Error", value: [{ text: "summary returned a promise: it must be synchronous", state: "error" }] }]] });
    assert.equal(rows[1]!.summary.state.text, "nothing pending");
    // Node reports an unhandled rejection after the microtasks of the turn it was made in.
    await new Promise((resolve) => setImmediate(resolve));
    assert.deepEqual(unhandled, []);
  } finally { process.off("unhandledRejection", listen); }
});

test("the title counts what is not quiet, worst first, in the singular and the plural", () => {
  const state = board();
  assert.deepEqual(stateCounts(readRows(ENTRIES, state)), [{ text: "1 needs you", state: "attention" }]);
  state.summaries.inbox = { state: { text: "2 pending · 1 from this session", state: "attention" }, facts: [] };
  state.summaries.cuckoo = { state: { text: "inquiring", state: "running" }, facts: [] };
  state.summaries.fast = new Error("settings unreadable");
  assert.deepEqual(stateCounts(readRows(ENTRIES, state)), [
    { text: "1 failing", state: "error" }, { text: "2 need you", state: "attention" }, { text: "1 working", state: "running" },
  ]);
  state.summaries = { ...board().summaries, agents: { state: { text: "none this session", state: "settled" }, facts: [] } };
  assert.deepEqual(stateCounts(readRows(ENTRIES, state)), [], "ok and settled are quiet");
});

test("without a terminal UI the overview is one line per entry, or how to get entries", () => {
  assert.equal(overviewText(readRows(ENTRIES, board())), [
    "Agents: 2 running · 1 asks you", "Inbox: nothing pending", "Cuckoo: on · 3 objectives", "Context archive: on · global default", "Fast mode: off · global",
  ].join("\n"));
  assert.equal(overviewText(readRows([], board())), EMPTY_TEXT);
});

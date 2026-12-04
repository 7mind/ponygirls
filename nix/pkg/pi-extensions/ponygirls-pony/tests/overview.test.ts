/** Behavioral-Active × Blackbox × Atomic; what the overview reads from its entries and how one entry's failure stays its own. */
import assert from "node:assert/strict";
import test from "node:test";
import { EMPTY_TEXT, FAILED_STATE, overviewText, readRows, stateCounts } from "../src/overview.ts";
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

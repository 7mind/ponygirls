import assert from "node:assert/strict";
import test from "node:test";
import {
  deliveredCount, disabledState, enableCursor, journalCursor, MESSAGE_TYPE, parseBatchDetails, parseState, parseWake, reconstructState, reconstructWake, resumeCursor,
  STATE_TYPE, stateCursor, WAKE_TYPE, type BatchDetails, type BlabberState, type JournalEntry,
} from "../src/state.ts";

const SESSION = "01a1d778-c90f-7154-a879-c88f36224964";
const FORK = "01a1d779-0000-7154-a879-aaaaaaaaaaaa";

function state(overrides: Partial<BlabberState>): JournalEntry {
  const data: BlabberState = { v: 1, sessionId: SESSION, enabled: true, room: "deploy-sync", nick: "ponygirls-4964", about: "", wake: "dm", accept: "room", cursor: 0, ...overrides };
  return { type: "custom", customType: STATE_TYPE, data };
}

function batch(overrides: Partial<BatchDetails>): JournalEntry {
  const details: BatchDetails = { v: 1, sessionId: SESSION, room: "deploy-sync", firstSeq: 1, lastSeq: 1, count: 1, omitted: 0, direct: 0, triggered: false, ...overrides };
  return { type: "custom_message", customType: MESSAGE_TYPE, details };
}

const NOISE: JournalEntry[] = [
  { type: "message" },
  { type: "custom", customType: "ponygirls.decisions.setting", data: { sessionId: SESSION, enabled: true } },
  { type: "custom_message", customType: "decisions-answer", details: { v: 1, sessionId: SESSION, room: "deploy-sync", lastSeq: 9999 } },
  { type: "compaction" },
];

test("a session without a state entry of its own is disabled", () => {
  assert.deepEqual(reconstructState([], SESSION), disabledState(SESSION));
  assert.deepEqual(reconstructState(NOISE, SESSION), disabledState(SESSION));
  assert.deepEqual(disabledState(SESSION), { v: 1, sessionId: SESSION, enabled: false, room: null, nick: null, about: "", wake: "dm", accept: "room", cursor: 0 });
});

test("reload and resume find the newest state entry of the session", () => {
  const entries = [...NOISE, state({ cursor: 10 }), state({ wake: "all", cursor: 12 }), { type: "message" }, state({ wake: "all", accept: "own", cursor: 15 })];
  const found = reconstructState(entries, SESSION);
  assert.deepEqual({ enabled: found.enabled, room: found.room, wake: found.wake, accept: found.accept, cursor: found.cursor },
    { enabled: true, room: "deploy-sync", wake: "all", accept: "own", cursor: 15 });
  const disabled = reconstructState([...entries, state({ enabled: false, cursor: 15 })], SESSION);
  assert.equal(disabled.enabled, false);
  assert.equal(disabled.room, "deploy-sync", "the room of the last enable stays known");
});

test("a fork carries the entries of its origin but another session id, and starts disabled", () => {
  const inherited = [state({ cursor: 10 }), batch({ firstSeq: 11, lastSeq: 14, count: 4 })];
  assert.deepEqual(reconstructState(inherited, FORK), disabledState(FORK));
  assert.equal(journalCursor(inherited, FORK, "deploy-sync"), null);
  assert.equal(stateCursor(inherited, FORK, "deploy-sync"), null);
  assert.equal(deliveredCount(inherited, FORK), 0);
  // Once the fork enables, its own entries count and the inherited ones still do not.
  const own = [...inherited, state({ sessionId: FORK, cursor: 20 })];
  assert.equal(reconstructState(own, FORK).enabled, true);
  assert.equal(resumeCursor(own, FORK, "deploy-sync"), 20);
  assert.equal(resumeCursor(own, SESSION, "deploy-sync"), 14);
});

test("the cursor is the largest of the delivered batches and the recorded state", () => {
  const entries = [state({ cursor: 10 }), batch({ firstSeq: 11, lastSeq: 12, count: 2 }), batch({ firstSeq: 13, lastSeq: 17, count: 5 }), batch({ firstSeq: 3, lastSeq: 4, count: 2 })];
  assert.equal(journalCursor(entries, SESSION, "deploy-sync"), 17);
  assert.equal(stateCursor(entries, SESSION, "deploy-sync"), 10);
  assert.equal(resumeCursor(entries, SESSION, "deploy-sync"), 17);
  assert.equal(resumeCursor([state({ cursor: 30 }), batch({ firstSeq: 11, lastSeq: 12, count: 2 })], SESSION, "deploy-sync"), 30);
  assert.equal(resumeCursor([], SESSION, "deploy-sync"), 0);
  assert.equal(deliveredCount(entries, SESSION), 9);
});

test("delivered batches count wherever they are in the journal: before a compaction and on other branches", () => {
  // getEntries() returns every entry of the session file; compaction and tree navigation add entries and remove none.
  const entries: JournalEntry[] = [
    state({ cursor: 0 }), batch({ firstSeq: 1, lastSeq: 40, count: 10 }), { type: "compaction" }, { type: "branch_summary" },
    batch({ firstSeq: 41, lastSeq: 45, count: 5 }), { type: "message" },
  ];
  assert.equal(resumeCursor(entries, SESSION, "deploy-sync"), 45);
  assert.equal(resumeCursor(entries.slice(0, 4), SESSION, "deploy-sync"), 40);
});

test("cursors are kept per room across a room change", () => {
  const entries = [
    state({ room: "deploy-sync", cursor: 100 }), batch({ room: "deploy-sync", firstSeq: 101, lastSeq: 120, count: 20 }),
    state({ room: "perf-hunt", cursor: 5 }), batch({ room: "perf-hunt", firstSeq: 6, lastSeq: 7, count: 2 }),
  ];
  assert.equal(reconstructState(entries, SESSION).room, "perf-hunt");
  assert.equal(resumeCursor(entries, SESSION, "perf-hunt"), 7);
  assert.equal(resumeCursor(entries, SESSION, "deploy-sync"), 120);
  assert.equal(stateCursor(entries, SESSION, "deploy-sync"), 100);
  assert.equal(journalCursor(entries, SESSION, "infra-oncall"), null);
});

test("after enabling, a room this session has no checkpoint of starts at the cursor attach returned", () => {
  assert.equal(enableCursor([], SESSION, "deploy-sync", 1041), 1041);
  // Checkpoints of another room or another session do not count.
  assert.equal(enableCursor([batch({ room: "perf-hunt", lastSeq: 9 }), batch({ sessionId: FORK, lastSeq: 2000 }), state({ room: "perf-hunt", cursor: 9 }),
    state({ sessionId: FORK, cursor: 2000 })], SESSION, "deploy-sync", 1041), 1041);
  // A recorded state of the room is a checkpoint even without a delivered batch. The server's cursor is what
  // the session acknowledged, and a batch Pi accepted during a run is acknowledged before the journal holds it.
  assert.equal(enableCursor([state({ cursor: 50, enabled: false })], SESSION, "deploy-sync", 1041), 50);
  assert.equal(enableCursor([state({ cursor: 0, enabled: false })], SESSION, "deploy-sync", 1), 0);
  // With a delivered batch the journal decides, whatever attach says.
  assert.equal(enableCursor([state({ cursor: 50 }), batch({ firstSeq: 51, lastSeq: 60, count: 10 })], SESSION, "deploy-sync", 1041), 60);
  assert.equal(enableCursor([state({ cursor: 70 }), batch({ firstSeq: 51, lastSeq: 60, count: 10 })], SESSION, "deploy-sync", 3), 70);
});

test("an unreadable newest state entry of the session disables it instead of reviving an older one", () => {
  const older = state({ cursor: 10 });
  const later: JournalEntry = { type: "custom", customType: STATE_TYPE, data: { v: 2, sessionId: SESSION, enabled: false, future: true } };
  assert.deepEqual(reconstructState([older, later], SESSION), disabledState(SESSION));
  const damaged: JournalEntry = { type: "custom", customType: STATE_TYPE, data: { v: 1, sessionId: SESSION, enabled: true, room: "Not A Room", nick: "x", about: "", wake: "dm", accept: "room", cursor: 0 } };
  assert.deepEqual(reconstructState([older, damaged], SESSION), disabledState(SESSION));
  // The cursor of the readable entry is still usable.
  assert.equal(stateCursor([older, later], SESSION, "deploy-sync"), 10);
});

test("state and batch details are validated field by field", () => {
  const good = { v: 1, sessionId: SESSION, enabled: true, room: "deploy-sync", nick: "n", about: "a", wake: "off", accept: "own", cursor: 3 };
  assert.deepEqual(parseState(good), good);
  for (const bad of [
    null, [], "x", { ...good, v: 2 }, { ...good, sessionId: 5 }, { ...good, enabled: "yes" }, { ...good, room: null }, { ...good, nick: null },
    { ...good, wake: "sometimes" }, { ...good, accept: "all" }, { ...good, cursor: -1 }, { ...good, cursor: 1.5 }, { ...good, about: null },
  ]) assert.equal(parseState(bad), null, JSON.stringify(bad));
  assert.deepEqual(parseState({ ...good, enabled: false, room: null, nick: null }), { ...good, enabled: false, room: null, nick: null });
  const details = { v: 1, sessionId: SESSION, room: "deploy-sync", firstSeq: 1, lastSeq: 2, count: 2, omitted: 0, direct: 1, triggered: true };
  assert.deepEqual(parseBatchDetails(details), details);
  for (const bad of [null, { ...details, v: 0 }, { ...details, lastSeq: "2" }, { ...details, triggered: 1 }, { ...details, room: 7 }, { ...details, count: -1 }]) {
    assert.equal(parseBatchDetails(bad), null, JSON.stringify(bad));
  }
  assert.equal(journalCursor([{ type: "custom_message", customType: MESSAGE_TYPE, details: { ...details, lastSeq: "900" } }], SESSION, "deploy-sync"), null);
});

function wake(data: unknown): JournalEntry {
  return { type: "custom", customType: WAKE_TYPE, data };
}

test("the wake budget and the abort hold are the newest record of the session; a session without one starts full", () => {
  assert.deepEqual(reconstructWake([], SESSION), { budget: 8, abortHold: false });
  const entries = [
    wake({ v: 1, sessionId: SESSION, budget: 7, abortHold: false }), wake({ v: 1, sessionId: SESSION, budget: 3, abortHold: true }),
    wake({ v: 1, sessionId: FORK, budget: 8, abortHold: false }), state({ cursor: 3 }),
  ];
  assert.deepEqual(reconstructWake(entries, SESSION), { budget: 3, abortHold: true });
  assert.deepEqual(reconstructWake(entries, FORK), { budget: 8, abortHold: false });
  // A fork inherits the records of its origin and none of its own: it is a new session.
  assert.deepEqual(reconstructWake(entries.slice(0, 2), FORK), { budget: 8, abortHold: false });
  assert.deepEqual(reconstructWake([...entries, wake({ v: 1, sessionId: SESSION, budget: 0, abortHold: false })], SESSION), { budget: 0, abortHold: false });
});

test("a wake record of the session that cannot be read grants nothing", () => {
  const good = { v: 1, sessionId: SESSION, budget: 5, abortHold: false };
  assert.deepEqual(parseWake(good), good);
  for (const bad of [null, { ...good, v: 2 }, { ...good, budget: 9 }, { ...good, budget: -1 }, { ...good, budget: 2.5 }, { ...good, budget: "8" }, { ...good, abortHold: 0 }, { ...good, sessionId: 1 }]) {
    assert.equal(parseWake(bad), null, JSON.stringify(bad));
  }
  assert.deepEqual(reconstructWake([wake(good), wake({ v: 2, sessionId: SESSION, budget: 8 })], SESSION), { budget: 0, abortHold: true });
});

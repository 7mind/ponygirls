import assert from "node:assert/strict";
import test from "node:test";
import {
  deliveredCount, disabledState, lastGrantedSeq, positionAfterAttach, savedPosition, journalCursor, MESSAGE_TYPE, parseBatchDetails, parseState, parseWake, reconstructState, reconstructWake, resumeCursor,
  STATE_TYPE, stateCursor, WAKE_TYPE, type BatchDetails, type BlabberState, type CheckpointKey, type JournalEntry,
} from "../src/state.ts";

const SESSION = "01a1d778-c90f-7154-a879-c88f36224964";
const FORK = "01a1d779-0000-7154-a879-aaaaaaaaaaaa";

const E = "https://blabber.example";
const OTHER = "https://blabber-test.example";
const OWNER = "pavel";
/** A room head above every checkpoint of these cases. */
const HEAD = 1_000_000;

function key(sessionId: string, room: string, owner: string | null = OWNER): CheckpointKey {
  return { sessionId, endpoint: E, owner, room };
}

function state(overrides: Partial<BlabberState>): JournalEntry {
  const data: BlabberState = { v: 1, sessionId: SESSION, enabled: true, endpoint: E, owner: OWNER, room: "deploy-sync", nick: "ponygirls-4964", about: "", wake: "dm", accept: "room", cursor: 0, ...overrides };
  return { type: "custom", customType: STATE_TYPE, data };
}

function batch(overrides: Partial<BatchDetails>): JournalEntry {
  const details: BatchDetails = { v: 1, sessionId: SESSION, endpoint: E, owner: OWNER, room: "deploy-sync", firstSeq: 1, lastSeq: 1, count: 1, omitted: 0, direct: 0, triggered: false, ...overrides };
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
  assert.deepEqual(disabledState(SESSION), { v: 1, sessionId: SESSION, enabled: false, endpoint: null, owner: null, room: null, nick: null, about: "", wake: "dm", accept: "room", cursor: 0 });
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
  assert.equal(journalCursor(inherited, key(FORK, "deploy-sync")), null);
  assert.equal(stateCursor(inherited, key(FORK, "deploy-sync")), null);
  assert.equal(deliveredCount(inherited, FORK), 0);
  // Once the fork enables, its own entries count and the inherited ones still do not.
  const own = [...inherited, state({ sessionId: FORK, cursor: 20 })];
  assert.equal(reconstructState(own, FORK).enabled, true);
  assert.equal(resumeCursor(own, key(FORK, "deploy-sync")), 20);
  assert.equal(resumeCursor(own, key(SESSION, "deploy-sync")), 14);
});

test("the cursor is the largest of the delivered batches and the recorded state", () => {
  const entries = [state({ cursor: 10 }), batch({ firstSeq: 11, lastSeq: 12, count: 2 }), batch({ firstSeq: 13, lastSeq: 17, count: 5 }), batch({ firstSeq: 3, lastSeq: 4, count: 2 })];
  assert.equal(journalCursor(entries, key(SESSION, "deploy-sync")), 17);
  assert.equal(stateCursor(entries, key(SESSION, "deploy-sync")), 10);
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync")), 17);
  assert.equal(resumeCursor([state({ cursor: 30 }), batch({ firstSeq: 11, lastSeq: 12, count: 2 })], key(SESSION, "deploy-sync")), 30);
  assert.equal(resumeCursor([], key(SESSION, "deploy-sync")), 0);
  assert.equal(deliveredCount(entries, SESSION), 9);
});

test("delivered batches count wherever they are in the journal: before a compaction and on other branches", () => {
  // getEntries() returns every entry of the session file; compaction and tree navigation add entries and remove none.
  const entries: JournalEntry[] = [
    state({ cursor: 0 }), batch({ firstSeq: 1, lastSeq: 40, count: 10 }), { type: "compaction" }, { type: "branch_summary" },
    batch({ firstSeq: 41, lastSeq: 45, count: 5 }), { type: "message" },
  ];
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync")), 45);
  assert.equal(resumeCursor(entries.slice(0, 4), key(SESSION, "deploy-sync")), 40);
});

test("cursors are kept per room across a room change", () => {
  const entries = [
    state({ room: "deploy-sync", cursor: 100 }), batch({ room: "deploy-sync", firstSeq: 101, lastSeq: 120, count: 20 }),
    state({ room: "perf-hunt", cursor: 5 }), batch({ room: "perf-hunt", firstSeq: 6, lastSeq: 7, count: 2 }),
  ];
  assert.equal(reconstructState(entries, SESSION).room, "perf-hunt");
  assert.equal(resumeCursor(entries, key(SESSION, "perf-hunt")), 7);
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync")), 120);
  assert.equal(stateCursor(entries, key(SESSION, "deploy-sync")), 100);
  assert.equal(journalCursor(entries, key(SESSION, "infra-oncall")), null);
});

test("after enabling, a room this session has no checkpoint of starts at the cursor attach returned", () => {
  assert.equal(positionAfterAttach(savedPosition([], key(SESSION, "deploy-sync")), null, 1041, HEAD).cursor, 1041);
  // Checkpoints of another room or another session do not count.
  assert.equal(positionAfterAttach(savedPosition([batch({ room: "perf-hunt", lastSeq: 9 }), batch({ sessionId: FORK, lastSeq: 2000 }), state({ room: "perf-hunt", cursor: 9 }),
    state({ sessionId: FORK, cursor: 2000 })], key(SESSION, "deploy-sync")), null, 1041, HEAD).cursor, 1041);
  // A recorded state of the room is a checkpoint even without a delivered batch. The server's cursor is what
  // the session acknowledged, and a batch Pi accepted during a run is acknowledged before the journal holds it.
  assert.equal(positionAfterAttach(savedPosition([state({ cursor: 50, enabled: false })], key(SESSION, "deploy-sync")), null, 1041, HEAD).cursor, 50);
  assert.equal(positionAfterAttach(savedPosition([state({ cursor: 0, enabled: false })], key(SESSION, "deploy-sync")), null, 1, HEAD).cursor, 0);
  // With a delivered batch the journal decides, whatever attach says.
  assert.equal(positionAfterAttach(savedPosition([state({ cursor: 50 }), batch({ firstSeq: 51, lastSeq: 60, count: 10 })], key(SESSION, "deploy-sync")), null, 1041, HEAD).cursor, 60);
  assert.equal(positionAfterAttach(savedPosition([state({ cursor: 70 }), batch({ firstSeq: 51, lastSeq: 60, count: 10 })], key(SESSION, "deploy-sync")), null, 3, HEAD).cursor, 70);
});

test("a checkpoint beyond the head an attach reports is discarded; the attach's cursor skips nothing", () => {
  const entries = [state({ cursor: 1000 }), batch({ firstSeq: 1001, lastSeq: 1040, count: 20 })];
  assert.deepEqual(positionAfterAttach(savedPosition(entries, key(SESSION, "deploy-sync")), null, 3, 5), { cursor: 3, discarded: true });
  assert.deepEqual(positionAfterAttach(savedPosition(entries, key(SESSION, "deploy-sync")), null, 3, 1040), { cursor: 1040, discarded: false }, "a checkpoint at the head is kept");
  assert.deepEqual(positionAfterAttach(savedPosition([], key(SESSION, "deploy-sync")), null, 3, 5), { cursor: 3, discarded: false });
  assert.deepEqual(positionAfterAttach(null, 41, 7, 40), { cursor: 7, discarded: true });
  assert.deepEqual(positionAfterAttach(null, 40, 7, 40), { cursor: 40, discarded: false });
  // The state entry that records the attach's cursor makes the journal forget everything before it.
  const discarded = [...entries, state({ cursor: 3 })];
  assert.equal(resumeCursor(discarded, key(SESSION, "deploy-sync")), 3);
  assert.equal(journalCursor(discarded, key(SESSION, "deploy-sync")), null);
  // The room grows past the old checkpoint: the batches since count, the old ones do not.
  const grown = [...discarded, batch({ firstSeq: 4, lastSeq: 9, count: 6 })];
  assert.equal(resumeCursor(grown, key(SESSION, "deploy-sync")), 9);
  assert.deepEqual(positionAfterAttach(savedPosition(grown, key(SESSION, "deploy-sync")), null, 2000, 2000), { cursor: 9, discarded: false });
});

test("one decision for every attach: the saved and the carried position, whichever is further, unless it lies beyond the head", () => {
  // Neither: the attach's cursor.
  assert.deepEqual(positionAfterAttach(null, null, 7, 40), { cursor: 7, discarded: false });
  // The further of the two decides.
  assert.deepEqual(positionAfterAttach(12, 30, 7, 40), { cursor: 30, discarded: false });
  assert.deepEqual(positionAfterAttach(35, 30, 7, 40), { cursor: 35, discarded: false });
  // A live position ahead of the head discards both, also when the saved one is within it.
  assert.deepEqual(positionAfterAttach(10, 41, 7, 40), { cursor: 7, discarded: true });
  assert.deepEqual(positionAfterAttach(41, null, 7, 40), { cursor: 7, discarded: true });
  assert.equal(savedPosition([], key(SESSION, "deploy-sync")), null);
  assert.equal(savedPosition([state({ cursor: 0, enabled: false })], key(SESSION, "deploy-sync")), 0);
});

test("a grant of the own user's message is recorded in the wake journal by membership and sequence", () => {
  const membership = key(SESSION, "deploy-sync");
  const grant = (seq: number, overrides: Partial<Omit<CheckpointKey, "sessionId">> = {}, sessionId: string = SESSION): JournalEntry => ({ type: "custom", customType: WAKE_TYPE,
    data: { v: 1, sessionId, budget: 8, abortHold: false, sealed: false, grant: { endpoint: E, owner: OWNER, room: "deploy-sync", seq, ...overrides } } });
  assert.equal(lastGrantedSeq([], membership), null);
  assert.equal(lastGrantedSeq([wake(5, false, false), grant(12), grant(9), wake(4, false, false)], membership), 12);
  // Another room, account or instance, or another session, is not this membership's grant.
  assert.equal(lastGrantedSeq([grant(12, { room: "perf-hunt" }), grant(13, { owner: "carol" }), grant(14, { endpoint: OTHER }), grant(15, {}, FORK)], membership), null);
  // A grant entry is a wake record like any other for the budget and the hold.
  assert.deepEqual(reconstructWake([state({ cursor: 3 }), grant(12)], SESSION, true), { budget: 8, abortHold: true });
  assert.deepEqual(parseWake(grant(12).data), grant(12).data);
  assert.equal(parseWake({ ...(grant(12).data as object), grant: { endpoint: E, owner: OWNER, room: "deploy-sync", seq: "12" } }), null);
});

test("an unreadable newest state entry of the session disables it instead of reviving an older one", () => {
  const older = state({ cursor: 10 });
  const later: JournalEntry = { type: "custom", customType: STATE_TYPE, data: { v: 2, sessionId: SESSION, enabled: false, future: true } };
  assert.deepEqual(reconstructState([older, later], SESSION), disabledState(SESSION));
  const damaged: JournalEntry = { type: "custom", customType: STATE_TYPE, data: { v: 1, sessionId: SESSION, enabled: true, endpoint: E, room: "Not A Room", nick: "x", about: "", wake: "dm", accept: "room", cursor: 0 } };
  assert.deepEqual(reconstructState([older, damaged], SESSION), disabledState(SESSION));
  // The cursor of the readable entry is still usable.
  assert.equal(stateCursor([older, later], key(SESSION, "deploy-sync")), 10);
});

test("state and batch details are validated field by field", () => {
  const good = { v: 1, sessionId: SESSION, enabled: true, endpoint: E, owner: OWNER, room: "deploy-sync", nick: "n", about: "a", wake: "off", accept: "own", cursor: 3 };
  assert.deepEqual(parseState(good), good);
  // An entry written before owners were recorded reads as one without an owner.
  const { owner: _owner, ...unowned } = good;
  assert.deepEqual(parseState(unowned), { ...good, owner: null });
  for (const bad of [
    null, [], "x", { ...good, v: 2 }, { ...good, sessionId: 5 }, { ...good, enabled: "yes" }, { ...good, room: null }, { ...good, nick: null },
    { ...good, wake: "sometimes" }, { ...good, accept: "all" }, { ...good, cursor: -1 }, { ...good, cursor: 1.5 }, { ...good, about: null }, { ...good, endpoint: null }, { ...good, endpoint: 7 }, { ...good, owner: 7 },
  ]) assert.equal(parseState(bad), null, JSON.stringify(bad));
  assert.deepEqual(parseState({ ...good, enabled: false, endpoint: null, room: null, nick: null }), { ...good, enabled: false, endpoint: null, room: null, nick: null });
  const details = { v: 1, sessionId: SESSION, endpoint: E, owner: OWNER, room: "deploy-sync", firstSeq: 1, lastSeq: 2, count: 2, omitted: 0, direct: 1, triggered: true };
  assert.deepEqual(parseBatchDetails(details), details);
  const { owner: _batchOwner, ...unownedBatch } = details;
  assert.deepEqual(parseBatchDetails(unownedBatch), { ...details, owner: null });
  for (const bad of [null, { ...details, v: 0 }, { ...details, lastSeq: "2" }, { ...details, triggered: 1 }, { ...details, room: 7 }, { ...details, count: -1 }, { ...details, owner: 3 }]) {
    assert.equal(parseBatchDetails(bad), null, JSON.stringify(bad));
  }
  assert.equal(journalCursor([{ type: "custom_message", customType: MESSAGE_TYPE, details: { ...details, lastSeq: "900" } }], key(SESSION, "deploy-sync")), null);
});

test("a checkpoint belongs to one service instance: a room of the same name elsewhere has none", () => {
  const entries = [state({ cursor: 1000 }), batch({ firstSeq: 1001, lastSeq: 1040, count: 20 })];
  const elsewhere: CheckpointKey = { sessionId: SESSION, endpoint: OTHER, owner: OWNER, room: "deploy-sync" };
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync")), 1040);
  assert.equal(journalCursor(entries, elsewhere), null);
  assert.equal(stateCursor(entries, elsewhere), null);
  assert.equal(positionAfterAttach(savedPosition(entries, elsewhere), null, 10, HEAD).cursor, 10, "the attach cursor of the other instance is used, not the cursor of this one");
  // Once the session has a checkpoint there, each instance keeps its own.
  const both = [...entries, state({ endpoint: OTHER, cursor: 10 }), batch({ endpoint: OTHER, firstSeq: 11, lastSeq: 12, count: 2 })];
  assert.equal(resumeCursor(both, elsewhere), 12);
  assert.equal(resumeCursor(both, key(SESSION, "deploy-sync")), 1040);
  // A batch that does not say where it came from is nobody's checkpoint.
  const unbound: JournalEntry = { type: "custom_message", customType: MESSAGE_TYPE, details: { v: 1, sessionId: SESSION, room: "deploy-sync", firstSeq: 1, lastSeq: 5000, count: 1, omitted: 0, direct: 0, triggered: false } };
  assert.equal(journalCursor([unbound], key(SESSION, "deploy-sync")), null);
  assert.equal(deliveredCount([unbound], SESSION), 1);
});

test("a checkpoint belongs to one authenticated account: another owner on the same instance has its own, and an unowned one is nobody's", () => {
  const entries = [
    state({ cursor: 100 }), batch({ firstSeq: 101, lastSeq: 120, count: 20 }),
    state({ owner: "carol", cursor: 7 }), batch({ owner: "carol", firstSeq: 8, lastSeq: 9, count: 2 }),
  ];
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync")), 120);
  assert.equal(resumeCursor(entries, key(SESSION, "deploy-sync", "carol")), 9);
  assert.equal(stateCursor(entries, key(SESSION, "deploy-sync", "carol")), 7);
  assert.equal(positionAfterAttach(savedPosition(entries, key(SESSION, "deploy-sync", "dave")), null, 1500, HEAD).cursor, 1500, "an account without a checkpoint starts where attach says");
  assert.equal(positionAfterAttach(savedPosition(entries, key(SESSION, "deploy-sync", "carol")), null, 1500, HEAD).cursor, 9);
  // Records from before owners were recorded match no confirmed account.
  const old: JournalEntry[] = [
    { type: "custom", customType: STATE_TYPE, data: { v: 1, sessionId: SESSION, enabled: true, endpoint: E, room: "deploy-sync", nick: "n", about: "", wake: "dm", accept: "room", cursor: 50 } },
    { type: "custom_message", customType: MESSAGE_TYPE, details: { v: 1, sessionId: SESSION, endpoint: E, room: "deploy-sync", firstSeq: 51, lastSeq: 60, count: 10, omitted: 0, direct: 0, triggered: false } },
  ];
  assert.equal(positionAfterAttach(savedPosition(old, key(SESSION, "deploy-sync")), null, 1500, HEAD).cursor, 1500);
  assert.equal(resumeCursor(old, key(SESSION, "deploy-sync", null)), 60);
});

function wake(budget: number, abortHold: boolean, sealed: boolean, sessionId: string = SESSION): JournalEntry {
  return { type: "custom", customType: WAKE_TYPE, data: { v: 1, sessionId, budget, abortHold, sealed } };
}
const PROMPT: JournalEntry = { type: "message" };
const INJECTED: JournalEntry = { type: "custom_message", customType: "decisions-answer" };
const OTHER_EXTENSION: JournalEntry = { type: "custom", customType: "ponygirls.decisions.setting" };

test("a new session starts with the full budget; a continued one without any history does too", () => {
  assert.deepEqual(reconstructWake([], SESSION, true), { budget: 8, abortHold: false });
  assert.deepEqual(reconstructWake([], SESSION, false), { budget: 8, abortHold: false });
  // A fork or a clone inherits the records and the history of its origin and has none of its own.
  const inherited = [state({ cursor: 3 }), PROMPT, wake(0, true, false), wake(0, true, true)];
  assert.deepEqual(reconstructWake(inherited, FORK, false), { budget: 8, abortHold: false });
});

test("a continued session carries the budget and the hold over only through a seal that nothing follows", () => {
  const sealed = [state({ cursor: 3 }), PROMPT, wake(7, false, false), wake(5, false, true)];
  assert.deepEqual(reconstructWake(sealed, SESSION, true), { budget: 5, abortHold: false });
  assert.deepEqual(reconstructWake([...sealed.slice(0, 3), wake(0, false, true)], SESSION, true), { budget: 0, abortHold: false }, "an exhausted budget stays exhausted");
  assert.deepEqual(reconstructWake([...sealed.slice(0, 3), wake(8, true, true)], SESSION, true), { budget: 8, abortHold: true }, "a hold stays a hold");
  // Entries that are no activity do not break the seal: other extensions' records, state changes of this one.
  assert.deepEqual(reconstructWake([...sealed, OTHER_EXTENSION, state({ wake: "all" }), { type: "model_change" }], SESSION, true), { budget: 5, abortHold: false });
  // A record of another session is not this session's seal.
  assert.deepEqual(reconstructWake([...sealed, wake(8, false, true, FORK)], SESSION, true), { budget: 5, abortHold: false });
});

test("without proof of a clean stop a continued session waits for the user's next input", () => {
  const sealed = [state({ cursor: 3 }), PROMPT, wake(5, false, true)];
  // A run or a prompt after the seal: whatever followed could not be recorded, or the runtime did not end in order.
  assert.deepEqual(reconstructWake([...sealed, PROMPT], SESSION, true), { budget: 5, abortHold: true });
  assert.deepEqual(reconstructWake([...sealed, INJECTED], SESSION, true), { budget: 5, abortHold: true });
  // The newest record is open: a crash, a stop during a run, or a seal the journal refused.
  assert.deepEqual(reconstructWake([...sealed, wake(4, false, false)], SESSION, true), { budget: 4, abortHold: true });
  assert.deepEqual(reconstructWake([state({ cursor: 3 }), wake(8, false, false)], SESSION, true), { budget: 8, abortHold: true });
  // No wake record at all, but the session has a history or Blabber state: nothing says how its last run ended.
  assert.deepEqual(reconstructWake([PROMPT], SESSION, true), { budget: 8, abortHold: true });
  assert.deepEqual(reconstructWake([state({ cursor: 3 })], SESSION, true), { budget: 8, abortHold: true });
  assert.deepEqual(reconstructWake([state({ sessionId: FORK }), wake(8, false, true, FORK), PROMPT], SESSION, true), { budget: 8, abortHold: true });
});

test("a wake record of the session that cannot be read grants nothing", () => {
  const good = { v: 1, sessionId: SESSION, budget: 5, abortHold: false, sealed: true };
  assert.deepEqual(parseWake(good), good);
  for (const bad of [null, { ...good, v: 2 }, { ...good, budget: 9 }, { ...good, budget: -1 }, { ...good, budget: 2.5 }, { ...good, budget: "8" }, { ...good, abortHold: 0 },
    { ...good, sessionId: 1 }, { ...good, sealed: "yes" }, { v: 1, sessionId: SESSION, budget: 5, abortHold: false }]) {
    assert.equal(parseWake(bad), null, JSON.stringify(bad));
  }
  const unreadable: JournalEntry = { type: "custom", customType: WAKE_TYPE, data: { v: 2, sessionId: SESSION, budget: 8 } };
  assert.deepEqual(reconstructWake([wake(5, false, true), unreadable], SESSION, true), { budget: 0, abortHold: true });
});

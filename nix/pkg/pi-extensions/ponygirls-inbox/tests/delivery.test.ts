import assert from "node:assert/strict";
import test from "node:test";
import type { JournalSource } from "@ponygirls/pi-settings";
import { DeliveryLedger, deliveryHistory, fullToolVersion, indexMessage, indexReceipt, itemVersion, noticeVersion, outcomeRecord, receipt, versionKey, INDEX_ROW_LIMIT, INDEX_TYPE, OUTCOME_TYPE, LEGACY_INDEX_TYPE, LEGACY_NOTICE_TYPE, LEGACY_TOOL_NAME, NOTICE_TYPE, SETTLING_LIMIT, TOOL_NAME, type DeliveryHistory, type IndexMessage, type JournalEntry } from "../src/delivery.ts";
import type { DecisionItem, OperatorAction, Question } from "../src/store.ts";

function decision(number: number, patch: Partial<Question>): Question {
  return { kind: "question", project: "p", number, id: `Q${number}`, revision: 1, status: "pending", question: `SECRET TITLE ${number}`,
    context: "scope", answer: null, options: [], recommended: [], recommendation: "", createdAt: "2026-01-01T00:00:00Z", updatedAt: "2026-01-01T00:00:00Z",
    sessionId: "other", toolCallId: `call-${number}`, activity: [], ...patch };
}
function action(number: number, patch: Partial<OperatorAction>): OperatorAction {
  return { kind: "action", project: "p", number, id: `OA${number}`, revision: 1, status: "pending", request: `SECRET REQUEST ${number}`,
    instructions: "steps", context: "scope", marker: null, note: null, closedOnMarker: false, createdAt: "2026-01-01T00:00:00Z", updatedAt: "2026-01-01T00:00:00Z",
    sessionId: "other", toolCallId: `request-${number}`, activity: [], ...patch };
}
function persisted(update: IndexMessage, customType: string = INDEX_TYPE): JournalEntry {
  return { type: "custom_message", customType, content: update.content, details: indexReceipt("p", "s", update) };
}
const empty = () => deliveryHistory([], "p", "s");
/** The texts of the messages that follow, each added to the journal, until nothing is left to say. */
function untilSilence(rows: readonly DecisionItem[], journal: JournalEntry[]): string[] {
  const texts: string[] = [];
  for (let round = 0; round <= rows.length; round++) {
    const update = indexMessage(rows, "s", deliveryHistory(journal, "p", "s"));
    if (update === null) return texts;
    texts.push(update.content);
    journal.push(persisted(update));
  }
  assert.fail("the index does not fall silent");
}
/** The items that none of the texts shows. */
const unshown = (items: readonly { id: string }[], texts: readonly string[]): string[] =>
  items.filter(item => !texts.some(text => new RegExp(`\\b${item.id}\\b`).test(text))).map(item => item.id);

test("initial index separates four groups, limits each, and never contains titles or answers", () => {
  const rows = [decision(1, { sessionId: "s" }), ...Array.from({ length: 7 }, (_, i) => decision(i + 2, {})),
    decision(9, { status: "answered", revision: 2, answer: "SECRET ANSWER" }), decision(10, { status: "dismissed", revision: 2 })];
  const update = indexMessage(rows, "s", empty()); assert.ok(update);
  assert.match(update.content, /Unanswered questions in current session: Q1/);
  assert.match(update.content, /Unanswered questions in other sessions: Q2, Q3, Q4, Q5, Q6 \(\+2 more\)/);
  assert.match(update.content, /Answered in other sessions: Q9/);
  assert.match(update.content, /Dismissed in other sessions: Q10/);
  assert.doesNotMatch(update.content, /SECRET|\[this session\]/);
  assert.deepEqual(unshown(update.records, [update.content]), [], "the receipt's records are the items the message names");
  assert.deepEqual(unshown(update.counted, [update.content]), update.counted.map(record => record.id), "what it only counted is beside them");
  assert.equal(update.records.length + update.counted.length, rows.length);
  const history = deliveryHistory([persisted(update)], "p", "s");
  assert.equal(history.full.size, 0, "a summary is not an answer receipt");
  assert.equal(indexMessage(rows, "s", history), null, "the two that the row only counted are not announced as changes");
});

// A project's closed items outnumber what a first index names by hundreds: announced five at a time, they made a
// message of changes for every run of a session in which nothing had changed.
test("an item that an index only counts is known to the session from then on, and is named when it changes", () => {
  const open = Array.from({ length: INDEX_ROW_LIMIT + 3 }, (_, i) => decision(i + 1, {}));
  const closed = Array.from({ length: INDEX_ROW_LIMIT + 4 }, (_, i) => decision(open.length + i + 1, { status: "answered", revision: 2, answer: "x" }));
  const rows = [...open, ...closed];
  const first = indexMessage(rows, "s", empty()); assert.ok(first);
  const journal = [persisted(first)];
  assert.equal(indexMessage(rows, "s", deliveryHistory(journal, "p", "s")), null);
  const counted = open.at(-1)!;
  assert.doesNotMatch(first.content, new RegExp(`\\b${counted.id}\\b`), "the fixture's item is one the first index did not name");
  assert.deepEqual(deliveryHistory(journal, "p", "s").versions.get(counted.id), { id: counted.id, revision: counted.revision, status: counted.status }, "recorded in the state it was counted in");
  const answered = decision(counted.number, { status: "answered", revision: counted.revision + 1, answer: "x" });
  const later = rows.map(q => q === counted ? answered : q);
  const change = indexMessage(later, "s", deliveryHistory(journal, "p", "s")); assert.ok(change);
  assert.deepEqual(change.records, [{ id: answered.id, revision: answered.revision, status: answered.status }]);
  assert.equal(indexMessage(later, "s", deliveryHistory([...journal, persisted(change)], "p", "s")), null);
});

// A notice from before receipts carried a version says that an item was read in full, not in which state.
test("an item known only from a notice without a version is not counted away", () => {
  const rows = Array.from({ length: INDEX_ROW_LIMIT + 1 }, (_, i) => decision(i + 1, { sessionId: "s" }));
  const reopened = decision(rows.length, { sessionId: "s", revision: 3 });
  rows[rows.length - 1] = reopened;
  const journal: JournalEntry[] = [{ type: "custom_message", customType: LEGACY_NOTICE_TYPE, details: { project: "p", id: reopened.id, revision: 2 } }];
  const first = indexMessage(rows, "s", deliveryHistory(journal, "p", "s")); assert.ok(first);
  journal.push(persisted(first));
  const next = indexMessage(rows, "s", deliveryHistory(journal, "p", "s")); assert.ok(next, "its reopening is still to be named");
  assert.deepEqual(next.records, [{ id: reopened.id, revision: reopened.revision, status: reopened.status }]);
});

// Such notices went to the session that asked. A fork inherits them, and they say nothing of what it was told.
test("notices without a version about another session's items do not keep those items for later messages", () => {
  const rows = Array.from({ length: 3 * INDEX_ROW_LIMIT + 1 }, (_, i) => decision(i + 1, { status: "answered", revision: 2, answer: "x" }));
  const journal: JournalEntry[] = rows.map(q => ({ type: "custom_message", customType: LEGACY_NOTICE_TYPE, details: { project: "p", id: q.id, revision: q.revision } }));
  const first = indexMessage(rows, "s", deliveryHistory(journal, "p", "s")); assert.ok(first);
  assert.equal(indexMessage(rows, "s", deliveryHistory([...journal, persisted(first)], "p", "s")), null);
});

// More items than a function call takes arguments.
test("a first index counts a project of any size", () => {
  const rows = Array.from({ length: 200_000 }, (_, i) => decision(i + 1, { status: "answered", revision: 2, answer: "x" }));
  const first = indexMessage(rows, "s", empty()); assert.ok(first);
  assert.equal(first.records.length + first.counted.length, rows.length);
});

// The owner, 24 December 2026: nothing is wrong with showing every burst to the model; and, asked how (inbox Q188
// of project /home/pavel/work/flakes): all changes in one message, however many, and none while nothing changes.
test("in a session that has its index a burst of new items is shown whole, in one message", () => {
  const first = indexMessage([decision(1, {})], "s", empty()); assert.ok(first);
  const journal = [persisted(first)];
  const burst = Array.from({ length: 60 }, (_, i) => decision(i + 2, {}));
  const texts = untilSilence([decision(1, {}), ...burst], journal);
  assert.equal(texts.length, 1);
  assert.deepEqual(unshown(burst, texts), []);
});

// Sessions that began before that rule hold first indexes whose receipts list only the items they named.
test("what an earlier first index left unnamed is settled by one message, and what arrives after it is shown whole", () => {
  const rows = Array.from({ length: INDEX_ROW_LIMIT + 4 * SETTLING_LIMIT + 3 }, (_, i) => decision(i + 1, { status: "answered", revision: 2, answer: "x" }));
  const partial: JournalEntry = { type: "custom_message", customType: INDEX_TYPE, details: receipt("p", "s", "snapshot", rows.slice(0, INDEX_ROW_LIMIT)) };
  const journal = [partial];
  assert.equal(untilSilence(rows, journal).length, 1);
  const burst = Array.from({ length: 3 * SETTLING_LIMIT + 2 }, (_, i) => decision(rows.length + i + 1, {}));
  const texts = untilSilence([...rows, ...burst], journal);
  assert.equal(texts.length, 1);
  assert.deepEqual(unshown(burst, texts), []);
});

test("the message that settles a session names every change of an item the session was told of", () => {
  const told = Array.from({ length: SETTLING_LIMIT + 2 }, (_, i) => decision(i + 1, {}));
  const journal: JournalEntry[] = [{ type: "custom_message", customType: INDEX_TYPE, details: receipt("p", "s", "snapshot", told) }];
  // All of them are answered, and more unanswered questions than the message names were never named: those come first.
  const untold = Array.from({ length: SETTLING_LIMIT + 3 }, (_, i) => decision(told.length + i + 1, {}));
  const rows = [...told.map(q => decision(q.number, { status: "answered", revision: 2, answer: "x" })), ...untold];
  const settling = indexMessage(rows, "s", deliveryHistory(journal, "p", "s")); assert.ok(settling);
  const named = settling.records.map(record => record.id);
  assert.deepEqual(told.filter(q => !named.includes(q.id)), [], "every change of a told item is named");
  assert.deepEqual(settling.counted.map(record => record.id), untold.slice(SETTLING_LIMIT).map(q => q.id), "of the others, those beyond the limit are counted");
  assert.equal(indexMessage(rows, "s", deliveryHistory([...journal, persisted(settling)], "p", "s")), null);
});

test("what a receipt counted is read as strictly as what it named, and only an index counts", () => {
  const index = (details: unknown): JournalEntry => ({ type: "custom_message", customType: INDEX_TYPE, details });
  assert.equal(deliveryHistory([index({ ...receipt("p", "s", "snapshot", []), counted: [] })], "p", "s").settled, true);
  assert.throws(() => deliveryHistory([index({ ...receipt("p", "s", "snapshot", []), counted: [{}] })], "p", "s"));
  assert.throws(() => deliveryHistory([index({ ...receipt("p", "s", "snapshot", []), counted: "Q1" })], "p", "s"));
  assert.throws(() => deliveryHistory([index({ ...receipt("p", "s", "full", []), counted: [] })], "p", "s"));
});

test("blocked items stay in the compact index, and comments are not mistaken for reopenings", () => {
  const question = decision(1, { status: "blocked", revision: 2, sessionId: "s" });
  const request = action(1, { status: "blocked", revision: 2 });
  const index = indexMessage([question, request], "s", empty());
  assert.ok(index);
  assert.match(index.content, /Blocked in current session: Q1[\s\S]*Blocked in other sessions: OA1/);
  const changed = indexMessage([
    { ...question, revision: 3, activity: [{ kind: "comment", comment: "SECRET COMMENT", revision: 3, at: question.updatedAt }] },
    { ...request, status: "pending", revision: 3, activity: [{ kind: "unblock", revision: 3, at: request.updatedAt }] },
  ], "s", deliveryHistory([persisted(index)], "p", "s"));
  assert.ok(changed);
  assert.deepEqual(changed.records.map(({ id, status }) => [id, status]), [["Q1", "blocked"], ["OA1", "pending"]]);
  assert.doesNotMatch(changed.content, /SECRET|reopened|withdrawn/);
});

test("pending ordering uses creation time and resolutions use latest modification, not highest ID", () => {
  const rows = [decision(10, { createdAt: "2026-02-01" }), decision(1, { createdAt: "2026-03-01" }),
    decision(2, { status: "answered", revision: 2, answer: "x", updatedAt: "2026-04-01" }),
    decision(20, { status: "answered", revision: 2, answer: "x", updatedAt: "2026-03-01" })];
  const update = indexMessage(rows, "s", empty()); assert.ok(update);
  assert.match(update.content, /Unanswered questions in other sessions: Q10, Q1/);
  assert.match(update.content, /Answered in other sessions: Q2, Q20/);
});

test("current-session questions come first by creation instant in both compact indexes", async (t) => {
  const rows = [
    decision(1, { createdAt: "2026-03-01T00:00:00Z" }),
    decision(2, { sessionId: "s", createdAt: "2026-03-02T03:00:00+01:00" }),
    decision(3, { sessionId: "s", createdAt: "2026-03-02T02:30:00Z" }),
    decision(4, { sessionId: "s", createdAt: "2026-03-02T01:00:00Z" }),
    decision(5, { sessionId: "s", createdAt: "2026-03-02T02:00:00Z" }),
    decision(6, { createdAt: "2026-03-01T01:00:00Z" }),
  ];
  await t.test("initial snapshot", () => {
    const snapshot = indexMessage(rows, "s", empty()); assert.ok(snapshot);
    assert.deepEqual(snapshot.records.map(q => q.id), ["Q4", "Q2", "Q5", "Q3", "Q1", "Q6"]);
  });
  await t.test("changes name current-session questions first", () => {
    const first = indexMessage([decision(7, {})], "s", empty()); assert.ok(first);
    const history = deliveryHistory([persisted(first)], "p", "s");
    const changes = indexMessage(rows, "s", history); assert.ok(changes);
    assert.deepEqual(changes.records.map(q => q.id), ["Q4", "Q2", "Q5", "Q3", "Q1", "Q6"]);
  });
});

test("changes are revision-sensitive, come in one message, and explicitly withdraw reopened answers", () => {
  const first = Array.from({ length: 9 }, (_, i) => decision(i + 1, { status: "answered", revision: 2, answer: "old" }));
  const one = indexMessage(first, "s", empty()); assert.ok(one);
  const entries = [persisted(one)];
  const rows: Question[] = first.map(q => ({ ...q, revision: 3, answer: "new" }));
  rows[0] = { ...rows[0]!, status: "pending", answer: null };
  rows[1] = { ...rows[1]!, status: "dismissed", answer: null };
  const update = indexMessage(rows, "s", deliveryHistory(entries, "p", "s")); assert.ok(update);
  assert.equal(update.records.length, rows.length);
  assert.match(update.content, /Q1: reopened; previous answer withdrawn/);
  assert.match(update.content, /Q2: dismissed without an answer; not approval/);
  assert.match(update.content, /answer revised/);
  assert.equal(indexMessage(rows, "s", deliveryHistory([...entries, persisted(update)], "p", "s")), null);
});

test("newly discovered resolutions do not invent an unobserved previous status", () => {
  const initial = indexMessage([decision(1, {})], "s", empty()); assert.ok(initial);
  const history = deliveryHistory([persisted(initial)], "p", "s");
  const unknown = indexMessage([decision(2, { revision: 5, status: "answered", answer: "yes" })], "s", history); assert.ok(unknown);
  assert.match(unknown.content, /Q2: answered \(revision 5/);
  assert.doesNotMatch(unknown.content, /unanswered → answered/);
  history.versions.set("Q1", { id: "Q1", revision: 2, status: "dismissed" });
  const changed = indexMessage([decision(1, { revision: 3, status: "answered", answer: "yes" })], "s", history); assert.ok(changed);
  assert.match(changed.content, /dismissed → answered/);
});

test("session/project receipts are isolated; persisted history does not require the active branch", () => {
  const rows = [decision(1, {})];
  const update = indexMessage(rows, "s", empty()); assert.ok(update);
  const journal = [persisted(update)];
  assert.equal(indexMessage(rows, "s", deliveryHistory(journal, "p", "s")), null);
  assert.ok(indexMessage(rows, "fork", deliveryHistory(journal, "p", "fork")));
  assert.equal(deliveryHistory(journal, "other-project", "s").initialized, false);
});

test("only complete successful model-facing tool JSON consumes full-delivery receipts", () => {
  const q = decision(1, { status: "answered", answer: "yes", revision: 2 });
  const message = { role: "toolResult", toolName: TOOL_NAME, details: q, content: [{ type: "text", text: JSON.stringify(q) }] };
  assert.deepEqual(fullToolVersion(message, "p"), { id: "Q1", revision: 2, status: "answered" });
  assert.deepEqual(fullToolVersion({ ...message, toolName: LEGACY_TOOL_NAME }, "p"), { id: "Q1", revision: 2, status: "answered" }, "results of the tool's earlier name keep counting");
  assert.equal(fullToolVersion({ ...message, toolName: "another" }, "p"), null);
  const history = deliveryHistory([{ type: "message", message }], "p", "s");
  assert.ok(history.full.has(versionKey(q)));
  assert.equal(indexMessage([q], "s", history), null);
  assert.equal(fullToolVersion({ ...message, isError: true }, "p"), null);
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: "Q1 created" }] }, "p"), null, "idempotent ask details may contain an answer never shown to the model");
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: JSON.stringify({ questions: [q] }) }] }, "p"), null);
  assert.equal(fullToolVersion(message, "another-project"), null);
});

test("own answer notices and tool receipts are distinct from discovery and survive journal replay", () => {
  const q = decision(1, { status: "answered", answer: "yes", revision: 2, sessionId: "s" });
  const entry: JournalEntry = { type: "custom_message", customType: NOTICE_TYPE, details: { ...receipt("p", "s", "full", [q]), id: q.id, revision: q.revision } };
  const history = deliveryHistory([entry], "p", "s");
  assert.ok(history.full.has("Q1:2"));
  assert.equal(history.initialized, false);
  assert.equal(indexMessage([q], "s", history), null);
  assert.equal(deliveryHistory([entry], "p", "fork").full.size, 0);
  assert.throws(() => deliveryHistory([{ ...entry, details: { ...receipt("p", "s", "full", [q]), records: [{}] } }], "p", "s"), /Invalid inbox delivery record/);
});

// The poll and every prompt read the history; a session's journal reaches tens of thousands of entries.
test("the ledger reads the journal once, then only what was appended, and agrees with a scan of the whole journal", () => {
  const entries: JournalEntry[] = [];
  let copies = 0;
  const header = {};
  const journal = { getSessionId: () => "s", getHeader: () => header, getEntryCount: () => entries.length,
    getEntries: () => { copies++; return entries; } } as unknown as JournalSource;
  const ledger = new DeliveryLedger("p", "s");
  const plain = (history: DeliveryHistory) => ({ initialized: history.initialized, settled: history.settled, versions: [...history.versions], full: [...history.full].sort(), outcomes: [...history.outcomes] });
  const outcome = (read: () => DeliveryHistory) => { try { return plain(read()); } catch (error) { return String(error); } };
  const agree = (step: string) => assert.deepEqual(outcome(() => ledger.read(journal)), outcome(() => deliveryHistory(entries, "p", "s")), step);
  agree("empty journal");
  const pending = decision(1, {}), answered = decision(2, { status: "answered", answer: "yes", revision: 2, sessionId: "s" });
  entries.push({ type: "message", message: { role: "user" } }, persisted(indexMessage([pending, answered], "s", empty())!));
  agree("index receipt");
  entries.push({ type: "custom_message", customType: NOTICE_TYPE, details: { ...receipt("p", "s", "full", [answered]), id: answered.id, revision: answered.revision } });
  agree("full notice");
  const read = decision(1, { status: "dismissed", revision: 3 });
  entries.push({ type: "message", message: { role: "toolResult", toolName: TOOL_NAME, details: read, content: [{ type: "text", text: JSON.stringify(read) }] } });
  agree("tool result");
  entries.push({ type: "custom_message", customType: NOTICE_TYPE, details: { ...receipt("another-project", "s", "full", [decision(9, { revision: 4 })]), id: "Q9", revision: 4 } },
    { type: "custom_message", customType: NOTICE_TYPE, details: { ...receipt("p", "fork", "full", [decision(8, { revision: 5 })]), id: "Q8", revision: 5 } });
  agree("another project and another session");
  const before = copies;
  for (let i = 0; i < 50; i++) assert.ok(ledger.read(journal).full.has("Q1:3"));
  assert.equal(copies, before, "an unchanged journal is not read again");
  entries.push({ type: "custom_message", customType: INDEX_TYPE, details: { ...receipt("p", "s", "changes", []), records: [{}] } });
  assert.throws(() => ledger.read(journal), /Invalid inbox delivery record/);
  agree("an invalid receipt is a fault");
  entries.push({ type: "custom_message", customType: NOTICE_TYPE, details: { ...receipt("p", "s", "full", [decision(3, { revision: 2 })]), id: "Q3", revision: 2 } });
  agree("the fault stays: the invalid receipt is still in the journal");
  entries.length = 0;
  agree("a journal that does not continue the one read starts again");
});

test("the index lists operator actions beside questions, by kind and outcome, without their texts", () => {
  const rows: DecisionItem[] = [decision(1, { sessionId: "s" }), action(1, { sessionId: "s" }), decision(2, {}), action(2, {}),
    decision(3, { status: "answered", revision: 2, answer: "SECRET ANSWER" }), action(3, { status: "done", revision: 2, note: "SECRET NOTE" }),
    action(4, { status: "dismissed", revision: 2, note: "SECRET REASON" }), decision(4, { status: "dismissed", revision: 2 }),
    action(5, { sessionId: "s", status: "done", revision: 2 })];
  const update = indexMessage(rows, "s", empty()); assert.ok(update);
  assert.deepEqual(update.content.split("\n").slice(0, -1), [
    "Inbox — same project, index only",
    "Unanswered questions in current session: Q1",
    "Pending operator actions in current session: OA1",
    "Unanswered questions in other sessions: Q2",
    "Pending operator actions in other sessions: OA2",
    "Answered in other sessions: Q3",
    "Done in other sessions: OA3",
    "Dismissed in other sessions: OA4, Q4",
  ]);
  assert.match(update.content.split("\n").at(-1)!, /^Use inbox get <id> for current details; list for overflow\. An index entry is not a delivered answer or report\./);
  assert.doesNotMatch(update.content, /SECRET|OA5/, "this session's resolved items come as notices, not in the index");
  assert.deepEqual(update.records.map((record) => `${record.id}:${record.status}`),
    ["Q1:pending", "OA1:pending", "Q2:pending", "OA2:pending", "Q3:answered", "OA3:done", "OA4:dismissed", "Q4:dismissed"]);
  assert.equal(indexMessage(rows, "s", deliveryHistory([persisted(update)], "p", "s")), null);
});

test("changes of operator actions say what happened to them", () => {
  const first = [action(1, {}), action(2, {}), action(3, { status: "done", revision: 2 }), action(4, { status: "dismissed", revision: 2 })];
  const initial = indexMessage(first, "s", empty()); assert.ok(initial);
  const history = deliveryHistory([persisted(initial)], "p", "s");
  const rows = [action(1, { status: "done", revision: 2, note: "SECRET NOTE" }), action(2, { status: "dismissed", revision: 2 }),
    action(3, { status: "done", revision: 3, note: "SECRET NOTE" }), action(4, { status: "pending", revision: 3 }), action(5, { status: "done", revision: 4 })];
  const update = indexMessage(rows, "s", history); assert.ok(update);
  assert.match(update.content, /^Inbox changed — index only\n/);
  assert.match(update.content, /OA1: pending → reported done \(revision 2; origin: other session\)/);
  assert.match(update.content, /OA2: dismissed; not performed, not approval/);
  assert.match(update.content, /OA3: report revised/);
  assert.match(update.content, /OA4: reopened; previous report withdrawn/);
  assert.match(update.content, /OA5: reported done \(revision 4/);
  assert.doesNotMatch(update.content, /SECRET/);
});

test("an action closed on its marker is listed as that, and as a report once somebody reported on it", () => {
  const initial = indexMessage([action(1, { marker: "/x/job.done" }), action(2, { marker: "/x/other.done" })], "s", empty()); assert.ok(initial);
  const history = deliveryHistory([persisted(initial)], "p", "s");
  const closed = indexMessage([action(1, { marker: "/x/job.done", status: "done", revision: 2, closedOnMarker: true }), action(2, { marker: "/x/other.done", status: "done", revision: 3, note: "SECRET NOTE" })], "s", history);
  assert.ok(closed);
  assert.match(closed.content, /OA1: closed on its completion marker; nobody reported it \(revision 2; origin: other session\)/);
  assert.match(closed.content, /OA2: pending → reported done \(revision 3; origin: other session\)/);
  assert.doesNotMatch(closed.content, /SECRET|job\.done/);
  const first = indexMessage([action(3, { marker: "/x/third.done", status: "done", revision: 2, closedOnMarker: true })], "s", empty()); assert.ok(first);
  assert.match(first.content, /^Inbox — same project, index only\nDone in other sessions: OA3\n/);
});

test("a tool result counts as a full reading of an action only as the complete JSON of that action", () => {
  const a = action(1, { status: "done", revision: 2, note: "Merged." });
  const message = { role: "toolResult", toolName: TOOL_NAME, details: a, content: [{ type: "text", text: JSON.stringify(a) }] };
  assert.deepEqual(fullToolVersion(message, "p"), { id: "OA1", revision: 2, status: "done" });
  assert.ok(deliveryHistory([{ type: "message", message }], "p", "s").full.has("OA1:2"));
  const summary = { id: a.id, kind: a.kind, request: a.request, status: a.status, revision: a.revision, project: "p" };
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: JSON.stringify(summary) }] }, "p"), null, "a list row is not the item");
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: JSON.stringify({ ...a, id: "Q1" }) }] }, "p"), null, "an action under a question's id");
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: JSON.stringify({ ...decision(1, {}), id: "OA1" }) }] }, "p"), null, "a question under an action's id");
  assert.equal(fullToolVersion({ ...message, content: [{ type: "text", text: JSON.stringify({ ...a, status: "answered" }) }] }, "p"), null, "a status of the other kind");
});

test("a recorded version names an item of either kind with a status of its kind", () => {
  assert.deepEqual(itemVersion({ id: "OA12", revision: 3, status: "done", extra: 1 }), { id: "OA12", revision: 3, status: "done" });
  assert.deepEqual(itemVersion({ id: "Q1", revision: 1, status: "pending" }), { id: "Q1", revision: 1, status: "pending" });
  for (const value of [{ id: "Q1", revision: 1, status: "done" }, { id: "OA1", revision: 1, status: "answered" }, { id: "OA0", revision: 1, status: "done" },
    { id: "oa1", revision: 1, status: "done" }, { id: "OA1", revision: 0, status: "done" }, { id: "OA1", revision: 1.5, status: "done" }, { id: "X1", revision: 1, status: "pending" }, null, "OA1"]) {
    assert.equal(itemVersion(value), null, JSON.stringify(value));
  }
});

// Sessions that ran the extension under its earlier name hold receipts under the earlier message types.
test("receipts written under the earlier names keep counting", () => {
  const rows = [decision(1, {}), decision(2, { sessionId: "s", status: "answered", revision: 2, answer: "yes" })];
  const index = indexMessage(rows, "s", empty()); assert.ok(index);
  const notice: JournalEntry = { type: "custom_message", customType: LEGACY_NOTICE_TYPE, details: { ...receipt("p", "s", "full", [rows[1]!]), id: "Q2", revision: 2 } };
  const history = deliveryHistory([persisted(index, LEGACY_INDEX_TYPE), notice], "p", "s");
  assert.equal(history.initialized, true);
  assert.ok(history.full.has("Q2:2"));
  assert.equal(indexMessage(rows, "s", history), null);
  const unversioned: JournalEntry = { type: "custom_message", customType: LEGACY_NOTICE_TYPE, details: { project: "p", id: "Q7", revision: 4 } };
  assert.ok(deliveryHistory([unversioned], "p", "s").full.has("Q7:4"), "notices from before receipts carried a version");
  assert.equal(deliveryHistory([{ ...notice, customType: "another-extension" }], "p", "s").full.size, 0);
});

// Specified by the user (inbox Q534 of project ponygirls): what the first request sent in a notice's place stays for the session.
const outcomeEntry = (data: unknown): JournalEntry => ({ type: "custom", customType: OUTCOME_TYPE, data });

test("the outcomes of a session's notices are read from its journal, and those of other sessions and projects are not", () => {
  const entries = [
    outcomeEntry(outcomeRecord("p", "s", { id: "Q1", revision: 2 }, { kind: "current" })),
    outcomeEntry(outcomeRecord("p", "s", { id: "Q1", revision: 3, hasActivity: true }, { kind: "superseded", content: "superseded text" })),
    outcomeEntry(outcomeRecord("p", "s", { id: "OA4", revision: 2 }, { kind: "read" })),
    outcomeEntry(outcomeRecord("p", "parent", { id: "Q7", revision: 2 }, { kind: "current" })),
    outcomeEntry(outcomeRecord("other-project", "s", { id: "Q8", revision: 2 }, { kind: "current" })),
    { type: "custom", customType: "another-extension", data: { kind: "current" } },
  ];
  assert.deepEqual([...deliveryHistory(entries, "p", "s").outcomes], [
    ["Q1:2", { kind: "current" }],
    ["Q1:3:activity", { kind: "superseded", content: "superseded text" }],
    ["OA4:2", { kind: "read" }],
  ]);
  assert.deepEqual([...deliveryHistory(entries, "p", "parent").outcomes.keys()], ["Q7:2"]);
  // An outcome is no receipt: it says nothing about what was delivered.
  assert.equal(deliveryHistory(entries, "p", "s").full.size, 0);
  // The ledger agrees with the scan, also for what is appended after its first reading.
  const journaled: JournalEntry[] = entries.slice(0, 2);
  const header = {};
  const journal = { getSessionId: () => "s", getHeader: () => header, getEntryCount: () => journaled.length, getEntries: () => journaled } as unknown as JournalSource;
  const ledger = new DeliveryLedger("p", "s");
  assert.deepEqual([...ledger.read(journal).outcomes.keys()], ["Q1:2", "Q1:3:activity"]);
  journaled.push(...entries.slice(2));
  assert.deepEqual(ledger.read(journal), deliveryHistory(entries, "p", "s"));
});

test("a notice is decided once: a second record of it changes nothing", () => {
  const entries = [
    outcomeEntry(outcomeRecord("p", "s", { id: "Q1", revision: 2 }, { kind: "unverified", content: "first" })),
    outcomeEntry(outcomeRecord("p", "s", { id: "Q1", revision: 2 }, { kind: "current" })),
  ];
  assert.deepEqual([...deliveryHistory(entries, "p", "s").outcomes], [["Q1:2", { kind: "unverified", content: "first" }]]);
});

test("an outcome record of this session that this version did not write is a fault, like an invalid receipt", () => {
  const good = outcomeRecord("p", "s", { id: "Q1", revision: 2 }, { kind: "superseded", content: "text" });
  for (const [what, data] of [
    ["an unknown kind", { ...good, kind: "withdrawn" }],
    ["a text that is none", { ...good, content: 7 }],
    ["a replaced notice without its text", { ...good, content: undefined }],
    ["a notice left out, with a text", { ...good, kind: "read" }],
    ["a revision that is none", { ...good, revision: 0 }],
    ["an id of no item", { ...good, id: "X1" }],
    ["another version of the record", { ...good, version: 2 }],
  ] as const) {
    assert.throws(() => deliveryHistory([outcomeEntry(data)], "p", "s"), /Invalid inbox notice outcome/, what);
    assert.equal(deliveryHistory([outcomeEntry(data)], "p", "another").outcomes.size, 0, `${what}: not this session's`);
  }
});

test("the version a notice is about is read from its details, or it has none", () => {
  assert.deepEqual(noticeVersion({ id: "Q3", revision: 2, status: "answered", project: "p" }), { id: "Q3", revision: 2 });
  assert.deepEqual(noticeVersion({ id: "OA12", revision: 5, hasActivity: true }), { id: "OA12", revision: 5, hasActivity: true });
  for (const details of [null, undefined, "Q3", [], {}, { id: "Q3" }, { id: 3, revision: 2 }, { id: "Q3", revision: "2" }, { id: "Q3", revision: 1.5 },
    { id: "Q3", revision: 0 }, { id: "q3", revision: 2 }, { id: "Q03", revision: 2 }, { id: "Q3", revision: 2, hasActivity: false }]) {
    assert.equal(noticeVersion(details), null, JSON.stringify(details));
  }
});

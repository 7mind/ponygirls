import assert from "node:assert/strict";
import { test } from "node:test";
import { completeInboxArguments } from "../src/complete.ts";
import type { Answer, InboxItem, OperatorAction, Question } from "../src/store.ts";

const base = { project: "p", context: "", revision: 1, createdAt: "", updatedAt: "", sessionId: "s", toolCallId: "t", activity: [] };
const question = (number: number, status: Question["status"], text: string): Question => ({
  ...base, kind: "question", id: `Q${number}`, number, question: text, options: [], recommended: [], recommendation: "", status,
  answer: status === "answered" ? "yes" : null,
});
const action = (number: number, status: OperatorAction["status"], text: string): OperatorAction => ({
  ...base, kind: "action", id: `OA${number}`, number, request: text, instructions: "", marker: null, status, note: null, closedOnMarker: false,
});
const ITEMS: InboxItem[] = [question(1, "pending", "Use a\nshared kit?"), action(1, "pending", "Merge the\nrequest"), question(2, "answered", "Collapse prompts?"),
  action(2, "done", "Log in"), question(3, "dismissed", "Old\x1b[31m one"), action(3, "dismissed", "Ask for quota")];
const plain = (text: string): string => text.replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, "");
const values = (prefix: string): string[] | null => completeInboxArguments(prefix, ITEMS, plain)?.map((item) => item.value) ?? null;

test("first position: the verbs, then every item id", () => {
  assert.deepEqual(values("")!.filter((value) => !value.endsWith(" ")), ITEMS.map((item) => item.id));
  assert.deepEqual(values("q"), ["Q1", "Q2", "Q3"]);
  assert.deepEqual(values("oa"), ["OA1", "OA2", "OA3"]);
  assert.deepEqual(values("re"), ["reopen "]);
  assert.deepEqual(values("d"), ["done ", "dismiss "]);
});

test("after a verb only the items it applies to are offered", () => {
  assert.deepEqual(values("answer "), ["answer Q1 "]);
  assert.deepEqual(values("done "), ["done OA1 "], "a note may follow");
  assert.deepEqual(values("dismiss "), ["dismiss Q1", "dismiss OA1", "dismiss Q2", "dismiss OA2"]);
  assert.deepEqual(values("REOPEN q"), ["REOPEN Q2", "REOPEN Q3"]);
  assert.deepEqual(values("reopen o"), ["reopen OA2", "reopen OA3"]);
});

test("follow-up targets all items, blocking targets open items, and unblocking targets blocked items", () => {
  const viewed: Answer = { ...base, kind: "answer", id: "A1", number: 1, question: "Why?", answer: "So.", entryId: null, status: "viewed" };
  const items = [...ITEMS, question(4, "blocked", "Waiting?"), action(4, "blocked", "Wait"), viewed];
  const offered = (verb: string) => completeInboxArguments(verb + " ", items, plain)!.map((item) => item.value);
  for (const verb of ["follow-up", "comment"]) assert.deepEqual(offered(verb), items.map((item) => `${verb} ${item.id} `));
  assert.deepEqual(offered("block"), ["block Q1 ", "block OA1 ", "block Q4 ", "block OA4 "]);
  assert.deepEqual(offered("unblock"), ["unblock Q4", "unblock OA4"]);
  assert.deepEqual(offered("answer"), ["answer Q1 ", "answer Q4 "]);
  assert.deepEqual(offered("done"), ["done OA1 ", "done OA4 "]);
  assert.deepEqual(offered("reopen"), ["reopen Q2", "reopen OA2", "reopen Q3", "reopen OA3"]);
});

test("answer text, a note and anything after a complete form is free text", () => {
  assert.equal(values("answer Q1 "), null);
  assert.equal(values("answer Q1 because"), null);
  assert.equal(values("done OA1 merged"), null);
  assert.equal(values("dismiss Q1 "), null);
  assert.equal(values("Q1 "), null);
});

test("descriptions are single-line and free of control sequences", () => {
  const items = completeInboxArguments("", ITEMS, plain)!;
  assert.equal(items.find((item) => item.label === "Q1")!.description, "[pending] Use a shared kit?");
  assert.equal(items.find((item) => item.label === "OA1")!.description, "[pending] Merge the request");
  assert.equal(items.find((item) => item.label === "Q3")!.description, "[dismissed] Old[31m one");
});

test("viewed and unread are offered for the answers they apply to", () => {
  const answer = (number: number, status: Answer["status"], text: string | null): Answer => ({
    ...base, kind: "answer", id: `A${number}`, number, question: `Why ${number}?`, answer: text, entryId: null, status,
  });
  const answers: InboxItem[] = [answer(1, "asked", null), answer(2, "unread", "So."), answer(3, "viewed", "So."), answer(4, "viewed", null)];
  const offered = (prefix: string) => completeInboxArguments(prefix, answers, plain)?.map((item) => item.value) ?? null;
  assert.deepEqual(offered("viewed "), ["viewed A1", "viewed A2"], "an asked entry can be set aside");
  assert.deepEqual(offered("unread "), ["unread A3"], "an entry set aside unanswered cannot become unread");
  assert.equal(offered("dismiss "), null, "answers are not dismissed");
});

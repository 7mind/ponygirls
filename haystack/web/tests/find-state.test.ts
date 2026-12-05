import assert from "node:assert/strict";
import { test } from "node:test";
import type { Evidence, FindAnswer } from "../src/api.ts";
import { BY_RELEVANCE, DEFAULT_SORT, type BrowseState, type ListOrder } from "../src/browse-state.ts";
import {
  afterRefusal, cardRevision, changedSince, EMBEDDING_FAILED, excerptParts, findQuery, lexicalNotice, liveChange, loadedCounter, modeLine, NOT_CONFIGURED, PAGE_SIZE, pendingNotice,
  refreshLimit, rowEvidenceLabel, shortScore, shownSort,
} from "../src/find-state.ts";

// Behavioral-Active-Blackbox-Atomic: what a view sends and how it words an answer, without browser or network.
// Specification: docs/drafts/20261204-2350-haystack-find-spec.md, R41, R42, R45.
const state = (query: string, order: ListOrder): BrowseState => ({ query, order, migrationError: null });
const title: ListOrder = { kind: "column", sort: { field: "title", direction: "asc" } };
const hybrid: FindAnswer = { mode: "Hybrid", defaulted: true, fallbackReason: undefined, relevanceOrdered: true, total: 41, nearestPerText: 100, pending: 0 };
const noText: FindAnswer = { mode: undefined, defaulted: false, fallbackReason: undefined, relevanceOrdered: false, total: undefined, nearestPerText: undefined, pending: 0 };
const words: Evidence = { kind: "Words", field: "description", pointer: "/description", revision: 4, excerpt: "steps for the rollback of a failed deploy", cutBefore: true, cutAfter: true,
  marks: [{ start: 14, end: 22 }, { start: 28, end: 34 }] };
const meaning: Evidence = { kind: "Meaning", field: "title", pointer: "/title", revision: 4, excerpt: "Staging deploys: how to roll back", cutBefore: false, cutAfter: false, marks: [] };

test("J1: every request carries the applied text exactly, the route's column and the relevance preference (R41)", () => {
  assert.deepEqual(findQuery(state("  type:fact  rollback ", BY_RELEVANCE), PAGE_SIZE, undefined),
    { query: "  type:fact  rollback ", limit: 20, cursor: undefined, sort: DEFAULT_SORT, preferRelevance: true }, "no column in force: relevance is preferred, Modified is the column order");
  assert.deepEqual(findQuery(state("deploy", title), PAGE_SIZE, "opaque"),
    { query: "deploy", limit: 20, cursor: "opaque", sort: { field: "title", direction: "asc" }, preferRelevance: false }, "a column is never relevance");
  assert.deepEqual(findQuery(state("deploy", { kind: "column", sort: DEFAULT_SORT }), PAGE_SIZE, undefined),
    { query: "deploy", limit: 20, cursor: undefined, sort: DEFAULT_SORT, preferRelevance: false }, "Result order: Modified");
});

test("J1: a loaded chain is reloaded in pages of up to 100, one limit for the whole chain", () => {
  assert.equal(PAGE_SIZE, 20);
  assert.equal(refreshLimit(20), 20);
  assert.equal(refreshLimit(60), 60);
  assert.equal(refreshLimit(250), 100);
});

test("J1: a refusal with a fixed reason: a query with a directive is refused in its mode; a later page of one without is refused as it is, and nothing is asked by itself; nothing else is expected (R41)", () => {
  assert.deepEqual(afterRefusal("mode:semantic rollback of a failed deploy", false), { kind: "refused", mode: "semantic" });
  assert.deepEqual(afterRefusal("deploy MODE:Hybrid", true), { kind: "refused", mode: "hybrid" }, "also on a later page: its rows stay");
  assert.deepEqual(afterRefusal("rollback of a failed deploy", true), { kind: "continuation" }, "shown under the loaded rows: the reader searches again, nothing restarts by itself");
  assert.deepEqual(afterRefusal("rollback of a failed deploy", false), { kind: "outage" }, "the server answers a first page without a directive lexically");
  assert.deepEqual(afterRefusal('"mode:semantic" deploy', true), { kind: "continuation" }, "a phrase is no directive");
});

test("J1: a relevance-ordered answer is announced, never reloaded, on a live change; a column-ordered first page at the top reloads in place (R42)", () => {
  const changed = true;
  assert.equal(liveChange(hybrid, false, BY_RELEVANCE, true, 20, changed), "announce");
  assert.equal(liveChange({ ...hybrid, mode: "Lexical", nearestPerText: undefined }, false, BY_RELEVANCE, true, 3, changed), "announce", "whatever the mode");
  assert.equal(liveChange(null, false, BY_RELEVANCE, true, 0, changed), "announce", "a search in flight may be answered in relevance order");
  assert.equal(liveChange(null, true, BY_RELEVANCE, true, 0, changed), "reload", "a search that failed holds no answer: it is asked again, as a list is today");
  assert.equal(liveChange(noText, false, BY_RELEVANCE, true, 20, changed), "reload", "no search text: the list is in column order");
  assert.equal(liveChange({ ...hybrid, relevanceOrdered: false, total: undefined }, false, title, true, 20, changed), "reload");
  assert.equal(liveChange(null, false, title, true, 0, changed), "reload", "a column is never relevance");
  assert.equal(liveChange(null, true, title, true, 0, changed), "reload", "a failed column list tries again, as before");
  assert.equal(liveChange(noText, false, BY_RELEVANCE, false, 20, changed), "announce", "scrolled, as before");
  assert.equal(liveChange(noText, false, BY_RELEVANCE, true, 40, changed), "announce", "extended, as before");
});

test("J1: a resynchronisation of a connection that stayed live announces nothing on a relevance-ordered answer; a column-ordered list reloads as before", () => {
  const replaced = false;
  assert.equal(liveChange(hybrid, false, BY_RELEVANCE, true, 20, replaced), "ignore", "no change was missed: nothing is said to have changed");
  assert.equal(liveChange(hybrid, false, BY_RELEVANCE, false, 60, replaced), "ignore");
  assert.equal(liveChange(null, false, BY_RELEVANCE, true, 0, replaced), "ignore");
  assert.equal(liveChange(noText, false, BY_RELEVANCE, true, 20, replaced), "reload");
  assert.equal(liveChange(noText, false, BY_RELEVANCE, false, 20, replaced), "announce");
  assert.equal(liveChange(null, false, title, true, 0, replaced), "reload");
  // A view without an answer because its request failed asks again at every event, whatever its query.
  assert.equal(liveChange(null, true, BY_RELEVANCE, true, 0, replaced), "reload");
  assert.equal(liveChange(null, true, title, true, 0, replaced), "reload");
  assert.equal(liveChange(null, true, BY_RELEVANCE, false, 0, replaced), "reload", "also when the reader has scrolled: nothing is announced");
  assert.equal(liveChange(null, true, title, false, 0, true), "reload");
});

test("J1: a retained answer shown again counts the events that qualify for its announcement, not every resynchronisation (R42)", () => {
  const kept = { version: 4, changes: 2 };
  assert.equal(changedSince(hybrid, kept, { version: 6, changes: 2 }), false, "connections that stayed live were replaced: no change was missed");
  assert.equal(changedSince(hybrid, kept, { version: 5, changes: 3 }), true, "a record changed, or the connection was lost for a time");
  assert.equal(changedSince(hybrid, kept, kept), false);
  assert.equal(changedSince(noText, kept, { version: 6, changes: 2 }), true, "a column-ordered list counts every event, as before");
  assert.equal(changedSince(noText, kept, kept), false);
  assert.equal(changedSince(null, kept, { version: 9, changes: 5 }), false, "cards before a query is applied show nothing that changed");
});

test("J1: the mode line names the mode that answered, whether the query named it, and what it selects", () => {
  assert.deepEqual(modeLine(hybrid), { mode: "hybrid", origin: "default", rule: "records containing every word, and the 100 nearest in meaning" });
  assert.deepEqual(modeLine({ ...hybrid, nearestPerText: 3 }), { mode: "hybrid", origin: "default", rule: "records containing every word, and the 3 nearest in meaning" });
  assert.deepEqual(modeLine({ ...hybrid, mode: "Semantic", defaulted: false }), { mode: "semantic", origin: "chosen", rule: "the 100 nearest in meaning" });
  assert.deepEqual(modeLine({ ...hybrid, mode: "Lexical", defaulted: false, nearestPerText: undefined }), { mode: "lexical", origin: "chosen", rule: "records containing every word" });
  assert.deepEqual(modeLine({ ...hybrid, mode: "Lexical", fallbackReason: NOT_CONFIGURED, nearestPerText: undefined }), { mode: "lexical", origin: "default", rule: "records containing every word" },
    "a defaulted lexical answer has its mode line beside the notice");
  assert.equal(modeLine(noText), null, "no search text: no mode");
  assert.throws(() => modeLine({ ...hybrid, nearestPerText: undefined }), /nearest/);
});

test("J1: the notices are the server's reason and count in the dashboard's words", () => {
  assert.equal(lexicalNotice(NOT_CONFIGURED), "Hybrid search is not available on this server: semantic retrieval is not configured; lexical-only capability; showing lexical results");
  assert.equal(lexicalNotice(EMBEDDING_FAILED), "Hybrid search is not available on this server: query embedding failed; showing lexical results");
  assert.equal(pendingNotice(3), "3 records are not yet indexed for semantic search; results may be incomplete");
  assert.equal(pendingNotice(1), "1 record is not yet indexed for semantic search; results may be incomplete");
});

test("J1: the counter is from the total and the loaded rows in relevance order, else from the loaded rows and whether more follow", () => {
  assert.equal(loadedCounter(20, true, hybrid), "41 records · 20 loaded");
  assert.equal(loadedCounter(1, true, { ...hybrid, total: 1 }), "1 record · 1 loaded");
  assert.equal(loadedCounter(41, false, hybrid), "All 41 records loaded");
  assert.equal(loadedCounter(20, true, noText), "20 loaded · more available");
  assert.equal(loadedCounter(3, false, noText), "All 3 records loaded");
  assert.equal(loadedCounter(1, false, noText), "All 1 record loaded");
});

test("the counter says that all records are loaded only when the last page names as many as are loaded", () => {
  // Pages are live views (haystack/docs/query.md, paging): a record inserted behind the cursor while the chain was read is
  // missed, and the last page's total counts it.
  assert.equal(loadedCounter(41, false, { ...hybrid, total: 42 }), "42 records · 41 loaded", "the end of the chain is not all the query selects");
  assert.equal(loadedCounter(1, false, { ...hybrid, total: 2 }), "2 records · 1 loaded");
  assert.equal(loadedCounter(41, false, { ...hybrid, total: 41 }), "All 41 records loaded");
  assert.equal(loadedCounter(40, true, { ...hybrid, total: 42 }), "42 records · 40 loaded", "while more follow, as before");
  // A loaded record left the result while the chain was read (deleted, or it no longer matches): the last page's total is without it.
  assert.equal(loadedCounter(21, false, { ...hybrid, total: 20 }), "20 records · 21 loaded", "not all the loaded ones are records of the result");
  assert.equal(loadedCounter(2, false, { ...hybrid, total: 1 }), "1 record · 2 loaded");
  assert.equal(loadedCounter(21, true, { ...hybrid, total: 20 }), "20 records · 21 loaded", "while more follow, as before");
});

test("J1: the table header marks a column only while the answer is in column order", () => {
  assert.equal(shownSort(BY_RELEVANCE, hybrid), null);
  assert.deepEqual(shownSort(BY_RELEVANCE, noText), DEFAULT_SORT, "no search text: Modified, newest first");
  assert.deepEqual(shownSort(BY_RELEVANCE, null), DEFAULT_SORT, "while loading: the column the request names");
  assert.deepEqual(shownSort(title, { ...hybrid, relevanceOrdered: false, total: undefined }), { field: "title", direction: "asc" });
  assert.deepEqual(shownSort(title, null), { field: "title", direction: "asc" });
});

test("J1: an evidence entry is drawn with its ellipses and its marked ranges (R45)", () => {
  assert.deepEqual(excerptParts(words), [
    { text: "…steps for the ", marked: false }, { text: "rollback", marked: true }, { text: " of a ", marked: false }, { text: "failed", marked: true }, { text: " deploy…", marked: false },
  ]);
  assert.deepEqual(excerptParts(meaning), [{ text: "Staging deploys: how to roll back", marked: false }]);
  assert.deepEqual(excerptParts({ ...words, excerpt: "deploy", cutBefore: false, cutAfter: false, marks: [{ start: 0, end: 6 }] }), [{ text: "deploy", marked: true }], "one tag is one entry");
  assert.deepEqual(excerptParts({ ...words, excerpt: "a🐎b", cutBefore: false, cutAfter: true, marks: [{ start: 1, end: 3 }] }),
    [{ text: "a", marked: false }, { text: "🐎", marked: true }, { text: "b…", marked: false }], "ranges are UTF-16 units");
  assert.deepEqual(excerptParts({ ...words, excerpt: "ab", cutBefore: false, cutAfter: false, marks: [{ start: 0, end: 1 }, { start: 1, end: 2 }] }),
    [{ text: "a", marked: true }, { text: "b", marked: true }], "adjacent marks stay two");
});

test("J1: a row names where its first entry matched; a Meaning entry of an earlier revision says so in the row and on the card (R45)", () => {
  assert.equal(rowEvidenceLabel(words, 4), "Words · description");
  assert.equal(rowEvidenceLabel(meaning, 4), "Meaning · title");
  assert.equal(rowEvidenceLabel({ ...words, field: "fields", pointer: "/procedure/steps/2" }, 4), "Words · fields /procedure/steps/2");
  assert.equal(rowEvidenceLabel({ ...words, field: "fields", pointer: "" }, 4), "Words · fields");
  assert.equal(rowEvidenceLabel({ ...words, field: "tags", pointer: "/tags/1" }, 4), "Words · tags");
  assert.equal(rowEvidenceLabel({ ...meaning, field: "description", revision: 3 }, 4), "Meaning · description · revision 3");
  assert.equal(cardRevision(meaning, 4), "revision 4");
  assert.equal(cardRevision({ ...meaning, revision: 3 }, 4), "revision 3 · the current revision is 4");
  assert.equal(cardRevision(words, 4), null, "words are those of the current revision");
});

test("J1: the score is the answer's decimal text, cut to four fractional digits", () => {
  assert.equal(shortScore("0.032522474881015335801163405606"), "0.0325");
  assert.equal(shortScore("0.016393442622950819672131147541"), "0.0163", "cut, not rounded");
  assert.equal(shortScore("1.016393442622950819672131147542"), "1.0163");
  assert.equal(shortScore("0.000000000000000000000000000000"), "0.0000");
  assert.throws(() => shortScore("0.03"), /score/);
  assert.throws(() => shortScore("3.2e-2"), /score/);
});

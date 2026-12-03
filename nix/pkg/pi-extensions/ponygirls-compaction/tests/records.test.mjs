// Statistics from synthetic branches: Pi's compaction entries alone, with attempt records, failures and aborts.
import assert from "node:assert/strict";
import test from "node:test";
import { formatFileOperations } from "@earendil-works/pi-coding-agent";
import { ATTEMPT_TYPE, ERROR_TEXT_LIMIT, branchStatistics, cutErrorText, lastAutomaticFailure, readAttemptRecord, requestCount, summarySizes, tokensIn, usageFacts } from "../src/records.ts";
import { attemptEntry, compactionEntry, longBranch, recordedCompaction, summaryWith, usage } from "./fixtures.mjs";

const HOUR = 3600000;
const T0 = Date.UTC(2026, 11, 1, 0, 0, 0);

test("an empty branch has no statistics and no failure", () => {
  const statistics = branchStatistics([]);
  assert.deepEqual({ ...statistics, attempts: statistics.attempts.length },
    { attempts: 0, compactions: 0, failed: 0, aborted: 0, cutOffRetries: 0, costOk: 0, costFailed: 0, durationMs: 0, summaryChars: null, last: null, lastOk: null, failing: null, unreadable: 0 });
  assert.equal(lastAutomaticFailure([]), false);
});

test("Pi's compaction entries alone: sizes, usage and cost, but no trigger, no duration and no failures", () => {
  const branch = [
    { type: "message", id: "m1", parentId: null, timestamp: new Date(T0).toISOString(), message: { role: "user", content: "hello", timestamp: T0 } },
    compactionEntry(T0 + HOUR, 30000, 1100, { usage: usage({ tokensIn: 700000, output: 20000, reasoning: 5000, cost: 4.5 }) }),
    compactionEntry(T0 + 2 * HOUR, 60000, 2000, { usage: usage({ tokensIn: 710000, output: 30000, cost: 5.25 }) }),
    compactionEntry(T0 + 3 * HOUR, 50000, 2500),
  ];
  const statistics = branchStatistics(branch);
  assert.equal(statistics.compactions, 3);
  assert.deepEqual([statistics.failed, statistics.aborted, statistics.cutOffRetries, statistics.durationMs], [0, 0, 0, 0]);
  assert.equal(statistics.costOk, 9.75);
  assert.deepEqual(statistics.summaryChars, { first: 31100, peak: 62000, now: 52500 });
  assert.deepEqual(statistics.attempts.map((attempt) => [attempt.ordinal, attempt.recorded, attempt.trigger, attempt.startedAt, attempt.endedAt]),
    [[1, false, null, null, T0 + HOUR], [2, false, null, null, T0 + 2 * HOUR], [3, false, null, null, T0 + 3 * HOUR]]);
  assert.deepEqual(statistics.attempts[0].usage, { input: 1000, output: 20000, cacheRead: 619000, cacheWrite: 80000, reasoning: 5000, cost: 4.5 });
  assert.equal(statistics.attempts[1].usage.reasoning, null, "a provider that reports no thinking tokens");
  assert.equal(statistics.attempts[2].usage, null, "an entry of a Pi that stored no usage");
  assert.equal(tokensIn(statistics.attempts[0].usage), 700000, "tokens in: input, cache read and cache write");
  assert.equal(statistics.last, statistics.attempts[2]);
  assert.equal(statistics.lastOk, statistics.attempts[2]);
  assert.equal(statistics.failing, null);
});

test("a record joins Pi's entry and adds what the entry lacks", () => {
  const [entry, record] = recordedCompaction(T0 + HOUR, 624000, 83000, 11100, { usage: usage({ tokensIn: 781000, output: 66404, reasoning: 25377, cost: 8.9 }) },
    { lengthRetries: 1, splitTurn: true });
  const statistics = branchStatistics([entry, record]);
  assert.equal(statistics.attempts.length, 1, "one attempt, not two");
  const [attempt] = statistics.attempts;
  assert.deepEqual([attempt.ordinal, attempt.recorded, attempt.trigger, attempt.startedAt, attempt.endedAt, attempt.lengthRetries, attempt.splitTurn],
    [1, true, "threshold", T0 + HOUR - 624000, T0 + HOUR, 1, true]);
  assert.deepEqual(attempt.summary, { modelChars: 83000, listChars: 11100 });
  assert.equal(attempt.model.id, "wide-1");
  assert.deepEqual([statistics.durationMs, statistics.cutOffRetries, statistics.costOk], [624000, 1, 8.9]);
  assert.equal(requestCount(attempt), 3, "a split turn takes two requests, the cut-off retry one more");
});

test("failed and aborted attempts come from records; an automatic failure is the reason for attention until a compaction follows", () => {
  const { beforeFailure, failing, whole } = longBranch();
  assert.equal(branchStatistics(beforeFailure).failing, null);
  assert.equal(lastAutomaticFailure(beforeFailure), false);

  const failed = branchStatistics(failing);
  assert.deepEqual([failed.compactions, failed.failed, failed.aborted, failed.cutOffRetries], [11, 1, 0, 1]);
  assert.equal(failed.failing, failed.last);
  assert.deepEqual([failed.failing.outcome, failed.failing.stopReason, failed.failing.ordinal, failed.failing.resumeAtTokens], ["failed", "length", null, 928000]);
  assert.equal(failed.lastOk.ordinal, 11);
  assert.equal(failed.costFailed, 20.05);
  assert.equal(requestCount(failed.failing), null, "a failure after a cut-off answer had at least two requests");
  assert.equal(lastAutomaticFailure(failing), true);

  const done = branchStatistics(whole);
  assert.deepEqual([done.compactions, done.failed, done.aborted, done.cutOffRetries], [12, 1, 1, 1]);
  assert.equal(done.failing, null, "a compaction since the failure ends it");
  assert.equal(lastAutomaticFailure(whole), false);
  assert.deepEqual(done.attempts.slice(-4).map((attempt) => [attempt.ordinal, attempt.outcome, attempt.trigger]),
    [[11, "ok", "threshold"], [null, "failed", "threshold"], [null, "aborted", "manual"], [12, "ok", "threshold"]]);
  assert.deepEqual(done.summaryChars, { first: 31100, peak: 222000, now: 94100 });
  assert.equal(done.durationMs, (19 * 60 + 23 + 24 * 60 + 6 + 3 + 10 * 60 + 24) * 1000);
  assert.equal(requestCount(done.lastOk), 1);
});

test("an aborted attempt and a failed /compact do not ask for attention; a failed overflow recovery does", () => {
  const ok = compactionEntry(T0, 1000, 0);
  const abortedAuto = attemptEntry({ endedAt: T0 + 1000, outcome: "aborted" });
  const failedManual = attemptEntry({ endedAt: T0 + 2000, outcome: "failed", trigger: "manual", stopReason: "error", error: "Compaction failed: 400" });
  const failedOverflow = attemptEntry({ endedAt: T0 + 3000, outcome: "failed", trigger: "overflow", stopReason: "error" });
  for (const [branch, failing] of [[[ok, abortedAuto], false], [[ok, failedManual], false], [[ok, abortedAuto, failedManual], false], [[ok, failedOverflow], true],
    [[ok, failedOverflow, abortedAuto, failedManual], true], [[failedOverflow, ok], false], [[failedOverflow, ...recordedCompaction(T0 + 5000, 1000, 10, 0, {}, { trigger: "manual" })], false]]) {
    assert.equal(branchStatistics(branch).failing !== null, failing);
    assert.equal(lastAutomaticFailure(branch), failing, "the badge's short reading agrees with the statistics");
  }
});

test("the file lists Pi appended are found exactly; a copy the model wrote is model text", () => {
  const lists = formatFileOperations(["a.ts", "b.ts"], ["c.ts"]);
  const details = { readFiles: ["a.ts", "b.ts"], modifiedFiles: ["c.ts"] };
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${lists}`, details }), { modelChars: 12, listChars: lists.length });
  // The model copied the lists of the previous summary into its text; Pi appended the current ones after them.
  const copied = "\n\n<read-files>\nold.ts\n</read-files>";
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${copied}${lists}`, details }), { modelChars: 12 + copied.length, listChars: lists.length });
  // Text of the same shape at the end that is not what Pi would append for these details.
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${copied}`, details }), { modelChars: 12 + copied.length, listChars: 0 });
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${lists}`, details: { readFiles: [], modifiedFiles: [] } }), { modelChars: 12 + lists.length, listChars: 0 });
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${lists}` }), { modelChars: 12 + lists.length, listChars: 0 }, "no details: nothing was appended");
  assert.deepEqual(summarySizes({ summary: `## Goal\ntext${lists}`, details, fromHook: true }), { modelChars: 12 + lists.length, listChars: 0 }, "an extension's summary has no lists of Pi");
  assert.deepEqual(summarySizes({ summary: `x${lists}`, details: { readFiles: "a.ts", modifiedFiles: [] } }), { modelChars: 1 + lists.length, listChars: 0 }, "details of another shape");
  const exact = summaryWith(83000, 11100);
  assert.deepEqual([exact.summary.length, summarySizes(exact)], [94100, { modelChars: 83000, listChars: 11100 }]);
});

test("usage is reduced to counts and a cost; what is not usage is no usage", () => {
  assert.deepEqual(usageFacts({ input: 1, output: 2, cacheRead: 3, cacheWrite: 4, reasoning: 1, totalTokens: 10, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0.5 } }),
    { input: 1, output: 2, cacheRead: 3, cacheWrite: 4, reasoning: 1, cost: 0.5 });
  assert.equal(usageFacts({ input: 1, output: 2, cacheRead: 3, cacheWrite: 4 }).cost, 0);
  for (const none of [undefined, null, "usage", { input: 1 }, { input: "1", output: 2, cacheRead: 3, cacheWrite: 4 }]) assert.equal(usageFacts(none), null);
});

test("a record this version cannot read is counted, not shown as an attempt and not a reason for attention", () => {
  const good = attemptEntry({ endedAt: T0, outcome: "failed", stopReason: "error" });
  assert.notEqual(readAttemptRecord(good.data), null);
  const broken = [{ ...good.data, version: 2 }, { ...good.data, outcome: "exploded" }, { ...good.data, usage: { input: 1 } }, { ...good.data, endedAt: "now" }, "text", null, undefined,
    Object.fromEntries(Object.entries(good.data).filter(([key]) => key !== "fromExtension"))];
  for (const data of broken) {
    assert.equal(readAttemptRecord(data), null, JSON.stringify(data));
    const entry = { type: "custom", customType: ATTEMPT_TYPE, id: "x", parentId: null, timestamp: "", data };
    const statistics = branchStatistics([entry]);
    assert.deepEqual([statistics.attempts.length, statistics.unreadable, statistics.failing], [0, 1, null]);
    assert.equal(lastAutomaticFailure([entry]), false);
  }
});

test("a record whose compaction entry is not on the branch stays an attempt of its own", () => {
  const [, record] = recordedCompaction(T0, 1000, 500, 0, {});
  const statistics = branchStatistics([record]);
  assert.deepEqual([statistics.compactions, statistics.attempts[0].ordinal, statistics.attempts[0].summary], [1, null, { modelChars: 500, listChars: 0 }]);
});

test("an error text is cut at the limit", () => {
  assert.equal(cutErrorText("short"), "short");
  const cut = cutErrorText("e".repeat(ERROR_TEXT_LIMIT + 50));
  assert.equal(cut.length, ERROR_TEXT_LIMIT);
  assert.ok(cut.endsWith("…"));
  assert.equal(cutErrorText("e".repeat(ERROR_TEXT_LIMIT)).length, ERROR_TEXT_LIMIT);
});

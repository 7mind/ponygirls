import test from 'node:test';
import assert from 'node:assert/strict';
import { MassRetryCounts, MassRetryResult, ReindexStatusResult, RetryFailedCounts } from '../src/api.ts';
import { massRetryCohort, massRetryConclusion, massRetryQueued, massRetryWarning, massRetryWindows } from '../src/mass-retry.ts';
import { validateReindexStatus } from '../src/reindex-status.ts';

// Unit MR, MR.R19: the sentences of the mass retry that hold a count, each as the confirmed mockup (version 2) has it, with the
// mockup's own figures: 1,397 failed jobs, 49 re-queued, 1,348 renewed conversations of 6,919 recorded windows.
const REQUEST_ID = '00000000-0000-4000-8000-000000000001', TARGET_PROFILE = 'synthetic-target-profile';
const retry = new RetryFailedCounts(1397n, 2263n, 0n, 0n, 21n, 8n, 21480n);
const counts = new MassRetryCounts(49n, 1348n, 6919n, 0n, retry);
const NOT_ESTABLISHED = 'This does not establish Complete job state or index publication.';
const FOUND_AS_NOW = 'Until each is published again, these conversations are found as they are now: by words only where their index is of an earlier embedding space.';

test('MR.R19: the result states the queued jobs by their treatment, and names the conversations without a recorded window count only where there are some', () => {
  assert.equal(massRetryQueued(counts), `Server queued 1,397 indexing jobs: 49 as a plain retry, 1,348 to be annotated and embedded again (6,919 windows). ${NOT_ESTABLISHED}`);
  // Mixed: the windows are those of the conversations that recorded a count, a known part.
  assert.equal(massRetryQueued(counts.with({ renewedWithoutWindowCount: 2n })), `Server queued 1,397 indexing jobs: 49 as a plain retry, 1,348 to be annotated and embedded again (6,919 windows; 2 conversations have no recorded window count). ${NOT_ESTABLISHED}`);
  // No renewed conversation recorded a count (a carried failure alone): the server answers 0 windows, never null.
  assert.equal(massRetryQueued(counts.with({ renewedWindows: 0n, renewedWithoutWindowCount: 1348n })), `Server queued 1,397 indexing jobs: 49 as a plain retry, 1,348 to be annotated and embedded again (0 windows; 1,348 conversations have no recorded window count). ${NOT_ESTABLISHED}`);
  // Nothing renewed: every job is queued as a plain retry.
  assert.equal(massRetryQueued(new MassRetryCounts(49n, 0n, 0n, 0n, retry.with({ eligibleCurrentFailed: 49n }))), `Server queued 49 indexing jobs: 49 as a plain retry, 0 to be annotated and embedded again (0 windows). ${NOT_ESTABLISHED}`);
});

test('MR.R19: every count of the result keeps all its i64 digits', () => {
  const huge = 9007199254740993n;
  assert.equal(massRetryQueued(new MassRetryCounts(huge, huge + 1n, huge + 2n, huge + 3n, retry.with({ eligibleCurrentFailed: 2n * huge + 1n }))),
    `Server queued 18,014,398,509,481,987 indexing jobs: 9,007,199,254,740,993 as a plain retry, 9,007,199,254,740,994 to be annotated and embedded again (9,007,199,254,740,995 windows; 9,007,199,254,740,996 conversations have no recorded window count). ${NOT_ESTABLISHED}`);
});

test('MR.R19: the confirmation warns of what is annotated again and says how the conversations are found meanwhile', () => {
  const annotated = 'are annotated again by the annotation model, at least one request for each window, and embedded again; this uses model capacity until each replacement completes.';
  assert.equal(massRetryWarning(counts), `1,348 conversations (6,919 windows) ${annotated} ${FOUND_AS_NOW}`);
  // Group 2's ruling 1, 2.2: where conversations recorded no window count the windows are a known part, said by the result's own clause.
  assert.equal(massRetryWarning(counts.with({ renewedWithoutWindowCount: 2n })), `1,348 conversations (6,919 windows; 2 conversations have no recorded window count) ${annotated} ${FOUND_AS_NOW}`);
});

test('MR.R19: the windows of the renewed conversations are stated as a known part where some recorded no count', () => {
  assert.equal(massRetryWindows(counts), '6,919 windows');
  assert.equal(massRetryWindows(counts.with({ renewedWithoutWindowCount: 2n })), '6,919 windows; 2 conversations have no recorded window count');
  assert.equal(massRetryWindows(counts.with({ renewedWindows: 0n, renewedWithoutWindowCount: 1348n })), '0 windows; 1,348 conversations have no recorded window count');
  assert.equal(massRetryWindows(new MassRetryCounts(49n, 0n, 0n, 0n, retry.with({ eligibleCurrentFailed: 49n }))), '0 windows');
});

test('MR.R15, MR.R19: the cohort of a mass retry is its renewed conversations under its request and target; one that renewed none has no cohort', () => {
  assert.deepEqual(massRetryCohort(new MassRetryResult(REQUEST_ID, TARGET_PROFILE, counts)), { requestId: REQUEST_ID, targetProfile: TARGET_PROFILE, total: 1348n, kind: 'mass retry' });
  // With no renewed job the server has no cohort under the request (GetReindexStatus answers not-found): nothing is tracked.
  assert.equal(massRetryCohort(new MassRetryResult(REQUEST_ID, TARGET_PROFILE, new MassRetryCounts(49n, 0n, 0n, 0n, retry.with({ eligibleCurrentFailed: 49n })))), null);
});

test('MR.R15: a status is of a mass retry only under its request, target, renewed total and an exact partition; the refusal names the mass retry', () => {
  const cohort = massRetryCohort(new MassRetryResult(REQUEST_ID, TARGET_PROFILE, counts));
  assert.ok(cohort !== null, 'a mass retry that renewed conversations has a cohort');
  const status = new ReindexStatusResult(REQUEST_ID, TARGET_PROFILE, 1348n, 412n, 0n, 3n, 933n);
  assert.equal(validateReindexStatus(status, cohort), status);
  for (const invalid of [status.with({ requestId: 'other' }), status.with({ targetProfile: 'other' }), status.with({ total: 1349n, pending: 934n }), status.with({ pending: 932n }), status.with({ failed: -1n, pending: 937n }), status.with({ complete: 1349n, pending: -4n })])
    assert.throws(() => validateReindexStatus(invalid, cohort), { message: 'Unverified mass retry status identity, captured total or count partition.' });
});

test('MR.R19 (A3.6): the conclusions say what the request published, never what is published now', () => {
  const status = new ReindexStatusResult(REQUEST_ID, TARGET_PROFILE, 1348n, 412n, 0n, 3n, 933n);
  const WAITING = 'Waiting for publications; acceptance is not completion.';
  const SETTLED = 'Settled with failed or superseded conversations. Failed ones are listed under Jobs (status: failed); a superseded one has a newer revision or another target, or was removed.';
  assert.equal(massRetryConclusion(status), WAITING);
  assert.equal(massRetryConclusion(status.with({ complete: 0n, failed: 0n, pending: 1348n })), WAITING);
  assert.equal(massRetryConclusion(status.with({ complete: 1348n, failed: 0n, pending: 0n })), 'All 1,348 conversations were published by this mass retry.');
  for (const settled of [status.with({ complete: 1345n, pending: 0n }), status.with({ complete: 0n, superseded: 1348n, failed: 0n, pending: 0n }), status.with({ complete: 0n, failed: 1348n, pending: 0n }), status.with({ complete: 1347n, superseded: 1n, failed: 0n, pending: 0n })])
    assert.equal(massRetryConclusion(settled), SETTLED);
});

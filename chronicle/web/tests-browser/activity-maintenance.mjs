// Activity Maintenance (redesign spec §3.1, unit UX-C5): owner-wide retry of failed indexing jobs, the mass retry (unit MR) and
// the archive rebuild, each previewed in the shared confirmation dialog; one scenario script, runnable alone. Cases moved here
// from activity-tables.mjs, rebuild.mjs, goal50.mjs and theme-retry.mjs; the mutation-hook cases (mutations.html) moved from
// activity-tables.mjs.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { UNMATCHED_DECISION, advanceClock, advanceClockUntil, connectionConfig, retryBudgetMillis, replyUeba, structuredRequest } from './fixture.mjs';
import { Goal50Fixture, NOW } from './goal50-fixture.mjs';
import { REINDEX_STATUS_POLL_MS } from '../src/reindex-status.ts';
import { DESKTOP, PHONE, api, startRig, scene, main, region, navLink, row, detail, button, open, filter, idle, quiesce, largeFixture, scriptJobs, signIn } from './activity-scenes.mjs';

const rig = await startRig('Activity maintenance');
// A different UUID from every generated v4 request, still a valid binary identity.
const WRONG_REQUEST = '00000000-0000-0000-0000-000000000000';
// Synthetic accepted rebuild commands and separately observed finite cohorts (rebuild.mjs); no workers, database or providers run.
class RebuildFixture extends Goal50Fixture {
  archiveRowCount = 3; holdStatus = false; statusReplies = []; statusError = null; statusTransform = result => result; statusCounts = [0n, 0n, 0n, 3n];
  reindexPlan() { const heads = BigInt(this.authorizedRows.length), hash = createHash('sha256').update(JSON.stringify([this.user.id, this.targetProfile, heads.toString()])).digest('hex'); return new api.OwnerReindexPlan(this.targetProfile, this.targetProfile, hash, heads, 0n, heads); }
  handle(operation, envelope, send, entry) {
    if (operation instanceof api.Operation_ApplyOwnerReindex) {
      const plan = this.reindexPlan();
      const reply = operation.confirm && operation.targetProfile === plan.targetProfile && operation.selectionHash === plan.selectionHash ? new api.Result_OwnerReindexed(new api.OwnerReindexResult(envelope.requestId, plan.targetProfile, plan.heads, plan.heads, 0n, 0n)) : new api.Result_Error(new api.Failure('conflict', 'Rebuild selection or fixed target changed; preview again.'));
      this.receipts.set(envelope.requestId, reply); if (!this.reindexDrop) send(reply); return true;
    }
    if (operation instanceof api.Operation_GetReindexStatus) {
      const accepted = this.receipts.get(operation.requestId);
      // The cohort under a request: a rebuild's captured HEADs, or the conversations that a mass retry renewed; a mass retry that renewed none has no cohort.
      const cohort = accepted instanceof api.Result_OwnerReindexed ? { targetProfile: accepted.result.targetProfile, total: accepted.result.heads } : accepted instanceof api.Result_MassRetried && accepted.result.counts.renewed > 0n ? { targetProfile: accepted.result.targetProfile, total: accepted.result.counts.renewed } : null;
      const result = cohort === null ? null : this.statusTransform(new api.ReindexStatusResult(operation.requestId, cohort.targetProfile, cohort.total, ...this.statusCounts));
      const reply = () => send(this.statusError !== null || result === null ? new api.Result_Error(new api.Failure(this.statusError ?? 'not-found', 'Rebuild status unavailable')) : new api.Result_ReindexStatus(result));
      if (this.holdStatus) this.statusReplies.push(reply); else reply(); return true;
    }
    return super.handle(operation, envelope, send, entry);
  }
}
const maintenance = page => region(page, 'Maintenance');
const retryTrigger = page => button(maintenance(page), 'Retry all current failed indexing jobs');
const rebuildTrigger = page => button(maintenance(page), 'Rebuild archive index');
const retryDialog = page => page.getByRole('dialog', { name: /^Retry ([\d,]+ )?failed indexing jobs\?$/ });
const rebuildDialog = page => page.getByRole('dialog', { name: 'Rebuild the archive index?', exact: true });
const confirmRetry = dialog => dialog.getByRole('button', { name: /^Retry ([\d,]+ )?jobs$/ });
const confirmRebuild = dialog => button(dialog, 'Rebuild index');
const uncertain = page => page.getByRole('region', { name: 'Uncertain mutation', exact: true });
const retryResult = page => page.getByRole('region', { name: 'Indexing retry result', exact: true });
const progress = page => page.getByRole('region', { name: 'Archive rebuild progress', exact: true });
const countOf = (scope, label) => scope.getByRole('row').filter({ has: scope.page().getByRole('rowheader', { name: label, exact: true }) }).locator('td');
const calls = (fixture, Type) => fixture.calls.filter(call => call.operation instanceof Type);
// The retry preview's populations (RetryFailedIndexing.tsx) as text: every count of the plan, in full digits.
const populations = async dialog => (await dialog.getByRole('definition').allTextContents()).join(' | ');
const expectedPopulations = counts => [`${counts.eligibleCurrentFailed} eligible current failed jobs`, `historical failed: ${counts.supersededRevisionFailed} superseded revision · ${counts.obsoleteProfileFailed} obsolete profile · ${counts.supersededRevisionAndProfileFailed} superseded revision and profile`, `current: ${counts.unchangedQueued} Queued · ${counts.unchangedRunning} Running · ${counts.unchangedComplete} Complete`].join(' | ');
async function previewRetry(page) { await retryTrigger(page).click(); const dialog = retryDialog(page); await dialog.getByRole('checkbox').waitFor(); return dialog; }
async function applyRetry(page) { const dialog = await previewRetry(page); await dialog.getByRole('checkbox').check(); await confirmRetry(dialog).click(); return dialog; }
async function previewRebuild(page) { await rebuildTrigger(page).click(); const dialog = rebuildDialog(page); await dialog.getByRole('checkbox').waitFor(); return dialog; }
async function applyRebuild(page) { const dialog = await previewRebuild(page); await dialog.getByRole('checkbox').check(); await confirmRebuild(dialog).click(); return dialog; }
async function maintenanceScene(options) { const result = await scene(rig, { route: '/activity/maintenance', ...options }); await maintenance(result.page).waitFor(); return result; }
async function rebuildScene(configure, viewport = DESKTOP, scheme = 'light') { return maintenanceScene({ fixture: new RebuildFixture(), configure, viewport, scheme }); }
/** A Running observation: the progress line of the captured cohort. */
const observed = (page, text) => progress(page).getByText(text, { exact: true });
const PENDING = '0 complete · 0 superseded · 0 failed · 3 pending';

// ── The mass retry (unit MR). Every sentence below is one of the confirmed mockup's, version 2, with the numbers' places filled.
const massCard = page => maintenance(page).locator('[data-maintenance="mass-retry"]');
const massTrigger = page => button(maintenance(page), 'Mass retry failed indexing jobs');
const massDialog = page => page.getByRole('dialog', { name: /^Mass retry ([\d,]+ )?failed indexing jobs\?$/ });
const confirmMass = dialog => dialog.getByRole('button', { name: /^Mass retry ([\d,]+ )?jobs$/ });
const massResult = page => page.getByRole('region', { name: 'Mass retry result', exact: true });
const massProgress = page => page.getByRole('region', { name: 'Mass retry progress', exact: true });
/** A count as the page shows it: all digits, grouped (the pinned Chromium's locale is en-US). */
const n = value => value.toLocaleString('en-US');
const CARD_TEXT = 'Re-queues every current failed job under the target profile, as “Retry all current failed indexing jobs” does. In addition, the conversations whose job failed annotation-decision-unmatched are annotated and embedded again from their first window: their stored annotation decisions cannot be verified, so a plain retry fails again.';
const RETRY_CARD_TEXT = 'Re-queues every current failed job under the target profile, regardless of list filters. Historical failures are excluded. The preview is read-only; Queued is not complete or published. A job that failed annotation-decision-unmatched fails again at the same window; Mass retry takes those.';
const POPULATION_TERMS = ['Will be re-queued', 'Will be annotated again', 'Excluded', 'Unchanged', 'Current pipeline target', 'Earlier index views', 'Search meanwhile'];
const CONFLICT_TEXT = 'The selection or target profile changed. Review a fresh preview and confirm again; the previous selection has not been resubmitted.';
const RESULT_NOTES = ['These counts describe the apply-time pre-action population, not current live job totals.', 'A job that fails again with annotation-decision-unmatched is taken by the next mass retry.'];
const WAITING = 'Waiting for publications; acceptance is not completion.', AS_OF_READ = 'Counts are as of this read. A conversation that failed can be retried and count as pending again.';
const SETTLED = 'Settled with failed or superseded conversations. Failed ones are listed under Jobs (status: failed); a superseded one has a newer revision or another target, or was removed.';
const lead = counts => `Queues Failed jobs at the current source HEAD and target profile. ${n(counts.renewed)} of these conversations are annotated and embedded again; other jobs and the index profile stay unchanged.`;
// The windows of the renewed conversations: a known part where some recorded no count (group 2's ruling 1, 2.2: the result's own clause, in the warning and the row too).
const windows = counts => `${n(counts.renewedWindows)} windows${counts.renewedWithoutWindowCount > 0n ? `; ${n(counts.renewedWithoutWindowCount)} conversations have no recorded window count` : ''}`;
const warning = counts => `${n(counts.renewed)} conversations (${windows(counts)}) are annotated again by the annotation model, at least one request for each window, and embedded again; this uses model capacity until each replacement completes. Until each is published again, these conversations are found as they are now: by words only where their index is of an earlier embedding space.`;
const massPopulations = plan => [`${n(plan.counts.requeued)} failed jobs · accepted work is kept, as in a plain retry`, `${n(plan.counts.renewed)} conversations · ${windows(plan.counts)}`, `historical failed: ${n(plan.counts.retry.supersededRevisionFailed)} superseded revision · ${n(plan.counts.retry.obsoleteProfileFailed)} obsolete profile · ${n(plan.counts.retry.supersededRevisionAndProfileFailed)} superseded revision and profile`, `current: ${n(plan.counts.retry.unchangedQueued)} Queued · ${n(plan.counts.retry.unchangedRunning)} Running · ${n(plan.counts.retry.unchangedComplete)} Complete`, plan.targetProfile, `of the ${n(plan.counts.renewed)} conversations: unavailable after each replacement; the original source stays readable`, 'published generations stay; word search finds them'];
const confirmation = counts => `I confirm retrying all ${n(counts.retry.eligibleCurrentFailed)} eligible current failed indexing jobs under this target profile and annotating ${n(counts.renewed)} of these conversations again. Their existing publications remain until atomic replacement; old derived generation pins then become unavailable.`;
const queued = counts => `Server queued ${n(counts.retry.eligibleCurrentFailed)} indexing jobs: ${n(counts.requeued)} as a plain retry, ${n(counts.renewed)} to be annotated and embedded again (${windows(counts)}). This does not establish Complete job state or index publication.`;
const statusLine = counts => `${n(counts[0])} complete · ${n(counts[1])} superseded · ${n(counts[2])} failed · ${n(counts[3])} pending`;
// The mockup's own figures (production on 9 December 2026), and a cohort of three conversations.
const MOCKUP = new api.MassRetryCounts(49n, 1348n, 6919n, 0n, new api.RetryFailedCounts(1397n, 2263n, 0n, 0n, 21n, 8n, 21480n));
const THREE = MOCKUP.with({ requeued: 1394n, renewed: 3n, renewedWindows: 12n });
/** Gives the current failed jobs that `chosen` selects the failure of a decision that does not verify: a mass retry renews them. */
function unmatched(fixture, chosen) {
  fixture.activityJobs = fixture.jobRows.map(row => row.retryable && chosen(row) ? row.with({ job: row.job.with({ error: UNMATCHED_DECISION, failureStage: api.IndexingFailureStage.Annotation }) }) : row);
  fixture.jobs = fixture.activityJobs.map(row => row.job);
}
/** 41 current failed jobs, some renewed and some re-queued, of the renewed some without a recorded window count; the cohort's status is all pending. */
function mixedFixture(fixture) { largeFixture(fixture); unmatched(fixture, row => row.job.attempts % 2 === 0); fixture.statusCounts = [0n, 0n, 0n, fixture.massRetryPlan().counts.renewed]; }
/** A Maintenance scene whose scripted server answers the mass retry (fixture.mjs) and the status of its cohort (RebuildFixture). */
async function massScene(configure, viewport = DESKTOP, scheme = 'light') { return maintenanceScene({ fixture: new RebuildFixture(), configure, viewport, scheme }); }
async function previewMass(page) { await massTrigger(page).click(); const dialog = massDialog(page); await dialog.getByRole('checkbox').waitFor(); return dialog; }
async function applyMass(page) { const dialog = await previewMass(page); await dialog.getByRole('checkbox').check(); await confirmMass(dialog).click(); return dialog; }
const live = page => advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');

try {
  await rig.run('profile switch previews zero backfill and submits only after owner confirmation', async () => {
    const { context, page, fixture } = await maintenanceScene({});
    const target = 'a'.repeat(64), current = 'b'.repeat(64), selectionHash = 'c'.repeat(64), actor = 'fixture-owner-actor';
    const ownerId = fixture.user.id;
    const posted = [];
    await page.route('**/api/maintenance/v1/profile-switch', async route => {
      const request = route.request();
      const bytes = structuredRequest(request);
      if (request.method() === 'GET') return replyUeba(route, 200, new api.ProfileSwitchPreview(ownerId, actor, current, target, selectionHash, 0));
      const body = api.decodeUeba(api.ProfileSwitchRequest.binCodec(), bytes).toJSON(); posted.push({ body, actor: request.headers()['x-account-actor'] });
      return replyUeba(route, 200, new api.ProfileSwitchReceipt(body.requestId, target, 0));
    });
    const trigger = button(page, 'Review profile switch');
    const dialog = page.getByRole('dialog', { name: 'Switch profile without backfill?' });
    await trigger.click(); await dialog.getByText(target, { exact: true }).waitFor();
    assert.match(await dialog.locator('dl').innerText(), /Backfill jobs\s+0/);
    await button(dialog, 'Cancel').click(); assert.equal(posted.length, 0);
    await trigger.click(); await dialog.getByText(target, { exact: true }).waitFor(); await button(dialog, 'Switch without backfill').click();
    await page.getByText('Indexing profile switched. No backfill jobs were queued.', { exact: true }).waitFor();
    assert.equal(posted.length, 1);
    assert.deepEqual(posted[0], { body: { requestId: posted[0].body.requestId, targetProfile: target, selectionHash, confirm: true }, actor });
    assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 0);
    await context.close();
  });
  await rig.run('an unverified profile switch reply is reconciled by receipt and not posted again', async () => {
    const { context, page, fixture } = await maintenanceScene({});
    const targetProfile = 'a'.repeat(64);
    let posted = 0;
    await page.route('**/api/maintenance/v1/profile-switch', async route => {
      const request = route.request();
      const bytes = structuredRequest(request);
      if (request.method() === 'GET') return replyUeba(route, 200, new api.ProfileSwitchPreview(fixture.user.id, 'fixture-owner-actor', 'b'.repeat(64), targetProfile, 'c'.repeat(64), 0));
      const { requestId } = api.decodeUeba(api.ProfileSwitchRequest.binCodec(), bytes); posted++;
      fixture.receipts.set(requestId, new api.MutationReceipt(requestId, 'owner-profile-switch', undefined));
      return replyUeba(route, 200, new api.ProfileSwitchReceipt(requestId, targetProfile, 1));
    });
    await button(page, 'Review profile switch').click();
    const dialog = page.getByRole('dialog', { name: 'Switch profile without backfill?' });
    await dialog.getByText(targetProfile, { exact: true }).waitFor();
    await button(dialog, 'Switch without backfill').click();
    await page.getByText('The switch outcome is unknown. Check its receipt before trying again.', { exact: true }).waitFor();
    assert.equal(await button(page, 'Review profile switch').isDisabled(), true);
    await button(page, 'Check switch receipt').click();
    await page.getByText('Indexing profile switched. No backfill jobs were queued.', { exact: true }).waitFor();
    assert.equal(posted, 1);
    assert.equal(calls(fixture, api.Operation_Receipt).length, 1);
    await context.close();
  });
  // ── Retry failed indexing jobs ──────────────────────────────────────────
  await rig.run('the retry preview is owner-wide despite list filters, states every population with all i64 digits, and Cancel sends nothing', async () => {
    const { context, page, fixture } = await scene(rig, { route: '/activity/jobs', configure: largeFixture });
    await idle(page, 'jobs'); await button(region(page, 'Jobs'), 'History').click(); fixture.jobExpressions.set('tag:"does-not-exist"', []); await filter(page, 'jobs', 'tag:"does-not-exist"');
    await region(page, 'Jobs').getByRole('heading', { name: 'No matching historical jobs', exact: true }).waitFor();
    await open(page, 'Maintenance'); const dialog = await previewRetry(page);
    assert.equal(await populations(dialog), expectedPopulations(fixture.retryPlan().counts), 'the preview states every population of the plan');
    assert.equal(await dialog.getByRole('checkbox').isChecked(), false); assert.equal(await confirmRetry(dialog).isDisabled(), true);
    assert.equal(await button(dialog, 'Cancel').evaluate(element => element === document.activeElement), true, 'Cancel is focused by default');
    await button(dialog, 'Cancel').click(); await dialog.waitFor({ state: 'detached' });
    assert.equal(await retryTrigger(page).evaluate(element => element === document.activeElement), true, 'focus returns to the trigger');
    assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 0); assert.equal(fixture.receipts.size, 0); assert.equal(fixture.bulkApplyExecutions, 0);
    await context.close();
    const huge = 9007199254740993n, formatted = await maintenanceScene({ configure: fixture => { fixture.retryCountsOverride = new api.RetryFailedCounts(huge, huge + 1n, huge + 2n, huge + 3n, huge + 4n, huge + 5n, huge + 6n); } });
    const exact = await previewRetry(formatted.page);
    assert.equal(await populations(exact), expectedPopulations(formatted.fixture.retryCountsOverride), 'i64 counts keep every digit');
    await button(exact, 'Cancel').click(); assert.equal(formatted.fixture.bulkApplyExecutions, 0); await formatted.context.close();
  });

  await rig.run('with zero current failures the retry is disabled with its reason and 58 historical failures stay excluded', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { largeFixture(fixture); fixture.activityJobs = fixture.jobRows.filter(item => item.classification === api.ActivityJobClass.Current && item.job.state !== api.JobState.Failed).concat(fixture.jobRows.filter(item => item.classification !== api.ActivityJobClass.Current).slice(0, 58)); fixture.jobs = fixture.activityJobs.map(item => item.job); fixture.refreshActivityCounts(); } });
    const card = maintenance(page).locator('[data-maintenance="retry"]'); await card.getByText('0 eligible', { exact: true }).waitFor();
    assert.equal(await retryTrigger(page).isDisabled(), true); assert.match(await card.innerText(), /No current failed indexing jobs are eligible\..*Historical failures are excluded/s); assert.match(await card.innerText(), /58 historical failed/);
    assert.equal(calls(fixture, api.Operation_PreviewRetryFailed).length + calls(fixture, api.Operation_ApplyRetryFailed).length, 0);
    await context.close();
  });

  await rig.run('a confirmed retry applies once and reports pre-action counts while the live totals refresh', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: largeFixture });
    const before = new Map(fixture.jobRows.map(item => [item.job.id, JSON.stringify(item)])), eligible = new Set(fixture.jobRows.filter(item => item.retryable).map(item => item.job.id)), plan = fixture.retryPlan();
    await applyRetry(page); await retryResult(page).waitFor(); assert.match(await retryResult(page).innerText(), /not current live job totals/);
    assert.equal(await countOf(retryResult(page), 'Eligible current failed jobs').innerText(), plan.counts.eligibleCurrentFailed.toString());
    const requests = calls(fixture, api.Operation_ApplyRetryFailed); assert.equal(requests.length, 1); assert.equal(fixture.bulkApplyExecutions, 1);
    assert.deepEqual({ hash: requests[0].operation.selectionHash, profile: requests[0].operation.targetProfile, confirm: requests[0].operation.confirm }, { hash: plan.selectionHash, profile: plan.targetProfile, confirm: true });
    for (const item of fixture.jobRows) if (eligible.has(item.job.id)) assert.deepEqual({ state: item.job.state, attempts: item.job.attempts, error: item.job.error, done: item.job.completedWindows, total: item.job.totalWindows }, { state: api.JobState.Queued, attempts: 0, error: undefined, done: 0, total: undefined }); else assert.equal(JSON.stringify(item), before.get(item.job.id), 'historical and non-failed jobs are untouched');
    await maintenance(page).locator('[data-maintenance="retry"]').getByText('0 eligible', { exact: true }).waitFor();
    assert.equal(await countOf(retryResult(page), 'Eligible current failed jobs').innerText(), '41', 'receipt counts stay pre-action facts after the live count becomes zero');
    assert.equal(await retryTrigger(page).isDisabled(), true); await retryDialog(page).waitFor({ state: 'detached' });
    await context.close();
  });

  await rig.run('a lost retry reply is uncertain only at the request deadline, survives theme changes and is reconciled by its receipt without replay', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { fixture.bulkDropReply = true; } });
    await applyRetry(page); await fixture.waitUntil(() => calls(fixture, api.Operation_ApplyRetryFailed).length === 1, 'retry apply was not sent');
    await advanceClock(page, connectionConfig.requestTimeout - 1); assert.equal(await uncertain(page).count(), 0, 'a lost reply is not uncertain before the request deadline');
    await advanceClock(page, 1); await uncertain(page).waitFor(); await advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');
    assert.equal(await retryDialog(page).count(), 0, 'the reconnect closed the preview; nothing is resubmitted');
    const notice = await uncertain(page).innerText();
    for (const choice of ['Dark', 'Light']) { await page.getByRole('button', { name: 'Theme settings', exact: true }).click(); await page.getByRole('menuitemradio', { name: choice, exact: true }).click(); await page.waitForFunction(value => document.documentElement.dataset.themeChoice === value, choice.toLowerCase()); }
    assert.equal(await uncertain(page).innerText(), notice, 'a theme change does not clear the uncertainty'); assert.equal(await retryTrigger(page).isDisabled(), true, 'new writes stay blocked');
    assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 1); assert.equal(fixture.bulkApplyExecutions, 1);
    await button(uncertain(page), 'Look up receipt').click(); await retryResult(page).waitFor();
    assert.match(await retryResult(page).innerText(), /Server retried 1 indexing jobs to Queued/); assert.equal(await uncertain(page).count(), 0);
    const apply = calls(fixture, api.Operation_ApplyRetryFailed)[0], receipt = calls(fixture, api.Operation_Receipt)[0];
    assert.equal(receipt.operation.mutationId, apply.requestId); assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 1); assert.equal(fixture.bulkApplyExecutions, 1);
    await context.close();
  });

  await rig.run('a confirmed-absent retry conflict keeps the uncertainty until a durable receipt proves it terminal', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { fixture.bulkDropBeforeCommit = true; } });
    await applyRetry(page); await fixture.waitUntil(() => calls(fixture, api.Operation_ApplyRetryFailed).length === 1, 'retry apply was not sent');
    await advanceClock(page, connectionConfig.requestTimeout); await uncertain(page).waitFor(); await advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');
    await retryDialog(page).waitFor({ state: 'detached' });
    await button(uncertain(page), 'Look up receipt').click(); await button(uncertain(page), 'Retry confirmed-absent request').waitFor();
    fixture.bulkDropBeforeCommit = false; fixture.jobFences.set(fixture.jobs[0].id, 42);
    await button(uncertain(page), 'Retry confirmed-absent request').click();
    await page.getByRole('alert').filter({ hasText: /Retry selection changed/i }).waitFor();
    assert.equal(await button(uncertain(page), 'Retry confirmed-absent request').count(), 1, 'one conflict reply cannot prove every delivered same-ID copy is terminal');
    const applies = calls(fixture, api.Operation_ApplyRetryFailed); assert.equal(applies.length, 2); assert.equal(applies[0].requestId, applies[1].requestId); assert.equal(applies[0].operation.selectionHash, applies[1].operation.selectionHash);
    assert.equal(calls(fixture, api.Operation_PreviewRetryFailed).length, 1, 'a recovery conflict requires an explicit new preview'); assert.equal(await retryTrigger(page).isDisabled(), true);
    await button(uncertain(page), 'Look up receipt').click(); await fixture.waitUntil(() => calls(fixture, api.Operation_Receipt).length === 2, 'terminal conflict receipt was not queried');
    await uncertain(page).waitFor({ state: 'detached' }); assert.equal(await retryTrigger(page).isEnabled(), true);
    assert.equal(fixture.bulkApplyExecutions, 0); assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 2); assert.equal(calls(fixture, api.Operation_PreviewRetryFailed).length, 1);
    await context.close();
  });

  await rig.run('a direct retry conflict reads a new plan and needs a renewed explicit confirmation', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { largeFixture(fixture); fixture.bulkConflictOnce = true; } });
    const dialog = await applyRetry(page);
    await fixture.waitUntil(() => calls(fixture, api.Operation_PreviewRetryFailed).length === 2, 'conflict did not request a fresh read-only plan');
    await dialog.getByText('The selection or target profile changed. Review a fresh preview and confirm again; the previous selection has not been resubmitted.', { exact: true }).waitFor();
    await dialog.getByRole('checkbox').waitFor(); assert.equal(await dialog.getByRole('checkbox').isChecked(), false); assert.equal(await confirmRetry(dialog).isDisabled(), true);
    assert.equal(fixture.bulkApplyExecutions, 0); assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 1, 'a conflict never resubmits a stale payload');
    await dialog.getByRole('checkbox').check(); await confirmRetry(dialog).click(); await retryResult(page).waitFor();
    const requests = calls(fixture, api.Operation_ApplyRetryFailed); assert.equal(requests.length, 2); assert.notEqual(requests[0].requestId, requests[1].requestId); assert.notEqual(requests[0].operation.selectionHash, requests[1].operation.selectionHash); assert.equal(fixture.bulkApplyExecutions, 1);
    await context.close();
  });

  await rig.run('Read denials of the retry preview or apply clear the confirmation without inventing authority or mutating', async () => {
    for (const stage of ['preview', 'apply']) {
      const { context, page, fixture } = await maintenanceScene({ configure: fixture => { fixture.bulkPreviewDenied = stage === 'preview'; fixture.bulkApplyDenied = stage === 'apply'; } });
      await retryTrigger(page).click(); const dialog = retryDialog(page);
      if (stage === 'apply') { await dialog.getByRole('checkbox').check(); await confirmRetry(dialog).click(); }
      await page.getByRole('alert').filter({ hasText: 'Browser Read scope required' }).first().waitFor();
      assert.equal(await dialog.getByRole('checkbox').count(), 0); assert.equal(fixture.bulkApplyExecutions, 0); assert.equal(fixture.receipts.size, 0);
      assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, stage === 'apply' ? 1 : 0);
      await context.close();
    }
  });

  await rig.run('an open retry preview keeps its confirmation through a device theme change and sends nothing', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: largeFixture });
    const dialog = await previewRetry(page); await dialog.getByRole('checkbox').check();
    const node = await dialog.elementHandle(), counts = await populations(dialog), sent = fixture.calls.length;
    await page.emulateMedia({ colorScheme: 'dark' }); await page.waitForFunction(() => document.documentElement.dataset.theme === 'dark'); await quiesce(page);
    assert.equal(await dialog.getByRole('checkbox').isChecked(), true); assert.equal(await node.evaluate(element => element.isConnected && element.open), true);
    assert.equal(await populations(dialog), counts); assert.equal(await confirmRetry(dialog).isEnabled(), true);
    assert.equal(fixture.calls.length, sent, 'a theme change queues no application or mutation request');
    await button(dialog, 'Cancel').click(); assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length, 0);
    await context.close();
  });

  await rig.run('the mutation hook keeps an unverified bulk reply uncertain with its original ID and blocks new writes until its receipt', async () => {
    for (const mismatch of [{ label: 'inner request ID', button: 'Return wrong inner request ID' }, { label: 'target profile', button: 'Return wrong target profile' }, { label: 'result type', button: 'Return wrong result type' }]) {
      const context = await rig.browser.newContext(), page = await context.newPage(); page.on('pageerror', error => rig.errors.push(error.message));
      const output = name => page.locator(`output[aria-label="${name}"]`);
      await page.goto(`${rig.origin}/tests-browser/mutations.html`); await button(page, 'Start apply').click();
      const first = page.getByRole('region', { name: 'Mutation request 0', exact: true }), id = await first.locator('output[aria-label="Request ID"]').textContent();
      await button(first, mismatch.button).click(); await output('Busy').filter({ hasText: /^false$/ }).waitFor();
      await button(page, 'Attempt another write').click();
      assert.deepEqual({ uncertain: await output('Uncertain request').textContent(), delivered: await output('Delivered requests').textContent() }, { uncertain: id, delivered: '1' }, `${mismatch.label}: a delivered but unverifiable reply is not proof of refusal`);
      assert.equal(await output('Uncertain owner').textContent(), 'alice'); assert.equal(await output('Typed result').textContent(), 'none');
      await button(page, 'Look up receipt').click(); const receipt = page.getByRole('region', { name: 'Mutation request 1', exact: true });
      assert.equal(await receipt.locator('output[aria-label="Operation"]').textContent(), 'receipt'); assert.equal(await receipt.locator('output[aria-label="Request ID"]').textContent(), id);
      await button(receipt, 'Return typed success').click(); await output('Uncertain request').filter({ hasText: /^none$/ }).waitFor();
      assert.equal(await output('Typed result').textContent(), `${id}:target-profile:1`); assert.equal(await output('Delivered requests').textContent(), '2', 'recovery is a receipt read, not an Apply replay');
      await context.close();
    }
  });

  await rig.run('the mutation hook drops typed bulk results across security and account changes and ignores late replies', async () => {
    const context = await rig.browser.newContext(), page = await context.newPage(); page.on('pageerror', error => rig.errors.push(error.message)); await page.goto(`${rig.origin}/tests-browser/mutations.html`);
    const typed = page.locator('output[aria-label="Typed result"]'), settled = () => page.locator('output[aria-label="Busy"]').filter({ hasText: /^false$/ }).waitFor();
    async function begin(index) { await button(page, 'Start apply').click(); const request = page.getByRole('region', { name: `Mutation request ${index}`, exact: true }); await request.waitFor(); return request; }
    await button(await begin(0), 'Return typed success').click(); await settled(); assert.notEqual(await typed.textContent(), 'none');
    await button(page, 'Invalidate').click(); assert.equal(await typed.textContent(), 'none');
    const invalidated = await begin(1); await button(page, 'Invalidate').click(); await button(invalidated, 'Return typed success').click(); await settled(); assert.equal(await typed.textContent(), 'none', 'a late previous-security-epoch apply cannot publish counts');
    const previousOwner = await begin(2); await button(page, 'Change account').click(); await button(previousOwner, 'Return typed success').click(); await settled(); assert.equal(await typed.textContent(), 'none', 'a previous-account apply cannot publish counts');
    await button(page, 'Sign in original').click(); const lost = await begin(3); await button(lost, 'Reject uncertain delivery').click(); await settled(); await button(page, 'Look up receipt').click();
    const receipt = page.getByRole('region', { name: 'Mutation request 4', exact: true }); await receipt.waitFor(); await button(page, 'Change account').click(); await button(receipt, 'Return typed success').click(); await settled();
    assert.equal(await typed.textContent(), 'none', 'a previous-account receipt cannot publish counts');
    await button(await begin(5), 'Return typed success').click(); await settled(); assert.notEqual(await typed.textContent(), 'none'); await button(page, 'Sign out').click(); assert.equal(await typed.textContent(), 'none');
    await context.close();
  });

  // ── Rebuild archive index ───────────────────────────────────────────────
  await rig.run('the rebuild preview selects every HEAD for the current pipeline regardless of list filters and keeps the previous publication', async () => {
    const { context, page, fixture } = await scene(rig, { route: '/activity/jobs', configure: fixture => { fixture.archiveRowCount = 1005; } });
    const publication = fixture.view; await idle(page, 'jobs'); await button(region(page, 'Jobs'), 'History').click(); fixture.jobExpressions.set('collector:"not-present"', []); await filter(page, 'jobs', 'collector:"not-present"');
    await region(page, 'Jobs').locator('[data-list-state="empty"]').waitFor(); await open(page, 'Maintenance');
    const dialog = await previewRebuild(page);
    assert.match(await dialog.innerText(), /Conversations\s+1005 archive HEADs/); assert.match(await dialog.innerText(), /Replacement jobs\s+1005/); assert.match(await dialog.innerText(), /Current pipeline target/);
    assert.doesNotMatch(await dialog.innerText(), /New target|changing my target|Already current/); assert.equal(await dialog.locator('select').count(), 0, 'no profile transition is offered');
    assert.equal(await dialog.getByRole('checkbox').isChecked(), false); assert.equal(await confirmRebuild(dialog).isDisabled(), true); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 0);
    await dialog.getByRole('checkbox').check(); await confirmRebuild(dialog).click(); await progress(page).waitFor();
    const applies = calls(fixture, api.Operation_ApplyOwnerReindex); assert.equal(applies.length, 1); assert.equal(applies[0].operation.confirm, true);
    assert.deepEqual({ generation: fixture.view.generationId, revision: fixture.view.revision }, { generation: publication.generationId, revision: publication.revision }, 'the previous publication stays until replacement');
    await context.close();
  });

  await rig.run('an accepted rebuild starts a finite cohort observation, not completion, and returns focus to the re-enabled trigger', async () => {
    const { context, page, fixture } = await rebuildScene(() => {}, PHONE);
    await applyRebuild(page); await progress(page).waitFor(); await observed(page, PENDING).waitFor();
    await rebuildDialog(page).waitFor({ state: 'detached' }); await page.waitForFunction(() => document.activeElement !== null && document.activeElement.textContent === 'Rebuild archive index' && !document.activeElement.disabled);
    const id = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId; assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus)[0].operation.requestId, id); assert.match(await progress(page).innerText(), /Accepted rebuild request/); assert.doesNotMatch(await progress(page).innerText(), /100%|All captured HEADs complete/);
    await open(page, 'Jobs'); await button(row(page, 'jobs', fixture.jobs[0].id), 'Details').click(); await button(detail(page, 'jobs', fixture.jobs[0].id), 'Retry indexing').click();
    await page.getByRole('region', { name: 'Notifications', exact: true }).getByText('Retry indexing job completed.', { exact: true }).waitFor(); assert.match(await progress(page).innerText(), new RegExp(id), 'another mutation does not replace the cohort');
    await context.close();
  });

  await rig.run('cohort status reads are sequential, survive a tab round trip, are scheduled after settlement and stop at a terminal count', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.holdStatus = true; });
    await applyRebuild(page); await fixture.waitCall(api.Operation_GetReindexStatus, 1); await advanceClock(page, REINDEX_STATUS_POLL_MS * 3);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1, 'an unsettled read is never overlapped');
    await navLink(page, 'Archive').click(); await page.getByRole('main', { name: 'Archive', exact: true }).waitFor(); await navLink(page, 'Activity').click(); await maintenance(page).waitFor();
    assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1);
    fixture.holdStatus = false; fixture.statusReplies.shift()(); await observed(page, PENDING).waitFor();
    fixture.statusCounts = [3n, 0n, 0n, 0n]; await advanceClock(page, REINDEX_STATUS_POLL_MS - 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1);
    await advanceClock(page, 1); await observed(page, 'All captured HEADs complete.').waitFor();
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 5); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 2, 'a terminal count stops observation'); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    await context.close();
  });

  await rig.run('failed, superseded and empty cohorts settle without claiming 100% completion', async () => {
    for (const [name, counts, text] of [['all failed', [0n, 0n, 3n, 0n], 'Cohort settled with failures or superseded HEADs.'], ['superseded', [0n, 3n, 0n, 0n], 'Cohort settled with failures or superseded HEADs.'], ['empty', [0n, 0n, 0n, 0n], 'No eligible HEADs were captured.']]) {
      const { context, page, fixture } = await rebuildScene(fixture => { fixture.statusCounts = counts; if (name === 'empty') { fixture.archiveRows = []; fixture.reindexPlan = () => new api.OwnerReindexPlan(fixture.targetProfile, fixture.targetProfile, 'a'.repeat(64), 0n, 0n, 0n); } });
      await applyRebuild(page); await observed(page, text).waitFor(); assert.doesNotMatch(await progress(page).innerText(), /100%|All captured HEADs complete/, name);
      await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1, `${name}: a settled cohort is not read again`);
      await context.close();
    }
  });

  await rig.run('an invalid cohort status stops observation until an explicit read-only check', async () => {
    for (const malformed of ['request', 'target', 'total', 'partition', 'negative']) {
      const { context, page, fixture } = await rebuildScene(fixture => { fixture.statusTransform = result => malformed === 'request' ? result.with({ requestId: WRONG_REQUEST }) : malformed === 'target' ? result.with({ targetProfile: 'wrong' }) : malformed === 'total' ? result.with({ total: 4n, pending: 4n }) : malformed === 'partition' ? result.with({ pending: 2n }) : result.with({ failed: -1n, pending: 4n }); });
      await applyRebuild(page); await progress(page).getByRole('alert').waitFor(); await advanceClock(page, REINDEX_STATUS_POLL_MS * 3);
      assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1, `${malformed}: observation stopped`);
      fixture.statusTransform = result => result; await button(progress(page), 'Check rebuild status').click(); await observed(page, PENDING).waitFor();
      assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 2);
      await context.close();
    }
  });

  await rig.run('an uncertain Apply is never polled or repeated, and its receipt starts the observation of its own request', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.reindexDrop = true; });
    await applyRebuild(page); await fixture.waitCall(api.Operation_ApplyOwnerReindex, 1); await advanceClock(page, connectionConfig.requestTimeout + 100);
    await uncertain(page).waitFor(); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0); await advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');
    await rebuildDialog(page).waitFor({ state: 'detached' });
    const id = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId; fixture.statusError = 'not-found';
    await button(uncertain(page), 'Look up receipt').click(); await progress(page).getByRole('alert').waitFor(); await advanceClock(page, REINDEX_STATUS_POLL_MS * 3);
    assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus)[0].operation.requestId, id);
    await context.close();
  });

  await rig.run('a double confirmation click sends one Apply and an uncertain identity is never polled', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.reindexDrop = true; });
    const dialog = await previewRebuild(page); await dialog.getByRole('checkbox').check(); await confirmRebuild(dialog).evaluate(element => { element.click(); element.click(); });
    await fixture.waitCall(api.Operation_ApplyOwnerReindex, 1); await advanceClock(page, 1000);
    assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0);
    await context.close();
  });

  await rig.run('a status authority denial clears the private cohort without a later automatic restoration', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.statusError = 'forbidden'; });
    await applyRebuild(page); await fixture.waitCall(api.Operation_GetReindexStatus, 1); await progress(page).waitFor({ state: 'detached' });
    const id = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId; assert.equal(await page.getByText(id, { exact: true }).count(), 0);
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    await context.close();
  });

  await rig.run('a new rebuild cannot overlap an unsettled earlier status read or queue a hidden one', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.holdStatus = true; });
    await applyRebuild(page); await fixture.waitCall(api.Operation_GetReindexStatus, 1); const firstId = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId;
    await rebuildDialog(page).waitFor({ state: 'detached' }); await applyRebuild(page); await fixture.waitCall(api.Operation_ApplyOwnerReindex, 2);
    const secondId = calls(fixture, api.Operation_ApplyOwnerReindex)[1].requestId; assert.notEqual(secondId, firstId);
    await progress(page).getByRole('alert').filter({ hasText: 'prior status read' }).waitFor(); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1);
    fixture.statusReplies.shift()(); await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1);
    assert.match(await progress(page).innerText(), new RegExp(secondId)); assert.doesNotMatch(await progress(page).innerText(), new RegExp(firstId));
    await button(progress(page), 'Check rebuild status').click(); await fixture.waitCall(api.Operation_GetReindexStatus, 2);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus)[1].operation.requestId, secondId); fixture.statusReplies.shift()(); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 2);
    await context.close();
  });

  await rig.run('losing authority erases the cohort before a late status of the old owner can return', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.holdStatus = true; });
    await applyRebuild(page); await fixture.waitCall(api.Operation_GetReindexStatus, 1); const id = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId;
    fixture.mode = 'unauthorized'; fixture.restart();
    await advanceClockUntil(page, async () => await page.getByRole('heading', { name: /^Sign in/ }).count() > 0, retryBudgetMillis(connectionConfig), 'the sign-in page was not shown');
    assert.equal(await progress(page).count(), 0); fixture.statusReplies.shift()();
    fixture.mode = 'normal'; await signIn(page, 'bob'); await navLink(page, 'Archive').click(); await page.getByRole('table', { name: 'Conversations', exact: true }).waitFor();
    assert.equal(await page.getByText(id, { exact: true }).count(), 0); await advanceClock(page, REINDEX_STATUS_POLL_MS * 2);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    await context.close();
  });

  await rig.run('a captured cohort stays complete after later HEADs and another job mutation', async () => {
    const { context, page, fixture } = await rebuildScene(fixture => { fixture.statusCounts = [3n, 0n, 0n, 0n]; });
    await applyRebuild(page); await observed(page, 'All captured HEADs complete.').waitFor();
    fixture.archiveRowCount = 9; await open(page, 'Jobs'); await button(row(page, 'jobs', fixture.jobs[0].id), 'Details').click(); await button(detail(page, 'jobs', fixture.jobs[0].id), 'Retry indexing').click();
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); await observed(page, '3 complete · 0 superseded · 0 failed · 0 pending').waitFor();
    assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    await context.close();
  });

  await rig.run('a changed selection or target needs a fresh unchecked confirmation without an automatic Apply retry', async () => {
    for (const change of ['target', 'selection']) {
      const { context, page, fixture } = await (change === 'target' ? rebuildScene(() => {}) : maintenanceScene({}));
      const dialog = await previewRebuild(page); await dialog.getByRole('checkbox').check();
      if (change === 'target') fixture.targetProfile = 'changed-current-profile'; else fixture.reindexConflict = true;
      await confirmRebuild(dialog).click(); await dialog.getByRole('alert').waitFor();
      assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0); assert.equal(calls(fixture, api.Operation_PreviewOwnerReindex).length, 1);
      await button(dialog, 'Request fresh archive rebuild preview').click(); await dialog.getByRole('checkbox').waitFor();
      assert.equal(await dialog.getByRole('checkbox').isChecked(), false); assert.equal(await confirmRebuild(dialog).isDisabled(), true);
      if (change === 'target') assert.match(await dialog.innerText(), /changed-current-profile/);
      assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1, `${change}: no automatic Apply retry`);
      await context.close();
    }
  });

  await rig.run('a malformed Apply response stays uncertain and never claims that nothing was submitted', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { fixture.reindexMalformed = true; } });
    await applyRebuild(page); await uncertain(page).waitFor();
    assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1); assert.equal(await page.getByText('No new apply was submitted.', { exact: false }).count(), 0);
    await context.close();
  });

  await rig.run('an unknown rebuild delivery keeps its original payload until an explicit stored conflict receipt', async () => {
    const { context, page, fixture } = await maintenanceScene({ configure: fixture => { fixture.reindexDrop = true; } });
    await applyRebuild(page); await fixture.waitCall(api.Operation_ApplyOwnerReindex, 1);
    const original = calls(fixture, api.Operation_ApplyOwnerReindex)[0]; fixture.receipts.delete(original.requestId); fixture.restart();
    await advanceClockUntil(page, async () => await uncertain(page).count() > 0, retryBudgetMillis(connectionConfig), 'the delivery was not uncertain');
    await advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');
    await rebuildDialog(page).waitFor({ state: 'detached' });
    await button(uncertain(page), 'Look up receipt').click(); await button(uncertain(page), 'Retry confirmed-absent request').waitFor();
    fixture.reindexDrop = false; fixture.reindexConflict = true; await button(uncertain(page), 'Retry confirmed-absent request').click(); await fixture.waitCall(api.Operation_ApplyOwnerReindex, 2);
    assert.equal(await uncertain(page).count(), 1, 'a direct conflict is not final');
    const retry = calls(fixture, api.Operation_ApplyOwnerReindex)[1]; assert.equal(retry.requestId, original.requestId); assert.equal(retry.operation.selectionHash, original.operation.selectionHash);
    await button(uncertain(page), 'Look up receipt').click(); await page.getByText(/confirms that this archive rebuild was rejected/).waitFor();
    assert.equal(await uncertain(page).count(), 0); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 2);
    await context.close();
  });

  await rig.run('a partial rebuild result, direct or through a correlated receipt, stays uncertain instead of accepting an unqueued HEAD', async () => {
    for (const recover of [false, true]) {
      let applySignals = 0;
      const { context, page, fixture } = await maintenanceScene({ configure: fixture => {
        fixture.targetProfile = 'current-profile'; const job = fixture.jobs[0].with({ state: api.JobState.Running, error: undefined }); fixture.jobs = [job]; fixture.activityJobs = [new api.ActivityJob(job, fixture.targetProfile, api.ActivityJobClass.Current, '2030-01-01T00:00:00Z', true, false, fixture.source.collectorNamespace, fixture.jobSession(job), NOW)];
        fixture.signals.on('request', operation => { if (operation instanceof api.Operation_ApplyOwnerReindex) applySignals++; });
        const original = fixture.goal50Operation; fixture.goal50Operation = (operation, envelope, send, entry) => {
          if (!(operation instanceof api.Operation_ApplyOwnerReindex)) return original(operation, envelope, send, entry);
          fixture.signals.emit('request', operation);
          const result = new api.Result_OwnerReindexed(new api.OwnerReindexResult(envelope.requestId, operation.targetProfile, 1n, 0n, 0n, 0n)); fixture.receipts.set(envelope.requestId, result); if (!recover) send(result); return true;
        };
      } });
      const arrived = fixture.waitCall(api.Operation_ApplyOwnerReindex, 1); await applyRebuild(page); await arrived; const apply = calls(fixture, api.Operation_ApplyOwnerReindex)[0];
      if (recover) {
        fixture.restart(); await advanceClockUntil(page, async () => await uncertain(page).count() > 0, retryBudgetMillis(connectionConfig), 'the delivery was not uncertain');
        await advanceClockUntil(page, async () => await page.locator('.connection-widget[data-state="live"]').count() > 0, retryBudgetMillis(connectionConfig), 'no reconnect');
        await button(uncertain(page), 'Look up receipt').click(); await fixture.waitCall(api.Operation_Receipt, 1);
        const receipt = calls(fixture, api.Operation_Receipt)[0]; assert.equal(receipt.operation.mutationId, apply.requestId); assert.notEqual(receipt.requestId, apply.requestId);
      }
      await uncertain(page).waitFor(); assert.equal(await progress(page).count(), 0); assert.equal(await uncertain(page).count(), 1);
      assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
      assert.deepEqual({ state: fixture.activityJobs[0].job.state, lease: fixture.activityJobs[0].leaseActive }, { state: api.JobState.Running, lease: true }); assert.equal(applySignals, 1, 'the intercepted Apply wakes the request observer once');
      await context.close();
    }
  });

  await rig.run('the rebuild dialog opens from the keyboard with Cancel focused, fits the phone viewport, and Escape returns focus to the trigger', async () => {
    const { context, page, fixture } = await rebuildScene(() => {}, PHONE, 'dark');
    await rebuildTrigger(page).focus(); await page.keyboard.press('Enter'); const dialog = rebuildDialog(page); await dialog.getByRole('checkbox').waitFor();
    assert.equal(await button(dialog, 'Cancel').evaluate(element => element === document.activeElement), true);
    const box = await dialog.boundingBox(); assert.ok(box.x >= 0 && box.x + box.width <= PHONE.width, `dialog inside the viewport: ${JSON.stringify(box)}`);
    await page.keyboard.press('Escape'); await dialog.waitFor({ state: 'detached' }); assert.equal(await rebuildTrigger(page).evaluate(element => element === document.activeElement), true);
    assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 0);
    await context.close();
  });

  // ── Mass retry of failed indexing jobs (unit MR) ────────────────────────
  await rig.run('the mass retry card stands between the retry and the rebuild with the mockup\'s texts, and opening the page previews and applies nothing', async () => {
    const { context, page, fixture } = await massScene(largeFixture);
    const card = massCard(page), retryCard = maintenance(page).locator('[data-maintenance="retry"]'); await card.getByText('41 eligible', { exact: true }).waitFor();
    assert.deepEqual(await maintenance(page).locator('[data-maintenance]').evaluateAll(cards => cards.map(item => item.dataset.maintenance)), ['switch-profile', 'retry', 'mass-retry', 'rebuild']);
    assert.equal(await card.getByRole('heading', { name: 'Mass retry of failed indexing jobs', exact: true }).count(), 1);
    assert.match(await card.getByText('41 eligible', { exact: true }).getAttribute('class'), /\bchip-danger\b/);
    assert.deepEqual(await card.locator('p').allInnerTexts(), [CARD_TEXT]);
    assert.deepEqual([await card.getByRole('term').allTextContents(), await card.getByRole('definition').allTextContents()], [['Eligible now', 'Annotated again'], ['41 current failed', 'counted in the preview']]);
    assert.equal(await massTrigger(page).isEnabled(), true);
    assert.equal(await card.getByRole('link', { name: 'View the 41 jobs', exact: true }).getAttribute('href'), await retryCard.getByRole('link', { name: 'View the 41 jobs', exact: true }).getAttribute('href'), 'the link lists the current failed jobs, as the retry card\'s does');
    assert.deepEqual(await retryCard.locator('p').allInnerTexts(), [RETRY_CARD_TEXT], 'the retry card says which jobs it cannot repair');
    assert.equal(calls(fixture, api.Operation_PreviewMassRetry).length + calls(fixture, api.Operation_ApplyMassRetry).length, 0, 'opening the page asks for no plan and applies nothing');
    await context.close();
  });

  await rig.run('with no current failed job the mass retry is disabled with its reason, offers no link and asks nothing', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.jobs = fixture.jobs.map(job => job.with({ state: api.JobState.Complete, error: undefined })); });
    const card = massCard(page), chip = card.getByText('0 eligible', { exact: true }); await chip.waitFor();
    assert.doesNotMatch(await chip.getAttribute('class'), /chip-danger/); assert.equal(await massTrigger(page).isDisabled(), true);
    assert.deepEqual(await card.locator('p').allInnerTexts(), [`No current failed indexing jobs are eligible. ${CARD_TEXT}`]);
    assert.deepEqual(await card.getByRole('definition').allTextContents(), ['0 current failed', 'counted in the preview']); assert.equal(await card.getByRole('link').count(), 0);
    assert.equal(calls(fixture, api.Operation_PreviewMassRetry).length + calls(fixture, api.Operation_ApplyMassRetry).length, 0);
    await context.close();
  });

  await rig.run('the mass retry preview states the plan in the mockup\'s sentences with the mockup\'s figures, unconfirmed, and Cancel sends nothing', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = MOCKUP; });
    await massTrigger(page).click();
    const dialog = page.getByRole('dialog', { name: 'Mass retry 1,397 failed indexing jobs?', exact: true }); await dialog.getByRole('checkbox').waitFor();
    assert.deepEqual(await dialog.locator('.dialog-body p').allInnerTexts(), ['Queues Failed jobs at the current source HEAD and target profile. 1,348 of these conversations are annotated and embedded again; other jobs and the index profile stay unchanged.']);
    assert.equal((await dialog.locator('.notice-warn').innerText()).trim(), '1,348 conversations (6,919 windows) are annotated again by the annotation model, at least one request for each window, and embedded again; this uses model capacity until each replacement completes. Until each is published again, these conversations are found as they are now: by words only where their index is of an earlier embedding space.');
    assert.equal(await dialog.locator('dl[aria-label="Mass retry preview populations"]').count(), 1); assert.deepEqual(await dialog.getByRole('term').allTextContents(), POPULATION_TERMS);
    assert.deepEqual(await dialog.getByRole('definition').allTextContents(), ['49 failed jobs · accepted work is kept, as in a plain retry', '1,348 conversations · 6,919 windows', 'historical failed: 2,263 superseded revision · 0 obsolete profile · 0 superseded revision and profile', 'current: 21 Queued · 8 Running · 21,480 Complete', 'target-profile', 'of the 1,348 conversations: unavailable after each replacement; the original source stays readable', 'published generations stay; word search finds them']);
    const checkbox = dialog.getByRole('checkbox', { name: 'I confirm retrying all 1,397 eligible current failed indexing jobs under this target profile and annotating 1,348 of these conversations again. Their existing publications remain until atomic replacement; old derived generation pins then become unavailable.', exact: true });
    assert.equal(await checkbox.count(), 1); assert.equal(await checkbox.isChecked(), false); assert.equal(await button(dialog, 'Mass retry 1,397 jobs').isDisabled(), true);
    assert.equal(await button(dialog, 'Cancel').evaluate(element => element === document.activeElement), true, 'Cancel is focused by default');
    await button(dialog, 'Cancel').click(); await dialog.waitFor({ state: 'detached' });
    assert.equal(await massTrigger(page).evaluate(element => element === document.activeElement), true, 'focus returns to the trigger');
    assert.equal(calls(fixture, api.Operation_PreviewMassRetry).length, 1); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 0); assert.equal(fixture.receipts.size, 0); assert.equal(fixture.massRetryExecutions, 0);
    await context.close();
  });

  await rig.run('the mass retry preview warns only where a conversation is annotated again, names those without a recorded window count, and keeps every i64 digit', async () => {
    // The default owner has one failed job, of another failure: it is re-queued and nothing is annotated again.
    const plain = await massScene(() => {}), plainPlan = plain.fixture.massRetryPlan(), plainDialog = await previewMass(plain.page);
    assert.deepEqual([plainPlan.counts.requeued, plainPlan.counts.renewed, plainPlan.counts.renewedWindows, plainPlan.counts.renewedWithoutWindowCount], [1n, 0n, 0n, 0n]);
    assert.equal(await plainDialog.locator('.notice-warn').count(), 0, 'no warning where nothing is annotated again');
    assert.deepEqual(await plainDialog.locator('.dialog-body p').allInnerTexts(), [lead(plainPlan.counts)]); assert.deepEqual(await plainDialog.getByRole('definition').allTextContents(), massPopulations(plainPlan));
    assert.equal(await plainDialog.getByRole('checkbox', { name: confirmation(plainPlan.counts), exact: true }).count(), 1);
    await button(plainDialog, 'Cancel').click(); await plain.context.close();
    const mixed = await massScene(mixedFixture), plan = mixed.fixture.massRetryPlan(), counts = plan.counts, dialog = await previewMass(mixed.page);
    assert.ok(counts.requeued > 0n && counts.renewed > 0n && counts.renewedWindows > 0n && counts.renewedWithoutWindowCount > 0n && counts.requeued + counts.renewed === 41n, 'the scripted selection is mixed, with unrecorded window counts');
    assert.equal((await dialog.locator('.notice-warn').innerText()).trim(), warning(counts)); assert.match(warning(counts), / windows; \d+ conversations have no recorded window count\) are annotated again /);
    assert.match((await dialog.getByRole('definition').allTextContents())[1], /^\d+ conversations · \d+ windows; \d+ conversations have no recorded window count$/, 'the row says so too');
    assert.deepEqual(await dialog.locator('.dialog-body p').allInnerTexts(), [lead(counts)]); assert.deepEqual(await dialog.getByRole('definition').allTextContents(), massPopulations(plan));
    assert.equal(await dialog.getByRole('checkbox', { name: confirmation(counts), exact: true }).count(), 1); assert.equal(await button(dialog, `Mass retry ${n(41n)} jobs`).count(), 1);
    await button(dialog, 'Cancel').click(); assert.equal(mixed.fixture.massRetryExecutions, 0); await mixed.context.close();
    const huge = 9007199254740993n, exact = await massScene(fixture => { fixture.massCountsOverride = new api.MassRetryCounts(huge, huge + 1n, huge + 2n, huge + 3n, new api.RetryFailedCounts(2n * huge + 1n, huge + 4n, huge + 5n, huge + 6n, huge + 7n, huge + 8n, huge + 9n)); });
    const exactPlan = exact.fixture.massRetryPlan(), exactDialog = await previewMass(exact.page);
    assert.equal(await exact.page.getByRole('dialog', { name: 'Mass retry 18,014,398,509,481,987 failed indexing jobs?', exact: true }).count(), 1);
    assert.deepEqual(await exactDialog.getByRole('definition').allTextContents(), massPopulations(exactPlan), 'i64 counts keep every digit');
    assert.equal((await exactDialog.getByRole('definition').allTextContents())[1], '9,007,199,254,740,994 conversations · 9,007,199,254,740,995 windows; 9,007,199,254,740,996 conversations have no recorded window count');
    assert.equal((await exactDialog.locator('.notice-warn').innerText()).trim(), warning(exactPlan.counts));
    await button(exactDialog, 'Cancel').click(); assert.equal(exact.fixture.massRetryExecutions, 0); await exact.context.close();
  });

  await rig.run('a confirmed mass retry applies once, reports its apply-time counts in the mockup\'s sentences and reads the progress of its renewed conversations', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = MOCKUP; fixture.statusCounts = [412n, 0n, 3n, 933n]; });
    const plan = fixture.massRetryPlan();
    await applyMass(page); await massResult(page).waitFor(); await massDialog(page).waitFor({ state: 'detached' });
    const applies = calls(fixture, api.Operation_ApplyMassRetry); assert.equal(applies.length, 1); assert.equal(fixture.massRetryExecutions, 1);
    assert.deepEqual({ hash: applies[0].operation.selectionHash, profile: applies[0].operation.targetProfile, confirm: applies[0].operation.confirm }, { hash: plan.selectionHash, profile: plan.targetProfile, confirm: true });
    const id = applies[0].requestId;
    assert.deepEqual(await massResult(page).locator('h3, p').allInnerTexts(), ['Mass retry applied', 'Server queued 1,397 indexing jobs: 49 as a plain retry, 1,348 to be annotated and embedded again (6,919 windows). This does not establish Complete job state or index publication.', `Target profile target-profile · request ${id}`, ...RESULT_NOTES]);
    await massProgress(page).getByText('412 complete · 0 superseded · 3 failed · 933 pending', { exact: true }).waitFor();
    assert.deepEqual(await massProgress(page).locator('h3, p').allInnerTexts(), ['Mass retry progress', `Accepted mass retry ${id} · target profile target-profile`, 'Conversations to annotate again: 1,348. Acceptance is not completion; conversations that fail later are not added.', '412 complete · 0 superseded · 3 failed · 933 pending', WAITING, AS_OF_READ]);
    const statuses = calls(fixture, api.Operation_GetReindexStatus); assert.equal(statuses.length, 1); assert.equal(statuses[0].operation.requestId, id);
    assert.equal(await progress(page).count(), 0, 'no rebuild was accepted: its progress region is absent');
    assert.equal(calls(fixture, api.Operation_ApplyRetryFailed).length + calls(fixture, api.Operation_ApplyOwnerReindex).length, 0);
    await context.close();
  });

  await rig.run('a mass retry that renews no conversation shows its result and has no progress of its own: on a page that tracks no earlier one there is no progress region and no status is read', async () => {
    const { context, page, fixture } = await massScene(() => {});
    await applyMass(page); await massResult(page).waitFor();
    const id = calls(fixture, api.Operation_ApplyMassRetry)[0].requestId; assert.equal(fixture.massRetryExecutions, 1);
    assert.deepEqual(await massResult(page).locator('h3, p').allInnerTexts(), ['Mass retry applied', 'Server queued 1 indexing jobs: 1 as a plain retry, 0 to be annotated and embedded again (0 windows). This does not establish Complete job state or index publication.', `Target profile target-profile · request ${id}`, ...RESULT_NOTES]);
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 3);
    assert.equal(await massProgress(page).count(), 0, 'no progress region: the request renewed no conversation, and the page tracks no earlier mass retry'); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0, 'the request has no cohort and the page tracks no other: no status is asked');
    await context.close();
  });

  await rig.run('the result and the progress of a mixed mass retry carry the server\'s counts: the windows are a known part where conversations recorded none, and the result stays the apply-time one', async () => {
    const { context, page, fixture } = await massScene(mixedFixture);
    const counts = fixture.massRetryPlan().counts;
    await applyMass(page); await massResult(page).waitFor();
    assert.equal(await massResult(page).getByRole('status').innerText(), queued(counts)); assert.match(queued(counts), /windows; \d+ conversations have no recorded window count\)\. /);
    await massProgress(page).getByText(statusLine([0n, 0n, 0n, counts.renewed]), { exact: true }).waitFor();
    assert.equal(await massProgress(page).getByText(`Conversations to annotate again: ${n(counts.renewed)}. Acceptance is not completion; conversations that fail later are not added.`, { exact: true }).count(), 1);
    await massCard(page).getByText('0 eligible', { exact: true }).waitFor(); assert.equal(await massTrigger(page).isDisabled(), true);
    assert.equal(await massResult(page).getByRole('status').innerText(), queued(counts), 'the result keeps the apply-time counts after the live count became zero');
    assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1); assert.equal(fixture.massRetryExecutions, 1);
    await context.close();
  });

  await rig.run('the mass retry progress concludes from what the request published, and a settled cohort is not read again', async () => {
    for (const [name, counts, text] of [['all published', [3n, 0n, 0n, 0n], 'All 3 conversations were published by this mass retry.'], ['failed', [1n, 0n, 2n, 0n], SETTLED], ['superseded', [0n, 3n, 0n, 0n], SETTLED]]) {
      const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = THREE; fixture.statusCounts = counts; });
      await applyMass(page); await massProgress(page).getByText(text, { exact: true }).waitFor();
      assert.deepEqual((await massProgress(page).locator('p').allInnerTexts()).slice(2), [statusLine(counts), text, AS_OF_READ], name);
      await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1, `${name}: a settled cohort is not read again`);
      assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1);
      await context.close();
    }
  });

  await rig.run('the mass retry progress is read again only after a settled read while conversations are pending, and stops at the last publication', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = THREE; fixture.statusCounts = [1n, 0n, 0n, 2n]; });
    await applyMass(page); await massProgress(page).getByText('1 complete · 0 superseded · 0 failed · 2 pending', { exact: true }).waitFor();
    assert.equal(await massProgress(page).getByText(WAITING, { exact: true }).count(), 1);
    fixture.statusCounts = [3n, 0n, 0n, 0n]; await advanceClock(page, REINDEX_STATUS_POLL_MS - 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1);
    await advanceClock(page, 1); await massProgress(page).getByText('All 3 conversations were published by this mass retry.', { exact: true }).waitFor();
    assert.equal(await massProgress(page).getByText(WAITING, { exact: true }).count(), 0);
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 5); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 2, 'the last publication stops the reads'); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1);
    await context.close();
  });

  await rig.run('a status that is not of the mass retry\'s cohort stops the reads until an explicit check, and no mass retry is repeated', async () => {
    for (const malformed of ['request', 'target', 'total', 'partition', 'negative']) {
      const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = THREE; fixture.statusTransform = result => malformed === 'request' ? result.with({ requestId: WRONG_REQUEST }) : malformed === 'target' ? result.with({ targetProfile: 'wrong' }) : malformed === 'total' ? result.with({ total: 4n, pending: 4n }) : malformed === 'partition' ? result.with({ pending: 2n }) : result.with({ failed: -1n, pending: 4n }); });
      await applyMass(page); await massProgress(page).getByRole('alert').waitFor();
      assert.equal(await massProgress(page).getByRole('alert').innerText(), 'Unverified mass retry status identity, captured total or count partition. Status polling stopped. No mass retry was repeated.', malformed);
      assert.equal(await massProgress(page).getByRole('status').innerText(), 'Awaiting verified status; no completion is inferred.', `${malformed}: no count of an unverified status is shown`);
      await advanceClock(page, REINDEX_STATUS_POLL_MS * 3); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1, `${malformed}: the reads stopped`);
      fixture.statusTransform = result => result; await button(massProgress(page), 'Check mass retry status').click(); await massProgress(page).getByText(PENDING, { exact: true }).waitFor();
      assert.equal(await massProgress(page).getByRole('alert').count(), 0); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 2);
      await context.close();
    }
  });

  await rig.run('a status authority denial clears the mass retry\'s progress without a later automatic restoration', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = THREE; fixture.statusError = 'forbidden'; });
    await applyMass(page); await fixture.waitCall(api.Operation_GetReindexStatus, 1); await massProgress(page).waitFor({ state: 'detached' });
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 2); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 1); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1);
    await context.close();
  });

  await rig.run('a rebuild accepted after a mass retry has its own progress beside the mass retry\'s, each read under its own request', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = THREE; });
    await applyMass(page); await massProgress(page).getByText(PENDING, { exact: true }).waitFor(); await massDialog(page).waitFor({ state: 'detached' });
    const massId = calls(fixture, api.Operation_ApplyMassRetry)[0].requestId;
    await applyRebuild(page); await observed(page, PENDING).waitFor();
    const rebuildId = calls(fixture, api.Operation_ApplyOwnerReindex)[0].requestId; assert.notEqual(rebuildId, massId);
    assert.match(await progress(page).innerText(), new RegExp(rebuildId)); assert.doesNotMatch(await progress(page).innerText(), new RegExp(massId));
    assert.match(await massProgress(page).innerText(), new RegExp(massId), 'another mutation does not replace the mass retry\'s cohort'); assert.doesNotMatch(await massProgress(page).innerText(), new RegExp(rebuildId));
    assert.equal(await massResult(page).count(), 0, 'the result of the earlier request goes with the next mutation; its progress stays');
    assert.deepEqual(calls(fixture, api.Operation_GetReindexStatus).map(call => call.operation.requestId).sort(), [massId, rebuildId].sort());
    // The rebuild superseded every member of the mass retry: the next read of each cohort says so, and only the settled one stops.
    fixture.statusTransform = result => result.requestId === massId ? result.with({ superseded: 3n, pending: 0n }) : result;
    const reads = id => calls(fixture, api.Operation_GetReindexStatus).filter(call => call.operation.requestId === id).length;
    await advanceClock(page, REINDEX_STATUS_POLL_MS); await massProgress(page).getByText(SETTLED, { exact: true }).waitFor(); await fixture.waitUntil(() => reads(rebuildId) === 2, 'the rebuild\'s cohort was not read again');
    await observed(page, PENDING).waitFor(); await advanceClock(page, REINDEX_STATUS_POLL_MS * 2);
    assert.equal(reads(massId), 2, 'the settled cohort is not read again'); assert.ok(reads(rebuildId) >= 2);
    assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1); assert.equal(calls(fixture, api.Operation_ApplyOwnerReindex).length, 1);
    await context.close();
  });

  await rig.run('a direct mass retry conflict reads a new plan and needs a renewed explicit confirmation; the refused plan is never resubmitted', async () => {
    const { context, page, fixture } = await massScene(fixture => { mixedFixture(fixture); fixture.bulkConflictOnce = true; });
    const dialog = await applyMass(page);
    await fixture.waitUntil(() => calls(fixture, api.Operation_PreviewMassRetry).length === 2, 'the conflict did not request a fresh read-only plan');
    await dialog.getByText(CONFLICT_TEXT, { exact: true }).waitFor();
    await dialog.getByRole('checkbox').waitFor(); assert.equal(await dialog.getByRole('checkbox').isChecked(), false); assert.equal(await confirmMass(dialog).isDisabled(), true);
    assert.equal(fixture.massRetryExecutions, 0); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1, 'a conflict never resubmits the refused plan');
    assert.equal(await massResult(page).count(), 0); assert.equal(await massProgress(page).count(), 0); assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0, 'a refused request has no progress');
    await dialog.getByRole('checkbox').check(); await confirmMass(dialog).click(); await massResult(page).waitFor(); await fixture.waitCall(api.Operation_GetReindexStatus, 1);
    const requests = calls(fixture, api.Operation_ApplyMassRetry); assert.equal(requests.length, 2); assert.notEqual(requests[0].requestId, requests[1].requestId); assert.notEqual(requests[0].operation.selectionHash, requests[1].operation.selectionHash); assert.equal(fixture.massRetryExecutions, 1);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus)[0].operation.requestId, requests[1].requestId, 'the progress is of the accepted request');
    await context.close();
  });

  await rig.run('a lost mass retry reply is uncertain at the request deadline, blocks another preview, and is reconciled by its receipt without replay; the receipt starts the progress of its own request', async () => {
    const { context, page, fixture } = await massScene(fixture => { unmatched(fixture, () => true); fixture.statusCounts = [0n, 0n, 0n, 1n]; fixture.bulkDropReply = true; });
    await applyMass(page); await fixture.waitUntil(() => calls(fixture, api.Operation_ApplyMassRetry).length === 1, 'the mass retry apply was not sent');
    // While the apply is unanswered the dialog and the card say that it is being applied, and nothing can be confirmed.
    await massDialog(page).getByText('Applying the confirmed mass retry…', { exact: true }).waitFor();
    assert.deepEqual(await massDialog(page).locator('.dialog-body p').allInnerTexts(), ['Applying the confirmed mass retry…']); assert.equal(await massDialog(page).getByRole('checkbox').count(), 0);
    assert.equal(await button(massDialog(page), 'Mass retry jobs').isDisabled(), true);
    assert.deepEqual(await massCard(page).locator('.card-body p').allInnerTexts(), [`Applying the confirmed mass retry… ${CARD_TEXT}`]);
    await advanceClock(page, connectionConfig.requestTimeout - 1); assert.equal(await uncertain(page).count(), 0, 'a lost reply is not uncertain before the request deadline');
    await advanceClock(page, 1); await uncertain(page).waitFor(); await live(page);
    assert.equal(await massDialog(page).count(), 0, 'the reconnect closed the preview; nothing is resubmitted');
    const apply = calls(fixture, api.Operation_ApplyMassRetry)[0];
    assert.equal(await uncertain(page).getByText(`Mass retry failed indexing jobs · request ${apply.requestId}`, { exact: true }).count(), 1);
    assert.equal(await massTrigger(page).isDisabled(), true); assert.match((await massCard(page).locator('p').allInnerTexts())[0], /^Resolve the uncertain operation before requesting another mass retry preview\. /);
    assert.equal(calls(fixture, api.Operation_GetReindexStatus).length, 0, 'an uncertain request is never polled'); assert.equal(await massProgress(page).count(), 0); assert.equal(await massResult(page).count(), 0);
    await button(uncertain(page), 'Look up receipt').click(); await massResult(page).waitFor(); assert.equal(await uncertain(page).count(), 0);
    assert.equal(calls(fixture, api.Operation_Receipt)[0].operation.mutationId, apply.requestId); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 1); assert.equal(fixture.massRetryExecutions, 1);
    assert.equal(await massResult(page).getByRole('status').innerText(), 'Server queued 1 indexing jobs: 0 as a plain retry, 1 to be annotated and embedded again (0 windows; 1 conversations have no recorded window count). This does not establish Complete job state or index publication.');
    await massProgress(page).getByText('0 complete · 0 superseded · 0 failed · 1 pending', { exact: true }).waitFor();
    assert.equal(calls(fixture, api.Operation_GetReindexStatus)[0].operation.requestId, apply.requestId);
    await context.close();
  });

  await rig.run('a confirmed-absent mass retry whose plan is no longer the selection stays uncertain until its stored refusal is read by receipt, which names the mass retry', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.bulkDropBeforeCommit = true; });
    await applyMass(page); await fixture.waitUntil(() => calls(fixture, api.Operation_ApplyMassRetry).length === 1, 'the mass retry apply was not sent');
    await advanceClock(page, connectionConfig.requestTimeout); await uncertain(page).waitFor(); await live(page);
    await massDialog(page).waitFor({ state: 'detached' });
    await button(uncertain(page), 'Look up receipt').click(); await button(uncertain(page), 'Retry confirmed-absent request').waitFor();
    fixture.bulkDropBeforeCommit = false; fixture.jobFences.set(fixture.jobs[0].id, 42);
    await button(uncertain(page), 'Retry confirmed-absent request').click();
    await page.getByRole('alert').filter({ hasText: 'mass retry selection changed; preview again' }).waitFor();
    assert.equal(await button(uncertain(page), 'Retry confirmed-absent request').count(), 1, 'one direct conflict cannot prove that every delivered copy under the id is refused');
    const applies = calls(fixture, api.Operation_ApplyMassRetry); assert.equal(applies.length, 2); assert.equal(applies[0].requestId, applies[1].requestId); assert.equal(applies[0].operation.selectionHash, applies[1].operation.selectionHash);
    assert.equal(calls(fixture, api.Operation_PreviewMassRetry).length, 1, 'a conflict during recovery reads no plan by itself'); assert.equal(await massTrigger(page).isDisabled(), true);
    await button(uncertain(page), 'Look up receipt').click();
    await page.getByText(`Receipt ${applies[0].requestId} confirms that this mass retry was rejected. Request a fresh preview and explicitly confirm again before retrying.`, { exact: true }).waitFor();
    await uncertain(page).waitFor({ state: 'detached' }); assert.equal(await massTrigger(page).isEnabled(), true);
    assert.equal(fixture.massRetryExecutions, 0); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 2); assert.equal(await massResult(page).count(), 0); assert.equal(await massProgress(page).count(), 0);
    await context.close();
  });

  await rig.run('a refused mass retry preview or apply clears the confirmation and changes nothing', async () => {
    for (const stage of ['preview', 'apply']) {
      const { context, page, fixture } = await massScene(fixture => { fixture.bulkPreviewDenied = stage === 'preview'; fixture.bulkApplyDenied = stage === 'apply'; });
      await massTrigger(page).click(); const dialog = massDialog(page);
      if (stage === 'apply') { await dialog.getByRole('checkbox').check(); await confirmMass(dialog).click(); }
      await page.getByRole('alert').filter({ hasText: 'scope required' }).first().waitFor();
      // A refused plan is the dialog's own alert; after a refused apply the dialog asks for a new preview.
      if (stage === 'apply') await dialog.getByText('Request a new preview before confirming another mass retry.', { exact: true }).waitFor();
      assert.deepEqual(await dialog.locator('.dialog-body p').allInnerTexts(), stage === 'apply' ? ['Request a new preview before confirming another mass retry.'] : [], stage);
      assert.equal(await dialog.getByRole('alert').count(), stage === 'preview' ? 1 : 0, stage); assert.equal(await button(dialog, 'Mass retry jobs').isDisabled(), true, stage);
      assert.equal(await dialog.getByRole('checkbox').count(), 0, stage); assert.equal(fixture.massRetryExecutions, 0); assert.equal(fixture.receipts.size, 0);
      assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, stage === 'apply' ? 1 : 0); assert.equal(await massResult(page).count(), 0); assert.equal(await massProgress(page).count(), 0);
      await context.close();
    }
  });

  await rig.run('the mass retry dialog opens from the keyboard with Cancel focused, fits the phone viewport, and Escape returns focus to the trigger', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = MOCKUP; }, PHONE, 'dark');
    await massTrigger(page).focus(); await page.keyboard.press('Enter'); const dialog = massDialog(page); await dialog.getByRole('checkbox').waitFor();
    assert.equal(await button(dialog, 'Cancel').evaluate(element => element === document.activeElement), true);
    const box = await dialog.boundingBox(); assert.ok(box.x >= 0 && box.x + box.width <= PHONE.width, `dialog inside the viewport: ${JSON.stringify(box)}`);
    await page.keyboard.press('Escape'); await dialog.waitFor({ state: 'detached' }); assert.equal(await massTrigger(page).evaluate(element => element === document.activeElement), true);
    assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 0); assert.equal(fixture.massRetryExecutions, 0);
    await context.close();
  });

  await rig.run('while its plan is read the mass retry says so on the card and in the dialog, and offers nothing to confirm before the plan', async () => {
    const { context, page, fixture } = await massScene(fixture => { fixture.holdMassPreview = true; });
    await massTrigger(page).click();
    const reading = page.getByRole('dialog', { name: 'Mass retry failed indexing jobs?', exact: true }); await reading.getByText('Loading read-only mass retry preview…', { exact: true }).waitFor();
    assert.deepEqual(await reading.locator('.dialog-body p').allInnerTexts(), ['Loading read-only mass retry preview…']); assert.equal(await reading.getByRole('status').count(), 1);
    assert.equal(await reading.getByRole('checkbox').count(), 0); assert.equal(await reading.locator('dl').count(), 0); assert.equal(await button(reading, 'Mass retry jobs').isDisabled(), true);
    assert.deepEqual(await massCard(page).locator('.card-body p').allInnerTexts(), [`Loading read-only mass retry preview… ${CARD_TEXT}`]); assert.equal(await massTrigger(page).isDisabled(), true);
    await fixture.waitCall(api.Operation_PreviewMassRetry, 1); assert.equal(fixture.pendingMassPreviews.length, 1); fixture.holdMassPreview = false; fixture.pendingMassPreviews.shift()();
    const plan = fixture.massRetryPlan(), read = page.getByRole('dialog', { name: `Mass retry ${n(plan.counts.retry.eligibleCurrentFailed)} failed indexing jobs?`, exact: true }); await read.getByRole('checkbox').waitFor();
    assert.deepEqual(await read.locator('.dialog-body p').allInnerTexts(), [lead(plan.counts)]); assert.deepEqual(await massCard(page).locator('.card-body p').allInnerTexts(), [CARD_TEXT]);
    assert.equal(calls(fixture, api.Operation_PreviewMassRetry).length, 1); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 0);
    await context.close();
  });

  await rig.run('a mass retry plan that selects no job says so and cannot be confirmed', async () => {
    // The owner's summary still counts a failed job; the plan, read later, selects none.
    const none = MOCKUP.with({ requeued: 0n, renewed: 0n, renewedWindows: 0n, retry: MOCKUP.retry.with({ eligibleCurrentFailed: 0n }) });
    const { context, page, fixture } = await massScene(fixture => { fixture.massCountsOverride = none; });
    await massTrigger(page).click();
    const dialog = page.getByRole('dialog', { name: 'Mass retry 0 failed indexing jobs?', exact: true }); await dialog.getByRole('checkbox').waitFor();
    assert.deepEqual(await dialog.locator('.dialog-body p').allInnerTexts(), [lead(none), 'No current failed jobs are eligible in this preview. Historical failures are excluded.']);
    assert.equal(await dialog.locator('.notice-warn').count(), 0); assert.equal(await dialog.getByRole('checkbox').isDisabled(), true); assert.equal(await button(dialog, 'Mass retry 0 jobs').isDisabled(), true);
    await button(dialog, 'Cancel').click(); await dialog.waitFor({ state: 'detached' });
    assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 0); assert.equal(fixture.massRetryExecutions, 0);
    await context.close();
  });

  await rig.run('the mass retry is blocked with its reason while another account operation is pending, and while the failed count is unknown', async () => {
    // Another account operation: the retry of failed jobs, confirmed and not yet answered.
    const pending = await massScene(fixture => { fixture.bulkDropReply = true; });
    await applyRetry(pending.page); await pending.fixture.waitUntil(() => calls(pending.fixture, api.Operation_ApplyRetryFailed).length === 1, 'the retry apply was not sent');
    await massCard(pending.page).getByText('Another account operation is pending.', { exact: true }).waitFor();
    assert.deepEqual(await massCard(pending.page).locator('.card-body p').allInnerTexts(), [`Another account operation is pending. ${CARD_TEXT}`]); assert.equal(await massTrigger(pending.page).isDisabled(), true);
    assert.equal(calls(pending.fixture, api.Operation_PreviewMassRetry).length, 0);
    await pending.context.close();
    // The owner's summary cannot be read: the count of the current failed jobs is unknown, which is not zero.
    const unknown = await massScene(fixture => { fixture.activityFailure = 'synthetic summary failure'; });
    const card = massCard(unknown.page), chip = card.getByText('count unknown', { exact: true }); await chip.waitFor();
    assert.doesNotMatch(await chip.getAttribute('class'), /chip-danger/);
    assert.deepEqual(await card.locator('.card-body p').allInnerTexts(), [`The unfiltered current failed job count is unknown. Refresh your owner summary before retrying. ${CARD_TEXT}`]);
    assert.deepEqual(await card.getByRole('definition').allTextContents(), ['unknown', 'counted in the preview']); assert.equal(await massTrigger(unknown.page).isDisabled(), true); assert.equal(await card.getByRole('link').count(), 0);
    assert.equal(calls(unknown.fixture, api.Operation_PreviewMassRetry).length, 0);
    await unknown.context.close();
  });

  // Amendment 5, A5.1: "no progress is tracked and no status is asked" is of the request that renewed none, and of it alone.
  await rig.run('a later mass retry that renews no conversation leaves the progress of an earlier one as it is: the region names the earlier request, its status alone is read, and the reads go on while it has a pending conversation', async () => {
    // The owner has two current jobs: one failed for a stored decision that does not verify, the other queued.
    const other = '00000000-0000-4000-8000-0000000000b2';
    const { context, page, fixture } = await massScene(fixture => {
      fixture.jobs = [...fixture.jobs, new api.JobInfo(other, '00000000-0000-4000-8000-0000000000b3', fixture.headRevision, api.JobState.Queued, 0, undefined, 0, undefined, undefined)];
      unmatched(fixture, () => true); fixture.statusCounts = [0n, 0n, 0n, 1n];
    });
    // The first mass retry renews the one conversation: its cohort is tracked and read.
    await applyMass(page); await massProgress(page).getByText('0 complete · 0 superseded · 0 failed · 1 pending', { exact: true }).waitFor();
    const first = calls(fixture, api.Operation_ApplyMassRetry)[0].requestId;
    const tracked = ['Mass retry progress', `Accepted mass retry ${first} · target profile target-profile`, 'Conversations to annotate again: 1. Acceptance is not completion; conversations that fail later are not added.', '0 complete · 0 superseded · 0 failed · 1 pending', WAITING, AS_OF_READ];
    assert.deepEqual(await massProgress(page).locator('h3, p').allInnerTexts(), tracked);
    await massCard(page).getByText('0 eligible', { exact: true }).waitFor();
    // Then the other job fails with another code, and the owner's summary is read again: one current failed job.
    const failed = job => job.id === other ? job.with({ state: api.JobState.Failed, attempts: 3, error: 'model-http' }) : job;
    fixture.jobs = fixture.jobs.map(failed); fixture.activityJobs = fixture.activityJobs.map(row => row.job.id === other ? row.with({ job: failed(row.job), retryable: true }) : row);
    await button(main(page), 'Refresh snapshots').click(); await massCard(page).getByText('1 eligible', { exact: true }).waitFor();
    // The second mass retry, on the same page, re-queues that job and renews none: its result is shown under its own request.
    await applyMass(page); await fixture.waitCall(api.Operation_ApplyMassRetry, 2);
    const second = calls(fixture, api.Operation_ApplyMassRetry)[1].requestId; assert.notEqual(second, first);
    await massResult(page).getByText(`Target profile target-profile · request ${second}`, { exact: true }).waitFor(); await massDialog(page).waitFor({ state: 'detached' });
    assert.deepEqual(await massResult(page).locator('h3, p').allInnerTexts(), ['Mass retry applied', 'Server queued 1 indexing jobs: 1 as a plain retry, 0 to be annotated and embedded again (0 windows). This does not establish Complete job state or index publication.', `Target profile target-profile · request ${second}`, ...RESULT_NOTES]);
    assert.equal(fixture.massRetryExecutions, 2);
    // The region is the first request's still: nothing is tracked or asked for the second, which has no cohort.
    assert.equal(await massProgress(page).count(), 1); assert.deepEqual(await massProgress(page).locator('h3, p').allInnerTexts(), tracked, 'the earlier mass retry\'s region stays, under its own request and target profile');
    const reads = () => calls(fixture, api.Operation_GetReindexStatus).map(call => call.operation.requestId);
    assert.deepEqual(reads(), [first], 'no status is asked under the second request');
    // The first cohort is read again while it has a pending conversation, and to its end; no read is ever of the second request.
    await advanceClock(page, REINDEX_STATUS_POLL_MS); await fixture.waitCall(api.Operation_GetReindexStatus, 2);
    assert.deepEqual(reads(), [first, first]); assert.deepEqual(await massProgress(page).locator('h3, p').allInnerTexts(), tracked);
    fixture.statusCounts = [1n, 0n, 0n, 0n];
    await advanceClockUntil(page, async () => await massProgress(page).getByText('All 1 conversations were published by this mass retry.', { exact: true }).count() > 0, REINDEX_STATUS_POLL_MS * 3, 'the earlier cohort was not read to its end');
    assert.deepEqual(await massProgress(page).locator('h3, p').allInnerTexts(), ['Mass retry progress', `Accepted mass retry ${first} · target profile target-profile`, 'Conversations to annotate again: 1. Acceptance is not completion; conversations that fail later are not added.', '1 complete · 0 superseded · 0 failed · 0 pending', 'All 1 conversations were published by this mass retry.', AS_OF_READ]);
    await advanceClock(page, REINDEX_STATUS_POLL_MS * 3); assert.deepEqual(reads(), [first, first, first], 'every status read is of the first request, and a settled cohort is not read again');
    assert.equal(await massResult(page).getByText(`Target profile target-profile · request ${second}`, { exact: true }).count(), 1); assert.equal(calls(fixture, api.Operation_ApplyMassRetry).length, 2);
    await context.close();
  });

  rig.finish();
} finally { await rig.close(); }

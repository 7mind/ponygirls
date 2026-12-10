import { useId } from 'react';
import { ActivityJobScope, Operation_ApplyMassRetry, Operation_PreviewMassRetry, Result_MassRetryPreview, Scope, type MassRetryPlan } from './api.ts';
import { read } from './client.ts';
import { addMetadataFilter } from './expression.ts';
import { formatRoute } from './router.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { Glyph } from './Glyph.tsx';
import { jobsRouteFor } from './activity/state.ts';
import { useFailedRetry, type FailedRetryAction, type FailedRetryBlock, type FailedRetryProps } from './failed-retry.ts';
import { UNMATCHED_DECISION, massRetryWarning, massRetryWindows } from './mass-retry.ts';

const MASS_RETRY: FailedRetryAction<MassRetryPlan> = {
  read: connection => read(connection, new Operation_PreviewMassRetry(), reply => reply instanceof Result_MassRetryPreview ? reply.result : null),
  eligible: plan => plan.counts.retry.eligibleCurrentFailed,
  apply: plan => new Operation_ApplyMassRetry(plan.targetProfile, plan.selectionHash, true),
  label: 'Mass retry failed indexing jobs', previewFailed: 'Mass retry preview failed',
};
const DISABLED_REASONS: Readonly<Record<FailedRetryBlock, string>> = {
  scope: 'Read scope is required to preview and mass retry indexing jobs.', connection: 'A verified browser connection is required to preview and mass retry indexing jobs.',
  uncertain: 'Resolve the uncertain operation before requesting another mass retry preview.', applying: 'Applying the confirmed mass retry…', busy: 'Another account operation is pending.',
  loading: 'Loading read-only mass retry preview…', 'count-unknown': 'The unfiltered current failed job count is unknown. Refresh your owner summary before retrying.', 'none-eligible': 'No current failed indexing jobs are eligible.',
};
// The plan's populations as the dialog's definition list, in the confirmed mockup's rows (unit MR, version 2).
function MassRetryPreviewCounts({ plan }: { plan: MassRetryPlan }) {
  const counts = plan.counts, retry = counts.retry, renewed = counts.renewed.toLocaleString();
  return <dl className="dl" aria-label="Mass retry preview populations">
    <dt>Will be re-queued</dt><dd>{counts.requeued.toLocaleString()} failed jobs · accepted work is kept, as in a plain retry</dd>
    <dt>Will be annotated again</dt><dd>{renewed} conversations · {massRetryWindows(counts)}</dd>
    <dt>Excluded</dt><dd>historical failed: {retry.supersededRevisionFailed.toLocaleString()} superseded revision · {retry.obsoleteProfileFailed.toLocaleString()} obsolete profile · {retry.supersededRevisionAndProfileFailed.toLocaleString()} superseded revision and profile</dd>
    <dt>Unchanged</dt><dd>current: {retry.unchangedQueued.toLocaleString()} Queued · {retry.unchangedRunning.toLocaleString()} Running · {retry.unchangedComplete.toLocaleString()} Complete</dd>
    <dt>Current pipeline target</dt><dd><code>{plan.targetProfile}</code></dd>
    <dt>Earlier index views</dt><dd>of the {renewed} conversations: unavailable after each replacement; the original source stays readable</dd>
    <dt>Search meanwhile</dt><dd>published generations stay; word search finds them</dd>
  </dl>;
}
/** Maintenance card "Mass retry of failed indexing jobs" (unit MR): the retry card's mechanism (failed-retry.ts) over the
  * mass retry's plan: every current failed job is queued, and those that failed for a stored annotation decision that does
  * not verify are annotated and embedded again. A read-only preview in a confirmation dialog, then one explicit Apply. */
export function MassRetry(props: FailedRetryProps) {
  return <OwnerMassRetry key={JSON.stringify([props.user.id, props.stats.activeId, props.stats.generation, props.user.scopes.includes(Scope.Read)])} {...props}/>;
}
function OwnerMassRetry(props: FailedRetryProps) {
  const retry = useFailedRetry(props, MASS_RETRY), { eligibleFailed, plan } = retry;
  const headingId = useId(), explanationId = useId();
  const disabledReason = retry.block === null ? null : DISABLED_REASONS[retry.block];
  const eligible = plan === null ? null : plan.counts.retry.eligibleCurrentFailed;
  return <section className="card" aria-labelledby={headingId} data-maintenance="mass-retry">
    <div className="card-head"><h2 id={headingId}>Mass retry of failed indexing jobs</h2><span className={eligibleFailed !== null && eligibleFailed > 0n ? 'chip chip-danger' : 'chip'}>{eligibleFailed === null ? 'count unknown' : `${eligibleFailed.toLocaleString()} eligible`}</span></div>
    <div className="card-body stack"><p className="small muted" id={explanationId}>{disabledReason !== null && <><strong>{disabledReason}</strong> </>}Re-queues every current failed job under the target profile, as “Retry all current failed indexing jobs” does. In addition, the conversations whose job failed <code>{UNMATCHED_DECISION}</code> are annotated and embedded again from their first window: their stored annotation decisions cannot be verified, so a plain retry fails again.</p>
      <dl className="dl dl-fixed"><dt>Eligible now</dt><dd>{eligibleFailed === null ? 'unknown' : <><strong>{eligibleFailed.toLocaleString()}</strong> current failed</>}</dd><dt>Annotated again</dt><dd>counted in the preview</dd></dl></div>
    <div className="card-foot"><button type="button" className="btn" disabled={!retry.canPreview} aria-describedby={explanationId} onClick={retry.preview}>Mass retry failed indexing jobs</button>
      {eligibleFailed !== null && eligibleFailed > 0n && <a className="btn btn-ghost" href={formatRoute(jobsRouteFor(addMetadataFilter('', 'status', 'failed'), ActivityJobScope.Current))}>View the {eligibleFailed.toLocaleString()} jobs</a>}</div>
    {retry.open && <ConfirmDialog title={eligible === null ? 'Mass retry failed indexing jobs?' : `Mass retry ${eligible.toLocaleString()} failed indexing jobs?`} wide={true} confirmLabel={eligible === null ? 'Mass retry jobs' : `Mass retry ${eligible.toLocaleString()} jobs`} danger={true}
      confirmDisabled={!retry.canApply} onConfirm={retry.apply} onCancel={retry.cancel}>
      {plan !== null && <p>Queues Failed jobs at the current source HEAD and target profile. {plan.counts.renewed.toLocaleString()} of these conversations are annotated and embedded again; other jobs and the index profile stay unchanged.</p>}
      {retry.conflict && <p role="status">The selection or target profile changed. Review a fresh preview and confirm again; the previous selection has not been resubmitted.</p>}
      {retry.loading && <p role="status">Loading read-only mass retry preview…</p>}{retry.applying && <p role="status">Applying the confirmed mass retry…</p>}
      {retry.error !== null && <div className="notice notice-danger" role="alert">{retry.error}</div>}
      {plan !== null && <>{plan.counts.renewed > 0n && <div className="notice notice-warn"><Glyph name="alert"/><div>{massRetryWarning(plan.counts)}</div></div>}
        <MassRetryPreviewCounts plan={plan}/>
        {plan.counts.retry.eligibleCurrentFailed === 0n && <p>No current failed jobs are eligible in this preview. Historical failures are excluded.</p>}
        <label className="check"><input type="checkbox" checked={retry.confirmed} disabled={retry.blocked || plan.counts.retry.eligibleCurrentFailed <= 0n} onChange={event => retry.setConfirmed(event.target.checked)}/>I confirm retrying all {plan.counts.retry.eligibleCurrentFailed.toLocaleString()} eligible current failed indexing jobs under this target profile and annotating {plan.counts.renewed.toLocaleString()} of these conversations again. Their existing publications remain until atomic replacement; old derived generation pins then become unavailable.</label></>}
      {!retry.loading && !retry.applying && plan === null && retry.error === null && !retry.conflict && <p>Request a new preview before confirming another mass retry.</p>}
    </ConfirmDialog>}
  </section>;
}

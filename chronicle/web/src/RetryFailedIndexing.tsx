import { useId } from 'react';
import { ActivityJobScope, Operation_ApplyRetryFailed, Operation_PreviewRetryFailed, Result_RetryFailedPreview, Scope, type RetryFailedCounts, type RetryFailedPlan } from './api.ts';
import { read } from './client.ts';
import { addMetadataFilter } from './expression.ts';
import { formatRoute } from './router.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { jobsRouteFor } from './activity/state.ts';
import { useFailedRetry, type FailedRetryAction, type FailedRetryBlock, type FailedRetryProps } from './failed-retry.ts';
import './retry-failed.css';

export type RetryFailedIndexingProps = FailedRetryProps;

export function RetryFailedCountsTable({ counts, caption }: { counts: RetryFailedCounts; caption: string }) {
  const rows = [
    { label: 'Eligible current failed jobs', count: counts.eligibleCurrentFailed },
    { label: 'Historical failed · superseded revision (excluded)', count: counts.supersededRevisionFailed },
    { label: 'Historical failed · obsolete profile (excluded)', count: counts.obsoleteProfileFailed },
    { label: 'Historical failed · superseded revision and profile (excluded)', count: counts.supersededRevisionAndProfileFailed },
    { label: 'Current Queued (unchanged)', count: counts.unchangedQueued },
    { label: 'Current Running (unchanged)', count: counts.unchangedRunning },
    { label: 'Current Complete (unchanged)', count: counts.unchangedComplete },
  ];
  return <table className="retry-failed-counts"><caption>{caption}</caption><thead><tr><th scope="col">Population</th><th scope="col">Jobs</th></tr></thead><tbody>{rows.map(row => <tr key={row.label}><th scope="row">{row.label}</th><td>{row.count.toString()}</td></tr>)}</tbody></table>;
}

// The preview's populations as the dialog's definition list: every count of the plan, grouped as the mockup groups them.
function RetryFailedPreviewCounts({ counts }: { counts: RetryFailedCounts }) {
  return <dl className="dl retry-failed-preview" aria-label="Retry preview populations">
    <dt>Will be re-queued</dt><dd><strong>{counts.eligibleCurrentFailed.toString()}</strong> eligible current failed jobs</dd>
    <dt>Excluded</dt><dd>historical failed: {counts.supersededRevisionFailed.toString()} superseded revision · {counts.obsoleteProfileFailed.toString()} obsolete profile · {counts.supersededRevisionAndProfileFailed.toString()} superseded revision and profile</dd>
    <dt>Unchanged</dt><dd>current: {counts.unchangedQueued.toString()} Queued · {counts.unchangedRunning.toString()} Running · {counts.unchangedComplete.toString()} Complete</dd>
  </dl>;
}
const RETRY: FailedRetryAction<RetryFailedPlan> = {
  read: connection => read(connection, new Operation_PreviewRetryFailed(), reply => reply instanceof Result_RetryFailedPreview ? reply.result : null),
  eligible: plan => plan.counts.eligibleCurrentFailed,
  apply: plan => new Operation_ApplyRetryFailed(plan.targetProfile, plan.selectionHash, true),
  label: 'Retry current failed indexing jobs', previewFailed: 'Retry preview failed',
};
const DISABLED_REASONS: Readonly<Record<FailedRetryBlock, string>> = {
  scope: 'Read scope is required to preview and retry indexing jobs.', connection: 'A verified browser connection is required to preview and retry indexing jobs.',
  uncertain: 'Resolve the uncertain operation before requesting another retry preview.', applying: 'Applying the confirmed indexing retry…', busy: 'Another account operation is pending.',
  loading: 'Loading read-only retry preview…', 'count-unknown': 'The unfiltered current failed job count is unknown. Refresh your owner summary before retrying.', 'none-eligible': 'No current failed indexing jobs are eligible.',
};
/** Maintenance card "Retry failed indexing jobs" (spec §3.1): a read-only preview in a confirmation dialog, then one explicit Apply. */
export function RetryFailedIndexing(props: RetryFailedIndexingProps) {
  return <OwnerRetryFailedIndexing key={JSON.stringify([props.user.id, props.stats.activeId, props.stats.generation, props.user.scopes.includes(Scope.Read)])} {...props}/>;
}
function OwnerRetryFailedIndexing(props: RetryFailedIndexingProps) {
  const retry = useFailedRetry(props, RETRY), { eligibleFailed, plan } = retry, summary = props.summary;
  const headingId = useId(), explanationId = useId();
  const disabledReason = retry.block === null ? null : DISABLED_REASONS[retry.block];
  const eligible = plan === null ? null : plan.counts.eligibleCurrentFailed;
  return <section className="card" aria-labelledby={headingId} data-maintenance="retry">
    <div className="card-head"><h2 id={headingId}>Retry failed indexing jobs</h2><span className={eligibleFailed !== null && eligibleFailed > 0n ? 'chip chip-danger' : 'chip'}>{eligibleFailed === null ? 'count unknown' : `${eligibleFailed.toLocaleString()} eligible`}</span></div>
    <div className="card-body stack"><p className="small muted" id={explanationId}>{disabledReason !== null && <><strong>{disabledReason}</strong> </>}Re-queues every current failed job under the target profile, regardless of list filters. Historical failures are excluded. The preview is read-only; Queued is not complete or published. A job that failed annotation-decision-unmatched fails again at the same window; Mass retry takes those.</p>
      <dl className="dl dl-fixed"><dt>Eligible now</dt><dd>{eligibleFailed === null ? 'unknown' : <><strong>{eligibleFailed.toLocaleString()}</strong> current failed</>}</dd><dt>Excluded</dt><dd>{summary === null ? 'unknown' : `${summary.historical.failed.toLocaleString()} historical failed`}</dd></dl></div>
    <div className="card-foot"><button type="button" className="btn btn-primary" disabled={!retry.canPreview} aria-describedby={explanationId} onClick={retry.preview}>Retry all current failed indexing jobs</button>
      {eligibleFailed !== null && eligibleFailed > 0n && <a className="btn btn-ghost" href={formatRoute(jobsRouteFor(addMetadataFilter('', 'status', 'failed'), ActivityJobScope.Current))}>View the {eligibleFailed.toLocaleString()} jobs</a>}</div>
    {retry.open && <ConfirmDialog title={eligible === null ? 'Retry failed indexing jobs?' : `Retry ${eligible.toLocaleString()} failed indexing jobs?`} wide={true} confirmLabel={eligible === null ? 'Retry jobs' : `Retry ${eligible.toLocaleString()} jobs`} danger={false}
      confirmDisabled={!retry.canApply} onConfirm={retry.apply} onCancel={retry.cancel}>
      <p>Queues Failed jobs at the current source HEAD and target profile. Other jobs and the index profile stay unchanged.</p>
      {retry.conflict && <p role="status">The selection or target profile changed. Review a fresh preview and confirm again; the previous selection has not been resubmitted.</p>}
      {retry.loading && <p role="status">Loading read-only retry preview…</p>}{retry.applying && <p role="status">Applying the confirmed indexing retry…</p>}
      {retry.error !== null && <div className="notice notice-danger" role="alert">{retry.error}</div>}
      {plan !== null && <><p>Read-only preview of all your indexing jobs under target profile <code>{plan.targetProfile}</code>.</p><RetryFailedPreviewCounts counts={plan.counts}/>
        {plan.counts.eligibleCurrentFailed === 0n && <p>No current failed jobs are eligible in this preview. Historical failures are excluded.</p>}
        <label className="check"><input type="checkbox" checked={retry.confirmed} disabled={retry.blocked || plan.counts.eligibleCurrentFailed <= 0n} onChange={event => retry.setConfirmed(event.target.checked)}/>I confirm retrying all {plan.counts.eligibleCurrentFailed.toString()} eligible current failed indexing jobs under this target profile.</label></>}
      {!retry.loading && !retry.applying && plan === null && retry.error === null && !retry.conflict && <p>Request a new preview before confirming another retry.</p>}
    </ConfirmDialog>}
  </section>;
}

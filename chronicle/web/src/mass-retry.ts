import type { MassRetryCounts, MassRetryResult, ReindexStatusResult } from './api.ts';
import type { RebuildCohort } from './reindex-status.ts';
// The mass retry of the owner's failed indexing jobs (unit MR): what its client says of the server's counts. Every
// sentence is the confirmed mockup's (version 2), with a count's place filled by the server's count: nothing is computed.
/** The code of a job's failure for a stored annotation decision that does not verify (the server's
  * `UnmatchedDecision.code`): a retry of such a job fails again at the same window, and a mass retry renews it. */
export const UNMATCHED_DECISION = 'annotation-decision-unmatched';
/** The cohort of a mass retry: the conversations that it renewed, under its request and its target profile. A mass
  * retry that renewed none has no cohort (the server answers its status `not-found`): nothing is tracked or asked
  * for that request. The page's observation takes it for no new acceptance (useRebuildProgress), so the progress
  * region of an earlier mass retry that the page still tracks stays: it names its own request and target profile
  * and goes on reading its own cohort while that has pending conversations. A later mass retry that renews a
  * conversation takes its place. */
export function massRetryCohort(result: MassRetryResult): RebuildCohort | null {
  return result.counts.renewed > 0n ? { requestId: result.requestId, targetProfile: result.targetProfile, total: result.counts.renewed, kind: 'mass retry' } : null;
}
/** The windows of the renewed conversations: the counts that their failed jobs recorded, added up. Where some recorded
  * none the number is a known part, and the conversations without a count are named beside it. */
export function massRetryWindows(counts: MassRetryCounts): string {
  return `${counts.renewedWindows.toLocaleString()} windows${counts.renewedWithoutWindowCount > 0n ? `; ${counts.renewedWithoutWindowCount.toLocaleString()} conversations have no recorded window count` : ''}`;
}
/** The result's sentence: the jobs that the apply queued, by their treatment. */
export function massRetryQueued(counts: MassRetryCounts): string {
  return `Server queued ${counts.retry.eligibleCurrentFailed.toLocaleString()} indexing jobs: ${counts.requeued.toLocaleString()} as a plain retry, ${counts.renewed.toLocaleString()} to be annotated and embedded again (${massRetryWindows(counts)}). This does not establish Complete job state or index publication.`;
}
/** The confirmation's warning, shown where a conversation is renewed. */
export function massRetryWarning(counts: MassRetryCounts): string {
  return `${counts.renewed.toLocaleString()} conversations (${massRetryWindows(counts)}) are annotated again by the annotation model, at least one request for each window, and embedded again; this uses model capacity until each replacement completes. Until each is published again, these conversations are found as they are now: by words only where their index is of an earlier embedding space.`;
}
/** What a verified status of the cohort concludes: what this request published, never what is published now. */
export function massRetryConclusion(status: ReindexStatusResult): string {
  if (status.complete === status.total) return `All ${status.total.toLocaleString()} conversations were published by this mass retry.`;
  if (status.pending === 0n) return 'Settled with failed or superseded conversations. Failed ones are listed under Jobs (status: failed); a superseded one has a newer revision or another target, or was removed.';
  return 'Waiting for publications; acceptance is not completion.';
}

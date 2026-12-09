import type { MassRetryCounts, MassRetryResult, ReindexStatusResult } from './api.ts';
import type { RebuildCohort } from './reindex-status.ts';
// Unit MR (the mass retry), before its client: the members that the unit cases name, each saying nothing. The cases
// (tests/mass-retry.test.ts) are red against these for the sentence or the cohort that is missing.
export function massRetryCohort(_result: MassRetryResult): RebuildCohort | null { return null; }
export function massRetryWindows(_counts: MassRetryCounts): string { return ''; }
export function massRetryQueued(_counts: MassRetryCounts): string { return ''; }
export function massRetryWarning(_counts: MassRetryCounts): string { return ''; }
export function massRetryConclusion(_status: ReindexStatusResult): string { return ''; }

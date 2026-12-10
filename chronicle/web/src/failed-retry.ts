import { useEffect, useRef, useState } from 'react';
import { Scope, type ActivityResult, type Operation, type UserInfo } from './api.ts';
import type { ChronicleConnection } from './client.ts';
import type { MutationState } from './mutations.ts';
import type { ManagerStats } from './transport/types.ts';

export interface FailedRetryProps { connection: ChronicleConnection; stats: ManagerStats; user: UserInfo; actions: MutationState; summary: ActivityResult | null }
/** What a plan of the owner's failed jobs binds its apply to. */
export interface FailedRetryPlan { readonly targetProfile: string; readonly selectionHash: string }
/** One of the two owner-wide actions on the current failed jobs (the retry, the mass retry): how its plan is read, how many
  * jobs a plan selects, the apply of a plan with its label, and the words for a preview failure that carries none. */
export interface FailedRetryAction<Plan extends FailedRetryPlan> {
  read(connection: ChronicleConnection): Promise<Plan>;
  eligible(plan: Plan): bigint;
  apply(plan: Plan): Operation;
  readonly label: string;
  readonly previewFailed: string;
}
/** Why the action cannot be asked for now: the first of these that holds, in this order. */
export type FailedRetryBlock = 'scope' | 'connection' | 'uncertain' | 'applying' | 'busy' | 'loading' | 'count-unknown' | 'none-eligible';
export interface FailedRetryState<Plan extends FailedRetryPlan> {
  /** The unfiltered current failed jobs of the owner's summary; null while it is unknown. */
  readonly eligibleFailed: bigint | null;
  readonly block: FailedRetryBlock | null;
  readonly blocked: boolean; readonly canPreview: boolean;
  readonly open: boolean; readonly loading: boolean; readonly applying: boolean; readonly conflict: boolean;
  readonly plan: Plan | null; readonly error: string | null;
  readonly confirmed: boolean; setConfirmed(value: boolean): void;
  /** Whether Apply may be sent: a plan that selects a job, explicitly confirmed. */
  readonly canApply: boolean;
  preview(): void; apply(): void; cancel(): void;
}
/** The mechanism of a Maintenance card that previews the owner's current failed jobs in a confirmation dialog and applies
  * one explicitly confirmed plan (spec §3.1): one read-only plan at a time, never a plan of an earlier connection or
  * request; a direct conflict of the confirmed selection reads a new plan and resubmits nothing; an invalidated
  * connection closes the preview. */
export function useFailedRetry<Plan extends FailedRetryPlan>({ connection, stats, user, actions, summary }: FailedRetryProps, action: FailedRetryAction<Plan>): FailedRetryState<Plan> {
  const [open, setOpen] = useState(false), [loading, setLoading] = useState(false), [applying, setApplying] = useState(false), [confirmed, setConfirmed] = useState(false);
  const [plan, setPlan] = useState<Plan | null>(null), [error, setError] = useState<string | null>(null), [conflict, setConflict] = useState(false);
  const sequence = useRef(0), lastApplyHash = useRef<string | null>(null), previewHash = useRef<string | null>(null), currentConnection = useRef(connection);
  currentConnection.current = connection;
  const canRead = user.scopes.includes(Scope.Read);
  const eligibleFailed = summary === null ? null : summary.current.failed;
  const blocked = !canRead || stats.activeId === null || actions.busy || actions.uncertain !== null || loading || applying;
  const canPreview = !blocked && eligibleFailed !== null && eligibleFailed > 0n;
  function closePreview() {
    sequence.current++; lastApplyHash.current = null; previewHash.current = null;
    setOpen(false); setLoading(false); setApplying(false); setConfirmed(false); setPlan(null); setError(null); setConflict(false);
  }
  useEffect(() => {
    closePreview();
    const unsubscribe = connection.onInvalidate(() => closePreview());
    return () => { sequence.current++; unsubscribe(); };
  }, [connection]);
  async function preview(afterConflict: boolean) {
    if (blocked || (!afterConflict && (eligibleFailed === null || eligibleFailed <= 0n))) return;
    const request = ++sequence.current;
    lastApplyHash.current = null; previewHash.current = null;
    setOpen(true); setLoading(true); setConfirmed(false); setPlan(null); setError(null); setConflict(afterConflict);
    try {
      const result = await action.read(connection);
      if (sequence.current !== request || currentConnection.current !== connection) return;
      previewHash.current = result.selectionHash; setPlan(result);
    } catch (cause) {
      if (sequence.current === request && currentConnection.current === connection) setError(cause instanceof Error ? cause.message : action.previewFailed);
    } finally { if (sequence.current === request && currentConnection.current === connection) setLoading(false); }
  }
  // A direct conflict of the confirmed selection reads a new plan; nothing is resubmitted.
  useEffect(() => {
    if (actions.errorCode !== 'conflict' || actions.busy || applying || lastApplyHash.current === null || lastApplyHash.current !== previewHash.current) return;
    lastApplyHash.current = null; setConfirmed(false); setPlan(null);
    void preview(true);
  }, [actions.errorCode, actions.busy, applying]);
  const canApply = canPreview && plan !== null && confirmed && action.eligible(plan) > 0n;
  async function apply() {
    if (!canPreview || plan === null || !confirmed || action.eligible(plan) <= 0n) return;
    const request = sequence.current;
    lastApplyHash.current = plan.selectionHash;
    setConfirmed(false); setPlan(null); setApplying(true);
    const applied = await actions.run(action.apply(plan), action.label);
    if (sequence.current !== request || currentConnection.current !== connection) return;
    setApplying(false);
    if (applied) closePreview();
  }
  const block: FailedRetryBlock | null = !canRead ? 'scope' : stats.activeId === null ? 'connection' : actions.uncertain !== null ? 'uncertain' : applying ? 'applying' : actions.busy ? 'busy' : loading ? 'loading' : eligibleFailed === null ? 'count-unknown' : eligibleFailed <= 0n ? 'none-eligible' : null;
  return { eligibleFailed, block, blocked, canPreview, open, loading, applying, conflict, plan, error, confirmed, setConfirmed, canApply, preview: () => void preview(false), apply: () => void apply(), cancel: () => { if (!applying) closePreview(); } };
}

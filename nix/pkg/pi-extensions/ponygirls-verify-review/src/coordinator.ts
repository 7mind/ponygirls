import { createHash } from "node:crypto";
import type { Contract } from "./plan.ts";

export interface Candidate {
  readonly base: string;
  readonly head: string;
  readonly revision: string;
  readonly changes: string;
}
export interface Execution { readonly ok: boolean; readonly output: string; readonly truncated: boolean }
export type Role = "initial" | "return" | "second";
export interface Decision { readonly verdict: "approve" | "revise" | "blocked"; readonly note: string }
export interface Review extends Decision { readonly role: Role }
export interface Exchange { readonly revision: string; readonly changes: string; readonly focus: string; readonly answer: Decision }
export interface Packet extends Candidate {
  readonly requirements: string;
  readonly evidence: Pick<Receipt, "revision" | "contract" | "checks">;
  readonly focus: string;
  readonly role: Role;
  readonly previous: readonly Exchange[];
}
export interface VerificationHost {
  snapshot(plan: Contract, signal: AbortSignal): Promise<Candidate>;
  check(worktree: string, command: string, signal: AbortSignal): Promise<Execution>;
  review(packet: Packet, signal: AbortSignal): Promise<Decision>;
}
export interface Thread {
  readonly plan: Contract;
  readonly history: Exchange[];
}
export interface Evidence { readonly id: string; readonly passed: boolean; readonly covers: string[]; readonly failure?: string }
export interface Receipt {
  readonly outcome: "passed" | "revise" | "blocked";
  readonly revision: string;
  readonly contract: string;
  readonly checks: Evidence[];
  readonly reviews: Review[];
  readonly reason?: string;
}
export const MAX_ROUNDS = 3;
const FAILURE_LIMIT = 1800;
const PASS_MARKER = "VERIFY_REVIEW_PASS ";
const SECOND_FOCUS = "Independently check the full contract, interactions and boundary cases. Look for a concrete counterexample.";

export function digest(data: string): string {
  return createHash("sha256").update(data).digest("hex");
}

function proof(plan: Contract, result: Execution): string[] {
  if (result.truncated) return [];
  const lines = new Set(result.output.split(/\r?\n/));
  return plan.cases.flatMap(c => lines.has(PASS_MARKER + c.id) ? [c.id] : []);
}

/** A round always starts with empty evidence. Only the primary's public exchanges travel across rounds. */
export async function verify(host: VerificationHost, thread: Thread, risk: string, signal: AbortSignal): Promise<Receipt> {
  const { plan, history } = thread;
  signal.throwIfAborted();
  if (history.length >= MAX_ROUNDS) throw new Error("Review limit reached; escalate unresolved findings to the owner");
  const candidate = await host.snapshot(plan, signal);
  if (plan.base === undefined) plan.base = candidate.base;
  const contract = digest(JSON.stringify(plan));
  const checks: Evidence[] = [], reviews: Review[] = [];
  const receipt = { revision: candidate.revision, contract, checks, reviews };
  async function revalidate(): Promise<void> {
    signal.throwIfAborted();
    if ((await host.snapshot(plan, signal)).revision !== candidate.revision || digest(JSON.stringify(plan)) !== contract) {
      throw new Error("Candidate or requirements changed; discard this round and verify again");
    }
    signal.throwIfAborted();
  }
  try {
    const covered = new Set<string>();
    for (const step of [{ id: "suite", command: plan.suite }, ...plan.cases]) {
      if (covered.has(step.id)) continue;
      signal.throwIfAborted();
      const result = await host.check(plan.worktree, step.command, signal);
      const covers = !result.ok ? [] : step.id === "suite" ? proof(plan, result) : [step.id];
      checks.push({ id: step.id, passed: result.ok, covers, ...(!result.ok ? { failure: result.output.slice(-FAILURE_LIMIT) } : {}) });
      if (!result.ok) return { ...receipt, outcome: "blocked", reason: `Check did not pass: ${step.id}` };
      await revalidate();
      for (const id of covers) covered.add(id);
    }
    // Send only this round's successful receipts, never raw command lines, logs or other reviewers' verdicts.
    const evidence = { revision: candidate.revision, contract, checks };
    for (const role of roles(plan.second, history.length > 0)) {
      const independent = role === "second";
      const focus = independent ? SECOND_FOCUS : risk;
      const answer = await host.review({ ...candidate, role, focus, requirements: plan.requirements, evidence, previous: independent ? [] : history.slice() }, signal);
      reviews.push({ role, ...answer });
      await revalidate();
      if (!independent) history.push({ revision: candidate.revision, changes: candidate.changes, focus, answer });
      if (answer.verdict !== "approve") return { ...receipt, outcome: answer.verdict, reason: `${role} reviewer did not approve` };
    }
    return { ...receipt, outcome: "passed" };
  } catch (error) {
    return { ...receipt, outcome: "blocked", reason: error instanceof Error ? error.message : "Unable to verify this revision" };
  }
}

function roles(second: boolean, returning: boolean): Role[] {
  const primary = returning ? "return" : "initial";
  return second ? [primary, "second"] : [primary];
}

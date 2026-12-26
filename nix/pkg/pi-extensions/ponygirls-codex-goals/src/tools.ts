/** Model-tool handlers. Pure logic; Pi ToolDefinition wiring lives in index.ts. */
import type { ModelIds } from "../../model-ids.ts";
import {
  completeFromBudgetLimited,
  blockRecord,
  modelCreate,
  validateObjective,
  validateTokenBudget,
  type GoalId,
  type GoalRecord,
} from "./goal.ts";
import { makeGoalId, type GoalStore, type SidecarEnvelope } from "./store.ts";

export interface ToolOutcome {
  state: GoalRecord | null;
  revision: number;
  remainingTokens: number | null;
  content: string;
  structuredContent: Record<string, unknown>;
  isError: boolean;
}

function remainingTokens(record: GoalRecord | null): number | null {
  if (!record || record.tokenBudget === null) return null;
  return Math.max(0, record.tokenBudget - record.tokensUsed);
}

export function statePayload(record: GoalRecord | null, revision: number, ids: ModelIds): Record<string, unknown> {
  if (!record) {
    return { status: "none", revision };
  }
  return {
    id: ids.short("goal", record.id),
    objective: record.objective,
    status: record.status,
    tokenBudget: record.tokenBudget,
    tokensUsed: record.tokensUsed,
    timeUsedSeconds: record.timeUsedSeconds,
    remainingTokens: remainingTokens(record),
    revision,
    createdAt: record.createdAt,
    updatedAt: record.updatedAt,
  };
}

export function handleCreateGoal(
  store: GoalStore,
  envelope: SidecarEnvelope,
  args: unknown,
  clocks: { nowIso(): string },
  baselineEntryCount: number,
  ids: ModelIds,
): ToolOutcome {
  const previous = statePayload(envelope.goal, envelope.revision, ids);
  const params = (args ?? {}) as { objective?: unknown; token_budget?: unknown };
  const obj = validateObjective(params.objective);
  if (!obj.ok) {
    return {
      state: envelope.goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(envelope.goal),
      content: `create_goal rejected: ${obj.error.message} Create only after an explicit user, system, or developer request; do not infer goal creation from an ordinary task.`,
      structuredContent: { ...previous, error: obj.error.message },
      isError: true,
    };
  }
  const budget = validateTokenBudget(params.token_budget ?? null);
  if (!budget.ok) {
    return {
      state: envelope.goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(envelope.goal),
      content: `create_goal rejected: ${budget.error.message} Set a token budget only when requested.`,
      structuredContent: { ...previous, error: budget.error.message },
      isError: true,
    };
  }
  const created = modelCreate(
    envelope.goal,
    { objective: obj.value, tokenBudget: budget.value },
    clocks,
    { makeId: () => makeGoalId() },
  );
  if (!created.ok) {
    return {
      state: envelope.goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(envelope.goal),
      content: `create_goal rejected: ${created.error.message}`,
      structuredContent: { ...previous, error: created.error.message },
      isError: true,
    };
  }
  // Resolve the presentation before committing: a failed allocation must not hide a successful mutation.
  const payload = statePayload(created.value, envelope.revision, ids);
  const committed = store.commit(envelope.revision, (current) => ({
    ...current,
    goal: created.value,
    cleared: false,
    clearedAt: null,
    chargedEntryIds: [],
    baselineEntryCount,
    remainderMs: 0,
    dispatch: null,
  }));
  if (!committed.ok) {
    return {
      state: envelope.goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(envelope.goal),
      content: `create_goal failed: ${committed.error.message}.${committed.error.code === "indeterminate" ? " The sidecar may already contain the new state; recovery is required." : " The proposed transition was not committed."}`,
      structuredContent: { ...previous, error: committed.error.message },
      isError: true,
    };
  }
  const record = committed.value.goal!;
  return {
    state: record,
    revision: committed.value.revision,
    remainingTokens: remainingTokens(record),
    content: `Goal created (${payload.id}). Objective: ${record.objective}. Status: active.${record.tokenBudget !== null ? ` Budget: ${record.tokenBudget} tokens.` : ""}`,
    structuredContent: { ...payload, revision: committed.value.revision },
    isError: false,
  };
}

export function handleGetGoal(envelope: SidecarEnvelope, ids: ModelIds): ToolOutcome {
  const record = envelope.goal;
  const payload = statePayload(record, envelope.revision, ids);
  if (!record) {
    return {
      state: null,
      revision: envelope.revision,
      remainingTokens: null,
      content: "No current goal. State observations cannot declare completion.",
      structuredContent: payload,
      isError: false,
    };
  }
  return {
    state: record,
    revision: envelope.revision,
    remainingTokens: remainingTokens(record),
    content: `Goal ${payload.id}: status ${record.status}. Objective: ${record.objective}. Used ${record.tokensUsed}${record.tokenBudget !== null ? ` of ${record.tokenBudget}` : ""} tokens in ${record.timeUsedSeconds.toFixed(1)}s.`,
    structuredContent: payload,
    isError: false,
  };
}

export function handleUpdateGoal(
  store: GoalStore,
  envelope: SidecarEnvelope,
  args: unknown,
  clocks: { nowIso(): string },
  ids: ModelIds,
): ToolOutcome {
  const previous = statePayload(envelope.goal, envelope.revision, ids);
  const params = (args ?? {}) as { status?: unknown };
  if (params.status !== "complete" && params.status !== "blocked") {
    return {
      state: envelope.goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(envelope.goal),
      content: "update_goal rejected: status must be one of complete, blocked. Pausing is user-only via /goal pause or Escape. Resume, clear, objective edits, and budget transitions are outside the model tool schema.",
      structuredContent: { ...previous, error: "invalid status" },
      isError: true,
    };
  }
  const goal = envelope.goal;
  if (!goal) {
    return {
      state: null,
      revision: envelope.revision,
      remainingTokens: null,
      content: "update_goal rejected: no current goal.",
      structuredContent: { ...previous, error: "no goal" },
      isError: true,
    };
  }
  const now = { nowIso: () => clocks.nowIso() };
  const next =
    params.status === "complete"
      ? completeFromBudgetLimited(goal, now)
      : blockRecord(goal, now);
  if (!next.ok) {
    return {
      state: goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(goal),
      content: `update_goal rejected: ${next.error.message}`,
      structuredContent: { ...previous, error: next.error.message },
      isError: true,
    };
  }
  const payload = statePayload(next.value, envelope.revision, ids);
  const committed = store.commit(envelope.revision, (current) => ({
    ...current,
    goal: next.value,
    dispatch: null,
  }));
  if (!committed.ok) {
    return {
      state: goal,
      revision: envelope.revision,
      remainingTokens: remainingTokens(goal),
      content: `update_goal failed: ${committed.error.message}.${committed.error.code === "indeterminate" ? " The sidecar may already contain the new state; recovery is required." : " The proposed transition was not committed."}`,
      structuredContent: { ...previous, error: committed.error.message },
      isError: true,
    };
  }
  const record = committed.value.goal!;
  const remaining = remainingTokens(record);
  const consumption =
    record.tokenBudget !== null && params.status === "complete"
      ? ` Final consumption: ${record.tokensUsed} of ${record.tokenBudget} tokens in ${record.timeUsedSeconds.toFixed(1)}s.`
      : "";
  const guidance =
    params.status === "complete"
      ? " Report the successful result and final usage in your visible follow-up reply; it remains in the transcript."
      : " Autonomous continuation stops. State the blocking cause and evidence in your visible reply.";
  return {
    state: record,
    revision: committed.value.revision,
    remainingTokens: remaining,
    content: `Goal ${payload.id} is now ${record.status}.${consumption}${guidance}`,
    structuredContent: { ...payload, revision: committed.value.revision },
    isError: false,
  };
}

export const MODEL_TOOL_NAMES = ["create_goal", "get_goal", "update_goal"] as const;

export function validateGoalId(value: unknown): value is GoalId {
  return typeof value === "string" && value.length > 0;
}

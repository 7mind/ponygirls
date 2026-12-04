/**
 * Border badge for session goals, shown while an unfinished goal exists.
 * Published through ctx.ui.setWidget under GOAL_STATUS_KEY as a
 * borderBottomLeft badge on the editor's border (styling is applied at
 * publish time; a theme switch restyles at the next goal change).
 */
import { type BorderBadge, type Fact, type FactSegment, type FactsState, formatCompact, fractionState, type PonySummary } from "@ponygirls/pi-ui";
import type { GoalRecord } from "./goal.ts";
import type { GoalSnapshotResult } from "./pane.ts";
import { formatDuration, GOAL_STATUS_LOOK } from "./presentation.ts";

/** Border widget key for the bottom-left badge. */
export const GOAL_STATUS_KEY = "goal";

export const GOAL_GLYPH = "🎯";
const PERCENT = 100;
/** One word for both limits: either way the goal waits for more allowance. */
const LIMIT_LABEL = "limit";

/**
 * What the badge reports, or null when there is no goal to indicate (none or
 * complete — the badge is cleared). A goal at work is the glyph alone, or the
 * used share of its token budget; a goal that stopped names why. Narrow
 * borders keep the percentage, or a non-colour status marker.
 */
export function goalBadge(goal: GoalRecord | null): BorderBadge | null {
  if (!goal) return null;
  switch (goal.status) {
    case "complete":
      return null;
    case "active": {
      if (goal.tokenBudget === null) return { glyph: GOAL_GLYPH, state: "running", label: "", compact: "" };
      const fraction = goal.tokensUsed / goal.tokenBudget;
      const percent = `${Math.round(fraction * PERCENT)}%`;
      return { glyph: GOAL_GLYPH, state: fractionState(fraction), label: percent, compact: percent };
    }
    case "paused":
      return { glyph: GOAL_GLYPH, state: "attention", label: goal.status, compact: GOAL_STATUS_LOOK.paused.glyph };
    case "blocked":
      return { glyph: GOAL_GLYPH, state: "error", label: goal.status, compact: GOAL_STATUS_LOOK.blocked.glyph };
    case "usage_limited":
    case "budget_limited":
      return { glyph: GOAL_GLYPH, state: "error", label: LIMIT_LABEL, compact: GOAL_STATUS_LOOK[goal.status].glyph };
  }
}

/** Longest objective or error text given to the /pony overview; a longer one is cut and ends in `…`. */
const OVERVIEW_TEXT_CHARS = 80;
const ELLIPSIS = "…";

function cutText(text: string): string {
  const chars = Array.from(text);
  return chars.length > OVERVIEW_TEXT_CHARS ? `${chars.slice(0, OVERVIEW_TEXT_CHARS - ELLIPSIS.length).join("")}${ELLIPSIS}` : text;
}

/** What the /pony overview shows in a session without a file, which cannot hold a goal. */
export const UNSAVED_SESSION_OVERVIEW: PonySummary = {
  state: { text: "no goal · session not saved", state: "settled" },
  facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "a goal needs a saved session" }] }]],
};

/**
 * The row's state, classified as the badge classifies the goal. Two differences: a goal
 * at work is running also while its share of the budget is ok, and a complete goal,
 * which has no badge, is settled.
 */
function overviewState(goal: GoalRecord): FactsState {
  switch (goal.status) {
    case "active": {
      if (goal.tokenBudget === null) return { text: "active", state: "running" };
      const fraction = goal.tokensUsed / goal.tokenBudget;
      const share = fractionState(fraction);
      return { text: `active · ${Math.round(fraction * PERCENT)}% of ${formatCompact(goal.tokenBudget)}`, state: share === "ok" ? "running" : share };
    }
    case "paused":
      return { text: "paused", state: "attention" };
    case "blocked":
      return { text: "blocked", state: "error" };
    case "usage_limited":
      return { text: "usage-limited", state: "error" };
    case "budget_limited":
      return { text: "budget-limited", state: "error" };
    case "complete":
      return { text: "complete", state: "settled" };
  }
}

/** Tokens against the budget, coloured once the used share needs attention, or the tokens used without a budget; then the time at work. Zeros are left out. */
function budgetFacts(goal: GoalRecord): Fact[] {
  const value: FactSegment[] = [];
  if (goal.tokenBudget !== null) {
    const share = fractionState(goal.tokensUsed / goal.tokenBudget);
    const text = `${formatCompact(goal.tokensUsed)} of ${formatCompact(goal.tokenBudget)} tokens`;
    value.push(share === "ok" ? { text } : { text, state: share });
  } else if (goal.tokensUsed > 0) {
    value.push({ text: `${formatCompact(goal.tokensUsed)} tokens used` });
  }
  if (goal.timeUsedSeconds > 0) value.push({ text: `${formatDuration(goal.timeUsedSeconds)} at work` });
  return value.length === 0 ? [] : [{ label: "Budget", value }];
}

/** The goal as the /goal pane loads it, for the row and the widget of the /pony overview. */
export function goalOverview(snapshot: GoalSnapshotResult): PonySummary {
  if (!snapshot.ok) {
    return {
      state: { text: "unreadable", state: "error" },
      facts: [[{ label: "State", value: [{ text: "goal state unreadable", state: "error" }, { text: cutText(snapshot.error) }] }]],
    };
  }
  const goal = snapshot.value.goal;
  if (goal === null) {
    return {
      state: { text: "no goal", state: "settled" },
      facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "/goal <objective> sets one" }] }]],
    };
  }
  return { state: overviewState(goal), facts: [[{ label: "Objective", value: [{ text: cutText(goal.objective) }] }, ...budgetFacts(goal)]] };
}

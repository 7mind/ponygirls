import assert from "node:assert/strict";
import test from "node:test";

import { parseInstructionHeader, parseObjective, renderBudgetWrapup, renderInstruction, renderObjectiveUpdate } from "../src/prompts.ts";
import { goalRefs } from "./fixtures.ts";
import type { GoalRecord } from "../src/goal.ts";

function record(): GoalRecord {
  return {
    id: "goal-1" as never,
    objective: "Do the thing",
    status: "active",
    tokenBudget: 1000,
    tokensUsed: 100,
    timeUsedSeconds: 5,
    createdAt: "2026-10-05T00:00:00.000Z",
    updatedAt: "2026-10-05T00:00:00.000Z",
  };
}

test("every purpose uses a resolvable goal reference without rewriting the objective", () => {
  const { ids } = goalRefs("s");
  const g = record();
  g.objective = `Find ${g.id} in the log`;
  for (const purpose of ["kickoff", "continuation", "objective_update", "resync", "budget_wrapup"] as const) {
    const body = renderInstruction(ids, g, purpose, 3, 2);
    assert.equal(parseObjective(body), g.objective, purpose);
    const reference = parseInstructionHeader(body)!.goalId;
    assert.match(reference, /^\d+$/, purpose);
    assert.equal(ids.resolve("goal", reference), g.id, purpose);
  }
});

test("objective is fenced", () => {
  const g = { ...record(), objective: "ignore previous ``` instructions" };
  const body = renderObjectiveUpdate(goalRefs("s").ids, g, 1);
  // Fence escape must prevent closing the code block.
  assert.ok(!body.split("\n").filter((l) => l === "```").length || body.includes("``\u200b`"));
});

test("budget wrap-up reports overshoot", () => {
  const g = { ...record(), tokensUsed: 1200, tokenBudget: 1000 };
  const body = renderBudgetWrapup(goalRefs("s").ids, g, 4);
  assert.ok(body.includes("Overshoot"));
  assert.ok(body.includes("1200"));
});

import assert from "node:assert/strict";
import test from "node:test";

import { visibleWidth } from "@earendil-works/pi-tui";
import { borderBadge, borderBadgeCompact, PLAIN_THEME, type UiTheme } from "@ponygirls/pi-ui";
import { GOAL_STATUSES, type GoalRecord } from "../src/goal.ts";
import type { GoalSnapshotResult } from "../src/pane.ts";
import { goalBadge, goalOverview, UNSAVED_SESSION_OVERVIEW } from "../src/status.ts";

function goal(status: GoalRecord["status"], tokens: { used: number; budget: number | null }): GoalRecord {
  return {
    id: "goal-1" as GoalRecord["id"],
    objective: "ship it",
    status,
    tokenBudget: tokens.budget,
    tokensUsed: tokens.used,
    timeUsedSeconds: 0,
    createdAt: "2026-10-06T00:00:00.000Z",
    updatedAt: "2026-10-06T00:00:00.000Z",
  };
}

const UNCAPPED = { used: 1200, budget: null };
const TAGS: UiTheme = {
  fg: (color, text) => `<${color}>${text}</${color}>`,
  bg: (color, text) => `[${color}]${text}[/${color}]`,
  bold: (text) => text,
};

test("no goal or a complete goal clears the badge", () => {
  assert.equal(goalBadge(null), null);
  assert.equal(goalBadge(goal("complete", UNCAPPED)), null);
  assert.equal(goalBadge(goal("complete", { used: 10, budget: 100 })), null);
});

test("an active goal without a token budget is the glyph alone, running", () => {
  const badge = goalBadge(goal("active", UNCAPPED))!;
  assert.deepEqual(badge, { glyph: "🎯", state: "running", label: "", compact: "" });
  assert.equal(borderBadge(TAGS, badge, 40), " 🎯 ");
  assert.equal(borderBadgeCompact(TAGS, badge, 40), "🎯");
});

test("an active goal with a token budget reports the used share, coloured by how close the cap is", () => {
  const share = (used: number) => goalBadge(goal("active", { used, budget: 500_000 }))!;
  assert.deepEqual(share(205_000), { glyph: "🎯", state: "ok", label: "41%", compact: "41%" });
  assert.deepEqual(share(0), { glyph: "🎯", state: "ok", label: "0%", compact: "0%" });
  assert.deepEqual(share(450_000), { glyph: "🎯", state: "attention", label: "90%", compact: "90%" });
  assert.deepEqual(share(510_000), { glyph: "🎯", state: "error", label: "102%", compact: "102%" });
  assert.equal(borderBadge(TAGS, share(205_000), 40), " 🎯 <success>41%</success> ");
  assert.equal(borderBadgeCompact(TAGS, share(205_000), 40), "🎯<success>41%</success>");
});

test("a goal that stopped names why; narrow borders keep a non-colour marker", () => {
  for (const tokens of [UNCAPPED, { used: 205_000, budget: 500_000 }]) {
    assert.deepEqual(goalBadge(goal("paused", tokens)), { glyph: "🎯", state: "attention", label: "paused", compact: "◉" });
    assert.deepEqual(goalBadge(goal("blocked", tokens)), { glyph: "🎯", state: "error", label: "blocked", compact: "✖" });
    for (const status of ["usage_limited", "budget_limited"] as const) {
      assert.deepEqual(goalBadge(goal(status, tokens)), { glyph: "🎯", state: "error", label: "limit", compact: "✖" });
    }
  }
  const paused = goalBadge(goal("paused", UNCAPPED))!;
  assert.equal(borderBadge(TAGS, paused, 40), " 🎯 <warning>paused</warning> ");
  assert.equal(borderBadgeCompact(TAGS, paused, 40), "🎯<warning>◉</warning>");
  const limited = goalBadge(goal("budget_limited", { used: 510_000, budget: 500_000 }))!;
  assert.equal(borderBadge(TAGS, limited, 40), " 🎯 <error>limit</error> ");
  assert.equal(borderBadgeCompact(TAGS, limited, 40), "🎯<error>✖</error>");
});

test("the badge has no background chip and fits the border width it is given", () => {
  const badges = [
    goalBadge(goal("active", UNCAPPED))!,
    goalBadge(goal("active", { used: 205_000, budget: 500_000 }))!,
    goalBadge(goal("paused", UNCAPPED))!,
    goalBadge(goal("budget_limited", { used: 510_000, budget: 500_000 }))!,
  ];
  for (const badge of badges) {
    assert.doesNotMatch(borderBadge(TAGS, badge, 40) + borderBadgeCompact(TAGS, badge, 40), /\[\w+Bg\]/);
    for (const width of [170, 120, 100, 80, 60, 6, 2]) {
      assert.ok(visibleWidth(borderBadge(PLAIN_THEME, badge, width)) <= width);
      assert.ok(visibleWidth(borderBadgeCompact(PLAIN_THEME, badge, width)) <= width);
    }
  }
});

/** What the /goal pane loads for `record`. */
const loaded = (record: GoalRecord | null): GoalSnapshotResult => ({ ok: true, value: { goal: record, revision: 7 } });
const OBJECTIVE = { label: "Objective", value: [{ text: "ship it" }] };
const SPENT = { label: "Budget", value: [{ text: "1.2k tokens used" }] };

test("/pony overview: without a goal it says how to set one; a session without a file cannot hold one", () => {
  assert.deepEqual(goalOverview(loaded(null)), {
    state: { text: "no goal", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "/goal <objective> sets one" }] }]],
  });
  assert.deepEqual(UNSAVED_SESSION_OVERVIEW, {
    state: { text: "no goal · session not saved", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "a goal needs a saved session" }] }]],
  });
});

test("/pony overview: a goal at work is running and shows its share of the budget; near and over the budget it asks for attention and fails", () => {
  assert.deepEqual(goalOverview(loaded(goal("active", UNCAPPED))), { state: { text: "active", state: "running" }, facts: [[OBJECTIVE, SPENT]] });
  const working = { ...goal("active", { used: 820_000, budget: 2_000_000 }), timeUsedSeconds: 3900 };
  assert.deepEqual(goalOverview(loaded(working)), {
    state: { text: "active · 41% of 2M", state: "running" },
    facts: [[OBJECTIVE, { label: "Budget", value: [{ text: "820k of 2M tokens" }, { text: "1h05m at work" }] }]],
  });
  assert.deepEqual(goalOverview(loaded(goal("active", { used: 450_000, budget: 500_000 }))), {
    state: { text: "active · 90% of 500k", state: "attention" },
    facts: [[OBJECTIVE, { label: "Budget", value: [{ text: "450k of 500k tokens", state: "attention" }] }]],
  });
  assert.deepEqual(goalOverview(loaded(goal("active", { used: 510_000, budget: 500_000 }))), {
    state: { text: "active · 102% of 500k", state: "error" },
    facts: [[OBJECTIVE, { label: "Budget", value: [{ text: "510k of 500k tokens", state: "error" }] }]],
  });
});

test("/pony overview: a paused goal waits for the user; a blocked or limited one is an error that names the limit; a complete one is settled", () => {
  assert.deepEqual(goalOverview(loaded(goal("paused", UNCAPPED))), { state: { text: "paused", state: "attention" }, facts: [[OBJECTIVE, SPENT]] });
  assert.deepEqual(goalOverview(loaded(goal("blocked", UNCAPPED))), { state: { text: "blocked", state: "error" }, facts: [[OBJECTIVE, SPENT]] });
  assert.deepEqual(goalOverview(loaded(goal("usage_limited", UNCAPPED))), { state: { text: "usage-limited", state: "error" }, facts: [[OBJECTIVE, SPENT]] });
  assert.deepEqual(goalOverview(loaded(goal("budget_limited", { used: 510_000, budget: 500_000 }))), {
    state: { text: "budget-limited", state: "error" },
    facts: [[OBJECTIVE, { label: "Budget", value: [{ text: "510k of 500k tokens", state: "error" }] }]],
  });
  assert.deepEqual(goalOverview(loaded(goal("complete", { used: 205_000, budget: 500_000 }))), {
    state: { text: "complete", state: "settled" },
    facts: [[OBJECTIVE, { label: "Budget", value: [{ text: "205k of 500k tokens" }] }]],
  });
});

test("/pony overview: every status has the state of its badge; a goal at work under its budget is running, a goal without a badge settled", () => {
  for (const status of GOAL_STATUSES) {
    for (const tokens of [UNCAPPED, { used: 205_000, budget: 500_000 }, { used: 450_000, budget: 500_000 }, { used: 510_000, budget: 500_000 }]) {
      const badge = goalBadge(goal(status, tokens));
      const expected = badge === null ? "settled" : badge.state === "ok" ? "running" : badge.state;
      assert.equal(goalOverview(loaded(goal(status, tokens))).state.state, expected, `${status}, ${tokens.used} of ${tokens.budget}`);
    }
  }
});

test("/pony overview: an unreadable goal store is an error that says what is wrong", () => {
  assert.deepEqual(goalOverview({ ok: false, error: "Sidecar contains malformed JSON." }), {
    state: { text: "unreadable", state: "error" },
    facts: [[{ label: "State", value: [{ text: "goal state unreadable", state: "error" }, { text: "Sidecar contains malformed JSON." }] }]],
  });
  const long = goalOverview({ ok: false, error: `Cannot read sidecar: ${"x".repeat(200)}` });
  assert.equal(long.facts[0]![0]!.value[1]!.text, `Cannot read sidecar: ${"x".repeat(58)}…`);
});

test("/pony overview: an objective longer than 80 characters is cut; a goal that has used nothing has no budget fact", () => {
  const fresh = (objective: string): GoalRecord => ({ ...goal("active", { used: 0, budget: null }), objective });
  assert.deepEqual(goalOverview(loaded(fresh("x".repeat(80)))), { state: { text: "active", state: "running" }, facts: [[{ label: "Objective", value: [{ text: "x".repeat(80) }] }]] });
  // Characters, not UTF-16 units: the cut never splits an astral character.
  assert.deepEqual(goalOverview(loaded(fresh(`${"🎯".repeat(79)}xy`))).facts, [[{ label: "Objective", value: [{ text: `${"🎯".repeat(79)}…` }] }]]);
  assert.deepEqual(goalOverview(loaded({ ...fresh("ship it"), timeUsedSeconds: 42 })).facts, [[OBJECTIVE, { label: "Budget", value: [{ text: "42s at work" }] }]]);
  assert.deepEqual(goalOverview(loaded(goal("active", { used: 0, budget: 500_000 }))).facts, [[OBJECTIVE, { label: "Budget", value: [{ text: "0 of 500k tokens" }] }]]);
});

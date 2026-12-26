/** Collapsed transcript forms and reading instruction tags back from the rendered text. */
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import type { GoalRecord } from "../src/goal.ts";
import { goalRefs } from "./fixtures.ts";
import {
  parseExecutionIndex,
  parseInstructionHeader,
  parseObjective,
  renderBudgetWrapup,
  renderContinuation,
  renderKickoff,
  renderObjectiveUpdate,
  renderResync,
} from "../src/prompts.ts";
import {
  BannerLine,
  clearedSummary,
  instructionSummary,
  isClearedNotice,
  isCommitMeta,
  isPauseNotice,
  messageText,
  pauseNoticeSummary,
  type TranscriptTheme,
} from "../src/transcript.ts";

const TAGS: TranscriptTheme = {
  fg: (color, text) => `<${color}>${text}</${color}>`,
  bg: (color, text) => `[${color}]${text}[/${color}]`,
};
const PLAIN: TranscriptTheme = { fg: (_color, text) => text, bg: (_color, text) => text };

const goal: GoalRecord = {
  id: "e498e4d2-ba50-4388-9c53-5d38d6badf24" as GoalRecord["id"],
  objective: "Fix ```fences``` and\nwrap",
  status: "active",
  tokenBudget: 500_000,
  tokensUsed: 1200,
  timeUsedSeconds: 6,
  createdAt: "2026-10-30T20:46:48.973Z",
  updatedAt: "2026-10-30T20:46:48.973Z",
};

test("instruction tags, execution index, and objective read back from every rendered instruction", () => {
  const { ids } = goalRefs("s");
  const rendered = [
    renderKickoff(ids, goal, 1),
    renderContinuation(ids, goal, 2, 7),
    renderObjectiveUpdate(ids, goal, 3),
    renderResync(ids, goal, 4),
    renderBudgetWrapup(ids, { ...goal, status: "budget_limited" }, 5),
  ];
  const goalId = ids.short("goal", goal.id);
  assert.deepEqual(
    rendered.map((content) => parseInstructionHeader(content)),
    [
      { purpose: "kickoff", goalId, revision: 1, status: "active" },
      { purpose: "continuation", goalId, revision: 2, status: "active" },
      { purpose: "objective_update", goalId, revision: 3, status: "active" },
      { purpose: "resync", goalId, revision: 4, status: "active" },
      { purpose: "budget_wrapup", goalId, revision: 5, status: "budget_limited" },
    ],
  );
  for (const content of rendered) assert.equal(parseObjective(content), goal.objective);
  assert.equal(parseExecutionIndex(rendered[1]!), 7);
  assert.equal(parseExecutionIndex(rendered[0]!), null);
  assert.equal(parseInstructionHeader("[codex-goal:unknown goal=x rev=1 status=active] X"), null);
  assert.equal(parseInstructionHeader("plain text"), null);
});

test("a collapsed instruction names kind, status, objective, and size", () => {
  const { ids } = goalRefs("s");
  const kickoff = renderKickoff(ids, goal, 1);
  const lines = kickoff.split("\n").length;
  assert.equal(
    instructionSummary(TAGS, kickoff, "ctrl+o"),
    `<customMessageLabel>◎ goal</customMessageLabel><customMessageText> · kickoff · </customMessageText><success>active</success>` +
      `<customMessageText> · “Fix \`\`\`fences\`\`\` and wrap” · ${lines} lines ▸ ctrl+o</customMessageText>`,
  );
  const continuation = renderContinuation(ids, goal, 2, 3);
  assert.equal(instructionSummary(PLAIN, continuation, "ctrl+o"), `◎ goal · continuation 3 · active · ${continuation.split("\n").length} lines ▸ ctrl+o`);
  assert.match(instructionSummary(PLAIN, renderObjectiveUpdate(ids, goal, 3), "ctrl+o")!, /^◎ goal · objective update · active · “Fix/);
  assert.match(instructionSummary(PLAIN, renderResync(ids, goal, 4), "ctrl+o")!, /^◎ goal · resync · active · /);
  assert.match(instructionSummary(TAGS, renderBudgetWrapup(ids, { ...goal, status: "budget_limited" }, 5), "ctrl+o")!, /✖ goal.* · budget wrap-up · .*<error>budget_limited<\/error>/);
  assert.match(instructionSummary(PLAIN, kickoff, "")!, / lines$/);
  assert.equal(instructionSummary(PLAIN, "Some other text", "ctrl+o"), null);
});

test("messageText joins text parts as pi's default renderer does", () => {
  assert.equal(messageText("plain"), "plain");
  assert.equal(messageText([{ type: "text", text: "a" }, { type: "image" }, { type: "text", text: "b" }]), "a\nb");
});

test("pause notices and a clear have one-line forms; other data does not qualify", () => {
  const pause = { text: "Goal paused (g).", at: "t", event: "paused" as const, goalId: "g", revision: 474, timeUsedSeconds: 6 };
  assert.ok(isPauseNotice(pause));
  assert.ok(!isPauseNotice({ text: "Goal paused (g).", at: "t" }));
  assert.equal(
    pauseNoticeSummary(TAGS, pause),
    "<warning>◉ goal paused</warning><customMessageText> · 6s · /goal resume</customMessageText>",
  );
  assert.ok(isCommitMeta({ sessionId: "s", goalId: "g", revision: 2 }));
  assert.ok(!isCommitMeta({ sessionId: "s" }));
  assert.ok(!isCommitMeta(null));
  assert.equal(clearedSummary(TAGS), "<muted>🎯 goal cleared</muted>");
  assert.ok(isClearedNotice({ text: "Goal cleared. Transcript entries retained.", at: "t" }));
  assert.ok(!isClearedNotice({ text: "Goal cleared.", at: "t" }));
  assert.ok(!isClearedNotice(pause));
});

test("a banner line fills exactly the width on the custom-message background", () => {
  const banner = new BannerLine(PLAIN, "◎ goal · kickoff · active · “a long objective that will not fit”", 1);
  for (const width of [120, 40, 1]) {
    const [line] = banner.render(width);
    assert.equal(visibleWidth(line!), width);
  }
  assert.match(new BannerLine(TAGS, "x", 1).render(4)[0]!, /^\[customMessageBg\] x {2}\[\/customMessageBg\]$/);
});

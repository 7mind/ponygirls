import assert from "node:assert/strict";
import test from "node:test";

import { visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME, borderBadge, borderBadgeCompact, type UiTheme } from "@ponygirls/pi-ui";
import { bgBadge, bgOverview, countRunning } from "../src/status.ts";
import type { TaskRecord } from "../src/protocol.ts";

function task(state: TaskRecord["state"], phase: TaskRecord["phase"] = null): TaskRecord {
  return {
    id: "t",
    seq: 1,
    sessionId: "s",
    label: "l",
    command: "true",
    cwd: "/",
    createdAt: "2026-10-06T00:00:00.000Z",
    startedAt: null,
    endedAt: null,
    activation: "a",
    state,
    phase,
    revision: 1,
    exit: null,
    reason: null,
    reasonDetail: null,
    logPath: "tasks/t/terminal.log",
    logBytes: 0,
    notify: true,
    event: null,
    pid: null,
    pgid: null,
    interruptedActivation: null,
    clearing: false,
    cleanupUnconfirmed: false,
  } as TaskRecord;
}

test("no tasks or only finalized tasks clear the status", () => {
  assert.equal(bgBadge([]), null);
  assert.equal(countRunning([]), 0);
  const finalized = [task("completed"), task("failed"), task("dead")];
  assert.equal(countRunning(finalized), 0);
  assert.equal(bgBadge(finalized), null);
});

test("any running phase counts as active", () => {
  const phases: Array<TaskRecord["phase"]> = ["starting", "running", "closing", "stopping", null];
  for (const phase of phases) {
    assert.equal(countRunning([task("running", phase)]), 1);
  }
});

/** Styling as visible tags; a background would show as `[token]`. */
const TAGGED: UiTheme = { fg: (color, text) => `<${color}>${text}</${color}>`, bg: (color, text) => `[${color}]${text}[/${color}]`, bold: (text) => text };

test("the badge is the glyph and the number of running tasks in the running colour, without a chip", () => {
  const one = bgBadge([task("running")]);
  assert.deepEqual(one, { glyph: "🛠️", state: "running", label: "1", compact: "1" });
  assert.equal(borderBadge(TAGGED, one!, 80), " 🛠️ <accent>1</accent> ");
  assert.equal(borderBadgeCompact(TAGGED, one!, 80), "🛠️<accent>1</accent>");
  const two = bgBadge([task("running"), task("completed"), task("running")]);
  assert.equal(borderBadge(TAGGED, two!, 80), " 🛠️ <accent>2</accent> ");
  assert.equal(borderBadgeCompact(TAGGED, two!, 80), "🛠️<accent>2</accent>");
  for (const width of [3, 60, 80, 100, 120, 170]) {
    assert.ok(visibleWidth(borderBadge(PLAIN_THEME, two!, width)) <= width, `full form at ${width}`);
    assert.ok(visibleWidth(borderBadgeCompact(PLAIN_THEME, two!, width)) <= width, `compact form at ${width}`);
  }
  assert.equal(borderBadge(PLAIN_THEME, two!, 80), " 🛠️ 2 ");
  assert.equal(borderBadgeCompact(PLAIN_THEME, two!, 80), "🛠️2");
});

const NOW = Date.parse("2026-10-06T00:04:12.000Z");
/** A session with a file whose status backend is reachable. */
const REACHABLE = { statusError: null, sessionSaved: true };

function unfinished(label: string, startedAt: string | null): TaskRecord {
  return { ...task("running", "running"), label, startedAt };
}

function failed(reason: TaskRecord["reason"]): TaskRecord {
  return { ...task("failed"), reason };
}

test("/pony overview: without tasks it says who starts them; finished tasks are settled, and a failed one is named without changing the state", () => {
  assert.deepEqual(bgOverview({ ...REACHABLE, tasks: [] }, NOW), {
    state: { text: "no tasks", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no tasks" }, { text: "the model starts them with bg_task" }] }]],
  });
  // A task stopped on request is not a failure, as in the /bg pane; neither is one whose outcome is unknown.
  assert.deepEqual(bgOverview({ ...REACHABLE, tasks: [task("completed"), failed("terminated"), task("dead")] }, NOW), {
    state: { text: "3 finished", state: "settled" },
    facts: [[{ label: "Finished", value: [{ text: "3 this session" }] }]],
  });
  assert.deepEqual(bgOverview({ ...REACHABLE, tasks: [failed("exit_nonzero"), task("completed"), failed("session_shutdown"), failed("terminated")] }, NOW), {
    state: { text: "4 finished", state: "settled" },
    facts: [[{ label: "Finished", value: [{ text: "4 this session" }, { text: "2 failed", state: "error" }] }]],
  });
});

test("/pony overview: unfinished tasks are running; the widget names the newest three, each with how long it has run", () => {
  assert.deepEqual(bgOverview({ ...REACHABLE, tasks: [unfinished("nix build .#verify-chronicle", "2026-10-06T00:00:00.000Z"), failed("exit_nonzero"), task("completed")] }, NOW), {
    state: { text: "1 running", state: "running" },
    facts: [[
      { label: "Running", value: [{ text: "nix build .#verify-chronicle 4m12s" }] },
      { label: "Finished", value: [{ text: "2 this session" }, { text: "1 failed", state: "error" }] },
    ]],
  });
  // Newest first, as the list the badge is published from; a task not started yet counts from its admission.
  const four = [unfinished("lint", null), task("completed"), unfinished("tests", "2026-10-06T00:04:00.000Z"), unfinished("build", "2026-10-05T22:59:12.000Z"), unfinished("oldest", "2026-10-05T00:00:00.000Z")];
  assert.deepEqual(bgOverview({ ...REACHABLE, tasks: four }, NOW), {
    state: { text: "4 running", state: "running" },
    facts: [[
      { label: "Running", value: [{ text: "lint 4m12s" }, { text: "tests 12s" }, { text: "build 1h5m" }] },
      { label: "Finished", value: [{ text: "1 this session" }] },
    ]],
  });
  const long = bgOverview({ ...REACHABLE, tasks: [unfinished("x".repeat(200), "2026-10-06T00:04:00.000Z")] }, NOW);
  assert.deepEqual(long.facts, [[{ label: "Running", value: [{ text: `${"x".repeat(79)}… 12s` }] }]]);
});

test("/pony overview: a status-backend outage asks for attention and says why, above the last known tasks", () => {
  const lost = { statusError: "SUPERVISOR_LOST: the task supervisor exited", sessionSaved: true };
  assert.deepEqual(bgOverview({ ...lost, tasks: [unfinished("sleepy", "2026-10-06T00:04:00.000Z"), task("completed")] }, NOW), {
    state: { text: "backend unreachable", state: "attention" },
    facts: [[
      { label: "State", value: [{ text: "backend unreachable", state: "attention" }, { text: "SUPERVISOR_LOST: the task supervisor exited" }] },
      { label: "Running", value: [{ text: "sleepy 12s" }] },
      { label: "Finished", value: [{ text: "1 this session" }] },
    ]],
  });
  // Nothing is known about tasks: the reason stands alone, without the hint of an empty list.
  assert.deepEqual(bgOverview({ statusError: `CONFIG_MISSING: ${"y".repeat(200)}`, sessionSaved: true, tasks: [] }, NOW), {
    state: { text: "backend unreachable", state: "attention" },
    facts: [[{ label: "State", value: [{ text: "backend unreachable", state: "attention" }, { text: `CONFIG_MISSING: ${"y".repeat(63)}…` }] }]],
  });
});

test("/pony overview: in a session without a file background tasks are off", () => {
  assert.deepEqual(bgOverview({ statusError: null, sessionSaved: false, tasks: [] }, NOW), {
    state: { text: "off · session not saved", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "off" }, { text: "this session is not saved (--no-session)" }] }]],
  });
});

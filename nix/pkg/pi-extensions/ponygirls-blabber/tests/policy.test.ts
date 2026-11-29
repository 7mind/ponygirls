import assert from "node:assert/strict";
import test from "node:test";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import {
  afterOwnUserMessages, decideDelivery, isDirect, isOwnUserMessage, OWN_USER_MESSAGE_RULES, OWN_USER_MESSAGE_VARIANT, reportedActivity, splitBatches, WAKE_BUDGET,
  type OwnUserMessageVariant, type WakeMode,
} from "../src/policy.ts";

const AGENT = new AgentInfo("", "", "pi", "s1", "", "");

function message(seq: number, body: string, to: string[] = []): Message {
  return new Message("room", seq, MessageKind.Chat, "alice", "alice/a", ParticipantKind.Agent, AGENT, undefined, to, body, undefined, "2026-11-26T14:00:00.000Z");
}

function personMessage(actor: string, sender: string, to: string[]): Message {
  return new Message("room", 1, MessageKind.Chat, actor, sender, ParticipantKind.Human, undefined, undefined, to, "x", undefined, "2026-11-26T14:00:00.000Z");
}

test("a batch triggers a turn only when its wake mode admits it, budget is left and no abort hold is set", () => {
  // directCount, wake, budget, abortHold -> triggerTurn
  const table: Array<[number, WakeMode, number, boolean, boolean]> = [
    [1, "dm", 8, false, true],
    [3, "dm", 1, false, true],
    [0, "dm", 8, false, false],
    [1, "dm", 0, false, false],
    [1, "dm", 8, true, false],
    [0, "all", 8, false, true],
    [1, "all", 8, false, true],
    [0, "all", 1, false, true],
    [0, "all", 0, false, false],
    [1, "all", 0, false, false],
    [0, "all", 8, true, false],
    [1, "all", 8, true, false],
    [0, "off", 8, false, false],
    [1, "off", 8, false, false],
    [1, "off", 0, true, false],
    [1, "dm", 0, true, false],
  ];
  for (const [direct, wake, budget, abortHold, expected] of table) {
    assert.deepEqual(decideDelivery(direct, wake, budget, abortHold), { triggerTurn: expected },
      `direct=${direct} wake=${wake} budget=${budget} abortHold=${abortHold}`);
  }
});

test("the reported activity (R24): busy during a run; idle and held, then waking off, then a spent budget, then idle", () => {
  // running, wake, budget, abortHold -> activity; the first that applies wins.
  const table: Array<[boolean, WakeMode, number, boolean, Activity]> = [
    [true, "dm", 8, false, Activity.Busy],
    [true, "off", 0, true, Activity.Busy],
    [false, "dm", 8, false, Activity.Idle],
    [false, "all", 1, false, Activity.Idle],
    [false, "off", 8, false, Activity.IdleNoWake],
    [false, "dm", 0, false, Activity.IdleBudgetSpent],
    [false, "all", 0, false, Activity.IdleBudgetSpent],
    [false, "dm", 8, true, Activity.IdleHeld],
    [false, "all", 8, true, Activity.IdleHeld],
    // Several at once: the hold before waking off, waking off before a spent budget.
    [false, "off", 8, true, Activity.IdleHeld],
    [false, "dm", 0, true, Activity.IdleHeld],
    [false, "off", 0, true, Activity.IdleHeld],
    [false, "off", 0, false, Activity.IdleNoWake],
  ];
  for (const [running, wake, budget, abortHold, expected] of table) {
    assert.equal(reportedActivity(running, wake, budget, abortHold), expected, `running=${running} wake=${wake} budget=${budget} abortHold=${abortHold}`);
  }
});

test("a message is direct exactly when it names recipients", () => {
  assert.equal(isDirect(message(1, "x")), false);
  assert.equal(isDirect(message(1, "x", ["bob/b"])), true);
});

test("a pull result is split after ten messages", () => {
  const messages = Array.from({ length: 23 }, (_unused, index) => message(index + 1, "x"));
  const batches = splitBatches(messages);
  assert.deepEqual(batches.map((batch) => batch.map((item) => item.seq)), [
    [1, 2, 3, 4, 5, 6, 7, 8, 9, 10], [11, 12, 13, 14, 15, 16, 17, 18, 19, 20], [21, 22, 23],
  ]);
  assert.deepEqual(splitBatches([]), []);
});

test("a batch holds at most 12 KiB of bodies, counted in UTF-8 bytes", () => {
  const fourKiB = "a".repeat(4096);
  assert.deepEqual(splitBatches([1, 2, 3, 4].map((seq) => message(seq, fourKiB))).map((batch) => batch.map((item) => item.seq)), [[1, 2, 3], [4]]);
  // Three bytes each: 4096 of them are exactly 12 KiB, one more character does not fit.
  const wide = "€".repeat(4096);
  assert.deepEqual(splitBatches([message(1, wide), message(2, "x")]).map((batch) => batch.map((item) => item.seq)), [[1], [2]]);
  assert.deepEqual(splitBatches([message(1, "€".repeat(4095)), message(2, "abc")]).map((batch) => batch.map((item) => item.seq)), [[1, 2]]);
});

test("a body larger than the batch bound forms its own batch and order is kept", () => {
  const large = "b".repeat(13 * 1024);
  const batches = splitBatches([message(1, "x"), message(2, large), message(3, "y"), message(4, "z")]);
  assert.deepEqual(batches.map((batch) => batch.map((item) => item.seq)), [[1], [2], [3, 4]]);
});

test("a message is the own user's exactly when it is a chat message of the person of the confirmed account", () => {
  assert.equal(isOwnUserMessage(personMessage("pavel", "pavel/human", []), "pavel"), true);
  assert.equal(isOwnUserMessage(personMessage("pavel", "pavel/human", ["pavel/ponygirls-1"]), "pavel"), true);
  assert.equal(isOwnUserMessage(personMessage("alice", "alice/human", []), "pavel"), false, "another account's person");
  assert.equal(isOwnUserMessage(new Message("room", 1, MessageKind.Chat, "pavel", "pavel/reviewer", ParticipantKind.Agent, AGENT, undefined, [], "x", undefined, "t"), "pavel"), false,
    "a sibling session of the account");
  assert.equal(isOwnUserMessage(personMessage("pavel", "alice/human", []), "pavel"), false, "an actor that is not the sender's account");
  assert.equal(isOwnUserMessage(personMessage("pavel", "pavel/boss", []), "pavel"), false, "not the account's person");
  assert.equal(isOwnUserMessage(new Message("room", 1, MessageKind.System, "pavel", "pavel/human", ParticipantKind.Human, undefined, SystemEvent.Topic, [], "x", undefined, "t"), "pavel"), false,
    "a System message");
  assert.equal(isOwnUserMessage(personMessage("pavel", "pavel/human", []), null), false, "no confirmed account");
  assert.equal(isOwnUserMessage(personMessage("", "/human", []), ""), false, "an empty account");
});

/**
 * One table per answer to Q213: the limits before, how many own-user messages the batch holds, whether it holds a
 * direct message and the wake mode, and then the limits after the grant and whether the batch asks for a turn.
 */
type Row = [budget: number, abortHold: boolean, own: number, direct: number, wake: WakeMode, budgetAfter: number, holdAfter: boolean, triggers: boolean];

function check(variant: OwnUserMessageVariant, rows: readonly Row[]): void {
  for (const [budget, abortHold, own, direct, wake, budgetAfter, holdAfter, triggers] of rows) {
    const after = afterOwnUserMessages({ budget, abortHold }, own, OWN_USER_MESSAGE_RULES[variant]);
    const label = `${variant}: budget=${budget} hold=${abortHold} own=${own} direct=${direct} wake=${wake}`;
    assert.deepEqual(after, { budget: budgetAfter, abortHold: holdAfter }, label);
    assert.equal(decideDelivery(direct, wake, after.budget, after.abortHold).triggerTurn, triggers, label);
  }
}

test("Q213 answer 1: a message of the own user restores the budget and lifts both holds, as the user's next prompt", () => {
  check("restore-and-lift", [
    [0, false, 1, 1, "dm", WAKE_BUDGET, false, true],
    [3, true, 1, 1, "dm", WAKE_BUDGET, false, true],
    [0, true, 2, 0, "all", WAKE_BUDGET, false, true],
    // The wake rules stay: a room message waits in dm, nothing wakes in off.
    [0, true, 1, 0, "dm", WAKE_BUDGET, false, false],
    [0, true, 1, 1, "off", WAKE_BUDGET, false, false],
    // Without a message of the own user nothing changes.
    [0, true, 0, 1, "dm", 0, true, false],
    [5, false, 0, 1, "dm", 5, false, true],
  ]);
});

test("Q213 answer 2: a message of the own user restores the budget only; a hold stays", () => {
  check("restore-only", [
    [0, false, 1, 1, "dm", WAKE_BUDGET, false, true],
    [3, true, 1, 1, "dm", WAKE_BUDGET, true, false],
    [0, true, 2, 0, "all", WAKE_BUDGET, true, false],
    [0, false, 1, 0, "dm", WAKE_BUDGET, false, false],
    [0, false, 1, 1, "off", WAKE_BUDGET, false, false],
    [0, true, 0, 1, "dm", 0, true, false],
    [5, false, 0, 1, "dm", 5, false, true],
  ]);
});

test("Q213 answer 3: a message of the own user resets no safety limit", () => {
  check("neither", [
    [0, false, 1, 1, "dm", 0, false, false],
    [3, true, 1, 1, "dm", 3, true, false],
    [0, true, 2, 0, "all", 0, true, false],
    [3, false, 1, 1, "dm", 3, false, true],
    [3, false, 1, 0, "dm", 3, false, false],
    [3, false, 1, 1, "off", 3, false, false],
    [5, false, 0, 1, "dm", 5, false, true],
  ]);
});

test("the owner answered Q213 with answer 2: a message of the own user restores the budget only", () => {
  assert.equal(OWN_USER_MESSAGE_VARIANT, "restore-only");
  assert.deepEqual(OWN_USER_MESSAGE_RULES, {
    "restore-and-lift": { restoresBudget: true, liftsHolds: true },
    "restore-only": { restoresBudget: true, liftsHolds: false },
    neither: { restoresBudget: false, liftsHolds: false },
  });
});

import assert from "node:assert/strict";
import test from "node:test";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { decideDelivery, isDirect, reportedActivity, splitBatches, type WakeMode } from "../src/policy.ts";

function message(seq: number, body: string, to: string[] = []): Message {
  return new Message("room", seq, MessageKind.Chat, "alice/a", new AgentInfo("", "", "pi", "s1", "", ""), to, body, undefined, "2026-11-26T14:00:00Z");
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

test("the reported activity is busy during a run, otherwise whether a direct message would wake the session now", () => {
  // running, wake, budget, abortHold -> activity
  const table: Array<[boolean, WakeMode, number, boolean, Activity]> = [
    [true, "dm", 8, false, Activity.Busy],
    [true, "off", 0, true, Activity.Busy],
    [false, "dm", 8, false, Activity.Idle],
    [false, "all", 1, false, Activity.Idle],
    [false, "off", 8, false, Activity.IdleNoWake],
    [false, "dm", 0, false, Activity.IdleNoWake],
    [false, "all", 0, false, Activity.IdleNoWake],
    [false, "dm", 8, true, Activity.IdleNoWake],
    [false, "all", 8, true, Activity.IdleNoWake],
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

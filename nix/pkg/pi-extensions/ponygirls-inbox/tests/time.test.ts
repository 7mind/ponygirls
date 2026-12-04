import assert from "node:assert/strict";
import test from "node:test";
import { relativeTime, relativeTimeStep } from "../src/time.ts";

// Behavioral-Active × Blackbox × Atomic (specified).
test("relative ages cover minute, hour and day boundaries without rounding up", () => {
  const instant = "2026-01-01T00:00:00Z";
  const start = Date.parse(instant);
  for (const [seconds, expected] of [
    [0, "just now"], [59, "just now"], [60, "1m ago"], [3599, "59m ago"],
    [3600, "1h ago"], [9000, "2h 30m ago"], [86399, "23h 59m ago"],
    [86400, "1d ago"], [183600, "2d 3h ago"],
    [-9000, "in 2h 30m"], [-30, "just now"],
  ] as const) assert.equal(relativeTime(instant, start + seconds * 1000), expected);
  assert.throws(() => relativeTime("invalid", start), RangeError);
  assert.throws(() => relativeTime(instant, NaN), RangeError);
});

// The open inbox asks for a frame when a shown age can have changed, and not on every poll.
test("the step of an age moves whenever its text does", () => {
  const instant = "2026-01-01T00:00:00Z";
  const start = Date.parse(instant);
  let changes = 0;
  // Every second of three days, both directions: a text that changes while its step stays would not be redrawn.
  for (const direction of [1, -1]) {
    for (let seconds = 1; seconds <= 3 * 86_400; seconds++) {
      const before = start + direction * (seconds - 1) * 1_000, now = start + direction * seconds * 1_000;
      if (relativeTime(instant, before) === relativeTime(instant, now)) continue;
      changes++;
      assert.notEqual(relativeTimeStep(instant, before), relativeTimeStep(instant, now), `${direction * seconds} s`);
    }
  }
  assert.ok(changes > 2_000, `the sweep saw ${changes} changes of the text`);
  // And it does not move within a minute, so a poll every second redraws at most once a minute for it.
  assert.equal(relativeTimeStep(instant, start + 60_000), relativeTimeStep(instant, start + 119_999));
  assert.throws(() => relativeTimeStep("not a time", start), RangeError);
});

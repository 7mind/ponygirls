import assert from "node:assert/strict";
import test from "node:test";
import { backoffDelayMs, PRODUCTION_TIMING, type Timing } from "../src/timing.ts";
import { BATCH_MAX_BODY_BYTES, BATCH_MAX_MESSAGES, PULL_LIMIT, WAKE_BUDGET } from "../src/policy.ts";
import { RECOVERY_PROBE_WAIT_MS } from "../src/poller.ts";

test("the production intervals are the specified ones", () => {
  assert.deepEqual({ ...PRODUCTION_TIMING }, {
    pollWaitMs: 25_000,
    pollDeadlineSlackMs: 10_000,
    requestDeadlineMs: 15_000,
    backoffInitialMs: 1_000,
    backoffMaxMs: 300_000,
    retryAfterMaxMs: 3_600_000,
    activityDebounceMs: 250,
    emptyPollFloorMs: 1_000,
    identityDebounceMs: 1_000,
    paneRefreshMs: 20_000,
    paneClockMs: 1_000,
    searchWaitMaxMs: 10_000,
    retryAfterMinMs: 1_000,
    capabilitiesMaxAgeMs: 300_000,
  });
  assert.ok(Object.isFrozen(PRODUCTION_TIMING));
});

test("the production limits are the specified ones", () => {
  assert.deepEqual({ PULL_LIMIT, WAKE_BUDGET, BATCH_MAX_MESSAGES, BATCH_MAX_BODY_BYTES, RECOVERY_PROBE_WAIT_MS },
    { PULL_LIMIT: 20, WAKE_BUDGET: 8, BATCH_MAX_MESSAGES: 10, BATCH_MAX_BODY_BYTES: 12288, RECOVERY_PROBE_WAIT_MS: 0 });
});

test("the production back-off doubles from 1 s and stops at 5 min", () => {
  const delays = Array.from({ length: 11 }, (_unused, index) => backoffDelayMs(PRODUCTION_TIMING, index + 1));
  assert.deepEqual(delays, [1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000]);
  assert.equal(backoffDelayMs(PRODUCTION_TIMING, 10_000), 300_000);
});

test("the back-off follows the timing it is given and refuses a count below one", () => {
  const timing: Timing = { ...PRODUCTION_TIMING, backoffInitialMs: 3, backoffMaxMs: 20 };
  assert.deepEqual([1, 2, 3, 4, 5].map((failures) => backoffDelayMs(timing, failures)), [3, 6, 12, 20, 20]);
  assert.throws(() => backoffDelayMs(timing, 0), /positive failure count/);
});

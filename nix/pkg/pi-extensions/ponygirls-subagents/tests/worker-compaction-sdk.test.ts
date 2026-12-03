/**
 * The compaction settings a worker is given, in force in a real worker process on the real SDK:
 * a local endpoint reports the context size, and the worker's session file shows whether Pi compacted.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { mkdirSync, readdirSync, symlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { KEEP, MODEL, OWN_PROJECT_SETTINGS, PROVIDER, SIZE_LIMIT, sdkRoot, sizeLimits, twoTasks, withScriptedWorkers } from "./real-worker-fixture.ts";

test("a reserve given through the port makes a worker compact at a context size at which a worker given nothing does not", async () => {
  // Control: Pi's built-in reserve (16384) puts the threshold at 183616, above the reported 150000.
  const control = await twoTasks(undefined);
  assert.equal(control.compactions, 0, "given nothing, the worker's own settings decide");
  assert.equal(control.bodies.length, 2, "two answers, no summary request");

  // Given a reserve of 100000 the threshold is 100000.
  const given = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP });
  assert.equal(given.compactions, 1);
  assert.ok(given.bodies.length >= 3, "the summary request reached the endpoint");
  assert.deepEqual(given.asked, [{ provider: PROVIDER, id: MODEL }], "asked once, at the launch, for the worker's model");
  assert.equal(given.bodies.some((body) => SIZE_LIMIT.test(body)), false, "no size limit was given, so the summary prompt states none");
});

test("a threshold the window holds makes a worker compact above it where the given reserve alone would not", async () => {
  const reserveAlone = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP });
  assert.equal(reserveAlone.compactions, 0, "150000 is below 200000 - 16384");
  const withThreshold = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP, compactAtTokens: 120_000 });
  assert.equal(withThreshold.compactions, 1, "150000 is above the threshold of 120000");
});

test("a threshold the window cannot hold leaves the given reserve in force", async () => {
  // 190000 is above 200000 - 16384. Were it applied, the worker would not compact at 150000.
  const run = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP, compactAtTokens: 190_000 });
  assert.equal(run.compactions, 1);
});

test("a given summary limit is stated in the worker's summary request, in characters", async () => {
  const run = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP, summaryTokens: 250 });
  assert.equal(run.compactions, 1);
  const limits = run.bodies.flatMap((body) => { const match = SIZE_LIMIT.exec(body); return match === null ? [] : [match[1]]; });
  assert.deepEqual(limits, ["1000"], "4 characters per token, in the one history summary request");
});

test("a real worker refuses an initialize payload whose compaction values the payload check refuses, and says which", async () => {
  await withScriptedWorkers(async (_dir, initialize) => {
    for (const [agentId, compaction, reason] of [
      ["negative-reserve", { reserveTokens: -1, keepRecentTokens: 20_000 }, /reserveTokens must be a non-negative safe integer/],
      ["unknown-level", { reserveTokens: 100_000, keepRecentTokens: 20_000, thinkingLevel: "session" }, /thinkingLevel must be one of off, minimal, low, medium, high, xhigh, max/],
      ["fractional-limit", { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 0.5 }, /summaryTokens must be a non-negative safe integer/],
    ] as const) {
      const refused = await initialize(agentId, sdkRoot(), compaction);
      assert.equal(refused.ok, false, agentId);
      assert.equal(refused.code, "INVALID", agentId);
      assert.match(refused.message ?? "", reason, agentId);
      assert.equal(refused.sessionId, undefined, "no session was created");
    }
    // The same worker and payload with settings Pi takes: the refusals above are about the values.
    const accepted = await initialize("accepted", sdkRoot(), { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 30_000, thinkingLevel: "low", compactAtTokens: 750_000 });
    assert.equal(accepted.ok, true, accepted.message);
    assert.ok(typeof accepted.sessionId === "string" && accepted.sessionId.length > 0);
  });
});

const PROBED = ["dist", "core", "compaction", "compaction.js"];
const CHECK = "getCompactionSettingsOverrideError";

/**
 * An SDK root that differs from the real one only in the module a worker probes before it takes
 * compaction settings: every entry is a link to the real package's entry, except the directories
 * on the way to that module and the module itself, whose source is `module`.
 */
function sdkRootWith(dir: string, module: string): string {
  let real = sdkRoot();
  let made = dir;
  mkdirSync(made);
  for (const [depth, name] of PROBED.entries()) {
    for (const entry of readdirSync(real)) if (entry !== name) symlinkSync(join(real, entry), join(made, entry));
    real = join(real, name);
    made = join(made, name);
    if (depth < PROBED.length - 1) mkdirSync(made);
    else writeFileSync(made, module);
  }
  return dir;
}

test("a real worker refuses compaction settings its own Pi cannot take: a Pi without the event, a Pi whose check refuses a value", async () => {
  const realModule = join(sdkRoot(), ...PROBED);
  const exported = Object.keys(await import(realModule) as Record<string, unknown>);
  assert.ok(exported.includes(CHECK), "the real package exports the check the worker probes for");
  // The rest of the real module, so that the stand-ins differ from it in the check alone.
  const rest = `export { ${exported.filter((name) => name !== CHECK).join(", ")} } from ${JSON.stringify(realModule)};\n`;
  const given = { reserveTokens: 100_000, keepRecentTokens: 20_000, summaryTokens: 30_000 };
  await withScriptedWorkers(async (dir, initialize) => {
    const withoutEvent = await initialize("without-event", sdkRootWith(join(dir, "sdk-without-event"), rest), given);
    assert.deepEqual([withoutEvent.ok, withoutEvent.code, withoutEvent.sessionId], [false, "INVALID", undefined], withoutEvent.message);
    assert.match(withoutEvent.message ?? "", /this Pi has no compaction_settings event/);

    const refusing = await initialize("refusing-check", sdkRootWith(join(dir, "sdk-refusing-check"),
      `${rest}export function ${CHECK}() { return "invalid reserveTokens: refused by the stand-in"; }\n`), given);
    assert.deepEqual([refusing.ok, refusing.code, refusing.sessionId], [false, "INVALID", undefined], refusing.message);
    assert.match(refusing.message ?? "", /Pi refuses the given compaction settings: invalid reserveTokens: refused by the stand-in/);

    // The same worker and payload on the real SDK root: the refusals above come from the probed module alone.
    const control = await initialize("real-sdk", sdkRoot(), given);
    assert.equal(control.ok, true, control.message);
    assert.ok(typeof control.sessionId === "string" && control.sessionId.length > 0);
  });
});

test("given values go before a settings file in the worker's working directory; a summary limit that was not given stays as that file has it", async () => {
  // Control: the worker's own settings manager reads the file of a trusted project. 150000 is above 200000 - 100000.
  const control = await twoTasks(undefined, OWN_PROJECT_SETTINGS, true);
  assert.equal(control.compactions, 1, "given nothing, the file's reserve is in force");
  assert.deepEqual(sizeLimits(control.bodies), ["2000"], "and so is its summary limit");

  // The given reserve goes before the file's: 150000 is not above 200000 - 16384.
  const reserveGiven = await twoTasks({ reserveTokens: 16_384, keepRecentTokens: KEEP }, OWN_PROJECT_SETTINGS, true);
  assert.equal(reserveGiven.compactions, 0);
  assert.equal(reserveGiven.bodies.length, 2, "two answers, no summary request");

  // No limit was given, so the file's limit stays while the given reserve decides.
  const limitNotGiven = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP }, OWN_PROJECT_SETTINGS, true);
  assert.equal(limitNotGiven.compactions, 1);
  assert.deepEqual(sizeLimits(limitNotGiven.bodies), ["2000"]);
});

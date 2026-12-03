// Layer resolution with origins, and what the compaction_settings handler gives Pi for it.
import assert from "node:assert/strict";
import test from "node:test";
import { resolveCompaction, settingsOverride, summaryThinkingLevel, thresholdOn, windowHolds } from "../src/resolve.ts";

/** settings.json as Home Manager writes it for these sessions, and Pi without any. */
const MANAGED = { enabled: true, reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 };
const STOCK = { enabled: true, reserveTokens: 16384, keepRecentTokens: 20000 };
const NO_LAYERS = { session: {}, project: {}, global: {}, projectTrusted: true, modelDefaults: {} };
const model = (contextWindow, id = "m") => ({ id, contextWindow });
const layers = (patch) => ({ ...NO_LAYERS, ...patch });
const given = (layerPatch, base, modelFacts, level = "high") => settingsOverride(resolveCompaction(layers(layerPatch), base, modelFacts), base, level);

test("with no layer above settings.json nothing is given to Pi, and every field names where it comes from", () => {
  const stock = resolveCompaction(NO_LAYERS, STOCK, model(272000));
  assert.deepEqual([stock.compactAt.origin, stock.summaryTokens.origin, stock.thinkingLevel.origin, stock.keepRecentTokens.origin], ["default", "default", "default", "default"]);
  assert.deepEqual(stock.compactAt.value, { unit: "reserve", value: 16384 });
  assert.equal(stock.compactAt.thresholdTokens, 272000 - 16384);
  assert.equal(settingsOverride(stock, STOCK, "high"), undefined);

  const managed = resolveCompaction(NO_LAYERS, { ...MANAGED, thinkingLevel: "low", keepRecentTokens: 30000 }, model(272000));
  assert.deepEqual([managed.compactAt.origin, managed.compactAt.managedSource, managed.compactAt.thresholdTokens], ["managed", "settings.json", 172000]);
  assert.deepEqual(managed.summaryTokens, { value: 30000, origin: "managed" });
  assert.deepEqual(managed.thinkingLevel, { value: "low", origin: "managed" });
  assert.deepEqual(managed.keepRecentTokens, { value: 30000, origin: "managed" });
  assert.equal(settingsOverride(managed, MANAGED, "high"), undefined, "settings.json stays in force by not being touched");
});

test("a keep-recent value or a reserve equal to Pi's built-in default counts as the default", () => {
  const resolution = resolveCompaction(NO_LAYERS, { ...MANAGED, reserveTokens: 16384 }, model(400000));
  assert.equal(resolution.keepRecentTokens.origin, "default");
  assert.equal(resolution.compactAt.origin, "default");
  assert.equal(resolution.summaryTokens.origin, "managed");
});

test("session beats project beats global beats managed, field by field", () => {
  const resolution = resolveCompaction(layers({
    session: { summaryTokens: 10000 },
    project: { summaryTokens: 20000, thinkingLevel: "low" },
    global: { summaryTokens: 40000, thinkingLevel: "high", keepRecentTokens: 5000, compactAt: { unit: "percent", value: 50 } },
  }), MANAGED, model(400000));
  assert.deepEqual(resolution.summaryTokens, { value: 10000, origin: "session" });
  assert.deepEqual(resolution.thinkingLevel, { value: "low", origin: "project" });
  assert.deepEqual(resolution.keepRecentTokens, { value: 5000, origin: "global" });
  assert.deepEqual([resolution.compactAt.origin, resolution.compactAt.thresholdTokens, resolution.compactAt.reserveTokens], ["global", 200000, 200000]);
  assert.deepEqual(settingsOverride(resolution, MANAGED, "max"), { reserveTokens: 200000, summaryTokens: 10000, keepRecentTokens: 5000, thinkingLevel: "low" });
});

test("an untrusted project's layer does not count", () => {
  const resolution = resolveCompaction(layers({ project: { summaryTokens: 1, compactAt: { unit: "percent", value: 10 } }, projectTrusted: false }), MANAGED, model(400000));
  assert.deepEqual(resolution.summaryTokens, { value: 30000, origin: "managed" });
  assert.equal(resolution.compactAt.origin, "managed");
  assert.deepEqual(resolution.layers.project, {});
});

test("a share of the window always applies and is rounded down", () => {
  for (const [contextWindow, threshold] of [[272000, 204000], [400000, 300000], [1000000, 750000]]) {
    assert.deepEqual(given({ session: { compactAt: { unit: "percent", value: 75 } } }, MANAGED, model(contextWindow)), { reserveTokens: contextWindow - threshold });
  }
  assert.equal(thresholdOn(272001, { unit: "percent", value: 33.3 }), 90576, "floor(272001 × 0.333)");
  assert.deepEqual(given({ global: { compactAt: { unit: "percent", value: 33.3 } } }, STOCK, model(272001)), { reserveTokens: 272001 - 90576 });
  assert.deepEqual(given({ session: { compactAt: { unit: "percent", value: 100 } } }, STOCK, model(272000)), { reserveTokens: 0 });
});

test("a token value applies only where the window holds it with Pi's built-in reserve left; otherwise the next layer decides", () => {
  assert.equal(windowHolds(1000000, 983616), true);
  assert.equal(windowHolds(1000000, 983617), false);
  const session = { session: { compactAt: { unit: "tokens", value: 750000 } } };
  assert.deepEqual(given(session, MANAGED, model(1000000)), { reserveTokens: 250000 });

  for (const contextWindow of [272000, 400000]) {
    const passed = resolveCompaction(layers(session), MANAGED, model(contextWindow));
    assert.deepEqual([passed.compactAt.origin, passed.compactAt.managedSource, passed.compactAt.thresholdTokens], ["managed", "settings.json", contextWindow - 100000]);
    assert.deepEqual(passed.compactAt.passedOver, [{ origin: "session", tokens: 750000 }]);
    assert.equal(settingsOverride(passed, MANAGED, "high"), undefined, "settings.json decides, so nothing is given");
    assert.deepEqual(passed.layers.session, session.session, "the stored value stays visible to the settings pane");
  }

  const below = resolveCompaction(layers({ ...session, project: { compactAt: { unit: "tokens", value: 900000 } }, global: { compactAt: { unit: "percent", value: 60 } } }), MANAGED, model(400000));
  assert.deepEqual([below.compactAt.origin, below.compactAt.thresholdTokens], ["global", 240000]);
  assert.deepEqual(below.compactAt.passedOver, [{ origin: "session", tokens: 750000 }, { origin: "project", tokens: 900000 }]);
  assert.deepEqual(settingsOverride(below, MANAGED, "high"), { reserveTokens: 160000 });
});

test("the defaults file gives its model a threshold before settings.json's reserve, and no other model", () => {
  const modelDefaults = { "wide-1": 750000 };
  const named = resolveCompaction(layers({ modelDefaults }), MANAGED, model(1000000, "wide-1"));
  assert.deepEqual(named.compactAt.value, { unit: "modelDefault", value: 750000, model: "wide-1" });
  assert.deepEqual([named.compactAt.origin, named.compactAt.managedSource, named.compactAt.thresholdTokens, named.compactAt.reserveTokens], ["managed", "defaults", 750000, 250000]);
  assert.deepEqual(named.layers.managed.compactAt, { unit: "modelDefault", value: 750000, model: "wide-1" });
  assert.deepEqual(settingsOverride(named, MANAGED, "high"), { reserveTokens: 250000 }, "a default of the file is above settings.json: it is given to Pi");

  const other = resolveCompaction(layers({ modelDefaults }), MANAGED, model(1000000, "wide-2"));
  assert.deepEqual([other.compactAt.managedSource, other.compactAt.thresholdTokens], ["settings.json", 900000]);
  assert.equal(settingsOverride(other, MANAGED, "high"), undefined);

  const narrow = resolveCompaction(layers({ modelDefaults }), MANAGED, model(272000, "wide-1"));
  assert.deepEqual([narrow.compactAt.managedSource, narrow.compactAt.thresholdTokens], ["settings.json", 172000], "the same id behind a smaller window: the entry is passed over");
  assert.deepEqual(narrow.compactAt.passedOver, [{ origin: "managed", tokens: 750000 }]);
  assert.deepEqual(narrow.layers.managed.compactAt, { unit: "reserve", value: 100000 });

  const user = resolveCompaction(layers({ modelDefaults, global: { compactAt: { unit: "percent", value: 50 } } }), MANAGED, model(1000000, "wide-1"));
  assert.deepEqual([user.compactAt.origin, user.compactAt.thresholdTokens], ["global", 500000], "a user layer is above the defaults file");
  assert.equal(resolveCompaction(layers({ modelDefaults: { toString: 1 } }), MANAGED, model(1000000, "constructor")).compactAt.managedSource, "settings.json",
    "a model id is looked up as a key of the file, not as a property of an object");
});

test("an unknown window gives no reserve, whatever decides", () => {
  for (const contextWindow of [0, -1, Number.NaN]) {
    const resolution = resolveCompaction(layers({ session: { compactAt: { unit: "tokens", value: 750000 }, summaryTokens: 5000 } }), MANAGED, model(contextWindow));
    assert.deepEqual([resolution.compactAt.origin, resolution.compactAt.thresholdTokens, resolution.compactAt.reserveTokens], ["session", null, null]);
    assert.deepEqual(resolution.compactAt.passedOver, []);
    assert.deepEqual(settingsOverride(resolution, MANAGED, "high"), { summaryTokens: 5000 }, "the other fields are still given");
  }
  assert.equal(given({ session: { compactAt: { unit: "percent", value: 75 } } }, MANAGED, model(0)), undefined);
  assert.equal(given({ modelDefaults: { m: 750000 } }, MANAGED, model(0, "m")), undefined);
});

test("thinking for summaries: a level is given; session gives nothing unless settings.json sets a level", () => {
  assert.deepEqual(given({ session: { thinkingLevel: "low" } }, MANAGED, model(400000)), { thinkingLevel: "low" });
  assert.equal(given({ session: { thinkingLevel: "session" } }, MANAGED, model(400000), "max"), undefined, "no level in the base: Pi already uses the session's");
  const withLevel = { ...MANAGED, thinkingLevel: "low" };
  assert.deepEqual(given({ session: { thinkingLevel: "session" } }, withLevel, model(400000), "max"), { thinkingLevel: "max" },
    "a handler cannot unset the level of settings.json, so the session's current level is given");
  assert.equal(given({}, withLevel, model(400000), "max"), undefined);

  const session = resolveCompaction(layers({ global: { thinkingLevel: "session" } }), withLevel, model(400000));
  assert.equal(summaryThinkingLevel(session, "xhigh"), "xhigh");
  assert.equal(summaryThinkingLevel(resolveCompaction(NO_LAYERS, withLevel, model(400000)), "xhigh"), "low");
});

test("only fields a layer above settings.json decides are given: a summary limit of 0 and a keep-recent value included", () => {
  assert.deepEqual(given({ global: { summaryTokens: 0 } }, MANAGED, model(400000)), { summaryTokens: 0 }, "0 from a user layer removes the limit of settings.json");
  assert.deepEqual(given({ project: { keepRecentTokens: 20000 } }, STOCK, model(400000)), { keepRecentTokens: 20000 });
  for (const result of [given({ session: { compactAt: { unit: "percent", value: 75 } } }, MANAGED, model(400000)), given({ global: { summaryTokens: 1 } }, MANAGED, model(400000))]) {
    assert.equal("enabled" in result, false);
    for (const value of Object.values(result)) assert.ok(Number.isSafeInteger(value) && value >= 0, "what Pi accepts as a token setting");
  }
});

test("a reserve larger than the window is shown as a threshold of zero", () => {
  const resolution = resolveCompaction(NO_LAYERS, MANAGED, model(64000));
  assert.deepEqual([resolution.compactAt.thresholdTokens, resolution.compactAt.reserveTokens], [0, 64000]);
});

/** Behavioral-Active × Blackbox × Group; the last reading of the collector and the schedule that keeps it fresh, on a controlled clock. */
import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { BACKGROUND_INTERVAL_MS, PANE_INTERVAL_MS, Readings, type Project } from "../src/readings.ts";
import { HEALTHY, MemoryCollector, NOW, PROJECT, settled, summaryFor } from "./fixtures.ts";

const RESOLVED: Project = { kind: "resolved", path: PROJECT };
const ASKED = `summary ${PROJECT}`;

interface Schedule {
  readonly collector: MemoryCollector;
  readonly readings: Readings;
  readonly time: { now: number };
  /** Lets `ms` pass on the timers and on the clock, then lets what that started settle. */
  pass(ms: number): Promise<void>;
}

function schedule(t: TestContext, project: Project): Schedule {
  t.mock.timers.enable({ apis: ["setInterval"] });
  const collector = new MemoryCollector();
  const time = { now: NOW };
  const readings = new Readings({ collector, project, clock: () => time.now });
  t.after(() => { readings.stop(); });
  return {
    collector, readings, time,
    pass: async (ms) => {
      time.now += ms;
      t.mock.timers.tick(ms);
      await settled();
    },
  };
}

test("the intervals of production: once a minute, and every five seconds while the pane is open", () => {
  assert.equal(BACKGROUND_INTERVAL_MS, 60_000);
  assert.equal(PANE_INTERVAL_MS, 5_000);
});

test("before the first answer there is no reading; the start reads once, and then once every background interval", async (t) => {
  const s = schedule(t, RESOLVED);
  assert.deepEqual(s.readings.last, { kind: "none" });
  s.collector.hold();
  s.readings.start();
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED]);
  assert.deepEqual(s.readings.last, { kind: "none" }, "asked, not yet answered");
  s.collector.release();
  await settled();
  assert.deepEqual(s.readings.last, { kind: "summary", summary: summaryFor(HEALTHY, { paused: false, exclusions: [] }, [], PROJECT), project: PROJECT, at: NOW });

  await s.pass(BACKGROUND_INTERVAL_MS - 1);
  assert.equal(s.collector.asked.length, 1, "nothing is read before the interval is over");
  await s.pass(1);
  assert.equal(s.collector.asked.length, 2);
  assert.equal(s.readings.last.kind === "summary" && s.readings.last.at, NOW + BACKGROUND_INTERVAL_MS, "the reading holds when it was taken");
  for (let interval = 0; interval < 3; interval += 1) await s.pass(BACKGROUND_INTERVAL_MS);
  assert.equal(s.collector.asked.length, 5);
});

test("while a pane is open the collector is read at once and at the pane's interval, and every reading tells the pane", async (t) => {
  const s = schedule(t, RESOLVED);
  s.readings.start();
  await settled();
  let told = 0;
  const close = s.readings.watch(() => { told += 1; });
  await settled();
  assert.equal(s.collector.asked.length, 2, "opening reads at once");
  assert.equal(told, 1);
  await s.pass(PANE_INTERVAL_MS - 1);
  assert.equal(s.collector.asked.length, 2);
  await s.pass(1);
  assert.equal(s.collector.asked.length, 3);
  await s.pass(PANE_INTERVAL_MS);
  await s.pass(PANE_INTERVAL_MS);
  assert.equal(s.collector.asked.length, 5);
  assert.equal(told, 4);

  close();
  close();
  await s.pass(BACKGROUND_INTERVAL_MS - 1);
  assert.equal(s.collector.asked.length, 5, "closed, the background interval applies again, from the closing on");
  await s.pass(1);
  assert.equal(s.collector.asked.length, 6);
  assert.equal(told, 4, "a closed pane is told nothing");
});

test("a refresh reads at once; one asked for during a reading waits for it and reads again", async (t) => {
  const s = schedule(t, RESOLVED);
  s.readings.start();
  await settled();
  s.collector.controls = { paused: true, exclusions: [] };
  const fresh = await s.readings.refresh();
  assert.equal(fresh.kind === "summary" && fresh.summary.controls.paused, true);
  assert.equal(s.collector.asked.length, 2);

  // A reading is under way when the control changes the collector: its answer may be from before the change.
  s.collector.hold();
  const early = s.readings.refresh();
  await settled();
  const late = s.readings.refresh();
  await settled();
  assert.equal(s.collector.asked.length, 3, "the second waits for the first");
  s.collector.release();
  await early;
  s.collector.controls = { paused: false, exclusions: [PROJECT] };
  const after = await late;
  assert.equal(s.collector.asked.length, 4);
  assert.equal(after.kind === "summary" && after.summary.path.excludedBy, PROJECT);
  assert.equal(s.readings.last, after);
});

test("a reading that outlasts the interval is not joined by a second one", async (t) => {
  const s = schedule(t, RESOLVED);
  s.collector.hold();
  s.readings.start();
  await s.pass(3 * BACKGROUND_INTERVAL_MS);
  assert.deepEqual(s.collector.asked, [ASKED]);
  s.collector.release();
  await settled();
  await s.pass(BACKGROUND_INTERVAL_MS);
  assert.deepEqual(s.collector.asked, [ASKED, ASKED]);
});

test("a reading that fails keeps nothing of the one before it, and the next one that answers replaces it", async (t) => {
  const s = schedule(t, RESOLVED);
  s.readings.start();
  await settled();
  assert.equal(s.readings.last.kind, "summary");
  const cases: readonly [MemoryCollector["mode"], object][] = [
    ["failed", { kind: "failed", reason: "spool-busy" }], ["absent", { kind: "absent" }], ["unconfigured", { kind: "unconfigured" }],
    ["disabled", { kind: "disabled" }], ["uninitialized", { kind: "uninitialized" }],
  ];
  for (const [mode, expected] of cases) {
    s.collector.mode = mode;
    await s.pass(BACKGROUND_INTERVAL_MS);
    assert.deepEqual(s.readings.last, { ...expected, at: s.time.now }, mode);
  }
  s.collector.mode = "summary";
  await s.pass(BACKGROUND_INTERVAL_MS);
  assert.equal(s.readings.last.kind, "summary", "the program may appear: the reading goes on once a minute");
});

test("a collector that rejects instead of answering is a failed reading with what it threw", async (t) => {
  const s = schedule(t, RESOLVED);
  s.collector.summary = () => Promise.reject(new Error("the port broke its word"));
  await s.readings.refresh();
  assert.deepEqual(s.readings.last, { kind: "failed", reason: "the port broke its word", at: NOW });
});

test("without a project the reading fails with the reason, and the collector is not asked", async (t) => {
  const s = schedule(t, { kind: "unresolved", reason: "Cannot resolve Git project at /work/broken: fatal: bad config" });
  s.readings.start();
  await settled();
  assert.deepEqual(s.readings.last, { kind: "failed", reason: "Cannot resolve Git project at /work/broken: fatal: bad config", at: NOW });
  assert.deepEqual(s.collector.asked, []);
});

test("stopped, the schedule ends: no timer reads, a reading under way is dropped, and nobody is told", async (t) => {
  const s = schedule(t, RESOLVED);
  s.readings.start();
  await settled();
  let told = 0;
  s.readings.watch(() => { told += 1; });
  await settled();
  assert.equal(told, 1);
  const held = s.readings.last;
  s.collector.hold();
  const underWay = s.readings.refresh();
  await settled();
  s.readings.stop();
  s.collector.mode = "failed";
  s.collector.release();
  assert.equal(await underWay, held, "the dropped reading answers with what was held");
  for (let interval = 0; interval < 3; interval += 1) await s.pass(BACKGROUND_INTERVAL_MS);
  assert.equal(s.collector.asked.length, 3, "the start, the opening and the reading that was under way");
  assert.equal(told, 1);
  assert.equal(s.readings.last, held, "nothing arrived after the stop");
});

// With the real timers of Node: an armed interval that kept the process alive would be listed as active.
test("the schedule's timer does not keep the process alive", async () => {
  const timers = (): number => process.getActiveResourcesInfo().filter((resource) => resource === "Timeout").length;
  const before = timers();
  const readings = new Readings({ collector: new MemoryCollector(), project: RESOLVED, clock: () => NOW });
  readings.start();
  const close = readings.watch(() => {});
  await settled();
  try {
    assert.equal(timers(), before);
    close();
    assert.equal(timers(), before);
  } finally {
    readings.stop();
  }
});

// The session ends while the collector is slow: the reading of the start is under way, the opened pane's reading
// and the one that follows a control wait behind it.
test("after the stop no reading asks the collector: one that waited behind the reading under way is not started", async (t) => {
  const s = schedule(t, RESOLVED);
  s.collector.hold();
  s.readings.start();
  await settled();
  const close = s.readings.watch(() => {});
  const afterControl = s.readings.refresh();
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED]);
  s.readings.stop();
  s.collector.release();
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED], "the reading that waited was not started");
  assert.deepEqual(await afterControl, { kind: "none" }, "it answers with what was held");
  assert.deepEqual(await s.readings.refresh(), { kind: "none" });
  close();
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED], "nor is one that is asked for after the stop");
});

test("while a reading is under way at most one more waits: every refresh asked for meanwhile joins it", async (t) => {
  const s = schedule(t, RESOLVED);
  s.collector.hold();
  s.readings.start();
  await settled();
  // A slow collector, and a pane that is opened and closed again and again.
  for (let opened = 0; opened < 3; opened += 1) s.readings.watch(() => {})();
  const asked = [s.readings.refresh(), s.readings.refresh()];
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED], "one reading is under way");
  s.collector.controls = { paused: true, exclusions: [] };
  s.collector.release();
  const answers = await Promise.all(asked);
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED, ASKED], "one reading followed it, for all who asked meanwhile");
  assert.equal(answers[0], answers[1]);
  assert.equal(answers[1].kind === "summary" && answers[1].summary.controls.paused, true, "it started after they asked: it shows what was changed before");
  assert.equal(s.readings.last, answers[1]);
});

test("the complete status has the same bound, and is not asked for after the stop", async (t) => {
  const s = schedule(t, RESOLVED);
  s.readings.start();
  await settled();
  const statuses = (): number => s.collector.asked.filter((asked) => asked === "status").length;
  s.collector.holdStatus();
  const asked = [s.readings.statusText(), s.readings.statusText(), s.readings.statusText()];
  await settled();
  assert.equal(statuses(), 1);
  s.collector.release();
  const text = { kind: "text", text: s.collector.status };
  assert.deepEqual(await Promise.all(asked), [text, text, text]);
  assert.equal(statuses(), 2, "the one under way, and one for the two that asked meanwhile");

  s.collector.holdStatus();
  const underWay = s.readings.statusText();
  const waiting = s.readings.statusText();
  await settled();
  s.readings.stop();
  s.collector.release();
  assert.deepEqual(await underWay, text);
  assert.deepEqual(await waiting, { kind: "failed", reason: "the Pi session ended" });
  assert.deepEqual(await s.readings.statusText(), { kind: "failed", reason: "the Pi session ended" });
  assert.equal(statuses(), 3);
});

// Whoever asks again as soon as a reading settles finds none under way in that instant, while one already waits.
test("a refresh asked for in the instant a reading settles joins the one that waits: no second reading runs beside it", async (t) => {
  const s = schedule(t, RESOLVED);
  s.collector.hold();
  const underWay = s.readings.refresh();
  const chained = underWay.then(() => s.readings.refresh());
  const waiting = s.readings.refresh();
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED]);
  s.collector.release();
  const [again, waited] = await Promise.all([chained, waiting]);
  await settled();
  assert.deepEqual(s.collector.asked, [ASKED, ASKED], "the reading under way, and one for both who asked");
  assert.equal(again, waited);
});

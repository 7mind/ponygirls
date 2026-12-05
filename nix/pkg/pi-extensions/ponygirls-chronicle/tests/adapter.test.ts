/**
 * Behavioral-Active × Blackbox × Group; the adapter that runs the collector's command-line program, against a
 * fake program that answers as the contract states. `programSuite` takes the program's path: the same tests
 * hold for the real program.
 */
import assert from "node:assert/strict";
import { join } from "node:path";
import test, { after } from "node:test";
import { chronicleOverview } from "../src/presentation.ts";
import { ANSWER_LIMIT_BYTES, ANSWER_TIMEOUT_MS, PROGRAM_ON_PATH, PROGRAM_VARIABLE, ProgramCollector, collectorProgram } from "../src/program.ts";
import { collectorSuite, programSuite } from "./collector-suite.ts";
import { fakeProgram, type FakeProgram, type FakeWorld } from "./fake-program.ts";
import { Readings } from "../src/readings.ts";
import { COUNTERS, HEALTHY, HOME, MemoryCollector, NOW, PROJECT, summaryFor } from "./fixtures.ts";

const DEADLINE_MS = 5000;
const shared = fakeProgram("exec");
after(() => { shared.remove(); });
programSuite(shared.program, shared.directory);
// The collector the extension's own tests use answers as the program does.
collectorSuite("the collector in memory", new MemoryCollector(), PROJECT);

/** A fake program of the test's own, answering from `world`, and the adapter over it with the bounds of production. */
function world(t: { after(hook: () => void): void }, change: Partial<FakeWorld>): { fake: FakeProgram; collector: ProgramCollector } {
  const fake = fakeProgram("exec");
  t.after(() => { fake.remove(); });
  fake.set(change);
  return { fake, collector: new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES }) };
}

test("the bounds of a run and the program's name are the production values", () => {
  assert.equal(ANSWER_TIMEOUT_MS, 15_000);
  assert.equal(ANSWER_LIMIT_BYTES, 1024 * 1024);
  assert.equal(PROGRAM_VARIABLE, "PONYGIRLS_CHRONICLE_COLLECTOR_BIN");
  assert.equal(collectorProgram(undefined), PROGRAM_ON_PATH);
  assert.equal(PROGRAM_ON_PATH, "chronicle-collector");
  assert.equal(collectorProgram("/nix/store/example/bin/chronicle-collector"), "/nix/store/example/bin/chronicle-collector");
});

test("a summary is every field of the contract, with the counters a scan may lack as null", async (t) => {
  const { deferred: _deferred, replacements: _replacements, ...older } = COUNTERS;
  const state = { ...HEALTHY, lastRun: { at: HEALTHY.lastRun!.at, counters: { ...older, enabled: true, paused: null } as never } };
  const { fake, collector } = world(t, { state, controls: { paused: true, exclusions: ["/home/u/work"] }, configured: ["/srv/configured"] });
  assert.deepEqual(await collector.summary("/home/u/work/example-project"), {
    kind: "summary",
    summary: {
      ...HEALTHY,
      lastRun: { at: HEALTHY.lastRun!.at, counters: { ...COUNTERS, deferred: null, replacements: null } },
      controls: { paused: true, exclusions: ["/home/u/work"] },
      path: { path: "/home/u/work/example-project", excludedBy: "/home/u/work", excludedByConfiguration: false },
    },
  });
  fake.set({ state: { ...HEALTHY, lastRun: null, server: { endpoint: "https://chronicle.example/api", probe: null }, reporting: { acceptedAt: null, error: "report-rejected", cause: "http-503" } } });
  assert.deepEqual(await collector.summary("/srv/configured/project"), {
    kind: "summary",
    summary: summaryFor({ ...HEALTHY, lastRun: null, server: { endpoint: "https://chronicle.example/api", probe: null }, reporting: { acceptedAt: null, error: "report-rejected", cause: "http-503" } },
      { paused: true, exclusions: ["/home/u/work"] }, ["/srv/configured"], "/srv/configured/project"),
  });
});

test("a disabled collector and one without visible state are answers of their own", async (t) => {
  const { fake, collector } = world(t, { mode: "disabled" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "disabled" });
  assert.deepEqual(await collector.pause(), { kind: "failed", reason: "collector-disabled" });
  assert.deepEqual(await collector.statusText(), { kind: "text", text: "Chronicle collector: disabled\n" });
  fake.set({ mode: "uninitialized" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "uninitialized" });
});

test("a failure of the program is its code, for every command", async (t) => {
  const { fake, collector } = world(t, { mode: "failed", code: "spool-busy" });
  const failed = { kind: "failed", reason: "spool-busy" };
  assert.deepEqual(await collector.summary(fake.directory), failed);
  assert.deepEqual(await collector.pause(), failed);
  assert.deepEqual(await collector.resume(), failed);
  assert.deepEqual(await collector.exclude(fake.directory), failed);
  assert.deepEqual(await collector.include(fake.directory), failed);
  assert.deepEqual(await collector.statusText(), failed);
  fake.set({ code: "config-read-failed" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "config-read-failed" });
});

test("a collector that does not know the summary command fails with its exit status and what it said", async (t) => {
  const { fake, collector } = world(t, { mode: "old" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "exit status 2: chronicle-collector: unknown argument '--summary'" });
  assert.equal((await collector.pause()).kind, "controls", "its controls still answer");
});

test("an answer that does not fit the contract is a failed reading that names what is wrong, never a part of a summary", async (t) => {
  const { fake, collector } = world(t, { mode: "garbage" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer does not fit the contract: it is not JSON" });
  assert.deepEqual(await collector.pause(), { kind: "failed", reason: "the answer does not fit the contract: it is not JSON" });
  fake.set({ mode: "partial" });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer does not fit the contract: queue is not an object" });
  fake.set({ mode: "summary", state: { ...HEALTHY, daemon: "asleep" as never } });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer does not fit the contract: daemon is none of running, stopped" });
  fake.set({ state: { ...HEALTHY, queue: { ...HEALTHY.queue, pending: -1 } } });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer does not fit the contract: queue.pending is not a whole number" });
  fake.set({ state: { ...HEALTHY, lastRun: { at: HEALTHY.lastRun!.at, counters: { ...COUNTERS, quarantined: "24" as never } } } });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer does not fit the contract: lastRun.counters.quarantined is not a whole number" });
});

// The timeout is the adapter's own mechanism, exercised with a short value given through the constructor; the
// production value is pinned above. Only runs that must time out get the short value: a run that has to answer
// keeps the bound of production, whatever the host's load.
test("a program that does not answer within the timeout is ended, and the reading failed", async (t) => {
  const { fake, collector } = world(t, { mode: "hang" });
  const impatient = new ProgramCollector({ program: fake.program, timeoutMs: 300, limitBytes: ANSWER_LIMIT_BYTES });
  const timedOut = { kind: "failed", reason: "no answer within 0.3s" };
  assert.deepEqual(await impatient.summary(fake.directory), timedOut);
  assert.deepEqual(await impatient.statusText(), timedOut, "the reading after a timed-out one runs, and has the timeout to itself");
  fake.set({ mode: "summary" });
  assert.equal((await collector.summary(fake.directory)).kind, "summary", "a program that answers is read");
});

/** Whether a process, or with a negative number a process group, exists. */
function exists(id: number): boolean {
  try {
    process.kill(id, 0);
    return true;
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === "ESRCH") return false;
    throw error;
  }
}

async function until(check: () => boolean, what: string): Promise<void> {
  const deadline = Date.now() + DEADLINE_MS;
  while (!check()) {
    if (Date.now() > deadline) throw new Error(`${what}: did not come within ${DEADLINE_MS} ms`);
    await new Promise((resolve) => { setTimeout(resolve, 10); });
  }
}

// A process in Pi's own group would be frozen by the terminal's suspend signal while it holds the spool's read lock.
test("the program runs as the leader of a process group of its own, not in the group of the process that asked", async (t) => {
  const { fake, collector } = world(t, { mode: "hang" });
  fake.set({ pidFile: fake.pidPath });
  const answer = collector.summary(fake.directory);
  await until(() => fake.pid() !== null, "the program's start");
  const pid = fake.pid()!;
  // A process group has the id of its leader: a group of this id exists only if the program leads one, and Pi's
  // own group has the id of another process.
  assert.equal(exists(-pid), true, "the program leads a process group");
  assert.notEqual(pid, process.pid);
  collector.abandon();
  assert.deepEqual(await answer, { kind: "failed", reason: "the Pi session ended" });
});

test("at the timeout the program is ended together with what it started", async (t) => {
  const fake = fakeProgram("child");
  t.after(() => { fake.remove(); });
  fake.set({ mode: "hang", pidFile: fake.pidPath });
  // Long enough for the shell and the program under it to start; the production value is pinned above.
  const collector = new ProgramCollector({ program: fake.program, timeoutMs: 3000, limitBytes: ANSWER_LIMIT_BYTES });
  assert.deepEqual(await collector.statusText(), { kind: "failed", reason: "no answer within 3s" });
  const pid = fake.pid();
  assert.ok(pid !== null, "the program under the shell had started");
  await until(() => !exists(pid), "the end of the program under the shell");
});

test("the end of the session ends every run under way and starts none that waited; later questions are answered", async (t) => {
  const fake = fakeProgram("child");
  t.after(() => { fake.remove(); });
  fake.set({ mode: "hang", pidFile: fake.pidPath, log: fake.logPath });
  const collector = new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES });
  const reading = collector.summary(fake.directory);
  const waiting = collector.statusText();
  await until(() => fake.pid() !== null, "the program's start");
  const first = fake.pid()!;
  fake.set({ pidFile: null });
  const control = collector.pause();
  await until(() => fake.log().length === 2, "the control's start");
  collector.abandon();
  const ended = { kind: "failed", reason: "the Pi session ended" };
  assert.deepEqual(await Promise.all([reading, waiting, control]), [ended, ended, ended]);
  await until(() => !exists(first), "the end of the reading's program");
  assert.deepEqual(fake.log(), ["start --summary", "start --pause"], "the reading that waited was not started");
  fake.set({ mode: "summary", log: null });
  assert.equal((await collector.summary(fake.directory)).kind, "summary");
});

/** The first `count` lines the fake program floods with: 64 bytes each. */
const flooded = (count: number): string => Array.from({ length: count }, (_, index) => `${String(index).padStart(8, "0")} ${"x".repeat(54)}\n`).join("");

test("a summary or a control's answer longer than the bound is refused", async (t) => {
  const limitBytes = 4096;
  const { fake } = world(t, { mode: "flood", floodBytes: 3 * limitBytes });
  const collector = new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the answer is longer than 4 KiB" });
  assert.deepEqual(await collector.pause(), { kind: "failed", reason: "the answer is longer than 4 KiB" });
});

// The complete status grows with the collector's history: over the bound it is still worth showing.
test("a complete status longer than the bound is cut at the last whole line within it and says so; the program is ended there", async (t) => {
  // Sixty-four whole lines and half of the next fit the bound.
  const limitBytes = 4096 + 32;
  const { fake } = world(t, { mode: "pour", floodBytes: 3 * 4096 });
  fake.set({ pidFile: fake.pidPath });
  const collector = new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes });
  assert.deepEqual(await collector.statusText(), { kind: "text", text: `${flooded(64)}(cut at 4 KiB; chronicle-collector --status prints all of it)\n` });
  const pid = fake.pid();
  assert.ok(pid !== null);
  await until(() => !exists(pid), "the end of the program that printed on");

  fake.set({ mode: "flood", floodBytes: 4096 });
  const whole = new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: 4096 });
  assert.deepEqual(await whole.statusText(), { kind: "text", text: flooded(64) }, "an answer of exactly the bound is whole");
  const narrow = new ProgramCollector({ program: fake.program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: 32 });
  assert.deepEqual(await narrow.statusText(), { kind: "text", text: "(cut at 32 B; chronicle-collector --status prints all of it)\n" }, "no whole line fits the bound");
});

test("a program that is not there is absent, for every command, and nothing is thrown", async (t) => {
  const { fake } = world(t, {});
  const collector = new ProgramCollector({ program: join(fake.directory, "no-such-program"), timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES });
  const absent = { kind: "absent" };
  assert.deepEqual(await collector.summary(fake.directory), absent);
  assert.deepEqual(await collector.pause(), absent);
  assert.deepEqual(await collector.resume(), absent);
  assert.deepEqual(await collector.exclude(fake.directory), absent);
  assert.deepEqual(await collector.include(fake.directory), absent);
  assert.deepEqual(await collector.statusText(), absent);
});

test("a program that cannot be run is a failed reading with the system's reason", async (t) => {
  const { fake } = world(t, {});
  const collector = new ProgramCollector({ program: fake.directory, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES });
  assert.deepEqual(await collector.summary(fake.directory), { kind: "failed", reason: "the program cannot be started (EACCES)" });
  // The variable that names the program, set and empty.
  const unnamed = new ProgramCollector({ program: "", timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES });
  const answer = await unnamed.pause();
  assert.ok(answer.kind === "failed" && answer.reason.startsWith("the program cannot be started ("), JSON.stringify(answer));
});

test("readings run one process at a time, in the order they were asked for", async (t) => {
  const { fake, collector } = world(t, {});
  fake.set({ delayMs: 200, log: fake.logPath });
  const answers = await Promise.all([collector.summary(fake.directory), collector.statusText(), collector.summary(fake.directory)]);
  assert.deepEqual(answers.map((answer) => answer.kind), ["summary", "text", "summary"]);
  assert.deepEqual(fake.log(), ["start --summary", "end --summary", "start --status", "end --status", "start --summary", "end --summary"]);
});

// The normal state of a sandboxed session and of a host without the collector's Home Manager module.
test("a collector without its configuration file says so: the row is the settled `not installed`, not a failure", async (t) => {
  const { fake, collector } = world(t, { mode: "unconfigured" });
  const readings = new Readings({ collector, project: { kind: "resolved", path: fake.directory }, clock: () => NOW });
  const overview = chronicleOverview(await readings.refresh(), { now: NOW, home: HOME });
  assert.deepEqual(overview.state, { text: "not installed", state: "settled" });
  assert.deepEqual(overview.facts, [[{ label: "Collector", value: [{ text: "no collector configuration in this session's environment" }] }]]);
  assert.deepEqual(overview.actions, [{ key: "enter", label: "status", command: "chronicle" }]);
  assert.deepEqual(await collector.summary(fake.directory), { kind: "unconfigured" });
  assert.deepEqual(await collector.pause(), { kind: "failed", reason: "config-read-failed" });
});

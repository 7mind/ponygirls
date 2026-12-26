/**
 * Behavioral-Active × Blackbox × Group; the extension in a real pi session over a collector answered from
 * memory: its command with and without the terminal UI, its pane, and its row inside the real /pony overview.
 */
import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import type { ExtensionContext } from "@earendil-works/pi-coding-agent";
import { PLAIN_THEME, PONY_ENTER, PONY_ORDER, checkPonySummary, collectPonyEntries, operatorDisplay } from "@ponygirls/pi-ui";
import { registerChronicle } from "../index.ts";
import { HEALTHY, HOME, HOUR, MINUTE, MemoryCollector, NOW, PROJECT, settled } from "./fixtures.ts";
import { ESC, startPiSession, terminal, type NotifyLevel, type Pane, type PiSession, type Terminal } from "./pi-session.ts";

const WIDTH = 100;
const ENTER = "\r";
const DEADLINE_MS = 5000;
/** The project identity of every session here: the common directory of the repository whose main checkout is `PROJECT`. */
const IDENTITY = `${PROJECT}/.git`;

interface Started extends PiSession {
  readonly collector: MemoryCollector;
  readonly notified: [string, NotifyLevel][];
  readonly time: { now: number };
}

/** The extension over `collector`, in a session bound to an RPC client or to `screen`, beside the extensions at `beside`. */
async function start(t: TestContext, collector: MemoryCollector, screen: Terminal | null, beside: readonly string[]): Promise<Started> {
  const notified: [string, NotifyLevel][] = [];
  const time = { now: NOW };
  const notify = (message: string, level: NotifyLevel): void => { notified.push([message, level]); };
  const session = await startPiSession(t, {
    extensions: [(pi) => { registerChronicle(pi, { collector, clock: () => time.now, home: HOME, resolveProject: () => IDENTITY }); }],
    extensionPaths: beside,
    ui: screen === null ? { mode: "rpc", notify } : { mode: "tui", notify, custom: screen.custom },
  });
  // The reading of the session's start.
  await settled();
  return { ...session, collector, notified, time };
}

async function until(check: () => boolean): Promise<void> {
  const deadline = Date.now() + DEADLINE_MS;
  while (!check()) {
    if (Date.now() > deadline) throw new Error("the awaited state did not come");
    await new Promise((resolve) => { setTimeout(resolve, 5); });
  }
}

const text = (pane: Pane): string[] => pane.render(WIDTH).map((line) => line.replace(/\x1b\[[0-9;]*m/g, "").trimEnd());
const rule = (title: string, state: string): string => `── ${title} ${"─".repeat(WIDTH - title.length - state.length - 8)} ${state} ──`;
const SUMMARY = `summary ${PROJECT}`;

test("the command fits the command menu, and the session's start reads the collector once", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  const command = s.pi.getCommands().find((candidate) => candidate.name === "chronicle");
  assert.ok(command, "the /chronicle command exists");
  assert.ok(command.description !== undefined && command.description.length <= 60 && !/[<[|]/.test(command.description), command.description);
  assert.deepEqual(s.collector.asked, [SUMMARY], "the project is the main checkout of the session's repository");
  assert.deepEqual(s.notified, []);
  assert.deepEqual(s.errors, []);
});

test("the extension adds no model tools or request content", async (t) => {
  const prompt = "a question for the model";
  const request = (session: PiSession): unknown => {
    assert.equal(session.sent.length, 1, "only the ordinary prompt reached the model");
    const cwd = session.session.sessionManager.getCwd();
    return JSON.parse(session.sent[0]!, (key, value: unknown) => {
      if (key === "timestamp" && typeof value === "number") return 0;
      return typeof value === "string" ? value.replaceAll(cwd, "<fixture cwd>") : value;
    });
  };
  let baseline: { request: unknown; tools: string[] } | undefined;
  await t.test("control without the extension", async (control) => {
    const s = await startPiSession(control, { extensions: [], extensionPaths: [], ui: { mode: "rpc", notify() {} } });
    await s.session.prompt(prompt);
    baseline = { request: request(s), tools: s.pi.getAllTools().map((tool) => tool.name) };
  });
  assert.ok(baseline);

  const s = await start(t, new MemoryCollector(), null, []);
  await s.session.prompt("/chronicle pause");
  await s.session.prompt(prompt);
  assert.deepEqual(request(s), baseline.request);
  assert.deepEqual(s.pi.getAllTools().map((tool) => tool.name), baseline.tools);
});

test("without the terminal UI the command and its status argument read the collector and notify the status as text", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  s.collector.controls = { paused: true, exclusions: [] };
  await s.session.prompt("/chronicle");
  assert.deepEqual(s.collector.asked, [SUMMARY, SUMMARY], "the answer is read for the command, not taken from the last reading");
  assert.deepEqual(s.notified, [[[
    "Chronicle: paused · 2 uploads queued",
    "Daemon: running · last scan just now",
    "Uploads: paused · this project is collected",
    "Server: chronicle.example · part uploads · last report acknowledged just now",
    "Last scan: 12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting · 24 quarantined",
    "Uploaded: 7 · 1 replacement",
    "Queue: 2 uploads pending",
    "Project: ~/work/example-project",
    "Excluded: nothing",
  ].join("\n"), "info"]]);
  s.collector.mode = "failed";
  await s.session.prompt("/chronicle status");
  assert.deepEqual(s.notified[1], ["Chronicle: status unreadable\nError: spool-busy", "info"]);
  assert.deepEqual(s.errors, []);
});

test("pause, resume, exclude and include run the control for this project, read again and say what happened", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  const entry = collectPonyEntries<ExtensionContext>(s.pi.events).find((candidate) => candidate.id === "chronicle")!;
  const row = (): string => checkPonySummary(entry.summary(s.session.extensionRunner.createContext())).state.text;
  const steps: readonly [string, string, string, string][] = [
    ["pause", "pause", "Chronicle uploads paused; queued uploads are kept. /chronicle resume continues them.", "paused · 2 uploads queued"],
    ["exclude", `exclude ${PROJECT}`, "Chronicle no longer collects ~/work/example-project. /chronicle include collects it again.", "paused · 2 uploads queued"],
    ["resume", "resume", "Chronicle uploads resumed.", "collecting · this project excluded"],
    ["include", `include ${PROJECT}`, "Chronicle collects ~/work/example-project again.", "collecting · last scan just now"],
  ];
  for (const [argument, asked, said, state] of steps) {
    s.collector.asked.length = 0;
    s.notified.length = 0;
    await s.session.prompt(`/chronicle ${argument}`);
    assert.deepEqual(s.collector.asked, [asked, SUMMARY], argument);
    assert.deepEqual(s.notified, [[said, "info"]], argument);
    assert.equal(row(), state, "the row shows the reading taken after the control");
  }
  assert.equal(s.sent.length, 0);
  assert.deepEqual(s.errors, []);
});

test("including a project that a directory above it still excludes says so and names that directory", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  s.collector.controls = { paused: false, exclusions: ["/home/u/work", PROJECT] };
  await s.session.prompt("/chronicle include");
  assert.deepEqual(s.collector.controls.exclusions, ["/home/u/work"]);
  assert.deepEqual(s.notified, [["~/work/example-project is still excluded from Chronicle: ~/work is excluded and covers it.", "warning"]]);
});

test("a control that fails says so with the collector's code, and the row shows the reading taken after it", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  s.collector.mode = "disabled";
  await s.session.prompt("/chronicle pause");
  s.collector.mode = "failed";
  s.collector.reason = "spool-busy";
  await s.session.prompt("/chronicle exclude");
  s.collector.mode = "absent";
  await s.session.prompt("/chronicle resume");
  assert.deepEqual(s.notified, [
    ["Chronicle uploads were not paused: collector-disabled.", "error"],
    ["~/work/example-project was not excluded from Chronicle: spool-busy.", "error"],
    ["Chronicle uploads were not resumed: the collector is not installed.", "error"],
  ]);
  assert.deepEqual(s.collector.controls, { paused: false, exclusions: [] });
  assert.deepEqual(s.errors, []);
});

test("an unknown argument is a warning that names the arguments, and asks the collector nothing", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  await s.session.prompt("/chronicle stop");
  await s.session.prompt("/chronicle exclude /home/u/work");
  assert.deepEqual(s.notified, [
    ['Unknown argument "stop". /chronicle takes one of: status, pause, resume, exclude, include.', "warning"],
    ['Unknown argument "exclude /home/u/work". /chronicle takes one of: status, pause, resume, exclude, include.', "warning"],
  ]);
  assert.deepEqual(s.collector.asked, [SUMMARY]);
});

test("a project that cannot be determined fails the reading with the reason and refuses to exclude anything", async (t) => {
  const notified: [string, NotifyLevel][] = [];
  const collector = new MemoryCollector();
  const s = await startPiSession(t, {
    extensions: [(pi) => { registerChronicle(pi, { collector, clock: () => NOW, home: HOME, resolveProject: () => { throw new Error("Cannot resolve Git project at /work/broken: fatal: bad config"); } }); }],
    extensionPaths: [], ui: { mode: "rpc", notify: (message, level) => { notified.push([message, level]); } },
  });
  await settled();
  await s.session.prompt("/chronicle");
  await s.session.prompt("/chronicle exclude");
  assert.deepEqual(notified, [
    ["Chronicle: status unreadable\nError: Cannot resolve Git project at /work/broken: fatal: bad config", "info"],
    ["Chronicle: this session's project could not be determined: Cannot resolve Git project at /work/broken: fatal: bad config", "error"],
  ]);
  assert.deepEqual(collector.asked, []);
  await s.session.prompt("/chronicle pause");
  assert.deepEqual(collector.asked, ["pause"], "a pause needs no project");
  assert.deepEqual(s.errors, []);
});

for (const [mode, state] of [["absent", "not installed"], ["unconfigured", "not installed"], ["disabled", "disabled"], ["uninitialized", "no collector state here"]] as const) {
  test(`absence is quiet: a collector that is ${mode} is a settled row, and nothing is notified or reported`, async (t) => {
    const collector = new MemoryCollector();
    collector.mode = mode;
    const s = await start(t, collector, null, []);
    const entry = collectPonyEntries<ExtensionContext>(s.pi.events).find((candidate) => candidate.id === "chronicle")!;
    const summary = checkPonySummary(entry.summary(s.session.extensionRunner.createContext()));
    assert.deepEqual(summary.state, { text: state, state: "settled" });
    assert.deepEqual(summary.actions, [{ key: PONY_ENTER, label: "status", command: "chronicle" }]);
    assert.deepEqual(s.notified, []);
    assert.deepEqual(s.errors, []);
    assert.deepEqual(s.collector.asked, [SUMMARY]);
  });
}

test("the entry: its place, its glyph, and a summary that formats the last reading without asking the collector", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  const entry = collectPonyEntries<ExtensionContext>(s.pi.events).find((candidate) => candidate.id === "chronicle")!;
  assert.deepEqual({ title: entry.title, glyph: entry.glyph, order: entry.order, actions: entry.actions },
    { title: "Chronicle", glyph: "📡", order: PONY_ORDER.chronicle, actions: [{ key: PONY_ENTER, label: "status", command: "chronicle" }] });
  const ctx = s.session.extensionRunner.createContext();
  s.collector.controls = { paused: true, exclusions: [] };
  const read = (): string => {
    const returned: unknown = entry.summary(ctx);
    assert.equal(returned instanceof Promise, false, "summary is synchronous");
    return checkPonySummary(returned).state.text;
  };
  assert.equal(read(), "collecting · last scan just now", "the collector changed since; the row shows what was last read");
  s.time.now = NOW + 3 * HOUR + 5 * MINUTE;
  assert.equal(read(), "collecting · last scan 3h 5m ago", "the age is the clock's");
  await settled();
  assert.deepEqual(s.collector.asked, [SUMMARY], "reading the summary starts nothing");
});

test("in the terminal UI the command opens the pane; it follows the readings, shows the complete status behind d, and closes with the session", { timeout: 15_000 }, async (t) => {
  t.mock.timers.enable({ apis: ["setInterval"] });
  const screen = terminal(t, PLAIN_THEME);
  const s = await start(t, new MemoryCollector(), screen, []);
  const running = s.session.prompt("/chronicle");
  const pane = await screen.next();
  await settled();
  assert.deepEqual(s.collector.asked, [SUMMARY, SUMMARY, "status"], "opening reads at once and fetches the complete status");
  assert.deepEqual(text(pane), [
    rule("Chronicle", "collecting · last scan just now"),
    "  Daemon     running · last scan just now",
    "  Uploads    on · this project is collected",
    "  Server     chronicle.example · part uploads · last report acknowledged just now",
    "",
    "  Last scan  12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting · 24 quarantined",
    "  Uploaded   7 · 1 replacement",
    "  Queue      2 uploads pending",
    "",
    "  Project    ~/work/example-project",
    "  Excluded   nothing",
    "─".repeat(WIDTH),
    "↑↓ scroll  d details  esc close",
  ]);

  // The collector changes while the pane is open: the next reading of the pane's interval shows it.
  s.collector.controls = { paused: true, exclusions: ["/home/u/work"] };
  s.collector.state = { ...HEALTHY, daemon: "stopped" };
  const drawn = screen.renders();
  s.time.now += 5000;
  t.mock.timers.tick(5000);
  await settled();
  assert.ok(screen.renders() > drawn, "the reading asks for a frame");
  assert.equal(text(pane)[0], rule("Chronicle", "not running · last scan just now"));
  assert.deepEqual(text(pane).slice(1, 3), ["  Daemon     not running · last scan just now", "  Uploads    paused · this project is excluded with ~/work"]);
  assert.equal(text(pane)[10], "  Excluded   ~/work");

  pane.handleInput("p");
  pane.handleInput("x");
  assert.deepEqual(s.collector.asked.filter((asked) => !asked.startsWith("summary")), ["status"], "the pane has no action keys");
  pane.handleInput("d");
  assert.deepEqual(text(pane).slice(1, -2), ["Chronicle collector status", "Queue: 2 pending"]);
  assert.equal(text(pane).at(-1), "↑↓ scroll  d facts  esc close");

  await s.session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" });
  await running;
  assert.equal(screen.closed(), 1);
  const asked = s.collector.asked.length;
  t.mock.timers.tick(10 * 60_000);
  await settled();
  assert.equal(s.collector.asked.length, asked, "after the session's end nothing is read");
  assert.equal(s.collector.abandoned, 1, "and the collector is told to leave nothing of the session behind");
  assert.deepEqual(s.errors, []);
});

test("until the complete status arrives the details say so, and a failure to fetch it says why", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t, PLAIN_THEME);
  const collector = new MemoryCollector();
  const s = await start(t, collector, screen, []);
  collector.holdStatus();
  const running = s.session.prompt("/chronicle");
  const pane = await screen.next();
  await settled();
  pane.handleInput("d");
  assert.deepEqual(text(pane).slice(1, -2), ["The collector's complete status is being read."]);
  collector.mode = "failed";
  collector.reason = "spool-busy";
  collector.release();
  await settled();
  assert.deepEqual(text(pane).slice(1, -2), ["The collector's complete status was not read: spool-busy."]);
  pane.handleInput("d");
  assert.equal(text(pane)[0], rule("Chronicle", "collecting · last scan just now"), "the facts are those of the last reading");
  pane.handleInput(ESC);
  await running;
  assert.equal(screen.closed(), 1);
});

test("the entry inside the real overview: the row with its facts, and keys that follow the collector's state", { timeout: 30_000 }, async (t) => {
  const overview = process.env.PI_CHRONICLE_PONY;
  assert.ok(overview, "PI_CHRONICLE_PONY must name the packaged ponygirls-pony extension; this test may not be skipped");
  const screen = terminal(t, PLAIN_THEME);
  const s = await start(t, new MemoryCollector(), screen, [overview]);
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  assert.deepEqual(text(pane), [
    rule("Ponygirls · 1 extension", "all quiet"),
    "▌ 📡 Chronicle  collecting · last scan just now",
    "     Daemon     running · last scan just now",
    "     Uploads    on · this project is collected",
    "     Last scan  12,819 sessions · 25 read · 7 uploaded · 24 quarantined",
    "     Queue      2 uploads pending",
    "─".repeat(WIDTH),
    "⏎ status  p pause uploads  x exclude this project  tab all widgets  esc close",
  ]);

  // The key sends the extension's own command; the overview reads the row again within its second.
  pane.handleInput("p");
  await until(() => text(pane)[1] === "▌ 📡 Chronicle  paused · 2 uploads queued");
  assert.equal(text(pane).at(-1), "⏎ status  p resume uploads  x exclude this project  tab all widgets  esc close");
  pane.handleInput("x");
  await until(() => text(pane).at(-1) === "⏎ status  p resume uploads  x include this project  tab all widgets  esc close");
  assert.equal(text(pane)[3], "     Uploads    paused · this project is excluded");
  pane.handleInput("p");
  await until(() => text(pane)[1] === "▌ 📡 Chronicle  collecting · this project excluded");
  pane.handleInput("x");
  await until(() => text(pane)[1] === "▌ 📡 Chronicle  collecting · last scan just now");
  assert.deepEqual(s.collector.asked.filter((asked) => asked !== SUMMARY), ["pause", `exclude ${PROJECT}`, "resume", `include ${PROJECT}`]);
  assert.deepEqual(s.notified.map(([, level]) => level), ["info", "info", "info", "info"]);

  // A directory above the project excludes it: no key lifts that, and none is offered.
  s.collector.controls = { paused: false, exclusions: ["/home/u/work"] };
  const shown = s.session.prompt("/chronicle status");
  (await screen.next()).handleInput(ESC);
  await shown;
  await until(() => text(pane).at(-1) === "⏎ status  p pause uploads  tab all widgets  esc close");
  assert.equal(text(pane)[3], "     Uploads    on · this project is excluded with ~/work");
  pane.handleInput("x");

  pane.handleInput(ENTER);
  const status = await screen.next();
  assert.equal(text(status)[0], rule("Chronicle", "collecting · this project excluded"));
  status.handleInput(ESC);
  pane.handleInput(ESC);
  await running;
  assert.equal(s.collector.asked.filter((asked) => asked.startsWith("exclude")).length, 1, "x did nothing while it was not offered");
  assert.equal(s.sent.length, 0, "no key reached the model");
  assert.deepEqual(s.errors, []);
});

test("a session that ends while a control is under way reads nothing after it", async (t) => {
  const s = await start(t, new MemoryCollector(), null, []);
  s.collector.hold();
  const running = s.session.prompt("/chronicle pause");
  await settled();
  assert.deepEqual(s.collector.asked, [SUMMARY, "pause"]);
  await s.session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" });
  s.collector.release();
  await running;
  await settled();
  assert.deepEqual(s.collector.asked, [SUMMARY, "pause"], "the control's answer came after the session's end: no reading follows it");
  assert.deepEqual(s.errors, []);
});

test("a pane opened again and again while the complete status is slow asks for it once more at most", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t, PLAIN_THEME);
  const collector = new MemoryCollector();
  const s = await start(t, collector, screen, []);
  collector.holdStatus();
  const statuses = (): number => collector.asked.filter((asked) => asked === "status").length;
  for (let opened = 0; opened < 3; opened += 1) {
    const running = s.session.prompt("/chronicle");
    const pane = await screen.next();
    await settled();
    pane.handleInput(ESC);
    await running;
  }
  const running = s.session.prompt("/chronicle");
  const pane = await screen.next();
  await settled();
  assert.equal(statuses(), 1, "one request is under way; the later panes wait for one more, together");
  collector.release();
  await settled();
  assert.equal(statuses(), 2);
  pane.handleInput("d");
  assert.deepEqual(text(pane).slice(1, -2), ["Chronicle collector status", "Queue: 2 pending"], "the open pane shows the answer it waited for");
  pane.handleInput(ESC);
  await running;
  assert.deepEqual(s.errors, []);
});

// Unlike the summary, the collector's complete status creates an absent state directory when it is asked for.
for (const [mode, why] of [
  ["absent", "the collector is not installed"], ["unconfigured", "the collector is not installed"], ["disabled", "the collector is disabled"],
  ["uninitialized", "no collector state is visible here"], ["failed", "the collector's status is unreadable (spool-busy)"],
] as const) {
  test(`a pane opened over a collector that is ${mode} does not ask for the complete status, and the details say why there is none`, { timeout: 15_000 }, async (t) => {
    const screen = terminal(t, PLAIN_THEME);
    const collector = new MemoryCollector();
    collector.mode = mode;
    const s = await start(t, collector, screen, []);
    const running = s.session.prompt("/chronicle");
    const pane = await screen.next();
    await settled();
    assert.deepEqual(collector.asked, [SUMMARY, SUMMARY], "the start's reading and the opening's");
    pane.handleInput("d");
    assert.deepEqual(text(pane).slice(1, -2), [`No complete status: ${why}.`]);
    pane.handleInput(ESC);
    await running;
    assert.deepEqual(s.errors, []);
  });
}

test("a collector whose state appears while the pane is open is asked for its complete status then, once", { timeout: 15_000 }, async (t) => {
  t.mock.timers.enable({ apis: ["setInterval"] });
  const screen = terminal(t, PLAIN_THEME);
  const collector = new MemoryCollector();
  collector.mode = "uninitialized";
  const s = await start(t, collector, screen, []);
  const running = s.session.prompt("/chronicle");
  const pane = await screen.next();
  await settled();
  pane.handleInput("d");
  assert.deepEqual(collector.asked, [SUMMARY, SUMMARY], "no complete status while there is no state");
  collector.mode = "summary";
  for (let reading = 0; reading < 2; reading += 1) {
    t.mock.timers.tick(5000);
    await settled();
  }
  assert.deepEqual(collector.asked.filter((asked) => asked === "status"), ["status"]);
  assert.deepEqual(text(pane).slice(1, -2), ["Chronicle collector status", "Queue: 2 pending"]);
  pane.handleInput(ESC);
  await running;
});

test("a project that cannot be determined in a directory with an escape sequence in its name: the reason is shown escaped", async (t) => {
  const notified: [string, NotifyLevel][] = [];
  const reason = "Cannot resolve Git project at /work/clear\x1b[2Jscreen: fatal: bad config";
  const s = await startPiSession(t, {
    extensions: [(pi) => { registerChronicle(pi, { collector: new MemoryCollector(), clock: () => NOW, home: HOME, resolveProject: () => { throw new Error(reason); } }); }],
    extensionPaths: [], ui: { mode: "rpc", notify: (message, level) => { notified.push([message, level]); } },
  });
  await settled();
  await s.session.prompt("/chronicle");
  await s.session.prompt("/chronicle exclude");
  assert.deepEqual(notified, [
    [`Chronicle: status unreadable\nError: ${operatorDisplay(reason)}`, "info"],
    [`Chronicle: this session's project could not be determined: ${operatorDisplay(reason)}`, "error"],
  ]);
});

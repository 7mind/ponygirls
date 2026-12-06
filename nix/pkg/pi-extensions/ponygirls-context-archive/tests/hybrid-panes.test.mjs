// The hybrid switch in the two panes: the row of the settings pane that sets the switch file, and the facts of the
// status pane. The panes are opened and driven by keys, as the commands open them in the TUI; the switch file and
// the host's search settings are real files of an agent directory that each test makes.
import assert from "node:assert/strict";
import test from "node:test";
import { execFileSync } from "node:child_process";
import { existsSync, linkSync, lstatSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, readlinkSync, rmSync, statSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { Key, matchesKey, visibleWidth } from "@earendil-works/pi-tui";
import { SEARCH_SETTINGS_FILE, VectorGraphUnavailable } from "@ponygirls/pi-search";
import { PLAIN_THEME } from "@ponygirls/pi-ui";
import { registerContextArchiveOf, registerContextArchiveWithPanes } from "../index.ts";
import { RECALL_TOOL } from "../src/archive.ts";
import { HYBRID_SWITCH_FILENAME, NO_HYBRID, readHybridSwitch, systemHybrid, systemHybridPorts } from "../src/hybrid.ts";
import { hybridFacts, hybridNote, systemHybridPanes, writeHybridSwitch } from "../src/hybrid-panes.ts";
import { apply, eventBus, frozen, LARGE_PAYLOAD_CHARS, manifests, MemoryPreferences, recentTurns, toolGroup } from "./fixtures.mjs";
import { BASE_DESCRIPTION, BASE_PARAMETERS, HYBRID_DESCRIPTION, SECOND_MANIFEST, SWITCHED_ON, ScriptedService, hybridInstance, settled, switchedBy, watchedHybridPorts } from "./hybrid-fixtures.mjs";
import { archivedResult, steppingClock, watchedPorts } from "./search-fixtures.mjs";

const unhandled = [];
process.on("unhandledRejection", (reason) => unhandled.push(reason));
test.afterEach(() => assert.deepEqual(unhandled, [], "no rejection without a handler"));

const ON = '{"version":1,"enabled":true}\n', OFF = '{"version":1,"enabled":false}\n';
const HOST = "embed.example.net";
/** Settings that the engine's reader accepts, with everything in them that a pane must not show. */
const SERVICE = JSON.stringify({ version: 1, embedding: {
  operationUrl: `https://${HOST}:8443/v1/embeddings?api-version=7&signature=QUERYSECRET`, credentialFile: "/run/secrets/embedding-key-file",
  manifestUrl: `https://${HOST}:8443/v1/manifest?signature=QUERYSECRET`, model: null, revision: null, dimensions: null, sendDimensions: null,
  queryPrefix: null, documentPrefix: null, normalization: null, deadlineMs: 30000, maxBatch: 16, maxInputBytes: 8192, maxRequestBytes: 1048576, maxResponseBytes: 8388608 } });
const NEVER_SHOWN = ["QUERYSECRET", "embedding-key-file", "/run/secrets", "8443", "/v1/", "api-version", "signature", "https:"];
const REFUSED = "the search settings are refused: the file is no JSON in UTF-8";
const DOWN = "\x1b[B", TAB = "\t", SPACE = " ", SAVE = "\x13", INHERIT = "r", ESCAPE = "\x1b";
const KEYS = { matches: (data, action) => action === "tui.select.cancel" ? matchesKey(data, Key.escape) : action === "tui.select.confirm" ? matchesKey(data, Key.enter)
  : action === "tui.select.up" ? matchesKey(data, Key.up) : matchesKey(data, Key.down) };
const WIDE = 400;

/** An agent directory of the test's own; `files` are written into it. */
function agentDirectory(t, files = {}) {
  const directory = mkdtempSync(join(tmpdir(), "context-archive-panes-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  for (const [name, content] of Object.entries(files)) writeFileSync(join(directory, name), content);
  return directory;
}
/** Every name in the directory with what is there: a link's target, or a file's content. */
const listing = (directory) => Object.fromEntries(readdirSync(directory).sort().map((name) => {
  const path = join(directory, name);
  return [name, lstatSync(path).isSymbolicLink() ? `-> ${readlinkSync(path)}` : lstatSync(path).isDirectory() ? "directory" : readFileSync(path, "utf8")];
}));
/** The extension's own panes on a directory, with a count of what is asked of them. A test breaks one by setting `failure`. */
function watchedPanes(directory) {
  const real = systemHybridPanes(directory);
  /** `held`: while it is a promise, a reading of the search settings does not answer before it settles. `reading`: the last one, which settles with it. */
  const watch = { places: 0, writes: [], readings: 0, failure: () => null, held: null, reading: Promise.resolve() };
  const breaking = (name) => { const error = watch.failure(name); if (error !== null) throw error; };
  watch.ports = {
    path: real.path,
    place: () => { watch.places += 1; breaking("place"); return real.place(); },
    write: (enabled) => { watch.writes.push(enabled); breaking("write"); real.write(enabled); },
    embedding: () => {
      watch.reading = (async () => { watch.readings += 1; breaking("embedding"); if (watch.held !== null) await watch.held; return real.embedding(); })();
      return watch.reading;
    },
  };
  return watch;
}
function history(manager) {
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let at = 0; at < 8; at++) toolGroup(manager, `call-${at}`, at % 4 === 0 ? LARGE_PAYLOAD_CHARS : 0);
  recentTurns(manager);
}
/** How long a test waits for what must happen at once, before it fails instead of waiting for ever. */
const PROMPT_MILLISECONDS = 10_000;
/** Waits for `promise`, and fails where it does not settle: a pane that was closed and whose command has not ended. */
async function ended(promise, what) {
  let timer;
  const late = new Promise((resolve) => { timer = setTimeout(resolve, PROMPT_MILLISECONDS, "late"); });
  try {
    assert.notEqual(await Promise.race([promise, late]), "late", what);
  } finally {
    clearTimeout(timer);
  }
}
const answered = async (run) => { try { return { value: await run() }; } catch (error) { return { error: String(error) }; } };

/**
 * One extension instance in the TUI, as pi binds it: `views` are the panes it opened, each with the component it
 * was given, and `calls` what it asked of pi. Without `panes` the registration is the one without the switch in its panes.
 */
function tuiInstance(manager, hybridSource, panes, searchPorts = watchedPorts(steppingClock(0)).ports) {
  const handlers = new Map(); const commands = new Map(); const tools = new Map();
  const notifications = []; const calls = []; const views = []; let aborts = 0;
  /** Told of each pane as it is opened. */
  let viewOpened = () => {};
  /** The pane that is opened next, or null where `ended` settles first: the command ended and opened none. */
  const nextView = (begin) => {
    const next = new Promise((resolve) => { viewOpened = resolve; });
    const ended = begin();
    return { ended, view: Promise.race([next, ended.then(() => null, () => null)]) };
  };
  let active = ["bash"];
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    appendEntry: (type, data) => { calls.push(["appendEntry", type]); return manager.appendCustomEntry(type, data); },
    registerTool: (tool) => { calls.push(["registerTool", tool.exposure, tool.description, JSON.stringify(tool.parameters)]); tools.set(tool.name, tool); },
    getActiveTools: () => active, setActiveTools: (names) => { calls.push(["setActiveTools", [...names]]); active = names; }, events: eventBus(),
  };
  const ctx = { cwd: "/fixture", isProjectTrusted: () => false, hasUI: true, sessionManager: manager, mode: "tui", model: { contextWindow: 80000 }, signal: undefined,
    getContextUsage: () => ({ tokens: 79000, contextWindow: 80000 }), abort() { aborts++; },
    ui: {
      notify: (message, level) => notifications.push({ message, level }), setWidget() {},
      // As pi shows a custom component: the factory is called at once, a pane closed before it has its component gets none, and a closed one is disposed.
      custom: (factory) => new Promise((resolve, reject) => {
        const record = { closed: false, component: null, mounted: null };
        views.push(record);
        const done = () => {
          if (record.closed) return;
          record.closed = true; resolve();
          if (record.component !== null && record.component.dispose !== undefined) record.component.dispose();
        };
        /** Settles when the factory has: with the component, or with nothing where it failed or the pane was closed first. */
        record.mounted = Promise.resolve(factory({ terminal: { rows: 40 }, requestRender() {} }, PLAIN_THEME, KEYS, done))
          .then((component) => { if (!record.closed) record.component = component; }, (error) => { if (!record.closed) reject(error); });
        viewOpened(record);
      }),
    } };
  if (panes === undefined) registerContextArchiveOf(pi, new MemoryPreferences(), searchPorts, hybridSource);
  else registerContextArchiveWithPanes(pi, new MemoryPreferences(), searchPorts, hybridSource, panes);
  const boundary = (name) => handlers.get(name)({ entries: [], outcome: "completed", context: { contextEntries: manager.buildSessionProjection().entries } }, ctx);
  const command = (args, context = ctx) => commands.get("context-archive").handler(args, context);
  /** Settles when the settings pane that was opened last has ended for good. */
  let settingsShowing = Promise.resolve();
  /** Runs the command and answers the pane it opened, once the pane has its component. */
  const opened = async (args) => {
    const { ended: showing, view } = nextView(() => command(args));
    const record = await view;
    assert.notEqual(record, null, `"/context-archive ${args}" opens a pane`);
    record.status = args === "status";
    await record.mounted;
    assert.notEqual(record.component, null, `the pane of "/context-archive ${args}" has its component`);
    return { pane: record.component, showing };
  };
  /** The settings pane as it stands: the view opens it anew after each save, and a status pane opened since is not it. */
  const settingsPane = () => {
    const record = views.findLast((view) => view.status !== true);
    assert.equal(record.closed, false, "the settings pane is open");
    return record.component;
  };
  const instance = {
    ctx, notifications, calls, views, command, opened, aborts: () => aborts,
    start: () => handlers.get("session_start")({}, ctx),
    request: () => {
      const messages = frozen(structuredClone(manager.buildSessionProjection().messages));
      handlers.get("context")({ messages }, ctx);
      handlers.get("context_with_system")({ messages }, ctx);
    },
    turnEnd: () => boundary("turn_end"), beforeSettle: () => boundary("agent_before_settle"),
    tool: () => tools.get(RECALL_TOOL),
    recall: async (params) => { const tool = tools.get(RECALL_TOOL); return (await tool.execute("call", tool.prepareArguments(params), undefined, undefined, ctx)).details; },
    /** The complete status text, as print mode gets it. */
    status: async () => { await command("status", { ...ctx, mode: "rpc" }); return notifications.pop().message; },
    shutdown: () => handlers.get("session_shutdown")({}, ctx),
    /** The settings pane, with the row of the switch selected on `tab`. */
    settings: async (tab = "global") => {
      const { pane, showing } = await opened("settings");
      settingsShowing = showing;
      for (const key of [DOWN, DOWN, ...(tab === "session" ? [] : tab === "project" ? [TAB] : [TAB, TAB])]) pane.handleInput(key);
      return { showing, pane: settingsPane, row: () => rowOf(settingsPane()), lines: () => settingsPane().render(WIDE).map((line) => line.trimEnd()),
        /** Everything the pane shows, as one text: a description that is longer than a line is whole in it. */
        text: () => settingsPane().render(WIDE).map((line) => line.trim()).join(" ") };
    },
    /** Saves the selected tab and answers once the pane is open again, as the view opens it after an apply. */
    save: async () => {
      const record = await nextView(() => { settingsPane().handleInput(SAVE); return settingsShowing; }).view;
      assert.notEqual(record, null, "the pane is open again after the save");
      await record.mounted;
    },
    close: async (showing) => { settingsPane().handleInput(ESCAPE); await ended(showing, "the command of the settings pane ends when the pane is closed"); },
    /** The facts of the status pane, by label, each value on one line; the pane is closed again. */
    facts: async () => {
      const { pane, showing } = await opened("status");
      const lines = pane.render(WIDE).map((line) => line.trimEnd());
      pane.handleInput(ESCAPE); await ended(showing, "the command of the status pane ends when the pane is closed");
      return Object.fromEntries(lines.flatMap((line) => { const fact = /^ {2}(\S+) {2,}(.*)$/.exec(line); return fact === null ? [] : [[fact[1], fact[2]]]; }));
    },
  };
  instance.start();
  return instance;
}
/** The row of the switch as the pane draws it: the box, the HERE cell, the EFFECTIVE cell and the note. */
function rowOf(pane) {
  const line = pane.render(WIDE).find((candidate) => candidate.includes("Hybrid search (experiment)"));
  const cells = /^(?:▌| ) (\[.\]) Hybrid search \(experiment\) {2}(\S+(?: •)?) +(\S+ · \S+)(?: {2}(.*\S))? *$/.exec(line);
  assert.notEqual(cells, null, line);
  return { box: cells[1], here: cells[2], effective: cells[3], note: cells[4] === undefined ? "" : cells[4] };
}

test("a session whose panes are never opened asks nothing of the switch's panes, and is, call for call, the session of a registration without them", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, "context-archive.json": '{"version":3}\n' });
  const before = listing(directory);
  const manager = SessionManager.inMemory();
  history(manager);
  const watch = watchedPanes(directory);
  const plain = tuiInstance(manager, NO_HYBRID, undefined);
  const paned = tuiInstance(manager, systemHybrid(directory), watch.ports);
  for (const instance of [plain, paned]) {
    assert.equal(instance.tool().description, BASE_DESCRIPTION);
    assert.equal(JSON.stringify(instance.tool().parameters), BASE_PARAMETERS);
  }
  for (let round = 0; ; round++) {
    assert.ok(round < 100, "the archiving of the fixture comes to its end");
    plain.request(); paned.request();
    const planned = round % 2 === 0 ? [plain.turnEnd(), paned.turnEnd()] : [plain.beforeSettle(), paned.beforeSettle()];
    assert.deepEqual(planned[1], planned[0], `the batch of boundary ${round}`);
    if (planned[0] === undefined) break;
    apply(manager, planned[0].entries);
  }
  const archived = manifests(manager.getBranch());
  assert.ok(archived.length >= 8);
  for (const request of [{ action: "list", limit: 20 }, { action: "read", entryId: archived[0].data.entryId, sha256: archived[0].data.sha256, limit: 300 },
    { action: "find", query: "call-3 said" }, { action: "find", mode: "words", query: "said call" }, { action: "find", mode: "hybrid", query: "what did the third call say" }]) {
    assert.deepEqual(await answered(() => paned.recall(request)), await answered(() => plain.recall(request)), JSON.stringify(request));
  }
  // The commands that open no pane, and the status in print mode, are those of before too.
  for (const args of ["off", "on", "inherit", "thresholds 80 55", "thresholds inherit"]) { await plain.command(args); await paned.command(args); }
  assert.equal(await paned.status(), await plain.status());
  assert.deepEqual(paned.notifications, plain.notifications);
  // Outside the TUI the settings command says what it said, and reads nothing for a pane it does not open.
  await paned.command("settings", { ...paned.ctx, mode: "rpc" }); await plain.command("settings", { ...plain.ctx, mode: "rpc" });
  assert.deepEqual(paned.notifications.at(-1), plain.notifications.at(-1));
  plain.shutdown(); paned.shutdown();
  await settled();
  assert.deepEqual(paned.calls, plain.calls);
  assert.deepEqual([watch.places, watch.writes, watch.readings], [0, [], 0], "no read of the switch for a pane, no write, no read of the search settings");
  assert.deepEqual([paned.views.length, plain.views.length], [0, 0]);
  assert.deepEqual(listing(directory), before, "the agent directory is as it was");
});

test("the file that the pane writes for off is read as off, not as faulty, and a session started with it is the one started without a file", async (t) => {
  const directory = agentDirectory(t), path = join(directory, HYBRID_SWITCH_FILENAME);
  const watch = watchedPanes(directory);
  const setter = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), watch.ports);
  const settings = await setter.settings();
  settings.pane().handleInput(SPACE); await setter.save();
  assert.deepEqual(readHybridSwitch(path), { kind: "on" });
  settings.pane().handleInput(SPACE); await setter.save();
  assert.deepEqual(watch.writes, [true, false]);
  assert.deepEqual(readHybridSwitch(path), { kind: "off" }, "the extension's own reader");
  assert.deepEqual(systemHybrid(directory)(), { kind: "off" }, "the extension's own source of a session start");
  assert.equal(readFileSync(path, "utf8"), OFF);
  await setter.close(settings.showing); setter.shutdown();

  // The same session, seen by a registration that knows no hybrid mode and by one that starts with the written file.
  const manager = SessionManager.inMemory();
  history(manager);
  const before = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, NO_HYBRID);
  const after = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, systemHybrid(directory));
  assert.equal(after.tool().description, BASE_DESCRIPTION);
  assert.equal(JSON.stringify(after.tool().parameters), BASE_PARAMETERS);
  before.request(); after.request();
  const planned = [before.turnEnd(), after.turnEnd()];
  assert.deepEqual(planned[1], planned[0]);
  apply(manager, planned[0].entries);
  for (const request of [{ action: "list", limit: 20 }, { action: "find", query: "call-3 said" }, { action: "find", mode: "words", query: "said call" },
    { action: "find", mode: "hybrid", query: "what did the third call say" }]) {
    assert.deepEqual(await answered(() => after.recall(request)), await answered(() => before.recall(request)), JSON.stringify(request));
  }
  assert.deepEqual(await answered(() => after.recall({ action: "find", mode: "hybrid", query: "said" })), { error: "Error: find mode must be one of: literal, words" });
  assert.equal(await after.status(), await before.status());
  assert.doesNotMatch(await after.status(), /[Hh]ybrid/);
  before.shutdown(); after.shutdown();
  await settled();
  assert.deepEqual(after.calls, before.calls);
});

test("on the global tab a saved toggle writes the switch, a second one a file that says off, and a saved inherit removes it; nothing else of the agent directory is touched", async (t) => {
  const others = { [SEARCH_SETTINGS_FILE]: SERVICE, "context-archive.json": '{"version":3,"enabled":true}\n', "auth.json": "{}", [`${HYBRID_SWITCH_FILENAME}.bak`]: "kept" };
  const directory = agentDirectory(t, others), path = join(directory, HYBRID_SWITCH_FILENAME);
  mkdirSync(join(directory, "sessions"));
  const stamps = () => Object.fromEntries(Object.keys(others).map((name) => { const { ino, mtimeMs, size } = statSync(join(directory, name)); return [name, [ino, mtimeMs, size]]; }));
  const untouched = { ...others, sessions: "directory" }, stamped = stamps();
  const watch = watchedPanes(directory);
  const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), watch.ports);
  const settings = await instance.settings();
  assert.deepEqual(settings.row(), { box: "[ ]", here: "inherit", effective: "off · default", note: "" });
  assert.ok(settings.lines().includes(`Saved to ${path}`), "the row names the file it is stored in");

  // Staged, nothing is written; saved, the file is the switch as the reader takes it.
  settings.pane().handleInput(SPACE);
  assert.equal(settings.row().here, "on •");
  assert.deepEqual([watch.writes, listing(directory)], [[], untouched]);
  await instance.save();
  assert.deepEqual(watch.writes, [true]);
  assert.deepEqual(readHybridSwitch(path), { kind: "on" });
  assert.deepEqual(listing(directory), { ...untouched, [HYBRID_SWITCH_FILENAME]: ON });
  assert.equal(statSync(path).mode & 0o777, 0o600);
  assert.ok(settings.lines().includes("Saved global; other scopes' drafts retained."));
  assert.deepEqual(settings.row(), { box: "[x]", here: "on", effective: "on · global", note: "not in this session yet: /reload" });

  settings.pane().handleInput(SPACE); await instance.save();
  assert.deepEqual(watch.writes, [true, false]);
  assert.deepEqual(readHybridSwitch(path), { kind: "off" });
  assert.deepEqual(listing(directory), { ...untouched, [HYBRID_SWITCH_FILENAME]: OFF });
  assert.deepEqual(settings.row(), { box: "[ ]", here: "off", effective: "off · global", note: "" });

  settings.pane().handleInput(INHERIT); await instance.save();
  assert.deepEqual(watch.writes, [true, false, null]);
  assert.equal(existsSync(path), false);
  assert.deepEqual(listing(directory), untouched);
  assert.deepEqual(settings.row(), { box: "[ ]", here: "inherit", effective: "off · default", note: "" });
  // Removing what is not there is no fault.
  writeHybridSwitch(path, null);
  assert.deepEqual(listing(directory), untouched);
  assert.deepEqual(stamps(), stamped, "no other file was written again");

  // The other rows of the pane are saved to the archive's own settings, and the switch is not written for them.
  settings.pane().handleInput("\x1b[A"); settings.pane().handleInput("\x1b[A"); settings.pane().handleInput(SPACE); await instance.save();
  assert.deepEqual(watch.writes, [true, false, null]);
  assert.equal(existsSync(path), false);
  await instance.close(settings.showing);
  assert.deepEqual([instance.aborts(), instance.notifications.filter(({ level }) => level === "error")], [0, []]);
  instance.shutdown();
});

test("the switch is written beside the path and renamed over it: another name of the old file keeps the old content, and a write that cannot end leaves nothing behind", (t) => {
  const directory = agentDirectory(t), path = join(directory, HYBRID_SWITCH_FILENAME), other = join(directory, "the-old-file");
  writeHybridSwitch(path, true);
  linkSync(path, other);
  const old = statSync(path).ino;
  writeHybridSwitch(path, false);
  assert.equal(readFileSync(other, "utf8"), ON, "the old file was not written into");
  assert.equal(readFileSync(path, "utf8"), OFF);
  assert.notEqual(statSync(path).ino, old, "the path holds another file");
  assert.deepEqual(readdirSync(directory).sort(), [HYBRID_SWITCH_FILENAME, "the-old-file"], "the file beside the path is gone");

  // A path that a rename cannot replace: the write fails, what was there stays, and no file is left beside it.
  rmSync(path); mkdirSync(path); writeFileSync(join(path, "inside"), "kept");
  assert.throws(() => writeHybridSwitch(path, true));
  assert.deepEqual(readdirSync(directory).sort(), [HYBRID_SWITCH_FILENAME, "the-old-file"]);
  assert.equal(readFileSync(join(path, "inside"), "utf8"), "kept");
});

test("a symbolic link at the path is shown as managed and is never replaced, removed or written through, with its target or without", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE }), path = join(directory, HYBRID_SWITCH_FILENAME);
  const store = join(directory, "store"), target = join(store, "switch.json");
  mkdirSync(store);
  for (const [content, said, effective] of [[ON, { kind: "on" }, "on · managed"], [OFF, { kind: "off" }, "off · managed"], [null, { kind: "faulty", reason: "it could not be read (ENOENT)" }, "off · managed"]]) {
    rmSync(path, { force: true }); rmSync(target, { force: true });
    if (content !== null) writeFileSync(target, content);
    symlinkSync(target, path);
    const before = listing(directory), targetBefore = content === null ? null : statSync(target).mtimeMs;
    assert.deepEqual(readHybridSwitch(path), said);
    const watch = watchedPanes(directory);
    const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), watch.ports);
    const settings = await instance.settings();
    const row = settings.row();
    assert.deepEqual([row.box, row.here, row.effective], [said.kind === "on" ? "[x]" : "[ ]", "·", effective], String(content));
    assert.ok(settings.lines().includes(`${HYBRID_SWITCH_FILENAME} is a link, set by the host's configuration or by hand, and is not written here.`));
    assert.equal(settings.lines().at(-1), "↑↓ select  tab scope  esc close", "no key that changes the row");
    assert.equal(settings.lines().some((line) => line.startsWith("Saved to")), false);
    // No key stages anything, so nothing can be saved; and the write itself refuses, for a value and for the removal.
    for (const key of [SPACE, "\r", INHERIT, "e", SAVE]) settings.pane().handleInput(key);
    await settled();
    assert.deepEqual([watch.writes, instance.views.length], [[], 1]);
    for (const enabled of [true, false, null]) assert.throws(() => watch.ports.write(enabled), /^Error: context-archive-hybrid\.json was not written; the row Hybrid search \(experiment\) says why on the global tab$/);
    assert.deepEqual(listing(directory), before);
    assert.equal(lstatSync(path).isSymbolicLink(), true);
    assert.equal(readlinkSync(path), target);
    assert.deepEqual(content === null ? [existsSync(target), null] : [readFileSync(target, "utf8"), statSync(target).mtimeMs], [content === null ? false : content, targetBefore]);
    assert.deepEqual(readdirSync(store), content === null ? [] : ["switch.json"], "nothing was written beside the target");
    await instance.close(settings.showing);
    // The status pane says whose the switch is, and does not say that the settings pane switches on what it cannot write.
    assert.equal((await instance.facts()).Hybrid, `${said.kind === "on" ? "on · the embedding has not begun in this session" : said.kind === "off" ? "off"
      : `off · ${HYBRID_SWITCH_FILENAME} is faulty: ${said.reason}`} · set by the host's configuration or by hand`);
    instance.shutdown();
  }

  // A link that takes the place of the file while a change is staged: the save is refused in the pane, the link stays,
  // and the row shows at once what the link says, not what was staged.
  for (const content of [OFF, null]) {
    rmSync(path, { force: true }); rmSync(target, { force: true });
    const watch = watchedPanes(directory);
    const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), watch.ports);
    const settings = await instance.settings();
    settings.pane().handleInput(SPACE);
    assert.deepEqual(settings.row(), { box: "[x]", here: "on •", effective: "on · global", note: "not in this session yet: /reload" });
    if (content !== null) writeFileSync(target, content);
    symlinkSync(target, path);
    await instance.save();
    assert.match(settings.text(), /Apply did not complete: Error: context-archive-hybrid\.json was not written; the row Hybrid search \(experiment\) says why on the global tab\. Saved state was refreshed\./);
    assert.deepEqual(settings.row(), { box: "[ ]", here: "· •", effective: "off · managed", note: content === null ? "switch file faulty" : "" }, String(content));
    assert.ok(settings.lines().includes(`${HYBRID_SWITCH_FILENAME} is a link, set by the host's configuration or by hand, and is not written here.`));
    assert.deepEqual(watch.writes, [true], "the one write, which was refused");
    assert.equal(lstatSync(path).isSymbolicLink(), true);
    assert.equal(readlinkSync(path), target);
    assert.deepEqual(readdirSync(store), content === null ? [] : ["switch.json"], "nothing was written through the link or beside its target");
    if (content !== null) assert.equal(readFileSync(target, "utf8"), content);
    assert.deepEqual(readdirSync(directory).sort(), [HYBRID_SWITCH_FILENAME, SEARCH_SETTINGS_FILE, "store"]);
    await instance.close(settings.showing); instance.shutdown();
  }
});

test("at 100 and 60 columns: a refused save gives its reason once, in the line of the row; that line calls a link a link; and the fact of the service is its host", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE }), path = join(directory, HYBRID_SWITCH_FILENAME), target = join(directory, "by-hand.json");
  const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), watchedPanes(directory).ports);
  const settings = await instance.settings();
  settings.pane().handleInput(SPACE);
  // A link made by hand, to a file beside it: nothing of it is of the Nix store.
  writeFileSync(target, ON);
  symlinkSync(target, path);
  await instance.save();
  const { pane, showing } = await instance.opened("status");
  for (const width of [100, 60]) {
    /** What a pane shows at this width as one text, the wrapped lines joined. */
    const shown = (lines) => { for (const line of lines) assert.ok(visibleWidth(line) <= width, line); return lines.map((line) => line.trim()).join(" "); };
    const text = shown(settings.pane().render(width));
    const count = (part) => text.split(part).length - 1;
    assert.equal(count("Apply did not complete: Error: context-archive-hybrid.json was not written; the row Hybrid search (experiment) says why on the global tab. Saved state was refreshed."), 1, text);
    assert.equal(count("context-archive-hybrid.json is a link, set by the host's configuration or by hand, and is not written here."), 1, text);
    assert.deepEqual([count("link"), count("Nix store")], [1, 0], text);
    assert.equal(pane.render(width).map((line) => line.trimEnd()).filter((line) => line.includes("Embedding")).join("|"), `  Embedding   ${HOST}`, String(width));
    // The fact of the switch says of the link what the row says.
    const facts = shown(pane.render(width));
    assert.ok(facts.includes("off in this session · on after /reload and in new sessions · set by the host's configuration or by hand Embedding"), facts);
  }
  pane.handleInput(ESCAPE); await ended(showing, "the status pane closes");
  await instance.close(settings.showing); instance.shutdown();
});

test("a faulty file is shown with the reader's own reason, the mode is off, and a saved value replaces the file", async (t) => {
  for (const content of ["on\n", '{"version":2,"enabled":true}', '{"version":1,"enabled":true,"service":"x"}']) {
    const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: content }), path = join(directory, HYBRID_SWITCH_FILENAME);
    const read = readHybridSwitch(path);
    assert.equal(read.kind, "faulty");
    const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), systemHybridPanes(directory));
    assert.equal(instance.tool().description, BASE_DESCRIPTION, "the session started without the mode");
    const facts = await instance.facts();
    assert.equal(facts.Hybrid, `off · ${HYBRID_SWITCH_FILENAME} is faulty: ${read.reason}`);
    assert.equal(Object.hasOwn(facts, "Embedding"), false);
    const settings = await instance.settings();
    assert.deepEqual(settings.row(), { box: "[ ]", here: "inherit", effective: "off · default", note: "switch file faulty" });
    assert.ok(settings.lines().some((line) => line.startsWith(`Off: ${HYBRID_SWITCH_FILENAME} is faulty (${read.reason}); saving a value here replaces it. Experiment: `)), read.reason);
    assert.equal(settings.lines().at(-1), "↑↓ select  tab scope  space toggle  esc close", "there is no value here to inherit away");
    assert.equal(readFileSync(path, "utf8"), content, "looking at it changes nothing");
    settings.pane().handleInput(SPACE); await instance.save();
    assert.deepEqual(readHybridSwitch(path), { kind: "on" });
    assert.deepEqual(settings.row(), { box: "[x]", here: "on", effective: "on · global", note: "not in this session yet: /reload" });
    assert.equal(settings.lines().some((line) => line.includes("faulty")), false);
    await instance.close(settings.showing); instance.shutdown();
  }
});

test("the row is closed on the tabs of the session and of the project: it shows the value, takes no change, and nothing is written", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
  const before = listing(directory);
  const watch = watchedPanes(directory);
  const { semantic } = switchedPorts();
  const manager = SessionManager.inMemory();
  const instance = tuiInstance(manager, SWITCHED_ON(semantic.ports), watch.ports);
  for (const tab of ["session", "project"]) {
    const settings = await instance.settings(tab);
    assert.deepEqual(settings.row(), { box: "[x]", here: "·", effective: "on · global", note: "" }, tab);
    assert.ok(settings.lines().includes("One switch for the whole account: set it on the global tab."), tab);
    assert.equal(settings.lines().at(-1), "↑↓ select  tab scope  esc close", tab);
    for (const key of [SPACE, "\r", INHERIT, "e", SAVE]) settings.pane().handleInput(key);
    await settled();
    assert.equal(instance.views.at(-1).closed, false, "nothing was there to save");
    await instance.close(settings.showing);
  }
  assert.deepEqual([watch.writes, listing(directory)], [[], before]);
  assert.deepEqual(manager.getEntries().filter((entry) => entry.type === "custom"), [], "no record of the session either");
  instance.shutdown();
});

/** A scripted service with the ports of a session whose switch is on. */
function switchedPorts() {
  const service = new ScriptedService();
  return { service, semantic: watchedHybridPorts(service) };
}
/** A session with archives on its branch already. */
function archivedSession(count = 3) {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let at = 0; at < count; at++) archivedResult(manager, `passage ${at} of the fixture\n${"a line of no interest to anybody\n".repeat(160)}`);
  return manager;
}

test("the note of the row is the one of its state, for every state of the switch, of the session and of the search settings", async (t) => {
  const switches = { absent: null, on: ON, off: OFF, faulty: "{" };
  const services = { configured: SERVICE, none: null, refused: '{"version":1,"embedding":' };
  // What the note says: what the switch still needs, then how the running session differs from it; both where both hold.
  const NOT_YET = "not in this session yet: /reload", KEEPS = "this session keeps it until /reload";
  const without = { false: "", true: KEEPS }, faulty = { false: "switch file faulty", true: `switch file faulty · ${KEEPS}` };
  const NOTES = {
    absent: { configured: without, none: without, refused: without },
    off: { configured: without, none: without, refused: without },
    faulty: { configured: faulty, none: faulty, refused: faulty },
    on: { configured: { false: NOT_YET, true: "" }, none: { false: `needs an embedding service · ${NOT_YET}`, true: "needs an embedding service" },
      refused: { false: `search settings refused · ${NOT_YET}`, true: "search settings refused" } },
  };
  const expected = (file, service, sessionOn) => NOTES[file][service][sessionOn];
  const seen = new Set();
  for (const [file, content] of Object.entries(switches)) for (const [service, settingsFile] of Object.entries(services)) for (const sessionOn of [false, true]) {
    const directory = agentDirectory(t, { ...(content === null ? {} : { [HYBRID_SWITCH_FILENAME]: content }), ...(settingsFile === null ? {} : { [SEARCH_SETTINGS_FILE]: settingsFile }) });
    const before = listing(directory);
    const instance = tuiInstance(SessionManager.inMemory(), sessionOn ? SWITCHED_ON(switchedPorts().semantic.ports) : NO_HYBRID, systemHybridPanes(directory));
    const settings = await instance.settings();
    const name = `${file}, service ${service}, session ${sessionOn ? "on" : "off"}`;
    const row = settings.row();
    assert.equal(row.note, expected(file, service, sessionOn), name);
    assert.deepEqual([row.box, row.here, row.effective], file === "on" ? ["[x]", "on", "on · global"] : file === "off" ? ["[ ]", "off", "off · global"] : ["[ ]", "inherit", "off · default"], name);
    seen.add(row.note);
    // The description names the service by its host, or says that there is none, or why its settings cannot be used.
    const description = settings.text();
    assert.ok(description.includes("are sent to the embedding service of the host's search settings, which a session reads once, when it first needs the service. They "), name);
    assert.equal(description.includes(`They name ${HOST} now. The switch is read when a session starts`), service === "configured", name);
    assert.equal(description.includes("They name none now (programs.pi.search.embedding names one); a session that finds none refuses mode hybrid."), service === "none", name);
    assert.equal(description.includes(`They cannot be used now (${REFUSED}); a session that finds them so refuses mode hybrid.`), service === "refused", name);
    assert.equal(description.includes("faulty"), file === "faulty", name);
    await instance.close(settings.showing); instance.shutdown();
    assert.deepEqual(listing(directory), before, `${name}: looking writes nothing`);
  }
  assert.deepEqual([...seen].sort(), ["", "needs an embedding service", `needs an embedding service · ${NOT_YET}`, NOT_YET, "search settings refused", `search settings refused · ${NOT_YET}`,
    "switch file faulty", `switch file faulty · ${KEEPS}`, KEEPS]);
  // A change that is staged counts as what the pane would save: the note follows it before the save.
  const place = { read: { kind: "off" }, present: false, link: false };
  assert.equal(hybridNote(place, { kind: "configured", host: HOST }, false, true), NOT_YET);
  assert.equal(hybridNote(place, { kind: "configured", host: HOST }, true, true), "");
  assert.equal(hybridNote(place, { kind: "none" }, false, true), `needs an embedding service · ${NOT_YET}`);
});

/** The fact `Embedding` for the fixture's settings, and what it adds in a session that has read its settings already. */
const NAMED = HOST, KEPT = "this session keeps its earlier reading until /reload";

test("the facts of the status pane say what the switch, the session's half and the service have come to, each from its own values", async (t) => {
  const embedded = (status) => /\nHybrid search: on; (\d+) of (\d+) passages embedded, (\d+) of them ready to rank/.exec(status).slice(1).map(Number);
  // Off, as shipped: one fact, and the search settings are not read for it.
  {
    const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE });
    const watch = watchedPanes(directory);
    const instance = tuiInstance(archivedSession(), systemHybrid(directory), watch.ports);
    assert.deepEqual(await instance.facts(), { State: "on (global default) · 3 archived entries on this branch", Context: "79k / 80k tokens",
      Thresholds: "archive at 70% (56k) → release to 50% (40k) · defaults", Settings: "memory:context-archive · project .pi/context-archive.json (ignored: untrusted)",
      Hybrid: "off · an experiment: /context-archive settings switches it on" });
    assert.deepEqual([watch.places, watch.readings], [1, 0], "the switch is read when the pane opens; the search settings are not");
    // Switched on after the start: the session stays without the mode, and the service is shown.
    writeFileSync(join(directory, HYBRID_SWITCH_FILENAME), ON);
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]), ["off in this session · on after /reload and in new sessions", NAMED]);
    assert.deepEqual([watch.places, watch.readings], [2, 1]);
    assert.equal(instance.tool().description, BASE_DESCRIPTION, "the session does not follow the file");
    // The next start does.
    instance.start();
    assert.equal(instance.tool().description, HYBRID_DESCRIPTION);
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]), ["on · the embedding has not begun in this session", NAMED]);
    // Switched off after the start, and removed: the session keeps the mode until its next start.
    for (const content of [OFF, null]) {
      if (content === null) rmSync(join(directory, HYBRID_SWITCH_FILENAME)); else writeFileSync(join(directory, HYBRID_SWITCH_FILENAME), content);
      assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]),
        ["on in this session · the embedding has not begun in this session · off after /reload and in new sessions", NAMED]);
    }
    writeFileSync(join(directory, HYBRID_SWITCH_FILENAME), "{");
    assert.equal((await instance.facts()).Hybrid, "on in this session · the embedding has not begun in this session · off after /reload and in new sessions"
      + ` · ${HYBRID_SWITCH_FILENAME} is faulty: it is no JSON`);
    instance.shutdown();
  }
  // On, with a service that answers: the engine's counts while the embedding goes on, and when nothing is left.
  {
    const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
    const { service, semantic } = switchedPorts();
    // One request holds four texts, as a service's bounds hold some and not all: the embedding takes several boundaries.
    const bound = service.bound.bind(service);
    service.bound = (manifest) => { const embedder = bound(manifest); return { ...embedder, documentsInOneRequest: (texts, signal) => embedder.documentsInOneRequest(texts.slice(0, 4), signal) }; };
    const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), systemHybridPanes(directory));
    assert.equal((await instance.facts()).Hybrid, "on · the embedding has not begun in this session");
    let partial = null;
    for (let boundary = 0; boundary < 200; boundary++) {
      instance.request();
      assert.equal(instance.turnEnd(), undefined);
      await settled();
      const [withVector, chunks, inGraph] = embedded(await instance.status());
      const facts = await instance.facts();
      if (withVector === chunks && inGraph === chunks && chunks > 0) { assert.equal(facts.Hybrid, `on · ${chunks} passages embedded and ready to rank`); break; }
      assert.equal(facts.Hybrid, `on · ${withVector} of ${chunks} passages embedded · ${inGraph} ready to rank`);
      assert.equal(facts.Embedding, `${NAMED} · ${KEPT}`);
      if (withVector > 0) partial = facts.Hybrid;
      assert.ok(boundary < 199, "the embedding came to its end");
    }
    assert.notEqual(partial, null, "a state with some passages embedded and some not was seen");
    // A request that fails: said with the service, and gone after the next one that succeeds.
    archivedResult(instance.ctx.sessionManager, `one more passage\n${"a line of no interest to anybody\n".repeat(160)}`);
    service.fail("documents", { kind: "status", status: 503 }, 1);
    instance.request(); instance.turnEnd(); await settled();
    assert.match(await instance.status(), /; the last request to the embedding service failed \(status\)\.$/);
    assert.equal((await instance.facts()).Embedding, `${NAMED} · ${KEPT} · this session's last request failed (status)`);
    // The settings file comes to name another host: the fact says what the file names, and whose the failed request was.
    writeFileSync(join(directory, SEARCH_SETTINGS_FILE), SERVICE.replaceAll(HOST, "other.example.net"));
    assert.equal((await instance.facts()).Embedding, `other.example.net · ${KEPT} · this session's last request failed (status)`);
    instance.shutdown();
  }
  // Held: the service answers under another identity than the adopted one, and the mode is refused for the session.
  {
    const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
    const { service, semantic } = switchedPorts();
    const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), systemHybridPanes(directory));
    instance.request(); instance.turnEnd(); await settled();
    service.serving = SECOND_MANIFEST;
    await assert.rejects(instance.recall({ action: "find", mode: "hybrid", query: "passage of the fixture" }), /another identity than the adopted one$/);
    assert.match(await instance.status(), /; held for this session \(another-identity\): mode hybrid is refused\.$/);
    const [withVector, chunks, inGraph] = embedded(await instance.status());
    assert.equal((await instance.facts()).Hybrid, `on · mode hybrid is refused: held for this session (another-identity) · ${withVector} of ${chunks} passages embedded · ${inGraph} ready to rank`);
    instance.shutdown();
  }
  // On, without a service: refused, once the session has asked for one; the settings as the pane reads them.
  {
    const directory = agentDirectory(t, { [HYBRID_SWITCH_FILENAME]: ON });
    // The session's own ports, with its one reading of the host's settings held, so that the test can wait for it.
    const system = systemHybridPorts(directory);
    let read = Promise.resolve(null);
    const ports = { ...system, service: () => { read = system.service(); return read; } };
    const instance = tuiInstance(archivedSession(), switchedBy(join(directory, HYBRID_SWITCH_FILENAME), ports), systemHybridPanes(directory));
    const boundary = async () => { instance.request(); instance.turnEnd(); await read.catch(() => null); await settled(); };
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]),
      ["on · the embedding has not begun in this session", "not configured · programs.pi.search.embedding names one"]);
    await boundary();
    assert.match(await instance.status(), /\nHybrid search: on, but no embedding service is configured; mode hybrid is refused\.$/);
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]), ["on · mode hybrid is refused", `not configured · programs.pi.search.embedding names one · ${KEPT}`]);
    // Settings for a service are installed after the session read that there is none: the session goes on refusing and sends nothing,
    // and the panes say what the file names now, not where this session sends.
    writeFileSync(join(directory, SEARCH_SETTINGS_FILE), SERVICE);
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]), ["on · mode hybrid is refused", `${NAMED} · ${KEPT}`]);
    const settings = await instance.settings();
    assert.ok(settings.text().includes(`are sent to the embedding service of the host's search settings, which a session reads once, when it first needs the service. They name ${HOST} now.`));
    assert.equal(settings.row().note, "");
    await instance.close(settings.showing);
    await assert.rejects(instance.recall({ action: "find", mode: "hybrid", query: "passage of the fixture" }), /no embedding service is configured/);
    // Settings that the reader refuses: the half of the session fails on them, and the pane says why they cannot be used.
    writeFileSync(join(directory, SEARCH_SETTINGS_FILE), '{"version":1,"embedding":');
    assert.equal((await instance.facts()).Embedding, `settings refused · ${REFUSED} · ${KEPT}`);
    instance.start();
    await boundary();
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]), [`failed · ${REFUSED} · mode hybrid is refused in this session`, `settings refused · ${REFUSED}`]);
    instance.shutdown();
  }
  // A semantic half that fails when it is opened.
  {
    const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
    const { semantic } = switchedPorts();
    semantic.failure = (name) => name === "open" ? new VectorGraphUnavailable(new Error("no such module")) : null;
    const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), systemHybridPanes(directory));
    instance.request(); instance.turnEnd(); await settled();
    assert.deepEqual(await instance.facts().then(({ Hybrid, Embedding }) => [Hybrid, Embedding]),
      ["failed · the USearch addon could not be loaded: no vector graph can be opened · mode hybrid is refused in this session", NAMED]);
    instance.shutdown();
  }
});

test("the state of each fact is what its colour says: ok while it works, attention for what the user can mend, error for a failure", () => {
  const absent = { read: { kind: "off" }, present: false, link: false }, on = { read: { kind: "on" }, present: true, link: false };
  const states = (state) => hybridFacts(state).map(({ label, value }) => [label, value.map((segment) => segment.state === undefined ? "plain" : segment.state)]);
  const counts = { kind: "embedding", chunks: 5, withVector: 3, inGraph: 2, unavailable: 1, adopted: true, lastFailure: null, hold: null };
  const service = { kind: "configured", host: HOST };
  assert.deepEqual(states({ place: absent, session: null, embedding: null }), [["Hybrid", ["settled", "plain"]]]);
  assert.deepEqual(states({ place: { read: { kind: "faulty", reason: "it is no JSON" }, present: true, link: false }, session: null, embedding: null }), [["Hybrid", ["attention", "attention"]]]);
  assert.deepEqual(states({ place: on, session: null, embedding: service }), [["Hybrid", ["settled", "plain"]], ["Embedding", ["plain"]]]);
  assert.deepEqual(states({ place: on, session: { kind: "not-begun" }, embedding: service }), [["Hybrid", ["ok", "plain"]], ["Embedding", ["plain"]]]);
  assert.deepEqual(states({ place: on, session: counts, embedding: service }), [["Hybrid", ["ok", "plain", "plain", "plain"]], ["Embedding", ["plain", "plain"]]]);
  assert.deepEqual(hybridFacts({ place: on, session: counts, embedding: service })[0].value.map(({ text }) => text),
    ["on", "3 of 5 passages embedded", "2 ready to rank", "1 not of this branch or of an original that verifies"]);
  assert.deepEqual(states({ place: on, session: { ...counts, lastFailure: "timeout" }, embedding: service }), [["Hybrid", ["ok", "plain", "plain", "plain"]], ["Embedding", ["plain", "plain", "attention"]]]);
  assert.deepEqual(states({ place: on, session: { ...counts, hold: "another-identity" }, embedding: service })[0], ["Hybrid", ["attention", "attention", "plain", "plain", "plain"]]);
  assert.deepEqual(states({ place: on, session: { kind: "unconfigured" }, embedding: { kind: "none" } }), [["Hybrid", ["attention", "attention"]], ["Embedding", ["attention", "plain", "plain"]]]);
  assert.deepEqual(states({ place: on, session: { kind: "failed", reason: "broken" }, embedding: { kind: "refused", reason: REFUSED } }), [["Hybrid", ["error", "error", "plain"]], ["Embedding", ["attention", "attention"]]]);
  // Counts are written as the panes write counts.
  assert.equal(hybridFacts({ place: on, session: { ...counts, chunks: 12345, withVector: 12345, inGraph: 12345, unavailable: 0 }, embedding: service })[0].value[1].text, "12,345 passages embedded and ready to rank");
});

test("nothing of the embedding service is shown but its host name: no port, path or query of its address, and nothing of its key file", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
  assert.deepEqual(await systemHybridPanes(directory).embedding(), { kind: "configured", host: HOST }, "the reading holds the host name and nothing else of the settings");
  const { semantic } = switchedPorts();
  const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), systemHybridPanes(directory));
  instance.request(); instance.turnEnd(); await settled();
  const shown = [];
  for (const tab of ["session", "project", "global"]) {
    const settings = await instance.settings(tab);
    for (const width of [60, 100, WIDE]) shown.push(...settings.pane().render(width));
    await instance.close(settings.showing);
  }
  const { pane, showing } = await instance.opened("status");
  for (const width of [60, 100, WIDE]) shown.push(...pane.render(width));
  pane.handleInput("d");
  shown.push(...pane.render(WIDE));
  pane.handleInput(ESCAPE); await showing;
  const text = shown.join("\n");
  assert.ok(text.includes(`They name ${HOST} now.`) && text.includes(`Embedding   ${NAMED}`), "the host is shown in both panes");
  for (const secret of NEVER_SHOWN) assert.equal(text.includes(secret), false, secret);
  assert.deepEqual(instance.notifications, []);
  instance.shutdown();

  // An address with credentials in it is refused by the engine's reader; the reason that the panes show holds nothing of the address.
  writeFileSync(join(directory, SEARCH_SETTINGS_FILE), SERVICE.replaceAll(`https://${HOST}`, `https://USERNAME7:USERSECRET@${HOST}`));
  const reading = await systemHybridPanes(directory).embedding();
  assert.equal(reading.kind, "refused");
  const refusing = tuiInstance(archivedSession(), SWITCHED_ON(switchedPorts().semantic.ports), systemHybridPanes(directory));
  const settings = await refusing.settings();
  const refused = [settings.text(), ...Object.values(await refusing.facts())].join("\n");
  await refusing.close(settings.showing);
  assert.ok(refused.includes(`They cannot be used now (${reading.reason})`) && refused.includes(`settings refused · ${reading.reason}`), "the refusal is shown in both panes");
  for (const secret of [...NEVER_SHOWN, "USERSECRET", "USERNAME7", HOST]) assert.equal(refused.includes(secret), false, secret);
  refusing.shutdown();
});

test("a fault of the new pane code stays in the pane: a reading or a write that throws is said there, and the handlers, the tool and the session go on", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE }), path = join(directory, HYBRID_SWITCH_FILENAME);
  const manager = SessionManager.inMemory();
  history(manager);
  const watch = watchedPanes(directory);
  const instance = tuiInstance(manager, systemHybrid(directory), watch.ports);
  const errors = () => instance.notifications.filter(({ level }) => level === "error").map(({ message }) => message);
  /** The extension still does its work: a request, a boundary that archives, and the tool. */
  const works = async (name) => {
    instance.request();
    const planned = instance.turnEnd();
    if (planned !== undefined) apply(manager, planned.entries);
    assert.ok((await instance.recall({ action: "list", limit: 20 })).total >= 1, name);
    assert.equal((await instance.recall({ action: "find", query: "call-1 said" })).matches.length, 1, name);
    assert.equal(instance.aborts(), 0, name);
  };

  // The search settings cannot be read: the pane opens, and the row says that they are refused, with the reason.
  watch.failure = (name) => name === "embedding" ? new Error("the settings port is broken") : null;
  let settings = await instance.settings();
  settings.pane().handleInput(SPACE);
  assert.equal(settings.row().note, "search settings refused · not in this session yet: /reload");
  assert.ok(settings.text().includes("They cannot be used now (the settings port is broken); a session that finds them so refuses mode hybrid."));
  await instance.close(settings.showing);
  assert.deepEqual(errors(), []);
  await works("after a reading of the search settings that throws");

  // The write throws: the pane is open again with the reason and the draft, and the file is as it was.
  watch.failure = (name) => name === "write" ? new Error("no space left on device") : null;
  settings = await instance.settings();
  settings.pane().handleInput(SPACE); await instance.save();
  assert.match(settings.lines().join("\n"), /Apply did not complete: Error: no space left on device\. Saved state was refreshed\. Storage may already have changed; draft retained\./);
  assert.equal(settings.row().here, "on •");
  assert.equal(existsSync(path), false);
  await instance.close(settings.showing);
  assert.deepEqual(errors(), []);
  await works("after a write that throws");

  // The switch cannot be read: the settings pane does not open, and says why where the panes say such things.
  watch.failure = (name) => name === "place" ? new Error("the switch port is broken") : null;
  const views = instance.views.length;
  await instance.command("settings");
  assert.deepEqual(errors(), ["Context archive settings: Error: the switch port is broken"]);
  assert.equal(instance.views.length, views, "no pane was opened");
  // The status pane opens with the archive's own facts, and says what it could not read.
  const facts = await instance.facts();
  assert.deepEqual(Object.keys(facts), ["State", "Context", "Thresholds", "Settings"]);
  assert.deepEqual(errors().slice(1), ["Context archive: the hybrid switch could not be read for the status pane: Error: the switch port is broken"]);
  await works("after readings of the switch that throw");
  assert.equal(await instance.status(), await instance.status(), "the status text is still given");

  // Mended, the panes are what they are without a fault.
  watch.failure = () => null;
  settings = await instance.settings();
  assert.deepEqual(settings.row(), { box: "[ ]", here: "inherit", effective: "off · default", note: "" });
  await instance.close(settings.showing);
  assert.equal((await instance.facts()).Hybrid, "off · an experiment: /context-archive settings switches it on");
  instance.shutdown();
  await settled();
});

test("a registration without the switch in its panes has the panes of before: two rows, and no fact of the mode, also while a session's switch is on", async () => {
  const { semantic } = switchedPorts();
  const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), undefined);
  const { pane, showing } = await instance.opened("settings");
  const lines = pane.render(100).map((line) => line.trimEnd());
  assert.deepEqual(lines.slice(1, 4), ["      SETTING                     HERE     EFFECTIVE", "▌ [x] Automatic context archival  inherit  on · default", "   ✎  Archive watermarks          inherit  70% high / 50% low · default"]);
  assert.equal(lines.some((line) => line.includes("Hybrid")), false);
  pane.handleInput(ESCAPE); await showing;
  assert.deepEqual(Object.keys(await instance.facts()), ["State", "Context", "Thresholds", "Settings"]);
  instance.shutdown();
});

test("what a pane holds is released when it closes, when the session ends and when another starts; a reading that ends after its session opens no pane", async (t) => {
  const directory = agentDirectory(t, { [SEARCH_SETTINGS_FILE]: SERVICE, [HYBRID_SWITCH_FILENAME]: ON });
  const before = listing(directory);
  const watch = watchedPanes(directory);
  const { semantic } = switchedPorts();
  const instance = tuiInstance(archivedSession(), SWITCHED_ON(semantic.ports), watch.ports);
  await settled();
  const held = () => process.getActiveResourcesInfo().sort();
  const atStart = held();
  /** A pane that was closed from outside: its command has ended, it is disposed, and no key does anything to it. */
  const released = async (record, showing, what) => {
    assert.equal(record.closed, true, what);
    await ended(showing, `${what}: the command of the pane ends`);
    const views = instance.views.length;
    for (const key of [SPACE, INHERIT, SAVE, "d", "\r"]) record.component.handleInput(key);
    await settled();
    assert.deepEqual([instance.views.length, watch.writes, listing(directory)], [views, [], before], what);
  };

  // A settings pane with a change that is staged and not saved: the session ends, then another one starts.
  for (const end of [() => instance.shutdown(), () => instance.start()]) {
    const settings = await instance.settings();
    settings.pane().handleInput(SPACE);
    assert.equal(settings.row().here, "off •");
    const record = instance.views.at(-1);
    end();
    await released(record, settings.showing, "a settings pane whose session is over");
    instance.start();
  }
  // The status pane, the same.
  for (const end of [() => instance.shutdown(), () => instance.start()]) {
    const { showing } = await instance.opened("status");
    const record = instance.views.at(-1);
    end();
    await released(record, showing, "a status pane whose session is over");
    instance.start();
  }

  // The search settings are still being read for a pane when another session starts: the pane of the session that is over does not open in it.
  for (const args of ["settings", "status"]) {
    let release;
    watch.held = new Promise((resolve) => { release = resolve; });
    const [views, places, readings] = [instance.views.filter((view) => view.component !== null).length, watch.places, watch.readings];
    const showing = instance.command(args);
    await settled();
    assert.equal(watch.readings, readings + 1, `${args}: the reading is out`);
    instance.start();
    watch.held = null; release();
    await ended(showing, `${args}: the command ends`);
    await watch.reading;
    await settled();
    assert.equal(instance.views.filter((view) => view.component !== null).length, views, `${args}: no pane got a component`);
    assert.equal(instance.views.every((view) => view.closed), true, `${args}: nothing is left open`);
    if (args === "settings") assert.equal(watch.places, places, "the switch was not read for a pane that does not open");
  }
  assert.deepEqual(instance.notifications.filter(({ level }) => level === "error"), []);
  instance.shutdown();
  await settled();
  assert.deepEqual(held(), atStart, "no timer, watcher or handle is left of the panes");
  assert.deepEqual(listing(directory), before);
});

test("a pipe at the path of the switch or of the search settings is not waited for: the panes open and say what is there, and a save replaces the pipe", async (t) => {
  const directory = agentDirectory(t), path = join(directory, HYBRID_SWITCH_FILENAME);
  // Nobody writes into these pipes: a pane that opened one to read it, or wrote into one, would never return.
  for (const pipe of [path, join(directory, SEARCH_SETTINGS_FILE)]) execFileSync("mkfifo", [pipe]);
  const instance = tuiInstance(SessionManager.inMemory(), systemHybrid(directory), systemHybridPanes(directory));
  assert.equal((await instance.facts()).Hybrid, `off · ${HYBRID_SWITCH_FILENAME} is faulty: it is no regular file`);
  const settings = await instance.settings();
  assert.deepEqual(settings.row(), { box: "[ ]", here: "inherit", effective: "off · default", note: "switch file faulty" });
  settings.pane().handleInput(SPACE);
  assert.equal(settings.row().note, "search settings refused · not in this session yet: /reload");
  await instance.save();
  assert.deepEqual(readHybridSwitch(path), { kind: "on" });
  assert.equal(readFileSync(path, "utf8"), ON, "the pipe was replaced by the file");
  assert.equal(lstatSync(join(directory, SEARCH_SETTINGS_FILE)).isFIFO(), true, "the other pipe is as it was");
  await instance.close(settings.showing);
  assert.deepEqual(instance.notifications.filter(({ level }) => level === "error"), []);
  instance.shutdown();
});

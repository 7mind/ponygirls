/**
 * Behavioral-Active × Blackbox × Group; /pony in a real pi session beside other extensions: what it lists,
 * how its keys reach their commands, and that neither side needs the other.
 */
import assert from "node:assert/strict";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import type { ExtensionContext, ExtensionFactory, ExtensionUIContext } from "@earendil-works/pi-coding-agent";
import { KeybindingsManager, TUI_KEYBINDINGS } from "@earendil-works/pi-tui";
import { PLAIN_THEME, PONY_CHANNEL, PONY_ENTER, PONY_ORDER, checkPonySummary, collectPonyEntries, providePonyEntry } from "@ponygirls/pi-ui";
import { ponyOverview } from "../index.ts";
import { EMPTY_TEXT, FAILED_STATE } from "../src/overview.ts";
import { DOWN, ENTER, ESC } from "./fixtures.ts";
import { startPiSession, type NotifyLevel, type PiSession, type SessionUi } from "./pi-session.ts";

const WIDTH = 80;
const SHORTCUT = "ctrl+alt+p";
const DEADLINE_MS = 5000;

interface Pane {
  render(width: number): string[];
  handleInput(data: string): void;
  dispose?(): void;
}

interface Terminal {
  custom: ExtensionUIContext["custom"];
  /** The pane the next `/pony` puts on screen. */
  next(): Promise<Pane>;
  /** Panes pi was told are finished. */
  closed(): number;
}

/** The part of pi's terminal UI the command uses: it mounts what the factory returns until `done` is called. */
function terminal(t: TestContext): Terminal {
  const mounted: Pane[] = [];
  const unclaimed: Pane[] = [];
  const waiting: ((pane: Pane) => void)[] = [];
  let closed = 0;
  t.after(() => { for (const pane of mounted) pane.dispose?.(); });
  const tui = { terminal: { rows: 40 }, requestRender: () => {} };
  const keys = new KeybindingsManager(TUI_KEYBINDINGS, {});
  const custom = (factory: (...deps: unknown[]) => Pane | Promise<Pane>): Promise<unknown> => new Promise((resolve, reject) => {
    Promise.resolve(factory(tui, PLAIN_THEME, keys, (value: unknown) => { closed += 1; resolve(value); })).then((pane) => {
      mounted.push(pane);
      const claim = waiting.shift();
      if (claim === undefined) unclaimed.push(pane);
      else claim(pane);
    }, reject);
  });
  return {
    custom: custom as unknown as ExtensionUIContext["custom"],
    next: () => {
      const pane = unclaimed.shift();
      return pane === undefined ? new Promise((resolve) => { waiting.push(resolve); }) : Promise.resolve(pane);
    },
    closed: () => closed,
  };
}

async function until(check: () => boolean): Promise<void> {
  const deadline = Date.now() + DEADLINE_MS;
  while (!check()) {
    if (Date.now() > deadline) throw new Error("the awaited state did not come");
    await new Promise((resolve) => { setTimeout(resolve, 5); });
  }
}

const text = (pane: Pane): string[] => pane.render(WIDTH).map((line) => line.replace(/\x1b\[[0-9;]*m/g, "").trimEnd());

/** An extension beside the overview: its command, and an entry whose actions name that command. */
function probe(id: string, title: string, order: number, calls: string[]): ExtensionFactory {
  return (pi) => {
    pi.registerCommand(id, { description: `Probe ${id}`, handler: async (args, ctx) => {
      calls.push(`/${id}${args === "" ? "" : ` ${args}`}${ctx.isIdle() ? "" : " during a turn"}`);
    } });
    providePonyEntry<ExtensionContext>(pi.events, {
      id, title, glyph: "◆", order,
      actions: [{ key: PONY_ENTER, label: "status", command: id }, { key: "s", label: "settings", command: `${id} settings` }],
      summary: (ctx) => ({ state: { text: `on · ${ctx.mode}`, state: "ok" }, facts: [[{ label: "Model", value: [{ text: ctx.model === undefined ? "none" : ctx.model.id }] }]] }),
    });
  };
}

interface Started extends PiSession {
  written: string[];
  notified: [string, NotifyLevel][];
  calls: string[];
}

/** The overview between two extensions that load after and before it in overview order. */
async function start(t: TestContext, mode: "print" | "rpc" | Terminal, beside: (calls: string[]) => readonly ExtensionFactory[], promptTemplates: readonly string[]): Promise<Started> {
  const written: string[] = [];
  const notified: [string, NotifyLevel][] = [];
  const calls: string[] = [];
  const notify = (message: string, level: NotifyLevel): void => { notified.push([message, level]); };
  const ui: SessionUi = mode === "print" ? { mode } : mode === "rpc" ? { mode, notify } : { mode: "tui", notify, custom: mode.custom };
  const [first, ...rest] = beside(calls);
  const overview = ponyOverview((line) => { written.push(line); });
  const session = await startPiSession(t, { extensions: first === undefined ? [overview] : [first, overview, ...rest], extensionPaths: [], promptTemplates, ui });
  return { ...session, get requests() { return session.requests; }, written, notified, calls };
}

const TWO = (calls: string[]): ExtensionFactory[] => [probe("beta", "Beta", PONY_ORDER.cuckoo, calls), probe("alpha", "Alpha", PONY_ORDER.agents, calls)];
const NONE = (): ExtensionFactory[] => [];
const NO_TEMPLATES: readonly string[] = [];

test("the command fits the command menu, the shortcut is registered, and nothing is added for the model", async (t) => {
  const s = await start(t, "rpc", TWO, NO_TEMPLATES);
  const command = s.pi.getCommands().find((candidate) => candidate.name === "pony");
  assert.ok(command, "the /pony command exists");
  assert.ok(command.description !== undefined && command.description.length <= 60);
  assert.ok(s.shortcuts.has(SHORTCUT));
  assert.equal(s.pi.getAllTools().some((tool) => /pony/.test(tool.name)), false, "it registers no tool");
  assert.deepEqual(s.errors, []);
});

test("a client without the terminal UI is notified of one line per entry, in overview order whatever the load order", async (t) => {
  const s = await start(t, "rpc", TWO, NO_TEMPLATES);
  await s.session.prompt("/pony");
  assert.deepEqual(s.notified, [["Alpha: on · rpc\nBeta: on · rpc", "info"]]);
  assert.deepEqual(s.written, []);
  assert.equal(s.requests, 0, "the command does not involve the model");
  assert.deepEqual(s.errors, []);
});

test("a print run gets the lines on the process output, since pi drops its notifications", async (t) => {
  const s = await start(t, "print", TWO, NO_TEMPLATES);
  await s.session.prompt("/pony");
  assert.deepEqual(s.written, ["Alpha: on · print\nBeta: on · print\n"]);
  assert.deepEqual(s.notified, []);
});

test("without an extension that offers an entry the overview still works and says how to get entries", async (t) => {
  const s = await start(t, "rpc", NONE, NO_TEMPLATES);
  await s.session.prompt("/pony");
  assert.deepEqual(s.notified, [[EMPTY_TEXT, "info"]]);
  assert.deepEqual(s.errors, []);
});

test("in the terminal UI the command opens the pane over the entries of the extensions beside it; a key runs the extension's own command", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const s = await start(t, screen, TWO, NO_TEMPLATES);
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  assert.deepEqual(text(pane), [
    `── Ponygirls · 2 extensions ${"─".repeat(39)} all quiet ──`,
    "▌ ◆ Alpha  on · tui",
    "    Model  scripted",
    "",
    "  ◆ Beta   on · tui",
    "─".repeat(WIDTH),
    "↑↓ select  ⏎ status  s settings  tab all widgets  esc close",
  ]);
  pane.handleInput(ENTER);
  pane.handleInput(DOWN);
  pane.handleInput("s");
  await until(() => s.calls.length === 2);
  assert.deepEqual(s.calls, ["/alpha", "/beta settings"]);
  assert.equal(s.requests, 0, "the commands were run, not sent to the model");
  assert.equal(screen.closed(), 0, "the pane stays open under whatever the command shows");
  pane.handleInput(ESC);
  await running;
  assert.equal(screen.closed(), 1);
  assert.deepEqual(s.errors, []);
});

test("a key runs its command at once while the model is answering", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const s = await start(t, screen, TWO, NO_TEMPLATES);
  s.hold();
  const turn = s.session.prompt("a question for the model");
  await until(() => s.session.isStreaming && s.requests === 1);
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  pane.handleInput("s");
  await until(() => s.calls.length === 1);
  assert.deepEqual(s.calls, ["/alpha settings during a turn"]);
  assert.equal(s.session.isStreaming, true, "the turn is still running");
  pane.handleInput(ESC);
  await running;
  s.release();
  await turn;
  assert.equal(s.requests, 1, "nothing but the user's question reached the model");
  assert.deepEqual(s.errors, []);
});

test("an action whose command the session does not have sends nothing: the pane says why and the model is not asked", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const orphan: ExtensionFactory = (pi) => {
    providePonyEntry<ExtensionContext>(pi.events, { id: "orphan", title: "Orphan", glyph: "◆", order: PONY_ORDER.tools,
      actions: [{ key: PONY_ENTER, label: "status", command: "no-such-command now" }], summary: () => ({ state: { text: "on", state: "ok" }, facts: [] }) });
  };
  const s = await start(t, screen, () => [orphan], NO_TEMPLATES);
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  pane.handleInput(ENTER);
  assert.deepEqual(text(pane).slice(-2), ["/no-such-command is not a command of this session; nothing was sent.", "⏎ status  tab all widgets  esc close"]);
  pane.handleInput(ESC);
  await running;
  assert.equal(s.requests, 0);
  assert.equal(s.session.isStreaming, false);
  assert.deepEqual(s.errors, []);
});

test("a prompt template named like an action's command is not run in the command's place", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const templated: ExtensionFactory = (pi) => {
    providePonyEntry<ExtensionContext>(pi.events, { id: "templated", title: "Templated", glyph: "◆", order: PONY_ORDER.tools,
      actions: [{ key: PONY_ENTER, label: "status", command: "review" }], summary: () => ({ state: { text: "on", state: "ok" }, facts: [] }) });
  };
  const s = await start(t, screen, () => [templated], ["review"]);
  assert.equal(s.pi.getCommands().find((command) => command.name === "review")?.source, "prompt", "the session has the template");
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  pane.handleInput(ENTER);
  assert.equal(text(pane).at(-2), "/review is not a command of this session; nothing was sent.");
  pane.handleInput(ESC);
  await running;
  assert.equal(s.requests, 0, "the template's text did not reach the model");
});

test("an entry the overview refuses is reported as that extension's error; the pane lists the others", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const malformed: ExtensionFactory = (pi) => {
    providePonyEntry<ExtensionContext>(pi.events, { id: "Malformed", title: "Malformed", glyph: "◆", order: PONY_ORDER.tools, actions: [], summary: () => ({ state: { text: "on", state: "ok" }, facts: [] }) });
  };
  const s = await start(t, screen, (calls) => [malformed, probe("alpha", "Alpha", PONY_ORDER.agents, calls)], NO_TEMPLATES);
  const running = s.session.prompt("/pony");
  const pane = await screen.next();
  assert.deepEqual(text(pane).slice(0, 2), [`── Ponygirls · 1 extension ${"─".repeat(40)} all quiet ──`, "▌ ◆ Alpha  on · tui"]);
  pane.handleInput(ESC);
  await running;
  await until(() => s.errors.length === 1);
  assert.equal(s.errors[0]!.event, `events:${PONY_CHANNEL}`);
  assert.match(s.errors[0]!.error, /Pony entry id is not lower-case letters, digits and dashes/);
});

test("the shortcut opens the same pane", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const s = await start(t, screen, TWO, NO_TEMPLATES);
  const shortcut = s.shortcuts.get(SHORTCUT);
  assert.ok(shortcut);
  const running = Promise.resolve(shortcut.handler(s.session.extensionRunner.createContext()));
  const pane = await screen.next();
  assert.equal(text(pane)[1], "▌ ◆ Alpha  on · tui");
  pane.handleInput(ESC);
  await running;
  assert.equal(screen.closed(), 1);
});

test("with arguments the command opens nothing and says that it takes none", async (t) => {
  const screen = terminal(t);
  const s = await start(t, screen, TWO, NO_TEMPLATES);
  await s.session.prompt("/pony alpha");
  assert.deepEqual(s.notified, [["/pony takes no arguments.", "warning"]]);
  assert.equal(screen.closed(), 0);
});

test("the end of the session closes an open pane", { timeout: 15_000 }, async (t) => {
  const screen = terminal(t);
  const s = await start(t, screen, TWO, NO_TEMPLATES);
  const running = s.session.prompt("/pony");
  await screen.next();
  await s.session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" });
  await running;
  assert.equal(screen.closed(), 1);
});

test("an extension that offers an entry works in a session without the overview", async (t) => {
  const calls: string[] = [];
  const notified: [string, NotifyLevel][] = [];
  const s = await startPiSession(t, { extensions: [probe("alpha", "Alpha", PONY_ORDER.agents, calls)], extensionPaths: [], promptTemplates: NO_TEMPLATES,
    ui: { mode: "rpc", notify: (message, level) => { notified.push([message, level]); } } });
  await s.session.prompt("/alpha status");
  assert.deepEqual(calls, ["/alpha status"]);
  assert.equal(s.pi.getCommands().some((command) => command.name === "pony"), false);
  assert.deepEqual(s.errors, []);
});

/**
 * Extensions of the packaged tree that offer an entry and load in a session without a terminal, a
 * network or files of their own, each with the title of its entry.
 */
const PACKAGED: readonly (readonly [string, string])[] = [
  ["ponygirls-codex-goals", "Goal"],
  ["ponygirls-subagents", "Agents"],
  ["ponygirls-verify-review", "Verify & review"],
  ["ponygirls-bg-tasks", "Tasks"],
  ["ponygirls-inbox", "Inbox"],
  ["ponygirls-blabber", "Blabber"],
  ["ponygirls-cuckoo", "Cuckoo"],
  ["ponygirls-historian", "Historian"],
  ["ponygirls-chronicle", "Chronicle"],
  ["ponygirls-compaction", "Compaction"],
  ["ponygirls-context-archive", "Context archive"],
  ["ponygirls-context-junkie", "Context junkie"],
  ["ponygirls-codegraph", "Code index"],
  ["ponygirls-tokemon", "Quotas"],
  ["ponygirls-usage.ts", "Usage"],
  ["ponygirls-model-stats.ts", "Performance"],
  ["ponygirls-tools-explorer", "Tools"],
  ["ponygirls-model-picker.ts", "Model"],
  ["ponygirls-openai-fast.ts", "Fast mode"],
];
/** The entry of pi-search-hub, a package of its own. */
const SEARCH_HUB_TITLE = "Web search";

/** The packaged overview and every packaged extension that offers an entry, in one rpc session. */
async function startPackaged(t: TestContext, notified: [string, NotifyLevel][]): Promise<PiSession> {
  const root = process.env.PI_PONY_EXTENSIONS;
  assert.ok(root, "PI_PONY_EXTENSIONS must name the packaged extension tree; this test may not be skipped");
  const searchHub = process.env.PI_PONY_SEARCH_HUB;
  assert.ok(searchHub, "PI_PONY_SEARCH_HUB must name the packaged pi-search-hub extension; this test may not be skipped");
  // The Chronicle entry reads the local collector by running its program. A test runs no program of the host:
  // the one named here does not exist, which is the reading of a host without the collector.
  const collector = process.env.PONYGIRLS_CHRONICLE_COLLECTOR_BIN;
  process.env.PONYGIRLS_CHRONICLE_COLLECTOR_BIN = `${root}/no-chronicle-collector`;
  t.after(() => {
    if (collector === undefined) delete process.env.PONYGIRLS_CHRONICLE_COLLECTOR_BIN;
    else process.env.PONYGIRLS_CHRONICLE_COLLECTOR_BIN = collector;
  });
  return startPiSession(t, {
    extensions: [], extensionPaths: [`${root}/ponygirls-pony`, ...PACKAGED.map(([directory]) => `${root}/${directory}`), searchHub], promptTemplates: NO_TEMPLATES,
    ui: { mode: "rpc", notify: (message, level) => { notified.push([message, level]); } },
  });
}

// One session for what follows: loading the overview and its extensions takes several seconds, most of
// this file's time. The deadline bounds a hang; nothing here is a statement about speed.
//
// More than ten listeners on one channel of pi's bus: Node logs its listener-leak warning once here, which pi's
// command-line program would silence (see the README's limits).
test("the packaged overview in pi beside every packaged extension that offers an entry", { timeout: 60_000 }, async (t) => {
  const notified: [string, NotifyLevel][] = [];
  const s = await startPackaged(t, notified);
  const titles = [...PACKAGED.map(([, title]) => title), SEARCH_HUB_TITLE];
  const entries = collectPonyEntries<ExtensionContext>(s.pi.events);

  await t.test("the text answer lists what each of them reports", async () => {
    // What the extensions said while the session started is not the overview's answer. The command answers
    // within the prompt, before any timer of another extension can speak: one notification, and no reading
    // of a summary may add one.
    const before = notified.length;
    await s.session.prompt("/pony");
    assert.deepEqual(s.errors, []);
    const answers = notified.slice(before);
    assert.equal(answers.length, 1, JSON.stringify(answers));
    const lines = answers[0]![0].split("\n");
    assert.deepEqual(lines.map((line) => line.slice(0, line.indexOf(": "))).sort(), [...titles].sort());
    assert.deepEqual(lines.filter((line) => line.endsWith(`: ${FAILED_STATE}`)), [], "every entry reports in a fresh session");
  });

  await t.test("Context junkie reports the effective switches and the last discovery error without refreshing preferences", async () => {
    const entry = entries.find(candidate => candidate.id === "context-junkie");
    assert.ok(entry);
    assert.equal(entry.glyph, "🗑️");
    assert.ok(PONY_ORDER.archive < entry.order && entry.order < PONY_ORDER.codegraph);
    assert.deepEqual(entry.actions, [{ key: PONY_ENTER, label: "settings", command: "context-junkie" }]);
    const ctx = s.session.extensionRunner.createContext();
    const read = () => checkPonySummary(entry.summary(ctx));
    const on = (nested: "on" | "off") => ({ state: { text: "on", state: "ok" }, facts: [[{ label: "Main nested discovery", value: [{ text: nested }] }]] });
    const off = { state: { text: "off", state: "settled" }, facts: [] };
    assert.deepEqual(read(), off);
    await s.session.prompt("/context-junkie on");
    assert.deepEqual(read(), on("off"));
    const path = join(ctx.cwd, "context-junkie.json");
    writeFileSync(path, JSON.stringify({ version: 1, enabled: true, mainNested: true }));
    await s.session.prompt("/context-junkie off");
    assert.deepEqual(read(), off);
    await s.session.prompt("/context-junkie inherit");
    assert.deepEqual(read(), on("on"));
    writeFileSync(path, JSON.stringify({ version: 1, enabled: true, mainNested: "invalid" }));
    assert.deepEqual(read(), on("on"));
    await s.session.prompt("/context-junkie status");
    const paused = read();
    assert.deepEqual(paused.state, { text: "discovery paused", state: "error" });
    assert.match(paused.facts[0]![0]!.value[0]!.text, /Invalid Context junkie preference: mainNested/);
    writeFileSync(path, JSON.stringify({ version: 1, enabled: true, mainNested: false }));
    assert.deepEqual(read(), paused);
    await s.session.prompt("/context-junkie status");
    assert.deepEqual(read(), on("off"));
    assert.equal(s.requests, 0);
    assert.deepEqual(s.errors, []);
  });

  // The overview refuses an action whose command the session does not have: a command renamed in its extension
  // and not in its entry would make a dead key.
  await t.test("every action of every entry is a command of the session", () => {
    assert.deepEqual(entries.map((entry) => entry.title).sort(), [...titles].sort());
    const commands = new Set(s.pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
    const ctx = s.session.extensionRunner.createContext();
    // An entry's own actions, and those its summary carries for its present state.
    const offered = (entry: (typeof entries)[number]) => {
      const now = checkPonySummary(entry.summary(ctx)).actions;
      return now === undefined ? entry.actions : [...entry.actions, ...now];
    };
    const dead = entries.flatMap((entry) => offered(entry).filter((action) => !commands.has(action.command.split(" ")[0]!)).map((action) => `${entry.id}: /${action.command}`));
    assert.deepEqual(dead, []);
    assert.deepEqual(entries.filter((entry) => entry.actions.length === 0).map((entry) => entry.id), [], "an entry without an action offers nothing to open");
  });

  // The open pane reads every summary once a second. pi copies the journal on every getEntries() and the branch
  // on every getBranch(), and a long session holds tens of thousands of entries: a summary may read them after
  // the session changed, not at every reading.
  await t.test("a reading copies neither the journal nor the branch of a session that did not change", async (st) => {
    await s.session.prompt("a question, so that the session holds entries");
    const ctx = s.session.extensionRunner.createContext();
    const manager = s.session.sessionManager;
    const copies: string[] = [];
    let reading = "";
    const counted = { getEntries: manager.getEntries.bind(manager), getBranch: manager.getBranch.bind(manager) };
    manager.getEntries = () => { copies.push(`${reading}: getEntries`); return counted.getEntries(); };
    manager.getBranch = (...from: Parameters<typeof manager.getBranch>) => { copies.push(`${reading}: getBranch`); return counted.getBranch(...from); };
    st.after(() => { manager.getEntries = counted.getEntries; manager.getBranch = counted.getBranch; });
    const read = (): string[] => entries.map((entry) => { reading = entry.id; return checkPonySummary(entry.summary(ctx)).state.text; });

    // The first reading after the session grew may read what is new.
    const first = read();
    copies.length = 0;
    assert.deepEqual(read(), first);
    assert.deepEqual(copies, []);
  });
});

test("Enter opens Context junkie settings over the overview when Context junkie loads first", { timeout: 15_000 }, async (t) => {
  const root = process.env.PI_PONY_EXTENSIONS;
  assert.ok(root, "PI_PONY_EXTENSIONS must name the packaged extension tree");
  const screen = terminal(t);
  const notified: [string, NotifyLevel][] = [];
  const s = await startPiSession(t, {
    extensions: [], extensionPaths: [`${root}/ponygirls-context-junkie`, `${root}/ponygirls-pony`], promptTemplates: NO_TEMPLATES,
    ui: { mode: "tui", notify: (message, level) => { notified.push([message, level]); }, custom: screen.custom },
  });
  const running = s.session.prompt("/pony");
  const overview = await screen.next();
  assert.match(text(overview).join("\n"), /▌ 🗑️ Context junkie\s+off\b/);
  assert.doesNotMatch(text(overview).join("\n"), /Main nested discovery/);
  assert.match(text(overview).at(-1)!, /⏎ settings/);
  overview.handleInput(ENTER);
  const settings = await screen.next();
  assert.match(text(settings).join("\n"), /Context junkie enabled\s+inherit\s+off · default/);
  assert.match(text(settings).join("\n"), /Main — current context files/);
  settings.handleInput(ESC);
  assert.equal(screen.closed(), 1);
  assert.equal(s.requests, 0);
  const [entry] = collectPonyEntries<ExtensionContext>(s.pi.events);
  const ctx = s.session.extensionRunner.createContext();
  const file = join(ctx.cwd, "context-junkie.json");
  writeFileSync(file, JSON.stringify({ version: 1, enabled: true, mainNested: "invalid" }));
  await s.session.prompt("Notice the changed preference.");
  assert.deepEqual(entry!.summary(ctx).state, { text: "discovery paused", state: "error" });
  const before = notified.length;
  overview.handleInput(ENTER);
  await until(() => notified.length > before || s.errors.length !== 0);
  const refusal = notified[before];
  assert.ok(refusal, "the settings command must explain why it refused to open");
  assert.equal(refusal[1], "error");
  assert.match(refusal[0], /Cannot open Context junkie settings: .*context-junkie\.json.*mainNested/);
  writeFileSync(file, JSON.stringify({ version: 1, enabled: true, mainNested: false }));
  overview.handleInput(ENTER);
  const repaired = await screen.next();
  assert.match(text(repaired).join("\n"), /Main: auto-discover nested AGENTS\.md\s+inherit\s+off · global/);
  repaired.handleInput(ESC);
  overview.handleInput(ESC);
  await running;
  assert.equal(screen.closed(), 3);
  assert.equal(s.requests, 1, "neither settings action made a model request");
  await s.session.reload();
  assert.deepEqual(entry!.summary(s.session.extensionRunner.createContext()).state, { text: "off", state: "settled" });
  assert.deepEqual(s.errors, []);
});

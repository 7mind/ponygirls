/** Extension wiring: /goal opens the pane, its keys run the /goal subcommands; transcript renderers collapse and expand. */
import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { visibleWidth } from "@earendil-works/pi-tui";
import { PONY_ENTER, PONY_ORDER, collectPonyEntries } from "@ponygirls/pi-ui";
import type { GoalRecord } from "../src/goal.ts";
import type { GoalSource } from "../src/state.ts";
import { renderContinuation, renderKickoff } from "../src/prompts.ts";
import { eventBus, goalRefs } from "./fixtures.ts";

interface PaneLike {
  render(width: number): string[];
  handleInput(data: string): void;
}
interface Rendered {
  render(width: number): string[];
}
type MessageRenderer = (message: unknown, options: { expanded: boolean; outputPad: number }, theme: unknown) => Rendered | undefined;
type EntryRenderer = (entry: unknown, options: { expanded: boolean }, theme: unknown) => Rendered | undefined;
type Handler = (...args: never[]) => Promise<unknown>;
interface ToolRow { args: unknown; expanded: boolean; isPartial: boolean; isError: boolean }
interface ToolResultView { content: Array<{ type: string; text: string }>; details: undefined }
interface RegisteredTool {
  name: string;
  renderCall(args: unknown, theme: unknown, context: ToolRow): Rendered;
  renderResult(result: ToolResultView, options: { expanded: boolean; isPartial: boolean }, theme: unknown, context: ToolRow): Rendered;
}

const plainTheme = { fg: (_c: string, text: string) => text, bg: (_c: string, text: string) => text, bold: (text: string) => text };

async function settle(): Promise<void> {
  for (let i = 0; i < 5; i += 1) await new Promise((resolve) => setImmediate(resolve));
}

async function load(t: test.TestContext, events?: ReturnType<typeof eventBus>) {
  const bus = events ?? eventBus();
  const dir = mkdtempSync(join(tmpdir(), "goals-pane-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const sessionFile = join(dir, "session.jsonl");
  const commands = new Map<string, { description: string; handler: Handler }>();
  const tools = new Map<string, RegisteredTool>();
  const handlers = new Map<string, Handler>();
  const messageRenderers = new Map<string, MessageRenderer>();
  const entryRenderers = new Map<string, EntryRenderer>();
  const entries: Array<{ customType: string; data: Record<string, unknown> }> = [];
  const userMessages: string[] = [];
  const notices: string[] = [];
  const confirms: boolean[] = [];
  let badge: { handleMouse(event: { type: string; button: string }): unknown } | undefined;
  let opens = 0;
  let closes = 0;
  let pane: PaneLike | undefined;
  let closePane: (() => void) | undefined;
  const pi = {
    registerTool: (tool: RegisteredTool) => { tools.set(tool.name, tool); },
    registerCommand: (name: string, cmd: { description: string; handler: Handler }) => { commands.set(name, cmd); },
    registerMessageRenderer: (type: string, renderer: MessageRenderer) => { messageRenderers.set(type, renderer); },
    registerEntryRenderer: (type: string, renderer: EntryRenderer) => { entryRenderers.set(type, renderer); },
    on: (event: string, handler: Handler) => { handlers.set(event, handler); },
    getCommands: () => [],
    sendMessage: () => {},
    sendUserMessage: (content: string) => { userMessages.push(content); },
    appendEntry: (customType: string, data: Record<string, unknown>) => { entries.push({ customType, data }); },
    events: bus,
  };
  const mod = (await import("../index.ts")) as { default: (api: unknown) => void };
  mod.default(pi);
  const sessionManager = {
    getSessionId: () => "goals-pane-test",
    getSessionFile: () => sessionFile,
    getEntries: () => [] as never[],
  };
  const ui = {
    notify: (message: string) => { notices.push(message); },
    setWidget: (_key: string, factory: (() => typeof badge) | undefined) => { badge = factory?.(); },
    theme: plainTheme,
    confirm: async () => confirms.shift() ?? false,
    editor: async () => "edited objective",
    custom: (factory: (tui: unknown, theme: unknown, kb: unknown, done: () => void) => PaneLike) =>
      new Promise<void>((resolve) => {
        opens += 1;
        closePane = resolve;
        pane = factory({ requestRender: () => {} }, plainTheme, {}, () => { closes += 1; resolve(); });
      }),
  };
  const ctx = { sessionManager, ui, isIdle: () => true, hasPendingMessages: () => false, mode: "tui", hasUI: true, abort: () => {} };
  await handlers.get("session_start")!({ reason: "startup" } as never, ctx as never);
  const sidecar = `${sessionFile}.codex-goals.json`;
  const goal = (): GoalRecord | null => JSON.parse(readFileSync(sidecar, "utf8")).goal;
  return {
    ctx, commands, tools, messageRenderers, entryRenderers, entries, userMessages, notices, confirms, goal, bus, sidecar,
    pane: () => pane!,
    badge: () => badge!, opens: () => opens, closes: () => closes, handlers,
    closed: () => closePane === undefined,
  };
}

test("a listener registered before session startup observes changes before any prompt and expires on shutdown", async (t) => {
  const bus = eventBus();
  const snapshots: unknown[] = [];
  const sources: GoalSource[] = [];
  const discover = (rootSessionId: string) => bus.emit("ponygirls-codex-goals:state-v1", {
    rootSessionId,
    respond(source: GoalSource) {
      sources.push(source);
      source.subscribe(() => snapshots.push(source.read()));
    },
  });
  bus.on("ponygirls-codex-goals:state-v1:ready", data => discover((data as { rootSessionId: string }).rootSessionId));
  const f = await load(t, bus);
  const sessionId = f.ctx.sessionManager.getSessionId();
  discover("another-session");
  assert.equal(sources.length, 1);
  const source = sources[0]!;
  assert.deepEqual(source.read(), { kind: "cleared", sessionId, revision: 0 });
  const command = f.commands.get("goal")!;
  const run = (text: string) => command.handler(text as never, f.ctx as never);
  await run("first goal");
  const goalId = f.goal()!.id;
  await run("pause");
  await run("edit changed while paused");
  assert.deepEqual(snapshots, [
    { kind: "committed", sessionId, revision: 1, goalId, objective: "first goal", status: "active" },
    { kind: "committed", sessionId, revision: 2, goalId, objective: "first goal", status: "paused" },
    { kind: "committed", sessionId, revision: 3, goalId, objective: "changed while paused", status: "paused" },
  ]);
  assert.ok(Object.isFrozen(snapshots[0]));
  assert.deepEqual(f.userMessages, ["first goal"]);
  await run("clear");
  assert.deepEqual(snapshots.at(-1), { kind: "cleared", sessionId, revision: 4 });
  await f.handlers.get("session_shutdown")!({} as never, f.ctx as never);
  discover(sessionId);
  assert.equal(sources.length, 1);
  await f.handlers.get("session_start")!({ reason: "reload" } as never, f.ctx as never);
  assert.equal(sources.length, 2);
  assert.throws(() => source.read());
  assert.throws(() => source.subscribe(() => {}));
  await run("second goal");
  assert.equal(snapshots.length, 5);
  writeFileSync(f.sidecar, "{");
  assert.deepEqual(sources[1]!.read(), { kind: "unavailable", sessionId });
});

test("a new session start retires the previous goal source even without a shutdown callback", async (t) => {
  const f = await load(t);
  const sources: GoalSource[] = [];
  const discover = (rootSessionId: string) => f.bus.emit("ponygirls-codex-goals:state-v1", {
    rootSessionId, respond: (source: GoalSource) => sources.push(source),
  });
  const sessionId = f.ctx.sessionManager.getSessionId();
  discover(sessionId);
  assert.equal(sources.length, 1);
  await f.handlers.get("session_start")!({ reason: "reload" } as never, f.ctx as never);
  assert.throws(() => sources[0]!.read());
  discover(sessionId);
  assert.deepEqual(sources[1]!.read(), { kind: "cleared", sessionId, revision: 0 });
  const pending = f.handlers.get("session_start")!({ reason: "reload" } as never, f.ctx as never);
  await f.handlers.get("session_shutdown")!({} as never, f.ctx as never);
  await pending;
  discover(sessionId);
  assert.equal(sources.length, 2);
});

test("losing the session before a queued notification prevents delivery and further discovery", async (t) => {
  const f = await load(t);
  const sources: GoalSource[] = [];
  const rootSessionId = f.ctx.sessionManager.getSessionId();
  const discover = () => f.bus.emit("ponygirls-codex-goals:state-v1", {
    rootSessionId, respond: (source: GoalSource) => sources.push(source),
  });
  discover();
  let delivered = false;
  sources[0]!.subscribe(() => { delivered = true; });
  const pending = f.commands.get("goal")!.handler("a goal" as never, f.ctx as never);
  assert.equal(f.goal()!.objective, "a goal");
  f.ctx.sessionManager.getSessionId = () => "replacement";
  await pending;
  assert.equal(delivered, false);
  discover();
  assert.equal(sources.length, 1);
  assert.throws(() => sources[0]!.read());
});

test("a session first saved after startup offers its goal when the command creates the binding", async (t) => {
  const f = await load(t);
  const sessionId = "late-save";
  let file: string | undefined;
  const ctx = { ...f.ctx, sessionManager: { ...f.ctx.sessionManager, getSessionId: () => sessionId, getSessionFile: () => file } };
  const sources: GoalSource[] = [];
  const onReadySnapshots: unknown[] = [];
  f.bus.on("ponygirls-codex-goals:state-v1:ready", () => {
    f.bus.emit("ponygirls-codex-goals:state-v1", {
      rootSessionId: sessionId,
      respond: (source: GoalSource) => {
        sources.push(source);
        onReadySnapshots.push(source.read());
      },
    });
  });
  await f.handlers.get("session_start")!({ reason: "new" } as never, ctx as never);
  assert.equal(sources.length, 0);
  file = f.ctx.sessionManager.getSessionFile() + ".saved";
  await f.commands.get("goal")!.handler("saved session" as never, ctx as never);
  assert.equal(sources.length, 1);
  assert.deepEqual(onReadySnapshots, [{ kind: "cleared", sessionId, revision: 0 }]);
  assert.equal(sources[0]!.read().kind, "committed");

  // A non-mutating /goal show on a late-saved session also acquires the lock so read() is available immediately.
  const showSessionId = "late-save-show";
  let showFile: string | undefined;
  const showCtx = { ...f.ctx, hasUI: false, mode: "rpc", sessionManager: { ...f.ctx.sessionManager, getSessionId: () => showSessionId, getSessionFile: () => showFile } };
  const showSnapshots: unknown[] = [];
  f.bus.on("ponygirls-codex-goals:state-v1:ready", (data) => {
    if ((data as { rootSessionId: string }).rootSessionId !== showSessionId) return;
    f.bus.emit("ponygirls-codex-goals:state-v1", { rootSessionId: showSessionId, respond: (source: GoalSource) => showSnapshots.push(source.read()) });
  });
  await f.handlers.get("session_start")!({ reason: "new" } as never, showCtx as never);
  showFile = f.ctx.sessionManager.getSessionFile() + ".show";
  await f.commands.get("goal")!.handler("" as never, showCtx as never);
  assert.deepEqual(showSnapshots, [{ kind: "cleared", sessionId: showSessionId, revision: 0 }]);
});

test("a throwing goal discovery listener cannot break session start or /goal", async (t) => {
  const bus = eventBus();
  const logged = t.mock.method(console, "error", () => {});
  bus.on("ponygirls-codex-goals:state-v1:ready", () => { throw new Error("ready boom"); });
  const f = await load(t, bus);
  assert.equal(logged.mock.callCount(), 1);
  const sessionId = f.ctx.sessionManager.getSessionId();
  bus.emit("ponygirls-codex-goals:state-v1", { rootSessionId: sessionId, respond: () => { throw new Error("respond boom"); } });
  assert.equal(logged.mock.callCount(), 2);
  await f.commands.get("goal")!.handler("survives faulty consumer" as never, f.ctx as never);
  assert.equal(f.goal()!.objective, "survives faulty consumer");
});

test("pane keys pause, resume, edit, and clear through the /goal subcommands", async (t) => {
  const f = await load(t);
  const goal = f.commands.get("goal")!;
  await goal.handler("pane objective" as never, f.ctx as never);
  assert.equal(f.goal()!.status, "active");
  const shown = goal.handler("" as never, f.ctx as never);
  await settle();
  assert.match(f.pane().render(100)[0]!, /◎ active/);

  f.pane().handleInput("p");
  await settle();
  assert.equal(f.goal()!.status, "paused");
  const pause = f.entries.find((e) => e.customType === "codex-goal-notice" && e.data.event === "paused")!;
  assert.match(String(pause.data.text), /^Goal paused \(.+\)\.$/);
  assert.equal(typeof pause.data.revision, "number");
  assert.ok(!f.notices.includes("Goal paused."), "the TUI transcript notice is not repeated as a status line");
  assert.match(f.pane().render(100).join("\n"), /◉ paused[\s\S]*r resume/);

  f.pane().handleInput("r");
  await settle();
  assert.equal(f.goal()!.status, "active");
  assert.deepEqual(f.userMessages, ["pane objective", "pane objective"]);

  f.pane().handleInput("e");
  await settle();
  assert.equal(f.goal()!.objective, "edited objective");

  f.confirms.push(false);
  f.pane().handleInput("c");
  await settle();
  assert.equal(f.goal()!.status, "active", "declining the confirmation keeps the goal");
  f.confirms.push(true);
  f.pane().handleInput("c");
  await settle();
  assert.equal(f.goal(), null);
  assert.ok(f.entries.some((e) => e.customType === "codex-goal-notice" && e.data.text === "Goal cleared. Transcript entries retained."));
  assert.ok(!f.notices.includes("Goal cleared. Transcript entries retained."));
  assert.match(f.pane().render(100).join("\n"), /No goal\. \/goal <objective> sets one\./);

  f.pane().handleInput("\x1b");
  await shown;
});

test("/goal alone opens the pane and leaves the transcript alone; other modes get the status as before", async (t) => {
  const f = await load(t);
  const goal = f.commands.get("goal")!;
  assert.equal(goal.description, "Session goal: set, pause, resume, edit, clear");
  const shown = goal.handler("" as never, f.ctx as never);
  await settle();
  assert.equal(f.opens(), 1);
  assert.deepEqual(f.entries.map((e) => e.customType), [], "the pane already shows the status; no echo is appended");
  assert.deepEqual(f.notices, []);
  f.pane().handleInput("\x1b");
  await shown;

  await goal.handler("" as never, { ...f.ctx, mode: "rpc", hasUI: false } as never);
  assert.equal(f.opens(), 1);
  assert.deepEqual(f.notices, ["No current goal (rev 0)."]);
  assert.deepEqual(f.entries.map((e) => [e.customType, e.data.text]), [["codex-goal-notice", "No current goal (rev 0)."]]);
});

const kickoffGoal: GoalRecord = {
  id: "goal-1" as GoalRecord["id"],
  objective: "Improve the UX\nof every extension",
  status: "active",
  tokenBudget: null,
  tokensUsed: 0,
  timeUsedSeconds: 0,
  createdAt: "2026-10-30T20:46:48.973Z",
  updatedAt: "2026-10-30T20:46:48.973Z",
};

test("goal instructions collapse to one line and expand to pi's full default rendering", async (t) => {
  const f = await load(t);
  const render = f.messageRenderers.get("codex-goal-context")!;
  const { ids } = goalRefs("s");
  const kickoff = renderKickoff(ids, kickoffGoal, 1);
  const message = { role: "custom", customType: "codex-goal-context", content: kickoff, display: true, timestamp: 0 };
  const collapsed = render(message, { expanded: false, outputPad: 1 }, plainTheme)!.render(200);
  assert.equal(collapsed.length, 1);
  assert.match(collapsed[0]!, new RegExp(`^ ◎ goal · kickoff · active · “Improve the UX of every extension” · ${kickoff.split("\n").length} lines(?: ▸ \\S+)? *$`));
  assert.equal(visibleWidth(render(message, { expanded: false, outputPad: 1 }, plainTheme)!.render(30)[0]!), 30);
  assert.equal(render(message, { expanded: true, outputPad: 1 }, plainTheme), undefined, "expanded falls back to the full default text");

  const continuation = { ...message, content: renderContinuation(ids, { ...kickoffGoal, status: "active" }, 5, 3) };
  assert.match(render(continuation, { expanded: false, outputPad: 1 }, plainTheme)!.render(200)[0]!, /◎ goal · continuation 3 · active · \d+ lines/);
  const foreign = { ...message, content: "not a goal instruction" };
  assert.equal(render(foreign, { expanded: false, outputPad: 1 }, plainTheme), undefined);
});

test("commit entries draw nothing collapsed, a clear is one line, pause notices collapse; expanded they show today's text", async (t) => {
  const f = await load(t);
  const commit = f.entryRenderers.get("codex-goal-commit")!;
  const data = { sessionId: "s", goalId: "g", revision: 2 };
  assert.equal(commit({ type: "custom", customType: "codex-goal-commit", data }, { expanded: false }, plainTheme), undefined, "bookkeeping: no component, so pi adds no row");
  const tombstone = { sessionId: "s", goalId: null, revision: 9, tombstone: true };
  const cleared = commit({ type: "custom", customType: "codex-goal-commit", data: tombstone }, { expanded: false }, plainTheme)!;
  assert.deepEqual(cleared.render(80).map((line) => line.trimEnd()), [" 🎯 goal cleared"]);
  for (const width of [60, 80, 100, 120, 170]) assert.equal(visibleWidth(cleared.render(width)[0]!), width);
  assert.equal(commit({ type: "custom", customType: "codex-goal-commit", data }, { expanded: true }, plainTheme)!.render(200)[0]!.trimEnd(), `[codex-goal-commit] ${JSON.stringify(data)}`);
  assert.equal(commit({ type: "custom", customType: "codex-goal-commit", data: tombstone }, { expanded: true }, plainTheme)!.render(200)[0]!.trimEnd(), `[codex-goal-commit] ${JSON.stringify(tombstone)}`);

  const notice = f.entryRenderers.get("codex-goal-notice")!;
  const pause = { text: "Goal paused (g).", at: "2026-10-30T20:46:55.412Z", event: "paused", goalId: "g", revision: 474, timeUsedSeconds: 6 };
  const collapsed = notice({ type: "custom", customType: "codex-goal-notice", data: pause }, { expanded: false }, plainTheme)!.render(120);
  assert.deepEqual(collapsed.map((line) => line.trimEnd()), [" ◉ goal paused · 6s · /goal resume"]);
  assert.equal(notice({ type: "custom", customType: "codex-goal-notice", data: pause }, { expanded: true }, plainTheme)!.render(120)[0]!.trimEnd(), "Goal paused (g).");
  const legacy = { text: "Goal paused (g).", at: "2026-10-30T20:46:55.412Z" };
  assert.equal(notice({ type: "custom", customType: "codex-goal-notice", data: legacy }, { expanded: false }, plainTheme)!.render(120)[0]!.trimEnd(), "Goal paused (g).");

  // The tombstone commit before it already draws the one line for a clear.
  const clearedNotice = { text: "Goal cleared. Transcript entries retained.", at: "2026-10-30T20:47:00.000Z" };
  assert.equal(notice({ type: "custom", customType: "codex-goal-notice", data: clearedNotice }, { expanded: false }, plainTheme), undefined);
  assert.equal(notice({ type: "custom", customType: "codex-goal-notice", data: clearedNotice }, { expanded: true }, plainTheme)!.render(120)[0]!.trimEnd(), "Goal cleared. Transcript entries retained.");
});

test("/goal clear leaves a tombstone commit followed by its notice, so one of them draws the line", async (t) => {
  const f = await load(t);
  const goal = f.commands.get("goal")!;
  await goal.handler("objective to clear" as never, f.ctx as never);
  assert.equal(f.goal()!.status, "active");
  await goal.handler("clear" as never, f.ctx as never);
  const tail = f.entries.slice(-2);
  assert.deepEqual(tail.map((e) => e.customType), ["codex-goal-commit", "codex-goal-notice"]);
  assert.equal(tail[0]!.data.tombstone, true);
  assert.equal(tail[1]!.data.text, "Goal cleared. Transcript entries retained.");
  const drawn = [
    f.entryRenderers.get("codex-goal-commit")!({ type: "custom", customType: "codex-goal-commit", data: tail[0]!.data }, { expanded: false }, plainTheme),
    f.entryRenderers.get("codex-goal-notice")!({ type: "custom", customType: "codex-goal-notice", data: tail[1]!.data }, { expanded: false }, plainTheme),
  ].flatMap((component) => (component === undefined ? [] : component.render(80).map((line) => line.trimEnd())));
  assert.deepEqual(drawn, [" 🎯 goal cleared"]);
});

const toolText = (text: string): ToolResultView => ({ content: [{ type: "text", text }], details: undefined });

/** One tool row as pi composes it: the call component, then the result component once there is a result. */
function toolRow(tool: RegisteredTool, args: unknown, result: { text: string; isError: boolean } | null, expanded: boolean, width: number): string[] {
  const context: ToolRow = { args, expanded, isPartial: result === null, isError: result?.isError ?? false };
  const call = tool.renderCall(args, plainTheme, context).render(width);
  if (result === null) return call;
  return [...call, ...tool.renderResult(toolText(result.text), { expanded, isPartial: false }, plainTheme, context).render(width)].map((line) => line.trimEnd());
}

test("goal tool rows are one line collapsed; errors and the expanded form keep the full text", async (t) => {
  const f = await load(t);
  const get = f.tools.get("get_goal")!;
  const create = f.tools.get("create_goal")!;
  const update = f.tools.get("update_goal")!;
  const state = "Goal 3f2a9c1e-5b7d-4e80-a1c4-9d6e2f0b8a37: status active. Objective: Say the word ok, then immediately mark this goal complete with update_goal.. Used 0 tokens in 0.0s.";
  const done = "Goal 3f2a9c1e-5b7d-4e80-a1c4-9d6e2f0b8a37 is now complete. Report the successful result and final usage in your visible follow-up reply; it remains in the transcript.";
  const created = "Goal created (3f2a9c1e-5b7d-4e80-a1c4-9d6e2f0b8a37). Objective: Ship the release. Status: active.";

  assert.deepEqual(toolRow(get, {}, null, false, 120), ["get_goal"]);
  assert.deepEqual(toolRow(get, {}, { text: state, isError: false }, false, 120), ["get_goal → active · 0 tokens · 0s"]);
  assert.deepEqual(toolRow(get, {}, { text: "No current goal. State observations cannot declare completion.", isError: false }, false, 120), ["get_goal → no goal"]);
  assert.deepEqual(toolRow(update, { status: "complete" }, null, false, 120), ["update_goal complete"]);
  assert.deepEqual(toolRow(update, { status: "complete" }, { text: done, isError: false }, false, 120), ["update_goal complete"]);
  assert.deepEqual(toolRow(create, { objective: "Ship the release" }, { text: created, isError: false }, false, 120), ["create_goal → set · “Ship the release”"]);

  const rejected = "update_goal rejected: no current goal.";
  assert.deepEqual(toolRow(update, { status: "blocked" }, { text: rejected, isError: true }, false, 120), ["update_goal blocked", rejected]);

  assert.deepEqual(toolRow(get, {}, { text: state, isError: false }, true, 200), ["get_goal", state]);
  assert.deepEqual(toolRow(update, { status: "complete" }, { text: done, isError: false }, true, 200), ["update_goal", "  status: complete", done]);
  assert.deepEqual(toolRow(create, { objective: "Ship the release" }, { text: created, isError: false }, true, 200), ["create_goal", "  objective: Ship the release", created]);
});

// Behavioral-Active × Blackbox × Group: command and badge share one custom interaction.
test("goal badge toggles and closes command-opened panes, then ignores shutdown callbacks", async (t) => {
  const f = await load(t);
  const goal = f.commands.get("goal")!;
  await goal.handler("toggle objective" as never, f.ctx as never);
  const badge = f.badge();
  const click = () => badge.handleMouse({ type: "click", button: "left" });
  click(); click();
  assert.equal(f.opens(), 1);
  assert.equal(f.closes(), 1);
  await settle();
  const command = goal.handler("" as never, f.ctx as never);
  await settle();
  click();
  await command;
  assert.equal(f.opens(), 2);
  assert.equal(f.closes(), 2);
  click();
  await f.handlers.get("session_shutdown")!({} as never, f.ctx as never);
  click();
  assert.equal(f.opens(), 3);
  assert.equal(f.closes(), 3);
});

test("the /pony overview is offered one entry: the goal's state and facts, and the goal pane by this extension's command", async (t) => {
  const f = await load(t);
  const entries = collectPonyEntries<unknown>(f.bus);
  assert.deepEqual(entries.map(({ id, title, glyph, order, actions }) => ({ id, title, glyph, order, actions })), [{
    id: "goal", title: "Goal", glyph: "🎯", order: PONY_ORDER.goal, actions: [{ key: PONY_ENTER, label: "goal", command: "goal" }],
  }]);
  const entry = entries[0]!;
  for (const action of entry.actions) assert.ok(f.commands.has(action.command.split(" ")[0]!), `${action.command} is a registered command`);

  assert.deepEqual(entry.summary(f.ctx), {
    state: { text: "no goal", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "/goal <objective> sets one" }] }]],
  });
  const goal = f.commands.get("goal")!;
  await goal.handler("--tokens 2000000 -- overview objective" as never, f.ctx as never);
  assert.deepEqual(entry.summary(f.ctx), {
    state: { text: "active · 0% of 2M", state: "running" },
    facts: [[{ label: "Objective", value: [{ text: "overview objective" }] }, { label: "Budget", value: [{ text: "0 of 2M tokens" }] }]],
  });
  await goal.handler("pause" as never, f.ctx as never);
  assert.deepEqual(entry.summary(f.ctx).state, { text: "paused", state: "attention" });

  // A store that cannot be read is the entry's state, as in the pane; it does not read as "no goal".
  writeFileSync(f.sidecar, "{");
  assert.deepEqual(entry.summary(f.ctx), {
    state: { text: "unreadable", state: "error" },
    facts: [[{ label: "State", value: [{ text: "goal state unreadable", state: "error" }, { text: "Sidecar contains malformed JSON." }] }]],
  });

  // A session without a file holds no goal; a saved session the extension was not started in cannot be reported.
  const session = (id: string, file: string | undefined) => ({ ...f.ctx, sessionManager: { ...f.ctx.sessionManager, getSessionId: () => id, getSessionFile: () => file } });
  assert.deepEqual(entry.summary(session("unsaved", undefined)).state, { text: "no goal · session not saved", state: "settled" });
  assert.throws(() => entry.summary(session("elsewhere", "/sessions/elsewhere.jsonl")), /^Error: Goal is not initialized for this session$/);
});

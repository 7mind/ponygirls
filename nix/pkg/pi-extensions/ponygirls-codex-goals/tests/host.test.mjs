import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { collectPonyEntries } from "@ponygirls/pi-ui";
import { profileIds, sessionIds } from "../../model-ids.ts";
import { parseInstructionHeader } from "../src/prompts.ts";

const root = process.env.PI_GOALS_SDK_ROOT;
assert.ok(root, "Set PI_GOALS_SDK_ROOT to the installed pi-monorepo directory; real-host checks must not silently skip.");
const sdk = await import(pathToFileURL(join(root, "dist/index.js")));
const { createAssistantMessageEventStream } = await import(pathToFileURL(join(root, "node_modules/@earendil-works/pi-ai/dist/utils/event-stream.js")));
const { CustomMessageComponent } = await import(pathToFileURL(join(root, "dist/modes/interactive/components/custom-message.js")));
const { CustomEntryComponent } = await import(pathToFileURL(join(root, "dist/modes/interactive/components/custom-entry.js")));
const { ToolExecutionComponent } = await import(pathToFileURL(join(root, "dist/modes/interactive/components/tool-execution.js")));
const { initTheme } = await import(pathToFileURL(join(root, "dist/modes/interactive/theme/theme.js")));
const { visibleWidth } = await import(pathToFileURL(join(root, "node_modules/@earendil-works/pi-tui/dist/index.js")));
const { buildTranscript, loadTranscriptHost } = await import("./host-transcript.mjs");
const transcriptHost = await loadTranscriptHost(root);
const extensionPath = resolve(import.meta.dirname, "../index.ts");
const plain = (text) => text.replace(/\x1b\[[0-9;]*m/g, "");
const usage = { input: 2, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 3, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

async function fixture(t, replies, options = {}) {
  const dir = mkdtempSync(join(tmpdir(), "goals-host-"));
  const settingsManager = sdk.SettingsManager.inMemory({ compaction: { enabled: false, ...(options.compaction ?? {}) }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager,
    additionalExtensionPaths: [extensionPath], extensionFactories: options.beside ?? [], noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  let calls = 0;
  runtime.registerProvider("goals-fixture", { baseUrl: "http://fixture.invalid", apiKey: "fixture-only", api: "openai-completions",
    models: [{ id: "scripted", name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: options.contextWindow ?? 100000, maxTokens: 1000 }],
    streamSimple(model, context, streamOptions) {
      const stream = createAssistantMessageEventStream();
      const reply = replies[calls++];
      assert.ok(reply, `Unexpected model request #${calls}`);
      const finish = () => {
        const content = typeof reply === "string" ? [{ type: "text", text: reply }] : Array.isArray(reply) ? reply : reply.content;
        const stopReason = reply.stopReason ?? (content.some((p) => p.type === "toolCall") ? "toolUse" : "stop");
        const message = { role: "assistant", content, api: model.api, provider: model.provider, model: model.id,
          usage: { ...usage }, stopReason, timestamp: Date.now() };
        stream.push({ type: "start", partial: message });
        stream.push({ type: "done", reason: message.stopReason, message });
        stream.end();
      };
      if (reply.waitForAbort === true) {
        assert.ok(streamOptions.signal);
        streamOptions.signal.addEventListener("abort", finish, { once: true });
      } else queueMicrotask(finish);
      return stream;
    } });
  const manager = options.parent === undefined ? sdk.SessionManager.create(dir, dir) : sdk.SessionManager.forkFrom(options.parent, dir, dir);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime,
    model: runtime.getModel("goals-fixture", "scripted"), thinkingLevel: "off", settingsManager, resourceLoader: loader,
    sessionManager: manager, tools: ["create_goal", "get_goal", "update_goal"],
    sessionStartEvent: options.parent === undefined ? undefined : { type: "session_start", reason: "fork", previousSessionFile: options.parent } });
  const errors = [];
  await session.bindExtensions({ mode: "rpc", onError: (error) => errors.push(error) });
  session.setActiveToolsByName(["create_goal", "get_goal", "update_goal"]);
  assert.ok(session.getActiveToolNames().includes("update_goal"), JSON.stringify({ active: session.getActiveToolNames(), extensions: loader.getExtensions().extensions.map((e) => ({ path: e.path, tools: [...e.tools.keys()] })) }));
  t.after(async () => { await session.abort(); session.dispose(); rmSync(dir, { recursive: true, force: true }); });
  return { dir, session, manager, errors, loader, calls: () => calls,
    envelope: () => JSON.parse(readFileSync(`${manager.getSessionFile()}.codex-goals.json`, "utf8")) };
}

const complete = [{ type: "toolCall", id: "complete", name: "update_goal", arguments: { status: "complete" } }];

function observeGoal(states) {
  return pi => {
    pi.events.on("ponygirls-codex-goals:state-v1:ready", ({ rootSessionId }) => {
      pi.events.emit("ponygirls-codex-goals:state-v1", {
        rootSessionId, respond(source) {
          const record = () => states.push(source.read());
          record();
          source.subscribe(record);
        },
      });
    });
  };
}

test("host: direct SDK disposal revokes the goal source without session_shutdown", async (t) => {
  let source;
  const observer = pi => {
    pi.events.on("ponygirls-codex-goals:state-v1:ready", ({ rootSessionId }) => {
      pi.events.emit("ponygirls-codex-goals:state-v1", { rootSessionId, respond: value => { source = value; } });
    });
  };
  const f = await fixture(t, [], { beside: [observer] });
  assert.equal(source.read().sessionId, f.manager.getSessionId());
  f.session.dispose();
  assert.throws(() => source.read());
  assert.throws(() => source.subscribe(() => {}));
});

test("host: the model goal tool advertises only completion and blocking", async (t) => {
  const f = await fixture(t, []);
  const update = f.loader.getExtensions().extensions[0].tools.get("update_goal").definition;
  assert.deepEqual(update.parameters.properties.status.anyOf.map((status) => status.const), ["complete", "blocked"]);
});

test("host: even an explicit user request cannot authorize model-tool pause", async (t) => {
  const pause = [{ type: "toolCall", id: "pause", name: "update_goal", arguments: { status: "paused" } }];
  const f = await fixture(t, [pause, complete, "final report"]);
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("Please pause the recorded goal");
  const rejected = f.manager.getEntries().find((e) =>
    e.type === "message" && e.message.role === "toolResult" && e.message.toolCallId === "pause");
  assert.ok(rejected);
  assert.equal(rejected.message.isError, true);
  assert.equal(f.envelope().goal.status, "complete");
  assert.equal(f.calls(), 3);
  assert.deepEqual(f.errors, []);
});

test("host: slash kickoff and three executions keep full instructions and answers in JSONL/HTML/TUI", async (t) => {
  const f = await fixture(t, ["first progress", "second progress", complete, "final report"]);
  await f.session.prompt("/goal generic host objective");
  await f.session.waitForIdle();
  // Headless command creation persists; explicitly entering the next run is supported.
  if (f.calls() === 0) await f.session.prompt("Start the recorded goal");
  await f.session.waitForIdle();
  assert.equal(f.calls(), 4, JSON.stringify({ state: f.envelope(), errors: f.errors, results: f.manager.getEntries().filter((e) => e.type === "message" && e.message.role === "toolResult") }, null, 2));
  assert.equal(f.envelope().goal.status, "complete");
  assert.equal(f.envelope().goal.tokensUsed, 12);
  const entries = f.manager.getEntries();
  const instructions = entries.filter((e) => e.type === "custom_message" && e.customType === "codex-goal-context");
  // Behavioral-Active Blackbox-Group; regression: Pi 1.2 invokes
  // before_agent_start for dispatched custom turns too. Each execution must
  // carry exactly one instruction, never a second stale hook-injected copy.
  assert.equal(instructions.length, 3);
  const native = f.envelope().goal.id;
  const ids = profileIds(sdk.getAgentDir(), f.manager.getSessionId());
  const reference = parseInstructionHeader(instructions[0].content).goalId;
  assert.match(reference, /^\d+$/);
  assert.equal(ids.resolve("goal", reference), native);
  assert.equal(toolExchange(f, "complete").result.content[0].text.match(/\b(\d+)\b/)[1], reference);
  initTheme("dark");
  for (const e of instructions) {
    assert.equal(e.details.goalId, native);
    assert.equal(parseInstructionHeader(e.content).goalId, reference);
    assert.ok(!e.content.includes(native));
    if (e.details.dispatchId) assert.ok(!e.content.includes(e.details.dispatchId));
    assert.equal(e.display, true);
    assert.match(e.content, /generic host objective/);
    const rendered = new CustomMessageComponent({ role: "custom", ...e }).render(160).join("\n");
    assert.match(rendered, /generic host objective/);
  }
  // Collapsed by default with the extension's renderer; expanded is exactly
  // pi's default full rendering, so every instruction stays visible.
  const extension = f.loader.getExtensions().extensions[0];
  const instructionRenderer = extension.messageRenderers.get("codex-goal-context");
  for (const e of instructions) {
    const full = new CustomMessageComponent({ role: "custom", ...e }).render(160);
    const component = new CustomMessageComponent({ role: "custom", ...e }, instructionRenderer);
    const collapsed = component.render(160).filter((line) => line.trim() !== "");
    assert.equal(collapsed.length, 1);
    assert.match(plain(collapsed[0]), /◎ goal · (kickoff|continuation \d+) · active · /);
    component.setExpanded(true);
    assert.deepEqual(component.render(160), full);
  }
  const commits = entries.filter((e) => e.type === "custom" && e.customType === "codex-goal-commit");
  assert.ok(commits.length > 0);
  const commitRenderer = extension.entryRenderers.get("codex-goal-commit");
  for (const e of commits) {
    // A revision is bookkeeping: collapsed it has no component, so pi adds neither a line nor its spacer.
    const component = new CustomEntryComponent(e, commitRenderer);
    assert.equal(component.hasContent(), false);
    assert.deepEqual(component.render(160), []);
    component.setExpanded(true);
    assert.ok(component.render(160).join("\n").includes(`[codex-goal-commit] ${JSON.stringify(e.data)}`));
  }
  const raw = readFileSync(f.manager.getSessionFile(), "utf8");
  for (const e of instructions) assert.ok(raw.includes(JSON.stringify(e.content)));
  assert.match(raw, /final report/);
  const html = await f.session.exportToHtml(join(f.dir, "session.html"));
  const exported = readFileSync(html, "utf8");
  const encoded = exported.match(/<script id="session-data" type="application\/json">([A-Za-z0-9+/=]+)<\/script>/);
  assert.ok(encoded, "HTML export must contain embedded session data");
  const exportedData = Buffer.from(encoded[1], "base64").toString("utf8");
  for (const e of instructions) assert.ok(exportedData.includes(JSON.stringify(e.content)));
  assert.deepEqual(f.errors, []);
});

const isCommit = (entry) => entry.type === "custom" && entry.customType === "codex-goal-commit";
const drawn = (lines) => lines.filter((line) => line !== "");
const TRANSCRIPT_WIDTHS = [60, 80, 100, 120, 170];

/** A goal tool's row as pi draws it: the styled rows of the call and its result in pi's tool box. */
function toolRow(definition, call, result, expanded, width) {
  const component = new ToolExecutionComponent(call.name, call.id, call.arguments, {}, definition, { requestRender() {} }, "/");
  component.updateResult(result);
  component.setExpanded(expanded);
  return component.render(width);
}

function toolExchange(f, toolCallId) {
  const messages = f.manager.getEntries().filter((e) => e.type === "message").map((e) => e.message);
  const call = messages.flatMap((m) => (m.role === "assistant" ? m.content : [])).find((part) => part.type === "toolCall" && part.id === toolCallId);
  const result = messages.find((m) => m.role === "toolResult" && m.toolCallId === toolCallId);
  assert.ok(call && result, `tool exchange ${toolCallId}`);
  const definition = f.loader.getExtensions().extensions[0].tools.get(call.name).definition;
  return { call, result, definition, generic: { ...definition, renderCall: undefined, renderResult: undefined } };
}

test("host: the collapsed transcript has one line per goal event; revisions add no row", async (t) => {
  const objective = "Say the word ok, then immediately mark this goal complete with update_goal.";
  const f = await fixture(t, [
    [{ type: "toolCall", id: "get", name: "get_goal", arguments: {} }],
    [{ type: "text", text: "ok" }, { type: "toolCall", id: "done", name: "update_goal", arguments: { status: "complete" } }],
    "Complete.",
  ]);
  await f.session.prompt(`/goal ${objective}`);
  await f.session.prompt(objective);
  await f.session.waitForIdle();
  assert.equal(f.envelope().goal.status, "complete");
  const commits = f.manager.getEntries().filter(isCommit);
  assert.ok(commits.length >= 3, "create, complete and settled usage each commit a revision");

  const collapsed = buildTranscript(transcriptHost, f.session, false);
  const lines = collapsed.lines(120);
  assert.deepEqual(drawn(lines).map((line) => line.replace(/ · \d+ lines.*$/, " · N lines").replace(/\d+ tokens · \d+s$/, "N tokens · Ns")), [
    ` ${objective}`,
    ` ◎ goal · kickoff · active · “${objective}” · N lines`,
    " get_goal → active · N tokens · Ns",
    " ok",
    " update_goal complete",
    " Complete.",
  ]);
  // No line and no spacer: the rows are those of the same transcript without the commit entries.
  const withoutCommits = buildTranscript(transcriptHost, f.session, false, (entry) => !isCommit(entry));
  assert.deepEqual(lines, withoutCommits.lines(120));
  for (const width of TRANSCRIPT_WIDTHS) {
    const rows = collapsed.rows(width);
    for (const row of rows) assert.ok(visibleWidth(row) <= width, `row too wide at ${width}: ${plain(row)}`);
    const text = drawn(collapsed.lines(width));
    assert.equal(text.filter((line) => /^ get_goal → active · \d+ tokens · \d+s$/.test(line)).length, 1, `get_goal row at ${width}`);
    assert.equal(text.filter((line) => line === " update_goal complete").length, 1, `update_goal row at ${width}`);
    assert.equal(text.filter((line) => /goal rev|codex-goal-commit/.test(line)).length, 0);
  }

  // Built expanded, every persisted entry is drawn in full, as before.
  const expanded = buildTranscript(transcriptHost, f.session, true);
  const full = expanded.lines(400).join("\n");
  for (const e of commits) assert.ok(full.includes(`[codex-goal-commit] ${JSON.stringify(e.data)}`));
  assert.ok(full.includes("[codex-goal:kickoff "));
  // Collapsing takes the revisions' rows away again and expanding returns them. One spacer stays:
  // pi gave it to the user message, which was not the first row while the first revision was drawn.
  expanded.setExpanded(false);
  assert.deepEqual(expanded.lines(120), ["", ...lines]);
  expanded.setExpanded(true);
  assert.equal(expanded.lines(400).join("\n"), full);

  // The cost of drawing no row: pi leaves an entry without a component out of the transcript it
  // builds, so expanding afterwards cannot draw it. If this fails, pi retains such entries now and
  // the README's statement about commit metadata needs updating.
  collapsed.setExpanded(true);
  assert.ok(!collapsed.lines(400).join("\n").includes("[codex-goal-commit]"));
  assert.deepEqual(f.errors, []);
});

test("host: expanded goal tool rows are pi's generic rendering; a rejected call keeps its full text collapsed", async (t) => {
  const f = await fixture(t, [
    [{ type: "toolCall", id: "get", name: "get_goal", arguments: {} }],
    [{ type: "toolCall", id: "again", name: "create_goal", arguments: { objective: "a second\n\tgoal \x1b[31mred\x1b[0m", token_budget: 40000 } }],
    complete,
    "final report",
  ]);
  await f.session.prompt("/goal generic host objective");
  await f.session.prompt("Start the recorded goal");
  await f.session.waitForIdle();
  assert.equal(f.envelope().goal.status, "complete");
  initTheme("dark");
  for (const id of ["get", "again", "complete"]) {
    const { call, result, definition, generic } = toolExchange(f, id);
    for (const width of TRANSCRIPT_WIDTHS) {
      assert.deepEqual(toolRow(definition, call, result, true, width), toolRow(generic, call, result, true, width), `${call.name} expanded at ${width}`);
    }
  }
  // While a call runs there is no outcome yet: the row is the call alone.
  const running = new ToolExecutionComponent("update_goal", "running", { status: "complete" }, {}, toolExchange(f, "complete").definition, { requestRender() {} }, "/");
  assert.deepEqual(drawn(running.render(120).map((row) => plain(row).trim())), ["update_goal complete"]);
  const rejected = toolExchange(f, "again");
  assert.equal(rejected.result.isError, true);
  const text = rejected.result.content.map((part) => part.text).join("\n");
  assert.match(text, /^create_goal rejected: /);
  for (const width of TRANSCRIPT_WIDTHS) {
    const rows = toolRow(rejected.definition, rejected.call, rejected.result, false, width);
    for (const row of rows) assert.ok(visibleWidth(row) <= width);
    const [call, ...error] = drawn(rows.map((row) => plain(row).trim()));
    assert.equal(call, "create_goal cap 40k · “a second goal \\x1b[31mred\\x1b[0m”");
    assert.equal(error.join(" "), text, `the whole error at ${width}`);
  }
  assert.deepEqual(f.errors, []);
});

test("host: a clear is one transcript line; built expanded both of its entries show their text", async (t) => {
  const f = await fixture(t, []);
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("/goal clear");
  assert.equal(f.envelope().goal, null);
  const tombstone = f.manager.getEntries().filter(isCommit).at(-1);
  assert.equal(tombstone.data.tombstone, true);
  for (const width of TRANSCRIPT_WIDTHS) {
    assert.deepEqual(drawn(buildTranscript(transcriptHost, f.session, false).lines(width)), [" 🎯 goal cleared"]);
  }
  const full = buildTranscript(transcriptHost, f.session, true).lines(400).join("\n");
  assert.ok(full.includes(`[codex-goal-commit] ${JSON.stringify(tombstone.data)}`));
  assert.ok(full.includes("Goal cleared. Transcript entries retained."));
});

test("host: an overview extension loaded beside it collects the entry; its action is a command of the session", async (t) => {
  const seen = [];
  const overview = (pi) => {
    pi.registerCommand("overview", { description: "Collect the entries", handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
      for (const entry of collectPonyEntries(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter((action) => !commands.has(action.command.split(" ")[0])), summary: entry.summary(ctx) });
      }
    } });
  };
  const f = await fixture(t, [], { beside: [overview] });
  await f.session.prompt("/overview");
  assert.deepEqual(f.errors, []);
  assert.deepEqual(seen.map(({ id, unregistered }) => ({ id, unregistered })), [{ id: "goal", unregistered: [] }]);
  assert.deepEqual(seen[0].summary, { state: { text: "no goal", state: "settled" }, facts: [[{ label: "State", value: [{ text: "no goal" }, { text: "/goal <objective> sets one" }] }]] });
  await f.session.prompt("/goal generic objective");
  seen.length = 0; await f.session.prompt("/overview");
  assert.deepEqual(seen[0].summary, { state: { text: "active", state: "running" }, facts: [[{ label: "Objective", value: [{ text: "generic objective" }] }]] });
  await f.session.prompt("/goal pause");
  seen.length = 0; await f.session.prompt("/overview");
  assert.deepEqual(seen[0].summary.state, { text: "paused", state: "attention" });
  assert.deepEqual(f.errors, []);
});

test("host: lifecycle notices render their actual text", async (t) => {
  const f = await fixture(t, []);
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("/goal pause");
  assert.equal(f.envelope().goal.status, "paused");
  assert.equal(f.calls(), 0);
  const notice = f.manager.getEntries().find((e) => e.type === "custom" && e.customType === "codex-goal-notice" && e.data.text.includes("paused"));
  assert.ok(notice);
  initTheme("dark");
  const renderer = f.loader.getExtensions().extensions[0].entryRenderers.get("codex-goal-notice");
  const component = new CustomEntryComponent(notice, renderer);
  assert.match(plain(component.render(100).join("\n")), new RegExp(`◉ goal paused · .* · /goal resume`));
  component.setExpanded(true);
  assert.match(component.render(100).join("\n"), new RegExp(`Goal paused \\(${notice.data.goalId}\\)\\.`));
});

test("host: an unresolved active dispatch can recover with /goal resume", async (t) => {
  const f = await fixture(t, []);
  await f.session.prompt("/goal generic objective");
  const path = `${f.manager.getSessionFile()}.codex-goals.json`;
  const env = f.envelope();
  env.dispatch = { dispatchId: "interrupted", sessionId: env.sessionId, goalId: env.goal.id,
    revision: env.revision, phase: "admitted", admittedAt: new Date().toISOString() };
  writeFileSync(path, JSON.stringify(env));
  await f.session.reload();
  await f.session.prompt("/goal resume");
  assert.equal(f.envelope().dispatch, null);
  assert.equal(f.envelope().goal.status, "active");
});

test("host: interrupted-dispatch recovery reconciles persisted usage before resetting the baseline", async (t) => {
  const f = await fixture(t, []);
  await f.session.prompt("/goal --tokens 3 -- generic objective");
  const env = f.envelope();
  const dispatch = { dispatchId: "interrupted", sessionId: env.sessionId, goalId: env.goal.id, revision: env.revision, purpose: "continuation", phase: "running", admittedAt: new Date().toISOString() };
  writeFileSync(`${f.manager.getSessionFile()}.codex-goals.json`, JSON.stringify({ ...env, dispatch }));
  f.manager.appendMessage({ role: "assistant", content: [{ type: "text", text: "persisted work before interruption" }],
    api: "openai-completions", provider: "goals-fixture", model: "scripted", usage: { ...usage }, stopReason: "stop", timestamp: Date.now() });
  await f.session.reload();
  await f.session.prompt("/goal resume --tokens 6");
  assert.equal(f.envelope().goal.tokensUsed, 3);
  assert.equal(f.envelope().goal.status, "active");
  assert.equal(f.envelope().goal.tokenBudget, 6);
  assert.equal(f.envelope().dispatch, null);
  assert.equal(f.calls(), 0);
});

test("host: a model-created goal excludes history and the response that requested its creation", async (t) => {
  const create = [{ type: "toolCall", id: "create", name: "create_goal", arguments: { objective: "generic objective" } }];
  const states = [];
  const f = await fixture(t, ["unrelated history", create, complete, "final report"], { beside: [observeGoal(states)] });
  await f.session.prompt("Unrelated question");
  await f.session.prompt("Explicitly create a goal now");
  assert.deepEqual(states.slice(1).map(s => [s.goalId, s.status]), [[f.envelope().goal.id, "active"], [f.envelope().goal.id, "complete"]]);
  assert.equal(f.envelope().goal.status, "complete");
  assert.equal(f.envelope().goal.tokensUsed, 6);
});

test("host: a paused goal does not charge an unrelated user run", async (t) => {
  const f = await fixture(t, ["unrelated reply"]);
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("/goal pause");
  await f.session.prompt("Unrelated question while paused");
  assert.equal(f.envelope().goal.tokensUsed, 0);
});

test("host: stale delivered dispatch is logged and aborted before a model request", async (t) => {
  const f = await fixture(t, ["must not run"]);
  await f.session.prompt("/goal generic objective");
  const old = f.envelope();
  await f.session.prompt("/goal clear");
  await f.session.sendCustomMessage({ customType: "codex-goal-context", content: "stale attempted instruction", display: true,
    details: { schemaVersion: 1, sessionId: old.sessionId, goalId: old.goal.id, revision: old.revision, purpose: "continuation", dispatchId: "stale" } }, { triggerTurn: true });
  await f.session.waitForIdle();
  assert.equal(f.calls(), 0);
  assert.equal(f.envelope().goal, null);
  assert.ok(f.manager.getEntries().some((e) => e.type === "custom_message" && e.content === "stale attempted instruction"));
  const cancellation = f.manager.getEntries().find((e) => e.type === "custom" && e.customType === "codex-goal-notice" && e.data.dispatchId === "stale");
  assert.ok(cancellation);
  assert.equal(cancellation.data.revision, old.revision);
  assert.equal(cancellation.data.goalId, old.goal.id);
  const ids = profileIds(sdk.getAgentDir(), old.sessionId);
  const { text } = cancellation.data;
  assert.equal(ids.resolve("goal", text.match(/goal=(\d+)/)[1]), old.goal.id);
  assert.equal(ids.resolve("dispatch", text.match(/dispatch=(\d+)/)[1]), "stale");
  assert.equal(sessionIds(sdk.getAgentDir()).resolve(text.match(/#\d+/)[0]), old.sessionId);
  assert.ok(!text.includes(old.goal.id) && !text.includes(old.sessionId));
});

test("host: storage failure aborts a delivered goal instruction before model work", async (t) => {
  const f = await fixture(t, ["must not run"]);
  await f.session.prompt("/goal generic objective");
  const old = f.envelope();
  unlinkSync(`${f.manager.getSessionFile()}.codex-goals.json`);
  await f.session.sendCustomMessage({ customType: "codex-goal-context", content: "instruction with unavailable state", display: true,
    details: { sessionId: old.sessionId, goalId: old.goal.id, revision: old.revision, purpose: "continuation", dispatchId: "missing-state" } }, { triggerTurn: true });
  await f.session.waitForIdle();
  assert.equal(f.calls(), 0);
  assert.ok(f.errors.some((e) => /sidecar|storage/i.test(e.error)));
});

test("host: an actual user abort pauses and retains reported usage", { timeout: 5_000 }, async (t) => {
  const f = await fixture(t, [{ content: [], stopReason: "aborted", waitForAbort: true }]);
  await f.session.prompt("/goal generic objective");
  const run = f.session.prompt("Start the goal");
  while (f.calls() === 0) await new Promise((resolve) => setImmediate(resolve));
  await f.session.abort();
  await run;
  assert.equal(f.envelope().goal.status, "paused");
  assert.equal(f.envelope().goal.tokensUsed, 3);
  assert.equal(f.calls(), 1);
});

test("host: only three empty automatic executions block, not the preceding user execution", async (t) => {
  const states = [];
  const f = await fixture(t, [[], [], [], []], { beside: [observeGoal(states)] });
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("Start the goal");
  assert.equal(f.calls(), 4);
  assert.equal(f.envelope().goal.status, "blocked");
  assert.deepEqual(states.slice(1).map(s => s.status), ["active", "blocked"]);
});

test("host: a provider's aborted stop reason alone is not a user pause", async (t) => {
  const f = await fixture(t, [{ content: [], stopReason: "aborted" }]);
  await f.session.prompt("/goal generic objective");
  await f.session.prompt("Start the goal");
  assert.equal(f.envelope().goal.status, "blocked");
});

test("host: a fresh extension runtime inherits the fork parent's settled sidecar", { timeout: 5_000 }, async (t) => {
  const parent = await fixture(t, [{ content: [], stopReason: "aborted", waitForAbort: true }]);
  await parent.session.prompt("/goal generic objective");
  const run = parent.session.prompt("Start the goal");
  while (parent.calls() === 0) await new Promise((resolve) => setImmediate(resolve));
  await parent.session.prompt("/goal pause");
  await run;
  assert.equal(parent.envelope().goal.status, "paused");
  assert.equal(parent.calls(), 1);
  const original = parent.envelope();
  assert.equal(original.goal.tokensUsed, 3);
  const get = [{ type: "toolCall", id: "child-get", name: "get_goal", arguments: {} }];
  const child = await fixture(t, [get, "read only"], { parent: parent.manager.getSessionFile() });
  assert.notEqual(child.manager.getSessionId(), parent.manager.getSessionId());
  assert.deepEqual({ ...child.envelope().goal, updatedAt: original.goal.updatedAt }, original.goal);
  assert.equal(child.envelope().dispatch, null);
  const header = parent.manager.getEntries().find((e) => e.type === "custom_message" && e.customType === "codex-goal-context");
  const parentRef = parseInstructionHeader(header.content).goalId;
  await child.session.prompt("Read the goal");
  const childRef = toolExchange(child, "child-get").result.content[0].text.match(/\b(\d+)\b/)[1];
  assert.notEqual(childRef, parentRef);
  const childIds = profileIds(sdk.getAgentDir(), child.manager.getSessionId());
  assert.equal(childIds.resolve("goal", childRef), original.goal.id);
  assert.throws(() => childIds.resolve("goal", parentRef), { code: "NOT_FOUND" });
  await child.session.prompt("/goal clear");
  assert.deepEqual(parent.envelope().goal, original.goal);
});

test("host: final-report usage preserves verified completion after an exhausted budget", async (t) => {
  const f = await fixture(t, [complete, "final report"]);
  await f.session.prompt("/goal --tokens 3 -- generic objective");
  await f.session.prompt("Start the goal");
  assert.equal(f.envelope().goal.status, "complete");
  assert.equal(f.envelope().goal.tokensUsed, 6);
  assert.equal(f.calls(), 2);
});

test("host: reload reconciles an interrupted user run before admitting budgeted work", async (t) => {
  const states = [];
  const f = await fixture(t, ["must not run"], { beside: [observeGoal(states)] });
  await f.session.prompt("/goal --tokens 3 -- generic objective");
  f.manager.appendMessage({ role: "assistant", content: [{ type: "text", text: "persisted user-run work" }],
    api: "openai-completions", provider: "goals-fixture", model: "scripted", usage: { ...usage }, stopReason: "stop", timestamp: Date.now() });
  await f.session.reload();
  await f.session.waitForIdle();
  assert.equal(f.calls(), 0);
  assert.equal(f.envelope().goal.tokensUsed, 3);
  assert.equal(f.envelope().goal.status, "budget_limited");
  assert.deepEqual(states.slice(1).map(s => s.status), ["active", "budget_limited"]);
});

test("host: reloading settled active state admits work without another user prompt", async (t) => {
  const f = await fixture(t, [complete, "final report"]);
  await f.session.prompt("/goal generic objective");
  await f.session.reload();
  await f.session.waitForIdle();
  assert.equal(f.calls(), 2);
  assert.equal(f.envelope().goal.status, "complete");
});

test("host: manual compaction while idle resyncs visibly and goal work continues", async (t) => {
  // Manual compact() while idle aborts nothing, so the run is race-free:
  // settle, summarize, resync, then later prompts continue the goal.
  // small keepRecentTokens gives prepareCompaction something to summarize;
  // enabled:false keeps automatic compaction out of the reply budget.
  // In this programmatic binding hasUI is false, so /goal persists without
  // queuing a kickoff turn (calls stays 1 until the explicit Start prompt).
  const f = await fixture(t,
    ["unrelated one", "unrelated two", "compact summary", "continued work", complete, "final report"],
    { compaction: { enabled: false, keepRecentTokens: 50 } });
  // Two padded exchanges: prepareCompaction only summarizes complete turns
  // before the cut, so one exchange can never compact deterministically.
  await f.session.prompt("Unrelated one " + "lorem ipsum ".repeat(1500));
  await f.session.waitForIdle();
  await f.session.prompt("Unrelated two " + "lorem ipsum ".repeat(1500));
  await f.session.waitForIdle();
  await f.session.prompt("/goal generic host objective");
  assert.equal(f.calls(), 2);
  assert.equal(f.envelope().goal.status, "active");
  await f.session.compact();
  await f.session.waitForIdle();
  assert.equal(f.calls(), 3);
  const resyncs = f.manager.getEntries().filter((e) =>
    e.type === "custom_message" && e.customType === "codex-goal-context" && e.details?.purpose === "resync");
  assert.equal(resyncs.length, 1);
  initTheme("dark");
  for (const e of resyncs) {
    assert.equal(e.display, true);
    assert.match(e.content, /generic host objective/);
    const rendered = new CustomMessageComponent({ role: "custom", ...e }).render(160).join("\n");
    assert.match(rendered, /generic host objective/);
  }
  const raw = readFileSync(f.manager.getSessionFile(), "utf8");
  for (const e of resyncs) assert.ok(raw.includes(JSON.stringify(e.content)));
  assert.equal(f.envelope().goal.status, "active");
  await f.session.prompt("Start the recorded goal");
  await f.session.waitForIdle();
  assert.equal(f.calls(), 6);
  assert.equal(f.envelope().goal.status, "complete");
  assert.equal(f.envelope().goal.tokensUsed, 9);
  const html = await f.session.exportToHtml(join(f.dir, "session.html"));
  const exported = readFileSync(html, "utf8");
  const encoded = exported.match(/<script id="session-data" type="application\/json">([A-Za-z0-9+/=]+)<\/script>/);
  assert.ok(encoded, "HTML export must contain embedded session data");
  const exportedData = Buffer.from(encoded[1], "base64").toString("utf8");
  for (const e of resyncs) assert.ok(exportedData.includes(JSON.stringify(e.content)));
  assert.deepEqual(f.errors, []);
});

test("host: compacting while paused notifies instead of resyncing", async (t) => {
  // No turn is ever queued here (/goal and /goal pause queue nothing in
  // this binding), so the flow is fully sequential: pause, compact, notice.
  const f = await fixture(t, ["unrelated one", "unrelated two", "compact summary"],
    { compaction: { enabled: false, keepRecentTokens: 50 } });
  await f.session.prompt("Unrelated one " + "lorem ipsum ".repeat(1500));
  await f.session.waitForIdle();
  await f.session.prompt("Unrelated two " + "lorem ipsum ".repeat(1500));
  await f.session.waitForIdle();
  await f.session.prompt("/goal generic host objective");
  assert.equal(f.calls(), 2);
  await f.session.prompt("/goal pause");
  await f.session.waitForIdle();
  assert.equal(f.calls(), 2);
  assert.equal(f.envelope().goal.status, "paused");
  await f.session.compact();
  await f.session.waitForIdle();
  assert.equal(f.calls(), 3);
  const resyncs = f.manager.getEntries().filter((e) =>
    e.type === "custom_message" && e.customType === "codex-goal-context" && e.details?.purpose === "resync");
  assert.equal(resyncs.length, 0);
  const notice = f.manager.getEntries().find((e) =>
    e.type === "custom" && e.customType === "codex-goal-notice" && e.data.text.includes("compacted"));
  assert.ok(notice, "compacting while paused must leave a resume hint");
  initTheme("dark");
  const renderer = f.loader.getExtensions().extensions[0].entryRenderers.get("codex-goal-notice");
  const rendered = new CustomEntryComponent(notice, renderer).render(100).join("\n");
  assert.match(rendered, /resume/);
  assert.equal(f.envelope().goal.status, "paused");
  assert.deepEqual(f.errors, []);
});

// The extension in a real Pi session: Pi's loader, runner, session file and compaction, with a
// scripted provider in place of a model. No request leaves the process.
import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, rmSync, writeFileSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import * as sdk from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream } from "@earendil-works/pi-ai";
import { PLAIN_THEME, collectPonyEntries } from "@ponygirls/pi-ui";
import { BADGE_KEY, registerCompaction } from "../index.ts";
import { ATTEMPT_TYPE, readAttemptRecord } from "../src/records.ts";
import { FileDefaultsStore, FileOverrideStore } from "../src/stores.ts";

const CONTEXT_WINDOW = 100000;
/** What the scripted model reports as context size until a summary is in its context: below the threshold of Pi's default reserve (100000 − 16384), above 40% of the window. */
const CONTEXT_TOKENS = 50000;
const COMPACTED_TOKENS = 1000;
/** Keeps the last turn whole (a question of 9 estimated tokens and its answer), so that a compaction is one summary request. */
const KEEP_RECENT_TOKENS = 5;
const SUMMARY_TEXT = "## Goal\nSUMMARY-BODY-MARKER";
const USER_TEXT = "CONVERSATION-MARKER";
const extensionPath = resolve(import.meta.dirname, "../index.ts");

function reported(input, output) {
  return { input, output, cacheRead: 0, cacheWrite: 0, totalTokens: input + output, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0.25 } };
}

async function fixture(t, { earlier = [], later = [], byPath = false, compaction = {} } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "compaction-host-"));
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  let now = Date.UTC(2026, 11, 3, 12, 0, 0);
  const stores = {
    global: new FileOverrideStore(join(dir, "compaction.json"), "compaction settings"),
    projects: (path) => new FileOverrideStore(path, "project compaction settings"),
    defaults: new FileDefaultsStore(join(dir, "compaction-defaults.json")),
  };
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: true, keepRecentTokens: KEEP_RECENT_TOKENS, ...compaction }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager: settings,
    ...(byPath ? { additionalExtensionPaths: [extensionPath] } : { extensionFactories: [...earlier, (pi) => registerCompaction(pi, { stores, clock: () => now, timeZone: "UTC", home: dir }), ...later] }),
    noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  /** Outcome of each summary request in turn: "stop", "length", "error", or "hang" until aborted. */
  const summaries = [];
  const summaryRequests = [];
  /**
   * Requests for a turn-prefix summary, answered without a script. Pi issues one when the cut falls
   * inside a turn, and also when it falls on a turn start that follows an entry without messages.
   */
  let prefixRequests = 0;
  /** What the model answers to each turn in order: "overflow" is a context overflow error; when empty, a plain answer. */
  const turnScript = [];
  /** How long the scripted model takes over a summary, on the extension's clock. */
  const timing = { summaryMs: 0 };
  let turns = 0;
  runtime.registerProvider("compaction-fixture", { api: "openai-completions", apiKey: "fixture-only", baseUrl: "http://fixture.invalid",
    models: [{ id: "scripted", name: "Scripted", reasoning: true, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: CONTEXT_WINDOW, maxTokens: 8000 }],
    streamSimple(model, context, options) {
      const stream = createAssistantMessageEventStream();
      const message = (text, stopReason, usage) => ({ role: "assistant", content: [{ type: "text", text }], api: model.api, provider: model.provider, model: model.id, usage, stopReason, timestamp: Date.now() });
      if (!JSON.stringify(context).includes("context summarization assistant")) {
        turns += 1;
        const overflow = turnScript.shift() === "overflow";
        const compacted = JSON.stringify(context.messages).includes(SUMMARY_TEXT.slice(-19));
        const turn = turns;
        const answer = () => {
          if (overflow) {
            const refusal = { ...message("", "error", reported(0, 0)), errorMessage: "prompt is too long: 213462 tokens > 100000 maximum" };
            stream.push({ type: "error", reason: "error", error: refusal });
          } else {
            const reply = message(`answer ${turn}`, "stop", reported(compacted ? COMPACTED_TOKENS : CONTEXT_TOKENS, 0));
            stream.push({ type: "start", partial: reply }); stream.push({ type: "done", reason: "stop", message: reply });
          }
          stream.end();
        };
        // A model's answer is later than the compaction it follows. Pi compares the two times in whole
        // milliseconds and takes an answer of the same millisecond for one made before the compaction;
        // a scripted answer is that fast, so it waits for the clock to pass the newest compaction entry.
        const compactedAt = Math.max(0, ...manager.getEntries().filter((entry) => entry.type === "compaction").map((entry) => Date.parse(entry.timestamp)));
        const whenLater = () => { if (Date.now() > compactedAt) answer(); else setImmediate(whenLater); };
        queueMicrotask(whenLater);
        return stream;
      }
      const prompt = JSON.stringify(context.messages);
      const prefix = prompt.includes("earlier context from an ongoing conversation");
      if (prefix) prefixRequests += 1;
      const outcome = prefix ? "stop" : summaries.shift();
      assert.notEqual(outcome, undefined, "no unexpected summary request");
      if (!prefix) summaryRequests.push({ prompt, reasoning: options.reasoning });
      now += timing.summaryMs;
      const finish = () => {
        if (outcome === "stop") { const reply = message(SUMMARY_TEXT, "stop", reported(900, 100)); stream.push({ type: "done", reason: "stop", message: reply }); }
        else if (outcome === "length") { const reply = message("partial", "length", reported(900, 8000)); stream.push({ type: "done", reason: "length", message: reply }); }
        else { const reply = { ...message("", outcome === "hang" ? "aborted" : "error", reported(900, 0)), errorMessage: outcome === "hang" ? "aborted" : "400 invalid request" };
          stream.push({ type: "error", reason: reply.stopReason, error: reply }); }
        stream.end();
      };
      if (outcome === "hang") options.signal.addEventListener("abort", finish, { once: true }); else queueMicrotask(finish);
      return stream;
    } });
  const manager = sdk.SessionManager.create(dir, dir);
  const { session } = await sdk.createAgentSession({ cwd: dir, agentDir: dir, modelRuntime: runtime, model: runtime.getModel("compaction-fixture", "scripted"),
    thinkingLevel: "high", settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: [] });
  const errors = []; const widgets = []; const notifications = [];
  const noop = () => {};
  const uiContext = { select: async () => undefined, confirm: async () => false, input: async () => undefined, notify: (message, level) => notifications.push({ message, level }),
    onTerminalInput: () => noop, setStatus: noop, setWorkingMessage: noop, setWorkingVisible: noop, setWorkingIndicator: noop, setHiddenThinkingLabel: noop,
    setWidget: (key, content) => { if (key === BADGE_KEY) widgets.push(content); }, setFooter: noop, setFooterOptions: noop, setHeader: noop, setTitle: noop,
    custom: async () => undefined, pasteToEditor: noop, setEditorText: noop, getEditorText: () => "", editor: async () => undefined, addAutocompleteProvider: noop,
    setEditorComponent: noop, getEditorComponent: () => undefined, theme: PLAIN_THEME, getAllThemes: () => [], getTheme: () => undefined,
    setTheme: () => ({ success: false, error: "fixture" }), getToolsExpanded: () => false, setToolsExpanded: noop };
  await session.bindExtensions({ uiContext, mode: "rpc", onError: (error) => errors.push(error) });
  t.after(async () => {
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true, force: true });
  });
  const records = () => manager.getBranch().filter((entry) => entry.type === "custom" && entry.customType === ATTEMPT_TYPE).map((entry) => entry.data);
  const badge = () => { const last = widgets.at(-1); return last === undefined ? null : last(null, PLAIN_THEME).render(80)[0]; };
  const status = async () => { await session.prompt("/compaction"); return notifications.at(-1).message; };
  return { dir, session, manager, stores, summaries, summaryRequests, turnScript, timing, prefixRequests: () => prefixRequests, errors, widgets, notifications, records, badge, status, turns: () => turns, advance: (ms) => { now += ms; }, now: () => now };
}

/** Two finished turns: enough history that a compaction has something to summarise. */
async function seed(f) {
  await f.session.prompt(`${USER_TEXT} first question`);
  await f.session.prompt(`${USER_TEXT} second question`);
}

test("real Pi: a session value changes the threshold decision and the size limit of the summary request", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  assert.equal(f.summaryRequests.length, 0, "50000 of 100000 tokens is below the threshold of settings.json");
  assert.deepEqual(f.records(), []);
  assert.match(await f.status(), /^Compact at: 83\.6k tokens \(window − 16\.4k\) · default$/m);

  await f.session.prompt("/compaction at 40%");
  await f.session.prompt("/compaction limit 500");
  assert.equal(f.turns(), 2, "commands make no model request");
  f.summaries.push("stop");
  await f.session.prompt(`${USER_TEXT} third question`);

  assert.equal(f.summaryRequests.length, 1, "50000 tokens exceed 40% of the window");
  assert.match(f.summaryRequests[0].prompt, /may use up to 2000 characters/, "500 tokens of 4 characters in the summary request");
  const compactions = f.manager.getBranch().filter((entry) => entry.type === "compaction");
  assert.equal(compactions.length, 1);
  assert.ok(compactions[0].summary.startsWith(SUMMARY_TEXT));
  const records = f.records();
  assert.equal(records.length, 1, "a success leaves exactly one record");
  const [record] = records;
  assert.notEqual(readAttemptRecord(record), null);
  assert.deepEqual([record.trigger, record.outcome, record.lengthRetries, record.compactionEntryId, record.fromExtension], ["threshold", "ok", 0, compactions[0].id, false]);
  assert.deepEqual(record.settings, { reserveTokens: 60000, keepRecentTokens: KEEP_RECENT_TOKENS, summaryTokens: 500, thinkingLevel: null });
  assert.deepEqual([record.splitTurn, f.prefixRequests()], [false, 0], "one request made this summary");
  assert.deepEqual(record.model, { provider: "compaction-fixture", id: "scripted", contextWindow: CONTEXT_WINDOW, maxTokens: 8000 });
  assert.equal(record.thinkingLevel, "high", "the session's level");
  assert.deepEqual(record.usage, { input: 900, output: 100, cacheRead: 0, cacheWrite: 0, reasoning: null, cost: 0.25 });
  assert.equal(record.summary.modelChars + record.summary.listChars, compactions[0].summary.length);
  assert.equal(record.startedAt, f.now());
  // The records hold no summary text and nothing of the conversation.
  const stored = JSON.stringify(f.manager.getEntries().filter((entry) => entry.type === "custom"));
  assert.equal(stored.includes("SUMMARY-BODY-MARKER"), false);
  assert.equal(stored.includes(USER_TEXT), false);
  assert.match(await f.status(), /^Summary limit: 500 tokens \(2k characters\) · session override$/m);
  assert.deepEqual(f.errors, []);
  assert.equal(f.badge(), null);
});

test("real Pi: two compactions whose summaries are the same text are each recorded for their own entry", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  f.timing.summaryMs = 7000;
  f.summaries.push("stop");
  await f.session.compact();
  await f.session.prompt(`${USER_TEXT} third question, with more words so that the context differs`);
  await f.session.prompt(`${USER_TEXT} fourth question`);
  f.advance(600000);
  f.timing.summaryMs = 11000;
  f.summaries.push("stop");
  await f.session.compact();

  const compactions = f.manager.getBranch().filter((entry) => entry.type === "compaction");
  assert.equal(compactions.length, 2);
  assert.equal(compactions[0].summary.split("\n\n---")[0], compactions[1].summary.split("\n\n---")[0], "the model wrote the same text twice");
  assert.equal(compactions[0].summary, compactions[1].summary, "and Pi stored the same summary twice");
  assert.notEqual(compactions[0].tokensBefore, compactions[1].tokensBefore);
  const records = f.records();
  assert.deepEqual(records.map((record) => record.compactionEntryId), compactions.map((entry) => entry.id), "each record names its own entry");
  assert.deepEqual(records.map((record) => record.tokensBefore), compactions.map((entry) => entry.tokensBefore));
  assert.deepEqual(records.map((record) => [record.trigger, record.outcome, record.endedAt - record.startedAt]), [["manual", "ok", 7000], ["manual", "ok", 11000]]);
  const status = await f.status();
  assert.match(status, /^State: ok · last just now · 2 on this branch$/m);
  assert.match(status, /^Last: manual · 11s · /m, "the newest compaction has its trigger and duration");
  assert.doesNotMatch(status, /not recorded$/m);
  const rows = status.split("\n").filter((line) => /^[12] {2}3 Dec /.test(line));
  assert.deepEqual(rows.map((line) => line.split(/ {2,}/).filter((cell) => ["1", "2", "manual", "7s", "11s"].includes(cell))), [["2", "manual", "11s"], ["1", "manual", "7s"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: a session thinking level reaches the summary request", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  await f.session.prompt("/compaction thinking low");
  f.summaries.push("stop");
  await f.session.compact();
  assert.equal(f.summaryRequests[0].reasoning, "low");
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome, record.thinkingLevel, record.settings.thinkingLevel]), [["manual", "ok", "low", "low"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: a failed automatic attempt leaves one record and the badge; a success removes the badge", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  await f.session.prompt("/compaction at 40%");
  f.summaries.push("length", "length");
  f.advance(1000);
  await f.session.prompt(`${USER_TEXT} third question`);

  assert.equal(f.summaryRequests.length, 2, "Pi retried the cut-off summary once");
  assert.equal(f.manager.getBranch().some((entry) => entry.type === "compaction"), false);
  let records = f.records();
  assert.equal(records.length, 1, "a failure leaves exactly one record");
  assert.deepEqual([records[0].trigger, records[0].outcome, records[0].stopReason, records[0].lengthRetries, records[0].summary, records[0].compactionEntryId],
    ["threshold", "failed", "length", null, null, null]);
  assert.deepEqual(records[0].usage, { input: 1800, output: 16000, cacheRead: 0, cacheWrite: 0, reasoning: null, cost: 0.5 }, "the usage of both requests");
  assert.match(records[0].error, /^Auto-compaction failed: /);
  assert.ok(records[0].resumeAtTokens > 0, "Pi started a back-off and said where it ends");
  assert.equal(f.badge(), " 🗜️ failed ");
  const failing = await f.status();
  assert.match(failing, /^Compaction: attention · last attempt failed\nState: last automatic attempt failed · cut off at the output limit, retried once · /);
  assert.match(failing, new RegExp(`^Next: automatic attempt when the context reaches .* · /compact tries now$`, "m"));
  assert.match(failing, /^Failed: threshold · 0s · 1\.8k in → 16k out · \$0\.50$/m);

  // Pi holds automatic attempts back; /compact is not held back.
  await f.session.prompt(`${USER_TEXT} fourth question`);
  assert.equal(f.summaryRequests.length, 2);
  f.summaries.push("stop");
  f.advance(5000);
  await f.session.compact();
  records = f.records();
  assert.deepEqual(records.map((record) => [record.trigger, record.outcome]), [["threshold", "failed"], ["manual", "ok"]]);
  assert.equal(f.badge(), null, "the badge goes after a success");
  assert.equal(f.widgets.at(-1), undefined);
  const healed = await f.status();
  assert.match(healed, /^Compaction: ok · next at 40k\nState: ok · last just now · 1 on this branch$/m);
  assert.doesNotMatch(healed, /^Next: /m);
  assert.match(healed, /^Branch: 1 compaction · 1 failed attempt · 1 cut-off retry$/m);
  assert.deepEqual(f.errors, []);
});

test("real Pi: an aborted attempt leaves one record marked aborted and no badge", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  f.summaries.push("hang");
  const compacting = f.session.compact();
  const deadline = Date.now() + 5000;
  while (f.summaryRequests.length === 0) { if (Date.now() > deadline) throw new Error("the summary request did not start"); await new Promise((done) => setTimeout(done, 5)); }
  f.advance(3000);
  f.session.abortCompaction();
  await assert.rejects(compacting);
  const records = f.records();
  assert.equal(records.length, 1);
  assert.deepEqual([records[0].trigger, records[0].outcome, records[0].error, records[0].endedAt - records[0].startedAt], ["manual", "aborted", null, 3000]);
  assert.equal(f.badge(), null);
  assert.deepEqual(f.widgets.filter((content) => content !== undefined), [], "no badge was shown at any time");
  assert.deepEqual(f.errors, []);
});

/** A second extension that sees every end of a failed attempt Pi announces, whether this extension records it or not. */
function failureObserver() {
  const failures = [];
  return { failures, factory: (pi) => { pi.on("session_compact_failed", (event) => { failures.push({ reason: event.reason, aborted: event.aborted, errorMessage: event.errorMessage }); }); } };
}

test("real Pi: an attempt that began and was then cancelled by another extension leaves one record marked aborted and no badge", { timeout: 30000 }, async (t) => {
  let cancel = true;
  // Loaded after this extension: its handler runs after this one saw the attempt begin.
  const f = await fixture(t, { later: [(pi) => { pi.on("session_before_compact", () => (cancel ? { cancel: true } : undefined)); }] });
  await seed(f);
  f.advance(2000);
  await assert.rejects(f.session.compact(), /cancelled/);
  assert.equal(f.summaryRequests.length, 0, "the other extension cancelled the attempt");
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome, record.startedAt, record.error, record.fromExtension]), [["manual", "aborted", f.now(), null, false]]);
  assert.equal(f.badge(), null);
  assert.deepEqual(f.widgets.filter((content) => content !== undefined), []);
  cancel = false;
  f.summaries.push("stop");
  await f.session.compact();
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome]), [["manual", "aborted"], ["manual", "ok"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: an attempt cancelled before this extension saw it begin leaves no record and no badge", { timeout: 30000 }, async (t) => {
  let cancel = true;
  const observer = failureObserver();
  // Loaded before this extension: Pi stops at its cancel, so no session_before_compact reaches this one.
  const f = await fixture(t, { earlier: [observer.factory, (pi) => { pi.on("session_before_compact", () => (cancel ? { cancel: true } : undefined)); }] });
  await seed(f);
  await assert.rejects(f.session.compact(), /cancelled/);
  assert.deepEqual(observer.failures, [{ reason: "manual", aborted: true, errorMessage: undefined }], "Pi announced the end of it");
  assert.deepEqual(f.records(), []);
  assert.equal(f.badge(), null);
  cancel = false;
  f.summaries.push("stop");
  await f.session.compact();
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome]), [["manual", "ok"]]);
  assert.deepEqual(f.errors, []);
});

test("real Pi: /compact twice in a row: the refused second one is no attempt", { timeout: 30000 }, async (t) => {
  const observer = failureObserver();
  const f = await fixture(t, { earlier: [observer.factory] });
  await seed(f);
  f.summaries.push("stop");
  await f.session.compact();
  await assert.rejects(f.session.compact(), /Nothing to compact|Already compacted/);
  assert.equal(f.summaryRequests.length, 1, "Pi asked for no second summary");
  assert.equal(observer.failures.length, 1, "Pi announced the refusal as a failed compaction");
  assert.deepEqual([observer.failures[0].reason, observer.failures[0].aborted], ["manual", false]);
  assert.match(observer.failures[0].errorMessage, /^Compaction failed: (Nothing to compact|Already compacted)/);
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome]), [["manual", "ok"]], "one ok record, no failed one");
  const status = await f.status();
  assert.match(status, /^Compaction: ok · next at 83\.6k\nState: ok · last just now · 1 on this branch$/m);
  assert.match(status, /^Branch: 1 compaction$/m);
  assert.doesNotMatch(status, /\d failed attempt|^Failed: |attempt failed/m, "no failed attempt in the facts");
  assert.equal(f.badge(), null);
  assert.deepEqual(f.widgets.filter((content) => content !== undefined), [], "no badge was shown at any time");
  assert.deepEqual(f.errors, []);
});

// Driven as Pi does it: the model answers a turn with a context overflow error, Pi compacts once and
// retries the turn, the retry overflows again, and Pi gives up without beginning another attempt.
test("real Pi: overflow recovery that already used its one compaction gives up with no beginning: no record and no badge", { timeout: 30000 }, async (t) => {
  const observer = failureObserver();
  const f = await fixture(t, { earlier: [observer.factory] });
  await seed(f);
  f.turnScript.push("overflow", "overflow");
  f.summaries.push("stop");
  await f.session.prompt(`${USER_TEXT} third question`);
  assert.equal(f.turns(), 4, "the overflowing turn and its one retry after the compaction");
  assert.equal(f.summaryRequests.length, 1);
  assert.equal(observer.failures.length, 1, "Pi announced that it gave up");
  assert.deepEqual([observer.failures[0].reason, observer.failures[0].aborted], ["overflow", false]);
  assert.match(observer.failures[0].errorMessage, /recovery failed after one compact-and-retry attempt/);
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome, record.startedAt]), [["overflow", "ok", f.now()]],
    "the recovery compaction began and is recorded; the giving up is not");
  assert.equal(f.badge(), null, "the last compaction attempt succeeded");
  assert.deepEqual(f.widgets.filter((content) => content !== undefined), []);
  const status = await f.status();
  assert.match(status, /^State: ok · last just now · 1 on this branch$/m);
  assert.match(status, /^Branch: 1 compaction$/m);
  assert.doesNotMatch(status, /\d failed attempt|^Failed: |attempt failed/m, "no failed attempt in the facts");
  assert.deepEqual(f.errors, []);
});

test("real Pi: a fault in a stored value makes the handler return nothing and shows in the status", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  await seed(f);
  await f.session.prompt("/compaction default at 40%");
  assert.deepEqual(JSON.parse(readFileSync(f.stores.global.path, "utf8")), { version: 1, compactAt: { unit: "percent", value: 40 } });
  writeFileSync(f.stores.global.path, '{"version":1,"compactAt":{"unit":"percent","value":400}}');
  await f.session.prompt(`${USER_TEXT} third question`);
  assert.equal(f.summaryRequests.length, 0, "nothing given to Pi: the threshold of settings.json decides, and 50000 tokens are below it");
  assert.equal(f.badge(), " 🗜️ settings fault ");
  const status = await f.status();
  assert.match(status, /^Compaction: attention · settings fault\nState: settings fault: nothing given to Pi · Invalid compaction settings in /);
  assert.ok(status.includes(f.stores.global.path), "the status names the file");
  assert.equal(f.notifications.filter((item) => item.level === "error").length, 1, "the fault is announced once");

  writeFileSync(f.stores.global.path, '{"version":1,"compactAt":{"unit":"percent","value":40}}');
  f.summaries.push("stop");
  await f.session.prompt(`${USER_TEXT} fourth question`);
  assert.equal(f.summaryRequests.length, 1, "repaired: the global value decides again");
  assert.equal(f.badge(), null);
  assert.deepEqual(f.errors, []);
});

test("real Pi: an overview extension loaded beside it collects the entry; its actions are commands of the session", { timeout: 30000 }, async (t) => {
  const seen = [];
  const overview = (pi) => {
    pi.registerCommand("overview", { description: "Collect the entries", handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter((command) => command.source === "extension").map((command) => command.name));
      for (const entry of collectPonyEntries(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter((action) => !commands.has(action.command.split(" ")[0])), summary: entry.summary(ctx) });
      }
    } });
  };
  const f = await fixture(t, { later: [overview] });
  await f.session.prompt("/overview");
  assert.deepEqual(f.errors, []);
  assert.deepEqual(seen.map(({ id, unregistered }) => ({ id, unregistered })), [{ id: "compaction", unregistered: [] }]);
  assert.deepEqual(seen[0].summary.state, { text: "ok · next at 83.6k", state: "ok" });
  assert.deepEqual(seen[0].summary.facts.map((group) => group.map((fact) => fact.label)), [["State", "Context"]]);
});

test("real Pi: the defaults file's threshold for the model id is given to Pi", { timeout: 30000 }, async (t) => {
  const f = await fixture(t);
  writeFileSync(f.stores.defaults.path, JSON.stringify({ version: 1, compactAtTokens: { scripted: 40000, another: 1000 } }));
  f.summaries.push("stop");
  await seed(f);
  assert.equal(f.summaryRequests.length, 1, "50000 tokens exceed the model's default of 40000 once there is a turn to summarise");
  assert.equal(f.records()[0].settings.reserveTokens, 60000);
  assert.match(await f.status(), /^Compact at: 40k tokens · default for scripted$/m);
  assert.deepEqual(f.errors, []);
});

test("real Pi: loaded from its directory, the extension reads the agent directory's files", { timeout: 30000 }, async (t) => {
  const f = await fixture(t, { byPath: true });
  writeFileSync(join(f.dir, "compaction.json"), JSON.stringify({ version: 1, summaryTokens: 750 }));
  await seed(f);
  f.summaries.push("stop");
  await f.session.compact();
  assert.match(f.summaryRequests[0].prompt, /may use up to 3000 characters/);
  assert.deepEqual(f.records().map((record) => [record.trigger, record.outcome, record.settings.summaryTokens]), [["manual", "ok", 750]]);
  assert.match(await f.status(), /^Summary limit: 750 tokens \(3k characters\) · global$/m);
  assert.deepEqual(f.errors, []);
});

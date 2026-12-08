import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { fileURLToPath } from "node:url";
import { defaultSupervisorPolicy } from "../../ponygirls-subagents/src/policy.ts";
import { HostToolExecutor } from "../../ponygirls-subagents/src/sandbox.ts";
import { InMemoryRunStore } from "../../ponygirls-subagents/src/store.ts";
import { Supervisor } from "../../ponygirls-subagents/src/supervisor.ts";
import { newWorkerBinding, WorkerHandle } from "../../ponygirls-subagents/src/worker-launch.ts";
import { contribution } from "./child-fixture.ts";
import type { Reply, WireDeveloper, WireExchange, WireItem, WireResult } from "./fixtures/instruction-wire-worker.ts";

const MODEL = { provider: "openai-codex", id: "gpt-6-luna", thinkingLevel: "off" };
const WORKER = fileURLToPath(new URL("./fixtures/instruction-wire-worker.ts", import.meta.url));
const CASE_TIMEOUT = { timeout: 45_000 };
const CONDITION_TIMEOUT_MS = 12_000;
const POLL_INTERVAL_MS = 25;
const COMPACTION_TOKENS = 270_000;
const KEEP_RECENT_TOKENS = 200;

interface Snapshot { path: string; content: string }
interface Rules {
  global: Snapshot;
  project: Snapshot;
  a: Snapshot;
  b: Snapshot;
  c: Snapshot;
  local: Snapshot;
}
interface FixtureOptions { partialCompaction?: true; inheritance?: true }
interface Plans { parent: Reply[]; child?: Reply[] }
interface NativeEntry { type: string; id?: string; firstKeptEntryId?: string; message?: { role: string; content: Array<{ type: string; name?: string; arguments?: { path: string } }> } }

function snapshot(path: string, name: string): Snapshot {
  const content = `Instruction ${name}\n`;
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
  return { path, content };
}

function jsonLines<T>(text: string): T[] {
  return text.split("\n").filter(Boolean).map(line => JSON.parse(line) as T);
}

async function until<T>(description: string, value: () => T | undefined): Promise<T> {
  const deadline = Date.now() + CONDITION_TIMEOUT_MS;
  do {
    const result = value();
    if (result !== undefined) return result;
    await new Promise(resolve => setTimeout(resolve, POLL_INTERVAL_MS));
  } while (Date.now() < deadline);
  assert.fail(`Timed out waiting for ${description}`);
}

function fixture(t: TestContext, options: FixtureOptions, plan: (rules: Rules) => Plans) {
  const sdkRoot = process.env["PI_SUBAGENTS_SDK_ROOT"];
  assert.ok(sdkRoot, "PI_SUBAGENTS_SDK_ROOT is required for the real instruction wire tests");
  const dir = mkdtempSync(join(realpathSync(tmpdir()), "subagents-instruction-wire-"));
  const handles: WorkerHandle[] = [];
  let supervisor: Supervisor | undefined;
  t.after(async () => {
    try {
      if (supervisor) await supervisor.shutdown();
    } finally {
      try {
        for (const worker of handles) {
          if (worker.pid !== null) await until("owned worker exit", () => worker.exit ?? undefined);
        }
      } finally {
        rmSync(dir, { recursive: true, force: true });
      }
    }
  });
  const cwd = join(dir, "repo");
  const hostAgentDir = join(dir, "profile");
  const instructionAgentDir = join(dir, "rule-profile");
  const agentDir = join(dir, "worker-home");
  const settings = { transport: "websocket-cached", compaction: options.partialCompaction ? { enabled: true, keepRecentTokens: KEEP_RECENT_TOKENS } : { enabled: false } };
  mkdirSync(agentDir);
  writeFileSync(join(agentDir, "settings.json"), JSON.stringify(settings));
  snapshot(join(hostAgentDir, "AGENTS.md"), "legacy host directory, not the global rule source");
  const rules: Rules = {
    global: snapshot(join(instructionAgentDir, "AGENTS.md"), "global"),
    project: snapshot(join(cwd, "AGENTS.md"), "project"),
    a: snapshot(join(cwd, "a", "AGENTS.md"), "A"),
    b: snapshot(join(cwd, "b", "AGENTS.md"), "B"),
    c: snapshot(join(cwd, "c", "AGENTS.md"), "C"),
    local: snapshot(join(cwd, "local", "AGENTS.md"), "local"),
  };
  const data = {
    a: `File A\n${options.partialCompaction ? "padding ".repeat(550) : ""}`,
    b: "File B\n",
    c: "File C\n",
  };
  for (const [folder, text] of Object.entries(data)) writeFileSync(join(cwd, folder, "data"), text);

  const claims = Buffer.from(JSON.stringify({ "https://api.openai.com/auth": { chatgpt_account_id: "fixture-only" } })).toString("base64url");
  writeFileSync(join(hostAgentDir, "auth.json"), JSON.stringify({ "openai-codex": { type: "oauth", access: `not-a-token.${claims}.unsigned`, refresh: "never", expires: Date.now() + 86_400_000 } }));
  writeFileSync(join(hostAgentDir, "models.json"), JSON.stringify({ providers: { "openai-codex": { baseUrl: "https://instruction-wire.invalid/backend-api" } } }));

  const plans = plan(rules);
  const traces = { parent: join(dir, "parent.jsonl"), child: join(dir, "child.jsonl") };
  for (const trace of Object.values(traces)) writeFileSync(trace, "");
  const rootId = "instruction-wire";
  const rootDir = join(dir, "store");
  const store = new InMemoryRunStore(rootId);
  const host = new HostToolExecutor();
  const inherited = options.inheritance === true;
  const startup = inherited ? [rules.global, rules.project] : [];
  const grants = { nested: true, global: inherited, parent: inherited, worktree: inherited };
  const policy = inherited ? { ...defaultSupervisorPolicy(), nesting: true, maxDepth: 2 } : defaultSupervisorPolicy();
  let parentId: string | undefined;
  const childContext = contribution(() => ({ grants, mainFiles: inherited ? [rules.project] : [] }), instructionAgentDir);
  const registration = { loaded: true };
  const sup = new Supervisor({
    rootId, rootDir, policy, store, hostAgentDir,
    governor: () => ({ cwd, model: MODEL, instructions: { skills: [], contextFiles: startup } }),
    childContext: () => registration.loaded ? childContext() : undefined,
    executors: { host, sandbox: host },
    workerFactory: ({ agentId, rootEpoch }) => {
      parentId ??= agentId;
      const who = agentId === parentId ? "parent" : "child";
      const replyPlan = plans[who];
      assert.ok(replyPlan, `no plan for ${who}`);
      const worker = new WorkerHandle({
        workerPath: WORKER, agentId, rootEpoch, sdkRoot, deterministic: false, agentDir, hostAgentDir,
        sessionsDir: join(rootDir, "sessions"),
        extraEnv: { PI_OFFLINE: "1", PI_TELEMETRY: "0", INSTRUCTION_WIRE_TRACE: traces[who], INSTRUCTION_WIRE_PLAN: JSON.stringify(replyPlan) },
      }, newWorkerBinding(rootEpoch, agentId));
      handles.push(worker);
      return worker;
    },
  });
  supervisor = sup;
  return {
    sup, rules, data, grants, registration,
    spawn: (contextFiles: string[]) => sup.spawn("governor", { taskName: "reader", message: "Initial task", profile: "reader", isolation: "none", contextFiles: contextFiles.length > 0 ? contextFiles : null }, "spawn"),
    async checkpoint(agentId: string, generation: number) {
      const state = await until(`agent generation ${generation} settlement`, () => {
        const row = sup.list("governor").find(agent => agent.id === agentId);
        if (row?.generation === generation && row.taskOutcome) return row;
      });
      assert.equal(state.taskOutcome, "succeeded", JSON.stringify({ state, workers: handles.map(worker => worker.diagnostics()) }));
      return until(`native checkpoint ${generation}`, () => {
        const cp = store.loadCheckpoint(agentId);
        if (cp?.ref.generation === generation) return cp;
      });
    },
    wire: (who: keyof Plans) => jsonLines<WireExchange>(readFileSync(traces[who], "utf8")),
  };
}

function read(path: string): Reply { return { tool: "read", args: { path } }; }
function wrapped(rule: Snapshot): string { return `<project_instructions path="${rule.path}">\n${rule.content}\n</project_instructions>`; }
function isDeveloperText(item: WireItem): item is WireDeveloper {
  return "content" in item && item.role === "developer" && typeof item.content === "string";
}

function headerText(input: readonly WireItem[]): string {
  const header = input.find(isDeveloperText);
  assert.ok(header && header.content.length > 0, "full Codex input must contain a developer text header");
  return header.content;
}

function logicalInputs(wire: WireExchange[]): ReadonlyArray<WireItem[]> {
  const baselines = new Map<string, WireItem[]>();
  return wire.map(({ request, responseId, assistant }) => {
    let full = request.input;
    if (request.previous_response_id !== undefined) {
      const prefix = baselines.get(request.previous_response_id);
      assert.ok(prefix, "continuation must refer to an earlier response in the trace");
      assert.equal(full.some(isDeveloperText), false, "raw cached delta must not repeat the developer text header");
      full = [...prefix, ...full];
    } else {
      headerText(full);
    }
    baselines.set(responseId, [...full, assistant]);
    return full;
  });
}

function ruleBlocks(text: string): string[] {
  return [...text.matchAll(/<project_instructions path="[^"\n]+">\n[\s\S]*?\n<\/project_instructions>/g)].map(match => match[0]);
}

function expectRules(wire: WireExchange[], byRequest: Snapshot[][]): void {
  assert.equal(wire.length, byRequest.length, "unexpected number of wire requests");
  const expanded = logicalInputs(wire);
  for (const [index, input] of expanded.entries()) {
    const text = input.flatMap(item => {
      if (item.type === "function_call_output") return [item.output];
      if (!("content" in item)) return [];
      return typeof item.content === "string" ? [item.content] : item.content.map(block => block.text);
    });
    const actual = ruleBlocks(text.join("\n")).sort();
    assert.deepEqual(actual, byRequest[index].map(wrapped).sort(), `automatic rule blocks in logical request ${index + 1}`);
  }
}

function expectDelta(previous: WireExchange, next: WireExchange, suffix: WireItem[]): void {
  assert.equal(next.connection, previous.connection);
  assert.equal(next.request.previous_response_id, previous.responseId);
  assert.deepEqual(next.request.input, suffix);
  const { input: oldInput, previous_response_id: oldPrevious, ...oldFields } = previous.request;
  const { input: newInput, previous_response_id: newPrevious, ...newFields } = next.request;
  assert.deepEqual(newFields, oldFields);
}

function toolResult(call: WireExchange, output: string): WireResult {
  assert.equal(call.assistant.type, "function_call");
  return { type: "function_call_output", call_id: call.assistant.call_id, output };
}
function user(text: string): WireItem { return { role: "user", content: [{ type: "input_text", text }] }; }

async function task(sup: Supervisor, agentId: string, message: string): Promise<void> {
  await sup.sendMessage("governor", agentId, "task", message, {}, message);
}

test("nested discoveries stay in their first tool results across follow-up and worker reload", CASE_TIMEOUT, async t => {
  const f = fixture(t, {}, () => ({ parent: [read("a/data"), read("b/data"), read("a/AGENTS.md"), { text: "Initial answer" }, { text: "Follow-up answer" }, read("b/data"), { text: "Restored answer" }] }));
  const { a, b } = f.rules;
  const { agentId } = await f.spawn([]);
  await f.checkpoint(agentId, 1);
  await task(f.sup, agentId, "User follow-up");
  const prior = await f.checkpoint(agentId, 2);
  await f.sup.evictWorker("governor", agentId);
  f.registration.loaded = false;
  await task(f.sup, agentId, "Task after reload");
  const restored = await f.checkpoint(agentId, 3);

  const wire = f.wire("parent");
  expectRules(wire, [[], [a], [a, b], [a, b], [a, b], [a, b], [a, b]]);
  const [first, aResult, bResult, raw, followup, reload, resumed] = wire;
  assert.equal(first.request.previous_response_id, undefined);
  assert.ok(first.request.input.some(item => item.type === "additional_tools" && item.role === "developer" && item.tools.length > 0), "first request declares tools in developer input");
  expectDelta(first, aResult, [toolResult(first, `${wrapped(a)}\n\n${f.data.a}`)]);
  expectDelta(aResult, bResult, [toolResult(aResult, `${wrapped(b)}\n\n${f.data.b}`)]);
  expectDelta(bResult, raw, [toolResult(bResult, a.content)]);
  expectDelta(raw, followup, [user("User follow-up")]);
  assert.notEqual(prior.ref.historySourceId, restored.ref.historySourceId);
  assert.notEqual(reload.pid, first.pid);
  assert.equal(reload.request.previous_response_id, undefined);
  const followupInput = logicalInputs(wire)[4];
  assert.equal(headerText(reload.request.input), headerText(followupInput));
  assert.deepEqual(reload.request.input, [...followupInput, followup.assistant, user("Task after reload")]);
  expectDelta(reload, resumed, [toolResult(reload, f.data.b)]);
});

test("partial compaction reanchors only the missing rule before new discoveries and follow-up", CASE_TIMEOUT, async t => {
  const f = fixture(t, { partialCompaction: true }, () => ({ parent: [read("a/data"), read("b/data"), { text: "Initial answer" }, { text: "Long context answer", inputTokens: COMPACTION_TOKENS }, { text: "Compaction summary" }, read("c/data"), { text: "Compacted answer" }, { text: "Follow-up answer" }] }));
  const { a, b, c } = f.rules;
  const { agentId } = await f.spawn([]);
  await f.checkpoint(agentId, 1);
  await task(f.sup, agentId, "Trigger compaction");
  const checkpoint = await f.checkpoint(agentId, 2);
  await task(f.sup, agentId, "Task after compaction");
  await f.checkpoint(agentId, 3);
  await task(f.sup, agentId, "Follow-up after discovery");
  await f.checkpoint(agentId, 4);

  const native = jsonLines<NativeEntry>(Buffer.from(checkpoint.bytes).toString("utf8"));
  const compactions = native.filter(entry => entry.type === "compaction");
  assert.equal(compactions.length, 1);
  const [compaction] = compactions;
  assert.ok(compaction.firstKeptEntryId);
  const firstKept = native.find(entry => entry.id === compaction.firstKeptEntryId);
  assert.ok(firstKept?.message?.content.some(item => item.type === "toolCall" && item.name === "read" && item.arguments?.path === "b/data"));
  const wire = f.wire("parent");
  expectRules(wire, [[], [a], [a, b], [a, b], [a, b], [a, b], [a, b, c], [a, b, c]]);
  const [first, aResult, bResult, trigger, summary, replay, cResult, followup] = wire;
  expectDelta(first, aResult, [toolResult(first, `${wrapped(a)}\n\n${f.data.a}`)]);
  expectDelta(aResult, bResult, [toolResult(aResult, `${wrapped(b)}\n\n${f.data.b}`)]);
  expectDelta(bResult, trigger, [user("Trigger compaction")]);
  assert.equal(replay.connection, trigger.connection);
  assert.notEqual(summary.connection, replay.connection);
  assert.equal(summary.request.previous_response_id, undefined);
  assert.equal(replay.request.previous_response_id, undefined);
  assert.deepEqual(ruleBlocks(headerText(replay.request.input)), [wrapped(a)]);
  assert.deepEqual(replay.request.input.filter(item => item.type === "function_call_output"), [toolResult(aResult, `${wrapped(b)}\n\n${f.data.b}`)]);
  expectDelta(replay, cResult, [toolResult(replay, `${wrapped(c)}\n\n${f.data.c}`)]);
  expectDelta(cResult, followup, [user("Follow-up after discovery")]);
});

test("re-enabling discovery delivers only new rules without resetting the prefix", CASE_TIMEOUT, async t => {
  const f = fixture(t, {}, () => ({ parent: [read("a/data"), { text: "Initial answer" }, read("b/data"), { text: "Discovery disabled" }, read("a/data"), read("b/data"), { text: "Discovery re-enabled" }, { text: "Follow-up answer" }] }));
  const { a, b } = f.rules;
  const { agentId } = await f.spawn([]);
  await f.checkpoint(agentId, 1);
  f.grants.nested = false;
  await task(f.sup, agentId, "Task while disabled");
  await f.checkpoint(agentId, 2);
  f.grants.nested = true;
  await task(f.sup, agentId, "Task after re-enable");
  await f.checkpoint(agentId, 3);
  await task(f.sup, agentId, "Later task");
  await f.checkpoint(agentId, 4);

  const wire = f.wire("parent");
  expectRules(wire, [[], [a], [a], [a], [a], [a], [a, b], [a, b]]);
  const [first, aResult, disabled, plainB, enabled, plainA, bResult, later] = wire;
  expectDelta(first, aResult, [toolResult(first, `${wrapped(a)}\n\n${f.data.a}`)]);
  expectDelta(aResult, disabled, [user("Task while disabled")]);
  expectDelta(disabled, plainB, [toolResult(disabled, f.data.b)]);
  expectDelta(plainB, enabled, [user("Task after re-enable")]);
  expectDelta(enabled, plainA, [toolResult(enabled, f.data.a)]);
  expectDelta(plainA, bResult, [toolResult(plainA, `${wrapped(b)}\n\n${f.data.b}`)]);
  expectDelta(bResult, later, [user("Later task")]);
});

test("a descendant merges same-path startup selections and inherits a held rule once", CASE_TIMEOUT, async t => {
  const f = fixture(t, { inheritance: true }, ({ project }) => ({
    parent: [read("a/data"), { tool: "spawn_agent", args: { task_name: "descendant", message: "Child task", isolation: "none", profile: "reader", context_files: [project.path, project.path, "local/AGENTS.md"] } }, { tool: "wait_agent", args: { condition: "all_settled" } }, { text: "Parent answer" }],
    child: [read("a/data"), read("b/data"), { text: "Child answer" }],
  }));
  const { a, b, global, project, local } = f.rules;
  const { agentId } = await f.spawn([global.path, project.path, global.path]);
  await f.checkpoint(agentId, 1);
  const child = f.sup.list("governor").find(agent => agent.parentId === agentId);
  assert.ok(child);
  await f.checkpoint(child.id, 1);

  expectRules(f.wire("parent"), [[global, project], [global, project, a], [global, project, a], [global, project, a]]);
  const wire = f.wire("child");
  const startup = [global, project, a, local];
  expectRules(wire, [startup, startup, [...startup, b]]);
  const [first, plainA, bResult] = wire;
  assert.deepEqual(ruleBlocks(headerText(first.request.input)).sort(), startup.map(wrapped).sort());
  expectDelta(first, plainA, [toolResult(first, f.data.a)]);
  expectDelta(plainA, bResult, [toolResult(plainA, `${wrapped(b)}\n\n${f.data.b}`)]);
});

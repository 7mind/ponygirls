import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { once } from "node:events";
import { existsSync, mkdtempSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import type { InventoryRow } from "../../context-rules/bridge.ts";

interface RequestBody {
  model: string;
  tools: Array<{ function: { name: string; description: string; parameters: { properties: Record<string, unknown> } } }>;
  messages: Array<{ role: string; content: string; tool_call_id?: string }>;
}

const ROOT_SPAWN = "Start a subagent on a task and return immediately with its agent id, path, task-run id, generation, and workdir (it does not wait for completion; use wait_agent). Includes model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed by the worker). By default (isolation worktree) a writer edits its own git worktree of your checkout; its changes stay in workdir until you bring them over (e.g. git -C <workdir> diff). repo_path selects a committed Git top-level at or below your working directory as the source for a managed worktree writer; it never edits that source in place. workspace_path instead puts the child in a git work tree you prepared and keep. isolation none edits your working directory in place. The child sees only its task text plus the skills and context files you pass. It inherits your model unless `model` names an allowlisted one. The default 48-agent cap counts open identities, including nested agents and reviewers; close_agent frees their slots without deleting history. Optional gate requires unanimous reviewer validation (single model or panel), with deterministic checks for writers. Alternatively review runs one-shot advisory reviewers without gating or automatic repairs. Both return all feedback through read_agent view=reviews.";
const CHILD_SPAWN = "Delegate a task to a new child agent in your subtree. Returns immediately with its id, task-run id, model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed); use wait_agent to join it. You must wait for (or close) your children before finishing. The default 48-agent cap counts open identities, including nested agents and reviewers; close_agent releases slots. A child is never less isolated than you; it can receive only skills and context files you have.";
const RESOURCE_FIELDS = {
  skills: { type: "array", items: { type: "string" }, description: "Names of your skills to pass to the child (omitted: none)" },
  all_skills: { type: "boolean", description: "Pass every skill you have (instead of listing skills)" },
  context_files: { type: "array", items: { type: "string" }, description: "Paths of your context files (AGENTS.md and the like, as shown in your project context) to pass to the child (omitted: none)" },
  all_context_files: { type: "boolean", description: "Pass every context file you have (instead of listing context_files)" },
};

type Mode = "absent" | "off" | "provided-first" | "provided-last" | "revoked";
type PolicyRoot = "absolute" | "relative" | "unset" | "empty" | "literal-tilde";

function toolResult(request: RequestBody | undefined, id: string): string {
  const message = request?.messages.findLast(message => message.role === "tool" && message.tool_call_id === id);
  assert.ok(message, `missing tool result ${id}`);
  return message.content;
}

async function runSpawn(t: TestContext, mode: Mode, selection: "omit" | "named" | "all", policyRoot?: PolicyRoot) {
  const sdk = process.env["PI_SUBAGENTS_SDK_ROOT"];
  assert.ok(sdk, "the pinned worker SDK is required");
  const dir = mkdtempSync(join(tmpdir(), "sa-stock-"));
  const cwd = join(dir, "project");
  const home = join(dir, "home");
  const agentDir = policyRoot === "literal-tilde" ? join(home, "alternate") : join(home, ".pi", "agent");
  const policyDir = policyRoot === "empty" ? cwd : policyRoot === "literal-tilde" ? join(cwd, "~", "alternate") : agentDir;
  const agentDirEnv = policyRoot === "empty" ? "" : policyRoot === "literal-tilde" ? "~/alternate"
    : policyRoot === "relative" ? "../home/.pi/agent" : policyRoot === "unset" ? undefined : agentDir;
  const sessions = join(dir, "sessions");
  const localRule = join(cwd, "AGENTS.md");
  const eventsFile = join(dir, "admission-events");
  const inventoryFile = join(dir, "inventory.json");
  const observer = join(dir, "observer.mjs");
  const providerEvidence = join(dir, "provider-evidence");
  const historyEvidence = join(dir, "history-evidence");
  const active = mode === "provided-first" || mode === "provided-last";
  const put = (path: string, text: string) => {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, text);
  };
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  put(eventsFile, "");
  put(providerEvidence, "");
  put(join(cwd, "CLAUDE.md"), "PROVIDED_NON_DEFAULT_LOCAL_RULE");
  put(localRule, "STOCK_RULE_PROJECT");
  put(join(agentDir, "AGENTS.md"), "STOCK_RULE_GLOBAL");
  put(join(cwd, "nested", "AGENTS.md"), "NESTED_RULE_MUST_NOT_BE_ADMITTED");
  put(join(cwd, "nested", "probe.txt"), "ordinary-data");
  put(join(agentDir, "skills", "fixture-skill", "SKILL.md"), "---\nname: fixture-skill\ndescription: STOCK_SKILL_DESCRIPTION\n---\nFixture");
  put(join(agentDir, "settings.json"), JSON.stringify({ quietStartup: true, retry: { enabled: false }, defaultProjectTrust: "always" }));
  put(join(policyDir, "subagents-policy.json"), JSON.stringify({ nesting: true, maxDepth: 2, ...(policyRoot ? {
    maxOpenAgents: 1, maxResidentWorkers: 1, maxRunnable: 1, allowedModels: null,
  } : {}) }));
  if (policyRoot) {
    const decoy = policyDir === agentDir ? cwd : agentDir;
    put(join(decoy, "subagents-policy.json"), JSON.stringify({ nesting: true, maxDepth: 2, allowedModels: null }));
  }
  put(observer, `import { appendFileSync, writeFileSync } from "node:fs";
    export default pi => {
      for (const channel of ["ponygirls:context-junkie:admission:v1", "ponygirls:context-junkie:admission-provider:v1"]) {
        pi.events.on(channel, () => appendFileSync(${JSON.stringify(eventsFile)}, channel + "\\n"));
      }
      ${mode.startsWith("provided-") || mode === "revoked" ? `pi.on("session_start", (_event, ctx) => {
        const trace = value => appendFileSync(${JSON.stringify(providerEvidence)}, value + "\\n");
        const register = (binding, provide) => {
          let revoke;
          pi.events.emit("ponygirls:context-junkie:admission-provider:v1", { ...binding, provide, respond: value => { revoke = value; } });
          return revoke;
        };
        const scope = { rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd };
        const wrong = () => { trace("wrong-scope-called"); };
        const stale = register(scope, () => { trace("stale-called"); });
        const revoke = register(scope, () => {
          trace("called");
          return { grants: { worktree: true, nested: true, parent: false, global: false }, mainFiles: [] };
        });
        register({ ...scope, rootSessionId: "another-session" }, wrong);
        register({ ...scope, cwd: ${JSON.stringify(dir)} }, wrong);
        trace(stale && revoke ? "attached" : "unavailable");
        stale?.();
        ${mode === "revoked" ? "revoke?.();" : ""}
      });` : ""}
      pi.on("tool_result", (event, ctx) => {
        if (event.toolName !== "spawn_agent" || event.toolCallId !== "root-1") return;
        let rows;
        pi.events.emit("ponygirls:context-junkie:inventory:v1", {
          rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd, respond: result => { rows = result; },
        });
        writeFileSync(${JSON.stringify(inventoryFile)}, JSON.stringify(rows ?? null));
        pi.events.emit("ponygirls-subagents:history-v1", { rootSessionId: ctx.sessionManager.getSessionId(),
          respond: feed => writeFileSync(${JSON.stringify(historyEvidence)}, JSON.stringify(feed.sources())),
        });
      });
    };`);
  const root: RequestBody[] = [];
  const child: RequestBody[] = [];
  const reopened: RequestBody[] = [];
  let openingJournal = false;
  const childContinued = Promise.withResolvers<void>();
  const spawnReported = Promise.withResolvers<void>();
  const serverErrors: unknown[] = [];
  const server = createServer(async (req, res) => {
    try {
      const chunks: Buffer[] = [];
      for await (const chunk of req) chunks.push(Buffer.from(chunk));
      assert.equal(req.url, "/v1/chat/completions");
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8")) as RequestBody;
      const governor = body.tools.some(({ function: tool }) => tool.name === "write");
      const requests = governor ? openingJournal ? reopened : root : child;
      requests.push(body);
      assert.ok(requests.length <= (policyRoot && governor && !openingJournal ? 4 : 2), "unexpected inference beyond the scripted requests");
      let call: { name: string; arguments: string } | undefined;
      if (governor && openingJournal) {
        if (requests.length === 1) call = { name: "list_agents", arguments: "{}" };
      } else if (governor && requests.length === 1) {
        const selected = selection === "named" ? { skills: ["fixture-skill"], context_files: [active ? "CLAUDE.md" : localRule] }
          : selection === "all" ? { all_skills: true, all_context_files: true } : {};
        call = { name: "spawn_agent", arguments: JSON.stringify({ task_name: "reader", message: "Read nested/probe.txt.", profile: "reader", isolation: "none", ...selected,
          ...(policyRoot ? { model: { provider: "fixture", id: "scripted" } } : {}) }) };
      } else if (!governor && requests.length === 1) {
        if (active) await spawnReported.promise;
        call = { name: "read", arguments: JSON.stringify({ path: "nested/probe.txt" }) };
      } else if (governor) {
        spawnReported.resolve();
        if (!policyRoot && requests.length === 2 && toolResult(body, "root-1").includes('"agentId"')) await childContinued.promise;
        if (policyRoot && requests.length === 2) call = { name: "list_agents", arguments: "{}" };
        if (policyRoot && requests.length === 3 && JSON.parse(toolResult(body, "root-2")).capacity.limits.maxOpenAgents === 1) {
          call = { name: "spawn_agent", arguments: JSON.stringify({ task_name: "over-cap", message: "Must not start.", profile: "reader", isolation: "none" }) };
        }
      } else {
        childContinued.resolve();
      }
      const delta = call ? { role: "assistant", tool_calls: [{ index: 0, id: governor ? `${openingJournal ? "reopen" : "root"}-${requests.length}` : "read-probe", type: "function", function: call }] }
        : { role: "assistant", content: governor ? "delegate complete" : "reader complete" };
      res.writeHead(200, { "Content-Type": "text/event-stream" });
      for (const choice of [{ index: 0, delta, finish_reason: null }, { index: 0, delta: {}, finish_reason: call ? "tool_calls" : "stop" }]) {
        res.write(`data: ${JSON.stringify({ id: "local", object: "chat.completion.chunk", choices: [choice] })}\n\n`);
      }
      res.end("data: [DONE]\n\n");
    } catch (error) {
      serverErrors.push(error);
      spawnReported.resolve();
      childContinued.resolve();
      res.writeHead(500).end(String(error));
    }
  });
  t.after(() => {
    spawnReported.resolve();
    childContinued.resolve();
    server.closeAllConnections();
    server.close();
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const address = server.address();
  assert.ok(address && typeof address !== "string");
  put(join(agentDir, "models.json"), JSON.stringify({ providers: { fixture: {
    baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "local-fixture", api: "openai-completions",
    models: [{ id: "scripted", contextWindow: 128_000, maxTokens: 128 }],
  } } }));
  const subagents = fileURLToPath(new URL("../index.ts", import.meta.url));
  const extensions = mode === "provided-first" ? [observer, subagents] : [subagents, observer];
  if (mode === "off") {
    put(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, enabled: false }));
    extensions.push(fileURLToPath(new URL("../../ponygirls-context-junkie/index.ts", import.meta.url)));
  }
  const invoke = async (prompt: string, extra: string[] = []) => {
    const cli = promisify(execFile)(process.execPath, [join(sdk, "dist/cli.js"), "--offline", "--no-extensions",
      ...extensions.flatMap(path => ["-e", path]), "--model", "fixture/scripted", "--session-dir", sessions, ...extra, "-p", prompt], {
      cwd, timeout: 45_000, env: { PATH: process.env["PATH"], HOME: home, PI_CODING_AGENT_DIR: agentDirEnv,
        PI_SUBAGENTS_SDK_ROOT: sdk, PI_OFFLINE: "1", PI_TELEMETRY: "0" },
    });
    cli.child.stdin?.end();
    return cli;
  };
  const { stdout, stderr } = await invoke("Delegate once.");
  assert.match(stdout, /delegate complete/);
  assert.equal(stderr, "");
  assert.deepEqual(serverErrors, []);
  if (policyRoot) {
    const report = JSON.parse(toolResult(root[2], "root-2"));
    assert.deepEqual(report.capacity.limits, { maxOpenAgents: 1, maxResidentWorkers: 1, maxRunnable: 1 });
    assert.equal(report.agents.length, 1);
    assert.equal(report.agents[0].path, "/root/reader");
    assert.match(toolResult(root[3], "root-3"), /^CAPACITY_EXCEEDED:/);
    assert.ok(!existsSync(join(policyDir === agentDir ? cwd : agentDir, "subagents")), "must not open the decoy journal root");
    const sessionFiles = readdirSync(sessions, { recursive: true, encoding: "utf8" }).filter(path => path.endsWith(".jsonl"));
    assert.equal(sessionFiles.length, 1);
    openingJournal = true;
    const result = await invoke("List the saved agents.", ["--session", join(sessions, sessionFiles[0]!)]);
    assert.equal(result.stderr, "");
    assert.equal(reopened.length, 2);
    const prior = JSON.parse(toolResult(reopened[1], "reopen-1"));
    assert.deepEqual(prior.capacity.limits, report.capacity.limits);
    assert.deepEqual(prior.agents.map((agent: { id: string }) => agent.id), report.agents.map((agent: { id: string }) => agent.id));
  } else {
    assert.equal(root.length, 2);
    assert.equal(child.length, 2, toolResult(root[1], "root-1"));
  }
  const runs = join(policyDir, "subagents");
  const roots = readdirSync(runs);
  assert.equal(roots.length, 1);
  const journal = readFileSync(join(runs, roots[0]!, "journal.log"), "utf8").trim().split("\n")
    .map(line => JSON.parse(line.slice(line.indexOf("{"))) as { kind: string; body: Record<string, unknown> });
  return { root, child, localRule, localNamedRule: join(cwd, "CLAUDE.md"), journal, events: readFileSync(eventsFile, "utf8"),
    provider: readFileSync(providerEvidence, "utf8").trim().split("\n"),
    history: JSON.parse(readFileSync(historyEvidence, "utf8")) as Record<string, unknown>[],
    inventory: JSON.parse(readFileSync(inventoryFile, "utf8")) as InventoryRow[] };
}

for (const mode of ["absent", "off"] as const) {
  for (const selection of ["omit", "named", "all"] as const) {
    test(`ordinary spawn with Context junkie ${mode} and ${selection} resources`, async (t) => {
      const { root, child, journal, inventory, events } = await runSpawn(t, mode, selection);
      await t.test("keeps stock spawn descriptions and resource schemas on both provider requests", () => {
        for (const [requests, description] of [[root, ROOT_SPAWN], [child, CHILD_SPAWN]] as const) {
          for (const request of requests) {
            const tool = request.tools.find(({ function: spec }) => spec.name === "spawn_agent")?.function;
            assert.ok(tool);
            assert.equal(tool.description, description);
            assert.deepEqual(Object.fromEntries(Object.keys(RESOURCE_FIELDS).map(key => [key, tool.parameters.properties[key]])), RESOURCE_FIELDS);
          }
        }
      });
      await t.test("delivers only selected owner instructions and leaves the native read unchanged", () => {
        for (const request of child) {
          assert.equal(request.model, root[0]!.model);
          const system = request.messages.filter(message => message.role === "system").map(message => message.content).join("\n");
          assert.equal(system.includes("STOCK_RULE_PROJECT"), selection !== "omit");
          assert.equal(system.includes("STOCK_RULE_GLOBAL"), selection === "all");
          assert.equal(system.includes("STOCK_SKILL_DESCRIPTION"), selection !== "omit");
          assert.doesNotMatch(JSON.stringify(request.messages), /NESTED_RULE_MUST_NOT_BE_ADMITTED|Delegate once\./);
        }
        assert.deepEqual(child[1]!.messages.filter(message => message.role === "tool").map(message => message.content), ["ordinary-data"]);
      });
      await t.test("reports unverified startup coverage without probing or persisting extra ordinary-spawn evidence", () => {
        const sources = journal.filter(record => record.kind === "history.source");
        assert.equal(sources.length, 1);
        assert.deepEqual({ events, paths: inventory.map(row => row.paths), complete: inventory.map(row => row.complete),
          installedProof: Object.hasOwn(sources[0]!.body, "installedInstructionHash") },
        { events: "", paths: [[]], complete: [false], installedProof: false });
      });
    });
  }
}

for (const mode of ["provided-first", "provided-last"] as const) {
  test(`a scoped discovery provider attached ${mode === "provided-first" ? "before" : "after"} the supervisor may admit child rules`, async (t) => {
    const { child, provider, inventory, history, journal, localRule, localNamedRule } = await runSpawn(t, mode, "named");
    assert.equal(provider[0], "attached");
    assert.ok(provider.slice(1).length >= 2, "authority must be checked both at spawn and before publication");
    assert.ok(provider.slice(1).every(entry => entry === "called"), "wrong scope and superseded providers must not be used");
    assert.match(JSON.stringify(child[0]!.messages), /STOCK_RULE_PROJECT/);
    assert.match(JSON.stringify(child[0]!.messages), /PROVIDED_NON_DEFAULT_LOCAL_RULE/);
    assert.match(JSON.stringify(child[0]!.messages), /STOCK_SKILL_DESCRIPTION/);
    assert.equal(toolResult(child[1], "read-probe"), `<project_instructions path="${join(dirname(localRule), "nested", "AGENTS.md")}">\nNESTED_RULE_MUST_NOT_BE_ADMITTED\n</project_instructions>\n\nordinary-data`);
    assert.deepEqual(inventory.map(row => ({ paths: row.paths, complete: row.complete })), [{ paths: [localRule, localNamedRule], complete: true }]);
    assert.equal(history.length, 1);
    assert.equal(history[0]!.agentPath, "/root/reader");
    assert.ok(!Object.hasOwn(history[0]!, "installedInstructionHash") && !Object.hasOwn(history[0]!, "sessionFile"));
    assert.ok(journal.some(record => record.kind === "history.source" && typeof record.body.installedInstructionHash === "string"));
  });
}

test("revoking a scoped discovery provider leaves ordinary selected instructions usable", async (t) => {
  const { child, provider, inventory, journal } = await runSpawn(t, "revoked", "named");
  assert.deepEqual(provider, ["attached"]);
  assert.match(JSON.stringify(child[0]!.messages), /STOCK_RULE_PROJECT/);
  assert.doesNotMatch(JSON.stringify(child[0]!.messages), /PROVIDED_NON_DEFAULT_LOCAL_RULE/);
  assert.deepEqual(child[1]!.messages.filter(message => message.role === "tool").map(message => message.content), ["ordinary-data"]);
  assert.deepEqual(inventory.map(row => ({ paths: row.paths, complete: row.complete })), [{ paths: [], complete: false }]);
  assert.ok(journal.every(record => record.kind !== "history.source" || !Object.hasOwn(record.body, "installedInstructionHash")));
});

for (const policyRoot of ["absolute", "relative", "unset", "empty", "literal-tilde"] as const) {
  test(`Subagents admission and journal reopen preserve the ${policyRoot} agent directory`, async (t) => {
    await runSpawn(t, "absent", "omit", policyRoot);
  });
}

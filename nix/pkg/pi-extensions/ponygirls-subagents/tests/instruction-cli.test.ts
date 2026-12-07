import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { existsSync, mkdtempSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { promisify } from "node:util";

const instructionScenarios = [
  { name: "implicit" },
  { name: "saved" },
  { name: "empty", denied: "MODEL_UNAVAILABLE: no approved credential store (PI_SUBAGENTS_HOST_AGENT_DIR unset)" },
  { name: "tilde", denied: "MODEL_UNAVAILABLE: fixture/model is not resolvable from the approved store" },
] as const;

for (const scenario of instructionScenarios) test(`Pi CLI AGENTS.md ${scenario.name}: ${"denied" in scenario
  ? "rule selection uses Pi's resolved directory without changing credential authority"
  : "saved project authority controls delivery to the child provider"}`, async t => {
  const sdk = process.env.PI_SUBAGENTS_SDK_ROOT;
  if (!sdk) { t.skip("needs packaged Pi"); return; }
  const dir = mkdtempSync(join(tmpdir(), "subagents-cli-"));
  const cwd = join(dir, "project"), home = join(dir, "home"), agent = scenario.name === "tilde" ? join(home, "custom") : join(home, ".pi", "agent");
  const write = (path: string, data: unknown) => writeFileSync(path, JSON.stringify(data));
  const childMessages = Promise.withResolvers<string>();
  const spawnResults: unknown[] = [];
  let childRequests = 0;
  let calls = 0;
  const server = createServer(async (request, response) => {
    const parts: Buffer[] = []; for await (const chunk of request) parts.push(Buffer.from(chunk));
    const body = JSON.parse(Buffer.concat(parts).toString());
    if (++calls > 12) { childMessages.reject(new Error("unexpected provider loop")); response.writeHead(400); response.end(); return; }
    const parent = body.tools?.some((tool: { function: { name: string } }) => tool.function.name === "write");
    const spawn = parent && !body.messages.some((message: { role: string }) => message.role === "tool");
    if (!parent) {
      childRequests++;
      childMessages.resolve(JSON.stringify(body.messages));
    }
    if (parent && !spawn) {
      const result = body.messages.findLast((message: { role: string; tool_call_id?: string }) => message.role === "tool" && message.tool_call_id === "spawn")?.content;
      spawnResults.push(result);
      if (typeof result === "string" && result.includes('"agentId"')) await childMessages.promise.catch(() => {});
      else if (!("denied" in scenario)) childMessages.reject(new Error(`spawn failed: ${JSON.stringify(result)}`));
    }
    const delta = spawn ? { role: "assistant", tool_calls: [{ index: 0, id: "spawn", type: "function", function: { name: "spawn_agent", arguments: JSON.stringify({ task_name: "marker", message: "Report.", profile: "reader", isolation: "none" }) } }] } : { role: "assistant", content: "done" };
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    for (const choice of [{ index: 0, delta, finish_reason: null }, { index: 0, delta: {}, finish_reason: spawn ? "tool_calls" : "stop" }]) response.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [choice] })}\n\n`);
    response.end("data: [DONE]\n\n");
  });
  await new Promise<void>(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(async () => { childMessages.resolve(""); server.closeAllConnections(); await new Promise<void>(resolve => server.close(() => resolve())); rmSync(dir, { recursive: true, force: true }); });
  const address = server.address(); assert.ok(address && typeof address !== "string");
  mkdirSync(join(cwd, ".pi"), { recursive: true }); mkdirSync(agent, { recursive: true });
  write(join(cwd, ".pi", "context-junkie.json"), { version: 1, enabled: true, global: true, nested: false, worktree: false, parent: false });
  write(join(agent, "settings.json"), { defaultProjectTrust: "never", retry: { enabled: false }, quietStartup: true });
  if (scenario.name === "saved") write(join(agent, "trust.json"), { [cwd]: true });
  write(join(agent, "context-junkie.json"), "denied" in scenario
    ? { version: 1, enabled: true, global: true, nested: false, worktree: false, parent: false }
    : { version: 1, enabled: false });
  writeFileSync(join(agent, "AGENTS.md"), "SYNTHETIC_USER_RULE"); writeFileSync(join(cwd, "AGENTS.md"), "SYNTHETIC_CWD_RULE");
  write(join(agent, "models.json"), { providers: { fixture: { baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "local-fixture", api: "openai-completions", models: [{ id: "model", contextWindow: 8192, maxTokens: 128 }] } } });
  const extensions = [new URL("../index.ts", import.meta.url).pathname, new URL("../../ponygirls-context-junkie/index.ts", import.meta.url).pathname];
  if (scenario.name === "saved" || scenario.name === "tilde") extensions.reverse();
  const cli = promisify(execFile)(process.execPath, [join(sdk, "dist/cli.js"), "--offline", "--no-extensions", "--no-context-files", ...extensions.flatMap(path => ["-e", path]), "--model", "fixture/model", "-p", "Delegate once."], {
    cwd, timeout: 45_000, env: { HOME: home, PATH: process.env.PATH, PI_CODING_AGENT_DIR: scenario.name === "empty" ? "" : scenario.name === "tilde" ? "~/custom" : agent, PI_SUBAGENTS_SDK_ROOT: sdk, PI_OFFLINE: "1", PI_TELEMETRY: "0" },
  });
  cli.child.stdin!.end();
  if ("denied" in scenario) {
    await cli;
    assert.deepEqual(spawnResults, [`INVALID: worker initialize rejected: ${scenario.denied}`]);
    assert.equal(childRequests, 0);
    const runs = join(scenario.name === "empty" ? cwd : join(cwd, "~", "custom"), "subagents");
    const roots = readdirSync(runs);
    assert.equal(roots.length, 1);
    assert.ok(!existsSync(join(agent, "subagents")));
    const records = readFileSync(join(runs, roots[0]!, "journal.log"), "utf8").trim().split("\n")
      .map(line => JSON.parse(line.slice(line.indexOf("{"))) as { kind: string; body: { instructions?: { contextFiles: { path: string; content: string }[] } } });
    assert.deepEqual(records.filter(record => record.kind === "agent.spawned").map(record => record.body.instructions?.contextFiles),
      [[{ path: join(agent, "AGENTS.md"), content: "SYNTHETIC_USER_RULE" }]]);
    assert.ok(records.every(record => record.kind !== "history.source"));
  } else {
    const [seen] = await Promise.all([childMessages.promise, cli]);
    assert.equal(seen.includes("SYNTHETIC_USER_RULE"), scenario.name !== "implicit");
    assert.ok(!seen.includes("SYNTHETIC_CWD_RULE"));
  }
});

test("normal root spawn explicitly selects a held main snapshot while discovery is off", async t => {
  const sdk = process.env.PI_SUBAGENTS_SDK_ROOT; assert.ok(sdk);
  const dir = mkdtempSync(join(tmpdir(), "subagents-held-main-"));
  const cwd = join(dir, "project"), home = join(dir, "home"), agent = join(home, ".pi", "agent");
  const names = ["a", "b", "c"];
  const files = names.map(name => ({ path: join(cwd, name, "AGENTS.md"), content: `ORIGINAL_RULE_${name.toUpperCase()}` }));
  for (const [index, name] of names.entries()) {
    mkdirSync(join(cwd, name), { recursive: true });
    writeFileSync(files[index].path, files[index].content);
    writeFileSync(join(cwd, name, "probe"), `data ${name}`);
  }
  mkdirSync(agent, { recursive: true });
  writeFileSync(join(agent, "AGENTS.md"), "GLOBAL_AUTO_RULE");
  writeFileSync(join(cwd, "AGENTS.md"), "PROJECT_AUTO_RULE");
  const write = (path: string, data: unknown) => writeFileSync(join(agent, path), JSON.stringify(data));
  write("settings.json", { defaultProjectTrust: "never", retry: { enabled: false }, quietStartup: true });
  write("context-junkie.json", { version: 1, enabled: true, mainNested: true, nested: true, worktree: true, parent: true, global: true });
  const tool = (id: string, name: string, args: unknown) => ({ id, type: "function", function: { name, arguments: JSON.stringify(args) } });
  const spawn = (name: string, path: string) => tool(name, "spawn_agent", { task_name: name, message: "Report.", profile: "reader", isolation: "none", context_files: [path] });
  const script = [
    [tool("read_a", "read", { path: "a/probe" }), tool("read_b", "read", { path: "b/probe" })],
    [],
    [spawn("unknown", files[2].path)],
    [spawn("held", files[0].path)],
    [tool("wait", "wait_agent", { condition: "all_settled" })],
    [],
  ];
  interface FixtureRequest {
    messages: { role: string; content: unknown; tool_call_id?: string }[];
    tools?: { function: { name: string } }[];
  }
  const parents: FixtureRequest[] = [], children: FixtureRequest[] = [];
  const server = createServer(async (req, res) => {
    const parts: Buffer[] = []; for await (const chunk of req) parts.push(Buffer.from(chunk));
    const body: FixtureRequest = JSON.parse(Buffer.concat(parts).toString());
    const parent = body.tools?.some(tool => tool.function.name === "write");
    const turn = parent ? parents.push(body) : children.push(body);
    if (parent && turn === 2) for (const file of files.slice(0, 2)) writeFileSync(file.path, "EDITED_RULE");
    const calls = parent ? script[turn - 1] : [];
    if (!calls || (!parent && turn > 1)) { res.writeHead(400); res.end("unexpected request"); return; }
    const delta = calls.length ? { role: "assistant", tool_calls: calls.map((call, index) => ({ ...call, index })) } : { role: "assistant", content: "done" };
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    for (const choice of [{ index: 0, delta, finish_reason: null }, { index: 0, delta: {}, finish_reason: calls.length ? "tool_calls" : "stop" }]) res.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", choices: [choice] })}\n\n`);
    res.end("data: [DONE]\n\n");
  });
  t.after(async () => { server.closeAllConnections(); await new Promise<void>(resolve => server.close(() => resolve())); rmSync(dir, { recursive: true, force: true }); });
  await new Promise<void>(resolve => server.listen(0, "127.0.0.1", resolve));
  const address = server.address(); assert.ok(address && typeof address !== "string");
  write("models.json", { providers: { fixture: { baseUrl: `http://127.0.0.1:${address.port}/v1`, apiKey: "local-fixture", api: "openai-completions", models: [{ id: "model", contextWindow: 8192, maxTokens: 128 }] } } });
  const extensions = [new URL("../index.ts", import.meta.url).pathname, new URL("../../ponygirls-context-junkie/index.ts", import.meta.url).pathname];
  const cli = promisify(execFile)(process.execPath, [join(sdk, "dist/cli.js"), "--offline", "--no-extensions", ...extensions.flatMap(path => ["-e", path]), "--model", "fixture/model", "-p", "Read A and B.", "/context-junkie off", "Delegate."], {
    cwd, timeout: 45_000, env: { HOME: home, PATH: process.env.PATH, PI_CODING_AGENT_DIR: agent, PI_SUBAGENTS_SDK_ROOT: sdk, PI_OFFLINE: "1", PI_TELEMETRY: "0" },
  });
  cli.child.stdin!.end();
  const { stderr } = await cli;
  assert.doesNotMatch(stderr, /failed to load|extension.*error/i);
  assert.equal(parents.length, script.length);
  assert.match(JSON.stringify(parents[1].messages), /ORIGINAL_RULE_A.*ORIGINAL_RULE_B/);
  assert.match(JSON.stringify(parents[2].messages.at(-1)), /Delegate\./);
  const result = (turn: number, id: string) => JSON.stringify(parents[turn].messages.find(message => message.role === "tool" && message.tool_call_id === id)?.content);
  assert.match(result(3, "unknown"), /unknown context file\(s\)/);
  assert.match(result(4, "held"), /agentId/, "the held file must be selectable while off");
  assert.equal(children.length, 1);
  const child = JSON.stringify(children[0].messages);
  assert.equal(child.split(files[0].content).length - 1, 1);
  assert.doesNotMatch(child, /EDITED_RULE|ORIGINAL_RULE_B|ORIGINAL_RULE_C|GLOBAL_AUTO_RULE|PROJECT_AUTO_RULE/);
});

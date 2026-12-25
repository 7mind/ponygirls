import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { chmodSync, readdirSync, mkdtempSync, mkdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import test from "node:test";
import { createAgentSession, createEventBus, DefaultResourceLoader, ProjectTrustStore, SessionManager, type ExtensionUIContext } from "@earendil-works/pi-coding-agent";
import { closeOpenAICodexWebSocketSessions, stream as streamCodex } from "@earendil-works/pi-ai/api/openai-codex-responses";
import { createAssistantMessageEventStream, type Model } from "@earendil-works/pi-ai";
import { normalizeContext } from "@earendil-works/pi-ai/utils/transcript";
import type { Admission } from "../child.ts";
import { hostChildContext } from "../../child-context/contract.ts";
import { readContribution, REGISTER, rootSelection } from "./contribution-fixture.ts";
import { DISCOVERY_OFF } from "../rules.ts";

const extension = fileURLToPath(new URL("../index.ts", import.meta.url));
const cases = ["direct", "progressive", "ls-fallback", "codemode", "codemode-replaced", "direct-replaced", "direct-final-error", "codemode-final-error", "codemode-caught-error", "disabled", "disabled-mid-batch", "enabled-mid-response", "codemode-enabled-mid-script", "blocked", "abort", "override", "occupied-host", "late-occupied-host"] as const;
for (const mode of cases) test(`standalone model requests: ${mode}`, async t => {
  const root = mkdtempSync(join(tmpdir(), "context-junkie-")), cwd = join(root, 'project &<"\t'), agent = join(root, "agent");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  for (const dir of [agent, join(cwd, "section"), join(cwd, "other"), join(cwd, "unused"), join(root, "outside")]) mkdirSync(dir, { recursive: true });
  const write = (path: string, data: unknown) => writeFileSync(path, JSON.stringify(data));
  writeFileSync(join(agent, "CLAUDE.md"), "GLOBAL_STARTUP");
  writeFileSync(join(cwd, "AGENTS.md"), "NATIVE_STARTUP");
  const sectionBody = " SECTION_RULE: <x> & y\n";
  for (const [dir, text] of [["section", sectionBody], ["other", "OTHER_RULE"], ["unused", "UNVISITED_RULE"], ["../outside", "OUTSIDE_RULE"]]) {
    writeFileSync(join(cwd, dir, "AGENTS.md"), text); write(join(cwd, dir, "probe"), { number: 42 });
  }
  // Pi file tools keep a leading @. Dropping it would visit a different scope.
  symlinkSync(join(cwd, "section"), join(cwd, "@alias"));
  symlinkSync(join(cwd, "unused"), join(cwd, "alias"));
  write(join(cwd, "unused/probe"), { number: 73 });
  if (mode === "ls-fallback") symlinkSync(join(cwd, "section"), join(cwd, "nested alias"));
  const code = mode.startsWith("codemode");
  write(join(agent, "settings.json"), { codemode: { mode: mode.endsWith("error") ? "on" : "only" }, retry: { enabled: false } });
  const enabledMidTurn = mode === "enabled-mid-response" || mode === "codemode-enabled-mid-script";
  write(join(agent, "context-junkie.json"), { version: 1, enabled: mode !== "disabled" && !enabledMidTurn, mainNested: true });
  if (mode.endsWith("-replaced")) write(join(cwd, "other/probe"), { number: 73 });
  const hook = join(root, "late.ts");
  const hooks: Record<string, string> = {
    "disabled-mid-batch": `pi.on("tool_result", () => {
      pi.sendUserMessage("/context-junkie off", { expandPromptTemplates: true });
      pi.sendUserMessage("/context-junkie on", { expandPromptTemplates: true });
    });`,
    "enabled-mid-response": `pi.on("after_provider_response", (e, ctx) => {
      if (e.headers["x-fixture-activate"] !== "1") return;
      pi.sendUserMessage("/context-junkie on", { expandPromptTemplates: true });
      if (!ctx.sessionManager.getEntries().some(e => e.customType === "context-junkie.preferences" && e.data.values.enabled)) {
        throw new Error("The enable command did not complete before consuming the response");
      }
    });`,
    "codemode-enabled-mid-script": `pi.on("tool_execution_end", e => {
      if (e.toolName === "read" && e.parentToolCallId && e.toolCallId.endsWith("/1")) {
        pi.sendUserMessage("/context-junkie on", { expandPromptTemplates: true });
      }
    });`,
    blocked: 'pi.on("tool_call", () => ({ block:true, reason:"fixture" }));',
    abort: 'pi.on("tool_execution_end", (_e,ctx) => ctx.abort());',
    override: 'pi.registerTool({name:"read",description:"replacement",label:"Replacement",parameters:Type.Object({path:Type.String()}), execute:async()=>({content:[{type:"text",text:"override success"}],details:{}})});',
  };
  if (mode.endsWith("-replaced")) hooks[mode] = `pi.on("${code ? "tool_result" : "tool_execution_end"}", e => {
    if (e.toolName === "read" && !e.isError) { renameSync("section", "previous"); renameSync("other", "section"); }
  });`;
  const patch = mode === "codemode-caught-error" ? { isError: true, content: [{ type: "text", text: "fixture rejection" }] } : { isError: true };
  const late = mode.endsWith("error") ? `pi.on("tool_result", e => e.toolName === "read" && !e.isError ? ${JSON.stringify(patch)} : undefined);` : hooks[mode];
  const conflict = mode === "occupied-host" || mode === "late-occupied-host";
  const bridge = new URL("../../child-context/contract.ts", import.meta.url).href;
  const occupied = `import { hostChildContext, registerChildContext } from ${JSON.stringify(bridge)};
    export default pi => {
      const host = hostChildContext(pi.events, () => undefined);
      let stop;
      pi.on('session_start', (_event, ctx) => {
        const scope = { rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd };
        stop = registerChildContext(pi.events, scope, { id: 'build-label', plan() {} }, reason => { throw Error(reason) });
        if (${mode === "occupied-host"}) host.attach(scope);
        else pi.on('before_agent_start', () => host.attach(scope));
      });
      pi.on('session_shutdown', () => { stop(); host.close() });
    }`;
  writeFileSync(hook, conflict ? occupied : `import { Type } from 'typebox'; import { renameSync } from 'node:fs'; export default pi => { ${late ?? ""} }`);
  const section = `<project_instructions path="${cwd}/section/AGENTS.md">\n${sectionBody}\n</project_instructions>`;
  const requests: string[] = [];
  const toolResults: string[] = [];
  const call = (name: string, args: unknown) => ({ name, arguments: JSON.stringify(args) });
  const server = createServer(async (req, res) => {
    const parts: Buffer[] = []; for await (const part of req) parts.push(part);
    const { messages } = JSON.parse(Buffer.concat(parts).toString());
    requests.push(JSON.stringify(messages));
    toolResults.push(...messages.filter((m: { role: string }) => m.role === "tool").map((m: { content: string }) => m.content));
    const script = mode === "codemode-enabled-mid-script"
      ? `return [JSON.parse(await tools.read({path:"unused/probe"})).number, JSON.parse(await tools.read({path:"@alias/probe"})).number];`
      : `try { return JSON.parse(await tools.read({path:"@alias/probe"})).number; } catch (error) { if (error.message !== "fixture rejection") throw error; return "caught inner error"; }`;
    const calls = code ? [call("codemode", { code: script })]
      : mode === "ls-fallback" ? [call("ls", { path: "nested\u00a0alias" })]
      : mode === "direct" ? [call("read", { path: "@alias/probe" }), call("write", { path: "other/created", content: "already written" }), call("read", { path: "section/probe" }), call("read", { path: "unused/missing" }), call("read", { path: "../outside/probe" }), call("bash", {command: "printf unused/probe"})]
      : [call("read", { path: "section/probe" })];
    const turn = requests.length;
    const toolCalls = turn === 1 ? calls
      : mode === "progressive" && turn === 2 ? [call("read", { path: "other/probe" })]
      : mode === "ls-fallback" && turn === 2 && messages.at(-1)?.role === "user" && messages.at(-1).content[0]?.text === section
        ? [call("read", { path: "section/probe" })] : [];
    const delta = toolCalls.length ? { role: "assistant", tool_calls: toolCalls.map((fn, index) => ({ index, id: `call_${turn}_${index}`, type: "function", function: fn })) } : { role: "assistant", content: "complete" };
    res.writeHead(200, { "Content-Type": "text/event-stream", ...(turn === 1 && mode === "enabled-mid-response" ? { "x-fixture-activate": "1" } : {}) });
    for (const choice of [{ index: 0, delta, finish_reason: null }, { index: 0, delta: {}, finish_reason: toolCalls.length ? "tool_calls" : "stop" }]) res.write(`data: ${JSON.stringify({ id: "fixture", choices: [choice] })}\n\n`);
    res.end("data: [DONE]\n\n");
  });
  await new Promise<void>(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const addr = server.address(); assert.ok(addr && typeof addr !== "string");
  write(join(agent, "models.json"), { providers: { fixture: { baseUrl: `http://127.0.0.1:${addr.port}/v1`, apiKey: "fixture", api: "openai-completions", models: [{ id: "model", contextWindow: 16384, maxTokens: 512 }] } } });
  const bin = process.env.PI_BIN; assert.ok(bin);
  const session = join(root, "session.jsonl");
  async function run(args: string[], workdir = cwd) {
    const cli = promisify(execFile)(bin!, ["--offline", "--model", "fixture/model", "-ne", "-e", conflict ? hook : extension, "-e", conflict ? extension : hook, ...(code ? ["-e", "builtin:codemode", "--tools", "+codemode"] : mode === "ls-fallback" ? ["--tools", "+ls"] : []), ...args, "-p", "Inspect."], { cwd: workdir, timeout: 45000, env: { PATH: process.env.PATH, HOME: root, PI_CODING_AGENT_DIR: agent, PI_TELEMETRY: "0" } });
    cli.child.stdin!.end();
    const { stderr } = await cli;
    assert.doesNotMatch(stderr, /failed to load|extension.*error/i);
    if (conflict) assert.equal((stderr.match(/Context junkie: subagent discovery unavailable: .*occupied/g) ?? []).length, 1, stderr);
  }
  if (mode === "abort") await assert.rejects(run(["--session", session]), { code: 1, stderr: "This operation was aborted\n" });
  else await run(["--session", session]);
  const system = JSON.parse(requests[0])[0];
  assert.equal(system.role, "system");
  assert.ok(system.content.includes(`<project_instructions path="${agent}/CLAUDE.md">\nGLOBAL_STARTUP\n</project_instructions>`));
  assert.ok(system.content.includes(`<project_instructions path="${cwd}/AGENTS.md">\nNATIVE_STARTUP\n</project_instructions>`));
  assert.doesNotMatch(requests[0], /SECTION_RULE|OTHER_RULE|UNVISITED_RULE|OUTSIDE_RULE/);
  if (enabledMidTurn) {
    const entries = readFileSync(session, "utf8").trim().split("\n").map(line => JSON.parse(line));
    assert.deepEqual(entries.filter(e => e.customType === "context-junkie.preferences").map(e => e.data.values.enabled), [true]);
    assert.equal(requests.length, 2, "enabling adds no model turn");
    assert.match(toolResults.join(""), code ? /73[\s\S]*42/ : /number.*42/);
  }
  if (mode === "ls-fallback") assert.ok(toolResults[0].split("\n").includes("probe"), toolResults[0]);
  const accepted = mode === "direct" || mode === "ls-fallback" || mode === "codemode" || enabledMidTurn || conflict;
  const other = `<project_instructions path="${cwd}/other/AGENTS.md">\nOTHER_RULE\n</project_instructions>`;
  if (accepted) {
    const message = JSON.parse(requests[1]).at(-1);
    assert.equal(message.role, "user");
    assert.deepEqual(message.content, [{ type: "text", text: mode === "direct" ? `${section}\n\n${other}` : section }]);
  }
  if (mode === "progressive") {
    assert.equal(requests.length, 3);
    const before = JSON.parse(requests[1]), after = JSON.parse(requests[2]);
    assert.deepEqual(before.at(-1).content, [{ type: "text", text: section }]);
    assert.deepEqual(after[before.length - 1], before.at(-1),
      `Previous request ended in ${before.at(-1).role} SECTION_RULE; the same slot now holds ${after[before.length - 1].role}`);
    assert.equal(JSON.stringify(after.slice(0, before.length)), requests[1]);
    assert.deepEqual(after.at(-1).content, [{ type: "text", text: other }]);
    await run(["--session", session]);
    const resumed = JSON.parse(requests[3]);
    assert.equal(JSON.stringify(resumed.slice(0, after.length)), requests[2]);
    assert.equal(resumed.at(-1).role, "user");
    assert.deepEqual(resumed.at(-1).content, [{ type: "text", text: "Inspect." }]);
    for (const request of [requests[2], requests[3]]) {
      assert.equal(request.match(/SECTION_RULE/g)?.length, 1);
      assert.equal(request.match(/OTHER_RULE/g)?.length, 1);
    }
    return;
  }
  if (mode === "ls-fallback") {
    assert.equal(requests.length, 3);
    assert.deepEqual(JSON.parse(toolResults.at(-1)!), { number: 42 });
  } else if (mode !== "abort") assert.equal(requests.length, 2);
  assert.equal((requests[1]?.match(/SECTION_RULE/g) ?? []).length, Number(accepted), requests[1]);
  assert.equal((requests[1]?.match(/OTHER_RULE/g) ?? []).length, Number(mode === "direct"));
  assert.doesNotMatch(requests.join(""), /UNVISITED_RULE|OUTSIDE_RULE/);
  const entries = readFileSync(session, "utf8").trim().split("\n").map(line => JSON.parse(line));
  if (mode === "disabled-mid-batch") assert.deepEqual(entries.filter(e => e.customType === "context-junkie.preferences").map(e => e.data.values.enabled), [false, true]);
  const deltas = entries.filter(e => e.customType === "context-junkie.nested");
  assert.equal(deltas.length, Number(accepted));
  assert.deepEqual(deltas.flatMap(e => e.data.files.map((f: { content: string }) => f.content)), mode === "direct" ? [sectionBody, "OTHER_RULE"] : accepted ? [sectionBody] : []);
  if (code) { assert.match(toolResults.join(""), mode === "codemode-caught-error" ? /Script completed[\s\S]*caught inner error/ : /Script completed[\s\S]*42/); }
  if (mode.endsWith("-replaced")) {
    assert.equal(JSON.parse(readFileSync(join(cwd, "section/probe"), "utf8")).number, 73);
    assert.match(toolResults.join(""), /42/); assert.doesNotMatch(toolResults.join(""), /73/);
  }
  if (mode === "codemode") {
    const dynamic = JSON.parse(requests[1]).at(-1).content[0].text;
    await run(["--no-session"], join(cwd, "section"));
    const native = JSON.parse(requests.at(-1)!)[0];
    assert.equal(native.role, "system");
    assert.ok(native.content.includes(dynamic), dynamic);
  }
  if (mode === "override") assert.match(toolResults.join(""), /override success/);
  if (mode === "direct") {
    assert.deepEqual(JSON.parse(toolResults[0]), { number: 42 });
    assert.equal(readFileSync(join(cwd, "other/created"), "utf8"), "already written");
    writeFileSync(join(cwd, "section/AGENTS.md"), "CHANGED_AFTER_ACCESS");
    const instructions = { role: "user", content: [{ type: "text", text: `${section}\n\n${other}` }] };
    const firstUser = entries.find(e => e.type === "message" && e.message.role === "user");
    SessionManager.open(session).appendCompaction("RETAINED_CONTEXT", firstUser.id, 100);
    await run(["--session", session]);
    const retained = JSON.parse(requests.at(-1)!);
    assert.match(JSON.stringify(retained[1]), /RETAINED_CONTEXT/);
    const original = JSON.parse(requests[1]);
    assert.deepEqual(retained.slice(2, original.length + 1), original.slice(1));
    assert.deepEqual(retained.filter((m: unknown) => /SECTION_RULE/.test(JSON.stringify(m))), [instructions]);
    assert.doesNotMatch(requests.at(-1)!, /CHANGED_AFTER_ACCESS/);
    SessionManager.open(session).appendCompaction("FIXTURE_COMPACTED", null, 100);
    await run(["--session", session]);
    const compacted = JSON.parse(requests.at(-1)!);
    assert.match(JSON.stringify(compacted[1]), /FIXTURE_COMPACTED/);
    assert.deepEqual(compacted[2], instructions);
    assert.doesNotMatch(requests.at(-1)!, /already written|CHANGED_AFTER_ACCESS/);
    await run(["--session", session]);
    assert.deepEqual(JSON.parse(requests.at(-1)!).slice(0, compacted.length), compacted);
    await run(["--fork", session]); assert.doesNotMatch(requests.at(-1)!, /SECTION_RULE|OTHER_RULE/);
    for (const [enabled, mainNested] of [[false, true], [true, false]]) {
      write(join(agent, "context-junkie.json"), { version: 1, enabled, mainNested });
      await run(["--session", session]);
      assert.deepEqual(JSON.parse(requests.at(-1)!).filter((m: unknown) => /SECTION_RULE|OTHER_RULE/.test(JSON.stringify(m))), [instructions]);
    }
    write(join(agent, "context-junkie.json"), { version: 1, enabled: true, mainNested: true });
    await run(["--session", session]);
    assert.deepEqual(JSON.parse(requests.at(-1)!).filter((m: unknown) => /SECTION_RULE/.test(JSON.stringify(m))), [instructions]);
    const branch = SessionManager.open(session);
    branch.branch(firstUser.id);
    branch.appendCustomEntry("tree-navigation-fixture", {});
    await run(["--session", session]); assert.doesNotMatch(requests.at(-1)!, /SECTION_RULE|OTHER_RULE/);
    await run(["--no-session"]); assert.doesNotMatch(requests.at(-1)!, /SECTION_RULE|OTHER_RULE/);
  }
});

test("Codex continues with held instructions across off, compaction and re-enable", { timeout: 15000 }, async t => {
  const root = mkdtempSync(join(tmpdir(), "context-junkie-codex-"));
  const cwd = join(root, "cwd"), agentDir = join(root, "agent");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const oldAgentDir = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  t.after(() => { if (oldAgentDir === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = oldAgentDir; });
  mkdirSync(agentDir);
  const optedIn = { version: 1, enabled: true, mainNested: true, nested: true, worktree: true, parent: true, global: true };
  writeFileSync(join(agentDir, "context-junkie-defaults.json"), JSON.stringify(optedIn));
  writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ compaction: { enabled: false, keepRecentTokens: 10 }, retry: { enabled: false } }));
  const names = ["section", "other", "unvisited"];
  const instructions = names.map(name => ({ path: join(cwd, name, "AGENTS.md"), content: `${name.toUpperCase()}_RULE` }));
  const held = instructions.slice(0, 2);
  for (const [i, name] of names.entries()) {
    mkdirSync(join(cwd, name), { recursive: true });
    writeFileSync(instructions[i].path, instructions[i].content);
    writeFileSync(join(cwd, name, "probe"), `${name} tool result`);
  }
  interface CodexRequest { previous_response_id?: string; input: unknown[] }
  interface CapturedRequest { body: CodexRequest; socket: number }
  const requests: CapturedRequest[] = [];
  let socketCount = 0, summarizing = false;
  let readPath: string | undefined;
  class MockWebSocket extends EventTarget {
    static OPEN = 1;
    readyState = MockWebSocket.OPEN;
    readonly number = ++socketCount;
    constructor() { super(); queueMicrotask(() => this.dispatchEvent(new Event("open"))); }
    send(data: string) {
      requests.push({ body: JSON.parse(data), socket: this.number });
      const turn = requests.length, id = `resp_${turn}`;
      const path = turn <= 2 ? `${names[turn - 1]}/probe` : readPath;
      readPath = undefined;
      const item = path ? { type: "function_call", id: `fc_${turn}`, call_id: `call_${turn}`, name: "read", arguments: JSON.stringify({ path }) }
        : { type: "message", id: `msg_${turn}`, role: "assistant", status: "completed", content: [{ type: "output_text", text: summarizing ? "SYNTHETIC_SUMMARY" : "complete", annotations: [] }] };
      queueMicrotask(() => {
        for (const event of [
          { type: "response.created", response: { id } },
          { type: "response.output_item.done", item, output_index: 0 },
          { type: "response.completed", response: { id, status: "completed", usage: { input_tokens: 5, output_tokens: 3, total_tokens: 8 } } },
        ]) this.dispatchEvent(new MessageEvent("message", { data: JSON.stringify(event) }));
      });
    }
    close() { this.readyState = 3; }
  }
  const originalSocket = globalThis.WebSocket;
  Object.defineProperty(globalThis, "WebSocket", { value: MockWebSocket, configurable: true, writable: true });
  t.after(() => Object.defineProperty(globalThis, "WebSocket", { value: originalSocket, configurable: true, writable: true }));
  t.mock.method(globalThis, "fetch", () => { throw new Error("Closed Codex fixture does not permit fetch"); });
  const model: Model<"openai-codex-responses"> = {
    id: "fixture", name: "Fixture Codex", api: "openai-codex-responses", provider: "openai-codex", baseUrl: "http://127.0.0.1:1",
    reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 200000, maxTokens: 512,
  };
  const sessionManager = SessionManager.inMemory(cwd), eventBus = createEventBus();
  const sessionId = sessionManager.getSessionId();
  const host = hostChildContext(eventBus, () => undefined);
  host.attach({ rootSessionId: sessionId, cwd });
  t.after(() => host.close());
  const apiKey = `fixture.${Buffer.from(JSON.stringify({ "https://api.openai.com/auth": { chatgpt_account_id: "fixture" } })).toString("base64")}.fixture`;
  writeFileSync(join(agentDir, "auth.json"), JSON.stringify({ "openai-codex": { type: "oauth", access: apiKey, refresh: "fixture", expires: Date.now() + 3600000 } }));
  const resourceLoader = new DefaultResourceLoader({ cwd, agentDir, eventBus, additionalExtensionPaths: [extension] });
  await resourceLoader.reload();
  assert.deepEqual(resourceLoader.getExtensions().errors, []);
  const { session } = await createAgentSession({ cwd, agentDir, model, resourceLoader, sessionManager });
  const streamSessions = new Set([sessionId]);
  t.after(() => { session.dispose(); for (const id of streamSessions) closeOpenAICodexWebSocketSessions(id); });
  interface RequestContext { admission: Admission; transcript: string }
  const contexts: RequestContext[] = [];
  session.agent.streamFunction = (_model, context, options) => {
    summarizing = options?.cacheRetention === "none" && options.sessionId !== sessionId;
    const id = summarizing ? options?.sessionId : sessionId;
    const admission = readContribution(host.current(), cwd);
    assert.ok(id && admission);
    streamSessions.add(id);
    contexts.push({ admission, transcript: JSON.stringify(context.messages) });
    return streamCodex(model, normalizeContext(context), { ...options, sessionId: id, apiKey, transport: summarizing ? "websocket" : "websocket-cached", maxRetries: 0 });
  };
  const errors: unknown[] = [];
  await session.bindExtensions({ onError: error => errors.push(error) });
  await session.prompt("First.");
  assert.equal(requests.length, 3);
  const wire = (index: number) => JSON.stringify(requests[index].body.input);
  const userDelta = (text: string) => [{ role: "user", content: [{ type: "input_text", text }] }];
  const assertOriginals = (text: string) => {
    for (const file of held) {
      assert.equal(text.split(file.content).length - 1, 1, `${file.content} should be present exactly once`);
      assert.equal(text.split(file.path).length - 1, 1);
    }
    assert.doesNotMatch(text, /CHANGED_AFTER_ACCESS/);
  };
  assert.equal(requests[0].body.previous_response_id, undefined);
  assert.equal(requests[1].body.previous_response_id, "resp_1");
  assert.match(wire(1), /SECTION_RULE/);
  assert.doesNotMatch(wire(1), /OTHER_RULE/);
  assert.equal(requests[2].body.previous_response_id, "resp_2");
  assert.match(wire(2), /OTHER_RULE/);
  assert.doesNotMatch(wire(2), /SECTION_RULE/);
  await session.prompt("Next.");
  assert.equal(requests[3].body.previous_response_id, "resp_3");
  assert.deepEqual(requests[3].body.input, userDelta("Next."));
  for (const file of held) writeFileSync(file.path, "CHANGED_AFTER_ACCESS");
  await session.reload();
  closeOpenAICodexWebSocketSessions(sessionId);
  await session.prompt("After reload.");
  assert.equal(requests[4].body.previous_response_id, undefined);
  assertOriginals(wire(4));
  const originalLeaf = sessionManager.getLeafId(); assert.ok(originalLeaf);
  const firstUser = sessionManager.getBranch().find(entry => entry.type === "message" && entry.message.role === "user"); assert.ok(firstUser);
  await session.navigateTree(firstUser.id, { summarize: false });
  await session.prompt("Alternate branch.");
  assert.equal(requests[5].body.previous_response_id, undefined);
  assert.doesNotMatch(wire(5), /SECTION_RULE|OTHER_RULE|CHANGED_AFTER_ACCESS/);
  await session.navigateTree(originalLeaf, { summarize: false });
  await session.prompt("Original branch.");
  assert.equal(requests[6].body.previous_response_id, undefined);
  assertOriginals(wire(6));
  assert.deepEqual(contexts.map(c => c.admission.mainFiles), [[], held.slice(0, 1), held, held, held, [], held]);

  await session.prompt("/context-junkie off");
  assert.equal(requests.length, 7, "off is a command, not a model turn");
  const oldProvider = host.current(); assert.ok(oldProvider?.plan);
  writeFileSync(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, enabled: true, global: "unused while off" }));
  await session.reload();
  assert.notEqual(host.current(), oldProvider);
  assert.equal(oldProvider.plan(rootSelection(cwd)), undefined);
  assert.deepEqual(readContribution(host.current(), cwd), { grants: DISCOVERY_OFF, mainFiles: [] }, "idle bridge stays empty");
  readPath = "unvisited/probe";
  await session.prompt("Read C while off.");
  assert.equal(requests.length, 9);
  assert.match(wire(8), /unvisited tool result/);
  for (const { admission, transcript } of contexts.slice(7)) {
    assertOriginals(transcript);
    assert.doesNotMatch(transcript, /UNVISITED_RULE/);
    assert.deepEqual(admission, { grants: DISCOVERY_OFF, mainFiles: held });
  }
  assert.equal(requests[7].body.previous_response_id, "resp_7");
  assert.deepEqual(requests[7].body.input, userDelta("Read C while off."));
  assert.equal(requests[8].body.previous_response_id, "resp_8");
  assert.doesNotMatch(wire(8), /SECTION_RULE|OTHER_RULE|UNVISITED_RULE/);

  const keptPrompt = "Keep this turn. ".repeat(20).trim();
  await session.prompt(keptPrompt);
  assert.equal(requests[9].body.previous_response_id, "resp_9");
  assert.deepEqual(requests[9].body.input, userDelta(keptPrompt));
  const anchors = sessionManager.getBranch().filter(e => e.type === "custom" && e.customType === "context-junkie.nested");
  assert.equal(anchors.length, 2);
  const beforeCompaction = sessionManager.buildContextEntries();
  assert.ok(anchors.every(anchor => beforeCompaction.some(entry => entry.id === anchor.id)));
  await session.compact("Summarize old history.");
  assert.equal(requests.length, 11);
  const compaction = sessionManager.getBranch().findLast(e => e.type === "compaction");
  assert.ok(compaction && !compaction.fromHook);
  assert.match(compaction.summary, /SYNTHETIC_SUMMARY/);
  assert.notEqual(requests[10].socket, requests[9].socket, "compaction summary uses an isolated stream");
  assert.equal(requests[10].body.previous_response_id, undefined);
  const afterCompaction = sessionManager.buildContextEntries();
  assert.ok(anchors.every(anchor => !afterCompaction.some(entry => entry.id === anchor.id)));

  await session.prompt("After compaction.");
  assert.equal(requests[11].socket, requests[9].socket, "ordinary stream did not reconnect");
  assert.equal(requests[11].body.previous_response_id, undefined);
  assertOriginals(wire(11));
  assert.match(wire(11), /SYNTHETIC_SUMMARY.*SECTION_RULE.*OTHER_RULE.*Keep this turn/);
  assert.doesNotMatch(wire(11), /First\.|UNVISITED_RULE/);
  assert.deepEqual(contexts[11].admission, { grants: DISCOVERY_OFF, mainFiles: held });
  await session.prompt("Still off.");
  assert.equal(requests[12].body.previous_response_id, "resp_12");
  assert.deepEqual(requests[12].body.input, userDelta("Still off."));
  assertOriginals(contexts[12].transcript);
  assert.deepEqual(contexts[12].admission, { grants: DISCOVERY_OFF, mainFiles: held });

  writeFileSync(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, enabled: true }));
  await session.prompt("/context-junkie on");
  assert.equal(requests.length, 13, "on is a command, not a model turn");
  readPath = "unvisited/probe";
  await session.prompt("Read C after re-enable.");
  assert.equal(requests.length, 15);
  assert.equal(requests[13].body.previous_response_id, "resp_13");
  assert.deepEqual(requests[13].body.input, userDelta("Read C after re-enable."));
  assert.doesNotMatch(contexts[13].transcript, /UNVISITED_RULE/, "an off-time read is not revived");
  assert.equal(requests[14].body.previous_response_id, "resp_14");
  assert.match(wire(14), /unvisited tool result.*UNVISITED_RULE/);
  assert.doesNotMatch(wire(14), /SECTION_RULE|OTHER_RULE|CHANGED_AFTER_ACCESS/);
  assertOriginals(contexts[14].transcript);
  assert.equal(contexts[14].transcript.split("UNVISITED_RULE").length - 1, 1);
  assert.deepEqual(contexts[14].admission, { grants: { nested: true, worktree: true, parent: true, global: true }, mainFiles: instructions });
  assert.deepEqual(errors, []);
});

for (const restriction of ["held lock", "read-only directory", "closed unsaved project directory", "closed saved project directory"] as const) test(`cold inactivity preserves one ordinary request with a ${restriction} after startup`, async t => {
  const root = mkdtempSync(join(tmpdir(), "a-cold-")), agentDir = join(root, "agent"), cwd = join(root, "cwd");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const original = process.env.PI_CODING_AGENT_DIR;
  t.after(() => { if (original === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = original; });
  process.env.PI_CODING_AGENT_DIR = agentDir;
  mkdirSync(agentDir); mkdirSync(cwd);
  const model: Model<"openai-completions"> = {
    id: "fixture", name: "Fixture", provider: "fixture", api: "openai-completions", baseUrl: "http://127.0.0.1:1",
    reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 32768, maxTokens: 512,
  };
  for (const [file, data] of Object.entries({
    "models.json": { providers: { fixture: { apiKey: "fixture", api: model.api, baseUrl: model.baseUrl, models: [model] } } },
    "settings.json": { compaction: { enabled: false }, retry: { enabled: false } },
  })) writeFileSync(join(agentDir, file), JSON.stringify(data));
  const lock = join(agentDir, "trust.json.lock"), preferences = join(agentDir, "context-junkie.json");
  const project = join(cwd, ".pi"), closedProject = restriction.startsWith("closed"), saved = restriction === "closed saved project directory";
  if (closedProject) mkdirSync(project);
  if (saved) {
    new ProjectTrustStore(agentDir).set(cwd, true);
    writeFileSync(join(project, "context-junkie.json"), JSON.stringify({ version: 1, enabled: false }));
  }
  let baseline: unknown;
  for (const profile of ["unloaded", "built-in off", "managed off", "explicit off"] as const) {
    if (profile === "managed off" || profile === "explicit off") writeFileSync(join(agentDir, "context-junkie-defaults.json"), JSON.stringify({ version: 1, enabled: profile !== "managed off" }));
    if (profile === "explicit off") writeFileSync(preferences, JSON.stringify({ version: 1, enabled: false }));
    const eventBus = createEventBus();
    let registrations = 0;
    eventBus.on(REGISTER, () => { registrations++; });
    let projectTrusted: boolean | undefined;
    const resourceLoader = new DefaultResourceLoader({
      cwd, agentDir, eventBus, noExtensions: true, additionalExtensionPaths: profile === "unloaded" ? [] : [extension],
      extensionFactories: [pi => { pi.on("session_start", (_event, ctx) => { projectTrusted = ctx.isProjectTrusted(); }); }],
    });
    await resourceLoader.reload();
    assert.deepEqual(resourceLoader.getExtensions().errors, []);
    const sessionManager = SessionManager.inMemory(cwd);
    const { session } = await createAgentSession({ cwd, agentDir, model, resourceLoader, sessionManager });
    try {
      const errors: unknown[] = [], requests: unknown[] = [], notices: string[] = [];
      const uiContext = { notify: (message: string) => { notices.push(message); } } as ExtensionUIContext;
      await session.bindExtensions({ mode: "rpc", uiContext, onError: error => errors.push(error) });
      assert.deepEqual(errors, [], `${profile} startup`);
      assert.deepEqual(notices, [], `${profile} startup notices`);
      if (restriction === "held lock") mkdirSync(lock);
      else if (restriction === "read-only directory") chmodSync(agentDir, 0o500);
      else {
        assert.equal(projectTrusted, true);
        assert.equal(new ProjectTrustStore(agentDir).getReadOnly(cwd), saved ? true : null);
        chmodSync(project, 0o000);
      }
      const filesBefore = readdirSync(agentDir).sort();
      session.agent.streamFunction = (_model, context) => {
        requests.push({ ...context, messages: context.messages.map(({ timestamp: _timestamp, ...message }) => message) });
        const stream = createAssistantMessageEventStream();
        const answer = { role: "assistant", content: [{ type: "text", text: "Complete." }], api: model.api, provider: model.provider,
          model: model.id, usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { ...model.cost, total: 0 } },
          timestamp: Date.now(), stopReason: "stop" } as const;
        queueMicrotask(() => { stream.push({ type: "done", reason: "stop", message: { ...answer, content: [...answer.content] } }); stream.end(); });
        return stream;
      };
      await session.prompt("Ordinary request.");
      assert.equal(session.getLastAssistantText(), "Complete.");
      assert.equal(requests.length, 1);
      if (profile === "unloaded") baseline = requests[0];
      else assert.deepEqual(requests[0], baseline, profile);
      assert.deepEqual(errors, [], profile);
      if (saved && profile !== "unloaded") {
        assert.equal(notices.length, 1);
        assert.match(notices[0], /^Context junkie discovery paused: Error: EACCES.*context-junkie\.json/);
      } else assert.deepEqual(notices, [], profile);
      assert.deepEqual(readdirSync(agentDir).sort(), filesBefore);
      assert.equal(registrations, 0);
      assert.ok(sessionManager.getEntries().every(entry => entry.type !== "custom" || !entry.customType.startsWith("context-junkie.")));
    } finally {
      session.dispose();
      chmodSync(agentDir, 0o700);
      if (closedProject) chmodSync(project, 0o700);
      rmSync(lock, { recursive: true, force: true });
    }
  }
});

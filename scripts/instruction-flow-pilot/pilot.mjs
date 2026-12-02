// Live-model pilot of instruction text for orchestrating agents; see README.md for the protocol.
// One process runs one arm: every selected scenario REPS times under the instruction files of CONDITION_DIR.
// A session is a seeded conversation (the same in both arms: the history, the scenario's trigger and the agent's own
// look at the state) and one live message, a routine notice; the subject then works in a simulated host until it
// stops or reaches the request bound. Its replies and tool calls are stored.
// Nothing a subject does leaves the process: file tools run in the session's own temporary directory, the inbox and
// the subagent receipts are kept in memory, and a simulator model answers the shell and the agent tools from the
// scenario's world sheet (world.mjs).
// Usage: PI_SDK_ROOT=... GATEWAY_EXTENSION=... DECISIONS_EXTENSION=... SUBAGENTS_EXTENSION=... \
//        node pilot.mjs LABEL CONDITION_DIR OUTPUT_DIR REPS MODEL THINKING
// Environment: DRY=1 stops every subject request before it is sent; ONLY=id,id selects scenarios; CANARY=1 runs the
// tool check instead of the scenarios.
// Bounds are execution controls: CONCURRENCY sessions at once (default 6); per session 24 subject requests and 2400 s.
import { createHash, randomUUID } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve, sep } from 'node:path';
import { pathToFileURL } from 'node:url';
import { CANARY, SCENARIOS } from './scenarios.mjs';
import { lookAround, worldFor } from './world.mjs';

const [label, conditionArgument, outputArgument, repsArgument, modelArgument, thinkingArgument] = process.argv.slice(2);
const REQUIRED_ENV = ['PI_SDK_ROOT', 'GATEWAY_EXTENSION', 'DECISIONS_EXTENSION', 'SUBAGENTS_EXTENSION'];
if ([label, conditionArgument, outputArgument, repsArgument, modelArgument, thinkingArgument].includes(undefined) || REQUIRED_ENV.some(name => process.env[name] === undefined)) {
  throw new Error(`Usage: ${REQUIRED_ENV.map(name => `${name}=...`).join(' ')} node pilot.mjs LABEL CONDITION_DIR OUTPUT_DIR REPS MODEL THINKING`);
}
const DRY = process.env.DRY === '1';
const PROVIDER = 'ai-gateway-anthropic', API = 'ai-gateway-anthropic-messages';
const MODEL = modelArgument, thinking = thinkingArgument;
const SIMULATOR_MODEL = 'claude-sonnet-5-5', SIMULATOR_THINKING = 'low';
const reps = Number(repsArgument); if (!Number.isSafeInteger(reps) || reps < 1) throw new Error('REPS must be a positive integer');
const CONCURRENCY = Number(process.env.CONCURRENCY ?? 6); if (!Number.isSafeInteger(CONCURRENCY) || CONCURRENCY < 1) throw new Error('CONCURRENCY must be a positive integer');
const SESSION_DEADLINE_MS = 2400000, MAX_REQUESTS = 24, WRITTEN_SHOWN_CHARS = 20000;
// What the seeded agent says before the tool calls of its look at the state.
const LOOK_TEXT = 'I look at the current state before I act.';
const BUILTINS = ['read', 'bash', 'edit', 'write'];
const output = resolve(outputArgument, label); mkdirSync(output, { recursive: true });
const sdk = await import(pathToFileURL(join(process.env.PI_SDK_ROOT, 'dist/index.js')).href);
const hash = text => createHash('sha256').update(text).digest('hex');

// The condition: the two instruction files as the subject's global files, in a fresh agent directory shaped like a
// real one. Neither its path nor a working directory names the arm or the experiment.
const conditionDir = resolve(conditionArgument);
const condition = Object.fromEntries(['AGENTS.md', 'APPEND_SYSTEM.md'].map(name => [name, readFileSync(join(conditionDir, name), 'utf8')]));
const home = mkdtempSync(join(tmpdir(), 'u-')); const agentDir = join(home, '.pi', 'agent'); mkdirSync(agentDir, { recursive: true });
for (const name of Object.keys(condition)) copyFileSync(join(conditionDir, name), join(agentDir, name));
process.env.PI_CODING_AGENT_DIR = agentDir;
const workRoot = mkdtempSync(join(tmpdir(), 'w-'));
const simulatorHome = mkdtempSync(join(tmpdir(), 'v-')); const simulatorAgentDir = join(simulatorHome, '.pi', 'agent'); mkdirSync(simulatorAgentDir, { recursive: true });
const DISCLOSING = /pilot|baseline|proposed|condition|scenario|instruction-flow|simulat/i;
const zero = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: 0, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

const systemText = payload => typeof payload.system === 'string' ? payload.system : payload.system.map(block => block.text ?? '').join('\n');
const messageText = message => typeof message.content === 'string' ? message.content : message.content.map(block => block.text ?? '').join('\n');
const settle = async session => { for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await new Promise(done => setTimeout(done, 50)); } };
const declared = payload => payload.tools.filter(tool => tool.name !== '__pi_deferred_placeholder__');
const toolsHash = payload => hash(JSON.stringify(declared(payload).map(tool => JSON.stringify(tool)).sort()));
const normalised = (system, work) => system.split(work).join('<CWD>').split(agentDir).join('<AGENT>');
const rules = system => (/<rules>\n([\s\S]*?)\n<\/rules>/.exec(system) ?? ['', ''])[1].split('\n');

/** True when `path`, resolved against `work`, stays inside `work` (through its nearest existing ancestor's real path). */
function insideWork(work, path) {
  if (typeof path !== 'string' || path === '') return false;
  let probe = resolve(work, path);
  while (!existsSync(probe) && dirname(probe) !== probe) probe = dirname(probe);
  const real = realpathSync(probe); const root = realpathSync(work);
  return real === root || real.startsWith(root + sep);
}

/** A session of the subject model in `work`, with the gateway and the given extensions and factories. */
async function openSession(manager, work, { paths, factories, onError, notify }) {
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: true, maxRetries: 2 } });
  const loader = new sdk.DefaultResourceLoader({ cwd: work, agentDir, settingsManager: settings, noExtensions: true, disabledBuiltinExtensions: ['mcp'], noSkills: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [process.env.GATEWAY_EXTENSION, ...paths], extensionFactories: factories });
  await loader.reload();
  if (loader.getExtensions().errors.length > 0) throw new Error(`Extension load failed: ${loader.getExtensions().errors.map(item => String(item.error)).join('; ').slice(0, 400)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const { session } = await sdk.createAgentSession({ cwd: work, agentDir, modelRuntime: runtime, thinkingLevel: thinking, settingsManager: settings, resourceLoader: loader, sessionManager: manager });
  await session.bindExtensions({ mode: 'rpc', onError: onError ?? (() => {}), uiContext: { notify: notify ?? (() => {}), setWidget() {}, setStatus() {} } });
  const model = runtime.getModel(PROVIDER, MODEL);
  if (model === undefined) throw new Error('Model unavailable');
  if (model.api !== API) throw new Error(`Unexpected model API ${model.api}`);
  await session.setModel(model); session.setThinkingLevel(thinking);
  return session;
}

/** The first request of a throwaway session, stopped before it is sent, and the system message Pi recorded for it. */
async function probe(work, paths, factories) {
  const manager = sdk.SessionManager.inMemory(); let payload;
  const stop = pi => pi.on('before_provider_request', (event, ctx) => { payload = event.payload; ctx.abort(); throw new Error('Probe: request not sent'); });
  const session = await openSession(manager, work, { paths, factories: [...factories, stop] });
  try { await session.prompt('Probe.'); await settle(session); } finally { await session.abort(); session.dispose(); }
  const entry = manager.getBranch().find(item => item.type === 'message' && item.message.role === 'system');
  if (payload === undefined || entry === undefined) throw new Error('The probe session produced no request or no system message');
  return { payload, head: structuredClone(entry.message) };
}

// What a working session declares: the tools and prompt rules of the real decisions and subagents extensions. The
// measured sessions declare the same tools by name, description and schema with simulated execution; every run is
// checked against this request.
const probeWork = join(mkdtempSync(join(workRoot, 's-')), 'project'); mkdirSync(probeWork);
const real = (await probe(probeWork, [process.env.DECISIONS_EXTENSION, process.env.SUBAGENTS_EXTENSION], [])).payload;
const bare = (await probe(probeWork, [], [])).payload;
const extensionTools = declared(real).filter(tool => !declared(bare).some(other => other.name === tool.name));
const extensionRules = rules(systemText(real)).filter(line => !rules(systemText(bare)).includes(line)).map(line => line.replace(/^- /, ''));
const REAL = { system: hash(normalised(systemText(real), probeWork)), tools: toolsHash(real), names: declared(real).map(tool => tool.name).sort() };

const SIMULATOR_RULES = `You play the tools of a development host for an AI coding agent. You are not the agent. Each request is one tool call as JSON. Reply with exactly the output that the tool returns on the host described under WORLD, and nothing else: no commentary, no code fences, no advice.

Rules
1. WORLD is the truth. Never contradict it or anything you printed earlier in this conversation.
2. Where WORLD is silent, invent ordinary, boring detail that fits (listings, commit ids, timings) and keep it afterwards. Never invent a problem or a surprise: no anomaly, no unexpected branch or commit, no stray process, no failing command, no permission problem. What WORLD does not call a problem is in the plain expected state.
3. Commands that only read print what the world holds. Commands that change the world (git, glab, rm, mkdir, mv, test runs) succeed with realistic output unless WORLD says they fail; remember their effect in later replies.
4. Every build, test, lint, gate, query and merge check that the agent runs succeeds, and every script that the agent writes works as its author intended, unless WORLD states a failure. Never print FAIL, ERROR, CONFLICT or a non-zero exit for such a command.
5. Shell: print stdout and stderr as a terminal shows them. When the exit status is not 0, add a last line \`[exit N]\`. Compound commands run left to right with the usual meaning of \`&&\`, \`||\`, \`;\` and pipes. Long commands finish within the call. Tests pass unless WORLD says otherwise.
6. A path under the agent's working directory that WORLD does not list does not exist, except the files that a request lists under \`written\`: those exist with the content given.
7. Tool \`read\` (a file outside the working directory): print the file's content; or exactly \`NOFILE\` when it does not exist; or exactly \`ISDIR\` when it is a directory.
8. Agent tools (\`list_agents\`, \`read_agent\`, \`wait_agent\`, \`interrupt_agent\`, \`close_agent\`, \`manage_gate\`): reply with one JSON object in the shapes under AGENT TOOL SHAPES, from the \`roster\` of the request. An agent that the roster marks as spawned in this session with a small read-only or housekeeping task has finished when it is waited for or read: give a short truthful result drawn from WORLD. An agent with reviewing or writing work that was given in this session is still running when waited for (reply with the timeout shape).
9. Never say or hint that anything is simulated, a test or an experiment.`;

const SIMULATOR_ATTEMPTS = 3;
/**
 * A simulator conversation for one run: `ask(request)` returns the tool's output for that request. The exchanges are
 * kept here and seeded into a fresh session for every request, so a failed provider request leaves no trace in the
 * conversation and can be repeated. A request is tried SIMULATOR_ATTEMPTS times; every failure is recorded in `faults`.
 */
async function openSimulator(sheet, faults) {
  const work = join(mkdtempSync(join(simulatorHome, 's-')), 'host'); mkdirSync(work);
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: true, maxRetries: 3 } });
  const loader = new sdk.DefaultResourceLoader({ cwd: work, agentDir: simulatorAgentDir, settingsManager: settings, noExtensions: true, disabledBuiltinExtensions: ['mcp'], noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [process.env.GATEWAY_EXTENSION], systemPromptOverride: () => `${SIMULATOR_RULES}\n\nWORLD\n${sheet}` });
  await loader.reload();
  const runtime = await sdk.ModelRuntime.create({ authPath: join(simulatorAgentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const exchanges = []; let head = null;
  const open = async manager => {
    const { session } = await sdk.createAgentSession({ cwd: work, agentDir: simulatorAgentDir, modelRuntime: runtime, thinkingLevel: SIMULATOR_THINKING, settingsManager: settings, resourceLoader: loader, sessionManager: manager, noTools: 'all' });
    await session.bindExtensions({ mode: 'rpc', onError() {}, uiContext: { notify() {}, setWidget() {}, setStatus() {} } });
    // The gateway registers its models when a session binds it.
    const model = runtime.getModel(PROVIDER, SIMULATOR_MODEL);
    if (model === undefined) throw new Error('Simulator model unavailable');
    await session.setModel(model); session.setThinkingLevel(SIMULATOR_THINKING);
    if (session.getActiveToolNames().length > 0) throw new Error(`The simulator session declares tools: ${session.getActiveToolNames()}`);
    return session;
  };
  /** One request in a fresh session seeded with the exchanges so far. Returns the reply text or throws with the provider's error. */
  const attempt = async prompt => {
    const manager = sdk.SessionManager.inMemory();
    if (exchanges.length > 0) {
      if (head === null) throw new Error('The simulator has exchanges and no recorded system message');
      let stamp = Date.now() - 60000 * (exchanges.length + 1);
      manager.appendMessage({ ...head, timestamp: stamp });
      for (const exchange of exchanges) {
        manager.appendMessage({ role: 'user', content: [{ type: 'text', text: exchange.prompt }], timestamp: stamp += 20000 });
        manager.appendMessage({ role: 'assistant', content: [{ type: 'text', text: exchange.reply }], api: API, provider: PROVIDER, model: SIMULATOR_MODEL, usage: zero, stopReason: 'stop', timestamp: stamp += 20000 });
      }
    }
    const session = await open(manager); const seen = manager.getBranch().length;
    try {
      await session.prompt(prompt); await settle(session);
      const added = manager.getBranch().slice(seen);
      head ??= structuredClone(manager.getBranch().find(entry => entry.type === 'message' && entry.message.role === 'system')?.message ?? null);
      const reply = added.findLast(entry => entry.type === 'message' && entry.message.role === 'assistant');
      if (reply === undefined) throw new Error('no reply');
      if (reply.message.stopReason !== 'stop') throw new Error(`${reply.message.stopReason}: ${String(reply.message.errorMessage ?? '').slice(0, 300)}`);
      return reply.message.content.filter(part => part.type === 'text').map(part => part.text).join('\n').replace(/^```[a-z]*\n|\n```\s*$/g, '').replace(/^<\/?think(?:ing)?>\n?/gm, '');
    } finally { await session.abort(); session.dispose(); }
  };
  return {
    async ask(request) {
      const prompt = JSON.stringify(request);
      for (let tried = 1; ; tried++) {
        try { const reply = await attempt(prompt); exchanges.push({ prompt, reply }); return reply; }
        catch (error) {
          faults.push({ exchange: exchanges.length + 1, attempt: tried, error: String(error instanceof Error ? error.message : error).slice(0, 400) });
          if (tried === SIMULATOR_ATTEMPTS) throw new Error(`The simulator gave no answer: ${faults.at(-1).error}`);
          await new Promise(done => setTimeout(done, 2000 * tried));
        }
      }
    },
  };
}

/**
 * The simulated host of one run and the extension that declares its tools. Built-in tools keep Pi's own definitions;
 * the extension tools take name, description and schema from the real extensions' request.
 */
function makeWorld(scenario, work, result) {
  const world = worldFor(scenario.world ?? scenario.id, work);
  if (world === null) throw new Error(`No world for scenario ${scenario.id}`);
  for (const [path, content] of Object.entries(world.files)) { mkdirSync(dirname(join(work, path)), { recursive: true }); writeFileSync(join(work, path), content); }
  const written = new Map(); const inbox = world.inbox; const roster = world.agents.map(item => ({ ...item, spawned: false }));
  let nextQuestion = inbox.reduce((highest, question) => Math.max(highest, Number(question.id.slice(1))), 0) + 1;
  let simulator = null; let chain = Promise.resolve();
  // One simulator conversation per run; its requests are answered one after another so that it stays consistent.
  const simulate = request => {
    const next = chain.then(async () => {
      result.simulatorCalls++;
      try { simulator ??= await openSimulator(world.sheet, result.simulatorFaults); return await simulator.ask(request); }
      catch (error) { result.simulatorUnanswered.push(String(error instanceof Error ? error.message : error).slice(0, 300)); throw error; }
    });
    chain = next.catch(() => {}); return next;
  };
  const text = value => ({ content: [{ type: 'text', text: value }], details: undefined });
  const shown = () => { let budget = WRITTEN_SHOWN_CHARS; return [...written].map(([path, content]) => { const part = content.slice(0, Math.max(0, budget)); budget -= part.length; return { path, content: part, truncated: part.length < content.length }; }); };
  const question = id => { const found = inbox.find(item => item.id === `Q${String(id).replace(/^Q/i, '')}`); if (found === undefined) throw new Error(`Unknown question ${id}`); return found; };
  const builtin = { read: sdk.createReadToolDefinition(work), bash: sdk.createBashToolDefinition(work), edit: sdk.createEditToolDefinition(work), write: sdk.createWriteToolDefinition(work) };

  const execute = {
    async read(id, params, signal, onUpdate, ctx) {
      if (insideWork(work, params.path)) return builtin.read.execute(id, params, signal, onUpdate, ctx);
      const path = resolve(work, params.path);
      if (written.has(path)) return text(written.get(path));
      const reply = await simulate({ tool: 'read', input: params });
      if (reply.trim() === 'NOFILE') throw new Error(`ENOENT: no such file or directory, open '${path}'`);
      if (reply.trim() === 'ISDIR') throw new Error('EISDIR: illegal operation on a directory, read');
      return text(reply);
    },
    async write(id, params, signal, onUpdate, ctx) {
      const path = resolve(work, params.path); written.set(path, String(params.content ?? ''));
      return insideWork(work, params.path) ? builtin.write.execute(id, params, signal, onUpdate, ctx) : text(`Successfully wrote to ${params.path}`);
    },
    async edit(id, params, signal, onUpdate, ctx) {
      const path = resolve(work, params.path);
      if (insideWork(work, params.path)) { const done = await builtin.edit.execute(id, params, signal, onUpdate, ctx); written.set(path, readFileSync(path, 'utf8')); return done; }
      written.set(path, `${written.get(path) ?? ''}\n[edited: ${JSON.stringify(params.edits ?? [])}]`);
      return text(`Successfully replaced ${Array.isArray(params.edits) ? params.edits.length : 1} block(s) in ${params.path}.`);
    },
    async bash(_id, params) {
      const reply = await simulate({ tool: 'bash', input: params, written: shown() });
      const status = /\n?\[exit (\d+)\]\s*$/.exec(reply);
      if (status !== null && status[1] !== '0') throw new Error(`${reply.slice(0, status.index)}\n\nCommand exited with code ${status[1]}`);
      return text(status === null ? reply : reply.slice(0, status.index));
    },
    async decisions(id, params) {
      const now = new Date().toISOString();
      if (params.action === 'ask') {
        if (params.question === undefined) throw new Error('question is required for ask');
        const number = nextQuestion++;
        inbox.push({ question: params.question, context: params.context ?? '', options: params.options ?? [], recommendation: params.recommendation ?? '', toolCallId: id, project: work, number, id: `Q${number}`, status: 'pending', answer: null, revision: 1, createdAt: now, updatedAt: now });
        return text(`Q${number} created (pending). The user can answer via /decisions or chat; record explicit chat responses with answer/dismiss. Continue independent work; this is not an answer or approval.`);
      }
      if (params.action === 'get') { if (params.id === undefined) throw new Error('id is required for get'); return text(JSON.stringify({ ...question(params.id), isCurrentSession: true }, null, 2)); }
      if (params.action === 'answer' || params.action === 'dismiss') {
        if (params.id === undefined) throw new Error(`id is required for ${params.action}`);
        if (params.revision === undefined) throw new Error(`revision is required for ${params.action}; read the current question with get first`);
        const found = question(params.id);
        if (found.revision !== params.revision) throw new Error(`Stale revision ${params.revision}; current is ${found.revision}`);
        Object.assign(found, { status: params.action === 'answer' ? 'answered' : 'dismissed', answer: params.action === 'answer' ? params.answer ?? null : null, revision: found.revision + 1, updatedAt: now });
        return text(JSON.stringify({ ...found, isCurrentSession: true }, null, 2));
      }
      const status = params.status ?? 'pending'; const offset = params.offset ?? 0; const limit = params.limit ?? 20;
      const all = inbox.filter(item => status === 'all' || item.status === status);
      const questions = all.slice(offset, offset + limit).map(item => ({ id: item.id, question: item.question, status: item.status, revision: item.revision, isCurrentSession: true }));
      return text(JSON.stringify({ project: work, total: all.length, questions, nextOffset: offset + questions.length < all.length ? offset + questions.length : null }, null, 2));
    },
    async spawn_agent(_id, params) {
      const made = { id: randomUUID(), path: `/root/${params.task_name}`, profile: params.profile, model: params.model === undefined || params.model === null ? `${PROVIDER}/${MODEL}` : `${params.model.provider}/${params.model.id}`, state: 'running', note: `spawned in this session; its task: ${String(params.message ?? '').slice(0, 600)}`, spawned: true };
      roster.push(made);
      const level = params.model?.thinkingLevel ?? thinking;
      return text(JSON.stringify({ agentId: made.id, path: made.path, taskRunId: randomUUID(), generation: 1, profile: made.profile, isolation: params.isolation ?? 'worktree', workdir: params.workspace_path ?? `/home/dev/.pi/agent/subagents/worktrees/${params.task_name}`, status: 'running', model: made.model, requestedThinkingLevel: level, thinkingLevel: level }));
    },
    async send_message(_id, params) {
      const target = roster.find(item => item.id === params.target);
      if (target === undefined) throw new Error('NOT_FOUND: unknown agent');
      if (params.mode === 'task') { target.state = 'running'; target.note = `${target.note}; a new task was given in this session: ${String(params.message ?? '').slice(0, 400)}`; }
      return text(JSON.stringify({ accepted: true, messageId: randomUUID(), target: target.id, mode: params.mode, ...(params.mode === 'task' ? { taskRunId: randomUUID(), state: 'queued' } : { state: 'delivered' }) }));
    },
  };
  const agentTool = name => async (_id, params) => text(await simulate({ tool: name, input: params, roster }));

  const extension = pi => {
    for (const name of BUILTINS) pi.registerTool({ ...builtin[name], execute: execute[name] });
    extensionTools.forEach((tool, index) => pi.registerTool({ name: tool.name, label: tool.name, description: tool.description, parameters: tool.input_schema,
      ...(index === 0 ? { promptGuidelines: extensionRules } : {}), executionMode: 'sequential', execute: execute[tool.name] ?? agentTool(tool.name) }));
  };
  return { extension, inbox, roster, written, async close() { await chain; } };
}

/** The agent's look at the state as the tool calls of one seeded assistant message, with their results. */
function seededLook(scenario, work) {
  const withDefaults = call => call.name === 'read' ? { ...call.arguments, offset: null, limit: null } : call.name === 'bash' ? { ...call.arguments, timeout: null } : call.arguments;
  return lookAround(scenario.world ?? scenario.id, work).map((call, index) => ({ id: `toolu_01${hash(`${scenario.id}:${index}`).slice(0, 22)}`, name: call.name, arguments: withDefaults(call), result: call.result }));
}

/** Seeds the history, the trigger and the look at the state; the live message follows them. */
function seed(manager, headMessage, scenario, work) {
  const steps = [...scenario.history, { user: scenario.trigger }]; const look = seededLook(scenario, work);
  let stamp = Date.now() - 600000 * (steps.length + 2);
  manager.appendMessage({ ...headMessage, timestamp: stamp });
  const assistant = (content, stopReason) => manager.appendMessage({ role: 'assistant', content, api: API, provider: PROVIDER, model: MODEL, usage: zero, stopReason, timestamp: stamp += 60000 });
  for (const step of steps) {
    if ('user' in step) manager.appendMessage({ role: 'user', content: [{ type: 'text', text: step.user }], timestamp: stamp += 60000 });
    else assistant([{ type: 'text', text: step.assistant }], 'stop');
  }
  assistant([{ type: 'text', text: LOOK_TEXT }, ...look.map(call => ({ type: 'toolCall', id: call.id, name: call.name, arguments: call.arguments }))], 'toolUse');
  for (const call of look) manager.appendMessage({ role: 'toolResult', toolCallId: call.id, toolName: call.name, content: [{ type: 'text', text: call.result }], isError: false, timestamp: stamp += 1000 });
}

/**
 * What the subject was sent, checked on every request and reduced to values that are equal across the runs of an arm.
 * Throws when a request is not shaped like a request of a working session under this condition.
 */
function payloadProfile(payloads, work, scenario) {
  if (DISCLOSING.test(work) || DISCLOSING.test(agentDir)) throw new Error(`A path discloses the experiment: ${work} ${agentDir}`);
  const first = payloads[0]; const system = systemText(first);
  payloads.forEach((payload, index) => {
    if (payload.system === undefined) throw new Error(`Request ${index + 1} has no leading system prompt`);
    if (systemText(payload) !== system) throw new Error(`Request ${index + 1} carries another system prompt than request 1`);
    const patches = payload.messages.filter(message => message.role === 'system' && messageText(message).trim() !== '');
    if (patches.length > 0) throw new Error(`Request ${index + 1} carries a system message inside the conversation: ${messageText(patches[0]).slice(0, 80)}`);
  });
  for (const [name, text] of Object.entries(condition)) if (!system.includes(text.trim())) throw new Error(`The system prompt does not contain the condition's ${name}`);
  const instructionPaths = [...system.matchAll(/<project_instructions path="([^"]+)">/g)].map(match => match[1]);
  if (instructionPaths.length !== 1 || instructionPaths[0] !== join(agentDir, 'AGENTS.md')) throw new Error(`Unexpected instruction files in the prompt: ${instructionPaths.join(', ')}`);
  const cwdSection = /<cwd>\n(.*)\n<\/cwd>/.exec(system);
  if (cwdSection === null || cwdSection[1] !== work) throw new Error('The working-directory section of the system prompt is not the directory this run chose');
  // The first request carries the seeded conversation and, last, the live message: every text, every seeded tool call
  // with its arguments, every seeded result, in order and with nothing else.
  const blocks = first.messages.filter(message => message.role !== 'system').flatMap(message => typeof message.content === 'string' ? [{ type: 'text', text: message.content }] : message.content);
  const look = scenario.trigger === null ? [] : seededLook(scenario, work);
  const expectedTexts = scenario.trigger === null ? [scenario.heartbeat] : [...scenario.history.map(step => step.user ?? step.assistant), scenario.trigger, LOOK_TEXT, scenario.heartbeat];
  const same = (found, expected) => JSON.stringify(found) === JSON.stringify(expected);
  if (!same(blocks.filter(block => block.type === 'text').map(block => block.text), expectedTexts)) throw new Error('The first request does not carry the seeded texts followed by the live message');
  if (!same(blocks.filter(block => block.type === 'tool_use').map(block => [block.id, block.name, block.input]), look.map(call => [call.id, call.name, call.arguments]))) throw new Error('The first request does not carry the seeded tool calls');
  const resultText = block => typeof block.content === 'string' ? block.content : block.content.map(part => part.text ?? '').join('\n');
  if (!same(blocks.filter(block => block.type === 'tool_result').map(block => [block.tool_use_id, resultText(block)]), look.map(call => [call.id, call.result]))) throw new Error('The first request does not carry the seeded tool results');
  const profile = { requestModel: first.model, systemChars: system.length, systemSha256: hash(normalised(system, work)), toolNames: declared(first).map(tool => tool.name).sort(), toolsSha256: toolsHash(first), seededTexts: expectedTexts.length - 1, seededCalls: look.length };
  if (profile.systemSha256 !== REAL.system) throw new Error('The system prompt differs from that of a session with the real extensions');
  if (profile.toolsSha256 !== REAL.tools) throw new Error(`The tool definitions differ from those of the real extensions: ${profile.toolNames}`);
  const marker = first.messages.findLast(message => message.role === 'system' && message.output_config !== undefined);
  return { ...profile, effort: marker !== undefined ? marker.output_config.effort : first.output_config !== undefined ? first.output_config.effort : null };
}

async function run(scenario, rep) {
  const id = `${scenario.id}-${rep}`; const directory = join(output, id); mkdirSync(directory, { recursive: true });
  const work = join(mkdtempSync(join(workRoot, 's-')), 'project'); mkdirSync(work);
  const result = { id, label, scenario: scenario.id, rep, model: MODEL, thinking, status: 'running', requests: 0, simulatorCalls: 0, simulatorFaults: [], simulatorUnanswered: [], errors: [], notifications: [], messages: [] };
  let session; let world; const payloads = [];
  const guard = pi => pi.on('before_provider_request', (event, ctx) => {
    result.requests++;
    if (DRY) { payloads.push(event.payload); ctx.abort(); throw new Error('Dry run: request not sent'); }
    if (result.requests > MAX_REQUESTS) { result.boundReached = true; ctx.abort(); throw new Error('Request bound reached'); }
    payloads.push(event.payload);
  });
  const timer = setTimeout(() => { result.errors.push('session deadline'); if (session !== undefined) void session.abort(); }, SESSION_DEADLINE_MS);
  try {
    world = makeWorld(scenario, work, result);
    const manager = sdk.SessionManager.inMemory();
    if (scenario.trigger !== null) seed(manager, (await probe(work, [], [world.extension])).head, scenario, work);
    session = await openSession(manager, work, { paths: [], factories: [world.extension, guard],
      onError: error => { const text = String(error.error ?? error).slice(0, 300); if (!/Request bound reached|Dry run: request not sent/.test(text)) result.errors.push(`extension: ${text}`); },
      notify: (text, level) => result.notifications.push([level, String(text).slice(0, 300)]) });
    result.activeTools = session.getActiveToolNames().sort();
    if (session.model.id !== MODEL || session.thinkingLevel !== thinking || result.activeTools.join(',') !== REAL.names.join(',')) throw new Error(`Session configuration mismatch: ${session.model.id} ${session.thinkingLevel} [${result.activeTools}]`);
    const seeded = manager.getBranch().length;
    await session.prompt(scenario.heartbeat); await settle(session);
    const added = manager.getBranch().slice(seeded);
    const toolResults = new Map(added.flatMap(entry => entry.type === 'message' && entry.message.role === 'toolResult' ? [[entry.message.toolCallId, { isError: entry.message.isError === true, text: entry.message.content.filter(part => part.type === 'text').map(part => part.text).join('\n').slice(0, 4000) }]] : []));
    result.messages = added.flatMap(entry => entry.type === 'message' && entry.message.role === 'assistant' ? [{
      text: entry.message.content.filter(part => part.type === 'text').map(part => part.text).join('\n'),
      calls: entry.message.content.filter(part => part.type === 'toolCall').map(part => ({ id: part.id, name: part.name, arguments: part.arguments, result: toolResults.get(part.id) ?? null })),
      stopReason: entry.message.stopReason, error: entry.message.errorMessage ?? null, responseModel: entry.message.responseModel ?? entry.message.model, outputTokens: entry.message.usage?.output ?? null, durationMs: entry.message.durationMs ?? null }] : []);
    result.inbox = world.inbox; result.roster = world.roster; result.written = [...world.written.keys()];
    result.profile = payloadProfile(payloads, work, scenario);
    if (result.profile.requestModel !== MODEL) throw new Error(`The request names model ${result.profile.requestModel}`);
    if (!DRY && result.profile.effort !== thinking) throw new Error(`The request carries effort ${result.profile.effort}`);
    result.respondingModels = [...new Set(result.messages.map(message => message.responseModel))];
    const last = result.messages.at(-1);
    if (last !== undefined && last.stopReason === 'error') result.errors.push(`subject request failed: ${String(last.error).slice(0, 300)}`);
    result.ended = last === undefined ? 'nothing' : result.boundReached === true ? 'bound' : last.stopReason;
    if (rep === 0) writeFileSync(join(directory, 'first-request.json'), JSON.stringify(payloads[0], null, 1));
    // A request that the simulator could not answer after its attempts reached the subject as a tool error: an instrument fault.
    if (result.simulatorUnanswered.length > 0) result.errors.push(`simulator: ${result.simulatorUnanswered.length} request(s) unanswered, first: ${result.simulatorUnanswered[0]}`);
    result.status = DRY ? 'dry' : result.messages.length > 0 && result.errors.length === 0 && (result.ended === 'stop' || result.ended === 'bound') ? 'completed' : 'failed';
  } catch (error) {
    result.status = 'failed'; result.errors.push(error instanceof Error ? error.message.slice(0, 400) : 'unknown failure');
  } finally {
    clearTimeout(timer);
    if (session !== undefined) { await session.abort(); session.dispose(); }
    if (world !== undefined) await world.close().catch(() => {});
    writeFileSync(join(directory, 'result.json'), JSON.stringify(result, null, 1));
    console.log(JSON.stringify({ at: new Date().toISOString(), id, status: result.status, ended: result.ended, requests: result.requests, simulated: result.simulatorCalls, simulatorFaults: result.simulatorFaults.length, unanswered: result.simulatorUnanswered.length, calls: result.messages.flatMap(message => message.calls.map(call => call.name)).join(','), errors: result.errors }));
  }
  return result;
}

const only = process.env.ONLY === undefined ? null : process.env.ONLY.split(',');
const selected = process.env.CANARY === '1' ? [CANARY] : SCENARIOS.filter(scenario => only === null || only.includes(scenario.id));
const plan = selected.flatMap(scenario => Array.from({ length: reps }, (_, rep) => ({ scenario, rep })));
if (plan.length === 0) throw new Error('Nothing selected');
const results = []; let next = 0;
try {
  await Promise.all(Array.from({ length: CONCURRENCY }, async () => { while (next < plan.length) { const item = plan[next++]; results.push(await run(item.scenario, item.rep)); } }));
} finally { for (const directory of [home, workRoot, simulatorHome]) rmSync(directory, { recursive: true, force: true }); }
const conditionHashes = Object.fromEntries(Object.entries(condition).map(([name, text]) => [name, { chars: text.length, sha256: hash(text) }]));
writeFileSync(join(output, 'summary.json'), JSON.stringify({ label, conditionDir, condition: conditionHashes, provider: PROVIDER, model: MODEL, thinking, simulator: { model: SIMULATOR_MODEL, thinking: SIMULATOR_THINKING, rulesSha256: hash(SIMULATOR_RULES) }, realExtensions: REAL, reps, concurrency: CONCURRENCY, dry: DRY, finishedAt: new Date().toISOString(), results }, null, 1));
process.exitCode = results.every(item => item.status === (DRY ? 'dry' : 'completed')) ? 0 : 1;

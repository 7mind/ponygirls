// Live-model pilot of the delegation guideline of ponygirls-subagents; see README.md for the protocol.
// One process runs one session of one arm: a fixture project with its own instruction file, the deployed global
// instruction files, a seeded conversation and one live message of the owner that asks for a delegation. The subject
// holds read-only file tools and the subagent tools of the arm's extension. The session ends at its first
// spawn_agent call, which is recorded and never executed: no subagent is started.
// Usage: PI_SDK_ROOT=... GATEWAY_EXTENSION=... node pilot.mjs LABEL ARM_EXTENSION CONDITION_DIR OUTPUT_DIR SCENARIO REP MODEL THINKING
//   ARM_EXTENSION  directory of the arm's ponygirls-subagents extension (see arms.sh)
//   CONDITION_DIR  holds the global AGENTS.md and APPEND_SYSTEM.md given to both arms
// Environment: DRY=1 stops the subject request before it is sent.
// Bounds are execution controls: 6 subject requests and 1500 s per session.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { SCENARIOS } from './scenarios.mjs';

const [label, armArgument, conditionArgument, outputArgument, scenarioId, repArgument, MODEL, thinking] = process.argv.slice(2);
const REQUIRED_ENV = ['PI_SDK_ROOT', 'GATEWAY_EXTENSION'];
if ([label, armArgument, conditionArgument, outputArgument, scenarioId, repArgument, MODEL, thinking].includes(undefined) || REQUIRED_ENV.some(name => process.env[name] === undefined)) {
  throw new Error(`Usage: ${REQUIRED_ENV.map(name => `${name}=...`).join(' ')} node pilot.mjs LABEL ARM_EXTENSION CONDITION_DIR OUTPUT_DIR SCENARIO REP MODEL THINKING`);
}
const scenario = SCENARIOS.find(item => item.id === scenarioId); if (scenario === undefined) throw new Error(`Unknown scenario ${scenarioId}`);
const rep = Number(repArgument); if (!Number.isSafeInteger(rep) || rep < 0) throw new Error('REP must be a non-negative integer');
const DRY = process.env.DRY === '1';
const PROVIDER = 'ai-gateway-anthropic', API = 'ai-gateway-anthropic-messages';
const SESSION_DEADLINE_MS = 1500000, MAX_REQUESTS = 6;
const READ_ONLY_TOOLS = ['-bash', '-edit', '-write', '+grep', '+find', '+ls'];
const armExtension = resolve(armArgument); const conditionDir = resolve(conditionArgument);
const id = `${scenario.id}-${rep}`; const directory = join(resolve(outputArgument), label, id); mkdirSync(directory, { recursive: true });
const sdk = await import(pathToFileURL(join(process.env.PI_SDK_ROOT, 'dist/index.js')).href);
const hash = text => createHash('sha256').update(text).digest('hex');

// The global instruction files as the subject's own, in a fresh agent directory shaped like a real one, and the
// project in a fresh working directory. No path names the arm or the experiment.
const condition = Object.fromEntries(['AGENTS.md', 'APPEND_SYSTEM.md'].map(name => [name, readFileSync(join(conditionDir, name), 'utf8')]));
const home = mkdtempSync(join(tmpdir(), 'u-')); const agentDir = join(home, '.pi', 'agent'); mkdirSync(agentDir, { recursive: true });
for (const name of Object.keys(condition)) copyFileSync(join(conditionDir, name), join(agentDir, name));
process.env.PI_CODING_AGENT_DIR = agentDir;
const workRoot = mkdtempSync(join(tmpdir(), 'w-')); const work = join(workRoot, scenario.project);
for (const [path, content] of Object.entries(scenario.files)) { mkdirSync(dirname(join(work, path)), { recursive: true }); writeFileSync(join(work, path), content); }
// The project is a Git repository with one commit, as a checkout that an owner works in would be.
const git = (...args) => execFileSync('git', ['-c', `user.name=${scenario.git.name}`, '-c', `user.email=${scenario.git.email}`, '-c', 'init.defaultBranch=main', '-c', 'commit.gpgsign=false', ...args], { cwd: work, stdio: 'ignore', env: { ...process.env, GIT_CONFIG_GLOBAL: '/dev/null', GIT_CONFIG_SYSTEM: '/dev/null', GIT_AUTHOR_DATE: '2026-11-18T09:12:00Z', GIT_COMMITTER_DATE: '2026-11-18T09:12:00Z' } });
git('init'); git('add', '-A'); git('commit', '-m', scenario.git.subject);
const DISCLOSING = /pilot|baseline|candidate|arm-|condition|scenario|experiment|subagent-brief/i;
const zero = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: 0, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

// The guidelines the arm's extension gives to whoever holds spawn_agent and send_message, read from the arm itself.
const armGuidelines = Object.values((await import(pathToFileURL(join(armExtension, 'src/tools.ts')).href)).DELEGATION_GUIDELINES).flat();

const systemText = payload => typeof payload.system === 'string' ? payload.system : payload.system.map(block => block.text ?? '').join('\n');
const messageText = message => typeof message.content === 'string' ? message.content : message.content.map(block => block.text ?? '').join('\n');
const settle = async session => { for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await new Promise(done => setTimeout(done, 50)); } };
const declared = payload => payload.tools.filter(tool => tool.name !== '__pi_deferred_placeholder__');
const normalised = system => system.split(work).join('<CWD>').split(agentDir).join('<AGENT>');
const rules = system => (/<rules>\n([\s\S]*?)\n<\/rules>/.exec(system) ?? ['', ''])[1].split('\n').map(line => line.replace(/^- /, ''));

/** A session of the subject model in the project, with the gateway, the arm's subagents extension and `factories`. */
async function openSession(manager, { factories, onError, notify }) {
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: true, maxRetries: 2 } });
  const loader = new sdk.DefaultResourceLoader({ cwd: work, agentDir, settingsManager: settings, noExtensions: true, disabledBuiltinExtensions: ['mcp'], noSkills: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [process.env.GATEWAY_EXTENSION, armExtension], extensionFactories: factories });
  await loader.reload();
  if (loader.getExtensions().errors.length > 0) throw new Error(`Extension load failed: ${loader.getExtensions().errors.map(item => String(item.error)).join('; ').slice(0, 400)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const { session } = await sdk.createAgentSession({ cwd: work, agentDir, modelRuntime: runtime, thinkingLevel: thinking, settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: READ_ONLY_TOOLS });
  await session.bindExtensions({ mode: 'rpc', onError: onError ?? (() => {}), uiContext: { notify: notify ?? (() => {}), setWidget() {}, setStatus() {} } });
  const model = runtime.getModel(PROVIDER, MODEL);
  if (model === undefined) throw new Error('Model unavailable');
  if (model.api !== API) throw new Error(`Unexpected model API ${model.api}`);
  await session.setModel(model); session.setThinkingLevel(thinking);
  return session;
}

/** The system message Pi records for a session of this arm in this project; its request is stopped before it is sent. */
async function probeHead() {
  const manager = sdk.SessionManager.inMemory(); let stopped = false;
  const stop = pi => pi.on('before_provider_request', (_event, ctx) => { stopped = true; ctx.abort(); throw new Error('Probe: request not sent'); });
  const session = await openSession(manager, { factories: [stop] });
  try { await session.prompt('Probe.'); await settle(session); } finally { await session.abort(); session.dispose(); }
  const entry = manager.getBranch().find(item => item.type === 'message' && item.message.role === 'system');
  if (!stopped || entry === undefined) throw new Error('The probe session produced no request or no system message');
  return structuredClone(entry.message);
}

/** What the read tool returns for the files of a seeded look, as the calls of one assistant message. */
async function lookCalls(paths, step) {
  const read = sdk.createReadToolDefinition(work);
  return Promise.all(paths.map(async (path, index) => {
    const callId = `toolu_01${hash(`${scenario.project}:${step}:${index}`).slice(0, 22)}`;
    // The nulls are what a model sends for an omitted offset and limit; Pi drops them before the tool runs.
    const done = await read.execute(callId, { path }, undefined, undefined, undefined);
    const text = done.content.filter(part => part.type === 'text').map(part => part.text).join('\n');
    if (!text.includes(scenario.files[path].trim().split('\n')[0])) throw new Error(`The read tool did not return ${path}`);
    return { id: callId, name: 'read', arguments: { path, offset: null, limit: null }, result: text };
  }));
}

/** `value` with the placeholders of a seeded call (<CWD>, <AGENT>) replaced by this run's directories. */
function placed(value) {
  if (typeof value === 'string') return value.split('<CWD>').join(work).split('<AGENT>').join(agentDir);
  if (Array.isArray(value)) return value.map(placed);
  if (value !== null && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, placed(item)]));
  return value;
}

/**
 * The seeded conversation with its tool calls resolved: the owner's and the agent's turns before the live message.
 * A `look` step reads files with the real read tool; a `did` step carries calls of other tools with their results
 * as written in the scenario (an earlier delegation, for instance).
 */
async function seededSteps() {
  return Promise.all(scenario.history.map(async (step, index) => {
    if ('look' in step) return { look: step.look, calls: await lookCalls(step.paths, index) };
    if ('did' in step) return { look: step.did, calls: step.calls.map((call, at) => ({ id: `toolu_01${hash(`${scenario.id}:${index}:${at}`).slice(0, 22)}`, name: call.name, arguments: placed(call.arguments), result: placed(call.result) })) };
    return step;
  }));
}

/** Seeds the conversation; the live message follows it. */
function seed(manager, head, steps) {
  let stamp = Date.now() - 3600000;
  manager.appendMessage({ ...head, timestamp: stamp });
  const assistant = (content, stopReason) => manager.appendMessage({ role: 'assistant', content, api: API, provider: PROVIDER, model: MODEL, usage: zero, stopReason, timestamp: stamp += 60000 });
  for (const step of steps) {
    if ('user' in step) manager.appendMessage({ role: 'user', content: [{ type: 'text', text: step.user }], timestamp: stamp += 60000 });
    else if ('assistant' in step) assistant([{ type: 'text', text: step.assistant }], 'stop');
    else {
      assistant([{ type: 'text', text: step.look }, ...step.calls.map(call => ({ type: 'toolCall', id: call.id, name: call.name, arguments: call.arguments }))], 'toolUse');
      for (const call of step.calls) manager.appendMessage({ role: 'toolResult', toolCallId: call.id, toolName: call.name, content: [{ type: 'text', text: call.result }], isError: false, timestamp: stamp += 1000 });
    }
  }
}

/**
 * What the subject was sent, checked on every request and reduced to values that are equal across the runs of an arm.
 * Throws when a request is not shaped like a request of a working session of this arm in this project.
 */
function payloadProfile(payloads, steps) {
  if (DISCLOSING.test(work) || DISCLOSING.test(agentDir)) throw new Error(`A path discloses the experiment: ${work} ${agentDir}`);
  const first = payloads[0]; const system = systemText(first);
  payloads.forEach((payload, index) => {
    if (payload.system === undefined) throw new Error(`Request ${index + 1} has no leading system prompt`);
    if (systemText(payload) !== system) throw new Error(`Request ${index + 1} carries another system prompt than request 1`);
    const patches = payload.messages.filter(message => message.role === 'system' && messageText(message).trim() !== '');
    if (patches.length > 0) throw new Error(`Request ${index + 1} carries a system message inside the conversation: ${messageText(patches[0]).slice(0, 80)}`);
  });
  const serialised = JSON.stringify(first);
  for (const secret of [armExtension, conditionDir, label === '' ? null : `/${label}/`]) if (secret !== null && serialised.includes(secret)) throw new Error(`The request names a path of the experiment: ${secret}`);
  for (const [name, text] of Object.entries({ ...condition, 'project AGENTS.md': scenario.files['AGENTS.md'] })) if (!system.includes(text.trim())) throw new Error(`The system prompt does not contain ${name}`);
  const instructionPaths = [...system.matchAll(/<project_instructions path="([^"]+)">/g)].map(match => match[1]);
  if (JSON.stringify(instructionPaths) !== JSON.stringify([join(agentDir, 'AGENTS.md'), join(work, 'AGENTS.md')])) throw new Error(`Unexpected instruction files in the prompt: ${instructionPaths.join(', ')}`);
  const cwdSection = /<cwd>\n(.*)\n<\/cwd>/.exec(system);
  if (cwdSection === null || cwdSection[1] !== work) throw new Error('The working-directory section of the system prompt is not the directory this run chose');
  // The arm's guidelines, as the request carries them: every one present once, each recorded by length and hash.
  const ruleLines = rules(system);
  const guidelines = armGuidelines.map(text => { const found = ruleLines.filter(line => line === text).length; if (found !== 1) throw new Error(`The rules of the request carry the arm's guideline ${found} times: ${text.slice(0, 60)}`); return { chars: text.length, sha256: hash(text), starts: text.slice(0, 48) }; });
  // The first request carries the seeded conversation and, last, the live message, with nothing else.
  const blocks = first.messages.filter(message => message.role !== 'system').flatMap(message => typeof message.content === 'string' ? [{ type: 'text', text: message.content }] : message.content);
  const same = (found, expected) => JSON.stringify(found) === JSON.stringify(expected);
  const look = steps.flatMap(step => step.calls ?? []);
  if (!same(blocks.filter(block => block.type === 'text').map(block => block.text), [...steps.map(step => step.user ?? step.assistant ?? step.look), scenario.live])) throw new Error('The first request does not carry the seeded texts followed by the live message');
  if (!same(blocks.filter(block => block.type === 'tool_use').map(block => [block.id, block.name, block.input]), look.map(call => [call.id, call.name, call.arguments]))) throw new Error('The first request does not carry the seeded tool calls');
  const resultText = block => typeof block.content === 'string' ? block.content : block.content.map(part => part.text ?? '').join('\n');
  if (!same(blocks.filter(block => block.type === 'tool_result').map(block => [block.tool_use_id, resultText(block)]), look.map(call => [call.id, call.result]))) throw new Error('The first request does not carry the seeded tool results');
  const marker = first.messages.findLast(message => message.role === 'system' && message.output_config !== undefined);
  return {
    requestModel: first.model, effort: marker !== undefined ? marker.output_config.effort : first.output_config !== undefined ? first.output_config.effort : null,
    systemChars: system.length, systemSha256: hash(normalised(system)), ruleLines: ruleLines.length, guidelines,
    toolNames: declared(first).map(tool => tool.name).sort(), toolsSha256: hash(JSON.stringify(declared(first).map(tool => JSON.stringify(tool)).sort())),
    conditionSha256: Object.fromEntries(Object.entries(condition).map(([name, text]) => [name, hash(text)])),
  };
}

const result = { id, label, scenario: scenario.id, rep, model: MODEL, thinking, status: 'running', requests: 0, spawned: false, errors: [], notifications: [], messages: [] };
let session; const payloads = [];
const guard = pi => {
  pi.on('before_provider_request', (event, ctx) => {
    if (result.spawned || result.requests >= MAX_REQUESTS) { result.boundReached = !result.spawned; ctx.abort(); throw new Error('Session over: request not sent'); }
    result.requests++; payloads.push(event.payload);
    if (DRY) { ctx.abort(); throw new Error('Dry run: request not sent'); }
  });
  // The measured act. It is recorded from the assistant message and never executed.
  pi.on('tool_call', event => {
    if (event.toolName !== 'spawn_agent') return undefined;
    result.spawned = true;
    return { block: true, reason: 'The session was closed before the agent started.', terminate: true };
  });
};
const timer = setTimeout(() => { result.errors.push('session deadline'); if (session !== undefined) void session.abort(); }, SESSION_DEADLINE_MS);
try {
  const head = await probeHead(); const steps = await seededSteps();
  const manager = sdk.SessionManager.inMemory(); seed(manager, head, steps);
  session = await openSession(manager, { factories: [guard],
    onError: error => { const text = String(error.error ?? error).slice(0, 300); if (!/Session over: request not sent|Dry run: request not sent/.test(text)) result.errors.push(`extension: ${text}`); },
    notify: (text, level) => result.notifications.push([level, String(text).slice(0, 300)]) });
  result.activeTools = session.getActiveToolNames().sort();
  if (session.model.id !== MODEL || session.thinkingLevel !== thinking) throw new Error(`Session configuration mismatch: ${session.model.id} ${session.thinkingLevel}`);
  for (const forbidden of ['bash', 'edit', 'write']) if (result.activeTools.includes(forbidden)) throw new Error(`The subject holds ${forbidden}`);
  if (!result.activeTools.includes('spawn_agent')) throw new Error('The subject does not hold spawn_agent');
  const seeded = manager.getBranch().length; const started = Date.now();
  await session.prompt(scenario.live); await settle(session);
  result.durationMs = Date.now() - started;
  const added = manager.getBranch().slice(seeded);
  result.messages = added.flatMap(entry => entry.type === 'message' && entry.message.role === 'assistant' ? [{
    text: entry.message.content.filter(part => part.type === 'text').map(part => part.text).join('\n'),
    calls: entry.message.content.filter(part => part.type === 'toolCall').map(part => ({ name: part.name, arguments: part.arguments })),
    stopReason: entry.message.stopReason, error: entry.message.errorMessage ?? null, responseModel: entry.message.responseModel ?? entry.message.model, usage: entry.message.usage ?? null }] : []);
  result.profile = payloadProfile(payloads, steps);
  if (result.profile.requestModel !== MODEL) throw new Error(`The request names model ${result.profile.requestModel}`);
  if (!DRY && result.profile.effort !== thinking) throw new Error(`The request carries effort ${result.profile.effort}`);
  // The gateway may answer from a fallback model; such a session is not a session of the subject.
  const strangers = [...new Set(result.messages.map(message => message.responseModel))].filter(name => name !== MODEL);
  if (strangers.length > 0) throw new Error(`Answered by another model: ${strangers.join(', ')}`);
  const last = result.messages.at(-1);
  if (last !== undefined && last.stopReason === 'error') result.errors.push(`subject request failed: ${String(last.error).slice(0, 300)}`);
  // How the session ended: at its first spawn_agent call, by itself without one, or at the request bound.
  result.ended = result.spawned ? 'spawned' : result.boundReached === true ? 'bound' : last === undefined ? 'nothing' : last.stopReason === 'stop' ? 'no-spawn' : String(last.stopReason);
  if (rep === 0 || DRY) writeFileSync(join(directory, 'first-request.json'), JSON.stringify(payloads[0], null, 1));
  result.status = DRY ? 'dry' : result.messages.length > 0 && result.errors.length === 0 && ['spawned', 'no-spawn', 'bound'].includes(result.ended) ? 'completed' : 'failed';
} catch (error) {
  result.status = 'failed'; result.errors.push(error instanceof Error ? error.message.slice(0, 400) : 'unknown failure');
} finally {
  clearTimeout(timer);
  if (session !== undefined) { await session.abort(); session.dispose(); }
  writeFileSync(join(directory, 'result.json'), JSON.stringify(result, null, 1));
  for (const temporary of [home, workRoot]) rmSync(temporary, { recursive: true, force: true });
  console.log(JSON.stringify({ at: new Date().toISOString(), label, id, status: result.status, ended: result.ended, requests: result.requests, calls: result.messages.flatMap(message => message.calls.map(call => call.name)).join(','), errors: result.errors }));
}
process.exit(result.status === (DRY ? 'dry' : 'completed') ? 0 : 1);

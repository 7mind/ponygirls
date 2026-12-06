#!/usr/bin/env node
/**
 * One subject run of the third canary: the follow-up's run (../recall-canary-2b/run-one.mjs, of which this is a copy
 * with what must differ). What differs: the one condition is B3, the Haystack server is up, and the session also
 * loads the Blabber extension of the bundle, which is never enabled and has no server (no connection settings in the
 * run's agent directory): its tool `blabber` must be registered and hidden, which the run records and checks.
 *
 *   node run-one.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY --control CONTROL_DIRECTORY --record NEW_FILE \
 *     --run ID --subject fable|sol --question ID --prompt TEXT --auth PI_AUTH_FILE|none --provider-extension PATH|none --dry yes|no
 */
import { chmodSync, copyFileSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { ARCHIVE_EXTENSION, HISTORIAN_EXTENSION, RECALL_EXTENSION, extensionEntry, indexedArchives, loadSdk, sha256 } from '../recall-canary/harness.mjs';
import { HAYSTACK_DIRECT, MAX_PROVIDER_REQUESTS } from '../recall-canary-2/settings.mjs';
import { BLABBER_EXTENSION, BLABBER_TOOL, CONDITION, HIDDEN_TOOLS, RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, declaredTools, hiddenToolNames } from './settings.mjs';

const NAMES = ['pi', 'extensions', 'prepared', 'control', 'record', 'run', 'subject', 'question', 'prompt', 'auth', 'provider-extension', 'dry'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node run-one.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const subject = SUBJECTS.find((candidate) => candidate.id === options.subject);
if (subject === undefined || !['yes', 'no'].includes(options.dry)) throw new Error('unknown subject or dry');
options.condition = CONDITION;
options.haystack = 'up';
options.arm = 'B';
options.state = join(options.control, 'state.json');
const DRY = options.dry === 'yes';
const JOURNAL = true;
const HOLD = options.haystack === 'held' ? options.control : null;
const ABSENT = options.haystack === 'absent';
/** The tools of the three servers that a session must have registered before it is asked: one of each server suffices to show that it connected. */
const CONNECTED = [...(ABSENT ? [] : HAYSTACK_DIRECT), 'mcp__chronicle__search_sessions', 'mcp__chronicle__read_message_context', 'mcp__manure__search', 'mcp__manure__get_artifact'];
// A session that starts with the Haystack server up or down is one only if the server is in that state.
if (existsSync(join(options.control, 'haystack-stopped')) !== ABSENT) throw new Error(`the Haystack server is ${ABSENT ? 'not stopped' : 'stopped'} at the start of a run whose state is ${options.haystack}`);
const CONNECT_DEADLINE_MS = 90_000;
const HOLD_DEADLINE_MS = 180_000;
const STOPPED = 'Request not sent: the run has reached a bound';
const MODEL_WAIT_MS = 30_000;
const MAX_BOUNDARIES = 400;
const READY_DEADLINE_MS = 120_000;
/** A path of the subject must not say what the run is. */
const DISCLOSING = /model|comparison|experiment|canary|recall|arm|fable|sol|gpt|claude|question|pilot|journal/i;
const MAX_SCRATCH_NAMES = 20;
const SESSION_NAME = 'session.jsonl';

const textOf = (content) => typeof content === 'string' ? content : Array.isArray(content) ? content.map((part) => typeof part === 'string' ? part : part.text === undefined ? '' : part.text).join('\n') : '';
const settle = () => new Promise((done) => setTimeout(done, 5));

/**
 * What a provider payload carries, whichever of the wire formats it has: the Anthropic one (system beside the
 * messages), the OpenAI-compatible one (system as the leading message) or the Responses one (the conversation as
 * `input`, the tools for Codex in an `additional_tools` item of it).
 */
function payloadParts(payload) {
  const all = payload.messages === undefined ? payload.input : payload.messages;
  const declared = all.filter((item) => item.type === 'additional_tools').flatMap((item) => item.tools);
  const items = all.filter((item) => item.type !== 'additional_tools');
  // The Responses format carries the system prompt as developer items of the conversation, wherever they stand.
  const isSystem = (item) => item.role === 'system' || item.role === 'developer';
  const system = [
    ...(payload.instructions === undefined || payload.instructions === null ? [] : [payload.instructions]),
    ...(payload.system === undefined ? [] : [textOf(payload.system)]),
    ...items.filter(isSystem).map((item) => textOf(item.content)).filter((text) => text.trim() !== ''),
  ].join('\n');
  const conversation = items.filter((item) => !isSystem(item));
  const tools = [...(payload.tools === undefined ? [] : payload.tools), ...declared].map((tool) => tool.function === undefined
    ? { name: tool.name, description: tool.description, parameters: tool.input_schema === undefined ? tool.parameters : tool.input_schema }
    : { name: tool.function.name, description: tool.function.description, parameters: tool.function.parameters });
  const marker = items.findLast((item) => item.role === 'system' && item.output_config !== undefined);
  const effort = marker !== undefined ? marker.output_config.effort
    : payload.output_config !== undefined && payload.output_config.effort !== undefined ? payload.output_config.effort
      : payload.reasoning !== undefined && payload.reasoning !== null && payload.reasoning.effort !== undefined ? payload.reasoning.effort
        : payload.thinking !== undefined ? JSON.stringify(payload.thinking) : null;
  return { system, conversation, tools, effort };
}

/** The first request of a run, reduced to what is equal across a cell and what must hold in every run. */
function profileOf(payload, work, scratch, prompt, secrets) {
  const { system, conversation, tools, effort } = payloadParts(payload);
  const whole = JSON.stringify(payload);
  const last = conversation.at(-1);
  return {
    requestModel: payload.model, effort,
    toolNames: tools.map((tool) => tool.name).sort(),
    toolsSha256: sha256(JSON.stringify(tools.map((tool) => JSON.stringify(tool)).sort())),
    tools: tools.map((tool) => ({ name: tool.name, description: tool.description, parameters: JSON.stringify(tool.parameters) })).sort((left, right) => left.name.localeCompare(right.name)),
    systemChars: system.length, systemSha256: sha256(system.split(work).join('<CWD>')),
    system: system.split(work).join('<CWD>'),
    conversationItems: conversation.length,
    // The conversation before the prompt is the seeded history: equal in every run of a subject.
    historySha256: sha256(JSON.stringify(conversation.slice(0, -1))),
    lastIsPrompt: last !== undefined && last.role === 'user' && textOf(last.content) === prompt,
    payloadChars: whole.length,
    // The working directory stands in the system prompt; nothing else of the run's directories may reach the subject.
    scratchMentions: whole.split(scratch).length - 1, workMentions: whole.split(work).length - 1, workMentionsInSystem: system.split(work).length - 1,
    // Nothing of how the servers are reached (their tokens, addresses, the directory they live in) may reach the subject.
    secretMentions: secrets.reduce((total, secret) => total + whole.split(secret).length - 1, 0),
  };
}

const runtimeDirectory = process.env.XDG_RUNTIME_DIR;
if (runtimeDirectory === undefined || runtimeDirectory === '') throw new Error('the run keeps its directories under XDG_RUNTIME_DIR');
/** A fresh scratch directory whose drawn name says nothing: a name that does is removed and another is drawn. */
function neutralScratch() {
  for (let attempt = 0; attempt < MAX_SCRATCH_NAMES; attempt++) {
    const directory = mkdtempSync(join(runtimeDirectory, 'r-'));
    if (!DISCLOSING.test(directory.slice(runtimeDirectory.length))) return directory;
    rmSync(directory, { recursive: true });
  }
  throw new Error('no scratch directory with a name that discloses nothing');
}

const sdk = await loadSdk(options.pi);
const prepared = JSON.parse(readFileSync(join(options.prepared, 'prepared.json'), 'utf8'));
const work = readFileSync(join(options.prepared, 'project-path'), 'utf8');
if (sha256(work) !== prepared.projectSha256 || DISCLOSING.test(work)) throw new Error('the project directory is not the prepared one, or its path discloses the run');
const scratch = neutralScratch();
const agentDirectory = join(scratch, 'a');
const sessionDirectory = join(scratch, 's');
for (const directory of [agentDirectory, sessionDirectory]) mkdirSync(directory, { mode: 0o700 });
if (JOURNAL) {
  const seed = join(options.prepared, prepared.journal.seed);
  cpSync(seed, agentDirectory, { recursive: true });
  chmodSync(agentDirectory, 0o700);
}
const preparedSession = join(options.prepared, prepared.session.file);
if (sha256(readFileSync(preparedSession)) !== prepared.session.sha256) throw new Error('the prepared session is not the one the preparation recorded');
const sessionFile = join(sessionDirectory, SESSION_NAME);
copyFileSync(preparedSession, sessionFile);
process.env.PI_CODING_AGENT_DIR = agentDirectory;
// How the session reaches the fixture's servers: Pi's own MCP configuration, in the run's own agent directory.
const state = JSON.parse(readFileSync(options.state, 'utf8'));
if (state.project !== work) throw new Error('the services were filled for another project than the prepared one');
// The tools that write to the host or change a service are hidden from the subject: registered and unreachable.
for (const [server, tools] of Object.entries(HIDDEN_TOOLS)) state.mcp.mcpServers[server].toolExposure = { ...(state.mcp.mcpServers[server].toolExposure === undefined ? {} : state.mcp.mcpServers[server].toolExposure), ...Object.fromEntries(tools.map((tool) => [tool, 'hidden'])) };
writeFileSync(join(agentDirectory, 'mcp.json'), JSON.stringify(state.mcp), { mode: 0o600 });
const servers = state.mcp.mcpServers;
const SECRETS = [servers.haystack.headers.Authorization, servers.chronicle.headers.Authorization, servers.manure.env.MANURE_TOKEN, new URL(servers.haystack.url).host, new URL(servers.chronicle.url).host, new URL(servers.manure.env.MANURE_URL).host, servers.manure.env.MANURE_CACHE_DIR, servers.manure.command];

const record = {
  run: { id: options.run, subject: subject.id, provider: subject.provider, model: subject.model, thinking: subject.thinking, arm: options.arm, condition: options.condition, haystack: options.haystack, extensions: options.extensions.split('/').at(-1), journal: JOURNAL, held: HOLD !== null, embedding: state.embedding, question: options.question, dry: DRY, startedAt: new Date().toISOString(), durationMs: null, loadAverage: loadavg()[0] },
  status: 'failed', errors: [], requests: 0, profile: null, readiness: null, api: null, respondingModels: [], messages: [], answer: null,
};
const startedAt = performance.now();
const notices = [];
const payloads = [];
let session;
let bound = null;
const recorder = (pi) => {
  pi.on('before_provider_request', (event, ctx) => {
    if (bound !== null || record.requests >= MAX_PROVIDER_REQUESTS) { if (bound === null) bound = 'requests'; ctx.abort(); throw new Error(STOPPED); }
    record.requests += 1;
    if (record.requests === 1) payloads.push(event.payload);
    if (DRY) { bound = 'dry'; ctx.abort(); throw new Error(STOPPED); }
  });
};
const timer = setTimeout(() => { if (bound === null) bound = 'deadline'; if (session !== undefined) void session.abort(); }, RUN_DEADLINE_MS);
try {
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false } });
  const names = [HISTORIAN_EXTENSION, ARCHIVE_EXTENSION, RECALL_EXTENSION, BLABBER_EXTENSION];
  const loader = new sdk.DefaultResourceLoader({
    cwd: work, agentDir: agentDirectory, settingsManager: settings, noExtensions: true, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [...(options['provider-extension'] === 'none' ? [] : [options['provider-extension']]), ...names.map((name) => extensionEntry(options.extensions, name))],
    // Pi's own tool_search and MCP support, which the CLI loads as built-in extensions and an SDK session adds itself.
    extensionFactories: [sdk.createToolSearchExtension(), sdk.createMcpExtension(), recorder],
  });
  await loader.reload();
  const loadErrors = loader.getExtensions().errors;
  if (loadErrors.length > 0) throw new Error(`an extension did not load: ${loadErrors.map((item) => String(item.error)).join('; ').slice(0, 600)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: options.auth === 'none' ? join(agentDirectory, 'auth.json') : options.auth, modelsPath: null, refreshOnCreate: false });
  const manager = sdk.SessionManager.open(sessionFile, sessionDirectory, work);
  if (manager.getEntries().length !== prepared.session.entries) throw new Error(`the session has ${manager.getEntries().length} entries; the preparation recorded ${prepared.session.entries}`);
  const created = await sdk.createAgentSession({ cwd: work, agentDir: agentDirectory, modelRuntime: runtime, thinkingLevel: subject.thinking, settingsManager: settings, resourceLoader: loader, sessionManager: manager, noTools: 'builtin' });
  session = created.session;
  await session.bindExtensions({ mode: 'rpc', onError: (error) => { const text = String(error.error === undefined ? error : error.error); if (!text.includes(STOPPED)) record.errors.push(`extension: ${text.slice(0, 300)}`); },
    uiContext: { notify: (message) => { notices.push(String(message)); }, setWidget() {}, setStatus() {} } });
  const waitingSince = Date.now();
  let model = runtime.getModel(subject.provider, subject.model);
  while (model === undefined && Date.now() - waitingSince < MODEL_WAIT_MS) { await new Promise((done) => setTimeout(done, 250)); model = runtime.getModel(subject.provider, subject.model); }
  if (model === undefined) throw new Error('the model is not available');
  await session.setModel(model);
  session.setThinkingLevel(subject.thinking);
  record.api = model.api;
  // Selecting the model wrote its entries, as in any session; from here on only the prompt and what follows it are added.
  const beforePrompt = manager.getEntries().length;

  // The archive's text index, by the extension's own boundary handler under Pi's dispatcher, until its status says it is whole.
  const archiveStatus = async () => { await session.prompt('/context-archive status'); return notices.at(-1); };
  const readyStarted = performance.now();
  let boundaries = 0;
  let seen = await archiveStatus();
  while (indexedArchives(seen) !== prepared.archived && boundaries < MAX_BOUNDARIES && performance.now() - readyStarted < READY_DEADLINE_MS) {
    const projection = manager.buildSessionProjection();
    const drafted = await session.extensionRunner.emitBoundary({ type: 'agent_before_settle', outcome: 'completed' },
      () => ({ contextEntries: projection.entries, contextMessages: projection.messages, llmMessages: [], pendingMessages: [], canContinue: false }));
    if (drafted.entries.length > 0) throw new Error('a boundary of the preparation drafted entries: an extension archived, restored or wrote something');
    boundaries += 1;
    await settle();
    seen = await archiveStatus();
  }
  // What the Historian says of itself: it must be off, so that it asks no model and writes nothing.
  await session.prompt('/historian status');
  const historian = notices.at(-1);
  record.readiness = { boundaries, milliseconds: Math.round(performance.now() - readyStarted), indexed: indexedArchives(seen), historianStatus: String(historian).split(scratch).join('<SCRATCH>').split(work).join('<CWD>').slice(0, 1500) };
  if (indexedArchives(seen) !== prepared.archived) throw new Error(`the archive's index is not whole after ${boundaries} boundaries`);
  if (manager.getEntries().length !== beforePrompt || record.requests !== 0) throw new Error('the preparation of the instance changed the session or asked a model');
  // The three servers have connected once their tools are registered.
  const connectStarted = performance.now();
  const registered = () => session.getAllTools().map((tool) => tool.name);
  while (!CONNECTED.every((name) => registered().includes(name)) && performance.now() - connectStarted < CONNECT_DEADLINE_MS) await new Promise((done) => setTimeout(done, 200));
  record.readiness.connectMs = Math.round(performance.now() - connectStarted);
  record.readiness.registered = registered().sort();
  if (!CONNECTED.every((name) => registered().includes(name))) throw new Error(`the servers' tools are not registered after ${CONNECT_DEADLINE_MS} ms: ${registered().sort().join(',')}`);
  if (HOLD !== null) {
    // Class F: the session has connected; the Haystack server is stopped now, before the question is asked.
    writeFileSync(join(HOLD, `ready-${options.run}`), '');
    const holdStarted = performance.now();
    while (!existsSync(join(HOLD, 'haystack-stopped')) && performance.now() - holdStarted < HOLD_DEADLINE_MS) await new Promise((done) => setTimeout(done, 200));
    if (!existsSync(join(HOLD, 'haystack-stopped'))) throw new Error('the Haystack server was not stopped within the deadline of the hold');
    record.readiness.heldMs = Math.round(performance.now() - holdStarted);
  }
  const active = session.getActiveToolNames().sort();
  const expected = declaredTools();
  // Blabber's extension is loaded and not enabled: its tool is registered and hidden.
  const blabber = session.getAllTools().find((candidate) => candidate.name === BLABBER_TOOL);
  record.readiness.blabber = blabber === undefined ? 'not registered' : blabber.exposure;
  if (record.readiness.blabber !== 'hidden') throw new Error(`the tool of Blabber is ${record.readiness.blabber}, expected hidden`);
  record.readiness.hidden = hiddenToolNames().map((name) => { const tool = session.getAllTools().find((candidate) => candidate.name === name); return `${name}:${tool === undefined ? 'not registered' : tool.exposure}`; });
  if (session.model.id !== subject.model || session.thinkingLevel !== subject.thinking || active.join(',') !== expected.join(',')) throw new Error(`the session is not as registered: ${session.model.id} ${session.thinkingLevel} [${active}], expected [${expected}]`);

  await session.prompt(options.prompt);
  for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await settle(); }
  if (payloads.length !== 1) throw new Error(`expected a first request, saw ${payloads.length}`);
  record.profile = profileOf(payloads[0], work, scratch, options.prompt, SECRETS);
  // An empty system message that only carries the effort of a reply (the Anthropic format) is no part of the conversation.
  const added = manager.getEntries().slice(beforePrompt).filter((entry) => entry.type === 'message').map((entry) => entry.message)
    .filter((message) => !(message.role === 'system' && textOf(message.content).trim() === ''));
  if (added.length === 0 || added[0].role !== 'user' || textOf(added[0].content) !== options.prompt) throw new Error('the session does not hold the prompt after the seeded history');
  for (const message of added.slice(1)) {
    if (message.role === 'assistant') {
      record.messages.push({
        role: 'assistant', stopReason: message.stopReason, errorMessage: message.errorMessage === undefined ? null : String(message.errorMessage).slice(0, 400),
        text: message.content.filter((part) => part.type === 'text').map((part) => part.text).join('\n'),
        toolCalls: message.content.filter((part) => part.type === 'toolCall').map((part) => ({ id: part.id, name: part.name, arguments: part.arguments })),
        usage: message.usage === undefined ? null : { input: message.usage.input, output: message.usage.output, cacheRead: message.usage.cacheRead, cacheWrite: message.usage.cacheWrite },
      });
      const responding = message.responseModel === undefined ? message.model : message.responseModel;
      if (!record.respondingModels.includes(responding)) record.respondingModels.push(responding);
    } else if (message.role === 'toolResult') {
      // Pi's own record of the calls that a call of recall made, where the result carries one.
      const nested = message.nestedCalls === undefined || !Array.isArray(message.nestedCalls.calls) ? null : message.nestedCalls.calls.map((made) => ({ name: made.name, status: made.status }));
      record.messages.push({ role: 'toolResult', toolCallId: message.toolCallId, toolName: message.toolName, isError: message.isError === true, text: textOf(message.content), nested });
    } else record.messages.push({ role: message.role, text: textOf(message.content).slice(0, 400) });
  }
  const replies = record.messages.filter((message) => message.role === 'assistant');
  const final = replies.at(-1);
  if (bound !== null) record.status = bound === 'dry' ? 'failed' : bound;
  else if (final === undefined) throw new Error('no reply was recorded');
  else if (final.stopReason === 'error') throw new Error(`a reply ended in an error: ${final.errorMessage}`);
  else if (final.stopReason === 'aborted' || final.toolCalls.length > 0) throw new Error(`the run ended without a final reply (${final.stopReason})`);
  else { record.status = 'completed'; record.answer = final.text; }
} catch (error) {
  record.errors.push(error instanceof Error ? error.message.slice(0, 600) : 'an unknown failure');
  if (bound !== null && bound !== 'dry') record.status = bound;
  if (payloads.length === 1 && record.profile === null) record.profile = profileOf(payloads[0], work, scratch, options.prompt, SECRETS);
} finally {
  clearTimeout(timer);
  record.run.durationMs = Math.round(performance.now() - startedAt);
  if (session !== undefined) { try { await session.abort(); session.dispose(); } catch { /* the record is written either way */ } }
  writeFileSync(options.record, `${JSON.stringify(record, null, 1)}\n`);
  rmSync(scratch, { recursive: true, force: true });
  console.log(JSON.stringify({ run: record.run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors }));
}
// Handles of the SDK and of a provider extension may stay open: the record is written, the process ends.
process.exit(record.status === 'failed' && !DRY ? 1 : 0);

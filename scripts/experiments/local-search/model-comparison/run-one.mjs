#!/usr/bin/env node
/**
 * One subject run: a Pi session on a copy of a prepared history, with the context archive extension of the bundle
 * as its only extension beside the provider's, `context_recall` as its only tool, and one prompt. Writes one JSON
 * record and nothing else that is kept.
 *
 *   node run-one.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY --record NEW_FILE \
 *     --run ID --subject fable|sol --arm A|B --history C|V --question ID --prompt TEXT \
 *     --operation-url URL --manifest-url URL --key-file PATH --auth PI_AUTH_FILE|none --provider-extension PATH|none --dry yes|no
 *
 * The subject's agent directory, working directory and session directory are fresh directories whose paths name
 * nothing. The agent directory holds the search settings (both arms) and the hybrid switch (arm B only): the arms
 * differ in that one file. `--auth` is Pi's own credential file, which Pi's runtime reads and refreshes under its
 * lock as any Pi process does; nothing here opens it. `--dry yes` builds the first request and stops it unsent.
 *
 * Before the prompt the extension instance is brought to the state of a session that archived these results
 * itself: its own boundary handler is dispatched, by Pi's own dispatcher, until its status says that every archive
 * is in its text index and (arm B) every passage is embedded and held by its graph. No model is asked for that.
 */
import { createHash } from 'node:crypto';
import { chmodSync, copyFileSync, cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { loadavg, tmpdir } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { ARCHIVE_EXTENSION, HYBRID_SWITCH, HYBRID_SWITCH_FILE, SEARCH_SETTINGS_FILE, indexStatus, loadSdk, searchSettings } from './harness.mjs';
import { MAX_PROVIDER_REQUESTS, RUN_DEADLINE_MS, SUBJECTS } from './settings.mjs';

const NAMES = ['pi', 'extensions', 'prepared', 'record', 'run', 'subject', 'arm', 'history', 'question', 'prompt', 'operation-url', 'manifest-url', 'key-file', 'auth', 'provider-extension', 'dry'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node run-one.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const subject = SUBJECTS.find((candidate) => candidate.id === options.subject);
if (subject === undefined || !['A', 'B'].includes(options.arm) || !['C', 'V'].includes(options.history) || !['yes', 'no'].includes(options.dry)) throw new Error('unknown subject, arm, history or dry');
const DRY = options.dry === 'yes';
const RECALL_TOOL = 'context_recall';
const STOPPED = 'Request not sent: the run has reached a bound';
const MODEL_WAIT_MS = 30_000;
/** The boundaries that bring the extension's indexes to their end, and the time they may take. */
const MAX_BOUNDARIES = 1500;
const READY_DEADLINE_MS = 180_000;
/** A path of the subject must not say what the run is. */
const DISCLOSING = /model|comparison|experiment|hybrid|arm|fable|sol|gpt|claude|question|m\d{3}|s5b|pilot|canary/i;
/** Until amendment 2 a run ended, without a record, where the name drawn for its scratch directory happened to match. */
const MAX_SCRATCH_NAMES = 20;
const SESSION_NAME = 'session.jsonl';
const SEARCH_DIRECTORY_SUFFIX = '.search';

const sha256 = (text) => createHash('sha256').update(text).digest('hex');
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
function profileOf(payload, work, scratch, prompt) {
  const { system, conversation, tools, effort } = payloadParts(payload);
  const whole = JSON.stringify(payload);
  const last = conversation.at(-1);
  const items = conversation.map((item) => item.role === undefined ? item.type : item.role);
  return {
    requestModel: payload.model, effort,
    toolNames: tools.map((tool) => tool.name).sort(),
    toolsSha256: sha256(JSON.stringify(tools.map((tool) => JSON.stringify(tool)).sort())),
    recallDescription: (tools.find((tool) => tool.name === RECALL_TOOL) ?? { description: null }).description,
    recallParameters: JSON.stringify((tools.find((tool) => tool.name === RECALL_TOOL) ?? { parameters: null }).parameters),
    systemChars: system.length, systemSha256: sha256(system.split(work).join('<CWD>')),
    system: system.split(work).join('<CWD>'),
    conversationItems: conversation.length, conversationKinds: Object.fromEntries([...new Set(items)].map((kind) => [kind, items.filter((item) => item === kind).length])),
    // The conversation before the prompt is the seeded history: equal in every run of a history and subject.
    historySha256: sha256(JSON.stringify(conversation.slice(0, -1))),
    lastIsPrompt: last !== undefined && last.role === 'user' && textOf(last.content) === prompt,
    payloadChars: whole.length,
    // The working directory stands in the system prompt; nothing else of the run's directories may reach the subject.
    scratchMentions: whole.split(scratch).length - 1, workMentionsInSystem: system.split(work).length - 1,
  };
}

const sdk = await loadSdk(options.pi);
const prepared = JSON.parse(readFileSync(join(options.prepared, 'prepared.json'), 'utf8'));
/** A fresh scratch directory whose drawn name says nothing either: a name that does is removed and another is drawn. */
function neutralScratch() {
  for (let attempt = 0; attempt < MAX_SCRATCH_NAMES; attempt++) {
    const directory = mkdtempSync(join(tmpdir(), 'r-'));
    if (!DISCLOSING.test(directory)) return directory;
    rmSync(directory, { recursive: true });
  }
  throw new Error('no scratch directory with a name that discloses nothing');
}
const scratch = neutralScratch();
const agentDirectory = join(scratch, 'a');
const sessionDirectory = join(scratch, 's');
const work = join(scratch, 'w', 'project');
for (const directory of [agentDirectory, sessionDirectory, work]) mkdirSync(directory, { recursive: true, mode: 0o700 });
writeFileSync(join(agentDirectory, SEARCH_SETTINGS_FILE), searchSettings({ operationUrl: options['operation-url'], manifestUrl: options['manifest-url'], credentialFile: options['key-file'] }), { mode: 0o600 });
if (options.arm === 'B') writeFileSync(join(agentDirectory, HYBRID_SWITCH_FILE), HYBRID_SWITCH);
const preparedSession = join(options.prepared, prepared.sessions[options.history].file);
if (sha256(readFileSync(preparedSession)) !== prepared.sessions[options.history].sha256) throw new Error('the prepared session is not the one the preparation recorded');
const sessionFile = join(sessionDirectory, SESSION_NAME);
copyFileSync(preparedSession, sessionFile);
if (options.arm === 'B') {
  // The vectors the preparation made: the session's own instance adopts the same manifest and embeds nothing again.
  cpSync(join(options.prepared, prepared.index.directory), `${sessionFile}${SEARCH_DIRECTORY_SUFFIX}`, { recursive: true });
  chmodSync(`${sessionFile}${SEARCH_DIRECTORY_SUFFIX}`, 0o700);
}
process.env.PI_CODING_AGENT_DIR = agentDirectory;

const record = {
  run: { id: options.run, subject: subject.id, provider: subject.provider, model: subject.model, thinking: subject.thinking, arm: options.arm, history: options.history, question: options.question, dry: DRY, startedAt: new Date().toISOString(), durationMs: null, loadAverage: loadavg()[0] },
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
  const loader = new sdk.DefaultResourceLoader({
    cwd: work, agentDir: agentDirectory, settingsManager: settings, noExtensions: true, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [...(options['provider-extension'] === 'none' ? [] : [options['provider-extension']]), join(options.extensions, ARCHIVE_EXTENSION, 'index.ts')],
    extensionFactories: [recorder],
  });
  await loader.reload();
  const loadErrors = loader.getExtensions().errors;
  if (loadErrors.length > 0) throw new Error(`an extension did not load: ${loadErrors.map((item) => String(item.error)).join('; ').slice(0, 600)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: options.auth === 'none' ? join(agentDirectory, 'auth.json') : options.auth, modelsPath: null, refreshOnCreate: false });
  const manager = sdk.SessionManager.open(sessionFile, sessionDirectory, work);
  const seeded = manager.getEntries().length;
  if (seeded !== prepared.sessions[options.history].entries) throw new Error(`the session has ${seeded} entries; the preparation recorded ${prepared.sessions[options.history].entries}`);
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
  const active = session.getActiveToolNames().sort();
  if (session.model.id !== subject.model || session.thinkingLevel !== subject.thinking || active.join(',') !== RECALL_TOOL) throw new Error(`the session is not as registered: ${session.model.id} ${session.thinkingLevel} [${active}]`);

  // The extension's indexes, by its own boundary handler under Pi's dispatcher, until its status says they are whole.
  const status = async () => { await session.prompt('/context-archive status'); return indexStatus(`\n${notices.at(-1)}`); };
  const whole = (seen) => seen.indexed === prepared.archived && (options.arm === 'A' ? seen.hybrid === null && seen.hybridLine === null
    : seen.hybrid !== null && seen.hybrid.remark === '.' && seen.hybrid.passages === prepared.passages && seen.hybrid.embedded === prepared.passages && seen.hybrid.ready === prepared.passages);
  const readyStarted = performance.now();
  let boundaries = 0;
  let seen = await status();
  while (!whole(seen) && boundaries < MAX_BOUNDARIES && performance.now() - readyStarted < READY_DEADLINE_MS) {
    const projection = manager.buildSessionProjection();
    const drafted = await session.extensionRunner.emitBoundary({ type: 'agent_before_settle', outcome: 'completed' },
      () => ({ contextEntries: projection.entries, contextMessages: projection.messages, llmMessages: [], pendingMessages: [], canContinue: false }));
    if (drafted.entries.length > 0) throw new Error('a boundary of the preparation drafted entries: the extension archived or restored something');
    boundaries += 1;
    await settle();
    seen = await status();
  }
  const line = (text) => text === null ? null : text.trim().split(scratch).join('<SCRATCH>');
  record.readiness = { boundaries, milliseconds: Math.round(performance.now() - readyStarted), indexLine: line(seen.indexLine), hybridLine: line(seen.hybridLine) };
  if (!whole(seen)) throw new Error(`the extension's indexes are not whole after ${boundaries} boundaries: ${seen.indexLine} ${seen.hybridLine}`);
  if (manager.getEntries().length !== beforePrompt || record.requests !== 0) throw new Error('the preparation of the instance changed the session or asked a model');

  await session.prompt(options.prompt);
  for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await settle(); }
  if (payloads.length !== 1) throw new Error(`expected a first request, saw ${payloads.length}`);
  record.profile = profileOf(payloads[0], work, scratch, options.prompt);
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
      record.messages.push({ role: 'toolResult', toolCallId: message.toolCallId, toolName: message.toolName, isError: message.isError === true, text: textOf(message.content) });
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
  if (payloads.length === 1 && record.profile === null) record.profile = profileOf(payloads[0], work, scratch, options.prompt);
} finally {
  clearTimeout(timer);
  record.run.durationMs = Math.round(performance.now() - startedAt);
  if (session !== undefined) { try { await session.abort(); session.dispose(); } catch { /* the record is written either way */ } }
  if (DRY && payloads.length === 1) writeFileSync(`${options.record}.payload.json`, JSON.stringify(payloads[0], null, 1));
  writeFileSync(options.record, `${JSON.stringify(record, null, 1)}\n`);
  rmSync(scratch, { recursive: true, force: true });
  console.log(JSON.stringify({ run: record.run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors }));
}
// Handles of the SDK and of a provider extension may stay open: the record is written, the process ends.
process.exit(record.status === 'failed' && !DRY ? 1 : 0);
